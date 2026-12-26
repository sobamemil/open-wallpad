package com.sobamemil.wallpad;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;

/**
 * Pure JVM unit + real loopback HTTP E2E tests for opt-in CrashReporter and /api/crash routes.
 */
public class CrashReporterTest {
    private static int passed = 0;
    private static int failed = 0;

    private interface TestBody {
        void run() throws Exception;
    }

    public static void main(String[] args) {
        test("redactCrashText scrubs IPv4, URLs, Bearer/Basic, JWT, PIN/secrets, dong/ho", new TestBody() {
            @Override public void run() throws Exception { testRedactCrashText(); }
        });
        test("parseSentryDsn accepts valid HTTPS DSN and rejects HTTP/malformed DSNs", new TestBody() {
            @Override public void run() throws Exception { testParseSentryDsn(); }
        });
        test("buildCrashReportJson caps stack trace at 4KB and redacts content", new TestBody() {
            @Override public void run() throws Exception { testBuildCrashReportJson(); }
        });
        test("buildSentryEnvelope emits valid 3-line envelope with redacted exception", new TestBody() {
            @Override public void run() throws Exception { testBuildSentryEnvelope(); }
        });
        test("LocalConfigServer /api/crash routes enforce auth (401 unauth, 200 auth)", new TestBody() {
            @Override public void run() throws Exception { testCrashApiRoutes(); }
        });
        System.out.println("CrashReporterTest run: " + (passed + failed) + ", passed: " + passed + ", failed: " + failed);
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

    private static void testRedactCrashText() {
        String sample = "Failed connecting 192.168.1.10 and 10.1.2.3 via http://homeassistant.local:8123/api "
                + "https://secret.example.com/hook?a=1 "
                + "Authorization: Bearer abcdef123456 "
                + "Basic dXNlcjpwYXNz "
                + "jwt=eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJzdWIiOiIxMjM0NTYifQ.sig12345 "
                + "pin=259494 token=mySecretTok pass=hunter2 101동 1203호";
        String out = CrashReporter.redactCrashText(sample);
        check(!out.contains("192.168.1.10"), "IPv4 192.168.1.10 must be scrubbed: " + out);
        check(!out.contains("10.1.2.3"), "IPv4 10.1.2.3 must be scrubbed: " + out);
        check(!out.contains("homeassistant.local"), "HTTP URL must be scrubbed: " + out);
        check(!out.contains("secret.example.com"), "HTTPS URL must be scrubbed: " + out);
        check(!out.contains("abcdef123456"), "Bearer secret must be scrubbed: " + out);
        check(!out.contains("dXNlcjpwYXNz"), "Basic secret must be scrubbed: " + out);
        check(!out.contains("eyJhbGciOiJIUzI1Ni"), "JWT must be scrubbed: " + out);
        check(!out.contains("259494"), "PIN must be scrubbed: " + out);
        check(!out.contains("mySecretTok"), "token= value must be scrubbed: " + out);
        check(!out.contains("hunter2"), "pass= value must be scrubbed: " + out);
        check(!out.contains("101동 1203호"), "Korean dong/ho must be scrubbed: " + out);
        check(out.contains("<IP>"), "Should insert <IP> placeholder");
        check(out.contains("<URL>"), "Should insert <URL> placeholder");
        check(out.contains("<AUTH>"), "Should insert <AUTH> placeholder");
        check(out.contains("<ADDR>"), "Should insert <ADDR> placeholder");
    }

    private static void testParseSentryDsn() {
        CrashReporter.SentryDsn ok = CrashReporter.parseSentryDsn(
                "https://00000000aaaaaaaa@o12345.ingest.sentry.io/67890", "1.2.3");
        check(ok != null, "Valid HTTPS DSN should parse");
        check("https://o12345.ingest.sentry.io/api/67890/envelope/".equals(ok.endpointUrl),
                "Unexpected envelope URL: " + ok.endpointUrl);
        check(ok.authHeader.contains("sentry_key=00000000aaaaaaaa"), "Missing sentry_key");
        check(ok.authHeader.contains("sentry_client=open-wallpad/1.2.3"), "Missing sentry_client");

        String masked = CrashReporter.maskEndpoint("https://00000000aaaaaaaa@o12345.ingest.sentry.io/67890");
        check(!masked.contains("00000000aaaaaaaa") && masked.contains("o12345.ingest.sentry.io/67890"),
                "Masked DSN must hide public key: " + masked);

        check(CrashReporter.parseSentryDsn("http://00000000aaaaaaaa@o12345.ingest.sentry.io/67890") == null,
                "HTTP DSN must be rejected");
        check(CrashReporter.parseSentryDsn("https://o12345.ingest.sentry.io/67890") == null,
                "DSN without public key must be rejected");
        check(CrashReporter.parseSentryDsn("https://short@o12345.ingest.sentry.io/67890") == null,
                "DSN with too-short key must be rejected");
        check(CrashReporter.parseSentryDsn("https://00000000aaaaaaaa@o12345.ingest.sentry.io/") == null,
                "DSN without project ID must be rejected");
        check(CrashReporter.parseSentryDsn("https://00000000aaaaaaaa@o12345.ingest.sentry.io/a/b/c") == null,
                "DSN with multi-segment path must be rejected");
        check(CrashReporter.isValidCrashEndpoint(""), "Empty endpoint is valid (disabled)");
        check(CrashReporter.isValidCrashEndpoint("https://worker.example.com/crash"), "Custom HTTPS URL is valid");
        check(!CrashReporter.isValidCrashEndpoint("http://worker.example.com/crash"), "Custom HTTP URL rejected");
    }

    private static void testBuildCrashReportJson() {
        StringBuilder huge = new StringBuilder();
        for (int i = 0; i < 200; i++) {
            huge.append("line-").append(i).append(" ip=192.168.1.10 pin=259494 secret-padding-text\n");
        }
        RuntimeException ex = new RuntimeException(huge.toString());
        JSONObject report = CrashReporter.buildCrashReportJson(
                "main", ex, "1.0.0", 25, "Commax", "CMX-Test", "commax_pam", "standalone",
                Arrays.asList("service_start", "tab=climate", "host=192.168.1.10"));
        check(report.optString("id").length() == 32, "ID should be 32 hex chars");
        check("commax_pam".equals(report.optString("driverId")), "driverId mismatch");
        check("standalone".equals(report.optString("mode")), "mode mismatch");
        String stack = report.optString("stackTrace");
        check(stack.getBytes(StandardCharsets.UTF_8).length <= 4096, "Stack trace must be capped at 4KB");
        check(!stack.contains("192.168.1.10") && !stack.contains("259494"), "Stack trace must be redacted");
        check(!report.optString("message").contains("192.168.1.10"), "Message must be redacted");
        JSONArray bcs = report.optJSONArray("breadcrumbs");
        check(bcs != null && bcs.length() == 3, "Breadcrumbs preserved");
        check(!bcs.optString(2).contains("192.168.1.10"), "Breadcrumbs must be redacted");
    }

    private static void testBuildSentryEnvelope() {
        RuntimeException ex = new RuntimeException("boom at 10.1.2.3 pin=259494");
        JSONObject report = CrashReporter.buildCrashReportJson(
                "worker", ex, "1.5.0", 25, "Generic", "Tablet", "generic", "ha",
                Arrays.asList("main_create", "tab=home"));
        String env = CrashReporter.buildSentryEnvelope(report, "1.5.0");
        String[] lines = env.split("\n");
        check(lines.length == 3, "Sentry Envelope must have exactly 3 newline-delimited JSON lines");
        JSONObject header = new JSONObject(lines[0]);
        JSONObject itemHdr = new JSONObject(lines[1]);
        JSONObject event = new JSONObject(lines[2]);
        check(header.optString("event_id").matches("^[0-9a-f]{32}$"), "Envelope header event_id must be 32 hex");
        check("event".equals(itemHdr.optString("type")), "Envelope item type must be event");
        check("java".equals(event.optString("platform")), "Event platform must be java");
        String exValue = event.optJSONObject("exception").optJSONArray("values").optJSONObject(0).optString("value");
        check(!exValue.contains("10.1.2.3") && !exValue.contains("259494"), "Event exception must be redacted");
        check("generic".equals(event.optJSONObject("tags").optString("driverId")), "Event tags must include driverId");
        check("Generic".equals(event.optJSONObject("contexts").optJSONObject("device").optString("manufacturer")),
                "Event contexts.device must include manufacturer");
        check(event.optJSONObject("breadcrumbs").optJSONArray("values").length() == 2,
                "Event breadcrumbs must include entries");
    }

    private static void testCrashApiRoutes() throws Exception {
        final boolean[] cleared = new boolean[] { false };
        LocalConfigServer.HostAdapter host = new LocalConfigServer.HostAdapter() {
            @Override public String getSetupPin() { return "482917"; }
            @Override public String regenerateSetupPin() { return "987654"; }
            @Override public JSONObject getSafeConfigJson() { return new JSONObject(); }
            @Override public boolean applyConfigUpdate(JSONObject u) { return true; }
            @Override public JSONObject getPamDevicesJson() { return new JSONObject(); }
            @Override public JSONObject getHaCatalogJson() { return new JSONObject(); }
            @Override public JSONObject getUpdaterStatusJson() { return new JSONObject(); }
            @Override public JSONObject checkUpdateNow() { return new JSONObject(); }
            @Override public JSONObject startUpdateInstall() { return new JSONObject(); }
            @Override public String getAppVersion() { return "1.0.0"; }
            @Override public String resetToDefaults() { return "246813"; }
            @Override public JSONObject getDiagnosticsJson() { return new JSONObject(); }
            @Override public JSONObject getCrashReportJson() {
                return new JSONObject()
                        .put("ok", true)
                        .put("hasPending", !cleared[0])
                        .put("hasReport", !cleared[0])
                        .put("endpointConfigured", false)
                        .put("report", cleared[0] ? JSONObject.NULL : new JSONObject().put("exceptionClass", "java.lang.IllegalStateException"));
            }
            @Override public JSONObject sendCrashReport() {
                return new JSONObject().put("ok", false).put("message", CrashReporter.ERR_NO_ENDPOINT);
            }
            @Override public void clearCrashReport() { cleared[0] = true; }
            @Override public String getThemePack() { return "ligne_claire"; }
            @Override public String getEffTheme() { return "day"; }
            @Override public String setCustomSetupPin(String pin) { return Config.validateCustomSetupPin(pin); }
            @Override public JSONObject getThemesListJson() { return new JSONObject().put("activeTheme", "ligne_claire").put("themes", new org.json.JSONArray()); }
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
            check(sendHttp(port, "GET", "/api/crash", null, null).code == 401,
                    "Unauthenticated GET /api/crash must return 401");
            check(sendHttp(port, "POST", "/api/crash/send", "{}", null).code == 401,
                    "Unauthenticated POST /api/crash/send must return 401");
            check(sendHttp(port, "POST", "/api/crash/clear", "{}", null).code == 401,
                    "Unauthenticated POST /api/crash/clear must return 401");

            HttpResp auth = sendHttp(port, "POST", "/api/auth", "{\"pin\":\"482917\"}", null);
            check(auth.code == 200, "PIN auth succeeds");
            String cookie = "";
            for (String line : auth.headers.split("\r\n")) {
                if (line.toLowerCase(Locale.US).startsWith("set-cookie:")) {
                    cookie = line.substring(11).trim().split(";")[0];
                }
            }
            HttpResp crash = sendHttp(port, "GET", "/api/crash", null, "Cookie: " + cookie);
            check(crash.code == 200 && crash.body.contains("IllegalStateException"),
                    "Authenticated GET /api/crash returns report: " + crash.body);
            HttpResp send = sendHttp(port, "POST", "/api/crash/send", "{}", "Cookie: " + cookie);
            check(send.code == 200 && send.body.contains("전송 주소가 아직 설정되지 않았습니다"),
                    "POST /api/crash/send returns clean no-endpoint message");
            HttpResp clear = sendHttp(port, "POST", "/api/crash/clear", "{}", "Cookie: " + cookie);
            check(clear.code == 200 && cleared[0], "POST /api/crash/clear clears report");
        } finally {
            srv.stop();
        }
    }

    private static final class HttpResp {
        final int code;
        final String headers;
        final String body;
        HttpResp(int code, String headers, String body) {
            this.code = code;
            this.headers = headers;
            this.body = body;
        }
    }

    private static HttpResp sendHttp(int port, String method, String path, String body, String extraHeader) throws Exception {
        Socket s = new Socket("127.0.0.1", port);
        try {
            byte[] payload = body == null ? new byte[0] : body.getBytes(StandardCharsets.UTF_8);
            StringBuilder req = new StringBuilder();
            req.append(method).append(' ').append(path).append(" HTTP/1.1\r\n");
            req.append("Host: 127.0.0.1:").append(port).append("\r\n");
            if ("POST".equals(method)) {
                req.append("Content-Type: application/json\r\n");
                req.append("Content-Length: ").append(payload.length).append("\r\n");
            }
            if (extraHeader != null && !extraHeader.isEmpty()) req.append(extraHeader).append("\r\n");
            req.append("Connection: close\r\n\r\n");
            OutputStream os = s.getOutputStream();
            os.write(req.toString().getBytes(StandardCharsets.US_ASCII));
            if (payload.length > 0) os.write(payload);
            os.flush();
            InputStream is = s.getInputStream();
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = is.read(buf)) > 0) baos.write(buf, 0, n);
            String raw = new String(baos.toByteArray(), StandardCharsets.UTF_8);
            int idx = raw.indexOf("\r\n\r\n");
            String hdr = idx >= 0 ? raw.substring(0, idx) : raw;
            String bd = idx >= 0 ? raw.substring(idx + 4) : "";
            int code = Integer.parseInt(hdr.split("\r\n")[0].split(" ")[1]);
            return new HttpResp(code, hdr, bd);
        } finally {
            s.close();
        }
    }
}
