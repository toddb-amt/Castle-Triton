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

    // ---- POS-20 (6.2.25): a result that went out is watched for 60 s; a drop in that window re-sends it ----

    @Test
    public void watchedResultIsNotSentAgainWithoutADrop() {
        PosResultOutbox box = new PosResultOutbox(store, T0);
        box.watch(approvalUnchecked("flow-W"), T0);
        assertFalse(box.redeliver(sender, T0 + 5_000));
        assertTrue(wire.isEmpty());
    }

    @Test
    public void dropInsideTheWatchWindowSendsItAgainOnTheReconnect() throws Exception {
        // the 2026-11-03 store shape: the socket was cut silently, the approval went into it, the cut showed later
        PosResultOutbox box = new PosResultOutbox(store, T0);
        box.watch(approval("flow-W"), T0);
        assertTrue(box.onDropped(T0 + 30_000));
        assertTrue(box.redeliver(sender, T0 + 32_000));
        JSONObject sent = new JSONObject(wire.get(0));
        assertEquals("flow-W", sent.getString("flow_id"));
        assertTrue(sent.getBoolean("redelivery"));
    }

    @Test
    public void dropAtTheEdgeOfTheWindowStillCounts() {
        PosResultOutbox box = new PosResultOutbox(store, T0);
        box.watch(approvalUnchecked("flow-W"), T0);
        assertTrue(box.onDropped(T0 + PosResultOutbox.WATCH_MILLIS));
    }

    @Test
    public void dropAfterTheWatchWindowForgetsIt() {
        PosResultOutbox box = new PosResultOutbox(store, T0);
        box.watch(approvalUnchecked("flow-W"), T0);
        assertFalse(box.onDropped(T0 + PosResultOutbox.WATCH_MILLIS + 1));
        assertFalse(box.redeliver(sender, T0 + 70_000));
        assertNull(box.heldFlowId());
        assertNull(store.json);
    }

    @Test
    public void aSecondDropDoesNotRestartAnything() {
        PosResultOutbox box = new PosResultOutbox(store, T0);
        box.watch(approvalUnchecked("flow-W"), T0);
        assertTrue(box.onDropped(T0 + 10_000));
        assertFalse(box.onDropped(T0 + 20_000));   // already due; it goes out on the next reconnect
        assertEquals("flow-W", box.heldFlowId());
    }

    @Test
    public void heldResultIsNotTurnedIntoAWatchByADrop() {
        PosResultOutbox box = new PosResultOutbox(store, T0);
        box.hold(approvalUnchecked("flow-H"), T0);
        assertFalse(box.onDropped(T0 + 1_000));
        assertTrue(box.redeliver(sender, T0 + 2_000));
    }

    @Test
    public void watchedResultSurvivesARestartInsideTheWindowAndIsSentAgain() {
        new PosResultOutbox(store, T0).watch(approvalUnchecked("flow-W"), T0);
        PosResultOutbox after = new PosResultOutbox(store, T0 + 20_000);   // the restart closed its socket
        assertTrue(after.redeliver(sender, T0 + 22_000));
    }

    @Test
    public void watchedResultFoundAfterTheWindowAtRestartIsForgotten() {
        new PosResultOutbox(store, T0).watch(approvalUnchecked("flow-W"), T0);
        PosResultOutbox after = new PosResultOutbox(store, T0 + PosResultOutbox.WATCH_MILLIS + 1);
        assertNull(after.heldFlowId());
        assertFalse(after.redeliver(sender, T0 + 70_000));
    }

    @Test
    public void newerResultReplacesAWatchedOne() {
        PosResultOutbox box = new PosResultOutbox(store, T0);
        box.watch(approvalUnchecked("flow-1"), T0);
        box.watch(approvalUnchecked("flow-2"), T0 + 5_000);
        assertTrue(box.onDropped(T0 + 6_000));
        assertEquals("flow-2", box.heldFlowId());
    }

    @Test
    public void sendsSoFarCountsOnlyRedeliveriesThatWentOut() {
        PosResultOutbox box = new PosResultOutbox(store, T0);
        box.watch(approvalUnchecked("flow-W"), T0);
        box.onDropped(T0 + 30_000);
        assertEquals(0, box.heldSends());
        linkUp = false;
        box.redeliver(sender, T0 + 31_000);
        assertEquals(0, box.heldSends());
        linkUp = true;
        box.redeliver(sender, T0 + 32_000);
        assertEquals(1, box.heldSends());   // later sends must not re-judge what the clerk sees
    }

    @Test
    public void ackOfAWatchedResultClearsItSoADropDoesNotResendIt() {
        // proxy contract (ack release, 2026-11-03): every accepted response is acked on the socket that carried it
        PosResultOutbox box = new PosResultOutbox(store, T0);
        box.watch(approvalUnchecked("flow-W"), T0);
        assertTrue(box.onAck("flow-W"));
        assertFalse(box.onDropped(T0 + 10_000));
        assertFalse(box.redeliver(sender, T0 + 12_000));
        assertNull(store.json);
    }

    @Test
    public void ackOfARedeliveredResultStopsFurtherSends() {
        PosResultOutbox box = new PosResultOutbox(store, T0);
        box.watch(approvalUnchecked("flow-W"), T0);
        box.onDropped(T0 + 30_000);
        assertTrue(box.redeliver(sender, T0 + 32_000));
        assertTrue(box.onAck("flow-W"));
        assertFalse(box.redeliver(sender, T0 + 160_000));
        assertEquals(1, wire.size());
    }

    private static PosEnvelope approvalUnchecked(String flowId) {
        try { return approval(flowId); } catch (Exception e) { throw new AssertionError(e); }
    }

    static final class MemoryStore implements PosResultOutbox.Store {
        String json;
        @Override public String load() { return json; }
        @Override public void save(String j) { json = j; }
    }
}
