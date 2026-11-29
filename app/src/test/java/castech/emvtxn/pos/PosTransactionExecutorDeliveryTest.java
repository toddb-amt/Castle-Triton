package castech.emvtxn.pos;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * POS-17 / POS-19 (6.2.24): the executor knows whether the register can have got a final result.
 * A reply sent on the connection its request came in on is delivered; one that went out after a
 * reconnect may have been thrown away by the proxy (the 2026-11-02 incident); one that could not be
 * sent at all is held for redelivery.
 */
public class PosTransactionExecutorDeliveryTest {

    private Gateway gateway;
    private Sender sender;
    private Delivery delivery;
    private PosTransactionExecutor exec;

    @Before
    public void setUp() {
        PosRegisterDelivery.clear();
        gateway = new Gateway();
        sender = new Sender();
        delivery = new Delivery();
        exec = new PosTransactionExecutor(gateway, sender, delivery);
    }

    @After
    public void tearDown() {
        PosRegisterDelivery.clear();
    }

    @Test
    public void approvalOnTheSameConnectionIsDelivered() throws Exception {
        gateway.result = cb -> cb.onApproved(approved("663800000008"));
        exec.onSale("flow-1", sale(685));
        assertEquals(1, sender.sent.size());
        assertTrue(delivery.held.isEmpty());
        PosRegisterDelivery.Record rec = PosRegisterDelivery.current();
        assertEquals("flow-1", rec.flowId);
        assertEquals(PosRegisterDelivery.Status.DELIVERED, rec.status);
        assertTrue(rec.approved);
        assertEquals("663800000008", rec.referenceNumber);
    }

    @Test
    public void aResultThatWentOutIsWatchedForASilentlyCutSocket() throws Exception {
        // POS-20 (6.2.25): send() true only means queued; a socket cut without a close frame takes it anyway
        gateway.result = cb -> cb.onApproved(approved("663800000008"));
        exec.onSale("flow-1", sale(685));
        assertEquals(1, delivery.watched.size());
        assertEquals("flow-1", delivery.watched.get(0).getFlowId());
        assertTrue(delivery.held.isEmpty());
    }

    @Test
    public void aResultThatDidNotGoOutIsHeldNotWatched() throws Exception {
        sender.up = false;
        gateway.result = cb -> cb.onApproved(approved("663800000008"));
        exec.onSale("flow-1", sale(685));
        assertEquals(1, delivery.held.size());
        assertTrue(delivery.watched.isEmpty());
    }

    @Test
    public void approvalAfterAQuickReconnectIsDeliveredThroughTheProxyGrace() throws Exception {
        gateway.result = cb -> { delivery.epoch++; delivery.sinceDrop = 3_700; cb.onApproved(approved("663800000008")); };
        exec.onSale("flow-1", sale(685));
        assertEquals(PosRegisterDelivery.Status.DELIVERED, PosRegisterDelivery.current().status);
    }

    @Test
    public void approvalAfterAReconnectIsMarkedAtRisk() throws Exception {
        gateway.result = cb -> { delivery.epoch++; delivery.sinceDrop = 37_000; cb.onApproved(approved("663800000008")); };
        exec.onSale("flow-1", sale(685));
        assertEquals(1, sender.sent.size());
        assertEquals(PosRegisterDelivery.Status.SENT_AFTER_RECONNECT, PosRegisterDelivery.current().status);
        assertTrue(delivery.held.isEmpty());   // it went out; held only once the proxy says it acks (see outbox)
    }

    @Test
    public void approvalThatCannotBeSentIsHeldForRedelivery() throws Exception {
        sender.up = false;
        gateway.result = cb -> cb.onApproved(approved("663800000008"));
        exec.onSale("flow-1", sale(685));
        assertEquals(1, delivery.held.size());
        PosEnvelope held = delivery.held.get(0);
        assertEquals("flow-1", held.getFlowId());
        assertEquals("approved", held.getResource().getString(PosWire.RSP_STATUS));
        assertEquals(PosRegisterDelivery.Status.HELD, PosRegisterDelivery.current().status);
    }

    @Test
    public void declineThatCannotBeSentIsHeldAndNotApproved() throws Exception {
        sender.up = false;
        gateway.result = cb -> cb.onDeclined("51", "Insufficient funds", false);
        exec.onSale("flow-2", sale(685));
        assertEquals(1, delivery.held.size());
        PosRegisterDelivery.Record rec = PosRegisterDelivery.current();
        assertEquals(PosRegisterDelivery.Status.HELD, rec.status);
        assertEquals(false, rec.approved);
    }

    @Test
    public void errorThatCannotBeSentIsHeld() throws Exception {
        sender.up = false;
        gateway.result = cb -> cb.onError(PosWire.ERR_TIMEOUT, "host timeout");
        exec.onSale("flow-3", sale(685));
        assertEquals(1, delivery.held.size());
        assertTrue(delivery.held.get(0).hasError());
    }

    @Test
    public void balanceInquiryIsTrackedToo() throws Exception {
        sender.up = false;
        gateway.result = cb -> cb.onApproved(approved(""));
        JSONObject bi = new JSONObject().put("type", PosWire.RES_BALANCE_INQUIRY).put(PosWire.TXN_ACCOUNT_TYPE, "checking");
        exec.onBalanceInquiry("flow-4", bi);
        assertEquals(1, delivery.held.size());
    }

    @Test
    public void aNewSaleClearsTheLastRecord() throws Exception {
        sender.up = false;
        gateway.result = cb -> cb.onApproved(approved("R1"));
        exec.onSale("flow-1", sale(685));
        gateway.result = cb -> {};   // still in progress
        sender.up = true;
        exec.onSale("flow-2", sale(500));
        assertNull(PosRegisterDelivery.current());
    }

    @Test
    public void withoutDeliveryHooksTheOldConstructorStillWorks() throws Exception {
        PosTransactionExecutor plain = new PosTransactionExecutor(gateway, sender);
        gateway.result = cb -> cb.onApproved(approved("R1"));
        plain.onSale("flow-9", sale(100));
        assertEquals(1, sender.sent.size());
    }

    // ---- helpers / fakes ------------------------------------------------------

    private static JSONObject sale(long cents) throws Exception {
        return new JSONObject().put("type", PosWire.RES_SALE).put(PosWire.TXN_AMOUNT, cents)
                .put(PosWire.TXN_ACCOUNT_TYPE, "checking").put(PosWire.TXN_INVOICE_NO, "INV-TEST-1");
    }

    private static PosTerminalGateway.TransactionResult approved(String rrn) {
        return new PosTerminalGateway.TransactionResult("00", rrn, "", "", "", 0L, 0L, "APPROVED", 395L, 1395L);
    }

    private static final class Sender implements PosCommandDispatcher.ResponseSender {
        boolean up = true;
        final List<PosEnvelope> sent = new ArrayList<>();
        @Override public boolean send(PosEnvelope e) { if (!up) return false; sent.add(e); return true; }
    }

    private static final class Delivery implements PosTransactionExecutor.Delivery {
        int epoch = 4;
        long sinceDrop = Long.MAX_VALUE;
        final List<PosEnvelope> held = new ArrayList<>();
        @Override public int connectionEpoch() { return epoch; }
        @Override public long millisSinceLastDrop() { return sinceDrop; }
        final List<PosEnvelope> watched = new ArrayList<>();
        @Override public void hold(PosEnvelope env) { held.add(env); }
        @Override public void watch(PosEnvelope env) { watched.add(env); }
    }

    private interface Result { void respond(PosTerminalGateway.TransactionCallback cb); }

    private static final class Gateway implements PosTerminalGateway {
        Result result = cb -> {};
        @Override public boolean isReady() { return true; }
        @Override public String getNotReadyReason() { return ""; }
        @Override public int getPendingReversalCount() { return 0; }
        @Override public void startSale(long a, long s, String t, TransactionCallback cb) { result.respond(cb); }
        @Override public void startBalanceInquiry(String t, TransactionCallback cb) { result.respond(cb); }
        @Override public void startReversal(String r, OperationCallback cb) {}
        @Override public void startSettlement(boolean reset, SettlementCallback cb) {}
    }
}
