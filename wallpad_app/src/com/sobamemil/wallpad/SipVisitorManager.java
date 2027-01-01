package com.sobamemil.wallpad;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.FileObserver;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

public class SipVisitorManager {
    private static final String TAG = "SipVisitor";
    public static final String VISITOR_DIR = "/sdcard/cmx_data/visitor";
    public static final String POST_CHECK_EVENT_ACTION = "com.commax.service.system.publish.POST_CHECK_EVENT";
    public static final String REG_CHECK_EVENT_ACTION = "com.commax.service.system.REG_CHECK_EVENT";
    public static final String EMERGENCY_ACTION = "com.commax.service.system.EMERGENCY";
    public static final String FIRE_OCCUR_NOTIFY_ACTION = "com.commax.system.service.FIRE_OCCUR_NOTIFY";
    public static final String FIRE_RELEASE_NOTIFY_ACTION = "com.commax.system.service.FIRE_RELEASE_NOTIFY";
    public static final String SIPUA_OFFERING_ACTION = "com.commax.service.sipua.SIPUA_OFFERING_ACTION";
    public static final String SIPUA_DISCONNECT_ACTION = "com.commax.service.sipua.SIPUA_DISCONNECT_ACTION";
    public static final String INSERT_VISITOR_ACTION = "com.commax.service.visitor.INSERT_VISITOR_ACTION";

    public static final int EVENT_FRONT_DOOR_OPEN = 33; // RegEventSpcDoorOpen
    public static final int EVENT_ANALOG_LOBBY_OPEN = 39; // RegEventAnalogLobbyDoorOpen

    // Verified from com.commax.security.data.NameSpace on CAP-1400YX
    public static final int EMER_EVENT_OCCUR = 1;
    public static final int EMER_EVENT_STOP = 2;
    public static final int EMER_EVENT_RETURN = 3;
    public static final int EMER_TYPE_EMER = 1;
    public static final int EMER_TYPE_FIRE = 2;
    public static final int EMER_TYPE_GAS = 3;
    public static final int EMER_TYPE_PREV = 4;
    public static final int EMER_TYPE_LADDER = 5;
    public static final int EMER_TYPE_SAFE = 6;
    public static final int EMER_TYPE_LEAK_DETECT = 7;

    public interface Listener {
        void onEntryOrVisitorUpdated(boolean visitorImageUpdated);
        default void onCarArrived(String title, String detail, boolean isVisitor) {}
        default void onComplexEvent(int eventType, String kind, String title, String detail, boolean urgent) {}
        default void onEmergencyEvent(boolean active, int typeCode, String kind, String title, String detail) {}
    }

    public static class VisitorItem {
        public final String filename;
        public final String locationCode; // lobby, front_door, guard, visitor
        public final String locationLabel;
        public final String timestamp;
        public final long lastModified;
        public final boolean encrypted;

        public VisitorItem(String filename, String locationCode, String locationLabel, String timestamp, long lastModified, boolean encrypted) {
            this.filename = filename;
            this.locationCode = locationCode;
            this.locationLabel = locationLabel;
            this.timestamp = timestamp;
            this.lastModified = lastModified;
            this.encrypted = encrypted;
        }

        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("filename", filename);
                o.put("locationCode", locationCode);
                o.put("location", locationLabel);
                o.put("timestamp", timestamp);
                o.put("encrypted", encrypted);
                o.put("url", encrypted ? "" : ("/visitor/" + filename));
            } catch (Exception ignored) {
            }
            return o;
        }
    }

    private final Context context;
    private final Config config;
    private final Listener listener;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService openDoorExec = Executors.newSingleThreadExecutor(new ThreadFactory() {
        @Override
        public Thread newThread(Runnable r) {
            Thread t = new Thread(r, "FrontDoorOpenExec");
            t.setDaemon(true);
            return t;
        }
    });
    private final ExecutorService lobbyDoorExec = Executors.newSingleThreadExecutor(new ThreadFactory() {
        @Override
        public Thread newThread(Runnable r) {
            Thread t = new Thread(r, "LobbyDoorOpenExec");
            t.setDaemon(true);
            return t;
        }
    });
    private final AtomicBoolean frontDoorUnlockInFlight = new AtomicBoolean(false);
    private final AtomicBoolean lobbyDoorUnlockInFlight = new AtomicBoolean(false);
    private final AtomicInteger lobbyCallSeq = new AtomicInteger(0);
    private volatile SipIntercomBridge intercomBridge;

    private volatile boolean running = false;
    private volatile boolean lobbyCalling = false;
    private volatile long lobbyOfferedAtMs = 0L;
    private volatile boolean doorCalling = false;
    private volatile int doorCallSeq = 0;
    private volatile boolean autoOpenPending = false;
    private volatile int autoOpenCountdownSec = 0;
    private volatile String lastEntryLog = "대기 중";
    private volatile long lastCallStartMs = 0L;

    private final Object lock = new Object();
    private List<VisitorItem> visitors = new ArrayList<>();
    private final List<JSONObject> recentCarEvents = new ArrayList<>();
    private String lastTopFilename = "";
    private volatile JSONObject latestNotice = null;
    private volatile long latestNoticeSeq = 0L;

    private FileObserver fileObserver;
    private Thread logcatThread;
    private BroadcastReceiver sipReceiver;
    private Runnable autoOpenRunnable;

    private final BroadcastReceiver receiverImpl = new BroadcastReceiver() {
        @Override
        public void onReceive(Context ctx, Intent intent) {
            if (intent == null || intent.getAction() == null) return;
            String action = intent.getAction();
            Log.i(TAG, "Received broadcast: " + action);
            if (SIPUA_OFFERING_ACTION.equals(action)) {
                lastCallStartMs = System.currentTimeMillis();
                // Wait briefly for SipUA logcat line "Offering ==> Place : ..." if place isn't yet known;
                // logcat listener sets exact place, otherwise check context.
                notifyUpdated(false);
            } else if (SIPUA_DISCONNECT_ACTION.equals(action)) {
                handleCallDisconnected();
            } else if (INSERT_VISITOR_ACTION.equals(action)) {
                rescanVisitorsInternal(true);
            } else if (REG_CHECK_EVENT_ACTION.equals(action)) {
                handleRegCheckEvent(intent);
            } else if (EMERGENCY_ACTION.equals(action)) {
                int emerType = intent.getIntExtra("emer_type", 0);
                int emerState = intent.getIntExtra("emer_state", 0);
                handleEmergencyValues(emerType, emerState);
            } else if (FIRE_OCCUR_NOTIFY_ACTION.equals(action)) {
                handleEmergencyValues(EMER_TYPE_FIRE, EMER_EVENT_OCCUR);
            } else if (FIRE_RELEASE_NOTIFY_ACTION.equals(action)) {
                handleEmergencyValues(EMER_TYPE_FIRE, EMER_EVENT_RETURN);
            }
        }
    };

    public SipVisitorManager(Context context, Config config, Listener listener) {
        this.context = context != null ? context.getApplicationContext() : null;
        this.config = config;
        this.listener = listener;
    }

    public void setIntercomBridge(SipIntercomBridge bridge) {
        this.intercomBridge = bridge;
    }

    public void start() {
        if (running) return;
        running = true;

        rescanVisitorsInternal(false);

        IntentFilter filter = new IntentFilter();
        filter.addAction(SIPUA_OFFERING_ACTION);
        filter.addAction(SIPUA_DISCONNECT_ACTION);
        filter.addAction(INSERT_VISITOR_ACTION);
        filter.addAction(REG_CHECK_EVENT_ACTION);
        filter.addAction(EMERGENCY_ACTION);
        filter.addAction(FIRE_OCCUR_NOTIFY_ACTION);
        filter.addAction(FIRE_RELEASE_NOTIFY_ACTION);
        sipReceiver = receiverImpl;
        try {
            context.registerReceiver(sipReceiver, filter);
        } catch (Exception e) {
            Log.e(TAG, "registerReceiver failed", e);
        }

        startFileObserver();
        startLogcatWatcher();
        startPeriodicScan();
    }

    public void stop() {
        running = false;
        cancelAutoOpenTimerInternal();
        if (sipReceiver != null) {
            try {
                context.unregisterReceiver(sipReceiver);
            } catch (Exception ignored) {
            }
            sipReceiver = null;
        }
        if (fileObserver != null) {
            try {
                fileObserver.stopWatching();
            } catch (Exception ignored) {
            }
            fileObserver = null;
        }
        if (logcatThread != null) {
            logcatThread.interrupt();
            logcatThread = null;
        }
        openDoorExec.shutdownNow();
        lobbyDoorExec.shutdownNow();
    }

    public void rescanVisitors() {
        rescanVisitorsInternal(false);
    }

    public boolean isCallActive() {
        return lobbyCalling || doorCalling;
    }

    public void setLastEntryLog(String message) {
        if (message == null || message.trim().isEmpty()) return;
        lastEntryLog = message.trim();
    }

    public boolean openLobbyDoor() {
        if (!lobbyDoorUnlockInFlight.compareAndSet(false, true)) {
            lastEntryLog = nowStr() + " 공동현관 열기 진행 중 (중복 요청 무시)";
            Log.w(TAG, lastEntryLog);
            notifyUpdated(false);
            return false;
        }
        cancelAutoOpenTimerInternal();
        final boolean wasLobbyCalling = lobbyCalling;
        final int clearToken = lobbyCallSeq.incrementAndGet();
        if (wasLobbyCalling) {
            mainHandler.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (lobbyCallSeq.get() == clearToken && lobbyCalling) {
                        lobbyCalling = false;
                        notifyUpdated(false);
                    }
                }
            }, 5000L);
        }
        try {
            lobbyDoorExec.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        SipIntercomBridge bridge = intercomBridge;
                        String lobbyIp = "";
                        if (bridge != null) {
                            if (wasLobbyCalling) {
                                final long minCapturedAtMs = lobbyOfferedAtMs - 5000L;
                                lobbyIp = bridge.getLobbyIpForOpen(true, minCapturedAtMs, SipIntercomBridge.LOBBY_RECENT_IP_MAX_AGE_MS);
                                long deadline = System.currentTimeMillis() + 600L;
                                while (lobbyIp.isEmpty() && lobbyCalling && System.currentTimeMillis() < deadline) {
                                    try {
                                        Thread.sleep(100L);
                                    } catch (InterruptedException ignored) {
                                        break;
                                    }
                                    lobbyIp = bridge.getLobbyIpForOpen(true, minCapturedAtMs, SipIntercomBridge.LOBBY_RECENT_IP_MAX_AGE_MS);
                                }
                            } else {
                                lobbyIp = bridge.getLobbyIpForOpen(false, 0L, SipIntercomBridge.LOBBY_RECENT_IP_MAX_AGE_MS);
                            }
                        }
                        if (!lobbyIp.isEmpty() && bridge != null) {
                            boolean ok = bridge.sendSipLobbyDoorOpen(lobbyIp);
                            if (ok) {
                                lastEntryLog = nowStr() + " 공동현관 열기 성공 (SIP " + lobbyIp + ")";
                                Log.i(TAG, lastEntryLog);
                            } else {
                                String detail = bridge != null ? bridge.getLastLobbyDoorOpenFailure() : "";
                                lastEntryLog = SipIntercomBridge.formatLobbyDoorOpenFailureLog(
                                        nowStr(), lobbyIp, detail);
                                Log.w(TAG, lastEntryLog);
                            }
                            notifyUpdated(false);
                        } else if (wasLobbyCalling) {
                            sendPostCheckEvent(EVENT_ANALOG_LOBBY_OPEN);
                            lastEntryLog = nowStr() + " 공동현관 열기 폴백 전송 (로비 IP 미수신, Event 39)";
                            Log.w(TAG, lastEntryLog);
                            notifyUpdated(false);
                        } else {
                            lastEntryLog = nowStr() + " 공동현관 호출 이력이 없어 열 수 없습니다 (호출 시 열기 가능)";
                            Log.w(TAG, lastEntryLog);
                            notifyUpdated(false);
                        }
                    } finally {
                        lobbyDoorUnlockInFlight.set(false);
                    }
                }
            });
        } catch (RuntimeException e) {
            lobbyDoorUnlockInFlight.set(false);
            throw e;
        }
        return true;
    }

    public boolean openFrontDoor() {
        if (!frontDoorUnlockInFlight.compareAndSet(false, true)) {
            lastEntryLog = nowStr() + " 우리집 현관 열기 진행 중 (중복 요청 무시)";
            Log.w(TAG, lastEntryLog);
            notifyUpdated(false);
            return false;
        }
        cancelAutoOpenTimerInternal();
        final int clearToken = ++doorCallSeq;
        if (doorCalling) {
            mainHandler.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (doorCallSeq == clearToken && doorCalling) {
                        doorCalling = false;
                        notifyUpdated(false);
                    }
                }
            }, 5000L);
        }
        try {
            openDoorExec.execute(new Runnable() {
                @Override
                public void run() {
                    boolean asyncDelegated = false;
                    try {
                        final SipIntercomBridge bridge = intercomBridge;
                        if (bridge != null) {
                            final AtomicBoolean unlockedOnce = new AtomicBoolean(false);
                            asyncDelegated = true;
                            try {
                                bridge.openFrontDoorWithPowerWake(new Runnable() {
                                    @Override
                                    public void run() {
                                        sendPostCheckEvent(EVENT_FRONT_DOOR_OPEN);
                                    }
                                }, new Runnable() {
                                    @Override
                                    public void run() {
                                        try {
                                            lastEntryLog = nowStr() + " 우리집 현관 열기 전송 (선로 기동 후 Event 33)";
                                            Log.i(TAG, lastEntryLog);
                                            notifyUpdated(false);
                                        } finally {
                                            if (unlockedOnce.compareAndSet(false, true)) {
                                                frontDoorUnlockInFlight.set(false);
                                            }
                                        }
                                    }
                                });
                            } catch (Throwable t) {
                                if (unlockedOnce.compareAndSet(false, true)) {
                                    frontDoorUnlockInFlight.set(false);
                                }
                                throw t;
                            }
                        } else {
                            sendPostCheckEvent(EVENT_FRONT_DOOR_OPEN);
                            lastEntryLog = nowStr() + " 우리집 현관 열기 전송 (Event 33)";
                            Log.i(TAG, lastEntryLog);
                            notifyUpdated(false);
                        }
                    } finally {
                        if (!asyncDelegated) {
                            frontDoorUnlockInFlight.set(false);
                        }
                    }
                }
            });
        } catch (RuntimeException e) {
            frontDoorUnlockInFlight.set(false);
            throw e;
        }
        return true;
    }

    public void dismissCall() {
        lobbyCalling = false;
        doorCalling = false;
        doorCallSeq++;
        cancelAutoOpenTimerInternal();
        lastEntryLog = nowStr() + " 호출 알림 닫힘";
        Log.i(TAG, lastEntryLog);
        notifyUpdated(false);
    }

    public boolean openVideoCall() {
        boolean isFront = doorCalling;
        if (isFront) {
            monitorFrontDoor();
        }
        try {
            Intent sip = new Intent();
            sip.setClassName("com.commax.sipua", "com.commax.sipua.view.SipCallViewBackground");
            sip.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
            context.startActivity(sip);
            lastEntryLog = nowStr() + " 영상통화 화면 실행";
            Log.i(TAG, lastEntryLog);
            notifyUpdated(false);
            return true;
        } catch (Exception e) {
            Log.w(TAG, "SipCallViewBackground launch fallback: " + e.getMessage());
        }
        try {
            if (!isFront) {
                monitorFrontDoor();
            }
            Intent pd = context.getPackageManager().getLaunchIntentForPackage("com.commax.phonedoor");
            if (pd == null) {
                pd = context.getPackageManager().getLaunchIntentForPackage("com.commax.dialer");
            }
            if (pd != null) {
                pd.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                context.startActivity(pd);
                lastEntryLog = nowStr() + " 통화 앱 실행";
                Log.i(TAG, lastEntryLog);
                notifyUpdated(false);
                return true;
            }
        } catch (Exception e2) {
            Log.e(TAG, "openVideoCall fallback error: " + e2.getMessage());
        }
        return false;
    }

    public void cancelLobbyAutoOpen() {
        boolean hadPending = autoOpenPending;
        cancelAutoOpenTimerInternal();
        if (hadPending) {
            lastEntryLog = nowStr() + " 공동현관 자동열기 취소됨";
            Log.i(TAG, lastEntryLog);
            notifyUpdated(false);
        }
    }

    public boolean monitorFrontDoor() {
        try {
            Intent intent = new Intent("android.intent.action.NEW_OUTGOING_CALL");
            intent.putExtra("android.intent.extra.PHONE_NUMBER", "#201");
            context.sendBroadcast(intent);
            lastEntryLog = nowStr() + " 우리집 현관 카메라 호출 (#201)";
            notifyUpdated(false);
            return true;
        } catch (Exception e) {
            Log.e(TAG, "monitorFrontDoor error", e);
            return false;
        }
    }

    public byte[] readLatestVisitorBytes() {
        VisitorItem top;
        synchronized (lock) {
            top = visitors.isEmpty() ? null : visitors.get(0);
        }
        if (top == null || top.encrypted) return null;
        File f = new File(VISITOR_DIR, top.filename);
        if (!f.isFile() || !f.canRead() || !isPlainJpeg(f)) return null;
        FileInputStream fis = null;
        try {
            fis = new FileInputStream(f);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int r;
            while ((r = fis.read(buf)) != -1) {
                bos.write(buf, 0, r);
            }
            return bos.toByteArray();
        } catch (Exception e) {
            Log.w(TAG, "readLatestVisitorBytes failed: " + e.getMessage());
            return null;
        } finally {
            if (fis != null) try { fis.close(); } catch (Exception ignored) {}
        }
    }

    public JSONObject toJson() {
        JSONObject root = new JSONObject();
        try {
            String mode = config.getLobbyAutoOpenMode();
            root.put("lobbyCalling", lobbyCalling);
            root.put("doorCalling", doorCalling);
            root.put("autoOpenMode", mode);
            root.put("autoOpenEnabled", !"off".equals(mode));
            root.put("autoOpenModeLabel", modeToLabel(mode));
            root.put("autoOpenPending", autoOpenPending);
            root.put("autoOpenCountdownSec", autoOpenCountdownSec);
            root.put("lastEntryLog", lastEntryLog);

            JSONArray arr = new JSONArray();
            VisitorItem latest = null;
            synchronized (lock) {
                if (!visitors.isEmpty()) {
                    latest = visitors.get(0);
                }
                for (VisitorItem item : visitors) {
                    arr.put(item.toJson());
                }
            }
            if (latest != null) {
                root.put("lastVisitor", latest.toJson());
            } else {
                root.put("lastVisitor", JSONObject.NULL);
            }
            root.put("visitors", arr);
            JSONArray carArr = new JSONArray();
            JSONObject lastCar = null;
            synchronized (lock) {
                if (!recentCarEvents.isEmpty()) {
                    lastCar = recentCarEvents.get(0);
                }
                for (JSONObject ce : recentCarEvents) {
                    carArr.put(ce);
                }
            }
            root.put("carEvents", carArr);
            root.put("lastCarEvent", lastCar != null ? lastCar : JSONObject.NULL);
            JSONObject notice = latestNotice;
            root.put("latestNotice", notice != null ? notice : JSONObject.NULL);
        } catch (Exception e) {
            Log.e(TAG, "toJson error", e);
        }
        return root;
    }

    private void handleRegCheckEvent(Intent intent) {
        try {
            android.os.Bundle extras = intent.getExtras();
            if (extras == null) return;
            int evtType = intent.getIntExtra("type", -1);
            String rawDummy = intent.getStringExtra("dummy");
            handleRegCheckEventValues(evtType, rawDummy);
        } catch (Exception e) {
            Log.w(TAG, "handleRegCheckEvent error: " + e.getMessage());
        }
    }

    void handleRegCheckEventValues(int evtType, String rawDummy) {
        try {
            String dummy = rawDummy != null ? rawDummy.trim() : "";
            Log.i(TAG, "REG_CHECK_EVENT: type=" + evtType + " dummy=" + dummy);

            String kind;
            String title;
            String detail;
            String voiceMessage = "";
            boolean showBanner = true;
            boolean speak = false;
            boolean carArrived = false;
            boolean carIsVisitor = false;

            switch (evtType) {
                case 1:
                case 2: {
                    boolean isIn = (evtType == 1);
                    String carRaw = "";
                    String regDate = "";
                    if (dummy.startsWith("{")) {
                        try {
                            JSONObject dj = new JSONObject(dummy);
                            carRaw = dj.optString("car", "").trim();
                            regDate = dj.optString("reg_date", "").trim();
                        } catch (Exception ignored) {
                        }
                    }
                    boolean isReserved = carRaw.length() > 1 && (carRaw.startsWith("V") || carRaw.startsWith("v"));
                    String plate = isReserved ? carRaw.substring(1).trim() : carRaw;
                    kind = isIn ? "car" : "car_out";
                    title = isIn
                            ? (isReserved ? "방문 차량 입차" : "차량 입차")
                            : (isReserved ? "방문 차량 출차" : "차량 출차");
                    String platePrefix = plate.isEmpty() ? "" : (plate + " ");
                    detail = isIn
                            ? (platePrefix + (isReserved ? "방문 예약 차량이 입차했습니다." : "차량이 입차했습니다."))
                            : (platePrefix + "차량이 출차했습니다.");

                    String carLabel = title + (plate.isEmpty() ? "" : (" · " + plate));
                    String carTs = !regDate.isEmpty() ? regDate : fullNowStr();
                    JSONObject carObj = new JSONObject();
                    carObj.put("direction", isIn ? "in" : "out");
                    carObj.put("reserved", isReserved);
                    carObj.put("plate", plate);
                    carObj.put("label", carLabel);
                    carObj.put("timestamp", carTs);
                    synchronized (lock) {
                        recentCarEvents.add(0, carObj);
                        while (recentCarEvents.size() > 10) {
                            recentCarEvents.remove(recentCarEvents.size() - 1);
                        }
                    }
                    showBanner = isIn;
                    speak = isIn;
                    if (isIn) {
                        voiceMessage = isReserved ? "방문 차량이 입차했습니다." : "차량이 입차했습니다.";
                        carArrived = true;
                        carIsVisitor = isReserved;
                    }
                    break;
                }
                case 3:
                    kind = "parcel";
                    title = "택배 도착";
                    detail = "무인택배함에 택배가 도착했습니다.";
                    break;
                case 4:
                    lastEntryLog = nowStr() + " 택배 수령 완료";
                    notifyUpdated(false);
                    return;
                case 2002:
                case 2003:
                case 2004:
                    kind = "parcel";
                    title = "스마트 우편·택배 도착";
                    detail = "스마트 우편함에 새 우편 또는 택배가 도착했습니다.";
                    break;
                case 5:
                case 3001:
                case 3002:
                    Log.d(TAG, "Ignored notice/vote REG_CHECK_EVENT type=" + evtType);
                    return;
                case 3003:
                    kind = "car";
                    title = "전기차 충전 완료";
                    detail = "전기차 충전이 완료되었습니다.";
                    break;
                case 2000:
                case 2001:
                    kind = "family";
                    title = "가족 귀가";
                    detail = "가족이 공동현관을 통과해 귀가했습니다.";
                    break;
                case 6:
                    kind = "safety";
                    title = "도어락 비밀번호 오류";
                    detail = "우리집 현관 도어락 비밀번호 오류가 감지되었습니다.";
                    speak = true;
                    break;
                case 8:
                    kind = "safety";
                    title = "피난사다리 동작";
                    detail = "피난사다리 동작이 감지되었습니다.";
                    break;
                case 9:
                case 10:
                    kind = "safety";
                    title = "주차장 비상벨";
                    detail = dummy.isEmpty() ? "주차장 비상벨이 동작했습니다." : ("주차장 비상벨: " + dummy);
                    break;
                case 1006:
                    kind = "safety";
                    title = "지진 알림";
                    detail = "지진 비상 알림이 수신되었습니다.";
                    break;
                default:
                    Log.d(TAG, "Ignored internal REG_CHECK_EVENT type=" + evtType);
                    return;
            }

            JSONObject o = new JSONObject();
            o.put("id", ++latestNoticeSeq);
            o.put("kind", kind);
            o.put("title", title);
            o.put("detail", detail);
            if (!voiceMessage.isEmpty()) {
                o.put("voiceMessage", voiceMessage);
            }
            o.put("showBanner", showBanner);
            o.put("speak", speak);
            o.put("timestamp", nowStr());
            latestNotice = o;
            lastEntryLog = nowStr() + " " + title + ": " + detail;
            notifyUpdated(false);
            if (carArrived && listener != null) {
                listener.onCarArrived(title, detail, carIsVisitor);
            } else if (evtType != 1 && evtType != 2 && listener != null) {
                boolean urgent = "safety".equals(kind);
                listener.onComplexEvent(evtType, kind, title, detail, urgent);
            }
        } catch (Exception e) {
            Log.w(TAG, "handleRegCheckEvent error: " + e.getMessage());
        }
    }

    void handleEmergencyValues(int emerType, int emerState) {
        Log.w(TAG, "EMERGENCY broadcast: emer_type=" + emerType + " emer_state=" + emerState);
        boolean active = (emerState == EMER_EVENT_OCCUR);
        boolean released = (emerState == EMER_EVENT_STOP || emerState == EMER_EVENT_RETURN);
        if (!active && !released) return;

        String kind = "safety";
        String label;
        switch (emerType) {
            case EMER_TYPE_FIRE:
                label = "화재 경보";
                break;
            case EMER_TYPE_GAS:
                label = "가스 누출 경보";
                break;
            case EMER_TYPE_PREV:
                label = "방범 침입 경보";
                break;
            case EMER_TYPE_LADDER:
                label = "피난사다리 동작 경보";
                break;
            case EMER_TYPE_LEAK_DETECT:
                label = "누수 감지 경보";
                break;
            case EMER_TYPE_SAFE:
                label = "안심 비상 경보";
                break;
            case EMER_TYPE_EMER:
                label = "비상 호출 경보";
                break;
            default:
                label = "세대 비상 경보";
                break;
        }

        String title = active ? label : (label + " 해제");
        String detail = active
                ? ("우리집 월패드에서 " + label + "가 발생했습니다. 즉시 확인하세요.")
                : (label + "가 정상 해제되었습니다.");
        lastEntryLog = nowStr() + " " + title;
        notifyUpdated(false);
        if (listener != null) {
            listener.onEmergencyEvent(active, emerType, kind, title, detail);
        }
    }

    public static String modeToLabel(String mode) {
        if ("immediate".equals(mode)) return "즉시 열기";
        if ("delay_2s".equals(mode)) return "지연 열기 (2초)";
        return "꺼짐";
    }

    public static String labelToMode(String label) {
        if (label == null) return "off";
        String s = label.trim();
        if ("immediate".equalsIgnoreCase(s) || s.contains("즉시")) return "immediate";
        if ("delay_2s".equalsIgnoreCase(s) || s.contains("지연") || s.contains("2")) return "delay_2s";
        return "off";
    }

    private void sendPostCheckEvent(int eventType) {
        if (context == null) return;
        try {
            Intent intent = new Intent(POST_CHECK_EVENT_ACTION);
            intent.putExtra("remote", false);
            intent.putExtra("type", eventType);
            intent.putExtra("dummy", "");
            context.sendBroadcast(intent);
        } catch (Exception e) {
            Log.e(TAG, "sendPostCheckEvent failed for type=" + eventType, e);
        }
    }

    private void startFileObserver() {
        File dir = new File(VISITOR_DIR);
        if (!dir.exists()) {
            Log.w(TAG, "Visitor directory not found: " + VISITOR_DIR);
        }
        int mask = FileObserver.CREATE | FileObserver.CLOSE_WRITE | FileObserver.MOVED_TO | FileObserver.DELETE;
        fileObserver = new FileObserver(VISITOR_DIR, mask) {
            @Override
            public void onEvent(int event, String path) {
                if (!running || path == null) return;
                if (path.toLowerCase(Locale.US).endsWith(".jpg")) {
                    mainHandler.postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            rescanVisitorsInternal(true);
                        }
                    }, 100L);
                }
            }
        };
        try {
            fileObserver.startWatching();
        } catch (Exception e) {
            Log.w(TAG, "FileObserver start failed: " + e.getMessage());
        }
    }

    private void startPeriodicScan() {
        mainHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (!running) return;
                rescanVisitorsInternal(false);
                // Clear stale ringing status after 90 seconds if disconnect was missed
                if ((lobbyCalling || doorCalling) && System.currentTimeMillis() - lastCallStartMs > 90000L) {
                    lobbyCalling = false;
                    doorCalling = false;
                    notifyUpdated(false);
                }
                mainHandler.postDelayed(this, 30000L);
            }
        }, 30000L);
    }

    private void startLogcatWatcher() {
        logcatThread = new Thread(new Runnable() {
            @Override
            public void run() {
                while (running) {
                    Process proc = null;
                    BufferedReader reader = null;
                    try {
                        // -T 1 prevents replaying historical SipUA logs on startup
                        proc = Runtime.getRuntime().exec(new String[]{"logcat", "-v", "time", "-T", "1", "-s", "SipUA:I"});
                        reader = new BufferedReader(new InputStreamReader(proc.getInputStream()));
                        String line;
                        while (running && (line = reader.readLine()) != null) {
                            handleSipLogLine(line);
                        }
                    } catch (Exception e) {
                        Log.w(TAG, "logcat watcher error: " + e.getMessage());
                    } finally {
                        if (reader != null) try { reader.close(); } catch (Exception ignored) {}
                        if (proc != null) try { proc.destroy(); } catch (Exception ignored) {}
                    }
                    try {
                        Thread.sleep(5000L);
                    } catch (InterruptedException e) {
                        break;
                    }
                }
            }
        }, "SipLogWatcher");
        logcatThread.setDaemon(true);
        logcatThread.start();
    }

    private void handleSipLogLine(String line) {
        if (line == null) return;
        if (line.contains("Offering ==> Place :")) {
            int place = extractIntAfter(line, "Place :");
            Log.i(TAG, "SipUA offering detected, place=" + place);
            if (place == 5) {
                handleLobbyOffering();
            } else if (place == 2) {
                lastCallStartMs = System.currentTimeMillis();
                doorCalling = true;
                doorCallSeq++;
                lastEntryLog = nowStr() + " 우리집 현관 호출 수신";
                notifyUpdated(false);
            }
        } else if (line.contains("Disconnected ==> Place :")) {
            handleCallDisconnected();
        }
    }

    private void handleLobbyOffering() {
        long now = System.currentTimeMillis();
        lastCallStartMs = now;
        lobbyOfferedAtMs = now;
        lobbyCalling = true;
        lobbyCallSeq.incrementAndGet();
        String mode = config.getLobbyAutoOpenMode();
        if ("immediate".equals(mode)) {
            lastEntryLog = nowStr() + " 공동현관 호출 → 즉시 자동열기 실행";
            Log.i(TAG, lastEntryLog);
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    openLobbyDoor();
                }
            });
        } else if ("delay_2s".equals(mode)) {
            startLobbyDelayTimer();
        } else {
            lastEntryLog = nowStr() + " 공동현관 호출 수신 (수동 모드)";
            notifyUpdated(false);
        }
    }

    private void handleCallDisconnected() {
        boolean changed = lobbyCalling || doorCalling || autoOpenPending;
        lobbyCalling = false;
        doorCalling = false;
        lobbyCallSeq.incrementAndGet();
        doorCallSeq++;
        cancelAutoOpenTimerInternal();
        if (changed) {
            notifyUpdated(false);
        }
    }

    private void startLobbyDelayTimer() {
        cancelAutoOpenTimerInternal();
        autoOpenPending = true;
        autoOpenCountdownSec = 2;
        lastEntryLog = nowStr() + " 공동현관 호출 → 2초 후 자동열기 대기";
        notifyUpdated(false);

        autoOpenRunnable = new Runnable() {
            @Override
            public void run() {
                if (!running || !autoOpenPending) return;
                autoOpenCountdownSec--;
                if (autoOpenCountdownSec <= 0) {
                    autoOpenPending = false;
                    autoOpenCountdownSec = 0;
                    openLobbyDoor();
                } else {
                    notifyUpdated(false);
                    mainHandler.postDelayed(this, 1000L);
                }
            }
        };
        mainHandler.postDelayed(autoOpenRunnable, 1000L);
    }

    private void cancelAutoOpenTimerInternal() {
        autoOpenPending = false;
        autoOpenCountdownSec = 0;
        if (autoOpenRunnable != null) {
            mainHandler.removeCallbacks(autoOpenRunnable);
            autoOpenRunnable = null;
        }
    }

    private void rescanVisitorsInternal(boolean fromEvent) {
        File dir = new File(VISITOR_DIR);
        if (!dir.isDirectory()) return;
        File[] files = dir.listFiles();
        if (files == null) return;

        List<File> jpgs = new ArrayList<>();
        for (File f : files) {
            if (f.isFile() && f.length() > 128 && f.getName().toLowerCase(Locale.US).endsWith(".jpg")) {
                jpgs.add(f);
            }
        }
        Collections.sort(jpgs, new Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                return Long.compare(b.lastModified(), a.lastModified());
            }
        });

        List<VisitorItem> parsed = new ArrayList<>();
        int max = Math.min(24, jpgs.size());
        for (int i = 0; i < max; i++) {
            parsed.add(parseVisitorFile(jpgs.get(i)));
        }

        boolean newTop = false;
        synchronized (lock) {
            String topName = parsed.isEmpty() ? "" : parsed.get(0).filename;
            if (!topName.isEmpty() && !topName.equals(lastTopFilename)) {
                lastTopFilename = topName;
                newTop = true;
            }
            visitors = parsed;
        }

        if (fromEvent || newTop) {
            notifyUpdated(newTop);
        }
    }

    private static VisitorItem parseVisitorFile(File f) {
        String name = f.getName();
        String base = name.endsWith(".jpg") ? name.substring(0, name.length() - 4) : name;
        String[] parts = base.split("-");

        String timestamp = "";
        String locCode = "visitor";
        String locLabel = "방문자";

        // Format observed on CAP-1400YX:
        // <MAC>-<dong>-<ho>-<uid>-<YYYY>-<MM>-<DD>-<HH>-<mm>-<ss>-1-0-<placeFlag>-0.jpg
        // Observed empirically: placeFlag 1 = 공동현관 (Lobby), placeFlag 0 = 세대현관 (Front Door)
        if (parts.length >= 14) {
            timestamp = parts[4] + "-" + parts[5] + "-" + parts[6] + " " + parts[7] + ":" + parts[8] + ":" + parts[9];
            String placeFlag = parts[12];
            if ("1".equals(placeFlag)) {
                locCode = "lobby";
                locLabel = "공동현관";
            } else if ("0".equals(placeFlag)) {
                locCode = "front_door";
                locLabel = "우리집 현관";
            } else if ("2".equals(placeFlag) || "3".equals(placeFlag)) {
                locCode = "guard";
                locLabel = "경비실";
            }
        } else {
            timestamp = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.KOREA).format(new Date(f.lastModified()));
        }

        boolean encrypted = !isPlainJpeg(f);
        return new VisitorItem(name, locCode, locLabel, timestamp, f.lastModified(), encrypted);
    }

    private static boolean isPlainJpeg(File f) {
        FileInputStream fis = null;
        try {
            fis = new FileInputStream(f);
            byte[] hdr = new byte[3];
            int n = fis.read(hdr);
            return n == 3 && (hdr[0] & 0xFF) == 0xFF && (hdr[1] & 0xFF) == 0xD8 && (hdr[2] & 0xFF) == 0xFF;
        } catch (Exception ignored) {
            return false;
        } finally {
            if (fis != null) try { fis.close(); } catch (Exception ignored) {}
        }
    }

    private static int extractIntAfter(String text, String marker) {
        int idx = text.indexOf(marker);
        if (idx < 0) return -1;
        StringBuilder sb = new StringBuilder();
        for (int i = idx + marker.length(); i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isDigit(c)) {
                sb.append(c);
            } else if (sb.length() > 0) {
                break;
            }
        }
        if (sb.length() == 0) return -1;
        try {
            return Integer.parseInt(sb.toString());
        } catch (Exception e) {
            return -1;
        }
    }

    private void notifyUpdated(boolean imageChanged) {
        if (listener != null) {
            listener.onEntryOrVisitorUpdated(imageChanged);
        }
    }

    private static String nowStr() {
        return new SimpleDateFormat("HH:mm:ss", Locale.KOREA).format(new Date());
    }

    private static String fullNowStr() {
        return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.KOREA).format(new Date());
    }
}
