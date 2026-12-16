package castech.emvtxn.atm.host;

import org.junit.Test;

import static castech.emvtxn.atm.host.ReadinessGatePolicy.Action.GIVE_UP;
import static castech.emvtxn.atm.host.ReadinessGatePolicy.Action.KICK_AND_WAIT;
import static castech.emvtxn.atm.host.ReadinessGatePolicy.Action.WAIT;
import static org.junit.Assert.assertEquals;

/**
 * HOST-17: the walk-up readiness gate asks for a key at most once per customer and gives up
 * after a minute (longer only while a download or batch close is actually running).
 */
public class ReadinessGatePolicyTest {

    private static final long START = 1_000_000_000L;
    private static final long S = 1000L;

    private static ReadinessGatePolicy.Action at(long elapsedMs, boolean kicked, boolean keyMissing,
                                                 boolean busy, boolean backoffAllows) {
        return ReadinessGatePolicy.decide(START + elapsedMs, START, kicked, keyMissing, busy, backoffAllows);
    }

    @Test
    public void firstCheckWithNoKeyAsksOnce() {
        assertEquals(KICK_AND_WAIT, at(0, false, true, false, true));
    }

    @Test
    public void neverAsksTwiceForOneCustomer() {
        assertEquals(WAIT, at(10 * S, true, true, false, true));
    }

    @Test
    public void doesNotAskWhileTheBackoffSaysWait() {
        assertEquals(WAIT, at(0, false, true, false, false));
    }

    @Test
    public void doesNotAskWhileADownloadOrCloseIsRunning() {
        assertEquals(WAIT, at(0, false, true, true, true));
    }

    @Test
    public void doesNotAskWhenTheKeyIsPresent() {
        // e.g. host service still starting: wait, but nothing to fetch
        assertEquals(WAIT, at(0, false, false, false, true));
    }

    @Test
    public void givesUpAfterOneMinute() {
        assertEquals(WAIT, at(ReadinessGatePolicy.GIVE_UP_AFTER_MS - 1, true, true, false, true));
        assertEquals(GIVE_UP, at(ReadinessGatePolicy.GIVE_UP_AFTER_MS, true, true, false, true));
    }

    @Test
    public void aRunningDownloadIsWaitedOutPastOneMinute() {
        assertEquals(WAIT, at(90 * S, true, true, true, true));
    }

    @Test
    public void hardCapEvenWhileADownloadRuns() {
        assertEquals(GIVE_UP, at(ReadinessGatePolicy.HARD_CAP_MS, true, true, true, true));
    }
}
