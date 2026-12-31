package app.taildots.vpn

import android.content.Intent
import app.taildots.core.TailnetPeer
import app.taildots.core.TailnetStatus
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class VpnControllerTest {
    private val tempDirs = mutableListOf<File>()

    @After
    fun cleanup() {
        tempDirs.forEach { it.deleteRecursively() }
    }

    @Before
    fun setUp() = Unit

    private fun tempDir(): File =
        Files.createTempDirectory("taildots-vpn-controller").toFile().also { tempDirs += it }

    private fun routeSetup(): VpnSetup = VpnSetup(
        routes = listOf(
            VpnRoute("a", "Route A", "test"),
            VpnRoute("b", "Route B", "test"),
        ),
        profiles = listOf(
            VpnProfile(INITIAL_PROFILE_ID, "Default", defaultRouteId = "a"),
            VpnProfile("p-second", "Second", defaultRouteId = "b"),
        ),
        activeProfileId = INITIAL_PROFILE_ID,
    )

    private data class Harness(
        val store: VpnStore,
        val stateStore: VpnStateStore,
        val markers: FakeVpnMarkers,
        val scheduler: FakeVpnScheduler,
        val engine: FakeVpnEngine,
        val notifier: FakeVpnNotifier,
        val consentGateway: FakeVpnConsentGateway,
        val launcher: FakeVpnServiceLauncher,
        val controller: VpnController,
        val runtimeHarness: RuntimeHarness,
    )

    private fun harness(
        initialSetup: VpnSetup? = null,
        writer: ((File, ByteArray) -> Unit)? = null,
        storeSetup: ((VpnStore) -> Unit)? = null,
        tailscale: FakeTailscaleRouteGateway? = null,
    ): Harness {
        val dir = tempDir()
        val keys = InMemoryVpnKeyProvider()
        val store = if (writer == null) VpnStore(dir, keys) else VpnStore(dir, keys, writer = writer)
        store.load()
        if (initialSetup != null) {
            assertTrue(store.update { initialSetup } is VpnStoreResult.Success)
        }
        storeSetup?.invoke(store)
        val stateStore = VpnStateStore()
        val markers = FakeVpnMarkers()
        val scheduler = FakeVpnScheduler()
        val engine = FakeVpnEngine()
        val host = FakeTunHost()
        val notifier = FakeVpnNotifier()
        val clock = FakeVpnClock()
        val consent = FakeVpnConsentChecker()
        val flags = FakeVpnFlagsProvider()
        var idCounter = 0
        val compiler = Compiler(mapOf("test" to FakeRouteCompiler()))
        val runtime = VpnRuntime(
            store = store,
            compiler = compiler,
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
            tailscale = tailscale,
        )
        val runtimeHarness = RuntimeHarness(
            store = store,
            compiler = compiler,
            engine = engine,
            host = host,
            stateStore = stateStore,
            notifier = notifier,
            markers = markers,
            scheduler = scheduler,
            clock = clock,
            consent = consent,
            flags = flags,
            tailscale = tailscale,
        )
        val consentGateway = FakeVpnConsentGateway()
        val launcher = FakeVpnServiceLauncher().also { it.wire(runtime) }
        val controller = VpnController(
            store = store,
            consent = consentGateway,
            launcher = launcher,
            stateStore = stateStore,
            markers = markers,
            scheduler = scheduler,
            ioDispatcher = Dispatchers.Unconfined,
            idGenerator = { "p-${++idCounter}" },
        )
        return Harness(
            store,
            stateStore,
            markers,
            scheduler,
            engine,
            notifier,
            consentGateway,
            launcher,
            controller,
            runtimeHarness,
        )
    }

    @Test
    fun connectRequestsConsentDeniesToOffAndAllowStartsService() = runBlocking {
        val h = harness()
        h.consentGateway.intent = Intent("app.taildots.CONSENT")
        val intent = h.controller.requestConnect()
        assertNotNull(intent)
        assertEquals(VpnPhase.Off, h.stateStore.state.value.phase)
        assertTrue(h.launcher.commands.isEmpty())

        h.controller.onConsentResult(false)
        assertEquals(VpnPhase.Off, h.stateStore.state.value.phase)
        assertTrue(h.stateStore.state.value.error.orEmpty().contains("denied"))
        assertTrue(h.launcher.commands.isEmpty())

        val again = h.controller.requestConnect()
        assertNotNull(again)
        h.controller.onConsentResult(true)
        assertEquals(VpnPhase.Blocked, h.stateStore.state.value.phase)
        assertTrue(h.stateStore.state.value.error.orEmpty().contains("default route"))
        assertEquals(1, h.launcher.commands.size)
    }

    @Test
    fun connectWithoutConsentDialogStartsImmediatelyAndLaunchFailureStaysOffWithError() = runBlocking {
        val h = harness()
        assertNull(h.controller.requestConnect())
        assertEquals(VpnPhase.Blocked, h.stateStore.state.value.phase)
        assertEquals(VpnAction.Connect, h.launcher.commands.single().action)

        val failing = harness()
        failing.launcher.result = false
        assertNull(failing.controller.requestConnect())
        val state = failing.stateStore.state.value
        assertEquals(VpnPhase.Off, state.phase)
        assertTrue(state.error.orEmpty().contains("Couldn't start the VPN service"))
        assertEquals(0, failing.engine.started.size)
        assertEquals(0, failing.notifier.cancelCalls)
    }

    @Test
    fun pauseResumeDisconnectTransitionsAndValidation() = runBlocking {
        val h = harness(routeSetup())
        assertNull(h.controller.requestConnect())
        assertEquals(VpnPhase.On, h.stateStore.state.value.phase)

        h.controller.pause(7)
        assertEquals(VpnPhase.On, h.stateStore.state.value.phase)
        assertEquals(0, h.markers.saveCalls)

        h.controller.pause(PAUSE_MINUTES_5)
        val paused = h.stateStore.state.value
        assertEquals(VpnPhase.Paused, paused.phase)
        assertNotNull(paused.pauseUntil)
        assertEquals(1, h.markers.saveCalls)
        assertEquals(PAUSE_MINUTES_5 * 60_000L, paused.pauseUntil!! - 1_700_000_000_000L)

        h.controller.pause(PAUSE_MINUTES_15)
        assertEquals(1, h.markers.saveCalls)
        assertEquals(paused.pauseUntil, h.stateStore.state.value.pauseUntil)

        assertNull(h.controller.requestResume())
        assertEquals(VpnPhase.On, h.stateStore.state.value.phase)
        assertTrue(h.scheduler.cancelCalls >= 1)

        h.controller.pause(PAUSE_MINUTES_15)
        assertEquals(VpnPhase.Paused, h.stateStore.state.value.phase)
        h.controller.disconnect()
        assertEquals(VpnPhase.Off, h.stateStore.state.value.phase)
        assertNull(h.markers.mark)
        assertTrue(h.scheduler.cancelCalls >= 2)
    }

    @Test
    fun resumeConsentDenialKeepsPausedAndAllowResumes() = runBlocking {
        val h = harness(routeSetup())
        h.controller.requestConnect()
        h.controller.pause(PAUSE_MINUTES_5)
        h.consentGateway.intent = Intent("app.taildots.CONSENT")
        val intent = h.controller.requestResume()
        assertNotNull(intent)
        assertEquals(VpnPhase.Paused, h.stateStore.state.value.phase)
        h.controller.onConsentResult(false)
        assertEquals(VpnPhase.Paused, h.stateStore.state.value.phase)
        assertTrue(h.stateStore.state.value.error.orEmpty().contains("denied"))
        assertNotNull(h.markers.mark)

        val again = h.controller.requestResume()
        assertNotNull(again)
        h.controller.onConsentResult(true)
        assertEquals(VpnPhase.On, h.stateStore.state.value.phase)
        assertNull(h.markers.mark)
    }

    @Test
    fun rapidSerializedCommandsKeepIncreasingIdsAndNoStaleNotification() = runBlocking {
        val h = harness()
        repeat(3) {
            h.controller.requestConnect()
            assertEquals(VpnPhase.Blocked, h.stateStore.state.value.phase)
            h.controller.pause(PAUSE_MINUTES_5)
            assertEquals(VpnPhase.Paused, h.stateStore.state.value.phase)
            h.controller.disconnect()
            assertEquals(VpnPhase.Off, h.stateStore.state.value.phase)
        }
        val ids = h.launcher.commands.map { it.commandId }
        assertEquals(ids.sorted(), ids)
        assertEquals(ids.distinct().size, ids.size)
        assertEquals(9, ids.size)
        val expectedCycle = listOf(VpnAction.Connect, VpnAction.Pause, VpnAction.Disconnect)
        assertEquals(List(3) { expectedCycle }.flatten(), h.launcher.commands.map { it.action })
        assertTrue(h.notifier.cancelCalls >= 3)
    }

    @Test
    fun refreshFlagsOnlyReachesRunningService() = runBlocking {
        val h = harness(routeSetup())
        h.controller.refreshFlags()
        assertTrue(h.launcher.commands.isEmpty())

        h.controller.requestConnect()
        val before = h.launcher.commands.size
        h.controller.refreshFlags()
        assertEquals(before + 1, h.launcher.commands.size)
        assertEquals(VpnAction.Flags, h.launcher.commands.last().action)
    }

    @Test
    fun profileOperationsValidatePersistAndEnforceRules() = runBlocking {
        val h = harness(routeSetup())
        assertTrue(h.controller.newProfile("  ") is VpnProfileResult.Invalid)
        assertTrue(h.controller.newProfile("default") is VpnProfileResult.Invalid)
        assertEquals(VpnProfileResult.Success, h.controller.newProfile("  Work  "))
        var setup = h.store.readySetup()!!
        assertEquals(3, setup.profiles.size)
        val work = setup.profiles.first { it.name == "Work" }
        assertEquals("p-1", work.id)
        assertNull(work.defaultRouteId)
        assertTrue(work.apps.isEmpty())
        assertEquals("p-1", setup.activeProfileId)

        assertTrue(h.controller.renameProfile("p-1", "Second") is VpnProfileResult.Invalid)
        assertEquals(VpnProfileResult.Success, h.controller.renameProfile("p-1", "Office"))
        setup = h.store.readySetup()!!
        assertEquals("Office", setup.profiles.first { it.id == "p-1" }.name)
        assertEquals("p-1", setup.activeProfileId)

        assertEquals(VpnProfileResult.Success, h.controller.selectProfile(INITIAL_PROFILE_ID))
        assertEquals(INITIAL_PROFILE_ID, h.store.readySetup()!!.activeProfileId)
        assertTrue(h.controller.deleteProfile(INITIAL_PROFILE_ID) is VpnProfileResult.Invalid)
        assertEquals(VpnProfileResult.Success, h.controller.deleteProfile("p-1"))
        setup = h.store.readySetup()!!
        assertEquals(listOf("Default", "Second"), setup.profiles.map { it.name })
        assertEquals(INITIAL_PROFILE_ID, setup.activeProfileId)
    }

    @Test
    fun profileLimitAndLastProfileDeletionAreRejected() = runBlocking {
        val h = harness()
        assertTrue(h.controller.deleteProfile(INITIAL_PROFILE_ID) is VpnProfileResult.Invalid)
        for (index in 1 until MAX_PROFILES) {
            val result = h.controller.newProfile("Profile $index")
            assertEquals(VpnProfileResult.Success, result)
        }
        assertEquals(MAX_PROFILES, h.store.readySetup()!!.profiles.size)
        val over = h.controller.newProfile("Too many")
        assertTrue(over is VpnProfileResult.Invalid)
        assertTrue((over as VpnProfileResult.Invalid).message.contains("20 profiles"))

        val hSingle = harness()
        val deleteOnly = hSingle.controller.deleteProfile(INITIAL_PROFILE_ID)
        assertTrue(deleteOnly is VpnProfileResult.Invalid)
        assertTrue((deleteOnly as VpnProfileResult.Invalid).message.contains("last profile"))
        assertEquals(1, hSingle.store.readySetup()!!.profiles.size)
    }

    @Test
    fun profileSwitchFailureRestoresSelectionThroughRuntime() = runBlocking {
        val h = harness(routeSetup())
        h.controller.requestConnect()
        assertEquals(VpnPhase.On, h.stateStore.state.value.phase)
        h.engine.validateFailure = { config ->
            if (config.contains("\"r-b\"")) IllegalStateException("bad route") else null
        }
        val result = h.controller.selectProfile("p-second")
        assertEquals(VpnProfileResult.Success, result)
        assertEquals(INITIAL_PROFILE_ID, h.store.readySetup()!!.activeProfileId)
        assertEquals(VpnPhase.On, h.stateStore.state.value.phase)
        assertTrue(h.stateStore.state.value.error.orEmpty().contains("Couldn't switch profile"))
    }

    @Test
    fun failedWriteShowsSaveFailedAndRetryAppliesAndReloads() = runBlocking {
        var failWrites = false
        var writes = 0
        val h = harness(
            routeSetup(),
            writer = { target, bytes ->
                writes++
                if (failWrites) throw java.io.IOException("disk full")
                atomicWriteFile(target, bytes)
            },
        )
        h.controller.requestConnect()
        failWrites = true
        assertEquals(VpnPhase.On, h.stateStore.state.value.phase)
        val beforeProfiles = h.store.readySetup()!!.profiles.map { it.name }
        val result = h.controller.newProfile("Work")
        assertTrue(result is VpnProfileResult.SaveFailed)
        assertEquals(beforeProfiles, h.store.readySetup()!!.profiles.map { it.name })
        assertNotNull(h.store.saveError.value)

        failWrites = false
        val startedBefore = h.engine.started.size
        assertTrue(h.controller.retrySave())
        assertNull(h.store.saveError.value)
        assertTrue(h.store.readySetup()!!.profiles.any { it.name == "Work" })
        assertEquals(INITIAL_PROFILE_ID, h.store.readySetup()!!.activeProfileId)
        assertTrue(h.engine.started.size >= startedBefore)
    }

    @Test
    fun unreadableStoreTryAgainAndConfirmedResetDisconnectAndSeedFresh() = runBlocking {
        val dir = tempDir()
        val keys = InMemoryVpnKeyProvider()
        val seed = VpnStore(dir, keys)
        seed.load()
        val file = File(dir, "setup.bin")
        file.writeBytes("corrupt".toByteArray())
        val store = VpnStore(dir, keys)
        assertTrue(store.load() is VpnStoreState.Unreadable)
        val stateStore = VpnStateStore()
        val markers = FakeVpnMarkers()
        val scheduler = FakeVpnScheduler()
        val engine = FakeVpnEngine()
        val host = FakeTunHost()
        val notifier = FakeVpnNotifier()
        val clock = FakeVpnClock()
        val consent = FakeVpnConsentChecker()
        val flags = FakeVpnFlagsProvider()
        val compiler = Compiler(mapOf("test" to FakeRouteCompiler()))
        val runtime = VpnRuntime(
            store, compiler, VpnEngineFactory { engine }, host, stateStore, notifier, markers, scheduler, clock,
            consent, flags, "app.taildots", "",
        )
        val consentGateway = FakeVpnConsentGateway()
        val launcher = FakeVpnServiceLauncher().also { it.wire(runtime) }
        val controller = VpnController(
            store, consentGateway, launcher, stateStore, markers, scheduler, Dispatchers.Unconfined,
        )
        controller.requestConnect()
        assertEquals(VpnPhase.Blocked, stateStore.state.value.phase)
        assertFalse(controller.tryAgain())
        assertTrue(store.state.value is VpnStoreState.Unreadable)
        assertTrue(file.readBytes().contentEquals("corrupt".toByteArray()))

        val reset = controller.resetSettings()
        assertTrue(reset is VpnStoreResult.Success)
        assertEquals(VpnPhase.Off, stateStore.state.value.phase)
        assertNull(stateStore.state.value.error)
        val fresh = (store.state.value as VpnStoreState.Ready).setup
        assertEquals(listOf("Default"), fresh.profiles.map { it.name })
        assertNull(fresh.activeProfile?.defaultRouteId)
        assertTrue(file.readBytes().decodeToString().contains("Default").not())
        val reopened = VpnStore(dir, keys).load()
        assertTrue(reopened is VpnStoreState.Ready)
        assertEquals("Default", (reopened as VpnStoreState.Ready).setup.activeProfile?.name)
        assertEquals(1, keys.deleteCalls)
    }

    private fun tailscaleStatus(exitOnline: Boolean = true, signedIn: Boolean = true): TailnetStatus = TailnetStatus(
        state = if (signedIn) "running" else "needs_login",
        signedIn = signedIn,
        magicDnsSuffix = "example.ts.net",
        ranges = listOf("100.64.0.0/10"),
        peers = listOf(
            TailnetPeer("exit-1", "exit-one", listOf("100.64.0.9"), online = exitOnline, exitNodeOption = true),
            TailnetPeer("exit-2", "exit-two", listOf("100.64.0.10"), online = true, exitNodeOption = true),
        ),
    )

    @Test
    fun routeCatalogAddValidateDefaultRemoveAndReferentialRefusal() = runBlocking {
        val h = harness(routeSetup())
        assertTrue(h.controller.addTailnetRoute("  ") is VpnRouteResult.Invalid)
        assertEquals(VpnRouteResult.Success, h.controller.addTailnetRoute("  Tailnet  "))
        var setup = h.store.readySetup()!!
        val tailnet = setup.routes.first { it.name == "Tailnet" }
        assertEquals(ROUTE_KIND_TAILNET, tailnet.kind)
        assertNull(tailnet.exitNodeId)
        assertTrue(h.controller.addTailnetRoute("tailnet") is VpnRouteResult.Invalid)

        assertEquals(VpnRouteResult.Success, h.controller.setDefaultRoute(tailnet.id))
        setup = h.store.readySetup()!!
        assertEquals(tailnet.id, setup.activeProfile?.defaultRouteId)
        val refused = h.controller.removeRoute(tailnet.id)
        assertTrue(refused is VpnRouteResult.Invalid)
        val message = (refused as VpnRouteResult.Invalid).message
        assertTrue(message.contains("Default"))
        assertTrue(message.contains("Change those profiles first"))
        assertNotNull(h.store.readySetup()!!.route(tailnet.id))

        assertEquals(VpnRouteResult.Success, h.controller.setDefaultRoute("a"))
        assertEquals(VpnRouteResult.Success, h.controller.removeRoute(tailnet.id))
        assertNull(h.store.readySetup()!!.route(tailnet.id))
    }

    @Test
    fun directDefaultCanBeSelectedAndRemovedTailnetRouteStopsGlobalUse() = runBlocking {
        val h = harness(routeSetup())
        assertEquals(VpnRouteResult.Success, h.controller.addTailnetRoute("Tailnet"))
        val tailnet = h.store.readySetup()!!.routes.first { it.kind == ROUTE_KIND_TAILNET }

        assertEquals(VpnRouteResult.Success, h.controller.setDefaultRoute(DIRECT))
        assertEquals(DIRECT, h.store.readySetup()!!.activeProfile?.defaultRouteId)
        assertEquals(VpnRouteResult.Success, h.controller.setDefaultRoute(DIRECT))
        assertEquals(listOf(tailnet.id), h.store.readySetup()!!.activeRouteIds(h.store.readySetup()!!.activeProfile!!))

        assertEquals(VpnRouteResult.Success, h.controller.removeRoute(tailnet.id))
        assertNull(h.store.readySetup()!!.route(tailnet.id))
        assertTrue(h.store.readySetup()!!.activeRouteIds(h.store.readySetup()!!.activeProfile!!).isEmpty())
    }

    @Test
    fun exitRoutesShareSameNodeRejectDistinctAndAllowNewNodeAfterRemoval() = runBlocking {
        val h = harness(routeSetup())
        assertEquals(VpnRouteResult.Success, h.controller.addExitRoute("Office", "exit-1", "exit-one"))
        assertEquals(VpnRouteResult.Success, h.controller.addExitRoute("Office 2", "exit-1", "exit-one"))
        var setup = h.store.readySetup()!!
        val exits = setup.routes.filter { it.kind == ROUTE_KIND_TAILSCALE_EXIT }
        assertEquals(2, exits.size)
        assertTrue(exits.all { it.exitNodeId == "exit-1" && it.exitNodeName == "exit-one" })
        val distinct = h.controller.addExitRoute("Other", "exit-2", "exit-two")
        assertTrue(distinct is VpnRouteResult.Invalid)
        assertTrue((distinct as VpnRouteResult.Invalid).message.contains("Only one Tailscale exit node"))

        assertEquals(VpnRouteResult.Success, h.controller.removeRoute(exits[0].id))
        assertEquals(VpnRouteResult.Success, h.controller.removeRoute(exits[1].id))
        assertEquals(VpnRouteResult.Success, h.controller.addExitRoute("Other", "exit-2", "exit-two"))
        setup = h.store.readySetup()!!
        assertEquals("exit-2", setup.routes.first { it.kind == ROUTE_KIND_TAILSCALE_EXIT }.exitNodeId)
        assertTrue(h.controller.addExitRoute("Bad", " ", "exit-two") is VpnRouteResult.Invalid)
    }

    @Test
    fun connectedRouteChangesReloadLiveAndRollbackExitPreference() = runBlocking {
        val gateway = FakeTailscaleRouteGateway(statusResult = tailscaleStatus())
        val h = harness(routeSetup(), tailscale = gateway)
        assertNull(h.controller.requestConnect())
        assertEquals(VpnPhase.On, h.stateStore.state.value.phase)

        assertEquals(VpnRouteResult.Success, h.controller.addExitRoute("Office", "exit-1", "exit-one"))
        val exit = h.store.readySetup()!!.routes.first { it.kind == ROUTE_KIND_TAILSCALE_EXIT }
        val commandsBefore = h.launcher.commands.size
        assertEquals(VpnRouteResult.Success, h.controller.setDefaultRoute(exit.id))
        assertTrue(h.launcher.commands.size > commandsBefore)
        assertEquals(VpnPhase.On, h.stateStore.state.value.phase)
        assertEquals(listOf("exit-1"), gateway.setExitCalls)
        val startedWithExit = h.engine.started.last()
        assertTrue(startedWithExit.contains("\"tag\":\"$TS_TAG\""))

        gateway.setExitHandler = { IllegalStateException("pref failed") }
        gateway.clearExitHandler = { IllegalStateException("restore failed") }
        assertEquals(VpnRouteResult.Success, h.controller.setDefaultRoute("a"))
        assertEquals(VpnPhase.Blocked, h.stateStore.state.value.phase)
        assertTrue(h.stateStore.state.value.error.orEmpty().contains("couldn't be restored"))
        assertTrue(h.engine.started.last().contains("\"no_drop\":true"))
    }

    @Test
    fun connectedRouteAddRemoveAndDefaultReloadLive() = runBlocking {
        val gateway = FakeTailscaleRouteGateway(statusResult = tailscaleStatus())
        val h = harness(routeSetup(), tailscale = gateway)
        assertNull(h.controller.requestConnect())
        assertEquals(VpnPhase.On, h.stateStore.state.value.phase)

        assertEquals(VpnRouteResult.Success, h.controller.addTailnetRoute("Tailnet"))
        val tailnet = h.store.readySetup()!!.routes.first { it.kind == ROUTE_KIND_TAILNET }
        assertEquals(VpnRouteResult.Success, h.controller.setDefaultRoute(tailnet.id))
        assertEquals(VpnPhase.On, h.stateStore.state.value.phase)
        assertTrue(h.engine.started.last().contains("\"tag\":\"$TS_TAG\""))
        assertTrue(gateway.clearExitCalls.isNotEmpty())

        val refused = h.controller.removeRoute(tailnet.id)
        assertTrue(refused is VpnRouteResult.Invalid)
        assertTrue((refused as VpnRouteResult.Invalid).message.contains("Default"))

        assertEquals(VpnRouteResult.Success, h.controller.setDefaultRoute("a"))
        assertEquals(VpnPhase.On, h.stateStore.state.value.phase)
        assertTrue(h.engine.started.last().contains("r-a"))
        assertFalse(h.engine.started.last().contains("\"tag\":\"$TS_TAG\""))
        assertEquals(VpnRouteResult.Success, h.controller.removeRoute(tailnet.id))
        assertNull(h.store.readySetup()!!.route(tailnet.id))
        assertEquals(VpnPhase.On, h.stateStore.state.value.phase)
    }

    @Test
    fun signedOutConnectFailsClosedWithoutSecondNodeOrLoginFlow() = runBlocking {
        val gateway = FakeTailscaleRouteGateway(statusResult = tailscaleStatus(signedIn = false))
        val tailnetSetup = VpnSetup(
            routes = listOf(VpnRoute("r-tailnet", "Tailnet", ROUTE_KIND_TAILNET)),
            profiles = listOf(VpnProfile(INITIAL_PROFILE_ID, "Default", defaultRouteId = "r-tailnet")),
        )
        val h = harness(tailnetSetup, tailscale = gateway)
        assertNull(h.controller.requestConnect())
        assertEquals(VpnPhase.Blocked, h.stateStore.state.value.phase)
        assertTrue(h.stateStore.state.value.error.orEmpty().contains("signed out"))
        assertTrue(gateway.loopbackCalls.isEmpty())
        assertTrue(gateway.setExitCalls.isEmpty())
        assertTrue(h.engine.started.single().contains("\"no_drop\":true"))
        assertEquals(1, gateway.statusCalls.size)
        assertTrue(h.launcher.commands.all { it.action == VpnAction.Connect })
    }

    @Test
    fun networkRulesPreviewProfilesAndAutoSwitchOutcomes() = runBlocking {
        val base = routeSetup()
        val h = harness(base)
        assertEquals(VpnRouteResult.Success, h.controller.setNetworkRule("wifi", "p-second"))
        assertEquals(VpnRouteResult.Success, h.controller.setNetworkRule("mobile", "default"))
        assertEquals("p-second", h.store.readySetup()!!.onNet["wifi"])
        assertEquals(VpnRouteResult.Success, h.controller.setNetworkRule("other", "default"))
        assertTrue(h.controller.setNetworkRule("wifi", "missing") is VpnRouteResult.Invalid)
        assertEquals(VpnRouteResult.Success, h.controller.setWifiRule("Office", "p-second"))
        assertTrue(h.controller.setWifiRule("Office", "missing") is VpnRouteResult.Invalid)
        assertTrue(h.controller.setWifiRule("bad\nname", "default") is VpnRouteResult.Invalid)
        assertTrue(h.controller.setPerWifi(true) is VpnRouteResult.Success)
        assertEquals("p-second", h.store.readySetup()!!.onWifi["Office"])
        assertTrue(h.store.readySetup()!!.perWifi)
        assertTrue(h.controller.renameProfile("p-second", "Office") is VpnProfileResult.Success)
        assertEquals("p-second", h.store.readySetup()!!.onNet["wifi"])
        assertEquals("p-second", h.store.readySetup()!!.onWifi["Office"])
        assertEquals(VpnProfileResult.Success, h.controller.selectProfile("default"))
        assertTrue(h.controller.deleteProfile("p-second") is VpnProfileResult.Success)
        assertNull(h.store.readySetup()!!.onNet["wifi"])
        assertNull(h.store.readySetup()!!.onWifi["Office"])
        assertEquals(VpnRouteResult.Success, h.controller.setPerWifi(false))
    }

    @Test
    fun autoSwitchLiveApplyRollbackNotSwitchedProviderLimitAndGuard() = runBlocking {
        val base = routeSetup()
        val providerSetup = base.copy(
            routes = base.routes + listOf(
                VpnRoute(
                    "n1", "Nord One", ROUTE_KIND_PROVIDER, provider = "nord",
                    providerLocation = app.taildots.vpn.provider.ProviderLocation("nord", countryCode = "SE", country = "Sweden"),
                ),
                VpnRoute(
                    "n2", "Nord Two", ROUTE_KIND_PROVIDER, provider = "nord",
                    providerLocation = app.taildots.vpn.provider.ProviderLocation("nord", countryCode = "SE", country = "Sweden"),
                ),
            ),
            profiles = base.profiles + VpnProfile("p-provider", "Provider", defaultRouteId = "n1", apps = mapOf("com.x" to "n2")),
            providerAccounts = mapOf("nord" to "1234567890"),
            providerOptions = mapOf("nord" to mapOf("limit" to "1")),
        )
        val h = harness(providerSetup)
        assertNull(h.controller.requestConnect())
        assertEquals(VpnPhase.On, h.stateStore.state.value.phase)
        assertEquals(AutoSwitchOutcome.Success, h.controller.autoSwitchToProfile("p-second") { true })
        assertEquals("p-second", h.store.readySetup()!!.activeProfileId)
        assertEquals(VpnPhase.On, h.stateStore.state.value.phase)
        val blocked = h.controller.autoSwitchToProfile("p-provider") { true }
        assertTrue(blocked is AutoSwitchOutcome.Blocked)
        assertTrue((blocked as AutoSwitchOutcome.Blocked).reason.contains("connections"))
        assertEquals("p-second", h.store.readySetup()!!.activeProfileId)

        val h2 = harness(providerSetup)
        h2.controller.requestConnect()
        h2.engine.validateFailure = { config -> if (config.contains("r-b")) IllegalStateException("bad route") else null }
        val failed = h2.controller.autoSwitchToProfile("p-second") { true }
        assertTrue(failed is AutoSwitchOutcome.Failed)
        assertEquals(INITIAL_PROFILE_ID, h2.store.readySetup()!!.activeProfileId)
        assertEquals(VpnPhase.On, h2.stateStore.state.value.phase)

        val h3 = harness(providerSetup)
        h3.controller.requestConnect()
        val cancelled = h3.controller.autoSwitchToProfile("p-second") { false }
        assertEquals(AutoSwitchOutcome.Cancelled, cancelled)
        assertEquals(INITIAL_PROFILE_ID, h3.store.readySetup()!!.activeProfileId)
        assertEquals(AutoSwitchOutcome.Failed("x").blockedAll, false)

        val h4 = harness(providerSetup)
        h4.controller.requestConnect()
        h4.engine.startFailure = { config -> if (config.contains("r-b")) IllegalStateException("engine down") else null }
        h4.engine.validateFailure = { config -> if (config.contains("r-b")) IllegalStateException("bad route") else null }
        val rolledBack = h4.controller.autoSwitchToProfile("p-second") { true }
        assertTrue(rolledBack is AutoSwitchOutcome.Failed)
        assertEquals(INITIAL_PROFILE_ID, h4.store.readySetup()!!.activeProfileId)

        val h5 = harness(providerSetup)
        assertEquals(AutoSwitchOutcome.Success, h5.controller.autoSwitchToProfile(INITIAL_PROFILE_ID) { true })

        val h6 = harness(providerSetup.copy(profiles = providerSetup.profiles.map { if (it.id == "p-second") it.copy(defaultRouteId = null) else it }))
        val unready = h6.controller.autoSwitchToProfile("p-second") { true }
        assertTrue(unready is AutoSwitchOutcome.Blocked)
        assertTrue((unready as AutoSwitchOutcome.Blocked).reason.contains("default route"))
        assertTrue(h6.controller.autoSwitchToProfile("gone") { true } is AutoSwitchOutcome.Blocked)

        val h7 = harness(providerSetup)
        assertNull(h7.controller.requestConnect())
        assertEquals(VpnPhase.On, h7.stateStore.state.value.phase)
        h7.engine.startFailure = { config -> if (config.contains("r-b") || config.contains("r-a")) IllegalStateException("always") else null }
        h7.engine.validateFailure = { config -> if (config.contains("r-b")) IllegalStateException("always") else null }
        val stillBlocked = h7.controller.autoSwitchToProfile("p-second") { true }
        assertTrue(stillBlocked is AutoSwitchOutcome.Failed)
        assertTrue((stillBlocked as AutoSwitchOutcome.Failed).blockedAll)
    }

    @Test
    fun restoreAndResetClearAutoSwitchStateAndSaveFailuresKeepProfile() = runBlocking {
        val h = harness(routeSetup())
        AutoSwitch.resetMemory()
        AutoSwitch.setNotSwitched(AutoSwitch.NotSwitched("p-second", "Second", "wifi", 1, "x"))
        val content = Backup.build(
            VpnSetup(
                routes = listOf(VpnRoute("a", "Route A", "test"), VpnRoute("b", "Route B", "test")),
                profiles = listOf(VpnProfile("default", "Default", defaultRouteId = "a"), VpnProfile("p-second", "Second", "b".let { "test" }.let { "b" })),
                activeProfileId = "default",
                onNet = mapOf("wifi" to "p-second"),
            ),
            includeKeys = true,
            appVersion = "0.4.0",
        )
        assertEquals(VpnRouteResult.Success, h.controller.restoreBackup(content))
        assertNull(AutoSwitch.notSwitched.value)
        assertEquals("p-second", h.store.readySetup()!!.onNet["wifi"])
        AutoSwitch.setNotSwitched(AutoSwitch.NotSwitched("p-second", "Second", "wifi", 1, "x"))
        assertTrue(h.controller.resetSettings() is VpnStoreResult.Success)
        assertNull(AutoSwitch.notSwitched.value)

        var fail = false
        val h2 = harness(routeSetup(), writer = { target, bytes ->
            if (fail) throw java.io.IOException("disk")
            atomicWriteFile(target, bytes)
        })
        h2.controller.requestConnect()
        fail = true
        val failed = h2.controller.autoSwitchToProfile("p-second") { true }
        assertTrue(failed is AutoSwitchOutcome.Failed)
        assertEquals(INITIAL_PROFILE_ID, h2.store.readySetup()!!.activeProfileId)
    }
}
