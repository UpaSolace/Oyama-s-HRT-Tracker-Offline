package com.smirnovayama.hrttracker.offline;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Shows the notification for one alarm the web app scheduled. */
public class ReminderReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        long at = intent.getLongExtra("at", 0);
        if (at <= 0) return;
        ReminderScheduler.notifyReminder(
                context,
                at,
                intent.getStringExtra("title"),
                intent.getStringExtra("body"));
    }
}
