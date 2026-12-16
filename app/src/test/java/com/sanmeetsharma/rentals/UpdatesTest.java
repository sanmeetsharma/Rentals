package com.sanmeetsharma.rentals;

import org.junit.Test;

import static org.junit.Assert.*;

public class UpdatesTest {
    @Test public void recognizesStrictlyNewerSemVerTagsAndRejectsSameOrOlderVersions() {
        assertTrue(Updates.isNewerVersion("v0.3.2", "0.3.1"));
        assertTrue(Updates.isNewerVersion("v0.10.0", "0.3.1"));
        assertTrue(Updates.isNewerVersion("v1.0.0", "0.9.9"));
        assertTrue(Updates.isNewerVersion("0.4.0", "0.3.9"));

        assertFalse(Updates.isNewerVersion("v0.3.1", "0.3.1"));
        assertFalse(Updates.isNewerVersion("0.3.1", "0.3.1"));
        assertFalse(Updates.isNewerVersion("v0.3.0", "0.3.1"));
        assertFalse(Updates.isNewerVersion("v0.2.9", "0.3.1"));
        assertFalse(Updates.isNewerVersion("", "0.3.1"));
        assertFalse(Updates.isNewerVersion(null, "0.3.1"));
    }
}
