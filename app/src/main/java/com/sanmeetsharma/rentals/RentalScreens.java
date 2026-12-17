package com.sanmeetsharma.rentals;

import static com.sanmeetsharma.rentals.MainActivity.*;

import android.app.AlertDialog;
import android.graphics.Color;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.Spinner;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONObject;

import java.time.LocalDate;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

final class RentalScreens {
    private static final String[] TYPES = {"Single room", "Multi-room", "Shop", "Apartment", "Other"};
    private static final String[] DUE_DAYS = IntStream.rangeClosed(1, 31).mapToObj(Integer::toString).toArray(String[]::new);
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
            String detail = (address.isEmpty() ? "" : address + "\n")
                    + count + (count == 1 ? " rental" : " rentals") + " · " + floors + (floors == 1 ? " floor" : " floors");
            app.card(R.drawable.ic_property, property.optString("name"), detail, "", () -> app.property(property.optString("id")),
                    "Edit", () -> editProperty(property));
        }
    }

    void property() {
        JSONObject property = app.property(app.state);
        app.heading(property.optString("name"), property.optString("address"), "Add tenant", () -> addTenant(property));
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
            app.body.addView(app.ui.button("Add rental here", false, () -> addRental(property, id)));
        }
        List<JSONObject> unassigned = units.stream()
                .filter(unit -> Ledger.find(property, "floors", unit.optString("floor")) == null)
                .collect(Collectors.toList());
        if (floors.isEmpty() || !unassigned.isEmpty()) {
            app.section(floors.isEmpty() ? "Rentals" : "Unassigned rentals", "Add rental", () -> addRental(property, ""));
            if (unassigned.isEmpty()) app.info("No rentals yet.");
            for (JSONObject unit : unassigned) rentalCard(unit);
        }
    }

    private void addTenant(JSONObject property) {
        List<JSONObject> units = Ledger.rows(property, "units");
        if (units.isEmpty()) {
            addRental(property, "");
        } else {
            LocalDate today = Ledger.today();
            String[] choices = new String[units.size() + 1];
            choices[0] = "+ New tenant / room";
            for (int i = 0; i < units.size(); i++) {
                JSONObject unit = units.get(i);
                JSONObject floor = Ledger.find(property, "floors", unit.optString("floor"));
                JSONObject occupant = Ledger.displayedTenant(unit, today);
                String status = occupant == null ? "Vacant" : scheduled(occupant, today) ? "Move-in scheduled" : "Occupied";
                choices[i + 1] = unit.optString("name") + (floor == null ? "" : " · " + floor.optString("name")) + "\n" + status;
            }
            app.showPrivateDialog(new AlertDialog.Builder(app).setTitle("Add tenant")
                    .setItems(choices, (d, which) -> {
                        if (which == 0) addRental(property, "");
                        else app.addTenantTo(units.get(which - 1).optString("id"));
                    })
                    .setNegativeButton("Cancel", null));
        }
    }

    private void rentalCard(JSONObject unit) {
        LocalDate today = Ledger.today();
        JSONObject tenant = Ledger.displayedTenant(unit, today);
        String name = unit.optString("name");
        String occupancy = tenant == null ? "Vacant" : household(tenant);
        if (tenant != null) {
            String person = tenant.optString("name");
            if (!person.equalsIgnoreCase(name)) occupancy = person + " · " + occupancy;
            if (scheduled(tenant, today)) occupancy += "\nMoves in " + date(tenant.optString("start"));
        }
        app.card(tenantIcon(tenant), name, unit.optString("type") + "\n" + occupancy, "›",
                () -> app.unit(unit.optString("id")), "", null);
    }

    private void editFloor(JSONObject existing) {
        MainActivity.Form form = app.new Form(existing == null ? "Add floor" : "Edit floor");
        EditText name = form.field("Floor name or number", field(existing, "name"), TEXT);
        Runnable delete = existing == null ? null : () -> app.confirmDelete("Delete floor?",
                "Rentals on this floor will move to Unassigned rentals.", root -> {
                    JSONObject property = app.property(root);
                    String id = existing.optString("id");
                    checkEdit(existing, Ledger.require(property, "floors", id), "name");
                    for (JSONObject unit : Ledger.rows(property, "units")) {
                        if (id.equals(unit.optString("floor"))) unit.put("floor", "");
                    }
                    Ledger.delete(property, "floors", id);
                });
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
        }, delete);
    }

    void editProperty(JSONObject existing) {
        MainActivity.Form form = app.new Form(existing == null ? "Add property" : "Edit property");
        EditText name = form.field("Property name", field(existing, "name"), TEXT);
        EditText address = form.field("Address", field(existing, "address"), NOTES);
        EditText notes = form.field("Notes", field(existing, "notes"), NOTES);
        if (existing != null) form.button("Manage property files", () -> app.library().propertyFiles(existing.optString("id")));
        Runnable delete = existing == null ? null : () -> app.confirmDelete("Delete property?",
                "This removes the property and all its floors, rentals, tenancies, payments, bills, and attachments.", root -> {
                    String id = existing.optString("id");
                    checkEdit(existing, Ledger.require(root, "properties", id), "name", "address", "notes");
                    Ledger.delete(root, "properties", id);
                });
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
        }, delete);
    }

    void unit() {
        JSONObject unit = app.unit(app.state);
        JSONObject property = app.property(app.state);
        LocalDate today = Ledger.today();
        JSONObject tenant = Ledger.displayedTenant(unit, today);
        JSONObject floor = Ledger.find(property, "floors", unit.optString("floor"));
        String subtitle = unit.optString("type");
        if (unit.optInt("rooms") > 1) subtitle += " · " + unit.optInt("rooms") + " rooms";
        if (floor != null) subtitle += " · " + floor.optString("name");
        app.heading(unit.optString("name"), subtitle, "Edit", () -> editUnit(unit, unit.optString("floor")));

        if (tenant == null) {
            app.card(R.drawable.ic_door, "Vacant", "", "", null, "Add tenant", app::editTenant);
        } else {
            tenantDetails(tenant, true);
        }
        rentSummary(unit, tenant, today);
        if (tenant != null) tenantIdCard(tenant);
        entries(property, unit, tenant);

        List<JSONObject> history = Ledger.rows(unit, "tenants");
        history.sort(Comparator.comparing((JSONObject other) -> other.optString("start")).reversed());
        history.removeIf(other -> tenant != null && tenant.optString("id").equals(other.optString("id")));
        if (!history.isEmpty()) app.section("Other tenancies", "", null);
        for (JSONObject other : history) {
            String dates = scheduled(other, today) ? "Moves in " + date(other.optString("start")) : period(other);
            app.card(tenantIcon(other), other.optString("name"), dates, "›",
                    () -> app.tenant(other.optString("id")), "", null);
        }
        app.info(unit.optString("notes"));
    }

    private void addRental(JSONObject property, String floorId) {
        MainActivity.Form form = app.new Form("Add tenant or rental");
        Spinner occupancy = form.choices("Status", new String[]{"Occupied", "Vacant"}, "Occupied");
        EditText name = form.field("Tenant or room name", "", TEXT);
        Spinner types = form.choices("Rental type", TYPES, TYPES[0]);
        LinearLayout roomsGroup = form.beginGroup();
        EditText rooms = form.field("Rooms (for multi-room rentals)", "2", NUMBER);
        form.endGroup();
        List<JSONObject> floors = Ledger.rows(property, "floors");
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
        EditText rent = form.field("Monthly rent (₹)", "", MONEY);
        LinearLayout tenancyGroup = form.beginGroup();
        EditText phone = form.field("Mobile with country code (optional)", "", PHONE);
        LocalDate initialStart = Ledger.today();
        CalendarField start = form.dateField("Move-in date", initialStart.toString(), false);
        CalendarField end = form.dateField("Move-out date (optional)", "", true);
        Spinner due = form.choices("Rent due day each month", DUE_DAYS, Integer.toString(initialStart.getDayOfMonth()));
        Spinner cycle = form.choices("Rent collection cycle",
                new String[]{Ledger.CollectionCycle.DUE.label, Ledger.CollectionCycle.ADVANCE.label},
                Ledger.CollectionCycle.DUE.label);
        EditText occupation = form.field("Occupation (optional)", "", TEXT);
        EditText household = form.field("People in household", "1", NUMBER);
        form.endGroup();
        EditText consumer = form.field("HPSEBL consumer ID (optional)", "", NUMBER);
        EditText notes = form.field("Notes", "", NOTES);

        int[] syncedDueDay = {initialStart.getDayOfMonth()};
        start.onChange(() -> {
            if (due.getSelectedItemPosition() + 1 == syncedDueDay[0]) {
                syncedDueDay[0] = start.date().getDayOfMonth();
                due.setSelection(syncedDueDay[0] - 1);
            }
        });
        Runnable syncVisibility = () -> {
            boolean occupied = occupancy.getSelectedItemPosition() == 0;
            tenancyGroup.setVisibility(occupied ? View.VISIBLE : View.GONE);
            rent.setHint(occupied ? "Monthly rent (₹)" : "Asking rent (₹), optional");
            boolean multiRoom = "Multi-room".equals(types.getSelectedItem().toString());
            roomsGroup.setVisibility(multiRoom ? View.VISIBLE : View.GONE);
        };
        occupancy.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(android.widget.AdapterView<?> p, View v, int pos, long id) { syncVisibility.run(); }
            @Override public void onNothingSelected(android.widget.AdapterView<?> p) {}
        });
        types.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(android.widget.AdapterView<?> p, View v, int pos, long id) { syncVisibility.run(); }
            @Override public void onNothingSelected(android.widget.AdapterView<?> p) {}
        });
        syncVisibility.run();

        form.show("Save", () -> {
            boolean occupied = occupancy.getSelectedItemPosition() == 0;
            String title = required(name, occupied ? "a tenant or room name" : "a room name");
            String type = types.getSelectedItem().toString();
            int count = "Multi-room".equals(type) ? integer(rooms, 2, 500, "a room count") : 1;
            int floorIndex = floorChoice.getSelectedItemPosition();
            String floor = floorIndex > 0 ? floors.get(floorIndex - 1).optString("id") : "";
            String consumerId = value(consumer);
            if (!consumerId.isEmpty() && !consumerId.matches("[0-9]{1,24}")) {
                throw new IllegalArgumentException("Enter a valid numeric consumer ID.");
            }
            long monthlyRent = occupied || !value(rent).isEmpty() ? Ledger.paise(value(rent)) : 0;
            String mobile = occupied ? phone(value(phone)) : "";
            int people = occupied ? integer(household, 1, 500, "a household size") : 1;
            LocalDate begin = occupied ? start.date() : null;
            LocalDate finish = occupied ? end.date() : null;
            int dueDay = Integer.parseInt(due.getSelectedItem().toString());
            String cycleValue = Ledger.CollectionCycle.fromLabel(cycle.getSelectedItem().toString()).name();
            String noteValue = value(notes);
            String occupationValue = occupied ? value(occupation) : "";
            String[] unitId = {""};

            app.mutate(root -> {
                JSONObject storedProperty = app.property(root);
                if (!floor.isEmpty()) Ledger.require(storedProperty, "floors", floor);
                JSONObject unit = Ledger.create(storedProperty, "units");
                unit.put("name", title).put("type", type).put("rooms", count).put("floor", floor)
                        .put("consumer", consumerId).put("notes", occupied ? "" : noteValue);
                if (monthlyRent > 0) {
                    unit.put("askingRent", monthlyRent).put("askingRentSet", Ledger.today().toString());
                }
                if (occupied) {
                    Ledger.validateTenancy(unit, "", begin, finish);
                    JSONObject tenant = Ledger.create(unit, "tenants");
                    tenant.put("name", title).put("phone", mobile).put("occupation", occupationValue)
                            .put("household", people).put("start", begin.toString())
                            .put("end", finish == null ? "" : finish.toString()).put("dueDay", dueDay)
                            .put("cycle", cycleValue).put("notes", noteValue);
                    Ledger.create(tenant, "rates").put("month", YearMonth.from(begin).toString())
                            .put("amount", monthlyRent).put("recorded", Ledger.today().toString());
                }
                unitId[0] = unit.optString("id");
            });
            app.unit(unitId[0]);
            if (!consumerId.isEmpty()) electricity.refresh(consumerId);
        });
    }

    private void editUnit(JSONObject existing, String floorId) {
        MainActivity.Form form = app.new Form(existing == null ? "Add rental" : "Edit rental");
        EditText name = form.field("Name (room or tenant)", field(existing, "name"), TEXT);
        Spinner types = form.choices("Rental type", TYPES, field(existing, "type"));
        LinearLayout roomsGroup = form.beginGroup();
        EditText rooms = form.field("Rooms (for multi-room rentals)", existing == null ? "2"
                : Integer.toString(Math.max(2, existing.optInt("rooms", 2))), NUMBER);
        form.endGroup();
        Runnable syncRooms = () -> roomsGroup.setVisibility(
                "Multi-room".equals(types.getSelectedItem().toString()) ? View.VISIBLE : View.GONE);
        types.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(android.widget.AdapterView<?> p, View v, int pos, long id) { syncRooms.run(); }
            @Override public void onNothingSelected(android.widget.AdapterView<?> p) {}
        });
        syncRooms.run();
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
        Runnable delete = existing == null ? null : () -> app.confirmDelete("Delete rental?",
                "This removes the rental and all its tenancies, payments, bills, and attachments.", root -> {
                    JSONObject property = app.property(root);
                    String id = existing.optString("id");
                    checkEdit(existing, Ledger.require(property, "units", id), "name", "type", "floor", "consumer");
                    Ledger.delete(property, "units", id);
                });
        form.show("Save rental", () -> {
            String title = required(name, "a name");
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
                String previousUnitName = unit.optString("name");
                if (!consumerId.equals(unit.optString("consumer"))) unit.remove("electricityStatus");
                unit.put("name", title).put("type", type).put("rooms", count).put("floor", floor)
                        .put("consumer", consumerId).put("notes", value(notes));
                if (existing != null && !previousUnitName.isEmpty()) {
                    JSONObject activeTenant = Ledger.displayedTenant(unit, Ledger.today());
                    if (activeTenant != null && previousUnitName.equalsIgnoreCase(activeTenant.optString("name"))) {
                        activeTenant.put("name", title);
                    }
                }
                if (asking == 0) {
                    unit.remove("askingRent");
                    unit.remove("askingRentSet");
                } else if (asking != unit.optLong("askingRent")) {
                    unit.put("askingRent", asking).put("askingRentSet", Ledger.today().toString());
                }
                id[0] = unit.optString("id");
            });
            if (existing == null) app.unit(id[0]);
            if (!consumerId.isEmpty() && !consumerId.equals(field(existing, "consumer"))) electricity.refresh(consumerId);
        }, delete);
    }

    void tenant() {
        JSONObject tenant = app.tenant(app.state);
        JSONObject unit = app.unit(app.state);
        JSONObject property = app.property(app.state);
        LocalDate today = Ledger.today();
        app.heading("Tenant", property.optString("name") + " · " + unit.optString("name"));
        tenantDetails(tenant, false);
        rentSummary(unit, tenant, today);
        tenantIdCard(tenant);
        entries(property, unit, tenant);
    }

    private void tenantDetails(JSONObject tenant, boolean onUnitPage) {
        LocalDate today = Ledger.today();
        LinearLayout panel = app.ui.vertical();
        app.ui.fill(panel, Ui.CARD, 17, Ui.LINE);
        LinearLayout header = app.ui.horizontal();
        header.setPadding(app.ui.dp(13), app.ui.dp(12), app.ui.dp(14), app.ui.dp(12));
        header.addView(app.ui.iconBadge(tenantIcon(tenant), Ui.GREEN, Ui.SOFT));
        LinearLayout identity = app.ui.vertical();
        identity.setPadding(app.ui.dp(11), 0, app.ui.dp(8), 0);
        identity.addView(app.ui.text(tenant.optString("name"), 17, Ui.INK, true));
        app.ui.gap(identity, 4);
        String phone = display(tenant.optString("phone"));
        String summaryLine = scheduled(tenant, today) ? phone + " · Moves in " + date(tenant.optString("start")) : phone;
        identity.addView(app.ui.text(summaryLine, 14, Ui.MUTED, false));
        app.ui.weight(header, identity);
        View arrow = app.ui.icon(R.drawable.ic_chevron, Ui.GREEN, 21);
        header.addView(arrow, new LinearLayout.LayoutParams(app.ui.dp(24), app.ui.dp(24)));
        panel.addView(header);

        LinearLayout details = app.ui.vertical();
        details.setPadding(app.ui.dp(15), app.ui.dp(6), app.ui.dp(15), app.ui.dp(14));
        String end = tenant.optString("end");
        String description = "Occupation  " + display(tenant.optString("occupation"))
                + "\nHousehold  " + household(tenant)
                + "\nMove-in  " + date(tenant.optString("start"))
                + "\nMove-out  " + (end.isEmpty() ? "Open-ended" : date(end))
                + "\nRent due  Day " + tenant.optInt("dueDay", 1) + " each month · "
                + Ledger.CollectionCycle.of(tenant).label;
        if (!tenant.optString("notes").isEmpty()) description += "\n\n" + tenant.optString("notes");
        details.addView(app.ui.text(description, 14, Ui.MUTED, false));
        app.ui.gap(details, 10);
        LinearLayout actions = app.ui.horizontal();
        Runnable openEdit = onUnitPage ? () -> app.editTenantFromUnit(tenant.optString("id")) : app::editTenant;
        app.ui.weight(actions, app.ui.button("Edit tenant", false, openEdit));
        if (end.isEmpty() || LocalDate.parse(end).isAfter(today)) {
            actions.addView(new View(app), new LinearLayout.LayoutParams(app.ui.dp(8), 1));
            app.ui.weight(actions, app.ui.button("End tenancy", 0, Color.WHITE, Ui.RED, () -> endTenant(tenant)));
        }
        details.addView(actions);
        panel.addView(details);

        Runnable display = () -> {
            details.setVisibility(app.tenantDetailsExpanded ? View.VISIBLE : View.GONE);
            arrow.setRotation(app.tenantDetailsExpanded ? 180 : 0);
            header.setContentDescription(tenant.optString("name") + ", " + summaryLine + ", "
                    + (app.tenantDetailsExpanded ? "Collapse tenant details" : "Expand tenant details"));
        };
        app.ui.click(header, Color.TRANSPARENT, 17, Color.TRANSPARENT, () -> {
            app.tenantDetailsExpanded = !app.tenantDetailsExpanded;
            display.run();
        });
        display.run();
        app.body.addView(panel);
        app.ui.gap(app.body, 10);
    }

    private void rentSummary(JSONObject unit, JSONObject tenant, LocalDate today) {
        JSONObject rate = tenant == null ? null : Ledger.rentRate(tenant, YearMonth.from(Ledger.dateWithinTenancy(tenant, today)));
        long amount = tenant == null ? unit.optLong("askingRent") : rate == null ? 0 : rate.optLong("amount");
        String recorded = tenant == null ? unit.optString("askingRentSet") : field(rate, "recorded");
        String end = field(tenant, "end");
        String title = tenant == null ? "Asking rent" : scheduled(tenant, today) ? "Scheduled rent"
                : !end.isEmpty() && LocalDate.parse(end).isBefore(today) ? "Final rent" : "Current rent";
        LinearLayout summary = app.ui.vertical();
        summary.setPadding(app.ui.dp(16), app.ui.dp(15), app.ui.dp(16), app.ui.dp(15));
        app.ui.backdrop(summary, 0xff245441, Ui.GREEN);
        summary.addView(app.ui.text(title, 14, Ui.SOFT, true));
        app.ui.gap(summary, 7);
        summary.addView(app.ui.text(amount > 0 ? Ledger.money(amount) + " / month" : "Rent unrecorded", 29, Color.WHITE, true));
        app.ui.gap(summary, 10);
        LinearLayout footer = app.ui.horizontal();
        String timing = recorded.isEmpty() ? "" : "Set " + date(recorded);
        if (rate != null) timing += (timing.isEmpty() ? "" : "\n") + "From " + monthLabel(rate.optString("month"));
        if (timing.isEmpty()) {
            footer.addView(new View(app), new LinearLayout.LayoutParams(0, 1, 1));
        } else {
            app.ui.weight(footer, app.ui.text(timing, 12, Ui.SOFT, false));
        }
        footer.addView(app.ui.button("Adjust rent", R.drawable.ic_edit, Ui.GREEN, Ui.SOFT,
                tenant == null ? () -> editAskingRent(unit) : () -> changeRent(tenant, null)));
        summary.addView(footer);
        app.body.addView(summary);
        app.ui.gap(app.body, 10);
    }

    private void editAskingRent(JSONObject unit) {
        MainActivity.Form form = app.new Form("Adjust asking rent");
        long previous = unit.optLong("askingRent");
        EditText amount = form.field("Monthly rent (₹)", previous > 0 ? Ledger.amountInput(previous) : "", MONEY);
        form.show("Save rent", () -> {
            long rent = Ledger.paise(value(amount));
            app.mutate(root -> {
                JSONObject stored = Ledger.require(app.property(root), "units", unit.optString("id"));
                checkEdit(unit, stored, "askingRent");
                if (rent != previous) stored.put("askingRent", rent).put("askingRentSet", Ledger.today().toString());
            });
        });
    }

    private void tenantIdCard(JSONObject tenant) {
        int count = Ledger.rows(tenant, "documents").size();
        String id = tenant.optString("id");
        Runnable open = () -> app.library().tenantIds(id);
        LinearLayout card = app.ui.vertical();
        card.setPadding(app.ui.dp(14), app.ui.dp(13), app.ui.dp(14), app.ui.dp(13));
        app.ui.fill(card, Ui.CARD, 15, Ui.LINE);
        LinearLayout header = app.ui.horizontal();
        app.ui.click(header, Color.TRANSPARENT, 15, Color.TRANSPARENT, open);
        var badge = app.ui.iconBadge(R.drawable.ic_id, Ui.GREEN, Ui.SOFT);
        LinearLayout.LayoutParams badgeParams = (LinearLayout.LayoutParams) badge.getLayoutParams();
        badgeParams.setMarginEnd(app.ui.dp(11));
        header.addView(badge, badgeParams);
        LinearLayout copy = app.ui.vertical();
        copy.addView(app.ui.text("Tenant ID", 16, Ui.INK, true));
        if (count > 0) {
            app.ui.gap(copy, 4);
            copy.addView(app.ui.text(count == 1 ? "1 file" : count + " files", 13, Ui.MUTED, false));
        }
        app.ui.weight(header, copy);
        card.addView(header);
        app.ui.gap(card, 11);
        var viewButton = app.ui.button(count == 0 ? "Attach" : "View", false, open);
        viewButton.setMinHeight(app.ui.dp(50));
        viewButton.setTextSize(15);
        card.addView(viewButton, new LinearLayout.LayoutParams(-1, -2));
        app.body.addView(card);
        app.ui.gap(app.body, 8);
    }

    private void entries(JSONObject property, JSONObject unit, JSONObject tenant) {
        LinearLayout row = app.ui.horizontal();
        row.setGravity(Gravity.TOP);
        String rentSummary;
        int rentSummaryColor;
        if (tenant == null) {
            rentSummary = Ledger.rows(unit, "tenants").isEmpty() ? "No tenant" : "Past tenancies";
            rentSummaryColor = Ui.MUTED;
        } else {
            LocalDate today = Ledger.today();
            long outstanding = Ledger.outstanding(tenant, today);
            if (outstanding > 0) {
                rentSummary = Ledger.money(outstanding) + " outstanding";
                rentSummaryColor = Ui.RED;
            } else {
                YearMonth thisMonth = YearMonth.from(today);
                Ledger.Charge nextDue = Ledger.nextUnpaid(property, unit, tenant, thisMonth.plusMonths(1));
                long advance = Ledger.advanceReceived(tenant, today);
                if (nextDue != null && !YearMonth.from(nextDue.due()).isAfter(thisMonth)) {
                    boolean dueToday = today.equals(nextDue.due());
                    rentSummary = (dueToday ? "Due today · " : "To be collected " + date(nextDue.due().toString()) + "\n")
                            + Ledger.money(nextDue.balance());
                    rentSummaryColor = dueToday ? Ui.RED : Ui.MUTED;
                } else if (advance > 0) {
                    rentSummary = "Advance " + Ledger.money(advance);
                    rentSummaryColor = Ui.MUTED;
                } else if (nextDue != null) {
                    rentSummary = "To be collected " + date(nextDue.due().toString()) + "\n" + Ledger.money(nextDue.balance());
                    rentSummaryColor = Ui.MUTED;
                } else {
                    rentSummary = "₹0 outstanding";
                    rentSummaryColor = Ui.MUTED;
                }
            }
        }

        String billSummary;
        int billSummaryColor = Ui.MUTED;
        long billOutstanding = Electricity.outstanding(unit);
        if (billOutstanding > 0) {
            billSummary = Ledger.money(billOutstanding) + " outstanding";
            billSummaryColor = Ui.RED;
        } else {
            int unrecorded = Electricity.unrecordedBills(unit);
            JSONObject latest = unit.optJSONObject("electricityStatus");
            if (unrecorded > 0) {
                billSummary = unrecorded == 1 ? "1 bill unrecorded" : unrecorded + " bills unrecorded";
            } else if (latest != null && "clear".equals(latest.optString("status"))
                    && unit.optString("consumer").equals(latest.optString("consumer"))) {
                billSummary = "No outstanding amount";
            } else if (!Ledger.rows(unit, "bills").isEmpty()) {
                billSummary = "All bills paid";
            } else if (!unit.optString("consumer").isEmpty()) {
                billSummary = "No bills saved";
            } else {
                billSummary = "Add consumer ID";
            }
        }

        LinearLayout rentTile = detailTile("Rent", rentSummary, rentSummaryColor, R.drawable.ic_rent, Ui.GREEN, Ui.SOFT,
                () -> chooseRentTenant(unit, tenant, next -> app.rentHistory(next.optString("id")),
                        () -> app.rentHistory("")));
        LinearLayout billTile = detailTile("Electricity bill", billSummary, billSummaryColor, R.drawable.ic_bolt,
                Ui.BLUE, Ui.BLUE_SOFT, app::electricityHistory);
        app.ui.weight(row, rentTile);
        row.addView(new View(app), new LinearLayout.LayoutParams(app.ui.dp(10), 1));
        app.ui.weight(row, billTile);
        row.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            int max = Math.max(rentTile.getHeight(), billTile.getHeight());
            if (max > 0 && rentTile.getHeight() != billTile.getHeight()) {
                row.post(() -> {
                    rentTile.setMinimumHeight(max);
                    billTile.setMinimumHeight(max);
                });
            }
        });
        app.ui.gap(app.body, 4);
        app.body.addView(row);
    }

    private LinearLayout detailTile(String label, String preview, int previewColor, int icon, int color, int tint,
                                    Runnable openDetails) {
        LinearLayout tile = app.ui.vertical();
        tile.setPadding(app.ui.dp(13), app.ui.dp(12), app.ui.dp(13), app.ui.dp(12));
        tile.setMinimumHeight(app.ui.dp(116));

        FrameLayout top = new FrameLayout(app);
        View badge = app.ui.iconBadge(icon, color, Color.WHITE);
        FrameLayout.LayoutParams badgeParams = new FrameLayout.LayoutParams(app.ui.dp(42), app.ui.dp(42));
        badgeParams.gravity = Gravity.START | Gravity.CENTER_VERTICAL;
        top.addView(badge, badgeParams);

        View arrow = app.ui.icon(R.drawable.ic_chevron, color, 20);
        arrow.setRotation(-90f);
        FrameLayout.LayoutParams arrowParams = new FrameLayout.LayoutParams(app.ui.dp(24), app.ui.dp(24));
        arrowParams.gravity = Gravity.END | Gravity.CENTER_VERTICAL;
        top.addView(arrow, arrowParams);

        tile.addView(top, new LinearLayout.LayoutParams(-1, -2));
        app.ui.gap(tile, 10);
        TextView labelView = app.ui.text(label, 16, color, true);
        tile.addView(labelView, new LinearLayout.LayoutParams(-1, -2));
        app.ui.gap(tile, 4);
        TextView previewView = app.ui.text(preview, 13, previewColor, previewColor == Ui.RED);
        previewView.setMinLines(2);
        tile.addView(previewView, new LinearLayout.LayoutParams(-1, -2));
        tile.setContentDescription(label + ", " + preview + ", open details");
        app.ui.click(tile, tint, 17, Color.TRANSPARENT, openDetails);
        return tile;
    }

    private void chooseRentTenant(JSONObject unit, JSONObject preferred, Consumer<JSONObject> action, Runnable empty) {
        if (preferred != null) {
            action.accept(preferred);
            return;
        }
        List<JSONObject> tenants = Ledger.rows(unit, "tenants");
        if (tenants.isEmpty()) empty.run();
        else if (tenants.size() == 1) action.accept(tenants.get(0));
        else {
            tenants.sort(Comparator.comparing((JSONObject tenant) -> tenant.optString("start")).reversed());
            String[] labels = tenants.stream().map(tenant -> tenant.optString("name") + "\n" + period(tenant))
                    .toArray(String[]::new);
            app.showPrivateDialog(new AlertDialog.Builder(app).setTitle("Choose a tenancy")
                    .setItems(labels, (d, which) -> action.accept(tenants.get(which)))
                    .setNegativeButton("Cancel", null));
        }
    }

    private record MonthAllocation(JSONObject receipt, long amount) {}

    void rentHistory(JSONObject tenant) {
        app.usePattern(Ui.GREEN_PATTERN_BG, Ui.GREEN_PATTERN_LINE);
        JSONObject unit = app.unit(app.state);
        JSONObject property = app.property(app.state);
        if (tenant == null) {
            app.heading("Rent history", unit.optString("name"));
            app.empty("No rent history yet", "");
            return;
        }
        LocalDate today = Ledger.today();
        app.heading("Rent history", tenant.optString("name"), "Add payment",
                () -> app.recordPayment(property, unit, tenant, null, 0));
        long outstanding = Ledger.outstanding(tenant, today);
        List<JSONObject> receipts = Ledger.rows(tenant, "payments");
        receipts.sort(Comparator.comparing((JSONObject payment) -> payment.optString("date")).reversed());
        long advanceCredit = 0;
        YearMonth first = YearMonth.from(LocalDate.parse(tenant.optString("start")));
        YearMonth thisMonth = YearMonth.from(today);
        String end = tenant.optString("end");
        YearMonth tenancyLast = end.isEmpty() ? null : YearMonth.from(LocalDate.parse(end));
        YearMonth latest = thisMonth;
        if (tenancyLast != null && tenancyLast.isBefore(latest)) latest = tenancyLast;
        Map<YearMonth, List<MonthAllocation>> byMonth = new LinkedHashMap<>();
        List<JSONObject> unallocated = new ArrayList<>();
        for (JSONObject receipt : receipts) {
            long credit = Ledger.credit(receipt);
            advanceCredit += credit;
            List<JSONObject> allocations = Ledger.allocations(receipt);
            if (credit > 0 || allocations.isEmpty()) unallocated.add(receipt);
            for (JSONObject allocation : allocations) {
                YearMonth allocatedMonth = YearMonth.parse(allocation.optString("month"));
                if (allocatedMonth.isAfter(latest) && (tenancyLast == null || !allocatedMonth.isAfter(tenancyLast))) {
                    latest = allocatedMonth;
                }
                byMonth.computeIfAbsent(allocatedMonth, ignored -> new ArrayList<>())
                        .add(new MonthAllocation(receipt, allocation.optLong("amount")));
            }
        }
        if (latest.isBefore(first)) latest = first;
        Ledger.Charge currentCharge = Ledger.charge(property, unit, tenant, thisMonth);
        List<String> advances = new ArrayList<>();
        byMonth.entrySet().stream()
                .filter(entry -> entry.getKey().isAfter(thisMonth))
                .sorted(Map.Entry.comparingByKey())
                .forEach(entry -> {
                    long paid = entry.getValue().stream().mapToLong(MonthAllocation::amount).sum();
                    if (paid > 0) advances.add(monthLabel(entry.getKey().toString()) + " received · " + Ledger.money(paid));
                });

        LinearLayout summary = app.ui.vertical();
        summary.setPadding(app.ui.dp(16), app.ui.dp(14), app.ui.dp(16), app.ui.dp(14));
        app.ui.fill(summary, Ui.SOFT, 17, Ui.GREEN_CARD_LINE);
        if (currentCharge != null) {
            summary.addView(app.ui.text(monthLabel(thisMonth.toString()), 13, Ui.MUTED, true));
            app.ui.gap(summary, 4);
            String statusText;
            int statusColor;
            if (currentCharge.rent() == 0) {
                statusText = "Rent unrecorded";
                statusColor = Ui.MUTED;
            } else if (currentCharge.balance() == 0) {
                statusText = "Rent received · " + Ledger.money(currentCharge.paid());
                statusColor = Ui.GREEN;
            } else if (today.isAfter(currentCharge.due())) {
                long days = ChronoUnit.DAYS.between(currentCharge.due(), today);
                statusText = "Outstanding for " + days + (days == 1 ? " day" : " days")
                        + " · " + Ledger.money(currentCharge.balance());
                statusColor = Ui.RED;
            } else if (today.equals(currentCharge.due())) {
                statusText = "Due today · " + Ledger.money(currentCharge.balance());
                statusColor = Ui.RED;
            } else {
                statusText = "To be collected " + date(currentCharge.due().toString()) + " · " + Ledger.money(currentCharge.balance());
                statusColor = Ui.INK;
            }
            summary.addView(app.ui.text(statusText, 21, statusColor, true));
            if (currentCharge.rent() > 0 && currentCharge.balance() > 0) {
                boolean currentDueOrOverdue = !today.isBefore(currentCharge.due());
                app.ui.gap(summary, 10);
                summary.addView(app.ui.button("Mark rent received", 0, Color.WHITE,
                        currentDueOrOverdue ? Ui.RED : Ui.GREEN,
                        () -> confirmMarkRentReceived(property, unit, tenant, currentCharge, today)));
            }
        } else if (first.isAfter(thisMonth)) {
            summary.addView(app.ui.text(monthLabel(first.toString()), 13, Ui.MUTED, true));
            app.ui.gap(summary, 4);
            summary.addView(app.ui.text("Moves in " + date(tenant.optString("start")), 21, Ui.INK, true));
        } else {
            summary.addView(app.ui.text("Tenancy ended " + date(end), 13, Ui.MUTED, true));
            app.ui.gap(summary, 4);
            summary.addView(app.ui.text(outstanding > 0 ? Ledger.money(outstanding) + " outstanding" : "All rent settled",
                    21, outstanding > 0 ? Ui.RED : Ui.GREEN, true));
        }

        if (!advances.isEmpty() || advanceCredit > 0) {
            app.ui.gap(summary, 10);
            summary.addView(app.ui.text("Advance received", 12, Ui.MUTED, true));
            for (String item : advances) {
                app.ui.gap(summary, 3);
                summary.addView(app.ui.text(item, 14, Ui.GREEN, true));
            }
            if (advanceCredit > 0) {
                app.ui.gap(summary, 3);
                summary.addView(app.ui.text(Ledger.money(advanceCredit) + " unallocated credit", 13, Ui.MUTED, false));
            }
        }

        Ledger.Charge nextDue = Ledger.nextUnpaid(property, unit, tenant, thisMonth.plusMonths(1));
        boolean currentCoveredByQuickMark = currentCharge != null
                && currentCharge.rent() > 0
                && currentCharge.balance() > 0
                && nextDue != null
                && nextDue.month().equals(thisMonth);
        if (nextDue != null && !YearMonth.from(nextDue.due()).isAfter(thisMonth) && !currentCoveredByQuickMark) {
            boolean dueOrOverdue = !today.isBefore(nextDue.due());
            if (currentCharge == null || currentCharge.balance() == 0 || !nextDue.month().equals(thisMonth)) {
                app.ui.gap(summary, 10);
                String nextText;
                if (today.isAfter(nextDue.due())) {
                    long days = ChronoUnit.DAYS.between(nextDue.due(), today);
                    nextText = monthLabel(nextDue.month().toString()) + " · Outstanding for " + days
                            + (days == 1 ? " day" : " days") + " · " + Ledger.money(nextDue.balance());
                } else if (today.equals(nextDue.due())) {
                    nextText = monthLabel(nextDue.month().toString()) + " · Due today · "
                            + Ledger.money(nextDue.balance());
                } else {
                    nextText = monthLabel(nextDue.month().toString()) + " · To be collected " + date(nextDue.due().toString())
                            + " · " + Ledger.money(nextDue.balance());
                }
                summary.addView(app.ui.text(nextText, 14, dueOrOverdue ? Ui.RED : Ui.INK, true));
            }
            app.ui.gap(summary, 10);
            summary.addView(app.ui.button("Collect rent", 0, Color.WHITE, dueOrOverdue ? Ui.RED : Ui.GREEN,
                    () -> app.recordPayment(property, unit, tenant, nextDue.month(), nextDue.balance())));
        }
        app.body.addView(summary);

        app.section("Rent & payments", "Find month", () -> findMonth(property, unit, tenant));
        for (JSONObject receipt : unallocated) {
            String received = receipt.optString("date");
            long credit = Ledger.credit(receipt);
            long total = receipt.optLong("amount");
            Ledger.PaymentBasis basis = Ledger.PaymentBasis.of(receipt);
            String subtitle = Ledger.money(credit > 0 ? credit : total)
                    + (credit > 0 && total > credit ? " of " + Ledger.money(total) + " unallocated" : " unallocated")
                    + (basis == Ledger.PaymentBasis.LEGACY ? "" : " · " + basis.label);
            List<MainActivity.CardAction> actions = List.of(
                    new MainActivity.CardAction("Edit", Ui.GREEN, Ui.SOFT,
                            () -> app.editRentPayment(property, unit, tenant, receipt)),
                    new MainActivity.CardAction("Receipt", Ui.GREEN, Ui.SOFT,
                            () -> receiptDetails(property, unit, tenant, receipt)));
            app.historyCard(Ui.GREEN_CARD_LINE, Ui.GREEN,
                    received.isEmpty() ? "Payment received" : date(received),
                    subtitle, "Unallocated credit",
                    () -> receiptDetails(property, unit, tenant, receipt), null, Ui.SOFT, actions);
        }

        YearMonth month = latest;
        for (int i = 0; i < 24 && !month.isBefore(first); i++, month = month.minusMonths(1)) {
            Ledger.Charge charge = Ledger.charge(property, unit, tenant, month);
            List<MonthAllocation> covered = byMonth.getOrDefault(month, List.of());
            String leftTitle;
            String leftSubtitle;
            if (!covered.isEmpty()) {
                Set<String> dates = new LinkedHashSet<>();
                for (MonthAllocation item : covered) {
                    String paidOn = item.receipt().optString("date");
                    dates.add(paidOn.isEmpty() ? "Payment recorded" : date(paidOn));
                }
                leftTitle = String.join(" · ", dates);
                if (charge.rent() == 0) leftSubtitle = Ledger.money(charge.paid()) + " paid";
                else if (charge.balance() == 0) leftSubtitle = Ledger.money(charge.paid()) + " · Paid";
                else leftSubtitle = Ledger.money(charge.paid()) + " paid · " + Ledger.money(charge.balance()) + " due";
                if (covered.size() == 1) {
                    JSONObject receipt = covered.get(0).receipt();
                    Ledger.PaymentBasis basis = Ledger.PaymentBasis.of(receipt);
                    if (basis != Ledger.PaymentBasis.LEGACY) leftSubtitle += " · " + basis.label;
                    if (receipt.optLong("amount") > covered.get(0).amount()) {
                        leftSubtitle += " · From " + Ledger.money(receipt.optLong("amount"));
                    }
                } else {
                    leftSubtitle += " · " + covered.size() + " payments";
                }
            } else {
                leftTitle = charge.rent() == 0 ? "Rent unrecorded"
                        : charge.due().isAfter(today) ? "To be collected " + date(charge.due().toString())
                        : "Unpaid · Due " + date(charge.due().toString());
                leftSubtitle = charge.rent() == 0 ? "No payment recorded" : Ledger.money(charge.balance()) + " due";
            }

            List<MainActivity.CardAction> actions = new ArrayList<>();
            if (charge.balance() > 0 || covered.isEmpty()) {
                actions.add(new MainActivity.CardAction("Pay", Ui.GREEN, Ui.SOFT,
                        () -> app.recordPayment(property, unit, tenant, charge.month(), charge.balance())));
            }
            if (!covered.isEmpty()) {
                actions.add(new MainActivity.CardAction("Edit", Ui.GREEN, Ui.SOFT, covered.size() == 1
                        ? () -> app.editRentPayment(property, unit, tenant, covered.get(0).receipt())
                        : () -> chooseReceiptForMonth(property, unit, tenant, covered)));
            }
            if (charge.balance() > 0) {
                actions.add(new MainActivity.CardAction("Remind", Ui.GREEN, Ui.SOFT, () -> app.remind(charge)));
            }
            if (covered.size() == 1 && charge.balance() == 0) {
                JSONObject receipt = covered.get(0).receipt();
                actions.add(new MainActivity.CardAction("Receipt", Ui.GREEN, Ui.SOFT,
                        () -> receiptDetails(property, unit, tenant, receipt)));
            } else {
                actions.add(new MainActivity.CardAction("Details", Ui.GREEN, Ui.SOFT, () -> app.showCharge(charge)));
            }
            app.historyCard(Ui.GREEN_CARD_LINE, Ui.GREEN, leftTitle, leftSubtitle, monthLabel(month.toString()),
                    () -> app.showCharge(charge), null, Ui.SOFT, actions);
        }
    }

    private void chooseReceiptForMonth(JSONObject property, JSONObject unit, JSONObject tenant,
                                       List<MonthAllocation> covered) {
        String[] choices = covered.stream().map(item -> {
            String received = item.receipt().optString("date");
            return (received.isEmpty() ? "Payment" : date(received)) + " · " + Ledger.money(item.amount());
        }).toArray(String[]::new);
        app.showPrivateDialog(new AlertDialog.Builder(app).setTitle("Choose payment to edit")
                .setItems(choices, (d, which) -> app.editRentPayment(property, unit, tenant, covered.get(which).receipt()))
                .setNegativeButton("Cancel", null));
    }

    private void receiptDetails(JSONObject property, JSONObject unit, JSONObject tenant, JSONObject receipt) {
        MainActivity.Form form = app.new Form("Rent payment");
        String received = receipt.optString("date");
        Ledger.PaymentBasis basis = Ledger.PaymentBasis.of(receipt);
        form.note(Ledger.money(receipt.optLong("amount"))
                + (received.isEmpty() ? "" : " received on " + date(received))
                + (basis == Ledger.PaymentBasis.LEGACY ? "" : "\nBasis: " + basis.label));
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
        app.showPrivateDialog(form.builder().setNegativeButton("Close", null)
                .setPositiveButton("Edit", (d, w) -> app.editRentPayment(property, unit, tenant, receipt)));
    }

    void editTenant(JSONObject existing) {
        JSONObject currentUnit = app.unit(app.state);
        String title = existing == null ? "Add tenant" : "Edit tenant";
        app.heading(title, currentUnit.optString("name"));
        MainActivity.Form form = app.new Form(title);
        EditText name = form.field("Tenant name", existing == null ? currentUnit.optString("name") : field(existing, "name"), TEXT);
        EditText phone = form.field("Mobile with country code", field(existing, "phone"), PHONE);
        EditText occupation = form.field("Occupation", field(existing, "occupation"), TEXT);
        EditText household = form.field("People in household", existing == null ? "1" : Integer.toString(existing.optInt("household", 1)), NUMBER);
        LocalDate initialStart = existing == null ? Ledger.today() : LocalDate.parse(field(existing, "start"));
        CalendarField start = form.dateField("Move-in date", initialStart.toString(), false);
        CalendarField end = form.dateField("Move-out date (optional)", field(existing, "end"), true);
        long asking = currentUnit.optLong("askingRent");
        EditText rent = existing == null ? form.field("Monthly rent (₹)", asking > 0 ? Ledger.amountInput(asking) : "", MONEY) : null;
        int initialDue = existing == null ? initialStart.getDayOfMonth() : existing.optInt("dueDay", 1);
        Spinner due = form.choices("Rent due day each month", DUE_DAYS, Integer.toString(initialDue));
        int[] syncedDueDay = {initialDue};
        if (existing == null) {
            start.onChange(() -> {
                if (due.getSelectedItemPosition() + 1 == syncedDueDay[0]) {
                    syncedDueDay[0] = start.date().getDayOfMonth();
                    due.setSelection(syncedDueDay[0] - 1);
                }
            });
        }
        Spinner cycle = form.choices("Rent collection cycle",
                new String[]{Ledger.CollectionCycle.DUE.label, Ledger.CollectionCycle.ADVANCE.label},
                existing == null ? Ledger.CollectionCycle.DUE.label : Ledger.CollectionCycle.of(existing).label);
        EditText notes = form.field("Tenancy notes", field(existing, "notes"), NOTES);
        form.showPage("Save tenant", app::cancelTenantEdit, () -> {
            String nameValue = required(name, "the tenant’s name");
            String mobile = phone(value(phone));
            int people = integer(household, 1, 500, "a household size");
            LocalDate begin = start.date();
            LocalDate finish = end.date();
            long paise = rent == null ? 0 : Ledger.paise(value(rent));
            int dueDay = Integer.parseInt(due.getSelectedItem().toString());
            String cycleValue = Ledger.CollectionCycle.fromLabel(cycle.getSelectedItem().toString()).name();
            String[] id = {field(existing, "id")};
            app.mutate(root -> {
                JSONObject unit = app.unit(root);
                Ledger.validateTenancy(unit, id[0], begin, finish);
                JSONObject tenant = existing == null ? Ledger.create(unit, "tenants")
                        : Ledger.require(unit, "tenants", id[0]);
                checkEdit(existing, tenant, "name", "phone", "occupation", "household", "start", "end", "dueDay", "cycle", "notes");
                guardDates(tenant, begin, finish);
                String previousTenantName = tenant.optString("name");
                tenant.put("name", nameValue).put("phone", mobile).put("occupation", value(occupation))
                        .put("household", people).put("start", begin.toString())
                        .put("end", finish == null ? "" : finish.toString()).put("dueDay", dueDay)
                        .put("cycle", cycleValue).put("notes", value(notes));
                if (existing != null && !previousTenantName.isEmpty() && previousTenantName.equalsIgnoreCase(unit.optString("name"))) {
                    unit.put("name", nameValue);
                }
                YearMonth first = YearMonth.from(begin);
                if (existing == null) {
                    Ledger.create(tenant, "rates").put("month", first.toString()).put("amount", paise)
                            .put("recorded", Ledger.today().toString());
                } else if (begin.isBefore(LocalDate.parse(existing.optString("start")))) {
                    JSONObject earliest = Ledger.rows(tenant, "rates").stream()
                            .min(Comparator.comparing(rate -> rate.optString("month"))).orElse(null);
                    if (earliest != null) {
                        YearMonth earliestMonth = YearMonth.parse(earliest.optString("month"));
                        YearMonth previousStart = YearMonth.from(LocalDate.parse(existing.optString("start")));
                        if (first.isBefore(earliestMonth) && !earliestMonth.isAfter(previousStart)) {
                            earliest.put("month", first.toString());
                        }
                    }
                }
                id[0] = tenant.optString("id");
            });
            app.finishTenantEdit(id[0]);
        });
        if (existing != null) {
            app.ui.gap(app.body, 8);
            app.body.addView(app.ui.button("Delete tenant", false, () -> app.confirmDelete("Delete tenant?",
                    "This removes the tenancy, its rent history, payments, and ID attachments.", root -> {
                        JSONObject unit = app.unit(root);
                        String id = existing.optString("id");
                        checkEdit(existing, Ledger.require(unit, "tenants", id), "name", "start", "end");
                        Ledger.delete(unit, "tenants", id);
                    })));
        }
    }

    private void endTenant(JSONObject tenant) {
        MainActivity.Form form = app.new Form("End tenancy");
        LocalDate today = Ledger.today();
        LocalDate startDate = LocalDate.parse(tenant.optString("start"));
        CalendarField end = form.dateField("Last day", (today.isBefore(startDate) ? startDate : today).toString(), false);
        form.show("Save move-out", () -> {
            LocalDate date = end.date();
            app.mutate(root -> {
                JSONObject current = Ledger.require(app.unit(root), "tenants", tenant.optString("id"));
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

    private void changeRent(JSONObject tenant, JSONObject rate) {
        MainActivity.Form form = app.new Form(rate == null ? "Adjust monthly rent" : "Edit rent change");
        LocalDate today = Ledger.today();
        LocalDate suggested = scheduled(tenant, today) ? today : today.plusMonths(1);
        YearMonth effective = YearMonth.from(Ledger.dateWithinTenancy(tenant, suggested));
        CalendarField month = form.monthField("Effective month", rate == null
                ? effective.toString() : rate.optString("month"), false);
        JSONObject startingRate = rate == null ? Ledger.rentRate(tenant, effective) : rate;
        EditText amount = form.field("Monthly rent (₹)", startingRate == null
                ? "" : Ledger.amountInput(startingRate.optLong("amount")), MONEY);
        if (rate == null && !Ledger.rows(tenant, "rates").isEmpty()) {
            form.button("Edit past rent changes", () -> chooseRateToEdit(tenant));
        }
        String tenantId = tenant.optString("id");
        Runnable delete = rate == null ? null : () -> app.confirmDelete("Delete rent change?",
                "Affected months will use the previous rate, or show rent as unrecorded if there is no previous rate.", root -> {
                    JSONObject current = Ledger.require(app.unit(root), "tenants", tenantId);
                    JSONObject stored = Ledger.require(current, "rates", rate.optString("id"));
                    checkEdit(rate, stored, "month", "amount");
                    Ledger.changeRate(current, stored, null, 0, Ledger.today());
                });
        form.show("Save change", () -> {
            long paise = Ledger.paise(value(amount));
            app.mutate(root -> {
                JSONObject current = Ledger.require(app.unit(root), "tenants", tenantId);
                JSONObject stored = rate == null ? null : Ledger.require(current, "rates", rate.optString("id"));
                checkEdit(rate, stored, "month", "amount");
                Ledger.changeRate(current, stored, month.month(), paise, Ledger.today());
            });
        }, delete);
    }

    private void chooseRateToEdit(JSONObject tenant) {
        List<JSONObject> rates = Ledger.rows(tenant, "rates");
        rates.sort(Comparator.comparing((JSONObject item) -> item.optString("month")).reversed());
        if (rates.isEmpty()) return;
        String[] labels = rates.stream()
                .map(item -> Ledger.money(item.optLong("amount")) + " · From " + monthLabel(item.optString("month")))
                .toArray(String[]::new);
        app.showPrivateDialog(new AlertDialog.Builder(app).setTitle("Rent changes")
                .setItems(labels, (d, which) -> changeRent(tenant, rates.get(which)))
                .setNegativeButton("Close", null));
    }

    private void findMonth(JSONObject property, JSONObject unit, JSONObject tenant) {
        MainActivity.Form form = app.new Form("Find a rent month");
        CalendarField month = form.monthField("Month", YearMonth.from(Ledger.today()).toString(), false);
        form.show("Open month", () -> {
            Ledger.Charge charge = Ledger.charge(property, unit, tenant, month.month());
            if (charge == null) throw new IllegalArgumentException("That month is outside the tenancy.");
            app.showCharge(charge);
        });
    }

    private static String display(String text) { return text.isEmpty() ? "—" : text; }

    private static boolean scheduled(JSONObject tenant, LocalDate today) {
        return LocalDate.parse(tenant.optString("start")).isAfter(today);
    }

    private static String household(JSONObject tenant) {
        int people = tenant.optInt("household", 1);
        return people + (people == 1 ? " person" : " people");
    }

    private static int tenantIcon(JSONObject tenant) {
        if (tenant == null) return R.drawable.ic_door;
        return tenant.optInt("household", 1) > 1 ? R.drawable.ic_people : R.drawable.ic_person;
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

    private void confirmMarkRentReceived(JSONObject property, JSONObject unit, JSONObject tenant,
                                         Ledger.Charge charge, LocalDate today) {
        long amount = charge.balance();
        String monthName = monthLabel(charge.month().toString());
        String todayText = date(today.toString());
        String propertyId = property.optString("id");
        String unitId = unit.optString("id");
        String tenantId = tenant.optString("id");
        app.showPrivateDialog(new AlertDialog.Builder(app)
                .setTitle(monthName + " rent")
                .setMessage("Mark " + Ledger.money(amount) + " rent for " + monthName
                        + " as received today (" + todayText + ")?")
                .setPositiveButton("Yes", (d, w) -> app.showPrivateDialog(new AlertDialog.Builder(app)
                        .setTitle("Confirm rent received")
                        .setMessage("Are you sure you want to record " + Ledger.money(amount)
                                + " received for " + monthName + " on " + todayText + "?")
                        .setPositiveButton("Confirm", (d2, w2) -> {
                            try {
                                app.mutate(root -> {
                                    JSONObject p = Ledger.require(root, "properties", propertyId);
                                    JSONObject u = Ledger.require(p, "units", unitId);
                                    JSONObject t = Ledger.require(u, "tenants", tenantId);
                                    Ledger.Charge fresh = Ledger.charge(p, u, t, charge.month());
                                    if (fresh == null || fresh.rent() <= 0 || fresh.balance() <= 0) {
                                        throw new IllegalArgumentException(monthName + " has no unpaid rent");
                                    }
                                    Ledger.PaymentBasis basis = fresh.due().isAfter(today)
                                            ? Ledger.PaymentBasis.ADVANCE
                                            : Ledger.PaymentBasis.DUE;
                                    Ledger.recordPayment(t, today, charge.month(), fresh.balance(), "", today, basis);
                                });
                            } catch (Exception e) {
                                app.notice(e.getMessage() == null ? "Could not record rent" : e.getMessage());
                            }
                        })
                        .setNegativeButton("Cancel", null)))
                .setNeutralButton("Custom payment", (d, w) ->
                        app.recordPayment(property, unit, tenant, charge.month(), amount))
                .setNegativeButton("Cancel", null));
    }

    private static String field(JSONObject value, String name) { return value == null ? "" : value.optString(name); }
}
