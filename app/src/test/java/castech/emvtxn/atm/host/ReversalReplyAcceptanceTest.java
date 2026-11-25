package castech.emvtxn.atm.host;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.nio.charset.StandardCharsets;

import castech.emvtxn.LogMask;

/**
 * REV-08 / REV-07 (6.2.28): the EFX switch acknowledges a Type 86 by echoing it with a BLANK
 * response code. Bench 2026-11-25: every reply was the same 29 bytes, and the terminal misread
 * each one as a rejection and re-sent the reversal. Synthetic TID only.
 */
public class ReversalReplyAcceptanceTest {

    /** EFX as the terminal really wires it (ProcessorConfig framing: length header, no STX/ETX). */
    static final ProcessorConfig EFX = ProcessorConfig.forEfx("127.0.0.1", "TEST0001");

    /** The live bench reply shape, VISA length header (no STX/ETX), synthetic TID. */
    static byte[] benchReply(String f3, String f4) {
        String payload = "H0.000000\u001CTEST0001\u001C86\u001C" + f3 + "\u001C" + f4;
        byte[] p = payload.getBytes(StandardCharsets.US_ASCII);
        byte[] out = new byte[p.length + 2];
        out[0] = (byte) (p.length >> 8);
        out[1] = (byte) p.length;
        System.arraycopy(p, 0, out, 2, p.length);
        return out;
    }

    private static ReversalResponse fields(String f2, String f3, String f4) throws Exception {
        return EFX.createMessageParser().parseReversalResponseFromFields(
                new String[]{"H0.000000", "TEST0001", f2, f3, f4});
    }

    @Test
    public void benchReply_blankF4_isAccepted() throws Exception {
        byte[] bytes = benchReply("0002", "");
        assertEquals(29, bytes.length);
        ReversalResponse r = EFX.createMessageParser().parseReversalResponse(bytes);
        assertTrue(r.isAccepted());
        assertTrue(r.isAcceptedFor(2));
        assertEquals("", r.getResponseCode());
    }

    @Test
    public void f4_00_isAccepted() throws Exception {
        assertTrue(fields("86", "0002", "00").isAcceptedFor(2));
    }

    @Test
    public void f4_12_isRejected() throws Exception {
        ReversalResponse r = fields("86", "0002", "12");
        assertFalse(r.isAccepted());
        assertFalse(r.isAcceptedFor(2));
        assertEquals("12", r.getResponseCode());
    }

    @Test
    public void f3Mismatch_isRejected() throws Exception {
        ReversalResponse r = fields("86", "0003", "");
        assertTrue(r.isAccepted());
        assertFalse(r.isAcceptedFor(2));
    }

    @Test
    public void shortNumericF3_matches() throws Exception {
        assertTrue(fields("86", "2", "").isAcceptedFor(2));
    }

    @Test
    public void blankOrNonNumericF3_ignoredForMatching() throws Exception {
        assertTrue(fields("86", "", "").isAcceptedFor(2));
        assertTrue(fields("86", "AB12", "").isAcceptedFor(2));
    }

    @Test(expected = HyosungMessageParser.ParseException.class)
    public void wrongF2_isParseError() throws Exception {
        fields("85", "0002", "");
    }

    @Test
    public void describeReply_quotesBlankF4() throws Exception {
        String d = fields("86", "0002", "").describeReply();
        assertTrue(d, d.contains("F4=\"\""));
        assertTrue(d, d.contains("F3=\"0002\""));
    }

    @Test
    public void std1Fields_neverRendersF9() {
        ReversalRequest r = new ReversalRequest();
        r.setTerminalId("TEST0001");
        r.setRetrievalReference(ReversalRequest.buildRetrievalReference(new java.util.Date(0), 2));
        r.setOriginalAmountCents(1000);
        r.setOriginalSurchargeCents(100);
        r.setMiscFlag("1");
        r.setStatusMonitoring("sXV1.05.00");
        r.setEmvData("9F0206000000001100");   // builder adds the "ud" prefix
        byte[] msg = EFX.createMessageBuilder().buildReversalRequest(r);
        String full = LogMask.std1(msg);
        assertTrue("precondition: full render shows F9", full.contains("9F02"));
        String trimmed = LogMask.std1Fields(msg, 8);
        assertFalse(trimmed, trimmed.contains("9F02"));
        assertTrue(trimmed, trimmed.contains("not logged"));
        assertTrue(trimmed, trimmed.contains("sXV1.05.00"));
    }

    /** Review I1(b): a host that echoes our 26-digit retrieval reference is matched on its last 12 digits. */
    @Test
    public void echoedRetrievalReference_matchesOnTrailingDigits() throws Exception {
        String ours = ReversalRequest.buildRetrievalReference(new java.util.Date(0), 2);
        assertTrue(fields("86", ours, "").isAcceptedFor(2));
        assertFalse(fields("86", ReversalRequest.buildRetrievalReference(new java.util.Date(0), 3), "").isAcceptedFor(2));
    }
}
