package com.sobamemil.wallpad.ui;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Dynamic, zero-PII state holder driven by Commax PAM capabilities, user DeviceCustomization,
 * optional Home Assistant entities, and Open-Meteo standalone weather fallback.
 */
public final class WallpadStateModel {
    private static final String PREFS = "wallpad_native_prefs";
    private static final String KEY_THEME = "wallpad_theme_mode";
    private static final String KEY_SLOTS = "wallpad_home_light_slots";
    private static final String KEY_MRU = "wallpad_light_mru";

    public static final int MODAL_NONE = 0;
    public static final int MODAL_SETTINGS = 1;
    public static final int MODAL_WEATHER = 2;
    public static final int MODAL_OUTLETS = 4;
    public static final int MODAL_CONFIRM = 5;
    public static final int MODAL_QR_SETUP = 6;

    public static final String[] TAB_ORDER = {"home", "lights", "climate", "entry", "energy"};
    public static final String[] WEEKDAYS_KO = {"일", "월", "화", "수", "목", "금", "토"};

    public static final class LightItem {
        public String type; // "pam" | "ha"
        public String key;
        public int num;
        public String rootUuid;
        public String subUuid;
        public String entityId;
        public String name;
        public String room;
        public boolean on;
        public boolean dimmable;
        public int level;
        public String levelSubUuid;
        public String levelSort;
    }

    public static final class CoverItem {
        public String type; // "pam" | "ha"
        public String key;
        public String rootUuid;
        public String controlSubUuid;
        public String entityId;
        public String name;
        public String state;
        public boolean open;
        public int position;
    }

    public static final class AirconItem {
        public int num;
        public String name;
        public String rootUuid;
        public String switchSubUuid;
        public String modeSubUuid;
        public String setpointSubUuid;
        public boolean on;
        public String mode;
        public double currentTemp;
        public int targetTemp;
        public String fanSpeed;
    }

    public static final class DoorLockItem {
        public int num;
        public String name;
        public String rootUuid;
        public String subUuid;
        public boolean locked;
        public String value;
    }

    public static final class HaClimateItem {
        public String entityId;
        public String name;
        public boolean on;
        public double currentTemp;
        public boolean hasCurrentTemp;
        public int targetTemp;
    }

    public static final class HaApplianceItem {
        public String entityId;
        public String domain;
        public String name;
        public String state;
        public boolean active;
        public boolean controllable;
        public String deviceClass;
        public String displayState;
        public int batteryLevel;
    }

    public static final class HaDoorSensorItem {
        public String entityId;
        public String name;
        public boolean open;
    }

    public static final class OutletItem {
        public int num;
        public String name;
        public String rootUuid;
        public String subUuid;
        public boolean on;
        public double watts;
        public String mode;
    }

    public static final class HeaterItem {
        public int num;
        public String name;
        public String rootUuid;
        public String mode;
        public boolean heating;
        public double currentTemp;
        public int targetTemp;
        public String modeSubUuid;
        public String setpointSubUuid;
    }

    public static final class DoorAlertInfo {
        public boolean anySecurity;
        public boolean anyHaDoorOpen;
        public String firstOpenDoorName = "";
        public boolean lobbyCalling;
    }

    public static final class WeatherSummary {
        public String temp = "--";
        public String cond = "";
        public String label = "실외 조회 대기";
        public String grade = "";
        public String pm25 = "";
        public String pm10 = "";
        public String source = "";
    }

    public static final class WeatherFx {
        public String effTheme = "day";
        public String scene = "day";
        public String skyType = "sky-day";
        public String cond = "";
        public double windKmh = 6.0;
        public double windMs = 1.7;
        public int windLvl = 0;
        public double windBearing = 290.0;
        public String bearingKo = "서북서풍";
        public int windDir = 1;
        public int cloudPct = 25;
        public int cloudTier = 1;
        public double precipMm = 0.0;
        public boolean isSnow;
        public boolean isStorm;
        public boolean isRain;
        public boolean isHeavyRain;
        public boolean isFog;
        public boolean isHaze;
        public boolean hasBirds;
        public boolean isSunsetSun;
        public float sunLeftPct = 28f;
        public float sunTopPct = 24f;
        public float lunarPhase = 0.5f;
    }

    private static final class PendingOverride {
        Object expected;
        long expiresAtMs;
        PendingOverride(Object expected, long expiresAtMs) {
            this.expected = expected;
            this.expiresAtMs = expiresAtMs;
        }
    }

    private final SharedPreferences prefs;

    public JSONObject snapshot = null;
    public String activeTab = "home";
    public int activeModal = MODAL_NONE;
    public boolean standbyActive = false;
    public boolean sleepActive = false;
    public String lastSleepMode = "";
    public int lastSleepShiftBucket = -1;
    public int lastShiftBucket = -1;
    public String themeMode = "auto";
    public String effTheme = "day";
    public String lastBrightKey = "";

    public int visitorPage = 0;
    public int visitorTotalPages = 1;

    public String confirmTitle = "실행 확인";
    public String confirmDesc = "";
    public String confirmIcon = "shield";
    public boolean confirmDanger = false;
    public String confirmOkLabel = "확인";
    public String confirmCancelLabel = "취소";
    public Runnable confirmCallback = null;
    public Runnable confirmCancelCallback = null;

    public String toastMsg = "";
    public boolean toastWarn = false;
    public long toastExpiresAtMs = 0L;

    public long lastInteractionMs = System.currentTimeMillis();
    public long lastWakeMs = 0L;

    public final List<LightItem> regQuickLights = new ArrayList<>();
    public final List<LightItem> regFullLights = new ArrayList<>();
    public final List<CoverItem> regCovers = new ArrayList<>();
    public final List<HeaterItem> regHeaters = new ArrayList<>();
    public final List<AirconItem> regAircons = new ArrayList<>();
    public final List<HaClimateItem> regHaClimates = new ArrayList<>();
    public final List<OutletItem> regOutlets = new ArrayList<>();
    public static final int APPLIANCES_PER_PAGE = 6;
    public int appliancePage;

    public static int appliancePageCount(int size) {
        return size <= 0 ? 0 : 1 + (size - 1) / APPLIANCES_PER_PAGE;
    }

    public void changeAppliancePage(int delta, int size) {
        appliancePage = Math.max(0, Math.min(appliancePage + delta, appliancePageCount(size) - 1));
    }

    public final List<HaApplianceItem> regAppliances = new ArrayList<>();

    private final Map<String, Long> debounceMap = new HashMap<>();
    private final Map<String, PendingOverride> pendingOverrides = new HashMap<>();
    private final List<String> homeLightSlots = new ArrayList<>();
    private final Map<String, Long> lightMru = new HashMap<>();
    private Map<String, Boolean> prevLightOnMap = null;
    private final List<String> pendingHomePromotions = new ArrayList<>();
    private long homeMruTick = 0L;

    private List<LightItem> cachedAllLights = null;
    private List<LightItem> cachedQuickLights = null;
    private List<CoverItem> cachedCovers = null;
    private List<HeaterItem> cachedHeaters = null;
    private List<AirconItem> cachedAircons = null;
    private List<HaClimateItem> cachedHaClimates = null;
    private List<OutletItem> cachedOutlets = null;
    private List<HaApplianceItem> cachedAppliances = null;
    private List<HaDoorSensorItem> cachedHaDoors = null;
    private DoorAlertInfo cachedDoors = null;
    private WeatherSummary cachedWeather = null;
    private WeatherFx cachedFx = null;
    private String cachedFxTheme = "";

    private void invalidateDerivedCache() {
        cachedAllLights = null;
        cachedQuickLights = null;
        cachedCovers = null;
        cachedHeaters = null;
        cachedAircons = null;
        cachedHaClimates = null;
        cachedOutlets = null;
        cachedAppliances = null;
        cachedHaDoors = null;
        cachedDoors = null;
        cachedWeather = null;
        cachedFx = null;
        cachedFxTheme = "";
    }

    public WallpadStateModel(Context ctx) {
        prefs = ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String savedTheme = prefs.getString(KEY_THEME, "auto");
        if ("day".equals(savedTheme) || "night".equals(savedTheme) || "auto".equals(savedTheme)) {
            themeMode = savedTheme;
        }
        try {
            String slotsStr = prefs.getString(KEY_SLOTS, "");
            if (!slotsStr.isEmpty()) {
                JSONArray arr = new JSONArray(slotsStr);
                for (int i = 0; i < arr.length(); i++) {
                    String s = arr.optString(i, "");
                    if (!s.isEmpty()) homeLightSlots.add(s);
                }
            }
            String mruStr = prefs.getString(KEY_MRU, "");
            if (!mruStr.isEmpty()) {
                JSONObject obj = new JSONObject(mruStr);
                Iterator<String> it = obj.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    long ts = obj.optLong(k, 0L);
                    lightMru.put(k, ts);
                    if (ts > homeMruTick) homeMruTick = ts;
                }
            }
        } catch (Exception ignored) {}
    }

    public void setThemeMode(String mode) {
        if (!"auto".equals(mode) && !"day".equals(mode) && !"night".equals(mode)) return;
        themeMode = mode;
        prefs.edit().putString(KEY_THEME, mode).apply();
        invalidateDerivedCache();
    }

    public void touchInteraction() { lastInteractionMs = System.currentTimeMillis(); }
    public boolean guardWakeClick() { return standbyActive || sleepActive || (System.currentTimeMillis() - lastWakeMs < 150L); }

    public boolean allowClick(String key) {
        long now = System.currentTimeMillis();
        Long prev = debounceMap.get(key);
        if (prev != null && now - prev < 300L) return false;
        debounceMap.put(key, now);
        return true;
    }

    public void setOptimistic(String key, Object expected) {
        pendingOverrides.put(key, new PendingOverride(expected, System.currentTimeMillis() + 5000L));
        invalidateDerivedCache();
    }

    public void showToast(String msg, boolean warn) {
        toastMsg = msg != null ? msg : "";
        toastWarn = warn;
        toastExpiresAtMs = System.currentTimeMillis() + 2600L;
    }

    public boolean hasActiveToast() {
        return toastMsg != null && !toastMsg.isEmpty() && System.currentTimeMillis() < toastExpiresAtMs;
    }

    public void setSnapshot(JSONObject snap) {
        this.snapshot = snap;
        syncAllOverridesWithState();
        invalidateDerivedCache();
        detectExternalLightChanges(buildAllLightItems());
        List<String> vis = getVisibleTabs();
        if (!vis.contains(activeTab)) activeTab = "home";
    }

    // ---------- Snapshot Accessors ----------

    public JSONObject optObj(JSONObject src, String key) {
        if (src == null) return null;
        Object v = src.opt(key);
        return (v instanceof JSONObject) ? (JSONObject) v : null;
    }

    public JSONArray optArr(JSONObject src, String key) {
        if (src == null) return null;
        Object v = src.opt(key);
        return (v instanceof JSONArray) ? (JSONArray) v : null;
    }

    public JSONObject connObj() { return optObj(snapshot, "conn"); }
    public JSONObject driverObj() { return optObj(snapshot, "driver"); }
    public JSONObject pamObj() { return optObj(snapshot, "pam"); }
    public JSONObject entryObj() { return optObj(snapshot, "entry"); }
    public JSONObject elevObj() { return optObj(snapshot, "elevator"); }
    public JSONObject customObj() { return optObj(snapshot, "customConfig"); }
    public JSONObject appConfigObj() { return optObj(snapshot, "appConfig"); }
    public JSONObject updaterObj() { return optObj(snapshot, "updater"); }
    public JSONObject standaloneWeatherObj() { return optObj(snapshot, "standaloneWeather"); }
    public JSONObject capsObj() { return optObj(pamObj(), "capabilities"); }

    public boolean hasNativeVendorHome() {
        JSONObject d = driverObj();
        return d != null && d.optBoolean("hasNativeVendorHome", false);
    }

    public boolean hasNativeCctv() {
        JSONObject d = driverObj();
        return d != null && d.optBoolean("hasNativeCctv", false);
    }

    public String getVendorLabelKo() {
        JSONObject d = driverObj();
        return d != null ? d.optString("vendorLabelKo", "").trim() : "";
    }

    public String getNativeHomeLabel() {
        String v = getVendorLabelKo();
        return v.isEmpty() ? "순정 홈" : (v + " 순정 홈");
    }

    public String getNativeHomeShortLabel() {
        String v = getVendorLabelKo();
        return v.isEmpty() ? "순정 홈" : (v + " 홈");
    }

    public boolean isStandaloneMode() {
        JSONObject conn = connObj();
        if (conn != null && conn.has("standalone")) return conn.optBoolean("standalone", true);
        JSONObject ac = appConfigObj();
        return ac == null || ac.optBoolean("standalone", true);
    }

    public boolean isHaOnline() {
        JSONObject ha = optObj(snapshot, "ha");
        return ha != null && ha.optBoolean("online", false);
    }

    public boolean hasVoiceAlerts() {
        return !isStandaloneMode();
    }

    public boolean hasMqttConfigured() {
        JSONObject c = connObj();
        if (c != null && (c.optBoolean("mqttConfigured", false) || c.optBoolean("mqtt", false))) return true;
        JSONObject ac = appConfigObj();
        return ac != null && ac.optBoolean("mqttConfigured", false);
    }

    public boolean hasElevator() {
        JSONObject c = connObj();
        return c != null && (c.optBoolean("elevatorConfigured", false) || c.optBoolean("elevator", false));
    }

    public boolean hasGasValve() {
        JSONObject g = optObj(pamObj(), "gas");
        return (g != null && !g.optString("rootUuid", "").isEmpty()) || isCapTrue("hasGas");
    }

    public boolean hasFan() {
        JSONObject f = optObj(pamObj(), "fan");
        return (f != null && !f.optString("rootUuid", "").isEmpty()) || isCapTrue("hasFan");
    }

    public boolean hasAirCleaner() {
        JSONObject cl = optObj(pamObj(), "airCleaner");
        return (cl != null && !cl.optString("rootUuid", "").isEmpty()) || isCapTrue("hasAirCleaner");
    }

    public boolean hasAirQuality() {
        JSONObject a = optObj(pamObj(), "airQuality");
        return (a != null && (a.has("temp") || a.has("humidity") || a.has("co2") || a.has("pm25")))
                || isCapTrue("hasAirQuality");
    }

    public boolean hasAwayMode() {
        JSONObject aw = optObj(pamObj(), "awayMode");
        return (aw != null && !aw.optString("rootUuid", "").isEmpty()) || isCapTrue("hasAwayMode");
    }

    public boolean hasPreventMode() {
        JSONObject pv = optObj(pamObj(), "preventMode");
        return (pv != null && !pv.optString("rootUuid", "").isEmpty()) || isCapTrue("hasPreventMode");
    }

    public boolean hasPowerSensor() {
        String eid = customEntityKey("powerSensorEntity");
        return (isHaOnline() && !eid.isEmpty()) || !buildOutlets().isEmpty();
    }

    public boolean hasSecuritySensors() {
        JSONArray z = optArr(pamObj(), "securityZones");
        if (z != null) {
            for (int i = 0; i < z.length(); i++) {
                JSONObject item = z.optJSONObject(i);
                if (item != null && !item.optBoolean("hidden", false)) return true;
            }
        }
        return !buildHaDoorSensors().isEmpty();
    }

    public boolean hasAnyClimate() {
        return !buildHeaters().isEmpty() || !buildAircons().isEmpty() || !buildHaClimates().isEmpty();
    }

    /**
     * Pure FCIS card planner for Home bottom-left (x=12..802, y=762..1068).
     * Includes only hardware/features actually present and enabled; reflows to supported
     * climate summary or live weather forecast when no elevator/gas/entry hardware exists.
     */
    public static List<String> planHomeBottomLeftCards(boolean showEvPref, boolean hasElevator,
                                                       boolean showGasPref, boolean hasGas,
                                                       boolean showEntryPref, boolean hasNativeEntry,
                                                       boolean hasAnyClimate) {
        List<String> out = new ArrayList<String>(2);
        if (showEvPref && hasElevator) out.add("elevator");
        if ((showGasPref && hasGas) || (showEntryPref && hasNativeEntry)) out.add("safety_entry");
        if (out.isEmpty()) {
            out.add(hasAnyClimate ? "climate_summary" : "forecast");
        }
        return out;
    }

    public List<String> resolveHomeBottomLeftCards() {
        JSONObject cc = customObj();
        boolean showEvPref = cc == null || cc.optBoolean("showElevatorCard", true);
        boolean showGasPref = cc == null || cc.optBoolean("showGasCard", true);
        boolean showEntryPref = cc == null || cc.optBoolean("showEntrySection", true);
        return planHomeBottomLeftCards(showEvPref, hasElevator(),
                showGasPref, hasGasValve(),
                showEntryPref, hasNativeVendorHome(),
                hasAnyClimate());
    }

    /**
     * Pure FCIS card planner for Home bottom-right (x=820..1908, y=822..1068).
     * Never emits unconfigured placeholders; dynamically fills the row with supported cards.
     */
    public static List<String> planHomeBottomRightCards(boolean hasIndoorAirOrVent,
                                                        boolean hasCovers,
                                                        boolean hasAppliances,
                                                        boolean hasPowerOrModes,
                                                        boolean hasAnyClimate,
                                                        boolean leftUsedClimate,
                                                        boolean leftUsedForecast) {
        List<String> out = new ArrayList<String>(3);
        if (hasIndoorAirOrVent) out.add("indoor_air");
        if (hasCovers) out.add("curtain");
        else if (hasAppliances) out.add("appliance");
        if (hasPowerOrModes) out.add("power_modes");
        if (out.size() < 2 && hasAnyClimate && !leftUsedClimate) {
            out.add("climate_summary");
        }
        if (out.isEmpty()) {
            out.add("outdoor_air");
            if (!leftUsedForecast) out.add("forecast");
        }
        return out;
    }

    public List<String> resolveHomeBottomRightCards(List<String> bottomLeftCards) {
        boolean leftClimate = bottomLeftCards != null && bottomLeftCards.contains("climate_summary");
        boolean leftForecast = bottomLeftCards != null && bottomLeftCards.contains("forecast");
        boolean hasIndoor = hasAirQuality() || hasFan() || hasAirCleaner();
        boolean hasCovers = !buildCovers().isEmpty();
        boolean hasApps = !buildHaAppliances().isEmpty();
        boolean hasPowerOrModes = hasPowerSensor() || hasAwayMode()
                || !buildAllLightItems().isEmpty() || hasCovers;
        return planHomeBottomRightCards(hasIndoor, hasCovers, hasApps, hasPowerOrModes,
                hasAnyClimate(), leftClimate, leftForecast);
    }

    public boolean isUpdateAvailable() {
        JSONObject u = updaterObj();
        return u != null && u.optBoolean("updateAvailable", false);
    }

    public String getSetupWebUrl() {
        return snapshot != null ? snapshot.optString("setupWebUrl", "") : "";
    }

    public String getSetupPin() {
        return snapshot != null ? snapshot.optString("setupPin", "----") : "----";
    }

    public String getActiveThemePackId() {
        if (!com.sobamemil.wallpad.Config.FEATURE_THEME_PACKS) return com.sobamemil.wallpad.Config.DEFAULT_THEME_PACK;
        JSONObject ac = appConfigObj();
        String id = ac != null ? ac.optString("themePack", com.sobamemil.wallpad.Config.DEFAULT_THEME_PACK) : com.sobamemil.wallpad.Config.DEFAULT_THEME_PACK;
        return (id == null || id.trim().isEmpty()) ? com.sobamemil.wallpad.Config.DEFAULT_THEME_PACK : id.trim();
    }

    public boolean getMainSwitchOn() {
        JSONObject ms = optObj(pamObj(), "mainSwitch");
        return getOverrideBool("mainSwitch", ms != null && ms.optBoolean("on", false));
    }

    public boolean hasMainSwitch() {
        JSONObject ms = optObj(pamObj(), "mainSwitch");
        return ms != null && !ms.optString("rootUuid", "").isEmpty();
    }

    public static String resolveMainSwitchAction(boolean hasMainSwitch, boolean mainOn) {
        if (!hasMainSwitch) return null;
        return mainOn ? "off" : "on";
    }

    public static String mainSwitchButtonLabel(boolean mainOn) {
        return mainOn ? "일괄 소등" : "소등 해제";
    }

    public List<String> getVisibleTabs() {
        Set<String> available = new HashSet<>();
        available.add("home");
        if (!buildAllLightItems().isEmpty() || !buildCovers().isEmpty()) {
            available.add("lights");
        }
        JSONObject pam = pamObj();
        boolean hasClimate = !buildHeaters().isEmpty() || !buildAircons().isEmpty() || !buildHaClimates().isEmpty()
                || isCapTrue("hasFan") || isCapTrue("hasAirCleaner") || isCapTrue("hasAirQuality")
                || (optObj(pam, "fan") != null && optObj(pam, "fan").length() > 0);
        if (hasClimate) available.add("climate");

        boolean hasEv = hasElevator();
        JSONArray visitors = optArr(entryObj(), "visitors");
        boolean hasEntry = getPrimaryDoorLock() != null || hasEv || (visitors != null && visitors.length() > 0)
                || hasSecuritySensors() || hasAwayMode() || hasPreventMode();
        if (hasEntry) available.add("entry");

        JSONObject eds = optObj(optObj(snapshot, "edsCctv"), "eds");
        boolean hasEds = eds != null && eds.optBoolean("available", false);
        if (!buildOutlets().isEmpty() || hasEds || !buildHaAppliances().isEmpty()) {
            available.add("energy");
        }

        JSONObject cc = customObj();
        Set<String> hidden = new HashSet<>();
        JSONArray hideArr = optArr(cc, "hiddenTabs");
        if (hideArr != null) {
            for (int i = 0; i < hideArr.length(); i++) {
                String ht = hideArr.optString(i, "").trim().toLowerCase(Locale.US);
                if (!ht.isEmpty() && !"home".equals(ht)) hidden.add(ht);
            }
        }
        List<String> order = new ArrayList<>();
        order.add("home");
        JSONArray orderArr = optArr(cc, "tabOrder");
        if (orderArr != null) {
            for (int i = 0; i < orderArr.length(); i++) {
                String t = orderArr.optString(i, "").trim().toLowerCase(Locale.US);
                if (!t.isEmpty() && !"home".equals(t) && !order.contains(t)) order.add(t);
            }
        }
        for (int i = 0; i < TAB_ORDER.length; i++) {
            if (!order.contains(TAB_ORDER[i])) order.add(TAB_ORDER[i]);
        }
        List<String> tabs = new ArrayList<>();
        for (int i = 0; i < order.size(); i++) {
            String t = order.get(i);
            if ("home".equals(t) || (available.contains(t) && !hidden.contains(t))) {
                tabs.add(t);
            }
        }
        return tabs;
    }

    public static String tabLabelFor(String tabKey) {
        if ("lights".equals(tabKey)) return "조명·커튼";
        if ("climate".equals(tabKey)) return "냉난방·공기";
        if ("entry".equals(tabKey)) return "출입·방문";
        if ("energy".equals(tabKey)) return "가전·전력";
        return "홈";
    }

    private boolean isCapTrue(String capKey) {
        JSONObject c = capsObj();
        return c != null && c.optBoolean(capKey, false);
    }

    public JSONObject haEntity(String entityId) {
        if (entityId == null || entityId.isEmpty()) return null;
        JSONObject ha = optObj(snapshot, "ha");
        JSONObject entities = optObj(ha, "entities");
        return optObj(entities, entityId);
    }

    public String haState(String entityId, String fallback) {
        JSONObject e = haEntity(entityId);
        if (e == null || !e.has("state") || e.isNull("state")) return fallback;
        String s = String.valueOf(e.opt("state"));
        return (s.isEmpty() || "null".equals(s)) ? fallback : s;
    }

    public String haAttrStr(String entityId, String attr, String fallback) {
        JSONObject a = optObj(haEntity(entityId), "attributes");
        if (a == null || !a.has(attr) || a.isNull(attr)) return fallback;
        return String.valueOf(a.opt(attr));
    }

    public double haAttrDouble(String entityId, String attr, double fallback) {
        JSONObject a = optObj(haEntity(entityId), "attributes");
        if (a == null || !a.has(attr) || a.isNull(attr)) return fallback;
        try {
            double v = Double.parseDouble(String.valueOf(a.opt(attr)));
            return Double.isNaN(v) ? fallback : v;
        } catch (Exception ex) {
            return fallback;
        }
    }

    public boolean hasAttr(String entityId, String attr) {
        JSONObject a = optObj(haEntity(entityId), "attributes");
        return a != null && a.has(attr) && !a.isNull(attr);
    }

    public String customEntityKey(String key) {
        JSONObject cc = customObj();
        return cc != null ? cc.optString(key, "").trim() : "";
    }

    public boolean getOverrideBool(String key, boolean actualVal) {
        PendingOverride ov = pendingOverrides.get(key);
        if (ov != null) {
            if (System.currentTimeMillis() > ov.expiresAtMs) {
                pendingOverrides.remove(key);
                return actualVal;
            }
            return ov.expected instanceof Boolean ? (Boolean) ov.expected : Boolean.parseBoolean(String.valueOf(ov.expected));
        }
        return actualVal;
    }

    public String getOverrideStr(String key, String actualVal) {
        PendingOverride ov = pendingOverrides.get(key);
        if (ov != null) {
            if (System.currentTimeMillis() > ov.expiresAtMs) {
                pendingOverrides.remove(key);
                return actualVal;
            }
            return String.valueOf(ov.expected);
        }
        return actualVal;
    }

    private void syncAllOverridesWithState() {
        if (snapshot == null || pendingOverrides.isEmpty()) return;
        long now = System.currentTimeMillis();
        Iterator<Map.Entry<String, PendingOverride>> it = pendingOverrides.entrySet().iterator();
        while (it.hasNext()) {
            if (now > it.next().getValue().expiresAtMs) it.remove();
        }
        JSONObject pam = pamObj();
        JSONArray lights = optArr(pam, "lights");
        if (lights != null) {
            for (int i = 0; i < lights.length(); i++) {
                JSONObject l = lights.optJSONObject(i);
                if (l != null) reconcileBool("light_" + l.optInt("num"), l.optBoolean("on", false), now);
            }
        }
        JSONArray haLights = optArr(customObj(), "haLights");
        if (haLights != null) {
            for (int i = 0; i < haLights.length(); i++) {
                JSONObject hl = haLights.optJSONObject(i);
                if (hl != null) {
                    String eid = hl.optString("entityId", "");
                    if (!eid.isEmpty()) reconcileBool("ha_light_" + eid, "on".equals(haState(eid, "off")), now);
                }
            }
        }
        JSONArray heaters = optArr(pam, "heaters");
        if (heaters != null) {
            for (int i = 0; i < heaters.length(); i++) {
                JSONObject h = heaters.optJSONObject(i);
                if (h != null) {
                    int n = h.optInt("num");
                    reconcileStr("heat_mode_" + n, h.optString("mode", "off"), now);
                    reconcileStr("heat_temp_" + n, String.valueOf((int) Math.round(h.optDouble("targetTemp", 20))), now);
                }
            }
        }
        JSONArray aircons = optArr(pam, "aircons");
        if (aircons != null) {
            for (int i = 0; i < aircons.length(); i++) {
                JSONObject a = aircons.optJSONObject(i);
                if (a != null) {
                    int n = a.optInt("num");
                    reconcileBool("ac_sw_" + n, a.optBoolean("on", false), now);
                    reconcileStr("ac_temp_" + n, String.valueOf((int) Math.round(a.optDouble("targetTemp", 24))), now);
                }
            }
        }
        JSONArray outlets = optArr(pam, "outlets");
        if (outlets != null) {
            for (int i = 0; i < outlets.length(); i++) {
                JSONObject o = outlets.optJSONObject(i);
                if (o != null) reconcileBool("plug_" + o.optInt("num"), o.optBoolean("on", false), now);
            }
        }
        JSONObject fan = optObj(pam, "fan");
        if (fan != null) {
            reconcileBool("fan_sw", fan.optBoolean("on", false), now);
            reconcileStr("fan_mode", fan.optString("mode", "manual"), now);
            reconcileStr("fan_speed", fan.optString("speed", "low"), now);
        }
        JSONObject cleaner = optObj(pam, "airCleaner");
        if (cleaner != null) reconcileBool("cleaner_sw", cleaner.optBoolean("on", false), now);
        JSONObject ms = optObj(pam, "mainSwitch");
        if (ms != null) reconcileBool("mainSwitch", ms.optBoolean("on", false), now);
        JSONObject aw = optObj(pam, "awayMode");
        if (aw != null) reconcileBool("awayMode", aw.optBoolean("on", false), now);
        JSONObject pv = optObj(pam, "preventMode");
        if (pv != null) reconcileBool("prevent_sw", pv.optBoolean("on", false), now);
        JSONArray haClimates = optArr(customObj(), "haClimates");
        if (haClimates != null) {
            for (int m = 0; m < haClimates.length(); m++) {
                JSONObject mc = haClimates.optJSONObject(m);
                if (mc == null) continue;
                String eid = mc.optString("entityId", "");
                String mst = haState(eid, "off");
                boolean mOn = !"off".equals(mst) && !"unavailable".equals(mst) && !"unknown".equals(mst);
                reconcileBool("ha_cli_sw_" + eid, mOn, now);
                reconcileStr("ha_cli_t_" + eid, String.valueOf((int) Math.round(haAttrDouble(eid, "temperature", 24.0))), now);
            }
        }
        JSONArray haApps = optArr(customObj(), "haAppliances");
        if (haApps != null) {
            for (int i = 0; i < haApps.length(); i++) {
                JSONObject ap = haApps.optJSONObject(i);
                if (ap == null) continue;
                String eid = ap.optString("entityId", "");
                reconcileBool("ha_app_" + eid, isEntityActive(haState(eid, "off")), now);
            }
        }
    }

    private void reconcileBool(String key, boolean actual, long now) {
        PendingOverride ov = pendingOverrides.get(key);
        if (ov == null) return;
        boolean exp = ov.expected instanceof Boolean ? (Boolean) ov.expected : Boolean.parseBoolean(String.valueOf(ov.expected));
        if (exp == actual || now > ov.expiresAtMs) pendingOverrides.remove(key);
    }

    private void reconcileStr(String key, String actual, long now) {
        PendingOverride ov = pendingOverrides.get(key);
        if (ov == null) return;
        if (String.valueOf(ov.expected).equals(String.valueOf(actual)) || now > ov.expiresAtMs) pendingOverrides.remove(key);
    }

    // ---------- Localization & Labels ----------

    public static String conditionKo(String raw) {
        if (raw == null) return "";
        switch (raw.toLowerCase(Locale.US)) {
            case "sunny": return "맑음";
            case "clear-night": return "맑은 밤";
            case "partlycloudy": return "구름 조금";
            case "cloudy": return "흐림";
            case "rainy": return "비";
            case "pouring": return "호우";
            case "snowy": return "눈";
            case "snowy-rainy": return "진눈깨비";
            case "fog": return "안개";
            case "windy": return "강풍";
            case "lightning": return "낙뢰";
            case "lightning-rainy": return "뇌우";
            case "hail": return "우박";
            default: return localizeHaState(raw);
        }
    }

    public static String conditionIconKey(String cond) {
        String s = cond != null ? cond.toLowerCase(Locale.US) : "";
        if ("sunny".equals(s)) return "sun";
        if ("clear-night".equals(s)) return "moon";
        if ("rainy".equals(s) || "pouring".equals(s) || "lightning-rainy".equals(s) || "hail".equals(s)) return "rain";
        if ("snowy".equals(s) || "snowy-rainy".equals(s)) return "snow";
        if ("cloudy".equals(s) || "fog".equals(s)) return "cloud";
        return "partly";
    }

    public static String localizeHaState(String val) {
        if (val == null) return "연결 대기";
        String s = val.toLowerCase(Locale.US).trim();
        if ("unavailable".equals(s) || "unknown".equals(s) || s.isEmpty()) return "연결 대기";
        if ("closed".equals(s)) return "닫힘";
        if ("open".equals(s)) return "열림";
        if ("opening".equals(s)) return "여는 중";
        if ("closing".equals(s)) return "닫는 중";
        if ("on".equals(s)) return "켜짐";
        if ("off".equals(s)) return "꺼짐";
        if ("playing".equals(s)) return "재생 중";
        if ("idle".equals(s) || "stop".equals(s) || "none".equals(s) || "standby".equals(s)) return "대기 중";
        if ("docked".equals(s)) return "충전 도킹";
        if ("cleaning".equals(s) || "running".equals(s) || "drying".equals(s)) return "작동 중";
        if ("returning".equals(s)) return "복귀 중";
        if ("paused".equals(s)) return "일시정지";
        if ("charging".equals(s)) return "충전 중";
        return val;
    }

    public static String bearingToKo(double deg) {
        double d = ((deg % 360.0) + 360.0) % 360.0;
        String[] dirs = {"북풍", "북동풍", "동풍", "남동풍", "남풍", "남서풍", "서풍", "북서풍"};
        return dirs[(int) (Math.round(d / 45.0) % 8)];
    }

    public static String roomLabelKo(String room) {
        if (room == null || room.isEmpty()) return "공용";
        switch (room.toLowerCase(Locale.US)) {
            case "living": return "거실";
            case "kitchen": return "주방";
            case "bedroom": return "안방";
            case "room": return "방";
            case "hall": return "복도";
            case "office": return "서재";
            case "guest": return "게스트룸";
            case "laundry": return "세탁실";
            case "common": return "공용";
            default: return room;
        }
    }

    public static String formatNum(double val) {
        if (Double.isNaN(val)) return "--";
        if (Math.abs(val - Math.rint(val)) < 0.05) return String.valueOf((long) Math.rint(val));
        return String.valueOf(Math.round(val * 10.0) / 10.0);
    }

    private static boolean isEntityActive(String raw) {
        if (raw == null) return false;
        String s = raw.toLowerCase(Locale.US).trim();
        return "on".equals(s) || "cleaning".equals(s) || "running".equals(s) || "drying".equals(s)
                || "returning".equals(s) || "open".equals(s) || "heat".equals(s) || "cool".equals(s);
    }

    // ---------- Weather & Standalone Open-Meteo Fallback ----------

    public JSONObject resolveWeatherEntityObj() {
        String configuredEid = customEntityKey("weatherEntity");
        if (isHaOnline() && !configuredEid.isEmpty()) {
            JSONObject e = haEntity(configuredEid);
            if (e != null) return e;
        }
        JSONObject omEntities = optObj(standaloneWeatherObj(), "entities");
        return optObj(omEntities, "weather.home");
    }

    public JSONObject resolveSunEntityObj() {
        if (isHaOnline()) {
            JSONObject e = haEntity("sun.sun");
            if (e != null) return e;
        }
        JSONObject omEntities = optObj(standaloneWeatherObj(), "entities");
        return optObj(omEntities, "sun.sun");
    }

    public JSONObject resolveForecastsObj() {
        String configuredEid = customEntityKey("weatherEntity");
        if (isHaOnline() && !configuredEid.isEmpty()) {
            JSONObject fc = optObj(optObj(snapshot, "ha"), "forecasts");
            JSONArray d = optArr(fc, "daily");
            JSONArray h = optArr(fc, "hourly");
            if ((d != null && d.length() > 0) || (h != null && h.length() > 0)) return fc;
        }
        return optObj(standaloneWeatherObj(), "forecasts");
    }

    public String getAirGradeValue() {
        String eid = customEntityKey("airGradeEntity");
        if (isHaOnline() && !eid.isEmpty()) {
            String s = haState(eid, "");
            if (!s.isEmpty() && !"unavailable".equals(s) && !"unknown".equals(s)) return s;
        }
        JSONObject cur = optObj(standaloneWeatherObj(), "current");
        return cur != null ? cur.optString("airGrade", "") : "";
    }

    public String getOutdoorPm25Value() {
        String eid = customEntityKey("pm25Entity");
        if (isHaOnline() && !eid.isEmpty()) {
            String s = haState(eid, "");
            if (!s.isEmpty() && !"unavailable".equals(s) && !"unknown".equals(s)) return s;
        }
        JSONObject cur = optObj(standaloneWeatherObj(), "current");
        return (cur != null && cur.has("pm25")) ? String.valueOf(cur.opt("pm25")) : "";
    }

    public String getOutdoorPm10Value() {
        String eid = customEntityKey("pm10Entity");
        if (isHaOnline() && !eid.isEmpty()) {
            String s = haState(eid, "");
            if (!s.isEmpty() && !"unavailable".equals(s) && !"unknown".equals(s)) return s;
        }
        JSONObject cur = optObj(standaloneWeatherObj(), "current");
        return (cur != null && cur.has("pm10")) ? String.valueOf(cur.opt("pm10")) : "";
    }

    public String resolveEffectiveTheme() {
        if ("day".equals(themeMode)) return "day";
        if ("night".equals(themeMode)) return "night";
        JSONObject sun = resolveSunEntityObj();
        String sunState = sun != null ? sun.optString("state", "") : "";
        if ("below_horizon".equals(sunState)) return "night";
        if ("above_horizon".equals(sunState)) return "day";
        int hr = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        return (hr < 6 || hr >= 18) ? "night" : "day";
    }

    public String resolveSceneType(String eff) {
        if ("night".equals(eff)) return "night";
        JSONObject w = resolveWeatherEntityObj();
        String cond = w != null ? w.optString("state", "").toLowerCase(Locale.US) : "";
        if ("rainy".equals(cond) || "pouring".equals(cond) || "lightning-rainy".equals(cond) || "snowy".equals(cond)) {
            return "rain";
        }
        JSONObject sunAttrs = optObj(resolveSunEntityObj(), "attributes");
        if (sunAttrs != null && sunAttrs.has("elevation")) {
            double elev = sunAttrs.optDouble("elevation", 30.0);
            if (elev <= 8.0 && elev > -4.0) return "sunset";
        } else {
            int hr = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
            if (hr >= 16 && hr < 19) return "sunset";
        }
        return "day";
    }

    public float lunarPhaseFraction() {
        return lunarPhaseFractionAt(System.currentTimeMillis());
    }

    /**
     * Astronomical lunar phase fraction in [0.0, 1.0): 0.0 = New Moon, 0.5 = Full Moon.
     * Uses Meeus reference New Moon 2000-01-06 18:14:00 UTC (947182440000 ms).
     */
    public static float lunarPhaseFractionAt(long epochMs) {
        long knownNewMoonMs = 947182440000L;
        double synodicMs = 29.53058867 * 86400000.0;
        double diff = ((epochMs - knownNewMoonMs) % synodicMs + synodicMs) % synodicMs;
        return (float) (diff / synodicMs);
    }

    public WeatherSummary getWeatherSummary() {
        if (cachedWeather != null) return cachedWeather;
        WeatherSummary ws = new WeatherSummary();
        JSONObject w = resolveWeatherEntityObj();
        ws.grade = getAirGradeValue();
        ws.pm25 = getOutdoorPm25Value();
        ws.pm10 = getOutdoorPm10Value();
        if (w == null) {
            cachedWeather = ws;
            return ws;
        }
        JSONObject a = optObj(w, "attributes");
        ws.temp = (a != null && a.has("temperature") && !a.isNull("temperature")) ? formatNum(a.optDouble("temperature", Double.NaN)) : "--";
        ws.cond = conditionKo(w.optString("state", ""));
        String city = "";
        JSONObject om = standaloneWeatherObj();
        if (om != null && om.optBoolean("online", false)) city = om.optString("city", "");
        String prefix = city.isEmpty() ? "실외 " : (city + " ");
        String suffix = (!ws.grade.isEmpty() && !"unavailable".equals(ws.grade)) ? (" · 대기 " + ws.grade) : "";
        ws.label = prefix + ws.temp + "° " + ws.cond + suffix;
        cachedWeather = ws;
        return ws;
    }

    static int clampCloudPctForCondition(String cond, double cloudRaw) {
        int pct = (int) Math.max(0, Math.min(100, Math.round(cloudRaw)));
        if (cond == null) return pct;
        String c = cond.toLowerCase(Locale.US);
        if ("sunny".equals(c) || "clear-night".equals(c)) return Math.min(pct, 20);
        if ("partlycloudy".equals(c)) return Math.max(20, Math.min(pct, 65));
        if ("cloudy".equals(c)) return Math.max(65, Math.min(pct, 95));
        if ("rainy".equals(c) || "pouring".equals(c) || "snowy".equals(c)
                || "snowy-rainy".equals(c) || "fog".equals(c) || "lightning-rainy".equals(c)) {
            return Math.max(80, pct);
        }
        return pct;
    }

    public WeatherFx resolveWeatherFx(String eff) {
        if (cachedFx != null && eff != null && eff.equals(cachedFxTheme)) return cachedFx;
        WeatherFx fx = new WeatherFx();
        fx.effTheme = eff;
        fx.scene = resolveSceneType(eff);

        JSONObject w = resolveWeatherEntityObj();
        JSONObject wa = optObj(w, "attributes");
        JSONArray hourly = optArr(resolveForecastsObj(), "hourly");
        JSONObject h0 = (hourly != null && hourly.length() > 0) ? hourly.optJSONObject(0) : null;
        String cond = w != null ? w.optString("state", "").toLowerCase(Locale.US) : "";
        fx.cond = cond;

        double windKmh = (wa != null && wa.has("wind_speed")) ? wa.optDouble("wind_speed", 6.0) : 6.0;
        double bearing = (wa != null && wa.has("wind_bearing")) ? wa.optDouble("wind_bearing", 290.0) : 290.0;
        fx.windKmh = Math.round(windKmh * 10.0) / 10.0;
        fx.windMs = Math.round((windKmh / 3.6) * 10.0) / 10.0;
        fx.windBearing = ((bearing % 360.0) + 360.0) % 360.0;
        fx.bearingKo = bearingToKo(fx.windBearing);
        fx.windDir = (fx.windBearing >= 0.0 && fx.windBearing < 180.0) ? -1 : 1;

        double cloudRaw = (wa != null && wa.has("cloud_coverage")) ? wa.optDouble("cloud_coverage", Double.NaN)
                : (h0 != null && h0.has("cloud_coverage") ? h0.optDouble("cloud_coverage", Double.NaN) : Double.NaN);
        if (Double.isNaN(cloudRaw)) {
            if ("sunny".equals(cond) || "clear-night".equals(cond)) cloudRaw = 5.0;
            else if ("partlycloudy".equals(cond)) cloudRaw = 42.0;
            else if ("cloudy".equals(cond)) cloudRaw = 82.0;
            else if ("rainy".equals(cond) || "pouring".equals(cond) || "snowy".equals(cond) || "fog".equals(cond) || "lightning-rainy".equals(cond)) cloudRaw = 95.0;
            else cloudRaw = 25.0;
        }
        fx.cloudPct = clampCloudPctForCondition(cond, cloudRaw);
        fx.cloudTier = fx.cloudPct < 15 ? 0 : (fx.cloudPct < 40 ? 1 : (fx.cloudPct < 70 ? 2 : (fx.cloudPct < 90 ? 3 : 4)));
        double precipMm = (wa != null && wa.has("precipitation")) ? wa.optDouble("precipitation", 0.0)
                : (h0 != null ? h0.optDouble("precipitation", 0.0) : 0.0);
        fx.precipMm = Math.round(precipMm * 10.0) / 10.0;
        double vis = (wa != null && wa.has("visibility")) ? wa.optDouble("visibility", 10.0) : 10.0;

        JSONObject sunAttrs = optObj(resolveSunEntityObj(), "attributes");
        double sunElev = (sunAttrs != null && sunAttrs.has("elevation")) ? sunAttrs.optDouble("elevation", "day".equals(eff) ? 32.0 : -15.0) : ("day".equals(eff) ? 32.0 : -15.0);
        double sunAzim = (sunAttrs != null && sunAttrs.has("azimuth")) ? sunAttrs.optDouble("azimuth", 180.0) : 180.0;
        fx.sunTopPct = (float) Math.max(10.0, Math.min(42.0, Math.round(44.0 - (Math.max(0.0, Math.min(65.0, sunElev)) / 65.0) * 34.0)));
        fx.sunLeftPct = (float) Math.round(18.0 + Math.max(0.0, Math.min(1.0, (sunAzim - 70.0) / 220.0)) * 66.0);
        fx.isSunsetSun = (sunElev <= 12.0 && sunElev > -5.0);

        double pm25 = 0.0;
        try { pm25 = Double.parseDouble(getOutdoorPm25Value()); } catch (Exception ignored) {}
        String airGrade = getAirGradeValue();
        fx.isSnow = ("snowy".equals(cond) || "snowy-rainy".equals(cond));
        fx.isStorm = ("lightning".equals(cond) || "lightning-rainy".equals(cond) || windKmh >= 42.0);
        fx.isRain = ("rainy".equals(cond) || "pouring".equals(cond) || "lightning-rainy".equals(cond) || "snowy-rainy".equals(cond));
        fx.isHeavyRain = ("pouring".equals(cond) || fx.isStorm || precipMm >= 2.0);
        fx.isFog = ("fog".equals(cond) || vis < 3.5);
        fx.isHaze = (!fx.isRain && !fx.isSnow && (pm25 >= 36.0 || "나쁨".equals(airGrade) || "매우나쁨".equals(airGrade)));
        fx.hasBirds = ("day".equals(eff) && !fx.isRain && !fx.isSnow && !fx.isFog && !fx.isStorm && fx.cloudPct < 60 && windKmh < 22.0);
        fx.windLvl = windKmh < 8.0 ? 0 : (windKmh < 18.0 ? 1 : (windKmh < 32.0 ? 2 : 3));

        if ("night".equals(eff)) fx.skyType = "sky-night";
        else if (fx.isStorm) fx.skyType = "sky-storm";
        else if ("sunset".equals(fx.scene)) fx.skyType = "sky-sunset";
        else if (fx.isRain || fx.isFog || fx.isSnow || fx.cloudPct >= 80) fx.skyType = "sky-rain";
        else if (fx.isHaze || fx.cloudPct >= 55) fx.skyType = "sky-haze";
        else fx.skyType = "sky-day";
        fx.lunarPhase = lunarPhaseFraction();
        cachedFx = fx;
        cachedFxTheme = eff != null ? eff : "";
        return fx;
    }

    // ---------- Dynamic Device Lists ----------

    public List<LightItem> buildAllLightItems() {
        if (cachedAllLights != null) return cachedAllLights;
        List<LightItem> list = new ArrayList<>();
        JSONArray lights = optArr(pamObj(), "lights");
        if (lights != null) {
            for (int i = 0; i < lights.length(); i++) {
                JSONObject l = lights.optJSONObject(i);
                if (l == null || l.optBoolean("hidden", false)) continue;
                int num = l.optInt("num", i + 1);
                LightItem it = new LightItem();
                it.type = "pam";
                it.num = num;
                it.key = "light_" + num;
                it.rootUuid = l.optString("rootUuid", "");
                it.subUuid = l.optString("subUuid", "");
                it.name = l.optString("name", "조명 " + num);
                it.room = roomLabelKo(l.optString("room", "common"));
                it.on = getOverrideBool(it.key, l.optBoolean("on", false));
                it.dimmable = l.optBoolean("dimmable", false);
                it.levelSubUuid = l.optString("levelSubUuid", "");
                it.levelSort = l.optString("levelSort", "switchDimmer");
                int rawLvl = l.optInt("level", it.on ? 100 : 0);
                try { it.level = Integer.parseInt(getOverrideStr("light_lvl_" + num, String.valueOf(rawLvl))); }
                catch (Exception e) { it.level = rawLvl; }
                list.add(it);
            }
        }
        JSONArray haLights = optArr(customObj(), "haLights");
        if (haLights != null) {
            for (int j = 0; j < haLights.length(); j++) {
                JSONObject hl = haLights.optJSONObject(j);
                if (hl == null) continue;
                String eid = hl.optString("entityId", "").trim();
                if (eid.isEmpty()) continue;
                LightItem it = new LightItem();
                it.type = "ha";
                it.key = "ha_light_" + eid;
                it.entityId = eid;
                String fname = haAttrStr(eid, "friendly_name", eid);
                it.name = hl.optString("name", "").isEmpty() ? fname : hl.optString("name", fname);
                it.room = roomLabelKo(hl.optString("room", "common"));
                it.on = getOverrideBool(it.key, "on".equals(haState(eid, "off")));
                list.add(it);
            }
        }
        cachedAllLights = list;
        return list;
    }

    public List<CoverItem> buildCovers() {
        if (cachedCovers != null) return cachedCovers;
        List<CoverItem> list = new ArrayList<>();
        JSONArray pamCurtains = optArr(pamObj(), "curtains");
        if (pamCurtains != null) {
            for (int i = 0; i < pamCurtains.length(); i++) {
                JSONObject c = pamCurtains.optJSONObject(i);
                if (c == null || c.optBoolean("hidden", false)) continue;
                CoverItem it = new CoverItem();
                it.type = "pam";
                it.key = "pam_curtain_" + c.optInt("num", i + 1);
                it.rootUuid = c.optString("rootUuid", "");
                it.controlSubUuid = c.optString("controlSubUuid", "");
                it.name = c.optString("name", "커튼 " + (i + 1));
                it.state = c.optString("state", "closed");
                it.open = c.optBoolean("open", false);
                it.position = c.optInt("position", it.open ? 100 : 0);
                list.add(it);
            }
        }
        JSONArray haCovers = optArr(customObj(), "haCovers");
        if (haCovers != null) {
            for (int i = 0; i < haCovers.length(); i++) {
                JSONObject hc = haCovers.optJSONObject(i);
                if (hc == null) continue;
                String eid = hc.optString("entityId", "").trim();
                if (eid.isEmpty()) continue;
                CoverItem it = new CoverItem();
                it.type = "ha";
                it.key = "ha_cover_" + eid;
                it.entityId = eid;
                String fname = haAttrStr(eid, "friendly_name", eid);
                it.name = hc.optString("name", "").isEmpty() ? fname : hc.optString("name", fname);
                it.state = haState(eid, "closed");
                it.position = (int) Math.round(haAttrDouble(eid, "current_position", "open".equals(it.state) ? 100.0 : 0.0));
                it.open = "open".equals(it.state) || it.position > 5;
                list.add(it);
            }
        }
        cachedCovers = list;
        return list;
    }

    public List<HeaterItem> buildHeaters() {
        if (cachedHeaters != null) return cachedHeaters;
        List<HeaterItem> list = new ArrayList<>();
        JSONArray arr = optArr(pamObj(), "heaters");
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null || o.optBoolean("hidden", false)) continue;
                HeaterItem h = new HeaterItem();
                h.num = o.optInt("num", i + 1);
                h.name = o.optString("name", "난방 " + h.num);
                h.rootUuid = o.optString("rootUuid", "");
                h.mode = getOverrideStr("heat_mode_" + h.num, o.optString("mode", "off"));
                h.heating = "heat".equalsIgnoreCase(h.mode) || "on".equalsIgnoreCase(h.mode);
                h.currentTemp = o.optDouble("currentTemp", 20.0);
                int rawTarget = (int) Math.round(o.optDouble("targetTemp", 20.0));
                try { h.targetTemp = Integer.parseInt(getOverrideStr("heat_temp_" + h.num, String.valueOf(rawTarget))); }
                catch (Exception e) { h.targetTemp = rawTarget; }
                h.modeSubUuid = o.optString("modeSubUuid", "");
                h.setpointSubUuid = o.optString("setpointSubUuid", "");
                list.add(h);
            }
        }
        cachedHeaters = list;
        return list;
    }

    public List<AirconItem> buildAircons() {
        if (cachedAircons != null) return cachedAircons;
        List<AirconItem> list = new ArrayList<>();
        JSONArray arr = optArr(pamObj(), "aircons");
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null || o.optBoolean("hidden", false)) continue;
                AirconItem a = new AirconItem();
                a.num = o.optInt("num", i + 1);
                a.name = o.optString("name", "에어컨 " + a.num);
                a.rootUuid = o.optString("rootUuid", "");
                a.switchSubUuid = o.optString("switchSubUuid", "");
                a.modeSubUuid = o.optString("modeSubUuid", "");
                a.setpointSubUuid = o.optString("setpointSubUuid", "");
                a.on = getOverrideBool("ac_sw_" + a.num, o.optBoolean("on", false));
                a.mode = o.optString("mode", a.on ? "cool" : "off");
                a.currentTemp = o.optDouble("currentTemp", 24.0);
                int rawTarget = (int) Math.round(o.optDouble("targetTemp", 24.0));
                try { a.targetTemp = Integer.parseInt(getOverrideStr("ac_temp_" + a.num, String.valueOf(rawTarget))); }
                catch (Exception e) { a.targetTemp = rawTarget; }
                a.fanSpeed = o.optString("fanSpeed", "auto");
                list.add(a);
            }
        }
        cachedAircons = list;
        return list;
    }

    public List<HaClimateItem> buildHaClimates() {
        if (cachedHaClimates != null) return cachedHaClimates;
        List<HaClimateItem> list = new ArrayList<>();
        JSONArray arr = optArr(customObj(), "haClimates");
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String eid = o.optString("entityId", "").trim();
                if (eid.isEmpty()) continue;
                HaClimateItem item = new HaClimateItem();
                item.entityId = eid;
                String fname = haAttrStr(eid, "friendly_name", eid);
                item.name = o.optString("name", "").isEmpty() ? fname : o.optString("name", fname);
                String mst = haState(eid, "off");
                boolean actualOn = !"off".equals(mst) && !"unavailable".equals(mst) && !"unknown".equals(mst);
                item.on = getOverrideBool("ha_cli_sw_" + eid, actualOn);
                item.hasCurrentTemp = hasAttr(eid, "current_temperature");
                item.currentTemp = item.hasCurrentTemp ? haAttrDouble(eid, "current_temperature", 0.0) : 0.0;
                int rawTarget = (int) Math.round(haAttrDouble(eid, "temperature", 24.0));
                try { item.targetTemp = Integer.parseInt(getOverrideStr("ha_cli_t_" + eid, String.valueOf(rawTarget))); }
                catch (Exception e) { item.targetTemp = rawTarget; }
                list.add(item);
            }
        }
        cachedHaClimates = list;
        return list;
    }

    public DoorLockItem getPrimaryDoorLock() {
        JSONObject lk = optObj(pamObj(), "doorLock");
        if (lk == null || lk.optString("rootUuid", "").isEmpty() || lk.optBoolean("hidden", false)) return null;
        DoorLockItem item = new DoorLockItem();
        item.num = lk.optInt("num", 1);
        item.name = lk.optString("name", "도어락");
        item.rootUuid = lk.optString("rootUuid", "");
        item.subUuid = lk.optString("subUuid", "");
        item.locked = lk.optBoolean("locked", true);
        item.value = lk.optString("value", "lock");
        return item;
    }

    public List<OutletItem> buildOutlets() {
        if (cachedOutlets != null) return cachedOutlets;
        List<OutletItem> list = new ArrayList<>();
        JSONArray arr = optArr(pamObj(), "outlets");
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null || o.optBoolean("hidden", false)) continue;
                OutletItem it = new OutletItem();
                it.num = o.optInt("num", i + 1);
                it.name = o.optString("name", "콘센트 " + it.num);
                it.rootUuid = o.optString("rootUuid", "");
                it.subUuid = o.optString("subUuid", "");
                it.on = getOverrideBool("plug_" + it.num, o.optBoolean("on", false));
                it.watts = o.optDouble("watts", 0.0);
                it.mode = o.optString("mode", "auto");
                list.add(it);
            }
        }
        cachedOutlets = list;
        return list;
    }

    public static boolean canControlAppliance(String domain, String state) {
        if ("unavailable".equals(state) || "unknown".equals(state) || state == null || state.isEmpty()) return false;
        if ("vacuum".equals(domain)) return true;
        return ("on".equals(state) || "off".equals(state)) && ("switch".equals(domain)
                || "fan".equals(domain) || "humidifier".equals(domain) || "light".equals(domain));
    }

    public static String applianceState(String domain, String state, String unit) {
        String label = localizeHaState(state);
        if ("sensor".equals(domain) && !unit.isEmpty() && state.matches("-?[0-9]+([.][0-9]+)?")) {
            return state + " " + unit;
        }
        if ("climate".equals(domain) || "water_heater".equals(domain)) {
            if ("heat".equals(state)) return "난방";
            if ("cool".equals(state)) return "냉방";
            if ("dry".equals(state)) return "제습";
            if ("auto".equals(state)) return "자동";
            if ("fan_only".equals(state)) return "송풍";
            if ("eco".equals(state)) return "절약";
        }
        if ("finished".equals(state) || "complete".equals(state) || "completed".equals(state)) return "완료";
        if ("washing".equals(state)) return "세탁 중";
        if ("rinsing".equals(state)) return "헹굼 중";
        if ("spinning".equals(state)) return "탈수 중";
        if ("mowing".equals(state)) return "잔디 깎는 중";
        if ("error".equals(state)) return "오류";
        return label;
    }

    public List<HaApplianceItem> buildHaAppliances() {
        if (cachedAppliances != null) return cachedAppliances;
        List<HaApplianceItem> list = new ArrayList<>();
        JSONArray arr = optArr(customObj(), "haAppliances");
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String eid = o.optString("entityId", "").trim();
                int dot = eid.indexOf('.');
                if (dot <= 0) continue;
                HaApplianceItem it = new HaApplianceItem();
                it.entityId = eid;
                it.domain = eid.substring(0, dot);
                String fname = haAttrStr(eid, "friendly_name", eid);
                it.name = o.optString("name", "").isEmpty() ? fname : o.optString("name", fname);
                it.state = haState(eid, "unavailable");
                it.active = getOverrideBool("ha_app_" + eid, isEntityActive(it.state));
                it.controllable = canControlAppliance(it.domain, it.state);
                it.displayState = applianceState(it.domain, it.state, haAttrStr(eid, "unit_of_measurement", ""));
                it.deviceClass = haAttrStr(eid, "device_class", "");
                it.batteryLevel = (int) Math.round(haAttrDouble(eid, "battery_level", -1.0));
                list.add(it);
            }
        }
        cachedAppliances = list;
        return list;
    }

    public List<HaDoorSensorItem> buildHaDoorSensors() {
        if (cachedHaDoors != null) return cachedHaDoors;
        List<HaDoorSensorItem> list = new ArrayList<>();
        JSONArray arr = optArr(customObj(), "haDoorSensors");
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String eid = o.optString("entityId", "").trim();
                if (eid.isEmpty()) continue;
                HaDoorSensorItem it = new HaDoorSensorItem();
                it.entityId = eid;
                String fname = haAttrStr(eid, "friendly_name", eid);
                it.name = o.optString("name", "").isEmpty() ? fname : o.optString("name", fname);
                it.open = "on".equals(haState(eid, "off"));
                list.add(it);
            }
        }
        cachedHaDoors = list;
        return list;
    }

    public DoorAlertInfo getDoorAlertInfo() {
        if (cachedDoors != null) return cachedDoors;
        DoorAlertInfo d = new DoorAlertInfo();
        JSONArray zones = optArr(pamObj(), "securityZones");
        if (zones != null) {
            for (int i = 0; i < zones.length(); i++) {
                JSONObject z = zones.optJSONObject(i);
                if (z != null && !z.optBoolean("hidden", false) && z.optBoolean("detected", false)) {
                    d.anySecurity = true;
                    if (d.firstOpenDoorName.isEmpty()) d.firstOpenDoorName = z.optString("name", "방범구역");
                }
            }
        }
        List<HaDoorSensorItem> haDoors = buildHaDoorSensors();
        for (int i = 0; i < haDoors.size(); i++) {
            if (haDoors.get(i).open) {
                d.anyHaDoorOpen = true;
                if (d.firstOpenDoorName.isEmpty()) d.firstOpenDoorName = haDoors.get(i).name;
            }
        }
        JSONObject entry = entryObj();
        d.lobbyCalling = entry != null && entry.optBoolean("lobbyCalling", false);
        cachedDoors = d;
        return d;
    }

    public double getWholePowerW() {
        String eid = customEntityKey("powerSensorEntity");
        if (isHaOnline() && !eid.isEmpty()) {
            String s = haState(eid, "");
            try {
                if (!s.isEmpty() && !"unavailable".equals(s) && !"unknown".equals(s)) {
                    return Math.round(Double.parseDouble(s) * 10.0) / 10.0;
                }
            } catch (Exception ignored) {}
        }
        JSONObject pam = pamObj();
        return pam != null ? pam.optDouble("totalPowerW", 0.0) : 0.0;
    }

    // ---------- MRU 8-slot Light Engine ----------

    private long nextMruTimestamp() {
        long now = System.currentTimeMillis();
        homeMruTick = (now > homeMruTick) ? now : (homeMruTick + 1L);
        return homeMruTick;
    }

    private void saveLightMruState() {
        try {
            JSONArray sArr = new JSONArray();
            for (String s : homeLightSlots) sArr.put(s);
            JSONObject mObj = new JSONObject();
            for (Map.Entry<String, Long> e : lightMru.entrySet()) mObj.put(e.getKey(), e.getValue().longValue());
            prefs.edit().putString(KEY_SLOTS, sArr.toString()).putString(KEY_MRU, mObj.toString()).apply();
        } catch (Exception ignored) {}
    }

    private void ensureHomeLightSlots(List<LightItem> allLights) {
        if (allLights == null || allLights.isEmpty()) return;
        Map<String, LightItem> byKey = new HashMap<>();
        for (LightItem l : allLights) byKey.put(l.key, l);
        List<String> valid = new ArrayList<>();
        Set<String> used = new HashSet<>();
        for (String k : homeLightSlots) {
            if (byKey.containsKey(k) && !used.contains(k) && valid.size() < 8) {
                valid.add(k);
                used.add(k);
            }
        }
        boolean needFill = valid.size() < Math.min(8, allLights.size());
        if (needFill) {
            for (LightItem l : allLights) {
                if (valid.size() >= 8) break;
                if (l.on && !used.contains(l.key)) { valid.add(l.key); used.add(l.key); }
            }
            for (LightItem l : allLights) {
                if (valid.size() >= 8) break;
                if (!used.contains(l.key)) { valid.add(l.key); used.add(l.key); }
            }
            long base = System.currentTimeMillis();
            for (int m = 0; m < valid.size(); m++) {
                String k = valid.get(m);
                if (!lightMru.containsKey(k)) lightMru.put(k, base - m * 1000L);
            }
        }
        boolean changed = !valid.equals(homeLightSlots);
        homeLightSlots.clear();
        homeLightSlots.addAll(valid);
        if (changed || needFill) saveLightMruState();
    }

    public boolean recordLightActivity(String key, boolean allowSlotEviction, List<LightItem> allLights) {
        if (key == null || allLights == null || allLights.isEmpty()) return false;
        ensureHomeLightSlots(allLights);
        lightMru.put(key, nextMruTimestamp());
        if (homeLightSlots.contains(key)) { saveLightMruState(); return false; }
        if (!allowSlotEviction || homeLightSlots.size() < 8) {
            if (homeLightSlots.size() < 8) homeLightSlots.add(key);
            saveLightMruState();
            return true;
        }
        Map<String, LightItem> byKey = new HashMap<>();
        for (LightItem l : allLights) byKey.put(l.key, l);
        int victimIdx = -1;
        long oldestOffTs = Long.MAX_VALUE;
        for (int s = 0; s < homeLightSlots.size(); s++) {
            String k = homeLightSlots.get(s);
            LightItem item = byKey.get(k);
            long ts = lightMru.containsKey(k) ? lightMru.get(k) : 0L;
            if (item != null && !item.on && ts < oldestOffTs) { oldestOffTs = ts; victimIdx = s; }
        }
        if (victimIdx == -1) {
            long oldestAnyTs = Long.MAX_VALUE;
            for (int j = 0; j < homeLightSlots.size(); j++) {
                String k = homeLightSlots.get(j);
                long tsAny = lightMru.containsKey(k) ? lightMru.get(k) : 0L;
                if (tsAny < oldestAnyTs) { oldestAnyTs = tsAny; victimIdx = j; }
            }
        }
        if (victimIdx != -1) homeLightSlots.set(victimIdx, key);
        saveLightMruState();
        cachedQuickLights = null;
        return true;
    }

    public void flushPendingHomePromotions() {
        if (pendingHomePromotions.isEmpty()) return;
        List<LightItem> allLights = buildAllLightItems();
        List<String> copy = new ArrayList<>(pendingHomePromotions);
        pendingHomePromotions.clear();
        for (String k : copy) recordLightActivity(k, true, allLights);
        cachedQuickLights = null;
    }

    private void detectExternalLightChanges(List<LightItem> allLights) {
        if (allLights == null || allLights.isEmpty()) return;
        ensureHomeLightSlots(allLights);
        if (prevLightOnMap == null) {
            prevLightOnMap = new HashMap<>();
            for (LightItem l : allLights) prevLightOnMap.put(l.key, l.on);
            return;
        }
        boolean modified = false;
        for (LightItem item : allLights) {
            boolean wasOn = Boolean.TRUE.equals(prevLightOnMap.get(item.key));
            if (wasOn != item.on) {
                prevLightOnMap.put(item.key, item.on);
                if (homeLightSlots.contains(item.key)) { lightMru.put(item.key, nextMruTimestamp()); modified = true; }
                else if (item.on) {
                    if ("home".equals(activeTab) && !standbyActive) {
                        if (!pendingHomePromotions.contains(item.key)) pendingHomePromotions.add(item.key);
                    } else { recordLightActivity(item.key, true, allLights); }
                }
            }
        }
        if (modified) saveLightMruState();
    }

    public List<LightItem> getOrderedHomeQuickLights(List<LightItem> allLights) {
        if (cachedQuickLights != null) return cachedQuickLights;
        ensureHomeLightSlots(allLights);
        Map<String, LightItem> byKey = new HashMap<>();
        for (LightItem l : allLights) byKey.put(l.key, l);
        List<LightItem> out = new ArrayList<>(8);
        for (String k : homeLightSlots) {
            LightItem it = byKey.get(k);
            if (it != null) out.add(it);
        }
        cachedQuickLights = out;
        return out;
    }

    public String getSleepModePref() {
        JSONObject conn = connObj();
        String m = conn != null ? conn.optString("sleepMode", "dim_clock") : "dim_clock";
        return ("screen_off".equals(m) || "off".equals(m)) ? m : "dim_clock";
    }

    public static boolean isSleepHours() {
        int h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        return (h >= 23 || h < 6);
    }

    public boolean isCallActive() {
        JSONObject entry = entryObj();
        return entry != null && (entry.optBoolean("lobbyCalling", false) || entry.optBoolean("doorCalling", false));
    }

    public JSONObject activeEventAlert() {
        if (snapshot == null || isCallActive()) return null;
        return optObj(snapshot, "activeAlert");
    }

    public boolean isPersonHome() {
        String pe = customEntityKey("personEntity");
        if (pe.isEmpty()) {
            JSONObject conn = connObj();
            pe = conn != null ? conn.optString("personEntity", "") : "";
        }
        if (pe.isEmpty() || !isHaOnline()) return true;
        return "home".equals(haState(pe, "home"));
    }

    // ---------- Dirty-Check Signatures ----------

    private static long mix(long h, long v) {
        h ^= v + 0x9e3779b97f4a7c15L + (h << 6) + (h >>> 2);
        h ^= (h >>> 30);
        h *= 0xbf58476d1ce4e5b9L;
        h ^= (h >>> 27);
        h *= 0x94d049bb133111ebL;
        return h ^ (h >>> 31);
    }

    private static long mixStr(long h, String s) {
        if (s == null) return mix(h, -1L);
        h = mix(h, s.length());
        for (int i = 0; i < s.length(); i++) h = mix(h, s.charAt(i));
        return h;
    }

    public long computeTopBarSig(int minuteKey) {
        long h = 0x517cc1b727220a95L;
        h = mix(h, minuteKey);
        h = mixStr(h, effTheme);
        h = mixStr(h, themeMode);
        h = mixStr(h, getActiveThemePackId());
        h = mixStr(h, activeTab);
        h = mix(h, isPersonHome() ? 1L : 0L);
        h = mix(h, isUpdateAvailable() ? 1L : 0L);
        List<String> vis = getVisibleTabs();
        h = mix(h, vis.size());
        for (int i = 0; i < vis.size(); i++) h = mixStr(h, vis.get(i));
        List<LightItem> lights = buildAllLightItems();
        boolean anyLight = false;
        for (int i = 0; i < lights.size(); i++) if (lights.get(i).on) { anyLight = true; break; }
        h = mix(h, anyLight ? 1L : 0L);
        DoorAlertInfo doors = getDoorAlertInfo();
        h = mix(h, (doors.anySecurity ? 1L : 0L) | (doors.anyHaDoorOpen ? 2L : 0L));
        JSONObject conn = connObj();
        h = mix(h, conn != null && conn.optBoolean("pam", false) ? 1L : 0L);
        h = mix(h, isStandaloneMode() ? 2L : 0L);
        h = mix(h, isHaOnline() ? 4L : 0L);
        return h;
    }

    public long computeHomeLightsSig() {
        long h = 0x9e3779b97f4a7c15L;
        h = mixStr(h, effTheme);
        h = mixStr(h, getActiveThemePackId());
        List<LightItem> allLights = buildAllLightItems();
        h = mix(h, allLights.size());
        for (int i = 0; i < allLights.size(); i++) if (allLights.get(i).on) h = mix(h, i + 1);
        List<LightItem> quick = getOrderedHomeQuickLights(allLights);
        for (int i = 0; i < quick.size() && i < 8; i++) {
            LightItem q = quick.get(i);
            h = mixStr(h, q.key);
            h = mixStr(h, q.name);
            h = mix(h, q.on ? 1L : 0L);
            h = mix(h, q.level);
        }
        h = mix(h, getMainSwitchOn() ? 1L : 0L);
        h = mix(h, hasMainSwitch() ? 2L : 0L);
        return h;
    }

    public long computeStandbyOverlaySig(int minuteKey) {
        long h = 0x6a09e667f3bcc909L;
        h = mixStr(h, effTheme);
        h = mixStr(h, getActiveThemePackId());
        h = mix(h, sleepActive ? 1L : 0L);
        h = mix(h, standbyActive ? 1L : 0L);
        h = mix(h, minuteKey);
        if (hasActiveToast()) { h = mixStr(h, toastMsg); h = mix(h, toastWarn ? 1L : 0L); }
        if (sleepActive) return mixStr(h, getSleepModePref());
        WeatherSummary ws = getWeatherSummary();
        h = mixStr(h, ws.label);
        WeatherFx fx = resolveWeatherFx(effTheme);
        h = mix(h, fx.cloudPct);
        h = mixStr(h, fx.bearingKo);
        JSONObject evAlert = activeEventAlert();
        return mix(h, evAlert != null ? evAlert.optLong("id", 0L) : -1L);
    }

    public long computeTabSig(String tab, int minuteKey) {
        long h = 0x243f6a8885a308d3L;
        h = mixStr(h, tab);
        h = mixStr(h, effTheme);
        h = mixStr(h, getActiveThemePackId());
        h = mix(h, minuteKey);
        h = mix(h, snapshot != null ? snapshot.hashCode() : 0L);
        h = mix(h, getMainSwitchOn() ? 1L : 0L);
        h = mix(h, pendingOverrides.hashCode());
        if ("entry".equals(tab)) h = mix(h, visitorPage);
        if ("energy".equals(tab)) h = mix(h, appliancePage);
        return h;
    }
}
