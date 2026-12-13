package com.sanmeetsharma.rentals;

import org.junit.Test;

import static org.junit.Assert.*;

public class UnlockSessionTest {
    @Test public void measuresEachBackgroundIntervalAndLocksAtFiveMinutes() {
        UnlockSession session = new UnlockSession();
        assertFalse(session.unlocked());
        session.unlock();
        session.background(5_000);
        session.foreground(5_000 + UnlockSession.GRACE_MILLIS - 1);
        assertTrue(session.unlocked());
        session.background(900_000);
        session.foreground(900_000 + UnlockSession.GRACE_MILLIS);
        assertFalse(session.unlocked());
    }

    @Test public void closingTheAppClearsTheGracePeriod() {
        UnlockSession session = new UnlockSession();
        session.unlock();
        session.background(5_000);
        session.lock();
        session.foreground(5_001);
        assertFalse(session.unlocked());
    }
}
