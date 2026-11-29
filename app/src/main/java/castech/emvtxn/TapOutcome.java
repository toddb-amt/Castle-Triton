package castech.emvtxn;

import java.util.Locale;

/**
 * TAP-03 (6.2.21): what the ATM does with the contactless kernel's verdict. Pure Java, no Android.
 *
 * <p>CtEMVCL ends a tap with {@code EMVCLRcDataAnalyze.transResult}: 0x0002 the card approved it
 * offline, 0x0003 the card declined it offline, 0x0004 go online. An ATM has no offline approval:
 * cash moves only when the processor says so. Only {@link Decision#GO_ONLINE} may be sent to the
 * host; every other verdict ends at the terminal as a DECLINE with a terminal code and a reason the
 * customer can act on (insert the card, which always goes online), never as an approval. Before
 * this the offline verdicts fell through with the host never contacted and the slip read
 * STATUS: APPROVED from the EMV code alone (field, 2026-10-27). Pinned by TapOutcomeTest.
 */
public final class TapOutcome {

    public enum Decision { GO_ONLINE, OFFLINE_APPROVED, OFFLINE_DECLINED, NOT_PROCESSED }

    public static final short KERNEL_APPROVED = 0x0002;
    public static final short KERNEL_DECLINED = 0x0003;
    public static final short KERNEL_ONLINE   = 0x0004;

    private TapOutcome() {}

    public static Decision decide(short kernelResult) {
        switch (kernelResult) {
            case KERNEL_ONLINE:   return Decision.GO_ONLINE;
            case KERNEL_APPROVED: return Decision.OFFLINE_APPROVED;
            case KERNEL_DECLINED: return Decision.OFFLINE_DECLINED;
            default:              return Decision.NOT_PROCESSED;
        }
    }

    public static boolean sendsToHost(Decision d) {
        return d == Decision.GO_ONLINE;
    }

    /** The terminal's own code for the journal, the slip and the register; null when the host decides. */
    public static String responseCode(Decision d, short kernelResult) {
        switch (d) {
            case OFFLINE_APPROVED: return "CL_OFFLINE";
            case OFFLINE_DECLINED: return "CL_DECLINED";
            case NOT_PROCESSED:    return String.format(Locale.US, "CL_%04X", kernelResult & 0xFFFF);
            default:               return null;
        }
    }

    /** The decline reason the customer and support read; null when the host decides. */
    public static String reason(Decision d) {
        switch (d) {
            case OFFLINE_APPROVED: return "Tap not sent to bank - please insert card";
            case OFFLINE_DECLINED: return "Card declined the tap - please insert card";
            case NOT_PROCESSED:    return "Tap not processed - please insert card";
            default:               return null;
        }
    }
}
