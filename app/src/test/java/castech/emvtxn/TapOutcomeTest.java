package castech.emvtxn;

import static castech.emvtxn.TapOutcome.Decision.GO_ONLINE;
import static castech.emvtxn.TapOutcome.Decision.NOT_PROCESSED;
import static castech.emvtxn.TapOutcome.Decision.OFFLINE_APPROVED;
import static castech.emvtxn.TapOutcome.Decision.OFFLINE_DECLINED;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * TAP-03 (6.2.21): what the ATM does with the contactless kernel's verdict. The kernel ends a tap
 * one of three ways (CtEMVCL {@code EMVCLRcDataAnalyze.transResult}): 0x0002 approved offline,
 * 0x0003 declined offline, 0x0004 go online. Only "go online" may reach the processor; an ATM has
 * no offline approval, so the other two end at the terminal as a DECLINE with a reason, never as
 * an approval (field 2026-10-27: an offline-approved tap printed STATUS: APPROVED and the
 * cardholder was never charged).
 */
public class TapOutcomeTest {

    @Test
    public void online_goesToTheHost() {
        assertEquals(GO_ONLINE, TapOutcome.decide((short) 0x0004));
    }

    @Test
    public void anOfflineApproval_isRefused_notApproved() {
        assertEquals(OFFLINE_APPROVED, TapOutcome.decide((short) 0x0002));
    }

    @Test
    public void anOfflineDecline_isADecline() {
        assertEquals(OFFLINE_DECLINED, TapOutcome.decide((short) 0x0003));
    }

    @Test
    public void anythingElse_isNotProcessed() {
        assertEquals(NOT_PROCESSED, TapOutcome.decide((short) 0x0000));
        assertEquals(NOT_PROCESSED, TapOutcome.decide((short) 0x0001));
        assertEquals(NOT_PROCESSED, TapOutcome.decide((short) 0x00FF));
    }

    @Test
    public void onlyTheOnlineOutcome_mayBeSentToTheHost() {
        assertTrue(TapOutcome.sendsToHost(GO_ONLINE));
        assertFalse(TapOutcome.sendsToHost(OFFLINE_APPROVED));
        assertFalse(TapOutcome.sendsToHost(OFFLINE_DECLINED));
        assertFalse(TapOutcome.sendsToHost(NOT_PROCESSED));
    }

    @Test
    public void aTapEndedAtTheTerminal_hasATerminalCode_notAHostCode() {
        assertEquals("CL_OFFLINE", TapOutcome.responseCode(OFFLINE_APPROVED, (short) 0x0002));
        assertEquals("CL_DECLINED", TapOutcome.responseCode(OFFLINE_DECLINED, (short) 0x0003));
        assertEquals("CL_00FF", TapOutcome.responseCode(NOT_PROCESSED, (short) 0x00FF));
        assertNull(TapOutcome.responseCode(GO_ONLINE, (short) 0x0004));
    }

    @Test
    public void theReason_tellsTheCustomerToInsertTheCard() {
        for (TapOutcome.Decision d : new TapOutcome.Decision[] {OFFLINE_APPROVED, OFFLINE_DECLINED, NOT_PROCESSED}) {
            String reason = TapOutcome.reason(d);
            assertTrue(d + ": blank reason", reason != null && !reason.trim().isEmpty());
            assertTrue(d + ": " + reason, reason.toLowerCase().contains("insert"));
            assertFalse(d + ": a refused tap must not read as approved: " + reason, reason.toLowerCase().contains("approved"));
        }
        assertNull(TapOutcome.reason(GO_ONLINE));
    }
}
