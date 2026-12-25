package app.taildots.vpn

import android.content.Intent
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
        assertTrue(h.controller.saveAsProfile("  ") is VpnProfileResult.Invalid)
        assertTrue(h.controller.saveAsProfile("default") is VpnProfileResult.Invalid)
        assertEquals(VpnProfileResult.Success, h.controller.saveAsProfile("  Work  "))
        var setup = h.store.readySetup()!!
        assertEquals(3, setup.profiles.size)
        val work = setup.profiles.first { it.name == "Work" }
        assertEquals("p-1", work.id)
        assertEquals("a", work.defaultRouteId)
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
            val result = h.controller.saveAsProfile("Profile $index")
            assertEquals(VpnProfileResult.Success, result)
        }
        assertEquals(MAX_PROFILES, h.store.readySetup()!!.profiles.size)
        val over = h.controller.saveAsProfile("Too many")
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
        val result = h.controller.saveAsProfile("Work")
        assertTrue(result is VpnProfileResult.SaveFailed)
        assertEquals(beforeProfiles, h.store.readySetup()!!.profiles.map { it.name })
        assertNotNull(h.store.saveError.value)

        failWrites = false
        val startedBefore = h.engine.started.size
        assertTrue(h.controller.retrySave())
        assertNull(h.store.saveError.value)
        assertEquals("Work", h.store.readySetup()!!.activeProfile?.name)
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
}