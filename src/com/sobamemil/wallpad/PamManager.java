package com.sobamemil.wallpad;

import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.ServiceConnection;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;
import com.commax.adapter.aidl.IAdapter;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;

/**
 * Universal Commax PAM manager.
 * Discovers all apartment devices dynamically from cmxdb.db (defensive against firmware
 * schema differences) and classifies by both device name and subDevice capability sorts.
 */
public class PamManager implements WallpadDriver {
    private static final String TAG = "PamManager";
    private static final String PAM_DB_PATH = "/data/commax/app/var/cmxdb.db";
    private static final String PAM_ACTION = "com.commax.services.AdapterService.PAM_ACTION";
    private static final String ELEVATOR_WALLPAD_ACTION = "com.commax.elevator.nonelocalserver.ELEVATOR_CALLED_ACTION_WALLPAD";
    private static final String ELEVATOR_VOICE_ACTION = "com.commax.smarthomevoice.VOICE_ELEVATOR_CALLED_ACTION";
    private static final String PAM_PACKAGE = "com.commax.pam.service";
    private static final String PAM_BIND_ACTION = "com.commax.adapter.aidl.IAdapter";

    public interface Listener {
        void onPamDeviceChanged(DeviceState device);
        void onPamSnapshotReady();
        void onWallElevatorCall(String direction);
    }

    public static class SubState {
        public final String subUuid;
        public final String sort;
        public final String type;
        public volatile String value;
        public volatile String precision;
        public volatile String scale;
        public volatile long updatedAt;

        public SubState(String subUuid, String sort, String type, String value, String precision, String scale) {
            this.subUuid = subUuid;
            this.sort = sort;
            this.type = type;
            this.value = value;
            this.precision = precision;
            this.scale = scale;
            this.updatedAt = System.currentTimeMillis();
        }
    }

    public static class DeviceState {
        public final String rootUuid;
        public final String rootDevice;
        public final String commaxDevice;
        public final int deviceNumber;
        public final String nickName;
        public volatile String category;
        public volatile String defaultName;
        public volatile String displayName;
        public volatile String room;
        public volatile boolean hidden;
        public volatile int order;
        public final boolean visible;
        public final Map<String, SubState> subsByUuid = new ConcurrentHashMap<>();
        public final Map<String, SubState> subsBySort = new ConcurrentHashMap<>();

        public DeviceState(String rootUuid, String rootDevice, String commaxDevice,
                           int deviceNumber, String nickName, String displayName, boolean visible) {
            this.rootUuid = rootUuid;
            this.rootDevice = rootDevice;
            this.commaxDevice = commaxDevice;
            this.deviceNumber = deviceNumber;
            this.nickName = nickName;
            this.category = normalizeCategory(commaxDevice);
            this.defaultName = displayName;
            this.displayName = displayName;
            this.room = "common";
            this.hidden = false;
            this.order = deviceNumber;
            this.visible = visible;
        }

        public String getVal(String sort, String fallback) {
            SubState s = subsBySort.get(sort);
            return (s != null && s.value != null) ? s.value : fallback;
        }

        public SubState findFirstSub(String... sorts) {
            for (int i = 0; i < sorts.length; i++) {
                SubState s = subsBySort.get(sorts[i]);
                if (s != null) return s;
            }
            return null;
        }

        public String getFirstVal(String fallback, String... sorts) {
            SubState s = findFirstSub(sorts);
            return (s != null && s.value != null) ? s.value : fallback;
        }

        public double getScaledDouble(String sort, double fallback) {
            SubState s = subsBySort.get(sort);
            if (s == null || s.value == null || s.value.isEmpty()) return fallback;
            try {
                double v = Double.parseDouble(s.value);
                int prec = (s.precision != null && !s.precision.isEmpty()) ? Integer.parseInt(s.precision) : 0;
                return (prec > 0 && prec <= 6) ? v / Math.pow(10.0, prec) : v;
            } catch (Exception ignored) {
                return fallback;
            }
        }
    }

    private final Context context;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Map<String, DeviceState> devices = new ConcurrentHashMap<>();
    private final List<Listener> listeners = Collections.synchronizedList(new ArrayList<Listener>());
    private final ExecutorService pamEventExec = Executors.newSingleThreadExecutor(new ThreadFactory() {
        @Override
        public Thread newThread(Runnable r) {
            Thread t = new Thread(r, "PamEventWorker");
            t.setDaemon(true);
            return t;
        }
    });

    private volatile DeviceCustomization customization = DeviceCustomization.empty();
    private volatile IAdapter adapter;
    private volatile boolean bound = false;
    private volatile boolean registered = false;
    private volatile boolean running = false;

    private final BroadcastReceiver pamReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context ctx, Intent intent) {
            if (intent == null) return;
            String action = intent.getAction();
            if (ELEVATOR_WALLPAD_ACTION.equals(action) || ELEVATOR_VOICE_ACTION.equals(action)) {
                notifyWallElevatorCall("down");
                return;
            }
            if (!PAM_ACTION.equals(action)) return;
            final String eventString = intent.getStringExtra("eventString");
            if (eventString == null || eventString.isEmpty()) return;
            try {
                pamEventExec.execute(new Runnable() {
                    @Override public void run() { handlePamEvent(eventString); }
                });
            } catch (Exception ignored) {}
        }
    };

    private final ServiceConnection serviceConnection = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder service) {
            adapter = IAdapter.Stub.asInterface(service);
            bound = (adapter != null);
            Log.i(TAG, "PAM AIDL bound: " + name + " bound=" + bound);
            if (devices.isEmpty()) loadFromDb();
            else notifySnapshot();
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            adapter = null;
            bound = false;
            Log.w(TAG, "PAM AIDL disconnected: " + name);
            notifySnapshot();
            scheduleBindRetry();
        }
    };

    public PamManager(Context context) {
        this.context = context.getApplicationContext();
    }

    @Override
    public String getDriverId() {
        return WallpadDriverFactory.DRIVER_COMMAX;
    }

    @Override
    public String getVendorName() {
        return "Commax";
    }

    @Override
    public String getVendorLabelKo() {
        return "코맥스";
    }

    @Override
    public String getModelLabel() {
        return "Universal PAM";
    }

    @Override
    public boolean hasNativeVendorHome() {
        return true;
    }

    @Override
    public boolean hasNativeCctv() {
        return true;
    }

    @Override
    public boolean isConnected() {
        return isPamBound();
    }

    @Override
    public void loadDevices() {
        loadFromDb();
    }

    @Override
    public void addListener(Listener l) {
        if (l != null && !listeners.contains(l)) listeners.add(l);
    }

    public void setCustomization(DeviceCustomization dc) {
        this.customization = (dc != null) ? dc : DeviceCustomization.empty();
        for (DeviceState d : devices.values()) {
            applyCustomizationToDevice(d, this.customization);
        }
        notifySnapshot();
    }

    public DeviceCustomization getCustomization() {
        return customization;
    }

    public void start() {
        running = true;
        loadFromDb();
        registerReceiver();
        bindPamService();
    }

    public void stop() {
        running = false;
        mainHandler.removeCallbacksAndMessages(null);
        if (registered) {
            try { context.unregisterReceiver(pamReceiver); } catch (Exception ignored) {}
            registered = false;
        }
        if (bound) {
            try { context.unbindService(serviceConnection); } catch (Exception ignored) {}
            bound = false;
            adapter = null;
        }
        pamEventExec.shutdownNow();
    }

    public boolean isPamBound() {
        return bound && adapter != null;
    }

    public List<DeviceState> getAllDevices() {
        List<DeviceState> list = new ArrayList<>(devices.values());
        sortDevices(list);
        return list;
    }

    public List<DeviceState> getDevicesByCategory(String category) {
        String norm = normalizeCategory(category);
        List<DeviceState> out = new ArrayList<>();
        for (DeviceState d : devices.values()) {
            if (norm.equals(resolveCategory(d))) out.add(d);
        }
        sortDevices(out);
        return out;
    }

    public DeviceState getDeviceByUuid(String rootUuid) {
        return rootUuid == null ? null : devices.get(rootUuid);
    }

    public DeviceState findDevice(String commaxDevice, int deviceNumber) {
        for (DeviceState d : devices.values()) {
            if (commaxDevice.equals(d.commaxDevice) && d.deviceNumber == deviceNumber) return d;
        }
        String norm = normalizeCategory(commaxDevice);
        for (DeviceState d : devices.values()) {
            if (norm.equals(resolveCategory(d)) && d.deviceNumber == deviceNumber) return d;
        }
        return null;
    }

    public int countDevices(String commaxDevice) {
        return getDevicesByCategory(commaxDevice).size();
    }

    private void registerReceiver() {
        if (registered) return;
        try {
            IntentFilter filter = new IntentFilter(PAM_ACTION);
            filter.addAction(ELEVATOR_WALLPAD_ACTION);
            filter.addAction(ELEVATOR_VOICE_ACTION);
            context.registerReceiver(pamReceiver, filter);
            registered = true;
        } catch (Exception e) {
            Log.e(TAG, "Failed to register PAM receiver", e);
        }
    }

    private void bindPamService() {
        if (!running || adapter != null) return;
        try {
            Intent intent = new Intent(PAM_BIND_ACTION);
            intent.setPackage(PAM_PACKAGE);
            if (!context.bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE)) {
                scheduleBindRetry();
            }
        } catch (Exception e) {
            Log.i(TAG, "PAM bindService unavailable on this device: " + e.getMessage());
            scheduleBindRetry();
        }
    }

    private void scheduleBindRetry() {
        if (!running) return;
        mainHandler.postDelayed(new Runnable() {
            @Override public void run() { if (running && adapter == null) bindPamService(); }
        }, 10000L);
    }

    public synchronized void loadFromDb() {
        File dbFile = new File(PAM_DB_PATH);
        if (!dbFile.exists() || !dbFile.canRead()) {
            Log.i(TAG, "PAM DB not accessible (" + PAM_DB_PATH + "); running with " + devices.size() + " devices");
            notifySnapshot();
            return;
        }
        SQLiteDatabase db = null;
        try {
            db = SQLiteDatabase.openDatabase(PAM_DB_PATH, null, SQLiteDatabase.OPEN_READONLY);
            loadRootDevices(db);
            loadSubDevices(db);
            for (DeviceState d : devices.values()) {
                d.category = resolveCategory(d);
                d.defaultName = defaultDisplayName(d.category, d.deviceNumber, d.nickName);
                applyCustomizationToDevice(d, customization);
            }
            Log.i(TAG, "Loaded " + devices.size() + " devices from cmxdb.db");
            notifySnapshot();
        } catch (Exception e) {
            Log.w(TAG, "Defensive cmxdb.db load failed: " + e.getMessage());
        } finally {
            if (db != null) {
                try { db.close(); } catch (Exception ignored) {}
            }
        }
    }

    private void loadRootDevices(SQLiteDatabase db) {
        if (!tableExists(db, "rootDevice")) return;
        Cursor c = null;
        try {
            c = db.rawQuery("SELECT * FROM rootDevice", null);
            Map<String, Integer> cols = columnIndexMap(c);
            int seqFallback = 1;
            while (c.moveToNext()) {
                String rootUuid = colStr(c, cols, "rootUuid");
                if (rootUuid.isEmpty()) continue;
                String nick = colStr(c, cols, "nickName");
                String rootDev = colStr(c, cols, "rootDevice");
                String devJsonStr = colStr(c, cols, "deviceJson");
                int devNum = colInt(c, cols, "deviceNumber", seqFallback++);
                String commaxDev = rootDev;
                boolean visible = true;
                JSONArray subArr = null;
                if (!devJsonStr.isEmpty()) {
                    try {
                        JSONObject rootObj = new JSONObject(devJsonStr).optJSONObject("object");
                        if (rootObj != null) {
                            commaxDev = rootObj.optString("commaxDevice", rootDev);
                            visible = !"false".equalsIgnoreCase(rootObj.optString("visible", "true"));
                            subArr = rootObj.optJSONArray("subDevice");
                        }
                    } catch (Exception ignored) {}
                }
                String cat = normalizeCategory(commaxDev);
                String defName = defaultDisplayName(cat, devNum, nick);
                DeviceState ds = devices.get(rootUuid);
                if (ds == null) {
                    ds = new DeviceState(rootUuid, rootDev, commaxDev, devNum, nick, defName, visible);
                    devices.put(rootUuid, ds);
                }
                putSubsArray(ds, subArr);
            }
        } catch (Exception e) {
            Log.w(TAG, "loadRootDevices skipped: " + e.getMessage());
        } finally {
            if (c != null) try { c.close(); } catch (Exception ignored) {}
        }
    }

    private void loadSubDevices(SQLiteDatabase db) {
        if (!tableExists(db, "subDevice")) return;
        Cursor sc = null;
        try {
            sc = db.rawQuery("SELECT * FROM subDevice", null);
            Map<String, Integer> cols = columnIndexMap(sc);
            while (sc.moveToNext()) {
                String rootUuid = colStr(sc, cols, "rootUuid");
                String subJsonStr = colStr(sc, cols, "subJson");
                DeviceState ds = devices.get(rootUuid);
                if (ds == null || subJsonStr.isEmpty()) continue;
                try {
                    JSONObject obj = new JSONObject(subJsonStr).optJSONObject("object");
                    if (obj != null) putSubsArray(ds, obj.optJSONArray("subDevice"));
                } catch (Exception ignored) {}
            }
        } catch (Exception e) {
            Log.w(TAG, "loadSubDevices skipped: " + e.getMessage());
        } finally {
            if (sc != null) try { sc.close(); } catch (Exception ignored) {}
        }
    }

    private void putSubsArray(DeviceState ds, JSONArray arr) {
        if (arr == null) return;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject sObj = arr.optJSONObject(i);
            if (sObj == null) continue;
            String subUuid = sObj.optString("subUuid", "");
            String sort = sObj.optString("sort", "");
            if (subUuid.isEmpty() || sort.isEmpty()) continue;
            String type = sObj.optString("type", "read");
            String value = sObj.optString("value", "");
            String precision = sObj.optString("precision", "0");
            JSONArray scaleArr = sObj.optJSONArray("scale");
            String scale = (scaleArr != null && scaleArr.length() > 0) ? scaleArr.optString(0, "") : "";
            SubState existing = ds.subsByUuid.get(subUuid);
            if (existing == null) {
                existing = new SubState(subUuid, sort, type, value, precision, scale);
                ds.subsByUuid.put(subUuid, existing);
                ds.subsBySort.put(sort, existing);
            } else {
                existing.value = value;
                existing.updatedAt = System.currentTimeMillis();
            }
        }
    }

    private void handlePamEvent(String eventString) {
        try {
            JSONObject top = new JSONObject(eventString);
            String cmd = top.optString("command", "");
            if ("factoryReport".equals(cmd) || "factoryReport485".equals(cmd)) return;
            JSONObject obj = top.optJSONObject("object");
            if (obj == null) return;
            JSONArray subs = obj.optJSONArray("subDevice");
            String wallEvDir = detectWallElevatorCall(top, obj, subs);
            if (wallEvDir != null) notifyWallElevatorCall(wallEvDir);
            String rootUuid = obj.optString("rootUuid", "");
            DeviceState ds = devices.get(rootUuid);
            if (ds == null || subs == null) return;
            boolean updated = false;
            for (int i = 0; i < subs.length(); i++) {
                JSONObject s = subs.optJSONObject(i);
                if (s == null) continue;
                String subUuid = s.optString("subUuid", "");
                String sort = s.optString("sort", "");
                String val = s.optString("value", "");
                SubState st = ds.subsByUuid.get(subUuid);
                if (st == null && !sort.isEmpty()) st = ds.subsBySort.get(sort);
                if (st != null) {
                    st.updatedAt = System.currentTimeMillis();
                    if (!val.equals(st.value)) {
                        st.value = val;
                        updated = true;
                    }
                }
            }
            if (updated) notifyDevice(ds);
        } catch (Exception e) {
            Log.w(TAG, "Error parsing PAM event", e);
        }
    }

    public boolean sendCommand(String rootUuid, String subUuid, String sort, String value) {
        DeviceState ds = devices.get(rootUuid);
        if (ds == null) return false;
        SubState st = (subUuid != null && !subUuid.isEmpty()) ? ds.subsByUuid.get(subUuid) : ds.subsBySort.get(sort);
        if (st == null) st = ds.subsBySort.get(sort);
        if (st == null) return false;
        // Safety enforcement: never allow remote opening of gas valve
        if ("gasLock".equals(resolveCategory(ds)) || "gasLock".equals(st.sort)) {
            if (!"lock".equalsIgnoreCase(value)) {
                Log.w(TAG, "Blocked unsafe gasLock value: " + value);
                return false;
            }
        }
        if (adapter == null) {
            bindPamService();
            return false;
        }
        try {
            JSONObject sub = new JSONObject();
            sub.put("subUuid", st.subUuid);
            sub.put("funcCommand", "set");
            sub.put("value", value);
            sub.put("sort", st.sort);
            JSONObject obj = new JSONObject();
            obj.put("rootUuid", ds.rootUuid);
            obj.put("rootDevice", ds.rootDevice);
            obj.put("subDevice", new JSONArray().put(sub));
            JSONObject payload = new JSONObject();
            payload.put("command", "set");
            payload.put("object", obj);
            int res = adapter.sendToPAM(payload.toString());
            Log.i(TAG, "sendToPAM(" + ds.displayName + " " + st.sort + "=" + value + ") -> " + res);
            return res >= 0;
        } catch (Exception e) {
            Log.e(TAG, "sendToPAM exception", e);
            return false;
        }
    }

    public boolean sendByDevice(String commaxDevice, int deviceNumber, String sort, String value) {
        DeviceState ds = findDevice(commaxDevice, deviceNumber);
        if (ds == null) return false;
        SubState st = ds.subsBySort.get(sort);
        return st != null && sendCommand(ds.rootUuid, st.subUuid, st.sort, value);
    }

    public boolean sendByCategory(String category, int deviceNumber, String value, String... candidateSorts) {
        DeviceState ds = findDevice(category, deviceNumber);
        if (ds == null) return false;
        SubState st = ds.findFirstSub(candidateSorts);
        return st != null && sendCommand(ds.rootUuid, st.subUuid, st.sort, value);
    }

    public JSONObject buildUiSnapshot() {
        return buildSnapshotFromDevices(getAllDevices(), isPamBound(), customization);
    }

    /**
     * Secret-free, PII-free device schema summary for diagnostics export.
     * Excludes UUIDs, nickNames, custom names, live values, and identifiers.
     */
    public JSONArray buildDiagnosticsSchema() {
        JSONArray arr = new JSONArray();
        List<DeviceState> all = getAllDevices();
        for (int i = 0; i < all.size(); i++) {
            DeviceState d = all.get(i);
            try {
                JSONObject row = new JSONObject();
                row.put("category", resolveCategory(d));
                row.put("commaxDevice", d.commaxDevice == null ? "" : d.commaxDevice);
                JSONArray subs = new JSONArray();
                for (SubState st : d.subsBySort.values()) {
                    JSONObject s = new JSONObject();
                    s.put("sort", st.sort == null ? "" : st.sort);
                    s.put("type", st.type == null ? "" : st.type);
                    subs.put(s);
                }
                row.put("subs", subs);
                arr.put(row);
            } catch (Exception ignored) {}
        }
        return arr;
    }

    // ---------- Pure FCIS Static Classification & Snapshot Builders ----------

    public static String normalizeCategory(String commaxDev) {
        if (commaxDev == null) return "unknown";
        String d = commaxDev.trim().toLowerCase(Locale.US);
        if (d.equals("light") || d.equals("dimminglight") || d.equals("switchdimmer")
                || d.equals("colorlight") || d.equals("bundlelight")) return "light";
        if (d.equals("mainswitch") || d.equals("batchlight") || d.equals("alloffswitch")) return "mainSwitch";
        if (d.equals("thermostat") || d.equals("boiler") || d.equals("heating") || d.equals("heater")) return "thermostat";
        if (d.equals("aircon") || d.equals("airconditioner") || d.equals("systemaircon")
                || d.equals("fcu") || d.equals("hvac")) return "aircon";
        if (d.equals("curtain") || d.equals("blind") || d.equals("shade") || d.equals("windowcovering")) return "curtain";
        if (d.equals("doorlock") || d.equals("digitaldoorlock") || d.equals("lock")) return "doorLock";
        if (d.equals("fansystem") || d.equals("ventilation") || d.equals("erv") || d.equals("ventilator")) return "fanSystem";
        if (d.equals("aircleaner") || d.equals("airpurifier")) return "airCleaner";
        if (d.equals("gaslock") || d.equals("gasvalve") || d.equals("gas")) return "gasLock";
        if (d.equals("standbypowerswitch") || d.equals("outlet") || d.equals("plug") || d.equals("smartplug")) return "standbyPowerSwitch";
        if (d.equals("airqualitysensor") || d.equals("airquality") || d.equals("airsensor")) return "airQualitySensor";
        if (d.equals("contactsensor") || d.equals("motionsensor") || d.equals("securitysensor")) return "contactSensor";
        if (d.equals("awayswitch")) return "awaySwitch";
        if (d.equals("preventswitch") || d.equals("securityswitch")) return "preventSwitch";
        return commaxDev.trim();
    }

    public static String resolveCategory(DeviceState d) {
        if (d == null) return "unknown";
        String norm = normalizeCategory(d.commaxDevice);
        if (isKnownCategory(norm)) return norm;
        String byRoot = normalizeCategory(d.rootDevice);
        if (isKnownCategory(byRoot)) return byRoot;
        return inferCategoryFromSubs(d);
    }

    public static String inferCategoryFromSubs(DeviceState d) {
        if (d == null || d.subsBySort.isEmpty()) return "unknown";
        if (d.subsBySort.containsKey("gasLock")) return "gasLock";
        if (d.subsBySort.containsKey("doorLock") || d.subsBySort.containsKey("lock")) return "doorLock";
        if (d.subsBySort.containsKey("windowCovering") || d.subsBySort.containsKey("curtain")
                || d.subsBySort.containsKey("position") || d.subsBySort.containsKey("targetPosition")) return "curtain";
        if (d.subsBySort.containsKey("coolingSetpoint") || d.subsBySort.containsKey("airconMode")
                || d.subsBySort.containsKey("hvacMode")) return "aircon";
        if (d.subsBySort.containsKey("thermostatMode") || d.subsBySort.containsKey("thermostatSetpoint")) return "thermostat";
        if (d.subsBySort.containsKey("co2") || d.subsBySort.containsKey("airQuality2.5")
                || d.subsBySort.containsKey("airQuality10")) return "airQualitySensor";
        if (d.subsBySort.containsKey("fanSpeed")) return "fanSystem";
        if (d.subsBySort.containsKey("electricMeter")) return "standbyPowerSwitch";
        if (d.subsBySort.containsKey("generalPurpose")) return "contactSensor";
        if (d.subsBySort.containsKey("switchDimmer") || d.subsBySort.containsKey("switchMultilevel")
                || d.subsBySort.containsKey("dimmingLevel") || d.subsBySort.containsKey("switchBinary")) return "light";
        return "unknown";
    }

    private static boolean isKnownCategory(String norm) {
        return "light".equals(norm) || "mainSwitch".equals(norm) || "thermostat".equals(norm)
                || "aircon".equals(norm) || "curtain".equals(norm) || "doorLock".equals(norm)
                || "fanSystem".equals(norm) || "airCleaner".equals(norm) || "gasLock".equals(norm)
                || "standbyPowerSwitch".equals(norm) || "airQualitySensor".equals(norm)
                || "contactSensor".equals(norm) || "awaySwitch".equals(norm) || "preventSwitch".equals(norm);
    }

    public static boolean isDimmerDevice(DeviceState d) {
        if (d == null) return false;
        String lower = d.commaxDevice == null ? "" : d.commaxDevice.toLowerCase(Locale.US);
        return lower.contains("dimm") || lower.contains("color")
                || d.findFirstSub("switchDimmer", "switchMultilevel", "dimmingLevel", "brightness") != null;
    }

    public static String defaultDisplayName(String category, int num, String nick) {
        String cleanNick = nick == null ? "" : nick.trim();
        if (!cleanNick.isEmpty() && !cleanNick.matches("^[0-9a-fA-F\\-]{16,}$")) {
            return cleanNick;
        }
        String norm = normalizeCategory(category);
        if ("light".equals(norm)) return "조명 " + num;
        if ("mainSwitch".equals(norm)) return "일괄소등";
        if ("thermostat".equals(norm)) return "난방 " + num;
        if ("aircon".equals(norm)) return "에어컨 " + num;
        if ("curtain".equals(norm)) return "커튼 " + num;
        if ("doorLock".equals(norm)) return num <= 1 ? "도어락" : ("도어락 " + num);
        if ("fanSystem".equals(norm)) return "전열교환기";
        if ("airCleaner".equals(norm)) return "공기청정기";
        if ("gasLock".equals(norm)) return "가스밸브";
        if ("standbyPowerSwitch".equals(norm)) return "대기전력 콘센트 " + num;
        if ("airQualitySensor".equals(norm)) return "실내 공기질";
        if ("contactSensor".equals(norm)) return "방범구역 " + num;
        if ("awaySwitch".equals(norm)) return "외출 모드";
        if ("preventSwitch".equals(norm)) return "방범 모드";
        return "기기 " + num;
    }

    public static void applyCustomizationToDevice(DeviceState d, DeviceCustomization dc) {
        if (d == null) return;
        String cat = resolveCategory(d);
        d.category = cat;
        d.defaultName = defaultDisplayName(cat, d.deviceNumber, d.nickName);
        if (dc == null) {
            d.displayName = d.defaultName;
            d.room = "common";
            d.hidden = false;
            d.order = d.deviceNumber;
            return;
        }
        DeviceCustomization.DeviceOverride ov = dc.getDeviceOverride(d.rootUuid);
        if (ov == null) ov = dc.getDeviceOverride(cat, d.deviceNumber);
        if (ov == null) ov = dc.getDeviceOverride(d.commaxDevice, d.deviceNumber);
        if (ov != null) {
            d.displayName = !ov.name.isEmpty() ? ov.name : d.defaultName;
            d.room = ov.room;
            d.hidden = ov.hidden;
            d.order = ov.order > 0 ? ov.order : d.deviceNumber;
        } else {
            d.displayName = d.defaultName;
            d.room = "common";
            d.hidden = false;
            d.order = d.deviceNumber;
        }
    }

    public static JSONObject buildSnapshotFromDevices(List<DeviceState> allDevices, boolean pamBound, DeviceCustomization dc) {
        JSONObject root = new JSONObject();
        try {
            root.put("pamBound", pamBound);
            JSONArray lights = new JSONArray(), heaters = new JSONArray(), aircons = new JSONArray();
            JSONArray curtains = new JSONArray(), doorLocks = new JSONArray(), outlets = new JSONArray();
            JSONArray zones = new JSONArray(), rawDevices = new JSONArray();
            JSONObject mainSw = new JSONObject(), airObj = new JSONObject(), fanObj = new JSONObject();
            JSONObject cleanerObj = new JSONObject(), gasObj = new JSONObject();
            JSONObject awayObj = new JSONObject(), preventObj = new JSONObject(), primaryLock = new JSONObject();
            int lightsOn = 0, heatersActive = 0, airconsActive = 0, outletsOn = 0;
            boolean hasDimmers = false, hasMain = false, hasFan = false, hasCleaner = false;
            boolean hasGas = false, hasAirQ = false, hasAway = false, hasPrevent = false;
            double totalWatts = 0.0;

            List<DeviceState> sorted = new ArrayList<>(allDevices);
            sortDevices(sorted);
            for (int i = 0; i < sorted.size(); i++) {
                DeviceState d = sorted.get(i);
                applyCustomizationToDevice(d, dc);
                String cat = d.category;
                rawDevices.put(toRawDeviceJson(d));

                if ("light".equals(cat)) {
                    boolean on = "on".equalsIgnoreCase(d.getVal("switchBinary", "off"));
                    if (on && !d.hidden) lightsOn++;
                    boolean dim = isDimmerDevice(d);
                    if (dim) hasDimmers = true;
                    lights.put(toLightJson(d, on, dim));
                } else if ("mainSwitch".equals(cat) && !hasMain) {
                    mainSw = toSimpleObj(d, "switchBinary");
                    hasMain = true;
                } else if ("thermostat".equals(cat)) {
                    String mode = d.getFirstVal("off", "thermostatMode", "modeBinary");
                    boolean heat = "heat".equalsIgnoreCase(mode) || "on".equalsIgnoreCase(mode);
                    if (heat && !d.hidden) heatersActive++;
                    heaters.put(toHeaterJson(d, mode, heat));
                } else if ("aircon".equals(cat)) {
                    String mode = d.getFirstVal("off", "airconMode", "hvacMode", "thermostatMode", "modeBinary");
                    String swVal = d.getVal("switchBinary", "");
                    boolean on = "on".equalsIgnoreCase(swVal) || (!"off".equalsIgnoreCase(mode) && !mode.isEmpty());
                    if (on && !d.hidden) airconsActive++;
                    aircons.put(toAirconJson(d, mode, on));
                } else if ("curtain".equals(cat)) {
                    curtains.put(toCurtainJson(d));
                } else if ("doorLock".equals(cat)) {
                    JSONObject lk = toDoorLockJson(d);
                    doorLocks.put(lk);
                    if (primaryLock.length() == 0) primaryLock = lk;
                } else if ("fanSystem".equals(cat) && !hasFan) {
                    fanObj = toFanOrCleanerJson(d, "manual");
                    hasFan = true;
                } else if ("airCleaner".equals(cat) && !hasCleaner) {
                    cleanerObj = toFanOrCleanerJson(d, "auto");
                    hasCleaner = true;
                } else if ("gasLock".equals(cat) && !hasGas) {
                    String gv = d.getFirstVal("lock", "gasLock", "lock");
                    gasObj.put("rootUuid", d.rootUuid);
                    SubState st = d.findFirstSub("gasLock", "lock");
                    gasObj.put("subUuid", st != null ? st.subUuid : "");
                    gasObj.put("value", gv);
                    gasObj.put("locked", "lock".equalsIgnoreCase(gv));
                    hasGas = true;
                } else if ("standbyPowerSwitch".equals(cat)) {
                    boolean on = "on".equalsIgnoreCase(d.getVal("switchBinary", "off"));
                    double w = d.getScaledDouble("electricMeter", 0.0);
                    if (on && !d.hidden) outletsOn++;
                    if (!d.hidden) totalWatts += w;
                    outlets.put(toOutletJson(d, on, w));
                } else if ("airQualitySensor".equals(cat) && !hasAirQ) {
                    airObj.put("temp", parseDouble(d.getVal("airTemperature", "0"), 0));
                    airObj.put("humidity", (int) parseDouble(d.getVal("humidity", "0"), 0));
                    airObj.put("co2", (int) parseDouble(d.getVal("co2", "0"), 0));
                    airObj.put("pm25", (int) parseDouble(d.getVal("airQuality2.5", "0"), 0));
                    airObj.put("pm10", (int) parseDouble(d.getVal("airQuality10", "0"), 0));
                    hasAirQ = true;
                } else if ("contactSensor".equals(cat)) {
                    String val = d.getFirstVal("undetected", "generalPurpose", "contact");
                    JSONObject o = new JSONObject();
                    o.put("num", d.deviceNumber);
                    o.put("name", d.displayName);
                    o.put("hidden", d.hidden);
                    o.put("value", val);
                    o.put("detected", "detected".equalsIgnoreCase(val) || "open".equalsIgnoreCase(val));
                    zones.put(o);
                } else if ("awaySwitch".equals(cat) && !hasAway) {
                    awayObj = toSimpleObj(d, "switchBinary");
                    hasAway = true;
                } else if ("preventSwitch".equals(cat) && !hasPrevent) {
                    preventObj = toSimpleObj(d, "switchBinary");
                    hasPrevent = true;
                }
            }

            root.put("lights", lights);
            root.put("lightsOn", lightsOn);
            root.put("mainSwitch", mainSw);
            root.put("heaters", heaters);
            root.put("heatersActive", heatersActive);
            root.put("aircons", aircons);
            root.put("airconsActive", airconsActive);
            root.put("curtains", curtains);
            root.put("doorLock", primaryLock);
            root.put("doorLocks", doorLocks);
            root.put("airQuality", airObj);
            root.put("fan", fanObj);
            root.put("airCleaner", cleanerObj);
            root.put("gas", gasObj);
            root.put("outlets", outlets);
            root.put("outletsOn", outletsOn);
            root.put("totalPowerW", Math.round(totalWatts * 10.0) / 10.0);
            root.put("securityZones", zones);
            root.put("awayMode", awayObj);
            root.put("preventMode", preventObj);
            root.put("rawDevices", rawDevices);

            JSONObject caps = new JSONObject();
            caps.put("hasLights", lights.length() > 0);
            caps.put("hasDimmers", hasDimmers);
            caps.put("hasMainSwitch", hasMain);
            caps.put("hasHeaters", heaters.length() > 0);
            caps.put("hasAircons", aircons.length() > 0);
            caps.put("hasCurtains", curtains.length() > 0);
            caps.put("hasDoorLock", doorLocks.length() > 0);
            caps.put("hasFan", hasFan);
            caps.put("hasAirCleaner", hasCleaner);
            caps.put("hasGas", hasGas);
            caps.put("hasOutlets", outlets.length() > 0);
            caps.put("hasAirQuality", hasAirQ);
            caps.put("hasSecurityZones", zones.length() > 0);
            caps.put("hasAwayMode", hasAway);
            caps.put("hasPreventMode", hasPrevent);
            root.put("capabilities", caps);
        } catch (Exception ignored) {}
        return root;
    }

    private static JSONObject toRawDeviceJson(DeviceState d) throws Exception {
        JSONObject o = new JSONObject();
        o.put("key", DeviceCustomization.deviceKey(d.category, d.deviceNumber));
        o.put("rootUuid", d.rootUuid);
        o.put("commaxDevice", d.commaxDevice);
        o.put("category", d.category);
        o.put("num", d.deviceNumber);
        o.put("defaultName", d.defaultName);
        o.put("name", d.displayName);
        o.put("room", d.room);
        o.put("hidden", d.hidden);
        o.put("order", d.order);
        return o;
    }

    private static JSONObject toLightJson(DeviceState d, boolean on, boolean dim) throws Exception {
        JSONObject o = new JSONObject();
        o.put("num", d.deviceNumber);
        o.put("name", d.displayName);
        o.put("defaultName", d.defaultName);
        o.put("room", d.room);
        o.put("hidden", d.hidden);
        o.put("order", d.order);
        o.put("rootUuid", d.rootUuid);
        SubState sw = d.subsBySort.get("switchBinary");
        o.put("subUuid", sw != null ? sw.subUuid : "");
        o.put("on", on);
        o.put("dimmable", dim);
        if (dim) {
            SubState lv = d.findFirstSub("switchDimmer", "switchMultilevel", "dimmingLevel", "brightness");
            o.put("level", lv != null ? (int) Math.round(parseDouble(lv.value, on ? 100 : 0)) : (on ? 100 : 0));
            o.put("levelSubUuid", lv != null ? lv.subUuid : "");
            o.put("levelSort", lv != null ? lv.sort : "switchDimmer");
        }
        return o;
    }

    private static JSONObject toHeaterJson(DeviceState d, String mode, boolean heat) throws Exception {
        JSONObject o = new JSONObject();
        o.put("num", d.deviceNumber);
        o.put("name", d.displayName);
        o.put("defaultName", d.defaultName);
        o.put("room", d.room);
        o.put("hidden", d.hidden);
        o.put("order", d.order);
        o.put("rootUuid", d.rootUuid);
        o.put("mode", mode);
        o.put("heating", heat);
        o.put("currentTemp", parseDouble(d.getVal("airTemperature", "0"), 0));
        o.put("targetTemp", parseDouble(d.getVal("thermostatSetpoint", "20"), 20));
        SubState mSub = d.findFirstSub("thermostatMode", "modeBinary");
        SubState tSub = d.subsBySort.get("thermostatSetpoint");
        o.put("modeSubUuid", mSub != null ? mSub.subUuid : "");
        o.put("setpointSubUuid", tSub != null ? tSub.subUuid : "");
        return o;
    }

    private static JSONObject toAirconJson(DeviceState d, String mode, boolean on) throws Exception {
        JSONObject o = new JSONObject();
        o.put("num", d.deviceNumber);
        o.put("name", d.displayName);
        o.put("defaultName", d.defaultName);
        o.put("room", d.room);
        o.put("hidden", d.hidden);
        o.put("order", d.order);
        o.put("rootUuid", d.rootUuid);
        o.put("on", on);
        o.put("mode", on ? ("off".equalsIgnoreCase(mode) ? "cool" : mode) : "off");
        o.put("currentTemp", parseDouble(d.getVal("airTemperature", "0"), 0));
        o.put("targetTemp", parseDouble(d.getFirstVal("24", "coolingSetpoint", "thermostatSetpoint"), 24));
        o.put("fanSpeed", d.getVal("fanSpeed", "auto"));
        SubState sw = d.subsBySort.get("switchBinary");
        SubState md = d.findFirstSub("airconMode", "hvacMode", "thermostatMode", "modeBinary");
        SubState sp = d.findFirstSub("coolingSetpoint", "thermostatSetpoint");
        SubState fs = d.subsBySort.get("fanSpeed");
        o.put("switchSubUuid", sw != null ? sw.subUuid : "");
        o.put("modeSubUuid", md != null ? md.subUuid : "");
        o.put("setpointSubUuid", sp != null ? sp.subUuid : "");
        o.put("fanSubUuid", fs != null ? fs.subUuid : "");
        return o;
    }

    private static JSONObject toCurtainJson(DeviceState d) throws Exception {
        JSONObject o = new JSONObject();
        o.put("num", d.deviceNumber);
        o.put("name", d.displayName);
        o.put("defaultName", d.defaultName);
        o.put("room", d.room);
        o.put("hidden", d.hidden);
        o.put("order", d.order);
        o.put("rootUuid", d.rootUuid);
        SubState ctrl = d.findFirstSub("windowCovering", "curtain", "switchBinary");
        SubState pos = d.findFirstSub("position", "currentPosition", "targetPosition", "switchMultilevel");
        String state = ctrl != null && ctrl.value != null ? ctrl.value : "closed";
        int posVal = pos != null ? (int) Math.round(parseDouble(pos.value, 0)) : ("open".equalsIgnoreCase(state) ? 100 : 0);
        o.put("state", state);
        o.put("open", "open".equalsIgnoreCase(state) || "on".equalsIgnoreCase(state) || posVal > 5);
        o.put("position", posVal);
        o.put("controlSubUuid", ctrl != null ? ctrl.subUuid : "");
        o.put("positionSubUuid", pos != null ? pos.subUuid : "");
        return o;
    }

    private static JSONObject toDoorLockJson(DeviceState d) throws Exception {
        JSONObject o = new JSONObject();
        SubState st = d.findFirstSub("doorLock", "lock");
        String val = st != null && st.value != null ? st.value : "lock";
        o.put("num", d.deviceNumber);
        o.put("name", d.displayName);
        o.put("defaultName", d.defaultName);
        o.put("room", d.room);
        o.put("hidden", d.hidden);
        o.put("order", d.order);
        o.put("rootUuid", d.rootUuid);
        o.put("subUuid", st != null ? st.subUuid : "");
        o.put("value", val);
        o.put("locked", "lock".equalsIgnoreCase(val) || "locked".equalsIgnoreCase(val));
        return o;
    }

    private static JSONObject toFanOrCleanerJson(DeviceState d, String defaultMode) throws Exception {
        JSONObject o = new JSONObject();
        o.put("rootUuid", d.rootUuid);
        o.put("name", d.displayName);
        o.put("on", "on".equalsIgnoreCase(d.getVal("switchBinary", "off")));
        o.put("speed", d.getVal("fanSpeed", "low"));
        o.put("mode", d.getVal("modeBinary", defaultMode));
        SubState sw = d.subsBySort.get("switchBinary");
        SubState sp = d.subsBySort.get("fanSpeed");
        SubState md = d.subsBySort.get("modeBinary");
        o.put("switchSubUuid", sw != null ? sw.subUuid : "");
        o.put("speedSubUuid", sp != null ? sp.subUuid : "");
        o.put("modeSubUuid", md != null ? md.subUuid : "");
        return o;
    }

    private static JSONObject toOutletJson(DeviceState d, boolean on, double w) throws Exception {
        JSONObject o = new JSONObject();
        o.put("num", d.deviceNumber);
        o.put("name", d.displayName);
        o.put("defaultName", d.defaultName);
        o.put("room", d.room);
        o.put("hidden", d.hidden);
        o.put("order", d.order);
        o.put("rootUuid", d.rootUuid);
        SubState st = d.subsBySort.get("switchBinary");
        o.put("subUuid", st != null ? st.subUuid : "");
        o.put("on", on);
        o.put("watts", Math.round(w * 10.0) / 10.0);
        o.put("mode", d.getVal("modeBinary", "auto"));
        return o;
    }

    private static JSONObject toSimpleObj(DeviceState d, String sort) throws Exception {
        JSONObject o = new JSONObject();
        if (d != null) {
            o.put("rootUuid", d.rootUuid);
            o.put("name", d.displayName);
            SubState st = d.subsBySort.get(sort);
            o.put("subUuid", st != null ? st.subUuid : "");
            o.put("on", "on".equalsIgnoreCase(d.getVal(sort, "off")));
            o.put("value", d.getVal(sort, "off"));
        }
        return o;
    }

    private static void sortDevices(List<DeviceState> list) {
        Collections.sort(list, new Comparator<DeviceState>() {
            @Override
            public int compare(DeviceState a, DeviceState b) {
                int c = a.category.compareTo(b.category);
                if (c != 0) return c;
                int o = Integer.compare(a.order, b.order);
                return o != 0 ? o : Integer.compare(a.deviceNumber, b.deviceNumber);
            }
        });
    }

    private static boolean tableExists(SQLiteDatabase db, String table) {
        Cursor c = null;
        try {
            c = db.rawQuery("SELECT name FROM sqlite_master WHERE type='table' AND name=?", new String[]{table});
            return c != null && c.moveToFirst();
        } catch (Exception ignored) {
            return false;
        } finally {
            if (c != null) try { c.close(); } catch (Exception ignored) {}
        }
    }

    private static Map<String, Integer> columnIndexMap(Cursor c) {
        Map<String, Integer> map = new HashMap<>();
        String[] names = c.getColumnNames();
        for (int i = 0; i < names.length; i++) map.put(names[i], i);
        return map;
    }

    private static String colStr(Cursor c, Map<String, Integer> cols, String name) {
        Integer idx = cols.get(name);
        if (idx == null || c.isNull(idx)) return "";
        String s = c.getString(idx);
        return s == null ? "" : s;
    }

    private static int colInt(Cursor c, Map<String, Integer> cols, String name, int def) {
        Integer idx = cols.get(name);
        if (idx == null || c.isNull(idx)) return def;
        try { return c.getInt(idx); } catch (Exception ignored) { return def; }
    }

    private static String detectWallElevatorCall(JSONObject top, JSONObject obj, JSONArray subs) {
        String dir = matchElevatorEventValue(top.optString("eventValue", ""));
        if (dir != null) return dir;
        dir = matchElevatorEventValue(obj.optString("eventValue", ""));
        if (dir != null) return dir;
        if (subs != null) {
            for (int i = 0; i < subs.length(); i++) {
                JSONObject s = subs.optJSONObject(i);
                if (s == null) continue;
                dir = matchElevatorEventValue(s.optString("eventValue", ""));
                if (dir == null) dir = matchElevatorEventValue(s.optString("value", ""));
                if (dir == null) dir = matchElevatorEventValue(s.optString("sort", ""));
                if (dir != null) return dir;
            }
        }
        return null;
    }

    private static String matchElevatorEventValue(String raw) {
        if (raw == null || raw.isEmpty()) return null;
        String lower = raw.trim().toLowerCase(Locale.US);
        if (lower.contains("elevatordowncall") || lower.contains("bundlelightelevator_down") || lower.contains("bundlelightelevator-down")) return "down";
        if (lower.contains("elevatorupcall") || lower.contains("bundlelightelevator_up") || lower.contains("bundlelightelevator-up")) return "up";
        return null;
    }

    private void notifyDevice(DeviceState ds) {
        synchronized (listeners) {
            for (Listener l : listeners) try { l.onPamDeviceChanged(ds); } catch (Exception e) { Log.w(TAG, "Listener error", e); }
        }
    }

    private void notifyWallElevatorCall(String direction) {
        synchronized (listeners) {
            for (Listener l : listeners) try { l.onWallElevatorCall(direction); } catch (Exception e) { Log.w(TAG, "Listener error", e); }
        }
    }

    private void notifySnapshot() {
        synchronized (listeners) {
            for (Listener l : listeners) try { l.onPamSnapshotReady(); } catch (Exception e) { Log.w(TAG, "Listener error", e); }
        }
    }

    private static double parseDouble(String s, double def) {
        try { return Double.parseDouble(s); } catch (Exception e) { return def; }
    }
}
