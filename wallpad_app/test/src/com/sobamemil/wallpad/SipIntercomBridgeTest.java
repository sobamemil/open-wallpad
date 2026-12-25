package com.sobamemil.wallpad;

import android.util.Log;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

public class SipIntercomBridgeTest {
    private static int passed = 0;
    private static int failed = 0;

    private interface TestBody {
        void run() throws Exception;
    }

    private static final class CapturedRequest {
        final String method;
        final String path;
        final Map<String, String> headers;
        final String body;

        CapturedRequest(String method, String path, Map<String, String> headers, String body) {
            this.method = method;
            this.path = path;
            this.headers = headers;
            this.body = body;
        }
    }

    public static void main(String[] args) {
        test("lobby door open SOAP XML matches gSOAP typed int format", new TestBody() {
            @Override public void run() throws Exception {
                String xml = SipIntercomBridge.buildLobbyDoorOpenSoapXml(15);
                check(xml.contains("xmlns:SOAP-ENV=\"http://schemas.xmlsoap.org/soap/envelope/\""), "door SOAP missing SOAP-ENV namespace");
                check(xml.contains("xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\""), "door SOAP missing xsi namespace");
                check(xml.contains("xmlns:xsd=\"http://www.w3.org/2001/XMLSchema\""), "door SOAP missing xsd namespace");
                check(xml.contains("xmlns:ns5=\"urn:clbs\""), "door SOAP missing ns5 namespace");
                check(xml.contains("<SOAP-ENV:Body SOAP-ENV:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\">"), "door SOAP missing encodingStyle");
                check(xml.contains("<ns5:setOutOfBandDoorOpen><in xsi:type=\"xsd:int\">15</in></ns5:setOutOfBandDoorOpen>"), "door SOAP missing typed int <in>: " + xml);
            }
        });

        test("H2: classifyIncomingPlace rejects neighbor unit spoofing and sendSipLobbyDoorOpen blocks unverified IP", new TestBody() {
            @Override public void run() throws Exception {
                checkEquals("lobby", SipIntercomBridge.classifyIncomingPlace("From: <sip:800@10.0.0.2>", "800", "10.1.1.17", "10.0.0.5"), "800 is lobby");
                checkEquals("lobby", SipIntercomBridge.classifyIncomingPlace("From: <sip:801@10.0.0.2>", "801", "10.1.1.17", "10.0.0.5"), "801 is lobby");
                checkEquals("lobby", SipIntercomBridge.classifyIncomingPlace("From: \"lobby\" <sip:100@10.0.0.2>", "100", "10.1.1.17", "10.0.0.5"), "lobby display name is lobby");
                checkEquals("front", SipIntercomBridge.classifyIncomingPlace("From: <sip:1203@10.1.1.50>", "1203", "10.1.1.50", "10.0.0.5"), "neighbor unit on 10.x must NOT classify as lobby");
                checkEquals("front", SipIntercomBridge.classifyIncomingPlace("From: <sip:501@10.1.1.50>", "501", "10.1.1.50", "10.0.0.5"), "unit 501 on 10.x must NOT classify as lobby");
                checkEquals("front", SipIntercomBridge.classifyIncomingPlace("From: <sip:1203@10.1.1.50>;tag=abcCAP123", "1203", "10.1.1.50", "10.0.0.5"), "tag containing CAP must NOT classify as lobby");
                checkEquals("front", SipIntercomBridge.classifyIncomingPlace("From: <sip:1203@cap.local>;tag=xyzlobby", "1203", "10.1.1.50", "10.0.0.5"), "domain/tag containing cap/lobby must NOT classify as lobby");
                checkEquals("lobby", SipIntercomBridge.classifyIncomingPlace("From: \"CAP Main\" <sip:100@10.1.1.17>;tag=1", "100", "10.1.1.17", "10.0.0.5"), "display name CAP matches lobby");
                checkEquals("lobby", SipIntercomBridge.classifyIncomingPlace("From: <sip:cap01@10.1.1.17>", "cap01", "10.1.1.17", "10.0.0.5"), "fromUser cap01 matches lobby");
                checkEquals("lobby", SipIntercomBridge.classifyIncomingPlace("From: \"Kiosk\" <sip:100@10.1.1.17>", "100", "10.1.1.17", "10.0.0.5"), "display name Kiosk matches lobby");

                long now = System.currentTimeMillis();
                check(SipIntercomBridge.isVerifiedLobbyIpForCredentials("10.1.1.17", "10.1.1.17", "", 0L, now, 120000L), "active lobby IP allowed");
                check(SipIntercomBridge.isVerifiedLobbyIpForCredentials("10.1.1.17", "", "10.1.1.17", now - 60000L, now, 120000L), "recent lobby IP within 120s allowed");
                check(!SipIntercomBridge.isVerifiedLobbyIpForCredentials("10.1.1.17", "", "10.1.1.17", now - 121000L, now, 120000L), "stale lobby IP >120s rejected");
                check(!SipIntercomBridge.isVerifiedLobbyIpForCredentials("10.1.1.99", "10.1.1.17", "10.1.1.17", now, now, 120000L), "unverified arbitrary IP rejected");

                SipIntercomBridge b = new SipIntercomBridge(new Config(null));
                setField(b, "eth0Ip", "10.0.0.5");
                setField(b, "activeLobbyRemoteIp", "10.1.1.17");
                check(!b.sendSipLobbyDoorOpen("10.1.1.99"), "sendSipLobbyDoorOpen must refuse unverified IP");
                check(b.getLastLobbyDoorOpenFailure().contains("검증되지 않은"), "failure reason must explain unverified IP block");
            }
        });

        test("H2 Option A: Authorization attached only for config.lobbyHosts and omitted otherwise", new TestBody() {
            @Override public void run() throws Exception {
                Config cfg = new Config(null);
                cfg.lobbySoapUser = "lobby-user";
                cfg.lobbySoapPass = "lobby-pass";
                long now = System.currentTimeMillis();

                // Empty lobbyHosts -> NO auth header even for verified active lobby IP
                String noAllowlistAuth = SipIntercomBridge.resolveLobbyBasicAuthHeader(
                        cfg, "10.1.1.17", "10.1.1.17", "", 0L, now, 120000L);
                check(noAllowlistAuth == null, "Authorization must be omitted when lobbyHosts is empty");

                // Add 10.1.1.17 to lobbyHosts -> auth header returned for 10.1.1.17, omitted for 10.1.1.18
                cfg.lobbyHosts.add("10.1.1.17");
                String allowedAuth = SipIntercomBridge.resolveLobbyBasicAuthHeader(
                        cfg, "10.1.1.17", "10.1.1.17", "", 0L, now, 120000L);
                check(allowedAuth != null && allowedAuth.startsWith("Basic "),
                        "Authorization must be attached for allowlisted verified lobby IP");
                String otherAuth = SipIntercomBridge.resolveLobbyBasicAuthHeader(
                        cfg, "10.1.1.18", "10.1.1.18", "", 0L, now, 120000L);
                check(otherAuth == null, "Authorization must be omitted for non-allowlisted IP even if active");

                // Loopback wire verification: Authorization header present vs omitted
                final CopyOnWriteArrayList<CapturedRequest> requests = new CopyOnWriteArrayList<CapturedRequest>();
                HttpServer server = startServer(requests, 200,
                        "<SOAP-ENV:Envelope xmlns:SOAP-ENV=\"http://schemas.xmlsoap.org/soap/envelope/\"><out>0</out></SOAP-ENV:Envelope>");
                try {
                    String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
                    SipIntercomBridge.DoorOpenSoapResult rAllowed = SipIntercomBridge.sendLobbyDoorOpenSoapOnceDetailed(
                            url, "127.0.0.1", 15, allowedAuth, null);
                    SipIntercomBridge.DoorOpenSoapResult rDenied = SipIntercomBridge.sendLobbyDoorOpenSoapOnceDetailed(
                            url, "127.0.0.1", 15, otherAuth, null);
                    check(rAllowed.success && rDenied.success, "Both loopback SOAP requests succeed");
                    checkEquals(allowedAuth, requests.get(0).headers.get("authorization"),
                            "Allowlisted request must include Authorization header");
                    check(!requests.get(1).headers.containsKey("authorization"),
                            "Non-allowlisted request must NOT include Authorization header");
                } finally {
                    server.stop(0);
                }
            }
        });

        test("H2 Option A: SPKI SHA-256 TOFU pinning accepts first/matching cert and rejects mismatch", new TestBody() {
            @Override public void run() throws Exception {
                java.io.File dir = java.nio.file.Files.createTempDirectory("wallpad-tofu-").toFile();
                try {
                    java.security.cert.X509Certificate certA = generateSelfSignedCert(dir, "lobbyA", "CN=LobbyA");
                    java.security.cert.X509Certificate certB = generateSelfSignedCert(dir, "lobbyB", "CN=LobbyB");
                    final java.util.Map<String, String> pins = new HashMap<String, String>();
                    SipIntercomBridge.LobbyPinStore store = new SipIntercomBridge.LobbyPinStore() {
                        @Override public String getPin(String ip) { return pins.getOrDefault(ip, ""); }
                        @Override public void savePin(String ip, String hex) { pins.put(ip, hex); }
                    };

                    // Missing pin store fails closed
                    boolean threwNoStore = false;
                    try {
                        SipIntercomBridge.verifyOrPinLobbyCert("10.1.1.17",
                                new java.security.cert.X509Certificate[]{certA}, null);
                    } catch (java.security.cert.CertificateException expected) {
                        threwNoStore = true;
                    }
                    check(threwNoStore, "null pinStore must fail closed with CertificateException");

                    // First connection pins certA
                    SipIntercomBridge.verifyOrPinLobbyCert("10.1.1.17",
                            new java.security.cert.X509Certificate[]{certA}, store);
                    check(pins.containsKey("10.1.1.17") && pins.get("10.1.1.17").length() == 64,
                            "First connection must persist 64-hex SPKI SHA-256 pin");

                    // Repeat connection with certA succeeds
                    SipIntercomBridge.verifyOrPinLobbyCert("10.1.1.17",
                            new java.security.cert.X509Certificate[]{certA}, store);

                    // Mismatched certB throws CertificateException
                    boolean threwMismatch = false;
                    try {
                        SipIntercomBridge.verifyOrPinLobbyCert("10.1.1.17",
                                new java.security.cert.X509Certificate[]{certB}, store);
                    } catch (java.security.cert.CertificateException expected) {
                        threwMismatch = expected.getMessage() != null
                                && expected.getMessage().contains("SPKI pin mismatch");
                    }
                    check(threwMismatch, "Mismatched lobby cert must throw SPKI pin mismatch CertificateException");

                    // Different lobby IP gets its own independent TOFU pin
                    SipIntercomBridge.verifyOrPinLobbyCert("10.1.1.18",
                            new java.security.cert.X509Certificate[]{certB}, store);
                    check(!pins.get("10.1.1.17").equals(pins.get("10.1.1.18")),
                            "Different lobby IPs must store distinct SPKI pins");

                    // Factory accepts valid 10.x host with store and rejects non-lobby host
                    check(SipIntercomBridge.createLobbySslSocketFactory("10.1.1.17", store) != null,
                            "TOFU SSLSocketFactory created for valid 10.x lobby host");
                } finally {
                    java.io.File[] files = dir.listFiles();
                    if (files != null) for (java.io.File f : files) f.delete();
                    dir.delete();
                }
            }
        });

        test("VList SOAP carries encodingStyle and typed port", new TestBody() {
            @Override public void run() throws Exception {
                String push = SipIntercomBridge.buildCmxmmVListSoap(true, "10.0.0.5", 56512);
                check(push.contains("xmlns:ns1=\"urn:cmm\""), "VList SOAP missing ns1 namespace: " + push);
                check(push.contains("<SOAP-ENV:Body SOAP-ENV:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\">"), "VList SOAP missing encodingStyle: " + push);
                check(push.contains("<ns1:pushVList><ip>10.0.0.5</ip><port xsi:type=\"xsd:int\">56512</port></ns1:pushVList>"), "pushVList body mismatch: " + push);
                check(!push.contains("<ip xsi:type"), "VList ip must stay plain string");
                String pop = SipIntercomBridge.buildCmxmmVListSoap(false, "10.0.0.6", 56512);
                check(pop.contains("<ns1:popVList><ip>10.0.0.6</ip><port xsi:type=\"xsd:int\">56512</port></ns1:popVList>"), "popVList body mismatch: " + pop);
            }
        });

        test("VList target resolution distinguishes front and lobby", new TestBody() {
            @Override public void run() throws Exception {
                SipIntercomBridge.VListTarget front =
                        SipIntercomBridge.resolveVListTarget("front", "", "", 56512);
                check(front != null, "front target must resolve");
                checkEquals("http://127.0.0.1:29720/", front.endpointUrl, "front endpoint URL");
                checkEquals("127.0.0.1", front.advertiseIp, "front body IP");
                checkEquals(56512, front.port, "front port");

                SipIntercomBridge.VListTarget lobby =
                        SipIntercomBridge.resolveVListTarget("lobby", "10.20.30.41", "10.20.30.40", 56512);
                check(lobby != null, "lobby target must resolve");
                checkEquals("http://10.20.30.40:29720/", lobby.endpointUrl, "lobby endpoint URL");
                checkEquals("10.20.30.41", lobby.advertiseIp, "lobby body IP must be bridge eth0 IP");
                checkEquals(56512, lobby.port, "lobby port");

                checkEquals("http://10.20.30.40:29720/", SipIntercomBridge.buildCmxmmVListEndpointUrl("10.20.30.40"), "endpoint builder");
                checkEquals(SipIntercomBridge.CMXMM_ENDPOINT, SipIntercomBridge.buildCmxmmVListEndpointUrl(""), "empty host fallback");
                check(SipIntercomBridge.buildCmxmmVListEndpointUrl("10.20.30.999") == null, "invalid host must be rejected");
            }
        });

        test("VList target rejects invalid lobby or bridge IP", new TestBody() {
            @Override public void run() throws Exception {
                String[] badIps = {"", "not-an-ip", "10.0.0.256", "10.0.0.01", " 10.0.0.5", "10.0.0.5;evil", "10.0.0", "10.0.0.5.6", null};
                for (String bad : badIps) {
                    check(SipIntercomBridge.resolveVListTarget("lobby", "10.0.0.5", bad, 56512) == null,
                            "lobby endpoint must reject lobbyIp=" + bad);
                    check(SipIntercomBridge.resolveVListTarget("lobby", bad, "10.0.0.20", 56512) == null,
                            "lobby endpoint must reject eth0Ip=" + bad);
                }
                check(SipIntercomBridge.resolveVListTarget("garage", "10.0.0.5", "10.0.0.20", 56512) == null,
                        "unknown place must not resolve");
                SipIntercomBridge.VListTarget front =
                        SipIntercomBridge.resolveVListTarget("front", null, null, 56512);
                check(front != null && "127.0.0.1".equals(front.advertiseIp),
                        "front target must not depend on lobby or eth0 IP");
            }
        });

        test("VList push and pop wire format and gSOAP headers sent to endpoint", new TestBody() {
            @Override public void run() throws Exception {
                final CopyOnWriteArrayList<CapturedRequest> requests = new CopyOnWriteArrayList<CapturedRequest>();
                HttpServer server = startServer(requests, 200, "<ok/>");
                try {
                    String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/lobbyvlist";
                    final SipIntercomBridge bridge = new SipIntercomBridge(new Config(null));
                    invoke(bridge, "callCmxmmVList",
                            new Class<?>[]{boolean.class, String.class, String.class, int.class},
                            true, baseUrl, "10.20.30.41", 56512);
                    invoke(bridge, "callCmxmmVList",
                            new Class<?>[]{boolean.class, String.class, String.class, int.class},
                            false, baseUrl, "10.20.30.41", 56512);
                    waitUntil(new Check() {
                        @Override public boolean ok() { return requests.size() >= 2; }
                    }, 3000L);
                    CapturedRequest push = requests.get(0);
                    CapturedRequest pop = requests.get(1);
                    checkEquals("POST", push.method, "VList request method");
                    checkEquals("/lobbyvlist", push.path, "VList request path");
                    check(push.headers.get("content-type").toLowerCase(Locale.US).contains("text/xml"), "VList content-type");
                    checkEquals("\"\"", push.headers.get("soapaction"), "VList SOAPAction header");
                    checkEquals("gSOAP/2.8", push.headers.get("user-agent"), "VList User-Agent header");
                    check(push.body.contains("<ns1:pushVList><ip>10.20.30.41</ip><port xsi:type=\"xsd:int\">56512</port></ns1:pushVList>"),
                            "push body mismatch: " + push.body);
                    check(pop.body.contains("<ns1:popVList><ip>10.20.30.41</ip><port xsi:type=\"xsd:int\">56512</port></ns1:popVList>"),
                            "pop body mismatch: " + pop.body);
                    checkEquals("gSOAP/2.8", pop.headers.get("user-agent"), "VList pop User-Agent header");
                } finally {
                    server.stop(0);
                }
            }
        });

        test("VList unregister uses stored endpoint and clears registration state", new TestBody() {
            @Override public void run() throws Exception {
                final CopyOnWriteArrayList<CapturedRequest> requests = new CopyOnWriteArrayList<CapturedRequest>();
                HttpServer server = startServer(requests, 200, "<ok/>");
                try {
                    String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/custom/pop";
                    final SipIntercomBridge bridge = new SipIntercomBridge(new Config(null));
                    setField(bridge, "vListRegistered", Boolean.TRUE);
                    setField(bridge, "vListTargetIp", "10.20.30.41");
                    setField(bridge, "vListTargetPort", Integer.valueOf(56512));
                    setField(bridge, "vListEndpointUrl", baseUrl);
                    invoke(bridge, "unregisterVListIfNeededLocked", new Class<?>[0]);
                    waitUntil(new Check() {
                        @Override public boolean ok() { return requests.size() >= 1; }
                    }, 3000L);
                    CapturedRequest pop = requests.get(0);
                    checkEquals("/custom/pop", pop.path, "unregister must use stored lobby endpoint path");
                    check(pop.body.contains("<ns1:popVList><ip>10.20.30.41</ip><port xsi:type=\"xsd:int\">56512</port></ns1:popVList>"),
                            "unregister body mismatch: " + pop.body);
                    checkEquals(Boolean.FALSE, getField(bridge, "vListRegistered"), "unregister clears flag");
                    checkEquals("", getField(bridge, "vListEndpointUrl"), "unregister clears endpoint");
                    invoke(bridge, "unregisterVListIfNeededLocked", new Class<?>[0]);
                    Thread.sleep(150L);
                    checkEquals(1, requests.size(), "second unregister must not send another request");
                } finally {
                    server.stop(0);
                }
            }
        });

        test("VList registration skips when lobby target is invalid", new TestBody() {
            @Override public void run() throws Exception {
                final SipIntercomBridge bridge = new SipIntercomBridge(new Config(null));
                setField(bridge, "running", Boolean.TRUE);
                setField(bridge, "activePlace", "lobby");
                setField(bridge, "eth0Ip", "10.0.0.5");
                setField(bridge, "activeLobbyRemoteIp", "bad-ip");
                setField(bridge, "silentDoorWake", Boolean.FALSE);
                invoke(bridge, "registerVListIfActiveLocked", new Class<?>[0]);
                checkEquals(Boolean.FALSE, getField(bridge, "vListRegistered"), "invalid lobby target must not mark registered");

                final SipIntercomBridge bridge2 = new SipIntercomBridge(new Config(null));
                setField(bridge2, "running", Boolean.TRUE);
                setField(bridge2, "activePlace", "lobby");
                setField(bridge2, "eth0Ip", "bad");
                setField(bridge2, "activeLobbyRemoteIp", "10.20.30.40");
                invoke(bridge2, "registerVListIfActiveLocked", new Class<?>[0]);
                checkEquals(Boolean.FALSE, getField(bridge2, "vListRegistered"), "invalid eth0 target must not mark registered");
            }
        });

        test("lobby VList re-registers once when video RX remains zero", new TestBody() {
            @Override public void run() throws Exception {
                final CopyOnWriteArrayList<CapturedRequest> requests = new CopyOnWriteArrayList<CapturedRequest>();
                HttpServer server = startServer(requests, 200, "<ok/>");
                try {
                    String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/reregister";
                    final SipIntercomBridge bridge = new SipIntercomBridge(new Config(null));
                    setField(bridge, "running", Boolean.TRUE);
                    setField(bridge, "sessionSeq", Integer.valueOf(7));
                    setCallState(bridge, "ACTIVE");
                    setField(bridge, "activePlace", "lobby");
                    setField(bridge, "silentDoorWake", Boolean.FALSE);
                    setField(bridge, "vListRegistered", Boolean.TRUE);
                    setField(bridge, "vListLobbyReregisterDone", Boolean.FALSE);
                    setField(bridge, "vListEndpointUrl", baseUrl);
                    setField(bridge, "vListTargetIp", "10.20.30.41");
                    setField(bridge, "vListTargetPort", Integer.valueOf(56512));
                    ((AtomicLong) getField(bridge, "videoRxPackets")).set(0L);
                    invoke(bridge, "scheduleLobbyVListReregisterCheck", new Class<?>[]{int.class}, Integer.valueOf(7));
                    waitUntil(new Check() {
                        @Override public boolean ok() { return requests.size() >= 1; }
                    }, 3000L);
                    checkEquals("/reregister", requests.get(0).path, "reregister path");
                    check(requests.get(0).body.contains("<ns1:pushVList><ip>10.20.30.41</ip><port xsi:type=\"xsd:int\">56512</port></ns1:pushVList>"),
                            "reregister push body mismatch: " + requests.get(0).body);
                    checkEquals(Boolean.TRUE, getField(bridge, "vListLobbyReregisterDone"), "recheck marks done");
                    invoke(bridge, "scheduleLobbyVListReregisterCheck", new Class<?>[]{int.class}, Integer.valueOf(7));
                    Thread.sleep(1750L);
                    checkEquals(1, requests.size(), "reregister must be one-shot for same session");

                    setField(bridge, "sessionSeq", Integer.valueOf(8));
                    setField(bridge, "vListLobbyReregisterDone", Boolean.FALSE);
                    ((AtomicLong) getField(bridge, "videoRxPackets")).set(3L);
                    invoke(bridge, "scheduleLobbyVListReregisterCheck", new Class<?>[]{int.class}, Integer.valueOf(8));
                    Thread.sleep(1750L);
                    checkEquals(1, requests.size(), "video RX > 0 must suppress reregister");
                } finally {
                    server.stop(0);
                }
            }
        });

        test("stale lobby VList recheck from call 1 does not block call 2 re-registration", new TestBody() {
            @Override public void run() throws Exception {
                final CopyOnWriteArrayList<CapturedRequest> requests = new CopyOnWriteArrayList<CapturedRequest>();
                HttpServer server = startServer(requests, 200, "<ok/>");
                try {
                    String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/reregister2";
                    final SipIntercomBridge bridge = new SipIntercomBridge(new Config(null));
                    setField(bridge, "running", Boolean.TRUE);
                    setCallState(bridge, "ACTIVE");
                    setField(bridge, "activePlace", "lobby");
                    setField(bridge, "silentDoorWake", Boolean.FALSE);
                    setField(bridge, "vListRegistered", Boolean.TRUE);
                    setField(bridge, "vListEndpointUrl", baseUrl);
                    setField(bridge, "vListTargetIp", "10.20.30.41");
                    setField(bridge, "vListTargetPort", Integer.valueOf(56512));
                    ((AtomicLong) getField(bridge, "videoRxPackets")).set(0L);

                    // Call #2 is active while a stale 1.5s timer from call #1 fires.
                    setField(bridge, "sessionSeq", Integer.valueOf(8));
                    setField(bridge, "vListLobbyReregisterDone", Boolean.FALSE);
                    invoke(bridge, "scheduleLobbyVListReregisterCheck", new Class<?>[]{int.class}, Integer.valueOf(7));
                    Thread.sleep(1750L);
                    checkEquals(0, requests.size(), "stale token must not send re-registration");
                    checkEquals(Boolean.FALSE, getField(bridge, "vListLobbyReregisterDone"),
                            "stale token must not consume call #2 one-shot flag");

                    invoke(bridge, "scheduleLobbyVListReregisterCheck", new Class<?>[]{int.class}, Integer.valueOf(8));
                    waitUntil(new Check() {
                        @Override public boolean ok() { return requests.size() >= 1; }
                    }, 3000L);
                    checkEquals(1, requests.size(), "call #2 must re-register once");
                    checkEquals(Boolean.TRUE, getField(bridge, "vListLobbyReregisterDone"),
                            "call #2 recheck marks done after valid retry");
                } finally {
                    server.stop(0);
                }
            }
        });

        test("door SOAP TLS acceptance fails closed for non-lobby hosts", new TestBody() {
            @Override public void run() throws Exception {
                String[] badHosts = {"8.8.8.8", "127.0.0.1", "192.168.0.10", "10.0.0.1", "10.0.0.2", "", null};
                for (String bad : badHosts) {
                    boolean threw = false;
                    try {
                        SipIntercomBridge.createLobbySslSocketFactory(bad);
                    } catch (IllegalArgumentException expected) {
                        threw = true;
                    }
                    check(threw, "self-signed TLS factory must reject expectedHost=" + bad);
                }
                SipIntercomBridge.createLobbySslSocketFactory("10.1.20.30");

                SipIntercomBridge.DoorOpenSoapResult rejected = SipIntercomBridge.sendLobbyDoorOpenSoapOnceDetailed(
                        "https://127.0.0.1:1/", "8.8.8.8", 15);
                check(!rejected.success, "invalid expectedHost must fail before TLS");
                checkEquals(-1, rejected.httpCode, "TLS rejection httpCode");
                check(rejected.failureReason.contains("TLS"), "TLS rejection detail: " + rejected.failureReason);
                check(rejected.failureReason.length() <= SipIntercomBridge.SOAP_ERROR_REASON_MAX,
                        "TLS rejection reason bounded");
            }
        });

        test("door SOAP classifies 200 OK success", new TestBody() {
            @Override public void run() throws Exception {
                SipIntercomBridge.DoorOpenSoapResult ok = SipIntercomBridge.classifyLobbyDoorOpenResponse(
                        200, "<?xml version=\"1.0\"?><SOAP-ENV:Envelope xmlns:SOAP-ENV=\"http://schemas.xmlsoap.org/soap/envelope/\" xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\" xmlns:xsd=\"http://www.w3.org/2001/XMLSchema\"><SOAP-ENV:Body><ns5:setOutOfBandDoorOpenResponse xmlns:ns5=\"urn:clbs\"><out xsi:type=\"xsd:int\">0</out></ns5:setOutOfBandDoorOpenResponse></SOAP-ENV:Body></SOAP-ENV:Envelope>");
                check(ok.success, "200 non-fault must succeed: " + ok.failureReason);
                checkEquals("", ok.failureReason, "success failureReason empty");
                checkEquals(200, ok.httpCode, "success httpCode");
                check(SipIntercomBridge.isLobbyDoorOpenSoapSuccess(200, "<ok/>"), "legacy success helper must agree");
                SipIntercomBridge.DoorOpenSoapResult empty = SipIntercomBridge.classifyLobbyDoorOpenResponse(200, "");
                check(empty.success, "200 empty body must succeed");
            }
        });

        test("door SOAP classifies 200 Fault as SOAP failure with fault reason", new TestBody() {
            @Override public void run() throws Exception {
                String body = "<?xml version=\"1.0\"?><SOAP-ENV:Envelope xmlns:SOAP-ENV=\"http://schemas.xmlsoap.org/soap/envelope/\">"
                        + "<SOAP-ENV:Body><SOAP-ENV:Fault><faultcode>SOAP-ENV:Server</faultcode>"
                        + "<faultstring>DoorBusy</faultstring></SOAP-ENV:Fault></SOAP-ENV:Body></SOAP-ENV:Envelope>";
                SipIntercomBridge.DoorOpenSoapResult result = SipIntercomBridge.classifyLobbyDoorOpenResponse(200, body);
                check(!result.success, "200 Fault must fail");
                check(result.failureReason.contains("HTTP 200"), "failure must include HTTP status: " + result.failureReason);
                check(result.failureReason.contains("SOAP Fault"), "failure must identify SOAP Fault: " + result.failureReason);
                check(result.failureReason.contains("SOAP-ENV:Server"), "failure must include faultcode: " + result.failureReason);
                check(result.failureReason.contains("DoorBusy"), "failure must include faultstring: " + result.failureReason);
                check(result.failureReason.length() <= SipIntercomBridge.SOAP_ERROR_REASON_MAX,
                        "fault reason must be <= 160 chars, got " + result.failureReason.length());
                check(!result.failureReason.contains("<") && !result.failureReason.contains(">"),
                        "fault reason must not contain XML tags: " + result.failureReason);
                check(!SipIntercomBridge.isLobbyDoorOpenSoapSuccess(200, body), "legacy helper must reject Fault");
            }
        });

        test("door SOAP XML parser ignores HTML faultstring attributes and extracts real SOAP Fault", new TestBody() {
            @Override public void run() throws Exception {
                SipIntercomBridge.DoorOpenSoapResult fakeHtml =
                        SipIntercomBridge.classifyLobbyDoorOpenResponse(500, "<div class=\"faultstring\">secret</div>");
                check(!fakeHtml.success, "HTML error page must fail");
                checkEquals("HTTP 500", fakeHtml.failureReason,
                        "HTML class faultstring must not be extracted");
                check(!fakeHtml.failureReason.contains("secret")
                                && !fakeHtml.failureReason.contains("faultstring"),
                        "HTML attributes/text must not leak: " + fakeHtml.failureReason);

                SipIntercomBridge.DoorOpenSoapResult malformedHtml =
                        SipIntercomBridge.classifyLobbyDoorOpenResponse(502,
                                "<html><body><div class=\"faultstring\">secret");
                check(!malformedHtml.success, "malformed HTML must fail");
                checkEquals("HTTP 502", malformedHtml.failureReason,
                        "malformed HTML must fall back to HTTP status only");

                String soap = "<?xml version=\"1.0\"?><SOAP-ENV:Envelope xmlns:SOAP-ENV=\"http://schemas.xmlsoap.org/soap/envelope/\">"
                        + "<SOAP-ENV:Body><SOAP-ENV:Fault><faultcode>SOAP-ENV:Server</faultcode>"
                        + "<faultstring>DoorDenied</faultstring></SOAP-ENV:Fault></SOAP-ENV:Body></SOAP-ENV:Envelope>";
                SipIntercomBridge.DoorOpenSoapResult realFault =
                        SipIntercomBridge.classifyLobbyDoorOpenResponse(500, soap);
                check(!realFault.success, "real SOAP Fault must fail");
                checkEquals("HTTP 500 SOAP Fault SOAP-ENV:Server: DoorDenied",
                        realFault.failureReason, "real SOAP Fault extracted cleanly");
                check(realFault.failureReason.length() <= SipIntercomBridge.SOAP_ERROR_REASON_MAX,
                        "real SOAP Fault reason bounded");
            }
        });

        test("door SOAP error reasons stay structured and bounded without XML body dumps", new TestBody() {
            @Override public void run() throws Exception {
                StringBuilder longBody = new StringBuilder("<SOAP-ENV:Envelope xmlns:SOAP-ENV=\"http://schemas.xmlsoap.org/soap/envelope/\">\r\n<SOAP-ENV:Body><SOAP-ENV:Fault>");
                longBody.append("<faultcode>SOAP-ENV:Server</faultcode><faultstring>");
                for (int i = 0; i < 60; i++) longBody.append("door-busy-detail-").append(i).append("\t");
                longBody.append("</faultstring></SOAP-ENV:Fault></SOAP-ENV:Body></SOAP-ENV:Envelope>");

                SipIntercomBridge.DoorOpenSoapResult fault =
                        SipIntercomBridge.classifyLobbyDoorOpenResponse(500, longBody.toString());
                check(!fault.success, "500 Fault must fail");
                checkEquals(500, fault.httpCode, "Fault httpCode");
                check(fault.failureReason.startsWith("HTTP 500 SOAP Fault SOAP-ENV:Server:"),
                        "structured Fault reason: " + fault.failureReason);
                check(fault.failureReason.length() <= SipIntercomBridge.SOAP_ERROR_REASON_MAX,
                        "Fault reason must be <= 160 chars, got " + fault.failureReason.length());
                check(!fault.failureReason.contains("<") && !fault.failureReason.contains(">"),
                        "Fault reason must not include raw XML tags: " + fault.failureReason);
                check(!fault.failureReason.contains("Envelope") && !fault.failureReason.contains("Body"),
                        "Fault reason must not dump XML body: " + fault.failureReason);

                StringBuilder longHtml = new StringBuilder("<html>\r\n<body>\n");
                for (int i = 0; i < 60; i++) longHtml.append("error-line-").append(i).append("\t");
                longHtml.append("</body></html>");
                SipIntercomBridge.DoorOpenSoapResult non200 =
                        SipIntercomBridge.classifyLobbyDoorOpenResponse(503, longHtml.toString());
                check(!non200.success, "non-200 must fail");
                checkEquals(503, non200.httpCode, "non-200 httpCode");
                checkEquals("HTTP 503", non200.failureReason, "non-200 body must not be dumped into reason");
                check(non200.failureReason.length() <= SipIntercomBridge.SOAP_ERROR_REASON_MAX,
                        "non-200 reason must be <= 160 chars");

                SipIntercomBridge.DoorOpenSoapResult empty = SipIntercomBridge.classifyLobbyDoorOpenResponse(404, "");
                check(!empty.success, "404 must fail");
                checkEquals("HTTP 404", empty.failureReason, "404 empty body reason");

                Log.clear();
                SipIntercomBridge.DoorOpenSoapResult logged =
                        SipIntercomBridge.classifyLobbyDoorOpenResponse(500, longBody.toString());
                check(logged.failureReason.length() <= SipIntercomBridge.SOAP_ERROR_REASON_MAX,
                        "reason stays bounded");
                check(!logged.failureReason.contains("door-busy-detail-59"),
                        "reason must not dump long fault body text: " + logged.failureReason);
            }
        });

        test("door SOAP classifies exception distinctly from HTTP results", new TestBody() {
            @Override public void run() throws Exception {
                SipIntercomBridge.DoorOpenSoapResult result =
                        SipIntercomBridge.sendLobbyDoorOpenSoapOnceDetailed("not-a-url", "127.0.0.1", 15);
                check(!result.success, "invalid URL must fail");
                checkEquals(-1, result.httpCode, "exception httpCode");
                check(result.failureReason.startsWith("요청 예외: MalformedURLException"),
                        "exception failure detail: " + result.failureReason);
            }
        });

        test("door SOAP HTTP path captures workflow, headers and failure classification", new TestBody() {
            @Override public void run() throws Exception {
                final CopyOnWriteArrayList<CapturedRequest> requests = new CopyOnWriteArrayList<CapturedRequest>();
                HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
                server.createContext("/ok", new FixedHandler(requests, 200, "<SOAP-ENV:Envelope xmlns:SOAP-ENV=\"http://schemas.xmlsoap.org/soap/envelope/\"><out>0</out></SOAP-ENV:Envelope>"));
                server.createContext("/fault", new FixedHandler(requests, 200,
                        "<SOAP-ENV:Envelope xmlns:SOAP-ENV=\"http://schemas.xmlsoap.org/soap/envelope/\"><SOAP-ENV:Body><SOAP-ENV:Fault><faultcode>SOAP-ENV:Server</faultcode><faultstring>Denied</faultstring></SOAP-ENV:Fault></SOAP-ENV:Body></SOAP-ENV:Envelope>"));
                server.createContext("/err", new FixedHandler(requests, 500, "Internal boom"));
                server.start();
                try {
                    String root = "http://127.0.0.1:" + server.getAddress().getPort();
                    SipIntercomBridge.DoorOpenSoapResult ok =
                            SipIntercomBridge.sendLobbyDoorOpenSoapOnceDetailed(root + "/ok", "127.0.0.1", 15);
                    check(ok.success, "HTTP 200 OK must succeed: " + ok.failureReason);

                    SipIntercomBridge.DoorOpenSoapResult fault =
                            SipIntercomBridge.sendLobbyDoorOpenSoapOnceDetailed(root + "/fault", "127.0.0.1", 15);
                    check(!fault.success, "HTTP 200 Fault must fail");
                    check(fault.failureReason.contains("SOAP Fault") && fault.failureReason.contains("Denied"),
                            "Fault reason: " + fault.failureReason);

                    SipIntercomBridge.DoorOpenSoapResult err =
                            SipIntercomBridge.sendLobbyDoorOpenSoapOnceDetailed(root + "/err", "127.0.0.1", 15);
                    check(!err.success, "HTTP 500 must fail");
                    checkEquals(500, err.httpCode, "err httpCode");
                    checkEquals("HTTP 500", err.failureReason, "HTTP 500 must not dump response body");

                    checkEquals(3, requests.size(), "three SOAP requests captured");
                    CapturedRequest req = requests.get(0);
                    checkEquals("POST", req.method, "door SOAP method");
                    checkEquals("/ok", req.path, "door SOAP path");
                    checkEquals("\"\"", req.headers.get("soapaction"), "door SOAPAction header");
                    check(req.headers.get("content-type").toLowerCase(Locale.US).contains("text/xml"), "door content-type");
                    checkEquals("gSOAP/2.8", req.headers.get("user-agent"), "door User-Agent header");
                    check(req.body.contains("<ns5:setOutOfBandDoorOpen><in xsi:type=\"xsd:int\">15</in></ns5:setOutOfBandDoorOpen>"),
                            "door request body: " + req.body);
                } finally {
                    server.stop(0);
                }
            }
        });

        test("lobby door failure detail propagated instead of always 응답 없음", new TestBody() {
            @Override public void run() throws Exception {
                String formatted = SipIntercomBridge.formatLobbyDoorOpenFailureLog("12:00:00", "10.20.30.40", "HTTP 500 boom");
                checkEquals("12:00:00 공동현관 열기 실패 (SIP 10.20.30.40 HTTP 500 boom)", formatted, "failure log format");
                check(!formatted.contains(SipIntercomBridge.DOOR_OPEN_PENDING_FAILURE), "detail must replace fallback text");
                String fallback = SipIntercomBridge.formatLobbyDoorOpenFailureLog("12:00:00", "10.20.30.40", "");
                check(fallback.contains(SipIntercomBridge.DOOR_OPEN_PENDING_FAILURE), "empty detail falls back to 응답 없음");
                String nullFallback = SipIntercomBridge.formatLobbyDoorOpenFailureLog("12:00:00", "10.20.30.40", null);
                check(nullFallback.contains(SipIntercomBridge.DOOR_OPEN_PENDING_FAILURE), "null detail falls back to 응답 없음");

                SipIntercomBridge bridge = new SipIntercomBridge(new Config(null));
                setField(bridge, "eth0Ip", "10.20.30.41");
                check(!bridge.sendSipLobbyDoorOpen("bad-ip"), "invalid lobby IP must fail");
                check(bridge.getLastLobbyDoorOpenFailure().contains("유효하지 않은 로비 IP"),
                        "invalid IP failure detail: " + bridge.getLastLobbyDoorOpenFailure());
                check(!bridge.getLastLobbyDoorOpenFailure().contains(SipIntercomBridge.DOOR_OPEN_PENDING_FAILURE),
                        "invalid IP must not be reported as 응답 없음");
            }
        });

        test("RTP/WS diagnostics formatter and hangup/BYE transition reasons", new TestBody() {
            @Override public void run() throws Exception {
                String stats = SipIntercomBridge.formatSessionStats("periodic", 11, 22, 33, 44, true);
                checkEquals("SESSION_STATS reason=periodic audioRx=11 videoRx=22 audioTx=33 wsDropped=44 wsConnected=true",
                        stats, "stats format");
                check(SipIntercomBridge.formatSessionStats("", 0, 0, 0, 0, false)
                                .startsWith("SESSION_STATS reason=unknown "),
                        "empty reason must be unknown");

                final CopyOnWriteArrayList<CapturedRequest> requests = new CopyOnWriteArrayList<CapturedRequest>();
                HttpServer server = startServer(requests, 200, "<ok/>");
                try {
                    String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/vlist";
                    Log.clear();
                    final SipIntercomBridge bridge = new SipIntercomBridge(new Config(null));
                    setField(bridge, "wsConnected", Boolean.FALSE);
                    setCallState(bridge, "ACTIVE");
                    setField(bridge, "activePlace", "lobby");
                    setField(bridge, "activeFromUser", "801");
                    setField(bridge, "dialogCallId", "cid-hangup");
                    setField(bridge, "sessionSeq", Integer.valueOf(3));
                    setField(bridge, "vListRegistered", Boolean.TRUE);
                    setField(bridge, "vListTargetIp", "10.20.30.41");
                    setField(bridge, "vListTargetPort", Integer.valueOf(56512));
                    setField(bridge, "vListEndpointUrl", baseUrl);
                    ((AtomicLong) getField(bridge, "audioRxPackets")).set(5L);
                    ((AtomicLong) getField(bridge, "videoRxPackets")).set(2L);
                    ((AtomicLong) getField(bridge, "audioTxPackets")).set(4L);
                    ((AtomicLong) getField(bridge, "wsDroppedPackets")).set(1L);
                    invoke(bridge, "hangupCurrentSession", new Class<?>[0]);
                    waitUntil(new Check() {
                        @Override public boolean ok() { return requests.size() >= 1; }
                    }, 3000L);
                    checkEquals("idle", bridge.getLastEmittedCallState(), "hangup emitted state");
                    checkEquals("hangup", bridge.getLastEmittedCallStateReason(), "hangup reason");
                    checkEquals(Integer.valueOf(4), getField(bridge, "sessionSeq"), "hangup increments sessionSeq");
                    checkEquals(Boolean.FALSE, getField(bridge, "vListRegistered"), "hangup unregisters VList");
                    String hangupStats = "SESSION_STATS reason=hangup audioRx=5 videoRx=2 audioTx=4 wsDropped=1 wsConnected=false";
                    check(logContains(hangupStats), "hangup stats log missing: " + Log.messages());

                    Log.clear();
                    final SipIntercomBridge byeBridge = new SipIntercomBridge(new Config(null));
                    setField(byeBridge, "wsConnected", Boolean.FALSE);
                    setCallState(byeBridge, "ACTIVE");
                    setField(byeBridge, "activePlace", "front");
                    setField(byeBridge, "activeFromUser", "201");
                    setField(byeBridge, "dialogCallId", "cid-bye");
                    setField(byeBridge, "sessionSeq", Integer.valueOf(10));
                    ((AtomicLong) getField(byeBridge, "audioRxPackets")).set(7L);
                    ((AtomicLong) getField(byeBridge, "videoRxPackets")).set(8L);
                    ((AtomicLong) getField(byeBridge, "audioTxPackets")).set(9L);
                    ((AtomicLong) getField(byeBridge, "wsDroppedPackets")).set(0L);
                    String byeMsg = "BYE sip:501@10.0.0.5 SIP/2.0\r\n"
                            + "Via: SIP/2.0/UDP 10.0.0.20:5060;branch=z9hG4bKbye\r\n"
                            + "From: <sip:201@10.0.0.5>;tag=rtag\r\n"
                            + "To: <sip:501@10.0.0.5>;tag=ltag\r\n"
                            + "Call-ID: cid-bye\r\n"
                            + "CSeq: 2 BYE\r\n"
                            + "Content-Length: 0\r\n\r\n";
                    invoke(byeBridge, "handleSipMessage", new Class<?>[]{String.class}, byeMsg);
                    checkEquals("idle", byeBridge.getLastEmittedCallState(), "BYE emitted state");
                    checkEquals("bye", byeBridge.getLastEmittedCallStateReason(), "BYE reason");
                    checkEquals(Integer.valueOf(11), getField(byeBridge, "sessionSeq"), "BYE increments sessionSeq");
                    String byeStats = "SESSION_STATS reason=bye audioRx=7 videoRx=8 audioTx=9 wsDropped=0 wsConnected=false";
                    check(logContains(byeStats), "BYE stats log missing: " + Log.messages());
                } finally {
                    server.stop(0);
                }
            }
        });

        test("RTP RX loop counts audio/video packets and WS drops when disconnected", new TestBody() {
            @Override public void run() throws Exception {
                final SipIntercomBridge bridge = new SipIntercomBridge(new Config(null));
                setField(bridge, "running", Boolean.TRUE);
                setField(bridge, "sessionSeq", Integer.valueOf(1));
                setCallState(bridge, "ACTIVE");
                InetAddress loopback = InetAddress.getByName("127.0.0.1");
                setField(bridge, "remoteMediaIp", loopback);
                setField(bridge, "eth0Addr", loopback);
                setField(bridge, "negotiatedAudioPt", Integer.valueOf(0));
                setField(bridge, "wsConnected", Boolean.FALSE);

                DatagramSocket audioSock = new DatagramSocket(new InetSocketAddress(loopback, 0));
                audioSock.setSoTimeout(200);
                DatagramSocket videoSock = new DatagramSocket(new InetSocketAddress(loopback, 0));
                videoSock.setSoTimeout(200);
                Thread audioThread = startRtpThread(bridge, audioSock, false, 1);
                Thread videoThread = startRtpThread(bridge, videoSock, true, 1);
                try {
                    sendRtpPacket(audioSock, loopback, new byte[]{(byte) 0x80, 0x00, 0x00, 0x01,
                            0x00, 0x00, 0x00, 0x0A, 0x11, 0x22, 0x33, 0x44, (byte) 0xFF, (byte) 0xFF});
                    sendRtpPacket(videoSock, loopback, new byte[]{(byte) 0x80, 0x60, 0x00, 0x01,
                            0x00, 0x00, 0x00, 0x14, 0x11, 0x22, 0x33, 0x44, 0x67, 0x42, 0x00, 0x1F});
                    waitUntil(new Check() {
                        @Override public boolean ok() throws Exception {
                            return ((AtomicLong) getField(bridge, "audioRxPackets")).get() == 1L
                                    && ((AtomicLong) getField(bridge, "videoRxPackets")).get() == 1L
                                    && ((AtomicLong) getField(bridge, "wsDroppedPackets")).get() == 2L;
                        }
                    }, 3000L);
                    checkEquals(1L, ((AtomicLong) getField(bridge, "audioRxPackets")).get(), "audio RX count");
                    checkEquals(1L, ((AtomicLong) getField(bridge, "videoRxPackets")).get(), "video RX count");
                    checkEquals(2L, ((AtomicLong) getField(bridge, "wsDroppedPackets")).get(), "WS dropped count");
                } finally {
                    setCallState(bridge, "IDLE");
                    audioSock.close();
                    videoSock.close();
                    audioThread.join(2000L);
                    videoThread.join(2000L);
                }

                // WS connected: packets count as RX but are not counted as dropped.
                ((AtomicLong) getField(bridge, "audioRxPackets")).set(0L);
                ((AtomicLong) getField(bridge, "videoRxPackets")).set(0L);
                ((AtomicLong) getField(bridge, "wsDroppedPackets")).set(0L);
                setField(bridge, "sessionSeq", Integer.valueOf(2));
                setCallState(bridge, "ACTIVE");
                ByteArrayOutputStream wsCaptured = new ByteArrayOutputStream();
                setField(bridge, "wsOut", wsCaptured);
                setField(bridge, "wsConnected", Boolean.TRUE);
                DatagramSocket sock2 = new DatagramSocket(new InetSocketAddress(loopback, 0));
                sock2.setSoTimeout(200);
                Thread thread2 = startRtpThread(bridge, sock2, false, 2);
                try {
                    sendRtpPacket(sock2, loopback, new byte[]{(byte) 0x80, 0x00, 0x00, 0x02,
                            0x00, 0x00, 0x00, 0x0A, 0x11, 0x22, 0x33, 0x44, (byte) 0xFF, (byte) 0xFF});
                    waitUntil(new Check() {
                        @Override public boolean ok() throws Exception {
                            return ((AtomicLong) getField(bridge, "audioRxPackets")).get() == 1L;
                        }
                    }, 3000L);
                    checkEquals(1L, ((AtomicLong) getField(bridge, "audioRxPackets")).get(), "WS connected audio RX count");
                    checkEquals(0L, ((AtomicLong) getField(bridge, "wsDroppedPackets")).get(), "WS connected must not count drops");
                    byte[] frame = wsCaptured.toByteArray();
                    check(frame.length == 2 + 4 + 3, "expected masked WS binary frame (2+4+3 bytes), got " + frame.length);
                    checkEquals(0x82, frame[0] & 0xFF, "FIN + binary opcode 0x2");
                    check((frame[1] & 0x80) != 0, "mask bit must be set");
                    checkEquals(3, frame[1] & 0x7F, "payload length must be 3 (1 type + 2 PCM bytes)");
                    byte[] mask = new byte[]{frame[2], frame[3], frame[4], frame[5]};
                    checkEquals(0x02, (frame[6] ^ mask[0]) & 0xFF, "audio RX type byte 0x02");
                    checkEquals(0xFF, (frame[7] ^ mask[1]) & 0xFF, "PCM byte 0");
                    checkEquals(0xFF, (frame[8] ^ mask[2]) & 0xFF, "PCM byte 1");
                } finally {
                    setCallState(bridge, "IDLE");
                    sock2.close();
                    thread2.join(2000L);
                }
            }
        });

        test("incoming lobby INVITE captures lobby IP and session identity", new TestBody() {
            @Override public void run() throws Exception {
                SipIntercomBridge bridge = new SipIntercomBridge(new Config(null));
                setField(bridge, "eth0Ip", "10.0.0.5");
                setField(bridge, "eth0Addr", InetAddress.getByName("10.0.0.5"));
                String invite = "INVITE sip:501@10.0.0.5 SIP/2.0\r\n"
                        + "Via: SIP/2.0/UDP 10.0.0.20:5060;branch=z9hG4bKinv\r\n"
                        + "From: <sip:801@10.0.0.20>;tag=ltag\r\n"
                        + "To: <sip:501@10.0.0.5>\r\n"
                        + "Call-ID: cid-invite\r\n"
                        + "CSeq: 1 INVITE\r\n"
                        + "Contact: <sip:801@10.0.0.20:5060>\r\n"
                        + "Content-Type: application/sdp\r\n"
                        + "Content-Length: 0\r\n\r\n";
                invoke(bridge, "handleSipMessage", new Class<?>[]{String.class}, invite);
                checkEquals("ringing", bridge.getLastEmittedCallState(), "incoming INVITE state");
                checkEquals("lobby", getField(bridge, "activePlace"), "incoming INVITE place");
                checkEquals("801", getField(bridge, "activeFromUser"), "incoming INVITE from user");
                checkEquals("10.0.0.20", bridge.getLobbyIpForOpen(true, 0L, SipIntercomBridge.LOBBY_RECENT_IP_MAX_AGE_MS),
                        "captured lobby IP");
            }
        });

        test("door SOAP sends HTTP Basic Authorization header and passes 401-protected server", new TestBody() {
            @Override public void run() throws Exception {
                final String expectedAuth = SipIntercomBridge.buildBasicAuthHeader("testuser", "testpass");
                check(expectedAuth != null && expectedAuth.startsWith("Basic "), "Basic auth header generated");
                check(SipIntercomBridge.buildBasicAuthHeader("", "pass") == null, "empty user returns null auth");

                final CopyOnWriteArrayList<CapturedRequest> requests = new CopyOnWriteArrayList<CapturedRequest>();
                HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
                server.createContext("/auth", new HttpHandler() {
                    @Override public void handle(HttpExchange ex) throws IOException {
                        byte[] body = readAll(ex.getRequestBody());
                        Map<String, String> headers = new HashMap<String, String>();
                        for (Map.Entry<String, List<String>> entry : ex.getRequestHeaders().entrySet()) {
                            headers.put(entry.getKey().toLowerCase(Locale.US),
                                    entry.getValue().isEmpty() ? "" : entry.getValue().get(0));
                        }
                        requests.add(new CapturedRequest(ex.getRequestMethod(), ex.getRequestURI().getPath(),
                                headers, new String(body, StandardCharsets.UTF_8)));
                        String gotAuth = headers.get("authorization");
                        int status;
                        String resp;
                        if (expectedAuth.equals(gotAuth)) {
                            status = 200;
                            resp = "<SOAP-ENV:Envelope xmlns:SOAP-ENV=\"http://schemas.xmlsoap.org/soap/envelope/\"><SOAP-ENV:Body><out>0</out></SOAP-ENV:Body></SOAP-ENV:Envelope>";
                        } else {
                            status = 401;
                            resp = "<SOAP-ENV:Envelope xmlns:SOAP-ENV=\"http://schemas.xmlsoap.org/soap/envelope/\"><SOAP-ENV:Body><SOAP-ENV:Fault><faultcode>SOAP-ENV:Client</faultcode><faultstring>HTTP Error: 401 Unauthorized</faultstring></SOAP-ENV:Fault></SOAP-ENV:Body></SOAP-ENV:Envelope>";
                        }
                        byte[] bytes = resp.getBytes(StandardCharsets.UTF_8);
                        ex.getResponseHeaders().set("Content-Type", "text/xml; charset=utf-8");
                        ex.sendResponseHeaders(status, bytes.length);
                        ex.getResponseBody().write(bytes);
                        ex.close();
                    }
                });
                server.start();
                try {
                    String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/auth";
                    SipIntercomBridge.DoorOpenSoapResult unauth =
                            SipIntercomBridge.sendLobbyDoorOpenSoapOnceDetailed(url, "127.0.0.1", 15, null);
                    check(!unauth.success && unauth.httpCode == 401, "missing auth must get 401");

                    SipIntercomBridge.DoorOpenSoapResult authed =
                            SipIntercomBridge.sendLobbyDoorOpenSoapOnceDetailed(url, "127.0.0.1", 15, expectedAuth);
                    check(authed.success && authed.httpCode == 200, "valid Basic auth must succeed: " + authed.failureReason);
                    checkEquals(2, requests.size(), "two auth test requests captured");
                    checkEquals(expectedAuth, requests.get(1).headers.get("authorization"), "Authorization header sent");
                } finally {
                    server.stop(0);
                }
            }
        });

        test("early video VList ensure check retries during INCOMING_RINGING for front and lobby", new TestBody() {
            @Override public void run() throws Exception {
                final CopyOnWriteArrayList<CapturedRequest> requests = new CopyOnWriteArrayList<CapturedRequest>();
                HttpServer server = startServer(requests, 200, "<ok/>");
                try {
                    String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/earlyvlist";
                    final SipIntercomBridge bridge = new SipIntercomBridge(new Config(null));
                    setField(bridge, "running", Boolean.TRUE);
                    setField(bridge, "sessionSeq", Integer.valueOf(21));
                    setCallState(bridge, "INCOMING_RINGING");
                    setField(bridge, "activePlace", "front");
                    setField(bridge, "silentDoorWake", Boolean.FALSE);
                    setField(bridge, "vListRegistered", Boolean.TRUE);
                    setField(bridge, "vListEndpointUrl", baseUrl);
                    setField(bridge, "vListTargetIp", "127.0.0.1");
                    setField(bridge, "vListTargetPort", Integer.valueOf(56512));
                    ((AtomicLong) getField(bridge, "videoRxPackets")).set(0L);

                    invoke(bridge, "scheduleVListEnsureCheck",
                            new Class<?>[]{int.class, long.class, long.class},
                            Integer.valueOf(21), Long.valueOf(80L), Long.valueOf(0L));
                    waitUntil(new Check() {
                        @Override public boolean ok() { return requests.size() >= 1; }
                    }, 2000L);
                    checkEquals("/earlyvlist", requests.get(0).path, "early video retry path");
                    check(requests.get(0).body.contains("<ns1:pushVList><ip>127.0.0.1</ip><port xsi:type=\"xsd:int\">56512</port></ns1:pushVList>"),
                            "early video push body: " + requests.get(0).body);

                    // Once packets advance past baseline, retry must be suppressed
                    ((AtomicLong) getField(bridge, "videoRxPackets")).set(5L);
                    invoke(bridge, "scheduleVListEnsureCheck",
                            new Class<?>[]{int.class, long.class, long.class},
                            Integer.valueOf(21), Long.valueOf(80L), Long.valueOf(0L));
                    Thread.sleep(200L);
                    checkEquals(1, requests.size(), "advancing video RX must suppress ensure retry");

                    // Also exercise lobby arm during INCOMING_RINGING
                    setField(bridge, "sessionSeq", Integer.valueOf(22));
                    setField(bridge, "activePlace", "lobby");
                    setField(bridge, "vListTargetIp", "10.1.1.25");
                    ((AtomicLong) getField(bridge, "videoRxPackets")).set(0L);
                    invoke(bridge, "scheduleVListEnsureCheck",
                            new Class<?>[]{int.class, long.class, long.class},
                            Integer.valueOf(22), Long.valueOf(80L), Long.valueOf(0L));
                    waitUntil(new Check() {
                        @Override public boolean ok() { return requests.size() >= 2; }
                    }, 2000L);
                    check(requests.get(1).body.contains("<ns1:pushVList><ip>10.1.1.25</ip><port xsi:type=\"xsd:int\">56512</port></ns1:pushVList>"),
                            "lobby early video push body: " + requests.get(1).body);
                } finally {
                    server.stop(0);
                }
            }
        });

        test("VList target lobby accepts multiple 10.x lobby IPs and rejects non-10.x, gateways, and self", new TestBody() {
            @Override public void run() throws Exception {
                String[] validLobbyIps = {"10.1.1.27", "10.1.1.17", "10.20.30.40"};
                for (String lobbyIp : validLobbyIps) {
                    SipIntercomBridge.VListTarget target =
                            SipIntercomBridge.resolveVListTarget("lobby", "10.1.1.25", lobbyIp, 56512);
                    check(target != null, "lobby target must accept " + lobbyIp);
                    checkEquals("http://" + lobbyIp + ":29720/", target.endpointUrl, "lobby endpoint for " + lobbyIp);
                    checkEquals("10.1.1.25", target.advertiseIp, "lobby advertiseIp for " + lobbyIp);
                }
                String[] rejectedLobbyIps = {"192.168.1.10", "127.0.0.1", "8.8.8.8", "10.0.0.1", "10.0.0.2", "10.1.1.25"};
                for (String lobbyIp : rejectedLobbyIps) {
                    check(SipIntercomBridge.resolveVListTarget("lobby", "10.1.1.25", lobbyIp, 56512) == null,
                            "lobby target must reject " + lobbyIp);
                }
            }
        });

        test("VList raw socket sends exact HTTP/1.1 headers and logs 200 vs non-200", new TestBody() {
            @Override public void run() throws Exception {
                final CopyOnWriteArrayList<CapturedRequest> requests = new CopyOnWriteArrayList<CapturedRequest>();
                HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
                server.createContext("/ok", new FixedHandler(requests, 200, "<ok/>"));
                server.createContext("/method-err", new FixedHandler(requests, 405, "<err/>"));
                server.createContext("/server-err", new FixedHandler(requests, 500, "<err/>"));
                server.start();
                try {
                    int port = server.getAddress().getPort();
                    String root = "http://127.0.0.1:" + port;
                    SipIntercomBridge bridge = new SipIntercomBridge(new Config(null));

                    Log.clear();
                    invoke(bridge, "callCmxmmVList",
                            new Class<?>[]{boolean.class, String.class, String.class, int.class},
                            true, root + "/ok", "10.1.1.25", 56512);
                    checkEquals(1, requests.size(), "200 request captured");
                    CapturedRequest okReq = requests.get(0);
                    String expectedBody = SipIntercomBridge.buildCmxmmVListSoap(true, "10.1.1.25", 56512);
                    checkEquals("POST", okReq.method, "method");
                    checkEquals("/ok", okReq.path, "path");
                    checkEquals("127.0.0.1:" + port, okReq.headers.get("host"), "Host header");
                    checkEquals("text/xml; charset=utf-8", okReq.headers.get("content-type"), "Content-Type header");
                    checkEquals("\"\"", okReq.headers.get("soapaction"), "SOAPAction header");
                    checkEquals("gSOAP/2.8", okReq.headers.get("user-agent"), "User-Agent header");
                    checkEquals(String.valueOf(expectedBody.getBytes(StandardCharsets.UTF_8).length),
                            okReq.headers.get("content-length"), "Content-Length header");
                    checkEquals("close", okReq.headers.get("connection"), "Connection header");
                    checkEquals(expectedBody, okReq.body, "SOAP body");
                    check(logContains("I/SipIntercom: cmxmm pushVList(10.1.1.25:56512) via " + root + "/ok HTTP 200"),
                            "HTTP 200 info log missing: " + Log.messages());

                    Log.clear();
                    invoke(bridge, "callCmxmmVList",
                            new Class<?>[]{boolean.class, String.class, String.class, int.class},
                            false, root + "/method-err", "10.1.1.25", 56512);
                    check(logContains("W/SipIntercom: cmxmm popVList(10.1.1.25:56512) via " + root + "/method-err HTTP 405"),
                            "HTTP 405 warn log missing: " + Log.messages());

                    Log.clear();
                    invoke(bridge, "callCmxmmVList",
                            new Class<?>[]{boolean.class, String.class, String.class, int.class},
                            true, root + "/server-err", "10.1.1.25", 56512);
                    check(logContains("W/SipIntercom: cmxmm pushVList(10.1.1.25:56512) via " + root + "/server-err HTTP 500"),
                            "HTTP 500 warn log missing: " + Log.messages());
                } finally {
                    server.stop(0);
                }
            }
        });

        test("VList raw socket fails closed without connecting for disallowed hosts and header injection", new TestBody() {
            @Override public void run() throws Exception {
                final CopyOnWriteArrayList<CapturedRequest> requests = new CopyOnWriteArrayList<CapturedRequest>();
                HttpServer server = startServer(requests, 200, "<ok/>");
                try {
                    int port = server.getAddress().getPort();
                    SipIntercomBridge bridge = new SipIntercomBridge(new Config(null));
                    setField(bridge, "eth0Ip", "10.1.1.25");
                    String[] badUrls = {
                            "http://192.168.1.10:29720/",
                            "http://10.0.0.1:29720/",
                            "http://10.0.0.2:29720/",
                            "http://10.1.1.25:29720/",
                            "https://127.0.0.1:" + port + "/",
                            "http://127.0.0.1:" + port + "/bad\r\nX-Injected: 1",
                            "http://127.0.0.1:" + port + "/bad\npath",
                            "http://127.0.0.1:" + port + "/has space",
                            "http://user@127.0.0.1:" + port + "/",
                            "http://127.0.0.1:0/",
                            "http://127.0.0.1:70000/"
                    };
                    for (String badUrl : badUrls) {
                        Log.clear();
                        invoke(bridge, "callCmxmmVList",
                                new Class<?>[]{boolean.class, String.class, String.class, int.class},
                                true, badUrl, "10.1.1.25", 56512);
                        check(logContains("W/SipIntercom:") && logContains("rejected"),
                                "expected warn rejection log for " + badUrl + ", got: " + Log.messages());
                    }
                    checkEquals(0, requests.size(), "disallowed URLs must never connect to server");
                } finally {
                    server.stop(0);
                }
            }
        });

        test("lobby video RTP trusts activeLobbyRemoteAddr and drops untrusted IP", new TestBody() {
            @Override public void run() throws Exception {
                final InetAddress lobbyAddr = InetAddress.getByName("10.1.1.17");
                final InetAddress proxyAddr = InetAddress.getByName("10.0.0.2");
                final InetAddress eth0Addr = InetAddress.getByName("10.1.1.25");
                final InetAddress untrustedAddr = InetAddress.getByName("10.1.1.99");

                // Helper check for null remoteMediaIp, proxy remoteMediaIp, untrusted IP, and non-lobby audio
                check(SipIntercomBridge.isTrustedRtpSource(lobbyAddr, null, lobbyAddr, eth0Addr),
                        "lobby video IP trusted when remoteMediaIp is null");
                check(SipIntercomBridge.isTrustedRtpSource(lobbyAddr, proxyAddr, lobbyAddr, eth0Addr),
                        "lobby video IP trusted when remoteMediaIp is proxy");
                check(!SipIntercomBridge.isTrustedRtpSource(untrustedAddr, proxyAddr, lobbyAddr, eth0Addr),
                        "untrusted IP must be dropped");
                check(!SipIntercomBridge.isTrustedRtpSource(lobbyAddr, proxyAddr, null, eth0Addr),
                        "non-lobby/audio must not trust lobbyVideoIp");

                // Incoming lobby INVITE populates activeLobbyRemoteAddr and resetDialogLocked clears it
                final SipIntercomBridge bridge = new SipIntercomBridge(new Config(null));
                setField(bridge, "running", Boolean.TRUE);
                setField(bridge, "eth0Ip", "10.1.1.25");
                setField(bridge, "eth0Addr", eth0Addr);
                String invite = "INVITE sip:501@10.1.1.25 SIP/2.0\r\n"
                        + "Via: SIP/2.0/UDP 10.1.1.17:5060;branch=z9hG4bKlobby\r\n"
                        + "From: <sip:801@10.1.1.17>;tag=ltag\r\n"
                        + "To: <sip:501@10.1.1.25>\r\n"
                        + "Call-ID: cid-lobby-rtp\r\n"
                        + "CSeq: 1 INVITE\r\n"
                        + "Contact: <sip:801@10.1.1.17:5060>\r\n"
                        + "Content-Length: 0\r\n\r\n";
                invoke(bridge, "handleSipMessage", new Class<?>[]{String.class}, invite);
                checkEquals(lobbyAddr, getField(bridge, "activeLobbyRemoteAddr"), "activeLobbyRemoteAddr captured");
                int seq = ((Integer) getField(bridge, "sessionSeq")).intValue();

                // Exercise real runRtpRxLoop with remoteMediaIp=proxyAddr (10.0.0.2)
                setField(bridge, "remoteMediaIp", proxyAddr);
                setField(bridge, "wsConnected", Boolean.FALSE);
                final AtomicInteger idx = new AtomicInteger(0);
                final byte[] validRtp = new byte[]{(byte) 0x80, 0x60, 0x00, 0x01,
                        0x00, 0x00, 0x00, 0x14, 0x11, 0x22, 0x33, 0x44, 0x67, 0x42};
                DatagramSocket fakeSock = new DatagramSocket((java.net.SocketAddress) null) {
                    @Override public synchronized void receive(DatagramPacket p) throws IOException {
                        int n = idx.getAndIncrement();
                        if (n == 0) {
                            System.arraycopy(validRtp, 0, p.getData(), 0, validRtp.length);
                            p.setLength(validRtp.length);
                            p.setAddress(untrustedAddr);
                            p.setPort(40000);
                        } else if (n == 1) {
                            System.arraycopy(validRtp, 0, p.getData(), 0, validRtp.length);
                            p.setLength(validRtp.length);
                            p.setAddress(lobbyAddr);
                            p.setPort(40000);
                        } else {
                            try { setCallState(bridge, "IDLE"); } catch (Exception ignored) {}
                            throw new java.net.SocketTimeoutException("done");
                        }
                    }
                };
                Thread t = startRtpThread(bridge, fakeSock, true, seq);
                t.join(2000L);
                fakeSock.close();
                checkEquals(1L, ((AtomicLong) getField(bridge, "videoRxPackets")).get(),
                        "only activeLobbyRemoteAddr packet accepted; untrusted dropped");

                synchronized (getField(bridge, "sipLock")) {
                    invoke(bridge, "resetDialogLocked", new Class<?>[0]);
                }
                check(getField(bridge, "activeLobbyRemoteAddr") == null, "resetDialogLocked clears activeLobbyRemoteAddr");
            }
        });

        test("VList raw socket handles keep-alive Content-Length fast, SOAP Fault 200, and truncated timeout", new TestBody() {
            @Override public void run() throws Exception {
                final SipIntercomBridge bridge = new SipIntercomBridge(new Config(null));

                // 1) Keep-alive server with Content-Length sleeps 2000ms before closing
                final ServerSocket keepAliveServer = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"));
                Thread kaThread = new Thread(new Runnable() {
                    @Override public void run() {
                        try {
                            Socket s = keepAliveServer.accept();
                            byte[] body = "<ok/>".getBytes(StandardCharsets.UTF_8);
                            String resp = "HTTP/1.1 200 OK\r\nContent-Length: " + body.length + "\r\nConnection: keep-alive\r\n\r\n";
                            OutputStream os = s.getOutputStream();
                            os.write(resp.getBytes("ISO-8859-1"));
                            os.write(body);
                            os.flush();
                            Thread.sleep(2000L);
                            s.close();
                        } catch (Exception ignored) {}
                    }
                });
                kaThread.setDaemon(true);
                kaThread.start();
                try {
                    long t0 = System.nanoTime();
                    SipIntercomBridge.VListCallResult res = bridge.callCmxmmVListDetailed(
                            true, "http://127.0.0.1:" + keepAliveServer.getLocalPort() + "/", "10.1.1.25", 56512);
                    long elapsedMs = (System.nanoTime() - t0) / 1_000_000L;
                    check(res.success && res.httpCode == 200, "keep-alive 200 must succeed: " + res.detail);
                    check(elapsedMs < 700L, "keep-alive Content-Length must return fast, took " + elapsedMs + "ms");
                } finally {
                    keepAliveServer.close();
                    kaThread.join(2500L);
                }

                // 2) HTTP 200 with SOAP Fault must fail and log W/SipIntercom
                final CopyOnWriteArrayList<CapturedRequest> requests = new CopyOnWriteArrayList<CapturedRequest>();
                String faultXml = "<?xml version=\"1.0\"?><SOAP-ENV:Envelope xmlns:SOAP-ENV=\"http://schemas.xmlsoap.org/soap/envelope/\">"
                        + "<SOAP-ENV:Body><SOAP-ENV:Fault><faultcode>SOAP-ENV:Server</faultcode>"
                        + "<faultstring>VListFull</faultstring></SOAP-ENV:Fault></SOAP-ENV:Body></SOAP-ENV:Envelope>";
                HttpServer faultServer = startServer(requests, 200, faultXml);
                try {
                    Log.clear();
                    SipIntercomBridge.VListCallResult res = bridge.callCmxmmVListDetailed(
                            true, "http://127.0.0.1:" + faultServer.getAddress().getPort() + "/", "10.1.1.25", 56512);
                    check(!res.success && res.httpCode == 200, "HTTP 200 SOAP Fault must return failure");
                    check(res.detail.contains("VListFull"), "SOAP Fault detail missing: " + res.detail);
                    check(logContains("W/SipIntercom:") && logContains("HTTP 200 SOAP Fault"),
                            "SOAP Fault must log warning: " + Log.messages());
                } finally {
                    faultServer.stop(0);
                }

                // 3) Truncated response stalling before \r\n\r\n must time out as failure
                final ServerSocket truncServer = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"));
                final AtomicBoolean truncDone = new AtomicBoolean(false);
                Thread trThread = new Thread(new Runnable() {
                    @Override public void run() {
                        try {
                            Socket s = truncServer.accept();
                            OutputStream os = s.getOutputStream();
                            os.write("HTTP/1.1 200 OK\r\n".getBytes("ISO-8859-1"));
                            os.flush();
                            Thread.sleep(2000L);
                            s.close();
                        } catch (Exception ignored) {} finally {
                            truncDone.set(true);
                        }
                    }
                });
                trThread.setDaemon(true);
                trThread.start();
                try {
                    Log.clear();
                    SipIntercomBridge.VListCallResult res = bridge.callCmxmmVListDetailed(
                            true, "http://127.0.0.1:" + truncServer.getLocalPort() + "/", "10.1.1.25", 56512);
                    check(!res.success && res.httpCode == -1, "truncated response must fail, got http=" + res.httpCode + " detail=" + res.detail);
                    check(logContains("W/SipIntercom:") && !logContains("HTTP 200"),
                            "truncated response must not log HTTP 200: " + Log.messages());
                } finally {
                    truncServer.close();
                    trThread.join(2500L);
                }
            }
        });

        test("empty eth0Ip fails closed for non-loopback VList and lobby door open", new TestBody() {
            @Override public void run() throws Exception {
                SipIntercomBridge bridge = new SipIntercomBridge(new Config(null));
                setField(bridge, "eth0Ip", "");
                SipIntercomBridge.VListCallResult vres = bridge.callCmxmmVListDetailed(
                        true, "http://10.1.1.27:29720/", "10.1.1.25", 56512);
                check(!vres.success && vres.detail.contains("rejected disallowed host"),
                        "empty eth0Ip must reject non-loopback VList: " + vres.detail);
                check(!bridge.sendSipLobbyDoorOpen("10.1.1.27"),
                        "empty eth0Ip must fail closed for sendSipLobbyDoorOpen");
                check(bridge.getLastLobbyDoorOpenFailure().contains("eth0"),
                        "failure detail should mention eth0: " + bridge.getLastLobbyDoorOpenFailure());
            }
        });

        test("VList validates SOAP ip/port, non-ASCII chars, empty port, and percent-encoded path", new TestBody() {
            @Override public void run() throws Exception {
                SipIntercomBridge bridge = new SipIntercomBridge(new Config(null));
                final CopyOnWriteArrayList<CapturedRequest> requests = new CopyOnWriteArrayList<CapturedRequest>();
                HttpServer server = startServer(requests, 200, "<ok/>");
                try {
                    int port = server.getAddress().getPort();
                    String local = "http://127.0.0.1:" + port + "/";
                    SipIntercomBridge.VListCallResult r1 =
                            bridge.callCmxmmVListDetailed(true, local, "10.1.1.25</ip><evil/>", 56512);
                    check(!r1.success && "rejected invalid SOAP target".equals(r1.detail),
                            "XML injection ip must be rejected: " + r1.detail);
                    SipIntercomBridge.VListCallResult r2 =
                            bridge.callCmxmmVListDetailed(true, local, "10.1.1.25", 0);
                    check(!r2.success && "rejected invalid SOAP target".equals(r2.detail),
                            "port 0 must be rejected: " + r2.detail);
                    SipIntercomBridge.VListCallResult r3 =
                            bridge.callCmxmmVListDetailed(true, local, "10.1.1.25", 65536);
                    check(!r3.success && "rejected invalid SOAP target".equals(r3.detail),
                            "port 65536 must be rejected: " + r3.detail);
                    SipIntercomBridge.VListCallResult r4 =
                            bridge.callCmxmmVListDetailed(true, "http://127.0.0.1:" + port + "/a\u00A0b", "10.1.1.25", 56512);
                    check(!r4.success && "rejected unsafe endpoint".equals(r4.detail),
                            "NBSP non-ASCII char must be rejected: " + r4.detail);
                    SipIntercomBridge.VListCallResult r5 =
                            bridge.callCmxmmVListDetailed(true, "http://127.0.0.1:" + port + "/a\u0085b", "10.1.1.25", 56512);
                    check(!r5.success && "rejected unsafe endpoint".equals(r5.detail),
                            "NEL non-ASCII char must be rejected: " + r5.detail);
                    SipIntercomBridge.VListCallResult r6 =
                            bridge.callCmxmmVListDetailed(true, "http://127.0.0.1:/", "10.1.1.25", 56512);
                    check(!r6.success && "rejected unsafe endpoint".equals(r6.detail),
                            "trailing colon empty port must be rejected: " + r6.detail);
                    checkEquals(0, requests.size(), "all 6 negative checks must never connect to server");

                    // Percent-encoded CRLF in path must NOT inject a raw header
                    SipIntercomBridge.VListCallResult res = bridge.callCmxmmVListDetailed(
                            true, "http://127.0.0.1:" + port + "/%0d%0aX-Injected:1",
                            "10.1.1.25", 56512);
                    check(res.success && requests.size() == 1, "encoded path request completes normally");
                    check(!requests.get(0).headers.containsKey("x-injected"),
                            "percent-encoded CRLF must not inject HTTP header");
                } finally {
                    server.stop(0);
                }
            }
        });

        test("SDP c=IN IP4 rejects external/hostname IPs and isTrustedRtpSource enforces IPv4 10.x/loopback", new TestBody() {
            @Override public void run() throws Exception {
                SipIntercomBridge bridge = new SipIntercomBridge(new Config(null));
                InetAddress lobbyAddr = InetAddress.getByName("10.1.1.17");
                setField(bridge, "remoteMediaIp", lobbyAddr);
                synchronized (getField(bridge, "sipLock")) {
                    invoke(bridge, "parseRemoteSdpLocked", new Class<?>[]{String.class},
                            "v=0\r\nc=IN IP4 192.168.1.1\r\nm=video 5000 RTP/AVP 96\r\n");
                }
                check(getField(bridge, "remoteMediaIp") == null, "192.168.x.x SDP must clear remoteMediaIp");

                setField(bridge, "remoteMediaIp", lobbyAddr);
                synchronized (getField(bridge, "sipLock")) {
                    invoke(bridge, "parseRemoteSdpLocked", new Class<?>[]{String.class},
                            "v=0\r\nm=video 5000 RTP/AVP 96\r\nc=IN IP4 non-existent.invalid\r\n");
                }
                check(getField(bridge, "remoteMediaIp") == null, "hostname SDP must fail closed and clear remoteMediaIp");

                setField(bridge, "remoteMediaIp", null);
                synchronized (getField(bridge, "sipLock")) {
                    invoke(bridge, "parseRemoteSdpLocked", new Class<?>[]{String.class},
                            "v=0\r\nm=video 5000 RTP/AVP 96\r\nc=IN IP4 10.1.1.27\r\n");
                }
                checkEquals(InetAddress.getByName("10.1.1.27"), getField(bridge, "remoteMediaIp"),
                        "10.x SDP IP accepted");

                InetAddress lan192 = InetAddress.getByName("192.168.1.10");
                InetAddress ipv6 = InetAddress.getByName("::1");
                check(!SipIntercomBridge.isTrustedRtpSource(lan192, lan192, null, null),
                        "192.168.x.x must never be trusted even if passed as allowedIp");
                check(!SipIntercomBridge.isTrustedRtpSource(ipv6, ipv6, null, null),
                        "IPv6 must never be trusted");
                check(SipIntercomBridge.isTrustedRtpSource(InetAddress.getByName("127.0.0.1"), null, null, null),
                        "IPv4 loopback trusted");
            }
        });

        test("VList rejects chunked encoding, conflicting Content-Length, oversized Content-Length, and malformed HTTP 200 XML", new TestBody() {
            @Override public void run() throws Exception {
                SipIntercomBridge bridge = new SipIntercomBridge(new Config(null));
                String[] badRawResponses = {
                        "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n5\r\n<ok/>\r\n0\r\n\r\n",
                        "HTTP/1.1 200 OK\r\nContent-Length: 5\r\nContent-Length: 6\r\n\r\n<ok/>",
                        "HTTP/1.1 200 OK\r\nContent-Length: 99999\r\n\r\n<ok/>",
                        "HTTP/1.1 200 OK\r\nContent-Length: 10\r\n\r\n<ok>broken"
                };
                String[] expectedSubstr = {
                        "invalid response framing",
                        "invalid response framing",
                        "invalid response framing",
                        "malformed SOAP XML"
                };
                for (int i = 0; i < badRawResponses.length; i++) {
                    final byte[] rawResp = badRawResponses[i].getBytes(StandardCharsets.UTF_8);
                    final ServerSocket srv = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"));
                    Thread th = new Thread(new Runnable() {
                        @Override public void run() {
                            try {
                                Socket s = srv.accept();
                                OutputStream os = s.getOutputStream();
                                os.write(rawResp);
                                os.flush();
                                s.close();
                            } catch (Exception ignored) {}
                        }
                    });
                    th.setDaemon(true);
                    th.start();
                    try {
                        SipIntercomBridge.VListCallResult res = bridge.callCmxmmVListDetailed(
                                true, "http://127.0.0.1:" + srv.getLocalPort() + "/", "10.1.1.25", 56512);
                        check(!res.success && res.detail.contains(expectedSubstr[i]),
                                "case " + i + " expected '" + expectedSubstr[i] + "', got success=" + res.success + " detail=" + res.detail);
                    } finally {
                        srv.close();
                        th.join(2000L);
                    }
                }
            }
        });

        test("stale pushVList task skipped when sessionSeq advances before execution", new TestBody() {
            @Override public void run() throws Exception {
                final CopyOnWriteArrayList<CapturedRequest> requests = new CopyOnWriteArrayList<CapturedRequest>();
                HttpServer server = startServer(requests, 200, "<ok/>");
                try {
                    final SipIntercomBridge bridge = new SipIntercomBridge(new Config(null));
                    setField(bridge, "running", Boolean.TRUE);
                    setField(bridge, "activePlace", "front");
                    setField(bridge, "silentDoorWake", Boolean.FALSE);
                    setField(bridge, "sessionSeq", Integer.valueOf(5));
                    setCallState(bridge, "INCOMING_RINGING");
                    setField(bridge, "vListRegistered", Boolean.TRUE);
                    setField(bridge, "vListEndpointUrl", "http://127.0.0.1:" + server.getAddress().getPort() + "/stale");
                    setField(bridge, "vListTargetIp", "127.0.0.1");
                    setField(bridge, "vListTargetPort", Integer.valueOf(56512));
                    ((AtomicLong) getField(bridge, "videoRxPackets")).set(0L);

                    ExecutorService exec = (ExecutorService) getField(bridge, "cmxmmExec");
                    final java.util.concurrent.CountDownLatch gate = new java.util.concurrent.CountDownLatch(1);
                    final java.util.concurrent.CountDownLatch entered = new java.util.concurrent.CountDownLatch(1);
                    exec.execute(new Runnable() {
                        @Override public void run() {
                            entered.countDown();
                            try { gate.await(); } catch (InterruptedException ignored) {}
                        }
                    });
                    entered.await();
                    invoke(bridge, "scheduleVListEnsureCheck",
                            new Class<?>[]{int.class, long.class, long.class},
                            Integer.valueOf(5), Long.valueOf(40L), Long.valueOf(0L));
                    // Wait for the ensure thread to enqueue its task behind the blocked executor task
                    Thread.sleep(150L);
                    synchronized (getField(bridge, "sipLock")) {
                        setField(bridge, "sessionSeq", Integer.valueOf(6));
                    }
                    gate.countDown();
                    Thread.sleep(200L);
                    checkEquals(0, requests.size(), "stale queued pushVList must be skipped after sessionSeq advances");
                } finally {
                    server.stop(0);
                }
            }
        });

        test("hangupCurrentSession returns early during IDLE and silentDoorWake", new TestBody() {
            @Override public void run() throws Exception {
                Log.clear();
                SipIntercomBridge bridge = new SipIntercomBridge(new Config(null));
                setCallState(bridge, "IDLE");
                setField(bridge, "sessionSeq", Integer.valueOf(3));
                invoke(bridge, "hangupCurrentSession", new Class<?>[0]);
                checkEquals(Integer.valueOf(3), getField(bridge, "sessionSeq"), "IDLE hangup must not mutate sessionSeq");
                checkEquals("", bridge.getLastEmittedCallState(), "IDLE hangup must not emit call_state");

                setCallState(bridge, "ACTIVE");
                setField(bridge, "silentDoorWake", Boolean.TRUE);
                invoke(bridge, "hangupCurrentSession", new Class<?>[0]);
                checkEquals(Integer.valueOf(3), getField(bridge, "sessionSeq"), "silentDoorWake hangup must return early");
                checkEquals("", bridge.getLastEmittedCallState(), "silentDoorWake hangup must not emit call_state");
            }
        });

        test("sanitizeSoapErrorText strips C1 controls and preserves surrogate pairs", new TestBody() {
            @Override public void run() throws Exception {
                checkEquals("ab", SipIntercomBridge.sanitizeSoapErrorText("a\u0085\u009Bb", 20),
                        "C1 controls must be stripped");
                String emoji = "abcd\uD83D\uDE00efg";
                // maxLen=8 -> cut=5 would slice right between high surrogate at index 4 and low surrogate at index 5
                String trunc = SipIntercomBridge.sanitizeSoapErrorText(emoji, 8);
                checkEquals("abcd...", trunc, "must not split UTF-16 surrogate pair");
            }
        });

        test("sendLobbyDoorOpenSoapOnceDetailed rejects mismatched host and userInfo before connect", new TestBody() {
            @Override public void run() throws Exception {
                final CopyOnWriteArrayList<CapturedRequest> requests = new CopyOnWriteArrayList<CapturedRequest>();
                HttpServer server = startServer(requests, 200, "<ok/>");
                try {
                    int port = server.getAddress().getPort();
                    SipIntercomBridge.DoorOpenSoapResult mismatch =
                            SipIntercomBridge.sendLobbyDoorOpenSoapOnceDetailed(
                                    "http://127.0.0.1:" + port + "/", "10.1.1.17", 15);
                    check(!mismatch.success && mismatch.failureReason.contains("비암호화 HTTP"),
                            "non-loopback cleartext HTTP must fail before connect: " + mismatch.failureReason);
                    SipIntercomBridge.DoorOpenSoapResult extHttp =
                            SipIntercomBridge.sendLobbyDoorOpenSoapOnceDetailed(
                                    "http://192.168.1.10:29752/", "192.168.1.10", 15);
                    check(!extHttp.success && extHttp.failureReason.contains("비암호화 HTTP"),
                            "external cleartext HTTP must fail before connect: " + extHttp.failureReason);
                    SipIntercomBridge.DoorOpenSoapResult lobbyHttp =
                            SipIntercomBridge.sendLobbyDoorOpenSoapOnceDetailed(
                                    "http://10.1.1.27:29752/", "10.1.1.27", 15);
                    check(!lobbyHttp.success && lobbyHttp.failureReason.contains("비암호화 HTTP"),
                            "lobby cleartext HTTP must fail before connect: " + lobbyHttp.failureReason);
                    SipIntercomBridge.DoorOpenSoapResult httpsMismatch =
                            SipIntercomBridge.sendLobbyDoorOpenSoapOnceDetailed(
                                    "https://127.0.0.1:" + port + "/", "10.1.1.17", 15);
                    check(!httpsMismatch.success && httpsMismatch.failureReason.contains("요청 호스트 불일치 거부"),
                            "https host mismatch must fail before connect: " + httpsMismatch.failureReason);
                    SipIntercomBridge.DoorOpenSoapResult httpsUserInfo =
                            SipIntercomBridge.sendLobbyDoorOpenSoapOnceDetailed(
                                    "https://user@10.1.1.17:29752/", "10.1.1.17", 15);
                    check(!httpsUserInfo.success && httpsUserInfo.failureReason.contains("요청 호스트 불일치 거부"),
                            "https userInfo must fail before connect: " + httpsUserInfo.failureReason);
                    SipIntercomBridge.DoorOpenSoapResult httpLocalhost =
                            SipIntercomBridge.sendLobbyDoorOpenSoapOnceDetailed(
                                    "http://localhost:" + port + "/", "127.0.0.1", 15);
                    check(!httpLocalhost.success && httpLocalhost.failureReason.contains("비암호화 HTTP"),
                            "http localhost must fail before connect: " + httpLocalhost.failureReason);
                    SipIntercomBridge.DoorOpenSoapResult userInfo =
                            SipIntercomBridge.sendLobbyDoorOpenSoapOnceDetailed(
                                    "http://user@127.0.0.1:" + port + "/", "127.0.0.1", 15);
                    check(!userInfo.success, "userInfo URL must fail before connect");
                    checkEquals(0, requests.size(), "rejected URLs must never hit server");
                } finally {
                    server.stop(0);
                }
            }
        });

        test("sendLobbyDoorOpenSoapOnceDetailed enforces 16KB cap and HTTP 200 XML validation", new TestBody() {
            @Override public void run() throws Exception {
                StringBuilder big = new StringBuilder("<ok>");
                for (int i = 0; i < 17000; i++) big.append('x');
                big.append("</ok>");
                final CopyOnWriteArrayList<CapturedRequest> requests = new CopyOnWriteArrayList<CapturedRequest>();
                HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
                server.createContext("/big", new FixedHandler(requests, 200, big.toString()));
                server.createContext("/badxml", new FixedHandler(requests, 200, "<ok>broken"));
                server.start();
                try {
                    String root = "http://127.0.0.1:" + server.getAddress().getPort();
                    SipIntercomBridge.DoorOpenSoapResult overCap =
                            SipIntercomBridge.sendLobbyDoorOpenSoapOnceDetailed(root + "/big", "127.0.0.1", 15);
                    check(!overCap.success && overCap.failureReason.contains("응답 크기 초과"),
                            "oversized response must fail: " + overCap.failureReason);
                    SipIntercomBridge.DoorOpenSoapResult badXml =
                            SipIntercomBridge.sendLobbyDoorOpenSoapOnceDetailed(root + "/badxml", "127.0.0.1", 15);
                    check(!badXml.success && badXml.failureReason.contains("잘못된 SOAP XML"),
                            "malformed HTTP 200 XML must fail: " + badXml.failureReason);
                } finally {
                    server.stop(0);
                }
            }
        });

        test("R2 edge cases: capSoapErrorReason, maxLen<=3 surrogate, SDP disabled/IP6/port, Transfer-Encoding gzip, trailing Content-Length, sendWsBinary null wsOut", new TestBody() {
            @Override public void run() throws Exception {
                checkEquals("", SipIntercomBridge.capSoapErrorReason("err", -1), "negative maxLen returns empty");
                checkEquals("", SipIntercomBridge.sanitizeSoapErrorText("\uD83D\uDE00", 1),
                        "maxLen=1 must not emit orphan high surrogate");
                checkEquals("a", SipIntercomBridge.sanitizeSoapErrorText("a\uD83D\uDE00", 2),
                        "maxLen=2 must not emit orphan high surrogate");
                checkEquals("ab", SipIntercomBridge.sanitizeSoapErrorText("ab\uD83D\uDE00", 3),
                        "maxLen=3 must not emit orphan high surrogate");

                SipIntercomBridge bridge = new SipIntercomBridge(new Config(null));
                InetAddress audioIp = InetAddress.getByName("10.1.1.17");
                setField(bridge, "remoteMediaIp", null);
                synchronized (getField(bridge, "sipLock")) {
                    invoke(bridge, "parseRemoteSdpLocked", new Class<?>[]{String.class},
                            "v=0\r\nm=audio 4000 RTP/AVP 0\r\nc=IN IP4 10.1.1.17\r\n"
                                    + "m=video 0 RTP/AVP 96\r\nc=IN IP4 0.0.0.0\r\n");
                }
                checkEquals(audioIp, getField(bridge, "remoteMediaIp"),
                        "disabled m=video 0 must not wipe audio remoteMediaIp");

                synchronized (getField(bridge, "sipLock")) {
                    invoke(bridge, "parseRemoteSdpLocked", new Class<?>[]{String.class},
                            "v=0\r\nm=audio 4000 RTP/AVP 0\r\nc=IN IP6 ::1\r\n");
                }
                check(getField(bridge, "remoteMediaIp") == null,
                        "c=IN IP6 must fail closed and clear remoteMediaIp");

                synchronized (getField(bridge, "sipLock")) {
                    invoke(bridge, "parseRemoteSdpLocked", new Class<?>[]{String.class},
                            "v=0\r\nm=audio 70000 RTP/AVP 0\r\n");
                }
                checkEquals(Integer.valueOf(0), getField(bridge, "remoteAudioPort"),
                        "port 70000 must be rejected and clamped to 0");

                // Transfer-Encoding: gzip must be rejected
                final ServerSocket teSrv = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"));
                Thread teThread = new Thread(new Runnable() {
                    @Override public void run() {
                        try {
                            Socket s = teSrv.accept();
                            s.setSoTimeout(500);
                            try { s.getInputStream().read(new byte[4096]); } catch (Exception ignored) {}
                            OutputStream os = s.getOutputStream();
                            os.write("HTTP/1.1 200 OK\r\nTransfer-Encoding: gzip\r\nContent-Length: 5\r\n\r\n<ok/>".getBytes(StandardCharsets.UTF_8));
                            os.flush();
                            try { s.shutdownOutput(); } catch (Exception ignored) {}
                            s.close();
                        } catch (Exception ignored) {}
                    }
                });
                teThread.setDaemon(true);
                teThread.start();
                try {
                    SipIntercomBridge.VListCallResult teRes = bridge.callCmxmmVListDetailed(
                            true, "http://127.0.0.1:" + teSrv.getLocalPort() + "/", "10.1.1.25", 56512);
                    check(!teRes.success && teRes.detail.contains("invalid response framing"),
                            "Transfer-Encoding: gzip must be rejected: " + teRes.detail);
                } finally {
                    teSrv.close();
                    teThread.join(2000L);
                }

                // Trailing junk after Content-Length must NOT break XML parsing
                final ServerSocket trSrv = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"));
                Thread trThread = new Thread(new Runnable() {
                    @Override public void run() {
                        try {
                            Socket s = trSrv.accept();
                            s.setSoTimeout(500);
                            try { s.getInputStream().read(new byte[4096]); } catch (Exception ignored) {}
                            OutputStream os = s.getOutputStream();
                            os.write("HTTP/1.1 200 OK\r\nContent-Length: 5\r\n\r\n<ok/>TRAILING_GARBAGE".getBytes(StandardCharsets.UTF_8));
                            os.flush();
                            try { s.shutdownOutput(); } catch (Exception ignored) {}
                            s.close();
                        } catch (Exception ignored) {}
                    }
                });
                trThread.setDaemon(true);
                trThread.start();
                try {
                    SipIntercomBridge.VListCallResult trRes = bridge.callCmxmmVListDetailed(
                            true, "http://127.0.0.1:" + trSrv.getLocalPort() + "/", "10.1.1.25", 56512);
                    check(trRes.success && trRes.httpCode == 200,
                            "exact Content-Length slice must succeed ignoring trailing bytes: " + trRes.detail);
                } finally {
                    trSrv.close();
                    trThread.join(2000L);
                }

                // sendWsBinary drop counting when wsOut == null while wsConnected == true
                setField(bridge, "wsConnected", Boolean.TRUE);
                setField(bridge, "wsOut", null);
                ((AtomicLong) getField(bridge, "wsDroppedPackets")).set(0L);
                Object sent = invoke(bridge, "sendWsBinary",
                        new Class<?>[]{byte.class, byte[].class, int.class, int.class, byte[].class},
                        Byte.valueOf((byte) 0x01), new byte[]{1, 2, 3}, Integer.valueOf(0), Integer.valueOf(3), null);
                checkEquals(Boolean.FALSE, sent, "sendWsBinary returns false when wsOut is null");
                checkEquals(1L, ((AtomicLong) getField(bridge, "wsDroppedPackets")).get(),
                        "wsDroppedPackets increments exactly once when wsOut is null");
            }
        });

        test("R3: CallStateEmit monotonic ordering, IDLE snapshot hasVideo=false, WS length encoding, WS frame/fragment validation, ping owner isolation, SDP per-section IP", new TestBody() {
            @Override public void run() throws Exception {
                // 1) Monotonic stateEmitSeq: older seq dropped after newer seq sent
                SipIntercomBridge bridge = new SipIntercomBridge(new Config(null));
                Class<?> emitCls = Class.forName("com.sobamemil.wallpad.SipIntercomBridge$CallStateEmit");
                java.lang.reflect.Constructor<?> ctor = emitCls.getDeclaredConstructor(
                        long.class, String.class, String.class, String.class, boolean.class, String.class);
                ctor.setAccessible(true);
                Method emitM = SipIntercomBridge.class.getDeclaredMethod("emitCallState", emitCls);
                emitM.setAccessible(true);
                Object newer = ctor.newInstance(Long.valueOf(5L), "active", "lobby", "801", Boolean.TRUE, "");
                Object older = ctor.newInstance(Long.valueOf(3L), "idle", "front", "201", Boolean.FALSE, "stale");
                emitM.invoke(bridge, newer);
                checkEquals("active", bridge.getLastEmittedCallState(), "newer seq applied");
                emitM.invoke(bridge, older);
                checkEquals("active", bridge.getLastEmittedCallState(), "older seq must be dropped");

                // 2) emitCurrentStateSnapshot() emits hasVideo: false in IDLE
                ByteArrayOutputStream snapOut = new ByteArrayOutputStream();
                setField(bridge, "stateEmitSeq", Long.valueOf(10L));
                setField(bridge, "wsOut", snapOut);
                setField(bridge, "wsConnected", Boolean.TRUE);
                setCallState(bridge, "IDLE");
                invoke(bridge, "emitCurrentStateSnapshot", new Class<?>[0]);
                byte[] snapFrame = snapOut.toByteArray();
                int snapLen = snapFrame[1] & 0x7F;
                byte[] snapMask = new byte[]{snapFrame[2], snapFrame[3], snapFrame[4], snapFrame[5]};
                byte[] snapPayload = new byte[snapLen];
                for (int i = 0; i < snapLen; i++) snapPayload[i] = (byte) (snapFrame[6 + i] ^ snapMask[i & 3]);
                String snapJson = new String(snapPayload, StandardCharsets.UTF_8);
                check(snapJson.contains("\"state\":\"idle\"") && snapJson.contains("\"hasVideo\":false"),
                        "IDLE snapshot must carry hasVideo:false, got " + snapJson);

                // 3) sendWsRawFrame encoding for <126, 126..65535, and >65535 (64-bit extended length)
                for (int len : new int[]{10, 300, 70000}) {
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    setField(bridge, "wsOut", out);
                    byte[] data = new byte[len];
                    data[0] = 0x5A;
                    data[len - 1] = 0x3C;
                    invoke(bridge, "sendWsRawFrame",
                            new Class<?>[]{int.class, byte[].class, int.class, int.class, byte[].class},
                            Integer.valueOf(0x2), data, Integer.valueOf(0), Integer.valueOf(len), null);
                    byte[] f = out.toByteArray();
                    checkEquals(0x82, f[0] & 0xFF, "opcode for len=" + len);
                    int b1Len = f[1] & 0x7F;
                    int hdrLen;
                    long decodedLen;
                    if (len < 126) {
                        checkEquals(len, b1Len, "7-bit len");
                        hdrLen = 2;
                        decodedLen = b1Len;
                    } else if (len <= 65535) {
                        checkEquals(126, b1Len, "16-bit len marker");
                        decodedLen = ((f[2] & 0xFF) << 8) | (f[3] & 0xFF);
                        hdrLen = 4;
                    } else {
                        checkEquals(127, b1Len, "64-bit len marker");
                        decodedLen = 0L;
                        for (int i = 0; i < 8; i++) decodedLen = (decodedLen << 8) | (f[2 + i] & 0xFF);
                        hdrLen = 10;
                    }
                    checkEquals(Long.valueOf(len), Long.valueOf(decodedLen), "decoded length matches for " + len);
                    byte[] m = new byte[]{f[hdrLen], f[hdrLen + 1], f[hdrLen + 2], f[hdrLen + 3]};
                    checkEquals(0x5A, (f[hdrLen + 4] ^ m[0]) & 0xFF, "first payload byte for len=" + len);
                    checkEquals(0x3C, (f[hdrLen + 4 + len - 1] ^ m[(len - 1) & 3]) & 0xFF, "last payload byte for len=" + len);
                }

                // 4) WS frame reader rejects >125-byte and non-FIN control frames (with full payload bytes)
                boolean threwBigCtrl = false;
                try {
                    byte[] bad = new byte[4 + 126];
                    bad[0] = (byte) 0x89;
                    bad[1] = 126;
                    bad[2] = 0;
                    bad[3] = (byte) 126;
                    SipIntercomBridge.readWsFrame(new java.io.DataInputStream(new java.io.ByteArrayInputStream(bad)));
                } catch (java.io.IOException expected) {
                    threwBigCtrl = !(expected instanceof java.io.EOFException)
                            && expected.getMessage() != null
                            && expected.getMessage().contains("Invalid WS control frame");
                }
                check(threwBigCtrl, ">125-byte control frame must throw Invalid WS control frame (not EOF)");

                boolean threwFragCtrl = false;
                try {
                    byte[] bad = new byte[]{0x09, 0x00};
                    SipIntercomBridge.readWsFrame(new java.io.DataInputStream(new java.io.ByteArrayInputStream(bad)));
                } catch (java.io.IOException expected) {
                    threwFragCtrl = !(expected instanceof java.io.EOFException)
                            && expected.getMessage() != null
                            && expected.getMessage().contains("Invalid WS control frame");
                }
                check(threwFragCtrl, "non-FIN control frame must throw Invalid WS control frame");

                // 4b) Positive arms for readWsFrame (unmasked + masked)
                byte[] unmasked = new byte[]{(byte) 0x81, 0x02, 'h', 'i'};
                SipIntercomBridge.WsFrame uf = SipIntercomBridge.readWsFrame(
                        new java.io.DataInputStream(new java.io.ByteArrayInputStream(unmasked)));
                check(uf.fin && uf.opcode == 0x1 && "hi".equals(new String(uf.payload, StandardCharsets.UTF_8)),
                        "unmasked WS text frame decode failed");

                byte[] mKey = new byte[]{0x11, 0x22, 0x33, 0x44};
                byte[] rawMsg = "ok!".getBytes(StandardCharsets.UTF_8);
                byte[] masked = new byte[]{
                        (byte) 0x82, (byte) (0x80 | rawMsg.length),
                        mKey[0], mKey[1], mKey[2], mKey[3],
                        (byte) (rawMsg[0] ^ mKey[0]),
                        (byte) (rawMsg[1] ^ mKey[1]),
                        (byte) (rawMsg[2] ^ mKey[2])
                };
                SipIntercomBridge.WsFrame mf = SipIntercomBridge.readWsFrame(
                        new java.io.DataInputStream(new java.io.ByteArrayInputStream(masked)));
                check(mf.fin && mf.opcode == 0x2 && "ok!".equals(new String(mf.payload, StandardCharsets.UTF_8)),
                        "masked WS binary frame decode failed");

                // 5) Fragment validation: positive reassembly + negative orphan/interleaved/>1 MiB
                ByteArrayOutputStream fragBuf = new ByteArrayOutputStream();
                int stOk = SipIntercomBridge.assembleWsFragment(
                        new SipIntercomBridge.WsFrame(false, 0x1, "hel".getBytes(StandardCharsets.UTF_8)), fragBuf, -1);
                checkEquals(0x1, stOk, "fragment start opcode recorded");
                int stDone = SipIntercomBridge.assembleWsFragment(
                        new SipIntercomBridge.WsFrame(true, 0x0, "lo".getBytes(StandardCharsets.UTF_8)), fragBuf, stOk);
                checkEquals(-2, stDone, "final fragment signals complete (-2)");
                checkEquals("hello", new String(fragBuf.toByteArray(), StandardCharsets.UTF_8), "reassembled payload");

                boolean threwOrphan = false;
                try {
                    SipIntercomBridge.assembleWsFragment(new SipIntercomBridge.WsFrame(true, 0x0, new byte[]{1}), fragBuf, -1);
                } catch (java.io.IOException expected) {
                    threwOrphan = true;
                }
                check(threwOrphan, "orphan continuation must be rejected");

                boolean threwInterleaved = false;
                try {
                    SipIntercomBridge.assembleWsFragment(new SipIntercomBridge.WsFrame(true, 0x1, new byte[]{1}), fragBuf, 0x2);
                } catch (java.io.IOException expected) {
                    threwInterleaved = true;
                }
                check(threwInterleaved, "interleaved data frame must be rejected");

                boolean threwOversize = false;
                try {
                    fragBuf.reset();
                    byte[] half = new byte[600000];
                    int st = SipIntercomBridge.assembleWsFragment(new SipIntercomBridge.WsFrame(false, 0x2, half), fragBuf, -1);
                    SipIntercomBridge.assembleWsFragment(new SipIntercomBridge.WsFrame(true, 0x0, half), fragBuf, st);
                } catch (java.io.IOException expected) {
                    threwOversize = true;
                }
                check(threwOversize, ">1 MiB fragmented message must be rejected");

                // 6) sendWsRawFrameForSocket owner isolation does not touch wsConnected when owner != wsSocket
                Socket oldSock = new Socket();
                Socket newSock = new Socket();
                setField(bridge, "wsSocket", newSock);
                setField(bridge, "wsConnected", Boolean.TRUE);
                setField(bridge, "wsOut", new ByteArrayOutputStream());
                Object oldRes = invoke(bridge, "sendWsRawFrameForSocket",
                        new Class<?>[]{Socket.class, int.class, byte[].class, int.class, int.class, byte[].class, boolean.class, byte.class},
                        oldSock, Integer.valueOf(0x9), new byte[0], Integer.valueOf(0), Integer.valueOf(0), null, Boolean.FALSE, Byte.valueOf((byte) 0));
                checkEquals(Boolean.FALSE, oldRes, "stale owner ping must return false without writing");
                checkEquals(Boolean.TRUE, getField(bridge, "wsConnected"), "new wsSocket must remain connected");
                oldSock.close();
                newSock.close();

                // 7) Per-section SDP c= keeps remoteMediaIp for m=audio when enabled m=video has 0.0.0.0,
                //    and fails closed on non-IN c=ATM line
                InetAddress audioIp = InetAddress.getByName("10.1.1.17");
                synchronized (getField(bridge, "sipLock")) {
                    invoke(bridge, "parseRemoteSdpLocked", new Class<?>[]{String.class},
                            "v=0\r\nm=audio 4000 RTP/AVP 0\r\nc=IN IP4 10.1.1.17\r\n"
                                    + "m=video 5000 RTP/AVP 96\r\nc=IN IP4 0.0.0.0\r\n");
                }
                checkEquals(audioIp, getField(bridge, "remoteMediaIp"),
                        "enabled m=video c=IN IP4 0.0.0.0 must not wipe audio remoteMediaIp");
                check(getField(bridge, "remoteVideoIp") == null,
                        "m=video c=IN IP4 0.0.0.0 must clear remoteVideoIp");
                checkEquals(Boolean.TRUE, getField(bridge, "remoteVideoIpExplicit"),
                        "m=video c=IN IP4 0.0.0.0 must mark remoteVideoIpExplicit=true");

                // Verify runRtpRxLoop (isVideo=true) does NOT fall back to audioIp (10.1.1.17)
                setField(bridge, "running", Boolean.TRUE);
                setCallState(bridge, "ACTIVE");
                setField(bridge, "activePlace", "front");
                setField(bridge, "activeLobbyRemoteAddr", null);
                setField(bridge, "eth0Addr", InetAddress.getByName("10.1.1.25"));
                setField(bridge, "wsConnected", Boolean.FALSE);
                ((AtomicLong) getField(bridge, "videoRxPackets")).set(0L);
                int vidSeq = ((Integer) getField(bridge, "sessionSeq")).intValue();
                final AtomicInteger pktIdx = new AtomicInteger(0);
                final byte[] validRtp = new byte[]{(byte) 0x80, 0x60, 0x00, 0x01,
                        0x00, 0x00, 0x00, 0x14, 0x11, 0x22, 0x33, 0x44, 0x67, 0x42};
                DatagramSocket rejectFallbackSock = new DatagramSocket((java.net.SocketAddress) null) {
                    @Override public synchronized void receive(DatagramPacket p) throws IOException {
                        if (pktIdx.getAndIncrement() == 0) {
                            System.arraycopy(validRtp, 0, p.getData(), 0, validRtp.length);
                            p.setLength(validRtp.length);
                            p.setAddress(audioIp);
                            p.setPort(40000);
                        } else {
                            try { setCallState(bridge, "IDLE"); } catch (Exception ignored) {}
                            throw new java.net.SocketTimeoutException("done");
                        }
                    }
                };
                Thread vThread = startRtpThread(bridge, rejectFallbackSock, true, vidSeq);
                vThread.join(2000L);
                rejectFallbackSock.close();
                checkEquals(0L, ((AtomicLong) getField(bridge, "videoRxPackets")).get(),
                        "video RTP must NOT fall back to audio remoteMediaIp when remoteVideoIpExplicit=true");

                // Re-INVITE with m=video 0 clears pre-populated remoteVideoIp and sets remoteVideoIpExplicit=true
                setField(bridge, "remoteVideoIp", audioIp);
                setField(bridge, "remoteVideoIpExplicit", Boolean.FALSE);
                synchronized (getField(bridge, "sipLock")) {
                    invoke(bridge, "parseRemoteSdpLocked", new Class<?>[]{String.class},
                            "v=0\r\nm=audio 4000 RTP/AVP 0\r\nc=IN IP4 10.1.1.17\r\nm=video 0 RTP/AVP 96\r\n");
                }
                check(getField(bridge, "remoteVideoIp") == null,
                        "re-INVITE m=video 0 must clear remoteVideoIp");
                checkEquals(Boolean.TRUE, getField(bridge, "remoteVideoIpExplicit"),
                        "re-INVITE m=video 0 must mark remoteVideoIpExplicit=true");

                // Bare LF in HTTP header block must fail closed (-2 invalid response framing)
                final ServerSocket bareLfSrv = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"));
                Thread bareLfTh = new Thread(new Runnable() {
                    @Override public void run() {
                        try {
                            Socket s = bareLfSrv.accept();
                            s.setSoTimeout(500);
                            try { s.getInputStream().read(new byte[4096]); } catch (Exception ignored) {}
                            OutputStream os = s.getOutputStream();
                            os.write("HTTP/1.1 200 OK\nTransfer-Encoding: chunked\r\n\r\n<ok/>".getBytes(StandardCharsets.UTF_8));
                            os.flush();
                            try { s.shutdownOutput(); } catch (Exception ignored) {}
                            s.close();
                        } catch (Exception ignored) {}
                    }
                });
                bareLfTh.setDaemon(true);
                bareLfTh.start();
                try {
                    SipIntercomBridge.VListCallResult bareLfRes = bridge.callCmxmmVListDetailed(
                            true, "http://127.0.0.1:" + bareLfSrv.getLocalPort() + "/", "10.1.1.25", 56512);
                    check(!bareLfRes.success && bareLfRes.detail.contains("invalid response framing"),
                            "bare LF header must fail closed: " + bareLfRes.detail);
                } finally {
                    bareLfSrv.close();
                    bareLfTh.join(2000L);
                }

                // sendWsRawFrameForSocket closes dead socket on write failure so reader unblocks immediately
                final AtomicBoolean deadClosed = new AtomicBoolean(false);
                Socket deadSock = new Socket() {
                    @Override public void close() throws IOException {
                        deadClosed.set(true);
                        super.close();
                    }
                };
                OutputStream throwingOut = new OutputStream() {
                    @Override public void write(int b) throws IOException {
                        throw new IOException("broken pipe");
                    }
                };
                setField(bridge, "wsSocket", deadSock);
                setField(bridge, "wsOut", throwingOut);
                setField(bridge, "wsConnected", Boolean.TRUE);
                boolean writeThrew = false;
                try {
                    invoke(bridge, "sendWsRawFrameForSocket",
                            new Class<?>[]{Socket.class, int.class, byte[].class, int.class, int.class, byte[].class, boolean.class, byte.class},
                            deadSock, Integer.valueOf(0x1), new byte[]{1, 2}, Integer.valueOf(0), Integer.valueOf(2), null, Boolean.FALSE, Byte.valueOf((byte) 0));
                } catch (IOException expected) {
                    writeThrew = true;
                }
                check(writeThrew, "write failure should propagate");
                check(deadClosed.get(), "dead socket must be closed immediately on write failure");
                check(getField(bridge, "wsSocket") == null && getField(bridge, "wsOut") == null,
                        "wsSocket/wsOut must be cleared on write failure");
                checkEquals(Boolean.FALSE, getField(bridge, "wsConnected"), "wsConnected must be false on write failure");

                synchronized (getField(bridge, "sipLock")) {
                    invoke(bridge, "parseRemoteSdpLocked", new Class<?>[]{String.class},
                            "v=0\r\nm=audio 4000 RTP/AVP 0\r\nc=ATM NSAP 12345\r\n");
                }
                check(getField(bridge, "remoteMediaIp") == null,
                        "non-IN c=ATM line must fail closed and clear remoteMediaIp");
            }
        });

        test("unregisterVListIfNeededLocked does not throw after cmxmmExec shutdown", new TestBody() {
            @Override public void run() throws Exception {
                SipIntercomBridge bridge = new SipIntercomBridge(new Config(null));
                ExecutorService exec = (ExecutorService) getField(bridge, "cmxmmExec");
                exec.shutdown();
                setField(bridge, "vListRegistered", Boolean.TRUE);
                setField(bridge, "vListTargetIp", "10.1.1.25");
                setField(bridge, "vListTargetPort", Integer.valueOf(56512));
                setField(bridge, "vListEndpointUrl", "http://127.0.0.1:29720/");
                invoke(bridge, "unregisterVListIfNeededLocked", new Class<?>[0]);
                checkEquals(Boolean.FALSE, getField(bridge, "vListRegistered"),
                        "vListRegistered must still be cleared after executor shutdown");
            }
        });

        test("incoming lobby INVITE falls back to remoteVideoIp when audio is disabled or proxied", new TestBody() {
            @Override public void run() throws Exception {
                String[] sdpBodies = {
                        "v=0\r\no=- 1 1 IN IP4 10.0.0.2\r\ns=Lobby\r\nt=0 0\r\n"
                                + "m=audio 0 RTP/AVP 0\r\nc=IN IP4 10.0.0.2\r\n"
                                + "m=video 5000 RTP/AVP 96\r\nc=IN IP4 10.1.1.17\r\n",
                        "v=0\r\no=- 1 1 IN IP4 10.0.0.2\r\ns=Lobby\r\nt=0 0\r\n"
                                + "m=audio 4000 RTP/AVP 0\r\nc=IN IP4 10.0.0.2\r\n"
                                + "m=video 5000 RTP/AVP 96\r\nc=IN IP4 10.1.1.17\r\n"
                };
                for (int i = 0; i < sdpBodies.length; i++) {
                    String sdp = sdpBodies[i];
                    SipIntercomBridge bridge = new SipIntercomBridge(new Config(null));
                    setField(bridge, "eth0Ip", "10.0.0.5");
                    setField(bridge, "eth0Addr", InetAddress.getByName("10.0.0.5"));
                    String invite = "INVITE sip:501@10.0.0.5 SIP/2.0\r\n"
                            + "Via: SIP/2.0/UDP 10.0.0.2:5060;branch=z9hG4bKvidfb" + i + "\r\n"
                            + "From: <sip:801@10.0.0.2>;tag=ltag" + i + "\r\n"
                            + "To: <sip:501@10.0.0.5>\r\n"
                            + "Call-ID: cid-vidfb-" + i + "\r\n"
                            + "CSeq: 1 INVITE\r\n"
                            + "Contact: <sip:801@10.0.0.2:5060>\r\n"
                            + "Content-Type: application/sdp\r\n"
                            + "Content-Length: " + sdp.getBytes(StandardCharsets.UTF_8).length + "\r\n\r\n"
                            + sdp;
                    invoke(bridge, "handleSipMessage", new Class<?>[]{String.class}, invite);
                    checkEquals("lobby", getField(bridge, "activePlace"), "fallback case " + i + " place");
                    checkEquals("10.1.1.17",
                            bridge.getLobbyIpForOpen(true, 0L, SipIntercomBridge.LOBBY_RECENT_IP_MAX_AGE_MS),
                            "fallback case " + i + " must capture remoteVideoIp 10.1.1.17");
                }
            }
        });

        test("connectAndServeWs handshake validation, initial snapshot, TLS fail-closed, and closeWsSocket non-deadlock", new TestBody() {
            @Override public void run() throws Exception {
                // (a) Valid HTTP 101 Switching Protocols + valid Sec-WebSocket-Accept emits initial call_state snapshot and exits on server close
                final java.util.concurrent.atomic.AtomicReference<String> receivedSnapshot =
                        new java.util.concurrent.atomic.AtomicReference<String>("");
                final java.util.concurrent.atomic.AtomicReference<String> receivedAuth =
                        new java.util.concurrent.atomic.AtomicReference<String>("");
                final ServerSocket okSrv = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"));
                Thread okTh = new Thread(new Runnable() {
                    @Override public void run() {
                        try {
                            Socket s = okSrv.accept();
                            s.setSoTimeout(3000);
                            java.io.DataInputStream dis = new java.io.DataInputStream(s.getInputStream());
                            StringBuilder hdr = new StringBuilder();
                            while (true) {
                                String line = readLineIso(dis);
                                if (line == null || line.isEmpty()) break;
                                hdr.append(line).append("\r\n");
                            }
                            String secKey = extractHeaderValue(hdr.toString(), "sec-websocket-key");
                            receivedAuth.set(extractHeaderValue(hdr.toString(), "authorization"));
                            String accept = (String) invokeStatic(SipIntercomBridge.class,
                                    "computeWsAccept", new Class<?>[]{String.class}, secKey);
                            OutputStream os = s.getOutputStream();
                            String resp = "HTTP/1.1 101 Switching Protocols\r\n"
                                    + "Upgrade: websocket\r\n"
                                    + "Connection: Upgrade\r\n"
                                    + "Sec-WebSocket-Accept: " + accept + "\r\n\r\n";
                            os.write(resp.getBytes(StandardCharsets.UTF_8));
                            os.flush();
                            SipIntercomBridge.WsFrame snapFrame = SipIntercomBridge.readWsFrame(dis);
                            if (snapFrame.opcode == 0x1) {
                                receivedSnapshot.set(new String(snapFrame.payload, StandardCharsets.UTF_8));
                            }
                            s.close();
                        } catch (Exception ignored) {}
                    }
                });
                okTh.setDaemon(true);
                okTh.start();
                try {
                    Config cfg = new Config(null);
                    cfg.haUrl = "http://127.0.0.1:" + okSrv.getLocalPort();
                    cfg.haToken = "test-tok-1";
                    SipIntercomBridge bridge = new SipIntercomBridge(cfg);
                    setField(bridge, "running", Boolean.TRUE);
                    boolean exitedOnEof = false;
                    try {
                        invoke(bridge, "connectAndServeWs", new Class<?>[0]);
                    } catch (Exception e) {
                        exitedOnEof = e.getMessage() != null && e.getMessage().contains("EOF");
                    }
                    okTh.join(3000L);
                    check(exitedOnEof, "connectAndServeWs must exit cleanly when server closes (EOF)");
                    checkEquals("Bearer test-tok-1", receivedAuth.get(), "WS Authorization header sent");
                    String snapJson = receivedSnapshot.get();
                    org.json.JSONObject obj = new org.json.JSONObject(snapJson);
                    checkEquals("call_state", obj.optString("type"), "initial snapshot type");
                    checkEquals("idle", obj.optString("state"), "initial snapshot state");
                    checkEquals(Boolean.FALSE, Boolean.valueOf(obj.optBoolean("hasVideo", true)), "initial snapshot hasVideo");
                    Socket afterSock = (Socket) getField(bridge, "wsSocket");
                    check(afterSock != null && afterSock.isClosed(), "connectAndServeWs finally must close socket on exit");
                } finally {
                    okSrv.close();
                }

                // (b) EOF before blank terminating header line throws IOException ("EOF before end of headers")
                assertWsHandshakeIoError(
                        "HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\n",
                        false,
                        "EOF before end of headers",
                        "truncated headers");

                // (c) More than 64 response headers throws IOException ("too many headers")
                StringBuilder tooMany = new StringBuilder("HTTP/1.1 101 Switching Protocols\r\n");
                for (int i = 0; i < 65; i++) {
                    tooMany.append("X-Pad-").append(i).append(": val\r\n");
                }
                tooMany.append("\r\n");
                assertWsHandshakeIoError(tooMany.toString(), false, "too many headers", "65 headers");

                // (d) Bad Sec-WebSocket-Accept throws IOException and leaves wsConnected == false
                assertWsHandshakeIoError(
                        "HTTP/1.1 101 Switching Protocols\r\n"
                                + "Upgrade: websocket\r\n"
                                + "Connection: Upgrade\r\n"
                                + "Sec-WebSocket-Accept: wrong-accept-value\r\n\r\n",
                        false,
                        "Sec-WebSocket-Accept",
                        "bad accept");

                // (e) For https://127.0.0.1:<port>, TLS handshake fails closed before sending Authorization or setting wsConnected == true
                final AtomicBoolean sawAuthOverPlain = new AtomicBoolean(false);
                final ServerSocket tlsFailSrv = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"));
                Thread tlsFailTh = new Thread(new Runnable() {
                    @Override public void run() {
                        try {
                            Socket s = tlsFailSrv.accept();
                            s.setSoTimeout(2000);
                            byte[] buf = new byte[1024];
                            int n = s.getInputStream().read(buf);
                            if (n > 0) {
                                String seen = new String(buf, 0, n, StandardCharsets.ISO_8859_1);
                                if (seen.contains("Authorization") || seen.contains("secret-tok")) {
                                    sawAuthOverPlain.set(true);
                                }
                            }
                            s.getOutputStream().write("HTTP/1.1 101 Switching Protocols\r\n\r\n".getBytes(StandardCharsets.UTF_8));
                            s.getOutputStream().flush();
                            s.close();
                        } catch (Exception ignored) {}
                    }
                });
                tlsFailTh.setDaemon(true);
                tlsFailTh.start();
                try {
                    Config cfg = new Config(null);
                    cfg.haUrl = "https://127.0.0.1:" + tlsFailSrv.getLocalPort();
                    cfg.haToken = "secret-tok";
                    SipIntercomBridge bridge = new SipIntercomBridge(cfg);
                    boolean threw = false;
                    try {
                        invoke(bridge, "connectAndServeWs", new Class<?>[0]);
                    } catch (IOException expected) {
                        threw = true;
                    }
                    tlsFailTh.join(3000L);
                    check(threw, "HTTPS against non-TLS loopback must fail closed with IOException");
                    check(!sawAuthOverPlain.get(), "Authorization header must never be sent before TLS succeeds");
                    checkEquals(Boolean.FALSE, getField(bridge, "wsConnected"), "wsConnected must stay false on TLS failure");
                } finally {
                    tlsFailSrv.close();
                }

                // (f) closeWsSocket() closes wsSocket BEFORE acquiring wsWriteLock (no deadlock while another thread holds wsWriteLock)
                final SipIntercomBridge lockBridge = new SipIntercomBridge(new Config(null));
                final Object writeLock = getField(lockBridge, "wsWriteLock");
                final AtomicBoolean socketClosed = new AtomicBoolean(false);
                Socket trackedSock = new Socket() {
                    @Override public void close() throws IOException {
                        socketClosed.set(true);
                        super.close();
                    }
                };
                setField(lockBridge, "wsSocket", trackedSock);
                setField(lockBridge, "wsOut", new ByteArrayOutputStream());
                setField(lockBridge, "wsConnected", Boolean.TRUE);
                final java.util.concurrent.CountDownLatch holdingLock = new java.util.concurrent.CountDownLatch(1);
                final java.util.concurrent.CountDownLatch releaseLock = new java.util.concurrent.CountDownLatch(1);
                Thread holder = new Thread(new Runnable() {
                    @Override public void run() {
                        synchronized (writeLock) {
                            holdingLock.countDown();
                            try {
                                releaseLock.await();
                            } catch (InterruptedException ignored) {}
                        }
                    }
                }, "test-ws-lock-holder");
                holder.setDaemon(true);
                holder.start();
                check(holdingLock.await(2000L, java.util.concurrent.TimeUnit.MILLISECONDS), "holder acquired wsWriteLock");

                Thread closer = new Thread(new Runnable() {
                    @Override public void run() {
                        try {
                            invoke(lockBridge, "closeWsSocket", new Class<?>[0]);
                        } catch (Exception ignored) {}
                    }
                }, "test-ws-closer");
                closer.setDaemon(true);
                closer.start();

                waitUntil(new Check() {
                    @Override public boolean ok() { return socketClosed.get(); }
                }, 2000L);
                checkEquals(Boolean.FALSE, getField(lockBridge, "wsConnected"),
                        "wsConnected must be cleared before acquiring wsWriteLock");
                releaseLock.countDown();
                holder.join(2000L);
                closer.join(2000L);
                check(lockBridge.isBridgeConnected() == false, "bridge disconnected after closeWsSocket");
                check(getField(lockBridge, "wsSocket") == null && getField(lockBridge, "wsOut") == null,
                        "wsSocket/wsOut cleared after lock release");
            }
        });

        System.out.println("Tests run: " + (passed + failed) + ", passed: " + passed + ", failed: " + failed);
        if (failed > 0) System.exit(1);
    }

    private static void assertWsHandshakeIoError(final String rawResponse, final boolean useHttps,
                                                 String expectedMsgPart, String label) throws Exception {
        final ServerSocket srv = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"));
        Thread th = new Thread(new Runnable() {
            @Override public void run() {
                try {
                    Socket s = srv.accept();
                    s.setSoTimeout(2000);
                    java.io.DataInputStream dis = new java.io.DataInputStream(s.getInputStream());
                    while (true) {
                        String line = readLineIso(dis);
                        if (line == null || line.isEmpty()) break;
                    }
                    s.getOutputStream().write(rawResponse.getBytes(StandardCharsets.UTF_8));
                    s.getOutputStream().flush();
                    s.close();
                } catch (Exception ignored) {}
            }
        });
        th.setDaemon(true);
        th.start();
        try {
            Config cfg = new Config(null);
            cfg.haUrl = (useHttps ? "https" : "http") + "://127.0.0.1:" + srv.getLocalPort();
            cfg.haToken = "tok";
            SipIntercomBridge bridge = new SipIntercomBridge(cfg);
            boolean threwIo = false;
            String actualMsg = "";
            try {
                invoke(bridge, "connectAndServeWs", new Class<?>[0]);
            } catch (IOException expected) {
                threwIo = true;
                actualMsg = expected.getMessage() == null ? "" : expected.getMessage();
            }
            th.join(3000L);
            check(threwIo, label + " must throw IOException, got msg=" + actualMsg);
            check(actualMsg.contains(expectedMsgPart),
                    label + " IOException must contain '" + expectedMsgPart + "', got: " + actualMsg);
            checkEquals(Boolean.FALSE, getField(bridge, "wsConnected"),
                    label + " must leave wsConnected == false");
        } finally {
            srv.close();
        }
    }

    private static String readLineIso(InputStream is) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        int cur;
        while ((cur = is.read()) != -1) {
            if (cur == '\n') {
                byte[] b = bos.toByteArray();
                int len = (b.length > 0 && b[b.length - 1] == '\r') ? b.length - 1 : b.length;
                return new String(b, 0, len, StandardCharsets.ISO_8859_1);
            }
            bos.write(cur);
        }
        return bos.size() > 0 ? new String(bos.toByteArray(), StandardCharsets.ISO_8859_1) : null;
    }

    private static String extractHeaderValue(String headers, String lowerName) {
        String prefix = lowerName + ":";
        for (String line : headers.split("\r\n")) {
            if (line.toLowerCase(Locale.US).startsWith(prefix)) {
                return line.substring(prefix.length()).trim();
            }
        }
        return "";
    }

    private static Object invokeStatic(Class<?> cls, String name, Class<?>[] paramTypes, Object... args) throws Exception {
        Method m = cls.getDeclaredMethod(name, paramTypes);
        m.setAccessible(true);
        try {
            return m.invoke(null, args);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause();
            if (cause instanceof Exception) throw (Exception) cause;
            throw e;
        }
    }

    private interface Check {
        boolean ok() throws Exception;
    }

    private static final class FixedHandler implements HttpHandler {
        private final List<CapturedRequest> requests;
        private final int status;
        private final String responseBody;

        FixedHandler(List<CapturedRequest> requests, int status, String responseBody) {
            this.requests = requests;
            this.status = status;
            this.responseBody = responseBody;
        }

        @Override public void handle(HttpExchange ex) throws IOException {
            byte[] body = readAll(ex.getRequestBody());
            Map<String, String> headers = new HashMap<String, String>();
            for (Map.Entry<String, List<String>> entry : ex.getRequestHeaders().entrySet()) {
                headers.put(entry.getKey().toLowerCase(Locale.US),
                        entry.getValue().isEmpty() ? "" : entry.getValue().get(0));
            }
            requests.add(new CapturedRequest(ex.getRequestMethod(), ex.getRequestURI().getPath(),
                    headers, new String(body, StandardCharsets.UTF_8)));
            byte[] resp = responseBody.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "text/xml; charset=utf-8");
            ex.sendResponseHeaders(status, resp.length);
            ex.getResponseBody().write(resp);
            ex.close();
        }
    }

    private static HttpServer startServer(final List<CapturedRequest> requests, final int status,
                                          final String responseBody) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", new FixedHandler(requests, status, responseBody));
        server.setExecutor(null);
        server.start();
        return server;
    }

    private static byte[] readAll(InputStream is) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buf = new byte[1024];
        int n;
        while ((n = is.read(buf)) > 0) baos.write(buf, 0, n);
        is.close();
        return baos.toByteArray();
    }

    private static Thread startRtpThread(final SipIntercomBridge bridge, final DatagramSocket sock,
                                         final boolean isVideo, final int seq) throws Exception {
        final Method m = SipIntercomBridge.class.getDeclaredMethod("runRtpRxLoop",
                DatagramSocket.class, boolean.class, int.class);
        m.setAccessible(true);
        Thread t = new Thread(new Runnable() {
            @Override public void run() {
                try {
                    m.invoke(bridge, sock, Boolean.valueOf(isVideo), Integer.valueOf(seq));
                } catch (InvocationTargetException e) {
                    throw new RuntimeException(e.getCause());
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            }
        }, "test-rtp-" + (isVideo ? "video" : "audio"));
        t.start();
        return t;
    }

    private static void sendRtpPacket(DatagramSocket targetSock, InetAddress dst, byte[] payload) throws Exception {
        DatagramSocket sender = new DatagramSocket();
        try {
            int port = targetSock.getLocalPort();
            sender.send(new DatagramPacket(payload, payload.length, dst, port));
        } finally {
            sender.close();
        }
    }

    private static boolean logContains(String needle) {
        for (String msg : Log.messages()) {
            if (msg.contains(needle)) return true;
        }
        return false;
    }

    private static void waitUntil(Check check, long timeoutMs) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (check.ok()) return;
            Thread.sleep(20L);
        }
        throw new AssertionError("timeout after " + timeoutMs + "ms");
    }

    private static void setCallState(Object bridge, String name) throws Exception {
        Class<?> callStateClass = Class.forName("com.sobamemil.wallpad.SipIntercomBridge$CallState");
        Object value = null;
        for (Object constant : callStateClass.getEnumConstants()) {
            if (((Enum<?>) constant).name().equals(name)) {
                value = constant;
                break;
            }
        }
        check(value != null, "unknown CallState " + name);
        setField(bridge, "callState", value);
    }

    private static Object getField(Object obj, String name) throws Exception {
        Field f = obj.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(obj);
    }

    private static void setField(Object obj, String name, Object value) throws Exception {
        Field f = obj.getClass().getDeclaredField(name);
        f.setAccessible(true);
        f.set(obj, value);
    }

    private static Object invoke(Object obj, String name, Class<?>[] paramTypes, Object... args) throws Exception {
        Method m = obj.getClass().getDeclaredMethod(name, paramTypes);
        m.setAccessible(true);
        try {
            return m.invoke(obj, args);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause();
            if (cause instanceof Exception) throw (Exception) cause;
            throw e;
        }
    }

    private static java.security.cert.X509Certificate generateSelfSignedCert(
            java.io.File dir, String alias, String dname) throws Exception {
        java.io.File ks = new java.io.File(dir, alias + ".jks");
        String pass = "ephemeral-test-pass";
        Process p = new ProcessBuilder(
                "keytool", "-genkeypair", "-noprompt",
                "-alias", alias, "-keyalg", "RSA", "-keysize", "2048",
                "-validity", "1", "-dname", dname,
                "-keystore", ks.getAbsolutePath(),
                "-storepass", pass, "-keypass", pass)
                .redirectErrorStream(true)
                .start();
        int rc = p.waitFor();
        checkEquals(0, rc, "keytool genkeypair failed for " + alias);
        java.security.KeyStore keyStore = java.security.KeyStore.getInstance(java.security.KeyStore.getDefaultType());
        java.io.FileInputStream fis = new java.io.FileInputStream(ks);
        try {
            keyStore.load(fis, pass.toCharArray());
        } finally {
            fis.close();
        }
        return (java.security.cert.X509Certificate) keyStore.getCertificate(alias);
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

    private static void checkEquals(Object expected, Object actual, String msg) {
        if (expected == null ? actual != null : !expected.equals(actual)) {
            throw new AssertionError(msg + " expected=" + expected + " actual=" + actual);
        }
    }
}
