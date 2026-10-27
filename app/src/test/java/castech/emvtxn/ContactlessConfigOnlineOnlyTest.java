package castech.emvtxn;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.xml.parsers.DocumentBuilderFactory;

import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/**
 * TAP-03 (6.2.21): the contactless kernel configuration shipped in the APK must make every tap go
 * ONLINE. The file came from Castles' sample and let the card settle a small tap offline (Visa floor
 * $27, Discover $150, Amex $20, JCB $27, UnionPay $20, online-cryptogram bit clear): the kernel then
 * answered "approved" without the processor ever seeing the transaction, and the app printed an
 * APPROVED slip for cash the cardholder was never charged for (field, 2026-10-27). An ATM has no
 * offline approval. Pinned here, for every AID and transaction type in the file, kernels 02 to 07
 * (Mastercard, Visa / US Common Debit, Amex, JCB, Discover, UnionPay); the kernel 00 groups
 * (Interac, MyDebit) are not accepted by US networks and are left as Castles shipped them.
 */
public class ContactlessConfigOnlineOnlyTest {

    private static final Pattern SUB_FLOOR = Pattern.compile("DF0206([0-9A-F]{12})");
    /** Above any withdrawal the app allows; the limit tells the kernel when to refuse the tap (A00000E8). */
    private static final long MIN_CL_LIMIT_CENTS = 500_000L;

    static final class Group {
        final String aid, kernel, txnType; final Map<String, String> tlv; final String raw;
        Group(String aid, String kernel, String txnType, String raw) {
            this.aid = aid; this.kernel = kernel; this.txnType = txnType; this.raw = raw; this.tlv = tlvs(raw);
        }
        String id() { return aid + "/K" + kernel + "/9C=" + txnType; }
        boolean checked() { return !"00".equals(kernel); }
    }

    @Test
    public void everyTap_requestsAnOnlineCryptogram() {
        for (Group g : groups()) {
            if (!g.checked()) continue;
            String ttq = g.tlv.get("9F66");
            if (ttq == null) continue;                       // kernels 02 and 04 have no TTQ
            int byte2 = Integer.parseInt(ttq.substring(2, 4), 16);
            assertTrue(g.id() + ": TTQ " + ttq + " byte 2 bit 8 (online cryptogram required) is clear",
                    (byte2 & 0x80) != 0);
        }
    }

    @Test
    public void everyFloorLimit_isZero() {
        for (Group g : groups()) {
            if (!g.checked()) continue;
            for (String floorTag : new String[] {"DF02", "DF8123", "DF52", "DFAF35", "9F1B"}) {
                String v = g.tlv.get(floorTag);
                if (v == null) continue;
                assertEquals(g.id() + ": floor limit " + floorTag + " must be 0", 0L, Long.parseLong(v, floorTag.equals("9F1B") ? 16 : 10));
            }
            String programs = g.tlv.get("DF23");
            if (programs != null) {
                Matcher m = SUB_FLOOR.matcher(programs);
                int n = 0;
                while (m.find()) { n++; assertEquals(g.id() + ": program-specific floor DF02 must be 0", 0L, Long.parseLong(m.group(1))); }
                assertTrue(g.id() + ": DF23 carries no program floors", n > 0);
            }
        }
    }

    @Test
    public void everyContactlessLimit_coversAnyWithdrawal() {
        for (Group g : groups()) {
            if (!g.checked()) continue;
            List<String> limitTags = new ArrayList<>();
            for (String t : new String[] {"DF00", "DF8124", "DF8125", "DF50", "DFAF34"}) if (g.tlv.containsKey(t)) limitTags.add(t);
            assertTrue(g.id() + ": no contactless transaction limit tag found", !limitTags.isEmpty());
            for (String t : limitTags) {
                long cents = Long.parseLong(g.tlv.get(t));
                assertTrue(g.id() + ": contactless limit " + t + " = " + cents + " cents refuses ordinary withdrawals",
                        cents >= MIN_CL_LIMIT_CENTS);
            }
        }
    }

    @Test
    public void theCashGroups_areStillThere() {
        // 9C=01 is what the app sends in ATM mode; a group per US brand must exist for it
        List<String> cashAids = new ArrayList<>();
        for (Group g : groups()) if ("01".equals(g.txnType)) cashAids.add(g.aid);
        for (String aid : new String[] {"A0000000031010", "A0000000041010", "A0000000980840", "A0000001523010", "A0000003241010"}) {
            assertTrue("no 9C=01 group for " + aid, cashAids.contains(aid));
        }
    }

    // ---- helpers ----

    static List<Group> groups() {
        try {
            File f = new File("src/main/assets/emvcl_config.xml");
            if (!f.exists()) f = new File("app/src/main/assets/emvcl_config.xml");
            assertTrue("emvcl_config.xml not found from " + new File(".").getAbsolutePath(), f.exists());
            Document doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(f);
            NodeList nodes = doc.getElementsByTagName("Group");
            List<Group> out = new ArrayList<>();
            for (int i = 0; i < nodes.getLength(); i++) {
                Element e = (Element) nodes.item(i);
                if (!e.hasAttribute("AID")) continue;         // CAPK / revocation groups
                NodeList items = e.getElementsByTagName("Item");
                assertEquals("one tlv Item per AID group", 1, items.getLength());
                String raw = items.item(0).getTextContent().trim().toUpperCase(Locale.US);
                out.add(new Group(e.getAttribute("AID"), e.getAttribute("KernelID"), e.getAttribute("TxnType"), raw));
            }
            assertTrue("no AID groups parsed", out.size() > 10);
            return out;
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Exception e) {
            throw new AssertionError("cannot read emvcl_config.xml: " + e, e);
        }
    }

    /** Top-level BER-TLVs of a hex blob: tag → value hex. Castles' 9F1B is binary; the amounts are n12 BCD. */
    static Map<String, String> tlvs(String hex) {
        Map<String, String> out = new LinkedHashMap<>();
        int i = 0, n = hex.length();
        while (i + 2 <= n) {
            int start = i;
            int b = Integer.parseInt(hex.substring(i, i + 2), 16); i += 2;
            if ((b & 0x1F) == 0x1F) {
                int nb;
                do { nb = Integer.parseInt(hex.substring(i, i + 2), 16); i += 2; } while ((nb & 0x80) != 0 && i + 2 <= n);
            }
            String tag = hex.substring(start, i);
            assertTrue("truncated length after tag " + tag, i + 2 <= n);
            int len = Integer.parseInt(hex.substring(i, i + 2), 16); i += 2;
            if (len == 0x81) { len = Integer.parseInt(hex.substring(i, i + 2), 16); i += 2; }
            else if (len == 0x82) { len = Integer.parseInt(hex.substring(i, i + 4), 16); i += 4; }
            assertTrue("truncated value for tag " + tag + " (len " + len + ")", i + len * 2 <= n);
            String value = hex.substring(i, i + len * 2); i += len * 2;
            if (!out.containsKey(tag)) out.put(tag, value);   // the first occurrence is the base value
        }
        assertNotNull(out);
        return out;
    }
}
