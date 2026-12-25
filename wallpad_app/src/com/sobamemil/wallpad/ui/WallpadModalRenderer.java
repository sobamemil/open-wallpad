package com.sobamemil.wallpad.ui;

import android.graphics.Canvas;
import android.graphics.Paint;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Draws floating Call/Event banners, Toast notifications, and all dedicated modals
 * (Settings with Web Setup URL/PIN/GitHub Updater, Weather Forecast with Open-Meteo fallback,
 * Outlets modal, Safety Confirm modal). Zero hardcoded personal entity IDs.
 */
public final class WallpadModalRenderer {
    private String cachedQrUrl = "";
    private boolean[][] cachedQrMatrix = null;

    public void drawBanners(Canvas c, WallpadTheme th, NativeIcons icons, WallpadStateModel st,
                            WallpadHitPool hits, int pressedIdx) {
        if (st.sleepActive) return;

        if (st.isCallActive()) {
            JSONObject entry = st.entryObj();
            boolean doorCalling = entry != null && entry.optBoolean("doorCalling", false);
            int bl = 260, bt = 96, br = 1660, bb = 178;
            th.drawBox(c, bl, bt, br, bb, th.bgOchre, 4, 6);
            th.fillPaint.setColor(th.bgCoral);
            c.drawRect(bl + 22, bt + 18, bl + 68, bt + 64, th.fillPaint);
            th.strokePaint.setColor(th.ink);
            th.strokePaint.setStrokeWidth(2f);
            c.drawRect(bl + 22, bt + 18, bl + 68, bt + 64, th.strokePaint);
            icons.drawBell(c, bl + 45f, bt + 41f, 24f, th);

            Paint tP = th.setupText(20f, th.ochreInk, true, false, Paint.Align.LEFT);
            c.drawText(doorCalling ? "초인종 울림" : "공동현관 호출", bl + 84f, bt + 37f, tP);
            Paint sP = th.setupText(14f, th.ochreInk, false, false, Paint.Align.LEFT);
            c.drawText(doorCalling ? "우리집 초인종이 눌렸습니다" : "공동현관에서 호출했습니다", bl + 84f, bt + 60f, sP);

            int rx = br - 22;
            th.drawComicButton(c, rx - 82, bt + 19, rx, bb - 19, "종료", th.bgPanel, th.textPrimary, 14f, pressedIdx == hits.count, false);
            hits.add(rx - 82, bt + 19, rx, bb - 19, WallpadHitPool.KIND_BANNER_DISMISS_CALL, null, null, 0, false, true, false);
            rx -= 92;
            th.drawComicButton(c, rx - 96, bt + 19, rx, bb - 19, "영상통화", th.bgSky, th.textPrimary, 14f, pressedIdx == hits.count, false);
            hits.add(rx - 96, bt + 19, rx, bb - 19, WallpadHitPool.KIND_BANNER_VIDEO_CALL, null, null, 0, false, true, false);
            rx -= 106;
            if (doorCalling) {
                th.drawComicButton(c, rx - 144, bt + 19, rx, bb - 19, "우리집 현관 열기", th.bgCoral, th.textPrimary, 14f, pressedIdx == hits.count, false);
                hits.add(rx - 144, bt + 19, rx, bb - 19, WallpadHitPool.KIND_BANNER_OPEN_FRONT, null, null, 0, false, true, false);
            } else {
                th.drawComicButton(c, rx - 128, bt + 19, rx, bb - 19, "공동현관 열기", th.bgCoral, th.textPrimary, 14f, pressedIdx == hits.count, false);
                hits.add(rx - 128, bt + 19, rx, bb - 19, WallpadHitPool.KIND_BANNER_OPEN_LOBBY, null, null, 0, false, true, false);
            }
            return;
        }

        JSONObject evAlert = st.activeEventAlert();
        if (evAlert != null) {
            int bl = 340, bt = 96, br = 1580, bb = 174;
            th.drawBox(c, bl, bt, br, bb, th.bgSky, 4, 6);
            th.fillPaint.setColor(th.bgOchre);
            c.drawRect(bl + 20, bt + 16, bl + 64, bt + 60, th.fillPaint);
            th.strokePaint.setColor(th.ink);
            th.strokePaint.setStrokeWidth(2f);
            c.drawRect(bl + 20, bt + 16, bl + 64, bt + 60, th.strokePaint);
            if ("safety".equals(evAlert.optString("kind", ""))) icons.drawLock(c, bl + 42f, bt + 38f, 22f, false, th);
            else icons.drawBell(c, bl + 42f, bt + 38f, 22f, th);

            Paint tP = th.setupText(18f, th.textPrimary, true, false, Paint.Align.LEFT);
            c.drawText(evAlert.optString("title", "생활 알림"), bl + 78f, bt + 34f, tP);
            Paint sP = th.setupText(14f, th.textSecondary, false, true, Paint.Align.LEFT);
            th.drawEllipsized(c, evAlert.optString("message", ""), bl + 78f, bt + 58f, 1020f, sP, false);
            th.drawComicButton(c, br - 98, bt + 21, br - 20, bb - 21, "확인", th.bgOchre, th.ochreInk, 13f, pressedIdx == hits.count, true);
            hits.add(br - 98, bt + 21, br - 20, bb - 21, WallpadHitPool.KIND_BANNER_DISMISS_EVENT, null, null, 0, false, true, true);
        }
    }

    public void drawToast(Canvas c, WallpadTheme th, WallpadStateModel st) {
        if (!st.hasActiveToast()) return;
        Paint p = th.setupText(15f, WallpadTheme.WHITE, false, false, Paint.Align.CENTER);
        int w = Math.min(1200, Math.round(p.measureText(st.toastMsg)) + 48);
        int tl = 960 - w / 2, tr = 960 + w / 2, tt = 994, tb = 1044;
        th.drawBox(c, tl, tt, tr, tb, st.toastWarn ? th.toastWarnBg : th.ink, 3, 4);
        c.drawText(st.toastMsg, 960f, th.centerBaseline((tt + tb) * 0.5f, p), p);
    }

    public void drawModal(Canvas c, WallpadTheme th, NativeArtCache art, NativeIcons icons,
                          WallpadStateModel st, WallpadHitPool hits, int pressedIdx) {
        if (st.activeModal == WallpadStateModel.MODAL_NONE) return;
        th.fillPaint.setColor(0xA60F172A);
        c.drawRect(0, 0, 1920, 1080, th.fillPaint);

        if (st.activeModal == WallpadStateModel.MODAL_SETTINGS) {
            hits.add(0, 0, 1920, 1080, WallpadHitPool.KIND_CLOSE_SETTINGS, null, null, 0, true, false, false);
            drawSettingsModal(c, th, st, hits, pressedIdx);
        } else if (st.activeModal == WallpadStateModel.MODAL_WEATHER) {
            hits.add(0, 0, 1920, 1080, WallpadHitPool.KIND_CLOSE_WEATHER, null, null, 0, true, false, false);
            drawWeatherModal(c, th, icons, st, hits, pressedIdx);
        } else if (st.activeModal == WallpadStateModel.MODAL_OUTLETS) {
            hits.add(0, 0, 1920, 1080, WallpadHitPool.KIND_CLOSE_OUTLETS, null, null, 0, true, false, false);
            drawOutletsModal(c, th, st, hits, pressedIdx);
        } else if (st.activeModal == WallpadStateModel.MODAL_CONFIRM) {
            hits.add(0, 0, 1920, 1080, WallpadHitPool.KIND_CONFIRM_CANCEL, null, null, 0, true, false, false);
            drawConfirmModal(c, th, icons, st, hits, pressedIdx);
        }
    }

    private void drawSettingsModal(Canvas c, WallpadTheme th, WallpadStateModel st,
                                   WallpadHitPool hits, int pressedIdx) {
        int ml = 420, mt = 88, mr = 1500, mb = 992;
        th.drawBox(c, ml, mt, mr, mb, th.bgPanel, 4, 8);
        hits.add(ml, mt, mr, mb, WallpadHitPool.KIND_NONE, null, null, 0, false, false, false);

        int tagR = th.drawComicTag(c, ml + 28, mt + 22, "시스템 · 화면 · 웹 설정", th.bgOchre, th.ochreInk);
        boolean standalone = st.isStandaloneMode();
        th.drawComicBadgeLeft(c, tagR + 10, mt + 23, standalone ? "단독 모드" : "HA 연동",
                standalone ? th.bgSage : th.bgSky, th.textPrimary, false);
        th.drawComicButton(c, mr - 98, mt + 20, mr - 28, mt + 56, "닫기", th.bgPanel, th.textPrimary, 13f, pressedIdx == hits.count, true);
        hits.add(mr - 98, mt + 20, mr - 28, mt + 56, WallpadHitPool.KIND_CLOSE_SETTINGS, null, null, 0, true, true, true);

        JSONObject conn = st.connObj();
        int standbySec = conn != null ? conn.optInt("standbyTimeoutSec", 90) : 90;
        String sleepMode = st.getSleepModePref();
        String sleepLabel = "screen_off".equals(sleepMode) ? "화면 끄기" : ("off".equals(sleepMode) ? "사용 안 함" : "초저휘도 시계");
        int dayB = conn != null ? conn.optInt("dayBrightnessPct", 100) : 100;
        int nightB = conn != null ? conn.optInt("nightBrightnessPct", 65) : 65;
        boolean voiceOn = conn == null || conn.optBoolean("voiceAlertEnabled", true);
        boolean quietNight = conn == null || conn.optBoolean("voiceQuietNight", true);
        String voiceProf = conn != null ? conn.optString("voiceProfile", "ko-KR-SunHiNeural") : "ko-KR-SunHiNeural";

        int boxW = 504;
        int b1l = ml + 28, b1t = mt + 72, b1r = b1l + boxW, b1b = b1t + 94;
        th.drawBox(c, b1l, b1t, b1r, b1b, th.bgPanelAlt, 2, 0);
        Paint lp = th.setupText(14f, th.textPrimary, true, false, Paint.Align.LEFT);
        c.drawText("주간 · 야간 테마", b1l + 16f, b1t + 26f, lp);
        String thBadge = "day".equals(st.themeMode) ? "주간 고정" : ("night".equals(st.themeMode) ? "야간 고정" : "자동 전환");
        th.drawComicBadgeRight(c, b1r - 16, b1t + 10, thBadge, th.badgeBg, th.textPrimary, false);
        String[] thKeys = {"auto", "day", "night"};
        String[] thLbls = {"자동(해·달)", "주간 고정", "야간 고정"};
        for (int i = 0; i < 3; i++) {
            int bl = b1l + 16 + i * 160;
            boolean act = thKeys[i].equals(st.themeMode);
            th.drawComicButton(c, bl, b1t + 44, bl + 150, b1t + 80, thLbls[i],
                    act ? th.bgOchre : th.bgPanel, act ? th.ochreInk : th.textPrimary, 13f, pressedIdx == hits.count, true);
            hits.add(bl, b1t + 44, bl + 150, b1t + 80, WallpadHitPool.KIND_THEME_SET, thKeys[i], null, 0, false, true, true);
        }

        int b2l = b1r + 16, b2r = mr - 28;
        th.drawBox(c, b2l, b1t, b2r, b1b, th.bgPanelAlt, 2, 0);
        c.drawText("대기 시계 자동 전환", b2l + 16f, b1t + 26f, lp);
        th.drawComicBadgeRight(c, b2r - 16, b1t + 10, standbySec == 0 ? "끄기" : (standbySec + "초"), th.badgeBg, th.textPrimary, true);
        int[] sbSecs = {60, 90, 180, 0};
        String[] sbLbls = {"60초", "90초", "3분", "끄기"};
        for (int i = 0; i < 4; i++) {
            int bl = b2l + 16 + i * 120;
            boolean act = standbySec == sbSecs[i];
            th.drawComicButton(c, bl, b1t + 44, bl + 112, b1t + 80, sbLbls[i],
                    act ? th.bgOchre : th.bgPanel, act ? th.ochreInk : th.textPrimary, 13f, pressedIdx == hits.count, true);
            hits.add(bl, b1t + 44, bl + 112, b1t + 80, WallpadHitPool.KIND_STANDBY_SEC, null, null, sbSecs[i], false, true, true);
        }

        int b3t = b1b + 14, b3b = b3t + 226;
        th.drawBox(c, b1l, b3t, b1r, b3b, th.bgPanelAlt, 2, 0);
        c.drawText("화면 밝기 (주간 / 야간)", b1l + 16f, b3t + 26f, lp);
        th.drawComicBadgeRight(c, b1r - 16, b3t + 10, "주 " + dayB + "% · 야 " + nightB + "%", th.badgeBg, th.textPrimary, true);
        int[] dayVals = {60, 80, 100};
        for (int i = 0; i < 3; i++) {
            int bl = b1l + 16 + i * 160;
            boolean act = dayB == dayVals[i];
            th.drawComicButton(c, bl, b3t + 44, bl + 150, b3t + 78, "주간 " + dayVals[i] + "%",
                    act ? th.bgOchre : th.bgPanel, act ? th.ochreInk : th.textPrimary, 13f, pressedIdx == hits.count, true);
            hits.add(bl, b3t + 44, bl + 150, b3t + 78, WallpadHitPool.KIND_BRIGHT_DAY, null, null, dayVals[i], false, true, true);
        }
        int[] nightVals = {40, 65, 85};
        for (int i = 0; i < 3; i++) {
            int bl = b1l + 16 + i * 160;
            boolean act = nightB == nightVals[i];
            th.drawComicButton(c, bl, b3t + 86, bl + 150, b3t + 120, "야간 " + nightVals[i] + "%",
                    act ? th.bgOchre : th.bgPanel, act ? th.ochreInk : th.textPrimary, 13f, pressedIdx == hits.count, true);
            hits.add(bl, b3t + 86, bl + 150, b3t + 120, WallpadHitPool.KIND_BRIGHT_NIGHT, null, null, nightVals[i], false, true, true);
        }
        c.drawText("취침 시간 (23:00–06:00)", b1l + 16f, b3t + 154f, lp);
        th.drawComicBadgeRight(c, b1r - 16, b3t + 138, sleepLabel, th.badgeBg, th.textPrimary, false);
        String[] smKeys = {"dim_clock", "screen_off", "off"};
        String[] smLbls = {"초저휘도 시계", "화면 끄기", "끄기"};
        for (int i = 0; i < 3; i++) {
            int bl = b1l + 16 + i * 160;
            boolean act = smKeys[i].equals(sleepMode);
            th.drawComicButton(c, bl, b3t + 174, bl + 150, b3t + 208, smLbls[i],
                    act ? th.bgOchre : th.bgPanel, act ? th.ochreInk : th.textPrimary, 13f, pressedIdx == hits.count, true);
            hits.add(bl, b3t + 174, bl + 150, b3t + 208, WallpadHitPool.KIND_SLEEP_MODE, smKeys[i], null, 0, false, true, true);
        }

        th.drawBox(c, b2l, b3t, b2r, b3b, th.bgPanelAlt, 2, 0);
        c.drawText("생활 알림 음성 안내", b2l + 16f, b3t + 26f, lp);
        String voiceBadge = voiceOn ? ("ko-KR-InJoonNeural".equals(voiceProf) ? "인준 · 남성" : "선희 · 여성") : "꺼짐";
        th.drawComicBadgeRight(c, b2r - 16, b3t + 10, voiceBadge, th.badgeBg, voiceOn ? th.accentEmerald : th.textPrimary, false);
        th.drawComicButton(c, b2l + 16, b3t + 44, b2l + 170, b3t + 78, "음성 " + (voiceOn ? "ON" : "OFF"),
                voiceOn ? th.bgSage : th.bgPanel, th.textPrimary, 13f, pressedIdx == hits.count, true);
        hits.add(b2l + 16, b3t + 44, b2l + 170, b3t + 78, WallpadHitPool.KIND_VOICE_TOGGLE, null, null, 0, false, true, true);
        th.drawComicButton(c, b2l + 178, b3t + 44, b2l + 332, b3t + 78, "야간무음 " + (quietNight ? "ON" : "OFF"),
                quietNight ? th.bgOchre : th.bgPanel, quietNight ? th.ochreInk : th.textPrimary, 13f, pressedIdx == hits.count, true);
        hits.add(b2l + 178, b3t + 44, b2l + 332, b3t + 78, WallpadHitPool.KIND_QUIET_TOGGLE, null, null, 0, false, true, true);
        th.drawComicButton(c, b2l + 340, b3t + 44, b2r - 16, b3t + 78, "음성 테스트",
                th.bgSky, th.textPrimary, 13f, pressedIdx == hits.count, true);
        hits.add(b2l + 340, b3t + 44, b2r - 16, b3t + 78, WallpadHitPool.KIND_NAMED_ACT, "test-voice", null, 0, false, true, true);

        boolean isSunHi = !"ko-KR-InJoonNeural".equals(voiceProf);
        th.drawComicButton(c, b2l + 16, b3t + 86, b2l + 247, b3t + 120, "여성 (선희)",
                isSunHi ? th.bgOchre : th.bgPanel, isSunHi ? th.ochreInk : th.textPrimary, 13f, pressedIdx == hits.count, true);
        hits.add(b2l + 16, b3t + 86, b2l + 247, b3t + 120, WallpadHitPool.KIND_VOICE_PROFILE, "ko-KR-SunHiNeural", null, 0, false, true, true);
        th.drawComicButton(c, b2l + 257, b3t + 86, b2r - 16, b3t + 120, "남성 (인준)",
                !isSunHi ? th.bgOchre : th.bgPanel, !isSunHi ? th.ochreInk : th.textPrimary, 13f, pressedIdx == hits.count, true);
        hits.add(b2l + 257, b3t + 86, b2r - 16, b3t + 120, WallpadHitPool.KIND_VOICE_PROFILE, "ko-KR-InJoonNeural", null, 0, false, true, true);

        // Phone Web Setup URL + 4-digit PIN inside voice box bottom
        String webUrl = st.getSetupWebUrl();
        String setupPin = st.getSetupPin();
        c.drawText("스마트폰 웹 설정 (Wi-Fi 전용)", b2l + 16f, b3t + 154f, lp);
        th.drawComicBadgeRight(c, b2r - 16, b3t + 138, "PIN " + setupPin, th.bgOchre, th.ochreInk, true);
        th.drawBox(c, b2l + 16, b3t + 174, b2r - 134, b3t + 208, th.bgPanel, 2, 0);
        Paint uP = th.setupText(14f, th.textPrimary, true, true, Paint.Align.LEFT);
        th.drawEllipsized(c, webUrl.isEmpty() ? "Wi-Fi(wlan0) 연결 대기 중..." : webUrl, b2l + 26f, th.centerBaseline(b3t + 191f, uP), 310f, uP, false);
        th.drawComicButton(c, b2r - 124, b3t + 174, b2r - 16, b3t + 208, "PIN 변경", th.bgCoral, th.textPrimary, 13f, pressedIdx == hits.count, true);
        hits.add(b2r - 124, b3t + 174, b2r - 16, b3t + 208, WallpadHitPool.KIND_PIN_REGEN, null, null, 0, false, true, true);

        drawSettingsUpdaterAndStatus(c, th, st, hits, pressedIdx, b1l, b2r, b3b + 14, mb - 22);
    }

    private void drawSettingsUpdaterAndStatus(Canvas c, WallpadTheme th, WallpadStateModel st,
                                              WallpadHitPool hits, int pressedIdx,
                                              int left, int right, int top, int bottom) {
        int uBottom = top + 114;
        th.drawBox(c, left, top, right, uBottom, th.bgPanelAlt, 2, 0);
        JSONObject upd = st.updaterObj();
        JSONObject appCfg = st.appConfigObj();
        String curVer = upd != null ? upd.optString("currentVersion", "1.0.0") : "1.0.0";
        String latestVer = upd != null ? upd.optString("latestVersion", "") : "";
        boolean updAvail = upd != null && upd.optBoolean("updateAvailable", false);
        boolean autoUpd = appCfg != null && appCfg.optBoolean("autoUpdateEnabled", false);
        String updMsg = upd != null ? upd.optString("statusMessage", "대기 중") : "대기 중";

        Paint lp = th.setupText(14f, th.textPrimary, true, false, Paint.Align.LEFT);
        c.drawText("앱 업데이트 (GitHub Releases) · 현재 v" + curVer + (latestVer.isEmpty() ? "" : " / 최신 v" + latestVer), left + 16f, top + 28f, lp);
        th.drawComicBadgeRight(c, right - 16, top + 12, updAvail ? "업데이트 가능" : updMsg,
                updAvail ? th.bgOchre : th.badgeBg, updAvail ? th.ochreInk : th.textPrimary, false);

        int btnY = top + 56, btnB = uBottom - 16;
        th.drawComicButton(c, left + 16, btnY, left + 250, btnB, "업데이트 확인", th.bgSky, th.textPrimary, 13f, pressedIdx == hits.count, true);
        hits.add(left + 16, btnY, left + 250, btnB, WallpadHitPool.KIND_UPDATE_CHECK, null, null, 0, false, true, true);
        th.drawComicButton(c, left + 260, btnY, left + 520, btnB, updAvail ? "지금 업데이트" : "최신 상태",
                updAvail ? th.bgOchre : th.bgPanel, updAvail ? th.ochreInk : th.textMuted, 13f, pressedIdx == hits.count, true);
        if (updAvail) hits.add(left + 260, btnY, left + 520, btnB, WallpadHitPool.KIND_UPDATE_INSTALL, null, null, 0, false, true, true);
        th.drawComicButton(c, left + 530, btnY, right - 16, btnB, "자동 업데이트: " + (autoUpd ? "ON" : "OFF"),
                autoUpd ? th.bgSage : th.bgPanel, th.textPrimary, 13f, pressedIdx == hits.count, true);
        hits.add(left + 530, btnY, right - 16, btnB, WallpadHitPool.KIND_AUTO_UPDATE_TOGGLE, null, null, 0, false, true, true);

        int sTop = uBottom + 14;
        th.drawBox(c, left, sTop, right, bottom, th.bgPanelAlt, 2, 0);
        JSONObject conn = st.connObj();
        String dong = conn != null ? conn.optString("dong", "") : "";
        String ho = conn != null ? conn.optString("ho", "") : "";
        String unitSuffix = (!dong.isEmpty() && !ho.isEmpty()) ? (" (" + dong + "동 " + ho + "호)") : "";
        c.drawText("시스템 상태 · 세대 정보" + unitSuffix, left + 16f, sTop + 26f, lp);

        boolean pamOk = conn != null && conn.optBoolean("pam", false);
        boolean mqttOk = conn != null && conn.optBoolean("mqtt", false);
        boolean haOk = st.isHaOnline();
        boolean wOk = conn != null && conn.optBoolean("weatherOnline", false);
        boolean evOk = conn != null && conn.optBoolean("elevator", false);

        String[] sNames = {"PAM · MQTT", "HA · 날씨", "엘리베이터", "앱 버전"};
        String[] sVals = {
                (pamOk ? "PAM 정상" : "PAM 대기") + " / " + (mqttOk ? "ON" : "OFF"),
                (st.isStandaloneMode() ? "단독" : (haOk ? "연동" : "대기")) + " / " + (wOk ? "날씨 정상" : "대기"),
                evOk ? "연동됨" : "미설정",
                "v" + curVer
        };
        int[] sCols = {
                pamOk ? th.accentEmerald : th.textSecondary,
                (haOk || wOk) ? th.accentEmerald : th.textSecondary,
                evOk ? th.accentEmerald : th.textSecondary,
                th.textPrimary
        };
        int cw = 242;
        for (int i = 0; i < 4; i++) {
            int rl = left + 16 + i * (cw + 10), rr = rl + cw, rt = sTop + 42, rb = sTop + 76;
            th.drawBox(c, rl, rt, rr, rb, th.bgPanel, 2, 0);
            Paint skP = th.setupText(12f, th.textMuted, false, false, Paint.Align.LEFT);
            c.drawText(sNames[i], rl + 10f, th.centerBaseline((rt + rb) * 0.5f, skP), skP);
            Paint svP = th.setupText(12f, sCols[i], true, true, Paint.Align.RIGHT);
            c.drawText(sVals[i], rr - 10f, th.centerBaseline((rt + rb) * 0.5f, svP), svP);
        }
        int aY = bottom - 50, aB = bottom - 14;
        boolean remoteDoorOn = conn != null && conn.optBoolean("remoteDoorUnlockEnabled", false);
        th.drawComicButton(c, right - 322, sTop + 8, right - 152, sTop + 36,
                "원격 문열기: " + (remoteDoorOn ? "ON" : "OFF"),
                remoteDoorOn ? th.bgCoral : th.bgPanel, th.textPrimary, 12f, pressedIdx == hits.count, true);
        hits.add(right - 322, sTop + 8, right - 152, sTop + 36, WallpadHitPool.KIND_REMOTE_DOOR_TOGGLE, null, null, 0, false, true, true);
        th.drawComicButton(c, right - 142, sTop + 8, right - 16, sTop + 36, "설정 초기화", th.bgCoral, th.textPrimary, 12f, pressedIdx == hits.count, true);
        hits.add(right - 142, sTop + 8, right - 16, sTop + 36, WallpadHitPool.KIND_FACTORY_RESET, null, null, 0, false, true, true);
        drawSetupQrStrip(c, th, st, left + 16, sTop + 86, right - 16, aY - 12);
        th.drawComicButton(c, left + 16, aY, left + 340, aB, "연결 및 예보 새로고침", th.bgOchre, th.ochreInk, 13f, pressedIdx == hits.count, true);
        hits.add(left + 16, aY, left + 340, aB, WallpadHitPool.KIND_NAMED_ACT, "reconnect-all", null, 0, false, true, true);
        if (st.hasNativeVendorHome()) {
            th.drawComicButton(c, left + 350, aY, left + 674, aB, "안드로이드 설정", th.bgPanel, th.textPrimary, 13f, pressedIdx == hits.count, true);
            hits.add(left + 350, aY, left + 674, aB, WallpadHitPool.KIND_LAUNCH_APP, "com.commax.settings", null, 0, false, true, true);
            th.drawComicButton(c, left + 684, aY, right - 16, aB, st.getNativeHomeLabel(), th.bgPanel, th.textPrimary, 13f, pressedIdx == hits.count, true);
            hits.add(left + 684, aY, right - 16, aB, WallpadHitPool.KIND_LAUNCH_APP, "com.commax.homeopticon", null, 0, false, true, true);
        } else {
            th.drawComicButton(c, left + 350, aY, right - 16, aB, "안드로이드 설정", th.bgPanel, th.textPrimary, 13f, pressedIdx == hits.count, true);
            hits.add(left + 350, aY, right - 16, aB, WallpadHitPool.KIND_LAUNCH_APP, "com.android.settings", null, 0, false, true, true);
        }
    }

    private void drawSetupQrStrip(Canvas c, WallpadTheme th, WallpadStateModel st, int l, int t, int r, int b) {
        String webUrl = st.getSetupWebUrl();
        th.drawBox(c, l, t, r, b, th.bgPanel, 2, 0);
        int boxH = b - t;
        if (webUrl == null || webUrl.isEmpty()) {
            Paint eP = th.setupText(14f, th.textMuted, false, false, Paint.Align.CENTER);
            c.drawText("Wi-Fi(wlan0) 연결 시 스마트폰 웹 설정 QR 코드가 표시됩니다.", (l + r) * 0.5f, th.centerBaseline((t + b) * 0.5f, eP), eP);
            return;
        }
        if (!webUrl.equals(cachedQrUrl) || cachedQrMatrix == null) {
            try {
                cachedQrMatrix = QrCodeEncoder.encode(webUrl, QrCodeEncoder.EcLevel.M);
                cachedQrUrl = webUrl;
            } catch (Exception ignored) {
                cachedQrMatrix = null;
                cachedQrUrl = "";
            }
        }
        int qrSide = Math.min(boxH - 16, 168);
        int qrLeft = l + 14;
        int qrTop = t + (boxH - qrSide) / 2;
        if (cachedQrMatrix != null) {
            int n = cachedQrMatrix.length;
            int quiet = 4;
            int totalModules = n + quiet * 2;
            int modPx = Math.max(1, qrSide / totalModules);
            int drawnSide = modPx * totalModules;
            int ox = qrLeft + (qrSide - drawnSide) / 2;
            int oy = qrTop + (qrSide - drawnSide) / 2;
            th.fillPaint.setColor(WallpadTheme.WHITE);
            c.drawRect(ox, oy, ox + drawnSide, oy + drawnSide, th.fillPaint);
            th.fillPaint.setColor(0xFF000000);
            for (int row = 0; row < n; row++) {
                boolean[] line = cachedQrMatrix[row];
                int py = oy + (row + quiet) * modPx;
                for (int col = 0; col < n; col++) {
                    if (line[col]) {
                        int px = ox + (col + quiet) * modPx;
                        c.drawRect(px, py, px + modPx, py + modPx, th.fillPaint);
                    }
                }
            }
        }
        float tx = qrLeft + qrSide + 24f;
        c.drawText("스마트폰 카메라로 QR 스캔 (홈 Wi-Fi 전용)", tx, t + 44f, th.setupText(16f, th.textPrimary, true, false, Paint.Align.LEFT));
        th.drawEllipsized(c, webUrl, tx, t + 78f, (r - tx) - 20f, th.setupText(18f, th.accentSky, true, true, Paint.Align.LEFT), false);
        c.drawText("접속 PIN: " + st.getSetupPin() + "  (보안상 QR 코드에는 PIN이 포함되지 않습니다)", tx, t + 114f, th.setupText(14f, th.textPrimary, true, true, Paint.Align.LEFT));
        c.drawText("브라우저가 열리면 위 PIN을 입력해 기기·날씨·HA·업데이트를 설정하세요.", tx, t + 144f, th.setupRegular(13f, th.textSecondary, false, Paint.Align.LEFT));
    }

    private void drawWeatherModal(Canvas c, WallpadTheme th, NativeIcons icons, WallpadStateModel st,
                                  WallpadHitPool hits, int pressedIdx) {
        int ml = 290, mt = 180, mr = 1630, mb = 900;
        th.drawBox(c, ml, mt, mr, mb, th.bgPanel, 4, 8);
        hits.add(ml, mt, mr, mb, WallpadHitPool.KIND_NONE, null, null, 0, false, false, false);

        th.drawComicTag(c, ml + 28, mt + 24, "우리집 날씨 예보 (시간별 · 주간)", th.bgSky, th.textPrimary);
        th.drawComicButton(c, mr - 98, mt + 22, mr - 28, mt + 58, "닫기", th.bgPanel, th.textPrimary, 13f, pressedIdx == hits.count, true);
        hits.add(mr - 98, mt + 22, mr - 28, mt + 58, WallpadHitPool.KIND_CLOSE_WEATHER, null, null, 0, true, true, true);

        WallpadStateModel.WeatherSummary w = st.getWeatherSummary();
        WallpadStateModel.WeatherFx fx = st.resolveWeatherFx(st.effTheme);
        JSONObject wObj = st.resolveWeatherEntityObj();
        JSONObject wa = st.optObj(wObj, "attributes");
        String hum = (wa != null && wa.has("humidity")) ? String.valueOf((int) Math.round(wa.optDouble("humidity", 0))) : "--";
        String uv = (wa != null && wa.has("uv_index")) ? WallpadStateModel.formatNum(wa.optDouble("uv_index", 0)) : "--";

        String[] pTitles = {"현재 날씨", "실외 바람", "습도 · 구름", "자외선 지수", "대기질 등급", "실외 미세먼지"};
        String[] pVals = {
                w.temp + "° " + w.cond,
                WallpadStateModel.formatNum(fx.windMs) + " m/s · " + fx.bearingKo,
                hum + "% · " + fx.cloudPct + "%",
                "UV " + uv,
                w.grade.isEmpty() ? "--" : w.grade,
                (w.pm25.isEmpty() ? "--" : w.pm25) + " / " + (w.pm10.isEmpty() ? "--" : w.pm10)
        };
        int pw = 204, pt = mt + 78, pb = mt + 146;
        for (int i = 0; i < 6; i++) {
            int pl = ml + 28 + i * (pw + 12);
            th.drawBox(c, pl, pt, pl + pw, pb, th.bgInset, 2, 0);
            Paint lbP = th.setupText(12f, th.textMuted, false, false, Paint.Align.LEFT);
            c.drawText(pTitles[i], pl + 12f, pt + 24f, lbP);
            Paint vP = th.setupText(18f, th.textPrimary, true, true, Paint.Align.LEFT);
            th.drawEllipsized(c, pVals[i], pl + 12f, pt + 52f, pw - 20f, vP, false);
        }

        JSONObject fc = st.resolveForecastsObj();
        JSONArray hourly = st.optArr(fc, "hourly");
        JSONArray daily = st.optArr(fc, "daily");
        SimpleDateFormat isoParse = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm", Locale.US);

        Paint secP = th.setupText(14f, th.textPrimary, true, false, Paint.Align.LEFT);
        c.drawText("시간별 예보 (3시간 간격)", ml + 28f, mt + 174f, secP);
        int hLen = hourly != null ? Math.min(8, hourly.length()) : 0;
        if (hLen == 0) {
            th.drawBox(c, ml + 28, mt + 186, mr - 28, mt + 362, th.bgPanelAlt, 2, 0);
            Paint eP = th.setupText(15f, th.textSecondary, false, false, Paint.Align.CENTER);
            c.drawText("날씨 예보를 불러오는 중입니다.", 960f, th.centerBaseline(mt + 274f, eP), eP);
        } else {
            int cw = 152, ct = mt + 186, cb = mt + 362;
            for (int hi = 0; hi < hLen; hi++) {
                JSONObject item = hourly.optJSONObject(hi);
                if (item == null) continue;
                int cl = ml + 28 + hi * (cw + 10);
                th.drawBox(c, cl, ct, cl + cw, cb, th.bgPanelAlt, 2, 0);
                String dt = item.optString("datetime", "");
                String hLbl = "+" + (hi * 3) + "h";
                try {
                    if (dt.length() >= 16) {
                        Date d = isoParse.parse(dt.substring(0, 16));
                        Calendar hc = Calendar.getInstance();
                        hc.setTime(d);
                        int hh = hc.get(Calendar.HOUR_OF_DAY);
                        hLbl = (hh < 10 ? "0" : "") + hh + "시";
                    }
                } catch (Exception ignored) {}
                String cond = item.optString("condition", "");
                String hTemp = item.has("temperature") ? WallpadStateModel.formatNum(item.optDouble("temperature", 0)) : "--";
                double rain = item.optDouble("precipitation", 0.0);
                String hWind = item.has("wind_speed") ? WallpadStateModel.formatNum(Math.round((item.optDouble("wind_speed", 0.0) / 3.6) * 10.0) / 10.0) : "--";
                float cx = cl + cw * 0.5f;
                c.drawText(hLbl, cx, ct + 26f, th.setupText(13f, th.textPrimary, true, true, Paint.Align.CENTER));
                icons.drawWeatherCond(c, WallpadStateModel.conditionIconKey(cond), cx, ct + 56f, 30f, th);
                c.drawText(hTemp + "°", cx, ct + 96f, th.setupText(19f, th.textPrimary, true, true, Paint.Align.CENTER));
                c.drawText(WallpadStateModel.conditionKo(cond), cx, ct + 118f, th.setupText(12f, th.textSecondary, false, false, Paint.Align.CENTER));
                c.drawText(String.format(Locale.US, "%.1fmm · %sm/s", rain, hWind), cx, ct + 144f, th.setupText(11f, th.accentSky, false, true, Paint.Align.CENTER));
            }
        }

        c.drawText("주간 예보 (오늘 · 이번 주)", ml + 28f, mt + 402f, secP);
        int dLen = daily != null ? Math.min(7, daily.length()) : 0;
        if (dLen == 0) {
            th.drawBox(c, ml + 28, mt + 414, mr - 28, mb - 28, th.bgPanelAlt, 2, 0);
            Paint eP = th.setupText(15f, th.textSecondary, false, false, Paint.Align.CENTER);
            c.drawText("주간 예보를 불러오는 중입니다.", 960f, th.centerBaseline((mt + 414 + mb - 28) * 0.5f, eP), eP);
        } else {
            int dw = 175, dtT = mt + 414, dtB = mb - 28;
            for (int di = 0; di < dLen; di++) {
                JSONObject item = daily.optJSONObject(di);
                if (item == null) continue;
                int dl = ml + 28 + di * (dw + 10);
                th.drawBox(c, dl, dtT, dl + dw, dtB, th.bgPanelAlt, 2, 0);
                String dLbl = di == 0 ? "오늘" : (di == 1 ? "내일" : ("+" + di + "일"));
                String dtStr = item.optString("datetime", "");
                if (di >= 2 && dtStr.length() >= 10) {
                    try {
                        Date dd = new SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(dtStr.substring(0, 10));
                        Calendar dc = Calendar.getInstance();
                        dc.setTime(dd);
                        dLbl = (dc.get(Calendar.MONTH) + 1) + "/" + dc.get(Calendar.DAY_OF_MONTH)
                                + "(" + WallpadStateModel.WEEKDAYS_KO[dc.get(Calendar.DAY_OF_WEEK) - 1] + ")";
                    } catch (Exception ignored) {}
                }
                String cond = item.optString("condition", "");
                String dHi = item.has("temperature") ? String.valueOf(Math.round(item.optDouble("temperature", 0))) : "--";
                String dLo = item.has("templow") ? String.valueOf(Math.round(item.optDouble("templow", 0))) : "--";
                int pop = item.optInt("precipitation_probability", 0);
                float cx = dl + dw * 0.5f;
                c.drawText(dLbl, cx, dtT + 42f, th.setupText(14f, th.textPrimary, true, false, Paint.Align.CENTER));
                icons.drawWeatherCond(c, WallpadStateModel.conditionIconKey(cond), cx, dtT + 100f, 36f, th);
                c.drawText(WallpadStateModel.conditionKo(cond), cx, dtT + 150f, th.setupText(13f, th.textSecondary, false, false, Paint.Align.CENTER));
                c.drawText(dHi + "° /", cx - 2f, dtT + 194f, th.setupText(17f, th.accentCoral, true, true, Paint.Align.RIGHT));
                c.drawText(" " + dLo + "°", cx - 2f, dtT + 194f, th.setupText(17f, th.accentSky, true, true, Paint.Align.LEFT));
                c.drawText("강수확률 " + pop + "%", cx, dtT + 236f, th.setupText(12f, th.textSecondary, false, true, Paint.Align.CENTER));
            }
        }
    }

    private void drawOutletsModal(Canvas c, WallpadTheme th, WallpadStateModel st,
                                  WallpadHitPool hits, int pressedIdx) {
        int ml = 470, mt = 180, mr = 1450, mb = 900;
        th.drawBox(c, ml, mt, mr, mb, th.bgPanel, 4, 8);
        hits.add(ml, mt, mr, mb, WallpadHitPool.KIND_NONE, null, null, 0, false, false, false);

        List<WallpadStateModel.OutletItem> outlets = st.buildOutlets();
        st.regOutlets.clear();
        st.regOutlets.addAll(outlets);
        JSONObject pam = st.pamObj();
        double pamTotalW = pam != null ? pam.optDouble("totalPowerW", 0.0) : 0.0;

        th.drawComicTag(c, ml + 28, mt + 24, "대기전력 콘센트 (" + outlets.size() + "구) · " + WallpadStateModel.formatNum(pamTotalW) + " W", th.bgOchre, th.ochreInk);
        th.drawComicButton(c, mr - 98, mt + 22, mr - 28, mt + 58, "닫기", th.bgPanel, th.textPrimary, 13f, pressedIdx == hits.count, true);
        hits.add(mr - 98, mt + 22, mr - 28, mt + 58, WallpadHitPool.KIND_CLOSE_OUTLETS, null, null, 0, true, true, true);

        int ow = 456, oh = 104, og = 12;
        for (int o = 0; o < outlets.size() && o < 10; o++) {
            WallpadStateModel.OutletItem out = outlets.get(o);
            boolean hasLoad = out.on && out.watts > 1.0;
            int col = o % 2, row = o / 2;
            int ol = ml + 28 + col * (ow + og), ot = mt + 84 + row * (oh + og);
            boolean oPr = pressedIdx == hits.count;
            int oOff = oPr ? 2 : 0;
            th.drawBox(c, ol + oOff, ot + oOff, ol + ow + oOff, ot + oh + oOff,
                    hasLoad ? th.bgSky : th.bgPanelAlt, 2, oPr ? 0 : 3);
            c.drawText(out.name, ol + 16f + oOff, ot + 44f + oOff, th.setupText(15f, th.textPrimary, true, false, Paint.Align.LEFT));
            c.drawText(("auto".equals(out.mode) ? "자동" : "수동") + " · " + (out.on ? "ON" : "OFF"),
                    ol + 16f + oOff, ot + 68f + oOff, th.setupText(12f, th.textMuted, false, false, Paint.Align.LEFT));
            Paint owP = th.setupText(20f, th.textPrimary, true, true, Paint.Align.RIGHT);
            c.drawText(WallpadStateModel.formatNum(out.watts) + " W", ol + ow - 16f + oOff, th.centerBaseline(ot + oh * 0.5f + oOff, owP), owP);
            hits.add(ol, ot, ol + ow, ot + oh, WallpadHitPool.KIND_OUTLET, null, null, o, false, true, true);
        }
    }

    private void drawConfirmModal(Canvas c, WallpadTheme th, NativeIcons icons, WallpadStateModel st,
                                  WallpadHitPool hits, int pressedIdx) {
        int ml = 700, mt = 384, mr = 1220, mb = 696;
        th.drawBox(c, ml, mt, mr, mb, th.bgPanel, 4, 8);
        hits.add(ml, mt, mr, mb, WallpadHitPool.KIND_NONE, null, null, 0, false, false, false);

        th.drawBox(c, ml + 28, mt + 28, ml + 76, mt + 76, th.bgInset, 2, 0);
        if ("door".equals(st.confirmIcon)) icons.drawDoor(c, ml + 52f, mt + 52f, 26f, th);
        else if ("sun".equals(st.confirmIcon)) icons.drawSun(c, ml + 52f, mt + 52f, 26f, th);
        else if ("moon".equals(st.confirmIcon)) icons.drawMoon(c, ml + 52f, mt + 52f, 26f, th);
        else if ("lock".equals(st.confirmIcon)) icons.drawLock(c, ml + 52f, mt + 52f, 26f, st.confirmDanger, th);
        else icons.drawShield(c, ml + 52f, mt + 52f, 26f, th);

        Paint tP = th.setupText(22f, th.textPrimary, true, false, Paint.Align.LEFT);
        c.drawText(st.confirmTitle, ml + 90f, th.centerBaseline(mt + 52f, tP), tP);

        Paint dP = th.setupRegular(16f, th.textSecondary, false, Paint.Align.LEFT);
        String desc = st.confirmDesc != null ? st.confirmDesc : "";
        float maxW = 464f;
        if (dP.measureText(desc) <= maxW) {
            c.drawText(desc, ml + 28f, mt + 116f, dP);
        } else {
            int split = desc.length();
            while (split > 1 && dP.measureText(desc, 0, split) > maxW) split--;
            int space = desc.lastIndexOf(' ', split);
            if (space > split / 2) split = space;
            c.drawText(desc.substring(0, split), ml + 28f, mt + 114f, dP);
            c.drawText(desc.substring(split).trim(), ml + 28f, mt + 140f, dP);
        }

        String cancelLabel = (st.confirmCancelLabel != null && !st.confirmCancelLabel.isEmpty()) ? st.confirmCancelLabel : "취소";
        String okLabel = (st.confirmOkLabel != null && !st.confirmOkLabel.isEmpty()) ? st.confirmOkLabel : "확인";
        th.drawComicButton(c, ml + 28, mb - 78, ml + 252, mb - 28, cancelLabel, th.bgPanel, th.textPrimary, 16f, pressedIdx == hits.count, false);
        hits.add(ml + 28, mb - 78, ml + 252, mb - 28, WallpadHitPool.KIND_CONFIRM_CANCEL, null, null, 0, true, true, false);
        th.drawComicButton(c, ml + 266, mb - 78, mr - 28, mb - 28, okLabel,
                st.confirmDanger ? th.bgCoral : th.bgOchre,
                st.confirmDanger ? th.textPrimary : th.ochreInk, 16f, pressedIdx == hits.count, false);
        hits.add(ml + 266, mb - 78, mr - 28, mb - 28, WallpadHitPool.KIND_CONFIRM_OK, null, null, 0, false, true, false);
    }
}
