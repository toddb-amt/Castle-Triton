package castech.emvtxn.atm.host;

/**
 * REV-03 (6.2.28): when the centre reversal banner shows. Frontline staff said they never knew a
 * reversal was happening. Pure Java; {@code AtmHostService} emits, {@code MainActivity} draws.
 *
 * <ul>
 *   <li>Shown only when a person is at the terminal: after the customer's own transaction, for
 *       Admin Retry / Process Reversals, and for a register-initiated reversal.</li>
 *   <li>Silent for the boot drain and background rounds. A STALE record only removes the progress
 *       overlay (the small top banner and Admin show it).</li>
 * </ul>
 */
public final class ReversalBannerPolicy {

    private ReversalBannerPolicy() {}

    /** What the drain saw. */
    public enum Event { STARTED, CLEARED, FAILED_FIRST_TIME, FAILED_AGAIN, STALE }

    /** What the banner shows. Mirrors {@code castech.emvtxn.ReversalBanner.State} (no UI class here). */
    public enum Shown { IN_PROGRESS, REVERSED, NOT_COMPLETED, /** remove an IN_PROGRESS overlay */ HIDE }

    /** Null = no banner for this event. */
    public static Shown stateFor(ReversalRetryPolicy.DrainTrigger t, Event e) {
        if (t == null || !t.showsBanner()) return null;
        // Review C1: every event after STARTED replaces or removes the amber overlay, which has
        // no button and blocks the screen.
        switch (e) {
            case STARTED:           return Shown.IN_PROGRESS;
            case CLEARED:           return Shown.REVERSED;
            case FAILED_FIRST_TIME:
            case FAILED_AGAIN:      return Shown.NOT_COMPLETED;   // a person is at the terminal
            case STALE:             return Shown.HIDE;            // not sent: the top banner + Admin carry it
            default:                return Shown.HIDE;
        }
    }

    /** A failed attempt loop alerts only the first time the record goes FAILED. */
    public static Event failureEvent(String statusBeforeAttempt) {
        return ReversalPersistenceManager.PendingReversal.STATUS_FAILED.equals(statusBeforeAttempt)
                ? Event.FAILED_AGAIN : Event.FAILED_FIRST_TIME;
    }
}
