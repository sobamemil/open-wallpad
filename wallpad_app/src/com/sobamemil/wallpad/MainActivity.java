package com.sobamemil.wallpad;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;

import com.sobamemil.wallpad.ui.WallpadCanvasView;
import com.sobamemil.wallpad.ui.WallpadStateModel;
import com.sobamemil.wallpad.ui.WallpadTabRenderer;

import org.json.JSONObject;

import java.util.Calendar;

/**
 * Pure native Android Wallpad UI Activity (zero WebView).
 * Flat 2-child view hierarchy: WeatherSceneGlView (GLES20 background) + WallpadCanvasView.
 */
public class MainActivity extends Activity implements WallpadBridgeService.UiListener, WallpadCanvasView.ActionDelegate {
    private static final String TAG = "WallpadMain";

    private FrameLayout rootContainer;
    private WeatherSceneGlView glView;
    private WallpadCanvasView canvasView;
    private WallpadStateModel stateModel;

    public static final class ViewportLayout {
        public final float scale;
        public final int offsetX;
        public final int offsetY;

        public ViewportLayout(float scale, int offsetX, int offsetY) {
            this.scale = scale;
            this.offsetX = offsetX;
            this.offsetY = offsetY;
        }

        public boolean isNative1080p() {
            return scale == 1.0f && offsetX == 0 && offsetY == 0;
        }
    }

    public static ViewportLayout computeViewportLayout(int screenW, int screenH) {
        if (screenW <= 0 || screenH <= 0 || (screenW == 1920 && screenH == 1080)) {
            return new ViewportLayout(1.0f, 0, 0);
        }
        float scale = Math.min(screenW / 1920f, screenH / 1080f);
        int offX = Math.max(0, Math.round((screenW - 1920f * scale) * 0.5f));
        int offY = Math.max(0, Math.round((screenH - 1080f * scale) * 0.5f));
        return new ViewportLayout(scale, offX, offY);
    }

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private ViewportLayout viewport = new ViewportLayout(1.0f, 0, 0);
    private int lastLogicalGlX = WallpadTabRenderer.HERO_INNER_L;
    private int lastLogicalGlY = WallpadTabRenderer.HERO_INNER_T;
    private int lastLogicalGlW = WallpadTabRenderer.HERO_INNER_R - WallpadTabRenderer.HERO_INNER_L;
    private int lastLogicalGlH = WallpadTabRenderer.HERO_INNER_B - WallpadTabRenderer.HERO_INNER_T;
    private int lastGlX = -1;
    private int lastGlY = -1;
    private int lastGlW = -1;
    private int lastGlH = -1;

    private final Calendar tickerCal = Calendar.getInstance();
    private int lastClockMinuteKey = -1;
    private boolean lastToastWasActive = false;
    private long lastInactivityCheckMs = 0L;
    private String pendingTab = null;
    private boolean crashPromptShownThisLaunch = false;

    private final Runnable ticker1s = new Runnable() {
        @Override
        public void run() {
            long now = System.currentTimeMillis();
            boolean minuteChanged = false;
            boolean toastExpired = false;

            tickerCal.setTimeInMillis(now);
            int mKey = tickerCal.get(Calendar.HOUR_OF_DAY) * 60 + tickerCal.get(Calendar.MINUTE);
            if (mKey != lastClockMinuteKey) {
                lastClockMinuteKey = mKey;
                minuteChanged = true;
            }

            boolean toastNow = stateModel != null && stateModel.hasActiveToast();
            if (lastToastWasActive && !toastNow) {
                toastExpired = true;
            }
            lastToastWasActive = toastNow;

            if (now - lastInactivityCheckMs >= 5000L) {
                lastInactivityCheckMs = now;
                checkInactivityAndSchedule();
            }

            if (canvasView != null) {
                if (minuteChanged) canvasView.onMinuteTick(mKey);
                else if (toastExpired) canvasView.onToastExpired();
            }
            mainHandler.postDelayed(this, 1000L);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        CrashReporter.install(getApplicationContext(), new Config(this), "init");
        CrashReporter.addBreadcrumb("main_create");

        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        applyImmersiveMode();
        applyWindowBrightness(1.0f);

        startService(new Intent(this, WallpadBridgeService.class));

        stateModel = new WallpadStateModel(this);
        rootContainer = new FrameLayout(this);
        rootContainer.setBackgroundColor(0xFF0F172A);

        glView = new WeatherSceneGlView(this);
        canvasView = new WallpadCanvasView(this, stateModel);
        canvasView.setActionDelegate(this);

        FrameLayout.LayoutParams glLp = new FrameLayout.LayoutParams(lastLogicalGlW, lastLogicalGlH);
        glLp.leftMargin = lastLogicalGlX;
        glLp.topMargin = lastLogicalGlY;
        lastGlX = glLp.leftMargin;
        lastGlY = glLp.topMargin;
        lastGlW = glLp.width;
        lastGlH = glLp.height;
        rootContainer.addView(glView, glLp);
        rootContainer.addView(canvasView, new FrameLayout.LayoutParams(1920, 1080));
        rootContainer.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(View v, int left, int top, int right, int bottom,
                                       int oldLeft, int oldTop, int oldRight, int oldBottom) {
                int w = right - left;
                int h = bottom - top;
                if (w <= 0 || h <= 0) return;
                ViewportLayout next = computeViewportLayout(w, h);
                if (next.scale != viewport.scale || next.offsetX != viewport.offsetX || next.offsetY != viewport.offsetY) {
                    viewport = next;
                    applyViewportLayout();
                }
            }
        });
        setContentView(rootContainer);

        WallpadBridgeService svc = WallpadBridgeService.getInstance();
        if (svc != null) {
            JSONObject initialSnap = svc.buildFullStateSnapshot();
            stateModel.setSnapshot(initialSnap);
            maybePromptCrashReport(initialSnap);
        }
        canvasView.onStateUpdated();
        WallpadBridgeService.setUiListener(this);

        handleIntentTab(getIntent());
        mainHandler.postDelayed(ticker1s, 1000L);
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (glView != null && ev != null) {
            int action = ev.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_UP) {
                glView.yieldForTouch(120L);
            }
        }
        return super.dispatchTouchEvent(ev);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntentTab(intent);
    }

    private void handleIntentTab(Intent intent) {
        if (intent == null) return;
        String tab = intent.getStringExtra("tab");
        if (tab != null && !tab.isEmpty()) {
            pendingTab = tab;
            if (canvasView != null) {
                final String t = pendingTab;
                pendingTab = null;
                canvasView.switchTab(t);
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        applyImmersiveMode();
        if (glView != null) glView.onResume();
        WallpadBridgeService.setUiListener(this);
        WallpadBridgeService svc = WallpadBridgeService.getInstance();
        if (svc != null && stateModel != null && canvasView != null) {
            stateModel.setSnapshot(svc.buildFullStateSnapshot());
            canvasView.onStateUpdated();
        }
    }

    @Override
    protected void onPause() {
        if (glView != null) glView.onPause();
        super.onPause();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) applyImmersiveMode();
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= TRIM_MEMORY_MODERATE && canvasView != null) {
            canvasView.trimMemory();
        }
    }

    @Override
    protected void onDestroy() {
        mainHandler.removeCallbacks(ticker1s);
        WallpadBridgeService.setUiListener(null);
        super.onDestroy();
    }

    @Override
    public void onFullStateUpdated(final JSONObject stateSnapshot) {
        if (stateSnapshot == null) return;
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (stateModel == null || canvasView == null) return;
                stateModel.setSnapshot(stateSnapshot);
                canvasView.onStateUpdated();
                maybePromptCrashReport(stateSnapshot);
            }
        });
    }

    private void maybePromptCrashReport(JSONObject stateSnapshot) {
        if (crashPromptShownThisLaunch || stateSnapshot == null || canvasView == null) return;
        if (stateSnapshot.optBoolean("hasPendingCrashReport", false)) {
            crashPromptShownThisLaunch = true;
            canvasView.promptPendingCrashReport();
        }
    }

    private void checkInactivityAndSchedule() {
        if (stateModel == null || canvasView == null) return;
        double elapsedSec = (System.currentTimeMillis() - stateModel.lastInteractionMs) / 1000.0;
        JSONObject entry = stateModel.entryObj();
        boolean busyCall = entry != null && (entry.optBoolean("lobbyCalling", false)
                || entry.optBoolean("doorCalling", false) || entry.optBoolean("autoOpenPending", false));
        if (stateModel.activeModal != WallpadStateModel.MODAL_NONE || busyCall) {
            if (stateModel.sleepActive && entry != null && (entry.optBoolean("lobbyCalling", false) || entry.optBoolean("doorCalling", false))) {
                canvasView.exitSleepMode(true);
            }
            return;
        }
        String sleepMode = stateModel.getSleepModePref();
        boolean nightSleep = WallpadStateModel.isSleepHours() && !"off".equals(sleepMode);
        if (stateModel.sleepActive && !nightSleep) {
            canvasView.exitSleepMode(false);
            if (!stateModel.standbyActive) canvasView.enterStandby();
            return;
        }
        if (nightSleep) {
            if (!stateModel.sleepActive && elapsedSec >= 25.0) {
                canvasView.enterSleepMode(sleepMode);
                return;
            }
            if (stateModel.sleepActive && !sleepMode.equals(stateModel.lastSleepMode)) {
                canvasView.enterSleepMode(sleepMode);
                return;
            }
        }
        if (!stateModel.standbyActive && !stateModel.sleepActive && !"home".equals(stateModel.activeTab) && elapsedSec >= 60.0) {
            canvasView.switchTab("home");
        }
        JSONObject conn = stateModel.connObj();
        int timeoutSec = conn != null ? conn.optInt("standbyTimeoutSec", 90) : 90;
        if (!stateModel.standbyActive && !stateModel.sleepActive && timeoutSec > 0 && elapsedSec >= timeoutSec) {
            canvasView.enterStandby();
        }
    }

    private void applyWindowBrightness(float ratio) {
        try {
            WindowManager.LayoutParams lp = getWindow().getAttributes();
            lp.screenBrightness = Math.max(0.01f, Math.min(1.0f, ratio));
            getWindow().setAttributes(lp);
        } catch (Exception ignored) {
        }
    }

    @SuppressWarnings("deprecation")
    private void applyKeepScreenOn(boolean keepOn) {
        try {
            if (keepOn) {
                getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON);
                PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
                if (pm != null) {
                    PowerManager.WakeLock wl = pm.newWakeLock(
                            PowerManager.SCREEN_BRIGHT_WAKE_LOCK | PowerManager.ACQUIRE_CAUSES_WAKEUP,
                            "wallpad:wake");
                    wl.acquire(3000L);
                }
            } else {
                getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON);
            }
        } catch (Exception ignored) {
        }
    }

    private void applyImmersiveMode() {
        try {
            getWindow().getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            );
        } catch (Exception ignored) {
        }
    }

    // ---------- ActionDelegate ----------

    @Override
    public void onUserTouch(long yieldGlMs) {
        if (glView != null && yieldGlMs > 0L) glView.yieldForTouch(yieldGlMs);
    }

    private void applyViewportLayout() {
        if (canvasView != null) {
            canvasView.setPivotX(0f);
            canvasView.setPivotY(0f);
            canvasView.setScaleX(viewport.scale);
            canvasView.setScaleY(viewport.scale);
            canvasView.setTranslationX(viewport.offsetX);
            canvasView.setTranslationY(viewport.offsetY);
        }
        applyGlBounds(lastLogicalGlX, lastLogicalGlY, lastLogicalGlW, lastLogicalGlH);
    }

    private void applyGlBounds(int logicalX, int logicalY, int logicalW, int logicalH) {
        lastLogicalGlX = logicalX;
        lastLogicalGlY = logicalY;
        lastLogicalGlW = logicalW;
        lastLogicalGlH = logicalH;
        if (glView == null) return;
        int physX = viewport.isNative1080p() ? logicalX : (viewport.offsetX + Math.round(logicalX * viewport.scale));
        int physY = viewport.isNative1080p() ? logicalY : (viewport.offsetY + Math.round(logicalY * viewport.scale));
        int physW = viewport.isNative1080p() ? logicalW : Math.max(1, Math.round(logicalW * viewport.scale));
        int physH = viewport.isNative1080p() ? logicalH : Math.max(1, Math.round(logicalH * viewport.scale));
        if (physX != lastGlX || physY != lastGlY || physW != lastGlW || physH != lastGlH) {
            lastGlX = physX;
            lastGlY = physY;
            lastGlW = physW;
            lastGlH = physH;
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) glView.getLayoutParams();
            lp.leftMargin = physX;
            lp.topMargin = physY;
            lp.width = physW;
            lp.height = physH;
            glView.setLayoutParams(lp);
        }
    }

    @Override
    public void onSyncScene(WallpadStateModel.WeatherFx fx, String glMode) {
        if (glView == null || fx == null) return;
        int nx = WallpadTabRenderer.HERO_INNER_L;
        int ny = WallpadTabRenderer.HERO_INNER_T;
        int nw = WallpadTabRenderer.HERO_INNER_R - WallpadTabRenderer.HERO_INNER_L;
        int nh = WallpadTabRenderer.HERO_INNER_B - WallpadTabRenderer.HERO_INNER_T;
        if ("standby".equals(glMode)) {
            nx = 0;
            ny = 0;
            nw = 1920;
            nh = 1080;
        }
        applyGlBounds(nx, ny, nw, nh);
        glView.applySceneParams(glMode, fx.scene, fx.skyType, fx.effTheme,
                fx.cloudTier, fx.windDir, fx.windLvl,
                fx.isRain, fx.isHeavyRain, fx.isSnow, fx.isFog,
                fx.hasBirds, fx.isSunsetSun, fx.sunLeftPct, fx.sunTopPct, fx.lunarPhase);
    }

    @Override
    public void onApplyBrightness(boolean isSleep, String sleepMode, int dayPct, int nightPct, boolean isNight) {
        if (stateModel == null) return;
        String key;
        if (isSleep) {
            key = "sleep:" + sleepMode;
            if (!key.equals(stateModel.lastBrightKey)) {
                stateModel.lastBrightKey = key;
                applyKeepScreenOn(!"screen_off".equals(sleepMode));
                applyWindowBrightness("screen_off".equals(sleepMode) ? 0.01f : 0.03f);
            }
        } else {
            int pct = isNight ? nightPct : dayPct;
            key = (isNight ? "night:" : "day:") + pct;
            if (!key.equals(stateModel.lastBrightKey)) {
                stateModel.lastBrightKey = key;
                applyKeepScreenOn(true);
                applyWindowBrightness(Math.max(0.08f, pct / 100.0f));
            }
        }
    }

    @Override public boolean pamCommand(String rootUuid, String subUuid, String sort, String value) {
        WallpadBridgeService svc = WallpadBridgeService.getInstance();
        return svc != null && svc.sendPamCommand(rootUuid, subUuid, sort, value);
    }

    @Override public boolean callHaService(String domain, String service, String dataJson) {
        WallpadBridgeService svc = WallpadBridgeService.getInstance();
        if (svc == null) return false;
        svc.callHaService(domain, service, dataJson);
        return true;
    }

    @Override public void callElevatorAsync(boolean isUp, final WallpadCanvasView.ElevatorCallback cb) {
        WallpadBridgeService svc = WallpadBridgeService.getInstance();
        if (svc == null) {
            if (cb != null) cb.onResult(false);
            return;
        }
        svc.callElevatorAsync(isUp, new WallpadBridgeService.ElevatorCallback() {
            @Override
            public void onResult(boolean ok) {
                if (cb != null) cb.onResult(ok);
            }
        });
    }

    @Override public boolean openLobbyDoor() {
        WallpadBridgeService svc = WallpadBridgeService.getInstance();
        return svc != null && svc.openLobbyDoor();
    }

    @Override public boolean openFrontDoor() {
        WallpadBridgeService svc = WallpadBridgeService.getInstance();
        return svc != null && svc.openFrontDoor();
    }

    @Override public void monitorFrontDoor() {
        WallpadBridgeService svc = WallpadBridgeService.getInstance();
        if (svc != null) svc.monitorFrontDoor();
    }

    @Override public void dismissCall() {
        WallpadBridgeService svc = WallpadBridgeService.getInstance();
        if (svc != null) svc.dismissCall();
    }

    @Override public boolean openVideoCall() {
        WallpadBridgeService svc = WallpadBridgeService.getInstance();
        return svc != null && svc.openVideoCall();
    }

    @Override public void dismissAlert() {
        WallpadBridgeService svc = WallpadBridgeService.getInstance();
        if (svc != null) svc.dismissAlert();
    }

    @Override public void rescanVisitors() {
        WallpadBridgeService svc = WallpadBridgeService.getInstance();
        if (svc != null) svc.rescanVisitors();
    }

    @Override public void reconnectAll() {
        WallpadBridgeService svc = WallpadBridgeService.getInstance();
        if (svc != null) {
            svc.triggerReconnect();
            svc.refreshForecasts();
        }
    }

    @Override public void refreshForecasts() {
        WallpadBridgeService svc = WallpadBridgeService.getInstance();
        if (svc != null) svc.refreshForecasts();
    }

    @Override public void setStandbyTimeout(int sec) {
        WallpadBridgeService svc = WallpadBridgeService.getInstance();
        if (svc != null) svc.setStandbyTimeoutSec(sec);
    }

    @Override public void setBrightnessPrefs(int dayPct, int nightPct) {
        WallpadBridgeService svc = WallpadBridgeService.getInstance();
        if (svc != null) svc.setBrightnessPrefs(dayPct, nightPct);
    }

    @Override public void setSleepMode(String mode) {
        WallpadBridgeService svc = WallpadBridgeService.getInstance();
        if (svc != null) svc.setSleepMode(mode);
    }

    @Override public void setVoicePrefs(boolean enabled, boolean quietNight) {
        WallpadBridgeService svc = WallpadBridgeService.getInstance();
        if (svc != null) svc.setVoicePrefs(enabled, quietNight);
    }

    @Override public void setVoiceProfile(String voice) {
        WallpadBridgeService svc = WallpadBridgeService.getInstance();
        if (svc != null) svc.setVoiceProfile(voice);
    }

    @Override public void testVoiceAlert() {
        WallpadBridgeService svc = WallpadBridgeService.getInstance();
        if (svc != null) svc.testVoiceAlert();
    }

    @Override public boolean launchApp(String packageName) {
        try {
            Intent launch = getPackageManager().getLaunchIntentForPackage(packageName);
            if (launch == null && "com.commax.settings".equals(packageName)) {
                launch = getPackageManager().getLaunchIntentForPackage("com.android.settings");
            }
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(launch);
                return true;
            }
        } catch (Exception e) {
            Log.w(TAG, "launchApp failed: " + packageName, e);
        }
        return false;
    }

    @Override public void checkAppUpdateNow() {
        WallpadBridgeService svc = WallpadBridgeService.getInstance();
        if (svc != null) svc.checkAppUpdateNow();
    }

    @Override public void installAppUpdateNow() {
        WallpadBridgeService svc = WallpadBridgeService.getInstance();
        if (svc != null) svc.installAppUpdateNow();
    }

    @Override public String regenerateSetupPin() {
        WallpadBridgeService svc = WallpadBridgeService.getInstance();
        return svc != null ? svc.regenerateSetupPin() : "------";
    }

    @Override public String resetConfigToDefaults() {
        WallpadBridgeService svc = WallpadBridgeService.getInstance();
        return svc != null ? svc.resetConfigToDefaults() : "------";
    }

    @Override public void setAutoUpdateEnabled(boolean enabled) {
        WallpadBridgeService svc = WallpadBridgeService.getInstance();
        if (svc != null) svc.setAutoUpdateEnabled(enabled);
    }

    @Override public void setRemoteDoorUnlockEnabled(boolean enabled) {
        WallpadBridgeService svc = WallpadBridgeService.getInstance();
        if (svc != null) svc.setRemoteDoorUnlockEnabled(enabled);
    }

    @Override public void setStandbyMode(boolean standby) {
        WallpadBridgeService svc = WallpadBridgeService.getInstance();
        if (svc != null) svc.setStandbyMode(standby);
    }

    @Override public void sendPendingCrashReport() {
        WallpadBridgeService svc = WallpadBridgeService.getInstance();
        if (svc == null) return;
        svc.sendPendingCrashReport(new CrashReporter.SendCallback() {
            @Override
            public void onComplete(final boolean ok, final String message) {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (stateModel != null && canvasView != null) {
                            stateModel.showToast(message, !ok);
                            canvasView.onStateUpdated();
                        }
                    }
                });
            }
        });
    }

    @Override public void dismissPendingCrashReport() {
        WallpadBridgeService svc = WallpadBridgeService.getInstance();
        if (svc != null) svc.dismissPendingCrashReport();
    }

    @Override public ThemePackManager.ThemePack getActiveThemePack() {
        WallpadBridgeService svc = WallpadBridgeService.getInstance();
        return svc != null ? svc.getActiveThemePack() : null;
    }

    @Override public boolean setThemePack(String themeId) {
        WallpadBridgeService svc = WallpadBridgeService.getInstance();
        return svc != null && svc.activateThemePack(themeId);
    }
}
