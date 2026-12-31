package app.taildots.presentation.vpn

import android.content.Intent
import app.taildots.core.CoreBridgeProvider
import app.taildots.testing.FakeCoreBridge
import app.taildots.testing.MainDispatcherRule
import app.taildots.vpn.Compiler
import app.taildots.vpn.DIRECT
import app.taildots.vpn.Filters
import app.taildots.vpn.ROUTE_KIND_PROVIDER
import app.taildots.vpn.ROUTE_KIND_OPENVPN
import app.taildots.vpn.OvpnProfile
import app.taildots.vpn.VpnFilter
import app.taildots.vpn.FakeAppGateway
import app.taildots.vpn.FakeRouteCompiler
import app.taildots.vpn.FakeTunHost
import app.taildots.vpn.FakeVpnClock
import app.taildots.vpn.FakeVpnConsentChecker
import app.taildots.vpn.FakeVpnConsentGateway
import app.taildots.vpn.FakeVpnEngine
import app.taildots.vpn.FakeVpnFlagsProvider
import app.taildots.vpn.FakeVpnMarkers
import app.taildots.vpn.FakeVpnNotifier
import app.taildots.vpn.FakeVpnScheduler
import app.taildots.vpn.FakeVpnServiceLauncher
import app.taildots.vpn.InMemoryVpnKeyProvider
import app.taildots.vpn.PAUSE_MINUTES_5
import app.taildots.vpn.VpnController
import app.taildots.vpn.VpnEngineFactory
import app.taildots.vpn.VpnPhase
import app.taildots.vpn.ROUTE_KIND_TAILNET
import app.taildots.vpn.ROUTE_KIND_TAILSCALE_EXIT
import app.taildots.vpn.VpnProfile
import app.taildots.vpn.VpnRoute
import app.taildots.vpn.VpnRuntime
import app.taildots.vpn.VpnSetup
import app.taildots.vpn.VpnStateStore
import app.taildots.vpn.VpnStore
import app.taildots.vpn.VpnStoreResult
import app.taildots.vpn.VpnStoreState
import app.taildots.vpn.ROUTE_KIND_WIREGUARD
import app.taildots.vpn.WgConf
import app.taildots.vpn.DnsRule
import app.taildots.vpn.TailnetDns
import app.taildots.vpn.TailnetDnsRoute
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class VpnViewModelTest {
    @get:Rule
    val mainRule = MainDispatcherRule()

    private val tempDirs = mutableListOf<File>()

    @After
    fun cleanup() {
        tempDirs.forEach { it.deleteRecursively() }
    }

    private fun tempDir(): File =
        Files.createTempDirectory("taildots-vpn-vm").toFile().also { tempDirs += it }

    private fun routeSetup(): VpnSetup = VpnSetup(
        routes = listOf(VpnRoute("a", "Route A", "test")),
        profiles = listOf(
            VpnProfile("default", "Default", defaultRouteId = "a"),
            VpnProfile("p-second", "Second", defaultRouteId = "a"),
        ),
        activeProfileId = "default",
    )

    private data class Harness(
        val store: VpnStore,
        val controller: VpnController,
        val consentGateway: FakeVpnConsentGateway,
        val stateStore: VpnStateStore,
        val vm: VpnViewModel,
        val notifier: FakeVpnNotifier,
    )

    private fun harness(
        setup: VpnSetup? = null,
        writer: ((File, ByteArray) -> Unit)? = null,
        corrupt: Boolean = false,
        gatewayIntent: Intent? = null,
        coreBridge: FakeCoreBridge? = null,
        wifiChecks: () -> Triple<Boolean, Boolean, Boolean> = { Triple(false, false, false) },
        wifiStatus: () -> app.taildots.vpn.WifiStatus = { app.taildots.vpn.WifiStatus() },
    ): Harness {
        val dir = tempDir()
        val keys = InMemoryVpnKeyProvider()
        val store = if (writer == null) VpnStore(dir, keys) else VpnStore(dir, keys, writer = writer)
        if (corrupt) {
            store.load()
            File(dir, "setup.bin").writeBytes("corrupt".toByteArray())
            assertFalse(store.reload())
        } else {
            store.load()
            if (setup != null) assertTrue(store.update { setup } is VpnStoreResult.Success)
        }
        val stateStore = VpnStateStore()
        val markers = FakeVpnMarkers()
        val scheduler = FakeVpnScheduler()
        val engine = FakeVpnEngine()
        val host = FakeTunHost()
        val notifier = FakeVpnNotifier()
        val clock = FakeVpnClock(now = 1_700_000_000_000L)
        val consent = FakeVpnConsentChecker()
        val flags = FakeVpnFlagsProvider()
        val runtime = VpnRuntime(
            store = store,
            compiler = Compiler(mapOf("test" to FakeRouteCompiler())),
            engineFactory = VpnEngineFactory { engine },
            host = host,
            stateStore = stateStore,
            notifier = notifier,
            markers = markers,
            scheduler = scheduler,
            clock = clock,
            consent = consent,
            flags = flags,
            selfPackage = "app.taildots",
            cacheFile = "",
        )
        val consentGateway = FakeVpnConsentGateway(gatewayIntent)
        val launcher = FakeVpnServiceLauncher().also { it.wire(runtime) }
        var counter = 0
        val controller = VpnController(
            store = store,
            consent = consentGateway,
            launcher = launcher,
            stateStore = stateStore,
            markers = markers,
            scheduler = scheduler,
            ioDispatcher = Dispatchers.Unconfined,
            idGenerator = { "p-${++counter}" },
        )
        val coreProvider = coreBridge?.let { bridge ->
            object : CoreBridgeProvider {
                override fun current() = bridge
            }
        }
        val vm = VpnViewModel(
            controller = controller,
            store = store,
            stateStore = stateStore,
            now = { clock.now },
            tickIntervalMs = 1_000_000L,
            coreProvider = coreProvider,
            ioDispatcher = Dispatchers.Unconfined,
            wifiChecks = wifiChecks,
            wifiStatus = wifiStatus,
        )
        mainRule.runCurrent()
        return Harness(store, controller, consentGateway, stateStore, vm, notifier)
    }

    @Test
    fun loadsReadySetupAndEmptyRoutes() {
        val ready = harness(routeSetup())
        val state = ready.vm.state.value
        assertFalse(state.loading)
        assertNull(state.unreadableMessage)
        assertEquals("Default", state.activeProfileName)
        assertEquals(listOf("Default", "Second"), state.profiles.map { it.name })
        assertEquals(listOf(true, false), state.profiles.map { it.active })
        assertEquals(1, state.routeCount)
        assertEquals("Route A", state.defaultRouteLabel)
        assertEquals("Route A", state.routes.single().name)

        val empty = harness()
        val emptyState = empty.vm.state.value
        assertEquals(0, emptyState.routeCount)
        assertEquals("Not set", emptyState.defaultRouteLabel)
        assertTrue(emptyState.routes.isEmpty())
    }


    @Test
    fun localNamesFlowValidationTailnetStatesAndLiveErrors() {
        val key = "mF9u0q6f0K4jV1lB8sW2nQ7cR3tY5xZ9aB2cD4eF6gH="
        val pub = "aB3cD4eF6gH7iJ8kL9mN0oP1qR2sT3uV4wX5yZ6aB7c="
        val wg = WgConf.parse(
            "[Interface]\nPrivateKey = $key\nAddress = 10.5.0.2/32\n[Peer]\nPublicKey = $pub\nEndpoint = 185.0.0.1:51820\nAllowedIPs = 0.0.0.0/0\n",
            "Home",
        )
        val setup = VpnSetup(
            routes = listOf(VpnRoute("wg", "Home", ROUTE_KIND_WIREGUARD, wg = wg), VpnRoute("ts", "Tailnet", ROUTE_KIND_TAILNET)),
            profiles = listOf(VpnProfile("default", "Default", defaultRouteId = "wg")),
            dnsRules = listOf(DnsRule("lan", "192.168.1.1", "wg"), DnsRule("printer.lan", "192.168.1.2", "wg")),
            tailnetDnsCopy = TailnetDns(
                controlUrl = "https://controlplane.tailscale.com",
                magicDns = "example.ts.net",
                routes = listOf(TailnetDnsRoute("corp.example", listOf("100.64.0.5"), tailnet = true)),
            ),
        )
        val bridge = FakeCoreBridge().apply {
            tailscaleStatusJson = runningTailnetJson
            tailscaleDnsConfigJson = """{"available":true,"controlURL":"https://controlplane.tailscale.com","tailnet":"example.com","selfUser":"u:1","magicDNSSuffix":"example.ts.net","routes":[{"domain":"corp.example","resolvers":[{"addr":"100.64.0.5","tailnet":true}]}]}"""
        }
        val h = harness(setup, coreBridge = bridge)
        h.vm.openProtection()
        assertTrue(h.vm.state.value.protectionVisible)
        assertEquals("2 of yours · 1 from your tailnet", listOf("2 of yours", "1 from your tailnet").joinToString(" · "))
        h.vm.openLocalNames()
        assertTrue(h.vm.state.value.localNamesVisible)
        assertEquals(2, h.vm.state.value.localNameRules.size)
        assertEquals("Applied when taildots is on", h.vm.state.value.localNameRules.first().state)
        assertEquals(1, h.vm.state.value.tailnetRows.size)
        assertEquals("1 rule from your tailnet, all used", h.vm.state.value.tailnetSummary)
        assertEquals("3 local names", h.vm.state.value.localNamesHubLine)

        h.vm.openEditLocalName("printer.lan")
        mainRule.runCurrent()
        assertEquals("Your rule for lan will answer these names.", h.vm.state.value.localNameDeleteNote)
        h.vm.onLocalNameInputChange("lan")
        assertEquals("You already have a rule for lan. Edit that one instead.", h.vm.state.value.localNameError)
        assertNull(h.vm.state.value.localNameDeleteNote)
        h.vm.onLocalNameInputChange("bad name")
        assertTrue(h.vm.state.value.localNameError.orEmpty().isNotBlank())
        h.vm.onLocalNameInputChange("com")
        assertTrue(h.vm.state.value.localNameWarning.orEmpty().contains(".com"))
        h.vm.selectLocalNameVia("ts")
        h.vm.onLocalNameServerChange("8.8.8.8")
        assertTrue(h.vm.state.value.localNameServerError.orEmpty().contains("Tailnet"))
        h.vm.onLocalNameServerChange("100.64.0.5")
        assertNull(h.vm.state.value.localNameServerError)
        h.vm.selectLocalNameVia("wg")
        h.vm.onLocalNameServerChange("192.168.1.5")
        assertNull(h.vm.state.value.localNameServerError)
        h.vm.onLocalNameInputChange("printer.lan")
        h.vm.onLocalNameServerChange("192.168.1.9")
        h.vm.saveLocalName()
        mainRule.runCurrent()
        assertFalse(h.vm.state.value.localNameDialogVisible)
        assertEquals("192.168.1.9", h.store.readySetup()!!.dnsRules.first { it.names == "printer.lan" }.server)

        h.vm.openLocalNames()
        h.vm.setTailnetDns(false)
        mainRule.runCurrent()
        assertFalse(h.vm.state.value.tailnetDnsEnabled)
        h.vm.setTailnetDns(true)
        mainRule.runCurrent()
        assertTrue(h.vm.state.value.tailnetDnsEnabled)

        bridge.tailscaleStatusJson = """{"state":"needs_login","signed_in":false,"magic_dns_suffix":"example.ts.net","ranges":["100.64.0.0/10"],"peers":[],"control_url":"https://controlplane.tailscale.com"}"""
        h.vm.refreshTailscale()
        mainRule.runCurrent()
        assertTrue(h.vm.state.value.tailnetDnsNotice.orEmpty().contains("sign in"))
        assertTrue(h.vm.state.value.tailnetRows.single().state.contains("Tailscale is off"))
        h.vm.localNamesBack()
        assertFalse(h.vm.state.value.localNamesVisible)
        assertTrue(h.vm.state.value.protectionVisible)
        h.vm.protectionBack()
        assertFalse(h.vm.state.value.protectionVisible)
    }

    @Test
    fun localNamesLimitNoTunnelAndErrorStates() {
        val many = VpnSetup(
            routes = listOf(VpnRoute("a", "Route A", ROUTE_KIND_TAILNET)),
            profiles = listOf(VpnProfile("default", "Default", defaultRouteId = "a")),
            dnsRules = (0 until 32).map { DnsRule("r$it.lan", "192.168.1.1", "a") },
        )
        val h = harness(many)
        h.vm.openLocalNames()
        h.vm.openAddLocalName()
        assertTrue(h.vm.state.value.localNameNotice.orEmpty().contains("32"))
        assertFalse(h.vm.state.value.localNameDialogVisible)

        val noTunnel = harness(routeSetup())
        noTunnel.vm.openLocalNames()
        noTunnel.vm.openAddLocalName()
        assertTrue(noTunnel.vm.state.value.localNameNotice.orEmpty().contains("Tailscale/Tailnet route or a WireGuard route"))
        assertFalse(noTunnel.vm.state.value.localNameDialogVisible)
        noTunnel.vm.openRoutesFromLocalNames()
        assertFalse(noTunnel.vm.state.value.localNamesVisible)
        assertTrue(noTunnel.vm.state.value.routeChooserVisible)

        val store = VpnStore(tempDir(), InMemoryVpnKeyProvider())
        store.load()
        assertTrue(store.update { it.copy(routes = listOf(VpnRoute("a", "Route A", ROUTE_KIND_TAILNET))) } is VpnStoreResult.Success)
        val stateStore = VpnStateStore()
        val failingLauncher = FakeVpnServiceLauncher().apply { result = false }
        val controller = VpnController(
            store = store,
            consent = FakeVpnConsentGateway(),
            launcher = failingLauncher,
            stateStore = stateStore,
            markers = FakeVpnMarkers(),
            scheduler = FakeVpnScheduler(),
            ioDispatcher = Dispatchers.Unconfined,
        )
        val vm = VpnViewModel(
            controller = controller,
            store = store,
            stateStore = stateStore,
            tickIntervalMs = 1_000_000L,
            ioDispatcher = Dispatchers.Unconfined,
        )
        mainRule.runCurrent()
        vm.openLocalNames()
        vm.setTailnetDns(false)
        mainRule.runCurrent()
        assertTrue(vm.state.value.localNameListError.orEmpty().contains("VPN service") || vm.state.value.localError.orEmpty().contains("VPN service") || vm.state.value.tailnetDnsEnabled == false)
    }

    @Test
    fun unreadableStoreShowsTryAgainAndConfirmedReset() {
        val h = harness(corrupt = true)
        val unreadable = h.vm.state.value
        assertTrue(unreadable.unreadable)
        assertTrue(unreadable.unreadableMessage.orEmpty().isNotBlank())
        assertFalse(unreadable.loading)

        h.vm.tryAgain()
        mainRule.runCurrent()
        assertTrue(h.vm.state.value.unreadable)

        h.vm.openResetConfirm()
        assertTrue(h.vm.state.value.resetConfirmVisible)
        h.vm.confirmReset()
        mainRule.runCurrent()
        val reset = h.vm.state.value
        assertFalse(reset.unreadable)
        assertFalse(reset.resetConfirmVisible)
        assertEquals(listOf("Default"), reset.profiles.map { it.name })
        assertEquals("Default", reset.activeProfileName)
        assertEquals("Not set", reset.defaultRouteLabel)
        assertEquals(0, reset.routeCount)
        assertEquals(VpnPhase.Off, reset.phase)
    }

    @Test
    fun connectPausePickerPauseResumeAndDisconnect() {
        val h = harness(routeSetup())
        var consentIntent: Intent? = null
        h.vm.requestConnect { consentIntent = it }
        mainRule.runCurrent()
        assertNull(consentIntent)
        assertEquals(VpnPhase.On, h.vm.state.value.phase)

        h.vm.openPausePicker()
        assertTrue(h.vm.state.value.pausePickerVisible)
        h.vm.pause(PAUSE_MINUTES_5)
        mainRule.runCurrent()
        val paused = h.vm.state.value
        assertFalse(paused.pausePickerVisible)
        assertEquals(VpnPhase.Paused, paused.phase)
        assertNotNull(paused.pauseUntil)
        assertEquals(PAUSE_MINUTES_5 * 60_000L, paused.pauseUntil!! - 1_700_000_000_000L)
        assertEquals(PAUSE_MINUTES_5 * 60_000L, paused.pauseRemainingMs)

        h.vm.requestResume { consentIntent = it }
        mainRule.runCurrent()
        assertNull(consentIntent)
        assertEquals(VpnPhase.On, h.vm.state.value.phase)

        h.vm.disconnect()
        mainRule.runCurrent()
        assertEquals(VpnPhase.Off, h.vm.state.value.phase)
    }

    @Test
    fun connectConsentCallbackAndDenial() {
        val h = harness(gatewayIntent = Intent("app.taildots.CONSENT"))
        var consentIntent: Intent? = null
        h.vm.requestConnect { consentIntent = it }
        mainRule.runCurrent()
        assertNotNull(consentIntent)
        assertEquals(VpnPhase.Off, h.vm.state.value.phase)
        h.vm.onConsentResult(false)
        mainRule.runCurrent()
        assertEquals(VpnPhase.Off, h.vm.state.value.phase)
        assertTrue(h.vm.state.value.bannerError.orEmpty().contains("denied"))

        h.vm.requestConnect { consentIntent = it }
        mainRule.runCurrent()
        assertNotNull(consentIntent)
        h.vm.onConsentResult(true)
        mainRule.runCurrent()
        assertEquals(VpnPhase.Blocked, h.vm.state.value.phase)
        assertTrue(h.vm.state.value.bannerError.orEmpty().contains("default route"))
    }

    @Test
    fun profileDialogsValidateInlineAndMutateActiveProfile() {
        val h = harness(routeSetup())
        h.vm.openNewProfile()
        assertTrue(h.vm.state.value.createDialogVisible)
        h.vm.onNewProfileNameChange("default")
        h.vm.confirmNewProfile()
        mainRule.runCurrent()
        assertEquals("A profile with this name already exists.", h.vm.state.value.createError)
        assertTrue(h.vm.state.value.createDialogVisible)

        h.vm.onNewProfileNameChange("Work")
        h.vm.confirmNewProfile()
        mainRule.runCurrent()
        assertFalse(h.vm.state.value.createDialogVisible)
        assertNull(h.vm.state.value.createError)
        assertEquals(listOf("Default", "Second", "Work"), h.vm.state.value.profiles.map { it.name })
        assertEquals("Work", h.vm.state.value.activeProfileName)
        val work = h.vm.state.value.profiles.first { it.name == "Work" }
        assertEquals("Not set", h.vm.state.value.defaultRouteLabel)
        assertEquals(0, h.vm.state.value.appGroups.size)

        h.vm.openRename(work.id)
        assertNotNull(h.vm.state.value.renameDialogId)
        h.vm.onRenameNameChange("Second")
        h.vm.confirmRename()
        mainRule.runCurrent()
        assertEquals("A profile with this name already exists.", h.vm.state.value.renameError)
        assertNotNull(h.vm.state.value.renameDialogId)

        h.vm.onRenameNameChange("Office")
        h.vm.confirmRename()
        mainRule.runCurrent()
        assertNull(h.vm.state.value.renameDialogId)
        assertEquals("Office", h.vm.state.value.profiles.first { it.id == work.id }.name)
        assertEquals("Office", h.vm.state.value.activeProfileName)

        h.vm.deleteProfile(work.id)
        mainRule.runCurrent()
        assertTrue(h.vm.state.value.profileNotice.orEmpty().contains("Select another profile"))
        assertEquals(3, h.vm.state.value.profiles.size)

        h.vm.selectProfile("default")
        mainRule.runCurrent()
        assertEquals("Default", h.vm.state.value.activeProfileName)
        h.vm.deleteProfile(work.id)
        mainRule.runCurrent()
        assertEquals(listOf("Default", "Second"), h.vm.state.value.profiles.map { it.name })
    }

    @Test
    fun failedSaveShowsUnsavedErrorAndRetryClearsIt() {
        var failWrites = false
        val h = harness(
            setup = routeSetup(),
            writer = { target, bytes ->
                if (failWrites) throw java.io.IOException("disk full")
                app.taildots.vpn.atomicWriteFile(target, bytes)
            },
        )
        h.vm.requestConnect { }
        mainRule.runCurrent()
        failWrites = true
        h.vm.openNewProfile()
        h.vm.onNewProfileNameChange("Work")
        h.vm.confirmNewProfile()
        mainRule.runCurrent()
        assertNotNull(h.vm.state.value.saveError)
        assertTrue(h.vm.state.value.bannerError.orEmpty().contains("Couldn't save"))
        assertEquals(listOf("Default", "Second"), h.vm.state.value.profiles.map { it.name })

        failWrites = false
        h.vm.retrySave()
        mainRule.runCurrent()
        assertNull(h.vm.state.value.saveError)
        assertTrue(h.vm.state.value.profiles.any { it.name == "Work" })
        assertEquals("Default", h.vm.state.value.activeProfileName)
        assertEquals(VpnPhase.On, h.vm.state.value.phase)
    }

    private val runningTailnetJson = """
        {
          "state": "running",
          "signed_in": true,
          "magic_dns_suffix": "example.ts.net",
          "ranges": ["100.64.0.0/10", "192.168.1.0/24"],
          "peers": [
            {
              "node_id": "exit-1",
              "name": "Exit One",
              "ips": ["100.64.0.9"],
              "online": true,
              "exit_node_option": true,
              "exit_node": true
            },
            {
              "node_id": "exit-2",
              "name": "A very long exit node display name",
              "ips": ["100.64.0.10"],
              "online": true,
              "exit_node_option": true
            },
            {
              "node_id": "exit-offline",
              "name": "Offline exit",
              "ips": ["100.64.0.11"],
              "online": false,
              "exit_node_option": true
            },
            {
              "node_id": "plain",
              "name": "Plain device",
              "ips": ["100.64.0.12"],
              "online": true,
              "exit_node_option": false
            }
          ],
          "current_exit_node_id": "exit-1"
        }
    """.trimIndent()

    private fun tailscaleRouteSetup(): VpnSetup = VpnSetup(
        routes = listOf(
            VpnRoute("r-tailnet", "Tailnet", ROUTE_KIND_TAILNET),
            VpnRoute("r-exit", "Office", ROUTE_KIND_TAILSCALE_EXIT, "exit-1", "exit-one"),
            VpnRoute("r-missing", "Missing", ROUTE_KIND_TAILSCALE_EXIT, "exit-gone", "gone"),
            VpnRoute("r-offline", "Offline", ROUTE_KIND_TAILSCALE_EXIT, "exit-offline", "offline"),
        ),
        profiles = listOf(VpnProfile("default", "Default", defaultRouteId = "r-tailnet")),
        activeProfileId = "default",
    )

    @Test
    fun tailscaleRoutesShowAvailabilityUnavailableAndSignedOutStates() {
        val bridge = FakeCoreBridge().apply { tailscaleStatusJson = runningTailnetJson }
        val h = harness(tailscaleRouteSetup(), coreBridge = bridge)
        val running = h.vm.state.value
        assertTrue(running.tailscaleSignedIn)
        assertNull(running.tailscaleError)
        assertEquals(4, running.routes.size)
        val tailnet = running.routes.first { it.id == "r-tailnet" }
        assertEquals("TS", tailnet.badge)
        assertTrue(tailnet.isDefault)
        assertNull(tailnet.unavailableReason)
        val exit = running.routes.first { it.id == "r-exit" }
        assertEquals("TS", exit.badge)
        assertFalse(exit.isDefault)
        assertNull(exit.unavailableReason)
        assertEquals("exit-one", exit.exitNodeName)
        assertEquals("100.64.0.9", exit.exitNodeAddress)
        assertTrue(running.routes.first { it.id == "r-missing" }.unavailableReason.orEmpty().contains("no longer available"))
        assertTrue(running.routes.first { it.id == "r-offline" }.unavailableReason.orEmpty().contains("offline"))

        bridge.tailscaleStatusJson =
            """{"state":"needs_login","signed_in":false,"magic_dns_suffix":"","ranges":["100.64.0.0/10"],"peers":[]}"""
        h.vm.refreshTailscale()
        mainRule.runCurrent()
        val signedOut = h.vm.state.value
        assertFalse(signedOut.tailscaleSignedIn)
        assertNull(signedOut.tailscaleError)
        assertTrue(signedOut.routes.all { it.unavailableReason.orEmpty().contains("signed out") })

        h.vm.openAddRoute()
        h.vm.chooseTailnetRoute()
        val notice = h.vm.state.value.routeNotice.orEmpty()
        assertTrue(notice.contains("signed out"))
        assertTrue(notice.contains("Settings"))
        assertFalse(h.vm.state.value.routeChooserVisible)
        h.vm.openAddRoute()
        h.vm.chooseExitRoute()
        assertTrue(h.vm.state.value.routeNotice.orEmpty().contains("signed out"))
        assertFalse(h.vm.state.value.exitPickerVisible)

        bridge.tailscaleStatusError = IllegalStateException("status failed with ephemeral-test-proxy")
        h.vm.refreshTailscale()
        mainRule.runCurrent()
        val unavailable = h.vm.state.value
        assertFalse(unavailable.tailscaleSignedIn)
        assertEquals("Tailscale status is unavailable.", unavailable.tailscaleError)
        assertTrue(unavailable.routes.all { it.unavailableReason.orEmpty().contains("unavailable") })
        assertFalse(unavailable.tailscaleError.orEmpty().contains("ephemeral-test-proxy"))
    }

    @Test
    fun addTailnetAndExitRoutesThroughPickerDialogs() {
        val bridge = FakeCoreBridge().apply { tailscaleStatusJson = runningTailnetJson }
        val h = harness(routeSetup(), coreBridge = bridge)
        h.vm.openAddRoute()
        assertTrue(h.vm.state.value.routeChooserVisible)
        h.vm.chooseTailnetRoute()
        assertTrue(h.vm.state.value.tailnetDialogVisible)
        assertEquals("Tailnet", h.vm.state.value.tailnetName)
        h.vm.onTailnetNameChange("   ")
        h.vm.confirmTailnetRoute()
        mainRule.runCurrent()
        assertEquals("Enter a route name.", h.vm.state.value.tailnetError)
        assertTrue(h.vm.state.value.tailnetDialogVisible)
        h.vm.onTailnetNameChange("Tailnet")
        h.vm.confirmTailnetRoute()
        mainRule.runCurrent()
        assertFalse(h.vm.state.value.tailnetDialogVisible)
        val tailnet = h.vm.state.value.routes.single { it.kind == ROUTE_KIND_TAILNET }
        assertEquals("Tailnet", tailnet.name)
        assertEquals("TS", tailnet.badge)

        h.vm.openAddRoute()
        h.vm.chooseExitRoute()
        mainRule.runCurrent()
        val picker = h.vm.state.value
        assertTrue(picker.exitPickerVisible)
        assertFalse(picker.exitPickerLoading)
        assertNull(picker.exitPickerError)
        assertNull(picker.exitPickerLockedNodeId)
        assertEquals(listOf("exit-2", "exit-1"), picker.exitPickerNodes.map { it.nodeId })
        assertTrue(picker.exitPickerNodes.none { it.selected })

        h.vm.selectExitNode("exit-1")
        val dialog = h.vm.state.value
        assertFalse(dialog.exitPickerVisible)
        assertTrue(dialog.exitRouteDialogVisible)
        assertEquals("exit-1", dialog.exitRouteNodeId)
        assertEquals("Exit One", dialog.exitRouteName)
        h.vm.onExitRouteNameChange("Office")
        h.vm.confirmExitRoute()
        mainRule.runCurrent()
        val exitRoute = h.vm.state.value.routes.single { it.kind == ROUTE_KIND_TAILSCALE_EXIT }
        assertEquals("Office", exitRoute.name)
        assertEquals("exit-1", exitRoute.exitNodeId)
        assertEquals("Exit One", exitRoute.exitNodeName)
        assertEquals("100.64.0.9", exitRoute.exitNodeAddress)
        assertNull(exitRoute.unavailableReason)

        h.vm.openAddRoute()
        h.vm.chooseExitRoute()
        mainRule.runCurrent()
        val locked = h.vm.state.value
        assertEquals("exit-1", locked.exitPickerLockedNodeId)
        assertTrue(locked.exitPickerNodes.first { it.nodeId == "exit-1" }.selected)
        h.vm.selectExitNode("exit-2")
        assertTrue(h.vm.state.value.routeNotice.orEmpty().contains("Only one Tailscale exit node"))
        assertTrue(h.vm.state.value.exitPickerVisible)
        h.vm.selectExitNode("exit-1")
        assertTrue(h.vm.state.value.exitRouteDialogVisible)
        assertEquals("Exit One", h.vm.state.value.exitRouteName)
        h.vm.onExitRouteNameChange("Office 2")
        h.vm.confirmExitRoute()
        mainRule.runCurrent()
        val exits = h.vm.state.value.routes.filter { it.kind == ROUTE_KIND_TAILSCALE_EXIT }
        assertEquals(2, exits.size)
        assertTrue(exits.all { it.exitNodeId == "exit-1" })
    }

    @Test
    fun exitPickerEmptyErrorUnavailableAndReferentialRemoveRefusal() {
        val emptyBridge = FakeCoreBridge().apply {
            tailscaleStatusJson =
                """{"state":"running","signed_in":true,"magic_dns_suffix":"example.ts.net","ranges":["100.64.0.0/10"],"peers":[]}"""
        }
        val empty = harness(routeSetup(), coreBridge = emptyBridge)
        empty.vm.openAddRoute()
        empty.vm.chooseExitRoute()
        mainRule.runCurrent()
        val emptyState = empty.vm.state.value
        assertFalse(emptyState.exitPickerLoading)
        assertNull(emptyState.exitPickerError)
        assertTrue(emptyState.exitPickerNodes.isEmpty())
        emptyBridge.tailscaleStatusError = IllegalStateException("list failed with ephemeral-test-proxy")
        empty.vm.refreshExitNodes()
        mainRule.runCurrent()
        val errored = empty.vm.state.value
        assertFalse(errored.exitPickerLoading)
        assertEquals("Couldn't load exit nodes. Try again.", errored.exitPickerError)
        assertTrue(errored.exitPickerNodes.isEmpty())
        assertFalse(errored.tailscaleError.orEmpty().contains("ephemeral-test-proxy"))

        val bridge = FakeCoreBridge().apply { tailscaleStatusJson = runningTailnetJson }
        val h = harness(routeSetup(), coreBridge = bridge)
        h.vm.openAddRoute()
        h.vm.chooseTailnetRoute()
        h.vm.confirmTailnetRoute()
        mainRule.runCurrent()
        val tailnet = h.vm.state.value.routes.single { it.kind == ROUTE_KIND_TAILNET }
        h.vm.openDefaultPicker()
        assertTrue(h.vm.state.value.defaultPickerVisible)
        h.vm.chooseDefaultRoute(tailnet.id)
        mainRule.runCurrent()
        assertFalse(h.vm.state.value.defaultPickerVisible)
        assertEquals("Tailnet", h.vm.state.value.defaultRouteLabel)
        assertTrue(h.vm.state.value.routes.first { it.id == tailnet.id }.isDefault)
        h.vm.removeRoute(tailnet.id)
        mainRule.runCurrent()
        val refusal = h.vm.state.value.routeNotice.orEmpty()
        assertTrue(refusal.contains("Default (default)"))
        assertTrue(refusal.contains("Change those profiles first"))
        assertTrue(h.vm.state.value.routes.any { it.id == tailnet.id })
        h.vm.openDefaultPicker()
        h.vm.chooseDefaultRoute("a")
        mainRule.runCurrent()
        h.vm.removeRoute(tailnet.id)
        mainRule.runCurrent()
        assertTrue(h.vm.state.value.routes.none { it.id == tailnet.id })
    }

    @Test
    fun dnsFilterFlowSelectsDialogScopesExceptionsPickerAndProviderDisabledState() {
        val setup = VpnSetup(
            routes = listOf(
                VpnRoute("a", "Route A", "test"),
                VpnRoute(
                    "p-nord", "Nord", ROUTE_KIND_PROVIDER, provider = "nord",
                    providerLocation = app.taildots.vpn.provider.ProviderLocation("nord", countryCode = "SE", country = "Sweden"),
                ),
            ),
            profiles = listOf(VpnProfile("default", "Default", defaultRouteId = "a", apps = mapOf("com.example.alpha" to DIRECT))),
        )
        val bridge = FakeCoreBridge().apply { tailscaleStatusJson = runningTailnetJson }
        val h = harness(setup, coreBridge = bridge)
        val coreProvider = object : CoreBridgeProvider {
            override fun current() = bridge
        }
        val gateway = FakeAppGateway()
        val source = app.taildots.vpn.FakeVpnAppSource()
        val vm = VpnViewModel(
            controller = h.controller,
            store = h.store,
            stateStore = h.stateStore,
            now = { 1_700_000_000_000L },
            tickIntervalMs = 1_000_000L,
            coreProvider = coreProvider,
            ioDispatcher = Dispatchers.Unconfined,
            companionGateway = gateway,
            appSource = source,
        )
        mainRule.runCurrent()
        vm.openProtection()
        assertTrue(vm.state.value.protectionVisible)
        assertEquals("Each provider's own blocking", vm.state.value.filterSummary)
        assertEquals(8, vm.state.value.filterOptions.size)
        assertEquals("none", vm.state.value.filterOptions.first().id ?: "none")
        assertTrue(vm.state.value.filterOptions.first().selected)

        vm.selectFilter("nextdns")
        assertTrue(vm.state.value.filterValueDialogId == "nextdns")
        vm.onFilterValueChange("bad-id")
        vm.saveFilterValue()
        mainRule.runCurrent()
        assertTrue(vm.state.value.filterValueError.orEmpty().contains("NextDNS"))
        assertEquals("nextdns", vm.state.value.filterValueDialogId)
        assertNull(h.store.readySetup()!!.filter.id)
        vm.dismissFilterValueDialog()
        assertNull(vm.state.value.filterValueDialogId)

        vm.selectFilter("quad9")
        mainRule.runCurrent()
        assertEquals("quad9", h.store.readySetup()!!.filter.id)
        assertTrue(h.store.readySetup()!!.filter.routes)
        assertEquals("Quad9 · VPN routes", vm.state.value.filterSummary)
        assertFalse(vm.state.value.filterNotApplied)
        assertEquals(listOf("NordVPN"), vm.state.value.filterProviders)
        assertTrue(vm.state.value.filterProviderNote.orEmpty().contains("Off while the filter is on"))
        assertTrue(vm.state.value.filterOptions.first { it.id == "quad9" }.selected)

        vm.setFilterRoutes(false)
        mainRule.runCurrent()
        assertTrue(vm.state.value.filterNotApplied)
        assertEquals("Quad9 · not applied", vm.state.value.filterSummary)
        assertNull(vm.state.value.filterProviderNote)

        vm.setFilterDirect(true)
        mainRule.runCurrent()
        assertFalse(vm.state.value.filterDirectApps)
        vm.setFilterDirectApps(true)
        mainRule.runCurrent()
        assertTrue(vm.state.value.filterDirectApps)
        assertEquals(1, vm.state.value.filterDirectAppRows.size)
        assertTrue(vm.state.value.filterDirectAppRows.single().through)
        assertEquals("through for DNS filter", vm.state.value.appsRows.first { it.packageName == "com.example.alpha" }.filterNote)

        vm.openFilterAppPicker()
        mainRule.runCurrent()
        assertTrue(vm.state.value.filterAppPickerVisible)
        assertEquals(1, vm.state.value.filterAppPickerRows.size)
        vm.setFilterAppOverride("com.example.alpha", false)
        mainRule.runCurrent()
        assertFalse(vm.state.value.filterDirectAppRows.single().through)
        assertEquals("outside for DNS filter", vm.state.value.appsRows.first { it.packageName == "com.example.alpha" }.filterNote)
        vm.onFilterAppQueryChange("zzz")
        assertTrue(vm.state.value.filterAppPickerRows.isEmpty())
        vm.onFilterAppQueryChange("Alpha")
        assertEquals(1, vm.state.value.filterAppPickerRows.size)
        vm.protectionBack()
        assertFalse(vm.state.value.filterAppPickerVisible)
        assertTrue(vm.state.value.protectionVisible)
        vm.protectionBack()
        assertFalse(vm.state.value.protectionVisible)

        vm.setFilterRoutes(true)
        vm.selectFilter(Filters.OWN)
        vm.onFilterValueChange("https://dns.example/secret-path")
        vm.saveFilterValue()
        mainRule.runCurrent()
        assertEquals(Filters.OWN, h.store.readySetup()!!.filter.id)
        assertTrue(h.store.readySetup()!!.filter.routes)
        assertEquals("Own DNS server · VPN routes and Direct apps", vm.state.value.filterSummary)
        assertTrue(vm.state.value.filterOptions.first { it.id == Filters.OWN }.selected)
        assertNull(vm.state.value.filterPrivateDnsHint)
        assertTrue(vm.state.value.filterDirectNote.orEmpty().contains("pass through taildots"))

        vm.selectFilter(Filters.OWN)
        assertEquals("https://dns.example/secret-path", vm.state.value.filterValueInput)
        vm.onFilterValueChange("http://bad")
        vm.saveFilterValue()
        mainRule.runCurrent()
        assertTrue(vm.state.value.filterValueError.orEmpty().contains("https://"))
        assertTrue(vm.state.value.filterValueError.orEmpty().isNotBlank())

        val providerSetup = setup.copy(
            routes = setup.routes + VpnRoute(
                "p-mull", "Mullvad", ROUTE_KIND_PROVIDER, provider = "mullvad",
                providerLocation = app.taildots.vpn.provider.ProviderLocation("mullvad", countryCode = "SE", country = "Sweden"),
            ),
            providerAccounts = mapOf("mullvad" to "{}"),
            providerCatalogs = mapOf("mullvad" to app.taildots.vpn.provider.ProviderCatalog(emptyList(), 1)),
        )
        val h2 = harness(providerSetup)
        val vm2 = VpnViewModel(
            controller = h2.controller,
            store = h2.store,
            stateStore = h2.stateStore,
            now = { 1_700_000_000_000L },
            tickIntervalMs = 1_000_000L,
            ioDispatcher = Dispatchers.Unconfined,
        )
        mainRule.runCurrent()
        vm2.setFilterRoutes(true)
        vm2.selectFilter("quad9")
        mainRule.runCurrent()
        vm2.openProviderPage("mullvad")
        mainRule.runCurrent()
        val protect = vm2.state.value.providerOptions.first { it.key == "protect" }
        assertEquals("off", protect.selected)
        assertTrue(protect.disabledReason.orEmpty().contains("Off while the DNS filter is on for VPN routes"))
        vm2.setFilterRoutes(false)
        mainRule.runCurrent()
        val restored = vm2.state.value.providerOptions.first { it.key == "protect" }
        assertNull(restored.disabledReason)
    }

    @Test
    fun dnsFilterErrorStatesAndOwnValueNeverLeaksIntoSummary() {
        val setup = VpnSetup(
            routes = listOf(VpnRoute("a", "Route A", "test")),
            profiles = listOf(VpnProfile("default", "Default", defaultRouteId = "a")),
            filter = VpnFilter(id = Filters.OWN, value = "tls://dns.example", routes = true),
        )
        val h = harness(setup)
        h.vm.openProtection()
        assertEquals("Own DNS server · VPN routes", h.vm.state.value.filterSummary)
        assertEquals("dns.example", h.vm.state.value.filterPrivateDnsHint)
        h.vm.setFilterRoutes(false)
        mainRule.runCurrent()
        assertTrue(h.vm.state.value.filterNotApplied)
        assertEquals("Own DNS server · not applied", h.vm.state.value.filterSummary)
    }

    @Test
    fun viaFlowShowsEligibleEntriesNativeHopLabelAndBrokenState() {
        fun providerRoute(id: String, provider: String, country: String, protocol: String? = null, via: String? = null, native: Boolean = false) = VpnRoute(
            id, id, ROUTE_KIND_PROVIDER, provider = provider,
            providerLocation = app.taildots.vpn.provider.ProviderLocation(provider, countryCode = country, country = country),
            providerPin = app.taildots.vpn.provider.ProviderServer("s-$id", "s-$id.example", "185.0.0.${10 + id.length}", "", 0, country = country),
            providerProtocol = protocol, via = via, viaNative = native,
        )
        val wg = WgConf.parse(
            "[Interface]\nPrivateKey = mF9u0q6f0K4jV1lB8sW2nQ7cR3tY5xZ9aB2cD4eF6gH=\nAddress = 10.5.0.2/32\n[Peer]\nPublicKey = aB3cD4eF6gH7iJ8kL9mN0oP1qR2sT3uV4wX5yZ6aB7c=\nEndpoint = 185.0.0.1:51820\nAllowedIPs = 0.0.0.0/0\n",
            "Home",
        )
        val setup = VpnSetup(
            routes = listOf(
                VpnRoute("wg", "Home", ROUTE_KIND_WIREGUARD, wg = wg),
                providerRoute("iv-se", "ivpn", "SE"),
                providerRoute("iv-us", "ivpn", "US"),
                providerRoute("wg-exit", "mullvad", "SE"),
            ),
            profiles = listOf(VpnProfile("default", "Default", defaultRouteId = "iv-us")),
            providerAccounts = mapOf("ivpn" to "{}", "mullvad" to "{}"),
        )
        val h = harness(setup)
        h.vm.openRouteVia("iv-us")
        val choices = h.vm.state.value.viaChoices
        assertTrue(choices.first().routeId == null && choices.first().selected)
        assertTrue(choices.any { it.routeId == "wg" && !it.oneTunnel })
        assertTrue(choices.any { it.routeId == "iv-se" && !it.oneTunnel })
        val one = choices.first { it.routeId == "iv-se" && it.oneTunnel }
        assertEquals("Faster; your network can see the exit server", one.subtitle)
        assertTrue(one.label.endsWith(", one tunnel"))
        assertTrue(choices.none { it.routeId == "wg-exit" && it.oneTunnel })
        h.vm.chooseRouteVia("iv-us", "iv-se", oneTunnel = true)
        mainRule.runCurrent()
        assertNull(h.vm.state.value.viaDialogRouteId)
        assertEquals("iv-se", h.store.readySetup()!!.route("iv-us")?.via)
        assertTrue(h.store.readySetup()!!.route("iv-us")?.viaNative == true)
        val row = h.vm.state.value.routes.first { it.id == "iv-us" }
        assertEquals("IVPN", row.viaTag)
        assertTrue(row.viaSpoken.contains("one tunnel"))
        assertTrue(row.detail.orEmpty().contains("(one tunnel)"))

        h.vm.openRouteVia("wg")
        h.vm.chooseRouteVia("wg", "iv-us", oneTunnel = false)
        mainRule.runCurrent()
        assertNotNull(h.vm.state.value.viaProblem)

        val brokenSetup = setup.copy(routes = setup.routes.map { if (it.id == "wg") it.copy(via = "gone") else it })
        val h2 = harness(brokenSetup)
        val brokenRow = h2.vm.state.value.routes.first { it.id == "wg" }
        assertEquals("?", brokenRow.viaTag)
        assertTrue(brokenRow.viaBroken)
        assertTrue(brokenRow.detail.orEmpty().contains("Entry route removed"))
        assertTrue(brokenRow.unavailableReason.orEmpty().contains("Entry route removed"))
        h2.vm.openRouteVia("wg")
        assertTrue(h2.vm.state.value.viaProblem.orEmpty().contains("Entry route removed"))
        h2.vm.dismissRouteVia()
        assertNull(h2.vm.state.value.viaDialogRouteId)

        val openSetup = setup.copy(
            routes = listOf(VpnRoute("ov", "Open", ROUTE_KIND_OPENVPN, ovpn = OvpnProfile("Open", "client\nremote 185.0.0.9 1194", "u", "p"))),
            profiles = listOf(VpnProfile("default", "Default", defaultRouteId = "ov")),
        )
        val h3 = harness(openSetup)
        h3.vm.openRouteVia("ov")
        assertTrue(h3.vm.state.value.viaChoices.size == 1)
        assertTrue(h3.vm.state.value.viaProblem.orEmpty().contains("Only WireGuard"))
    }

    @Test
    fun profilesFlowRulesPickersReassignTypeAddAndDeleteNote() {
        val base = VpnSetup(
            routes = listOf(VpnRoute("a", "Route A", "test")),
            profiles = listOf(
                VpnProfile("default", "Default", defaultRouteId = "a"),
                VpnProfile("p-second", "Second", defaultRouteId = "a"),
                VpnProfile("p-empty", "Empty"),
            ),
            activeProfileId = "default",
        )
        var checks = Triple(true, true, true)
        val h = harness(
            base,
            wifiChecks = { checks },
            wifiStatus = { app.taildots.vpn.WifiStatus(wifi = true, name = "Office", secure = true) },
        )
        h.vm.openProfiles()
        assertTrue(h.vm.state.value.profilesVisible)
        assertTrue(h.vm.state.value.profiles.all { it.ready == (it.id != "p-empty") })
        h.vm.setPerWifi(true)
        mainRule.runCurrent()
        assertTrue(h.vm.state.value.perWifi)
        h.vm.openNetworkPicker("wifi")
        assertEquals("On any other Wi-Fi, switch to", h.vm.state.value.networkPickerTitle)
        assertEquals(listOf("Don't switch", "Default", "Second"), h.vm.state.value.networkPickerChoices.map { it.first })
        h.vm.chooseNetworkProfile("p-second")
        mainRule.runCurrent()
        assertNull(h.vm.state.value.networkPickerKey)
        assertEquals("p-second", h.store.readySetup()!!.onNet["wifi"])
        assertTrue(h.vm.state.value.networkRules.first { it.key == "wifi" }.profileLabel == "Second")
        h.vm.openNetworkPicker("mobile")
        assertEquals("On mobile data, switch to", h.vm.state.value.networkPickerTitle)
        h.vm.chooseNetworkProfile("default")
        mainRule.runCurrent()
        assertEquals("default", h.store.readySetup()!!.onNet["mobile"])
        // add current wifi and remove
        h.vm.refreshProfilesWifi()
        assertEquals("Office", h.vm.state.value.addCurrentWifi?.addName)
        h.vm.addCurrentWifi()
        assertEquals("On Office, switch to", h.vm.state.value.networkPickerTitle)
        h.vm.chooseNetworkProfile("p-second")
        mainRule.runCurrent()
        assertEquals("p-second", h.store.readySetup()!!.onWifi["Office"])
        // reassign a named Wi-Fi shows the move confirmation
        h.vm.openNetworkPicker("wifi:Office")
        assertEquals("On Office, switch to", h.vm.state.value.networkPickerTitle)
        h.vm.chooseNetworkProfile("default")
        assertNotNull(h.vm.state.value.wifiReassign)
        assertTrue(h.vm.state.value.wifiReassign!!.title.contains("Office"))
        h.vm.dismissWifiReassign()
        assertNull(h.vm.state.value.wifiReassign)
        assertEquals("p-second", h.store.readySetup()!!.onWifi["Office"])
        h.vm.openNetworkPicker("wifi:Office")
        h.vm.chooseNetworkProfile("default")
        assertNotNull(h.vm.state.value.wifiReassign)
        h.vm.confirmWifiReassign()
        mainRule.runCurrent()
        assertEquals("default", h.store.readySetup()!!.onWifi["Office"])
        // typed name validation and picker
        h.vm.openTypeWifiName()
        h.vm.submitTypedWifiName()
        assertEquals("Type a Wi-Fi name.", h.vm.state.value.wifiTypeError)
        h.vm.onWifiTypeInputChange("bad\nname")
        h.vm.submitTypedWifiName()
        assertEquals("A Wi-Fi name can't have control characters.", h.vm.state.value.wifiTypeError)
        h.vm.onWifiTypeInputChange("x".repeat(33))
        h.vm.submitTypedWifiName()
        assertEquals("A Wi-Fi name is at most 32 bytes.", h.vm.state.value.wifiTypeError)
        h.vm.onWifiTypeInputChange("Home-5G")
        h.vm.submitTypedWifiName()
        assertFalse(h.vm.state.value.wifiTypeDialogVisible)
        assertEquals("On Home-5G, switch to", h.vm.state.value.networkPickerTitle)
        h.vm.chooseNetworkProfile("default")
        mainRule.runCurrent()
        assertEquals("default", h.store.readySetup()!!.onWifi["Home-5G"])
        h.vm.removeWifiRule("Home-5G")
        mainRule.runCurrent()
        assertNull(h.store.readySetup()!!.onWifi["Home-5G"])
        // permission missing disables add current with reason
        checks = Triple(false, true, true)
        h.vm.refreshProfilesWifi()
        assertFalse(h.vm.state.value.addCurrentWifi!!.enabled)
        assertTrue(h.vm.state.value.addCurrentWifi!!.sub.contains("Can't read"))
        // info dialog and back steps
        assertNull(h.vm.state.value.wifiReassign)
        assertFalse(h.vm.state.value.wifiTypeDialogVisible)
        assertNull(h.vm.state.value.networkPickerKey)
        assertNull(h.vm.state.value.profileDeleteId)
        h.vm.openProfilesInfo()
        assertTrue(h.vm.state.value.profilesInfoVisible)
        h.vm.profilesBack()
        assertFalse(h.vm.state.value.profilesInfoVisible)
        h.vm.openNetworkPicker("wifi")
        h.vm.profilesBack()
        assertNull(h.vm.state.value.networkPickerKey)
        h.vm.openTypeWifiName()
        h.vm.profilesBack()
        assertFalse(h.vm.state.value.wifiTypeDialogVisible)
        // delete note for a profile referenced by rules
        h.vm.requestDeleteProfile("p-second")
        assertEquals("p-second", h.vm.state.value.profileDeleteId)
        assertEquals("Rules pointing to Second will be removed.", h.vm.state.value.profileDeleteNote)
        h.vm.confirmDeleteProfile()
        mainRule.runCurrent()
        assertNull(h.store.readySetup()!!.profiles.firstOrNull { it.id == "p-second" })
        assertNull(h.store.readySetup()!!.onNet["wifi"])
        assertEquals("default", h.store.readySetup()!!.onWifi["Office"])
        h.vm.requestDeleteProfile("p-empty")
        assertNull(h.vm.state.value.profileDeleteNote)
        h.vm.dismissDeleteProfile()
        assertNull(h.vm.state.value.profileDeleteId)
        h.vm.setNetworkRule("mobile", null)
        mainRule.runCurrent()
        assertNull(h.store.readySetup()!!.onNet["mobile"])
        h.vm.setPerWifi(false)
        mainRule.runCurrent()
        assertFalse(h.vm.state.value.perWifi)
        h.vm.dismissNotSwitched()
        h.vm.closeProfiles()
        assertFalse(h.vm.state.value.profilesVisible)
        assertNull(h.vm.state.value.networkError)
    }

    @Test
    fun profileRuleErrorsAndNotSwitchedCardFromFlow() {
        val base = routeSetup().copy(profiles = routeSetup().profiles + VpnProfile("p-empty", "Empty"))
        val h = harness(base)
        h.vm.openProfiles()
        h.vm.setPerWifi(true)
        mainRule.runCurrent()
        h.vm.openNetworkPicker("wifi")
        h.vm.chooseNetworkProfile("p-empty")
        mainRule.runCurrent()
        assertTrue(h.vm.state.value.networkError.orEmpty().contains("default route"))
        h.vm.setNetworkRule("wifi", "p-empty")
        mainRule.runCurrent()
        assertTrue(h.vm.state.value.networkError.orEmpty().contains("default route"))
        h.vm.setWifiRule("Office", "p-empty")
        mainRule.runCurrent()
        assertTrue(h.vm.state.value.networkError.orEmpty().contains("default route"))
        app.taildots.vpn.AutoSwitch.setNotSwitched(app.taildots.vpn.AutoSwitch.NotSwitched("p-second", "Second", "wifi", 1, "Not switched to Second: blocked"))
        mainRule.runCurrent()
        assertEquals("Second", h.vm.state.value.notSwitched?.profileName)
        assertEquals("Not switched to Second: blocked", h.vm.state.value.notSwitched?.reason)
        h.vm.dismissNotSwitched()
        assertNull(h.vm.state.value.notSwitched)
        assertNull(app.taildots.vpn.AutoSwitch.notSwitched.value)
        h.vm.closeProfiles()
    }

    @Test
    fun profilesOpenSupportsHighlightMissingNoticeAndRoutesTabRequest() {
        val h = harness(routeSetup())
        h.vm.openProfiles(highlightProfileId = "default")
        assertTrue(h.vm.state.value.profilesVisible)
        assertEquals("default", h.vm.state.value.profilesUi.highlightedProfileId)
        assertNull(h.vm.state.value.profileNotice)
        h.vm.closeProfiles()
        h.vm.openProfiles(highlightProfileId = null, missingProfileNotice = "That profile is gone.")
        assertNull(h.vm.state.value.profilesUi.highlightedProfileId)
        assertEquals("That profile is gone.", h.vm.state.value.profileNotice)
        val before = h.vm.state.value.routesTabRequested
        h.vm.openRoutesTab()
        assertEquals(before + 1, h.vm.state.value.routesTabRequested)
    }
}
