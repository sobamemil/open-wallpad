package com.sobamemil.wallpad;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.os.Build;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Privacy-first opt-in crash reporter (Sentry Envelope HTTPS API or custom HTTPS webhook).
 * Zero automatic sending: saves strictly redacted reports locally and transmits only on user consent.
 */
public final class CrashReporter {
    private static final String TAG = "WallpadCrash";
    private static final String PENDING_FILE = "pending_crash_report.json";
    private static final String LAST_FILE = "last_crash_report.json";
    private static final int MAX_BREADCRUMBS = 20;
    private static final int MAX_BREADCRUMB_CHARS = 80;
    private static final int MAX_STACK_BYTES = 4096;
    private static final int HTTP_TIMEOUT_MS = 6000;
    private static final int MAX_RESPONSE_BYTES = 4096;

    static final String ERR_NO_ENDPOINT = "전송 주소가 아직 설정되지 않았습니다. 웹 설정에서 로그를 복사해 GitHub 이슈에 올려주세요.";
    static final String ERR_NO_REPORT = "전송할 오류 리포트가 없습니다.";

    private static final Pattern PAT_URL = Pattern.compile("https?://[^\\s\"'<>)]+", Pattern.CASE_INSENSITIVE);
    private static final Pattern PAT_AUTH_HEADER = Pattern.compile("(?i)\\b(bearer|basic)\\s+[^\\s,;\"'<>)]+");
    private static final Pattern PAT_JWT = Pattern.compile("\\beyJ[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]*\\b");
    private static final Pattern PAT_JWT_LOOSE = Pattern.compile("\\beyJ[A-Za-z0-9_.-]{16,}");
    private static final Pattern PAT_KV_SECRET = Pattern.compile(
            "(?i)\\b(pin|token|pass|password|passwd|secret|apikey|api_key|auth|authorization|key|dong|ho)\\s*[:=]\\s*[\"']?[^\\s&\"',;)}\\]]+[\"']?");
    private static final Pattern PAT_IPV4 = Pattern.compile("\\b\\d{1,3}(?:\\.\\d{1,3}){3}\\b");
    private static final Pattern PAT_DONG_HO_KO = Pattern.compile("\\d{1,4}\\s*동\\s*\\d{1,5}\\s*호");

    private static final Object LOCK = new Object();
    private static final Deque<String> BREADCRUMBS = new ArrayDeque<String>(MAX_BREADCRUMBS);
    private static volatile boolean handlerInstalled = false;
    private static volatile Context appContext;
    private static volatile Config activeConfig;
    private static volatile String activeDriverId = "generic";
    private static volatile String activeAppVersion = "1.0.0";

    public interface SendCallback { void onComplete(boolean ok, String message); }

    public static final class SendResult {
        public final boolean ok;
        public final String message;
        public SendResult(boolean ok, String message) { this.ok = ok; this.message = message; }
    }

    public static final class SentryDsn {
        public final String endpointUrl, authHeader, publicKey, host, projectId;
        public SentryDsn(String endpointUrl, String authHeader, String publicKey, String host, String projectId) {
            this.endpointUrl = endpointUrl; this.authHeader = authHeader;
            this.publicKey = publicKey; this.host = host; this.projectId = projectId;
        }
    }

    private CrashReporter() {}

    public static void install(Context context, Config config, String driverId) {
        if (context != null) {
            Context app = context.getApplicationContext();
            appContext = app != null ? app : context;
            activeAppVersion = resolveAppVersion(appContext);
        }
        if (config != null) activeConfig = config;
        if (driverId != null && !driverId.trim().isEmpty()) activeDriverId = NetworkGuard.sanitizeText(driverId);
        synchronized (LOCK) {
            if (handlerInstalled) return;
            final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
            Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
                @Override public void uncaughtException(Thread thread, Throwable throwable) {
                    handleUncaughtException(thread, throwable);
                    if (prev != null) prev.uncaughtException(thread, throwable);
                }
            });
            handlerInstalled = true;
        }
    }

    public static void addBreadcrumb(String event) {
        if (event == null) return;
        String clean = redactCrashText(NetworkGuard.sanitizeText(event));
        if (clean.isEmpty()) return;
        if (clean.length() > MAX_BREADCRUMB_CHARS) clean = clean.substring(0, MAX_BREADCRUMB_CHARS);
        synchronized (LOCK) {
            while (BREADCRUMBS.size() >= MAX_BREADCRUMBS) BREADCRUMBS.removeFirst();
            BREADCRUMBS.addLast(clean);
        }
    }

    public static List<String> snapshotBreadcrumbs() {
        synchronized (LOCK) { return new ArrayList<String>(BREADCRUMBS); }
    }

    private static void handleUncaughtException(Thread thread, Throwable throwable) {
        Context ctx = appContext;
        if (ctx == null || throwable == null) return;
        try {
            Config cfg = activeConfig;
            JSONObject report = buildCrashReportJson(
                    thread != null ? thread.getName() : "unknown", throwable, activeAppVersion, Build.VERSION.SDK_INT,
                    safe(Build.MANUFACTURER), safe(Build.MODEL), activeDriverId,
                    cfg != null ? cfg.getConfigMode() : "unknown", snapshotBreadcrumbs());
            byte[] bytes = report.toString().getBytes(StandardCharsets.UTF_8);
            File dir = ctx.getFilesDir();
            if (dir != null) {
                writeAtomic(new File(dir, PENDING_FILE), bytes);
                writeAtomic(new File(dir, LAST_FILE), bytes);
            }
        } catch (Throwable ignored) {}
    }

    public static String redactCrashText(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String s = PAT_URL.matcher(raw).replaceAll("<URL>");
        s = PAT_AUTH_HEADER.matcher(s).replaceAll("<AUTH>");
        s = PAT_JWT.matcher(s).replaceAll("<TOKEN>");
        s = PAT_JWT_LOOSE.matcher(s).replaceAll("<TOKEN>");
        s = PAT_KV_SECRET.matcher(s).replaceAll("$1=<REDACTED>");
        s = PAT_IPV4.matcher(s).replaceAll("<IP>");
        return PAT_DONG_HO_KO.matcher(s).replaceAll("<ADDR>");
    }

    public static JSONObject buildCrashReportJson(String threadName, Throwable t, String appVersion,
                                                  int sdkInt, String manufacturer, String model,
                                                  String driverId, String mode, List<String> breadcrumbs) {
        JSONObject out = new JSONObject();
        try {
            String ver = (appVersion == null || appVersion.trim().isEmpty()) ? "1.0.0" : appVersion.trim();
            out.put("id", UUID.randomUUID().toString().replace("-", ""));
            out.put("ts", System.currentTimeMillis());
            out.put("appVersion", redactCrashText(ver));
            out.put("androidSdk", sdkInt);
            out.put("manufacturer", redactCrashText(safe(manufacturer)));
            out.put("model", redactCrashText(safe(model)));
            out.put("driverId", driverId == null ? "generic" : redactCrashText(driverId));
            out.put("mode", mode == null ? "unknown" : redactCrashText(mode));
            out.put("thread", threadName == null ? "unknown" : redactCrashText(threadName));
            out.put("exceptionClass", t != null ? t.getClass().getName() : "UnknownException");
            out.put("message", t != null ? redactCrashText(safe(t.getMessage())) : "");
            out.put("stackTrace", t != null ? formatCappedStackTrace(t, MAX_STACK_BYTES) : "");
            JSONArray bcArr = new JSONArray();
            if (breadcrumbs != null) {
                for (int i = Math.max(0, breadcrumbs.size() - MAX_BREADCRUMBS); i < breadcrumbs.size(); i++) {
                    String item = breadcrumbs.get(i);
                    if (item != null && !item.isEmpty()) bcArr.put(redactCrashText(item));
                }
            }
            out.put("breadcrumbs", bcArr);
        } catch (Exception ignored) {}
        return out;
    }

    static String formatCappedStackTrace(Throwable t, int maxBytes) {
        StringWriter sw = new StringWriter();
        t.printStackTrace(new PrintWriter(sw));
        String s = redactCrashText(sw.toString());
        if (s.getBytes(StandardCharsets.UTF_8).length <= maxBytes) return s;
        StringBuilder sb = new StringBuilder();
        int used = 0;
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            String chunk = s.substring(i, i + Character.charCount(cp));
            int bLen = chunk.getBytes(StandardCharsets.UTF_8).length;
            if (used + bLen > maxBytes) break;
            sb.append(chunk); used += bLen; i += Character.charCount(cp);
        }
        return sb.toString();
    }

    public static SentryDsn parseSentryDsn(String dsn) { return parseSentryDsn(dsn, "1.0.0"); }

    public static SentryDsn parseSentryDsn(String dsn, String appVersion) {
        if (dsn == null || !NetworkGuard.isAllowedHttpsUrl(dsn.trim())) return null;
        try {
            URI uri = new URI(dsn.trim());
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getRawUserInfo() == null) return null;
            String ui = uri.getRawUserInfo();
            String publicKey = (ui.contains(":") ? ui.substring(0, ui.indexOf(':')) : ui).trim();
            if (!publicKey.matches("^[A-Za-z0-9_-]{8,128}$") || uri.getHost() == null) return null;
            int port = uri.getPort();
            String hostPort = uri.getHost().trim().toLowerCase(Locale.US) + ((port > 0 && port != 443) ? (":" + port) : "");
            String path = safe(uri.getPath()).replaceAll("^/+|/+$", "");
            if (path.isEmpty() || path.contains("/") || !path.matches("^[A-Za-z0-9_-]{1,32}$")) return null;
            String endpointUrl = "https://" + hostPort + "/api/" + path + "/envelope/";
            if (!NetworkGuard.isAllowedHttpsUrl(endpointUrl)) return null;
            String ver = (appVersion == null || appVersion.trim().isEmpty()) ? "1.0.0" : appVersion.trim();
            String auth = "Sentry sentry_version=7, sentry_key=" + publicKey + ", sentry_client=open-wallpad/" + ver;
            return new SentryDsn(endpointUrl, auth, publicKey, hostPort, path);
        } catch (Exception e) { return null; }
    }

    public static boolean isValidCrashEndpoint(String raw) {
        String s = safe(raw).trim();
        if (s.isEmpty()) return true;
        return s.contains("@") ? parseSentryDsn(s) != null : NetworkGuard.isAllowedHttpsUrl(s);
    }

    public static String maskEndpoint(String raw) {
        String s = safe(raw).trim();
        if (s.isEmpty()) return "";
        SentryDsn dsn = parseSentryDsn(s);
        return dsn != null ? ("https://" + NetworkGuard.SECRET_MASK + "@" + dsn.host + "/" + dsn.projectId) : NetworkGuard.maskSecret(s);
    }

    public static String buildSentryEnvelope(JSONObject r, String appVersion) {
        String ver = (appVersion == null || appVersion.trim().isEmpty()) ? "1.0.0" : appVersion.trim();
        String eventId = (r != null ? r.optString("id", "") : "").replace("-", "").toLowerCase(Locale.US);
        if (!eventId.matches("^[0-9a-f]{32}$")) eventId = UUID.randomUUID().toString().replace("-", "").toLowerCase(Locale.US);
        long tsMs = r != null ? r.optLong("ts", System.currentTimeMillis()) : System.currentTimeMillis();
        SimpleDateFormat iso = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US);
        iso.setTimeZone(TimeZone.getTimeZone("UTC"));
        JSONObject envHdr = new JSONObject(), itemHdr = new JSONObject(), ev = new JSONObject();
        try {
            JSONObject sdk = new JSONObject().put("name", "open-wallpad").put("version", ver);
            envHdr.put("event_id", eventId).put("sent_at", iso.format(new Date(tsMs))).put("sdk", sdk);
            itemHdr.put("type", "event").put("content_type", "application/json");
            String exClass = r != null ? r.optString("exceptionClass", "UnknownException") : "UnknownException";
            String exMsg = r != null ? redactCrashText(r.optString("message", "")) : "";
            String stack = r != null ? redactCrashText(r.optString("stackTrace", "")) : "";
            JSONObject exVal = new JSONObject().put("type", exClass).put("value", exMsg.isEmpty() ? exClass : exMsg);
            if (!stack.isEmpty()) {
                exVal.put("stacktrace", new JSONObject().put("frames",
                        new JSONArray().put(new JSONObject().put("function", stack).put("in_app", true))));
            }
            JSONObject tags = new JSONObject()
                    .put("driverId", r != null ? r.optString("driverId", "generic") : "generic")
                    .put("mode", r != null ? r.optString("mode", "unknown") : "unknown")
                    .put("androidSdk", String.valueOf(r != null ? r.optInt("androidSdk", 0) : 0))
                    .put("thread", r != null ? redactCrashText(r.optString("thread", "unknown")) : "unknown");
            JSONObject device = new JSONObject()
                    .put("manufacturer", r != null ? redactCrashText(r.optString("manufacturer", "")) : "")
                    .put("model", r != null ? redactCrashText(r.optString("model", "")) : "");
            JSONArray bcValues = new JSONArray();
            JSONArray rawBc = r != null ? r.optJSONArray("breadcrumbs") : null;
            if (rawBc != null) {
                for (int i = 0; i < rawBc.length(); i++) {
                    bcValues.put(new JSONObject().put("category", "lifecycle").put("message", redactCrashText(rawBc.optString(i, ""))));
                }
            }
            ev.put("event_id", eventId).put("timestamp", tsMs / 1000.0).put("platform", "java").put("level", "fatal")
                    .put("release", "open-wallpad@" + ver).put("sdk", sdk)
                    .put("exception", new JSONObject().put("values", new JSONArray().put(exVal)))
                    .put("tags", tags).put("contexts", new JSONObject().put("device", device))
                    .put("breadcrumbs", new JSONObject().put("values", bcValues));
        } catch (Exception ignored) {}
        return envHdr.toString() + "\n" + itemHdr.toString() + "\n" + ev.toString();
    }

    public static boolean hasPendingReport(Context ctx) {
        File f = reportFile(ctx, PENDING_FILE); return f != null && f.isFile() && f.length() > 0L;
    }
    public static JSONObject readPendingReport(Context ctx) { return readJsonFile(reportFile(ctx, PENDING_FILE)); }
    public static JSONObject readLastReport(Context ctx) { return readJsonFile(reportFile(ctx, LAST_FILE)); }
    public static void dismissPendingReport(Context ctx) { deleteQuietly(reportFile(ctx, PENDING_FILE)); }
    public static void clearAllReports(Context ctx) { dismissPendingReport(ctx); deleteQuietly(reportFile(ctx, LAST_FILE)); }

    public static void sendPendingReportAsync(final Context ctx, final Config cfg, final SendCallback cb) {
        Thread t = new Thread(new Runnable() {
            @Override public void run() {
                SendResult res = sendReportSync(ctx, cfg, true);
                if (cb != null) cb.onComplete(res.ok, res.message);
            }
        }, "CrashReportSender");
        t.setDaemon(true); t.start();
    }

    public static SendResult sendReportSync(Context ctx, Config cfg, boolean clearPendingAlways) {
        JSONObject report = readPendingReport(ctx);
        if (report == null) report = readLastReport(ctx);
        if (report == null) {
            if (clearPendingAlways) dismissPendingReport(ctx);
            return new SendResult(false, ERR_NO_REPORT);
        }
        String endpoint = cfg != null ? safe(cfg.getCrashReportEndpoint()).trim() : "";
        if (endpoint.isEmpty()) { dismissPendingReport(ctx); return new SendResult(false, ERR_NO_ENDPOINT); }
        String ver = resolveAppVersion(ctx);
        SentryDsn dsn = parseSentryDsn(endpoint, ver);
        SendResult res;
        if (dsn != null) {
            res = postHttps(dsn.endpointUrl, "application/x-sentry-envelope", dsn.authHeader, buildSentryEnvelope(report, ver));
        } else if (NetworkGuard.isAllowedHttpsUrl(endpoint)) {
            res = postHttps(endpoint, "application/json; charset=utf-8", null, report.toString());
        } else {
            dismissPendingReport(ctx);
            return new SendResult(false, "오류 리포트 전송 주소 형식이 올바르지 않습니다 (HTTPS 필수).");
        }
        if (res.ok || clearPendingAlways) dismissPendingReport(ctx);
        return res;
    }

    public static String buildDiagnosticsSentryEnvelope(JSONObject diag, String appVersion) {
        String ver = (appVersion == null || appVersion.trim().isEmpty()) ? "1.0.0" : appVersion.trim();
        String eventId = UUID.randomUUID().toString().replace("-", "").toLowerCase(Locale.US);
        long tsMs = System.currentTimeMillis();
        SimpleDateFormat iso = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US);
        iso.setTimeZone(TimeZone.getTimeZone("UTC"));
        JSONObject envHdr = new JSONObject(), itemHdr = new JSONObject(), ev = new JSONObject();
        try {
            JSONObject sdk = new JSONObject().put("name", "open-wallpad").put("version", ver);
            envHdr.put("event_id", eventId).put("sent_at", iso.format(new Date(tsMs))).put("sdk", sdk);
            itemHdr.put("type", "event").put("content_type", "application/json");
            String driverId = diag != null ? redactCrashText(diag.optString("driverId", "generic")) : "generic";
            String model = diag != null ? redactCrashText(diag.optString("model", "")) : "";
            String manufacturer = diag != null ? redactCrashText(diag.optString("manufacturer", "")) : "";
            String mode = diag != null ? redactCrashText(diag.optString("mode", "standalone")) : "standalone";
            int sdkInt = diag != null ? diag.optInt("androidSdk", 0) : 0;
            String title = "Diagnostics: " + driverId + (model.isEmpty() ? "" : (" (" + model + ")"));
            JSONObject tags = new JSONObject()
                    .put("kind", "diagnostics")
                    .put("driverId", driverId)
                    .put("mode", mode)
                    .put("androidSdk", String.valueOf(sdkInt));
            JSONObject device = new JSONObject()
                    .put("manufacturer", manufacturer)
                    .put("model", model);
            JSONObject extra = new JSONObject()
                    .put("diagnosticsJson", redactCrashText(diag != null ? diag.toString() : "{}"));
            ev.put("event_id", eventId).put("timestamp", tsMs / 1000.0).put("platform", "java").put("level", "info")
                    .put("release", "open-wallpad@" + ver).put("sdk", sdk)
                    .put("message", new JSONObject().put("formatted", title))
                    .put("tags", tags)
                    .put("contexts", new JSONObject().put("device", device))
                    .put("extra", extra);
        } catch (Exception ignored) {}
        return envHdr.toString() + "\n" + itemHdr.toString() + "\n" + ev.toString();
    }

    public static SendResult sendDiagnosticsSync(Context ctx, Config cfg, JSONObject diag) {
        if (diag == null) return new SendResult(false, "진단 정보를 생성할 수 없습니다.");
        String endpoint = cfg != null ? safe(cfg.getCrashReportEndpoint()).trim() : "";
        if (endpoint.isEmpty()) return new SendResult(false, ERR_NO_ENDPOINT);
        String ver = resolveAppVersion(ctx);
        SentryDsn dsn = parseSentryDsn(endpoint, ver);
        SendResult res;
        if (dsn != null) {
            res = postHttps(dsn.endpointUrl, "application/x-sentry-envelope", dsn.authHeader, buildDiagnosticsSentryEnvelope(diag, ver));
        } else if (NetworkGuard.isAllowedHttpsUrl(endpoint)) {
            res = postHttps(endpoint, "application/json; charset=utf-8", null, redactCrashText(diag.toString()));
        } else {
            return new SendResult(false, "진단 정보 전송 주소 형식이 올바르지 않습니다 (HTTPS 필수).");
        }
        return res.ok ? new SendResult(true, "진단 정보를 개발자에게 전송했습니다. 감사합니다.") : res;
    }

    private static SendResult postHttps(String urlStr, String contentType, String sentryAuth, String body) {
        HttpURLConnection conn = null;
        try {
            byte[] payload = body.getBytes(StandardCharsets.UTF_8);
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(HTTP_TIMEOUT_MS);
            conn.setReadTimeout(HTTP_TIMEOUT_MS);
            conn.setInstanceFollowRedirects(false);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", contentType);
            conn.setRequestProperty("Content-Length", String.valueOf(payload.length));
            conn.setRequestProperty("User-Agent", "open-wallpad/" + activeAppVersion);
            if (sentryAuth != null && !sentryAuth.isEmpty()) conn.setRequestProperty("X-Sentry-Auth", sentryAuth);
            OutputStream os = conn.getOutputStream(); os.write(payload); os.flush(); os.close();
            int code = conn.getResponseCode();
            drainQuietly(code >= 400 ? conn.getErrorStream() : conn.getInputStream());
            return (code >= 200 && code < 300)
                    ? new SendResult(true, "오류 리포트를 전송했습니다. 감사합니다.")
                    : new SendResult(false, "오류 리포트 전송 실패 (HTTP " + code + ")");
        } catch (Exception e) {
            Log.w(TAG, "Crash report send failed: " + e.getClass().getSimpleName());
            return new SendResult(false, "네트워크 오류로 리포트를 전송하지 못했습니다.");
        } finally { if (conn != null) conn.disconnect(); }
    }

    private static File reportFile(Context ctx, String name) {
        return (ctx == null || ctx.getFilesDir() == null) ? null : new File(ctx.getFilesDir(), name);
    }

    private static JSONObject readJsonFile(File f) {
        if (f == null || !f.isFile() || f.length() == 0L || f.length() > 65536L) return null;
        FileInputStream fis = null;
        try {
            fis = new FileInputStream(f);
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[2048];
            int n; while ((n = fis.read(buf)) > 0) baos.write(buf, 0, n);
            return new JSONObject(new String(baos.toByteArray(), StandardCharsets.UTF_8));
        } catch (Exception e) { return null; }
        finally { if (fis != null) try { fis.close(); } catch (Exception ignored) {} }
    }

    private static void writeAtomic(File target, byte[] bytes) throws Exception {
        File parent = target.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        File tmp = new File(parent, target.getName() + ".tmp");
        FileOutputStream fos = new FileOutputStream(tmp);
        try { fos.write(bytes); fos.flush(); try { fos.getFD().sync(); } catch (Exception ignored) {} }
        finally { try { fos.close(); } catch (Exception ignored) {} }
        if (!tmp.renameTo(target)) {
            FileOutputStream direct = new FileOutputStream(target);
            try { direct.write(bytes); direct.flush(); } finally { try { direct.close(); } catch (Exception ignored) {} }
            deleteQuietly(tmp);
        }
    }

    private static void deleteQuietly(File f) { if (f != null && f.exists()) try { f.delete(); } catch (Exception ignored) {} }

    private static void drainQuietly(InputStream is) {
        if (is == null) return;
        try { byte[] b = new byte[512]; int tot = 0, n; while (tot < MAX_RESPONSE_BYTES && (n = is.read(b)) >= 0) tot += n; }
        catch (Exception ignored) {} finally { try { is.close(); } catch (Exception ignored) {} }
    }

    private static String resolveAppVersion(Context ctx) {
        if (ctx == null) return activeAppVersion;
        try {
            PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            if (pi != null && pi.versionName != null && !pi.versionName.trim().isEmpty()) return pi.versionName.trim();
        } catch (Exception ignored) {}
        return activeAppVersion;
    }

    private static String safe(String s) { return s == null ? "" : s; }
}
