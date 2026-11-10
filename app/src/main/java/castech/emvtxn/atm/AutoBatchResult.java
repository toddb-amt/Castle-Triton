package castech.emvtxn.atm;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * BATCH-01 (6.2.27): what the last automatic close did, for the Admin card. Stored as one line in
 * the {@code auto_batch} preferences. Pure Java, pinned by AutoBatchResultTest.
 */
public final class AutoBatchResult {

    public enum Kind { CLOSED, CLOSED_HOST_NOT_RESET, SKIPPED_EMPTY }

    /** The scheduled close it dealt with, yyyymmdd. */
    public final int closeDay;
    /** The batch it closed; 0 when skipped. */
    public final int batchId;
    public final Kind kind;
    /** The close report came out of the printer. */
    public final boolean printed;
    public final long atMillis;

    public AutoBatchResult(int closeDay, int batchId, Kind kind, boolean printed, long atMillis) {
        this.closeDay = closeDay;
        this.batchId = batchId;
        this.kind = kind;
        this.printed = printed;
        this.atMillis = atMillis;
    }

    /** e.g. "11/10 23:30 closed batch 012, printed". */
    public String describe() {
        String when = new SimpleDateFormat("MM/dd HH:mm", Locale.US).format(new Date(atMillis));
        if (kind == Kind.SKIPPED_EMPTY) return when + " skipped, batch empty";
        return when + " closed batch " + String.format(Locale.US, "%03d", batchId)
                + (kind == Kind.CLOSED_HOST_NOT_RESET ? ", host totals not reset" : "")
                + (printed ? ", printed" : ", print failed");
    }

    public String toPref() {
        return closeDay + "|" + batchId + "|" + kind.name() + "|" + (printed ? 1 : 0) + "|" + atMillis;
    }

    /** Null for a blank or unreadable value. */
    public static AutoBatchResult fromPref(String s) {
        if (s == null) return null;
        String[] p = s.split("\\|", -1);
        if (p.length != 5) return null;
        try {
            return new AutoBatchResult(Integer.parseInt(p[0]), Integer.parseInt(p[1]), Kind.valueOf(p[2]),
                    "1".equals(p[3]), Long.parseLong(p[4]));
        } catch (RuntimeException bad) {
            return null;
        }
    }
}
