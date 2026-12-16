package castech.emvtxn.atm.host;

/**
 * HOST-17: one process-wide wait between automatic key requests (Type 88).
 *
 * <p>Every Type 88 makes the MUX rotate the terminal's key, and a terminal the MUX does not
 * know gets an empty key back however often it asks (bench 2026-10-19: 44 requests in 41
 * minutes). Every automatic trigger (start-up retry chain, walk-up readiness gate, register
 * refusal) asks {@link #mayRequest} first; every download outcome is recorded here. A failure
 * waits {@link #INITIAL_MS}, doubling to {@link #MAX_MS}. A host that answered but issued no
 * usable key waits {@link #MAX_MS} at once: asking again sooner cannot change its answer.
 * The Admin "Request New Working Key" button is manual and is not held back.</p>
 */
public final class KeyRequestBackoff {

    public static final long INITIAL_MS = 15_000L;
    public static final long MAX_MS = 300_000L;

    /** The terminal's single instance. */
    public static final KeyRequestBackoff SHARED = new KeyRequestBackoff();

    private long nextDelayMs = INITIAL_MS;
    private long notBeforeMs = 0L;

    /** True when an automatic key request may go out now. */
    public synchronized boolean mayRequest(long nowMs) {
        return nowMs >= notBeforeMs;
    }

    /** Milliseconds until an automatic request is allowed again; 0 when it is allowed now. */
    public synchronized long waitMs(long nowMs) {
        return Math.max(0L, notBeforeMs - nowMs);
    }

    /**
     * Records a failed download and returns how long the next automatic request waits.
     *
     * @param hostIssuedNoKey the host answered, but with no usable key (unknown terminal ID)
     */
    public synchronized long onFailure(long nowMs, boolean hostIssuedNoKey) {
        long delay = hostIssuedNoKey ? MAX_MS : nextDelayMs;
        nextDelayMs = hostIssuedNoKey ? MAX_MS : Math.min(nextDelayMs * 2, MAX_MS);
        notBeforeMs = nowMs + delay;
        return delay;
    }

    /** A key loaded: the next failure starts from the short wait again. */
    public synchronized void onSuccess() {
        reset();
    }

    /**
     * True when the host's Type 88 reply carries no key at all (the MUX answers an unknown
     * terminal ID with empty key parts). A reply that has a key which then fails to load is a
     * local fault (TMK, decrypt) and is not the host's answer.
     */
    public static boolean replyCarriesNoKey(boolean tr31, String part1, String part2, String tr31Block) {
        if (tr31) return blank(tr31Block);
        return blank(part1) && blank(part2);
    }

    private static boolean blank(String s) {
        return s == null || s.trim().isEmpty();
    }

    /** Clears the wait, e.g. after the host settings changed (a new terminal ID deserves a fresh try). */
    public synchronized void reset() {
        nextDelayMs = INITIAL_MS;
        notBeforeMs = 0L;
    }
}
