package castech.emvtxn.pos;

import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** POS-19 (6.2.24): a final result the register did not get is sent again after the reconnect. */
public class PosResultOutboxTest {

    private static final long T0 = 1_793_646_000_000L;

    private MemoryStore store;
    private List<String> wire;
    private boolean linkUp;
    private PosResultOutbox.Sender sender;

    @Before
    public void setUp() {
        store = new MemoryStore();
        wire = new ArrayList<>();
        linkUp = true;
        sender = text -> { if (!linkUp) return false; wire.add(text); return true; };
    }

    private static PosEnvelope approval(String flowId) throws Exception {
        JSONObject r = new JSONObject();
        r.put(PosWire.RSP_STATUS, "approved");
        r.put(PosWire.RSP_REFERENCE_NUMBER, "663800000008");
        r.put(PosWire.RSP_TOTAL_CENTS, 1395);
        return PosEnvelope.response(flowId, r, null);
    }

    @Test
    public void nothingHeldSendsNothing() {
        PosResultOutbox box = new PosResultOutbox(store);
        assertFalse(box.redeliver(sender, T0));
        assertTrue(wire.isEmpty());
    }

    @Test
    public void heldResultIsSentAgainWithTheSameFlowAndResourceMarkedAsRedelivery() throws Exception {
        PosResultOutbox box = new PosResultOutbox(store);
        PosEnvelope env = approval("flow-A");
        box.hold(env, T0);
        assertTrue(box.redeliver(sender, T0 + 2_000));
        assertEquals(1, wire.size());
        JSONObject sent = new JSONObject(wire.get(0));
        assertEquals("response", sent.getString("type"));
        assertEquals("flow-A", sent.getString("flow_id"));
        assertTrue(sent.getBoolean("redelivery"));
        assertEquals(env.getTimestamp(), sent.getString("original_timestamp"));
        assertEquals("663800000008", sent.getJSONObject("resource").getString(PosWire.RSP_REFERENCE_NUMBER));
        assertEquals(1395, sent.getJSONObject("resource").getInt(PosWire.RSP_TOTAL_CENTS));
    }

    @Test
    public void ackClearsIt() throws Exception {
        PosResultOutbox box = new PosResultOutbox(store);
        box.hold(approval("flow-A"), T0);
        box.redeliver(sender, T0 + 1_000);
        assertFalse(box.onAck("flow-other"));
        assertTrue(box.onAck("flow-A"));
        assertNull(box.heldFlowId());
        assertNull(store.json);
        assertFalse(box.redeliver(sender, T0 + 60_000));
        assertEquals(1, wire.size());
    }

    @Test
    public void withoutAnAckItIsSentAtMostThreeTimesThenDropped() throws Exception {
        PosResultOutbox box = new PosResultOutbox(store);
        box.hold(approval("flow-A"), T0);
        for (int i = 1; i <= 5; i++) box.redeliver(sender, T0 + i * 1_000);
        assertEquals(PosResultOutbox.MAX_SENDS, wire.size());
        assertNull(box.heldFlowId());
    }

    @Test
    public void aSendThatDoesNotGoOutDoesNotCount() throws Exception {
        PosResultOutbox box = new PosResultOutbox(store);
        box.hold(approval("flow-A"), T0);
        linkUp = false;
        for (int i = 0; i < 5; i++) assertFalse(box.redeliver(sender, T0 + i));
        linkUp = true;
        assertTrue(box.redeliver(sender, T0 + 10));
        assertEquals("flow-A", box.heldFlowId());
    }

    @Test
    public void tooOldIsDroppedNotSent() throws Exception {
        PosResultOutbox box = new PosResultOutbox(store);
        box.hold(approval("flow-A"), T0);
        assertFalse(box.redeliver(sender, T0 + PosResultOutbox.MAX_AGE_MILLIS + 1));
        assertTrue(wire.isEmpty());
        assertNull(box.heldFlowId());
    }

    @Test
    public void newerResultReplacesTheOlderOne() throws Exception {
        PosResultOutbox box = new PosResultOutbox(store);
        box.hold(approval("flow-A"), T0);
        box.hold(approval("flow-B"), T0 + 5_000);
        box.redeliver(sender, T0 + 6_000);
        assertEquals(1, wire.size());
        assertEquals("flow-B", new JSONObject(wire.get(0)).getString("flow_id"));
    }

    @Test
    public void survivesARestart() throws Exception {
        new PosResultOutbox(store).hold(approval("flow-A"), T0);
        PosResultOutbox reborn = new PosResultOutbox(store);
        assertEquals("flow-A", reborn.heldFlowId());
        assertTrue(reborn.redeliver(sender, T0 + 30_000));
        assertEquals("flow-A", new JSONObject(wire.get(0)).getString("flow_id"));
    }

    @Test
    public void sendCountSurvivesARestart() throws Exception {
        PosResultOutbox box = new PosResultOutbox(store);
        box.hold(approval("flow-A"), T0);
        box.redeliver(sender, T0 + 1);
        box.redeliver(sender, T0 + 2);
        PosResultOutbox reborn = new PosResultOutbox(store);
        reborn.redeliver(sender, T0 + 3);
        reborn.redeliver(sender, T0 + 4);
        assertEquals(3, wire.size());
    }

    @Test
    public void aCorruptFileIsIgnored() {
        store.json = "{not json";
        PosResultOutbox box = new PosResultOutbox(store);
        assertNull(box.heldFlowId());
        assertFalse(box.redeliver(sender, T0));
    }

    @Test
    public void errorResponsesAreHeldToo() throws Exception {
        PosResultOutbox box = new PosResultOutbox(store);
        box.hold(PosEnvelope.response("flow-E", null, PosEnvelope.errorBlock("timeout", "host timeout")), T0);
        box.redeliver(sender, T0 + 1);
        JSONObject sent = new JSONObject(wire.get(0));
        assertEquals("timeout", sent.getJSONObject("error").getString("code"));
        assertNotNull(sent.optString("original_timestamp", null));
    }

    static final class MemoryStore implements PosResultOutbox.Store {
        String json;
        @Override public String load() { return json; }
        @Override public void save(String j) { json = j; }
    }
}
