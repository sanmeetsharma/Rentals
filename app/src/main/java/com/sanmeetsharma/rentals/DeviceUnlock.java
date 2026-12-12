package com.sanmeetsharma.rentals;

import android.app.KeyguardManager;
import android.content.Intent;
import android.hardware.biometrics.BiometricManager;
import android.hardware.biometrics.BiometricPrompt;
import android.hardware.fingerprint.FingerprintManager;
import android.os.Build;
import android.os.CancellationSignal;
import android.provider.Settings;
import android.widget.Toast;

final class DeviceUnlock {
    static final int REQUEST_CREDENTIAL = 304;
    private final SecureActivity activity;
    private final KeyguardManager keyguard;
    private CancellationSignal prompt;
    private boolean credentialPending;

    DeviceUnlock(SecureActivity activity, boolean credentialPending) {
        this.activity = activity;
        this.keyguard = activity.getSystemService(KeyguardManager.class);
        this.credentialPending = credentialPending;
    }

    boolean isConfigured() { return keyguard != null && keyguard.isDeviceSecure(); }

    boolean credentialPending() { return credentialPending; }

    boolean inProgress() { return prompt != null || credentialPending; }

    void openSettings() {
        try {
            activity.startActivity(new Intent(Settings.ACTION_SECURITY_SETTINGS));
        } catch (RuntimeException error) {
            notice("Set a screen lock in Android Settings.");
        }
    }

    void authenticate(boolean credentialOnly) {
        if (inProgress()) return;
        if (!isConfigured()) {
            openSettings();
            return;
        }
        if (Build.VERSION.SDK_INT < 30 && (credentialOnly || !hasLegacyFingerprint())) {
            confirmLegacyCredential();
            return;
        }

        CancellationSignal attempt = new CancellationSignal();
        prompt = attempt;
        try {
            BiometricPrompt.Builder builder = new BiometricPrompt.Builder(activity)
                    .setTitle("Unlock Rentals");
            if (Build.VERSION.SDK_INT >= 30) {
                int authenticators = BiometricManager.Authenticators.DEVICE_CREDENTIAL;
                if (!credentialOnly) authenticators |= BiometricManager.Authenticators.BIOMETRIC_STRONG;
                builder.setAllowedAuthenticators(authenticators);
            } else {
                builder.setNegativeButton("Use screen lock", activity.getMainExecutor(), (dialog, which) -> {
                    if (prompt != attempt) return;
                    prompt = null;
                    confirmLegacyCredential();
                });
            }
            builder.build().authenticate(attempt, activity.getMainExecutor(),
                    new BiometricPrompt.AuthenticationCallback() {
                        @Override public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult result) {
                            if (prompt != attempt) return;
                            prompt = null;
                            activity.deviceAuthenticated();
                        }

                        @Override public void onAuthenticationError(int code, CharSequence message) {
                            if (prompt != attempt) return;
                            prompt = null;
                            if (code != BiometricPrompt.BIOMETRIC_ERROR_CANCELED
                                    && code != BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED) {
                                notice(credentialOnly ? "Android could not open screen-lock verification."
                                        : "Fingerprint unavailable. Try your screen lock.");
                            }
                        }
                    });
        } catch (RuntimeException error) {
            prompt = null;
            notice("Android could not open verification. Try your screen lock.");
        }
    }

    @SuppressWarnings("deprecation")
    private boolean hasLegacyFingerprint() {
        FingerprintManager fingerprints = activity.getSystemService(FingerprintManager.class);
        try {
            return fingerprints != null && fingerprints.isHardwareDetected() && fingerprints.hasEnrolledFingerprints();
        } catch (SecurityException error) {
            return false;
        }
    }

    @SuppressWarnings("deprecation")
    private void confirmLegacyCredential() {
        if (!isConfigured() || credentialPending) return;
        Intent intent = keyguard.createConfirmDeviceCredentialIntent("Unlock Rentals", null);
        if (intent == null) {
            notice("Android could not open screen-lock verification.");
            return;
        }
        credentialPending = true;
        try {
            activity.startActivityForResult(intent, REQUEST_CREDENTIAL);
        } catch (RuntimeException error) {
            credentialPending = false;
            notice("Android could not open screen-lock verification.");
        }
    }

    void credentialResult(int result) {
        if (!credentialPending) return;
        credentialPending = false;
        if (result == SecureActivity.RESULT_OK) activity.deviceAuthenticated();
    }

    void close() {
        if (prompt == null) return;
        CancellationSignal active = prompt;
        prompt = null;
        active.cancel();
    }

    private void notice(String message) {
        if (!activity.isFinishing() && !activity.isDestroyed()) {
            Toast.makeText(activity, message, Toast.LENGTH_LONG).show();
        }
    }
}
