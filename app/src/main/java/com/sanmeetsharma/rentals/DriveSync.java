package com.sanmeetsharma.rentals;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class DriveSync {
    static final String REVISION = "revision";
    static final String ATTACHMENT = "attachment";
    private static final int FORMAT_VERSION = 2;

    interface Store {
        List<DriveSyncStore.Entry> entries() throws Exception;
        byte[] download(DriveSyncStore.Entry entry, int limit) throws Exception;
        DriveSyncStore.Entry upload(String id, String kind, String vaultId, List<String> parents, byte[] payload)
                throws Exception;
    }

    interface LocalVault {
        Vault.SyncView syncView() throws Exception;
        void rememberSync(Vault.SyncView expected, JSONObject config) throws Exception;
        boolean hasSyncAttachment(Vault.SyncView expected, String id) throws Exception;
        byte[] syncAttachment(Vault.SyncView expected, String id) throws Exception;
        void stageSyncAttachment(Vault.SyncView expected, String id, byte[] data) throws Exception;
        void applySync(Vault.SyncView expected, JSONObject remote, JSONObject config) throws Exception;
    }

    static final class Changed extends IOException {}
    static final class UserError extends Exception {
        UserError(String message) { super(message); }
    }

    private static final Comparator<DriveSyncStore.Entry> OLDEST = Comparator
            .comparing(DriveSyncStore.Entry::created).thenComparing(DriveSyncStore.Entry::id);

    private final Store store;
    private final LocalVault vault;
    private final Map<String, DriveSyncStore.Entry> revisions = new HashMap<>();
    private final Map<String, DriveSyncStore.Entry> attachments = new HashMap<>();
    private final Map<String, JSONObject> downloaded = new HashMap<>();
    private String vaultId;

    DriveSync(Store store, LocalVault vault) {
        this.store = store;
        this.vault = vault;
    }

    boolean synchronize(String account, SyncMerge.Preference preference) throws Exception {
        Vault.SyncView local = vault.syncView();
        if (!account.equals(local.state().optString(GoogleAccount.FIELD))) throw new Changed();
        JSONObject savedConfig = local.state().optJSONObject("driveSync");
        JSONObject config = savedConfig != null
                && savedConfig.optInt("version") == FORMAT_VERSION
                && account.equals(savedConfig.optString("account"))
                ? savedConfig : null;

        List<DriveSyncStore.Entry> files = store.entries();
        for (DriveSyncStore.Entry entry : files) {
            if (REVISION.equals(entry.kind())) revisions.put(entry.id(), entry);
        }

        String connectionId = config == null || config.optString("id").isEmpty() ? Vault.id() : config.optString("id");
        if (revisions.isEmpty()) {
            vaultId = Vault.id();
            collectAttachments(files);
            DriveSyncStore.Entry first = upload(local, local.records(), Collections.emptyList());
            vault.rememberSync(local, config(account, first, local.fingerprint(), connectionId));
            return false;
        }

        vaultId = revisions.values().iterator().next().vaultId();
        for (DriveSyncStore.Entry revision : revisions.values()) {
            if (!vaultId.equals(revision.vaultId())) throw new UserError("Google Drive contains two different Rentals sync chains.");
        }
        if (config != null && !vaultId.equals(config.optString("vault"))) {
            throw new UserError("This Google account now has a different Rentals sync vault. Sign out and sign in again to re-sync.");
        }
        collectAttachments(files);

        if (config != null && local.fingerprint().equals(config.optString("fingerprint"))) {
            List<DriveSyncStore.Entry> heads = heads();
            if (heads.size() == 1 && heads.get(0).id().equals(config.optString("head"))) return false;
        }

        if (config != null) {
            String localHead = config.optString("head");
            if (!revisions.containsKey(localHead)) {
                throw new UserError("This phone’s last sync revision is missing from Google Drive.");
            }
            if (!local.fingerprint().equals(config.optString("fingerprint"))) {
                String uploadedFingerprint = local.fingerprint();
                DriveSyncStore.Entry saved = upload(local, local.records(), Collections.singletonList(localHead));
                config = config(account, saved, uploadedFingerprint, connectionId);
                vault.rememberSync(local, config);
                local = vault.syncView();
                if (!local.connection().equals(connectionId) || !local.fingerprint().equals(uploadedFingerprint)) {
                    throw new Changed();
                }
            }
        }

        List<DriveSyncStore.Entry> heads = heads();
        while (heads.size() > 1) {
            DriveSyncStore.Entry first = heads.get(0);
            DriveSyncStore.Entry second = heads.get(1);
            DriveSyncStore.Entry ancestor = commonAncestor(first, second);
            if (ancestor == null) throw new UserError("Google Drive contains unrelated sync histories.");
            JSONObject merged = SyncMerge.merge(read(ancestor), read(first), read(second), preference);
            upload(local, merged, Arrays.asList(first.id(), second.id()));
            heads = heads();
        }
        DriveSyncStore.Entry head = heads.get(0);
        JSONObject remote = read(head);
        String remoteFingerprint = SyncMerge.fingerprint(remote);
        SyncMerge.validate(remote);

        if (config == null) {
            if (local.fingerprint().equals(remoteFingerprint)) {
                vault.rememberSync(local, config(account, head, remoteFingerprint, connectionId));
                return false;
            }
            if (!Ledger.rows(local.records(), "properties").isEmpty()) {
                JSONObject baseline = new JSONObject().put("schema", 1).put("properties", new JSONArray());
                JSONObject merged = SyncMerge.merge(baseline, remote, local.records(), preference);
                String mergedFingerprint = SyncMerge.fingerprint(merged);
                stageMissingAttachments(local, merged);
                DriveSyncStore.Entry targetHead = mergedFingerprint.equals(remoteFingerprint)
                        ? head : upload(local, merged, Collections.singletonList(head.id()));
                vault.applySync(local, merged, config(account, targetHead, mergedFingerprint, connectionId));
                return !local.fingerprint().equals(mergedFingerprint);
            }
            stageMissingAttachments(local, remote);
            vault.applySync(local, remote, config(account, head, remoteFingerprint, connectionId));
            return true;
        }

        if (local.fingerprint().equals(remoteFingerprint)) {
            if (!head.id().equals(config.optString("head"))) {
                vault.rememberSync(local, config(account, head, remoteFingerprint, connectionId));
            }
            return false;
        }
        stageMissingAttachments(local, remote);
        vault.applySync(local, remote, config(account, head, remoteFingerprint, connectionId));
        return true;
    }

    private void collectAttachments(List<DriveSyncStore.Entry> files) {
        for (DriveSyncStore.Entry entry : files) {
            if (ATTACHMENT.equals(entry.kind()) && vaultId.equals(entry.vaultId())) {
                attachments.put(entry.id(), entry);
            }
        }
    }

    private void stageMissingAttachments(Vault.SyncView local, JSONObject target) throws Exception {
        for (String id : Vault.attachmentIds(target)) {
            if (vault.hasSyncAttachment(local, id)) continue;
            DriveSyncStore.Entry entry = attachments.get(id);
            if (entry == null) throw new IOException("Google Drive sync attachment is missing.");
            vault.stageSyncAttachment(local, id, store.download(entry, Vault.MAX_FILE));
        }
    }

    private DriveSyncStore.Entry upload(Vault.SyncView local, JSONObject data, List<String> parents) throws Exception {
        for (String id : Vault.attachmentIds(data)) {
            if (attachments.containsKey(id)) continue;
            byte[] bytes = vault.syncAttachment(local, id);
            attachments.put(id, store.upload(id, ATTACHMENT, vaultId, Collections.emptyList(), bytes));
        }
        String id = Vault.id();
        byte[] payload = data.toString().getBytes(StandardCharsets.UTF_8);
        if (payload.length > Vault.MAX_STATE) throw new IOException("The sync records are too large.");
        DriveSyncStore.Entry entry = store.upload(id, REVISION, vaultId, parents, payload);
        revisions.put(id, entry);
        downloaded.put(id, data);
        return entry;
    }

    private JSONObject read(DriveSyncStore.Entry entry) throws Exception {
        JSONObject cached = downloaded.get(entry.id());
        if (cached != null) return cached;
        byte[] raw = store.download(entry, Vault.MAX_STATE);
        JSONObject records = new JSONObject(new String(raw, StandardCharsets.UTF_8));
        SyncMerge.validate(records);
        downloaded.put(entry.id(), records);
        return records;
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

    private JSONObject config(String account, DriveSyncStore.Entry revision, String fingerprint,
                              String connection) throws Exception {
        return new JSONObject().put("version", FORMAT_VERSION).put("id", connection).put("account", account)
                .put("vault", vaultId).put("head", revision.id()).put("fingerprint", fingerprint)
                .put("checked", Instant.now().toString());
    }
}
