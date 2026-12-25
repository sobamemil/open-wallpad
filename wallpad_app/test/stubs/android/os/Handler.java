package android.os;

import java.util.ArrayList;
import java.util.List;

public class Handler {
    public static final class DelayedTask {
        public final Runnable runnable;
        public final long delayMs;

        DelayedTask(Runnable runnable, long delayMs) {
            this.runnable = runnable;
            this.delayMs = delayMs;
        }
    }

    public final List<DelayedTask> delayedTasks = new ArrayList<DelayedTask>();

    public Handler() {}

    public Handler(Looper looper) {}

    public boolean post(Runnable r) {
        return true;
    }

    public boolean postDelayed(Runnable r, long delayMillis) {
        delayedTasks.add(new DelayedTask(r, delayMillis));
        return true;
    }

    public void removeCallbacks(Runnable r) {
        for (int i = delayedTasks.size() - 1; i >= 0; i--) {
            if (delayedTasks.get(i).runnable == r) {
                delayedTasks.remove(i);
            }
        }
    }

    public long lastDelayFor(Runnable r) {
        for (int i = delayedTasks.size() - 1; i >= 0; i--) {
            DelayedTask task = delayedTasks.get(i);
            if (task.runnable == r) {
                return task.delayMs;
            }
        }
        return -1L;
    }
}
