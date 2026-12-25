package android.app;

import android.content.Context;
import android.content.Intent;
import android.os.IBinder;

public class Service extends Context {
    public static final int START_STICKY = 1;

    public void onCreate() {}

    public int onStartCommand(Intent intent, int flags, int startId) {
        return START_STICKY;
    }

    public void onDestroy() {}

    public void onTaskRemoved(Intent rootIntent) {}

    public IBinder onBind(Intent intent) {
        return null;
    }

    public void startForeground(int id, Notification notification) {}
}
