package castech.emvtxn;

import android.app.Activity;

/**
 * UI-01 (6.2.30): short on-screen messages. They show in a bar at the top of the screen,
 * under the title bar ({@link MainActivity#showNotice}), instead of Android toasts, which
 * appear at the bottom over Exit Admin and the lower buttons and cannot be moved on this
 * Android version. Safe from any thread; a null activity is ignored.
 */
public final class Notice {

    /** Shown time for a short message. */
    public static final long SHORT_MS = 3_000L;
    /** Shown time for a longer message or a failure. */
    public static final long LONG_MS = 5_000L;

    private Notice() {}

    public static void show(Activity activity, String message, boolean longer) {
        if (activity == null || message == null) return;
        if (activity instanceof MainActivity) {
            ((MainActivity) activity).showNotice(message, longer ? LONG_MS : SHORT_MS);
        } else {
            activity.runOnUiThread(() -> android.widget.Toast.makeText(activity, message,
                    longer ? android.widget.Toast.LENGTH_LONG : android.widget.Toast.LENGTH_SHORT).show());
        }
    }
}
