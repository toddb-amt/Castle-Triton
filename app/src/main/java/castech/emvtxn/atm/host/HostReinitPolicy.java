package castech.emvtxn.atm.host;

/**
 * HOST-16: when a CasHUB parameter push may rebuild the running host service.
 *
 * <p>Before 6.2.30 a CasHUB change to {@code host_address}, {@code host_port},
 * {@code terminal_id} or {@code processor} was saved but the running service kept the old
 * values until an app restart or Admin's Request New Working Key (fleet TID incident
 * 2026-10-19: a restart per terminal). Now the push rebuilds the service when the host block
 * changed, after whatever is using the terminal or the host connection has finished.</p>
 */
public final class HostReinitPolicy {

    private HostReinitPolicy() {}

    /** @param runningSignature the running service's host block; null when none is running */
    public static boolean hostBlockChanged(String runningSignature, String newSignature) {
        return newSignature != null && !newSignature.equals(runningSignature);
    }

    /** True while a rebuild would cut something off; the caller checks again shortly. */
    public static boolean mustWait(boolean walkUpTransaction, boolean hostTransaction,
                                   boolean registerTransaction, boolean batchClose,
                                   boolean keyDownload, boolean reversalDrain,
                                   boolean atRestingPage) {
        // keyDownload: the old service's Type 88 would carry on under the old terminal ID and
        // could leave the new host with the old host's key. reversalDrain: a rebuild cut an
        // in-flight reversal and used up its retry rounds (6.2.30 review I1, I2).
        return walkUpTransaction || hostTransaction || registerTransaction || batchClose
                || keyDownload || reversalDrain || !atRestingPage;
    }
}
