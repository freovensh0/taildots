package app.taildots.vpn

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OwnVpnRuntimeTest {
    private val tempDirs = mutableListOf<File>()

    @After
    fun cleanup() {
        tempDirs.forEach { it.deleteRecursively() }
    }

    private fun tempDir(): File =
        Files.createTempDirectory("taildots-own-vpn").toFile().also { tempDirs += it }

    private class FakeCompanionGateway : VpnCompanionGateway {
        var problem: String? = null
        var installed = true
        var identityResult: AppIdentity? = AppIdentity("a".repeat(64), emptySet())
        var uidValue: Int? = 10123
        var owners: List<String> = listOf("com.example.proxy")
        var listening = true
        var peerChecks = 0
        override fun isInstalled(packageName: String): Boolean = installed
        override fun identity(packageName: String): AppIdentity? = identityResult
        override fun uid(packageName: String): Int? = uidValue
        override fun packagesForUid(uid: Int): List<String> = owners
        override fun isListening(port: Int): Boolean = listening
        override fun socketOwnerUid(protocol: Int, local: java.net.InetSocketAddress, remote: java.net.InetSocketAddress): Int? = uidValue
        override fun problem(profile: Socks5Profile, selfPackage: String): String? = problem ?: super.problem(profile, selfPackage)
        override fun verifyPeer(profile: Socks5Profile, socket: java.net.Socket): Boolean {
            peerChecks++
            return super.verifyPeer(profile, socket)
        }
    }

    private class RecordingBridgeFactory : VpnBridgeFactory {
        val created = mutableListOf<Socks5Bridge>()
        var failNext = false
        var lastFailure: (() -> Unit)? = null
        override fun start(
            profile: Socks5Profile,
            forbiddenPorts: Set<Int>,
            gateway: VpnCompanionGateway,
            onFailure: (() -> Unit)?,
        ): Socks5Bridge {
            if (failNext) throw IllegalStateException("bridge bind failed")
            lastFailure = onFailure
            val real = Socks5Bridge.start(
                "127.0.0.1",
                profile.port,
                profile.username,
                profile.password,
                forbiddenPorts,
                udpEnabled = profile.allowUdp,
                udpRelayOwnerVerified = if (profile.allowUdp) { _, _ -> true } else null,
                onFailure = onFailure,
            ) { true }
            created += real
            return real
        }
    }

    private class Harness(
        val runtime: VpnRuntime,
        val store: VpnStore,
        val engine: FakeVpnEngine,
        val stateStore: VpnStateStore,
        val notifier: FakeVpnNotifier,
        val flags: FakeVpnFlagsProvider,
        val companion: FakeCompanionGateway?,
        val bridges: RecordingBridgeFactory,
    ) {
        suspend fun handle(action: VpnAction, commandId: Long, pauseMinutes: Int? = null) {
            runtime.handle(VpnIntent(action, commandId = commandId, pauseMinutes = pauseMinutes))
        }
    }

    private fun socksSetup(allowUdp: Boolean = false): VpnSetup = VpnSetup(
        routes = listOf(
            VpnRoute(
                "s5",
                "Phone proxy",
                ROUTE_KIND_SOCKS5,
                socks5 = Socks5Profile(
                    name = "Phone proxy",
                    port = 1080,
                    packageName = "com.example.proxy",
                    identity = "a".repeat(64),
                    allowUdp = allowUdp,
                ),
            ),
            VpnRoute("direct-route", "Direct", "test"),
        ),
        profiles = listOf(
            VpnProfile(INITIAL_PROFILE_ID, "Default", defaultRouteId = "direct-route"),
            VpnProfile("p-phone", "Phone", defaultRouteId = "s5"),
        ),
        activeProfileId = INITIAL_PROFILE_ID,
    )

    private fun harness(
        setup: VpnSetup,
        companion: FakeCompanionGateway? = FakeCompanionGateway(),
        tailscale: FakeTailscaleRouteGateway? = null,
    ): Harness {
        val store = VpnStore(tempDir(), InMemoryVpnKeyProvider())
        store.load()
        assertTrue(store.update { setup } is VpnStoreResult.Success)
        val engine = FakeVpnEngine()
        val stateStore = VpnStateStore()
        val notifier = FakeVpnNotifier()
        val flags = FakeVpnFlagsProvider()
        val bridges = RecordingBridgeFactory()
        val runtime = VpnRuntime(
            store = store,
            compiler = Compiler(mapOf("test" to FakeRouteCompiler())),
            engineFactory = VpnEngineFactory { engine },
            host = FakeTunHost(),
            stateStore = stateStore,
            notifier = notifier,
            markers = FakeVpnMarkers(),
            scheduler = FakeVpnScheduler(),
            clock = FakeVpnClock(),
            consent = FakeVpnConsentChecker(),
            flags = flags,
            selfPackage = "app.taildots",
            cacheFile = "",
            tailscale = tailscale,
            companion = companion,
            bridges = bridges,
        )
        return Harness(runtime, store, engine, stateStore, notifier, flags, companion, bridges)
    }

    @Test
    fun referencedSocks5RouteStartsBridgeWithEphemeralCredsAndNeverLeaksSecrets() = runBlocking {
        val setup = socksSetup()
        val h = harness(setup)
        assertTrue(h.store.update { VpnProfiles.select(setup, "p-phone") } is VpnStoreResult.Success)
        h.handle(VpnAction.Connect, commandId = 1)
        assertEquals(VpnPhase.On, h.stateStore.state.value.phase)
        val bridge = h.bridges.created.single()
        val config = h.engine.started.single()
        assertTrue(config.contains("\"type\":\"socks\""))
        assertTrue(config.contains("\"server_port\":${bridge.port}"))
        assertTrue(config.contains("\"username\":\"${bridge.username}\""))
        assertTrue(config.contains("\"password\":\"${bridge.password}\""))
        assertFalse(config.contains("\"server_port\":1080"))
        assertTrue(config.contains("\"exclude_package\":[\"app.taildots\",\"com.example.proxy\"]"))
        val routed = h.engine.started.single()
        assertTrue(routed.contains("\"network\":\"tcp\""))
        assertFalse(h.stateStore.state.value.error.orEmpty().contains(bridge.username))
        assertFalse(h.stateStore.state.value.error.orEmpty().contains(bridge.password))
        h.notifier.states.forEach { state ->
            assertFalse(state.error.orEmpty().contains(bridge.username))
            assertFalse(state.error.orEmpty().contains(bridge.password))
        }

        h.handle(VpnAction.Disconnect, commandId = 2)
        assertFalse(bridge.isOpen())
        assertEquals(1, h.bridges.created.size)
    }

    @Test
    fun unreferencedBrokenSocksRouteDoesNotBlockAndRuntimeFailureReportsError() = runBlocking {
        val setup = socksSetup()
        val h = harness(setup)
        h.companion!!.installed = false
        h.handle(VpnAction.Connect, commandId = 1)
        assertEquals(VpnPhase.On, h.stateStore.state.value.phase)
        assertTrue(h.bridges.created.isEmpty())

        val second = harness(setup)
        assertTrue(second.store.update { VpnProfiles.select(setup, "p-phone") } is VpnStoreResult.Success)
        second.handle(VpnAction.Connect, commandId = 1)
        assertEquals(VpnPhase.On, second.stateStore.state.value.phase)
        second.bridges.lastFailure!!.invoke()
        val state = second.stateStore.state.value
        assertEquals(VpnPhase.On, state.phase)
        assertTrue(state.error.orEmpty().contains("Phone proxy"))
        assertTrue(second.notifier.alerts.any { it.contains("Phone proxy") })
    }

    @Test
    fun missingCompanionOrLockdownFailsClosedWithoutBridge() = runBlocking {
        val setup = socksSetup()
        val h = harness(setup)
        assertTrue(h.store.update { VpnProfiles.select(setup, "p-phone") } is VpnStoreResult.Success)
        h.companion!!.installed = false
        h.handle(VpnAction.Connect, commandId = 1)
        assertEquals(VpnPhase.Blocked, h.stateStore.state.value.phase)
        assertTrue(h.stateStore.state.value.error.orEmpty().contains("isn't installed"))
        assertTrue(h.bridges.created.isEmpty())
        assertTrue(h.engine.started.single().contains("\"no_drop\":true"))

        val shared = harness(setup)
        assertTrue(shared.store.update { VpnProfiles.select(setup, "p-phone") } is VpnStoreResult.Success)
        shared.companion!!.owners = listOf("com.example.proxy", "com.example.other")
        shared.handle(VpnAction.Connect, commandId = 1)
        assertEquals(VpnPhase.Blocked, shared.stateStore.state.value.phase)
        assertTrue(shared.stateStore.state.value.error.orEmpty().contains("shares its user ID"))
        assertTrue(shared.bridges.created.isEmpty())

        val resigned = harness(setup)
        assertTrue(resigned.store.update { VpnProfiles.select(setup, "p-phone") } is VpnStoreResult.Success)
        resigned.companion!!.identityResult = AppIdentity("b".repeat(64), emptySet())
        resigned.handle(VpnAction.Connect, commandId = 1)
        assertEquals(VpnPhase.Blocked, resigned.stateStore.state.value.phase)
        assertTrue(resigned.stateStore.state.value.error.orEmpty().contains("signing identity changed"))
        assertTrue(resigned.bridges.created.isEmpty())

        val locked = harness(setup)
        assertTrue(locked.store.update { VpnProfiles.select(setup, "p-phone") } is VpnStoreResult.Success)
        locked.flags.lockdown = true
        locked.handle(VpnAction.Connect, commandId = 1)
        assertEquals(VpnPhase.Blocked, locked.stateStore.state.value.phase)
        assertTrue(locked.stateStore.state.value.error.orEmpty().contains("Block connections without VPN"))
        assertTrue(locked.bridges.created.isEmpty())
    }

    @Test
    fun liveReloadKeepsRunningBridgeOnFailureAndClosesStaleOnlyAfterSuccess() = runBlocking {
        val setup = socksSetup()
        val h = harness(setup)
        assertTrue(h.store.update { VpnProfiles.select(setup, "p-phone") } is VpnStoreResult.Success)
        h.handle(VpnAction.Connect, commandId = 1)
        val first = h.bridges.created.single()
        assertTrue(first.isOpen())

        var failOnce = true
        h.engine.startFailure = { config ->
            if (!config.contains("\"no_drop\"") && failOnce) {
                failOnce = false
                IllegalStateException("engine failed")
            } else null
        }
        val changed = h.store.readySetup()!!.let { current ->
            current.copy(
                routes = current.routes.map { route ->
                    if (route.id == "s5") route.copy(socks5 = route.socks5!!.copy(port = 1081)) else route
                },
            )
        }
        assertTrue(h.store.update { changed } is VpnStoreResult.Success)
        h.handle(VpnAction.Reload, commandId = 2)
        assertEquals(VpnPhase.On, h.stateStore.state.value.phase)
        assertTrue(h.stateStore.state.value.error.orEmpty().contains("Couldn't apply"))
        assertTrue(first.isOpen())
        assertEquals(2, h.bridges.created.size)
        assertFalse(h.bridges.created.last().isOpen())

        h.engine.startFailure = null
        h.companion!!.installed = false
        h.handle(VpnAction.Reload, commandId = 3)
        assertEquals(VpnPhase.Blocked, h.stateStore.state.value.phase)
        assertTrue(h.stateStore.state.value.error.orEmpty().contains("isn't installed"))
        assertFalse(first.isOpen())
        assertTrue(h.engine.started.last().contains("\"no_drop\":true"))
    }

    @Test
    fun liveReloadWithNewCompanionPortClosesStaleBridgeOnlyAfterNewEngineStarts() = runBlocking {
        val initial = socksSetup()
        val h = harness(initial)
        assertTrue(h.store.update { VpnProfiles.select(initial, "p-phone") } is VpnStoreResult.Success)
        h.handle(VpnAction.Connect, commandId = 1)
        val first = h.bridges.created.single()
        var staleWasOpenDuringStart = true
        h.engine.onStart = { config ->
            if (!config.contains("\"no_drop\"") && h.engine.started.size >= 2) {
                staleWasOpenDuringStart = first.isOpen()
            }
        }
        val updated = h.store.readySetup()!!.let { current ->
            current.copy(
                routes = current.routes.map { route ->
                    if (route.id == "s5") route.copy(socks5 = route.socks5!!.copy(port = 1081)) else route
                },
            )
        }
        assertTrue(h.store.update { updated } is VpnStoreResult.Success)
        h.handle(VpnAction.Reload, commandId = 2)
        assertEquals(VpnPhase.On, h.stateStore.state.value.phase)
        assertTrue(staleWasOpenDuringStart)
        assertFalse(first.isOpen())
        assertEquals(2, h.bridges.created.size)
        assertTrue(h.engine.started.last().contains("\"server_port\":${h.bridges.created.last().port}"))
    }

    @Test
    fun compileFailureOrBridgeBindFailureRestoresPreviousConfigAndClosesNewBridge() = runBlocking {
        val setup = socksSetup()
        val h = harness(setup)
        h.handle(VpnAction.Connect, commandId = 1)
        assertEquals(VpnPhase.On, h.stateStore.state.value.phase)
        assertNull(h.stateStore.state.value.error)
        assertTrue(h.bridges.created.isEmpty())

        assertTrue(h.store.update { VpnRoutes.setDefault(it, "s5") } is VpnStoreResult.Success)
        h.bridges.failNext = true
        h.handle(VpnAction.Reload, commandId = 2)
        assertEquals(VpnPhase.On, h.stateStore.state.value.phase)
        assertTrue(h.stateStore.state.value.error.orEmpty().contains("Couldn't apply VPN settings"))
        assertTrue(h.stateStore.state.value.error.orEmpty().contains("Phone proxy"))
        assertEquals("direct-route", h.store.readySetup()!!.activeProfile?.defaultRouteId)
        assertTrue(h.engine.started.last().contains("r-direct-route"))
    }

    @Test
    fun socksRouteWithTailscaleRoutesAndPauseShutdownCloseBridge() = runBlocking {
        val tailscale = FakeTailscaleRouteGateway(
            statusResult = app.taildots.core.TailnetStatus(
                state = "running",
                signedIn = true,
                magicDnsSuffix = "example.ts.net",
                ranges = listOf("100.64.0.0/10"),
            ),
            loopbackResult = app.taildots.core.TailscaleLoopback("127.0.0.1:41000", "tsnet", "ephemeral-test"),
        )
        val setup = socksSetup().let { base ->
            base.copy(
                profiles = listOf(
                    VpnProfile(
                        INITIAL_PROFILE_ID,
                        "Default",
                        defaultRouteId = "s5",
                        apps = mapOf("com.example.app" to "tail"),
                        appSigners = mapOf("com.example.app" to "a".repeat(64)),
                    ),
                ),
                routes = base.routes + VpnRoute("tail", "Tail", ROUTE_KIND_TAILNET),
            )
        }
        val h = harness(setup, tailscale = tailscale)
        h.handle(VpnAction.Connect, commandId = 1)
        assertEquals(VpnPhase.On, h.stateStore.state.value.phase)
        val config = h.engine.started.single()
        assertTrue(config.contains("\"username\":\"tsnet\""))
        assertTrue(config.contains("\"type\":\"socks\""))
        assertTrue(config.contains("\"exclude_package\":[\"app.taildots\",\"com.example.proxy\"]"))
        assertTrue(h.bridges.created.isNotEmpty())
        val bridge = h.bridges.created.last()
        h.handle(VpnAction.Pause, commandId = 2, pauseMinutes = PAUSE_MINUTES_5)
        assertEquals(VpnPhase.Paused, h.stateStore.state.value.phase)
        assertFalse(bridge.isOpen())
        h.handle(VpnAction.Disconnect, commandId = 3)
        h.runtime.shutdown()
        assertFalse(bridge.isOpen())
    }
}
