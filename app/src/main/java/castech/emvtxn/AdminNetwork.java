package castech.emvtxn;

/**
 * The system settings pages the Admin Network Configuration section opens (NET-02/NET-03, 6.2.28),
 * besides Wi-Fi ({@link AdminWifi}). Owner decision: we build no switches of our own; each button
 * opens the terminal's native page. Ethernet ships switched off on the S1F4 PRO, so a terminal on the
 * LAN cradle (S1F4B) stays on Wi-Fi/LTE until it is turned on there. Admin is PIN-protected.
 */
public final class AdminNetwork {
    private AdminNetwork() {}

    /** Resolves to {@code Settings$EthernetSettingsActivity} on the S1F4 PRO. */
    public static final String ETHERNET_SETTINGS_ACTION = "android.settings.ETHERNET_SETTINGS";
    /** Resolves to {@code Settings$MobileNetworkActivity} (mobile data, carrier, APN) on the S1F4 PRO. */
    public static final String MOBILE_SETTINGS_ACTION = "android.settings.NETWORK_OPERATOR_SETTINGS";
    /** "Network &amp; internet" ({@code Settings$NetworkDashboardActivity}) if a build lacks the mobile page. */
    public static final String MOBILE_FALLBACK_ACTION = "android.settings.WIRELESS_SETTINGS";
}
