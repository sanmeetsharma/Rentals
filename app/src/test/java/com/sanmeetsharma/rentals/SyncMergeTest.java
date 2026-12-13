package com.sanmeetsharma.rentals;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import static org.junit.Assert.*;

public class SyncMergeTest {
    private JSONObject state() throws Exception {
        JSONObject state = new JSONObject().put("schema", 1).put("properties", new JSONArray());
        state.getJSONArray("properties").put(new JSONObject().put("id", "property")
                .put("name", "Old name").put("address", "Old address"));
        return state;
    }

    @Test public void mergesIndependentFieldsAndOfflineFloorAdditions() throws Exception {
        JSONObject baseline = state();
        JSONObject phoneOne = state();
        JSONObject phoneTwo = state();
        JSONObject first = Ledger.require(phoneOne, "properties", "property");
        JSONObject second = Ledger.require(phoneTwo, "properties", "property");
        first.put("name", "New name");
        second.put("address", "New address");
        Ledger.create(first, "floors").put("name", "Ground");
        Ledger.create(second, "floors").put("name", "First");
        JSONObject merged = Ledger.require(SyncMerge.merge(baseline, phoneOne, phoneTwo, SyncMerge.Preference.ASK),
                "properties", "property");
        assertEquals("New name", merged.getString("name"));
        assertEquals("New address", merged.getString("address"));
        assertEquals(2, merged.getJSONArray("floors").length());
    }

    @Test public void detectsConflictsBeforeApplyingAndKeepsIndependentEditsWhenResolved() throws Exception {
        JSONObject phoneOne = state();
        JSONObject phoneTwo = state();
        Ledger.require(phoneOne, "properties", "property").put("name", "Earlier value").put("notes", "Keep these notes");
        Ledger.require(phoneTwo, "properties", "property").put("name", "Later value");
        assertThrows(SyncMerge.Conflict.class, () -> SyncMerge.merge(state(), phoneOne, phoneTwo, SyncMerge.Preference.ASK));
        JSONObject merged = Ledger.require(SyncMerge.merge(state(), phoneOne, phoneTwo, SyncMerge.Preference.LATER),
                "properties", "property");
        assertEquals("Later value", merged.getString("name"));
        assertEquals("Keep these notes", merged.getString("notes"));
    }

    @Test public void excludesDeviceSettingsAndOnlineStatusFromSharedRecords() throws Exception {
        JSONObject local = state().put("githubToken", "test-token").put("reminders", true)
                .put("driveSync", new JSONObject().put("passphrase", "test-password"));
        JSONObject unit = Ledger.create(Ledger.require(local, "properties", "property"), "units");
        unit.put("electricityStatus", new JSONObject().put("status", "paid"));
        JSONObject projection = SyncMerge.records(local);
        assertFalse(projection.has("githubToken"));
        assertFalse(projection.has("reminders"));
        assertFalse(projection.has("driveSync"));
        JSONObject projectedUnit = Ledger.rows(Ledger.require(projection, "properties", "property"), "units").get(0);
        assertFalse(projectedUnit.has("electricityStatus"));
        assertTrue(unit.has("electricityStatus"));
    }
}
