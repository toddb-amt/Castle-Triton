package castech.emvtxn.net;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

/** ADM-11 (6.2.24): Wi-Fi band and signal on the Admin Network card. */
public class WifiDetailsTest {

    @Test
    public void bandFromFrequency() {
        assertEquals("2.4 GHz", WifiDetails.band(2437));
        assertEquals("5 GHz", WifiDetails.band(5180));
        assertEquals("6 GHz", WifiDetails.band(5955));
        assertEquals("unknown band", WifiDetails.band(0));
        assertEquals("unknown band", WifiDetails.band(-1));
    }

    @Test
    public void signalWordsFollowTheUsualThresholds() {
        assertEquals("-48 dBm (excellent)", WifiDetails.signal(-48));
        assertEquals("-60 dBm (good)", WifiDetails.signal(-60));
        assertEquals("-70 dBm (fair)", WifiDetails.signal(-70));
        assertEquals("-79 dBm (weak)", WifiDetails.signal(-79));
        assertEquals("-85 dBm (very weak)", WifiDetails.signal(-85));
    }

    @Test
    public void invalidRssiIsUnknown() {
        assertEquals("unknown", WifiDetails.signal(-127));   // WifiInfo.INVALID_RSSI
        assertEquals("unknown", WifiDetails.signal(0));
    }

    @Test
    public void lineForTheCard() {
        assertEquals("Wi-Fi signal: -70 dBm (fair) · 5 GHz · channel 36", WifiDetails.line(-70, 5180));
        assertEquals("Wi-Fi signal: -55 dBm (good) · 2.4 GHz · channel 6", WifiDetails.line(-55, 2437));
        assertEquals("Wi-Fi signal: unknown · unknown band", WifiDetails.line(-127, 0));
    }

    /** NET-03 (6.2.28): the Network Configuration card names the Wi-Fi network. */
    @Test
    public void lineWithNetworkName() {
        assertEquals("Wi-Fi: Office · -70 dBm (fair) · 5 GHz · channel 36", WifiDetails.line("Office", -70, 5180));
        assertEquals("Wi-Fi: Office · -70 dBm (fair) · 5 GHz · channel 36", WifiDetails.line("\"Office\"", -70, 5180));
    }

    /** NET-04: link speed and security, what the old raw dump showed (networkType WPA_PSK). */
    @Test
    public void lineWithLinkSpeedAndSecurity() {
        assertEquals("Wi-Fi: Office · -58 dBm (good) · 5 GHz · channel 36 · 433 Mbps · WPA_PSK",
                WifiDetails.line("Office", -58, 5180, 433, "WPA_PSK"));
        assertEquals("Wi-Fi: Office · -58 dBm (good) · 5 GHz · channel 36",
                WifiDetails.line("Office", -58, 5180, -1, null));
    }

    @Test
    public void lineWithoutAUsableNameFallsBackToTheSignalLine() {
        assertEquals("Wi-Fi signal: -55 dBm (good) · 2.4 GHz · channel 6", WifiDetails.line(null, -55, 2437));
        assertEquals("Wi-Fi signal: -55 dBm (good) · 2.4 GHz · channel 6", WifiDetails.line("<unknown ssid>", -55, 2437));
        assertEquals("Wi-Fi signal: -55 dBm (good) · 2.4 GHz · channel 6", WifiDetails.line("  ", -55, 2437));
    }
}
