package com.sanmeetsharma.rentals;

import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.pdf.PdfDocument;
import android.net.Uri;
import android.webkit.CookieManager;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.time.YearMonth;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;

import javax.net.ssl.HttpsURLConnection;

public final class HpseblActivity extends SecureActivity {
    static final String BILL_URL = "https://app.hpseb.in/BillViewApp/";
    static final String HISTORY_URL = "https://cportal.amihpseb.co.in/Forms/Pages/ConsumerLogin";
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    private WebView web;
    private String propertyId;
    private String unitId;
    private boolean saving;
    private boolean ready;

    @Override void contentUnlocked() {
        if (web != null) return;
        WebView.enableSlowWholeDocumentDraw();
        propertyId = getIntent().getStringExtra("property");
        unitId = getIntent().getStringExtra("unit");
        String consumer = getIntent().getStringExtra("consumer");
        if (consumer == null || !consumer.matches("[0-9]{1,24}")) {
            notice("Save a numeric consumer ID before looking up a bill.");
            finish();
            return;
        }

        LinearLayout root = ui.vertical();
        root.setBackgroundColor(Ui.BG);
        ui.inset(root);
        LinearLayout bar = ui.horizontal();
        bar.setPadding(ui.dp(12), ui.dp(6), ui.dp(12), ui.dp(6));
        bar.addView(ui.button("‹ Back", false, this::finish));
        var title = ui.text("HPSEBL bill", 19, Ui.INK, true);
        title.setPadding(ui.dp(13), 0, 0, 0);
        ui.weight(bar, title);
        root.addView(bar);

        web = new WebView(this);
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setAllowFileAccess(false);
        web.getSettings().setAllowContentAccess(false);
        web.getSettings().setDomStorageEnabled(false);
        web.getSettings().setCacheMode(WebSettings.LOAD_NO_CACHE);
        web.getSettings().setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, false);
        web.setSaveEnabled(false);
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                if (request.isForMainFrame()) ready = false;
                return !official(request.getUrl());
            }

            @Override public void onPageFinished(WebView view, String url) {
                ready = official(Uri.parse(url));
            }
        });
        web.setDownloadListener((address, agent, disposition, mime, size) -> {
            if (!official(Uri.parse(address)) || size > Vault.MAX_FILE) {
                notice("This download cannot be saved in Rentals.");
                return;
            }
            String cookies = CookieManager.getInstance().getCookie(address);
            afterUnlock(() -> saveDialog(() -> download(address, cookies)));
        });
        root.addView(web, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
        LinearLayout bottom = ui.vertical();
        bottom.setPadding(ui.dp(12), ui.dp(9), ui.dp(12), ui.dp(9));
        bottom.addView(ui.button("Save displayed bill as PDF", true, () -> {
            if (saving) return;
            if (!ready || web.getContentHeight() <= 0) {
                notice("Wait for the bill page to load.");
                return;
            }
            saveDialog(null, true);
        }));
        root.addView(bottom);
        showPrivateContent(root);
        web.postUrl(BILL_URL, ("conID=" + consumer + "&submit=Search").getBytes(StandardCharsets.US_ASCII));
    }

    private interface Source { byte[] read() throws Exception; }

    private void saveDialog(Source source) { saveDialog(source, false); }

    private void saveDialog(Source source, boolean page) {
        if (saving) return;
        EditText month = new EditText(this);
        month.setSingleLine(true);
        month.setHint("YYYY-MM");
        month.setText(YearMonth.from(Ledger.today()).toString());
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("Save electricity bill")
                .setMessage(page ? "Check that the page shows your bill and enter its billing month." : "Enter the billing month.")
                .setView(month).setNegativeButton("Cancel", null).setPositiveButton("Save", null).create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(button -> {
            final YearMonth billMonth;
            try {
                billMonth = YearMonth.parse(month.getText().toString().trim());
                if (billMonth.getYear() < 1900 || billMonth.getYear() > 2100) throw new IllegalArgumentException();
            } catch (RuntimeException error) {
                month.setError("Enter a month such as 2026-12.");
                return;
            }
            Source selected = source;
            if (page) {
                try {
                    byte[] pdf = pagePdf();
                    selected = () -> pdf;
                } catch (Exception error) {
                    notice("Could not capture the page. Try downloading the bill and importing it.");
                    return;
                }
            }
            dialog.dismiss();
            save(billMonth, selected);
        }));
        showPrivateDialog(dialog);
    }

    private void save(YearMonth month, Source source) {
        saving = true;
        IO.submit(() -> {
            boolean ok = false;
            try {
                byte[] pdf = source.read();
                if (pdf.length < 5 || !new String(pdf, 0, 5, StandardCharsets.US_ASCII).equals("%PDF-")) {
                    throw new IOException("Download did not return a PDF.");
                }
                Vault.open(this).attach("HPSEBL " + month + ".pdf", "application/pdf", new ByteArrayInputStream(pdf),
                        (state, doc) -> {
                            JSONObject unit = Ledger.require(Ledger.require(state, "properties", propertyId), "units", unitId);
                            String consumer = getIntent().getStringExtra("consumer");
                            JSONObject bill = Electricity.matchingBill(unit, consumer, month.toString(), "");
                            if (bill == null) {
                                bill = Ledger.create(unit, "bills").put("month", month.toString()).put("consumer", consumer);
                            }
                            if (bill.has("doc")) throw new IOException("This bill already has a file.");
                            bill.put("doc", doc);
                        });
                ok = true;
            } catch (Exception ignored) {
                // Sensitive portal responses are not logged.
            }
            boolean saved = ok;
            runOnUiThread(() -> {
                saving = false;
                if (!isFinishing()) {
                    notice(saved ? "Bill saved to the encrypted vault." : "Could not save the bill.");
                    if (saved) setResult(RESULT_OK);
                }
            });
        });
    }

    private byte[] pagePdf() throws IOException {
        int width = web.getWidth();
        if (width == 0) throw new IOException();
        float density = getResources().getDisplayMetrics().density;
        int height = Math.max(web.getHeight(), (int) Math.ceil(web.getContentHeight() * density));
        float scale = 595f / width;
        int pages = (int) Math.ceil(height * scale / 842f);
        if (pages > 20) throw new IOException();
        PdfDocument pdf = new PdfDocument();
        try (ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            for (int i = 0; i < pages; i++) {
                PdfDocument.Page sheet = pdf.startPage(new PdfDocument.PageInfo.Builder(595, 842, i + 1).create());
                sheet.getCanvas().translate(0, -842f * i);
                sheet.getCanvas().scale(scale, scale);
                web.draw(sheet.getCanvas());
                pdf.finishPage(sheet);
            }
            pdf.writeTo(output);
            return output.toByteArray();
        } finally {
            pdf.close();
        }
    }

    private static byte[] download(String uri, String cookies) throws Exception {
        HttpsURLConnection connection = (HttpsURLConnection) new URL(uri).openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(15_000);
        connection.setReadTimeout(20_000);
        if (cookies != null) connection.setRequestProperty("Cookie", cookies);
        try (InputStream stream = connection.getInputStream()) {
            if (connection.getResponseCode() != 200) throw new IOException();
            return Vault.limited(stream, Vault.MAX_FILE);
        } finally {
            connection.disconnect();
        }
    }

    private static boolean official(Uri uri) {
        return "https".equals(uri.getScheme()) && "app.hpseb.in".equals(uri.getHost())
                && (uri.getPort() == -1 || uri.getPort() == 443);
    }

    private void notice(String message) { Toast.makeText(this, message, Toast.LENGTH_LONG).show(); }

    @Override protected void onDestroy() {
        if (web != null) {
            web.stopLoading();
            web.clearHistory();
            web.clearCache(true);
            CookieManager.getInstance().removeAllCookies(null);
            web.destroy();
        }
        super.onDestroy();
    }
}
