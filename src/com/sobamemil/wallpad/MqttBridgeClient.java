package com.sobamemil.wallpad;

import android.util.Log;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Dynamic MQTT bridge client for Home Assistant Discovery.
 * Stays cleanly idle when MQTT is disabled or unconfigured.
 * Publishes discovery strictly for devices actually present in the active WallpadDriver.
 */
public class MqttBridgeClient {
    private static final String TAG = "MqttBridge";
    private static final String AVAILABILITY_TOPIC = "wallpad/status";
    private static final int MAX_INCOMING_PACKET_BYTES = 262144;

    public interface CommandHandler {
        void onMqttCommand(String topic, String payload);
    }

    private final Config config;
    private final CommandHandler cmdHandler;
    private final ExecutorService pubExec = new ThreadPoolExecutor(
            1, 1, 0L, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<Runnable>(128),
            new ThreadPoolExecutor.DiscardOldestPolicy());
    private final ExecutorService cmdExec = new ThreadPoolExecutor(
            1, 1, 0L, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<Runnable>(64),
            new ThreadPoolExecutor.DiscardOldestPolicy());
    private final Map<String, byte[]> lastPublished = new ConcurrentHashMap<>();
    private final Object writeLock = new Object();
    private final Object wakeLock = new Object();

    private volatile boolean running = false;
    private volatile boolean connected = false;
    private volatile Socket socket;
    private volatile OutputStream outStream;
    private Thread connThread;
    private Thread pingThread;

    public MqttBridgeClient(Config config, CommandHandler cmdHandler) {
        this.config = config;
        this.cmdHandler = cmdHandler;
    }

    public boolean isConnected() {
        return connected;
    }

    public void start() {
        if (running) return;
        running = true;
        connThread = new Thread(new Runnable() {
            @Override
            public void run() {
                int backoffMs = 2000;
                while (running) {
                    if (!config.isMqttConfigured()) {
                        connected = false;
                        closeSocket();
                        waitForWake(15000L);
                        continue;
                    }
                    try {
                        connectAndLoop();
                        backoffMs = 2000;
                    } catch (Exception e) {
                        Log.w(TAG, "MQTT loop ended: " + e.getMessage());
                    }
                    connected = false;
                    closeSocket();
                    if (!running) break;
                    if (config.isMqttConfigured()) {
                        waitForWake(backoffMs);
                        backoffMs = Math.min(backoffMs * 2, 15000);
                    }
                }
            }
        }, "MqttLoop");
        connThread.setDaemon(true);
        connThread.start();
    }

    public void stop() {
        running = false;
        wakeLoop();
        if (connected) {
            try { publishRaw(AVAILABILITY_TOPIC, "offline".getBytes("UTF-8"), true); } catch (Exception ignored) {}
        }
        closeSocket();
        if (connThread != null) connThread.interrupt();
        if (pingThread != null) pingThread.interrupt();
        pubExec.shutdownNow();
        cmdExec.shutdownNow();
    }

    public void triggerReconnect() {
        lastPublished.clear();
        closeSocket();
        wakeLoop();
    }

    private void connectAndLoop() throws Exception {
        java.net.InetAddress validatedAddr = NetworkGuard.resolveAllowedPrivateBrokerAddress(config.mqttHost);
        if (validatedAddr == null) {
            Log.e(TAG, "Refusing cleartext MQTT connection to non-private broker host: " + config.mqttHost);
            throw new SecurityException("Disallowed non-private MQTT broker host");
        }
        Socket s = new Socket();
        s.connect(new InetSocketAddress(validatedAddr, config.mqttPort), 5000);
        s.setSoTimeout(70000);
        s.setTcpNoDelay(true);
        this.socket = s;
        this.outStream = s.getOutputStream();
        DataInputStream in = new DataInputStream(s.getInputStream());

        sendConnect();
        int pktType = in.readUnsignedByte();
        int remLen = readRemainingLength(in);
        byte[] connack = new byte[remLen];
        in.readFully(connack);
        if ((pktType & 0xF0) != 0x20 || connack.length < 2 || connack[1] != 0) {
            throw new Exception("CONNACK failed: code=" + (connack.length >= 2 ? connack[1] : -1));
        }
        connected = true;
        Log.i(TAG, "MQTT connected to " + config.mqttHost + ":" + config.mqttPort);

        sendSubscribe("wallpad/cmd/#", 1);
        publishString(AVAILABILITY_TOPIC, "online", true);
        startPingThread();
        dispatchCommandAsync("__connected__", "");

        while (running && connected) {
            int header;
            try { header = in.readUnsignedByte(); } catch (EOFException eof) { throw new Exception("EOF"); }
            int type = (header & 0xF0) >> 4;
            int len = readRemainingLength(in);
            if (len < 0 || len > MAX_INCOMING_PACKET_BYTES) {
                throw new Exception("MQTT packet exceeds safety limit: " + len);
            }
            byte[] body = new byte[len];
            if (len > 0) in.readFully(body);
            if (type == 3) {
                final ParsedPublish pub = parsePublishPacket(header, body);
                dispatchCommandAsync(pub.topic, pub.payload);
                if (pub.qos == 1 && pub.packetId >= 0) {
                    pubExec.execute(new Runnable() {
                        @Override public void run() { sendPubAck(pub.packetId); }
                    });
                }
            }
        }
    }

    static final class ParsedPublish {
        final String topic;
        final String payload;
        final int qos;
        final int packetId;

        ParsedPublish(String topic, String payload, int qos, int packetId) {
            this.topic = topic;
            this.payload = payload;
            this.qos = qos;
            this.packetId = packetId;
        }
    }

    static ParsedPublish parsePublishPacket(int header, byte[] body) throws Exception {
        int qos = (header & 0x06) >> 1;
        int pos = 0;
        if (body.length < 2) throw new Exception("Malformed PUBLISH: body too short");
        int topicLen = ((body[pos] & 0xFF) << 8) | (body[pos + 1] & 0xFF);
        pos += 2;
        if (pos + topicLen > body.length) throw new Exception("Malformed PUBLISH: topic overflow");
        String topic = new String(body, pos, topicLen, "UTF-8");
        pos += topicLen;
        int pktId = -1;
        if (qos > 0) {
            if (pos + 2 > body.length) throw new Exception("Malformed QoS>0 PUBLISH");
            pktId = ((body[pos] & 0xFF) << 8) | (body[pos + 1] & 0xFF);
            pos += 2;
        }
        return new ParsedPublish(topic, new String(body, pos, body.length - pos, "UTF-8"), qos, pktId);
    }

    static byte[] buildPubAckPacket(int pktId) {
        return new byte[]{0x40, 0x02, (byte) ((pktId >> 8) & 0xFF), (byte) (pktId & 0xFF)};
    }

    private void dispatchCommandAsync(final String topic, final String payload) {
        if (cmdHandler == null) return;
        try {
            cmdExec.execute(new Runnable() {
                @Override
                public void run() {
                    try { cmdHandler.onMqttCommand(topic, payload); }
                    catch (Exception e) { Log.e(TAG, "onMqttCommand error for " + topic, e); }
                }
            });
        } catch (Exception e) {
            Log.w(TAG, "cmdExec rejected command for " + topic);
        }
    }

    private void startPingThread() {
        if (pingThread != null) pingThread.interrupt();
        final Socket cur = socket;
        pingThread = new Thread(new Runnable() {
            @Override
            public void run() {
                while (running && connected && socket == cur) {
                    try {
                        Thread.sleep(25000L);
                        synchronized (writeLock) {
                            if (outStream != null && connected) {
                                outStream.write(new byte[]{(byte) 0xC0, 0x00});
                                outStream.flush();
                            }
                        }
                    } catch (InterruptedException ignored) {
                        break;
                    } catch (Exception e) {
                        closeSocket();
                        break;
                    }
                }
            }
        }, "MqttPing");
        pingThread.setDaemon(true);
        pingThread.start();
    }

    void closeSocket() {
        connected = false;
        Socket s = socket;
        socket = null;
        outStream = null;
        if (s != null) try { s.close(); } catch (Exception ignored) {}
    }

    private void sendConnect() throws Exception {
        ByteArrayOutputStream var = new ByteArrayOutputStream();
        writeStr(var, "MQTT");
        var.write(4);
        int flags = 0x02 | 0x04 | 0x20;
        if (config.mqttUser != null && !config.mqttUser.isEmpty()) flags |= 0x80;
        if (config.mqttPass != null && !config.mqttPass.isEmpty()) flags |= 0x40;
        var.write(flags);
        var.write(0);
        var.write(60);

        String suffix = (config.dong + "_" + config.ho).replaceAll("[^A-Za-z0-9_]", "");
        String clientId = suffix.equals("_") || suffix.isEmpty() ? "open_wallpad_bridge" : ("open_wallpad_" + suffix);
        ByteArrayOutputStream pay = new ByteArrayOutputStream();
        writeStr(pay, clientId);
        writeStr(pay, AVAILABILITY_TOPIC);
        writeStr(pay, "offline");
        if ((flags & 0x80) != 0) writeStr(pay, config.mqttUser);
        if ((flags & 0x40) != 0) writeStr(pay, config.mqttPass);

        byte[] content = concat(var.toByteArray(), pay.toByteArray());
        ByteArrayOutputStream pkt = new ByteArrayOutputStream();
        pkt.write(0x10);
        writeRemainingLength(pkt, content.length);
        pkt.write(content);
        synchronized (writeLock) {
            outStream.write(pkt.toByteArray());
            outStream.flush();
        }
    }

    private void sendSubscribe(String topic, int pktId) throws Exception {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        body.write((pktId >> 8) & 0xFF);
        body.write(pktId & 0xFF);
        writeStr(body, topic);
        body.write(1);
        byte[] content = body.toByteArray();
        ByteArrayOutputStream pkt = new ByteArrayOutputStream();
        pkt.write(0x82);
        writeRemainingLength(pkt, content.length);
        pkt.write(content);
        synchronized (writeLock) {
            outStream.write(pkt.toByteArray());
            outStream.flush();
        }
    }

    private void sendPubAck(int pktId) {
        try {
            synchronized (writeLock) {
                if (outStream != null && connected) {
                    outStream.write(buildPubAckPacket(pktId));
                    outStream.flush();
                }
            }
        } catch (Exception e) {
            closeSocket();
        }
    }

    public void publishText(final String topic, final String value) {
        publishString(topic, value, true);
    }

    public void publishString(final String topic, final String value, final boolean retain) {
        try { publishBytes(topic, (value == null ? "" : value).getBytes("UTF-8"), retain); }
        catch (Exception ignored) {}
    }

    public void publishBytes(final String topic, final byte[] bytes, final boolean retain) {
        if (!connected || bytes == null) return;
        byte[] prev = lastPublished.get(topic);
        if (prev != null && java.util.Arrays.equals(prev, bytes)) return;
        pubExec.execute(new Runnable() {
            @Override
            public void run() {
                if (publishRaw(topic, bytes, retain)) lastPublished.put(topic, bytes);
            }
        });
    }

    public void forcePublishString(final String topic, final String value, final boolean retain) {
        try {
            final byte[] bytes = (value == null ? "" : value).getBytes("UTF-8");
            lastPublished.remove(topic);
            pubExec.execute(new Runnable() {
                @Override
                public void run() {
                    if (publishRaw(topic, bytes, retain)) lastPublished.put(topic, bytes);
                }
            });
        } catch (Exception ignored) {}
    }

    private boolean publishRaw(String topic, byte[] payload, boolean retain) {
        if (!connected) return false;
        try {
            byte[] tBytes = topic.getBytes("UTF-8");
            int rem = 2 + tBytes.length + payload.length;
            ByteArrayOutputStream pkt = new ByteArrayOutputStream(5 + rem);
            pkt.write(0x30 | (retain ? 0x01 : 0x00));
            writeRemainingLength(pkt, rem);
            pkt.write((tBytes.length >> 8) & 0xFF);
            pkt.write(tBytes.length & 0xFF);
            pkt.write(tBytes);
            pkt.write(payload);
            synchronized (writeLock) {
                if (outStream == null || !connected) return false;
                outStream.write(pkt.toByteArray());
                outStream.flush();
            }
            return true;
        } catch (Exception e) {
            closeSocket();
            return false;
        }
    }

    public void publishDiscovery(final WallpadDriver driver, final boolean edsAvailable) {
        if (!connected || driver == null) return;
        pubExec.execute(new Runnable() {
            @Override
            public void run() {
                lastPublished.clear();
                sendAllDiscovery(driver, edsAvailable);
                Log.i(TAG, "Published dynamic HA MQTT Discovery configs");
            }
        });
    }

    private void sendAllDiscovery(WallpadDriver driver, boolean edsAvailable) {
        try {
            String vendor = driver.getVendorName();
            String model = driver.getModelLabel();
            String drvId = sanitizeDeviceId(driver.getDriverId());
            JSONObject devPam = makeDevice("open_wallpad_" + drvId + "_pam", "월패드", vendor, model);
            JSONObject devEntry = makeDevice("open_wallpad_" + drvId + "_entry", "월패드 출입", vendor, "Entry Bridge");
            JSONObject devEds = makeDevice("open_wallpad_" + drvId + "_eds", "월패드 검침", vendor, "EDS Metering");

            publishLightDiscovery(driver, devPam);
            publishClimateDiscovery(driver, devPam);
            publishCoverAndLockDiscovery(driver, devPam);
            publishHvacAndSafetyDiscovery(driver, devPam);
            publishOutletAndSensorDiscovery(driver, devPam);
            publishEntryAndElevatorDiscovery(devEntry, devEds, edsAvailable);
        } catch (Exception e) {
            Log.e(TAG, "sendAllDiscovery error", e);
        }
    }

    private void publishLightDiscovery(WallpadDriver pam, JSONObject devPam) throws Exception {
        for (PamManager.DeviceState d : pam.getDevicesByCategory("light")) {
            int n = d.deviceNumber;
            JSONObject cfg = baseCfg(devPam, "wallpad_light_" + n, d.displayName);
            cfg.put("stat_t", "wallpad/pam/light/" + n + "/state");
            cfg.put("cmd_t", "wallpad/cmd/light/" + n + "/set");
            cfg.put("pl_on", "on");
            cfg.put("pl_off", "off");
            if (PamManager.isDimmerDevice(d)) {
                cfg.put("bri_stat_t", "wallpad/pam/light/" + n + "/brightness");
                cfg.put("bri_cmd_t", "wallpad/cmd/light/" + n + "/brightness/set");
                cfg.put("bri_scl", 100);
            }
            publishConfig("light", "wallpad_light_" + n, cfg);
        }
        PamManager.DeviceState ms = pam.findDevice("mainSwitch", 1);
        if (ms != null) {
            JSONObject msCfg = baseCfg(devPam, "wallpad_main_switch", ms.displayName);
            msCfg.put("stat_t", "wallpad/pam/main_switch/state");
            msCfg.put("cmd_t", "wallpad/cmd/main_switch/set");
            msCfg.put("pl_on", "on");
            msCfg.put("pl_off", "off");
            publishConfig("light", "wallpad_main_switch", msCfg);
        }
    }

    private void publishClimateDiscovery(WallpadDriver pam, JSONObject devPam) throws Exception {
        List<PamManager.DeviceState> heaters = pam.getDevicesByCategory("thermostat");
        for (PamManager.DeviceState d : heaters) {
            int n = d.deviceNumber;
            JSONObject cfg = baseCfg(devPam, "wallpad_heater_" + n, d.displayName);
            cfg.put("modes", new JSONArray("[\"off\",\"heat\"]"));
            cfg.put("mode_stat_t", "wallpad/pam/heater/" + n + "/mode");
            cfg.put("mode_cmd_t", "wallpad/cmd/heater/" + n + "/mode/set");
            cfg.put("curr_temp_t", "wallpad/pam/heater/" + n + "/current_temp");
            cfg.put("temp_stat_t", "wallpad/pam/heater/" + n + "/target_temp");
            cfg.put("temp_cmd_t", "wallpad/cmd/heater/" + n + "/target_temp/set");
            cfg.put("min_temp", 5);
            cfg.put("max_temp", 40);
            cfg.put("temp_step", 1);
            cfg.put("temp_unit", "C");
            publishConfig("climate", "wallpad_heater_" + n, cfg);
            if (n == 1 && d.subsBySort.containsKey("thermostatAwayMode")) {
                publishSimpleSwitch(devPam, "wallpad_boiler_away", "보일러 외출 모드",
                        "wallpad/pam/boiler_away/state", "wallpad/cmd/boiler_away/set");
            }
        }
        for (PamManager.DeviceState d : pam.getDevicesByCategory("aircon")) {
            int n = d.deviceNumber;
            JSONObject cfg = baseCfg(devPam, "wallpad_aircon_" + n, d.displayName);
            cfg.put("modes", new JSONArray("[\"off\",\"cool\",\"heat\",\"auto\",\"dry\",\"fan_only\"]"));
            cfg.put("mode_stat_t", "wallpad/pam/aircon/" + n + "/mode");
            cfg.put("mode_cmd_t", "wallpad/cmd/aircon/" + n + "/mode/set");
            cfg.put("curr_temp_t", "wallpad/pam/aircon/" + n + "/current_temp");
            cfg.put("temp_stat_t", "wallpad/pam/aircon/" + n + "/target_temp");
            cfg.put("temp_cmd_t", "wallpad/cmd/aircon/" + n + "/target_temp/set");
            cfg.put("fan_modes", new JSONArray("[\"auto\",\"low\",\"medium\",\"high\"]"));
            cfg.put("fan_mode_stat_t", "wallpad/pam/aircon/" + n + "/fan_mode");
            cfg.put("fan_mode_cmd_t", "wallpad/cmd/aircon/" + n + "/fan_mode/set");
            cfg.put("min_temp", 18);
            cfg.put("max_temp", 30);
            cfg.put("temp_step", 1);
            cfg.put("temp_unit", "C");
            publishConfig("climate", "wallpad_aircon_" + n, cfg);
        }
    }

    private void publishCoverAndLockDiscovery(WallpadDriver pam, JSONObject devPam) throws Exception {
        for (PamManager.DeviceState d : pam.getDevicesByCategory("curtain")) {
            int n = d.deviceNumber;
            JSONObject cfg = baseCfg(devPam, "wallpad_curtain_" + n, d.displayName);
            cfg.put("cmd_t", "wallpad/cmd/curtain/" + n + "/set");
            cfg.put("stat_t", "wallpad/pam/curtain/" + n + "/state");
            cfg.put("pos_t", "wallpad/pam/curtain/" + n + "/position");
            cfg.put("set_pos_t", "wallpad/cmd/curtain/" + n + "/position/set");
            cfg.put("pl_open", "open");
            cfg.put("pl_cls", "close");
            cfg.put("pl_stop", "stop");
            publishConfig("cover", "wallpad_curtain_" + n, cfg);
        }
        for (PamManager.DeviceState d : pam.getDevicesByCategory("doorLock")) {
            int n = d.deviceNumber;
            JSONObject cfg = baseCfg(devPam, "wallpad_doorlock_" + n, d.displayName);
            cfg.put("stat_t", "wallpad/pam/doorlock/" + n + "/state");
            cfg.put("cmd_t", "wallpad/cmd/doorlock/" + n + "/set");
            cfg.put("pl_lock", "lock");
            cfg.put("pl_unlk", "unlock");
            publishConfig("lock", "wallpad_doorlock_" + n, cfg);
        }
    }

    private void publishHvacAndSafetyDiscovery(WallpadDriver pam, JSONObject devPam) throws Exception {
        PamManager.DeviceState fan = pam.findDevice("fanSystem", 1);
        if (fan != null) {
            JSONObject fanCfg = baseCfg(devPam, "wallpad_fan", fan.displayName);
            fanCfg.put("stat_t", "wallpad/pam/fan/state");
            fanCfg.put("cmd_t", "wallpad/cmd/fan/set");
            fanCfg.put("pl_on", "on");
            fanCfg.put("pl_off", "off");
            fanCfg.put("pct_stat_t", "wallpad/pam/fan/speed");
            fanCfg.put("pct_cmd_t", "wallpad/cmd/fan/speed/set");
            fanCfg.put("spd_rng_min", 1);
            fanCfg.put("spd_rng_max", 3);
            fanCfg.put("pr_modes", new JSONArray("[\"Auto\",\"Night\",\"Bypass\",\"약풍\",\"중풍\",\"강풍\",\"자동\"]"));
            fanCfg.put("pr_mode_stat_t", "wallpad/pam/fan/preset");
            fanCfg.put("pr_mode_cmd_t", "wallpad/cmd/fan/preset/set");
            publishConfig("fan", "wallpad_fan", fanCfg);
            if (fan.subsBySort.containsKey("reservation")) {
                publishTimerSelect(devPam, "wallpad_fan_timer", fan.displayName + " 예약",
                        "wallpad/pam/fan/timer", "wallpad/cmd/fan/timer/set");
            }
            if (fan.subsBySort.containsKey("filterReset")) {
                publishButton(devPam, "wallpad_fan_filter_reset", fan.displayName + " 필터 리셋",
                        "wallpad/cmd/fan/filter_reset", "RESET", "mdi:air-filter");
            }
        }
        PamManager.DeviceState cleaner = pam.findDevice("airCleaner", 1);
        if (cleaner != null) {
            JSONObject clFan = baseCfg(devPam, "wallpad_air_cleaner_fan", cleaner.displayName);
            clFan.put("stat_t", "wallpad/pam/air_cleaner/state");
            clFan.put("cmd_t", "wallpad/cmd/air_cleaner/set");
            clFan.put("pl_on", "on");
            clFan.put("pl_off", "off");
            clFan.put("pr_modes", new JSONArray("[\"약풍\",\"중풍\",\"강풍\",\"터보\",\"자동\"]"));
            clFan.put("pr_mode_stat_t", "wallpad/pam/air_cleaner/preset");
            clFan.put("pr_mode_cmd_t", "wallpad/cmd/air_cleaner/preset/set");
            publishConfig("fan", "wallpad_air_cleaner_fan", clFan);
            if (cleaner.subsBySort.containsKey("reservation")) {
                publishTimerSelect(devPam, "wallpad_air_cleaner_timer", cleaner.displayName + " 예약",
                        "wallpad/pam/air_cleaner/timer", "wallpad/cmd/air_cleaner/timer/set");
            }
            if (cleaner.subsBySort.containsKey("filterReset")) {
                publishButton(devPam, "wallpad_air_cleaner_filter_reset", cleaner.displayName + " 필터 리셋",
                        "wallpad/cmd/air_cleaner/filter_reset", "RESET", "mdi:air-filter");
            }
        }
        PamManager.DeviceState gas = pam.findDevice("gasLock", 1);
        if (gas != null) {
            // Read-only state sensor + close-only safety button
            publishSensor(devPam, "wallpad_gas_valve", gas.displayName + " 상태",
                    "wallpad/pam/gas/state", null, null, null, "mdi:valve");
            publishButton(devPam, "wallpad_gas_valve_close", gas.displayName + " 잠금",
                    "wallpad/cmd/gas/close", "CLOSE", "mdi:valve-closed");
        }
    }

    private void publishOutletAndSensorDiscovery(WallpadDriver pam, JSONObject devPam) throws Exception {
        List<PamManager.DeviceState> outlets = pam.getDevicesByCategory("standbyPowerSwitch");
        for (PamManager.DeviceState d : outlets) {
            int n = d.deviceNumber;
            JSONObject sw = baseCfg(devPam, "wallpad_plug_" + n, d.displayName);
            sw.put("stat_t", "wallpad/pam/plug/" + n + "/state");
            sw.put("cmd_t", "wallpad/cmd/plug/" + n + "/set");
            sw.put("pl_on", "on");
            sw.put("pl_off", "off");
            sw.put("dev_cla", "outlet");
            publishConfig("switch", "wallpad_plug_" + n, sw);
            if (d.subsBySort.containsKey("electricMeter")) {
                publishSensor(devPam, "wallpad_plug_" + n + "_power", d.displayName + " 전력",
                        "wallpad/pam/plug/" + n + "/power", "power", "W", "measurement", null);
            }
        }
        if (!outlets.isEmpty()) {
            publishSensor(devPam, "wallpad_total_power", "대기전력 총 소비전력",
                    "wallpad/pam/total_power", "power", "W", "measurement", "mdi:flash");
        }
        if (pam.findDevice("airQualitySensor", 1) != null) {
            publishSensor(devPam, "wallpad_air_temp", "실내 온도 (월패드)", "wallpad/pam/air/temp", "temperature", "°C", "measurement", null);
            publishSensor(devPam, "wallpad_air_humidity", "실내 습도 (월패드)", "wallpad/pam/air/humidity", "humidity", "%", "measurement", null);
            publishSensor(devPam, "wallpad_air_co2", "실내 이산화탄소", "wallpad/pam/air/co2", "carbon_dioxide", "ppm", "measurement", null);
            publishSensor(devPam, "wallpad_air_pm25", "실내 초미세먼지 (PM2.5)", "wallpad/pam/air/pm25", "pm25", "µg/m³", "measurement", null);
            publishSensor(devPam, "wallpad_air_pm10", "실내 미세먼지 (PM10)", "wallpad/pam/air/pm10", "pm10", "µg/m³", "measurement", null);
        }
        for (PamManager.DeviceState z : pam.getDevicesByCategory("contactSensor")) {
            String cla = z.deviceNumber == 1 ? "door" : "motion";
            publishBinarySensor(devPam, "wallpad_security_zone_" + z.deviceNumber, z.displayName,
                    "wallpad/pam/security/" + z.deviceNumber, cla);
        }
        PamManager.DeviceState away = pam.findDevice("awaySwitch", 1);
        if (away != null) publishSimpleSwitch(devPam, "wallpad_away_mode", away.displayName, "wallpad/pam/away/state", "wallpad/cmd/away/set");
        PamManager.DeviceState prev = pam.findDevice("preventSwitch", 1);
        if (prev != null) publishSimpleSwitch(devPam, "wallpad_prevent_mode", prev.displayName, "wallpad/pam/prevent/state", "wallpad/cmd/prevent/set");
        publishBinarySensor(devPam, "wallpad_emergency_active", "비상 경보", "wallpad/safety/emergency/active", "safety");
        publishSensor(devPam, "wallpad_emergency_type", "비상 경보 유형", "wallpad/safety/emergency/type", null, null, null, "mdi:alarm-light");
    }

    private void publishEntryAndElevatorDiscovery(JSONObject devEntry, JSONObject devEds, boolean edsAvailable) throws Exception {
        if (config.isElevatorConfigured()) {
            publishSensor(devEntry, "wallpad_elevator_floor", "엘리베이터 층", "wallpad/elevator/floor", null, null, null, "mdi:elevator");
            publishSensor(devEntry, "wallpad_elevator_direction", "엘리베이터 방향", "wallpad/elevator/direction", null, null, null, "mdi:swap-vertical");
            publishSensor(devEntry, "wallpad_elevator_status", "엘리베이터 운행상태", "wallpad/elevator/status", null, null, null, "mdi:elevator-passenger");
            publishBinarySensor(devEntry, "wallpad_elevator_calling", "엘리베이터 호출 중", "wallpad/elevator/calling", "running");
            publishButton(devEntry, "wallpad_elevator_call_up", "엘리베이터 호출(상행)", "wallpad/cmd/elevator/call", "up", "mdi:arrow-up-bold-box");
            publishButton(devEntry, "wallpad_elevator_call_down", "엘리베이터 호출(하행)", "wallpad/cmd/elevator/call", "down", "mdi:arrow-down-bold-box");
        }
        publishButton(devEntry, "wallpad_lobby_open", "공동현관 열기", "wallpad/cmd/entry/lobby_open", "OPEN", "mdi:door-open");
        publishButton(devEntry, "wallpad_front_door_open", "세대현관 열기", "wallpad/cmd/entry/front_door_open", "OPEN", "mdi:door-closed-lock");
        publishBinarySensor(devEntry, "wallpad_lobby_call", "공동현관 호출", "wallpad/entry/lobby_call", "occupancy");
        publishBinarySensor(devEntry, "wallpad_door_call", "세대현관 호출", "wallpad/entry/door_call", "occupancy");
        publishSensor(devEntry, "wallpad_entry_log", "공동현관 열기 상태", "wallpad/entry/log", null, null, null, "mdi:door");
        if (edsAvailable) {
            publishSensor(devEds, "wallpad_eds_elec", "전기 당월 사용량", "wallpad/eds/elec_month", "energy", "kWh", "total_increasing", null);
            publishSensor(devEds, "wallpad_eds_water", "수도 당월 사용량", "wallpad/eds/water_month", "water", "m³", "total_increasing", null);
            publishSensor(devEds, "wallpad_eds_gas", "가스 당월 사용량", "wallpad/eds/gas_month", "gas", "m³", "total_increasing", null);
        }
    }

    private void publishTimerSelect(JSONObject dev, String uid, String name, String statT, String cmdT) throws Exception {
        JSONObject c = baseCfg(dev, uid, name);
        c.put("stat_t", statT);
        c.put("cmd_t", cmdT);
        c.put("options", new JSONArray("[\"꺼짐\",\"30분\",\"60분\",\"90분\"]"));
        c.put("ic", "mdi:timer-outline");
        publishConfig("select", uid, c);
    }

    private void publishConfig(String domain, String uid, JSONObject cfg) throws Exception {
        publishRaw("homeassistant/" + domain + "/open_wallpad/" + uid + "/config", cfg.toString().getBytes("UTF-8"), true);
    }

    private static String sanitizeDeviceId(String raw) {
        if (raw == null || raw.isEmpty()) return "generic";
        String clean = raw.replaceAll("[^A-Za-z0-9_]", "_");
        return clean.isEmpty() ? "generic" : clean;
    }

    private void publishSensor(JSONObject dev, String uid, String name, String statT, String devCla, String unit, String stateCla, String icon) throws Exception {
        JSONObject c = baseCfg(dev, uid, name);
        c.put("stat_t", statT);
        if (devCla != null) c.put("dev_cla", devCla);
        if (unit != null) c.put("unit_of_meas", unit);
        if (stateCla != null) c.put("stat_cla", stateCla);
        if (icon != null) c.put("ic", icon);
        publishConfig("sensor", uid, c);
    }

    private void publishBinarySensor(JSONObject dev, String uid, String name, String statT, String devCla) throws Exception {
        JSONObject c = baseCfg(dev, uid, name);
        c.put("stat_t", statT);
        c.put("pl_on", "ON");
        c.put("pl_off", "OFF");
        if (devCla != null) c.put("dev_cla", devCla);
        publishConfig("binary_sensor", uid, c);
    }

    private void publishButton(JSONObject dev, String uid, String name, String cmdT, String pl, String icon) throws Exception {
        JSONObject c = baseCfg(dev, uid, name);
        c.put("cmd_t", cmdT);
        c.put("pl_prs", pl);
        if (icon != null) c.put("ic", icon);
        publishConfig("button", uid, c);
    }

    private void publishSimpleSwitch(JSONObject dev, String uid, String name, String statT, String cmdT) throws Exception {
        JSONObject c = baseCfg(dev, uid, name);
        c.put("stat_t", statT);
        c.put("cmd_t", cmdT);
        c.put("pl_on", "on");
        c.put("pl_off", "off");
        publishConfig("switch", uid, c);
    }

    private static JSONObject makeDevice(String id, String name, String mfr, String model) throws Exception {
        return new JSONObject().put("ids", new JSONArray().put(id)).put("name", name).put("mf", mfr).put("mdl", model);
    }

    private static JSONObject baseCfg(JSONObject dev, String uid, String name) throws Exception {
        return new JSONObject().put("uniq_id", uid).put("obj_id", uid).put("name", name).put("avty_t", AVAILABILITY_TOPIC).put("dev", dev);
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

    private static void writeStr(ByteArrayOutputStream out, String s) throws Exception {
        byte[] b = (s == null ? "" : s).getBytes("UTF-8");
        out.write((b.length >> 8) & 0xFF);
        out.write(b.length & 0xFF);
        out.write(b);
    }

    private static void writeRemainingLength(ByteArrayOutputStream out, int len) {
        do {
            int d = len % 128;
            len /= 128;
            if (len > 0) d |= 0x80;
            out.write(d);
        } while (len > 0);
    }

    private static int readRemainingLength(DataInputStream in) throws Exception {
        int mult = 1, val = 0, enc;
        do {
            enc = in.readUnsignedByte();
            val += (enc & 127) * mult;
            mult *= 128;
        } while ((enc & 128) != 0);
        return val;
    }

    private static byte[] concat(byte[] a, byte[] b) {
        byte[] r = new byte[a.length + b.length];
        System.arraycopy(a, 0, r, 0, a.length);
        System.arraycopy(b, 0, r, a.length, b.length);
        return r;
    }
}
