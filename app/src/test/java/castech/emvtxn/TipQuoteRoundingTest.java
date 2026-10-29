package castech.emvtxn;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * TIP-03 (6.2.22): with tip_rounding the tips round, so the Tender Amount (withdrawal - tip) never
 * has pennies. The sale is used as typed; Change Due carries its odd pennies (owner 2026-10-29).
 */
public class TipQuoteRoundingTest {

    private static final long STEP = 10_00, MAX = 500_00;

    private static AmountBreakdown sale(long cents) {
        return AmountBreakdown.of(cents, 0L, STEP, true, true, 3.00, 0.0);
    }

    private static TipQuote quote(long saleCents, String presets, TipRounding r) {
        return TipQuote.of(sale(saleCents), TipPresets.parse(presets), r, STEP, MAX, true, 3.00, 0.0);
    }

    @Test
    public void partnerExample_nickel() {
        TipQuote.Option fifteen = quote(53_50, "10,15,20", TipRounding.NICKEL).options.get(1);
        assertEquals(8_05, fifteen.tipCents);
        assertEquals(70_00, fifteen.amounts.withdrawal);
        TenderSummary t = TenderSummary.of(fifteen.amounts);
        assertEquals(8_45, t.changeDue);
        assertEquals(61_95, t.tender);
    }

    @Test
    public void partnerExample_dollar() {
        TipQuote.Option fifteen = quote(53_50, "10,15,20", TipRounding.DOLLAR).options.get(1);
        assertEquals(8_00, fifteen.tipCents);
        TenderSummary t = TenderSummary.of(fifteen.amounts);
        assertEquals(8_50, t.changeDue);
        assertEquals(62_00, t.tender);
    }

    @Test
    public void anOddPennySale_stillGivesANickelTender_changeDueKeepsThePennies() {
        TipQuote.Option twenty = quote(53_47, "10,15,20", TipRounding.NICKEL).options.get(2);
        assertEquals(10_70, twenty.tipCents);
        TenderSummary t = TenderSummary.of(twenty.amounts);
        assertEquals(53_47, t.sale);
        assertEquals(5_83, t.changeDue);
        assertEquals(59_30, t.tender);
    }

    @Test
    public void none_isUnchanged() {
        assertEquals(8_03, quote(53_50, "10,15,20", TipRounding.NONE).options.get(1).tipCents);
        assertEquals(8_03, TipQuote.of(sale(53_50), TipPresets.DEFAULT, STEP, MAX, true, 3.00, 0.0).options.get(1).tipCents);
    }

    @Test
    public void dollarPresets_roundToo() {
        TipQuote q = quote(53_50, "$1,$2.50,$5", TipRounding.DOLLAR);
        assertEquals(3_00, q.options.get(1).tipCents);
        assertEquals("$3", q.options.get(1).label);          // the button shows what is charged
        assertEquals("$1", q.options.get(0).label);
        assertEquals("$2.50", quote(53_50, "$1,$2.50,$5", TipRounding.NICKEL).options.get(1).label);
    }

    @Test
    public void aTipThatWouldRoundToZero_isOneUnit_andEnabled() {
        TipQuote n = quote(20, "10,15,20", TipRounding.NICKEL);
        assertEquals(5, n.options.get(0).tipCents);
        assertTrue(n.options.get(0).enabled);
        TipQuote d = quote(3_00, "10,15,20", TipRounding.DOLLAR);
        assertEquals(1_00, d.options.get(0).tipCents);
        assertTrue(d.options.get(0).enabled);
    }

    @Test
    public void customTip_isRounded_andFlagged() {
        TipQuote q = quote(53_50, "10,15,20", TipRounding.NICKEL);
        TipQuote.Custom c = q.custom(3_03);
        assertNull(c.failure);
        assertEquals(3_05, c.amounts.tip);
        assertTrue(c.rounded);
        TipQuote.Custom exact = q.custom(3_05);
        assertEquals(3_05, exact.amounts.tip);
        assertFalse(exact.rounded);
        TipQuote.Custom tiny = q.custom(1);
        assertEquals(5, tiny.amounts.tip);
        assertTrue(tiny.rounded);
    }

    @Test
    public void customTip_withNone_isAsTyped() {
        TipQuote.Custom c = quote(53_50, "10,15,20", TipRounding.NONE).custom(3_03);
        assertEquals(3_03, c.amounts.tip);
        assertFalse(c.rounded);
    }

    @Test
    public void customLimit_isAWholeUnit_andAnythingRoundingAboveItIsRefused() {
        // max 500, sale 491.47 → the largest tip is 8.53; nickel → 8.50 shown, 8.52 rounds to 8.50 and fits
        TipQuote q = quote(491_47, "10,15,20", TipRounding.NICKEL);
        assertEquals(8_50, q.customLimitCents);
        assertNull(q.custom(8_52).failure);
        assertEquals(8_50, q.custom(8_52).amounts.tip);
        assertEquals(TipQuote.OVER_LIMIT, q.custom(8_53).failure);    // → 8.55, withdrawal 510
        assertEquals(TipQuote.OVER_LIMIT, q.custom(Long.MAX_VALUE).failure);
        assertEquals(8_00, quote(491_47, "10,15,20", TipRounding.DOLLAR).customLimitCents);
    }

    @Test
    public void exceedsSale_comparesTheRoundedTip() {
        TipQuote q = quote(1_00, "10,15,20", TipRounding.DOLLAR);
        assertFalse(q.custom(1_00).exceedsSale);
        assertTrue(q.custom(1_50).exceedsSale);                    // → $2 on a $1 sale
    }
}
