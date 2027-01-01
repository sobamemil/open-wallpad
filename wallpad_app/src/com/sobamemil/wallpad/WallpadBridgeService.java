package com.sobamemil.wallpad;

import android.app.Notification;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;

import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class WallpadBridgeService extends Service {
    private static final String TAG = "WallpadBridge";
    private static final int NOTIFICATION_ID = 1400;

    public interface UiListener {
        void onFullStateUpdated(JSONObject stateSnapshot);
    }

    public interface ElevatorCallback {
        void onResult(boolean ok);
    }

    private static volatile WallpadBridgeService instance;
    private static volatile UiListener uiListener;

    private Config config;
    private WallpadDriver wallpadDriver;
    private ElevatorClient elevatorClient;
    private EdsCctvClient edsCctvClient;
    private SipVisitorManager sipVisitorManager;
    private HaRestClient haRestClient;
    private MqttBridgeClient mqttBridgeClient;
    private OpenMeteoWeatherClient openMeteoWeatherClient;
    private AppUpdater appUpdater;
    private LocalConfigServer localConfigServer;
    private ThemePackManager themePackManager;
    private TtsAudioManager ttsAudioManager;
    private NativeElevatorSuppressor nativeElevatorSuppressor;
    private SipIntercomBridge sipIntercomBridge;
    private PowerLockHelper powerLockHelper;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService elevatorExec = Executors.newSingleThreadExecutor();
    private final Map<String, Runnable> pendingReconciles = new ConcurrentHashMap<>();
    private static final long OPTIMISTIC_RECONCILE_MS = 1500L;
    private volatile boolean started = false;
    private volatile boolean uiNotifyScheduled = false;
    private volatile String lastUiSnapshotStr = "";

    private volatile JSONObject activeAlert = null;
    private volatile long activeAlertExpiresAt = 0L;
    private volatile long alertSeq = 0L;

    private volatile long washerHighSinceMs = 0L;
    private volatile boolean evWasCalling = false;
    private volatile long evCallingSinceMs = 0L;
    private volatile boolean evSawAwayWhileCalling = false;
    private volatile long lastElevatorBriefingAtMs = 0L;
    private final Object elevatorBriefingLock = new Object();
    private volatile long lastNoticeSeenId = 0L;
    private volatile long lastLobbyMqttUnlockMs = 0L;
    private volatile long lastFrontMqttUnlockMs = 0L;
    private volatile long lastDoorLockMqttUnlockMs = 0L;
    private static final long MQTT_DOOR_UNLOCK_COOLDOWN_MS = 3500L;
    static final long ALERT_DEDUP_WINDOW_MS = 15000L;
    private static final int ALERT_DEDUP_MAX_SIZE = 32;
    private final Object alertDedupLock = new Object();
    private final Map<String, Long> recentAlertDedup = new LinkedHashMap<String, Long>(32, 0.75f, true);
    private final Runnable alertExpireRunnable = new Runnable() {
        @Override
        public void run() {
            if (activeAlert != null && System.currentTimeMillis() > activeAlertExpiresAt) {
                scheduleUiNotify(0L);
            }
        }
    };
    private final Runnable elevatorSuppressionEndRunnable = new Runnable() {
        @Override
        public void run() {
            if (nativeElevatorSuppressor != null) {
                nativeElevatorSuppressor.end();
            }
        }
    };
    private final Runnable wallElevatorResetRunnable = new Runnable() {
        @Override
        public void run() {
            if (mqttBridgeClient != null && mqttBridgeClient.isConnected()) {
                mqttBridgeClient.forcePublishString("wallpad/elevator/wall_call", "OFF", true);
            }
        }
    };

    public static WallpadBridgeService getInstance() {
        return instance;
    }

    public static void setUiListener(UiListener listener) {
        uiListener = listener;
        WallpadBridgeService svc = instance;
        if (svc != null && listener != null) {
            svc.lastUiSnapshotStr = "";
            svc.scheduleUiNotify(0L);
        }
    }

    public Config getConfig() {
        return config;
    }

    public WallpadDriver getWallpadDriver() {
        return wallpadDriver;
    }

    public PamManager getPamManager() {
        return wallpadDriver instanceof PamManager ? (PamManager) wallpadDriver : null;
    }

    public HaRestClient getHaRestClient() {
        return haRestClient;
    }

    public MqttBridgeClient getMqttBridgeClient() {
        return mqttBridgeClient;
    }

    public OpenMeteoWeatherClient getOpenMeteoWeatherClient() {
        return openMeteoWeatherClient;
    }

    public AppUpdater getAppUpdater() {
        return appUpdater;
    }

    public LocalConfigServer getLocalConfigServer() {
        return localConfigServer;
    }

    public ThemePackManager getThemePackManager() {
        return themePackManager;
    }

    public ThemePackManager.ThemePack getActiveThemePack() {
        if (themePackManager == null || config == null) return null;
        return themePackManager.getThemePack(config.getThemePack());
    }

    public JSONObject getThemesListJson() {
        JSONObject res = new JSONObject();
        try {
            String activeId = config != null ? config.getThemePack() : Config.DEFAULT_THEME_PACK;
            if (!ThemePackManager.BUILTIN_ID.equals(activeId)
                    && (themePackManager == null || themePackManager.getThemePack(activeId) == null)) {
                activeId = Config.DEFAULT_THEME_PACK;
            }
            res.put("ok", true);
            res.put("activeTheme", activeId);
            res.put("themes", themePackManager != null
                    ? themePackManager.listAllThemesJson(activeId)
                    : new org.json.JSONArray());
            res.put("palette", getWebThemePaletteMap());
        } catch (Exception ignored) {}
        return res;
    }

    public JSONObject uploadThemeZip(byte[] zipBytes) {
        JSONObject res = new JSONObject();
        if (themePackManager == null) {
            try { res.put("ok", false); res.put("error", "테마 저장소가 준비되지 않았습니다."); } catch (Exception ignored) {}
            return res;
        }
        try {
            ThemePackManager.ThemePack pack = themePackManager.installThemeZip(zipBytes);
            config.setThemePack(pack.id);
            scheduleUiNotify(0L);
            res.put("ok", true);
            res.put("theme", pack.toSummaryJson(true));
            res.put("activeTheme", pack.id);
            res.put("themes", themePackManager.listAllThemesJson(pack.id));
            res.put("palette", getWebThemePaletteMap());
        } catch (Exception e) {
            try {
                res.put("ok", false);
                res.put("error", e.getMessage() != null ? e.getMessage() : "테마 팩 설치 실패");
            } catch (Exception ignored) {}
        }
        return res;
    }

    public boolean activateThemePack(String themeId) {
        if (!Config.FEATURE_THEME_PACKS || themeId == null || config == null) return false;
        String clean = themeId.trim().toLowerCase(Locale.US);
        if (!ThemePackManager.BUILTIN_ID.equals(clean)) {
            if (themePackManager == null || themePackManager.getThemePack(clean) == null) {
                return false;
            }
        }
        config.setThemePack(clean);
        scheduleUiNotify(0L);
        return true;
    }

    public boolean deleteThemePack(String themeId) {
        if (themePackManager == null || themeId == null) return false;
        String clean = themeId.trim().toLowerCase(Locale.US);
        boolean deleted = themePackManager.deleteTheme(clean);
        if (deleted) {
            if (clean.equals(config.getThemePack())) {
                config.setThemePack(Config.DEFAULT_THEME_PACK);
            }
            scheduleUiNotify(0L);
        }
        return deleted;
    }

    public String getWebThemePaletteCss() {
        String activeId = config != null ? config.getThemePack() : Config.DEFAULT_THEME_PACK;
        String eff = resolveCurrentEffTheme();
        if (themePackManager != null) {
            return themePackManager.buildWebPaletteCss(activeId, eff);
        }
        return LocalConfigHtml.resolveThemePaletteCss(activeId, eff);
    }

    public JSONObject getWebThemePaletteMap() {
        String activeId = config != null ? config.getThemePack() : Config.DEFAULT_THEME_PACK;
        String eff = resolveCurrentEffTheme();
        if (themePackManager != null) {
            return themePackManager.buildWebPaletteMap(activeId, eff);
        }
        return new JSONObject();
    }

    public void checkAppUpdateNow() {
        if (appUpdater != null) appUpdater.checkNowAsync();
    }

    public void installAppUpdateNow() {
        if (appUpdater != null) appUpdater.downloadAndInstallAsync();
    }

    public String regenerateSetupPin() {
        String pin = config.regenerateSetupPin();
        if (localConfigServer != null) localConfigServer.clearAuthStateAndLockout();
        scheduleUiNotify(0L);
        return pin;
    }

    public String resetConfigToDefaults() {
        String pin = config.resetToDefaults();
        if (localConfigServer != null) localConfigServer.clearAuthStateAndLockout();
        reloadAllConnections();
        return pin;
    }

    public String setCustomSetupPin(String rawPin) {
        String err = config.setCustomSetupPin(rawPin);
        if (err == null) {
            if (localConfigServer != null) localConfigServer.clearAuthStateAndLockout();
            scheduleUiNotify(0L);
        }
        return err;
    }

    private String resolveCurrentEffTheme() {
        try {
            android.content.SharedPreferences np = getSharedPreferences("wallpad_native_prefs", MODE_PRIVATE);
            String tm = np.getString("wallpad_theme_mode", "auto");
            if ("day".equals(tm) || "night".equals(tm)) return tm;
            int hr = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY);
            return (hr < 6 || hr >= 18) ? "night" : "day";
        } catch (Exception e) {
            return "day";
        }
    }

    public boolean hasPendingCrashReport() {
        return CrashReporter.hasPendingReport(this);
    }

    public JSONObject getPendingCrashReportJson() {
        return CrashReporter.readPendingReport(this);
    }

    public JSONObject getLastCrashReportJson() {
        return CrashReporter.readLastReport(this);
    }

    public void sendPendingCrashReport(final CrashReporter.SendCallback onDone) {
        CrashReporter.sendPendingReportAsync(this, config, new CrashReporter.SendCallback() {
            @Override
            public void onComplete(boolean ok, String message) {
                scheduleUiNotify(0L);
                if (onDone != null) onDone.onComplete(ok, message);
            }
        });
    }

    public void sendPendingCrashReport(final Runnable onDone) {
        sendPendingCrashReport(new CrashReporter.SendCallback() {
            @Override
            public void onComplete(boolean ok, String message) {
                if (onDone != null) onDone.run();
            }
        });
    }

    public void dismissPendingCrashReport() {
        CrashReporter.dismissPendingReport(this);
        scheduleUiNotify(0L);
    }

    public JSONObject buildCrashApiJson() {
        JSONObject res = new JSONObject();
        try {
            JSONObject pending = getPendingCrashReportJson();
            JSONObject last = getLastCrashReportJson();
            JSONObject shown = pending != null ? pending : last;
            res.put("ok", true);
            res.put("hasPending", pending != null);
            res.put("hasReport", shown != null);
            res.put("endpointConfigured", config != null && config.hasCrashReportEndpoint());
            res.put("report", shown != null ? shown : JSONObject.NULL);
        } catch (Exception ignored) {}
        return res;
    }

    private JSONObject sendCrashReportSync() {
        CrashReporter.SendResult r = CrashReporter.sendReportSync(this, config, false);
        scheduleUiNotify(0L);
        JSONObject res = new JSONObject();
        try {
            res.put("ok", r.ok);
            res.put("message", r.message);
        } catch (Exception ignored) {}
        return res;
    }

    private JSONObject sendDiagnosticsReportSync() {
        CrashReporter.SendResult r = CrashReporter.sendDiagnosticsSync(this, config, buildDiagnosticsJson());
        JSONObject res = new JSONObject();
        try {
            res.put("ok", r.ok);
            res.put("message", r.message);
        } catch (Exception ignored) {}
        return res;
    }

    public JSONObject buildDiagnosticsJson() {
        JSONObject d = new JSONObject();
        try {
            d.put("appVersion", appUpdater != null ? appUpdater.getCurrentVersion() : "1.0.0");
            d.put("androidSdk", android.os.Build.VERSION.SDK_INT);
            d.put("manufacturer", android.os.Build.MANUFACTURER == null ? "" : android.os.Build.MANUFACTURER);
            d.put("model", android.os.Build.MODEL == null ? "" : android.os.Build.MODEL);
            d.put("mode", config.getConfigMode());
            d.put("driverId", wallpadDriver != null ? wallpadDriver.getDriverId() : WallpadDriverFactory.DRIVER_GENERIC);
            d.put("pamBound", wallpadDriver != null && wallpadDriver.isConnected());
            JSONObject pamSnap = wallpadDriver != null ? wallpadDriver.buildUiSnapshot() : new JSONObject();
            JSONObject caps = pamSnap.optJSONObject("capabilities");
            d.put("capabilities", caps != null ? caps : new JSONObject());
            d.put("deviceSchemas", wallpadDriver != null ? wallpadDriver.buildDiagnosticsSchema() : new org.json.JSONArray());
        } catch (Exception ignored) {}
        return d;
    }

    public void setAutoUpdateEnabled(boolean enabled) {
        config.setAutoUpdateEnabled(enabled);
        scheduleUiNotify(0L);
    }

    public void setRemoteDoorUnlockEnabled(boolean enabled) {
        config.setRemoteDoorUnlockEnabled(enabled);
        scheduleUiNotify(0L);
    }

    public void setStandbyMode(boolean standby) {
        if (elevatorClient != null) elevatorClient.setStandbyMode(standby);
    }

    public DeviceCustomization getDeviceCustomization() {
        return config.getCustomization();
    }

    public void saveDeviceCustomization(DeviceCustomization dc) {
        config.setCustomization(dc);
    }

    public boolean updateConfigFromJson(JSONObject update) {
        return config.applyUpdateJson(update);
    }

    public JSONObject fetchHaEntityCatalog() {
        return haRestClient.fetchEntityCatalog();
    }

    public void checkWeatherNow() {
        if (openMeteoWeatherClient != null) {
            openMeteoWeatherClient.refreshAsync();
        }
    }

    public void reloadAllConnections() {
        if (wallpadDriver != null) {
            wallpadDriver.setCustomization(config.getCustomization());
            wallpadDriver.loadDevices();
        }
        if (elevatorClient != null) elevatorClient.onConfigReloaded();
        if (openMeteoWeatherClient != null) openMeteoWeatherClient.onConfigReloaded();
        if (haRestClient != null) haRestClient.triggerReconnect();
        if (mqttBridgeClient != null) {
            mqttBridgeClient.triggerReconnect();
            if (mqttBridgeClient.isConnected()) {
                mqttBridgeClient.publishDiscovery(wallpadDriver, edsCctvClient != null && edsCctvClient.eds.available);
                publishAllStateToMqtt();
            }
        }
        scheduleUiNotify(0L);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        Log.i(TAG, "WallpadBridgeService onCreate");

        config = new Config(this);
        if (Config.FEATURE_THEME_PACKS) {
            themePackManager = new ThemePackManager(new java.io.File(getFilesDir(), "themes"));
        }
        CrashReporter.install(getApplicationContext(), config, "init");
        CrashReporter.addBreadcrumb("service_start");
        CrashReporter.addBreadcrumb("mode=" + config.getConfigMode());
        powerLockHelper = new PowerLockHelper(this);
        nativeElevatorSuppressor = new NativeElevatorSuppressor(this);
        ttsAudioManager = new TtsAudioManager(this, config);
        ttsAudioManager.setElevatorSuppressor(nativeElevatorSuppressor);

        wallpadDriver = WallpadDriverFactory.create(this);
        CrashReporter.install(getApplicationContext(), config, wallpadDriver.getDriverId());
        CrashReporter.addBreadcrumb("driver=" + wallpadDriver.getDriverId());
        wallpadDriver.setCustomization(config.getCustomization());
        wallpadDriver.addListener(new PamManager.Listener() {
            @Override
            public void onPamDeviceChanged(PamManager.DeviceState device) {
                publishSinglePamDeviceToMqtt(device);
                scheduleUiNotify(0L);
            }

            @Override
            public void onPamSnapshotReady() {
                if (mqttBridgeClient != null && mqttBridgeClient.isConnected()) {
                    mqttBridgeClient.publishDiscovery(wallpadDriver, edsCctvClient != null && edsCctvClient.eds.available);
                    publishAllStateToMqtt();
                }
                scheduleUiNotify();
            }

            @Override
            public void onWallElevatorCall(String direction) {
                handleWallElevatorCall(direction);
            }
        });

        elevatorClient = new ElevatorClient(config, new ElevatorClient.Listener() {
            @Override
            public void onElevatorUpdated(ElevatorClient.Status status) {
                evaluateElevatorAlert(status);
                publishElevatorToMqtt(status);
                scheduleUiNotify();
            }
        });

        edsCctvClient = new EdsCctvClient(config, new EdsCctvClient.Listener() {
            @Override
            public void onEdsCctvUpdated() {
                if (edsCctvClient.eds.available && mqttBridgeClient != null && mqttBridgeClient.isConnected()) {
                    mqttBridgeClient.publishDiscovery(wallpadDriver, true);
                    publishEdsToMqtt();
                }
                scheduleUiNotify();
            }
        });

        sipVisitorManager = new SipVisitorManager(this, config, new SipVisitorManager.Listener() {
            @Override
            public void onEntryOrVisitorUpdated(boolean visitorImageUpdated) {
                boolean callOn = sipVisitorManager.isCallActive();
                if (ttsAudioManager != null) {
                    ttsAudioManager.setCallActive(callOn);
                }
                evaluateNoticeAlert();
                publishEntryToMqtt(visitorImageUpdated);
                scheduleUiNotify(0L);
            }

            @Override
            public void onCarArrived(String title, String detail, boolean isVisitor) {
                if (mqttBridgeClient != null && mqttBridgeClient.isConnected()) {
                    try {
                        JSONObject payload = new JSONObject();
                        payload.put("title", title);
                        payload.put("detail", detail);
                        payload.put("visitor", isVisitor);
                        payload.put("isVisitor", isVisitor);
                        payload.put("ts", System.currentTimeMillis());
                        mqttBridgeClient.forcePublishString("wallpad/entry/car_arrived", payload.toString(), false);
                    } catch (Exception ignored) {}
                }
            }

            @Override
            public void onComplexEvent(int eventType, String kind, String title, String detail, boolean urgent) {
                handleComplexEvent(eventType, kind, title, detail, urgent);
            }

            @Override
            public void onEmergencyEvent(boolean active, int typeCode, String kind, String title, String detail) {
                handleEmergencyEvent(active, typeCode, kind, title, detail);
            }
        });

        haRestClient = new HaRestClient(config, new HaRestClient.Listener() {
            @Override
            public void onHaStateChanged() {
                // Appliance/safety alerts are pushed in real time from HA automations via MQTT wallpad/cmd/alert
                scheduleUiNotify(0L);
            }
        });

        mqttBridgeClient = new MqttBridgeClient(config, new MqttBridgeClient.CommandHandler() {
            @Override
            public void onMqttCommand(String topic, String payload) {
                handleMqttCommand(topic, payload);
            }
        });

        openMeteoWeatherClient = new OpenMeteoWeatherClient(config, new OpenMeteoWeatherClient.Listener() {
            @Override
            public void onWeatherUpdated() {
                scheduleUiNotify(0L);
            }
        });

        appUpdater = new AppUpdater(this, config, new AppUpdater.Listener() {
            @Override
            public void onUpdaterStatusChanged() {
                scheduleUiNotify(0L);
            }
        });

        localConfigServer = new LocalConfigServer(new LocalConfigServer.HostAdapter() {
            @Override public String getSetupPin() { return config.getSetupPin(); }
            @Override public String regenerateSetupPin() { return WallpadBridgeService.this.regenerateSetupPin(); }
            @Override public JSONObject getSafeConfigJson() { return config.toSafeJson(); }
            @Override public boolean applyConfigUpdate(JSONObject update) { return config.applyUpdateJson(update); }
            @Override public JSONObject getPamDevicesJson() { return wallpadDriver != null ? wallpadDriver.buildUiSnapshot() : new JSONObject(); }
            @Override public JSONObject getHaCatalogJson() { return haRestClient.fetchEntityCatalog(); }
            @Override public JSONObject getUpdaterStatusJson() { return appUpdater.getStatusJson(); }
            @Override public JSONObject checkUpdateNow() { return appUpdater.checkNow(); }
            @Override public JSONObject startUpdateInstall() {
                appUpdater.downloadAndInstallAsync();
                return appUpdater.getStatusJson();
            }
            @Override public String getAppVersion() { return appUpdater.getCurrentVersion(); }
            @Override public String resetToDefaults() { return WallpadBridgeService.this.resetConfigToDefaults(); }
            @Override public JSONObject getDiagnosticsJson() { return WallpadBridgeService.this.buildDiagnosticsJson(); }
            @Override public JSONObject sendDiagnosticsReport() { return WallpadBridgeService.this.sendDiagnosticsReportSync(); }
            @Override public JSONObject getCrashReportJson() { return WallpadBridgeService.this.buildCrashApiJson(); }
            @Override public JSONObject sendCrashReport() { return WallpadBridgeService.this.sendCrashReportSync(); }
            @Override public void clearCrashReport() {
                CrashReporter.clearAllReports(WallpadBridgeService.this);
                scheduleUiNotify(0L);
            }
            @Override public String getThemePack() { return config.getThemePack(); }
            @Override public String getEffTheme() { return WallpadBridgeService.this.resolveCurrentEffTheme(); }
            @Override public String setCustomSetupPin(String pin) { return WallpadBridgeService.this.setCustomSetupPin(pin); }
            @Override public JSONObject getThemesListJson() { return WallpadBridgeService.this.getThemesListJson(); }
            @Override public JSONObject uploadThemeZip(byte[] zipBytes) { return WallpadBridgeService.this.uploadThemeZip(zipBytes); }
            @Override public boolean activateThemePack(String themeId) { return WallpadBridgeService.this.activateThemePack(themeId); }
            @Override public boolean deleteThemePack(String themeId) { return WallpadBridgeService.this.deleteThemePack(themeId); }
            @Override public String getWebThemePaletteCss() { return WallpadBridgeService.this.getWebThemePaletteCss(); }
            @Override public JSONObject getWebThemePaletteMap() { return WallpadBridgeService.this.getWebThemePaletteMap(); }
        });

        config.setReloadListener(new Config.ReloadListener() {
            @Override
            public void onConfigReloaded() {
                reloadAllConnections();
            }
        });

        sipIntercomBridge = new SipIntercomBridge(this, config);
        sipVisitorManager.setIntercomBridge(sipIntercomBridge);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        startForegroundCompat();
        if (!started) {
            started = true;
            if (powerLockHelper != null) powerLockHelper.acquire();
            WatchdogReceiver.schedule(this);
            wallpadDriver.start();
            elevatorClient.start();
            edsCctvClient.start();
            boolean isNativeWallpad = wallpadDriver != null && wallpadDriver.hasNativeVendorHome();
            if (isNativeWallpad) {
                sipVisitorManager.start();
            }
            haRestClient.start();
            mqttBridgeClient.start();
            openMeteoWeatherClient.start();
            appUpdater.start();
            localConfigServer.start();
            if (isNativeWallpad) {
                sipIntercomBridge.start();
            }
        }
        return START_STICKY;
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        Log.w(TAG, "Task removed; scheduling quick WallpadBridgeService restart");
        WatchdogReceiver.scheduleQuickRestart(this, 2000L);
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onDestroy() {
        started = false;
        mainHandler.removeCallbacks(alertExpireRunnable);
        mainHandler.removeCallbacks(elevatorSuppressionEndRunnable);
        mainHandler.removeCallbacks(wallElevatorResetRunnable);
        for (Runnable r : pendingReconciles.values()) {
            mainHandler.removeCallbacks(r);
        }
        pendingReconciles.clear();
        if (nativeElevatorSuppressor != null) nativeElevatorSuppressor.end();
        if (powerLockHelper != null) powerLockHelper.release();
        elevatorExec.shutdownNow();
        if (sipIntercomBridge != null) sipIntercomBridge.stop();
        if (localConfigServer != null) localConfigServer.stop();
        if (appUpdater != null) appUpdater.stop();
        if (openMeteoWeatherClient != null) openMeteoWeatherClient.stop();
        if (mqttBridgeClient != null) mqttBridgeClient.stop();
        if (haRestClient != null) haRestClient.stop();
        if (sipVisitorManager != null) sipVisitorManager.stop();
        if (edsCctvClient != null) edsCctvClient.stop();
        if (elevatorClient != null) elevatorClient.stop();
        if (wallpadDriver != null) wallpadDriver.stop();
        if (ttsAudioManager != null) ttsAudioManager.stop();
        if (instance == this) instance = null;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void startForegroundCompat() {
        try {
            Intent launchIntent = new Intent(this, MainActivity.class);
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            PendingIntent pi = PendingIntent.getActivity(this, 0, launchIntent, PendingIntent.FLAG_UPDATE_CURRENT);
            Notification notif = new Notification.Builder(this)
                    .setContentTitle("Open Wallpad")
                    .setContentText("Home Assistant & 단지망 브리지 실행 중")
                    .setSmallIcon(R.drawable.ic_launcher)
                    .setContentIntent(pi)
                    .setOngoing(true)
                    .build();
            startForeground(NOTIFICATION_ID, notif);
        } catch (Exception e) {
            Log.e(TAG, "startForeground failed", e);
        }
    }

    // ---------- Direct calls from MainActivity / WebView ----------

    public JSONObject buildFullStateSnapshot() {
        JSONObject root = new JSONObject();
        try {
            JSONObject conn = new JSONObject();
            conn.put("pam", wallpadDriver != null && wallpadDriver.isConnected());
            conn.put("mqtt", mqttBridgeClient.isConnected());
            conn.put("mqttConfigured", config.isMqttConfigured());
            conn.put("ha", haRestClient.isOnline());
            conn.put("haConfigured", config.isHaConfigured());
            conn.put("standalone", config.isStandaloneMode());
            conn.put("weatherOnline", openMeteoWeatherClient != null && openMeteoWeatherClient.isOnline());
            conn.put("elevator", elevatorClient.getStatus().online);
            conn.put("elevatorConfigured", config.isElevatorConfigured());
            conn.put("eds", edsCctvClient.eds.available);
            conn.put("intercom", sipIntercomBridge != null && sipIntercomBridge.isBridgeConnected());
            conn.put("dong", config.dong);
            conn.put("ho", config.ho);
            conn.put("personEntity", config.personEntity);
            conn.put("standbyTimeoutSec", config.getStandbyTimeoutSec());
            conn.put("voiceAlertEnabled", config.getVoiceAlertEnabled());
            conn.put("voiceQuietNight", config.getVoiceQuietNight());
            conn.put("voiceProfile", config.getVoiceProfile());
            conn.put("dayBrightnessPct", config.getDayBrightnessPct());
            conn.put("nightBrightnessPct", config.getNightBrightnessPct());
            conn.put("sleepMode", config.getSleepMode());
            conn.put("remoteDoorUnlockEnabled", config.isRemoteDoorUnlockEnabled());
            root.put("conn", conn);

            if (activeAlert != null && System.currentTimeMillis() > activeAlertExpiresAt) {
                activeAlert = null;
            }
            root.put("activeAlert", activeAlert != null ? activeAlert : JSONObject.NULL);

            JSONObject drv = new JSONObject();
            if (wallpadDriver != null) {
                drv.put("id", wallpadDriver.getDriverId());
                drv.put("vendorName", wallpadDriver.getVendorName());
                drv.put("vendorLabelKo", wallpadDriver.getVendorLabelKo());
                drv.put("modelLabel", wallpadDriver.getModelLabel());
                drv.put("hasNativeVendorHome", wallpadDriver.hasNativeVendorHome());
                drv.put("hasNativeCctv", wallpadDriver.hasNativeCctv());
            } else {
                drv.put("id", WallpadDriverFactory.DRIVER_GENERIC);
                drv.put("vendorName", "Generic");
                drv.put("vendorLabelKo", "");
                drv.put("modelLabel", "Android Tablet");
                drv.put("hasNativeVendorHome", false);
                drv.put("hasNativeCctv", false);
            }
            root.put("driver", drv);
            root.put("pam", wallpadDriver != null ? wallpadDriver.buildUiSnapshot() : new JSONObject());
            root.put("elevator", elevatorClient.toJson());
            root.put("entry", sipVisitorManager.toJson());
            root.put("edsCctv", edsCctvClient.toJson());
            root.put("ha", haRestClient.toJson());
            root.put("standaloneWeather", openMeteoWeatherClient != null ? openMeteoWeatherClient.toJson() : new JSONObject());
            root.put("customConfig", config.getCustomization() != null ? config.getCustomization().toJson() : new JSONObject());
            JSONObject appCfgJson = config.toSafeJson();
            if (themePackManager != null) {
                appCfgJson.put("installedThemes", themePackManager.listAllThemesJson(config.getThemePack()));
            }
            root.put("appConfig", appCfgJson);
            // Local UI snapshot only (NEVER published to MQTT)
            root.put("setupWebUrl", localConfigServer != null ? localConfigServer.getServerUrl() : "");
            root.put("setupPin", config.getSetupPin());
            root.put("hasPendingCrashReport", hasPendingCrashReport());
            root.put("updater", appUpdater != null ? appUpdater.getStatusJson() : new JSONObject());
            JSONObject appl = new JSONObject();
            boolean wRun = (washerHighSinceMs > 0L);
            int wElapsedMin = wRun ? (int) Math.max(0L, (System.currentTimeMillis() - washerHighSinceMs) / 60000L) : 0;
            appl.put("washerRunning", wRun);
            appl.put("washerElapsedMin", wElapsedMin);
            root.put("appliances", appl);
        } catch (Exception e) {
            Log.e(TAG, "buildFullStateSnapshot error", e);
        }
        return root;
    }

    public boolean sendPamCommand(String rootUuid, String subUuid, String sort, String value) {
        return wallpadDriver != null && wallpadDriver.sendCommand(rootUuid, subUuid, sort, value);
    }

    public boolean sendPamByDevice(String commaxDevice, int deviceNumber, String sort, String value) {
        return wallpadDriver != null && wallpadDriver.sendByDevice(commaxDevice, deviceNumber, sort, value);
    }

    public boolean callElevator(boolean isUp) {
        boolean ok = elevatorClient.callElevator(isUp);
        if (ok) {
            evWasCalling = true;
            evCallingSinceMs = System.currentTimeMillis();
            ElevatorClient.Status st = elevatorClient.getStatus();
            int hf = parseHomeFloor(config.ho);
            evSawAwayWhileCalling = (st.basement || st.floor != hf);
            beginNativeElevatorSuppression();
            maybeEmitElevatorBriefing(true);
            scheduleUiNotify(0L);
        }
        return ok;
    }

    public void trackExternalElevatorCall(String source) {
        evWasCalling = true;
        evCallingSinceMs = System.currentTimeMillis();
        ElevatorClient.Status st = elevatorClient.getStatus();
        int hf = parseHomeFloor(config.ho);
        evSawAwayWhileCalling = (st.basement || st.floor != hf);
        elevatorClient.triggerFastPoll(120000L);
        beginNativeElevatorSuppression();
        // Suppress native Commax arrival audio; the banner stays silent at call time and app TTS announces arrival.
        maybeEmitElevatorBriefing(false);
        Log.i(TAG, "Tracking external elevator call: " + source);
    }

    void handleWallElevatorCall(String direction) {
        String dir = (direction == null || direction.isEmpty()) ? "down" : direction;
        trackExternalElevatorCall("pam_wall_switch_" + dir);
        if (mqttBridgeClient != null && mqttBridgeClient.isConnected()) {
            mqttBridgeClient.forcePublishString("wallpad/elevator/wall_call", "ON", true);
        }
        mainHandler.removeCallbacks(wallElevatorResetRunnable);
        mainHandler.postDelayed(wallElevatorResetRunnable, 3000L);
    }

    private void beginNativeElevatorSuppression() {
        if (nativeElevatorSuppressor != null) {
            nativeElevatorSuppressor.begin();
        }
        mainHandler.removeCallbacks(elevatorSuppressionEndRunnable);
        mainHandler.postDelayed(elevatorSuppressionEndRunnable, 152000L);
    }

    private void scheduleNativeElevatorSuppressionEnd(long delayMs) {
        mainHandler.removeCallbacks(elevatorSuppressionEndRunnable);
        if (delayMs <= 0L) {
            if (nativeElevatorSuppressor != null) {
                nativeElevatorSuppressor.end();
            }
        } else {
            mainHandler.postDelayed(elevatorSuppressionEndRunnable, delayMs);
        }
    }

    public void callElevatorAsync(final boolean isUp, final ElevatorCallback cb) {
        elevatorExec.execute(new Runnable() {
            @Override
            public void run() {
                boolean ok = callElevator(isUp);
                if (cb != null) {
                    cb.onResult(ok);
                }
            }
        });
    }

    public boolean openLobbyDoor() {
        return sipVisitorManager.openLobbyDoor();
    }

    public boolean openFrontDoor() {
        return sipVisitorManager.openFrontDoor();
    }

    public void cancelLobbyAutoOpen() {
        sipVisitorManager.cancelLobbyAutoOpen();
    }

    public void monitorFrontDoor() {
        sipVisitorManager.monitorFrontDoor();
    }

    public void dismissCall() {
        sipVisitorManager.dismissCall();
    }

    public boolean openVideoCall() {
        return sipVisitorManager.openVideoCall();
    }

    public void setLobbyAutoOpenMode(String mode) {
        config.setLobbyAutoOpenMode(mode);
        publishEntryToMqtt(false);
        scheduleUiNotify();
    }

    public void setStandbyTimeoutSec(int sec) {
        config.setStandbyTimeoutSec(sec);
        scheduleUiNotify();
    }

    public void setVoicePrefs(boolean enabled, boolean quietNight) {
        config.setVoiceAlertEnabled(enabled);
        config.setVoiceQuietNight(quietNight);
        scheduleUiNotify(0L);
    }

    public void setVoiceProfile(String voice) {
        config.setVoiceProfile(voice);
        scheduleUiNotify(0L);
    }

    public void setBrightnessPrefs(int dayPct, int nightPct) {
        config.setDayBrightnessPct(dayPct);
        config.setNightBrightnessPct(nightPct);
        scheduleUiNotify(0L);
    }

    public void setSleepMode(String mode) {
        config.setSleepMode(mode);
        scheduleUiNotify(0L);
    }

    public void testVoiceAlert() {
        emitAlert("test", "음성 안내 테스트", "안녕하세요. 우리집 월패드 음성 안내가 정상 작동 중입니다.", true, true);
    }

    public void dismissAlert() {
        mainHandler.removeCallbacks(alertExpireRunnable);
        activeAlert = null;
        activeAlertExpiresAt = 0L;
        scheduleUiNotify(0L);
    }

    public void refreshForecasts() {
        haRestClient.refreshForecastsAsync();
    }

    public void callHaService(String domain, String service, String dataJson) {
        haRestClient.callServiceAsync(domain, service, dataJson);
    }

    public void rescanVisitors() {
        sipVisitorManager.rescanVisitors();
    }

    public void triggerReconnect() {
        if (wallpadDriver != null) wallpadDriver.loadDevices();
        haRestClient.triggerReconnect();
        if (mqttBridgeClient != null) {
            mqttBridgeClient.publishDiscovery(wallpadDriver, edsCctvClient != null && edsCctvClient.eds.available);
            publishAllStateToMqtt();
        }
        scheduleUiNotify();
    }

    // ---------- MQTT Command Handling ----------

    private void handleMqttCommand(String topic, String payload) {
        if ("__connected__".equals(topic)) {
            Log.i(TAG, "MQTT connected, publishing HA Discovery and full state");
            mqttBridgeClient.publishDiscovery(wallpadDriver, edsCctvClient.eds.available);
            publishAllStateToMqtt();
            scheduleUiNotify();
            return;
        }
        if (topic == null) return;
        String val = payload == null ? "" : payload.trim();
        Log.i(TAG, "MQTT cmd: " + topic + " = " + val);

        try {
            if (topic.startsWith("wallpad/cmd/light/") && topic.endsWith("/brightness/set")) {
                final int num = parseSegmentInt(topic, 3);
                if (num >= 1) {
                    int lvl = Math.max(0, Math.min(100, (int) Math.round(Double.parseDouble(val))));
                    String lvlStr = String.valueOf(lvl);
                    if (wallpadDriver.sendByCategory("light", num, lvlStr, "switchDimmer", "switchMultilevel", "dimmingLevel", "brightness")) {
                        publishOptimisticAndReconcile("wallpad/pam/light/" + num + "/brightness", lvlStr, "light", num);
                    }
                }
            } else if (topic.startsWith("wallpad/cmd/light/") && topic.endsWith("/set")) {
                final int num = parseSegmentInt(topic, 3);
                if (num >= 1) {
                    String norm = normalizeOnOff(val);
                    if (wallpadDriver.sendByDevice("light", num, "switchBinary", norm)) {
                        publishOptimisticAndReconcile("wallpad/pam/light/" + num + "/state", norm, "light", num);
                    }
                }
            } else if ("wallpad/cmd/main_switch/set".equals(topic)) {
                String norm = normalizeOnOff(val);
                if (wallpadDriver.sendByDevice("mainSwitch", 1, "switchBinary", norm)) {
                    publishOptimisticAndReconcile("wallpad/pam/main_switch/state", norm, "mainSwitch", 1);
                }
            } else if (topic.startsWith("wallpad/cmd/heater/") && topic.endsWith("/mode/set")) {
                final int num = parseSegmentInt(topic, 3);
                String mode = "heat".equalsIgnoreCase(val) ? "heat" : "off";
                if (num >= 1) {
                    boolean ok = wallpadDriver.sendByDevice("thermostat", num, "thermostatMode", mode);
                    String devType = "thermostat";
                    if (!ok) {
                        ok = wallpadDriver.sendByDevice("boiler", num, "thermostatMode", mode);
                        devType = "boiler";
                    }
                    if (ok) {
                        publishOptimisticAndReconcile("wallpad/pam/heater/" + num + "/mode", mode, devType, num);
                    }
                }
            } else if (topic.startsWith("wallpad/cmd/heater/") && topic.endsWith("/target_temp/set")) {
                final int num = parseSegmentInt(topic, 3);
                int temp = Math.max(5, Math.min(40, (int) Math.round(Double.parseDouble(val))));
                if (num >= 1) {
                    String tempStr = String.valueOf(temp);
                    boolean ok = wallpadDriver.sendByDevice("thermostat", num, "thermostatSetpoint", tempStr);
                    String devType = "thermostat";
                    if (!ok) {
                        ok = wallpadDriver.sendByDevice("boiler", num, "thermostatSetpoint", tempStr);
                        devType = "boiler";
                    }
                    if (ok) {
                        publishOptimisticAndReconcile("wallpad/pam/heater/" + num + "/target_temp", tempStr, devType, num);
                    }
                }
            } else if ("wallpad/cmd/boiler_away/set".equals(topic)) {
                String norm = normalizeOnOff(val);
                String awayVal = "on".equals(norm) ? "awayOn" : "awayOff";
                boolean ok = wallpadDriver.sendByDevice("thermostat", 1, "thermostatAwayMode", awayVal);
                String devType = "thermostat";
                if (!ok) {
                    ok = wallpadDriver.sendByDevice("boiler", 1, "thermostatAwayMode", awayVal);
                    devType = "boiler";
                }
                if (ok) {
                    publishOptimisticAndReconcile("wallpad/pam/boiler_away/state", norm, devType, 1);
                }
            } else if ("wallpad/cmd/fan/set".equals(topic)) {
                String norm = normalizeOnOff(val);
                if (wallpadDriver.sendByDevice("fanSystem", 1, "switchBinary", norm)) {
                    publishOptimisticAndReconcile("wallpad/pam/fan/state", norm, "fanSystem", 1);
                }
            } else if ("wallpad/cmd/fan/speed/set".equals(topic)) {
                int step = (int) Math.round(Double.parseDouble(val));
                if (step <= 0) {
                    if (wallpadDriver.sendByDevice("fanSystem", 1, "switchBinary", "off")) {
                        publishOptimisticAndReconcile("wallpad/pam/fan/state", "off", "fanSystem", 1);
                        publishOptimisticAndReconcile("wallpad/pam/fan/speed", "0", "fanSystem", 1);
                    }
                } else {
                    ensureFanSystemPowerOn();
                    String speed = mapSpeedStepToPamFan(step);
                    wallpadDriver.sendByDevice("fanSystem", 1, "modeBinary", "manual");
                    try { Thread.sleep(150L); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); return; }
                    if (wallpadDriver.sendByDevice("fanSystem", 1, "fanSpeed", speed)) {
                        publishOptimisticAndReconcile("wallpad/pam/fan/state", "on", "fanSystem", 1);
                        publishOptimisticAndReconcile("wallpad/pam/fan/speed", String.valueOf(Math.min(3, step)), "fanSystem", 1);
                        publishOptimisticAndReconcile("wallpad/pam/fan/preset", mapPamFanToPreset(speed), "fanSystem", 1);
                    }
                }
            } else if ("wallpad/cmd/fan/preset/set".equals(topic)) {
                ensureFanSystemPowerOn();
                if ("Night".equalsIgnoreCase(val) || "취침".equals(val) || "sleeping".equalsIgnoreCase(val)) {
                    if (wallpadDriver.sendByDevice("fanSystem", 1, "modeBinary", "sleeping")) {
                        publishOptimisticAndReconcile("wallpad/pam/fan/state", "on", "fanSystem", 1);
                        publishOptimisticAndReconcile("wallpad/pam/fan/preset", "Night", "fanSystem", 1);
                    }
                } else if ("Auto".equalsIgnoreCase(val) || "자동".equals(val)) {
                    if (wallpadDriver.sendByDevice("fanSystem", 1, "modeBinary", "auto")) {
                        publishOptimisticAndReconcile("wallpad/pam/fan/state", "on", "fanSystem", 1);
                        publishOptimisticAndReconcile("wallpad/pam/fan/preset", "Auto", "fanSystem", 1);
                    }
                } else if ("Bypass".equalsIgnoreCase(val) || "바이패스".equals(val)) {
                    if (wallpadDriver.sendByDevice("fanSystem", 1, "modeBinary", "bypass")) {
                        publishOptimisticAndReconcile("wallpad/pam/fan/state", "on", "fanSystem", 1);
                        publishOptimisticAndReconcile("wallpad/pam/fan/preset", "Bypass", "fanSystem", 1);
                    }
                } else {
                    String speed = mapFanPresetToPam(val);
                    wallpadDriver.sendByDevice("fanSystem", 1, "modeBinary", "manual");
                    try { Thread.sleep(150L); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); return; }
                    if (wallpadDriver.sendByDevice("fanSystem", 1, "fanSpeed", speed)) {
                        publishOptimisticAndReconcile("wallpad/pam/fan/state", "on", "fanSystem", 1);
                        publishOptimisticAndReconcile("wallpad/pam/fan/preset", mapPamFanToPreset(speed), "fanSystem", 1);
                    }
                }
            } else if ("wallpad/cmd/fan/timer/set".equals(topic)) {
                String mins = mapTimerLabelToPamMinutes(val);
                if (wallpadDriver.sendByDevice("fanSystem", 1, "reservation", mins)) {
                    publishOptimisticAndReconcile("wallpad/pam/fan/timer", mapPamMinutesToTimerLabel(mins), "fanSystem", 1);
                }
            } else if ("wallpad/cmd/fan/filter_reset".equals(topic)) {
                wallpadDriver.sendByDevice("fanSystem", 1, "filterReset", "on");
            } else if ("wallpad/cmd/air_cleaner/set".equals(topic)) {
                String norm = normalizeOnOff(val);
                if (wallpadDriver.sendByDevice("airCleaner", 1, "switchBinary", norm)) {
                    publishOptimisticAndReconcile("wallpad/pam/air_cleaner/state", norm, "airCleaner", 1);
                }
            } else if ("wallpad/cmd/air_cleaner/preset/set".equals(topic)) {
                String trimmed = val == null ? "" : val.trim();
                PamManager.DeviceState cleaner = wallpadDriver.findDevice("airCleaner", 1);
                if (cleaner != null && !"on".equalsIgnoreCase(cleaner.getVal("switchBinary", "off"))) {
                    wallpadDriver.sendByDevice("airCleaner", 1, "switchBinary", "on");
                    try {
                        Thread.sleep(150L);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
                if ("자동".equals(trimmed) || "auto".equalsIgnoreCase(trimmed)) {
                    if (wallpadDriver.sendByDevice("airCleaner", 1, "modeBinary", "auto")) {
                        publishOptimisticAndReconcile("wallpad/pam/air_cleaner/state", "on", "airCleaner", 1);
                        publishOptimisticAndReconcile("wallpad/pam/air_cleaner/preset", "자동", "airCleaner", 1);
                    }
                } else {
                    String speed = mapAirCleanerPresetToPamSpeed(trimmed);
                    wallpadDriver.sendByDevice("airCleaner", 1, "modeBinary", "manual");
                    try {
                        Thread.sleep(150L);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                    if (wallpadDriver.sendByDevice("airCleaner", 1, "fanSpeed", speed)) {
                        publishOptimisticAndReconcile("wallpad/pam/air_cleaner/state", "on", "airCleaner", 1);
                        publishOptimisticAndReconcile("wallpad/pam/air_cleaner/preset", mapPamFanToPreset(speed), "airCleaner", 1);
                    }
                }
            } else if ("wallpad/cmd/air_cleaner/timer/set".equals(topic)) {
                String mins = mapTimerLabelToPamMinutes(val);
                if (wallpadDriver.sendByDevice("airCleaner", 1, "reservation", mins)) {
                    publishOptimisticAndReconcile("wallpad/pam/air_cleaner/timer", mapPamMinutesToTimerLabel(mins), "airCleaner", 1);
                }
            } else if ("wallpad/cmd/air_cleaner/filter_reset".equals(topic)) {
                wallpadDriver.sendByDevice("airCleaner", 1, "filterReset", "on");
            } else if ("wallpad/cmd/gas/close".equals(topic)) {
                // Close-only for home gas safety (never optimistic; wait for hardware confirmation)
                wallpadDriver.sendByDevice("gasLock", 1, "gasLock", "lock");
            } else if (topic.startsWith("wallpad/cmd/aircon/") && topic.endsWith("/mode/set")) {
                final int num = parseSegmentInt(topic, 3);
                if (num >= 1) {
                    String mode = val.toLowerCase(Locale.US);
                    if ("off".equals(mode)) {
                        if (wallpadDriver.sendByCategory("aircon", num, "off", "switchBinary", "airconMode", "hvacMode", "thermostatMode")) {
                            publishOptimisticAndReconcile("wallpad/pam/aircon/" + num + "/mode", "off", "aircon", num);
                        }
                    } else {
                        wallpadDriver.sendByCategory("aircon", num, "on", "switchBinary");
                        if (wallpadDriver.sendByCategory("aircon", num, mode, "airconMode", "hvacMode", "thermostatMode", "modeBinary")) {
                            publishOptimisticAndReconcile("wallpad/pam/aircon/" + num + "/mode", mode, "aircon", num);
                        }
                    }
                }
            } else if (topic.startsWith("wallpad/cmd/aircon/") && topic.endsWith("/target_temp/set")) {
                final int num = parseSegmentInt(topic, 3);
                int temp = Math.max(18, Math.min(30, (int) Math.round(Double.parseDouble(val))));
                if (num >= 1) {
                    String tempStr = String.valueOf(temp);
                    if (wallpadDriver.sendByCategory("aircon", num, tempStr, "coolingSetpoint", "thermostatSetpoint")) {
                        publishOptimisticAndReconcile("wallpad/pam/aircon/" + num + "/target_temp", tempStr, "aircon", num);
                    }
                }
            } else if (topic.startsWith("wallpad/cmd/aircon/") && topic.endsWith("/fan_mode/set")) {
                final int num = parseSegmentInt(topic, 3);
                if (num >= 1 && wallpadDriver.sendByCategory("aircon", num, val.toLowerCase(Locale.US), "fanSpeed")) {
                    publishOptimisticAndReconcile("wallpad/pam/aircon/" + num + "/fan_mode", val.toLowerCase(Locale.US), "aircon", num);
                }
            } else if (topic.startsWith("wallpad/cmd/curtain/") && topic.endsWith("/position/set")) {
                final int num = parseSegmentInt(topic, 3);
                int pos = Math.max(0, Math.min(100, (int) Math.round(Double.parseDouble(val))));
                if (num >= 1 && wallpadDriver.sendByCategory("curtain", num, String.valueOf(pos), "position", "targetPosition", "switchMultilevel")) {
                    publishOptimisticAndReconcile("wallpad/pam/curtain/" + num + "/position", String.valueOf(pos), "curtain", num);
                }
            } else if (topic.startsWith("wallpad/cmd/curtain/") && topic.endsWith("/set")) {
                final int num = parseSegmentInt(topic, 3);
                if (num >= 1) {
                    String norm = val.toLowerCase(Locale.US);
                    if (!"open".equals(norm) && !"close".equals(norm) && !"stop".equals(norm)) {
                        norm = "off".equals(norm) ? "close" : "open";
                    }
                    if (wallpadDriver.sendByCategory("curtain", num, norm, "windowCovering", "curtain", "switchBinary")) {
                        publishOptimisticAndReconcile("wallpad/pam/curtain/" + num + "/state", norm, "curtain", num);
                    }
                }
            } else if (topic.startsWith("wallpad/cmd/doorlock/") && topic.endsWith("/set")) {
                final int num = parseSegmentInt(topic, 3);
                if (num >= 1) {
                    String norm = "unlock".equalsIgnoreCase(val) ? "unlock" : "lock";
                    if ("unlock".equals(norm)) {
                        if (!config.isRemoteDoorUnlockEnabled()) {
                            String msg = formatRemoteUnlockDisabledMessage("도어락 잠금 해제", System.currentTimeMillis());
                            reportEntryRejection("Rejected MQTT doorlock unlock: remoteDoorUnlockEnabled is OFF", msg);
                            return;
                        }
                        long now = System.currentTimeMillis();
                        if ((now - lastDoorLockMqttUnlockMs) < MQTT_DOOR_UNLOCK_COOLDOWN_MS) {
                            String skipMsg = formatEntryTimestampedMessage("도어락 잠금 해제 쿨다운(3.5초) 스킵됨", now);
                            reportEntryRejection("Rate-limited MQTT doorlock unlock request: " + skipMsg, skipMsg);
                            return;
                        }
                        lastDoorLockMqttUnlockMs = now;
                    }
                    // Never optimistic for doorLock; wait for hardware confirmation
                    wallpadDriver.sendByCategory("doorLock", num, norm, "doorLock", "lock");
                }
            } else if (topic.startsWith("wallpad/cmd/plug/") && topic.endsWith("/set")) {
                int num = parseSegmentInt(topic, 3);
                if (num >= 1) {
                    String norm = normalizeOnOff(val);
                    if (wallpadDriver.sendByDevice("standbyPowerSwitch", num, "switchBinary", norm)) {
                        publishOptimisticAndReconcile("wallpad/pam/plug/" + num + "/state", norm, "standbyPowerSwitch", num);
                    }
                }
            } else if ("wallpad/cmd/away/set".equals(topic)) {
                String norm = normalizeOnOff(val);
                if (wallpadDriver.sendByDevice("awaySwitch", 1, "switchBinary", norm)) {
                    publishOptimisticAndReconcile("wallpad/pam/away/state", norm, "awaySwitch", 1);
                }
            } else if ("wallpad/cmd/prevent/set".equals(topic)) {
                String norm = normalizeOnOff(val);
                if (wallpadDriver.sendByDevice("preventSwitch", 1, "switchBinary", norm)) {
                    publishOptimisticAndReconcile("wallpad/pam/prevent/state", norm, "preventSwitch", 1);
                }
            } else if ("wallpad/cmd/elevator/call".equals(topic)) {
                boolean isUp = !"down".equalsIgnoreCase(val);
                callElevatorAsync(isUp, null);
            } else if ("wallpad/cmd/elevator/track".equals(topic)) {
                trackExternalElevatorCall(val);
            } else if ("wallpad/cmd/elevator/refresh".equals(topic)) {
                if (elevatorClient != null) elevatorClient.requestImmediateRefresh();
            } else if ("wallpad/cmd/alert".equals(topic)) {
                IncomingAlert alert = parseIncomingAlertJson(payload);
                if (!shouldSuppressDuplicateAlert(alert.dedupKey, System.currentTimeMillis())) {
                    emitAlert(alert.kind, alert.title, alert.message, alert.speak, alert.forceSpeak);
                } else {
                    Log.i(TAG, "Suppressed duplicate MQTT alert: " + alert.dedupKey);
                }
            } else if ("wallpad/cmd/entry/lobby_open".equals(topic)) {
                if (!config.isRemoteDoorUnlockEnabled()) {
                    String msg = formatRemoteUnlockDisabledMessage("공동현관 열기", System.currentTimeMillis());
                    reportEntryRejection("Rejected MQTT lobby_open: remoteDoorUnlockEnabled is OFF", msg);
                    return;
                }
                if (!"OPEN".equalsIgnoreCase(val)) {
                    String msg = formatEntryTimestampedMessage("공동현관 열기 실패 (잘못된 요청)", System.currentTimeMillis());
                    reportEntryRejection("Ignored MQTT lobby_open with unexpected payload: " + val, msg);
                    return;
                }
                long now = System.currentTimeMillis();
                if ((now - lastLobbyMqttUnlockMs) < MQTT_DOOR_UNLOCK_COOLDOWN_MS) {
                    String skipMsg = formatEntryTimestampedMessage("공동현관 열기 쿨다운(3.5초) 스킵됨", now);
                    reportEntryRejection("Rate-limited MQTT lobby_open request: " + skipMsg, skipMsg);
                    return;
                }
                lastLobbyMqttUnlockMs = now;
                sipVisitorManager.openLobbyDoor();
            } else if ("wallpad/cmd/entry/front_door_open".equals(topic)) {
                if (!config.isRemoteDoorUnlockEnabled()) {
                    String msg = formatRemoteUnlockDisabledMessage("우리집 현관 열기", System.currentTimeMillis());
                    reportEntryRejection("Rejected MQTT front_door_open: remoteDoorUnlockEnabled is OFF", msg);
                    return;
                }
                if (!"OPEN".equalsIgnoreCase(val)) {
                    String msg = formatEntryTimestampedMessage("우리집 현관 열기 실패 (잘못된 요청)", System.currentTimeMillis());
                    reportEntryRejection("Ignored MQTT front_door_open with unexpected payload: " + val, msg);
                    return;
                }
                long now = System.currentTimeMillis();
                if ((now - lastFrontMqttUnlockMs) < MQTT_DOOR_UNLOCK_COOLDOWN_MS) {
                    String skipMsg = formatEntryTimestampedMessage("우리집 현관 열기 쿨다운(3.5초) 스킵됨", now);
                    reportEntryRejection("Rate-limited MQTT front_door_open request: " + skipMsg, skipMsg);
                    return;
                }
                lastFrontMqttUnlockMs = now;
                sipVisitorManager.openFrontDoor();
            } else if ("wallpad/cmd/entry/auto_open/set".equals(topic)) {
                if ("on".equalsIgnoreCase(val)) {
                    String cur = config.getLobbyAutoOpenMode();
                    if ("off".equals(cur)) {
                        setLobbyAutoOpenMode("delay_2s");
                    }
                } else {
                    setLobbyAutoOpenMode("off");
                }
            } else if ("wallpad/cmd/entry/auto_open_mode/set".equals(topic)) {
                setLobbyAutoOpenMode(SipVisitorManager.labelToMode(val));
            }
        } catch (Exception e) {
            Log.e(TAG, "Error handling MQTT command " + topic + "=" + val, e);
        }
    }

    static String formatEntryTimestampedMessage(String message, long nowMs) {
        String ts = new SimpleDateFormat("HH:mm:ss", Locale.KOREA).format(new Date(nowMs));
        return ts + " " + (message == null ? "" : message.trim());
    }

    static String formatRemoteUnlockDisabledMessage(String actionLabel, long nowMs) {
        return formatEntryTimestampedMessage(actionLabel + " 실패 (월패드 원격 문열기 비활성화)", nowMs);
    }

    private void reportEntryRejection(String logDetail, String entryMessage) {
        Log.w(TAG, logDetail);
        if (sipVisitorManager != null) {
            sipVisitorManager.setLastEntryLog(entryMessage);
        }
        if (mqttBridgeClient != null) {
            mqttBridgeClient.forcePublishString("wallpad/entry/log", entryMessage, true);
        }
        scheduleUiNotify(0L);
    }

    // ---------- MQTT State Publishing ----------

    private void publishAllStateToMqtt() {
        List<PamManager.DeviceState> devices = wallpadDriver.getAllDevices();
        for (PamManager.DeviceState d : devices) {
            publishSinglePamDeviceToMqtt(d);
        }
        publishTotalPlugPowerToMqtt();
        publishElevatorToMqtt(elevatorClient.getStatus());
        if (mqttBridgeClient != null && mqttBridgeClient.isConnected()) {
            mqttBridgeClient.publishString("wallpad/elevator/wall_call", "OFF", true);
            mqttBridgeClient.publishString("wallpad/safety/emergency/active", "OFF", true);
            mqttBridgeClient.publishString("wallpad/safety/emergency/type", "정상", true);
        }
        publishEntryToMqtt(true);
        if (edsCctvClient.eds.available) {
            publishEdsToMqtt();
        }
    }

    private void publishSinglePamDeviceToMqtt(PamManager.DeviceState d) {
        if (d == null || mqttBridgeClient == null || !mqttBridgeClient.isConnected()) return;
        String dev = PamManager.resolveCategory(d);
        int n = d.deviceNumber;

        if ("light".equals(dev)) {
            mqttBridgeClient.publishString("wallpad/pam/light/" + n + "/state", normalizeOnOff(d.getVal("switchBinary", "off")), true);
            if (PamManager.isDimmerDevice(d)) {
                mqttBridgeClient.publishString("wallpad/pam/light/" + n + "/brightness",
                        d.getFirstVal("0", "switchDimmer", "switchMultilevel", "dimmingLevel", "brightness"), true);
            }
        } else if ("mainSwitch".equals(dev)) {
            mqttBridgeClient.publishString("wallpad/pam/main_switch/state", normalizeOnOff(d.getVal("switchBinary", "off")), true);
        } else if ("thermostat".equals(dev)) {
            String mode = "heat".equalsIgnoreCase(d.getVal("thermostatMode", "off")) ? "heat" : "off";
            mqttBridgeClient.publishString("wallpad/pam/heater/" + n + "/mode", mode, true);
            mqttBridgeClient.publishString("wallpad/pam/heater/" + n + "/current_temp", d.getVal("airTemperature", "0"), true);
            mqttBridgeClient.publishString("wallpad/pam/heater/" + n + "/target_temp", d.getVal("thermostatSetpoint", "20"), true);
            if (n == 1) {
                String awayMode = d.getVal("thermostatAwayMode", "");
                if (!awayMode.isEmpty()) {
                    mqttBridgeClient.publishString("wallpad/pam/boiler_away/state",
                            "awayOn".equalsIgnoreCase(awayMode) ? "on" : "off", true);
                }
            }
        } else if ("aircon".equals(dev)) {
            String sw = d.getVal("switchBinary", "");
            String mode = d.getFirstVal("off", "airconMode", "hvacMode", "thermostatMode", "modeBinary");
            boolean on = "on".equalsIgnoreCase(sw) || (!"off".equalsIgnoreCase(mode) && !mode.isEmpty());
            mqttBridgeClient.publishString("wallpad/pam/aircon/" + n + "/mode", on ? ("off".equalsIgnoreCase(mode) ? "cool" : mode) : "off", true);
            mqttBridgeClient.publishString("wallpad/pam/aircon/" + n + "/current_temp", d.getVal("airTemperature", "0"), true);
            mqttBridgeClient.publishString("wallpad/pam/aircon/" + n + "/target_temp", d.getFirstVal("24", "coolingSetpoint", "thermostatSetpoint"), true);
            mqttBridgeClient.publishString("wallpad/pam/aircon/" + n + "/fan_mode", d.getVal("fanSpeed", "auto"), true);
        } else if ("curtain".equals(dev)) {
            mqttBridgeClient.publishString("wallpad/pam/curtain/" + n + "/state",
                    d.getFirstVal("closed", "windowCovering", "curtain", "switchBinary"), true);
            mqttBridgeClient.publishString("wallpad/pam/curtain/" + n + "/position",
                    d.getFirstVal("0", "position", "currentPosition", "targetPosition", "switchMultilevel"), true);
        } else if ("doorLock".equals(dev)) {
            String lv = d.getFirstVal("lock", "doorLock", "lock");
            mqttBridgeClient.publishString("wallpad/pam/doorlock/" + n + "/state",
                    ("lock".equalsIgnoreCase(lv) || "locked".equalsIgnoreCase(lv)) ? "LOCK" : "UNLOCK", true);
        } else if ("fanSystem".equals(dev)) {
            boolean fanOn = "on".equalsIgnoreCase(d.getVal("switchBinary", "off"));
            mqttBridgeClient.publishString("wallpad/pam/fan/state", fanOn ? "on" : "off", true);
            String modeBin = d.getVal("modeBinary", "manual");
            String fanSpeed = d.getVal("fanSpeed", "low");
            mqttBridgeClient.publishString("wallpad/pam/fan/speed", mapPamFanToSpeedStep(fanOn, fanSpeed), true);
            mqttBridgeClient.publishString("wallpad/pam/fan/preset", mapPamFanModeToPreset(modeBin, fanSpeed), true);
            mqttBridgeClient.publishString("wallpad/pam/fan/timer", mapPamMinutesToTimerLabel(d.getVal("reservation", "0")), true);
        } else if ("airCleaner".equals(dev)) {
            mqttBridgeClient.publishString("wallpad/pam/air_cleaner/state", normalizeOnOff(d.getVal("switchBinary", "off")), true);
            String preset = mapAirCleanerStateToPreset(d.getVal("modeBinary", "auto"), d.getVal("fanSpeed", "low"));
            mqttBridgeClient.publishString("wallpad/pam/air_cleaner/preset", preset, true);
            mqttBridgeClient.publishString("wallpad/pam/air_cleaner/timer", mapPamMinutesToTimerLabel(d.getVal("reservation", "0")), true);
        } else if ("gasLock".equals(dev)) {
            String gv = d.getVal("gasLock", "lock");
            mqttBridgeClient.publishString("wallpad/pam/gas/state", "lock".equalsIgnoreCase(gv) ? "잠김" : "열림", true);
        } else if ("standbyPowerSwitch".equals(dev)) {
            mqttBridgeClient.publishString("wallpad/pam/plug/" + n + "/state", normalizeOnOff(d.getVal("switchBinary", "off")), true);
            double plugW = d.getScaledDouble("electricMeter", 0.0);
            mqttBridgeClient.publishString("wallpad/pam/plug/" + n + "/power", String.format(Locale.US, "%.1f", plugW), true);
            publishTotalPlugPowerToMqtt();
        } else if ("airQualitySensor".equals(dev)) {
            mqttBridgeClient.publishString("wallpad/pam/air/temp", d.getVal("airTemperature", "0"), true);
            mqttBridgeClient.publishString("wallpad/pam/air/humidity", d.getVal("humidity", "0"), true);
            mqttBridgeClient.publishString("wallpad/pam/air/co2", d.getVal("co2", "0"), true);
            mqttBridgeClient.publishString("wallpad/pam/air/pm25", d.getVal("airQuality2.5", "0"), true);
            mqttBridgeClient.publishString("wallpad/pam/air/pm10", d.getVal("airQuality10", "0"), true);
        } else if ("contactSensor".equals(dev)) {
            String v = d.getVal("generalPurpose", "undetected");
            boolean open = "detected".equalsIgnoreCase(v) || "open".equalsIgnoreCase(v);
            mqttBridgeClient.publishString("wallpad/pam/security/" + n, open ? "ON" : "OFF", true);
        } else if ("awaySwitch".equals(dev)) {
            mqttBridgeClient.publishString("wallpad/pam/away/state", normalizeOnOff(d.getVal("switchBinary", "off")), true);
        } else if ("preventSwitch".equals(dev)) {
            mqttBridgeClient.publishString("wallpad/pam/prevent/state", normalizeOnOff(d.getVal("switchBinary", "off")), true);
        }
    }

    private void publishTotalPlugPowerToMqtt() {
        double sum = 0.0;
        List<PamManager.DeviceState> plugs = wallpadDriver.getDevicesByCategory("standbyPowerSwitch");
        for (int i = 0; i < plugs.size(); i++) {
            sum += plugs.get(i).getScaledDouble("electricMeter", 0.0);
        }
        mqttBridgeClient.publishString("wallpad/pam/total_power", String.format(Locale.US, "%.1f", sum), true);
    }

    private void publishElevatorToMqtt(ElevatorClient.Status s) {
        if (s == null || mqttBridgeClient == null || !mqttBridgeClient.isConnected()) return;
        mqttBridgeClient.publishString("wallpad/elevator/floor", s.floorLabel, true);
        mqttBridgeClient.publishString("wallpad/elevator/direction", s.callDirection.isEmpty() ? "-" : s.callDirection, true);
        mqttBridgeClient.publishString("wallpad/elevator/status", s.stateLabel, true);
        mqttBridgeClient.publishString("wallpad/elevator/calling", s.calling ? "ON" : "OFF", true);
    }

    private void publishEntryToMqtt(boolean includeImage) {
        if (mqttBridgeClient == null || !mqttBridgeClient.isConnected()) return;
        JSONObject e = sipVisitorManager.toJson();
        mqttBridgeClient.publishString("wallpad/entry/lobby_call", e.optBoolean("lobbyCalling") ? "ON" : "OFF", true);
        mqttBridgeClient.publishString("wallpad/entry/door_call", e.optBoolean("doorCalling") ? "ON" : "OFF", true);
        mqttBridgeClient.publishString("wallpad/entry/auto_open/enabled", e.optBoolean("autoOpenEnabled") ? "on" : "off", true);
        mqttBridgeClient.publishString("wallpad/entry/auto_open/mode", e.optString("autoOpenModeLabel", "꺼짐"), true);
        mqttBridgeClient.publishString("wallpad/entry/log", e.optString("lastEntryLog", "대기 중"), true);

        JSONObject lastVisitor = e.optJSONObject("lastVisitor");
        if (lastVisitor != null) {
            mqttBridgeClient.publishString("wallpad/entry/last_visitor_time", lastVisitor.optString("timestamp", "-"), true);
            mqttBridgeClient.publishString("wallpad/entry/last_visitor_location", lastVisitor.optString("location", "-"), true);
        }
        JSONObject lastCar = e.optJSONObject("lastCarEvent");
        if (lastCar != null) {
            String carLabel = lastCar.optString("label", "-");
            String carTs = lastCar.optString("timestamp", "");
            mqttBridgeClient.publishString("wallpad/entry/last_car_event",
                    carTs.isEmpty() ? carLabel : (carLabel + " (" + carTs + ")"), true);
        }
        if (includeImage) {
            byte[] jpeg = sipVisitorManager.readLatestVisitorBytes();
            if (jpeg != null && jpeg.length > 0) {
                mqttBridgeClient.publishBytes("wallpad/visitor/image", jpeg, true);
            }
        }
    }

    private void publishEdsToMqtt() {
        if (!edsCctvClient.eds.available || mqttBridgeClient == null || !mqttBridgeClient.isConnected()) return;
        mqttBridgeClient.publishString("wallpad/eds/elec_month", edsCctvClient.eds.elecMonth, true);
        mqttBridgeClient.publishString("wallpad/eds/water_month", edsCctvClient.eds.waterMonth, true);
        mqttBridgeClient.publishString("wallpad/eds/gas_month", edsCctvClient.eds.gasMonth, true);
    }

    private void scheduleUiNotify() {
        scheduleUiNotify(150L);
    }

    private void scheduleUiNotify(long delayMs) {
        if (uiNotifyScheduled) return;
        uiNotifyScheduled = true;
        mainHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                uiNotifyScheduled = false;
                UiListener l = uiListener;
                if (l != null) {
                    JSONObject snap = buildFullStateSnapshot();
                    String s = snap.toString();
                    if (!s.equals(lastUiSnapshotStr)) {
                        lastUiSnapshotStr = s;
                        l.onFullStateUpdated(snap);
                    }
                }
            }
        }, delayMs);
    }

    private static int parseSegmentInt(String topic, int index) {
        String[] parts = topic.split("/");
        if (index < parts.length) {
            try {
                return Integer.parseInt(parts[index]);
            } catch (Exception ignored) {
            }
        }
        return -1;
    }

    private static String normalizeOnOff(String val) {
        if ("on".equalsIgnoreCase(val) || "1".equals(val) || "true".equalsIgnoreCase(val)) {
            return "on";
        }
        return "off";
    }

    private void ensureFanSystemPowerOn() {
        PamManager.DeviceState fan = wallpadDriver.findDevice("fanSystem", 1);
        if (fan != null && !"on".equalsIgnoreCase(fan.getVal("switchBinary", "off"))) {
            wallpadDriver.sendByDevice("fanSystem", 1, "switchBinary", "on");
            try {
                Thread.sleep(150L);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            }
        }
    }

    static String mapSpeedStepToPamFan(int step) {
        if (step >= 3) return "high";
        if (step == 2) return "medium";
        return "low";
    }

    static String mapPamFanToSpeedStep(boolean fanOn, String fanSpeed) {
        if (!fanOn) return "0";
        if ("high".equalsIgnoreCase(fanSpeed)) return "3";
        if ("medium".equalsIgnoreCase(fanSpeed) || "mid".equalsIgnoreCase(fanSpeed)) return "2";
        return "1";
    }

    static String mapPamFanModeToPreset(String modeBin, String fanSpeed) {
        if ("sleeping".equalsIgnoreCase(modeBin)) return "Night";
        if ("auto".equalsIgnoreCase(modeBin)) return "Auto";
        if ("bypass".equalsIgnoreCase(modeBin)) return "Bypass";
        return mapPamFanToPreset(fanSpeed);
    }

    private static String mapFanPresetToPam(String val) {
        if ("강풍".equals(val) || "high".equalsIgnoreCase(val)) return "high";
        if ("중풍".equals(val) || "medium".equalsIgnoreCase(val) || "mid".equalsIgnoreCase(val)) return "medium";
        return "low";
    }

    private static String mapPamFanToPreset(String fanSpeed) {
        if ("turbo".equalsIgnoreCase(fanSpeed)) return "터보";
        if ("high".equalsIgnoreCase(fanSpeed)) return "강풍";
        if ("medium".equalsIgnoreCase(fanSpeed) || "mid".equalsIgnoreCase(fanSpeed)) return "중풍";
        return "약풍";
    }

    static String mapAirCleanerPresetToPamSpeed(String val) {
        String v = val == null ? "" : val.trim();
        if ("터보".equals(v) || "turbo".equalsIgnoreCase(v)) return "turbo";
        if ("강풍".equals(v) || "high".equalsIgnoreCase(v)) return "high";
        if ("중풍".equals(v) || "medium".equalsIgnoreCase(v) || "mid".equalsIgnoreCase(v)) return "medium";
        return "low";
    }

    static String mapAirCleanerStateToPreset(String mode, String speed) {
        if ("auto".equalsIgnoreCase(mode)) return "자동";
        return mapPamFanToPreset(speed);
    }

    static String mapTimerLabelToPamMinutes(String val) {
        if (val == null) return "0";
        String v = val.trim();
        if (v.startsWith("90")) return "90";
        if (v.startsWith("60")) return "60";
        if (v.startsWith("30")) return "30";
        return "0";
    }

    static String mapPamMinutesToTimerLabel(String val) {
        if (val == null) return "꺼짐";
        String v = val.trim();
        if ("90".equals(v)) return "90분";
        if ("60".equals(v)) return "60분";
        if ("30".equals(v)) return "30분";
        return "꺼짐";
    }

    private void publishOptimisticAndReconcile(final String topic, final String optimisticValue,
                                               final String commaxDevice, final int deviceNumber) {
        if (mqttBridgeClient == null || !mqttBridgeClient.isConnected()) return;
        mqttBridgeClient.publishString(topic, optimisticValue, true);
        Runnable prev = pendingReconciles.remove(topic);
        if (prev != null) {
            mainHandler.removeCallbacks(prev);
        }
        Runnable task = new Runnable() {
            @Override
            public void run() {
                pendingReconciles.remove(topic, this);
                PamManager.DeviceState ds = wallpadDriver.findDevice(commaxDevice, deviceNumber);
                if (ds != null) {
                    publishSinglePamDeviceToMqtt(ds);
                }
            }
        };
        pendingReconciles.put(topic, task);
        mainHandler.postDelayed(task, OPTIMISTIC_RECONCILE_MS);
    }

    void handleComplexEvent(int eventType, String kind, String title, String detail, boolean urgent) {
        if (mqttBridgeClient == null || !mqttBridgeClient.isConnected()) return;
        try {
            JSONObject payload = new JSONObject();
            payload.put("eventType", eventType);
            payload.put("kind", kind != null ? kind : "notice");
            payload.put("title", title != null ? title : "단지 알림");
            payload.put("detail", detail != null ? detail : "");
            payload.put("urgent", urgent);
            payload.put("ts", System.currentTimeMillis());
            mqttBridgeClient.forcePublishString("wallpad/entry/complex_event", payload.toString(), false);
            String summary = (title != null ? title : "단지 알림") + " · " + (detail != null ? detail : "");
            mqttBridgeClient.publishString("wallpad/entry/last_complex_event", summary, true);
        } catch (Exception ignored) {}
    }

    void handleEmergencyEvent(boolean active, int typeCode, String kind, String title, String detail) {
        if (active) {
            emitAlert("safety", title, detail, detail, true, true);
        } else {
            emitAlert("safety", title, detail, detail, false, false);
        }
        if (mqttBridgeClient != null && mqttBridgeClient.isConnected()) {
            mqttBridgeClient.publishString("wallpad/safety/emergency/active", active ? "ON" : "OFF", true);
            mqttBridgeClient.publishString("wallpad/safety/emergency/type", active ? title : "정상", true);
            try {
                JSONObject payload = new JSONObject();
                payload.put("active", active);
                payload.put("typeCode", typeCode);
                payload.put("kind", kind != null ? kind : "safety");
                payload.put("title", title != null ? title : "비상 경보");
                payload.put("detail", detail != null ? detail : "");
                payload.put("ts", System.currentTimeMillis());
                mqttBridgeClient.forcePublishString("wallpad/safety/emergency/event", payload.toString(), false);
            } catch (Exception ignored) {}
        }
    }

    private void emitAlert(String kind, String title, String message, boolean forceSpeak) {
        emitAlert(kind, title, message, message, true, forceSpeak);
    }

    private void emitAlert(String kind, String title, String message, boolean speak, boolean forceSpeak) {
        emitAlert(kind, title, message, message, speak, forceSpeak);
    }

    private void emitAlert(String kind, String title, String bannerMessage, String speechMessage, boolean speak, boolean forceSpeak) {
        try {
            long now = System.currentTimeMillis();
            JSONObject o = new JSONObject();
            o.put("id", ++alertSeq);
            o.put("kind", kind);
            o.put("title", title);
            o.put("message", bannerMessage);
            o.put("at", now);
            activeAlert = o;
            activeAlertExpiresAt = now + 45000L;
            mainHandler.removeCallbacks(alertExpireRunnable);
            mainHandler.postDelayed(alertExpireRunnable, 45100L);
            String ttsMsg = (speechMessage != null && !speechMessage.trim().isEmpty()) ? speechMessage : bannerMessage;
            if (speak && ttsAudioManager != null) {
                ttsAudioManager.speak(ttsMsg, forceSpeak);
            }
            scheduleUiNotify(0L);
        } catch (Exception ignored) {}
    }

    private void maybeEmitElevatorBriefing(boolean speak) {
        long now = System.currentTimeMillis();
        synchronized (elevatorBriefingLock) {
            if (now - lastElevatorBriefingAtMs < 15000L) {
                return;
            }
            lastElevatorBriefingAtMs = now;
        }
        String briefing = buildCurrentElevatorWeatherBriefing();
        emitAlert("elevator", "엘리베이터 호출", briefing, briefing, speak, false);
    }

    private String buildCurrentElevatorWeatherBriefing() {
        try {
            String weatherState = "";
            Double tempC = null;
            Double precipProbPct = null;
            String airGrade = "";
            Integer pm25 = null;
            Integer pm10 = null;

            DeviceCustomization dc = config.getCustomization();
            if (haRestClient != null && haRestClient.isOnline() && dc != null && !dc.weatherEntity.isEmpty()) {
                JSONObject ha = haRestClient.toJson();
                JSONObject entities = ha.optJSONObject("entities");
                JSONObject w = entities != null ? entities.optJSONObject(dc.weatherEntity) : null;
                weatherState = w != null ? w.optString("state", "") : "";
                tempC = extractDoubleAttr(w, "temperature");
                Double precipMm = extractDoubleAttr(w, "precipitation");
                if (precipMm != null && precipMm > 0.0) precipProbPct = 100.0;
                precipProbPct = extractMaxForecastPrecipProb(ha.optJSONObject("forecasts"), precipProbPct);
                airGrade = dc.airGradeEntity.isEmpty() ? "" : haRestClient.getEntityState(dc.airGradeEntity);
                pm25 = dc.pm25Entity.isEmpty() ? null : parseIntSafe(haRestClient.getEntityState(dc.pm25Entity));
                pm10 = dc.pm10Entity.isEmpty() ? null : parseIntSafe(haRestClient.getEntityState(dc.pm10Entity));
            }

            if ((weatherState.isEmpty() && tempC == null) && openMeteoWeatherClient != null && openMeteoWeatherClient.isOnline()) {
                JSONObject om = openMeteoWeatherClient.toJson();
                JSONObject cur = om.optJSONObject("current");
                if (cur != null) {
                    weatherState = cur.optString("state", "");
                    if (cur.has("temperature")) tempC = cur.optDouble("temperature", Double.NaN);
                    if (tempC != null && Double.isNaN(tempC)) tempC = null;
                    double pMm = cur.optDouble("precipitation", 0.0);
                    if (pMm > 0.0) precipProbPct = 100.0;
                    if (airGrade.isEmpty()) airGrade = cur.optString("airGrade", "");
                    if (pm25 == null && cur.has("pm25")) pm25 = parseIntSafe(cur.optString("pm25", ""));
                    if (pm10 == null && cur.has("pm10")) pm10 = parseIntSafe(cur.optString("pm10", ""));
                }
                precipProbPct = extractMaxForecastPrecipProb(om.optJSONObject("forecasts"), precipProbPct);
            }

            return buildElevatorWeatherBriefing(weatherState, tempC, precipProbPct, airGrade, pm25, pm10);
        } catch (Exception e) {
            return buildElevatorWeatherBriefing(null, null, null, null, null, null);
        }
    }

    private static Double extractMaxForecastPrecipProb(JSONObject forecasts, Double existing) {
        Double precipProbPct = existing;
        if (forecasts == null) return precipProbPct;
        org.json.JSONArray hourly = forecasts.optJSONArray("hourly");
        if (hourly != null) {
            int limit = Math.min(3, hourly.length());
            for (int i = 0; i < limit; i++) {
                JSONObject item = hourly.optJSONObject(i);
                if (item != null && item.has("precipitation_probability")) {
                    double p = item.optDouble("precipitation_probability", Double.NaN);
                    if (!Double.isNaN(p)) {
                        precipProbPct = (precipProbPct == null) ? p : Math.max(precipProbPct, p);
                    }
                }
            }
        }
        if (precipProbPct == null) {
            org.json.JSONArray daily = forecasts.optJSONArray("daily");
            if (daily != null && daily.length() > 0) {
                JSONObject today = daily.optJSONObject(0);
                if (today != null && today.has("precipitation_probability")) {
                    double p = today.optDouble("precipitation_probability", Double.NaN);
                    if (!Double.isNaN(p)) precipProbPct = p;
                }
            }
        }
        return precipProbPct;
    }

    private static Double extractDoubleAttr(JSONObject entity, String attrKey) {
        if (entity == null) return null;
        JSONObject attrs = entity.optJSONObject("attributes");
        if (attrs == null || !attrs.has(attrKey)) return null;
        double v = attrs.optDouble(attrKey, Double.NaN);
        return Double.isNaN(v) ? null : v;
    }

    private static Integer parseIntSafe(String raw) {
        if (raw == null) return null;
        String s = raw.trim();
        if (s.isEmpty() || "unknown".equalsIgnoreCase(s) || "unavailable".equalsIgnoreCase(s)) return null;
        try {
            return (int) Math.round(Double.parseDouble(s));
        } catch (Exception e) {
            return null;
        }
    }

    static String buildElevatorWeatherBriefing(String weatherState, Double tempC, Double precipProbPct, String airGrade, Integer pm25, Integer pm10) {
        String weatherKo = weatherStateToKo(weatherState);
        if (weatherKo == null && tempC == null) {
            return "엘리베이터를 호출했습니다.";
        }
        StringBuilder sb = new StringBuilder("엘리베이터를 호출했습니다.");
        if (weatherKo != null && tempC != null) {
            sb.append(" 현재 ").append(weatherKo).append(" 기온은 ").append(formatTempKo(tempC)).append("입니다.");
        } else if (tempC != null) {
            sb.append(" 현재 기온은 ").append(formatTempKo(tempC)).append("입니다.");
        } else {
            sb.append(" 현재 ").append(weatherKo).append(" 있습니다.");
        }

        boolean needUmbrella = isRainOrSnow(weatherState) || (precipProbPct != null && precipProbPct >= 40.0);
        boolean needMask = (airGrade != null && (airGrade.contains("나쁨") || airGrade.contains("매우나쁨")))
                || (pm25 != null && pm25 >= 36)
                || (pm10 != null && pm10 >= 81);

        if (needUmbrella) {
            sb.append(" 우산을 챙기세요.");
        }
        if (needMask) {
            sb.append(" 미세먼지가 나쁘니 마스크를 챙기세요.");
        }

        if (tempC != null) {
            long rounded = Math.round(tempC);
            boolean skipClothing = (needUmbrella && needMask)
                    || ((needUmbrella || needMask) && rounded >= 20L && rounded <= 26L);
            if (!skipClothing) {
                if (rounded <= 4L) {
                    sb.append(" 날씨가 추우니 따뜻한 외투를 챙기세요.");
                } else if (rounded <= 11L) {
                    sb.append(" 쌀쌀하니 겉옷을 챙기세요.");
                } else if (rounded <= 19L) {
                    sb.append(" 선선하니 가벼운 겉옷이 좋겠습니다.");
                } else if (rounded <= 26L) {
                    sb.append(" 쾌적한 날씨입니다.");
                } else {
                    sb.append(" 더우니 시원하게 입으세요.");
                }
            }
        }
        return sb.toString();
    }

    private static String formatTempKo(double tempC) {
        long rounded = Math.round(tempC);
        if (rounded < 0L) {
            return "영하 " + Math.abs(rounded) + "도";
        }
        return rounded + "도";
    }

    private static String weatherStateToKo(String state) {
        if (state == null) return null;
        String s = state.trim().toLowerCase(Locale.US);
        if (s.isEmpty() || "unknown".equals(s) || "unavailable".equals(s)) return null;
        switch (s) {
            case "sunny":
            case "clear-night":
                return "맑고";
            case "partlycloudy":
            case "cloudy":
                return "흐리고";
            case "rainy":
            case "pouring":
            case "lightning-rainy":
            case "hail":
                return "비가 오고";
            case "snowy":
            case "snowy-rainy":
                return "눈이 오고";
            case "fog":
                return "안개가 끼고";
            case "windy":
            case "windy-variant":
                return "바람이 불고";
            default:
                return null;
        }
    }

    private static boolean isRainOrSnow(String state) {
        if (state == null) return false;
        String s = state.trim().toLowerCase(Locale.US);
        return "rainy".equals(s) || "pouring".equals(s) || "lightning-rainy".equals(s)
                || "snowy".equals(s) || "snowy-rainy".equals(s) || "hail".equals(s);
    }

    private static int parseHomeFloor(String ho) {
        if (ho == null || ho.length() < 3) return 1;
        try {
            return Integer.parseInt(ho.substring(0, ho.length() - 2));
        } catch (Exception e) {
            return 1;
        }
    }

    private void evaluateElevatorAlert(ElevatorClient.Status st) {
        // Only alert for calls explicitly initiated by this wallpad or HA button, never neighbors' calls.
        if (st == null || !evWasCalling) return;
        long now = System.currentTimeMillis();
        int homeFloor = parseHomeFloor(config.ho);
        if ((now - evCallingSinceMs) > 150000L) {
            evWasCalling = false;
            evSawAwayWhileCalling = false;
            scheduleNativeElevatorSuppressionEnd(0L);
            return;
        }
        if (st.basement || st.floor != homeFloor) {
            evSawAwayWhileCalling = true;
        } else if (!st.basement && st.floor == homeFloor && (evSawAwayWhileCalling || st.evStatus == 9)) {
            evWasCalling = false;
            evSawAwayWhileCalling = false;
            String msg = "엘리베이터가 " + homeFloor + "층에 도착했습니다.";
            emitAlert("elevator", "엘리베이터 도착", msg, true, false);
            // Keep native streams muted briefly so the Commax app's arrival sound cannot leak while it closes.
            scheduleNativeElevatorSuppressionEnd(5000L);
            if (mqttBridgeClient != null && mqttBridgeClient.isConnected()) {
                try {
                    JSONObject arrivalObj = new JSONObject();
                    arrivalObj.put("floor", homeFloor);
                    arrivalObj.put("message", msg);
                    arrivalObj.put("ts", now);
                    mqttBridgeClient.publishString("wallpad/elevator/arrived", arrivalObj.toString(), false);
                } catch (Exception ignored) {}
            }
        }
    }

    private void evaluateNoticeAlert() {
        try {
            JSONObject entry = sipVisitorManager.toJson();
            JSONObject notice = entry.optJSONObject("latestNotice");
            if (notice != null) {
                long nid = notice.optLong("id", 0L);
                if (nid > lastNoticeSeenId) {
                    lastNoticeSeenId = nid;
                    boolean showBanner = notice.optBoolean("showBanner", true);
                    boolean speak = notice.optBoolean("speak", false);
                    if (showBanner) {
                        String title = notice.optString("title", "단지 알림");
                        String detail = notice.optString("detail", title);
                        String voiceMessage = notice.optString("voiceMessage", "");
                        String speech = !voiceMessage.isEmpty() ? voiceMessage : detail;
                        emitAlert(notice.optString("kind", "notice"), title, detail, speech, speak, false);
                    }
                }
            }
        } catch (Exception ignored) {}
    }

    static final class IncomingAlert {
        final String kind;
        final String title;
        final String message;
        final boolean speak;
        final boolean forceSpeak;
        final String dedupKey;

        IncomingAlert(String kind, String title, String message, boolean speak, boolean forceSpeak, String dedupKey) {
            this.kind = kind;
            this.title = title;
            this.message = message;
            this.speak = speak;
            this.forceSpeak = forceSpeak;
            this.dedupKey = dedupKey;
        }
    }

    static String truncateByCodePoints(String s, int maxCp) {
        if (s == null || maxCp <= 0) return "";
        if (s.length() <= maxCp) return s;
        int cpCount = s.codePointCount(0, s.length());
        if (cpCount <= maxCp) return s;
        int endIdx = s.offsetByCodePoints(0, maxCp);
        return s.substring(0, endIdx);
    }

    private static String normalizeAlertKind(String kind) {
        if (kind == null) return "info";
        String k = kind.trim().toLowerCase(Locale.US);
        if ("appliance".equals(k) || "safety".equals(k) || "elevator".equals(k)
                || "doorbell".equals(k) || "notice".equals(k) || "info".equals(k)) {
            return k;
        }
        return "info";
    }

    static IncomingAlert parseIncomingAlertJson(String payload) {
        String raw = payload == null ? "" : payload.trim();
        try {
            JSONObject obj = new JSONObject(raw);
            String kind = obj.isNull("kind") ? "info" : normalizeAlertKind(obj.optString("kind", "info"));
            String title = obj.isNull("title") ? "" : obj.optString("title", "").trim();
            if (title.isEmpty()) title = "스마트홈 알림";
            title = truncateByCodePoints(title, 80);

            String message = obj.isNull("message") ? "" : obj.optString("message", "").trim();
            if (message.isEmpty()) message = title;
            message = truncateByCodePoints(message, 240);

            boolean speak = obj.optBoolean("speak", true);
            boolean forceSpeak = obj.optBoolean("forceSpeak", false);
            String dedupKey = obj.isNull("dedupKey") ? "" : obj.optString("dedupKey", "").trim();
            if (dedupKey.isEmpty()) dedupKey = title + "|" + message;
            return new IncomingAlert(kind, title, message, speak, forceSpeak, dedupKey);
        } catch (Exception ignored) {
            String title = "홈 어시스턴트 알림";
            String message = truncateByCodePoints(raw, 240);
            if (message.isEmpty()) message = title;
            return new IncomingAlert("info", title, message, true, false, title + "|" + message);
        }
    }

    boolean shouldSuppressDuplicateAlert(String dedupKey, long nowMs) {
        if (dedupKey == null || dedupKey.isEmpty()) return false;
        synchronized (alertDedupLock) {
            Iterator<Map.Entry<String, Long>> it = recentAlertDedup.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<String, Long> e = it.next();
                if ((nowMs - e.getValue()) >= ALERT_DEDUP_WINDOW_MS) {
                    it.remove();
                }
            }
            Long prev = recentAlertDedup.get(dedupKey);
            if (prev != null && (nowMs - prev) < ALERT_DEDUP_WINDOW_MS) {
                return true;
            }
            recentAlertDedup.put(dedupKey, nowMs);
            while (recentAlertDedup.size() > ALERT_DEDUP_MAX_SIZE) {
                Iterator<String> keyIt = recentAlertDedup.keySet().iterator();
                if (keyIt.hasNext()) {
                    keyIt.next();
                    keyIt.remove();
                } else {
                    break;
                }
            }
            return false;
        }
    }
}
