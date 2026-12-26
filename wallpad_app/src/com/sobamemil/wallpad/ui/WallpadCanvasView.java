package com.sobamemil.wallpad.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.os.SystemClock;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;

import com.sobamemil.wallpad.Config;
import com.sobamemil.wallpad.ThemePackManager;

import org.json.JSONObject;

import java.io.File;
import java.util.Calendar;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Pure-native 7-child FrameLayout DisplayList host replacing monolithic full-screen redraws:
 * - Child 0: TopBarSurfaceView (1920x82)
 * - Children 1..5: TabSurfaceView[0..4] (1920x998 at y=82, INVISIBLE when inactive to keep HWUI DisplayList)
 * - Child 6: OverlaySurfaceView (1920x1080, INVISIBLE when no modal/standby/sleep/banner/toast)
 */
public final class WallpadCanvasView extends FrameLayout {
    private static final String TAG = "WallpadPerf";
    private static final int TOP_BAR_H = 82;

    public interface ElevatorCallback {
        void onResult(boolean ok);
    }

    public interface ActionDelegate {
        void onUserTouch(long yieldGlMs);
        void onSyncScene(WallpadStateModel.WeatherFx fx, String glMode);
        void onApplyBrightness(boolean isSleep, String sleepMode, int dayPct, int nightPct, boolean isNight);
        boolean pamCommand(String rootUuid, String subUuid, String sort, String value);
        boolean callHaService(String domain, String service, String dataJson);
        void callElevatorAsync(boolean isUp, ElevatorCallback cb);
        boolean openLobbyDoor();
        boolean openFrontDoor();
        void monitorFrontDoor();
        void dismissCall();
        boolean openVideoCall();
        void dismissAlert();
        void rescanVisitors();
        void reconnectAll();
        void refreshForecasts();
        void setStandbyTimeout(int sec);
        void setBrightnessPrefs(int dayPct, int nightPct);
        void setSleepMode(String mode);
        void setVoicePrefs(boolean enabled, boolean quietNight);
        void setVoiceProfile(String voice);
        void testVoiceAlert();
        boolean launchApp(String packageName);
        void checkAppUpdateNow();
        void installAppUpdateNow();
        String regenerateSetupPin();
        String resetConfigToDefaults();
        void setAutoUpdateEnabled(boolean enabled);
        void setRemoteDoorUnlockEnabled(boolean enabled);
        void setStandbyMode(boolean standby);
        void sendPendingCrashReport();
        void dismissPendingCrashReport();
        ThemePackManager.ThemePack getActiveThemePack();
        boolean setThemePack(String themeId);
    }

    private final WallpadStateModel st;
    private final WallpadTheme th;
    private final NativeArtCache art;
    private final NativeIcons icons = new NativeIcons();
    private final WallpadTabRenderer tabRenderer = new WallpadTabRenderer();
    private final WallpadModalRenderer modalRenderer = new WallpadModalRenderer();

    private final TopBarSurfaceView topBarView;
    private final TabSurfaceView[] tabViews = new TabSurfaceView[WallpadStateModel.TAB_ORDER.length];
    private final HomeLightsSurfaceView homeLightsView;
    private final OverlaySurfaceView overlayView;
    private final Calendar sigCal = Calendar.getInstance();

    private ActionDelegate delegate;
    private String prewarmedPack;
    private boolean prewarmedNight;
    private Bitmap customHeroBitmap = null;
    private String customHeroKey = "";
    private ExecutorService heroExec;
    private final android.os.Handler mainHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    private boolean logNextDrawMs = false;
    private String pendingSwitchLogTab = "";

    public WallpadCanvasView(Context ctx, WallpadStateModel stateModel) {
        super(ctx);
        this.st = stateModel;
        this.th = new WallpadTheme(ctx.getAssets());
        this.art = new NativeArtCache(ctx.getAssets(), this::onArtworkReady);
        setWillNotDraw(true);
        setClickable(false);
        setFocusable(false);

        topBarView = new TopBarSurfaceView(ctx);
        addView(topBarView, new FrameLayout.LayoutParams(1920, TOP_BAR_H));

        homeLightsView = new HomeLightsSurfaceView(ctx);
        for (int i = 0; i < WallpadStateModel.TAB_ORDER.length; i++) {
            TabSurfaceView tv = new TabSurfaceView(ctx, i, WallpadStateModel.TAB_ORDER[i]);
            tabViews[i] = tv;
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(1920, 1080 - TOP_BAR_H);
            lp.topMargin = TOP_BAR_H;
            tv.setVisibility(i == 0 ? View.VISIBLE : View.INVISIBLE);
            addView(tv, lp);
            if (i == 0) {
                FrameLayout.LayoutParams hlp = new FrameLayout.LayoutParams(
                        WallpadTabRenderer.HOME_LIGHTS_R - WallpadTabRenderer.HOME_LIGHTS_L,
                        WallpadTabRenderer.HOME_LIGHTS_B - WallpadTabRenderer.HOME_LIGHTS_T);
                hlp.leftMargin = WallpadTabRenderer.HOME_LIGHTS_L;
                hlp.topMargin = WallpadTabRenderer.HOME_LIGHTS_T;
                homeLightsView.setVisibility(View.VISIBLE);
                addView(homeLightsView, hlp);
            }
        }

        overlayView = new OverlaySurfaceView(ctx);
        overlayView.setVisibility(View.INVISIBLE);
        addView(overlayView, new FrameLayout.LayoutParams(1920, 1080));
    }

    private void onArtworkReady() {
        for (TabSurfaceView tab : tabViews) tab.hasDrawnSig = false;
        homeLightsView.hasDrawnSig = false;
        refreshVisibleSurfaces(currentMinuteKey());
    }

    public void setActionDelegate(ActionDelegate d) {
        this.delegate = d;
    }

    public void trimMemory() {
        art.trimMemory();
        th.recycleClockSprites();
        recycleCustomHeroBitmap();
        for (int i = 0; i < tabViews.length; i++) {
            tabViews[i].hasDrawnSig = false;
        }
        homeLightsView.hasDrawnSig = false;
        topBarView.hasDrawnSig = false;
        overlayView.hasDrawnSig = false;
        syncChildVisibility();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        art.attach();
        onStateUpdated();
    }

    @Override
    protected void onDetachedFromWindow() {
        art.detach();
        prewarmedPack = null;
        recycleCustomHeroBitmap();
        if (heroExec != null) {
            heroExec.shutdownNow();
            heroExec = null;
        }
        super.onDetachedFromWindow();
    }

    private void recycleCustomHeroBitmap() {
        customHeroKey = "";
        if (customHeroBitmap != null) {
            if (!customHeroBitmap.isRecycled()) customHeroBitmap.recycle();
            customHeroBitmap = null;
        }
    }

    private void syncCustomHeroBitmap(ThemePackManager.ThemePack pack, boolean night) {
        final File target = pack == null ? null : (night
                ? (pack.heroNightFile != null ? pack.heroNightFile : pack.heroDayFile)
                : (pack.heroDayFile != null ? pack.heroDayFile : pack.heroNightFile));
        final String key = (pack == null || target == null)
                ? ""
                : (pack.id + "|" + (night ? "n" : "d") + "|" + target.getAbsolutePath() + ":" + target.lastModified());
        if (key.equals(customHeroKey)) return;
        customHeroKey = key;
        if (target == null) {
            if (customHeroBitmap != null) {
                if (!customHeroBitmap.isRecycled()) customHeroBitmap.recycle();
                customHeroBitmap = null;
            }
            return;
        }
        if (heroExec == null) heroExec = Executors.newSingleThreadExecutor();
        heroExec.execute(new Runnable() {
            @Override
            public void run() {
                Bitmap decoded = decodeHeroFileBounded(target, 1920, 1080);
                final Bitmap result = decoded;
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (key != customHeroKey) {
                            if (result != null && !result.isRecycled()) result.recycle();
                            return;
                        }
                        Bitmap prev = customHeroBitmap;
                        customHeroBitmap = result;
                        if (prev != null && prev != result && !prev.isRecycled()) prev.recycle();
                        tabViews[0].hasDrawnSig = false;
                        overlayView.hasDrawnSig = false;
                        syncThemeAndScene();
                        refreshVisibleSurfaces(currentMinuteKey());
                    }
                });
            }
        });
    }

    private static Bitmap decodeHeroFileBounded(File file, int maxW, int maxH) {
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(file.getAbsolutePath(), bounds);
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
            int sample = 1;
            while ((bounds.outWidth / sample) > maxW || (bounds.outHeight / sample) > maxH) {
                sample *= 2;
            }
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            opts.inPreferredConfig = Bitmap.Config.RGB_565;
            opts.inScaled = false;
            return BitmapFactory.decodeFile(file.getAbsolutePath(), opts);
        } catch (Throwable t) {
            return null;
        }
    }

    private int currentMinuteKey() {
        sigCal.setTimeInMillis(System.currentTimeMillis());
        return sigCal.get(Calendar.HOUR_OF_DAY) * 60 + sigCal.get(Calendar.MINUTE);
    }

    private static int tabIndexOf(String tabName) {
        for (int i = 0; i < WallpadStateModel.TAB_ORDER.length; i++) {
            if (WallpadStateModel.TAB_ORDER[i].equals(tabName)) return i;
        }
        return 0;
    }

    private boolean overlayNeeded() {
        return st.sleepActive
                || st.standbyActive
                || st.activeModal != WallpadStateModel.MODAL_NONE
                || st.isCallActive()
                || st.activeEventAlert() != null
                || st.hasActiveToast();
    }

    private static void setSurfaceShown(View v, boolean shown, boolean hasDrawn) {
        if (shown) {
            if (v.getVisibility() != View.VISIBLE) v.setVisibility(View.VISIBLE);
            if (v.getTranslationX() != 0f) v.setTranslationX(0f);
            if (v.getAlpha() != 1f) v.setAlpha(1f);
        } else if (!hasDrawn) {
            if (v.getVisibility() != View.INVISIBLE) v.setVisibility(View.INVISIBLE);
        } else {
            if (v.getVisibility() != View.VISIBLE) v.setVisibility(View.VISIBLE);
            if (v.getTranslationX() != 4096f) v.setTranslationX(4096f);
            if (v.getAlpha() != 0f) v.setAlpha(0f);
        }
    }

    private void syncChildVisibility() {
        boolean fullscreenOverlay = st.sleepActive || st.standbyActive;
        int activeIdx = tabIndexOf(st.activeTab);
        setSurfaceShown(topBarView, !fullscreenOverlay, topBarView.hasDrawnSig);
        for (int i = 0; i < tabViews.length; i++) {
            boolean wantShown = (!fullscreenOverlay && i == activeIdx);
            setSurfaceShown(tabViews[i], wantShown, tabViews[i].hasDrawnSig);
            if (!wantShown) tabViews[i].clearPressed();
        }
        boolean showHomeLights = (!fullscreenOverlay && activeIdx == 0);
        setSurfaceShown(homeLightsView, showHomeLights, homeLightsView.hasDrawnSig);
        if (!showHomeLights) homeLightsView.clearPressed();

        int ovVis = overlayNeeded() ? View.VISIBLE : View.INVISIBLE;
        if (overlayView.getVisibility() != ovVis) {
            overlayView.setVisibility(ovVis);
            if (ovVis == View.INVISIBLE) {
                overlayView.clearPressed();
                overlayView.hasDrawnSig = false;
            }
        }
    }

    private void refreshVisibleSurfaces(int mKey) {
        syncChildVisibility();
        if (st.sleepActive || st.standbyActive) {
            overlayView.invalidateIfDirty(mKey);
            return;
        }
        topBarView.invalidateIfDirty(mKey);
        int activeIdx = tabIndexOf(st.activeTab);
        tabViews[activeIdx].invalidateIfDirty(mKey);
        if (activeIdx == 0) {
            homeLightsView.invalidateIfDirty();
        }
        if (overlayView.getVisibility() == View.VISIBLE) {
            overlayView.invalidate();
        }
    }

    public void syncThemeAndScene() {
        String eff = st.resolveEffectiveTheme();
        boolean night = "night".equals(eff);
        st.effTheme = eff;
        ThemePackManager.ThemePack pack = Config.FEATURE_THEME_PACKS && delegate != null ? delegate.getActiveThemePack() : null;
        String activePackId = pack != null ? pack.id : Config.DEFAULT_THEME_PACK;
        if (th.isNight != night || !activePackId.equals(th.activePackId)) {
            th.applyThemePack(pack, night);
        }
        if (Config.FEATURE_THEME_PACKS && isAttachedToWindow()) syncCustomHeroBitmap(pack, night);

        if (night != prewarmedNight || !activePackId.equals(prewarmedPack)) {
            boolean hadPrevTheme = prewarmedPack != null;
            prewarmedPack = activePackId;
            prewarmedNight = night;
            if (hadPrevTheme) {
                art.trimMemory();
                topBarView.hasDrawnSig = false;
                for (int i = 0; i < tabViews.length; i++) {
                    tabViews[i].hasDrawnSig = false;
                    if (i != tabIndexOf(st.activeTab)) {
                        tabViews[i].setVisibility(View.INVISIBLE);
                    }
                }
                homeLightsView.hasDrawnSig = false;
                if (tabIndexOf(st.activeTab) != 0) {
                    homeLightsView.setVisibility(View.INVISIBLE);
                }
                overlayView.hasDrawnSig = false;
            }
            if (!th.hideDefaultArt) {
                art.prewarmAllCardsAsync(night, th);
            }
        }

        WallpadStateModel.WeatherFx fx = st.resolveWeatherFx(eff);
        String glMode = "hidden";
        boolean hasCustomHero = (customHeroBitmap != null && !customHeroBitmap.isRecycled());
        if (!hasCustomHero && !st.sleepActive && st.activeModal == WallpadStateModel.MODAL_NONE) {
            if (st.standbyActive) glMode = "standby";
            else if ("home".equals(st.activeTab)) glMode = "hero";
        }
        if (delegate != null) {
            delegate.onSyncScene(fx, glMode);
            JSONObject conn = st.connObj();
            int dayB = conn != null ? conn.optInt("dayBrightnessPct", 100) : 100;
            int nightB = conn != null ? conn.optInt("nightBrightnessPct", 65) : 65;
            delegate.onApplyBrightness(st.sleepActive, st.getSleepModePref(), dayB, nightB, night);
        }
    }

    public void onStateUpdated() {
        syncThemeAndScene();
        refreshVisibleSurfaces(currentMinuteKey());
    }

    public void onMinuteTick(int minuteKey) {
        syncThemeAndScene();
        refreshVisibleSurfaces(minuteKey);
    }

    public void onToastExpired() {
        syncChildVisibility();
        if (overlayView.getVisibility() == View.VISIBLE) {
            if (st.sleepActive || st.standbyActive) {
                overlayView.invalidateIfDirty(currentMinuteKey());
            } else {
                overlayView.invalidate();
            }
        }
    }

    public void switchTab(String tabName) {
        if (tabName == null || tabName.isEmpty()) return;
        if ("standby".equals(tabName)) { enterStandby(); return; }
        if ("wake".equals(tabName)) { exitStandby(); tabName = "home"; }
        if (tabName.equals(st.activeTab) && !st.standbyActive) return;

        long t0 = SystemClock.elapsedRealtimeNanos();
        int nextIdx = tabIndexOf(tabName);
        st.activeTab = WallpadStateModel.TAB_ORDER[nextIdx];
        if (nextIdx == 0) st.flushPendingHomePromotions();
        syncThemeAndScene();

        int mKey = currentMinuteKey();
        TabSurfaceView nextView = tabViews[nextIdx];
        boolean dirty = nextView.isDirtyFor(mKey);
        boolean lightsDirty = (nextIdx == 0) && homeLightsView.isDirtyFor();
        syncChildVisibility();

        if (dirty) {
            pendingSwitchLogTab = st.activeTab;
            logNextDrawMs = true;
            nextView.invalidate();
        }
        if (lightsDirty) {
            homeLightsView.invalidate();
        }
        topBarView.invalidateIfDirty(mKey);
        if (overlayView.getVisibility() == View.VISIBLE) {
            overlayView.invalidate();
        }
        float swMs = (SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000f;
        Log.d(TAG, String.format("NATIVE_TAB_SWITCH tab=%s dirty=%b switch_ms=%.2f", st.activeTab, dirty || lightsDirty, swMs));
    }

    public void enterStandby() {
        if (st.sleepActive) exitSleepMode(false);
        st.standbyActive = true;
        st.activeModal = WallpadStateModel.MODAL_NONE;
        if (delegate != null) delegate.setStandbyMode(true);
        syncThemeAndScene();
        syncChildVisibility();
        overlayView.invalidate();
    }

    public void exitStandby() {
        if (!st.standbyActive) return;
        st.standbyActive = false;
        st.lastWakeMs = System.currentTimeMillis();
        st.touchInteraction();
        if (delegate != null) delegate.setStandbyMode(st.sleepActive);
        syncThemeAndScene();
        refreshVisibleSurfaces(currentMinuteKey());
    }

    public void enterSleepMode(String mode) {
        String m = (mode != null && !mode.isEmpty()) ? mode : st.getSleepModePref();
        if ("off".equals(m)) return;
        st.sleepActive = true;
        st.lastSleepMode = m;
        st.activeModal = WallpadStateModel.MODAL_NONE;
        if (delegate != null) delegate.setStandbyMode(true);
        syncThemeAndScene();
        syncChildVisibility();
        overlayView.invalidate();
    }

    public void exitSleepMode(boolean wakeToHome) {
        if (!st.sleepActive) return;
        st.sleepActive = false;
        st.lastSleepMode = "";
        st.lastBrightKey = "";
        st.lastWakeMs = System.currentTimeMillis();
        st.touchInteraction();
        if (wakeToHome) st.standbyActive = false;
        if (delegate != null) delegate.setStandbyMode(st.standbyActive);
        syncThemeAndScene();
        refreshVisibleSurfaces(currentMinuteKey());
    }

    // ==================== CHILD SURFACE VIEWS ====================

    private final class TopBarSurfaceView extends View {
        private final WallpadHitPool hits = new WallpadHitPool();
        private final Rect pressedRect = new Rect();
        private int pressedIdx = -1;
        private int downHitIdx = -1;
        private boolean consumedDown = false;
        private long drawnSig = 0L;
        private boolean hasDrawnSig = false;

        TopBarSurfaceView(Context ctx) {
            super(ctx);
            setClickable(true);
            setFocusable(false);
        }

        void invalidateIfDirty(int mKey) {
            long sig = st.computeTopBarSig(mKey);
            if (!hasDrawnSig || sig != drawnSig || pressedIdx >= 0) {
                invalidate();
            }
        }

        @Override
        public boolean hasOverlappingRendering() {
            return false;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            hits.reset();
            tabRenderer.drawTopBar(canvas, th, icons, st, hits, pressedIdx);
            drawnSig = st.computeTopBarSig(currentMinuteKey());
            hasDrawnSig = true;
        }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            if (ev == null || getAlpha() <= 0f || getTranslationX() != 0f) return false;
            int action = ev.getActionMasked();
            int x = Math.round(ev.getX());
            int y = Math.round(ev.getY());

            if (action == MotionEvent.ACTION_DOWN) {
                st.touchInteraction();
                if (delegate != null) delegate.onUserTouch(120L);
                consumedDown = false;
                int idx = hits.hitTest(x, y);
                if (idx >= 0) {
                    WallpadHitPool.HitBox h = hits.items[idx];
                    if (h.instantOnDown) {
                        consumedDown = true;
                        pressedIdx = -1;
                        dispatchHit(h);
                        return true;
                    }
                    if (h.pressable) {
                        pressedIdx = idx;
                        pressedRect.set(Math.max(0, h.left - 4), Math.max(0, h.top - 4),
                                Math.min(1920, h.right + 8), Math.min(TOP_BAR_H, h.bottom + 8));
                        invalidate(pressedRect);
                        return true;
                    }
                }
                return true;
            }
            if (action == MotionEvent.ACTION_MOVE) {
                if (consumedDown) return true;
                if (pressedIdx >= 0) {
                    WallpadHitPool.HitBox h = hits.items[pressedIdx];
                    if (x < h.left - 36 || x > h.right + 36 || y < h.top - 36 || y > h.bottom + 36) {
                        pressedIdx = -1;
                        invalidate(pressedRect);
                    }
                }
                return true;
            }
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                if (consumedDown) {
                    consumedDown = false;
                    return true;
                }
                int heldIdx = pressedIdx;
                if (pressedIdx >= 0) {
                    pressedIdx = -1;
                    invalidate(pressedRect);
                }
                if (action == MotionEvent.ACTION_UP && heldIdx >= 0 && heldIdx < hits.count) {
                    dispatchHit(hits.items[heldIdx]);
                }
                return true;
            }
            return super.onTouchEvent(ev);
        }
    }

    private final class TabSurfaceView extends View {
        final int tabIndex;
        final String tabKey;
        private final WallpadHitPool hits = new WallpadHitPool();
        private final Rect pressedRect = new Rect();
        private int pressedIdx = -1;
        private int downHitIdx = -1;
        private boolean consumedDown = false;
        private boolean trackingStageSwipe = false;
        private boolean swiping = false;
        private float startX = 0f;
        private float startY = 0f;
        private long drawnSig = 0L;
        boolean hasDrawnSig = false;

        TabSurfaceView(Context ctx, int tabIndex, String tabKey) {
            super(ctx);
            this.tabIndex = tabIndex;
            this.tabKey = tabKey;
            setClickable(true);
            setFocusable(false);
        }

        void clearPressed() {
            pressedIdx = -1;
            downHitIdx = -1;
            swiping = false;
            trackingStageSwipe = false;
            consumedDown = false;
        }

        boolean isDirtyFor(int mKey) {
            return !hasDrawnSig || st.computeTabSig(tabKey, mKey) != drawnSig;
        }

        void invalidateIfDirty(int mKey) {
            if (isDirtyFor(mKey)) {
                invalidate();
            }
        }

        @Override
        public boolean hasOverlappingRendering() {
            return false;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            long t0 = Log.isLoggable(TAG, Log.DEBUG) ? SystemClock.elapsedRealtimeNanos() : 0L;
            hits.reset();
            canvas.save();
            canvas.translate(0f, -TOP_BAR_H);
            if (tabIndex == 0) {
                tabRenderer.drawHomeTab(canvas, th, art, icons, st, hits, pressedIdx, customHeroBitmap);
            } else if (tabIndex == 1) {
                tabRenderer.drawLightsTab(canvas, th, art, icons, st, hits, pressedIdx);
            } else if (tabIndex == 2) {
                tabRenderer.drawClimateTab(canvas, th, art, icons, st, hits, pressedIdx);
            } else if (tabIndex == 3) {
                tabRenderer.drawEntryTab(canvas, th, art, icons, st, hits, pressedIdx);
            } else {
                tabRenderer.drawEnergyTab(canvas, th, art, icons, st, hits, pressedIdx);
            }
            canvas.restore();
            drawnSig = st.computeTabSig(tabKey, currentMinuteKey());
            hasDrawnSig = true;

            boolean expected = (logNextDrawMs && tabKey.equals(pendingSwitchLogTab));
            if (expected) {
                logNextDrawMs = false;
            }
            if (t0 == 0L) return;
            float drawMs = (SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000f;
            Log.d(TAG, String.format("NATIVE_TAB_DRAW tab=%s expected=%b draw_ms=%.2f", tabKey, expected, drawMs));
        }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            if (ev == null || getAlpha() <= 0f || getTranslationX() != 0f) return false;
            int action = ev.getActionMasked();
            int x = Math.round(ev.getX());
            int yScreen = Math.round(ev.getY()) + TOP_BAR_H;

            if (action == MotionEvent.ACTION_DOWN) {
                st.touchInteraction();
                if (delegate != null) delegate.onUserTouch(120L);
                consumedDown = false;
                downHitIdx = -1;
                swiping = false;
                trackingStageSwipe = (!st.standbyActive && !st.sleepActive && st.activeModal == WallpadStateModel.MODAL_NONE);
                startX = ev.getX();
                startY = ev.getY();

                int idx = hits.hitTest(x, yScreen);
                if (idx >= 0) {
                    WallpadHitPool.HitBox h = hits.items[idx];
                    if (h.instantOnDown) {
                        consumedDown = true;
                        pressedIdx = -1;
                        dispatchHit(h);
                        return true;
                    }
                    downHitIdx = idx;
                    if (h.pressable) {
                        pressedIdx = idx;
                        pressedRect.set(
                                Math.max(0, h.left - 4),
                                Math.max(0, h.top - TOP_BAR_H - 4),
                                Math.min(1920, h.right + 8),
                                Math.min(1080 - TOP_BAR_H, h.bottom - TOP_BAR_H + 8));
                        invalidate(pressedRect);
                    }
                    return true;
                }
                return true;
            }

            if (action == MotionEvent.ACTION_MOVE) {
                if (consumedDown) return true;
                float dx = ev.getX() - startX;
                float dy = ev.getY() - startY;
                if (!swiping && trackingStageSwipe && Math.abs(dx) >= 75f && Math.abs(dx) > Math.abs(dy) * 1.4f) {
                    swiping = true;
                    downHitIdx = -1;
                    if (pressedIdx >= 0) {
                        pressedIdx = -1;
                        invalidate(pressedRect);
                    }
                    return true;
                }
                if (downHitIdx >= 0) {
                    WallpadHitPool.HitBox h = hits.items[downHitIdx];
                    if (x < h.left - 36 || x > h.right + 36 || yScreen < h.top - 36 || yScreen > h.bottom + 36) {
                        downHitIdx = -1;
                        if (pressedIdx >= 0) {
                            pressedIdx = -1;
                            invalidate(pressedRect);
                        }
                    }
                }
                return true;
            }

            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                if (consumedDown) {
                    consumedDown = false;
                    downHitIdx = -1;
                    return true;
                }
                int tapIdx = downHitIdx;
                downHitIdx = -1;
                if (pressedIdx >= 0) {
                    pressedIdx = -1;
                    invalidate(pressedRect);
                }
                if (action == MotionEvent.ACTION_UP) {
                    float dx = ev.getX() - startX;
                    if (swiping && Math.abs(dx) >= 75f) {
                        java.util.List<String> vis = st.getVisibleTabs();
                        int curPos = vis.indexOf(tabKey);
                        int nxt = curPos + (dx < 0 ? 1 : -1);
                        if (curPos >= 0 && nxt >= 0 && nxt < vis.size()) {
                            switchTab(vis.get(nxt));
                        }
                    } else if (tapIdx >= 0 && tapIdx < hits.count) {
                        dispatchHit(hits.items[tapIdx]);
                    }
                }
                swiping = false;
                trackingStageSwipe = false;
                return true;
            }
            return super.onTouchEvent(ev);
        }
    }

    private final class HomeLightsSurfaceView extends View {
        private static final int W = WallpadTabRenderer.HOME_LIGHTS_R - WallpadTabRenderer.HOME_LIGHTS_L;
        private static final int H = WallpadTabRenderer.HOME_LIGHTS_B - WallpadTabRenderer.HOME_LIGHTS_T;
        private final WallpadHitPool hits = new WallpadHitPool();
        private final Rect pressedRect = new Rect();
        private int pressedIdx = -1;
        private int downHitIdx = -1;
        private boolean consumedDown = false;
        private boolean trackingStageSwipe = false;
        private boolean swiping = false;
        private float startX = 0f;
        private float startY = 0f;
        private long drawnSig = 0L;
        boolean hasDrawnSig = false;

        HomeLightsSurfaceView(Context ctx) {
            super(ctx);
            setClickable(true);
            setFocusable(false);
        }

        void clearPressed() {
            pressedIdx = -1;
            downHitIdx = -1;
            swiping = false;
            trackingStageSwipe = false;
            consumedDown = false;
        }

        boolean isDirtyFor() {
            return !hasDrawnSig || st.computeHomeLightsSig() != drawnSig;
        }

        void invalidateIfDirty() {
            if (isDirtyFor()) {
                invalidate();
            }
        }

        @Override
        public boolean hasOverlappingRendering() {
            return false;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            long t0 = Log.isLoggable(TAG, Log.DEBUG) ? SystemClock.elapsedRealtimeNanos() : 0L;
            hits.reset();
            canvas.save();
            canvas.translate(-WallpadTabRenderer.HOME_LIGHTS_L, -WallpadTabRenderer.HOME_LIGHTS_T);
            tabRenderer.drawHomeLightsSection(canvas, th, art, icons, st, hits, pressedIdx);
            canvas.restore();
            drawnSig = st.computeHomeLightsSig();
            hasDrawnSig = true;
            if (t0 == 0L) return;
            float drawMs = (SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000f;
            Log.d(TAG, String.format("NATIVE_HOME_LIGHTS_DRAW draw_ms=%.2f", drawMs));
        }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            if (ev == null || getAlpha() <= 0f || getTranslationX() != 0f) return false;
            int action = ev.getActionMasked();
            int xScreen = Math.round(ev.getX()) + WallpadTabRenderer.HOME_LIGHTS_L;
            int yScreen = Math.round(ev.getY()) + WallpadTabRenderer.HOME_LIGHTS_T;

            if (action == MotionEvent.ACTION_DOWN) {
                st.touchInteraction();
                if (delegate != null) delegate.onUserTouch(120L);
                consumedDown = false;
                downHitIdx = -1;
                swiping = false;
                trackingStageSwipe = (!st.standbyActive && !st.sleepActive && st.activeModal == WallpadStateModel.MODAL_NONE);
                startX = ev.getX();
                startY = ev.getY();

                int idx = hits.hitTest(xScreen, yScreen);
                if (idx >= 0) {
                    WallpadHitPool.HitBox h = hits.items[idx];
                    if (h.instantOnDown) {
                        consumedDown = true;
                        pressedIdx = -1;
                        dispatchHit(h);
                        return true;
                    }
                    downHitIdx = idx;
                    if (h.pressable) {
                        pressedIdx = idx;
                        pressedRect.set(
                                Math.max(0, h.left - WallpadTabRenderer.HOME_LIGHTS_L - 4),
                                Math.max(0, h.top - WallpadTabRenderer.HOME_LIGHTS_T - 4),
                                Math.min(W, h.right - WallpadTabRenderer.HOME_LIGHTS_L + 8),
                                Math.min(H, h.bottom - WallpadTabRenderer.HOME_LIGHTS_T + 8));
                        invalidate(pressedRect);
                    }
                    return true;
                }
                return true;
            }

            if (action == MotionEvent.ACTION_MOVE) {
                if (consumedDown) return true;
                float dx = ev.getX() - startX;
                float dy = ev.getY() - startY;
                if (!swiping && trackingStageSwipe && Math.abs(dx) >= 75f && Math.abs(dx) > Math.abs(dy) * 1.4f) {
                    swiping = true;
                    downHitIdx = -1;
                    if (pressedIdx >= 0) {
                        pressedIdx = -1;
                        invalidate(pressedRect);
                    }
                    return true;
                }
                if (downHitIdx >= 0) {
                    WallpadHitPool.HitBox h = hits.items[downHitIdx];
                    if (xScreen < h.left - 36 || xScreen > h.right + 36 || yScreen < h.top - 36 || yScreen > h.bottom + 36) {
                        downHitIdx = -1;
                        if (pressedIdx >= 0) {
                            pressedIdx = -1;
                            invalidate(pressedRect);
                        }
                    }
                }
                return true;
            }

            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                if (consumedDown) {
                    consumedDown = false;
                    downHitIdx = -1;
                    return true;
                }
                int tapIdx = downHitIdx;
                downHitIdx = -1;
                if (pressedIdx >= 0) {
                    pressedIdx = -1;
                    invalidate(pressedRect);
                }
                if (action == MotionEvent.ACTION_UP) {
                    float dx = ev.getX() - startX;
                    if (swiping && Math.abs(dx) >= 75f) {
                        java.util.List<String> vis = st.getVisibleTabs();
                        if (dx < 0f && vis.size() > 1) {
                            switchTab(vis.get(1));
                        }
                    } else if (tapIdx >= 0 && tapIdx < hits.count) {
                        dispatchHit(hits.items[tapIdx]);
                    }
                }
                swiping = false;
                trackingStageSwipe = false;
                return true;
            }
            return super.onTouchEvent(ev);
        }
    }

    private final class OverlaySurfaceView extends View {
        private final WallpadHitPool hits = new WallpadHitPool();
        private final Rect pressedRect = new Rect();
        private int pressedIdx = -1;
        private int downHitIdx = -1;
        private boolean consumedDown = false;
        private long drawnSig = 0L;
        boolean hasDrawnSig = false;

        OverlaySurfaceView(Context ctx) {
            super(ctx);
            setClickable(true);
            setFocusable(false);
        }

        void clearPressed() {
            pressedIdx = -1;
            consumedDown = false;
        }

        void invalidateIfDirty(int mKey) {
            if (st.sleepActive || st.standbyActive) {
                long sig = st.computeStandbyOverlaySig(mKey);
                if (!hasDrawnSig || sig != drawnSig || pressedIdx >= 0) {
                    invalidate();
                }
            } else {
                invalidate();
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            hits.reset();
            if (st.sleepActive) {
                tabRenderer.drawSleepOverlay(canvas, th, art, icons, st, hits);
            } else if (st.standbyActive) {
                tabRenderer.drawStandbyOverlay(canvas, th, st, hits, customHeroBitmap);
                modalRenderer.drawBanners(canvas, th, icons, st, hits, pressedIdx);
            } else {
                // When a modal covers Home and GL hides, fill HERO_INNER so zero hole shows through
                if (st.activeModal != WallpadStateModel.MODAL_NONE && "home".equals(st.activeTab)) {
                    th.fillPaint.setColor(th.bgCanvas);
                    canvas.drawRect(WallpadTabRenderer.HERO_INNER_L, WallpadTabRenderer.HERO_INNER_T,
                            WallpadTabRenderer.HERO_INNER_R, WallpadTabRenderer.HERO_INNER_B, th.fillPaint);
                }
                modalRenderer.drawBanners(canvas, th, icons, st, hits, pressedIdx);
                modalRenderer.drawModal(canvas, th, art, icons, st, hits, pressedIdx);
            }
            modalRenderer.drawToast(canvas, th, st);
            if (st.sleepActive || st.standbyActive) {
                drawnSig = st.computeStandbyOverlaySig(currentMinuteKey());
                hasDrawnSig = true;
            } else {
                hasDrawnSig = false;
            }
        }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            if (ev == null) return false;
            int action = ev.getActionMasked();
            int x = Math.round(ev.getX());
            int y = Math.round(ev.getY());
            boolean modalBlocking = st.sleepActive || st.standbyActive || st.activeModal != WallpadStateModel.MODAL_NONE;

            if (action == MotionEvent.ACTION_DOWN) {
                int idx = hits.hitTest(x, y);
                if (!modalBlocking && idx < 0) {
                    return false;
                }
                st.touchInteraction();
                if (delegate != null) delegate.onUserTouch(120L);
                consumedDown = false;
                if (idx >= 0) {
                    WallpadHitPool.HitBox h = hits.items[idx];
                    if (h.instantOnDown) {
                        consumedDown = true;
                        pressedIdx = -1;
                        dispatchHit(h);
                        return true;
                    }
                    if (h.pressable) {
                        pressedIdx = idx;
                        pressedRect.set(Math.max(0, h.left - 4), Math.max(0, h.top - 4),
                                Math.min(1920, h.right + 8), Math.min(1080, h.bottom + 8));
                        invalidate(pressedRect);
                        return true;
                    }
                }
                return true;
            }

            if (action == MotionEvent.ACTION_MOVE) {
                if (consumedDown) return true;
                if (pressedIdx >= 0) {
                    WallpadHitPool.HitBox h = hits.items[pressedIdx];
                    if (x < h.left - 36 || x > h.right + 36 || y < h.top - 36 || y > h.bottom + 36) {
                        pressedIdx = -1;
                        invalidate(pressedRect);
                    }
                }
                return true;
            }

            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                if (consumedDown) {
                    consumedDown = false;
                    return true;
                }
                int heldIdx = pressedIdx;
                if (pressedIdx >= 0) {
                    pressedIdx = -1;
                    invalidate(pressedRect);
                }
                if (action == MotionEvent.ACTION_UP && heldIdx >= 0 && heldIdx < hits.count) {
                    dispatchHit(hits.items[heldIdx]);
                }
                return true;
            }
            return super.onTouchEvent(ev);
        }
    }

    // ---------- Action Dispatch ----------

    private void openConfirm(String title, String desc, String icon, boolean danger, Runnable onOk) {
        openConfirm(title, desc, icon, danger, "확인", "취소", onOk, null);
    }

    private void openConfirm(String title, String desc, String icon, boolean danger,
                             String okLabel, String cancelLabel, Runnable onOk, Runnable onCancel) {
        st.confirmTitle = title;
        st.confirmDesc = desc;
        st.confirmIcon = icon;
        st.confirmDanger = danger;
        st.confirmOkLabel = (okLabel != null && !okLabel.isEmpty()) ? okLabel : "확인";
        st.confirmCancelLabel = (cancelLabel != null && !cancelLabel.isEmpty()) ? cancelLabel : "취소";
        st.confirmCallback = onOk;
        st.confirmCancelCallback = onCancel;
        st.activeModal = WallpadStateModel.MODAL_CONFIRM;
        syncThemeAndScene();
        refreshVisibleSurfaces(currentMinuteKey());
    }

    public void promptPendingCrashReport() {
        if (st.activeModal != WallpadStateModel.MODAL_NONE || st.isCallActive()) return;
        openConfirm(
                "이전 비정상 종료 리포트",
                "앱이 예기치 않게 종료되었습니다. 개인정보를 제외한 오류 내용만 개발자에게 전송할까요?",
                "shield",
                false,
                "보내기",
                "건너뛰기",
                new Runnable() {
                    @Override public void run() {
                        if (delegate != null) delegate.sendPendingCrashReport();
                        st.showToast("오류 리포트를 전송합니다.", false);
                        refreshVisibleSurfaces(currentMinuteKey());
                    }
                },
                new Runnable() {
                    @Override public void run() {
                        if (delegate != null) delegate.dismissPendingCrashReport();
                    }
                });
    }

    private void callHa(String domain, String service, String jsonData, String optKey, Object optVal) {
        if (optKey != null && !optKey.isEmpty()) st.setOptimistic(optKey, optVal);
        if (delegate != null) delegate.callHaService(domain, service, jsonData);
        refreshVisibleSurfaces(currentMinuteKey());
    }

    private void dispatchHit(WallpadHitPool.HitBox h) {
        st.touchInteraction();
        switch (h.kind) {
            case WallpadHitPool.KIND_WAKE_SLEEP:
                exitSleepMode(true);
                return;
            case WallpadHitPool.KIND_WAKE_STANDBY:
                exitStandby();
                return;
            case WallpadHitPool.KIND_CLOSE_SETTINGS:
            case WallpadHitPool.KIND_CLOSE_WEATHER:
            case WallpadHitPool.KIND_CLOSE_OUTLETS:
            case WallpadHitPool.KIND_CONFIRM_CANCEL: {
                Runnable cancelCb = st.confirmCancelCallback;
                st.activeModal = WallpadStateModel.MODAL_NONE;
                st.confirmCallback = null;
                st.confirmCancelCallback = null;
                syncThemeAndScene();
                if (cancelCb != null) cancelCb.run();
                refreshVisibleSurfaces(currentMinuteKey());
                return;
            }
            case WallpadHitPool.KIND_CONFIRM_OK:
                Runnable cb = st.confirmCallback;
                st.confirmCallback = null;
                st.confirmCancelCallback = null;
                st.activeModal = WallpadStateModel.MODAL_NONE;
                syncThemeAndScene();
                if (cb != null) cb.run();
                refreshVisibleSurfaces(currentMinuteKey());
                return;
            case WallpadHitPool.KIND_BANNER_DISMISS_CALL:
                if (delegate != null) delegate.dismissCall();
                JSONObject enD = st.entryObj();
                if (enD != null) {
                    try { enD.put("lobbyCalling", false); enD.put("doorCalling", false); } catch (Exception ignored) {}
                }
                refreshVisibleSurfaces(currentMinuteKey());
                return;
            case WallpadHitPool.KIND_BANNER_OPEN_LOBBY:
                if (delegate != null) delegate.openLobbyDoor();
                JSONObject enL = st.entryObj();
                if (enL != null) { try { enL.put("lobbyCalling", false); } catch (Exception ignored) {} }
                st.showToast("공동현관을 열었습니다.", false);
                refreshVisibleSurfaces(currentMinuteKey());
                return;
            case WallpadHitPool.KIND_BANNER_OPEN_FRONT:
                openConfirm("우리집 현관 열기", "우리집 현관문을 열어줄까요?", "lock", true, new Runnable() {
                    @Override public void run() {
                        if (delegate != null) delegate.openFrontDoor();
                        JSONObject enF = st.entryObj();
                        if (enF != null) { try { enF.put("doorCalling", false); } catch (Exception ignored) {} }
                        st.showToast("우리집 현관을 열었습니다.", false);
                        refreshVisibleSurfaces(currentMinuteKey());
                    }
                });
                return;
            case WallpadHitPool.KIND_BANNER_VIDEO_CALL:
                boolean opened = delegate != null && delegate.openVideoCall();
                st.showToast(opened ? "영상통화 화면을 엽니다." : "영상통화 앱을 열 수 없습니다.", !opened);
                refreshVisibleSurfaces(currentMinuteKey());
                return;
            case WallpadHitPool.KIND_BANNER_DISMISS_EVENT:
                if (delegate != null) delegate.dismissAlert();
                if (st.snapshot != null) st.snapshot.remove("activeAlert");
                refreshVisibleSurfaces(currentMinuteKey());
                return;
        }

        if (st.guardWakeClick()) return;

        switch (h.kind) {
            case WallpadHitPool.KIND_TAB:
                switchTab(h.arg1);
                break;
            case WallpadHitPool.KIND_BRAND:
                switchTab("home");
                break;
            case WallpadHitPool.KIND_THEME_TOGGLE: {
                String next = "auto".equals(st.themeMode) ? "day" : ("day".equals(st.themeMode) ? "night" : "auto");
                setThemeWithToast(next);
                break;
            }
            case WallpadHitPool.KIND_THEME_SET:
                setThemeWithToast(h.arg1);
                break;
            case WallpadHitPool.KIND_ENTER_STANDBY:
                enterStandby();
                break;
            case WallpadHitPool.KIND_OPEN_SETTINGS:
                st.activeModal = WallpadStateModel.MODAL_SETTINGS;
                syncThemeAndScene();
                refreshVisibleSurfaces(currentMinuteKey());
                break;
            case WallpadHitPool.KIND_OPEN_QR_MODAL:
                st.activeModal = WallpadStateModel.MODAL_QR_SETUP;
                syncThemeAndScene();
                refreshVisibleSurfaces(currentMinuteKey());
                break;
            case WallpadHitPool.KIND_CLOSE_QR_MODAL:
                st.activeModal = WallpadStateModel.MODAL_SETTINGS;
                syncThemeAndScene();
                refreshVisibleSurfaces(currentMinuteKey());
                break;
            case WallpadHitPool.KIND_THEME_PACK_SET: {
                if (!Config.FEATURE_THEME_PACKS) break;
                String nextId = h.arg1;
                String nextName = (h.arg2 != null && !h.arg2.isEmpty()) ? h.arg2 : nextId;
                if (nextId != null && !nextId.isEmpty() && delegate != null && delegate.setThemePack(nextId)) {
                    JSONObject appCfg = st.appConfigObj();
                    if (appCfg != null) { try { appCfg.put("themePack", nextId); } catch (Exception ignored) {} }
                    syncThemeAndScene();
                    st.showToast("테마 적용: " + nextName, false);
                    refreshVisibleSurfaces(currentMinuteKey());
                } else {
                    st.showToast("테마를 적용할 수 없습니다.", true);
                    refreshVisibleSurfaces(currentMinuteKey());
                }
                break;
            }
            case WallpadHitPool.KIND_QUICK_LIGHT: {
                int idx = h.intArg;
                if (idx < 0 || idx >= st.regQuickLights.size()) break;
                WallpadStateModel.LightItem ql = st.regQuickLights.get(idx);
                st.recordLightActivity(ql.key, false, st.buildAllLightItems());
                boolean nextOn = !ql.on;
                st.setOptimistic(ql.key, nextOn);
                if ("pam".equals(ql.type)) {
                    if (delegate != null) delegate.pamCommand(ql.rootUuid, ql.subUuid, "switchBinary", nextOn ? "on" : "off");
                } else {
                    callHa("light", nextOn ? "turn_on" : "turn_off", "{\"entity_id\":\"" + ql.entityId + "\"}", ql.key, nextOn);
                    return;
                }
                refreshVisibleSurfaces(currentMinuteKey());
                break;
            }
            case WallpadHitPool.KIND_FULL_LIGHT: {
                int idx = h.intArg;
                if (idx < 0 || idx >= st.regFullLights.size()) break;
                WallpadStateModel.LightItem fl = st.regFullLights.get(idx);
                st.recordLightActivity(fl.key, true, st.buildAllLightItems());
                boolean nextOn = !fl.on;
                st.setOptimistic(fl.key, nextOn);
                if ("pam".equals(fl.type)) {
                    if (delegate != null) delegate.pamCommand(fl.rootUuid, fl.subUuid, "switchBinary", nextOn ? "on" : "off");
                } else {
                    callHa("light", nextOn ? "turn_on" : "turn_off", "{\"entity_id\":\"" + fl.entityId + "\"}", fl.key, nextOn);
                    return;
                }
                refreshVisibleSurfaces(currentMinuteKey());
                break;
            }
            case WallpadHitPool.KIND_OUTLET: {
                int idx = h.intArg;
                if (idx < 0 || idx >= st.regOutlets.size()) break;
                WallpadStateModel.OutletItem out = st.regOutlets.get(idx);
                boolean next = !out.on;
                st.setOptimistic("plug_" + out.num, next);
                if (delegate != null) delegate.pamCommand(out.rootUuid, out.subUuid, "switchBinary", next ? "on" : "off");
                refreshVisibleSurfaces(currentMinuteKey());
                break;
            }
            case WallpadHitPool.KIND_BOILER_TOGGLE: {
                int idx = h.intArg;
                if (idx < 0 || idx >= st.regHeaters.size()) break;
                WallpadStateModel.HeaterItem ht = st.regHeaters.get(idx);
                String nextMode = ht.heating ? "off" : "heat";
                st.setOptimistic("heat_mode_" + ht.num, nextMode);
                if (delegate != null) delegate.pamCommand(ht.rootUuid, ht.modeSubUuid, "thermostatMode", nextMode);
                refreshVisibleSurfaces(currentMinuteKey());
                break;
            }
            case WallpadHitPool.KIND_BOILER_STEP: {
                int idx = h.intArg;
                int delta = "1".equals(h.arg1) ? 1 : -1;
                if (idx < 0 || idx >= st.regHeaters.size()) break;
                WallpadStateModel.HeaterItem ht = st.regHeaters.get(idx);
                int nextT = Math.max(5, Math.min(40, ht.targetTemp + delta));
                st.setOptimistic("heat_temp_" + ht.num, String.valueOf(nextT));
                if (delegate != null) delegate.pamCommand(ht.rootUuid, ht.setpointSubUuid, "thermostatSetpoint", String.valueOf(nextT));
                refreshVisibleSurfaces(currentMinuteKey());
                break;
            }
            case WallpadHitPool.KIND_MAT_TOGGLE: {
                int m = h.intArg;
                if (m < 0 || m >= st.regHaClimates.size()) break;
                WallpadStateModel.HaClimateItem hc = st.regHaClimates.get(m);
                boolean nextOn = !hc.on;
                callHa("climate", nextOn ? "turn_on" : "turn_off", "{\"entity_id\":\"" + hc.entityId + "\"}", "ha_cli_sw_" + hc.entityId, nextOn);
                break;
            }
            case WallpadHitPool.KIND_MAT_STEP: {
                int m = h.intArg;
                int delta = "1".equals(h.arg1) ? 1 : -1;
                if (m < 0 || m >= st.regHaClimates.size()) break;
                WallpadStateModel.HaClimateItem hc = st.regHaClimates.get(m);
                int nextT = Math.max(16, Math.min(45, hc.targetTemp + delta));
                callHa("climate", "set_temperature", "{\"entity_id\":\"" + hc.entityId + "\",\"temperature\":" + nextT + "}", "ha_cli_t_" + hc.entityId, String.valueOf(nextT));
                break;
            }
            case WallpadHitPool.KIND_AIRCON_TOGGLE: {
                int idx = h.intArg;
                if (idx < 0 || idx >= st.regAircons.size()) break;
                WallpadStateModel.AirconItem ac = st.regAircons.get(idx);
                boolean nextOn = !ac.on;
                st.setOptimistic("ac_sw_" + ac.num, nextOn);
                if (delegate != null) {
                    if (!ac.switchSubUuid.isEmpty()) delegate.pamCommand(ac.rootUuid, ac.switchSubUuid, "switchBinary", nextOn ? "on" : "off");
                    else if (!ac.modeSubUuid.isEmpty()) delegate.pamCommand(ac.rootUuid, ac.modeSubUuid, "airconMode", nextOn ? "cool" : "off");
                }
                refreshVisibleSurfaces(currentMinuteKey());
                break;
            }
            case WallpadHitPool.KIND_AIRCON_STEP: {
                int idx = h.intArg;
                int delta = "1".equals(h.arg1) ? 1 : -1;
                if (idx < 0 || idx >= st.regAircons.size()) break;
                WallpadStateModel.AirconItem ac = st.regAircons.get(idx);
                int nextT = Math.max(18, Math.min(30, ac.targetTemp + delta));
                st.setOptimistic("ac_temp_" + ac.num, String.valueOf(nextT));
                if (delegate != null && !ac.setpointSubUuid.isEmpty()) {
                    delegate.pamCommand(ac.rootUuid, ac.setpointSubUuid, "coolingSetpoint", String.valueOf(nextT));
                }
                refreshVisibleSurfaces(currentMinuteKey());
                break;
            }
            case WallpadHitPool.KIND_CURTAIN_CMD: {
                if (h.arg1 == null || h.arg2 == null) break;
                int bar = h.arg2.indexOf('|');
                if (bar < 0) break;
                String subUuid = h.arg2.substring(0, bar);
                String cmd = h.arg2.substring(bar + 1);
                if (delegate != null) delegate.pamCommand(h.arg1, subUuid, "windowCovering", cmd);
                st.showToast("커튼 제어 명령을 전송했습니다.", false);
                refreshVisibleSurfaces(currentMinuteKey());
                break;
            }
            case WallpadHitPool.KIND_DOORLOCK_TOGGLE: {
                if (h.arg1 == null || h.arg2 == null) break;
                int bar = h.arg2.indexOf('|');
                if (bar < 0) break;
                final String rUuid = h.arg1;
                final String sUuid = h.arg2.substring(0, bar);
                final String cmd = h.arg2.substring(bar + 1);
                if ("unlock".equals(cmd)) {
                    openConfirm("도어락 잠금 해제", "도어락 잠금을 해제할까요?", "lock", true, new Runnable() {
                        @Override public void run() {
                            if (delegate != null) delegate.pamCommand(rUuid, sUuid, "doorLock", "unlock");
                            st.showToast("도어락 잠금 해제 명령을 전송했습니다.", false);
                            refreshVisibleSurfaces(currentMinuteKey());
                        }
                    });
                } else {
                    if (delegate != null) delegate.pamCommand(rUuid, sUuid, "doorLock", "lock");
                    st.showToast("도어락 잠금 명령을 전송했습니다.", false);
                    refreshVisibleSurfaces(currentMinuteKey());
                }
                break;
            }
            case WallpadHitPool.KIND_LIGHT_DIM_STEP: {
                int idx = h.intArg;
                int delta = "10".equals(h.arg1) ? 10 : -10;
                if (idx < 0 || idx >= st.regFullLights.size()) break;
                WallpadStateModel.LightItem li = st.regFullLights.get(idx);
                if (!li.dimmable || li.levelSubUuid.isEmpty()) break;
                int nextLvl = Math.max(0, Math.min(100, li.level + delta));
                st.setOptimistic("light_lvl_" + li.num, String.valueOf(nextLvl));
                st.setOptimistic(li.key, nextLvl > 0);
                if (delegate != null) delegate.pamCommand(li.rootUuid, li.levelSubUuid, li.levelSort, String.valueOf(nextLvl));
                refreshVisibleSurfaces(currentMinuteKey());
                break;
            }
            case WallpadHitPool.KIND_HA_APPLIANCE_TOGGLE: {
                int idx = h.intArg;
                if (idx < 0 || idx >= st.regAppliances.size()) break;
                WallpadStateModel.HaApplianceItem ap = st.regAppliances.get(idx);
                if (!ap.controllable || !ap.entityId.equals(h.arg1)) break;
                if ("vacuum".equals(ap.domain)) {
                    String svc = ap.active ? "return_to_base" : "start";
                    callHa("vacuum", svc, "{\"entity_id\":\"" + ap.entityId + "\"}", null, null);
                    st.showToast(ap.name + (ap.active ? " 복귀 요청" : " 청소 시작"), false);
                } else {
                    boolean nextOn = !ap.active;
                    callHa(ap.domain, nextOn ? "turn_on" : "turn_off", "{\"entity_id\":\"" + ap.entityId + "\"}", "ha_app_" + ap.entityId, nextOn);
                }
                refreshVisibleSurfaces(currentMinuteKey());
                break;
            }
            case WallpadHitPool.KIND_PIN_REGEN: {
                if (delegate != null) {
                    String nextPin = delegate.regenerateSetupPin();
                    if (st.snapshot != null) { try { st.snapshot.put("setupPin", nextPin); } catch (Exception ignored) {} }
                    if (st.activeModal == WallpadStateModel.MODAL_QR_SETUP) {
                        st.showToast("새 웹 설정 PIN: " + nextPin, false);
                    } else {
                        st.showToast("새 PIN이 발급되었습니다. 'QR · PIN 보기'에서 확인하세요.", false);
                    }
                }
                refreshVisibleSurfaces(currentMinuteKey());
                break;
            }
            case WallpadHitPool.KIND_FACTORY_RESET: {
                openConfirm("설정 초기화", "저장된 HA·MQTT·기기 이름 설정을 모두 초기화합니다.", "shield", true, new Runnable() {
                    @Override public void run() {
                        if (delegate != null) {
                            String nextPin = delegate.resetConfigToDefaults();
                            if (st.snapshot != null) { try { st.snapshot.put("setupPin", nextPin); } catch (Exception ignored) {} }
                            st.showToast("설정을 초기화했습니다. 새 PIN: " + nextPin, false);
                        }
                        refreshVisibleSurfaces(currentMinuteKey());
                    }
                });
                break;
            }
            case WallpadHitPool.KIND_UPDATE_CHECK:
                if (delegate != null) delegate.checkAppUpdateNow();
                st.showToast("GitHub 업데이트를 확인합니다.", false);
                refreshVisibleSurfaces(currentMinuteKey());
                break;
            case WallpadHitPool.KIND_UPDATE_INSTALL:
                if (delegate != null) delegate.installAppUpdateNow();
                st.showToast("업데이트 다운로드 및 설치를 시작합니다.", false);
                refreshVisibleSurfaces(currentMinuteKey());
                break;
            case WallpadHitPool.KIND_AUTO_UPDATE_TOGGLE: {
                JSONObject appCfg = st.appConfigObj();
                boolean nextAuto = !(appCfg != null && appCfg.optBoolean("autoUpdateEnabled", false));
                if (appCfg != null) { try { appCfg.put("autoUpdateEnabled", nextAuto); } catch (Exception ignored) {} }
                if (delegate != null) delegate.setAutoUpdateEnabled(nextAuto);
                st.showToast(nextAuto ? "자동 업데이트를 켰습니다." : "자동 업데이트를 껐습니다.", false);
                refreshVisibleSurfaces(currentMinuteKey());
                break;
            }
            case WallpadHitPool.KIND_REMOTE_DOOR_TOGGLE: {
                final JSONObject conn = st.connObj();
                final boolean currentlyOn = conn != null && conn.optBoolean("remoteDoorUnlockEnabled", false);
                if (!currentlyOn) {
                    openConfirm("원격 문열기 허용", "MQTT로 공동현관·현관·도어락 잠금 해제를 허용할까요?", "lock", true, new Runnable() {
                        @Override public void run() {
                            if (conn != null) { try { conn.put("remoteDoorUnlockEnabled", true); } catch (Exception ignored) {} }
                            if (delegate != null) delegate.setRemoteDoorUnlockEnabled(true);
                            st.showToast("원격 문열기를 허용했습니다.", false);
                            refreshVisibleSurfaces(currentMinuteKey());
                        }
                    });
                } else {
                    if (conn != null) { try { conn.put("remoteDoorUnlockEnabled", false); } catch (Exception ignored) {} }
                    if (delegate != null) delegate.setRemoteDoorUnlockEnabled(false);
                    st.showToast("원격 문열기를 비활성화했습니다.", false);
                    refreshVisibleSurfaces(currentMinuteKey());
                }
                break;
            }
            case WallpadHitPool.KIND_FAN_SPEED: {
                if (!st.allowClick("fan_sp")) break;
                String sp = h.arg1;
                JSONObject fan = st.optObj(st.pamObj(), "fan");
                String rUuid = fan != null ? fan.optString("rootUuid", "") : "";
                String swSub = fan != null ? fan.optString("switchSubUuid", "") : "";
                String mdSub = fan != null ? fan.optString("modeSubUuid", "") : "";
                String spSub = fan != null ? fan.optString("speedSubUuid", "") : "";
                boolean fanOn = fan != null && fan.optBoolean("on", false);
                if ("auto".equals(sp)) {
                    st.setOptimistic("fan_mode", "auto");
                    if (delegate != null) {
                        delegate.pamCommand(rUuid, mdSub, "modeBinary", "auto");
                        if (!fanOn) { st.setOptimistic("fan_sw", true); delegate.pamCommand(rUuid, swSub, "switchBinary", "on"); }
                    }
                } else {
                    st.setOptimistic("fan_speed", sp);
                    st.setOptimistic("fan_mode", "manual");
                    if (delegate != null) {
                        delegate.pamCommand(rUuid, mdSub, "modeBinary", "manual");
                        delegate.pamCommand(rUuid, spSub, "fanSpeed", sp);
                        if (!fanOn) { st.setOptimistic("fan_sw", true); delegate.pamCommand(rUuid, swSub, "switchBinary", "on"); }
                    }
                }
                refreshVisibleSurfaces(currentMinuteKey());
                break;
            }
            case WallpadHitPool.KIND_BRIGHT_DAY: {
                int dPct = h.intArg;
                JSONObject conn = st.connObj();
                int curN = conn != null ? conn.optInt("nightBrightnessPct", 65) : 65;
                if (conn != null) { try { conn.put("dayBrightnessPct", dPct); } catch (Exception ignored) {} }
                if (delegate != null) delegate.setBrightnessPrefs(dPct, curN);
                st.lastBrightKey = "";
                syncThemeAndScene();
                st.showToast("주간 화면 밝기: " + dPct + "%", false);
                refreshVisibleSurfaces(currentMinuteKey());
                break;
            }
            case WallpadHitPool.KIND_BRIGHT_NIGHT: {
                int nPct = h.intArg;
                JSONObject conn = st.connObj();
                int curD = conn != null ? conn.optInt("dayBrightnessPct", 100) : 100;
                if (conn != null) { try { conn.put("nightBrightnessPct", nPct); } catch (Exception ignored) {} }
                if (delegate != null) delegate.setBrightnessPrefs(curD, nPct);
                st.lastBrightKey = "";
                syncThemeAndScene();
                st.showToast("야간 화면 밝기: " + nPct + "%", false);
                refreshVisibleSurfaces(currentMinuteKey());
                break;
            }
            case WallpadHitPool.KIND_SLEEP_MODE: {
                String sm = h.arg1;
                if (!"screen_off".equals(sm) && !"off".equals(sm)) sm = "dim_clock";
                JSONObject conn = st.connObj();
                if (conn != null) { try { conn.put("sleepMode", sm); } catch (Exception ignored) {} }
                if (delegate != null) delegate.setSleepMode(sm);
                String msg = "screen_off".equals(sm) ? "취침 시(23:00–06:00) 화면을 끕니다."
                        : ("off".equals(sm) ? "취침 자동 절전을 껐습니다." : "취침 시(23:00–06:00) 초저휘도 시계를 표시합니다.");
                st.showToast(msg, false);
                refreshVisibleSurfaces(currentMinuteKey());
                break;
            }
            case WallpadHitPool.KIND_VOICE_TOGGLE: {
                JSONObject conn = st.connObj();
                boolean nextV = !(conn == null || conn.optBoolean("voiceAlertEnabled", true));
                boolean curQN = conn == null || conn.optBoolean("voiceQuietNight", true);
                if (conn != null) { try { conn.put("voiceAlertEnabled", nextV); } catch (Exception ignored) {} }
                if (delegate != null) delegate.setVoicePrefs(nextV, curQN);
                st.showToast(nextV ? "음성 안내를 켰습니다." : "음성 안내를 껐습니다.", false);
                refreshVisibleSurfaces(currentMinuteKey());
                break;
            }
            case WallpadHitPool.KIND_QUIET_TOGGLE: {
                JSONObject conn = st.connObj();
                boolean curVE = conn == null || conn.optBoolean("voiceAlertEnabled", true);
                boolean nextQ = !(conn == null || conn.optBoolean("voiceQuietNight", true));
                if (conn != null) { try { conn.put("voiceQuietNight", nextQ); } catch (Exception ignored) {} }
                if (delegate != null) delegate.setVoicePrefs(curVE, nextQ);
                st.showToast(nextQ ? "야간 무음 시간(22:00–08:00)을 적용합니다." : "야간 시간에도 음성 안내가 울립니다.", false);
                refreshVisibleSurfaces(currentMinuteKey());
                break;
            }
            case WallpadHitPool.KIND_VOICE_PROFILE: {
                String vp = h.arg1;
                JSONObject conn = st.connObj();
                if (conn != null) { try { conn.put("voiceProfile", vp); } catch (Exception ignored) {} }
                if (delegate != null) delegate.setVoiceProfile(vp);
                st.showToast("ko-KR-InJoonNeural".equals(vp) ? "음성: 인준 (자연스러운 남성)" : "음성: 선희 (자연스러운 여성)", false);
                refreshVisibleSurfaces(currentMinuteKey());
                break;
            }
            case WallpadHitPool.KIND_STANDBY_SEC: {
                int sec = h.intArg;
                JSONObject conn = st.connObj();
                if (conn != null) { try { conn.put("standbyTimeoutSec", sec); } catch (Exception ignored) {} }
                if (delegate != null) delegate.setStandbyTimeout(sec);
                st.showToast(sec == 0 ? "자동 대기시계를 껐습니다." : (sec + "초 후 대기시계로 전환합니다."), false);
                refreshVisibleSurfaces(currentMinuteKey());
                break;
            }
            case WallpadHitPool.KIND_COVER:
                callHa("cover", h.arg2, "{\"entity_id\":\"" + h.arg1 + "\"}", null, null);
                st.showToast("커튼 제어 명령을 전송했습니다.", false);
                refreshVisibleSurfaces(currentMinuteKey());
                break;
            case WallpadHitPool.KIND_VAC_SCRIPT: {
                final String scriptId = h.arg1;
                final String vName = h.arg2;
                openConfirm("로봇청소기 실행", vName + "를 시작할까요?", "vacuum", false, new Runnable() {
                    @Override public void run() {
                        callHa("script", "turn_on", "{\"entity_id\":\"" + scriptId + "\"}", null, null);
                        st.showToast(vName + " 명령을 전송했습니다.", false);
                        refreshVisibleSurfaces(currentMinuteKey());
                    }
                });
                break;
            }
            case WallpadHitPool.KIND_LAUNCH_APP: {
                boolean ok = delegate != null && delegate.launchApp(h.arg1);
                if (!ok) {
                    st.showToast("앱을 열 수 없습니다: " + h.arg1, true);
                    refreshVisibleSurfaces(currentMinuteKey());
                }
                break;
            }
            case WallpadHitPool.KIND_VPAGE:
                st.visitorPage = Math.max(0, Math.min(st.visitorTotalPages - 1, st.visitorPage + h.intArg));
                refreshVisibleSurfaces(currentMinuteKey());
                break;
            case WallpadHitPool.KIND_NAMED_ACT:
                handleNamedAction(h.arg1);
                break;
        }
    }

    private void setThemeWithToast(String mode) {
        st.setThemeMode(mode);
        st.lastBrightKey = "";
        syncThemeAndScene();
        String msg = "auto".equals(mode) ? "일출·일몰 자동 테마로 전환했습니다."
                : ("day".equals(mode) ? "주간 라이트 모드로 고정했습니다." : "야간 다크 모드로 고정했습니다.");
        st.showToast(msg, false);
        refreshVisibleSurfaces(currentMinuteKey());
    }

    private void handleNamedAction(String act) {
        if (act == null) return;
        final JSONObject pam = st.pamObj();
        if ("goto-lights".equals(act)) { switchTab("lights"); return; }
        if ("goto-climate".equals(act)) { switchTab("climate"); return; }
        if ("goto-entry".equals(act)) { switchTab("entry"); return; }
        if ("goto-energy".equals(act)) { switchTab("energy"); return; }
        if ("open-weather".equals(act)) {
            if (delegate != null) delegate.refreshForecasts();
            st.activeModal = WallpadStateModel.MODAL_WEATHER;
            syncThemeAndScene();
            refreshVisibleSurfaces(currentMinuteKey());
            return;
        }
        if ("apps-prev".equals(act) || "apps-next".equals(act)) {
            st.changeAppliancePage("apps-prev".equals(act) ? -1 : 1, st.regAppliances.size());
            refreshVisibleSurfaces(currentMinuteKey());
            return;
        }
        if ("open-outlets".equals(act)) {
            st.activeModal = WallpadStateModel.MODAL_OUTLETS;
            syncThemeAndScene();
            refreshVisibleSurfaces(currentMinuteKey());
            return;
        }
        if ("test-voice".equals(act)) {
            if (!st.hasVoiceAlerts()) return;
            if (delegate != null) delegate.testVoiceAlert();
            st.showToast("음성 안내 테스트를 재생합니다.", false);
            refreshVisibleSurfaces(currentMinuteKey());
            return;
        }
        if ("reconnect-all".equals(act)) {
            if (delegate != null) delegate.reconnectAll();
            st.showToast("월패드 연결과 날씨 예보를 새로고침했습니다.", false);
            refreshVisibleSurfaces(currentMinuteKey());
            return;
        }
        if ("scene-alloff".equals(act)) {
            final boolean mainOn = st.getMainSwitchOn();
            final String nextVal = WallpadStateModel.resolveMainSwitchAction(st.hasMainSwitch(), mainOn);
            final JSONObject ms = st.optObj(pam, "mainSwitch");
            final String rootUuid = ms != null ? ms.optString("rootUuid", "") : "";
            final String subUuid = ms != null ? ms.optString("subUuid", "") : "";
            if (nextVal == null || rootUuid.isEmpty()) {
                st.showToast("이 월패드에는 일괄 소등 스위치가 없습니다.", true);
                refreshVisibleSurfaces(currentMinuteKey());
                return;
            }
            String title = mainOn ? "일괄 소등 실행" : "일괄 소등 해제";
            String desc = mainOn
                    ? "집 안의 모든 월패드 조명과 연동 조명을 끕니다."
                    : "일괄 소등 상태를 해제하여 조명을 다시 켤 수 있게 합니다.";
            openConfirm(title, desc, "sun", false, new Runnable() {
                @Override public void run() {
                    boolean sent = delegate != null && delegate.pamCommand(rootUuid, subUuid, "switchBinary", nextVal);
                    if (!sent) {
                        st.showToast(mainOn ? "일괄 소등 명령을 전송하지 못했습니다." : "일괄 소등 해제 명령을 전송하지 못했습니다.", true);
                        refreshVisibleSurfaces(currentMinuteKey());
                        return;
                    }
                    st.setOptimistic("mainSwitch", !mainOn);
                    if (mainOn && st.isHaOnline() && delegate != null) {
                        org.json.JSONArray haLights = st.optArr(st.customObj(), "haLights");
                        if (haLights != null) {
                            for (int i = 0; i < haLights.length(); i++) {
                                JSONObject hl = haLights.optJSONObject(i);
                                String eid = hl != null ? hl.optString("entityId", "") : "";
                                if (!eid.isEmpty()) delegate.callHaService("light", "turn_off", "{\"entity_id\":\"" + eid + "\"}");
                            }
                        }
                    }
                    st.showToast(mainOn ? "전체 조명 일괄 소등을 실행했습니다." : "일괄 소등을 해제했습니다.", false);
                    refreshVisibleSurfaces(currentMinuteKey());
                }
            });
        } else if ("scene-away".equals(act)) {
            final JSONObject awaySw = st.optObj(pam, "awayMode");
            final boolean turningOn = !st.getOverrideBool("awayMode", awaySw != null && awaySw.optBoolean("on", false));
            openConfirm(turningOn ? "외출 모드 설정" : "외출 모드 해제",
                    turningOn ? "월패드 외출 모드를 활성화합니다." : "월패드 외출 모드를 해제합니다.",
                    "shield", false, new Runnable() {
                        @Override public void run() {
                            st.setOptimistic("awayMode", turningOn);
                            if (delegate != null && awaySw != null) {
                                delegate.pamCommand(awaySw.optString("rootUuid", ""), awaySw.optString("subUuid", ""), "switchBinary", turningOn ? "on" : "off");
                            }
                            st.showToast(turningOn ? "외출 모드를 활성화했습니다." : "외출 모드를 해제했습니다.", false);
                            refreshVisibleSurfaces(currentMinuteKey());
                        }
                    });
        } else if ("scene-sleep".equals(act)) {
            openConfirm("취침 모드 실행", "전체 조명을 끄고 등록된 커튼을 닫습니다.", "moon", false, new Runnable() {
                @Override public void run() {
                    JSONObject ms = st.optObj(pam, "mainSwitch");
                    st.setOptimistic("mainSwitch", false);
                    if (delegate != null) {
                        if (ms != null) delegate.pamCommand(ms.optString("rootUuid", ""), ms.optString("subUuid", ""), "switchBinary", "off");
                        if (st.isHaOnline()) {
                            org.json.JSONArray haLights = st.optArr(st.customObj(), "haLights");
                            if (haLights != null) {
                                for (int i = 0; i < haLights.length(); i++) {
                                    JSONObject hl = haLights.optJSONObject(i);
                                    String eid = hl != null ? hl.optString("entityId", "") : "";
                                    if (!eid.isEmpty()) delegate.callHaService("light", "turn_off", "{\"entity_id\":\"" + eid + "\"}");
                                }
                            }
                        }
                        java.util.List<WallpadStateModel.CoverItem> covers = st.buildCovers();
                        for (int c = 0; c < covers.size(); c++) {
                            WallpadStateModel.CoverItem cv = covers.get(c);
                            if ("pam".equals(cv.type)) delegate.pamCommand(cv.rootUuid, cv.controlSubUuid, "windowCovering", "close");
                            else if (st.isHaOnline()) delegate.callHaService("cover", "close_cover", "{\"entity_id\":\"" + cv.entityId + "\"}");
                        }
                    }
                    st.showToast("취침 모드를 실행했습니다.", false);
                    refreshVisibleSurfaces(currentMinuteKey());
                }
            });
        } else if ("gas-close".equals(act)) {
            final JSONObject gas = st.optObj(pam, "gas");
            openConfirm("주방 가스밸브 잠금", "안전을 위해 주방 가스밸브를 잠급니다. 열기는 주방에서 직접만 가능합니다.", "lock", true, new Runnable() {
                @Override public void run() {
                    if (delegate != null && gas != null) delegate.pamCommand(gas.optString("rootUuid", ""), gas.optString("subUuid", ""), "gasLock", "lock");
                    st.showToast("가스밸브 잠금 명령을 전송했습니다.", false);
                    refreshVisibleSurfaces(currentMinuteKey());
                }
            });
        } else if ("open-lobby".equals(act)) {
            openConfirm("공동현관 문열기", "공동현관 출입문을 지금 열어줄까요?", "door", false, new Runnable() {
                @Override public void run() {
                    if (delegate != null) delegate.openLobbyDoor();
                    st.showToast("공동현관 열기 신호를 전송했습니다.", false);
                    refreshVisibleSurfaces(currentMinuteKey());
                }
            });
        } else if ("open-front".equals(act)) {
            openConfirm("우리집 현관 문열기", "우리집 현관 잠금을 해제합니다. 확인 후 열어주세요.", "lock", true, new Runnable() {
                @Override public void run() {
                    if (delegate != null) delegate.openFrontDoor();
                    st.showToast("우리집 현관 열기 신호를 전송했습니다.", false);
                    refreshVisibleSurfaces(currentMinuteKey());
                }
            });
        } else if ("toggle-fan".equals(act)) {
            JSONObject fan = st.optObj(pam, "fan");
            boolean nextF = !st.getOverrideBool("fan_sw", fan != null && fan.optBoolean("on", false));
            st.setOptimistic("fan_sw", nextF);
            if (delegate != null && fan != null) delegate.pamCommand(fan.optString("rootUuid", ""), fan.optString("switchSubUuid", ""), "switchBinary", nextF ? "on" : "off");
            refreshVisibleSurfaces(currentMinuteKey());
        } else if ("toggle-erv-auto".equals(act)) {
            st.showToast("HA 자동 환기 설정은 웹 설정에서 연동하세요.", false);
            refreshVisibleSurfaces(currentMinuteKey());
        } else if ("toggle-pam-cleaner".equals(act)) {
            JSONObject cleaner = st.optObj(pam, "airCleaner");
            boolean nextC = !st.getOverrideBool("cleaner_sw", cleaner != null && cleaner.optBoolean("on", false));
            st.setOptimistic("cleaner_sw", nextC);
            if (delegate != null && cleaner != null) delegate.pamCommand(cleaner.optString("rootUuid", ""), cleaner.optString("switchSubUuid", ""), "switchBinary", nextC ? "on" : "off");
            refreshVisibleSurfaces(currentMinuteKey());
        } else if ("ev-down".equals(act)) {
            if (!st.allowClick("ev_down")) return;
            st.showToast("하행 엘리베이터 호출 전송 중...", false);
            refreshVisibleSurfaces(currentMinuteKey());
            if (delegate != null) {
                delegate.callElevatorAsync(false, new ElevatorCallback() {
                    @Override
                    public void onResult(final boolean ok) {
                        post(new Runnable() {
                            @Override
                            public void run() {
                                st.showToast(ok ? "하행 엘리베이터를 호출했습니다." : "엘리베이터 호출 실패. 다시 눌러주세요.", !ok);
                                refreshVisibleSurfaces(currentMinuteKey());
                            }
                        });
                    }
                });
            }
        } else if ("ev-up".equals(act)) {
            if (!st.allowClick("ev_up")) return;
            st.showToast("상행 엘리베이터 호출 전송 중...", false);
            refreshVisibleSurfaces(currentMinuteKey());
            if (delegate != null) {
                delegate.callElevatorAsync(true, new ElevatorCallback() {
                    @Override
                    public void onResult(final boolean ok) {
                        post(new Runnable() {
                            @Override
                            public void run() {
                                st.showToast(ok ? "상행 엘리베이터를 호출했습니다." : "엘리베이터 호출 실패. 다시 눌러주세요.", !ok);
                                refreshVisibleSurfaces(currentMinuteKey());
                            }
                        });
                    }
                });
            }
        } else if ("covers-all-open".equals(act) || "covers-all-close".equals(act)) {
            boolean open = "covers-all-open".equals(act);
            java.util.List<WallpadStateModel.CoverItem> covers = st.buildCovers();
            for (int i = 0; i < covers.size(); i++) {
                WallpadStateModel.CoverItem cv = covers.get(i);
                if (delegate == null) continue;
                if ("pam".equals(cv.type)) delegate.pamCommand(cv.rootUuid, cv.controlSubUuid, "windowCovering", open ? "open" : "close");
                else if (st.isHaOnline()) delegate.callHaService("cover", open ? "open_cover" : "close_cover", "{\"entity_id\":\"" + cv.entityId + "\"}");
            }
            st.showToast(open ? "모든 커튼과 블라인드를 엽니다." : "모든 커튼과 블라인드를 닫습니다.", false);
            refreshVisibleSurfaces(currentMinuteKey());
        } else if ("monitor-door".equals(act)) {
            if (delegate != null) delegate.monitorFrontDoor();
            st.showToast("우리집 현관 카메라 호출을 요청했습니다.", false);
            refreshVisibleSurfaces(currentMinuteKey());
        } else if ("rescan-visitors".equals(act)) {
            if (delegate != null) delegate.rescanVisitors();
            st.showToast("방문자 출입 이력을 새로고침했습니다.", false);
            refreshVisibleSurfaces(currentMinuteKey());
        } else if ("toggle-prevent".equals(act)) {
            JSONObject prev = st.optObj(pam, "preventMode");
            boolean nextP = !st.getOverrideBool("prevent_sw", prev != null && prev.optBoolean("on", false));
            st.setOptimistic("prevent_sw", nextP);
            if (delegate != null && prev != null) delegate.pamCommand(prev.optString("rootUuid", ""), prev.optString("subUuid", ""), "switchBinary", nextP ? "on" : "off");
            refreshVisibleSurfaces(currentMinuteKey());
        }
    }
}
