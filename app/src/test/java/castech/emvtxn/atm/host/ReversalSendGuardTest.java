package castech.emvtxn.atm.host;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/** REV-04 (6.2.28): a reversal may only go out while its transaction is the last Type 85 sent. */
public class ReversalSendGuardTest {

    private static ReversalSendGuard guard() {
        return new ReversalSendGuard(LastSentSequence.inMemory());
    }

    @Test
    public void unknown_isStale() {
        assertFalse(guard().mayReverse(5));
    }

    @Test
    public void sameSequence_mayReverse() {
        ReversalSendGuard g = guard();
        g.markSent(70);
        assertTrue(g.mayReverse(70));
    }

    @Test
    public void incidentReplay_newer85_makesStale() {
        ReversalSendGuard g = guard();
        g.markSent(70);
        g.markSent(71);
        assertFalse(g.mayReverse(70));
        assertTrue(g.mayReverse(71));
    }

    @Test
    public void batchClose_makesEverythingStale() {
        ReversalSendGuard g = guard();
        g.markSent(70);
        g.onBatchClose();
        assertFalse(g.mayReverse(70));
        assertEquals(0, g.lastSent());
    }

    @Test
    public void persistsAcrossRestart() {
        final int[] disk = {0};
        LastSentSequence.Store store = new LastSentSequence.Store() {
            @Override public int load() { return disk[0]; }
            @Override public void save(int seq) { disk[0] = seq; }
        };
        new ReversalSendGuard(new LastSentSequence(store)).markSent(70);
        ReversalSendGuard afterRestart = new ReversalSendGuard(new LastSentSequence(store));
        assertEquals(70, afterRestart.lastSent());
        assertTrue(afterRestart.mayReverse(70));
    }

    @Test
    public void wrapAroundComparesByEquality() {
        ReversalSendGuard g = guard();
        g.markSent(1);
        assertFalse(g.mayReverse(9999));
        assertTrue(g.mayReverse(1));
    }

    @Test
    public void reversalWaitsForInFlight85ThenIsStale() throws Exception {
        final ReversalSendGuard g = guard();
        g.markSent(70);
        final CountDownLatch aHoldsLock = new CountDownLatch(1);
        final CountDownLatch releaseA = new CountDownLatch(1);
        final AtomicLong aReleasedAt = new AtomicLong();
        final AtomicLong bDecidedAt = new AtomicLong();
        final AtomicBoolean bResult = new AtomicBoolean(true);

        Thread a = new Thread(() -> {
            synchronized (g.lock()) {
                g.markSent(71);
                aHoldsLock.countDown();
                try { releaseA.await(5, TimeUnit.SECONDS); } catch (InterruptedException ignore) {}
                aReleasedAt.set(System.nanoTime());
            }
        });
        a.start();
        assertTrue(aHoldsLock.await(5, TimeUnit.SECONDS));

        Thread b = new Thread(() -> {
            synchronized (g.lock()) {
                bDecidedAt.set(System.nanoTime());
                bResult.set(g.mayReverse(70));
            }
        });
        b.start();
        Thread.sleep(200);
        assertEquals("B must still be waiting for the lock", 0, bDecidedAt.get());
        releaseA.countDown();
        a.join(5000);
        b.join(5000);
        assertTrue(bDecidedAt.get() >= aReleasedAt.get());
        assertFalse(bResult.get());
    }

    /** Review I2: every AtmTransactionManager in the process shares ONE guard (lock + last sent). */
    @Test
    public void processWideGuard_isSharedAcrossInstances() {
        ReversalSendGuard.resetProcessWideForTest();
        ReversalSendGuard a = ReversalSendGuard.processWide(() -> LastSentSequence.inMemory());
        ReversalSendGuard b = ReversalSendGuard.processWide(() -> LastSentSequence.inMemory());
        org.junit.Assert.assertSame(a, b);
        a.markSent(71);
        assertFalse(b.mayReverse(70));
        ReversalSendGuard.resetProcessWideForTest();
    }

    /** Review I2: the startup PRESEND sweep runs once per process, never on a service rebuild. */
    @Test
    public void startupSweep_claimedOncePerProcess() {
        ReversalRetryPolicy.resetStartupSweepForTest();
        assertTrue(ReversalRetryPolicy.claimStartupSweep());
        assertFalse(ReversalRetryPolicy.claimStartupSweep());
        ReversalRetryPolicy.resetStartupSweepForTest();
    }
}
