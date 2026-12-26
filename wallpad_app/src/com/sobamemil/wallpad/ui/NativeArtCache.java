package com.sobamemil.wallpad.ui;

import android.content.res.AssetManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Shader;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.util.LruCache;

import java.io.InputStream;
import java.util.HashSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Memory-bounded (13 MB) RGB_565 card and room-light illustration cache using 1:1 right-aligned
 * art strips for wide cards and 326px room tiles with dithered RGB_565 output.
 */
public final class NativeArtCache {
    public static final int VARIANT_DEFAULT = 0;
    public static final int VARIANT_SAGE = 1;
    public static final int VARIANT_RUNNING = 2;
    public static final int VARIANT_HEATING = 3;

    public static final class BakedCard {
        public final Bitmap bitmap;
        public final int offsetX;
        public final int artW;
        public final int artH;

        public BakedCard(Bitmap bitmap, int offsetX, int artW, int artH) {
            this.bitmap = bitmap;
            this.offsetX = offsetX;
            this.artW = artW;
            this.artH = artH;
        }
    }

    private static final int MAX_CARD_CACHE_BYTES = 9 * 1024 * 1024;
    private static final int MAX_LIGHT_CACHE_BYTES = 4 * 1024 * 1024;
    private static final int MAX_BAKED_WIDTH = 760;
    private static final int LIGHT_TILE_DIM = 326;
    private static final String[] LIGHT_ASSETS = {
            "light_living.webp", "light_stand.webp", "light_hallway.webp", "light_bedroom.webp",
            "light_office.webp", "light_kitchen.webp", "light_dining.webp", "light_laundry.webp"
    };

    private final AssetManager assets;
    private final LruCache<String, BakedCard> cardCache = new LruCache<String, BakedCard>(MAX_CARD_CACHE_BYTES) {
        @Override
        protected int sizeOf(String key, BakedCard value) {
            return (value != null && value.bitmap != null) ? value.bitmap.getByteCount() : 0;
        }
    };
    private final LruCache<String, Bitmap> lightCache = new LruCache<String, Bitmap>(MAX_LIGHT_CACHE_BYTES) {
        @Override
        protected int sizeOf(String key, Bitmap value) {
            return value != null ? value.getByteCount() : 0;
        }
    };

    private ExecutorService bgExec = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final HashSet<String> pending = new HashSet<>();
    private final Runnable onReady;
    private final AtomicInteger themeGen = new AtomicInteger(0);
    private final ColorMatrixColorFilter dayOffFilter = buildDimFilter(0.32f, 0.58f, 0.61f, 0.70f);
    private final ColorMatrixColorFilter nightOffFilter = buildDimFilter(0.25f, 0.30f, 0.34f, 0.45f);
    private Bitmap sleepNapCat = null;

    public NativeArtCache(AssetManager assets, Runnable onReady) {
        this.assets = assets;
        this.onReady = onReady;
    }

    public void attach() {
        if (bgExec.isShutdown()) bgExec = Executors.newSingleThreadExecutor();
    }

    public void detach() {
        bgExec.shutdownNow();
        trimMemory();
    }

    // Only UI misses use this queue. Prewarming already runs on the same worker.
    private void loadAsync(String key, java.util.concurrent.Callable<?> load) {
        if (bgExec.isShutdown() || !pending.add(key)) return;
        int generation = themeGen.get();
        bgExec.execute(() -> {
            if (generation != themeGen.get()) return;
            boolean loaded = false;
            try {
                loaded = load.call() != null;
            } catch (Exception failed) {
                android.util.Log.w("NativeArtCache", "Artwork unavailable", failed);
            }
            boolean ready = loaded;
            main.post(() -> {
                if (generation != themeGen.get()) return;
                pending.remove(key);
                if (ready) onReady.run();
            });
        });
    }

    private static ColorMatrixColorFilter buildDimFilter(float sat, float rScale, float gScale, float bScale) {
        ColorMatrix satCm = new ColorMatrix();
        satCm.setSaturation(sat);
        ColorMatrix scaleCm = new ColorMatrix(new float[]{
                rScale, 0, 0, 0, 0,
                0, gScale, 0, 0, 0,
                0, 0, bScale, 0, 0,
                0, 0, 0, 1, 0
        });
        satCm.postConcat(scaleCm);
        return new ColorMatrixColorFilter(satCm);
    }

    public BakedCard getBakedCard(String assetName, int slotW, int slotH, int baseColor, boolean isNight, int variant) {
        if (assetName == null || assetName.isEmpty() || slotW <= 8 || slotH <= 8) return null;
        String key = assetName + "|" + slotW + "x" + slotH + "|" + baseColor + "|" + (isNight ? 1 : 0) + "|" + variant;
        BakedCard cached = cardCache.get(key);
        if (cached != null && cached.bitmap != null && !cached.bitmap.isRecycled()) {
            return cached;
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            if (!pending.contains(key)) {
                loadAsync(key, () -> getBakedCard(assetName, slotW, slotH, baseColor, isNight, variant));
            }
            return null;
        }
        return bakeAndStore(key, assetName, slotW, slotH, baseColor, isNight);
    }

    private BakedCard bakeAndStore(String key, String assetName, int slotW, int slotH, int baseColor, boolean isNight) {
        Bitmap raw = decodeCardAsset(assetName);
        if (raw == null) return null;

        int rw = Math.max(1, raw.getWidth());
        int rh = Math.max(1, raw.getHeight());
        float scale = Math.max(slotW * 0.65f / rw, (float) slotH / rh);
        int drawW = Math.max(1, Math.round(rw * scale));
        int drawH = Math.max(1, Math.round(rh * scale));
        int artW = Math.min(slotW, drawW);
        int offsetX = Math.max(0, slotW - artW);
        int bw = Math.min(MAX_BAKED_WIDTH, artW);
        int bh = Math.max(1, Math.round(slotH * (bw / (float) artW)));

        float sx = bw / (float) artW;
        float sy = bh / (float) slotH;
        int scaledDrawW = Math.max(1, Math.round(drawW * sx));
        int scaledDrawH = Math.max(1, Math.round(drawH * sy));
        int dstLeft = bw - scaledDrawW;
        int dstTop = (bh - scaledDrawH) / 2;

        Bitmap out = Bitmap.createBitmap(bw, bh, Bitmap.Config.RGB_565);
        Canvas canvas = new Canvas(out);
        canvas.drawColor(baseColor);

        Paint bp = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
        canvas.drawBitmap(raw, new Rect(0, 0, rw, rh),
                new Rect(dstLeft, dstTop, dstLeft + scaledDrawW, dstTop + scaledDrawH), bp);
        raw.recycle();

        int rgb = baseColor & 0x00FFFFFF;
        int[] cols;
        float[] pos;
        if (offsetX > 0) {
            if (!isNight) {
                cols = new int[]{0xFF000000 | rgb, 0x88000000 | rgb, 0x18000000 | rgb, rgb};
                pos = new float[]{0f, 0.16f, 0.42f, 0.68f};
            } else {
                cols = new int[]{0xFF000000 | rgb, 0xA8000000 | rgb, 0x48000000 | rgb, 0x1C000000 | rgb};
                pos = new float[]{0f, 0.16f, 0.46f, 0.76f};
            }
        } else {
            if (!isNight) {
                cols = new int[]{0xB4000000 | rgb, 0x4C000000 | rgb, rgb};
                pos = new float[]{0f, 0.36f, 0.70f};
            } else {
                cols = new int[]{0xC8000000 | rgb, 0x6A000000 | rgb, 0x1C000000 | rgb};
                pos = new float[]{0f, 0.40f, 0.78f};
            }
        }

        Paint gp = new Paint(Paint.DITHER_FLAG);
        gp.setShader(new LinearGradient(0f, 0f, bw, 0f, cols, pos, Shader.TileMode.CLAMP));
        canvas.drawRect(0f, 0f, bw, bh, gp);

        BakedCard baked = new BakedCard(out, offsetX, artW, slotH);
        cardCache.put(key, baked);
        return baked;
    }

    private Bitmap decodeCardAsset(String assetName) {
        InputStream is = null;
        try {
            is = assets.open("ui/img/cards/" + assetName);
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            opts.inSampleSize = 1;
            opts.inScaled = false;
            return BitmapFactory.decodeStream(is, null, opts);
        } catch (Exception e) {
            return null;
        } finally {
            if (is != null) {
                try { is.close(); } catch (Exception ignored) {}
            }
        }
    }

    public Bitmap getBakedLightTile(String assetName, boolean on, boolean isNight) {
        if (assetName == null || assetName.isEmpty()) return null;
        String key = "lt|" + assetName + "|" + (on ? 1 : 0) + "|" + (isNight ? 1 : 0);
        Bitmap cached = lightCache.get(key);
        if (cached != null && !cached.isRecycled()) {
            return cached;
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            if (!pending.contains(key)) loadAsync(key, () -> getBakedLightTile(assetName, on, isNight));
            return null;
        }
        return bakeLightTileAndStore(key, assetName, on, isNight);
    }

    private Bitmap bakeLightTileAndStore(String key, String assetName, boolean on, boolean isNight) {
        InputStream is = null;
        Bitmap raw = null;
        try {
            is = assets.open("ui/img/lights/" + assetName);
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            opts.inSampleSize = 1;
            opts.inScaled = false;
            raw = BitmapFactory.decodeStream(is, null, opts);
        } catch (Exception e) {
            return null;
        } finally {
            if (is != null) {
                try { is.close(); } catch (Exception ignored) {}
            }
        }
        if (raw == null) return null;

        int w = Math.max(1, raw.getWidth());
        int h = Math.max(1, raw.getHeight());
        Bitmap out = Bitmap.createBitmap(LIGHT_TILE_DIM, LIGHT_TILE_DIM, Bitmap.Config.RGB_565);
        Canvas canvas = new Canvas(out);
        Paint p = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
        if (!on) {
            p.setColorFilter(isNight ? nightOffFilter : dayOffFilter);
        }
        canvas.drawBitmap(raw, new Rect(0, 0, w, h), new Rect(0, 0, LIGHT_TILE_DIM, LIGHT_TILE_DIM), p);
        raw.recycle();
        if (on) {
            canvas.drawColor(isNight ? 0x1CFFDF5A : 0x18FFDF5A);
        }
        lightCache.put(key, out);
        return out;
    }

    public void prewarmAllCardsAsync(final boolean isNight, final WallpadTheme th) {
        if (bgExec.isShutdown()) return;
        pending.clear();
        final int gen = themeGen.incrementAndGet();
        final int panelBg = th.bgPanel;
        final int panelAlt = th.bgPanelAlt;
        final int sageBg = th.bgSage;
        final int skyBg = th.bgSky;
        bgExec.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
                } catch (Exception ignored) {}

                // Stage 1: Home essentials + room lights
                if (themeGen.get() != gen) return;
                getBakedCard("card_elevator.webp", 381, 300, panelBg, isNight, VARIANT_DEFAULT);
                if (themeGen.get() != gen) return;
                getBakedCard("card_gas_door.webp", 381, 300, panelBg, isNight, VARIANT_DEFAULT);
                if (themeGen.get() != gen) return;
                getBakedCard("card_indoor_air.webp", 361, 240, sageBg, isNight, VARIANT_SAGE);
                if (themeGen.get() != gen) return;
                getBakedCard("card_curtain.webp", 347, 240, panelBg, isNight, VARIANT_DEFAULT);
                if (themeGen.get() != gen) return;
                getBakedCard("card_power_house.webp", 334, 240, panelAlt, isNight, VARIANT_DEFAULT);

                for (int i = 0; i < LIGHT_ASSETS.length; i++) {
                    if (themeGen.get() != gen) return;
                    getBakedLightTile(LIGHT_ASSETS[i], false, isNight);
                    if (themeGen.get() != gen) return;
                    getBakedLightTile(LIGHT_ASSETS[i], true, isNight);
                }

                // Stage 2: Staged prewarm of Tabs 2-5 so first switches never stall
                if (themeGen.get() != gen) return;
                getBakedCard("card_curtain.webp", 714, 280, panelBg, isNight, VARIANT_DEFAULT);
                if (themeGen.get() != gen) return;
                getBakedCard("card_heating.webp", 456, 339, panelBg, isNight, VARIANT_DEFAULT);
                if (themeGen.get() != gen) return;
                getBakedCard("card_bed_mat.webp", 296, 535, panelAlt, isNight, VARIANT_DEFAULT);
                if (themeGen.get() != gen) return;
                getBakedCard("card_ventilation.webp", 615, 619, panelAlt, isNight, VARIANT_DEFAULT);
                if (themeGen.get() != gen) return;
                getBakedCard("card_ventilation.webp", 575, 413, panelBg, isNight, VARIANT_DEFAULT);
                if (themeGen.get() != gen) return;
                getBakedCard("card_indoor_air.webp", 585, 619, sageBg, isNight, VARIANT_SAGE);
                if (themeGen.get() != gen) return;
                getBakedCard("card_lobby_door.webp", 273, 118, skyBg, isNight, VARIANT_RUNNING);
                if (themeGen.get() != gen) return;
                getBakedCard("card_front_door.webp", 273, 118, panelAlt, isNight, VARIANT_DEFAULT);
                if (themeGen.get() != gen) return;
                getBakedCard("card_washer.webp", 615, 504, panelBg, isNight, VARIANT_DEFAULT);
                if (themeGen.get() != gen) return;
                getBakedCard("card_dryer.webp", 615, 504, panelBg, isNight, VARIANT_DEFAULT);
                if (themeGen.get() != gen) return;
                getBakedCard("card_vacuum.webp", 615, 504, panelBg, isNight, VARIANT_DEFAULT);
                if (themeGen.get() != gen) return;
                getBakedCard("card_fridge.webp", 1076, 370, panelBg, isNight, VARIANT_DEFAULT);
                if (themeGen.get() != gen) return;
                getBakedCard("card_disposer.webp", 792, 370, panelAlt, isNight, VARIANT_DEFAULT);
            }
        });
    }

    public Bitmap getSleepNapCat() {
        if (sleepNapCat != null && !sleepNapCat.isRecycled()) return sleepNapCat;
        InputStream is = null;
        try {
            is = assets.open("ui/img/cat_nap_sheet.png");
            Bitmap full = BitmapFactory.decodeStream(is);
            if (full != null) {
                int halfW = Math.max(1, full.getWidth() / 2);
                sleepNapCat = Bitmap.createBitmap(full, 0, 0, halfW, full.getHeight());
                full.recycle();
            }
        } catch (Exception ignored) {
        } finally {
            if (is != null) {
                try { is.close(); } catch (Exception ignored) {}
            }
        }
        return sleepNapCat;
    }

    public void trimMemory() {
        themeGen.incrementAndGet();
        pending.clear();
        cardCache.evictAll();
        lightCache.evictAll();
    }
}
