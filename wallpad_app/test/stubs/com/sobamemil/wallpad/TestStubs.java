package com.sobamemil.wallpad;

import android.content.Context;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/*
 * Minimal test-only stand-ins for the sibling classes referenced by
 * WallpadBridgeService. None of these perform network, SOAP, ADB, MQTT,
 * audio, or elevator operations.
 */

class DeviceCustomization {
    String weatherEntity = "";
    String airGradeEntity = "";
    String pm25Entity = "";
    String pm10Entity = "";
    JSONObject toJson() { return new JSONObject(); }
}

class OpenMeteoWeatherClient {
    interface Listener {
        void onWeatherUpdated();
    }
    OpenMeteoWeatherClient(Config config, Listener listener) {}
    boolean isOnline() { return false; }
    JSONObject toJson() { return new JSONObject(); }
    void start() {}
    void stop() {}
    void onConfigReloaded() {}
    void refreshAsync() {}
}

class Config {
    static final boolean FEATURE_THEME_PACKS = false;
    static final String DEFAULT_THEME_PACK = "ligne_claire";
    interface ReloadListener {
        void onConfigReloaded();
    }
    static Config last;
    static String nextDong = "101";
    static String nextHo = "1203";

    String dong;
    String ho;
    String personEntity = "person.home";
    String haUrl = "";
    String haToken = "";
    String lobbySoapUser = "";
    String lobbySoapPass = "";
    List<String> lobbyHosts = new ArrayList<String>();
    private final java.util.Map<String, String> lobbyCertPins = new java.util.HashMap<String, String>();
    boolean isAllowedLobbyHost(String ip) {
        return ip != null && lobbyHosts.contains(ip.trim());
    }
    String getLobbyCertPin(String ip) {
        String v = lobbyCertPins.get(ip);
        return v == null ? "" : v;
    }
    void setLobbyCertPin(String ip, String hex) {
        if (ip != null && hex != null) lobbyCertPins.put(ip, hex);
    }
    void resetLobbyCertPins() { lobbyCertPins.clear(); }
    private int standbyTimeoutSec = 30;
    private boolean voiceAlertEnabled = true;
    private boolean voiceQuietNight = false;
    private String voiceProfile = "default";
    private int dayBrightnessPct = 70;
    private int nightBrightnessPct = 20;
    private String sleepMode = "off";
    private String lobbyAutoOpenMode = "off";
    private DeviceCustomization customization = new DeviceCustomization();

    Config(Context context) {
        dong = nextDong;
        ho = nextHo;
        last = this;
    }

    void setAutoUpdateEnabled(boolean enabled) { autoUpdateEnabled = enabled; }
    private boolean autoUpdateEnabled = false;
    private boolean remoteDoorUnlockEnabled = true;
    private String setupPin = "482917";
    String getSetupPin() { return setupPin; }
    String regenerateSetupPin() { setupPin = "592014"; return setupPin; }
    String resetToDefaults() { setupPin = "246813"; return setupPin; }
    String getThemePack() { return "ligne_claire"; }
    void setThemePack(String pack) {}
    String setCustomSetupPin(String pin) { return "123456".equals(pin) ? "연속된 숫자의 PIN은 사용할 수 없습니다." : null; }
    boolean isRemoteDoorUnlockEnabled() { return remoteDoorUnlockEnabled; }
    void setRemoteDoorUnlockEnabled(boolean enabled) { remoteDoorUnlockEnabled = enabled; }
    boolean hasCrashReportEndpoint() { return false; }
    String getCrashReportEndpoint() { return ""; }
    void setReloadListener(ReloadListener l) {}
    boolean isStandaloneMode() { return !isHaConfigured(); }
    String getConfigMode() { return isHaConfigured() ? "ha" : "standalone"; }
    boolean isHaConfigured() { return !haUrl.isEmpty() && !haToken.isEmpty(); }
    boolean isMqttConfigured() { return false; }
    boolean isElevatorConfigured() { return !dong.isEmpty() && !ho.isEmpty(); }
    DeviceCustomization getCustomization() { return customization; }
    void setCustomization(DeviceCustomization dc) { customization = dc != null ? dc : new DeviceCustomization(); }
    JSONObject toSafeJson() { return new JSONObject(); }
    boolean applyUpdateJson(JSONObject obj) { return true; }

    int getStandbyTimeoutSec() { return standbyTimeoutSec; }
    boolean getVoiceAlertEnabled() { return voiceAlertEnabled; }
    boolean getVoiceQuietNight() { return voiceQuietNight; }
    String getVoiceProfile() { return voiceProfile; }
    int getDayBrightnessPct() { return dayBrightnessPct; }
    int getNightBrightnessPct() { return nightBrightnessPct; }
    String getSleepMode() { return sleepMode; }
    void setStandbyTimeoutSec(int sec) { standbyTimeoutSec = sec; }
    void setVoiceAlertEnabled(boolean enabled) { voiceAlertEnabled = enabled; }
    void setVoiceQuietNight(boolean quiet) { voiceQuietNight = quiet; }
    void setVoiceProfile(String voice) { voiceProfile = voice; }
    void setDayBrightnessPct(int pct) { dayBrightnessPct = pct; }
    void setNightBrightnessPct(int pct) { nightBrightnessPct = pct; }
    void setSleepMode(String mode) { sleepMode = mode; }
    String getLobbyAutoOpenMode() { return lobbyAutoOpenMode; }
    void setLobbyAutoOpenMode(String mode) { lobbyAutoOpenMode = mode; }
}

class ElevatorClient {
    interface Listener {
        void onElevatorUpdated(Status status);
    }

    static class Status {
        int floor = 0;
        boolean basement = false;
        int directionCode = 0;
        String direction = "정지";
        int evStatus = 0;
        int callUp = 0;
        int callDown = 0;
        String floorLabel = "--";
        String stateLabel = "조회 대기";
        boolean calling = false;
        String callDirection = "";
        boolean online = false;
        String updatedAt = "";
    }

    static ElevatorClient last;
    static boolean nextCallResult = true;
    static int callCount = 0;
    static int refreshCount = 0;
    static final List<Boolean> callDirections = new ArrayList<Boolean>();
    static final List<Long> fastPollDurations = new ArrayList<Long>();

    private final Status current = new Status();
    private final Listener listener;

    ElevatorClient(Config config, Listener listener) {
        this.listener = listener;
        last = this;
    }

    static void reset() {
        last = null;
        nextCallResult = true;
        callCount = 0;
        refreshCount = 0;
        callDirections.clear();
        fastPollDurations.clear();
    }

    Status getStatus() {
        return current;
    }

    JSONObject toJson() {
        return new JSONObject();
    }

    void start() {}
    void stop() {}
    void setStandbyMode(boolean standby) {}

    void triggerFastPoll(long durationMs) {
        fastPollDurations.add(Long.valueOf(durationMs));
    }

    void requestImmediateRefresh() {
        refreshCount++;
        fastPollDurations.add(Long.valueOf(15000L));
    }

    void onConfigReloaded() {}

    boolean callElevator(boolean isUp) {
        callCount++;
        callDirections.add(Boolean.valueOf(isUp));
        return nextCallResult;
    }

    void fireStatus(Status status) {
        current.floor = status.floor;
        current.basement = status.basement;
        current.directionCode = status.directionCode;
        current.direction = status.direction;
        current.evStatus = status.evStatus;
        current.callUp = status.callUp;
        current.callDown = status.callDown;
        current.floorLabel = status.floorLabel;
        current.stateLabel = status.stateLabel;
        current.calling = status.calling;
        current.callDirection = status.callDirection;
        current.online = status.online;
        current.updatedAt = status.updatedAt;
        if (listener != null) {
            listener.onElevatorUpdated(current);
        }
    }
}

class TtsAudioManager {
    static TtsAudioManager last;
    final List<String> spoken = new ArrayList<String>();
    final List<Boolean> forceFlags = new ArrayList<Boolean>();
    NativeElevatorSuppressor suppressor;

    TtsAudioManager(Context context, Config config) {
        last = this;
    }

    static void reset() {
        last = null;
    }

    void speak(String message, boolean forceTest) {
        spoken.add(message);
        forceFlags.add(Boolean.valueOf(forceTest));
    }

    void stop() {}
    void setCallActive(boolean active) {}
    void setElevatorSuppressor(NativeElevatorSuppressor suppressor) {
        this.suppressor = suppressor;
    }
}

class NativeElevatorSuppressor {
    static NativeElevatorSuppressor last;
    static int beginCount = 0;
    static int endCount = 0;
    boolean active = false;

    NativeElevatorSuppressor(Context context) {
        last = this;
    }

    static void reset() {
        last = null;
        beginCount = 0;
        endCount = 0;
    }

    boolean isActive() {
        return active;
    }

    void begin() {
        if (active) return;
        active = true;
        beginCount++;
    }

    void end() {
        if (!active) return;
        active = false;
        endCount++;
    }
}

class MqttBridgeClient {
    interface CommandHandler {
        void onMqttCommand(String topic, String payload);
    }

    static MqttBridgeClient last;
    final List<String> publishedTopics = new ArrayList<String>();
    final List<String> publishedPayloads = new ArrayList<String>();
    boolean connected = true;

    MqttBridgeClient(Config config, CommandHandler handler) {
        last = this;
    }

    static void reset() {
        last = null;
    }

    boolean isConnected() {
        return connected;
    }

    void publishString(String topic, String payload, boolean retained) {
        publishedTopics.add(topic);
        publishedPayloads.add(payload);
    }

    void forcePublishString(String topic, String payload, boolean retained) {
        publishString(topic, payload, retained);
    }

    void publishText(String topic, String message) {
        publishedTopics.add(topic);
        publishedPayloads.add(message);
    }

    void publishBytes(String topic, byte[] payload, boolean retained) {
        publishedTopics.add(topic);
        publishedPayloads.add("<" + (payload == null ? 0 : payload.length) + " bytes>");
    }

    void publishDiscovery(WallpadDriver driver, boolean edsAvailable) {}
    void triggerReconnect() {}
    void start() {}
    void stop() {}

    int countTopic(String topic) {
        int n = 0;
        for (String t : publishedTopics) {
            if (topic.equals(t)) n++;
        }
        return n;
    }
}

interface WallpadDriver {
    String getDriverId();
    String getVendorName();
    String getVendorLabelKo();
    String getModelLabel();
    boolean hasNativeVendorHome();
    boolean hasNativeCctv();
    void addListener(PamManager.Listener listener);
    void setCustomization(DeviceCustomization dc);
    void start();
    void stop();
    boolean isConnected();
    void loadDevices();
    List<PamManager.DeviceState> getAllDevices();
    List<PamManager.DeviceState> getDevicesByCategory(String category);
    PamManager.DeviceState findDevice(String category, int deviceNumber);
    PamManager.DeviceState getDeviceByUuid(String rootUuid);
    boolean sendCommand(String rootUuid, String subUuid, String sort, String value);
    boolean sendByDevice(String commaxDevice, int deviceNumber, String sort, String value);
    boolean sendByCategory(String category, int num, String value, String... candidateSorts);
    JSONObject buildUiSnapshot();
    org.json.JSONArray buildDiagnosticsSchema();
}

final class WallpadDriverFactory {
    static final String DRIVER_COMMAX = "commax";
    static final String DRIVER_GENERIC = "generic";
    static WallpadDriver create(Context context) { return new PamManager(context); }
}

class PamManager implements WallpadDriver {
    interface Listener {
        void onPamDeviceChanged(DeviceState device);
        void onPamSnapshotReady();
        void onWallElevatorCall(String direction);
    }

    static class DeviceState {
        String commaxDevice = "";
        int deviceNumber = 0;
        final java.util.Map<String, String> vals = new java.util.HashMap<String, String>();

        String getVal(String key, String fallback) {
            String v = vals.get(key);
            return v != null ? v : fallback;
        }
        String getFirstVal(String fallback, String... keys) {
            if (keys != null) {
                for (String k : keys) {
                    String v = vals.get(k);
                    if (v != null) return v;
                }
            }
            return fallback;
        }
        double getScaledDouble(String key, double fallback) { return fallback; }
    }

    static PamManager last;
    final List<String> sentCommands = new ArrayList<String>();
    final java.util.Map<String, DeviceState> devicesByKey = new java.util.HashMap<String, DeviceState>();
    Listener listener;

    PamManager(Context context) {
        last = this;
    }

    static void reset() {
        last = null;
    }

    @Override public String getDriverId() { return WallpadDriverFactory.DRIVER_COMMAX; }
    @Override public String getVendorName() { return "Commax"; }
    @Override public String getVendorLabelKo() { return "코맥스"; }
    @Override public String getModelLabel() { return "Universal PAM"; }
    @Override public boolean hasNativeVendorHome() { return true; }
    @Override public boolean hasNativeCctv() { return true; }
    @Override public boolean isConnected() { return isPamBound(); }
    @Override public void loadDevices() { loadFromDb(); }
    @Override public DeviceState getDeviceByUuid(String rootUuid) { return null; }

    @Override
    public void addListener(Listener listener) {
        this.listener = listener;
    }

    void fireWallElevatorCall(String direction) {
        if (listener != null) listener.onWallElevatorCall(direction);
    }

    void fireDeviceChanged(DeviceState device) {
        if (listener != null) listener.onPamDeviceChanged(device);
    }

    public boolean isPamBound() { return false; }
    @Override public JSONObject buildUiSnapshot() { return new JSONObject(); }
    @Override public org.json.JSONArray buildDiagnosticsSchema() { return new org.json.JSONArray(); }
    @Override public boolean sendCommand(String rootUuid, String subUuid, String sort, String value) { return true; }
    @Override public boolean sendByDevice(String commaxDevice, int deviceNumber, String sort, String value) {
        sentCommands.add(commaxDevice + ":" + deviceNumber + ":" + sort + "=" + value);
        return true;
    }
    @Override public boolean sendByCategory(String category, int deviceNumber, String value, String... candidateSorts) {
        String s = candidateSorts != null && candidateSorts.length > 0 ? candidateSorts[0] : "";
        sentCommands.add(category + ":" + deviceNumber + ":" + s + "=" + value);
        return true;
    }
    @Override public void setCustomization(DeviceCustomization dc) {}
    @Override public List<DeviceState> getDevicesByCategory(String category) { return new ArrayList<DeviceState>(); }
    static String resolveCategory(DeviceState d) { return d == null ? "unknown" : d.commaxDevice; }
    static boolean isDimmerDevice(DeviceState d) { return false; }
    @Override public void start() {}
    @Override public void stop() {}
    public void loadFromDb() {}
    @Override public List<DeviceState> getAllDevices() { return new ArrayList<DeviceState>(); }
    @Override public DeviceState findDevice(String commaxDevice, int deviceNumber) {
        return devicesByKey.get(commaxDevice + ":" + deviceNumber);
    }
}

class EdsCctvClient {
    interface Listener {
        void onEdsCctvUpdated();
    }

    static class EdsState {
        boolean available = false;
        String elecMonth = "";
        String waterMonth = "";
        String gasMonth = "";
    }

    final EdsState eds = new EdsState();

    EdsCctvClient(Config config, Listener listener) {}

    void start() {}
    void stop() {}
    JSONObject toJson() { return new JSONObject(); }
}

class PowerLockHelper {
    static PowerLockHelper last;
    boolean held = false;

    PowerLockHelper(Context context) {
        last = this;
    }

    static void reset() {
        last = null;
    }

    void acquire() { held = true; }
    void release() { held = false; }
}

class WatchdogReceiver {
    static void schedule(Context context) {}
    static void scheduleQuickRestart(Context context, long delayMs) {}
}

class SipVisitorManager {
    interface Listener {
        void onEntryOrVisitorUpdated(boolean visitorImageUpdated);
        void onCarArrived(String title, String detail, boolean isVisitor);
        default void onComplexEvent(int eventType, String kind, String title, String detail, boolean urgent) {}
        default void onEmergencyEvent(boolean active, int typeCode, String kind, String title, String detail) {}
    }

    static SipVisitorManager last;
    int lobbyOpenCount = 0;
    int frontOpenCount = 0;
    String lastEntryLog = "";

    SipVisitorManager(Context context, Config config, Listener listener) {
        last = this;
    }

    void setIntercomBridge(SipIntercomBridge bridge) {}
    boolean isCallActive() { return false; }
    void setLastEntryLog(String message) { if (message != null && !message.trim().isEmpty()) lastEntryLog = message.trim(); }
    boolean openLobbyDoor() { lobbyOpenCount++; return true; }
    boolean openFrontDoor() { frontOpenCount++; return true; }
    void cancelLobbyAutoOpen() {}
    void monitorFrontDoor() {}
    void dismissCall() {}
    boolean openVideoCall() { return false; }
    void start() {}
    void stop() {}
    JSONObject toJson() { return new JSONObject(); }
    byte[] readLatestVisitorBytes() { return null; }
    void rescanVisitors() {}
    static String labelToMode(String label) { return "off"; }
}

class HaRestClient {
    interface Listener {
        void onHaStateChanged();
    }

    HaRestClient(Config config, Listener listener) {}

    boolean isOnline() { return false; }
    JSONObject toJson() { return new JSONObject(); }
    void start() {}
    void stop() {}
    String getEntityState(String entityId) { return null; }
    void refreshForecastsAsync() {}
    void callServiceAsync(String domain, String service, String dataJson) {}
    void triggerReconnect() {}
    JSONObject fetchEntityCatalog() { return new JSONObject(); }
}

class AppUpdater {
    interface Listener {
        void onUpdaterStatusChanged();
    }
    AppUpdater(Context context, Config config, Listener listener) {}
    void start() {}
    void stop() {}
    void checkNowAsync() {}
    void downloadAndInstallAsync() {}
    JSONObject checkNow() { return new JSONObject(); }
    JSONObject getStatusJson() { return new JSONObject(); }
    String getCurrentVersion() { return "1.0.0"; }
}

class LocalConfigServer {
    interface HostAdapter {
        String getSetupPin();
        String regenerateSetupPin();
        JSONObject getSafeConfigJson();
        boolean applyConfigUpdate(JSONObject update);
        JSONObject getPamDevicesJson();
        JSONObject getHaCatalogJson();
        JSONObject getUpdaterStatusJson();
        JSONObject checkUpdateNow();
        JSONObject startUpdateInstall();
        String getAppVersion();
        String resetToDefaults();
        JSONObject getDiagnosticsJson();
        JSONObject sendDiagnosticsReport();
        JSONObject getCrashReportJson();
        JSONObject sendCrashReport();
        void clearCrashReport();
        String getThemePack();
        String getEffTheme();
        String setCustomSetupPin(String pin);
        JSONObject getThemesListJson();
        JSONObject uploadThemeZip(byte[] zipBytes);
        boolean activateThemePack(String themeId);
        boolean deleteThemePack(String themeId);
        String getWebThemePaletteCss();
        JSONObject getWebThemePaletteMap();
    }
    LocalConfigServer(HostAdapter host) {}
    void start() {}
    void stop() {}
    void clearAuthStateAndLockout() {}
    String getServerUrl() { return ""; }
}

class LocalConfigHtml {
    static String resolveThemePaletteCss(String themePack, String effTheme) { return ""; }
}

class MainActivity {}

class CrashReporter {
    interface SendCallback {
        void onComplete(boolean ok, String message);
    }
    static final class SendResult {
        final boolean ok;
        final String message;
        SendResult(boolean ok, String message) { this.ok = ok; this.message = message; }
    }
    static void install(Context context, Config config, String driverId) {}
    static void addBreadcrumb(String event) {}
    static boolean hasPendingReport(Context context) { return false; }
    static JSONObject readPendingReport(Context context) { return null; }
    static JSONObject readLastReport(Context context) { return null; }
    static void dismissPendingReport(Context context) {}
    static void clearAllReports(Context context) {}
    static void sendPendingReportAsync(Context context, Config config, SendCallback cb) {
        if (cb != null) cb.onComplete(false, "no endpoint");
    }
    static SendResult sendReportSync(Context context, Config config, boolean clearPendingAlways) {
        return new SendResult(false, "no endpoint");
    }
    static SendResult sendDiagnosticsSync(Context context, Config config, JSONObject diag) {
        return new SendResult(false, "no endpoint");
    }
}

class R {
    static class drawable {
        static int ic_launcher = 0;
    }
}
