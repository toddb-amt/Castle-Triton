package castech.emvtxn.atm.host;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * HOST-17: one shared wait between automatic key requests. A failure waits 15 s, doubling to
 * 5 minutes; a host that answers without a key waits the full 5 minutes straight away.
 */
public class KeyRequestBackoffTest {

    private static final long NOW = 1_000_000_000L;
    private static final long S = 1000L;

    @Test
    public void freshBackoffAllowsARequest() {
        KeyRequestBackoff b = new KeyRequestBackoff();
        assertTrue(b.mayRequest(NOW));
        assertEquals(0, b.waitMs(NOW));
    }

    @Test
    public void firstFailureWaitsFifteenSeconds() {
        KeyRequestBackoff b = new KeyRequestBackoff();
        assertEquals(15 * S, b.onFailure(NOW, false));
        assertFalse(b.mayRequest(NOW + 14 * S));
        assertTrue(b.mayRequest(NOW + 15 * S));
    }

    @Test
    public void waitDoublesUpToFiveMinutes() {
        KeyRequestBackoff b = new KeyRequestBackoff();
        long[] expected = {15, 30, 60, 120, 240, 300, 300};
        long t = NOW;
        for (long e : expected) {
            assertEquals(e * S, b.onFailure(t, false));
            t += e * S;
        }
    }

    @Test
    public void hostAnsweringWithoutAKeyWaitsFiveMinutesAtOnce() {
        KeyRequestBackoff b = new KeyRequestBackoff();
        assertEquals(KeyRequestBackoff.MAX_MS, b.onFailure(NOW, true));
        assertFalse(b.mayRequest(NOW + KeyRequestBackoff.MAX_MS - 1));
        assertTrue(b.mayRequest(NOW + KeyRequestBackoff.MAX_MS));
    }

    @Test
    public void successResetsTheWait() {
        KeyRequestBackoff b = new KeyRequestBackoff();
        b.onFailure(NOW, true);
        b.onSuccess();
        assertTrue(b.mayRequest(NOW));
        assertEquals(15 * S, b.onFailure(NOW, false));
    }

    @Test
    public void resetAllowsAnImmediateRequest() {
        KeyRequestBackoff b = new KeyRequestBackoff();
        b.onFailure(NOW, true);
        b.reset();
        assertTrue(b.mayRequest(NOW));
    }

    @Test
    public void waitMsCountsDown() {
        KeyRequestBackoff b = new KeyRequestBackoff();
        b.onFailure(NOW, false);
        assertEquals(10 * S, b.waitMs(NOW + 5 * S));
        assertEquals(0, b.waitMs(NOW + 20 * S));
    }

    /** At most one automatic request per 5 minutes once failures settle: about 12 an hour. */
    @Test
    public void steadyStateIsAtMostTwelveAnHour() {
        KeyRequestBackoff b = new KeyRequestBackoff();
        int requests = 0;
        for (long t = NOW; t < NOW + 3_600_000L; t += S) {
            if (b.mayRequest(t)) {
                requests++;
                b.onFailure(t, true);
            }
        }
        assertEquals(12, requests);
    }

    @Test
    public void emptyKeyPartsMeanTheHostIssuedNoKey() {
        assertTrue(KeyRequestBackoff.replyCarriesNoKey(false, "", "", null));
        assertTrue(KeyRequestBackoff.replyCarriesNoKey(false, null, "  ", null));
    }

    @Test
    public void aKeyInTheReplyIsNotTheHostsFault() {
        // a local load failure (TMK missing, decrypt error) must not wait 5 minutes or blame the TID
        assertFalse(KeyRequestBackoff.replyCarriesNoKey(false, "0123456789ABCDEF", "FEDCBA9876543210", null));
        assertFalse(KeyRequestBackoff.replyCarriesNoKey(false, "0123456789ABCDEF", "", null));
    }

    @Test
    public void tr31ReplyWithoutABlockCarriesNoKey() {
        assertTrue(KeyRequestBackoff.replyCarriesNoKey(true, null, null, ""));
        assertFalse(KeyRequestBackoff.replyCarriesNoKey(true, null, null, "B0096P0TE00N0000"));
    }
}
