package castech.emvtxn.net;

import java.util.Locale;

/**
 * ADM-11 (6.2.24): the Wi-Fi signal and band for the Admin Network card, so a tech on site can tell
 * a weak or crowded spot from the unit itself (the strip shows bars only). Pure Java; WifiDetailsTest.
 */
public final class WifiDetails {

    /** {@code android.net.wifi.WifiInfo.INVALID_RSSI}. */
    private static final int INVALID_RSSI = -127;

    private WifiDetails() {}

    public static String band(int frequencyMhz) {
        if (frequencyMhz >= 2400 && frequencyMhz < 2500) return "2.4 GHz";
        if (frequencyMhz >= 5925 && frequencyMhz < 7125) return "6 GHz";
        if (frequencyMhz >= 4900 && frequencyMhz < 5925) return "5 GHz";
        return "unknown band";
    }

    /** Channel number from the frequency, or -1 when it cannot be told. */
    static int channel(int frequencyMhz) {
        if (frequencyMhz == 2484) return 14;
        if (frequencyMhz >= 2412 && frequencyMhz < 2484) return (frequencyMhz - 2407) / 5;
        if (frequencyMhz >= 5955 && frequencyMhz < 7125) return (frequencyMhz - 5950) / 5;
        if (frequencyMhz >= 4910 && frequencyMhz < 5925) return (frequencyMhz - 5000) / 5;
        return -1;
    }

    public static String signal(int rssiDbm) {
        if (rssiDbm <= INVALID_RSSI || rssiDbm >= 0) return "unknown";
        String word;
        if (rssiDbm >= -50) word = "excellent";
        else if (rssiDbm >= -65) word = "good";
        else if (rssiDbm >= -72) word = "fair";
        else if (rssiDbm >= -80) word = "weak";
        else word = "very weak";
        return String.format(Locale.US, "%d dBm (%s)", rssiDbm, word);
    }

    public static String line(int rssiDbm, int frequencyMhz) {
        return "Wi-Fi signal: " + details(rssiDbm, frequencyMhz);
    }

    /**
     * NET-03 (6.2.28): the same line led by the network name. Without a usable name (null, blank, or
     * Android's {@code <unknown ssid>} placeholder) it falls back to {@link #line(int, int)}.
     */
    public static String line(String ssid, int rssiDbm, int frequencyMhz) {
        String name = ssid == null ? "" : ssid.replace("\"", "").trim();
        if (name.isEmpty() || "<unknown ssid>".equalsIgnoreCase(name)) return line(rssiDbm, frequencyMhz);
        return "Wi-Fi: " + name + " · " + details(rssiDbm, frequencyMhz);
    }

    /**
     * NET-04 (6.2.28): plus link speed (Mbps, ignored when &lt;= 0) and the security type Castles
     * reports (networkType, e.g. WPA_PSK; ignored when blank).
     */
    public static String line(String ssid, int rssiDbm, int frequencyMhz, int linkMbps, String security) {
        StringBuilder sb = new StringBuilder(line(ssid, rssiDbm, frequencyMhz));
        if (linkMbps > 0) sb.append(" · ").append(linkMbps).append(" Mbps");
        if (security != null && !security.trim().isEmpty()) sb.append(" · ").append(security.trim());
        return sb.toString();
    }

    private static String details(int rssiDbm, int frequencyMhz) {
        int ch = channel(frequencyMhz);
        return signal(rssiDbm) + " · " + band(frequencyMhz) + (ch > 0 ? " · channel " + ch : "");
    }
}
