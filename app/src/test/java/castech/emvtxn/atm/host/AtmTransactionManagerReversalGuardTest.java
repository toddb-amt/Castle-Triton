package castech.emvtxn.atm.host;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * REV-04 at the funnel (6.2.28): every Type 86 goes through
 * AtmTransactionManager.sendReversalWithRetry. A stale reversal writes NOTHING to the host.
 * The fake connection records every byte written, so "nothing sent" is provable.
 */
public class AtmTransactionManagerReversalGuardTest {

    /** EFX on Hyosung STD1, as the terminal runs it (ProcessorConfig defaults to Triton). */
    private static final ProcessorConfig EFX = ProcessorConfig.forEfx("127.0.0.1", "TEST0001");
    static { EFX.setProtocolType(ProcessorConfig.ProtocolType.HYOSUNG_STD1); }

    private final ByteArrayOutputStream wire = new ByteArrayOutputStream();
    private final LastSentSequence last = LastSentSequence.inMemory();

    /** A manager whose connection is already "open", replies with {@code reply}, and records writes. */
    private AtmTransactionManager manager(byte[] reply) {
        AtmHostConnection conn = new AtmHostConnection(EFX) {
            @Override public void ensureConnected() { /* streams injected below */ }
        };
        conn.injectStreamsForTest(wire, new ByteArrayInputStream(reply));
        return new AtmTransactionManager(EFX, null, SequenceCounter.inMemory(), last, conn);
    }

    private static ReversalRequest reversalFor(int seq) {
        ReversalRequest r = new ReversalRequest();
        r.setTerminalId("TEST0001");
        r.setOriginalSequenceNumber(seq);
        r.setRetrievalReference(ReversalRequest.buildRetrievalReference(new java.util.Date(0), seq));
        r.setOriginalAmountCents(1000);
        r.setMiscFlag("1");
        return r;
    }

    private static byte[] reply(String f3, String f4) {
        return ReversalReplyAcceptanceTest.benchReply(f3, f4);
    }

    @Test
    public void incidentReplay_staleReversal_writesNothing() {
        AtmTransactionManager tm = manager(reply("0070", ""));
        tm.getSendGuard().markSent(70);
        tm.getSendGuard().markSent(71);
        assertEquals(AtmTransactionManager.ReversalOutcome.STALE, tm.sendReversalDirectOutcome(reversalFor(70)));
        assertEquals(0, wire.size());
        assertFalse(tm.sendReversalDirect(reversalFor(70)));
        assertEquals(0, wire.size());
    }

    @Test
    public void sameSequence_isSent_andAccepted() {
        AtmTransactionManager tm = manager(reply("0002", ""));
        tm.getSendGuard().markSent(2);
        AtmTransactionManager.ReversalOutcome o = tm.sendReversalDirectOutcome(reversalFor(2));
        assertEquals(tm.getLastReversalFailure(), AtmTransactionManager.ReversalOutcome.ACCEPTED, o);
        assertTrue(wire.size() > 0);
    }

    @Test
    public void unknownLastSent_isStale_writesNothing() {
        AtmTransactionManager tm = manager(reply("0002", ""));
        assertEquals(AtmTransactionManager.ReversalOutcome.STALE, tm.sendReversalDirectOutcome(reversalFor(2)));
        assertEquals(0, wire.size());
    }

    @Test
    public void hostRejection_isRejected_notRetried() {
        AtmTransactionManager tm = manager(reply("0002", "12"));
        tm.getSendGuard().markSent(2);
        AtmTransactionManager.ReversalOutcome o = tm.sendReversalDirectOutcome(reversalFor(2));
        assertEquals(tm.getLastReversalFailure(), AtmTransactionManager.ReversalOutcome.REJECTED, o);
        int oneRequest = wire.size();
        assertTrue(oneRequest > 0);
        // the reply stream is exhausted: a second attempt would have thrown NO_REPLY instead
        assertEquals(AtmTransactionManager.ReversalOutcome.REJECTED, tm.getLastReversalOutcome());
        assertTrue(tm.getLastReversalFailure().contains("\"12\""));
    }

    @Test
    public void posPathAfterConnectFailure_isRefused() throws Exception {
        AtmTransactionManager tm = manager(reply("0005", ""));
        tm.getSendGuard().markSent(5);
        TransactionRequest never = new TransactionRequest();
        never.setTerminalId("TEST0001");
        never.setSequenceNumber(6);          // built, connect failed: never sent
        tm.setLastTransactionForTest(never, new TransactionResponse());
        assertTrue(tm.isLastTransactionStale());

        final CountDownLatch done = new CountDownLatch(1);
        final AtomicBoolean ok = new AtomicBoolean(true);
        tm.setTransactionListener(new AtmTransactionManager.TransactionListener() {
            @Override public void onProgress(String message) {}
            @Override public void onError(String error) {}
            @Override public void onApproved(TransactionResponse response) {}
            @Override public void onDeclined(TransactionResponse response) {}
            @Override public void onBalanceReceived(String c, long a, long b) {}
            @Override public void onConfigurationComplete(ConfigResponse response) {}
            @Override public void onReversalComplete(boolean success) { ok.set(success); done.countDown(); }
            @Override public void onHealthCheckResult(boolean success) {}
        });
        tm.sendReversal(HyosungProtocol.REV_REASON_CUSTOMER_CANCEL);
        assertTrue(done.await(5, TimeUnit.SECONDS));
        assertFalse(ok.get());
        assertEquals(0, wire.size());
        assertEquals(AtmTransactionManager.ReversalOutcome.STALE, tm.getLastReversalOutcome());
    }

    @Test
    public void batchClose_clearsLastSent() {
        AtmTransactionManager tm = manager(reply("0002", ""));
        tm.getSendGuard().markSent(2);
        tm.onHostTotalsSent();
        assertEquals(0, tm.getSendGuard().lastSent());
        assertEquals(AtmTransactionManager.ReversalOutcome.STALE, tm.sendReversalDirectOutcome(reversalFor(2)));
        assertEquals(0, wire.size());
    }

    // ---- Review M1 (6.2.28): the Type 85 connect happens inside the guard lock ----

    /** A connection that records whether connectFresh ran holding the guard lock. */
    private static final class LockProbeConnection extends AtmHostConnection {
        AtmTransactionManager tm;
        boolean connectHeldLock;
        boolean failConnect;
        LockProbeConnection() { super(EFX); }
        @Override public synchronized void connectFresh() throws ConnectionException {
            connectHeldLock = Thread.holdsLock(tm.getSendGuard().lock());
            if (failConnect) throw new ConnectionException("connect timeout");
        }
        @Override public TransactionResponse sendTransaction(TransactionRequest request) {
            return new TransactionResponse();
        }
    }

    private static TransactionRequest withdrawal(int seq) {
        TransactionRequest r = new TransactionRequest();
        r.setTerminalId("TEST0001");
        r.setSequenceNumber(seq);
        return r;
    }

    @Test
    public void type85_connectsInsideTheGuardLock() throws Exception {
        LockProbeConnection conn = new LockProbeConnection();
        AtmTransactionManager tm = new AtmTransactionManager(EFX, null, SequenceCounter.inMemory(), last, conn);
        conn.tm = tm;
        tm.connectAndSendType85(withdrawal(9), "withdrawal");
        assertTrue("connectFresh must run holding the guard lock", conn.connectHeldLock);
        assertEquals(9, tm.getSendGuard().lastSent());
    }

    @Test
    public void type85_connectFailure_doesNotMarkSent() {
        LockProbeConnection conn = new LockProbeConnection();
        conn.failConnect = true;
        AtmTransactionManager tm = new AtmTransactionManager(EFX, null, SequenceCounter.inMemory(), last, conn);
        conn.tm = tm;
        tm.getSendGuard().markSent(8);
        try {
            tm.connectAndSendType85(withdrawal(9), "withdrawal");
            org.junit.Assert.fail("connect failure must propagate");
        } catch (Exception expected) {
            // the 85 never left: the last sent sequence is still 8, so a reversal for 8 stays valid
        }
        assertEquals(8, tm.getSendGuard().lastSent());
        assertFalse(tm.wasRequestSentToHostForTest());
    }
}
