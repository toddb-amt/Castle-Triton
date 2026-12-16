package castech.emvtxn.atm.host;

/**
 * HOST-17: what the walk-up readiness gate does while the terminal has no usable key.
 *
 * <p>Before 6.2.30 the gate checked every 1.5 s for up to 100 checks and started a new key
 * request on every check that found no download running, skipping the start-up retry chain's
 * back-off. Now it asks at most once per customer, and only when {@link KeyRequestBackoff}
 * allows it; it gives up after {@link #GIVE_UP_AFTER_MS}, unless a download or batch close is
 * actually running (KEY-03: the key the customer needs may be arriving), and always at
 * {@link #HARD_CAP_MS}.</p>
 */
public final class ReadinessGatePolicy {

    public enum Action { WAIT, KICK_AND_WAIT, GIVE_UP }

    public static final long GIVE_UP_AFTER_MS = 60_000L;
    /** EFX connect 30 s + response 120 s, with room to spare. */
    public static final long HARD_CAP_MS = 180_000L;

    private ReadinessGatePolicy() {}

    /**
     * @param startMs        when this customer first met the gate
     * @param kicked         a key request was already started for this customer
     * @param keyMissing     the host service is up and has no usable key
     * @param busy           a key download or automatic batch close is running
     * @param backoffAllows  {@link KeyRequestBackoff#mayRequest}
     */
    public static Action decide(long nowMs, long startMs, boolean kicked, boolean keyMissing,
                                boolean busy, boolean backoffAllows) {
        long elapsed = nowMs - startMs;
        if (elapsed >= HARD_CAP_MS) return Action.GIVE_UP;
        if (elapsed >= GIVE_UP_AFTER_MS && !busy) return Action.GIVE_UP;
        if (!kicked && keyMissing && !busy && backoffAllows) return Action.KICK_AND_WAIT;
        return Action.WAIT;
    }
}
