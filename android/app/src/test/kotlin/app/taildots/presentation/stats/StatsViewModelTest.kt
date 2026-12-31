package app.taildots.presentation.stats

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.taildots.stats.SpeedTestSelection
import app.taildots.stats.StatsPeriod
import app.taildots.stats.StatsPrefs
import app.taildots.stats.StatsStore
import app.taildots.testing.MainDispatcherRule
import kotlinx.coroutines.test.runTest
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
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class StatsViewModelTest {
    @get:Rule
    val mainRule = MainDispatcherRule()

    private lateinit var store: StatsStore
    private lateinit var prefs: StatsPrefs
    private lateinit var vm: StatsViewModel

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        store = StatsStore(context)
        store.deleteAll()
        prefs = StatsPrefs(context)
        prefs.recording = false
        prefs.consent = false
        prefs.mlabConsent = false
        prefs.mlabDay = ""
        prefs.mlabUsed = 0
        vm = StatsViewModel(store, prefs)
    }

    @Test
    fun consentDeclineReaskAcceptAndRecordingToggleKeepData() {
        vm.open()
        assertTrue(vm.state.value.visible)
        assertFalse(vm.state.value.recording)
        vm.requestRecording(true)
        assertTrue(vm.state.value.showConsent)
        vm.declineConsent()
        assertFalse(vm.state.value.showConsent)
        assertFalse(vm.state.value.recording)
        vm.requestRecording(true)
        assertTrue(vm.state.value.showConsent)
        vm.acceptConsent()
        assertTrue(vm.state.value.recording)
        assertTrue(prefs.consent)
        assertFalse(vm.state.value.showConsent)
        vm.requestRecording(false)
        assertFalse(vm.state.value.recording)
        assertTrue(prefs.consent)
        assertEquals("Recording off. Saved data remains.", vm.state.value.notice)
        vm.requestRecording(true)
        assertFalse(vm.state.value.showConsent)
        assertTrue(vm.state.value.recording)
    }

    @Test
    fun deleteConfirmClearsDataResetsAllowanceAndKeepsConsent() = runTest(mainRule.bodyDispatcher) {
        prefs.consent = true
        prefs.recording = true
        prefs.mlabConsent = true
        prefs.mlabDay = "2026-12-30"
        prefs.mlabUsed = 5
        store.recordTest(app.taildots.stats.SpeedTestResult(1L, "r", downloadMbps = 1.0, uploadMbps = 1.0, idleMs = 1.0))
        vm.open()
        vm.requestDelete()
        assertTrue(vm.state.value.deleteConfirm)
        vm.dismissDelete()
        assertFalse(vm.state.value.deleteConfirm)
        assertTrue(store.sizeBytes() > 0)
        vm.requestDelete()
        vm.confirmDelete()
        assertFalse(vm.state.value.deleteConfirm)
        assertEquals("Saved statistics deleted.", vm.state.value.notice)
        assertEquals(0L, store.sizeBytes())
        assertEquals(0, prefs.mlabUsed)
        assertTrue(prefs.consent)
        assertTrue(prefs.recording)
        assertTrue(prefs.mlabConsent)
    }

    @Test
    fun speedTestValidatesVpnSelectionMlabConsentAllowanceAndNotSavedWhenOff() = runTest(mainRule.bodyDispatcher) {
        vm.open()
        vm.openSection("speed")
        vm.startSpeedTest(SpeedTestSelection(listOf("r1")), setOf("r1"), vpnOn = false)
        assertEquals("Turn the VPN on before running a speed test.", vm.state.value.speedError)
        vm.startSpeedTest(SpeedTestSelection(emptyList()), emptySet(), vpnOn = true)
        assertEquals("Choose a route to test.", vm.state.value.speedError)
        vm.startSpeedTest(SpeedTestSelection(listOf("r1")), setOf("r1"), vpnOn = true)
        assertTrue(vm.state.value.showMlabConsent)
        assertNull(vm.state.value.speedError)
        vm.declineMlabConsent()
        assertFalse(vm.state.value.showMlabConsent)
        assertFalse(prefs.mlabConsent)
        vm.startSpeedTest(SpeedTestSelection(listOf("r1")), setOf("r1"), vpnOn = true)
        vm.acceptMlabConsent()
        assertTrue(prefs.mlabConsent)
        val progress = vm.state.value.speedTest
        assertNotNull(progress)
        assertTrue(progress!!.done)
        assertFalse(progress.saved)
        assertEquals(1, prefs.mlabUsed)
        vm.clearSpeedResult()
        assertNull(vm.state.value.speedTest)
        vm.acceptConsent()
        vm.open()
        vm.startSpeedTest(SpeedTestSelection(listOf("r1")), setOf("r1"), vpnOn = true)
        assertTrue(vm.state.value.speedTest!!.saved)
        assertTrue(store.history().isNotEmpty())
        prefs.mlabUsed = 40
        vm.clearSpeedResult()
        vm.startSpeedTest(SpeedTestSelection(listOf("r1")), setOf("r1"), vpnOn = true)
        assertTrue(vm.state.value.speedError!!.contains("allowance"))
        vm.cancelSpeedTest()
        assertNull(vm.state.value.speedTest)
        assertNull(vm.state.value.speedError)
        vm.startSpeedTest(SpeedTestSelection(listOf("r1"), combined = true), setOf("r1"), vpnOn = true)
        assertTrue(vm.state.value.speedError!!.contains("2 to 10"))
    }

    @Test
    fun sectionsPeriodsEmptyStatesAndBackNavigation() {
        vm.open()
        for (section in listOf("usage", "live", "flows", "journal", "routes", "speed", "history")) {
            vm.openSection(section)
            assertEquals(section, vm.state.value.section)
        }
        vm.setPeriod(StatsPeriod.Week)
        assertEquals(StatsPeriod.Week, vm.state.value.period)
        vm.setPeriod(StatsPeriod.Month)
        assertEquals(StatsPeriod.Month, vm.state.value.period)
        vm.back()
        assertEquals("hub", vm.state.value.section)
        vm.openSection("usage")
        vm.back()
        vm.back()
        assertFalse(vm.state.value.visible)
        vm.open()
        assertTrue(vm.state.value.visible)
        assertEquals("hub", vm.state.value.section)
        assertTrue(vm.state.value.flows.isEmpty())
        assertTrue(vm.state.value.spans.isEmpty())
        assertTrue(vm.state.value.sizeText.endsWith("B"))
    }
}
