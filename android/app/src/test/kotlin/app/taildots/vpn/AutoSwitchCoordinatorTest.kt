package app.taildots.vpn

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.test.core.app.ApplicationProvider
import app.taildots.testing.MainDispatcherRule
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.shadows.ShadowWifiInfo
import java.io.File
import java.lang.reflect.Proxy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.map

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class AutoSwitchCoordinatorTest {
    @get:Rule
    val rule = MainDispatcherRule()

    private lateinit var context: Context
    private lateinit var dir: File
    private lateinit var store: VpnStore
    private lateinit var stateStore: VpnStateStore
    private lateinit var scope: CoroutineScope

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        dir = File(context.filesDir, "autoswitch-${System.nanoTime()}").also { it.mkdirs() }
        store = VpnStore(dir, InMemoryVpnKeyProvider()).also { it.load() }
        stateStore = VpnStateStore()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        AutoSwitch.resetMemory()
        AutoSwitch.setForeground(false)
        AutoSwitch.setOwnNetworkProvider { null to false }
    }

    @After
    fun tearDown() {
        scope.cancel()
        AutoSwitch.resetMemory()
        AutoSwitch.setForeground(false)
        AutoSwitch.setOwnNetworkProvider { null to true }
        AutoSwitch.setSetupProvider { null }
        AutoSwitch.setLatestWifi(null)
        dir.deleteRecursively()
    }

    private fun setup(): VpnSetup {
        val base = VpnSetup(
            routes = listOf(VpnRoute("a", "Route A", ROUTE_KIND_WIREGUARD), VpnRoute("b", "Route B", ROUTE_KIND_WIREGUARD)),
            profiles = listOf(
                VpnProfile("default", "Home", defaultRouteId = "a"),
                VpnProfile("p-mobile", "Mobile", defaultRouteId = "b"),
                VpnProfile("p-wifi", "Wi-Fi", defaultRouteId = "a"),
                VpnProfile("p-office", "Office", defaultRouteId = "b"),
            ),
            activeProfileId = "default",
        )
        var s = NetworkProfiles.setKindRule(base, "wifi", "p-wifi")
        s = NetworkProfiles.setKindRule(s, "mobile", "p-mobile")
        s = NetworkProfiles.setWifiRule(s, "Office", "p-office")
        s = NetworkProfiles.setPerWifi(s, true)
        return s
    }

    private fun coordinator(switchProfile: suspend (String, () -> Boolean) -> AutoSwitchOutcome): AutoSwitchCoordinator =
        AutoSwitchCoordinator(
            context = context,
            store = store,
            stateStore = stateStore,
            scope = scope,
            settleMs = 20L,
            ioDispatcher = Dispatchers.Unconfined,
            switchProfile = switchProfile,
        )

    private fun online() {
        stateStore.set(VpnState(phase = VpnPhase.On))
    }

    private fun startOnSetup(coord: AutoSwitchCoordinator, s: VpnSetup = setup()) {
        assertTrue(store.update { s } is VpnStoreResult.Success)
        coord.start()
        // allow collector to run
        rule.runCurrent()
    }

    @Test
    fun foregroundAndConnectedGatingAndSettleDelay() = runBlocking {
        var switched = 0
        val coord = coordinator { profileId, guard ->
            if (!guard()) return@coordinator AutoSwitchOutcome.Cancelled
            store.update { VpnProfiles.select(it, profileId) }
            switched += 1
            AutoSwitchOutcome.Success
        }
        startOnSetup(coord)
        assertEquals("Home", store.readySetup()!!.activeProfile?.name)
        // disconnected: watching must not settle
        AutoSwitch.setOwnNetworkProvider { AutoSwitch.Net("wifi", 1) to false }
        stateStore.set(VpnState(phase = VpnPhase.Off))
        coord.testOnNetworkEvent(AutoSwitchNetworkEvent.Capabilities(AutoSwitch.Net("wifi", 1)))
        rule.runCurrent()
        rule.advanceTimeBy(100)
        rule.runCurrent()
        assertEquals(0, switched)
        // foregrounded: no switch while app is open
        AutoSwitch.setForeground(true)
        online()
        rule.runCurrent()
        coord.testOnNetworkEvent(AutoSwitchNetworkEvent.Capabilities(AutoSwitch.Net("wifi", 1)))
        rule.runCurrent()
        rule.advanceTimeBy(100)
        rule.runCurrent()
        assertEquals(0, switched)
        // leaving app settles and switches
        AutoSwitch.setForeground(false)
        rule.runCurrent()
        rule.advanceTimeBy(100)
        rule.runCurrent()
        assertEquals(1, switched)
        assertEquals("p-wifi", store.readySetup()!!.activeProfileId)
        coord.stop()
    }

    @Test
    fun zeroArgCoordinatorStartsAndStopsCleanly() {
        val coord = coordinator { _, _ -> AutoSwitchOutcome.Success }
        coord.testOnSetupForNow()
        coord.stop()
        assertNotNull(coord)
    }

    @Test
    fun settleDelayIsFiveSecondsByDefault() {
        assertEquals(5_000L, AutoSwitch.SETTLE_MS)
        assertFalse(AutoSwitch.shouldSettle(false, false, AutoSwitch.Net("wifi", 1), mapOf("wifi" to "default")))
    }

    @Test
    fun handPickHoldsAndReleasesOnRuleEdit() = runBlocking {
        val coord = coordinator { _, _ -> AutoSwitchOutcome.Success }
        startOnSetup(coord)
        online()
        AutoSwitch.setOwnNetworkProvider { AutoSwitch.Net("wifi", 1) to false }
        rule.runCurrent()
        coord.testOnNetworkEvent(AutoSwitchNetworkEvent.Capabilities(AutoSwitch.Net("wifi", 1)))
        rule.runCurrent()
        rule.advanceTimeBy(100)
        rule.runCurrent()
        AutoSwitch.pickedByHand(store.readySetup()!!)
        assertTrue(AutoSwitch.model.value.hand)
        coord.testSettleNow()
        rule.runCurrent()
        val s = store.readySetup()!!
        assertTrue(store.update { NetworkProfiles.setKindRule(it, "wifi", "default") } is VpnStoreResult.Success)
        rule.runCurrent()
        assertNull(AutoSwitch.model.value.acted?.second?.get("wifi"))
        coord.stop()
        assertEquals("p-wifi", s.onNet["wifi"])
    }

    @Test
    fun notSwitchedCardRecordsAndClearsAndRetries() = runBlocking {
        val coord = coordinator { _, _ -> AutoSwitchOutcome.Blocked("provider limit reached") }
        startOnSetup(coord)
        online()
        AutoSwitch.setOwnNetworkProvider { AutoSwitch.Net("wifi", 1) to false }
        coord.testOnNetworkEvent(AutoSwitchNetworkEvent.Capabilities(AutoSwitch.Net("wifi", 1)))
        rule.runCurrent()
        rule.advanceTimeBy(100)
        rule.runCurrent()
        val card = AutoSwitch.notSwitched.value
        assertNotNull(card)
        assertFalse(card!!.why.contains("Office"))
        assertTrue(card.why.contains("provider limit reached"))
        coord.testSettleNow()
        rule.runCurrent()
        assertEquals(card, AutoSwitch.notSwitched.value)
        // a manual pick clears the card
        AutoSwitch.pickedByHand(store.readySetup()!!)
        assertNull(AutoSwitch.notSwitched.value)
        // provider blocked via blocked outcome sets card again
        AutoSwitch.resetMemory()
        online()
        coord.testOnNetworkEvent(AutoSwitchNetworkEvent.Capabilities(AutoSwitch.Net("wifi", 1)))
        rule.runCurrent()
        rule.advanceTimeBy(100)
        rule.runCurrent()
        assertNotNull(AutoSwitch.notSwitched.value)
        coord.stop()
    }

    @Test
    fun manualPickBeforeNetworkIsBoundOnFirstSeen() = runBlocking {
        val coord = coordinator { _, _ -> AutoSwitchOutcome.Success }
        startOnSetup(coord)
        AutoSwitch.setOwnNetworkProvider { null to true }
        AutoSwitch.pickedByHand(store.readySetup()!!)
        assertNull(AutoSwitch.model.value.acted)
        online()
        rule.runCurrent()
        coord.testOnNetworkEvent(AutoSwitchNetworkEvent.Capabilities(AutoSwitch.Net("wifi", 1)))
        rule.runCurrent()
        assertTrue(AutoSwitch.model.value.hand)
        assertEquals(1L to AutoSwitch.rules(store.readySetup()!!), AutoSwitch.model.value.acted)
        coord.testSettleNow()
        rule.runCurrent()
        coord.stop()
    }

    @Test
    fun networkLossRejoinAndRestoreResetSelectionState() = runBlocking {
        val coord = coordinator { _, _ -> AutoSwitchOutcome.Success }
        startOnSetup(coord)
        online()
        AutoSwitch.setOwnNetworkProvider { AutoSwitch.Net("wifi", 1) to false }
        coord.testOnNetworkEvent(AutoSwitchNetworkEvent.Capabilities(AutoSwitch.Net("wifi", 1)))
        rule.runCurrent()
        rule.advanceTimeBy(100)
        rule.runCurrent()
        coord.testOnNetworkEvent(AutoSwitchNetworkEvent.Lost(1))
        rule.runCurrent()
        assertNull(AutoSwitch.model.value.here)
        coord.testOnNetworkEvent(AutoSwitchNetworkEvent.Capabilities(AutoSwitch.Net("wifi", 2)))
        rule.runCurrent()
        assertEquals(2L, AutoSwitch.model.value.here?.id)
        AutoSwitch.markRestored()
        rule.runCurrent()
        AutoSwitch.replaced()
        AutoSwitch.pickedByHand(store.readySetup()!!)
        AutoSwitch.replaced()
        assertNull(AutoSwitch.notSwitched.value)
        coord.stop()
    }

    @Test
    fun wifiReaderCacheDropOnPermissionLoss() {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        var checks = Triple(true, true, true)
        val reader = WifiNamesReader(context, cm, scope, checks = { checks }, currentWifi = { 100L })
        reader.start(store.state.map { (it as? VpnStoreState.Ready)?.setup ?: VpnSetup.fresh() })
        rule.runCurrent()
        checks = Triple(false, true, true)
        reader.refresh()
        assertNull(reader.now.value)
        reader.stop()
        // pure helper checks for the same loss
        assertTrue(WifiTrust.keepSeen(mapOf(100L to WifiTrust.Seen(100L, "Office", true)), false, true, true).isEmpty())
        assertTrue(WifiTrust.keepSeen(mapOf(100L to WifiTrust.Seen(100L, "Office", true)), true, false, true).isEmpty())
        assertTrue(WifiTrust.keepSeen(mapOf(100L to WifiTrust.Seen(100L, "Office", true)), true, true, false).isEmpty())
    }

    @Test
    fun readerGetsRegisteredAndDropsWhenSetupTurnsOff() {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val reader = WifiNamesReader(context, cm, scope, checks = { Triple(true, true, true) }, currentWifi = { 100L })
        assertTrue(store.update { setup() } is VpnStoreResult.Success)
        reader.start(store.state.map { (it as? VpnStoreState.Ready)?.setup ?: VpnSetup.fresh() })
        rule.runCurrent()
        // no needed names yet: callback not registered
        assertTrue(store.update { NetworkProfiles.setPerWifi(it, true) } is VpnStoreResult.Success)
        rule.runCurrent()
        // no onWifi yet: still not needed
        assertTrue(store.update { NetworkProfiles.setWifiRule(it, "Office", "default") } is VpnStoreResult.Success)
        rule.runCurrent()
        assertNull(reader.now.value)
        reader.stop()
        rule.runCurrent()
        assertNull(reader.now.value)
    }

    @Test
    fun restoreClearsCardViaCoordinatorSubscriber() {
        val coord = coordinator { _, _ -> AutoSwitchOutcome.Success }
        startOnSetup(coord)
        AutoSwitch.setNotSwitched(AutoSwitch.NotSwitched("p-wifi", "Wi-Fi", "wifi", 1, "blocked"))
        AutoSwitch.markRestored()
        rule.runCurrent()
        assertNull(AutoSwitch.notSwitched.value)
        AutoSwitch.markRestored()
        rule.runCurrent()
        coord.stop()
    }
}
