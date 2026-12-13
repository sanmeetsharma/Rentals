package com.sanmeetsharma.rentals;

final class UnlockSession {
    static final long GRACE_MILLIS = 5 * 60_000L;

    private boolean unlocked;
    private long backgroundedAt = -1;

    boolean unlocked() { return unlocked; }

    void unlock() {
        unlocked = true;
        backgroundedAt = -1;
    }

    void background(long now) {
        if (unlocked) backgroundedAt = now;
    }

    void foreground(long now) {
        if (backgroundedAt >= 0 && now - backgroundedAt >= GRACE_MILLIS) lock();
        backgroundedAt = -1;
    }

    void lock() {
        unlocked = false;
        backgroundedAt = -1;
    }
}
