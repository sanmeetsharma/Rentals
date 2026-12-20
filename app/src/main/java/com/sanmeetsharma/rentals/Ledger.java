package com.sanmeetsharma.rentals;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.math.BigDecimal;
import java.text.NumberFormat;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

final class Ledger {
    static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");
    private static final Locale IN = Locale.forLanguageTag("en-IN");
    private static final DateTimeFormatter MONTH_LABEL = DateTimeFormatter.ofPattern("MMMM uuuu", Locale.ENGLISH);
    private static final DateTimeFormatter DATE_LABEL = DateTimeFormatter.ofPattern("d MMM uuuu", Locale.ENGLISH);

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

    static JSONObject nextTenant(JSONObject unit, LocalDate day) {
        return rows(unit, "tenants").stream()
                .filter(tenant -> LocalDate.parse(tenant.optString("start")).isAfter(day))
                .min(Comparator.comparing(tenant -> tenant.optString("start")))
                .orElse(null);
    }

    static JSONObject displayedTenant(JSONObject unit, LocalDate day) {
        JSONObject active = current(unit, day);
        return active == null ? nextTenant(unit, day) : active;
    }

    static LocalDate dateWithinTenancy(JSONObject tenant, LocalDate day) {
        LocalDate start = LocalDate.parse(tenant.optString("start"));
        if (day.isBefore(start)) return start;
        String end = tenant.optString("end");
        if (!end.isEmpty()) {
            LocalDate finish = LocalDate.parse(end);
            if (day.isAfter(finish)) return finish;
        }
        return day;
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

    enum CollectionCycle {
        DUE("Due basis"), ADVANCE("Advance");

        final String label;

        CollectionCycle(String label) { this.label = label; }

        static CollectionCycle of(JSONObject tenant) {
            return "ADVANCE".equals(tenant.optString("cycle")) ? ADVANCE : DUE;
        }

        static CollectionCycle fromLabel(String label) {
            return ADVANCE.label.equals(label) ? ADVANCE : DUE;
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

        long rent = rentForMonth(rows(tenant, "rates"), month);
        YearMonth dueMonth = switch (CollectionCycle.of(tenant)) {
            case ADVANCE -> month.minusMonths(1);
            case DUE -> month.plusMonths(1);
        };
        LocalDate due = dueMonth.atDay(Math.min(tenant.optInt("dueDay", 1), dueMonth.lengthOfMonth()));
        if (due.isBefore(start)) due = start;
        if (due.isAfter(end)) due = end;
        return new Charge(property, unit, tenant, month, due, rent, paid);
    }

    static List<JSONObject> allocations(JSONObject payment) {
        // The original format stored one payment directly against a month.
        return payment.has("month") ? List.of(payment) : rows(payment, "allocations");
    }

    private static Map<String, Long> paidByMonth(JSONObject tenant) {
        return paidByMonth(tenant, null);
    }

    private static Map<String, Long> paidByMonth(JSONObject tenant, JSONObject excluded) {
        Map<String, Long> amounts = new HashMap<>();
        for (JSONObject payment : rows(tenant, "payments")) {
            if (payment == excluded) continue;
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
        YearMonth last = YearMonth.from(today).plusMonths(CollectionCycle.of(tenant) == CollectionCycle.ADVANCE ? 1 : 0);
        long total = 0;
        for (YearMonth month = firstMonth(tenant); !month.isAfter(last); month = month.plusMonths(1)) {
            Charge charge = charge(null, null, tenant, month, amounts.getOrDefault(month.toString(), 0L));
            if (charge == null) break;
            if (!charge.due().isAfter(today)) total += charge.balance();
        }
        return total;
    }

    static long advanceReceived(JSONObject tenant, LocalDate today) {
        YearMonth thisMonth = YearMonth.from(today);
        long total = 0;
        for (JSONObject receipt : rows(tenant, "payments")) {
            for (JSONObject allocation : allocations(receipt)) {
                YearMonth month = YearMonth.parse(allocation.optString("month"));
                if (month.isAfter(thisMonth)) total += allocation.optLong("amount");
            }
        }
        return total;
    }

    static Charge nextUnpaid(JSONObject property, JSONObject unit, JSONObject tenant, YearMonth through) {
        Map<String, Long> amounts = paidByMonth(tenant);
        for (YearMonth month = firstMonth(tenant); !month.isAfter(through); month = month.plusMonths(1)) {
            Charge charge = charge(property, unit, tenant, month, amounts.getOrDefault(month.toString(), 0L));
            if (charge == null) break;
            if (charge.rent() > 0 && charge.balance() > 0) return charge;
        }
        return null;
    }

    enum PaymentBasis {
        DUE("Due basis"), ADVANCE("Advance"), LEGACY("Automatic (existing)");

        final String label;

        PaymentBasis(String label) { this.label = label; }

        static PaymentBasis of(JSONObject receipt) {
            return switch (receipt.optString("basis")) {
                case "DUE" -> DUE;
                case "ADVANCE" -> ADVANCE;
                default -> LEGACY;
            };
        }
    }

    static JSONObject recordPayment(JSONObject tenant, LocalDate received, YearMonth startingMonth, long amount,
                                    String notes, LocalDate today) throws JSONException {
        return recordPayment(tenant, received, startingMonth, amount, notes, today, PaymentBasis.LEGACY);
    }

    static JSONObject recordPayment(JSONObject tenant, LocalDate received, YearMonth startingMonth, long amount,
                                    String notes, LocalDate today, PaymentBasis basis) throws JSONException {
        return savePayment(tenant, null, received, startingMonth, amount, notes, today, basis);
    }

    static YearMonth paymentStartingMonth(JSONObject payment) {
        String start = payment.optString("applyFrom", payment.optString("month"));
        if (!payment.has("applyFrom") && start.isEmpty()) {
            List<JSONObject> covered = allocations(payment);
            if (!covered.isEmpty()) start = covered.get(0).optString("month");
        }
        return start.isEmpty() ? null : YearMonth.parse(start);
    }

    static void editPayment(JSONObject tenant, JSONObject payment, LocalDate received, YearMonth startingMonth,
                            long amount, String notes, LocalDate today) throws JSONException {
        editPayment(tenant, payment, received, startingMonth, amount, notes, today, PaymentBasis.of(payment));
    }

    static void editPayment(JSONObject tenant, JSONObject payment, LocalDate received, YearMonth startingMonth,
                            long amount, String notes, LocalDate today, PaymentBasis basis) throws JSONException {
        savePayment(tenant, payment, received, startingMonth, amount, notes, today, basis);
    }

    private static JSONObject savePayment(JSONObject tenant, JSONObject payment, LocalDate received,
                                          YearMonth startingMonth, long amount, String notes, LocalDate today,
                                          PaymentBasis basis)
            throws JSONException {
        if (received.isAfter(today)) throw new IllegalArgumentException("Payment date cannot be in the future.");
        if (amount <= 0) throw new IllegalArgumentException("Enter a positive payment amount.");
        if (payment != null && payment.optLong("amount") == amount && PaymentBasis.of(payment) == basis
                && (basis == PaymentBasis.LEGACY || received.toString().equals(payment.optString("date")))
                && Objects.equals(paymentStartingMonth(payment), startingMonth)) {
            return payment.put("date", received.toString()).put("notes", notes);
        }
        YearMonth first = startingMonth == null ? firstMonth(tenant) : startingMonth;
        Charge startCharge = charge(null, null, tenant, first, 0);
        if (startCharge == null) {
            throw new IllegalArgumentException("Choose a starting month within the tenancy.");
        }
        YearMonth receivedMonth = YearMonth.from(received);
        if (startingMonth != null) {
            boolean dueAfterReceived = startCharge.due().isAfter(received);
            if (basis == PaymentBasis.DUE && dueAfterReceived) {
                throw new IllegalArgumentException(first.format(MONTH_LABEL) + " is not due on "
                        + received.format(DATE_LABEL) + ". Choose Advance instead.");
            }
            if (basis == PaymentBasis.ADVANCE && !dueAfterReceived) {
                throw new IllegalArgumentException(first.format(MONTH_LABEL) + " is already due on "
                        + received.format(DATE_LABEL) + ". Choose Due basis instead.");
            }
        } else if (basis == PaymentBasis.ADVANCE && first.isBefore(receivedMonth.minusMonths(1))) {
            // Last month's rent can still be upcoming on a due-basis tenancy.
            first = receivedMonth.minusMonths(1);
        }
        Map<String, Long> amounts = paidByMonth(tenant, payment);
        if (startingMonth != null) {
            Charge chosen = charge(null, null, tenant, first, amounts.getOrDefault(first.toString(), 0L));
            if (chosen.balance() == 0) {
                if (chosen.rent() == 0) {
                    throw new IllegalArgumentException("Record the monthly rent for " + first.format(MONTH_LABEL)
                            + " before applying a payment to it.");
                }
                throw new IllegalArgumentException(first.format(MONTH_LABEL)
                        + " is already paid. Edit the existing payment or choose another month.");
            }
        }
        JSONArray allocations = new JSONArray();
        long remaining = amount;
        YearMonth last = basis == PaymentBasis.DUE ? receivedMonth.plusMonths(1) : YearMonth.of(2100, 12);
        for (YearMonth month = first; remaining > 0 && !month.isAfter(last); month = month.plusMonths(1)) {
            String key = month.toString();
            Charge charge = charge(null, null, tenant, month, amounts.getOrDefault(key, 0L));
            if (charge == null) break;
            boolean advance = charge.due().isAfter(received);
            if (basis == PaymentBasis.DUE && advance) break;
            if (basis == PaymentBasis.ADVANCE && !advance) continue;
            long allocated = Math.min(remaining, charge.balance());
            if (allocated == 0) continue;
            allocations.put(new JSONObject().put("month", key).put("amount", allocated));
            remaining -= allocated;
        }
        if (allocations.length() == 0) {
            if (basis == PaymentBasis.DUE) {
                throw new IllegalArgumentException("No rent is due on " + received.format(DATE_LABEL)
                        + ". Choose Advance for upcoming rent.");
            }
            if (basis == PaymentBasis.ADVANCE) {
                throw new IllegalArgumentException("No unpaid advance month is left in this tenancy.");
            }
        }
        JSONObject receipt = payment == null ? create(tenant, "payments") : payment;
        receipt.remove("month");
        if (basis == PaymentBasis.LEGACY) receipt.remove("basis");
        else receipt.put("basis", basis.name());
        return receipt.put("date", received.toString()).put("amount", amount).put("notes", notes)
                .put("applyFrom", startingMonth == null ? "" : startingMonth.toString()).put("allocations", allocations);
    }

    static void changeRate(JSONObject tenant, JSONObject existing, YearMonth effective, long amount, LocalDate recorded)
            throws JSONException {
        List<JSONObject> previous = rows(tenant, "rates");
        List<JSONObject> updated = new ArrayList<>(previous);
        int index = existing == null ? updated.size() : updated.indexOf(existing);
        if (index < 0) throw new IllegalArgumentException("This rent change no longer exists.");
        if (effective == null) {
            updated.remove(index);
        } else {
            if (charge(null, null, tenant, effective, 0) == null) {
                throw new IllegalArgumentException("Choose a month within the tenancy.");
            }
            if (amount <= 0) throw new IllegalArgumentException("Enter a positive rent amount.");
            JSONObject rate = existing == null
                    ? new JSONObject().put("id", Vault.id()).put("recorded", recorded.toString())
                    : new JSONObject(existing.toString());
            rate.put("month", effective.toString()).put("amount", amount);
            if (existing == null) updated.add(rate);
            else updated.set(index, rate);
        }
        for (Map.Entry<String, Long> payment : paidByMonth(tenant).entrySet()) {
            YearMonth month = YearMonth.parse(payment.getKey());
            long after = rentForMonth(updated, month);
            if (after < payment.getValue() && after < rentForMonth(previous, month)) {
                throw new IllegalArgumentException("Adjust the recorded rent payments for " + month + " before reducing its rent.");
            }
        }
        tenant.put("rates", new JSONArray(updated));
    }

    static JSONObject rentRate(JSONObject tenant, YearMonth month) {
        return rentRate(rows(tenant, "rates"), month);
    }

    private static long rentForMonth(List<JSONObject> rates, YearMonth month) {
        JSONObject rate = rentRate(rates, month);
        return rate == null ? 0 : rate.optLong("amount");
    }

    private static JSONObject rentRate(List<JSONObject> rates, YearMonth month) {
        JSONObject selected = null;
        YearMonth effective = null;
        for (JSONObject change : rates) {
            YearMonth from = YearMonth.parse(change.optString("month"));
            if (!from.isAfter(month) && (effective == null || !from.isBefore(effective))) {
                selected = change;
                effective = from;
            }
        }
        return selected;
    }

    private static YearMonth firstMonth(JSONObject tenant) {
        return YearMonth.from(LocalDate.parse(tenant.optString("start")));
    }

    static List<Charge> charges(JSONObject state, LocalDate through) {
        return charges(state, through, false);
    }

    static List<Charge> ledgerEntries(JSONObject state, LocalDate today) {
        LocalDate horizon = today.plusDays(30);
        List<Charge> entries = charges(state, horizon, true);
        entries.removeIf(charge -> charge.paid() == 0 && charge.due().isAfter(horizon)
                && charge.month().isAfter(YearMonth.from(today)));
        return entries;
    }

    private static List<Charge> charges(JSONObject state, LocalDate through, boolean includeFutureReceipts) {
        List<Charge> charges = new ArrayList<>();
        YearMonth baseLast = YearMonth.from(through);
        for (JSONObject property : rows(state, "properties")) {
            for (JSONObject unit : rows(property, "units")) {
                for (JSONObject tenant : rows(unit, "tenants")) {
                    Map<String, Long> amounts = paidByMonth(tenant);
                    YearMonth month = firstMonth(tenant);
                    YearMonth last = baseLast.plusMonths(CollectionCycle.of(tenant) == CollectionCycle.ADVANCE ? 1 : 0);
                    String end = tenant.optString("end");
                    YearMonth until = end.isEmpty() ? last : YearMonth.parse(end.substring(0, 7));
                    if (until.isAfter(last)) until = last;
                    while (!month.isAfter(until)) {
                        charges.add(charge(property, unit, tenant, month, amounts.getOrDefault(month.toString(), 0L)));
                        month = month.plusMonths(1);
                    }
                    if (includeFutureReceipts) {
                        for (Map.Entry<String, Long> payment : amounts.entrySet()) {
                            YearMonth covered = YearMonth.parse(payment.getKey());
                            if (!covered.isAfter(until)) continue;
                            Charge paid = charge(property, unit, tenant, covered, payment.getValue());
                            if (paid != null) charges.add(paid);
                        }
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
