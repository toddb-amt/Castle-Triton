package castech.emvtxn.atm.host;

/**
 * When the idle key watch renews the working key (KEY-02).
 *
 * <p>The terminal counts a working key as good for 4 hours, and before this nothing renewed
 * it in that time unless a walk-up customer or a 76 decline happened to ask. The watch renews
 * it in the last {@link #RENEW_BEFORE_EXPIRY_MS} of its life, only while nothing is using the
 * host and no download is running. Each Type 88 makes the host rotate the key, so a failed
 * attempt waits {@link #RETRY_GAP_MS} before the next. A missing key is left to the startup
 * retry loop, which already backs off.</p>
 */
public final class KeyRenewalPolicy {

    public static final long RENEW_BEFORE_EXPIRY_MS = 15 * 60_000L;
    public static final long RETRY_GAP_MS = 5 * 60_000L;
    public static final long CHECK_INTERVAL_MS = 60_000L;

    private KeyRenewalPolicy() {}

    /**
     * @param remainingMs   key life left; negative once expired
     * @param lastAttemptMs when the watch last started a renewal, 0 if never
     */
    public static boolean shouldRenew(long nowMs, boolean keyLoaded, long remainingMs,
                                      boolean hostBusy, boolean downloadRunning,
                                      long lastAttemptMs) {
        if (!keyLoaded || hostBusy || downloadRunning) return false;
        if (remainingMs > RENEW_BEFORE_EXPIRY_MS) return false;
        return lastAttemptMs <= 0 || nowMs - lastAttemptMs >= RETRY_GAP_MS;
    }

    /**
     * A key download that runs outside the transaction executor (startup, readiness-gate kick,
     * register refusal) may start only when no other download runs and no automatic batch close
     * holds the host connection (BATCH-01 review I2: an 88 beside the 87, HOST-07).
     */
    public static boolean mayStartDownload(boolean downloadRunning, boolean batchCloseRunning) {
        return !downloadRunning && !batchCloseRunning;
    }
}
