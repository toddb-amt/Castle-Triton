package castech.emvtxn.pos;

/**
 * Why a register request cannot start now, or "" when it can (KEY-01).
 *
 * <p>The key test is the walk-up one: a key is loaded. The terminal's own 4-hour key clock
 * used to refuse register sales with {@code key_not_loaded} while a walk-up on the same
 * terminal went ahead with the same key; the host is the judge of a stale key (it answers
 * 76 and the terminal re-keys). A running key download blocks both, so no sale shares the
 * host connection with a Type 88.</p>
 *
 * <p>{@link PosTransactionExecutor} maps a reason containing "key" to {@code key_not_loaded}
 * and anything else to {@code host_unreachable}.</p>
 *
 * <p>BATCH-01 (6.2.27): an automatic batch close (Type 87) also holds the host connection, so it
 * counts as a host transaction.</p>
 */
public final class PosReadiness {

    public static final String REASON_NOT_INITIALIZED = "host service not initialized";
    public static final String REASON_KEY_DOWNLOADING = "working key download in progress";
    public static final String REASON_NO_KEY          = "no working key loaded";
    public static final String REASON_HOST_BUSY       = "transaction in progress";
    public static final String REASON_CUSTOMER_BUSY   = "customer transaction in progress";

    private PosReadiness() {}

    public static String notReadyReason(boolean initialized, boolean keyLoaded,
                                        boolean keyDownloading, boolean hostTxnInProgress,
                                        boolean customerTxnInProgress, boolean batchCloseRunning) {
        if (!initialized)          return REASON_NOT_INITIALIZED;
        if (keyDownloading)        return REASON_KEY_DOWNLOADING;
        if (batchCloseRunning)     return REASON_HOST_BUSY;
        if (!keyLoaded)            return REASON_NO_KEY;
        if (hostTxnInProgress)     return REASON_HOST_BUSY;
        if (customerTxnInProgress) return REASON_CUSTOMER_BUSY;
        return "";
    }
}
