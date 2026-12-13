package com.sanmeetsharma.rentals;

import org.json.JSONObject;
import org.junit.Test;

import java.io.IOException;

import static org.junit.Assert.*;

public class ElectricityTest {
    private static final String CONSUMER = "000000000001";
    private static final String STATEMENT = """
            <input id="hcid" value="000000000001">
            <input id="hbno" value="TEST-42">
            <table>
              <tr><th>Bill Month</th><td>Nov 2026</td></tr>
              <tr><th>Bill Amount</th><td>Rs. 1,205.50</td></tr>
              <tr><th>Due Date</th><td>15/12/2026</td></tr>
            </table>
            """;

    @Test public void parsesTheMatchingStatementWithoutInferringLivePaymentStatus() throws Exception {
        JSONObject latest = HpseblLatestBill.parse(STATEMENT, CONSUMER);
        assertEquals("2026-11", latest.getString("month"));
        assertEquals(120_550, latest.getLong("amount"));
        assertEquals("2026-12-15", latest.getString("due"));
        assertEquals("", latest.getString("status"));
        assertFalse(latest.has("balance"));
        assertThrows(IOException.class, () -> HpseblLatestBill.parse(STATEMENT, "000000000002"));
        assertThrows(IOException.class, () -> HpseblLatestBill.parse("<form><input name=conID></form>", CONSUMER));
    }

    @Test public void refreshKeepsExistingAmountProofAndPayments() throws Exception {
        JSONObject unit = new JSONObject().put("consumer", CONSUMER);
        JSONObject bill = Ledger.create(unit, "bills").put("month", "2026-11").put("amount", 100_000);
        Ledger.create(bill, "payments").put("amount", 50_000).put("proof", new JSONObject().put("name", "Receipt"));
        String payload = STATEMENT.replace("</table>", """
                <tr><th>Payment Status</th><td>PAID</td></tr>
                <tr><th>Current balance due</th><td>0</td></tr>
                </table>
                """);
        JSONObject latest = HpseblLatestBill.parse(payload, CONSUMER);
        Electricity.saveLatest(unit, latest);
        Electricity.saveLatest(unit, latest);
        assertEquals(1, Ledger.rows(unit, "bills").size());
        assertEquals(100_000, Electricity.amount(bill));
        assertEquals(120_550, bill.getLong("providerAmount"));
        assertEquals("Part paid", Electricity.localStatus(bill));
        assertEquals("paid", Electricity.providerStatus(unit, bill).getString("status"));
        assertEquals("Receipt", Ledger.rows(bill, "payments").get(0).getJSONObject("proof").getString("name"));
    }

    @Test public void refreshDoesNotRecreateADeletedBill() throws Exception {
        JSONObject unit = new JSONObject().put("consumer", CONSUMER);
        JSONObject latest = HpseblLatestBill.parse(STATEMENT, CONSUMER);
        Electricity.saveLatest(unit, latest);
        JSONObject saved = Ledger.rows(unit, "bills").get(0);
        Electricity.excludeFromImport(unit, CONSUMER, saved.getString("month"));
        Ledger.delete(unit, "bills", saved.getString("id"));

        Electricity.saveLatest(unit, latest);
        assertTrue(Ledger.rows(unit, "bills").isEmpty());
        assertEquals("2026-11", unit.getJSONObject("electricityStatus").getString("month"));

        Electricity.allowImport(unit, CONSUMER, "2026-11");
        Electricity.saveLatest(unit, latest);
        assertEquals(1, Ledger.rows(unit, "bills").size());
    }
}
