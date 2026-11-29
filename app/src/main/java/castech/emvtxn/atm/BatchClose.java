package castech.emvtxn.atm;

import castech.emvtxn.atm.host.HostTotalsResponse;

/**
 * BATCH-01 (6.2.27): how a batch was closed. A clerk's Close Batch is manual and only closes after
 * the processor reset its totals; the automatic close keeps the processor's totals from its Type 87
 * reply, or records that the processor could not be reached (host totals not reset). Stored on the
 * batch row (database version 4). Pure Java, pinned by BatchCloseTest.
 */
public final class BatchClose {

    /** The processor's totals from the Type 87 reply, as the close slip prints them. Amounts in cents. */
    public static final class HostTotals {
        public final int withdrawals, balanceInquiries, transfers, nonCash, total;
        public final long cashDispensedCents, nonCashCents, surchargesCents;

        public HostTotals(int withdrawals, int balanceInquiries, int transfers, int nonCash, int total,
                long cashDispensedCents, long nonCashCents, long surchargesCents) {
            this.withdrawals = withdrawals;
            this.balanceInquiries = balanceInquiries;
            this.transfers = transfers;
            this.nonCash = nonCash;
            this.total = total;
            this.cashDispensedCents = cashDispensedCents;
            this.nonCashCents = nonCashCents;
            this.surchargesCents = surchargesCents;
        }
    }

    public final boolean automatic;
    public final boolean hostReset;
    /** Null when the processor's totals are not known (manual closes before 6.2.27, host not reset). */
    public final HostTotals host;

    public BatchClose(boolean automatic, boolean hostReset, HostTotals host) {
        this.automatic = automatic;
        this.hostReset = hostReset;
        this.host = host;
    }

    public static BatchClose manual() { return new BatchClose(false, true, null); }

    public static BatchClose automatic(HostTotals host) { return new BatchClose(true, true, host); }

    public static BatchClose automaticHostNotReset() { return new BatchClose(true, false, null); }

    /** Null for no reply or a failed one. */
    public static HostTotals fromResponse(HostTotalsResponse r) {
        if (r == null || !r.isSuccess()) return null;
        return new HostTotals(r.getWithdrawalCount(), r.getBalanceInquiryCount(), r.getTransferCount(),
                r.getNonCashCount(), r.getTotalTransactionCount(),
                r.getTotalCashDispensed(), r.getTotalNonCash(), r.getTotalSurcharges());
    }
}
