package castech.emvtxn.atm;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** BATCH-01 (6.2.27): the last automatic close, as the Admin card shows it and as it is stored. */
public class AutoBatchResultTest {

    private static final long AT = 1762835400000L;

    @Test
    public void describeClosed() {
        String d = new AutoBatchResult(20261110, 12, AutoBatchResult.Kind.CLOSED, true, AT).describe();
        assertTrue(d, d.endsWith(" closed batch 012, printed"));
    }

    @Test
    public void describeHostNotReset() {
        String d = new AutoBatchResult(20261110, 12, AutoBatchResult.Kind.CLOSED_HOST_NOT_RESET, true, AT).describe();
        assertTrue(d, d.endsWith(" closed batch 012, host totals not reset, printed"));
    }

    @Test
    public void describeSkipped() {
        String d = new AutoBatchResult(20261110, 0, AutoBatchResult.Kind.SKIPPED_EMPTY, false, AT).describe();
        assertTrue(d, d.endsWith(" skipped, batch empty"));
    }

    @Test
    public void printFailureKeepsClose() {
        String d = new AutoBatchResult(20261110, 12, AutoBatchResult.Kind.CLOSED, false, AT).describe();
        assertTrue(d, d.endsWith(" closed batch 012, print failed"));
    }

    @Test
    public void prefRoundTrip() {
        AutoBatchResult r = new AutoBatchResult(20261110, 12, AutoBatchResult.Kind.CLOSED_HOST_NOT_RESET, false, AT);
        AutoBatchResult back = AutoBatchResult.fromPref(r.toPref());
        assertEquals(20261110, back.closeDay);
        assertEquals(12, back.batchId);
        assertEquals(AutoBatchResult.Kind.CLOSED_HOST_NOT_RESET, back.kind);
        assertEquals(false, back.printed);
        assertEquals(AT, back.atMillis);
    }

    @Test
    public void junkPrefIsNull() {
        assertNull(AutoBatchResult.fromPref(null));
        assertNull(AutoBatchResult.fromPref(""));
        assertNull(AutoBatchResult.fromPref("not|a|result"));
        assertNull(AutoBatchResult.fromPref("20261110|12|BOGUS|1|0"));
    }
}
