package castech.emvtxn.pos;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** POS-17 (6.2.24): did the register get the final result? */
public class PosRegisterDeliveryTest {

    @Test
    public void sentOnTheConnectionTheRequestCameInOnIsDelivered() {
        assertEquals(PosRegisterDelivery.Status.DELIVERED, PosRegisterDelivery.classify(true, 4, 4, 0));
    }

    @Test
    public void sentAfterAReconnectInsideTheProxyGraceIsDelivered() {
        // the 2026-11-02 incident shape: the drop, then the approval on connection 5 about 5 s later.
        // From the proxy release of 2026-11 the register's call waits 15 s across a drop.
        assertEquals(PosRegisterDelivery.Status.DELIVERED, PosRegisterDelivery.classify(true, 4, 5, 5_300));
        assertEquals(PosRegisterDelivery.Status.DELIVERED,
                PosRegisterDelivery.classify(true, 4, 5, PosRegisterDelivery.SAFE_GRACE_MILLIS));
    }

    @Test
    public void sentAfterAReconnectPastTheGraceIsAtRisk() {
        assertEquals(PosRegisterDelivery.Status.SENT_AFTER_RECONNECT,
                PosRegisterDelivery.classify(true, 4, 5, PosRegisterDelivery.SAFE_GRACE_MILLIS + 1));
        assertEquals(PosRegisterDelivery.Status.SENT_AFTER_RECONNECT, PosRegisterDelivery.classify(true, 4, 6, 40_000));
    }

    @Test
    public void graceMarginIsInsideTheProxys15Seconds() {
        assertTrue(PosRegisterDelivery.SAFE_GRACE_MILLIS < 15_000);
    }

    @Test
    public void notSentIsHeld() {
        assertEquals(PosRegisterDelivery.Status.HELD, PosRegisterDelivery.classify(false, 4, 4, 0));
        assertEquals(PosRegisterDelivery.Status.HELD, PosRegisterDelivery.classify(false, 4, 5, 1_000));
    }

    @Test
    public void noNoticeWhenDelivered() {
        assertNull(PosRegisterDelivery.notice(PosRegisterDelivery.Status.DELIVERED, true, "663800000008"));
        assertNull(PosRegisterDelivery.notice(PosRegisterDelivery.Status.ACKNOWLEDGED, true, "663800000008"));
    }

    @Test
    public void approvedNoticeTellsTheClerkNotToRunItAgain() {
        String n = PosRegisterDelivery.notice(PosRegisterDelivery.Status.SENT_AFTER_RECONNECT, true, "663800000008");
        assertEquals("The register may not have received this result.\n"
                + "This sale is APPROVED (Ref # 663800000008).\n"
                + "Do not run it again. Record it on the register as approved.", n);
    }

    @Test
    public void declinedNoticeSaysNothingWasCharged() {
        String n = PosRegisterDelivery.notice(PosRegisterDelivery.Status.HELD, false, "");
        assertEquals("The register may not have received this result.\n"
                + "This transaction was NOT approved. The card was not charged.", n);
    }

    @Test
    public void approvedWithoutAReferenceStillReads() {
        String n = PosRegisterDelivery.notice(PosRegisterDelivery.Status.HELD, true, null);
        assertTrue(n.contains("This sale is APPROVED.\n"));
    }

    @Test
    public void noticeHasNoDashes() {
        String n = PosRegisterDelivery.notice(PosRegisterDelivery.Status.HELD, true, "1")
                + PosRegisterDelivery.notice(PosRegisterDelivery.Status.HELD, false, "1");
        assertTrue(n.indexOf('—') < 0 && n.indexOf('–') < 0);
    }

    @Test
    public void currentIsPublishedAndClearedPerTransaction() {
        PosRegisterDelivery.clear();
        assertNull(PosRegisterDelivery.current());
        PosRegisterDelivery.publish(new PosRegisterDelivery.Record("flow-1", PosRegisterDelivery.Status.HELD, true, "R1"));
        assertEquals("flow-1", PosRegisterDelivery.current().flowId);
        PosRegisterDelivery.update("flow-2", PosRegisterDelivery.Status.ACKNOWLEDGED);   // another flow: ignored
        assertEquals(PosRegisterDelivery.Status.HELD, PosRegisterDelivery.current().status);
        PosRegisterDelivery.update("flow-1", PosRegisterDelivery.Status.ACKNOWLEDGED);
        assertEquals(PosRegisterDelivery.Status.ACKNOWLEDGED, PosRegisterDelivery.current().status);
        PosRegisterDelivery.clear();
        assertNull(PosRegisterDelivery.current());
    }

    // ---- POS-20 (6.2.25): what the clerk is told after a re-send ----

    private static PosRegisterDelivery.Status afterResend(PosRegisterDelivery.Status before, long sinceDrop) {
        PosRegisterDelivery.publish(new PosRegisterDelivery.Record("flow-1", before, true, "R1"));
        PosRegisterDelivery.afterRedelivery("flow-1", sinceDrop);
        PosRegisterDelivery.Status s = PosRegisterDelivery.current().status;
        PosRegisterDelivery.clear();
        return s;
    }

    @Test
    public void resendInsideTheGraceIsDelivered() {
        assertEquals(PosRegisterDelivery.Status.DELIVERED, afterResend(PosRegisterDelivery.Status.HELD, 4_000));
        assertEquals(PosRegisterDelivery.Status.DELIVERED, afterResend(PosRegisterDelivery.Status.DELIVERED, 4_000));
    }

    @Test
    public void resendOfAResultThoughtDeliveredPastTheGraceWarnsTheClerk() {
        assertEquals(PosRegisterDelivery.Status.SENT_AFTER_RECONNECT,
                afterResend(PosRegisterDelivery.Status.DELIVERED, PosRegisterDelivery.SAFE_GRACE_MILLIS + 1));
    }

    @Test
    public void resendPastTheGraceKeepsAnExistingWarningOrAck() {
        assertEquals(PosRegisterDelivery.Status.HELD, afterResend(PosRegisterDelivery.Status.HELD, 40_000));
        assertEquals(PosRegisterDelivery.Status.ACKNOWLEDGED, afterResend(PosRegisterDelivery.Status.ACKNOWLEDGED, 40_000));
    }
}
