package com.sanmeetsharma.rentals;

import android.accounts.Account;
import android.accounts.AccountManager;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.os.Bundle;

import com.google.android.gms.auth.api.identity.AuthorizationRequest;
import com.google.android.gms.auth.api.identity.AuthorizationResult;
import com.google.android.gms.auth.api.identity.Identity;
import com.google.android.gms.common.api.ApiException;
import com.google.android.gms.common.api.Scope;

import org.json.JSONObject;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

final class GoogleAccountUi {
    static final List<Scope> SCOPES = Arrays.asList(
            new Scope("openid"),
            new Scope("email"),
            new Scope("https://www.googleapis.com/auth/drive.appdata")
    );

    private static final int PICK_ACCOUNT = 316;
    private static final int IDENTITY_CONSENT = 317;
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    private static final String GOOGLE = "com.google";

    private final MainActivity app;
    private boolean choosing;
    private boolean consentPending;
    private String authorizing = "";
    private String lastError = "";
    private Consumer<String> onSignIn;

    GoogleAccountUi(MainActivity app, Bundle saved) {
        this.app = app;
        if (saved != null) {
            choosing = saved.getBoolean("choosingGoogleAccount");
            authorizing = saved.getString("googleIdentityConsent", "");
            consentPending = !authorizing.isEmpty();
        }
    }

    void saveState(Bundle out) {
        out.putBoolean("choosingGoogleAccount", choosing);
        if (consentPending) out.putString("googleIdentityConsent", authorizing);
    }

    String lastError() { return lastError; }

    void requireAccount(Consumer<String> callback) {
        String email = email();
        if (!email.isEmpty()) {
            if (callback != null) callback.accept(email);
            return;
        }
        if (choosing || !authorizing.isEmpty()) {
            app.notice("Google sign-in is already in progress.");
            return;
        }
        lastError = "";
        onSignIn = callback;
        choosing = true;
        Intent chooser = AccountManager.newChooseAccountIntent(null, null, new String[]{GOOGLE},
                "Choose a Google account for Rentals", null, null, null);
        try {
            app.startActivityForResult(chooser, PICK_ACCOUNT);
        } catch (RuntimeException error) {
            choosing = false;
            onSignIn = null;
            showError("Google account picker is unavailable on this device.", false);
        }
    }

    boolean result(int request, int result, Intent data) {
        if (request == PICK_ACCOUNT) {
            if (!choosing) return true;
            choosing = false;
            if (result != MainActivity.RESULT_OK) {
                clear();
                return true;
            }
            String account = data == null ? null : data.getStringExtra(AccountManager.KEY_ACCOUNT_NAME);
            if (account == null || account.trim().isEmpty()) {
                clear();
                showError("Android did not return a Google account.", false);
            } else {
                authorize(account);
            }
            return true;
        }
        if (request == IDENTITY_CONSENT) {
            consentPending = false;
            if (authorizing.isEmpty()) return true;
            if (result != MainActivity.RESULT_OK || data == null) {
                clear();
                lastError = "Google sign-in was cancelled.";
                if (app.canAccess()) app.refresh();
                return true;
            }
            try {
                authorized(authorizing, Identity.getAuthorizationClient(app).getAuthorizationResultFromIntent(data));
            } catch (Exception error) {
                handleAuthException(error);
            }
            return true;
        }
        return false;
    }

    private String email() {
        return app.state == null ? "" : app.state.optString(GoogleAccount.FIELD);
    }

    private void authorize(String account) {
        authorizing = account;
        AuthorizationRequest request = AuthorizationRequest.builder()
                .setAccount(new Account(account, GOOGLE))
                .setRequestedScopes(SCOPES).build();
        try {
            Identity.getAuthorizationClient(app).authorize(request)
                    .addOnSuccessListener(result -> app.afterUnlock(() -> authorized(account, result)))
                    .addOnFailureListener(error -> app.afterUnlock(() -> handleAuthException(error)));
        } catch (RuntimeException error) {
            clear();
            showError("Google sign-in is unavailable on this device.", false);
        }
    }

    private void authorized(String account, AuthorizationResult result) {
        if (!account.equals(authorizing)) return;
        if (result.hasResolution() && result.getPendingIntent() != null) {
            try {
                consentPending = true;
                app.startIntentSenderForResult(result.getPendingIntent().getIntentSender(), IDENTITY_CONSENT, null, 0, 0, 0);
            } catch (Exception error) {
                clear();
                showError("Could not open the Google permission screen.", false);
            }
            return;
        }
        String token = result.getAccessToken();
        if (token == null || token.isEmpty()) {
            clear();
            showError("Google did not grant access to your account and Drive sync.", true);
            return;
        }
        IO.execute(() -> {
            try {
                String email = GoogleAccount.verify(token, account);
                app.runOnUiThread(() -> app.afterUnlock(() -> complete(account, email, token)));
            } catch (Exception error) {
                String reason = error.getMessage();
                app.runOnUiThread(() -> app.afterUnlock(() -> {
                    clear();
                    showError(reason == null || reason.isEmpty()
                            ? "Could not verify your Google account. Check your connection and try again."
                            : reason, false);
                }));
            }
        });
    }

    private void handleAuthException(Throwable error) {
        clear();
        if (error instanceof ApiException api) {
            int code = api.getStatusCode();
            if (code == 7 || code == 15) {
                showError("Could not reach Google (code " + code + "). Check your internet connection and try again.", false);
                return;
            }
            showError("Google OAuth failed (code " + code + "). Register this app in Google Cloud Console to enable Sign in with Google.", true);
            return;
        }
        String message = error.getMessage();
        showError(message == null || message.isEmpty()
                ? "Google sign-in failed. Check this app's Google Cloud OAuth setup."
                : message, true);
    }

    private void complete(String account, String email, String token) {
        if (!account.equals(authorizing)) return;
        Consumer<String> callback = onSignIn;
        clear();
        lastError = "";
        try {
            app.mutate(root -> {
                JSONObject drive = root.optJSONObject("driveSync");
                if (drive != null && !email.equalsIgnoreCase(drive.optString("account"))) {
                    root.remove("driveSync");
                }
                root.put(GoogleAccount.FIELD, email);
            });
            app.driveSync().onSignedIn(email, token);
            if (callback != null) callback.accept(email);
        } catch (IllegalArgumentException error) {
            showError(error.getMessage(), false);
        } catch (Exception error) {
            showError("Could not save your Google sign-in.", false);
        }
    }

    private void showError(String message, boolean includeOAuthSetup) {
        lastError = message;
        if (app.canAccess()) app.refresh();
        if (!includeOAuthSetup) {
            app.showPrivateDialog(new AlertDialog.Builder(app)
                    .setTitle("Google sign-in failed")
                    .setMessage(message)
                    .setPositiveButton("OK", null));
            return;
        }
        String sha1 = signingSha1();
        String details = message
                + "\n\n1. Enable Google Drive API in your Google Cloud project and configure the OAuth consent screen (add your Gmail under Test users if in Testing)."
                + "\n2. Create an Android OAuth client for package:\n" + app.getPackageName()
                + (sha1.isEmpty() ? "" : "\n3. Certificate SHA-1:\n" + sha1);
        AlertDialog.Builder dialog = new AlertDialog.Builder(app)
                .setTitle("Google Cloud setup needed")
                .setMessage(details)
                .setNegativeButton("Close", null);
        if (!sha1.isEmpty()) {
            dialog.setPositiveButton("Copy SHA-1", (d, w) -> {
                ClipboardManager clipboard = app.getSystemService(ClipboardManager.class);
                if (clipboard != null) {
                    clipboard.setPrimaryClip(ClipData.newPlainText("Rentals SHA-1", sha1));
                    app.notice("SHA-1 copied.");
                }
            });
        }
        app.showPrivateDialog(dialog);
    }

    private String signingSha1() {
        try {
            PackageInfo info = app.getPackageManager().getPackageInfo(
                    app.getPackageName(), PackageManager.GET_SIGNING_CERTIFICATES);
            if (info.signingInfo == null) return "";
            Signature[] signers = info.signingInfo.getApkContentsSigners();
            if (signers == null || signers.length == 0) return "";
            return GoogleAccount.sha1Fingerprint(signers[0].toByteArray());
        } catch (Exception ignored) {
            return "";
        }
    }

    private void clear() {
        choosing = false;
        consentPending = false;
        authorizing = "";
        onSignIn = null;
    }
}
