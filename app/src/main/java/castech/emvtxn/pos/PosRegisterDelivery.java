package castech.emvtxn.pos;

/**
 * POS-17 (6.2.24): whether the register can have got the final result of the current register
 * transaction, and what the approval screen tells the clerk when it may not have.
 *
 * <p>On 2026-11-02 a register sale was approved while the proxy connection dropped and came back;
 * the terminal's approval went out on the new connection 3.7 s after the proxy had already answered
 * the register "terminal disconnected", and the clerk saw only the register's error while the
 * customer was charged. The terminal cannot see what the proxy did with a reply, but it knows when
 * the reply crossed a reconnect or could not be sent at all. Then the screen says so, with the
 * outcome and the reference, so the clerk does not run the sale again.
 *
 * <p>One record, for the transaction on screen: {@link PosTransactionExecutor} clears it when a new
 * register command starts and publishes it when the reply is sent; the outbox moves it on to
 * {@link Status#ACKNOWLEDGED} when the proxy confirms a redelivery. Pure Java; PosRegisterDeliveryTest.
 */
public final class PosRegisterDelivery {

    public enum Status {
        /** Sent on the connection the request came in on. */
        DELIVERED,
        /** Sent, but on a later connection: the proxy may already have failed the register's call. */
        SENT_AFTER_RECONNECT,
        /** Could not be sent (link down); held for redelivery after the reconnect. */
        HELD,
        /** The proxy confirmed it has the result. */
        ACKNOWLEDGED
    }

    public static final class Record {
        public final String flowId;
        public final Status status;
        public final boolean approved;
        public final String referenceNumber;

        public Record(String flowId, Status status, boolean approved, String referenceNumber) {
            this.flowId = flowId;
            this.status = status;
            this.approved = approved;
            this.referenceNumber = referenceNumber;
        }

        Record with(Status s) { return new Record(flowId, s, approved, referenceNumber); }
    }

    /** Told whenever the record changes, so the approval screen can redraw. */
    public interface Listener { void onChanged(); }

    private static volatile Record current;
    private static volatile Listener listener;

    private PosRegisterDelivery() {}

    /**
     * The proxy holds a register's call open for 15 s after the terminal's socket drops and matches a
     * response that arrives on the next connection (proxy release of 2026-11, TERMINAL_RECONNECT_GRACE_MS).
     * The terminal counts from the drop it saw, which is at or after the proxy's, so 10 s leaves margin
     * for the time the reply takes to arrive. Until that proxy release is live a late reply is discarded.
     */
    public static final long SAFE_GRACE_MILLIS = 10_000L;

    /**
     * @param millisSinceLastDrop how long ago the terminal saw its last drop, when the reply was sent
     */
    public static Status classify(boolean sent, int requestEpoch, int replyEpoch, long millisSinceLastDrop) {
        if (!sent) return Status.HELD;
        if (requestEpoch == replyEpoch) return Status.DELIVERED;
        return millisSinceLastDrop <= SAFE_GRACE_MILLIS ? Status.DELIVERED : Status.SENT_AFTER_RECONNECT;
    }

    /** The clerk's notice for this outcome, or null when the register has the result. */
    public static String notice(Status status, boolean approved, String referenceNumber) {
        if (status == null || status == Status.DELIVERED || status == Status.ACKNOWLEDGED) return null;
        StringBuilder sb = new StringBuilder("The register may not have received this result.\n");
        if (approved) {
            String ref = referenceNumber == null ? "" : referenceNumber.trim();
            sb.append("This sale is APPROVED").append(ref.isEmpty() ? "" : " (Ref # " + ref + ")").append(".\n");
            sb.append("Do not run it again. Record it on the register as approved.");
        } else {
            sb.append("This transaction was NOT approved. The card was not charged.");
        }
        return sb.toString();
    }

    public static Record current() { return current; }

    /** The notice for the transaction on screen, or null. */
    public static String currentNotice() {
        Record r = current;
        return r == null ? null : notice(r.status, r.approved, r.referenceNumber);
    }

    public static void publish(Record r) {
        current = r;
        fire();
    }

    /** Moves the current record on, only if it is still {@code flowId}'s. */
    public static void update(String flowId, Status status) {
        Record r = current;
        if (r == null || flowId == null || !flowId.equals(r.flowId)) return;
        current = r.with(status);
        fire();
    }

    /**
     * POS-20 (6.2.25): a result went out again after a reconnect. Inside the proxy's grace the
     * register's call was still waiting, so it has the result. Past it, a result the terminal had
     * counted as delivered may not have reached the register: warn the clerk. A notice already shown
     * (held) or an ack stays as it is.
     */
    public static void afterRedelivery(String flowId, long millisSinceLastDrop) {
        if (millisSinceLastDrop <= SAFE_GRACE_MILLIS) {
            update(flowId, Status.DELIVERED);
            return;
        }
        Record r = current;
        if (r != null && r.status == Status.DELIVERED) update(flowId, Status.SENT_AFTER_RECONNECT);
    }

    public static void clear() {
        current = null;
    }

    public static void setListener(Listener l) { listener = l; }

    private static void fire() {
        Listener l = listener;
        if (l != null) {
            try { l.onChanged(); } catch (Throwable ignored) {}
        }
    }
}
