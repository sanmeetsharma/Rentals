package com.sanmeetsharma.rentals;

import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.ArrayAdapter;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;

import org.json.JSONObject;

import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends SecureActivity {
    static final int TEXT = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES;
    static final int NUMBER = InputType.TYPE_CLASS_NUMBER;
    static final int MONEY = NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL;
    static final int PHONE = InputType.TYPE_CLASS_PHONE;
    static final int NOTES = TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE;
    static final int REQUEST_HPSEBL = 301;
    static final int REQUEST_NOTIFICATIONS = 302;
    static final int REQUEST_INSTALL = 303;
    static final ExecutorService IO = Executors.newSingleThreadExecutor();

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("d MMM uuuu", Locale.ENGLISH);
    private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("MMMM uuuu", Locale.ENGLISH);
    private static final String[] TABS = {"Overview", "Properties", "Rent", "Settings"};
    private static final String[] ICONS = {"⌂", "▤", "₹", "⚙"};
    private enum History { NONE, RENT, ELECTRICITY }

    Vault vault;
    JSONObject state;
    LinearLayout body;
    int tab;
    String propertyId = "";
    String unitId = "";
    String tenantId = "";
    String billId = "";
    boolean editingTenant;
    boolean returnToUnit;
    boolean tenantDetailsExpanded;
    boolean busy;
    private History history = History.NONE;
    private String rentHistoryTenantId = "";

    private RentalScreens rental;
    private Library library;
    private DriveSyncUi driveSync;
    private GoogleAccountUi googleAccount;
    private ScrollView pageScroll;
    private final OnBackPressedCallback backNavigation = new OnBackPressedCallback(false) {
        @Override public void handleOnBackPressed() {
            if (!canAccess() || (tab == 0 && propertyId.isEmpty())) finish();
            else back();
        }
    };

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        rental = new RentalScreens(this);
        library = new Library(this, saved);
        driveSync = new DriveSyncUi(this);
        googleAccount = new GoogleAccountUi(this, saved);
        getOnBackPressedDispatcher().addCallback(this, backNavigation);
        if (saved != null) {
            tab = saved.getInt("tab");
            propertyId = saved.getString("property", "");
            unitId = saved.getString("unit", "");
            tenantId = saved.getString("tenant", "");
            billId = saved.getString("bill", "");
            editingTenant = saved.getBoolean("editingTenant");
            returnToUnit = saved.getBoolean("returnToUnit");
            tenantDetailsExpanded = saved.getBoolean("tenantDetailsExpanded");
            history = History.valueOf(saved.getString("history", History.NONE.name()));
            rentHistoryTenantId = saved.getString("rentHistoryTenant", "");
        } else if (getIntent().getBooleanExtra("rent", false)) {
            tab = 2;
        }
    }

    @Override boolean closesSession() { return true; }

    @Override void contentForegrounded() {
        if (state != null) rental.electricity.refresh("");
        driveSync.foreground();
        library.autoCheckUpdate();
    }

    @Override protected void onStop() {
        driveSync.stopped();
        super.onStop();
    }

    @Override void contentUnlocked() {
        try {
            if (vault == null) vault = Vault.open(this);
            refresh();
        } catch (Exception error) {
            unavailable();
        }
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (intent.getBooleanExtra("rent", false)) afterUnlock(() -> selectTab(2));
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt("tab", tab);
        out.putString("property", propertyId);
        out.putString("unit", unitId);
        out.putString("tenant", tenantId);
        out.putString("bill", billId);
        out.putBoolean("editingTenant", editingTenant);
        out.putBoolean("returnToUnit", returnToUnit);
        out.putBoolean("tenantDetailsExpanded", tenantDetailsExpanded);
        out.putString("history", history.name());
        out.putString("rentHistoryTenant", rentHistoryTenantId);
        library.saveState(out);
        googleAccount.saveState(out);
    }

    @Override void unlockedActivityResult(int code, int result, Intent data) {
        if (googleAccount.result(code, result, data)) return;
        if (driveSync.result(code, result, data)) return;
        if (code == REQUEST_HPSEBL && result == RESULT_OK) {
            refresh();
            driveSync.changed();
        }
        else library.result(code, result, data);
    }

    private void unavailable() {
        frame();
        heading("Storage unavailable", "");
        empty("Could not open saved records", "If the local storage is unavailable, select a Rentals backup to restore your records.");
        body.addView(ui.button("Try again", true, () -> {
            try {
                vault = Vault.open(this);
                refresh();
            } catch (Exception error) {
                notice("Saved records could not be opened.");
            }
        }));
        body.addView(ui.button("Restore backup", false, library::restorePicker));
    }

    void refresh() {
        if (!canAccess()) return;
        try {
            int position = pageScroll == null ? 0 : pageScroll.getScrollY();
            state = vault.read();
            RentReminderJob.sync(this, state.optBoolean("reminders"));
            render(false);
            ScrollView scroll = pageScroll;
            scroll.post(() -> scroll.scrollTo(0, position));
        } catch (Exception error) {
            unavailable();
        }
    }

    void mutate(Vault.Change change) throws Exception {
        vault.update(change);
        refresh();
        driveSync.changed();
    }

    void confirmDelete(String title, String message, Vault.Change change) {
        showPrivateDialog(new AlertDialog.Builder(this).setTitle(title).setMessage(message)
                .setNegativeButton("Cancel", null).setPositiveButton("Delete", (dialog, which) -> {
                    try {
                        vault.remove(change);
                        refresh();
                        recordsChanged();
                    } catch (IllegalArgumentException error) {
                        notice(error.getMessage());
                    } catch (Exception error) {
                        notice("Could not delete this record.");
                    }
                }));
    }

    void selectTab(int selected) {
        if (!canAccess() || vault == null) return;
        tab = selected;
        propertyId = "";
        unitId = "";
        tenantId = "";
        billId = "";
        editingTenant = false;
        returnToUnit = false;
        tenantDetailsExpanded = false;
        clearHistory();
        if (state == null) refresh();
        else render();
    }

    void property(String id) {
        tab = 1;
        propertyId = id;
        unitId = "";
        tenantId = "";
        billId = "";
        editingTenant = false;
        returnToUnit = false;
        tenantDetailsExpanded = false;
        clearHistory();
        render();
    }

    void unit(String id) {
        selectUnit(id);
        render();
    }

    private void selectUnit(String id) {
        unitId = id;
        tenantId = "";
        billId = "";
        editingTenant = false;
        returnToUnit = false;
        tenantDetailsExpanded = false;
        clearHistory();
    }

    void tenant(String id) {
        if (editingTenant) hideKeyboard();
        if (!tenantId.equals(id)) tenantDetailsExpanded = false;
        tenantId = id;
        billId = "";
        editingTenant = false;
        returnToUnit = false;
        clearHistory();
        render();
    }

    void addTenantTo(String rentalId) {
        selectUnit(rentalId);
        editTenantFromUnit("");
    }

    void editTenant() {
        returnToUnit = tenantId.isEmpty();
        editingTenant = true;
        render();
    }

    void editTenantFromUnit(String id) {
        tenantId = id;
        returnToUnit = true;
        editingTenant = true;
        render();
    }

    void finishTenantEdit(String id) {
        hideKeyboard();
        editingTenant = false;
        boolean stayOnUnit = returnToUnit;
        returnToUnit = false;
        clearHistory();
        if (stayOnUnit) {
            JSONObject displayed = Ledger.displayedTenant(unit(state), Ledger.today());
            tenantId = displayed != null && id.equals(displayed.optString("id")) ? "" : id;
        } else {
            tenantId = id;
        }
        render();
    }

    void cancelTenantEdit() { back(); }

    void bill(String id) {
        history = History.ELECTRICITY;
        billId = id;
        render();
    }

    void rentHistory(String id) {
        history = History.RENT;
        rentHistoryTenantId = id;
        render();
    }

    void openRentHistory(String property, String unit, String tenant) {
        tab = 1;
        propertyId = property;
        unitId = unit;
        tenantId = tenant;
        billId = "";
        editingTenant = false;
        returnToUnit = false;
        tenantDetailsExpanded = false;
        history = History.RENT;
        rentHistoryTenantId = tenant;
        render();
    }

    void electricityHistory() {
        history = History.ELECTRICITY;
        render();
    }

    private void clearHistory() {
        history = History.NONE;
        rentHistoryTenantId = "";
    }

    JSONObject property(JSONObject root) { return Ledger.require(root, "properties", propertyId); }
    JSONObject unit(JSONObject root) { return Ledger.require(property(root), "units", unitId); }
    JSONObject tenant(JSONObject root) { return Ledger.require(unit(root), "tenants", tenantId); }
    JSONObject bill(JSONObject root) { return Ledger.require(unit(root), "bills", billId); }

    private void back() {
        if (editingTenant) {
            editingTenant = false;
            if (returnToUnit) {
                tenantId = "";
                returnToUnit = false;
            }
            hideKeyboard();
        } else if (!billId.isEmpty()) billId = "";
        else if (history != History.NONE) clearHistory();
        else if (!tenantId.isEmpty()) tenantId = "";
        else if (!unitId.isEmpty()) unitId = "";
        else if (!propertyId.isEmpty()) propertyId = "";
        else tab = 0;
        render();
    }

    private void hideKeyboard() {
        getSystemService(InputMethodManager.class).hideSoftInputFromWindow(body.getWindowToken(), 0);
    }

    private void render() { render(true); }

    private void render(boolean animate) {
        if (!canAccess()) return;
        repairRoute();
        frame();
        switch (tab) {
            case 0 -> overview();
            case 1 -> {
                if (propertyId.isEmpty()) rental.properties();
                else if (unitId.isEmpty()) rental.property();
                else if (editingTenant) rental.editTenant(tenantId.isEmpty() ? null : tenant(state));
                else if (!billId.isEmpty()) rental.electricity.bill();
                else if (history == History.ELECTRICITY) rental.electricity.history(unit(state));
                else if (history == History.RENT) rental.rentHistory(Ledger.find(unit(state), "tenants", rentHistoryTenantId));
                else if (tenantId.isEmpty()) rental.unit();
                else rental.tenant();
            }
            case 2 -> rent();
            case 3 -> library.settings();
            default -> overview();
        }
        if (animate) ui.enter(body);
    }

    void electricityRefreshed() {
        if (!canAccess() || state == null || vault == null) return;
        if (!unitId.isEmpty() && !editingTenant
                && (history == History.ELECTRICITY || (history == History.NONE && tenantId.isEmpty()))) refresh();
    }

    void recordsChanged() { driveSync.changed(); }

    void driveSyncRefreshed(boolean changed) {
        if (!canAccess() || vault == null) return;
        if (!editingTenant && (changed || tab == 3)) refresh();
        else {
            try {
                state = vault.read();
            } catch (Exception error) {
                unavailable();
            }
        }
        if (changed) rental.electricity.refresh("");
    }

    private void repairRoute() {
        JSONObject property = Ledger.find(state, "properties", propertyId);
        JSONObject unit = Ledger.find(property, "units", unitId);
        if (property == null) propertyId = "";
        if (unit == null) {
            unitId = "";
            editingTenant = false;
            clearHistory();
        }
        if (Ledger.find(unit, "tenants", tenantId) == null) {
            if (!tenantId.isEmpty()) {
                editingTenant = false;
                returnToUnit = false;
            }
            tenantId = "";
        }
        if (Ledger.find(unit, "bills", billId) == null) billId = "";
    }

    private void frame() {
        backNavigation.setEnabled(true);
        LinearLayout root = ui.vertical();
        root.setBackgroundColor(Ui.BG);
        ui.inset(root);

        var toolbar = ui.horizontal();
        toolbar.setPadding(ui.dp(20), ui.dp(9), ui.dp(20), ui.dp(10));
        if (!propertyId.isEmpty()) {
            var previous = ui.button("‹", false, this::back);
            previous.setContentDescription("Go back");
            toolbar.addView(previous);
            var gap = new View(this);
            toolbar.addView(gap, new LinearLayout.LayoutParams(ui.dp(10), 1));
        }
        TextView name = ui.text("Rentals", 21, Ui.INK, true);
        ui.weight(toolbar, name);
        root.addView(toolbar);

        ScrollView scroll = new ScrollView(this);
        pageScroll = scroll;
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        scroll.setVerticalScrollBarEnabled(false);
        body = ui.vertical();
        body.setPadding(ui.dp(20), ui.dp(10), ui.dp(20), ui.dp(20));
        scroll.addView(body, new ScrollView.LayoutParams(-1, -2));
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        LinearLayout nav = ui.horizontal();
        nav.setPadding(ui.dp(6), ui.dp(6), ui.dp(6), ui.dp(8));
        nav.setBackgroundColor(Ui.CARD);
        for (int i = 0; i < TABS.length; i++) {
            final int index = i;
            LinearLayout item = ui.vertical();
            item.setGravity(Gravity.CENTER);
            item.setMinimumHeight(ui.dp(54));
            item.setContentDescription(TABS[i]);
            item.setSelected(i == tab);
            TextView icon = ui.text(ICONS[i], 21, i == tab ? Ui.GREEN : Ui.MUTED, true);
            TextView label = ui.text(TABS[i], 11, i == tab ? Ui.GREEN : Ui.MUTED, i == tab);
            icon.setGravity(Gravity.CENTER);
            label.setGravity(Gravity.CENTER);
            icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            label.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            item.addView(icon);
            ui.gap(item, 3);
            item.addView(label);
            ui.click(item, i == tab ? Ui.SOFT : Ui.CARD, 14, Color.TRANSPARENT, () -> selectTab(index));
            ui.weight(nav, item);
        }
        if (!editingTenant) root.addView(nav);
        showPrivateContent(root);
    }

    private static final class TenantOutstanding {
        final JSONObject property, unit, tenant;
        long totalDue;
        LocalDate oldestDue;
        YearMonth oldestMonth;
        int months;

        TenantOutstanding(JSONObject property, JSONObject unit, JSONObject tenant,
                          long balance, LocalDate due, YearMonth month) {
            this.property = property;
            this.unit = unit;
            this.tenant = tenant;
            this.totalDue = balance;
            this.oldestDue = due;
            this.oldestMonth = month;
            this.months = 1;
        }

        void add(long balance, LocalDate due, YearMonth month) {
            totalDue += balance;
            months++;
            if (due.isBefore(oldestDue)) {
                oldestDue = due;
                oldestMonth = month;
            }
        }
    }

    private void overview() {
        LocalDate today = Ledger.today();
        YearMonth month = YearMonth.from(today);
        heading("Overview", month.format(MONTH));
        List<Ledger.Charge> charges = Ledger.charges(state, today);
        long due = 0, monthly = 0, collected = 0;
        int unpaid = 0, units = 0, occupied = 0;
        Map<String, TenantOutstanding> dueByTenant = new LinkedHashMap<>();
        List<JSONObject> properties = Ledger.rows(state, "properties");
        for (JSONObject property : properties) {
            for (JSONObject unit : Ledger.rows(property, "units")) {
                units++;
                if (Ledger.current(unit, today) != null) occupied++;
                for (JSONObject tenant : Ledger.rows(unit, "tenants")) {
                    for (JSONObject payment : Ledger.rows(tenant, "payments")) {
                        String received = payment.optString("date", payment.optString("month"));
                        if (received.startsWith(month.toString())) collected += payment.optLong("amount");
                    }
                }
            }
        }
        for (Ledger.Charge charge : charges) {
            if (charge.month().equals(month)) {
                monthly += charge.rent();
            }
            if (!charge.due().isAfter(today) && charge.balance() > 0) {
                due += charge.balance();
                unpaid++;
                String id = charge.tenant().optString("id");
                TenantOutstanding existing = dueByTenant.get(id);
                if (existing == null) {
                    dueByTenant.put(id, new TenantOutstanding(charge.property(), charge.unit(),
                            charge.tenant(), charge.balance(), charge.due(), charge.month()));
                } else {
                    existing.add(charge.balance(), charge.due(), charge.month());
                }
            }
        }
        LinearLayout hero = ui.vertical();
        hero.setPadding(ui.dp(20), ui.dp(19), ui.dp(20), ui.dp(19));
        ui.fill(hero, Ui.GREEN, 23, Color.TRANSPARENT);
        hero.addView(ui.text("Rent outstanding", 15, 0xffe3f2e5, true));
        ui.gap(hero, 7);
        hero.addView(ui.text(Ledger.money(due), 39, Color.WHITE, true));
        ui.gap(hero, 6);
        hero.addView(ui.text(unpaid == 1 ? "1 unpaid rent entry" : unpaid + " unpaid rent entries", 13, Ui.GOLD, false));
        ui.gap(hero, 16);
        var rentButton = ui.button("Open rent ledger", false, () -> selectTab(2));
        ui.click(rentButton, Ui.GOLD, 13, Color.TRANSPARENT, () -> selectTab(2));
        hero.addView(rentButton);
        body.addView(hero);

        ui.gap(body, 13);
        LinearLayout stats = ui.horizontal();
        ui.weight(stats, metric("Collected this month", Ledger.money(collected)));
        View divider = new View(this);
        stats.addView(divider, new LinearLayout.LayoutParams(ui.dp(10), 1));
        ui.weight(stats, metric("Monthly rent", Ledger.money(monthly)));
        body.addView(stats);
        if (!dueByTenant.isEmpty()) {
            List<TenantOutstanding> overdueTenants = new ArrayList<>(dueByTenant.values());
            overdueTenants.sort(Comparator.comparing(item -> item.oldestDue));
            section("Outstanding rent", "Open ledger", () -> selectTab(2));
            for (TenantOutstanding item : overdueTenants) {
                String unitName = item.unit.optString("name");
                String propName = item.property.optString("name");
                String tenantName = item.tenant.optString("name");
                String place = unitName.equalsIgnoreCase(tenantName) ? propName : unitName + " · " + propName;
                long days = ChronoUnit.DAYS.between(item.oldestDue, today);
                String statusText = item.months > 1
                        ? item.months + " months due · Oldest " + item.oldestMonth.format(MONTH)
                        : days == 0 ? "Due today"
                        : days + (days == 1 ? " day overdue" : " days overdue");
                card(R.drawable.ic_rent, Ui.RED, 0xfff9e6e8, tenantName, place + "\n" + statusText,
                        Ledger.money(item.totalDue), Ui.RED,
                        () -> openRentHistory(item.property.optString("id"), item.unit.optString("id"),
                                item.tenant.optString("id")));
            }
        }
        if (state.optString(GoogleAccount.FIELD).isEmpty()) {
            ui.gap(body, 13);
            String signInError = googleAccount.lastError();
            card("Sign in with Google",
                    !signInError.isEmpty() ? signInError
                            : properties.isEmpty() ? "Restore your records and sync seamlessly across devices."
                            : "Sync properties, rent, bills and files seamlessly across devices.",
                    "›", () -> googleAccount.requireAccount(null));
        } else if (driveSync.hasConflict()) {
            ui.gap(body, 13);
            card("Sync needs attention", "Conflicting offline edits found. Tap to resolve in Settings.",
                    "›", () -> selectTab(3));
        }
        Updates.Release availableUpdate = library.availableUpdate();
        if (availableUpdate != null) {
            ui.gap(body, 13);
            card("Update available · " + availableUpdate.version(),
                    "Tap to download and verify Rentals " + availableUpdate.version() + ".",
                    "›", () -> library.promptUpdate(availableUpdate));
        }
        section("Properties", "View all", () -> selectTab(1));
        if (properties.isEmpty()) {
            empty("Add your first property", "Create a property to organise its rooms and shops.");
            action("Add property", () -> rental.editProperty(null));
        } else {
            for (JSONObject property : properties.subList(0, Math.min(3, properties.size()))) {
                String address = property.optString("address");
                card(R.drawable.ic_property, property.optString("name"), address, "›",
                        () -> property(property.optString("id")), "", null);
            }
            info(occupied + " of " + units + " rentals occupied");
        }
    }

    private LinearLayout metric(String label, String value) {
        LinearLayout tile = ui.vertical();
        tile.setPadding(ui.dp(13), ui.dp(15), ui.dp(13), ui.dp(15));
        ui.fill(tile, Ui.CARD, 15, Ui.LINE);
        tile.addView(ui.text(label, 12, Ui.MUTED, false));
        ui.gap(tile, 5);
        tile.addView(ui.text(value, 20, Ui.INK, true));
        return tile;
    }

    private void rent() {
        heading("Rent ledger", "Monthly charges and recorded payments");
        LocalDate today = Ledger.today();
        List<Ledger.Charge> charges = Ledger.charges(state, today);
        int visible = 0;
        for (Ledger.Charge charge : charges) {
            if (charge.balance() <= 0 || charge.due().isAfter(today.plusDays(7))) continue;
            if (visible++ == 0) section("Due and upcoming", "", null);
            chargeCard(charge);
        }
        if (visible == 0) empty("No rent due soon", "Upcoming balances appear here seven days before the due date.");
        section("Recent rent", "", null);
        if (charges.isEmpty()) empty("No rent records yet", "Add a tenancy to start a monthly ledger.");
        for (Ledger.Charge charge : charges.subList(0, Math.min(36, charges.size()))) chargeCard(charge);
    }

    void chargeCard(Ledger.Charge charge) {
        String status = charge.rent() == 0 ? "Rent unrecorded"
                : charge.balance() == 0 ? "Paid" : "Due " + date(charge.due().toString());
        String label = charge.month().format(MONTH) + " · " + charge.unit().optString("name");
        card(label, charge.tenant().optString("name") + " · " + status,
                Ledger.money(charge.balance() == 0 ? charge.paid() : charge.balance()), () -> rentDetails(charge));
    }

    void showCharge(Ledger.Charge charge) { rentDetails(charge); }

    private void rentDetails(Ledger.Charge charge) {
        Form form = new Form(charge.month().format(MONTH) + " rent");
        form.note(charge.property().optString("name") + " · " + charge.unit().optString("name")
                + "\n" + charge.tenant().optString("name") + "\nDue " + date(charge.due().toString())
                + "\n\nRent " + Ledger.money(charge.rent()) + "   ·   Received " + Ledger.money(charge.paid())
                + "\nBalance " + Ledger.money(charge.balance()));
        AlertDialog.Builder builder = form.builder().setNegativeButton("Close", null);
        if (charge.balance() > 0) builder.setNeutralButton("Remind tenant", (d, w) -> remind(charge));
        AlertDialog dialog = builder.setPositiveButton("Record payment", (d, w) -> recordPayment(charge.property(),
                charge.unit(), charge.tenant(), charge.month(), charge.balance())).create();
        for (JSONObject payment : Ledger.rows(charge.tenant(), "payments")) {
            for (JSONObject allocation : Ledger.allocations(payment)) {
                if (!charge.month().toString().equals(allocation.optString("month"))) continue;
                Ledger.PaymentBasis basis = Ledger.PaymentBasis.of(payment);
                form.note(Ledger.money(allocation.optLong("amount")) + " · " + date(payment.optString("date"))
                        + (basis == Ledger.PaymentBasis.LEGACY ? "" : " · " + basis.label)
                        + (payment.optString("notes").isEmpty() ? "" : "\n" + payment.optString("notes")));
                form.button("Edit payment", () -> {
                    dialog.dismiss();
                    editRentPayment(charge.property(), charge.unit(), charge.tenant(), payment);
                });
            }
        }
        showPrivateDialog(dialog);
    }

    void recordPayment(JSONObject property, JSONObject unit, JSONObject tenant, YearMonth month, long balance) {
        rentPayment(property, unit, tenant, null, month, balance);
    }

    void editRentPayment(JSONObject property, JSONObject unit, JSONObject tenant, JSONObject receipt) {
        rentPayment(property, unit, tenant, receipt, Ledger.paymentStartingMonth(receipt), receipt.optLong("amount"));
    }

    private void rentPayment(JSONObject property, JSONObject unit, JSONObject tenant, JSONObject receipt,
                             YearMonth month, long amountPaise) {
        Form form = new Form(receipt == null ? "Record rent payment" : "Edit rent payment");
        EditText amount = form.field("Amount received (₹)", amountPaise > 0 ? Ledger.amountInput(amountPaise) : "", MONEY);
        String paidOn = receipt == null ? "" : receipt.optString("date");
        CalendarField date = form.dateField("Received on", paidOn.isEmpty() ? Ledger.today().toString() : paidOn,
                false, Ledger.today());
        Ledger.PaymentBasis savedBasis = receipt == null ? null : Ledger.PaymentBasis.of(receipt);
        Ledger.PaymentBasis defaultBasis;
        if (savedBasis != null) {
            defaultBasis = savedBasis;
        } else if (month != null) {
            Ledger.Charge target = Ledger.charge(property, unit, tenant, month);
            defaultBasis = target != null && target.due().isAfter(date.date())
                    ? Ledger.PaymentBasis.ADVANCE : Ledger.PaymentBasis.DUE;
        } else {
            defaultBasis = Ledger.outstanding(tenant, date.date()) > 0
                    ? Ledger.PaymentBasis.DUE : Ledger.PaymentBasis.ADVANCE;
        }
        Ledger.PaymentBasis[] basis = {defaultBasis};
        boolean includeLegacy = savedBasis == Ledger.PaymentBasis.LEGACY;
        Ledger.PaymentBasis[] options = includeLegacy
                ? new Ledger.PaymentBasis[]{Ledger.PaymentBasis.DUE, Ledger.PaymentBasis.ADVANCE, Ledger.PaymentBasis.LEGACY}
                : new Ledger.PaymentBasis[]{Ledger.PaymentBasis.DUE, Ledger.PaymentBasis.ADVANCE};
        TextView[] basisButtons = new TextView[options.length];
        LinearLayout basisRow = ui.horizontal();
        form.label("Payment basis");
        form.add(basisRow);
        CalendarField start = form.monthField("Rent month (optional)", month == null ? "" : month.toString(), true);
        TextView basisNote = form.noteText("");
        Runnable[] syncBasisUi = new Runnable[1];
        syncBasisUi[0] = () -> {
            for (int i = 0; i < options.length; i++) {
                boolean active = options[i] == basis[0];
                TextView button = basisButtons[i];
                button.setTextColor(active ? Color.WHITE : Ui.GREEN);
                int index = i;
                ui.click(button, active ? Ui.GREEN : Ui.SOFT, 11, Color.TRANSPARENT, () -> {
                    basis[0] = options[index];
                    syncBasisUi[0].run();
                });
            }
            basisNote.setText(basisDescription(basis[0]));
        };
        for (int i = 0; i < options.length; i++) {
            if (i > 0) basisRow.addView(new View(this), new LinearLayout.LayoutParams(ui.dp(6), 1));
            String caption = options[i] == Ledger.PaymentBasis.LEGACY ? "Existing" : options[i].label;
            TextView button = ui.inlineButton(caption, Ui.GREEN, Ui.SOFT, () -> {});
            basisButtons[i] = button;
            ui.weight(basisRow, button);
        }
        syncBasisUi[0].run();
        if (receipt == null) {
            Runnable autoBasis = () -> {
                YearMonth chosen = start.month();
                if (chosen == null) return;
                Ledger.Charge target = Ledger.charge(property, unit, tenant, chosen);
                if (target == null) return;
                basis[0] = target.due().isAfter(date.date()) ? Ledger.PaymentBasis.ADVANCE : Ledger.PaymentBasis.DUE;
                syncBasisUi[0].run();
            };
            start.onChange(autoBasis);
            date.onChange(autoBasis);
        }
        EditText notes = form.field("Notes or payment reference", receipt == null ? "" : receipt.optString("notes"), NOTES);
        Runnable delete = receipt == null ? null : () -> confirmDelete("Delete rent payment?",
                "This removes the receipt and restores any rent balances it covered.", root -> {
                    JSONObject current = paymentTenant(root, property, unit, tenant);
                    JSONObject stored = Ledger.require(current, "payments", receipt.optString("id"));
                    checkEdit(receipt, stored, "amount", "date", "notes", "applyFrom", "month", "allocations", "basis");
                    Ledger.delete(current, "payments", stored.optString("id"));
                });
        form.show("Save payment", () -> {
            long paid = Ledger.paise(value(amount));
            mutate(root -> {
                JSONObject current = paymentTenant(root, property, unit, tenant);
                if (receipt == null) {
                    Ledger.recordPayment(current, date.date(), start.month(), paid, value(notes), Ledger.today(), basis[0]);
                } else {
                    JSONObject stored = Ledger.require(current, "payments", receipt.optString("id"));
                    checkEdit(receipt, stored, "amount", "date", "notes", "applyFrom", "month", "allocations", "basis");
                    Ledger.editPayment(current, stored, date.date(), start.month(), paid, value(notes), Ledger.today(), basis[0]);
                }
            });
        }, delete);
    }

    private static String basisDescription(Ledger.PaymentBasis basis) {
        return switch (basis) {
            case DUE -> "Covers unpaid rent due on or before the payment date. Any extra stays as unallocated credit.";
            case ADVANCE -> "Covers upcoming rent not yet due on the payment date, leaving past dues separate.";
            case LEGACY -> "Keeps the existing automatic allocation across due and future months.";
        };
    }

    private static JSONObject paymentTenant(JSONObject root, JSONObject property, JSONObject unit, JSONObject tenant) {
        JSONObject p = Ledger.require(root, "properties", property.optString("id"));
        JSONObject u = Ledger.require(p, "units", unit.optString("id"));
        return Ledger.require(u, "tenants", tenant.optString("id"));
    }

    void remind(Ledger.Charge charge) {
        String number = charge.tenant().optString("phone");
        if (number.isEmpty()) {
            notice("Add the tenant’s mobile number first.");
            return;
        }
        String message = "Hello " + charge.tenant().optString("name") + ", a reminder that "
                + Ledger.money(charge.balance()) + " in rent for " + charge.month().format(MONTH)
                + " is due on " + date(charge.due().toString()) + ". Thank you.";
        showPrivateDialog(new AlertDialog.Builder(this).setTitle("Send rent reminder").setMessage(message)
                .setPositiveButton("WhatsApp", (d, w) -> launch(new Intent(Intent.ACTION_VIEW,
                        Uri.parse("https://wa.me/" + number.replace("+", "")).buildUpon()
                                .appendQueryParameter("text", message).build())))
                .setNeutralButton("SMS", (d, w) -> launch(new Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + number))
                        .putExtra("sms_body", message))).setNegativeButton("Cancel", null));
    }

    void heading(String title, String subtitle) {
        heading(title, subtitle, "", null);
    }

    void heading(String title, String subtitle, String action, Runnable callback) {
        LinearLayout row = ui.horizontal();
        ui.weight(row, ui.text(title, 32, Ui.INK, true));
        if (callback != null) row.addView(ui.button(action, false, callback));
        body.addView(row);
        if (!subtitle.isEmpty()) {
            ui.gap(body, 5);
            body.addView(ui.text(subtitle, 14, Ui.MUTED, false));
        }
        ui.gap(body, 16);
    }

    void section(String title, String link, Runnable callback) {
        ui.gap(body, 18);
        LinearLayout row = ui.horizontal();
        ui.weight(row, ui.text(title, 19, Ui.INK, true));
        if (callback != null) row.addView(ui.button(link, false, callback));
        body.addView(row);
        ui.gap(body, 9);
    }

    void action(String caption, Runnable callback) {
        ui.gap(body, 8);
        body.addView(ui.button(caption, true, callback));
        ui.gap(body, 5);
    }

    void usePattern(int baseColor, int lineColor) {
        if (pageScroll != null) pageScroll.setBackground(ui.pattern(baseColor, lineColor));
    }

    void info(String message) {
        if (!message.isEmpty()) {
            ui.gap(body, 7);
            body.addView(ui.text(message, 13, Ui.MUTED, false));
        }
    }

    void empty(String title, String details) { card(title, details, "", null); }

    void card(String title, String subtitle, String right, Runnable callback) {
        card(title, subtitle, right, callback, "", null);
    }

    void card(String title, String subtitle, String right, Runnable callback, String action, Runnable onAction) {
        card(0, title, subtitle, right, callback, action, onAction);
    }

    record CardAction(String label, int foreground, int background, Runnable action) {}

    void historyCard(int strokeColor, int accentColor, String title, String subtitle, String right,
                     Runnable onCard, Runnable onHeaderEdit, int headerTint, List<CardAction> actions) {
        LinearLayout card = ui.vertical();
        ui.fill(card, Ui.CARD, 15, strokeColor);
        LinearLayout header = ui.horizontal();
        header.setPadding(ui.dp(14), ui.dp(13), ui.dp(14), actions.isEmpty() ? ui.dp(13) : ui.dp(10));
        LinearLayout copy = ui.vertical();
        copy.addView(ui.text(title, 16, Ui.INK, true));
        if (!subtitle.isEmpty()) {
            ui.gap(copy, 4);
            copy.addView(ui.text(subtitle, 13, Ui.MUTED, false));
        }
        ui.weight(header, copy);
        if (!right.isEmpty()) {
            TextView detail = ui.text(right, 14, accentColor, true);
            detail.setGravity(Gravity.END);
            detail.setPadding(ui.dp(10), 0, 0, 0);
            header.addView(detail);
        }
        if (onHeaderEdit != null) {
            header.addView(new View(this), new LinearLayout.LayoutParams(ui.dp(8), 1));
            header.addView(ui.inlineButton("Edit", accentColor, headerTint, onHeaderEdit));
        }
        if (onCard != null) ui.click(header, Color.TRANSPARENT, 15, Color.TRANSPARENT, onCard);
        card.addView(header);
        if (!actions.isEmpty()) {
            View divider = new View(this);
            divider.setBackgroundColor(strokeColor);
            LinearLayout.LayoutParams lineParams = new LinearLayout.LayoutParams(-1, Math.max(1, ui.dp(0.8f)));
            lineParams.setMargins(ui.dp(14), 0, ui.dp(14), 0);
            card.addView(divider, lineParams);
            LinearLayout bar = ui.horizontal();
            bar.setPadding(ui.dp(10), ui.dp(8), ui.dp(10), ui.dp(10));
            for (int i = 0; i < actions.size(); i++) {
                if (i > 0) bar.addView(new View(this), new LinearLayout.LayoutParams(ui.dp(6), 1));
                CardAction item = actions.get(i);
                ui.weight(bar, ui.inlineButton(item.label(), item.foreground(), item.background(), item.action()));
            }
            card.addView(bar);
        }
        body.addView(card);
        ui.gap(body, 9);
    }

    void card(int icon, String title, String subtitle, String right, Runnable callback, String action, Runnable onAction) {
        card(icon, Ui.GREEN, Ui.SOFT, title, subtitle, right, Ui.GREEN, callback, action, onAction);
    }

    void card(int icon, int iconColor, int iconBackground, String title, String subtitle, String right,
              int rightColor, Runnable callback) {
        card(icon, iconColor, iconBackground, title, subtitle, right, rightColor, callback, "", null);
    }

    private void card(int icon, int iconColor, int iconBackground, String title, String subtitle, String right,
                      int rightColor, Runnable callback, String action, Runnable onAction) {
        LinearLayout row = ui.horizontal();
        row.setPadding(ui.dp(14), ui.dp(13), ui.dp(14), ui.dp(13));
        if (icon != 0) {
            var badge = ui.iconBadge(icon, iconColor, iconBackground);
            LinearLayout.LayoutParams params = (LinearLayout.LayoutParams) badge.getLayoutParams();
            params.setMarginEnd(ui.dp(11));
            row.addView(badge, params);
        }
        LinearLayout copy = ui.vertical();
        copy.addView(ui.text(title, 16, Ui.INK, true));
        if (!subtitle.isEmpty()) {
            ui.gap(copy, 4);
            copy.addView(ui.text(subtitle, 13, Ui.MUTED, false));
        }
        ui.weight(row, copy);
        if (!right.isEmpty()) {
            TextView detail = ui.text(right, 13, rightColor, true);
            detail.setPadding(ui.dp(10), 0, 0, 0);
            row.addView(detail);
        }
        if (callback == null) ui.fill(row, Ui.CARD, 15, Ui.LINE);
        else ui.click(row, Ui.CARD, 15, Ui.LINE, callback);
        if (onAction != null) row.addView(ui.button(action, false, onAction));
        body.addView(row);
        ui.gap(body, 8);
    }

    void notice(String message) { Toast.makeText(this, message, Toast.LENGTH_LONG).show(); }

    void launch(Intent intent) {
        try {
            startActivity(intent);
        } catch (RuntimeException error) {
            notice("No compatible app is available on this device.");
        }
    }

    Library library() { return library; }
    DriveSyncUi driveSync() { return driveSync; }
    GoogleAccountUi googleAccount() { return googleAccount; }

    static String monthLabel(String month) { return YearMonth.parse(month).format(MONTH); }

    interface Submit { void run() throws Exception; }
    interface Work { void run() throws Exception; }

    void background(String completed, Work work) {
        if (busy) {
            notice("Please wait for the current operation.");
            return;
        }
        busy = true;
        IO.submit(() -> {
            boolean success = false;
            try {
                work.run();
                success = true;
            } catch (Exception ignored) {
                // Error payloads can contain filenames or provider credentials.
            }
            final boolean done = success;
            runOnUiThread(() -> {
                busy = false;
                afterUnlock(() -> {
                    if (done) {
                        if (!completed.isEmpty()) notice(completed);
                        refresh();
                        driveSync.changed();
                    } else notice("Could not complete the operation. Check the file and connection.");
                });
            });
        });
    }

    final class Form {
        private final LinearLayout fields;
        private LinearLayout target;
        private final ScrollView scroll;
        private final String title;

        Form(String title) {
            this.title = title;
            fields = ui.vertical();
            fields.setPadding(ui.dp(21), ui.dp(9), ui.dp(21), ui.dp(8));
            target = fields;
            scroll = new ScrollView(MainActivity.this);
            scroll.addView(fields);
        }

        LinearLayout beginGroup() {
            LinearLayout group = ui.vertical();
            target.addView(group, new LinearLayout.LayoutParams(-1, -2));
            target = group;
            return group;
        }

        void endGroup() { target = fields; }

        EditText field(String label, String initial, int input) {
            label(label);
            EditText field = new EditText(MainActivity.this);
            field.setSingleLine(input != NOTES);
            field.setInputType(input);
            field.setImeOptions(field.getImeOptions() | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
            field.setText(initial);
            field.setHint(label);
            field.setTextSize(16);
            field.setFreezesText(false);
            target.addView(field, new LinearLayout.LayoutParams(-1, -2));
            ui.gap(target, 9);
            return field;
        }

        CalendarField dateField(String label, String initial, boolean optional) {
            return dateField(label, initial, optional, CalendarField.MAX);
        }

        CalendarField dateField(String label, String initial, boolean optional, LocalDate latest) {
            return calendarField(label, initial.isEmpty() ? null : LocalDate.parse(initial), false, optional, latest);
        }

        CalendarField monthField(String label, String initial, boolean optional) {
            return calendarField(label, initial.isEmpty() ? null : YearMonth.parse(initial).atDay(1),
                    true, optional, CalendarField.MAX);
        }

        private CalendarField calendarField(String label, LocalDate initial, boolean monthOnly, boolean optional, LocalDate latest) {
            label(label);
            CalendarField field = new CalendarField(MainActivity.this, label, initial, monthOnly, optional, latest);
            target.addView(field.view(), new LinearLayout.LayoutParams(-1, -2));
            ui.gap(target, 9);
            return field;
        }

        Spinner choices(String label, String[] values, String current) {
            label(label);
            Spinner spinner = new Spinner(MainActivity.this);
            ArrayAdapter<String> adapter = new ArrayAdapter<>(MainActivity.this, android.R.layout.simple_spinner_dropdown_item, values);
            spinner.setAdapter(adapter);
            int selected = adapter.getPosition(current);
            if (selected >= 0) spinner.setSelection(selected);
            spinner.setMinimumHeight(ui.dp(45));
            target.addView(spinner);
            ui.gap(target, 9);
            return spinner;
        }

        void label(String label) { target.addView(ui.text(label, 13, Ui.MUTED, true)); }

        void add(View view) {
            ui.gap(target, 5);
            target.addView(view, new LinearLayout.LayoutParams(-1, -2));
            ui.gap(target, 9);
        }

        TextView noteText(String description) {
            TextView view = ui.text(description, 13, Ui.MUTED, false);
            target.addView(view);
            ui.gap(target, 8);
            return view;
        }

        void note(String description) {
            ui.gap(target, 5);
            target.addView(ui.text(description, 15, Ui.INK, false));
            ui.gap(target, 8);
        }

        void button(String label, Runnable action) { target.addView(ui.button(label, false, action)); }

        AlertDialog.Builder builder() { return new AlertDialog.Builder(MainActivity.this).setTitle(title).setView(scroll); }

        void showPage(String save, Runnable cancel, Submit submit) {
            scroll.removeView(fields);
            fields.setPadding(0, 0, 0, 0);
            body.addView(fields);
            action(save, () -> submit(submit));
            body.addView(ui.button("Cancel", false, cancel));
            body.setFocusableInTouchMode(true);
            body.requestFocus();
        }

        void show(String save, Submit submit) {
            show(save, submit, null);
        }

        void show(String save, Submit submit, Runnable delete) {
            AlertDialog.Builder builder = builder().setNegativeButton("Cancel", null).setPositiveButton(save, null);
            if (delete != null) builder.setNeutralButton("Delete", (d, w) -> delete.run());
            AlertDialog dialog = builder.create();
            dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(button -> {
                if (submit(submit)) dialog.dismiss();
            }));
            dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
            showPrivateDialog(dialog);
        }

        private boolean submit(Submit submit) {
            try {
                submit.run();
                return true;
            } catch (IllegalArgumentException error) {
                notice(error.getMessage());
            } catch (Exception error) {
                notice("Could not save the record.");
            }
            return false;
        }
    }

    static String value(EditText field) { return field.getText().toString().trim(); }

    static String required(EditText field, String label) {
        String value = value(field);
        if (value.isEmpty()) throw new IllegalArgumentException("Enter " + label + ".");
        return value;
    }

    static void checkEdit(JSONObject shown, JSONObject stored, String... fields) {
        if (shown == null) return;
        for (String field : fields) {
            if (!SyncMerge.same(shown.opt(field), stored.opt(field))) {
                throw new IllegalArgumentException("This record changed since you opened it. Close and reopen the editor.");
            }
        }
    }

    static String date(String value) { return value.isEmpty() ? "" : LocalDate.parse(value).format(DATE); }

    static int integer(EditText field, int min, int max, String label) {
        try {
            int value = Integer.parseInt(value(field));
            if (value >= min && value <= max) return value;
        } catch (NumberFormatException ignored) {}
        throw new IllegalArgumentException("Enter " + label + " between " + min + " and " + max + ".");
    }
}
