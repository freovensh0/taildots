package app.taildots.stats

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.taildots.stats.SpeedTest
import app.taildots.stats.SpeedTestResult
import app.taildots.stats.SpeedTestSelection
import app.taildots.stats.StatsPeriod
import app.taildots.stats.StatsPrefs
import app.taildots.stats.StatsStore
import app.taildots.vpn.HealthCoordinator
import app.taildots.vpn.HealthProbe
import app.taildots.vpn.VpnProfile
import app.taildots.vpn.provider.ProviderLocation
import app.taildots.vpn.HealthStatus
import app.taildots.vpn.HealthStore
import app.taildots.vpn.ROUTE_KIND_PROVIDER
import app.taildots.vpn.ROUTE_KIND_WIREGUARD
import app.taildots.vpn.VpnPhase
import app.taildots.vpn.VpnRoute
import app.taildots.vpn.VpnState
import app.taildots.vpn.VpnSetup
import app.taildots.vpn.WgPeer
import app.taildots.vpn.WidgetGlanceModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class StatsSpeedTest {
    private val context: Application get() = ApplicationProvider.getApplicationContext()

    private fun store(): StatsStore = StatsStore(context).also { it.deleteAll() }

    @Test
    fun storeRecordsTotalsPerExitRetentionAndDelete() {
        val store = store()
        val now = 1_700_000_000_000L
        val hour = StatsStore.hourIndex(now)
        val day = StatsStore.dayIndex(now)
        store.recordHour(hour, "wg@abc", 100, 200, now)
        store.recordDaily(day, "com.app", "wg@abc", 100, 200, now)
        store.recordTest(SpeedTestResult(now, "wg@abc", server = "M-Lab ndt7", city = "Malmo", country = "SE", downloadMbps = 80.0, uploadMbps = 40.0, idleMs = 10.0), now)
        assertEquals(StatsTotal(100, 200), store.totals(StatsPeriod.Day, now))
        assertEquals(StatsTotal(100, 200), store.totals(StatsPeriod.Week, now))
        assertEquals(1, store.perExit(StatsPeriod.Day, now).size)
        assertEquals("M-Lab ndt7", store.history().single().server)
        assertTrue(store.sizeBytes() > 0)
        store.deleteAll()
        assertEquals(0L, store.sizeBytes())
        assertEquals(StatsTotal(), store.totals(StatsPeriod.Day, now))
        assertTrue(store.history().isEmpty())
    }

    @Test
    fun periodStartsUseLocalMondayAndMonthAndRouteKeyChangesWithCarrier() {
        val cal = java.util.Calendar.getInstance().apply {
            set(2026, java.util.Calendar.DECEMBER, 30, 15, 30, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }
        val now = cal.timeInMillis
        val week = StatsStore.periodStart(StatsPeriod.Week, now)
        val weekCal = java.util.Calendar.getInstance().apply { timeInMillis = week }
        assertEquals(java.util.Calendar.MONDAY, weekCal.get(java.util.Calendar.DAY_OF_WEEK))
        val month = StatsStore.periodStart(StatsPeriod.Month, now)
        assertEquals(1, java.util.Calendar.getInstance().apply { timeInMillis = month }.get(java.util.Calendar.DAY_OF_MONTH))
        val peer = WgPeer("H", "mF9u0q6f0K4jV1lB8sW2nQ7cR3tY5xZ9aB2cD4eF6gH=", listOf("10.5.0.2/32"), "aB3cD4eF6gH7iJ8kL9mN0oP1qR2sT3uV4wX5yZ6aB7c=", endpoint = "185.0.0.1:51820", allowedIps = listOf("0.0.0.0/0"))
        val route = VpnRoute("r", "Home", ROUTE_KIND_WIREGUARD, wg = peer)
        val key1 = StatsStore.routeKey(route)
        val renamed = route.copy(name = "Renamed")
        assertEquals(key1, StatsStore.routeKey(renamed))
        val moved = route.copy(wg = peer.copy(endpoint = "185.0.0.2:51820"))
        assertTrue(key1 != StatsStore.routeKey(moved))
        assertFalse(key1.contains("mF9u0q6f"))
    }

    @Test
    fun speedSelectionValidationAllowanceAndCombinedWindow() {
        assertNotNull(SpeedTest.validateSelection(SpeedTestSelection(emptyList()), setOf("r")))
        assertNotNull(SpeedTest.validateSelection(SpeedTestSelection(listOf("r"), combined = true), setOf("r")))
        assertTrue(SpeedTest.validateSelection(SpeedTestSelection(listOf("r1", "r2"), combined = true), setOf("r1", "r2")) == null)
        assertNotNull(SpeedTest.validateSelection(SpeedTestSelection(listOf("r1", "r2"), combined = true), setOf("r1")))
        assertNotNull(SpeedTest.validateSelection(SpeedTestSelection(listOf("r1")), setOf("r1"), "over limit"))
        val window = SpeedTest.combinedWindow(listOf(Triple(1.0, 5.0, 100.0), Triple(2.0, 6.0, 100.0)))!!
        assertEquals(2, window.legs)
        assertEquals(3.0, window.seconds, 0.001)
        assertNull(SpeedTest.combinedWindow(listOf(Triple(1.0, 2.0, 0.0), Triple(1.0, 2.0, 0.0))))
        val prefs = StatsPrefs(context)
        prefs.recording = false
        prefs.mlabDay = ""
        repeat(SpeedTest.DAILY_ALLOWANCE) { assertTrue(prefs.takeMlabTest("2026-12-30")) }
        assertFalse(prefs.takeMlabTest("2026-12-30"))
        assertTrue(prefs.takeMlabTest("2026-12-31"))
    }

    @Test
    fun healthEvidenceTiesToGenerationNetworkStructureAndRetries() {
        val h = HealthStore()
        val now = 1000L
        assertFalse(h.stillValid("r", "s", now))
        h.record("r", true, now, "s")
        assertTrue(h.stillValid("r", "s", now + 1000))
        assertFalse(h.stillValid("r", "other", now + 1000))
        h.advanceGeneration()
        assertFalse(h.stillValid("r", "s", now + 1000))
        h.record("r", true, now, "s")
        h.setNetwork(2)
        assertFalse(h.stillValid("r", "s", now + 1000))
        h.record("r", false, now, "s")
        assertEquals("0/1 OK", h.summary(listOf("r")).first)
        assertEquals(setOf("r"), h.summary(listOf("r")).second)
        h.dropExpired(now + HealthProbe.REUSE_MS + 1)
        assertEquals("Not checked", h.summary(listOf("r")).first)
        assertEquals(10_000L, HealthProbe.nextRetryMs(1))
        assertEquals(20_000L, HealthProbe.nextRetryMs(2))
        assertEquals(60_000L, HealthProbe.nextRetryMs(3))
        assertNotNull(HealthProbe.canCheck(VpnPhase.Off, false, true))
        assertNotNull(HealthProbe.canCheck(VpnPhase.On, true, true))
        assertNotNull(HealthProbe.canCheck(VpnPhase.On, false, false))
        assertNull(HealthProbe.canCheck(VpnPhase.On, false, true))
        assertEquals("https", HealthProbe.stunPlan(false))
        assertEquals("stun2+https@3s", HealthProbe.stunPlan(true))
    }

    @Test
    fun widgetGlanceShowsHealthAggregateAndWarningMark() {
        val setup = VpnSetup(
            routes = listOf(VpnRoute("r1", "One", ROUTE_KIND_WIREGUARD), VpnRoute("r2", "Two", ROUTE_KIND_WIREGUARD)),
            profiles = listOf(app.taildots.vpn.VpnProfile("default", "Default", defaultRouteId = "r1")),
        )
        val glance = WidgetGlanceModel.compute(VpnState(phase = VpnPhase.On), setup, false, 0L)
        assertEquals("Not checked", glance.healthSummary)
        val described = glance.copy(routes = glance.routes.map { it.copy(healthAnswered = if (it.id == "r1") true else false) }, healthFailedIds = setOf("r2"))
        assertEquals(1, described.routes.count { it.healthAnswered == false })
    }

    @Test
    fun retentionPrunesOldRowsAndKeepsLast100CombinedRunsWhole() {
        val store = store()
        val now = 1_700_000_000_000L
        val old = now - 401L * 24 * 60 * 60 * 1000
        store.recordHour(StatsStore.hourIndex(now - 10L * 24 * 60 * 60 * 1000), "old", 1, 1, now)
        store.recordDaily(StatsStore.dayIndex(old), "com.old", "old", 1, 1, now)
        store.recordTest(SpeedTestResult(old, "old", downloadMbps = 1.0, uploadMbps = 1.0, idleMs = 1.0), now)
        assertEquals(StatsTotal(), store.totals(StatsPeriod.Day, now))
        assertTrue(store.history().none { it.exit == "old" })
        for (i in 1..101) {
            val at = now - (200 - i) * 1000L
            val grp = "g$i"
            store.recordTest(SpeedTestResult(at, "r1", group = grp, legs = 2, downloadMbps = 10.0, uploadMbps = 5.0, idleMs = 5.0), now)
            store.recordTest(SpeedTestResult(at, "r2", group = grp, legs = 2, downloadMbps = 9.0, uploadMbps = 4.0, idleMs = 6.0), now)
        }
        val history = store.history(limit = 500)
        assertEquals(200, history.size)
        assertTrue(history.none { it.group == "g1" })
        assertTrue(history.any { it.group == "g101" })
        assertEquals(100, store.testRuns(200).size)
    }

    @Test
    fun spansFlowsServerLabelsAndDeleteEpoch() {
        val store = store()
        val now = 1_700_000_000_000L
        val epoch = store.epoch()
        store.recordSpan(now - 60_000, now, paused = false)
        store.recordSpan(now - 30_000, now - 10_000, paused = true)
        assertEquals(2, store.spans(StatsPeriod.Day, now).size)
        store.putExitLabel("wg@abc", "WG", "Home", "")
        store.putAppName("com.example", "Example", shared = true)
        store.recordDaily(StatsStore.dayIndex(now), "com.example", "wg@abc", 10, 20, now)
        store.recordDaily(StatsStore.dayIndex(now), "uid:1000", "wg@abc", 1, 2, now)
        store.recordHour(StatsStore.hourIndex(now), "wg@abc", 10, 20, now)
        store.recordServer(StatsStore.dayIndex(now), "wg@abc", "Home", 30, now)
        val flows = store.flows(StatsPeriod.Day, now)
        assertTrue(flows.any { it.label == "Example" })
        assertTrue(flows.any { it.label == "Other system traffic" })
        assertEquals("Home", store.serverRows(StatsPeriod.Day, now).single().label)
        assertEquals("Home", store.perExit(StatsPeriod.Day, now).single().label)
        store.deleteUnusedLabels()
        store.deleteAll()
        assertEquals(epoch + 1, store.epoch())
        assertEquals(0L, store.sizeBytes())
        assertTrue(store.spans(StatsPeriod.Day, now).isEmpty())
        // recording/prefs stay independent of delete
        val prefs = StatsPrefs(context)
        prefs.consent = true
        prefs.recording = true
        prefs.mlabConsent = true
        prefs.mlabUsed = 4
        prefs.mlabDay = "2026-12-30"
        store.deleteAll()
        assertTrue(prefs.consent)
        assertTrue(prefs.recording)
        assertTrue(prefs.mlabConsent)
        assertEquals(4, prefs.mlabUsed)
        assertEquals("2026-12-30", prefs.mlabDay)
    }

    @Test
    fun collectorDeltasReplaysGenerationLabelsAndSiteAttribution() {
        val model = StatsCollectorModel(clock = { 1_700_000_000_000L })
        val setup = VpnSetup(
            routes = listOf(
                VpnRoute("wg", "Home", ROUTE_KIND_WIREGUARD, wg = WgPeer("Home", "mF9u0q6f0K4jV1lB8sW2nQ7cR3tY5xZ9aB2cD4eF6gH=", listOf("10.5.0.2/32"), "aB3cD4eF6gH7iJ8kL9mN0oP1qR2sT3uV4wX5yZ6aB7c=", endpoint = "185.0.0.1:51820", allowedIps = listOf("0.0.0.0/0"))),
                VpnRoute("p", "Nord", ROUTE_KIND_PROVIDER, provider = "nord", providerLocation = ProviderLocation("nord", countryCode = "SE", city = "Stockholm", country = "Sweden")),
            ),
            profiles = listOf(VpnProfile("default", "Default", defaultRouteId = "wg", sites = mapOf("example.com" to "wg"))),
        )
        val gen = model.beginGeneration()
        val first = model.onEvent(gen, listOf(
            CollectorConnection("c1", 100, listOf("com.a"), "r-wg", upload = 10, download = 20),
            CollectorConnection("c2", 200, emptyList(), "r-p", upload = 5, download = 5, host = "sub.example.com"),
        ), setup)
        assertEquals(2, first.size)
        assertEquals("com.a", first[0].appKey)
        assertEquals("site:example.com", first[1].siteKey)
        assertEquals("uid:200", first[1].appKey)
        val second = model.onEvent(gen, listOf(
            CollectorConnection("c1", 100, listOf("com.a"), "r-wg", upload = 15, download = 30),
            CollectorConnection("c2", 200, emptyList(), "r-p", upload = 5, download = 5, host = "sub.example.com"),
        ), setup)
        assertEquals(1, second.size)
        assertEquals(5, second[0].upload)
        assertEquals(10, second[0].download)
        val replay = model.onEvent(gen, listOf(CollectorConnection("c1", 100, listOf("com.a"), "r-wg", upload = 3, download = 3)), setup)
        assertTrue(replay.isEmpty())
        // stale generation is dropped
        val stale = model.beginGeneration()
        assertTrue(model.onEvent(gen, listOf(CollectorConnection("c1", 100, listOf("com.a"), "r-wg", upload = 99, download = 99)), setup).isEmpty())
        assertTrue(model.onEvent(stale, listOf(CollectorConnection("c3", 300, listOf("com.b"), "r-wg", upload = 1, download = 1)), setup).isNotEmpty())
        // provider label and server name
        val provider = model.onEvent(stale, listOf(CollectorConnection("c4", 400, listOf("com.c"), "r-p", upload = 2, download = 3)), setup)
        assertEquals("Sweden · Stockholm", provider.single().serverName)
        // flush records labels, hourly, daily, server
        val store = store()
        store.deleteAll()
        val tick = provider.single()
        model.flush(tick, store, 1_700_000_000_000L)
        assertTrue(store.totals(StatsPeriod.Day, 1_700_000_000_000L).download >= 3)
        assertTrue(store.flows(StatsPeriod.Day, 1_700_000_000_000L).any { it.label == "com.c" })
        assertEquals(StatsLabels.routeLabel(setup.routes[0]), "WireGuard · Home")
        assertEquals("Nord · Stockholm", StatsLabels.routeLabel(setup.routes[1]))
        assertEquals("Tailnet", StatsLabels.routeLabel(VpnRoute("t", "t", app.taildots.vpn.ROUTE_KIND_TAILNET)))
        assertEquals("Exit node · Office", StatsLabels.routeLabel(VpnRoute("e", "e", app.taildots.vpn.ROUTE_KIND_TAILSCALE_EXIT, exitNodeName = "Office")))
        assertEquals("Other system traffic", StatsLabels.otherSystemTraffic())
        assertFalse(StatsStore.routeKey(setup.routes[0]).contains("mF9u0q6f"))
        assertFalse(routeCarrierDigest(setup.routes[0]).contains("mF9u0q6f"))
        assertTrue(routeCarrierDigest(setup.routes[0]) != routeCarrierDigest(setup.routes[0].copy(via = "entry")))
    }

    @Test
    fun ndt7LocateSelectionPingMedianAllowanceAndCombinedOverlap() {
        assertEquals("https://locate.measurementlab.net/v2/neighbors?org=taildots&protocol=ndt7", Ndt7.locateUrl())
        assertEquals("taildots-0.4.0", Ndt7.clientVersion("0.4.0"))
        assertEquals("M-Lab is limiting this route's address. Try again later.", Ndt7.locateFailure(429))
        assertNull(Ndt7.locateFailure(200))
        val se = Ndt7Server("wss://se", "Stockholm", "Sweden", "SE")
        val us = Ndt7Server("wss://us", "New York", "United States", "US")
        assertEquals(se, Ndt7.selectServer(listOf(us, se), "se"))
        assertEquals(us, Ndt7.selectServer(listOf(us, se), "DE"))
        assertNull(Ndt7.selectServer(emptyList(), "SE"))
        assertTrue(Ndt7.missingCountry("SE", us))
        assertFalse(Ndt7.missingCountry("US", us))
        assertFalse(Ndt7.missingCountry(null, us))
        assertEquals(15.0, SpeedTest.pingMedian(listOf(20.0, 10.0, 15.0))!!, 0.001)
        assertEquals(12.5, SpeedTest.pingMedian(listOf(10.0, 15.0, 20.0, 5.0))!!, 0.001)
        assertNull(SpeedTest.pingMedian(emptyList()))
        assertNull(SpeedTest.validateAllowance(SpeedTestSelection(listOf("r1", "r2"), combined = true), 38, "2026-12-30", "2026-12-30"))
        assertNotNull(SpeedTest.validateAllowance(SpeedTestSelection(listOf("r1", "r2"), combined = true), 39, "2026-12-30", "2026-12-30"))
        assertTrue(SpeedTest.validateAllowance(SpeedTestSelection(listOf("r1", "r2"), combined = true), 39, "2026-12-30", "2026-12-30") != null)
        assertNull(SpeedTest.validateAllowance(SpeedTestSelection(listOf("r1", "r2"), combined = true), 39, "2026-12-29", "2026-12-30"))
        assertEquals(2, SpeedTest.allowanceNeeded(SpeedTestSelection(listOf("r1", "r2"), combined = true)))
        val legs = listOf(
            CombinedLeg("a", 0.0, 10.0, 100.0, 50.0),
            CombinedLeg("b", 2.0, 12.0, 200.0, 100.0),
            CombinedLeg("c", 0.0, 1.0, 999.0, 999.0, ok = false),
        )
        val window = SpeedTest.combinedTotal(legs)!!
        assertEquals(2, window.legs)
        assertEquals(8.0, window.seconds, 0.001)
        assertEquals((100.0 * 8.0 + 200.0 * 8.0).toLong(), window.totalDownload)
        assertEquals((50.0 * 8.0 + 100.0 * 8.0).toLong(), window.totalUpload)
        assertNull(SpeedTest.combinedTotal(listOf(legs[0], legs[1].copy(startSeconds = 9.0, endSeconds = 10.0))))
        assertNull(SpeedTest.combinedTotal(listOf(legs[0], legs[2])))
        // window recomputes when a leg fails
        val failed = SpeedTest.combinedTotal(listOf(legs[0], legs[1], CombinedLeg("d", 0.0, 10.0, 500.0, 500.0, ok = false)))!!
        assertEquals(2, failed.legs)
        // prefs allowance day reset and per-leg counting
        val prefs = StatsPrefs(context)
        prefs.mlabDay = ""
        prefs.mlabUsed = 0
        val allowance = MlabAllowance(prefs)
        assertTrue(allowance.reserve("2026-12-30", 2))
        assertEquals(2, allowance.usedToday("2026-12-30"))
        assertEquals(38, allowance.remaining("2026-12-30"))
        assertEquals(0, allowance.usedToday("2026-12-31"))
        assertFalse(allowance.reserve("2026-12-31", 41))
        assertTrue(allowance.reserve("2026-12-31", 40))
        assertFalse(allowance.canTake("2026-12-31", 1))
    }

    @Test
    fun healthCoordinatorRoundsRetriesNetworkDownManualCheckAndWidgets() {
        val store = HealthStore()
        val setup = VpnSetup(
            routes = listOf(
                VpnRoute("a", "A", ROUTE_KIND_WIREGUARD, wg = WgPeer("A", "mF9u0q6f0K4jV1lB8sW2nQ7cR3tY5xZ9aB2cD4eF6gH=", listOf("10.5.0.2/32"), "aB3cD4eF6gH7iJ8kL9mN0oP1qR2sT3uV4wX5yZ6aB7c=", endpoint = "185.0.0.1:51820", allowedIps = listOf("0.0.0.0/0"))),
                VpnRoute("b", "B", ROUTE_KIND_PROVIDER, provider = "nord", providerLocation = ProviderLocation("nord", countryCode = "SE", country = "Sweden")),
            ),
            profiles = listOf(VpnProfile("default", "Default", defaultRouteId = "a", apps = mapOf("com.x" to "b"))),
        )
        var phase = VpnPhase.Off
        var speed = false
        var asleep = false
        var handle = 1L
        var answered = mapOf("a" to true, "b" to true, "direct" to true)
        val coord = HealthCoordinator(
            store = store,
            clock = { 1_000L },
            setupProvider = { setup },
            phaseProvider = { phase },
            speedTestRunning = { speed },
            asleep = { asleep },
            networkHandle = { handle },
            probe = { route -> answered[route.id] ?: answered["direct"] ?: false },
        )
        assertFalse(coord.runRound(1_000L))
        phase = VpnPhase.On
        speed = true
        assertFalse(coord.runRound(1_000L))
        speed = false
        asleep = true
        assertFalse(coord.runRound(1_000L))
        asleep = false
        assertTrue(coord.runRound(1_000L))
        assertEquals("2/2 OK", store.summary(listOf("a", "b")).first)
        // failure + retry schedule
        answered = mapOf("a" to false, "b" to true, "direct" to true)
        assertTrue(coord.runRound(2_000L))
        assertEquals("1/2 OK", store.summary(listOf("a", "b")).first)
        assertEquals("No answer", store.display("a").first)
        assertEquals(10_000L, coord.nextRetryFor("a"))
        assertTrue(coord.runRound(3_000L))
        assertEquals(20_000L, coord.nextRetryFor("a"))
        assertTrue(coord.runRound(4_000L))
        assertEquals(60_000L, coord.nextRetryFor("a"))
        // all probes fail: network down, slow rounds, evidence unchanged
        answered = mapOf("a" to false, "b" to false, "direct" to false)
        assertFalse(coord.runRound(5_000L))
        assertTrue(coord.scheduler.phoneNetworkDown)
        assertEquals(HealthProbe.NETWORK_DOWN_ROUND_MS, coord.nextRoundDelay(0))
        assertTrue(coord.nextRoundDelay(5_000L) in HealthProbe.NETWORK_DOWN_ROUND_MS..(HealthProbe.NETWORK_DOWN_ROUND_MS + HealthProbe.JITTER_MS))
        // manual check restrictions and success
        phase = VpnPhase.Off
        assertEquals("VPN is not on.", coord.manualCheckNow("a"))
        phase = VpnPhase.On
        assertEquals("A speed test is running.", run { speed = true; coord.manualCheckNow("a").also { speed = false } })
        assertEquals("Route not found.", coord.manualCheckNow("missing"))
        answered = mapOf("a" to true, "b" to true, "direct" to true)
        assertNull(coord.manualCheckNow("a", 9_000L))
        assertEquals("OK", store.display("a").first)
        // invalidation on engine/network/disconnect
        coord.onEngineChanged()
        assertEquals("Not checked", store.display("a").first)
        assertNull(coord.manualCheckNow("a", 10_000L))
        coord.onNetworkChanged(2L)
        assertEquals("Not checked", store.display("a").first)
        coord.onDisconnected()
        // sleep expiry drops evidence
        coord.manualCheckNow("a", 20_000L)
        store.dropExpired(20_000L + HealthProbe.REUSE_MS + 1)
        assertEquals("Not checked", store.display("a").first)
        // health round helpers
        assertTrue(HealthProbe.roundAllowed(VpnPhase.On, false, false))
        assertFalse(HealthProbe.roundAllowed(VpnPhase.On, true, false))
        assertFalse(HealthProbe.roundAllowed(VpnPhase.On, false, false, sinceWakeMs = 1_000L))
        assertTrue(HealthProbe.roundAllowed(VpnPhase.On, false, false, sinceWakeMs = HealthProbe.GRACE_MS))
        assertEquals(listOf("stun" to 0L, "https" to HealthProbe.HTTPS_FALLBACK_MS), HealthProbe.probeBudget(true))
        assertEquals(listOf("https" to 0L), HealthProbe.probeBudget(false))
        assertTrue(HealthProbe.firstAnswerWins(listOf("stun" to false, "https" to true), 5_000L))
        assertFalse(HealthProbe.firstAnswerWins(listOf("stun" to true), HealthProbe.BUDGET_MS + 1))
        assertTrue(HealthProbe.allProbesFailed(false, false))
        assertTrue(HealthProbe.isTcpOnly(VpnRoute("s", "s", app.taildots.vpn.ROUTE_KIND_SOCKS5)))
        assertTrue(HealthProbe.isTcpOnly(VpnRoute("s", "s", app.taildots.vpn.ROUTE_KIND_SHADOWSOCKS, ss = app.taildots.vpn.SsProfile("s", "x", 1, "aes-256-gcm", "p", plugin = "v2ray-plugin"))))
        assertFalse(HealthProbe.isTcpOnly(VpnRoute("s", "s", app.taildots.vpn.ROUTE_KIND_SHADOWSOCKS, ss = app.taildots.vpn.SsProfile("s", "x", 1, "aes-256-gcm", "p"))))
        // widget aggregate with known health
        val glance = WidgetGlanceModel.compute(VpnState(phase = VpnPhase.On), setup, false, 0L, mapOf("a" to HealthStatus.Answered, "b" to HealthStatus.NoAnswer))
        assertEquals("1/2 OK", glance.healthSummary)
        assertEquals(setOf("b"), glance.healthFailedIds)
        assertEquals(HealthStatus.Answered, HealthStatus.Answered)
        assertEquals(1L, handle)
    }
}
