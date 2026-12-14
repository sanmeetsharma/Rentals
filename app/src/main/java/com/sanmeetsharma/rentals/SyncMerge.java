package com.sanmeetsharma.rentals;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class SyncMerge {
    private static final Set<String> PAYMENT_PLAN_FIELDS = Set.of("amount", "month", "applyFrom", "allocations", "basis");
    enum Preference { ASK, EARLIER, LATER }

    static final class Conflict extends Exception {
        Conflict(String message) { super(message); }
    }

    private SyncMerge() {}

    static JSONObject records(JSONObject local) throws JSONException {
        JSONObject records = new JSONObject(local.toString());
        records.remove("githubToken");
        records.remove(GoogleAccount.FIELD);
        records.remove("driveSync");
        records.remove("reminders");
        for (JSONObject property : Ledger.rows(records, "properties")) {
            for (JSONObject unit : Ledger.rows(property, "units")) unit.remove("electricityStatus");
        }
        return records;
    }

    static JSONObject merge(JSONObject base, JSONObject earlier, JSONObject later, Preference preference)
            throws Conflict, JSONException {
        JSONObject merged = (JSONObject) mergeValue(base, earlier, later, preference);
        validate(merged);
        return merged;
    }

    private static Object mergeValue(Object base, Object earlier, Object later, Preference preference)
            throws Conflict, JSONException {
        if (same(earlier, later)) return earlier;
        if (same(base, earlier)) return later;
        if (same(base, later)) return earlier;
        if (earlier instanceof JSONObject left && later instanceof JSONObject right
                && (base == null || base instanceof JSONObject)) {
            if ((left.has("blob") || right.has("blob")) && !left.optString("blob").equals(right.optString("blob"))) {
                return resolve(left, right, preference);
            }
            JSONObject original = base == null ? new JSONObject() : (JSONObject) base;
            JSONObject result = new JSONObject();
            JSONObject plan = left.has("allocations") || right.has("allocations")
                    ? mergePaymentPlan(original, left, right, preference) : null;
            Set<String> keys = new LinkedHashSet<>();
            original.keys().forEachRemaining(keys::add);
            left.keys().forEachRemaining(keys::add);
            right.keys().forEachRemaining(keys::add);
            for (String key : keys) {
                Object value = plan != null && PAYMENT_PLAN_FIELDS.contains(key) ? plan.opt(key)
                        : mergeValue(original.opt(key), left.opt(key), right.opt(key), preference);
                if ("rates".equals(key) && value instanceof JSONArray rates) {
                    value = resolveRates(original, left, right, rates, preference);
                }
                if (value != null) result.put(key, value);
            }
            return result;
        }
        if (earlier instanceof JSONArray left && later instanceof JSONArray right
                && (base == null || base instanceof JSONArray)) {
            Map<String, Object> original = index((JSONArray) base);
            Map<String, Object> one = index(left);
            Map<String, Object> two = index(right);
            if (original != null && one != null && two != null) {
                Set<String> ids = new LinkedHashSet<>(original.keySet());
                ids.addAll(one.keySet());
                ids.addAll(two.keySet());
                JSONArray result = new JSONArray();
                for (String id : ids) {
                    Object value = mergeValue(original.get(id), one.get(id), two.get(id), preference);
                    if (value != null) result.put(value);
                }
                return result;
            }
        }
        return resolve(earlier, later, preference);
    }

    private static Object resolve(Object earlier, Object later, Preference preference) throws Conflict {
        return switch (preference) {
            case ASK -> throw new Conflict("Two phones changed the same record. Open Settings to resolve the edits.");
            case EARLIER -> earlier;
            case LATER -> later;
        };
    }

    private static JSONObject mergePaymentPlan(JSONObject base, JSONObject earlier, JSONObject later,
                                               Preference preference) throws JSONException, Conflict {
        JSONObject original = paymentPlan(base);
        JSONObject one = paymentPlan(earlier);
        JSONObject two = paymentPlan(later);
        if (same(one, two) || same(original, two)) return one;
        if (same(original, one)) return two;
        return (JSONObject) resolve(one, two, preference);
    }

    private static JSONObject paymentPlan(JSONObject receipt) throws JSONException {
        JSONObject plan = new JSONObject();
        for (String field : PAYMENT_PLAN_FIELDS) plan.put(field, receipt.opt(field));
        return plan;
    }

    private static JSONArray resolveRates(JSONObject base, JSONObject earlier, JSONObject later, JSONArray merged,
                                          Preference preference) throws Conflict {
        Map<String, JSONObject> left = addedRates(base, earlier);
        Map<String, JSONObject> right = addedRates(base, later);
        Set<String> preferred = new LinkedHashSet<>();
        for (String month : left.keySet()) {
            JSONObject one = left.get(month);
            JSONObject two = right.get(month);
            if (two != null && one.optLong("amount") != two.optLong("amount")) {
                JSONObject chosen = (JSONObject) resolve(one, two, preference);
                preferred.add(chosen.optString("id"));
            }
        }
        if (preferred.isEmpty()) return merged;
        JSONArray result = new JSONArray();
        List<JSONObject> last = new ArrayList<>();
        for (int i = 0; i < merged.length(); i++) {
            JSONObject rate = merged.optJSONObject(i);
            if (preferred.contains(rate.optString("id"))) last.add(rate);
            else result.put(rate);
        }
        for (JSONObject rate : last) result.put(rate);
        return result;
    }

    private static Map<String, JSONObject> addedRates(JSONObject base, JSONObject branch) {
        Map<String, JSONObject> added = new LinkedHashMap<>();
        for (JSONObject rate : Ledger.rows(branch, "rates")) {
            if (Ledger.find(base, "rates", rate.optString("id")) == null) added.put(rate.optString("month"), rate);
        }
        return added;
    }

    private static Map<String, Object> index(JSONArray rows) {
        Map<String, Object> keyed = new LinkedHashMap<>();
        if (rows == null) return keyed;
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null || row.optString("id").isEmpty() || keyed.put(row.optString("id"), row) != null) return null;
        }
        return keyed;
    }

    static boolean same(Object one, Object two) {
        if (one == two) return true;
        if (one == null || two == null) return false;
        if (one instanceof JSONObject || one instanceof JSONArray || two instanceof JSONObject || two instanceof JSONArray) {
            return canonical(one).equals(canonical(two));
        }
        return one.equals(two);
    }

    static String fingerprint(JSONObject records) {
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256")
                    .digest(canonical(records).getBytes(StandardCharsets.UTF_8));
            return java.util.Base64.getEncoder().encodeToString(bytes);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static String canonical(Object value) {
        if (value == null || value == JSONObject.NULL) return "null";
        if (value instanceof JSONObject object) {
            StringBuilder result = new StringBuilder("{");
            List<String> keys = new ArrayList<>();
            object.keys().forEachRemaining(keys::add);
            keys.sort(String::compareTo);
            for (String key : keys) {
                if (result.length() > 1) result.append(',');
                result.append(JSONObject.quote(key)).append(':').append(canonical(object.opt(key)));
            }
            return result.append('}').toString();
        }
        if (value instanceof JSONArray array) {
            StringBuilder result = new StringBuilder("[");
            for (int i = 0; i < array.length(); i++) {
                if (i > 0) result.append(',');
                result.append(canonical(array.opt(i)));
            }
            return result.append(']').toString();
        }
        return value instanceof String string ? JSONObject.quote(string) : value.toString();
    }

    static void validate(JSONObject records) throws Conflict {
        if (records.optInt("schema") != 1 || records.optJSONArray("properties") == null) {
            throw new Conflict("This sync data needs a compatible version of Rentals.");
        }
        for (JSONObject property : Ledger.rows(records, "properties")) {
            for (JSONObject unit : Ledger.rows(property, "units")) {
                for (JSONObject tenant : Ledger.rows(unit, "tenants")) {
                    java.time.LocalDate first = java.time.LocalDate.parse(tenant.optString("start"));
                    String end = tenant.optString("end");
                    java.time.LocalDate last = end.isEmpty() ? null : java.time.LocalDate.parse(end);
                    try {
                        Ledger.validateTenancy(unit, tenant.optString("id"), first, last);
                        for (JSONObject payment : Ledger.rows(tenant, "payments")) {
                            for (JSONObject allocation : Ledger.allocations(payment)) {
                                java.time.YearMonth month = java.time.YearMonth.parse(allocation.optString("month"));
                                if (month.isBefore(java.time.YearMonth.from(first))
                                        || (last != null && month.isAfter(java.time.YearMonth.from(last)))) {
                                    throw new IllegalArgumentException();
                                }
                            }
                        }
                    } catch (IllegalArgumentException error) {
                        throw new Conflict("Sync found conflicting tenancy dates. Check the dates and rent payments on each phone, then sync again.");
                    }
                }
            }
        }
    }
}
