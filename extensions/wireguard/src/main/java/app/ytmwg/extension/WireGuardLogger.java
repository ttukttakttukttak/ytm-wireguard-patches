package app.ytmwg.extension;

import android.util.Log;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Thread-safe ring buffer for engine logs mirrored to Android logcat.
 */
final class WireGuardLogger {
    private static final String TAG = "YtmWireGuard";
    private static final int MAX_LOG_LINES = 300;
    private static final Deque<String> LOG_RING = new ArrayDeque<>(MAX_LOG_LINES);

    private WireGuardLogger() {
    }

    static void append(String msg) {
        Log.i(TAG, msg);
        synchronized (LOG_RING) {
            if (LOG_RING.size() >= MAX_LOG_LINES) {
                LOG_RING.removeFirst();
            }
            LOG_RING.addLast(msg);
        }
    }

    static String getLogs() {
        synchronized (LOG_RING) {
            StringBuilder sb = new StringBuilder();
            for (String line : LOG_RING) {
                sb.append(line).append('\n');
            }
            return sb.toString();
        }
    }

    static void clear() {
        synchronized (LOG_RING) {
            LOG_RING.clear();
        }
    }
}
