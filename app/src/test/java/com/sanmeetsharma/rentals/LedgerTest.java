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

    @Test public void usesExactPaise() {
        assertEquals(12051, Ledger.paise("120.51"));
        assertThrows(IllegalArgumentException.class, () -> Ledger.paise("1.001"));
        assertThrows(IllegalArgumentException.class, () -> Ledger.paise("-1"));
    }
}
