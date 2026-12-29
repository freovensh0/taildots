package app.taildots.ui

import android.app.Application
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import app.taildots.presentation.vpn.VpnAppGroup
import app.taildots.presentation.vpn.VpnAppRow
import app.taildots.presentation.vpn.VpnProfileRow
import app.taildots.presentation.vpn.VpnRouteRow
import app.taildots.presentation.vpn.VpnUiState
import app.taildots.ui.theme.TaildotsTheme
import app.taildots.ui.vpn.VpnScreen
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
class PerAppScreenUiTest {
    @get:Rule
    val compose = createComposeRule()

    private var backDispatcher: OnBackPressedDispatcher? = null
    private lateinit var stateHolder: MutableState<VpnUiState>

    private fun baseState(): VpnUiState = VpnUiState(
        loading = false,
        phase = VpnPhase.Off,
        profiles = listOf(VpnProfileRow("default", "Default", active = true)),
        activeProfileName = "Default",
        routes = listOf(
            VpnRouteRow("route-a", "Route A", "wireguard", detail = "vpn.example.net:51820", isDefault = true),
            VpnRouteRow("route-b", "Route B", "tailscale_exit", detail = "exit-one", unavailableReason = "Exit node is offline."),
        ),
        routeCount = 2,
        defaultRouteLabel = "Route A",
    )

    private val rows = listOf(
        VpnAppRow(
            packageName = "com.example.alpha",
            label = "Alpha",
            assignment = null,
            assignmentText = "Default: Route A",
        ),
        VpnAppRow(
            packageName = "com.example.beta",
            label = "Beta",
            assignment = "route-a",
            assignmentText = "Route A",
            badge = "WG",
        ),
        VpnAppRow(
            packageName = "com.example.gamma",
            label = "Gamma",
            assignment = "direct",
            assignmentText = "Direct",
            badge = "DIRECT",
            directInside = true,
        ),
        VpnAppRow(
            packageName = "com.android.settings",
            label = "Settings",
            system = true,
            assignment = null,
            assignmentText = "Default: Route A",
        ),
        VpnAppRow(
            packageName = "com.example.stale",
            label = "Stale App",
            assignment = "direct",
            assignmentText = "Signing identity changed",
            badge = "REVIEW",
            stale = true,
            reason = "App 'Stale App' signing identity changed. Review its choice in VPN.",
        ),
        VpnAppRow(
            packageName = "com.example.gone",
            label = "Gone App",
            installed = false,
            assignment = "route-a",
            assignmentText = "Not installed",
            badge = "WG",
            assignable = false,
        ),
    )

    private class Callbacks {
        var openSelector = 0
        var dismissSelector = 0
        var onQuery: (String) -> Unit = {}
        var onClearQuery = 0
        var onToggleSystem = 0
        var onRetry = 0
        var onOpenChoice: (String) -> Unit = {}
        var dismissChoice = 0
        var onChoose: (String, String?) -> Unit = { _, _ -> }
        var onEnterBulk = 0
        var exitBulk = 0
        var onToggleSelected: (String) -> Unit = {}
        var onSelectAll = 0
        var onClearSelection = 0
        var onApplyBulk: (String?) -> Unit = {}
        var onRemoveNotInstalled: (String) -> Unit = {}
        var onReset: (String) -> Unit = {}
    }

    private fun setScreen(state: VpnUiState, callbacks: Callbacks = Callbacks(), scrollable: Boolean = true) {
        stateHolder = mutableStateOf(state)
        compose.setContent {
            val owner = LocalOnBackPressedDispatcherOwner.current
            SideEffect { backDispatcher = owner?.onBackPressedDispatcher }
            TaildotsTheme(darkTheme = true) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .then(if (scrollable) Modifier.verticalScroll(rememberScrollState()) else Modifier),
                ) {
                    VpnScreen(
                        state = stateHolder.value,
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
                        onOpenNewProfile = {},
                        onDismissNewProfile = {},
                        onNewProfileNameChange = {},
                        onConfirmNewProfile = {},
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
                        onOpenAppsSelector = { callbacks.openSelector++ },
                        onDismissAppsSelector = { callbacks.dismissSelector++ },
                        onAppsQueryChange = callbacks.onQuery,
                        onClearAppsQuery = { callbacks.onClearQuery++ },
                        onToggleSystemApps = { callbacks.onToggleSystem++ },
                        onRetryLoadApps = { callbacks.onRetry++ },
                        onOpenAppChoice = { callbacks.onOpenChoice(it) },
                        onDismissAppChoice = { callbacks.dismissChoice++ },
                        onChooseAppAssignment = { pkg, choice -> callbacks.onChoose(pkg, choice) },
                        onEnterAppsBulkMode = { callbacks.onEnterBulk++ },
                        onExitAppsBulkMode = { callbacks.exitBulk++ },
                        onToggleAppSelected = { callbacks.onToggleSelected(it) },
                        onSelectAllVisibleApps = { callbacks.onSelectAll++ },
                        onClearAppSelection = { callbacks.onClearSelection++ },
                        onApplyBulkAssignment = { callbacks.onApplyBulk(it) },
                        onRemoveNotInstalledApp = { callbacks.onRemoveNotInstalled(it) },
                        onResetAppAssignment = { callbacks.onReset(it) },
                    )
                }
            }
        }
        compose.waitForIdle()
    }

    private fun updateState(transform: (VpnUiState) -> VpnUiState) {
        compose.runOnUiThread { stateHolder.value = transform(stateHolder.value) }
        compose.waitForIdle()
    }

    private fun openAppsTab() {
        compose.onNodeWithTag("vpn_tab_apps").performScrollTo().performClick()
        compose.waitForIdle()
    }

    @Test
    fun appsSectionShowsEmptyStateAndManageAction() {
        val callbacks = Callbacks()
        setScreen(baseState(), callbacks)
        openAppsTab()
        compose.onNodeWithTag("vpn_apps_empty").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("No apps assigned").assertExists()
        compose.onNodeWithTag("vpn_apps_follow_default").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("vpn_manage_apps").performScrollTo().performClick()
        assertEquals(1, callbacks.openSelector)
    }

    @Test
    fun appsSectionShowsGroupedSummaryFollowDefaultWarningsLockdownAndSharedUid() {
        setScreen(
            baseState().copy(
                appGroups = listOf(
                    VpnAppGroup("route-a", "Route A", "WG", listOf("com.example.beta")),
                    VpnAppGroup("direct", "Direct", "DIRECT", listOf("com.example.gamma")),
                ),
                followDefaultCount = 4,
                appStaleCount = 1,
                appStaleLabels = listOf("Stale App"),
                appNotInstalledCount = 1,
                appNotInstalledLabels = listOf("Gone App"),
                lockdown = true,
                appSharedUidNote = "Direct app Gamma shares a user ID with Beta, so it stays inside the VPN and follows it.",
            ),
        )
        openAppsTab()
        compose.onNodeWithTag("vpn_apps_group_route-a").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("vpn_apps_group_badge_route-a").assertExists()
        compose.onAllNodesWithText("Route A").assertCountEquals(2)
        compose.onNodeWithTag("vpn_apps_group_packages_route-a").assertExists()
        compose.onNodeWithTag("vpn_apps_group_direct").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("4 apps follow default").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("vpn_apps_review_warning").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Stale App", substring = true).assertExists()
        compose.onNodeWithTag("vpn_apps_not_installed_warning").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("vpn_apps_lockdown_note").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("vpn_apps_shared_uid_note").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun appsSectionWarningsLinkToSelectorForReview() {
        val callbacks = Callbacks()
        setScreen(
            baseState().copy(
                appGroups = listOf(VpnAppGroup("direct", "Direct", "DIRECT", listOf("com.example.stale"))),
                appStaleCount = 1,
                appStaleLabels = listOf("Stale App"),
                appNotInstalledCount = 1,
                appNotInstalledLabels = listOf("Gone App"),
            ),
            callbacks,
        )
        openAppsTab()
        compose.onNodeWithTag("vpn_apps_not_installed_action").performScrollTo().performClick()
        assertEquals(1, callbacks.openSelector)
        compose.onNodeWithTag("vpn_apps_review_action").performScrollTo().performClick()
        assertEquals(2, callbacks.openSelector)
    }

    @Test
    fun selectorShowsLoadingThenErrorAndRetry() {
        val callbacks = Callbacks()
        setScreen(
            baseState().copy(appsSelectorVisible = true, appsLoading = true, appsRows = rows),
            callbacks,
            scrollable = false,
        )
        compose.onNodeWithTag("vpn_apps_selector").assertIsDisplayed()
        compose.onNodeWithTag("vpn_apps_loading").assertIsDisplayed()

        updateState {
            it.copy(
                appsLoading = false,
                appsError = "Couldn't load installed apps. Try again.",
            )
        }
        compose.onNodeWithTag("vpn_apps_error").assertIsDisplayed()
        compose.onNodeWithTag("vpn_apps_retry").performClick()
        assertEquals(1, callbacks.onRetry)
    }

    @Test
    fun selectorShowsEmptyInstalledAndNotInstalledRemoval() {
        val callbacks = Callbacks()
        val removed = mutableListOf<String>()
        callbacks.onRemoveNotInstalled = { removed += it }
        setScreen(
            baseState().copy(appsSelectorVisible = true, appsRows = rows.filter { !it.installed }),
            callbacks,
            scrollable = false,
        )
        compose.onNodeWithTag("vpn_apps_installed_empty").assertIsDisplayed()
        compose.onNodeWithTag("vpn_app_not_installed_com.example.gone").assertExists()
        compose.onNodeWithTag("vpn_app_not_installed_state_com.example.gone", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("vpn_app_not_installed_remove_com.example.gone").performClick()
        assertEquals(listOf("com.example.gone"), removed)
    }

    @Test
    fun selectorSearchClearSystemToggleAndNoMatch() {
        val callbacks = Callbacks()
        val queries = mutableListOf<String>()
        callbacks.onQuery = { queries += it }
        setScreen(
            baseState().copy(
                appsSelectorVisible = true,
                appsRows = rows,
                appsSystemCount = 1,
                appsQuery = "zzz",
            ),
            callbacks,
            scrollable = false,
        )
        compose.onNodeWithTag("vpn_apps_search").performTextReplacement("alpha")
        assertTrue(queries.isNotEmpty())
        compose.onNodeWithTag("vpn_apps_search_clear").performClick()
        assertEquals(1, callbacks.onClearQuery)
        compose.onNodeWithTag("vpn_apps_no_match").assertIsDisplayed()
        compose.onNodeWithText("No apps match").assertExists()
        compose.onNodeWithTag("vpn_apps_no_match_clear").performClick()
        assertEquals(2, callbacks.onClearQuery)

        updateState { it.copy(appsQuery = "") }
        compose.onNodeWithTag("vpn_apps_system_toggle").assertIsDisplayed()
        compose.onNodeWithText("1 system apps").assertExists()
        compose.onNodeWithTag("vpn_apps_system_toggle").performClick()
        assertEquals(1, callbacks.onToggleSystem)
        // System app without an assignment is hidden by default.
        compose.onNodeWithTag("vpn_app_row_com.example.alpha").assertExists()
        compose.onNodeWithTag("vpn_apps_selector").performScrollToNode(hasTestTag("vpn_app_row_com.example.beta"))
        compose.onNodeWithTag("vpn_app_badge_com.example.beta", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("vpn_apps_selector").performScrollToNode(hasTestTag("vpn_app_row_com.example.alpha"))
        compose.onNodeWithTag("vpn_app_assignment_com.example.alpha", useUnmergedTree = true).assertExists()
    }

    @Test
    fun selectorHidesSystemAppsByDefaultAndShowsThemWhenToggled() {
        setScreen(
            baseState().copy(
                appsSelectorVisible = true,
                appsRows = rows,
                appsSystemCount = 1,
                appsShowSystem = false,
            ),
            scrollable = false,
        )
        compose.onNodeWithTag("vpn_apps_selector").performScrollToNode(hasTestTag("vpn_app_row_com.example.alpha"))
        compose.onNodeWithTag("vpn_app_row_com.android.settings").assertDoesNotExist()

        updateState { it.copy(appsShowSystem = true) }
        compose.onNodeWithTag("vpn_apps_selector").performScrollToNode(hasTestTag("vpn_app_row_com.android.settings"))
        compose.onNodeWithTag("vpn_app_row_com.android.settings").assertExists()
        compose.onNodeWithTag("vpn_apps_selector").performScrollToNode(hasTestTag("vpn_apps_system_toggle"))
        compose.onNodeWithText("Hide").assertExists()
    }

    @Test
    fun selectorShowsStaleReviewAndResetActions() {
        val callbacks = Callbacks()
        val reset = mutableListOf<String>()
        callbacks.onReset = { reset += it }
        setScreen(
            baseState().copy(appsSelectorVisible = true, appsRows = rows),
            callbacks,
            scrollable = false,
        )
        compose.onNodeWithTag("vpn_apps_selector").performScrollToNode(hasTestTag("vpn_app_row_com.example.stale"))
        compose.onNodeWithTag("vpn_app_row_com.example.stale").assertExists()
        compose.onNodeWithTag("vpn_app_review_com.example.stale", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("vpn_app_reset_com.example.stale", useUnmergedTree = true).performClick()
        assertEquals(listOf("com.example.stale"), reset)
        compose.onNodeWithTag("vpn_apps_selector").performScrollToNode(hasTestTag("vpn_app_not_installed_com.example.gone"))
        compose.onNodeWithText("Not installed").assertExists()
    }

    @Test
    fun bulkModeShowsCheckboxesSelectAllActionsAndApplying() {
        val callbacks = Callbacks()
        val applied = mutableListOf<String?>()
        callbacks.onApplyBulk = { applied += it }
        setScreen(
            baseState().copy(
                appsSelectorVisible = true,
                appsRows = rows,
                appsBulkMode = true,
                appsSelected = setOf("com.example.alpha"),
                appsSystemCount = 1,
            ),
            callbacks,
            scrollable = false,
        )
        compose.onNodeWithTag("vpn_apps_selected_count").assertExists()
        compose.onNodeWithText("1 selected").assertExists()
        compose.onNodeWithTag("vpn_apps_select_all").performClick()
        assertEquals(1, callbacks.onSelectAll)
        compose.onNodeWithTag("vpn_apps_bulk_bar").assertExists()
        compose.onNodeWithTag("vpn_apps_bulk_follow").performClick()
        compose.onNodeWithTag("vpn_apps_bulk_direct").performClick()
        compose.onNodeWithTag("vpn_apps_bulk_route-b").performClick()
        assertEquals(listOf(null, "direct", "route-b"), applied)
        compose.onNodeWithTag("vpn_apps_bulk_clear").performClick()
        assertEquals(1, callbacks.onClearSelection)
        compose.onNodeWithTag("vpn_apps_bulk_done").performClick()
        assertEquals(1, callbacks.exitBulk)
        compose.onNodeWithTag("vpn_apps_selector").performScrollToNode(hasTestTag("vpn_app_row_com.example.alpha"))
        compose.onNodeWithTag("vpn_app_check_com.example.alpha", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("vpn_app_row_com.example.alpha").performClick()
        assertTrue(applied.isNotEmpty())

        updateState {
            it.copy(
                appsSelected = setOf("com.example.alpha", "com.example.stale"),
                appsBulkMode = true,
                appsRows = it.appsRows.map { row ->
                    if (row.packageName == "com.example.stale") row.copy(assignable = false) else row
                },
            )
        }
        compose.onNodeWithTag("vpn_apps_selector").performScrollToNode(hasTestTag("vpn_apps_bulk_bar"))
        compose.onNodeWithTag("vpn_apps_bulk_unassignable").assertExists()

        updateState { it.copy(appsApplying = true) }
        compose.onNodeWithTag("vpn_apps_selector").performScrollToNode(hasTestTag("vpn_apps_bulk_bar"))
        compose.onNodeWithTag("vpn_apps_applying").assertExists()
    }

    @Test
    fun choiceSheetShowsFollowDefaultDirectRoutesUnavailableCurrentAndExplanations() {
        val callbacks = Callbacks()
        val chosen = mutableListOf<Pair<String, String?>>()
        callbacks.onChoose = { pkg, route -> chosen += pkg to route }
        setScreen(
            baseState().copy(
                appsSelectorVisible = true,
                appsRows = rows,
                appsChoicePackage = "com.example.beta",
                appsChoiceLabel = "Beta",
                appsChoiceLockdownNote = "Block connections without VPN is on. Direct apps can't bypass the VPN during lockdown; they stay inside the VPN and use the direct outbound.",
                appsChoiceSharedUidNote = "Shares a user ID with Gamma, which uses the VPN. This app stays inside the VPN and follows those apps instead of being excluded.",
                appsChoiceError = "App 'Beta' isn't installed. Assign it again after installing it.",
                appsChoiceUnavailableReason = "Signing identity changed",
            ),
            callbacks,
            scrollable = false,
        )
        compose.onNodeWithTag("vpn_app_choice_sheet").assertIsDisplayed()
        compose.onNodeWithTag("vpn_app_choice_stale_note").assertExists()
        compose.onNodeWithTag("vpn_app_choice_error").assertExists()
        compose.onNodeWithTag("vpn_app_choice_lockdown_note").assertExists()
        compose.onNodeWithTag("vpn_app_choice_shared_note").assertExists()
        val sheet = compose.onNodeWithTag("vpn_app_choice_sheet")
        sheet.performScrollToNode(hasTestTag("vpn_app_choice_direct"))
        compose.onNodeWithTag("vpn_app_choice_subtitle_follow", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("Uses the profile default: Route A").assertExists()
        compose.onNodeWithTag("vpn_app_choice_direct").assertExists()
        sheet.performScrollToNode(hasTestTag("vpn_app_choice_route-a"))
        compose.onNodeWithTag("vpn_app_choice_current_route-a", useUnmergedTree = true).assertExists()
        sheet.performScrollToNode(hasTestTag("vpn_app_choice_route-b"))
        compose.onNodeWithTag("vpn_app_choice_unavailable_route-b", useUnmergedTree = true).assertExists()
        sheet.performScrollToNode(hasTestTag("vpn_app_choice_route-a"))
        compose.onNodeWithTag("vpn_app_choice_route-a").performClick()
        sheet.performScrollToNode(hasTestTag("vpn_app_choice_direct"))
        compose.onNodeWithTag("vpn_app_choice_direct").performClick()
        sheet.performScrollToNode(hasTestTag("vpn_app_choice_follow"))
        compose.onNodeWithTag("vpn_app_choice_follow").performClick()
        assertEquals(
            listOf(
                "com.example.beta" to "route-a",
                "com.example.beta" to "direct",
                "com.example.beta" to null,
            ),
            chosen,
        )
    }

    @Test
    fun choiceSheetFollowDefaultWithoutDefaultGuidesToRoutes() {
        setScreen(
            baseState().copy(
                defaultRouteLabel = "Not set",
                appsSelectorVisible = true,
                appsRows = rows,
                appsChoicePackage = "com.example.alpha",
                appsChoiceLabel = "Alpha",
            ),
            scrollable = false,
        )
        compose.onNodeWithTag("vpn_app_choice_sheet").assertIsDisplayed()
        compose.onNodeWithText("No default route is set. Set one in Routes", substring = true).assertExists()
    }

    @Test
    fun backPriorityClosesChoiceThenSelectorThenBulkAndBottomNavStaysHidden() {
        val callbacks = Callbacks()
        setScreen(
            baseState().copy(
                appsSelectorVisible = true,
                appsRows = rows,
                appsChoicePackage = "com.example.alpha",
                appsChoiceLabel = "Alpha",
            ),
            callbacks,
            scrollable = false,
        )
        compose.runOnUiThread { backDispatcher?.onBackPressed() }
        compose.waitForIdle()
        assertEquals(1, callbacks.dismissChoice)
        assertEquals(0, callbacks.dismissSelector)

        updateState { it.copy(appsChoicePackage = null) }
        compose.runOnUiThread { backDispatcher?.onBackPressed() }
        compose.waitForIdle()
        assertEquals(1, callbacks.dismissSelector)
        assertEquals(0, callbacks.exitBulk)

        updateState { it.copy(appsBulkMode = true) }
        compose.runOnUiThread { backDispatcher?.onBackPressed() }
        compose.waitForIdle()
        assertEquals(1, callbacks.exitBulk)
    }

    @Test
    fun selectorIsModalOverVpnPageAndNotASeparatePage() {
        setScreen(
            baseState().copy(appsSelectorVisible = true, appsRows = rows),
            scrollable = false,
        )
        compose.onNodeWithTag("vpn_apps_modal").assertExists()
        compose.onNodeWithTag("vpn_apps_selector").assertIsDisplayed()
        compose.onNodeWithTag("vpn_screen").assertExists()
    }

    @Test
    fun selectorNotShownWhenClosed() {
        setScreen(baseState(), scrollable = true)
        compose.onNodeWithTag("vpn_apps_modal").assertDoesNotExist()
        compose.onNodeWithTag("vpn_screen").assertExists()
        openAppsTab()
        compose.onNodeWithTag("vpn_manage_apps").performScrollTo().assertIsDisplayed()
    }
}
