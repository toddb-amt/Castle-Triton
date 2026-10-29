package castech.emvtxn;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.fail;

import org.junit.Test;

/** TIP-03 (6.2.22): tip_rounding none / nickel / dollar, half-up, never rounding a tip away to zero. */
public class TipRoundingTest {

    @Test
    public void parse_acceptsTheThreeValues_anyCase_trimmed() {
        assertSame(TipRounding.NONE, TipRounding.parse("none"));
        assertSame(TipRounding.NICKEL, TipRounding.parse(" Nickel "));
        assertSame(TipRounding.DOLLAR, TipRounding.parse("DOLLAR"));
    }

    @Test
    public void parse_refusesAnythingElse() {
        for (String bad : new String[] {"", "cent", "5", "dime", null}) {
            try { TipRounding.parse(bad); fail("accepted " + bad); } catch (IllegalArgumentException expected) { }
        }
    }

    @Test
    public void toParam_roundTrips() {
        for (TipRounding r : TipRounding.values()) assertSame(r, TipRounding.parse(r.toParam()));
        assertEquals("nickel", TipRounding.NICKEL.toParam());
    }

    @Test
    public void none_isTodaysCentRounding() {
        assertEquals(8_03, TipRounding.NONE.percentOf(53_50, 15));   // 8.025 → 8.03
        assertEquals(0, TipRounding.NONE.percentOf(2, 10));           // 0.2 cent → 0, as before
        assertEquals(3_03, TipRounding.NONE.round(3_03));
    }

    @Test
    public void nickel_roundsHalfUpFromTheExactAmount() {
        assertEquals(8_05, TipRounding.NICKEL.percentOf(53_50, 15));  // 8.025 → 8.05 (not 8.03 → 8.05 by luck)
        assertEquals(10_70, TipRounding.NICKEL.percentOf(53_47, 20)); // 10.694 → 10.70
        assertEquals(8_00, TipRounding.NICKEL.percentOf(53_47, 15));  // 8.0205 → 8.00
        assertEquals(8_00, TipRounding.NICKEL.percentOf(80_24, 10));  // 8.024 → 8.00: no double rounding via 8.02
        assertEquals(3_05, TipRounding.NICKEL.round(3_03));
        assertEquals(3_00, TipRounding.NICKEL.round(3_02));
        assertEquals(3_05, TipRounding.NICKEL.round(3_05));
    }

    @Test
    public void dollar_roundsHalfUp() {
        assertEquals(8_00, TipRounding.DOLLAR.percentOf(53_50, 15));  // 8.025 → 8
        assertEquals(9_00, TipRounding.DOLLAR.percentOf(60_00, 15));  // 9.00
        assertEquals(10_00, TipRounding.DOLLAR.percentOf(63_34, 15)); // 9.501 → 10
        assertEquals(3_00, TipRounding.DOLLAR.round(2_50));           // half up
        assertEquals(2_00, TipRounding.DOLLAR.round(2_49));
    }

    @Test
    public void aTipThatWouldRoundToZero_isOneUnit() {
        assertEquals(5, TipRounding.NICKEL.percentOf(20, 10));        // 2 cents → a nickel (owner 2026-10-29)
        assertEquals(5, TipRounding.NICKEL.round(1));
        assertEquals(1_00, TipRounding.DOLLAR.percentOf(3_00, 10));   // $0.30 → $1 (owner 2026-10-29)
        assertEquals(1_00, TipRounding.DOLLAR.round(5));
        assertEquals(0, TipRounding.NICKEL.percentOf(0, 10));         // no sale, no tip
        assertEquals(0, TipRounding.DOLLAR.round(0));
    }
}
