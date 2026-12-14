package com.sanmeetsharma.rentals;

import org.json.JSONException;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

final class Electricity {
    private Electricity() {}

    static long recorded(JSONObject bill) {
        return Ledger.rows(bill, "payments").stream().mapToLong(payment -> payment.optLong("amount")).sum();
    }

    static long outstanding(JSONObject unit) {
        long total = 0;
        for (JSONObject bill : Ledger.rows(unit, "bills")) {
            if (hasAmount(bill)) total += Math.max(0, amount(bill) - recorded(bill));
        }
        return total;
    }

    static int unrecordedBills(JSONObject unit) {
        int count = 0;
        for (JSONObject bill : Ledger.rows(unit, "bills")) {
            if (!hasAmount(bill) && recorded(bill) == 0) count++;
        }
        return count;
    }

    static boolean hasAmount(JSONObject bill) { return bill.has("amount") || bill.has("providerAmount"); }

    static long amount(JSONObject bill) { return bill.optLong("amount", bill.optLong("providerAmount")); }

    static String localStatus(JSONObject bill) {
        long paid = recorded(bill);
        if (!hasAmount(bill)) return paid == 0 ? "Amount unrecorded" : "Payment recorded";
        if (paid >= amount(bill)) return "Paid";
        return paid > 0 ? "Part paid" : "Unpaid";
    }

    static JSONObject matchingBill(JSONObject unit, String consumer, String month, String invoice) {
        JSONObject monthMatch = null;
        if (month.isEmpty() && invoice.isEmpty()) return null;
        for (JSONObject bill : Ledger.rows(unit, "bills")) {
            if (!consumer.equals(bill.optString("consumer", unit.optString("consumer")))) continue;
            String savedInvoice = bill.optString("invoice");
            if (!invoice.isEmpty() && invoice.equals(savedInvoice)) return bill;
            if (!month.isEmpty() && month.equals(bill.optString("month"))
                    && (savedInvoice.isEmpty() || invoice.isEmpty()) && monthMatch == null) {
                monthMatch = bill;
            }
        }
        return monthMatch;
    }

    static void excludeFromImport(JSONObject unit, String consumer, String month) throws JSONException {
        if (consumer.isEmpty() || month.isEmpty()) return;
        JSONObject excluded = unit.optJSONObject("excludedBills");
        if (excluded == null) {
            excluded = new JSONObject();
            unit.put("excludedBills", excluded);
        }
        excluded.put(consumer + "/" + month, true);
    }

    static void allowImport(JSONObject unit, String consumer, String month) {
        JSONObject excluded = unit.optJSONObject("excludedBills");
        if (excluded != null) excluded.remove(consumer + "/" + month);
    }

    static void saveLatest(JSONObject unit, JSONObject latest) throws JSONException {
        String consumer = latest.optString("consumer");
        if (!consumer.equals(unit.optString("consumer"))) return;
        unit.put("electricityStatus", latest);
        String month = latest.optString("month");
        String invoice = latest.optString("invoice");
        JSONObject bill = matchingBill(unit, consumer, month, invoice);
        if (bill == null && !month.isEmpty()) {
            JSONObject excluded = unit.optJSONObject("excludedBills");
            if (excluded != null && excluded.optBoolean(consumer + "/" + month)) return;
            String identity = unit.optString("id") + "/" + consumer + "/" + (invoice.isEmpty() ? month : invoice);
            String id = UUID.nameUUIDFromBytes(identity.getBytes(StandardCharsets.UTF_8)).toString();
            bill = new JSONObject().put("id", id).put("month", month).put("consumer", consumer);
            Ledger.array(unit, "bills").put(bill);
        }
        if (bill != null) {
            bill.put("invoice", invoice);
            if (latest.has("amount")) bill.put("providerAmount", latest.optLong("amount"));
        }
    }

    static JSONObject providerStatus(JSONObject unit, JSONObject bill) {
        JSONObject latest = unit.optJSONObject("electricityStatus");
        if (latest == null || !unit.optString("consumer").equals(latest.optString("consumer"))) return null;
        JSONObject match = matchingBill(unit, latest.optString("consumer"), latest.optString("month"), latest.optString("invoice"));
        return match != null && bill.optString("id").equals(match.optString("id")) ? latest : null;
    }
}
