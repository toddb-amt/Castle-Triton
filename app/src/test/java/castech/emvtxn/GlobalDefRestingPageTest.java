package castech.emvtxn;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** KEY-02: the idle key watch renews only while the terminal rests on idle or main menu. */
public class GlobalDefRestingPageTest {

    @Test
    public void idleAndMainMenuAreResting() {
        assertTrue(GlobalDef.isRestingPage(GlobalDef.d_PAGE_IDLE));
        assertTrue(GlobalDef.isRestingPage(GlobalDef.d_PAGE_MAIN_MENU));
    }

    @Test
    public void anyCustomerOrAdminScreenIsNot() {
        assertFalse(GlobalDef.isRestingPage(GlobalDef.d_PAGE_AMOUNT_SELECTION));
        assertFalse(GlobalDef.isRestingPage(GlobalDef.d_PAGE_TIP));
        assertFalse(GlobalDef.isRestingPage(GlobalDef.d_PAGE_TRANSACTION));
        assertFalse(GlobalDef.isRestingPage(GlobalDef.d_PAGE_RECEIPT));
        assertFalse(GlobalDef.isRestingPage(GlobalDef.d_PAGE_SETTING));
    }
}
