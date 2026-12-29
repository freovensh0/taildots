package app.taildots.vpn

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class PerAppControllerTest {
    private val tempDirs = mutableListOf<File>()

    @After
    fun cleanup() {
        tempDirs.forEach { it.deleteRecursively() }
    }

    private fun tempDir(): File =
        Files.createTempDirectory("taildots-app-controller").toFile().also { tempDirs += it }

    private val pin = "a".repeat(64)

    private class FakeConsentGateway(var lockdownValue: Boolean = false) : VpnConsentGateway {
        override fun prepareIntent(): android.content.Intent? = null
        override fun lockdown(): Boolean = lockdownValue
    }

    private data class Harness(
        val store: VpnStore,
        val stateStore: VpnStateStore,
        val engine: FakeVpnEngine,
        val host: FakeTunHost,
        val notifier: FakeVpnNotifier,
        val flags: FakeVpnFlagsProvider,
        val apps: FakeAppGateway,
        val consent: FakeConsentGateway,
        val controller: VpnController,
        val launcher: FakeVpnServiceLauncher,
    )

    private fun routeCompiler(): RouteCompiler = FakeRouteCompiler { route ->
        val tag = "r-${route.id}"
        CompiledRoute(
            tag = tag,
            outbounds = listOf(
                kotlinx.serialization.json.buildJsonObject {
                    put("type", kotlinx.serialization.json.JsonPrimitive("wireguard"))
                    put("tag", kotlinx.serialization.json.JsonPrimitive(tag))
                },
            ),
        )
    }

    private fun harness(
        setup: VpnSetup = VpnSetup(
            routes = listOf(
                VpnRoute("route-a", "Route A", "test"),
                VpnRoute("route-b", "Route B", "test"),
            ),
            profiles = listOf(
                VpnProfile(INITIAL_PROFILE_ID, "Default", defaultRouteId = "route-a"),
                VpnProfile("p-direct", "Handset", defaultRouteId = DIRECT),
                VpnProfile(
                    "p-other",
                    "Other",
                    defaultRouteId = "route-b",
                    apps = mapOf("com.example.beta" to DIRECT),
                    appSigners = mapOf("com.example.beta" to pin),
                ),
            ),
            activeProfileId = INITIAL_PROFILE_ID,
        ),
        apps: FakeAppGateway = FakeAppGateway(),
        writer: ((File, ByteArray) -> Unit)? = null,
        configure: (Harness) -> Unit = {},
    ): Harness {
        val store = if (writer == null) {
            VpnStore(tempDir(), InMemoryVpnKeyProvider())
        } else {
            VpnStore(tempDir(), InMemoryVpnKeyProvider(), writer = writer)
        }
        store.load()
        assertTrue(store.update { setup } is VpnStoreResult.Success)
        val stateStore = VpnStateStore()
        val engine = FakeVpnEngine()
        val host = FakeTunHost()
        val notifier = FakeVpnNotifier()
        val flags = FakeVpnFlagsProvider()
        val consent = FakeConsentGateway()
        val launcher = FakeVpnServiceLauncher()
        val runtime = VpnRuntime(
            store = store,
            compiler = Compiler(mapOf("test" to routeCompiler())),
            engineFactory = VpnEngineFactory { engine },
            host = host,
            stateStore = stateStore,
            notifier = notifier,
            markers = FakeVpnMarkers(),
            scheduler = FakeVpnScheduler(),
            clock = FakeVpnClock(),
            consent = FakeVpnConsentChecker(),
            flags = flags,
            selfPackage = "app.taildots",
            cacheFile = "",
            companion = apps,
        )
        launcher.wire(runtime)
        val controller = VpnController(
            store = store,
            consent = consent,
            launcher = launcher,
            stateStore = stateStore,
            markers = FakeVpnMarkers(),
            scheduler = FakeVpnScheduler(),
            ioDispatcher = Dispatchers.Unconfined,
            companion = apps,
            selfPackage = "app.taildots",
        )
        val h = Harness(store, stateStore, engine, host, notifier, flags, apps, consent, controller, launcher)
        configure(h)
        return h
    }

    @Test
    fun liveAssignDirectAndRouteReloadsExclusionsAndFollowDefaultRestoresDefault() = runBlocking {
        val h = harness()
        assertEquals(VpnAppResult.Success, h.controller.setAppAssignment("com.example.alpha", DIRECT))
        assertEquals(VpnPhase.Off, h.stateStore.state.value.phase)
        assertTrue(h.controller.requestConnect() == null)
        assertEquals(VpnPhase.On, h.stateStore.state.value.phase)
        var config = h.engine.started.last()
        assertTrue(config.contains("\"exclude_package\":[\"app.taildots\",\"com.example.alpha\"]"))
        assertTrue(config.contains("\"package_name\":[\"com.example.alpha\"]"))
        assertTrue(config.contains("\"outbound\":\"direct\""))

        assertEquals(VpnAppResult.Success, h.controller.setAppAssignment("com.example.alpha", "route-b"))
        assertEquals(VpnPhase.On, h.stateStore.state.value.phase)
        config = h.engine.started.last()
        assertFalse(config.contains("\"exclude_package\":[\"app.taildots\",\"com.example.alpha\"]"))
        assertTrue(config.contains("\"r-route-b\""))
        assertTrue(config.contains("\"package_name\":[\"com.example.alpha\"]"))

        assertEquals(VpnAppResult.Success, h.controller.setAppAssignment("com.example.alpha", null))
        assertEquals(VpnPhase.On, h.stateStore.state.value.phase)
        config = h.engine.started.last()
        val ruleDirect = kotlinx.serialization.json.Json.parseToJsonElement(config)
            .let { it as kotlinx.serialization.json.JsonObject }
        assertEquals("r-route-a", ruleDirect["route"]!!.let { it as kotlinx.serialization.json.JsonObject }["final"]!!.let { it as kotlinx.serialization.json.JsonPrimitive }.content)
        assertFalse(config.contains("\"package_name\":[\"com.example.alpha\"]"))
        assertTrue(h.store.readySetup()!!.activeProfile!!.apps.isEmpty())
        assertTrue(h.store.readySetup()!!.activeProfile!!.appSigners.isEmpty())
    }

    @Test
    fun liveApplyFailureRollsBackAssignmentsAndExclusionsAndFailedRestoreBlocksAll() = runBlocking {
        val h = harness()
        assertTrue(h.controller.requestConnect() == null)
        assertEquals(VpnPhase.On, h.stateStore.state.value.phase)
        val baseline = h.engine.started.last()
        h.engine.startFailure = { config ->
            if (config.contains("com.example.alpha") && !config.contains("\"no_drop\"")) IllegalStateException("apply failed") else null
        }
        val result = h.controller.setAppAssignment("com.example.alpha", DIRECT)
        assertTrue(result is VpnAppResult.Invalid)
        assertTrue((result as VpnAppResult.Invalid).message.contains("Couldn't apply VPN settings"))
        val state = h.stateStore.state.value
        assertEquals(VpnPhase.On, state.phase)
        assertTrue(state.error.orEmpty().contains("Couldn't apply VPN settings"))
        assertTrue(h.store.readySetup()!!.activeProfile!!.apps.isEmpty())
        assertTrue(h.store.readySetup()!!.activeProfile!!.appSigners.isEmpty())
        assertEquals(baseline, h.engine.started.last())

        val second = harness()
        assertTrue(second.controller.requestConnect() == null)
        second.engine.startFailure = { config ->
            if (config.contains("\"no_drop\"")) null else IllegalStateException("always fails")
        }
        val rolledBack = second.controller.setAppAssignment("com.example.alpha", DIRECT)
        assertTrue(rolledBack is VpnAppResult.Invalid)
        assertTrue((rolledBack as VpnAppResult.Invalid).message.contains("Couldn't apply VPN settings"))
        val blocked = second.stateStore.state.value
        assertEquals(VpnPhase.Blocked, blocked.phase)
        assertTrue(blocked.error.orEmpty().contains("Couldn't apply VPN settings"))
        assertTrue(blocked.error.orEmpty().contains("couldn't be restored"))
        assertTrue(second.engine.started.last().contains("\"no_drop\":true"))
        assertTrue(second.store.readySetup()!!.activeProfile!!.apps.isEmpty())
    }

    @Test
    fun atomicBulkFailureKeepsNoPartialAssignmentsAndStoreFailureKeepsPreviousState() = runBlocking {
        var failWrites = false
        val h = harness(
            writer = { target, bytes ->
                if (failWrites) throw java.io.IOException("disk full")
                atomicWriteFile(target, bytes)
            },
        )
        assertTrue(h.controller.requestConnect() == null)
        val before = h.store.readySetup()!!.activeProfile!!
        val batch = mapOf("com.example.alpha" to DIRECT, "com.example.beta" to "route-b")
        failWrites = true
        val failed = h.controller.applyAppAssignments(batch)
        assertTrue(failed is VpnAppResult.SaveFailed)
        assertEquals(before, h.store.readySetup()!!.activeProfile)
        assertEquals(VpnPhase.On, h.stateStore.state.value.phase)
        assertFalse(h.engine.started.last().contains("com.example.alpha"))

        failWrites = false
        assertEquals(VpnAppResult.Success, h.controller.applyAppAssignments(batch))
        val after = h.store.readySetup()!!.activeProfile!!
        assertEquals(DIRECT, after.apps["com.example.alpha"])
        assertEquals("route-b", after.apps["com.example.beta"])
        assertTrue(h.engine.started.last().contains("com.example.alpha"))
        assertTrue(h.engine.started.last().contains("com.example.beta"))

        h.apps.install("com.example.gamma", 10103, "Gamma")
        h.apps.identities = h.apps.identities + ("com.example.gamma" to null)
        val invalid = h.controller.applyAppAssignments(mapOf("com.example.alpha" to "route-a", "com.example.gamma" to DIRECT))
        assertTrue(invalid is VpnAppResult.Invalid)
        assertTrue((invalid as VpnAppResult.Invalid).message.contains("Gamma"))
        assertEquals(after, h.store.readySetup()!!.activeProfile)
    }

    @Test
    fun profileSwitchAppliesTargetAssignmentsAndFailureRestoresPreviousProfile() = runBlocking {
        val h = harness()
        assertTrue(h.controller.requestConnect() == null)
        assertEquals(VpnPhase.On, h.stateStore.state.value.phase)
        assertEquals(VpnProfileResult.Success, h.controller.selectProfile("p-other"))
        assertEquals(VpnPhase.On, h.stateStore.state.value.phase)
        assertTrue(h.engine.started.last().contains("com.example.beta"))
        assertTrue(h.engine.started.last().contains("\"exclude_package\":[\"app.taildots\",\"com.example.beta\"]"))
        assertEquals("Other", h.store.readySetup()!!.activeProfile?.name)

        h.engine.validateFailure = { config ->
            if (config.contains("r-route-a")) IllegalStateException("bad profile") else null
        }
        val switching = h.controller.selectProfile(INITIAL_PROFILE_ID)
        assertEquals(VpnProfileResult.Success, switching)
        assertEquals(VpnPhase.On, h.stateStore.state.value.phase)
        assertTrue(h.stateStore.state.value.error.orEmpty().contains("Couldn't switch profile"))
        assertEquals("p-other", h.store.readySetup()!!.activeProfileId)
        assertEquals("com.example.beta", h.store.readySetup()!!.activeProfile!!.apps.keys.single())
        assertEquals(DIRECT, h.store.readySetup()!!.activeProfile!!.apps["com.example.beta"])
        assertEquals("p-other", h.store.readySetup()!!.activeProfileId)
    }

    @Test
    fun lockdownChangeReloadsWithoutExclusionsAndRestoresOnExit() = runBlocking {
        val h = harness(
            setup = VpnSetup(
                routes = listOf(VpnRoute("route-a", "Route A", "test")),
                profiles = listOf(
                    VpnProfile(
                        INITIAL_PROFILE_ID,
                        "Default",
                        defaultRouteId = "route-a",
                        apps = mapOf("com.example.alpha" to DIRECT),
                        appSigners = mapOf("com.example.alpha" to pin),
                    ),
                ),
                activeProfileId = INITIAL_PROFILE_ID,
            ),
        )
        assertTrue(h.controller.requestConnect() == null)
        assertEquals(VpnPhase.On, h.stateStore.state.value.phase)
        assertTrue(h.engine.started.last().contains("\"exclude_package\":[\"app.taildots\",\"com.example.alpha\"]"))

        h.flags.lockdown = true
        h.controller.refreshFlags()
        assertEquals(VpnPhase.On, h.stateStore.state.value.phase)
        assertTrue(h.stateStore.state.value.lockdown)
        val locked = h.engine.started.last()
        assertEquals("[\"app.taildots\"]", Regex("\"exclude_package\":(\\[[^]]*])").find(locked)?.groupValues?.get(1))
        assertTrue(locked.contains("\"package_name\":[\"com.example.alpha\"]"))
        assertTrue(locked.contains("\"outbound\":\"direct\""))
        assertEquals(DIRECT, h.store.readySetup()!!.activeProfile!!.apps["com.example.alpha"])

        h.flags.lockdown = false
        h.controller.refreshFlags()
        assertEquals(VpnPhase.On, h.stateStore.state.value.phase)
        assertTrue(h.engine.started.last().contains("\"exclude_package\":[\"app.taildots\",\"com.example.alpha\"]"))
    }

    @Test
    fun staleIdentityOnConnectBlocksAllNamingAppUntilRechosenOrReset() = runBlocking {
        val setup = VpnSetup(
            routes = listOf(VpnRoute("route-a", "Route A", "test")),
            profiles = listOf(
                VpnProfile(
                    INITIAL_PROFILE_ID,
                    "Default",
                    defaultRouteId = "route-a",
                    apps = mapOf("com.example.alpha" to DIRECT),
                    appSigners = mapOf("com.example.alpha" to pin),
                ),
            ),
            activeProfileId = INITIAL_PROFILE_ID,
        )
        val h = harness(
            setup = setup,
            apps = FakeAppGateway(
                appLabels = mapOf("com.example.alpha" to "Alpha"),
            ),
        )
        h.apps.identities = h.apps.identities + ("com.example.alpha" to AppIdentity("b".repeat(64), emptySet()))
        assertTrue(h.controller.requestConnect() == null)
        val blocked = h.stateStore.state.value
        assertEquals(VpnPhase.Blocked, blocked.phase)
        assertTrue(blocked.error.orEmpty().contains("App routing needs review"))
        assertTrue(blocked.detail.orEmpty().contains("Alpha"))
        assertTrue(blocked.detail.orEmpty().contains("signing identity changed"))
        assertTrue(h.engine.started.last().contains("\"no_drop\":true"))

        assertEquals(VpnAppResult.Success, h.controller.setAppAssignment("com.example.alpha", DIRECT))
        assertEquals(VpnPhase.On, h.stateStore.state.value.phase)
        assertEquals("b".repeat(64), h.store.readySetup()!!.activeProfile!!.appSigners["com.example.alpha"])
        assertEquals(VpnAppResult.Success, h.controller.setAppAssignment("com.example.alpha", null))
        assertTrue(h.store.readySetup()!!.activeProfile!!.apps.isEmpty())
        assertEquals(VpnPhase.On, h.stateStore.state.value.phase)
        assertEquals("r-route-a", h.engine.started.last().let { config ->
            val root = kotlinx.serialization.json.Json.parseToJsonElement(config) as kotlinx.serialization.json.JsonObject
            (root["route"] as kotlinx.serialization.json.JsonObject)["final"]!!.let { (it as kotlinx.serialization.json.JsonPrimitive).content }
        })
    }

    @Test
    fun uninstalledAssignmentIsInactiveAndReinstallReactivatesOrFailsClosed() = runBlocking {
        val setup = VpnSetup(
            routes = listOf(VpnRoute("route-a", "Route A", "test"), VpnRoute("route-b", "Route B", "test")),
            profiles = listOf(
                VpnProfile(
                    INITIAL_PROFILE_ID,
                    "Default",
                    defaultRouteId = "route-a",
                    apps = mapOf("com.example.beta" to "route-b"),
                    appSigners = mapOf("com.example.beta" to pin),
                ),
            ),
            activeProfileId = INITIAL_PROFILE_ID,
        )
        val h = harness(
            setup = setup,
            apps = FakeAppGateway(
                installedPackages = mapOf(
                    "com.example.alpha" to 10101,
                    "com.example.beta" to 10102,
                ),
                appLabels = mapOf("com.example.beta" to "Beta"),
            ),
        )
        h.apps.uninstall("com.example.beta")
        assertTrue(h.controller.requestConnect() == null)
        assertEquals(VpnPhase.On, h.stateStore.state.value.phase)
        assertFalse(h.engine.started.last().contains("com.example.beta"))

        h.apps.install("com.example.beta", 10102, "Beta")
        h.controller.refreshFlags()
        assertEquals(VpnPhase.On, h.stateStore.state.value.phase)
        assertTrue(h.engine.started.last().contains("com.example.beta"))

        h.apps.identities = h.apps.identities + ("com.example.beta" to AppIdentity("c".repeat(64), emptySet()))
        h.controller.refreshFlags()
        assertEquals(VpnPhase.Blocked, h.stateStore.state.value.phase)
        assertTrue(h.stateStore.state.value.error.orEmpty().contains("App routing needs review"))
        assertTrue(h.stateStore.state.value.detail.orEmpty().contains("Beta"))
    }

    @Test
    fun unavailableReferencedRouteFailsClosedWhileUnreferencedRouteIsIgnored() = runBlocking {
        val setup = VpnSetup(
            routes = listOf(
                VpnRoute("route-a", "Route A", "test"),
                VpnRoute("route-b", "Route B", "test"),
            ),
            profiles = listOf(
                VpnProfile(
                    INITIAL_PROFILE_ID,
                    "Default",
                    defaultRouteId = "route-a",
                    apps = mapOf("com.example.alpha" to "route-b"),
                    appSigners = mapOf("com.example.alpha" to pin),
                ),
            ),
            activeProfileId = INITIAL_PROFILE_ID,
        )
        val seam = FakeRouteCompiler { route ->
            if (route.id == "route-b") throw VpnCompileException("Route 'Route B' can't be used: broken")
            CompiledRoute(tag = "r-${route.id}")
        }
        val store = VpnStore(tempDir(), InMemoryVpnKeyProvider())
        store.load()
        assertTrue(store.update { setup } is VpnStoreResult.Success)
        val stateStore = VpnStateStore()
        val engine = FakeVpnEngine()
        val apps = FakeAppGateway()
        val launcher = FakeVpnServiceLauncher()
        val runtime = VpnRuntime(
            store = store,
            compiler = Compiler(mapOf("test" to seam)),
            engineFactory = VpnEngineFactory { engine },
            host = FakeTunHost(),
            stateStore = stateStore,
            notifier = FakeVpnNotifier(),
            markers = FakeVpnMarkers(),
            scheduler = FakeVpnScheduler(),
            clock = FakeVpnClock(),
            consent = FakeVpnConsentChecker(),
            flags = FakeVpnFlagsProvider(),
            selfPackage = "app.taildots",
            cacheFile = "",
            companion = apps,
        )
        launcher.wire(runtime)
        val controller = VpnController(
            store = store,
            consent = FakeConsentGateway(),
            launcher = launcher,
            stateStore = stateStore,
            markers = FakeVpnMarkers(),
            scheduler = FakeVpnScheduler(),
            ioDispatcher = Dispatchers.Unconfined,
            companion = apps,
            selfPackage = "app.taildots",
        )
        assertTrue(controller.requestConnect() == null)
        assertEquals(VpnPhase.Blocked, stateStore.state.value.phase)
        assertTrue(stateStore.state.value.error.orEmpty().contains("Route B"))

        val ok = harness(
            setup = setup.copy(
                routes = listOf(VpnRoute("route-a", "Route A", "test"), VpnRoute("broken", "Broken", "broken-kind")),
                profiles = listOf(
                    VpnProfile(
                        INITIAL_PROFILE_ID,
                        "Default",
                        defaultRouteId = "route-a",
                        apps = mapOf("com.example.alpha" to DIRECT),
                        appSigners = mapOf("com.example.alpha" to pin),
                    ),
                ),
            ),
        )
        assertTrue(ok.controller.requestConnect() == null)
        assertEquals(VpnPhase.On, ok.stateStore.state.value.phase)
    }

    @Test
    fun rapidSerializedAssignmentCommandsFinishWithFinalStateAndIncreasingIds() = runBlocking {
        val h = harness()
        assertTrue(h.controller.requestConnect() == null)
        val results = listOf(
            h.controller.setAppAssignment("com.example.alpha", "route-b"),
            h.controller.setAppAssignment("com.example.alpha", DIRECT),
            h.controller.setAppAssignment("com.example.alpha", null),
            h.controller.setAppAssignment("com.example.alpha", DIRECT),
        )
        assertTrue(results.all { it is VpnAppResult.Success })
        val ids = h.launcher.commands.map { it.commandId }
        assertEquals(ids.sorted(), ids)
        assertEquals(ids.distinct().size, ids.size)
        assertEquals(VpnPhase.On, h.stateStore.state.value.phase)
        assertEquals(DIRECT, h.store.readySetup()!!.activeProfile!!.apps["com.example.alpha"])
        assertTrue(h.engine.started.last().contains("\"exclude_package\":[\"app.taildots\",\"com.example.alpha\"]"))
    }

    @Test
    fun notificationNeverListsAppNamesOrDestinations() = runBlocking {
        val h = harness()
        h.apps.identities = h.apps.identities + ("com.example.alpha" to AppIdentity("b".repeat(64), emptySet()))
        val setup = VpnSetup(
            routes = listOf(VpnRoute("route-a", "Route A", "test")),
            profiles = listOf(
                VpnProfile(
                    INITIAL_PROFILE_ID,
                    "Default",
                    defaultRouteId = "route-a",
                    apps = mapOf("com.example.alpha" to DIRECT),
                    appSigners = mapOf("com.example.alpha" to pin),
                ),
            ),
            activeProfileId = INITIAL_PROFILE_ID,
        )
        val blockedHarness = harness(setup = setup)
        blockedHarness.apps.identities = blockedHarness.apps.identities + ("com.example.alpha" to AppIdentity("b".repeat(64), emptySet()))
        blockedHarness.controller.requestConnect()
        val state = blockedHarness.stateStore.state.value
        assertNotNull(state.error)
        val notifier = app.taildots.notifications.TaildotsNotifier(
            androidx.test.core.app.ApplicationProvider.getApplicationContext(),
        )
        val notification = notifier.vpnNotification(state, 1_700_000_000_000L)
        val text = notification.extras.getCharSequence(android.app.Notification.EXTRA_TEXT)?.toString().orEmpty()
        assertTrue(text.startsWith("Blocked: "))
        for (forbidden in listOf("com.example", "Direct", "route-a", "Route A", "Alpha", "Beta")) {
            assertFalse("notification leaked $forbidden: $text", text.contains(forbidden, ignoreCase = true))
        }
        h.notifier.states.forEach { published ->
            assertFalse(published.error.orEmpty().contains("com.example.alpha"))
        }
    }

    @Test
    fun alwaysOnChangeWhileConnectedReloadsAndContinuesUsingSameAssignments() = runBlocking {
        val setup = VpnSetup(
            routes = listOf(VpnRoute("route-a", "Route A", "test")),
            profiles = listOf(
                VpnProfile(
                    INITIAL_PROFILE_ID,
                    "Default",
                    defaultRouteId = "route-a",
                    apps = mapOf("com.example.alpha" to DIRECT),
                    appSigners = mapOf("com.example.alpha" to pin),
                ),
            ),
            activeProfileId = INITIAL_PROFILE_ID,
        )
        val h = harness(setup = setup)
        assertTrue(h.controller.requestConnect() == null)
        assertEquals(VpnPhase.On, h.stateStore.state.value.phase)
        val validatedBefore = h.engine.validated.size
        h.flags.alwaysOn = true
        h.controller.refreshFlags()
        assertEquals(VpnPhase.On, h.stateStore.state.value.phase)
        assertTrue(h.stateStore.state.value.alwaysOn)
        assertTrue("always-on change should revalidate the active config", h.engine.validated.size > validatedBefore)
        assertTrue(h.engine.started.last().contains("\"exclude_package\":[\"app.taildots\",\"com.example.alpha\"]"))
    }

    @Test
    fun perAppErrorMessagesAndUiStateNeverContainSignerPinsOrInventoriesInNotifications() = runBlocking {
        val setup = VpnSetup(
            routes = listOf(VpnRoute("route-a", "Route A", "test"), VpnRoute("route-b", "Route B", "test")),
            profiles = listOf(
                VpnProfile(
                    INITIAL_PROFILE_ID,
                    "Default",
                    defaultRouteId = "route-a",
                    apps = mapOf("com.example.alpha" to "route-b"),
                    appSigners = mapOf("com.example.alpha" to pin),
                ),
            ),
            activeProfileId = INITIAL_PROFILE_ID,
        )
        val h = harness(
            setup = setup,
            apps = FakeAppGateway(
                appLabels = mapOf("com.example.alpha" to "Alpha"),
            ),
        )
        assertTrue(h.controller.requestConnect() == null)
        assertEquals(VpnPhase.On, h.stateStore.state.value.phase)
        assertEquals(mapOf("com.example.alpha" to "route-b"), h.store.readySetup()!!.activeProfile!!.apps)
        assertEquals(pin, h.store.readySetup()!!.activeProfile!!.appSigners["com.example.alpha"])

        h.notifier.states.forEach { published ->
            assertFalse(published.toString().contains(pin))
            assertFalse(published.toString().contains("com.example"))
        }
        // A signer change makes the active assignment stale and fails closed. The notification hides it.
        h.apps.identities = h.apps.identities + ("com.example.alpha" to AppIdentity("c".repeat(64), emptySet()))
        h.controller.refreshFlags()
        val blocked = h.stateStore.state.value
        assertEquals(VpnPhase.Blocked, blocked.phase)
        assertFalse(blocked.toString().contains(pin))
        val notifier = app.taildots.notifications.TaildotsNotifier(
            androidx.test.core.app.ApplicationProvider.getApplicationContext(),
        )
        val text = notifier.vpnNotification(blocked, 1_700_000_000_000L)
            .extras.getCharSequence(android.app.Notification.EXTRA_TEXT)?.toString().orEmpty()
        assertTrue(text.startsWith("Blocked: "))
        assertFalse(text.contains(pin))
        assertFalse(text.contains("com.example"))
        assertFalse(text.contains("route-b"))
    }
}
