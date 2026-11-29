package castech.emvtxn.atm.report;

import castech.emvtxn.atm.BatchClose;
import castech.emvtxn.atm.host.HostTotalsResponse;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * The printed Host Totals / Batch Close slip (32 columns). {@link #hostTotals} is the clerk's slip,
 * byte-for-byte what MainActivity printed in 6.2.26; {@link #autoClose} is the same layout for the
 * automatic close (BATCH-01, 6.2.27). Pure Java, pinned by BatchCloseSlipTest.
 */
public final class BatchCloseSlip {

    private static final String RULE = "================================\n";
    private static final String THIN = "--------------------------------\n";

    private BatchCloseSlip() {}

    /** Host Totals query ({@code batchClosed} false) or the clerk's Close Batch report. */
    public static String hostTotals(HostTotalsResponse r, boolean batchClosed, int batchId, long nowMillis) {
        StringBuilder b = new StringBuilder();
        b.append(RULE);
        b.append(batchClosed ? "      BATCH CLOSE REPORT\n" : "         HOST TOTALS\n");
        b.append(RULE);
        b.append("\n");
        heading(b, batchId, r.getTerminalId(), nowMillis);
        totals(b, r.getWithdrawalCount(), r.getBalanceInquiryCount(), r.getTransferCount(), r.getNonCashCount(),
                r.getTotalTransactionCount(), r.getTotalCashDispensedFormatted(), r.getTotalNonCashFormatted(),
                r.getTotalSurchargesFormatted());
        b.append(RULE);
        if (batchClosed) {
            b.append("   BATCH CLOSED SUCCESSFULLY\n");
            b.append(RULE);
        }
        b.append("\n\n\n");
        return b.toString();
    }

    /** The automatic close's report: the processor's totals, or that they were not reset. */
    public static String autoClose(int batchId, String terminalId, long nowMillis, BatchClose how) {
        StringBuilder b = new StringBuilder();
        b.append(RULE);
        b.append("   AUTO BATCH CLOSE REPORT\n");
        b.append(RULE);
        b.append("\n");
        heading(b, batchId, terminalId, nowMillis);
        if (!how.hostReset) {
            b.append(THIN);
            b.append("HOST TOTALS NOT RESET\n");
            b.append("Processor could not be reached.\n");
            b.append("Run Host Totals to check.\n");
            b.append("\n");
        } else if (how.host != null) {
            BatchClose.HostTotals h = how.host;
            totals(b, h.withdrawals, h.balanceInquiries, h.transfers, h.nonCash, h.total,
                    dollars(h.cashDispensedCents), dollars(h.nonCashCents), dollars(h.surchargesCents));
        }
        b.append(RULE);
        b.append("   BATCH CLOSED (AUTOMATIC)\n");
        b.append(RULE);
        b.append("\n\n\n");
        return b.toString();
    }

    private static void heading(StringBuilder b, int batchId, String terminalId, long nowMillis) {
        SimpleDateFormat sdf = new SimpleDateFormat("MM/dd/yyyy HH:mm:ss", Locale.US);
        b.append("Date: ").append(sdf.format(new Date(nowMillis))).append("\n");
        // 6.2.11: terminal-owned batch number, so this paper matches the Detail Report
        if (batchId > 0) b.append("Batch #: ").append(String.format(Locale.US, "%03d", batchId)).append("\n");
        if (terminalId != null && !terminalId.isEmpty()) b.append("Terminal: ").append(terminalId).append("\n");
        b.append("\n");
    }

    private static void totals(StringBuilder b, int withdrawals, int balanceInquiries, int transfers, int nonCash,
            int total, String cash, String nonCashAmount, String surcharges) {
        b.append(THIN);
        b.append("COUNTS\n");
        b.append(THIN);
        b.append("Withdrawals: ").append(String.format("%6d", withdrawals)).append("\n");
        b.append("Bal Inquiry: ").append(String.format("%6d", balanceInquiries)).append("\n");
        b.append("Transfers:   ").append(String.format("%6d", transfers)).append("\n");
        b.append("Non-Cash:    ").append(String.format("%6d", nonCash)).append("\n");
        b.append("TOTAL:       ").append(String.format("%6d", total)).append("\n");
        b.append("\n");
        b.append(THIN);
        b.append("AMOUNTS\n");
        b.append(THIN);
        b.append("Cash Disp:  ").append(cash).append("\n");
        b.append("Non-Cash:   ").append(nonCashAmount).append("\n");
        b.append("Surcharges: ").append(surcharges).append("\n");
        b.append("\n");
    }

    /** Same format as HostTotalsResponse's *Formatted getters. */
    private static String dollars(long cents) {
        return String.format("$%.2f", cents / 100.0);
    }
}
