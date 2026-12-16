package com.sanmeetsharma.rentals;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import javax.net.ssl.HttpsURLConnection;

final class DriveSyncStore implements DriveSync.Store {
    record Entry(String fileId, String id, String kind, String vaultId, List<String> parents, String created) {}

    static final class AccessExpired extends IOException {}

    private static final String API = "https://www.googleapis.com/drive/v3/files";
    private static final String UPLOAD = "https://www.googleapis.com/upload/drive/v3/files";
    private static final String FIELDS = "id,name,appProperties,createdTime";
    private static final String MARKER = "sync-v2";
    private static final int MULTIPART_LIMIT = 5 * 1024 * 1024;
    private final String token;

    DriveSyncStore(String token) { this.token = token; }

    @Override public List<Entry> entries() throws Exception {
        List<Entry> entries = new ArrayList<>();
        String page = "";
        do {
            String query = "trashed = false and appProperties has { key='rentals' and value='" + MARKER + "' }";
            String address = API + "?spaces=appDataFolder&pageSize=100&fields="
                    + encode("nextPageToken,files(" + FIELDS + ")") + "&q=" + encode(query);
            if (!page.isEmpty()) address += "&pageToken=" + encode(page);
            JSONObject response = new JSONObject(new String(get(address, 512 * 1024), StandardCharsets.UTF_8));
            for (JSONObject file : Ledger.rows(response, "files")) entries.add(parse(file));
            page = response.optString("nextPageToken");
        } while (!page.isEmpty());
        return entries;
    }

    @Override public byte[] download(Entry entry, int limit) throws Exception {
        return get(API + "/" + encode(entry.fileId) + "?alt=media", limit);
    }

    @Override public Entry upload(String id, String kind, String vaultId, List<String> parents, byte[] payload)
            throws Exception {
        String mime = DriveSync.REVISION.equals(kind) ? "application/json" : "application/octet-stream";
        JSONObject properties = new JSONObject().put("rentals", MARKER).put("kind", kind).put("vault", vaultId);
        if (!parents.isEmpty()) properties.put("parent", parents.get(0));
        if (parents.size() > 1) properties.put("mergeParent", parents.get(1));
        JSONObject metadata = new JSONObject().put("name", id).put("parents", new JSONArray().put("appDataFolder"))
                .put("mimeType", mime).put("appProperties", properties);
        if (payload.length > MULTIPART_LIMIT) return uploadLarge(metadata, payload, mime);
        String boundary = UUID.randomUUID().toString();
        byte[] prefix = ("--" + boundary + "\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n"
                + metadata + "\r\n--" + boundary + "\r\nContent-Type: " + mime + "\r\n\r\n")
                .getBytes(StandardCharsets.UTF_8);
        byte[] suffix = ("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.US_ASCII);
        HttpsURLConnection connection = connect("POST", UPLOAD + "?uploadType=multipart&fields=" + encode(FIELDS));
        connection.setDoOutput(true);
        connection.setRequestProperty("Content-Type", "multipart/related; boundary=" + boundary);
        connection.setFixedLengthStreamingMode(prefix.length + payload.length + suffix.length);
        try {
            try (var output = connection.getOutputStream()) {
                output.write(prefix);
                output.write(payload);
                output.write(suffix);
            }
            return parse(new JSONObject(new String(read(connection, 16 * 1024), StandardCharsets.UTF_8)));
        } finally {
            connection.disconnect();
        }
    }

    private Entry uploadLarge(JSONObject metadata, byte[] payload, String mime) throws Exception {
        HttpsURLConnection begin = connect("POST", UPLOAD + "?uploadType=resumable&fields=" + encode(FIELDS));
        String session;
        try {
            byte[] json = metadata.toString().getBytes(StandardCharsets.UTF_8);
            begin.setDoOutput(true);
            begin.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            begin.setRequestProperty("X-Upload-Content-Type", mime);
            begin.setRequestProperty("X-Upload-Content-Length", Integer.toString(payload.length));
            begin.setFixedLengthStreamingMode(json.length);
            try (var output = begin.getOutputStream()) { output.write(json); }
            checkStatus(begin);
            session = begin.getHeaderField("Location");
        } finally {
            begin.disconnect();
        }
        if (session == null) throw new IOException("Drive did not start an upload.");
        URL url = new URL(session);
        if (!"https".equals(url.getProtocol()) || !"www.googleapis.com".equals(url.getHost())
                || (url.getPort() != -1 && url.getPort() != 443)) {
            throw new IOException("Drive returned an unexpected upload address.");
        }
        HttpsURLConnection upload = connect("PUT", session);
        upload.setDoOutput(true);
        upload.setReadTimeout(60_000);
        upload.setRequestProperty("Content-Type", mime);
        upload.setFixedLengthStreamingMode(payload.length);
        try {
            try (var output = upload.getOutputStream()) { output.write(payload); }
            return parse(new JSONObject(new String(read(upload, 16 * 1024), StandardCharsets.UTF_8)));
        } finally {
            upload.disconnect();
        }
    }

    private byte[] get(String address, int limit) throws Exception {
        HttpsURLConnection connection = connect("GET", address);
        try {
            return read(connection, limit);
        } finally {
            connection.disconnect();
        }
    }

    private HttpsURLConnection connect(String method, String address) throws Exception {
        HttpsURLConnection connection = (HttpsURLConnection) new URL(address).openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setRequestMethod(method);
        connection.setConnectTimeout(15_000);
        connection.setReadTimeout(30_000);
        connection.setRequestProperty("Authorization", "Bearer " + token);
        connection.setUseCaches(false);
        return connection;
    }

    private static byte[] read(HttpsURLConnection connection, int limit) throws Exception {
        checkStatus(connection);
        try (InputStream input = connection.getInputStream()) {
            return Vault.limited(input, limit);
        }
    }

    private static void checkStatus(HttpsURLConnection connection) throws Exception {
        int status = connection.getResponseCode();
        if (status == 401) throw new AccessExpired();
        if (status < 200 || status >= 300) throw new IOException("Google Drive returned HTTP " + status);
    }

    private static Entry parse(JSONObject file) throws Exception {
        JSONObject props = file.getJSONObject("appProperties");
        List<String> parents = new ArrayList<>();
        if (props.has("parent")) parents.add(props.getString("parent"));
        if (props.has("mergeParent")) parents.add(props.getString("mergeParent"));
        return new Entry(file.getString("id"), file.getString("name"), props.getString("kind"), props.getString("vault"),
                List.copyOf(parents), file.getString("createdTime"));
    }

    private static String encode(String value) throws java.io.UnsupportedEncodingException {
        return URLEncoder.encode(value, "UTF-8");
    }
}
