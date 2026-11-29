package castech.emvtxn.pos;

import org.junit.Test;

import java.util.TimeZone;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** POS-18 (6.2.24): what the terminal itself saw of its proxy connection. */
public class PosLinkStatsTest {

    private static final TimeZone UTC = TimeZone.getTimeZone("UTC");
    private static final long T0 = 1_793_646_000_000L;   // 2026-11-02 19:00:00 UTC

    @Test
    public void everyOpenStartsANewEpoch() {
        PosLinkStats s = new PosLinkStats(UTC);
        assertEquals(0, s.epoch());
        s.onOpened(T0);
        assertEquals(1, s.epoch());
        s.onDropped(T0 + 60_040, "closed code=1006 reason=");
        s.onOpened(T0 + 70_000);
        assertEquals(2, s.epoch());
    }

    @Test
    public void aDropRecordsTimeReasonAndHowLongTheConnectionLived() {
        PosLinkStats s = new PosLinkStats(UTC);
        s.onOpened(T0);
        s.onDropped(T0 + 120_080, "failure: Connection reset");
        PosLinkStats.Snapshot snap = s.snapshot(T0 + 130_000);
        assertEquals(1, snap.dropsTotal);
        assertEquals(1, snap.dropsToday);
        assertEquals(T0 + 120_080, snap.lastDropAtMs);
        assertEquals("failure: Connection reset", snap.lastDropReason);
        assertEquals(120_080, snap.lastLifetimeMs);
        assertFalse(snap.connected);
    }

    @Test
    public void aFailedConnectAttemptIsNotADrop() {
        // onFailure before onOpen (upgrade refused, DNS, timeout): the link never came up
        PosLinkStats s = new PosLinkStats(UTC);
        s.onDropped(T0, "failure: timeout");
        assertEquals(0, s.snapshot(T0).dropsTotal);
        s.onOpened(T0 + 1_000);
        s.onDropped(T0 + 5_000, "closed code=1000 reason=");
        s.onDropped(T0 + 6_000, "failure: again");   // second report for the same connection
        assertEquals(1, s.snapshot(T0 + 7_000).dropsTotal);
    }

    @Test
    public void todaysCountRestartsAtLocalMidnight() {
        PosLinkStats s = new PosLinkStats(UTC);
        long lateYesterday = T0 - 19 * 3_600_000L - 60_000;   // 2026-11-01 23:59 UTC
        s.onOpened(lateYesterday - 1_000);
        s.onDropped(lateYesterday, "x");
        s.onOpened(T0);
        s.onDropped(T0 + 1_000, "y");
        PosLinkStats.Snapshot snap = s.snapshot(T0 + 2_000);
        assertEquals(2, snap.dropsTotal);
        assertEquals(1, snap.dropsToday);
    }

    @Test
    public void summaryReadsPlainlyForTheAdminCard() {
        PosLinkStats s = new PosLinkStats(UTC);
        assertEquals("Drops: none since start", s.snapshot(T0).summary(UTC));
        s.onOpened(T0);
        s.onDropped(T0 + 60_040, "closed code=1006 reason=");
        s.onOpened(T0 + 70_000);
        String line = s.snapshot(T0 + 80_000).summary(UTC);
        assertEquals("Drops: 1 today, 1 since start · last 11/02 19:01:00 after 60 s (closed code=1006 reason=)", line);
    }

    @Test
    public void millisSinceLastDrop() {
        PosLinkStats s = new PosLinkStats(UTC);
        assertEquals(Long.MAX_VALUE, s.millisSinceLastDrop(T0));
        s.onOpened(T0);
        s.onDropped(T0 + 20_000, "x");
        s.onOpened(T0 + 21_600);
        assertEquals(5_300, s.millisSinceLastDrop(T0 + 25_300));
    }

    @Test
    public void closeCodesFromTheProxyAreExplained() {
        assertEquals("closed code=1005 (proxy: a newer connection replaced this one)", PosLinkStats.closedReason(1005, ""));
        assertEquals("closed code=1000 reason=bye", PosLinkStats.closedReason(1000, "bye"));
        assertEquals("closed code=1001", PosLinkStats.closedReason(1001, null));
        assertEquals("no close frame (proxy silence timeout, proxy restart or network path): Connection reset",
                PosLinkStats.failureReason("Connection reset"));
    }

    @Test
    public void connectedSinceIsKnownWhileUp() {
        PosLinkStats s = new PosLinkStats(UTC);
        s.onOpened(T0);
        PosLinkStats.Snapshot snap = s.snapshot(T0 + 5_000);
        assertTrue(snap.connected);
        assertEquals(T0, snap.connectedSinceMs);
        assertNull(snap.lastDropReason);
    }
}
