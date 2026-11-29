package castech.emvtxn.atm.host;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * The customer-transaction gate for pending reversals. Decided 2026-09-24:
 * block only while a drain is actually running (or about to run for an active
 * record); a record whose retries are exhausted (FAILED) does NOT block by itself —
 * the terminal trades and alerts; the safety stop is a COUNT of failed records
 * (N = 2), no money threshold.
 */
public class ReversalGatePolicyTest {

    @Test
    public void nothingPending_allows() {
        ReversalGatePolicy.Decision d = ReversalGatePolicy.decide(false, 0, 0);
        assertEquals(ReversalGatePolicy.Outcome.ALLOW, d.outcome);
    }

    @Test
    public void drainRunning_waitsWithTheProcessingMessage() {
        ReversalGatePolicy.Decision d = ReversalGatePolicy.decide(true, 1, 0);
        assertEquals(ReversalGatePolicy.Outcome.WAIT_DRAIN_RUNNING, d.outcome);
        assertEquals("Please wait. Processing a previous transaction.", d.customerMessage);
    }

    @Test
    public void activeRecordNoDrain_waitsAndStartsTheDrain() {
        ReversalGatePolicy.Decision d = ReversalGatePolicy.decide(false, 1, 0);
        assertEquals(ReversalGatePolicy.Outcome.WAIT_START_DRAIN, d.outcome);
        assertEquals("Please wait. Processing a previous transaction.", d.customerMessage);
    }

    @Test
    public void oneFailedRecord_tradesAndAlerts() {
        // The field incident: an exhausted record must not anchor the terminal.
        ReversalGatePolicy.Decision d = ReversalGatePolicy.decide(false, 0, 1);
        assertEquals(ReversalGatePolicy.Outcome.ALLOW, d.outcome);
    }

    @Test
    public void failedRecordsAtTheSafetyStop_outOfService() {
        assertEquals(2, ReversalGatePolicy.SAFETY_STOP_FAILED_RECORDS);
        ReversalGatePolicy.Decision d = ReversalGatePolicy.decide(false, 0, 2);
        assertEquals(ReversalGatePolicy.Outcome.OUT_OF_SERVICE, d.outcome);
        assertEquals("OUT OF SERVICE. CALL SUPPORT.", d.customerMessage);
        assertEquals(ReversalGatePolicy.Outcome.OUT_OF_SERVICE, ReversalGatePolicy.decide(false, 0, 5).outcome);
    }

    @Test
    public void safetyStopDominatesARunningDrain() {
        ReversalGatePolicy.Decision d = ReversalGatePolicy.decide(true, 0, 2);
        assertEquals(ReversalGatePolicy.Outcome.OUT_OF_SERVICE, d.outcome);
    }

    @Test
    public void oneFailedPlusOneActive_waitsForTheActiveOne() {
        ReversalGatePolicy.Decision d = ReversalGatePolicy.decide(false, 1, 1);
        assertEquals(ReversalGatePolicy.Outcome.WAIT_START_DRAIN, d.outcome);
    }

    // ---- status classification the gate relies on ----

    @Test
    public void activeStatuses_arePendingAndReconnectVariants() {
        assertTrue(ReversalGatePolicy.isActive(ReversalPersistenceManager.PendingReversal.STATUS_PENDING));
        assertTrue(ReversalGatePolicy.isActive(ReversalPersistenceManager.PendingReversal.STATUS_PENDING_RECONNECT_AND_EXIT));
        assertTrue(ReversalGatePolicy.isActive(ReversalPersistenceManager.PendingReversal.STATUS_PENDING_RECONNECT_AND_REVERSE));
        assertEquals(false, ReversalGatePolicy.isActive(ReversalPersistenceManager.PendingReversal.STATUS_FAILED));
        assertEquals(false, ReversalGatePolicy.isActive(ReversalPersistenceManager.PendingReversal.STATUS_PENDING_PRESEND));
    }

    /**
     * A record is PROCESSING only while the drain holds it. One left in that state after a
     * crash or power cut mid-drain must still be drained (and still gate customers) —
     * otherwise it is orphaned: never retried, never counted, never shown.
     */
    @Test
    public void processingLeftOverFromACrash_isStillActive() {
        assertTrue(ReversalGatePolicy.isActive(ReversalPersistenceManager.PendingReversal.STATUS_PROCESSING));
        assertTrue(ReversalGatePolicy.isRetryable(ReversalPersistenceManager.PendingReversal.STATUS_PROCESSING));
    }

    @Test
    public void failedIsRetryableInTheBackgroundButNotActive() {
        assertTrue(ReversalGatePolicy.isRetryable(ReversalPersistenceManager.PendingReversal.STATUS_FAILED));
        assertTrue(ReversalGatePolicy.isRetryable(ReversalPersistenceManager.PendingReversal.STATUS_PENDING));
        assertEquals(false, ReversalGatePolicy.isRetryable(ReversalPersistenceManager.PendingReversal.STATUS_PENDING_PRESEND));
    }

    // ---- REV-04 / REV-06 (6.2.28) ----

    private static final String STALE = ReversalPersistenceManager.PendingReversal.STATUS_STALE;
    private static final String FAILED = ReversalPersistenceManager.PendingReversal.STATUS_FAILED;

    @Test
    public void isUndelivered_failedAndStale() {
        assertTrue(ReversalGatePolicy.isUndelivered(FAILED));
        assertTrue(ReversalGatePolicy.isUndelivered(STALE));
        assertFalse(ReversalGatePolicy.isUndelivered(ReversalPersistenceManager.PendingReversal.STATUS_PENDING));
    }

    @Test
    public void staleIsNeitherActiveNorRetryable() {
        assertFalse(ReversalGatePolicy.isActive(STALE));
        assertFalse(ReversalGatePolicy.isRetryable(STALE));
    }

    @Test
    public void safetyStop_oneStaleOneFailed_outOfService() {
        // one STALE + one FAILED = 2 undelivered
        assertEquals(ReversalGatePolicy.Outcome.OUT_OF_SERVICE, ReversalGatePolicy.decide(false, 0, 2).outcome);
    }

    @Test
    public void oneAlone_staysInService() {
        assertTrue(ReversalGatePolicy.decide(false, 0, 1).allowed());
    }

    @Test
    public void messages_haveNoDashesNoTfi() {
        for (String m : new String[]{ReversalGatePolicy.MSG_PROCESSING, ReversalGatePolicy.MSG_OUT_OF_SERVICE}) {
            assertFalse(m, m.contains("\u2014"));
            assertFalse(m, m.contains("\u2013"));
            assertFalse(m, m.contains("TFI"));
        }
        assertEquals("OUT OF SERVICE. CALL SUPPORT.", ReversalGatePolicy.MSG_OUT_OF_SERVICE);
        assertEquals("Please wait. Processing a previous transaction.", ReversalGatePolicy.MSG_PROCESSING);
    }

    /** Review I4: Admin reversal status texts are shown to people (G5). */
    @Test
    public void adminTexts_haveNoDashesNoTfi() {
        for (String m : new String[]{ReversalGatePolicy.ADMIN_OUT_OF_SERVICE, ReversalGatePolicy.ADMIN_IN_SERVICE_UNDELIVERED,
                ReversalGatePolicy.ADMIN_RESOLVED}) {
            assertFalse(m, m.contains("\u2014"));
            assertFalse(m, m.contains("\u2013"));
            assertFalse(m, m.contains("TFI"));
            assertFalse(m, m.toLowerCase().contains("every 15 min"));
        }
    }
}
