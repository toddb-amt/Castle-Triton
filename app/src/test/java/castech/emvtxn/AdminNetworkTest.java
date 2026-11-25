package castech.emvtxn;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;

import org.junit.Test;

/** NET-02/NET-03 (6.2.28): Network Configuration opens the terminal's own settings pages, never pages of ours. */
public class AdminNetworkTest {
    @Test
    public void ethernetOpensTheSystemEthernetPage() {
        assertEquals("android.settings.ETHERNET_SETTINGS", AdminNetwork.ETHERNET_SETTINGS_ACTION);
    }

    @Test
    public void mobileOpensTheSystemMobileNetworkPage_withNetworkAndInternetAsFallback() {
        assertEquals("android.settings.NETWORK_OPERATOR_SETTINGS", AdminNetwork.MOBILE_SETTINGS_ACTION);
        assertEquals("android.settings.WIRELESS_SETTINGS", AdminNetwork.MOBILE_FALLBACK_ACTION);
        assertNotEquals(AdminNetwork.MOBILE_SETTINGS_ACTION, AdminNetwork.MOBILE_FALLBACK_ACTION);
    }
}
