package com.sanmeetsharma.rentals;

import android.accounts.Account;
import android.app.AlertDialog;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;

import com.google.android.gms.auth.api.identity.AuthorizationRequest;
import com.google.android.gms.auth.api.identity.AuthorizationResult;
import com.google.android.gms.auth.api.identity.Identity;

import org.json.JSONObject;

import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

final class DriveSyncUi {
    private static final int CONSENT = 315;
    private static final long POLL_MILLIS = 4_000;
    private static final long DEBOUNCE_MILLIS = 150;
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    private static final DateTimeFormatter CHECKED = DateTimeFormatter.ofPattern("d MMM, h:mm a", Locale.ENGLISH)
            .withZone(Ledger.INDIA);

    private record Request(String account, SyncMerge.Preference preference, boolean manual) {}

    private final MainActivity app;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private Request working;
    private boolean active;
    private boolean showSyncing;
    private boolean queued;
    private boolean conflict;
    private String status = "";
    private String tokenAccount = "";
    private String cachedToken = "";

    private final Runnable automatic = () -> sync(false, SyncMerge.Preference.ASK, false);
    private final Runnable poll = this::pollTick;

    DriveSyncUi(MainActivity app) { this.app = app; }

    private void pollTick() {
        if (active && signedIn() && app.canAccess()) sync(false, SyncMerge.Preference.ASK, false);
    }

    void settings() {
        app.section("Google account", "", null);
        String email = accountEmail();
        if (email.isEmpty()) {
            app.card("Sync with your Google account",
                    "Sign in to back up and automatically sync properties, rent, bills and files across your devices.",
                    "", null);
            app.action("Sign in with Google", () -> app.googleAccount().requireAccount(null));
            String signInError = app.googleAccount().lastError();
            if (!signInError.isEmpty()) app.info(signInError);
            return;
        }
        JSONObject config = config();
        String checked = config == null ? "" : config.optString("checked");
        String description = working != null && showSyncing ? "Syncing automatically…"
                : checked.isEmpty() ? "Signed in · Auto-sync active"
                : "Signed in · Auto-sync active · Last synced " + CHECKED.format(Instant.parse(checked));
        Runnable retryIfNeeded = !status.isEmpty() && !"Synced.".equals(status)
                ? () -> sync(true, SyncMerge.Preference.ASK, true)
                : null;
        app.card(email, description, "", retryIfNeeded, "Sign out", this::signOut);
        if (conflict) app.action("Resolve conflicting edits", this::resolve);
        if (!status.isEmpty() && !"Synced.".equals(status)) app.info(status);
    }

    boolean hasConflict() { return conflict; }

    void onSignedIn(String account, String token) {
        tokenAccount = account;
        cachedToken = token;
        handler.removeCallbacks(automatic);
        sync(true, SyncMerge.Preference.ASK, true);
    }

    void foreground() {
        active = true;
        handler.removeCallbacks(poll);
        if (!signedIn() || !app.canAccess()) return;
        sync(false, SyncMerge.Preference.ASK, false);
        handler.postDelayed(poll, POLL_MILLIS);
    }

    void changed() {
        if (!signedIn()) return;
        handler.removeCallbacks(automatic);
        handler.postDelayed(automatic, DEBOUNCE_MILLIS);
    }

    void stopped() {
        active = false;
        handler.removeCallbacks(poll);
    }

    boolean result(int request, int result, Intent data) {
        if (request == CONSENT) {
            Request current = working;
            if (current == null) return true;
            if (result != MainActivity.RESULT_OK || data == null) {
                finish(current, false, "Google Drive access was cancelled.", false, false);
                return true;
            }
            try {
                authorized(current, Identity.getAuthorizationClient(app).getAuthorizationResultFromIntent(data), false);
            } catch (Exception error) {
                finish(current, false, "Could not authorize Google Drive. Check the app’s Android OAuth setup.", false, false);
            }
            return true;
        }
        return false;
    }

    private String accountEmail() {
        return app.state == null ? "" : app.state.optString(GoogleAccount.FIELD);
    }

    private boolean signedIn() {
        return !accountEmail().isEmpty();
    }

    private JSONObject config() {
        return app.state == null ? null : app.state.optJSONObject("driveSync");
    }

    private void sync(boolean manual, SyncMerge.Preference preference, boolean highlightProgress) {
        if (app.vault == null) return;
        String account = accountEmail();
        if (account.isEmpty()) return;
        if (working != null) {
            if (!manual) queued = true;
            else app.notice("Google sync is already running.");
            return;
        }
        if (!manual && conflict) return;
        start(new Request(account, preference, manual), highlightProgress);
    }

    private void start(Request request, boolean highlightProgress) {
        if (working != null) return;
        if (request.account.equals(tokenAccount) && !cachedToken.isEmpty()) {
            working = request;
            showSyncing = highlightProgress;
            if (highlightProgress) {
                status = "";
                if (app.canAccess() && app.tab == 3) app.driveSyncRefreshed(false);
            }
            executeSync(request, cachedToken, false);
            return;
        }
        if (!app.canAccess()) return;
        working = request;
        showSyncing = highlightProgress;
        if (highlightProgress) {
            status = "";
            if (app.tab == 3) app.driveSyncRefreshed(false);
        }
        requestToken(request, false);
    }

    private void requestToken(Request request, boolean fallbackRetry) {
        AuthorizationRequest authorization = AuthorizationRequest.builder()
                .setAccount(new Account(request.account, "com.google"))
                .setRequestedScopes(GoogleAccountUi.SCOPES).build();
        Identity.getAuthorizationClient(app).authorize(authorization)
                .addOnSuccessListener(result -> app.afterUnlock(() -> authorized(request, result, true)))
                .addOnFailureListener(error -> {
                    String message = fallbackRetry
                            ? "Google Drive access expired. Tap above or sign in again to reconnect."
                            : "Google Drive authorization is unavailable. Check the app’s Android OAuth setup.";
                    if (app.isFinishing() || app.isDestroyed()) return;
                    if (app.canAccess()) finish(request, false, message, false, false);
                    else app.afterUnlock(() -> finish(request, false, message, false, false));
                });
    }

    private void authorized(Request request, AuthorizationResult result, boolean fromAuthorize) {
        if (working != request) return;
        if (result.hasResolution()) {
            if (!request.manual || result.getPendingIntent() == null || !app.canAccess()) {
                finish(request, false, "Tap your Google account card to approve Drive auto-sync.", false, false);
                return;
            }
            try {
                app.startIntentSenderForResult(result.getPendingIntent().getIntentSender(), CONSENT, null, 0, 0, 0);
            } catch (Exception error) {
                finish(request, false, "Could not open the Google Drive permission screen.", false, false);
            }
            return;
        }
        String token = result.getAccessToken();
        if (token == null || token.isEmpty()) {
            finish(request, false, "Google Drive access is unavailable.", false, false);
            return;
        }
        tokenAccount = request.account;
        cachedToken = token;
        executeSync(request, token, fromAuthorize);
    }

    private void executeSync(Request request, String token, boolean refreshedToken) {
        Vault vault = app.vault;
        if (vault == null) {
            app.runOnUiThread(() -> finish(request, false, "Storage is unavailable.", false, false));
            return;
        }
        IO.execute(() -> {
            boolean updated = false;
            boolean conflicting = false;
            boolean retry = false;
            String message;
            try {
                updated = new DriveSync(new DriveSyncStore(token), vault)
                        .synchronize(request.account, request.preference);
                message = "Synced.";
            } catch (DriveSync.Changed error) {
                message = "New edits are waiting to sync.";
                retry = true;
            } catch (SyncMerge.Conflict error) {
                message = error.getMessage();
                conflicting = true;
            } catch (DriveSync.UserError error) {
                message = error.getMessage();
            } catch (DriveSyncStore.AccessExpired error) {
                if (!refreshedToken) {
                    app.runOnUiThread(() -> {
                        if (working != request || app.isFinishing() || app.isDestroyed()) return;
                        cachedToken = "";
                        if (app.canAccess()) {
                            requestToken(request, true);
                        } else {
                            finish(request, false, "Google Drive access expired. Tap above or reopen Rentals to reconnect.", false, false);
                        }
                    });
                    return;
                }
                message = "Google Drive access expired. Tap above or sign in again to reconnect.";
            } catch (Exception error) {
                message = "Waiting for connection to finish Google auto-sync.";
            }
            boolean recordsUpdated = updated;
            boolean hasConflict = conflicting;
            boolean tryAgain = retry;
            String outcome = message;
            app.runOnUiThread(() -> finish(request, recordsUpdated, outcome, hasConflict, tryAgain));
        });
    }

    private void finish(Request request, boolean updated, String outcome, boolean conflicting, boolean retry) {
        if (working != request) return;
        String previousStatus = status;
        boolean previousConflict = conflict;
        working = null;
        showSyncing = false;
        status = outcome;
        conflict = conflicting;

        boolean shouldRefreshUi = updated || request.manual || conflicting != previousConflict
                || (!outcome.equals(previousStatus) && !"Synced.".equals(outcome));
        if (shouldRefreshUi || request.manual) {
            app.afterUnlock(() -> {
                if (shouldRefreshUi) app.driveSyncRefreshed(updated);
                if (request.manual) app.notice(outcome);
            });
        }

        boolean pending = queued;
        queued = false;
        if (retry || pending) changed();
        if (active && signedIn()) {
            handler.removeCallbacks(poll);
            handler.postDelayed(poll, POLL_MILLIS);
        }
    }

    private void resolve() {
        app.showPrivateDialog(new AlertDialog.Builder(app).setTitle("Resolve conflicting edits")
                .setMessage("Choose which saved values to keep where phones changed the same field. Changes to other fields are merged.")
                .setPositiveButton("Keep newer values", (dialog, which) -> sync(true, SyncMerge.Preference.LATER, true))
                .setNeutralButton("Keep earlier values", (dialog, which) -> sync(true, SyncMerge.Preference.EARLIER, true))
                .setNegativeButton("Cancel", null));
    }

    void signOut() { disconnect(); }

    private void disconnect() {
        if (working != null) {
            app.notice("Wait for the current sync to finish.");
            return;
        }
        String message = "This device will stop syncing and keep a local copy of your records. Other signed-in devices will continue to sync.";
        app.showPrivateDialog(new AlertDialog.Builder(app).setTitle("Sign out of Google on this phone?")
                .setMessage(message)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Sign out", (dialog, which) -> {
                    try {
                        tokenAccount = "";
                        cachedToken = "";
                        conflict = false;
                        status = "";
                        stopped();
                        handler.removeCallbacks(automatic);
                        app.mutate(root -> {
                            root.remove("driveSync");
                            root.remove(GoogleAccount.FIELD);
                        });
                    } catch (Exception error) {
                        app.notice("Could not sign out.");
                    }
                }));
    }
}
