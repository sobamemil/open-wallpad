package com.sobamemil.wallpad;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Pure HTTP/1.1 wire codec and secret-free JSON helpers for LocalConfigServer.
 */
final class LocalHttpCodec {
    static final int MAX_BODY_BYTES = 262144;
    static final int MAX_THEME_UPLOAD_BYTES = 4 * 1024 * 1024;
    static final int MAX_HEADER_BYTES = 16384;
    static final String SESSION_COOKIE_NAME = "wp_session";

    static final class BadRequestException extends IOException {
        BadRequestException(String message) { super(message); }
    }

    static final class HttpRequest {
        final String method;
        final String path;
        final Map<String, String> headers;
        final byte[] body;

        HttpRequest(String method, String path, Map<String, String> headers, byte[] body) {
            this.method = method;
            this.path = path;
            this.headers = headers;
            this.body = body;
        }
    }

    private LocalHttpCodec() {}

    static HttpRequest readRequest(InputStream raw) throws IOException {
        return readRequest(raw, Config.FEATURE_THEME_PACKS);
    }

    static HttpRequest readRequest(InputStream raw, boolean themePacksEnabled) throws IOException {
        BufferedInputStream in = new BufferedInputStream(raw, 4096);
        String requestLine = readLine(in, MAX_HEADER_BYTES);
        if (requestLine == null || requestLine.isEmpty()) return null;
        String[] parts = requestLine.split(" ");
        if (parts.length < 2) return null;
        String method = parts[0].trim().toUpperCase(Locale.US);
        String rawTarget = parts[1].trim();
        int qIdx = rawTarget.indexOf('?');
        String path = qIdx >= 0 ? rawTarget.substring(0, qIdx) : rawTarget;

        Map<String, String> headers = new HashMap<String, String>();
        int headerBytes = requestLine.length();
        boolean hasTransferEncoding = false;
        int parsedContentLen = -1;
        String line;
        while ((line = readLine(in, MAX_HEADER_BYTES)) != null && !line.isEmpty()) {
            headerBytes += line.length();
            if (headerBytes > MAX_HEADER_BYTES) throw new IllegalArgumentException("Header too large");
            int col = line.indexOf(':');
            if (col > 0) {
                String name = line.substring(0, col).trim().toLowerCase(Locale.US);
                String val = line.substring(col + 1).trim();
                if ("transfer-encoding".equals(name)) {
                    hasTransferEncoding = true;
                } else if ("content-length".equals(name)) {
                    int candidateLen;
                    try {
                        candidateLen = Integer.parseInt(val);
                    } catch (NumberFormatException nfe) {
                        throw new BadRequestException("Invalid Content-Length header");
                    }
                    if (candidateLen < 0) {
                        throw new BadRequestException("Negative Content-Length header");
                    }
                    if (parsedContentLen >= 0 && parsedContentLen != candidateLen) {
                        throw new BadRequestException("Conflicting Content-Length headers");
                    }
                    parsedContentLen = candidateLen;
                }
                headers.put(name, val);
            }
        }
        if (hasTransferEncoding) {
            throw new BadRequestException("Transfer-Encoding is not supported");
        }
        // A disabled upload must not reserve a multi-megabyte body before returning 404.
        if (!themePacksEnabled && "/api/themes/upload".equals(path)) {
            return new HttpRequest(method, path, headers, new byte[0]);
        }
        int contentLen = parsedContentLen > 0 ? parsedContentLen : 0;
        boolean isThemeUpload = "POST".equals(method) && "/api/themes/upload".equals(path);
        int maxAllowed = isThemeUpload ? MAX_THEME_UPLOAD_BYTES : MAX_BODY_BYTES;
        if (contentLen > maxAllowed) {
            throw new IllegalArgumentException(isThemeUpload
                    ? "Theme upload exceeds 4 MB limit"
                    : "Request body exceeds 256 KB limit");
        }
        byte[] body = new byte[contentLen];
        int read = 0;
        while (read < contentLen) {
            int n = in.read(body, read, contentLen - read);
            if (n < 0) throw new BadRequestException("Incomplete request body");
            read += n;
        }
        return new HttpRequest(method, path, headers, body);
    }

    private static String readLine(InputStream in, int maxLen) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream(128);
        int b;
        while ((b = in.read()) != -1) {
            if (b == '\n') break;
            if (b != '\r') baos.write(b);
            if (baos.size() > maxLen) throw new IllegalArgumentException("Header line too long");
        }
        if (b == -1 && baos.size() == 0) return null;
        return new String(baos.toByteArray(), StandardCharsets.UTF_8);
    }

    static JSONObject parseJsonBody(byte[] body) {
        if (body == null || body.length == 0) return new JSONObject();
        try {
            return new JSONObject(new String(body, StandardCharsets.UTF_8));
        } catch (Exception e) {
            return null;
        }
    }

    static String extractSessionCookie(String cookieHeader) {
        if (cookieHeader == null || cookieHeader.isEmpty()) return "";
        String[] parts = cookieHeader.split(";");
        for (int i = 0; i < parts.length; i++) {
            String kv = parts[i].trim();
            int eq = kv.indexOf('=');
            if (eq > 0 && SESSION_COOKIE_NAME.equals(kv.substring(0, eq).trim())) {
                return kv.substring(eq + 1).trim();
            }
        }
        return "";
    }

    static JSONObject buildSecretFreeBackup(JSONObject safeConfig) {
        JSONObject out = new JSONObject();
        if (safeConfig == null) return out;
        String[] allowed = new String[] {
                "mode", "haEnabled", "haUrl", "mqttEnabled", "mqttHost", "mqttPort", "mqttUser",
                "weatherCity", "weatherLat", "weatherLon", "weatherCustomCoords", "weatherAutoLocation",
                "dong", "ho", "aptServer", "elevatorPort", "personEntity",
                "lobbySoapUser", "lobbyHosts", "githubRepo", "autoUpdateEnabled",
                "standbyTimeoutSec", "voiceAlertEnabled", "voiceQuietNight", "voiceProfile",
                "dayBrightnessPct", "nightBrightnessPct", "sleepMode", "customization"
        };
        for (int i = 0; i < allowed.length; i++) {
            String k = allowed[i];
            if (safeConfig.has(k) && !safeConfig.isNull(k)) putSafe(out, k, safeConfig.opt(k));
        }
        return out;
    }

    static JSONArray buildCityPresetsJson() {
        JSONArray arr = new JSONArray();
        for (int i = 0; i < OpenMeteoWeatherClient.CITY_PRESETS.length; i++) {
            OpenMeteoWeatherClient.CityPreset p = OpenMeteoWeatherClient.CITY_PRESETS[i];
            JSONObject o = new JSONObject();
            putSafe(o, "key", p.key);
            putSafe(o, "label", p.label);
            putSafe(o, "lat", Double.valueOf(p.lat));
            putSafe(o, "lon", Double.valueOf(p.lon));
            arr.put(o);
        }
        return arr;
    }

    static JSONObject errorJson(String message) {
        JSONObject o = new JSONObject();
        putSafe(o, "ok", Boolean.FALSE);
        putSafe(o, "error", message == null ? "error" : message);
        return o;
    }

    static void putSafe(JSONObject obj, String key, Object val) {
        try { obj.put(key, val); } catch (Exception ignored) {}
    }

    static void sendJson(OutputStream out, int code, String reason, JSONObject body) throws IOException {
        sendResponse(out, code, reason, "application/json; charset=utf-8",
                body.toString().getBytes(StandardCharsets.UTF_8), null);
    }

    static void sendResponse(OutputStream out, int code, String reason, String contentType,
                             byte[] body, String setCookie) throws IOException {
        Map<String, String> extra = null;
        if (setCookie != null && !setCookie.isEmpty()) {
            extra = new HashMap<String, String>();
            extra.put("Set-Cookie", setCookie);
        }
        sendResponseWithHeaders(out, code, reason, contentType, body, extra);
    }

    static void sendResponseWithHeaders(OutputStream out, int code, String reason, String contentType,
                                        byte[] body, Map<String, String> extraHeaders) throws IOException {
        byte[] safeBody = body == null ? new byte[0] : body;
        StringBuilder sb = new StringBuilder(256);
        sb.append("HTTP/1.1 ").append(code).append(' ').append(reason).append("\r\n")
                .append("Content-Type: ").append(contentType).append("\r\n")
                .append("Content-Length: ").append(safeBody.length).append("\r\n")
                .append("Connection: close\r\n")
                .append("X-Content-Type-Options: nosniff\r\n")
                .append("X-Frame-Options: DENY\r\n")
                .append("Cache-Control: no-store\r\n");
        if (extraHeaders != null) {
            for (Map.Entry<String, String> e : extraHeaders.entrySet()) {
                sb.append(e.getKey()).append(": ").append(e.getValue()).append("\r\n");
            }
        }
        sb.append("\r\n");
        out.write(sb.toString().getBytes(StandardCharsets.US_ASCII));
        out.write(safeBody);
        out.flush();
    }

    static void closeQuietly(Socket s) {
        if (s != null) {
            try { s.close(); } catch (IOException ignored) {}
        }
    }
}
