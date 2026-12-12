package com.sanmeetsharma.rentals;

import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.ScrollView;

import androidx.activity.ComponentActivity;
import androidx.core.os.BundleCompat;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

abstract class SecureActivity extends ComponentActivity {
    // Android starts the new screen before stopping the old one during in-app navigation.
    private static int startedScreens;
    private static boolean sessionUnlocked;

    private final ArrayDeque<Runnable> deferredUi = new ArrayDeque<>();
    private final ArrayList<Bundle> deferredResults = new ArrayList<>();
    private final List<AlertDialog> dialogs = new ArrayList<>();
    Ui ui;
    private DeviceUnlock deviceUnlock;
    private View protectedContent;
    private boolean started;
    private boolean visible;
    private boolean resumed;
    private boolean automaticPromptAttempted;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        ui = new Ui(this);
        deviceUnlock = new DeviceUnlock(this, saved != null && saved.getBoolean("credentialPending"));
        if (saved != null) {
            ArrayList<Bundle> results = BundleCompat.getParcelableArrayList(saved, "secureResults", Bundle.class);
            if (results != null) deferredResults.addAll(results);
        }
    }

    @Override protected void onStart() {
        super.onStart();
        started = true;
        startedScreens++;
        if (sessionUnlocked && deviceUnlock.isConfigured()) {
            showProtectedContent();
        } else {
            sessionUnlocked = false;
            showLockScreen();
        }
    }

    @Override protected void onPostResume() {
        super.onPostResume();
        resumed = true;
        deliverDeferredUi();
        promptOnOpening();
    }

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) promptOnOpening();
    }

    @Override protected void onPause() {
        resumed = false;
        super.onPause();
    }

    @Override protected void onStop() {
        started = false;
        if (--startedScreens == 0 && !isChangingConfigurations()) {
            sessionUnlocked = false;
            if (!deviceUnlock.inProgress()) automaticPromptAttempted = false;
        }
        if (visible) {
            visible = false;
            dialogs.removeIf(dialog -> !dialog.isShowing());
            for (AlertDialog dialog : dialogs) dialog.hide();
            if (!isFinishing() && !isChangingConfigurations()) showLockScreen();
        }
        super.onStop();
    }

    @Override protected void onDestroy() {
        deviceUnlock.close();
        for (AlertDialog dialog : dialogs) dialog.dismiss();
        deferredUi.clear();
        super.onDestroy();
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putParcelableArrayList("secureResults", deferredResults);
        out.putBoolean("credentialPending", deviceUnlock.credentialPending());
    }

    @Override protected final void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == DeviceUnlock.REQUEST_CREDENTIAL) {
            deviceUnlock.credentialResult(result);
            return;
        }
        Bundle pending = new Bundle();
        pending.putInt("request", request);
        pending.putInt("result", result);
        pending.putParcelable("data", data);
        deferredResults.add(pending);
        deliverDeferredUi();
    }

    final boolean canAccess() { return started && visible && sessionUnlocked; }

    final void afterUnlock(Runnable action) {
        if (isFinishing() || isDestroyed()) return;
        if (canAccess() && resumed) action.run();
        else deferredUi.add(action);
    }

    final void deviceAuthenticated() {
        if (isFinishing() || isDestroyed() || !deviceUnlock.isConfigured()) return;
        sessionUnlocked = true;
        if (started) showProtectedContent();
    }

    final void showPrivateContent(View content) {
        protectedContent = content;
        if (canAccess()) setContentView(content);
    }

    final void showPrivateDialog(AlertDialog.Builder builder) { showPrivateDialog(builder.create()); }

    final void showPrivateDialog(AlertDialog dialog) {
        if (!canAccess()) {
            afterUnlock(() -> showPrivateDialog(dialog));
            return;
        }
        dialogs.removeIf(previous -> !previous.isShowing());
        Window window = dialog.getWindow();
        if (window != null) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.show();
        dialogs.add(dialog);
    }

    private void showProtectedContent() {
        visible = true;
        if (protectedContent != null) setContentView(protectedContent);
        contentUnlocked();
        if (isFinishing()) return;
        dialogs.removeIf(dialog -> dialog.getWindow() == null
                || dialog.getWindow().peekDecorView() == null
                || !dialog.getWindow().peekDecorView().isAttachedToWindow());
        for (AlertDialog dialog : dialogs) dialog.show();
        deliverDeferredUi();
    }

    private void promptOnOpening() {
        if (!resumed || !hasWindowFocus() || canAccess() || automaticPromptAttempted
                || isFinishing() || deviceUnlock.inProgress() || !deviceUnlock.isConfigured()) return;
        automaticPromptAttempted = true;
        deviceUnlock.authenticate(false);
    }

    private void deliverDeferredUi() {
        while (canAccess() && resumed && !isFinishing()) {
            if (!deferredResults.isEmpty()) {
                Bundle result = deferredResults.remove(0);
                unlockedActivityResult(result.getInt("request"), result.getInt("result"),
                        BundleCompat.getParcelable(result, "data", Intent.class));
            } else if (!deferredUi.isEmpty()) {
                deferredUi.remove().run();
            } else return;
        }
    }

    private void showLockScreen() {
        ScrollView root = new ScrollView(this);
        root.setFillViewport(true);
        root.setBackgroundColor(Ui.BG);
        ui.inset(root);
        LinearLayout content = ui.vertical();
        content.setGravity(Gravity.CENTER_VERTICAL);
        content.setPadding(ui.dp(26), ui.dp(28), ui.dp(26), ui.dp(28));
        root.addView(content, new ScrollView.LayoutParams(-1, -2));

        content.addView(ui.text("Rentals is locked", 32, Ui.INK, true));
        ui.gap(content, 9);
        if (deviceUnlock.isConfigured()) {
            content.addView(ui.text("Unlock with your fingerprint or Android screen lock.", 16, Ui.MUTED, false));
            ui.gap(content, 23);
            content.addView(ui.button("Unlock Rentals", true, () -> {
                automaticPromptAttempted = true;
                deviceUnlock.authenticate(false);
            }));
            ui.gap(content, 8);
            content.addView(ui.button("Use screen lock", false, () -> {
                automaticPromptAttempted = true;
                deviceUnlock.authenticate(true);
            }));
        } else {
            content.addView(ui.text("Set a PIN, pattern, or password in Android Settings to open the vault.", 16, Ui.MUTED, false));
            ui.gap(content, 23);
            content.addView(ui.button("Set up screen lock", true, deviceUnlock::openSettings));
        }
        setContentView(root);
    }

    abstract void contentUnlocked();

    void unlockedActivityResult(int request, int result, Intent data) {}
}
