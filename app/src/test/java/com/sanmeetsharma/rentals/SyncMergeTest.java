package com.sanmeetsharma.rentals;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.time.LocalDate;
import java.time.YearMonth;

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
                .put(GoogleAccount.FIELD, "owner@example.com")
                .put("driveSync", new JSONObject().put("passphrase", "test-password"));
        JSONObject unit = Ledger.create(Ledger.require(local, "properties", "property"), "units");
        unit.put("electricityStatus", new JSONObject().put("status", "paid"));
        JSONObject projection = SyncMerge.records(local);
        assertFalse(projection.has("githubToken"));
        assertFalse(projection.has(GoogleAccount.FIELD));
        assertFalse(projection.has("reminders"));
        assertFalse(projection.has("driveSync"));
        JSONObject projectedUnit = Ledger.rows(Ledger.require(projection, "properties", "property"), "units").get(0);
        assertFalse(projectedUnit.has("electricityStatus"));
        assertTrue(unit.has("electricityStatus"));
    }

    @Test public void competingRentChangesRequireAChoiceForTheSameMonth() throws Exception {
        JSONObject base = state();
        JSONObject unit = Ledger.create(Ledger.require(base, "properties", "property"), "units");
        JSONObject tenant = Ledger.create(unit, "tenants").put("start", "2026-01-01");
        Ledger.create(tenant, "rates").put("month", "2026-01").put("amount", 100_000);
        JSONObject earlier = new JSONObject(base.toString());
        JSONObject later = new JSONObject(base.toString());
        Ledger.create(firstTenant(earlier), "rates").put("month", "2026-03").put("amount", 120_000);
        Ledger.create(firstTenant(later), "rates").put("month", "2026-03").put("amount", 130_000);

        assertThrows(SyncMerge.Conflict.class, () -> SyncMerge.merge(base, earlier, later, SyncMerge.Preference.ASK));
        JSONObject merged = firstTenant(SyncMerge.merge(base, earlier, later, SyncMerge.Preference.EARLIER));
        assertEquals(3, Ledger.rows(merged, "rates").size());
        assertEquals(120_000, Ledger.charge(null, null, merged, YearMonth.of(2026, 3)).rent());
    }

    @Test public void keepsEditedPaymentAmountAndAllocationTogetherWhenResolvingConflicts() throws Exception {
        JSONObject base = state();
        JSONObject unit = Ledger.create(Ledger.require(base, "properties", "property"), "units");
        JSONObject tenant = Ledger.create(unit, "tenants").put("start", "2026-01-01");
        Ledger.create(tenant, "rates").put("month", "2026-01").put("amount", 100_000);
        LocalDate today = LocalDate.of(2026, 2, 10);
        YearMonth january = YearMonth.of(2026, 1);
        String id = Ledger.recordPayment(tenant, today, january, 70_000, "", today).getString("id");
        JSONObject earlier = new JSONObject(base.toString());
        JSONObject later = new JSONObject(base.toString());
        JSONObject first = firstTenant(earlier);
        JSONObject second = firstTenant(later);
        Ledger.editPayment(first, Ledger.require(first, "payments", id), today, january, 40_000, "Bank", today);
        Ledger.editPayment(second, Ledger.require(second, "payments", id), today, january.plusMonths(1), 70_000, "", today);

        assertThrows(SyncMerge.Conflict.class, () -> SyncMerge.merge(base, earlier, later, SyncMerge.Preference.ASK));
        JSONObject merged = firstTenant(SyncMerge.merge(base, earlier, later, SyncMerge.Preference.LATER));
        JSONObject payment = Ledger.require(merged, "payments", id);
        assertEquals("Bank", payment.getString("notes"));
        assertEquals(70_000, payment.getLong("amount"));
        assertEquals("2026-02", Ledger.allocations(payment).get(0).getString("month"));
        assertEquals(70_000, Ledger.allocations(payment).get(0).getLong("amount"));
    }

    @Test public void keepsPaymentBasisConflictsTogetherDuringSyncMerge() throws Exception {
        JSONObject base = state();
        JSONObject unit = Ledger.create(Ledger.require(base, "properties", "property"), "units");
        JSONObject tenant = Ledger.create(unit, "tenants").put("start", "2026-11-01").put("dueDay", 5);
        Ledger.create(tenant, "rates").put("month", "2026-11").put("amount", 100_000);
        LocalDate today = LocalDate.of(2026, 12, 15);
        String id = Ledger.recordPayment(tenant, today, null, 100_000, "", today, Ledger.PaymentBasis.DUE)
                .getString("id");
        JSONObject earlier = new JSONObject(base.toString());
        JSONObject later = new JSONObject(base.toString());
        JSONObject first = firstTenant(earlier);
        JSONObject second = firstTenant(later);
        Ledger.editPayment(first, Ledger.require(first, "payments", id), today, null, 100_000, "Advance note",
                today, Ledger.PaymentBasis.ADVANCE);
        Ledger.editPayment(second, Ledger.require(second, "payments", id), today, YearMonth.of(2026, 12), 100_000, "",
                today, Ledger.PaymentBasis.DUE);

        assertThrows(SyncMerge.Conflict.class, () -> SyncMerge.merge(base, earlier, later, SyncMerge.Preference.ASK));
        JSONObject merged = firstTenant(SyncMerge.merge(base, earlier, later, SyncMerge.Preference.EARLIER));
        JSONObject payment = Ledger.require(merged, "payments", id);
        assertEquals("ADVANCE", payment.getString("basis"));
        assertEquals("2027-01", Ledger.allocations(payment).get(0).getString("month"));
        assertEquals("Advance note", payment.getString("notes"));
    }

    @Test public void mergesSeparateDevicesJoiningWithoutLosingEitherProperty() throws Exception {
        JSONObject baseline = new JSONObject().put("schema", 1).put("properties", new JSONArray());
        JSONObject remote = new JSONObject().put("schema", 1).put("properties", new JSONArray());
        Ledger.create(remote, "properties").put("name", "Building A");
        JSONObject local = new JSONObject().put("schema", 1).put("properties", new JSONArray());
        Ledger.create(local, "properties").put("name", "Building B");

        JSONObject merged = SyncMerge.merge(baseline, remote, local, SyncMerge.Preference.ASK);
        assertEquals(2, Ledger.rows(merged, "properties").size());
    }

    private JSONObject firstTenant(JSONObject state) throws Exception {
        return Ledger.require(state, "properties", "property").getJSONArray("units").getJSONObject(0)
                .getJSONArray("tenants").getJSONObject(0);
    }
}
