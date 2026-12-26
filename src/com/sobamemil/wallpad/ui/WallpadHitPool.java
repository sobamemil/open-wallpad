package com.sobamemil.wallpad.ui;

/**
 * Fixed-size pre-allocated touch hit-test registry. Zero object allocation per onDraw.
 */
public final class WallpadHitPool {
    public static final int MAX_HITS = 160;

    public static final int KIND_NONE = 0;
    public static final int KIND_TAB = 1;
    public static final int KIND_BRAND = 2;
    public static final int KIND_OPEN_SETTINGS = 4;
    public static final int KIND_THEME_TOGGLE = 5;
    public static final int KIND_ENTER_STANDBY = 6;
    public static final int KIND_WAKE_STANDBY = 7;
    public static final int KIND_WAKE_SLEEP = 8;
    public static final int KIND_MODAL_BACKDROP = 9;
    public static final int KIND_CLOSE_SETTINGS = 10;
    public static final int KIND_CLOSE_WEATHER = 11;
    public static final int KIND_CLOSE_OUTLETS = 13;
    public static final int KIND_CONFIRM_CANCEL = 14;
    public static final int KIND_CONFIRM_OK = 15;
    public static final int KIND_BANNER_OPEN_LOBBY = 16;
    public static final int KIND_BANNER_OPEN_FRONT = 17;
    public static final int KIND_BANNER_VIDEO_CALL = 18;
    public static final int KIND_BANNER_DISMISS_CALL = 19;
    public static final int KIND_BANNER_DISMISS_EVENT = 20;
    public static final int KIND_QUICK_LIGHT = 21;
    public static final int KIND_FULL_LIGHT = 22;
    public static final int KIND_OUTLET = 23;
    public static final int KIND_BOILER_TOGGLE = 24;
    public static final int KIND_BOILER_STEP = 25;
    public static final int KIND_MAT_TOGGLE = 26;
    public static final int KIND_MAT_STEP = 27;
    public static final int KIND_FAN_SPEED = 28;
    public static final int KIND_BRIGHT_DAY = 29;
    public static final int KIND_BRIGHT_NIGHT = 30;
    public static final int KIND_SLEEP_MODE = 31;
    public static final int KIND_VOICE_TOGGLE = 32;
    public static final int KIND_QUIET_TOGGLE = 33;
    public static final int KIND_VOICE_PROFILE = 34;
    public static final int KIND_THEME_SET = 35;
    public static final int KIND_STANDBY_SEC = 36;
    public static final int KIND_COVER = 37;
    public static final int KIND_VAC_SCRIPT = 44;
    public static final int KIND_LAUNCH_APP = 45;
    public static final int KIND_VPAGE = 46;
    public static final int KIND_NAMED_ACT = 47;
    public static final int KIND_AIRCON_TOGGLE = 48;
    public static final int KIND_AIRCON_STEP = 49;
    public static final int KIND_CURTAIN_CMD = 50;
    public static final int KIND_DOORLOCK_TOGGLE = 51;
    public static final int KIND_LIGHT_DIM_STEP = 52;
    public static final int KIND_HA_APPLIANCE_TOGGLE = 53;
    public static final int KIND_PIN_REGEN = 54;
    public static final int KIND_UPDATE_CHECK = 55;
    public static final int KIND_UPDATE_INSTALL = 56;
    public static final int KIND_AUTO_UPDATE_TOGGLE = 57;
    public static final int KIND_FACTORY_RESET = 58;
    public static final int KIND_REMOTE_DOOR_TOGGLE = 59;
    public static final int KIND_OPEN_QR_MODAL = 60;
    public static final int KIND_CLOSE_QR_MODAL = 61;
    public static final int KIND_THEME_PACK_SET = 62;

    public static final class HitBox {
        public int left;
        public int top;
        public int right;
        public int bottom;
        public int kind;
        public String arg1;
        public String arg2;
        public int intArg;
        public boolean instantOnDown;
        public boolean pressable;
        public boolean smallPress;
    }

    public final HitBox[] items = new HitBox[MAX_HITS];
    public int count = 0;

    public WallpadHitPool() {
        for (int i = 0; i < MAX_HITS; i++) {
            items[i] = new HitBox();
        }
    }

    public void reset() {
        count = 0;
    }

    public void add(int left, int top, int right, int bottom, int kind,
                    String arg1, String arg2, int intArg,
                    boolean instantOnDown, boolean pressable, boolean smallPress) {
        if (count >= MAX_HITS) return;
        HitBox h = items[count++];
        h.left = left;
        h.top = top;
        h.right = right;
        h.bottom = bottom;
        h.kind = kind;
        h.arg1 = arg1;
        h.arg2 = arg2;
        h.intArg = intArg;
        h.instantOnDown = instantOnDown;
        h.pressable = pressable;
        h.smallPress = smallPress;
    }

    public int hitTest(int x, int y) {
        for (int i = count - 1; i >= 0; i--) {
            HitBox h = items[i];
            if (x >= h.left && x <= h.right && y >= h.top && y <= h.bottom) {
                return i;
            }
        }
        return -1;
    }
}
