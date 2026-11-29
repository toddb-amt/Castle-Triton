package castech.emvtxn.atm.host;

import castech.emvtxn.atm.host.AtmTransactionManager.ReversalOutcome;
import castech.emvtxn.atm.host.ReversalPersistenceManager.PendingReversal;

/**
 * REV-05 (6.2.28): which reversal records a drain may attempt, and what happens to a record after
 * an attempt. Pure Java; {@code AtmHostService} applies it.
 *
 * <ul>
 *   <li>Automatic triggers (15-minute tick, network recovery, boot) retry a FAILED record at most
 *       {@link #MAX_AUTO_ROUNDS} times in total. Operator triggers do not count and ignore the cap.</li>
 *   <li>A parseable host reply that is not an acceptance ends automatic retrying: the host
 *       answered, and asking again will not change it.</li>
 *   <li>STALE records are never attempted by anyone. PRESEND records belong to the transaction in
 *       flight (or to the startup sweep).</li>
 * </ul>
 */
public final class ReversalRetryPolicy {

    private ReversalRetryPolicy() {}

    public static final int MAX_AUTO_ROUNDS = 3;

    private static final java.util.concurrent.atomic.AtomicBoolean STARTUP_SWEEP_DONE =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    /**
     * Review I2: the orphaned-PRESEND sweep may run once per process. The host service is also
     * rebuilt on a config change or Admin Save, when a PRESEND record can belong to a live
     * transaction. Returns true for the first caller only.
     */
    public static boolean claimStartupSweep() {
        return STARTUP_SWEEP_DONE.compareAndSet(false, true);
    }

    /** Tests only. */
    static void resetStartupSweepForTest() {
        STARTUP_SWEEP_DONE.set(false);
    }

    /** Who started a drain. */
    public enum DrainTrigger {
        /** Right after the customer's own transaction. Active records only. */
        POST_TRANSACTION,
        /** The 15-minute background tick. */
        BACKGROUND,
        /** The network came back. */
        NETWORK,
        /** App start. */
        BOOT,
        /** Admin "Retry now" on one record. */
        OPERATOR_RETRY,
        /** Admin "Process Reversals". */
        OPERATOR_PROCESS;

        /** Counts against {@link #MAX_AUTO_ROUNDS}. */
        public boolean isAutomatic() {
            return this == BACKGROUND || this == NETWORK || this == BOOT;
        }

        /** A person is at the terminal: show the centre banner (REV-03, settled item 4). */
        public boolean showsBanner() {
            return this == POST_TRANSACTION || this == OPERATOR_RETRY || this == OPERATOR_PROCESS;
        }

        /** May FAILED records be attempted at all by this trigger? */
        boolean includesFailed() {
            // OPERATOR_RETRY: its one record was put back to PENDING by markForRetry.
            return this != POST_TRANSACTION && this != OPERATOR_RETRY;
        }
    }

    /** May a drain started by {@code t} attempt a record with this status and round count? */
    public static boolean eligible(String status, int autoRounds, DrainTrigger t) {
        if (status == null) return false;
        if (PendingReversal.STATUS_STALE.equals(status)) return false;
        if (PendingReversal.STATUS_PENDING_PRESEND.equals(status)) return false;
        if (ReversalGatePolicy.isActive(status)) return true;
        if (PendingReversal.STATUS_FAILED.equals(status)) {
            if (!t.includesFailed()) return false;
            return !t.isAutomatic() || autoRounds < MAX_AUTO_ROUNDS;
        }
        return false;
    }

    /** Stop the per-record attempt loop after this outcome (only NO_REPLY is worth another try). */
    public static boolean stopAttemptsAfter(ReversalOutcome o) {
        return o != ReversalOutcome.NO_REPLY;
    }

    /** The record's status after an attempt loop that did not end in ACCEPTED. */
    public static String statusAfter(ReversalOutcome o) {
        return o == ReversalOutcome.STALE ? PendingReversal.STATUS_STALE : PendingReversal.STATUS_FAILED;
    }

    /** The record's automatic-round count after an attempt loop started by {@code t}. */
    public static int autoRoundsAfter(int current, DrainTrigger t, ReversalOutcome o) {
        if (o == ReversalOutcome.REJECTED) return Math.max(current, MAX_AUTO_ROUNDS);
        return t.isAutomatic() ? current + 1 : current;
    }

    /**
     * Settled item 9: a PRESEND record found at startup (crash between pre-persist and reply).
     * If its 85 was the last one sent, the host may have it: drain it as a timeout reversal.
     * Anything else is stale.
     */
    public static String presendSweepStatus(int recordSeq, int lastSent) {
        return lastSent != 0 && recordSeq == lastSent
                ? PendingReversal.STATUS_PENDING : PendingReversal.STATUS_STALE;
    }
}
