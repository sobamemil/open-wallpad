package com.sobamemil.wallpad;

import org.json.JSONObject;

import java.lang.reflect.Field;

/*
 * Standalone JVM tests for WallpadBridgeService elevator briefing/arrival logic.
 * Uses test-only stubs only; never touches Android devices, the real ElevatorClient,
 * SOAP, MQTT, or any elevator hardware.
 */
public class WallpadBridgeServiceTest {
    private static int passed = 0;
    private static int failed = 0;

    private interface TestBody {
        void run() throws Exception;
    }

    public static void main(String[] args) {
        test("direct successful call emits banner and speaks briefing", new TestBody() {
            @Override public void run() throws Exception { testDirectSuccessfulCallSpeaksBriefing(); }
        });
        test("direct failed call does not emit alert or mark calling", new TestBody() {
            @Override public void run() throws Exception { testDirectFailedCallDoesNotEmitOrMarkCalling(); }
        });
        test("external track emits banner only, fast-polls, never calls elevator", new TestBody() {
            @Override public void run() throws Exception { testExternalTrackingBannerOnlyFastPollNoCall(); }
        });
        test("15s throttle suppresses duplicate then allows after window", new TestBody() {
            @Override public void run() throws Exception { testBriefingThrottleSuppressesThenAllowsAfterWindow(); }
        });
        test("direct call within 15s of external track is throttled without TTS", new TestBody() {
            @Override public void run() throws Exception { testExternalThenDirectInsideWindowDoesNotDoubleSpeak(); }
        });
        test("arrival after away speaks once and publishes once", new TestBody() {
            @Override public void run() throws Exception { testArrivalAfterAwaySpeaksAndPublishesOnce(); }
        });
        test("neighbor arrival without initiated call is ignored", new TestBody() {
            @Override public void run() throws Exception { testNeighborArrivalIgnoredWhenNoInitiatedCall(); }
        });
        test("external tracked call still announces arrival", new TestBody() {
            @Override public void run() throws Exception { testArrivalAfterExternalTrackStillAnnouncesArrival(); }
        });
        test("expired tracking ignores arrival", new TestBody() {
            @Override public void run() throws Exception { testExpiredTrackingIgnoresArrival(); }
        });
        test("evStatus 9 arrival triggers even without away floor", new TestBody() {
            @Override public void run() throws Exception { testArrivalByEvStatus9WithoutAway(); }
        });
        test("weather briefing helper edge cases", new TestBody() {
            @Override public void run() throws Exception { testWeatherBriefingEdgeCases(); }
        });
        test("alert dedup window boundary", new TestBody() {
            @Override public void run() throws Exception { testAlertDedupWindow(); }
        });
        test("wall-switch elevator event tracks call and publishes wall_call ON", new TestBody() {
            @Override public void run() throws Exception { testWallSwitchElevatorEventTracksAndPublishes(); }
        });
        test("fan speed and Night/Auto/Bypass MQTT mapping", new TestBody() {
            @Override public void run() throws Exception { testFanSpeedAndPresetMapping(); }
        });
        test("optimistic light publish and safety gas non-optimistic", new TestBody() {
            @Override public void run() throws Exception { testOptimisticPublishAndGasSafety(); }
        });
        test("syscline turbo, timer, filter reset, and boiler away commands", new TestBody() {
            @Override public void run() throws Exception { testExtraPamControls(); }
        });
        test("complex events and emergency alert force-speak + MQTT", new TestBody() {
            @Override public void run() throws Exception { testComplexAndEmergencyEvents(); }
        });
        test("H1: MQTT remote door unlock defaults to ON and gracefully reports rejection when toggled OFF", new TestBody() {
            @Override public void run() throws Exception { testRemoteDoorUnlockGate(); }
        });
        test("MQTT elevator refresh wakes fast poll without alert or call", new TestBody() {
            @Override public void run() throws Exception { testMqttElevatorRefreshDoesNotEmitAlertOrCall(); }
        });

        System.out.println("Tests run: " + (passed + failed) + ", passed: " + passed + ", failed: " + failed);
        if (failed > 0) {
            System.exit(1);
        }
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

    private static WallpadBridgeService newService() {
        Config.nextDong = "101";
        Config.nextHo = "1203";
        Config.last = null;
        ElevatorClient.reset();
        TtsAudioManager.reset();
        NativeElevatorSuppressor.reset();
        MqttBridgeClient.reset();
        PamManager.reset();
        PowerLockHelper.reset();
        WallpadBridgeService svc = new WallpadBridgeService();
        svc.onCreate();
        check(Config.last != null, "Config should be created by onCreate");
        check(ElevatorClient.last != null, "ElevatorClient should be created by onCreate");
        check(TtsAudioManager.last != null, "TtsAudioManager should be created by onCreate");
        check(NativeElevatorSuppressor.last != null, "NativeElevatorSuppressor should be created by onCreate");
        check(TtsAudioManager.last.suppressor == NativeElevatorSuppressor.last,
                "TtsAudioManager should receive the suppressor instance");
        check(MqttBridgeClient.last != null, "MqttBridgeClient should be created by onCreate");
        return svc;
    }

    private static void testDirectSuccessfulCallSpeaksBriefing() throws Exception {
        WallpadBridgeService svc = newService();
        ElevatorClient elevator = ElevatorClient.last;
        TtsAudioManager tts = TtsAudioManager.last;

        boolean ok = svc.callElevator(true);

        check(ok, "callElevator should return true when ElevatorClient succeeds");
        checkEquals(1, elevator.callCount, "callElevator should invoke ElevatorClient exactly once");
        checkEquals(Boolean.TRUE, elevator.callDirections.get(0), "call direction should be up");
        checkEquals(1, tts.spoken.size(), "direct successful call should speak briefing once");
        check(tts.spoken.get(0).contains("엘리베이터를 호출했습니다."), "briefing text mismatch: " + tts.spoken.get(0));
        checkEquals(Boolean.FALSE, tts.forceFlags.get(0), "briefing TTS must not be forced");

        JSONObject alert = activeAlert(svc);
        check(alert != null, "call banner should be set");
        checkEquals("elevator", alert.optString("kind"), "alert kind");
        checkEquals("엘리베이터 호출", alert.optString("title"), "alert title");
        checkEquals(tts.spoken.get(0), alert.optString("message"), "banner should match spoken briefing");
        check(getBooleanField(svc, "evWasCalling"), "successful call should mark evWasCalling");
        check(NativeElevatorSuppressor.last.active, "successful call should start native elevator audio suppression");
        checkEquals(1, NativeElevatorSuppressor.beginCount, "suppression should begin once");
        checkEquals(152000L, lastSuppressionDelayMs(svc), "suppression safety timeout should cover the call window");
    }

    private static void testDirectFailedCallDoesNotEmitOrMarkCalling() throws Exception {
        WallpadBridgeService svc = newService();
        ElevatorClient elevator = ElevatorClient.last;
        TtsAudioManager tts = TtsAudioManager.last;
        ElevatorClient.nextCallResult = false;

        boolean ok = svc.callElevator(false);

        check(!ok, "callElevator should return false when ElevatorClient fails");
        checkEquals(1, elevator.callCount, "failed call still attempts ElevatorClient once");
        checkEquals(Boolean.FALSE, elevator.callDirections.get(0), "call direction should be down");
        check(activeAlert(svc) == null, "failed call must not create a banner");
        checkEquals(0, tts.spoken.size(), "failed call must not speak");
        check(!getBooleanField(svc, "evWasCalling"), "failed call must not mark evWasCalling");
        checkEquals(0L, getLongField(svc, "lastElevatorBriefingAtMs"), "failed call must not consume briefing throttle");
        check(!NativeElevatorSuppressor.last.active, "failed call must not start native audio suppression");
        checkEquals(0, NativeElevatorSuppressor.beginCount, "failed call must not begin suppression");
    }

    private static void testExternalTrackingBannerOnlyFastPollNoCall() throws Exception {
        WallpadBridgeService svc = newService();
        ElevatorClient elevator = ElevatorClient.last;
        TtsAudioManager tts = TtsAudioManager.last;

        svc.trackExternalElevatorCall("ha_external_call");

        checkEquals(0, elevator.callCount, "external tracking must never call ElevatorClient.callElevator");
        checkEquals(0, tts.spoken.size(), "external tracking must not speak app TTS");
        checkEquals(1, elevator.fastPollDurations.size(), "external tracking should trigger one fast poll");
        checkEquals(Long.valueOf(120000L), elevator.fastPollDurations.get(0), "fast poll duration");

        JSONObject alert = activeAlert(svc);
        check(alert != null, "external tracking should show a banner");
        checkEquals("elevator", alert.optString("kind"), "alert kind");
        checkEquals("엘리베이터 호출", alert.optString("title"), "alert title");
        check(alert.optString("message").contains("엘리베이터를 호출했습니다."), "banner briefing text mismatch");
        check(getBooleanField(svc, "evWasCalling"), "external tracking should mark evWasCalling");
        check(NativeElevatorSuppressor.last.active, "external tracking should start native elevator audio suppression");
        checkEquals(1, NativeElevatorSuppressor.beginCount, "external tracking should begin suppression once");
        checkEquals(152000L, lastSuppressionDelayMs(svc), "external tracking suppression timeout should cover the call window");
    }

    private static void testBriefingThrottleSuppressesThenAllowsAfterWindow() throws Exception {
        WallpadBridgeService svc = newService();
        ElevatorClient elevator = ElevatorClient.last;
        TtsAudioManager tts = TtsAudioManager.last;

        svc.callElevator(true);
        checkEquals(1, tts.spoken.size(), "initial direct call speaks once");
        check(activeAlert(svc) != null, "initial direct call shows banner");
        long firstBriefingAt = getLongField(svc, "lastElevatorBriefingAtMs");
        check(firstBriefingAt > 0L, "briefing timestamp should be recorded");

        svc.dismissAlert();
        check(activeAlert(svc) == null, "dismissAlert should clear banner");

        svc.trackExternalElevatorCall("ha_during_window");
        check(activeAlert(svc) == null, "duplicate briefing inside 15s window must be suppressed");
        checkEquals(1, tts.spoken.size(), "suppressed external briefing must not speak");
        checkEquals(1, elevator.callCount, "external tracking must not call elevator");
        checkEquals(1, elevator.fastPollDurations.size(), "fast poll should still be triggered when briefing is throttled");
        checkEquals(Long.valueOf(120000L), elevator.fastPollDurations.get(0), "fast poll duration");

        setLongField(svc, "lastElevatorBriefingAtMs", System.currentTimeMillis() - 15001L);
        svc.trackExternalElevatorCall("ha_after_window");
        JSONObject alert = activeAlert(svc);
        check(alert != null, "briefing should be allowed after 15s window");
        checkEquals("엘리베이터 호출", alert.optString("title"), "alert title after window");
        checkEquals(1, tts.spoken.size(), "external briefing after window must still be banner-only");
    }

    private static void testExternalThenDirectInsideWindowDoesNotDoubleSpeak() throws Exception {
        WallpadBridgeService svc = newService();
        ElevatorClient elevator = ElevatorClient.last;
        TtsAudioManager tts = TtsAudioManager.last;

        svc.trackExternalElevatorCall("ha_first");
        check(activeAlert(svc) != null, "external track should emit banner");
        checkEquals(0, tts.spoken.size(), "external track banner is silent");

        svc.dismissAlert();
        boolean ok = svc.callElevator(true);

        check(ok, "direct call should still succeed");
        checkEquals(1, elevator.callCount, "direct call should reach ElevatorClient");
        check(activeAlert(svc) == null, "direct briefing within 15s of external briefing should be throttled");
        checkEquals(0, tts.spoken.size(), "throttled direct briefing should not speak");
    }

    private static void testArrivalAfterAwaySpeaksAndPublishesOnce() throws Exception {
        WallpadBridgeService svc = newService();
        ElevatorClient elevator = ElevatorClient.last;
        TtsAudioManager tts = TtsAudioManager.last;
        MqttBridgeClient mqtt = MqttBridgeClient.last;

        svc.callElevator(true);
        checkEquals(1, tts.spoken.size(), "briefing speaks once before arrival");

        ElevatorClient.Status away = new ElevatorClient.Status();
        away.floor = 3;
        away.basement = false;
        away.evStatus = 5;
        elevator.fireStatus(away);
        checkEquals(1, tts.spoken.size(), "away status should not emit arrival TTS");
        checkEquals("엘리베이터 호출", activeAlert(svc).optString("title"), "banner should remain the call briefing");

        ElevatorClient.Status home = new ElevatorClient.Status();
        home.floor = 12;
        home.basement = false;
        home.evStatus = 0;
        home.floorLabel = "12F";
        elevator.fireStatus(home);

        checkEquals(2, tts.spoken.size(), "arrival should speak once");
        checkEquals("엘리베이터가 12층에 도착했습니다.", tts.spoken.get(1), "arrival speech text");
        checkEquals(Boolean.FALSE, tts.forceFlags.get(1), "arrival speech should not be forced");
        JSONObject alert = activeAlert(svc);
        check(alert != null, "arrival banner should exist");
        checkEquals("elevator", alert.optString("kind"), "arrival alert kind");
        checkEquals("엘리베이터 도착", alert.optString("title"), "arrival alert title");
        checkEquals("엘리베이터가 12층에 도착했습니다.", alert.optString("message"), "arrival banner text");
        checkEquals(1, mqtt.countTopic("wallpad/elevator/arrived"), "arrival MQTT publish count");
        check(!getBooleanField(svc, "evWasCalling"), "arrival should clear evWasCalling");
        check(NativeElevatorSuppressor.last.active, "arrival should keep suppression briefly while native app closes");
        checkEquals(5000L, lastSuppressionDelayMs(svc), "arrival should schedule short suppression tail");
        runSuppressionEndRunnable(svc);
        check(!NativeElevatorSuppressor.last.active, "suppression runnable should restore native audio");
        checkEquals(1, NativeElevatorSuppressor.endCount, "suppression should end once");

        elevator.fireStatus(home);
        checkEquals(2, tts.spoken.size(), "repeated home status must not speak arrival again");
        checkEquals(1, mqtt.countTopic("wallpad/elevator/arrived"), "repeated home status must not republish arrival");
    }

    private static void testNeighborArrivalIgnoredWhenNoInitiatedCall() throws Exception {
        WallpadBridgeService svc = newService();
        ElevatorClient elevator = ElevatorClient.last;
        TtsAudioManager tts = TtsAudioManager.last;
        MqttBridgeClient mqtt = MqttBridgeClient.last;

        ElevatorClient.Status home = new ElevatorClient.Status();
        home.floor = 12;
        home.evStatus = 9;
        elevator.fireStatus(home);

        check(activeAlert(svc) == null, "neighbor arrival without initiated call must not alert");
        checkEquals(0, tts.spoken.size(), "neighbor arrival must not speak");
        checkEquals(0, mqtt.countTopic("wallpad/elevator/arrived"), "neighbor arrival must not publish arrived");
        check(!getBooleanField(svc, "evWasCalling"), "evWasCalling remains false");
    }

    private static void testArrivalAfterExternalTrackStillAnnouncesArrival() throws Exception {
        WallpadBridgeService svc = newService();
        ElevatorClient elevator = ElevatorClient.last;
        TtsAudioManager tts = TtsAudioManager.last;
        MqttBridgeClient mqtt = MqttBridgeClient.last;

        svc.trackExternalElevatorCall("ha");
        checkEquals(0, tts.spoken.size(), "external call briefing is silent");
        check(getBooleanField(svc, "evWasCalling"), "external tracking marks call");
        check(getBooleanField(svc, "evSawAwayWhileCalling"), "initial floor 0 is away from home floor 12");

        ElevatorClient.Status home = new ElevatorClient.Status();
        home.floor = 12;
        home.evStatus = 0;
        elevator.fireStatus(home);

        checkEquals(1, tts.spoken.size(), "arrival after external tracking should speak");
        checkEquals("엘리베이터가 12층에 도착했습니다.", tts.spoken.get(0), "arrival speech text");
        checkEquals("엘리베이터 도착", activeAlert(svc).optString("title"), "arrival alert title");
        checkEquals(1, mqtt.countTopic("wallpad/elevator/arrived"), "arrival MQTT publish count");
        check(!getBooleanField(svc, "evWasCalling"), "arrival should clear evWasCalling");
        check(NativeElevatorSuppressor.last.active, "arrival should keep suppression briefly while native app closes");
        checkEquals(5000L, lastSuppressionDelayMs(svc), "arrival should schedule short suppression tail");
        runSuppressionEndRunnable(svc);
        check(!NativeElevatorSuppressor.last.active, "suppression should end after arrival tail");
    }

    private static void testExpiredTrackingIgnoresArrival() throws Exception {
        WallpadBridgeService svc = newService();
        ElevatorClient elevator = ElevatorClient.last;
        TtsAudioManager tts = TtsAudioManager.last;
        MqttBridgeClient mqtt = MqttBridgeClient.last;

        svc.callElevator(true);
        checkEquals(1, tts.spoken.size(), "briefing speaks once");
        setLongField(svc, "evCallingSinceMs", System.currentTimeMillis() - 160000L);

        ElevatorClient.Status home = new ElevatorClient.Status();
        home.floor = 12;
        home.evStatus = 0;
        elevator.fireStatus(home);

        checkEquals(1, tts.spoken.size(), "expired call must not speak arrival");
        checkEquals(0, mqtt.countTopic("wallpad/elevator/arrived"), "expired call must not publish arrived");
        checkEquals("엘리베이터 호출", activeAlert(svc).optString("title"), "old briefing banner must not become arrival");
        check(!getBooleanField(svc, "evWasCalling"), "expired tracking should clear evWasCalling");
        check(!NativeElevatorSuppressor.last.active, "expired tracking should end native audio suppression");
        check(NativeElevatorSuppressor.endCount >= 1, "expired tracking should restore native audio");
    }

    private static void testArrivalByEvStatus9WithoutAway() throws Exception {
        WallpadBridgeService svc = newService();
        ElevatorClient elevator = ElevatorClient.last;
        TtsAudioManager tts = TtsAudioManager.last;

        elevator.getStatus().floor = 12;
        svc.callElevator(true);
        check(!getBooleanField(svc, "evSawAwayWhileCalling"), "call at home floor should not set away flag");
        checkEquals(1, tts.spoken.size(), "briefing speaks once");

        ElevatorClient.Status home = new ElevatorClient.Status();
        home.floor = 12;
        home.evStatus = 9;
        elevator.fireStatus(home);

        checkEquals(2, tts.spoken.size(), "evStatus 9 should trigger arrival speech");
        checkEquals("엘리베이터가 12층에 도착했습니다.", tts.spoken.get(1), "arrival speech text");
        checkEquals("엘리베이터 도착", activeAlert(svc).optString("title"), "arrival alert title");
        check(!getBooleanField(svc, "evWasCalling"), "arrival should clear evWasCalling");
    }

    private static void testWeatherBriefingEdgeCases() {
        checkEquals("엘리베이터를 호출했습니다.",
                WallpadBridgeService.buildElevatorWeatherBriefing(null, null, null, null, null, null),
                "empty data fallback briefing");

        String rainy = WallpadBridgeService.buildElevatorWeatherBriefing("rainy", -3.4, 80.0, null, 40, 90);
        check(rainy.contains("엘리베이터를 호출했습니다."), "rainy briefing prefix: " + rainy);
        check(rainy.contains("영하 3도"), "negative temperature formatting: " + rainy);
        check(rainy.contains("우산을 챙기세요."), "rain/precip umbrella guidance: " + rainy);
        check(rainy.contains("마스크를 챙기세요."), "fine-dust mask guidance: " + rainy);

        String mild = WallpadBridgeService.buildElevatorWeatherBriefing("sunny", 22.0, null, null, null, null);
        check(mild.contains("맑고"), "sunny weather wording: " + mild);
        check(mild.contains("22도"), "temperature wording: " + mild);
        check(mild.contains("쾌적한 날씨입니다."), "mild clothing guidance: " + mild);

        String cool = WallpadBridgeService.buildElevatorWeatherBriefing("cloudy", 10.0, null, null, null, null);
        check(cool.contains("겉옷을 챙기세요."), "cool clothing guidance: " + cool);
    }

    private static void testAlertDedupWindow() {
        WallpadBridgeService svc = newService();
        long t = 1000000L;
        check(!svc.shouldSuppressDuplicateAlert("dup", t), "first alert should not be suppressed");
        check(svc.shouldSuppressDuplicateAlert("dup", t + 14999L), "alert inside 15s window should be suppressed");
        check(!svc.shouldSuppressDuplicateAlert("dup", t + 15000L), "alert at 15s boundary should be allowed");
    }

    private static void testWallSwitchElevatorEventTracksAndPublishes() throws Exception {
        WallpadBridgeService svc = newService();
        PamManager pam = PamManager.last;
        MqttBridgeClient mqtt = MqttBridgeClient.last;

        pam.fireWallElevatorCall("down");

        check(getBooleanField(svc, "evWasCalling"), "wall switch event should start arrival tracking");
        check(NativeElevatorSuppressor.last.active, "wall switch event should start native suppression");
        checkEquals(0, ElevatorClient.callCount, "wall switch event must not re-call elevator");
        checkEquals(1, mqtt.countTopic("wallpad/elevator/wall_call"), "wall_call MQTT topic should publish once");
        int idx = mqtt.publishedTopics.indexOf("wallpad/elevator/wall_call");
        checkEquals("ON", mqtt.publishedPayloads.get(idx), "wall_call payload should be ON");
    }

    private static void testMqttElevatorRefreshDoesNotEmitAlertOrCall() throws Exception {
        WallpadBridgeService svc = newService();
        java.lang.reflect.Method handleCmd = WallpadBridgeService.class.getDeclaredMethod("handleMqttCommand", String.class, String.class);
        handleCmd.setAccessible(true);

        handleCmd.invoke(svc, "wallpad/cmd/elevator/refresh", "1");

        checkEquals(1, ElevatorClient.refreshCount, "refresh MQTT command should invoke requestImmediateRefresh once");
        checkEquals(0, ElevatorClient.callCount, "refresh MQTT command must never call elevator");
        check(!getBooleanField(svc, "evWasCalling"), "refresh MQTT command must not mark evWasCalling");
        check(activeAlert(svc) == null, "refresh MQTT command must not emit call banner");
    }

    private static void testFanSpeedAndPresetMapping() throws Exception {
        checkEquals("low", WallpadBridgeService.mapSpeedStepToPamFan(1), "step 1 -> low");
        checkEquals("medium", WallpadBridgeService.mapSpeedStepToPamFan(2), "step 2 -> medium");
        checkEquals("high", WallpadBridgeService.mapSpeedStepToPamFan(3), "step 3 -> high");
        checkEquals("0", WallpadBridgeService.mapPamFanToSpeedStep(false, "high"), "off -> speed 0");
        checkEquals("1", WallpadBridgeService.mapPamFanToSpeedStep(true, "low"), "on low -> speed 1");
        checkEquals("2", WallpadBridgeService.mapPamFanToSpeedStep(true, "medium"), "on medium -> speed 2");
        checkEquals("3", WallpadBridgeService.mapPamFanToSpeedStep(true, "high"), "on high -> speed 3");
        checkEquals("Night", WallpadBridgeService.mapPamFanModeToPreset("sleeping", "low"), "sleeping -> Night");
        checkEquals("Auto", WallpadBridgeService.mapPamFanModeToPreset("auto", "low"), "auto -> Auto");
        checkEquals("Bypass", WallpadBridgeService.mapPamFanModeToPreset("bypass", "low"), "bypass -> Bypass");
        checkEquals("강풍", WallpadBridgeService.mapPamFanModeToPreset("manual", "high"), "manual high -> 강풍");

        WallpadBridgeService svc = newService();
        PamManager pam = PamManager.last;
        MqttBridgeClient mqtt = MqttBridgeClient.last;

        PamManager.DeviceState fan = new PamManager.DeviceState();
        fan.commaxDevice = "fanSystem";
        fan.deviceNumber = 1;
        fan.vals.put("switchBinary", "off");
        fan.vals.put("modeBinary", "manual");
        fan.vals.put("fanSpeed", "low");
        pam.devicesByKey.put("fanSystem:1", fan);

        java.lang.reflect.Method handleCmd = WallpadBridgeService.class.getDeclaredMethod("handleMqttCommand", String.class, String.class);
        handleCmd.setAccessible(true);
        handleCmd.invoke(svc, "wallpad/cmd/fan/preset/set", "Night");
        check(pam.sentCommands.contains("fanSystem:1:switchBinary=on"), "Night preset from off should turn fan on");
        check(pam.sentCommands.contains("fanSystem:1:modeBinary=sleeping"), "Night preset should send sleeping");

        pam.sentCommands.clear();
        fan.vals.put("switchBinary", "on");
        handleCmd.invoke(svc, "wallpad/cmd/fan/speed/set", "3");
        check(pam.sentCommands.contains("fanSystem:1:modeBinary=manual"), "speed step should switch to manual");
        check(pam.sentCommands.contains("fanSystem:1:fanSpeed=high"), "speed step 3 should send high");

        fan.vals.put("modeBinary", "sleeping");
        fan.vals.put("fanSpeed", "low");
        pam.fireDeviceChanged(fan);
        int spIdx = mqtt.publishedTopics.lastIndexOf("wallpad/pam/fan/speed");
        int prIdx = mqtt.publishedTopics.lastIndexOf("wallpad/pam/fan/preset");
        check(spIdx >= 0 && prIdx >= 0, "fan speed and preset topics should be published");
        checkEquals("1", mqtt.publishedPayloads.get(spIdx), "published fan speed step");
        checkEquals("Night", mqtt.publishedPayloads.get(prIdx), "published fan Night preset");
    }

    private static void testOptimisticPublishAndGasSafety() throws Exception {
        WallpadBridgeService svc = newService();
        PamManager pam = PamManager.last;
        MqttBridgeClient mqtt = MqttBridgeClient.last;

        PamManager.DeviceState light7 = new PamManager.DeviceState();
        light7.commaxDevice = "light";
        light7.deviceNumber = 7;
        light7.vals.put("switchBinary", "off");
        pam.devicesByKey.put("light:7", light7);

        java.lang.reflect.Method handleCmd = WallpadBridgeService.class.getDeclaredMethod("handleMqttCommand", String.class, String.class);
        handleCmd.setAccessible(true);

        handleCmd.invoke(svc, "wallpad/cmd/light/7/set", "on");
        check(pam.sentCommands.contains("light:7:switchBinary=on"), "light 7 PAM command sent");
        int idx = mqtt.publishedTopics.lastIndexOf("wallpad/pam/light/7/state");
        check(idx >= 0, "optimistic light 7 state should be published immediately");
        checkEquals("on", mqtt.publishedPayloads.get(idx), "optimistic light 7 payload");

        // Gas valve close must NEVER publish optimistic state
        int beforeGas = mqtt.countTopic("wallpad/pam/gas/state");
        handleCmd.invoke(svc, "wallpad/cmd/gas/close", "CLOSE");
        check(pam.sentCommands.contains("gasLock:1:gasLock=lock"), "gas close command sent");
        checkEquals(beforeGas, mqtt.countTopic("wallpad/pam/gas/state"), "gas close must not publish optimistic state");
    }

    private static void testExtraPamControls() throws Exception {
        checkEquals("turbo", WallpadBridgeService.mapAirCleanerPresetToPamSpeed("터보"), "터보 -> turbo");
        checkEquals("터보", WallpadBridgeService.mapAirCleanerStateToPreset("manual", "turbo"), "manual turbo -> 터보");
        checkEquals("60", WallpadBridgeService.mapTimerLabelToPamMinutes("60분"), "60분 -> 60");
        checkEquals("90분", WallpadBridgeService.mapPamMinutesToTimerLabel("90"), "90 -> 90분");
        checkEquals("꺼짐", WallpadBridgeService.mapPamMinutesToTimerLabel("0"), "0 -> 꺼짐");

        WallpadBridgeService svc = newService();
        PamManager pam = PamManager.last;
        MqttBridgeClient mqtt = MqttBridgeClient.last;

        PamManager.DeviceState cleaner = new PamManager.DeviceState();
        cleaner.commaxDevice = "airCleaner";
        cleaner.deviceNumber = 1;
        cleaner.vals.put("switchBinary", "on");
        pam.devicesByKey.put("airCleaner:1", cleaner);

        java.lang.reflect.Method handleCmd = WallpadBridgeService.class.getDeclaredMethod("handleMqttCommand", String.class, String.class);
        handleCmd.setAccessible(true);

        handleCmd.invoke(svc, "wallpad/cmd/air_cleaner/preset/set", "터보");
        check(pam.sentCommands.contains("airCleaner:1:fanSpeed=turbo"), "syscline turbo sent");

        handleCmd.invoke(svc, "wallpad/cmd/fan/timer/set", "60분");
        check(pam.sentCommands.contains("fanSystem:1:reservation=60"), "fan timer 60 sent");

        handleCmd.invoke(svc, "wallpad/cmd/fan/filter_reset", "RESET");
        check(pam.sentCommands.contains("fanSystem:1:filterReset=on"), "fan filterReset sent");

        handleCmd.invoke(svc, "wallpad/cmd/air_cleaner/timer/set", "30분");
        check(pam.sentCommands.contains("airCleaner:1:reservation=30"), "air cleaner timer 30 sent");

        handleCmd.invoke(svc, "wallpad/cmd/air_cleaner/filter_reset", "RESET");
        check(pam.sentCommands.contains("airCleaner:1:filterReset=on"), "air cleaner filterReset sent");

        handleCmd.invoke(svc, "wallpad/cmd/boiler_away/set", "on");
        check(pam.sentCommands.contains("thermostat:1:thermostatAwayMode=awayOn"), "boiler awayOn sent");
        int awayIdx = mqtt.publishedTopics.lastIndexOf("wallpad/pam/boiler_away/state");
        check(awayIdx >= 0 && "on".equals(mqtt.publishedPayloads.get(awayIdx)), "optimistic boiler away state published");
    }

    private static void testComplexAndEmergencyEvents() throws Exception {
        WallpadBridgeService svc = newService();
        MqttBridgeClient mqtt = MqttBridgeClient.last;
        TtsAudioManager tts = TtsAudioManager.last;

        svc.handleComplexEvent(3, "parcel", "택배 도착", "무인택배함에 택배가 도착했습니다.", false);
        int cIdx = mqtt.publishedTopics.lastIndexOf("wallpad/entry/complex_event");
        check(cIdx >= 0, "complex_event topic should publish");
        check(mqtt.publishedPayloads.get(cIdx).contains("택배 도착"), "complex_event payload should contain title");
        int sumIdx = mqtt.publishedTopics.lastIndexOf("wallpad/entry/last_complex_event");
        check(sumIdx >= 0 && mqtt.publishedPayloads.get(sumIdx).contains("택배 도착"), "last_complex_event summary");

        svc.handleEmergencyEvent(true, 2, "safety", "화재 경보", "우리집 월패드에서 화재 경보가 발생했습니다.");
        checkEquals(1, tts.spoken.size(), "active emergency should speak aloud");
        checkEquals(Boolean.TRUE, tts.forceFlags.get(0), "active emergency must forceSpeak even in quiet night");
        int actIdx = mqtt.publishedTopics.lastIndexOf("wallpad/safety/emergency/active");
        int typIdx = mqtt.publishedTopics.lastIndexOf("wallpad/safety/emergency/type");
        int evtIdx = mqtt.publishedTopics.lastIndexOf("wallpad/safety/emergency/event");
        checkEquals("ON", mqtt.publishedPayloads.get(actIdx), "emergency active ON");
        checkEquals("화재 경보", mqtt.publishedPayloads.get(typIdx), "emergency type");
        check(evtIdx >= 0 && mqtt.publishedPayloads.get(evtIdx).contains("\"active\":true"), "emergency event active true");

        svc.handleEmergencyEvent(false, 2, "safety", "화재 경보 해제", "화재 경보가 정상 해제되었습니다.");
        checkEquals(1, tts.spoken.size(), "emergency release should not force-speak");
        checkEquals("OFF", mqtt.publishedPayloads.get(mqtt.publishedTopics.lastIndexOf("wallpad/safety/emergency/active")), "emergency active OFF");
        checkEquals("정상", mqtt.publishedPayloads.get(mqtt.publishedTopics.lastIndexOf("wallpad/safety/emergency/type")), "emergency type cleared");
    }

    private static void testRemoteDoorUnlockGate() throws Exception {
        WallpadBridgeService svc = newService();
        PamManager pam = PamManager.last;
        SipVisitorManager sip = SipVisitorManager.last;
        MqttBridgeClient mqtt = MqttBridgeClient.last;
        java.lang.reflect.Method handleCmd = WallpadBridgeService.class.getDeclaredMethod("handleMqttCommand", String.class, String.class);
        handleCmd.setAccessible(true);

        // Pure helper format verification
        String formatted = WallpadBridgeService.formatRemoteUnlockDisabledMessage("공동현관 열기", 0L);
        check(formatted.contains("공동현관 열기 실패") && formatted.contains("원격 문열기 비활성화"),
                "disabled message must contain failure + disabled reason: " + formatted);

        // Default is ON -> all remote unlocks work out of the box
        check(Config.last.isRemoteDoorUnlockEnabled(), "remoteDoorUnlockEnabled must default to true");
        handleCmd.invoke(svc, "wallpad/cmd/doorlock/1/set", "unlock");
        handleCmd.invoke(svc, "wallpad/cmd/entry/lobby_open", "OPEN");
        handleCmd.invoke(svc, "wallpad/cmd/entry/front_door_open", "OPEN");
        check(pam.sentCommands.contains("doorLock:1:doorLock=unlock"), "doorlock unlock allowed by default");
        checkEquals(1, sip.lobbyOpenCount, "lobby_open allowed by default");
        checkEquals(1, sip.frontOpenCount, "front_door_open allowed by default");

        // Turning OFF physically blocks unlocks, keeps lock allowed, and gracefully reports disabled status via MQTT + entry log
        svc.setRemoteDoorUnlockEnabled(false);
        pam.sentCommands.clear();
        mqtt.publishedTopics.clear();
        mqtt.publishedPayloads.clear();

        handleCmd.invoke(svc, "wallpad/cmd/doorlock/1/set", "unlock");
        checkEquals(0, pam.sentCommands.size(), "doorlock unlock must be blocked when OFF");
        checkEquals("wallpad/entry/log", mqtt.publishedTopics.get(mqtt.publishedTopics.size() - 1), "doorlock disabled must publish to wallpad/entry/log");
        check(mqtt.publishedPayloads.get(mqtt.publishedPayloads.size() - 1).contains("도어락 잠금 해제 실패")
                && mqtt.publishedPayloads.get(mqtt.publishedPayloads.size() - 1).contains("비활성화"),
                "doorlock disabled payload must explain disabled state");

        handleCmd.invoke(svc, "wallpad/cmd/entry/lobby_open", "OPEN");
        checkEquals(1, sip.lobbyOpenCount, "lobby_open must be blocked when OFF");
        String lobbyRejectPayload = mqtt.publishedPayloads.get(mqtt.publishedPayloads.size() - 1);
        checkEquals("wallpad/entry/log", mqtt.publishedTopics.get(mqtt.publishedTopics.size() - 1), "lobby disabled must publish to wallpad/entry/log");
        check(lobbyRejectPayload.contains("공동현관 열기 실패") && lobbyRejectPayload.contains("비활성화"),
                "lobby disabled payload must explain disabled state: " + lobbyRejectPayload);
        checkEquals(lobbyRejectPayload, sip.lastEntryLog, "lobby disabled message must persist in lastEntryLog");

        handleCmd.invoke(svc, "wallpad/cmd/entry/front_door_open", "OPEN");
        checkEquals(1, sip.frontOpenCount, "front_door_open must be blocked when OFF");
        String frontRejectPayload = mqtt.publishedPayloads.get(mqtt.publishedPayloads.size() - 1);
        checkEquals("wallpad/entry/log", mqtt.publishedTopics.get(mqtt.publishedTopics.size() - 1), "front door disabled must publish to wallpad/entry/log");
        check(frontRejectPayload.contains("우리집 현관 열기 실패") && frontRejectPayload.contains("비활성화"),
                "front door disabled payload must explain disabled state: " + frontRejectPayload);
        checkEquals(frontRejectPayload, sip.lastEntryLog, "front door disabled message must persist in lastEntryLog");

        handleCmd.invoke(svc, "wallpad/cmd/doorlock/1/set", "lock");
        check(pam.sentCommands.contains("doorLock:1:doorLock=lock"), "doorlock lock must remain allowed when OFF");
    }

    private static JSONObject activeAlert(WallpadBridgeService svc) throws Exception {
        Field f = WallpadBridgeService.class.getDeclaredField("activeAlert");
        f.setAccessible(true);
        return (JSONObject) f.get(svc);
    }

    private static boolean getBooleanField(WallpadBridgeService svc, String name) throws Exception {
        Field f = WallpadBridgeService.class.getDeclaredField(name);
        f.setAccessible(true);
        return f.getBoolean(svc);
    }

    private static long getLongField(WallpadBridgeService svc, String name) throws Exception {
        Field f = WallpadBridgeService.class.getDeclaredField(name);
        f.setAccessible(true);
        return f.getLong(svc);
    }

    private static Object getObjectField(WallpadBridgeService svc, String name) throws Exception {
        Field f = WallpadBridgeService.class.getDeclaredField(name);
        f.setAccessible(true);
        return f.get(svc);
    }

    private static long lastSuppressionDelayMs(WallpadBridgeService svc) throws Exception {
        android.os.Handler handler = (android.os.Handler) getObjectField(svc, "mainHandler");
        Runnable r = (Runnable) getObjectField(svc, "elevatorSuppressionEndRunnable");
        return handler.lastDelayFor(r);
    }

    private static void runSuppressionEndRunnable(WallpadBridgeService svc) throws Exception {
        Runnable r = (Runnable) getObjectField(svc, "elevatorSuppressionEndRunnable");
        r.run();
    }

    private static void setLongField(WallpadBridgeService svc, String name, long value) throws Exception {
        Field f = WallpadBridgeService.class.getDeclaredField(name);
        f.setAccessible(true);
        f.setLong(svc, value);
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static void checkEquals(Object expected, Object actual, String message) {
        if (expected == null ? actual != null : !expected.equals(actual)) {
            throw new AssertionError(message + " (expected=" + expected + ", actual=" + actual + ")");
        }
    }
}
