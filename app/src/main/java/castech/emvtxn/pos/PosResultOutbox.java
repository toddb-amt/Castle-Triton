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
 */
public final class PosResultOutbox {

    private static final String TAG = "PosResultOutbox";

    /** Longer than any register's wait plus the proxy's grace; after this nobody is matching it. */
    static final long MAX_AGE_MILLIS = 10 * 60_000L;
    static final int MAX_SENDS = 3;

    private static final String K_ENVELOPE = "envelope";
    private static final String K_HELD_AT = "held_at";
    private static final String K_SENDS = "sends";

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

    public PosResultOutbox(Store store) {
        this.store = store;
        restore();
    }

    public synchronized void hold(PosEnvelope env, long nowMs) {
        if (held != null && !held.getFlowId().equals(env.getFlowId())) {
            Log.w(TAG, "replacing undelivered result flow=" + held.getFlowId() + " with flow=" + env.getFlowId());
        }
        held = env;
        heldAtMs = nowMs;
        sends = 0;
        persist();
        Log.w(TAG, "holding undelivered result flow=" + env.getFlowId() + " for redelivery after the reconnect");
    }

    /**
     * Called when the link is up again. Returns true when the held result went out.
     */
    public synchronized boolean redeliver(Sender sender, long nowMs) {
        if (held == null) return false;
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

    public synchronized String heldFlowId() {
        return held == null ? null : held.getFlowId();
    }

    private void drop() {
        held = null;
        heldAtMs = 0;
        sends = 0;
        try { store.save(null); } catch (Exception e) { Log.w(TAG, "clear failed: " + e.getMessage()); }
    }

    private void persist() {
        try {
            JSONObject o = new JSONObject();
            o.put(K_ENVELOPE, PosEnvelopeCodec.encode(held));
            o.put(K_HELD_AT, heldAtMs);
            o.put(K_SENDS, sends);
            store.save(o.toString());
        } catch (Exception e) {
            // Memory still holds it; only a restart before the reconnect would lose it.
            Log.w(TAG, "persist failed: " + e.getMessage());
        }
    }

    private void restore() {
        String json;
        try { json = store.load(); } catch (Exception e) { json = null; }
        if (json == null || json.isEmpty()) return;
        try {
            JSONObject o = new JSONObject(json);
            held = PosEnvelopeCodec.decode(o.getString(K_ENVELOPE));
            heldAtMs = o.getLong(K_HELD_AT);
            sends = o.optInt(K_SENDS, 0);
            Log.w(TAG, "restored undelivered result flow=" + held.getFlowId() + " from the last run");
        } catch (JSONException | PosEnvelopeCodec.PosEnvelopeException e) {
            Log.w(TAG, "ignoring unreadable outbox file: " + e.getMessage());
            held = null;
            try { store.save(null); } catch (Exception ignored) {}
        }
    }
}
