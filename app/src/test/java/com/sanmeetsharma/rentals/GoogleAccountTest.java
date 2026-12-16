package com.sanmeetsharma.rentals;

import org.json.JSONObject;
import org.junit.Test;

import java.io.IOException;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

public class GoogleAccountTest {
    @Test public void acceptsTheVerifiedEmailForTheSelectedAccount() throws Exception {
        JSONObject user = new JSONObject().put("sub", "123").put("email", "Owner@example.com")
                .put("email_verified", true);

        assertEquals("Owner@example.com", GoogleAccount.verifiedEmail(user, "owner@example.com"));
        assertThrows(IOException.class, () -> GoogleAccount.verifiedEmail(user, "other@example.com"));
    }

    @Test public void rejectsProfilesWithoutAVerifiedEmail() throws Exception {
        JSONObject user = new JSONObject().put("sub", "123").put("email", "owner@example.com");
        assertThrows(IOException.class, () -> GoogleAccount.verifiedEmail(user, "owner@example.com"));
    }

    @Test public void formatsColonSeparatedUppercaseSha1Fingerprint() throws Exception {
        String sha1 = GoogleAccount.sha1Fingerprint(new byte[]{1, 2, 3});
        assertEquals("70:37:80:71:98:C2:2A:7D:2B:08:07:37:1D:76:37:79:A8:4F:DF:CF", sha1);
    }
}
