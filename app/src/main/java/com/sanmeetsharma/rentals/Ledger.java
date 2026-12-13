package com.sanmeetsharma.rentals;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.math.BigDecimal;
import java.text.NumberFormat;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

final class Ledger {
    static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");
    private static final Locale IN = Locale.forLanguageTag("en-IN");

    record Charge(JSONObject property, JSONObject unit, JSONObject tenant, YearMonth month, LocalDate due,
                  long rent, long paid) {
        long balance() { return Math.max(0, rent - paid); }
    }

    private Ledger() {}

    static LocalDate today() { return LocalDate.now(INDIA); }

    static List<JSONObject> rows(JSONObject owner, String name) {
        List<JSONObject> list = new ArrayList<>();
        if (owner == null) return list;
        JSONArray array = owner.optJSONArray(name);
        if (array != null) {
            for (int i = 0; i < array.length(); i++) {
                JSONObject object = array.optJSONObject(i);
                if (object != null) list.add(object);
            }
        }
        return list;
    }

    static JSONArray array(JSONObject owner, String name) throws JSONException {
        JSONArray array = owner.optJSONArray(name);
        if (array != null) return array;
        array = new JSONArray();
        owner.put(name, array);
        return array;
    }

    static JSONObject find(JSONObject owner, String name, String id) {
        for (JSONObject row : rows(owner, name)) {
            if (row.optString("id").equals(id)) return row;
        }
        return null;
    }

    static JSONObject require(JSONObject owner, String name, String id) {
        JSONObject row = find(owner, name, id);
        if (row == null) throw new IllegalArgumentException("This record no longer exists.");
        return row;
    }

    static JSONObject create(JSONObject owner, String name) throws JSONException {
        JSONObject entry = new JSONObject().put("id", Vault.id());
        array(owner, name).put(entry);
        return entry;
    }

    static void delete(JSONObject owner, String name, String id) throws JSONException {
        JSONArray array = array(owner, name);
        for (int i = 0; i < array.length(); i++) {
            if (id.equals(array.getJSONObject(i).optString("id"))) {
                array.remove(i);
                return;
            }
        }
    }

    static JSONObject current(JSONObject unit, LocalDate day) {
        for (JSONObject tenant : rows(unit, "tenants")) {
            LocalDate from = LocalDate.parse(tenant.optString("start"));
            String end = tenant.optString("end");
            if (!day.isBefore(from) && (end.isEmpty() || !day.isAfter(LocalDate.parse(end)))) return tenant;
        }
        return null;
    }

    static void validateTenancy(JSONObject unit, String ownId, LocalDate start, LocalDate end) {
        if (end != null && end.isBefore(start)) throw new IllegalArgumentException("End date must follow the start date.");
        for (JSONObject other : rows(unit, "tenants")) {
            if (other.optString("id").equals(ownId)) continue;
            LocalDate otherStart = LocalDate.parse(other.optString("start"));
            String endText = other.optString("end");
            LocalDate otherEnd = endText.isEmpty() ? LocalDate.MAX : LocalDate.parse(endText);
            if ((end == null || !end.isBefore(otherStart)) && !otherEnd.isBefore(start)) {
                throw new IllegalArgumentException("These dates overlap another tenancy in this rental.");
            }
        }
    }

    static Charge charge(JSONObject property, JSONObject unit, JSONObject tenant, YearMonth month) {
        return charge(property, unit, tenant, month, paidByMonth(tenant).getOrDefault(month.toString(), 0L));
    }

    private static Charge charge(JSONObject property, JSONObject unit, JSONObject tenant, YearMonth month, long paid) {
        LocalDate start = LocalDate.parse(tenant.optString("start"));
        String endText = tenant.optString("end");
        LocalDate end = endText.isEmpty() ? LocalDate.MAX : LocalDate.parse(endText);
        if (month.isBefore(YearMonth.from(start)) || month.isAfter(YearMonth.from(end))) return null;

        long rent = 0;
        YearMonth effective = null;
        for (JSONObject change : rows(tenant, "rates")) {
            YearMonth from = YearMonth.parse(change.optString("month"));
            if (!from.isAfter(month) && (effective == null || !from.isBefore(effective))) {
                rent = change.optLong("amount");
                effective = from;
            }
        }
        LocalDate due = month.atDay(Math.min(tenant.optInt("dueDay", 1), month.lengthOfMonth()));
        if (due.isBefore(start)) due = start;
        if (due.isAfter(end)) due = end;
        return new Charge(property, unit, tenant, month, due, rent, paid);
    }

    static List<JSONObject> allocations(JSONObject payment) {
        // The original format stored one payment directly against a month.
        return payment.has("month") ? List.of(payment) : rows(payment, "allocations");
    }

    private static Map<String, Long> paidByMonth(JSONObject tenant) {
        Map<String, Long> amounts = new HashMap<>();
        for (JSONObject payment : rows(tenant, "payments")) {
            for (JSONObject allocation : allocations(payment)) {
                amounts.merge(allocation.optString("month"), allocation.optLong("amount"), Long::sum);
            }
        }
        return amounts;
    }

    static long credit(JSONObject payment) {
        long remaining = payment.optLong("amount");
        for (JSONObject allocation : allocations(payment)) remaining -= allocation.optLong("amount");
        return Math.max(0, remaining);
    }

    static long outstanding(JSONObject tenant, LocalDate today) {
        Map<String, Long> amounts = paidByMonth(tenant);
        YearMonth last = YearMonth.from(today);
        long total = 0;
        for (YearMonth month = firstMonth(tenant); !month.isAfter(last); month = month.plusMonths(1)) {
            Charge charge = charge(null, null, tenant, month, amounts.getOrDefault(month.toString(), 0L));
            if (charge == null) break;
            if (!charge.due().isAfter(today)) total += charge.balance();
        }
        return total;
    }

    static JSONObject recordPayment(JSONObject tenant, LocalDate received, YearMonth startingMonth, long amount,
                                    String notes, LocalDate today) throws JSONException {
        if (received.isAfter(today)) throw new IllegalArgumentException("Payment date cannot be in the future.");
        if (amount <= 0) throw new IllegalArgumentException("Enter a positive payment amount.");
        YearMonth first = startingMonth == null ? firstMonth(tenant) : startingMonth;
        if (charge(null, null, tenant, first, 0) == null) {
            throw new IllegalArgumentException("Choose a starting month within the tenancy.");
        }
        Map<String, Long> amounts = paidByMonth(tenant);
        JSONArray allocations = new JSONArray();
        long remaining = amount;
        YearMonth last = YearMonth.of(2100, 12);
        for (YearMonth month = first; remaining > 0 && !month.isAfter(last); month = month.plusMonths(1)) {
            String key = month.toString();
            Charge charge = charge(null, null, tenant, month, amounts.getOrDefault(key, 0L));
            if (charge == null) break;
            long allocated = Math.min(remaining, charge.balance());
            if (allocated == 0) continue;
            allocations.put(new JSONObject().put("month", key).put("amount", allocated));
            remaining -= allocated;
        }
        return create(tenant, "payments").put("date", received.toString()).put("amount", amount)
                .put("notes", notes).put("allocations", allocations);
    }

    private static YearMonth firstMonth(JSONObject tenant) {
        return YearMonth.from(LocalDate.parse(tenant.optString("start")));
    }

    static List<Charge> charges(JSONObject state, LocalDate through) {
        List<Charge> charges = new ArrayList<>();
        YearMonth last = YearMonth.from(through);
        for (JSONObject property : rows(state, "properties")) {
            for (JSONObject unit : rows(property, "units")) {
                for (JSONObject tenant : rows(unit, "tenants")) {
                    Map<String, Long> amounts = paidByMonth(tenant);
                    YearMonth month = firstMonth(tenant);
                    String end = tenant.optString("end");
                    YearMonth until = end.isEmpty() ? last : YearMonth.parse(end.substring(0, 7));
                    if (until.isAfter(last)) until = last;
                    while (!month.isAfter(until)) {
                        charges.add(charge(property, unit, tenant, month, amounts.getOrDefault(month.toString(), 0L)));
                        month = month.plusMonths(1);
                    }
                }
            }
        }
        charges.sort(Comparator.comparing(Charge::due).reversed());
        return charges;
    }

    static long paise(String value) {
        try {
            long amount = new BigDecimal(value).movePointRight(2).longValueExact();
            if (amount >= 1 && amount <= 100_000_000_00L) return amount;
        } catch (ArithmeticException | NumberFormatException ignored) {
            // Present a consistent validation message.
        }
        throw new IllegalArgumentException("Enter a valid positive rupee amount with up to two decimals.");
    }

    static String money(long paise) {
        NumberFormat format = NumberFormat.getCurrencyInstance(IN);
        format.setMinimumFractionDigits(paise % 100 == 0 ? 0 : 2);
        return format.format(BigDecimal.valueOf(paise, 2));
    }

    static String amountInput(long paise) {
        return BigDecimal.valueOf(paise, 2).stripTrailingZeros().toPlainString();
    }
}
