package com.sanmeetsharma.rentals;

import static com.sanmeetsharma.rentals.MainActivity.*;

import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.widget.EditText;
import android.widget.LinearLayout;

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

    void entry(JSONObject unit) {
        List<JSONObject> bills = savedBills(unit);
        if (bills.isEmpty()) {
            editBill(null);
            return;
        }
        app.showPrivateDialog(new AlertDialog.Builder(app).setTitle("Electricity bill entry")
                .setItems(new String[]{"Add bill", "Record bill payment"}, (d, which) -> {
                    if (which == 0) editBill(null);
                    else if (bills.size() == 1) editPayment(bills.get(0), null);
                    else {
                        String[] months = bills.stream().map(bill -> monthLabel(bill.optString("month"))
                                        + " · " + Electricity.localStatus(bill))
                                .toArray(String[]::new);
                        app.showPrivateDialog(new AlertDialog.Builder(app).setTitle("Choose a bill")
                                .setItems(months, (pick, index) -> editPayment(bills.get(index), null))
                                .setNegativeButton("Cancel", null));
                    }
                }).setNegativeButton("Cancel", null));
    }

    private List<JSONObject> savedBills(JSONObject unit) {
        List<JSONObject> bills = Ledger.rows(unit, "bills");
        bills.sort(Comparator.comparing((JSONObject bill) -> bill.optString("month")).reversed());
        return bills;
    }

    void history(JSONObject unit) {
        app.usePattern(Ui.BLUE_PATTERN_BG, Ui.BLUE_PATTERN_LINE);
        String consumer = unit.optString("consumer");
        app.heading("Bill history", unit.optString("name"), "Add bill", () -> editBill(null));
        LinearLayout online = electricityPanel("HPSEBL", consumer.isEmpty()
                ? "Add the consumer ID in the rental settings." : "Consumer ID " + consumer);
        if (!consumer.isEmpty()) {
            app.ui.gap(online, 7);
            online.addView(app.ui.text(providerSummary(unit), 13, Ui.BLUE_SOFT, false));
        }
        if (HpseblLatestBill.validConsumer(consumer)) {
            app.ui.gap(online, 10);
            online.addView(app.ui.button("Refresh", 0, Ui.BLUE, Ui.BLUE_SOFT, () -> refresh(consumer)));
        }
        app.body.addView(online);
        List<JSONObject> bills = savedBills(unit);
        app.section("Saved bills", "", null);
        if (bills.isEmpty()) app.info("No electricity bills saved.");
        for (JSONObject bill : bills) {
            JSONObject provider = Electricity.providerStatus(unit, bill);
            List<JSONObject> payments = billPayments(bill);
            String details = Electricity.hasAmount(bill) ? Ledger.money(Electricity.amount(bill)) : "Bill amount unrecorded";
            if (!payments.isEmpty()) {
                String paidDate = payments.get(0).optString("date");
                details += payments.size() == 1 && !paidDate.isEmpty()
                        ? " · Paid " + date(paidDate)
                        : " · " + Ledger.money(Electricity.recorded(bill)) + " recorded";
            }
            if (payments.stream().anyMatch(payment -> payment.has("proof"))) details += " · Proof attached";
            if (bill.has("doc")) details += " · Bill attached";
            if (bill.has("consumer") && !consumer.equals(bill.optString("consumer")) && !bill.optString("consumer").isEmpty()) {
                details += " · ID " + bill.optString("consumer");
            }
            String status = provider == null || onlineStatus(provider).isEmpty()
                    ? Electricity.localStatus(bill) : onlineStatus(provider);
            String billConsumer = bill.optString("consumer", consumer);
            List<MainActivity.CardAction> actions = List.of(
                    new MainActivity.CardAction("Pay", Ui.BLUE, Ui.BLUE_SOFT, () -> payBill(bill)),
                    new MainActivity.CardAction("Proof", Ui.BLUE, Ui.BLUE_SOFT, () -> billProof(bill)),
                    new MainActivity.CardAction("Show bill", Ui.BLUE, Ui.BLUE_SOFT, () -> showBill(bill, billConsumer)));
            app.historyCard(Ui.BLUE_CARD_LINE, Ui.BLUE, monthLabel(bill.optString("month")), details, status,
                    () -> app.bill(bill.optString("id")), () -> editBill(bill), Ui.BLUE_SOFT, actions);
        }

        if (!consumer.isEmpty() || !bills.isEmpty()) {
            app.section("HPSEBL portal", "", null);
            if (!consumer.isEmpty()) {
                app.card("HPSEBL bill viewer", "Check latest bill on official portal", "Open", () ->
                        app.startActivityForResult(new Intent(app, HpseblActivity.class)
                                .putExtra("consumer", consumer).putExtra("property", app.propertyId)
                                .putExtra("unit", app.unitId), REQUEST_HPSEBL));
            }
            app.card("HPSEBL bill history", "Official portal for older bills", "Open",
                    () -> app.launch(new Intent(Intent.ACTION_VIEW, Uri.parse(HpseblActivity.HISTORY_URL))));
        }
    }

    private List<JSONObject> billPayments(JSONObject bill) {
        List<JSONObject> payments = Ledger.rows(bill, "payments");
        payments.sort(Comparator.comparing((JSONObject payment) -> payment.optString("date")).reversed());
        return payments;
    }

    private void payBill(JSONObject bill) {
        List<JSONObject> payments = billPayments(bill);
        long remaining = Electricity.hasAmount(bill) ? Electricity.amount(bill) - Electricity.recorded(bill) : 0;
        if (payments.isEmpty() || !Electricity.hasAmount(bill) || remaining > 0) {
            editPayment(bill, null);
            return;
        }
        if (payments.size() == 1) {
            app.showPrivateDialog(new AlertDialog.Builder(app)
                    .setTitle(monthLabel(bill.optString("month")) + " payment")
                    .setMessage("This bill already has a recorded payment.")
                    .setPositiveButton("Edit payment", (d, w) -> editPayment(bill, payments.get(0)))
                    .setNeutralButton("Record another", (d, w) -> editPayment(bill, null))
                    .setNegativeButton("Cancel", null));
        } else {
            String[] labels = new String[payments.size() + 1];
            for (int i = 0; i < payments.size(); i++) {
                JSONObject p = payments.get(i);
                labels[i] = "Edit " + Ledger.money(p.optLong("amount")) + " · " + date(p.optString("date"));
            }
            labels[payments.size()] = "Record another payment";
            app.showPrivateDialog(new AlertDialog.Builder(app)
                    .setTitle(monthLabel(bill.optString("month")) + " payments")
                    .setItems(labels, (d, which) -> editPayment(bill,
                            which < payments.size() ? payments.get(which) : null))
                    .setNegativeButton("Cancel", null));
        }
    }

    private void billProof(JSONObject bill) {
        List<JSONObject> payments = billPayments(bill);
        String billId = bill.optString("id");
        if (payments.isEmpty()) {
            app.showPrivateDialog(new AlertDialog.Builder(app)
                    .setTitle("No payment recorded")
                    .setMessage("Record a payment first, then attach its receipt or screenshot.")
                    .setPositiveButton("Record payment", (d, w) -> editPayment(bill, null))
                    .setNegativeButton("Cancel", null));
        } else if (payments.size() == 1) {
            JSONObject payment = payments.get(0);
            JSONObject proof = payment.optJSONObject("proof");
            if (proof == null) app.library().paymentProofPicker(billId, payment.optString("id"));
            else app.library().paymentProofMenu(proof, billId, payment.optString("id"));
        } else {
            String[] labels = payments.stream().map(payment -> {
                JSONObject proof = payment.optJSONObject("proof");
                return Ledger.money(payment.optLong("amount")) + " · " + date(payment.optString("date"))
                        + (proof == null ? " · Attach proof" : " · View proof");
            }).toArray(String[]::new);
            app.showPrivateDialog(new AlertDialog.Builder(app)
                    .setTitle("Payment proof")
                    .setItems(labels, (d, which) -> {
                        JSONObject payment = payments.get(which);
                        JSONObject proof = payment.optJSONObject("proof");
                        if (proof == null) app.library().paymentProofPicker(billId, payment.optString("id"));
                        else app.library().paymentProofMenu(proof, billId, payment.optString("id"));
                    })
                    .setNegativeButton("Cancel", null));
        }
    }

    private void showBill(JSONObject bill, String consumer) {
        JSONObject document = bill.optJSONObject("doc");
        if (document != null) {
            app.library().preview(document);
            return;
        }
        AlertDialog.Builder dialog = new AlertDialog.Builder(app)
                .setTitle(monthLabel(bill.optString("month")) + " bill")
                .setMessage("No bill file is attached for this month yet.")
                .setPositiveButton("Attach bill", (d, w) -> app.library().attachmentPicker("bill", bill.optString("id")))
                .setNegativeButton("Cancel", null);
        if (!consumer.isEmpty()) {
            dialog.setNeutralButton("HPSEBL bill viewer", (d, w) ->
                    app.startActivityForResult(new Intent(app, HpseblActivity.class)
                            .putExtra("consumer", consumer).putExtra("property", app.propertyId)
                            .putExtra("unit", app.unitId), REQUEST_HPSEBL));
        }
        app.showPrivateDialog(dialog);
    }

    void bill() {
        app.usePattern(Ui.BLUE_PATTERN_BG, Ui.BLUE_PATTERN_LINE);
        JSONObject unit = app.unit(app.state);
        JSONObject bill = app.bill(app.state);
        String consumer = bill.optString("consumer", unit.optString("consumer"));
        app.heading(monthLabel(bill.optString("month")), consumer.isEmpty() ? unit.optString("name") : "Consumer ID " + consumer,
                "Edit", () -> editBill(bill));
        LinearLayout amount = electricityPanel("Electricity bill",
                Electricity.hasAmount(bill) ? Ledger.money(Electricity.amount(bill)) : "Amount unrecorded");
        app.ui.gap(amount, 7);
        amount.addView(app.ui.text(Electricity.localStatus(bill) + " in Rentals · "
                + Ledger.money(Electricity.recorded(bill)) + " recorded", 13, Ui.BLUE_SOFT, false));
        app.body.addView(amount);
        if (!bill.optString("notes").isEmpty()) app.info(bill.optString("notes"));

        JSONObject provider = Electricity.providerStatus(unit, bill);
        if (provider != null) {
            app.section("HPSEBL status", "Refresh", () -> refresh(unit.optString("consumer")));
            app.info(providerSummary(unit));
            if (provider.has("due")) app.info("Bill due " + date(provider.optString("due")));
        }

        app.section("Payments", "Record payment", () -> editPayment(bill, null));
        List<JSONObject> payments = Ledger.rows(bill, "payments");
        payments.sort(Comparator.comparing((JSONObject payment) -> payment.optString("date")).reversed());
        if (payments.isEmpty()) app.info("No payments recorded.");
        for (JSONObject payment : payments) {
            String id = payment.optString("id");
            JSONObject proof = payment.optJSONObject("proof");
            String notes = payment.optString("notes");
            app.card(Ledger.money(payment.optLong("amount")), date(payment.optString("date"))
                            + (notes.isEmpty() ? "" : "\n" + notes) + (proof == null ? "\nAttach proof" : "\nView proof"),
                    "", proof == null
                            ? () -> app.library().paymentProofPicker(bill.optString("id"), id)
                            : () -> app.library().paymentProofMenu(proof, bill.optString("id"), id),
                    "Edit", () -> editPayment(bill, payment));
        }

        app.section("Bill document", "", null);
        JSONObject document = bill.optJSONObject("doc");
        if (document == null) app.body.addView(app.ui.button("Attach bill", false,
                () -> app.library().attachmentPicker("bill", bill.optString("id"))));
        else app.library().documentCard(document, "bill", bill.optString("id"));
    }

    private LinearLayout electricityPanel(String label, String value) {
        LinearLayout panel = app.ui.vertical();
        panel.setPadding(app.ui.dp(16), app.ui.dp(15), app.ui.dp(16), app.ui.dp(15));
        app.ui.backdrop(panel, 0xff3b6090, Ui.BLUE);
        panel.addView(app.ui.text(label, 14, Ui.BLUE_SOFT, true));
        app.ui.gap(panel, 5);
        panel.addView(app.ui.text(value, 22, Color.WHITE, true));
        return panel;
    }

    private String providerSummary(JSONObject unit) {
        String consumer = unit.optString("consumer");
        return providerSummaryText(unit.optJSONObject("electricityStatus"), consumer,
                refreshing.contains(consumer), failed.contains(consumer));
    }

    static String providerSummaryText(JSONObject latest, String consumer, boolean isRefreshing, boolean isFailed) {
        if (!HpseblLatestBill.validConsumer(consumer)) return "HPSEBL requires a 12-digit consumer ID.";
        if (isRefreshing) return "Checking HPSEBL…";
        if (latest == null) {
            return isFailed ? "HPSEBL unavailable. Tap Refresh to try again." : "Awaiting HPSEBL check.";
        }
        String checked = CHECKED.format(Instant.parse(latest.optString("checked")));
        if ("clear".equals(latest.optString("status"))) {
            String message = latest.optString("message", "No outstanding amount");
            return "HPSEBL · " + message + "\nNo bill supplied · "
                    + (isFailed ? "Refresh failed · Last checked " : "Checked ") + checked;
        }
        String status = onlineStatus(latest);
        String summary = status.isEmpty() ? "HPSEBL did not report a live payment status." : "HPSEBL · " + status;
        if (latest.has("month")) summary += " · " + monthLabel(latest.optString("month"));
        return summary + "\n" + (isFailed ? "Refresh failed · Last checked " : "Checked ") + checked;
    }

    static String onlineStatus(JSONObject provider) {
        if ("clear".equals(provider.optString("status"))) {
            return provider.optString("message", "No outstanding amount");
        }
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
        CalendarField month = form.monthField("Billing month", bill == null ? YearMonth.from(Ledger.today()).toString()
                : bill.optString("month"), false);
        String unitConsumer = app.unit(app.state).optString("consumer");
        EditText consumerId = form.field("HPSEBL consumer ID", bill == null ? unitConsumer
                : bill.optString("consumer", unitConsumer), NUMBER);
        EditText amount = form.field("Bill amount (₹), optional", bill != null && Electricity.hasAmount(bill)
                ? Ledger.amountInput(Electricity.amount(bill)) : "", MONEY);
        EditText notes = form.field("Notes", bill == null ? "" : bill.optString("notes"), NOTES);
        Runnable delete = bill == null ? null : () -> app.confirmDelete("Delete electricity bill?",
                "This removes the saved bill, its payments, and attachments.", root -> {
                    JSONObject unit = app.unit(root);
                    JSONObject record = Ledger.require(unit, "bills", bill.optString("id"));
                    checkEdit(bill, record, "month", "consumer", "amount", "notes");
                    Electricity.excludeFromImport(unit, record.optString("consumer", unit.optString("consumer")),
                            record.optString("month"));
                    Ledger.delete(unit, "bills", record.optString("id"));
                });
        form.show("Save bill", () -> {
            String period = month.month().toString();
            String consumer = value(consumerId);
            if (!consumer.isEmpty() && !consumer.matches("[0-9]{1,24}")) {
                throw new IllegalArgumentException("Enter a valid numeric consumer ID.");
            }
            String entered = value(amount);
            long paise = entered.isEmpty() || entered.matches("0+(\\.0{1,2})?") ? 0 : Ledger.paise(entered);
            String[] id = {bill == null ? "" : bill.optString("id")};
            app.mutate(root -> {
                JSONObject unit = app.unit(root);
                JSONObject record = bill == null ? null : Ledger.require(unit, "bills", id[0]);
                checkEdit(bill, record, "month", "consumer", "amount", "notes");
                String previousConsumer = record == null ? "" : record.optString("consumer", unit.optString("consumer"));
                String previousMonth = record == null ? "" : record.optString("month");
                boolean moved = record != null && (!period.equals(previousMonth) || !consumer.equals(previousConsumer));
                JSONObject matching = Electricity.matchingBill(unit, consumer, period, "");
                if ((record == null || moved) && matching != null && matching != record) {
                    throw new IllegalArgumentException("A bill already exists for that month and consumer ID.");
                }
                if (record == null) record = Ledger.create(unit, "bills");
                if (moved) {
                    Electricity.excludeFromImport(unit, previousConsumer, previousMonth);
                    record.remove("invoice");
                    record.remove("providerAmount");
                }
                Electricity.allowImport(unit, consumer, period);
                record.put("month", period).put("consumer", consumer).put("notes", value(notes));
                if (entered.isEmpty()) record.remove("amount");
                else record.put("amount", paise);
                id[0] = record.optString("id");
            });
            if (bill == null) app.bill(id[0]);
        }, delete);
    }

    private void editPayment(JSONObject bill, JSONObject existing) {
        String billId = bill.optString("id");
        MainActivity.Form form = app.new Form(existing == null ? "Record electricity payment" : "Edit electricity payment");
        long initial = existing == null ? Electricity.amount(bill) - Electricity.recorded(bill) : existing.optLong("amount");
        EditText amount = form.field("Amount paid (₹)", initial > 0 ? Ledger.amountInput(initial) : "", MONEY);
        String date = existing == null ? "" : existing.optString("date");
        CalendarField received = form.dateField("Payment date", date.isEmpty() ? Ledger.today().toString() : date,
                false, Ledger.today());
        EditText notes = form.field("Notes or payment reference", existing == null ? "" : existing.optString("notes"), NOTES);
        Runnable delete = existing == null ? null : () -> app.confirmDelete("Delete electricity payment?",
                "This removes the recorded payment and its proof.", root -> {
                    JSONObject current = Ledger.require(app.unit(root), "bills", billId);
                    String id = existing.optString("id");
                    checkEdit(existing, Ledger.require(current, "payments", id), "amount", "date", "notes");
                    Ledger.delete(current, "payments", id);
                });
        String[] proofFor = {""};
        form.show("Save payment", () -> {
            long paid = Ledger.paise(value(amount));
            LocalDate day = received.date();
            if (day.isAfter(Ledger.today())) throw new IllegalArgumentException("Payment date cannot be in the future.");
            app.mutate(root -> {
                JSONObject current = Ledger.require(app.unit(root), "bills", billId);
                JSONObject payment = existing == null ? Ledger.create(current, "payments")
                        : Ledger.require(current, "payments", existing.optString("id"));
                checkEdit(existing, payment, "amount", "date", "notes");
                payment.put("amount", paid).put("date", day.toString()).put("notes", value(notes));
                proofFor[0] = payment.optString("id");
            });
            if (existing == null) app.showPrivateDialog(new android.app.AlertDialog.Builder(app)
                    .setTitle("Payment recorded").setMessage("Attach a receipt or screenshot?")
                    .setPositiveButton("Attach proof", (dialog, which) -> app.library().paymentProofPicker(billId, proofFor[0]))
                    .setNegativeButton("Later", null));
        }, delete);
    }
}
