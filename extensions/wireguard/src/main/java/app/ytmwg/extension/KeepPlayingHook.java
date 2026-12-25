package app.ytmwg.extension;

import android.content.Context;
import android.util.Log;

/**
 * Keeps YouTube Music's foreground media service playing when the app is swiped away from Recents,
 * matching Samsung Music's persistent background playback behavior.
 */
@SuppressWarnings("unused")
public final class KeepPlayingHook {
    private static final String TAG = "YtmKeepPlaying";

    private KeepPlayingHook() {
    }

    /**
     * Injection point at index 0 of Service.onTaskRemoved(Intent).
     *
     * @return true to ignore onTaskRemoved() and keep playback running in background.
     */
    public static boolean shouldKeepPlayingOnTaskRemoved() {
        try {
            Context ctx = WireGuardEngine.getContext();
            if (ctx == null) {
                return true;
            }
            boolean keep = WireGuardConfig.isKeepPlayingOnTaskRemoved(ctx);
            if (keep) {
                Log.i(TAG, "Ignoring onTaskRemoved() to keep background playback alive");
            }
            return keep;
        } catch (Throwable ex) {
            Log.e(TAG, "shouldKeepPlayingOnTaskRemoved failure", ex);
            return true;
        }
    }
}
