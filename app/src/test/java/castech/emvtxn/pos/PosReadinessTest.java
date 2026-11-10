package castech.emvtxn.pos;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

/**
 * KEY-01: a register sale is gated on the same key test as a walk-up (a key is loaded),
 * not on the terminal's own 4-hour clock, and waits while a key download is running.
 */
public class PosReadinessTest {

    @Test
    public void readyWhenInitializedKeyLoadedAndIdle() {
        assertEquals("", PosReadiness.notReadyReason(true, true, false, false, false, false));
    }

    @Test
    public void notInitializedComesFirst() {
        assertEquals(PosReadiness.REASON_NOT_INITIALIZED,
                PosReadiness.notReadyReason(false, false, true, true, true, false));
    }

    @Test
    public void noKeyLoaded() {
        assertEquals(PosReadiness.REASON_NO_KEY,
                PosReadiness.notReadyReason(true, false, false, false, false, false));
    }

    @Test
    public void downloadRunningEvenWithAKeyLoaded() {
        assertEquals(PosReadiness.REASON_KEY_DOWNLOADING,
                PosReadiness.notReadyReason(true, true, true, false, false, false));
    }

    @Test
    public void downloadRunningWithNoKeyReportsTheDownload() {
        assertEquals(PosReadiness.REASON_KEY_DOWNLOADING,
                PosReadiness.notReadyReason(true, false, true, false, false, false));
    }

    @Test
    public void hostTransactionInProgress() {
        assertEquals(PosReadiness.REASON_HOST_BUSY,
                PosReadiness.notReadyReason(true, true, false, true, false, false));
    }

    @Test
    public void customerTransactionInProgress() {
        assertEquals(PosReadiness.REASON_CUSTOMER_BUSY,
                PosReadiness.notReadyReason(true, true, false, false, true, false));
    }

    @Test
    public void keyReasonsMapToKeyNotLoadedOthersToHostUnreachable() {
        // PosTransactionExecutor picks the wire code by "key" in the reason.
        assertEquals(true, PosReadiness.REASON_NO_KEY.toLowerCase().contains("key"));
        assertEquals(true, PosReadiness.REASON_KEY_DOWNLOADING.toLowerCase().contains("key"));
        assertEquals(false, PosReadiness.REASON_HOST_BUSY.toLowerCase().contains("key"));
        assertEquals(false, PosReadiness.REASON_CUSTOMER_BUSY.toLowerCase().contains("key"));
    }

    @Test
    public void batchCloseRunningIsHostBusy() {
        assertEquals(PosReadiness.REASON_HOST_BUSY,
                PosReadiness.notReadyReason(true, true, false, false, false, true));
    }

    @Test
    public void keyDownloadStillWinsOverBatchClose() {
        assertEquals(PosReadiness.REASON_KEY_DOWNLOADING,
                PosReadiness.notReadyReason(true, true, true, false, false, true));
    }
}
