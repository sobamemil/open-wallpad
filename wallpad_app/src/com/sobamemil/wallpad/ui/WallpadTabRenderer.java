package com.sobamemil.wallpad.ui;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Calendar;
import java.util.List;
import java.util.Locale;

/**
 * Universal Ligne Claire tab renderer driven purely by Commax PAM capabilities,
 * user DeviceCustomization, optional Home Assistant entities, and Open-Meteo fallback.
 */
public final class WallpadTabRenderer {
    private final ApplianceIcons applianceIcons = new ApplianceIcons();
    private static final String[] PAM_COMMANDS = {"open", "stop", "close"};
    private static final String[] COVER_COMMANDS = {"open_cover", "stop_cover", "close_cover"};
    private static final String[] LBLS = {"열기", "정지", "닫기"};
    private static final String[] SP_KEYS = {"low", "medium", "high", "auto"};
    private static final String[] SP_LABELS = {"약풍", "중풍", "강풍", "자동"};
    private static final String[] BAR_LABELS = {"실내 온도", "실내 습도", "이산화탄소 (CO₂)", "실내 미세먼지 (PM2.5/PM10)", "실외 미세먼지 (PM2.5/PM10)"};

    public static final int HERO_OUTER_L = 12;
    public static final int HERO_OUTER_T = 82;
    public static final int HERO_OUTER_R = 802;
    public static final int HERO_OUTER_B = 746;

    public static final int HERO_INNER_L = 15;
    public static final int HERO_INNER_T = 85;
    public static final int HERO_INNER_R = 799;
    public static final int HERO_INNER_B = 743;

    public static final int HOME_LIGHTS_L = 816;
    public static final int HOME_LIGHTS_T = 82;
    public static final int HOME_LIGHTS_R = 1920;
    public static final int HOME_LIGHTS_B = 818;

    private final Rect tmpSrc = new Rect();
    private final Rect tmpDst = new Rect();
    private final Calendar cal = Calendar.getInstance();

    private void drawCenterCropBitmap(Canvas c, Bitmap bmp, int l, int t, int r, int b, Paint p) {
        if (bmp == null || bmp.isRecycled()) return;
        int iw = Math.max(1, r - l), ih = Math.max(1, b - t);
        int bw = bmp.getWidth(), bh = bmp.getHeight();
        float dstR = iw / (float) ih, srcR = bw / (float) bh;
        if (srcR > dstR) {
            int cw = Math.max(1, Math.round(bh * dstR)), x0 = (bw - cw) / 2;
            tmpSrc.set(x0, 0, x0 + cw, bh);
        } else {
            int ch = Math.max(1, Math.round(bw / dstR)), y0 = (bh - ch) / 2;
            tmpSrc.set(0, y0, bw, y0 + ch);
        }
        tmpDst.set(l, t, r, b);
        c.drawBitmap(bmp, tmpSrc, tmpDst, p);
    }

    private void drawBakedPanelBg(Canvas c, NativeArtCache art, WallpadTheme th,
                                  int l, int t, int r, int b,
                                  int baseColor, String cardAsset, int variant, int borderPx, int shadowPx) {
        if (th.hideDefaultArt) {
            th.drawBox(c, l, t, r, b, baseColor, borderPx, shadowPx);
            return;
        }
        if (shadowPx > 0) th.drawLShadow(c, l, t, r, b, shadowPx);
        int il = l + borderPx, it = t + borderPx, ir = r - borderPx, ib = b - borderPx;
        int iw = Math.max(1, ir - il), ih = Math.max(1, ib - it);
        NativeArtCache.BakedCard baked = cardAsset != null ? art.getBakedCard(cardAsset, iw, ih, baseColor, th.isNight, variant) : null;
        if (baked != null && baked.bitmap != null && !baked.bitmap.isRecycled()) {
            if (baked.offsetX > 0) {
                th.fillPaint.setColor(baseColor);
                c.drawRect(il, it, il + baked.offsetX, ib, th.fillPaint);
            }
            tmpSrc.set(0, 0, baked.bitmap.getWidth(), baked.bitmap.getHeight());
            tmpDst.set(il + baked.offsetX, it, ir, ib);
            c.drawBitmap(baked.bitmap, tmpSrc, tmpDst, th.bmpPaint);
        } else {
            th.fillPaint.setColor(baseColor);
            c.drawRect(il, it, ir, ib, th.fillPaint);
        }
        if (borderPx > 0) {
            float half = borderPx * 0.5f;
            th.strokePaint.setColor(th.ink);
            th.strokePaint.setStrokeWidth(borderPx);
            c.drawRect(l + half, t + half, r - half, b - half, th.strokePaint);
        }
    }

    public void drawTopBar(Canvas c, WallpadTheme th, NativeIcons icons, WallpadStateModel st,
                           WallpadHitPool hits, int pressedIdx) {
        th.drawPaperBg(c, 0, 0, 1920, 82);
        cal.setTimeInMillis(System.currentTimeMillis());
        int hr = cal.get(Calendar.HOUR_OF_DAY);
        int mn = cal.get(Calendar.MINUTE);
        String hhmm = (hr < 10 ? "0" : "") + hr + ":" + (mn < 10 ? "0" : "") + mn;
        String dateStr = (cal.get(Calendar.MONTH) + 1) + "월 " + cal.get(Calendar.DAY_OF_MONTH)
                + "일 " + WallpadStateModel.WEEKDAYS_KO[cal.get(Calendar.DAY_OF_WEEK) - 1] + "요일";

        int brandL = 12, brandT = 16, brandR = 120, brandB = 66;
        boolean bPressed = pressedIdx == hits.count;
        int bOff = bPressed ? 3 : 0;
        th.drawBox(c, brandL + bOff, brandT + bOff, brandR + bOff, brandB + bOff, th.bgOchre, 3, bPressed ? 0 : 3);
        th.fillPaint.setColor(st.isPersonHome() ? th.accentEmerald : WallpadTheme.CONN_WARN);
        c.drawCircle(brandL + 23 + bOff, 41 + bOff, 5f, th.fillPaint);
        th.strokePaint.setColor(th.ink);
        th.strokePaint.setStrokeWidth(2f);
        c.drawCircle(brandL + 23 + bOff, 41 + bOff, 5f, th.strokePaint);
        Paint bp = th.setupText(16f, th.ochreInk, false, false, Paint.Align.LEFT);
        c.drawText("우리집", brandL + 36f + bOff, th.centerBaseline(41f + bOff, bp), bp);
        hits.add(brandL, brandT, brandR, brandB, WallpadHitPool.KIND_BRAND, "home", null, 0, true, true, false);

        Paint cp = th.setupText(32f, th.textPrimary, true, true, Paint.Align.LEFT);
        c.drawText(hhmm, 134f, th.centerBaseline(41f, cp), cp);
        float clockW = cp.measureText(hhmm);
        Paint dp = th.setupText(15f, th.textSecondary, false, false, Paint.Align.LEFT);
        c.drawText(dateStr, 144f + clockW, th.centerBaseline(43f, dp), dp);

        // Dynamic centered visible tabs
        List<String> visTabs = st.getVisibleTabs();
        int nTabs = visTabs.size();
        int tabW = 134, gap = 10;
        int totalNavW = nTabs * tabW + Math.max(0, nTabs - 1) * gap;
        int navX = Math.max(430, (1920 - totalNavW) / 2 - 40);
        List<WallpadStateModel.LightItem> lights = st.buildAllLightItems();
        boolean anyLightOn = false;
        for (int i = 0; i < lights.size(); i++) if (lights.get(i).on) { anyLightOn = true; break; }
        WallpadStateModel.DoorAlertInfo doors = st.getDoorAlertInfo();

        for (int i = 0; i < nTabs; i++) {
            String tabKey = visTabs.get(i);
            boolean active = tabKey.equals(st.activeTab);
            int tl = navX + i * (tabW + gap), tr = tl + tabW;
            boolean tPr = pressedIdx == hits.count;
            int tOff = tPr ? 3 : 0;
            th.drawBox(c, tl + tOff, 16 + tOff, tr + tOff, 66 + tOff,
                    active ? th.bgOchre : th.bgPanelAlt, 3, tPr ? 0 : 3);
            int dotColor = 0;
            if ("lights".equals(tabKey) && anyLightOn) dotColor = WallpadTheme.NAV_AMBER_DOT;
            else if ("entry".equals(tabKey) && (doors.anySecurity || doors.anyHaDoorOpen)) dotColor = WallpadTheme.NAV_CORAL_DOT;
            String lbl = WallpadStateModel.tabLabelFor(tabKey);
            Paint tp = th.setupText(16f, active ? th.ochreInk : th.textSecondary, false, false, Paint.Align.CENTER);
            float txtX = (tl + tr) * 0.5f + (dotColor != 0 ? -6f : 0f) + tOff;
            c.drawText(lbl, txtX, th.centerBaseline(41f + tOff, tp), tp);
            if (dotColor != 0) {
                float dx = txtX + tp.measureText(lbl) * 0.5f + 10f;
                th.fillPaint.setColor(dotColor);
                c.drawCircle(dx, 41f + tOff, 4f, th.fillPaint);
                th.strokePaint.setColor(th.ink);
                th.strokePaint.setStrokeWidth(2f);
                c.drawCircle(dx, 41f + tOff, 4f, th.strokePaint);
            }
            hits.add(tl, 16, tr, 66, WallpadHitPool.KIND_TAB, tabKey, null, 0, true, true, false);
        }

        // Right chips
        int rx = 1908;
        int sbL = rx - 122;
        boolean sbPr = pressedIdx == hits.count;
        int sbOff = sbPr ? 3 : 0;
        th.drawBox(c, sbL + sbOff, 16 + sbOff, rx + sbOff, 66 + sbOff, th.bgPanelAlt, 3, sbPr ? 0 : 3);
        icons.drawMoon(c, sbL + 24f + sbOff, 41f + sbOff, 17f, th);
        Paint rp = th.setupText(14f, th.textPrimary, false, false, Paint.Align.LEFT);
        c.drawText("시계 대기", sbL + 39f + sbOff, th.centerBaseline(41f + sbOff, rp), rp);
        hits.add(sbL, 16, rx, 66, WallpadHitPool.KIND_ENTER_STANDBY, null, null, 0, true, true, false);
        rx = sbL - 10;

        String themeTxt = "day".equals(st.themeMode) ? "주간" : ("night".equals(st.themeMode) ? "야간" : ("night".equals(st.effTheme) ? "자동·밤" : "자동·낮"));
        int thL = rx - 108;
        boolean thPr = pressedIdx == hits.count;
        int thOff = thPr ? 3 : 0;
        th.drawBox(c, thL + thOff, 16 + thOff, rx + thOff, 66 + thOff, th.bgSky, 3, thPr ? 0 : 3);
        if ("day".equals(st.themeMode)) icons.drawSun(c, thL + 24f + thOff, 41f + thOff, 17f, th);
        else if ("night".equals(st.themeMode)) icons.drawMoon(c, thL + 24f + thOff, 41f + thOff, 17f, th);
        else icons.drawAutoTheme(c, thL + 24f + thOff, 41f + thOff, 17f, th);
        c.drawText(themeTxt, thL + 39f + thOff, th.centerBaseline(41f + thOff, rp), rp);
        hits.add(thL, 16, rx, 66, WallpadHitPool.KIND_THEME_TOGGLE, null, null, 0, true, true, false);
        rx = thL - 10;

        JSONObject conn = st.connObj();
        boolean isNativeWallpad = st.hasNativeVendorHome();
        boolean allOk = conn != null && (isNativeWallpad
                ? (conn.optBoolean("pam", false) && (st.isStandaloneMode() || st.isHaOnline()))
                : (st.isStandaloneMode() ? conn.optBoolean("weatherOnline", false) : st.isHaOnline()));
        int stL = rx - 94;
        boolean stPr = pressedIdx == hits.count;
        int stOff = stPr ? 3 : 0;
        th.drawBox(c, stL + stOff, 16 + stOff, rx + stOff, 66 + stOff, th.bgPanel, 3, stOff == 0 ? 3 : 0);
        th.fillPaint.setColor(allOk ? WallpadTheme.CONN_GREEN : WallpadTheme.CONN_WARN);
        c.drawCircle(stL + 24f + stOff, 41f + stOff, 5f, th.fillPaint);
        th.strokePaint.setColor(th.ink);
        th.strokePaint.setStrokeWidth(2f);
        c.drawCircle(stL + 24f + stOff, 41f + stOff, 5f, th.strokePaint);
        c.drawText("설정", stL + 38f + stOff, th.centerBaseline(41f + stOff, rp), rp);
        hits.add(stL, 16, rx, 66, WallpadHitPool.KIND_OPEN_SETTINGS, null, null, 0, true, true, false);
        rx = stL - 10;

        if (st.isUpdateAvailable()) {
            int upL = rx - 98;
            boolean upPr = pressedIdx == hits.count;
            int upOff = upPr ? 3 : 0;
            th.drawBox(c, upL + upOff, 16 + upOff, rx + upOff, 66 + upOff, th.bgCoral, 3, upPr ? 0 : 3);
            Paint upP = th.setupText(13f, th.textPrimary, true, false, Paint.Align.CENTER);
            c.drawText("업데이트", (upL + rx) * 0.5f + upOff, th.centerBaseline(41f + upOff, upP), upP);
            hits.add(upL, 16, rx, 66, WallpadHitPool.KIND_OPEN_SETTINGS, null, null, 0, true, true, false);
        }
    }

    public void drawHomeTab(Canvas c, WallpadTheme th, NativeArtCache art, NativeIcons icons,
                            WallpadStateModel st, WallpadHitPool hits, int pressedIdx) {
        drawHomeTab(c, th, art, icons, st, hits, pressedIdx, null);
    }

    public void drawHomeTab(Canvas c, WallpadTheme th, NativeArtCache art, NativeIcons icons,
                            WallpadStateModel st, WallpadHitPool hits, int pressedIdx, Bitmap customHeroBmp) {
        th.drawPaperBg(c, 0, 82, HOME_LIGHTS_L, HERO_INNER_T);
        th.drawPaperBg(c, 0, HERO_INNER_T, HERO_INNER_L, 1080);
        th.drawPaperBg(c, HERO_INNER_R, HERO_INNER_T, HOME_LIGHTS_L, 1080);
        th.drawPaperBg(c, HERO_INNER_L, HERO_INNER_B, HERO_INNER_R, 1080);
        th.drawPaperBg(c, HOME_LIGHTS_L, HOME_LIGHTS_B, 1920, 1080);

        if (customHeroBmp != null && !customHeroBmp.isRecycled()) {
            drawCenterCropBitmap(c, customHeroBmp, HERO_INNER_L, HERO_INNER_T, HERO_INNER_R, HERO_INNER_B, th.bmpPaint);
        }

        th.fillPaint.setColor(th.shadowInk);
        c.drawRect(HERO_OUTER_R, HERO_OUTER_T + 4, HERO_OUTER_R + 4, HERO_OUTER_B + 4, th.fillPaint);
        c.drawRect(HERO_OUTER_L + 4, HERO_OUTER_B, HERO_OUTER_R + 4, HERO_OUTER_B + 4, th.fillPaint);
        th.strokePaint.setColor(th.ink);
        th.strokePaint.setStrokeWidth(3f);
        c.drawRect(HERO_OUTER_L + 1.5f, HERO_OUTER_T + 1.5f, HERO_OUTER_R - 1.5f, HERO_OUTER_B - 1.5f, th.strokePaint);
        hits.add(HERO_OUTER_L, HERO_OUTER_T, HERO_OUTER_R, HERO_OUTER_B, WallpadHitPool.KIND_ENTER_STANDBY, null, null, 0, false, false, false);

        WallpadStateModel.WeatherSummary w = st.getWeatherSummary();
        WallpadStateModel.WeatherFx fx = st.resolveWeatherFx(st.effTheme);
        WallpadStateModel.DoorAlertInfo doors = st.getDoorAlertInfo();
        JSONObject pam = st.pamObj();
        JSONObject air = st.optObj(pam, "airQuality");
        JSONObject gas = st.optObj(pam, "gas");
        boolean hasAir = st.hasAirQuality();
        boolean hasGas = st.hasGasValve();
        boolean gasLocked = !hasGas || gas.optBoolean("locked", true);
        boolean hasFan = st.hasFan();
        boolean fanOn = hasFan && st.getOverrideBool("fan_sw", st.optObj(pam, "fan") != null && st.optObj(pam, "fan").optBoolean("on", false));
        JSONObject ev = st.elevObj();
        JSONArray visitors = st.optArr(st.entryObj(), "visitors");
        int visitCnt = visitors != null ? visitors.length() : 0;

        String cornerTxt = (!w.cond.isEmpty() ? w.cond : "발코니") + " · 구름 " + fx.cloudPct + "% · " + fx.bearingKo + " " + WallpadStateModel.formatNum(fx.windMs) + "m/s";
        Paint cpP = th.setupText(14f, th.ochreInk, false, true, Paint.Align.LEFT);
        th.drawBox(c, 31, 101, 31 + Math.round(cpP.measureText(cornerTxt)) + 26, 134, th.bgOchre, 2, 2);
        c.drawText(cornerTxt, 44f, th.centerBaseline(117.5f, cpP), cpP);

        if (st.hasSecuritySensors()) {
            boolean secWarn = doors.anySecurity || doors.anyHaDoorOpen;
            th.drawComicBadgeRight(c, 783, 101, secWarn ? (doors.firstOpenDoorName + " 감지") : "방범 이상없음",
                    secWarn ? th.bgCoral : th.badgeBg, secWarn ? th.accentCoral : th.accentEmerald, false);
        }

        cal.setTimeInMillis(System.currentTimeMillis());
        int hr = cal.get(Calendar.HOUR_OF_DAY), mn = cal.get(Calendar.MINUTE);
        String hhmm = (hr < 10 ? "0" : "") + hr + ":" + (mn < 10 ? "0" : "") + mn;
        th.drawOutlinedClock(c, hhmm, 40f, 272f, 124f, Paint.Align.LEFT, 14f, 6f, 6f);

        String dateBrief = (cal.get(Calendar.MONTH) + 1) + "월 " + cal.get(Calendar.DAY_OF_MONTH) + "일";
        String pillTxt = dateBrief + " · " + w.label + " · 예보 ›";
        Paint wpP = th.setupText(16f, th.textPrimary, false, true, Paint.Align.LEFT);
        int pL = 31, pT = 304, pR = Math.min(765, pL + Math.round(wpP.measureText(pillTxt)) + 32), pB = 342;
        boolean wpPr = pressedIdx == hits.count;
        int wOff = wpPr ? 3 : 0;
        th.drawPill(c, pL + wOff, pT + wOff, pR + wOff, pB + wOff, th.badgeBg, 3, wpPr ? 0 : 3);
        th.drawEllipsized(c, pillTxt, pL + 16f + wOff, th.centerBaseline((pT + pB) * 0.5f + wOff, wpP), (pR - pL) - 24f, wpP, false);
        hits.add(pL, pT, pR, pB, WallpadHitPool.KIND_NAMED_ACT, "open-weather", null, 0, true, true, false);

        String captionLeft;
        if (hasAir) {
            String airTemp = (air != null && air.has("temp")) ? WallpadStateModel.formatNum(air.optDouble("temp", 0)) : "--";
            int co2Val = air != null ? air.optInt("co2", 0) : 0;
            captionLeft = co2Val > 0
                    ? ("실내 " + airTemp + "° · CO₂ " + co2Val)
                    : ("실내 " + airTemp + "° · 습도 " + (air != null ? air.optInt("humidity", 0) : 0) + "%");
        } else {
            JSONObject wa = st.optObj(st.resolveWeatherEntityObj(), "attributes");
            String humStr = (wa != null && wa.has("humidity")) ? (Math.round(wa.optDouble("humidity", 0)) + "%") : "";
            String pmStr = !w.pm25.isEmpty() ? ("PM2.5 " + w.pm25) : "";
            captionLeft = w.label + (!humStr.isEmpty() ? (" · 습도 " + humStr) : "") + (!pmStr.isEmpty() ? (" · " + pmStr) : "");
        }
        String capWarn = doors.anyHaDoorOpen ? (doors.firstOpenDoorName + " 열림")
                : ((hasAir && air != null && air.optInt("co2", 0) >= 1200) && hasFan && !fanOn ? "환기 필요"
                : (hasGas && !gasLocked ? "가스밸브 열림" : ""));
        th.drawBox(c, 31, 682, 783, 729, th.heroCaptionBg, 2, 3);
        Paint capLeftP = th.setupText(15f, th.textPrimary, false, true, Paint.Align.LEFT);
        th.drawEllipsized(c, captionLeft, 47f, th.centerBaseline(705.5f, capLeftP), capWarn.isEmpty() ? 720f : 560f, capLeftP, false);
        if (!capWarn.isEmpty()) c.drawText(capWarn, 767f, th.centerBaseline(705.5f, th.setupText(15f, th.accentCoral, false, false, Paint.Align.RIGHT)), th.setupText(15f, th.accentCoral, false, false, Paint.Align.RIGHT));

        int llY = 762, llB = 1068;
        JSONObject cc = st.customObj();
        boolean showGas = (cc == null || cc.optBoolean("showGasCard", true)) && hasGas;
        boolean showEntryCard = (cc == null || cc.optBoolean("showEntrySection", true)) && st.hasNativeVendorHome();
        List<String> leftCards = st.resolveHomeBottomLeftCards();
        int lcCount = leftCards.size();
        int lGap = 16;
        int lW = (790 - lGap * Math.max(0, lcCount - 1)) / Math.max(1, lcCount);
        for (int i = 0; i < lcCount; i++) {
            String cardType = leftCards.get(i);
            int cl = 12 + i * (lW + lGap);
            int cr = (i == lcCount - 1) ? 802 : (cl + lW);
            if ("elevator".equals(cardType)) {
                drawBakedPanelBg(c, art, th, cl, llY, cr, llB, th.bgPanel, "card_elevator.webp", NativeArtCache.VARIANT_DEFAULT, 3, 4);
                th.drawComicTag(c, cl + 20, llY + 18, "엘리베이터", th.bgSky, th.textPrimary);
                String evDir = ev != null ? ev.optString("direction", "대기") : "대기";
                th.drawComicBadgeRight(c, cr - 20, llY + 18, evDir, th.badgeBg, th.textPrimary, true);
                c.drawText(ev != null ? ev.optString("floorLabel", "--") : "--", cl + 20f, llY + 188f, th.setupText(62f, th.textPrimary, true, true, Paint.Align.LEFT));
                c.drawText(ev != null ? ev.optString("stateLabel", "정지") : "정지", cl + 20f, llY + 214f, th.setupText(13f, th.textSecondary, false, false, Paint.Align.LEFT));
                int mid = (cl + 20 + cr - 20) / 2;
                th.drawComicButton(c, cl + 20, llB - 62, mid - 5, llB - 18, "내려가기 호출", th.bgOchre, th.ochreInk, 14f, pressedIdx == hits.count, false);
                hits.add(cl + 20, llB - 62, mid - 5, llB - 18, WallpadHitPool.KIND_NAMED_ACT, "ev-down", null, 0, false, true, false);
                th.drawComicButton(c, mid + 5, llB - 62, cr - 20, llB - 18, "올라가기 호출", th.bgPanel, th.textPrimary, 14f, pressedIdx == hits.count, false);
                hits.add(mid + 5, llB - 62, cr - 20, llB - 18, WallpadHitPool.KIND_NAMED_ACT, "ev-up", null, 0, false, true, false);
            } else if ("safety_entry".equals(cardType)) {
                drawBakedPanelBg(c, art, th, cl, llY, cr, llB, th.bgPanel, "card_gas_door.webp", NativeArtCache.VARIANT_DEFAULT, 3, 4);
                String gTag = (showEntryCard && showGas) ? "현관 · 가스 안전" : (showGas ? "가스 안전" : "현관 출입");
                th.drawComicTag(c, cl + 20, llY + 18, gTag, showGas ? th.bgCoral : th.bgSky, th.textPrimary);
                if (showEntryCard) th.drawComicBadgeRight(c, cr - 20, llY + 18, "방문 " + visitCnt + "건", th.badgeBg, th.textPrimary, true);
                if (showGas) {
                    c.drawText(gasLocked ? "가스밸브 잠김" : "가스밸브 열림", cl + 20f, llY + 158f, th.setupText(19f, th.textPrimary, true, false, Paint.Align.LEFT));
                    if (!gasLocked) {
                        th.drawComicButton(c, cr - 90, llY + 132, cr - 20, llY + 168, "잠금", th.bgCoral, th.accentCoral, 13f, pressedIdx == hits.count, true);
                        hits.add(cr - 90, llY + 132, cr - 20, llY + 168, WallpadHitPool.KIND_NAMED_ACT, "gas-close", null, 0, false, true, true);
                    } else { icons.drawShield(c, cr - 36f, llY + 152f, 26f, th); }
                } else if (showEntryCard) {
                    JSONObject entry = st.entryObj();
                    String lastLog = entry != null ? entry.optString("lastEntryLog", "출입 대기 중") : "출입 대기 중";
                    th.drawEllipsized(c, lastLog, cl + 20f, llY + 162f, (cr - cl) - 40f,
                            th.setupText(16f, th.textPrimary, true, false, Paint.Align.LEFT), false);
                }
                if (showEntryCard) {
                    th.drawComicButton(c, cl + 20, llB - 62, cr - 20, llB - 18, "우리집 현관 열기", th.bgPanel, th.textPrimary, 14f, pressedIdx == hits.count, false);
                    hits.add(cl + 20, llB - 62, cr - 20, llB - 18, WallpadHitPool.KIND_NAMED_ACT, "open-front", null, 0, false, true, false);
                }
            } else if ("climate_summary".equals(cardType)) {
                drawHomeClimateSummaryCard(c, th, art, st, hits, pressedIdx, cl, llY, cr, llB);
            } else {
                drawHomeForecastCard(c, th, icons, st, hits, pressedIdx, cl, llY, cr, llB);
            }
        }

        drawHomeBottomTrio(c, th, art, icons, st, hits, pressedIdx, pam, air, fanOn, leftCards);
    }

    private void drawHomeForecastCard(Canvas c, WallpadTheme th, NativeIcons icons, WallpadStateModel st,
                                      WallpadHitPool hits, int pressedIdx, int l, int t, int r, int b) {
        th.drawBox(c, l, t, r, b, th.bgPanel, 3, 4);
        th.drawComicTag(c, l + 20, t + 18, "시간별 날씨 예보", th.bgSky, th.textPrimary);
        th.drawComicButton(c, r - 118, t + 16, r - 20, t + 50, "주간 예보 ›", th.bgOchre, th.ochreInk, 13f, pressedIdx == hits.count, true);
        hits.add(r - 118, t + 16, r - 20, t + 50, WallpadHitPool.KIND_NAMED_ACT, "open-weather", null, 0, true, true, true);
        JSONArray hourly = st.optArr(st.resolveForecastsObj(), "hourly");
        int count = hourly != null ? Math.min(4, hourly.length()) : 0;
        if (count == 0) {
            Paint eP = th.setupText(15f, th.textSecondary, false, false, Paint.Align.CENTER);
            c.drawText("실시간 날씨 예보를 불러오는 중입니다.", (l + r) * 0.5f, th.centerBaseline((t + b) * 0.5f + 16f, eP), eP);
            return;
        }
        int gap = 10;
        int cw = (r - l - 40 - gap * (count - 1)) / count;
        int ct = t + 66, cb = b - 18;
        for (int i = 0; i < count; i++) {
            JSONObject item = hourly.optJSONObject(i);
            if (item == null) continue;
            int cl = l + 20 + i * (cw + gap);
            th.drawBox(c, cl, ct, cl + cw, cb, th.bgPanelAlt, 2, 0);
            String dt = item.optString("datetime", "");
            String hLbl = "+" + (i * 3) + "h";
            if (dt.length() >= 16 && dt.charAt(10) == 'T') hLbl = dt.substring(11, 13) + "시";
            String cond = item.optString("condition", "");
            String temp = item.has("temperature") ? WallpadStateModel.formatNum(item.optDouble("temperature", 0)) : "--";
            float cx = cl + cw * 0.5f;
            c.drawText(hLbl, cx, ct + 30f, th.setupText(14f, th.textPrimary, true, true, Paint.Align.CENTER));
            icons.drawWeatherCond(c, WallpadStateModel.conditionIconKey(cond), cx, (ct + cb) * 0.5f - 8f, 34f, th);
            c.drawText(temp + "°", cx, cb - 46f, th.setupText(22f, th.textPrimary, true, true, Paint.Align.CENTER));
            c.drawText(WallpadStateModel.conditionKo(cond), cx, cb - 18f, th.setupText(13f, th.textSecondary, false, false, Paint.Align.CENTER));
        }
    }

    private void drawHomeClimateSummaryCard(Canvas c, WallpadTheme th, NativeArtCache art, WallpadStateModel st,
                                            WallpadHitPool hits, int pressedIdx, int l, int t, int r, int b) {
        drawBakedPanelBg(c, art, th, l, t, r, b, th.bgPanel, "card_heating.webp", NativeArtCache.VARIANT_DEFAULT, 3, 4);
        List<WallpadStateModel.HeaterItem> heaters = st.buildHeaters();
        List<WallpadStateModel.AirconItem> aircons = st.buildAircons();
        List<WallpadStateModel.HaClimateItem> haCli = st.buildHaClimates();
        int active = 0;
        for (int i = 0; i < heaters.size(); i++) if (heaters.get(i).heating) active++;
        for (int i = 0; i < aircons.size(); i++) if (aircons.get(i).on) active++;
        for (int i = 0; i < haCli.size(); i++) if (haCli.get(i).on) active++;
        int total = heaters.size() + aircons.size() + haCli.size();
        th.drawComicTag(c, l + 18, t + 16, "냉난방 현황", active > 0 ? th.bgCoral : th.bgSky, th.textPrimary);
        th.drawComicBadgeRight(c, r - 18, t + 16, active + " / " + total + " 가동", th.badgeBg, th.textPrimary, true);
        String mainTxt = active > 0 ? (active + "개 구역 가동 중") : "전체 대기 중";
        String subTxt = "";
        if (!heaters.isEmpty()) {
            WallpadStateModel.HeaterItem h = heaters.get(0);
            mainTxt = h.name + " " + WallpadStateModel.formatNum(h.currentTemp) + "°";
            subTxt = "설정 " + h.targetTemp + "° · " + (h.heating ? "난방 중" : "꺼짐");
        } else if (!aircons.isEmpty()) {
            WallpadStateModel.AirconItem a = aircons.get(0);
            mainTxt = a.name + " " + WallpadStateModel.formatNum(a.currentTemp) + "°";
            subTxt = "설정 " + a.targetTemp + "° · " + (a.on ? "가동 중" : "꺼짐");
        } else if (!haCli.isEmpty()) {
            WallpadStateModel.HaClimateItem hc = haCli.get(0);
            mainTxt = hc.name + " " + hc.targetTemp + "°";
            subTxt = hc.on ? "가동 중" : "대기 중";
        }
        th.drawEllipsized(c, mainTxt, l + 18f, t + 128f, (r - l) - 36f, th.setupText(28f, th.textPrimary, true, true, Paint.Align.LEFT), false);
        if (!subTxt.isEmpty()) c.drawText(subTxt, l + 18f, t + 154f, th.setupText(13f, th.textSecondary, false, true, Paint.Align.LEFT));
        if (st.getVisibleTabs().contains("climate")) {
            th.drawComicButton(c, l + 18, b - 54, r - 18, b - 18, "냉난방 제어 열기", th.bgOchre, th.ochreInk, 13f, pressedIdx == hits.count, true);
            hits.add(l + 18, b - 54, r - 18, b - 18, WallpadHitPool.KIND_NAMED_ACT, "goto-climate", null, 0, true, true, true);
        }
    }

    private void drawHomeBottomTrio(Canvas c, WallpadTheme th, NativeArtCache art, NativeIcons icons, WallpadStateModel st,
                                    WallpadHitPool hits, int pressedIdx, JSONObject pam, JSONObject air, boolean fanOn,
                                    List<String> bottomLeftCards) {
        int btY = 822, btB = 1068;
        List<String> cards = st.resolveHomeBottomRightCards(bottomLeftCards);
        List<WallpadStateModel.CoverItem> covers = st.buildCovers();
        List<WallpadStateModel.HaApplianceItem> apps = st.buildHaAppliances();
        st.regAppliances.clear();
        st.regAppliances.addAll(apps);

        int count = Math.max(1, cards.size());
        int gap = 14;
        int totalW = 1908 - 820;
        int cardW = (totalW - gap * (count - 1)) / count;

        for (int i = 0; i < count; i++) {
            String type = cards.get(i);
            int cl = 820 + i * (cardW + gap);
            int cr = (i == count - 1) ? 1908 : (cl + cardW);
            int innerW = (cr - cl) - 36;

            if ("indoor_air".equals(type)) {
                drawBakedPanelBg(c, art, th, cl, btY, cr, btB, th.bgSage, "card_indoor_air.webp", NativeArtCache.VARIANT_SAGE, 3, 4);
                boolean hasFan = st.hasFan();
                boolean hasCleaner = st.hasAirCleaner();
                th.drawComicTag(c, cl + 18, btY + 16, (hasFan || hasCleaner) ? "실내 환경 · 환기" : "실내 환경", th.bgPanel, th.textPrimary);
                String airTemp = (air != null && air.has("temp")) ? WallpadStateModel.formatNum(air.optDouble("temp", 0)) : "--";
                String airHum = (air != null && air.has("humidity")) ? String.valueOf(air.optInt("humidity", 0)) : "--";
                int co2Val = air != null ? air.optInt("co2", 0) : 0;
                int pm25Val = air != null ? air.optInt("pm25", 0) : 0;
                c.drawText(airTemp + "° · " + airHum + "%", cl + 18f, btY + 128f, th.setupText(34f, th.textPrimary, true, true, Paint.Align.LEFT));
                if (co2Val > 0 || pm25Val > 0) {
                    String sub = (co2Val > 0 ? ("CO₂ " + co2Val) : "") + (co2Val > 0 && pm25Val > 0 ? " · " : "") + (pm25Val > 0 ? ("PM2.5 " + pm25Val) : "");
                    c.drawText(sub, cl + 18f, btY + 150f, th.setupText(13f, th.textSecondary, false, true, Paint.Align.LEFT));
                }
                if (hasFan) {
                    th.drawComicButton(c, cl + 18, btB - 54, cr - 18, btB - 18, fanOn ? "환기 가동 중 · 끄기" : "전열교환기 환기 켜기",
                            fanOn ? th.bgSage : th.bgOchre, fanOn ? th.textPrimary : th.ochreInk, 13f, pressedIdx == hits.count, true);
                    hits.add(cl + 18, btB - 54, cr - 18, btB - 18, WallpadHitPool.KIND_NAMED_ACT, "toggle-fan", null, 0, false, true, true);
                } else if (hasCleaner) {
                    JSONObject cleaner = st.optObj(pam, "airCleaner");
                    boolean clOn = st.getOverrideBool("cleaner_sw", cleaner != null && cleaner.optBoolean("on", false));
                    th.drawComicButton(c, cl + 18, btB - 54, cr - 18, btB - 18, clOn ? "공기청정기 가동 중 · 끄기" : "공기청정기 켜기",
                            clOn ? th.bgSage : th.bgOchre, clOn ? th.textPrimary : th.ochreInk, 13f, pressedIdx == hits.count, true);
                    hits.add(cl + 18, btB - 54, cr - 18, btB - 18, WallpadHitPool.KIND_NAMED_ACT, "toggle-pam-cleaner", null, 0, false, true, true);
                }
            } else if ("curtain".equals(type) && !covers.isEmpty()) {
                drawBakedPanelBg(c, art, th, cl, btY, cr, btB, th.bgPanel, "card_curtain.webp", NativeArtCache.VARIANT_DEFAULT, 3, 4);
                WallpadStateModel.CoverItem cv = covers.get(0);
                th.drawComicTag(c, cl + 18, btY + 16, "커튼 · 블라인드", th.bgOchre, th.ochreInk);
                th.drawEllipsized(c, cv.name + " (" + WallpadStateModel.localizeHaState(cv.state) + " · " + cv.position + "%)",
                        cl + 18f, btY + 124f, innerW, th.setupText(17f, th.textPrimary, true, true, Paint.Align.LEFT), false);
                int mid = (cl + 18 + cr - 18) / 2;
                if ("pam".equals(cv.type)) {
                    th.drawComicButton(c, cl + 18, btB - 54, mid - 5, btB - 18, "열기", th.bgOchre, th.ochreInk, 13f, pressedIdx == hits.count, true);
                    hits.add(cl + 18, btB - 54, mid - 5, btB - 18, WallpadHitPool.KIND_CURTAIN_CMD, cv.rootUuid, cv.controlSubUuid + "|open", 0, false, true, true);
                    th.drawComicButton(c, mid + 5, btB - 54, cr - 18, btB - 18, "닫기", th.bgPanel, th.textPrimary, 13f, pressedIdx == hits.count, true);
                    hits.add(mid + 5, btB - 54, cr - 18, btB - 18, WallpadHitPool.KIND_CURTAIN_CMD, cv.rootUuid, cv.controlSubUuid + "|close", 0, false, true, true);
                } else {
                    th.drawComicButton(c, cl + 18, btB - 54, mid - 5, btB - 18, "열기", th.bgOchre, th.ochreInk, 13f, pressedIdx == hits.count, true);
                    hits.add(cl + 18, btB - 54, mid - 5, btB - 18, WallpadHitPool.KIND_COVER, cv.entityId, "open_cover", 0, false, true, true);
                    th.drawComicButton(c, mid + 5, btB - 54, cr - 18, btB - 18, "닫기", th.bgPanel, th.textPrimary, 13f, pressedIdx == hits.count, true);
                    hits.add(mid + 5, btB - 54, cr - 18, btB - 18, WallpadHitPool.KIND_COVER, cv.entityId, "close_cover", 0, false, true, true);
                }
            } else if ("appliance".equals(type) && !apps.isEmpty()) {
                WallpadStateModel.HaApplianceItem ap = apps.get(0);
                drawBakedPanelBg(c, art, th, cl, btY, cr, btB, th.bgPanel, resolveApplianceCardAsset(ap),
                        ap.active ? NativeArtCache.VARIANT_RUNNING : NativeArtCache.VARIANT_DEFAULT, 3, 4);
                th.drawComicTag(c, cl + 18, btY + 16, ap.name, th.bgOchre, th.ochreInk);
                String appTxt = ap.name + " · " + ap.displayState;
                th.drawEllipsized(c, appTxt, cl + 18f, btY + 128f, innerW, th.setupText(15f, th.textPrimary, true, false, Paint.Align.LEFT), false);
                if (ap.controllable) {
                    String btnTxt = "vacuum".equals(ap.domain) ? (ap.active ? "복귀" : "청소 시작") : ("전원 " + (ap.active ? "끄기" : "켜기"));
                    th.drawComicButton(c, cl + 18, btB - 54, cr - 18, btB - 18, btnTxt,
                            ap.active ? th.bgSky : th.bgPanel, th.textPrimary, 13f, pressedIdx == hits.count, true);
                    hits.add(cl + 18, btB - 54, cr - 18, btB - 18, WallpadHitPool.KIND_HA_APPLIANCE_TOGGLE,
                            ap.entityId, ap.domain, 0, false, true, true);
                } else if (st.getVisibleTabs().contains("energy")) {
                    th.drawComicButton(c, cl + 18, btB - 54, cr - 18, btB - 18, "가전 상태 보기", th.bgPanel, th.textPrimary, 13f, pressedIdx == hits.count, true);
                    hits.add(cl + 18, btB - 54, cr - 18, btB - 18, WallpadHitPool.KIND_NAMED_ACT, "goto-energy", null, 0, true, true, true);
                }
            } else if ("power_modes".equals(type)) {
                drawBakedPanelBg(c, art, th, cl, btY, cr, btB, th.bgPanelAlt, "card_power_house.webp", NativeArtCache.VARIANT_DEFAULT, 3, 4);
                boolean hasPower = st.hasPowerSensor();
                boolean hasOutlets = !st.buildOutlets().isEmpty();
                boolean hasAway = st.hasAwayMode();
                boolean hasSleepTarget = !st.buildAllLightItems().isEmpty() || !covers.isEmpty();
                th.drawComicTag(c, cl + 18, btY + 16, hasPower ? "집 전체 전력" : "홈 모드", th.bgPanel, th.textPrimary);
                if (st.getVisibleTabs().contains("energy")) {
                    th.drawComicButton(c, cr - 102, btY + 14, cr - 18, btY + 50, "가전 보기", th.bgPanel, th.textPrimary, 13f, pressedIdx == hits.count, true);
                    hits.add(cr - 102, btY + 14, cr - 18, btY + 50, WallpadHitPool.KIND_NAMED_ACT, "goto-energy", null, 0, true, true, true);
                }
                if (hasPower) {
                    long wholeW = Math.round(st.getWholePowerW());
                    c.drawText(wholeW + " W", cl + 18f, btY + 128f, th.setupText(34f, th.textPrimary, true, true, Paint.Align.LEFT));
                    if (hasOutlets) {
                        long pamW = Math.round(pam != null ? pam.optDouble("totalPowerW", 0.0) : 0.0);
                        int outOn = pam != null ? pam.optInt("outletsOn", 0) : 0;
                        c.drawText("대기 콘센트 " + pamW + " W (" + outOn + "개)", cl + 18f, btY + 150f, th.setupText(13f, th.textSecondary, false, true, Paint.Align.LEFT));
                    }
                } else {
                    int onLights = 0;
                    List<WallpadStateModel.LightItem> ls = st.buildAllLightItems();
                    for (int li = 0; li < ls.size(); li++) if (ls.get(li).on) onLights++;
                    c.drawText(onLights > 0 ? ("조명 " + onLights + "개 켜짐") : "모든 조명 꺼짐", cl + 18f, btY + 128f,
                            th.setupText(26f, th.textPrimary, true, true, Paint.Align.LEFT));
                }
                if (hasAway && hasSleepTarget) {
                    int mid = (cl + 18 + cr - 18) / 2;
                    JSONObject awaySw = st.optObj(pam, "awayMode");
                    boolean awayOn = st.getOverrideBool("awayMode", awaySw != null && awaySw.optBoolean("on", false));
                    th.drawComicButton(c, cl + 18, btB - 54, mid - 5, btB - 18, "외출 " + (awayOn ? "ON" : "OFF"),
                            awayOn ? th.bgOchre : th.bgPanel, awayOn ? th.ochreInk : th.textPrimary, 13f, pressedIdx == hits.count, true);
                    hits.add(cl + 18, btB - 54, mid - 5, btB - 18, WallpadHitPool.KIND_NAMED_ACT, "scene-away", null, 0, false, true, true);
                    th.drawComicButton(c, mid + 5, btB - 54, cr - 18, btB - 18, "취침 모드", th.bgPanel, th.textPrimary, 13f, pressedIdx == hits.count, true);
                    hits.add(mid + 5, btB - 54, cr - 18, btB - 18, WallpadHitPool.KIND_NAMED_ACT, "scene-sleep", null, 0, false, true, true);
                } else if (hasAway) {
                    JSONObject awaySw = st.optObj(pam, "awayMode");
                    boolean awayOn = st.getOverrideBool("awayMode", awaySw != null && awaySw.optBoolean("on", false));
                    th.drawComicButton(c, cl + 18, btB - 54, cr - 18, btB - 18, "외출 모드 " + (awayOn ? "ON" : "OFF"),
                            awayOn ? th.bgOchre : th.bgPanel, awayOn ? th.ochreInk : th.textPrimary, 13f, pressedIdx == hits.count, true);
                    hits.add(cl + 18, btB - 54, cr - 18, btB - 18, WallpadHitPool.KIND_NAMED_ACT, "scene-away", null, 0, false, true, true);
                } else if (hasSleepTarget) {
                    th.drawComicButton(c, cl + 18, btB - 54, cr - 18, btB - 18, "취침 모드 (소등 · 커튼 닫기)", th.bgPanel, th.textPrimary, 13f, pressedIdx == hits.count, true);
                    hits.add(cl + 18, btB - 54, cr - 18, btB - 18, WallpadHitPool.KIND_NAMED_ACT, "scene-sleep", null, 0, false, true, true);
                }
            } else if ("climate_summary".equals(type)) {
                drawHomeClimateSummaryCard(c, th, art, st, hits, pressedIdx, cl, btY, cr, btB);
            } else if ("forecast".equals(type)) {
                drawHomeForecastCard(c, th, icons, st, hits, pressedIdx, cl, btY, cr, btB);
            } else {
                drawBakedPanelBg(c, art, th, cl, btY, cr, btB, th.bgSage, "card_indoor_air.webp", NativeArtCache.VARIANT_SAGE, 3, 4);
                WallpadStateModel.WeatherSummary ws = st.getWeatherSummary();
                WallpadStateModel.WeatherFx wfx = st.resolveWeatherFx(st.effTheme);
                th.drawComicTag(c, cl + 18, btY + 16, "실외 대기질 · 바람", th.bgPanel, th.textPrimary);
                th.drawComicBadgeRight(c, cr - 18, btY + 16, ws.grade.isEmpty() ? "--" : ("대기 " + ws.grade), th.badgeBg, th.textPrimary, false);
                c.drawText(ws.temp + "° · " + ws.cond, cl + 18f, btY + 128f, th.setupText(32f, th.textPrimary, true, true, Paint.Align.LEFT));
                String pmInfo = (!ws.pm25.isEmpty() ? ("PM2.5 " + ws.pm25 + " · PM10 " + ws.pm10 + " · ") : "")
                        + wfx.bearingKo + " " + WallpadStateModel.formatNum(wfx.windMs) + "m/s";
                th.drawEllipsized(c, pmInfo, cl + 18f, btY + 150f, innerW, th.setupText(13f, th.textSecondary, false, true, Paint.Align.LEFT), false);
                th.drawComicButton(c, cl + 18, btB - 54, cr - 18, btB - 18, "상세 날씨 예보 보기", th.bgOchre, th.ochreInk, 13f, pressedIdx == hits.count, true);
                hits.add(cl + 18, btB - 54, cr - 18, btB - 18, WallpadHitPool.KIND_NAMED_ACT, "open-weather", null, 0, true, true, true);
            }
        }
    }

    public void drawHomeLightsSection(Canvas c, WallpadTheme th, NativeArtCache art, NativeIcons icons,
                                      WallpadStateModel st, WallpadHitPool hits, int pressedIdx) {
        th.drawPaperBg(c, HOME_LIGHTS_L, HOME_LIGHTS_T, HOME_LIGHTS_R, HOME_LIGHTS_B);
        List<WallpadStateModel.LightItem> allLights = st.buildAllLightItems();
        int onLights = 0;
        for (int i = 0; i < allLights.size(); i++) if (allLights.get(i).on) onLights++;
        List<WallpadStateModel.LightItem> quickLights = st.getOrderedHomeQuickLights(allLights);
        st.regQuickLights.clear();
        st.regQuickLights.addAll(quickLights);

        int tagR = th.drawComicTag(c, 820, 86, "최근 사용 조명", th.bgOchre, th.ochreInk);
        Paint cntP = th.setupText(14f, th.textSecondary, false, true, Paint.Align.LEFT);
        c.drawText(onLights + " / " + allLights.size() + " 켜짐", tagR + 10f, th.centerBaseline(100f, cntP), cntP);

        if (st.hasMainSwitch()) {
            boolean mainOn = st.getMainSwitchOn();
            th.drawComicButton(c, 1708, 82, 1796, 118, WallpadStateModel.mainSwitchButtonLabel(mainOn),
                    mainOn ? th.bgPanel : th.bgSage, th.textPrimary, 13f, pressedIdx == hits.count, true);
            hits.add(1708, 82, 1796, 118, WallpadHitPool.KIND_NAMED_ACT, "scene-alloff", null, 0, false, true, true);
        }
        if (st.getVisibleTabs().contains("lights")) {
            th.drawComicButton(c, 1804, 82, 1908, 118, "전체 " + allLights.size() + "구", th.bgOchre, th.ochreInk, 13f, pressedIdx == hits.count, true);
            hits.add(1804, 82, 1908, 118, WallpadHitPool.KIND_NAMED_ACT, "goto-lights", null, 0, true, true, true);
        }

        if (quickLights.isEmpty()) {
            th.drawBox(c, 820, 132, 1908, 796, th.bgPanelAlt, 3, 3);
            c.drawText("스마트폰 웹 설정에서 조명을 연동할 수 있습니다.", 1364f, 434f,
                    th.setupText(20f, th.textPrimary, true, false, Paint.Align.CENTER));
            c.drawText("설정 → QR · PIN 보기에서 홈 Wi-Fi로 접속하세요.", 1364f, 470f,
                    th.setupText(15f, th.textSecondary, false, false, Paint.Align.CENTER));
            th.drawComicButton(c, 1244, 504, 1484, 554, "QR · PIN 설정 열기", th.bgOchre, th.ochreInk, 15f, pressedIdx == hits.count, false);
            hits.add(1244, 504, 1484, 554, WallpadHitPool.KIND_OPEN_QR_MODAL, null, null, 0, true, true, false);
            return;
        }
        int tileW = 261, tileH = 331, gap = 14;
        for (int qi = 0; qi < quickLights.size() && qi < 8; qi++) {
            int col = qi % 4, row = qi / 4;
            int ql = 820 + col * (tileW + gap), qt = 132 + row * (tileH + gap);
            drawLightTile(c, th, art, icons, ql, qt, ql + tileW, qt + tileH, quickLights.get(qi), false, pressedIdx == hits.count);
            hits.add(ql, qt, ql + tileW, qt + tileH, WallpadHitPool.KIND_QUICK_LIGHT, quickLights.get(qi).key, null, qi, false, true, false);
        }
    }

    private static String lightAssetFor(WallpadStateModel.LightItem item) {
        String key = (item.name != null ? item.name : "") + " " + (item.room != null ? item.room : "");
        if (key.contains("스탠드")) return "light_stand.webp";
        if (key.contains("식탁") || key.contains("팬던트") || key.contains("다이닝")) return "light_dining.webp";
        if (key.contains("주방") || key.contains("싱크")) return "light_kitchen.webp";
        if (key.contains("복도")) return "light_hallway.webp";
        if (key.contains("오피스") || key.contains("서재")) return "light_office.webp";
        if (key.contains("세탁")) return "light_laundry.webp";
        if (key.contains("안방") || key.contains("침실") || key.contains("게스트")) return "light_bedroom.webp";
        return "light_living.webp";
    }

    private void drawLightTile(Canvas c, WallpadTheme th, NativeArtCache art, NativeIcons icons,
                               int l, int t, int r, int b, WallpadStateModel.LightItem item, boolean compact, boolean pressed) {
        int off = pressed ? 3 : 0;
        int dl = l + off, dt = t + off, dr = r + off, db = b + off;
        if (!th.hideDefaultArt) th.drawLShadow(c, dl, dt, dr, db, pressed ? 1 : 4);
        int il = dl + 3, it = dt + 3, ir = dr - 3, ib = db - 3;
        int iw = Math.max(1, ir - il), ih = Math.max(1, ib - it);
        Bitmap roomBmp = th.hideDefaultArt ? null : art.getBakedLightTile(lightAssetFor(item), item.on, th.isNight);
        if (roomBmp != null && !roomBmp.isRecycled()) {
            drawCenterCropBitmap(c, roomBmp, il, it, ir, ib, th.bmpPaint);
        } else if (th.hideDefaultArt) {
            th.drawLightTileBackground(c, l, t, r, b, item.on, pressed);
        } else {
            th.fillPaint.setColor(item.on ? th.bgOnAmber : th.bgPanelAlt);
            c.drawRect(il, it, ir, ib, th.fillPaint);
        }
        if (!th.hideDefaultArt || (roomBmp != null && !roomBmp.isRecycled())) {
            th.strokePaint.setColor(th.ink);
            th.strokePaint.setStrokeWidth(3f);
            c.drawRect(dl + 1.5f, dt + 1.5f, dr - 1.5f, db - 1.5f, th.strokePaint);
        }
        int iconBox = compact ? 38 : 44;
        th.drawBox(c, dl + 12, dt + 12, dl + 12 + iconBox, dt + 12 + iconBox, item.on ? th.bgOchre : th.badgeBg, 2, 2);
        icons.drawBulb(c, dl + 12 + iconBox * 0.5f, dt + 12 + iconBox * 0.5f, 36f, item.on, th);
        String stateTxt = item.dimmable ? (item.on ? (item.level + "%") : "꺼짐") : (item.on ? "켜짐" : "꺼짐");
        Paint sbP = th.setupText(12f, item.on ? th.ochreInk : th.textMuted, true, false, Paint.Align.CENTER);
        int sbW = Math.round(sbP.measureText(stateTxt)) + 16;
        th.drawBox(c, dr - 12 - sbW, dt + 12, dr - 12, dt + 36, item.on ? th.bgOchre : th.badgeBg, 2, 2);
        c.drawText(stateTxt, dr - 12 - sbW * 0.5f, th.centerBaseline(dt + 24f, sbP), sbP);

        int capH = compact ? 50 : 56;
        int cl = dl + 10, cr = dr - 10, cb = db - 10, ct = cb - capH;
        th.drawBox(c, cl, ct, cr, cb, item.on ? th.bgOnAmber : th.bgPanel, 2, 2);
        th.drawEllipsized(c, item.name, cl + 12f, ct + (compact ? 22f : 25f), (cr - cl) - 24f,
                th.setupText(compact ? 16f : 18f, th.textPrimary, true, false, Paint.Align.LEFT), false);
        c.drawText(item.room, cl + 12f, cb - (compact ? 9f : 11f), th.setupText(12f, th.textMuted, false, false, Paint.Align.LEFT));
    }

    // ==================== TAB 2: LIGHTS & CURTAINS ====================
    public void drawLightsTab(Canvas c, WallpadTheme th, NativeArtCache art, NativeIcons icons,
                              WallpadStateModel st, WallpadHitPool hits, int pressedIdx) {
        th.drawPaperBg(c, 0, 82, 1920, 1080);
        List<WallpadStateModel.LightItem> allLights = st.buildAllLightItems();
        List<WallpadStateModel.CoverItem> covers = st.buildCovers();
        st.regFullLights.clear();
        st.regFullLights.addAll(allLights);
        st.regCovers.clear();
        st.regCovers.addAll(covers);
        boolean hasCovers = !covers.isEmpty();
        int rightEdge = hasCovers ? 1130 : 1908;
        int onCount = 0;
        for (int i = 0; i < allLights.size(); i++) if (allLights.get(i).on) onCount++;

        th.drawBox(c, 12, 82, rightEdge, 1068, th.bgPanel, 3, 4);
        int tr = th.drawComicTag(c, 32, 102, "전체 실내 조명 (" + allLights.size() + "구)", th.bgOchre, th.ochreInk);
        th.drawComicBadgeLeft(c, tr + 10, 103, onCount + "개 켜짐", th.bgOchre, th.ochreInk, true);
        if (st.hasMainSwitch()) {
            boolean mainOn = st.getMainSwitchOn();
            th.drawComicButton(c, rightEdge - 112, 98, rightEdge - 20, 134, WallpadStateModel.mainSwitchButtonLabel(mainOn),
                    mainOn ? th.bgOchre : th.bgSage, th.textPrimary, 13f, pressedIdx == hits.count, true);
            hits.add(rightEdge - 112, 98, rightEdge - 20, 134, WallpadHitPool.KIND_NAMED_ACT, "scene-alloff", null, 0, false, true, true);
        }

        int cols = hasCovers ? 4 : 6;
        int colW = hasCovers ? 259 : 294, rowH = 211, gGap = 14;
        for (int i = 0; i < allLights.size() && i < cols * 4; i++) {
            WallpadStateModel.LightItem li = allLights.get(i);
            int col = i % cols, row = i / cols;
            int tl = 32 + col * (colW + gGap), tt = 152 + row * (rowH + gGap);
            drawLightTile(c, th, art, icons, tl, tt, tl + colW, tt + rowH, li, true, pressedIdx == hits.count);
            hits.add(tl, tt, tl + colW, tt + rowH, WallpadHitPool.KIND_FULL_LIGHT, li.key, null, i, false, true, false);
            if (li.dimmable) {
                th.drawComicButton(c, tl + 10, tt + 44, tl + 54, tt + 78, "-", th.badgeBg, th.textPrimary, 18f, pressedIdx == hits.count, true);
                hits.add(tl + 10, tt + 44, tl + 54, tt + 78, WallpadHitPool.KIND_LIGHT_DIM_STEP, "-10", null, i, false, true, true);
                th.drawComicButton(c, tl + colW - 54, tt + 44, tl + colW - 10, tt + 78, "+", th.badgeBg, th.textPrimary, 18f, pressedIdx == hits.count, true);
                hits.add(tl + colW - 54, tt + 44, tl + colW - 10, tt + 78, WallpadHitPool.KIND_LIGHT_DIM_STEP, "10", null, i, false, true, true);
            }
        }

        if (!hasCovers) return;
        th.drawBox(c, 1148, 82, 1908, 1068, th.bgPanelAlt, 3, 4);
        th.drawComicTag(c, 1168, 102, "커튼 · 블라인드 (" + covers.size() + ")", th.bgSky, th.textPrimary);
        th.drawComicButton(c, 1700, 98, 1792, 134, "모두 열기", th.bgOchre, th.ochreInk, 13f, pressedIdx == hits.count, true);
        hits.add(1700, 98, 1792, 134, WallpadHitPool.KIND_NAMED_ACT, "covers-all-open", null, 0, false, true, true);
        th.drawComicButton(c, 1800, 98, 1888, 134, "모두 닫기", th.bgPanel, th.textPrimary, 13f, pressedIdx == hits.count, true);
        hits.add(1800, 98, 1888, 134, WallpadHitPool.KIND_NAMED_ACT, "covers-all-close", null, 0, false, true, true);

        int cnt = Math.min(4, covers.size());
        int cvH = cnt <= 3 ? 286 : 214, cvGap = 14;
        for (int ci = 0; ci < cnt; ci++) {
            WallpadStateModel.CoverItem cv = covers.get(ci);
            int cl = 1168, ct = 152 + ci * (cvH + cvGap), cr = 1888, cb = ct + cvH;
            drawBakedPanelBg(c, art, th, cl, ct, cr, cb, th.bgPanel, "card_curtain.webp", NativeArtCache.VARIANT_DEFAULT, 3, 3);
            c.drawText(cv.name, cl + 18f, ct + 42f, th.setupText(20f, th.textPrimary, true, false, Paint.Align.LEFT));
            th.drawComicBadgeRight(c, cr - 18, ct + 20, WallpadStateModel.localizeHaState(cv.state) + " · " + cv.position + "%",
                    cv.open ? th.bgSky : th.badgeBg, th.textPrimary, true);
            th.drawTrackBar(c, cl + 18, (ct + cb) / 2 - 7, cr - 18, (ct + cb) / 2 + 7, cv.position, WallpadTheme.TRACK_SKY);
            int bw = 222, by = cb - 54, bb = cb - 18;
            String[] cmds = "pam".equals(cv.type) ? PAM_COMMANDS : COVER_COMMANDS;
            for (int k = 0; k < 3; k++) {
                int bl = cl + 18 + k * (bw + 8);
                th.drawComicButton(c, bl, by, bl + bw, bb, LBLS[k], k == 0 ? th.bgOchre : th.bgPanel, k == 0 ? th.ochreInk : th.textPrimary, 13f, pressedIdx == hits.count, true);
                if ("pam".equals(cv.type)) hits.add(bl, by, bl + bw, bb, WallpadHitPool.KIND_CURTAIN_CMD, cv.rootUuid, cv.controlSubUuid + "|" + cmds[k], ci, false, true, true);
                else hits.add(bl, by, bl + bw, bb, WallpadHitPool.KIND_COVER, cv.entityId, cmds[k], ci, false, true, true);
            }
        }
    }

    // ==================== TAB 3: CLIMATE & AIR QUALITY ====================
    public void drawClimateTab(Canvas c, WallpadTheme th, NativeArtCache art, NativeIcons icons,
                               WallpadStateModel st, WallpadHitPool hits, int pressedIdx) {
        th.drawPaperBg(c, 0, 82, 1920, 1080);
        List<WallpadStateModel.HeaterItem> heaters = st.buildHeaters();
        List<WallpadStateModel.AirconItem> aircons = st.buildAircons();
        List<WallpadStateModel.HaClimateItem> haClimates = st.buildHaClimates();
        st.regHeaters.clear(); st.regHeaters.addAll(heaters);
        st.regAircons.clear(); st.regAircons.addAll(aircons);
        st.regHaClimates.clear(); st.regHaClimates.addAll(haClimates);

        int hCnt = Math.min(6, heaters.size());
        if (hCnt > 0) {
            int gap = 14, bw = (1896 - gap * (hCnt - 1)) / hCnt;
            for (int i = 0; i < hCnt; i++) {
                WallpadStateModel.HeaterItem h = heaters.get(i);
                int bl = 12 + i * (bw + gap), br = bl + bw, bt = 82, bb = 427;
                drawBakedPanelBg(c, art, th, bl, bt, br, bb, h.heating ? th.bgCoral : th.bgPanel, "card_heating.webp",
                        h.heating ? NativeArtCache.VARIANT_HEATING : NativeArtCache.VARIANT_DEFAULT, 3, 4);
                th.drawEllipsized(c, h.name, bl + 16f, bt + 42f, bw - 120f, th.setupText(18f, th.textPrimary, true, false, Paint.Align.LEFT), false);
                th.drawComicButton(c, br - 98, bt + 18, br - 16, bt + 54, h.heating ? "난방 ON" : "꺼짐",
                        h.heating ? th.bgCoral : th.bgPanel, h.heating ? th.accentCoral : th.textPrimary, 12f, pressedIdx == hits.count, true);
                hits.add(br - 98, bt + 18, br - 16, bt + 54, WallpadHitPool.KIND_BOILER_TOGGLE, null, null, i, false, true, true);
                c.drawText(WallpadStateModel.formatNum(h.currentTemp) + "°", bl + 16f, bt + 186f, th.setupText(42f, th.textPrimary, true, true, Paint.Align.LEFT));
                float pct = Math.min(100f, Math.max(10f, Math.round((h.currentTemp / Math.max(25.0, (double) h.targetTemp)) * 100.0)));
                th.drawTrackBar(c, bl + 16, bt + 204, br - 16, bt + 218, pct, h.heating ? WallpadTheme.TRACK_CORAL : WallpadTheme.TRACK_OCHRE);
                drawStepper(c, th, hits, pressedIdx, bl + 16, bb - 76, br - 16, bb - 16, h.targetTemp + "°", "설정", 20f, WallpadHitPool.KIND_BOILER_STEP, i);
            }
        }

        int cbY = hCnt > 0 ? 443 : 82, cbB = 1068;
        boolean hasExtraClimate = !aircons.isEmpty() || !haClimates.isEmpty();
        boolean hasVent = st.hasFan() || st.hasAirCleaner();
        boolean hasAirPanel = st.hasAirQuality() || !st.getWeatherSummary().pm25.isEmpty() || !st.getWeatherSummary().grade.isEmpty();
        int panelCount = (hasExtraClimate ? 1 : 0) + (hasVent ? 1 : 0) + (hasAirPanel ? 1 : 0);
        if (panelCount > 0) {
            int pGap = 16;
            int pW = (1896 - pGap * (panelCount - 1)) / panelCount;
            int px = 12;
            int drawn = 0;
            if (hasExtraClimate) {
                int pr = (++drawn == panelCount) ? 1908 : (px + pW);
                drawExtraClimatePanel(c, th, art, hits, pressedIdx, px, cbY, pr, cbB, aircons, haClimates);
                px = pr + pGap;
            }
            if (hasVent) {
                int pr = (++drawn == panelCount) ? 1908 : (px + pW);
                drawVentilationPanel(c, th, art, icons, st, hits, pressedIdx, px, cbY, pr, cbB);
                px = pr + pGap;
            }
            if (hasAirPanel) {
                drawAirQualityPanel(c, th, art, st, px, cbY, 1908, cbB);
            }
        }
    }

    private void drawExtraClimatePanel(Canvas c, WallpadTheme th, NativeArtCache art, WallpadHitPool hits, int pressedIdx,
                                       int l, int t, int r, int b,
                                       List<WallpadStateModel.AirconItem> aircons, List<WallpadStateModel.HaClimateItem> haClimates) {
        th.drawBox(c, l, t, r, b, th.bgPanel, 3, 4);
        th.drawComicTag(c, l + 20, t + 20, !aircons.isEmpty() ? "시스템 에어컨 · 보조 냉난방" : "HA 냉난방", th.bgSky, th.textPrimary);
        int total = Math.min(4, aircons.size() + haClimates.size());
        int gap = 12;
        int cols = total <= 1 ? 1 : 2;
        int cardW = ((r - l - 40) - gap * (cols - 1)) / cols;
        int cardH = total <= 2 ? (b - t - 86) : ((b - t - 86 - gap) / 2);
        int idx = 0;
        for (int i = 0; i < aircons.size() && idx < total; i++, idx++) {
            WallpadStateModel.AirconItem ac = aircons.get(i);
            int cl = l + 20 + (idx % 2) * (cardW + gap), ct = t + 66 + (idx / 2) * (cardH + gap);
            drawBakedPanelBg(c, art, th, cl, ct, cl + cardW, ct + cardH, ac.on ? th.bgSky : th.bgPanelAlt,
                    "card_heating.webp", NativeArtCache.VARIANT_DEFAULT, 2, 3);
            th.drawEllipsized(c, ac.name, cl + 14f, ct + 34f, 190f, th.setupText(16f, th.textPrimary, true, false, Paint.Align.LEFT), false);
            th.drawComicButton(c, cl + cardW - 68, ct + 12, cl + cardW - 14, ct + 44, ac.on ? "ON" : "OFF",
                    ac.on ? th.bgSky : th.bgPanel, th.textPrimary, 12f, pressedIdx == hits.count, true);
            hits.add(cl + cardW - 68, ct + 12, cl + cardW - 14, ct + 44, WallpadHitPool.KIND_AIRCON_TOGGLE, null, null, i, false, true, true);
            c.drawText(ac.targetTemp + "°", cl + 14f, ct + cardH * 0.55f, th.setupText(38f, th.textPrimary, true, true, Paint.Align.LEFT));
            c.drawText("현재 " + WallpadStateModel.formatNum(ac.currentTemp) + "°", cl + 14f, ct + cardH * 0.55f + 24f, th.setupText(12f, th.textSecondary, false, true, Paint.Align.LEFT));
            drawStepper(c, th, hits, pressedIdx, cl + 14, ct + cardH - 58, cl + cardW - 14, ct + cardH - 12, "온도", "", 13f, WallpadHitPool.KIND_AIRCON_STEP, i);
        }
        for (int j = 0; j < haClimates.size() && idx < total; j++, idx++) {
            WallpadStateModel.HaClimateItem hc = haClimates.get(j);
            int cl = l + 20 + (idx % 2) * (cardW + gap), ct = t + 66 + (idx / 2) * (cardH + gap);
            drawBakedPanelBg(c, art, th, cl, ct, cl + cardW, ct + cardH, hc.on ? th.bgCoral : th.bgPanelAlt,
                    "card_bed_mat.webp", hc.on ? NativeArtCache.VARIANT_HEATING : NativeArtCache.VARIANT_DEFAULT, 2, 3);
            th.drawEllipsized(c, hc.name, cl + 14f, ct + 34f, 190f, th.setupText(16f, th.textPrimary, true, false, Paint.Align.LEFT), false);
            th.drawComicButton(c, cl + cardW - 68, ct + 12, cl + cardW - 14, ct + 44, hc.on ? "ON" : "OFF",
                    hc.on ? th.bgCoral : th.bgPanel, hc.on ? th.accentCoral : th.textPrimary, 12f, pressedIdx == hits.count, true);
            hits.add(cl + cardW - 68, ct + 12, cl + cardW - 14, ct + 44, WallpadHitPool.KIND_MAT_TOGGLE, hc.entityId, null, j, false, true, true);
            c.drawText(hc.targetTemp + "°", cl + 14f, ct + cardH * 0.55f, th.setupText(38f, th.textPrimary, true, true, Paint.Align.LEFT));
            c.drawText(hc.hasCurrentTemp ? ("현재 " + WallpadStateModel.formatNum(hc.currentTemp) + "°") : (hc.on ? "작동 중" : "대기"),
                    cl + 14f, ct + cardH * 0.55f + 24f, th.setupText(12f, th.textSecondary, false, true, Paint.Align.LEFT));
            drawStepper(c, th, hits, pressedIdx, cl + 14, ct + cardH - 58, cl + cardW - 14, ct + cardH - 12, "온도", "", 13f, WallpadHitPool.KIND_MAT_STEP, j);
        }
    }

    private void drawVentilationPanel(Canvas c, WallpadTheme th, NativeArtCache art, NativeIcons icons, WallpadStateModel st,
                                      WallpadHitPool hits, int pressedIdx, int l, int t, int r, int b) {
        drawBakedPanelBg(c, art, th, l, t, r, b, th.bgPanelAlt, "card_ventilation.webp", NativeArtCache.VARIANT_DEFAULT, 3, 4);
        th.drawComicTag(c, l + 20, t + 20, "환기 · 공기청정", th.bgOchre, th.ochreInk);
        JSONObject pam = st.pamObj();
        JSONObject fan = st.optObj(pam, "fan");
        JSONObject cleaner = st.optObj(pam, "airCleaner");
        JSONObject air = st.optObj(pam, "airQuality");
        boolean hasFan = fan != null && !fan.optString("rootUuid", "").isEmpty();
        boolean hasCleaner = cleaner != null && !cleaner.optString("rootUuid", "").isEmpty();
        if (!hasFan && !hasCleaner) {
            c.drawText("감지된 전열교환기/공기청정기가 없습니다.", (l + r) * 0.5f, (t + b) * 0.5f, th.setupText(16f, th.textSecondary, false, false, Paint.Align.CENTER));
            return;
        }
        int curY = t + 78;
        if (hasFan) {
            boolean fanOn = st.getOverrideBool("fan_sw", fan.optBoolean("on", false));
            String fanMode = st.getOverrideStr("fan_mode", fan.optString("mode", "manual"));
            String fanSpeed = st.getOverrideStr("fan_speed", fan.optString("speed", "low"));
            icons.drawFan(c, l + 40f, curY + 18f, 34f, fanOn, th);
            c.drawText("세대 전열교환기", l + 68f, th.centerBaseline(curY + 18f, th.setupText(18f, th.textPrimary, true, false, Paint.Align.LEFT)), th.setupText(18f, th.textPrimary, true, false, Paint.Align.LEFT));
            th.drawComicButton(c, r - 156, curY, r - 20, curY + 36, fanOn ? "가동 중 · 끄기" : "환기 켜기",
                    fanOn ? th.bgSage : th.bgOchre, fanOn ? th.textPrimary : th.ochreInk, 13f, pressedIdx == hits.count, true);
            hits.add(r - 156, curY, r - 20, curY + 36, WallpadHitPool.KIND_NAMED_ACT, "toggle-fan", null, 0, false, true, true);
            int sw = (r - l - 64) / 4;
            for (int s = 0; s < 4; s++) {
                boolean activeSp = "auto".equals(SP_KEYS[s]) ? "auto".equals(fanMode) : (!"auto".equals(fanMode) && SP_KEYS[s].equals(fanSpeed));
                int sl = l + 20 + s * (sw + 8);
                th.drawComicButton(c, sl, curY + 54, sl + sw, curY + 90, SP_LABELS[s],
                        activeSp ? th.bgOchre : th.bgPanel, activeSp ? th.ochreInk : th.textPrimary, 13f, pressedIdx == hits.count, true);
                hits.add(sl, curY + 54, sl + sw, curY + 90, WallpadHitPool.KIND_FAN_SPEED, SP_KEYS[s], null, 0, false, true, true);
            }
            curY += 116;
        }
        if (hasCleaner) {
            boolean cleanerOn = st.getOverrideBool("cleaner_sw", cleaner.optBoolean("on", false));
            boolean clPr = pressedIdx == hits.count;
            int off = clPr ? 3 : 0;
            drawBakedPanelBg(c, art, th, l + 20 + off, curY + off, r - 20 + off, b - 20 + off,
                    cleanerOn ? th.bgSage : th.bgPanel, "card_ventilation.webp", cleanerOn ? NativeArtCache.VARIANT_SAGE : NativeArtCache.VARIANT_DEFAULT, 3, clPr ? 0 : 3);
            icons.drawFan(c, l + 60f + off, (curY + b - 20) * 0.5f + off, 36f, cleanerOn, th);
            c.drawText("공기청정기", l + 92f + off, (curY + b - 20) * 0.5f - 4f + off, th.setupText(17f, th.textPrimary, true, false, Paint.Align.LEFT));
            int pm25 = air != null ? air.optInt("pm25", 0) : 0, co2 = air != null ? air.optInt("co2", 0) : 0;
            c.drawText("PM2.5 " + pm25 + " · CO₂ " + co2 + " ppm", l + 92f + off, (curY + b - 20) * 0.5f + 22f + off, th.setupText(13f, th.textSecondary, false, true, Paint.Align.LEFT));
            th.drawComicBadgeRight(c, r - 38 + off, (curY + b - 20) / 2 - 12 + off, cleanerOn ? "ON" : "OFF",
                    cleanerOn ? th.badgeBg : th.bgPanel, cleanerOn ? th.accentEmerald : th.textPrimary, false);
            hits.add(l + 20, curY, r - 20, b - 20, WallpadHitPool.KIND_NAMED_ACT, "toggle-pam-cleaner", null, 0, false, true, false);
        }
    }

    private void drawAirQualityPanel(Canvas c, WallpadTheme th, NativeArtCache art, WallpadStateModel st, int l, int t, int r, int b) {
        drawBakedPanelBg(c, art, th, l, t, r, b, th.bgSage, "card_indoor_air.webp", NativeArtCache.VARIANT_SAGE, 3, 4);
        th.drawComicTag(c, l + 20, t + 20, "실내·실외 공기질 계측", th.bgPanel, th.textPrimary);
        WallpadStateModel.WeatherSummary w = st.getWeatherSummary();
        String outGrade = w.grade.isEmpty() ? "--" : w.grade;
        th.drawComicBadgeRight(c, r - 20, t + 20, "외기 " + outGrade, th.badgeBg, "좋음".equals(outGrade) ? th.accentEmerald : th.textPrimary, false);

        JSONObject air = st.optObj(st.pamObj(), "airQuality");
        boolean hasIndoor = st.hasAirQuality();
        double inTemp = (air != null && air.has("temp")) ? air.optDouble("temp", 20.0) : 0.0;
        int inHum = air != null ? air.optInt("humidity", 0) : 0;
        int co2 = air != null ? air.optInt("co2", 0) : 0;
        int pm25 = air != null ? air.optInt("pm25", 0) : 0;
        int pm10 = air != null ? air.optInt("pm10", 0) : 0;
        double outPm25Num = 0.0;
        try { outPm25Num = Double.parseDouble(w.pm25); } catch (Exception ignored) {}

        int startIdx = hasIndoor ? 0 : 4;
        String[] barVals = {
                WallpadStateModel.formatNum(inTemp) + " °C",
                inHum + " %",
                co2 + " ppm",
                pm25 + " / " + pm10 + " ㎍/㎥",
                (w.pm25.isEmpty() ? "--" : w.pm25) + " / " + (w.pm10.isEmpty() ? "--" : w.pm10) + " ㎍/㎥"
        };
        double[] barPcts = {(inTemp / 35.0) * 100.0, inHum, (co2 / 2000.0) * 100.0, (pm25 / 75.0) * 100.0, (outPm25Num / 75.0) * 100.0};
        int[] barCols = {WallpadTheme.TRACK_SKY, WallpadTheme.TRACK_SKY, co2 >= 1200 ? WallpadTheme.TRACK_CORAL : WallpadTheme.TRACK_EMERALD,
                pm25 > 35 ? WallpadTheme.TRACK_CORAL : WallpadTheme.TRACK_EMERALD, WallpadTheme.TRACK_SKY};
        int row = 0;
        for (int bi = startIdx; bi < 5; bi++) {
            int rowY = t + 86 + row * 102;
            row++;
            c.drawText(BAR_LABELS[bi], l + 20f, rowY, th.setupText(14f, th.textPrimary, false, false, Paint.Align.LEFT));
            th.drawComicBadgeRight(c, r - 20, rowY - 19, barVals[bi], th.badgeBg, th.textPrimary, true);
            th.drawTrackBar(c, l + 20, rowY + 14, r - 20, rowY + 26, (float) Math.max(6.0, Math.min(100.0, Math.round(barPcts[bi]))), barCols[bi]);
        }
    }

    private void drawStepper(Canvas c, WallpadTheme th, WallpadHitPool hits, int pressedIdx,
                             int l, int t, int r, int b, String midTop, String midSub, float midSize, int hitKind, int idx) {
        int btnW = (b - t) >= 56 ? 60 : 48;
        th.drawBox(c, l, t, r, b, th.bgPanel, 2, 0);
        boolean mPr = pressedIdx == hits.count;
        th.drawBox(c, l, t, l + btnW, b, mPr ? th.bgOchre : th.bgInset, 0, 0);
        c.drawLine(l + btnW, t, l + btnW, b, th.strokePaint);
        c.drawText("-", l + btnW * 0.5f, th.centerBaseline((t + b) * 0.5f, th.setupText(24f, mPr ? th.ochreInk : th.textPrimary, true, false, Paint.Align.CENTER)), th.setupText(24f, mPr ? th.ochreInk : th.textPrimary, true, false, Paint.Align.CENTER));
        hits.add(l, t, l + btnW, b, hitKind, "-1", null, idx, false, true, true);
        float midX = (l + r) * 0.5f;
        Paint tp = th.setupText(midSize, th.textPrimary, true, true, Paint.Align.CENTER);
        if (midSub == null || midSub.isEmpty()) c.drawText(midTop, midX, th.centerBaseline((t + b) * 0.5f, tp), tp);
        else { c.drawText(midTop, midX, (t + b) * 0.5f + 4f, tp); c.drawText(midSub, midX, b - 8f, th.setupText(11f, th.textMuted, false, false, Paint.Align.CENTER)); }
        boolean pPr = pressedIdx == hits.count;
        th.drawBox(c, r - btnW, t, r, b, pPr ? th.bgOchre : th.bgInset, 0, 0);
        c.drawLine(r - btnW, t, r - btnW, b, th.strokePaint);
        c.drawText("+", r - btnW * 0.5f, th.centerBaseline((t + b) * 0.5f, th.setupText(24f, pPr ? th.ochreInk : th.textPrimary, true, false, Paint.Align.CENTER)), th.setupText(24f, pPr ? th.ochreInk : th.textPrimary, true, false, Paint.Align.CENTER));
        hits.add(r - btnW, t, r, b, hitKind, "1", null, idx, false, true, true);
        th.strokePaint.setColor(th.ink); th.strokePaint.setStrokeWidth(2f);
        c.drawRect(l + 1f, t + 1f, r - 1f, b - 1f, th.strokePaint);
    }

    // ==================== TAB 4: ENTRY, DOORLOCK, SECURITY & VISITORS ====================
    public void drawEntryTab(Canvas c, WallpadTheme th, NativeArtCache art, NativeIcons icons,
                             WallpadStateModel st, WallpadHitPool hits, int pressedIdx) {
        th.drawPaperBg(c, 0, 82, 1920, 1080);
        JSONObject entry = st.entryObj();
        JSONArray visitors = st.optArr(entry, "visitors");
        int visitLen = visitors != null ? visitors.length() : 0;
        JSONObject pam = st.pamObj();
        JSONArray zones = st.optArr(pam, "securityZones");
        WallpadStateModel.DoorLockItem lock = st.getPrimaryDoorLock();
        WallpadStateModel.DoorAlertInfo doors = st.getDoorAlertInfo();
        List<WallpadStateModel.HaDoorSensorItem> haDoors = st.buildHaDoorSensors();

        boolean showVisitorPanel = st.hasNativeVendorHome() || visitLen > 0;
        boolean showDoorPanel = st.hasNativeVendorHome() || lock != null;
        int leftR = showVisitorPanel ? 622 : 1908;

        if (showDoorPanel) {
            th.drawBox(c, 12, 82, leftR, 712, th.bgPanel, 3, 4);
            th.drawComicTag(c, 32, 102, "공동현관 · 우리집 출입", th.bgSky, th.textPrimary);

            if (st.hasNativeVendorHome()) {
                boolean fdPr = pressedIdx == hits.count;
                int fdOff = fdPr ? 3 : 0;
                drawBakedPanelBg(c, art, th, 32 + fdOff, 148 + fdOff, leftR - 20 + fdOff, 272 + fdOff, th.bgPanelAlt, "card_front_door.webp", NativeArtCache.VARIANT_DEFAULT, 3, fdPr ? 0 : 3);
                icons.drawLock(c, 58 + fdOff, 176f + fdOff, 24f, false, th);
                th.drawComicBadgeRight(c, leftR - 34 + fdOff, 164 + fdOff, "확인", th.badgeBg, th.textPrimary, false);
                c.drawText("우리집 현관 열기", 48 + fdOff, 252f + fdOff, th.setupText(21f, th.textPrimary, true, false, Paint.Align.LEFT));
                hits.add(32, 148, leftR - 20, 272, WallpadHitPool.KIND_NAMED_ACT, "open-front", null, 0, false, true, false);

                boolean showCctv = st.hasNativeCctv();
                boolean showVendorHome = st.hasNativeVendorHome();
                int btnCount = 1 + (showCctv ? 1 : 0) + (showVendorHome ? 1 : 0);
                int bGap = 8;
                int totalW = (leftR - 20) - 32;
                int btnW = (totalW - bGap * (btnCount - 1)) / btnCount;
                int bx = 32;
                th.drawComicButton(c, bx, 290, bx + btnW, 328, "현관 카메라", th.bgPanel, th.textPrimary, 13f, pressedIdx == hits.count, true);
                hits.add(bx, 290, bx + btnW, 328, WallpadHitPool.KIND_NAMED_ACT, "monitor-door", null, 0, false, true, true);
                bx += btnW + bGap;
                if (showCctv) {
                    int br = showVendorHome ? (bx + btnW) : (leftR - 20);
                    th.drawComicButton(c, bx, 290, br, 328, "단지 CCTV", th.bgPanel, th.textPrimary, 13f, pressedIdx == hits.count, true);
                    hits.add(bx, 290, br, 328, WallpadHitPool.KIND_LAUNCH_APP, "com.commax.CCTVViewer", null, 0, false, true, true);
                    bx = br + bGap;
                }
                if (showVendorHome) {
                    th.drawComicButton(c, bx, 290, leftR - 20, 328, st.getNativeHomeShortLabel(), th.bgPanel, th.textPrimary, 13f, pressedIdx == hits.count, true);
                    hits.add(bx, 290, leftR - 20, 328, WallpadHitPool.KIND_LAUNCH_APP, "com.commax.homeopticon", null, 0, false, true, true);
                }
            }

            if (lock != null) {
                int lkTop = st.hasNativeVendorHome() ? 348 : 152;
                th.drawBox(c, 32, lkTop, leftR - 20, lkTop + 86, lock.locked ? th.bgSage : th.bgCoral, 2, 0);
                icons.drawLock(c, 64f, lkTop + 43f, 24f, !lock.locked, th);
                c.drawText(lock.name + ": " + (lock.locked ? "잠김" : "열림"), 92f, th.centerBaseline(lkTop + 43f, th.setupText(17f, th.textPrimary, true, false, Paint.Align.LEFT)), th.setupText(17f, th.textPrimary, true, false, Paint.Align.LEFT));
                th.drawComicButton(c, leftR - 178, lkTop + 20, leftR - 36, lkTop + 66, lock.locked ? "잠금 해제" : "잠그기",
                        lock.locked ? th.bgCoral : th.bgOchre, th.textPrimary, 13f, pressedIdx == hits.count, true);
                hits.add(leftR - 178, lkTop + 20, leftR - 36, lkTop + 66, WallpadHitPool.KIND_DOORLOCK_TOGGLE, lock.rootUuid, lock.subUuid + "|" + (lock.locked ? "unlock" : "lock"), lock.num, false, true, true);
            }

            if (st.hasNativeVendorHome()) {
                int logTop = lock != null ? 452 : 348;
                th.drawBox(c, 32, logTop, leftR - 20, logTop + 76, th.bgInset, 2, 0);
                String entryLog = entry != null ? entry.optString("lastEntryLog", "대기 중") : "대기 중";
                th.drawEllipsized(c, "최근 동작: " + entryLog, 46f, logTop + 30f, (leftR - 20) - 60f, th.setupText(13f, th.textPrimary, false, true, Paint.Align.LEFT), false);
                JSONObject lastCar = st.optObj(entry, "lastCarEvent");
                th.drawEllipsized(c, "차량 입출차: " + (lastCar != null ? lastCar.optString("label", "대기 중") : "대기 중"), 46f, logTop + 56f, (leftR - 20) - 60f, th.setupText(13f, th.textSecondary, false, true, Paint.Align.LEFT), false);
            }
        }

        int secTop = showDoorPanel ? 728 : 82;
        boolean anyOpen = doors.anySecurity || doors.anyHaDoorOpen;
        boolean hasPrev = st.hasPreventMode();
        boolean hasAway = st.hasAwayMode();
        JSONObject awaySw = st.optObj(pam, "awayMode"), prevSw = st.optObj(pam, "preventMode");
        boolean awayOn = hasAway && st.getOverrideBool("awayMode", awaySw != null && awaySw.optBoolean("on", false));
        boolean prevOn = hasPrev && st.getOverrideBool("prevent_sw", prevSw != null && prevSw.optBoolean("on", false));
        th.drawBox(c, 12, secTop, leftR, 1068, th.bgSky, 3, 4);
        th.drawComicTag(c, 32, secTop + 20, "방범 · 문열림 센서", th.bgOchre, th.ochreInk);
        th.drawComicBadgeRight(c, leftR - 20, secTop + 20, anyOpen ? "열림 감지" : "모두 안전", anyOpen ? th.bgCoral : th.badgeBg, anyOpen ? th.accentCoral : th.accentEmerald, false);
        int chipTop = secTop + 68;
        if (hasPrev || hasAway) {
            int btnY = secTop + 64, btnB = secTop + 100;
            if (hasPrev && hasAway) {
                int mid = (32 + leftR - 20) / 2;
                th.drawComicButton(c, 32, btnY, mid - 6, btnB, "방범 경계 " + (prevOn ? "ON" : "OFF"), prevOn ? th.bgSage : th.bgPanel, th.textPrimary, 13f, pressedIdx == hits.count, true);
                hits.add(32, btnY, mid - 6, btnB, WallpadHitPool.KIND_NAMED_ACT, "toggle-prevent", null, 0, false, true, true);
                th.drawComicButton(c, mid + 6, btnY, leftR - 20, btnB, "외출 모드 " + (awayOn ? "ON" : "OFF"), awayOn ? th.bgOchre : th.bgPanel, awayOn ? th.ochreInk : th.textPrimary, 13f, pressedIdx == hits.count, true);
                hits.add(mid + 6, btnY, leftR - 20, btnB, WallpadHitPool.KIND_NAMED_ACT, "scene-away", null, 0, false, true, true);
            } else if (hasPrev) {
                th.drawComicButton(c, 32, btnY, leftR - 20, btnB, "방범 경계 " + (prevOn ? "ON" : "OFF"), prevOn ? th.bgSage : th.bgPanel, th.textPrimary, 13f, pressedIdx == hits.count, true);
                hits.add(32, btnY, leftR - 20, btnB, WallpadHitPool.KIND_NAMED_ACT, "toggle-prevent", null, 0, false, true, true);
            } else {
                th.drawComicButton(c, 32, btnY, leftR - 20, btnB, "외출 모드 " + (awayOn ? "ON" : "OFF"), awayOn ? th.bgOchre : th.bgPanel, awayOn ? th.ochreInk : th.textPrimary, 13f, pressedIdx == hits.count, true);
                hits.add(32, btnY, leftR - 20, btnB, WallpadHitPool.KIND_NAMED_ACT, "scene-away", null, 0, false, true, true);
            }
            chipTop = secTop + 114;
        }

        int chipCols = showVisitorPanel ? 2 : 4;
        int chipMax = showVisitorPanel ? 4 : 16;
        int chipGap = 12;
        int chipW = ((leftR - 20) - 32 - chipGap * (chipCols - 1)) / chipCols;
        int chipIdx = 0;
        if (zones != null) {
            for (int z = 0; z < zones.length() && chipIdx < chipMax; z++) {
                JSONObject zn = zones.optJSONObject(z);
                if (zn == null || zn.optBoolean("hidden", false)) continue;
                drawSensorChip(c, th, chipIdx++, chipCols, 32, chipTop, chipW, chipGap, zn.optString("name", "구역 " + (z + 1)), zn.optBoolean("detected", false));
            }
        }
        for (int hd = 0; hd < haDoors.size() && chipIdx < chipMax; hd++) {
            drawSensorChip(c, th, chipIdx++, chipCols, 32, chipTop, chipW, chipGap, haDoors.get(hd).name, haDoors.get(hd).open);
        }

        if (showVisitorPanel) {
            drawVisitorArchive(c, th, st, hits, pressedIdx, visitors, visitLen);
        }
    }

    private void drawSensorChip(Canvas c, WallpadTheme th, int idx, int cols, int startX, int startY, int scW, int gap, String name, boolean alert) {
        int col = idx % cols, row = idx / cols;
        int sl = startX + col * (scW + gap), stY = startY + row * 92, scH = 82;
        th.drawPill(c, sl, stY, sl + scW, stY + scH, alert ? th.bgCoral : th.bgPanel, 2, 2);
        th.fillPaint.setColor(alert ? th.accentCoral : th.accentEmerald);
        c.drawCircle(sl + 19f, stY + scH * 0.5f, 5f, th.fillPaint);
        th.strokePaint.setColor(th.ink); th.strokePaint.setStrokeWidth(2f);
        c.drawCircle(sl + 19f, stY + scH * 0.5f, 5f, th.strokePaint);
        th.drawEllipsized(c, name, sl + 32f, th.centerBaseline(stY + scH * 0.5f, th.setupText(14f, th.textPrimary, true, false, Paint.Align.LEFT)), scW - 120f, th.setupText(14f, th.textPrimary, true, false, Paint.Align.LEFT), false);
        th.drawComicBadgeRight(c, sl + scW - 12, stY + scH / 2 - 12, alert ? "열림" : "정상", alert ? th.bgCoral : th.badgeBg, alert ? th.accentCoral : th.accentEmerald, false);
    }

    private void drawVisitorArchive(Canvas c, WallpadTheme th, WallpadStateModel st, WallpadHitPool hits, int pressedIdx,
                                    JSONArray visitors, int visitLen) {
        int pageSize = 12;
        st.visitorTotalPages = Math.max(1, (int) Math.ceil(visitLen / (double) pageSize));
        if (st.visitorPage >= st.visitorTotalPages) st.visitorPage = st.visitorTotalPages - 1;
        int pageStart = st.visitorPage * pageSize;

        th.drawBox(c, 640, 82, 1908, 1068, th.bgPanel, 3, 4);
        th.drawComicTag(c, 660, 102, "방문자 출입 기록 (" + visitLen + "건)", th.bgOchre, th.ochreInk);
        th.drawComicButton(c, 1598, 98, 1682, 134, "새로고침", th.bgPanel, th.textPrimary, 13f, pressedIdx == hits.count, true);
        hits.add(1598, 98, 1682, 134, WallpadHitPool.KIND_NAMED_ACT, "rescan-visitors", null, 0, false, true, true);
        th.drawComicButton(c, 1690, 98, 1748, 134, "이전", th.bgPanel, th.textPrimary, 13f, pressedIdx == hits.count, true);
        hits.add(1690, 98, 1748, 134, WallpadHitPool.KIND_VPAGE, null, null, -1, false, true, true);
        c.drawText((st.visitorPage + 1) + "/" + st.visitorTotalPages, 1786f, th.centerBaseline(116f, th.setupText(14f, th.textPrimary, true, true, Paint.Align.CENTER)), th.setupText(14f, th.textPrimary, true, true, Paint.Align.CENTER));
        th.drawComicButton(c, 1824, 98, 1888, 134, "다음", th.bgPanel, th.textPrimary, 13f, pressedIdx == hits.count, true);
        hits.add(1824, 98, 1888, 134, WallpadHitPool.KIND_VPAGE, null, null, 1, false, true, true);

        JSONObject latestV = (visitors != null && visitLen > 0) ? visitors.optJSONObject(0) : null;
        th.drawBox(c, 660, 152, 1888, 232, th.bgSky, 2, 0);
        c.drawText("가장 최근 방문", 680f, 180f, th.setupText(13f, th.textPrimary, true, false, Paint.Align.LEFT));
        c.drawText(latestV != null ? (latestV.optString("location", "") + " · " + latestV.optString("timestamp", "")) : "기록 없음",
                680f, 212f, th.setupText(21f, th.textPrimary, true, true, Paint.Align.LEFT));
        if (st.hasNativeVendorHome()) {
            th.drawComicButton(c, 1712, 170, 1868, 214, "방문자 보안 앨범", th.bgPanel, th.textPrimary, 14f, pressedIdx == hits.count, false);
            hits.add(1712, 170, 1868, 214, WallpadHitPool.KIND_LAUNCH_APP, "com.commax.pxdsamplegallery", null, 0, false, true, false);
        }

        int vcW = 609, vcH = 123, vcGap = 10;
        for (int ti = 0; ti < pageSize; ti++) {
            int vl = 660 + (ti % 2) * (vcW + vcGap), vt = 248 + (ti / 2) * (vcH + vcGap);
            JSONObject vObj = (visitors != null && (pageStart + ti) < visitLen) ? visitors.optJSONObject(pageStart + ti) : null;
            th.drawBox(c, vl, vt, vl + vcW, vt + vcH, th.bgPanelAlt, 2, 0);
            if (vObj == null) {
                c.drawText("기록 없음", vl + 18f, th.centerBaseline(vt + vcH * 0.5f, th.setupText(13f, th.textMuted, false, false, Paint.Align.LEFT)), th.setupText(13f, th.textMuted, false, false, Paint.Align.LEFT));
            } else {
                String locCode = vObj.optString("locationCode", "");
                int bEnd = th.drawComicBadgeLeft(c, vl + 16, vt + vcH / 2 - 12, vObj.optString("location", ""),
                        "lobby".equals(locCode) ? th.bgSky : th.badgeBg, "lobby".equals(locCode) ? th.accentSky : th.accentEmerald, false);
                c.drawText("#" + (pageStart + ti + 1) + " 호출 기록", bEnd + 10f, th.centerBaseline(vt + vcH * 0.5f, th.setupText(14f, th.textPrimary, true, true, Paint.Align.LEFT)), th.setupText(14f, th.textPrimary, true, true, Paint.Align.LEFT));
                String ts = vObj.optString("timestamp", "");
                c.drawText(ts.length() >= 16 ? ts.substring(5, 16) : ts, vl + vcW - 16f, th.centerBaseline(vt + vcH * 0.5f, th.setupText(14f, th.textSecondary, true, true, Paint.Align.RIGHT)), th.setupText(14f, th.textSecondary, true, true, Paint.Align.RIGHT));
            }
        }
    }

    // ==================== TAB 5: DYNAMIC APPLIANCES & ENERGY ====================
    public void drawEnergyTab(Canvas c, WallpadTheme th, NativeArtCache art, NativeIcons icons,
                              WallpadStateModel st, WallpadHitPool hits, int pressedIdx) {
        th.drawPaperBg(c, 0, 82, 1920, 1080);
        JSONObject pam = st.pamObj();
        List<WallpadStateModel.OutletItem> outlets = st.buildOutlets();
        List<WallpadStateModel.HaApplianceItem> apps = st.buildHaAppliances();
        st.regOutlets.clear(); st.regOutlets.addAll(outlets);
        st.regAppliances.clear(); st.regAppliances.addAll(apps);

        double pamTotalW = pam != null ? pam.optDouble("totalPowerW", 0.0) : 0.0;
        int outletsOn = pam != null ? pam.optInt("outletsOn", 0) : 0;
        double wholeW = st.getWholePowerW();

        th.drawBox(c, 12, 82, 1908, 152, th.bgSky, 3, 4);
        icons.drawPlug(c, 46f, 117f, 24f, th);
        int pTagR = th.drawComicTag(c, 68, 103, "실시간 전력 · 가전", th.bgPanel, th.textPrimary);
        c.drawText(WallpadStateModel.formatNum(wholeW) + " W", pTagR + 16f, th.centerBaseline(117f, th.setupText(28f, th.textPrimary, true, true, Paint.Align.LEFT)), th.setupText(28f, th.textPrimary, true, true, Paint.Align.LEFT));
        c.drawText("콘센트 " + outletsOn + "개 켜짐 · " + WallpadStateModel.formatNum(pamTotalW) + " W", pTagR + 148f, th.centerBaseline(117f, th.setupText(15f, th.textSecondary, false, true, Paint.Align.LEFT)), th.setupText(15f, th.textSecondary, false, true, Paint.Align.LEFT));
        if (!outlets.isEmpty()) {
            th.drawComicButton(c, 1736, 99, 1888, 135, "콘센트 " + outlets.size() + "구 관리 ›", th.bgOchre, th.ochreInk, 13f, pressedIdx == hits.count, true);
            hits.add(1736, 99, 1888, 135, WallpadHitPool.KIND_NAMED_ACT, "open-outlets", null, 0, true, true, true);
        }

        JSONObject eds = st.optObj(st.optObj(st.snapshot, "edsCctv"), "eds");
        boolean hasEds = eds != null && eds.optBoolean("available", false);
        int contentTop = 166;
        int contentBottom = hasEds ? 906 : 1068;
        int totalW = 1896; // 12 .. 1908
        int totalH = contentBottom - contentTop;
        int gap = 16;

        if (!apps.isEmpty()) {
            st.changeAppliancePage(0, apps.size());
            int pages = WallpadStateModel.appliancePageCount(apps.size());
            if (pages > 1) {
                if (st.appliancePage > 0) {
                    th.drawComicButton(c, 1310, 94, 1420, 140, "‹ 이전", th.bgPanel, th.textPrimary, 15f, pressedIdx == hits.count, true);
                    hits.add(1310, 94, 1420, 140, WallpadHitPool.KIND_NAMED_ACT, "apps-prev", null, 0, false, true, true);
                }
                c.drawText((st.appliancePage + 1) + " / " + pages, 1480, 123, th.setupText(18f, th.textPrimary, true, true, Paint.Align.CENTER));
                if (st.appliancePage + 1 < pages) {
                    th.drawComicButton(c, 1540, 94, 1650, 140, "다음 ›", th.bgPanel, th.textPrimary, 15f, pressedIdx == hits.count, true);
                    hits.add(1540, 94, 1650, 140, WallpadHitPool.KIND_NAMED_ACT, "apps-next", null, 0, false, true, true);
                }
            }
            int start = st.appliancePage * WallpadStateModel.APPLIANCES_PER_PAGE;
            int maxApps = Math.min(WallpadStateModel.APPLIANCES_PER_PAGE, apps.size() - start);
            int rows = maxApps <= 3 ? 1 : 2;
            int row1Cols = maxApps <= 3 ? maxApps : (maxApps == 4 ? 2 : 3);
            int row2Cols = maxApps - row1Cols;
            int rowH = (totalH - gap * (rows - 1)) / rows;

            for (int i = 0; i < maxApps; i++) {
                WallpadStateModel.HaApplianceItem ap = apps.get(start + i);
                int row = i < row1Cols ? 0 : 1;
                int col = row == 0 ? i : (i - row1Cols);
                int colsInRow = row == 0 ? row1Cols : Math.max(1, row2Cols);
                int aw = (totalW - gap * (colsInRow - 1)) / colsInRow;
                int al = 12 + col * (aw + gap);
                int ar = (col == colsInRow - 1) ? 1908 : (al + aw);
                int at = contentTop + row * (rowH + gap);
                int ab = (row == rows - 1) ? contentBottom : (at + rowH);
                int ah = ab - at;

                String cardAsset = resolveApplianceCardAsset(ap);
                drawBakedPanelBg(c, art, th, al, at, ar, ab, ap.active ? th.bgSky : th.bgPanel, cardAsset,
                        ap.active ? NativeArtCache.VARIANT_RUNNING : NativeArtCache.VARIANT_DEFAULT, 3, 4);
                String category = applianceCategory(ap);
                if (cardAsset == null) {
                    applianceIcons.draw(c, category, al + aw * 0.72f, at + ah * 0.46f,
                            Math.min(aw * 0.42f, ah * 0.53f), th, icons, ap.active);
                }
                String name = ap.name.length() > 24 ? ap.name.substring(0, 23) + "…" : ap.name;
                th.drawComicTag(c, al + 22, at + 20, name, ap.active ? th.bgOchre : th.bgPanelAlt, th.textPrimary);
                String statusBadge = ap.displayState;
                th.drawComicBadgeRight(c, ar - 22, at + 20, category,
                        ap.active ? th.bgOchre : th.badgeBg, ap.active ? th.ochreInk : th.textSecondary, false);

                float stateY = Math.round(at + ah * 0.48f);
                th.drawEllipsized(c, statusBadge, al + 24f, stateY, aw * 0.46f, th.setupText(ah >= 420 ? 40f : 32f, th.textPrimary, true, true, Paint.Align.LEFT), false);
                if (ap.batteryLevel >= 0) {
                    int barY = Math.round(at + ah * 0.58f);
                    th.drawTrackBar(c, al + 24, barY, ar - 24, barY + 12, ap.batteryLevel, WallpadTheme.TRACK_EMERALD);
                    c.drawText("배터리 " + ap.batteryLevel + "%", al + 24f, barY + 34f,
                            th.setupText(14f, th.textSecondary, true, true, Paint.Align.LEFT));
                }
                if (ap.controllable) {
                    String btnTxt = "vacuum".equals(ap.domain) ? (ap.active ? "충전 복귀" : "청소 시작") : ("전원 " + (ap.active ? "끄기" : "켜기"));
                    th.drawComicButton(c, al + 22, ab - 64, ar - 22, ab - 20, btnTxt,
                            ap.active ? th.bgOchre : th.bgPanel, ap.active ? th.ochreInk : th.textPrimary, 15f, pressedIdx == hits.count, false);
                    hits.add(al + 22, ab - 64, ar - 22, ab - 20, WallpadHitPool.KIND_HA_APPLIANCE_TOGGLE, ap.entityId, ap.domain, start + i, false, true, false);
                }
            }
            if (hasEds) {
                drawEdsSummaryBar(c, th, eds, 12, 920, 1908, 1068);
            }
        } else if (!outlets.isEmpty()) {
            int count = Math.min(12, outlets.size());
            int cols = count <= 2 ? count : (count <= 4 ? 2 : (count <= 6 ? 3 : 4));
            int rows = (count + cols - 1) / cols;
            int ow = (totalW - gap * (cols - 1)) / cols;
            int oh = Math.min(260, (totalH - gap * (rows - 1)) / rows);
            for (int o = 0; o < count; o++) {
                WallpadStateModel.OutletItem out = outlets.get(o);
                int col = o % cols, row = o / cols;
                int ol = 12 + col * (ow + gap), ot = contentTop + row * (oh + gap);
                int or = (col == cols - 1) ? 1908 : (ol + ow);
                th.drawBox(c, ol, ot, or, ot + oh, out.on ? th.bgSky : th.bgPanel, 3, 3);
                c.drawText(out.name, ol + 18f, ot + 44f, th.setupText(18f, th.textPrimary, true, false, Paint.Align.LEFT));
                c.drawText(WallpadStateModel.formatNum(out.watts) + " W", ol + 18f, ot + 104f, th.setupText(32f, th.textPrimary, true, true, Paint.Align.LEFT));
                th.drawComicBadgeRight(c, or - 18, ot + 22, out.on ? "ON" : "OFF", out.on ? th.bgOchre : th.badgeBg, th.textPrimary, false);
                hits.add(ol, ot, or, ot + oh, WallpadHitPool.KIND_OUTLET, null, null, o, false, true, true);
            }
            if (hasEds) {
                drawEdsSummaryBar(c, th, eds, 12, 920, 1908, 1068);
            }
        }
    }

    public static String applianceCategory(WallpadStateModel.HaApplianceItem ap) {
        if (ap == null) return "가전";
        String domain = ap.domain == null ? "" : ap.domain;
        String key = (ap.name + " " + ap.entityId).toLowerCase(Locale.US);
        if ("vacuum".equals(domain)) return "로봇청소기";
        if (key.contains("식기") || key.contains("식세기") || key.contains("dishwasher") || key.contains("dish_washer")) return "식기세척기";
        if (key.contains("음식물") || key.contains("음쓰") || key.contains("disposer") || key.contains("food_waste")) return "음식물처리기";
        if (key.contains("냉장") || key.contains("냉동") || key.contains("김치") || key.contains("fridge") || key.contains("refrigerator") || key.contains("freezer")) return "냉장·냉동";
        if (key.contains("건조기") || key.contains("dryer")) return "건조기";
        if (key.contains("세탁기") || key.contains("washer") || key.contains("washing_machine") || key.contains("laundry_machine")) return "세탁기";
        if (key.contains("vacuum") || key.contains("roborock") || key.contains("dreame") || key.contains("청소기") || key.contains("로청")) return "청소기";
        if (key.contains("침대") || key.contains("매트") || key.contains("bed_mat") || key.contains("electric_mat") || key.contains("장판")) return "침대·매트";
        if (key.contains("커튼") || key.contains("블라인드") || key.contains("curtain") || key.contains("blind")) return "커튼·블라인드";
        if (key.contains("책상") || key.contains("desk")) return "책상";
        if (key.contains("소파") || key.contains("리클라이너") || key.contains("sofa") || key.contains("recliner")) return "소파";
        if (key.contains("제습") || key.contains("dehumidifier")) return "제습기";
        if (key.contains("가습") || "humidifier".equals(domain)) return "가습기";
        if (key.contains("청정") || key.contains("air_purifier") || key.contains("air_cleaner")) return "공기청정기";
        if (key.contains("환기") || key.contains("ventilation")) return "환기";
        if ("water_heater".equals(domain) || key.contains("온수기")) return "온수기";
        if (key.contains("히터") || key.contains("heater")) return "난방";
        if (key.contains("오븐") || key.contains("oven")) return "오븐";
        if (key.contains("전자레인지") || key.contains("microwave")) return "전자레인지";
        if (key.contains("커피") || key.contains("coffee")) return "커피머신";
        if (key.contains("밥솥") || key.contains("rice_cooker")) return "밥솥";
        switch (domain) {
            case "cover": return "전동 개폐";
            case "light": return "조명";
            case "fan": return "팬";
            case "media_player": return "미디어";
            case "climate": return "냉난방";
            case "lawn_mower": return "잔디깎이";
            case "valve": return "밸브";
            case "binary_sensor": case "sensor": return "센서";
            case "switch": return "스위치";
            default: return "가전";
        }
    }

    public static String resolveApplianceCardAsset(WallpadStateModel.HaApplianceItem ap) {
        switch (applianceCategory(ap)) {
            case "로봇청소기": case "청소기": return "card_vacuum.webp";
            case "음식물처리기": return "card_disposer.webp";
            case "건조기": return "card_dryer.webp";
            case "세탁기": return "card_washer.webp";
            case "냉장·냉동": return "card_fridge.webp";
            case "침대·매트": return "card_bed_mat.webp";
            case "커튼·블라인드": return "card_curtain.webp";
            case "난방": case "온수기": return "card_heating.webp";
            case "환기": case "팬": case "공기청정기": return "card_ventilation.webp";
            case "제습기": case "가습기": return "card_indoor_air.webp";
            default: return null;
        }
    }

    private void drawEdsSummaryBar(Canvas c, WallpadTheme th, JSONObject eds, int l, int t, int r, int b) {
        th.drawBox(c, l, t, r, b, th.bgPanelAlt, 3, 4);
        th.drawComicTag(c, l + 22, t + 20, "월간 원격검침 (EDS)", th.bgOchre, th.ochreInk);
        String summary = "전기 " + eds.optString("elecMonth", "-") + "   ·   수도 " + eds.optString("waterMonth", "-") + "   ·   가스 " + eds.optString("gasMonth", "-");
        c.drawText(summary, (l + r) * 0.5f, th.centerBaseline((t + b) * 0.5f + 12f, th.setupText(24f, th.textPrimary, true, true, Paint.Align.CENTER)), th.setupText(24f, th.textPrimary, true, true, Paint.Align.CENTER));
    }

    // ==================== STANDBY & SLEEP OVERLAYS ====================
    public void drawStandbyOverlay(Canvas c, WallpadTheme th, WallpadStateModel st, WallpadHitPool hits) {
        drawStandbyOverlay(c, th, st, hits, null);
    }

    public void drawStandbyOverlay(Canvas c, WallpadTheme th, WallpadStateModel st, WallpadHitPool hits, Bitmap customHeroBmp) {
        if (customHeroBmp != null && !customHeroBmp.isRecycled()) {
            drawCenterCropBitmap(c, customHeroBmp, 0, 0, 1920, 1080, th.bmpPaint);
        }
        WallpadStateModel.WeatherSummary w = st.getWeatherSummary();
        WallpadStateModel.WeatherFx fx = st.resolveWeatherFx(st.effTheme);
        JSONObject air = st.optObj(st.pamObj(), "airQuality");
        JSONObject gas = st.optObj(st.pamObj(), "gas");
        boolean hasGas = st.hasGasValve();
        boolean gasLocked = !hasGas || gas.optBoolean("locked", true);
        boolean hasAir = st.hasAirQuality();
        WallpadStateModel.DoorAlertInfo doors = st.getDoorAlertInfo();
        JSONObject ev = st.elevObj();

        String resTxt = (!w.cond.isEmpty() ? w.cond : "발코니") + " · 구름 " + fx.cloudPct + "% · " + fx.bearingKo + " " + WallpadStateModel.formatNum(fx.windMs) + " m/s";
        Paint capP = th.setupText(15f, th.ochreInk, false, true, Paint.Align.LEFT);
        th.drawBox(c, 32, 24, 32 + Math.round(capP.measureText(resTxt)) + 32, 62, th.bgOchre, 2, 3);
        c.drawText(resTxt, 48f, th.centerBaseline(43f, capP), capP);

        int rightX = 1888;
        int co2 = air != null ? air.optInt("co2", 0) : 0;
        if (hasAir && co2 >= 1200) rightX = th.drawComicBadgeRight(c, rightX, 28, "환기 권장 · CO₂ " + co2, th.bgCoral, th.accentCoral, true) - 8;
        if (hasGas && !gasLocked) rightX = th.drawComicBadgeRight(c, rightX, 28, "가스밸브 열림", th.bgCoral, th.accentCoral, false) - 8;
        if (doors.anyHaDoorOpen) th.drawComicBadgeRight(c, rightX, 28, doors.firstOpenDoorName + " 열림", th.bgCoral, th.accentCoral, false);

        cal.setTimeInMillis(System.currentTimeMillis());
        int hr = cal.get(Calendar.HOUR_OF_DAY), mn = cal.get(Calendar.MINUTE);
        int bucket = hr * 6 + (mn / 10);
        st.lastShiftBucket = bucket;
        int dx = ((bucket % 3) - 1) * 10, dy = ((bucket / 3) % 2 == 0) ? 5 : -5;

        String dateTag = (cal.get(Calendar.MONTH) + 1) + "월 " + cal.get(Calendar.DAY_OF_MONTH) + "일 " + WallpadStateModel.WEEKDAYS_KO[cal.get(Calendar.DAY_OF_WEEK) - 1] + "요일";
        Paint dtP = th.setupText(17f, th.ochreInk, false, false, Paint.Align.CENTER);
        int dw = Math.round(dtP.measureText(dateTag)) + 44;
        th.drawBox(c, 960 - dw / 2 + dx, 112 + dy, 960 + dw / 2 + dx, 152 + dy, th.bgOchre, 3, 4);
        c.drawText(dateTag, 960f + dx, th.centerBaseline(132f + dy, dtP), dtP);
        String hhmm = (hr < 10 ? "0" : "") + hr + ":" + (mn < 10 ? "0" : "") + mn;
        th.drawOutlinedClock(c, hhmm, 960f + dx, 338f + dy, 188f, Paint.Align.CENTER, 18f, 8f, 8f);

        StringBuilder mSb = new StringBuilder(w.label);
        if (hasAir) {
            String inT = (air != null && air.has("temp")) ? WallpadStateModel.formatNum(air.optDouble("temp", 0)) : "--";
            String inH = (air != null && air.has("humidity")) ? String.valueOf(air.optInt("humidity", 0)) : "--";
            mSb.append("   |   실내 ").append(inT).append("° · ").append(inH).append("%");
            if (co2 > 0) mSb.append("   |   CO₂ ").append(co2);
        }
        if (st.hasElevator()) {
            String evF = ev != null ? ev.optString("floorLabel", "--") : "--";
            mSb.append("   |   E/V ").append(evF);
        }
        String metrics = mSb.toString();
        Paint mP = th.setupText(14f, th.textPrimary, true, true, Paint.Align.CENTER);
        int mw = Math.min(1780, Math.round(mP.measureText(metrics)) + 44);
        th.drawBox(c, 960 - mw / 2, 1028, 960 + mw / 2, 1066, th.heroCaptionBg, 2, 3);
        c.drawText(metrics, 960f, th.centerBaseline(1047f, mP), mP);
        hits.add(0, 0, 1920, 1080, WallpadHitPool.KIND_WAKE_STANDBY, null, null, 0, true, false, false);
    }

    public void drawSleepOverlay(Canvas c, WallpadTheme th, NativeArtCache art, NativeIcons icons,
                                 WallpadStateModel st, WallpadHitPool hits) {
        c.drawColor(WallpadTheme.SLEEP_BG);
        if (!"screen_off".equals(st.getSleepModePref())) {
            cal.setTimeInMillis(System.currentTimeMillis());
            int hr = cal.get(Calendar.HOUR_OF_DAY), mn = cal.get(Calendar.MINUTE);
            int bucket = hr * 6 + (mn / 10);
            st.lastSleepShiftBucket = bucket;
            int dx = ((bucket % 5) - 2) * 8, dy = ((bucket / 5) % 3 - 1) * 8;
            icons.drawSleepEmblem(c, 960f + dx, 360f + dy);
            String hhmm = (hr < 10 ? "0" : "") + hr + ":" + (mn < 10 ? "0" : "") + mn;
            c.drawText(hhmm, 960f + dx, 514f + dy, th.setupText(138f, WallpadTheme.SLEEP_TIME, true, true, Paint.Align.CENTER));
            String dateStr = (cal.get(Calendar.MONTH) + 1) + "월 " + cal.get(Calendar.DAY_OF_MONTH) + "일 " + WallpadStateModel.WEEKDAYS_KO[cal.get(Calendar.DAY_OF_WEEK) - 1] + "요일";
            c.drawText(dateStr, 960f + dx, 566f + dy, th.setupText(20f, WallpadTheme.SLEEP_META, false, false, Paint.Align.CENTER));
        }
        hits.add(0, 0, 1920, 1080, WallpadHitPool.KIND_WAKE_SLEEP, null, null, 0, true, false, false);
    }
}
