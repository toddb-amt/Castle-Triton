package castech.emvtxn.atm.host;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * EMV-02 (6.2.30): the terminal presents itself to the card and the network as a cash ATM.
 *
 * <p>Before 6.2.30 the chip data (DE55 at Pulse) carried the Castles sample's merchant profile:
 * Terminal Type 9F35 = 22 (attended merchant), Additional Terminal Capabilities 9F40 without the
 * cash bit, and a fixed device serial 9F1E ("12345678" or "S1F4PRO1") on every terminal, while the
 * ISO envelope said ATM cash withdrawal (processor review, 2026-12-15). The kernel configs in
 * {@code assets/emv_config.xml} and {@code assets/emvcl_config.xml} now carry {@link #TERMINAL_TYPE}
 * and {@link #ADDITIONAL_CAPABILITIES}; this class puts the terminal's own serial into 9F1E when
 * those files are loaded, so the value the card sees is the value the host receives.</p>
 */
public final class AtmTerminalProfile {

    /** Financial institution, unattended, online only (EMV Book 4 Annex A1). */
    public static final String TERMINAL_TYPE = "14";

    /**
     * Byte 1 = 0x88: cash + inquiry (the two things this terminal does). Bytes 2 to 5 are unchanged
     * from the old chip value: no cash deposit; numeric/alpha/command/function keys; print and
     * display; code table 1.
     */
    public static final String ADDITIONAL_CAPABILITIES = "8800F0F001";

    /**
     * 9C Transaction Type: the first two digits of the ISO 8583 processing code (DE3) the switch
     * sends, so the chip data and the request agree: 01 cash withdrawal, 31 balance inquiry.
     */
    public static String transactionType(boolean balanceInquiry) {
        return balanceInquiry ? "31" : "01";
    }

    /**
     * Tap (EMVCL) transaction data after the amount: 9F03 (0), 9C, and the two Castles DF9F04/DF9F05
     * items. Same length for both types. EMV-03: a tap balance inquiry used to send 9C=01 (cash).
     */
    public static String contactlessTransactionData(boolean balanceInquiry) {
        return "9F0306000000000000" + "9C01" + transactionType(balanceInquiry) + "DF9F04020101DF9F05020101";
    }

    /** Used when the hardware serial cannot be read. */
    public static final String UNKNOWN_SERIAL = "00000000";

    private static final Pattern CONTACT_IFD =
            Pattern.compile("(tag=\"9F1E\" attribute=\"asc\">)[^<]*(<)");
    private static final Pattern CL_ITEM =
            Pattern.compile("(<Item attribute=\"tlv\">)([^<]*)(</Item>)");

    private AtmTerminalProfile() {}

    /**
     * 9F1E is an8: the last 8 letters/digits of the factory serial, zero-padded on the left. Anything
     * else is dropped, so the value is always safe inside the chip config XML.
     */
    public static String ifdSerial(String hardwareSerial) {
        String s = hardwareSerial == null ? "" : hardwareSerial.replaceAll("[^0-9A-Za-z]", "");
        if (s.isEmpty()) return UNKNOWN_SERIAL;
        if (s.length() > 8) return s.substring(s.length() - 8);
        StringBuilder b = new StringBuilder(8);
        for (int i = s.length(); i < 8; i++) b.append('0');
        return b.append(s).toString();
    }

    /**
     * True when a 9F1E value (hex) is a sample or empty placeholder rather than a real serial: all
     * zero bytes, ASCII "00000000", or the Castles sample "12345678" / older "S1F4PRO1". A kernel can
     * fill 9F1E from its own default (e.g. Visa tap), and that must not reach the host.
     */
    public static boolean isPlaceholderIfdHex(String hex) {
        if (hex == null) return true;
        String h = hex.trim().toUpperCase(Locale.US);
        if (h.isEmpty() || h.matches("0+")) return true;
        return h.equals(ifdSerialHex(UNKNOWN_SERIAL)) || h.equals(ifdSerialHex("12345678"))
                || h.equals(ifdSerialHex("S1F4PRO1"));
    }

    /** The 8-character serial as hex, for TLV values. */
    public static String ifdSerialHex(String ifdSerial) {
        StringBuilder b = new StringBuilder(16);
        for (char c : ifdSerial.toCharArray()) b.append(String.format(Locale.US, "%02X", (int) c));
        return b.toString();
    }

    /** Chip config: replaces the 9F1E item's text. */
    public static String withContactIfdSerial(String xml, String ifdSerial) {
        return CONTACT_IFD.matcher(xml).replaceAll("$1" + Matcher.quoteReplacement(ifdSerial) + "$2");
    }

    /**
     * Tap config: replaces the value of every top-level 9F1E in every TLV item (only Mastercard's
     * entries carry one). Nested data lists that merely name 9F1E are not touched. An item that does
     * not parse as TLV is left exactly as it was.
     */
    public static String withContactlessIfdSerial(String xml, String ifdSerial) {
        String valueHex = ifdSerialHex(ifdSerial);
        Matcher m = CL_ITEM.matcher(xml);
        StringBuffer out = new StringBuffer(xml.length());
        while (m.find()) {
            String raw = m.group(2);
            String lead = raw.substring(0, raw.length() - raw.replaceAll("^\\s+", "").length());
            String trail = raw.substring(raw.replaceAll("\\s+$", "").length());
            String hex = raw.trim();
            String fixed = replaceTopLevel(hex, "9F1E", valueHex);
            String item = fixed == null ? m.group(0) : m.group(1) + lead + fixed + trail + m.group(3);
            m.appendReplacement(out, Matcher.quoteReplacement(item));
        }
        m.appendTail(out);
        return out.toString();
    }

    /** Returns the blob with every top-level {@code tag} value replaced, or null if it is not valid TLV. */
    static String replaceTopLevel(String hex, String tag, String valueHex) {
        String upper = hex.toUpperCase(Locale.US);
        StringBuilder out = new StringBuilder(upper.length());
        boolean found = false;
        int i = 0, n = upper.length();
        try {
            while (i < n) {
                int start = i;
                int b = Integer.parseInt(upper.substring(i, i + 2), 16); i += 2;
                if ((b & 0x1F) == 0x1F) {
                    int nb;
                    do { nb = Integer.parseInt(upper.substring(i, i + 2), 16); i += 2; } while ((nb & 0x80) != 0);
                }
                String t = upper.substring(start, i);
                int len = Integer.parseInt(upper.substring(i, i + 2), 16); i += 2;
                if (len == 0x81) { len = Integer.parseInt(upper.substring(i, i + 2), 16); i += 2; }
                else if (len == 0x82) { len = Integer.parseInt(upper.substring(i, i + 4), 16); i += 4; }
                if (i + len * 2 > n) return null;
                if (t.equals(tag)) {
                    found = true;
                    out.append(t).append(String.format(Locale.US, "%02X", valueHex.length() / 2)).append(valueHex);
                } else {
                    out.append(upper, start, i + len * 2);
                }
                i += len * 2;
            }
        } catch (RuntimeException e) {
            return null;
        }
        return found ? out.toString() : hex;
    }
}
