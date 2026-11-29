package castech.emvtxn.net;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * NET-04 (6.2.28): the live IP details on the Admin Network Configuration card, for whichever
 * connection is in use. Replaces the raw Castles Wi-Fi dump of the old WiFi Configuration section,
 * which showed static settings (0.0.0.0 on DHCP) rather than what the terminal is actually using.
 * Pure Java; NetworkDetailsTest. A null return means "no line".
 */
public final class NetworkDetails {

    /** What Android hands an app instead of a real MAC address. */
    private static final String PLACEHOLDER_MAC = "02:00:00:00:00:00";

    private NetworkDetails() {}

    public static String inUse(String transport, boolean validated) {
        if (isBlank(transport)) return "In use: none";
        return "In use: " + transport + (validated ? " (internet OK)" : " (no internet)");
    }

    /** @param dhcp TRUE / FALSE when known, null to leave it off (cellular) */
    public static String ipLine(String ipv4, int prefixLength, String gateway, Boolean dhcp) {
        if (isBlank(ipv4)) return "IP: no address yet";
        StringBuilder sb = new StringBuilder("IP: ").append(ipv4);
        if (prefixLength > 0) sb.append('/').append(prefixLength);
        if (!isBlank(gateway)) sb.append(" · gateway ").append(gateway);
        if (dhcp != null) sb.append(dhcp ? " · DHCP" : " · static");
        return sb.toString();
    }

    public static String dnsLine(List<String> servers) {
        if (servers == null) return null;
        List<String> keep = new ArrayList<>();
        for (String s : servers) if (!isBlank(s)) keep.add(s.trim());
        return keep.isEmpty() ? null : "DNS: " + String.join(", ", keep);
    }

    /**
     * The MAC the LAN sees (what a DHCP reservation or allow-list needs). A locally administered
     * address (bit 0x02 of the first octet) is Android's private per-network MAC, so it is marked.
     */
    public static String macLine(String mac) {
        String m = normalizeMac(mac);
        if (m == null || PLACEHOLDER_MAC.equals(m)) return null;
        boolean local = (Integer.parseInt(m.substring(0, 2), 16) & 0x02) != 0;
        return "MAC: " + m + (local ? " (private, per network)" : "");
    }

    public static String proxyLine(String host, int port) {
        if (isBlank(host)) return null;
        return "Proxy: " + host.trim() + (port > 0 ? ":" + port : "");
    }

    /** Lower case, two hex digits per octet (Castles reports "c" for "0c"); null if not a MAC. */
    static String normalizeMac(String mac) {
        if (isBlank(mac)) return null;
        String[] parts = mac.trim().split(":");
        if (parts.length != 6) return null;
        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            if (p.isEmpty() || p.length() > 2 || !p.matches("[0-9A-Fa-f]+")) return null;
            if (sb.length() > 0) sb.append(':');
            sb.append(p.length() == 1 ? "0" + p : p);
        }
        return sb.toString().toLowerCase(Locale.US);
    }

    private static boolean isBlank(String s) {
        return s == null || s.trim().isEmpty();
    }
}
