package castech.emvtxn;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

/** BATCH-01 (6.2.27): auto_batch_time is HH:mm (24-hour, terminal local time) or off. */
public class AutoBatchTimeTest {

    @Test
    public void parsesTwentyFourHour() {
        AutoBatchTime t = AutoBatchTime.parse("23:30");
        assertTrue(t.isOn());
        assertEquals(23, t.hour());
        assertEquals(30, t.minute());
        assertEquals("23:30", t.toParam());
        assertEquals("23:30", t.describe());
    }

    @Test
    public void padsOneDigitHour() {
        assertEquals("09:05", AutoBatchTime.parse("9:05").toParam());
    }

    @Test
    public void offIsOff() {
        assertSame(AutoBatchTime.OFF, AutoBatchTime.parse("OFF"));
        assertSame(AutoBatchTime.OFF, AutoBatchTime.parse(" off "));
        assertFalse(AutoBatchTime.OFF.isOn());
        assertEquals("off", AutoBatchTime.OFF.toParam());
        assertEquals("off", AutoBatchTime.OFF.describe());
    }

    @Test
    public void midnightAllowed() {
        AutoBatchTime t = AutoBatchTime.parse("00:00");
        assertTrue(t.isOn());
        assertEquals("00:00", t.toParam());
    }

    @Test
    public void rejectsOutOfRange() {
        for (String bad : new String[] { "24:00", "12:60", "-1:00" }) assertRejected(bad);
    }

    @Test
    public void rejectsJunk() {
        for (String bad : new String[] { "", "2330", "11:30pm", "12:3", null }) assertRejected(bad);
    }

    @Test
    public void roundTrips() {
        for (String s : new String[] { "23:30", "off" }) {
            AutoBatchTime t = AutoBatchTime.parse(s);
            assertEquals(t, AutoBatchTime.parse(t.toParam()));
        }
    }

    private static void assertRejected(String raw) {
        try {
            AutoBatchTime.parse(raw);
            fail("accepted " + raw);
        } catch (IllegalArgumentException expected) {
            // reason carried in the message
        }
    }
}
