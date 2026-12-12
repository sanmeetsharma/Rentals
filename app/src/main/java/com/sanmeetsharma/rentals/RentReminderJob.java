package com.sanmeetsharma.rentals;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;

import java.time.LocalDate;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

public final class RentReminderJob extends JobService {
    private static final int ID = 401;
    private static final String CHANNEL = "rent_due";
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    private Future<?> running;

    static void sync(Context context, boolean enabled) {
        JobScheduler scheduler = context.getSystemService(JobScheduler.class);
        NotificationManager notifications = context.getSystemService(NotificationManager.class);
        notifications.createNotificationChannel(new NotificationChannel(
                CHANNEL, "Rent due", NotificationManager.IMPORTANCE_DEFAULT));
        if (!enabled) {
            scheduler.cancel(ID);
            notifications.cancel(ID);
        } else if (scheduler.getPendingJob(ID) == null) {
            scheduler.schedule(new JobInfo.Builder(ID, new ComponentName(context, RentReminderJob.class))
                    .setPersisted(true).setPeriodic(4 * 60 * 60 * 1000L).build());
        }
    }

    @Override public boolean onStartJob(JobParameters params) {
        running = IO.submit(() -> {
            boolean retry = false;
            try {
                notifyIfDue();
            } catch (Exception error) {
                retry = true;
            }
            if (!Thread.currentThread().isInterrupted()) jobFinished(params, retry);
        });
        return true;
    }

    @Override public boolean onStopJob(JobParameters params) {
        if (running != null) running.cancel(true);
        return true;
    }

    private void notifyIfDue() throws Exception {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return;
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (!manager.areNotificationsEnabled()) return;
        Vault.open(this).update(state -> {
            LocalDate today = Ledger.today();
            if (!state.optBoolean("reminders") || today.toString().equals(state.optString("lastReminder"))) return;
            boolean unpaid = Ledger.charges(state, today.plusDays(3)).stream()
                    .anyMatch(charge -> charge.balance() > 0 && !charge.due().isAfter(today.plusDays(3)));
            if (!unpaid) return;
            PendingIntent open = PendingIntent.getActivity(this, ID,
                    new Intent(this, MainActivity.class).putExtra("rent", true)
                            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP),
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            manager.notify(ID, new Notification.Builder(this, CHANNEL)
                    .setSmallIcon(R.drawable.app_icon)
                    .setContentTitle("Rent reminder")
                    .setContentText("Open Rentals to review upcoming and overdue rent.")
                    .setVisibility(Notification.VISIBILITY_PRIVATE)
                    .setContentIntent(open).setAutoCancel(true).build());
            state.put("lastReminder", today.toString());
        });
    }
}
