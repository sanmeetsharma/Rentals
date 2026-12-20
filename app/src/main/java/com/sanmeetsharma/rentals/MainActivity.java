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
    private static final int[] ICONS = {R.drawable.ic_overview, R.drawable.ic_property, R.drawable.ic_rent, R.drawable.ic_settings};
    private enum RentFilter {
        DUE("Due"), UPCOMING("Upcoming"), PAID("Paid"), ALL("All");

        final String label;
        RentFilter(String label) { this.label = label; }
    }
    private RentFilter rentFilter;
    private int historyOrigin = -1;
    private int historyScroll;
    private enum History { NONE, RENT, ELECTRICITY }

    Vault vault;
    JSONObject state;
    LinearLayout body;
    int tab;
    String propertyId = "";
    String unitId = "";
    String tenantId = "";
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
    private View activeTabIcon;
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
            historyOrigin = saved.getInt("historyOrigin", -1);
            historyScroll = saved.getInt("historyScroll");
            if (saved.containsKey("filter")) rentFilter = RentFilter.valueOf(saved.getString("filter"));
            propertyId = saved.getString("property", "");
            unitId = saved.getString("unit", "");
            tenantId = saved.getString("tenant", "");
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
        out.putInt("historyOrigin", historyOrigin);
        out.putInt("historyScroll", historyScroll);
        if (rentFilter != null) out.putString("filter", rentFilter.name());
        out.putString("property", propertyId);
        out.putString("unit", unitId);
        out.putString("tenant", tenantId);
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
        propertyId = unitId = tenantId = "";
        editingTenant = false;
        clearHistory();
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
        if (state != null && pageScroll != null && tab == selected && propertyId.isEmpty()) {
            pageScroll.smoothScrollTo(0, 0);
            return;
        }
        tab = selected;
        rentFilter = null;
        propertyId = "";
        unitId = "";
        tenantId = "";
        editingTenant = false;
        returnToUnit = false;
        tenantDetailsExpanded = false;
        clearHistory();
        if (state == null) refresh();
        else render();
        if (activeTabIcon != null) ui.selectIcon(activeTabIcon);
    }

    void property(String id) {
        tab = 1;
        propertyId = id;
        unitId = "";
        tenantId = "";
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
        editingTenant = false;
        returnToUnit = false;
        tenantDetailsExpanded = false;
        clearHistory();
    }

    void tenant(String id) {
        if (editingTenant) hideKeyboard();
        if (!tenantId.equals(id)) tenantDetailsExpanded = false;
        tenantId = id;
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

    void rentHistory(String id) {
        history = History.RENT;
        rentHistoryTenantId = id;
        render();
    }

    private void openRentHistory(String property, String unit, String tenant) {
        historyOrigin = tab;
        historyScroll = pageScroll.getScrollY();
        tab = 1;
        propertyId = property;
        unitId = unit;
        tenantId = tenant;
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
        historyOrigin = -1;
        rentHistoryTenantId = "";
    }

    JSONObject property(JSONObject root) { return Ledger.require(root, "properties", propertyId); }
    JSONObject unit(JSONObject root) { return Ledger.require(property(root), "units", unitId); }
    JSONObject tenant(JSONObject root) { return Ledger.require(unit(root), "tenants", tenantId); }

    private void back() {
        if (editingTenant) {
            editingTenant = false;
            if (returnToUnit) {
                tenantId = "";
                returnToUnit = false;
            }
            hideKeyboard();
        } else if (historyOrigin >= 0) {
            tab = historyOrigin;
            propertyId = unitId = tenantId = "";
            clearHistory();
            render();
            ScrollView scroll = pageScroll;
            int position = historyScroll;
            scroll.post(() -> scroll.scrollTo(0, position));
            return;
        } else if (history != History.NONE) clearHistory();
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
    }

    private void frame() {
        backNavigation.setEnabled(true);
        LinearLayout root = ui.vertical();
        root.setBackgroundColor(Ui.BG);
        ui.inset(root);

        if (!propertyId.isEmpty()) {
            LinearLayout toolbar = ui.horizontal();
            toolbar.setPadding(ui.dp(6), ui.dp(2), ui.dp(12), 0);
            String parent = backLabel();
            TextView previous = ui.button(parent, R.drawable.ic_back, Ui.GREEN, Color.TRANSPARENT, this::back);
            previous.setMaxLines(1);
            previous.setEllipsize(android.text.TextUtils.TruncateAt.END);
            previous.setContentDescription("Back to " + parent);
            toolbar.addView(previous);
            root.addView(toolbar);
        }

        ScrollView scroll = new ScrollView(this);
        pageScroll = scroll;
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        scroll.setVerticalScrollBarEnabled(false);
        body = ui.vertical();
        body.setPadding(ui.dp(18), ui.dp(propertyId.isEmpty() ? 18 : 5), ui.dp(18), ui.dp(24));
        scroll.addView(body, new ScrollView.LayoutParams(-1, -2));
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        if (!editingTenant) {
            ui.divider(root, Ui.LINE);
            root.addView(navigation());
        }
        showPrivateContent(root);
    }

    private String backLabel() {
        if (historyOrigin >= 0) return TABS[historyOrigin];
        if (unitId.isEmpty()) return "Properties";
        if (editingTenant || history != History.NONE || !tenantId.isEmpty()) return unit(state).optString("name");
        return property(state).optString("name");
    }

    private LinearLayout navigation() {
        LinearLayout nav = ui.horizontal();
        nav.setPadding(ui.dp(4), ui.dp(7), ui.dp(4), ui.dp(8));
        nav.setBackgroundColor(Ui.CARD);
        for (int i = 0; i < TABS.length; i++) {
            int index = i;
            boolean selected = i == (historyOrigin >= 0 ? historyOrigin : tab);
            LinearLayout item = ui.vertical();
            item.setGravity(Gravity.CENTER);
            item.setMinimumHeight(ui.dp(54));
            item.setContentDescription(TABS[i]);
            item.setSelected(selected);
            View icon = ui.icon(ICONS[i], selected ? Ui.GREEN : Ui.MUTED, 22);
            if (selected) {
                activeTabIcon = icon;
                ui.fill(icon, Ui.SOFT, 16, Color.TRANSPARENT);
            }
            item.addView(icon, new LinearLayout.LayoutParams(ui.dp(54), ui.dp(31)));
            ui.gap(item, 3);
            TextView label = ui.text(TABS[i], 11, selected ? Ui.GREEN : Ui.MUTED, selected);
            label.setGravity(Gravity.CENTER);
            label.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            item.addView(label);
            ui.click(item, Color.TRANSPARENT, 14, Color.TRANSPARENT, () -> selectTab(index));
            ui.weight(nav, item);
        }
        return nav;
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
        LinearLayout title = ui.horizontal();
        title.addView(ui.iconBadge(R.drawable.ic_property, Color.WHITE, Ui.GREEN));
        ui.space(title, 10);
        ui.weight(title, ui.text("Rentals", 25, Ui.INK, true));
        String period = ui.compact() ? month.format(DateTimeFormatter.ofPattern("MMM uuuu", Locale.ENGLISH)) : month.format(MONTH);
        title.addView(ui.text(period, 14, Ui.MUTED, true));
        body.addView(title);
        ui.gap(body, 18);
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
        if (properties.isEmpty()) {
            LinearLayout welcome = ui.vertical();
            welcome.setPadding(ui.dp(20), ui.dp(20), ui.dp(20), ui.dp(20));
            ui.backdrop(welcome, Ui.GREEN, Ui.FOREST);
            welcome.addView(ui.text("Add your first property", 24, Color.WHITE, true));
            ui.gap(welcome, 7);
            welcome.addView(ui.text("Start with a name and address. Add rooms, shops and tenants inside.", 15, Ui.SOFT, false));
            ui.gap(welcome, 18);
            welcome.addView(ui.button("Add property", R.drawable.ic_add, Ui.FOREST, Ui.GOLD, () -> rental.editProperty(null)));
            body.addView(welcome);
        } else {
            portfolio(due, unpaid, collected, monthly);
        }
        if (!dueByTenant.isEmpty()) {
            List<TenantOutstanding> overdueTenants = new ArrayList<>(dueByTenant.values());
            overdueTenants.sort(Comparator.comparing(item -> item.oldestDue));
            section("Rent due", "", null);
            for (TenantOutstanding item : overdueTenants) {
                String unitName = item.unit.optString("name");
                String propName = item.property.optString("name");
                String tenantName = item.tenant.optString("name");
                String place = unitName.equalsIgnoreCase(tenantName) ? propName : unitName + " · " + propName;
                long days = ChronoUnit.DAYS.between(item.oldestDue, today);
                String statusText = item.months > 1
                        ? item.months + " months · From " + item.oldestMonth.format(DateTimeFormatter.ofPattern("MMM uuuu", Locale.ENGLISH))
                        : days == 0 ? "Due today"
                        : days + (days == 1 ? " day overdue" : " days overdue");
                card(R.drawable.ic_rent, Ui.RED, 0xfff9e6e8, tenantName, place + "\n" + statusText,
                        Ledger.money(item.totalDue), Ui.RED,
                        () -> openRentHistory(item.property.optString("id"), item.unit.optString("id"),
                                item.tenant.optString("id")));
            }
        }
        if (!properties.isEmpty()) {
            section("Properties", "View all", () -> selectTab(1));
            for (JSONObject property : properties.subList(0, Math.min(3, properties.size()))) {
                rental.propertyCard(property, false);
            }
            if (properties.size() > 1 && units > 0) info(occupied + " of " + units + " rentals occupied");
        }
        if (state.optString(GoogleAccount.FIELD).isEmpty()) {
            ui.gap(body, 13);
            String signInError = googleAccount.lastError();
            card("Sign in with Google",
                    !signInError.isEmpty() ? signInError
                            : properties.isEmpty() ? "Restore your properties from Google Drive."
                            : "Sync records and files across your devices.",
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
    }

    private void portfolio(long due, int unpaid, long collected, long monthly) {
        LinearLayout hero = ui.vertical();
        hero.setPadding(ui.dp(18), ui.dp(18), ui.dp(18), ui.dp(17));
        ui.backdrop(hero, 0xff126454, Ui.FOREST);
        LinearLayout top = ui.horizontal();
        LinearLayout amounts = ui.vertical();
        amounts.addView(ui.text("Outstanding rent", 14, Ui.SOFT, true));
        ui.gap(amounts, 5);
        amounts.addView(ui.text(Ledger.money(due), 34, Color.WHITE, true));
        ui.gap(amounts, 6);
        String status = unpaid == 0 ? "All caught up" : unpaid == 1 ? "1 payment due" : unpaid + " payments due";
        amounts.addView(ui.text(status, 14, Ui.GOLD, true));
        ui.weight(top, amounts);
        if (getResources().getConfiguration().screenWidthDp >= 350 && Ledger.money(due).length() < 9
                && getResources().getConfiguration().fontScale <= 1.2f) {
            var skyline = new android.widget.ImageView(this);
            skyline.setImageResource(R.drawable.portfolio);
            skyline.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            top.addView(skyline, new LinearLayout.LayoutParams(ui.dp(112), ui.dp(85)));
        }
        hero.addView(top);
        ui.gap(hero, 16);
        ui.divider(hero, 0x44ffffff);
        ui.gap(hero, 14);
        LinearLayout stats = ui.horizontal();
        stats.setGravity(Gravity.BOTTOM);
        ui.weight(stats, metric(ui.compact() ? "Received" : "Received this month", collected));
        ui.space(stats, 10);
        ui.weight(stats, metric("Monthly rent", monthly));
        hero.addView(stats);
        body.addView(hero);
        ui.gap(body, 12);
        body.addView(ui.button("Open rent ledger", R.drawable.ic_rent, Ui.GREEN, Ui.SOFT, () -> selectTab(2)));
    }

    private LinearLayout metric(String label, long value) {
        LinearLayout tile = ui.vertical();
        tile.addView(ui.text(label, 13, Ui.SOFT, false));
        ui.gap(tile, 4);
        tile.addView(ui.text(Ledger.money(value), 20, Color.WHITE, true));
        return tile;
    }

    private void rent() {
        LocalDate today = Ledger.today();
        List<Ledger.Charge> charges = Ledger.ledgerEntries(state, today);
        if (charges.isEmpty()) {
            heading("Rent ledger", "");
            empty("No rent entries yet", "Add a tenancy to start tracking rent.");
            action("Open properties", () -> selectTab(1));
            return;
        }
        if (rentFilter == null) {
            rentFilter = charges.stream().anyMatch(c -> c.balance() > 0 && !c.due().isAfter(today))
                    ? RentFilter.DUE : RentFilter.ALL;
        }
        heading("Rent ledger", "");
        LinearLayout filters = ui.horizontal();
        ui.fill(filters, Ui.CARD, 15, Ui.LINE);
        filters.setPadding(ui.dp(4), ui.dp(4), ui.dp(4), ui.dp(4));
        for (RentFilter filter : RentFilter.values()) {
            boolean selected = rentFilter == filter;
            TextView button = ui.inlineButton(filter.label, selected ? Color.WHITE : Ui.MUTED,
                    selected ? Ui.GREEN : Color.TRANSPARENT, () -> {
                        if (rentFilter == filter) return;
                        rentFilter = filter;
                        render();
                    });
            button.setSelected(selected);
            filters.addView(button, new LinearLayout.LayoutParams(0, -1, filter == RentFilter.UPCOMING ? 1.55f : 1f));
        }
        body.addView(filters);
        ui.gap(body, 16);
        charges.removeIf(charge -> switch (rentFilter) {
            case DUE -> charge.balance() <= 0 || charge.due().isAfter(today);
            case UPCOMING -> charge.balance() <= 0 || !charge.due().isAfter(today) || charge.due().isAfter(today.plusDays(30));
            case PAID -> charge.balance() > 0 || charge.paid() == 0;
            case ALL -> false;
        });
        if (rentFilter == RentFilter.UPCOMING) {
            body.addView(ui.text("Due in the next 30 days", 14, Ui.MUTED, true));
            ui.gap(body, 10);
        }
        if (charges.isEmpty()) {
            empty(switch (rentFilter) {
                case DUE -> "No outstanding rent";
                case UPCOMING -> "No upcoming charges";
                case PAID -> "No paid months yet";
                case ALL -> "No entries yet";
            }, "");
            return;
        }
        if (rentFilter == RentFilter.DUE || rentFilter == RentFilter.UPCOMING) {
            charges.sort(Comparator.comparing(Ledger.Charge::due));
        }
        showCharges(charges, today, 0);
    }

    private void showCharges(List<Ledger.Charge> charges, LocalDate today, int offset) {
        int end = Math.min(charges.size(), offset + 36);
        for (Ledger.Charge charge : charges.subList(offset, end)) {
            String tenant = charge.tenant().optString("name");
            String unit = charge.unit().optString("name");
            String location = charge.property().optString("name");
            if (!unit.equalsIgnoreCase(tenant)) location += " · " + unit;
            boolean paid = charge.rent() > 0 && charge.balance() == 0;
            boolean due = charge.balance() > 0 && !charge.due().isAfter(today);
            int color = due ? Ui.RED : paid ? Ui.GREEN : Ui.BLUE;
            int icon = paid ? R.drawable.ic_check : R.drawable.ic_clock;
            String status = charge.rent() == 0 ? "Rent unrecorded" : paid ? "Paid"
                    : charge.due().isBefore(today) ? "Overdue"
                    : due ? "Due today" : "Due " + date(charge.due().toString());
            String subtitle = location + "\n" + charge.month().format(MONTH) + " · " + status;
            if (charge.paid() > 0 && !paid) subtitle += "\n" + Ledger.money(charge.paid()) + " received";
            card(icon, color, due ? 0xfffce9e8 : paid ? Ui.SOFT : Ui.BLUE_SOFT, tenant, subtitle,
                    Ledger.money(paid ? charge.paid() : charge.balance()), color, () -> rentDetails(charge));
        }
        if (end < charges.size()) {
            TextView more = ui.button("Show more", false, () -> {
                body.removeViewAt(body.getChildCount() - 1);
                showCharges(charges, today, end);
            });
            body.addView(more);
        }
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
        if (charge.balance() > 0) builder.setPositiveButton("Record payment", (d, w) -> recordPayment(charge.property(),
                charge.unit(), charge.tenant(), charge.month(), charge.balance()));
        AlertDialog dialog = builder.create();
        if (tab == 2) form.button("Rent history", () -> {
            dialog.dismiss();
            openRentHistory(charge.property().optString("id"), charge.unit().optString("id"), charge.tenant().optString("id"));
        });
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
                button.setSelected(active);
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
        boolean electricity = history == History.ELECTRICITY;
        TextView button = callback == null ? null : ui.button(action, action.startsWith("Edit")
                ? R.drawable.ic_edit : R.drawable.ic_add, Color.WHITE, electricity ? Ui.BLUE : Ui.GREEN, callback);
        titleRow(title, subtitle, 27, button);
        ui.gap(body, 16);
    }

    private void titleRow(String title, String subtitle, int size, TextView action) {
        TextView text = ui.text(title, size, Ui.INK, true);
        LinearLayout copy = ui.vertical();
        copy.addView(text);
        if (!subtitle.isEmpty()) {
            ui.gap(copy, 4);
            copy.addView(ui.text(subtitle, 15, Ui.MUTED, false));
        }
        if (action == null) {
            body.addView(copy);
            return;
        }
        action.measure(0, 0);
        int available = ui.dp(getResources().getConfiguration().screenWidthDp - 48) - action.getMeasuredWidth();
        if (text.getPaint().measureText(title) > available && (size < 20 || available < ui.dp(160))) {
            body.addView(copy);
            ui.gap(body, 10);
            body.addView(action);
            return;
        }
        LinearLayout row = ui.horizontal();
        ui.weight(row, copy);
        ui.space(row, 10);
        row.addView(action);
        body.addView(row);
    }

    void section(String title, String link, Runnable callback) {
        ui.gap(body, 16);
        titleRow(title, "", 19, callback == null ? null : ui.button(link, false, callback));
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
            detail.setMaxWidth(ui.dp(getResources().getConfiguration().screenWidthDp * 0.38f));
            ui.space(header, 8);
            header.addView(detail);
        }
        if (onHeaderEdit != null) {
            ui.space(header, 6);
            View edit = ui.icon(R.drawable.ic_edit, accentColor, 19);
            edit.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
            edit.setContentDescription("Edit " + title);
            ui.click(edit, headerTint, 14, Color.TRANSPARENT, onHeaderEdit);
            header.addView(edit, new LinearLayout.LayoutParams(ui.dp(48), ui.dp(48)));
        }
        if (onCard != null) ui.click(header, Color.TRANSPARENT, 15, Color.TRANSPARENT, onCard);
        card.addView(header);
        if (!actions.isEmpty()) {
            View divider = new View(this);
            divider.setBackgroundColor(strokeColor);
            LinearLayout.LayoutParams lineParams = new LinearLayout.LayoutParams(-1, Math.max(1, ui.dp(0.8f)));
            lineParams.setMargins(ui.dp(14), 0, ui.dp(14), 0);
            card.addView(divider, lineParams);
            int columns = getResources().getConfiguration().fontScale > 1.3f || actions.size() == 4 ? 2 : 3;
            for (int index = 0; index < actions.size(); index += columns) {
                LinearLayout bar = ui.horizontal();
                bar.setPadding(ui.dp(10), ui.dp(8), ui.dp(10), index + columns >= actions.size() ? ui.dp(10) : 0);
                for (int i = index; i < Math.min(index + columns, actions.size()); i++) {
                    CardAction item = actions.get(i);
                    TextView button = ui.inlineButton(item.label(), item.foreground(), item.background(), item.action());
                    ui.equalTile(bar, button, 6);
                }
                card.addView(bar);
            }
        }
        body.addView(card);
        ui.gap(body, 9);
    }

    void card(int icon, String title, String subtitle, String right, Runnable callback, String action, Runnable onAction) {
        card(icon, Ui.GREEN, Ui.SOFT, title, subtitle, right, Ui.GREEN, callback, action, onAction);
    }

    void card(int icon, int iconColor, int iconBackground, String title, String subtitle, String right,
              int rightColor, Runnable callback) {
        card(ui.compact() ? 0 : icon, iconColor, iconBackground, title, subtitle, right, rightColor, callback, "", null);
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
        if ("›".equals(right)) {
            row.addView(ui.forward(Ui.MUTED));
        } else if (!right.isEmpty()) {
            TextView detail = ui.text(right, 15, rightColor, true);
            detail.setMaxWidth(ui.dp(getResources().getConfiguration().screenWidthDp * .36f));
            detail.setGravity(Gravity.END);
            detail.setPadding(ui.dp(10), 0, 0, 0);
            row.addView(detail);
        }
        if (callback == null) ui.fill(row, Ui.CARD, 15, Ui.LINE);
        else ui.click(row, Ui.CARD, 15, Ui.LINE, callback);
        if (onAction != null) {
            ui.space(row, 6);
            row.addView(ui.button(action, false, onAction));
        }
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
            TextView caption = label(label);
            EditText field = new EditText(MainActivity.this);
            field.setSingleLine(input != NOTES);
            field.setInputType(input);
            field.setImeOptions(field.getImeOptions() | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
            field.setText(initial);
            field.setTextColor(Ui.INK);
            field.setMinHeight(ui.dp(50));
            field.setPadding(ui.dp(13), ui.dp(10), ui.dp(13), ui.dp(10));
            var border = new android.graphics.drawable.StateListDrawable();
            border.addState(new int[]{android.R.attr.state_focused}, ui.shape(Ui.CARD, 12, Ui.GREEN));
            border.addState(new int[]{}, ui.shape(Ui.CARD, 12, 0xffb7cbc3));
            field.setBackground(border);
            field.setId(View.generateViewId());
            caption.setLabelFor(field.getId());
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
            TextView caption = label(label);
            Spinner spinner = new Spinner(MainActivity.this);
            ArrayAdapter<String> adapter = new ArrayAdapter<>(MainActivity.this, android.R.layout.simple_spinner_dropdown_item, values);
            spinner.setAdapter(adapter);
            int selected = adapter.getPosition(current);
            if (selected >= 0) spinner.setSelection(selected);
            spinner.setMinimumHeight(ui.dp(48));
            spinner.setId(View.generateViewId());
            caption.setLabelFor(spinner.getId());
            target.addView(spinner);
            ui.gap(target, 9);
            return spinner;
        }

        TextView label(String label) {
            TextView caption = ui.text(label, 14, Ui.MUTED, true);
            caption.setPadding(0, ui.dp(4), 0, ui.dp(6));
            target.addView(caption);
            return caption;
        }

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
            dialog.setOnShowListener(ignored -> {
                if (delete != null) dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setTextColor(Ui.RED);
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(button -> {
                    if (submit(submit)) dialog.dismiss();
                });
            });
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
