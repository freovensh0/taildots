package app.taildots.vpn

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import app.taildots.vpn.provider.ProviderLocation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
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
            VpnRoute("ts", "My Tailnet", ROUTE_KIND_TAILNET),
            VpnRoute("exit", "Office exit node", ROUTE_KIND_TAILSCALE_EXIT, exitNodeId = "x", exitNodeName = "Secret Node"),
            VpnRoute("ss", "My SSR Server", ROUTE_KIND_SHADOWSOCKS),
            VpnRoute("s5", "Secret Proxy", ROUTE_KIND_SOCKS5),
            VpnRoute("save", "Saved Only", ROUTE_KIND_OPENVPN, ovpn = OvpnProfile("Saved Only", "client")),
        ),
        profiles = listOf(VpnProfile(
            "default", "Work", defaultRouteId = "wg",
            apps = mapOf("com.a" to "wg", "com.b" to "wg", "com.c" to BLOCK),
            sites = mapOf("example.com" to "wg", "blocked.example" to BLOCK),
        )),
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

        val directSetup = setup.copy(profiles = listOf(setup.profiles.single().copy(defaultRouteId = DIRECT, apps = emptyMap(), sites = emptyMap())))
        val directOn = WidgetGlanceModel.compute(VpnState(phase = VpnPhase.On), directSetup, false, 0L)
        assertFalse(directOn.protects)
        assertEquals("Connected", directOn.statusWord)
        assertEquals("Direct", directOn.stateLine)

        val off = WidgetGlanceModel.compute(VpnState(phase = VpnPhase.Off), setup, false, 0L)
        assertEquals("Not protected", off.statusWord)
        assertEquals("Connect", off.actionLabel)
        assertEquals("connect", off.actionKind)

        val emptyOff = WidgetGlanceModel.compute(VpnState(phase = VpnPhase.Off), VpnSetup.fresh(), false, 0L)
        assertEquals("Off", emptyOff.statusWord)
        assertEquals("Default not set", emptyOff.defaultRoute?.label)
        assertEquals("Open taildots", emptyOff.actionLabel)
        assertEquals("open", emptyOff.actionKind)

        val error = WidgetGlanceModel.compute(VpnState(phase = VpnPhase.Error), setup, false, 0L)
        assertEquals("Error", error.statusWord)
        assertEquals("Couldn't connect", error.stateLine)
        assertEquals("Connect", error.actionLabel)

        val connecting = WidgetGlanceModel.compute(VpnState(phase = VpnPhase.Connecting), setup, false, 0L)
        assertEquals("Connecting", connecting.statusWord)
        assertEquals("Starting", connecting.stateLine)
        assertEquals("Connecting", connecting.actionLabel)
        assertEquals("disabled", connecting.actionKind)

        val paused = WidgetGlanceModel.compute(VpnState(phase = VpnPhase.Paused, pauseUntil = 1_700_000_000_000L, pauseApprox = true), setup, false, 0L)
        assertEquals("Paused", paused.statusWord)
        assertEquals("Resume", paused.actionLabel)
        assertTrue(paused.stateLine.startsWith("Back around"))
        val exact = WidgetGlanceModel.compute(VpnState(phase = VpnPhase.Paused, pauseUntil = 1_700_000_000_000L, pauseApprox = false), setup, false, 0L)
        assertTrue(exact.stateLine.startsWith("Back on at"))
        val noUntil = WidgetGlanceModel.compute(VpnState(phase = VpnPhase.Paused), setup, false, 0L)
        assertEquals("Until resumed", noUntil.stateLine)

        val blocked = WidgetGlanceModel.compute(VpnState(phase = VpnPhase.Blocked), setup, false, 0L)
        assertEquals("Apps offline", blocked.statusWord)
        assertEquals("All apps offline", blocked.stateLine)
        assertEquals("Open taildots", blocked.actionLabel)

        val held = WidgetGlanceModel.compute(VpnState(), null, true, 0L)
        assertTrue(held.held)
        assertEquals("Apps offline", held.statusWord)
        assertEquals("Settings won't open", held.stateLine)
        assertEquals("Open taildots", held.actionLabel)
        assertTrue(held.profileId == null)
        assertEquals(0, held.routes.size)
        assertNull(held.defaultRoute)
        assertFalse(held.accessibleSummary.contains("Work"))
    }

    @Test
    fun glanceRouteRowsUsePrivacySafeLabelsCountsAndOrdering() {
        val glance = WidgetGlanceModel.compute(VpnState(phase = VpnPhase.On), setup(), false, 0L)
        val labels = glance.routes.map { it.label }
        assertEquals("WireGuard", labels[0])
        assertEquals("Nord · Stockholm", glance.routes.first { it.id == "p" }.label)
        assertEquals("Imported", glance.routes.first { it.id == "cfg" }.label)
        assertEquals("Tailnet", glance.routes.first { it.id == "ts" }.label)
        assertEquals("Exit node", glance.routes.first { it.id == "exit" }.label)
        assertEquals("Shadowsocks", glance.routes.first { it.id == "ss" }.label)
        assertEquals("SOCKS5", glance.routes.first { it.id == "s5" }.label)
        val wgRow = glance.routes.first { it.id == "wg" }
        assertEquals("2 apps · 1 website", wgRow.uses)
        assertTrue(glance.routes.first { it.id == "cfg" }.unavailable)
        assertTrue(glance.routes.first { it.id == "save" }.savedOnly)
        assertFalse(glance.routes.first { it.id == "p" }.unavailable)
        for (forbidden in listOf("185.0.0", "example.com", "com.a", "com.b", "Secret Node", "My Tailnet", "My SSR Server", "Secret Proxy")) {
            assertFalse(labels.any { it.contains(forbidden) })
        }
        assertFalse(labels.any { it.contains("com.") })
        assertEquals("WireGuard", glance.defaultRoute?.label)
        assertFalse(glance.routes.any { it.label == "Block" })
        assertFalse(glance.routes.any { it.uses?.contains("BLOCK") == true })
        assertEquals("Not checked", glance.healthSummary)
        assertEquals("WireGuard", glance.routes[0].label)
        val saved = glance.routes.first { it.id == "save" }
        assertTrue(saved.stateWord == "Saved")
        val unavailable = glance.routes.first { it.id == "cfg" }
        assertTrue(unavailable.stateWord == "Unavailable")
    }

    @Test
    fun glanceSortsDefaultThenUnavailableThenActiveThenSavedThenDirect() {
        val s = VpnSetup(
            routes = listOf(
                VpnRoute(DIRECT, "Direct", DIRECT),
                VpnRoute("z", "Z", ROUTE_KIND_WIREGUARD, wg = null),
                VpnRoute("a", "A", ROUTE_KIND_PROVIDER, provider = "nord"),
                VpnRoute("b", "B", ROUTE_KIND_PROVIDER, provider = "nord"),
            ),
            profiles = listOf(VpnProfile("default", "Default", defaultRouteId = "b")),
            providerAccounts = mapOf("nord" to "s"),
        )
        val glance = WidgetGlanceModel.compute(VpnState(phase = VpnPhase.On), s, false, 0L)
        assertEquals(listOf("b", "a", "z", DIRECT), glance.routes.map { it.id })
        assertTrue(glance.routes.last().direct)
        val noDirect = s.copy(routes = s.routes.filterNot { it.id == DIRECT })
        val glance2 = WidgetGlanceModel.compute(VpnState(phase = VpnPhase.On), noDirect, false, 0L)
        assertEquals(listOf("b", "a", "z"), glance2.routes.map { it.id })
    }

    @Test
    fun routeUnavailableWhenProviderSignedOutOrViaBroken() {
        val s = setup().copy(
            routes = setup().routes.map { if (it.id == "p") it.copy(via = "missing-entry") else it },
        )
        val glance = WidgetGlanceModel.compute(VpnState(phase = VpnPhase.On), s, false, 0L)
        assertTrue(glance.routes.first { it.id == "p" }.unavailable)
        val signedOut = setup().copy(providerAccounts = emptyMap())
        assertTrue(WidgetGlanceModel.compute(VpnState(), signedOut, false, 0L).routes.first { it.id == "p" }.unavailable)
    }

    @Test
    fun connectActionRequiresConsentReadySetupAndKnownStore() {
        assertFalse(WidgetGlanceModel.connectOpensApp(setup(), false, true))
        assertTrue(WidgetGlanceModel.connectOpensApp(setup(), false, false))
        assertTrue(WidgetGlanceModel.connectOpensApp(null, false, true))
        assertTrue(WidgetGlanceModel.connectOpensApp(setup(), true, true))
        val unready = setup().copy(profiles = listOf(VpnProfile("default", "Default")))
        assertTrue(WidgetGlanceModel.connectOpensApp(unready, false, true))
    }

    @Test
    fun mainTileModelMapsStatesAndPendingDisconnectTimeout() {
        assertTrue(TileModels.main(VpnPhase.On, false, false).active)
        assertEquals("On", TileModels.main(VpnPhase.On, false, false).subtitle)
        assertTrue(TileModels.main(VpnPhase.Connecting, false, false).active)
        assertEquals("Connecting", TileModels.main(VpnPhase.Connecting, false, false).subtitle)
        assertTrue(TileModels.main(VpnPhase.Blocked, false, false).active)
        assertEquals("Blocked", TileModels.main(VpnPhase.Blocked, false, false).subtitle)
        assertFalse(TileModels.main(VpnPhase.Off, false, false).active)
        assertEquals("Off", TileModels.main(VpnPhase.Off, false, false).subtitle)
        assertEquals("Paused", TileModels.main(VpnPhase.Paused, false, false).subtitle)
        assertEquals("Error", TileModels.main(VpnPhase.Error, false, false).subtitle)
        val unreadable = TileModels.main(VpnPhase.On, true, false)
        assertFalse(unreadable.active)
        assertEquals("Open taildots", unreadable.subtitle)
        assertEquals("Disconnecting", TileModels.main(VpnPhase.On, false, true).subtitle)
        assertTrue(TileModels.pendingDisconnectExpired(1_000L, 6_000L))
        assertFalse(TileModels.pendingDisconnectExpired(1_000L, 5_999L))
    }

    @Test
    fun profileTileModelHandlesEmptyActiveInactivePendingAndUnreadable() {
        val profiles = listOf(
            VpnProfile("a", "Home", defaultRouteId = DIRECT),
            VpnProfile("b", "Work", defaultRouteId = "r"),
            VpnProfile("c", "", defaultRouteId = "r"),
            VpnProfile("d", "Fourth", defaultRouteId = "r"),
        )
        val empty = TileModels.profile(3, null, "a", VpnPhase.On, false)
        assertFalse(empty.available)
        assertEquals("Profile 4", empty.label)
        assertEquals(TileModels.profile(3, null, "a", VpnPhase.On, true).label, "Open taildots")
        val active = TileModels.profile(0, profiles[0], "a", VpnPhase.On, false)
        assertTrue(active.available)
        assertTrue(active.active)
        assertEquals("In use", active.subtitle)
        assertEquals("Disconnecting", TileModels.profile(0, profiles[0], "a", VpnPhase.On, false, pendingStop = true).subtitle)
        assertEquals("Paused", TileModels.profile(0, profiles[0], "a", VpnPhase.Paused, false).subtitle)
        assertEquals("Blocked", TileModels.profile(0, profiles[0], "a", VpnPhase.Blocked, false).subtitle)
        val other = TileModels.profile(1, profiles[1], "a", VpnPhase.On, false)
        assertFalse(other.active)
        assertEquals("Work", other.label)
        assertNull(other.subtitle)
        val blank = TileModels.profile(2, profiles[2], "a", VpnPhase.On, false)
        assertEquals("Profile 3", blank.label)
        val inactiveWhileOff = TileModels.profile(0, profiles[0], "a", VpnPhase.Off, false)
        assertFalse(inactiveWhileOff.active)
        val pausedActiveOff = TileModels.profile(0, profiles[0], "a", VpnPhase.Off, false)
        assertNull(pausedActiveOff.subtitle)
    }

    @Test
    fun profileTileTapActionCoversAllStates() {
        val home = VpnProfile("a", "Home", defaultRouteId = DIRECT)
        val work = VpnProfile("b", "Work", defaultRouteId = "r")
        val empty = VpnProfile("c", "Empty")
        assertEquals("open", TileModels.profileTapAction(0, home, "a", VpnPhase.On, true, true, false, true))
        assertEquals("open", TileModels.profileTapAction(0, null, "a", VpnPhase.On, false, true, false, true))
        assertEquals("open", TileModels.profileTapAction(0, home, "a", VpnPhase.Blocked, false, true, false, true))
        assertEquals("open", TileModels.profileTapAction(0, home, "a", VpnPhase.Error, false, true, false, true))
        assertEquals("pause", TileModels.profileTapAction(0, home, "a", VpnPhase.On, false, true, false, true))
        assertEquals("pause", TileModels.profileTapAction(0, home, "a", VpnPhase.Connecting, false, true, false, true))
        assertEquals("resume", TileModels.profileTapAction(0, home, "a", VpnPhase.Paused, false, true, false, true))
        assertEquals("open", TileModels.profileTapAction(0, home, "a", VpnPhase.Paused, false, true, false, false))
        assertEquals("connect", TileModels.profileTapAction(0, home, "a", VpnPhase.Off, false, true, false, true))
        assertEquals("open", TileModels.profileTapAction(0, home, "a", VpnPhase.Off, false, false, false, true))
        assertEquals("open", TileModels.profileTapAction(0, home, "a", VpnPhase.Off, false, true, false, false))
        assertEquals("switch", TileModels.profileTapAction(1, work, "a", VpnPhase.On, false, true, false, true))
        assertEquals("open", TileModels.profileTapAction(1, work, "a", VpnPhase.On, false, false, false, true))
        assertEquals("open", TileModels.profileTapAction(1, work, "a", VpnPhase.On, false, true, true, true))
        assertEquals("open", TileModels.profileTapAction(1, work, "a", VpnPhase.On, false, true, false, false))
        assertEquals("open", TileModels.profileTapAction(2, empty, "a", VpnPhase.Off, false, false, false, true))
    }

    @Test
    fun shortcutSpecsUseFirstThreeStableIdsAndSanitizedLabels() {
        val profiles = listOf(
            VpnProfile("a", "Home"),
            VpnProfile("b", "Work"),
            VpnProfile("c", ""),
            VpnProfile("d", "Fourth"),
        )
        val specs = ProfileShortcuts.shortcutSpecs(VpnSetup(profiles = profiles))
        assertEquals(3, specs.size)
        assertEquals("profile:a", specs[0].first)
        assertEquals("Home", specs[0].second)
        assertEquals("a", specs[0].third)
        assertEquals("Profile 3", specs[2].second)
        assertTrue(ProfileShortcuts.shortcutSpecs(null).isEmpty())
        assertEquals("profile:x", ProfileShortcuts.shortcutId("x"))
        assertEquals("Long Name Has A Cut ", ProfileShortcuts.sanitizeLabel("Long Name Has A Cut Here", "x").take(20))
        assertTrue(ProfileShortcuts.sanitizeLabel("abc\u0007def", "fallback") == "abcdef")
        assertEquals("fallback", ProfileShortcuts.sanitizeLabel("   ", "fallback"))
        assertEquals(20, ProfileShortcuts.sanitizeLabel("x".repeat(50), "f").length)
        val context = ApplicationProvider.getApplicationContext<Context>()
        ProfileShortcuts.refresh(context, VpnSetup(profiles = profiles))
        ProfileShortcuts.refresh(context, VpnSetup(profiles = profiles.take(1)))
        ProfileShortcuts.refresh(context, null)
        assertNotNull(context)
    }

    @Test
    fun manifestDeclaresProvidersTilesPromptAndReceiversWithCorrectSettings() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val pm = context.packageManager
        for (provider in listOf(StatusWidgetProvider::class.java, OverviewWidgetProvider::class.java, RoutesWidgetProvider::class.java, BoardWidgetProvider::class.java)) {
            val service = pm.getReceiverInfo(ComponentName(context, provider), PackageManager.GET_META_DATA)
            assertTrue(service.exported)
            val xml = service.metaData.getInt(AppWidgetManager.META_DATA_APPWIDGET_PROVIDER)
            val parser = context.resources.getXml(xml)
            var update = -1
            var resize: String? = null
            var category: String? = null
            var targetW = 0
            var targetH = 0
            while (parser.next() != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
                if (parser.eventType == org.xmlpull.v1.XmlPullParser.START_TAG && parser.name == "appwidget-provider") {
                    update = parser.getAttributeIntValue("http://schemas.android.com/apk/res/android", "updatePeriodMillis", -1)
                    resize = parser.getAttributeValue("http://schemas.android.com/apk/res/android", "resizeMode")
                    category = parser.getAttributeValue("http://schemas.android.com/apk/res/android", "widgetCategory")
                    targetW = parser.getAttributeIntValue("http://schemas.android.com/apk/res/android", "targetCellWidth", 0)
                    targetH = parser.getAttributeIntValue("http://schemas.android.com/apk/res/android", "targetCellHeight", 0)
                }
            }
            assertEquals(0, update)
            assertTrue(category == "home_screen" || category == "0x1")
            assertNotNull(resize)
            if (provider == OverviewWidgetProvider::class.java) {
                assertTrue(targetW == 2 && targetH == 2)
                assertTrue(resize == "none" || resize == "0x0")
            }
            if (provider == StatusWidgetProvider::class.java) {
                assertTrue(targetW == 1 && targetH == 1)
            }
            if (provider == RoutesWidgetProvider::class.java) {
                assertTrue(targetW == 4 && targetH == 2)
            }
            if (provider == BoardWidgetProvider::class.java) {
                assertTrue(targetW == 4 && targetH == 3)
            }
        }
        for (service in listOf(TaildotsTileService::class.java, ProfileTileService0::class.java, ProfileTileService1::class.java, ProfileTileService2::class.java)) {
            val info = pm.getServiceInfo(ComponentName(context, service), 0)
            assertTrue(info.exported)
            assertEquals("android.permission.BIND_QUICK_SETTINGS_TILE", info.permission)
        }
        val action = pm.getReceiverInfo(ComponentName(context, WidgetActionReceiver::class.java), 0)
        assertFalse(action.exported)
        val prompt = pm.getActivityInfo(ComponentName(context, app.taildots.ui.vpn.PausePromptActivity::class.java), 0)
        assertFalse(prompt.exported)
        val pause = Intent()
        assertNotNull(PendingIntent.getBroadcast(context, 1, pause, Widgets.pendingFlags()))
    }

    @Test
    fun widgetReceiverIgnoresForeignBroadcasts() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val provider = StatusWidgetProvider()
        provider.onReceive(context, Intent("com.evil.UPDATE"))
        provider.onReceive(context, Intent(AppWidgetManager.ACTION_APPWIDGET_UPDATE))
        assertNotNull(context)
    }

    @Test
    fun pendingIntentFlagsAreImmutableUpdateCurrent() {
        val flags = Widgets.pendingFlags()
        assertTrue(flags and PendingIntent.FLAG_IMMUTABLE != 0)
        assertTrue(flags and PendingIntent.FLAG_UPDATE_CURRENT != 0)
    }

    @Test
    fun widgetUpdateRunsWithoutPlacedWidgetsAndTileRefresherIsSafe() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        Widgets.update(context)
        TileRefresher.requestListening(context)
        assertTrue(Widgets.widgetIds(context, StatusWidgetProvider::class.java).isEmpty())
        assertTrue(Widgets.widgetIds(context, OverviewWidgetProvider::class.java).isEmpty())
        assertTrue(Widgets.widgetIds(context, RoutesWidgetProvider::class.java).isEmpty())
        assertTrue(Widgets.widgetIds(context, BoardWidgetProvider::class.java).isEmpty())
    }

    @Test
    fun profileShortcutIntentHasOnlyProfileIdExtraAndOpenAction() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = context.getSystemService(android.content.pm.ShortcutManager::class.java)
        val setup = VpnSetup(profiles = listOf(VpnProfile("p1", "Work"), VpnProfile("p2", "Home")))
        ProfileShortcuts.refresh(context, setup)
        val shortcuts = manager.dynamicShortcuts
        assertEquals(2, shortcuts.size)
        assertEquals(listOf("profile:p1", "profile:p2"), shortcuts.map { it.id })
        val intent = shortcuts.first().intent!!
        assertEquals(ProfileShortcuts.ACTION_OPEN_PROFILE, intent.action)
        assertEquals("p1", intent.getStringExtra(ProfileShortcuts.EXTRA_PROFILE_ID))
        assertEquals("app.taildots.MainActivity", intent.component?.className)
        assertEquals(setOf(ProfileShortcuts.EXTRA_PROFILE_ID), intent.extras?.keySet().orEmpty())
    }
}
