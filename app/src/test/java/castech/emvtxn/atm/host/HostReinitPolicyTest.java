package castech.emvtxn.atm.host;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** HOST-16: a CasHUB change to the host block rebuilds the host service, but never mid-use. */
public class HostReinitPolicyTest {

    @Test
    public void sameSignatureIsNoChange() {
        assertFalse(HostReinitPolicy.hostBlockChanged("EFX|h|9020|TEST0001|true|STD1", "EFX|h|9020|TEST0001|true|STD1"));
    }

    @Test
    public void newTerminalIdIsAChange() {
        assertTrue(HostReinitPolicy.hostBlockChanged("EFX|h|9020|TEST0001|true|STD1", "EFX|h|9020|TEST0002|true|STD1"));
    }

    @Test
    public void noRunningServiceIsAChange() {
        assertTrue(HostReinitPolicy.hostBlockChanged(null, "EFX|h|9020|TEST0001|true|STD1"));
    }

    @Test
    public void idleTerminalMayRebuild() {
        assertFalse(HostReinitPolicy.mustWait(false, false, false, false, false, false, true));
    }

    @Test
    public void waitsForAWalkUpTransaction() {
        assertTrue(HostReinitPolicy.mustWait(true, false, false, false, false, false, true));
    }

    @Test
    public void waitsForAHostTransaction() {
        assertTrue(HostReinitPolicy.mustWait(false, true, false, false, false, false, true));
    }

    @Test
    public void waitsForARegisterTransaction() {
        assertTrue(HostReinitPolicy.mustWait(false, false, true, false, false, false, true));
    }

    @Test
    public void waitsForABatchClose() {
        assertTrue(HostReinitPolicy.mustWait(false, false, false, true, false, false, true));
    }

    @Test
    public void waitsWhileSomeoneIsOffTheIdleScreen() {
        assertTrue(HostReinitPolicy.mustWait(false, false, false, false, false, false, false));
    }

    @Test
    public void waitsForAKeyDownload() {
        // review I1: the old download would carry on under the old terminal ID
        assertTrue(HostReinitPolicy.mustWait(false, false, false, false, true, false, true));
    }

    @Test
    public void waitsForAReversalDrain() {
        // review I2: a rebuild cut an in-flight reversal and burned its retry rounds
        assertTrue(HostReinitPolicy.mustWait(false, false, false, false, false, true, true));
    }
}
