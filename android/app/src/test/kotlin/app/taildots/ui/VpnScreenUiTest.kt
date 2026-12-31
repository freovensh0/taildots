package app.taildots.ui

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import app.taildots.presentation.devices.DevicesUiState
import app.taildots.presentation.vpn.VpnExitNodeRow
import app.taildots.presentation.vpn.VpnProfileRow
import app.taildots.presentation.vpn.VpnRouteRow
import app.taildots.presentation.vpn.VpnUiState
import app.taildots.testing.status
import app.taildots.ui.devices.DevicesScreen
import app.taildots.ui.theme.TaildotsTheme
import app.taildots.ui.vpn.VpnScreen
import app.taildots.vpn.DIRECT
import app.taildots.vpn.PAUSE_MINUTES_15
import app.taildots.vpn.PAUSE_MINUTES_5
import app.taildots.vpn.PAUSE_MINUTES_60
import app.taildots.vpn.VpnPhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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

    private var backDispatcher: OnBackPressedDispatcher? = null

    private fun setScreen(content: @Composable () -> Unit) {
        compose.setContent {
            val owner = LocalOnBackPressedDispatcherOwner.current
            SideEffect { backDispatcher = owner?.onBackPressedDispatcher }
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
        onOpenNewProfile: () -> Unit = {},
        onDismissNewProfile: () -> Unit = {},
        onNewProfileNameChange: (String) -> Unit = {},
        onConfirmNewProfile: () -> Unit = {},
        onOpenRename: (String) -> Unit = {},
        onDismissRename: () -> Unit = {},
        onRenameNameChange: (String) -> Unit = {},
        onConfirmRename: () -> Unit = {},
        onSelectProfile: (String) -> Unit = {},
        onDeleteProfile: (String) -> Unit = {},
        onOpenAddRoute: () -> Unit = {},
        onDismissRouteChooser: () -> Unit = {},
        onChooseTailnet: () -> Unit = {},
        onChooseExit: () -> Unit = {},
        onDismissTailnet: () -> Unit = {},
        onTailnetNameChange: (String) -> Unit = {},
        onConfirmTailnet: () -> Unit = {},
        onDismissExitPicker: () -> Unit = {},
        onRefreshExitNodes: () -> Unit = {},
        onSelectExitNode: (String) -> Unit = {},
        onDismissExitRoute: () -> Unit = {},
        onExitRouteNameChange: (String) -> Unit = {},
        onConfirmExitRoute: () -> Unit = {},
        onDismissRouteDialogs: () -> Unit = {},
        onOpenDefaultPicker: () -> Unit = {},
        onDismissDefaultPicker: () -> Unit = {},
        onChooseDefaultRoute: (String) -> Unit = {},
        onOpenRouteEditor: (String) -> Unit = {},
        onRemoveRoute: (String) -> Unit = {},
        flow: app.taildots.ui.vpn.VpnFlowActions = app.taildots.ui.vpn.VpnFlowActions(),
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
                onOpenNewProfile = onOpenNewProfile,
                onDismissNewProfile = onDismissNewProfile,
                onNewProfileNameChange = onNewProfileNameChange,
                onConfirmNewProfile = onConfirmNewProfile,
                onOpenRename = onOpenRename,
                onDismissRename = onDismissRename,
                onRenameNameChange = onRenameNameChange,
                onConfirmRename = onConfirmRename,
                onSelectProfile = onSelectProfile,
                onDeleteProfile = onDeleteProfile,
                onOpenAddRoute = onOpenAddRoute,
                onDismissRouteChooser = onDismissRouteChooser,
                onChooseTailnet = onChooseTailnet,
                onChooseExit = onChooseExit,
                onDismissTailnet = onDismissTailnet,
                onTailnetNameChange = onTailnetNameChange,
                onConfirmTailnet = onConfirmTailnet,
                onDismissExitPicker = onDismissExitPicker,
                onRefreshExitNodes = onRefreshExitNodes,
                onSelectExitNode = onSelectExitNode,
                onDismissExitRoute = onDismissExitRoute,
                onExitRouteNameChange = onExitRouteNameChange,
                onConfirmExitRoute = onConfirmExitRoute,
                onDismissRouteDialogs = onDismissRouteDialogs,
                onOpenDefaultPicker = onOpenDefaultPicker,
                onDismissDefaultPicker = onDismissDefaultPicker,
                onChooseDefaultRoute = onChooseDefaultRoute,
                onOpenRouteEditor = onOpenRouteEditor,
                onRemoveRoute = onRemoveRoute,
                flow = flow,
            )
        }
    }

    @Test
    fun devicesShowsVpnPillInsideStatusCard() {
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
        assertTrue(vpnBounds.left >= matrixBounds.right)
        assertTrue(vpnBounds.top < matrixBounds.bottom)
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
        compose.onNodeWithTag("vpn_status_icon").assertExists()
        compose.onNodeWithTag("vpn_status_label").assertTextEquals("OFF")
        compose.onNodeWithTag("vpn_connect").assertIsDisplayed().performClick()
        compose.onNodeWithTag("vpn_disconnect").assertDoesNotExist()
        compose.onNodeWithTag("vpn_pause").assertDoesNotExist()
        compose.onNodeWithTag("vpn_resume").assertDoesNotExist()
        compose.onNodeWithTag("vpn_routes_summary").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Configured routes: 0").assertExists()
        compose.onNodeWithTag("vpn_default_route_value").assertTextEquals("Not set")
        compose.onNodeWithTag("vpn_routes_empty").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("No routes configured").assertExists()
        compose.onNodeWithTag("vpn_back").performScrollTo().performClick()
        assertEquals(1, backed)
        assertEquals(1, connected)
    }

    @Test
    fun connectingOnBlockedAndErrorStatesShowCorrectControls() {
        setVpn(baseState(phase = VpnPhase.Connecting))
        compose.onNodeWithTag("vpn_status_label").assertTextEquals("CONNECTING")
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
        compose.onNodeWithTag("vpn_status_label").assertTextEquals("ON")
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
        compose.onNodeWithTag("vpn_status_label").assertTextEquals("BLOCKED")
        compose.onNodeWithTag("vpn_error").assertIsDisplayed()
        compose.onNodeWithText("No default route is selected.").assertExists()
        compose.onNodeWithTag("vpn_pause").assertIsDisplayed()
        compose.onNodeWithTag("vpn_disconnect").assertIsDisplayed().performClick()
        assertEquals(1, disconnected)
    }

    @Test
    fun errorStateShowsErrorStatusAndConnect() {
        setVpn(baseState(phase = VpnPhase.Error).copy(error = "VPN engine failed."))
        compose.onNodeWithTag("vpn_status_label").assertTextEquals("ERROR")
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
        var saveOpened = 0
        var deleteRequested = ""
        setVpn(
            baseState(phase = VpnPhase.Off, profiles = profiles).copy(
                profilesUi = app.taildots.presentation.vpn.NetworkProfilesUi(visible = true),
            ),
            onSelectProfile = { selected = it },
            onOpenRename = { renamed = it },
            onOpenNewProfile = { saveOpened++ },
            flow = app.taildots.ui.vpn.VpnFlowActions(
                onRequestDeleteProfile = { deleteRequested = it },
                onConfirmDeleteProfile = {},
            ),
        )
        compose.onNodeWithText("Active profile: Default").assertExists()
        compose.onNodeWithTag("vpn_profile_settings").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("vpn_profiles_screen").assertExists()
        compose.onNodeWithTag("vpn_profile_select_default").assertIsNotEnabled()
        compose.onNodeWithTag("vpn_profile_select_p-work").performScrollTo().assertIsEnabled().performClick()
        compose.onNodeWithTag("vpn_profile_delete_default").performClick()
        compose.onNodeWithTag("vpn_profile_active_default").assertExists()
        compose.onNodeWithTag("vpn_profile_rename_p-work").performClick()
        compose.onNodeWithTag("vpn_new_profile").performScrollTo().performClick()
        assertEquals("p-work", selected)
        assertEquals("p-work", renamed)
        assertEquals("default", deleteRequested)
        assertEquals(1, saveOpened)
    }

    @Test
    fun onlyProfileDeleteIsDisabledAndActiveDeleteShowsExplanation() {
        setVpn(
            baseState(profiles = listOf(VpnProfileRow("default", "Default", active = true)))
                .copy(
                    profileNotice = "Select another profile before deleting this one.",
                    profilesUi = app.taildots.presentation.vpn.NetworkProfilesUi(visible = true),
                ),
        )
        compose.onNodeWithTag("vpn_profile_settings").performClick()
        compose.waitForIdle()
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
            onNewProfileNameChange = { changed += it },
            onConfirmNewProfile = { saved++ },
            onDismissNewProfile = { dismissed++ },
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
        compose.onNodeWithTag("vpn_default_route_value").assertTextEquals("Route A")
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
        compose.onNodeWithTag("vpn_try_again").performScrollTo().performClick()
        compose.onNodeWithTag("vpn_reset").performScrollTo().performClick()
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

    @Test
    fun routeRowsShowTailscaleBadgeExitDetailsDefaultMarkerAndActions() {
        var removed = ""
        var edited = ""
        setVpn(
            baseState().copy(
                tailscaleSignedIn = true,
                routes = listOf(
                    VpnRouteRow("r-tailnet", "Tailnet", "tailnet", isDefault = true),
                    VpnRouteRow(
                        id = "r-exit",
                        name = "Office exit",
                        kind = "tailscale_exit",
                        exitNodeId = "node-exit-1",
                        exitNodeName = "exit-one",
                        exitNodeAddress = "100.64.0.9",
                        unavailableReason = "Exit node is offline.",
                    ),
                ),
                routeCount = 2,
                defaultRouteLabel = "Tailnet",
            ),
            onOpenRouteEditor = { edited = it },
            onRemoveRoute = { removed = it },
        )
        compose.onNodeWithTag("vpn_route_badge_r-tailnet").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("vpn_route_badge_r-exit").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("vpn_route_is_default_r-tailnet").assertExists()
        compose.onNodeWithTag("vpn_route_detail_r-exit").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("exit-one · 100.64.0.9").assertExists()
        compose.onNodeWithTag("vpn_route_unavailable_r-exit").assertExists()
        compose.onNodeWithText("Exit node is offline.").assertExists()
        compose.onNodeWithTag("vpn_route_edit_r-exit").performScrollTo().performClick()
        compose.onNodeWithTag("vpn_route_remove_r-exit").performScrollTo().performClick()
        assertEquals("r-exit", edited)
        assertEquals("r-exit", removed)
        compose.onNodeWithTag("vpn_route_use_default_r-exit").assertDoesNotExist()
    }

    @Test
    fun defaultRouteButtonOpensChooserWithDirectAndRoutes() {
        var opened = 0
        var chosen = ""
        setVpn(
            baseState().copy(
                routes = listOf(VpnRouteRow("r-wg", "Reddit", "wireguard")),
                routeCount = 1,
                defaultRouteLabel = "Not set",
                defaultPickerVisible = true,
            ),
            onOpenDefaultPicker = { opened++ },
            onChooseDefaultRoute = { chosen = it },
        )
        compose.onNodeWithTag("vpn_default_route_dialog").assertExists()
        compose.onNodeWithTag("vpn_default_choice_direct").performClick()
        assertEquals(DIRECT, chosen)
        compose.onNodeWithTag("vpn_default_choice_r-wg").performClick()
        assertEquals("r-wg", chosen)
        compose.onNodeWithTag("vpn_default_route_cancel").performClick()
        assertEquals(0, opened)
    }

    @Test
    fun defaultRouteButtonDispatchesOpenAndShowsDirectLabel() {
        var opened = 0
        setVpn(
            baseState().copy(
                routes = listOf(VpnRouteRow("r-wg", "Reddit", "wireguard")),
                routeCount = 1,
                defaultRouteLabel = "Direct",
            ),
            onOpenDefaultPicker = { opened++ },
        )
        compose.onNodeWithTag("vpn_default_route_value").assertTextEquals("Direct")
        compose.onNodeWithTag("vpn_default_route").performClick()
        assertEquals(1, opened)
    }

    @Test
    fun routesSectionShowsSignedOutGuidanceAndRouteNotice() {
        setVpn(
            baseState().copy(
                tailscaleSignedIn = false,
                routeNotice = "This route is still used by Work (default). Change those profiles first.",
            ),
        )
        compose.onNodeWithTag("vpn_tailscale_signed_out").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Tailscale sign-in required.").assertExists()
        compose.onNodeWithTag("vpn_route_notice").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("This route is still used by Work (default). Change those profiles first.").assertExists()
    }

    @Test
    fun addRouteChooserShowsGuidanceWhenSignedOutAndDisablesTailscaleTypes() {
        var dismissed = 0
        setVpn(
            baseState().copy(routeChooserVisible = true, tailscaleSignedIn = false),
            onDismissRouteChooser = { dismissed++ },
        )
        compose.onNodeWithTag("vpn_route_chooser").assertExists()
        compose.onNodeWithTag("vpn_route_chooser_guidance").assertExists()
        compose.onNodeWithTag("vpn_route_type_tailnet").assertIsNotEnabled()
        compose.onNodeWithTag("vpn_route_type_exit").assertIsNotEnabled()
        compose.onNodeWithTag("vpn_route_chooser_cancel").performClick()
        assertEquals(1, dismissed)
    }

    @Test
    fun addRouteChooserSelectsTailnetAndExitWhenSignedIn() {
        var tailnet = 0
        var exit = 0
        setVpn(
            baseState().copy(routeChooserVisible = true, tailscaleSignedIn = true),
            onChooseTailnet = { tailnet++ },
            onChooseExit = { exit++ },
        )
        compose.onNodeWithTag("vpn_route_type_tailnet").assertIsEnabled().performClick()
        compose.onNodeWithTag("vpn_route_type_exit").assertIsEnabled().performClick()
        assertEquals(1, tailnet)
        assertEquals(1, exit)
    }

    @Test
    fun tailnetDialogPrefillsNameShowsInlineErrorAndDispatches() {
        val changed = mutableListOf<String>()
        var saved = 0
        var dismissed = 0
        setVpn(
            baseState().copy(
                tailnetDialogVisible = true,
                tailnetName = "Tailnet",
                tailnetError = "A route with this name already exists.",
            ),
            onTailnetNameChange = { changed += it },
            onConfirmTailnet = { saved++ },
            onDismissTailnet = { dismissed++ },
        )
        compose.onNodeWithTag("vpn_tailnet_dialog").assertExists()
        compose.onNodeWithText("Tailnet").assertExists()
        compose.onNodeWithText("A route with this name already exists.").assertExists()
        compose.onNodeWithTag("vpn_tailnet_name_field").performTextReplacement("Home tailnet")
        compose.onNodeWithTag("vpn_tailnet_save").performClick()
        compose.onNodeWithTag("vpn_tailnet_cancel").performClick()
        assertEquals(listOf("Home tailnet"), changed)
        assertEquals(1, saved)
        assertEquals(1, dismissed)
    }

    @Test
    fun exitPickerShowsLoadingState() {
        setVpn(
            baseState().copy(
                exitPickerVisible = true,
                exitPickerLoading = true,
                exitPickerLockedNodeId = "node-exit-1",
                exitPickerNodes = listOf(VpnExitNodeRow("node-exit-1", "exit-one", "100.64.0.9")),
            ),
        )
        compose.onNodeWithTag("vpn_exit_picker").assertExists()
        compose.onNodeWithTag("vpn_exit_picker_loading").assertExists()
        compose.onNodeWithTag("vpn_exit_node_node-exit-1").assertDoesNotExist()
    }

    @Test
    fun exitPickerShowsEmptyAndRetryStates() {
        var refreshed = 0
        var dismissed = 0
        setVpn(
            baseState().copy(
                exitPickerVisible = true,
                exitPickerLoading = false,
                exitPickerNodes = emptyList(),
            ),
            onRefreshExitNodes = { refreshed++ },
            onDismissExitPicker = { dismissed++ },
        )
        compose.onNodeWithTag("vpn_exit_picker_empty").assertExists()
        compose.onNodeWithText("No exit nodes online").assertExists()
        compose.onNodeWithTag("vpn_exit_picker_refresh").performClick()
        compose.onNodeWithTag("vpn_exit_picker_cancel").performClick()
        assertEquals(1, refreshed)
        assertEquals(1, dismissed)
    }

    @Test
    fun exitPickerShowsErrorAndRetry() {
        var refreshed = 0
        setVpn(
            baseState().copy(
                exitPickerVisible = true,
                exitPickerLoading = false,
                exitPickerError = "Couldn't load exit nodes. Try again.",
            ),
            onRefreshExitNodes = { refreshed++ },
        )
        compose.onNodeWithTag("vpn_exit_picker_error").assertExists()
        compose.onNodeWithTag("vpn_exit_picker_retry").performClick()
        assertEquals(1, refreshed)
    }

    @Test
    fun exitPickerShowsOnlineNodesCurrentSelectedMarkersAndDisablesSecondNode() {
        val selected = mutableListOf<String>()
        setVpn(
            baseState().copy(
                exitPickerVisible = true,
                exitPickerLoading = false,
                exitPickerLockedNodeId = "node-exit-1",
                exitPickerNodes = listOf(
                    VpnExitNodeRow("node-exit-1", "exit-one", "100.64.0.9", currentExit = true, selected = true),
                    VpnExitNodeRow("node-exit-2", "exit-two", "100.64.0.10"),
                ),
            ),
            onSelectExitNode = { selected += it },
        )
        compose.onNodeWithTag("vpn_exit_picker_locked_note").assertExists()
        compose.onNodeWithTag("vpn_exit_node_current_node-exit-1").assertExists()
        compose.onNodeWithTag("vpn_exit_node_selected_node-exit-1").assertExists()
        compose.onNodeWithText("exit-one").assertExists()
        compose.onNodeWithText("100.64.0.9").assertExists()
        compose.onNodeWithTag("vpn_exit_node_select_node-exit-1").assertIsEnabled().performClick()
        compose.onNodeWithTag("vpn_exit_node_select_node-exit-2").assertIsNotEnabled()
        assertEquals(listOf("node-exit-1"), selected)
    }

    @Test
    fun exitRouteDialogShowsNodeAndInlineNameErrorAndDispatches() {
        val changed = mutableListOf<String>()
        var saved = 0
        var dismissed = 0
        setVpn(
            baseState().copy(
                exitRouteDialogVisible = true,
                exitRouteName = "exit-one",
                exitRouteNameError = "Route names can't contain control characters.",
                exitRouteNodeName = "exit-one",
                exitRouteNodeAddress = "100.64.0.9",
            ),
            onExitRouteNameChange = { changed += it },
            onConfirmExitRoute = { saved++ },
            onDismissExitRoute = { dismissed++ },
        )
        compose.onNodeWithTag("vpn_exit_route_dialog").assertExists()
        compose.onNodeWithTag("vpn_exit_route_node").assertExists()
        compose.onNodeWithText("exit-one · 100.64.0.9").assertExists()
        compose.onNodeWithText("Route names can't contain control characters.").assertExists()
        compose.onNodeWithTag("vpn_exit_route_name_field").performTextReplacement("Office")
        compose.onNodeWithTag("vpn_exit_route_save").performClick()
        compose.onNodeWithTag("vpn_exit_route_cancel").performClick()
        assertEquals(listOf("Office"), changed)
        assertEquals(1, saved)
        assertEquals(1, dismissed)
    }

    @Test
    fun backDismissesOpenRouteDialogBeforeLeavingVpn() {
        var dismissed = 0
        var backed = 0
        setVpn(
            baseState().copy(routeChooserVisible = true),
            onDismissRouteDialogs = { dismissed++ },
            onBack = { backed++ },
        )
        compose.onNodeWithTag("vpn_route_chooser").assertExists()
        compose.waitForIdle()
        compose.runOnUiThread { backDispatcher?.onBackPressed() }
        compose.waitForIdle()
        assertEquals(1, dismissed)
        assertEquals(0, backed)
    }


    @Test
    fun localNamesScreenShowsRulesTailnetStatesAndDispatchesActions() {
        var back = 0
        var add = 0
        var edit = ""
        var toggled: Boolean? = null
        val state = baseState().copy(
            localNamesVisible = true,
            localNamesUi = app.taildots.presentation.vpn.LocalNamesUi(
                rules = listOf(
                    app.taildots.presentation.vpn.LocalNameRuleRow(
                        "lan", "192.168.1.1", "wg", "Home", "Applied when taildots is on", false, publicWarning = null,
                    ),
                    app.taildots.presentation.vpn.LocalNameRuleRow(
                        "corp.example", "10.0.0.5", "ts", "Tailnet", "Unavailable: route removed", true, publicWarning = "Every name ending in .example would be answered by this server.",
                    ),
                ),
                routes = listOf("wg" to "Home", "ts" to "Tailnet"),
                tailnetSummary = "1 rule from your tailnet, all used",
                hubLine = "2 local names",
                tailnetDnsEnabled = true,
                tailnetRows = listOf(
                    app.taildots.presentation.vpn.TailnetDnsRow("corp.example", "100.64.0.5", "Answered by Tailscale · through Tailscale", false),
                ),
                tailnetAvailable = true,
            ),
        )
        setScreen {
            VpnScreen(
                state = state,
                onBack = {},
                onConnect = {},
                onDisconnect = {},
                onOpenPausePicker = {},
                onDismissPausePicker = {},
                onPause = {},
                onResume = {},
                onTryAgain = {},
                onRetrySave = {},
                onOpenReset = {},
                onDismissReset = {},
                onConfirmReset = {},
                onOpenRename = {},
                onDismissRename = {},
                onRenameNameChange = {},
                onConfirmRename = {},
                onSelectProfile = {},
                onDeleteProfile = {},
                onOpenAddRoute = {},
                onDismissRouteChooser = {},
                onChooseTailnet = {},
                onChooseExit = {},
                onDismissTailnet = {},
                onTailnetNameChange = {},
                onConfirmTailnet = {},
                onDismissExitPicker = {},
                onRefreshExitNodes = {},
                onSelectExitNode = {},
                onDismissExitRoute = {},
                onExitRouteNameChange = {},
                onConfirmExitRoute = {},
                onDismissRouteDialogs = {},
                onOpenDefaultPicker = {},
                onDismissDefaultPicker = {},
                onChooseDefaultRoute = {},
                onOpenRouteEditor = {},
                onRemoveRoute = {},
                flow = app.taildots.ui.vpn.VpnFlowActions(
                    onLocalNamesBack = { back++ },
                    onOpenAddLocalName = { add++ },
                    onOpenEditLocalName = { edit = it },
                    onSetTailnetDns = { toggled = it },
                ),
            )
        }
        compose.onNodeWithTag("vpn_local_names_screen").assertIsDisplayed()
        compose.onNodeWithTag("vpn_local_name_row_lan").performClick()
        compose.onNodeWithTag("vpn_local_names_add").performClick()
        compose.onNodeWithTag("vpn_tailnet_dns_toggle").performClick()
        compose.onNodeWithTag("vpn_tailnet_dns_row_corp.example").assertExists()
        assertEquals("lan", edit)
        assertEquals(1, add)
        assertEquals(false, toggled)
        compose.onNodeWithTag("vpn_local_names_back").performClick()
        assertEquals(1, back)
    }

    @Test
    fun localNamesNoTunnelLimitAndDialogValidationStates() {
        setScreen {
            VpnScreen(
                state = baseState().copy(localNamesVisible = true, localNamesUi = app.taildots.presentation.vpn.LocalNamesUi()),
                onBack = {},
                onConnect = {},
                onDisconnect = {},
                onOpenPausePicker = {},
                onDismissPausePicker = {},
                onPause = {},
                onResume = {},
                onTryAgain = {},
                onRetrySave = {},
                onOpenReset = {},
                onDismissReset = {},
                onConfirmReset = {},
                onOpenRename = {},
                onDismissRename = {},
                onRenameNameChange = {},
                onConfirmRename = {},
                onSelectProfile = {},
                onDeleteProfile = {},
                onOpenAddRoute = {},
                onDismissRouteChooser = {},
                onChooseTailnet = {},
                onChooseExit = {},
                onDismissTailnet = {},
                onTailnetNameChange = {},
                onConfirmTailnet = {},
                onDismissExitPicker = {},
                onRefreshExitNodes = {},
                onSelectExitNode = {},
                onDismissExitRoute = {},
                onExitRouteNameChange = {},
                onConfirmExitRoute = {},
                onDismissRouteDialogs = {},
                onOpenDefaultPicker = {},
                onDismissDefaultPicker = {},
                onChooseDefaultRoute = {},
                onOpenRouteEditor = {},
                onRemoveRoute = {},
                flow = app.taildots.ui.vpn.VpnFlowActions(onOpenRoutesFromLocalNames = {}),
            )
        }
        compose.onNodeWithTag("vpn_local_names_no_tunnel").assertIsDisplayed()
        compose.onNodeWithTag("vpn_local_names_open_routes").assertIsDisplayed()
    }

    @Test
    fun localNameDialogShowsWarningErrorsDeleteNoteAndDispatches() {
        var saved = 0
        var removed = 0
        var via = ""
        val state = baseState().copy(
            localNamesVisible = true,
            localNameDialogVisible = true,
            localNamesUi = app.taildots.presentation.vpn.LocalNamesUi(
                original = "example.com",
                input = "com",
                server = "192.168.1.1",
                via = "wg",
                error = "A rule for every name there is can't be made",
                warning = "Every name ending in .com would be answered by this server.",
                routes = listOf("wg" to "Home", "ts" to "Tailnet"),
            ),
            localNameSheet = app.taildots.presentation.vpn.LocalNameSheetUi(
                serverError = "The server isn't reached through that WireGuard route.",
                deleteNote = "Your rule for lan will answer these names.",
            ),
        )
        setScreen {
            VpnScreen(
                state = state,
                onBack = {},
                onConnect = {},
                onDisconnect = {},
                onOpenPausePicker = {},
                onDismissPausePicker = {},
                onPause = {},
                onResume = {},
                onTryAgain = {},
                onRetrySave = {},
                onOpenReset = {},
                onDismissReset = {},
                onConfirmReset = {},
                onOpenRename = {},
                onDismissRename = {},
                onRenameNameChange = {},
                onConfirmRename = {},
                onSelectProfile = {},
                onDeleteProfile = {},
                onOpenAddRoute = {},
                onDismissRouteChooser = {},
                onChooseTailnet = {},
                onChooseExit = {},
                onDismissTailnet = {},
                onTailnetNameChange = {},
                onConfirmTailnet = {},
                onDismissExitPicker = {},
                onRefreshExitNodes = {},
                onSelectExitNode = {},
                onDismissExitRoute = {},
                onExitRouteNameChange = {},
                onConfirmExitRoute = {},
                onDismissRouteDialogs = {},
                onOpenDefaultPicker = {},
                onDismissDefaultPicker = {},
                onChooseDefaultRoute = {},
                onOpenRouteEditor = {},
                onRemoveRoute = {},
                flow = app.taildots.ui.vpn.VpnFlowActions(
                    onSaveLocalName = { saved++ },
                    onRemoveLocalName = { removed++ },
                    onSelectLocalNameVia = { via = it },
                ),
            )
        }
        compose.onNodeWithTag("vpn_local_name_dialog").assertIsDisplayed()
        compose.onNodeWithTag("vpn_local_name_warning").assertIsDisplayed()
        compose.onNodeWithTag("vpn_local_name_delete_note").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("vpn_local_name_via_ts").performClick()
        compose.onNodeWithTag("vpn_local_name_delete").performScrollTo().performClick()
        assertEquals("ts", via)
        assertEquals(1, removed)
        compose.onNodeWithTag("vpn_local_name_save").assertIsNotEnabled()
    }

    @Test
    fun protectionEntryAndFilterListShowSummaryAndSelections() {
        var opened = 0
        var chosen: String? = "unset"
        setVpn(
            baseState().copy(
                protectionVisible = true,
                filterSummary = "Quad9 · VPN routes",
                filterOptions = listOf(
                    app.taildots.presentation.vpn.FilterOptionRow(null, "None", "Each provider's own blocking, set on its page; Direct apps use the phone's DNS.", false),
                    app.taildots.presentation.vpn.FilterOptionRow("quad9", "Quad9", "Malware", true),
                    app.taildots.presentation.vpn.FilterOptionRow("nextdns", "NextDNS", "What your NextDNS profile blocks", false, detail = "Needs setup"),
                    app.taildots.presentation.vpn.FilterOptionRow("own", "Own DNS server", "https://… (DNS over HTTPS) or tls://… (DNS over TLS)", false),
                ),
                filterRoutes = true,
                filterProviders = listOf("NordVPN"),
            ),
            flow = app.taildots.ui.vpn.VpnFlowActions(
                onOpenProtection = { opened++ },
                onSelectFilter = { chosen = it },
            ),
        )
        compose.onNodeWithTag("vpn_protection_entry").performScrollTo().performClick()
        assertEquals(1, opened)
        compose.onNodeWithTag("vpn_protection_screen").assertIsDisplayed()
        compose.onNodeWithTag("vpn_protection_current").assertTextEquals("Quad9 · VPN routes")
        compose.onNodeWithTag("vpn_protection_screen").performScrollToNode(hasTestTag("vpn_filter_option_none"))
        compose.onNodeWithTag("vpn_filter_option_none").assertExists()
        compose.onNodeWithTag("vpn_protection_screen").performScrollToNode(hasTestTag("vpn_filter_option_quad9"))
        compose.onNodeWithTag("vpn_filter_option_quad9").assertExists()
        compose.onNodeWithTag("vpn_filter_selected_quad9", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("vpn_protection_screen").performScrollToNode(hasTestTag("vpn_filter_option_nextdns"))
        compose.onNodeWithTag("vpn_filter_option_nextdns").assertExists()
        compose.onNodeWithText("Needs setup").assertExists()
        compose.onNodeWithTag("vpn_protection_screen").performScrollToNode(hasTestTag("vpn_filter_option_own"))
        compose.onNodeWithTag("vpn_filter_option_own").assertExists()
        compose.onNodeWithTag("vpn_protection_screen").performScrollToNode(hasTestTag("vpn_filter_scope_routes_desc"))
        compose.onNodeWithTag("vpn_filter_scope_routes_desc").assertTextEquals("Replaces each provider's own blocking (NordVPN)")
        compose.onNodeWithTag("vpn_filter_scope_routes").performClick()
        compose.onNodeWithTag("vpn_protection_screen").performScrollToNode(hasTestTag("vpn_filter_option_none"))
        compose.onNodeWithTag("vpn_filter_option_none").performClick()
        assertEquals(null, chosen)
    }

    @Test
    fun protectionScopesDirectExceptionsDialogsAndErrorsDispatch() {
        val overrides = mutableListOf<Pair<String, Boolean?>>()
        val routesToggles = mutableListOf<Boolean>()
        val directToggles = mutableListOf<Boolean>()
        var pickerOpened = 0
        var saved = 0
        var dismissed = 0
        val state = baseState().copy(
            protectionVisible = true,
            filterSummary = "Own DNS server · not applied",
            filterNotApplied = true,
            filterError = "DNS filter couldn't be applied: engine failed",
            filterOptions = listOf(
                app.taildots.presentation.vpn.FilterOptionRow(null, "None", "Each provider's own blocking.", false),
                app.taildots.presentation.vpn.FilterOptionRow("own", "Own DNS server", "not encrypted", true),
            ),
            filterRoutes = false,
            filterDirect = true,
            filterDirectApps = true,
            filterDirectPkgs = listOf("com.example.alpha"),
            filterDirectAppRows = listOf(app.taildots.presentation.vpn.FilterAppRow("com.example.alpha", "Alpha", through = true, override = null)),
            filterDirectNote = "Direct apps pass through taildots for the filter, unless set Outside.",
            filterPrivateDnsHint = "dns.example",
            filterValueDialogId = "nextdns",
            filterValueInput = "bad-id",
            filterValueError = "Enter a NextDNS profile ID of 1 to 32 letters or digits.",
            filterBusy = false,
        )
        setScreen {
            VpnScreen(
                state = state,
                onBack = {},
                onConnect = {},
                onDisconnect = {},
                onOpenPausePicker = {},
                onDismissPausePicker = {},
                onPause = {},
                onResume = {},
                onTryAgain = {},
                onRetrySave = {},
                onOpenReset = {},
                onDismissReset = {},
                onConfirmReset = {},
                onOpenRename = {},
                onDismissRename = {},
                onRenameNameChange = {},
                onConfirmRename = {},
                onSelectProfile = {},
                onDeleteProfile = {},
                onOpenAddRoute = {},
                onDismissRouteChooser = {},
                onChooseTailnet = {},
                onChooseExit = {},
                onDismissTailnet = {},
                onTailnetNameChange = {},
                onConfirmTailnet = {},
                onDismissExitPicker = {},
                onRefreshExitNodes = {},
                onSelectExitNode = {},
                onDismissExitRoute = {},
                onExitRouteNameChange = {},
                onConfirmExitRoute = {},
                onDismissRouteDialogs = {},
                onOpenDefaultPicker = {},
                onDismissDefaultPicker = {},
                onChooseDefaultRoute = {},
                onOpenRouteEditor = {},
                onRemoveRoute = {},
                flow = app.taildots.ui.vpn.VpnFlowActions(
                    onSetFilterRoutes = { routesToggles += it },
                    onSetFilterDirect = { directToggles += it },
                    onSetFilterAppOverride = { pkg, through -> overrides += pkg to through },
                    onOpenFilterAppPicker = { pickerOpened++ },
                    onSaveFilterValue = { saved++ },
                    onDismissFilterValue = { dismissed++ },
                ),
            )
        }
        compose.onNodeWithTag("vpn_protection_screen").performScrollToNode(hasTestTag("vpn_protection_not_applied"))
        compose.onNodeWithTag("vpn_protection_not_applied").assertExists()
        compose.onNodeWithTag("vpn_protection_screen").performScrollToNode(hasTestTag("vpn_protection_error"))
        compose.onNodeWithTag("vpn_protection_error").assertExists()
        compose.onNodeWithTag("vpn_protection_screen").performScrollToNode(hasTestTag("vpn_filter_scope_routes"))
        compose.onNodeWithTag("vpn_filter_scope_routes").performClick()
        compose.onNodeWithTag("vpn_filter_scope_direct").performClick()
        compose.onNodeWithTag("vpn_protection_screen").performScrollToNode(hasTestTag("vpn_filter_direct_apps_outside"))
        compose.onNodeWithTag("vpn_filter_direct_apps_outside").performClick()
        compose.onNodeWithTag("vpn_protection_screen").performScrollToNode(hasTestTag("vpn_filter_app_toggle_com.example.alpha"))
        compose.onNodeWithTag("vpn_filter_app_toggle_com.example.alpha").performClick()
        compose.onNodeWithTag("vpn_protection_screen").performScrollToNode(hasTestTag("vpn_filter_private_dns_hint"))
        compose.onNodeWithTag("vpn_filter_private_dns_hint").assertExists()
        compose.onNodeWithTag("vpn_filter_value_dialog").assertExists()
        compose.onNodeWithText("Enter a NextDNS profile ID of 1 to 32 letters or digits.").assertExists()
        compose.onNodeWithTag("vpn_filter_value_save").performClick()
        compose.onNodeWithTag("vpn_filter_value_cancel").performClick()
        assertEquals(listOf(true), routesToggles)
        assertEquals(listOf(false), directToggles)
        assertEquals(listOf("com.example.alpha" to false), overrides)
        assertEquals(1, saved)
        assertEquals(1, dismissed)
    }

    @Test
    fun filterAppPickerShowsRowsEmptyStatesAndBackNavigation() {
        var closed = 0
        val overrides = mutableListOf<Pair<String, Boolean?>>()
        setScreen {
            VpnScreen(
                state = baseState().copy(
                    protectionVisible = true,
                    filterAppPickerVisible = true,
                    filterDirectApps = true,
                    filterAppQuery = "",
                    filterAppPickerRows = listOf(
                        app.taildots.presentation.vpn.FilterAppRow("com.example.alpha", "Alpha", through = true, override = null),
                        app.taildots.presentation.vpn.FilterAppRow("com.example.beta", "Beta", through = false, override = false),
                    ),
                ),
                onBack = {},
                onConnect = {},
                onDisconnect = {},
                onOpenPausePicker = {},
                onDismissPausePicker = {},
                onPause = {},
                onResume = {},
                onTryAgain = {},
                onRetrySave = {},
                onOpenReset = {},
                onDismissReset = {},
                onConfirmReset = {},
                onOpenRename = {},
                onDismissRename = {},
                onRenameNameChange = {},
                onConfirmRename = {},
                onSelectProfile = {},
                onDeleteProfile = {},
                onOpenAddRoute = {},
                onDismissRouteChooser = {},
                onChooseTailnet = {},
                onChooseExit = {},
                onDismissTailnet = {},
                onTailnetNameChange = {},
                onConfirmTailnet = {},
                onDismissExitPicker = {},
                onRefreshExitNodes = {},
                onSelectExitNode = {},
                onDismissExitRoute = {},
                onExitRouteNameChange = {},
                onConfirmExitRoute = {},
                onDismissRouteDialogs = {},
                onOpenDefaultPicker = {},
                onDismissDefaultPicker = {},
                onChooseDefaultRoute = {},
                onOpenRouteEditor = {},
                onRemoveRoute = {},
                flow = app.taildots.ui.vpn.VpnFlowActions(
                    onCloseFilterAppPicker = { closed++ },
                    onSetFilterAppOverride = { pkg, through -> overrides += pkg to through },
                ),
            )
        }
        compose.onNodeWithTag("vpn_filter_app_picker").assertIsDisplayed()
        compose.onNodeWithTag("vpn_filter_app_search").assertExists()
        compose.onNodeWithTag("vpn_filter_picker_pick").assertDoesNotExist()
        compose.onNodeWithTag("vpn_filter_picker_outside_com.example.alpha").performClick()
        compose.onNodeWithTag("vpn_filter_picker_through_com.example.beta").performClick()
        compose.onNodeWithTag("vpn_filter_app_picker_back").performClick()
        assertEquals(listOf("com.example.alpha" to false, "com.example.beta" to true), overrides)
        assertEquals(1, closed)
    }

    @Test
    fun viaDialogShowsChoicesOneTunnelSubtitleProblemAndDispatches() {
        var chosen: Triple<String, String?, Boolean>? = null
        var dismissed = 0
        setVpn(
            baseState().copy(
                routes = listOf(VpnRouteRow("exit", "Office", "wireguard", detail = "185.0.0.2:51820")),
                routeCount = 1,
                viaDialogRouteId = "exit",
                viaLabel = "Home",
                viaProblem = "Entry route removed",
                viaChoices = listOf(
                    viaChoice(null, "Straight to the server", selected = false),
                    viaChoice("entry", "Home · WireGuard", subtitle = "Connect through another route first", selected = true),
                    viaChoice("pe", "Home · IVPN, one tunnel", subtitle = "Faster; your network can see the exit server", oneTunnel = true, selected = false),
                ),
            ),
            flow = app.taildots.ui.vpn.VpnFlowActions(
                onChooseRouteVia = { route, entry, one -> chosen = Triple(route, entry, one) },
                onDismissRouteVia = { dismissed++ },
            ),
        )
        compose.onNodeWithTag("vpn_via_dialog").assertExists()
        compose.onNodeWithTag("vpn_via_problem").assertExists()
        compose.onNodeWithTag("vpn_via_heading").assertExists()
        compose.onNodeWithTag("vpn_via_heading").assertTextEquals("Connect through another route first")
        compose.onNodeWithTag("vpn_via_selected_entry", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("vpn_via_choice_pe_one").performScrollTo().performClick()
        assertEquals(Triple("exit", "pe", true), chosen)
        compose.onNodeWithTag("vpn_via_cancel").performScrollTo().performClick()
        assertEquals(1, dismissed)
    }

    private fun viaChoice(
        routeId: String?,
        label: String,
        subtitle: String? = null,
        oneTunnel: Boolean = false,
        selected: Boolean = false,
    ) = app.taildots.presentation.vpn.ViaChoiceRow(routeId, label, subtitle, oneTunnel, selected)

    @Test
    fun routeRowsShowViaTagSpokenAndBrokenTag() {
        setVpn(
            baseState().copy(
                routes = listOf(
                    VpnRouteRow(
                        id = "exit", name = "Office", kind = "wireguard", detail = "185.0.0.2:51820",
                        viaTag = "WG", viaSpoken = ", via Home", viaBroken = false,
                    ),
                    VpnRouteRow(
                        id = "native", name = "Exit", kind = "provider", detail = "IVPN · US",
                        viaTag = "IVPN", viaSpoken = ", via SE, one tunnel", viaBroken = false,
                    ),
                    VpnRouteRow(
                        id = "broken", name = "Broken", kind = "wireguard", detail = "185.0.0.4:51820",
                        viaTag = "?", viaSpoken = "", viaBroken = true,
                        unavailableReason = "Entry route removed",
                    ),
                ),
                routeCount = 3,
            ),
        )
        compose.onNodeWithTag("vpn_route_via_tag_exit", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("vpn_route_via_tag_native", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("vpn_route_via_tag_broken", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("vpn_route_detail_exit").assertExists()
        compose.onNodeWithTag("vpn_route_unavailable_broken").assertExists()
        compose.onNodeWithTag("vpn_route_via_broken").assertIsEnabled()
    }
    @Test
    fun profilesFlowShowsRulesToggleNamedRowsAddTypeReassignPermissionAndInfo() {
        val state = baseState(
            profiles = listOf(
                VpnProfileRow("default", "Default", active = true, ready = true),
                VpnProfileRow("p-work", "Work", active = false, ready = true),
                VpnProfileRow("p-empty", "Empty", active = false, ready = false),
            ),
        ).copy(
            profilesUi = app.taildots.presentation.vpn.NetworkProfilesUi(
                visible = true,
                perWifi = true,
                rules = app.taildots.vpn.SwitchRules.rows(
                    app.taildots.vpn.VpnSetup(
                        routes = listOf(app.taildots.vpn.VpnRoute("a", "A", "test")),
                        profiles = listOf(
                            app.taildots.vpn.VpnProfile("default", "Default", defaultRouteId = "a"),
                            app.taildots.vpn.VpnProfile("p-work", "Work", defaultRouteId = "a"),
                            app.taildots.vpn.VpnProfile("p-empty", "Empty"),
                        ),
                        activeProfileId = "default",
                        onNet = mapOf("wifi" to "default", "mobile" to "p-work"),
                        onWifi = mapOf("Office" to "p-work", "Cafe" to "p-empty"),
                        perWifi = true,
                    ),
                ).map { row ->
                    app.taildots.presentation.vpn.NetworkRuleRow(
                        key = if (row.kind == app.taildots.vpn.SwitchRuleKind.NamedWifi) "wifi:${row.key}" else row.key,
                        label = row.title,
                        subtitle = row.sub,
                        profileId = null,
                        profileLabel = row.profile ?: "Don't switch",
                        named = row.kind == app.taildots.vpn.SwitchRuleKind.NamedWifi,
                        ready = row.sub != "This profile needs a default route first",
                    )
                },
                notSwitched = app.taildots.presentation.vpn.NetworkNotSwitchedUi("p-work", "Work", "Not switched to Work: provider limit."),
                checks = Triple(false, true, true),
                status = app.taildots.vpn.WifiStatus(wifi = true, name = "Office", secure = true),
                addCurrent = app.taildots.vpn.SwitchRules.addCurrentWifiRow(
                    app.taildots.vpn.WifiStatus(wifi = true, name = "Office", secure = true),
                    canRead = false,
                ),
                pickerKey = "wifi:Office",
                pickerTitle = "On Office, switch to",
                pickerChoices = listOf("Don't switch" to null, "Default" to "default", "Work" to "p-work"),
                pickerCurrent = "p-work",
                typeDialogVisible = true,
                typeInput = "Cafe",
                typeError = "That isn't a valid Wi-Fi name.",
                reassign = app.taildots.presentation.vpn.WifiReassignUi(
                    "Office", "default",
                    "Move Office to Default?",
                    "Office is assigned to Work now.",
                    "Move to Default",
                ),
                deleteId = "p-work",
                deleteNote = "Rules pointing to Work will be removed.",
                infoVisible = true,
            ),
        )
        var toggled: Boolean? = null
        var pickedKey = ""
        var removed = ""
        var confirmedDelete = 0
        var dismissedNotSwitched = 0
        var typed = ""
        val flow = app.taildots.ui.vpn.VpnFlowActions(
            onSetPerWifi = { toggled = it },
            onOpenNetworkPicker = { pickedKey = it },
            onRemoveWifiRule = { removed = it },
            onConfirmDeleteProfile = { confirmedDelete++ },
            onDismissNotSwitched = { dismissedNotSwitched++ },
            onWifiTypeInputChange = { typed = it },
        )
        setVpn(state, flow = flow)
        compose.onNodeWithTag("vpn_profiles_screen").assertExists()
        compose.onAllNodesWithTag("vpn_not_switched_dismiss").assertCountEquals(2)
        compose.onAllNodesWithTag("vpn_not_switched_card").assertCountEquals(2)
        compose.onAllNodesWithText("Not switched to Work: provider limit.").assertCountEquals(2)
        compose.onNodeWithTag("vpn_profile_unready_p-empty").assertExists()
        compose.onNodeWithTag("vpn_per_wifi_toggle").performScrollTo().performClick()
        assertEquals(false, toggled)
        compose.onNodeWithTag("vpn_network_rule_wifi:Cafe").performScrollTo().performClick()
        assertEquals("wifi:Cafe", pickedKey)
        compose.onNodeWithTag("vpn_network_rule_wifi:Office_remove").performScrollTo().performClick()
        assertEquals("wifi:Office", removed)
        compose.onNodeWithTag("vpn_network_rule_wifi").performScrollTo().assertExists()
        compose.onNodeWithTag("vpn_network_rule_mobile").assertExists()
        compose.onNodeWithTag("vpn_wifi_add_current").assertIsNotEnabled()
        compose.onNodeWithTag("vpn_wifi_add_current_reason").assertExists()
        compose.onNodeWithTag("vpn_wifi_permission_card").assertExists()
        compose.onNodeWithTag("vpn_wifi_permission_action").assertExists()
        compose.onNodeWithTag("vpn_wifi_open_settings").assertExists()
        compose.onNodeWithTag("vpn_network_picker_dialog").assertExists()
        compose.onNodeWithTag("vpn_network_choice_p-work").assertExists()
        compose.onNodeWithTag("vpn_wifi_type_dialog").assertExists()
        compose.onNodeWithText("That isn't a valid Wi-Fi name.").assertExists()
        compose.onNodeWithTag("vpn_wifi_type_field").performTextReplacement("Home")
        assertEquals("Home", typed)
        compose.onNodeWithTag("vpn_wifi_reassign_dialog").assertExists()
        compose.onNodeWithText("Move Office to Default?").assertExists()
        compose.onNodeWithTag("vpn_profile_delete_dialog").assertExists()
        compose.onNodeWithTag("vpn_profile_delete_note").assertExists()
        compose.onNodeWithTag("vpn_profile_delete_confirm").performClick()
        assertEquals(1, confirmedDelete)
        compose.onNodeWithTag("vpn_profiles_info_dialog").assertExists()
        compose.onNodeWithText("Switch by itself", useUnmergedTree = true).assertExists()
    }

    @Test
    fun profilesFlowBackFollowsInnerDialogsThenCloses() {
        val state = baseState().copy(
            profilesUi = app.taildots.presentation.vpn.NetworkProfilesUi(
                visible = true,
                infoVisible = true,
                pickerKey = "wifi",
                pickerTitle = "On Wi-Fi, switch to",
                pickerChoices = listOf("Don't switch" to null),
            ),
        )
        var backs = 0
        setVpn(state, flow = app.taildots.ui.vpn.VpnFlowActions(onProfilesBack = { backs++ }))
        compose.onNodeWithTag("vpn_profiles_screen").assertExists()
        requireNotNull(backDispatcher).onBackPressed()
        assertEquals(1, backs)
        compose.onNodeWithTag("vpn_profiles_back").performClick()
        assertEquals(2, backs)
    }

    @Test
    fun profilesFlowOffShowsOnWifiAndMobileAndNoNamedRows() {
        val setup = app.taildots.vpn.VpnSetup(
            routes = listOf(app.taildots.vpn.VpnRoute("a", "A", "test")),
            profiles = listOf(app.taildots.vpn.VpnProfile("default", "Default", defaultRouteId = "a")),
            activeProfileId = "default",
            onNet = mapOf("wifi" to "default"),
        )
        val state = baseState().copy(
            profilesUi = app.taildots.presentation.vpn.NetworkProfilesUi(
                visible = true,
                perWifi = false,
                rules = app.taildots.vpn.SwitchRules.rows(setup).map { row ->
                    app.taildots.presentation.vpn.NetworkRuleRow(
                        key = row.key,
                        label = row.title,
                        subtitle = row.sub,
                        profileId = null,
                        profileLabel = row.profile ?: "Don't switch",
                        named = false,
                        ready = true,
                    )
                },
            ),
        )
        setVpn(state)
        compose.onNodeWithTag("vpn_profiles_screen").assertExists()
        compose.onNodeWithTag("vpn_network_rule_wifi").assertExists()
        compose.onNodeWithText("Any Wi-Fi, public ones too, and a cable").assertExists()
        compose.onNodeWithTag("vpn_network_rule_mobile").assertExists()
        compose.onNodeWithTag("vpn_wifi_type_name").assertDoesNotExist()
        compose.onNodeWithTag("vpn_wifi_add_current").assertDoesNotExist()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class VpnProviderScreenUiTest {
    @get:Rule
    val compose = createComposeRule()

    private fun base(): VpnUiState = VpnUiState(
        loading = false,
        phase = VpnPhase.Off,
        profiles = listOf(VpnProfileRow("default", "Default", active = true)),
        activeProfileName = "Default",
        defaultRouteLabel = "Not set",
    )

    private fun setScreen(state: VpnUiState, onBack: () -> Unit = {}, onInput: (String, String) -> Unit = { _, _ -> }, onSubmit: () -> Unit = {}) {
        compose.setContent {
            TaildotsTheme(darkTheme = true) {
                VpnScreen(
                    state = state,
                    onBack = {},
                    onConnect = {},
                    onDisconnect = {},
                    onOpenPausePicker = {},
                    onDismissPausePicker = {},
                    onPause = {},
                    onResume = {},
                    onTryAgain = {},
                    onRetrySave = {},
                    onOpenReset = {},
                    onDismissReset = {},
                    onConfirmReset = {},
                    onOpenRename = {},
                    onDismissRename = {},
                    onRenameNameChange = {},
                    onConfirmRename = {},
                    onSelectProfile = {},
                    onDeleteProfile = {},
                    onOpenAddRoute = {},
                    onDismissRouteChooser = {},
                    onChooseTailnet = {},
                    onChooseExit = {},
                    onDismissTailnet = {},
                    onTailnetNameChange = {},
                    onConfirmTailnet = {},
                    onDismissExitPicker = {},
                    onRefreshExitNodes = {},
                    onSelectExitNode = {},
                    onDismissExitRoute = {},
                    onExitRouteNameChange = {},
                    onConfirmExitRoute = {},
                    onDismissRouteDialogs = {},
                    flow = app.taildots.ui.vpn.VpnFlowActions(
                        onProviderBack = onBack,
                        onProviderInputChange = onInput,
                        onSubmitProviderSignIn = onSubmit,
                    ),
                )
            }
        }
    }

    @Test
    fun routesTabShowsProvidersAndServersEntry() {
        setScreen(base())
        compose.onNodeWithTag("vpn_providers_entry").assertExists()
        compose.onNodeWithText("Providers & servers").assertExists()
    }

    @Test
    fun providerListShowsSignedInRowsAndChooserEntries() {
        setScreen(
            base().copy(
                providersVisible = true,
                providerRows = listOf(
                    app.taildots.presentation.vpn.VpnProviderRow(
                        id = "nord", name = "NordVPN", accountLabel = "Account saved",
                        status = "Signed in", routeCount = 2, signedIn = true,
                    ),
                ),
            ),
        )
        compose.onNodeWithTag("vpn_providers_list").assertIsDisplayed()
        compose.onNodeWithTag("vpn_provider_row_nord").assertIsDisplayed()
        compose.onNodeWithTag("vpn_provider_status_nord", useUnmergedTree = true).assertTextEquals("Signed in")
        compose.onNodeWithTag("vpn_provider_add").assertIsDisplayed()
    }

    @Test
    fun signInFormMasksSecretFieldAndShowsChallengeAndSlots() {
        setScreen(
            base().copy(
                providersVisible = true,
                providerSignInId = "nord",
                providerInputs = mapOf("username" to "me@example.com", "password" to "secret-pass"),
                providerChallenge = app.taildots.presentation.vpn.VpnProviderChallengeUi(
                    provider = "nord",
                    message = "Enter the code",
                    field = app.taildots.vpn.provider.ProviderField("confirmation", "Two-factor code", secret = false),
                    value = "",
                ),
            ),
        )
        compose.onNodeWithTag("vpn_provider_signin_nord").assertIsDisplayed()
        compose.onNodeWithTag("vpn_provider_challenge").assertIsDisplayed()
        compose.onNodeWithTag("vpn_provider_challenge_field").assertIsDisplayed()
    }

    @Test
    fun providerPageShowsSummaryAndOptions() {
        setScreen(
            base().copy(
                providersVisible = true,
                providerPageId = "mullvad",
                providerFacts = app.taildots.vpn.VpnProviderFacts(
                    provider = "mullvad",
                    plan = "Paid until Jan 1, 2027",
                    device = "Named phone",
                    limitLine = "Mullvad allows 5 devices. taildots is using 1.",
                    options = emptyList(),
                ),
                providerOptions = listOf(
                    app.taildots.presentation.vpn.VpnProviderOptionUi(
                        key = "protect",
                        label = "DNS content blocking",
                        sub = "Ads, trackers and malware",
                        choices = listOf(
                            app.taildots.vpn.provider.ProviderChoice("on", "On"),
                            app.taildots.vpn.provider.ProviderChoice("off", "Off"),
                        ),
                        selected = "off",
                    ),
                ),
            ),
        )
        compose.onNodeWithTag("vpn_provider_page_mullvad").assertIsDisplayed()
        compose.onNodeWithTag("vpn_provider_plan").assertTextEquals("Paid until Jan 1, 2027")
        compose.onNodeWithTag("vpn_provider_limit").assertIsDisplayed()
        compose.onNodeWithTag("vpn_provider_option_protect").assertIsDisplayed()
        compose.onNodeWithTag("vpn_provider_page_add_route").assertIsDisplayed()
    }

    @Test
    fun providerOptionShowsDisabledReasonWhileFilterCoversRoutes() {
        setScreen(
            base().copy(
                providersVisible = true,
                providerPageId = "mullvad",
                providerFacts = app.taildots.vpn.VpnProviderFacts(provider = "mullvad"),
                providerOptions = listOf(
                    app.taildots.presentation.vpn.VpnProviderOptionUi(
                        key = "protect",
                        label = "DNS content blocking",
                        sub = "Ads, trackers and malware",
                        choices = listOf(
                            app.taildots.vpn.provider.ProviderChoice("on", "On"),
                            app.taildots.vpn.provider.ProviderChoice("off", "Off"),
                        ),
                        selected = "off",
                        disabledReason = "Off while the DNS filter is on for VPN routes",
                    ),
                ),
            ),
        )
        compose.onNodeWithTag("vpn_provider_page_mullvad").assertIsDisplayed()
        compose.onNodeWithTag("vpn_provider_option_disabled_protect").assertExists()
        compose.onNodeWithTag("vpn_provider_option_protect_on").assertIsNotEnabled()
    }
}
