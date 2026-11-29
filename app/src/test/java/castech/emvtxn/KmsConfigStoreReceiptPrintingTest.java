package castech.emvtxn;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/** RCPT-04 (6.2.21): receipt_printing is a boolean exactly like swipe_enabled; invalid values leave it alone. */
public class KmsConfigStoreReceiptPrintingTest {

    private boolean before;

    @Before public void remember() { before = GlobalPara.atmReceiptPrinting; GlobalPara.atmReceiptPrinting = true; }
    @After public void restore() { GlobalPara.atmReceiptPrinting = before; }

    @Test
    public void defaultIsOn() {
        assertTrue(GlobalPara.atmReceiptPrinting);
    }

    @Test
    public void trueAndOne_turnItOn() {
        GlobalPara.atmReceiptPrinting = false;
        KmsConfigStore.applyPayload("receipt_printing=true\n");
        assertTrue(GlobalPara.atmReceiptPrinting);
        GlobalPara.atmReceiptPrinting = false;
        KmsConfigStore.applyPayload("receipt_printing=1\n");
        assertTrue(GlobalPara.atmReceiptPrinting);
        GlobalPara.atmReceiptPrinting = false;
        KmsConfigStore.applyPayload("receipt_printing= TRUE \n");
        assertTrue(GlobalPara.atmReceiptPrinting);
    }

    @Test
    public void falseAndZero_turnItOff() {
        KmsConfigStore.applyPayload("receipt_printing=false\n");
        assertFalse(GlobalPara.atmReceiptPrinting);
        GlobalPara.atmReceiptPrinting = true;
        KmsConfigStore.applyPayload("receipt_printing=0\n");
        assertFalse(GlobalPara.atmReceiptPrinting);
    }

    @Test
    public void anInvalidValue_isIgnored_previousValueStands() {
        KmsConfigStore.applyPayload("receipt_printing=maybe\n");
        assertTrue(GlobalPara.atmReceiptPrinting);
        GlobalPara.atmReceiptPrinting = false;
        KmsConfigStore.applyPayload("receipt_printing=\n");
        assertFalse(GlobalPara.atmReceiptPrinting);
    }

    @Test
    public void absent_leavesItAlone() {
        GlobalPara.atmReceiptPrinting = false;
        KmsConfigStore.applyPayload("swipe_enabled=true\n");
        assertFalse(GlobalPara.atmReceiptPrinting);
    }
}
