package castech.emvtxn.net;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

/**
 * Wi-Fi bars from the network's own signal strength, which Android gives without Location
 * (the WifiInfo fallback is redacted when Location is off and read as 0 bars).
 */
public class SignalLevelsTest {

    private static final int UNSPECIFIED = Integer.MIN_VALUE;

    @Test
    public void strongSignalIsFourBars() {
        assertEquals(4, SignalLevels.wifiBars(-32));
        assertEquals(4, SignalLevels.wifiBars(-55));
    }

    @Test
    public void veryWeakSignalIsZeroBars() {
        assertEquals(0, SignalLevels.wifiBars(-100));
        assertEquals(0, SignalLevels.wifiBars(-120));
    }

    @Test
    public void matchesTheOldAndroidScale() {
        // WifiManager.calculateSignalLevel(rssi, 5): -100..-55 spread over 0..4
        assertEquals(1, SignalLevels.wifiBars(-85));
        assertEquals(2, SignalLevels.wifiBars(-70));
        assertEquals(3, SignalLevels.wifiBars(-60));
    }

    @Test
    public void networkStrengthWinsOverWifiInfo() {
        // Location off: WifiInfo says not connected (-1 network id) but the network reports -40
        assertEquals(4, SignalLevels.pickWifiBars(-40, false, 0));
    }

    @Test
    public void fallsBackToWifiInfoWhenTheNetworkGivesNoStrength() {
        assertEquals(2, SignalLevels.pickWifiBars(UNSPECIFIED, true, -70));
    }

    @Test
    public void noStrengthAndNoWifiInfoIsZero() {
        assertEquals(0, SignalLevels.pickWifiBars(UNSPECIFIED, false, 0));
    }
}
