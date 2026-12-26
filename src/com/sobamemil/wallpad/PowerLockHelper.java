package com.sobamemil.wallpad;

import android.content.Context;
import android.net.wifi.WifiManager;
import android.os.PowerManager;
import android.util.Log;

/**
 * Keeps CPU and 2.4GHz Wi-Fi responsive while the AC-powered wallpad screen is off.
 * Prevents Android Doze and 802.11 power-save sleep from stalling MQTT commands and alerts.
 */
public class PowerLockHelper {
    private static final String TAG = "PowerLockHelper";

    private final Context context;
    private PowerManager.WakeLock wakeLock;
    private WifiManager.WifiLock wifiLock;

    public PowerLockHelper(Context context) {
        this.context = context != null ? context.getApplicationContext() : null;
    }

    public synchronized void acquire() {
        if (context == null) return;
        try {
            if (wakeLock == null) {
                PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
                if (pm != null) {
                    wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "wallpad:bridge");
                    wakeLock.setReferenceCounted(false);
                }
            }
            if (wakeLock != null && !wakeLock.isHeld()) {
                wakeLock.acquire();
                Log.i(TAG, "Acquired PARTIAL_WAKE_LOCK");
            }
        } catch (Exception e) {
            Log.w(TAG, "Failed to acquire WakeLock: " + e.getMessage());
        }
        try {
            if (wifiLock == null) {
                WifiManager wm = (WifiManager) context.getSystemService(Context.WIFI_SERVICE);
                if (wm != null) {
                    wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "wallpad:wifi");
                    wifiLock.setReferenceCounted(false);
                }
            }
            if (wifiLock != null && !wifiLock.isHeld()) {
                wifiLock.acquire();
                Log.i(TAG, "Acquired WIFI_MODE_FULL_HIGH_PERF lock");
            }
        } catch (Exception e) {
            Log.w(TAG, "Failed to acquire WifiLock: " + e.getMessage());
        }
    }

    public synchronized void release() {
        try {
            if (wifiLock != null && wifiLock.isHeld()) {
                wifiLock.release();
                Log.i(TAG, "Released WifiLock");
            }
        } catch (Exception ignored) {}
        try {
            if (wakeLock != null && wakeLock.isHeld()) {
                wakeLock.release();
                Log.i(TAG, "Released WakeLock");
            }
        } catch (Exception ignored) {}
    }
}
