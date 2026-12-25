package com.sobamemil.wallpad;

import android.content.Context;
import android.content.Intent;
import android.util.Base64;
import android.util.Log;

import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.StringReader;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.URL;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.cert.CertificateException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSession;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import java.security.cert.X509Certificate;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.EntityResolver;
import org.xml.sax.ErrorHandler;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;

/**
 * Bridges Commax OpenSIPS (eth0:5060) H.264/PCMU intercom media with Home Assistant over an
 * outbound authenticated WebSocket connection on wlan0. Never opens any listening port on wlan0.
 * RTP sockets bind 0.0.0.0:56510/56512 only during active or ringing calls and enforce IPv4
 * loopback / 10.x.x.x source filtering via isTrustedRtpSource.
 */
public class SipIntercomBridge {
    private static final String TAG = "SipIntercom";
    private static final String WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";

    private static final String SIP_USER = "501";
    private static final int SIP_LOCAL_PORT = 56501;
    private static final int AUDIO_RTP_PORT = 56510;
    static final int VIDEO_RTP_PORT = 56512;
    private static final int OPENSIPS_PORT = 5060;
    private static final long MAX_SESSION_MS = 90000L;
    static final int CMXMM_PORT = 29720;
    static final String CMXMM_ENDPOINT = "http://127.0.0.1:" + CMXMM_PORT + "/";
    static final int CMXMM_VLIST_TIMEOUT_MS = 1500;
    static final int CMXMM_VLIST_MAX_RESPONSE_BYTES = 8192;
    static final long LOBBY_VLIST_RECHECK_DELAY_MS = 1500L;
    static final long EARLY_VIDEO_VLIST_RETRY_MS = 450L;
    static final long ANSWER_VIDEO_STALL_CHECK_MS = 1200L;
    static final long SESSION_STATS_INTERVAL_MS = 5000L;
    static final int SOAP_ERROR_REASON_MAX = 160;
    static final int SOAP_FAULT_FIELD_MAX = 72;
    static final String CALL_END_REASON_HANGUP = "hangup";
    static final String CALL_END_REASON_REMOTE_BYE = "bye";
    static final String CALL_END_REASON_TIMEOUT = "timeout";
    static final String DOOR_OPEN_PENDING_FAILURE = "응답 없음";
    private static final String POST_CHECK_EVENT_ACTION = "com.commax.service.system.publish.POST_CHECK_EVENT";
    private static final int EVENT_MONITORING_TO_CONV = 32;
    static final int LOBBY_SOAP_PORT = 29752;
    static final int LOBBY_DOOR_OPEN_DTMF = 15;
    static final int LOBBY_SOAP_TIMEOUT_MS = 3000;
    static final int LOBBY_SOAP_MAX_RESPONSE_BYTES = 16384;
    static final long LOBBY_RECENT_IP_MAX_AGE_MS = 120000L;

    private static final byte WS_TYPE_VIDEO_RTP = 0x01;
    private static final byte WS_TYPE_AUDIO_RX = 0x02;
    private static final byte WS_TYPE_AUDIO_TX = 0x03;

    private enum CallState {
        IDLE,
        OUTBOUND_RINGING,
        INCOMING_RINGING,
        ACTIVE
    }

    private final Context context;
    private final Config config;
    private final SecureRandom rng = new SecureRandom();
    private final Object sipLock = new Object();
    private final Object stateEmitLock = new Object();
    private final Object wsWriteLock = new Object();
    private final ExecutorService cmxmmExec = Executors.newSingleThreadExecutor(new ThreadFactory() {
        @Override
        public Thread newThread(Runnable r) {
            Thread t = new Thread(r, "IntercomCmxmmSoap");
            t.setDaemon(true);
            return t;
        }
    });
    private final ExecutorService doorWakeExec = Executors.newSingleThreadExecutor(new ThreadFactory() {
        @Override
        public Thread newThread(Runnable r) {
            Thread t = new Thread(r, "IntercomDoorWake");
            t.setDaemon(true);
            return t;
        }
    });

    private volatile boolean running = false;
    private volatile boolean wsConnected = false;
    private volatile boolean sipRegistered = false;
    private volatile String activeLobbyRemoteIp = "";
    private volatile InetAddress activeLobbyRemoteAddr = null;
    private volatile String lastLobbyRemoteIp = "";
    private volatile long lastLobbyRemoteIpAtMs = 0L;
    private volatile String lastLobbyDoorOpenFailure = "";

    // Session diagnostics (guarded by atomics; safe to read from any thread)
    private final AtomicLong audioRxPackets = new AtomicLong();
    private final AtomicLong videoRxPackets = new AtomicLong();
    private final AtomicLong audioTxPackets = new AtomicLong();
    private final AtomicLong wsDroppedPackets = new AtomicLong();
    private volatile String lastEmittedCallState = "";
    private volatile String lastEmittedCallStateReason = "";
    private long stateEmitSeq = 0L; // guarded by sipLock
    private long lastSentStateEmitSeq = 0L; // guarded by stateEmitLock

    private volatile InetAddress eth0Addr;
    private volatile String eth0Ip = "";
    private DatagramSocket sipSocket;
    private DatagramSocket audioSocket;
    private DatagramSocket videoSocket;

    private volatile Socket wsSocket;
    private volatile OutputStream wsOut;
    private Thread wsThread;
    private Thread wsPingThread;
    private Thread sipRxThread;
    private Thread registerThread;
    private Thread videoRxThread;
    private Thread audioRxThread;
    private Thread watchdogThread;
    private Thread statsThread;

    // Active / pending SIP dialog state (guarded by sipLock)
    private CallState callState = CallState.IDLE;
    private boolean dialogIsIncoming = false;
    private String outboundInviteBranch = "";
    private String activePlace = "front"; // "front" | "lobby"
    private String activeFromUser = "";
    private String dialogCallId = "";
    private String dialogLocalTag = "";
    private String dialogRemoteTag = "";
    private String dialogRemoteUri = "";
    private String dialogRemoteDisplayFrom = "";
    private String dialogRemoteTo = "";
    private List<String> dialogRouteSet = new ArrayList<>();
    private List<String> pendingViaHeaders = new ArrayList<>();
    private String pendingCSeq = "";
    private String pendingRequestUri = "";
    private InetAddress remoteMediaIp = null;
    private InetAddress remoteVideoIp = null;
    private boolean remoteVideoIpExplicit = false;
    private int remoteAudioPort = 0;
    private int remoteVideoPort = 0;
    private int negotiatedAudioPt = 0;
    private int negotiatedVideoPt = 96;
    private boolean audioTxWarned = false;
    private int localCSeq = 1;
    private int regCSeq = 1;
    private String regCallId = "";
    private long sessionStartedAtMs = 0L;
    private long activeSinceMs = 0L;
    private int sessionSeq = 0;
    private boolean silentDoorWake = false;
    private boolean vListRegistered = false;
    private String vListTargetIp = "";
    private int vListTargetPort = VIDEO_RTP_PORT;
    private String vListEndpointUrl = "";
    private boolean vListLobbyReregisterDone = false;

    // Outbound RTP audio state
    private int rtpOutSeq = 1;
    private long rtpOutTimestamp = 0L;
    private final int rtpOutSsrc = new SecureRandom().nextInt();

    // Preallocated hot-path audio TX buffer (guarded by caller/socket send)
    private final byte[] rtpAudTxBuf = new byte[1500];

    public SipIntercomBridge(Config config) {
        this(null, config);
    }

    public SipIntercomBridge(Context context, Config config) {
        this.context = context != null ? context.getApplicationContext() : null;
        this.config = config;
    }

    public boolean isFrontSessionActive() {
        synchronized (sipLock) {
            return "front".equals(activePlace) && callState != CallState.IDLE && !silentDoorWake;
        }
    }

    public boolean isBridgeConnected() {
        return wsConnected;
    }

    public boolean isSipRegistered() {
        return sipRegistered;
    }

    public void start() {
        if (running) return;
        running = true;

        wsThread = new Thread(new Runnable() {
            @Override
            public void run() {
                runWsLoop();
            }
        }, "IntercomWsLoop");
        wsThread.setDaemon(true);
        wsThread.start();

        sipRxThread = new Thread(new Runnable() {
            @Override
            public void run() {
                runSipLoop();
            }
        }, "IntercomSipLoop");
        sipRxThread.setDaemon(true);
        sipRxThread.start();

        registerThread = new Thread(new Runnable() {
            @Override
            public void run() {
                runRegisterLoop();
            }
        }, "IntercomSipReg");
        registerThread.setDaemon(true);
        registerThread.start();

        watchdogThread = new Thread(new Runnable() {
            @Override
            public void run() {
                runWatchdogLoop();
            }
        }, "IntercomWatchdog");
        watchdogThread.setDaemon(true);
        watchdogThread.start();
    }

    public void stop() {
        running = false;
        synchronized (sipLock) {
            if (callState == CallState.ACTIVE) {
                try { sendByeLocked(); } catch (Exception ignored) {}
            } else if (callState == CallState.INCOMING_RINGING) {
                try { sendInviteResponseLocked(486, "Busy Here", null); } catch (Exception ignored) {}
            } else if (callState == CallState.OUTBOUND_RINGING) {
                try { sendCancelLocked(); } catch (Exception ignored) {}
            }
            resetDialogLocked();
            if (sipRegistered && sipSocket != null && eth0Addr != null) {
                try { sendRegisterLocked(0); } catch (Exception ignored) {}
            }
            sipRegistered = false;
        }
        closeMediaSockets();
        closeSipSocket();
        closeWsSocket();
        interruptThread(wsThread);
        interruptThread(wsPingThread);
        interruptThread(sipRxThread);
        interruptThread(registerThread);
        interruptThread(watchdogThread);
        doorWakeExec.shutdownNow();
        cmxmmExec.shutdown();
        try {
            cmxmmExec.awaitTermination(300L, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
        cmxmmExec.shutdownNow();
    }

    private static void interruptThread(Thread t) {
        if (t != null) t.interrupt();
    }

    // ---------- Network Binding (strictly eth0, never wlan0) ----------

    private synchronized boolean ensureEth0Sockets() {
        if (sipSocket != null && !sipSocket.isClosed() && eth0Addr != null) {
            return true;
        }
        InetAddress found = findEth0Ipv4();
        if (found == null) {
            return false;
        }
        try {
            closeSipSocket();
            eth0Addr = found;
            eth0Ip = found.getHostAddress();
            DatagramSocket s = new DatagramSocket(null);
            s.setReuseAddress(true);
            s.setSoTimeout(3000);
            s.bind(new InetSocketAddress(eth0Addr, SIP_LOCAL_PORT));
            sipSocket = s;
            Log.i(TAG, "SIP socket bound strictly to eth0 " + eth0Ip + ":" + SIP_LOCAL_PORT);
            return true;
        } catch (Exception e) {
            Log.w(TAG, "Failed to bind SIP socket on eth0: " + e.getMessage());
            closeSipSocket();
            return false;
        }
    }

    private static InetAddress findEth0Ipv4() {
        try {
            NetworkInterface eth0 = NetworkInterface.getByName("eth0");
            if (eth0 != null && eth0.isUp()) {
                Enumeration<InetAddress> addrs = eth0.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress a = addrs.nextElement();
                    if (a instanceof Inet4Address && !a.isLoopbackAddress()) {
                        return a;
                    }
                }
            }
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            while (ifaces != null && ifaces.hasMoreElements()) {
                NetworkInterface nif = ifaces.nextElement();
                String n = nif.getName();
                if (!nif.isUp() || nif.isLoopback() || (n != null && n.startsWith("wlan"))) continue;
                Enumeration<InetAddress> addrs = nif.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress a = addrs.nextElement();
                    if (a instanceof Inet4Address && !a.isLoopbackAddress() && a.getHostAddress().startsWith("10.")) {
                        return a;
                    }
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "findEth0Ipv4 error: " + e.getMessage());
        }
        return null;
    }

    private void closeSipSocket() {
        try {
            if (sipSocket != null) sipSocket.close();
        } catch (Exception ignored) {}
        sipSocket = null;
    }

    private synchronized void openMediaSockets(final int mySessionSeq) {
        closeMediaSockets();
        if (eth0Addr == null) return;
        resetSessionStats();
        startStatsLogger(mySessionSeq);
        try {
            audioSocket = new DatagramSocket(null);
            audioSocket.setReuseAddress(true);
            audioSocket.setSoTimeout(1000);
            audioSocket.bind(new InetSocketAddress(AUDIO_RTP_PORT));

            videoSocket = new DatagramSocket(null);
            videoSocket.setReuseAddress(true);
            videoSocket.setSoTimeout(1000);
            videoSocket.bind(new InetSocketAddress(VIDEO_RTP_PORT));

            videoRxThread = new Thread(new Runnable() {
                @Override
                public void run() {
                    runRtpRxLoop(videoSocket, true, mySessionSeq);
                }
            }, "IntercomVideoRx");
            videoRxThread.setDaemon(true);
            videoRxThread.start();

            audioRxThread = new Thread(new Runnable() {
                @Override
                public void run() {
                    runRtpRxLoop(audioSocket, false, mySessionSeq);
                }
            }, "IntercomAudioRx");
            audioRxThread.setDaemon(true);
            audioRxThread.start();
            Log.i(TAG, "RTP media sockets bound on 0.0.0.0 audio=" + AUDIO_RTP_PORT + " video=" + VIDEO_RTP_PORT);
        } catch (Exception e) {
            Log.w(TAG, "openMediaSockets failed: " + e.getMessage());
            closeMediaSockets();
        }
    }

    private synchronized void closeMediaSockets() {
        try { if (videoSocket != null) videoSocket.close(); } catch (Exception ignored) {}
        try { if (audioSocket != null) audioSocket.close(); } catch (Exception ignored) {}
        videoSocket = null;
        audioSocket = null;
        interruptThread(videoRxThread);
        interruptThread(audioRxThread);
        interruptThread(statsThread);
        videoRxThread = null;
        audioRxThread = null;
        statsThread = null;
    }

    private void resetSessionStats() {
        audioRxPackets.set(0L);
        videoRxPackets.set(0L);
        audioTxPackets.set(0L);
        wsDroppedPackets.set(0L);
    }

    private void startStatsLogger(final int mySessionSeq) {
        interruptThread(statsThread);
        statsThread = new Thread(new Runnable() {
            @Override
            public void run() {
                while (running) {
                    try {
                        Thread.sleep(SESSION_STATS_INTERVAL_MS);
                    } catch (InterruptedException e) {
                        return;
                    }
                    boolean active;
                    synchronized (sipLock) {
                        active = sessionSeq == mySessionSeq
                                && callState != CallState.IDLE
                                && !silentDoorWake;
                    }
                    if (!active) return;
                    logSessionStats("periodic");
                }
            }
        }, "IntercomStats");
        statsThread.setDaemon(true);
        statsThread.start();
    }

    static String formatSessionStats(String reason, long audioRx, long videoRx,
                                     long audioTx, long wsDropped, boolean wsConnected) {
        String r = (reason == null || reason.isEmpty()) ? "unknown" : reason;
        return "SESSION_STATS reason=" + r
                + " audioRx=" + audioRx
                + " videoRx=" + videoRx
                + " audioTx=" + audioTx
                + " wsDropped=" + wsDropped
                + " wsConnected=" + wsConnected;
    }

    private void logSessionStats(String reason) {
        Log.i(TAG, formatSessionStats(reason,
                audioRxPackets.get(), videoRxPackets.get(),
                audioTxPackets.get(), wsDroppedPackets.get(), wsConnected));
    }

    private void closeMediaSocketsIfSessionEnded(int endedSeq) {
        synchronized (sipLock) {
            if (sessionSeq == endedSeq && callState == CallState.IDLE) {
                closeMediaSockets();
            }
        }
    }

    private boolean hasSessionVideoLocked() {
        return !silentDoorWake
                && (remoteVideoPort > 0 || "front".equals(activePlace) || "lobby".equals(activePlace));
    }

    static boolean isTrustedRtpSource(InetAddress src, InetAddress allowedIp,
                                      InetAddress lobbyVideoIp, InetAddress eth0Addr) {
        if (!(src instanceof Inet4Address)) return false;
        byte[] raw = src.getAddress();
        if (raw == null || raw.length != 4) return false;
        boolean isAllowedRange = src.isLoopbackAddress() || (raw[0] & 0xFF) == 10;
        if (!isAllowedRange) return false;
        return (allowedIp != null && src.equals(allowedIp))
                || (lobbyVideoIp != null && src.equals(lobbyVideoIp))
                || (eth0Addr != null && src.equals(eth0Addr))
                || src.isLoopbackAddress();
    }

    private void runRtpRxLoop(DatagramSocket sock, boolean isVideo, int mySessionSeq) {
        byte[] pktBuf = new byte[2048];
        byte[] wsScratch = new byte[4096];
        DatagramPacket pkt = new DatagramPacket(pktBuf, pktBuf.length);
        long pktCount = 0L;
        while (running && sock != null && !sock.isClosed()) {
            synchronized (sipLock) {
                if (sessionSeq != mySessionSeq || callState == CallState.IDLE) {
                    break;
                }
            }
            try {
                pkt.setLength(pktBuf.length);
                sock.receive(pkt);
                InetAddress allowedIp;
                InetAddress lobbyVideoIp;
                CallState st;
                int expectedAudioPt;
                synchronized (sipLock) {
                    if (sessionSeq != mySessionSeq) break;
                    allowedIp = isVideo
                            ? (remoteVideoIpExplicit ? remoteVideoIp : remoteMediaIp)
                            : remoteMediaIp;
                    lobbyVideoIp = (isVideo && "lobby".equals(activePlace)) ? activeLobbyRemoteAddr : null;
                    st = callState;
                    expectedAudioPt = negotiatedAudioPt;
                }
                if (st == CallState.IDLE) break;

                InetAddress src = pkt.getAddress();
                if (!isTrustedRtpSource(src, allowedIp, lobbyVideoIp, eth0Addr)) continue;

                int len = pkt.getLength();
                if (len < 12) continue;
                if ((pktBuf[0] & 0xC0) != 0x80) continue; // Only RTP v2

                pktCount++;
                if (isVideo) {
                    videoRxPackets.incrementAndGet();
                } else {
                    audioRxPackets.incrementAndGet();
                }
                if (pktCount == 1) {
                    int pt = pktBuf[1] & 0x7F;
                    Log.i(TAG, (isVideo ? "First Video" : "First Audio") + " RTP RX from "
                            + src.getHostAddress() + ":" + pkt.getPort() + " pt=" + pt + " len=" + len);
                }

                if (!wsConnected) {
                    wsDroppedPackets.incrementAndGet();
                    continue;
                }

                if (isVideo) {
                    // Forward full RTP packet (0x01 + RTP) so HA H.264 depacketizer uses seq/ts/M cleanly
                    sendWsBinary(WS_TYPE_VIDEO_RTP, pktBuf, 0, len, wsScratch);
                } else {
                    if (st != CallState.ACTIVE) {
                        continue; // Only forward audio once call is answered/active
                    }
                    int pt = pktBuf[1] & 0x7F;
                    if (pt != expectedAudioPt && pt != 0 && pt != 127) {
                        continue; // Skip telephone-event/CN/etc.
                    }
                    int cc = pktBuf[0] & 0x0F;
                    boolean hasExt = (pktBuf[0] & 0x10) != 0;
                    boolean hasPad = (pktBuf[0] & 0x20) != 0;
                    int hdrLen = 12 + cc * 4;
                    if (hasExt) {
                        if (hdrLen + 4 > len) continue;
                        int extWords = ((pktBuf[hdrLen + 2] & 0xFF) << 8) | (pktBuf[hdrLen + 3] & 0xFF);
                        hdrLen += 4 + extWords * 4;
                    }
                    int end = len;
                    if (hasPad && len > hdrLen) {
                        int pad = pktBuf[len - 1] & 0xFF;
                        if (pad > 0 && pad <= (len - hdrLen)) end -= pad;
                    }
                    int payLen = end - hdrLen;
                    if (payLen > 0) {
                        sendWsBinary(WS_TYPE_AUDIO_RX, pktBuf, hdrLen, payLen, wsScratch);
                    }
                }
            } catch (java.net.SocketTimeoutException ignored) {
                // Loop check
            } catch (Exception e) {
                if (running && sock != null && !sock.isClosed()) {
                    Log.w(TAG, "RTP RX error (" + (isVideo ? "vid" : "aud") + "): " + e.getMessage());
                }
                break;
            }
        }
    }

    // ---------- SIP Registration & Signaling ----------

    private void runRegisterLoop() {
        try {
            Thread.sleep(2000L);
        } catch (InterruptedException e) {
            return;
        }
        while (running) {
            try {
                if (ensureEth0Sockets()) {
                    synchronized (sipLock) {
                        sendRegisterLocked(180);
                    }
                }
            } catch (Exception e) {
                Log.w(TAG, "SIP REGISTER error: " + e.getMessage());
            }
            try {
                Thread.sleep(60000L);
            } catch (InterruptedException e) {
                break;
            }
        }
    }

    private void runSipLoop() {
        byte[] buf = new byte[4096];
        DatagramPacket pkt = new DatagramPacket(buf, buf.length);
        while (running) {
            if (!ensureEth0Sockets()) {
                try { Thread.sleep(3000L); } catch (InterruptedException e) { break; }
                continue;
            }
            try {
                pkt.setLength(buf.length);
                sipSocket.receive(pkt);
                InetAddress src = pkt.getAddress();
                if (src == null || eth0Addr == null || (!src.equals(eth0Addr) && !src.isLoopbackAddress())) {
                    continue; // Drop non-OpenSIPS sources
                }
                String msg = new String(buf, 0, pkt.getLength(), "UTF-8");
                handleSipMessage(msg);
            } catch (java.net.SocketTimeoutException ignored) {
                // Loop check
            } catch (Exception e) {
                if (running) {
                    Log.w(TAG, "SIP loop error: " + e.getMessage());
                    try { Thread.sleep(1000L); } catch (InterruptedException ie) { break; }
                }
            }
        }
    }

    private void runWatchdogLoop() {
        while (running) {
            try {
                Thread.sleep(2000L);
            } catch (InterruptedException e) {
                break;
            }
            boolean timedOut = false;
            boolean wasSilent = false;
            int endedSeq = -1;
            String place = "front";
            String fromU = "";
            synchronized (sipLock) {
                if (callState != CallState.IDLE && sessionStartedAtMs > 0L
                        && (System.currentTimeMillis() - sessionStartedAtMs) >= MAX_SESSION_MS) {
                    Log.i(TAG, "Intercom session reached 90s limit, auto-closing");
                    wasSilent = silentDoorWake;
                    place = activePlace;
                    fromU = activeFromUser;
                    if (callState == CallState.ACTIVE) {
                        try { sendByeLocked(); } catch (Exception ignored) {}
                    } else if (callState == CallState.INCOMING_RINGING) {
                        try { sendInviteResponseLocked(486, "Busy Here", null); } catch (Exception ignored) {}
                    } else if (callState == CallState.OUTBOUND_RINGING) {
                        try { sendCancelLocked(); } catch (Exception ignored) {}
                    }
                    resetDialogLocked();
                    endedSeq = sessionSeq;
                    timedOut = true;
                }
            }
            if (timedOut) {
                closeMediaSocketsIfSessionEnded(endedSeq);
                logSessionStats(CALL_END_REASON_TIMEOUT);
                CallStateEmit idleEmit = null;
                synchronized (sipLock) {
                    if (!wasSilent && sessionSeq == endedSeq) {
                        idleEmit = new CallStateEmit(++stateEmitSeq, "idle", place, fromU, false, CALL_END_REASON_TIMEOUT);
                    }
                }
                if (idleEmit != null) {
                    emitCallState(idleEmit);
                }
            }
        }
    }

    private void handleSipMessage(String raw) {
        int sep = raw.indexOf("\r\n\r\n");
        String head = sep >= 0 ? raw.substring(0, sep) : raw;
        String body = sep >= 0 ? raw.substring(sep + 4) : "";
        String[] lines = head.split("\r\n");
        if (lines.length == 0) return;

        String first = lines[0].trim();
        if (first.startsWith("SIP/2.0 ")) {
            handleSipResponse(first, lines, body);
        } else {
            handleSipRequest(first, lines, body);
        }
    }

    private void handleSipResponse(String statusLine, String[] lines, String body) {
        int code = parseStatusCode(statusLine);
        String cseq = getHeader(lines, "CSeq");
        String method = cseq.contains(" ") ? cseq.substring(cseq.indexOf(' ') + 1).trim() : "";

        if ("REGISTER".equalsIgnoreCase(method)) {
            if (code == 200) {
                boolean firstReg = !sipRegistered;
                sipRegistered = true;
                if (firstReg) {
                    Log.i(TAG, "SIP extension " + SIP_USER + " registered on OpenSIPS (" + eth0Ip + ":" + SIP_LOCAL_PORT + ")");
                }
            } else {
                Log.w(TAG, "SIP REGISTER reply: " + statusLine);
            }
            return;
        }

        if ("BYE".equalsIgnoreCase(method) || "CANCEL".equalsIgnoreCase(method)) {
            return;
        }

        if ("INVITE".equalsIgnoreCase(method)) {
            String respCallId = getHeader(lines, "Call-ID");
            CallStateEmit pendingEmit = null;
            synchronized (sipLock) {
                if (!respCallId.equals(dialogCallId) || callState == CallState.IDLE) {
                    return;
                }
                if (code == 100 || code == 180) {
                    return;
                }
                if (code == 183) {
                    if (!body.isEmpty()) {
                        parseRemoteSdpLocked(body);
                    }
                    return;
                }
                if (code >= 200 && code < 300) {
                    Log.i(TAG, "Outbound INVITE 200 OK; remote SDP:\n" + body.trim());
                    String toHdr = getHeader(lines, "To");
                    dialogRemoteTag = extractTagParam(toHdr);
                    String contact = extractUri(getHeader(lines, "Contact"));
                    if (!contact.isEmpty()) dialogRemoteUri = contact;
                    dialogRouteSet = collectRouteSetReversed(lines);
                    parseRemoteSdpLocked(body);
                    try {
                        sendAckLocked();
                    } catch (Exception e) {
                        Log.w(TAG, "Failed to send ACK: " + e.getMessage());
                    }
                    callState = CallState.ACTIVE;
                    activeSinceMs = System.currentTimeMillis();
                    sessionStartedAtMs = activeSinceMs;
                    sipLock.notifyAll();
                    if (silentDoorWake) {
                        return;
                    }
                    registerVListIfActiveLocked();
                    if ("front".equals(activePlace)) {
                        scheduleMonitoringToConvEvent(sessionSeq);
                    }
                    pendingEmit = new CallStateEmit(++stateEmitSeq, "active", activePlace, activeFromUser,
                            hasSessionVideoLocked(), "");
                } else if (code >= 300) {
                    Log.w(TAG, "Outbound INVITE failed: " + statusLine);
                    boolean wasSilent = silentDoorWake;
                    String place = activePlace;
                    String fromU = activeFromUser;
                    resetDialogLocked();
                    closeMediaSockets();
                    logSessionStats("error");
                    if (!wasSilent) {
                        pendingEmit = new CallStateEmit(++stateEmitSeq, "error", place, fromU, false, statusLine);
                    }
                }
            }
            if (pendingEmit != null) {
                emitCallState(pendingEmit);
            }
        }
    }

    private void handleSipRequest(String reqLine, String[] lines, String body) {
        String[] parts = reqLine.split(" ");
        if (parts.length < 2) return;
        String method = parts[0].trim().toUpperCase(Locale.US);
        String reqUri = parts[1].trim();

        if ("OPTIONS".equals(method)) {
            try {
                sendSimpleResponse(lines, 200, "OK", null);
            } catch (Exception ignored) {}
            return;
        }

        if ("ACK".equals(method)) {
            return;
        }

        if ("CANCEL".equals(method)) {
            String cid = getHeader(lines, "Call-ID");
            try {
                sendSimpleResponse(lines, 200, "OK", null);
            } catch (Exception ignored) {}
            boolean cancelled = false;
            int endedSeq = -1;
            String place = "front";
            String fromU = "";
            synchronized (sipLock) {
                if (cid.equals(dialogCallId) && callState == CallState.INCOMING_RINGING) {
                    try { sendInviteResponseLocked(487, "Request Terminated", null); } catch (Exception ignored) {}
                    place = activePlace;
                    fromU = activeFromUser;
                    resetDialogLocked();
                    endedSeq = sessionSeq;
                    cancelled = true;
                }
            }
            if (cancelled) {
                closeMediaSocketsIfSessionEnded(endedSeq);
                logSessionStats("cancelled");
                CallStateEmit idleEmit = null;
                synchronized (sipLock) {
                    if (sessionSeq == endedSeq) {
                        idleEmit = new CallStateEmit(++stateEmitSeq, "idle", place, fromU, false, "cancelled");
                    }
                }
                if (idleEmit != null) {
                    emitCallState(idleEmit);
                }
            }
            return;
        }

        if ("BYE".equals(method)) {
            String cid = getHeader(lines, "Call-ID");
            try {
                sendSimpleResponse(lines, 200, "OK", null);
            } catch (Exception ignored) {}
            boolean ended = false;
            boolean wasSilent = false;
            int endedSeq = -1;
            String place = "front";
            String fromU = "";
            synchronized (sipLock) {
                if (cid.equals(dialogCallId) && callState != CallState.IDLE) {
                    wasSilent = silentDoorWake;
                    place = activePlace;
                    fromU = activeFromUser;
                    resetDialogLocked();
                    endedSeq = sessionSeq;
                    ended = true;
                }
            }
            if (ended) {
                closeMediaSocketsIfSessionEnded(endedSeq);
                logSessionStats(CALL_END_REASON_REMOTE_BYE);
                CallStateEmit idleEmit = null;
                synchronized (sipLock) {
                    if (!wasSilent && sessionSeq == endedSeq) {
                        idleEmit = new CallStateEmit(++stateEmitSeq, "idle", place, fromU, false, CALL_END_REASON_REMOTE_BYE);
                    }
                }
                if (idleEmit != null) {
                    emitCallState(idleEmit);
                }
            }
            return;
        }

        if ("INVITE".equals(method)) {
            String cid = getHeader(lines, "Call-ID");
            CallStateEmit ringingEmit = null;
            int ringSeq = -1;
            synchronized (sipLock) {
                if (callState != CallState.IDLE) {
                    if (cid.equals(dialogCallId)) {
                        // Re-INVITE or retransmission
                        if (callState == CallState.INCOMING_RINGING) {
                            try { sendSimpleResponse(lines, 180, "Ringing", null); } catch (Exception ignored) {}
                        } else if (callState == CallState.ACTIVE) {
                            if (!body.isEmpty()) parseRemoteSdpLocked(body);
                            try {
                                pendingViaHeaders = getAllHeaders(lines, "Via");
                                pendingCSeq = getHeader(lines, "CSeq");
                                sendInviteResponseLocked(200, "OK", buildLocalSdpLocked());
                            } catch (Exception ignored) {}
                        }
                        return;
                    } else if (silentDoorWake) {
                        // Real incoming call preempts background silent door wake
                        if (callState == CallState.ACTIVE) {
                            try { sendByeLocked(); } catch (Exception ignored) {}
                        } else if (callState == CallState.OUTBOUND_RINGING) {
                            try { sendCancelLocked(); } catch (Exception ignored) {}
                        }
                        resetDialogLocked();
                    } else {
                        try { sendSimpleResponse(lines, 486, "Busy Here", null); } catch (Exception ignored) {}
                        return;
                    }
                }

                String fromHdr = getHeader(lines, "From");
                String toHdr = getHeader(lines, "To");
                String fromUser = extractSipUser(fromHdr);
                String contactHdr = getHeader(lines, "Contact");
                List<String> inviteVias = getAllHeaders(lines, "Via");
                String preLobbyIp = extractLobbyIpFromSipMessage(contactHdr, inviteVias, fromHdr, "", eth0Ip);
                String inPlace = classifyIncomingPlace(fromHdr, fromUser, preLobbyIp, eth0Ip);

                try {
                    sendSimpleResponse(lines, 100, "Trying", null);
                } catch (Exception ignored) {}

                ringSeq = ++sessionSeq;
                callState = CallState.INCOMING_RINGING;
                dialogIsIncoming = true;
                outboundInviteBranch = "";
                activePlace = inPlace;
                activeFromUser = fromUser;
                dialogCallId = cid;
                dialogLocalTag = "tag" + Math.abs(rng.nextInt());
                dialogRemoteDisplayFrom = fromHdr;
                dialogRemoteTag = extractTagParam(fromHdr);
                dialogRemoteTo = toHdr.contains(";tag=") ? toHdr : (toHdr + ";tag=" + dialogLocalTag);
                dialogRemoteUri = extractUri(contactHdr);
                if (dialogRemoteUri.isEmpty()) dialogRemoteUri = extractUri(fromHdr);
                dialogRouteSet = collectRouteSetForward(lines);
                pendingViaHeaders = inviteVias;
                pendingCSeq = getHeader(lines, "CSeq");
                pendingRequestUri = reqUri;
                sessionStartedAtMs = System.currentTimeMillis();

                if (!body.isEmpty()) {
                    parseRemoteSdpLocked(body);
                }
                String sdpIp = remoteMediaIp != null ? remoteMediaIp.getHostAddress() : "";
                if (normalizeAndValidateLobbyPhoneIp(sdpIp, eth0Ip) == null && remoteVideoIp != null) {
                    sdpIp = remoteVideoIp.getHostAddress();
                }
                String lobbyIp = extractLobbyIpFromSipMessage(contactHdr, pendingViaHeaders, fromHdr, sdpIp, eth0Ip);
                inPlace = classifyIncomingPlace(fromHdr, fromUser, lobbyIp, eth0Ip);
                activePlace = inPlace;
                if (!body.isEmpty()) {
                    Log.i(TAG, "Incoming INVITE from=" + fromUser + " place=" + inPlace + " SDP:\n" + body.trim());
                }
                if ("lobby".equals(inPlace) && !lobbyIp.isEmpty()) {
                    activeLobbyRemoteIp = lobbyIp;
                    try {
                        activeLobbyRemoteAddr = InetAddress.getByName(lobbyIp);
                    } catch (Exception ignored) {
                        activeLobbyRemoteAddr = null;
                    }
                    lastLobbyRemoteIp = lobbyIp;
                    lastLobbyRemoteIpAtMs = System.currentTimeMillis();
                    Log.i(TAG, "Captured lobby phone IP: " + lobbyIp);
                }

                try {
                    sendInviteResponseLocked(180, "Ringing", null);
                } catch (Exception ignored) {}

                ringingEmit = new CallStateEmit(++stateEmitSeq, "ringing", inPlace, fromUser, hasSessionVideoLocked(), "");
            }

            // Emit ringing state outside sipLock before pushing VList so HA resets/opens decoder first
            emitCallState(ringingEmit);

            // Start early video immediately on ringing (mirrors physical wallpad LCD without answering audio)
            synchronized (sipLock) {
                if (running && sessionSeq == ringSeq && callState == CallState.INCOMING_RINGING) {
                    openMediaSockets(ringSeq);
                    registerVListIfActiveLocked();
                    if (vListRegistered) {
                        scheduleVListEnsureCheck(ringSeq, EARLY_VIDEO_VLIST_RETRY_MS, 0L);
                    }
                }
            }
        }
    }

    // ---------- Commands from HA WebSocket Client ----------

    private void handleWsCommand(String jsonText) {
        try {
            JSONObject obj = new JSONObject(jsonText);
            String cmd = obj.optString("cmd", "");
            if ("ping".equals(cmd)) {
                sendWsText("{\"type\":\"pong\"}");
                return;
            }
            if ("monitor_front".equals(cmd)) {
                startOutboundFrontMonitor();
            } else if ("answer".equals(cmd)) {
                answerIncomingCall();
            } else if ("hangup".equals(cmd)) {
                hangupCurrentSession();
            }
        } catch (Exception e) {
            Log.w(TAG, "handleWsCommand error: " + e.getMessage());
        }
    }

    private void startOutboundFrontMonitor() {
        if (!ensureEth0Sockets()) {
            CallStateEmit errEmit;
            synchronized (sipLock) {
                errEmit = new CallStateEmit(++stateEmitSeq, "error", "front", "201", false, "eth0 unavailable");
            }
            emitCallState(errEmit);
            return;
        }
        int mySeq;
        CallStateEmit pendingEmit;
        synchronized (sipLock) {
            if (callState == CallState.ACTIVE || callState == CallState.OUTBOUND_RINGING) {
                if (silentDoorWake) {
                    // Promote silent wake session into full monitoring session (cancels auto-BYE)
                    silentDoorWake = false;
                    mySeq = ++sessionSeq;
                    sipLock.notifyAll();
                    openMediaSockets(mySeq);
                    if (callState == CallState.ACTIVE) {
                        registerVListIfActiveLocked();
                        if ("front".equals(activePlace)) {
                            scheduleMonitoringToConvEvent(mySeq);
                        }
                        pendingEmit = new CallStateEmit(++stateEmitSeq, "active", activePlace, activeFromUser,
                                hasSessionVideoLocked(), "");
                    } else {
                        pendingEmit = new CallStateEmit(++stateEmitSeq, "connecting", activePlace, activeFromUser,
                                hasSessionVideoLocked(), "");
                    }
                } else {
                    pendingEmit = new CallStateEmit(
                            ++stateEmitSeq,
                            callState == CallState.ACTIVE ? "active" : "connecting",
                            activePlace, activeFromUser, hasSessionVideoLocked(), "");
                }
            } else {
                if (callState == CallState.INCOMING_RINGING && "front".equals(activePlace)) {
                    // If front door is already ringing, monitor action answers directly.
                } else if (callState == CallState.INCOMING_RINGING) {
                    try { sendInviteResponseLocked(486, "Busy Here", null); } catch (Exception ignored) {}
                    resetDialogLocked();
                    closeMediaSockets();
                }
                if (callState == CallState.INCOMING_RINGING) {
                    pendingEmit = answerIncomingLocked();
                } else {
                    mySeq = ++sessionSeq;
                    silentDoorWake = false;
                    callState = CallState.OUTBOUND_RINGING;
                    dialogIsIncoming = false;
                    activePlace = "front";
                    activeFromUser = "201";
                    dialogCallId = UUID.randomUUID().toString() + "@" + eth0Ip;
                    dialogLocalTag = "tag" + Math.abs(rng.nextInt());
                    dialogRemoteTag = "";
                    dialogRemoteUri = "sip:201@" + eth0Ip;
                    dialogRemoteDisplayFrom = "<sip:" + SIP_USER + "@" + eth0Ip + ">;tag=" + dialogLocalTag;
                    dialogRemoteTo = "<sip:201@" + eth0Ip + ">";
                    dialogRouteSet = new ArrayList<>();
                    remoteMediaIp = eth0Addr;
                    remoteVideoIp = eth0Addr;
                    remoteVideoIpExplicit = false;
                    remoteAudioPort = 0;
                    remoteVideoPort = 0;
                    negotiatedAudioPt = 0;
                    negotiatedVideoPt = 96;
                    audioTxWarned = false;
                    sessionStartedAtMs = System.currentTimeMillis();

                    openMediaSockets(mySeq);
                    try {
                        sendOutboundInviteLocked("sip:201@" + eth0Ip);
                        pendingEmit = new CallStateEmit(++stateEmitSeq, "connecting", "front", "201", true, "");
                    } catch (Exception e) {
                        Log.w(TAG, "sendOutboundInvite failed: " + e.getMessage());
                        resetDialogLocked();
                        closeMediaSockets();
                        pendingEmit = new CallStateEmit(++stateEmitSeq, "error", "front", "201", false, e.getMessage());
                    }
                }
            }
        }
        if (pendingEmit != null) {
            emitCallState(pendingEmit);
        }
    }

    public void openFrontDoorWithPowerWake(final Runnable sendEvent33, final Runnable onDone) {
        doorWakeExec.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    long stabilizeWaitMs = 0L;
                    int wakeSeq = -1;
                    boolean startedSilent = false;

                    synchronized (sipLock) {
                        if ("front".equals(activePlace) && callState == CallState.INCOMING_RINGING) {
                            // 1) front + INCOMING_RINGING: doorbell ringing, line already powered -> immediate Event 33
                        } else if ("front".equals(activePlace) && callState == CallState.ACTIVE && !silentDoorWake) {
                            // 2) front + ACTIVE (non-silent): wait remaining <700ms stabilization, then Event 33 (no BYE)
                            long elapsed = System.currentTimeMillis() - activeSinceMs;
                            if (elapsed < 700L) {
                                stabilizeWaitMs = 700L - Math.max(0L, elapsed);
                            }
                        } else if ("front".equals(activePlace) && callState == CallState.OUTBOUND_RINGING && !silentDoorWake) {
                            // 3) front + OUTBOUND_RINGING (non-silent monitor_front connecting):
                            // wait up to 2500ms for ACTIVE or termination -> if ACTIVE, wait remaining 700ms stabilization
                            int watchSeq = sessionSeq;
                            long deadline = System.currentTimeMillis() + 2500L;
                            while (sessionSeq == watchSeq && !silentDoorWake
                                    && "front".equals(activePlace)
                                    && callState == CallState.OUTBOUND_RINGING) {
                                long rem = deadline - System.currentTimeMillis();
                                if (rem <= 0L) break;
                                try {
                                    sipLock.wait(rem);
                                } catch (InterruptedException e) {
                                    break;
                                }
                            }
                            if (sessionSeq == watchSeq && !silentDoorWake
                                    && "front".equals(activePlace)
                                    && callState == CallState.ACTIVE) {
                                long elapsed = System.currentTimeMillis() - activeSinceMs;
                                if (elapsed < 700L) {
                                    stabilizeWaitMs = 700L - Math.max(0L, elapsed);
                                }
                            }
                        } else if (callState == CallState.IDLE && ensureEth0Sockets()) {
                            // 4) IDLE: headless silent INVITE 201 -> wait 200 OK (<=2500ms) -> 700ms -> Event 33 -> 2200ms -> BYE
                            wakeSeq = ++sessionSeq;
                            silentDoorWake = true;
                            callState = CallState.OUTBOUND_RINGING;
                            dialogIsIncoming = false;
                            activePlace = "front";
                            activeFromUser = "201";
                            dialogCallId = UUID.randomUUID().toString() + "@" + eth0Ip;
                            dialogLocalTag = "tag" + Math.abs(rng.nextInt());
                            dialogRemoteTag = "";
                            dialogRemoteUri = "sip:201@" + eth0Ip;
                            dialogRemoteDisplayFrom = "<sip:" + SIP_USER + "@" + eth0Ip + ">;tag=" + dialogLocalTag;
                            dialogRemoteTo = "<sip:201@" + eth0Ip + ">";
                            dialogRouteSet = new ArrayList<>();
                            remoteMediaIp = eth0Addr;
                            remoteAudioPort = 0;
                            remoteVideoPort = 0;
                            negotiatedAudioPt = 0;
                            negotiatedVideoPt = 96;
                            audioTxWarned = false;
                            sessionStartedAtMs = System.currentTimeMillis();
                            try {
                                sendOutboundInviteLocked("sip:201@" + eth0Ip);
                                startedSilent = true;
                                Log.i(TAG, "Started silent front door power wake INVITE 201 (seq=" + wakeSeq + ")");
                            } catch (Exception e) {
                                Log.w(TAG, "Silent INVITE 201 failed: " + e.getMessage());
                                resetDialogLocked();
                                startedSilent = false;
                            }
                            if (startedSilent) {
                                long deadline = System.currentTimeMillis() + 2500L;
                                while (running && sessionSeq == wakeSeq && silentDoorWake
                                        && callState == CallState.OUTBOUND_RINGING) {
                                    long rem = deadline - System.currentTimeMillis();
                                    if (rem <= 0L) break;
                                    try {
                                        sipLock.wait(rem);
                                    } catch (InterruptedException e) {
                                        break;
                                    }
                                }
                                stabilizeWaitMs = 700L;
                            }
                        }
                        // 5) Otherwise (e.g. lobby call in progress, socket unavailable): immediate Event 33 fallback
                    }

                    if (stabilizeWaitMs > 0L) {
                        try {
                            Thread.sleep(stabilizeWaitMs);
                        } catch (InterruptedException ignored) {}
                    }

                    if (sendEvent33 != null) sendEvent33.run();

                    if (startedSilent) {
                        try {
                            Thread.sleep(2200L);
                        } catch (InterruptedException ignored) {}
                        synchronized (sipLock) {
                            if (sessionSeq == wakeSeq && silentDoorWake && callState != CallState.IDLE) {
                                Log.i(TAG, "Closing silent front door power wake session (seq=" + wakeSeq + ")");
                                if (callState == CallState.ACTIVE) {
                                    try { sendByeLocked(); } catch (Exception ignored) {}
                                } else if (callState == CallState.OUTBOUND_RINGING) {
                                    try { sendCancelLocked(); } catch (Exception ignored) {}
                                }
                                resetDialogLocked();
                            }
                        }
                    }
                } finally {
                    if (onDone != null) onDone.run();
                }
            }
        });
    }

    private void answerIncomingCall() {
        CallStateEmit pendingEmit = null;
        synchronized (sipLock) {
            if (callState != CallState.INCOMING_RINGING) {
                if (callState == CallState.ACTIVE) {
                    pendingEmit = new CallStateEmit(++stateEmitSeq, "active", activePlace, activeFromUser,
                            hasSessionVideoLocked(), "");
                }
            } else {
                pendingEmit = answerIncomingLocked();
            }
        }
        if (pendingEmit != null) {
            emitCallState(pendingEmit);
        }
    }

    private CallStateEmit answerIncomingLocked() {
        if (!ensureEth0Sockets()) {
            return new CallStateEmit(++stateEmitSeq, "error", activePlace, activeFromUser, false, "eth0 unavailable");
        }
        silentDoorWake = false;
        audioTxWarned = false;
        boolean socketsAlreadyOpen = audioSocket != null && !audioSocket.isClosed()
                && videoSocket != null && !videoSocket.isClosed();
        int mySeq = sessionSeq;
        if (!socketsAlreadyOpen) {
            mySeq = ++sessionSeq;
            openMediaSockets(mySeq);
        }
        long videoRxBaseline = videoRxPackets.get();
        try {
            sendInviteResponseLocked(200, "OK", buildLocalSdpLocked());
            callState = CallState.ACTIVE;
            activeSinceMs = System.currentTimeMillis();
            sessionStartedAtMs = activeSinceMs;
            sipLock.notifyAll();
            registerVListIfActiveLocked();
            if (vListRegistered) {
                scheduleVListEnsureCheck(mySeq, ANSWER_VIDEO_STALL_CHECK_MS, videoRxBaseline);
            }
            return new CallStateEmit(++stateEmitSeq, "active", activePlace, activeFromUser,
                    hasSessionVideoLocked(), "");
        } catch (Exception e) {
            Log.w(TAG, "answerIncoming failed: " + e.getMessage());
            String place = activePlace;
            String fromU = activeFromUser;
            resetDialogLocked();
            closeMediaSockets();
            logSessionStats("error");
            return new CallStateEmit(++stateEmitSeq, "error", place, fromU, false, e.getMessage());
        }
    }

    private void hangupCurrentSession() {
        String place;
        String fromU;
        int endedSeq;
        synchronized (sipLock) {
            if (callState == CallState.IDLE || silentDoorWake) {
                return;
            }
            place = activePlace;
            fromU = activeFromUser;
            if (callState == CallState.ACTIVE) {
                try { sendByeLocked(); } catch (Exception ignored) {}
            } else if (callState == CallState.INCOMING_RINGING) {
                try { sendInviteResponseLocked(486, "Busy Here", null); } catch (Exception ignored) {}
            } else if (callState == CallState.OUTBOUND_RINGING) {
                try { sendCancelLocked(); } catch (Exception ignored) {}
            }
            resetDialogLocked();
            endedSeq = sessionSeq;
        }
        closeMediaSocketsIfSessionEnded(endedSeq);
        logSessionStats(CALL_END_REASON_HANGUP);
        CallStateEmit idleEmit = null;
        synchronized (sipLock) {
            if (sessionSeq == endedSeq) {
                idleEmit = new CallStateEmit(++stateEmitSeq, "idle", place, fromU, false, CALL_END_REASON_HANGUP);
            }
        }
        if (idleEmit != null) {
            emitCallState(idleEmit);
        }
    }

    String getLastEmittedCallState() { return lastEmittedCallState; }
    String getLastEmittedCallStateReason() { return lastEmittedCallStateReason; }

    private void handleIncomingAudioFromPhone(byte[] pcmu, int off, int len) {
        if (len <= 0 || len > 1200) return;
        DatagramSocket sock;
        InetAddress dstIp;
        int dstPort;
        int pt;
        synchronized (sipLock) {
            if (callState != CallState.ACTIVE || remoteMediaIp == null || remoteAudioPort <= 0) {
                return;
            }
            sock = audioSocket;
            dstIp = remoteMediaIp;
            dstPort = remoteAudioPort;
            pt = negotiatedAudioPt;
        }
        if (sock == null || sock.isClosed()) return;
        try {
            rtpAudTxBuf[0] = (byte) 0x80; // V=2
            rtpAudTxBuf[1] = (byte) (pt & 0x7F);
            int seq = rtpOutSeq++ & 0xFFFF;
            rtpAudTxBuf[2] = (byte) ((seq >> 8) & 0xFF);
            rtpAudTxBuf[3] = (byte) (seq & 0xFF);
            long ts = rtpOutTimestamp;
            rtpOutTimestamp += len; // 1 byte = 1 sample at 8000 Hz PCMU
            rtpAudTxBuf[4] = (byte) ((ts >> 24) & 0xFF);
            rtpAudTxBuf[5] = (byte) ((ts >> 16) & 0xFF);
            rtpAudTxBuf[6] = (byte) ((ts >> 8) & 0xFF);
            rtpAudTxBuf[7] = (byte) (ts & 0xFF);
            rtpAudTxBuf[8] = (byte) ((rtpOutSsrc >> 24) & 0xFF);
            rtpAudTxBuf[9] = (byte) ((rtpOutSsrc >> 16) & 0xFF);
            rtpAudTxBuf[10] = (byte) ((rtpOutSsrc >> 8) & 0xFF);
            rtpAudTxBuf[11] = (byte) (rtpOutSsrc & 0xFF);
            System.arraycopy(pcmu, off, rtpAudTxBuf, 12, len);
            DatagramPacket pkt = new DatagramPacket(rtpAudTxBuf, 12 + len, dstIp, dstPort);
            sock.send(pkt);
            audioTxPackets.incrementAndGet();
        } catch (Exception e) {
            if (!audioTxWarned) {
                audioTxWarned = true;
                Log.w(TAG, "Audio TX RTP error: " + e.getMessage());
            }
        }
    }

    private void resetDialogLocked() {
        unregisterVListIfNeededLocked();
        vListLobbyReregisterDone = false;
        vListEndpointUrl = "";
        sessionSeq++;
        silentDoorWake = false;
        callState = CallState.IDLE;
        dialogIsIncoming = false;
        outboundInviteBranch = "";
        dialogCallId = "";
        dialogLocalTag = "";
        dialogRemoteTag = "";
        dialogRemoteUri = "";
        dialogRemoteDisplayFrom = "";
        dialogRemoteTo = "";
        dialogRouteSet = new ArrayList<>();
        pendingViaHeaders = new ArrayList<>();
        pendingCSeq = "";
        pendingRequestUri = "";
        remoteMediaIp = null;
        remoteVideoIp = null;
        remoteVideoIpExplicit = false;
        remoteAudioPort = 0;
        remoteVideoPort = 0;
        sessionStartedAtMs = 0L;
        activeSinceMs = 0L;
        activeLobbyRemoteIp = "";
        activeLobbyRemoteAddr = null;
        sipLock.notifyAll();
    }

    static final class VListTarget {
        final String endpointUrl;
        final String advertiseIp;
        final int port;

        VListTarget(String endpointUrl, String advertiseIp, int port) {
            this.endpointUrl = endpointUrl;
            this.advertiseIp = advertiseIp;
            this.port = port;
        }
    }

    static String buildCmxmmVListEndpointUrl(String host) {
        if (host == null || host.isEmpty()) return CMXMM_ENDPOINT;
        String normalized = normalizeStrictIpv4(host);
        if (normalized == null) return null;
        return "http://" + normalized + ":" + CMXMM_PORT + "/";
    }

    static VListTarget resolveVListTarget(String place, String eth0Ip, String lobbyIp, int videoPort) {
        if ("front".equals(place)) {
            return new VListTarget(CMXMM_ENDPOINT, "127.0.0.1", videoPort);
        }
        if ("lobby".equals(place)) {
            String advertiseIp = normalizeStrictIpv4(eth0Ip);
            String endpointHost = normalizeAndValidateLobbyPhoneIp(lobbyIp, advertiseIp);
            if (endpointHost == null || advertiseIp == null) return null;
            String url = buildCmxmmVListEndpointUrl(endpointHost);
            if (url == null) return null;
            return new VListTarget(url, advertiseIp, videoPort);
        }
        return null;
    }

    private void submitCmxmmTask(Runnable task) {
        if (cmxmmExec.isShutdown()) return;
        try {
            cmxmmExec.execute(task);
        } catch (RejectedExecutionException ignored) {
        }
    }

    private void registerVListIfActiveLocked() {
        if (silentDoorWake) return;
        if (!"front".equals(activePlace) && !"lobby".equals(activePlace)) return;
        if (vListRegistered) return;
        String lobbyIp = "lobby".equals(activePlace) ? activeLobbyRemoteIp : "";
        final VListTarget target = resolveVListTarget(activePlace, eth0Ip, lobbyIp, VIDEO_RTP_PORT);
        if (target == null) {
            Log.w(TAG, "VList register skipped: invalid target place=" + activePlace
                    + " eth0=" + eth0Ip + " lobby=" + lobbyIp);
            return;
        }
        vListRegistered = true;
        vListTargetIp = target.advertiseIp;
        vListTargetPort = target.port;
        vListEndpointUrl = target.endpointUrl;
        vListLobbyReregisterDone = false;
        final int expectedSeq = sessionSeq;
        submitCmxmmTask(new Runnable() {
            @Override
            public void run() {
                synchronized (sipLock) {
                    if (!running || sessionSeq != expectedSeq
                            || callState == CallState.IDLE || silentDoorWake) {
                        return;
                    }
                }
                callCmxmmVList(true, target.endpointUrl, target.advertiseIp, target.port);
            }
        });
        if ("lobby".equals(activePlace) || "front".equals(activePlace)) {
            scheduleLobbyVListReregisterCheck(sessionSeq);
        }
    }

    private void scheduleVListEnsureCheck(final int sessionToken, final long delayMs, final long baselineVideoRx) {
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    Thread.sleep(delayMs);
                } catch (InterruptedException e) {
                    return;
                }
                synchronized (sipLock) {
                    boolean streamState = callState == CallState.ACTIVE || callState == CallState.INCOMING_RINGING;
                    boolean shouldRetry = running
                            && sessionSeq == sessionToken
                            && streamState
                            && !silentDoorWake
                            && ("lobby".equals(activePlace) || "front".equals(activePlace))
                            && vListRegistered
                            && videoRxPackets.get() <= baselineVideoRx;
                    if (!shouldRetry) return;
                    final String url = vListEndpointUrl;
                    final String ip = vListTargetIp;
                    final int port = vListTargetPort;
                    Log.i(TAG, "Video RX unchanged (" + baselineVideoRx + ") after " + delayMs
                            + "ms (" + activePlace + "); pushing VList again (seq=" + sessionToken + ")");
                    submitCmxmmTask(new Runnable() {
                        @Override
                        public void run() {
                            synchronized (sipLock) {
                                if (!running || sessionSeq != sessionToken
                                        || callState == CallState.IDLE || silentDoorWake) {
                                    return;
                                }
                            }
                            callCmxmmVList(true, url, ip, port);
                        }
                    });
                }
            }
        }, "IntercomVListEnsure");
        t.setDaemon(true);
        t.start();
    }

    private void scheduleLobbyVListReregisterCheck(final int sessionToken) {
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    Thread.sleep(LOBBY_VLIST_RECHECK_DELAY_MS);
                } catch (InterruptedException e) {
                    return;
                }
                synchronized (sipLock) {
                    boolean streamState = callState == CallState.ACTIVE || callState == CallState.INCOMING_RINGING;
                    boolean shouldRetry = running
                            && sessionSeq == sessionToken
                            && streamState
                            && !silentDoorWake
                            && ("lobby".equals(activePlace) || "front".equals(activePlace))
                            && vListRegistered
                            && !vListLobbyReregisterDone
                            && videoRxPackets.get() == 0L;
                    if (!shouldRetry) return;
                    vListLobbyReregisterDone = true;
                    final String url = vListEndpointUrl;
                    final String ip = vListTargetIp;
                    final int port = vListTargetPort;
                    Log.i(TAG, "Video RX still 0 after " + LOBBY_VLIST_RECHECK_DELAY_MS
                            + "ms (" + activePlace + "); re-registering VList once (seq=" + sessionToken + ")");
                    submitCmxmmTask(new Runnable() {
                        @Override
                        public void run() {
                            synchronized (sipLock) {
                                if (!running || sessionSeq != sessionToken
                                        || callState == CallState.IDLE || silentDoorWake) {
                                    return;
                                }
                            }
                            callCmxmmVList(true, url, ip, port);
                        }
                    });
                }
            }
        }, "IntercomVListRecheck");
        t.setDaemon(true);
        t.start();
    }

    private void unregisterVListIfNeededLocked() {
        if (vListRegistered) {
            final String ip = vListTargetIp;
            final int port = vListTargetPort;
            final String url = vListEndpointUrl.isEmpty() ? CMXMM_ENDPOINT : vListEndpointUrl;
            vListRegistered = false;
            vListTargetIp = "";
            vListEndpointUrl = "";
            submitCmxmmTask(new Runnable() {
                @Override
                public void run() {
                    callCmxmmVList(false, url, ip, port);
                }
            });
        }
    }

    private static String normalizeStrictIpv4(String ip) {
        if (ip == null || ip.isEmpty()) return null;
        for (int i = 0; i < ip.length(); i++) {
            if (Character.isWhitespace(ip.charAt(i))) return null;
        }
        String[] parts = ip.split("\\.", -1);
        if (parts.length != 4) return null;
        int[] octets = new int[4];
        for (int i = 0; i < 4; i++) {
            String p = parts[i];
            if (p.isEmpty() || p.length() > 3) return null;
            if (p.length() > 1 && p.charAt(0) == '0') return null;
            for (int j = 0; j < p.length(); j++) {
                char ch = p.charAt(j);
                if (ch < '0' || ch > '9') return null;
            }
            try {
                octets[i] = Integer.parseInt(p);
            } catch (NumberFormatException e) {
                return null;
            }
            if (octets[i] < 0 || octets[i] > 255) return null;
        }
        return octets[0] + "." + octets[1] + "." + octets[2] + "." + octets[3];
    }

    static String normalizeAndValidateLobbyPhoneIp(String ip, String selfEth0Ip) {
        String normalized = normalizeStrictIpv4(ip);
        if (normalized == null) return null;
        if (!normalized.startsWith("10.")) return null;
        if ("10.0.0.1".equals(normalized) || "10.0.0.2".equals(normalized)) return null;
        String normSelf = normalizeStrictIpv4(selfEth0Ip != null ? selfEth0Ip.trim() : null);
        if (normSelf != null && normalized.equals(normSelf)) {
            return null;
        }
        return normalized;
    }

    static boolean isValidLobbyPhoneIp(String ip, String selfEth0Ip) {
        return normalizeAndValidateLobbyPhoneIp(ip, selfEth0Ip) != null;
    }

    static boolean isValidLobbyPhoneIp(String ip) {
        return isValidLobbyPhoneIp(ip, null);
    }

    private static String extractDisplayName(String fromHdr) {
        if (fromHdr == null) return "";
        String s = fromHdr.trim();
        if (s.toLowerCase(Locale.US).startsWith("from:")) {
            s = s.substring(5).trim();
        }
        int lt = s.indexOf('<');
        if (lt < 0) return "";
        String name = s.substring(0, lt).trim();
        if (name.length() >= 2 && name.startsWith("\"") && name.endsWith("\"")) {
            name = name.substring(1, name.length() - 1).trim();
        }
        return name;
    }

    private static boolean containsLobbyKeyword(String value) {
        if (value == null || value.isEmpty()) return false;
        String lower = value.toLowerCase(Locale.US);
        return lower.contains("lobby") || lower.contains("kiosk") || lower.contains("cap");
    }

    static String classifyIncomingPlace(String fromHdr, String fromUser, String remoteIp, String selfEth0Ip) {
        String user = fromUser != null ? fromUser.trim() : "";
        if (user.matches("^8\\d{2}$")) {
            return "lobby";
        }
        if (containsLobbyKeyword(user)) {
            return "lobby";
        }
        String displayName = extractDisplayName(fromHdr);
        if (containsLobbyKeyword(displayName)) {
            return "lobby";
        }
        return "front";
    }

    static boolean isVerifiedLobbyIpForCredentials(String candidateHost, String activeIp,
                                                   String recentIp, long recentAtMs,
                                                   long nowMs, long maxAgeMs) {
        if (candidateHost == null || candidateHost.isEmpty()) return false;
        if (activeIp != null && !activeIp.isEmpty() && candidateHost.equals(activeIp)) {
            return true;
        }
        if (recentIp != null && !recentIp.isEmpty() && recentAtMs > 0L
                && candidateHost.equals(recentIp) && (nowMs - recentAtMs) >= 0L
                && (nowMs - recentAtMs) <= maxAgeMs) {
            return true;
        }
        return false;
    }

    private static String extractSipUriHost(String hdr) {
        String uri = extractUri(hdr);
        if (uri.isEmpty()) return "";
        String lower = uri.toLowerCase(Locale.US);
        int start = 0;
        if (lower.startsWith("sip:")) {
            start = 4;
        } else if (lower.startsWith("sips:")) {
            start = 5;
        }
        int at = uri.indexOf('@', start);
        if (at >= 0) {
            start = at + 1;
        }
        String hostPart = uri.substring(start);
        int semi = hostPart.indexOf(';');
        if (semi >= 0) hostPart = hostPart.substring(0, semi);
        int q = hostPart.indexOf('?');
        if (q >= 0) hostPart = hostPart.substring(0, q);
        int colon = hostPart.indexOf(':');
        if (colon >= 0) hostPart = hostPart.substring(0, colon);
        return hostPart.trim();
    }

    private static String extractViaHost(String viaHdr) {
        if (viaHdr == null) return "";
        String s = viaHdr.trim();
        int sp = s.indexOf(' ');
        if (sp < 0) return "";
        String rest = s.substring(sp + 1).trim();
        int semi = rest.indexOf(';');
        if (semi >= 0) rest = rest.substring(0, semi);
        int ws = rest.indexOf(' ');
        if (ws >= 0) rest = rest.substring(0, ws);
        int colon = rest.indexOf(':');
        if (colon >= 0) rest = rest.substring(0, colon);
        return rest.trim();
    }

    static String extractLobbyIpFromSipMessage(String contactHdr, List<String> viaHeaders,
                                                String fromHdr, String remoteMediaIp, String selfEth0Ip) {
        String contactIp = normalizeAndValidateLobbyPhoneIp(extractSipUriHost(contactHdr), selfEth0Ip);
        if (contactIp != null) {
            return contactIp;
        }
        String mediaIp = normalizeAndValidateLobbyPhoneIp(remoteMediaIp, selfEth0Ip);
        if (mediaIp != null) {
            return mediaIp;
        }
        if (viaHeaders != null) {
            for (int i = 1; i < viaHeaders.size(); i++) {
                String viaIp = normalizeAndValidateLobbyPhoneIp(extractViaHost(viaHeaders.get(i)), selfEth0Ip);
                if (viaIp != null) {
                    return viaIp;
                }
            }
            if (!viaHeaders.isEmpty()) {
                String via0Ip = normalizeAndValidateLobbyPhoneIp(extractViaHost(viaHeaders.get(0)), selfEth0Ip);
                if (via0Ip != null) {
                    return via0Ip;
                }
            }
        }
        String fromIp = normalizeAndValidateLobbyPhoneIp(extractSipUriHost(fromHdr), selfEth0Ip);
        if (fromIp != null) {
            return fromIp;
        }
        return "";
    }

    public String getLobbyIpForOpen(boolean preferFreshCall, long minCapturedAtMs, long maxAgeMs) {
        String active = activeLobbyRemoteIp;
        if (active != null && !active.isEmpty()) {
            return active;
        }
        String recent = lastLobbyRemoteIp;
        long at = lastLobbyRemoteIpAtMs;
        if (recent == null || recent.isEmpty() || at <= 0L) {
            return "";
        }
        if ((System.currentTimeMillis() - at) > maxAgeMs) {
            return "";
        }
        if (preferFreshCall && at < minCapturedAtMs) {
            return "";
        }
        return recent;
    }

    public String getActiveOrRecentLobbyIp(long maxAgeMs) {
        return getLobbyIpForOpen(false, 0L, maxAgeMs);
    }

    static String buildLobbyDoorOpenSoapXml(int dtmfCode) {
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
                + "<SOAP-ENV:Envelope xmlns:SOAP-ENV=\"http://schemas.xmlsoap.org/soap/envelope/\" "
                + "xmlns:SOAP-ENC=\"http://schemas.xmlsoap.org/soap/encoding/\" "
                + "xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\" "
                + "xmlns:xsd=\"http://www.w3.org/2001/XMLSchema\" "
                + "xmlns:ns5=\"urn:clbs\">"
                + "<SOAP-ENV:Body SOAP-ENV:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\">"
                + "<ns5:setOutOfBandDoorOpen><in xsi:type=\"xsd:int\">" + dtmfCode
                + "</in></ns5:setOutOfBandDoorOpen>"
                + "</SOAP-ENV:Body></SOAP-ENV:Envelope>";
    }

    static final class DoorOpenSoapResult {
        final boolean success;
        final String failureReason;
        final int httpCode;

        DoorOpenSoapResult(boolean success, String failureReason, int httpCode) {
            this.success = success;
            this.failureReason = failureReason == null ? "" : failureReason;
            this.httpCode = httpCode;
        }
    }

    static String sanitizeSoapErrorText(String text, int maxLen) {
        if (text == null || maxLen <= 0) return "";
        StringBuilder sb = new StringBuilder();
        boolean lastSpace = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\n' || c == '\r' || c == '\t') c = ' ';
            if (c < 0x20 || (c >= 0x7F && c <= 0x9F)) continue;
            if (c == '<' || c == '>') c = ' ';
            if (Character.isWhitespace(c)) {
                if (sb.length() == 0 || lastSpace) continue;
                sb.append(' ');
                lastSpace = true;
            } else {
                sb.append(c);
                lastSpace = false;
            }
        }
        String clean = sb.toString().trim();
        if (clean.length() > maxLen) {
            if (maxLen <= 3) {
                int cut = maxLen;
                if (cut > 0 && Character.isHighSurrogate(clean.charAt(cut - 1))) {
                    cut--;
                }
                return clean.substring(0, cut);
            }
            int cut = maxLen - 3;
            if (cut > 0 && Character.isHighSurrogate(clean.charAt(cut - 1))) {
                cut--;
            }
            return clean.substring(0, cut) + "...";
        }
        return clean;
    }

    static String capSoapErrorReason(String reason, int maxLen) {
        if (reason == null || maxLen <= 0) return "";
        return sanitizeSoapErrorText(reason, maxLen);
    }

    private static final class SoapFaultInfo {
        final String code;
        final String faultString;

        SoapFaultInfo(String code, String faultString) {
            this.code = code == null ? "" : code;
            this.faultString = faultString == null ? "" : faultString;
        }

        String formatReason() {
            if (code.isEmpty() && faultString.isEmpty()) return "SOAP Fault";
            if (code.isEmpty()) return "SOAP Fault: " + faultString;
            if (faultString.isEmpty()) return "SOAP Fault " + code;
            return "SOAP Fault " + code + ": " + faultString;
        }
    }

    private static void trySetXmlFeature(DocumentBuilderFactory factory, String feature, boolean value) {
        try {
            factory.setFeature(feature, value);
        } catch (Exception ignored) {
        }
    }

    private static Document parseSoapXmlSecure(String body) {
        if (body == null) return null;
        String trimmed = body.trim();
        if (trimmed.isEmpty()) return null;
        if (trimmed.toLowerCase(Locale.US).contains("<!doctype")) return null;
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            trySetXmlFeature(factory, "http://apache.org/xml/features/disallow-doctype-decl", true);
            trySetXmlFeature(factory, "http://xml.org/sax/features/external-general-entities", false);
            trySetXmlFeature(factory, "http://xml.org/sax/features/external-parameter-entities", false);
            trySetXmlFeature(factory, "http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
            try {
                factory.setXIncludeAware(false);
            } catch (Exception ignored) {
            }
            try {
                factory.setExpandEntityReferences(false);
            } catch (Exception ignored) {
            }
            DocumentBuilder builder = factory.newDocumentBuilder();
            builder.setEntityResolver(new EntityResolver() {
                @Override
                public InputSource resolveEntity(String publicId, String systemId) {
                    return new InputSource(new StringReader(""));
                }
            });
            builder.setErrorHandler(new ErrorHandler() {
                @Override
                public void warning(SAXParseException e) throws SAXException {
                    throw e;
                }

                @Override
                public void error(SAXParseException e) throws SAXException {
                    throw e;
                }

                @Override
                public void fatalError(SAXParseException e) throws SAXException {
                    throw e;
                }
            });
            return builder.parse(new InputSource(new StringReader(trimmed)));
        } catch (Exception e) {
            return null;
        }
    }

    private static String localNameOf(Element el) {
        String local = el.getLocalName();
        if (local != null && !local.isEmpty()) return local;
        String name = el.getNodeName();
        int colon = name.indexOf(':');
        return colon >= 0 ? name.substring(colon + 1) : name;
    }

    private static Element findElement(Node node, String wantedLocalName, boolean includeSelf) {
        if (node == null) return null;
        if (includeSelf && node.getNodeType() == Node.ELEMENT_NODE) {
            Element el = (Element) node;
            if (wantedLocalName.equals(localNameOf(el))) return el;
        }
        NodeList children = node.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node child = children.item(i);
            if (child.getNodeType() != Node.ELEMENT_NODE) continue;
            Element found = findElement(child, wantedLocalName, true);
            if (found != null) return found;
        }
        return null;
    }

    private static String extractSanitizedText(Element el) {
        if (el == null) return "";
        String text = el.getTextContent();
        if (text == null) return "";
        return sanitizeSoapErrorText(text, SOAP_FAULT_FIELD_MAX);
    }

    private static SoapFaultInfo parseSoapFault(String body) {
        Document document = parseSoapXmlSecure(body);
        if (document == null) return null;
        Element fault = findElement(document.getDocumentElement(), "Fault", true);
        if (fault == null) return null;
        String code = extractSanitizedText(findElement(fault, "faultcode", false));
        String faultString = extractSanitizedText(findElement(fault, "faultstring", false));
        if (code.isEmpty() && faultString.isEmpty()) {
            Element codeEl = findElement(fault, "Code", false);
            if (codeEl != null) {
                code = extractSanitizedText(findElement(codeEl, "Value", false));
            }
            Element reasonEl = findElement(fault, "Reason", false);
            if (reasonEl != null) {
                faultString = extractSanitizedText(findElement(reasonEl, "Text", false));
            }
        }
        return new SoapFaultInfo(code, faultString);
    }

    static DoorOpenSoapResult classifyLobbyDoorOpenResponse(int httpCode, String responseBody) {
        SoapFaultInfo fault = parseSoapFault(responseBody);
        if (httpCode == 200 && fault == null) {
            if (responseBody != null && !responseBody.trim().isEmpty()
                    && parseSoapXmlSecure(responseBody) == null) {
                return new DoorOpenSoapResult(false, "HTTP 200 잘못된 SOAP XML", httpCode);
            }
            return new DoorOpenSoapResult(true, "", httpCode);
        }
        String reason = "HTTP " + httpCode;
        if (fault != null) {
            reason += " " + fault.formatReason();
        }
        reason = capSoapErrorReason(reason, SOAP_ERROR_REASON_MAX);
        return new DoorOpenSoapResult(false, reason, httpCode);
    }

    static boolean isLobbyDoorOpenSoapSuccess(int httpCode, String responseBody) {
        return classifyLobbyDoorOpenResponse(httpCode, responseBody).success;
    }

    static String formatLobbyDoorOpenFailureLog(String timestamp, String lobbyIp, String detail) {
        String reason = (detail == null || detail.trim().isEmpty())
                ? DOOR_OPEN_PENDING_FAILURE : detail.trim();
        return timestamp + " 공동현관 열기 실패 (SIP " + lobbyIp + " " + reason + ")";
    }

    interface LobbyPinStore {
        String getPin(String lobbyIp);
        void savePin(String lobbyIp, String spkiSha256Hex);
    }

    static final HostnameVerifier LOBBY_HOSTNAME_VERIFIER = new HostnameVerifier() {
        @Override
        public boolean verify(String hostname, SSLSession session) {
            if (hostname == null || session == null) return false;
            String peerHost = session.getPeerHost();
            return peerHost != null && hostname.equals(peerHost);
        }
    };

    static byte[] computeSpkiSha256(X509Certificate cert) throws CertificateException {
        if (cert == null) {
            throw new CertificateException("Missing lobby leaf certificate");
        }
        PublicKey pubKey = cert.getPublicKey();
        if (pubKey == null) {
            throw new CertificateException("Missing lobby certificate public key");
        }
        String alg = pubKey.getAlgorithm();
        if (alg == null || (!"RSA".equalsIgnoreCase(alg) && !"EC".equalsIgnoreCase(alg))) {
            throw new CertificateException("Unsupported lobby certificate key algorithm: " + alg);
        }
        byte[] spki = pubKey.getEncoded();
        if (spki == null || spki.length == 0) {
            throw new CertificateException("Empty lobby certificate SPKI");
        }
        try {
            return MessageDigest.getInstance("SHA-256").digest(spki);
        } catch (Exception e) {
            throw new CertificateException("Failed to hash lobby certificate SPKI", e);
        }
    }

    private static String toHexLower(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (int i = 0; i < bytes.length; i++) {
            sb.append(String.format(Locale.US, "%02x", Integer.valueOf(bytes[i] & 0xFF)));
        }
        return sb.toString();
    }

    private static byte[] fromHexStrict(String hex) {
        if (hex == null) return null;
        String h = hex.trim().toLowerCase(Locale.US);
        if (!h.matches("^[0-9a-f]{64}$")) return null;
        byte[] out = new byte[32];
        for (int i = 0; i < 32; i++) {
            out[i] = (byte) Integer.parseInt(h.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }

    static void verifyOrPinLobbyCert(String lobbyIp, X509Certificate[] chain, LobbyPinStore pinStore)
            throws CertificateException {
        if (chain == null || chain.length == 0 || chain[0] == null) {
            throw new CertificateException("Empty lobby certificate chain for " + lobbyIp);
        }
        if (pinStore == null) {
            throw new CertificateException("Missing lobby pin store for " + lobbyIp);
        }
        byte[] presentedDigest = computeSpkiSha256(chain[0]);
        String existingHex = pinStore.getPin(lobbyIp);
        if (existingHex == null || existingHex.trim().isEmpty()) {
            pinStore.savePin(lobbyIp, toHexLower(presentedDigest));
            Log.i(TAG, "Pinned TOFU SPKI SHA-256 for lobby " + lobbyIp);
            return;
        }
        byte[] expectedDigest = fromHexStrict(existingHex);
        if (expectedDigest == null || !MessageDigest.isEqual(expectedDigest, presentedDigest)) {
            throw new CertificateException("Lobby certificate SPKI pin mismatch for " + lobbyIp);
        }
    }

    static SSLSocketFactory createLobbySslSocketFactory(String expectedHost) throws Exception {
        return createLobbySslSocketFactory(expectedHost, null);
    }

    // The embedded apartment lobby device (10.x.x.x:29752) uses a self-signed certificate.
    // Enforce strict per-lobby-IP SPKI SHA-256 Trust-On-First-Use (TOFU) pinning (fail closed otherwise).
    static SSLSocketFactory createLobbySslSocketFactory(
            final String expectedHost, final LobbyPinStore pinStore) throws Exception {
        if (!isValidLobbyPhoneIp(expectedHost)) {
            throw new IllegalArgumentException("Refusing pinned TLS for non-lobby host");
        }
        TrustManager[] tofuManagers = new TrustManager[]{
                new X509TrustManager() {
                    @Override
                    public X509Certificate[] getAcceptedIssuers() {
                        return new X509Certificate[0];
                    }

                    @Override
                    public void checkClientTrusted(X509Certificate[] chain, String authType)
                            throws CertificateException {
                        throw new CertificateException("Client certificates not supported");
                    }

                    @Override
                    public void checkServerTrusted(X509Certificate[] chain, String authType)
                            throws CertificateException {
                        verifyOrPinLobbyCert(expectedHost, chain, pinStore);
                    }
                }
        };
        SSLContext sc = SSLContext.getInstance("TLS");
        sc.init(null, tofuManagers, new SecureRandom());
        return sc.getSocketFactory();
    }

    static String buildBasicAuthHeader(String user, String pass) {
        if (user == null || user.trim().isEmpty()) return null;
        String raw = user.trim() + ":" + (pass == null ? "" : pass);
        try {
            return "Basic " + Base64.encodeToString(raw.getBytes("UTF-8"), Base64.NO_WRAP);
        } catch (Exception e) {
            return null;
        }
    }

    static DoorOpenSoapResult sendLobbyDoorOpenSoapOnceDetailed(
            String endpointUrl, final String expectedHost, int dtmfCode) {
        return sendLobbyDoorOpenSoapOnceDetailed(endpointUrl, expectedHost, dtmfCode, null);
    }

    private static int remainingTimeoutMs(long deadlineNs, int maxMs, String timeoutMsg)
            throws SocketTimeoutException {
        long remainingNs = deadlineNs - System.nanoTime();
        if (remainingNs <= 0L) {
            throw new SocketTimeoutException(timeoutMsg);
        }
        return (int) Math.min(maxMs, Math.max(1L, (remainingNs + 999_999L) / 1_000_000L));
    }

    static String resolveLobbyBasicAuthHeader(Config config, String host,
                                              String activeIp, String recentIp,
                                              long recentAtMs, long nowMs, long maxAgeMs) {
        if (config == null || !config.isAllowedLobbyHost(host)) {
            return null;
        }
        if (!isVerifiedLobbyIpForCredentials(host, activeIp, recentIp, recentAtMs, nowMs, maxAgeMs)) {
            return null;
        }
        return buildBasicAuthHeader(config.lobbySoapUser, config.lobbySoapPass);
    }

    static DoorOpenSoapResult sendLobbyDoorOpenSoapOnceDetailed(
            String endpointUrl, final String expectedHost, int dtmfCode, String basicAuthHeader) {
        return sendLobbyDoorOpenSoapOnceDetailed(endpointUrl, expectedHost, dtmfCode, basicAuthHeader, null);
    }

    static DoorOpenSoapResult sendLobbyDoorOpenSoapOnceDetailed(
            String endpointUrl, final String expectedHost, int dtmfCode,
            String basicAuthHeader, LobbyPinStore pinStore) {
        Socket rawSocket = null;
        Socket activeSocket = null;
        try {
            URL url = new URL(endpointUrl);
            String protocol = url.getProtocol();
            String urlHost = url.getHost();
            boolean isHttps = "https".equalsIgnoreCase(protocol);
            if (isHttps) {
                if (!isValidLobbyPhoneIp(expectedHost)) {
                    String detail = "TLS 비공인 로비 호스트 거부";
                    Log.w(TAG, "Lobby SOAP TLS rejected (" + endpointUrl + "): " + detail);
                    return new DoorOpenSoapResult(false, detail, -1);
                }
                if (!expectedHost.equals(urlHost) || url.getUserInfo() != null) {
                    String detail = "요청 호스트 불일치 거부";
                    Log.w(TAG, "Lobby SOAP URL rejected (" + endpointUrl + "): " + detail);
                    return new DoorOpenSoapResult(false, detail, -1);
                }
            } else if ("http".equalsIgnoreCase(protocol)) {
                if (!"127.0.0.1".equals(expectedHost)
                        || !"127.0.0.1".equals(urlHost)
                        || url.getUserInfo() != null) {
                    String detail = "비암호화 HTTP 호스트 거부";
                    Log.w(TAG, "Lobby SOAP HTTP rejected (" + endpointUrl + "): " + detail);
                    return new DoorOpenSoapResult(false, detail, -1);
                }
            } else {
                String detail = "지원하지 않는 프로토콜 거부";
                Log.w(TAG, "Lobby SOAP protocol rejected (" + endpointUrl + "): " + detail);
                return new DoorOpenSoapResult(false, detail, -1);
            }
            int port = url.getPort() == -1 ? (isHttps ? 443 : 80) : url.getPort();
            if (port < 1 || port > 65535) {
                return new DoorOpenSoapResult(false, "유효하지 않은 포트", -1);
            }
            String path = (url.getPath() == null || url.getPath().isEmpty()) ? "/" : url.getPath();
            String query = url.getQuery();
            String requestTarget = (query == null || query.isEmpty()) ? path : (path + "?" + query);
            if (!requestTarget.startsWith("/") || hasHttpControlOrWhitespace(requestTarget)) {
                return new DoorOpenSoapResult(false, "유효하지 않은 요청 경로", -1);
            }

            long attemptDeadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(LOBBY_SOAP_TIMEOUT_MS);
            rawSocket = new Socket();
            rawSocket.connect(
                    new InetSocketAddress(InetAddress.getByName(urlHost), port),
                    remainingTimeoutMs(attemptDeadlineNs, LOBBY_SOAP_TIMEOUT_MS, "응답 시간 초과"));
            activeSocket = rawSocket;
            if (isHttps) {
                SSLSocketFactory sslFactory = createLobbySslSocketFactory(expectedHost, pinStore);
                SSLSocket ssl = (SSLSocket) sslFactory.createSocket(rawSocket, expectedHost, port, true);
                activeSocket = ssl;
                ssl.setSoTimeout(remainingTimeoutMs(attemptDeadlineNs, LOBBY_SOAP_TIMEOUT_MS, "응답 시간 초과"));
                ssl.startHandshake();
                if (!LOBBY_HOSTNAME_VERIFIER.verify(expectedHost, ssl.getSession())) {
                    throw new javax.net.ssl.SSLPeerUnverifiedException("TLS peer host mismatch");
                }
            } else {
                activeSocket.setSoTimeout(remainingTimeoutMs(attemptDeadlineNs, LOBBY_SOAP_TIMEOUT_MS, "응답 시간 초과"));
            }

            byte[] bytes = buildLobbyDoorOpenSoapXml(dtmfCode).getBytes("UTF-8");
            int defaultPort = isHttps ? 443 : 80;
            String hostHeader = (port == defaultPort) ? urlHost : (urlHost + ":" + port);
            StringBuilder reqHeaders = new StringBuilder();
            reqHeaders.append("POST ").append(requestTarget).append(" HTTP/1.1\r\n")
                    .append("Host: ").append(hostHeader).append("\r\n")
                    .append("Content-Type: text/xml; charset=utf-8\r\n")
                    .append("SOAPAction: \"\"\r\n")
                    .append("User-Agent: gSOAP/2.8\r\n");
            if (basicAuthHeader != null && !basicAuthHeader.isEmpty()) {
                reqHeaders.append("Authorization: ").append(basicAuthHeader).append("\r\n");
            }
            reqHeaders.append("Content-Length: ").append(bytes.length).append("\r\n")
                    .append("Connection: close\r\n\r\n");

            OutputStream os = activeSocket.getOutputStream();
            os.write(reqHeaders.toString().getBytes("UTF-8"));
            os.write(bytes);
            os.flush();

            InputStream is = activeSocket.getInputStream();
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[1024];
            int headerEnd = -1;
            int contentLength = -1;
            int expectedTotal = -1;
            while (baos.size() < LOBBY_SOAP_MAX_RESPONSE_BYTES) {
                activeSocket.setSoTimeout(remainingTimeoutMs(attemptDeadlineNs, LOBBY_SOAP_TIMEOUT_MS, "응답 시간 초과"));
                int maxToRead = LOBBY_SOAP_MAX_RESPONSE_BYTES - baos.size();
                if (expectedTotal >= 0) {
                    int left = expectedTotal - baos.size();
                    if (left <= 0) break;
                    maxToRead = Math.min(maxToRead, left);
                }
                int n = is.read(buf, 0, Math.min(buf.length, maxToRead));
                if (n <= 0) break;
                baos.write(buf, 0, n);
                byte[] current = baos.toByteArray();
                if (headerEnd < 0) {
                    headerEnd = findHeaderEnd(current);
                    if (headerEnd >= 0) {
                        String headerBlock = new String(current, 0, headerEnd, "ISO-8859-1");
                        contentLength = parseContentLengthHeader(headerBlock, headerEnd, LOBBY_SOAP_MAX_RESPONSE_BYTES);
                        if (contentLength == -2) {
                            int badCode = parseHttpStatusCode(headerBlock.split("\n", 2)[0].trim());
                            Log.w(TAG, "Lobby door open SOAP invalid framing (" + endpointUrl + ")");
                            return new DoorOpenSoapResult(false, "응답 크기 초과", badCode);
                        }
                        if (contentLength >= 0) {
                            expectedTotal = headerEnd + contentLength;
                            if (current.length >= expectedTotal) break;
                        }
                    }
                } else if (expectedTotal >= 0 && current.length >= expectedTotal) {
                    break;
                }
            }
            if (headerEnd < 0) {
                throw new SocketTimeoutException("응답 시간 초과");
            }
            if (expectedTotal >= 0 && baos.size() < expectedTotal) {
                throw new SocketTimeoutException("응답 시간 초과");
            }
            if (contentLength == -1 && baos.size() >= LOBBY_SOAP_MAX_RESPONSE_BYTES) {
                activeSocket.setSoTimeout(remainingTimeoutMs(attemptDeadlineNs, LOBBY_SOAP_TIMEOUT_MS, "응답 시간 초과"));
                if (is.read() != -1) {
                    Log.w(TAG, "Lobby door open SOAP response exceeded cap (" + endpointUrl + ")");
                    return new DoorOpenSoapResult(false, "응답 크기 초과", -1);
                }
            }
            byte[] allBytes = baos.toByteArray();
            String headerBlock = new String(allBytes, 0, headerEnd, "ISO-8859-1");
            int lineEnd = headerBlock.indexOf('\n');
            String statusLine = lineEnd >= 0 ? headerBlock.substring(0, lineEnd).trim() : headerBlock.trim();
            int code = parseHttpStatusCode(statusLine);
            int bodyAvail = allBytes.length - headerEnd;
            int bodyLen = (contentLength >= 0) ? Math.min(contentLength, bodyAvail) : bodyAvail;
            String respBody = bodyLen > 0
                    ? new String(allBytes, headerEnd, bodyLen, "UTF-8")
                    : "";
            DoorOpenSoapResult result = classifyLobbyDoorOpenResponse(code, respBody);
            if (!result.success) {
                Log.w(TAG, "Lobby door open SOAP failed (" + endpointUrl + "): " + result.failureReason);
            }
            return result;
        } catch (SocketTimeoutException te) {
            String detail = "응답 시간 초과 (SocketTimeoutException)";
            Log.w(TAG, "Lobby SOAP timeout (" + endpointUrl + "): " + detail);
            return new DoorOpenSoapResult(false, detail, -1);
        } catch (Exception e) {
            String detail = "요청 예외: " + e.getClass().getSimpleName();
            if (e.getMessage() != null && !e.getMessage().isEmpty()) {
                detail += " (" + sanitizeSoapErrorText(e.getMessage(), 80) + ")";
            }
            detail = capSoapErrorReason(detail, SOAP_ERROR_REASON_MAX);
            Log.w(TAG, "Lobby SOAP request failed (" + endpointUrl + "): " + detail);
            return new DoorOpenSoapResult(false, detail, -1);
        } finally {
            if (activeSocket != null) {
                try { activeSocket.close(); } catch (Exception ignored) {}
            } else if (rawSocket != null) {
                try { rawSocket.close(); } catch (Exception ignored) {}
            }
        }
    }

    static boolean sendLobbyDoorOpenSoapOnce(String endpointUrl, final String expectedHost, int dtmfCode) {
        return sendLobbyDoorOpenSoapOnceDetailed(endpointUrl, expectedHost, dtmfCode).success;
    }

    static DoorOpenSoapResult sendLobbyDoorOpenSoapWithRetryDetailed(
            String endpointUrl, final String expectedHost, int dtmfCode) {
        return sendLobbyDoorOpenSoapWithRetryDetailed(endpointUrl, expectedHost, dtmfCode, null);
    }

    static DoorOpenSoapResult sendLobbyDoorOpenSoapWithRetryDetailed(
            String endpointUrl, final String expectedHost, int dtmfCode, String basicAuthHeader) {
        return sendLobbyDoorOpenSoapWithRetryDetailed(endpointUrl, expectedHost, dtmfCode, basicAuthHeader, null);
    }

    static DoorOpenSoapResult sendLobbyDoorOpenSoapWithRetryDetailed(
            String endpointUrl, final String expectedHost, int dtmfCode,
            String basicAuthHeader, LobbyPinStore pinStore) {
        DoorOpenSoapResult last = new DoorOpenSoapResult(false, DOOR_OPEN_PENDING_FAILURE, -1);
        for (int attempt = 1; attempt <= 2; attempt++) {
            last = sendLobbyDoorOpenSoapOnceDetailed(endpointUrl, expectedHost, dtmfCode, basicAuthHeader, pinStore);
            if (last.success) {
                return last;
            }
            if (attempt == 1) {
                try {
                    Thread.sleep(500L);
                } catch (InterruptedException ignored) {
                    break;
                }
            }
        }
        return last;
    }

    static boolean sendLobbyDoorOpenSoapWithRetry(String endpointUrl, final String expectedHost, int dtmfCode) {
        return sendLobbyDoorOpenSoapWithRetryDetailed(endpointUrl, expectedHost, dtmfCode).success;
    }

    public String getLastLobbyDoorOpenFailure() {
        return lastLobbyDoorOpenFailure;
    }

    public boolean sendSipLobbyDoorOpen(String lobbyIp) {
        lastLobbyDoorOpenFailure = "";
        String localEth0 = eth0Ip;
        if (normalizeStrictIpv4(localEth0) == null) {
            lastLobbyDoorOpenFailure = "유효하지 않은 eth0 IP";
            Log.w(TAG, "Rejected lobby door open: eth0 IP unavailable");
            return false;
        }
        String host = normalizeAndValidateLobbyPhoneIp(lobbyIp, localEth0);
        if (host == null) {
            lastLobbyDoorOpenFailure = "유효하지 않은 로비 IP: " + sanitizeSoapErrorText(lobbyIp, 40);
            Log.w(TAG, "Rejected invalid lobby phone IP: " + sanitizeSoapErrorText(lobbyIp, 40));
            return false;
        }
        long nowMs = System.currentTimeMillis();
        if (!isVerifiedLobbyIpForCredentials(host, activeLobbyRemoteIp, lastLobbyRemoteIp,
                lastLobbyRemoteIpAtMs, nowMs, LOBBY_RECENT_IP_MAX_AGE_MS)) {
            lastLobbyDoorOpenFailure = "검증되지 않은 로비 IP (자격증명 전송 차단)";
            Log.w(TAG, "Refused to send lobby SOAP credentials to unverified IP: " + sanitizeSoapErrorText(host, 40));
            return false;
        }
        String httpsUrl = "https://" + host + ":" + LOBBY_SOAP_PORT + "/";
        String basicAuth = resolveLobbyBasicAuthHeader(config, host, activeLobbyRemoteIp,
                lastLobbyRemoteIp, lastLobbyRemoteIpAtMs, nowMs, LOBBY_RECENT_IP_MAX_AGE_MS);
        boolean hasLobbyCreds = config != null && config.lobbySoapUser != null && !config.lobbySoapUser.trim().isEmpty();
        if (basicAuth == null && hasLobbyCreds) {
            Log.w(TAG, "Lobby IP " + host + " is not in config.lobbyHosts; sending SOAP without Authorization header");
        }
        LobbyPinStore pinStore = config == null ? null : new LobbyPinStore() {
            @Override
            public String getPin(String ip) {
                return config.getLobbyCertPin(ip);
            }

            @Override
            public void savePin(String ip, String spkiSha256Hex) {
                config.setLobbyCertPin(ip, spkiSha256Hex);
            }
        };
        DoorOpenSoapResult result = sendLobbyDoorOpenSoapWithRetryDetailed(
                httpsUrl, host, LOBBY_DOOR_OPEN_DTMF, basicAuth, pinStore);
        if (result.success) {
            Log.i(TAG, "Lobby door open SOAP succeeded over HTTPS (" + host + ")");
            return true;
        }
        lastLobbyDoorOpenFailure = result.failureReason;
        Log.w(TAG, "Lobby door open SOAP failed after retries (" + host + "): " + result.failureReason);
        return false;
    }

    static String buildCmxmmVListSoap(boolean push, String ip, int port) {
        String op = push ? "pushVList" : "popVList";
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
                + "<SOAP-ENV:Envelope xmlns:SOAP-ENV=\"http://schemas.xmlsoap.org/soap/envelope/\" "
                + "xmlns:SOAP-ENC=\"http://schemas.xmlsoap.org/soap/encoding/\" "
                + "xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\" "
                + "xmlns:xsd=\"http://www.w3.org/2001/XMLSchema\" "
                + "xmlns:ns1=\"urn:cmm\">"
                + "<SOAP-ENV:Body SOAP-ENV:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\">"
                + "<ns1:" + op + "><ip>" + ip + "</ip><port xsi:type=\"xsd:int\">" + port
                + "</port></ns1:" + op + ">"
                + "</SOAP-ENV:Body></SOAP-ENV:Envelope>";
    }

    static final class VListCallResult {
        final boolean success;
        final int httpCode;
        final String detail;

        VListCallResult(boolean success, int httpCode, String detail) {
            this.success = success;
            this.httpCode = httpCode;
            this.detail = detail == null ? "" : detail;
        }
    }

    private static boolean hasHttpControlOrWhitespace(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c <= 0x20 || c >= 0x7F) {
                return true;
            }
        }
        return false;
    }

    private static int findHeaderEnd(byte[] bytes) {
        for (int i = 0; i + 3 < bytes.length; i++) {
            if (bytes[i] == '\r' && bytes[i + 1] == '\n'
                    && bytes[i + 2] == '\r' && bytes[i + 3] == '\n') {
                return i + 4;
            }
        }
        return -1;
    }

    private static int parseContentLengthHeader(String headerBlock, int headerEnd, int maxTotalBytes) {
        for (int i = 0; i < headerBlock.length(); i++) {
            if (headerBlock.charAt(i) == '\n' && (i == 0 || headerBlock.charAt(i - 1) != '\r')) {
                return -2;
            }
        }
        String[] lines = headerBlock.split("\r\n");
        int foundLength = -1;
        for (int i = 1; i < lines.length; i++) {
            String line = lines[i];
            int colon = line.indexOf(':');
            if (colon <= 0) continue;
            String name = line.substring(0, colon).trim();
            if ("transfer-encoding".equalsIgnoreCase(name)) {
                return -2;
            }
            if (!"content-length".equalsIgnoreCase(name)) continue;
            String val = line.substring(colon + 1).trim();
            if (val.isEmpty()) return -2;
            for (int j = 0; j < val.length(); j++) {
                char c = val.charAt(j);
                if (c < '0' || c > '9') return -2;
            }
            long parsed;
            try {
                parsed = Long.parseLong(val);
            } catch (NumberFormatException e) {
                return -2;
            }
            if (parsed < 0L || parsed > (long) (maxTotalBytes - headerEnd)) {
                return -2;
            }
            int intVal = (int) parsed;
            if (foundLength >= 0 && foundLength != intVal) {
                return -2;
            }
            foundLength = intVal;
        }
        return foundLength;
    }

    private static int parseHttpStatusCode(String statusLine) {
        if (statusLine == null || !statusLine.startsWith("HTTP/1.")) return -1;
        String[] parts = statusLine.split("\\s+");
        if (parts.length < 2) return -1;
        String codeStr = parts[1];
        if (codeStr.length() != 3) return -1;
        try {
            int code = Integer.parseInt(codeStr);
            return (code >= 100 && code <= 599) ? code : -1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private void callCmxmmVList(boolean push, String endpointUrl, String ip, int port) {
        callCmxmmVListDetailed(push, endpointUrl, ip, port);
    }

    VListCallResult callCmxmmVListDetailed(boolean push, String endpointUrl, String ip, int port) {
        String op = push ? "pushVList" : "popVList";
        String safeIp = normalizeStrictIpv4(ip);
        if (safeIp == null || port < 1 || port > 65535) {
            Log.w(TAG, "cmxmm " + op + "(" + sanitizeSoapErrorText(ip, 40) + ":" + port
                    + ") rejected invalid SOAP target");
            return new VListCallResult(false, -1, "rejected invalid SOAP target");
        }
        String xml = buildCmxmmVListSoap(push, safeIp, port);
        String url = (endpointUrl == null || endpointUrl.isEmpty()) ? CMXMM_ENDPOINT : endpointUrl;
        Socket socket = null;
        try {
            if (hasHttpControlOrWhitespace(url)) {
                Log.w(TAG, "cmxmm " + op + "(" + safeIp + ":" + port + ") rejected unsafe endpoint: "
                        + sanitizeSoapErrorText(url, 80));
                return new VListCallResult(false, -1, "rejected unsafe endpoint");
            }
            URI uri = new URI(url);
            String scheme = uri.getScheme();
            String host = uri.getHost();
            String rawAuthority = uri.getRawAuthority();
            int httpPort = uri.getPort() == -1 ? 80 : uri.getPort();
            if (!"http".equalsIgnoreCase(scheme)
                    || host == null || host.isEmpty()
                    || uri.getRawUserInfo() != null
                    || (rawAuthority != null && rawAuthority.endsWith(":"))
                    || httpPort < 1 || httpPort > 65535
                    || hasHttpControlOrWhitespace(host)) {
                Log.w(TAG, "cmxmm " + op + "(" + safeIp + ":" + port + ") rejected unsafe endpoint: "
                        + sanitizeSoapErrorText(url, 80));
                return new VListCallResult(false, -1, "rejected unsafe endpoint");
            }
            String rawPath = uri.getRawPath();
            String path = (rawPath == null || rawPath.isEmpty()) ? "/" : rawPath;
            String rawQuery = uri.getRawQuery();
            String requestTarget = (rawQuery == null || rawQuery.isEmpty()) ? path : (path + "?" + rawQuery);
            if (!requestTarget.startsWith("/") || hasHttpControlOrWhitespace(requestTarget)) {
                Log.w(TAG, "cmxmm " + op + "(" + safeIp + ":" + port + ") rejected unsafe target: "
                        + sanitizeSoapErrorText(url, 80));
                return new VListCallResult(false, -1, "rejected unsafe target");
            }
            String localEth0 = eth0Ip;
            boolean hostAllowed = "127.0.0.1".equals(host)
                    || (normalizeStrictIpv4(localEth0) != null
                    && normalizeAndValidateLobbyPhoneIp(host, localEth0) != null);
            if (!hostAllowed) {
                Log.w(TAG, "cmxmm " + op + "(" + safeIp + ":" + port + ") rejected disallowed host: "
                        + sanitizeSoapErrorText(host, 80));
                return new VListCallResult(false, -1, "rejected disallowed host");
            }

            byte[] bodyBytes = xml.getBytes("UTF-8");
            String hostHeader = (httpPort == 80) ? host : (host + ":" + httpPort);
            String requestHeader = "POST " + requestTarget + " HTTP/1.1\r\n"
                    + "Host: " + hostHeader + "\r\n"
                    + "Content-Type: text/xml; charset=utf-8\r\n"
                    + "SOAPAction: \"\"\r\n"
                    + "User-Agent: gSOAP/2.8\r\n"
                    + "Content-Length: " + bodyBytes.length + "\r\n"
                    + "Connection: close\r\n"
                    + "\r\n";

            // Use direct Socket so NetworkSecurityPolicy does not block validated 10.x.x.x lobby phones.
            // InetAddress.getByName on a validated numeric IPv4 string performs no DNS lookup.
            long deadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(CMXMM_VLIST_TIMEOUT_MS);
            long connectRemainingNs = deadlineNs - System.nanoTime();
            if (connectRemainingNs <= 0L) {
                throw new SocketTimeoutException("VList connect deadline exceeded");
            }
            int connectTimeoutMs = (int) Math.min(CMXMM_VLIST_TIMEOUT_MS,
                    Math.max(1L, (connectRemainingNs + 999_999L) / 1_000_000L));
            socket = new Socket();
            socket.connect(new InetSocketAddress(InetAddress.getByName(host), httpPort), connectTimeoutMs);
            OutputStream os = socket.getOutputStream();
            os.write(requestHeader.getBytes("UTF-8"));
            os.write(bodyBytes);
            os.flush();

            InputStream is = socket.getInputStream();
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[1024];
            int headerEnd = -1;
            int contentLength = -1;
            int expectedTotal = -1;
            while (baos.size() < CMXMM_VLIST_MAX_RESPONSE_BYTES) {
                long remainingNs = deadlineNs - System.nanoTime();
                if (remainingNs <= 0L) {
                    throw new SocketTimeoutException("VList response deadline exceeded");
                }
                int soTimeoutMs = (int) Math.min(CMXMM_VLIST_TIMEOUT_MS,
                        Math.max(1L, (remainingNs + 999_999L) / 1_000_000L));
                socket.setSoTimeout(soTimeoutMs);
                int maxToRead = CMXMM_VLIST_MAX_RESPONSE_BYTES - baos.size();
                if (expectedTotal >= 0) {
                    int left = expectedTotal - baos.size();
                    if (left <= 0) break;
                    maxToRead = Math.min(maxToRead, left);
                }
                int n = is.read(buf, 0, Math.min(buf.length, maxToRead));
                if (n <= 0) break;
                baos.write(buf, 0, n);
                byte[] current = baos.toByteArray();
                if (headerEnd < 0) {
                    headerEnd = findHeaderEnd(current);
                    if (headerEnd >= 0) {
                        String headerBlock = new String(current, 0, headerEnd, "ISO-8859-1");
                        contentLength = parseContentLengthHeader(headerBlock, headerEnd, CMXMM_VLIST_MAX_RESPONSE_BYTES);
                        if (contentLength == -2) {
                            int badCode = parseHttpStatusCode(headerBlock.split("\n", 2)[0].trim());
                            Log.w(TAG, "cmxmm " + op + "(" + safeIp + ":" + port + ") via " + url
                                    + " invalid response framing");
                            return new VListCallResult(false, badCode, "invalid response framing");
                        }
                        if (contentLength >= 0) {
                            expectedTotal = headerEnd + contentLength;
                            if (current.length >= expectedTotal) break;
                        }
                    }
                } else if (expectedTotal >= 0 && current.length >= expectedTotal) {
                    break;
                }
            }
            if (headerEnd < 0) {
                throw new SocketTimeoutException("Incomplete HTTP response headers");
            }
            if (expectedTotal >= 0 && baos.size() < expectedTotal) {
                throw new SocketTimeoutException("Incomplete HTTP response body");
            }
            if (contentLength == -1 && baos.size() >= CMXMM_VLIST_MAX_RESPONSE_BYTES) {
                long remainingNs = deadlineNs - System.nanoTime();
                if (remainingNs <= 0L) {
                    throw new SocketTimeoutException("VList response deadline exceeded");
                }
                int soTimeoutMs = (int) Math.min(CMXMM_VLIST_TIMEOUT_MS,
                        Math.max(1L, (remainingNs + 999_999L) / 1_000_000L));
                socket.setSoTimeout(soTimeoutMs);
                if (is.read() != -1) {
                    Log.w(TAG, "cmxmm " + op + "(" + safeIp + ":" + port + ") via " + url
                            + " response exceeded max size");
                    return new VListCallResult(false, -1, "response exceeded max size");
                }
            }
            byte[] allBytes = baos.toByteArray();
            String headerBlock = new String(allBytes, 0, headerEnd, "ISO-8859-1");
            int lineEnd = headerBlock.indexOf('\n');
            String statusLine = lineEnd >= 0 ? headerBlock.substring(0, lineEnd).trim() : headerBlock.trim();
            int code = parseHttpStatusCode(statusLine);
            int bodyAvail = allBytes.length - headerEnd;
            int bodyLen = (contentLength >= 0) ? Math.min(contentLength, bodyAvail) : bodyAvail;
            String respBody = bodyLen > 0
                    ? new String(allBytes, headerEnd, bodyLen, "UTF-8")
                    : "";
            if (code == 200) {
                if (!respBody.trim().isEmpty() && parseSoapXmlSecure(respBody) == null) {
                    Log.w(TAG, "cmxmm " + op + "(" + safeIp + ":" + port + ") via " + url
                            + " HTTP 200 malformed SOAP XML");
                    return new VListCallResult(false, code, "malformed SOAP XML");
                }
                SoapFaultInfo soapFault = parseSoapFault(respBody);
                if (soapFault != null) {
                    String faultText = sanitizeSoapErrorText(soapFault.formatReason(), 80);
                    Log.w(TAG, "cmxmm " + op + "(" + safeIp + ":" + port + ") via " + url
                            + " HTTP 200 SOAP Fault: " + faultText);
                    return new VListCallResult(false, code, "SOAP Fault: " + faultText);
                }
                Log.i(TAG, "cmxmm " + op + "(" + safeIp + ":" + port + ") via " + url + " HTTP " + code);
                return new VListCallResult(true, code, "");
            } else {
                Log.w(TAG, "cmxmm " + op + "(" + safeIp + ":" + port + ") via " + url + " HTTP " + code);
                return new VListCallResult(false, code, "HTTP " + code);
            }
        } catch (Exception e) {
            String detail = e.getClass().getSimpleName() + " " + sanitizeSoapErrorText(e.getMessage(), 80);
            Log.w(TAG, "cmxmm " + op + "(" + safeIp + ":" + port + ") via " + url + " failed: " + detail);
            return new VListCallResult(false, -1, detail);
        } finally {
            if (socket != null) {
                try { socket.close(); } catch (Exception ignored) {}
            }
        }
    }

    private void scheduleMonitoringToConvEvent(final int expectedSeq) {
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    Thread.sleep(200L);
                } catch (InterruptedException e) {
                    return;
                }
                boolean shouldSend;
                synchronized (sipLock) {
                    shouldSend = (running && sessionSeq == expectedSeq
                            && callState == CallState.ACTIVE
                            && !silentDoorWake
                            && "front".equals(activePlace));
                }
                if (shouldSend) {
                    sendMonitoringToConvEvent();
                }
            }
        }, "IntercomMonConv");
        t.setDaemon(true);
        t.start();
    }

    private void sendMonitoringToConvEvent() {
        if (context == null) return;
        try {
            Intent intent = new Intent(POST_CHECK_EVENT_ACTION);
            intent.putExtra("remote", false);
            intent.putExtra("type", EVENT_MONITORING_TO_CONV);
            intent.putExtra("dummy", "");
            context.sendBroadcast(intent);
            Log.i(TAG, "Sent POST_CHECK_EVENT type=32 (SetMonitoringToConvRequest)");
        } catch (Exception e) {
            Log.w(TAG, "sendMonitoringToConvEvent failed: " + e.getMessage());
        }
    }

    // ---------- SIP Packet Builders ----------

    private void sendRegisterLocked(int expiresSec) throws Exception {
        if (regCallId.isEmpty()) regCallId = UUID.randomUUID().toString() + "@" + eth0Ip;
        String branch = "z9hG4bK" + Math.abs(rng.nextInt());
        String tag = "reg" + Math.abs(rng.nextInt());
        StringBuilder sb = new StringBuilder();
        sb.append("REGISTER sip:").append(eth0Ip).append(" SIP/2.0\r\n");
        sb.append("Via: SIP/2.0/UDP ").append(eth0Ip).append(":").append(SIP_LOCAL_PORT).append(";rport;branch=").append(branch).append("\r\n");
        sb.append("Max-Forwards: 70\r\n");
        sb.append("From: <sip:").append(SIP_USER).append("@").append(eth0Ip).append(">;tag=").append(tag).append("\r\n");
        sb.append("To: <sip:").append(SIP_USER).append("@").append(eth0Ip).append(">\r\n");
        sb.append("Call-ID: ").append(regCallId).append("\r\n");
        sb.append("CSeq: ").append(regCSeq++).append(" REGISTER\r\n");
        sb.append("Contact: <sip:").append(SIP_USER).append("@").append(eth0Ip).append(":").append(SIP_LOCAL_PORT).append(">\r\n");
        sb.append("Expires: ").append(expiresSec).append("\r\n");
        sb.append("Allow: INVITE, ACK, CANCEL, BYE, OPTIONS\r\n");
        sb.append("Content-Length: 0\r\n\r\n");
        sendSipRaw(sb.toString());
    }

    private void sendOutboundInviteLocked(String targetUri) throws Exception {
        String sdp = buildLocalSdpLocked();
        byte[] sdpBytes = sdp.getBytes("UTF-8");
        outboundInviteBranch = "z9hG4bK" + Math.abs(rng.nextInt());
        int cseq = localCSeq++;
        pendingCSeq = cseq + " INVITE";
        pendingRequestUri = targetUri;
        StringBuilder sb = new StringBuilder();
        sb.append("INVITE ").append(targetUri).append(" SIP/2.0\r\n");
        sb.append("Via: SIP/2.0/UDP ").append(eth0Ip).append(":").append(SIP_LOCAL_PORT).append(";rport;branch=").append(outboundInviteBranch).append("\r\n");
        sb.append("Max-Forwards: 70\r\n");
        sb.append("From: ").append(dialogRemoteDisplayFrom).append("\r\n");
        sb.append("To: ").append(dialogRemoteTo).append("\r\n");
        sb.append("Call-ID: ").append(dialogCallId).append("\r\n");
        sb.append("CSeq: ").append(cseq).append(" INVITE\r\n");
        sb.append("Contact: <sip:").append(SIP_USER).append("@").append(eth0Ip).append(":").append(SIP_LOCAL_PORT).append(">\r\n");
        sb.append("Allow: INVITE, ACK, CANCEL, BYE, OPTIONS\r\n");
        sb.append("Content-Type: application/sdp\r\n");
        sb.append("Content-Length: ").append(sdpBytes.length).append("\r\n\r\n");
        sb.append(sdp);
        sendSipRaw(sb.toString());
    }

    private void sendAckLocked() throws Exception {
        String reqUri = dialogRemoteUri.isEmpty() ? ("sip:201@" + eth0Ip) : dialogRemoteUri;
        String branch = "z9hG4bK" + Math.abs(rng.nextInt());
        String toLine = dialogRemoteTo;
        if (!dialogRemoteTag.isEmpty() && !toLine.contains(";tag=")) {
            toLine += ";tag=" + dialogRemoteTag;
        }
        String cseqNum = pendingCSeq.contains(" ") ? pendingCSeq.substring(0, pendingCSeq.indexOf(' ')) : "1";
        StringBuilder sb = new StringBuilder();
        sb.append("ACK ").append(reqUri).append(" SIP/2.0\r\n");
        sb.append("Via: SIP/2.0/UDP ").append(eth0Ip).append(":").append(SIP_LOCAL_PORT).append(";rport;branch=").append(branch).append("\r\n");
        for (String r : dialogRouteSet) {
            sb.append("Route: ").append(r).append("\r\n");
        }
        sb.append("Max-Forwards: 70\r\n");
        sb.append("From: ").append(dialogRemoteDisplayFrom).append("\r\n");
        sb.append("To: ").append(toLine).append("\r\n");
        sb.append("Call-ID: ").append(dialogCallId).append("\r\n");
        sb.append("CSeq: ").append(cseqNum).append(" ACK\r\n");
        sb.append("Content-Length: 0\r\n\r\n");
        sendSipRaw(sb.toString());
    }

    private void sendCancelLocked() throws Exception {
        String branch = (outboundInviteBranch != null && !outboundInviteBranch.isEmpty())
                ? outboundInviteBranch
                : ("z9hG4bK" + Math.abs(rng.nextInt()));
        String cseqNum = pendingCSeq.contains(" ") ? pendingCSeq.substring(0, pendingCSeq.indexOf(' ')) : "1";
        StringBuilder sb = new StringBuilder();
        sb.append("CANCEL ").append(pendingRequestUri).append(" SIP/2.0\r\n");
        sb.append("Via: SIP/2.0/UDP ").append(eth0Ip).append(":").append(SIP_LOCAL_PORT).append(";rport;branch=").append(branch).append("\r\n");
        sb.append("Max-Forwards: 70\r\n");
        sb.append("From: ").append(dialogRemoteDisplayFrom).append("\r\n");
        sb.append("To: ").append(dialogRemoteTo).append("\r\n");
        sb.append("Call-ID: ").append(dialogCallId).append("\r\n");
        sb.append("CSeq: ").append(cseqNum).append(" CANCEL\r\n");
        sb.append("Content-Length: 0\r\n\r\n");
        sendSipRaw(sb.toString());
    }

    private void sendByeLocked() throws Exception {
        String reqUri = dialogRemoteUri.isEmpty() ? ("sip:201@" + eth0Ip) : dialogRemoteUri;
        String branch = "z9hG4bK" + Math.abs(rng.nextInt());
        // If incoming call, local party sent To (with local tag) and remote sent From (with remote tag).
        // Outbound BYE uses local URI as From and remote URI as To, OR swaps properly based on direction.
        boolean wasIncoming = dialogIsIncoming;
        String fromHdr = wasIncoming ? dialogRemoteTo : dialogRemoteDisplayFrom;
        String toHdr = wasIncoming ? dialogRemoteDisplayFrom : dialogRemoteTo;
        if (!wasIncoming && !dialogRemoteTag.isEmpty() && !toHdr.contains(";tag=")) {
            toHdr += ";tag=" + dialogRemoteTag;
        }
        StringBuilder sb = new StringBuilder();
        sb.append("BYE ").append(reqUri).append(" SIP/2.0\r\n");
        sb.append("Via: SIP/2.0/UDP ").append(eth0Ip).append(":").append(SIP_LOCAL_PORT).append(";rport;branch=").append(branch).append("\r\n");
        for (String r : dialogRouteSet) {
            sb.append("Route: ").append(r).append("\r\n");
        }
        sb.append("Max-Forwards: 70\r\n");
        sb.append("From: ").append(fromHdr).append("\r\n");
        sb.append("To: ").append(toHdr).append("\r\n");
        sb.append("Call-ID: ").append(dialogCallId).append("\r\n");
        sb.append("CSeq: ").append(localCSeq++).append(" BYE\r\n");
        sb.append("Content-Length: 0\r\n\r\n");
        sendSipRaw(sb.toString());
    }

    private void sendInviteResponseLocked(int code, String reason, String sdpBody) throws Exception {
        StringBuilder sb = new StringBuilder();
        sb.append("SIP/2.0 ").append(code).append(" ").append(reason).append("\r\n");
        for (String v : pendingViaHeaders) {
            sb.append("Via: ").append(v).append("\r\n");
        }
        for (int i = 0; i < dialogRouteSet.size(); i++) {
            // Preserve Record-Route headers in received order on 180/200 per RFC 3261
            sb.append("Record-Route: ").append(dialogRouteSet.get(i)).append("\r\n");
        }
        sb.append("From: ").append(dialogRemoteDisplayFrom).append("\r\n");
        sb.append("To: ").append(dialogRemoteTo).append("\r\n");
        sb.append("Call-ID: ").append(dialogCallId).append("\r\n");
        sb.append("CSeq: ").append(pendingCSeq).append("\r\n");
        sb.append("Contact: <sip:").append(SIP_USER).append("@").append(eth0Ip).append(":").append(SIP_LOCAL_PORT).append(">\r\n");
        if (sdpBody != null && !sdpBody.isEmpty()) {
            byte[] b = sdpBody.getBytes("UTF-8");
            sb.append("Content-Type: application/sdp\r\n");
            sb.append("Content-Length: ").append(b.length).append("\r\n\r\n");
            sb.append(sdpBody);
        } else {
            sb.append("Content-Length: 0\r\n\r\n");
        }
        sendSipRaw(sb.toString());
    }

    private void sendSimpleResponse(String[] lines, int code, String reason, String sdpBody) throws Exception {
        StringBuilder sb = new StringBuilder();
        sb.append("SIP/2.0 ").append(code).append(" ").append(reason).append("\r\n");
        for (String v : getAllHeaders(lines, "Via")) {
            sb.append("Via: ").append(v).append("\r\n");
        }
        sb.append("From: ").append(getHeader(lines, "From")).append("\r\n");
        sb.append("To: ").append(getHeader(lines, "To")).append("\r\n");
        sb.append("Call-ID: ").append(getHeader(lines, "Call-ID")).append("\r\n");
        sb.append("CSeq: ").append(getHeader(lines, "CSeq")).append("\r\n");
        sb.append("Content-Length: 0\r\n\r\n");
        sendSipRaw(sb.toString());
    }

    private void sendSipRaw(String msg) throws Exception {
        if (sipSocket == null || sipSocket.isClosed() || eth0Addr == null) return;
        byte[] data = msg.getBytes("UTF-8");
        DatagramPacket p = new DatagramPacket(data, data.length, eth0Addr, OPENSIPS_PORT);
        sipSocket.send(p);
    }

    String buildLocalSdpLocked() {
        return buildLocalSdp(activePlace, eth0Ip, System.currentTimeMillis() / 1000L);
    }

    static String buildLocalSdp(String place, String eth0Ip, long sid) {
        String sdpIp = "front".equals(place) ? "127.0.0.1" : eth0Ip;
        StringBuilder sb = new StringBuilder();
        sb.append("v=0\r\n");
        sb.append("o=").append(SIP_USER).append(" ").append(sid).append(" ").append(sid).append(" IN IP4 ").append(sdpIp).append("\r\n");
        sb.append("s=WallpadIntercom\r\n");
        sb.append("c=IN IP4 ").append(sdpIp).append("\r\n");
        sb.append("t=0 0\r\n");
        sb.append("m=audio ").append(AUDIO_RTP_PORT).append(" RTP/AVP 0 101\r\n");
        sb.append("a=rtpmap:0 PCMU/8000\r\n");
        sb.append("a=rtpmap:101 telephone-event/8000\r\n");
        sb.append("a=sendrecv\r\n");
        sb.append("m=video ").append(VIDEO_RTP_PORT).append(" RTP/AVP 96\r\n");
        sb.append("a=rtpmap:96 H264/90000\r\n");
        sb.append("a=fmtp:96 profile-level-id=42e01f;packetization-mode=1\r\n");
        sb.append("a=sendrecv\r\n");
        return sb.toString();
    }

    private static InetAddress parseAllowedSdpIpv4(String ip) {
        String norm = normalizeStrictIpv4(ip);
        if (norm == null || (!"127.0.0.1".equals(norm) && !norm.startsWith("10."))) {
            return null;
        }
        try {
            return InetAddress.getByName(norm);
        } catch (Exception e) {
            return null;
        }
    }

    private static InetAddress parseSdpConnectionLine(String line) {
        if (line == null || !line.startsWith("c=IN IP4 ")) {
            return null;
        }
        String ip = line.substring(9).trim();
        int slash = ip.indexOf('/');
        if (slash > 0) ip = ip.substring(0, slash);
        return parseAllowedSdpIpv4(ip);
    }

    private void parseRemoteSdpLocked(String sdp) {
        if (sdp == null || sdp.isEmpty()) return;
        String[] lines = sdp.replace("\r\n", "\n").split("\n");
        String section = "none";
        boolean currentSectionDisabled = false;
        boolean sessionHasC = false;
        InetAddress sessionConnIp = null;
        boolean hasAudioSection = false;
        boolean audioDisabled = false;
        boolean audioHasC = false;
        InetAddress audioConnIp = null;
        boolean hasVideoSection = false;
        boolean videoDisabled = false;
        boolean videoHasC = false;
        InetAddress videoConnIp = null;
        for (String raw : lines) {
            String line = raw.trim();
            if (line.startsWith("c=")) {
                if ("none".equals(section)) {
                    sessionConnIp = parseSdpConnectionLine(line);
                    sessionHasC = true;
                } else if (!currentSectionDisabled) {
                    if ("audio".equals(section)) {
                        audioConnIp = parseSdpConnectionLine(line);
                        audioHasC = true;
                    } else if ("video".equals(section)) {
                        videoConnIp = parseSdpConnectionLine(line);
                        videoHasC = true;
                    }
                }
            } else if (line.startsWith("m=audio ")) {
                section = "audio";
                hasAudioSection = true;
                currentSectionDisabled = false;
                String[] tok = line.split("\\s+");
                if (tok.length >= 4) {
                    try {
                        int p = Integer.parseInt(tok[1]);
                        remoteAudioPort = (p >= 0 && p <= 65535) ? p : 0;
                        currentSectionDisabled = (remoteAudioPort == 0);
                    } catch (Exception ignored) {
                        remoteAudioPort = 0;
                        currentSectionDisabled = true;
                    }
                    audioDisabled = currentSectionDisabled;
                    try { negotiatedAudioPt = Integer.parseInt(tok[3]); } catch (Exception ignored) {}
                }
            } else if (line.startsWith("m=video ")) {
                section = "video";
                hasVideoSection = true;
                currentSectionDisabled = false;
                String[] tok = line.split("\\s+");
                if (tok.length >= 4) {
                    try {
                        int p = Integer.parseInt(tok[1]);
                        remoteVideoPort = (p >= 0 && p <= 65535) ? p : 0;
                        currentSectionDisabled = (remoteVideoPort == 0);
                    } catch (Exception ignored) {
                        remoteVideoPort = 0;
                        currentSectionDisabled = true;
                    }
                    videoDisabled = currentSectionDisabled;
                    try { negotiatedVideoPt = Integer.parseInt(tok[3]); } catch (Exception ignored) {}
                }
            } else if (line.startsWith("m=")) {
                section = "other";
                currentSectionDisabled = false;
            } else if (line.startsWith("a=rtpmap:")) {
                String rest = line.substring(9).trim();
                int sp = rest.indexOf(' ');
                if (sp > 0) {
                    try {
                        int pt = Integer.parseInt(rest.substring(0, sp));
                        String codec = rest.substring(sp + 1).toUpperCase(Locale.US);
                        if ("audio".equals(section) && codec.startsWith("PCMU/")) {
                            negotiatedAudioPt = pt;
                        } else if ("video".equals(section) && codec.startsWith("H264/")) {
                            negotiatedVideoPt = pt;
                        }
                    } catch (Exception ignored) {}
                }
            }
        }
        if (audioDisabled || (hasAudioSection && !audioHasC && !sessionHasC)) {
            remoteMediaIp = null;
        } else if (audioHasC) {
            remoteMediaIp = audioConnIp;
        } else if (sessionHasC) {
            remoteMediaIp = sessionConnIp;
        } else if (!hasAudioSection && videoHasC) {
            remoteMediaIp = videoConnIp;
        }
        if (videoDisabled
                || (hasVideoSection && !videoHasC && !sessionHasC)
                || (hasAudioSection && !hasVideoSection)) {
            remoteVideoIp = null;
            remoteVideoIpExplicit = true;
        } else if (videoHasC) {
            remoteVideoIp = videoConnIp;
            remoteVideoIpExplicit = true;
        } else if (hasVideoSection && sessionHasC) {
            remoteVideoIp = sessionConnIp;
            remoteVideoIpExplicit = true;
        } else if (sessionHasC) {
            remoteVideoIp = sessionConnIp;
            remoteVideoIpExplicit = false;
        }
        Log.i(TAG, "Parsed SDP remoteIp=" + (remoteMediaIp != null ? remoteMediaIp.getHostAddress() : "null")
                + " remoteVideoIp=" + (remoteVideoIp != null ? remoteVideoIp.getHostAddress() : "null")
                + " audPort=" + remoteAudioPort + "(pt=" + negotiatedAudioPt + ")"
                + " vidPort=" + remoteVideoPort + "(pt=" + negotiatedVideoPt + ")");
    }

    // ---------- Authenticated Outbound WebSocket Client (wlan0 -> HAOS) ----------

    private void runWsLoop() {
        int backoffMs = 2000;
        while (running) {
            if (!config.isHaConfigured()) {
                try { Thread.sleep(5000L); } catch (InterruptedException e) { break; }
                continue;
            }
            try {
                connectAndServeWs();
                backoffMs = 2000;
            } catch (Exception e) {
                Log.w(TAG, "WS bridge disconnected: " + e.getMessage());
            }
            wsConnected = false;
            closeWsSocket();
            if (!running) break;
            try {
                Thread.sleep(backoffMs);
            } catch (InterruptedException e) {
                break;
            }
            backoffMs = Math.min(backoffMs * 2, 15000);
        }
    }

    static final class WsFrame {
        final boolean fin;
        final int opcode;
        final byte[] payload;

        WsFrame(boolean fin, int opcode, byte[] payload) {
            this.fin = fin;
            this.opcode = opcode;
            this.payload = payload;
        }
    }

    static WsFrame readWsFrame(DataInputStream din) throws Exception {
        int b0;
        try {
            b0 = din.readUnsignedByte();
        } catch (SocketTimeoutException timeout) {
            throw new Exception("WS read timeout (half-open connection)", timeout);
        } catch (EOFException eof) {
            throw new Exception("EOF");
        }
        int b1 = din.readUnsignedByte();
        boolean fin = (b0 & 0x80) != 0;
        int opcode = b0 & 0x0F;
        boolean masked = (b1 & 0x80) != 0;
        long payloadLen = b1 & 0x7F;
        if (payloadLen == 126) {
            payloadLen = din.readUnsignedShort();
        } else if (payloadLen == 127) {
            payloadLen = din.readLong();
        }
        if (opcode >= 0x8 && (!fin || payloadLen > 125L)) {
            throw new java.io.IOException("Invalid WS control frame");
        }
        if (payloadLen < 0 || payloadLen > 1048576L) {
            throw new Exception("WS frame too large: " + payloadLen);
        }
        byte[] mask = null;
        if (masked) {
            mask = new byte[4];
            din.readFully(mask);
        }
        byte[] payload = new byte[(int) payloadLen];
        if (payload.length > 0) {
            din.readFully(payload);
            if (mask != null) {
                for (int i = 0; i < payload.length; i++) {
                    payload[i] ^= mask[i & 3];
                }
            }
        }
        return new WsFrame(fin, opcode, payload);
    }

    static int assembleWsFragment(WsFrame frame, ByteArrayOutputStream fragBuf, int fragOpcode)
            throws Exception {
        if (frame.opcode == 0x0) {
            if (fragOpcode == -1) {
                throw new java.io.IOException("Unexpected WS continuation frame");
            }
            if (fragBuf.size() + frame.payload.length > 1048576) {
                throw new java.io.IOException("WS fragmented message too large");
            }
            fragBuf.write(frame.payload);
            return frame.fin ? -2 : fragOpcode;
        }
        if (frame.opcode == 0x1 || frame.opcode == 0x2) {
            if (fragOpcode != -1) {
                throw new java.io.IOException("Interleaved WS data frame");
            }
            if (!frame.fin) {
                if (frame.payload.length > 1048576) {
                    throw new java.io.IOException("WS fragmented message too large");
                }
                fragBuf.reset();
                fragBuf.write(frame.payload);
                return frame.opcode;
            }
        }
        return fragOpcode;
    }

    private static void closeSocketQuietly(Socket sock) {
        if (sock != null) {
            try { sock.close(); } catch (Exception ignored) {}
        }
    }

    private void connectAndServeWs() throws Exception {
        URL u = new URL(config.haUrl.replaceAll("/+$", ""));
        boolean useTls = "https".equalsIgnoreCase(u.getProtocol());
        String host = u.getHost();
        int port = u.getPort() > 0 ? u.getPort() : (useTls ? 443 : 80);
        String basePath = u.getPath() == null ? "" : u.getPath().replaceAll("/+$", "");
        String wsPath = basePath + "/api/wallpad_intercom/bridge";

        Socket raw = null;
        Socket s = null;
        BufferedInputStream bis;
        OutputStream outStream;
        final long handshakeDeadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(10000L);
        try {
            if (useTls) {
                raw = new Socket();
                s = raw;
                raw.connect(new InetSocketAddress(host, port),
                        remainingTimeoutMs(handshakeDeadlineNs, 5000, "WS connect timeout"));
                SSLSocket ssl = (SSLSocket) ((SSLSocketFactory) SSLSocketFactory.getDefault())
                        .createSocket(raw, host, port, true);
                s = ssl;
                ssl.setSoTimeout(remainingTimeoutMs(handshakeDeadlineNs, 10000, "WS TLS handshake timeout"));
                ssl.startHandshake();
                if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(host, ssl.getSession())) {
                    throw new javax.net.ssl.SSLPeerUnverifiedException("WS TLS hostname mismatch: " + host);
                }
            } else {
                s = new Socket();
                s.connect(new InetSocketAddress(host, port),
                        remainingTimeoutMs(handshakeDeadlineNs, 5000, "WS connect timeout"));
                s.setSoTimeout(remainingTimeoutMs(handshakeDeadlineNs, 10000, "WS handshake timeout"));
            }
            s.setTcpNoDelay(true);
            outStream = s.getOutputStream();

            byte[] keyBytes = new byte[16];
            rng.nextBytes(keyBytes);
            String secKey = Base64.encodeToString(keyBytes, Base64.NO_WRAP);
            String hostHdr = (port == 80 || port == 443) ? host : (host + ":" + port);

            String req = "GET " + wsPath + " HTTP/1.1\r\n"
                    + "Host: " + hostHdr + "\r\n"
                    + "Upgrade: websocket\r\n"
                    + "Connection: Upgrade\r\n"
                    + "Sec-WebSocket-Key: " + secKey + "\r\n"
                    + "Sec-WebSocket-Version: 13\r\n"
                    + "Authorization: Bearer " + config.haToken + "\r\n\r\n";
            outStream.write(req.getBytes("UTF-8"));
            outStream.flush();

            bis = new BufferedInputStream(s.getInputStream(), 8192);
            s.setSoTimeout(remainingTimeoutMs(handshakeDeadlineNs, 10000, "WS handshake timeout"));
            String statusLine = readAsciiLine(bis);
            if (statusLine == null || !statusLine.contains(" 101 ")) {
                throw new Exception("WS handshake rejected: " + statusLine);
            }
            String expectedAccept = computeWsAccept(secKey);
            boolean acceptOk = false;
            int headerCount = 0;
            String hLine;
            while (true) {
                s.setSoTimeout(remainingTimeoutMs(handshakeDeadlineNs, 10000, "WS handshake timeout"));
                hLine = readAsciiLine(bis);
                if (hLine == null) {
                    throw new java.io.IOException("WS handshake EOF before end of headers");
                }
                if (hLine.isEmpty()) {
                    break;
                }
                if (++headerCount > 64) {
                    throw new java.io.IOException("WS handshake too many headers");
                }
                int col = hLine.indexOf(':');
                if (col > 0 && "sec-websocket-accept".equalsIgnoreCase(hLine.substring(0, col).trim())) {
                    acceptOk = expectedAccept.equals(hLine.substring(col + 1).trim());
                }
            }
            if (!acceptOk) {
                throw new java.io.IOException("Invalid Sec-WebSocket-Accept");
            }
            s.setSoTimeout(60000);
        } catch (Exception e) {
            closeSocketQuietly(s);
            if (raw != null && raw != s) {
                closeSocketQuietly(raw);
            }
            throw e;
        }

        try {
            synchronized (wsWriteLock) {
                wsSocket = s;
                wsOut = outStream;
                wsConnected = true;
            }
            Log.i(TAG, "Intercom WS bridge connected to " + host + ":" + port + wsPath);
            startWsPingThread(s);
            emitCurrentStateSnapshot();

            DataInputStream din = new DataInputStream(bis);
            ByteArrayOutputStream fragBuf = new ByteArrayOutputStream();
            int fragOpcode = -1;
            while (running && wsConnected && wsSocket == s) {
                WsFrame frame = readWsFrame(din);
                if (frame.opcode == 0x8) { // Close
                    throw new Exception("WS closed by server");
                } else if (frame.opcode == 0x9) { // Ping -> Pong
                    sendWsRawFrameForSocket(s, 0xA, frame.payload, 0, frame.payload.length, null, false, (byte) 0);
                    continue;
                } else if (frame.opcode == 0xA) { // Pong
                    continue;
                }

                int nextFrag = assembleWsFragment(frame, fragBuf, fragOpcode);
                if (frame.opcode == 0x0) {
                    if (nextFrag == -2) {
                        byte[] full = fragBuf.toByteArray();
                        fragBuf.reset();
                        dispatchWsPayload(fragOpcode, full);
                        fragOpcode = -1;
                    } else {
                        fragOpcode = nextFrag;
                    }
                } else if (!frame.fin) {
                    fragOpcode = nextFrag;
                } else {
                    dispatchWsPayload(frame.opcode, frame.payload);
                }
            }
        } finally {
            closeSocketQuietly(s);
            if (raw != null && raw != s) {
                closeSocketQuietly(raw);
            }
        }
    }

    private void dispatchWsPayload(int opcode, byte[] payload) {
        if (opcode == 0x1) { // Text JSON command
            try {
                handleWsCommand(new String(payload, "UTF-8"));
            } catch (Exception ignored) {}
        } else if (opcode == 0x2) { // Binary audio uplink (0x03 + PCMU)
            if (payload.length > 1 && payload[0] == WS_TYPE_AUDIO_TX) {
                handleIncomingAudioFromPhone(payload, 1, payload.length - 1);
            }
        }
    }

    private void startWsPingThread(final Socket owner) {
        interruptThread(wsPingThread);
        wsPingThread = new Thread(new Runnable() {
            @Override
            public void run() {
                while (running && wsConnected && wsSocket == owner) {
                    try {
                        Thread.sleep(20000L);
                        if (!running || !wsConnected || wsSocket != owner) break;
                        boolean sent = sendWsRawFrameForSocket(owner, 0x9, new byte[0], 0, 0, null, false, (byte) 0);
                        if (!sent) {
                            synchronized (wsWriteLock) {
                                if (wsSocket == owner) {
                                    wsConnected = false;
                                }
                            }
                            try { owner.close(); } catch (Exception ignored) {}
                            break;
                        }
                    } catch (InterruptedException e) {
                        break;
                    } catch (Exception e) {
                        synchronized (wsWriteLock) {
                            if (wsSocket == owner) {
                                wsConnected = false;
                            }
                        }
                        try { owner.close(); } catch (Exception ignored) {}
                        break;
                    }
                }
            }
        }, "IntercomWsPing");
        wsPingThread.setDaemon(true);
        wsPingThread.start();
    }

    private void closeWsSocket() {
        Socket snap = wsSocket;
        wsConnected = false;
        if (snap != null) {
            closeSocketQuietly(snap);
        }
        Socket residual;
        synchronized (wsWriteLock) {
            residual = wsSocket;
            wsConnected = false;
            wsSocket = null;
            wsOut = null;
        }
        if (residual != null && residual != snap) {
            closeSocketQuietly(residual);
        }
    }

    private static final class CallStateEmit {
        final long seq;
        final String state;
        final String place;
        final String fromUser;
        final boolean hasVideo;
        final String reason;

        CallStateEmit(long seq, String state, String place, String fromUser, boolean hasVideo, String reason) {
            this.seq = seq;
            this.state = state;
            this.place = place;
            this.fromUser = fromUser;
            this.hasVideo = hasVideo;
            this.reason = reason;
        }
    }

    private void emitCallState(CallStateEmit e) {
        if (e == null) return;
        synchronized (stateEmitLock) {
            if (e.seq > 0L && e.seq <= lastSentStateEmitSeq) {
                return;
            }
            if (e.seq > lastSentStateEmitSeq) {
                lastSentStateEmitSeq = e.seq;
            }
            emitCallState(e.state, e.place, e.fromUser, e.hasVideo, e.reason);
        }
    }

    private void emitCurrentStateSnapshot() {
        CallStateEmit emit;
        synchronized (sipLock) {
            String stName;
            if (silentDoorWake || callState == CallState.IDLE) stName = "idle";
            else if (callState == CallState.ACTIVE) stName = "active";
            else if (callState == CallState.INCOMING_RINGING) stName = "ringing";
            else if (callState == CallState.OUTBOUND_RINGING) stName = "connecting";
            else stName = "idle";
            boolean hasVid = (callState != CallState.IDLE) && (hasSessionVideoLocked()
                    || (!silentDoorWake && callState == CallState.OUTBOUND_RINGING));
            emit = new CallStateEmit(++stateEmitSeq, stName, activePlace, activeFromUser, hasVid, "");
        }
        emitCallState(emit);
    }

    private void emitCallState(String state, String place, String fromUser, boolean hasVideo, String reason) {
        lastEmittedCallState = state == null ? "" : state;
        lastEmittedCallStateReason = reason == null ? "" : reason;
        if (!wsConnected) return;
        try {
            JSONObject o = new JSONObject();
            o.put("type", "call_state");
            o.put("state", state);
            o.put("place", place);
            o.put("from", fromUser);
            o.put("hasVideo", hasVideo);
            if (reason != null && !reason.isEmpty()) o.put("reason", reason);
            sendWsText(o.toString());
        } catch (Exception ignored) {}
    }

    private void sendWsText(String text) {
        if (!wsConnected || text == null) return;
        try {
            byte[] b = text.getBytes("UTF-8");
            sendWsRawFrame(0x1, b, 0, b.length, null);
        } catch (Exception ignored) {}
    }

    private boolean sendWsBinary(byte typeByte, byte[] data, int off, int len, byte[] scratch) {
        if (!wsConnected || data == null || len <= 0) {
            wsDroppedPackets.incrementAndGet();
            return false;
        }
        try {
            boolean sent = sendWsRawFrame(0x2, data, off, len, scratch, true, typeByte);
            if (!sent) {
                wsDroppedPackets.incrementAndGet();
            }
            return sent;
        } catch (Exception ignored) {
            wsDroppedPackets.incrementAndGet();
            return false;
        }
    }

    private boolean sendWsRawFrame(int opcode, byte[] data, int off, int len, byte[] scratch) throws Exception {
        return sendWsRawFrame(opcode, data, off, len, scratch, false, (byte) 0);
    }

    private boolean sendWsRawFrame(int opcode, byte[] data, int off, int len, byte[] scratch,
                                   boolean prependType, byte typeByte) throws Exception {
        return sendWsRawFrameForSocket(null, opcode, data, off, len, scratch, prependType, typeByte);
    }

    private boolean sendWsRawFrameForSocket(Socket expectedOwner, int opcode, byte[] data, int off, int len,
                                            byte[] scratch, boolean prependType, byte typeByte) throws Exception {
        int payloadLen = len + (prependType ? 1 : 0);
        int extLenBytes = payloadLen < 126 ? 0 : (payloadLen <= 65535 ? 2 : 8);
        int hdrLen = 2 + extLenBytes + 4; // Client->server MUST mask
        int totalLen = hdrLen + payloadLen;
        byte[] outBuf = (scratch != null && totalLen <= scratch.length) ? scratch : new byte[totalLen];

        outBuf[0] = (byte) (0x80 | (opcode & 0x0F));
        int pos = 2;
        if (payloadLen < 126) {
            outBuf[1] = (byte) (0x80 | payloadLen);
        } else if (payloadLen <= 65535) {
            outBuf[1] = (byte) (0x80 | 126);
            outBuf[2] = (byte) ((payloadLen >> 8) & 0xFF);
            outBuf[3] = (byte) (payloadLen & 0xFF);
            pos = 4;
        } else {
            outBuf[1] = (byte) (0x80 | 127);
            long pl = payloadLen & 0xFFFFFFFFL;
            for (int i = 0; i < 8; i++) {
                outBuf[2 + i] = (byte) ((pl >> (56 - i * 8)) & 0xFF);
            }
            pos = 10;
        }
        int maskInt = rng.nextInt();
        byte m0 = (byte) ((maskInt >> 24) & 0xFF);
        byte m1 = (byte) ((maskInt >> 16) & 0xFF);
        byte m2 = (byte) ((maskInt >> 8) & 0xFF);
        byte m3 = (byte) (maskInt & 0xFF);
        outBuf[pos] = m0;
        outBuf[pos + 1] = m1;
        outBuf[pos + 2] = m2;
        outBuf[pos + 3] = m3;
        pos += 4;

        int j = 0;
        if (prependType) {
            outBuf[pos] = (byte) (typeByte ^ m0);
            j = 1;
        }
        for (int i = 0; i < len; i++, j++) {
            int mk = (j & 3);
            byte mb = (mk == 0) ? m0 : (mk == 1 ? m1 : (mk == 2 ? m2 : m3));
            outBuf[pos + j] = (byte) (data[off + i] ^ mb);
        }

        Socket dead = null;
        try {
            synchronized (wsWriteLock) {
                if (expectedOwner != null && wsSocket != expectedOwner) return false;
                OutputStream out = wsOut;
                if (out == null || !wsConnected) return false;
                try {
                    out.write(outBuf, 0, totalLen);
                    out.flush();
                    return true;
                } catch (Exception e) {
                    if (expectedOwner == null || wsSocket == expectedOwner) {
                        dead = wsSocket;
                        wsConnected = false;
                        wsSocket = null;
                        wsOut = null;
                    }
                    throw e;
                }
            }
        } finally {
            if (dead != null) {
                try { dead.close(); } catch (Exception ignored) {}
            }
        }
    }

    private static String computeWsAccept(String key) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-1");
        byte[] digest = md.digest((key + WS_GUID).getBytes("UTF-8"));
        return Base64.encodeToString(digest, Base64.NO_WRAP);
    }

    private static String readAsciiLine(InputStream is) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        int prev = -1;
        int cur;
        while ((cur = is.read()) != -1) {
            if (cur == '\n') {
                byte[] b = bos.toByteArray();
                int len = (b.length > 0 && b[b.length - 1] == '\r') ? b.length - 1 : b.length;
                return new String(b, 0, len, "UTF-8");
            }
            bos.write(cur);
            if (bos.size() > 8192) throw new Exception("HTTP line too long");
            prev = cur;
        }
        return bos.size() > 0 ? bos.toString("UTF-8") : null;
    }

    // ---------- SIP Header Helpers ----------

    private static int parseStatusCode(String statusLine) {
        String[] p = statusLine.split("\\s+");
        if (p.length >= 2) {
            try { return Integer.parseInt(p[1]); } catch (Exception ignored) {}
        }
        return -1;
    }

    private static String getHeader(String[] lines, String name) {
        String prefix = name.toLowerCase(Locale.US) + ":";
        for (int i = 1; i < lines.length; i++) {
            String l = lines[i];
            if (l.toLowerCase(Locale.US).startsWith(prefix)) {
                return l.substring(prefix.length()).trim();
            }
        }
        return "";
    }

    private static List<String> getAllHeaders(String[] lines, String name) {
        List<String> out = new ArrayList<>();
        String prefix = name.toLowerCase(Locale.US) + ":";
        for (int i = 1; i < lines.length; i++) {
            String l = lines[i];
            if (l.toLowerCase(Locale.US).startsWith(prefix)) {
                out.add(l.substring(prefix.length()).trim());
            }
        }
        return out;
    }

    private static List<String> collectRouteSetReversed(String[] lines) {
        List<String> rr = getAllHeaders(lines, "Record-Route");
        List<String> out = new ArrayList<>();
        for (String h : rr) {
            for (String part : h.split(",")) {
                String t = part.trim();
                if (!t.isEmpty()) out.add(t);
            }
        }
        Collections.reverse(out);
        return out;
    }

    private static List<String> collectRouteSetForward(String[] lines) {
        List<String> rr = getAllHeaders(lines, "Record-Route");
        List<String> out = new ArrayList<>();
        for (String h : rr) {
            for (String part : h.split(",")) {
                String t = part.trim();
                if (!t.isEmpty()) out.add(t);
            }
        }
        return out;
    }

    private static String extractUri(String hdr) {
        if (hdr == null) return "";
        int lt = hdr.indexOf('<');
        int gt = hdr.indexOf('>', lt + 1);
        if (lt >= 0 && gt > lt) return hdr.substring(lt + 1, gt).trim();
        int semi = hdr.indexOf(';');
        return (semi >= 0 ? hdr.substring(0, semi) : hdr).trim();
    }

    private static String extractSipUser(String hdr) {
        String uri = extractUri(hdr);
        int sip = uri.indexOf("sip:");
        int start = sip >= 0 ? sip + 4 : 0;
        int at = uri.indexOf('@', start);
        if (at > start) return uri.substring(start, at).trim();
        return "";
    }

    private static String extractTagParam(String hdr) {
        if (hdr == null) return "";
        int idx = hdr.indexOf("tag=");
        if (idx < 0) return "";
        String sub = hdr.substring(idx + 4);
        int semi = sub.indexOf(';');
        return (semi >= 0 ? sub.substring(0, semi) : sub).trim();
    }
}
