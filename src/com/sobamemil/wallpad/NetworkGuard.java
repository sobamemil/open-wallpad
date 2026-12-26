package com.sobamemil.wallpad;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.URI;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;

/**
 * Pure FCIS network safety, HTML/attribute escaping, and secret redaction helpers.
 * Zero Android dependencies so all invariants are directly unit-testable on the JVM.
 */
public final class NetworkGuard {
    public static final String SECRET_MASK = "••••••••";

    public static final class Wlan0Info {
        public final String ipAddress;
        public final int prefixLength;

        public Wlan0Info(String ipAddress, int prefixLength) {
            this.ipAddress = ipAddress;
            this.prefixLength = prefixLength;
        }
    }

    private NetworkGuard() {}

    /**
     * Returns the IPv4 address and prefix length bound to home Wi-Fi interface (wlan0),
     * strictly excluding apartment shared intranet interfaces (eth0, etc.).
     */
    public static Wlan0Info getWlan0Info() {
        try {
            NetworkInterface nif = NetworkInterface.getByName("wlan0");
            if (nif == null || !nif.isUp() || nif.isLoopback()) {
                return null;
            }
            List<InterfaceAddress> addrs = nif.getInterfaceAddresses();
            for (int i = 0; i < addrs.size(); i++) {
                InterfaceAddress ia = addrs.get(i);
                InetAddress addr = ia.getAddress();
                if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                    String ip = addr.getHostAddress();
                    if (isPrivateLanHost(ip)) {
                        return new Wlan0Info(ip, ia.getNetworkPrefixLength());
                    }
                }
            }
        } catch (Exception ignored) {
            return null;
        }
        return null;
    }

    public static String getWlan0Ipv4Address() {
        Wlan0Info info = getWlan0Info();
        return info != null ? info.ipAddress : null;
    }

    /**
     * Returns true ONLY if remoteIp is a private IPv4 in the same subnet as wlan0
     * (or localhost loopback). Rejects apartment shared intranet (eth0) peers.
     */
    public static boolean isSameSubnetAsWlan0(String remoteIp) {
        if (remoteIp == null) return false;
        String norm = normalizeHost(remoteIp);
        if ("127.0.0.1".equals(norm) || "localhost".equals(norm) || "::1".equals(norm)) {
            return true;
        }
        Wlan0Info info = getWlan0Info();
        if (info == null) return false;
        return isSameIpv4Subnet(info.ipAddress, info.prefixLength, norm);
    }

    /**
     * Pure FCIS CIDR subnet check for IPv4 addresses.
     */
    public static boolean isSameIpv4Subnet(String baseIp, int prefixLength, String candidateIp) {
        if (prefixLength < 1 || prefixLength > 32) return false;
        int[] a = parseStrictIpv4(normalizeHost(baseIp));
        int[] b = parseStrictIpv4(normalizeHost(candidateIp));
        if (a == null || b == null) return false;
        if (!isPrivateIpv4(a[0], a[1], a[2], a[3]) || !isPrivateIpv4(b[0], b[1], b[2], b[3])) {
            return false;
        }
        int ipA = ((a[0] & 0xFF) << 24) | ((a[1] & 0xFF) << 16) | ((a[2] & 0xFF) << 8) | (a[3] & 0xFF);
        int ipB = ((b[0] & 0xFF) << 24) | ((b[1] & 0xFF) << 16) | ((b[2] & 0xFF) << 8) | (b[3] & 0xFF);
        int mask = prefixLength == 32 ? -1 : (-1 << (32 - prefixLength));
        return (ipA & mask) == (ipB & mask);
    }

    /**
     * Returns true if candidateIp belongs to any non-wlan0 active interface subnet
     * (used to double-check eth0 apartment shared intranet isolation).
     */
    public static boolean isOnNonWlanInterface(String remoteIp) {
        int[] remote = parseStrictIpv4(normalizeHost(remoteIp));
        if (remote == null) return false;
        try {
            Enumeration<NetworkInterface> nifs = NetworkInterface.getNetworkInterfaces();
            while (nifs != null && nifs.hasMoreElements()) {
                NetworkInterface nif = nifs.nextElement();
                String name = nif.getName();
                if (name == null || "wlan0".equals(name) || "lo".equals(name) || !nif.isUp()) {
                    continue;
                }
                List<InterfaceAddress> addrs = nif.getInterfaceAddresses();
                for (int i = 0; i < addrs.size(); i++) {
                    InterfaceAddress ia = addrs.get(i);
                    InetAddress addr = ia.getAddress();
                    if (addr instanceof Inet4Address) {
                        if (isSameIpv4Subnet(addr.getHostAddress(), ia.getNetworkPrefixLength(), remoteIp)) {
                            return true;
                        }
                    }
                }
            }
        } catch (Exception ignored) {
            return false;
        }
        return false;
    }

    public static boolean isPrivateLanHost(String rawHost) {
        if (rawHost == null) return false;
        String host = normalizeHost(rawHost);
        if (host.isEmpty() || containsControlChar(host)) return false;

        if ("localhost".equals(host) || "::1".equals(host)) {
            return true;
        }
        if (host.endsWith(".local") && host.length() > 6 && isSafeLabelHostname(host)) {
            return true;
        }
        int[] ipv4 = parseStrictIpv4(host);
        if (ipv4 != null) {
            return isPrivateIpv4(ipv4[0], ipv4[1], ipv4[2], ipv4[3]);
        }
        return isPrivateIpv6(host);
    }

    public static boolean isAllowedHttpUrl(String urlStr) {
        URI uri = parseStrictUri(urlStr);
        if (uri == null) return false;
        String scheme = lower(uri.getScheme());
        if (!"http".equals(scheme)) return false;
        String host = uri.getHost();
        return host != null && !host.isEmpty() && isPrivateLanHost(host);
    }

    public static boolean isAllowedHttpsUrl(String urlStr) {
        URI uri = parseStrictUri(urlStr);
        if (uri == null) return false;
        String scheme = lower(uri.getScheme());
        if (!"https".equals(scheme)) return false;
        String host = uri.getHost();
        return host != null && !host.isEmpty() && !containsControlChar(host);
    }

    /**
     * Resolves and validates a private MQTT broker host, returning the already-validated
     * InetAddress so callers connect directly to that IP (eliminating DNS-rebinding TOCTOU).
     * Returns null for public IPs, public domains, or unresolvable hosts.
     */
    public static InetAddress resolveAllowedPrivateBrokerAddress(String rawHost) {
        if (rawHost == null) return null;
        String host = normalizeHost(rawHost);
        if (host.isEmpty() || containsControlChar(host)) return null;
        if (parseStrictIpv4(host) != null || host.contains(":")) {
            if (!isPrivateLanHost(host)) return null;
            try {
                InetAddress addr = InetAddress.getByName(host);
                if (addr == null || isOnNonWlanInterface(addr.getHostAddress())) return null;
                return addr;
            } catch (Exception e) {
                return null;
            }
        }
        if (!isAllowedMqttConfigHost(host)) return null;
        try {
            InetAddress[] addrs = InetAddress.getAllByName(host);
            if (addrs == null || addrs.length == 0) return null;
            for (int i = 0; i < addrs.length; i++) {
                InetAddress addr = addrs[i];
                if (addr == null || (!addr.isLoopbackAddress() && !addr.isSiteLocalAddress()
                        && !addr.isLinkLocalAddress() && !isPrivateLanHost(addr.getHostAddress()))) {
                    return null;
                }
                if (isOnNonWlanInterface(addr.getHostAddress())) {
                    return null;
                }
            }
            return addrs[0];
        } catch (Exception e) {
            return null;
        }
    }

    public static boolean isAllowedPrivateBrokerHost(String rawHost) {
        return resolveAllowedPrivateBrokerAddress(rawHost) != null;
    }

    /**
     * Pure config-time MQTT broker host validator (no DNS I/O).
     * Allows private IP literals, localhost, .local mDNS hosts, and single-label LAN hostnames
     * (e.g. Docker/HA add-on names like "core-mosquitto"); rejects public IPs and public domains.
     */
    public static boolean isAllowedMqttConfigHost(String rawHost) {
        if (rawHost == null) return false;
        String host = normalizeHost(rawHost);
        if (host.isEmpty() || containsControlChar(host)) return false;
        if (isPrivateLanHost(host)) return true;
        if (parseStrictIpv4(host) != null || host.contains(":")) return false;
        return !host.contains(".") && isSafeLabelHostname(host);
    }

    public static String extractHostFromUrlOrHost(String raw, boolean isUrl) {
        if (raw == null) return "";
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) return "";
        if (!isUrl) return normalizeHost(trimmed);
        URI uri = parseStrictUri(trimmed);
        return (uri != null && uri.getHost() != null) ? normalizeHost(uri.getHost()) : "";
    }

    public static boolean isAllowedUrl(String urlStr) {
        return isAllowedHttpsUrl(urlStr) || isAllowedHttpUrl(urlStr);
    }

    public static boolean isAllowedGithubAssetUrl(String urlStr) {
        if (!isAllowedHttpsUrl(urlStr)) return false;
        URI uri = parseStrictUri(urlStr);
        if (uri == null) return false;
        String host = normalizeHost(uri.getHost());
        return "api.github.com".equals(host)
                || "github.com".equals(host)
                || "objects.githubusercontent.com".equals(host)
                || host.endsWith(".githubusercontent.com");
    }

    public static String escapeHtml(String input) {
        if (input == null || input.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(input.length() + 16);
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            switch (c) {
                case '&': sb.append("&amp;"); break;
                case '<': sb.append("&lt;"); break;
                case '>': sb.append("&gt;"); break;
                case '"': sb.append("&quot;"); break;
                case '\'': sb.append("&#39;"); break;
                default: sb.append(c); break;
            }
        }
        return sb.toString();
    }

    public static String escapeAttr(String input) {
        if (input == null || input.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(input.length() + 16);
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            switch (c) {
                case '&': sb.append("&amp;"); break;
                case '<': sb.append("&lt;"); break;
                case '>': sb.append("&gt;"); break;
                case '"': sb.append("&quot;"); break;
                case '\'': sb.append("&#39;"); break;
                case '`': sb.append("&#96;"); break;
                case '\r': sb.append("&#13;"); break;
                case '\n': sb.append("&#10;"); break;
                default: sb.append(c); break;
            }
        }
        return sb.toString();
    }

    public static String maskSecret(String secret) {
        if (secret == null || secret.isEmpty()) return "";
        return SECRET_MASK;
    }

    public static boolean isMaskedSecret(String value) {
        if (value == null) return false;
        String trimmed = value.trim();
        return SECRET_MASK.equals(trimmed) || "***".equals(trimmed) || "********".equals(trimmed);
    }

    public static String sanitizeText(String input) {
        if (input == null) return "";
        StringBuilder sb = new StringBuilder(input.length());
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            if (c >= 0x20 && c != 0x7F) {
                sb.append(c);
            }
        }
        return sb.toString().trim();
    }

    public static String normalizeHost(String rawHost) {
        if (rawHost == null) return "";
        String host = rawHost.trim().toLowerCase(Locale.US);
        if (host.startsWith("[") && host.endsWith("]") && host.length() >= 2) {
            host = host.substring(1, host.length() - 1);
        }
        int zoneIdx = host.indexOf('%');
        if (zoneIdx > 0) {
            host = host.substring(0, zoneIdx);
        }
        if (host.endsWith(".")) {
            host = host.substring(0, host.length() - 1);
        }
        return host;
    }

    private static URI parseStrictUri(String urlStr) {
        if (urlStr == null) return null;
        String trimmed = urlStr.trim();
        if (trimmed.isEmpty() || containsControlChar(trimmed)) return null;
        try {
            URI uri = new URI(trimmed);
            if (uri.getHost() == null || uri.getHost().isEmpty()) {
                return null;
            }
            int port = uri.getPort();
            if (port != -1 && (port < 1 || port > 65535)) {
                return null;
            }
            return uri;
        } catch (Exception e) {
            return null;
        }
    }

    private static boolean isSafeLabelHostname(String host) {
        String[] labels = host.split("\\.", -1);
        for (int i = 0; i < labels.length; i++) {
            String label = labels[i];
            if (label.isEmpty() || label.length() > 63) return false;
            if (label.startsWith("-") || label.endsWith("-")) return false;
            for (int j = 0; j < label.length(); j++) {
                char c = label.charAt(j);
                boolean ok = (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-';
                if (!ok) return false;
            }
        }
        return true;
    }

    private static int[] parseStrictIpv4(String host) {
        String[] parts = host.split("\\.", -1);
        if (parts.length != 4) return null;
        int[] octets = new int[4];
        for (int i = 0; i < 4; i++) {
            String p = parts[i];
            if (p.isEmpty() || p.length() > 3) return null;
            if (p.length() > 1 && p.charAt(0) == '0') return null;
            int val = 0;
            for (int j = 0; j < p.length(); j++) {
                char c = p.charAt(j);
                if (c < '0' || c > '9') return null;
                val = val * 10 + (c - '0');
            }
            if (val < 0 || val > 255) return null;
            octets[i] = val;
        }
        return octets;
    }

    private static boolean isPrivateIpv4(int a, int b, int c, int d) {
        if (a == 10) return true;
        if (a == 127) return true;
        if (a == 169 && b == 254) return true;
        if (a == 172 && b >= 16 && b <= 31) return true;
        if (a == 192 && b == 168) return true;
        return false;
    }

    private static boolean isPrivateIpv6(String host) {
        if (!host.contains(":")) return false;
        // Reject IPv4-mapped IPv6 addresses unless the mapped IPv4 is private
        if (host.startsWith("::ffff:")) {
            int[] mapped = parseStrictIpv4(host.substring(7));
            return mapped != null && isPrivateIpv4(mapped[0], mapped[1], mapped[2], mapped[3]);
        }
        // Validate hex/colon characters only
        for (int i = 0; i < host.length(); i++) {
            char c = host.charAt(i);
            boolean ok = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || c == ':';
            if (!ok) return false;
        }
        // RFC 4193 Unique Local Address (fc00::/7) and link-local (fe80::/10)
        if (host.length() >= 4) {
            int colon = host.indexOf(':');
            if (colon >= 1 && colon <= 4) {
                try {
                    int firstGroup = Integer.parseInt(host.substring(0, colon), 16);
                    if ((firstGroup & 0xFE00) == 0xFC00) return true;
                    if ((firstGroup & 0xFFC0) == 0xFE80) return true;
                } catch (NumberFormatException ignored) {
                    return false;
                }
            }
        }
        return false;
    }

    private static boolean containsControlChar(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < 0x20 || c == 0x7F) return true;
        }
        return false;
    }

    private static String lower(String s) {
        return s == null ? "" : s.toLowerCase(Locale.US);
    }
}
