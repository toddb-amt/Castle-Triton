package castech.emvtxn.atm.host;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.json.JSONObject;
import org.junit.Test;

import castech.emvtxn.atm.host.ReversalPersistenceManager.PendingReversal;

/** REV-04 / REV-05 (6.2.28): the STALE status and the automatic-round counter on a record. */
public class ReversalStaleRecordTest {

    @Test
    public void staleAndAutoRounds_roundTripJson() throws Exception {
        PendingReversal r = PendingReversal.fromJson(new JSONObject(
                "{\"transactionId\":\"REVTEST1\",\"terminalId\":\"TEST0001\",\"sequenceNumber\":70}"));
        r.setStatus(PendingReversal.STATUS_STALE);
        r.setAutoRounds(2);
        PendingReversal back = PendingReversal.fromJson(r.toJson());
        assertEquals(PendingReversal.STATUS_STALE, back.getStatus());
        assertEquals(2, back.getAutoRounds());
    }

    @Test
    public void oldRecordWithoutAutoRounds_defaultsZero() throws Exception {
        PendingReversal r = PendingReversal.fromJson(new JSONObject(
                "{\"transactionId\":\"REVTEST2\",\"status\":\"failed\",\"sequenceNumber\":7}"));
        assertEquals(0, r.getAutoRounds());
    }

    @Test
    public void staleStatusFor_rules() {
        // in-flight PRESEND is left to the startup sweep
        assertNull(ReversalPersistenceManager.staleStatusFor(PendingReversal.STATUS_PENDING_PRESEND, 70, 71));
        // the last sent sequence itself stays
        assertNull(ReversalPersistenceManager.staleStatusFor(PendingReversal.STATUS_FAILED, 71, 71));
        // older undelivered records become STALE
        assertEquals(PendingReversal.STATUS_STALE,
                ReversalPersistenceManager.staleStatusFor(PendingReversal.STATUS_FAILED, 70, 71));
        assertEquals(PendingReversal.STATUS_STALE,
                ReversalPersistenceManager.staleStatusFor(PendingReversal.STATUS_PENDING, 70, 71));
        // batch close / unknown (0): everything undelivered
        assertEquals(PendingReversal.STATUS_STALE,
                ReversalPersistenceManager.staleStatusFor(PendingReversal.STATUS_FAILED, 71, 0));
        // already STALE: no change
        assertNull(ReversalPersistenceManager.staleStatusFor(PendingReversal.STATUS_STALE, 70, 71));
    }
}
