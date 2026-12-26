package com.sobamemil.wallpad;

import android.util.Base64;
import android.util.Log;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLPeerUnverifiedException;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * Dynamic Home Assistant WebSocket + REST client.
 * Zero hardcoded personal entity IDs. Stays cleanly idle in Standalone Mode.
 */
public class HaRestClient {
    private static final String TAG = "HaRestClient";
    private static final String WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";
    private static final Set<String> CATALOG_DOMAINS = new HashSet<>(Arrays.asList(
            "light", "cover", "climate", "fan", "vacuum", "switch",
            "humidifier", "media_player", "water_heater", "lawn_mower", "valve",
            "sensor", "binary_sensor", "weather", "person"
    ));

    public interface Listener {
        void onHaStateChanged();
    }

    public interface CatalogCallback {
        void onCatalogReady(JSONObject catalog);
    }

    private final Config config;
    private final Listener listener;
    private final ExecutorService serviceExec = Executors.newSingleThreadExecutor();
    private final Map<String, JSONObject> states = new ConcurrentHashMap<>();
    private final Map<String, Long> lastPowerBucket = new ConcurrentHashMap<>();
    private final SecureRandom rng = new SecureRandom();
    private final Object wsWriteLock = new Object();
    private final Object wakeLock = new Object();
    private final AtomicInteger wsMsgId = new AtomicInteger(1);

    private volatile JSONArray dailyForecast = new JSONArray();
    private volatile JSONArray hourlyForecast = new JSONArray();
    private volatile long lastForecastMs = 0L;
    private volatile boolean online = false;
    private volatile boolean wsConnected = false;
    private volatile boolean running = false;
    private volatile String lastSignature = "";
    private volatile Socket wsSocket;
    private volatile OutputStream wsOut;
    private Thread wsThread;
    private Thread wsPingThread;

    public HaRestClient(Config config, Listener listener) {
        this.config = config;
        this.listener = listener;
    }

    public boolean isOnline() { return online; }
    public boolean isWsConnected() { return wsConnected; }

    public String getEntityState(String entityId) {
        if (entityId == null || entityId.isEmpty()) return "";
        JSONObject obj = states.get(entityId);
        return obj != null ? obj.optString("state", "") : "";
    }

    public JSONObject toJson() {
        JSONObject root = new JSONObject();
        try {
            root.put("online", online);
            JSONObject map = new JSONObject();
            for (String key : states.keySet()) {
                JSONObject st = states.get(key);
                if (st != null) map.put(key, st);
            }
            root.put("entities", map);
            JSONObject fc = new JSONObject();
            fc.put("daily", dailyForecast);
            fc.put("hourly", hourlyForecast);
            root.put("forecasts", fc);
        } catch (Exception ignored) {}
        return root;
    }

    public void start() {
        if (running) return;
        running = true;
        wsThread = new Thread(new Runnable() {
            @Override
            public void run() {
                int backoffMs = 2000;
                while (running) {
                    if (!config.isHaConfigured()) {
                        markOffline();
                        waitForWake(15000L);
                        continue;
                    }
                    try {
                        connectAndStreamWs();
                        backoffMs = 2000;
                    } catch (Exception e) {
                        Log.w(TAG, "HA WebSocket ended: " + e.getMessage());
                    }
                    closeWsSocket();
                    if (!running) break;
                    if (config.isHaConfigured()) {
                        pollOnce();
                        waitForWake(backoffMs);
                        backoffMs = Math.min(backoffMs * 2, 15000);
                    }
                }
            }
        }, "HaWsLoop");
        wsThread.setDaemon(true);
        wsThread.start();
    }

    public void stop() {
        running = false;
        wakeLoop();
        closeWsSocket();
        if (wsThread != null) wsThread.interrupt();
        if (wsPingThread != null) wsPingThread.interrupt();
        serviceExec.shutdownNow();
    }

    public void triggerReconnect() {
        lastForecastMs = 0L;
        if (!config.isHaConfigured()) {
            states.clear();
            dailyForecast = new JSONArray();
            hourlyForecast = new JSONArray();
            closeWsSocket();
            markOffline();
            wakeLoop();
            return;
        }
        closeWsSocket();
        wakeLoop();
        serviceExec.execute(new Runnable() {
            @Override public void run() { pollOnce(); }
        });
    }

    public void refreshForecastsAsync() {
        if (!config.isHaConfigured()) return;
        serviceExec.execute(new Runnable() {
            @Override public void run() { refreshForecastsInternal(); }
        });
    }

    public void callServiceAsync(final String domain, final String service, final String dataJson) {
        if (!config.isHaConfigured() || domain == null || service == null
                || !domain.matches("^[a-z0-9_]+$") || !service.matches("^[a-z0-9_]+$")) {
            return;
        }
        final String base = config.haUrl.replaceAll("/+$", "");
        final String urlStr = base + "/api/services/" + domain + "/" + service;
        if (!NetworkGuard.isAllowedUrl(urlStr)) {
            Log.w(TAG, "Blocked disallowed HA service URL");
            return;
        }
        serviceExec.execute(new Runnable() {
            @Override
            public void run() {
                HttpURLConnection conn = null;
                try {
                    conn = (HttpURLConnection) new URL(urlStr).openConnection();
                    conn.setRequestMethod("POST");
                    conn.setConnectTimeout(4000);
                    conn.setReadTimeout(5000);
                    conn.setRequestProperty("Authorization", "Bearer " + config.haToken);
                    conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                    conn.setDoOutput(true);
                    byte[] payload = (dataJson == null || dataJson.isEmpty() ? "{}" : dataJson).getBytes("UTF-8");
                    conn.setFixedLengthStreamingMode(payload.length);
                    OutputStream os = conn.getOutputStream();
                    os.write(payload);
                    os.flush();
                    os.close();
                    int code = conn.getResponseCode();
                    Log.i(TAG, "HA service " + domain + "." + service + " -> HTTP " + code);
                    if (!wsConnected) {
                        Thread.sleep(400L);
                        pollOnce();
                    }
                } catch (Exception e) {
                    Log.w(TAG, "callService failed: " + domain + "." + service + " " + e.getMessage());
                } finally {
                    if (conn != null) conn.disconnect();
                }
            }
        });
    }

    /**
     * Fetches domain-grouped HA entity catalog from /api/states for Setup UI selection.
     */
    public JSONObject fetchEntityCatalog() {
        JSONObject result = new JSONObject();
        try {
            if (!config.isHaConfigured()) {
                result.put("ok", false);
                result.put("error", "HA가 설정되지 않았습니다.");
                return result;
            }
            String urlStr = config.haUrl.replaceAll("/+$", "") + "/api/states";
            if (!NetworkGuard.isAllowedUrl(urlStr)) {
                result.put("ok", false);
                result.put("error", "허용되지 않은 HA URL입니다 (LAN HTTP 또는 공개 HTTPS만 허용).");
                return result;
            }
            String body = httpGetJson(urlStr, config.haToken, 5000, 8000);
            JSONArray arr = new JSONArray(body);
            JSONObject domains = new JSONObject();
            for (String d : CATALOG_DOMAINS) domains.put(d, new JSONArray());
            for (int i = 0; i < arr.length(); i++) {
                JSONObject item = arr.optJSONObject(i);
                if (item == null) continue;
                String eid = item.optString("entity_id", "").trim().toLowerCase(Locale.US);
                int dot = eid.indexOf('.');
                if (dot <= 0) continue;
                String dom = eid.substring(0, dot);
                if (!CATALOG_DOMAINS.contains(dom)) continue;
                JSONObject attrs = item.optJSONObject("attributes");
                String fname = attrs != null ? attrs.optString("friendly_name", eid) : eid;
                String dclass = attrs != null ? attrs.optString("device_class", "") : "";
                JSONObject row = new JSONObject();
                row.put("entity_id", eid);
                row.put("name", fname);
                row.put("state", item.optString("state", ""));
                row.put("device_class", dclass);
                domains.getJSONArray(dom).put(row);
            }
            result.put("ok", true);
            result.put("domains", domains);
        } catch (Exception e) {
            try {
                result.put("ok", false);
                result.put("error", e.getMessage() != null ? e.getMessage() : "HA 연결 실패");
            } catch (Exception ignored) {}
        }
        return result;
    }

    public void fetchEntityCatalogAsync(final CatalogCallback cb) {
        serviceExec.execute(new Runnable() {
            @Override
            public void run() {
                JSONObject cat = fetchEntityCatalog();
                if (cb != null) cb.onCatalogReady(cat);
            }
        });
    }

    // ---------- Real-Time WebSocket Client ----------

    private void connectAndStreamWs() throws Exception {
        String base = config.haUrl.replaceAll("/+$", "");
        if (!NetworkGuard.isAllowedUrl(base)) {
            throw new SecurityException("Disallowed HA URL");
        }
        URL u = new URL(base + "/api/websocket");
        boolean useTls = "https".equalsIgnoreCase(u.getProtocol());
        String host = u.getHost();
        int port = u.getPort() > 0 ? u.getPort() : (useTls ? 443 : 80);

        Socket s;
        if (useTls) {
            Socket plain = null;
            SSLSocket ssl = null;
            try {
                plain = new Socket();
                plain.connect(new InetSocketAddress(host, port), 5000);
                plain.setSoTimeout(45000);
                ssl = (SSLSocket) ((SSLSocketFactory) SSLSocketFactory.getDefault())
                        .createSocket(plain, host, port, true);
                SSLParameters sslParams = ssl.getSSLParameters();
                sslParams.setEndpointIdentificationAlgorithm("HTTPS");
                ssl.setSSLParameters(sslParams);
                ssl.startHandshake();
                if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(host, ssl.getSession())) {
                    throw new SSLPeerUnverifiedException("Hostname verification failed for " + host);
                }
                s = ssl;
            } catch (Exception e) {
                if (ssl != null) {
                    try { ssl.close(); } catch (Exception ignored) {}
                } else if (plain != null) {
                    try { plain.close(); } catch (Exception ignored) {}
                }
                throw e;
            }
        } else {
            s = new Socket();
            s.connect(new InetSocketAddress(host, port), 5000);
        }
        s.setSoTimeout(45000);
        s.setTcpNoDelay(true);
        this.wsSocket = s;
        this.wsOut = s.getOutputStream();

        byte[] keyBytes = new byte[16];
        rng.nextBytes(keyBytes);
        String secKey = Base64.encodeToString(keyBytes, Base64.NO_WRAP);
        String hostHdr = (port == 80 || port == 443) ? host : (host + ":" + port);
        String req = "GET " + u.getPath() + " HTTP/1.1\r\n"
                + "Host: " + hostHdr + "\r\n"
                + "Upgrade: websocket\r\n"
                + "Connection: Upgrade\r\n"
                + "Sec-WebSocket-Key: " + secKey + "\r\n"
                + "Sec-WebSocket-Version: 13\r\n\r\n";
        synchronized (wsWriteLock) {
            wsOut.write(req.getBytes("UTF-8"));
            wsOut.flush();
        }

        BufferedInputStream bis = new BufferedInputStream(s.getInputStream(), 8192);
        String statusLine = readAsciiLine(bis);
        if (statusLine == null || !statusLine.contains(" 101 ")) {
            throw new Exception("WS handshake rejected: " + statusLine);
        }
        String expectedAccept = computeWsAccept(secKey);
        boolean acceptOk = false;
        String hLine;
        while ((hLine = readAsciiLine(bis)) != null && !hLine.isEmpty()) {
            int col = hLine.indexOf(':');
            if (col > 0 && "sec-websocket-accept".equalsIgnoreCase(hLine.substring(0, col).trim())) {
                acceptOk = expectedAccept.equals(hLine.substring(col + 1).trim());
            }
        }
        if (!acceptOk) throw new Exception("Invalid Sec-WebSocket-Accept");

        DataInputStream din = new DataInputStream(bis);
        String firstMsg = readNextWsTextMessage(din, s);
        if (firstMsg == null || !firstMsg.contains("auth_required")) {
            throw new Exception("Expected auth_required");
        }
        JSONObject authObj = new JSONObject();
        authObj.put("type", "auth");
        authObj.put("access_token", config.haToken);
        sendWsTextFrame(authObj.toString());

        String authResp = readNextWsTextMessage(din, s);
        if (authResp == null || !authResp.contains("auth_ok")) {
            throw new Exception("HA WS auth failed");
        }

        wsConnected = true;
        online = true;
        pollOnce();

        JSONObject subObj = new JSONObject();
        subObj.put("id", wsMsgId.getAndIncrement());
        subObj.put("type", "subscribe_events");
        subObj.put("event_type", "state_changed");
        sendWsTextFrame(subObj.toString());
        Log.i(TAG, "HA WebSocket connected & subscribed (" + hostHdr + ")");
        startWsPingThread(s);

        while (running && wsConnected && wsSocket == s) {
            String msg;
            try {
                msg = readNextWsTextMessage(din, s);
            } catch (SocketTimeoutException timeout) {
                continue;
            }
            if (msg == null) throw new Exception("WS closed");
            handleWsTextMessage(msg);
        }
    }

    private void handleWsTextMessage(String msg) {
        if (!msg.contains("\"state_changed\"")) return;
        int dataIdx = msg.indexOf("\"data\"");
        if (dataIdx < 0) return;
        int eidKeyIdx = msg.indexOf("\"entity_id\":\"", dataIdx);
        if (eidKeyIdx < 0) return;
        int eidStart = eidKeyIdx + 13;
        int eidEnd = msg.indexOf('"', eidStart);
        if (eidEnd <= eidStart) return;
        String eid = msg.substring(eidStart, eidEnd);
        if (!isWatchedEntity(eid)) return;

        try {
            JSONObject evt = new JSONObject(msg).optJSONObject("event");
            JSONObject data = evt != null ? evt.optJSONObject("data") : null;
            JSONObject newState = data != null ? data.optJSONObject("new_state") : null;
            if (newState == null) return;
            JSONObject compact = buildCompactEntity(eid, newState);
            JSONObject prev = states.put(eid, compact);
            boolean changed = (prev == null);
            if (!changed) {
                if (isNoisyPowerEntity(eid)) {
                    try {
                        long bucket = Math.round(Double.parseDouble(compact.optString("state", "0")) / 5.0) * 5L;
                        Long prevBucket = lastPowerBucket.put(eid, bucket);
                        changed = (prevBucket == null || prevBucket.longValue() != bucket);
                    } catch (Exception ignored) {
                        changed = true;
                    }
                } else {
                    changed = !compact.toString().equals(prev.toString());
                }
            }
            if (changed && listener != null) listener.onHaStateChanged();
        } catch (Exception e) {
            Log.w(TAG, "WS state_changed parse error: " + e.getMessage());
        }
    }

    private void startWsPingThread(final Socket owner) {
        if (wsPingThread != null) wsPingThread.interrupt();
        wsPingThread = new Thread(new Runnable() {
            @Override
            public void run() {
                while (running && wsConnected && wsSocket == owner) {
                    try { Thread.sleep(30000L); } catch (InterruptedException ignored) { break; }
                    if (!running || !wsConnected || wsSocket != owner) break;
                    try {
                        JSONObject ping = new JSONObject();
                        ping.put("id", wsMsgId.getAndIncrement());
                        ping.put("type", "ping");
                        sendWsTextFrame(ping.toString());
                        long nowMs = System.currentTimeMillis();
                        if (dailyForecast.length() == 0 || (nowMs - lastForecastMs) >= 600000L) {
                            refreshForecastsAsync();
                        }
                    } catch (Exception e) {
                        closeWsSocket();
                        break;
                    }
                }
            }
        }, "HaWsPing");
        wsPingThread.setDaemon(true);
        wsPingThread.start();
    }

    private String readNextWsTextMessage(DataInputStream din, Socket owner) throws Exception {
        ByteArrayOutputStream fragBuf = null;
        int fragOpcode = -1;
        while (running && wsSocket == owner) {
            int b0;
            try { b0 = din.readUnsignedByte(); } catch (EOFException eof) { return null; }
            int b1 = din.readUnsignedByte();
            boolean fin = (b0 & 0x80) != 0;
            int opcode = b0 & 0x0F;
            boolean masked = (b1 & 0x80) != 0;
            long len = b1 & 0x7F;
            if (len == 126) len = din.readUnsignedShort();
            else if (len == 127) len = din.readLong();
            if (len < 0 || len > 4194304L) throw new Exception("WS frame too large");
            byte[] mask = null;
            if (masked) { mask = new byte[4]; din.readFully(mask); }
            byte[] payload = new byte[(int) len];
            if (payload.length > 0) {
                din.readFully(payload);
                if (mask != null) for (int i = 0; i < payload.length; i++) payload[i] ^= mask[i & 3];
            }
            if (opcode == 0x8) return null;
            if (opcode == 0x9) { sendWsRawFrame(0xA, payload); continue; }
            if (opcode == 0xA) continue;
            if (opcode == 0x0 && fragBuf != null) {
                fragBuf.write(payload);
                if (fin) {
                    byte[] full = fragBuf.toByteArray();
                    fragBuf = null;
                    int op = fragOpcode;
                    fragOpcode = -1;
                    if (op == 0x1) return new String(full, "UTF-8");
                }
            } else if (!fin) {
                fragOpcode = opcode;
                fragBuf = new ByteArrayOutputStream();
                fragBuf.write(payload);
            } else if (opcode == 0x1) {
                return new String(payload, "UTF-8");
            }
        }
        return null;
    }

    private void sendWsTextFrame(String text) throws Exception {
        sendWsRawFrame(0x1, text.getBytes("UTF-8"));
    }

    private void sendWsRawFrame(int opcode, byte[] payload) throws Exception {
        byte[] mask = new byte[4];
        rng.nextBytes(mask);
        int len = payload != null ? payload.length : 0;
        ByteArrayOutputStream frame = new ByteArrayOutputStream(14 + len);
        frame.write(0x80 | (opcode & 0x0F));
        if (len < 126) frame.write(0x80 | len);
        else if (len <= 65535) { frame.write(0x80 | 126); frame.write((len >> 8) & 0xFF); frame.write(len & 0xFF); }
        else {
            frame.write(0x80 | 127);
            for (int shift = 56; shift >= 0; shift -= 8) frame.write((int) ((len >>> shift) & 0xFF));
        }
        frame.write(mask);
        for (int i = 0; i < len; i++) frame.write(payload[i] ^ mask[i & 3]);
        synchronized (wsWriteLock) {
            if (wsOut == null) throw new Exception("WS output closed");
            wsOut.write(frame.toByteArray());
            wsOut.flush();
        }
    }

    private void closeWsSocket() {
        wsConnected = false;
        Socket s = wsSocket;
        wsSocket = null;
        wsOut = null;
        if (s != null) try { s.close(); } catch (Exception ignored) {}
    }

    private boolean isWatchedEntity(String eid) {
        if (eid == null || eid.isEmpty()) return false;
        DeviceCustomization dc = config.getCustomization();
        if (dc != null && dc.getAllWatchedHaEntities().contains(eid)) return true;
        return !config.personEntity.isEmpty() && config.personEntity.equals(eid);
    }

    private boolean isNoisyPowerEntity(String eid) {
        DeviceCustomization dc = config.getCustomization();
        return dc != null && !dc.powerSensorEntity.isEmpty() && dc.powerSensorEntity.equals(eid);
    }

    private JSONObject buildCompactEntity(String eid, JSONObject item) throws Exception {
        JSONObject compact = new JSONObject();
        String rawState = item.optString("state", "unknown");
        if (isNoisyPowerEntity(eid)) {
            try { rawState = String.valueOf(Math.round(Double.parseDouble(rawState))); } catch (Exception ignored) {}
        }
        compact.put("state", rawState);
        JSONObject attrs = item.optJSONObject("attributes");
        if (attrs != null) {
            JSONObject keep = new JSONObject();
            String[] keys = new String[] {
                    "brightness", "current_position", "temperature", "current_temperature",
                    "hvac_action", "wind_speed", "wind_bearing", "cloud_coverage", "uv_index",
                    "pressure", "visibility", "precipitation", "apparent_temperature", "dew_point",
                    "humidity", "battery_level", "status", "friendly_name", "elevation", "azimuth",
                    "rising", "next_setting", "next_rising", "unit_of_measurement", "device_class",
                    "percentage", "preset_mode", "oscillating", "supported_features"
            };
            for (int i = 0; i < keys.length; i++) copyIfPresent(attrs, keep, keys[i]);
            compact.put("attributes", keep);
        }
        return compact;
    }

    private void pollOnce() {
        if (!config.isHaConfigured()) {
            markOffline();
            return;
        }
        try {
            String urlStr = config.haUrl.replaceAll("/+$", "") + "/api/states";
            if (!NetworkGuard.isAllowedUrl(urlStr)) {
                markOffline();
                return;
            }
            JSONArray arr = new JSONArray(httpGetJson(urlStr, config.haToken, 3000, 5000));
            StringBuilder sig = new StringBuilder();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject item = arr.optJSONObject(i);
                if (item == null) continue;
                String eid = item.optString("entity_id", "");
                if (!isWatchedEntity(eid)) continue;
                JSONObject compact = buildCompactEntity(eid, item);
                states.put(eid, compact);
                sig.append(eid).append('=').append(compact.optString("state", "")).append(';');
            }
            long nowMs = System.currentTimeMillis();
            if (dailyForecast.length() == 0 || (nowMs - lastForecastMs) >= 600000L) {
                refreshForecastsInternal();
            }
            boolean wasOnline = online;
            online = true;
            String sStr = sig.toString() + "|fc=" + dailyForecast.length() + ":" + hourlyForecast.length();
            if (!wasOnline || !sStr.equals(lastSignature)) {
                lastSignature = sStr;
                if (listener != null) listener.onHaStateChanged();
            }
        } catch (Exception e) {
            markOffline();
        }
    }

    private synchronized void refreshForecastsInternal() {
        DeviceCustomization dc = config.getCustomization();
        String weatherEid = dc != null ? dc.weatherEntity : "";
        if (weatherEid.isEmpty() || !config.isHaConfigured()) return;
        try {
            JSONArray daily = fetchForecastList(weatherEid, "daily");
            JSONArray hourly = fetchForecastList(weatherEid, "hourly");
            JSONArray dTrim = new JSONArray();
            for (int i = 0; i < Math.min(7, daily.length()); i++) dTrim.put(daily.optJSONObject(i));
            JSONArray hTrim = new JSONArray();
            for (int j = 0; j < hourly.length() && hTrim.length() < 8; j += 3) hTrim.put(hourly.optJSONObject(j));
            if (dTrim.length() > 0) dailyForecast = dTrim;
            if (hTrim.length() > 0) hourlyForecast = hTrim;
            lastForecastMs = System.currentTimeMillis();
            if (listener != null) listener.onHaStateChanged();
        } catch (Exception e) {
            Log.w(TAG, "refreshForecastsInternal failed: " + e.getMessage());
        }
    }

    private JSONArray fetchForecastList(String entityId, String type) {
        HttpURLConnection conn = null;
        try {
            String urlStr = config.haUrl.replaceAll("/+$", "") + "/api/services/weather/get_forecasts?return_response";
            if (!NetworkGuard.isAllowedUrl(urlStr)) return new JSONArray();
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(4000);
            conn.setReadTimeout(6000);
            conn.setRequestProperty("Authorization", "Bearer " + config.haToken);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setDoOutput(true);
            byte[] payload = new JSONObject().put("entity_id", entityId).put("type", type).toString().getBytes("UTF-8");
            conn.setFixedLengthStreamingMode(payload.length);
            OutputStream os = conn.getOutputStream();
            os.write(payload);
            os.flush();
            os.close();
            if (conn.getResponseCode() != 200) return new JSONArray();
            String body = readStream(conn.getInputStream());
            JSONObject svcResp = new JSONObject(body).optJSONObject("service_response");
            JSONObject entObj = svcResp != null ? svcResp.optJSONObject(entityId) : null;
            JSONArray fc = entObj != null ? entObj.optJSONArray("forecast") : null;
            return fc != null ? fc : new JSONArray();
        } catch (Exception e) {
            return new JSONArray();
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static String httpGetJson(String urlStr, String token, int connMs, int readMs) throws Exception {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(connMs);
            conn.setReadTimeout(readMs);
            conn.setRequestProperty("Authorization", "Bearer " + token);
            int code = conn.getResponseCode();
            if (code != 200) throw new Exception("HTTP " + code);
            return readStream(conn.getInputStream());
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static String readStream(InputStream is) throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = is.read(buf)) > 0) baos.write(buf, 0, n);
        is.close();
        return baos.toString("UTF-8");
    }

    private static String readAsciiLine(InputStream is) throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream(128);
        int b;
        while ((b = is.read()) != -1) {
            if (b == '\n') break;
            if (b != '\r') baos.write(b);
            if (baos.size() > 8192) throw new Exception("HTTP header line too long");
        }
        return (b == -1 && baos.size() == 0) ? null : baos.toString("UTF-8");
    }

    private static String computeWsAccept(String secKey) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-1");
        return Base64.encodeToString(md.digest((secKey + WS_GUID).getBytes("UTF-8")), Base64.NO_WRAP);
    }

    private void markOffline() {
        if (online) {
            online = false;
            if (listener != null) listener.onHaStateChanged();
        }
    }

    private void waitForWake(long ms) {
        synchronized (wakeLock) {
            if (!running) return;
            try { wakeLock.wait(ms); } catch (InterruptedException ignored) {}
        }
    }

    private void wakeLoop() {
        synchronized (wakeLock) { wakeLock.notifyAll(); }
    }

    private static void copyIfPresent(JSONObject src, JSONObject dst, String key) {
        if (src.has(key) && !src.isNull(key)) {
            try { dst.put(key, src.get(key)); } catch (Exception ignored) {}
        }
    }
}
