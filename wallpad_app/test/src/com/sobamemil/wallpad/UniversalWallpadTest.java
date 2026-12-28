package com.sobamemil.wallpad;

import com.sobamemil.wallpad.ui.WallpadStateModel;
import com.sobamemil.wallpad.ui.WallpadTabRenderer;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Comprehensive unit + real loopback HTTP E2E tests for universal open-source Commax Wallpad.
 */
public class UniversalWallpadTest {
    private static int passed = 0;
    private static int failed = 0;

    private interface TestBody {
        void run() throws Exception;
    }

    public static void main(String[] args) {
        test("NetworkGuard URL, subnet, escaping, masking", new TestBody() {
            @Override public void run() throws Exception { testNetworkGuard(); }
        });
        test("DeviceCustomization roundtrip & invalid entity rejection", new TestBody() {
            @Override public void run() throws Exception { testDeviceCustomization(); }
        });
        test("OpenMeteoWeatherClient WMO mapping, AQI, JSON parsing", new TestBody() {
            @Override public void run() throws Exception { testOpenMeteoParsing(); }
        });
        test("PamManager dynamic 12 lights, dimmer, aircon, curtain, doorlock, hidden, gas safety", new TestBody() {
            @Override public void run() throws Exception { testPamDynamicSnapshot(); }
        });
        test("AppUpdater SemVer, release JSON parsing, SHA-256 pass & mismatch", new TestBody() {
            @Override public void run() throws Exception { testAppUpdaterHelpers(); }
        });
        test("AppUpdater real loopback HTTP E2E (Accept header, 302 redirect, SHA-256, 404 & Config default repo)", new TestBody() {
            @Override public void run() throws Exception { testAppUpdaterLoopbackE2E(); }
        });
        test("LocalConfigServer real loopback HTTP E2E (auth, lockout, cookie, devices, 404)", new TestBody() {
            @Override public void run() throws Exception { testLocalConfigServerE2E(); }
        });
        test("mainSwitch batch-off/release helpers & PamManager capability", new TestBody() {
            @Override public void run() throws Exception { testMainSwitchToggle(); }
        });
        test("Broker host guard, subnet isolation, secret host-change, DNS rebinding", new TestBody() {
            @Override public void run() throws Exception { testSecurityHardeningInvariants(); }
        });
        test("Red-Team H1/H4/H5: 6-digit PIN, exp lockout, CSRF DoS, remote door guard, Elevator backoff, mandatory SHA-256", new TestBody() {
            @Override public void run() throws Exception { testRedTeamSecurityFixes(); }
        });
        test("WallpadDriverFactory selection & GenericTabletDriver empty snapshot", new TestBody() {
            @Override public void run() throws Exception { testWallpadDriverAbstraction(); }
        });

        System.out.println("UniversalWallpadTest run: " + (passed + failed) + ", passed: " + passed + ", failed: " + failed);
        if (failed > 0) System.exit(1);
    }

    private static void test(String name, TestBody body) {
        try {
            body.run();
            passed++;
            System.out.println("PASS: " + name);
        } catch (Throwable t) {
            failed++;
            System.out.println("FAIL: " + name + " -> " + t);
            t.printStackTrace(System.out);
        }
    }

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }

    private static void testNetworkGuard() {
        check(NetworkGuard.isAllowedUrl("http://192.168.1.10:8123"), "RFC1918 HTTP should be allowed");
        check(NetworkGuard.isAllowedUrl("http://10.0.0.5:8123"), "10.x HTTP should be allowed");
        check(NetworkGuard.isAllowedUrl("http://homeassistant.local:8123"), ".local HTTP should be allowed");
        check(!NetworkGuard.isAllowedUrl("http://example.com"), "Public HTTP must be rejected");
        check(NetworkGuard.isAllowedUrl("https://example.com/api"), "Public HTTPS should be allowed");
        check(NetworkGuard.isSameIpv4Subnet("192.168.1.5", 24, "192.168.1.42"), "Same /24 should pass");
        check(!NetworkGuard.isSameIpv4Subnet("192.168.1.5", 24, "192.168.2.42"), "Different /24 must fail");
        check(!NetworkGuard.isSameIpv4Subnet("10.0.0.5", 24, "8.8.8.8"), "Public IP must fail subnet check");
        check(NetworkGuard.isAllowedGithubAssetUrl("https://objects.githubusercontent.com/a/b.apk"), "GitHub asset host allowed");
        check(!NetworkGuard.isAllowedGithubAssetUrl("https://evil.example.com/app.apk"), "Non-GitHub host rejected");
        check(!NetworkGuard.isAllowedGithubAssetUrl("http://github.com/a/b.apk"), "Non-HTTPS GitHub URL rejected");
        check("&lt;script&gt;&quot;&#39;&amp;".equals(NetworkGuard.escapeHtml("<script>\"'&")), "escapeHtml failed");
        check(NetworkGuard.escapeAttr("a`b\nc\"d").contains("&#96;") && NetworkGuard.escapeAttr("a`b\nc\"d").contains("&#10;"), "escapeAttr failed");
        check(NetworkGuard.isMaskedSecret(NetworkGuard.maskSecret("top-secret-token")), "maskSecret roundtrip");
        check(!NetworkGuard.maskSecret("top-secret-token").contains("top-secret"), "masked secret must not leak");
    }

    private static void testDeviceCustomization() {
        DeviceCustomization dc = DeviceCustomization.empty();
        dc.setDeviceOverride(new DeviceCustomization.DeviceOverride("light:1", "거실 메인", "living", false, 1));
        dc.setDeviceOverride(new DeviceCustomization.DeviceOverride("light:2", "숨김등", "common", true, 2));
        dc.setHaLights(Arrays.asList(
                new DeviceCustomization.HaEntityRef("light.living_lamp", "스탠드", "living", "light"),
                new DeviceCustomization.HaEntityRef("INVALID ENTITY!!", "bad", "common", "light")
        ));
        dc.setHaCovers(Collections.singletonList(
                new DeviceCustomization.HaEntityRef("cover.living_curtain", "거실 커튼", "living", "cover")
        ));
        dc.weatherEntity = "weather.test_home";
        dc.powerSensorEntity = "sensor.total_power";
        dc.setTabOrder(Arrays.asList("energy", "lights", "climate"));
        dc.setHiddenTabs(new java.util.HashSet<String>(Arrays.asList("home", "entry")));
        dc.showElevatorCard = false;
        dc.showEntrySection = true;
        dc.showGasCard = false;
        String json = dc.toJsonString();
        DeviceCustomization restored = DeviceCustomization.fromJsonString(json);
        check(restored.getHaLights().size() == 1, "Invalid entity ID must be rejected");
        check("light.living_lamp".equals(restored.getHaLights().get(0).entityId), "HA light roundtrip");
        check("거실 메인".equals(restored.getDeviceOverride("light:1").name), "Override name roundtrip");
        check(restored.getDeviceOverride("light:2").hidden, "Override hidden roundtrip");
        check(restored.getAllWatchedHaEntities().contains("cover.living_curtain"), "Watched set must contain cover");
        check(restored.getAllWatchedHaEntities().contains("weather.test_home"), "Watched set must contain weather");
        check("home".equals(restored.getTabOrder().get(0)) && "energy".equals(restored.getTabOrder().get(1)), "tabOrder keeps home first");
        check(!restored.isTabHidden("home") && restored.isTabHidden("entry"), "home cannot be hidden, entry is hidden");
        check(!restored.showElevatorCard && restored.showEntrySection && !restored.showGasCard, "Feature toggles roundtrip");
    }

    private static void testOpenMeteoParsing() {
        check("sunny".equals(OpenMeteoWeatherClient.mapWmoToHaCondition(0, true)), "WMO 0 day -> sunny");
        check("clear-night".equals(OpenMeteoWeatherClient.mapWmoToHaCondition(0, false)), "WMO 0 night -> clear-night");
        check("rainy".equals(OpenMeteoWeatherClient.mapWmoToHaCondition(61, true)), "WMO 61 -> rainy");
        check("snowy".equals(OpenMeteoWeatherClient.mapWmoToHaCondition(73, true)), "WMO 73 -> snowy");
        check("좋음".equals(OpenMeteoWeatherClient.computeAirGrade(10, 20)), "AQI good");
        check("보통".equals(OpenMeteoWeatherClient.computeAirGrade(25, 50)), "AQI moderate");
        check("나쁨".equals(OpenMeteoWeatherClient.computeAirGrade(40, 90)), "AQI bad");
        check("매우나쁨".equals(OpenMeteoWeatherClient.computeAirGrade(80, 160)), "AQI very bad");

        String weatherJson = "{\"current\":{\"is_day\":1,\"weather_code\":2,\"temperature_2m\":21.4,"
                + "\"relative_humidity_2m\":48,\"precipitation\":0.0,\"cloud_cover\":45,\"surface_pressure\":1015,"
                + "\"wind_speed_10m\":10.8,\"wind_direction_10m\":270},"
                + "\"daily\":{\"time\":[\"2026-12-25\"],\"weather_code\":[2],\"temperature_2m_max\":[23.0],"
                + "\"temperature_2m_min\":[12.0],\"precipitation_probability_max\":[20],"
                + "\"sunrise\":[\"2026-12-25T07:45\"],\"sunset\":[\"2026-12-25T17:20\"]},"
                + "\"hourly\":{\"time\":[\"2026-12-25T00:00\",\"2026-12-25T01:00\",\"2026-12-25T02:00\",\"2026-12-25T03:00\"],"
                + "\"temperature_2m\":[14,14,15,16],\"precipitation_probability\":[10,10,20,30],"
                + "\"precipitation\":[0,0,0,0],\"weather_code\":[1,2,2,3],\"cloud_cover\":[10,30,40,70],\"wind_speed_10m\":[5,6,7,8]}}";
        String airJson = "{\"current\":{\"pm2_5\":12.4,\"pm10\":24.1}}";
        JSONObject parsed = OpenMeteoWeatherClient.parseWeatherResponse(weatherJson, airJson, "서울");
        check(parsed.optBoolean("online", false), "Parsed weather online");
        JSONObject entities = parsed.optJSONObject("entities");
        check(entities != null && entities.optJSONObject("weather.home") != null, "Synthetic weather.home present");
        check(entities.optJSONObject("sun.sun") != null, "Synthetic sun.sun present");
        check("좋음".equals(parsed.optJSONObject("current").optString("airGrade")), "Air grade parsed");
        check(parsed.optJSONObject("forecasts").optJSONArray("daily").length() == 1, "Daily forecast parsed");
        check(parsed.optJSONObject("forecasts").optJSONArray("hourly").length() == 2, "Hourly 3h cadence parsed");
        check("울산".equals(OpenMeteoWeatherClient.nearestCityLabel(35.5266772, 129.4288339, "Home")),
                "HA home coords map to nearest city label");
        check("동두천".equals(OpenMeteoWeatherClient.nearestCityLabel(37.9035, 127.0605, "Home")),
                "Dongducheon coords must not snap to Seoul");
        check("수원".equals(OpenMeteoWeatherClient.nearestCityLabel(37.2636, 127.0286, "Home")),
                "Suwon coords map to Suwon");
        check("동두천".equals(OpenMeteoWeatherClient.nearestCityLabel(38.15, 127.05, "Dongducheon-si")),
                "English Korean city fallback maps cleanly to Korean label");
        check("현재 위치".equals(OpenMeteoWeatherClient.nearestCityLabel(40.0, 20.0, "Home")),
                "Unknown location falls back to current location label");
        // Verify lunar phase reference (2026-12-24 01:28 UTC Full Moon ~= 0.50; 2000-01-06 18:14 UTC New Moon == 0.00)
        float newMoon = com.sobamemil.wallpad.ui.WallpadStateModel.lunarPhaseFractionAt(947182440000L);
        float fullMoonDec2026 = com.sobamemil.wallpad.ui.WallpadStateModel.lunarPhaseFractionAt(1798075680000L);
        check(newMoon < 0.01f, "Reference new moon must be near 0.0: " + newMoon);
        check(Math.abs(fullMoonDec2026 - 0.50f) < 0.03f, "Dec 24 2026 full moon must be near 0.50: " + fullMoonDec2026);
        com.sobamemil.wallpad.ui.WallpadStateModel.HaApplianceItem vac = new com.sobamemil.wallpad.ui.WallpadStateModel.HaApplianceItem();
        vac.domain = "vacuum"; vac.entityId = "vacuum.x60_master"; vac.name = "로봇청소기";
        check("card_vacuum.webp".equals(com.sobamemil.wallpad.ui.WallpadTabRenderer.resolveApplianceCardAsset(vac)), "Vacuum art match");
        com.sobamemil.wallpad.ui.WallpadStateModel.HaApplianceItem wash = new com.sobamemil.wallpad.ui.WallpadStateModel.HaApplianceItem();
        wash.domain = "switch"; wash.entityId = "switch.laundry_machine"; wash.name = "세탁기";
        check("card_washer.webp".equals(com.sobamemil.wallpad.ui.WallpadTabRenderer.resolveApplianceCardAsset(wash)), "Washer art match");
        com.sobamemil.wallpad.ui.WallpadStateModel.HaApplianceItem dry = new com.sobamemil.wallpad.ui.WallpadStateModel.HaApplianceItem();
        dry.domain = "switch"; dry.entityId = "switch.samsung_dryer"; dry.name = "건조기";
        check("card_dryer.webp".equals(com.sobamemil.wallpad.ui.WallpadTabRenderer.resolveApplianceCardAsset(dry)), "Dryer art match");
        com.sobamemil.wallpad.ui.WallpadStateModel.HaApplianceItem disp = new com.sobamemil.wallpad.ui.WallpadStateModel.HaApplianceItem();
        disp.domain = "switch"; disp.entityId = "switch.food_waste_disposer"; disp.name = "음식물처리기";
        check("card_disposer.webp".equals(com.sobamemil.wallpad.ui.WallpadTabRenderer.resolveApplianceCardAsset(disp)), "Disposer art match");
        wash.name = "식기세척기";
        wash.entityId = "switch.dishwasher";
        check("식기세척기".equals(WallpadTabRenderer.applianceCategory(wash)), "Dishwasher category");
        check(WallpadTabRenderer.resolveApplianceCardAsset(wash) == null, "No laundry art for dishwasher");
        wash.name = "세탁실 제습기";
        wash.entityId = "humidifier.dehumidifier";
        wash.domain = "humidifier";
        check("제습기".equals(WallpadTabRenderer.applianceCategory(wash)), "Laundry room dehumidifier");
        check(WallpadStateModel.appliancePageCount(0) == 0 && WallpadStateModel.appliancePageCount(6) == 1
                && WallpadStateModel.appliancePageCount(7) == 2 && WallpadStateModel.appliancePageCount(13) == 3, "Page boundaries");
        check(WallpadStateModel.canControlAppliance("humidifier", "off"), "Humidifier toggle");
        check(!WallpadStateModel.canControlAppliance("vacuum", "unavailable"), "Offline vacuum");
        check(!WallpadStateModel.canControlAppliance("valve", "open"), "Valve is read only");
        check("12.3 W".equals(WallpadStateModel.applianceState("sensor", "12.3", "W")), "Power units");
        check("연결 대기".equals(WallpadStateModel.applianceState("sensor", "unknown", "W")), "No units on unknown");
    }

    private static PamManager.DeviceState makeDev(String uuid, String devType, int num, String nick) {
        return new PamManager.DeviceState(uuid, devType, devType, num, nick, devType + " " + num, true);
    }

    private static void addSub(PamManager.DeviceState d, String subUuid, String sort, String val) {
        PamManager.SubState s = new PamManager.SubState(subUuid, sort, "readWrite", val, "0", "");
        d.subsByUuid.put(subUuid, s);
        d.subsBySort.put(sort, s);
    }

    private static void testPamDynamicSnapshot() {
        List<PamManager.DeviceState> list = new ArrayList<PamManager.DeviceState>();
        for (int i = 1; i <= 12; i++) {
            PamManager.DeviceState l = makeDev("l-" + i, i == 1 ? "dimmingLight" : "light", i, "");
            addSub(l, "ls-" + i, "switchBinary", i <= 3 ? "on" : "off");
            if (i == 1) addSub(l, "ld-1", "switchDimmer", "65");
            list.add(l);
        }
        PamManager.DeviceState ac = makeDev("ac-1", "systemAircon", 1, "거실 에어컨");
        addSub(ac, "ac-sw-1", "switchBinary", "on");
        addSub(ac, "ac-sp-1", "coolingSetpoint", "23");
        list.add(ac);

        PamManager.DeviceState cur = makeDev("cur-1", "curtain", 1, "거실 커튼");
        addSub(cur, "cur-c-1", "windowCovering", "open");
        addSub(cur, "cur-p-1", "position", "80");
        list.add(cur);

        PamManager.DeviceState lk = makeDev("lk-1", "doorLock", 1, "");
        addSub(lk, "lk-s-1", "doorLock", "lock");
        list.add(lk);

        for (int h = 1; h <= 6; h++) {
            PamManager.DeviceState ht = makeDev("h-" + h, "thermostat", h, "");
            addSub(ht, "hm-" + h, "thermostatMode", "off");
            addSub(ht, "hs-" + h, "thermostatSetpoint", "21");
            list.add(ht);
        }
        PamManager.DeviceState gas = makeDev("gas-1", "gasLock", 1, "");
        addSub(gas, "gas-s-1", "gasLock", "lock");
        list.add(gas);

        DeviceCustomization dc = DeviceCustomization.empty();
        dc.setDeviceOverride(new DeviceCustomization.DeviceOverride("light:2", "숨긴등", "common", true, 2));

        JSONObject snap = PamManager.buildSnapshotFromDevices(list, true, dc);
        check(snap.optJSONArray("lights").length() == 12, "All 12 dynamic lights preserved");
        check(snap.optInt("lightsOn", -1) == 2, "Hidden light excluded from lightsOn count");
        check(snap.optJSONArray("lights").optJSONObject(0).optBoolean("dimmable", false), "Dimmer detected");
        check(snap.optJSONArray("aircons").length() == 1, "Aircon detected");
        check(snap.optJSONArray("curtains").length() == 1, "Curtain detected");
        check(snap.optJSONObject("doorLock").optBoolean("locked", false), "DoorLock detected");
        check(snap.optJSONArray("heaters").length() == 6, "6 dynamic heaters detected");
        JSONObject caps = snap.optJSONObject("capabilities");
        check(!caps.optBoolean("hasFan", true), "Missing fan must report false");
        check(!caps.optBoolean("hasAirCleaner", true), "Missing airCleaner must report false");
        check(caps.optBoolean("hasGas", false), "Gas valve must report true");
    }

    private static void testAppUpdaterHelpers() throws Exception {
        check(AppUpdater.compareSemVer("1.0.0", "1.0.1") < 0, "1.0.0 < 1.0.1");
        check(AppUpdater.compareSemVer("v2.0.0", "1.9.9") > 0, "v2.0.0 > 1.9.9");
        check(AppUpdater.compareSemVer("1.2.3", "v1.2.3") == 0, "1.2.3 == v1.2.3");
        check(AppUpdater.compareSemVer("1.0.0-beta.1", "1.0.0") < 0, "pre-release < release");
        check(AppUpdater.isValidGithubRepo("org-name/repo.name_1"), "Valid repo accepted");
        check(!AppUpdater.isValidGithubRepo("https://github.com/a/b"), "Full URL rejected");

        String releaseJson = "{\"tag_name\":\"v1.4.2\",\"body\":\"Bug fixes\",\"assets\":["
                + "{\"name\":\"wallpad-home.apk\",\"size\":123456,\"browser_download_url\":\"https://github.com/o/r/releases/download/v1.4.2/wallpad-home.apk\"},"
                + "{\"name\":\"wallpad-home.apk.sha256\",\"size\":90,\"browser_download_url\":\"https://github.com/o/r/releases/download/v1.4.2/wallpad-home.apk.sha256\"}]}";
        AppUpdater.ReleaseInfo info = AppUpdater.parseReleaseJson(releaseJson);
        check(info != null && "1.4.2".equals(info.version), "Release version parsed");
        check("wallpad-home.apk".equals(info.apkName), "APK name parsed");
        check(!info.sha256Url.isEmpty(), "SHA256 URL parsed");

        File tmp = File.createTempFile("wp-sha-", ".apk");
        try {
            byte[] content = "wallpad-test-apk-payload".getBytes(StandardCharsets.UTF_8);
            FileOutputStream fos = new FileOutputStream(tmp);
            fos.write(content);
            fos.close();
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(content);
            StringBuilder hex = new StringBuilder();
            for (int i = 0; i < digest.length; i++) hex.append(String.format(Locale.US, "%02x", Integer.valueOf(digest[i] & 0xFF)));
            String shaText = hex.toString() + "  wallpad-home.apk\n";
            check(hex.toString().equals(AppUpdater.parseSha256Text(shaText, "wallpad-home.apk")), "SHA256 text parsed");
            check(AppUpdater.verifySha256(tmp, hex.toString()), "Valid SHA-256 passes");
            check(!AppUpdater.verifySha256(tmp, hex.toString().replace('a', 'b').replaceFirst("^.", "0")), "Mismatched SHA-256 fails");
        } finally {
            tmp.delete();
        }
    }

    private static void testAppUpdaterLoopbackE2E() throws Exception {
        check("sobamemil/open-wallpad".equals(Config.DEFAULT_GITHUB_REPO),
                "Config.DEFAULT_GITHUB_REPO must equal sobamemil/open-wallpad");
        check("sobamemil/open-wallpad".equals(Config.resolveGithubRepo(false, "", "")),
                "Empty pref & asset must default to DEFAULT_GITHUB_REPO");
        check("custom/fork".equals(Config.resolveGithubRepo(false, "", "custom/fork")),
                "Asset repo overrides default when pref absent");
        check("".equals(Config.resolveGithubRepo(true, "", "custom/fork")),
                "Explicitly cleared pref preserves empty repo");
        check("user/custom".equals(Config.resolveGithubRepo(true, "user/custom", "")),
                "Pref repo overrides default");

        check(AppUpdater.isAllowedLoopbackHttpUrl("http://127.0.0.1:8080/x"), "Loopback IPv4 allowed for test");
        check(!AppUpdater.isAllowedLoopbackHttpUrl("http://192.168.1.10:8080/x"), "Non-loopback LAN rejected for test");
        check(!AppUpdater.isAllowedLoopbackHttpUrl("http://example.com/x"), "Public HTTP rejected for test");
        check("릴리즈 없음 (저장소 공개 여부 확인)".equals(AppUpdater.formatCheckFailureMessage("HTTP 404")),
                "HTTP 404 message should be user-friendly");
        check("확인 실패 (timeout)".equals(AppUpdater.formatCheckFailureMessage("timeout")),
                "Non-404 error message should be concise");

        final byte[] apkPayload = "fake-wallpad-apk-binary-payload-v2".getBytes(StandardCharsets.UTF_8);
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(apkPayload);
        final StringBuilder shaHex = new StringBuilder(64);
        for (int i = 0; i < digest.length; i++) {
            shaHex.append(String.format(Locale.US, "%02x", Integer.valueOf(digest[i] & 0xFF)));
        }
        final String[] capturedApiAccept = new String[] { "" };
        final String[] capturedRedirectAccept = new String[] { "" };
        final String[] capturedUa = new String[] { "" };
        final ServerSocket server = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"));
        final int port = server.getLocalPort();
        final String baseUrl = "http://127.0.0.1:" + port;
        final String releaseJson = "{\"tag_name\":\"v2.1.0\",\"body\":\"OTA fix\",\"assets\":["
                + "{\"name\":\"wallpad-home.apk\",\"size\":" + apkPayload.length
                + ",\"browser_download_url\":\"" + baseUrl + "/dl/wallpad-home.apk\"},"
                + "{\"name\":\"wallpad-home.apk.sha256\",\"size\":90"
                + ",\"browser_download_url\":\"" + baseUrl + "/dl/wallpad-home.apk.sha256\"}]}";

        Thread srvThread = new Thread(new Runnable() {
            @Override
            public void run() {
                while (!server.isClosed()) {
                    Socket sock = null;
                    try {
                        sock = server.accept();
                        sock.setSoTimeout(3000);
                        InputStream in = sock.getInputStream();
                        StringBuilder hdr = new StringBuilder();
                        int prev = -1, cur;
                        while ((cur = in.read()) != -1) {
                            hdr.append((char) cur);
                            int len = hdr.length();
                            if (len >= 4 && hdr.charAt(len - 4) == '\r' && hdr.charAt(len - 3) == '\n'
                                    && hdr.charAt(len - 2) == '\r' && hdr.charAt(len - 1) == '\n') {
                                break;
                            }
                            if (len > 8192) break;
                            prev = cur;
                        }
                        String[] lines = hdr.toString().split("\r\n");
                        if (lines.length == 0) continue;
                        String[] reqLine = lines[0].split(" ");
                        String path = reqLine.length >= 2 ? reqLine[1] : "/";
                        String accept = "", ua = "";
                        for (int i = 1; i < lines.length; i++) {
                            int colon = lines[i].indexOf(':');
                            if (colon <= 0) continue;
                            String k = lines[i].substring(0, colon).trim().toLowerCase(Locale.US);
                            String v = lines[i].substring(colon + 1).trim();
                            if ("accept".equals(k)) accept = v;
                            if ("user-agent".equals(k)) ua = v;
                        }
                        OutputStream out = sock.getOutputStream();
                        if ("/repos/sobamemil/open-wallpad/releases/latest".equals(path)) {
                            capturedApiAccept[0] = accept;
                            capturedUa[0] = ua;
                            String resp = "HTTP/1.1 302 Found\r\nLocation: " + baseUrl + "/release-json\r\nContent-Length: 0\r\nConnection: close\r\n\r\n";
                            out.write(resp.getBytes(StandardCharsets.US_ASCII));
                        } else if ("/release-json".equals(path)) {
                            capturedRedirectAccept[0] = accept;
                            byte[] body = releaseJson.getBytes(StandardCharsets.UTF_8);
                            String resp = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: "
                                    + body.length + "\r\nConnection: close\r\n\r\n";
                            out.write(resp.getBytes(StandardCharsets.US_ASCII));
                            out.write(body);
                        } else if ("/dl/wallpad-home.apk.sha256".equals(path)) {
                            byte[] body = (shaHex.toString() + "  wallpad-home.apk\n").getBytes(StandardCharsets.UTF_8);
                            String resp = "HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: "
                                    + body.length + "\r\nConnection: close\r\n\r\n";
                            out.write(resp.getBytes(StandardCharsets.US_ASCII));
                            out.write(body);
                        } else if ("/dl/wallpad-home.apk".equals(path)) {
                            String resp = "HTTP/1.1 302 Found\r\nLocation: " + baseUrl + "/cdn/wallpad-home.apk\r\nContent-Length: 0\r\nConnection: close\r\n\r\n";
                            out.write(resp.getBytes(StandardCharsets.US_ASCII));
                        } else if ("/cdn/wallpad-home.apk".equals(path)) {
                            String resp = "HTTP/1.1 200 OK\r\nContent-Type: application/vnd.android.package-archive\r\nContent-Length: "
                                    + apkPayload.length + "\r\nConnection: close\r\n\r\n";
                            out.write(resp.getBytes(StandardCharsets.US_ASCII));
                            out.write(apkPayload);
                        } else {
                            String resp = "HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n";
                            out.write(resp.getBytes(StandardCharsets.US_ASCII));
                        }
                        out.flush();
                    } catch (Exception ignored) {
                    } finally {
                        if (sock != null) try { sock.close(); } catch (Exception ignored) {}
                    }
                }
            }
        });
        srvThread.setDaemon(true);
        srvThread.start();

        File tmpApk = File.createTempFile("wp-ota-e2e-", ".apk");
        try {
            String apiUrl = baseUrl + "/repos/sobamemil/open-wallpad/releases/latest";
            String body = AppUpdater.httpGetString(apiUrl, true, true, "OpenWallpadUpdater/1.0.0");
            check("application/vnd.github+json".equals(capturedApiAccept[0]),
                    "Accept header must be set before connect on hop 0, got: " + capturedApiAccept[0]);
            check(!"application/vnd.github+json".equals(capturedRedirectAccept[0]),
                    "API Accept header must not be forced onto redirect hop > 0");
            check("OpenWallpadUpdater/1.0.0".equals(capturedUa[0]),
                    "User-Agent header mismatch: " + capturedUa[0]);

            AppUpdater.ReleaseInfo rel = AppUpdater.parseReleaseJson(body);
            check(rel != null && "2.1.0".equals(rel.version), "Parsed redirected release JSON");
            check("wallpad-home.apk".equals(rel.apkName), "Parsed APK name");

            String shaText = AppUpdater.httpGetString(rel.sha256Url, false, true, "OpenWallpadUpdater/1.0.0");
            String expectedSha = AppUpdater.parseSha256Text(shaText, rel.apkName);
            check(shaHex.toString().equals(expectedSha), "Downloaded .sha256 matches expected digest");

            HttpURLConnection apkConn = AppUpdater.openHttpConnectionWithRedirects(
                    rel.apkUrl, false, true, "OpenWallpadUpdater/1.0.0");
            InputStream is = null;
            FileOutputStream fos = null;
            try {
                is = apkConn.getInputStream();
                fos = new FileOutputStream(tmpApk);
                byte[] buf = new byte[1024];
                int n;
                while ((n = is.read(buf)) > 0) fos.write(buf, 0, n);
                fos.flush();
            } finally {
                if (fos != null) try { fos.close(); } catch (Exception ignored) {}
                if (is != null) try { is.close(); } catch (Exception ignored) {}
                apkConn.disconnect();
            }
            check(AppUpdater.verifySha256(tmpApk, expectedSha), "Downloaded APK passed SHA-256 verification");

            boolean got404 = false;
            try {
                AppUpdater.httpGetString(baseUrl + "/missing", true, true, "OpenWallpadUpdater/1.0.0");
            } catch (Exception e) {
                got404 = "릴리즈 없음 (저장소 공개 여부 확인)".equals(AppUpdater.formatCheckFailureMessage(e.getMessage()));
            }
            check(got404, "404 response must map to helpful Korean statusMessage");
        } finally {
            tmpApk.delete();
            try { server.close(); } catch (Exception ignored) {}
        }
    }

    private static final class HttpResp {
        int code;
        String headers;
        String body;
    }

    private static HttpResp sendLoopbackHttp(int port, String method, String path, String body, String extraHeader) throws Exception {
        Socket s = new Socket("127.0.0.1", port);
        try {
            s.setSoTimeout(3000);
            byte[] bodyBytes = body == null ? new byte[0] : body.getBytes(StandardCharsets.UTF_8);
            StringBuilder req = new StringBuilder();
            req.append(method).append(' ').append(path).append(" HTTP/1.1\r\n");
            req.append("Host: 127.0.0.1:").append(port).append("\r\n");
            if (extraHeader != null && !extraHeader.isEmpty()) req.append(extraHeader).append("\r\n");
            if (bodyBytes.length > 0) {
                req.append("Content-Type: application/json\r\n");
                req.append("Content-Length: ").append(bodyBytes.length).append("\r\n");
            }
            req.append("Connection: close\r\n\r\n");
            OutputStream out = s.getOutputStream();
            out.write(req.toString().getBytes(StandardCharsets.US_ASCII));
            if (bodyBytes.length > 0) out.write(bodyBytes);
            out.flush();

            InputStream in = s.getInputStream();
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) baos.write(buf, 0, n);
            String raw = new String(baos.toByteArray(), StandardCharsets.UTF_8);
            int split = raw.indexOf("\r\n\r\n");
            HttpResp r = new HttpResp();
            r.headers = split >= 0 ? raw.substring(0, split) : raw;
            r.body = split >= 0 ? raw.substring(split + 4) : "";
            String firstLine = r.headers.split("\r\n")[0];
            r.code = Integer.parseInt(firstLine.split(" ")[1]);
            return r;
        } finally {
            s.close();
        }
    }

    private static void testLocalConfigServerE2E() throws Exception {
        final String[] pinRef = new String[] { "482917" };
        final JSONObject fakeConfig = new JSONObject()
                .put("mode", "standalone")
                .put("standalone", true)
                .put("haEnabled", false)
                .put("haToken", NetworkGuard.SECRET_MASK)
                .put("haTokenConfigured", true)
                .put("mqttPass", NetworkGuard.SECRET_MASK)
                .put("mqttPassConfigured", true)
                .put("customization", new JSONObject());

        LocalConfigServer.HostAdapter host = new LocalConfigServer.HostAdapter() {
            @Override public String getSetupPin() { return pinRef[0]; }
            @Override public String regenerateSetupPin() { pinRef[0] = "987654"; return pinRef[0]; }
            @Override public JSONObject getSafeConfigJson() { return fakeConfig; }
            @Override public boolean applyConfigUpdate(JSONObject update) {
                if (update.has("customization")) fakeConfig.put("customization", update.optJSONObject("customization"));
                return true;
            }
            @Override public JSONObject getPamDevicesJson() { return new JSONObject().put("rawDevices", new JSONArray()); }
            @Override public JSONObject getHaCatalogJson() { return new JSONObject().put("ok", true).put("domains", new JSONObject()); }
            @Override public JSONObject getUpdaterStatusJson() { return new JSONObject().put("currentVersion", "1.0.0"); }
            @Override public JSONObject checkUpdateNow() { return getUpdaterStatusJson(); }
            @Override public JSONObject startUpdateInstall() { return getUpdaterStatusJson(); }
            @Override public String getAppVersion() { return "1.0.0"; }
            @Override public String resetToDefaults() {
                pinRef[0] = "246813";
                fakeConfig.put("customization", new JSONObject());
                return pinRef[0];
            }
            @Override public JSONObject getDiagnosticsJson() {
                return new JSONObject()
                        .put("appVersion", "1.0.0")
                        .put("deviceSchemas", new JSONArray().put(new JSONObject().put("category", "light").put("commaxDevice", "light")));
            }
            @Override public JSONObject getCrashReportJson() { return new JSONObject().put("ok", true).put("hasPending", false).put("hasReport", false); }
            @Override public JSONObject sendCrashReport() { return new JSONObject().put("ok", false).put("message", "no endpoint"); }
            @Override public void clearCrashReport() {}
            @Override public String getThemePack() { return "ligne_claire"; }
            @Override public String getEffTheme() { return "day"; }
            @Override public String setCustomSetupPin(String pin) {
                String err = Config.validateCustomSetupPin(pin);
                if (err != null) return err;
                pinRef[0] = pin.trim();
                return null;
            }
            @Override public JSONObject getThemesListJson() { return new JSONObject().put("activeTheme", "ligne_claire").put("themes", new JSONArray()); }
            @Override public JSONObject uploadThemeZip(byte[] zipBytes) { return new JSONObject().put("ok", false).put("error", "stub"); }
            @Override public boolean activateThemePack(String themeId) { return "ligne_claire".equals(themeId); }
            @Override public boolean deleteThemePack(String themeId) { return false; }
            @Override public String getWebThemePaletteCss() { return LocalConfigHtml.resolveThemePaletteCss("ligne_claire", "day"); }
            @Override public JSONObject getWebThemePaletteMap() { return new JSONObject(); }
        };

        LocalConfigServer srv = new LocalConfigServer(host, InetAddress.getByName("127.0.0.1"), 0, true);
        srv.startBlockingBind();
        try {
            int port = srv.getPort();
            check(port > 0, "Ephemeral port assigned");

            // 1. GET / serves responsive HTML
            HttpResp home = sendLoopbackHttp(port, "GET", "/", null, null);
            check(home.code == 200 && home.body.contains("Open Wallpad 설정"), "GET / returns Open Wallpad UI");

            // 2. Unauthenticated API returns 401
            HttpResp unauth = sendLoopbackHttp(port, "GET", "/api/state", null, null);
            check(unauth.code == 401, "Unauthenticated /api/state returns 401");

            // 3. Door unlock / gas open paths must return 404
            check(sendLoopbackHttp(port, "POST", "/api/door/unlock", "{}", null).code == 404, "No door unlock route");
            check(sendLoopbackHttp(port, "POST", "/api/gas/open", "{}", null).code == 404, "No gas open route");

            // 4. 5x wrong PIN triggers 429 lockout, and replay even with right PIN stays 429
            for (int i = 0; i < 4; i++) {
                check(sendLoopbackHttp(port, "POST", "/api/auth", "{\"pin\":\"000000\"}", null).code == 401, "Bad PIN #" + (i + 1));
            }
            check(sendLoopbackHttp(port, "POST", "/api/auth", "{\"pin\":\"000000\"}", null).code == 429, "5th bad PIN locks out (429)");
            check(sendLoopbackHttp(port, "GET", "/api/state", null, "X-Wallpad-Pin: 482917").code == 429, "Shared lockout blocks X-Wallpad-Pin");
        } finally {
            srv.stop();
        }

        // Fresh server instance for valid PIN -> session cookie -> state -> devices -> backup check
        LocalConfigServer srv2 = new LocalConfigServer(host, InetAddress.getByName("127.0.0.1"), 0, true);
        srv2.startBlockingBind();
        try {
            int port = srv2.getPort();
            HttpResp authOk = sendLoopbackHttp(port, "POST", "/api/auth", "{\"pin\":\"482917\"}", null);
            check(authOk.code == 200, "Valid PIN authenticates");
            check(authOk.headers.contains("HttpOnly") && authOk.headers.contains("SameSite=Strict"), "Cookie has HttpOnly; SameSite=Strict");
            String cookie = "";
            for (String line : authOk.headers.split("\r\n")) {
                if (line.toLowerCase(Locale.US).startsWith("set-cookie:")) {
                    cookie = line.substring(11).trim().split(";")[0];
                }
            }
            check(!cookie.isEmpty(), "Session cookie issued");

            HttpResp state = sendLoopbackHttp(port, "GET", "/api/state", null, "Cookie: " + cookie);
            check(state.code == 200 && state.body.contains(NetworkGuard.SECRET_MASK), "Authenticated state masks secrets");

            HttpResp saveDev = sendLoopbackHttp(port, "POST", "/api/devices",
                    "{\"customization\":{\"deviceOverrides\":{\"light:1\":{\"key\":\"light:1\",\"name\":\"거실등\",\"room\":\"living\",\"hidden\":false,\"order\":1}}}}",
                    "Cookie: " + cookie);
            check(saveDev.code == 200, "POST /api/devices succeeds");
            check("거실등".equals(fakeConfig.optJSONObject("customization").optJSONObject("deviceOverrides").optJSONObject("light:1").optString("name")),
                    "Customization persisted");

            HttpResp backup = sendLoopbackHttp(port, "GET", "/api/backup", null, "Cookie: " + cookie);
            check(backup.code == 200 && !backup.body.contains("haToken") && !backup.body.contains("mqttPass"),
                    "Backup strips all secrets");

            HttpResp diag = sendLoopbackHttp(port, "GET", "/api/diagnostics", null, "Cookie: " + cookie);
            check(diag.code == 200 && diag.body.contains("deviceSchemas") && !diag.body.contains("haToken")
                    && !diag.body.contains("192.168."), "Diagnostics returns schema without secrets/IPs");

            HttpResp reset = sendLoopbackHttp(port, "POST", "/api/reset", "{}", "Cookie: " + cookie);
            check(reset.code == 200 && reset.body.contains("246813"), "POST /api/reset resets and returns new PIN");
            check(sendLoopbackHttp(port, "GET", "/api/state", null, "Cookie: " + cookie).code == 401,
                    "Old session invalidated after reset");
        } finally {
            srv2.stop();
        }
    }

    private static void testMainSwitchToggle() {
        check("off".equals(com.sobamemil.wallpad.ui.WallpadStateModel.resolveMainSwitchAction(true, true)),
                "Batch-off sends off when hasMainSwitch=true and mainOn=true");
        check("on".equals(com.sobamemil.wallpad.ui.WallpadStateModel.resolveMainSwitchAction(true, false)),
                "Batch-off release sends on when hasMainSwitch=true and mainOn=false");
        check(com.sobamemil.wallpad.ui.WallpadStateModel.resolveMainSwitchAction(false, true) == null,
                "Missing mainSwitch must return null action");
        check("일괄 소등".equals(com.sobamemil.wallpad.ui.WallpadStateModel.mainSwitchButtonLabel(true)),
                "Button label when mainOn=true");
        check("소등 해제".equals(com.sobamemil.wallpad.ui.WallpadStateModel.mainSwitchButtonLabel(false)),
                "Button label when mainOn=false");

        JSONObject withoutMain = PamManager.buildSnapshotFromDevices(
                Collections.<PamManager.DeviceState>emptyList(), true, DeviceCustomization.empty());
        check(!withoutMain.optJSONObject("capabilities").optBoolean("hasMainSwitch", true),
                "hasMainSwitch must be false when absent");

        PamManager.DeviceState ms = makeDev("ms-1", "mainSwitch", 1, "일괄소등");
        addSub(ms, "ms-sw-1", "switchBinary", "on");
        JSONObject withMain = PamManager.buildSnapshotFromDevices(
                Collections.singletonList(ms), true, DeviceCustomization.empty());
        check(withMain.optJSONObject("capabilities").optBoolean("hasMainSwitch", false),
                "hasMainSwitch must be true when present");
    }

    private static void testSecurityHardeningInvariants() throws Exception {
        // B2: Private broker host check & TOCTOU-free InetAddress resolution
        check(NetworkGuard.resolveAllowedPrivateBrokerAddress("192.168.1.10") != null, "LAN IPv4 broker resolves");
        check(NetworkGuard.resolveAllowedPrivateBrokerAddress("8.8.8.8") == null, "Public broker returns null InetAddress");
        check(NetworkGuard.isAllowedPrivateBrokerHost("192.168.1.10"), "LAN IPv4 broker allowed");
        check(NetworkGuard.isAllowedPrivateBrokerHost("10.0.0.5"), "10.x broker allowed");
        check(!NetworkGuard.isAllowedPrivateBrokerHost("8.8.8.8"), "Public broker 8.8.8.8 rejected");
        check(!NetworkGuard.isAllowedPrivateBrokerHost("1.1.1.1"), "Public broker 1.1.1.1 rejected");
        check(!NetworkGuard.isAllowedPrivateBrokerHost("broker.hivemq.com"), "Public broker domain rejected");
        check(NetworkGuard.isAllowedMqttConfigHost("core-mosquitto"), "Single-label HA add-on broker allowed at config");
        check(!NetworkGuard.isAllowedMqttConfigHost("broker.example.com"), "Multi-label public domain rejected at config");

        // N1: LocalConfigServer pure subnet & eth0 isolation check
        String[][] otherSubnets = new String[][] { new String[] { "10.20.30.10", "24" } };
        check(LocalConfigServer.isRemoteAllowed("192.168.1.42", "192.168.1.5", 24, otherSubnets),
                "wlan0 subnet peer allowed");
        check(!LocalConfigServer.isRemoteAllowed("10.20.30.55", "192.168.1.5", 24, otherSubnets),
                "eth0 apartment intranet peer rejected");
        check(!LocalConfigServer.isRemoteAllowed("8.8.8.8", "192.168.1.5", 24, otherSubnets),
                "Public IP rejected");

        // N3: Host-change secret clearing helper
        check(Config.shouldClearSecretOnHostChange("http://192.168.1.10:8123", "http://192.168.1.20:8123", "", true),
                "HA host change with empty token must clear stored token");
        check(Config.shouldClearSecretOnHostChange("http://192.168.1.10:8123", "http://192.168.1.20:8123", NetworkGuard.SECRET_MASK, true),
                "HA host change with masked token must clear stored token");
        check(!Config.shouldClearSecretOnHostChange("http://192.168.1.10:8123", "http://192.168.1.20:8123", "fresh-token", true),
                "HA host change with fresh token must keep incoming token");
        check(!Config.shouldClearSecretOnHostChange("http://192.168.1.10:8123", "http://192.168.1.10:8123", "", true),
                "Same HA host with empty token preserves existing token");
        check(Config.shouldClearSecretOnHostChange("192.168.1.10", "192.168.1.99", "", false),
                "MQTT host change with empty pass must clear stored pass");

        // N3: DNS-rebinding Host header rejection on live loopback server
        check(LocalConfigServer.isAllowedHostHeader("127.0.0.1:8090", "127.0.0.1", 8090), "Loopback Host allowed");
        check(!LocalConfigServer.isAllowedHostHeader("evil.rebind.example:8090", "127.0.0.1", 8090), "Rebinding Host rejected");
        LocalConfigServer.HostAdapter host = new LocalConfigServer.HostAdapter() {
            @Override public String getSetupPin() { return "482917"; }
            @Override public String regenerateSetupPin() { return "987654"; }
            @Override public JSONObject getSafeConfigJson() { return new JSONObject(); }
            @Override public boolean applyConfigUpdate(JSONObject update) { return true; }
            @Override public JSONObject getPamDevicesJson() { return new JSONObject(); }
            @Override public JSONObject getHaCatalogJson() { return new JSONObject(); }
            @Override public JSONObject getUpdaterStatusJson() { return new JSONObject(); }
            @Override public JSONObject checkUpdateNow() { return new JSONObject(); }
            @Override public JSONObject startUpdateInstall() { return new JSONObject(); }
            @Override public String getAppVersion() { return "1.0.0"; }
            @Override public String resetToDefaults() { return "246813"; }
            @Override public JSONObject getDiagnosticsJson() { return new JSONObject(); }
            @Override public JSONObject getCrashReportJson() { return new JSONObject().put("ok", true).put("hasPending", false).put("hasReport", false); }
            @Override public JSONObject sendCrashReport() { return new JSONObject().put("ok", false).put("message", "no endpoint"); }
            @Override public void clearCrashReport() {}
            @Override public String getThemePack() { return "ligne_claire"; }
            @Override public String getEffTheme() { return "night"; }
            @Override public String setCustomSetupPin(String pin) { return Config.validateCustomSetupPin(pin); }
            @Override public JSONObject getThemesListJson() { return new JSONObject().put("activeTheme", "ligne_claire").put("themes", new JSONArray()); }
            @Override public JSONObject uploadThemeZip(byte[] zipBytes) { return new JSONObject().put("ok", false).put("error", "stub"); }
            @Override public boolean activateThemePack(String themeId) { return "ligne_claire".equals(themeId); }
            @Override public boolean deleteThemePack(String themeId) { return false; }
            @Override public String getWebThemePaletteCss() { return LocalConfigHtml.resolveThemePaletteCss("ligne_claire", "night"); }
            @Override public JSONObject getWebThemePaletteMap() { return new JSONObject(); }
        };
        LocalConfigServer srv = new LocalConfigServer(host, InetAddress.getByName("127.0.0.1"), 0, true);
        srv.startBlockingBind();
        try {
            int port = srv.getPort();
            // Trigger 5-strike lockout, then verify clearAuthStateAndLockout() restores access
            for (int i = 0; i < 5; i++) sendLoopbackHttp(port, "POST", "/api/auth", "{\"pin\":\"000000\"}", null);
            check(sendLoopbackHttp(port, "POST", "/api/auth", "{\"pin\":\"482917\"}", null).code == 429, "Locked out before clear");
            srv.clearAuthStateAndLockout();
            check(sendLoopbackHttp(port, "POST", "/api/auth", "{\"pin\":\"482917\"}", null).code == 200, "Lockout cleared cleanly");

            Socket s = new Socket("127.0.0.1", port);
            try {
                s.setSoTimeout(3000);
                String req = "GET / HTTP/1.1\r\nHost: evil.rebind.example:" + port + "\r\nConnection: close\r\n\r\n";
                s.getOutputStream().write(req.getBytes(StandardCharsets.US_ASCII));
                s.getOutputStream().flush();
                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                byte[] buf = new byte[1024];
                int n;
                while ((n = s.getInputStream().read(buf)) > 0) baos.write(buf, 0, n);
                String resp = new String(baos.toByteArray(), StandardCharsets.UTF_8);
                check(resp.startsWith("HTTP/1.1 403 "), "Live DNS-rebinding Host header must return 403, got: " + resp.split("\r\n")[0]);
            } finally {
                s.close();
            }
        } finally {
            srv.stop();
        }
    }

    private static HttpResp sendRawPost(int port, String path, String contentType, String extraHeader, String body) throws Exception {
        Socket s = new Socket("127.0.0.1", port);
        try {
            s.setSoTimeout(3000);
            byte[] b = body == null ? new byte[0] : body.getBytes(StandardCharsets.UTF_8);
            StringBuilder req = new StringBuilder();
            req.append("POST ").append(path).append(" HTTP/1.1\r\n");
            req.append("Host: 127.0.0.1:").append(port).append("\r\n");
            if (contentType != null) req.append("Content-Type: ").append(contentType).append("\r\n");
            if (extraHeader != null && !extraHeader.isEmpty()) req.append(extraHeader).append("\r\n");
            req.append("Content-Length: ").append(b.length).append("\r\n");
            req.append("Connection: close\r\n\r\n");
            OutputStream out = s.getOutputStream();
            out.write(req.toString().getBytes(StandardCharsets.US_ASCII));
            if (b.length > 0) out.write(b);
            out.flush();
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = s.getInputStream().read(buf)) > 0) baos.write(buf, 0, n);
            String raw = new String(baos.toByteArray(), StandardCharsets.UTF_8);
            int split = raw.indexOf("\r\n\r\n");
            HttpResp r = new HttpResp();
            r.headers = split >= 0 ? raw.substring(0, split) : raw;
            r.body = split >= 0 ? raw.substring(split + 4) : "";
            r.code = Integer.parseInt(r.headers.split("\r\n")[0].split(" ")[1]);
            return r;
        } finally {
            s.close();
        }
    }

    private static void testRedTeamSecurityFixes() throws Exception {
        // H1: 6-8 digit PIN validation
        check(Config.validateCustomSetupPin("4829") != null, "4-digit PIN must be rejected");
        check(Config.validateCustomSetupPin("000000") != null, "Identical 6-digit PIN must be rejected");
        check(Config.validateCustomSetupPin("123456") != null, "Ascending 6-digit PIN must be rejected");
        check(Config.validateCustomSetupPin("654321") != null, "Descending 6-digit PIN must be rejected");
        check(Config.validateCustomSetupPin("123456789") != null, "9-digit PIN must be rejected");
        check(Config.validateCustomSetupPin("482917") == null, "Strong 6-digit PIN accepted");
        check(Config.validateCustomSetupPin("48291735") == null, "Strong 8-digit PIN accepted");

        // H1: remoteDoorUnlockEnabled must NOT be writable via Web API
        check(!Config.isWebWritableConfigKey("remoteDoorUnlockEnabled"),
                "remoteDoorUnlockEnabled must never be Web API writable");

        // H1: Exponential lockout math
        check(LocalConfigServer.computeLockoutDurationMs(4) == 0L, "4 fails = no lockout");
        check(LocalConfigServer.computeLockoutDurationMs(5) == 5L * 60L * 1000L, "5 fails = 5 min");
        check(LocalConfigServer.computeLockoutDurationMs(10) == 15L * 60L * 1000L, "10 fails = 15 min");
        check(LocalConfigServer.computeLockoutDurationMs(15) == 60L * 60L * 1000L, "15 fails = 60 min");
        check(LocalConfigServer.computeLockoutDurationMs(20) == Long.MAX_VALUE, "20+ fails = hard lock");

        // H1: CSRF DoS protection BEFORE touching PIN counter
        LocalConfigServer.HostAdapter host = new LocalConfigServer.HostAdapter() {
            @Override public String getSetupPin() { return "482917"; }
            @Override public String regenerateSetupPin() { return "987654"; }
            @Override public JSONObject getSafeConfigJson() { return new JSONObject(); }
            @Override public boolean applyConfigUpdate(JSONObject update) { return true; }
            @Override public JSONObject getPamDevicesJson() { return new JSONObject(); }
            @Override public JSONObject getHaCatalogJson() { return new JSONObject(); }
            @Override public JSONObject getUpdaterStatusJson() { return new JSONObject(); }
            @Override public JSONObject checkUpdateNow() { return new JSONObject(); }
            @Override public JSONObject startUpdateInstall() { return new JSONObject(); }
            @Override public String getAppVersion() { return "1.0.0"; }
            @Override public String resetToDefaults() { return "246813"; }
            @Override public JSONObject getDiagnosticsJson() { return new JSONObject(); }
            @Override public JSONObject getCrashReportJson() { return new JSONObject().put("ok", true).put("hasPending", false).put("hasReport", false); }
            @Override public JSONObject sendCrashReport() { return new JSONObject().put("ok", false).put("message", "no endpoint"); }
            @Override public void clearCrashReport() {}
            @Override public String getThemePack() { return "ligne_claire"; }
            @Override public String getEffTheme() { return "day"; }
            @Override public String setCustomSetupPin(String pin) { return Config.validateCustomSetupPin(pin); }
            @Override public JSONObject getThemesListJson() { return new JSONObject().put("activeTheme", "ligne_claire").put("themes", new JSONArray()); }
            @Override public JSONObject uploadThemeZip(byte[] zipBytes) { return new JSONObject().put("ok", false).put("error", "stub"); }
            @Override public boolean activateThemePack(String themeId) { return "ligne_claire".equals(themeId); }
            @Override public boolean deleteThemePack(String themeId) { return false; }
            @Override public String getWebThemePaletteCss() { return LocalConfigHtml.resolveThemePaletteCss("ligne_claire", "day"); }
            @Override public JSONObject getWebThemePaletteMap() { return new JSONObject(); }
        };
        LocalConfigServer srv = new LocalConfigServer(host, InetAddress.getByName("127.0.0.1"), 0, true);
        srv.startBlockingBind();
        try {
            int port = srv.getPort();
            // Send 10 CSRF attacks (text/plain, cross-site Sec-Fetch-Site, foreign Origin)
            for (int i = 0; i < 4; i++) {
                check(sendRawPost(port, "/api/auth", "text/plain", null, "{\"pin\":\"000000\"}").code == 415,
                        "text/plain simple POST must return 415");
                check(sendRawPost(port, "/api/auth", "application/json", "Sec-Fetch-Site: cross-site", "{\"pin\":\"000000\"}").code == 403,
                        "cross-site Sec-Fetch-Site must return 403");
                check(sendRawPost(port, "/api/auth", "application/json", "Origin: https://evil.example", "{\"pin\":\"000000\"}").code == 403,
                        "foreign Origin must return 403");
            }
            // Valid same-origin POST must STILL succeed (CSRF did not increment PIN counter!)
            check(sendRawPost(port, "/api/auth", "application/json",
                    "Origin: http://127.0.0.1:" + port + "\r\nSec-Fetch-Site: same-origin",
                    "{\"pin\":\"482917\"}").code == 200,
                    "Valid PIN after blocked CSRF attempts must still return 200");

            // Request smuggling: Transfer-Encoding + Content-Length must immediately return 400
            check(sendRawPost(port, "/api/auth", "application/json",
                    "Transfer-Encoding: chunked",
                    "{\"pin\":\"482917\"}").code == 400,
                    "Transfer-Encoding + Content-Length must return 400 immediately");

            // Duplicate conflicting Content-Length must immediately return 400
            Socket smuggleSock = new Socket("127.0.0.1", port);
            try {
                smuggleSock.setSoTimeout(1500);
                String rawReq = "POST /api/auth HTTP/1.1\r\n"
                        + "Host: 127.0.0.1:" + port + "\r\n"
                        + "Content-Type: application/json\r\n"
                        + "Content-Length: 2\r\n"
                        + "Content-Length: 16\r\n"
                        + "Connection: close\r\n\r\n{}";
                smuggleSock.getOutputStream().write(rawReq.getBytes(StandardCharsets.US_ASCII));
                smuggleSock.getOutputStream().flush();
                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                byte[] buf = new byte[1024];
                int n;
                while ((n = smuggleSock.getInputStream().read(buf)) > 0) baos.write(buf, 0, n);
                String resp = new String(baos.toByteArray(), StandardCharsets.UTF_8);
                check(resp.startsWith("HTTP/1.1 400 "),
                        "Conflicting Content-Length must return 400, got: " + resp.split("\r\n")[0]);
            } finally {
                smuggleSock.close();
            }

            // Slowloris per-IP cap: excess partial sockets closed immediately, legitimate GET / succeeds after release
            List<Socket> held = new ArrayList<Socket>();
            try {
                for (int i = 0; i < LocalConfigServer.MAX_CONCURRENT_PER_IP; i++) {
                    Socket s = new Socket("127.0.0.1", port);
                    s.setSoTimeout(1000);
                    s.getOutputStream().write(("GET / HTTP/1.1\r\nHost: 127.0.0.1:" + port + "\r\n").getBytes(StandardCharsets.US_ASCII));
                    s.getOutputStream().flush();
                    held.add(s);
                }
                Thread.sleep(100L);
                check(srv.getActiveConnectionsForIp("127.0.0.1") == LocalConfigServer.MAX_CONCURRENT_PER_IP,
                        "Per-IP active connection counter should track capped partial sockets");
                Socket excess = new Socket("127.0.0.1", port);
                try {
                    excess.setSoTimeout(1000);
                    int b = excess.getInputStream().read();
                    check(b == -1, "Excess connection beyond per-IP cap must be closed immediately");
                } finally {
                    excess.close();
                }
            } finally {
                for (Socket s : held) {
                    try { s.close(); } catch (Exception ignored) {}
                }
            }
            Thread.sleep(150L);
            check(srv.getActiveConnectionsForIp("127.0.0.1") == 0,
                    "Per-IP active connection counter must return to 0 after close");
            check(sendLoopbackHttp(port, "GET", "/", null, null).code == 200,
                    "Legitimate GET / must succeed cleanly after Slowloris drop");
        } finally {
            srv.stop();
        }

        // H4: AppUpdater must fail closed when .sha256 asset is missing
        AppUpdater.ReleaseInfo noSha = new AppUpdater.ReleaseInfo(
                "v1.5.0", "1.5.0",
                "https://github.com/o/r/releases/download/v1.5.0/wallpad-home.apk",
                "wallpad-home.apk", "", "notes", 1000L);
        AppUpdater.ReleaseInfo badShaHost = new AppUpdater.ReleaseInfo(
                "v1.5.0", "1.5.0",
                "https://github.com/o/r/releases/download/v1.5.0/wallpad-home.apk",
                "wallpad-home.apk", "https://evil.example/wallpad-home.apk.sha256", "notes", 1000L);
        AppUpdater.ReleaseInfo goodSha = new AppUpdater.ReleaseInfo(
                "v1.5.0", "1.5.0",
                "https://github.com/o/r/releases/download/v1.5.0/wallpad-home.apk",
                "wallpad-home.apk",
                "https://github.com/o/r/releases/download/v1.5.0/wallpad-home.apk.sha256",
                "notes", 1000L);
        check(!AppUpdater.isReleaseIntegrityReady(noSha), "Missing .sha256 must fail closed");
        check(!AppUpdater.isReleaseIntegrityReady(badShaHost), "Non-GitHub .sha256 host must fail closed");
        check(AppUpdater.isReleaseIntegrityReady(goodSha), "Valid GitHub .sha256 asset accepted");

        // H5: ElevatorClient smart adaptive polling + moving tracking + exponential failure backoff
        check(ElevatorClient.computePollIntervalMs(true, false, 0) == 2000L, "Active call = 2s");
        check(ElevatorClient.computePollIntervalMs(true, true, 0) == 2000L, "Active call overrides standby = 2s");
        check(ElevatorClient.computePollIntervalMs(false, true, false, 0, true) == 3000L, "Moving awake = 3s");
        check(ElevatorClient.computePollIntervalMs(false, true, true, 0, true) == 3000L, "Moving overrides standby = 3s");
        check(ElevatorClient.computePollIntervalMs(false, true, true, 1, true) == 10000L, "Failure backoff overrides moving = 10s");
        check(ElevatorClient.computePollIntervalMs(false, false, 0) == 5000L, "Awake idle = 5s");
        check(ElevatorClient.computePollIntervalMs(false, true, 0) == 10000L, "Standby idle = 10s");
        check(ElevatorClient.computePollIntervalMs(false, false, 1) == 10000L, "1 failure = 10s backoff");
        check(ElevatorClient.computePollIntervalMs(false, false, 2) == 30000L, "2 failures = 30s backoff");
        check(ElevatorClient.computePollIntervalMs(false, false, 3) == 60000L, "3 failures = 60s backoff");
        check(ElevatorClient.computePollIntervalMs(false, false, 4) == 180000L, "4 failures = 180s backoff");
        check(ElevatorClient.computePollIntervalMs(false, false, 5) == 300000L, "5+ failures = 300s backoff");
        check(ElevatorClient.computePollIntervalMs(false, false, 0, false) == 300000L, "Hidden elevator card pauses idle poll (300s)");
        check(ElevatorClient.computePollIntervalMs(true, false, 0, false) == 2000L, "Active call still polls at 2s even when card hidden");

        // AppUpdater signer DER SHA-256 verification
        byte[] certA = "mock-cert-der-signer-A".getBytes(StandardCharsets.UTF_8);
        byte[] certACopy = "mock-cert-der-signer-A".getBytes(StandardCharsets.UTF_8);
        byte[] certB = "mock-cert-der-signer-B".getBytes(StandardCharsets.UTF_8);
        check(AppUpdater.verifySignerDigestMatch(certA, certACopy), "Identical signer DER must pass");
        check(!AppUpdater.verifySignerDigestMatch(certA, certB), "Mismatched signer DER must fail");
        check(!AppUpdater.verifySignerDigestMatch(certA, null), "Null candidate signer DER must fail");
        check(!AppUpdater.verifySignerDigestMatch(new byte[0], certA), "Empty installed signer DER must fail");

        // Config lobbyHosts allowlist validation
        List<String> emptyLobby = Config.parseLobbyHosts("");
        check(!Config.isAllowedLobbyHost(emptyLobby, "10.1.1.17"), "Empty lobbyHosts must reject all IPs");
        List<String> parsedLobby = Config.parseLobbyHosts("10.1.1.17, 10.1.1.18, 192.168.0.5, 10.0.0.1, 10.0.0.2, 10.1.1.17");
        check(parsedLobby.size() == 2, "Only unique valid 10.x lobby IPs kept");
        check(Config.isAllowedLobbyHost(parsedLobby, "10.1.1.17"), "Allowlisted 10.1.1.17 accepted");
        check(!Config.isAllowedLobbyHost(parsedLobby, "10.1.1.99"), "Unlisted 10.1.1.99 rejected");
        check(!Config.isAllowedLobbyHost(parsedLobby, "192.168.0.5"), "Non-10.x IP rejected");
        List<String> jsonLobby = Config.parseLobbyHosts(new JSONArray().put("10.2.3.4").put("8.8.8.8"));
        check(jsonLobby.size() == 1 && Config.isAllowedLobbyHost(jsonLobby, "10.2.3.4"), "JSON array lobbyHosts parsed");
    }

    private static void testWallpadDriverAbstraction() throws Exception {
        check("commax".equals(WallpadDriverFactory.selectDriverId(true, false)), "PAM package selects commax");
        check("commax".equals(WallpadDriverFactory.selectDriverId(false, true)), "Readable DB selects commax");
        check("commax".equals(WallpadDriverFactory.selectDriverId(true, true)), "Both present selects commax");
        check("generic".equals(WallpadDriverFactory.selectDriverId(false, false)), "Neither present selects generic");

        WallpadDriver generic = new GenericTabletDriver();
        check("generic".equals(generic.getDriverId()), "Generic driver id");
        check("Generic".equals(generic.getVendorName()), "Generic vendor name");
        check("".equals(generic.getVendorLabelKo()), "Generic ko label empty");
        check("Android Tablet".equals(generic.getModelLabel()), "Generic model label");
        check(!generic.hasNativeVendorHome(), "Generic has no native vendor home");
        check(!generic.hasNativeCctv(), "Generic has no native CCTV");
        check(!generic.isConnected(), "Generic not connected");
        generic.setCustomization(DeviceCustomization.empty());
        generic.addListener(null);
        generic.start();
        generic.loadDevices();
        generic.stop();
        check(generic.getAllDevices().isEmpty(), "Generic devices empty");
        check(generic.getDevicesByCategory("light").isEmpty(), "Generic lights empty");
        check(generic.findDevice("light", 1) == null, "Generic findDevice null");
        check(generic.getDeviceByUuid("x") == null, "Generic getDeviceByUuid null");
        check(!generic.sendCommand("r", "s", "switchBinary", "on"), "Generic sendCommand false");
        check(!generic.sendByDevice("light", 1, "switchBinary", "on"), "Generic sendByDevice false");
        check(!generic.sendByCategory("light", 1, "on", "switchBinary"), "Generic sendByCategory false");
        check(generic.buildDiagnosticsSchema().length() == 0, "Generic diagnostics schema empty");

        JSONObject snap = generic.buildUiSnapshot();
        check(!snap.optBoolean("pamBound", true), "Generic snapshot pamBound false");
        check(snap.optJSONArray("lights").length() == 0, "Generic snapshot lights empty");
        check(snap.optJSONArray("rawDevices").length() == 0, "Generic snapshot rawDevices empty");
        JSONObject caps = snap.optJSONObject("capabilities");
        check(caps != null, "Generic snapshot capabilities present");
        String[] capKeys = {
                "hasLights", "hasDimmers", "hasMainSwitch", "hasHeaters", "hasAircons",
                "hasCurtains", "hasDoorLock", "hasFan", "hasAirCleaner", "hasGas",
                "hasOutlets", "hasAirQuality", "hasSecurityZones", "hasAwayMode", "hasPreventMode"
        };
        for (int i = 0; i < capKeys.length; i++) {
            check(!caps.optBoolean(capKeys[i], true), "Generic cap must be false: " + capKeys[i]);
        }

        // Responsive viewport scaling for non-1920x1080 wallpads and Android tablets
        MainActivity.ViewportLayout vp1080 = MainActivity.computeViewportLayout(1920, 1080);
        check(vp1080.isNative1080p(), "1920x1080 must stay exact 1:1 native");
        MainActivity.ViewportLayout vp1280 = MainActivity.computeViewportLayout(1280, 800);
        check(Math.abs(vp1280.scale - (1280f / 1920f)) < 0.001f && vp1280.offsetX == 0 && vp1280.offsetY == 40,
                "1280x800 must fit width with 40px vertical letterbox");
        MainActivity.ViewportLayout vp1024 = MainActivity.computeViewportLayout(1024, 600);
        check(Math.abs(vp1024.scale - (1024f / 1920f)) < 0.001f && vp1024.offsetX == 0 && vp1024.offsetY == 12,
                "1024x600 must fit width with 12px vertical letterbox");
        MainActivity.ViewportLayout vp2560 = MainActivity.computeViewportLayout(2560, 1600);
        check(Math.abs(vp2560.scale - (2560f / 1920f)) < 0.001f && vp2560.offsetX == 0 && vp2560.offsetY == 80,
                "2560x1600 must scale up proportionally with 80px vertical letterbox");

        // Dynamic capability-driven Home card planner (zero unsupported cards)
        List<String> fullLeft = com.sobamemil.wallpad.ui.WallpadStateModel.planHomeBottomLeftCards(
                true, true, true, true, true, true, true);
        check(fullLeft.size() == 2 && "elevator".equals(fullLeft.get(0)) && "safety_entry".equals(fullLeft.get(1)),
                "Full Commax should show elevator + safety_entry");

        List<String> noEvLeft = com.sobamemil.wallpad.ui.WallpadStateModel.planHomeBottomLeftCards(
                true, false, true, false, true, true, true);
        check(noEvLeft.size() == 1 && "safety_entry".equals(noEvLeft.get(0)),
                "Commax without elevator/gas should expand safety_entry only");

        List<String> tabletStandaloneLeft = com.sobamemil.wallpad.ui.WallpadStateModel.planHomeBottomLeftCards(
                true, false, true, false, true, false, false);
        check(tabletStandaloneLeft.size() == 1 && "forecast".equals(tabletStandaloneLeft.get(0)),
                "Generic tablet without climate should fill bottom-left with live forecast");

        List<String> commaxNoCurtainRight = com.sobamemil.wallpad.ui.WallpadStateModel.planHomeBottomRightCards(
                true, false, false, true, true, false, false);
        check(commaxNoCurtainRight.size() == 2
                        && "indoor_air".equals(commaxNoCurtainRight.get(0))
                        && "power_modes".equals(commaxNoCurtainRight.get(1)),
                "Commax without curtains/appliances must reflow to 2 cards with no empty placeholder");

        List<String> tabletStandaloneRight = com.sobamemil.wallpad.ui.WallpadStateModel.planHomeBottomRightCards(
                false, false, false, false, false, false, true);
        check(tabletStandaloneRight.size() == 1 && "outdoor_air".equals(tabletStandaloneRight.get(0)),
                "Generic standalone tablet must fill bottom-right with live outdoor_air without duplicating forecast");
    }
}
