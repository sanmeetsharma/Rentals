package com.sanmeetsharma.rentals;

import static com.sanmeetsharma.rentals.MainActivity.*;

import android.app.AlertDialog;
import android.graphics.Color;
import android.widget.EditText;
import android.widget.Spinner;
import android.widget.LinearLayout;

import org.json.JSONObject;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.Comparator;
import java.util.List;

final class RentalScreens {
    private static final String[] TYPES = {"Single room", "Multi-room", "Shop", "Apartment", "Other"};
    private final MainActivity app;
    final ElectricityScreens electricity;

    RentalScreens(MainActivity app) {
        this.app = app;
        electricity = new ElectricityScreens(app);
    }

    void properties() {
        app.heading("Properties", "", "Add property", () -> editProperty(null));
        List<JSONObject> properties = Ledger.rows(app.state, "properties");
        if (properties.isEmpty()) app.empty("No properties yet", "Add an address and create the rentals it contains.");
        for (JSONObject property : properties) {
            int count = Ledger.rows(property, "units").size();
            String address = property.optString("address");
            int floors = Ledger.rows(property, "floors").size();
            String detail = (address.isEmpty() ? "" : address + "\n") + count + " rentals · " + floors + " floors";
            app.card(property.optString("name"), detail, "", () -> app.property(property.optString("id")),
                    "Edit", () -> editProperty(property));
        }
    }

    void property() {
        JSONObject property = app.property(app.state);
        app.heading(property.optString("name"), property.optString("address"), "Edit", () -> editProperty(property));
        app.info(property.optString("notes"));
        app.section("Floors", "Add floor", () -> editFloor(null));
        List<JSONObject> units = Ledger.rows(property, "units");
        List<JSONObject> floors = Ledger.rows(property, "floors");
        if (floors.isEmpty()) app.info("Add a floor to organise the rentals in this property.");
        for (JSONObject floor : floors) {
            String id = floor.optString("id");
            app.section(floor.optString("name"), "Edit", () -> editFloor(floor));
            boolean any = false;
            for (JSONObject unit : units) {
                if (!id.equals(unit.optString("floor"))) continue;
                rentalCard(unit);
                any = true;
            }
            if (!any) app.info("No rentals on this floor.");
            app.body.addView(app.ui.button("Add rental here", false, () -> editUnit(null, id)));
        }
        app.section(floors.isEmpty() ? "Rentals" : "Unassigned rentals", "Add rental", () -> editUnit(null, ""));
        boolean unassigned = false;
        for (JSONObject unit : units) {
            if (Ledger.find(property, "floors", unit.optString("floor")) != null) continue;
            rentalCard(unit);
            unassigned = true;
        }
        if (!unassigned) app.info(floors.isEmpty() ? "No rentals yet." : "Every rental is assigned to a floor.");
        app.section("Property documents", "Attach", () -> app.library().attachmentPicker("property", ""));
        List<JSONObject> documents = Ledger.rows(property, "documents");
        if (documents.isEmpty()) app.info("No documents attached.");
        for (JSONObject document : documents) app.library().documentCard(document, "property", "");
    }

    private void rentalCard(JSONObject unit) {
        JSONObject tenant = Ledger.current(unit, Ledger.today());
        String occupancy = tenant == null ? "Vacant" : tenant.optString("name");
        app.card(unit.optString("name"), unit.optString("type") + " · " + occupancy, "›",
                () -> app.unit(unit.optString("id")));
    }

    private void editFloor(JSONObject existing) {
        MainActivity.Form form = app.new Form(existing == null ? "Add floor" : "Edit floor");
        EditText name = form.field("Floor name or number", field(existing, "name"), TEXT);
        form.show("Save floor", () -> {
            String title = required(name, "a floor name");
            String id = field(existing, "id");
            app.mutate(root -> {
                JSONObject property = app.property(root);
                for (JSONObject floor : Ledger.rows(property, "floors")) {
                    if (!id.equals(floor.optString("id")) && title.equalsIgnoreCase(floor.optString("name"))) {
                        throw new IllegalArgumentException("A floor with that name already exists.");
                    }
                }
                JSONObject floor = existing == null ? Ledger.create(property, "floors")
                        : Ledger.require(property, "floors", id);
                checkEdit(existing, floor, "name");
                floor.put("name", title);
            });
        });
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
                checkEdit(existing, property, "name", "address", "notes");
                property.put("name", title).put("address", value(address)).put("notes", value(notes));
                id[0] = property.optString("id");
            });
            if (existing == null) app.property(id[0]);
        });
    }

    void unit() {
        JSONObject unit = app.unit(app.state);
        JSONObject property = app.property(app.state);
        LocalDate today = Ledger.today();
        JSONObject current = Ledger.current(unit, today);
        JSONObject floor = Ledger.find(property, "floors", unit.optString("floor"));
        String subtitle = unit.optString("type");
        if (unit.optInt("rooms") > 1) subtitle += " · " + unit.optInt("rooms") + " rooms";
        if (floor != null) subtitle += " · " + floor.optString("name");
        app.heading(unit.optString("name"), subtitle, "Edit", () -> editUnit(unit, unit.optString("floor")));

        long rent = current == null ? unit.optLong("askingRent")
                : Ledger.charge(property, unit, current, YearMonth.from(today)).rent();
        LinearLayout rentSummary = app.ui.vertical();
        rentSummary.setPadding(app.ui.dp(20), app.ui.dp(18), app.ui.dp(20), app.ui.dp(18));
        app.ui.fill(rentSummary, Ui.GREEN, 21, Color.TRANSPARENT);
        rentSummary.addView(app.ui.text(current == null ? "Asking rent" : "Monthly rent", 14, 0xffdcebe0, true));
        app.ui.gap(rentSummary, 7);
        rentSummary.addView(app.ui.text(rent > 0 ? Ledger.money(rent) : "Rent unrecorded", 32, Color.WHITE, true));
        app.body.addView(rentSummary);

        app.section("Tenant", "", null);
        if (current == null) app.card("Vacant", "", "", null, "Add tenant", app::editTenant);
        else app.card(current.optString("name"), "Since " + date(current.optString("start")), "",
                () -> app.tenant(current.optString("id")), "View more", () -> app.tenant(current.optString("id")));

        electricity.unit(unit);

        List<JSONObject> history = Ledger.rows(unit, "tenants");
        history.sort(Comparator.comparing((JSONObject tenant) -> tenant.optString("start")).reversed());
        history.removeIf(tenant -> current != null && current.optString("id").equals(tenant.optString("id")));
        if (!history.isEmpty()) app.section("Tenancy history", "", null);
        for (JSONObject tenant : history) {
            app.card(tenant.optString("name"), period(tenant), "›", () -> app.tenant(tenant.optString("id")));
        }
        app.info(unit.optString("notes"));
    }

    private void editUnit(JSONObject existing, String floorId) {
        MainActivity.Form form = app.new Form(existing == null ? "Add rental" : "Edit rental");
        EditText name = form.field("Rental name or number", field(existing, "name"), TEXT);
        Spinner types = form.choices("Rental type", TYPES, field(existing, "type"));
        EditText rooms = form.field("Rooms (for multi-room rentals)", existing == null ? "2"
                : Integer.toString(Math.max(2, existing.optInt("rooms", 2))), NUMBER);
        List<JSONObject> floors = Ledger.rows(app.property(app.state), "floors");
        String[] floorNames = new String[floors.size() + 1];
        floorNames[0] = "Unassigned";
        int selectedFloor = 0;
        for (int i = 0; i < floors.size(); i++) {
            JSONObject floor = floors.get(i);
            floorNames[i + 1] = floor.optString("name");
            if (floorId.equals(floor.optString("id"))) selectedFloor = i + 1;
        }
        Spinner floorChoice = form.choices("Floor", floorNames, "");
        floorChoice.setSelection(selectedFloor);
        EditText askingRent = form.field("Asking rent (₹), optional", existing != null && existing.has("askingRent")
                ? Ledger.amountInput(existing.optLong("askingRent")) : "", MONEY);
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
            int floorIndex = floorChoice.getSelectedItemPosition();
            String floor = floorIndex > 0 ? floors.get(floorIndex - 1).optString("id") : "";
            long asking = value(askingRent).isEmpty() ? 0 : Ledger.paise(value(askingRent));
            String[] id = {field(existing, "id")};
            app.mutate(root -> {
                JSONObject property = app.property(root);
                if (!floor.isEmpty()) Ledger.require(property, "floors", floor);
                JSONObject unit = existing == null ? Ledger.create(property, "units") : Ledger.require(property, "units", id[0]);
                checkEdit(existing, unit, "name", "type", "rooms", "consumer", "notes", "floor", "askingRent");
                if (!consumerId.equals(unit.optString("consumer"))) unit.remove("electricityStatus");
                unit.put("name", title).put("type", type).put("rooms", count).put("floor", floor)
                        .put("consumer", consumerId).put("notes", value(notes));
                if (asking == 0) unit.remove("askingRent");
                else unit.put("askingRent", asking);
                id[0] = unit.optString("id");
            });
            if (existing == null) app.unit(id[0]);
            if (!consumerId.isEmpty() && !consumerId.equals(field(existing, "consumer"))) electricity.refresh(consumerId);
        });
    }

    void tenant() {
        JSONObject tenant = app.tenant(app.state);
        JSONObject unit = app.unit(app.state);
        JSONObject property = app.property(app.state);
        app.heading(tenant.optString("name"), property.optString("name") + " · " + unit.optString("name"),
                "Edit", app::editTenant);
        String end = tenant.optString("end");
        String household = Integer.toString(tenant.optInt("household", 1));
        String details = "Mobile  " + display(tenant.optString("phone"))
                + "\nOccupation  " + display(tenant.optString("occupation"))
                + "\nHousehold  " + household + (household.equals("1") ? " person" : " people")
                + "\nMove-in  " + date(tenant.optString("start"))
                + "\nMove-out  " + (end.isEmpty() ? "Open-ended" : date(end))
                + "\nRent due  Day " + tenant.optInt("dueDay", 1) + " each month";
        app.empty("Tenant details", details);
        if (!tenant.optString("notes").isEmpty()) app.empty("Notes", tenant.optString("notes"));
        if (end.isEmpty() || LocalDate.parse(end).isAfter(Ledger.today())) {
            app.card("End tenancy", "", "", null, "Set date", () -> endTenant(tenant));
        }

        app.section("Rent payments", "Record payment", () -> app.recordPayment(property, unit, tenant, null, 0));
        long outstanding = Ledger.outstanding(tenant, Ledger.today());
        List<JSONObject> receipts = Ledger.rows(tenant, "payments");
        receipts.sort(Comparator.comparing((JSONObject payment) -> payment.optString("date")).reversed());
        long advanceCredit = 0;
        long futureRent = 0;
        YearMonth thisMonth = YearMonth.from(Ledger.today());
        for (JSONObject receipt : receipts) {
            advanceCredit += Ledger.credit(receipt);
            for (JSONObject allocation : Ledger.allocations(receipt)) {
                if (YearMonth.parse(allocation.optString("month")).isAfter(thisMonth)) {
                    futureRent += allocation.optLong("amount");
                }
            }
        }
        app.empty(Ledger.money(outstanding) + " outstanding",
                Ledger.money(futureRent) + " applied to future months"
                        + (advanceCredit > 0 ? " · " + Ledger.money(advanceCredit) + " unallocated credit" : ""));
        for (JSONObject receipt : receipts) {
            String received = receipt.optString("date");
            app.card(Ledger.money(receipt.optLong("amount")), received.isEmpty() ? "Payment received" : date(received),
                    "View", () -> receiptDetails(receipt));
        }

        app.section("Monthly rent", "Find month", () -> findMonth(property, unit, tenant));
        YearMonth first = YearMonth.from(LocalDate.parse(tenant.optString("start")));
        YearMonth month = thisMonth;
        if (!end.isEmpty()) {
            YearMonth last = YearMonth.from(LocalDate.parse(end));
            if (last.isBefore(month)) month = last;
        }
        if (month.isBefore(first)) month = first;
        for (int i = 0; i < 12 && !month.isBefore(first); i++, month = month.minusMonths(1)) {
            app.chargeCard(Ledger.charge(property, unit, tenant, month));
        }

        app.section("Tenant ID", "Attach", () -> app.showPrivateDialog(new AlertDialog.Builder(app)
                .setTitle("Attach tenant ID")
                .setMessage("Use a masked Aadhaar copy or another ID the tenant has agreed to share. Cover the full Aadhaar number and QR code before attaching.")
                .setPositiveButton("Choose file", (d, w) -> app.library().attachmentPicker("tenant", ""))
                .setNegativeButton("Cancel", null)));
        List<JSONObject> documents = Ledger.rows(tenant, "documents");
        if (documents.isEmpty()) app.info("No ID attached.");
        for (JSONObject document : documents) app.library().documentCard(document, "tenant", "");

        app.section("Rent changes", "Change rent", () -> changeRent());
        List<JSONObject> rates = Ledger.rows(tenant, "rates");
        rates.sort(Comparator.comparing((JSONObject rate) -> rate.optString("month")).reversed());
        for (JSONObject rate : rates) {
            app.empty(Ledger.money(rate.optLong("amount")) + " per month", "From " + monthLabel(rate.optString("month"))
                    + (rate.optString("recorded").isEmpty() ? "" : " · Recorded " + date(rate.optString("recorded"))));
        }
    }

    private void receiptDetails(JSONObject receipt) {
        MainActivity.Form form = app.new Form("Rent payment");
        String received = receipt.optString("date");
        form.note(Ledger.money(receipt.optLong("amount")) + (received.isEmpty() ? "" : " received on " + date(received)));
        for (JSONObject allocation : Ledger.allocations(receipt)) {
            YearMonth month = YearMonth.parse(allocation.optString("month"));
            String kind = "";
            if (!received.isEmpty()) {
                YearMonth paymentMonth = YearMonth.from(LocalDate.parse(received));
                if (month.isBefore(paymentMonth)) kind = " · Arrears";
                if (month.isAfter(paymentMonth)) kind = " · Advance";
            }
            form.note(monthLabel(month.toString()) + "  " + Ledger.money(allocation.optLong("amount")) + kind);
        }
        if (Ledger.credit(receipt) > 0) form.note(Ledger.money(Ledger.credit(receipt)) + " unallocated credit");
        if (!receipt.optString("notes").isEmpty()) form.note(receipt.optString("notes"));
        app.showPrivateDialog(form.builder().setPositiveButton("Close", null));
    }

    void editTenant(JSONObject existing) {
        String title = existing == null ? "Add tenant" : "Edit tenant";
        app.heading(title, app.unit(app.state).optString("name"));
        MainActivity.Form form = app.new Form(title);
        EditText name = form.field("Tenant name", field(existing, "name"), TEXT);
        EditText phone = form.field("Mobile with country code", field(existing, "phone"), PHONE);
        EditText occupation = form.field("Occupation", field(existing, "occupation"), TEXT);
        EditText household = form.field("People in household", existing == null ? "1" : Integer.toString(existing.optInt("household", 1)), NUMBER);
        EditText start = form.dateField("Move-in date", existing == null ? Ledger.today().toString() : field(existing, "start"), false);
        EditText end = form.dateField("Move-out date (optional)", field(existing, "end"), true);
        long asking = app.unit(app.state).optLong("askingRent");
        EditText rent = existing == null ? form.field("Monthly rent (₹)", asking > 0 ? Ledger.amountInput(asking) : "", MONEY) : null;
        EditText due = form.field("Rent due day (1–31)", existing == null ? "1" : Integer.toString(existing.optInt("dueDay", 1)), NUMBER);
        EditText notes = form.field("Tenancy notes", field(existing, "notes"), NOTES);
        form.showPage("Save tenant", app::cancelTenantEdit, () -> {
            String nameValue = required(name, "the tenant’s name");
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
                checkEdit(existing, tenant, "name", "phone", "occupation", "household", "start", "end", "dueDay", "notes");
                guardDates(tenant, begin, finish);
                tenant.put("name", nameValue).put("phone", mobile).put("occupation", value(occupation))
                        .put("household", people).put("start", begin.toString())
                        .put("end", finish == null ? "" : finish.toString()).put("dueDay", dueDay).put("notes", value(notes));
                YearMonth first = YearMonth.from(begin);
                if (existing == null) {
                    Ledger.create(tenant, "rates").put("month", first.toString()).put("amount", paise)
                            .put("recorded", Ledger.today().toString());
                } else {
                    JSONObject earliest = Ledger.rows(tenant, "rates").stream()
                            .min(Comparator.comparing(rate -> rate.optString("month"))).orElse(null);
                    if (earliest != null && first.isBefore(YearMonth.parse(earliest.optString("month")))) {
                        earliest.put("month", first.toString());
                    }
                }
                id[0] = tenant.optString("id");
            });
            app.tenant(id[0]);
        });
    }

    private void endTenant(JSONObject tenant) {
        MainActivity.Form form = app.new Form("End tenancy");
        EditText end = form.dateField("Last day", Ledger.today().toString(), false);
        form.show("Save move-out", () -> {
            LocalDate date = parseDate(value(end));
            app.mutate(root -> {
                JSONObject current = app.tenant(root);
                checkEdit(tenant, current, "start", "end");
                LocalDate start = LocalDate.parse(current.optString("start"));
                Ledger.validateTenancy(app.unit(root), current.optString("id"), start, date);
                guardDates(current, start, date);
                current.put("end", date.toString());
            });
        });
    }

    private static void guardDates(JSONObject tenant, LocalDate start, LocalDate end) {
        YearMonth first = YearMonth.from(start);
        YearMonth last = end == null ? null : YearMonth.from(end);
        for (JSONObject payment : Ledger.rows(tenant, "payments")) {
            for (JSONObject allocation : Ledger.allocations(payment)) {
                YearMonth paid = YearMonth.parse(allocation.optString("month"));
                if (paid.isBefore(first) || (last != null && paid.isAfter(last))) {
                    throw new IllegalArgumentException("These dates would exclude a month with a recorded payment.");
                }
            }
        }
    }

    private void changeRent() {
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
                for (JSONObject rate : Ledger.rows(current, "rates")) {
                    YearMonth from = YearMonth.parse(rate.optString("month"));
                    if (from.isAfter(effective) && (next == null || from.isBefore(next))) next = from;
                }
                for (JSONObject payment : Ledger.rows(current, "payments")) {
                    for (JSONObject allocation : Ledger.allocations(payment)) {
                        YearMonth paid = YearMonth.parse(allocation.optString("month"));
                        if (!paid.isBefore(effective) && (next == null || paid.isBefore(next))) {
                            throw new IllegalArgumentException("Choose a month after the payments already recorded for this rent period.");
                        }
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

    private static String display(String text) { return text.isEmpty() ? "—" : text; }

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
