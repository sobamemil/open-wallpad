package com.sobamemil.wallpad;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Runtime-editable configuration backed by SharedPreferences overriding optional assets/config.json.
 * Zero hardcoded personal credentials, IPs, or entity IDs.
 */
public class Config {
    private static final String TAG = "WallpadConfig";
    private static final String PREFS_NAME = "wallpad_prefs";

    private static final String KEY_LOBBY_AUTO_OPEN_MODE = "lobby_auto_open_mode";
    private static final String KEY_STANDBY_TIMEOUT_SEC = "standby_timeout_sec";
    private static final String KEY_VOICE_ALERT_ENABLED = "voice_alert_enabled";
    private static final String KEY_VOICE_QUIET_NIGHT = "voice_quiet_night";
    private static final String KEY_VOICE_PROFILE = "voice_profile";
    private static final String KEY_DAY_BRIGHTNESS_PCT = "day_brightness_pct";
    private static final String KEY_NIGHT_BRIGHTNESS_PCT = "night_brightness_pct";
    private static final String KEY_SLEEP_MODE = "sleep_mode";

    private static final String KEY_HA_ENABLED = "cfg_ha_enabled";
    private static final String KEY_HA_URL = "cfg_ha_url";
    private static final String KEY_HA_TOKEN = "cfg_ha_token";
    private static final String KEY_MQTT_ENABLED = "cfg_mqtt_enabled";
    private static final String KEY_MQTT_HOST = "cfg_mqtt_host";
    private static final String KEY_MQTT_PORT = "cfg_mqtt_port";
    private static final String KEY_MQTT_USER = "cfg_mqtt_user";
    private static final String KEY_MQTT_PASS = "cfg_mqtt_pass";
    private static final String KEY_DONG = "cfg_dong";
    private static final String KEY_HO = "cfg_ho";
    private static final String KEY_APT_SERVER = "cfg_apt_server";
    private static final String KEY_ELEVATOR_PORT = "cfg_elevator_port";
    private static final String KEY_PERSON_ENTITY = "cfg_person_entity";
    private static final String KEY_APT_CCTV_TOKEN = "cfg_apt_cctv_token";
    private static final String KEY_LOBBY_SOAP_USER = "cfg_lobby_soap_user";
    private static final String KEY_LOBBY_SOAP_PASS = "cfg_lobby_soap_pass";
    private static final String KEY_LOBBY_HOSTS = "cfg_lobby_hosts";
    private static final String KEY_LOBBY_CERT_PINS_JSON = "lobby_cert_pins_json";
    private static final String KEY_ASSET_DEFAULTS_MIGRATED = "asset_defaults_migrated_v1";
    private static final String KEY_WEATHER_CITY = "cfg_weather_city";
    private static final String KEY_WEATHER_LAT = "cfg_weather_lat";
    private static final String KEY_WEATHER_LON = "cfg_weather_lon";
    private static final String KEY_WEATHER_CUSTOM = "cfg_weather_custom";
    private static final String KEY_WEATHER_AUTO = "cfg_weather_auto";
    private static final String KEY_WEATHER_RESOLVED_LAT = "cfg_weather_resolved_lat";
    private static final String KEY_WEATHER_RESOLVED_LON = "cfg_weather_resolved_lon";
    private static final String KEY_WEATHER_RESOLVED_LABEL = "cfg_weather_resolved_label";
    private static final String KEY_WEATHER_RESOLVED_AT = "cfg_weather_resolved_at";
    private static final String KEY_GITHUB_REPO = "cfg_github_repo";
    private static final String KEY_AUTO_UPDATE = "cfg_auto_update";
    private static final String KEY_CRASH_REPORT_ENDPOINT = "cfg_crash_report_endpoint";
    private static final String KEY_REMOTE_DOOR_UNLOCK_ENABLED = "cfg_remote_door_unlock_enabled";
    private static final String KEY_SETUP_PIN = "cfg_setup_pin";
    private static final String KEY_THEME_PACK = "cfg_theme_pack";
    private static final String KEY_CUSTOMIZATION_JSON = "cfg_customization_json";
    public static final boolean FEATURE_THEME_PACKS = false;
    public static final String DEFAULT_THEME_PACK = "ligne_claire";
    public static final String DEFAULT_GITHUB_REPO = "sobamemil/open-wallpad";
    public static final String DEFAULT_CRASH_REPORT_ENDPOINT =
            "https://5186809d0d298b276936b70668908b11@o4512666579304448.ingest.us.sentry.io/4512666585989120";

    public interface ReloadListener {
        void onConfigReloaded();
    }

    public volatile String mqttHost = "";
    public volatile int mqttPort = 1883;
    public volatile String mqttUser = "";
    public volatile String mqttPass = "";
    public volatile String haUrl = "";
    public volatile String haToken = "";
    public volatile String dong = "";
    public volatile String ho = "";
    public volatile String aptServer = "";
    public volatile int elevatorPort = 0;
    public volatile String personEntity = "";
    public volatile String aptCctvToken = "";
    public volatile String lobbySoapUser = "";
    public volatile String lobbySoapPass = "";
    public volatile List<String> lobbyHosts = Collections.emptyList();

    private final Map<String, String> lobbyCertPins = new HashMap<String, String>();

    private volatile boolean haEnabled = false;
    private volatile boolean mqttEnabled = false;
    private volatile String weatherCity = "seoul";
    private volatile double weatherLat = 37.5665;
    private volatile double weatherLon = 126.9780;
    private volatile boolean useCustomWeatherCoords = false;
    private volatile boolean weatherAutoLocation = true;
    private volatile double resolvedWeatherLat = Double.NaN;
    private volatile double resolvedWeatherLon = Double.NaN;
    private volatile String resolvedWeatherLabel = "";
    private volatile long resolvedWeatherAtMs = 0L;
    private volatile String githubRepo = DEFAULT_GITHUB_REPO;
    private volatile boolean autoUpdateEnabled = false;
    private volatile String crashReportEndpoint = DEFAULT_CRASH_REPORT_ENDPOINT;
    private volatile boolean remoteDoorUnlockEnabled = false;
    private volatile DeviceCustomization customization = DeviceCustomization.empty();

    private final SharedPreferences prefs;
    private final JSONObject assetDefaults;
    private final List<ReloadListener> reloadListeners = Collections.synchronizedList(new ArrayList<ReloadListener>());
    private final SecureRandom rng = new SecureRandom();

    public Config(Context context) {
        this.prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        this.assetDefaults = loadAssetConfig(context);
        reloadFromPrefs();
        ensureSetupPin();
    }

    private JSONObject loadAssetConfig(Context context) {
        InputStream is = null;
        try {
            is = context.getAssets().open("config.json");
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = is.read(buf)) > 0) {
                baos.write(buf, 0, n);
            }
            String text = baos.toString("UTF-8").trim();
            if (text.isEmpty()) return new JSONObject();
            return new JSONObject(text);
        } catch (Exception e) {
            Log.i(TAG, "No bundled assets/config.json; using Standalone defaults");
            return new JSONObject();
        } finally {
            if (is != null) {
                try { is.close(); } catch (Exception ignored) {}
            }
        }
    }

    public synchronized void reloadFromPrefs() {
        String aHaUrl = assetDefaults.optString("haUrl", "").trim();
        String aHaToken = assetDefaults.optString("haToken", "").trim();
        boolean defaultHaEnabled = assetDefaults.has("haEnabled")
                ? assetDefaults.optBoolean("haEnabled", false)
                : (!aHaUrl.isEmpty() && !aHaToken.isEmpty());

        this.haUrl = prefStr(KEY_HA_URL, aHaUrl).trim();
        this.haToken = prefStr(KEY_HA_TOKEN, aHaToken).trim();
        this.haEnabled = prefs.contains(KEY_HA_ENABLED)
                ? prefs.getBoolean(KEY_HA_ENABLED, defaultHaEnabled)
                : defaultHaEnabled;

        String aMqttHost = assetDefaults.optString("mqttHost", "").trim();
        boolean defaultMqttEnabled = assetDefaults.has("mqttEnabled")
                ? assetDefaults.optBoolean("mqttEnabled", false)
                : !aMqttHost.isEmpty();

        this.mqttHost = prefStr(KEY_MQTT_HOST, aMqttHost).trim();
        this.mqttPort = clampPort(prefs.contains(KEY_MQTT_PORT)
                ? prefs.getInt(KEY_MQTT_PORT, assetDefaults.optInt("mqttPort", 1883))
                : assetDefaults.optInt("mqttPort", 1883), 1883);
        this.mqttUser = prefStr(KEY_MQTT_USER, assetDefaults.optString("mqttUser", "")).trim();
        this.mqttPass = prefStr(KEY_MQTT_PASS, assetDefaults.optString("mqttPass", ""));
        this.mqttEnabled = prefs.contains(KEY_MQTT_ENABLED)
                ? prefs.getBoolean(KEY_MQTT_ENABLED, defaultMqttEnabled)
                : defaultMqttEnabled;

        this.dong = prefStr(KEY_DONG, assetDefaults.optString("dong", "")).trim();
        this.ho = prefStr(KEY_HO, assetDefaults.optString("ho", "")).trim();
        this.aptServer = prefStr(KEY_APT_SERVER, assetDefaults.optString("aptServer", "")).trim();
        this.elevatorPort = clampOptionalPort(prefs.contains(KEY_ELEVATOR_PORT)
                ? prefs.getInt(KEY_ELEVATOR_PORT, assetDefaults.optInt("elevatorPort", 0))
                : assetDefaults.optInt("elevatorPort", 0));
        this.aptCctvToken = prefStr(KEY_APT_CCTV_TOKEN, assetDefaults.optString("aptCctvToken", "")).trim();
        this.lobbySoapUser = prefStr(KEY_LOBBY_SOAP_USER, assetDefaults.optString("lobbySoapUser", "")).trim();
        this.lobbySoapPass = prefStr(KEY_LOBBY_SOAP_PASS, assetDefaults.optString("lobbySoapPass", ""));
        if (prefs.contains(KEY_LOBBY_HOSTS)) {
            this.lobbyHosts = parseLobbyHosts(prefs.getString(KEY_LOBBY_HOSTS, ""));
        } else {
            this.lobbyHosts = parseLobbyHosts(assetDefaults.opt("lobbyHosts"));
        }
        loadLobbyCertPinsLocked();

        String assetCity = assetDefaults.optString("weatherCity", "seoul").trim();
        this.weatherCity = OpenMeteoWeatherClient.findCityPreset(prefStr(KEY_WEATHER_CITY, assetCity)).key;
        OpenMeteoWeatherClient.CityPreset preset = OpenMeteoWeatherClient.findCityPreset(this.weatherCity);
        this.useCustomWeatherCoords = prefs.getBoolean(KEY_WEATHER_CUSTOM, false);
        this.weatherAutoLocation = prefs.contains(KEY_WEATHER_AUTO)
                ? prefs.getBoolean(KEY_WEATHER_AUTO, true)
                : assetDefaults.optBoolean("weatherAutoLocation", true);
        double defaultLat = assetDefaults.optDouble("weatherLat", preset.lat);
        double defaultLon = assetDefaults.optDouble("weatherLon", preset.lon);
        this.weatherLat = parseDoubleSafe(prefStr(KEY_WEATHER_LAT, String.valueOf(defaultLat)), preset.lat);
        this.weatherLon = parseDoubleSafe(prefStr(KEY_WEATHER_LON, String.valueOf(defaultLon)), preset.lon);
        this.resolvedWeatherLat = parseDoubleSafe(prefs.getString(KEY_WEATHER_RESOLVED_LAT, ""), Double.NaN);
        this.resolvedWeatherLon = parseDoubleSafe(prefs.getString(KEY_WEATHER_RESOLVED_LON, ""), Double.NaN);
        this.resolvedWeatherLabel = prefs.getString(KEY_WEATHER_RESOLVED_LABEL, "");
        this.resolvedWeatherAtMs = prefs.getLong(KEY_WEATHER_RESOLVED_AT, 0L);

        this.githubRepo = resolveGithubRepo(
                prefs.contains(KEY_GITHUB_REPO),
                prefs.getString(KEY_GITHUB_REPO, ""),
                assetDefaults.optString("githubRepo", ""));
        this.autoUpdateEnabled = prefs.contains(KEY_AUTO_UPDATE)
                ? prefs.getBoolean(KEY_AUTO_UPDATE, false)
                : assetDefaults.optBoolean("autoUpdateEnabled", false);
        this.crashReportEndpoint = resolveCrashReportEndpoint(
                prefs.contains(KEY_CRASH_REPORT_ENDPOINT),
                prefs.getString(KEY_CRASH_REPORT_ENDPOINT, ""),
                assetDefaults.optString("crashReportEndpoint", ""));
        this.remoteDoorUnlockEnabled = prefs.contains(KEY_REMOTE_DOOR_UNLOCK_ENABLED)
                ? prefs.getBoolean(KEY_REMOTE_DOOR_UNLOCK_ENABLED, false)
                : assetDefaults.optBoolean("remoteDoorUnlockEnabled", false);

        String custRaw = prefs.getString(KEY_CUSTOMIZATION_JSON, "");
        DeviceCustomization dc = mergeCustomizationWithAssets(custRaw);
        String legacyPerson = prefStr(KEY_PERSON_ENTITY, assetDefaults.optString("personEntity", "")).trim();
        if (dc.personEntity.isEmpty() && !legacyPerson.isEmpty()) {
            dc.personEntity = legacyPerson.toLowerCase(Locale.US);
        }
        this.customization = dc;
        this.personEntity = !dc.personEntity.isEmpty() ? dc.personEntity : legacyPerson;
        migrateAssetDefaultsToPrefsIfNeeded();
    }

    private void migrateAssetDefaultsToPrefsIfNeeded() {
        if (assetDefaults == null || assetDefaults.length() == 0) return;
        if (prefs.getBoolean(KEY_ASSET_DEFAULTS_MIGRATED, false)) return;
        SharedPreferences.Editor ed = prefs.edit();
        if (!prefs.contains(KEY_HA_URL) && !this.haUrl.isEmpty()) ed.putString(KEY_HA_URL, this.haUrl);
        if (!prefs.contains(KEY_HA_TOKEN) && !this.haToken.isEmpty()) ed.putString(KEY_HA_TOKEN, this.haToken);
        if (!prefs.contains(KEY_HA_ENABLED) && !this.haUrl.isEmpty() && !this.haToken.isEmpty()) ed.putBoolean(KEY_HA_ENABLED, this.haEnabled);
        if (!prefs.contains(KEY_MQTT_HOST) && !this.mqttHost.isEmpty()) ed.putString(KEY_MQTT_HOST, this.mqttHost);
        if (!prefs.contains(KEY_MQTT_PORT) && assetDefaults.has("mqttPort")) ed.putInt(KEY_MQTT_PORT, this.mqttPort);
        if (!prefs.contains(KEY_MQTT_USER) && !this.mqttUser.isEmpty()) ed.putString(KEY_MQTT_USER, this.mqttUser);
        if (!prefs.contains(KEY_MQTT_PASS) && !this.mqttPass.isEmpty()) ed.putString(KEY_MQTT_PASS, this.mqttPass);
        if (!prefs.contains(KEY_MQTT_ENABLED) && !this.mqttHost.isEmpty()) ed.putBoolean(KEY_MQTT_ENABLED, this.mqttEnabled);
        if (!prefs.contains(KEY_DONG) && !this.dong.isEmpty()) ed.putString(KEY_DONG, this.dong);
        if (!prefs.contains(KEY_HO) && !this.ho.isEmpty()) ed.putString(KEY_HO, this.ho);
        if (!prefs.contains(KEY_APT_SERVER) && !this.aptServer.isEmpty()) ed.putString(KEY_APT_SERVER, this.aptServer);
        if (!prefs.contains(KEY_ELEVATOR_PORT) && this.elevatorPort > 0) ed.putInt(KEY_ELEVATOR_PORT, this.elevatorPort);
        if (!prefs.contains(KEY_APT_CCTV_TOKEN) && !this.aptCctvToken.isEmpty()) ed.putString(KEY_APT_CCTV_TOKEN, this.aptCctvToken);
        if (!prefs.contains(KEY_LOBBY_SOAP_USER) && !this.lobbySoapUser.isEmpty()) ed.putString(KEY_LOBBY_SOAP_USER, this.lobbySoapUser);
        if (!prefs.contains(KEY_LOBBY_SOAP_PASS) && !this.lobbySoapPass.isEmpty()) ed.putString(KEY_LOBBY_SOAP_PASS, this.lobbySoapPass);
        if (!prefs.contains(KEY_LOBBY_HOSTS) && !this.lobbyHosts.isEmpty()) ed.putString(KEY_LOBBY_HOSTS, formatLobbyHostsCsv(this.lobbyHosts));
        if (!prefs.contains(KEY_PERSON_ENTITY) && !this.personEntity.isEmpty()) ed.putString(KEY_PERSON_ENTITY, this.personEntity);
        if (!prefs.contains(KEY_CUSTOMIZATION_JSON) && assetDefaults.optJSONObject("customization") != null) {
            ed.putString(KEY_CUSTOMIZATION_JSON, this.customization.toJsonString());
        }
        ed.putBoolean(KEY_ASSET_DEFAULTS_MIGRATED, true);
        ed.apply();
    }

    private DeviceCustomization mergeCustomizationWithAssets(String savedRaw) {
        JSONObject merged = new JSONObject();
        JSONObject assetCust = assetDefaults.optJSONObject("customization");
        if (assetCust != null) {
            copyJsonKeys(assetCust, merged);
        }
        if (savedRaw != null && !savedRaw.trim().isEmpty()) {
            try {
                JSONObject saved = new JSONObject(savedRaw);
                JSONArray keys = saved.names();
                if (keys != null) {
                    for (int i = 0; i < keys.length(); i++) {
                        String k = keys.optString(i, "");
                        if (k.isEmpty()) continue;
                        Object val = saved.opt(k);
                        if ("deviceOverrides".equals(k) && assetCust != null) {
                            JSONObject ovMerged = new JSONObject();
                            JSONObject baseOv = assetCust.optJSONObject("deviceOverrides");
                            if (baseOv != null) copyJsonKeys(baseOv, ovMerged);
                            if (val instanceof JSONObject) copyJsonKeys((JSONObject) val, ovMerged);
                            try { merged.put(k, ovMerged); } catch (Exception ignored) {}
                        } else if (val != null) {
                            try { merged.put(k, val); } catch (Exception ignored) {}
                        }
                    }
                }
            } catch (Exception ignored) {}
        }
        return DeviceCustomization.fromJson(merged);
    }

    private static void copyJsonKeys(JSONObject src, JSONObject dst) {
        JSONArray names = src.names();
        if (names == null) return;
        for (int i = 0; i < names.length(); i++) {
            String k = names.optString(i, "");
            if (k.isEmpty()) continue;
            try { dst.put(k, src.opt(k)); } catch (Exception ignored) {}
        }
    }

    public void addReloadListener(ReloadListener l) {
        if (l != null && !reloadListeners.contains(l)) {
            reloadListeners.add(l);
        }
    }

    public void removeReloadListener(ReloadListener l) {
        reloadListeners.remove(l);
    }

    public void setReloadListener(ReloadListener l) {
        reloadListeners.clear();
        if (l != null) reloadListeners.add(l);
    }

    private void notifyReloadListeners() {
        List<ReloadListener> snapshot;
        synchronized (reloadListeners) {
            snapshot = new ArrayList<>(reloadListeners);
        }
        for (int i = 0; i < snapshot.size(); i++) {
            try {
                snapshot.get(i).onConfigReloaded();
            } catch (Exception e) {
                Log.w(TAG, "ReloadListener error", e);
            }
        }
    }

    public boolean isHaEnabled() {
        return haEnabled;
    }

    public void setHaEnabled(boolean enabled) {
        this.haEnabled = enabled;
        prefs.edit().putBoolean(KEY_HA_ENABLED, enabled).apply();
        notifyReloadListeners();
    }

    public boolean isHaConfigured() {
        return haEnabled
                && !haUrl.isEmpty()
                && !haToken.isEmpty()
                && NetworkGuard.isAllowedUrl(haUrl);
    }

    public boolean isMqttEnabled() {
        return mqttEnabled;
    }

    public void setMqttEnabled(boolean enabled) {
        this.mqttEnabled = enabled;
        prefs.edit().putBoolean(KEY_MQTT_ENABLED, enabled).apply();
        notifyReloadListeners();
    }

    public boolean isMqttConfigured() {
        return mqttEnabled
                && !mqttHost.isEmpty()
                && NetworkGuard.isAllowedMqttConfigHost(mqttHost)
                && mqttPort >= 1
                && mqttPort <= 65535;
    }

    public boolean isElevatorConfigured() {
        return !aptServer.isEmpty()
                && NetworkGuard.isPrivateLanHost(aptServer)
                && elevatorPort >= 1 && elevatorPort <= 65535
                && !dong.isEmpty() && !ho.isEmpty();
    }

    public boolean isStandaloneMode() {
        return !isHaConfigured();
    }

    public String getConfigMode() {
        return isHaConfigured() ? "ha" : "standalone";
    }

    public String getWeatherCity() {
        return weatherCity;
    }

    public void setWeatherCity(String cityKey) {
        OpenMeteoWeatherClient.CityPreset preset = OpenMeteoWeatherClient.findCityPreset(cityKey);
        this.weatherCity = preset.key;
        this.weatherLat = preset.lat;
        this.weatherLon = preset.lon;
        this.useCustomWeatherCoords = false;
        prefs.edit()
                .putString(KEY_WEATHER_CITY, preset.key)
                .putString(KEY_WEATHER_LAT, String.valueOf(preset.lat))
                .putString(KEY_WEATHER_LON, String.valueOf(preset.lon))
                .putBoolean(KEY_WEATHER_CUSTOM, false)
                .apply();
        notifyReloadListeners();
    }

    public double getWeatherLat() {
        if (weatherAutoLocation && !Double.isNaN(resolvedWeatherLat)) return resolvedWeatherLat;
        return weatherLat;
    }

    public double getWeatherLon() {
        if (weatherAutoLocation && !Double.isNaN(resolvedWeatherLon)) return resolvedWeatherLon;
        return weatherLon;
    }

    public boolean isUseCustomWeatherCoords() {
        return !weatherAutoLocation && useCustomWeatherCoords;
    }

    public boolean isWeatherAutoLocation() {
        return weatherAutoLocation;
    }

    public String getResolvedWeatherLabel() {
        return weatherAutoLocation ? resolvedWeatherLabel : "";
    }

    public boolean shouldResolveWeatherLocation(long maxAgeMs) {
        if (!weatherAutoLocation) return false;
        if (Double.isNaN(resolvedWeatherLat) || Double.isNaN(resolvedWeatherLon)) return true;
        return resolvedWeatherAtMs <= 0L || (System.currentTimeMillis() - resolvedWeatherAtMs) > maxAgeMs;
    }

    public void setResolvedWeatherLocation(double lat, double lon, String label) {
        if (Double.isNaN(lat) || Double.isNaN(lon) || lat < -90.0 || lat > 90.0 || lon < -180.0 || lon > 180.0) return;
        String cleanLabel = NetworkGuard.sanitizeText(label == null ? "" : label).trim();
        long now = System.currentTimeMillis();
        this.resolvedWeatherLat = lat;
        this.resolvedWeatherLon = lon;
        this.resolvedWeatherLabel = cleanLabel;
        this.resolvedWeatherAtMs = now;
        prefs.edit()
                .putString(KEY_WEATHER_RESOLVED_LAT, String.valueOf(lat))
                .putString(KEY_WEATHER_RESOLVED_LON, String.valueOf(lon))
                .putString(KEY_WEATHER_RESOLVED_LABEL, cleanLabel)
                .putLong(KEY_WEATHER_RESOLVED_AT, now)
                .apply();
    }

    public void setCustomWeatherCoords(double lat, double lon) {
        if (lat < -90.0 || lat > 90.0 || lon < -180.0 || lon > 180.0) return;
        this.weatherLat = lat;
        this.weatherLon = lon;
        this.useCustomWeatherCoords = true;
        prefs.edit()
                .putString(KEY_WEATHER_LAT, String.valueOf(lat))
                .putString(KEY_WEATHER_LON, String.valueOf(lon))
                .putBoolean(KEY_WEATHER_CUSTOM, true)
                .apply();
        notifyReloadListeners();
    }

    public String getGithubRepo() {
        return githubRepo;
    }

    public void setGithubRepo(String repo) {
        String clean = sanitizeGithubRepo(repo);
        this.githubRepo = clean;
        prefs.edit().putString(KEY_GITHUB_REPO, clean).apply();
        notifyReloadListeners();
    }

    public boolean isAutoUpdateEnabled() {
        return autoUpdateEnabled;
    }

    public void setAutoUpdateEnabled(boolean enabled) {
        this.autoUpdateEnabled = enabled;
        prefs.edit().putBoolean(KEY_AUTO_UPDATE, enabled).apply();
        notifyReloadListeners();
    }

    public String getCrashReportEndpoint() {
        return crashReportEndpoint;
    }

    public boolean hasCrashReportEndpoint() {
        return crashReportEndpoint != null && !crashReportEndpoint.isEmpty();
    }

    public boolean setCrashReportEndpoint(String endpoint) {
        String clean = endpoint == null ? "" : endpoint.trim();
        if (!CrashReporter.isValidCrashEndpoint(clean)) return false;
        this.crashReportEndpoint = clean;
        prefs.edit().putString(KEY_CRASH_REPORT_ENDPOINT, clean).apply();
        notifyReloadListeners();
        return true;
    }

    public boolean isRemoteDoorUnlockEnabled() {
        return remoteDoorUnlockEnabled;
    }

    public void setRemoteDoorUnlockEnabled(boolean enabled) {
        this.remoteDoorUnlockEnabled = enabled;
        prefs.edit().putBoolean(KEY_REMOTE_DOOR_UNLOCK_ENABLED, enabled).apply();
        notifyReloadListeners();
    }

    /**
     * Pure FCIS guard preventing physical-only flags from being modified via Web API.
     */
    public static boolean isWebWritableConfigKey(String key) {
        return !"remoteDoorUnlockEnabled".equals(key);
    }

    public String getSetupPin() {
        return ensureSetupPin();
    }

    public synchronized String regenerateSetupPin() {
        int val = 100000 + rng.nextInt(900000);
        String pin = String.format(Locale.US, "%06d", val);
        prefs.edit().putString(KEY_SETUP_PIN, pin).apply();
        return pin;
    }

    /**
     * Pure FCIS validator for custom 6 to 8 digit setup PINs.
     * Returns null when valid, or a Korean error message when rejected.
     */
    public static String validateCustomSetupPin(String rawPin) {
        if (rawPin == null) return "PIN은 6–8자리 숫자만 입력할 수 있습니다.";
        String pin = rawPin.trim();
        if (!pin.matches("^\\d{6,8}$")) {
            return "PIN은 6–8자리 숫자만 입력할 수 있습니다.";
        }
        boolean allSame = true;
        boolean asc = true;
        boolean desc = true;
        for (int i = 1; i < pin.length(); i++) {
            int prev = pin.charAt(i - 1) - '0';
            int cur = pin.charAt(i) - '0';
            if (cur != prev) allSame = false;
            if (cur != prev + 1) asc = false;
            if (cur != prev - 1) desc = false;
        }
        if (allSame) return "모든 숫자가 동일한 PIN은 사용할 수 없습니다.";
        if (asc || desc) return "연속된 숫자의 PIN은 사용할 수 없습니다.";
        return null;
    }

    public synchronized String setCustomSetupPin(String rawPin) {
        String err = validateCustomSetupPin(rawPin);
        if (err != null) return err;
        prefs.edit().putString(KEY_SETUP_PIN, rawPin.trim()).apply();
        return null;
    }

    public String getThemePack() {
        if (!FEATURE_THEME_PACKS) return DEFAULT_THEME_PACK;
        String raw = prefs.getString(KEY_THEME_PACK, DEFAULT_THEME_PACK);
        return (raw == null || raw.trim().isEmpty()) ? DEFAULT_THEME_PACK : raw.trim().toLowerCase(Locale.US);
    }

    public void setThemePack(String pack) {
        if (!FEATURE_THEME_PACKS) return;
        String clean = (pack == null || pack.trim().isEmpty()) ? DEFAULT_THEME_PACK : pack.trim().toLowerCase(Locale.US);
        if (!clean.matches("^[a-z0-9][a-z0-9_-]{1,31}$")) clean = DEFAULT_THEME_PACK;
        prefs.edit().putString(KEY_THEME_PACK, clean).apply();
    }

    /**
     * Resets all runtime user configuration, custom overrides, and HA selections back to defaults,
     * regenerates a fresh PIN, and notifies reload listeners.
     */
    public synchronized String resetToDefaults() {
        prefs.edit().clear().apply();
        int val = 100000 + rng.nextInt(900000);
        String pin = String.format(Locale.US, "%06d", val);
        prefs.edit().putString(KEY_SETUP_PIN, pin).apply();
        reloadFromPrefs();
        notifyReloadListeners();
        return pin;
    }

    private synchronized String ensureSetupPin() {
        String pin = prefs.getString(KEY_SETUP_PIN, "");
        if (pin == null || !pin.matches("^\\d{6,8}$")) {
            return regenerateSetupPin();
        }
        return pin;
    }

    public DeviceCustomization getCustomization() {
        return customization;
    }

    public void setCustomization(DeviceCustomization dc) {
        DeviceCustomization safe = (dc != null) ? dc : DeviceCustomization.empty();
        this.customization = safe;
        if (!safe.personEntity.isEmpty()) {
            this.personEntity = safe.personEntity;
        }
        SharedPreferences.Editor ed = prefs.edit();
        ed.putString(KEY_CUSTOMIZATION_JSON, safe.toJsonString());
        if (!safe.personEntity.isEmpty()) {
            ed.putString(KEY_PERSON_ENTITY, safe.personEntity);
        }
        ed.apply();
        notifyReloadListeners();
    }

    public static String normalizeLobbyIpv4(String ip) {
        if (ip == null) return null;
        String s = ip.trim();
        if (s.isEmpty()) return null;
        for (int i = 0; i < s.length(); i++) {
            if (Character.isWhitespace(s.charAt(i))) return null;
        }
        String[] parts = s.split("\\.", -1);
        if (parts.length != 4) return null;
        int[] octets = new int[4];
        for (int i = 0; i < 4; i++) {
            String p = parts[i];
            if (p.isEmpty() || p.length() > 3) return null;
            if (p.length() > 1 && p.charAt(0) == '0') return null;
            for (int j = 0; j < p.length(); j++) {
                char ch = p.charAt(j);
                if (ch < '0' || ch > '9') return null;
            }
            try {
                octets[i] = Integer.parseInt(p);
            } catch (NumberFormatException e) {
                return null;
            }
            if (octets[i] < 0 || octets[i] > 255) return null;
        }
        String normalized = octets[0] + "." + octets[1] + "." + octets[2] + "." + octets[3];
        if (!normalized.startsWith("10.")) return null;
        if ("10.0.0.1".equals(normalized) || "10.0.0.2".equals(normalized)) return null;
        return normalized;
    }

    public static List<String> parseLobbyHosts(Object raw) {
        List<String> out = new ArrayList<String>();
        if (raw == null || raw == JSONObject.NULL) return Collections.emptyList();
        if (raw instanceof JSONArray) {
            JSONArray arr = (JSONArray) raw;
            for (int i = 0; i < arr.length(); i++) {
                String norm = normalizeLobbyIpv4(arr.optString(i, ""));
                if (norm != null && !out.contains(norm)) out.add(norm);
            }
        } else {
            String str = String.valueOf(raw);
            String[] parts = str.split(",");
            for (int i = 0; i < parts.length; i++) {
                String norm = normalizeLobbyIpv4(parts[i]);
                if (norm != null && !out.contains(norm)) out.add(norm);
            }
        }
        return Collections.unmodifiableList(out);
    }

    private static List<String> parseLobbyHostsStrict(Object raw) {
        List<String> out = new ArrayList<String>();
        if (raw == null || raw == JSONObject.NULL) return Collections.emptyList();
        if (raw instanceof JSONArray) {
            JSONArray arr = (JSONArray) raw;
            for (int i = 0; i < arr.length(); i++) {
                String item = arr.optString(i, "").trim();
                if (item.isEmpty()) continue;
                String norm = normalizeLobbyIpv4(item);
                if (norm == null) return null;
                if (!out.contains(norm)) out.add(norm);
            }
        } else {
            String str = String.valueOf(raw).trim();
            if (str.isEmpty()) return Collections.emptyList();
            String[] parts = str.split(",");
            for (int i = 0; i < parts.length; i++) {
                String item = parts[i].trim();
                if (item.isEmpty()) continue;
                String norm = normalizeLobbyIpv4(item);
                if (norm == null) return null;
                if (!out.contains(norm)) out.add(norm);
            }
        }
        return Collections.unmodifiableList(out);
    }

    public static String formatLobbyHostsCsv(List<String> hosts) {
        if (hosts == null || hosts.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < hosts.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(hosts.get(i));
        }
        return sb.toString();
    }

    public static boolean isAllowedLobbyHost(List<String> allowedHosts, String ip) {
        if (allowedHosts == null || allowedHosts.isEmpty()) return false;
        String normalized = normalizeLobbyIpv4(ip);
        return normalized != null && allowedHosts.contains(normalized);
    }

    public boolean isAllowedLobbyHost(String ip) {
        return isAllowedLobbyHost(this.lobbyHosts, ip);
    }

    private void loadLobbyCertPinsLocked() {
        lobbyCertPins.clear();
        String raw = prefs.getString(KEY_LOBBY_CERT_PINS_JSON, "");
        if (raw == null || raw.trim().isEmpty()) return;
        try {
            JSONObject obj = new JSONObject(raw);
            Iterator<String> keys = obj.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                String normIp = normalizeLobbyIpv4(k);
                String hex = obj.optString(k, "").trim().toLowerCase(Locale.US);
                if (normIp != null && hex.matches("^[0-9a-f]{64}$")) {
                    lobbyCertPins.put(normIp, hex);
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "Failed to parse lobby_cert_pins_json; clearing invalid cache");
        }
    }

    private void persistLobbyCertPinsLocked() {
        JSONObject obj = new JSONObject();
        try {
            for (Map.Entry<String, String> entry : lobbyCertPins.entrySet()) {
                obj.put(entry.getKey(), entry.getValue());
            }
        } catch (Exception ignored) {}
        prefs.edit().putString(KEY_LOBBY_CERT_PINS_JSON, obj.toString()).apply();
    }

    public synchronized String getLobbyCertPin(String lobbyIp) {
        String norm = normalizeLobbyIpv4(lobbyIp);
        if (norm == null) return "";
        String pin = lobbyCertPins.get(norm);
        return pin == null ? "" : pin;
    }

    public synchronized void setLobbyCertPin(String lobbyIp, String spkiSha256Hex) {
        String norm = normalizeLobbyIpv4(lobbyIp);
        if (norm == null || spkiSha256Hex == null) return;
        String hex = spkiSha256Hex.trim().toLowerCase(Locale.US);
        if (!hex.matches("^[0-9a-f]{64}$")) return;
        lobbyCertPins.put(norm, hex);
        persistLobbyCertPinsLocked();
    }

    public synchronized void resetLobbyCertPins() {
        lobbyCertPins.clear();
        prefs.edit().remove(KEY_LOBBY_CERT_PINS_JSON).apply();
        notifyReloadListeners();
    }

    public synchronized int getLobbyCertPinCount() {
        return lobbyCertPins.size();
    }

    public JSONObject toSafeJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("mode", getConfigMode());
            o.put("standalone", isStandaloneMode());
            o.put("haEnabled", haEnabled);
            o.put("haConfigured", isHaConfigured());
            o.put("haUrl", haUrl);
            o.put("haToken", NetworkGuard.maskSecret(haToken));
            o.put("haTokenConfigured", !haToken.isEmpty());
            o.put("mqttEnabled", mqttEnabled);
            o.put("mqttConfigured", isMqttConfigured());
            o.put("mqttHost", mqttHost);
            o.put("mqttPort", mqttPort);
            o.put("mqttUser", mqttUser);
            o.put("mqttPass", NetworkGuard.maskSecret(mqttPass));
            o.put("mqttPassConfigured", !mqttPass.isEmpty());
            o.put("weatherCity", weatherCity);
            o.put("weatherLat", weatherLat);
            o.put("weatherLon", weatherLon);
            o.put("weatherCustomCoords", useCustomWeatherCoords);
            o.put("weatherAutoLocation", weatherAutoLocation);
            o.put("weatherResolvedLabel", resolvedWeatherLabel);
            o.put("weatherResolvedLat", Double.isNaN(resolvedWeatherLat) ? 0.0 : resolvedWeatherLat);
            o.put("weatherResolvedLon", Double.isNaN(resolvedWeatherLon) ? 0.0 : resolvedWeatherLon);
            o.put("dong", dong);
            o.put("ho", ho);
            o.put("aptServer", aptServer);
            o.put("elevatorPort", elevatorPort);
            o.put("personEntity", personEntity);
            o.put("aptCctvToken", NetworkGuard.maskSecret(aptCctvToken));
            o.put("aptCctvTokenConfigured", !aptCctvToken.isEmpty());
            o.put("lobbySoapUser", lobbySoapUser);
            o.put("lobbySoapPass", NetworkGuard.maskSecret(lobbySoapPass));
            o.put("lobbySoapPassConfigured", !lobbySoapPass.isEmpty());
            JSONArray lhArr = new JSONArray();
            List<String> lhSnap = this.lobbyHosts;
            for (int i = 0; i < lhSnap.size(); i++) lhArr.put(lhSnap.get(i));
            o.put("lobbyHosts", lhArr);
            o.put("lobbyCertPinCount", getLobbyCertPinCount());
            o.put("githubRepo", githubRepo);
            o.put("autoUpdateEnabled", autoUpdateEnabled);
            o.put("crashReportEndpoint", CrashReporter.maskEndpoint(crashReportEndpoint));
            o.put("crashReportEndpointConfigured", hasCrashReportEndpoint());
            o.put("remoteDoorUnlockEnabled", remoteDoorUnlockEnabled);
            o.put("themePack", getThemePack());
            o.put("standbyTimeoutSec", getStandbyTimeoutSec());
            o.put("voiceAlertEnabled", getVoiceAlertEnabled());
            o.put("voiceQuietNight", getVoiceQuietNight());
            o.put("voiceProfile", getVoiceProfile());
            o.put("dayBrightnessPct", getDayBrightnessPct());
            o.put("nightBrightnessPct", getNightBrightnessPct());
            o.put("sleepMode", getSleepMode());
            o.put("customization", customization.toJson());
        } catch (Exception ignored) {}
        return o;
    }

    static boolean shouldClearSecretOnHostChange(String prevTarget, String nextTarget,
                                                 String incomingSecret, boolean isUrl) {
        String prevHost = NetworkGuard.extractHostFromUrlOrHost(prevTarget, isUrl);
        String nextHost = NetworkGuard.extractHostFromUrlOrHost(nextTarget, isUrl);
        if (prevHost.isEmpty() || nextHost.isEmpty() || prevHost.equals(nextHost)) {
            return false;
        }
        String trimmed = incomingSecret == null ? "" : incomingSecret.trim();
        return trimmed.isEmpty() || NetworkGuard.isMaskedSecret(trimmed);
    }

    /**
     * Applies partial configuration updates from the local setup UI.
     * Preserves existing secret fields when incoming value is empty or masked
     * on the same host; clears stored secret if the target host changed without
     * a fresh secret (prevents secret exfiltration).
     */
    public synchronized boolean applyUpdateJson(JSONObject update) {
        if (update == null) return false;
        SharedPreferences.Editor ed = prefs.edit();

        boolean haChanged = false;
        boolean clearHaTokenOnHostChange = false;
        String effectiveHaUrl = this.haUrl;
        if (update.has("haUrl")) {
            String nextUrl = update.optString("haUrl", "").trim();
            if (!nextUrl.isEmpty() && !NetworkGuard.isAllowedUrl(nextUrl)) {
                Log.w(TAG, "Rejected disallowed haUrl");
                return false;
            }
            clearHaTokenOnHostChange = shouldClearSecretOnHostChange(
                    this.haUrl, nextUrl, update.optString("haToken", ""), true);
            ed.putString(KEY_HA_URL, nextUrl);
            effectiveHaUrl = nextUrl;
            haChanged = true;
        }
        if (clearHaTokenOnHostChange) {
            ed.putString(KEY_HA_TOKEN, "");
            haChanged = true;
        } else {
            if (update.has("haToken") || update.optBoolean("clearHaToken", false)) haChanged = true;
            applySecretUpdate(ed, update, "haToken", "clearHaToken", KEY_HA_TOKEN);
        }
        if (update.has("haEnabled")) {
            ed.putBoolean(KEY_HA_ENABLED, update.optBoolean("haEnabled", false));
            haChanged = true;
        } else if (update.has("haUrl")) {
            ed.putBoolean(KEY_HA_ENABLED, !effectiveHaUrl.isEmpty());
        }
        if (haChanged) {
            ed.remove(KEY_WEATHER_RESOLVED_AT);
        }

        boolean clearMqttPassOnHostChange = false;
        String effectiveMqttHost = this.mqttHost;
        if (update.has("mqttHost")) {
            String nextHost = NetworkGuard.sanitizeText(update.optString("mqttHost", ""));
            if (!nextHost.isEmpty() && !NetworkGuard.isAllowedMqttConfigHost(nextHost)) {
                Log.w(TAG, "Rejected non-private mqttHost");
                return false;
            }
            clearMqttPassOnHostChange = shouldClearSecretOnHostChange(
                    this.mqttHost, nextHost, update.optString("mqttPass", ""), false);
            ed.putString(KEY_MQTT_HOST, nextHost);
            effectiveMqttHost = nextHost;
        }
        if (update.has("mqttEnabled")) {
            ed.putBoolean(KEY_MQTT_ENABLED, update.optBoolean("mqttEnabled", false));
        } else if (update.has("mqttHost")) {
            ed.putBoolean(KEY_MQTT_ENABLED, !effectiveMqttHost.isEmpty());
        }
        if (update.has("mqttPort")) {
            ed.putInt(KEY_MQTT_PORT, clampPort(update.optInt("mqttPort", 1883), 1883));
        }
        if (update.has("mqttUser")) {
            ed.putString(KEY_MQTT_USER, NetworkGuard.sanitizeText(update.optString("mqttUser", "")));
        }
        if (clearMqttPassOnHostChange) {
            ed.putString(KEY_MQTT_PASS, "");
        } else {
            applySecretUpdate(ed, update, "mqttPass", "clearMqttPass", KEY_MQTT_PASS);
        }

        if (update.has("dong")) ed.putString(KEY_DONG, NetworkGuard.sanitizeText(update.optString("dong", "")));
        if (update.has("ho")) ed.putString(KEY_HO, NetworkGuard.sanitizeText(update.optString("ho", "")));
        if (update.has("aptServer")) {
            String srv = NetworkGuard.sanitizeText(update.optString("aptServer", ""));
            if (!srv.isEmpty() && !NetworkGuard.isPrivateLanHost(srv)) {
                Log.w(TAG, "Rejected non-LAN aptServer");
                return false;
            }
            ed.putString(KEY_APT_SERVER, srv);
        }
        if (update.has("elevatorPort")) {
            ed.putInt(KEY_ELEVATOR_PORT, clampOptionalPort(update.optInt("elevatorPort", 0)));
        }
        if (update.has("personEntity")) {
            String pe = update.optString("personEntity", "").trim().toLowerCase(Locale.US);
            if (pe.isEmpty() || DeviceCustomization.isValidEntityId(pe)) {
                ed.putString(KEY_PERSON_ENTITY, pe);
            }
        }
        applySecretUpdate(ed, update, "aptCctvToken", "clearAptCctvToken", KEY_APT_CCTV_TOKEN);
        if (update.has("lobbySoapUser")) {
            ed.putString(KEY_LOBBY_SOAP_USER, NetworkGuard.sanitizeText(update.optString("lobbySoapUser", "")));
        }
        applySecretUpdate(ed, update, "lobbySoapPass", "clearLobbySoapPass", KEY_LOBBY_SOAP_PASS);
        if (update.has("lobbyHosts")) {
            List<String> parsedHosts = parseLobbyHostsStrict(update.opt("lobbyHosts"));
            if (parsedHosts == null) {
                Log.w(TAG, "Rejected invalid lobbyHosts (must be 10.x.x.x private IPv4)");
                return false;
            }
            ed.putString(KEY_LOBBY_HOSTS, formatLobbyHostsCsv(parsedHosts));
        }
        if (update.optBoolean("resetLobbyCertPins", false)) {
            lobbyCertPins.clear();
            ed.remove(KEY_LOBBY_CERT_PINS_JSON);
        }

        boolean autoWeatherIncoming = update.has("weatherAutoLocation")
                ? update.optBoolean("weatherAutoLocation", true) : weatherAutoLocation;
        if (update.has("weatherAutoLocation")) {
            ed.putBoolean(KEY_WEATHER_AUTO, autoWeatherIncoming);
            if (autoWeatherIncoming) ed.remove(KEY_WEATHER_RESOLVED_AT);
        }
        if (!autoWeatherIncoming) {
            if (update.has("weatherCustomCoords") && update.optBoolean("weatherCustomCoords", false)) {
                double lat = update.optDouble("weatherLat", weatherLat);
                double lon = update.optDouble("weatherLon", weatherLon);
                if (lat >= -90.0 && lat <= 90.0 && lon >= -180.0 && lon <= 180.0) {
                    ed.putBoolean(KEY_WEATHER_CUSTOM, true);
                    ed.putString(KEY_WEATHER_LAT, String.valueOf(lat));
                    ed.putString(KEY_WEATHER_LON, String.valueOf(lon));
                }
            } else if (update.has("weatherCity")) {
                OpenMeteoWeatherClient.CityPreset p = OpenMeteoWeatherClient.findCityPreset(update.optString("weatherCity", "seoul"));
                ed.putBoolean(KEY_WEATHER_CUSTOM, false);
                ed.putString(KEY_WEATHER_CITY, p.key);
                ed.putString(KEY_WEATHER_LAT, String.valueOf(p.lat));
                ed.putString(KEY_WEATHER_LON, String.valueOf(p.lon));
            }
        }

        if (update.optBoolean("clearGithubRepo", false)) {
            ed.putString(KEY_GITHUB_REPO, "");
        } else if (update.has("githubRepo")) {
            ed.putString(KEY_GITHUB_REPO, sanitizeGithubRepo(update.optString("githubRepo", "")));
        }
        if (update.has("autoUpdateEnabled")) {
            ed.putBoolean(KEY_AUTO_UPDATE, update.optBoolean("autoUpdateEnabled", false));
        }
        if (update.optBoolean("clearCrashReportEndpoint", false)) {
            ed.putString(KEY_CRASH_REPORT_ENDPOINT, "");
        } else if (update.has("crashReportEndpoint")) {
            String ep = update.optString("crashReportEndpoint", "").trim();
            String curMasked = CrashReporter.maskEndpoint(this.crashReportEndpoint);
            if (ep.isEmpty()) {
                ed.putString(KEY_CRASH_REPORT_ENDPOINT, "");
            } else if (!NetworkGuard.isMaskedSecret(ep) && !ep.equals(curMasked)) {
                if (!CrashReporter.isValidCrashEndpoint(ep)) {
                    Log.w(TAG, "Rejected invalid crashReportEndpoint (must be HTTPS Sentry DSN or HTTPS URL)");
                    return false;
                }
                ed.putString(KEY_CRASH_REPORT_ENDPOINT, ep);
            }
        }
        if (update.has("remoteDoorUnlockEnabled") && !isWebWritableConfigKey("remoteDoorUnlockEnabled")) {
            Log.w(TAG, "Ignored remoteDoorUnlockEnabled in Web API config update (physical touchscreen only)");
        }
        if (FEATURE_THEME_PACKS && update.has("themePack")) {
            String tp = update.optString("themePack", DEFAULT_THEME_PACK).trim().toLowerCase(Locale.US);
            if (tp.matches("^[a-z0-9][a-z0-9_-]{1,31}$")) ed.putString(KEY_THEME_PACK, tp);
        }
        if (update.has("standbyTimeoutSec")) {
            int sec = update.optInt("standbyTimeoutSec", getStandbyTimeoutSec());
            ed.putInt(KEY_STANDBY_TIMEOUT_SEC, sec <= 0 ? 0 : Math.max(30, Math.min(600, sec)));
        }
        if (update.has("voiceAlertEnabled")) ed.putBoolean(KEY_VOICE_ALERT_ENABLED, update.optBoolean("voiceAlertEnabled", true));
        if (update.has("voiceQuietNight")) ed.putBoolean(KEY_VOICE_QUIET_NIGHT, update.optBoolean("voiceQuietNight", true));
        if (update.has("voiceProfile")) {
            String vp = update.optString("voiceProfile", "ko-KR-SunHiNeural");
            if (!"ko-KR-SunHiNeural".equals(vp) && !"ko-KR-InJoonNeural".equals(vp)) vp = "ko-KR-SunHiNeural";
            ed.putString(KEY_VOICE_PROFILE, vp);
        }
        if (update.has("dayBrightnessPct")) {
            ed.putInt(KEY_DAY_BRIGHTNESS_PCT, Math.max(40, Math.min(100, update.optInt("dayBrightnessPct", 100))));
        }
        if (update.has("nightBrightnessPct")) {
            ed.putInt(KEY_NIGHT_BRIGHTNESS_PCT, Math.max(25, Math.min(100, update.optInt("nightBrightnessPct", 65))));
        }
        if (update.has("sleepMode")) {
            String sm = update.optString("sleepMode", "dim_clock");
            ed.putString(KEY_SLEEP_MODE, ("screen_off".equals(sm) || "off".equals(sm)) ? sm : "dim_clock");
        }
        if (update.has("customization")) {
            JSONObject cObj = update.optJSONObject("customization");
            if (cObj != null) {
                DeviceCustomization dc = DeviceCustomization.fromJson(cObj);
                ed.putString(KEY_CUSTOMIZATION_JSON, dc.toJsonString());
                if (!dc.personEntity.isEmpty()) {
                    ed.putString(KEY_PERSON_ENTITY, dc.personEntity);
                }
            }
        }

        ed.apply();
        reloadFromPrefs();
        notifyReloadListeners();
        return true;
    }

    private void applySecretUpdate(SharedPreferences.Editor ed, JSONObject update,
                                   String field, String clearFlag, String prefKey) {
        if (update.optBoolean(clearFlag, false)) {
            ed.putString(prefKey, "");
            return;
        }
        if (!update.has(field)) return;
        String val = update.optString(field, "");
        if (val.isEmpty() || NetworkGuard.isMaskedSecret(val)) {
            return; // preserve existing secret
        }
        ed.putString(prefKey, val);
    }

    private String prefStr(String key, String fallback) {
        return prefs.contains(key) ? prefs.getString(key, fallback) : fallback;
    }

    private static int clampPort(int port, int fallback) {
        return (port >= 1 && port <= 65535) ? port : fallback;
    }

    private static int clampOptionalPort(int port) {
        return (port >= 1 && port <= 65535) ? port : 0;
    }

    private static double parseDoubleSafe(String s, double fallback) {
        try {
            double v = Double.parseDouble(s);
            return Double.isNaN(v) ? fallback : v;
        } catch (Exception e) {
            return fallback;
        }
    }

    static String resolveGithubRepo(boolean hasPref, String prefVal, String assetVal) {
        if (hasPref) {
            return sanitizeGithubRepo(prefVal);
        }
        String assetRepo = sanitizeGithubRepo(assetVal);
        return assetRepo.isEmpty() ? DEFAULT_GITHUB_REPO : assetRepo;
    }

    static String resolveCrashReportEndpoint(boolean hasPref, String prefVal, String assetVal) {
        if (hasPref) {
            String p = prefVal == null ? "" : prefVal.trim();
            return CrashReporter.isValidCrashEndpoint(p) ? p : "";
        }
        String a = assetVal == null ? "" : assetVal.trim();
        if (!a.isEmpty() && CrashReporter.isValidCrashEndpoint(a)) {
            return a;
        }
        return DEFAULT_CRASH_REPORT_ENDPOINT;
    }

    private static String sanitizeGithubRepo(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        if (s.startsWith("https://github.com/")) {
            s = s.substring("https://github.com/".length());
        }
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        if (s.endsWith(".git")) s = s.substring(0, s.length() - 4);
        if (s.isEmpty()) return "";
        return s.matches("^[A-Za-z0-9._-]+/[A-Za-z0-9._-]+$") ? s : "";
    }

    // ---------- Existing UI Preference Accessors ----------

    public String getLobbyAutoOpenMode() {
        return "off";
    }

    public void setLobbyAutoOpenMode(String mode) {
        if (!"off".equals(mode) && !"delay_2s".equals(mode) && !"immediate".equals(mode)) {
            mode = "off";
        }
        prefs.edit().putString(KEY_LOBBY_AUTO_OPEN_MODE, mode).apply();
    }

    public int getStandbyTimeoutSec() {
        return prefs.getInt(KEY_STANDBY_TIMEOUT_SEC, 90);
    }

    public void setStandbyTimeoutSec(int sec) {
        if (sec <= 0) {
            sec = 0;
        } else {
            if (sec < 30) sec = 30;
            if (sec > 600) sec = 600;
        }
        prefs.edit().putInt(KEY_STANDBY_TIMEOUT_SEC, sec).apply();
    }

    public boolean getVoiceAlertEnabled() {
        return prefs.getBoolean(KEY_VOICE_ALERT_ENABLED, true);
    }

    public void setVoiceAlertEnabled(boolean enabled) {
        prefs.edit().putBoolean(KEY_VOICE_ALERT_ENABLED, enabled).apply();
    }

    public boolean getVoiceQuietNight() {
        return prefs.getBoolean(KEY_VOICE_QUIET_NIGHT, true);
    }

    public void setVoiceQuietNight(boolean quietNight) {
        prefs.edit().putBoolean(KEY_VOICE_QUIET_NIGHT, quietNight).apply();
    }

    public String getVoiceProfile() {
        String val = prefs.getString(KEY_VOICE_PROFILE, "ko-KR-SunHiNeural");
        if (!"ko-KR-SunHiNeural".equals(val) && !"ko-KR-InJoonNeural".equals(val)) {
            return "ko-KR-SunHiNeural";
        }
        return val;
    }

    public void setVoiceProfile(String voice) {
        if (!"ko-KR-SunHiNeural".equals(voice) && !"ko-KR-InJoonNeural".equals(voice)) {
            voice = "ko-KR-SunHiNeural";
        }
        prefs.edit().putString(KEY_VOICE_PROFILE, voice).apply();
    }

    public int getDayBrightnessPct() {
        return prefs.getInt(KEY_DAY_BRIGHTNESS_PCT, 100);
    }

    public void setDayBrightnessPct(int pct) {
        if (pct < 40) pct = 40;
        if (pct > 100) pct = 100;
        prefs.edit().putInt(KEY_DAY_BRIGHTNESS_PCT, pct).apply();
    }

    public int getNightBrightnessPct() {
        return prefs.getInt(KEY_NIGHT_BRIGHTNESS_PCT, 65);
    }

    public void setNightBrightnessPct(int pct) {
        if (pct < 25) pct = 25;
        if (pct > 100) pct = 100;
        prefs.edit().putInt(KEY_NIGHT_BRIGHTNESS_PCT, pct).apply();
    }

    public String getSleepMode() {
        String val = prefs.getString(KEY_SLEEP_MODE, "dim_clock");
        if ("screen_off".equals(val) || "off".equals(val)) return val;
        return "dim_clock";
    }

    public void setSleepMode(String mode) {
        String safe = ("screen_off".equals(mode) || "off".equals(mode)) ? mode : "dim_clock";
        prefs.edit().putString(KEY_SLEEP_MODE, safe).apply();
    }
}
