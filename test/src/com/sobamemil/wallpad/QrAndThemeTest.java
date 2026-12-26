package com.sobamemil.wallpad;

import com.sobamemil.wallpad.ui.QrCodeEncoder;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;

/**
 * Unit + loopback E2E tests for QrCodeEncoder, Web Setup UI theme sync, and custom PIN validation.
 */
public class QrAndThemeTest {
    private static int passed = 0;
    private static int failed = 0;

    private interface TestBody { void run() throws Exception; }

    public static void main(String[] args) {
        test("QrCodeEncoder produces valid V2/V3 matrix with finders, timing, dark module", new TestBody() {
            @Override public void run() { testQrMatrixStructure(); }
        });
        test("LocalConfigHtml theme palette sync day/night & unknown fallback", new TestBody() {
            @Override public void run() { testThemePaletteSync(); }
        });
        test("Config custom PIN validation & POST /api/pin/custom loopback E2E", new TestBody() {
            @Override public void run() throws Exception { testCustomPinAndEndpoint(); }
        });
        System.out.println("QrAndThemeTest run: " + (passed + failed) + ", passed: " + passed + ", failed: " + failed);
        if (failed > 0) System.exit(1);
    }

    private static void test(String name, TestBody body) {
        try { body.run(); passed++; System.out.println("PASS: " + name); }
        catch (Throwable t) { failed++; System.out.println("FAIL: " + name + " -> " + t); t.printStackTrace(System.out); }
    }

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }

    private static void assertFinder(boolean[][] m, int top, int left) {
        for (int dr = 0; dr < 7; dr++) {
            for (int dc = 0; dc < 7; dc++) {
                boolean expected = dr == 0 || dr == 6 || dc == 0 || dc == 6
                        || (dr >= 2 && dr <= 4 && dc >= 2 && dc <= 4);
                check(m[top + dr][left + dc] == expected,
                        "Finder mismatch at (" + (top + dr) + "," + (left + dc) + ")");
            }
        }
    }

    private static void testQrMatrixStructure() {
        String url = "http://192.168.1.10:8090";
        boolean[][] m1 = QrCodeEncoder.encode(url, QrCodeEncoder.EcLevel.M);
        boolean[][] m2 = QrCodeEncoder.encode(url, QrCodeEncoder.EcLevel.M);
        int n = m1.length;
        check(n == 25 || n == 29 || n == 33, "Expected V2/V3/V4 size, got " + n);
        assertFinder(m1, 0, 0);
        assertFinder(m1, 0, n - 7);
        assertFinder(m1, n - 7, 0);
        for (int i = 8; i < n - 8; i++) {
            check(m1[6][i] == (i % 2 == 0), "Horizontal timing mismatch at " + i);
            check(m1[i][6] == (i % 2 == 0), "Vertical timing mismatch at " + i);
        }
        check(m1[n - 8][8], "Dark module must be set");
        for (int r = 0; r < n; r++) check(Arrays.equals(m1[r], m2[r]), "QR output must be deterministic");
        // Verify longer URL fits cleanly (Version 3/4)
        boolean[][] longQr = QrCodeEncoder.encode("http://192.168.255.254:8090/setup?mode=test", QrCodeEncoder.EcLevel.M);
        check(longQr.length >= 29 && longQr.length <= 33, "Long URL fits in V3/V4");
    }

    private static void testThemePaletteSync() {
        String day = LocalConfigHtml.resolveThemePaletteCss("ligne_claire", "day");
        String night = LocalConfigHtml.resolveThemePaletteCss("ligne_claire", "night");
        String fallback = LocalConfigHtml.resolveThemePaletteCss("future_unknown_pack", "day");
        check(day.contains("#f4efe3") && day.contains("#fffdf7"), "Day palette tokens present");
        check(night.contains("#0f172a") && night.contains("#1b263b"), "Night palette tokens present");
        check(!day.equals(night), "Day and night palettes must differ");
        check(day.equals(fallback), "Unknown themePack falls back cleanly");
        String htmlNight = LocalConfigHtml.renderIndexHtml("1.0.0", "ligne_claire", "night");
        check(htmlNight.contains("#0f172a"), "Rendered night HTML injects night CSS variables");
    }

    private static void testCustomPinAndEndpoint() throws Exception {
        check(Config.validateCustomSetupPin("1234") != null, "1234 rejected");
        check(Config.validateCustomSetupPin("123456") != null, "123456 rejected");
        check(Config.validateCustomSetupPin("654321") != null, "654321 rejected");
        check(Config.validateCustomSetupPin("000000") != null, "000000 rejected");
        check(Config.validateCustomSetupPin("11111") != null, "11111 rejected");
        check(Config.validateCustomSetupPin("abc123") != null, "abc123 rejected");
        check(Config.validateCustomSetupPin("12345") != null, "12345 (5 digits) rejected");
        check(Config.validateCustomSetupPin("123456789") != null, "123456789 (9 digits) rejected");
        check(Config.validateCustomSetupPin("4829") != null, "4829 (4 digits) rejected");
        check(Config.validateCustomSetupPin("592014") == null, "592014 accepted");
        check(Config.validateCustomSetupPin("48291735") == null, "48291735 (8 digits) accepted");

        final String[] pinRef = new String[] { "482917" };
        LocalConfigServer.HostAdapter host = new LocalConfigServer.HostAdapter() {
            @Override public String getSetupPin() { return pinRef[0]; }
            @Override public String regenerateSetupPin() { pinRef[0] = "937152"; return pinRef[0]; }
            @Override public org.json.JSONObject getSafeConfigJson() { return new org.json.JSONObject(); }
            @Override public boolean applyConfigUpdate(org.json.JSONObject u) { return true; }
            @Override public org.json.JSONObject getPamDevicesJson() { return new org.json.JSONObject(); }
            @Override public org.json.JSONObject getHaCatalogJson() { return new org.json.JSONObject(); }
            @Override public org.json.JSONObject getUpdaterStatusJson() { return new org.json.JSONObject(); }
            @Override public org.json.JSONObject checkUpdateNow() { return new org.json.JSONObject(); }
            @Override public org.json.JSONObject startUpdateInstall() { return new org.json.JSONObject(); }
            @Override public String getAppVersion() { return "1.0.0"; }
            @Override public String resetToDefaults() { pinRef[0] = "246813"; return pinRef[0]; }
            @Override public org.json.JSONObject getDiagnosticsJson() { return new org.json.JSONObject(); }
            @Override public org.json.JSONObject getCrashReportJson() { return new org.json.JSONObject(); }
            @Override public org.json.JSONObject sendCrashReport() { return new org.json.JSONObject(); }
            @Override public void clearCrashReport() {}
            @Override public String getThemePack() { return "ligne_claire"; }
            @Override public String getEffTheme() { return "night"; }
            @Override public String setCustomSetupPin(String pin) {
                String err = Config.validateCustomSetupPin(pin);
                if (err != null) return err;
                pinRef[0] = pin.trim();
                return null;
            }
            @Override public org.json.JSONObject getThemesListJson() { return new org.json.JSONObject().put("activeTheme", "ligne_claire").put("themes", new org.json.JSONArray()); }
            @Override public org.json.JSONObject uploadThemeZip(byte[] zipBytes) { return new org.json.JSONObject().put("ok", false).put("error", "stub"); }
            @Override public boolean activateThemePack(String themeId) { return "ligne_claire".equals(themeId); }
            @Override public boolean deleteThemePack(String themeId) { return false; }
            @Override public String getWebThemePaletteCss() { return LocalConfigHtml.resolveThemePaletteCss("ligne_claire", "night"); }
            @Override public org.json.JSONObject getWebThemePaletteMap() { return new org.json.JSONObject(); }
        };

        LocalConfigServer srv = new LocalConfigServer(host, InetAddress.getByName("127.0.0.1"), 0, true);
        srv.startBlockingBind();
        try {
            int port = srv.getPort();
            String home = sendHttp(port, "GET", "/", null, null);
            check(home.contains("200 OK") && home.contains("#0f172a"), "GET / reflects night theme");
            check(sendHttp(port, "POST", "/api/pin/custom", "{\"pin\":\"592014\"}", null).startsWith("HTTP/1.1 401 "),
                    "Unauthenticated /api/pin/custom rejected");
            String auth = sendHttp(port, "POST", "/api/auth", "{\"pin\":\"482917\"}", null);
            String cookie = "";
            for (String line : auth.split("\r\n")) {
                if (line.toLowerCase(Locale.US).startsWith("set-cookie:")) cookie = line.substring(11).trim().split(";")[0];
            }
            check(sendHttp(port, "POST", "/api/pin/custom", "{\"pin\":\"123456\"}", "Cookie: " + cookie).startsWith("HTTP/1.1 400 "),
                    "Weak PIN rejected via API");
            check(sendHttp(port, "POST", "/api/pin/custom", "{\"pin\":\"592014\"}", "Cookie: " + cookie).startsWith("HTTP/1.1 200 "),
                    "Valid custom PIN accepted");
            check("592014".equals(pinRef[0]), "PIN updated");
            check(sendHttp(port, "GET", "/api/state", null, "Cookie: " + cookie).startsWith("HTTP/1.1 401 "),
                    "Old session invalidated after custom PIN change");
            check(sendHttp(port, "POST", "/api/auth", "{\"pin\":\"592014\"}", null).startsWith("HTTP/1.1 200 "),
                    "New custom PIN logs in cleanly");
        } finally {
            srv.stop();
        }
    }

    private static String sendHttp(int port, String method, String path, String body, String extraHdr) throws Exception {
        Socket s = new Socket("127.0.0.1", port);
        try {
            s.setSoTimeout(3000);
            byte[] b = body == null ? new byte[0] : body.getBytes(StandardCharsets.UTF_8);
            StringBuilder req = new StringBuilder();
            req.append(method).append(' ').append(path).append(" HTTP/1.1\r\nHost: 127.0.0.1:").append(port).append("\r\n");
            if (extraHdr != null) req.append(extraHdr).append("\r\n");
            if (b.length > 0) req.append("Content-Type: application/json\r\nContent-Length: ").append(b.length).append("\r\n");
            req.append("Connection: close\r\n\r\n");
            OutputStream out = s.getOutputStream();
            out.write(req.toString().getBytes(StandardCharsets.US_ASCII));
            if (b.length > 0) out.write(b);
            out.flush();
            InputStream in = s.getInputStream();
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) baos.write(buf, 0, n);
            return new String(baos.toByteArray(), StandardCharsets.UTF_8);
        } finally {
            s.close();
        }
    }
}
