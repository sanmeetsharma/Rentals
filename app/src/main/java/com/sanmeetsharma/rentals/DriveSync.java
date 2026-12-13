package com.sanmeetsharma.rentals;

import org.json.JSONObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import javax.crypto.AEADBadTagException;
import javax.crypto.SecretKey;

final class DriveSync {
    enum Mode { START, JOIN, SYNC }

    static final class Changed extends IOException {}
    static final class UserError extends Exception {
        UserError(String message) { super(message); }
    }

    private static final String REVISION = "revision";
    private static final String ATTACHMENT = "attachment";
    private static final Comparator<DriveSyncStore.Entry> OLDEST = Comparator
            .comparing(DriveSyncStore.Entry::created).thenComparing(DriveSyncStore.Entry::id);

    private final DriveSyncStore store;
    private final Vault vault;
    private final Map<String, DriveSyncStore.Entry> revisions = new HashMap<>();
    private final Map<String, DriveSyncStore.Entry> attachments = new HashMap<>();
    private final Map<String, JSONObject> downloaded = new HashMap<>();
    private String salt;
    private SecretKey key;

    DriveSync(DriveSyncStore store, Vault vault) {
        this.store = store;
        this.vault = vault;
    }

    boolean synchronize(String account, String passphrase, String connection, Mode mode, SyncMerge.Preference preference)
            throws Exception {
        Vault.SyncView local = vault.syncView();
        if (!local.connection().equals(connection)) throw new Changed();
        JSONObject config = local.state().optJSONObject("driveSync");
        if (mode != Mode.SYNC && (config != null || !account.equals(local.state().optString(GoogleAccount.FIELD)))) {
            throw new Changed();
        }
        if (mode == Mode.SYNC && (config == null || !account.equals(config.optString("account")))) throw new Changed();
        List<DriveSyncStore.Entry> files = store.entries();
        for (DriveSyncStore.Entry entry : files) {
            if (REVISION.equals(entry.kind())) revisions.put(entry.id(), entry);
        }

        if (revisions.isEmpty()) {
            if (mode == Mode.JOIN) throw new UserError("Start sync on the phone with your records first.");
            if (mode == Mode.SYNC) throw new UserError("The Rentals sync vault is unavailable in Google Drive.");
            byte[] random = new byte[16];
            new SecureRandom().nextBytes(random);
            salt = Base64.getUrlEncoder().withoutPadding().encodeToString(random);
        } else {
            if (mode == Mode.START) throw new UserError("This account already has a sync vault. Choose Connect this phone.");
            salt = revisions.values().iterator().next().salt();
            for (DriveSyncStore.Entry revision : revisions.values()) {
                if (!salt.equals(revision.salt())) throw new UserError("Google Drive contains two different Rentals sync vaults.");
            }
            if (config != null && !salt.equals(config.optString("salt"))) {
                throw new UserError("This Google account now has a different Rentals sync vault.");
            }
        }
        for (DriveSyncStore.Entry entry : files) {
            if (ATTACHMENT.equals(entry.kind()) && salt.equals(entry.salt())) attachments.put(entry.id(), entry);
        }
        if (config != null && local.fingerprint().equals(config.optString("fingerprint"))) {
            List<DriveSyncStore.Entry> heads = heads();
            if (heads.size() == 1 && heads.get(0).id().equals(config.optString("head"))) return false;
        }
        byte[] keySalt = Base64.getUrlDecoder().decode(salt);
        if (keySalt.length != 16) throw new IOException("Invalid sync vault salt.");
        char[] password = passphrase.toCharArray();
        try {
            key = Vault.passwordKey(password, keySalt);
        } finally {
            Arrays.fill(password, '\0');
        }

        if (mode == Mode.START) {
            DriveSyncStore.Entry first = upload(local, local.records(), Collections.emptyList());
            vault.rememberSync(local, config(account, passphrase, first, local.fingerprint(), Vault.id()));
            return false;
        }

        String connectionId = config == null ? Vault.id() : config.optString("id");
        if (mode == Mode.SYNC) {
            String localHead = config.getString("head");
            if (!revisions.containsKey(localHead)) throw new UserError("This phone’s last sync revision is missing from Google Drive.");
            if (!local.fingerprint().equals(config.optString("fingerprint"))) {
                String uploadedFingerprint = local.fingerprint();
                DriveSyncStore.Entry saved = upload(local, local.records(), Collections.singletonList(localHead));
                vault.rememberSync(local, config(account, passphrase, saved, uploadedFingerprint, connectionId));
                local = vault.syncView();
                if (!local.connection().equals(connectionId) || !local.fingerprint().equals(uploadedFingerprint)) {
                    throw new Changed();
                }
            }
        }

        List<DriveSyncStore.Entry> heads = heads();
        if (mode == Mode.JOIN && !Ledger.rows(local.records(), "properties").isEmpty()) {
            if (heads.size() != 1 || !local.fingerprint().equals(SyncMerge.fingerprint(read(heads.get(0))))) {
                throw new UserError("This phone already has different records. Its vault was kept. Connect from a fresh installation to use the shared records.");
            }
        }
        while (heads.size() > 1) {
            DriveSyncStore.Entry first = heads.get(0);
            DriveSyncStore.Entry second = heads.get(1);
            DriveSyncStore.Entry ancestor = commonAncestor(first, second);
            if (ancestor == null) throw new UserError("Google Drive contains unrelated sync histories.");
            JSONObject merged = SyncMerge.merge(read(ancestor), read(first), read(second), preference);
            List<String> parents = new ArrayList<>();
            parents.add(first.id());
            parents.add(second.id());
            upload(local, merged, parents);
            heads = heads();
        }
        DriveSyncStore.Entry head = heads.get(0);
        JSONObject previous = local.state().optJSONObject("driveSync");
        if (previous != null && head.id().equals(previous.optString("head"))
                && local.fingerprint().equals(previous.optString("fingerprint"))) {
            return false;
        }

        JSONObject remote = read(head);
        String remoteFingerprint = SyncMerge.fingerprint(remote);
        JSONObject saved = config(account, passphrase, head, remoteFingerprint, connectionId);
        if (local.fingerprint().equals(remoteFingerprint)) {
            vault.rememberSync(local, saved);
            return false;
        }
        SyncMerge.validate(remote);
        for (String id : Vault.attachmentIds(remote)) {
            if (vault.hasSyncAttachment(local, id)) continue;
            DriveSyncStore.Entry entry = attachments.get(id);
            if (entry == null) throw new IOException("Google Drive sync attachment is missing.");
            byte[] decrypted = Vault.decrypt(key, attachmentKey(id), store.download(entry, Vault.MAX_FILE + 28));
            try {
                vault.stageSyncAttachment(local, id, decrypted);
            } finally {
                Arrays.fill(decrypted, (byte) 0);
            }
        }
        vault.applySync(local, remote, saved);
        return true;
    }

    private DriveSyncStore.Entry upload(Vault.SyncView local, JSONObject data, List<String> parents) throws Exception {
        for (String id : Vault.attachmentIds(data)) {
            if (attachments.containsKey(id)) continue;
            byte[] plain = vault.syncAttachment(local, id);
            try {
                byte[] encrypted = Vault.encrypt(key, attachmentKey(id), plain);
                attachments.put(id, store.upload(id, ATTACHMENT, salt, Collections.emptyList(), encrypted));
            } finally {
                Arrays.fill(plain, (byte) 0);
            }
        }
        String id = Vault.id();
        byte[] plain = data.toString().getBytes(StandardCharsets.UTF_8);
        if (plain.length > Vault.MAX_STATE) throw new IOException("The sync records are too large.");
        try {
            byte[] encrypted = Vault.encrypt(key, revisionKey(id, parents), plain);
            DriveSyncStore.Entry entry = store.upload(id, REVISION, salt, parents, encrypted);
            revisions.put(id, entry);
            downloaded.put(id, data);
            return entry;
        } finally {
            Arrays.fill(plain, (byte) 0);
        }
    }

    private JSONObject read(DriveSyncStore.Entry entry) throws Exception {
        JSONObject cached = downloaded.get(entry.id());
        if (cached != null) return cached;
        byte[] encrypted = store.download(entry, Vault.MAX_STATE + 28);
        byte[] plain;
        try {
            plain = Vault.decrypt(key, revisionKey(entry.id(), entry.parents()), encrypted);
        } catch (AEADBadTagException error) {
            throw new UserError("Could not unlock the Drive vault. Check the sync passphrase.");
        }
        try {
            JSONObject records = new JSONObject(new String(plain, StandardCharsets.UTF_8));
            SyncMerge.validate(records);
            downloaded.put(entry.id(), records);
            return records;
        } finally {
            Arrays.fill(plain, (byte) 0);
        }
    }

    private List<DriveSyncStore.Entry> heads() throws IOException {
        Set<String> parents = new HashSet<>();
        for (DriveSyncStore.Entry entry : revisions.values()) {
            for (String parent : entry.parents()) {
                if (!revisions.containsKey(parent)) throw new IOException("Drive sync history is incomplete.");
                parents.add(parent);
            }
        }
        List<DriveSyncStore.Entry> result = new ArrayList<>();
        for (DriveSyncStore.Entry entry : revisions.values()) {
            if (!parents.contains(entry.id())) result.add(entry);
        }
        result.sort(OLDEST);
        if (result.isEmpty()) throw new IOException("Drive sync history does not have a current revision.");
        return result;
    }

    private DriveSyncStore.Entry commonAncestor(DriveSyncStore.Entry first, DriveSyncStore.Entry second) {
        Set<String> left = ancestors(first.id());
        DriveSyncStore.Entry best = null;
        for (String id : ancestors(second.id())) {
            DriveSyncStore.Entry entry = revisions.get(id);
            if (left.contains(id) && (best == null || OLDEST.compare(entry, best) > 0)) best = entry;
        }
        return best;
    }

    private Set<String> ancestors(String id) {
        Set<String> visited = new HashSet<>();
        ArrayDeque<String> pending = new ArrayDeque<>();
        pending.add(id);
        while (!pending.isEmpty()) {
            String next = pending.remove();
            if (visited.add(next)) pending.addAll(revisions.get(next).parents());
        }
        return visited;
    }

    private JSONObject config(String account, String passphrase, DriveSyncStore.Entry revision, String fingerprint,
                              String connection) throws Exception {
        return new JSONObject().put("id", connection).put("account", account).put("passphrase", passphrase)
                .put("salt", salt).put("head", revision.id()).put("fingerprint", fingerprint)
                .put("checked", Instant.now().toString());
    }

    private static String revisionKey(String id, List<String> parents) {
        return "drive-revision-v1:" + id + ":" + String.join(",", parents);
    }

    private static String attachmentKey(String id) { return "drive-attachment-v1:" + id; }
}
