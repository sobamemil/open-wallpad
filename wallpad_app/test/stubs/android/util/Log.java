package android.util;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class Log {
    private static final List<String> records =
            Collections.synchronizedList(new ArrayList<String>());

    public static void clear() {
        records.clear();
    }

    public static List<String> messages() {
        synchronized (records) {
            return new ArrayList<String>(records);
        }
    }

    private static int record(String level, String tag, String msg) {
        records.add(level + "/" + tag + ": " + msg);
        return 0;
    }

    public static int i(String tag, String msg) { return record("I", tag, msg); }

    public static int w(String tag, String msg) { return record("W", tag, msg); }

    public static int w(String tag, String msg, Throwable tr) { return record("W", tag, msg); }

    public static int e(String tag, String msg) { return record("E", tag, msg); }

    public static int e(String tag, String msg, Throwable tr) { return record("E", tag, msg); }

    public static int d(String tag, String msg) { return record("D", tag, msg); }
}
