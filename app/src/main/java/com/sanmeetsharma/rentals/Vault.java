package com.sanmeetsharma.rentals;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.AtomicFile;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

final class Vault implements DriveSync.LocalVault {
    static final int MAX_FILE = 15 * 1024 * 1024;
    static final int MAX_STATE = 8 * 1024 * 1024;
    private static final long MAX_ARCHIVE = 512L * 1024 * 1024;
    private static final String PLAIN_STATE = "records.json";
    private static final String LEGACY_STATE = "records.bin";
    private static final String LEGACY_KEY = "key.bin";
    private static final String ALIAS = "Rentals device wrapping key v1";
    private static final byte[] MAGIC = "RENTALS1".getBytes(StandardCharsets.US_ASCII);
    private static Vault instance;

    private final File root;
    private final AtomicFile active;
    private File folder;

    interface Change { void apply(JSONObject state) throws Exception; }
    interface AttachmentChange { void apply(JSONObject state, JSONObject attachment) throws Exception; }
    record SyncView(String generation, JSONObject state, JSONObject records, String fingerprint, String connection) {}

    static synchronized Vault open(Context context) throws Exception {
        if (instance == null) instance = new Vault(context.getApplicationContext(), false);
        return instance;
    }

    static synchronized Vault restoreOnDevice(Context context, InputStream input, char[] passphrase) throws Exception {
        Vault target = instance == null ? new Vault(context.getApplicationContext(), true) : instance;
        target.restore(input, passphrase);
        instance = target;
        return target;
    }

    static boolean isLegacyEncryptedBackup(InputStream source) throws IOException {
        byte[] header = new byte[MAGIC.length];
        int total = 0;
        while (total < header.length) {
            int count = source.read(header, total, header.length - total);
            if (count < 0) return false;
            total += count;
        }
        return Arrays.equals(MAGIC, header);
    }

    private Vault(Context context, boolean forRestore) throws Exception {
        root = new File(context.getNoBackupFilesDir(), "vault");
        if (!root.isDirectory() && !root.mkdirs()) throw new IOException("Could not open storage.");
        active = new AtomicFile(new File(root, "active"));
        String current;
        try {
            current = new String(active.readFully(), StandardCharsets.US_ASCII);
        } catch (FileNotFoundException missing) {
            File created = newFolder();
            write(new File(created, PLAIN_STATE), initial().toString().getBytes(StandardCharsets.UTF_8));
            select(created);
            return;
        }
        if (!validId(current)) throw new IOException("Invalid storage.");
        folder = new File(root, current);
        if (forRestore) return;
        migrateLegacyIfNeeded();
    }

    private void migrateLegacyIfNeeded() throws Exception {
        File plainFile = new File(folder, PLAIN_STATE);
        if (plainFile.isFile()) return;
        File legacyState = new File(folder, LEGACY_STATE);
        File legacyKeyFile = new File(folder, LEGACY_KEY);
        if (!legacyState.isFile() || !legacyKeyFile.isFile()) {
            throw new IOException("Saved records are missing.");
        }
        byte[] wrapped = new AtomicFile(legacyKeyFile).readFully();
        SecretKey dataKey = new SecretKeySpec(decrypt(deviceKey(), LEGACY_KEY, wrapped), "AES");
        JSONObject state = parseState(decrypt(dataKey, LEGACY_STATE, readFile(legacyState, MAX_STATE + 28)));
        state.remove("githubToken");
        Set<String> legacyFiles = new HashSet<>();
        for (String id : attachmentIds(state)) {
            String legacyBlob = legacyBlobName(id);
            File legacyFile = new File(folder, legacyBlob);
            if (!legacyFile.isFile()) throw new IOException("Encrypted attachment is missing.");
            byte[] plain = decrypt(dataKey, legacyBlob, readFile(legacyFile, MAX_FILE + 28));
            write(new File(folder, blobName(id)), plain);
            legacyFiles.add(legacyBlob);
        }
        writeState(state);
        new AtomicFile(legacyState).delete();
        new AtomicFile(legacyKeyFile).delete();
        for (String legacyBlob : legacyFiles) new AtomicFile(new File(folder, legacyBlob)).delete();
    }

    private static JSONObject initial() throws Exception {
        return new JSONObject().put("schema", 1).put("properties", new JSONArray())
                .put("reminders", false);
    }

    synchronized JSONObject read() throws Exception {
        return readState(folder);
    }

    @Override public synchronized SyncView syncView() throws Exception {
        JSONObject state = read();
        JSONObject records = SyncMerge.records(state);
        return new SyncView(folder.getName(), state, records, SyncMerge.fingerprint(records), connection(state));
    }

    @Override public synchronized void rememberSync(SyncView expected, JSONObject config) throws Exception {
        JSONObject current = checkSyncView(expected);
        current.put("driveSync", config);
        writeState(current);
    }

    @Override public synchronized boolean hasSyncAttachment(SyncView expected, String id) throws Exception {
        checkSyncView(expected);
        if (!validId(id)) throw new IOException("Invalid attachment ID.");
        return new File(folder, blobName(id)).isFile();
    }

    @Override public synchronized byte[] syncAttachment(SyncView expected, String id) throws Exception {
        checkSyncView(expected);
        return attachment(id);
    }

    @Override public synchronized void stageSyncAttachment(SyncView expected, String id, byte[] data) throws Exception {
        if (hasSyncAttachment(expected, id)) return;
        if (data.length == 0 || data.length > MAX_FILE) throw new IOException("Invalid synced attachment.");
        write(new File(folder, blobName(id)), data);
    }

    @Override public synchronized void applySync(SyncView expected, JSONObject remote, JSONObject config) throws Exception {
        JSONObject current = checkSyncView(expected);
        if (!expected.fingerprint.equals(SyncMerge.fingerprint(SyncMerge.records(current)))) {
            throw new DriveSync.Changed();
        }
        JSONObject replacement = SyncMerge.records(remote);
        replacement.put("reminders", current.optBoolean("reminders"));
        if (current.has(GoogleAccount.FIELD)) replacement.put(GoogleAccount.FIELD, current.getString(GoogleAccount.FIELD));
        replacement.put("driveSync", config);
        for (JSONObject property : Ledger.rows(replacement, "properties")) {
            JSONObject previous = Ledger.find(current, "properties", property.optString("id"));
            for (JSONObject unit : Ledger.rows(property, "units")) {
                JSONObject before = Ledger.find(previous, "units", unit.optString("id"));
                if (before != null && before.optString("consumer").equals(unit.optString("consumer"))) {
                    unit.put("electricityStatus", before.optJSONObject("electricityStatus"));
                }
            }
        }
        Set<String> retained = attachments(replacement);
        for (String path : retained) {
            if (!new File(folder, path).isFile()) throw new IOException("Sync attachment is missing.");
        }
        writeState(replacement);
        deleteRemovedAttachments(attachments(current), retained);
    }

    private JSONObject checkSyncView(SyncView expected) throws Exception {
        if (!folder.getName().equals(expected.generation)) throw new DriveSync.Changed();
        JSONObject current = read();
        if (!expected.connection.equals(connection(current))) throw new DriveSync.Changed();
        if (!expected.state.optString(GoogleAccount.FIELD).equals(current.optString(GoogleAccount.FIELD))) {
            throw new DriveSync.Changed();
        }
        return current;
    }

    private static String connection(JSONObject state) {
        JSONObject config = state.optJSONObject("driveSync");
        return config == null ? "" : config.optString("id");
    }

    static Set<String> attachmentIds(JSONObject state) {
        Set<String> ids = new HashSet<>();
        collectIds(state, ids);
        return ids;
    }

    synchronized void update(Change change) throws Exception {
        JSONObject state = read();
        change.apply(state);
        writeState(state);
    }

    synchronized void attach(String name, String mime, InputStream input, AttachmentChange change) throws Exception {
        String id = id();
        String path = blobName(id);
        File asset = new File(folder, path);
        byte[] bytes = limited(input, MAX_FILE);
        if (bytes.length == 0) throw new IOException("The file is empty.");
        write(asset, bytes);
        Set<String> previous;
        Set<String> retained;
        try {
            JSONObject state = read();
            previous = attachments(state);
            JSONObject attachment = new JSONObject().put("blob", id).put("name", name).put("mime", mime);
            change.apply(state, attachment);
            retained = attachments(state);
            writeState(state);
        } catch (Exception error) {
            new AtomicFile(asset).delete();
            throw error;
        }
        deleteRemovedAttachments(previous, retained);
    }

    synchronized byte[] attachment(String id) throws Exception {
        if (!validId(id)) throw new IOException("Invalid attachment.");
        return readFile(new File(folder, blobName(id)), MAX_FILE);
    }

    synchronized void remove(Change change) throws Exception {
        JSONObject state = read();
        Set<String> previous = attachments(state);
        change.apply(state);
        writeState(state);
        deleteRemovedAttachments(previous, attachments(state));
    }

    private void deleteRemovedAttachments(Set<String> previous, Set<String> retained) {
        for (String path : previous) {
            if (!retained.contains(path)) new AtomicFile(new File(folder, path)).delete();
        }
    }

    synchronized void backup(OutputStream destination) throws Exception {
        JSONObject state = read();
        try (ZipOutputStream zip = new ZipOutputStream(destination)) {
            zip.setLevel(0);
            zip.putNextEntry(new ZipEntry(PLAIN_STATE));
            JSONObject portable = new JSONObject(state.toString());
            portable.remove("githubToken");
            portable.remove(GoogleAccount.FIELD);
            portable.remove("driveSync");
            zip.write(portable.toString().getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            long size = 0;
            for (String path : attachments(state)) {
                size += new File(folder, path).length();
                if (size > MAX_ARCHIVE) throw new IOException("The records and files are too large for one backup.");
                zip.putNextEntry(new ZipEntry(path));
                zip.write(readFile(new File(folder, path), MAX_FILE));
                zip.closeEntry();
            }
        }
    }

    synchronized void restore(InputStream source, char[] passphrase) throws Exception {
        BufferedInputStream buffered = new BufferedInputStream(source, 16);
        buffered.mark(MAGIC.length);
        byte[] header = new byte[MAGIC.length];
        int read = 0;
        while (read < header.length) {
            int count = buffered.read(header, read, header.length - read);
            if (count < 0) break;
            read += count;
        }
        if (read == MAGIC.length && Arrays.equals(MAGIC, header)) {
            if (passphrase == null || passphrase.length == 0) {
                throw new IOException("Enter the backup passphrase.");
            }
            restoreLegacyEncrypted(buffered, passphrase);
            return;
        }
        buffered.reset();
        restorePlainZip(buffered);
    }

    private void restorePlainZip(InputStream source) throws Exception {
        File staged = newFolder();
        try {
            Set<String> files = new HashSet<>();
            long size = 0;
            try (ZipInputStream zip = new ZipInputStream(source)) {
                ZipEntry entry;
                while ((entry = zip.getNextEntry()) != null) {
                    String name = entry.getName();
                    int limit = PLAIN_STATE.equals(name) ? MAX_STATE : MAX_FILE;
                    if ((!PLAIN_STATE.equals(name) && !validBlob(name)) || !files.add(name)) {
                        throw new IOException("Invalid backup entry.");
                    }
                    byte[] payload = limited(zip, limit);
                    size += payload.length;
                    if (size > MAX_ARCHIVE + MAX_STATE) throw new IOException("Backup is too large.");
                    write(new File(staged, name), payload);
                    zip.closeEntry();
                }
            }
            JSONObject restored = readState(staged);
            files.remove(PLAIN_STATE);
            if (!files.equals(attachments(restored))) throw new IOException("Backup attachments are incomplete.");
            restored.remove("githubToken");
            restored.remove(GoogleAccount.FIELD);
            restored.remove("driveSync");
            write(new File(staged, PLAIN_STATE), restored.toString().getBytes(StandardCharsets.UTF_8));
            File previous = folder;
            select(staged);
            if (previous != null) deleteFolder(previous);
        } finally {
            if (!staged.equals(folder)) deleteFolder(staged);
        }
    }

    private void restoreLegacyEncrypted(InputStream remainder, char[] passphrase) throws Exception {
        DataInputStream header = new DataInputStream(remainder);
        byte[] salt = new byte[16];
        byte[] sealed = new byte[60];
        header.readFully(salt);
        header.readFully(sealed);
        SecretKey restoredKey = new SecretKeySpec(decrypt(passwordKey(passphrase, salt), "backup-key", sealed), "AES");

        File staged = newFolder();
        try {
            Set<String> files = new HashSet<>();
            long size = 0;
            JSONObject restored = null;
            try (ZipInputStream zip = new ZipInputStream(remainder)) {
                ZipEntry entry;
                while ((entry = zip.getNextEntry()) != null) {
                    String name = entry.getName();
                    int limit = LEGACY_STATE.equals(name) ? MAX_STATE : MAX_FILE;
                    if ((!LEGACY_STATE.equals(name) && !validLegacyBlob(name)) || !files.add(name)) {
                        throw new IOException("Invalid backup entry.");
                    }
                    byte[] encrypted = limited(zip, limit + 28);
                    size += encrypted.length;
                    if (size > MAX_ARCHIVE + MAX_STATE) throw new IOException("Backup is too large.");
                    byte[] plain = decrypt(restoredKey, name, encrypted);
                    if (LEGACY_STATE.equals(name)) {
                        restored = parseState(plain);
                    } else {
                        String id = name.substring(4, 40);
                        write(new File(staged, blobName(id)), plain);
                    }
                    zip.closeEntry();
                }
            }
            if (restored == null) throw new IOException("Backup records are missing.");
            files.remove(LEGACY_STATE);
            if (!files.equals(legacyAttachments(restored))) throw new IOException("Backup attachments are incomplete.");
            restored.remove("githubToken");
            restored.remove(GoogleAccount.FIELD);
            restored.remove("driveSync");
            write(new File(staged, PLAIN_STATE), restored.toString().getBytes(StandardCharsets.UTF_8));
            File previous = folder;
            select(staged);
            if (previous != null) deleteFolder(previous);
        } finally {
            if (!staged.equals(folder)) deleteFolder(staged);
        }
    }

    private void writeState(JSONObject state) throws Exception {
        byte[] bytes = state.toString().getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_STATE) throw new IOException("The records are too large.");
        write(new File(folder, PLAIN_STATE), bytes);
    }

    private static JSONObject readState(File directory) throws Exception {
        byte[] data = readFile(new File(directory, PLAIN_STATE), MAX_STATE);
        return parseState(data);
    }

    private static JSONObject parseState(byte[] data) throws Exception {
        JSONObject state = new JSONObject(new String(data, StandardCharsets.UTF_8));
        if (state.optInt("schema") != 1 || state.optJSONArray("properties") == null) {
            throw new IOException("This backup format is not supported.");
        }
        return state;
    }

    private File newFolder() throws IOException {
        File directory = new File(root, id());
        if (!directory.mkdir()) throw new IOException("Could not create storage.");
        return directory;
    }

    private void select(File directory) throws Exception {
        write(active, directory.getName().getBytes(StandardCharsets.US_ASCII));
        folder = directory;
    }

    private static SecretKey deviceKey() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        SecretKey existing = (SecretKey) store.getKey(ALIAS, null);
        if (existing != null) return existing;
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
        return generator.generateKey();
    }

    private static SecretKey passwordKey(char[] passphrase, byte[] salt) throws Exception {
        PBEKeySpec spec = new PBEKeySpec(passphrase, salt, 600_000, 256);
        try {
            byte[] key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
            return new SecretKeySpec(key, "AES");
        } finally {
            spec.clearPassword();
        }
    }

    private static byte[] decrypt(SecretKey key, String name, byte[] input) throws Exception {
        if (input.length < 28) throw new IOException("Encrypted file is incomplete.");
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, input, 0, 12));
        cipher.updateAAD(name.getBytes(StandardCharsets.US_ASCII));
        return cipher.doFinal(input, 12, input.length - 12);
    }

    private static void write(File path, byte[] bytes) throws Exception {
        write(new AtomicFile(path), bytes);
    }

    private static void write(AtomicFile file, byte[] bytes) throws Exception {
        FileOutputStream output = file.startWrite();
        try {
            output.write(bytes);
            file.finishWrite(output);
        } catch (Exception error) {
            file.failWrite(output);
            throw error;
        }
    }

    static byte[] limited(InputStream input, int limit) throws IOException {
        try (ByteArrayOutputStream result = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[16384];
            int read;
            while ((read = input.read(buffer)) != -1) {
                if (read > limit - result.size()) throw new IOException("The file exceeds the supported size.");
                result.write(buffer, 0, read);
            }
            return result.toByteArray();
        }
    }

    private static byte[] readFile(File path, int limit) throws IOException {
        try (InputStream input = new AtomicFile(path).openRead()) {
            return limited(input, limit);
        }
    }

    static String id() { return UUID.randomUUID().toString(); }

    private static boolean validId(String id) {
        return id != null && id.matches("[0-9a-f-]{36}");
    }

    private static String blobName(String id) { return "doc-" + id + ".raw"; }

    private static String legacyBlobName(String id) { return "doc-" + id + ".bin"; }

    private static boolean validBlob(String name) {
        return name.length() == 44 && name.startsWith("doc-") && name.endsWith(".raw")
                && validId(name.substring(4, 40));
    }

    private static boolean validLegacyBlob(String name) {
        return name.length() == 44 && name.startsWith("doc-") && name.endsWith(".bin")
                && validId(name.substring(4, 40));
    }

    private static Set<String> attachments(JSONObject state) {
        Set<String> found = new HashSet<>();
        for (String id : attachmentIds(state)) found.add(blobName(id));
        return found;
    }

    private static Set<String> legacyAttachments(JSONObject state) {
        Set<String> found = new HashSet<>();
        for (String id : attachmentIds(state)) found.add(legacyBlobName(id));
        return found;
    }

    private static void collectIds(Object value, Set<String> found) {
        if (value instanceof JSONObject object) {
            String id = object.optString("blob");
            if (validId(id)) found.add(id);
            object.keys().forEachRemaining(key -> collectIds(object.opt(key), found));
        } else if (value instanceof JSONArray array) {
            for (int i = 0; i < array.length(); i++) collectIds(array.opt(i), found);
        }
    }

    private static void deleteFolder(File directory) {
        File[] children = directory.listFiles();
        if (children != null) for (File child : children) child.delete();
        directory.delete();
    }
}
