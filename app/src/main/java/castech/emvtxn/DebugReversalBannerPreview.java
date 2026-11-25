package castech.emvtxn;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.util.Log;

/**
 * DEBUG BUILDS ONLY (REV-03 mock): shows the reversal banner without a real reversal, so the owner
 * can approve the look on the terminal. Screen only: no host message, no journal, no sequence change.
 *
 * <pre>
 *   adb shell am broadcast -a castech.emvtxn.DEBUG_PREVIEW_REVERSAL --es state progress
 *   adb shell am broadcast -a castech.emvtxn.DEBUG_PREVIEW_REVERSAL --es state reversed --ei amount 7000
 *   adb shell am broadcast -a castech.emvtxn.DEBUG_PREVIEW_REVERSAL --es state failed
 *   adb shell am broadcast -a castech.emvtxn.DEBUG_PREVIEW_REVERSAL --es state hide
 *   extras: state (progress | reversed | failed | hide) · amount (cents, 7000)
 * </pre>
 */
public final class DebugReversalBannerPreview {

    private static final String TAG = "DebugReversalBanner";
    public static final String ACTION = "castech.emvtxn.DEBUG_PREVIEW_REVERSAL";

    private static BroadcastReceiver receiver;

    private DebugReversalBannerPreview() {}

    public static void register(final MainActivity activity) {
        if (!BuildConfig.DEBUG || receiver != null) return;
        receiver = new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) {
                final String state = intent.getStringExtra("state");
                final long amount = intent.getIntExtra("amount", 7000);
                activity.runOnUiThread(() -> {
                    try {
                        if ("hide".equals(state)) { ReversalBanner.hide(); return; }
                        ReversalBanner.State s =
                                "reversed".equals(state) ? ReversalBanner.State.REVERSED
                              : "failed".equals(state) ? ReversalBanner.State.NOT_COMPLETED
                              : ReversalBanner.State.IN_PROGRESS;
                        ReversalBanner.show(activity, s, amount, System.currentTimeMillis(), null);
                    } catch (Throwable t) {
                        Log.e(TAG, "preview failed: " + t.getMessage(), t);
                    }
                });
            }
        };
        activity.getApplicationContext().registerReceiver(receiver, new IntentFilter(ACTION));
        Log.i(TAG, "debug reversal banner preview armed: am broadcast -a " + ACTION);
    }

    public static void unregister(MainActivity activity) {
        if (receiver == null) return;
        try { activity.getApplicationContext().unregisterReceiver(receiver); } catch (Throwable ignore) {}
        receiver = null;
    }
}
