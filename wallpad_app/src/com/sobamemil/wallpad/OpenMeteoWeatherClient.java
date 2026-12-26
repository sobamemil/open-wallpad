package com.sobamemil.wallpad;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Locale;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Zero-API-key HTTPS weather and air quality client using Open-Meteo.
 * Pure static parsers have zero Android or network dependencies for JVM unit testing.
 */
public class OpenMeteoWeatherClient {
    private static final Logger LOG = Logger.getLogger("OpenMeteoWeather");
    private static final long REFRESH_INTERVAL_MS = 30L * 60L * 1000L;
    private static final long RETRY_INTERVAL_MS = 5L * 60L * 1000L;

    public interface Listener {
        void onWeatherUpdated();
    }

    public static final class CityPreset {
        public final String key;
        public final String label;
        public final double lat;
        public final double lon;

        public CityPreset(String key, String label, double lat, double lon) {
            this.key = key;
            this.label = label;
            this.lat = lat;
            this.lon = lon;
        }
    }

    public static final CityPreset[] CITY_PRESETS = new CityPreset[] {
            new CityPreset("seoul", "서울", 37.5665, 126.9780),
            new CityPreset("incheon", "인천", 37.4563, 126.7052),
            new CityPreset("suwon", "수원", 37.2636, 127.0286),
            new CityPreset("yongin", "용인", 37.2411, 127.1776),
            new CityPreset("seongnam", "성남", 37.4200, 127.1265),
            new CityPreset("goyang", "고양", 37.6584, 126.8320),
            new CityPreset("hwaseong", "화성", 37.1995, 126.8312),
            new CityPreset("bucheon", "부천", 37.5034, 126.7660),
            new CityPreset("namyangju", "남양주", 37.6360, 127.2165),
            new CityPreset("ansan", "안산", 37.3219, 126.8309),
            new CityPreset("pyeongtaek", "평택", 36.9921, 127.1129),
            new CityPreset("anyang", "안양", 37.3943, 126.9568),
            new CityPreset("siheung", "시흥", 37.3800, 126.8029),
            new CityPreset("paju", "파주", 37.7599, 126.7802),
            new CityPreset("gimpo", "김포", 37.6152, 126.7156),
            new CityPreset("uijeongbu", "의정부", 37.7381, 127.0337),
            new CityPreset("gwangju_gg", "경기 광주", 37.4292, 127.2551),
            new CityPreset("hanam", "하남", 37.5393, 127.2148),
            new CityPreset("gwangmyeong", "광명", 37.4786, 126.8646),
            new CityPreset("gunpo", "군포", 37.3617, 126.9352),
            new CityPreset("osan", "오산", 37.1498, 127.0772),
            new CityPreset("icheon", "이천", 37.2720, 127.4348),
            new CityPreset("anseong", "안성", 37.0078, 127.2797),
            new CityPreset("guri", "구리", 37.5943, 127.1296),
            new CityPreset("uiwang", "의왕", 37.3449, 126.9683),
            new CityPreset("yangju", "양주", 37.7853, 127.0458),
            new CityPreset("pocheon", "포천", 37.8949, 127.2003),
            new CityPreset("yeoju", "여주", 37.2983, 127.6374),
            new CityPreset("dongducheon", "동두천", 37.9035, 127.0605),
            new CityPreset("gwacheon", "과천", 37.4292, 126.9876),
            new CityPreset("chuncheon", "춘천", 37.8813, 127.7298),
            new CityPreset("wonju", "원주", 37.3422, 127.9202),
            new CityPreset("gangneung", "강릉", 37.7519, 128.8761),
            new CityPreset("sokcho", "속초", 38.2070, 128.5918),
            new CityPreset("daejeon", "대전", 36.3504, 127.3845),
            new CityPreset("sejong", "세종", 36.4801, 127.2890),
            new CityPreset("cheongju", "청주", 36.6424, 127.4890),
            new CityPreset("cheonan", "천안", 36.8151, 127.1139),
            new CityPreset("asan", "아산", 36.7898, 127.0018),
            new CityPreset("chungju", "충주", 36.9910, 127.9259),
            new CityPreset("seosan", "서산", 36.7845, 126.4503),
            new CityPreset("daegu", "대구", 35.8714, 128.6014),
            new CityPreset("pohang", "포항", 36.0190, 129.3435),
            new CityPreset("gumi", "구미", 36.1195, 128.3446),
            new CityPreset("gyeongju", "경주", 35.8562, 129.2247),
            new CityPreset("gyeongsan", "경산", 35.8251, 128.7415),
            new CityPreset("andong", "안동", 36.5684, 128.7294),
            new CityPreset("gwangju", "광주", 35.1595, 126.8526),
            new CityPreset("jeonju", "전주", 35.8242, 127.1480),
            new CityPreset("yeosu", "여수", 34.7604, 127.6622),
            new CityPreset("suncheon", "순천", 34.9506, 127.4872),
            new CityPreset("mokpo", "목포", 34.8118, 126.3922),
            new CityPreset("gunsan", "군산", 35.9677, 126.7366),
            new CityPreset("iksan", "익산", 35.9483, 126.9576),
            new CityPreset("busan", "부산", 35.1796, 129.0756),
            new CityPreset("ulsan", "울산", 35.5384, 129.3114),
            new CityPreset("changwon", "창원", 35.2280, 128.6811),
            new CityPreset("gimhae", "김해", 35.2285, 128.8894),
            new CityPreset("jinju", "진주", 35.1800, 128.1076),
            new CityPreset("geoje", "거제", 34.8806, 128.6211),
            new CityPreset("jeju", "제주", 33.4996, 126.5312),
            new CityPreset("seogwipo", "서귀포", 33.2541, 126.5601)
    };

    private final Config config;
    private final Listener listener;
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(new ThreadFactory() {
        @Override
        public Thread newThread(Runnable r) {
            Thread t = new Thread(r, "OpenMeteoWeather");
            t.setDaemon(true);
            return t;
        }
    });

    private volatile boolean running = false;
    private volatile boolean online = false;
    private volatile JSONObject cachedSnapshot = new JSONObject();
    private volatile long lastSuccessMs = 0L;

    public OpenMeteoWeatherClient(Config config, Listener listener) {
        this.config = config;
        this.listener = listener;
    }

    public static CityPreset findCityPreset(String keyOrLabel) {
        if (keyOrLabel != null && !keyOrLabel.trim().isEmpty()) {
            String q = keyOrLabel.trim().toLowerCase(Locale.US);
            for (int i = 0; i < CITY_PRESETS.length; i++) {
                CityPreset p = CITY_PRESETS[i];
                if (p.key.equals(q) || p.label.equals(keyOrLabel.trim())) {
                    return p;
                }
            }
        }
        return CITY_PRESETS[0];
    }

    public static String buildWeatherUrl(double lat, double lon) {
        return String.format(Locale.US,
                "https://api.open-meteo.com/v1/forecast?latitude=%.4f&longitude=%.4f"
                        + "&current=temperature_2m,relative_humidity_2m,apparent_temperature,precipitation,"
                        + "weather_code,cloud_cover,surface_pressure,wind_speed_10m,wind_direction_10m,is_day"
                        + "&hourly=temperature_2m,precipitation_probability,precipitation,weather_code,"
                        + "cloud_cover,wind_speed_10m"
                        + "&daily=weather_code,temperature_2m_max,temperature_2m_min,"
                        + "precipitation_probability_max,sunrise,sunset"
                        + "&timezone=auto&forecast_days=7",
                clampLat(lat), clampLon(lon));
    }

    public static String buildAirQualityUrl(double lat, double lon) {
        return String.format(Locale.US,
                "https://air-quality-api.open-meteo.com/v1/air-quality?latitude=%.4f&longitude=%.4f"
                        + "&current=pm10,pm2_5",
                clampLat(lat), clampLon(lon));
    }

    public static String mapWmoToHaCondition(int code, boolean isDay) {
        switch (code) {
            case 0: case 1: return isDay ? "sunny" : "clear-night";
            case 2: return "partlycloudy";
            case 3: return "cloudy";
            case 45: case 48: return "fog";
            case 51: case 53: case 55: case 61: case 63: case 80: case 81: return "rainy";
            case 65: case 82: return "pouring";
            case 56: case 57: case 66: case 67: return "snowy-rainy";
            case 71: case 73: case 75: case 77: case 85: case 86: return "snowy";
            case 95: return "lightning-rainy";
            case 96: case 99: return "hail";
            default: return isDay ? "partlycloudy" : "clear-night";
        }
    }

    /**
     * Korean Ministry of Environment PM2.5 / PM10 grade thresholds.
     */
    public static String computeAirGrade(double pm25, double pm10) {
        int g25 = 0;
        if (pm25 >= 0.0) {
            if (pm25 <= 15.0) g25 = 1;
            else if (pm25 <= 35.0) g25 = 2;
            else if (pm25 <= 75.0) g25 = 3;
            else g25 = 4;
        }
        int g10 = 0;
        if (pm10 >= 0.0) {
            if (pm10 <= 30.0) g10 = 1;
            else if (pm10 <= 80.0) g10 = 2;
            else if (pm10 <= 150.0) g10 = 3;
            else g10 = 4;
        }
        int worst = Math.max(g25, g10);
        switch (worst) {
            case 1: return "좋음";
            case 2: return "보통";
            case 3: return "나쁨";
            case 4: return "매우나쁨";
            default: return "";
        }
    }

    public static JSONObject parseWeatherResponse(String weatherJson, String airQualityJson, String cityLabel) {
        if (weatherJson == null || weatherJson.trim().isEmpty()) {
            return new JSONObject();
        }
        try {
            JSONObject wRoot = new JSONObject(weatherJson);
            JSONObject cur = wRoot.optJSONObject("current");
            if (cur == null) return new JSONObject();

            boolean isDay = cur.optInt("is_day", 1) != 0;
            int wmo = cur.optInt("weather_code", 0);
            String cond = mapWmoToHaCondition(wmo, isDay);
            double temp = cur.optDouble("temperature_2m", Double.NaN);
            double apparent = cur.optDouble("apparent_temperature", temp);
            double humidity = cur.optDouble("relative_humidity_2m", 0.0);
            double precip = cur.optDouble("precipitation", 0.0);
            double cloud = cur.optDouble("cloud_cover", 0.0);
            double pressure = cur.optDouble("surface_pressure", 1013.0);
            double windKmh = cur.optDouble("wind_speed_10m", 0.0);
            double windBearing = cur.optDouble("wind_direction_10m", 0.0);

            double pm25 = -1.0;
            double pm10 = -1.0;
            if (airQualityJson != null && !airQualityJson.trim().isEmpty()) {
                try {
                    JSONObject aqRoot = new JSONObject(airQualityJson);
                    JSONObject aqCur = aqRoot.optJSONObject("current");
                    if (aqCur != null) {
                        if (aqCur.has("pm2_5") && !aqCur.isNull("pm2_5")) pm25 = aqCur.optDouble("pm2_5", -1.0);
                        if (aqCur.has("pm10") && !aqCur.isNull("pm10")) pm10 = aqCur.optDouble("pm10", -1.0);
                    }
                } catch (Exception ignored) {}
            }
            String airGrade = computeAirGrade(pm25, pm10);

            JSONArray dailyFc = parseDailyForecast(wRoot.optJSONObject("daily"));
            JSONArray hourlyFc = parseHourlyForecast(wRoot.optJSONObject("hourly"));
            String sunrise = "";
            String sunset = "";
            JSONObject dailyObj = wRoot.optJSONObject("daily");
            if (dailyObj != null) {
                JSONArray srArr = dailyObj.optJSONArray("sunrise");
                JSONArray ssArr = dailyObj.optJSONArray("sunset");
                if (srArr != null && srArr.length() > 0) sunrise = srArr.optString(0, "");
                if (ssArr != null && ssArr.length() > 0) sunset = ssArr.optString(0, "");
            }

            JSONObject currentOut = new JSONObject();
            currentOut.put("state", cond);
            if (!Double.isNaN(temp)) currentOut.put("temperature", round1(temp));
            if (!Double.isNaN(apparent)) currentOut.put("apparent_temperature", round1(apparent));
            currentOut.put("humidity", Math.round(humidity));
            currentOut.put("precipitation", round1(precip));
            currentOut.put("cloud_coverage", Math.round(cloud));
            currentOut.put("pressure", Math.round(pressure));
            currentOut.put("wind_speed", round1(windKmh));
            currentOut.put("wind_bearing", Math.round(windBearing));
            currentOut.put("is_day", isDay);
            currentOut.put("sunrise", sunrise);
            currentOut.put("sunset", sunset);
            if (pm25 >= 0.0) currentOut.put("pm25", Math.round(pm25));
            if (pm10 >= 0.0) currentOut.put("pm10", Math.round(pm10));
            currentOut.put("airGrade", airGrade);

            JSONObject entities = buildSyntheticEntities(cond, currentOut, isDay, sunrise, sunset, pm25, pm10, airGrade);

            JSONObject forecasts = new JSONObject();
            forecasts.put("daily", dailyFc);
            forecasts.put("hourly", hourlyFc);

            JSONObject out = new JSONObject();
            out.put("online", true);
            out.put("source", "open-meteo");
            out.put("city", cityLabel == null ? "" : cityLabel);
            out.put("updatedAt", System.currentTimeMillis());
            out.put("current", currentOut);
            out.put("entities", entities);
            out.put("forecasts", forecasts);
            return out;
        } catch (Exception e) {
            LOG.log(Level.WARNING, "Failed parsing Open-Meteo response: " + e.getMessage());
            return new JSONObject();
        }
    }

    private static JSONObject buildSyntheticEntities(
            String cond, JSONObject cur, boolean isDay,
            String sunrise, String sunset, double pm25, double pm10, String airGrade) throws Exception {
        JSONObject entities = new JSONObject();
        JSONObject wAttrs = new JSONObject();
        if (cur.has("temperature")) wAttrs.put("temperature", cur.get("temperature"));
        if (cur.has("apparent_temperature")) wAttrs.put("apparent_temperature", cur.get("apparent_temperature"));
        wAttrs.put("humidity", cur.optDouble("humidity", 0.0));
        wAttrs.put("precipitation", cur.optDouble("precipitation", 0.0));
        wAttrs.put("cloud_coverage", cur.optDouble("cloud_coverage", 0.0));
        wAttrs.put("pressure", cur.optDouble("pressure", 1013.0));
        wAttrs.put("wind_speed", cur.optDouble("wind_speed", 0.0));
        wAttrs.put("wind_bearing", cur.optDouble("wind_bearing", 0.0));
        entities.put("weather.home", new JSONObject().put("state", cond).put("attributes", wAttrs));
        JSONObject sunAttrs = new JSONObject().put("next_rising", sunrise).put("next_setting", sunset);
        entities.put("sun.sun", new JSONObject().put("state", isDay ? "above_horizon" : "below_horizon").put("attributes", sunAttrs));
        if (!airGrade.isEmpty()) entities.put("sensor.air_grade", new JSONObject().put("state", airGrade));
        if (pm25 >= 0.0) entities.put("sensor.pm25", new JSONObject().put("state", String.valueOf(Math.round(pm25))));
        if (pm10 >= 0.0) entities.put("sensor.pm10", new JSONObject().put("state", String.valueOf(Math.round(pm10))));
        return entities;
    }

    private static JSONArray parseDailyForecast(JSONObject daily) throws Exception {
        JSONArray out = new JSONArray();
        if (daily == null) return out;
        JSONArray times = daily.optJSONArray("time");
        if (times == null) return out;
        JSONArray codes = daily.optJSONArray("weather_code");
        JSONArray tmax = daily.optJSONArray("temperature_2m_max");
        JSONArray tmin = daily.optJSONArray("temperature_2m_min");
        JSONArray pop = daily.optJSONArray("precipitation_probability_max");
        JSONArray sr = daily.optJSONArray("sunrise");
        JSONArray ss = daily.optJSONArray("sunset");

        int count = Math.min(7, times.length());
        for (int i = 0; i < count; i++) {
            JSONObject item = new JSONObject();
            item.put("datetime", times.optString(i, ""));
            int code = codes != null ? codes.optInt(i, 0) : 0;
            item.put("condition", mapWmoToHaCondition(code, true));
            if (tmax != null && !tmax.isNull(i)) item.put("temperature", round1(tmax.optDouble(i, 0.0)));
            if (tmin != null && !tmin.isNull(i)) item.put("templow", round1(tmin.optDouble(i, 0.0)));
            if (pop != null && !pop.isNull(i)) item.put("precipitation_probability", pop.optInt(i, 0));
            if (sr != null && !sr.isNull(i)) item.put("sunrise", sr.optString(i, ""));
            if (ss != null && !ss.isNull(i)) item.put("sunset", ss.optString(i, ""));
            out.put(item);
        }
        return out;
    }

    private static JSONArray parseHourlyForecast(JSONObject hourly) throws Exception {
        JSONArray out = new JSONArray();
        if (hourly == null) return out;
        JSONArray times = hourly.optJSONArray("time");
        if (times == null) return out;
        JSONArray temps = hourly.optJSONArray("temperature_2m");
        JSONArray pop = hourly.optJSONArray("precipitation_probability");
        JSONArray precip = hourly.optJSONArray("precipitation");
        JSONArray codes = hourly.optJSONArray("weather_code");
        JSONArray cloud = hourly.optJSONArray("cloud_cover");
        JSONArray wind = hourly.optJSONArray("wind_speed_10m");

        // Sample every 3 hours (up to 8 entries = 24h) matching WallpadStateModel cadence
        for (int i = 0; i < times.length() && out.length() < 8; i += 3) {
            JSONObject item = new JSONObject();
            String dt = times.optString(i, "");
            item.put("datetime", dt);
            int code = codes != null ? codes.optInt(i, 0) : 0;
            boolean isDay = inferIsDayFromIso(dt);
            item.put("condition", mapWmoToHaCondition(code, isDay));
            if (temps != null && !temps.isNull(i)) item.put("temperature", round1(temps.optDouble(i, 0.0)));
            if (pop != null && !pop.isNull(i)) item.put("precipitation_probability", pop.optInt(i, 0));
            if (precip != null && !precip.isNull(i)) item.put("precipitation", round1(precip.optDouble(i, 0.0)));
            if (cloud != null && !cloud.isNull(i)) item.put("cloud_coverage", Math.round(cloud.optDouble(i, 0.0)));
            if (wind != null && !wind.isNull(i)) item.put("wind_speed", round1(wind.optDouble(i, 0.0)));
            out.put(item);
        }
        return out;
    }

    private static boolean inferIsDayFromIso(String iso) {
        if (iso == null) return true;
        int tIdx = iso.indexOf('T');
        if (tIdx < 0 || tIdx + 3 > iso.length()) return true;
        try {
            int hour = Integer.parseInt(iso.substring(tIdx + 1, tIdx + 3));
            return hour >= 6 && hour < 19;
        } catch (Exception ignored) {
            return true;
        }
    }

    public boolean isOnline() {
        return online;
    }

    public JSONObject toJson() {
        return cachedSnapshot;
    }

    public void start() {
        if (running) return;
        running = true;
        scheduleNext(500L);
    }

    public void stop() {
        running = false;
        scheduler.shutdownNow();
    }

    public void onConfigReloaded() {
        if (running) {
            refreshAsync();
        }
    }

    public void refreshAsync() {
        if (!running) return;
        try {
            scheduler.execute(new Runnable() {
                @Override
                public void run() {
                    fetchOnce();
                }
            });
        } catch (Exception ignored) {}
    }

    public boolean fetchOnce() {
        if (config.shouldResolveWeatherLocation(6L * 60L * 60L * 1000L)) {
            resolveAutoLocationIfEnabled();
        }
        double lat = config.getWeatherLat();
        double lon = config.getWeatherLon();
        String cityLabel = resolveCityLabel();
        String weatherUrl = buildWeatherUrl(lat, lon);
        String airUrl = buildAirQualityUrl(lat, lon);
        if (!NetworkGuard.isAllowedHttpsUrl(weatherUrl) || !NetworkGuard.isAllowedHttpsUrl(airUrl)) {
            LOG.warning("Rejected non-HTTPS Open-Meteo URL");
            return false;
        }
        try {
            String weatherJson = httpGet(weatherUrl);
            if (weatherJson == null || weatherJson.isEmpty()) {
                return false;
            }
            String airJson = null;
            try {
                airJson = httpGet(airUrl);
            } catch (Exception e) {
                LOG.log(Level.FINE, "Air quality fetch skipped: " + e.getMessage());
            }
            JSONObject parsed = parseWeatherResponse(weatherJson, airJson, cityLabel);
            if (parsed.optBoolean("online", false)) {
                cachedSnapshot = parsed;
                online = true;
                lastSuccessMs = System.currentTimeMillis();
                if (listener != null) listener.onWeatherUpdated();
                return true;
            }
        } catch (Exception e) {
            LOG.log(Level.WARNING, "Open-Meteo fetch failed: " + e.getMessage());
        }
        return false;
    }

    private String resolveCityLabel() {
        if (config.isWeatherAutoLocation()) {
            String resolved = config.getResolvedWeatherLabel();
            if (resolved != null && !resolved.trim().isEmpty()) return resolved.trim();
        }
        if (config.isUseCustomWeatherCoords()) {
            return String.format(Locale.US, "%.2f, %.2f", config.getWeatherLat(), config.getWeatherLon());
        }
        return findCityPreset(config.getWeatherCity()).label;
    }

    private void resolveAutoLocationIfEnabled() {
        if (!config.isWeatherAutoLocation()) return;
        if (config.isHaConfigured()) {
            try {
                String base = config.haUrl.replaceAll("/+$", "");
                String urlStr = base + "/api/config";
                if (NetworkGuard.isAllowedUrl(urlStr)) {
                    String body = httpGetJson(urlStr, config.haToken);
                    JSONObject obj = new JSONObject(body);
                    double lat = obj.optDouble("latitude", Double.NaN);
                    double lon = obj.optDouble("longitude", Double.NaN);
                    if (!Double.isNaN(lat) && !Double.isNaN(lon) && lat >= -90.0 && lat <= 90.0 && lon >= -180.0 && lon <= 180.0) {
                        String locName = obj.optString("location_name", "");
                        config.setResolvedWeatherLocation(lat, lon, nearestCityLabel(lat, lon, locName));
                        return;
                    }
                }
            } catch (Exception e) {
                LOG.log(Level.FINE, "HA home location lookup skipped: " + e.getMessage());
            }
        }
        try {
            String body = httpGetHttps("https://ipwho.is/");
            JSONObject obj = new JSONObject(body);
            if (obj.optBoolean("success", false)) {
                double lat = obj.optDouble("latitude", Double.NaN);
                double lon = obj.optDouble("longitude", Double.NaN);
                if (!Double.isNaN(lat) && !Double.isNaN(lon) && lat >= -90.0 && lat <= 90.0 && lon >= -180.0 && lon <= 180.0) {
                    String city = obj.optString("city", "");
                    config.setResolvedWeatherLocation(lat, lon, nearestCityLabel(lat, lon, city));
                }
            }
        } catch (Exception e) {
            LOG.log(Level.FINE, "IP location lookup skipped: " + e.getMessage());
        }
    }

    public static String nearestCityLabel(double lat, double lon, String fallback) {
        CityPreset nearest = null;
        double bestDist = Double.MAX_VALUE;
        for (int i = 0; i < CITY_PRESETS.length; i++) {
            CityPreset p = CITY_PRESETS[i];
            double dLat = p.lat - lat;
            double dLon = (p.lon - lon) * Math.cos(Math.toRadians((p.lat + lat) * 0.5));
            double d = Math.sqrt(dLat * dLat + dLon * dLon);
            if (d < bestDist) {
                bestDist = d;
                nearest = p;
            }
        }
        if (nearest != null && bestDist <= 0.18) return nearest.label;
        String fb = fallback == null ? "" : fallback.trim();
        if (!fb.isEmpty() && !isGenericLocationName(fb)) {
            String fbNorm = fb.toLowerCase(Locale.US).replace("-si", "").replace(" city", "").trim();
            for (int i = 0; i < CITY_PRESETS.length; i++) {
                CityPreset p = CITY_PRESETS[i];
                if (p.key.equals(fbNorm) || p.label.equals(fb)) {
                    return p.label;
                }
            }
            return fb;
        }
        if (nearest != null && bestDist <= 0.35) return nearest.label;
        return "현재 위치";
    }

    private static boolean isGenericLocationName(String name) {
        String low = name.trim().toLowerCase(Locale.US);
        return "home".equals(low) || "우리집".equals(low) || "집".equals(low) || "my home".equals(low);
    }

    private void scheduleNext(long delayMs) {
        if (!running) return;
        try {
            scheduler.schedule(new Runnable() {
                @Override
                public void run() {
                    if (!running) return;
                    boolean ok = fetchOnce();
                    long next = ok ? REFRESH_INTERVAL_MS : RETRY_INTERVAL_MS;
                    scheduleNext(next);
                }
            }, delayMs, TimeUnit.MILLISECONDS);
        } catch (Exception ignored) {}
    }

    private static String httpGet(String urlStr) throws Exception {
        return httpGetJson(urlStr, null);
    }

    private static String httpGetHttps(String urlStr) throws Exception {
        if (!NetworkGuard.isAllowedHttpsUrl(urlStr)) throw new Exception("Disallowed URL");
        return httpGetJson(urlStr, null);
    }

    private static String httpGetJson(String urlStr, String bearerToken) throws Exception {
        HttpURLConnection conn = null;
        InputStream is = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(8000);
            conn.setRequestProperty("Accept", "application/json");
            if (bearerToken != null && !bearerToken.isEmpty()) {
                conn.setRequestProperty("Authorization", "Bearer " + bearerToken);
            }
            int code = conn.getResponseCode();
            if (code != 200) {
                throw new Exception("HTTP " + code);
            }
            is = conn.getInputStream();
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            int total = 0;
            while ((n = is.read(buf)) > 0) {
                total += n;
                if (total > 524288) throw new Exception("Response too large");
                baos.write(buf, 0, n);
            }
            return baos.toString("UTF-8");
        } finally {
            if (is != null) {
                try { is.close(); } catch (Exception ignored) {}
            }
            if (conn != null) conn.disconnect();
        }
    }

    private static double clampLat(double lat) {
        if (Double.isNaN(lat) || lat < -90.0 || lat > 90.0) return 37.5665;
        return lat;
    }

    private static double clampLon(double lon) {
        if (Double.isNaN(lon) || lon < -180.0 || lon > 180.0) return 126.9780;
        return lon;
    }

    private static double round1(double v) {
        return Math.round(v * 10.0) / 10.0;
    }
}
