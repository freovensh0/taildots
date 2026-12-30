package app.taildots.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkProfilesTest {
    private fun setup(): VpnSetup {
        val setup = VpnSetup.fresh()
        val ready = setup.copy(
            profiles = listOf(
                VpnProfile("default", "Home", defaultRouteId = DIRECT),
                VpnProfile("mobile", "Mobile", defaultRouteId = DIRECT),
                VpnProfile("empty", "Empty"),
            ),
        )
        return ready
    }

    @Test
    fun wifiNameValidationAndQuotedSsidReading() {
        assertTrue(NetworkProfiles.validWifiName("Home Wi-Fi"))
        assertTrue(NetworkProfiles.validWifiName("A"))
        assertEquals("Home Wi-Fi", NetworkProfiles.parseWifiSsid("\"Home Wi-Fi\""))
        assertFalse(NetworkProfiles.validWifiName(""))
        assertFalse(NetworkProfiles.validWifiName("<unknown ssid>"))
        assertFalse(NetworkProfiles.validWifiName("a\nb"))
        assertFalse(NetworkProfiles.validWifiName("x".repeat(33)))
        assertNull(NetworkProfiles.parseWifiSsid("Home"))
        assertNull(NetworkProfiles.parseWifiSsid("\"<unknown ssid>\""))
        assertNull(NetworkProfiles.parseWifiSsid(null))
    }

    @Test
    fun rulesResolveNamedWifiFirstOnlyWhenPerWifiOnAndRejectUnreadyProfiles() {
        var s = setup()
        s = NetworkProfiles.setKindRule(s, "wifi", "default")
        s = NetworkProfiles.setKindRule(s, "mobile", "mobile")
        s = NetworkProfiles.setWifiRule(s, "Office", "mobile")
        assertEquals("default", NetworkProfiles.effectiveRule(s, "wifi", "Home"))
        assertEquals("default", NetworkProfiles.effectiveRule(s, "wifi", "Office"))
        assertEquals("mobile", NetworkProfiles.effectiveRule(s, "mobile"))
        s = NetworkProfiles.setPerWifi(s, true)
        assertEquals("mobile", NetworkProfiles.effectiveRule(s, "wifi", "Office"))
        assertEquals("default", NetworkProfiles.effectiveRule(s, "wifi", "Other"))
        val off = NetworkProfiles.setPerWifi(s, false)
        assertEquals("default", NetworkProfiles.effectiveRule(off, "wifi", "Office"))
        assertTrue(runCatching { NetworkProfiles.setKindRule(s, "wifi", "empty") }.isFailure)
        assertTrue(runCatching { NetworkProfiles.setWifiRule(s, "Office", "empty") }.isFailure)
        assertTrue(runCatching { NetworkProfiles.setWifiRule(s, "<unknown ssid>", "default") }.isFailure)
    }

    @Test
    fun wifiNameLimitAndProfileDeletionCleanRules() {
        var s = setup()
        for (i in 0 until MAX_WIFI_RULES) s = NetworkProfiles.setWifiRule(s, "W$i", "default")
        assertTrue(runCatching { NetworkProfiles.setWifiRule(s, "extra", "default") }.isFailure)
        s = NetworkProfiles.setWifiRule(s, "W0", null)
        s = NetworkProfiles.setKindRule(s, "wifi", "mobile")
        val deleted = NetworkProfiles.applyDeleteProfile(s, "mobile")
        assertFalse(deleted.onNet.containsKey("wifi"))
        assertTrue(deleted.profiles.none { it.id == "mobile" })
        assertNotNull(deleted.onWifi["W1"])
    }
}
