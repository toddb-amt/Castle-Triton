package castech.emvtxn.atm.host;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import castech.emvtxn.atm.host.AtmTransactionManager.ReversalOutcome;
import castech.emvtxn.atm.host.ReversalPersistenceManager.PendingReversal;
import castech.emvtxn.atm.host.ReversalRetryPolicy.DrainTrigger;

/** REV-05 + settled items 1, 2, 4 and 9 (6.2.28). */
public class ReversalRetryPolicyTest {

    private static final String FAILED = PendingReversal.STATUS_FAILED;
    private static final String PENDING = PendingReversal.STATUS_PENDING;
    private static final String STALE = PendingReversal.STATUS_STALE;
    private static final String PRESEND = PendingReversal.STATUS_PENDING_PRESEND;

    @Test
    public void fourthBackgroundRound_doesNotSend() {
        assertFalse(ReversalRetryPolicy.eligible(FAILED, 3, DrainTrigger.BACKGROUND));
    }

    @Test
    public void thirdIsAllowed() {
        assertTrue(ReversalRetryPolicy.eligible(FAILED, 2, DrainTrigger.BACKGROUND));
    }

    @Test
    public void operatorRetry_ignoresCap() {
        // Admin "Retry now" puts its ONE record back to PENDING first; it must not sweep up
        // every other FAILED record, so it takes active records only.
        assertTrue(ReversalRetryPolicy.eligible(PENDING, 3, DrainTrigger.OPERATOR_RETRY));
        assertFalse(ReversalRetryPolicy.eligible(FAILED, 0, DrainTrigger.OPERATOR_RETRY));
        assertTrue(ReversalRetryPolicy.eligible(FAILED, 3, DrainTrigger.OPERATOR_PROCESS));
    }

    @Test
    public void staleNeverEligible_anyTrigger() {
        for (DrainTrigger t : DrainTrigger.values()) {
            assertFalse(t.name(), ReversalRetryPolicy.eligible(STALE, 0, t));
            assertFalse(t.name(), ReversalRetryPolicy.eligible(PRESEND, 0, t));
        }
    }

    @Test
    public void postTransaction_takesActiveOnly() {
        assertTrue(ReversalRetryPolicy.eligible(PENDING, 0, DrainTrigger.POST_TRANSACTION));
        assertFalse(ReversalRetryPolicy.eligible(FAILED, 0, DrainTrigger.POST_TRANSACTION));
    }

    @Test
    public void activeRecords_alwaysEligible_evenPastCap() {
        // an active record past the cap is a fresh failure path (e.g. boot found it PENDING)
        assertTrue(ReversalRetryPolicy.eligible(PENDING, 3, DrainTrigger.BOOT));
    }

    @Test
    public void boot_and_network_countAsRounds() {
        assertEquals(1, ReversalRetryPolicy.autoRoundsAfter(0, DrainTrigger.BOOT, ReversalOutcome.NO_REPLY));
        assertEquals(1, ReversalRetryPolicy.autoRoundsAfter(0, DrainTrigger.NETWORK, ReversalOutcome.NO_REPLY));
        assertEquals(1, ReversalRetryPolicy.autoRoundsAfter(0, DrainTrigger.BACKGROUND, ReversalOutcome.NO_REPLY));
    }

    @Test
    public void operator_doesNotCount() {
        assertEquals(1, ReversalRetryPolicy.autoRoundsAfter(1, DrainTrigger.OPERATOR_PROCESS, ReversalOutcome.NO_REPLY));
        assertEquals(1, ReversalRetryPolicy.autoRoundsAfter(1, DrainTrigger.OPERATOR_RETRY, ReversalOutcome.NO_REPLY));
        assertEquals(1, ReversalRetryPolicy.autoRoundsAfter(1, DrainTrigger.POST_TRANSACTION, ReversalOutcome.NO_REPLY));
    }

    @Test
    public void rejection_endsAutomaticRetry() {
        assertEquals(ReversalRetryPolicy.MAX_AUTO_ROUNDS,
                ReversalRetryPolicy.autoRoundsAfter(0, DrainTrigger.BACKGROUND, ReversalOutcome.REJECTED));
        assertEquals(ReversalRetryPolicy.MAX_AUTO_ROUNDS,
                ReversalRetryPolicy.autoRoundsAfter(0, DrainTrigger.POST_TRANSACTION, ReversalOutcome.REJECTED));
        assertTrue(ReversalRetryPolicy.stopAttemptsAfter(ReversalOutcome.REJECTED));
        assertTrue(ReversalRetryPolicy.stopAttemptsAfter(ReversalOutcome.STALE));
        assertTrue(ReversalRetryPolicy.stopAttemptsAfter(ReversalOutcome.ACCEPTED));
        assertFalse(ReversalRetryPolicy.stopAttemptsAfter(ReversalOutcome.NO_REPLY));
    }

    @Test
    public void statusAfter() {
        assertEquals(STALE, ReversalRetryPolicy.statusAfter(ReversalOutcome.STALE));
        assertEquals(FAILED, ReversalRetryPolicy.statusAfter(ReversalOutcome.REJECTED));
        assertEquals(FAILED, ReversalRetryPolicy.statusAfter(ReversalOutcome.NO_REPLY));
    }

    @Test
    public void presendSweep_sameSeqPending_otherStale_unknownStale() {
        assertEquals(PENDING, ReversalRetryPolicy.presendSweepStatus(70, 70));
        assertEquals(STALE, ReversalRetryPolicy.presendSweepStatus(70, 71));
        assertEquals(STALE, ReversalRetryPolicy.presendSweepStatus(70, 0));
    }

    @Test
    public void upgradeWithUnknownLastSent_failedBecomesStale_andCounts() {
        String next = ReversalPersistenceManager.staleStatusFor(FAILED, 7, 0);
        assertEquals(STALE, next);
        assertTrue(ReversalGatePolicy.isUndelivered(next));
        // one such record keeps the terminal in service, two stop it (as before)
        assertTrue(ReversalGatePolicy.decide(false, 0, 1).allowed());
        assertFalse(ReversalGatePolicy.decide(false, 0, 2).allowed());
    }

    @Test
    public void bannerTriggers() {
        for (DrainTrigger t : DrainTrigger.values()) {
            boolean expected = t == DrainTrigger.POST_TRANSACTION
                    || t == DrainTrigger.OPERATOR_RETRY || t == DrainTrigger.OPERATOR_PROCESS;
            assertEquals(t.name(), expected, t.showsBanner());
            boolean automatic = t == DrainTrigger.BACKGROUND || t == DrainTrigger.NETWORK || t == DrainTrigger.BOOT;
            assertEquals(t.name(), automatic, t.isAutomatic());
        }
    }
}
