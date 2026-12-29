package app.taildots.vpn

import app.taildots.core.TailnetPeer
import app.taildots.core.TailnetStatus
import app.taildots.core.TailscaleLoopback
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VpnRuntimeTest {
    private val tempDirs = mutableListOf<File>()

    @After
    fun cleanup() {
        tempDirs.forEach { it.deleteRecursively() }
    }

    private fun tempDir(): File =
        Files.createTempDirectory("taildots-vpn-runtime").toFile().also { tempDirs += it }

    private fun routeSetup(activeRoute: String = "a"): VpnSetup = VpnSetup(
        routes = listOf(
            VpnRoute("a", "Route A", "test"),
            VpnRoute("b", "Route B", "test"),
        ),
        profiles = listOf(
            VpnProfile(INITIAL_PROFILE_ID, "Default", defaultRouteId = if (activeRoute == "a") "a" else activeRoute),
            VpnProfile("p-second", "Second", defaultRouteId = "b"),
        ),
        activeProfileId = INITIAL_PROFILE_ID,
    )

    private fun harness(
        initialSetup: VpnSetup? = null,
        routeCompiler: RouteCompiler = FakeRouteCompiler(),
        seedStore: (VpnStore) -> Unit = {},
        tailscale: FakeTailscaleRouteGateway? = null,
    ): RuntimeHarness {
        val dir = tempDir()
        val keys = InMemoryVpnKeyProvider()
        val store = VpnStore(dir, keys)
        store.load()
        if (initialSetup != null) {
            assertTrue(store.update { initialSetup } is VpnStoreResult.Success)
        }
        seedStore(store)
        val compiler = Compiler(mapOf("test" to routeCompiler))
        return RuntimeHarness(
            store = store,
            compiler = compiler,
            engine = FakeVpnEngine(),
            host = FakeTunHost(),
            stateStore = VpnStateStore(),
            notifier = FakeVpnNotifier(),
            markers = FakeVpnMarkers(),
            scheduler = FakeVpnScheduler(),
            clock = FakeVpnClock(),
            consent = FakeVpnConsentChecker(),
            flags = FakeVpnFlagsProvider(),
            tailscale = tailscale,
        )
    }

    @Test
    fun connectMissingDefaultEntersBlockAllWithReadableErrorAndFlags() = runBlocking {
        val h = harness()
        h.flags.alwaysOn = true
        h.flags.lockdown = true
        h.handle(VpnAction.Connect, commandId = 1)
        val state = h.stateStore.state.value
        assertEquals(VpnPhase.Blocked, state.phase)
        assertTrue(state.error.orEmpty().contains("default route"))
        assertTrue(state.alwaysOn)
        assertTrue(state.lockdown)
        assertEquals(1, h.engine.validated.size)
        assertEquals(1, h.engine.started.size)
        assertTrue(h.engine.validated.single().contains("\"no_drop\":true"))
        assertEquals("validate:${h.engine.validated.single()}", h.engine.events.first())
        assertEquals("start:${h.engine.started.single()}", h.engine.events.last())
        assertTrue(h.notifier.lastState?.phase == VpnPhase.Blocked)
        assertTrue(h.notifier.lastState?.error.orEmpty().contains("default route"))

        h.handle(VpnAction.Disconnect, commandId = 2)
        assertEquals(VpnPhase.Off, h.stateStore.state.value.phase)
        assertNull(h.stateStore.state.value.error)
        assertTrue(h.notifier.cancelCalls >= 1)
        assertEquals(1, h.stopRequests)
    }

    @Test
    fun connectValidProfileValidatesBeforeStartAndShowsOn() = runBlocking {
        val h = harness(routeSetup())
        h.flags.alwaysOn = true
        h.handle(VpnAction.Connect, commandId = 1)
        val state = h.stateStore.state.value
        assertEquals(VpnPhase.On, state.phase)
        assertNull(state.error)
        assertTrue(state.alwaysOn)
        assertEquals(2, h.engine.events.size)
        assertTrue(h.engine.events[0].startsWith("validate:"))
        assertTrue(h.engine.events[1].startsWith("start:"))
        assertTrue(h.engine.started.single().contains("\"r-a\""))
        assertEquals(VpnPhase.On, h.notifier.lastState?.phase)
    }

    @Test
    fun validationOrStartFailureFallsBackToBlockAllWithoutLeakingEngineErrors() = runBlocking {
        val validateHarness = harness(routeSetup())
        validateHarness.engine.validateFailure = { config ->
            if (!config.contains("\"no_drop\"")) IllegalStateException("private-key-material endpoint 10.1.2.3")
            else null
        }
        validateHarness.handle(VpnAction.Connect, commandId = 1)
        val validateState = validateHarness.stateStore.state.value
        assertEquals(VpnPhase.Blocked, validateState.phase)
        assertTrue(validateState.error.orEmpty().contains("couldn't be validated"))
        assertFalse(validateState.error.orEmpty().contains("private-key-material"))
        assertFalse(validateState.error.orEmpty().contains("10.1.2.3"))
        assertFalse(validateHarness.notifier.lastState?.error.orEmpty().contains("private-key-material"))
        assertFalse(validateHarness.notifier.lastState?.error.orEmpty().contains("10.1.2.3"))
        assertTrue(validateHarness.engine.started.single().contains("\"no_drop\":true"))

        val startHarness = harness(routeSetup())
        startHarness.engine.startFailure = { config ->
            if (!config.contains("\"no_drop\"")) IllegalStateException("secret endpoint") else null
        }
        startHarness.handle(VpnAction.Connect, commandId = 1)
        val startState = startHarness.stateStore.state.value
        assertEquals(VpnPhase.Blocked, startState.phase)
        assertTrue(startState.error.orEmpty().contains("engine couldn't start"))
        assertFalse(startState.error.orEmpty().contains("secret"))
        assertTrue(startHarness.engine.started.last().contains("\"no_drop\":true"))
    }

    @Test
    fun pausePersistsDeadlineStopsEngineAndDuplicatePauseDoesNothing() = runBlocking {
        val h = harness(routeSetup())
        h.handle(VpnAction.Connect, commandId = 1)
        h.clock.now = 1_700_000_000_000L
        h.clock.elapsed = 20_000L
        h.clock.boot = 3
        h.scheduler.exact = true
        h.handle(VpnAction.Pause, pauseMinutes = PAUSE_MINUTES_5)
        val paused = h.stateStore.state.value
        assertEquals(VpnPhase.Paused, paused.phase)
        assertEquals(h.clock.now + 5 * 60_000L, paused.pauseUntil)
        assertFalse(paused.pauseApprox)
        assertNotNull(h.markers.mark)
        val mark = h.markers.mark!!
        assertEquals(h.clock.now + 5 * 60_000L, mark.deadlineEpochMs)
        assertEquals(h.clock.elapsed + 5 * 60_000L, mark.wakeElapsedMs)
        assertEquals(3, mark.bootCount)
        assertTrue(mark.exact)
        assertEquals(1, h.scheduler.scheduled.size)
        assertTrue(h.engine.closeCalls >= 1)
        assertTrue(h.host.closeCalls >= 1)
        assertEquals(VpnPhase.Paused, h.notifier.lastState?.phase)

        h.handle(VpnAction.Pause, pauseMinutes = PAUSE_MINUTES_15)
        assertEquals(1, h.markers.saveCalls)
        assertEquals(1, h.scheduler.scheduled.size)
        assertEquals(paused, h.stateStore.state.value)

        h.clock.now += 60_000L
        h.handle(VpnAction.Resume, commandId = 2)
        assertEquals(VpnPhase.On, h.stateStore.state.value.phase)
        assertNull(h.markers.mark)
        assertEquals(1, h.scheduler.scheduled.size)
        assertTrue(h.scheduler.cancelCalls >= 1)
    }

    @Test
    fun inexactPauseIsApproximateAndBlockedPauseAndDisconnectWork() = runBlocking {
        val h = harness()
        h.scheduler.exact = false
        h.handle(VpnAction.Connect, commandId = 1)
        assertEquals(VpnPhase.Blocked, h.stateStore.state.value.phase)
        h.handle(VpnAction.Pause, pauseMinutes = PAUSE_MINUTES_60)
        val state = h.stateStore.state.value
        assertEquals(VpnPhase.Paused, state.phase)
        assertTrue(state.pauseApprox)
        assertFalse(h.markers.mark!!.exact)
        assertEquals(1, h.notifier.states.last().let { if (it.phase == VpnPhase.Paused) 1 else 0 })

        h.handle(VpnAction.Disconnect, commandId = 2)
        assertEquals(VpnPhase.Off, h.stateStore.state.value.phase)
        assertNull(h.markers.mark)
        assertNull(h.stateStore.state.value.pauseUntil)
    }

    @Test
    fun timedResumeAlarmDueConnectsAndStaleOrEarlyAlarmDoesNot() = runBlocking {
        val h = harness(routeSetup())
        h.handle(VpnAction.Connect, commandId = 1)
        val startedBefore = h.engine.started.size
        h.clock.elapsed = 100_000L
        h.handle(VpnAction.Pause, pauseMinutes = PAUSE_MINUTES_5)
        val mark = h.markers.mark!!
        val paused = h.stateStore.state.value
        assertEquals(VpnPhase.Paused, paused.phase)

        h.handle(VpnAction.ResumeAlarm, pauseId = mark.pauseId + 99, wakeElapsedMs = mark.wakeElapsedMs)
        assertEquals(VpnPhase.Paused, h.stateStore.state.value.phase)
        assertEquals(startedBefore, h.engine.started.size)

        h.clock.elapsed = mark.wakeElapsedMs - 1_000L
        h.handle(VpnAction.ResumeAlarm, pauseId = mark.pauseId, wakeElapsedMs = mark.wakeElapsedMs)
        assertEquals(VpnPhase.Paused, h.stateStore.state.value.phase)
        assertEquals(startedBefore, h.engine.started.size)
        assertEquals(2, h.scheduler.scheduled.size)

        h.clock.elapsed = mark.wakeElapsedMs
        h.clock.now += 5 * 60_000L
        h.handle(VpnAction.ResumeAlarm, pauseId = mark.pauseId, wakeElapsedMs = mark.wakeElapsedMs)
        assertEquals(VpnPhase.On, h.stateStore.state.value.phase)
        assertEquals(startedBefore + 1, h.engine.started.size)
        assertNull(h.markers.mark)
    }

    @Test
    fun manualResumeCancelsTimerAndStaleAlarmAfterDisconnectIgnored() = runBlocking {
        val h = harness(routeSetup())
        h.handle(VpnAction.Connect, commandId = 1)
        h.clock.elapsed = 50_000L
        h.handle(VpnAction.Pause, pauseMinutes = PAUSE_MINUTES_15)
        val mark = h.markers.mark!!
        h.handle(VpnAction.Resume, commandId = 2)
        assertEquals(VpnPhase.On, h.stateStore.state.value.phase)
        assertTrue(h.scheduler.cancelCalls >= 1)
        val started = h.engine.started.size
        h.clock.elapsed = mark.wakeElapsedMs + 1_000L
        h.handle(VpnAction.ResumeAlarm, pauseId = mark.pauseId, wakeElapsedMs = mark.wakeElapsedMs)
        assertEquals(VpnPhase.On, h.stateStore.state.value.phase)
        assertEquals(started, h.engine.started.size)

        h.handle(VpnAction.Pause, pauseMinutes = PAUSE_MINUTES_5)
        val oldMark = h.markers.mark!!
        h.handle(VpnAction.Disconnect, commandId = 3)
        val afterDisconnect = h.engine.started.size
        h.clock.elapsed = oldMark.wakeElapsedMs + 1_000L
        h.handle(VpnAction.ResumeAlarm, pauseId = oldMark.pauseId, wakeElapsedMs = oldMark.wakeElapsedMs)
        assertEquals(VpnPhase.Off, h.stateStore.state.value.phase)
        assertEquals(afterDisconnect, h.engine.started.size)
    }

    @Test
    fun timedResumeWithoutConsentFailsClosedWithErrorNotification() = runBlocking {
        val h = harness(routeSetup())
        h.handle(VpnAction.Connect, commandId = 1)
        h.clock.elapsed = 100_000L
        h.handle(VpnAction.Pause, pauseMinutes = PAUSE_MINUTES_5)
        val mark = h.markers.mark!!
        h.consent.granted = false
        h.clock.elapsed = mark.wakeElapsedMs
        h.clock.now += 5 * 60_000L
        val startedBefore = h.engine.started.size
        h.handle(VpnAction.ResumeAlarm, pauseId = mark.pauseId, wakeElapsedMs = mark.wakeElapsedMs)
        assertEquals(VpnPhase.Off, h.stateStore.state.value.phase)
        assertEquals(VPN_NO_CONSENT_MESSAGE, h.stateStore.state.value.error)
        assertTrue(h.notifier.alerts.contains(VPN_NO_CONSENT_MESSAGE))
        assertNull(h.markers.mark)
        assertEquals(startedBefore, h.engine.started.size)
        assertEquals(1, h.stopRequests)

        val locked = harness(routeSetup())
        locked.flags.lockdown = true
        locked.handle(VpnAction.Connect, commandId = 1)
        locked.clock.elapsed = 100_000L
        locked.handle(VpnAction.Pause, pauseMinutes = PAUSE_MINUTES_5)
        val lockedMark = locked.markers.mark!!
        locked.consent.granted = false
        locked.clock.elapsed = lockedMark.wakeElapsedMs
        locked.handle(
            VpnAction.ResumeAlarm,
            pauseId = lockedMark.pauseId,
            wakeElapsedMs = lockedMark.wakeElapsedMs,
        )
        assertEquals(VpnPhase.Blocked, locked.stateStore.state.value.phase)
        assertEquals(VPN_NO_CONSENT_MESSAGE, locked.stateStore.state.value.error)
        assertTrue(locked.stateStore.state.value.lockdown)
        assertEquals(VpnPhase.Blocked, locked.notifier.lastState?.phase)
    }

    @Test
    fun restoreHandlesPendingPauseExpiredPauseAndAlwaysOnBlockAll() = runBlocking {
        val pending = harness(routeSetup())
        pending.clock.now = 1_700_000_000_000L
        pending.clock.elapsed = 100_000L
        pending.clock.boot = 5
        pending.markers.mark = VpnPauseMark(
            pauseId = 77L,
            deadlineEpochMs = pending.clock.now + 60_000L,
            wakeElapsedMs = pending.clock.elapsed + 60_000L,
            bootCount = 5,
            exact = true,
        )
        pending.handle(VpnAction.Restore)
        val pausedState = pending.stateStore.state.value
        assertEquals(VpnPhase.Paused, pausedState.phase)
        assertEquals(1_700_000_060_000L, pausedState.pauseUntil)
        assertEquals(0, pending.engine.started.size)
        assertEquals(1, pending.scheduler.scheduled.size)

        val inexact = harness(routeSetup())
        inexact.clock.now = 1_700_000_000_000L
        inexact.clock.elapsed = 100_000L
        inexact.clock.boot = 5
        inexact.scheduler.exact = false
        inexact.markers.mark = VpnPauseMark(
            pauseId = 79L,
            deadlineEpochMs = inexact.clock.now + 60_000L,
            wakeElapsedMs = inexact.clock.elapsed + 60_000L,
            bootCount = 5,
            exact = true,
        )
        inexact.handle(VpnAction.Restore)
        val inexactState = inexact.stateStore.state.value
        assertEquals(VpnPhase.Paused, inexactState.phase)
        assertTrue(inexactState.pauseApprox)

        val expired = harness(routeSetup())
        expired.clock.now = 1_700_000_100_000L
        expired.clock.elapsed = 100_000L
        expired.clock.boot = 5
        expired.markers.mark = VpnPauseMark(
            pauseId = 78L,
            deadlineEpochMs = expired.clock.now - 1_000L,
            wakeElapsedMs = expired.clock.elapsed - 1_000L,
            bootCount = 5,
            exact = true,
        )
        expired.handle(VpnAction.Restore)
        assertEquals(VpnPhase.On, expired.stateStore.state.value.phase)
        assertNull(expired.markers.mark)
        assertEquals(1, expired.engine.started.size)

        val alwaysOn = harness()
        alwaysOn.flags.alwaysOn = true
        alwaysOn.handle(VpnAction.Restore)
        assertEquals(VpnPhase.Blocked, alwaysOn.stateStore.state.value.phase)
        assertTrue(alwaysOn.stateStore.state.value.alwaysOn)
        assertTrue(alwaysOn.engine.started.single().contains("\"no_drop\":true"))
    }

    @Test
    fun systemRevokeTearsDownToOffWithReasonAndShutdownPreservesIt() = runBlocking {
        val h = harness(routeSetup())
        h.handle(VpnAction.Connect, commandId = 1)
        h.handle(VpnAction.Revoke)
        val state = h.stateStore.state.value
        assertEquals(VpnPhase.Off, state.phase)
        assertEquals(VPN_TAKEN_MESSAGE, state.error)
        assertTrue(h.scheduler.cancelCalls >= 1)
        assertNull(h.markers.mark)
        assertTrue(h.notifier.cancelCalls >= 1)
        assertTrue(h.stopRequests >= 1)
        assertTrue(h.engine.closeCalls >= 1)

        h.runtime.shutdown()
        assertEquals(VpnPhase.Off, h.stateStore.state.value.phase)
        assertEquals(VPN_TAKEN_MESSAGE, h.stateStore.state.value.error)

        val running = harness(routeSetup())
        running.handle(VpnAction.Connect, commandId = 1)
        running.runtime.shutdown()
        assertEquals(VpnPhase.Off, running.stateStore.state.value.phase)
        assertNull(running.stateStore.state.value.error)
    }

    @Test
    fun liveReloadSuccessAppliesNewConfigAndShowsApplyingState() = runBlocking {
        val h = harness(routeSetup())
        h.handle(VpnAction.Connect, commandId = 1)
        val before = h.engine.started.size
        var applyingObserved = false
        h.engine.onValidate = { config ->
            if (h.engine.started.isNotEmpty() && config.contains("\"r-b\"")) {
                applyingObserved = h.stateStore.state.value.applying
            }
        }
        val setup = h.store.readySetup()!!
        assertTrue(h.store.update { VpnProfiles.select(setup, "p-second") } is VpnStoreResult.Success)
        h.handle(VpnAction.Reload, commandId = 2)
        val state = h.stateStore.state.value
        assertEquals(VpnPhase.On, state.phase)
        assertNull(state.error)
        assertFalse(state.applying)
        assertTrue(applyingObserved)
        assertEquals(before + 1, h.engine.started.size)
        assertTrue(h.engine.started.last().contains("\"r-b\""))
    }

    @Test
    fun failedProfileSwitchRollsBackSelectionAndConfig() = runBlocking {
        val h = harness(routeSetup())
        h.handle(VpnAction.Connect, commandId = 1)
        val setup = h.store.readySetup()!!
        assertTrue(h.store.update { VpnProfiles.select(setup, "p-second") } is VpnStoreResult.Success)
        h.engine.validateFailure = { config ->
            if (config.contains("\"r-b\"")) IllegalStateException("private route secret 10.9.8.7") else null
        }
        val startsBefore = h.engine.started.size
        h.handle(VpnAction.Reload, commandId = 2)
        val state = h.stateStore.state.value
        assertEquals(VpnPhase.On, state.phase)
        assertTrue(state.error.orEmpty().contains("Couldn't switch profile"))
        assertFalse(state.error.orEmpty().contains("10.9.8.7"))
        assertFalse(state.applying)
        assertEquals(INITIAL_PROFILE_ID, h.store.readySetup()!!.activeProfileId)
        assertEquals(startsBefore + 1, h.engine.started.size)
        assertTrue(h.engine.started.last().contains("\"r-a\""))
    }

    @Test
    fun failedRollbackEntersBlockAllAndKeepsControlsAvailable() = runBlocking {
        val h = harness(routeSetup())
        h.handle(VpnAction.Connect, commandId = 1)
        val setup = h.store.readySetup()!!
        assertTrue(h.store.update { VpnProfiles.select(setup, "p-second") } is VpnStoreResult.Success)
        h.engine.startFailure = { config ->
            if (!config.contains("\"no_drop\"")) IllegalStateException("engine broken") else null
        }
        h.handle(VpnAction.Reload, commandId = 2)
        val state = h.stateStore.state.value
        assertEquals(VpnPhase.Blocked, state.phase)
        assertTrue(state.error.orEmpty().contains("Couldn't switch profile"))
        assertTrue(state.error.orEmpty().contains("couldn't be restored"))
        assertFalse(state.applying)
        assertTrue(h.engine.started.last().contains("\"no_drop\":true"))
        assertEquals(INITIAL_PROFILE_ID, h.store.readySetup()!!.activeProfileId)

        h.handle(VpnAction.Pause, pauseMinutes = PAUSE_MINUTES_5)
        assertEquals(VpnPhase.Paused, h.stateStore.state.value.phase)
        h.handle(VpnAction.Disconnect, commandId = 3)
        assertEquals(VpnPhase.Off, h.stateStore.state.value.phase)
    }

    @Test
    fun unreadableStoreConnectAndReloadRunBlockAllWithoutOverwrite() = runBlocking {
        val dir = tempDir()
        val keys = InMemoryVpnKeyProvider()
        val seed = VpnStore(dir, keys)
        seed.load()
        val file = File(dir, "setup.bin")
        val corrupt = "corrupt-vpn-file".toByteArray()
        file.writeBytes(corrupt)
        val store = VpnStore(dir, keys)
        val unreadable = store.load()
        assertTrue(unreadable is VpnStoreState.Unreadable)
        val h = RuntimeHarness(
            store = store,
            compiler = Compiler(),
            engine = FakeVpnEngine(),
            host = FakeTunHost(),
            stateStore = VpnStateStore(),
            notifier = FakeVpnNotifier(),
            markers = FakeVpnMarkers(),
            scheduler = FakeVpnScheduler(),
            clock = FakeVpnClock(),
            consent = FakeVpnConsentChecker(),
            flags = FakeVpnFlagsProvider(alwaysOn = true),
        )
        h.handle(VpnAction.Connect, commandId = 1)
        assertEquals(VpnPhase.Blocked, h.stateStore.state.value.phase)
        assertTrue(h.stateStore.state.value.error.orEmpty().contains("can't be read"))
        assertTrue(h.engine.started.single().contains("\"no_drop\":true"))
        assertTrue(corrupt.contentEquals(file.readBytes()))
    }

    @Test
    fun staleControllerCommandCannotOverrideNewerState() = runBlocking {
        val h = harness(routeSetup())
        h.handle(VpnAction.Connect, commandId = 10)
        assertEquals(VpnPhase.On, h.stateStore.state.value.phase)
        h.handle(VpnAction.Disconnect, commandId = 11)
        assertEquals(VpnPhase.Off, h.stateStore.state.value.phase)
        val starts = h.engine.started.size
        h.handle(VpnAction.Connect, commandId = 9)
        assertEquals(VpnPhase.Off, h.stateStore.state.value.phase)
        assertEquals(starts, h.engine.started.size)
    }

    @Test
    fun appProblemAtConnectEntersBlockAllWithReadableDetailAndNoAppInPublicError() = runBlocking {
        val setup = VpnSetup(
            routes = listOf(VpnRoute("a", "Route A", "test")),
            profiles = listOf(
                VpnProfile(
                    INITIAL_PROFILE_ID,
                    "Default",
                    defaultRouteId = "a",
                    apps = mapOf("com.example.alpha" to DIRECT),
                    appSigners = mapOf("com.example.alpha" to "a".repeat(64)),
                ),
            ),
            activeProfileId = INITIAL_PROFILE_ID,
        )
        val gateway = FakeAppGateway(
            installedPackages = mapOf("com.example.alpha" to 10101),
            identities = mapOf("com.example.alpha" to AppIdentity("b".repeat(64), emptySet())),
            appLabels = mapOf("com.example.alpha" to "Alpha"),
        )
        val h = RuntimeHarness(
            store = VpnStore(tempDir(), InMemoryVpnKeyProvider()).also { store ->
                store.load()
                assertTrue(store.update { setup } is VpnStoreResult.Success)
            },
            compiler = Compiler(mapOf("test" to FakeRouteCompiler())),
            engine = FakeVpnEngine(),
            host = FakeTunHost(),
            stateStore = VpnStateStore(),
            notifier = FakeVpnNotifier(),
            markers = FakeVpnMarkers(),
            scheduler = FakeVpnScheduler(),
            clock = FakeVpnClock(),
            consent = FakeVpnConsentChecker(),
            flags = FakeVpnFlagsProvider(),
            apps = gateway,
        )
        h.handle(VpnAction.Connect, commandId = 1)
        val state = h.stateStore.state.value
        assertEquals(VpnPhase.Blocked, state.phase)
        assertEquals(APP_ROUTING_BLOCKED_MESSAGE, state.error)
        assertTrue(state.detail.orEmpty().contains("Alpha"))
        assertTrue(state.detail.orEmpty().contains("signing identity changed"))
        assertTrue(h.engine.started.single().contains("\"no_drop\":true"))
    }

    @Test
    fun flagsChangeUpdatesStateAndReloadsWhenLockdownChanges() = runBlocking {
        val h = harness(routeSetup())
        h.handle(VpnAction.Connect, commandId = 1)
        val validatedBefore = h.engine.validated.size
        h.flags.alwaysOn = true
        h.flags.lockdown = true
        h.handle(VpnAction.Flags)
        val state = h.stateStore.state.value
        assertEquals(VpnPhase.On, state.phase)
        assertTrue(state.alwaysOn)
        assertTrue(state.lockdown)
        assertTrue(h.engine.validated.size >= validatedBefore + 1)
    }

    private fun tailscaleStatus(exitOnline: Boolean = true, signedIn: Boolean = true): TailnetStatus = TailnetStatus(
        state = if (signedIn) "running" else "needs_login",
        signedIn = signedIn,
        magicDnsSuffix = "example.ts.net",
        ranges = listOf("100.64.0.0/10", "192.168.1.0/24"),
        peers = listOf(
            TailnetPeer(
                nodeId = "exit-1",
                name = "exit-one",
                ips = listOf("100.64.0.9"),
                online = exitOnline,
                exitNodeOption = true,
                exitNode = true,
            ),
        ),
    )

    private fun tailscaleSetup(defaultRouteId: String = "r-tailnet", assignments: Map<String, String> = emptyMap()): VpnSetup =
        VpnSetup(
            routes = listOf(
                VpnRoute("r-tailnet", "Tailnet", ROUTE_KIND_TAILNET),
                VpnRoute("r-exit", "Office exit", ROUTE_KIND_TAILSCALE_EXIT, "exit-1", "exit-one"),
                VpnRoute("r-test", "Route A", "test"),
            ),
            profiles = listOf(
                VpnProfile(
                    id = INITIAL_PROFILE_ID,
                    name = "Default",
                    defaultRouteId = defaultRouteId,
                    apps = assignments,
                ),
                VpnProfile("p-second", "Second", defaultRouteId = "r-test"),
            ),
            activeProfileId = INITIAL_PROFILE_ID,
        )

    @Test
    fun tailscaleExitConnectAppliesExitPreferenceBeforeEngineStart() = runBlocking {
        val gateway = FakeTailscaleRouteGateway(statusResult = tailscaleStatus())
        val h = harness(tailscaleSetup(defaultRouteId = "r-exit"), tailscale = gateway)
        h.handle(VpnAction.Connect, commandId = 1)
        val state = h.stateStore.state.value
        assertEquals(VpnPhase.On, state.phase)
        assertNull(state.error)
        assertEquals(listOf("exit-1"), gateway.setExitCalls)
        assertEquals(0, gateway.clearExitCalls.size)
        assertEquals(1, gateway.loopbackCalls.size)
        val config = h.engine.started.single()
        assertTrue(config.contains("\"tag\":\"$TS_TAG\""))
        assertTrue(config.contains("\"username\":\"tsnet\""))
        assertTrue(config.contains(Compiler.TS_EXIT_DNS_TAG))
        assertFalse(config.contains("\"no_drop\":true"))
    }

    @Test
    fun tailnetConnectUsesSharedLoopbackAndClearsNoExitPreference() = runBlocking {
        val gateway = FakeTailscaleRouteGateway(
            statusResult = tailscaleStatus().copy(currentExitNodeId = "exit-old"),
        )
        val h = harness(
            tailscaleSetup(defaultRouteId = "r-tailnet", assignments = mapOf("com.example.exit" to "r-exit")),
            tailscale = gateway,
        )
        h.handle(VpnAction.Connect, commandId = 1)
        assertEquals(VpnPhase.On, h.stateStore.state.value.phase)
        assertEquals(listOf("exit-1"), gateway.setExitCalls)
        val config = h.engine.started.single()
        assertTrue(config.contains(Compiler.TS_TAILNET_DNS_TAG))
        assertTrue(config.contains("192.168.1.0/24"))
        assertTrue(config.contains("\"domain_suffix\":[\"example.ts.net\"]"))
        assertEquals(1, h.engine.started.size)
    }

    @Test
    fun tailscaleSignedOutOrOfflineExitConnectEntersBlockAllWithoutApplyingPreference() = runBlocking {
        val signedOut = FakeTailscaleRouteGateway(statusResult = tailscaleStatus(signedIn = false))
        val hSignedOut = harness(tailscaleSetup(defaultRouteId = "r-tailnet"), tailscale = signedOut)
        hSignedOut.handle(VpnAction.Connect, commandId = 1)
        val signedOutState = hSignedOut.stateStore.state.value
        assertEquals(VpnPhase.Blocked, signedOutState.phase)
        assertTrue(signedOutState.error.orEmpty().contains("signed out"))
        assertTrue(signedOut.setExitCalls.isEmpty())
        assertTrue(signedOut.loopbackCalls.isEmpty())
        assertTrue(hSignedOut.engine.started.single().contains("\"no_drop\":true"))

        val offline = FakeTailscaleRouteGateway(statusResult = tailscaleStatus(exitOnline = false))
        val hOffline = harness(tailscaleSetup(defaultRouteId = "r-exit"), tailscale = offline)
        hOffline.handle(VpnAction.Connect, commandId = 1)
        val offlineState = hOffline.stateStore.state.value
        assertEquals(VpnPhase.Blocked, offlineState.phase)
        assertTrue(offlineState.error.orEmpty().contains("offline"))
        assertTrue(offline.setExitCalls.isEmpty())
        assertTrue(hOffline.engine.started.single().contains("\"no_drop\":true"))
        assertFalse(offlineState.error.orEmpty().contains("ephemeral-test-proxy"))
    }

    @Test
    fun loopbackFailureConnectEntersBlockAllWithReadableError() = runBlocking {
        val gateway = FakeTailscaleRouteGateway(statusResult = tailscaleStatus()).apply {
            loopbackError = IllegalStateException("ephemeral-test-proxy leaked")
        }
        val h = harness(tailscaleSetup(defaultRouteId = "r-tailnet"), tailscale = gateway)
        h.handle(VpnAction.Connect, commandId = 1)
        val state = h.stateStore.state.value
        assertEquals(VpnPhase.Blocked, state.phase)
        assertTrue(state.error.orEmpty().contains("bridge couldn't be started"))
        assertFalse(state.error.orEmpty().contains("ephemeral-test-proxy"))
        assertFalse(h.notifier.lastState?.error.orEmpty().contains("ephemeral-test-proxy"))
    }

    @Test
    fun liveReloadExitPreferenceFailureRestoresPreviousPreferenceAndConfig() = runBlocking {
        val gateway = FakeTailscaleRouteGateway(statusResult = tailscaleStatus())
        val h = harness(tailscaleSetup(defaultRouteId = "r-test"), tailscale = gateway)
        h.handle(VpnAction.Connect, commandId = 1)
        assertEquals(VpnPhase.On, h.stateStore.state.value.phase)
        assertTrue(gateway.setExitCalls.isEmpty())

        val setup = h.store.readySetup()!!
        assertTrue(h.store.update { VpnRoutes.setDefault(setup, "r-exit") } is VpnStoreResult.Success)
        gateway.setExitHandler = { IllegalStateException("pref write failed") }
        val startsBefore = h.engine.started.size
        h.handle(VpnAction.Reload, commandId = 2)
        val state = h.stateStore.state.value
        assertEquals(VpnPhase.On, state.phase)
        assertTrue(state.error.orEmpty().contains("exit node preference couldn't be applied"))
        assertFalse(state.error.orEmpty().contains("pref write failed"))
        assertEquals(startsBefore + 1, h.engine.started.size)
        assertTrue(h.engine.started.last().contains("r-r-test"))
        assertEquals(1, gateway.clearExitCalls.size)
    }

    @Test
    fun liveReloadExitApplyAndRestoreFailureEntersBlockAll() = runBlocking {
        val gateway = FakeTailscaleRouteGateway(statusResult = tailscaleStatus())
        val h = harness(tailscaleSetup(defaultRouteId = "r-test"), tailscale = gateway)
        h.handle(VpnAction.Connect, commandId = 1)
        val setup = h.store.readySetup()!!
        assertTrue(h.store.update { VpnRoutes.setDefault(setup, "r-exit") } is VpnStoreResult.Success)
        gateway.setExitHandler = { IllegalStateException("set failed") }
        gateway.clearExitHandler = { IllegalStateException("restore failed") }
        h.handle(VpnAction.Reload, commandId = 2)
        val state = h.stateStore.state.value
        assertEquals(VpnPhase.Blocked, state.phase)
        assertTrue(state.error.orEmpty().contains("exit node preference"))
        assertTrue(state.error.orEmpty().contains("couldn't be restored"))
        assertTrue(h.engine.started.last().contains("\"no_drop\":true"))
    }

    @Test
    fun liveReloadEngineFailureRestoresPreviousPreferenceAndSuccessClearsPref() = runBlocking {
        val gateway = FakeTailscaleRouteGateway(statusResult = tailscaleStatus())
        val h = harness(tailscaleSetup(defaultRouteId = "r-test"), tailscale = gateway)
        h.handle(VpnAction.Connect, commandId = 1)
        val setup = h.store.readySetup()!!
        assertTrue(h.store.update { VpnRoutes.setDefault(setup, "r-exit") } is VpnStoreResult.Success)
        var failExitStart = true
        h.engine.startFailure = { config ->
            if (failExitStart && config.contains("\"tag\":\"$TS_TAG\"")) IllegalStateException("engine failed") else null
        }
        h.handle(VpnAction.Reload, commandId = 2)
        assertEquals(VpnPhase.On, h.stateStore.state.value.phase)
        assertTrue(h.stateStore.state.value.error.orEmpty().contains("Couldn't apply VPN settings"))
        assertEquals(listOf("exit-1"), gateway.setExitCalls)
        assertEquals(1, gateway.clearExitCalls.size)
        assertTrue(h.engine.started.last().contains("r-r-test"))
        assertFalse(h.engine.started.last().contains("\"tag\":\"$TS_TAG\""))
        assertEquals("r-test", h.store.readySetup()!!.activeProfile?.defaultRouteId)

        failExitStart = false
        assertTrue(h.store.update { VpnRoutes.setDefault(it, "r-exit") } is VpnStoreResult.Success)
        h.handle(VpnAction.Reload, commandId = 3)
        assertEquals(VpnPhase.On, h.stateStore.state.value.phase)
        assertEquals(2, gateway.setExitCalls.size)
        assertTrue(h.engine.started.last().contains("\"tag\":\"$TS_TAG\""))
        assertTrue(h.engine.started.last().contains(Compiler.TS_EXIT_DNS_TAG))

        assertTrue(h.store.update { VpnRoutes.setDefault(it, "r-test") } is VpnStoreResult.Success)
        h.handle(VpnAction.Reload, commandId = 4)
        assertEquals(VpnPhase.On, h.stateStore.state.value.phase)
        assertEquals(2, gateway.clearExitCalls.size)
        assertFalse(h.engine.started.last().contains("\"tag\":\"$TS_TAG\""))
        assertTrue(h.engine.started.last().contains("r-r-test"))

        h.handle(VpnAction.Disconnect, commandId = 5)
        assertEquals(VpnPhase.Off, h.stateStore.state.value.phase)
        assertEquals(3, gateway.clearExitCalls.size)
    }

    @Test
    fun tailscaleConnectFailureAfterPrefAppliedRestoresPreferenceOrBlocksIfRestoreFails() = runBlocking {
        val gateway = FakeTailscaleRouteGateway(statusResult = tailscaleStatus())
        val h = harness(tailscaleSetup(defaultRouteId = "r-exit"), tailscale = gateway)
        h.engine.startFailure = { config ->
            if (!config.contains("\"no_drop\":true")) IllegalStateException("engine start failed") else null
        }
        h.handle(VpnAction.Connect, commandId = 1)
        assertEquals(VpnPhase.Blocked, h.stateStore.state.value.phase)
        assertEquals(listOf("exit-1"), gateway.setExitCalls)
        assertEquals(1, gateway.clearExitCalls.size)

        val restoreFail = FakeTailscaleRouteGateway(statusResult = tailscaleStatus())
        restoreFail.clearExitHandler = { IllegalStateException("clear failed") }
        val h2 = harness(tailscaleSetup(defaultRouteId = "r-exit"), tailscale = restoreFail)
        h2.engine.startFailure = { config ->
            if (!config.contains("\"no_drop\":true")) IllegalStateException("engine start failed") else null
        }
        h2.handle(VpnAction.Connect, commandId = 1)
        assertEquals(VpnPhase.Blocked, h2.stateStore.state.value.phase)
        assertTrue(h2.stateStore.state.value.error.orEmpty().contains("preference"))
    }

    @Test
    fun tailscaleSecretsNodeIdsAndConfigStayOutOfNotifications() = runBlocking {
        val gateway = FakeTailscaleRouteGateway(
            statusResult = tailscaleStatus(),
            loopbackResult = TailscaleLoopback(
                address = "127.0.0.1:41000",
                username = "tsnet",
                password = "ephemeral-test-proxy",
            ),
        )
        val h = harness(tailscaleSetup(defaultRouteId = "r-exit"), tailscale = gateway)
        h.handle(VpnAction.Connect, commandId = 1)
        assertEquals(VpnPhase.On, h.stateStore.state.value.phase)
        val forbidden = listOf(
            "ephemeral-test-proxy",
            "127.0.0.1",
            "tsnet",
            "tskey-auth",
            TS_TAG,
            Compiler.TS_TAILNET_DNS_TAG,
            Compiler.TS_EXIT_DNS_TAG,
            "exit-1",
        )
        fun scan(label: String, value: String) {
            for (secret in forbidden) {
                assertFalse("$label leaked $secret: $value", value.contains(secret))
            }
        }
        scan("state error", h.stateStore.state.value.error.orEmpty())
        h.notifier.states.forEach { state ->
            scan("notification error", state.error.orEmpty())
        }
        h.notifier.alerts.forEach { alert -> scan("notification alert", alert) }

        gateway.statusResult = tailscaleStatus().copy(currentExitNodeId = "exit-1")
        gateway.setExitHandler = { IllegalStateException("set failed with ephemeral-test-proxy") }
        gateway.clearExitHandler = { IllegalStateException("restore failed with ephemeral-test-proxy") }
        assertTrue(h.store.update { VpnRoutes.setDefault(it, "r-test") } is VpnStoreResult.Success)
        h.handle(VpnAction.Reload, commandId = 2)
        assertEquals(VpnPhase.Blocked, h.stateStore.state.value.phase)
        scan("blocked state error", h.stateStore.state.value.error.orEmpty())
        h.notifier.states.forEach { state ->
            scan("blocked notification error", state.error.orEmpty())
        }
    }
}
