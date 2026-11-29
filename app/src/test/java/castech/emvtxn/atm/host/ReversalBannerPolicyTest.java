package castech.emvtxn.atm.host;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

import castech.emvtxn.atm.host.ReversalBannerPolicy.Event;
import castech.emvtxn.atm.host.ReversalBannerPolicy.Shown;
import castech.emvtxn.atm.host.ReversalRetryPolicy.DrainTrigger;

/** REV-03 (6.2.28): when the centre banner shows, unit-tested without a device. */
public class ReversalBannerPolicyTest {

    @Test
    public void postTransaction_started_showsInProgress() {
        assertEquals(Shown.IN_PROGRESS, ReversalBannerPolicy.stateFor(DrainTrigger.POST_TRANSACTION, Event.STARTED));
    }

    @Test
    public void cleared_showsReversed() {
        assertEquals(Shown.REVERSED, ReversalBannerPolicy.stateFor(DrainTrigger.POST_TRANSACTION, Event.CLEARED));
        assertEquals(Shown.REVERSED, ReversalBannerPolicy.stateFor(DrainTrigger.OPERATOR_RETRY, Event.CLEARED));
    }

    @Test
    public void firstFailure_showsNotCompleted() {
        assertEquals(Shown.NOT_COMPLETED,
                ReversalBannerPolicy.stateFor(DrainTrigger.POST_TRANSACTION, Event.FAILED_FIRST_TIME));
        assertEquals(Shown.NOT_COMPLETED,
                ReversalBannerPolicy.stateFor(DrainTrigger.OPERATOR_PROCESS, Event.FAILED_FIRST_TIME));
    }

    @Test
    public void backgroundAndBoot_areSilent_forEveryEvent() {
        for (DrainTrigger t : new DrainTrigger[]{DrainTrigger.BACKGROUND, DrainTrigger.NETWORK, DrainTrigger.BOOT}) {
            for (Event e : Event.values()) {
                assertNull(t + "/" + e, ReversalBannerPolicy.stateFor(t, e));
            }
        }
    }

    @Test
    public void staleHidesTheProgressBanner_repeatFailureShowsNotCompleted() {
        assertEquals(Shown.HIDE, ReversalBannerPolicy.stateFor(DrainTrigger.POST_TRANSACTION, Event.STALE));
        assertEquals(Shown.NOT_COMPLETED, ReversalBannerPolicy.stateFor(DrainTrigger.OPERATOR_PROCESS, Event.FAILED_AGAIN));
    }

    /** Review C1: a banner that showed IN_PROGRESS must always be replaced or hidden. */
    @Test
    public void everyShowingTrigger_everyEndEvent_yieldsAState() {
        for (DrainTrigger t : DrainTrigger.values()) {
            if (!t.showsBanner()) continue;
            for (Event e : Event.values()) {
                if (e == Event.STARTED) continue;
                org.junit.Assert.assertNotNull(t + "/" + e, ReversalBannerPolicy.stateFor(t, e));
                org.junit.Assert.assertNotEquals(t + "/" + e, Shown.IN_PROGRESS, ReversalBannerPolicy.stateFor(t, e));
            }
        }
    }

    @Test
    public void failureEvent_firstTimeIsDecidedByPriorStatus() {
        assertEquals(Event.FAILED_FIRST_TIME,
                ReversalBannerPolicy.failureEvent(ReversalPersistenceManager.PendingReversal.STATUS_PENDING));
        assertEquals(Event.FAILED_AGAIN,
                ReversalBannerPolicy.failureEvent(ReversalPersistenceManager.PendingReversal.STATUS_FAILED));
    }
}
