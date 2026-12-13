package com.sanmeetsharma.rentals;

import org.json.JSONObject;
import org.junit.Test;

import java.time.LocalDate;
import java.time.YearMonth;

import static org.junit.Assert.*;

public class LedgerTest {
    @Test public void calculatesPartialPaymentsAndClampsShortMonths() throws Exception {
        JSONObject tenant = new JSONObject().put("start", "2026-01-20").put("end", "2026-03-12").put("dueDay", 31);
        Ledger.create(tenant, "rates").put("month", "2026-01").put("amount", 900_000);
        Ledger.create(tenant, "rates").put("month", "2026-03").put("amount", 950_000);
        Ledger.create(tenant, "payments").put("month", "2026-02").put("amount", 250_000);
        Ledger.Charge february = Ledger.charge(null, null, tenant, YearMonth.of(2026, 2));
        Ledger.Charge march = Ledger.charge(null, null, tenant, YearMonth.of(2026, 3));
        assertEquals(LocalDate.of(2026, 2, 28), february.due());
        assertEquals(650_000, february.balance());
        assertEquals(LocalDate.of(2026, 3, 12), march.due());
        assertEquals(950_000, march.balance());
        assertNull(Ledger.charge(null, null, tenant, YearMonth.of(2026, 4)));
    }

    @Test public void rejectsOverlappingTenancies() throws Exception {
        JSONObject unit = new JSONObject();
        Ledger.create(unit, "tenants").put("start", "2026-01-01").put("end", "2026-01-31");
        assertThrows(IllegalArgumentException.class, () ->
                Ledger.validateTenancy(unit, "", LocalDate.of(2026, 1, 31), null));
        Ledger.validateTenancy(unit, "", LocalDate.of(2026, 2, 1), null);
    }

    @Test public void backdatedReceiptClearsLegacyArrearsAndAppliesAdvance() throws Exception {
        JSONObject tenant = new JSONObject().put("start", "2026-01-01").put("dueDay", 5);
        Ledger.create(tenant, "rates").put("month", "2026-01").put("amount", 100_000);
        Ledger.create(tenant, "payments").put("month", "2026-01").put("amount", 40_000)
                .put("date", "2026-01-05");
        LocalDate today = LocalDate.of(2026, 2, 20);
        JSONObject payment = Ledger.recordPayment(tenant, LocalDate.of(2026, 2, 6), null, 210_000, "Cash", today);

        assertEquals("2026-02-06", payment.getString("date"));
        assertEquals(3, Ledger.allocations(payment).size());
        assertEquals(60_000, Ledger.allocations(payment).get(0).getLong("amount"));
        assertEquals(0, Ledger.outstanding(tenant, today));
        assertEquals(50_000, Ledger.charge(null, null, tenant, YearMonth.of(2026, 3)).paid());
        assertEquals(0, Ledger.credit(payment));
    }

    @Test public void directedAdvanceKeepsArrearsAndRetainsExcessCredit() throws Exception {
        JSONObject tenant = new JSONObject().put("start", "2026-01-01").put("end", "2026-03-31").put("dueDay", 5);
        Ledger.create(tenant, "rates").put("month", "2026-01").put("amount", 100_000);
        LocalDate today = LocalDate.of(2026, 2, 20);
        JSONObject payment = Ledger.recordPayment(tenant, today, YearMonth.of(2026, 3), 150_000, "", today);

        assertEquals(200_000, Ledger.outstanding(tenant, today));
        assertEquals(100_000, Ledger.charge(null, null, tenant, YearMonth.of(2026, 3)).paid());
        assertEquals(50_000, Ledger.credit(payment));
        assertThrows(IllegalArgumentException.class,
                () -> Ledger.recordPayment(tenant, today.plusDays(1), null, 100, "", today));
    }

    @Test public void usesExactPaise() {
        assertEquals(12051, Ledger.paise("120.51"));
        assertThrows(IllegalArgumentException.class, () -> Ledger.paise("1.001"));
        assertThrows(IllegalArgumentException.class, () -> Ledger.paise("-1"));
    }
}
