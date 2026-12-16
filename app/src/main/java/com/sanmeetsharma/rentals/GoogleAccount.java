package com.sanmeetsharma.rentals;

import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;

import javax.net.ssl.HttpsURLConnection;

final class GoogleAccount {
    static final String FIELD = "googleAccount";
    private static final String USER_INFO = "https://openidconnect.googleapis.com/v1/userinfo";

    private GoogleAccount() {}

    static String verify(String token, String selected) throws Exception {
        HttpsURLConnection connection = (HttpsURLConnection) new URL(USER_INFO).openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(10_000);
        connection.setReadTimeout(10_000);
        connection.setUseCaches(false);
        connection.setRequestProperty("Authorization", "Bearer " + token);
        connection.setRequestProperty("Accept", "application/json");
        try {
            int status = connection.getResponseCode();
            if (status != 200) throw new IOException("Google account verification failed (HTTP " + status + ").");
            try (InputStream input = connection.getInputStream()) {
                JSONObject user = new JSONObject(new String(Vault.limited(input, 64 * 1024), StandardCharsets.UTF_8));
                return verifiedEmail(user, selected);
            }
        } finally {
            connection.disconnect();
        }
    }

    static String verifiedEmail(JSONObject user, String selected) throws IOException {
        String email = user.optString("email");
        if (user.optString("sub").isEmpty() || !user.optBoolean("email_verified")
                || email.isEmpty() || !email.equalsIgnoreCase(selected)) {
            throw new IOException("Google did not verify the selected account.");
        }
        return email;
    }

    static String sha1Fingerprint(byte[] certificateBytes) throws NoSuchAlgorithmException {
        byte[] digest = MessageDigest.getInstance("SHA-1").digest(certificateBytes);
        StringBuilder hex = new StringBuilder();
        for (int i = 0; i < digest.length; i++) {
            if (i > 0) hex.append(':');
            hex.append(String.format(Locale.ROOT, "%02X", digest[i] & 0xff));
        }
        return hex.toString();
    }
}
