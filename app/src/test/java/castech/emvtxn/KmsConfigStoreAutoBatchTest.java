package castech.emvtxn;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/** BATCH-01 (6.2.27): auto_batch_time is applied like the other keys; only "off" turns it off. */
public class KmsConfigStoreAutoBatchTest {

    private AutoBatchTime before;

    @Before public void remember() { before = GlobalPara.atmAutoBatchTime; GlobalPara.atmAutoBatchTime = AutoBatchTime.OFF; }
    @After public void restore() { GlobalPara.atmAutoBatchTime = before; }

    @Test
    public void setsTime() {
        KmsConfigStore.applyPayload("auto_batch_time=23:30\n");
        assertEquals("23:30", GlobalPara.atmAutoBatchTime.toParam());
    }

    @Test
    public void offTurnsOff() {
        KmsConfigStore.applyPayload("auto_batch_time=23:30\n");
        KmsConfigStore.applyPayload("auto_batch_time=off\n");
        assertSame(AutoBatchTime.OFF, GlobalPara.atmAutoBatchTime);
    }

    @Test
    public void invalidKeepsCurrent() {
        KmsConfigStore.applyPayload("auto_batch_time=23:30\n");
        KmsConfigStore.applyPayload("auto_batch_time=25:00\n");
        assertEquals("23:30", GlobalPara.atmAutoBatchTime.toParam());
    }

    @Test
    public void blankValueKeepsCurrent() {
        KmsConfigStore.applyPayload("auto_batch_time=23:30\n");
        KmsConfigStore.applyPayload("auto_batch_time=\n");
        assertEquals("23:30", GlobalPara.atmAutoBatchTime.toParam());
    }

    @Test
    public void absentKeyLeavesValue() {
        KmsConfigStore.applyPayload("auto_batch_time=23:30\n");
        KmsConfigStore.applyPayload("tips_enabled=false\n");
        assertEquals("23:30", GlobalPara.atmAutoBatchTime.toParam());
    }
}
