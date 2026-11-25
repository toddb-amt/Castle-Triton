package castech.emvtxn.atm.host;

/**
 * REV-04 (6.2.28): a reversal can only reach the host while its own transaction is still the
 * last Type 85 this terminal sent.
 *
 * <p>Field incident 2026-11-22: one reversal was re-sent for 51 hours, and the switch applied each
 * re-send to the terminal's NEWEST withdrawal. The switch does not match a Type 86 to the original
 * by our F3, so the only safe reversal is one for the last 85.</p>
 *
 * <p>{@link #lock()} is shared by the two Type 85 send points (marker write plus send) and by the
 * guard check plus Type 86 write, so a reversal can never pass the guard while a newer 85 is being
 * written.</p>
 */
public final class ReversalSendGuard {

    /** The reversal's transaction is no longer the last Type 85 sent; nothing was written. */
    public static final class StaleReversalException extends Exception {
        public final int originalSequence;
        public final int lastSent;

        public StaleReversalException(int originalSequence, int lastSent) {
            super("Reversal not sent: stale (orig=" + originalSequence + " lastSent=" + lastSent + ")");
            this.originalSequence = originalSequence;
            this.lastSent = lastSent;
        }
    }

    private final LastSentSequence last;
    private final Object lock = new Object();

    private static ReversalSendGuard processWide;

    /**
     * The one guard for this process (review I2): the host service can be rebuilt (config change,
     * Admin Save) while a transaction is still running on the old manager. Both managers must share
     * one lock and one last-sent value, or a reversal could pass the new guard after the old manager
     * sent a newer 85. The first caller's store wins.
     */
    public static synchronized ReversalSendGuard processWide(java.util.concurrent.Callable<LastSentSequence> store) {
        if (processWide == null) {
            try {
                processWide = new ReversalSendGuard(store.call());
            } catch (Exception e) {
                throw new IllegalStateException("last sent sequence store", e);
            }
        }
        return processWide;
    }

    /** Tests only. */
    static synchronized void resetProcessWideForTest() {
        processWide = null;
    }

    public ReversalSendGuard(LastSentSequence last) {
        this.last = last;
    }

    public Object lock() {
        return lock;
    }

    /** A Type 85 with {@code seq} is about to be written. Call holding {@link #lock()}. */
    public void markSent(int seq) {
        last.set(seq);
    }

    /** True only when the last sent sequence is known and equals {@code originalSequence}. */
    public boolean mayReverse(int originalSequence) {
        int l = last.get();
        return l != 0 && l == originalSequence;
    }

    /** A Type 87 (batch close) went out: nothing older may be reversed any more. */
    public void onBatchClose() {
        last.clear();
    }

    public int lastSent() {
        return last.get();
    }
}
