package app.taildots.stats

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.taildots.stats.SpeedTest
import app.taildots.stats.SpeedTestResult
import app.taildots.stats.SpeedTestSelection
import app.taildots.stats.StatsPeriod
import app.taildots.stats.StatsPrefs
import app.taildots.stats.StatsStore
import app.taildots.vpn.HealthProbe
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
}
