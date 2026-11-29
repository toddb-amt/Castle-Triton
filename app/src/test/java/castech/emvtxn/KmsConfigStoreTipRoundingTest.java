package castech.emvtxn;

import static org.junit.Assert.assertSame;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/** TIP-03 (6.2.22): tip_rounding is parsed like the other keys; an invalid value is logged and the previous value kept. */
public class KmsConfigStoreTipRoundingTest {

    private TipRounding before;

    @Before public void remember() { before = GlobalPara.atmTipRounding; GlobalPara.atmTipRounding = TipRounding.NONE; }
    @After public void restore() { GlobalPara.atmTipRounding = before; }

    @Test
    public void theDefault_isNone() {
        assertSame(TipRounding.NONE, GlobalPara.atmTipRounding);
    }

    @Test
    public void aValidValue_isApplied() {
        KmsConfigStore.applyPayload("tip_rounding=nickel\n");
        assertSame(TipRounding.NICKEL, GlobalPara.atmTipRounding);
        KmsConfigStore.applyPayload("tip_rounding= Dollar \n");
        assertSame(TipRounding.DOLLAR, GlobalPara.atmTipRounding);
        KmsConfigStore.applyPayload("tip_rounding=none\n");
        assertSame(TipRounding.NONE, GlobalPara.atmTipRounding);
    }

    @Test
    public void anInvalidValue_keepsThePreviousOne() {
        KmsConfigStore.applyPayload("tip_rounding=nickel\n");
        KmsConfigStore.applyPayload("tip_rounding=penny\n");
        assertSame(TipRounding.NICKEL, GlobalPara.atmTipRounding);
        KmsConfigStore.applyPayload("tip_rounding=\n");
        assertSame(TipRounding.NICKEL, GlobalPara.atmTipRounding);
    }

    @Test
    public void absent_leavesItAlone() {
        GlobalPara.atmTipRounding = TipRounding.DOLLAR;
        KmsConfigStore.applyPayload("tips_enabled=true\n");
        assertSame(TipRounding.DOLLAR, GlobalPara.atmTipRounding);
    }
}
