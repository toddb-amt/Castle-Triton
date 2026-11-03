package castech.emvtxn.atm.host;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * KEY-02: renew the working key before the terminal's 4-hour lifetime runs out, only while
 * nothing is using the host, and not more often than the retry gap after a failed try.
 */
public class KeyRenewalPolicyTest {

    private static final long MIN = 60_000L;
    private static final long NOW = 1_000_000_000L;

    private static boolean renew(boolean loaded, long remainingMs, boolean busy,
                                 boolean downloading, long lastAttemptMs) {
        return KeyRenewalPolicy.shouldRenew(NOW, loaded, remainingMs, busy, downloading, lastAttemptMs);
    }

    @Test
    public void freshKeyIsLeftAlone() {
        assertFalse(renew(true, 3 * 60 * MIN, false, false, 0));
    }

    @Test
    public void keyJustOutsideTheWindowIsLeftAlone() {
        assertFalse(renew(true, KeyRenewalPolicy.RENEW_BEFORE_EXPIRY_MS + 1, false, false, 0));
    }

    @Test
    public void keyInsideTheWindowIsRenewed() {
        assertTrue(renew(true, KeyRenewalPolicy.RENEW_BEFORE_EXPIRY_MS, false, false, 0));
        assertTrue(renew(true, 5 * MIN, false, false, 0));
    }

    @Test
    public void expiredKeyIsRenewed() {
        assertTrue(renew(true, -MIN, false, false, 0));
    }

    @Test
    public void missingKeyIsLeftToTheStartupRetryLoop() {
        assertFalse(renew(false, -MIN, false, false, 0));
    }

    @Test
    public void notWhileATransactionIsRunning() {
        assertFalse(renew(true, 5 * MIN, true, false, 0));
    }

    @Test
    public void notWhileADownloadIsRunning() {
        assertFalse(renew(true, 5 * MIN, false, true, 0));
    }

    @Test
    public void waitsTheRetryGapAfterAnAttempt() {
        long justBefore = NOW - KeyRenewalPolicy.RETRY_GAP_MS + 1;
        assertFalse(renew(true, 5 * MIN, false, false, justBefore));
        assertTrue(renew(true, 5 * MIN, false, false, NOW - KeyRenewalPolicy.RETRY_GAP_MS));
    }

    @Test
    public void windowIsWellInsideTheLifetimeAndRetryGapInsideTheWindow() {
        assertTrue(KeyRenewalPolicy.RENEW_BEFORE_EXPIRY_MS < 60 * MIN);
        assertTrue(KeyRenewalPolicy.RETRY_GAP_MS < KeyRenewalPolicy.RENEW_BEFORE_EXPIRY_MS);
    }
}
