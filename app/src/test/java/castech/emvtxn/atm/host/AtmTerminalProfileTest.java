package castech.emvtxn.atm.host;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.Test;

/**
 * EMV-02 (6.2.30): the chip data must describe a cash ATM, not an attended merchant terminal.
 * Processor review 2026-12-15: DE55 carried 9F35 = 22 and a 9F40 without the cash bit while the
 * ISO envelope said ATM cash withdrawal. Pins the profile in both shipped kernel configs and the
 * 9F1E serial substitution done when they load.
 */
public class AtmTerminalProfileTest {

    // ---- the shipped configs ----

    @Test
    public void chipConfig_isAnUnattendedCashTerminal() throws Exception {
        String xml = read("emv_config.xml");
        assertFalse("a chip config still says attended merchant", xml.contains("tag=\"9F35\" attribute=\"hex\">22<"));
        Matcher t = Pattern.compile("tag=\"9F35\" attribute=\"hex\">(\\w+)<").matcher(xml);
        int n = 0;
        while (t.find()) { assertEquals("14", t.group(1)); n++; }
        assertTrue("no 9F35 in the chip config", n > 0);
        Matcher c = Pattern.compile("tag=\"9F40\" attribute=\"hex\">(\\w+)<").matcher(xml);
        n = 0;
        while (c.find()) { assertEquals(AtmTerminalProfile.ADDITIONAL_CAPABILITIES, c.group(1)); n++; }
        assertTrue("no 9F40 in the chip config", n > 0);
    }

    @Test
    public void cashBit_isSet() {
        int byte1 = Integer.parseInt(AtmTerminalProfile.ADDITIONAL_CAPABILITIES.substring(0, 2), 16);
        assertTrue("9F40 byte 1 bit 8 (cash)", (byte1 & 0x80) != 0);
        assertTrue("9F40 byte 1 bit 4 (inquiry)", (byte1 & 0x08) != 0);
        assertEquals("9F40 byte 1 claims goods, services or cashback", 0, byte1 & 0x70);
    }

    // ---- 9F1E ----

    @Test
    public void ifdSerial_isTheLastEightCharactersOfTheFactorySerial() {
        assertEquals("00000042", AtmTerminalProfile.ifdSerial("000000000000042"));
        assertEquals("ABC12345", AtmTerminalProfile.ifdSerial("  XYZABC12345 "));
        assertEquals("00000123", AtmTerminalProfile.ifdSerial("123"));
        assertEquals(AtmTerminalProfile.UNKNOWN_SERIAL, AtmTerminalProfile.ifdSerial(""));
        assertEquals(AtmTerminalProfile.UNKNOWN_SERIAL, AtmTerminalProfile.ifdSerial(null));
        assertEquals("000A1B2C", AtmTerminalProfile.ifdSerial("A1-B<2&C"));
    }

    @Test
    public void chipConfig_getsTheSerial() throws Exception {
        String out = AtmTerminalProfile.withContactIfdSerial(read("emv_config.xml"), "00000042");
        assertFalse(out.contains(">12345678<"));
        assertTrue(out.contains("tag=\"9F1E\" attribute=\"asc\">00000042<"));
    }

    @Test
    public void tapConfig_getsTheSerial_andNothingElseChanges() throws Exception {
        String in = read("emvcl_config.xml");
        String out = AtmTerminalProfile.withContactlessIfdSerial(in, "00000042");
        String placeholder = "9F1E08" + AtmTerminalProfile.ifdSerialHex("12345678");
        String real = "9F1E08" + AtmTerminalProfile.ifdSerialHex("00000042");
        assertTrue("the shipped file no longer has the placeholder this test expects", in.contains(placeholder));
        assertFalse(out.contains(placeholder));
        assertTrue(out.contains(real));
        assertEquals("only same-length value swaps", in.length(), out.length());
        assertEquals(in, out.replace(real, placeholder));
    }

    @Test
    public void aDataListThatNamesTheTag_isNotTouched() {
        // DF8F4C holds a list of tag+length pairs; its "9F1E08" is not a 9F1E value
        String hex = "9F3501149F1E083132333435363738" + "DF8F4C06" + "9F35019F1E08";
        String out = AtmTerminalProfile.replaceTopLevel(hex, "9F1E", AtmTerminalProfile.ifdSerialHex("00000042"));
        assertEquals("9F3501149F1E083030303030303432DF8F4C069F35019F1E08", out);
    }

    @Test
    public void brokenTlv_isLeftAlone() {
        assertNull(AtmTerminalProfile.replaceTopLevel("9F1E08313233", "9F1E", "3030303030303432"));
        String xml = "<Item attribute=\"tlv\">9F1E08313233</Item>";
        assertEquals(xml, AtmTerminalProfile.withContactlessIfdSerial(xml, "00000042"));
    }

    @Test
    public void anItemWithout9F1E_isUnchanged() {
        String xml = "<Item attribute=\"tlv\">9f350114</Item>";
        assertEquals(xml, AtmTerminalProfile.withContactlessIfdSerial(xml, "00000042"));
    }

    // ---- helpers ----

    static String read(String asset) throws Exception {
        File f = new File("src/main/assets/" + asset);
        if (!f.exists()) f = new File("app/src/main/assets/" + asset);
        assertTrue(asset + " not found", f.exists());
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.US_ASCII);
    }

    @Test
    public void kernelPlaceholderSerials_areRecognised() {
        assertTrue(AtmTerminalProfile.isPlaceholderIfdHex("0000000000000000"));
        assertTrue(AtmTerminalProfile.isPlaceholderIfdHex("3030303030303030"));
        assertTrue(AtmTerminalProfile.isPlaceholderIfdHex("3132333435363738"));
        assertTrue(AtmTerminalProfile.isPlaceholderIfdHex(AtmTerminalProfile.ifdSerialHex("S1F4PRO1")));
        assertTrue(AtmTerminalProfile.isPlaceholderIfdHex(""));
        assertFalse(AtmTerminalProfile.isPlaceholderIfdHex(AtmTerminalProfile.ifdSerialHex("00000042")));
    }

    @Test
    public void transactionType_matchesTheProcessingCode() {
        assertEquals("01", AtmTerminalProfile.transactionType(false));
        assertEquals("31", AtmTerminalProfile.transactionType(true));
    }

    @Test
    public void tapTransactionData_carriesTheRightType_andKeepsItsLength() {
        String wd = AtmTerminalProfile.contactlessTransactionData(false);
        String bi = AtmTerminalProfile.contactlessTransactionData(true);
        assertEquals("9F03060000000000009C0101DF9F04020101DF9F05020101", wd);
        assertEquals("9F03060000000000009C0131DF9F04020101DF9F05020101", bi);
        assertEquals(wd.length(), bi.length());
    }
}
