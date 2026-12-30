package app.taildots.vpn

import app.taildots.vpn.provider.ProviderLocation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WidgetsTilesTest {
    private fun setup(): VpnSetup = VpnSetup(
        routes = listOf(
            VpnRoute(
                "wg", "Home", ROUTE_KIND_WIREGUARD,
                wg = WgPeer("Home", "mF9u0q6f0K4jV1lB8sW2nQ7cR3tY5xZ9aB2cD4eF6gH=", listOf("10.5.0.2/32"),
                    "aB3cD4eF6gH7iJ8kL9mN0oP1qR2sT3uV4wX5yZ6aB7c=", endpoint = "185.0.0.1:51820",
                    allowedIps = listOf("0.0.0.0/0"), dns = listOf("1.1.1.1")),
            ),
            VpnRoute("p", "Nord", ROUTE_KIND_PROVIDER, provider = "nord",
                providerLocation = ProviderLocation("nord", countryCode = "SE", city = "Stockholm", country = "Sweden")),
            VpnRoute("cfg", "Imported", ROUTE_KIND_CONFIG, configUnavailable = "No longer in this subscription."),
        ),
        profiles = listOf(VpnProfile("default", "Work", defaultRouteId = "wg", apps = mapOf("com.a" to "wg"), sites = mapOf("example.com" to "wg"))),
        providerAccounts = mapOf("nord" to "secret"),
    )

    @Test
    fun glanceShowsProtectedConnectedDirectAndOffStates() {
        val setup = setup()
        val on = WidgetGlanceModel.compute(VpnState(phase = VpnPhase.On), setup, false, 0L)
        assertTrue(on.protects)
        assertEquals("Protected", on.statusWord)
        assertEquals("WireGuard", on.stateLine)
        assertEquals("Work", on.profileName)
        assertEquals("Pause 15 min", on.actionLabel)
        assertEquals("pause", on.actionKind)
        assertEquals("Not checked", on.healthSummary)

        val direct = setup.copy(profiles = listOf(setup.profiles.single().copy(defaultRouteId = DIRECT)))
        val directOn = WidgetGlanceModel.compute(VpnState(phase = VpnPhase.On), direct, false, 0L)
        assertFalse(directOn.protects)
        assertEquals("Connected", directOn.statusWord)

        val off = WidgetGlanceModel.compute(VpnState(phase = VpnPhase.Off), setup, false, 0L)
        assertEquals("Not protected", off.statusWord)
        assertEquals("Connect", off.actionLabel)

        val paused = WidgetGlanceModel.compute(VpnState(phase = VpnPhase.Paused, pauseUntil = 1_700_000_000_000L, pauseApprox = true), setup, false, 0L)
        assertEquals("Paused", paused.statusWord)
        assertEquals("Resume", paused.actionLabel)
        assertTrue(paused.stateLine.startsWith("Back around"))

        val blocked = WidgetGlanceModel.compute(VpnState(phase = VpnPhase.Blocked), setup, false, 0L)
        assertEquals("Apps offline", blocked.statusWord)
        assertEquals("Open taildots", blocked.actionLabel)

        val held = WidgetGlanceModel.compute(VpnState(), null, true, 0L)
        assertTrue(held.held)
        assertEquals("Apps offline", held.statusWord)
        assertEquals("Open taildots", held.actionLabel)
        assertTrue(held.profileId == null)
    }

    @Test
    fun glanceRouteRowsUsePrivacySafeLabelsCountsAndOrdering() {
        val glance = WidgetGlanceModel.compute(VpnState(phase = VpnPhase.On), setup(), false, 0L)
        val labels = glance.routes.map { it.label }
        assertEquals("WireGuard", labels[0])
        assertEquals("Nord · Stockholm", glance.routes.first { it.id == "p" }.label)
        assertEquals("Imported", glance.routes.first { it.id == "cfg" }.label)
        val wgRow = glance.routes.first { it.id == "wg" }
        assertEquals("1 app · 1 website", wgRow.uses)
        assertTrue(glance.routes.first { it.id == "cfg" }.unavailable)
        assertFalse(glance.routes.first { it.id == "p" }.unavailable)
        assertFalse(labels.any { it.contains("185.0.0") })
        assertEquals("WireGuard", glance.defaultRoute?.label)
    }

    @Test
    fun glanceNoRoutesShowsDefaultNotSetAndOpenActionWhenBlockedOrUnset() {
        val empty = WidgetGlanceModel.compute(VpnState(phase = VpnPhase.Off), VpnSetup.fresh(), false, 0L)
        assertEquals("Off", empty.statusWord)
        assertEquals("Default not set", empty.defaultRoute?.label)
        val connecting = WidgetGlanceModel.compute(VpnState(phase = VpnPhase.Connecting), VpnSetup.fresh(), false, 0L)
        assertEquals("Connecting", connecting.actionLabel)
        assertEquals("disabled", connecting.actionKind)
        val error = WidgetGlanceModel.compute(VpnState(phase = VpnPhase.Error), VpnSetup.fresh(), false, 0L)
        assertEquals("Connect", error.actionLabel)
    }
}
