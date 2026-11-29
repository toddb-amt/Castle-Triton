package castech.emvtxn.atm.host;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Review I2 (BATCH-01): no key download starts beside a running download or an automatic batch close. */
public class KeyDownloadYieldTest {

    @Test
    public void startsWhenNothingRuns() {
        assertTrue(KeyRenewalPolicy.mayStartDownload(false, false));
    }

    @Test
    public void yieldsToRunningDownload() {
        assertFalse(KeyRenewalPolicy.mayStartDownload(true, false));
    }

    @Test
    public void yieldsToAutomaticBatchClose() {
        assertFalse(KeyRenewalPolicy.mayStartDownload(false, true));
    }
}
