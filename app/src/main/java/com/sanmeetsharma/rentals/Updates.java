package com.sanmeetsharma.rentals;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.net.Uri;
import androidx.core.content.FileProvider;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.*;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;

import javax.net.ssl.HttpsURLConnection;

final class Updates {
    private static final String API = "https://api.github.com/repos/sanmeetsharma/Rentals";
    private static final int MAX_APK = 100 * 1024 * 1024;

    record Release(long id, String version, String digest, long size) {}

    private Updates() {}

    static Release latest(String token) throws Exception {
        HttpsURLConnection connection = connect(new URL(API + "/releases/latest"), token, "application/vnd.github+json");
        try {
            int status = connection.getResponseCode();
            if (status == 401 || status == 403 || status == 404) {
                throw new IOException("GitHub could not open the release. Check your read-only token and release access.");
            }
            if (status != 200) throw new IOException("GitHub returned HTTP " + status + ".");
            try (InputStream input = connection.getInputStream()) {
                JSONObject data = new JSONObject(new String(Vault.limited(input, 1024 * 1024), StandardCharsets.UTF_8));
                JSONArray assets = data.getJSONArray("assets");
                for (int i = 0; i < assets.length(); i++) {
                    JSONObject asset = assets.getJSONObject(i);
                    if ("Rentals.apk".equals(asset.optString("name"))) {
                        return new Release(asset.getLong("id"), data.getString("tag_name"),
                                asset.optString("digest"), asset.getLong("size"));
                    }
                }
                throw new IOException("The latest release has no Rentals.apk.");
            }
        } finally {
            connection.disconnect();
        }
    }

    static File download(Context context, Release release, String token) throws Exception {
        if (!release.digest().matches("sha256:[a-f0-9]{64}") || release.size() <= 0 || release.size() > MAX_APK) {
            throw new IOException("The release did not provide a valid APK checksum and size.");
        }
        File directory = new File(context.getCacheDir(), "updates");
        if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException("Could not prepare the update.");
        File staged = new File(directory, "Rentals.apk");
        HttpsURLConnection connection = connect(new URL(API + "/releases/assets/" + release.id()),
                token, "application/octet-stream");
        boolean verified = false;
        try {
            int status = connection.getResponseCode();
            if (status == 302 || status == 307) {
                URL download = new URL(connection.getHeaderField("Location"));
                if (!"https".equals(download.getProtocol()) || !("release-assets.githubusercontent.com".equals(download.getHost())
                        || "objects.githubusercontent.com".equals(download.getHost()))) {
                    throw new IOException("Unexpected GitHub download address.");
                }
                connection.disconnect();
                connection = connect(download, "", "application/octet-stream");
                status = connection.getResponseCode();
            }
            if (status != 200) throw new IOException("Download failed with HTTP " + status + ".");
            verifyDownload(connection, staged, release);
            verifyPackage(context, staged);
            verified = true;
            return staged;
        } finally {
            connection.disconnect();
            if (!verified) staged.delete();
        }
    }

    private static void verifyDownload(HttpsURLConnection connection, File staged, Release release) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        long total = 0;
        try (InputStream input = connection.getInputStream(); OutputStream output = new FileOutputStream(staged)) {
            byte[] buffer = new byte[32 * 1024];
            int count;
            while ((count = input.read(buffer)) != -1) {
                total += count;
                if (total > release.size()) throw new IOException("The APK is larger than the published asset.");
                digest.update(buffer, 0, count);
                output.write(buffer, 0, count);
            }
        }
        StringBuilder hex = new StringBuilder("sha256:");
        for (byte value : digest.digest()) hex.append(String.format(Locale.ROOT, "%02x", value & 0xff));
        if (total != release.size() || !release.digest().contentEquals(hex)) throw new IOException("APK checksum failed.");
    }

    private static void verifyPackage(Context context, File apk) throws Exception {
        PackageManager pm = context.getPackageManager();
        int flags = PackageManager.GET_SIGNING_CERTIFICATES;
        PackageInfo current = pm.getPackageInfo(context.getPackageName(), flags);
        PackageInfo next = pm.getPackageArchiveInfo(apk.getAbsolutePath(), flags);
        if (next == null || !current.packageName.equals(next.packageName) || next.signingInfo == null
                || !signers(current).equals(signers(next))) throw new IOException("The APK has a different app ID or signing key.");
        if (next.getLongVersionCode() <= current.getLongVersionCode()) throw new IOException("You already have this version or newer.");
    }

    private static HashSet<Signature> signers(PackageInfo info) {
        return new HashSet<>(Arrays.asList(info.signingInfo.getApkContentsSigners()));
    }

    static Intent installer(Context context, File apk) {
        Uri uri = FileProvider.getUriForFile(context, context.getPackageName() + ".updates", apk);
        return new Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
    }

    private static HttpsURLConnection connect(URL url, String token, String accept) throws IOException {
        HttpsURLConnection connection = (HttpsURLConnection) url.openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(15_000);
        connection.setReadTimeout(25_000);
        connection.setRequestProperty("Accept", accept);
        connection.setRequestProperty("User-Agent", "Rentals-Android");
        if (!token.isEmpty()) {
            connection.setRequestProperty("Authorization", "Bearer " + token);
            connection.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
        }
        return connection;
    }
}
