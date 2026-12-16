package castech.emvtxn;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import castech.emvtxn.atm.host.AtmTerminalProfile;

/**
 * EMV-02 (6.2.30): every tap entry presents a financial-institution, unattended, online-only
 * terminal (9F35 = 14) that does cash and inquiry (9F40). Before 6.2.30 Visa sent 00, most brands
 * 22, Discover nothing. The kernel 00 entries (Interac, MyDebit) are left as Castles shipped them,
 * as in {@link ContactlessConfigOnlineOnlyTest}.
 */
public class ContactlessConfigAtmProfileTest {

    @Test
    public void everyTapEntry_isAnUnattendedCashTerminal() {
        int checked = 0;
        for (ContactlessConfigOnlineOnlyTest.Group g : ContactlessConfigOnlineOnlyTest.groups()) {
            if (!g.checked()) continue;
            assertEquals(g.id() + ": 9F35", AtmTerminalProfile.TERMINAL_TYPE, g.tlv.get("9F35"));
            assertEquals(g.id() + ": 9F40", AtmTerminalProfile.ADDITIONAL_CAPABILITIES, g.tlv.get("9F40"));
            checked++;
        }
        assertEquals("tap entries checked (all but kernel 00)", 29, checked);
    }

    /** EMV-03: a tap balance inquiry sends 9C=31, so every brand with a cash entry needs a 31 entry, same values. */
    @Test
    public void everyCashTapEntry_hasAMatchingBalanceInquiryEntry() {
        java.util.Map<String, String> cash = new java.util.HashMap<>();
        java.util.Map<String, String> inquiry = new java.util.HashMap<>();
        for (ContactlessConfigOnlineOnlyTest.Group g : ContactlessConfigOnlineOnlyTest.groups()) {
            if (!g.checked()) continue;
            if ("01".equals(g.txnType)) cash.put(g.aid, g.raw);
            if ("31".equals(g.txnType)) inquiry.put(g.aid, g.raw);
        }
        assertEquals(5, cash.size());
        assertEquals(cash.keySet(), inquiry.keySet());
        for (String aid : cash.keySet()) assertEquals(aid + " 31 entry differs from 01", cash.get(aid), inquiry.get(aid));
    }
}
