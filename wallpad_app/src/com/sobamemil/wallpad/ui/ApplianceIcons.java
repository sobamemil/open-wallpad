package com.sobamemil.wallpad.ui;

import android.graphics.Canvas;
import android.graphics.Paint;

/** Small vector illustrations for cards without a bundled background. */
final class ApplianceIcons {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private void box(Canvas canvas, float x, float y, float w, float h, float radius, int color) {
        paint.setColor(0xff142134);
        canvas.drawRoundRect(x, y, x + w, y + h, radius, radius, paint);
        paint.setColor(color);
        canvas.drawRoundRect(x + 2, y + 2, x + w - 2, y + h - 2, Math.max(0, radius - 2), Math.max(0, radius - 2), paint);
    }

    void draw(Canvas c, String category, float cx, float cy, float size, WallpadTheme th, NativeIcons icons, boolean active) {
        if (th.hideDefaultArt) return;
        c.save();
        c.translate(cx, cy);
        c.scale(size / 120f, size / 120f);
        int cream = 0xfffff3d9, sky = 0xff99c7da, gold = 0xfff6ba52, teal = 0xff55958c, dark = 0xff314861;
        paint.setColor(th.bgPanelAlt);
        c.drawCircle(0, 0, 58, paint);
        switch (category) {
            case "소파":
                box(c, -39, -28, 78, 52, 11, teal);
                box(c, -34, 19, 9, 14, 2, gold);
                box(c, 25, 19, 9, 14, 2, gold);
                box(c, -35, -23, 34, 31, 7, sky);
                box(c, 1, -23, 34, 31, 7, sky);
                box(c, -39, 3, 78, 22, 6, teal);
                box(c, -47, -9, 15, 34, 6, sky);
                box(c, 32, -9, 15, 34, 6, sky);
                break;
            case "책상":
                box(c, -36, 3, 8, 33, 2, cream);
                box(c, 28, 3, 8, 33, 2, cream);
                box(c, 6, 4, 29, 14, 2, teal);
                box(c, -46, -3, 92, 10, 3, gold);
                box(c, -17, -16, 7, 14, 2, cream);
                box(c, -32, -32, 38, 24, 3, sky);
                break;
            case "미디어":
                box(c, -6, 17, 12, 14, 2, cream);
                box(c, -22, 28, 44, 6, 3, gold);
                box(c, -45, -30, 90, 54, 6, dark);
                box(c, -40, -25, 80, 44, 3, sky);
                box(c, -10, -13, 7, 20, 3, cream);
                box(c, 3, -13, 7, 20, 3, cream);
                break;
            case "식기세척기": case "오븐": case "전자레인지":
                box(c, -34, -38, 68, 77, 5, cream);
                box(c, -29, -33, 58, 12, 3, dark);
                box(c, 12, -31, 14, 8, 3, gold);
                box(c, -28, -16, 56, 48, 3, sky);
                if ("식기세척기".equals(category)) {
                    for (int x = -22; x <= 10; x += 10) box(c, x, -10, 14, 32, 7, cream);
                }
                box(c, -25, 16, 50, 7, 2, dark);
                break;
            case "조명": icons.drawBulb(c, 0, 0, 74, active, th); break;
            case "전동 개폐": icons.drawDoor(c, 0, 0, 74, th); break;
            default: icons.drawPlug(c, 0, 0, 72, th);
        }
        c.restore();
    }
}
