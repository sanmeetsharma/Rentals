package com.sanmeetsharma.rentals;

import org.json.JSONObject;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.DateTimeParseException;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

import javax.net.ssl.HttpsURLConnection;

final class HpseblLatestBill {
    private static final int MAX_PAGE = 2 * 1024 * 1024;
    private static final String[] MONTH_FORMATS = {"uuuu-MM", "M/uuuu", "M-uuuu", "MMM uuuu", "MMMM uuuu", "MMM-uuuu", "MMM-uu"};
    private static final String[] DATE_FORMATS = {"uuuu-MM-dd", "d/M/uuuu", "d-M-uuuu", "d.MM.uuuu", "d MMM uuuu", "d-MMM-uuuu"};

    private HpseblLatestBill() {}

    static boolean validConsumer(String id) { return id.matches("[0-9]{12}"); }

    static JSONObject fetch(String consumer) throws Exception {
        if (!validConsumer(consumer)) throw new IOException("HPSEBL requires a 12-digit consumer ID.");
        HttpsURLConnection connection = (HttpsURLConnection) new URL(HpseblActivity.BILL_URL).openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(12_000);
        connection.setReadTimeout(15_000);
        connection.setUseCaches(false);
        connection.setRequestMethod("POST");
        connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
        connection.setRequestProperty("Accept", "text/html");
        connection.setDoOutput(true);
        byte[] form = ("conID=" + consumer + "&submit=Search").getBytes(StandardCharsets.US_ASCII);
        connection.setFixedLengthStreamingMode(form.length);
        try {
            try (var output = connection.getOutputStream()) {
                output.write(form);
            }
            if (connection.getResponseCode() != 200) throw new IOException("HPSEBL bill lookup failed.");
            try (InputStream input = connection.getInputStream()) {
                return parse(new String(Vault.limited(input, MAX_PAGE), StandardCharsets.UTF_8), consumer);
            }
        } finally {
            connection.disconnect();
        }
    }

    static JSONObject parse(String html, String consumer) throws Exception {
        Document doc = Jsoup.parse(html);
        Map<String, String> fields = new HashMap<>();
        for (Element row : doc.select("tr")) {
            var cells = row.select("> th, > td");
            for (int i = 0; i < cells.size(); i++) {
                String text = cells.get(i).text().trim();
                int colon = text.indexOf(':');
                String label = colon < 0 ? text : text.substring(0, colon);
                String value = colon < 0 ? "" : text.substring(colon + 1).trim();
                if (value.isEmpty() && i + 1 < cells.size()) {
                    value = cells.get(i + 1).text().trim().replaceFirst("^:\\s*", "");
                    if (value.isEmpty() && i + 2 < cells.size()) value = cells.get(i + 2).text().trim();
                }
                if (!value.isEmpty()) fields.putIfAbsent(label.toLowerCase(Locale.ROOT).trim(), value);
            }
        }
        Element accountField = doc.selectFirst("input#hcid, input[name=hcid]");
        Element invoiceField = doc.selectFirst("input#hbno, input[name=hbno]");
        Element consumerInput = doc.selectFirst("input#conID, input[name=conID]");
        String account = accountField == null ? first(fields, "consumer id", "consumer number", "consumer no.", "consumer no")
                : accountField.val().trim();
        String invoice = invoiceField == null ? first(fields, "bill number", "bill no.", "bill no", "invoice number", "invoice no.")
                : invoiceField.val().trim();
        String normalizedAccount = account.replaceAll("\\s+", "");
        String inputAccount = consumerInput == null ? "" : consumerInput.val().replaceAll("\\s+", "");
        if (!consumer.equals(normalizedAccount) || !invoice.matches("[A-Za-z0-9/._-]{1,80}")) {
            if ((!normalizedAccount.isEmpty() && !consumer.equals(normalizedAccount))
                    || (!inputAccount.isEmpty() && !consumer.equals(inputAccount))) {
                throw new IOException("HPSEBL did not return a verified statement for this consumer.");
            }
            String text = (doc.text() + " " + String.join(" ", doc.select("input").eachAttr("value")))
                    .replaceAll("\\s+", " ").trim().toLowerCase(Locale.ROOT);
            if (text.matches(".*\\bno\\s+outstanding\\s+amount\\b.*")) {
                return new JSONObject().put("consumer", consumer)
                        .put("checked", Instant.now().toString())
                        .put("status", "clear")
                        .put("message", "No outstanding amount");
            }
            throw new IOException("HPSEBL did not return a verified statement for this consumer.");
        }

        String billingPeriod = first(fields, "billing month", "bill month", "month of bill", "billing period", "bill period");
        YearMonth month = month(billingPeriod);
        if (month == null && billingPeriod.isEmpty()) {
            LocalDate issued = date(first(fields, "bill date", "bill issue date", "invoice date", "date of issue"));
            if (issued != null) month = YearMonth.from(issued);
        }
        LocalDate due = date(first(fields, "due date", "payment due date", "pay by date", "due date for payment"));
        Long amount = amount(first(fields, "bill amount", "total bill amount", "amount payable by due date",
                "amount payable on or before due date", "net amount payable", "amount payable", "total amount payable"));
        Long balance = amount(first(fields, "current outstanding balance", "current balance due", "outstanding amount",
                "outstanding balance", "current amount due", "balance due"));
        String status = switch (first(fields, "payment status", "bill payment status").toLowerCase(Locale.ROOT)) {
            case "paid", "fully paid", "payment received" -> "paid";
            case "unpaid", "payment due", "not paid" -> "unpaid";
            case "partial", "partially paid", "part paid" -> "partial";
            case "pending", "payment pending", "processing" -> "pending";
            default -> "";
        };
        JSONObject result = new JSONObject().put("consumer", consumer).put("invoice", invoice)
                .put("checked", Instant.now().toString()).put("status", status);
        if (month != null) result.put("month", month.toString());
        if (due != null) result.put("due", due.toString());
        if (amount != null && amount >= 0) result.put("amount", amount);
        if (balance != null) result.put("balance", balance);
        return result;
    }

    private static String first(Map<String, String> fields, String... labels) {
        for (String label : labels) {
            String value = fields.get(label);
            if (value != null) return value;
        }
        return "";
    }

    private static YearMonth month(String value) {
        for (String pattern : MONTH_FORMATS) {
            try {
                return YearMonth.parse(value, format(pattern));
            } catch (DateTimeParseException ignored) {}
        }
        return null;
    }

    private static LocalDate date(String value) {
        for (String pattern : DATE_FORMATS) {
            try {
                return LocalDate.parse(value, format(pattern));
            } catch (DateTimeParseException ignored) {}
        }
        return null;
    }

    private static DateTimeFormatter format(String pattern) {
        return new DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern(pattern).toFormatter(Locale.ENGLISH);
    }

    private static Long amount(String value) {
        String cleaned = value.replaceFirst("(?i)^\\s*(₹|INR|Rs\\.?)\\s*", "").replace(",", "").trim();
        if (!cleaned.matches("-?[0-9]{1,9}(\\.[0-9]{1,2})?")) return null;
        return new BigDecimal(cleaned).movePointRight(2).longValueExact();
    }
}
