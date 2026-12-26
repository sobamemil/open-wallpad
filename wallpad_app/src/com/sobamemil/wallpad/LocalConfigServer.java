package com.sobamemil.wallpad;

import org.json.JSONObject;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * LAN-only pure-Java HTTP configuration server bound strictly to wlan0 (or loopback in tests).
 * Zero Android dependencies so real loopback HTTP E2E tests run directly on the JVM.
 */
public class LocalConfigServer {
    public static final int DEFAULT_PORT = 8090;
    private static final Logger LOG = Logger.getLogger("LocalConfigServer");
    private static final int SOCKET_TIMEOUT_MS = 5000;
    private static final int CLIENT_READ_TIMEOUT_MS = 2500;
    private static final int WORKER_POOL_SIZE = 12;
    private static final int WORKER_QUEUE_CAPACITY = 24;
    static final int MAX_CONCURRENT_PER_IP = 3;
    static final int HARD_LOCK_THRESHOLD = 20;
    static final long LOCKOUT_STEP_1_MS = 5L * 60L * 1000L;
    static final long LOCKOUT_STEP_2_MS = 15L * 60L * 1000L;
    static final long LOCKOUT_STEP_3_MS = 60L * 60L * 1000L;
    private static final long SESSION_TTL_MS = 30L * 60L * 1000L;

    public interface HostAdapter {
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
        default JSONObject sendDiagnosticsReport() { return LocalHttpCodec.errorJson("전송 미지원"); }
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

    private final HostAdapter host;
    private final InetAddress explicitBindAddr;
    private final int configuredPort;
    private final boolean loopbackTestMode;

    private final SecureRandom rng = new SecureRandom();
    private final Map<String, Long> sessions = new ConcurrentHashMap<String, Long>();
    private final ConcurrentHashMap<String, AtomicInteger> activePerIp = new ConcurrentHashMap<String, AtomicInteger>();
    private final AtomicInteger failedAttempts = new AtomicInteger(0);
    private final AtomicLong lockoutUntilMs = new AtomicLong(0L);
    private final AtomicBoolean hardLocked = new AtomicBoolean(false);
    private final Object authLock = new Object();

    private volatile boolean themePacksEnabled = Config.FEATURE_THEME_PACKS;

    void setThemePacksEnabled(boolean enabled) {
        themePacksEnabled = enabled;
    }

    private volatile boolean running = false;
    private volatile ServerSocket serverSocket;
    private volatile String boundIp = "";
    private volatile int actualPort = -1;
    private Thread acceptThread;
    private ExecutorService workers;

    public LocalConfigServer(HostAdapter host) {
        this(host, null, DEFAULT_PORT, false);
    }

    public LocalConfigServer(HostAdapter host, InetAddress bindAddress, int port, boolean loopbackTestMode) {
        this.host = host;
        this.explicitBindAddr = bindAddress;
        this.configuredPort = port;
        this.loopbackTestMode = loopbackTestMode;
    }

    public synchronized void start() {
        if (running) return;
        running = true;
        workers = newWorkerPool();
        acceptThread = new Thread(new Runnable() {
            @Override public void run() { runAcceptLoop(); }
        }, "LocalConfigServer");
        acceptThread.setDaemon(true);
        acceptThread.start();
    }

    public synchronized void startBlockingBind() throws IOException {
        if (running) return;
        InetAddress addr = resolveBindAddress();
        if (addr == null) throw new IOException("No valid wlan0 bind address available");
        ServerSocket ss = new ServerSocket();
        ss.setReuseAddress(true);
        ss.bind(new InetSocketAddress(addr, configuredPort));
        serverSocket = ss;
        boundIp = addr.getHostAddress();
        actualPort = ss.getLocalPort();
        running = true;
        workers = newWorkerPool();
        acceptThread = new Thread(new Runnable() {
            @Override public void run() { acceptClients(serverSocket); }
        }, "LocalConfigServer");
        acceptThread.setDaemon(true);
        acceptThread.start();
    }

    public void stop() {
        synchronized (this) {
            running = false;
            ServerSocket ss = serverSocket;
            serverSocket = null;
            if (ss != null) try { ss.close(); } catch (IOException ignored) {}
            if (acceptThread != null) acceptThread.interrupt();
            if (workers != null) workers.shutdownNow();
            sessions.clear();
            boundIp = "";
            actualPort = -1;
        }
    }

    public int getPort() { return actualPort; }

    public void clearAuthStateAndLockout() {
        synchronized (authLock) {
            failedAttempts.set(0);
            lockoutUntilMs.set(0L);
            hardLocked.set(false);
            sessions.clear();
        }
    }

    static long computeLockoutDurationMs(int totalFailures) {
        if (totalFailures >= HARD_LOCK_THRESHOLD) return Long.MAX_VALUE;
        if (totalFailures >= 15) return LOCKOUT_STEP_3_MS;
        if (totalFailures >= 10) return LOCKOUT_STEP_2_MS;
        if (totalFailures >= 5) return LOCKOUT_STEP_1_MS;
        return 0L;
    }

    static int validatePostCsrfHeaders(Map<String, String> headers, String boundIp, int port, boolean loopbackTestMode) {
        return validatePostCsrfHeaders(headers, "", boundIp, port, loopbackTestMode);
    }

    static int validatePostCsrfHeaders(Map<String, String> headers, String path, String boundIp, int port, boolean loopbackTestMode) {
        String ct = headers != null ? headers.get("content-type") : null;
        String ctLower = ct == null ? "" : ct.trim().toLowerCase(Locale.US);
        boolean isThemeUpload = "/api/themes/upload".equals(path);
        if (isThemeUpload) {
            if (!ctLower.startsWith("application/octet-stream") && !ctLower.startsWith("application/zip")) {
                return 415;
            }
        } else {
            if (!ctLower.startsWith("application/json")) {
                return 415;
            }
        }
        String secFetch = headers.get("sec-fetch-site");
        if (secFetch != null && !secFetch.trim().isEmpty()) {
            String sf = secFetch.trim().toLowerCase(Locale.US);
            if (!"same-origin".equals(sf) && !"none".equals(sf)) {
                return 403;
            }
        }
        String origin = headers.get("origin");
        if (origin != null && !origin.trim().isEmpty()) {
            if (!isAllowedOriginHeader(origin, boundIp, port, loopbackTestMode)) {
                return 403;
            }
        }
        return 0;
    }

    static boolean isAllowedOriginHeader(String rawOrigin, String boundIp, int port, boolean loopbackTestMode) {
        if (rawOrigin == null || port <= 0) return false;
        String o = rawOrigin.trim().toLowerCase(Locale.US);
        if (boundIp != null && !boundIp.isEmpty()) {
            String expected = "http://" + boundIp.trim().toLowerCase(Locale.US) + ":" + port;
            if (expected.equals(o)) return true;
        }
        if (loopbackTestMode) {
            return ("http://localhost:" + port).equals(o) || ("http://127.0.0.1:" + port).equals(o);
        }
        return false;
    }

    public String getServerUrl() {
        return (boundIp.isEmpty() || actualPort <= 0) ? "" : ("http://" + boundIp + ":" + actualPort);
    }

    private InetAddress resolveBindAddress() {
        if (explicitBindAddr != null) return explicitBindAddr;
        String wlanIp = NetworkGuard.getWlan0Ipv4Address();
        if (wlanIp == null || wlanIp.isEmpty()) return null;
        try { return InetAddress.getByName(wlanIp); } catch (Exception e) { return null; }
    }

    private void runAcceptLoop() {
        while (running) {
            ServerSocket ss = null;
            try {
                InetAddress bindAddr = resolveBindAddress();
                if (bindAddr == null) { Thread.sleep(5000L); continue; }
                ss = new ServerSocket();
                ss.setReuseAddress(true);
                ss.setSoTimeout(SOCKET_TIMEOUT_MS);
                ss.bind(new InetSocketAddress(bindAddr, configuredPort));
                serverSocket = ss;
                boundIp = bindAddr.getHostAddress();
                actualPort = ss.getLocalPort();
                LOG.info("LocalConfigServer listening on " + getServerUrl());
                acceptClients(ss);
            } catch (InterruptedException ie) {
                break;
            } catch (Exception e) {
                if (running) {
                    LOG.log(Level.WARNING, "LocalConfigServer bind/accept error: " + e.getMessage());
                    try { Thread.sleep(5000L); } catch (InterruptedException ie) { break; }
                }
            } finally {
                if (ss != null) try { ss.close(); } catch (IOException ignored) {}
                if (serverSocket == ss) serverSocket = null;
                boundIp = "";
                actualPort = -1;
            }
        }
    }

    private static ExecutorService newWorkerPool() {
        return new ThreadPoolExecutor(
                WORKER_POOL_SIZE,
                WORKER_POOL_SIZE,
                0L,
                TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<Runnable>(WORKER_QUEUE_CAPACITY),
                new ThreadPoolExecutor.AbortPolicy());
    }

    private boolean tryAcquireIpSlot(String ip) {
        String key = ip == null ? "" : ip;
        synchronized (activePerIp) {
            AtomicInteger cur = activePerIp.get(key);
            if (cur == null) {
                activePerIp.put(key, new AtomicInteger(1));
                return true;
            }
            if (cur.get() >= MAX_CONCURRENT_PER_IP) {
                return false;
            }
            cur.incrementAndGet();
            return true;
        }
    }

    private void releaseIpSlot(String ip) {
        String key = ip == null ? "" : ip;
        synchronized (activePerIp) {
            AtomicInteger cur = activePerIp.get(key);
            if (cur == null) return;
            if (cur.decrementAndGet() <= 0) {
                activePerIp.remove(key);
            }
        }
    }

    int getActiveConnectionsForIp(String ip) {
        String key = ip == null ? "" : ip;
        synchronized (activePerIp) {
            AtomicInteger cur = activePerIp.get(key);
            return cur == null ? 0 : cur.get();
        }
    }

    private void acceptClients(ServerSocket ss) {
        while (running && ss != null && !ss.isClosed()) {
            final Socket client;
            try {
                client = ss.accept();
            } catch (java.net.SocketTimeoutException timeout) {
                if (!loopbackTestMode && explicitBindAddr == null) {
                    String currentWlanIp = NetworkGuard.getWlan0Ipv4Address();
                    if (currentWlanIp == null || !currentWlanIp.equals(boundIp)) {
                        LOG.info("wlan0 IP changed (" + boundIp + " -> " + currentWlanIp + "); rebinding LocalConfigServer");
                        break;
                    }
                }
                continue;
            } catch (IOException e) {
                break;
            }
            final String remoteKey = (client.getInetAddress() != null)
                    ? NetworkGuard.normalizeHost(client.getInetAddress().getHostAddress())
                    : "";
            if (!tryAcquireIpSlot(remoteKey)) {
                LocalHttpCodec.closeQuietly(client);
                continue;
            }
            ExecutorService pool = workers;
            if (pool == null || pool.isShutdown()) {
                releaseIpSlot(remoteKey);
                LocalHttpCodec.closeQuietly(client);
                break;
            }
            try {
                pool.execute(new Runnable() {
                    @Override public void run() {
                        try {
                            handleClient(client);
                        } finally {
                            releaseIpSlot(remoteKey);
                        }
                    }
                });
            } catch (Exception rejected) {
                releaseIpSlot(remoteKey);
                LocalHttpCodec.closeQuietly(client);
            }
        }
    }

    static boolean isRemoteAllowed(String remoteIp, String wlan0Ip, int wlan0Prefix, String[][] otherSubnets) {
        if (remoteIp == null) return false;
        String ip = NetworkGuard.normalizeHost(remoteIp);
        if (ip.isEmpty()) return false;
        if (otherSubnets != null) {
            for (int i = 0; i < otherSubnets.length; i++) {
                String[] pair = otherSubnets[i];
                if (pair != null && pair.length == 2) {
                    try {
                        int prefix = Integer.parseInt(pair[1]);
                        if (NetworkGuard.isSameIpv4Subnet(pair[0], prefix, ip)) {
                            return false;
                        }
                    } catch (Exception ignored) {}
                }
            }
        }
        return wlan0Ip != null && !wlan0Ip.isEmpty()
                && NetworkGuard.isSameIpv4Subnet(wlan0Ip, wlan0Prefix, ip);
    }

    static boolean isAllowedHostHeader(String rawHostHeader, String boundIp, int port) {
        if (rawHostHeader == null) return false;
        String h = rawHostHeader.trim().toLowerCase(Locale.US);
        if (h.isEmpty()) return false;
        if ("localhost".equals(h) || "127.0.0.1".equals(h)) return true;
        if (port > 0 && (("localhost:" + port).equals(h) || ("127.0.0.1:" + port).equals(h))) return true;
        if (boundIp != null && !boundIp.isEmpty()) {
            String bi = boundIp.trim().toLowerCase(Locale.US);
            if (bi.equals(h)) return true;
            if (port > 0 && (bi + ":" + port).equals(h)) return true;
        }
        return false;
    }

    private boolean isRemoteAllowed(InetAddress remote) {
        if (remote == null) return false;
        String ip = NetworkGuard.normalizeHost(remote.getHostAddress());
        if (loopbackTestMode) {
            return "127.0.0.1".equals(ip) || "::1".equals(ip) || "0:0:0:0:0:0:0:1".equals(ip);
        }
        if (NetworkGuard.isOnNonWlanInterface(ip)) return false;
        NetworkGuard.Wlan0Info info = NetworkGuard.getWlan0Info();
        return info != null && isRemoteAllowed(ip, info.ipAddress, info.prefixLength, null);
    }

    private void handleClient(Socket socket) {
        try {
            socket.setSoTimeout(CLIENT_READ_TIMEOUT_MS);
            if (!isRemoteAllowed(socket.getInetAddress())) {
                LocalHttpCodec.sendJson(socket.getOutputStream(), 403, "Forbidden",
                        LocalHttpCodec.errorJson("홈 Wi-Fi(wlan0) 내부망에서만 접속할 수 있습니다."));
                return;
            }
            boolean showThemePacks = themePacksEnabled;
            LocalHttpCodec.HttpRequest req = LocalHttpCodec.readRequest(socket.getInputStream(), showThemePacks);
            if (req == null) return;
            if (!isAllowedHostHeader(req.headers.get("host"), boundIp, actualPort)) {
                LocalHttpCodec.sendJson(socket.getOutputStream(), 403, "Forbidden",
                        LocalHttpCodec.errorJson("허용되지 않은 Host 헤더입니다."));
                return;
            }
            routeRequest(req, socket.getOutputStream(), showThemePacks);
        } catch (LocalHttpCodec.BadRequestException badHttp) {
            try {
                LocalHttpCodec.sendJson(socket.getOutputStream(), 400, "Bad Request",
                        LocalHttpCodec.errorJson(badHttp.getMessage()));
            } catch (Exception ignored) {}
        } catch (IllegalArgumentException badReq) {
            try {
                LocalHttpCodec.sendJson(socket.getOutputStream(), 413, "Payload Too Large",
                        LocalHttpCodec.errorJson(badReq.getMessage()));
            } catch (Exception ignored) {}
        } catch (Exception e) {
            try {
                LocalHttpCodec.sendJson(socket.getOutputStream(), 400, "Bad Request",
                        LocalHttpCodec.errorJson("잘못된 요청입니다."));
            } catch (Exception ignored) {}
        } finally {
            LocalHttpCodec.closeQuietly(socket);
        }
    }

    private void routeRequest(LocalHttpCodec.HttpRequest req, OutputStream out, boolean showThemePacks) throws IOException {
        if (!showThemePacks && ("/api/themes".equals(req.path) || req.path.startsWith("/api/themes/"))) {
            LocalHttpCodec.sendJson(out, 404, "Not Found", LocalHttpCodec.errorJson("Not Found"));
            return;
        }
        if ("POST".equals(req.method)) {
            int csrfErr = validatePostCsrfHeaders(req.headers, req.path, boundIp, actualPort, loopbackTestMode);
            if (csrfErr == 415) {
                String msg = "/api/themes/upload".equals(req.path)
                        ? "Content-Type: application/octet-stream 또는 application/zip 헤더가 필요합니다."
                        : "Content-Type: application/json 헤더가 필요합니다.";
                LocalHttpCodec.sendJson(out, 415, "Unsupported Media Type",
                        LocalHttpCodec.errorJson(msg));
                return;
            }
            if (csrfErr == 403) {
                LocalHttpCodec.sendJson(out, 403, "Forbidden",
                        LocalHttpCodec.errorJson("허용되지 않은 교차 출처 요청입니다."));
                return;
            }
        }
        if ("GET".equals(req.method) && "/".equals(req.path)) {
            byte[] html = LocalConfigHtml.renderIndexHtml(
                    safeVersion(), showThemePacks ? host.getThemePack() : Config.DEFAULT_THEME_PACK,
                    host.getEffTheme(), showThemePacks ? host.getWebThemePaletteCss() : null, showThemePacks)
                    .getBytes(StandardCharsets.UTF_8);
            LocalHttpCodec.sendResponse(out, 200, "OK", "text/html; charset=utf-8", html, null);
            return;
        }
        if ("GET".equals(req.method) && "/api/presets".equals(req.path)) {
            JSONObject res = new JSONObject();
            LocalHttpCodec.putSafe(res, "presets", LocalHttpCodec.buildCityPresetsJson());
            LocalHttpCodec.sendJson(out, 200, "OK", res);
            return;
        }
        if ("POST".equals(req.method) && "/api/auth".equals(req.path)) {
            handleAuthPost(req, out);
            return;
        }
        if ("POST".equals(req.method) && "/api/logout".equals(req.path)) {
            String tok = LocalHttpCodec.extractSessionCookie(req.headers.get("cookie"));
            if (!tok.isEmpty()) sessions.remove(tok);
            JSONObject ok = new JSONObject();
            LocalHttpCodec.putSafe(ok, "ok", Boolean.TRUE);
            LocalHttpCodec.sendResponse(out, 200, "OK", "application/json; charset=utf-8",
                    ok.toString().getBytes(StandardCharsets.UTF_8),
                    LocalHttpCodec.SESSION_COOKIE_NAME + "=; HttpOnly; SameSite=Strict; Path=/; Max-Age=0");
            return;
        }
        if (!isKnownProtectedRoute(req.method, req.path, showThemePacks)) {
            LocalHttpCodec.sendJson(out, 404, "Not Found", LocalHttpCodec.errorJson("Not Found"));
            return;
        }
        int authStatus = authorizeRequest(req);
        if (authStatus == 429) {
            LocalHttpCodec.sendJson(out, 429, "Too Many Requests",
                    LocalHttpCodec.errorJson(buildLockoutErrorMessage()));
            return;
        }
        if (authStatus != 200) {
            LocalHttpCodec.sendJson(out, 401, "Unauthorized", LocalHttpCodec.errorJson("PIN 인증이 필요합니다."));
            return;
        }
        handleProtectedRoute(req, out, showThemePacks);
    }

    private static boolean isKnownProtectedRoute(String method, String path, boolean showThemePacks) {
        if ("GET".equals(method)) {
            return "/api/state".equals(path) || "/api/ha/catalog".equals(path)
                    || "/api/updater/status".equals(path) || "/api/backup".equals(path)
                    || "/api/diagnostics".equals(path) || "/api/crash".equals(path)
                    || (showThemePacks && "/api/themes".equals(path));
        }
        if ("POST".equals(method)) {
            return "/api/config".equals(path) || "/api/devices".equals(path)
                    || "/api/updater/check".equals(path) || "/api/updater/install".equals(path)
                    || "/api/restore".equals(path) || "/api/pin/regenerate".equals(path)
                    || "/api/pin/custom".equals(path) || "/api/reset".equals(path)
                    || "/api/diagnostics/send".equals(path)
                    || "/api/crash/send".equals(path) || "/api/crash/clear".equals(path)
                    || (showThemePacks && ("/api/themes/upload".equals(path)
                    || "/api/themes/activate".equals(path) || "/api/themes/delete".equals(path)));
        }
        return false;
    }

    private void sendJsonResp(OutputStream out, int code, String reason, JSONObject body) throws IOException {
        LocalHttpCodec.sendJson(out, code, reason, body);
    }

    private void handleProtectedRoute(LocalHttpCodec.HttpRequest req, OutputStream out, boolean showThemePacks) throws IOException {
        if ("GET".equals(req.method) && "/api/state".equals(req.path)) {
            JSONObject res = new JSONObject();
            LocalHttpCodec.putSafe(res, "ok", Boolean.TRUE);
            LocalHttpCodec.putSafe(res, "config", host.getSafeConfigJson());
            LocalHttpCodec.putSafe(res, "devices", host.getPamDevicesJson());
            LocalHttpCodec.putSafe(res, "updater", host.getUpdaterStatusJson());
            LocalHttpCodec.putSafe(res, "version", safeVersion());
            LocalHttpCodec.putSafe(res, "webUrl", getServerUrl());
            LocalHttpCodec.putSafe(res, "themePack", showThemePacks ? host.getThemePack() : Config.DEFAULT_THEME_PACK);
            LocalHttpCodec.putSafe(res, "effTheme", host.getEffTheme());
            JSONObject pal = showThemePacks ? host.getWebThemePaletteMap() : null;
            if (pal != null) LocalHttpCodec.putSafe(res, "themePalette", pal);
            LocalHttpCodec.putSafe(res, "presets", LocalHttpCodec.buildCityPresetsJson());
            sendJsonResp(out, 200, "OK", res); return;
        }
        if ("GET".equals(req.method) && "/api/themes".equals(req.path)) {
            JSONObject res = buildThemesResponse();
            sendJsonResp(out, 200, "OK", res); return;
        }
        if ("POST".equals(req.method) && "/api/themes/upload".equals(req.path)) {
            JSONObject up = host.uploadThemeZip(req.body);
            if (up == null || !up.optBoolean("ok", false)) {
                sendJsonResp(out, 400, "Bad Request", up != null ? up : LocalHttpCodec.errorJson("테마 팩 설치 실패"));
                return;
            }
            sendJsonResp(out, 200, "OK", up); return;
        }
        if ("POST".equals(req.method) && "/api/themes/activate".equals(req.path)) {
            JSONObject body = LocalHttpCodec.parseJsonBody(req.body);
            String id = body != null ? body.optString("id", "").trim() : "";
            if (id.isEmpty() || !host.activateThemePack(id)) {
                sendJsonResp(out, 400, "Bad Request", LocalHttpCodec.errorJson("존재하지 않거나 허용되지 않은 테마 ID입니다."));
                return;
            }
            sendJsonResp(out, 200, "OK", buildThemesResponse()); return;
        }
        if ("POST".equals(req.method) && "/api/themes/delete".equals(req.path)) {
            JSONObject body = LocalHttpCodec.parseJsonBody(req.body);
            String id = body != null ? body.optString("id", "").trim() : "";
            if (id.isEmpty() || !host.deleteThemePack(id)) {
                sendJsonResp(out, 400, "Bad Request", LocalHttpCodec.errorJson("기본 테마는 삭제할 수 없거나 존재하지 않는 테마입니다."));
                return;
            }
            sendJsonResp(out, 200, "OK", buildThemesResponse()); return;
        }
        if ("GET".equals(req.method) && "/api/ha/catalog".equals(req.path)) { sendJsonResp(out, 200, "OK", host.getHaCatalogJson()); return; }
        if ("GET".equals(req.method) && "/api/updater/status".equals(req.path)) { sendJsonResp(out, 200, "OK", host.getUpdaterStatusJson()); return; }
        if ("GET".equals(req.method) && "/api/diagnostics".equals(req.path)) {
            JSONObject diag = host.getDiagnosticsJson();
            sendJsonResp(out, 200, "OK", diag != null ? diag : new JSONObject()); return;
        }
        if ("POST".equals(req.method) && "/api/diagnostics/send".equals(req.path)) {
            JSONObject dr = host.sendDiagnosticsReport();
            sendJsonResp(out, 200, "OK", dr != null ? dr : LocalHttpCodec.errorJson("전송 실패")); return;
        }
        if ("GET".equals(req.method) && "/api/crash".equals(req.path)) {
            JSONObject cr = host.getCrashReportJson();
            sendJsonResp(out, 200, "OK", cr != null ? cr : new JSONObject()); return;
        }
        if ("POST".equals(req.method) && "/api/crash/send".equals(req.path)) {
            JSONObject sr = host.sendCrashReport();
            sendJsonResp(out, 200, "OK", sr != null ? sr : LocalHttpCodec.errorJson("전송 실패")); return;
        }
        if ("POST".equals(req.method) && "/api/crash/clear".equals(req.path)) {
            host.clearCrashReport();
            JSONObject resp = new JSONObject();
            LocalHttpCodec.putSafe(resp, "ok", Boolean.TRUE);
            sendJsonResp(out, 200, "OK", resp); return;
        }
        if ("GET".equals(req.method) && "/api/backup".equals(req.path)) {
            byte[] bytes = LocalHttpCodec.buildSecretFreeBackup(host.getSafeConfigJson()).toString().getBytes(StandardCharsets.UTF_8);
            Map<String, String> extra = new HashMap<String, String>();
            extra.put("Content-Disposition", "attachment; filename=\"wallpad-config-backup.json\"");
            LocalHttpCodec.sendResponseWithHeaders(out, 200, "OK", "application/json; charset=utf-8", bytes, extra); return;
        }
        if ("POST".equals(req.method) && ("/api/config".equals(req.path) || "/api/devices".equals(req.path) || "/api/restore".equals(req.path))) {
            JSONObject body = LocalHttpCodec.parseJsonBody(req.body);
            if (body == null) { sendJsonResp(out, 400, "Bad Request", LocalHttpCodec.errorJson("유효한 JSON 본문이 필요합니다.")); return; }
            JSONObject update = body;
            if ("/api/devices".equals(req.path) && !body.has("customization")) {
                update = new JSONObject();
                LocalHttpCodec.putSafe(update, "customization", body);
            }
            if (!host.applyConfigUpdate(update)) { sendJsonResp(out, 400, "Bad Request", LocalHttpCodec.errorJson("허용되지 않은 URL 또는 설정 값입니다.")); return; }
            JSONObject resp = new JSONObject();
            LocalHttpCodec.putSafe(resp, "ok", Boolean.TRUE);
            LocalHttpCodec.putSafe(resp, "config", host.getSafeConfigJson());
            sendJsonResp(out, 200, "OK", resp); return;
        }
        if ("POST".equals(req.method) && "/api/updater/check".equals(req.path)) { sendJsonResp(out, 200, "OK", host.checkUpdateNow()); return; }
        if ("POST".equals(req.method) && "/api/updater/install".equals(req.path)) { sendJsonResp(out, 200, "OK", host.startUpdateInstall()); return; }
        if ("POST".equals(req.method) && "/api/pin/custom".equals(req.path)) {
            JSONObject body = LocalHttpCodec.parseJsonBody(req.body);
            String err = host.setCustomSetupPin(body != null ? body.optString("pin", "") : "");
            if (err != null) { sendJsonResp(out, 400, "Bad Request", LocalHttpCodec.errorJson(err)); return; }
            clearAuthStateAndLockout();
            JSONObject resp = new JSONObject();
            LocalHttpCodec.putSafe(resp, "ok", Boolean.TRUE);
            sendJsonResp(out, 200, "OK", resp); return;
        }
        if ("POST".equals(req.method) && ("/api/pin/regenerate".equals(req.path) || "/api/reset".equals(req.path))) {
            String nextPin = "/api/reset".equals(req.path) ? host.resetToDefaults() : host.regenerateSetupPin();
            clearAuthStateAndLockout();
            JSONObject resp = new JSONObject();
            LocalHttpCodec.putSafe(resp, "ok", Boolean.TRUE);
            LocalHttpCodec.putSafe(resp, "pin", nextPin);
            sendJsonResp(out, 200, "OK", resp); return;
        }
        sendJsonResp(out, 404, "Not Found", LocalHttpCodec.errorJson("Not Found"));
    }

    private void handleAuthPost(LocalHttpCodec.HttpRequest req, OutputStream out) throws IOException {
        JSONObject body = LocalHttpCodec.parseJsonBody(req.body);
        String pin = body != null ? body.optString("pin", "").trim() : "";
        int status = verifyPinAtomically(pin);
        if (status == 429) {
            LocalHttpCodec.sendJson(out, 429, "Too Many Requests",
                    LocalHttpCodec.errorJson(buildLockoutErrorMessage()));
            return;
        }
        if (status != 200) {
            LocalHttpCodec.sendJson(out, 401, "Unauthorized",
                    LocalHttpCodec.errorJson("PIN 번호가 올바르지 않습니다."));
            return;
        }
        String token = issueSession();
        String cookie = LocalHttpCodec.SESSION_COOKIE_NAME + "=" + token + "; HttpOnly; SameSite=Strict; Path=/; Max-Age=1800";
        JSONObject ok = new JSONObject();
        LocalHttpCodec.putSafe(ok, "ok", Boolean.TRUE);
        LocalHttpCodec.sendResponse(out, 200, "OK", "application/json; charset=utf-8",
                ok.toString().getBytes(StandardCharsets.UTF_8), cookie);
    }

    private int authorizeRequest(LocalHttpCodec.HttpRequest req) {
        String headerPin = req.headers.get("x-wallpad-pin");
        if (headerPin != null) return verifyPinAtomically(headerPin.trim());
        String token = LocalHttpCodec.extractSessionCookie(req.headers.get("cookie"));
        if (token.isEmpty()) return 401;
        Long expiry = sessions.get(token);
        long now = System.currentTimeMillis();
        if (expiry == null || now > expiry.longValue()) {
            if (expiry != null) sessions.remove(token);
            return 401;
        }
        sessions.put(token, Long.valueOf(now + SESSION_TTL_MS));
        return 200;
    }

    private String buildLockoutErrorMessage() {
        if (hardLocked.get()) {
            return "PIN 오류 20회 초과로 잠겼습니다. 월패드 화면에서 'PIN 변경'을 눌러 해제하세요.";
        }
        int fails = failedAttempts.get();
        long mins = computeLockoutDurationMs(fails) / 60000L;
        if (mins <= 0L) mins = 5L;
        return "PIN 오류 횟수 초과로 " + mins + "분간 잠겼습니다.";
    }

    private int verifyPinAtomically(String candidate) {
        synchronized (authLock) {
            if (hardLocked.get()) return 429;
            long now = System.currentTimeMillis();
            long lockedUntil = lockoutUntilMs.get();
            if (lockedUntil > now) return 429; // never reset lockout counter on replay
            if (lockedUntil > 0L && now >= lockedUntil) {
                lockoutUntilMs.set(0L); // preserve failedAttempts for exponential backoff
            }
            String expected = host.getSetupPin();
            if (expected == null || expected.isEmpty() || candidate == null || candidate.isEmpty()) {
                return recordFailureLocked(now);
            }
            if (MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), candidate.getBytes(StandardCharsets.UTF_8))) {
                failedAttempts.set(0);
                lockoutUntilMs.set(0L);
                hardLocked.set(false);
                return 200;
            }
            return recordFailureLocked(now);
        }
    }

    private int recordFailureLocked(long now) {
        int fails = failedAttempts.incrementAndGet();
        if (fails >= HARD_LOCK_THRESHOLD) {
            hardLocked.set(true);
            lockoutUntilMs.set(Long.MAX_VALUE);
            return 429;
        }
        if (fails % 5 == 0) {
            lockoutUntilMs.set(now + computeLockoutDurationMs(fails));
            return 429;
        }
        return 401;
    }

    private String issueSession() {
        long now = System.currentTimeMillis();
        Iterator<Map.Entry<String, Long>> it = sessions.entrySet().iterator();
        while (it.hasNext()) if (now > it.next().getValue().longValue()) it.remove();
        byte[] buf = new byte[32];
        rng.nextBytes(buf);
        StringBuilder sb = new StringBuilder(64);
        for (int i = 0; i < buf.length; i++) sb.append(String.format(Locale.US, "%02x", Integer.valueOf(buf[i] & 0xFF)));
        String token = sb.toString();
        sessions.put(token, Long.valueOf(now + SESSION_TTL_MS));
        return token;
    }

    private JSONObject buildThemesResponse() {
        JSONObject base = host.getThemesListJson();
        JSONObject res = base != null ? base : new JSONObject();
        LocalHttpCodec.putSafe(res, "ok", Boolean.TRUE);
        if (!res.has("activeTheme")) LocalHttpCodec.putSafe(res, "activeTheme", host.getThemePack());
        if (!res.has("themes")) LocalHttpCodec.putSafe(res, "themes", new org.json.JSONArray());
        JSONObject pal = themePacksEnabled ? host.getWebThemePaletteMap() : null;
        if (pal != null) LocalHttpCodec.putSafe(res, "palette", pal);
        return res;
    }

    private String safeVersion() {
        String v = host.getAppVersion();
        return v == null || v.isEmpty() ? "1.0.0" : v;
    }
}
