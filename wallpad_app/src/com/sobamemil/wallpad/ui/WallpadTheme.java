package com.sobamemil.wallpad.ui;

import android.content.res.AssetManager;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;

import com.sobamemil.wallpad.Config;
import com.sobamemil.wallpad.ThemePackManager;

import java.util.Map;

/**
 * Ligne Claire day/night palette tokens, bundled Pretendard typography,
 * and zero-allocation Canvas drawing primitives. Supports custom ThemePack overrides.
 */
public final class WallpadTheme {
    public boolean isNight = false;
    public String activePackId = Config.DEFAULT_THEME_PACK;
    public boolean hideDefaultArt = false;
    public int themeBorderWidth = 3;
    public int themeShadowOffset = 3;
    private ThemePackManager.ThemePack activePack = null;

    // Color palette (updated on theme flip)
    public int ink;
    public int shadowInk;
    public int bgCanvas;
    public int bgPanel;
    public int bgPanelAlt;
    public int bgInset;
    public int bgOnAmber;
    public int bgOchre;
    public int ochreInk;
    public int bgSage;
    public int bgSky;
    public int bgCoral;
    public int textPrimary;
    public int textSecondary;
    public int textMuted;
    public int accentAmber;
    public int accentEmerald;
    public int accentSky;
    public int accentCoral;
    public int bulbOffFill;
    public int bulbCapFill;
    public int badgeBg;
    public int heroCaptionBg;
    public int lightOnTop;
    public int lightOnBot;
    public int toastWarnBg;

    // Track colors
    public static final int TRACK_SKY = 0xFF38BDF8;
    public static final int TRACK_EMERALD = 0xFF34D399;
    public static final int TRACK_CORAL = 0xFFFB7185;
    public static final int TRACK_OCHRE = 0xFFF7DF75;
    public static final int NAV_AMBER_DOT = 0xFFF59E0B;
    public static final int NAV_CORAL_DOT = 0xFFEA580C;
    public static final int NAV_SKY_DOT = 0xFF0284C7;
    public static final int CONN_GREEN = 0xFF22C55E;
    public static final int CONN_WARN = 0xFFEA580C;
    public static final int WHITE = 0xFFFFFFFF;
    public static final int SLEEP_BG = 0xFF04060B;
    public static final int SLEEP_TIME = 0xFF8C7444;
    public static final int SLEEP_META = 0xFF5E5035;

    // Fonts
    public final Typeface tfRegular;
    public final Typeface tfBold;
    public final Typeface tfExtraBold;

    // Reusable pre-allocated Paints & Rects (never allocate inside onDraw)
    public final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    public final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    // Text paints use pixel-snapped glyph positioning with full FreeType hinting for crisp edges at 1920x1080.
    public final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    public final Paint numPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint chromePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint chromeNumPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    public final Paint clockShadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    public final Paint clockStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    public final Paint clockFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    public final Paint gradPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    public final Paint bmpPaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
    private final Paint paperBgPaint = new Paint();
    private final BitmapShader dayPaperShader;
    private final BitmapShader nightPaperShader;
    private Bitmap customPaperTile = null;
    private BitmapShader customPaperShader = null;

    private final Typeface[] cachedPaintTf = new Typeface[4];
    private final float[] cachedPaintSize = new float[4];
    private final int[] cachedPaintColor = new int[4];
    private final Paint.Align[] cachedPaintAlign = new Paint.Align[4];

    private static final int FM_CAP = 32;
    private final Typeface[] fmTf = new Typeface[FM_CAP];
    private final float[] fmSize = new float[FM_CAP];
    private final float[] fmCenterOff = new float[FM_CAP];
    private final float[] fmTopOff = new float[FM_CAP];
    private int fmCount = 0;

    public final Rect tmpRect = new Rect();
    public final Rect tmpRect2 = new Rect();
    public final RectF tmpRectF = new RectF();
    public final Paint.FontMetrics tmpFm = new Paint.FontMetrics();

    private final Shader[] cachedGrads = new Shader[4];
    private final int[] cachedGradWidth = new int[4];
    private final int[] cachedGradHeight = new int[4];
    private final boolean[] cachedGradNight = new boolean[4];
    private int cachedGradNext = 0;

    public WallpadTheme(AssetManager assets) {
        tfRegular = loadFont(assets, "fonts/Pretendard-Regular.otf", Typeface.SANS_SERIF);
        tfBold = loadFont(assets, "fonts/Pretendard-Bold.otf", Typeface.DEFAULT_BOLD);
        tfExtraBold = loadFont(assets, "fonts/Pretendard-ExtraBold.otf", tfBold);

        fillPaint.setStyle(Paint.Style.FILL);
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeJoin(Paint.Join.MITER);

        textPaint.setTypeface(tfBold);
        numPaint.setTypeface(tfBold);
        numPaint.setFontFeatureSettings("tnum");
        chromePaint.setTypeface(tfBold);
        chromeNumPaint.setTypeface(tfBold);
        chromeNumPaint.setFontFeatureSettings("tnum");
        enableCrispText(textPaint);
        enableCrispText(numPaint);
        enableCrispText(chromePaint);
        enableCrispText(chromeNumPaint);
        enableCrispText(clockShadowPaint);
        enableCrispText(clockStrokePaint);
        enableCrispText(clockFillPaint);
        cachedPaintTf[0] = tfBold;
        cachedPaintTf[1] = tfBold;
        cachedPaintTf[2] = tfBold;
        cachedPaintTf[3] = tfBold;

        clockShadowPaint.setTypeface(tfExtraBold);
        clockShadowPaint.setStyle(Paint.Style.FILL);
        clockShadowPaint.setFontFeatureSettings("tnum");

        clockStrokePaint.setTypeface(tfExtraBold);
        clockStrokePaint.setStyle(Paint.Style.STROKE);
        clockStrokePaint.setStrokeJoin(Paint.Join.ROUND);
        clockStrokePaint.setStrokeCap(Paint.Cap.ROUND);
        clockStrokePaint.setFontFeatureSettings("tnum");

        clockFillPaint.setTypeface(tfExtraBold);
        clockFillPaint.setStyle(Paint.Style.FILL);
        clockFillPaint.setColor(WHITE);
        clockFillPaint.setFontFeatureSettings("tnum");

        dayPaperShader = buildPaperTile(0xFFFAF6EB, 0xFFE8DFCB);
        nightPaperShader = buildPaperTile(0xFF141B2D, 0xFF1E2944);

        setNight(false);
    }

    private static Bitmap buildPaperBitmap(int base, int dot) {
        Bitmap tile = Bitmap.createBitmap(16, 16, Bitmap.Config.RGB_565);
        tile.eraseColor(base);
        for (int dy = 0; dy < 2; dy++) {
            for (int dx = 0; dx < 2; dx++) {
                tile.setPixel(3 + dx, 3 + dy, dot);
                tile.setPixel(11 + dx, 11 + dy, dot);
            }
        }
        return tile;
    }

    private static BitmapShader buildPaperTile(int base, int dot) {
        return new BitmapShader(buildPaperBitmap(base, dot), Shader.TileMode.REPEAT, Shader.TileMode.REPEAT);
    }

    public void recycleCustomPaperTile() {
        customPaperShader = null;
        if (customPaperTile != null) {
            if (!customPaperTile.isRecycled()) customPaperTile.recycle();
            customPaperTile = null;
        }
    }

    public void drawPaperBg(Canvas c, int l, int t, int r, int b) {
        c.drawRect(l, t, r, b, paperBgPaint);
    }

    private static Typeface loadFont(AssetManager assets, String path, Typeface fallback) {
        try {
            Typeface tf = Typeface.createFromAsset(assets, path);
            return tf != null ? tf : fallback;
        } catch (Exception e) {
            return fallback;
        }
    }

    public void setNight(boolean night) {
        applyThemePack(this.activePack, night);
    }

    public void applyThemePack(ThemePackManager.ThemePack pack, boolean night) {
        this.isNight = night;
        this.activePack = pack;
        applyBuiltInPalette(night);
        if (pack == null) {
            activePackId = Config.DEFAULT_THEME_PACK;
            hideDefaultArt = false;
            themeBorderWidth = 3;
            themeShadowOffset = 3;
            recycleCustomPaperTile();
            paperBgPaint.setShader(night ? nightPaperShader : dayPaperShader);
        } else {
            activePackId = pack.id;
            hideDefaultArt = pack.hideDefaultArt;
            themeBorderWidth = pack.borderWidth;
            themeShadowOffset = pack.shadowOffset;
            Map<String, String> t = night ? pack.nightHex : pack.dayHex;
            ink = ThemePackManager.parseHexColor(t.get("ink"), ink);
            shadowInk = ThemePackManager.parseHexColor(t.get("shadowInk"), shadowInk);
            bgCanvas = ThemePackManager.parseHexColor(t.get("bgCanvas"), bgCanvas);
            bgPanel = ThemePackManager.parseHexColor(t.get("bgPanel"), bgPanel);
            bgPanelAlt = ThemePackManager.parseHexColor(t.get("bgPanelAlt"), bgPanelAlt);
            bgInset = ThemePackManager.parseHexColor(t.get("bgInset"), bgInset);
            bgOnAmber = ThemePackManager.parseHexColor(t.get("bgOnAmber"), bgOnAmber);
            bgOchre = ThemePackManager.parseHexColor(t.get("bgOchre"), bgOchre);
            ochreInk = ThemePackManager.parseHexColor(t.get("ochreInk"), ochreInk);
            bgSage = ThemePackManager.parseHexColor(t.get("bgSage"), bgSage);
            bgSky = ThemePackManager.parseHexColor(t.get("bgSky"), bgSky);
            bgCoral = ThemePackManager.parseHexColor(t.get("bgCoral"), bgCoral);
            textPrimary = ThemePackManager.parseHexColor(t.get("textPrimary"), textPrimary);
            textSecondary = ThemePackManager.parseHexColor(t.get("textSecondary"), textSecondary);
            textMuted = ThemePackManager.parseHexColor(t.get("textMuted"), textMuted);
            accentAmber = ThemePackManager.parseHexColor(t.get("accentAmber"), accentAmber);
            accentEmerald = ThemePackManager.parseHexColor(t.get("accentEmerald"), accentEmerald);
            accentSky = ThemePackManager.parseHexColor(t.get("accentSky"), accentSky);
            accentCoral = ThemePackManager.parseHexColor(t.get("accentCoral"), accentCoral);
            bulbOffFill = ThemePackManager.parseHexColor(t.get("bulbOffFill"), bulbOffFill);
            bulbCapFill = ThemePackManager.parseHexColor(t.get("bulbCapFill"), bulbCapFill);
            badgeBg = ThemePackManager.parseHexColor(t.get("badgeBg"), badgeBg);
            heroCaptionBg = ThemePackManager.parseHexColor(t.get("heroCaptionBg"), heroCaptionBg);
            lightOnTop = ThemePackManager.parseHexColor(t.get("lightOnTop"), lightOnTop);
            lightOnBot = ThemePackManager.parseHexColor(t.get("lightOnBot"), lightOnBot);
            toastWarnBg = ThemePackManager.parseHexColor(t.get("toastWarnBg"), toastWarnBg);
            int paperDot = ThemePackManager.parseHexColor(t.get("paperDot"), bgCanvas);
            recycleCustomPaperTile();
            customPaperTile = buildPaperBitmap(bgCanvas, paperDot);
            customPaperShader = new BitmapShader(customPaperTile, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT);
            paperBgPaint.setShader(customPaperShader);
        }
        clockShadowPaint.setColor(shadowInk);
        clockStrokePaint.setColor(ink);
        for (int i = 0; i < cachedGrads.length; i++) {
            cachedGrads[i] = null;
        }
        recycleClockSprites();
    }

    private void applyBuiltInPalette(boolean night) {
        if (night) {
            ink = 0xFF070A12;
            shadowInk = 0xFF05070D;
            bgCanvas = 0xFF141B2D;
            bgPanel = 0xFF1F2A44;
            bgPanelAlt = 0xFF283454;
            bgInset = 0xFF182136;
            bgOnAmber = 0xFF3B301B;
            bgOchre = 0xFFE6B84C;
            ochreInk = 0xFF171410;
            bgSage = 0xFF1D3835;
            bgSky = 0xFF213656;
            bgCoral = 0xFF482428;
            textPrimary = 0xFFF5F1E2;
            textSecondary = 0xFFC6D0E8;
            textMuted = 0xFF8E9BBD;
            accentAmber = 0xFFF5C84B;
            accentEmerald = 0xFF56C689;
            accentSky = 0xFF70B5F0;
            accentCoral = 0xFFF28264;
            bulbOffFill = 0xFF2B3654;
            bulbCapFill = 0xFF4A5678;
            badgeBg = 0xFF182136;
            heroCaptionBg = 0xEB182136;
            lightOnTop = 0xFF4B3C1B;
            lightOnBot = 0xFF2D2312;
            toastWarnBg = 0xFF7F1D1D;
        } else {
            ink = 0xFF1C1917;
            shadowInk = 0xFF1C1917;
            bgCanvas = 0xFFFAF6EB;
            bgPanel = 0xFFFFFFFF;
            bgPanelAlt = 0xFFF3EFE2;
            bgInset = 0xFFF6F2E6;
            bgOnAmber = 0xFFFFF5B8;
            bgOchre = 0xFFF7DF75;
            ochreInk = 0xFF1C1917;
            bgSage = 0xFFE9F5E1;
            bgSky = 0xFFD8EEFA;
            bgCoral = 0xFFFCD9CC;
            textPrimary = 0xFF1C1917;
            textSecondary = 0xFF4B4640;
            textMuted = 0xFF706A60;
            accentAmber = 0xFFE5A910;
            accentEmerald = 0xFF2E7D32;
            accentSky = 0xFF1565C0;
            accentCoral = 0xFFB93815;
            bulbOffFill = 0xFFFFFFFF;
            bulbCapFill = 0xFFD6D3D1;
            badgeBg = 0xFFFFFFFF;
            heroCaptionBg = 0xF0FFFFFF;
            lightOnTop = 0xFFFFFDF0;
            lightOnBot = 0xFFFAE078;
            toastWarnBg = 0xFF991B1B;
        }
    }

    private static void enableCrispText(Paint p) {
        p.setSubpixelText(false);
        p.setHinting(Paint.HINTING_ON);
        p.setFilterBitmap(false);
    }

    private Paint applyTextPaint(Paint p, int slot, Typeface tf, float px, int color, Paint.Align align) {
        if (cachedPaintTf[slot] != tf) {
            cachedPaintTf[slot] = tf;
            p.setTypeface(tf);
        }
        if (cachedPaintSize[slot] != px) {
            cachedPaintSize[slot] = px;
            p.setTextSize(px);
        }
        if (cachedPaintColor[slot] != color) {
            cachedPaintColor[slot] = color;
            p.setColor(color);
        }
        if (cachedPaintAlign[slot] != align) {
            cachedPaintAlign[slot] = align;
            p.setTextAlign(align);
        }
        return p;
    }

    private Paint setupChromeText(float px, int color, boolean tabularNums, Paint.Align align) {
        return applyTextPaint(tabularNums ? chromeNumPaint : chromePaint,
                tabularNums ? 3 : 2, tfBold, px, color, align);
    }

    public Paint setupText(float px, int color, boolean extraBold, boolean tabularNums, Paint.Align align) {
        return applyTextPaint(tabularNums ? numPaint : textPaint,
                tabularNums ? 1 : 0, extraBold ? tfExtraBold : tfBold, px, color, align);
    }

    public Paint setupRegular(float px, int color, boolean tabularNums, Paint.Align align) {
        return applyTextPaint(tabularNums ? numPaint : textPaint,
                tabularNums ? 1 : 0, tfRegular, px, color, align);
    }

    private int ensureFontMetricsSlot(Paint p) {
        Typeface tf;
        float sz;
        if (p == textPaint) { tf = cachedPaintTf[0]; sz = cachedPaintSize[0]; }
        else if (p == numPaint) { tf = cachedPaintTf[1]; sz = cachedPaintSize[1]; }
        else if (p == chromePaint) { tf = cachedPaintTf[2]; sz = cachedPaintSize[2]; }
        else if (p == chromeNumPaint) { tf = cachedPaintTf[3]; sz = cachedPaintSize[3]; }
        else { tf = p.getTypeface(); sz = p.getTextSize(); }

        for (int i = 0; i < fmCount; i++) {
            if (fmTf[i] == tf && fmSize[i] == sz) return i;
        }
        p.getFontMetrics(tmpFm);
        float cOff = -(tmpFm.ascent + tmpFm.descent) * 0.5f;
        float tOff = -tmpFm.ascent;
        int slot = fmCount < FM_CAP ? fmCount++ : (FM_CAP - 1);
        fmTf[slot] = tf;
        fmSize[slot] = sz;
        fmCenterOff[slot] = cOff;
        fmTopOff[slot] = tOff;
        return slot;
    }

    public float centerBaseline(float centerY, Paint p) {
        return centerY + fmCenterOff[ensureFontMetricsSlot(p)];
    }

    public float topBaseline(float topY, Paint p) {
        return topY + fmTopOff[ensureFontMetricsSlot(p)];
    }

    public void drawLShadow(Canvas c, int l, int t, int r, int b, int shadowPx) {
        if (shadowPx <= 0) return;
        fillPaint.setColor(shadowInk);
        if ((r - l) >= shadowPx && (b - t) >= shadowPx) {
            c.drawRect(r, t + shadowPx, r + shadowPx, b + shadowPx, fillPaint);
            c.drawRect(l + shadowPx, b, r, b + shadowPx, fillPaint);
        } else {
            c.drawRect(l + shadowPx, t + shadowPx, r + shadowPx, b + shadowPx, fillPaint);
        }
    }

    public void drawBox(Canvas c, int l, int t, int r, int b, int fillColor, int borderPx, int shadowPx) {
        if (shadowPx > 0) {
            if ((fillColor >>> 24) == 0xFF) {
                drawLShadow(c, l, t, r, b, shadowPx);
            } else {
                fillPaint.setColor(shadowInk);
                c.drawRect(l + shadowPx, t + shadowPx, r + shadowPx, b + shadowPx, fillPaint);
            }
        }
        if (fillColor != 0) {
            fillPaint.setColor(fillColor);
            c.drawRect(l, t, r, b, fillPaint);
        }
        if (borderPx > 0) {
            float half = borderPx * 0.5f;
            strokePaint.setColor(ink);
            strokePaint.setStrokeWidth(borderPx);
            c.drawRect(l + half, t + half, r - half, b - half, strokePaint);
        }
    }

    public void drawComicButton(Canvas c, int l, int t, int r, int b, String label, int bgColor,
                                int textColor, float textSize, boolean pressed, boolean small) {
        int shadow = small ? 2 : 3;
        int dx = pressed ? shadow : 0;
        int dy = pressed ? shadow : 0;
        int dl = l + dx;
        int dt = t + dy;
        int dr = r + dx;
        int db = b + dy;
        int border = small ? 2 : 3;
        drawBox(c, dl, dt, dr, db, bgColor, border, pressed ? 0 : shadow);
        if (label != null && !label.isEmpty()) {
            Paint p = setupChromeText(textSize, textColor, false, Paint.Align.CENTER);
            drawEllipsized(c, label, (dl + dr) * 0.5f, centerBaseline((dt + db) * 0.5f, p), (dr - dl) - 12f, p, true);
        }
    }

    public void drawLightTileBackground(Canvas c, int l, int t, int r, int b, boolean on, boolean pressed) {
        int shadow = 4;
        int off = pressed ? 3 : 0;
        int dl = l + off;
        int dt = t + off;
        int dr = r + off;
        int db = b + off;
        int sh = pressed ? 1 : shadow;
        drawLShadow(c, dl, dt, dr, db, sh);

        if (on) {
            int h = Math.max(1, db - dt);
            Shader found = null;
            for (int gi = 0; gi < 4; gi++) {
                if (cachedGrads[gi] != null && cachedGradWidth[gi] == dr - dl && cachedGradHeight[gi] == h && cachedGradNight[gi] == isNight) {
                    found = cachedGrads[gi];
                    break;
                }
            }
            if (found == null) {
                int mid = isNight ? 0xFF3B301B : 0xFFFFF5B8;
                found = new LinearGradient(
                        0f, 0f, (dr - dl) * 0.42f, h,
                        new int[]{lightOnTop, mid, lightOnBot},
                        new float[]{0f, 0.58f, 1f},
                        Shader.TileMode.CLAMP);
                int slot = cachedGradNext;
                cachedGradNext = (cachedGradNext + 1) & 3;
                cachedGrads[slot] = found;
                cachedGradWidth[slot] = dr - dl;
                cachedGradHeight[slot] = h;
                cachedGradNight[slot] = isNight;
            }
            gradPaint.setShader(found);
            c.save();
            c.translate(dl, dt);
            c.drawRect(0, 0, dr - dl, h, gradPaint);
            c.restore();
        } else {
            fillPaint.setColor(bgPanelAlt);
            c.drawRect(dl, dt, dr, db, fillPaint);
        }

        strokePaint.setColor(ink);
        strokePaint.setStrokeWidth(3f);
        c.drawRect(dl + 1.5f, dt + 1.5f, dr - 1.5f, db - 1.5f, strokePaint);
    }

    public int drawComicTag(Canvas c, int left, int top, String text, int bgColor, int textColor) {
        Paint p = setupChromeText(13f, textColor, false, Paint.Align.LEFT);
        int textW = Math.round(p.measureText(text != null ? text : ""));
        int w = textW + 22;
        int h = 28;
        drawBox(c, left, top, left + w, top + h, bgColor, 2, 2);
        c.drawText(text != null ? text : "", left + 11f, centerBaseline(top + h * 0.5f, p), p);
        return left + w;
    }

    public int drawComicBadgeRight(Canvas c, int right, int top, String text, int bgColor, int textColor, boolean tabular) {
        Paint p = setupChromeText(12f, textColor, tabular, Paint.Align.CENTER);
        int textW = Math.round(p.measureText(text != null ? text : ""));
        int w = textW + 20;
        int h = 25;
        int left = right - w;
        drawBox(c, left, top, right, top + h, bgColor, 2, 0);
        c.drawText(text != null ? text : "", left + w * 0.5f, centerBaseline(top + h * 0.5f, p), p);
        return left;
    }

    public int drawComicBadgeLeft(Canvas c, int left, int top, String text, int bgColor, int textColor, boolean tabular) {
        Paint p = setupChromeText(12f, textColor, tabular, Paint.Align.CENTER);
        int textW = Math.round(p.measureText(text != null ? text : ""));
        int w = textW + 20;
        int h = 25;
        drawBox(c, left, top, left + w, top + h, bgColor, 2, 0);
        c.drawText(text != null ? text : "", left + w * 0.5f, centerBaseline(top + h * 0.5f, p), p);
        return left + w;
    }

    public void drawPill(Canvas c, int l, int t, int r, int b, int fillColor, int borderPx, int shadowPx) {
        float rad = (b - t) * 0.5f;
        if (shadowPx > 0) {
            fillPaint.setColor(shadowInk);
            tmpRectF.set(l + shadowPx, t + shadowPx, r + shadowPx, b + shadowPx);
            c.drawRoundRect(tmpRectF, rad, rad, fillPaint);
        }
        fillPaint.setColor(fillColor);
        tmpRectF.set(l, t, r, b);
        c.drawRoundRect(tmpRectF, rad, rad, fillPaint);
        if (borderPx > 0) {
            float half = borderPx * 0.5f;
            strokePaint.setColor(ink);
            strokePaint.setStrokeWidth(borderPx);
            tmpRectF.set(l + half, t + half, r - half, b - half);
            c.drawRoundRect(tmpRectF, rad, rad, strokePaint);
        }
    }

    public void drawTrackBar(Canvas c, int l, int t, int r, int b, float pct, int fillColor) {
        fillPaint.setColor(bgInset);
        c.drawRect(l, t, r, b, fillPaint);
        float frac = Math.max(0f, Math.min(100f, pct)) / 100f;
        int innerW = Math.max(0, (r - l) - 4);
        int fillW = Math.round(innerW * frac);
        if (fillW > 0) {
            fillPaint.setColor(fillColor);
            c.drawRect(l + 2, t + 2, l + 2 + fillW, b - 2, fillPaint);
        }
        strokePaint.setColor(ink);
        strokePaint.setStrokeWidth(2f);
        c.drawRect(l + 1f, t + 1f, r - 1f, b - 1f, strokePaint);
    }

    private static final class ClockSprite {
        String text;
        float size, stroke, shadowX, shadowY;
        Bitmap bmp;
        Canvas canvas;
        int w;
        int h;
        int padL;
        float baselineY;
        float advW;
    }

    private final ClockSprite[] clockSprites = new ClockSprite[]{new ClockSprite(), new ClockSprite()};
    private final Paint clockSpritePaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint.FontMetrics tmpClockFm = new Paint.FontMetrics();

    public void recycleClockSprites() {
        for (int i = 0; i < clockSprites.length; i++) {
            ClockSprite cs = clockSprites[i];
            cs.text = null;
            cs.canvas = null;
            if (cs.bmp != null) {
                if (!cs.bmp.isRecycled()) cs.bmp.recycle();
                cs.bmp = null;
            }
        }
    }

    public void drawOutlinedClock(Canvas c, String text, float x, float baselineY, float sizePx,
                                  Paint.Align align, float strokeW, float shadowDx, float shadowDy) {
        if (text == null || text.isEmpty()) return;
        int slot = sizePx <= 140f ? 0 : 1;
        ClockSprite cs = clockSprites[slot];
        // Applying a palette already clears both sprites.
        if (!text.equals(cs.text) || sizePx != cs.size || strokeW != cs.stroke
                || shadowDx != cs.shadowX || shadowDy != cs.shadowY || cs.bmp == null || cs.bmp.isRecycled()) {
            clockShadowPaint.setTextSize(sizePx);
            clockShadowPaint.setTextAlign(Paint.Align.LEFT);
            clockStrokePaint.setTextSize(sizePx);
            clockStrokePaint.setTextAlign(Paint.Align.LEFT);
            clockStrokePaint.setStrokeWidth(strokeW);
            clockFillPaint.setTextSize(sizePx);
            clockFillPaint.setTextAlign(Paint.Align.LEFT);

            clockStrokePaint.getFontMetrics(tmpClockFm);
            clockFillPaint.getTextBounds(text, 0, text.length(), tmpRect);
            float advW = clockFillPaint.measureText(text);
            float topExtent = Math.max(-tmpClockFm.ascent, -tmpRect.top);
            float botExtent = Math.max(tmpClockFm.descent, tmpRect.bottom);

            float overhang = strokeW * 0.5f + 12f;
            int padL = (int) Math.ceil(overhang + Math.max(0f, -shadowDx) + Math.max(0f, -tmpRect.left));
            int padT = (int) Math.ceil(overhang + Math.max(0f, -shadowDy));
            int padR = (int) Math.ceil(overhang + Math.max(0f, shadowDx));
            int padB = (int) Math.ceil(overhang + Math.max(0f, shadowDy));

            int bmpW = Math.max(1, (int) Math.ceil(advW) + padL + padR);
            int bmpH = Math.max(1, (int) Math.ceil(topExtent + botExtent) + padT + padB);
            float bmpBaselineY = padT + topExtent;

            if (cs.bmp == null || cs.bmp.isRecycled() || cs.bmp.getWidth() != bmpW || cs.bmp.getHeight() != bmpH) {
                if (cs.bmp != null && !cs.bmp.isRecycled()) cs.bmp.recycle();
                cs.bmp = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888);
                cs.canvas = new Canvas(cs.bmp);
            } else {
                cs.bmp.eraseColor(0);
            }
            cs.canvas.drawText(text, padL + shadowDx, bmpBaselineY + shadowDy, clockShadowPaint);
            cs.canvas.drawText(text, padL, bmpBaselineY, clockStrokePaint);
            cs.canvas.drawText(text, padL, bmpBaselineY, clockFillPaint);
            cs.text = text;
            cs.size = sizePx;
            cs.stroke = strokeW;
            cs.shadowX = shadowDx;
            cs.shadowY = shadowDy;
            cs.w = bmpW;
            cs.h = bmpH;
            cs.padL = padL;
            cs.baselineY = bmpBaselineY;
            cs.advW = advW;
        }

        float drawX = x - cs.padL;
        if (align == Paint.Align.CENTER) {
            drawX = x - cs.advW * 0.5f - cs.padL;
        } else if (align == Paint.Align.RIGHT) {
            drawX = x - cs.advW - cs.padL;
        }
        c.drawBitmap(cs.bmp, Math.round(drawX), Math.round(baselineY - cs.baselineY), clockSpritePaint);
    }

    public void drawEllipsized(Canvas c, String s, float x, float baselineY, float maxW, Paint p, boolean centered) {
        if (s == null || s.isEmpty() || maxW <= 8f) return;
        float w = p.measureText(s);
        if (w <= maxW) {
            c.drawText(s, x, baselineY, p);
            return;
        }
        int len = s.length();
        while (len > 1 && p.measureText(s, 0, len) + 14f > maxW) {
            len--;
        }
        String clipped = s.substring(0, len) + "…";
        c.drawText(clipped, x, baselineY, p);
    }
}
