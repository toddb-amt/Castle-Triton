package castech.emvtxn.net;

/**
 * Toolbar Wi-Fi bars (0 to 4).
 *
 * <p>The network's own signal strength ({@code NetworkCapabilities.getSignalStrength()}) is
 * used first: Android gives it without Location. {@code WifiManager.getConnectionInfo()} is
 * only the fallback, because with Location off Android 13 redacts it (network id -1) and the
 * icon read 0 bars on a connected terminal (field, 2026-12-04).</p>
 */
public final class SignalLevels {

    /** {@code NetworkCapabilities.SIGNAL_STRENGTH_UNSPECIFIED}. */
    public static final int UNSPECIFIED = Integer.MIN_VALUE;

    private static final int MIN_RSSI = -100;
    private static final int MAX_RSSI = -55;
    private static final int LEVELS = 5;

    private SignalLevels() {}

    /** Same scale as the deprecated {@code WifiManager.calculateSignalLevel(rssi, 5)}. */
    public static int wifiBars(int rssi) {
        if (rssi <= MIN_RSSI) return 0;
        if (rssi >= MAX_RSSI) return LEVELS - 1;
        return (int) ((float) (rssi - MIN_RSSI) * (LEVELS - 1) / (MAX_RSSI - MIN_RSSI));
    }

    /**
     * @param networkRssi    the network's signal strength, or {@link #UNSPECIFIED}
     * @param wifiInfoUsable WifiInfo names a connected network (network id not -1)
     * @param wifiInfoRssi   WifiInfo's RSSI, read only when usable
     */
    public static int pickWifiBars(int networkRssi, boolean wifiInfoUsable, int wifiInfoRssi) {
        if (networkRssi != UNSPECIFIED) return wifiBars(networkRssi);
        return wifiInfoUsable ? wifiBars(wifiInfoRssi) : 0;
    }
}
