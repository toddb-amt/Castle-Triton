package castech.emvtxn.atm;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import castech.emvtxn.AutoBatchTime;

import org.junit.Test;

import java.util.Calendar;
import java.util.TimeZone;

/** BATCH-01 (6.2.27): which scheduled close is due, named by the date it falls on. */
public class AutoBatchPolicyTest {

    private static final TimeZone NY = TimeZone.getTimeZone("America/New_York");
    private static final AutoBatchTime T2330 = AutoBatchTime.parse("23:30");

    private static long ny(int y, int m, int d, int h, int min) {
        Calendar c = Calendar.getInstance(NY);
        c.clear();
        c.set(y, m - 1, d, h, min, 0);
        return c.getTimeInMillis();
    }

    @Test
    public void offIsNeverDue() {
        assertEquals(0, AutoBatchPolicy.dueCloseDay(ny(2026, 11, 10, 23, 45), NY, AutoBatchTime.OFF, 0));
    }

    @Test
    public void gmtZoneIsNeverDue() {
        for (String id : new String[] { "GMT", "UTC", "Etc/UTC" }) {
            TimeZone z = TimeZone.getTimeZone(id);
            assertFalse(id, AutoBatchPolicy.zoneReady(z));
            assertEquals(id, 0, AutoBatchPolicy.dueCloseDay(ny(2026, 11, 10, 23, 45), z, T2330, 0));
        }
    }

    @Test
    public void zoneReadyTrueForNewYork() {
        assertTrue(AutoBatchPolicy.zoneReady(NY));
    }

    @Test
    public void beforeTimeWithNothingDealtReturnsYesterday() {
        assertEquals(20261109, AutoBatchPolicy.dueCloseDay(ny(2026, 11, 10, 10, 0), NY, T2330, 0));
    }

    @Test
    public void atTimeIsDue() {
        assertEquals(20261110, AutoBatchPolicy.dueCloseDay(ny(2026, 11, 10, 23, 30), NY, T2330, 20261109));
    }

    @Test
    public void alreadyDealtTodayIsNotDue() {
        assertEquals(0, AutoBatchPolicy.dueCloseDay(ny(2026, 11, 10, 23, 45), NY, T2330, 20261110));
    }

    @Test
    public void slipPastMidnightStillYesterday() {
        assertEquals(20261110, AutoBatchPolicy.dueCloseDay(ny(2026, 11, 11, 0, 10), NY, T2330, 20261109));
    }

    @Test
    public void tonightStillDueAfterLateClose() {
        assertEquals(20261111, AutoBatchPolicy.dueCloseDay(ny(2026, 11, 11, 23, 31), NY, T2330, 20261110));
    }

    @Test
    public void afterMidnightTime() {
        AutoBatchTime t = AutoBatchTime.parse("00:15");
        assertEquals(20261111, AutoBatchPolicy.dueCloseDay(ny(2026, 11, 11, 0, 16), NY, t, 20261110));
        assertEquals(0, AutoBatchPolicy.dueCloseDay(ny(2026, 11, 11, 0, 14), NY, t, 20261110));
    }

    @Test
    public void offThreeDaysClosesOnceAsLatest() {
        assertEquals(20261112, AutoBatchPolicy.dueCloseDay(ny(2026, 11, 13, 12, 0), NY, T2330, 20261109));
    }

    @Test
    public void springForwardMissingTimeFiresOnce() {
        AutoBatchTime t = AutoBatchTime.parse("02:30");
        assertEquals(20270314, AutoBatchPolicy.dueCloseDay(ny(2027, 3, 14, 3, 31), NY, t, 20270313));
        assertEquals(0, AutoBatchPolicy.dueCloseDay(ny(2027, 3, 14, 4, 0), NY, t, 20270314));
    }

    @Test
    public void fallBackRepeatedTimeFiresOnce() {
        AutoBatchTime t = AutoBatchTime.parse("01:30");
        // First 01:30 EDT on 2026-11-01 is 05:30 UTC; the repeat (EST) is 06:30 UTC. 06:45 UTC = second 01:45.
        Calendar u = Calendar.getInstance(TimeZone.getTimeZone("UTC"));
        u.clear();
        u.set(2026, Calendar.NOVEMBER, 1, 6, 45, 0);
        long secondOneFortyFive = u.getTimeInMillis();
        assertEquals(0, AutoBatchPolicy.dueCloseDay(secondOneFortyFive, NY, t, 20261101));
    }

    @Test
    public void mayTryNowRules() {
        long now = 1_000_000_000L;
        assertTrue(AutoBatchPolicy.mayTryNow(now, 0, 0));
        assertFalse(AutoBatchPolicy.mayTryNow(now, 1, now - 4 * 60_000L));
        assertTrue(AutoBatchPolicy.mayTryNow(now, 1, now - 5 * 60_000L));
        assertFalse(AutoBatchPolicy.mayTryNow(now, 3, now - 60 * 60_000L));
    }

    // Review I1: turning the close on (or changing its time or zone) must not fire at once mid-day.

    @Test
    public void armingMidDayWaitsForTonight() {
        int armed = AutoBatchPolicy.armDay(ny(2026, 11, 10, 14, 0), NY, T2330);
        assertEquals(0, AutoBatchPolicy.dueCloseDay(ny(2026, 11, 10, 14, 0), NY, T2330, armed));
        assertEquals(20261110, AutoBatchPolicy.dueCloseDay(ny(2026, 11, 10, 23, 30), NY, T2330, armed));
    }

    @Test
    public void armingAfterTodaysTimeWaitsForTomorrow() {
        int armed = AutoBatchPolicy.armDay(ny(2026, 11, 10, 23, 45), NY, T2330);
        assertEquals(0, AutoBatchPolicy.dueCloseDay(ny(2026, 11, 10, 23, 50), NY, T2330, armed));
        assertEquals(20261111, AutoBatchPolicy.dueCloseDay(ny(2026, 11, 11, 23, 30), NY, T2330, armed));
    }

    @Test
    public void armKeyChangesWithTimeOrZone() {
        String k = AutoBatchPolicy.armKey(T2330, NY);
        assertEquals(k, AutoBatchPolicy.armKey(AutoBatchTime.parse("23:30"), TimeZone.getTimeZone("America/New_York")));
        assertFalse(k.equals(AutoBatchPolicy.armKey(AutoBatchTime.parse("01:00"), NY)));
        assertFalse(k.equals(AutoBatchPolicy.armKey(T2330, TimeZone.getTimeZone("America/Chicago"))));
    }
}
