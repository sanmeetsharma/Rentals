package com.sanmeetsharma.rentals;

import static com.sanmeetsharma.rentals.MainActivity.*;

import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.widget.EditText;
import android.widget.Spinner;

import org.json.JSONObject;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.Comparator;
import java.util.List;

final class RentalScreens {
    private static final String[] TYPES = {"Single room", "Multi-room", "Shop", "Apartment", "Other"};
    private final MainActivity app;

    RentalScreens(MainActivity app) { this.app = app; }

    void properties() {
        app.heading("Properties", "Manage buildings, rooms and shops");
        List<JSONObject> properties = Ledger.rows(app.state, "properties");
        app.action("＋ Add property", () -> editProperty(null));
        if (properties.isEmpty()) app.empty("No properties yet", "Add an address and create the rentals it contains.");
        for (JSONObject property : properties) {
            int count = Ledger.rows(property, "units").size();
            String detail = property.optString("address");
            app.card(property.optString("name"), detail.isEmpty() ? count + " rentals" : detail,
                    "›", () -> app.property(property.optString("id")));
        }
    }

    void property() {
        JSONObject property = app.property(app.state);
        app.heading(property.optString("name"), property.optString("address"));
        app.card("Property details", property.optString("notes"), "Edit", () -> editProperty(property));
        app.section("Rentals", "＋ Add", () -> editUnit(null));
        List<JSONObject> units = Ledger.rows(property, "units");
        if (units.isEmpty()) app.empty("No rentals yet", "Add a room, multi-room rental, apartment, or shop.");
        for (JSONObject unit : units) {
            JSONObject tenant = Ledger.current(unit, Ledger.today());
            String occupancy = tenant == null ? "Vacant" : tenant.optString("name");
            app.card(unit.optString("name"), unit.optString("type") + " · " + occupancy,
                    "›", () -> app.unit(unit.optString("id")));
        }
        app.section("Property documents", "＋ Attach", () -> app.library().attachmentPicker("property", ""));
        List<JSONObject> documents = Ledger.rows(property, "documents");
        if (documents.isEmpty()) app.empty("No documents", "Attach a PDF or photo from this device or Google Drive.");
        for (JSONObject document : documents) app.library().documentCard(document, "property", "");
    }

    void editProperty(JSONObject existing) {
        MainActivity.Form form = app.new Form(existing == null ? "Add property" : "Edit property");
        EditText name = form.field("Property name", field(existing, "name"), TEXT);
        EditText address = form.field("Address", field(existing, "address"), NOTES);
        EditText notes = form.field("Notes", field(existing, "notes"), NOTES);
        form.show("Save property", () -> {
            String title = required(name, "a property name");
            String[] id = {field(existing, "id")};
            app.mutate(root -> {
                JSONObject property = existing == null ? Ledger.create(root, "properties")
                        : Ledger.require(root, "properties", id[0]);
                property.put("name", title).put("address", value(address)).put("notes", value(notes));
                id[0] = property.optString("id");
            });
            app.property(id[0]);
        });
    }

    void unit() {
        JSONObject unit = app.unit(app.state);
        JSONObject current = Ledger.current(unit, Ledger.today());
        String count = unit.optInt("rooms") > 1 ? " · " + unit.optInt("rooms") + " rooms" : "";
        app.heading(unit.optString("name"), unit.optString("type") + count);
        app.card("Rental details", unit.optString("notes"), "Edit", () -> editUnit(unit));
        app.section("Current tenant", current == null ? "＋ Add" : "", current == null ? () -> editTenant(null) : null);
        if (current == null) app.empty("Vacant", "Add a tenancy with its start date, rent and contact details.");
        else {
            Ledger.Charge charge = Ledger.charge(app.property(app.state), unit, current, YearMonth.from(Ledger.today()));
            app.card(current.optString("name"), "Since " + date(current.optString("start")),
                    Ledger.money(charge.rent()) + "/mo", () -> app.tenant(current.optString("id")));
        }
        List<JSONObject> history = Ledger.rows(unit, "tenants");
        history.sort(Comparator.comparing((JSONObject tenant) -> tenant.optString("start")).reversed());
        app.section("Tenancy history", "", null);
        boolean any = false;
        for (JSONObject tenant : history) {
            if (current != null && current.optString("id").equals(tenant.optString("id"))) continue;
            any = true;
            app.card(tenant.optString("name"), period(tenant), "›", () -> app.tenant(tenant.optString("id")));
        }
        if (!any) app.empty("No other tenancies", "Past and future tenancies appear here.");
        electricity(unit);
    }

    private void editUnit(JSONObject existing) {
        MainActivity.Form form = app.new Form(existing == null ? "Add rental" : "Edit rental");
        EditText name = form.field("Rental name or number", field(existing, "name"), TEXT);
        Spinner types = form.choices("Rental type", TYPES, field(existing, "type"));
        EditText rooms = form.field("Rooms (for multi-room rentals)", existing == null ? "2"
                : Integer.toString(Math.max(2, existing.optInt("rooms", 2))), NUMBER);
        EditText consumer = form.field("HPSEBL consumer ID", field(existing, "consumer"), NUMBER);
        EditText notes = form.field("Notes", field(existing, "notes"), NOTES);
        form.show("Save rental", () -> {
            String title = required(name, "a rental name");
            String type = types.getSelectedItem().toString();
            int count = "Multi-room".equals(type) ? integer(rooms, 2, 500, "a room count") : 1;
            String consumerId = value(consumer);
            if (!consumerId.isEmpty() && !consumerId.matches("[0-9]{1,24}")) {
                throw new IllegalArgumentException("Enter a valid numeric consumer ID.");
            }
            String[] id = {field(existing, "id")};
            app.mutate(root -> {
                JSONObject property = app.property(root);
                JSONObject unit = existing == null ? Ledger.create(property, "units") : Ledger.require(property, "units", id[0]);
                unit.put("name", title).put("type", type).put("rooms", count)
                        .put("consumer", consumerId).put("notes", value(notes));
                id[0] = unit.optString("id");
            });
            app.unit(id[0]);
        });
    }

    void tenant() {
        JSONObject tenant = app.tenant(app.state);
        JSONObject unit = app.unit(app.state);
        JSONObject property = app.property(app.state);
        app.heading(tenant.optString("name"), property.optString("name") + " · " + unit.optString("name"));
        String details = period(tenant) + "\n" + tenant.optInt("household", 1) + " people";
        if (!tenant.optString("occupation").isEmpty()) details += " · " + tenant.optString("occupation");
        if (!tenant.optString("phone").isEmpty()) details += "\n" + tenant.optString("phone");
        if (!tenant.optString("notes").isEmpty()) details += "\n" + tenant.optString("notes");
        app.card("Tenancy details", details, "Edit", () -> editTenant(tenant));
        if (tenant.optString("end").isEmpty() || LocalDate.parse(tenant.optString("end")).isAfter(Ledger.today())) {
            app.card("End tenancy", "Save a move-out date and keep the rent history.", "›", () -> endTenant(tenant));
        }
        app.section("Tenant ID", "＋ Attach", () -> app.showPrivateDialog(new AlertDialog.Builder(app)
                .setTitle("Attach tenant ID")
                .setMessage("Use a masked Aadhaar copy or another ID the tenant has agreed to share. Cover the full Aadhaar number and QR code before attaching.")
                .setPositiveButton("Choose file", (d, w) -> app.library().attachmentPicker("tenant", ""))
                .setNegativeButton("Cancel", null)));
        List<JSONObject> documents = Ledger.rows(tenant, "documents");
        if (documents.isEmpty()) app.empty("No ID attached", "Add a masked Aadhaar photo or another proof of identity.");
        for (JSONObject document : documents) app.library().documentCard(document, "tenant", "");

        app.section("Rent changes", "＋ Add", () -> changeRent(tenant));
        List<JSONObject> rates = Ledger.rows(tenant, "rates");
        for (int i = rates.size() - 1; i >= 0; i--) {
            JSONObject rate = rates.get(i);
            app.card(Ledger.money(rate.optLong("amount")) + " per month", "From " + rate.optString("month")
                    + (rate.optString("recorded").isEmpty() ? "" : " · Recorded " + date(rate.optString("recorded"))), "", null);
        }

        app.section("Monthly rent and payments", "Find month", () -> findMonth(property, unit, tenant));
        YearMonth month = YearMonth.from(Ledger.today());
        LocalDate start = LocalDate.parse(tenant.optString("start"));
        YearMonth first = YearMonth.from(start);
        if (!tenant.optString("end").isEmpty()) {
            YearMonth last = YearMonth.from(LocalDate.parse(tenant.optString("end")));
            if (last.isBefore(month)) month = last;
        }
        if (month.isBefore(first)) month = first;
        for (int i = 0; i < 12 && !month.isBefore(first); i++, month = month.minusMonths(1)) {
            app.chargeCard(Ledger.charge(property, unit, tenant, month));
        }
    }

    private void editTenant(JSONObject existing) {
        MainActivity.Form form = app.new Form(existing == null ? "Add tenancy" : "Edit tenancy");
        EditText name = form.field("Tenant name", field(existing, "name"), TEXT);
        EditText phone = form.field("Mobile with country code", field(existing, "phone"), PHONE);
        EditText occupation = form.field("Occupation", field(existing, "occupation"), TEXT);
        EditText household = form.field("People in household", existing == null ? "1" : Integer.toString(existing.optInt("household", 1)), NUMBER);
        EditText start = form.field("Start (YYYY-MM-DD)", existing == null ? Ledger.today().toString() : field(existing, "start"), TEXT);
        if (existing != null) start.setEnabled(false);
        EditText end = form.field("End (YYYY-MM-DD), if known", field(existing, "end"), TEXT);
        EditText rent = existing == null ? form.field("Monthly rent (₹)", "", MONEY) : null;
        EditText due = form.field("Rent due day (1–31)", existing == null ? "1" : Integer.toString(existing.optInt("dueDay", 1)), NUMBER);
        EditText notes = form.field("Tenancy notes", field(existing, "notes"), NOTES);
        form.show("Save tenancy", () -> {
            String title = required(name, "the tenant’s name");
            String mobile = phone(value(phone));
            int people = integer(household, 1, 500, "a household size");
            LocalDate begin = parseDate(value(start));
            LocalDate finish = value(end).isEmpty() ? null : parseDate(value(end));
            long paise = rent == null ? 0 : Ledger.paise(value(rent));
            int dueDay = integer(due, 1, 31, "a rent due day");
            String[] id = {field(existing, "id")};
            app.mutate(root -> {
                JSONObject unit = app.unit(root);
                Ledger.validateTenancy(unit, id[0], begin, finish);
                JSONObject tenant = existing == null ? Ledger.create(unit, "tenants")
                        : Ledger.require(unit, "tenants", id[0]);
                guardEnd(tenant, finish);
                tenant.put("name", title).put("phone", mobile).put("occupation", value(occupation))
                        .put("household", people).put("start", begin.toString())
                        .put("end", finish == null ? "" : finish.toString()).put("dueDay", dueDay).put("notes", value(notes));
                if (existing == null) {
                    Ledger.create(tenant, "rates").put("month", YearMonth.from(begin).toString()).put("amount", paise)
                            .put("recorded", Ledger.today().toString());
                }
                id[0] = tenant.optString("id");
            });
            app.tenant(id[0]);
        });
    }

    private void endTenant(JSONObject tenant) {
        MainActivity.Form form = app.new Form("End tenancy");
        EditText end = form.field("Last day (YYYY-MM-DD)", Ledger.today().toString(), TEXT);
        form.show("Save move-out", () -> {
            LocalDate date = parseDate(value(end));
            app.mutate(root -> {
                LocalDate start = LocalDate.parse(tenant.optString("start"));
                Ledger.validateTenancy(app.unit(root), tenant.optString("id"), start, date);
                JSONObject current = app.tenant(root);
                guardEnd(current, date);
                current.put("end", date.toString());
            });
        });
    }

    private static void guardEnd(JSONObject tenant, LocalDate end) {
        if (end == null) return;
        YearMonth last = YearMonth.from(end);
        for (JSONObject payment : Ledger.rows(tenant, "payments")) {
            if (YearMonth.parse(payment.optString("month")).isAfter(last)) {
                throw new IllegalArgumentException("The end date would exclude a month with a recorded payment.");
            }
        }
    }

    private void changeRent(JSONObject tenant) {
        MainActivity.Form form = app.new Form("Change monthly rent");
        EditText month = form.field("Effective month (YYYY-MM)", YearMonth.from(Ledger.today()).plusMonths(1).toString(), TEXT);
        EditText amount = form.field("New monthly rent (₹)", "", MONEY);
        form.show("Save change", () -> {
            YearMonth effective = parseMonth(value(month));
            long paise = Ledger.paise(value(amount));
            app.mutate(root -> {
                JSONObject current = app.tenant(root);
                if (Ledger.charge(app.property(root), app.unit(root), current, effective) == null) {
                    throw new IllegalArgumentException("Choose a month within the tenancy.");
                }
                YearMonth next = null;
                for (JSONObject rate : Ledger.rows(tenant, "rates")) {
                    YearMonth from = YearMonth.parse(rate.optString("month"));
                    if (from.isAfter(effective) && (next == null || from.isBefore(next))) next = from;
                }
                for (JSONObject payment : Ledger.rows(current, "payments")) {
                    YearMonth paid = YearMonth.parse(payment.optString("month"));
                    if (!paid.isBefore(effective) && (next == null || paid.isBefore(next))) {
                        throw new IllegalArgumentException("Choose a month after the payments already recorded for this rent period.");
                    }
                }
                Ledger.create(current, "rates").put("month", effective.toString()).put("amount", paise)
                        .put("recorded", Ledger.today().toString());
            });
        });
    }

    private void findMonth(JSONObject property, JSONObject unit, JSONObject tenant) {
        MainActivity.Form form = app.new Form("Find a rent month");
        EditText month = form.field("Month (YYYY-MM)", YearMonth.from(Ledger.today()).toString(), TEXT);
        form.show("Open month", () -> {
            Ledger.Charge charge = Ledger.charge(property, unit, tenant, parseMonth(value(month)));
            if (charge == null) throw new IllegalArgumentException("That month is outside the tenancy.");
            app.showCharge(charge);
        });
    }

    private void electricity(JSONObject unit) {
        app.section("Electricity bills", "＋ Add", () -> editBill(null));
        String consumer = unit.optString("consumer");
        if (consumer.isEmpty()) app.info("Add the HPSEBL consumer ID in Rental details.");
        else {
            app.card("Look up latest HPSEBL bill", "Consumer ID " + consumer, "›", () ->
                    app.startActivityForResult(new Intent(app, HpseblActivity.class)
                            .putExtra("consumer", consumer).putExtra("property", app.propertyId)
                            .putExtra("unit", app.unitId), REQUEST_HPSEBL));
            app.card("HPSEBL bill history", "Open the official consumer portal", "›",
                    () -> app.launch(new Intent(Intent.ACTION_VIEW, Uri.parse(HpseblActivity.HISTORY_URL))));
        }
        List<JSONObject> bills = Ledger.rows(unit, "bills");
        bills.sort(Comparator.comparing((JSONObject bill) -> bill.optString("month")).reversed());
        if (bills.isEmpty()) app.empty("No saved bills", "Save a bill from HPSEBL or attach a downloaded PDF.");
        for (int i = 0; i < bills.size(); i++) {
            JSONObject bill = bills.get(i);
            String title = bill.optString("month") + (i == 0 ? " · Latest saved" : "");
            String amount = bill.has("amount") ? Ledger.money(bill.optLong("amount")) : "Amount unrecorded";
            app.card(title, amount, bill.has("doc") ? "View" : "›", () -> billActions(bill));
        }
    }

    private void billActions(JSONObject bill) {
        JSONObject doc = bill.optJSONObject("doc");
        AlertDialog.Builder dialog = new AlertDialog.Builder(app).setTitle("Electricity bill · " + bill.optString("month"))
                .setNegativeButton("Close", null).setNeutralButton("Edit details", (d, w) -> editBill(bill));
        if (doc == null) dialog.setPositiveButton("Attach file", (d, w) -> app.library().attachmentPicker("bill", bill.optString("id")));
        else dialog.setPositiveButton("View file", (d, w) -> app.library().documentMenu(doc, "bill", bill.optString("id")));
        app.showPrivateDialog(dialog);
    }

    private void editBill(JSONObject bill) {
        MainActivity.Form form = app.new Form(bill == null ? "Add electricity bill" : "Edit electricity bill");
        EditText month = form.field("Billing month (YYYY-MM)", bill == null ? YearMonth.from(Ledger.today()).toString() : field(bill, "month"), TEXT);
        EditText amount = form.field("Bill amount (₹), optional", bill != null && bill.has("amount") ? Ledger.amountInput(bill.optLong("amount")) : "", MONEY);
        EditText notes = form.field("Notes", field(bill, "notes"), NOTES);
        form.show("Save bill", () -> {
            YearMonth period = parseMonth(value(month));
            String entered = value(amount);
            long paise = entered.isEmpty() || entered.matches("0+(\\.0{1,2})?") ? 0 : Ledger.paise(entered);
            String[] id = {field(bill, "id")};
            app.mutate(root -> {
                JSONObject unit = app.unit(root);
                JSONObject record = bill == null ? Ledger.create(unit, "bills") : Ledger.require(unit, "bills", id[0]);
                record.put("month", period.toString()).put("notes", value(notes));
                if (bill == null) record.put("consumer", unit.optString("consumer"));
                if (entered.isEmpty()) record.remove("amount");
                else record.put("amount", paise);
                id[0] = record.optString("id");
            });
            if (bill == null) {
                app.showPrivateDialog(new AlertDialog.Builder(app).setTitle("Bill saved").setMessage("Attach the bill PDF or photo?")
                        .setPositiveButton("Attach file", (d, w) -> app.library().attachmentPicker("bill", id[0]))
                        .setNegativeButton("Later", null));
            }
        });
    }

    private static String phone(String input) {
        if (input.isEmpty()) return "";
        String cleaned = input.replaceAll("[() -]", "");
        if (cleaned.matches("[6-9][0-9]{9}")) cleaned = "+91" + cleaned;
        if (!cleaned.matches("\\+[1-9][0-9]{7,14}")) throw new IllegalArgumentException("Enter a mobile number with country code.");
        return cleaned;
    }

    private static String period(JSONObject tenant) {
        String start = date(tenant.optString("start"));
        String end = date(tenant.optString("end"));
        return end.isEmpty() ? "From " + start : start + " to " + end;
    }

    private static String field(JSONObject value, String name) { return value == null ? "" : value.optString(name); }
}
