package com.sanmeetsharma.rentals;

import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.widget.ArrayAdapter;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;

import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

final class CalendarField {
    private static final LocalDate MIN = LocalDate.of(1900, 1, 1);
    static final LocalDate MAX = LocalDate.of(2100, 12, 31);
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMM uuuu", Locale.ENGLISH);
    private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("MMMM uuuu", Locale.ENGLISH);
    private static final DateTimeFormatter SHORT_MONTH = DateTimeFormatter.ofPattern("MMM", Locale.ENGLISH);

    private final SecureActivity app;
    private final String label;
    private final boolean monthOnly;
    private final boolean optional;
    private final LocalDate latest;
    private final TextView button;
    private LocalDate selected;
    private Runnable changed;

    CalendarField(SecureActivity app, String label, LocalDate selected, boolean monthOnly, boolean optional, LocalDate latest) {
        this.app = app;
        this.label = label;
        this.monthOnly = monthOnly;
        this.optional = optional;
        this.latest = latest;
        button = app.ui.button("", R.drawable.ic_calendar, Ui.GREEN, Ui.SOFT,
                monthOnly ? this::chooseMonth : this::chooseDate);
        button.setGravity(android.view.Gravity.START | android.view.Gravity.CENTER_VERTICAL);
        select(selected);
    }

    TextView view() { return button; }
    LocalDate date() { return selected; }
    YearMonth month() { return selected == null ? null : YearMonth.from(selected); }
    void onChange(Runnable callback) { changed = callback; }

    private void select(LocalDate value) {
        selected = value;
        String text = value == null ? (monthOnly ? "Select month" : "Select date")
                : value.format(monthOnly ? MONTH : DAY);
        button.setText(text);
        button.setContentDescription(label + ", " + text);
        if (changed != null) changed.run();
    }

    private LocalDate initial() {
        LocalDate value = selected == null ? Ledger.today() : selected;
        if (value.isBefore(MIN)) return MIN;
        return value.isAfter(latest) ? latest : value;
    }

    private void chooseDate() {
        LocalDate current = initial();
        DatePickerDialog dialog = new DatePickerDialog(app,
                (picker, year, month, day) -> select(LocalDate.of(year, month + 1, day)),
                current.getYear(), current.getMonthValue() - 1, current.getDayOfMonth());
        ZoneId zone = ZoneId.systemDefault();
        dialog.getDatePicker().setMinDate(MIN.atStartOfDay(zone).toInstant().toEpochMilli());
        dialog.getDatePicker().setMaxDate(latest.atStartOfDay(zone).toInstant().toEpochMilli());
        if (optional) dialog.setButton(AlertDialog.BUTTON_NEUTRAL, "Clear", (d, w) -> select(null));
        app.showPrivateDialog(dialog);
    }

    private void chooseMonth() {
        LinearLayout content = app.ui.vertical();
        content.setPadding(app.ui.dp(18), app.ui.dp(8), app.ui.dp(18), app.ui.dp(8));
        Spinner year = new Spinner(app);
        Integer[] years = new Integer[latest.getYear() - MIN.getYear() + 1];
        for (int i = 0; i < years.length; i++) years[i] = MIN.getYear() + i;
        year.setAdapter(new ArrayAdapter<>(app, android.R.layout.simple_spinner_dropdown_item, years));
        year.setSelection(initial().getYear() - MIN.getYear());
        year.setContentDescription("Year");
        year.setMinimumHeight(app.ui.dp(48));
        content.addView(year);
        ScrollView scroll = new ScrollView(app);
        scroll.addView(content);
        AlertDialog.Builder builder = new AlertDialog.Builder(app).setTitle(label).setView(scroll)
                .setNegativeButton("Cancel", null);
        if (optional) builder.setNeutralButton("Clear", (d, w) -> select(null));
        AlertDialog dialog = builder.create();

        for (int row = 0; row < 4; row++) {
            LinearLayout line = app.ui.horizontal();
            for (int col = 1; col <= 3; col++) {
                int month = row * 3 + col;
                TextView item = app.ui.button(SHORT_MONTH.format(LocalDate.of(2000, month, 1)), false, () -> {
                    LocalDate chosen = LocalDate.of((Integer) year.getSelectedItem(), month, 1);
                    if (!chosen.isAfter(latest)) {
                        select(chosen);
                        dialog.dismiss();
                    }
                });
                LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -2, 1);
                params.setMargins(app.ui.dp(3), app.ui.dp(3), app.ui.dp(3), app.ui.dp(3));
                line.addView(item, params);
            }
            content.addView(line);
        }
        app.showPrivateDialog(dialog);
    }
}
