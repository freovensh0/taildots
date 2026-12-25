package app.taildots.ui

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import app.taildots.presentation.devices.DevicesUiState
import app.taildots.presentation.vpn.VpnProfileRow
import app.taildots.presentation.vpn.VpnRouteRow
import app.taildots.presentation.vpn.VpnUiState
import app.taildots.testing.status
import app.taildots.ui.devices.DevicesScreen
import app.taildots.ui.theme.TaildotsTheme
import app.taildots.ui.vpn.VpnScreen
import app.taildots.vpn.PAUSE_MINUTES_15
import app.taildots.vpn.PAUSE_MINUTES_5
import app.taildots.vpn.PAUSE_MINUTES_60
import app.taildots.vpn.VpnPhase
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class VpnScreenUiTest {
    @get:Rule
    val compose = createComposeRule()

    private fun setScreen(content: @Composable () -> Unit) {
        compose.setContent {
            TaildotsTheme(darkTheme = true) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState()),
                ) {
                    content()
                }
            }
        }
    }

    private fun baseState(
        phase: VpnPhase = VpnPhase.Off,
        profiles: List<VpnProfileRow> = listOf(VpnProfileRow("default", "Default", active = true)),
    ): VpnUiState = VpnUiState(
        loading = false,
        phase = phase,
        profiles = profiles,
        activeProfileName = profiles.firstOrNull { it.active }?.name.orEmpty(),
        routes = emptyList(),
        routeCount = 0,
        defaultRouteLabel = "Not set",
    )

    private fun setVpn(
        state: VpnUiState,
        onBack: () -> Unit = {},
        onConnect: () -> Unit = {},
        onDisconnect: () -> Unit = {},
        onOpenPausePicker: () -> Unit = {},
        onDismissPausePicker: () -> Unit = {},
        onPause: (Int) -> Unit = {},
        onResume: () -> Unit = {},
        onTryAgain: () -> Unit = {},
        onRetrySave: () -> Unit = {},
        onOpenReset: () -> Unit = {},
        onDismissReset: () -> Unit = {},
        onConfirmReset: () -> Unit = {},
        onOpenSaveProfile: () -> Unit = {},
        onDismissSaveProfile: () -> Unit = {},
        onCreateNameChange: (String) -> Unit = {},
        onConfirmSaveProfile: () -> Unit = {},
        onOpenRename: (String) -> Unit = {},
        onDismissRename: () -> Unit = {},
        onRenameNameChange: (String) -> Unit = {},
        onConfirmRename: () -> Unit = {},
        onSelectProfile: (String) -> Unit = {},
        onDeleteProfile: (String) -> Unit = {},
    ) {
        setScreen {
            VpnScreen(
                state = state,
                onBack = onBack,
                onConnect = onConnect,
                onDisconnect = onDisconnect,
                onOpenPausePicker = onOpenPausePicker,
                onDismissPausePicker = onDismissPausePicker,
                onPause = onPause,
                onResume = onResume,
                onTryAgain = onTryAgain,
                onRetrySave = onRetrySave,
                onOpenReset = onOpenReset,
                onDismissReset = onDismissReset,
                onConfirmReset = onConfirmReset,
                onOpenSaveProfile = onOpenSaveProfile,
                onDismissSaveProfile = onDismissSaveProfile,
                onCreateNameChange = onCreateNameChange,
                onConfirmSaveProfile = onConfirmSaveProfile,
                onOpenRename = onOpenRename,
                onDismissRename = onDismissRename,
                onRenameNameChange = onRenameNameChange,
                onConfirmRename = onConfirmRename,
                onSelectProfile = onSelectProfile,
                onDeleteProfile = onDeleteProfile,
            )
        }
    }

    @Test
    fun devicesShowsCenteredVpnPillBelowStatusDisplay() {
        var opened = 0
        setScreen {
            DevicesScreen(
                state = DevicesUiState(loading = false, status = status()),
                onRefresh = {},
                onPair = {},
                onRetryPair = {},
                onDismissPairError = {},
                onOpenDevice = {},
                onOpenRename = {},
                onRenameChange = {},
                onConfirmRename = {},
                onDismissRename = {},
                onApproveIncoming = { _, _, _ -> },
                onDenyIncoming = {},
                onDismissIncoming = {},
                onReviewIncoming = {},
                onDismissMessage = {},
                onClearError = {},
                onOpenVpn = { opened++ },
            )
        }
        compose.onNodeWithTag("devices_vpn").assertIsDisplayed()
        compose.onNodeWithText("VPN").assertIsDisplayed()
        val vpnBounds = compose.onNodeWithTag("devices_vpn").fetchSemanticsNode().boundsInRoot
        val matrixBounds = compose.onNodeWithTag("devices_dot_matrix").fetchSemanticsNode().boundsInRoot
        val rootWidth = compose.onRoot().fetchSemanticsNode().boundsInRoot.width
        assertEquals(rootWidth / 2f, (vpnBounds.left + vpnBounds.right) / 2f, 8f)
        assert(vpnBounds.top > matrixBounds.bottom)
        compose.onNodeWithTag("devices_vpn").performClick()
        assertEquals(1, opened)
    }

    @Test
    fun loadingStateShowsLoadingWithoutControls() {
        setVpn(VpnUiState(loading = true))
        compose.onNodeWithTag("vpn_screen").assertIsDisplayed()
        compose.onNodeWithTag("vpn_back").assertIsDisplayed()
        compose.onNodeWithTag("vpn_loading").assertIsDisplayed()
        compose.onNodeWithTag("vpn_connect").assertDoesNotExist()
    }

    @Test
    fun offStateShowsConnectProfilesAndRoutesEmptyStateAndBack() {
        var backed = 0
        var connected = 0
        setVpn(baseState(), onBack = { backed++ }, onConnect = { connected++ })
        compose.onNodeWithTag("vpn_screen").assertIsDisplayed()
        compose.onNodeWithTag("vpn_status_dot_matrix").assertExists()
        compose.onNodeWithText("VPN is off.").assertExists()
        compose.onNodeWithTag("vpn_connect").assertIsDisplayed().performClick()
        compose.onNodeWithTag("vpn_disconnect").assertDoesNotExist()
        compose.onNodeWithTag("vpn_pause").assertDoesNotExist()
        compose.onNodeWithTag("vpn_resume").assertDoesNotExist()
        compose.onNodeWithTag("vpn_routes_summary").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Configured routes: 0").assertExists()
        compose.onNodeWithText("Not set").assertExists()
        compose.onNodeWithTag("vpn_routes_empty").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("No routes configured").assertExists()
        compose.onNodeWithTag("vpn_back").performScrollTo().performClick()
        assertEquals(1, backed)
        assertEquals(1, connected)
    }

    @Test
    fun connectingOnBlockedAndErrorStatesShowCorrectControls() {
        setVpn(baseState(phase = VpnPhase.Connecting))
        compose.onNodeWithText("Connecting VPN…").assertExists()
        compose.onNodeWithTag("vpn_connect").assertDoesNotExist()
        compose.onNodeWithTag("vpn_disconnect").assertIsDisplayed()
        compose.onNodeWithTag("vpn_pause").assertDoesNotExist()
    }

    @Test
    fun onStateShowsPauseDisconnectAndAlwaysOnLockdownBadges() {
        var pauseOpened = 0
        setVpn(
            baseState(phase = VpnPhase.On).copy(alwaysOn = true, lockdown = true),
            onOpenPausePicker = { pauseOpened++ },
        )
        compose.onNodeWithText("VPN is on.").assertExists()
        compose.onNodeWithTag("vpn_pause").assertIsDisplayed().performClick()
        compose.onNodeWithTag("vpn_disconnect").assertIsDisplayed()
        compose.onNodeWithTag("vpn_always_on").assertExists()
        compose.onNodeWithTag("vpn_lockdown").assertExists()
        compose.onNodeWithText("ALWAYS-ON").assertExists()
        compose.onNodeWithText("LOCKDOWN").assertExists()
        assertEquals(1, pauseOpened)
    }

    @Test
    fun blockedStateShowsErrorAndKeepsPauseAndDisconnect() {
        var disconnected = 0
        setVpn(
            baseState(phase = VpnPhase.Blocked).copy(error = "No default route is selected."),
            onDisconnect = { disconnected++ },
        )
        compose.onNodeWithTag("vpn_status_dot_matrix")
            .assertContentDescriptionEquals("VPN status BLOCKED")
        compose.onNodeWithText("Apps are blocked to prevent leaks.").assertExists()
        compose.onNodeWithTag("vpn_error").assertIsDisplayed()
        compose.onNodeWithText("No default route is selected.").assertExists()
        compose.onNodeWithTag("vpn_pause").assertIsDisplayed()
        compose.onNodeWithTag("vpn_disconnect").assertIsDisplayed().performClick()
        assertEquals(1, disconnected)
    }

    @Test
    fun errorStateShowsErrorStatusAndConnect() {
        setVpn(baseState(phase = VpnPhase.Error).copy(error = "VPN engine failed."))
        compose.onNodeWithTag("vpn_status_dot_matrix")
            .assertContentDescriptionEquals("VPN status ERROR")
        compose.onNodeWithText("VPN encountered an error.").assertExists()
        compose.onNodeWithTag("vpn_error").assertIsDisplayed()
        compose.onNodeWithTag("vpn_connect").assertExists()
    }

    @Test
    fun pausedStateShowsDeadlineRemainingApproxResumeDisconnectAndLockdownNote() {
        var resumed = 0
        var disconnected = 0
        setVpn(
            baseState(phase = VpnPhase.Paused).copy(
                pauseUntil = 1_700_000_300_000L,
                pauseRemainingMs = 240_000L,
                pauseApprox = true,
                lockdown = true,
            ),
            onResume = { resumed++ },
            onDisconnect = { disconnected++ },
        )
        compose.onNodeWithTag("vpn_pause_deadline").assertIsDisplayed()
        compose.onNodeWithText("Paused until about", substring = true).assertExists()
        compose.onNodeWithTag("vpn_pause_remaining").assertExists()
        compose.onNodeWithText("4m 0s left").assertExists()
        compose.onNodeWithTag("vpn_pause_approx").assertExists()
        compose.onNodeWithTag("vpn_lockdown_pause_note").assertExists()
        compose.onNodeWithTag("vpn_resume").assertIsDisplayed().performClick()
        compose.onNodeWithTag("vpn_disconnect").assertIsDisplayed().performClick()
        assertEquals(1, resumed)
        assertEquals(1, disconnected)
    }

    @Test
    fun pausePickerOffersThreeDurationsAndCancel() {
        val paused = mutableListOf<Int>()
        var dismissed = 0
        setVpn(
            baseState(phase = VpnPhase.On).copy(pausePickerVisible = true),
            onPause = { paused += it },
            onDismissPausePicker = { dismissed++ },
        )
        compose.onNodeWithTag("vpn_pause_picker").assertExists()
        compose.onNodeWithTag("vpn_pause_5").performClick()
        compose.onNodeWithTag("vpn_pause_15").performClick()
        compose.onNodeWithTag("vpn_pause_60").performClick()
        compose.onNodeWithTag("vpn_pause_cancel").performClick()
        assertEquals(listOf(PAUSE_MINUTES_5, PAUSE_MINUTES_15, PAUSE_MINUTES_60), paused)
        assertEquals(1, dismissed)
    }

    @Test
    fun applyingStateShowsBanner() {
        setVpn(baseState(phase = VpnPhase.On).copy(applying = true))
        compose.onNodeWithTag("vpn_applying").assertIsDisplayed()
        compose.onNodeWithText("Applying VPN changes…").assertExists()
    }

    @Test
    fun profilesSectionSelectRenameDeleteSaveAndRules() {
        val profiles = listOf(
            VpnProfileRow("default", "Default", active = true),
            VpnProfileRow("p-work", "Work", active = false),
        )
        var selected = ""
        var renamed = ""
        var deleted = ""
        var saveOpened = 0
        setVpn(
            baseState(phase = VpnPhase.Off, profiles = profiles),
            onSelectProfile = { selected = it },
            onOpenRename = { renamed = it },
            onDeleteProfile = { deleted = it },
            onOpenSaveProfile = { saveOpened++ },
        )
        compose.onNodeWithText("Active profile: Default").assertExists()
        compose.onNodeWithTag("vpn_profile_select_default").assertIsNotEnabled()
        compose.onNodeWithTag("vpn_profile_select_p-work").performScrollTo().assertIsEnabled().performClick()
        compose.onNodeWithTag("vpn_profile_rename_p-work").performClick()
        compose.onNodeWithTag("vpn_profile_delete_default").performClick()
        compose.onNodeWithTag("vpn_profile_active_default").assertExists()
        compose.onNodeWithTag("vpn_save_profile").performScrollTo().performClick()
        assertEquals("p-work", selected)
        assertEquals("p-work", renamed)
        assertEquals("default", deleted)
        assertEquals(1, saveOpened)
    }

    @Test
    fun onlyProfileDeleteIsDisabledAndActiveDeleteShowsExplanation() {
        setVpn(
            baseState(profiles = listOf(VpnProfileRow("default", "Default", active = true)))
                .copy(profileNotice = "Select another profile before deleting this one."),
        )
        compose.onNodeWithTag("vpn_profile_delete_default").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithTag("vpn_profile_notice").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Select another profile before deleting this one.").assertExists()
    }

    @Test
    fun createDialogValidatesInlineAndDispatchesCallbacks() {
        val changed = mutableListOf<String>()
        var saved = 0
        var dismissed = 0
        setVpn(
            baseState().copy(
                createDialogVisible = true,
                createName = "default",
                createError = "A profile with this name already exists.",
            ),
            onCreateNameChange = { changed += it },
            onConfirmSaveProfile = { saved++ },
            onDismissSaveProfile = { dismissed++ },
        )
        compose.onNodeWithTag("vpn_profile_create_dialog").assertExists()
        compose.onNodeWithText("A profile with this name already exists.").assertExists()
        compose.onNodeWithTag("vpn_profile_create_field").performTextReplacement("Work")
        compose.onNodeWithTag("vpn_profile_create_save").performClick()
        compose.onNodeWithTag("vpn_profile_create_cancel").performClick()
        assertEquals(listOf("Work"), changed)
        assertEquals(1, saved)
        assertEquals(1, dismissed)
    }

    @Test
    fun renameDialogValidatesInlineAndDispatchesCallbacks() {
        val changed = mutableListOf<String>()
        var saved = 0
        var dismissed = 0
        setVpn(
            baseState().copy(
                renameDialogId = "p-work",
                renameName = "Work",
                renameError = "Use 24 characters or fewer.",
            ),
            onRenameNameChange = { changed += it },
            onConfirmRename = { saved++ },
            onDismissRename = { dismissed++ },
        )
        compose.onNodeWithTag("vpn_profile_rename_dialog").assertExists()
        compose.onNodeWithText("Use 24 characters or fewer.").assertExists()
        compose.onNodeWithTag("vpn_profile_rename_field").performTextReplacement("Office")
        compose.onNodeWithTag("vpn_profile_rename_save").performClick()
        compose.onNodeWithTag("vpn_profile_rename_cancel").performClick()
        assertEquals(listOf("Office"), changed)
        assertEquals(1, saved)
        assertEquals(1, dismissed)
    }

    @Test
    fun routesSectionShowsSummaryRoutesWhenConfigured() {
        setVpn(
            baseState().copy(
                routes = listOf(VpnRouteRow("a", "Route A", "test")),
                routeCount = 1,
                defaultRouteLabel = "Route A",
            ),
        )
        compose.onNodeWithTag("vpn_routes_summary").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Configured routes: 1").assertExists()
        compose.onNodeWithTag("vpn_default_route").performScrollTo().assertIsDisplayed()
        compose.onAllNodesWithText("Route A").assertCountEquals(2)
        compose.onNodeWithTag("vpn_routes_empty").assertDoesNotExist()
    }

    @Test
    fun unreadableSettingsShowTryAgainAndConfirmedReset() {
        var tried = 0
        var resetOpened = 0
        var resetDismissed = 0
        var resetConfirmed = 0
        setVpn(
            baseState().copy(
                unreadableMessage = "VPN settings are damaged and can't be read.",
                resetConfirmVisible = true,
            ),
            onTryAgain = { tried++ },
            onOpenReset = { resetOpened++ },
            onDismissReset = { resetDismissed++ },
            onConfirmReset = { resetConfirmed++ },
        )
        compose.onNodeWithTag("vpn_unreadable").assertIsDisplayed()
        compose.onNodeWithText("VPN settings are damaged and can't be read.").assertExists()
        compose.onNodeWithTag("vpn_try_again").performClick()
        compose.onNodeWithTag("vpn_reset").performClick()
        compose.onNodeWithTag("vpn_reset_dialog").assertExists()
        compose.onNodeWithTag("vpn_reset_confirm").performClick()
        compose.onNodeWithTag("vpn_reset_cancel").performClick()
        assertEquals(1, tried)
        assertEquals(1, resetOpened)
        assertEquals(1, resetConfirmed)
        assertEquals(1, resetDismissed)
    }

    @Test
    fun saveErrorShowsBannerWithRetry() {
        var retried = 0
        setVpn(
            baseState().copy(saveError = "Couldn't save VPN settings. Try again."),
            onRetrySave = { retried++ },
        )
        compose.onNodeWithTag("vpn_save_error").assertIsDisplayed()
        compose.onNodeWithText("Couldn't save VPN settings. Try again.").assertExists()
        compose.onNodeWithText("Try again").performClick()
        assertEquals(1, retried)
    }
}