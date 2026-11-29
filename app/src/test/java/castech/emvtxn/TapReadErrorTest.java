package castech.emvtxn;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * TAP-05 (6.2.21): a contactless reader error ends the transaction at the terminal with words the customer
 * and support can act on, not the kernel's hex code. The code itself stays in the journal row
 * (atmResponseCode), so MyView and the history card still carry it. Bench 2026-10-27: a wallet with two
 * tap cards gave 0xA00000F3 (MORE_CARDS) and the slip read "Contactless read error - 0xA00000F3".
 */
public class TapReadErrorTest {

    @Test
    public void moreThanOneCard_saysSo() {
        assertEquals("More than one card detected - present one card", TapReadError.reason(0xA00000F3));
    }

    @Test
    public void noCardOrGeneralFailure_asksForAnotherTryOrInsert() {
        assertEquals("No card read - try again or insert card", TapReadError.reason(0xA00000F2));
        assertEquals("Card not read - try again or insert card", TapReadError.reason(0xA00000FF));
    }

    @Test
    public void amountOverTheTapLimit_asksForInsert() {
        assertEquals("Amount over the tap limit - please insert card", TapReadError.reason(0xA00000E8));
    }

    @Test
    public void phoneWallet_asksToFinishOnThePhone() {
        assertEquals("See your phone, then tap again", TapReadError.reason(0xA00000E4));
    }

    @Test
    public void cardNotAcceptedByTap_asksForInsert() {
        assertEquals("Card not accepted by tap - please insert card", TapReadError.reason(0xA00000E7));
        assertEquals("Card not accepted by tap - please insert card", TapReadError.reason(0xA00000F5));
        assertEquals("Card not read - please insert card", TapReadError.reason(0xA00000F1));
    }

    @Test
    public void anUnknownCode_isStillPlainWords_withTheCode() {
        String r = TapReadError.reason(0xA00000C1);
        assertEquals("Card not read (code A00000C1) - please insert card", r);
        assertFalse(r.toLowerCase().contains("error"));
    }

    @Test
    public void theJournalCode_isTheKernelsHex() {
        assertEquals("A00000F3", TapReadError.code(0xA00000F3));
        assertEquals("00000001", TapReadError.code(1));
    }

    @Test
    public void everyReason_fitsTheSlipAndSaysInsertOrTap() {
        for (int rc : new int[] {0xA00000F3, 0xA00000F2, 0xA00000FF, 0xA00000E8, 0xA00000E4, 0xA00000E7, 0xA00000F5, 0xA00000F1, 0xA00000C1}) {
            String r = TapReadError.reason(rc);
            assertTrue(r, r.length() <= 52);
            assertTrue(r, r.contains("insert") || r.contains("tap") || r.contains("try again") || r.contains("one card"));
        }
    }
}
