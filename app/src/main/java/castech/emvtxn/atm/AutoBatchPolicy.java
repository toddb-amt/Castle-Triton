package castech.emvtxn.atm;

import castech.emvtxn.AutoBatchTime;

import java.util.Arrays;
import java.util.Calendar;
import java.util.HashSet;
import java.util.Set;
import java.util.TimeZone;

/**
 * BATCH-01 (6.2.27): when the automatic batch close is due. Each set time is one scheduled close,
 * named by the local date it falls on ({@code yyyymmdd}); the terminal remembers the last one it
 * dealt with (closed or skipped). A close that slips past midnight still counts for the day it
 * was scheduled, and a terminal that missed several closes runs only the latest one, since all
 * those rows sit in the one open batch. Pure Java (no java.time: minSdk 24), pinned by
 * AutoBatchPolicyTest.
 */
public final class AutoBatchPolicy {

    /** Gap between host tries for one scheduled close. */
    public static final long RETRY_GAP_MS = 5 * 60_000L;
    /** Host tries for one scheduled close before closing locally with host totals not reset. */
    public static final int MAX_TRIES = 3;

    private static final Set<String> UTC_IDS = new HashSet<>(Arrays.asList(
            "GMT", "UTC", "Etc/UTC", "Etc/GMT", "Etc/Universal", "Universal", "Zulu", "Etc/Zulu",
            "Etc/GMT+0", "Etc/GMT-0", "Etc/GMT0", "GMT0", "Greenwich"));

    private AutoBatchPolicy() {}

    /**
     * False while the terminal is still on GMT/UTC: terminals ship on GMT, and 23:30 GMT is mid
     * trading in the US. A pushed {@code time_zone} is kept by the system across restarts.
     */
    public static boolean zoneReady(TimeZone zone) {
        return zone != null && !UTC_IDS.contains(zone.getID());
    }

    /**
     * The date ({@code yyyymmdd}) of the most recent scheduled close at or before {@code nowMillis}
     * in {@code zone}, if it is later than {@code lastDealtDay}; otherwise 0. Always 0 when the time
     * is off or the zone is not ready.
     */
    public static int dueCloseDay(long nowMillis, TimeZone zone, AutoBatchTime time, int lastDealtDay) {
        if (time == null || !time.isOn() || !zoneReady(zone)) return 0;
        Calendar c = Calendar.getInstance(zone);
        c.setLenient(true);
        c.setTimeInMillis(nowMillis);
        setWallTime(c, time);
        if (c.getTimeInMillis() > nowMillis) {
            c.add(Calendar.DAY_OF_MONTH, -1);
            setWallTime(c, time);
        }
        // Lenient: a wall time skipped by a spring-forward lands an hour later, same date; a
        // repeated one resolves to its first occurrence. Either way, one close per date.
        int day = c.get(Calendar.YEAR) * 10000 + (c.get(Calendar.MONTH) + 1) * 100 + c.get(Calendar.DAY_OF_MONTH);
        return day > lastDealtDay ? day : 0;
    }

    /**
     * Review I1: when the close is turned on, or its time or zone changes, the most recent scheduled
     * time that has already passed counts as dealt with, so arming at 14:00 for 23:30 waits for
     * tonight instead of closing at once. Store it with {@link #armKey}.
     */
    public static int armDay(long nowMillis, TimeZone zone, AutoBatchTime time) {
        return dueCloseDay(nowMillis, zone, time, 0);
    }

    /** What the arming was done for; a different value means arm again. */
    public static String armKey(AutoBatchTime time, TimeZone zone) {
        return time.toParam() + "|" + (zone == null ? "" : zone.getID());
    }

    /** First try at once; later tries {@link #RETRY_GAP_MS} apart, at most {@link #MAX_TRIES} in all. */
    public static boolean mayTryNow(long nowMillis, int triesSoFar, long lastTryMillis) {
        if (triesSoFar == 0) return true;
        return triesSoFar < MAX_TRIES && nowMillis - lastTryMillis >= RETRY_GAP_MS;
    }

    private static void setWallTime(Calendar c, AutoBatchTime time) {
        c.set(Calendar.HOUR_OF_DAY, time.hour());
        c.set(Calendar.MINUTE, time.minute());
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
    }
}
