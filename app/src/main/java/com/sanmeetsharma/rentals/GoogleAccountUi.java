package com.sanmeetsharma.rentals;

import android.accounts.Account;
import android.accounts.AccountManager;
import android.content.Intent;
import android.os.Bundle;

import com.google.android.gms.auth.api.identity.AuthorizationRequest;
import com.google.android.gms.auth.api.identity.AuthorizationResult;
import com.google.android.gms.auth.api.identity.Identity;
import com.google.android.gms.common.api.Scope;

import org.json.JSONObject;

import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

final class GoogleAccountUi {
    private static final int PICK_ACCOUNT = 316;
    private static final int IDENTITY_CONSENT = 317;
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    private static final String GOOGLE = "com.google";

    private final MainActivity app;
    private boolean choosing;
    private boolean consentPending;
    private String authorizing = "";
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

    void settings() {
        app.section("Google account", "", null);
        String email = email();
        if (email.isEmpty()) {
            app.card("Connect your Google account", "Use it to set up Drive sync across your phones.", "", null,
                    "Sign in with Google", () -> requireAccount(null));
        } else {
            app.card(email, "Signed in on this phone", "", null, "Sign out", app.driveSync()::signOut);
        }
    }

    void requireAccount(Consumer<String> callback) {
        String email = email();
        if (!email.isEmpty()) {
            if (callback != null) callback.accept(email);
            return;
        }
        if (choosing || !authorizing.isEmpty()) {
            app.notice("Google sign-in is already open.");
            return;
        }
        onSignIn = callback;
        choosing = true;
        Intent chooser = AccountManager.newChooseAccountIntent(null, null, new String[]{GOOGLE},
                "Choose a Google account for Rentals", null, null, null);
        try {
            app.startActivityForResult(chooser, PICK_ACCOUNT);
        } catch (RuntimeException error) {
            clear();
            app.notice("The Google account picker is unavailable on this device.");
        }
    }

    boolean result(int request, int result, Intent data) {
        if (request == PICK_ACCOUNT) {
            if (!choosing) return true;
            choosing = false;
            String account = result == MainActivity.RESULT_OK && data != null
                    ? data.getStringExtra(AccountManager.KEY_ACCOUNT_NAME) : null;
            if (account == null || account.trim().isEmpty()) clear();
            else authorize(account);
            return true;
        }
        if (request == IDENTITY_CONSENT) {
            consentPending = false;
            if (authorizing.isEmpty()) return true;
            if (result != MainActivity.RESULT_OK || data == null) {
                clear();
                return true;
            }
            try {
                authorized(authorizing, Identity.getAuthorizationClient(app).getAuthorizationResultFromIntent(data));
            } catch (Exception error) {
                failed("Google sign-in could not finish. Check the app’s Android OAuth setup.");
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
                .setRequestedScopes(Arrays.asList(new Scope("openid"), new Scope("email"))).build();
        try {
            Identity.getAuthorizationClient(app).authorize(request)
                    .addOnSuccessListener(result -> app.afterUnlock(() -> authorized(account, result)))
                    .addOnFailureListener(error -> app.afterUnlock(() ->
                            failed("Google sign-in is unavailable. Check the app’s Android OAuth setup.")));
        } catch (RuntimeException error) {
            failed("Google sign-in is unavailable on this device.");
        }
    }

    private void authorized(String account, AuthorizationResult result) {
        if (!account.equals(authorizing)) return;
        if (result.hasResolution() && result.getPendingIntent() != null) {
            try {
                consentPending = true;
                app.startIntentSenderForResult(result.getPendingIntent().getIntentSender(), IDENTITY_CONSENT, null, 0, 0, 0);
            } catch (Exception error) {
                failed("Could not open the Google sign-in screen.");
            }
            return;
        }
        String token = result.getAccessToken();
        if (token == null || token.isEmpty()) {
            failed("Google did not grant access to the account email.");
            return;
        }
        IO.execute(() -> {
            try {
                String email = GoogleAccount.verify(token, account);
                app.runOnUiThread(() -> app.afterUnlock(() -> complete(account, email)));
            } catch (Exception ignored) {
                app.runOnUiThread(() -> app.afterUnlock(() -> failed("Could not verify your Google account. Try signing in again.")));
            }
        });
    }

    private void complete(String account, String email) {
        if (!account.equals(authorizing)) return;
        Consumer<String> callback = onSignIn;
        clear();
        try {
            app.mutate(root -> {
                JSONObject drive = root.optJSONObject("driveSync");
                if (drive != null && !email.equalsIgnoreCase(drive.optString("account"))) {
                    throw new IllegalArgumentException("Disconnect Drive sync before switching Google accounts.");
                }
                root.put(GoogleAccount.FIELD, email);
            });
            if (callback != null && app.tab == 3) callback.accept(email);
        } catch (IllegalArgumentException error) {
            app.notice(error.getMessage());
        } catch (Exception error) {
            app.notice("Could not save your Google sign-in.");
        }
    }

    private void failed(String message) {
        clear();
        app.notice(message);
    }

    private void clear() {
        choosing = false;
        consentPending = false;
        authorizing = "";
        onSignIn = null;
    }
}
