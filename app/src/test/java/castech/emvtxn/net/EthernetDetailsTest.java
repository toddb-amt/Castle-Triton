package castech.emvtxn.net;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/** NET-01 (6.2.28): the Ethernet line on the Admin card. Addresses live on the shared IP line (NET-04). */
public class EthernetDetailsTest {

    @Test
    public void namesTheInterface() {
        assertEquals("Ethernet: eth0 (cradle LAN)", EthernetDetails.line("eth0"));
    }

    @Test
    public void unknownInterfaceName() {
        assertEquals("Ethernet: cradle LAN", EthernetDetails.line(null));
        assertEquals("Ethernet: cradle LAN", EthernetDetails.line(" "));
    }
}
