package com.sobamemil.wallpad.ui;

import android.graphics.Canvas;
import android.graphics.Paint;

import com.sobamemil.wallpad.Config;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;

/**
 * Draws floating Call/Event banners, Toast notifications, and all dedicated modals
 * (Settings with Web Setup URL/PIN/GitHub Updater, Weather Forecast with Open-Meteo fallback,
 * Outlets modal, Safety Confirm modal). Zero hardcoded personal entity IDs.
 */
public final class WallpadModalRenderer {
    private static final String[] TH_KEYS = {"auto", "day", "night"};
    private static final String[] TH_LBLS = {"자동(해·달)", "주간 고정", "야간 고정"};
    private static final int[] SB_SECS = {60, 90, 180, 0};
    private static final String[] SB_LBLS = {"60초", "90초", "3분", "끄기"};
    private static final int[] DAY_VALS = {60, 80, 100};
    private static final int[] NIGHT_VALS = {40, 65, 85};
    private static final String[] SM_KEYS = {"dim_clock", "screen_off", "off"};
    private static final String[] SM_LBLS = {"초저휘도 시계", "화면 끄기", "끄기"};
    private static final String[] P_TITLES = {"현재 날씨", "실외 바람", "습도 · 구름", "자외선 지수", "대기질 등급", "실외 미세먼지"};

    private final SimpleDateFormat forecastDate = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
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
        } else if (st.activeModal == WallpadStateModel.MODAL_QR_SETUP) {
            hits.add(0, 0, 1920, 1080, WallpadHitPool.KIND_CLOSE_QR_MODAL, null, null, 0, true, false, false);
            drawQrSetupModal(c, th, st, hits, pressedIdx);
        }
    }

    private void drawSettingsModal(Canvas c, WallpadTheme th, WallpadStateModel st,
                                   WallpadHitPool hits, int pressedIdx) {
        int mt = Config.FEATURE_THEME_PACKS ? 88 : 148;
        int ml = 420, mr = 1500, mb = 1080 - mt;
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
        for (int i = 0; i < 3; i++) {
            int bl = b1l + 16 + i * 160;
            boolean act = TH_KEYS[i].equals(st.themeMode);
            th.drawComicButton(c, bl, b1t + 44, bl + 150, b1t + 80, TH_LBLS[i],
                    act ? th.bgOchre : th.bgPanel, act ? th.ochreInk : th.textPrimary, 13f, pressedIdx == hits.count, true);
            hits.add(bl, b1t + 44, bl + 150, b1t + 80, WallpadHitPool.KIND_THEME_SET, TH_KEYS[i], null, 0, false, true, true);
        }

        int b2l = b1r + 16, b2r = mr - 28;
        th.drawBox(c, b2l, b1t, b2r, b1b, th.bgPanelAlt, 2, 0);
        c.drawText("대기 시계 자동 전환", b2l + 16f, b1t + 26f, lp);
        th.drawComicBadgeRight(c, b2r - 16, b1t + 10, standbySec == 0 ? "끄기" : (standbySec + "초"), th.badgeBg, th.textPrimary, true);
        for (int i = 0; i < 4; i++) {
            int bl = b2l + 16 + i * 120;
            boolean act = standbySec == SB_SECS[i];
            th.drawComicButton(c, bl, b1t + 44, bl + 112, b1t + 80, SB_LBLS[i],
                    act ? th.bgOchre : th.bgPanel, act ? th.ochreInk : th.textPrimary, 13f, pressedIdx == hits.count, true);
            hits.add(bl, b1t + 44, bl + 112, b1t + 80, WallpadHitPool.KIND_STANDBY_SEC, null, null, SB_SECS[i], false, true, true);
        }

        int b3t = b1b + 14, b3b = b3t + 226;
        th.drawBox(c, b1l, b3t, b1r, b3b, th.bgPanelAlt, 2, 0);
        c.drawText("화면 밝기 (주간 / 야간)", b1l + 16f, b3t + 26f, lp);
        th.drawComicBadgeRight(c, b1r - 16, b3t + 10, "주 " + dayB + "% · 야 " + nightB + "%", th.badgeBg, th.textPrimary, true);
        for (int i = 0; i < 3; i++) {
            int bl = b1l + 16 + i * 160;
            boolean act = dayB == DAY_VALS[i];
            th.drawComicButton(c, bl, b3t + 44, bl + 150, b3t + 78, "주간 " + DAY_VALS[i] + "%",
                    act ? th.bgOchre : th.bgPanel, act ? th.ochreInk : th.textPrimary, 13f, pressedIdx == hits.count, true);
            hits.add(bl, b3t + 44, bl + 150, b3t + 78, WallpadHitPool.KIND_BRIGHT_DAY, null, null, DAY_VALS[i], false, true, true);
        }
        for (int i = 0; i < 3; i++) {
            int bl = b1l + 16 + i * 160;
            boolean act = nightB == NIGHT_VALS[i];
            th.drawComicButton(c, bl, b3t + 86, bl + 150, b3t + 120, "야간 " + NIGHT_VALS[i] + "%",
                    act ? th.bgOchre : th.bgPanel, act ? th.ochreInk : th.textPrimary, 13f, pressedIdx == hits.count, true);
            hits.add(bl, b3t + 86, bl + 150, b3t + 120, WallpadHitPool.KIND_BRIGHT_NIGHT, null, null, NIGHT_VALS[i], false, true, true);
        }
        c.drawText("취침 시간 (23:00–06:00)", b1l + 16f, b3t + 154f, lp);
        th.drawComicBadgeRight(c, b1r - 16, b3t + 138, sleepLabel, th.badgeBg, th.textPrimary, false);
        for (int i = 0; i < 3; i++) {
            int bl = b1l + 16 + i * 160;
            boolean act = SM_KEYS[i].equals(sleepMode);
            th.drawComicButton(c, bl, b3t + 174, bl + 150, b3t + 208, SM_LBLS[i],
                    act ? th.bgOchre : th.bgPanel, act ? th.ochreInk : th.textPrimary, 13f, pressedIdx == hits.count, true);
            hits.add(bl, b3t + 174, bl + 150, b3t + 208, WallpadHitPool.KIND_SLEEP_MODE, SM_KEYS[i], null, 0, false, true, true);
        }

        th.drawBox(c, b2l, b3t, b2r, b3b, th.bgPanelAlt, 2, 0);
        if (st.hasVoiceAlerts()) {
            c.drawText("생활 알림 음성 안내", b2l + 16f, b3t + 26f, lp);
            String voiceBadge = voiceOn ? ("ko-KR-InJoonNeural".equals(voiceProf) ? "인준 · 남성" : "선희 · 여성") : "꺼짐";
            th.drawComicBadgeRight(c, b2r - 16, b3t + 10, voiceBadge, th.badgeBg, voiceOn ? th.accentEmerald : th.textPrimary, false);
            th.drawComicButton(c, b2l + 16, b3t + 44, b2l + 170, b3t + 78, "음성 " + (voiceOn ? "ON" : "OFF"),
                    voiceOn ? th.bgSage : th.bgPanel, th.textPrimary, 13f, pressedIdx == hits.count, true);
            hits.add(b2l + 16, b3t + 44, b2l + 170, b3t + 78, WallpadHitPool.KIND_VOICE_TOGGLE, null, null, 0, false, true, true);
            th.drawComicButton(c, b2l + 178, b3t + 44, b2l + 332, b3t + 78, "야간무음 22시–08시 " + (quietNight ? "ON" : "OFF"),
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

            // Phone Web Setup (QR & PIN intentionally hidden behind explicit button)
            c.drawText("스마트폰 웹 설정 (Wi-Fi 전용)", b2l + 16f, b3t + 154f, lp);
            th.drawComicBadgeRight(c, b2r - 16, b3t + 138, "PIN ••••••", th.badgeBg, th.textSecondary, true);
            th.drawComicButton(c, b2l + 16, b3t + 174, b2l + 247, b3t + 208, "QR · PIN 보기",
                    th.bgOchre, th.ochreInk, 13f, pressedIdx == hits.count, true);
            hits.add(b2l + 16, b3t + 174, b2l + 247, b3t + 208, WallpadHitPool.KIND_OPEN_QR_MODAL, null, null, 0, true, true, true);
            th.drawComicButton(c, b2l + 257, b3t + 174, b2r - 16, b3t + 208, "PIN 재발급",
                    th.bgCoral, th.textPrimary, 13f, pressedIdx == hits.count, true);
            hits.add(b2l + 257, b3t + 174, b2r - 16, b3t + 208, WallpadHitPool.KIND_PIN_REGEN, null, null, 0, false, true, true);
        } else {
            // Standalone mode: hide HA-only voice alerts completely and give full card space to Web Setup
            c.drawText("스마트폰 웹 설정 (Wi-Fi 전용)", b2l + 16f, b3t + 28f, lp);
            th.drawComicBadgeRight(c, b2r - 16, b3t + 12, "PIN ••••••", th.badgeBg, th.textSecondary, true);
            Paint descP = th.setupRegular(14f, th.textSecondary, false, Paint.Align.LEFT);
            c.drawText("홈 Wi-Fi에 연결된 스마트폰으로 QR을 스캔해", b2l + 16f, b3t + 76f, descP);
            c.drawText("기기 이름·날씨 지역·Home Assistant 연동을 설정합니다.", b2l + 16f, b3t + 100f, descP);
            String webUrl = st.getSetupWebUrl();
            th.drawBox(c, b2l + 16, b3t + 118, b2r - 16, b3t + 154, th.bgInset, 2, 0);
            Paint urlP = th.setupText(14f, th.accentSky, true, true, Paint.Align.LEFT);
            th.drawEllipsized(c, (webUrl == null || webUrl.isEmpty()) ? "Wi-Fi(wlan0) 연결 대기 중..." : webUrl,
                    b2l + 28f, th.centerBaseline(b3t + 136f, urlP), (b2r - b2l) - 56f, urlP, false);
            th.drawComicButton(c, b2l + 16, b3t + 168, b2l + 247, b3t + 208, "QR · PIN 보기",
                    th.bgOchre, th.ochreInk, 14f, pressedIdx == hits.count, true);
            hits.add(b2l + 16, b3t + 168, b2l + 247, b3t + 208, WallpadHitPool.KIND_OPEN_QR_MODAL, null, null, 0, true, true, true);
            th.drawComicButton(c, b2l + 257, b3t + 168, b2r - 16, b3t + 208, "PIN 재발급",
                    th.bgCoral, th.textPrimary, 14f, pressedIdx == hits.count, true);
            hits.add(b2l + 257, b3t + 168, b2r - 16, b3t + 208, WallpadHitPool.KIND_PIN_REGEN, null, null, 0, false, true, true);
        }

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

        String[] dynNames = new String[4];
        String[] dynVals = new String[4];
        int[] dynCols = new int[4];
        int pillCnt = 0;
        if (st.hasNativeVendorHome()) {
            dynNames[pillCnt] = st.hasMqttConfigured() ? "PAM · MQTT" : "월패드 PAM";
            dynVals[pillCnt] = st.hasMqttConfigured()
                    ? ((pamOk ? "정상" : "대기") + " / " + (mqttOk ? "ON" : "대기"))
                    : (pamOk ? "연결됨" : "대기");
            dynCols[pillCnt] = pamOk ? th.accentEmerald : th.textSecondary;
            pillCnt++;
        } else if (st.hasMqttConfigured()) {
            dynNames[pillCnt] = "MQTT";
            dynVals[pillCnt] = mqttOk ? "연결됨" : "대기";
            dynCols[pillCnt] = mqttOk ? th.accentEmerald : th.textSecondary;
            pillCnt++;
        }
        dynNames[pillCnt] = st.isStandaloneMode() ? "날씨" : "HA · 날씨";
        dynVals[pillCnt] = st.isStandaloneMode()
                ? (wOk ? "정상" : "대기")
                : ((haOk ? "연동" : "대기") + " / " + (wOk ? "정상" : "대기"));
        dynCols[pillCnt] = (haOk || wOk) ? th.accentEmerald : th.textSecondary;
        pillCnt++;
        if (st.hasElevator() && pillCnt < 3) {
            dynNames[pillCnt] = "엘리베이터";
            dynVals[pillCnt] = evOk ? "연동됨" : "대기";
            dynCols[pillCnt] = evOk ? th.accentEmerald : th.textSecondary;
            pillCnt++;
        }
        dynNames[pillCnt] = "앱 버전";
        dynVals[pillCnt] = "v" + curVer;
        dynCols[pillCnt] = th.textPrimary;
        pillCnt++;

        int pGap = 10;
        int cw = ((right - left - 32) - pGap * (pillCnt - 1)) / pillCnt;
        for (int i = 0; i < pillCnt; i++) {
            int rl = left + 16 + i * (cw + pGap);
            int rr = (i == pillCnt - 1) ? (right - 16) : (rl + cw);
            int rt = sTop + 42, rb = sTop + 76;
            th.drawBox(c, rl, rt, rr, rb, th.bgPanel, 2, 0);
            Paint skP = th.setupText(12f, th.textMuted, false, false, Paint.Align.LEFT);
            c.drawText(dynNames[i], rl + 10f, th.centerBaseline((rt + rb) * 0.5f, skP), skP);
            Paint svP = th.setupText(12f, dynCols[i], true, true, Paint.Align.RIGHT);
            c.drawText(dynVals[i], rr - 10f, th.centerBaseline((rt + rb) * 0.5f, svP), svP);
        }
        int aY = bottom - 50, aB = bottom - 14;
        if (st.hasNativeVendorHome() && st.hasMqttConfigured()) {
            boolean remoteDoorOn = conn != null && conn.optBoolean("remoteDoorUnlockEnabled", false);
            th.drawComicButton(c, right - 322, sTop + 8, right - 152, sTop + 36,
                    "원격 문열기: " + (remoteDoorOn ? "ON" : "OFF"),
                    remoteDoorOn ? th.bgCoral : th.bgPanel, th.textPrimary, 12f, pressedIdx == hits.count, true);
            hits.add(right - 322, sTop + 8, right - 152, sTop + 36, WallpadHitPool.KIND_REMOTE_DOOR_TOGGLE, null, null, 0, false, true, true);
        }
        th.drawComicButton(c, right - 142, sTop + 8, right - 16, sTop + 36, "설정 초기화", th.bgCoral, th.textPrimary, 12f, pressedIdx == hits.count, true);
        hits.add(right - 142, sTop + 8, right - 16, sTop + 36, WallpadHitPool.KIND_FACTORY_RESET, null, null, 0, false, true, true);
        int infoTop = sTop + 86, infoBottom = aY - 12;
        if (Config.FEATURE_THEME_PACKS) {
            drawThemePackSelectorStrip(c, th, st, hits, pressedIdx, left + 16, infoTop, right - 16, infoBottom);
        } else {
            th.drawBox(c, left + 16, infoTop, right - 16, infoBottom, th.bgPanel, 2, 0);
            Paint hint = th.setupRegular(15f, th.textSecondary, false, Paint.Align.CENTER);
            c.drawText("스마트폰으로 설정하려면 위의 ‘QR · PIN 보기’를 누르고 홈 Wi-Fi에서 접속하세요.",
                    (left + right) * 0.5f, th.centerBaseline((infoTop + infoBottom) * 0.5f, hint), hint);
        }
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

    private void drawThemePackSelectorStrip(Canvas c, WallpadTheme th, WallpadStateModel st,
                                            WallpadHitPool hits, int pressedIdx,
                                            int l, int t, int r, int b) {
        th.drawBox(c, l, t, r, b, th.bgPanel, 2, 0);
        String activeId = st.getActiveThemePackId();
        JSONObject appCfg = st.appConfigObj();
        JSONArray installed = appCfg != null ? appCfg.optJSONArray("installedThemes") : null;
        int totalCount = (installed != null && installed.length() > 0) ? installed.length() : 1;
        int shown = Math.min(4, totalCount);

        Paint titleP = th.setupText(14f, th.textPrimary, true, false, Paint.Align.LEFT);
        c.drawText("설치된 테마 팩", l + 16f, t + 28f, titleP);
        th.drawComicBadgeRight(c, r - 16, t + 12, totalCount + "개 설치됨", th.badgeBg, th.textSecondary, true);

        int innerL = l + 16, innerR = r - 16, gap = 12;
        int cardW = (innerR - innerL - gap * 3) / 4;
        int cardT = t + 48, cardB = b - 42;
        for (int i = 0; i < shown; i++) {
            String id = "ligne_claire";
            String name = "기본 (리뉴 클레르)";
            int sw1 = 0xFFFAF6EB, sw2 = 0xFFFFFFFF, sw3 = 0xFFF7DF75;
            if (installed != null && i < installed.length()) {
                JSONObject item = installed.optJSONObject(i);
                if (item != null) {
                    id = item.optString("id", id);
                    name = item.optString("name", id);
                    sw1 = com.sobamemil.wallpad.ThemePackManager.parseHexColor(item.optString("bgCanvas", ""), sw1);
                    sw2 = com.sobamemil.wallpad.ThemePackManager.parseHexColor(item.optString("bgPanel", ""), sw2);
                    sw3 = com.sobamemil.wallpad.ThemePackManager.parseHexColor(item.optString("bgOchre", ""), sw3);
                }
            }
            boolean isAct = id.equals(activeId);
            int cl = innerL + i * (cardW + gap);
            int cr = cl + cardW;
            boolean pr = pressedIdx == hits.count;
            int off = pr ? 2 : 0;
            th.drawBox(c, cl + off, cardT + off, cr + off, cardB + off,
                    isAct ? th.bgOchre : th.bgPanelAlt, isAct ? 3 : 2, pr ? 0 : 2);
            // Mini swatch squares
            int sx = cl + 14 + off, sy = cardT + 18 + off;
            for (int k = 0; k < 3; k++) {
                th.fillPaint.setColor(k == 0 ? sw1 : (k == 1 ? sw2 : sw3));
                c.drawRect(sx + k * 24, sy, sx + k * 24 + 18, sy + 18, th.fillPaint);
                th.strokePaint.setColor(th.ink);
                th.strokePaint.setStrokeWidth(2f);
                c.drawRect(sx + k * 24, sy, sx + k * 24 + 18, sy + 18, th.strokePaint);
            }
            if (isAct) {
                th.drawComicBadgeRight(c, cr - 12 + off, cardT + 14 + off, "적용 중", th.badgeBg, th.textPrimary, false);
            }
            Paint nmP = th.setupText(15f, isAct ? th.ochreInk : th.textPrimary, true, false, Paint.Align.LEFT);
            th.drawEllipsized(c, name, cl + 14f + off, cardB - 36f + off, cardW - 28f, nmP, false);
            Paint stP = th.setupRegular(12f, isAct ? th.ochreInk : th.textMuted, false, Paint.Align.LEFT);
            c.drawText(isAct ? "현재 사용 중" : "터치해 적용", cl + 14f + off, cardB - 14f + off, stP);
            hits.add(cl, cardT, cr, cardB, WallpadHitPool.KIND_THEME_PACK_SET, id, name, i, false, true, true);
        }

        Paint hintP = th.setupRegular(12f, th.textSecondary, false, Paint.Align.LEFT);
        c.drawText("스마트폰 웹 설정(:8090)에서 .wptheme 팩 추가 가능", l + 16f, b - 14f, hintP);
    }

    private void drawQrSetupModal(Canvas c, WallpadTheme th, WallpadStateModel st,
                                  WallpadHitPool hits, int pressedIdx) {
        int ml = 500, mt = 230, mr = 1420, mb = 850;
        th.drawBox(c, ml, mt, mr, mb, th.bgPanel, 4, 8);
        hits.add(ml, mt, mr, mb, WallpadHitPool.KIND_NONE, null, null, 0, false, false, false);

        th.drawComicTag(c, ml + 28, mt + 24, "스마트폰 웹 설정 (홈 Wi-Fi 전용)", th.bgOchre, th.ochreInk);
        th.drawComicButton(c, mr - 98, mt + 22, mr - 28, mt + 58, "닫기",
                th.bgPanel, th.textPrimary, 13f, pressedIdx == hits.count, true);
        hits.add(mr - 98, mt + 22, mr - 28, mt + 58, WallpadHitPool.KIND_CLOSE_QR_MODAL, null, null, 0, true, true, true);

        String webUrl = st.getSetupWebUrl();
        int qrSide = 296;
        int qrLeft = ml + 36;
        int qrTop = mt + 114;
        th.drawBox(c, qrLeft - 8, qrTop - 8, qrLeft + qrSide + 8, qrTop + qrSide + 8, WallpadTheme.WHITE, 3, 4);

        if (webUrl == null || webUrl.isEmpty()) {
            Paint eP = th.setupText(14f, 0xFF555555, true, false, Paint.Align.CENTER);
            c.drawText("Wi-Fi(wlan0) 연결 대기 중", qrLeft + qrSide * 0.5f, th.centerBaseline(qrTop + qrSide * 0.5f, eP), eP);
        } else {
            if (!webUrl.equals(cachedQrUrl) || cachedQrMatrix == null) {
                try {
                    cachedQrMatrix = QrCodeEncoder.encode(webUrl, QrCodeEncoder.EcLevel.M);
                    cachedQrUrl = webUrl;
                } catch (Exception ignored) {
                    cachedQrMatrix = null;
                    cachedQrUrl = "";
                }
            }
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
        }

        int tx = ml + 372;
        int tr = mr - 36;
        Paint lblP = th.setupText(15f, th.textSecondary, true, false, Paint.Align.LEFT);
        c.drawText("1. 스마트폰으로 QR 스캔 또는 주소 접속", tx, mt + 132f, lblP);
        th.drawBox(c, tx, mt + 148, tr, mt + 210, th.bgInset, 2, 0);
        Paint urlP = th.setupText(20f, th.accentSky, true, true, Paint.Align.LEFT);
        th.drawEllipsized(c, (webUrl == null || webUrl.isEmpty()) ? "Wi-Fi(wlan0) 연결 대기 중..." : webUrl,
                tx + 18f, th.centerBaseline(mt + 179f, urlP), (tr - tx) - 36f, urlP, false);

        c.drawText("2. 브라우저에 아래 접속 PIN 입력", tx, mt + 258f, lblP);
        th.drawBox(c, tx, mt + 274, tr, mt + 362, th.bgOchre, 3, 4);
        Paint pinP = th.setupText(36f, th.ochreInk, true, true, Paint.Align.CENTER);
        c.drawText("접속 PIN: " + st.getSetupPin(), (tx + tr) * 0.5f, th.centerBaseline(mt + 318f, pinP), pinP);

        Paint noteP = th.setupRegular(14f, th.textSecondary, false, Paint.Align.LEFT);
        c.drawText("QR 코드에는 PIN이 포함되지 않습니다.", tx, mt + 402f, noteP);
        c.drawText("사용 후 창을 닫아 주세요.", tx, mt + 428f, noteP);
        c.drawText("HA 조명·커튼·가전은 웹 설정의 ‘HA 기기 선택’ 탭에서 추가·편집합니다.", tx, mt + 458f, noteP);

        int btnT = mb - 88, btnB = mb - 34;
        th.drawComicButton(c, ml + 36, btnT, ml + 320, btnB, "PIN 즉시 재발급",
                th.bgCoral, th.textPrimary, 16f, pressedIdx == hits.count, false);
        hits.add(ml + 36, btnT, ml + 320, btnB, WallpadHitPool.KIND_PIN_REGEN, null, null, 0, false, true, false);
        th.drawComicButton(c, mr - 260, btnT, mr - 36, btnB, "닫기",
                th.bgOchre, th.ochreInk, 16f, pressedIdx == hits.count, false);
        hits.add(mr - 260, btnT, mr - 36, btnB, WallpadHitPool.KIND_CLOSE_QR_MODAL, null, null, 0, true, true, false);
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
            c.drawText(P_TITLES[i], pl + 12f, pt + 24f, lbP);
            Paint vP = th.setupText(18f, th.textPrimary, true, true, Paint.Align.LEFT);
            th.drawEllipsized(c, pVals[i], pl + 12f, pt + 52f, pw - 20f, vP, false);
        }

        JSONObject fc = st.resolveForecastsObj();
        JSONArray hourly = st.optArr(fc, "hourly");
        JSONArray daily = st.optArr(fc, "daily");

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
                if (dt.length() >= 16 && dt.charAt(10) == 'T' && dt.charAt(13) == ':'
                        && Character.isDigit(dt.charAt(11)) && Character.isDigit(dt.charAt(12))) {
                    hLbl = dt.substring(11, 13) + "시";
                }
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

        secP = th.setupText(14f, th.textPrimary, true, false, Paint.Align.LEFT);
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
                        forecastDate.parse(dtStr);
                        Calendar dc = forecastDate.getCalendar();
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
