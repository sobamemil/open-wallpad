package com.sobamemil.wallpad;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;
import android.util.Log;

/**
 * Non-exported periodic watchdog that ensures WallpadBridgeService recovers automatically
 * if Android LMK terminates the process or a boot broadcast is delayed.
 */
public class WatchdogReceiver extends BroadcastReceiver {
    private static final String TAG = "WallpadWatchdog";
    private static final int WATCHDOG_REQ_CODE = 1401;
    private static final long WATCHDOG_INTERVAL_MS = 5 * 60 * 1000L;

    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null) return;
        WallpadBridgeService svc = WallpadBridgeService.getInstance();
        if (svc == null) {
            Log.w(TAG, "WallpadBridgeService not running; restarting via watchdog");
            try {
                context.startService(new Intent(context, WallpadBridgeService.class));
            } catch (Exception e) {
                Log.e(TAG, "Watchdog restart failed", e);
            }
        }
    }

    public static void schedule(Context context) {
        if (context == null) return;
        try {
            AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
            if (am == null) return;
            Intent i = new Intent(context, WatchdogReceiver.class);
            PendingIntent pi = PendingIntent.getBroadcast(
                    context, WATCHDOG_REQ_CODE, i, PendingIntent.FLAG_UPDATE_CURRENT);
            long firstAt = SystemClock.elapsedRealtime() + WATCHDOG_INTERVAL_MS;
            am.setInexactRepeating(AlarmManager.ELAPSED_REALTIME_WAKEUP, firstAt, WATCHDOG_INTERVAL_MS, pi);
            Log.i(TAG, "Scheduled 5-minute WallpadBridgeService watchdog");
        } catch (Exception e) {
            Log.w(TAG, "Failed to schedule watchdog: " + e.getMessage());
        }
    }

    public static void scheduleQuickRestart(Context context, long delayMs) {
        if (context == null) return;
        try {
            AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
            if (am == null) return;
            Intent i = new Intent(context, WatchdogReceiver.class);
            PendingIntent pi = PendingIntent.getBroadcast(
                    context, WATCHDOG_REQ_CODE + 1, i, PendingIntent.FLAG_UPDATE_CURRENT);
            am.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + Math.max(1000L, delayMs), pi);
        } catch (Exception e) {
            Log.w(TAG, "Failed to schedule quick restart: " + e.getMessage());
        }
    }
}
