package castech.emvtxn.pos;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

/**
 * POS-18 (6.2.24): what the terminal itself saw of its proxy connection, so a unit whose link keeps
 * dropping shows it on the Admin card without anyone pulling proxy logs (the 2026-11-02 unit dropped
 * about 1000 times a day and nothing on the terminal said so).
 *
 * <p>Every successful open starts a new connection epoch. {@link PosTransactionExecutor} compares the
 * epoch a request arrived on with the epoch its reply goes out on: a different one means the reply
 * crossed a reconnect and the register may already have been told the terminal disconnected.
 *
 * <p>A drop is counted once per connection that was open; a connect attempt that never opened is not a
 * drop. In memory only: the counts restart with the app, which the Admin line says ("since start").
 * Pure Java, thread-safe, pinned by PosLinkStatsTest.
 */
public final class PosLinkStats {

    private static final PosLinkStats INSTANCE = new PosLinkStats(TimeZone.getDefault());

    /** The app-wide instance the connection client feeds and the Admin card reads. */
    public static PosLinkStats get() { return INSTANCE; }

    private final TimeZone zone;
    private int epoch;
    private boolean connected;
    private long connectedSinceMs;
    private int dropsTotal;
    private int dropsToday;
    private int todayKey = -1;
    private long lastDropAtMs;
    private String lastDropReason;
    private long lastLifetimeMs;

    PosLinkStats(TimeZone zone) {
        this.zone = zone;
    }

    public synchronized void onOpened(long nowMs) {
        epoch++;
        connected = true;
        connectedSinceMs = nowMs;
    }

    public synchronized void onDropped(long nowMs, String reason) {
        if (!connected) return;   // never opened, or this connection's drop was already counted
        connected = false;
        dropsTotal++;
        int key = dayKey(nowMs, zone);
        if (key != todayKey) { todayKey = key; dropsToday = 0; }
        dropsToday++;
        lastDropAtMs = nowMs;
        lastDropReason = reason;
        lastLifetimeMs = nowMs - connectedSinceMs;
    }

    /** How long ago the last drop was; {@link Long#MAX_VALUE} when there has been none. */
    public synchronized long millisSinceLastDrop(long nowMs) {
        return dropsTotal == 0 ? Long.MAX_VALUE : nowMs - lastDropAtMs;
    }

    /**
     * A close frame, in words. The proxy (2026-11) sends a close frame without a status code (OkHttp
     * reports 1005) only when a newer connection for the same terminal replaced this one; it never
     * sends 4xxx codes or reasons.
     */
    public static String closedReason(int code, String reason) {
        String r = "closed code=" + code;
        if (code == 1005) return r + " (proxy: a newer connection replaced this one)";
        return reason == null || reason.isEmpty() ? r : r + " reason=" + reason;
    }

    /**
     * No close frame at all (OkHttp onFailure, 1006): the proxy's silence terminator (more than 75 s
     * without a frame from the terminal), a proxy restart, or something on the network path.
     */
    public static String failureReason(String message) {
        return "no close frame (proxy silence timeout, proxy restart or network path)"
                + (message == null || message.isEmpty() ? "" : ": " + message);
    }

    /** The current connection epoch: 0 before the first open, +1 on every open. */
    public synchronized int epoch() { return epoch; }

    public synchronized Snapshot snapshot(long nowMs) {
        int today = dayKey(nowMs, zone) == todayKey ? dropsToday : 0;
        return new Snapshot(connected, connectedSinceMs, dropsTotal, today, lastDropAtMs, lastDropReason, lastLifetimeMs);
    }

    private static int dayKey(long ms, TimeZone zone) {
        Calendar c = Calendar.getInstance(zone, Locale.US);
        c.setTimeInMillis(ms);
        return c.get(Calendar.YEAR) * 1000 + c.get(Calendar.DAY_OF_YEAR);
    }

    public static final class Snapshot {
        public final boolean connected;
        public final long connectedSinceMs;
        public final int dropsTotal;
        public final int dropsToday;
        public final long lastDropAtMs;
        public final String lastDropReason;
        public final long lastLifetimeMs;

        Snapshot(boolean connected, long connectedSinceMs, int dropsTotal, int dropsToday,
                 long lastDropAtMs, String lastDropReason, long lastLifetimeMs) {
            this.connected = connected;
            this.connectedSinceMs = connectedSinceMs;
            this.dropsTotal = dropsTotal;
            this.dropsToday = dropsToday;
            this.lastDropAtMs = lastDropAtMs;
            this.lastDropReason = lastDropReason;
            this.lastLifetimeMs = lastLifetimeMs;
        }

        /** One line for the Admin POS card. */
        public String summary(TimeZone zone) {
            if (dropsTotal == 0) return "Drops: none since start";
            SimpleDateFormat f = new SimpleDateFormat("MM/dd HH:mm:ss", Locale.US);
            f.setTimeZone(zone);
            return "Drops: " + dropsToday + " today, " + dropsTotal + " since start · last "
                    + f.format(new Date(lastDropAtMs)) + " after " + (lastLifetimeMs / 1000) + " s"
                    + (lastDropReason == null || lastDropReason.isEmpty() ? "" : " (" + lastDropReason + ")");
        }
    }
}
