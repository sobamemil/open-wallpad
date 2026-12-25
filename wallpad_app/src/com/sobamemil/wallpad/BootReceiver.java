package com.sobamemil.wallpad;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

public class BootReceiver extends BroadcastReceiver {
    private static final String TAG = "WallpadBoot";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || intent.getAction() == null) return;
        String action = intent.getAction();
        if (Intent.ACTION_BOOT_COMPLETED.equals(action)
                || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)
                || "android.intent.action.QUICKBOOT_POWERON".equals(action)) {
            Log.i(TAG, "Starting WallpadBridgeService on " + action);
            WatchdogReceiver.schedule(context);
            Intent svcIntent = new Intent(context, WallpadBridgeService.class);
            context.startService(svcIntent);
            if (Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
                try {
                    Intent uiIntent = new Intent(context, MainActivity.class);
                    uiIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                    context.startActivity(uiIntent);
                } catch (Exception e) {
                    Log.w(TAG, "Could not relaunch MainActivity after update", e);
                }
            }
        }
    }
}
