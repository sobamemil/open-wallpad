package android.content;

public class Intent {
    public static final int FLAG_ACTIVITY_NEW_TASK = 0x10000000;
    public static final int FLAG_ACTIVITY_SINGLE_TOP = 0x20000000;

    public Intent() {}

    public Intent(String action) {}

    public Intent(Context packageContext, Class<?> cls) {}

    public Intent addFlags(int flags) { return this; }

    public Intent putExtra(String name, String value) { return this; }

    public Intent putExtra(String name, boolean value) { return this; }

    public Intent putExtra(String name, int value) { return this; }
}
