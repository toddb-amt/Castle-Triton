package castech.emvtxn.atm;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import castech.emvtxn.atm.host.HostTotalsResponse;

import org.junit.Test;

/** BATCH-01 (6.2.27): how a batch was closed, and the processor's totals from the close. */
public class BatchCloseTest {

    @Test
    public void manualIsResetNoTotals() {
        BatchClose m = BatchClose.manual();
        assertFalse(m.automatic);
        assertTrue(m.hostReset);
        assertNull(m.host);
    }

    @Test
    public void automaticKeepsTotals() {
        BatchClose.HostTotals h = BatchClose.fromResponse(response());
        BatchClose a = BatchClose.automatic(h);
        assertTrue(a.automatic);
        assertTrue(a.hostReset);
        assertSame(h, a.host);
    }

    @Test
    public void hostNotResetHasNoTotals() {
        BatchClose a = BatchClose.automaticHostNotReset();
        assertTrue(a.automatic);
        assertFalse(a.hostReset);
        assertNull(a.host);
    }

    @Test
    public void fromResponseNullOrFailedIsNull() {
        assertNull(BatchClose.fromResponse(null));
        HostTotalsResponse failed = new HostTotalsResponse();
        failed.setSuccess(false);
        assertNull(BatchClose.fromResponse(failed));
    }

    @Test
    public void fromResponseCopiesCountsAndCents() {
        BatchClose.HostTotals h = BatchClose.fromResponse(response());
        assertNotNull(h);
        assertEquals(3, h.withdrawals);
        assertEquals(1, h.transfers);
        assertEquals(2, h.balanceInquiries);
        assertEquals(0, h.nonCash);
        assertEquals(6, h.total);
        assertEquals(6000L, h.cashDispensedCents);
        assertEquals(0L, h.nonCashCents);
        assertEquals(900L, h.surchargesCents);
    }

    private static HostTotalsResponse response() {
        HostTotalsResponse r = new HostTotalsResponse();
        r.setSuccess(true);
        r.setTerminalId("TEST0001");
        r.setTransactionCounts("0003000100020000");
        r.setTotalCashDispensed(6000);
        r.setTotalNonCash(0);
        r.setTotalSurcharges(900);
        return r;
    }
}
