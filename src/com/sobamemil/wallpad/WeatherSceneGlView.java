package com.sobamemil.wallpad;

import android.content.Context;
import android.content.res.AssetManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.Shader;
import android.opengl.GLES20;
import android.opengl.GLSurfaceView;
import android.opengl.GLUtils;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import org.json.JSONObject;

import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.Calendar;
import java.util.Random;

import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

/**
 * Pure OpenGL ES 2.0 hardware renderer for the animated weather hero card and
 * full-screen Parisian balcony standby scene on Mali-400 MP2.
 */
public class WeatherSceneGlView extends GLSurfaceView implements GLSurfaceView.Renderer {
    private static final String TAG = "WallpadGL";

    private static final String VS_GRAD =
            "uniform vec2 u_screen;\n"
                    + "attribute vec2 a_pos;\n"
                    + "attribute vec4 a_col;\n"
                    + "varying vec4 v_col;\n"
                    + "void main() {\n"
                    + "  vec2 ndc = (a_pos / u_screen) * 2.0 - 1.0;\n"
                    + "  gl_Position = vec4(ndc.x, -ndc.y, 0.0, 1.0);\n"
                    + "  v_col = a_col;\n"
                    + "}\n";

    private static final String FS_GRAD =
            "precision mediump float;\n"
                    + "varying vec4 v_col;\n"
                    + "void main() {\n"
                    + "  gl_FragColor = v_col;\n"
                    + "}\n";

    private static final String VS_TEX =
            "uniform vec2 u_screen;\n"
                    + "attribute vec2 a_pos;\n"
                    + "attribute vec2 a_uv;\n"
                    + "varying vec2 v_uv;\n"
                    + "void main() {\n"
                    + "  vec2 ndc = (a_pos / u_screen) * 2.0 - 1.0;\n"
                    + "  gl_Position = vec4(ndc.x, -ndc.y, 0.0, 1.0);\n"
                    + "  v_uv = a_uv;\n"
                    + "}\n";

    private static final String FS_TEX =
            "precision mediump float;\n"
                    + "uniform sampler2D u_tex;\n"
                    + "uniform vec4 u_tint;\n"
                    + "varying vec2 v_uv;\n"
                    + "void main() {\n"
                    + "  gl_FragColor = texture2D(u_tex, v_uv) * u_tint;\n"
                    + "}\n";

    private static final String VS_BATCH =
            "uniform vec2 u_screen;\n"
                    + "attribute vec2 a_pos;\n"
                    + "attribute vec2 a_uv;\n"
                    + "attribute float a_alpha;\n"
                    + "varying vec2 v_uv;\n"
                    + "varying float v_alpha;\n"
                    + "void main() {\n"
                    + "  vec2 ndc = (a_pos / u_screen) * 2.0 - 1.0;\n"
                    + "  gl_Position = vec4(ndc.x, -ndc.y, 0.0, 1.0);\n"
                    + "  v_uv = a_uv;\n"
                    + "  v_alpha = a_alpha;\n"
                    + "}\n";

    private static final String FS_BATCH =
            "precision mediump float;\n"
                    + "uniform sampler2D u_tex;\n"
                    + "uniform vec3 u_rgb;\n"
                    + "varying vec2 v_uv;\n"
                    + "varying float v_alpha;\n"
                    + "void main() {\n"
                    + "  vec4 c = texture2D(u_tex, v_uv);\n"
                    + "  gl_FragColor = vec4(c.rgb * u_rgb, c.a) * v_alpha;\n"
                    + "}\n";

    private static final class SceneState {
        String mode = "hidden"; // hero | standby | hidden
        String scene = "day";
        String skyType = "sky-day";
        String effTheme = "day";
        int cloudTier = 1;
        int windDir = 1;
        int windLvl = 1;
        boolean isRain = false;
        boolean isHeavyRain = false;
        boolean isSnow = false;
        boolean isFog = false;
        boolean hasBirds = false;
        boolean isSunsetSun = false;
        float sunLeftPct = 28f;
        float sunTopPct = 24f;
        float lunarPhase = 0.5f;
    }

    private final AssetManager assets;
    private final Object stateLock = new Object();
    private SceneState pendingState = new SceneState();
    private SceneState activeState = new SceneState();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private volatile boolean wantContinuous = false;
    private volatile long touchYieldUntilMs = 0L;
    private final Runnable resumeAfterTouchRunnable = new Runnable() {
        @Override
        public void run() {
            if (wantContinuous && SystemClock.uptimeMillis() >= touchYieldUntilMs) {
                setRenderMode(RENDERMODE_CONTINUOUSLY);
                requestRender();
            }
        }
    };

    /** Briefly yield continuous GL rendering during touch/tab transitions so WebView paints cleanly. */
    public void yieldForTouch(long durationMs) {
        long delay = Math.max(60L, durationMs);
        long target = SystemClock.uptimeMillis() + delay;
        if (target > touchYieldUntilMs) {
            touchYieldUntilMs = target;
        }
        if (wantContinuous) {
            setRenderMode(RENDERMODE_WHEN_DIRTY);
            mainHandler.removeCallbacks(resumeAfterTouchRunnable);
            mainHandler.postDelayed(resumeAfterTouchRunnable, delay + 16L);
        }
    }

    // Direct native buffers reused every frame (0 per-frame allocations)
    private static final int MAX_BATCH_QUADS = 128;
    private static final int BATCH_FLOATS_PER_VERT = 5; // x, y, u, v, alpha
    private static final int BATCH_STRIDE_BYTES = BATCH_FLOATS_PER_VERT * 4;
    private final FloatBuffer gradBuf;
    private final float[] gradVerts = new float[24]; // 4 verts * (x,y,r,g,b,a)
    private final FloatBuffer quadPosBuf;
    private final float[] quadPos = new float[8];
    private final FloatBuffer quadUvBuf;
    private final float[] quadUv = new float[8];
    private final FloatBuffer batchBuf;
    private final float[] batchVerts = new float[MAX_BATCH_QUADS * 6 * BATCH_FLOATS_PER_VERT];
    private int batchQuadCount = 0;

    private int gradProgram = 0;
    private int gScreenLoc = -1;
    private int gPosLoc = -1;
    private int gColLoc = -1;

    private int texProgram = 0;
    private int tScreenLoc = -1;
    private int tPosLoc = -1;
    private int tUvLoc = -1;
    private int tTexLoc = -1;
    private int tTintLoc = -1;

    private int batchProgram = 0;
    private int bScreenLoc = -1;
    private int bPosLoc = -1;
    private int bUvLoc = -1;
    private int bAlphaLoc = -1;
    private int bTexLoc = -1;
    private int bRgbLoc = -1;

    private int activeProgram = 0;
    private boolean supportsNpotMipmap = false;

    private int viewW = 1;
    private int viewH = 1;
    private float screenW = 1f;
    private float screenH = 1f;

    // Active single foreground cutout in VRAM (swap cleanly to save RAM)
    private String loadedFgScene = "";
    private int texFg = 0;
    private int fgW = 1920;
    private int fgH = 1080;

    // Remastered real-architecture Eiffel Tower POT textures (native mipmaps, zero outer haze)
    private int texEiffelDark = 0;
    private int texEiffelGold = 0;
    private int texPhareBeam = 0;
    private int texSparkleDiamond = 0;

    // Weather & ambient raster textures
    private int texRain = 0;
    private int texSnowBg = 0;
    private int texSnowFg = 0;
    private int texCloudDay1 = 0;
    private int texCloudDay2 = 0;
    private int texCloudOver1 = 0;
    private int texCloudOver2 = 0;
    private int texCloudNight = 0;
    private int texPlantFern = 0;
    private int plantFernW = 300;
    private int plantFernH = 240;
    private int texPlantPot = 0;
    private int plantPotW = 240;
    private int plantPotH = 280;

    // Terrace cat sprite sheets
    private int texCatSit = 0;
    private int texCatGroom = 0;
    private int texCatWalk = 0;
    private int texCatNap = 0;

    // Pre-baked small procedural textures
    private int texSunDisc = 0;
    private int texSunDiscSunset = 0;
    private int texSunRaysDay = 0;
    private int texSunRaysSunset = 0;
    private int texMoon = 0;
    private float builtMoonPhase = -1f;
    private int texStar = 0;
    private int texBird = 0;
    private int texSplash = 0;
    private int texFog = 0;

    // Wall clock cache (refreshed once per second, zero per-frame allocations)
    private final Calendar glCal = Calendar.getInstance();
    private long lastClockCheckMs = 0L;
    private int cachedHour = 21;
    private int cachedMinute = 0;

    // Animation simulation clocks (advance monotonically on GL thread)
    private long lastFrameNs = 0L;
    private float elapsedSec = 0f;
    private float rainScrollPx = 0f;
    private float snowBgScrollPx = 0f;
    private float snowFgScrollPx = 0f;
    private final float[] cloudX = new float[5];
    private boolean cloudsInitialized = false;
    private float birdX1 = -120f;
    private float birdX2 = 960f;

    // Cat autonomous state machine (positioned on open stone terrace pavers)
    private static final float[] CAT_SPOTS_X = new float[]{1135f, 1220f, 1295f};
    private int catSpotIdx = 2;
    private float catCurX = 1295f;
    private float catStartX = 1295f;
    private float catTargetX = 1295f;
    private String catPose = "sit";
    private boolean catFacingRight = false;
    private float catStateTime = 0f;
    private float catNextTransitionSec = 10f;
    private boolean catWalkActive = false;
    private boolean catStateInit = false;
    private String catPrevEnvKey = "";
    private final Random rng = new Random(707L);

    // FPS telemetry
    private int fpsFrames = 0;
    private long fpsWindowStartMs = 0L;
    private long fpsDrawSumNs = 0L;

    public WeatherSceneGlView(Context context) {
        super(context);
        this.assets = context.getAssets();

        gradBuf = ByteBuffer.allocateDirect(gradVerts.length * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
        quadPosBuf = ByteBuffer.allocateDirect(quadPos.length * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
        quadUvBuf = ByteBuffer.allocateDirect(quadUv.length * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
        batchBuf = ByteBuffer.allocateDirect(batchVerts.length * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();

        setEGLContextClientVersion(2);
        // Keep guaranteed Mali-400 8888 EGLConfig while marking SurfaceHolder OPAQUE for SurfaceFlinger
        setEGLConfigChooser(8, 8, 8, 8, 0, 0);
        getHolder().setFormat(PixelFormat.OPAQUE);
        setPreserveEGLContextOnPause(true);
        setRenderer(this);
        setRenderMode(RENDERMODE_WHEN_DIRTY);
        setClickable(false);
        setFocusable(false);
        setFocusableInTouchMode(false);
    }

    public void applySceneParams(
            String mode, String scene, String skyType, String effTheme,
            int cloudTier, int windDir, int windLvl,
            boolean isRain, boolean isHeavyRain, boolean isSnow, boolean isFog,
            boolean hasBirds, boolean isSunsetSun,
            float sunLeftPct, float sunTopPct, float lunarPhase) {
        SceneState next = new SceneState();
        next.mode = mode != null ? mode : "hidden";
        next.scene = scene != null ? scene : "day";
        next.skyType = skyType != null ? skyType : "sky-day";
        next.effTheme = effTheme != null ? effTheme : "day";
        next.cloudTier = cloudTier;
        next.windDir = windDir < 0 ? -1 : 1;
        next.windLvl = windLvl;
        next.isRain = isRain;
        next.isHeavyRain = isHeavyRain;
        next.isSnow = isSnow;
        next.isFog = isFog;
        next.hasBirds = hasBirds;
        next.isSunsetSun = isSunsetSun;
        next.sunLeftPct = sunLeftPct;
        next.sunTopPct = sunTopPct;
        next.lunarPhase = lunarPhase;
        commitSceneState(next);
    }

    public void applySceneJson(String jsonStr) {
        if (jsonStr == null || jsonStr.isEmpty()) return;
        SceneState next = new SceneState();
        try {
            JSONObject obj = new JSONObject(jsonStr);
            next.mode = obj.optString("mode", "hidden");
            next.scene = obj.optString("scene", "day");
            next.skyType = obj.optString("skyType", "sky-day");
            next.effTheme = obj.optString("effTheme", "day");
            next.cloudTier = obj.optInt("cloudTier", 1);
            next.windDir = obj.optInt("windDir", 1) < 0 ? -1 : 1;
            next.windLvl = obj.optInt("windLvl", 1);
            next.isRain = obj.optBoolean("isRain", false);
            next.isHeavyRain = obj.optBoolean("isHeavyRain", false);
            next.isSnow = obj.optBoolean("isSnow", false);
            next.isFog = obj.optBoolean("isFog", false);
            next.hasBirds = obj.optBoolean("hasBirds", false);
            next.isSunsetSun = obj.optBoolean("isSunsetSun", false);
            next.sunLeftPct = (float) obj.optDouble("sunLeftPct", 28.0);
            next.sunTopPct = (float) obj.optDouble("sunTopPct", 24.0);
            next.lunarPhase = (float) obj.optDouble("lunarPhase", 0.5);
        } catch (Exception e) {
            Log.e(TAG, "applySceneJson parse failed", e);
            return;
        }
        commitSceneState(next);
    }

    private volatile boolean fixedStandbySizeApplied = false;

    private void commitSceneState(SceneState next) {
        boolean continuous = "hero".equals(next.mode) || "standby".equals(next.mode);
        wantContinuous = continuous;
        final boolean wantStandbyScale = "standby".equals(next.mode);
        if (wantStandbyScale != fixedStandbySizeApplied) {
            fixedStandbySizeApplied = wantStandbyScale;
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    try {
                        if (wantStandbyScale) {
                            // 1440x810 hardware-upscaled by Allwinner DE2.0 keeps crisp detail while cutting Mali-400 fillrate 1.78x
                            getHolder().setFixedSize(1440, 810);
                        } else {
                            getHolder().setSizeFromLayout();
                        }
                    } catch (Exception ignored) {
                    }
                }
            });
        }
        synchronized (stateLock) {
            pendingState = next;
        }
        if (continuous) {
            long now = SystemClock.uptimeMillis();
            if (now >= touchYieldUntilMs) {
                setRenderMode(RENDERMODE_CONTINUOUSLY);
                requestRender();
            } else {
                setRenderMode(RENDERMODE_WHEN_DIRTY);
                long rem = Math.max(16L, touchYieldUntilMs - now + 16L);
                mainHandler.removeCallbacks(resumeAfterTouchRunnable);
                mainHandler.postDelayed(resumeAfterTouchRunnable, rem);
            }
        } else {
            mainHandler.removeCallbacks(resumeAfterTouchRunnable);
            setRenderMode(RENDERMODE_WHEN_DIRTY);
        }
    }

    @Override
    public void onSurfaceCreated(GL10 gl, EGLConfig config) {
        GLES20.glDisable(GLES20.GL_DEPTH_TEST);
        GLES20.glDisable(GLES20.GL_CULL_FACE);
        GLES20.glEnable(GLES20.GL_BLEND);
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA);

        gradProgram = createProgram(VS_GRAD, FS_GRAD);
        gScreenLoc = GLES20.glGetUniformLocation(gradProgram, "u_screen");
        gPosLoc = GLES20.glGetAttribLocation(gradProgram, "a_pos");
        gColLoc = GLES20.glGetAttribLocation(gradProgram, "a_col");

        texProgram = createProgram(VS_TEX, FS_TEX);
        tScreenLoc = GLES20.glGetUniformLocation(texProgram, "u_screen");
        tPosLoc = GLES20.glGetAttribLocation(texProgram, "a_pos");
        tUvLoc = GLES20.glGetAttribLocation(texProgram, "a_uv");
        tTexLoc = GLES20.glGetUniformLocation(texProgram, "u_tex");
        tTintLoc = GLES20.glGetUniformLocation(texProgram, "u_tint");

        batchProgram = createProgram(VS_BATCH, FS_BATCH);
        bScreenLoc = GLES20.glGetUniformLocation(batchProgram, "u_screen");
        bPosLoc = GLES20.glGetAttribLocation(batchProgram, "a_pos");
        bUvLoc = GLES20.glGetAttribLocation(batchProgram, "a_uv");
        bAlphaLoc = GLES20.glGetAttribLocation(batchProgram, "a_alpha");
        bTexLoc = GLES20.glGetUniformLocation(batchProgram, "u_tex");
        bRgbLoc = GLES20.glGetUniformLocation(batchProgram, "u_rgb");

        loadedFgScene = "";
        texFg = 0;
        String exts = GLES20.glGetString(GLES20.GL_EXTENSIONS);
        supportsNpotMipmap = exts != null && exts.contains("GL_OES_texture_npot");
        Log.d(TAG, "GL_INIT npot_mipmap=" + supportsNpotMipmap);

        loadStaticAssetTextures();
        createProceduralTextures();

        lastFrameNs = SystemClock.elapsedRealtimeNanos();
        fpsFrames = 0;
        fpsWindowStartMs = SystemClock.uptimeMillis();
        fpsDrawSumNs = 0L;
    }

    @Override
    public void onSurfaceChanged(GL10 gl, int width, int height) {
        viewW = Math.max(1, width);
        viewH = Math.max(1, height);
        GLES20.glViewport(0, 0, viewW, viewH);
        cloudsInitialized = false;
    }

    @Override
    public void onDrawFrame(GL10 gl) {
        long tStartNs = SystemClock.elapsedRealtimeNanos();
        float dt = (lastFrameNs > 0L) ? ((tStartNs - lastFrameNs) / 1_000_000_000f) : 0.0167f;
        lastFrameNs = tStartNs;
        if (dt < 0.001f) dt = 0.001f;
        if (dt > 0.08f) dt = 0.08f;

        synchronized (stateLock) {
            activeState = pendingState;
        }
        SceneState st = activeState;

        if ("hidden".equals(st.mode)) {
            if ("night".equals(st.effTheme)) {
                GLES20.glClearColor(0.078f, 0.106f, 0.176f, 1f);
            } else {
                GLES20.glClearColor(0.953f, 0.925f, 0.878f, 1f);
            }
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
            return;
        }

        ensureActiveForegroundTexture(st.scene);
        if (Math.abs(st.lunarPhase - builtMoonPhase) > 0.02f || texMoon == 0) {
            rebuildMoonTexture(st.lunarPhase);
        }

        boolean isStandby = "standby".equals(st.mode);
        boolean isNight = "night".equals(st.effTheme);
        // Keep Standby logical coordinate space at 1920x1080 regardless of hardware-scaled backbuffer size
        float vw = isStandby ? 1920f : (float) viewW;
        float vh = isStandby ? 1080f : (float) viewH;
        screenW = vw;
        screenH = vh;

        long wallNowMs = SystemClock.uptimeMillis();
        if (lastClockCheckMs == 0L || wallNowMs - lastClockCheckMs >= 1000L) {
            lastClockCheckMs = wallNowMs;
            glCal.setTimeInMillis(System.currentTimeMillis());
            cachedHour = glCal.get(Calendar.HOUR_OF_DAY);
            cachedMinute = glCal.get(Calendar.MINUTE);
        }

        elapsedSec += dt;
        advanceClouds(st, isStandby, vw, dt);
        advanceBirds(st, isStandby, vw, dt);
        advanceWeatherScrolls(st, dt);
        if (isStandby) {
            advanceCatState(st, isNight, dt);
        }

        float[] covUv = computeCoverUv(vw, vh, fgW, fgH);
        EiffelLightingSchedule.SceneGeometry geom = EiffelLightingSchedule.geometryFor(st.scene);
        float vSpan = Math.max(0.001f, covUv[3] - covUv[1]);
        float opaqueV = geom.opaqueStartY / (float) Math.max(1, fgH);
        float screenOpaqueY = ((opaqueV - covUv[1]) / vSpan) * vh;
        float skyBottomY = Math.max(0f, Math.min(vh, screenOpaqueY + 2f));

        // 1. Opaque Sky Gradient Backdrop (clipped above opaque terrace slab -> ~45% less fillrate!)
        activeProgram = 0;
        GLES20.glDisable(GLES20.GL_BLEND);
        if (skyBottomY > 0.5f) {
            drawSkyGradient(st.skyType, vw, vh, skyBottomY);
        }
        deactivateCurrentProgram();
        GLES20.glEnable(GLES20.GL_BLEND);

        // 2. Behind-Sky Celestial Bodies (Sun / Batched Stars / Moon)
        if (!isNight && !st.isRain && !st.isSnow && !st.isFog && st.cloudTier < 3) {
            drawSun(st, isStandby, vw, vh);
        } else if ((isNight || "sunset".equals(st.scene)) && st.cloudTier < 3 && !st.isRain && !st.isSnow) {
            drawStars(st.cloudTier == 2 ? 0.45f : 1f, isStandby, vw, vh);
            if (isNight) {
                drawMoon(st.cloudTier == 2 ? 0.68f : 0.95f, isStandby, vw, vh);
            }
        }

        // 3. Drifting Clouds & Calm Birds BEHIND Eiffel Tower & Buildings
        drawClouds(st, isStandby, isNight, vw);
        if (st.hasBirds) {
            drawBirds(st, isStandby, vw);
        }

        // 4. Remastered Real-Architecture Eiffel Tower + Rotating Phare Beacon + Hourly/White Sparkles
        drawRemasteredEiffel(st, geom, isNight, vw, vh, covUv);

        // 5. 3-Band Zero-Overdraw Foreground Parisian Balcony Cutout
        //    Skips ~28% empty top-left sky AND disables GL_BLEND on ~45% opaque lower terrace!
        if (texFg != 0) {
            drawFgSubRect(geom.emptyMaxX, 0f, fgW, geom.emptyMaxY, vw, vh, covUv);
            drawFgSubRect(0f, geom.emptyMaxY, fgW, geom.opaqueStartY, vw, vh, covUv);
            GLES20.glDisable(GLES20.GL_BLEND);
            drawFgSubRect(0f, geom.opaqueStartY, fgW, fgH, vw, vh, covUv);
            GLES20.glEnable(GLES20.GL_BLEND);
        }

        // 6. Standby Swaying Plants (daytime/rain/sunset only) & Terrace Cat
        if (isStandby && !isNight) {
            drawSwayingPlants(st, vw, vh);
        }
        if (isStandby) {
            drawTerraceCat(vh);
        }

        // 7. Full-Width Front Precipitation / Fog
        if (st.isRain) {
            drawSlantedRain(st, isStandby, vw, vh);
        }
        if (st.isSnow) {
            drawSnow(vw, vh);
        }
        if (st.isFog) {
            drawFog(isStandby, isNight, vw, vh);
        }
        deactivateCurrentProgram();

        // Log rolling 5s GL FPS while continuously rendering
        long drawNs = SystemClock.elapsedRealtimeNanos() - tStartNs;
        fpsFrames++;
        fpsDrawSumNs += drawNs;
        long nowMs = SystemClock.uptimeMillis();
        if (nowMs - fpsWindowStartMs >= 5000L) {
            float secs = (nowMs - fpsWindowStartMs) / 1000f;
            float fps = fpsFrames / Math.max(0.1f, secs);
            float avgDrawMs = (fpsDrawSumNs / Math.max(1, fpsFrames)) / 1_000_000f;
            Log.d(TAG, String.format("GL_FPS=%.1f draw_ms=%.2f mode=%s size=%dx%d scene=%s",
                    fps, avgDrawMs, st.mode, viewW, viewH, st.scene));
            fpsFrames = 0;
            fpsWindowStartMs = nowMs;
            fpsDrawSumNs = 0L;
        }
    }

    private void deactivateCurrentProgram() {
        if (activeProgram == gradProgram) {
            GLES20.glDisableVertexAttribArray(gPosLoc);
            GLES20.glDisableVertexAttribArray(gColLoc);
        } else if (activeProgram == texProgram) {
            GLES20.glDisableVertexAttribArray(tPosLoc);
            GLES20.glDisableVertexAttribArray(tUvLoc);
        } else if (activeProgram == batchProgram) {
            GLES20.glDisableVertexAttribArray(bPosLoc);
            GLES20.glDisableVertexAttribArray(bUvLoc);
            GLES20.glDisableVertexAttribArray(bAlphaLoc);
        }
        activeProgram = 0;
    }

    private void drawFgSubRect(float fx0, float fy0, float fx1, float fy1, float vw, float vh, float[] covUv) {
        if (fx1 <= fx0 || fy1 <= fy0) return;
        float u0 = fx0 / (float) Math.max(1, fgW);
        float v0 = fy0 / (float) Math.max(1, fgH);
        float u1 = fx1 / (float) Math.max(1, fgW);
        float v1 = fy1 / (float) Math.max(1, fgH);

        // Clip against visible cover-crop UV rect (critical for 784x658 Hero mode)
        float cu0 = Math.max(u0, covUv[0]);
        float cv0 = Math.max(v0, covUv[1]);
        float cu1 = Math.min(u1, covUv[2]);
        float cv1 = Math.min(v1, covUv[3]);
        if (cu1 <= cu0 || cv1 <= cv0) return;

        float uSpan = Math.max(0.001f, covUv[2] - covUv[0]);
        float vSpan = Math.max(0.001f, covUv[3] - covUv[1]);
        float sx0 = ((cu0 - covUv[0]) / uSpan) * vw;
        float sy0 = ((cv0 - covUv[1]) / vSpan) * vh;
        float sx1 = ((cu1 - covUv[0]) / uSpan) * vw;
        float sy1 = ((cv1 - covUv[1]) / vSpan) * vh;
        drawQuad(texFg, sx0, sy0, sx1, sy1, cu0, cv0, cu1, cv1, 1f);
    }

    private float[] computeCoverUv(float vw, float vh, int tw, int th) {
        float viewAr = vw / Math.max(1f, vh);
        float texAr = tw / (float) Math.max(1, th);
        float u0 = 0f, v0 = 0f, u1 = 1f, v1 = 1f;
        if (viewAr > texAr) {
            float visH = texAr / viewAr;
            v0 = (1f - visH) * 0.5f;
            v1 = 1f - v0;
        } else {
            float visW = viewAr / texAr;
            u0 = (1f - visW) * 0.5f;
            u1 = 1f - u0;
        }
        return new float[]{u0, v0, u1, v1};
    }

    private void drawSkyGradient(String skyType, float vw, float vh, float maxY) {
        if ("sky-sunset".equals(skyType)) {
            drawGradientBandClipped(0f, 0f, vw, vh * 0.40f, maxY, 0xFF6573B2, 0xFFB482A6);
            drawGradientBandClipped(0f, vh * 0.40f, vw, vh * 0.72f, maxY, 0xFFB482A6, 0xFFF4A97E);
            drawGradientBandClipped(0f, vh * 0.72f, vw, vh, maxY, 0xFFF4A97E, 0xFFFAD39C);
        } else if ("sky-day-overcast".equals(skyType)) {
            drawGradientBandClipped(0f, 0f, vw, vh * 0.60f, maxY, 0xFF7A94AA, 0xFF9BB0C2);
            drawGradientBandClipped(0f, vh * 0.60f, vw, vh, maxY, 0xFF9BB0C2, 0xFFB9C8D4);
        } else if ("sky-rain".equals(skyType) || "sky-storm".equals(skyType)) {
            drawGradientBandClipped(0f, 0f, vw, vh * 0.58f, maxY, 0xFF6E859A, 0xFF869CAE);
            drawGradientBandClipped(0f, vh * 0.58f, vw, vh, maxY, 0xFF869CAE, 0xFFA2B3C2);
        } else if ("sky-night".equals(skyType)) {
            drawGradientBandClipped(0f, 0f, vw, vh * 0.62f, maxY, 0xFF162244, 0xFF1F2E56);
            drawGradientBandClipped(0f, vh * 0.62f, vw, vh, maxY, 0xFF1F2E56, 0xFF2B3B68);
        } else if ("sky-night-overcast".equals(skyType)) {
            drawGradientBandClipped(0f, 0f, vw, vh * 0.62f, maxY, 0xFF121A30, 0xFF1C2642);
            drawGradientBandClipped(0f, vh * 0.62f, vw, vh, maxY, 0xFF1C2642, 0xFF26314F);
        } else if ("sky-haze".equals(skyType)) {
            drawGradientBandClipped(0f, 0f, vw, vh * 0.60f, maxY, 0xFFB5AA92, 0xFFCFC3A8);
            drawGradientBandClipped(0f, vh * 0.60f, vw, vh, maxY, 0xFFCFC3A8, 0xFFE2D9C2);
        } else {
            drawGradientBandClipped(0f, 0f, vw, vh * 0.58f, maxY, 0xFF6EC2F7, 0xFF9AD8FB);
            drawGradientBandClipped(0f, vh * 0.58f, vw, vh, maxY, 0xFF9AD8FB, 0xFFCFEBFB);
        }
    }

    private void drawGradientBandClipped(float x0, float y0, float x1, float y1, float maxY, int topCol, int botCol) {
        if (y0 >= maxY || y1 <= y0) return;
        float tr = Color.red(topCol) / 255f, tg = Color.green(topCol) / 255f, tb = Color.blue(topCol) / 255f;
        float br = Color.red(botCol) / 255f, bg = Color.green(botCol) / 255f, bb = Color.blue(botCol) / 255f;
        float drawY1 = y1;
        if (y1 > maxY) {
            float frac = (maxY - y0) / (y1 - y0);
            br = tr + (br - tr) * frac;
            bg = tg + (bg - tg) * frac;
            bb = tb + (bb - tb) * frac;
            drawY1 = maxY;
        }
        drawGradientBandRaw(x0, y0, x1, drawY1, tr, tg, tb, br, bg, bb);
    }

    private void drawGradientBandRaw(float x0, float y0, float x1, float y1,
                                     float tr, float tg, float tb, float br, float bg, float bb) {
        gradVerts[0] = x0; gradVerts[1] = y0; gradVerts[2] = tr; gradVerts[3] = tg; gradVerts[4] = tb; gradVerts[5] = 1f;
        gradVerts[6] = x1; gradVerts[7] = y0; gradVerts[8] = tr; gradVerts[9] = tg; gradVerts[10] = tb; gradVerts[11] = 1f;
        gradVerts[12] = x0; gradVerts[13] = y1; gradVerts[14] = br; gradVerts[15] = bg; gradVerts[16] = bb; gradVerts[17] = 1f;
        gradVerts[18] = x1; gradVerts[19] = y1; gradVerts[20] = br; gradVerts[21] = bg; gradVerts[22] = bb; gradVerts[23] = 1f;

        gradBuf.position(0);
        gradBuf.put(gradVerts);
        gradBuf.position(0);

        if (activeProgram != gradProgram) {
            deactivateCurrentProgram();
            GLES20.glUseProgram(gradProgram);
            GLES20.glUniform2f(gScreenLoc, screenW, screenH);
            GLES20.glEnableVertexAttribArray(gPosLoc);
            GLES20.glEnableVertexAttribArray(gColLoc);
            activeProgram = gradProgram;
        }

        gradBuf.position(0);
        GLES20.glVertexAttribPointer(gPosLoc, 2, GLES20.GL_FLOAT, false, 24, gradBuf);
        gradBuf.position(2);
        GLES20.glVertexAttribPointer(gColLoc, 4, GLES20.GL_FLOAT, false, 24, gradBuf);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
    }

    private void drawSun(SceneState st, boolean isStandby, float vw, float vh) {
        float sunOp = st.cloudTier == 2 ? 0.62f : 0.96f;
        float cx = vw * (st.sunLeftPct / 100f);
        float cy = vh * (st.sunTopPct / 100f);
        float sz = isStandby ? 104f : 78f;
        float spinRad = elapsedSec * (float) (2.0 * Math.PI / 48.0);
        int rayTex = st.isSunsetSun ? texSunRaysSunset : texSunRaysDay;
        int discTex = st.isSunsetSun ? texSunDiscSunset : texSunDisc;
        drawRotatedQuad(rayTex, cx, cy, sz, sz, spinRad, sunOp);
        drawQuad(discTex, cx - sz * 0.5f, cy - sz * 0.5f, cx + sz * 0.5f, cy + sz * 0.5f, 0f, 0f, 1f, 1f, sunOp);
    }

    private static final float[][] SKY_STARS = new float[][]{
            {0.22f, 0.14f, 8f, 0.0f},
            {0.36f, 0.09f, 8f, 1.2f},
            {0.54f, 0.12f, 8f, 2.4f},
            {0.73f, 0.19f, 8f, 0.7f},
            {0.44f, 0.24f, 8f, 3.1f},
            {0.82f, 0.25f, 8f, 1.9f},
            {0.14f, 0.22f, 6f, 2.8f},
            {0.68f, 0.12f, 6f, 1.5f}
    };

    private void drawStars(float masterOp, boolean isStandby, float vw, float vh) {
        if (texStar == 0) return;
        int count = isStandby ? SKY_STARS.length : 6;
        batchQuadCount = 0;
        for (int i = 0; i < count; i++) {
            float tw = 0.65f - 0.30f * (float) Math.cos((elapsedSec + SKY_STARS[i][3]) * (2.0 * Math.PI / 4.5));
            float op = masterOp * tw;
            float cx = SKY_STARS[i][0] * vw;
            float cy = SKY_STARS[i][1] * vh;
            float hs = SKY_STARS[i][2] * 0.7f;
            addBatchQuad(cx - hs, cy - hs, cx + hs, cy + hs, op);
        }
        flushBatchQuads(texStar, 1f, 1f, 1f, false);
    }

    private void drawMoon(float op, boolean isStandby, float vw, float vh) {
        if (texMoon == 0) return;
        // Place moon in open upper-left/mid sky so it never collides with the Eiffel Tower or Phare beam
        float cx = vw * (isStandby ? 0.22f : 0.49f);
        float cy = vh * (isStandby ? 0.19f : 0.19f);
        float sz = isStandby ? 64f : 46f;
        drawQuad(texMoon, cx - sz * 0.5f, cy - sz * 0.5f, cx + sz * 0.5f, cy + sz * 0.5f, 0f, 0f, 1f, 1f, op);
    }

    private void drawRemasteredEiffel(SceneState st, EiffelLightingSchedule.SceneGeometry geom,
                                      boolean isNight, float vw, float vh, float[] covUv) {
        float uSpan = Math.max(0.001f, covUv[2] - covUv[0]);
        float vSpan = Math.max(0.001f, covUv[3] - covUv[1]);

        float tx0 = (((geom.towerCx - geom.towerW * 0.5f) / 1920f - covUv[0]) / uSpan) * vw;
        float tx1 = (((geom.towerCx + geom.towerW * 0.5f) / 1920f - covUv[0]) / uSpan) * vw;
        float ty0 = ((geom.towerTopY / 1080f - covUv[1]) / vSpan) * vh;
        float ty1 = (((geom.towerTopY + geom.towerH) / 1080f - covUv[1]) / vSpan) * vh;
        float tw = tx1 - tx0;
        float th = ty1 - ty0;

        int mode = EiffelLightingSchedule.resolveLightingMode(isNight, cachedHour, cachedMinute);

        // 1. Iconic Dual Rotating Summit Beacon (Phare) behind the lattice — restrained & calm
        if (EiffelLightingSchedule.isPhareBeaconActive(isNight) && texPhareBeam != 0) {
            float lx = (tx0 + tx1) * 0.5f;
            float ly = ty0 + th * EiffelLightingSchedule.LANTERN_V;
            float beamAngle = elapsedSec * (float) (2.0 * Math.PI / 36.0);
            float sweep = 0.24f + 0.30f * Math.abs((float) Math.cos(beamAngle));
            if (st.isRain || st.isSnow || st.isFog) sweep *= 0.65f;
            float beamW = tw * 1.85f;
            float beamH = th * 0.16f;
            GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE);
            drawRotatedQuadTinted(texPhareBeam, lx, ly, beamW, beamH, beamAngle, 0.88f, 0.94f, 1.0f, sweep);
            GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA);
        }

        // 2. Crisp Zero-Halo Architectural Eiffel Steel Lattice
        if (mode == EiffelLightingSchedule.EIFFEL_GOLD || mode == EiffelLightingSchedule.EIFFEL_GOLD_SPARKLE) {
            if (texEiffelGold != 0) {
                drawQuadTinted(texEiffelGold, tx0, ty0, tx1, ty1, 0f, 0f, 1f, 1f, 1f, 1f, 1f, 1f);
            }
        } else if (texEiffelDark != 0) {
            if (isNight) {
                // Dark nocturnal steel silhouette for White Eiffel & late-night lights-out
                drawQuadTinted(texEiffelDark, tx0, ty0, tx1, ty1, 0f, 0f, 1f, 1f, 0.36f, 0.42f, 0.56f, 1f);
            } else if ("sunset".equals(st.scene)) {
                drawQuadTinted(texEiffelDark, tx0, ty0, tx1, ty1, 0f, 0f, 1f, 1f, 0.88f, 0.66f, 0.60f, 1f);
            } else if ("rain".equals(st.scene) || st.isRain || st.isFog) {
                drawQuadTinted(texEiffelDark, tx0, ty0, tx1, ty1, 0f, 0f, 1f, 1f, 0.54f, 0.60f, 0.69f, 0.94f);
            } else {
                // Daylight atmospheric Parisian bronze-slate
                drawQuadTinted(texEiffelDark, tx0, ty0, tx1, ty1, 0f, 0f, 1f, 1f, 0.66f, 0.72f, 0.82f, 1f);
            }
        }

        // 3. Single-Draw-Call Batched Scintillement (Hourly Golden Sparkle OR Final-Hour White Eiffel)
        if ((mode == EiffelLightingSchedule.EIFFEL_GOLD_SPARKLE || mode == EiffelLightingSchedule.EIFFEL_WHITE)
                && texSparkleDiamond != 0) {
            boolean whiteMode = (mode == EiffelLightingSchedule.EIFFEL_WHITE);
            float scale = (vh / 1080f) / vSpan;
            float baseRadius = (whiteMode ? 5.2f : 4.2f) * scale;
            batchQuadCount = 0;
            float[][] nodes = EiffelLightingSchedule.SPARKLE_NODES;
            for (int i = 0; i < nodes.length; i++) {
                float pulse = EiffelLightingSchedule.computeSparklePulse(elapsedSec, nodes[i][2], i, whiteMode);
                if (pulse <= 0.04f) continue;
                float px = tx0 + nodes[i][0] * tw;
                float py = ty0 + nodes[i][1] * th;
                float rad = baseRadius * (0.55f + 0.55f * pulse);
                addBatchQuad(px - rad, py - rad, px + rad, py + rad, Math.min(1f, pulse * (whiteMode ? 0.92f : 0.78f)));
            }
            if (whiteMode) {
                flushBatchQuads(texSparkleDiamond, 0.94f, 0.98f, 1.0f, true);
            } else {
                flushBatchQuads(texSparkleDiamond, 1.0f, 0.96f, 0.86f, true);
            }
        }
    }

    private void advanceClouds(SceneState st, boolean isStandby, float vw, float dt) {
        float cDur1 = st.windLvl >= 3 ? 24f : (st.windLvl == 2 ? 36f : (st.windLvl == 1 ? 48f : 60f));
        float cDur2 = st.windLvl >= 3 ? 34f : (st.windLvl == 2 ? 48f : (st.windLvl == 1 ? 64f : 78f));
        float cDur3 = st.windLvl >= 3 ? 18f : (st.windLvl == 2 ? 28f : (st.windLvl == 1 ? 38f : 48f));
        float span = isStandby ? 2240f : 1090f;
        float minX = isStandby ? -280f : -250f;
        float maxX = isStandby ? 1960f : Math.max(vw + 40f, 840f);
        float[] durs = new float[]{cDur1, cDur2, cDur3, cDur2, cDur1};
        float[] delays = new float[]{12f, 34f, 22f, 46f, 5f};

        if (!cloudsInitialized) {
            cloudsInitialized = true;
            for (int i = 0; i < 5; i++) {
                float frac = (delays[i] / durs[i]) % 1f;
                cloudX[i] = st.windDir < 0 ? (maxX - frac * span) : (minX + frac * span);
            }
        }
        for (int i = 0; i < 5; i++) {
            float spd = span / durs[i];
            if (st.windDir < 0) {
                cloudX[i] -= spd * dt;
                if (cloudX[i] < minX) cloudX[i] += span;
            } else {
                cloudX[i] += spd * dt;
                if (cloudX[i] > maxX) cloudX[i] -= span;
            }
        }
    }

    private void drawClouds(SceneState st, boolean isStandby, boolean isNight, float vw) {
        int cloudCount = st.cloudTier == 0 ? 0
                : (st.cloudTier == 1 ? (isStandby ? 2 : 1)
                : (st.cloudTier == 2 ? 3 : (st.cloudTier == 3 ? 4 : 5)));
        if (!isStandby && cloudCount > 3) cloudCount = 3;

        float[] tops = isStandby ? new float[]{38f, 192f, 98f, 256f, 148f} : new float[]{22f, 94f, 48f, 134f, 72f};
        float[] widths = isStandby ? new float[]{204f, 242f, 186f, 226f, 196f} : new float[]{132f, 152f, 118f, 142f, 126f};

        for (int i = 0; i < cloudCount; i++) {
            int tex;
            float ratio;
            if (isNight) {
                tex = texCloudNight;
                ratio = 72f / 236f;
            } else if (st.cloudTier >= 3 || st.isRain || st.isSnow) {
                tex = (i % 2 == 0) ? texCloudOver1 : texCloudOver2;
                ratio = (i % 2 == 0) ? (72f / 236f) : (60f / 188f);
            } else {
                tex = (i % 2 == 0) ? texCloudDay1 : texCloudDay2;
                ratio = (i % 2 == 0) ? (72f / 236f) : (60f / 188f);
            }
            float w = widths[i];
            float h = w * ratio;
            float x = cloudX[i];
            if (x + w >= 0f && x <= vw) {
                drawQuad(tex, x, tops[i], x + w, tops[i] + h, 0f, 0f, 1f, 1f, 1f);
            }
        }
    }

    private void advanceBirds(SceneState st, boolean isStandby, float vw, float dt) {
        float span = 2120f;
        float spd1 = span / (st.windDir < 0 ? 32f : 28f);
        if (st.windDir < 0) {
            birdX1 -= spd1 * dt;
            birdX2 -= spd1 * dt;
            if (birdX1 < -140f) birdX1 += span;
            if (birdX2 < -140f) birdX2 += span;
        } else {
            birdX1 += spd1 * dt;
            birdX2 += spd1 * dt;
            if (birdX1 > 1980f) birdX1 -= span;
            if (birdX2 > 1980f) birdX2 -= span;
        }
    }

    private void drawBirds(SceneState st, boolean isStandby, float vw) {
        float y1 = (isStandby ? 116f : 62f) - 10f * (float) Math.sin((birdX1 / 1920f) * Math.PI);
        if (birdX1 + 46f >= 0f && birdX1 <= vw) {
            drawQuad(texBird, birdX1, y1, birdX1 + 46f, y1 + 20f, 0f, 0f, 1f, 1f, 0.88f);
        }
        if (isStandby && birdX2 + 46f >= 0f && birdX2 <= vw) {
            float y2 = 164f - 10f * (float) Math.sin((birdX2 / 1920f) * Math.PI);
            drawQuad(texBird, birdX2, y2, birdX2 + 46f, y2 + 20f, 0f, 0f, 1f, 1f, 0.66f);
        }
    }

    private void drawSwayingPlants(SceneState st, float vw, float vh) {
        float durFern = st.windLvl >= 3 ? 1.8f : (st.windLvl == 2 ? 2.6f : (st.windLvl == 1 ? 3.9f : 5.6f));
        float durPot = st.windLvl >= 3 ? 2.1f : (st.windLvl == 2 ? 3.0f : (st.windLvl == 1 ? 4.5f : 6.4f));
        float maxDeg = st.windLvl >= 3 ? 4.4f : (st.windLvl == 2 ? 2.9f : (st.windLvl == 1 ? 1.7f : 0.75f));
        float dirSign = st.windDir < 0 ? -1f : 1f;

        float degFern = dirSign * maxDeg * 0.5f * (1f - (float) Math.cos(elapsedSec * (2.0 * Math.PI / durFern)));
        float degPot = dirSign * maxDeg * 0.45f * (1f - (float) Math.cos((elapsedSec + 1.6f) * (2.0 * Math.PI / durPot)));

        float fernW = 260f;
        float fernH = fernW * (plantFernH / (float) plantFernW);
        float fernX = vw * 0.205f;
        float fernBottomY = vh - 28f;
        drawBottomPivotQuad(texPlantFern, fernX + fernW * 0.5f, fernBottomY, fernW, fernH, (float) Math.toRadians(degFern), 1f);

        float potW = 185f;
        float potH = potW * (plantPotH / (float) plantPotW);
        float potX = vw * 0.665f;
        float potBottomY = vh - 282f;
        drawBottomPivotQuad(texPlantPot, potX + potW * 0.5f, potBottomY, potW, potH, (float) Math.toRadians(degPot), 1f);
    }

    private void advanceCatState(SceneState st, boolean isNight, float dt) {
        boolean wet = st.isRain || st.isSnow;
        String envKey = wet ? "wet" : (isNight ? "night" : "day");
        if (!catStateInit || !envKey.equals(catPrevEnvKey)) {
            catPrevEnvKey = envKey;
            catStateInit = true;
            catWalkActive = false;
            catStateTime = 0f;
            if (wet) {
                catSpotIdx = 2;
                catPose = "groom";
                catNextTransitionSec = 10f;
            } else if (isNight) {
                catSpotIdx = 2;
                catPose = "nap";
                catNextTransitionSec = 12f;
            } else {
                catSpotIdx = 0;
                catPose = "sit";
                catNextTransitionSec = 9.5f;
            }
            catCurX = CAT_SPOTS_X[catSpotIdx];
            catStartX = catCurX;
            catTargetX = catCurX;
            catFacingRight = false;
            return;
        }

        catStateTime += dt;
        if (catWalkActive) {
            float prog = Math.min(1f, catStateTime / 4.5f);
            catCurX = catStartX + (catTargetX - catStartX) * prog;
            if (prog >= 1f) {
                catWalkActive = false;
                catCurX = catTargetX;
                catStateTime = 0f;
                if (wet) {
                    catFacingRight = false;
                    catPose = rng.nextBoolean() ? "groom" : "sit";
                    catNextTransitionSec = 11f + rng.nextFloat() * 6f;
                } else if (isNight) {
                    catFacingRight = false;
                    catPose = "nap";
                    catNextTransitionSec = 13f + rng.nextFloat() * 5f;
                } else {
                    if (catSpotIdx == 0) catFacingRight = false;
                    catPose = rng.nextFloat() < 0.45f ? "groom" : "sit";
                    catNextTransitionSec = 10f + rng.nextFloat() * 7f;
                }
            }
            return;
        }

        if (catStateTime < catNextTransitionSec) return;
        catStateTime = 0f;
        float r = rng.nextFloat();

        if (wet && catSpotIdx != 2) {
            catStartX = catCurX;
            catSpotIdx = 2;
            catTargetX = CAT_SPOTS_X[2];
            catFacingRight = catTargetX >= catStartX;
            catPose = "walk";
            catWalkActive = true;
            return;
        }
        if (wet) {
            catFacingRight = false;
            if ("sit".equals(catPose)) catPose = r < 0.55f ? "groom" : "nap";
            else if ("groom".equals(catPose)) catPose = r < 0.5f ? "nap" : "sit";
            else catPose = r < 0.6f ? "sit" : "groom";
            catNextTransitionSec = 11f + rng.nextFloat() * 7f;
            return;
        }
        if (isNight) {
            if (r < 0.12f) {
                int nextIdx = catSpotIdx == 2 ? 1 : 2;
                catStartX = catCurX;
                catSpotIdx = nextIdx;
                catTargetX = CAT_SPOTS_X[nextIdx];
                catFacingRight = catTargetX >= catStartX;
                catPose = "walk";
                catWalkActive = true;
                return;
            }
            catFacingRight = false;
            catPose = r < 0.55f ? "nap" : (r < 0.8f ? "groom" : "sit");
            catNextTransitionSec = 12f + rng.nextFloat() * 6f;
            return;
        }
        if (r < 0.34f) {
            int candIdx = rng.nextInt(CAT_SPOTS_X.length);
            if (candIdx == catSpotIdx) candIdx = (catSpotIdx + 1) % CAT_SPOTS_X.length;
            catStartX = catCurX;
            catSpotIdx = candIdx;
            catTargetX = CAT_SPOTS_X[candIdx];
            catFacingRight = catTargetX >= catStartX;
            catPose = "walk";
            catWalkActive = true;
            return;
        }
        if (catSpotIdx == 0) catFacingRight = false;
        if (r < 0.62f) catPose = "sit";
        else if (r < 0.88f) catPose = "groom";
        else catPose = "nap";
        catNextTransitionSec = 10f + rng.nextFloat() * 8f;
    }

    private void drawTerraceCat(float vh) {
        int tex;
        int frames;
        float cycleSec;
        float w;
        float h;
        if ("walk".equals(catPose)) {
            tex = texCatWalk; frames = 4; cycleSec = 0.76f; w = 180f; h = 140f;
        } else if ("groom".equals(catPose)) {
            tex = texCatGroom; frames = 4; cycleSec = 2.4f; w = 160f; h = 140f;
        } else if ("nap".equals(catPose)) {
            tex = texCatNap; frames = 2; cycleSec = 3.2f; w = 160f; h = 120f;
        } else {
            tex = texCatSit; frames = 4; cycleSec = 4.0f; w = 160f; h = 140f;
        }
        if (tex == 0) return;

        int frameIdx = ((int) Math.floor((elapsedSec / cycleSec) * frames)) % frames;
        float u0 = frameIdx / (float) frames;
        float u1 = (frameIdx + 1) / (float) frames;
        boolean flip = "walk".equals(catPose) ? !catFacingRight : catFacingRight;
        if (flip) {
            float tmp = u0;
            u0 = u1;
            u1 = tmp;
        }
        float bottomY = vh - 84f;
        drawQuad(tex, catCurX, bottomY - h, catCurX + w, bottomY, u0, 0f, u1, 1f, 1f);
    }

    private void advanceWeatherScrolls(SceneState st, float dt) {
        if (st.isRain) {
            float speedPx = st.isHeavyRain ? 245f : (st.windLvl >= 2 ? 210f : 185f);
            rainScrollPx = (rainScrollPx + speedPx * dt) % 256f;
        }
        if (st.isSnow) {
            snowFgScrollPx = (snowFgScrollPx + (256f / 4.6f) * dt) % 256f;
            snowBgScrollPx = (snowBgScrollPx + (256f / 7.2f) * dt) % 256f;
        }
    }

    private void drawSlantedRain(SceneState st, boolean isStandby, float vw, float vh) {
        if (texRain == 0) return;
        // Positive theta maps streak downward + right when windDir >= 0, down + left when < 0
        float absDeg = st.windLvl >= 2 ? 10f : 6f;
        float theta = (float) Math.toRadians(st.windDir < 0 ? -absDeg : absDeg);
        float c = (float) Math.cos(theta);
        float s = (float) Math.sin(theta);

        float cx = vw * 0.5f;
        float cy = vh * 0.5f;
        float x0 = 0f, y0 = 0f, x1 = vw, y1 = vh;

        quadPos[0] = x0; quadPos[1] = y0;
        quadPos[2] = x1; quadPos[3] = y0;
        quadPos[4] = x0; quadPos[5] = y1;
        quadPos[6] = x1; quadPos[7] = y1;

        for (int i = 0; i < 4; i++) {
            float dx = quadPos[i * 2] - cx;
            float dy = quadPos[i * 2 + 1] - cy;
            quadUv[i * 2] = (dx * c - dy * s + 256f) / 512f;
            quadUv[i * 2 + 1] = (dx * s + dy * c - rainScrollPx + 128f) / 256f;
        }
        drawTexturedBuffers(texRain, isStandby ? 0.92f : 0.85f);

        if (isStandby && texSplash != 0) {
            float[][] splashes = new float[][]{{0.21f, 118f, 0f}, {0.43f, 122f, 0.65f}, {0.66f, 120f, 1.30f}};
            for (int i = 0; i < splashes.length; i++) {
                float phase = ((elapsedSec + splashes[i][2]) % 2.1f) / 2.1f;
                float sc = 0.45f + 0.80f * phase;
                float op = (phase < 0.25f) ? (phase / 0.25f) * 0.42f : 0.42f * (1f - (phase - 0.25f) / 0.75f);
                float sx = vw * splashes[i][0];
                float sy = vh - splashes[i][1];
                float sw = 24f * sc;
                float sh = 7f * sc;
                drawQuad(texSplash, sx - sw * 0.5f, sy - sh * 0.5f, sx + sw * 0.5f, sy + sh * 0.5f, 0f, 0f, 1f, 1f, op);
            }
        }
    }

    private void drawSnow(float vw, float vh) {
        if (texSnowBg != 0) {
            float swayBg = 12f * (float) Math.sin(elapsedSec * (2.0 * Math.PI / 7.2));
            float u0 = (96f - swayBg) / 256f;
            float v0 = (48f - snowBgScrollPx) / 256f;
            drawQuad(texSnowBg, 0f, 0f, vw, vh, u0, v0, u0 + vw / 256f, v0 + vh / 256f, 0.85f);
        }
        if (texSnowFg != 0) {
            float swayFg = 12f * (float) Math.sin(elapsedSec * (2.0 * Math.PI / 4.6));
            float u0 = -swayFg / 256f;
            float v0 = -snowFgScrollPx / 256f;
            drawQuad(texSnowFg, 0f, 0f, vw, vh, u0, v0, u0 + vw / 256f, v0 + vh / 256f, 1f);
        }
    }

    private void drawFog(boolean isStandby, boolean isNight, float vw, float vh) {
        if (texFog == 0) return;
        float bandH = isStandby ? 140f : 86f;
        float drift1 = 72f * (float) Math.sin(elapsedSec * (2.0 * Math.PI / 18.0));
        float drift2 = 72f * (float) Math.sin((elapsedSec + 9.0f) * (2.0 * Math.PI / 24.0));
        float opBase = isNight ? 0.65f : 1f;
        drawQuad(texFog, -100f + drift1, vh * 0.26f, vw + 100f + drift1, vh * 0.26f + bandH, 0f, 0f, 1f, 1f, 0.34f * opBase);
        drawQuad(texFog, -100f + drift2, vh * 0.48f, vw + 100f + drift2, vh * 0.48f + bandH, 0f, 0f, 1f, 1f, 0.24f * opBase);
    }

    private void drawBottomPivotQuad(int tex, float cx, float bottomY, float w, float h, float rad, float alpha) {
        if (tex == 0) return;
        float c = (float) Math.cos(rad);
        float s = (float) Math.sin(rad);
        float hw = w * 0.5f;
        // Corners around pivot (cx, bottomY) in local coords: (-hw, -h), (+hw, -h), (-hw, 0), (+hw, 0)
        float[] lx = new float[]{-hw, hw, -hw, hw};
        float[] ly = new float[]{-h, -h, 0f, 0f};
        for (int i = 0; i < 4; i++) {
            quadPos[i * 2] = cx + lx[i] * c - ly[i] * s;
            quadPos[i * 2 + 1] = bottomY + lx[i] * s + ly[i] * c;
        }
        quadUv[0] = 0f; quadUv[1] = 0f;
        quadUv[2] = 1f; quadUv[3] = 0f;
        quadUv[4] = 0f; quadUv[5] = 1f;
        quadUv[6] = 1f; quadUv[7] = 1f;
        drawTexturedBuffers(tex, alpha);
    }

    private void drawRotatedQuad(int tex, float cx, float cy, float w, float h, float rad, float alpha) {
        drawRotatedQuadTinted(tex, cx, cy, w, h, rad, 1f, 1f, 1f, alpha);
    }

    private void drawRotatedQuadTinted(int tex, float cx, float cy, float w, float h, float rad,
                                       float r, float g, float b, float alpha) {
        if (tex == 0) return;
        float c = (float) Math.cos(rad);
        float s = (float) Math.sin(rad);
        float hw = w * 0.5f;
        float hh = h * 0.5f;
        float[] lx = new float[]{-hw, hw, -hw, hw};
        float[] ly = new float[]{-hh, -hh, hh, hh};
        for (int i = 0; i < 4; i++) {
            quadPos[i * 2] = cx + lx[i] * c - ly[i] * s;
            quadPos[i * 2 + 1] = cy + lx[i] * s + ly[i] * c;
        }
        quadUv[0] = 0f; quadUv[1] = 0f;
        quadUv[2] = 1f; quadUv[3] = 0f;
        quadUv[4] = 0f; quadUv[5] = 1f;
        quadUv[6] = 1f; quadUv[7] = 1f;
        drawTexturedBuffersTinted(tex, r, g, b, alpha);
    }

    private void drawQuad(int tex, float x0, float y0, float x1, float y1, float u0, float v0, float u1, float v1, float alpha) {
        drawQuadTinted(tex, x0, y0, x1, y1, u0, v0, u1, v1, 1f, 1f, 1f, alpha);
    }

    private void drawQuadTinted(int tex, float x0, float y0, float x1, float y1,
                                float u0, float v0, float u1, float v1,
                                float r, float g, float b, float alpha) {
        if (tex == 0) return;
        quadPos[0] = x0; quadPos[1] = y0;
        quadPos[2] = x1; quadPos[3] = y0;
        quadPos[4] = x0; quadPos[5] = y1;
        quadPos[6] = x1; quadPos[7] = y1;

        quadUv[0] = u0; quadUv[1] = v0;
        quadUv[2] = u1; quadUv[3] = v0;
        quadUv[4] = u0; quadUv[5] = v1;
        quadUv[6] = u1; quadUv[7] = v1;
        drawTexturedBuffersTinted(tex, r, g, b, alpha);
    }

    private void drawTexturedBuffers(int tex, float alpha) {
        drawTexturedBuffersTinted(tex, 1f, 1f, 1f, alpha);
    }

    private void drawTexturedBuffersTinted(int tex, float r, float g, float b, float alpha) {
        quadPosBuf.position(0);
        quadPosBuf.put(quadPos);
        quadPosBuf.position(0);

        quadUvBuf.position(0);
        quadUvBuf.put(quadUv);
        quadUvBuf.position(0);

        if (activeProgram != texProgram) {
            deactivateCurrentProgram();
            GLES20.glUseProgram(texProgram);
            GLES20.glUniform2f(tScreenLoc, screenW, screenH);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
            GLES20.glUniform1i(tTexLoc, 0);
            GLES20.glEnableVertexAttribArray(tPosLoc);
            GLES20.glEnableVertexAttribArray(tUvLoc);
            activeProgram = texProgram;
        }
        GLES20.glUniform4f(tTintLoc, r * alpha, g * alpha, b * alpha, alpha);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex);

        GLES20.glVertexAttribPointer(tPosLoc, 2, GLES20.GL_FLOAT, false, 0, quadPosBuf);
        GLES20.glVertexAttribPointer(tUvLoc, 2, GLES20.GL_FLOAT, false, 0, quadUvBuf);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
    }

    private void addBatchQuad(float x0, float y0, float x1, float y1, float alpha) {
        if (batchQuadCount >= MAX_BATCH_QUADS) return;
        int o = batchQuadCount * 6 * BATCH_FLOATS_PER_VERT;
        // Triangle 1: (x0,y0), (x1,y0), (x0,y1)
        batchVerts[o] = x0; batchVerts[o + 1] = y0; batchVerts[o + 2] = 0f; batchVerts[o + 3] = 0f; batchVerts[o + 4] = alpha;
        batchVerts[o + 5] = x1; batchVerts[o + 6] = y0; batchVerts[o + 7] = 1f; batchVerts[o + 8] = 0f; batchVerts[o + 9] = alpha;
        batchVerts[o + 10] = x0; batchVerts[o + 11] = y1; batchVerts[o + 12] = 0f; batchVerts[o + 13] = 1f; batchVerts[o + 14] = alpha;
        // Triangle 2: (x1,y0), (x1,y1), (x0,y1)
        batchVerts[o + 15] = x1; batchVerts[o + 16] = y0; batchVerts[o + 17] = 1f; batchVerts[o + 18] = 0f; batchVerts[o + 19] = alpha;
        batchVerts[o + 20] = x1; batchVerts[o + 21] = y1; batchVerts[o + 22] = 1f; batchVerts[o + 23] = 1f; batchVerts[o + 24] = alpha;
        batchVerts[o + 25] = x0; batchVerts[o + 26] = y1; batchVerts[o + 27] = 0f; batchVerts[o + 28] = 1f; batchVerts[o + 29] = alpha;
        batchQuadCount++;
    }

    private void flushBatchQuads(int tex, float r, float g, float b, boolean additive) {
        if (tex == 0 || batchQuadCount <= 0) return;
        int floatCount = batchQuadCount * 6 * BATCH_FLOATS_PER_VERT;
        batchBuf.position(0);
        batchBuf.put(batchVerts, 0, floatCount);
        batchBuf.position(0);

        if (activeProgram != batchProgram) {
            deactivateCurrentProgram();
            GLES20.glUseProgram(batchProgram);
            GLES20.glUniform2f(bScreenLoc, screenW, screenH);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
            GLES20.glUniform1i(bTexLoc, 0);
            GLES20.glEnableVertexAttribArray(bPosLoc);
            GLES20.glEnableVertexAttribArray(bUvLoc);
            GLES20.glEnableVertexAttribArray(bAlphaLoc);
            activeProgram = batchProgram;
        }
        if (additive) {
            GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE);
        }
        GLES20.glUniform3f(bRgbLoc, r, g, b);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex);

        batchBuf.position(0);
        GLES20.glVertexAttribPointer(bPosLoc, 2, GLES20.GL_FLOAT, false, BATCH_STRIDE_BYTES, batchBuf);
        batchBuf.position(2);
        GLES20.glVertexAttribPointer(bUvLoc, 2, GLES20.GL_FLOAT, false, BATCH_STRIDE_BYTES, batchBuf);
        batchBuf.position(4);
        GLES20.glVertexAttribPointer(bAlphaLoc, 1, GLES20.GL_FLOAT, false, BATCH_STRIDE_BYTES, batchBuf);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, batchQuadCount * 6);

        if (additive) {
            GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA);
        }
        batchQuadCount = 0;
    }

    private void ensureActiveForegroundTexture(String scene) {
        String safe = ("night".equals(scene) || "rain".equals(scene) || "sunset".equals(scene)) ? scene : "day";
        if (safe.equals(loadedFgScene) && texFg != 0) return;

        if (texFg != 0) {
            int[] del = new int[]{texFg};
            GLES20.glDeleteTextures(1, del, 0);
            texFg = 0;
        }
        int[] dims = new int[2];
        texFg = loadAssetTexture("ui/img/" + safe + "_fg.webp", false, true, dims);
        if (texFg != 0) {
            fgW = dims[0];
            fgH = dims[1];
            loadedFgScene = safe;
        }
    }

    private void loadStaticAssetTextures() {
        int[] dims = new int[2];
        texEiffelDark = loadAssetTexture("ui/img/eiffel_dark_lattice.webp", false, true, dims);
        texEiffelGold = loadAssetTexture("ui/img/eiffel_gold_lattice.webp", false, true, dims);
        texPhareBeam = loadAssetTexture("ui/img/phare_beam.png", false, true, dims);
        texSparkleDiamond = loadAssetTexture("ui/img/sparkle_diamond.png", false, false, dims);

        texRain = loadAssetTexture("ui/img/rain_fg.png", true, false, dims);
        texSnowBg = loadAssetTexture("ui/img/snow_bg.png", true, false, dims);
        texSnowFg = loadAssetTexture("ui/img/snow_fg.png", true, false, dims);

        texCloudDay1 = loadAssetTexture("ui/img/cloud_day_1.png", false, true, dims);
        texCloudDay2 = loadAssetTexture("ui/img/cloud_day_2.png", false, true, dims);
        texCloudOver1 = loadAssetTexture("ui/img/cloud_overcast_1.png", false, true, dims);
        texCloudOver2 = loadAssetTexture("ui/img/cloud_overcast_2.png", false, true, dims);
        texCloudNight = loadAssetTexture("ui/img/cloud_night_1.png", false, true, dims);

        texPlantFern = loadAssetTexture("ui/img/plant_fern_sway.png", false, true, dims);
        if (texPlantFern != 0) { plantFernW = dims[0]; plantFernH = dims[1]; }
        texPlantPot = loadAssetTexture("ui/img/plant_pot_sway.png", false, true, dims);
        if (texPlantPot != 0) { plantPotW = dims[0]; plantPotH = dims[1]; }

        texCatSit = loadAssetTexture("ui/img/cat_sit_sheet.png", false, true, dims);
        texCatGroom = loadAssetTexture("ui/img/cat_groom_sheet.png", false, true, dims);
        texCatWalk = loadAssetTexture("ui/img/cat_walk_sheet.png", false, true, dims);
        texCatNap = loadAssetTexture("ui/img/cat_nap_sheet.png", false, true, dims);
    }

    private void createProceduralTextures() {
        texSunDisc = buildSunDiscTexture(0xFFF7DF75);
        texSunDiscSunset = buildSunDiscTexture(0xFFF9A03F);
        texSunRaysDay = buildSunRaysTexture(0xFF1C1917);
        texSunRaysSunset = buildSunRaysTexture(0xFFD96B27);
        texStar = buildStarTexture();
        texBird = buildBirdTexture();
        texSplash = buildSplashTexture();
        texFog = buildFogTexture();
        rebuildMoonTexture(0.5f);
    }

    private int buildSunDiscTexture(int fillColor) {
        Bitmap bmp = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        float scale = 128f / 110f;
        p.setStyle(Paint.Style.FILL);
        p.setColor(fillColor);
        c.drawCircle(55f * scale, 55f * scale, 24f * scale, p);
        p.setStyle(Paint.Style.STROKE);
        p.setColor(0xFF1C1917);
        p.setStrokeWidth(3f * scale);
        c.drawCircle(55f * scale, 55f * scale, 24f * scale, p);
        return uploadBitmapTexture(bmp, false, true);
    }

    private int buildSunRaysTexture(int rayColor) {
        Bitmap bmp = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        float scale = 128f / 110f;
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeWidth(3f * scale);
        p.setColor(rayColor);
        float[][] segs = new float[][]{
                {55, 6, 55, 18}, {55, 92, 55, 104}, {6, 55, 18, 55}, {92, 55, 104, 55},
                {20, 20, 29, 29}, {81, 81, 90, 90}, {90, 20, 81, 29}, {29, 81, 20, 90}
        };
        for (int i = 0; i < segs.length; i++) {
            c.drawLine(segs[i][0] * scale, segs[i][1] * scale, segs[i][2] * scale, segs[i][3] * scale, p);
        }
        return uploadBitmapTexture(bmp, false, true);
    }

    private void rebuildMoonTexture(float phase) {
        builtMoonPhase = phase;
        if (texMoon != 0) {
            int[] del = new int[]{texMoon};
            GLES20.glDeleteTextures(1, del, 0);
            texMoon = 0;
        }
        Bitmap bmp = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        float scale = 128f / 56f;
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        // Dark lunar shadow base
        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.argb(217, 20, 30, 54));
        c.drawCircle(28f * scale, 28f * scale, 18f * scale, p);

        // Crescent / gibbous sunlit limb matching SVG lunarPhaseSvg
        float illum = (1f - (float) Math.cos(phase * 2.0 * Math.PI)) * 0.5f;
        float rx = Math.max(1f, Math.abs((float) Math.cos(phase * 2.0 * Math.PI)) * 18f);
        RectF circleOval = new RectF((28f - 18f) * scale, (28f - 18f) * scale, (28f + 18f) * scale, (28f + 18f) * scale);
        RectF innerOval = new RectF((28f - rx) * scale, (28f - 18f) * scale, (28f + rx) * scale, (28f + 18f) * scale);
        Path lit = new Path();
        if (phase <= 0.5f) {
            lit.arcTo(circleOval, -90f, 180f, true);
            lit.arcTo(innerOval, 90f, (phase < 0.25f) ? -180f : 180f, false);
        } else {
            lit.arcTo(circleOval, 90f, 180f, true);
            lit.arcTo(innerOval, -90f, (phase < 0.75f) ? 180f : -180f, false);
        }
        lit.close();
        p.setColor(0xFFFFF4C2);
        c.drawPath(lit, p);
        p.setStyle(Paint.Style.STROKE);
        p.setColor(0xFF1C1917);
        p.setStrokeWidth(2.2f * scale);
        c.drawPath(lit, p);
        c.drawCircle(28f * scale, 28f * scale, 18f * scale, p);

        if (illum > 0.35f) {
            p.setStyle(Paint.Style.FILL);
            p.setColor(Color.argb(36, 28, 25, 23));
            c.drawCircle(33f * scale, 22f * scale, 2.2f * scale, p);
            c.drawCircle(25f * scale, 34f * scale, 2.8f * scale, p);
        }
        texMoon = uploadBitmapTexture(bmp, false, true);
    }

    private int buildStarTexture() {
        Bitmap bmp = Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        c.rotate(45f, 12f, 12f);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xFFFFFDF6);
        c.drawRect(6f, 6f, 18f, 18f, p);
        p.setStyle(Paint.Style.STROKE);
        p.setColor(0xFF070A12);
        p.setStrokeWidth(2.2f);
        c.drawRect(6f, 6f, 18f, 18f, p);
        return uploadBitmapTexture(bmp, false, false);
    }

    private int buildBirdTexture() {
        Bitmap bmp = Bitmap.createBitmap(96, 40, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setColor(0xFF1C1917);
        float sx = 96f / 46f;
        float sy = 40f / 20f;
        p.setStrokeWidth(2.2f * sx);
        Path p1 = new Path();
        p1.moveTo(4f * sx, 13f * sy);
        p1.quadTo(11f * sx, 4f * sy, 18f * sx, 11f * sy);
        p1.quadTo(25f * sx, 4f * sy, 32f * sx, 11f * sy);
        c.drawPath(p1, p);
        p.setStrokeWidth(1.8f * sx);
        Path p2 = new Path();
        p2.moveTo(22f * sx, 6f * sy);
        p2.quadTo(27f * sx, 1f * sy, 32f * sx, 5f * sy);
        p2.quadTo(37f * sx, 1f * sy, 42f * sx, 5f * sy);
        c.drawPath(p2, p);
        return uploadBitmapTexture(bmp, false, true);
    }

    private int buildSplashTexture() {
        Bitmap bmp = Bitmap.createBitmap(48, 16, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(2.4f);
        p.setColor(Color.argb(175, 206, 232, 255));
        c.drawOval(new RectF(3f, 2f, 45f, 14f), p);
        return uploadBitmapTexture(bmp, false, false);
    }

    private int buildFogTexture() {
        Bitmap bmp = Bitmap.createBitmap(4, 64, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        Paint p = new Paint();
        android.graphics.LinearGradient lg = new android.graphics.LinearGradient(
                0f, 0f, 0f, 64f,
                new int[]{Color.argb(0, 255, 253, 246), Color.argb(255, 255, 253, 246), Color.argb(0, 255, 253, 246)},
                new float[]{0f, 0.5f, 1f},
                Shader.TileMode.CLAMP);
        p.setShader(lg);
        c.drawRect(0f, 0f, 4f, 64f, p);
        return uploadBitmapTexture(bmp, false, false);
    }

    private static boolean isPow2(int v) {
        return v > 0 && (v & (v - 1)) == 0;
    }

    private int loadAssetTexture(String assetPath, boolean repeat, boolean mipmap, int[] outDims) {
        InputStream is = null;
        try {
            is = assets.open(assetPath);
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inScaled = false;
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            Bitmap bmp = BitmapFactory.decodeStream(is, null, opts);
            if (bmp == null) {
                Log.w(TAG, "Null bitmap for " + assetPath);
                return 0;
            }
            if (outDims != null && outDims.length >= 2) {
                outDims[0] = bmp.getWidth();
                outDims[1] = bmp.getHeight();
            }
            return uploadBitmapTexture(bmp, repeat, mipmap);
        } catch (Exception e) {
            Log.e(TAG, "Failed to load texture " + assetPath, e);
            return 0;
        } finally {
            if (is != null) {
                try { is.close(); } catch (Exception ignored) {}
            }
        }
    }

    private int uploadBitmapTexture(Bitmap bmp, boolean repeat, boolean mipmap) {
        int[] texIds = new int[1];
        GLES20.glGenTextures(1, texIds, 0);
        int tid = texIds[0];
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tid);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        int wrap = repeat ? GLES20.GL_REPEAT : GLES20.GL_CLAMP_TO_EDGE;
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, wrap);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, wrap);
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0);

        boolean canMip = mipmap && (supportsNpotMipmap || (isPow2(bmp.getWidth()) && isPow2(bmp.getHeight())));
        boolean mipOk = false;
        if (canMip) {
            while (GLES20.glGetError() != GLES20.GL_NO_ERROR) {}
            GLES20.glGenerateMipmap(GLES20.GL_TEXTURE_2D);
            int err = GLES20.glGetError();
            if (err == GLES20.GL_NO_ERROR) {
                mipOk = true;
            } else {
                Log.w(TAG, "glGenerateMipmap err=0x" + Integer.toHexString(err)
                        + " size=" + bmp.getWidth() + "x" + bmp.getHeight());
            }
        }
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER,
                mipOk ? GLES20.GL_LINEAR_MIPMAP_LINEAR : GLES20.GL_LINEAR);
        bmp.recycle();
        return tid;
    }

    private static int createProgram(String vsSrc, String fsSrc) {
        int vs = compileShader(GLES20.GL_VERTEX_SHADER, vsSrc);
        int fs = compileShader(GLES20.GL_FRAGMENT_SHADER, fsSrc);
        int prog = GLES20.glCreateProgram();
        GLES20.glAttachShader(prog, vs);
        GLES20.glAttachShader(prog, fs);
        GLES20.glLinkProgram(prog);
        int[] linkStatus = new int[1];
        GLES20.glGetProgramiv(prog, GLES20.GL_LINK_STATUS, linkStatus, 0);
        if (linkStatus[0] == 0) {
            Log.e(TAG, "Program link error: " + GLES20.glGetProgramInfoLog(prog));
            GLES20.glDeleteProgram(prog);
            return 0;
        }
        GLES20.glDeleteShader(vs);
        GLES20.glDeleteShader(fs);
        return prog;
    }

    private static int compileShader(int type, String src) {
        int sh = GLES20.glCreateShader(type);
        GLES20.glShaderSource(sh, src);
        GLES20.glCompileShader(sh);
        int[] compiled = new int[1];
        GLES20.glGetShaderiv(sh, GLES20.GL_COMPILE_STATUS, compiled, 0);
        if (compiled[0] == 0) {
            Log.e(TAG, "Shader compile error: " + GLES20.glGetShaderInfoLog(sh));
            GLES20.glDeleteShader(sh);
            return 0;
        }
        return sh;
    }
}
