package com.sanmeetsharma.rentals;

import org.json.JSONObject;
import org.junit.Test;

import java.time.LocalDate;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;

import static org.junit.Assert.*;

public class LedgerTest {
    @Test public void automaticAdvanceStartsWithLastMonthsRentIfItIsStillUpcoming() throws Exception {
        JSONObject tenant = new JSONObject().put("start", "2026-11-01").put("dueDay", 10).put("cycle", "DUE");
        Ledger.create(tenant, "rates").put("month", "2026-11").put("amount", 450_000);
        LocalDate received = LocalDate.of(2027, 1, 2);
        JSONObject receipt = Ledger.recordPayment(tenant, received, null, 450_000, "", received,
                Ledger.PaymentBasis.ADVANCE);

        assertEquals("2026-12", Ledger.allocations(receipt).get(0).getString("month"));
        assertEquals(450_000, Ledger.outstanding(tenant, received));
        assertEquals(0, Ledger.charge(null, null, tenant, YearMonth.of(2027, 1)).paid());
    }

    @Test public void ledgerListsEachCoveredMonthOnceEvenBeyondTheUpcomingWindow() throws Exception {
        JSONObject state = new JSONObject();
        JSONObject unit = Ledger.create(Ledger.create(state, "properties"), "units");
        JSONObject tenant = Ledger.create(unit, "tenants").put("start", "2026-11-01").put("dueDay", 10);
        Ledger.create(tenant, "rates").put("month", "2026-11").put("amount", 450_000);
        LocalDate today = LocalDate.of(2026, 12, 20);
        YearMonth march = YearMonth.of(2027, 3);
        Ledger.recordPayment(tenant, today, march, 300_000, "", today, Ledger.PaymentBasis.ADVANCE);
        Ledger.recordPayment(tenant, today, march, 150_000, "", today, Ledger.PaymentBasis.ADVANCE);
        var entries = Ledger.ledgerEntries(state, today);
        assertEquals(3, entries.size());
        assertEquals(march, entries.get(0).month());
        assertEquals(450_000, entries.get(0).paid());
        assertEquals(YearMonth.of(2026, 12), entries.get(1).month());
        assertEquals(YearMonth.of(2026, 11), entries.get(2).month());
    }

    @Test public void showsNextMoveInOnTheRentalWithoutTreatingTheTenancyAsActive() throws Exception {
        JSONObject unit = new JSONObject();
        Ledger.create(unit, "tenants").put("start", "2026-10-01").put("end", "2026-11-30");
        Ledger.create(unit, "tenants").put("start", "2027-03-01");
        JSONObject scheduled = Ledger.create(unit, "tenants").put("start", "2026-12-23").put("end", "2027-02-28");
        LocalDate today = LocalDate.of(2026, 12, 13);

        assertNull(Ledger.current(unit, today));
        assertSame(scheduled, Ledger.displayedTenant(unit, today));
        assertEquals(LocalDate.of(2026, 12, 23), Ledger.dateWithinTenancy(scheduled, today));
        assertSame(scheduled, Ledger.current(unit, LocalDate.of(2026, 12, 23)));
        assertSame(scheduled, Ledger.displayedTenant(unit, LocalDate.of(2026, 12, 23)));
    }

    @Test public void displaysTheRecordedDateForTheEffectiveRent() throws Exception {
        JSONObject tenant = new JSONObject().put("start", "2026-12-23");
        Ledger.create(tenant, "rates").put("month", "2026-12").put("amount", 450_000).put("recorded", "2026-12-13");
        Ledger.create(tenant, "rates").put("month", "2027-01").put("amount", 475_000).put("recorded", "2026-12-27");
        JSONObject december = Ledger.rentRate(tenant, YearMonth.of(2026, 12));
        assertEquals(450_000, december.getLong("amount"));
        assertEquals("2026-12-13", december.getString("recorded"));
        assertEquals(475_000, Ledger.rentRate(tenant, YearMonth.of(2027, 1)).getLong("amount"));
    }

    @Test public void editsAnExistingReceiptWithoutCountingItTwice() throws Exception {
        JSONObject tenant = new JSONObject().put("start", "2026-01-01");
        Ledger.create(tenant, "rates").put("month", "2026-01").put("amount", 100_000);
        YearMonth january = YearMonth.of(2026, 1);
        LocalDate received = january.atDay(10);
        JSONObject receipt = Ledger.recordPayment(tenant, received, january, 80_000, "Transfer", received);
        JSONObject second = Ledger.recordPayment(tenant, received, january, 50_000, "Cash", received);
        String id = receipt.getString("id");

        Ledger.editPayment(tenant, receipt, received, january, 60_000, "Corrected", received);

        assertEquals(id, receipt.getString("id"));
        assertEquals(2, Ledger.rows(tenant, "payments").size());
        assertEquals(80_000, Ledger.charge(null, null, tenant, january).paid());
        assertEquals(30_000, Ledger.charge(null, null, tenant, january.plusMonths(1)).paid());
        assertEquals(50_000, second.getLong("amount"));
        Ledger.delete(tenant, "payments", id);
        assertEquals(20_000, Ledger.charge(null, null, tenant, january).paid());
    }

    @Test public void editingLegacyReceiptDetailsKeepsItsMonthAllocation() throws Exception {
        JSONObject tenant = new JSONObject().put("start", "2026-01-01");
        YearMonth february = YearMonth.of(2026, 2);
        JSONObject receipt = Ledger.create(tenant, "payments").put("month", february.toString()).put("amount", 40_000);
        LocalDate day = february.atDay(7);
        Ledger.editPayment(tenant, receipt, day, Ledger.paymentStartingMonth(receipt), 40_000, "Updated note", day);
        assertEquals("2026-02", receipt.getString("month"));
        assertEquals("2026-02-07", receipt.getString("date"));
        assertEquals(40_000, Ledger.charge(null, null, tenant, february).paid());
    }

    @Test public void changesAndDeletesRentRatesWithoutOrphaningPayments() throws Exception {
        JSONObject tenant = new JSONObject().put("start", "2026-01-01");
        YearMonth first = YearMonth.of(2026, 1);
        JSONObject initial = Ledger.create(tenant, "rates").put("month", first.toString()).put("amount", 100_000);
        LocalDate paid = first.atDay(2);
        JSONObject receipt = Ledger.recordPayment(tenant, paid, first, 80_000, "", paid);
        assertThrows(IllegalArgumentException.class, () -> Ledger.changeRate(tenant, initial, first, 60_000, paid));
        assertThrows(IllegalArgumentException.class, () -> Ledger.changeRate(tenant, initial, null, 0, paid));
        Ledger.changeRate(tenant, initial, first, 90_000, paid);
        JSONObject revised = Ledger.require(tenant, "rates", initial.getString("id"));
        assertEquals(10_000, Ledger.charge(null, null, tenant, first).balance());
        Ledger.delete(tenant, "payments", receipt.getString("id"));
        Ledger.changeRate(tenant, revised, null, 0, paid);
        assertEquals(0, Ledger.charge(null, null, tenant, first).rent());
    }

    @Test public void calculatesPartialPaymentsAndClampsShortMonths() throws Exception {
        JSONObject tenant = new JSONObject().put("start", "2026-01-20").put("end", "2026-03-12").put("dueDay", 31);
        Ledger.create(tenant, "rates").put("month", "2026-01").put("amount", 900_000);
        Ledger.create(tenant, "rates").put("month", "2026-03").put("amount", 950_000);
        Ledger.create(tenant, "payments").put("month", "2026-02").put("amount", 250_000);
        Ledger.Charge january = Ledger.charge(null, null, tenant, YearMonth.of(2026, 1));
        Ledger.Charge february = Ledger.charge(null, null, tenant, YearMonth.of(2026, 2));
        Ledger.Charge march = Ledger.charge(null, null, tenant, YearMonth.of(2026, 3));
        assertEquals(LocalDate.of(2026, 2, 28), january.due());
        assertEquals(650_000, february.balance());
        assertEquals(LocalDate.of(2026, 3, 12), february.due());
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

        assertEquals(100_000, Ledger.outstanding(tenant, today));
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

    @Test public void dueBasisCoversDueMonthsAndKeepsExcessAsUnallocatedCredit() throws Exception {
        JSONObject tenant = new JSONObject().put("start", "2026-09-01").put("dueDay", 5);
        Ledger.create(tenant, "rates").put("month", "2026-09").put("amount", 100_000);
        LocalDate received = LocalDate.of(2026, 12, 15);
        JSONObject receipt = Ledger.recordPayment(tenant, received, null, 350_000, "Cash",
                received, Ledger.PaymentBasis.DUE);

        assertEquals("DUE", receipt.getString("basis"));
        assertEquals(3, Ledger.allocations(receipt).size());
        assertEquals(0, Ledger.outstanding(tenant, received));
        assertEquals(0, Ledger.advanceReceived(tenant, received));
        assertEquals(0, Ledger.charge(null, null, tenant, YearMonth.of(2026, 12)).paid());
        assertEquals(50_000, Ledger.credit(receipt));
    }

    @Test public void advanceBasisSkipsDueArrearsAndAppliesToFutureMonths() throws Exception {
        JSONObject tenant = new JSONObject().put("start", "2026-10-01").put("dueDay", 5);
        Ledger.create(tenant, "rates").put("month", "2026-10").put("amount", 100_000);
        LocalDate received = LocalDate.of(2026, 12, 15);
        JSONObject receipt = Ledger.recordPayment(tenant, received, null, 150_000, "Advance",
                received, Ledger.PaymentBasis.ADVANCE);

        assertEquals("ADVANCE", receipt.getString("basis"));
        assertEquals(200_000, Ledger.outstanding(tenant, received));
        assertEquals(50_000, Ledger.advanceReceived(tenant, received));
        assertEquals(100_000, Ledger.charge(null, null, tenant, YearMonth.of(2026, 12)).paid());
        assertEquals(50_000, Ledger.charge(null, null, tenant, YearMonth.of(2027, 1)).paid());
    }

    @Test public void january2027SelectionRecordsAgainstJanuaryAndRejectsMismatchedBasisOrAlreadyPaidMonth() throws Exception {
        JSONObject tenant = new JSONObject().put("start", "2026-12-23").put("dueDay", 23);
        Ledger.create(tenant, "rates").put("month", "2026-12").put("amount", 450_000);
        LocalDate today = LocalDate.of(2026, 12, 15);
        YearMonth january2027 = YearMonth.of(2027, 1);

        assertThrows(IllegalArgumentException.class, () -> Ledger.recordPayment(
                tenant, today, january2027, 450_000, "", today, Ledger.PaymentBasis.DUE));
        assertThrows(IllegalArgumentException.class, () -> Ledger.recordPayment(
                tenant, today, null, 450_000, "", today, Ledger.PaymentBasis.DUE));

        JSONObject receipt = Ledger.recordPayment(tenant, today, january2027, 450_000, "",
                today, Ledger.PaymentBasis.ADVANCE);
        assertEquals(1, Ledger.allocations(receipt).size());
        assertEquals("2027-01", Ledger.allocations(receipt).get(0).getString("month"));
        assertEquals(450_000, Ledger.charge(null, null, tenant, january2027).paid());
        assertEquals(0, Ledger.charge(null, null, tenant, YearMonth.of(2027, 2)).paid());
        assertEquals(450_000, Ledger.advanceReceived(tenant, today));

        assertThrows(IllegalArgumentException.class, () -> Ledger.recordPayment(
                tenant, today, january2027, 450_000, "", today, Ledger.PaymentBasis.ADVANCE));
    }

    @Test public void editingPaymentBasisOrDateRecalculatesAllocations() throws Exception {
        JSONObject tenant = new JSONObject().put("start", "2026-10-01").put("dueDay", 10);
        Ledger.create(tenant, "rates").put("month", "2026-10").put("amount", 100_000);
        LocalDate today = LocalDate.of(2026, 12, 15);
        JSONObject receipt = Ledger.recordPayment(tenant, LocalDate.of(2026, 12, 5), null, 200_000, "",
                today, Ledger.PaymentBasis.DUE);

        assertEquals(1, Ledger.allocations(receipt).size());
        assertEquals("2026-10", Ledger.allocations(receipt).get(0).getString("month"));
        assertEquals(100_000, Ledger.credit(receipt));

        Ledger.editPayment(tenant, receipt, today, null, 200_000, "", today, Ledger.PaymentBasis.DUE);
        assertEquals(2, Ledger.allocations(receipt).size());
        assertEquals("2026-11", Ledger.allocations(receipt).get(1).getString("month"));
        assertEquals(0, Ledger.credit(receipt));

        Ledger.editPayment(tenant, receipt, today, null, 200_000, "", today, Ledger.PaymentBasis.ADVANCE);
        assertEquals(200_000, Ledger.outstanding(tenant, today));
        assertEquals(100_000, Ledger.charge(null, null, tenant, YearMonth.of(2026, 12)).paid());
        assertEquals(100_000, Ledger.charge(null, null, tenant, YearMonth.of(2027, 1)).paid());
    }

    @Test public void advanceCollectionCycleSetsNextMonthsDueDateInCurrentMonth() throws Exception {
        JSONObject tenant = new JSONObject().put("start", "2026-12-23").put("dueDay", 23).put("cycle", "ADVANCE");
        Ledger.create(tenant, "rates").put("month", "2026-12").put("amount", 450_000);
        LocalDate dec15 = LocalDate.of(2026, 12, 15);
        Ledger.recordPayment(tenant, dec15, YearMonth.of(2026, 12), 450_000, "", dec15, Ledger.PaymentBasis.ADVANCE);
        Ledger.recordPayment(tenant, dec15, YearMonth.of(2027, 1), 450_000, "", dec15, Ledger.PaymentBasis.ADVANCE);

        assertEquals(0, Ledger.outstanding(tenant, dec15));
        assertEquals(450_000, Ledger.advanceReceived(tenant, dec15));
        Ledger.Charge febFromDec = Ledger.nextUnpaid(null, null, tenant, YearMonth.of(2027, 1));
        assertNull(febFromDec);

        LocalDate jan15 = LocalDate.of(2027, 1, 15);
        Ledger.Charge nextInJan = Ledger.nextUnpaid(null, null, tenant, YearMonth.of(2027, 2));
        assertNotNull(nextInJan);
        assertEquals(YearMonth.of(2027, 2), nextInJan.month());
        assertEquals(LocalDate.of(2027, 1, 23), nextInJan.due());
        assertEquals(0, Ledger.outstanding(tenant, jan15));

        LocalDate jan23 = LocalDate.of(2027, 1, 23);
        assertEquals(450_000, Ledger.outstanding(tenant, jan23));
        assertEquals(0, ChronoUnit.DAYS.between(nextInJan.due(), jan23));

        LocalDate jan26 = LocalDate.of(2027, 1, 26);
        assertEquals(3, ChronoUnit.DAYS.between(nextInJan.due(), jan26));
        JSONObject febReceipt = Ledger.recordPayment(tenant, jan26, YearMonth.of(2027, 2), 450_000, "",
                jan26, Ledger.PaymentBasis.DUE);
        assertEquals("2027-02", Ledger.allocations(febReceipt).get(0).getString("month"));
        assertEquals(0, Ledger.outstanding(tenant, jan26));
    }

    @Test public void quickMarkCurrentMonthReceivedBeforeAndOnDueDateMarksBalanceZero() throws Exception {
        JSONObject tenant = new JSONObject().put("start", "2026-11-01").put("dueDay", 23).put("cycle", "DUE");
        Ledger.create(tenant, "rates").put("month", "2026-11").put("amount", 450_000);
        LocalDate dec15 = LocalDate.of(2026, 12, 15);
        Ledger.Charge beforeDue = Ledger.charge(null, null, tenant, YearMonth.of(2026, 11));
        assertNotNull(beforeDue);
        assertEquals(450_000, beforeDue.balance());
        assertEquals(true, beforeDue.due().isAfter(dec15));
        Ledger.PaymentBasis basis = beforeDue.due().isAfter(dec15)
                ? Ledger.PaymentBasis.ADVANCE : Ledger.PaymentBasis.DUE;
        Ledger.recordPayment(tenant, dec15, beforeDue.month(), beforeDue.balance(), "", dec15, basis);
        assertEquals(0, Ledger.charge(null, null, tenant, YearMonth.of(2026, 11)).balance());
        assertEquals(0, Ledger.outstanding(tenant, dec15));

        LocalDate jan23 = LocalDate.of(2027, 1, 23);
        Ledger.Charge onDue = Ledger.charge(null, null, tenant, YearMonth.of(2026, 12));
        assertNotNull(onDue);
        assertEquals(450_000, onDue.balance());
        assertEquals(false, onDue.due().isAfter(jan23));
        Ledger.PaymentBasis dueBasis = onDue.due().isAfter(jan23)
                ? Ledger.PaymentBasis.ADVANCE : Ledger.PaymentBasis.DUE;
        Ledger.recordPayment(tenant, jan23, onDue.month(), onDue.balance(), "", jan23, dueBasis);
        assertEquals(0, Ledger.charge(null, null, tenant, YearMonth.of(2026, 12)).balance());
        assertEquals(0, Ledger.outstanding(tenant, jan23));
    }

    @Test public void dueBasisCollectsEachMonthAfterItEndsInFollowingMonth() throws Exception {
        JSONObject tenant = new JSONObject().put("start", "2026-11-10").put("dueDay", 10).put("cycle", "DUE");
        Ledger.create(tenant, "rates").put("month", "2026-11").put("amount", 550_000);
        Ledger.Charge nov = Ledger.charge(null, null, tenant, YearMonth.of(2026, 11));
        Ledger.Charge dec = Ledger.charge(null, null, tenant, YearMonth.of(2026, 12));
        assertNotNull(nov);
        assertNotNull(dec);
        assertEquals(LocalDate.of(2026, 12, 10), nov.due());
        assertEquals(LocalDate.of(2027, 1, 10), dec.due());

        LocalDate dec17 = LocalDate.of(2026, 12, 17);
        JSONObject receipt = Ledger.recordPayment(tenant, dec17, YearMonth.of(2026, 11), 550_000, "",
                dec17, Ledger.PaymentBasis.DUE);
        assertEquals("2026-11", Ledger.allocations(receipt).get(0).getString("month"));
        assertEquals(0, Ledger.outstanding(tenant, dec17));
        assertEquals(550_000, Ledger.charge(null, null, tenant, YearMonth.of(2026, 12)).balance());
        assertEquals(0, Ledger.outstanding(tenant, LocalDate.of(2027, 1, 9)));
        assertEquals(550_000, Ledger.outstanding(tenant, LocalDate.of(2027, 1, 10)));
    }
}
