package castech.emvtxn.net;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.util.Arrays;
import java.util.Collections;

import org.junit.Test;

/** NET-04 (6.2.28): the live IP details on the Admin Network Configuration card. */
public class NetworkDetailsTest {

    @Test
    public void inUseSaysWhetherAndroidConfirmedInternet() {
        assertEquals("In use: WiFi (internet OK)", NetworkDetails.inUse("WiFi", true));
        assertEquals("In use: Ethernet (no internet)", NetworkDetails.inUse("Ethernet", false));
        assertEquals("In use: none", NetworkDetails.inUse(null, false));
    }

    @Test
    public void ipLine() {
        assertEquals("IP: 192.168.1.129/24 · gateway 192.168.1.1 · DHCP",
                NetworkDetails.ipLine("192.168.1.129", 24, "192.168.1.1", Boolean.TRUE));
        assertEquals("IP: 10.0.0.5/24 · gateway 10.0.0.1 · static",
                NetworkDetails.ipLine("10.0.0.5", 24, "10.0.0.1", Boolean.FALSE));
        // cellular: DHCP/static is not meaningful, no gateway route
        assertEquals("IP: 10.217.80.58/30", NetworkDetails.ipLine("10.217.80.58", 30, null, null));
        assertEquals("IP: no address yet", NetworkDetails.ipLine(null, 0, null, Boolean.TRUE));
    }

    @Test
    public void dnsLine() {
        assertEquals("DNS: 192.168.1.1, 8.8.8.8", NetworkDetails.dnsLine(Arrays.asList("192.168.1.1", "8.8.8.8")));
        assertNull(NetworkDetails.dnsLine(Collections.<String>emptyList()));
        assertNull(NetworkDetails.dnsLine(null));
    }

    @Test
    public void macLine_marksAPrivateMac_andHidesAndroidsPlaceholder() {
        assertEquals("MAC: 00:0e:c6:12:34:56", NetworkDetails.macLine("00:0E:C6:12:34:56"));
        // locally administered bit set (a6 = 1010 0110): Android's private per-network MAC; Castles drops leading zeros
        assertEquals("MAC: a6:3e:2d:0c:5e:e6 (private, per network)", NetworkDetails.macLine("a6:3e:2d:c:5e:e6"));
        assertNull(NetworkDetails.macLine("02:00:00:00:00:00"));  // what Android hands apps instead of the real MAC
        assertNull(NetworkDetails.macLine("not-a-mac"));
        assertNull(NetworkDetails.macLine(""));
        assertNull(NetworkDetails.macLine(null));
    }

    @Test
    public void proxyLineOnlyWhenOneIsSet() {
        assertEquals("Proxy: 10.0.0.2:3128", NetworkDetails.proxyLine("10.0.0.2", 3128));
        assertNull(NetworkDetails.proxyLine(null, 0));
        assertNull(NetworkDetails.proxyLine("", 8080));
    }
}
