package castech.emvtxn.atm.report;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import castech.emvtxn.atm.BatchClose;
import castech.emvtxn.atm.host.HostTotalsResponse;

import org.junit.Test;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** BATCH-01 (6.2.27): one batch-close slip for the clerk's close and the automatic one. */
public class BatchCloseSlipTest {

    private static final long NOW = 1762835400000L;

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

    private static String date() {
        return new SimpleDateFormat("MM/dd/yyyy HH:mm:ss", Locale.US).format(new Date(NOW));
    }

    /** Exactly what MainActivity.printHostTotalsReceipt built in 6.2.26. */
    @Test
    public void hostTotalsMatchesTheSixTwoTwentySixSlip() {
        String expected =
                "================================\n"
                + "      BATCH CLOSE REPORT\n"
                + "================================\n"
                + "\n"
                + "Date: " + date() + "\n"
                + "Batch #: 007\n"
                + "Terminal: TEST0001\n"
                + "\n"
                + "--------------------------------\n"
                + "COUNTS\n"
                + "--------------------------------\n"
                + "Withdrawals:      3\n"
                + "Bal Inquiry:      2\n"
                + "Transfers:        1\n"
                + "Non-Cash:         0\n"
                + "TOTAL:            6\n"
                + "\n"
                + "--------------------------------\n"
                + "AMOUNTS\n"
                + "--------------------------------\n"
                + "Cash Disp:  $60.00\n"
                + "Non-Cash:   $0.00\n"
                + "Surcharges: $9.00\n"
                + "\n"
                + "================================\n"
                + "   BATCH CLOSED SUCCESSFULLY\n"
                + "================================\n"
                + "\n\n\n";
        assertEquals(expected, BatchCloseSlip.hostTotals(response(), true, 7, NOW));
    }

    @Test
    public void queryVariantHasHostTotalsHeader() {
        String s = BatchCloseSlip.hostTotals(response(), false, 0, NOW);
        assertTrue(s.contains("         HOST TOTALS\n"));
        assertFalse(s.contains("Batch #"));
        assertFalse(s.contains("BATCH CLOSED"));
    }

    @Test
    public void autoCloseShowsProcessorTotals() {
        String s = BatchCloseSlip.autoClose(12, "TEST0001", NOW,
                BatchClose.automatic(BatchClose.fromResponse(response())));
        assertTrue(s.contains("AUTO BATCH CLOSE REPORT"));
        assertTrue(s.contains("Batch #: 012\n"));
        assertTrue(s.contains("Withdrawals:      3\n"));
        assertTrue(s.contains("Cash Disp:  $60.00\n"));
        assertTrue(s.contains("Surcharges: $9.00\n"));
        assertTrue(s.contains("BATCH CLOSED (AUTOMATIC)"));
        assertFalse(s.contains("NOT RESET"));
    }

    @Test
    public void autoCloseNotResetSaysSo() {
        String s = BatchCloseSlip.autoClose(12, "TEST0001", NOW, BatchClose.automaticHostNotReset());
        assertTrue(s.contains("HOST TOTALS NOT RESET"));
        assertTrue(s.contains("Processor could not be reached."));
        assertTrue(s.contains("Run Host Totals to check."));
        assertFalse(s.contains("COUNTS"));
        assertTrue(s.contains("BATCH CLOSED (AUTOMATIC)"));
    }

    @Test
    public void everyLineFitsThirtyTwo() {
        String[] slips = {
                BatchCloseSlip.hostTotals(response(), true, 7, NOW),
                BatchCloseSlip.autoClose(12, "TEST0001", NOW, BatchClose.automatic(BatchClose.fromResponse(response()))),
                BatchCloseSlip.autoClose(12, "TEST0001", NOW, BatchClose.automaticHostNotReset()) };
        for (String s : slips) {
            for (String line : s.split("\n", -1)) assertTrue(line, line.length() <= 32);
        }
    }
}
