package com.sobamemil.wallpad;

import android.util.Log;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class ElevatorClient {
    private static final String TAG = "ElevatorClient";
    private static final String REQ_STATUS =
            "<SOAP-ENV:Envelope xmlns:SOAP-ENV='http://schemas.xmlsoap.org/soap/envelope/' "
            + "xmlns:SOAP-ENC='http://schemas.xmlsoap.org/soap/encoding/' "
            + "xmlns:xsi='http://www.w3.org/2001/XMLSchema-instance' "
            + "xmlns:xsd='http://www.w3.org/2001/XMLSchema' "
            + "xmlns:ns='urn:ces'>"
            + "<SOAP-ENV:Body SOAP-ENV:encodingStyle='http://schemas.xmlsoap.org/soap/encoding/'>"
            + "<ns:getEvStatus><in>1</in></ns:getEvStatus>"
            + "</SOAP-ENV:Body></SOAP-ENV:Envelope>";

    private static final String REQ_CALL_FMT =
            "<SOAP-ENV:Envelope xmlns:SOAP-ENV='http://schemas.xmlsoap.org/soap/envelope/' "
            + "xmlns:SOAP-ENC='http://schemas.xmlsoap.org/soap/encoding/' "
            + "xmlns:xsi='http://www.w3.org/2001/XMLSchema-instance' "
            + "xmlns:xsd='http://www.w3.org/2001/XMLSchema' "
            + "xmlns:ns='urn:ces'>"
            + "<SOAP-ENV:Body SOAP-ENV:encodingStyle='http://schemas.xmlsoap.org/soap/encoding/'>"
            + "<ns:setEvStatusEach><in xsi:type='ns:inEvStatus'>"
            + "<dong>%s</dong><ho>%s</ho><callUp>%s</callUp><callDown>%s</callDown>"
            + "</in><isWallpad>1</isWallpad><nOrder>1</nOrder></ns:setEvStatusEach>"
            + "</SOAP-ENV:Body></SOAP-ENV:Envelope>";

    public interface Listener {
        void onElevatorUpdated(Status status);
    }

    public static class Status {
        public int floor = 0;
        public boolean basement = false;
        public int directionCode = 0;
        public String direction = "정지";
        public int evStatus = 0;
        public int callUp = 0;
        public int callDown = 0;
        public String floorLabel = "--";
        public String stateLabel = "조회 대기";
        public boolean calling = false;
        public String callDirection = "";
        public boolean online = false;
        public String updatedAt = "";
    }

    static final long ACTIVE_POLL_MS = 2000L;
    static final long MOVING_POLL_MS = 3000L;
    static final long AWAKE_IDLE_POLL_MS = 5000L;
    static final long STANDBY_IDLE_POLL_MS = 10000L;
    static final long HIDDEN_CARD_IDLE_POLL_MS = 300000L;

    private final Config config;
    private final String fixedDong;
    private final String fixedHo;
    private final String fixedAptServer;
    private final int fixedElevatorPort;
    private final Listener listener;
    private final Object sleepLock = new Object();
    private volatile boolean running = false;
    private volatile boolean standbyMode = false;
    private volatile int consecutiveFailures = 0;
    private volatile long fastPollUntilMs = 0L;
    private volatile String lastCallDir = "";
    private volatile long lastCallStartMs = 0L;
    private Thread pollThread;
    private volatile Status current = new Status();

    public ElevatorClient(Config config, Listener listener) {
        this.config = config;
        this.fixedDong = "";
        this.fixedHo = "";
        this.fixedAptServer = "";
        this.fixedElevatorPort = 0;
        this.listener = listener;
    }

    ElevatorClient(String dong, String ho, String aptServer, int elevatorPort, Listener listener) {
        this.config = null;
        this.fixedDong = dong == null ? "" : dong;
        this.fixedHo = ho == null ? "" : ho;
        this.fixedAptServer = aptServer == null ? "" : aptServer;
        this.fixedElevatorPort = elevatorPort;
        this.listener = listener;
    }

    private String getDong() { return config != null ? config.dong : fixedDong; }
    private String getHo() { return config != null ? config.ho : fixedHo; }
    private String getAptServer() { return config != null ? config.aptServer : fixedAptServer; }
    private int getElevatorPort() { return config != null ? config.elevatorPort : fixedElevatorPort; }

    public boolean isConfigured() {
        String srv = getAptServer();
        int port = getElevatorPort();
        return srv != null && !srv.isEmpty()
                && NetworkGuard.isPrivateLanHost(srv)
                && port >= 1 && port <= 65535
                && !getDong().isEmpty() && !getHo().isEmpty();
    }

    public static long computeBackoffMs(int consecutiveFailures) {
        if (consecutiveFailures <= 0) return 0L;
        if (consecutiveFailures == 1) return 10000L;
        if (consecutiveFailures == 2) return 30000L;
        if (consecutiveFailures == 3) return 60000L;
        if (consecutiveFailures == 4) return 180000L;
        return 300000L;
    }

    public static long computePollIntervalMs(boolean isCalling, boolean isStandby, int consecutiveFailures) {
        return computePollIntervalMs(isCalling, false, isStandby, consecutiveFailures, true);
    }

    public static long computePollIntervalMs(boolean isCalling, boolean isStandby,
                                             int consecutiveFailures, boolean elevatorCardVisible) {
        return computePollIntervalMs(isCalling, false, isStandby, consecutiveFailures, elevatorCardVisible);
    }

    public static long computePollIntervalMs(boolean isCalling, boolean isMoving, boolean isStandby,
                                             int consecutiveFailures, boolean elevatorCardVisible) {
        if (consecutiveFailures > 0) return computeBackoffMs(consecutiveFailures);
        if (isCalling) return ACTIVE_POLL_MS;
        if (!elevatorCardVisible) return HIDDEN_CARD_IDLE_POLL_MS;
        if (isMoving) return MOVING_POLL_MS;
        return isStandby ? STANDBY_IDLE_POLL_MS : AWAKE_IDLE_POLL_MS;
    }

    private boolean isElevatorCardVisible() {
        if (config == null) return true;
        DeviceCustomization dc = config.getCustomization();
        return dc == null || dc.showElevatorCard;
    }

    public void setStandbyMode(boolean standby) {
        boolean prev = this.standbyMode;
        this.standbyMode = standby;
        if (prev && !standby) {
            synchronized (sleepLock) {
                sleepLock.notifyAll();
            }
        }
    }

    public void onConfigReloaded() {
        consecutiveFailures = 0;
        synchronized (sleepLock) {
            sleepLock.notifyAll();
        }
    }

    public Status getStatus() {
        return current;
    }

    public JSONObject toJson() {
        Status s = current;
        JSONObject o = new JSONObject();
        try {
            o.put("floor", s.floor);
            o.put("basement", s.basement);
            o.put("floorLabel", s.floorLabel);
            o.put("directionCode", s.directionCode);
            o.put("direction", s.direction);
            o.put("evStatus", s.evStatus);
            o.put("callUp", s.callUp);
            o.put("callDown", s.callDown);
            o.put("calling", s.calling);
            o.put("callDirection", s.callDirection);
            o.put("stateLabel", s.stateLabel);
            o.put("online", s.online);
            o.put("updatedAt", s.updatedAt);
        } catch (Exception ignored) {}
        return o;
    }

    public void start() {
        if (running) return;
        running = true;
        pollThread = new Thread(new Runnable() {
            @Override
            public void run() {
                String prevSig = "";
                long lastHeartbeat = 0L;
                while (running) {
                    if (!isConfigured()) {
                        Status idle = new Status();
                        idle.online = false;
                        idle.stateLabel = "단지 엘리베이터 미설정";
                        current = idle;
                        if (!"IDLE".equals(prevSig)) {
                            prevSig = "IDLE";
                            if (listener != null) listener.onElevatorUpdated(idle);
                        }
                        synchronized (sleepLock) {
                            if (!running) break;
                            try {
                                sleepLock.wait(15000L);
                            } catch (InterruptedException ignored) {
                                break;
                            }
                        }
                        continue;
                    }
                    long now = System.currentTimeMillis();
                    boolean cardVisible = isElevatorCardVisible();
                    boolean callActive = now < fastPollUntilMs;
                    if (!cardVisible && !callActive) {
                        long hiddenWait = computePollIntervalMs(false, standbyMode, 0, false);
                        synchronized (sleepLock) {
                            if (!running) break;
                            try {
                                sleepLock.wait(hiddenWait);
                            } catch (InterruptedException ignored) {
                                break;
                            }
                        }
                        continue;
                    }
                    Status st = fetchStatus();
                    now = System.currentTimeMillis();
                    if (st.online) {
                        consecutiveFailures = 0;
                        // Only extend fast polling for active calls initiated for this unit (never neighbor rides).
                        if (st.calling) {
                            fastPollUntilMs = Math.max(fastPollUntilMs, now + 30000L);
                        }
                    } else if (consecutiveFailures < 100) {
                        consecutiveFailures++;
                    }
                    current = st;
                    String sig = st.floorLabel + "|" + st.directionCode + "|" + st.evStatus + "|" + st.callUp + "|" + st.callDown + "|" + st.calling + "|" + st.online;
                    if (!sig.equals(prevSig) || now - lastHeartbeat > 30000L) {
                        prevSig = sig;
                        lastHeartbeat = now;
                        if (listener != null) {
                            listener.onElevatorUpdated(st);
                        }
                    }
                    boolean moving = st.online && st.directionCode != 0;
                    long interval = computePollIntervalMs(now < fastPollUntilMs, moving, standbyMode, consecutiveFailures, cardVisible);
                    synchronized (sleepLock) {
                        if (!running) break;
                        try {
                            sleepLock.wait(interval);
                        } catch (InterruptedException ignored) {
                            break;
                        }
                    }
                }
            }
        }, "ElevatorPoll");
        pollThread.start();
    }

    public void stop() {
        running = false;
        synchronized (sleepLock) {
            sleepLock.notifyAll();
        }
        if (pollThread != null) {
            pollThread.interrupt();
        }
    }

    public void triggerFastPoll(long durationMs) {
        if (durationMs <= 0L) return;
        consecutiveFailures = 0;
        fastPollUntilMs = Math.max(fastPollUntilMs, System.currentTimeMillis() + durationMs);
        synchronized (sleepLock) {
            sleepLock.notifyAll();
        }
    }

    public void requestImmediateRefresh() {
        triggerFastPoll(15000L);
    }

    public boolean callElevator(final boolean isUp) {
        if (isMainThread()) {
            final boolean[] res = new boolean[]{false};
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    res[0] = callElevatorInternal(isUp);
                }
            }, "ElevatorCallBg");
            t.start();
            try {
                t.join(8000L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return res[0];
        }
        return callElevatorInternal(isUp);
    }

    private static boolean isMainThread() {
        try {
            android.os.Looper main = android.os.Looper.getMainLooper();
            return main != null && main.getThread() == Thread.currentThread();
        } catch (Throwable ignored) {
            return false;
        }
    }

    private boolean callElevatorInternal(boolean isUp) {
        if (!isConfigured()) {
            Log.i(TAG, "callElevator skipped: elevator not configured");
            return false;
        }
        String up = isUp ? "1" : "0";
        String down = isUp ? "0" : "1";
        String body = String.format(Locale.US, REQ_CALL_FMT, getDong(), getHo(), up, down);
        for (int attempt = 1; attempt <= 2; attempt++) {
            try {
                String resp = postSoap(body);
                Matcher m = Pattern.compile("<out>(-?\\d+)</out>").matcher(resp);
                String code = m.find() ? m.group(1) : "";
                Log.i(TAG, "callElevator(up=" + isUp + ", attempt=" + attempt + ") resp=" + code);
                if ("0".equals(code) || resp.contains("<out>0</out>")) {
                    lastCallDir = isUp ? "up" : "down";
                    lastCallStartMs = System.currentTimeMillis();
                    consecutiveFailures = 0;
                    fastPollUntilMs = lastCallStartMs + 120000L;
                    synchronized (sleepLock) {
                        sleepLock.notifyAll();
                    }
                    // Trigger immediate refresh
                    Status st = fetchStatus();
                    current = st;
                    if (listener != null) listener.onElevatorUpdated(st);
                    return true;
                }
                String rawSnippet = resp.length() > 160 ? resp.substring(0, 160) : resp;
                Log.w(TAG, "callElevator(up=" + isUp + ", attempt=" + attempt + ") non-zero code=" + code + " raw=" + rawSnippet);
            } catch (Exception e) {
                if (attempt == 1) {
                    Log.w(TAG, "callElevator(up=" + isUp + ") attempt 1 failed: " + e.getMessage(), e);
                } else {
                    Log.e(TAG, "callElevator(up=" + isUp + ") attempt 2 failed: " + e.getMessage(), e);
                }
            }
            if (attempt == 1) {
                try {
                    Thread.sleep(800L);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        return false;
    }

    private Status fetchStatus() {
        Status st = new Status();
        try {
            String xml = postSoap(REQ_STATUS);
            int carFloor = extractInt(xml, "carFloor", 0);
            int isBase = extractInt(xml, "isBasement", 0);
            int dir = extractInt(xml, "carDirection", 0);
            int evSt = extractInt(xml, "evStatus", 0);
            int cUp = extractInt(xml, "callUp", 0);
            int cDown = extractInt(xml, "callDown", 0);

            st.floor = carFloor;
            st.basement = (isBase == 1);
            st.directionCode = dir;
            st.direction = (dir == 1) ? "상승" : (dir == 2 ? "하강" : "정지");
            st.evStatus = evSt;
            st.callUp = cUp;
            st.callDown = cDown;
            st.floorLabel = (carFloor > 0) ? (st.basement ? ("B" + carFloor) : (carFloor + "F")) : "--";
            long now = System.currentTimeMillis();
            boolean recentUserCall = (now - lastCallStartMs) < 90000L && !lastCallDir.isEmpty();
            st.calling = (cUp == 1 || cDown == 1 || evSt == 9 || recentUserCall);
            if (cUp == 1) st.callDirection = "up";
            else if (cDown == 1) st.callDirection = "down";
            else if (recentUserCall) st.callDirection = lastCallDir;
            else st.callDirection = "";

            if (evSt == 9) {
                st.stateLabel = "도착 완료";
                lastCallDir = "";
            } else if (st.calling && dir == 1) {
                st.stateLabel = "상승 이동 중";
            } else if (st.calling && dir == 2) {
                st.stateLabel = "하강 이동 중";
            } else if (st.calling) {
                st.stateLabel = "호출 대기 중";
            } else if (dir == 1) {
                st.stateLabel = "상승 중";
            } else if (dir == 2) {
                st.stateLabel = "하강 중";
            } else {
                st.stateLabel = st.floorLabel + " 정지";
            }
            st.online = (carFloor > 0);
            st.updatedAt = new SimpleDateFormat("HH:mm:ss", Locale.KOREA).format(new Date());
        } catch (Exception e) {
            st.online = false;
            st.stateLabel = "엘리베이터 연결 대기";
            Log.w(TAG, "fetchStatus error: " + e.getMessage());
        }
        return st;
    }

    private String postSoap(String body) throws Exception {
        String endpoint = "http://" + getAptServer() + ":" + getElevatorPort() + "/";
        if (!NetworkGuard.isAllowedHttpUrl(endpoint)) {
            throw new SecurityException("Disallowed elevator endpoint");
        }
        HttpURLConnection conn = (HttpURLConnection) new URL(endpoint).openConnection();
        conn.setRequestMethod("POST");
        conn.setConnectTimeout(3000);
        conn.setReadTimeout(3000);
        conn.setDoOutput(true);
        conn.setRequestProperty("Content-Type", "text/plain; charset=utf-8");
        byte[] bytes = body.getBytes("UTF-8");
        conn.setFixedLengthStreamingMode(bytes.length);
        OutputStream os = conn.getOutputStream();
        os.write(bytes);
        os.flush();
        os.close();
        int code = conn.getResponseCode();
        InputStream is = (code >= 200 && code < 400) ? conn.getInputStream() : conn.getErrorStream();
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        if (is != null) {
            byte[] buf = new byte[2048];
            int n;
            while ((n = is.read(buf)) > 0) baos.write(buf, 0, n);
            is.close();
        }
        conn.disconnect();
        return baos.toString("UTF-8");
    }

    private static int extractInt(String xml, String tag, int def) {
        Matcher m = Pattern.compile("<" + tag + ">\\s*(-?\\d+)\\s*</" + tag + ">").matcher(xml);
        if (m.find()) {
            try { return Integer.parseInt(m.group(1)); } catch (Exception ignored) {}
        }
        return def;
    }
}
