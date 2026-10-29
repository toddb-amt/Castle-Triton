package castech.emvtxn;

import java.util.Locale;

/**
 * TIP-03 (6.2.22): how tips round, from the CasHUB key {@code tip_rounding}: {@code none} (the
 * default, a percentage tip rounds to the cent as before), {@code nickel} or {@code dollar}. Pennies
 * are no longer made, and the Tender Amount is the withdrawal (whole tens) minus the tip, so a
 * rounded tip gives a tender with no pennies. The sale stays as typed; Change Due keeps its odd
 * pennies (owner decision 2026-10-29). Rounding is half-up from the exact amount; with nickel or
 * dollar a tip never rounds away to nothing, it becomes one unit (5¢ or $1). Pure Java, pinned by
 * TipRoundingTest.
 */
public enum TipRounding {
    NONE(1), NICKEL(5), DOLLAR(100);

    public static final String KEY = "tip_rounding";

    /** The rounding unit in cents. */
    public final long unitCents;

    TipRounding(long unitCents) { this.unitCents = unitCents; }

    /** none / nickel / dollar, any case, trimmed; anything else throws with a reason. */
    public static TipRounding parse(String raw) {
        String t = raw == null ? "" : raw.trim().toLowerCase(Locale.US);
        for (TipRounding r : values()) if (r.toParam().equals(t)) return r;
        throw new IllegalArgumentException(KEY + ": \"" + (raw == null ? "" : raw.trim()) + "\" is not none, nickel or dollar");
    }

    /** The value as CasHUB carries it. */
    public String toParam() { return name().toLowerCase(Locale.US); }

    /** {@code percent}% of the sale, rounded once, half-up, from the exact hundredths of a cent. */
    public long percentOf(long saleCents, int percent) {
        return roundHundredths(saleCents * percent);
    }

    /** A tip in cents (a dollar preset or a typed tip), rounded half-up to the unit. */
    public long round(long cents) {
        return roundHundredths(cents * 100);
    }

    private long roundHundredths(long hundredthsOfACent) {
        long perUnit = unitCents * 100;
        long r = (hundredthsOfACent + perUnit / 2) / perUnit * unitCents;
        return (r == 0 && hundredthsOfACent > 0 && this != NONE) ? unitCents : r;
    }

    /** For the Admin card: "" for none, "nearest 5¢" or "nearest $1". */
    public String describe() {
        switch (this) {
            case NICKEL: return "nearest 5¢";
            case DOLLAR: return "nearest $1";
            default:     return "";
        }
    }
}
