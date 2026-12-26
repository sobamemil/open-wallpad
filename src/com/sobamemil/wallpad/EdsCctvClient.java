package com.sobamemil.wallpad;

import android.util.Log;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLSession;

public class EdsCctvClient {
    private static final String TAG = "EdsCctvClient";

    public interface Listener {
        void onEdsCctvUpdated();
    }

    public static class EdsData {
        public volatile boolean available = false;
        public volatile String rawSummary = "미수신";
        public volatile String serviceList = "";
        public volatile String meteringRaw = "";
        public volatile String elecMonth = "";
        public volatile String waterMonth = "";
        public volatile String gasMonth = "";
        public volatile String updatedAt = "";
    }

    public static class CctvInfo {
        public volatile boolean available = false;
        public volatile String rawSummary = "미조회";
        public final JSONArray channels = new JSONArray();
    }

    private final Config config;
    private final Listener listener;
    private volatile boolean running = false;
    private Thread workerThread;

    public final EdsData eds = new EdsData();
    public final CctvInfo cctv = new CctvInfo();

    public EdsCctvClient(Config config, Listener listener) {
        this.config = config;
        this.listener = listener;
    }

    public JSONObject toJson() {
        JSONObject o = new JSONObject();
        try {
            JSONObject e = new JSONObject();
            e.put("available", eds.available);
            e.put("summary", eds.rawSummary);
            e.put("elecMonth", eds.elecMonth);
            e.put("waterMonth", eds.waterMonth);
            e.put("gasMonth", eds.gasMonth);
            e.put("updatedAt", eds.updatedAt);
            o.put("eds", e);

            JSONObject c = new JSONObject();
            c.put("available", cctv.available);
            c.put("summary", cctv.rawSummary);
            c.put("count", cctv.channels.length());
            o.put("cctv", c);
        } catch (Exception ignored) {}
        return o;
    }

    public void start() {
        if (running) return;
        running = true;
        // Apartment server returns empty EDS metering and CCTV opens via native Commax app.
        // Skip periodic background TLS/SOAP polling to conserve wallpad CPU and memory.
        eds.available = false;
        eds.rawSummary = "단지 원격검침 미제공";
        cctv.available = false;
        cctv.rawSummary = "전용 CCTV 앱 이용";
        Log.i(TAG, "EDS/CCTV background polling disabled (unsupported by complex server)");
    }

    public void stop() {
        running = false;
        if (workerThread != null) workerThread.interrupt();
    }

    private void probeOnce() {
        probeEds();
        probeCctv();
        if (listener != null) listener.onEdsCctvUpdated();
    }

    private void probeEds() {
        try {
            String resp1 = callEdsSoap("getServiceList()");
            String resp2 = callEdsSoap("getMetering()");
            eds.serviceList = extractReturn(resp1);
            eds.meteringRaw = extractReturn(resp2);
            Log.i(TAG, "EDS probe getServiceList=[" + eds.serviceList + "] getMetering=[" + eds.meteringRaw + "]");

            boolean hasReal = isMeaningfulEds(eds.serviceList) || isMeaningfulEds(eds.meteringRaw);
            if (hasReal) {
                eds.available = true;
                eds.rawSummary = eds.meteringRaw.isEmpty() ? eds.serviceList : eds.meteringRaw;
            } else {
                eds.available = false;
                eds.rawSummary = "단지 원격검침 미제공";
            }
            if (listener != null) listener.onEdsCctvUpdated();
        } catch (Exception e) {
            eds.available = false;
            eds.rawSummary = "검침 응답 없음 (" + e.getClass().getSimpleName() + ")";
            Log.i(TAG, "EDS probe result: " + e.getMessage());
        }
    }

    private void probeCctv() {
        if (config.aptServer.isEmpty() || config.aptCctvToken.isEmpty()) {
            cctv.available = false;
            cctv.rawSummary = "전용 CCTV 앱 이용";
            return;
        }
        try {
            String urlStr = "https://" + config.aptServer + "/wsl/cctvlist";
            HttpsURLConnection conn = openScopedHttps(urlStr);
            conn.setRequestMethod("POST");
            conn.setRequestProperty("Content-Type", "application/json");
            conn.setRequestProperty("Accept", "application/json");
            conn.setRequestProperty("cmx-dvc-type", "wp");
            conn.setRequestProperty("Authorization", "DT=" + config.aptCctvToken);
            conn.setRequestProperty("User-Agent", "Android");
            conn.setDoOutput(true);
            conn.setFixedLengthStreamingMode(0);
            int code = conn.getResponseCode();
            String body = readStream(code >= 200 && code < 400 ? conn.getInputStream() : conn.getErrorStream());
            conn.disconnect();
            int count = 0;
            if (code == 200 && body != null && body.trim().startsWith("{")) {
                try {
                    JSONObject root = new JSONObject(body);
                    JSONObject data = root.optJSONObject("data");
                    if (data != null && data.optJSONArray("list") != null) {
                        count = data.optJSONArray("list").length();
                    }
                } catch (Exception ignored) {
                }
                cctv.available = true;
                cctv.rawSummary = count > 0 ? ("단지 CCTV " + count + "대 연동 (전용 앱 보기)") : ("CCTV 목록 수신 (" + code + ")");
            } else {
                cctv.available = false;
                cctv.rawSummary = "전용 CCTV 앱 이용 (" + code + ")";
            }
            Log.i(TAG, "CCTV probe HTTP " + code + " channels=" + count);
        } catch (Exception e) {
            cctv.available = false;
            cctv.rawSummary = "전용 CCTV 앱 이용";
            Log.i(TAG, "CCTV probe result: " + e.getMessage());
        }
    }

    private String callEdsSoap(String cmd) throws Exception {
        String body = "<SOAP-ENV:Envelope xmlns:SOAP-ENV='http://schemas.xmlsoap.org/soap/envelope/' "
                + "xmlns:SOAP-ENC='http://schemas.xmlsoap.org/soap/encoding/' "
                + "xmlns:xsi='http://www.w3.org/2001/XMLSchema-instance' "
                + "xmlns:xsd='http://www.w3.org/2001/XMLSchema' "
                + "xmlns:ns='urn:ces'>"
                + "<SOAP-ENV:Body SOAP-ENV:encodingStyle='http://schemas.xmlsoap.org/soap/encoding/'>"
                + "<ns:callEDS><in>" + escapeXml(cmd) + "</in></ns:callEDS>"
                + "</SOAP-ENV:Body></SOAP-ENV:Envelope>";
        String urlStr = "https://" + config.aptServer + "/ces/ces.php";
        HttpsURLConnection conn = openScopedHttps(urlStr);
        conn.setRequestMethod("POST");
        conn.setRequestProperty("Content-Type", "text/xml; charset=utf-8");
        conn.setDoOutput(true);
        byte[] b = body.getBytes("UTF-8");
        conn.setFixedLengthStreamingMode(b.length);
        OutputStream os = conn.getOutputStream();
        os.write(b);
        os.flush();
        os.close();
        int code = conn.getResponseCode();
        String resp = readStream(code >= 200 && code < 400 ? conn.getInputStream() : conn.getErrorStream());
        conn.disconnect();
        Log.d(TAG, "callEDS(" + cmd + ") HTTP " + code + " -> " + resp.substring(0, Math.min(resp.length(), 300)));
        return resp;
    }

    private HttpsURLConnection openScopedHttps(final String urlStr) throws Exception {
        if (!isPrivateIpv4(config.aptServer)) {
            throw new SecurityException("aptServer is not an RFC1918 private IP: " + config.aptServer);
        }
        URL url = new URL(urlStr);
        if (!config.aptServer.equals(url.getHost())) {
            throw new SecurityException("Unexpected HTTPS host: " + url.getHost());
        }
        HttpsURLConnection conn = (HttpsURLConnection) url.openConnection();
        conn.setConnectTimeout(3000);
        conn.setReadTimeout(3000);
        // Scope hostname verification strictly to configured private apartment server IP (default system trust store).
        conn.setHostnameVerifier(new HostnameVerifier() {
            @Override
            public boolean verify(String hostname, SSLSession session) {
                return isPrivateIpv4(hostname) && config.aptServer.equals(hostname);
            }
        });
        return conn;
    }

    private static boolean isPrivateIpv4(String host) {
        if (host == null || host.isEmpty()) return false;
        String[] p = host.split("\\.");
        if (p.length != 4) return false;
        try {
            int a = Integer.parseInt(p[0]);
            int b = Integer.parseInt(p[1]);
            int c = Integer.parseInt(p[2]);
            int d = Integer.parseInt(p[3]);
            if (a < 0 || a > 255 || b < 0 || b > 255 || c < 0 || c > 255 || d < 0 || d > 255) return false;
            return a == 10 || (a == 192 && b == 168) || (a == 172 && b >= 16 && b <= 31);
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private static boolean isMeaningfulEds(String val) {
        if (val == null) return false;
        String t = val.trim();
        return !t.isEmpty() && !"null".equalsIgnoreCase(t) && !"false".equalsIgnoreCase(t) && !"-1".equals(t) && !"##".equals(t);
    }

    private static String extractReturn(String xml) {
        if (xml == null) return "";
        int s = xml.indexOf("<return");
        if (s < 0) return "";
        int gt = xml.indexOf(">", s);
        int e = xml.indexOf("</return>", gt);
        if (gt < 0 || e < 0) return "";
        return xml.substring(gt + 1, e).trim();
    }

    private static String readStream(InputStream is) throws Exception {
        if (is == null) return "";
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buf = new byte[2048];
        int n;
        while ((n = is.read(buf)) > 0) baos.write(buf, 0, n);
        is.close();
        return baos.toString("UTF-8");
    }

    private static String escapeXml(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
