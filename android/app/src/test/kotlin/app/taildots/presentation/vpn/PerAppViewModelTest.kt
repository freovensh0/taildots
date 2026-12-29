package app.taildots.presentation.vpn

import app.taildots.testing.MainDispatcherRule
import app.taildots.vpn.AppIdentity
import app.taildots.vpn.Compiler
import app.taildots.vpn.DIRECT
import app.taildots.vpn.FakeAppGateway
import app.taildots.vpn.FakeRouteCompiler
import app.taildots.vpn.FakeTunHost
import app.taildots.vpn.FakeVpnAppSource
import app.taildots.vpn.FakeVpnClock
import app.taildots.vpn.FakeVpnConsentChecker
import app.taildots.vpn.FakeVpnConsentGateway
import app.taildots.vpn.FakeVpnEngine
import app.taildots.vpn.FakeVpnFlagsProvider
import app.taildots.vpn.FakeVpnMarkers
import app.taildots.vpn.FakeVpnNotifier
import app.taildots.vpn.FakeVpnScheduler
import app.taildots.vpn.FakeVpnServiceLauncher
import app.taildots.vpn.INITIAL_PROFILE_ID
import app.taildots.vpn.InMemoryVpnKeyProvider
import app.taildots.vpn.VpnAppResult
import app.taildots.vpn.VpnController
import app.taildots.vpn.VpnEngineFactory
import app.taildots.vpn.VpnInstalledApp
import app.taildots.vpn.VpnPhase
import app.taildots.vpn.VpnProfile
import app.taildots.vpn.VpnRoute
import app.taildots.vpn.VpnRuntime
import app.taildots.vpn.VpnSetup
import app.taildots.vpn.VpnStateStore
import app.taildots.vpn.VpnStore
import app.taildots.vpn.VpnStoreResult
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
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class PerAppViewModelTest {
    @get:Rule
    val mainRule = MainDispatcherRule()

    private val tempDirs = mutableListOf<File>()
    private val pin = "a".repeat(64)

    @After
    fun cleanup() {
        tempDirs.forEach { it.deleteRecursively() }
    }

    private fun tempDir(): File =
        Files.createTempDirectory("taildots-app-vm").toFile().also { tempDirs += it }

    private class Harness(
        val store: VpnStore,
        val vm: VpnViewModel,
        val engine: FakeVpnEngine,
        val gateway: FakeAppGateway,
        val appSource: FakeVpnAppSource,
        val flags: FakeVpnFlagsProvider,
        val controller: VpnController,
    )

    private fun routeSetup(): VpnSetup = VpnSetup(
        routes = listOf(
            VpnRoute("route-a", "Route A", "test"),
            VpnRoute("route-b", "Route B", "test"),
        ),
        profiles = listOf(
            VpnProfile(INITIAL_PROFILE_ID, "Default", defaultRouteId = "route-a"),
        ),
        activeProfileId = INITIAL_PROFILE_ID,
    )

    private fun harness(
        setup: VpnSetup = routeSetup(),
        gateway: FakeAppGateway = FakeAppGateway(),
        appSource: FakeVpnAppSource = FakeVpnAppSource(),
        consent: FakeVpnConsentGateway = FakeVpnConsentGateway(),
        configure: (Harness) -> Unit = {},
    ): Harness {
        val store = VpnStore(tempDir(), InMemoryVpnKeyProvider())
        store.load()
        assertTrue(store.update { setup } is VpnStoreResult.Success)
        val stateStore = VpnStateStore()
        val engine = FakeVpnEngine()
        val flags = FakeVpnFlagsProvider()
        val runtime = VpnRuntime(
            store = store,
            compiler = Compiler(mapOf("test" to FakeRouteCompiler())),
            engineFactory = VpnEngineFactory { engine },
            host = FakeTunHost(),
            stateStore = stateStore,
            notifier = FakeVpnNotifier(),
            markers = FakeVpnMarkers(),
            scheduler = FakeVpnScheduler(),
            clock = FakeVpnClock(now = 1_700_000_000_000L),
            consent = FakeVpnConsentChecker(),
            flags = flags,
            selfPackage = "app.taildots",
            cacheFile = "",
            companion = gateway,
        )
        val launcher = FakeVpnServiceLauncher().also { it.wire(runtime) }
        val controller = VpnController(
            store = store,
            consent = consent,
            launcher = launcher,
            stateStore = stateStore,
            markers = FakeVpnMarkers(),
            scheduler = FakeVpnScheduler(),
            ioDispatcher = Dispatchers.Unconfined,
            companion = gateway,
            selfPackage = "app.taildots",
        )
        val vm = VpnViewModel(
            controller = controller,
            store = store,
            stateStore = stateStore,
            now = { 1_700_000_000_000L },
            tickIntervalMs = 1_000_000L,
            ioDispatcher = Dispatchers.Unconfined,
            companionGateway = gateway,
            appSource = appSource,
        )
        mainRule.runCurrent()
        val h = Harness(store, vm, engine, gateway, appSource, flags, controller)
        configure(h)
        return h
    }

    @Test
    fun summaryShowsEmptyThenGroupedAssignmentsFollowDefaultAndWarnings() {
        val h = harness()
        assertTrue(h.vm.state.value.appGroups.isEmpty())
        assertEquals(0, h.vm.state.value.appNotInstalledCount)
        assertEquals(2, h.vm.state.value.followDefaultCount)

        h.vm.openAppsSelector()
        mainRule.runCurrent()
        h.vm.openAppChoice("com.example.alpha")
        h.vm.chooseAppAssignment("com.example.alpha", DIRECT)
        mainRule.runCurrent()
        h.vm.openAppChoice("com.example.beta")
        h.vm.chooseAppAssignment("com.example.beta", "route-b")
        mainRule.runCurrent()
        val state = h.vm.state.value
        assertEquals(2, state.appGroups.size)
        assertEquals(setOf(DIRECT, "route-b"), state.appGroups.map { it.routeId }.toSet())
        assertEquals(1, state.followDefaultCount)
        assertEquals(DIRECT, h.store.readySetup()!!.activeProfile!!.apps["com.example.alpha"])
        assertEquals(pin, h.store.readySetup()!!.activeProfile!!.appSigners["com.example.alpha"])

        h.gateway.uninstall("com.example.beta")
        h.appSource.apps = h.appSource.apps!!.filterNot { it.packageName == "com.example.beta" }
        h.vm.refreshApps()
        mainRule.runCurrent()
        val uninstalled = h.vm.state.value
        assertEquals(1, uninstalled.appNotInstalledCount)
        assertEquals(listOf("Beta"), uninstalled.appNotInstalledLabels)
        assertTrue(uninstalled.appsRows.first { it.packageName == "com.example.beta" }.assignmentText == "Not installed")

        h.gateway.install("com.example.beta", 10102, "Beta")
        h.appSource.apps = h.appSource.apps!! + VpnInstalledApp("com.example.beta", "Beta", null, system = false)
        h.gateway.identities = h.gateway.identities + ("com.example.beta" to AppIdentity("b".repeat(64), emptySet()))
        h.vm.refreshApps()
        mainRule.runCurrent()
        val stale = h.vm.state.value
        assertEquals(1, stale.appStaleCount)
        assertEquals(listOf("Beta"), stale.appStaleLabels)
        assertTrue(stale.appsRows.first { it.packageName == "com.example.beta" }.stale)
    }

    @Test
    fun selectorLoadsListsSearchClearAndSystemToggle() {
        val h = harness()
        h.vm.openAppsSelector()
        assertTrue(h.vm.state.value.appsSelectorVisible)
        assertTrue(h.vm.state.value.appsLoading)
        mainRule.runCurrent()
        val loaded = h.vm.state.value
        assertFalse(loaded.appsLoading)
        assertNull(loaded.appsError)
        assertEquals(3, loaded.appsRows.size)
        assertEquals(1, loaded.appsSystemCount)
        assertFalse(loaded.appsShowSystem)

        h.vm.onAppsQueryChange("beta")
        assertEquals("beta", h.vm.state.value.appsQuery)
        h.vm.clearAppsQuery()
        assertEquals("", h.vm.state.value.appsQuery)
        h.vm.toggleSystemApps()
        assertTrue(h.vm.state.value.appsShowSystem)
        h.vm.toggleSystemApps()
        assertFalse(h.vm.state.value.appsShowSystem)
        h.vm.dismissAppsSelector()
        assertFalse(h.vm.state.value.appsSelectorVisible)
    }

    @Test
    fun selectorErrorRetryAndEmptyInstalledState() {
        val source = FakeVpnAppSource(apps = null)
        val h = harness(appSource = source)
        h.vm.openAppsSelector()
        mainRule.runCurrent()
        assertTrue(h.vm.state.value.appsError.orEmpty().contains("Couldn't load installed apps"))
        assertEquals(1, source.loads)
        source.apps = emptyList()
        h.vm.retryLoadApps()
        mainRule.runCurrent()
        assertNull(h.vm.state.value.appsError)
        assertTrue(h.vm.state.value.appsRows.none { it.installed })
    }

    @Test
    fun choiceSheetRefusesMissingIdentityAndKeepsPreviousChoiceOnFailure() {
        val h = harness()
        h.gateway.identities = h.gateway.identities + ("com.example.beta" to null)
        h.vm.refreshApps()
        mainRule.runCurrent()
        h.vm.openAppsSelector()
        mainRule.runCurrent()
        h.vm.openAppChoice("com.example.alpha")
        assertNotNull(h.vm.state.value.appsChoicePackage)
        h.vm.chooseAppAssignment("com.example.alpha", DIRECT)
        mainRule.runCurrent()
        assertEquals(DIRECT, h.store.readySetup()!!.activeProfile!!.apps["com.example.alpha"])
        assertNull(h.vm.state.value.appsChoicePackage)

        h.vm.openAppChoice("com.example.alpha")
        h.vm.chooseAppAssignment("com.example.alpha", "route-gone")
        mainRule.runCurrent()
        assertTrue(h.vm.state.value.appsChoiceError.orEmpty().contains("no longer exists"))
        assertEquals(DIRECT, h.store.readySetup()!!.activeProfile!!.apps["com.example.alpha"])
        assertEquals("com.example.alpha", h.vm.state.value.appsChoicePackage)

        h.vm.openAppChoice("com.example.beta")
        h.vm.chooseAppAssignment("com.example.beta", DIRECT)
        mainRule.runCurrent()
        assertTrue(h.vm.state.value.appsChoiceError.orEmpty().contains("signing identity"))
        assertNull(h.store.readySetup()!!.activeProfile!!.apps["com.example.beta"])
    }

    @Test
    fun choiceSheetShowsLockdownAndSharedUidExplanations() = runBlocking {
        val gateway = FakeAppGateway(
            installedPackages = mapOf("com.example.shared" to 10200, "com.example.sibling" to 10200),
            uidOwners = mapOf(10200 to listOf("com.example.shared", "com.example.sibling")),
            appLabels = mapOf("com.example.shared" to "Shared", "com.example.sibling" to "Sibling"),
        )
        val setup = VpnSetup(
            routes = listOf(VpnRoute("route-a", "Route A", "test")),
            profiles = listOf(
                VpnProfile(
                    INITIAL_PROFILE_ID,
                    "Default",
                    defaultRouteId = "route-a",
                    apps = mapOf("com.example.shared" to DIRECT, "com.example.sibling" to "route-a"),
                    appSigners = mapOf("com.example.shared" to pin, "com.example.sibling" to pin),
                ),
            ),
            activeProfileId = INITIAL_PROFILE_ID,
        )
        val consent = FakeVpnConsentGateway(lockdownValue = true)
        val source = FakeVpnAppSource(
            apps = listOf(
                VpnInstalledApp("com.example.shared", "Shared", null, system = false),
                VpnInstalledApp("com.example.sibling", "Sibling", null, system = false),
            ),
        )
        val h = harness(setup = setup, gateway = gateway, appSource = source, consent = consent)
        mainRule.runCurrent()
        h.vm.openAppsSelector()
        mainRule.runCurrent()
        h.vm.openAppChoice("com.example.shared")
        val state = h.vm.state.value
        assertTrue(state.appsChoiceLockdownNote.orEmpty().contains("Block connections without VPN"))
        assertTrue(state.appsChoiceSharedUidNote.orEmpty().contains("Sibling"))
        assertTrue(state.appSharedUidNote.orEmpty().contains("Shared"))
        assertTrue(state.appsRows.first { it.packageName == "com.example.shared" }.sharedUidPackages == listOf("com.example.sibling"))
    }

    @Test
    fun choiceSheetExplainsSharedUidWhenChoosingDirectBeforeSaving() {
        val gateway = FakeAppGateway(
            installedPackages = mapOf("com.example.shared" to 10200, "com.example.sibling" to 10200),
            uidOwners = mapOf(10200 to listOf("com.example.shared", "com.example.sibling")),
            appLabels = mapOf("com.example.shared" to "Shared", "com.example.sibling" to "Sibling"),
        )
        val source = FakeVpnAppSource(
            apps = listOf(
                VpnInstalledApp("com.example.shared", "Shared", null, system = false),
                VpnInstalledApp("com.example.sibling", "Sibling", null, system = false),
            ),
        )
        val h = harness(gateway = gateway, appSource = source)
        h.vm.openAppsSelector()
        mainRule.runCurrent()
        // Default route sends the sibling inside the VPN, so Direct for the shared app would keep it inside.
        h.vm.openAppChoice("com.example.shared")
        val state = h.vm.state.value
        assertTrue(state.appsChoiceSharedUidNote.orEmpty().contains("Sibling"))
        assertTrue(state.appsChoiceSharedUidNote.orEmpty().contains("stays inside the VPN"))
        assertNull(state.appsChoiceLockdownNote)
    }

    @Test
    fun bulkModeSelectAllVisibleRespectsFiltersAndAppliesAtomically() {
        val h = harness()
        h.vm.openAppsSelector()
        mainRule.runCurrent()
        h.vm.enterBulkMode()
        assertTrue(h.vm.state.value.appsBulkMode)
        h.vm.onAppsQueryChange("com.example")
        h.vm.selectAllVisibleApps()
        assertEquals(setOf("com.example.alpha", "com.example.beta"), h.vm.state.value.appsSelected)
        h.vm.toggleSystemApps()
        assertEquals(setOf("com.example.alpha", "com.example.beta"), h.vm.state.value.appsSelected)
        h.vm.toggleSystemApps()
        h.vm.clearAppSelection()
        assertTrue(h.vm.state.value.appsSelected.isEmpty())

        h.vm.selectAllVisibleApps()
        h.vm.applyBulkAssignment(DIRECT)
        mainRule.runCurrent()
        val state = h.vm.state.value
        assertFalse(state.appsApplying)
        assertFalse(state.appsBulkMode)
        assertTrue(state.appsSelected.isEmpty())
        val profile = h.store.readySetup()!!.activeProfile!!
        assertEquals(DIRECT, profile.apps["com.example.alpha"])
        assertEquals(DIRECT, profile.apps["com.example.beta"])
        assertEquals(pin, profile.appSigners["com.example.beta"])

        h.vm.enterBulkMode()
        h.vm.selectAllVisibleApps()
        h.gateway.identities = h.gateway.identities + ("com.example.beta" to null)
        h.vm.applyBulkAssignment("route-b")
        mainRule.runCurrent()
        assertTrue(h.vm.state.value.appsNotice.orEmpty().contains("Beta"))
        assertTrue(h.vm.state.value.appsBulkMode)
        assertEquals(DIRECT, h.store.readySetup()!!.activeProfile!!.apps["com.example.alpha"])
        assertEquals(DIRECT, h.store.readySetup()!!.activeProfile!!.apps["com.example.beta"])
    }

    @Test
    fun notInstalledAssignmentShowsReviewAndRemovalClearsStoredChoice() {
        val setup = VpnSetup(
            routes = listOf(VpnRoute("route-a", "Route A", "test")),
            profiles = listOf(
                VpnProfile(
                    INITIAL_PROFILE_ID,
                    "Default",
                    defaultRouteId = "route-a",
                    apps = mapOf("com.example.gone" to DIRECT),
                    appSigners = mapOf("com.example.gone" to pin),
                ),
            ),
            activeProfileId = INITIAL_PROFILE_ID,
        )
        val h = harness(setup = setup)
        val state = h.vm.state.value
        assertEquals(1, state.appNotInstalledCount)
        assertTrue(state.appsRows.first { it.packageName == "com.example.gone" }.assignmentText == "Not installed")
        h.vm.removeNotInstalledApp("com.example.gone")
        mainRule.runCurrent()
        assertTrue(h.store.readySetup()!!.activeProfile!!.apps.isEmpty())
        assertTrue(h.store.readySetup()!!.activeProfile!!.appSigners.isEmpty())
        assertEquals(0, h.vm.state.value.appNotInstalledCount)
    }

    @Test
    fun connectedFailureKeepsPreviousChoiceAndShowsError() = runBlocking {
        val h = harness()
        assertTrue(h.controller.requestConnect() == null)
        mainRule.runCurrent()
        assertEquals(VpnPhase.On, h.vm.state.value.phase)
        h.engine.validateFailure = { config ->
            if (config.contains("com.example.alpha")) IllegalStateException("bad apply") else null
        }
        h.vm.openAppsSelector()
        mainRule.runCurrent()
        h.vm.openAppChoice("com.example.alpha")
        h.vm.chooseAppAssignment("com.example.alpha", DIRECT)
        mainRule.runCurrent()
        assertTrue(h.store.readySetup()!!.activeProfile!!.apps.isEmpty())
        assertEquals(VpnPhase.On, h.vm.state.value.phase)
        assertTrue(h.vm.state.value.error.orEmpty().contains("Couldn't apply VPN settings"))
        assertTrue(h.vm.state.value.appsChoiceError.orEmpty().isNotEmpty())
        assertEquals("com.example.alpha", h.vm.state.value.appsChoicePackage)
        h.vm.dismissAppChoice()
        assertNull(h.vm.state.value.appsChoicePackage)
    }

    @Test
    fun connectedFailedApplyRestoresPreviousAssignmentsAndKeepsSheetChoice() = runBlocking {
        val h = harness()
        assertTrue(h.controller.requestConnect() == null)
        mainRule.runCurrent()
        h.engine.startFailure = { config ->
            if (config.contains("com.example.alpha") && !config.contains("\"no_drop\"")) IllegalStateException("fail") else null
        }
        h.vm.openAppsSelector()
        mainRule.runCurrent()
        h.vm.openAppChoice("com.example.alpha")
        h.vm.chooseAppAssignment("com.example.alpha", DIRECT)
        mainRule.runCurrent()
        assertTrue(h.vm.state.value.appsChoiceError.orEmpty().contains("Couldn't apply VPN settings"))
        assertEquals(VpnPhase.On, h.vm.state.value.phase)
        assertTrue(h.store.readySetup()!!.activeProfile!!.apps.isEmpty())
        assertEquals("com.example.alpha", h.vm.state.value.appsChoicePackage)
    }

    @Test
    fun appStateDoesNotLeakPinsInUiState() {
        val h = harness()
        h.vm.openAppsSelector()
        mainRule.runCurrent()
        h.vm.openAppChoice("com.example.alpha")
        h.vm.chooseAppAssignment("com.example.alpha", DIRECT)
        mainRule.runCurrent()
        val text = h.vm.state.value.toString()
        assertFalse(text.contains(pin))
    }
}
