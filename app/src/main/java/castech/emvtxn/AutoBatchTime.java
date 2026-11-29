package castech.emvtxn;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * BATCH-01 (6.2.27): when the terminal closes its batch by itself, from the CasHUB key
 * {@code auto_batch_time}: a 24-hour {@code HH:mm} in terminal local time (the {@code time_zone}
 * zone), or {@code off}. Absent means off. Clearing the key in CasHUB does not change a terminal
 * (applied values persist), so turning it off takes the explicit value {@code off}. Pure Java,
 * pinned by AutoBatchTimeTest.
 */
public final class AutoBatchTime {

    public static final String KEY = "auto_batch_time";

    public static final AutoBatchTime OFF = new AutoBatchTime(-1, -1);

    private static final Pattern HH_MM = Pattern.compile("(\\d{1,2}):(\\d{2})");

    private final int hour;
    private final int minute;

    private AutoBatchTime(int hour, int minute) {
        this.hour = hour;
        this.minute = minute;
    }

    /** HH:mm (00:00 to 23:59, one-digit hour allowed) or off, any case, trimmed; anything else throws with a reason. */
    public static AutoBatchTime parse(String raw) {
        String t = raw == null ? "" : raw.trim();
        if (t.toLowerCase(Locale.US).equals("off")) return OFF;
        Matcher m = HH_MM.matcher(t);
        if (m.matches()) {
            int h = Integer.parseInt(m.group(1));
            int min = Integer.parseInt(m.group(2));
            if (h <= 23 && min <= 59) return new AutoBatchTime(h, min);
        }
        throw new IllegalArgumentException(KEY + ": \"" + t + "\" is not a 24-hour HH:mm time or off");
    }

    public boolean isOn() { return hour >= 0; }

    /** 0 to 23; meaningful only when {@link #isOn()}. */
    public int hour() { return hour; }

    /** 0 to 59; meaningful only when {@link #isOn()}. */
    public int minute() { return minute; }

    /** The value as CasHUB carries it: "off" or "HH:mm". */
    public String toParam() {
        return isOn() ? String.format(Locale.US, "%02d:%02d", hour, minute) : "off";
    }

    /** For the Admin card and the apply log. */
    public String describe() { return toParam(); }

    @Override
    public boolean equals(Object o) {
        if (!(o instanceof AutoBatchTime)) return false;
        AutoBatchTime other = (AutoBatchTime) o;
        return hour == other.hour && minute == other.minute;
    }

    @Override
    public int hashCode() { return hour * 60 + minute; }

    @Override
    public String toString() { return toParam(); }
}
