package castech.emvtxn;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.util.Log;

import castech.emvtxn.atm.host.AtmTransactionManager;

/**
 * DEBUG BUILDS ONLY (bench test 2026-11-25): arms a one-shot "reverse the next approval". The next
 * approved withdrawal keeps its pre-send reversal record, which is promoted and drained exactly as a
 * field failure after approval would be, so the real switch reply can be captured.
 *
 * <pre>
 *   adb shell am broadcast -a castech.emvtxn.DEBUG_FORCE_REVERSAL            (arm)
 *   adb shell am broadcast -a castech.emvtxn.DEBUG_FORCE_REVERSAL --ez off true   (disarm)
 * </pre>
 * The release APK registers no receiver, and AtmTransactionManager also checks BuildConfig.DEBUG.
 */
public final class DebugForceReversal {

    private static final String TAG = "DebugForceReversal";
    public static final String ACTION = "castech.emvtxn.DEBUG_FORCE_REVERSAL";

    private static BroadcastReceiver receiver;

    private DebugForceReversal() {}

    public static void register(MainActivity activity) {
        if (!BuildConfig.DEBUG || receiver != null) return;
        receiver = new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) {
                boolean off = intent.getBooleanExtra("off", false);
                AtmTransactionManager.debugForceReversalOnce.set(!off);
                Log.w(TAG, off ? "forced reversal DISARMED"
                               : "forced reversal ARMED: the next approved withdrawal will be reversed");
            }
        };
        activity.getApplicationContext().registerReceiver(receiver, new IntentFilter(ACTION));
        Log.i(TAG, "debug forced reversal available: am broadcast -a " + ACTION);
    }

    public static void unregister(MainActivity activity) {
        if (receiver == null) return;
        try { activity.getApplicationContext().unregisterReceiver(receiver); } catch (Throwable ignore) {}
        receiver = null;
    }
}
