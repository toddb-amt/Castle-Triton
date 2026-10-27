package castech.emvtxn;

import java.util.Locale;

/**
 * TAP-05 (6.2.21): plain words for a contactless reader error. Pure Java, no Android.
 *
 * <p>When {@code performTransactionEx} or {@code analyzeTransactionEx} fails, the tap ends at the
 * terminal (no host call, no money). The kernel's return code goes to the journal row as the response
 * code, so MyView and the history card keep it; the customer and the slip get a reason they can act on.
 * Before this the slip read "Contactless read error - 0xA00000F3", which stores took for a bank decline
 * (field screenshot 2026-10-26, bench 2026-10-27). Codes from the CtEMVCL reference (d_EMVCL_RC_*).
 * The retry loop for these codes is a separate ticket (TAP-06); the wording stands on its own.
 */
public final class TapReadError {

    public static final int MORE_CARDS        = 0xA00000F3;
    public static final int NO_CARD           = 0xA00000F2;
    public static final int FAILURE           = 0xA00000FF;
    public static final int OVER_TAP_LIMIT    = 0xA00000E8;
    public static final int SEE_PHONE         = 0xA00000E4;
    public static final int NO_APPLICATION    = 0xA00000E7;
    public static final int INVALID_SCHEME    = 0xA00000F5;
    public static final int NO_EMV_TAGS       = 0xA00000F1;

    private TapReadError() {}

    /** The journal / MyView code: the kernel's return code as eight hex digits. */
    public static String code(int rc) {
        return String.format(Locale.US, "%08X", rc);
    }

    /** The customer-facing reason for the screen and the slip; never null, never the word "error". */
    public static String reason(int rc) {
        switch (rc) {
            case MORE_CARDS:     return "More than one card detected - present one card";
            case NO_CARD:        return "No card read - try again or insert card";
            case FAILURE:        return "Card not read - try again or insert card";
            case OVER_TAP_LIMIT: return "Amount over the tap limit - please insert card";
            case SEE_PHONE:      return "See your phone, then tap again";
            case NO_APPLICATION:
            case INVALID_SCHEME: return "Card not accepted by tap - please insert card";
            case NO_EMV_TAGS:    return "Card not read - please insert card";
            default:             return "Card not read (code " + code(rc) + ") - please insert card";
        }
    }
}
