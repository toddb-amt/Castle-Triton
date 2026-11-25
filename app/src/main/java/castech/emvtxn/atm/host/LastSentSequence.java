package castech.emvtxn.atm.host;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * The STD1 sequence of the last Type 85 actually handed to the host (REV-04, 6.2.28). A reversal
 * may only be sent for this sequence. 0 means unknown: fresh install, first run after the upgrade,
 * or after a batch close. Unknown makes every reversal stale.
 *
 * <p>Kept in its own preferences file, apart from {@link SequenceCounter}, which is unchanged.
 * Thread-safe.</p>
 */
public final class LastSentSequence {

    /** Where the value lives between runs; 0 = unknown. */
    public interface Store {
        int load();
        void save(int seq);
    }

    private static final String PREFS = "atm_last_sent";
    private static final String KEY_SEQ = "seq";

    private final Store store;
    private int value;

    public LastSentSequence(Store store) {
        this.store = store;
        int loaded = store.load();
        this.value = loaded >= 1 && loaded <= 9999 ? loaded : 0;
    }

    public synchronized int get() {
        return value;
    }

    /** Records {@code seq} durably before returning (commit, not apply). */
    public synchronized void set(int seq) {
        value = seq >= 1 && seq <= 9999 ? seq : 0;
        store.save(value);
    }

    public synchronized void clear() {
        value = 0;
        store.save(0);
    }

    /** Backed by app-private preferences; written with commit() so it is on disk before the send. */
    public static LastSentSequence persistent(Context ctx) {
        final SharedPreferences p = ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        return new LastSentSequence(new Store() {
            @Override public int load() { return p.getInt(KEY_SEQ, 0); }
            @Override public void save(int seq) { p.edit().putInt(KEY_SEQ, seq).commit(); }
        });
    }

    /** For tests and tools without a Context. */
    public static LastSentSequence inMemory() {
        return new LastSentSequence(new Store() {
            int v = 0;
            @Override public int load() { return v; }
            @Override public void save(int seq) { v = seq; }
        });
    }
}
