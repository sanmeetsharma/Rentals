package com.sanmeetsharma.rentals;

import static com.sanmeetsharma.rentals.MainActivity.*;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.pdf.PdfRenderer;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.ParcelFileDescriptor;
import android.os.ProxyFileDescriptorCallback;
import android.os.SystemClock;
import android.os.storage.StorageManager;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.text.InputType;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

final class Library {
    private static final int ATTACH = 311;
    private static final int BACKUP = 312;
    private static final int RESTORE = 313;
    private static final int SECRET = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD;
    private static final long UPDATE_CHECK_INTERVAL_MS = 60_000L;
    private static final ExecutorService UPDATE_IO = Executors.newSingleThreadExecutor();

    private static long lastUpdateCheckElapsed = -1L;
    private static boolean checkingUpdate;
    private static boolean downloadingUpdate;
    private static boolean updateDialogVisible;
    private static Updates.Release availableRelease;
    private static String dismissedVersion = "";
    private static String updateNote = "Checks automatically on launch";

    private final MainActivity app;

    private AttachmentTarget destination;
    private String replacingBlob = "";
    private File install;

    Library(MainActivity app, Bundle saved) {
        this.app = app;
        if (saved == null) return;
        String kind = saved.getString("attachKind", "");
        if (!kind.isEmpty()) {
            destination = new AttachmentTarget(kind, saved.getString("attachProperty", ""), saved.getString("attachUnit", ""),
                    saved.getString("attachTenant", ""), saved.getString("attachBill", ""), saved.getString("attachPayment", ""));
        }
        replacingBlob = saved.getString("attachReplacement", "");
        if (saved.getBoolean("install")) install = new File(app.getCacheDir(), "updates/Rentals.apk");
    }

    void saveState(Bundle out) {
        if (destination != null) {
            out.putString("attachKind", destination.kind());
            out.putString("attachProperty", destination.property());
            out.putString("attachUnit", destination.unit());
            out.putString("attachTenant", destination.tenant());
            out.putString("attachBill", destination.bill());
            out.putString("attachPayment", destination.payment());
        }
        out.putString("attachReplacement", replacingBlob);
        out.putBoolean("install", install != null);
    }

    void settings() {
        app.heading("Settings", "");
        app.driveSync().settings();
        app.section("Backups", "", null);
        app.card("Export backup", "Choose Google Drive or another location", "›", this::backupPicker);
        app.card("Restore backup", "Open a saved Rentals backup", "›", this::restorePicker);
        app.section("Rent reminders", "", null);
        boolean enabled = app.state.optBoolean("reminders");
        boolean notifications = Build.VERSION.SDK_INT < 33
                || app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED;
        app.card("Landlord notifications", enabled && !notifications ? "Enabled in Rentals · Android permission needed"
                : enabled ? "On · upcoming and overdue rent" : "Off", "›", () -> reminders(enabled));
        app.card("Tenant reminders", "Open a prefilled SMS or WhatsApp message from an unpaid rent entry.", "", null);

        app.section("App updates", "", null);
        Updates.Release available = availableUpdate();
        if (available != null) {
            app.card("Update available · " + available.version(),
                    "Installed version " + BuildConfig.VERSION_NAME + " · Tap to download and install",
                    "›", () -> promptUpdate(available));
        } else {
            app.card("Version " + BuildConfig.VERSION_NAME, updateNote, "", null,
                    checkingUpdate ? "" : "Check now", checkingUpdate ? null : this::checkNow);
        }
    }

    private void reminders(boolean enabled) {
        app.showPrivateDialog(new AlertDialog.Builder(app).setTitle("Landlord rent notifications")
                .setMessage("Rentals checks for balances due within three days and for overdue rent. Android may delay background checks.")
                .setNegativeButton("Cancel", null)
                .setNeutralButton("Turn off", (d, w) -> remindersToggle(false))
                .setPositiveButton(enabled ? "Allow notifications" : "Turn on", (d, w) -> remindersToggle(true)));
    }

    private void remindersToggle(boolean enabled) {
        try {
            app.mutate(state -> state.put("reminders", enabled));
            if (enabled && Build.VERSION.SDK_INT >= 33
                    && app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                app.requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQUEST_NOTIFICATIONS);
            }
        } catch (Exception error) {
            app.notice("Could not change reminder settings.");
        }
    }

    Updates.Release availableUpdate() {
        return availableRelease != null && Updates.isNewerVersion(availableRelease.version(), BuildConfig.VERSION_NAME)
                ? availableRelease : null;
    }

    private void checkNow() {
        if (checkingUpdate || downloadingUpdate) return;
        lastUpdateCheckElapsed = -1;
        autoCheckUpdate();
        app.refresh();
    }

    void autoCheckUpdate() {
        long now = SystemClock.elapsedRealtime();
        if (checkingUpdate || downloadingUpdate) return;
        Updates.Release pending = availableUpdate();
        if (lastUpdateCheckElapsed >= 0 && now - lastUpdateCheckElapsed < UPDATE_CHECK_INTERVAL_MS) {
            if (pending != null && !pending.version().equals(dismissedVersion) && !updateDialogVisible) {
                promptUpdate(pending);
            }
            return;
        }
        lastUpdateCheckElapsed = now;
        checkingUpdate = true;
        updateNote = "Checking for updates…";
        SharedPreferences prefs = app.getSharedPreferences("updates", Context.MODE_PRIVATE);
        String cachedEtag = prefs.getString("etag", "");
        String cachedTag = prefs.getString("tag", "");
        long cachedId = prefs.getLong("assetId", 0);
        String cachedDigest = prefs.getString("digest", "");
        long cachedSize = prefs.getLong("size", 0);
        String cachedUrl = prefs.getString("downloadUrl", "");
        String ifNoneMatch = (!cachedTag.isEmpty() && !cachedDigest.isEmpty() && cachedSize > 0) ? cachedEtag : "";

        UPDATE_IO.submit(() -> {
            try {
                Updates.CheckResult result = Updates.checkLatest(ifNoneMatch);
                Updates.Release candidate;
                if (result.modified()) {
                    candidate = result.release();
                    prefs.edit()
                            .putString("etag", result.etag())
                            .putString("tag", candidate.version())
                            .putLong("assetId", candidate.id())
                            .putString("digest", candidate.digest())
                            .putLong("size", candidate.size())
                            .putString("downloadUrl", candidate.downloadUrl())
                            .apply();
                } else {
                    candidate = new Updates.Release(cachedId, cachedTag, cachedDigest, cachedSize, cachedUrl);
                }
                app.runOnUiThread(() -> {
                    checkingUpdate = false;
                    if (Updates.isNewerVersion(candidate.version(), BuildConfig.VERSION_NAME)) {
                        availableRelease = candidate;
                        updateNote = "Rentals " + candidate.version() + " ready to install";
                        app.afterUnlock(() -> {
                            if (app.tab == 0 || app.tab == 3) app.refresh();
                            if (!candidate.version().equals(dismissedVersion) && !downloadingUpdate && !updateDialogVisible) {
                                promptUpdate(candidate);
                            }
                        });
                    } else {
                        availableRelease = null;
                        updateNote = "Up to date · checks automatically on launch";
                        app.afterUnlock(() -> {
                            if (app.tab == 3) app.refresh();
                        });
                    }
                });
            } catch (Exception ignored) {
                app.runOnUiThread(() -> {
                    checkingUpdate = false;
                    updateNote = "Couldn’t check GitHub. Try again.";
                    app.afterUnlock(() -> {
                        if (app.tab == 3) app.refresh();
                    });
                });
            }
        });
    }

    void promptUpdate(Updates.Release release) {
        if (updateDialogVisible || downloadingUpdate) return;
        updateDialogVisible = true;
        AlertDialog dialog = new AlertDialog.Builder(app).setTitle("Update available")
                .setMessage("Rentals " + release.version() + " is available (installed " + BuildConfig.VERSION_NAME
                        + "). Download and verify now?")
                .setNegativeButton("Later", (d, w) -> dismissedVersion = release.version())
                .setPositiveButton("Download", (d, w) -> {
                    dismissedVersion = "";
                    downloadUpdate(release);
                }).create();
        dialog.setOnCancelListener(d -> dismissedVersion = release.version());
        dialog.setOnDismissListener(d -> updateDialogVisible = false);
        app.showPrivateDialog(dialog);
    }

    private void downloadUpdate(Updates.Release release) {
        if (downloadingUpdate) return;
        downloadingUpdate = true;
        app.notice("Downloading and verifying Rentals " + release.version() + ".");
        UPDATE_IO.submit(() -> {
            try {
                File apk = Updates.download(app, release);
                app.runOnUiThread(() -> {
                    downloadingUpdate = false;
                    app.afterUnlock(() -> {
                        install = apk;
                        if (app.getPackageManager().canRequestPackageInstalls()) offerInstall();
                        else app.showPrivateDialog(new AlertDialog.Builder(app).setTitle("Allow Rentals to install updates")
                                .setMessage("Android needs to allow installs from Rentals. Confirm the update in the Android package installer.")
                                .setNegativeButton("Later", null).setPositiveButton("Open settings", (d, w) ->
                                        app.startActivityForResult(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                                Uri.parse("package:" + app.getPackageName())), REQUEST_INSTALL)));
                    });
                });
            } catch (Exception error) {
                app.runOnUiThread(() -> {
                    downloadingUpdate = false;
                    app.afterUnlock(() -> app.notice("Could not verify a newer APK signed with this app’s key."));
                });
            }
        });
    }

    private void finishUpdate(Runnable result) {
        app.runOnUiThread(() -> {
            app.busy = false;
            app.afterUnlock(result);
        });
    }

    private void offerInstall() {
        if (install != null && install.isFile()) app.launch(Updates.installer(app, install));
    }

    private void backupPicker() {
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/octet-stream").putExtra(Intent.EXTRA_TITLE, "Rentals-" + Ledger.today() + ".rentals");
        picker(intent, BACKUP);
    }

    void restorePicker() {
        picker(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), RESTORE);
    }

    void attachmentPicker(String type, String billId) {
        attachmentPicker(target(type, billId, ""), "");
    }

    void paymentProofPicker(String billId, String paymentId) {
        attachmentPicker(target("bill-proof", billId, paymentId), "");
    }

    void propertyFiles(String propertyId) {
        var location = new AttachmentTarget("property", propertyId, "", "", "", "");
        attachmentList("Property files", location, () -> attachmentPicker(location, ""));
    }

    void tenantIds(String tenantId) {
        var location = new AttachmentTarget("tenant", app.propertyId, app.unitId, tenantId, "", "");
        attachmentList("Tenant ID", location, () -> app.showPrivateDialog(new AlertDialog.Builder(app)
                .setTitle("Attach tenant ID")
                .setMessage("Use an ID the tenant agreed to share. For Aadhaar, attach a masked copy with the QR code covered.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Choose file", (d, w) -> attachmentPicker(location, ""))));
    }

    private void attachmentList(String title, AttachmentTarget location, Runnable attach) {
        List<JSONObject> files;
        try {
            files = Ledger.rows(location.owner(app.state), "documents");
        } catch (IllegalArgumentException error) {
            app.notice(error.getMessage());
            return;
        }
        AlertDialog.Builder dialog = new AlertDialog.Builder(app).setTitle(title)
                .setNegativeButton("Close", null).setPositiveButton("Attach", (d, w) -> attach.run());
        if (files.isEmpty()) dialog.setMessage("No files attached.");
        else dialog.setItems(files.stream().map(doc -> doc.optString("name")).toArray(String[]::new),
                (d, which) -> documentMenu(files.get(which), location));
        app.showPrivateDialog(dialog);
    }

    private AttachmentTarget target(String type, String billId, String paymentId) {
        return new AttachmentTarget(type, app.propertyId, app.unitId, app.tenantId, billId, paymentId);
    }

    private void attachmentPicker(AttachmentTarget target, String replacement) {
        destination = target;
        replacingBlob = replacement;
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*").putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"image/*", "application/pdf"});
        picker(intent, ATTACH);
    }

    private void picker(Intent intent, int request) {
        try {
            app.startActivityForResult(intent, request);
        } catch (RuntimeException error) {
            app.notice("The Android file picker is unavailable.");
        }
    }

    void result(int request, int result, Intent data) {
        if (request == REQUEST_INSTALL) {
            if (app.getPackageManager().canRequestPackageInstalls()) offerInstall();
            return;
        }
        if (result != Activity.RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        if (request == ATTACH && destination != null) attach(uri, destination, replacingBlob);
        if (request == BACKUP) exportBackup(uri);
        if (request == RESTORE) openRestore(uri);
    }

    private void exportBackup(Uri uri) {
        if (app.busy) {
            app.notice("Please wait for the current operation.");
            return;
        }
        app.background("Backup saved.", () -> {
            try (OutputStream output = app.getContentResolver().openOutputStream(uri, "wt")) {
                if (output == null) throw new java.io.IOException();
                app.vault.backup(output);
            }
        });
    }

    private void openRestore(Uri uri) {
        if (app.busy) {
            app.notice("Please wait for the current operation.");
            return;
        }
        boolean legacy;
        try (InputStream input = app.getContentResolver().openInputStream(uri)) {
            if (input == null) throw new java.io.IOException();
            legacy = Vault.isLegacyEncryptedBackup(input);
        } catch (Exception error) {
            app.notice("Could not open the selected backup.");
            return;
        }
        if (legacy) legacyPassphrase(uri);
        else runRestore(uri, null);
    }

    private void legacyPassphrase(Uri uri) {
        MainActivity.Form form = app.new Form("Restore encrypted backup");
        form.note("This older backup is encrypted. Enter its passphrase to restore your records.");
        EditText passphrase = form.field("Backup passphrase", "", SECRET);
        form.show("Restore", () -> {
            if (app.busy) throw new IllegalArgumentException("Please wait for the current operation.");
            String phrase = passphrase.getText().toString();
            if (phrase.isEmpty()) throw new IllegalArgumentException("Enter the backup passphrase.");
            char[] password = phrase.toCharArray();
            passphrase.getText().clear();
            runRestore(uri, password);
        });
    }

    private void runRestore(Uri uri, char[] password) {
        app.background("Backup restored.", () -> {
            try (InputStream input = app.getContentResolver().openInputStream(uri)) {
                if (input == null) throw new java.io.IOException();
                app.vault = Vault.restoreOnDevice(app, input, password);
            } finally {
                if (password != null) Arrays.fill(password, '\0');
            }
            app.runOnUiThread(() -> app.afterUnlock(() -> app.selectTab(0)));
        });
    }

    private void attach(Uri uri, AttachmentTarget target, String replacement) {
        app.background(replacement.isEmpty() ? "File attached." : "Attachment replaced.", () -> {
            try (InputStream source = app.getContentResolver().openInputStream(uri)) {
                if (source == null) throw new java.io.IOException();
                BufferedInputStream input = new BufferedInputStream(source);
                input.mark(1024);
                byte[] first = new byte[5];
                new java.io.DataInputStream(input).readFully(first);
                input.reset();
                String mime = app.getContentResolver().getType(uri);
                if (first[0] == '%' && first[1] == 'P' && first[2] == 'D' && first[3] == 'F' && first[4] == '-') {
                    mime = "application/pdf";
                } else if (mime == null || !mime.startsWith("image/")) throw new java.io.IOException();
                app.vault.attach(filename(uri), mime, input, (state, doc) -> {
                    doc.put("added", Ledger.today().toString());
                    target.save(state, replacement, doc);
                });
            }
        });
    }

    private String filename(Uri uri) {
        try (Cursor cursor = app.getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                String name = cursor.getString(0);
                if (name != null && !name.isBlank()) return name.substring(0, Math.min(180, name.length()));
            }
        }
        return "Attachment";
    }

    void documentMenu(JSONObject doc, String target, String bill) {
        documentMenu(doc, target, bill, "");
    }

    void paymentProofMenu(JSONObject doc, String bill, String payment) {
        documentMenu(doc, "bill-proof", bill, payment);
    }

    private void documentMenu(JSONObject doc, String target, String bill, String payment) {
        documentMenu(doc, target(target, bill, payment));
    }

    private void documentMenu(JSONObject doc, AttachmentTarget location) {
        String blob = doc.optString("blob");
        app.showPrivateDialog(new AlertDialog.Builder(app).setTitle(doc.optString("name"))
                .setItems(new String[]{"Preview", "Rename", "Replace file", "Delete"}, (dialog, action) -> {
                    switch (action) {
                        case 0 -> preview(doc);
                        case 1 -> rename(doc, location);
                        case 2 -> attachmentPicker(location, blob);
                        case 3 -> app.confirmDelete("Delete attachment?", "This removes the file from Rentals.",
                                state -> location.delete(state, blob));
                    }
                }).setPositiveButton("Preview", (d, w) -> preview(doc)).setNegativeButton("Close", null));
    }

    private void rename(JSONObject doc, AttachmentTarget target) {
        MainActivity.Form form = app.new Form("Rename attachment");
        EditText name = form.field("File name", doc.optString("name"), TEXT);
        form.show("Save name", () -> {
            String label = required(name, "a file name");
            if (label.length() > 180) throw new IllegalArgumentException("Use a file name up to 180 characters.");
            app.mutate(state -> {
                JSONObject current = target.document(target.owner(state), doc.optString("blob"));
                checkEdit(doc, current, "name");
                current.put("name", label);
            });
        });
    }

    private record AttachmentTarget(String kind, String property, String unit, String tenant, String bill, String payment) {
        private JSONObject owner(JSONObject state) {
            JSONObject p = Ledger.require(state, "properties", property);
            if ("property".equals(kind)) return p;
            JSONObject u = Ledger.require(p, "units", unit);
            if ("tenant".equals(kind)) return Ledger.require(u, "tenants", tenant);
            JSONObject statement = Ledger.require(u, "bills", bill);
            return "bill-proof".equals(kind) ? Ledger.require(statement, "payments", payment) : statement;
        }

        private String single() {
            return switch (kind) {
                case "bill" -> "doc";
                case "bill-proof" -> "proof";
                default -> "";
            };
        }

        private static int index(JSONObject owner, String blob) {
            JSONArray docs = owner.optJSONArray("documents");
            if (docs != null) {
                for (int i = 0; i < docs.length(); i++) {
                    JSONObject doc = docs.optJSONObject(i);
                    if (doc != null && blob.equals(doc.optString("blob"))) return i;
                }
            }
            throw new IllegalArgumentException("This attachment changed or was deleted.");
        }

        private JSONObject document(JSONObject owner, String blob) {
            if (single().isEmpty()) {
                int position = index(owner, blob);
                return owner.optJSONArray("documents").optJSONObject(position);
            }
            JSONObject current = owner.optJSONObject(single());
            if (current == null || !blob.equals(current.optString("blob"))) {
                throw new IllegalArgumentException("This attachment changed or was deleted.");
            }
            return current;
        }

        private void save(JSONObject state, String replacement, JSONObject doc) throws JSONException {
            JSONObject owner = owner(state);
            if (replacement.isEmpty()) {
                doc.put("id", Vault.id());
                if (single().isEmpty()) Ledger.array(owner, "documents").put(doc);
                else {
                    if (owner.has(single())) throw new IllegalArgumentException("An attachment already exists.");
                    owner.put(single(), doc);
                }
            } else {
                JSONObject current = document(owner, replacement);
                if (current.has("id")) doc.put("id", current.optString("id"));
                if (single().isEmpty()) Ledger.array(owner, "documents").put(index(owner, replacement), doc);
                else owner.put(single(), doc);
            }
        }

        private void delete(JSONObject state, String blob) {
            JSONObject owner = owner(state);
            if (single().isEmpty()) {
                int position = index(owner, blob);
                owner.optJSONArray("documents").remove(position);
            } else {
                document(owner, blob);
                owner.remove(single());
            }
        }
    }

    void preview(JSONObject doc) {
        if (app.busy) return;
        app.busy = true;
        IO.submit(() -> {
            try {
                byte[] bytes = app.vault.attachment(doc.optString("blob"));
                if ("application/pdf".equals(doc.optString("mime"))) {
                    finishUpdate(() -> pdfPreview(doc.optString("name"), bytes));
                } else {
                    BitmapFactory.Options limits = new BitmapFactory.Options();
                    limits.inJustDecodeBounds = true;
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.length, limits);
                    limits.inSampleSize = 1;
                    while (Math.max(limits.outHeight, limits.outWidth) / limits.inSampleSize > 2400) limits.inSampleSize *= 2;
                    limits.inJustDecodeBounds = false;
                    Bitmap bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, limits);
                    Arrays.fill(bytes, (byte) 0);
                    if (bitmap == null) throw new java.io.IOException();
                    finishUpdate(() -> app.showPrivateDialog(new AlertDialog.Builder(app).setTitle(doc.optString("name"))
                            .setView(image(bitmap)).setPositiveButton("Close", null)));
                }
            } catch (Exception error) {
                finishUpdate(() -> app.notice("Could not preview this file."));
            }
        });
    }

    private ScrollView image(Bitmap bitmap) {
        ImageView image = new ImageView(app);
        image.setAdjustViewBounds(true);
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        image.setImageBitmap(bitmap);
        ScrollView scroll = new ScrollView(app);
        scroll.addView(image, new ScrollView.LayoutParams(-1, -2));
        return scroll;
    }

    private void pdfPreview(String title, byte[] bytes) {
        HandlerThread thread = new HandlerThread("PDF preview");
        thread.start();
        PdfRenderer renderer = null;
        ParcelFileDescriptor descriptor = null;
        try {
            descriptor = app.getSystemService(StorageManager.class).openProxyFileDescriptor(
                    ParcelFileDescriptor.MODE_READ_ONLY, new ProxyFileDescriptorCallback() {
                        @Override public long onGetSize() { return bytes.length; }
                        @Override public int onRead(long offset, int size, byte[] data) {
                            int read = (int) Math.max(0, Math.min(size, bytes.length - offset));
                            if (read > 0) System.arraycopy(bytes, (int) offset, data, 0, read);
                            return read;
                        }
                        @Override public void onRelease() { Arrays.fill(bytes, (byte) 0); }
                    }, new Handler(thread.getLooper()));
            renderer = new PdfRenderer(descriptor);
            pdfPage(title, renderer, thread, 0);
        } catch (Exception error) {
            if (renderer != null) renderer.close();
            else if (descriptor != null) {
                try { descriptor.close(); } catch (java.io.IOException ignored) {}
            }
            thread.quitSafely();
            app.notice("Could not open this PDF. Password-protected PDFs are unavailable in the preview.");
        }
    }

    private void pdfPage(String title, PdfRenderer renderer, HandlerThread thread, int index) {
        Bitmap bitmap;
        try (PdfRenderer.Page page = renderer.openPage(index)) {
            double scale = 1700.0 / Math.max(page.getWidth(), page.getHeight());
            bitmap = Bitmap.createBitmap(Math.max(1, (int) (page.getWidth() * scale)),
                    Math.max(1, (int) (page.getHeight() * scale)), Bitmap.Config.ARGB_8888);
            bitmap.eraseColor(android.graphics.Color.WHITE);
            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
        } catch (Exception error) {
            renderer.close();
            thread.quitSafely();
            app.notice("Could not render the PDF page.");
            return;
        }
        int pages = renderer.getPageCount();
        AlertDialog.Builder builder = new AlertDialog.Builder(app).setTitle(title + " · " + (index + 1) + "/" + pages)
                .setView(image(bitmap)).setNegativeButton("Close", null);
        if (index > 0) builder.setNeutralButton("Previous", null);
        if (index + 1 < pages) builder.setPositiveButton("Next", null);
        AlertDialog dialog = builder.create();
        boolean[] moving = {false};
        dialog.setOnDismissListener(ignored -> {
            if (!moving[0]) {
                renderer.close();
                thread.quitSafely();
            }
        });
        app.showPrivateDialog(dialog);
        if (index > 0) dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(view -> {
            moving[0] = true;
            dialog.dismiss();
            pdfPage(title, renderer, thread, index - 1);
        });
        if (index + 1 < pages) dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            moving[0] = true;
            dialog.dismiss();
            pdfPage(title, renderer, thread, index + 1);
        });
    }
}
