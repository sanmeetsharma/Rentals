package com.sanmeetsharma.rentals;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.*;

public class DriveSyncTest {
    private static final String EMAIL = "owner@example.com";

    private static final class MemoryStore implements DriveSync.Store {
        private final List<DriveSyncStore.Entry> all = new ArrayList<>();
        private final Map<String, byte[]> payloads = new HashMap<>();
        private int seq;

        @Override public List<DriveSyncStore.Entry> entries() { return new ArrayList<>(all); }

        @Override public byte[] download(DriveSyncStore.Entry entry, int limit) {
            return payloads.get(entry.fileId());
        }

        @Override public DriveSyncStore.Entry upload(String id, String kind, String vaultId, List<String> parents,
                                                      byte[] payload) {
            String fileId = "file-" + (++seq);
            String created = String.format("2026-12-16T10:00:%02dZ", seq);
            DriveSyncStore.Entry entry = new DriveSyncStore.Entry(fileId, id, kind, vaultId,
                    List.copyOf(parents), created);
            all.add(entry);
            payloads.put(fileId, payload);
            return entry;
        }
    }

    private static final class MemoryVault implements DriveSync.LocalVault {
        private final String generation = Vault.id();
        private final Map<String, byte[]> files = new HashMap<>();
        private JSONObject state;

        MemoryVault(JSONObject initial) throws Exception {
            state = new JSONObject(initial.toString());
        }

        void addAttachment(String id, byte[] data) { files.put(id, data); }

        JSONObject state() { return state; }

        byte[] attachment(String id) { return files.get(id); }

        void mutate(Vault.Change change) throws Exception { change.apply(state); }

        @Override public Vault.SyncView syncView() throws Exception {
            JSONObject records = SyncMerge.records(state);
            JSONObject cfg = state.optJSONObject("driveSync");
            String conn = cfg == null ? "" : cfg.optString("id");
            return new Vault.SyncView(generation, new JSONObject(state.toString()), records,
                    SyncMerge.fingerprint(records), conn);
        }

        @Override public void rememberSync(Vault.SyncView expected, JSONObject config) throws Exception {
            state.put("driveSync", new JSONObject(config.toString()));
        }

        @Override public boolean hasSyncAttachment(Vault.SyncView expected, String id) {
            return files.containsKey(id);
        }

        @Override public byte[] syncAttachment(Vault.SyncView expected, String id) {
            return files.get(id);
        }

        @Override public void stageSyncAttachment(Vault.SyncView expected, String id, byte[] data) {
            files.put(id, data);
        }

        @Override public void applySync(Vault.SyncView expected, JSONObject remote, JSONObject config) throws Exception {
            JSONObject replacement = SyncMerge.records(remote);
            replacement.put("reminders", state.optBoolean("reminders"));
            if (state.has(GoogleAccount.FIELD)) replacement.put(GoogleAccount.FIELD, state.getString(GoogleAccount.FIELD));
            replacement.put("driveSync", new JSONObject(config.toString()));
            Set<String> retained = Vault.attachmentIds(replacement);
            files.keySet().retainAll(retained);
            state = replacement;
        }
    }

    private static JSONObject emptyState(String email) throws Exception {
        JSONObject state = new JSONObject().put("schema", 1).put("properties", new JSONArray()).put("reminders", false);
        if (email != null) state.put(GoogleAccount.FIELD, email);
        return state;
    }

    @Test public void secondEmptyDeviceReceivesRecordsAndAttachmentsOnSignInWithoutPassphrase() throws Exception {
        MemoryStore store = new MemoryStore();
        MemoryVault phoneOne = new MemoryVault(emptyState(EMAIL));
        String blobId = Vault.id();
        byte[] pdfBytes = "%PDF-1.4\nhello".getBytes(StandardCharsets.US_ASCII);
        phoneOne.addAttachment(blobId, pdfBytes);
        phoneOne.mutate(state -> {
            JSONObject prop = Ledger.create(state, "properties").put("name", "Pine House");
            JSONObject unit = Ledger.create(prop, "units").put("name", "Room 1");
            JSONObject tenant = Ledger.create(unit, "tenants").put("name", "Asha").put("start", "2026-12-01");
            Ledger.array(tenant, "documents").put(new JSONObject().put("id", Vault.id())
                    .put("blob", blobId).put("name", "id.pdf").put("mime", "application/pdf"));
        });

        assertFalse(new DriveSync(store, phoneOne).synchronize(EMAIL, SyncMerge.Preference.ASK));
        assertEquals(2, phoneOne.state().getJSONObject("driveSync").getInt("version"));

        MemoryVault phoneTwo = new MemoryVault(emptyState(EMAIL));
        assertTrue(new DriveSync(store, phoneTwo).synchronize(EMAIL, SyncMerge.Preference.ASK));
        List<JSONObject> syncedProperties = Ledger.rows(phoneTwo.state(), "properties");
        assertEquals(1, syncedProperties.size());
        assertEquals("Pine House", syncedProperties.get(0).getString("name"));
        assertArrayEquals(pdfBytes, phoneTwo.attachment(blobId));
        assertFalse(new DriveSync(store, phoneTwo).synchronize(EMAIL, SyncMerge.Preference.ASK));
    }

    @Test public void twoDevicesWithExistingRecordsMergeCleanlyOnFirstSignIn() throws Exception {
        MemoryStore store = new MemoryStore();
        MemoryVault phoneOne = new MemoryVault(emptyState(EMAIL));
        phoneOne.mutate(state -> Ledger.create(state, "properties").put("name", "First Villa"));
        new DriveSync(store, phoneOne).synchronize(EMAIL, SyncMerge.Preference.ASK);

        MemoryVault phoneTwo = new MemoryVault(emptyState(EMAIL));
        phoneTwo.mutate(state -> Ledger.create(state, "properties").put("name", "Second Shop"));
        assertTrue(new DriveSync(store, phoneTwo).synchronize(EMAIL, SyncMerge.Preference.ASK));

        assertTrue(new DriveSync(store, phoneOne).synchronize(EMAIL, SyncMerge.Preference.ASK));
        assertEquals(2, Ledger.rows(phoneOne.state(), "properties").size());
        assertEquals(2, Ledger.rows(phoneTwo.state(), "properties").size());
    }

    @Test public void resolvesConcurrentFieldConflictsAndUpgradesLegacyV1Config() throws Exception {
        MemoryStore store = new MemoryStore();
        MemoryVault phoneOne = new MemoryVault(emptyState(EMAIL));
        phoneOne.mutate(state -> {
            Ledger.create(state, "properties").put("id", "prop-1").put("name", "Original");
            state.put("driveSync", new JSONObject().put("id", "old-conn").put("account", EMAIL)
                    .put("passphrase", "legacy-secret").put("salt", "abc").put("head", "missing").put("fingerprint", "x"));
        });
        assertFalse(new DriveSync(store, phoneOne).synchronize(EMAIL, SyncMerge.Preference.ASK));
        assertEquals(2, phoneOne.state().getJSONObject("driveSync").getInt("version"));

        MemoryVault phoneTwo = new MemoryVault(emptyState(EMAIL));
        assertTrue(new DriveSync(store, phoneTwo).synchronize(EMAIL, SyncMerge.Preference.ASK));

        phoneOne.mutate(state -> Ledger.require(state, "properties", "prop-1").put("name", "From One"));
        phoneTwo.mutate(state -> Ledger.require(state, "properties", "prop-1").put("name", "From Two"));
        assertFalse(new DriveSync(store, phoneOne).synchronize(EMAIL, SyncMerge.Preference.ASK));

        assertThrows(SyncMerge.Conflict.class,
                () -> new DriveSync(store, phoneTwo).synchronize(EMAIL, SyncMerge.Preference.ASK));
        assertFalse(new DriveSync(store, phoneTwo).synchronize(EMAIL, SyncMerge.Preference.LATER));
        assertEquals("From Two", Ledger.require(phoneTwo.state(), "properties", "prop-1").getString("name"));
        assertTrue(new DriveSync(store, phoneOne).synchronize(EMAIL, SyncMerge.Preference.ASK));
        assertEquals("From Two", Ledger.require(phoneOne.state(), "properties", "prop-1").getString("name"));
    }
}
