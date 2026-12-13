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
import java.security.SecureRandom;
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

final class Vault {
    static final int MAX_FILE = 15 * 1024 * 1024;
    static final int MAX_STATE = 8 * 1024 * 1024;
    private static final long MAX_ARCHIVE = 512L * 1024 * 1024;
    private static final String STATE = "records.bin";
    private static final String KEY = "key.bin";
    private static final String ALIAS = "Rentals device wrapping key v1";
    private static final byte[] MAGIC = "RENTALS1".getBytes(StandardCharsets.US_ASCII);
    private static final SecureRandom RANDOM = new SecureRandom();
    private static Vault instance;

    private final File root;
    private final AtomicFile active;
    private File folder;
    private SecretKey dataKey;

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

    private Vault(Context context, boolean forRestore) throws Exception {
        root = new File(context.getNoBackupFilesDir(), "vault");
        if (!root.isDirectory() && !root.mkdirs()) throw new IOException("Could not open storage.");
        active = new AtomicFile(new File(root, "active"));
        String current;
        try {
            current = new String(active.readFully(), StandardCharsets.US_ASCII);
        } catch (FileNotFoundException missing) {
            File created = newFolder();
            SecretKey key = new SecretKeySpec(random(32), "AES");
            writeKey(created, key);
            write(new File(created, STATE), encrypt(key, STATE, initial().toString().getBytes(StandardCharsets.UTF_8)));
            select(created, key);
            return;
        }
        if (!validId(current)) throw new IOException("Invalid vault.");
        folder = new File(root, current);
        if (forRestore) return;
        byte[] wrapped = new AtomicFile(new File(folder, KEY)).readFully();
        dataKey = new SecretKeySpec(decrypt(deviceKey(), KEY, wrapped), "AES");
    }

    private static JSONObject initial() throws Exception {
        return new JSONObject().put("schema", 1).put("properties", new JSONArray())
                .put("reminders", false);
    }

    synchronized JSONObject read() throws Exception {
        return readState(folder, dataKey);
    }

    synchronized SyncView syncView() throws Exception {
        JSONObject state = read();
        JSONObject records = SyncMerge.records(state);
        return new SyncView(folder.getName(), state, records, SyncMerge.fingerprint(records), connection(state));
    }

    synchronized void rememberSync(SyncView expected, JSONObject config) throws Exception {
        JSONObject current = checkSyncView(expected);
        current.put("driveSync", config);
        writeState(current);
    }

    synchronized boolean hasSyncAttachment(SyncView expected, String id) throws Exception {
        checkSyncView(expected);
        if (!validId(id)) throw new IOException("Invalid attachment ID.");
        return new File(folder, blobName(id)).isFile();
    }

    synchronized byte[] syncAttachment(SyncView expected, String id) throws Exception {
        checkSyncView(expected);
        return attachment(id);
    }

    synchronized void stageSyncAttachment(SyncView expected, String id, byte[] data) throws Exception {
        if (hasSyncAttachment(expected, id)) return;
        if (data.length == 0 || data.length > MAX_FILE) throw new IOException("Invalid synced attachment.");
        String path = blobName(id);
        write(new File(folder, path), encrypt(dataKey, path, data));
    }

    synchronized void applySync(SyncView expected, JSONObject remote, JSONObject config) throws Exception {
        JSONObject current = checkSyncView(expected);
        if (!expected.fingerprint.equals(SyncMerge.fingerprint(SyncMerge.records(current)))) {
            throw new DriveSync.Changed();
        }
        JSONObject replacement = SyncMerge.records(remote);
        replacement.put("reminders", current.optBoolean("reminders"));
        if (current.has("githubToken")) replacement.put("githubToken", current.getString("githubToken"));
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
        for (String path : attachments(state)) ids.add(path.substring(4, path.length() - 4));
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
        write(asset, encrypt(dataKey, path, bytes));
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
        String path = blobName(id);
        return decrypt(dataKey, path, readFile(new File(folder, path), MAX_FILE + 28));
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

    synchronized void backup(OutputStream destination, char[] passphrase) throws Exception {
        JSONObject state = read();
        byte[] salt = random(16);
        byte[] key = encrypt(passwordKey(passphrase, salt), "backup-key", dataKey.getEncoded());
        destination.write(MAGIC);
        destination.write(salt);
        destination.write(key);
        try (ZipOutputStream zip = new ZipOutputStream(destination)) {
            zip.setLevel(0);
            add(zip, STATE, MAX_STATE + 28);
            long size = 0;
            for (String path : attachments(state)) {
                size += new File(folder, path).length();
                if (size > MAX_ARCHIVE) throw new IOException("This vault is too large for one backup.");
                add(zip, path, MAX_FILE + 28);
            }
        }
    }

    synchronized void restore(InputStream source, char[] passphrase) throws Exception {
        DataInputStream header = new DataInputStream(source);
        byte[] magic = new byte[MAGIC.length];
        header.readFully(magic);
        if (!Arrays.equals(MAGIC, magic)) throw new IOException("This is not a Rentals backup.");
        byte[] salt = new byte[16];
        byte[] sealed = new byte[60];
        header.readFully(salt);
        header.readFully(sealed);
        SecretKey restoredKey = new SecretKeySpec(decrypt(passwordKey(passphrase, salt), "backup-key", sealed), "AES");

        File staged = newFolder();
        try {
            Set<String> files = new HashSet<>();
            long size = 0;
            try (ZipInputStream zip = new ZipInputStream(source)) {
                ZipEntry entry;
                while ((entry = zip.getNextEntry()) != null) {
                    String name = entry.getName();
                    int limit = STATE.equals(name) ? MAX_STATE : MAX_FILE;
                    if ((!STATE.equals(name) && !validBlob(name)) || !files.add(name)) {
                        throw new IOException("Invalid backup entry.");
                    }
                    byte[] encrypted = limited(zip, limit + 28);
                    size += encrypted.length;
                    if (size > MAX_ARCHIVE + MAX_STATE) throw new IOException("Backup is too large.");
                    decrypt(restoredKey, name, encrypted);
                    write(new File(staged, name), encrypted);
                    zip.closeEntry();
                }
            }
            JSONObject restored = readState(staged, restoredKey);
            files.remove(STATE);
            if (!files.equals(attachments(restored))) throw new IOException("Backup attachments are incomplete.");
            restored.remove("githubToken");
            restored.remove(GoogleAccount.FIELD);
            restored.remove("driveSync");
            write(new File(staged, STATE), encrypt(restoredKey, STATE, restored.toString().getBytes(StandardCharsets.UTF_8)));
            writeKey(staged, restoredKey);
            File previous = folder;
            select(staged, restoredKey);
            deleteFolder(previous);
        } finally {
            if (!staged.equals(folder)) deleteFolder(staged);
        }
    }

    private void add(ZipOutputStream zip, String path, int limit) throws Exception {
        zip.putNextEntry(new ZipEntry(path));
        if (STATE.equals(path)) {
            JSONObject portable = read();
            portable.remove("githubToken");
            portable.remove(GoogleAccount.FIELD);
            portable.remove("driveSync");
            zip.write(encrypt(dataKey, STATE, portable.toString().getBytes(StandardCharsets.UTF_8)));
        } else {
            zip.write(readFile(new File(folder, path), limit));
        }
        zip.closeEntry();
    }

    private void writeState(JSONObject state) throws Exception {
        byte[] bytes = state.toString().getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_STATE) throw new IOException("The records are too large.");
        write(new File(folder, STATE), encrypt(dataKey, STATE, bytes));
    }

    private static JSONObject readState(File directory, SecretKey key) throws Exception {
        byte[] data = readFile(new File(directory, STATE), MAX_STATE + 28);
        JSONObject state = new JSONObject(new String(decrypt(key, STATE, data), StandardCharsets.UTF_8));
        if (state.optInt("schema") != 1 || state.optJSONArray("properties") == null) {
            throw new IOException("This vault format is not supported.");
        }
        return state;
    }

    private void writeKey(File directory, SecretKey key) throws Exception {
        write(new File(directory, KEY), encrypt(deviceKey(), KEY, key.getEncoded()));
    }

    private File newFolder() throws IOException {
        File directory = new File(root, id());
        if (!directory.mkdir()) throw new IOException("Could not create storage.");
        return directory;
    }

    private void select(File directory, SecretKey key) throws Exception {
        write(active, directory.getName().getBytes(StandardCharsets.US_ASCII));
        folder = directory;
        dataKey = key;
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

    static SecretKey passwordKey(char[] passphrase, byte[] salt) throws Exception {
        PBEKeySpec spec = new PBEKeySpec(passphrase, salt, 600_000, 256);
        try {
            byte[] key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
            return new SecretKeySpec(key, "AES");
        } finally {
            spec.clearPassword();
        }
    }

    private static byte[] random(int size) {
        byte[] bytes = new byte[size];
        RANDOM.nextBytes(bytes);
        return bytes;
    }

    static byte[] encrypt(SecretKey key, String name, byte[] input) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key);
        cipher.updateAAD(name.getBytes(StandardCharsets.US_ASCII));
        byte[] encrypted = cipher.doFinal(input);
        byte[] output = Arrays.copyOf(cipher.getIV(), 12 + encrypted.length);
        System.arraycopy(encrypted, 0, output, 12, encrypted.length);
        return output;
    }

    static byte[] decrypt(SecretKey key, String name, byte[] input) throws Exception {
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

    private static String blobName(String id) { return "doc-" + id + ".bin"; }

    private static boolean validBlob(String name) {
        return name.length() == 44 && name.startsWith("doc-") && name.endsWith(".bin")
                && validId(name.substring(4, 40));
    }

    private static Set<String> attachments(JSONObject state) {
        Set<String> found = new HashSet<>();
        collect(state, found);
        return found;
    }

    private static void collect(Object value, Set<String> found) {
        if (value instanceof JSONObject) {
            JSONObject object = (JSONObject) value;
            String id = object.optString("blob");
            if (validId(id)) found.add(blobName(id));
            object.keys().forEachRemaining(key -> collect(object.opt(key), found));
        } else if (value instanceof JSONArray) {
            JSONArray array = (JSONArray) value;
            for (int i = 0; i < array.length(); i++) collect(array.opt(i), found);
        }
    }

    private static void deleteFolder(File directory) {
        File[] children = directory.listFiles();
        if (children != null) for (File child : children) child.delete();
        directory.delete();
    }
}
