package castech.emvtxn.pos;

import android.util.Log;

import org.json.JSONException;
import org.json.JSONObject;

/**
 * POS-19 (6.2.24): a final sale or balance-inquiry response the terminal could not hand to the
 * proxy (link down at the moment the result was ready) is kept here and sent again after the next
 * reconnect, with the same flow_id and resource and {@code "redelivery": true} (see
 * {@link PosEnvelope#asRedelivery}). The proxy's reconnect grace matches it to the register's sale.
 *
 * <p>Newest result only (one transaction at a time; a newer result replaces an older one). Kept in a
 * file, so an app restart between the result and the reconnect does not lose it. Cleared by the
 * proxy's {@code event_ack} for that flow_id; without one it is sent at most {@link #MAX_SENDS}
 * times, one per reconnect, and dropped after {@link #MAX_AGE_MILLIS}. A send that did not go out
 * does not count. Pure Java apart from logging; PosResultOutboxTest.
 *
 * <p>POS-20 (6.2.25): a result that DID go out is kept too, as a watch, for {@link #WATCH_MILLIS}.
 * The socket's send() only queues; a socket cut silently (no close frame, as one store's network does
 * every 2 minutes) takes the result with it and the cut shows only later. A drop inside the window
 * turns the watch into a held result, sent again after the reconnect. The proxy ignores a duplicate
 * for a finalized flow and records a late one, so a re-send that was not needed is harmless.
 */
public final class PosResultOutbox {

    private static final String TAG = "PosResultOutbox";

    /** Longer than any register's wait plus the proxy's grace; after this nobody is matching it. */
    static final long MAX_AGE_MILLIS = 10 * 60_000L;
    static final int MAX_SENDS = 3;
    /** A silent cut shows at the terminal's next write: a heartbeat at most 30 s later, so twice that. */
    static final long WATCH_MILLIS = 60_000L;

    private static final String K_ENVELOPE = "envelope";
    private static final String K_HELD_AT = "held_at";
    private static final String K_SENDS = "sends";
    private static final String K_WATCH = "watch";

    /** Where the held result lives between app runs. {@code save(null)} removes it. */
    public interface Store {
        String load();
        void save(String json);
    }

    /** Sends one encoded envelope; false when the link is not up. */
    public interface Sender {
        boolean send(String encodedEnvelope);
    }

    private final Store store;
    private PosEnvelope held;
    private long heldAtMs;
    private int sends;
    /** True while the result went out and is only watched; false once it is due for redelivery. */
    private boolean watching;

    public PosResultOutbox(Store store) {
        this(store, System.currentTimeMillis());
    }

    PosResultOutbox(Store store, long nowMs) {
        this.store = store;
        restore(nowMs);
    }

    public synchronized void hold(PosEnvelope env, long nowMs) {
        if (held != null && !held.getFlowId().equals(env.getFlowId())) {
            Log.w(TAG, "replacing undelivered result flow=" + held.getFlowId() + " with flow=" + env.getFlowId());
        }
        held = env;
        heldAtMs = nowMs;
        sends = 0;
        watching = false;
        persist();
        Log.w(TAG, "holding undelivered result flow=" + env.getFlowId() + " for redelivery after the reconnect");
    }

    /** A result that went out: kept for {@link #WATCH_MILLIS} in case its socket was already dead. */
    public synchronized void watch(PosEnvelope env, long nowMs) {
        held = env;
        heldAtMs = nowMs;
        sends = 0;
        watching = true;
        persist();
    }

    /**
     * The link dropped. Returns true when a watched result became due for redelivery (the drop came
     * inside its window); a watch past its window is forgotten.
     */
    public synchronized boolean onDropped(long nowMs) {
        if (held == null || !watching) return false;
        if (nowMs - heldAtMs > WATCH_MILLIS) {
            drop();
            return false;
        }
        watching = false;
        persist();
        Log.w(TAG, "link dropped " + ((nowMs - heldAtMs) / 1000) + " s after result flow=" + held.getFlowId()
                + " went out - sending it again after the reconnect");
        return true;
    }

    /**
     * Called when the link is up again. Returns true when the held result went out.
     */
    public synchronized boolean redeliver(Sender sender, long nowMs) {
        if (held == null) return false;
        if (watching) {
            if (nowMs - heldAtMs > WATCH_MILLIS) drop();
            return false;
        }
        if (nowMs - heldAtMs > MAX_AGE_MILLIS) {
            Log.w(TAG, "undelivered result flow=" + held.getFlowId() + " is older than "
                    + (MAX_AGE_MILLIS / 60_000) + " min - dropped without redelivery");
            drop();
            return false;
        }
        boolean sent;
        try {
            sent = sender.send(PosEnvelopeCodec.encode(held.asRedelivery()));
        } catch (Exception e) {
            Log.w(TAG, "redelivery send failed: " + e.getMessage());
            sent = false;
        }
        if (!sent) return false;
        sends++;
        Log.d(TAG, "redelivered result flow=" + held.getFlowId() + " (send " + sends + " of " + MAX_SENDS + ")");
        if (sends >= MAX_SENDS) {
            Log.w(TAG, "no ack for flow=" + held.getFlowId() + " after " + sends + " sends - dropped");
            drop();
        } else {
            persist();
        }
        return true;
    }

    /** The proxy's event_ack. Returns true when it was for the held result. */
    public synchronized boolean onAck(String flowId) {
        if (held == null || flowId == null || !flowId.equals(held.getFlowId())) return false;
        Log.d(TAG, "proxy acknowledged redelivered result flow=" + flowId);
        drop();
        return true;
    }

    /** Redeliveries of the held result that went out so far (0 before the first). */
    public synchronized int heldSends() {
        return held == null ? 0 : sends;
    }

    public synchronized String heldFlowId() {
        return held == null ? null : held.getFlowId();
    }

    private void drop() {
        held = null;
        heldAtMs = 0;
        sends = 0;
        watching = false;
        try { store.save(null); } catch (Exception e) { Log.w(TAG, "clear failed: " + e.getMessage()); }
    }

    private void persist() {
        try {
            JSONObject o = new JSONObject();
            o.put(K_ENVELOPE, PosEnvelopeCodec.encode(held));
            o.put(K_HELD_AT, heldAtMs);
            o.put(K_SENDS, sends);
            if (watching) o.put(K_WATCH, true);
            store.save(o.toString());
        } catch (Exception e) {
            // Memory still holds it; only a restart before the reconnect would lose it.
            Log.w(TAG, "persist failed: " + e.getMessage());
        }
    }

    private void restore(long nowMs) {
        String json;
        try { json = store.load(); } catch (Exception e) { json = null; }
        if (json == null || json.isEmpty()) return;
        try {
            JSONObject o = new JSONObject(json);
            held = PosEnvelopeCodec.decode(o.getString(K_ENVELOPE));
            heldAtMs = o.getLong(K_HELD_AT);
            sends = o.optInt(K_SENDS, 0);
            if (o.optBoolean(K_WATCH, false)) {
                // the restart closed the socket it went out on: treat it as a drop now
                if (nowMs - heldAtMs > WATCH_MILLIS) {
                    held = null;
                    try { store.save(null); } catch (Exception ignored) {}
                    return;
                }
                persist();
            }
            Log.w(TAG, "restored undelivered result flow=" + held.getFlowId() + " from the last run");
        } catch (JSONException | PosEnvelopeCodec.PosEnvelopeException e) {
            Log.w(TAG, "ignoring unreadable outbox file: " + e.getMessage());
            held = null;
            try { store.save(null); } catch (Exception ignored) {}
        }
    }
}
