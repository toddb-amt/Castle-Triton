package castech.emvtxn.net;

/**
 * NET-01 (6.2.28): the Ethernet line for the Admin Network Configuration card, the wired counterpart
 * of {@link WifiDetails}. Ethernet has no signal; its address, gateway, DNS and MAC go on the shared
 * lines from {@link NetworkDetails} (NET-04). Pure Java; EthernetDetailsTest.
 */
public final class EthernetDetails {

    private EthernetDetails() {}

    public static String line(String iface) {
        return (iface == null || iface.trim().isEmpty())
                ? "Ethernet: cradle LAN"
                : "Ethernet: " + iface.trim() + " (cradle LAN)";
    }
}
