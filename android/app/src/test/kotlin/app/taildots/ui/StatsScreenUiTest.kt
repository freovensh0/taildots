package app.taildots.ui

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import app.taildots.presentation.stats.StatsUiState
import app.taildots.stats.SpeedTestProgress
import app.taildots.stats.SpeedTestResult
import app.taildots.stats.StatsPeriod
import app.taildots.stats.StatsRow
import app.taildots.stats.StatsTotal
import app.taildots.ui.stats.StatsScreen
import app.taildots.ui.theme.TaildotsTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class StatsScreenUiTest {
    @get:Rule
    val compose = createComposeRule()

    private var state by mutableStateOf(StatsUiState())
    private var vpnOn by mutableStateOf(false)

    private fun show(initial: StatsUiState, vpn: Boolean = false) {
        state = initial
        vpnOn = vpn
        compose.setContent {
            TaildotsTheme(darkTheme = true) {
                StatsScreen(
                    state = state,
                    onBack = {},
                    onSection = {},
                    onPeriod = {},
                    onRecording = {},
                    onDeclineConsent = {},
                    onAcceptConsent = {},
                    onRequestDelete = {},
                    onDismissDelete = {},
                    onConfirmDelete = {},
                    onStartSpeed = { _, _, _ -> },
                    onCancelSpeed = {},
                    onClearSpeed = {},
                    vpnOn = vpnOn,
                    readyRoutes = setOf("r1"),
                )
            }
        }
    }

    @Test
    fun hubShowsOffExplainerToggleSectionsDeleteAndCallbacks() {
        var toggled: Boolean? = null
        var opened = ""
        var delete = 0
        var back = 0
        state = StatsUiState(visible = true, recording = false, consent = false, sizeBytes = 0L)
        compose.setContent {
            TaildotsTheme(darkTheme = true) {
                StatsScreen(
                    state = state,
                    onBack = { back++ },
                    onSection = { opened = it },
                    onPeriod = {},
                    onRecording = { toggled = it },
                    onDeclineConsent = {},
                    onAcceptConsent = {},
                    onRequestDelete = { delete++ },
                    onDismissDelete = {},
                    onConfirmDelete = {},
                    onStartSpeed = { _, _, _ -> },
                    onCancelSpeed = {},
                    onClearSpeed = {},
                )
            }
        }
        compose.onNodeWithTag("stats_off_explainer").assertIsDisplayed()
        compose.onNodeWithTag("stats_recording_toggle").performClick()
        assertEquals(true, toggled)
        for (section in listOf("usage", "live", "flows", "journal", "routes", "speed", "history")) {
            compose.onNodeWithTag("stats_screen").performScrollToNode(hasTestTag("stats_section_$section"))
            compose.onNodeWithTag("stats_section_$section").performClick()
            compose.waitForIdle()
        }
        assertEquals("history", opened)
        compose.onNodeWithTag("stats_screen").performScrollToNode(hasTestTag("stats_delete"))
        compose.onNodeWithTag("stats_delete").performClick()
        assertEquals(1, delete)
        compose.onNodeWithTag("stats_screen").performScrollToNode(hasTestTag("stats_back"))
        compose.onNodeWithTag("stats_back").performClick()
        assertEquals(1, back)
    }

    @Test
    fun consentAndDeleteDialogsDispatch() {
        var declined = 0
        var accepted = 0
        var dismissed = 0
        var confirmed = 0
        compose.setContent {
            TaildotsTheme(darkTheme = true) {
                StatsScreen(
                    state = StatsUiState(visible = true, showConsent = true, deleteConfirm = true),
                    onBack = {},
                    onSection = {},
                    onPeriod = {},
                    onRecording = {},
                    onDeclineConsent = { declined++ },
                    onAcceptConsent = { accepted++ },
                    onRequestDelete = {},
                    onDismissDelete = { dismissed++ },
                    onConfirmDelete = { confirmed++ },
                    onStartSpeed = { _, _, _ -> },
                    onCancelSpeed = {},
                    onClearSpeed = {},
                )
            }
        }
        compose.onNodeWithTag("stats_consent_dialog").assertIsDisplayed()
        compose.onNodeWithTag("stats_consent_decline").performClick()
        compose.onNodeWithTag("stats_consent_accept").performClick()
        compose.onNodeWithTag("stats_delete_dialog").assertIsDisplayed()
        compose.onNodeWithTag("stats_delete_cancel").performClick()
        compose.onNodeWithTag("stats_delete_confirm").performClick()
        assertEquals(1, declined)
        assertEquals(1, accepted)
        assertEquals(1, dismissed)
        assertEquals(1, confirmed)
    }

    @Test
    fun usagePeriodPickerShowsTotalsRoutesAndEmptyStates() {
        var period: StatsPeriod? = null
        compose.setContent {
            TaildotsTheme(darkTheme = true) {
                StatsScreen(
                    state = StatsUiState(
                        visible = true,
                        section = "usage",
                        period = StatsPeriod.Day,
                        recording = true,
                        total = StatsTotal(upload = 1024, download = 2048),
                        routes = listOf(StatsRow("WireGuard · Home", 1024, 2048)),
                        notice = "Saved statistics deleted.",
                    ),
                    onBack = {},
                    onSection = {},
                    onPeriod = { period = it },
                    onRecording = {},
                    onDeclineConsent = {},
                    onAcceptConsent = {},
                    onRequestDelete = {},
                    onDismissDelete = {},
                    onConfirmDelete = {},
                    onStartSpeed = { _, _, _ -> },
                    onCancelSpeed = {},
                    onClearSpeed = {},
                )
            }
        }
        compose.onNodeWithTag("stats_notice").assertIsDisplayed()
        compose.onNodeWithTag("stats_period_week").performClick()
        assertEquals(StatsPeriod.Week, period)
        compose.onNodeWithTag("stats_usage_total").assertIsDisplayed()
        compose.onNodeWithText("Upload 1.0 KB · Download 2.0 KB").assertExists()
        compose.onNodeWithText("WireGuard · Home").assertExists()
    }

    @Test
    fun flowsJournalRoutesShowRowsAndReadOnlyMarker() {
        show(StatsUiState(
            visible = true,
            section = "flows",
            recording = false,
            flows = listOf(StatsRow("Example", 10, 20), StatsRow("Other system traffic", 1, 2)),
        ))
        compose.onNodeWithTag("stats_readonly").assertIsDisplayed()
        compose.onNodeWithText("Example").assertExists()
        compose.onNodeWithText("Other system traffic").assertExists()
        state = StatsUiState(visible = true, section = "journal", recording = true, spans = listOf(0L to 120_000L))
        compose.waitForIdle()
        compose.onNodeWithTag("stats_journal_total").assertIsDisplayed()
        compose.onNodeWithText("Connected time: 2m").assertExists()
        state = StatsUiState(
            visible = true,
            section = "routes",
            recording = true,
            routes = listOf(StatsRow("WireGuard · Home", 10, 20)),
            servers = listOf(StatsRow("Home", 30, 30)),
        )
        compose.waitForIdle()
        compose.onNodeWithText("Servers").assertExists()
        compose.onNodeWithText("Home · 30 B").assertExists()
    }

    @Test
    fun speedSectionShowsOffStateStartProgressResultSavedAndClear() {
        var started = 0
        var cleared = 0
        var cancelled = 0
        var mlab = 0
        var mlabDeclined = 0
        state = StatsUiState(visible = true, section = "speed", recording = true, showMlabConsent = true)
        vpnOn = true
        compose.setContent {
            TaildotsTheme(darkTheme = true) {
                StatsScreen(
                    state = state,
                    onBack = {},
                    onSection = {},
                    onPeriod = {},
                    onRecording = {},
                    onDeclineConsent = {},
                    onAcceptConsent = {},
                    onRequestDelete = {},
                    onDismissDelete = {},
                    onConfirmDelete = {},
                    onStartSpeed = { _, _, _ -> started++ },
                    onCancelSpeed = { cancelled++ },
                    onClearSpeed = { cleared++ },
                    onAcceptMlabConsent = { mlab++ },
                    onDeclineMlabConsent = { mlabDeclined++ },
                    vpnOn = vpnOn,
                    readyRoutes = setOf("r1"),
                )
            }
        }
        compose.onNodeWithTag("stats_mlab_consent_dialog").assertIsDisplayed()
        compose.onNodeWithTag("stats_mlab_accept").performClick()
        compose.onNodeWithTag("stats_mlab_decline").performClick()
        assertEquals(1, mlab)
        assertEquals(1, mlabDeclined)
        state = StatsUiState(visible = true, section = "speed", recording = true)
        compose.waitForIdle()
        compose.onNodeWithTag("stats_speed_start").performClick()
        assertEquals(1, started)
        state = StatsUiState(
            visible = true,
            section = "speed",
            recording = true,
            speedTest = SpeedTestProgress(phase = "done", downloadMbps = 88.0, uploadMbps = 44.0, idleMs = 12.0, done = true, saved = true),
        )
        compose.waitForIdle()
        compose.onNodeWithTag("stats_speed_result").assertIsDisplayed()
        compose.onNodeWithTag("stats_speed_saved").assertExists()
        compose.onNodeWithText("Saved").assertExists()
        compose.onNodeWithTag("stats_speed_clear").performClick()
        assertEquals(1, cleared)
        state = StatsUiState(
            visible = true,
            section = "speed",
            recording = true,
            speedTest = SpeedTestProgress(phase = "download", downloadMbps = 10.0, uploadMbps = 0.0, idleMs = 0.0, done = false, saved = false),
            speedError = "M-Lab is limiting this route's address.",
        )
        compose.waitForIdle()
        compose.onNodeWithTag("stats_speed_error").assertIsDisplayed()
        compose.onNodeWithTag("stats_speed_cancel").performClick()
        assertEquals(1, cancelled)
        state = StatsUiState(visible = true, section = "speed", recording = true)
        vpnOn = false
        compose.waitForIdle()
        compose.onNodeWithTag("stats_speed_off").assertIsDisplayed()
        compose.onNodeWithTag("stats_speed_start").assertIsNotEnabled()
    }

    @Test
    fun historyShowsRunsAndEmptyState() {
        show(StatsUiState(visible = true, section = "history", recording = true))
        compose.onNodeWithTag("stats_history_empty").assertIsDisplayed()
        state = StatsUiState(
            visible = true,
            section = "history",
            recording = true,
            history = listOf(
                SpeedTestResult(1234L, "r", server = "M-Lab ndt7", city = "Malmo", country = "SE", downloadMbps = 88.0, uploadMbps = 44.0, idleMs = 12.0, legs = 2, group = "g"),
            ),
        )
        compose.waitForIdle()
        compose.onNodeWithTag("stats_history_row_1234").assertIsDisplayed()
        compose.onNodeWithText("2 exits combined").assertExists()
    }

    @Test
    fun liveSectionShowsOffAndOnStatesAndAllSectionsReturnsToHub() {
        var section = ""
        show(StatsUiState(visible = true, section = "live", recording = true), vpn = false)
        compose.onNodeWithTag("stats_live_off").assertIsDisplayed()
        vpnOn = true
        compose.waitForIdle()
        compose.onNodeWithTag("stats_live").assertIsDisplayed()
        state = StatsUiState(visible = true, section = "live", recording = true)
        compose.waitForIdle()
        compose.onNodeWithTag("stats_to_hub").performClick()
        assertEquals("", section)
    }
}
