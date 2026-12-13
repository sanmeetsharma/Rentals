package com.sanmeetsharma.rentals;

import android.accounts.Account;
import android.accounts.AccountManager;
import android.app.AlertDialog;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.widget.EditText;

import com.google.android.gms.auth.api.identity.AuthorizationRequest;
import com.google.android.gms.auth.api.identity.AuthorizationResult;
import com.google.android.gms.auth.api.identity.Identity;
import com.google.android.gms.common.api.Scope;

import org.json.JSONObject;

import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.Collections;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

final class DriveSyncUi {
    static final int ACCOUNT = 314;
    static final int CONSENT = 315;

    private static final Scope APP_DATA = new Scope("https://www.googleapis.com/auth/drive.appdata");
    private static final long POLL_MILLIS = 60_000;
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    private static final int SECRET = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD;
    private static final DateTimeFormatter CHECKED = DateTimeFormatter.ofPattern("d MMM, h:mm a", Locale.ENGLISH)
            .withZone(Ledger.INDIA);

    private record Request(String account, String passphrase, String connection, DriveSync.Mode mode,
                           SyncMerge.Preference preference, boolean manual) {}

    private final MainActivity app;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable automatic = () -> sync(false, SyncMerge.Preference.ASK);
    private final Runnable poll = this::foreground;
    private DriveSync.Mode setup;
    private Request working;
    private boolean queued;
    private boolean conflict;
    private String status = "";

    DriveSyncUi(MainActivity app) { this.app = app; }

    void settings() {
        app.section("Sync across phones", "", null);
        JSONObject config = config();
        if (config == null) {
            app.card("Start sync on this phone", "Use this phone’s records to start an encrypted vault in Google Drive.",
                    "›", () -> chooseAccount(DriveSync.Mode.START));
            app.card("Connect this phone", "Use the same Google account and sync passphrase as your first phone.",
                    "›", () -> chooseAccount(DriveSync.Mode.JOIN));
        } else {
            String checked = config.optString("checked");
            String description = config.optString("account");
            if (!checked.isEmpty()) description += "\nLast synced " + CHECKED.format(Instant.parse(checked));
            app.card("Google Drive sync", description, "", null, "Sync now", () -> sync(true, SyncMerge.Preference.ASK));
            if (conflict) app.action("Resolve conflicting edits", this::resolve);
            app.card("Disconnect this phone", "Keep the records currently on this phone.", "›", this::disconnect);
        }
        app.info(working != null ? "Syncing…" : status);
    }

    void foreground() {
        handler.removeCallbacks(poll);
        if (config() == null || !app.canAccess()) return;
        sync(false, SyncMerge.Preference.ASK);
        handler.postDelayed(poll, POLL_MILLIS);
    }

    void changed() {
        if (config() == null) return;
        handler.removeCallbacks(automatic);
        handler.postDelayed(automatic, 1_200);
    }

    void stopped() {
        handler.removeCallbacks(automatic);
        handler.removeCallbacks(poll);
    }

    boolean result(int request, int result, Intent data) {
        if (request == ACCOUNT) {
            DriveSync.Mode mode = setup;
            setup = null;
            if (result == MainActivity.RESULT_OK && data != null && mode != null) {
                String account = data.getStringExtra(AccountManager.KEY_ACCOUNT_NAME);
                if (account != null && !account.isBlank()) passphrase(account, mode);
            }
            return true;
        }
        if (request == CONSENT) {
            Request current = working;
            if (current == null) return true;
            if (result != MainActivity.RESULT_OK || data == null) {
                finish(current, false, "Google Drive access was cancelled.", false, false);
                return true;
            }
            try {
                authorized(current, Identity.getAuthorizationClient(app).getAuthorizationResultFromIntent(data));
            } catch (Exception error) {
                finish(current, false, "Could not authorize Google Drive. Check the app’s Google Cloud setup.", false, false);
            }
            return true;
        }
        return false;
    }

    private JSONObject config() {
        return app.state == null ? null : app.state.optJSONObject("driveSync");
    }

    private void chooseAccount(DriveSync.Mode mode) {
        if (working != null || setup != null) return;
        setup = mode;
        Intent chooser = AccountManager.newChooseAccountIntent(null, null, new String[]{"com.google"},
                "Choose the Google account for Rentals", null, null, null);
        try {
            app.startActivityForResult(chooser, ACCOUNT);
        } catch (RuntimeException error) {
            setup = null;
            app.notice("No Google account picker is available on this device.");
        }
    }

    private void passphrase(String account, DriveSync.Mode mode) {
        boolean start = mode == DriveSync.Mode.START;
        MainActivity.Form form = app.new Form(start ? "Start encrypted sync" : "Connect this phone");
        form.note(account);
        form.note(start ? "Choose a sync passphrase with at least 12 characters. Enter it again on each phone you connect."
                : "Enter the sync passphrase from your first phone.");
        EditText password = form.field("Sync passphrase", "", SECRET);
        EditText confirmed = start ? form.field("Confirm passphrase", "", SECRET) : null;
        form.show(start ? "Start sync" : "Connect phone", () -> {
            String passphrase = password.getText().toString();
            if (passphrase.length() < 12) throw new IllegalArgumentException("Use a sync passphrase with at least 12 characters.");
            if (confirmed != null && !passphrase.contentEquals(confirmed.getText())) {
                throw new IllegalArgumentException("The passphrases differ.");
            }
            password.getText().clear();
            if (confirmed != null) confirmed.getText().clear();
            start(new Request(account, passphrase, "", mode, SyncMerge.Preference.ASK, true));
        });
    }

    private void sync(boolean manual, SyncMerge.Preference preference) {
        if (!app.canAccess() || app.vault == null || setup != null) return;
        JSONObject config = config();
        if (config == null) return;
        if (working != null) {
            if (!manual) queued = true;
            else app.notice("Google Drive sync is already running.");
            return;
        }
        if (!manual && conflict) return;
        start(new Request(config.optString("account"), config.optString("passphrase"), config.optString("id"),
                DriveSync.Mode.SYNC, preference, manual));
    }

    private void start(Request request) {
        if (working != null || !app.canAccess()) return;
        working = request;
        status = "";
        AuthorizationRequest authorization = AuthorizationRequest.builder()
                .setAccount(new Account(request.account, "com.google"))
                .setRequestedScopes(Collections.singletonList(APP_DATA)).build();
        app.driveSyncRefreshed(false);
        Identity.getAuthorizationClient(app).authorize(authorization)
                .addOnSuccessListener(result -> app.afterUnlock(() -> authorized(request, result)))
                .addOnFailureListener(error -> app.afterUnlock(() -> finish(request, false,
                        "Google Drive authorization is unavailable. Check that this build’s signing certificate is registered.", false, false)));
    }

    private void authorized(Request request, AuthorizationResult result) {
        if (working != request) return;
        if (result.hasResolution()) {
            if (!request.manual || result.getPendingIntent() == null) {
                finish(request, false, "Tap Sync now to reconnect Google Drive.", false, false);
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
        Vault vault = app.vault;
        IO.execute(() -> {
            boolean updated = false;
            boolean conflicting = false;
            boolean retry = false;
            String message;
            try {
                updated = new DriveSync(new DriveSyncStore(token), vault).synchronize(request.account, request.passphrase,
                        request.connection, request.mode, request.preference);
                message = "Sync complete.";
            } catch (DriveSync.Changed error) {
                message = "New edits are waiting to sync.";
                retry = request.mode == DriveSync.Mode.SYNC;
            } catch (SyncMerge.Conflict error) {
                message = error.getMessage();
                conflicting = true;
            } catch (DriveSync.UserError error) {
                message = error.getMessage();
            } catch (DriveSyncStore.AccessExpired error) {
                message = "Google Drive access expired. Tap Sync now to reconnect.";
            } catch (Exception error) {
                message = "Google Drive sync could not finish. Try Sync now when you’re online.";
            }
            boolean recordsUpdated = updated;
            boolean hasConflict = conflicting;
            boolean tryAgain = retry;
            String outcome = message;
            app.runOnUiThread(() -> app.afterUnlock(() -> finish(request, recordsUpdated, outcome, hasConflict, tryAgain)));
        });
    }

    private void finish(Request request, boolean updated, String outcome, boolean conflicting, boolean retry) {
        if (working != request) return;
        working = null;
        status = outcome;
        conflict = conflicting;
        app.driveSyncRefreshed(updated);
        if (request.manual) app.notice(status);
        boolean pending = queued;
        queued = false;
        if (retry || pending) changed();
        if (request.mode != DriveSync.Mode.SYNC && config() != null) {
            handler.removeCallbacks(poll);
            handler.postDelayed(poll, POLL_MILLIS);
        }
    }

    private void resolve() {
        app.showPrivateDialog(new AlertDialog.Builder(app).setTitle("Resolve conflicting edits")
                .setMessage("Choose which saved values to keep where phones changed the same field. Changes to other fields are merged.")
                .setPositiveButton("Keep newer values", (dialog, which) -> sync(true, SyncMerge.Preference.LATER))
                .setNeutralButton("Keep earlier values", (dialog, which) -> sync(true, SyncMerge.Preference.EARLIER))
                .setNegativeButton("Cancel", null));
    }

    private void disconnect() {
        if (working != null) {
            app.notice("Wait for the current sync to finish.");
            return;
        }
        app.showPrivateDialog(new AlertDialog.Builder(app).setTitle("Disconnect this phone?")
                .setMessage("This phone will keep a local copy. The other phones and the encrypted copy in Google Drive will remain connected.")
                .setNegativeButton("Cancel", null).setPositiveButton("Disconnect", (dialog, which) -> {
                    try {
                        conflict = false;
                        status = "";
                        app.mutate(root -> root.remove("driveSync"));
                    } catch (Exception error) {
                        app.notice("Could not disconnect this phone.");
                    }
                }));
    }
}
