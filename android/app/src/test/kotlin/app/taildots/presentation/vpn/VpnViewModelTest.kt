package app.taildots.presentation.vpn

import android.content.Intent
import app.taildots.testing.MainDispatcherRule
import app.taildots.vpn.Compiler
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
import app.taildots.vpn.VpnProfile
import app.taildots.vpn.VpnRoute
import app.taildots.vpn.VpnRuntime
import app.taildots.vpn.VpnSetup
import app.taildots.vpn.VpnStateStore
import app.taildots.vpn.VpnStore
import app.taildots.vpn.VpnStoreResult
import app.taildots.vpn.VpnStoreState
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
        val vm = VpnViewModel(
            controller = controller,
            store = store,
            stateStore = stateStore,
            now = { clock.now },
            tickIntervalMs = 1_000_000L,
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
        h.vm.openSaveProfile()
        assertTrue(h.vm.state.value.createDialogVisible)
        h.vm.onCreateNameChange("default")
        h.vm.confirmSaveProfile()
        mainRule.runCurrent()
        assertEquals("A profile with this name already exists.", h.vm.state.value.createError)
        assertTrue(h.vm.state.value.createDialogVisible)

        h.vm.onCreateNameChange("Work")
        h.vm.confirmSaveProfile()
        mainRule.runCurrent()
        assertFalse(h.vm.state.value.createDialogVisible)
        assertNull(h.vm.state.value.createError)
        assertEquals(listOf("Default", "Second", "Work"), h.vm.state.value.profiles.map { it.name })
        assertEquals("Work", h.vm.state.value.activeProfileName)
        val work = h.vm.state.value.profiles.first { it.name == "Work" }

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
        h.vm.openSaveProfile()
        h.vm.onCreateNameChange("Work")
        h.vm.confirmSaveProfile()
        mainRule.runCurrent()
        assertNotNull(h.vm.state.value.saveError)
        assertTrue(h.vm.state.value.bannerError.orEmpty().contains("Couldn't save"))
        assertEquals(listOf("Default", "Second"), h.vm.state.value.profiles.map { it.name })

        failWrites = false
        h.vm.retrySave()
        mainRule.runCurrent()
        assertNull(h.vm.state.value.saveError)
        assertTrue(h.vm.state.value.profiles.any { it.name == "Work" })
        assertEquals("Work", h.vm.state.value.activeProfileName)
        assertEquals(VpnPhase.On, h.vm.state.value.phase)
    }
}