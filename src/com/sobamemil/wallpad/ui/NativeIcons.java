package com.sobamemil.wallpad.ui;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;

/**
 * Crisp zero-allocation vector Ligne Claire icons for Canvas rendering.
 */
public final class NativeIcons {
    private static final float[][] BULB_RAYS = {
            {22, 2, 22, 6}, {10, 6, 13, 9}, {34, 6, 31, 9},
            {6, 16, 10, 17}, {38, 16, 34, 17}
    };
    private static final int BULB_PAD = 6;

    private final Paint fillP = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokeP = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint spriteP = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Path path = new Path();
    private final RectF rf = new RectF();
    private final Bitmap[] bulbSprites = new Bitmap[8];

    public NativeIcons() {
        fillP.setStyle(Paint.Style.FILL);
        strokeP.setStyle(Paint.Style.STROKE);
        strokeP.setStrokeCap(Paint.Cap.ROUND);
        strokeP.setStrokeJoin(Paint.Join.ROUND);
    }

    public void drawBulb(Canvas c, float cx, float cy, float size, boolean on, WallpadTheme th) {
        if (size == 44f || size == 36f) {
            int slot = (size == 44f ? 0 : 1) * 4 + (th.isNight ? 2 : 0) + (on ? 1 : 0);
            Bitmap bmp = bulbSprites[slot];
            if (bmp == null || bmp.isRecycled()) {
                int dim = Math.round(size) + BULB_PAD * 2;
                bmp = Bitmap.createBitmap(dim, dim, Bitmap.Config.ARGB_8888);
                Canvas sc = new Canvas(bmp);
                float center = BULB_PAD + size * 0.5f;
                drawBulbUncached(sc, center, center, size, on, th);
                bulbSprites[slot] = bmp;
            }
            c.drawBitmap(bmp, cx - size * 0.5f - BULB_PAD, cy - size * 0.5f - BULB_PAD, spriteP);
            return;
        }
        drawBulbUncached(c, cx, cy, size, on, th);
    }

    private void drawBulbUncached(Canvas c, float cx, float cy, float size, boolean on, WallpadTheme th) {
        float s = size / 44f;
        strokeP.setColor(th.ink);
        strokeP.setStrokeWidth(Math.max(2f, 2.6f * s));
        if (on) {
            for (int i = 0; i < BULB_RAYS.length; i++) {
                c.drawLine(cx + (BULB_RAYS[i][0] - 22f) * s, cy + (BULB_RAYS[i][1] - 22f) * s,
                        cx + (BULB_RAYS[i][2] - 22f) * s, cy + (BULB_RAYS[i][3] - 22f) * s, strokeP);
            }
        }
        float left = cx - 22f * s;
        float top = cy - 22f * s;
        path.reset();
        path.moveTo(left + 16f * s, top + 30f * s);
        path.lineTo(left + 16f * s, top + 25f * s);
        path.cubicTo(left + 13f * s, top + 22f * s, left + 12f * s, top + 16f * s, left + 15f * s, top + 12f * s);
        path.cubicTo(left + 19f * s, top + 8f * s, left + 25f * s, top + 8f * s, left + 29f * s, top + 12f * s);
        path.cubicTo(left + 32f * s, top + 16f * s, left + 31f * s, top + 22f * s, left + 28f * s, top + 25f * s);
        path.lineTo(left + 28f * s, top + 30f * s);
        path.close();

        fillP.setColor(on ? 0xFFFDE047 : th.bulbOffFill);
        c.drawPath(path, fillP);
        c.drawPath(path, strokeP);

        rf.set(left + 16f * s, top + 30f * s, left + 28f * s, top + 36f * s);
        fillP.setColor(on ? 0xFFD97706 : th.bulbCapFill);
        c.drawRoundRect(rf, 2f * s, 2f * s, fillP);
        c.drawRoundRect(rf, 2f * s, 2f * s, strokeP);
    }

    public void drawPlug(Canvas c, float cx, float cy, float size, WallpadTheme th) {
        float s = size / 24f;
        float l = cx - 12f * s;
        float t = cy - 12f * s;
        strokeP.setColor(th.ink);
        strokeP.setStrokeWidth(2f * s);
        // Two top prongs
        c.drawLine(l + 9f * s, t + 2.5f * s, l + 9f * s, t + 7f * s, strokeP);
        c.drawLine(l + 15f * s, t + 2.5f * s, l + 15f * s, t + 7f * s, strokeP);
        // Bottom cord tail
        c.drawLine(l + 12f * s, t + 18f * s, l + 12f * s, t + 22f * s, strokeP);
        // Yellow plug body (cute Ligne Claire shield shape)
        path.reset();
        path.moveTo(l + 6f * s, t + 7f * s);
        path.lineTo(l + 18f * s, t + 7f * s);
        path.lineTo(l + 18f * s, t + 12f * s);
        path.cubicTo(l + 18f * s, t + 16.5f * s, l + 14.5f * s, t + 18.5f * s, l + 12f * s, t + 18.5f * s);
        path.cubicTo(l + 9.5f * s, t + 18.5f * s, l + 6f * s, t + 16.5f * s, l + 6f * s, t + 12f * s);
        path.close();
        fillP.setColor(0xFFFDE047);
        c.drawPath(path, fillP);
        c.drawPath(path, strokeP);
        // Tiny lightning bolt inside plug
        path.reset();
        path.moveTo(l + 13f * s, t + 9.2f * s);
        path.lineTo(l + 10.2f * s, t + 13f * s);
        path.lineTo(l + 12.2f * s, t + 13f * s);
        path.lineTo(l + 11f * s, t + 16.2f * s);
        path.lineTo(l + 13.8f * s, t + 12.2f * s);
        path.lineTo(l + 11.8f * s, t + 12.2f * s);
        path.close();
        fillP.setColor(th.ink);
        c.drawPath(path, fillP);
    }

    public void drawSun(Canvas c, float cx, float cy, float size, WallpadTheme th) {
        float s = size / 24f;
        strokeP.setColor(th.ink);
        strokeP.setStrokeWidth(2.2f * s);
        fillP.setColor(0xFFFDE047);
        c.drawCircle(cx, cy, 5f * s, fillP);
        c.drawCircle(cx, cy, 5f * s, strokeP);
        c.drawLine(cx, cy - 10f * s, cx, cy - 8f * s, strokeP);
        c.drawLine(cx, cy + 8f * s, cx, cy + 10f * s, strokeP);
        c.drawLine(cx - 10f * s, cy, cx - 8f * s, cy, strokeP);
        c.drawLine(cx + 8f * s, cy, cx + 10f * s, cy, strokeP);
    }

    public void drawMoon(Canvas c, float cx, float cy, float size, WallpadTheme th) {
        float s = size / 24f;
        float l = cx - 12f * s;
        float t = cy - 12f * s;
        path.reset();
        rf.set(l + 4f * s, t + 3f * s, l + 20f * s, t + 21f * s);
        path.moveTo(l + 20f * s, t + 15f * s);
        path.quadTo(l + 19f * s, t + 21f * s, l + 12f * s, t + 21f * s);
        path.cubicTo(l + 6f * s, t + 21f * s, l + 4f * s, t + 16f * s, l + 4f * s, t + 12f * s);
        path.cubicTo(l + 4f * s, t + 6f * s, l + 8f * s, t + 3f * s, l + 12f * s, t + 3f * s);
        path.cubicTo(l + 10f * s, t + 8f * s, l + 14f * s, t + 14f * s, l + 20f * s, t + 15f * s);
        path.close();
        fillP.setColor(0xFFFDE047);
        strokeP.setColor(th.ink);
        strokeP.setStrokeWidth(2f * s);
        c.drawPath(path, fillP);
        c.drawPath(path, strokeP);
    }

    public void drawAutoTheme(Canvas c, float cx, float cy, float size, WallpadTheme th) {
        float r = size * 0.38f;
        fillP.setColor(th.bgOchre);
        c.drawCircle(cx, cy, r, fillP);
        rf.set(cx - r, cy - r, cx + r, cy + r);
        fillP.setColor(th.ink);
        c.drawArc(rf, -90f, 180f, true, fillP);
        strokeP.setColor(th.ink);
        strokeP.setStrokeWidth(Math.max(1.8f, size * 0.1f));
        c.drawCircle(cx, cy, r, strokeP);
    }

    public void drawShield(Canvas c, float cx, float cy, float size, WallpadTheme th) {
        float s = size / 24f;
        float l = cx - 12f * s;
        float t = cy - 12f * s;
        path.reset();
        path.moveTo(l + 12f * s, t + 2f * s);
        path.lineTo(l + 4f * s, t + 5.5f * s);
        path.lineTo(l + 4f * s, t + 11.5f * s);
        path.cubicTo(l + 4f * s, t + 16.5f * s, l + 7.5f * s, t + 20.5f * s, l + 12f * s, t + 22f * s);
        path.cubicTo(l + 16.5f * s, t + 20.5f * s, l + 20f * s, t + 16.5f * s, l + 20f * s, t + 11.5f * s);
        path.lineTo(l + 20f * s, t + 5.5f * s);
        path.close();
        fillP.setColor(0xFFDCFCE7);
        strokeP.setColor(th.ink);
        strokeP.setStrokeWidth(2.1f * s);
        c.drawPath(path, fillP);
        c.drawPath(path, strokeP);
        strokeP.setColor(0xFF15803D);
        path.reset();
        path.moveTo(l + 8.5f * s, t + 12f * s);
        path.lineTo(l + 11f * s, t + 14.5f * s);
        path.lineTo(l + 16f * s, t + 9.5f * s);
        c.drawPath(path, strokeP);
    }

    public void drawDoor(Canvas c, float cx, float cy, float size, WallpadTheme th) {
        float s = size / 24f;
        float l = cx - 12f * s;
        float t = cy - 12f * s;
        rf.set(l + 5f * s, t + 2f * s, l + 19f * s, t + 22f * s);
        fillP.setColor(0xFFFDE68A);
        c.drawRect(rf, fillP);
        strokeP.setColor(th.ink);
        strokeP.setStrokeWidth(2f * s);
        c.drawRect(rf, strokeP);
        fillP.setColor(th.ink);
        c.drawCircle(l + 15.5f * s, t + 12.5f * s, 1.5f * s, fillP);
    }

    public void drawLock(Canvas c, float cx, float cy, float size, boolean danger, WallpadTheme th) {
        float s = size / 24f;
        float l = cx - 12f * s;
        float t = cy - 12f * s;
        strokeP.setColor(th.ink);
        strokeP.setStrokeWidth(2f * s);
        path.reset();
        path.moveTo(l + 8f * s, t + 11f * s);
        path.lineTo(l + 8f * s, t + 7.5f * s);
        rf.set(l + 8f * s, t + 3.5f * s, l + 16f * s, t + 11.5f * s);
        path.arcTo(rf, 180f, 180f);
        path.lineTo(l + 16f * s, t + 11f * s);
        c.drawPath(path, strokeP);

        rf.set(l + 5f * s, t + 11f * s, l + 19f * s, t + 21f * s);
        fillP.setColor(danger ? 0xFFFCA5A5 : 0xFFE2E8F0);
        c.drawRoundRect(rf, 2f * s, 2f * s, fillP);
        c.drawRoundRect(rf, 2f * s, 2f * s, strokeP);
        fillP.setColor(th.ink);
        c.drawCircle(l + 12f * s, t + 15.8f * s, 1.5f * s, fillP);
    }

    public void drawFan(Canvas c, float cx, float cy, float size, boolean on, WallpadTheme th) {
        float r = size * 0.42f;
        fillP.setColor(on ? 0xFFD1FAE5 : 0xFFE7E5E4);
        c.drawCircle(cx, cy, r, fillP);
        strokeP.setColor(th.ink);
        strokeP.setStrokeWidth(Math.max(2f, size * 0.08f));
        c.drawCircle(cx, cy, r, strokeP);
        fillP.setColor(on ? th.accentEmerald : th.textMuted);
        for (int a = 0; a < 3; a++) {
            float ang = (float) Math.toRadians(a * 120f - 30f);
            float bx = cx + (float) Math.cos(ang) * (r * 0.45f);
            float by = cy + (float) Math.sin(ang) * (r * 0.45f);
            c.drawCircle(bx, by, r * 0.25f, fillP);
        }
        fillP.setColor(th.ink);
        c.drawCircle(cx, cy, r * 0.18f, fillP);
    }

    public void drawBell(Canvas c, float cx, float cy, float size, WallpadTheme th) {
        float s = size / 24f;
        float l = cx - 12f * s;
        float t = cy - 12f * s;
        path.reset();
        path.moveTo(l + 6f * s, t + 16f * s);
        path.lineTo(l + 7.5f * s, t + 10f * s);
        path.cubicTo(l + 7.5f * s, t + 6f * s, l + 16.5f * s, t + 6f * s, l + 16.5f * s, t + 10f * s);
        path.lineTo(l + 18f * s, t + 16f * s);
        path.close();
        fillP.setColor(th.bgOchre);
        strokeP.setColor(th.ink);
        strokeP.setStrokeWidth(2f * s);
        c.drawPath(path, fillP);
        c.drawPath(path, strokeP);
        c.drawLine(l + 4f * s, t + 16f * s, l + 20f * s, t + 16f * s, strokeP);
        fillP.setColor(th.ink);
        c.drawCircle(l + 12f * s, t + 18.5f * s, 2f * s, fillP);
    }

    public void drawWeatherCond(Canvas c, String condKey, float cx, float cy, float size, WallpadTheme th) {
        String k = condKey != null ? condKey : "partly";
        float s = size / 28f;
        strokeP.setColor(th.ink);
        strokeP.setStrokeWidth(1.8f * s);
        if ("sun".equals(k)) {
            fillP.setColor(0xFFFACC15);
            c.drawCircle(cx, cy, 6.5f * s, fillP);
            c.drawCircle(cx, cy, 6.5f * s, strokeP);
        } else if ("moon".equals(k)) {
            drawMoon(c, cx, cy, size * 0.9f, th);
        } else if ("rain".equals(k)) {
            drawCloudShape(c, cx, cy - 3f * s, s, th.badgeBg, th.ink);
            strokeP.setColor(th.accentSky);
            c.drawLine(cx - 4f * s, cy + 5f * s, cx - 6f * s, cy + 10f * s, strokeP);
            c.drawLine(cx + 1f * s, cy + 5f * s, cx - 1f * s, cy + 10f * s, strokeP);
            c.drawLine(cx + 6f * s, cy + 5f * s, cx + 4f * s, cy + 10f * s, strokeP);
        } else if ("snow".equals(k)) {
            drawCloudShape(c, cx, cy - 3f * s, s, th.badgeBg, th.ink);
            fillP.setColor(th.accentSky);
            c.drawCircle(cx - 4f * s, cy + 8f * s, 1.7f * s, fillP);
            c.drawCircle(cx + 1f * s, cy + 8f * s, 1.7f * s, fillP);
            c.drawCircle(cx + 6f * s, cy + 8f * s, 1.7f * s, fillP);
        } else {
            drawCloudShape(c, cx, cy, s, th.badgeBg, th.ink);
        }
    }

    private void drawCloudShape(Canvas c, float cx, float cy, float s, int fill, int ink) {
        fillP.setColor(fill);
        strokeP.setColor(ink);
        strokeP.setStrokeWidth(1.8f * s);
        c.drawCircle(cx - 4.5f * s, cy + 0.5f * s, 4.5f * s, fillP);
        c.drawCircle(cx + 1f * s, cy - 2f * s, 5.5f * s, fillP);
        c.drawCircle(cx + 6f * s, cy + 1f * s, 4f * s, fillP);
        c.drawRect(cx - 5f * s, cy, cx + 6f * s, cy + 5f * s, fillP);
        rf.set(cx - 9f * s, cy - 4f * s, cx + 10f * s, cy + 5f * s);
        c.drawRoundRect(rf, 4f * s, 4f * s, strokeP);
    }

    public void drawSleepEmblem(Canvas c, float cx, float cy) {
        // Warm dim crescent moon + Eiffel silhouette matching V10 midnight emblem
        float left = cx - 43f;
        float top = cy - 24f;
        fillP.setColor(0x94C9A24D);
        rf.set(left + 12f, top + 12f, left + 34f, top + 34f);
        c.drawCircle(left + 23f, top + 23f, 10f, fillP);
        fillP.setColor(WallpadTheme.SLEEP_BG);
        c.drawCircle(left + 27f, top + 20f, 8.5f, fillP);

        strokeP.setColor(0xADC9A24D);
        strokeP.setStrokeWidth(1.6f);
        path.reset();
        path.moveTo(left + 62f, top + 5f);
        path.lineTo(left + 60f, top + 17f);
        path.lineTo(left + 56f, top + 29f);
        path.lineTo(left + 48f, top + 42f);
        path.lineTo(left + 54f, top + 42f);
        path.quadTo(left + 62f, top + 33f, left + 70f, top + 42f);
        path.lineTo(left + 76f, top + 42f);
        path.lineTo(left + 68f, top + 29f);
        path.lineTo(left + 64f, top + 17f);
        path.close();
        c.drawPath(path, strokeP);
        c.drawLine(left + 55f, top + 28f, left + 69f, top + 28f, strokeP);
        fillP.setColor(0xC7E6C36A);
        c.drawCircle(left + 62f, top + 4f, 1.5f, fillP);
    }
}
