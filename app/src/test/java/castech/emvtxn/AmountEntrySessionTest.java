package castech.emvtxn;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * AMT-05 (6.2.23, bench 2026-10-30): after a transaction reached the receipt, the next customer found
 * the previous amount already in the field. The pager had torn down the amount screen's view but kept
 * the fragment, and its only reset (setUserVisibleHint) ran while the fragment was detached and was
 * skipped. The typed amount now lives in an {@link AmountEntrySession} that MainActivity.navigateToPage
 * starts fresh on every showing.
 */
public class AmountEntrySessionTest {

    @Test
    public void typedAmount_isGone_onTheNextShowing() {
        AmountEntrySession s = new AmountEntrySession();
        s.onShown();
        s.digit(1); s.digit(0); s.digit(0); s.digit(0);
        assertEquals(1000, s.cents());

        s.onShown();                         // the next customer

        assertTrue(s.isEmpty());
        assertEquals("$0.00", s.text());
    }

    @Test
    public void preset_isGone_andNotChargedExactly_onTheNextShowing() {
        AmountEntrySession s = new AmountEntrySession();
        s.preset(2000);
        assertTrue(s.fromPreset());

        s.onShown();

        assertTrue(s.isEmpty());
        assertFalse("a stale preset flag would skip rounding for the next typed amount", s.fromPreset());
    }

    @Test
    public void afterAPreset_theNextShowingTypesFromTheCents() {
        AmountEntrySession s = new AmountEntrySession();
        s.preset(2000);
        s.onShown();

        s.digit(5);                          // not "replace the preset" left over from last time

        assertEquals(5, s.cents());
    }

    @Test
    public void typing_afterAPreset_isTyped_notPreset() {
        AmountEntrySession s = new AmountEntrySession();
        s.preset(2000);
        s.digit(5);
        assertFalse(s.fromPreset());
        assertEquals(5, s.cents());
        s.preset(4000);
        s.backspace();
        assertFalse(s.fromPreset());
        assertEquals(400, s.cents());
    }

    @Test
    public void clear_emptiesTheField_andDropsThePresetFlag() {
        AmountEntrySession s = new AmountEntrySession();
        s.preset(6000);
        s.clear();
        assertTrue(s.isEmpty());
        assertFalse(s.fromPreset());
    }

    @Test
    public void ignoredDigit_reportsFalse_andKeepsThePresetFlag() {
        AmountEntrySession s = new AmountEntrySession();
        assertFalse("a leading zero is ignored", s.digit(0));
        s.preset(1000);
        assertFalse(s.digit(42));
        assertTrue(s.fromPreset());
    }
}
