package com.sobamemil.wallpad;

/**
 * Pure zero-Android-dependency schedule, geometry, and sparkle lattice data
 * for the remastered Parisian Eiffel Tower renderer (Mali-400 MP2 friendly).
 */
public final class EiffelLightingSchedule {
    public static final int EIFFEL_OFF = 0;
    public static final int EIFFEL_GOLD = 1;
    public static final int EIFFEL_GOLD_SPARKLE = 2;
    public static final int EIFFEL_WHITE = 3;

    /** Normalized V coordinate of the summit lighthouse lantern inside 512x1024 POT tower texture. */
    public static final float LANTERN_V = 0.1513f;

    public static final class SceneGeometry {
        public final float emptyMaxX;
        public final float emptyMaxY;
        public final float opaqueStartY;
        public final float towerCx;
        public final float towerTopY;
        public final float towerW;
        public final float towerH;

        SceneGeometry(float emptyMaxX, float emptyMaxY, float opaqueStartY,
                      float towerCx, float towerTopY, float towerW, float towerH) {
            this.emptyMaxX = emptyMaxX;
            this.emptyMaxY = emptyMaxY;
            this.opaqueStartY = opaqueStartY;
            this.towerCx = towerCx;
            this.towerTopY = towerTopY;
            this.towerW = towerW;
            this.towerH = towerH;
        }
    }

    private static final SceneGeometry GEOM_DAY =
            new SceneGeometry(1375f, 364f, 514f, 1153f, 56f, 286f, 572f);
    private static final SceneGeometry GEOM_SUNSET =
            new SceneGeometry(1494f, 447f, 652f, 1272f, 96f, 344f, 688f);
    private static final SceneGeometry GEOM_RAIN =
            new SceneGeometry(1395f, 396f, 562f, 1175f, 64f, 312f, 624f);
    private static final SceneGeometry GEOM_NIGHT =
            new SceneGeometry(1471f, 440f, 616f, 1263f, 84f, 332f, 664f);

    private EiffelLightingSchedule() {
    }

    public static SceneGeometry geometryFor(String scene) {
        if ("sunset".equals(scene)) return GEOM_SUNSET;
        if ("rain".equals(scene)) return GEOM_RAIN;
        if ("night".equals(scene)) return GEOM_NIGHT;
        return GEOM_DAY;
    }

    /**
     * Authentic Parisian Eiffel Tower night illumination schedule:
     * - Daytime (!isNight): dark bronze-iron silhouette (EIFFEL_OFF).
     * - Evening golden hours (up to 23:44, plus daytime forced-night preview):
     *   warm Pierre Bideau internal golden floodlights (EIFFEL_GOLD), with 5-minute
     *   hourly diamond sparkles on the hour (minute 0..4 -> EIFFEL_GOLD_SPARKLE).
     * - Final show "White Eiffel" (La Tour Eiffel Blanche): golden floodlights turn OFF,
     *   leaving pure white-silver diamond strobes on the dark steel silhouette at
     *   23:45-23:49 (current Paris closing show) as well as 00:00-00:04 & 01:00-01:04
     *   (classic midnight / 1 AM finale).
     * - Late-night lights-out (23:50-23:59, 00:05-00:59, 01:05-05:59): dark iron silhouette
     *   (EIFFEL_OFF) while the rotating summit beacon (Phare) continues gently sweeping.
     */
    public static int resolveLightingMode(boolean isNight, int hourOfDay, int minute) {
        if (!isNight) return EIFFEL_OFF;
        int h = ((hourOfDay % 24) + 24) % 24;
        int m = Math.max(0, Math.min(59, minute));

        boolean isWhiteWindow =
                (h == 23 && m >= 45 && m < 50)
                        || (h == 0 && m < 5)
                        || (h == 1 && m < 5);
        if (isWhiteWindow) {
            return EIFFEL_WHITE;
        }

        boolean isLightsOut =
                (h == 23 && m >= 50)
                        || (h >= 0 && h < 6);
        if (isLightsOut) {
            return EIFFEL_OFF;
        }

        return (m < 5) ? EIFFEL_GOLD_SPARKLE : EIFFEL_GOLD;
    }

    /** The iconic dual rotating summit searchlight (Phare) sweeps throughout night hours. */
    public static boolean isPhareBeaconActive(boolean isNight) {
        return isNight;
    }

    /**
     * Computes a crisp xenon strobe brightness in [0..1] for a given steel-lattice node.
     * Uses two incommensurate sine waves raised to a high power so bulbs flash cleanly
     * and independently like the real 20,000-bulb Scintillement show.
     */
    public static float computeSparklePulse(float elapsedSec, float nodePhase, int nodeIndex, boolean whiteMode) {
        float freq = 2.1f + (nodeIndex % 7) * 0.36f;
        float w1 = (float) Math.sin(elapsedSec * freq + nodePhase);
        float w2 = (float) Math.sin(elapsedSec * (freq * 0.618f) + nodePhase * 1.73f);
        float combined = 0.5f * (w1 + w2);
        float threshold = whiteMode ? 0.36f : 0.48f;
        if (combined <= threshold) return 0f;
        float norm = (combined - threshold) / (1f - threshold);
        return norm * norm;
    }

    /**
     * 109 verified steel-lattice coordinates {u, v, phase} sampled exclusively on real
     * Eiffel Tower iron girders (alpha > 185 in 512x1024 POT texture).
     */
    public static final float[][] SPARKLE_NODES = new float[][]{
            {0.5625f, 0.5527f, 3.188f}, {0.457f, 0.4072f, 2.105f}, {0.4648f, 0.6924f, 5.7f}, {0.2324f, 0.8486f, 4.836f},
            {0.7109f, 0.8379f, 6.118f}, {0.4434f, 0.5742f, 0.883f}, {0.3887f, 0.8193f, 3.402f}, {0.5332f, 0.2363f, 1.112f},
            {0.4922f, 0.3076f, 6.096f}, {0.498f, 0.3604f, 5.196f}, {0.5684f, 0.7129f, 4.13f}, {0.4609f, 0.7246f, 3.785f},
            {0.6133f, 0.7441f, 5.123f}, {0.3105f, 0.7744f, 4.355f}, {0.7852f, 0.8232f, 3.717f}, {0.541f, 0.627f, 5.923f},
            {0.418f, 0.625f, 0.984f}, {0.5098f, 0.2832f, 2.481f}, {0.4395f, 0.5312f, 1.347f}, {0.7324f, 0.7686f, 3.14f},
            {0.4688f, 0.1523f, 1.978f}, {0.416f, 0.7725f, 5.424f}, {0.5586f, 0.5859f, 1.694f}, {0.5293f, 0.1748f, 2.88f},
            {0.5254f, 0.8203f, 2.509f}, {0.5332f, 0.1475f, 3.462f}, {0.498f, 0.5234f, 0.912f}, {0.6797f, 0.7236f, 0.756f},
            {0.5469f, 0.8438f, 0.354f}, {0.4805f, 0.1914f, 4.216f}, {0.3203f, 0.8193f, 0.622f}, {0.3613f, 0.6514f, 3.704f},
            {0.5645f, 0.7607f, 4.074f}, {0.6289f, 0.8457f, 3.722f}, {0.5586f, 0.4326f, 1.828f}, {0.5f, 0.4648f, 4.915f},
            {0.5547f, 0.3525f, 5.847f}, {0.4824f, 0.6201f, 6.152f}, {0.3613f, 0.7881f, 0.436f}, {0.5898f, 0.6094f, 2.986f},
            {0.373f, 0.7275f, 6.169f}, {0.5195f, 0.416f, 3.263f}, {0.3945f, 0.5967f, 5.653f}, {0.4766f, 0.2246f, 5.736f},
            {0.6875f, 0.7949f, 1.819f}, {0.3555f, 0.8398f, 2.156f}, {0.4688f, 0.8271f, 4.328f}, {0.5215f, 0.7949f, 2.384f},
            {0.4531f, 0.6543f, 2.868f}, {0.5625f, 0.6641f, 2.74f}, {0.4883f, 0.4961f, 3.96f}, {0.6309f, 0.6318f, 5.816f},
            {0.3086f, 0.8496f, 5.078f}, {0.5527f, 0.4678f, 1.863f}, {0.5293f, 0.7393f, 2.497f}, {0.4434f, 0.4336f, 3.287f},
            {0.3672f, 0.6816f, 0.087f}, {0.4219f, 0.7441f, 5.862f}, {0.5176f, 0.5684f, 2.519f}, {0.7461f, 0.7988f, 4.387f},
            {0.5039f, 0.3857f, 1.328f}, {0.5156f, 0.7051f, 4.828f}, {0.6953f, 0.749f, 0.042f}, {0.6426f, 0.8135f, 4.095f},
            {0.4961f, 0.8525f, 5.972f}, {0.582f, 0.8145f, 4.985f}, {0.6641f, 0.6865f, 2.121f}, {0.3984f, 0.8535f, 1.868f},
            {0.5879f, 0.5137f, 1.336f}, {0.4395f, 0.4688f, 4.019f}, {0.3711f, 0.7578f, 3.665f}, {0.4531f, 0.8018f, 6.282f},
            {0.5469f, 0.3125f, 4.147f}, {0.6211f, 0.7715f, 2.542f}, {0.6191f, 0.667f, 2.885f}, {0.3203f, 0.7324f, 2.597f},
            {0.4707f, 0.7559f, 1.453f}, {0.4199f, 0.709f, 1.702f}, {0.4414f, 0.2861f, 4.187f}, {0.5117f, 0.6592f, 3.72f},
            {0.5312f, 0.2031f, 0.781f}, {0.4648f, 0.3369f, 3.81f}, {0.623f, 0.5898f, 2.342f}, {0.459f, 0.2578f, 5.934f},
            {0.2637f, 0.7939f, 0.663f}, {0.2637f, 0.8223f, 2.514f}, {0.4707f, 0.5518f, 3.452f}, {0.3301f, 0.7021f, 0.26f},
            {0.6133f, 0.5645f, 5.251f}, {0.2051f, 0.8232f, 1.951f}, {0.4082f, 0.5547f, 3.036f}, {0.7988f, 0.8516f, 2.447f},
            {0.4453f, 0.3809f, 2.919f}, {0.5781f, 0.7861f, 3.977f}, {0.4355f, 0.4961f, 0.437f}, {0.5703f, 0.4023f, 1.681f},
            {0.6133f, 0.6963f, 3.57f}, {0.543f, 0.5f, 5.269f}, {0.4492f, 0.5996f, 0.341f}, {0.4238f, 0.6768f, 0.584f},
            {0.5469f, 0.2646f, 4.842f}, {0.4355f, 0.3154f, 4.029f}, {0.5098f, 0.5947f, 0.612f}, {0.5918f, 0.4844f, 5.522f},
            {0.5703f, 0.377f, 4.422f}, {0.5156f, 0.3359f, 5.903f}, {0.6055f, 0.5391f, 1.34f}, {0.4961f, 0.4395f, 3.296f},
            {0.3672f, 0.625f, 0.429f}
    };
}
