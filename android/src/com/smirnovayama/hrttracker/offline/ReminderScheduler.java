package com.smirnovayama.hrttracker.offline;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Stores the reminder times the web app worked out and owns the Android alarms.
 *
 * The web app sends the next 60 days as explicit timestamps, because only it
 * knows the plan, logged doses and the user's chosen times. Android restores
 * the same list after a reboot from SharedPreferences. No server is involved.
 */
final class ReminderScheduler {
    private static final String TAG = "HrtOffline";
    private static final String PREFS = "hrt_reminders";
    private static final String KEY_EVENTS = "events";
    private static final String KEY_CHANNEL_NAME = "channel_name";
    private static final String KEY_CHANNEL_DESCRIPTION = "channel_description";
    private static final String CHANNEL_ID = "hrt-medication-reminders";
    private static final String ACTION_PREFIX = "com.smirnovayama.hrttracker.offline.REMINDER.";
    private static final String DEFAULT_CHANNEL = "Medication reminders";
    private static final String DEFAULT_DESCRIPTION = "Reminders from your medication plan";

    private ReminderScheduler() {}

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static void ensureChannel(Context context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        Context app = context.getApplicationContext();
        SharedPreferences p = prefs(app);
        String name = p.getString(KEY_CHANNEL_NAME, DEFAULT_CHANNEL);
        String description = p.getString(KEY_CHANNEL_DESCRIPTION, DEFAULT_DESCRIPTION);
        NotificationManager manager = (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager == null) return;
        NotificationChannel channel = new NotificationChannel(CHANNEL_ID, name, NotificationManager.IMPORTANCE_HIGH);
        channel.setDescription(description);
        channel.enableVibration(true);
        channel.setShowBadge(true);
        channel.setLockscreenVisibility(Notification.VISIBILITY_PRIVATE);
        manager.createNotificationChannel(channel);
    }

    static void replace(Context context, String payload) {
        Context app = context.getApplicationContext();
        try {
            JSONObject root = new JSONObject(payload);
            String channelName = root.optString("channelName", DEFAULT_CHANNEL);
            String channelDescription = root.optString("channelDescription", DEFAULT_DESCRIPTION);
            SharedPreferences p = prefs(app);
            p.edit()
                    .putString(KEY_CHANNEL_NAME, channelName)
                    .putString(KEY_CHANNEL_DESCRIPTION, channelDescription)
                    .apply();
            ensureChannel(app);

            JSONArray incoming = root.optJSONArray("events");
            if (incoming == null) incoming = new JSONArray();
            JSONArray old = loadEvents(app);
            for (int i = 0; i < old.length(); i++) {
                long at = old.getJSONObject(i).optLong("at", 0);
                if (at > 0) cancelOne(app, at);
            }

            long now = System.currentTimeMillis();
            JSONArray kept = new JSONArray();
            for (int i = 0; i < incoming.length(); i++) {
                JSONObject event = incoming.getJSONObject(i);
                long at = event.optLong("at", 0);
                if (at <= now) continue;
                JSONObject copy = new JSONObject();
                copy.put("at", at);
                copy.put("title", event.optString("title", "Reminder"));
                copy.put("body", event.optString("body", "You have something scheduled in your plan"));
                kept.put(copy);
                scheduleOne(app, at, copy.optString("title"), copy.optString("body"));
            }
            p.edit().putString(KEY_EVENTS, kept.toString()).apply();
        } catch (Exception e) {
            Log.w(TAG, "Could not update reminders", e);
        }
    }

    static void cancelAll(Context context) {
        Context app = context.getApplicationContext();
        JSONArray old = loadEvents(app);
        for (int i = 0; i < old.length(); i++) {
            long at = old.optJSONObject(i) == null ? 0 : old.optJSONObject(i).optLong("at", 0);
            if (at > 0) cancelOne(app, at);
        }
        prefs(app).edit().remove(KEY_EVENTS).apply();
    }

    static void restoreAfterBoot(Context context) {
        Context app = context.getApplicationContext();
        ensureChannel(app);
        JSONArray old = loadEvents(app);
        long now = System.currentTimeMillis();
        JSONArray kept = new JSONArray();
        for (int i = 0; i < old.length(); i++) {
            try {
                JSONObject event = old.getJSONObject(i);
                long at = event.optLong("at", 0);
                if (at <= now) continue;
                kept.put(event);
                scheduleOne(app, at, event.optString("title"), event.optString("body"));
            } catch (Exception e) {
                Log.w(TAG, "Skipping a stored reminder", e);
            }
        }
        prefs(app).edit().putString(KEY_EVENTS, kept.toString()).apply();
    }

    static void notifyReminder(Context context, long at, String title, String body) {
        if (Build.VERSION.SDK_INT >= 33
                && context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            return;
        }
        ensureChannel(context);
        Context app = context.getApplicationContext();
        NotificationManager manager = (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager == null) return;
        Intent open = new Intent(app, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent openApp = PendingIntent.getActivity(
                app, 0, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder = new Notification.Builder(app, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_popup_reminder)
                .setContentTitle(title == null ? "Reminder" : title)
                .setContentText(body == null ? "You have something scheduled in your plan" : body)
                .setStyle(new Notification.BigTextStyle().bigText(
                        body == null ? "You have something scheduled in your plan" : body))
                .setCategory(Notification.CATEGORY_REMINDER)
                .setWhen(at)
                .setShowWhen(true)
                .setAutoCancel(true)
                .setContentIntent(openApp);
        manager.notify((int) (at & 0x7fffffffL), builder.build());
    }

    private static JSONArray loadEvents(Context context) {
        String raw = prefs(context).getString(KEY_EVENTS, "[]");
        try {
            return new JSONArray(raw);
        } catch (Exception e) {
            return new JSONArray();
        }
    }

    private static void scheduleOne(Context context, long at, String title, String body) {
        AlarmManager manager = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (manager == null) return;
        PendingIntent pending = alarmIntent(context, at, title, body);
        if (Build.VERSION.SDK_INT >= 31 && !manager.canScheduleExactAlarms()) {
            // Without the exact-alarm special access the system may shift the
            // time a little; it still wakes the phone and keeps Doze from
            // swallowing the reminder.
            manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending);
        } else {
            try {
                manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending);
            } catch (SecurityException e) {
                // The special access may be removed between the check and the
                // call. An inexact reminder is better than none.
                manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending);
            }
        }
    }

    private static void cancelOne(Context context, long at) {
        AlarmManager manager = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (manager == null) return;
        PendingIntent pending = alarmIntent(context, at, null, null);
        manager.cancel(pending);
        pending.cancel();
    }

    private static PendingIntent alarmIntent(Context context, long at, String title, String body) {
        Intent intent = new Intent(context, ReminderReceiver.class);
        intent.setAction(ACTION_PREFIX + at);
        intent.putExtra("at", at);
        if (title != null) intent.putExtra("title", title);
        if (body != null) intent.putExtra("body", body);
        return PendingIntent.getBroadcast(
                context, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }
}
