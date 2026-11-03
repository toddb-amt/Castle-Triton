package castech.emvtxn.pos;

import android.util.Log;

import org.json.JSONException;
import org.json.JSONObject;

/**
 * Implements {@link PosCommandDispatcher.TransactionHandler}, bridging
 * inbound POS commands to the existing host layer (via {@link PosTerminalGateway})
 * and translating the host's result back into POS response envelopes.
 *
 * <p>This is the load-bearing seam between the POS protocol and the existing
 * Castle Hyosung host stack. Everything below this class (gateway, AtmHostService,
 * EMV SDK) is unchanged from customer-driven mode; everything above it
 * (dispatcher, connection, registration) is POS-protocol-only.
 *
 * <p>Threading: dispatched on the OkHttp dispatcher thread; the gateway
 * methods are expected to handle their own threading.
 */
public final class PosTransactionExecutor implements PosCommandDispatcher.TransactionHandler {

    private static final String TAG = "PosTransactionExecutor";

    private final PosTerminalGateway gateway;
    private final PosCommandDispatcher.ResponseSender sender;
    private final Delivery delivery;

    /**
     * POS-17 / POS-19 (6.2.24): what the executor needs to know whether the register can have got a
     * final result. {@link #connectionEpoch} changes on every reconnect ({@link PosLinkStats});
     * {@link #hold} keeps a result that could not be sent for redelivery ({@link PosResultOutbox}).
     */
    public interface Delivery {
        int connectionEpoch();
        long millisSinceLastDrop();
        void hold(PosEnvelope env);
        /** POS-20 (6.2.25): a final result that went out, kept in case its socket was already cut. */
        void watch(PosEnvelope env);
    }

    private static final Delivery NO_DELIVERY = new Delivery() {
        @Override public int connectionEpoch() { return 0; }
        @Override public long millisSinceLastDrop() { return Long.MAX_VALUE; }
        @Override public void hold(PosEnvelope env) {}
        @Override public void watch(PosEnvelope env) {}
    };

    public PosTransactionExecutor(PosTerminalGateway gateway,
                                   PosCommandDispatcher.ResponseSender sender) {
        this(gateway, sender, NO_DELIVERY);
    }

    public PosTransactionExecutor(PosTerminalGateway gateway,
                                   PosCommandDispatcher.ResponseSender sender,
                                   Delivery delivery) {
        if (gateway == null || sender == null || delivery == null) {
            throw new IllegalArgumentException("gateway, sender and delivery required");
        }
        this.gateway = gateway;
        this.sender = sender;
        this.delivery = delivery;
    }

    // ---- TransactionHandler ---------------------------------------------------

    @Override
    public void onSale(String flowId, JSONObject resource) {
        PosRegisterDelivery.clear();   // POS-17: the notice belongs to the transaction on screen
        if (!checkReady(flowId)) return;

        long amount;
        long surcharge;
        String accountType;
        try {
            amount = resource.getLong(PosWire.TXN_AMOUNT);
            surcharge = resource.optLong(PosWire.TXN_SURCHARGE, 0L);
            accountType = normalizeAccountType(resource.optString(PosWire.TXN_ACCOUNT_TYPE, "checking"));
        } catch (JSONException e) {
            sendErrorEnvelope(flowId, PosWire.ERR_INVALID_REQUEST, "missing required field: " + e.getMessage());
            return;
        }

        if (amount <= 0) {
            sendErrorEnvelope(flowId, PosWire.ERR_INVALID_REQUEST,
                    PosWire.TXN_AMOUNT + " must be > 0 (got " + amount + ")");
            return;
        }
        if (surcharge < 0) {
            sendErrorEnvelope(flowId, PosWire.ERR_INVALID_REQUEST,
                    PosWire.TXN_SURCHARGE + " must be >= 0 (got " + surcharge + ")");
            return;
        }
        if (accountType == null) {
            sendErrorEnvelope(flowId, PosWire.ERR_INVALID_REQUEST,
                    "invalid " + PosWire.TXN_ACCOUNT_TYPE + " (must be checking|savings|credit)");
            return;
        }

        Log.d(TAG, "POS sale flow=" + flowId + " amt=" + amount + " surcharge(advisory)=" + surcharge + " acct=" + accountType);
        // 6.2.11 journal / Detail Report: carry the register's clerk and invoice through
        castech.emvtxn.GlobalPara.atmClerkId = resource.optString(PosWire.TXN_CLERK_ID, "");
        castech.emvtxn.GlobalPara.atmInvoiceNo = resource.optString(PosWire.TXN_INVOICE_NO, "");
        castech.emvtxn.GlobalPara.atmRegisterSale = true;   // TNDR-01: the approval screen's merchant block is for walk-ups only
        gateway.startSale(amount, surcharge, accountType, new TxnBridge(flowId, amount, surcharge));
    }

    @Override
    public void onBalanceInquiry(String flowId, JSONObject resource) {
        PosRegisterDelivery.clear();
        if (!checkReady(flowId)) return;

        String accountType = normalizeAccountType(resource.optString(PosWire.TXN_ACCOUNT_TYPE, "checking"));
        if (accountType == null) {
            sendErrorEnvelope(flowId, PosWire.ERR_INVALID_REQUEST,
                    "invalid " + PosWire.TXN_ACCOUNT_TYPE + " (must be checking|savings|credit)");
            return;
        }

        Log.d(TAG, "POS balance inquiry flow=" + flowId + " acct=" + accountType);
        gateway.startBalanceInquiry(accountType, new TxnBridge(flowId, 0L, 0L));
    }

    @Override
    public void onReversal(String flowId, JSONObject resource) {
        // Reversal doesn't need ready-check for the working key — the existing reversal
        // logic in AtmHostService already handles offline-queue/replay semantics. We do
        // still want to fail fast if the host service isn't initialized at all.
        if (gateway == null) {
            sendErrorEnvelope(flowId, PosWire.ERR_INTERNAL, "gateway not initialized");
            return;
        }
        String reason = resource.optString("reason", "pos_requested");
        Log.d(TAG, "POS reversal flow=" + flowId + " reason=" + reason);
        gateway.startReversal(reason, new PosTerminalGateway.OperationCallback() {
            @Override public void onSuccess(String message) {
                JSONObject ok = new JSONObject();
                try {
                    ok.put(PosWire.RSP_STATUS, "ok");
                    ok.put(PosWire.RSP_DISPLAY_MESSAGE, message == null ? "" : message);
                } catch (JSONException ignored) {}
                reply(flowId, "reversal ok", PosEnvelope.response(flowId, ok, null));
            }
            @Override public void onError(String code, String msg) {
                sendErrorEnvelope(flowId, code, msg);
            }
        });
    }

    @Override
    public void onSettlement(String flowId, JSONObject resource) {
        if (!checkReady(flowId)) return;
        boolean reset = resource.optBoolean("reset", false);
        Log.d(TAG, "POS settlement flow=" + flowId + " reset=" + reset);
        gateway.startSettlement(reset, new PosTerminalGateway.SettlementCallback() {
            @Override public void onSettled(PosTerminalGateway.SettlementResult result) {
                JSONObject r = new JSONObject();
                try {
                    r.put(PosWire.RSP_STATUS, "approved");
                    r.put("withdrawal_count", result.withdrawalCount);
                    r.put("balance_inquiry_count", result.balanceInquiryCount);
                    r.put("total_cash_dispensed_cents", result.totalCashDispensedCents);
                    r.put("total_surcharges_cents", result.totalSurchargesCents);
                } catch (JSONException ignored) {}
                reply(flowId, "settlement approved (" + result.withdrawalCount + " withdrawals)",
                        PosEnvelope.response(flowId, r, null));
            }
            @Override public void onError(String code, String msg) {
                sendErrorEnvelope(flowId, code, msg);
            }
        });
    }

    // ---- Helpers --------------------------------------------------------------

    /**
     * Returns true if ready; otherwise sends an error response and returns false.
     */
    private boolean checkReady(String flowId) {
        if (gateway.isReady()) return true;
        String reason = gateway.getNotReadyReason();
        String message = reason == null || reason.isEmpty() ? "terminal not ready" : reason;
        boolean forKey = reason != null && reason.toLowerCase().contains("key");
        if (forKey) {
            // KEY-01: start the download now so the register's retry finds a key.
            gateway.requestKeyDownload();
            message += "; key download started, retry in a few minutes";
        }
        sendErrorEnvelope(flowId, forKey ? PosWire.ERR_KEY_NOT_LOADED : PosWire.ERR_HOST_UNREACHABLE,
                message);
        return false;
    }

    private void sendErrorEnvelope(String flowId, String code, String message) {
        reply(flowId, "error " + code + " (" + message + ")",
                PosEnvelope.response(flowId, null, PosEnvelope.errorBlock(code, message)));
    }

    /**
     * Sends one reply to the register and logs the outcome — the one line per POS
     * flow the field log needs. {@code sender.send} reports whether the envelope
     * was handed to a live socket; a false return used to be ignored everywhere,
     * so a reply lost to a proxy reconnect left no trace while the register timed out.
     */
    private boolean reply(String flowId, String outcome, PosEnvelope env) {
        boolean sent = sender.send(env);
        if (sent) {
            Log.d(TAG, "POS flow=" + flowId + " → " + outcome);
        } else {
            Log.w(TAG, "POS flow=" + flowId + " → " + outcome
                    + " — NOT SENT (proxy connection down)");
        }
        return sent;
    }

    /**
     * POS-17 / POS-19 (6.2.24): the final result of a register sale or balance inquiry. Sent like any
     * reply; then classified against the connection the request came in on. Not sent: held for
     * redelivery after the reconnect. Sent after a reconnect: the proxy may already have told the
     * register "terminal disconnected" (2026-11-02). Either way the approval screen tells the clerk.
     */
    private void replyFinal(String flowId, int requestEpoch, String outcome, PosEnvelope env,
                            boolean approved, String referenceNumber) {
        boolean sent = reply(flowId, outcome, env);
        int replyEpoch = delivery.connectionEpoch();
        long sinceDrop = delivery.millisSinceLastDrop();
        PosRegisterDelivery.Status status = PosRegisterDelivery.classify(sent, requestEpoch, replyEpoch, sinceDrop);
        if (status == PosRegisterDelivery.Status.HELD) {
            delivery.hold(env);
        } else {
            delivery.watch(env);
        }
        if (status != PosRegisterDelivery.Status.HELD && requestEpoch != replyEpoch) {
            Log.w(TAG, "POS flow=" + flowId + " reply crossed a reconnect (request on connection "
                    + requestEpoch + ", reply on " + replyEpoch + ", " + (sinceDrop / 1000) + " s after the drop) - "
                    + (status == PosRegisterDelivery.Status.DELIVERED
                        ? "inside the proxy's reconnect grace"
                        : "past the proxy's reconnect grace; the register may already have an error"));
        }
        PosRegisterDelivery.publish(new PosRegisterDelivery.Record(flowId, status, approved, referenceNumber));
    }

    /**
     * Returns the canonical account type or null if invalid. Accepts both POS wire
     * vocabulary (checking/savings/credit) and any reasonable case/abbreviation.
     */
    static String normalizeAccountType(String raw) {
        if (raw == null) return null;
        String s = raw.trim().toLowerCase();
        switch (s) {
            case "checking": case "check": case "ca": case "c":
                return "checking";
            case "savings": case "save": case "sa": case "s":
                return "savings";
            case "credit": case "cr":
                return "credit";
            default:
                return null;
        }
    }

    // ---- TxnBridge: translates gateway callback → POS response envelope -------

    /**
     * Captures flow_id + original amount/surcharge, builds a response envelope
     * from the gateway's callback, and sends it via {@link #sender}.
     */
    private final class TxnBridge implements PosTerminalGateway.TransactionCallback {
        private final String flowId;
        private final long amountCents;
        private final long surchargeCents;
        /** The connection the register's request came in on (POS-17). */
        private final int requestEpoch;

        TxnBridge(String flowId, long amountCents, long surchargeCents) {
            this.flowId = flowId;
            this.amountCents = amountCents;
            this.surchargeCents = surchargeCents;
            this.requestEpoch = delivery.connectionEpoch();
        }

        @Override
        public void onApproved(PosTerminalGateway.TransactionResult r) {
            JSONObject resource = new JSONObject();
            try {
                resource.put(PosWire.RSP_STATUS, "approved");
                resource.put(PosWire.RSP_RESPONSE_CODE, r.responseCode);
                resource.put(PosWire.RSP_REFERENCE_NUMBER, r.referenceNumber);
                resource.put(PosWire.RSP_AUTH_CODE, r.authCode);
                resource.put(PosWire.RSP_AUTH_DATE, r.authDate);
                resource.put(PosWire.RSP_AUTH_TIME, r.authTime);
                resource.put(PosWire.RSP_ACCOUNT_BALANCE_CENTS, r.accountBalanceCents);
                resource.put(PosWire.RSP_AVAILABLE_BALANCE_CENTS, r.availableBalanceCents);
                resource.put(PosWire.RSP_DISPLAY_MESSAGE, r.displayMessage);
                if (amountCents > 0) {
                    // D7: report what the TERMINAL charged, not what the register asked for.
                    resource.put(PosWire.TXN_AMOUNT, amountCents);
                    resource.put(PosWire.TXN_SURCHARGE, r.surchargeCents);
                    resource.put(PosWire.RSP_TOTAL_CENTS, r.totalCents > 0 ? r.totalCents : amountCents + r.surchargeCents);
                    // 6.2.14: the tip chosen at the terminal and the rounding remainder (TIP-01)
                    resource.put(PosWire.RSP_TIP_CENTS, r.tipCents);
                    resource.put(PosWire.RSP_CASH_BACK_CENTS, r.cashBackCents);
                }
            } catch (JSONException ignored) {}
            replyFinal(flowId, requestEpoch, "approved rc=" + r.responseCode + " rrn=" + r.referenceNumber
                    + " amt=" + amountCents + " surcharge=" + r.surchargeCents
                    + " tip=" + r.tipCents + " cashBack=" + r.cashBackCents,
                    PosEnvelope.response(flowId, resource, null), true, r.referenceNumber);
        }

        @Override
        public void onDeclined(String responseCode, String responseMessage, boolean retainCard) {
            JSONObject resource = new JSONObject();
            try {
                resource.put(PosWire.RSP_STATUS, "declined");
                resource.put(PosWire.RSP_RESPONSE_CODE, responseCode == null ? "" : responseCode);
                resource.put(PosWire.RSP_DISPLAY_MESSAGE, responseMessage == null ? "" : responseMessage);
                resource.put(PosWire.RSP_RETAIN_CARD, retainCard);
            } catch (JSONException ignored) {}
            replyFinal(flowId, requestEpoch, "declined rc=" + responseCode + " (" + responseMessage + ")",
                    PosEnvelope.response(flowId, resource, null), false, "");
        }

        @Override
        public void onError(String code, String message) {
            replyFinal(flowId, requestEpoch, "error " + code + " (" + message + ")",
                    PosEnvelope.response(flowId, null, PosEnvelope.errorBlock(code, message)), false, "");
        }
    }
}
