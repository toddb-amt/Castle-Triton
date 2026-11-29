package castech.emvtxn.atm.host;

/**
 * Reversal Response (Type 86)
 *
 * Response to a reversal request from the host processor.
 *
 * Field Layout:
 *   Field 0:  Information Header (H0.NNNNNN)
 *   Field 1:  Terminal ID
 *   Field 2:  Transaction Code (86)
 *   Field 3:  Sequence Number (echo of request)
 *   Field 4:  Response Code. BLANK or 00 = accepted (REV-08: the EFX switch acknowledges a
 *             reversal by echoing it with a blank code; it has never sent 00)
 *   Field 5:  (Reserved - empty)
 */
public class ReversalResponse {

    private String infoHeader;      // Field 0
    private String terminalId;      // Field 1
    private int sequenceNumber;     // Field 3
    private String responseCode;    // Field 4
    private String rawSequenceField; // Field 3 exactly as received
    private int fieldCount;

    /**
     * Creates a new empty ReversalResponse.
     */
    public ReversalResponse() {
    }

    // =========================================================================
    // Getters and Setters
    // =========================================================================

    public String getInfoHeader() {
        return infoHeader;
    }

    public void setInfoHeader(String infoHeader) {
        this.infoHeader = infoHeader;
    }

    public String getTerminalId() {
        return terminalId;
    }

    public void setTerminalId(String terminalId) {
        this.terminalId = terminalId;
    }

    public String getTransactionCode() {
        return HyosungProtocol.MSG_TYPE_REVERSAL;
    }

    public int getSequenceNumber() {
        return sequenceNumber;
    }

    public void setSequenceNumber(int sequenceNumber) {
        this.sequenceNumber = sequenceNumber;
    }

    public String getRawSequenceField() {
        return rawSequenceField;
    }

    public void setRawSequenceField(String rawSequenceField) {
        this.rawSequenceField = rawSequenceField;
    }

    public int getFieldCount() {
        return fieldCount;
    }

    public void setFieldCount(int fieldCount) {
        this.fieldCount = fieldCount;
    }

    public String getResponseCode() {
        return responseCode;
    }

    public void setResponseCode(String responseCode) {
        this.responseCode = responseCode;
    }

    // =========================================================================
    // Helper Methods
    // =========================================================================

    /**
     * True when the host accepted the reversal: F4 blank or "00" (REV-08). Any other
     * non-blank F4 is a rejection.
     */
    public boolean isAccepted() {
        return responseCode == null || responseCode.isEmpty()
                || HyosungProtocol.RESP_APPROVED.equals(responseCode);
    }

    /**
     * {@link #isAccepted()} AND the echoed F3, when it is present and all digits, names the
     * reversal we sent. A blank or non-numeric F3 is not used for matching.
     */
    public boolean isAcceptedFor(int originalSequence) {
        if (!isAccepted()) return false;
        String f3 = rawSequenceField;
        if (f3 == null || f3.isEmpty() || !f3.matches("[0-9]+")) return true;
        // A host that echoes our 26-digit retrieval reference (MMddyyyyHHmmss + 12-digit
        // sequence) is matched on its last 12 digits (review I1).
        String digits = f3.length() > 12 ? f3.substring(f3.length() - 12) : f3;
        return Long.parseLong(digits) == originalSequence;
    }

    /** Reply fields for the log (REV-07). Reversal replies carry no card data. */
    public String describeReply() {
        return "fields=" + fieldCount
                + " F2=\"" + HyosungProtocol.MSG_TYPE_REVERSAL + "\""
                + " F3=\"" + (rawSequenceField == null ? "" : rawSequenceField) + "\""
                + " F4=\"" + (responseCode == null ? "" : responseCode) + "\"";
    }

    /**
     * Gets the human-readable response description.
     */
    public String getResponseDescription() {
        return HyosungProtocol.getResponseDescription(responseCode);
    }

    @Override
    public String toString() {
        return "ReversalResponse{" +
               "terminalId='" + terminalId + '\'' +
               ", seq=" + sequenceNumber +
               ", F3='" + rawSequenceField + '\'' +
               ", responseCode='" + responseCode + '\'' +
               ", accepted=" + isAccepted() +
               '}';
    }
}
