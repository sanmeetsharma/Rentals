package com.sanmeetsharma.rentals;

import static com.sanmeetsharma.rentals.MainActivity.*;

import android.content.Intent;
import android.net.Uri;
import android.widget.EditText;

import org.json.JSONObject;

import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

final class ElectricityScreens {
    private static final ExecutorService LOOKUPS = Executors.newFixedThreadPool(3);
    private static final DateTimeFormatter CHECKED = DateTimeFormatter.ofPattern("d MMM, h:mm a", Locale.ENGLISH)
            .withZone(Ledger.INDIA);

    private final MainActivity app;
    private final Set<String> refreshing = new HashSet<>();
    private final Set<String> failed = new HashSet<>();

    ElectricityScreens(MainActivity app) { this.app = app; }

    void refresh(String onlyConsumer) {
        if (app.state == null || app.vault == null) return;
        Set<String> consumers = new HashSet<>();
        for (JSONObject property : Ledger.rows(app.state, "properties")) {
            for (JSONObject unit : Ledger.rows(property, "units")) {
                String consumer = unit.optString("consumer");
                if (HpseblLatestBill.validConsumer(consumer)
                        && (onlyConsumer.isEmpty() || onlyConsumer.equals(consumer))) consumers.add(consumer);
            }
        }
        Vault vault = app.vault;
        boolean started = false;
        for (String consumer : consumers) {
            if (!refreshing.add(consumer)) continue;
            started = true;
            failed.remove(consumer);
            LOOKUPS.execute(() -> {
                boolean success = lookup(vault, consumer);
                app.runOnUiThread(() -> {
                    refreshing.remove(consumer);
                    if (!success) failed.add(consumer);
                    if (app.vault == vault) app.afterUnlock(() -> {
                        app.electricityRefreshed();
                        if (success) app.recordsChanged();
                    });
                });
            });
        }
        if (started) app.electricityRefreshed();
    }

    private boolean lookup(Vault vault, String consumer) {
        try {
            JSONObject latest = HpseblLatestBill.fetch(consumer);
            vault.update(root -> {
                for (JSONObject property : Ledger.rows(root, "properties")) {
                    for (JSONObject unit : Ledger.rows(property, "units")) Electricity.saveLatest(unit, latest);
                }
            });
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    void unit(JSONObject unit) {
        String consumer = unit.optString("consumer");
        app.section("Electricity bills", HpseblLatestBill.validConsumer(consumer) ? "Refresh" : "",
                HpseblLatestBill.validConsumer(consumer) ? () -> refresh(consumer) : null);
        if (consumer.isEmpty()) app.info("Add a consumer ID using Edit to check HPSEBL.");
        else {
            app.info("Consumer ID " + consumer);
            app.info(providerSummary(unit));
        }

        List<JSONObject> bills = Ledger.rows(unit, "bills");
        bills.sort(Comparator.comparing((JSONObject bill) -> bill.optString("month")).reversed());
        if (bills.isEmpty()) app.info("No monthly electricity bills saved.");
        for (JSONObject bill : bills) {
            JSONObject provider = Electricity.providerStatus(unit, bill);
            String details = Electricity.hasAmount(bill) ? Ledger.money(Electricity.amount(bill)) : "Bill amount unrecorded";
            if (bill.has("consumer") && !consumer.equals(bill.optString("consumer")) && !bill.optString("consumer").isEmpty()) {
                details += " · ID " + bill.optString("consumer");
            }
            String status = provider == null || onlineStatus(provider).isEmpty()
                    ? Electricity.localStatus(bill) : onlineStatus(provider);
            app.card(monthLabel(bill.optString("month")), details, status, () -> app.bill(bill.optString("id")));
        }

        app.body.addView(app.ui.button("Add bill", false, () -> editBill(null)));
        if (!consumer.isEmpty()) {
            app.ui.gap(app.body, 7);
            app.card("HPSEBL bill viewer", "", "Open", () ->
                    app.startActivityForResult(new Intent(app, HpseblActivity.class)
                            .putExtra("consumer", consumer).putExtra("property", app.propertyId)
                            .putExtra("unit", app.unitId), REQUEST_HPSEBL));
            app.card("HPSEBL bill history", "", "Open",
                    () -> app.launch(new Intent(Intent.ACTION_VIEW, Uri.parse(HpseblActivity.HISTORY_URL))));
        }
    }

    void bill() {
        JSONObject unit = app.unit(app.state);
        JSONObject bill = app.bill(app.state);
        String consumer = bill.optString("consumer", unit.optString("consumer"));
        app.heading(monthLabel(bill.optString("month")), consumer.isEmpty() ? unit.optString("name") : "Consumer ID " + consumer,
                "Edit", () -> editBill(bill));
        app.empty(Electricity.hasAmount(bill) ? Ledger.money(Electricity.amount(bill)) : "Amount unrecorded",
                Electricity.localStatus(bill) + " in Rentals · " + Ledger.money(Electricity.recorded(bill)) + " recorded");
        if (!bill.optString("notes").isEmpty()) app.info(bill.optString("notes"));

        JSONObject provider = Electricity.providerStatus(unit, bill);
        if (provider != null) {
            app.section("HPSEBL status", "Refresh", () -> refresh(unit.optString("consumer")));
            app.info(providerSummary(unit));
            if (provider.has("due")) app.info("Bill due " + date(provider.optString("due")));
        }

        app.section("Payments", "Record payment", () -> recordPayment(bill));
        List<JSONObject> payments = Ledger.rows(bill, "payments");
        payments.sort(Comparator.comparing((JSONObject payment) -> payment.optString("date")).reversed());
        if (payments.isEmpty()) app.info("No payments recorded.");
        for (JSONObject payment : payments) {
            String id = payment.optString("id");
            JSONObject proof = payment.optJSONObject("proof");
            String notes = payment.optString("notes");
            app.card(Ledger.money(payment.optLong("amount")), date(payment.optString("date"))
                            + (notes.isEmpty() ? "" : "\n" + notes), "", null,
                    proof == null ? "Attach proof" : "View proof", proof == null
                            ? () -> app.library().paymentProofPicker(bill.optString("id"), id)
                            : () -> app.library().paymentProofMenu(proof, bill.optString("id"), id));
        }

        app.section("Bill document", "", null);
        JSONObject document = bill.optJSONObject("doc");
        if (document == null) app.body.addView(app.ui.button("Attach bill", false,
                () -> app.library().attachmentPicker("bill", bill.optString("id"))));
        else app.library().documentCard(document, "bill", bill.optString("id"));
    }

    private String providerSummary(JSONObject unit) {
        String consumer = unit.optString("consumer");
        if (!HpseblLatestBill.validConsumer(consumer)) return "HPSEBL requires a 12-digit consumer ID.";
        JSONObject latest = unit.optJSONObject("electricityStatus");
        if (refreshing.contains(consumer)) return "Checking HPSEBL…";
        String status = latest == null ? "" : onlineStatus(latest);
        if (latest == null) {
            return failed.contains(consumer) ? "HPSEBL unavailable. Tap Refresh to try again." : "Awaiting HPSEBL check.";
        }
        String checked = CHECKED.format(Instant.parse(latest.optString("checked")));
        String summary = status.isEmpty() ? "HPSEBL did not report a live payment status." : "HPSEBL · " + status;
        if (latest.has("month")) summary += " · " + monthLabel(latest.optString("month"));
        return summary + "\n" + (failed.contains(consumer) ? "Refresh failed · Last checked " : "Checked ") + checked;
    }

    private static String onlineStatus(JSONObject provider) {
        String status = switch (provider.optString("status")) {
            case "paid" -> "Paid";
            case "unpaid" -> "Unpaid";
            case "partial" -> "Part paid";
            case "pending" -> "Payment pending";
            default -> "";
        };
        if (!provider.has("balance")) return status;
        long balance = provider.optLong("balance");
        String amount = balance <= 0 ? "No balance due" : Ledger.money(balance) + " outstanding";
        return status.isEmpty() ? amount : status + " · " + amount;
    }

    private void editBill(JSONObject bill) {
        MainActivity.Form form = app.new Form(bill == null ? "Add electricity bill" : "Edit electricity bill");
        EditText month = form.field("Billing month (YYYY-MM)", bill == null ? YearMonth.from(Ledger.today()).toString()
                : bill.optString("month"), TEXT);
        EditText amount = form.field("Bill amount (₹), optional", bill != null && Electricity.hasAmount(bill)
                ? Ledger.amountInput(Electricity.amount(bill)) : "", MONEY);
        EditText notes = form.field("Notes", bill == null ? "" : bill.optString("notes"), NOTES);
        form.show("Save bill", () -> {
            String period = parseMonth(value(month)).toString();
            String entered = value(amount);
            long paise = entered.isEmpty() || entered.matches("0+(\\.0{1,2})?") ? 0 : Ledger.paise(entered);
            String[] id = {bill == null ? "" : bill.optString("id")};
            app.mutate(root -> {
                JSONObject unit = app.unit(root);
                String consumer = bill == null ? unit.optString("consumer") : bill.optString("consumer", unit.optString("consumer"));
                if ((bill == null || !period.equals(bill.optString("month")))
                        && Electricity.matchingBill(unit, consumer, period, "") != null) {
                    throw new IllegalArgumentException("A bill already exists for that month and consumer ID.");
                }
                JSONObject record = bill == null ? Ledger.create(unit, "bills") : Ledger.require(unit, "bills", id[0]);
                checkEdit(bill, record, "month", "amount", "notes");
                record.put("month", period).put("notes", value(notes));
                if (bill == null) record.put("consumer", consumer);
                if (entered.isEmpty()) record.remove("amount");
                else record.put("amount", paise);
                id[0] = record.optString("id");
            });
            if (bill == null) app.bill(id[0]);
        });
    }

    private void recordPayment(JSONObject bill) {
        String billId = bill.optString("id");
        MainActivity.Form form = app.new Form("Record electricity payment");
        long balance = Electricity.amount(bill) - Electricity.recorded(bill);
        EditText amount = form.field("Amount paid (₹)", balance > 0 ? Ledger.amountInput(balance) : "", MONEY);
        EditText received = form.dateField("Payment date", Ledger.today().toString(), false);
        EditText notes = form.field("Notes or payment reference", "", NOTES);
        String[] proofFor = {""};
        form.show("Save payment", () -> {
            long paid = Ledger.paise(value(amount));
            LocalDate day = parseDate(value(received));
            if (day.isAfter(Ledger.today())) throw new IllegalArgumentException("Payment date cannot be in the future.");
            app.mutate(root -> {
                JSONObject payment = Ledger.create(Ledger.require(app.unit(root), "bills", billId), "payments");
                payment.put("amount", paid).put("date", day.toString()).put("notes", value(notes));
                proofFor[0] = payment.optString("id");
            });
            app.showPrivateDialog(new android.app.AlertDialog.Builder(app)
                    .setTitle("Payment recorded").setMessage("Attach a receipt or screenshot?")
                    .setPositiveButton("Attach proof", (dialog, which) -> app.library().paymentProofPicker(billId, proofFor[0]))
                    .setNegativeButton("Later", null));
        });
    }
}
