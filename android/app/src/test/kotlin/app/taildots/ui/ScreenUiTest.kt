package app.taildots.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTextInput
import app.taildots.core.Attachment
import app.taildots.core.ClipboardDevice
import app.taildots.core.ClipboardInfo
import app.taildots.core.ClipboardStatus
import app.taildots.core.ConnectionState
import app.taildots.core.Grants
import app.taildots.presentation.devices.DevicesUiState
import app.taildots.presentation.devices.GrantKind
import app.taildots.presentation.inbox.InboxSegment
import app.taildots.presentation.inbox.InboxUiState
import app.taildots.presentation.onboarding.ConnectionUiState
import app.taildots.presentation.send.SendUiState
import app.taildots.presentation.settings.SettingsUiState
import app.taildots.testing.clipboardInfo
import app.taildots.testing.device
import app.taildots.testing.inboxItem
import app.taildots.testing.incomingPair
import app.taildots.testing.outboxItem
import app.taildots.testing.status
import app.taildots.ui.devices.DeviceDetailContent
import app.taildots.ui.devices.DevicesScreen
import app.taildots.ui.inbox.InboxScreen
import app.taildots.ui.onboarding.OnboardingScreen
import app.taildots.ui.send.SendScreen
import app.taildots.ui.settings.SettingsScreen
import app.taildots.ui.theme.TaildotsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class ScreenUiTest {

    @get:Rule
    val compose = createComposeRule()

    private fun setScreen(
        dark: Boolean = true,
        scrollable: Boolean = true,
        content: @Composable () -> Unit,
    ) {
        compose.setContent {
            TaildotsTheme(darkTheme = dark) {
                val modifier = if (scrollable) {
                    Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                } else {
                    Modifier.fillMaxSize()
                }
                Column(modifier = modifier) {
                    content()
                }
            }
        }
    }

    private fun setOnboarding(
        state: ConnectionUiState = ConnectionUiState(),
        permitted: Boolean = false,
        onDeviceNameChange: (String) -> Unit = {},
        onAuthKeyChange: (String) -> Unit = {},
        onBrowserLogin: () -> Unit = {},
        onKeyLogin: () -> Unit = {},
        onRetryBrowser: () -> Unit = {},
        onRetryKey: () -> Unit = {},
        onRetryCore: () -> Unit = {},
        onRequestNotifications: () -> Unit = {},
    ) {
        setScreen(scrollable = false) {
            OnboardingScreen(
                state = state,
                notificationsPermitted = permitted,
                onDeviceNameChange = onDeviceNameChange,
                onAuthKeyChange = onAuthKeyChange,
                onBrowserLogin = onBrowserLogin,
                onKeyLogin = onKeyLogin,
                onRetryBrowser = onRetryBrowser,
                onRetryKey = onRetryKey,
                onRetryCore = onRetryCore,
                onRequestNotifications = onRequestNotifications,
            )
        }
    }

    @Test
    fun onboardingShowsLoadingState() {
        setOnboarding(state = ConnectionUiState(loading = true))
        compose.onNodeWithTag("onboarding_screen").assertIsDisplayed()
        compose.onNodeWithText("CHECKING CONNECTION").assertIsDisplayed()
        compose.onNodeWithTag("onboarding_device_name").assertDoesNotExist()
    }

    @Test
    fun onboardingShowsCoreError() {
        setOnboarding(state = ConnectionUiState(loading = false, coreError = "Tailnet core is not running."))
        compose.onNodeWithTag("onboarding_core_error").assertIsDisplayed()
        compose.onNodeWithText("Tailnet core is not running.").assertIsDisplayed()
        compose.onNodeWithTag("onboarding_device_name").assertDoesNotExist()
    }

    @Test
    fun onboardingCoreRetryInvokesCallback() {
        var retryCore = 0
        setOnboarding(
            state = ConnectionUiState(loading = false, coreError = "Tailnet core is not running."),
            onRetryCore = { retryCore += 1 },
        )
        compose.onNodeWithText("Retry").performClick()
        assertEquals(1, retryCore)
    }

    @Test
    fun onboardingLoginInputsInvokeCallbacks() {
        var deviceName: String? = null
        var authKey: String? = null
        var browser = 0
        var key = 0
        setOnboarding(
            state = ConnectionUiState(
                loading = false,
                status = status(state = "needs_login", deviceId = null),
                deviceName = "phone",
                authKey = "tskey",
            ),
            onDeviceNameChange = { deviceName = it },
            onAuthKeyChange = { authKey = it },
            onBrowserLogin = { browser += 1 },
            onKeyLogin = { key += 1 },
        )
        compose.onNodeWithTag("onboarding_device_name").performScrollTo().performTextReplacement("new-phone")
        assertEquals("new-phone", deviceName)
        compose.onNodeWithTag("onboarding_auth_key").performScrollTo().performTextReplacement("tskey-auth-1")
        assertEquals("tskey-auth-1", authKey)
        compose.onNodeWithTag("onboarding_browser_login").performClick()
        compose.onNodeWithTag("onboarding_key_login").performScrollTo().performClick()
        assertEquals(1, browser)
        assertEquals(1, key)
    }

    @Test
    fun onboardingShowsErrorsBusyAndPendingRetries() {
        var retryBrowser = 0
        var retryKey = 0
        setOnboarding(
            state = ConnectionUiState(
                loading = false,
                status = status(state = "needs_login", deviceId = null),
                error = "Sign-in timed out. Check the connection and try again.",
                browserBusy = true,
                authUrl = "https://login.example/a",
                deviceNameError = "Enter a device name.",
                authKeyError = "Enter an auth key.",
            ),
            onRetryBrowser = { retryBrowser += 1 },
            onRetryKey = { retryKey += 1 },
        )
        compose.onNodeWithText("Sign-in timed out. Check the connection and try again.").assertIsDisplayed()
        compose.onNodeWithText("Waiting for browser…").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Enter a device name.").assertIsDisplayed()
        compose.onNodeWithText("Enter an auth key.").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("onboarding_device_name").assertIsNotEnabled()
        compose.onNodeWithTag("onboarding_browser_login").assertIsNotEnabled()
        compose.onNodeWithTag("onboarding_key_login").assertIsNotEnabled()

        compose.onNodeWithText("Retry").performScrollTo().performClick()
        assertEquals(1, retryKey)
        assertEquals(0, retryBrowser)
    }

    @Test
    fun onboardingConnectedStatusContinueAndNotifications() {
        var continueClicks = 0
        var notifications = 0
        setOnboarding(
            state = ConnectionUiState(
                loading = false,
                status = status(state = "running", deviceId = "self-1", deviceName = "phone"),
                deviceName = "phone",
                message = "Signed in.",
                keyBusy = false,
            ),
            permitted = false,
            onBrowserLogin = { continueClicks += 1 },
            onRequestNotifications = { notifications += 1 },
        )
        compose.onNodeWithText("Signed in.").assertIsDisplayed()
        compose.onNodeWithTag("onboarding_browser_login").assertDoesNotExist()
        compose.onNodeWithTag("onboarding_auth_key").assertDoesNotExist()
        compose.onNodeWithTag("onboarding_continue").performScrollTo().performClick()
        compose.onNodeWithTag("onboarding_notifications").performScrollTo().performClick()
        assertEquals(1, continueClicks)
        assertEquals(1, notifications)
    }

    @Test
    fun onboardingNotificationsGrantedHidesButton() {
        setOnboarding(
            state = ConnectionUiState(
                loading = false,
                status = status(state = "running", deviceId = "self-1", deviceName = "phone"),
                deviceName = "phone",
            ),
            permitted = true,
        )
        compose.onNodeWithText("NOTIFICATIONS ALLOWED").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("onboarding_notifications").assertDoesNotExist()
    }

    private fun devicesState(
        status: app.taildots.core.CoreStatus? = status(state = "running", pairedCount = 1, onlineCount = 2),
        devices: List<app.taildots.core.Device> = listOf(
            device(id = "self-1", name = "phone", paired = false, self = true),
            device(id = "peer-1", name = "laptop", paired = true, online = true, grants = Grants(send = true, clipboard = true)),
            device(id = "peer-2", name = "tablet", paired = false, online = true),
        ),
        incomingPairs: List<app.taildots.core.IncomingPairRequest> = emptyList(),
        dialogRequest: app.taildots.core.IncomingPairRequest? = null,
        loading: Boolean = false,
    ) = DevicesUiState(
        status = status,
        devices = devices,
        incomingPairs = incomingPairs,
        dialogRequest = dialogRequest,
        loading = loading,
    )

    private fun setDevices(
        state: DevicesUiState,
        onRefresh: () -> Unit = {},
        onPair: (String) -> Unit = {},
        onRetryPair: () -> Unit = {},
        onDismissPairError: () -> Unit = {},
        onOpenDevice: (String) -> Unit = {},
        onOpenRename: () -> Unit = {},
        onRenameChange: (String) -> Unit = {},
        onConfirmRename: () -> Unit = {},
        onDismissRename: () -> Unit = {},
        onApproveIncoming: (Boolean, Boolean, Boolean) -> Unit = { _, _, _ -> },
        onDenyIncoming: () -> Unit = {},
        onDismissIncoming: () -> Unit = {},
        onReviewIncoming: (String) -> Unit = {},
        onDismissMessage: () -> Unit = {},
        onClearError: () -> Unit = {},
    ) {
        setScreen {
            DevicesScreen(
                state = state,
                onRefresh = onRefresh,
                onPair = onPair,
                onRetryPair = onRetryPair,
                onDismissPairError = onDismissPairError,
                onOpenDevice = onOpenDevice,
                onOpenRename = onOpenRename,
                onRenameChange = onRenameChange,
                onConfirmRename = onConfirmRename,
                onDismissRename = onDismissRename,
                onApproveIncoming = onApproveIncoming,
                onDenyIncoming = onDenyIncoming,
                onDismissIncoming = onDismissIncoming,
                onReviewIncoming = onReviewIncoming,
                onDismissMessage = onDismissMessage,
                onClearError = onClearError,
            )
        }
    }

    @Test
    fun devicesLoadingState() {
        setDevices(DevicesUiState(loading = true))
        compose.onNodeWithTag("devices_screen").assertIsDisplayed()
        compose.onNodeWithTag("devices_loading").assertIsDisplayed()
        compose.onNodeWithTag("devices_dot_matrix")
            .assertIsDisplayed()
            .assertContentDescriptionContains("Tailnet status STARTING, 0 paired, 0 online")
    }

    @Test
    fun devicesEmptyStates() {
        setDevices(DevicesUiState(loading = false, status = status(state = "running")))
        compose.onNodeWithTag("devices_loading").assertDoesNotExist()
        compose.onNodeWithTag("paired_empty").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("peers_empty").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun devicesRendersStatusPairedPeersAndCallbacks() {
        var refresh = 0
        var pair: String? = null
        var openDevice: String? = null
        var openRename = 0
        setDevices(
            state = devicesState(),
            onRefresh = { refresh += 1 },
            onPair = { pair = it },
            onOpenDevice = { openDevice = it },
            onOpenRename = { openRename += 1 },
        )
        compose.onNodeWithTag("devices_dot_matrix")
            .assertContentDescriptionContains("Tailnet status ONLINE, 1 paired, 2 online")
        compose.onNodeWithTag("device_row_peer-1").assertExists()
        compose.onNodeWithText("laptop").assertExists()
        compose.onNodeWithTag("pair_peer-2").performScrollTo().performClick()
        assertEquals("peer-2", pair)
        compose.onNodeWithTag("device_row_peer-1").performScrollTo().performClick()
        assertEquals("peer-1", openDevice)
        compose.onNodeWithTag("device_rename_open").performScrollTo().performClick()
        assertEquals(1, openRename)
        compose.onNodeWithTag("devices_refresh").performScrollTo().performClick()
        assertEquals(1, refresh)
    }

    @Test
    fun devicesShowsMessagesErrorsAndPendingPairing() {
        var retryPair = 0
        var dismissPair = 0
        var clearError = 0
        setDevices(
            state = devicesState().copy(
                message = "Paired with tablet.",
                error = "Tailnet core is not running.",
                pairError = "Device is offline. Pairing needs the peer online.",
                pairErrorTargetId = "peer-2",
                pairErrorTargetName = "tablet",
                pairingTargetId = "peer-3",
                pairingTargetName = "watch",
            ),
            onRetryPair = { retryPair += 1 },
            onDismissPairError = { dismissPair += 1 },
            onClearError = { clearError += 1 },
        )
        compose.onNodeWithTag("devices_message").assertExists()
        compose.onNodeWithText("Paired with tablet.").assertExists()
        compose.onNodeWithTag("pair_pending_banner").assertExists()
        compose.onNodeWithText("Pairing with watch…").assertExists()
        compose.onNodeWithTag("pair_error").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Pairing with tablet failed.").assertExists()
        compose.onNode(hasText("Retry") and hasAnyAncestor(hasTestTag("pair_error"))).performScrollTo().performClick()
        compose.onNodeWithTag("pair_error_dismiss").performScrollTo().performClick()
        assertEquals(1, retryPair)
        assertEquals(1, dismissPair)
        compose.onNodeWithTag("devices_error").performScrollTo().assertExists()
        compose.onNode(hasText("Dismiss") and hasAnyAncestor(hasTestTag("devices_error"))).performClick()
        assertEquals(1, clearError)
        compose.onNodeWithTag("pair_peer-2").performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun devicesDismissedIncomingRequestsCanBeReviewed() {
        var reviewed: String? = null
        val request = incomingPair(requestId = "req-1", name = "tablet")
        setDevices(
            state = devicesState(
                incomingPairs = listOf(request),
                dialogRequest = null,
            ).copy(dismissedPairIds = setOf("req-1")),
            onReviewIncoming = { reviewed = it },
        )
        compose.onNodeWithTag("pair_request_review_req-1").performScrollTo().performClick()
        assertEquals("req-1", reviewed)
        compose.onNodeWithText("Wants to pair").assertExists()
    }

    @Test
    fun devicesRenameDialogDispatchesTextAndActions() {
        var changed: String? = null
        var confirmed = 0
        var dismissed = 0
        setDevices(
            state = devicesState().copy(
                renameVisible = true,
                renameText = "phone",
                renameError = "Use letters, digits and hyphens only.",
            ),
            onRenameChange = { changed = it },
            onConfirmRename = { confirmed += 1 },
            onDismissRename = { dismissed += 1 },
        )
        compose.onNodeWithText("Rename this device").assertIsDisplayed()
        compose.onNodeWithTag("device_rename_field").performTextReplacement("phone-2")
        compose.onNodeWithTag("device_rename_save").performClick()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Use letters, digits and hyphens only.").assertIsDisplayed()
        assertEquals("phone-2", changed)
        assertEquals(1, confirmed)
        assertEquals(1, dismissed)
    }

    @Test
    fun devicesIncomingPairDialogTogglesAndDispatches() {
        var approved: Triple<Boolean, Boolean, Boolean>? = null
        var denied = 0
        var dismissed = 0
        setDevices(
            state = devicesState(
                incomingPairs = listOf(incomingPair(requestId = "req-1", name = "tablet")),
                dialogRequest = incomingPair(requestId = "req-1", name = "tablet"),
            ),
            onApproveIncoming = { s, c, sh -> approved = Triple(s, c, sh) },
            onDenyIncoming = { denied += 1 },
            onDismissIncoming = { dismissed += 1 },
        )
        compose.onNodeWithTag("pairing_dialog").assertIsDisplayed()
        compose.onNodeWithTag("grant_send_toggle").assertIsOn()
        compose.onNodeWithTag("grant_clipboard_toggle").assertIsOff().performScrollTo().performClick()
        compose.onNodeWithTag("grant_shell_toggle").assertIsOff().performScrollTo().performClick()
        compose.onNodeWithTag("pairing_approve").performClick()
        assertEquals(Triple(true, true, true), approved)
        compose.onNodeWithTag("pairing_deny").performClick()
        assertEquals(1, denied)
    }

    @Test
    fun devicesIncomingPairDialogBusyDisablesActions() {
        setDevices(
            state = devicesState(
                dialogRequest = incomingPair(requestId = "req-1", name = "tablet"),
                incomingPairs = listOf(incomingPair(requestId = "req-1", name = "tablet")),
            ).copy(incomingBusy = true),
        )
        compose.onNodeWithTag("pairing_dialog").assertIsDisplayed()
        compose.onNodeWithTag("pairing_approve").assertIsNotEnabled()
        compose.onNodeWithTag("pairing_deny").assertIsNotEnabled()
        compose.onNodeWithTag("grant_send_toggle").assertIsNotEnabled()
    }

    private fun detailState(
        devices: List<app.taildots.core.Device> = listOf(
            device(
                id = "peer-1",
                name = "laptop",
                paired = true,
                online = true,
                grants = Grants(send = true, clipboard = false, shell = false),
            ),
        ),
    ) = DevicesUiState(
        devices = devices,
        detailNodeId = "peer-1",
        loading = false,
        status = status(state = "running"),
    )

    @Test
    fun detailMissingDeviceAndBack() {
        var back = 0
        setScreen {
            DeviceDetailContent(
                state = DevicesUiState(detailNodeId = "gone", status = status()),
                onBack = { back += 1 },
                onToggleGrant = { _, _ -> },
                onRequestUnpair = {},
                onDismissUnpair = {},
                onConfirmUnpair = {},
            )
        }
        compose.onNodeWithTag("device_detail_screen").assertIsDisplayed()
        compose.onNodeWithText("Device unavailable").assertIsDisplayed()
        compose.onNodeWithTag("detail_unpair").assertDoesNotExist()
        compose.onNodeWithTag("device_detail_back").performClick()
        assertEquals(1, back)
    }

    @Test
    fun detailGrantsAndUnpairDialogDispatch() {
        var toggle: Pair<GrantKind, Boolean>? = null
        var requestUnpair = 0
        var dismissUnpair = 0
        var confirmUnpair = 0
        setScreen {
            DeviceDetailContent(
                state = detailState().copy(
                    showUnpairConfirm = true,
                    detailMessage = "Grants updated.",
                ),
                onBack = {},
                onToggleGrant = { kind, value -> toggle = kind to value },
                onRequestUnpair = { requestUnpair += 1 },
                onDismissUnpair = { dismissUnpair += 1 },
                onConfirmUnpair = { confirmUnpair += 1 },
            )
        }
        compose.onNodeWithText("laptop").assertIsDisplayed()
        compose.onNodeWithText("Node peer-1").assertIsDisplayed()
        compose.onNodeWithTag("detail_grant_send").assertIsOn()
        compose.onNodeWithTag("detail_grant_clipboard").performScrollTo().assertIsOff().performClick()
        compose.onNodeWithTag("detail_grant_shell").assertIsOff()
        assertEquals(GrantKind.Clipboard to true, toggle)

        compose.onNodeWithTag("detail_message").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("detail_unpair").performScrollTo().performClick()
        assertEquals(1, requestUnpair)
        compose.onNodeWithTag("unpair_confirm").performClick()
        compose.onNodeWithTag("unpair_cancel").performClick()
        assertEquals(1, confirmUnpair)
        assertEquals(1, dismissUnpair)
    }

    private fun setSend(
        state: SendUiState,
        onTextChange: (String) -> Unit = {},
        onPickImage: () -> Unit = {},
        onPickFile: () -> Unit = {},
        onClearAttachment: () -> Unit = {},
        onToggleTarget: (String) -> Unit = {},
        onSelectAllTargets: () -> Unit = {},
        onSend: () -> Unit = {},
        onCancelOutbox: (String) -> Unit = {},
        onRetryOutbox: (String) -> Unit = {},
        onDismissMessage: () -> Unit = {},
        onClearError: () -> Unit = {},
    ) {
        setScreen {
            SendScreen(
                state = state,
                onTextChange = onTextChange,
                onPickImage = onPickImage,
                onPickFile = onPickFile,
                onClearAttachment = onClearAttachment,
                onToggleTarget = onToggleTarget,
                onSelectAllTargets = onSelectAllTargets,
                onSend = onSend,
                onCancelOutbox = onCancelOutbox,
                onRetryOutbox = onRetryOutbox,
                onDismissMessage = onDismissMessage,
                onClearError = onClearError,
            )
        }
    }

    @Test
    fun sendLoadingState() {
        setSend(SendUiState(loading = true))
        compose.onNodeWithTag("send_screen").assertIsDisplayed()
        compose.onNodeWithTag("send_targets_loading").assertExists()
        compose.onNodeWithTag("send_button").assertIsNotEnabled()
        compose.onNodeWithTag("outbox_empty").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun sendNoTargetsEmptyOutbox() {
        setSend(SendUiState(loading = false))
        compose.onNodeWithTag("send_no_targets").assertExists()
        compose.onNodeWithText("No transfers yet").assertExists()
    }

    @Test
    fun sendTargetsAttachmentAndDispatch() {
        var text: String? = null
        var toggle: String? = null
        var selectAll = 0
        var send = 0
        var pickImage = 0
        var pickFile = 0
        var clearAttachment = 0
        val devices = listOf(
            device(id = "peer-1", name = "laptop", paired = true, grants = Grants(send = true)),
            device(id = "peer-2", name = "tablet", paired = true, grants = Grants(send = true)),
        )
        setSend(
            state = SendUiState(
                text = "hello",
                attachment = Attachment(path = "/tmp/a.png", name = "a.png", mime = "image/png", size = 2048, kind = "image"),
                devices = devices,
                selectedIds = setOf("peer-1"),
                loading = false,
            ),
            onTextChange = { text = it },
            onToggleTarget = { toggle = it },
            onSelectAllTargets = { selectAll += 1 },
            onSend = { send += 1 },
            onPickImage = { pickImage += 1 },
            onPickFile = { pickFile += 1 },
            onClearAttachment = { clearAttachment += 1 },
        )
        compose.onNodeWithTag("send_text").performTextReplacement("hello!")
        compose.onNodeWithTag("send_attachment").assertExists()
        compose.onNodeWithTag("send_pick_image").performClick()
        compose.onNodeWithTag("send_pick_file").performClick()
        compose.onNodeWithTag("send_attachment_remove").performClick()
        compose.onNodeWithTag("send_target_peer-1").performScrollTo().assertIsOn()
        compose.onNodeWithTag("send_target_peer-2").performScrollTo().assertIsOff().performClick()
        compose.onNodeWithTag("send_select_all").performScrollTo().performClick()
        compose.onNodeWithTag("send_button").performScrollTo().performClick()
        assertEquals("hello!", text)
        assertEquals("peer-2", toggle)
        assertEquals(1, selectAll)
        assertEquals(1, send)
        assertEquals(1, pickImage)
        assertEquals(1, pickFile)
        assertEquals(1, clearAttachment)
        compose.onNodeWithText("Send file").assertExists()
    }

    @Test
    fun sendOutboxShowsProgressActionsAndDispatches() {
        var canceled: String? = null
        var retried: String? = null
        setSend(
            state = SendUiState(
                loading = false,
                devices = listOf(device(id = "peer-1", name = "laptop")),
                outbox = listOf(
                    outboxItem(id = "out-1", status = "pending", progress = 40),
                    outboxItem(id = "out-2", status = "failed", error = "Device is offline.", attempts = 2),
                    outboxItem(id = "out-3", status = "done", progress = 100),
                ),
            ),
            onCancelOutbox = { canceled = it },
            onRetryOutbox = { retried = it },
        )
        compose.onNodeWithTag("outbox_item_out-1").performScrollTo().assertExists()
        compose.onNodeWithTag("outbox_cancel_out-1").performScrollTo().performClick()
        compose.onNodeWithTag("outbox_item_out-2").performScrollTo().assertExists()
        compose.onNodeWithText("Device is offline.").assertExists()
        compose.onNodeWithTag("outbox_retry_out-2").performScrollTo().performClick()
        compose.onNodeWithTag("outbox_status_out-3").assertExists()
        compose.onNodeWithTag("outbox_cancel_out-3").assertDoesNotExist()
        assertEquals("out-1", canceled)
        assertEquals("out-2", retried)
    }

    @Test
    fun sendBannersAndErrorDismiss() {
        var dismissMessage = 0
        var clearError = 0
        setSend(
            state = SendUiState(
                loading = false,
                message = "Queued for 1 device.",
                error = "Enter a message.",
                importing = true,
                sending = true,
            ),
            onDismissMessage = { dismissMessage += 1 },
            onClearError = { clearError += 1 },
        )
        compose.onNodeWithTag("send_message").assertIsDisplayed()
        compose.onNodeWithTag("send_error").assertIsDisplayed()
        compose.onNodeWithTag("send_text").assertIsNotEnabled()
        compose.onNodeWithTag("send_button").assertIsNotEnabled()
        compose.onNodeWithTag("send_message_dismiss").performClick()
        compose.onNodeWithTag("send_error_dismiss").performClick()
        assertEquals(1, dismissMessage)
        assertEquals(1, clearError)
    }

    private fun setInbox(
        state: InboxUiState,
        onSelectSegment: (InboxSegment) -> Unit = {},
        onRefresh: () -> Unit = {},
        onCopyText: (app.taildots.core.InboxItem) -> Unit = {},
        onOpenItem: (app.taildots.core.InboxItem) -> Unit = {},
        onShareItem: (app.taildots.core.InboxItem) -> Unit = {},
        onDeleteItem: (app.taildots.core.InboxItem) -> Unit = {},
        onDismissMessage: () -> Unit = {},
        onClearError: () -> Unit = {},
    ) {
        setScreen {
            InboxScreen(
                state = state,
                onSelectSegment = onSelectSegment,
                onRefresh = onRefresh,
                onCopyText = onCopyText,
                onOpenItem = onOpenItem,
                onShareItem = onShareItem,
                onDeleteItem = onDeleteItem,
                onDismissMessage = onDismissMessage,
                onClearError = onClearError,
            )
        }
    }

    @Test
    fun inboxLoadingState() {
        setInbox(InboxUiState(loading = true))
        compose.onNodeWithTag("inbox_screen").assertIsDisplayed()
        compose.onNodeWithTag("inbox_loading").assertIsDisplayed()
        compose.onNodeWithTag("inbox_segment_received").assertIsOn()
        compose.onNodeWithTag("inbox_segment_sent").assertIsOff()
        compose.onNodeWithText("Received 0").assertExists()
        compose.onNodeWithText("Sent 0").assertExists()
        compose.onNodeWithTag("inbox_expiry_notice").assertIsDisplayed()
    }

    @Test
    fun inboxEmptyReceivedState() {
        setInbox(InboxUiState(loading = false))
        compose.onNodeWithTag("inbox_empty_received").assertExists()
        compose.onNodeWithTag("inbox_expiry_notice").assertExists()
    }

    @Test
    fun inboxEmptySentSegmentsAndRefresh() {
        var segment: InboxSegment? = null
        var refresh = 0
        setInbox(
            state = InboxUiState(loading = false, segment = InboxSegment.Sent),
            onSelectSegment = { segment = it },
            onRefresh = { refresh += 1 },
        )
        compose.onNodeWithTag("inbox_empty_sent").assertExists()
        compose.onNodeWithTag("inbox_segment_received").performClick()
        compose.onNodeWithTag("inbox_refresh").performClick()
        assertEquals(InboxSegment.Received, segment)
        assertEquals(1, refresh)
    }

    @Test
    fun inboxItemsActionsAndSegments() {
        val textItem = inboxItem(id = "in-1", direction = "in", kind = "text", text = "hello there", peerName = "laptop")
        val fileItem = inboxItem(
            id = "out-1",
            direction = "out",
            kind = "file",
            name = "report.pdf",
            path = "/tmp/report.pdf",
            peerName = "tablet",
            status = "failed",
            error = "Device is offline.",
        )
        var segment: InboxSegment? = null
        var copied: app.taildots.core.InboxItem? = null
        var opened: app.taildots.core.InboxItem? = null
        var shared: app.taildots.core.InboxItem? = null
        var deleted: app.taildots.core.InboxItem? = null
        setInbox(
            state = InboxUiState(loading = false, items = listOf(textItem, fileItem)),
            onSelectSegment = { segment = it },
            onCopyText = { copied = it },
            onOpenItem = { opened = it },
            onShareItem = { shared = it },
            onDeleteItem = { deleted = it },
        )
        compose.onNodeWithTag("inbox_item_in-1").assertExists()
        compose.onNodeWithText("hello there").assertExists()
        compose.onNodeWithText("laptop").assertExists()
        compose.onNodeWithTag("inbox_copy_in-1").performClick()
        compose.onNodeWithTag("inbox_delete_in-1").performClick()
        assertEquals(textItem, copied)
        assertEquals(textItem, deleted)
        compose.onNodeWithTag("inbox_segment_sent").performClick()
        assertEquals(InboxSegment.Sent, segment)
    }

    @Test
    fun inboxSentItemsShowFileActionsAndStatus() {
        val fileItem = inboxItem(
            id = "out-1",
            direction = "out",
            kind = "file",
            name = "report.pdf",
            path = "/tmp/report.pdf",
            peerName = "tablet",
            status = "failed",
            error = "Device is offline.",
        )
        var opened: app.taildots.core.InboxItem? = null
        var shared: app.taildots.core.InboxItem? = null
        var deleted: app.taildots.core.InboxItem? = null
        setInbox(
            state = InboxUiState(loading = false, segment = InboxSegment.Sent, items = listOf(fileItem)),
            onOpenItem = { opened = it },
            onShareItem = { shared = it },
            onDeleteItem = { deleted = it },
        )
        compose.onNodeWithText("report.pdf").assertIsDisplayed()
        compose.onNodeWithText("Device is offline.").assertExists()
        compose.onNodeWithText("FAILED").assertExists()
        compose.onNodeWithText("tablet").assertExists()
        compose.onNodeWithTag("inbox_copy_out-1").assertDoesNotExist()
        compose.onNodeWithTag("inbox_open_out-1").performClick()
        compose.onNodeWithTag("inbox_share_out-1").performClick()
        compose.onNodeWithTag("inbox_delete_out-1").performClick()
        assertEquals(fileItem, opened)
        assertEquals(fileItem, shared)
        assertEquals(fileItem, deleted)
    }

    @Test
    fun inboxErrorsMessageAndBusyStates() {
        var dismissMessage = 0
        var clearError = 0
        var refresh = 0
        setInbox(
            state = InboxUiState(
                loading = false,
                items = listOf(inboxItem(id = "in-1", text = "hello")),
                message = "Item deleted.",
                error = "Tailnet core is not running.",
                busyIds = setOf("in-1"),
            ),
            onDismissMessage = { dismissMessage += 1 },
            onClearError = { clearError += 1 },
            onRefresh = { refresh += 1 },
        )
        compose.onNodeWithTag("inbox_message").assertIsDisplayed()
        compose.onNodeWithTag("inbox_error").assertIsDisplayed()
        compose.onNodeWithTag("inbox_copy_in-1").assertIsNotEnabled()
        compose.onNodeWithTag("inbox_delete_in-1").assertIsNotEnabled()
        compose.onNodeWithTag("inbox_message_dismiss").performClick()
        compose.onNodeWithTag("inbox_error_dismiss").performClick()
        compose.onNodeWithText("Retry").performClick()
        assertEquals(1, dismissMessage)
        assertEquals(1, clearError)
        assertEquals(1, refresh)
    }

    private fun settingsState() = SettingsUiState(
        serviceEnabled = true,
        notificationsEnabled = true,
        notificationsPermitted = true,
        deviceName = "phone",
        deviceNameInput = "phone",
        loggedIn = true,
        status = status(state = "running", deviceName = "phone"),
        clipboard = ClipboardInfo(
            status = ClipboardStatus(masterEnabled = true, tool = "wl-paste", lastSyncUnix = 1_700_000_000L, lastError = "Clipboard sync failed."),
            devices = listOf(
                ClipboardDevice(nodeId = "peer-1", name = "laptop", paired = true, enabled = true, grant = true),
                ClipboardDevice(nodeId = "peer-2", name = "tablet", paired = true, enabled = false, grant = false),
                ClipboardDevice(nodeId = "peer-3", name = "watch", paired = false, enabled = false, grant = true),
            ),
        ),
        devices = listOf(
            device(id = "self-1", name = "phone", paired = false, self = true),
            device(id = "peer-1", name = "laptop", paired = true, grants = Grants(send = true, clipboard = true)),
        ),
        appVersion = "0.1.0",
    )

    private fun setSettings(
        state: SettingsUiState,
        onServiceToggle: (Boolean) -> Unit = {},
        onNotificationsToggle: (Boolean) -> Unit = {},
        onRequestNotifications: () -> Unit = {},
        onOpenNotificationSettings: () -> Unit = {},
        onAuthKeyChange: (String) -> Unit = {},
        onSignIn: () -> Unit = {},
        onDeviceNameChange: (String) -> Unit = {},
        onRename: () -> Unit = {},
        onClipboardMasterToggle: (Boolean) -> Unit = {},
        onClipboardDeviceToggle: (String, Boolean) -> Unit = { _, _ -> },
        onOpenDevice: (String) -> Unit = {},
        onDismissMessage: () -> Unit = {},
        onClearError: () -> Unit = {},
        onOpenVpnBackup: () -> Unit = {},
        onCloseVpnBackup: () -> Unit = {},
        onBackupMode: (String) -> Unit = {},
        onBackupKeysChange: (Boolean) -> Unit = {},
        onBackupPassphraseChange: (String) -> Unit = {},
        onBackupPassphraseConfirmChange: (String) -> Unit = {},
        onBackupKeepCurrentChange: (Boolean) -> Unit = {},
        onBackupWeakAcceptChange: (Boolean) -> Unit = {},
        onBackupSharedAcceptChange: (Boolean) -> Unit = {},
        onBackupSeal: () -> ByteArray? = { null },
        onBackupSealed: () -> Unit = {},
        onBackupSealFailed: (String) -> Unit = {},
        onBackupFile: (ByteArray) -> Unit = {},
        onConfirmBackupRestore: () -> Unit = {},
    ) {
        setScreen {
            SettingsScreen(
                state = state,
                onServiceToggle = onServiceToggle,
                onNotificationsToggle = onNotificationsToggle,
                onRequestNotifications = onRequestNotifications,
                onOpenNotificationSettings = onOpenNotificationSettings,
                onAuthKeyChange = onAuthKeyChange,
                onSignIn = onSignIn,
                onDeviceNameChange = onDeviceNameChange,
                onRename = onRename,
                onClipboardMasterToggle = onClipboardMasterToggle,
                onClipboardDeviceToggle = onClipboardDeviceToggle,
                onOpenDevice = onOpenDevice,
                onDismissMessage = onDismissMessage,
                onClearError = onClearError,
                onOpenVpnBackup = onOpenVpnBackup,
                onCloseVpnBackup = onCloseVpnBackup,
                onBackupMode = onBackupMode,
                onBackupKeysChange = onBackupKeysChange,
                onBackupPassphraseChange = onBackupPassphraseChange,
                onBackupPassphraseConfirmChange = onBackupPassphraseConfirmChange,
                onBackupKeepCurrentChange = onBackupKeepCurrentChange,
                onBackupWeakAcceptChange = onBackupWeakAcceptChange,
                onBackupSharedAcceptChange = onBackupSharedAcceptChange,
                onBackupSeal = onBackupSeal,
                onBackupSealed = onBackupSealed,
                onBackupSealFailed = onBackupSealFailed,
                onBackupFile = onBackupFile,
                onConfirmBackupRestore = onConfirmBackupRestore,
            )
        }
    }

    @Test
    fun settingsRendersAllSectionsAndClipboardDevices() {
        setSettings(settingsState())
        compose.onNodeWithTag("settings_screen").assertIsDisplayed()
        compose.onNodeWithTag("settings_service_toggle").assertIsOn()
        compose.onNodeWithTag("settings_notifications_toggle").assertIsOn()
        compose.onNodeWithTag("settings_clipboard_master").assertIsOn()
        compose.onNodeWithTag("settings_clipboard_note").assertExists()
        compose.onNodeWithText("wl-paste").assertExists()
        compose.onNodeWithTag("settings_clipboard_error").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("settings_clipboard_device_peer-1").performScrollTo().assertIsOn()
        compose.onNodeWithTag("settings_clipboard_device_peer-2").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithTag("settings_clipboard_device_peer-3").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithText("tablet (no grant)").assertExists()
        compose.onNodeWithTag("settings_device_manage_peer-1").performScrollTo().performClick()
        compose.onAllNodesWithText("0.1.0").assertCountEquals(2)
        compose.onNodeWithTag("settings_devices_empty").assertDoesNotExist()
    }

    @Test
    fun settingsInteractionsDispatchCallbacks() {
        var service: Boolean? = null
        var notifications: Boolean? = null
        var authKey: String? = null
        var signIn = 0
        var name: String? = null
        var rename = 0
        var master: Boolean? = null
        var deviceToggle: Pair<String, Boolean>? = null
        var openDevice: String? = null
        setSettings(
            state = settingsState(),
            onServiceToggle = { service = it },
            onNotificationsToggle = { notifications = it },
            onAuthKeyChange = { authKey = it },
            onSignIn = { signIn += 1 },
            onDeviceNameChange = { name = it },
            onRename = { rename += 1 },
            onClipboardMasterToggle = { master = it },
            onClipboardDeviceToggle = { id, value -> deviceToggle = id to value },
            onOpenDevice = { openDevice = it },
        )
        compose.onNodeWithTag("settings_service_toggle").performClick()
        assertEquals(false, service)
        compose.onNodeWithTag("settings_auth_key").performScrollTo().performTextReplacement("tskey-auth-1")
        assertEquals("tskey-auth-1", authKey)
        compose.onNodeWithTag("settings_sign_in").performScrollTo().performClick()
        assertEquals(1, signIn)
        compose.onNodeWithTag("settings_device_name").performScrollTo().performTextReplacement("new-phone")
        assertEquals("new-phone", name)
        compose.onNodeWithTag("settings_rename_save").performScrollTo().performClick()
        assertEquals(1, rename)
        compose.onNodeWithTag("settings_notifications_toggle").performScrollTo().performClick()
        assertEquals(false, notifications)
        compose.onNodeWithTag("settings_clipboard_master").performScrollTo().performClick()
        assertEquals(false, master)
        compose.onNodeWithTag("settings_clipboard_device_peer-1").performScrollTo().performClick()
        assertEquals("peer-1" to false, deviceToggle)
        compose.onNodeWithTag("settings_device_manage_peer-1").performScrollTo().performClick()
        assertEquals("peer-1", openDevice)
    }

    @Test
    fun settingsShowsErrorsMessagesAndMissingPermission() {
        var dismissMessage = 0
        var clearError = 0
        var request = 0
        var system = 0
        setSettings(
            state = SettingsUiState(
                serviceEnabled = false,
                notificationsEnabled = false,
                notificationsPermitted = false,
                deviceName = "phone",
                deviceNameInput = "phone",
                deviceNameError = "Enter a device name.",
                loggedIn = false,
                status = status(state = "needs_login", deviceId = null, error = "Sign in required."),
                authKeyError = "Enter an auth key.",
                message = "Device renamed to phone.",
                error = "Tailnet core is not running.",
                appVersion = "",
                clipboardLoading = false,
                clipboard = null,
            ),
            onDismissMessage = { dismissMessage += 1 },
            onClearError = { clearError += 1 },
            onRequestNotifications = { request += 1 },
            onOpenNotificationSettings = { system += 1 },
        )
        compose.onNodeWithTag("settings_message").assertIsDisplayed()
        compose.onNodeWithTag("settings_error").assertIsDisplayed()
        compose.onNodeWithTag("settings_status_error").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("settings_clipboard_unavailable").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("settings_devices_empty").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("settings_service_toggle").assertIsOff()
        compose.onNodeWithTag("settings_notifications_toggle").performScrollTo().assertIsOff()
        compose.onNodeWithText("PERMISSION NEEDED").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("settings_request_notifications").performScrollTo().performClick()
        compose.onNodeWithTag("settings_notification_system").performScrollTo().performClick()
        compose.onNodeWithTag("settings_message_dismiss").performScrollTo().performClick()
        compose.onNodeWithTag("settings_error_dismiss").performScrollTo().performClick()
        assertEquals(1, request)
        assertEquals(1, system)
        assertEquals(1, dismissMessage)
        assertEquals(1, clearError)
        compose.onNodeWithText("Sign in required").assertExists()
        compose.onNodeWithText("1.0.0").assertExists()
    }

    @Test
    fun settingsLoadingClipboardState() {
        setSettings(
            state = SettingsUiState(
                clipboardLoading = true,
                clipboard = null,
                notificationsPermitted = true,
            ),
        )
        compose.onNodeWithTag("settings_clipboard_loading").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("PERMISSION GRANTED").assertExists()
    }

    @Test
    fun settingsClipboardToolErrorState() {
        setSettings(
            state = SettingsUiState(
                clipboardLoading = false,
                notificationsPermitted = true,
                clipboard = clipboardInfo(
                    masterEnabled = false,
                    tool = null,
                    toolError = "No clipboard tool found. Install wl-clipboard or xclip.",
                ),
            ),
        )
        compose.onNodeWithTag("settings_clipboard_tool_error").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("settings_clipboard_devices_empty").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("settings_clipboard_master").performScrollTo().assertIsEnabled().assertIsOff()
    }

    @Test
    fun settingsDisabledBusyStates() {
        val busy = settingsState().copy(
            serviceEnabled = false,
            notificationsEnabled = false,
            deviceNameInput = "phone",
            renaming = true,
            signingIn = true,
            clipboardBusy = true,
        )
        setSettings(busy)
        compose.onNodeWithTag("settings_sign_in").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithTag("settings_rename_save").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithTag("settings_clipboard_master").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithTag("settings_clipboard_device_peer-1").performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun devicesRenderInLightTheme() {
        setScreen(dark = false) {
            DevicesScreen(
                state = devicesState(),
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
            )
        }
        compose.onNodeWithTag("devices_screen").assertIsDisplayed()
        compose.onNodeWithTag("devices_dot_matrix").assertExists()
    }

    @Test
    fun settingsRenderInLightTheme() {
        setSettings(
            settingsState().copy(clipboardBusy = false),
        )
        compose.onNodeWithTag("settings_screen").assertIsDisplayed()
        compose.onNodeWithTag("settings_service_toggle").assertIsEnabled()
        assertTrue(ConnectionState.Running.label.isNotBlank())
        assertFalse(ConnectionState.Stopped.label.isBlank())
    }

    private fun shellApproval() = app.taildots.core.IncomingShellApproval(
        approvalId = "approval-1",
        nodeId = "peer-1",
        name = "laptop",
        kind = "exec",
        cwd = "/home/alice",
        argv = listOf("uname", "-a"),
        expiresAt = 1_700_000_000_000L,
    )

    @Test
    fun terminalHomeShowsDevicesApprovalsAndActions() {
        var opened = ""
        var approved: Pair<String, Boolean>? = null
        var denied = ""
        var closed = ""
        var refreshed = 0
        val state = app.taildots.presentation.terminal.TerminalUiState(
            devices = listOf(device(id = "peer-1", name = "laptop", grants = Grants(send = true, clipboard = false, shell = true))),
            approvals = listOf(shellApproval()),
            sessions = listOf(app.taildots.core.ShellSessionInfo("s-1", "peer-1", "laptop", "exec", "/tmp", listOf("ls"), "attached", true, 80, 24, 0L)),
            loading = false,
        )
        setScreen(scrollable = false) {
            app.taildots.ui.terminal.TerminalScreen(
                state = state,
                onOpenDevice = { opened = it },
                onReconnect = {},
                onDisconnect = {},
                onCloseActive = {},
                onResize = { _, _ -> },
                onInput = {},
                onKey = {},
                onCtrl = {},
                onApproveApproval = { id, trust -> approved = id to trust },
                onDenyApproval = { denied = it },
                onDismissApproval = {},
                onReviewApproval = {},
                onCloseSession = { closed = it },
                onRefresh = { refreshed += 1 },
                onClearError = {},
                onDismissMessage = {},
            )
        }
        compose.onNodeWithTag("terminal_screen").assertExists()
        compose.onNodeWithTag("terminal_open_peer-1").performScrollTo().performClick()
        assertEquals("peer-1", opened)
        compose.onNodeWithTag("terminal_refresh").performScrollTo().performClick()
        assertEquals(1, refreshed)
        compose.onNodeWithTag("shell_approval_row_approve_approval-1").performScrollTo().performClick()
        assertEquals("approval-1" to true, approved)
        compose.onNodeWithTag("shell_approval_row_deny_approval-1").performScrollTo().performClick()
        assertEquals("approval-1", denied)
        compose.onNodeWithTag("terminal_close_s-1").performScrollTo().performClick()
        assertEquals("s-1", closed)
    }

    @Test
    fun terminalHomeShowsEmptyState() {
        setScreen(scrollable = false) {
            app.taildots.ui.terminal.TerminalScreen(
                state = app.taildots.presentation.terminal.TerminalUiState(loading = false),
                onOpenDevice = {},
                onReconnect = {},
                onDisconnect = {},
                onCloseActive = {},
                onResize = { _, _ -> },
                onInput = {},
                onKey = {},
                onCtrl = {},
                onApproveApproval = { _, _ -> },
                onDenyApproval = {},
                onDismissApproval = {},
                onReviewApproval = {},
                onCloseSession = {},
                onRefresh = {},
                onClearError = {},
                onDismissMessage = {},
            )
        }
        compose.onNodeWithTag("terminal_no_devices").assertExists()
    }

    @Test
    fun terminalApprovalDialogActions() {
        var approved: Pair<String, Boolean>? = null
        var denied = ""
        val state = app.taildots.presentation.terminal.TerminalUiState(
            approvals = listOf(shellApproval()),
            dialogApproval = shellApproval(),
            loading = false,
        )
        setScreen(scrollable = false) {
            app.taildots.ui.terminal.TerminalScreen(
                state = state,
                onOpenDevice = {},
                onReconnect = {},
                onDisconnect = {},
                onCloseActive = {},
                onResize = { _, _ -> },
                onInput = {},
                onKey = {},
                onCtrl = {},
                onApproveApproval = { id, trust -> approved = id to trust },
                onDenyApproval = { denied = it },
                onDismissApproval = {},
                onReviewApproval = {},
                onCloseSession = {},
                onRefresh = {},
                onClearError = {},
                onDismissMessage = {},
            )
        }
        compose.onNodeWithTag("shell_approval_detail").assertExists()
        compose.onNodeWithTag("shell_approval_approve").performClick()
        assertEquals("approval-1" to true, approved)
        compose.onNodeWithTag("shell_approval_deny").performClick()
        assertEquals("approval-1", denied)
    }

    @Test
    fun terminalAttachedShowsOutputAndKeys() {
        var input = ""
        var key: app.taildots.presentation.terminal.TerminalKey? = null
        var disconnected = false
        val state = app.taildots.presentation.terminal.TerminalUiState(
            activeLocalId = "local-1",
            activeSessionId = "s-1",
            activeDevice = "laptop",
            activeDeviceId = "peer-1",
            connection = "attached",
            terminalLines = listOf(
                app.taildots.presentation.terminal.TerminalLine("hello", app.taildots.presentation.terminal.TerminalStyle(foreground = 2)),
            ),
            loading = false,
        )
        setScreen(scrollable = false) {
            app.taildots.ui.terminal.TerminalScreen(
                state = state,
                onOpenDevice = {},
                onReconnect = {},
                onDisconnect = { disconnected = true },
                onCloseActive = {},
                onResize = { _, _ -> },
                onInput = { input = it },
                onKey = { key = it },
                onCtrl = {},
                onApproveApproval = { _, _ -> },
                onDenyApproval = {},
                onDismissApproval = {},
                onReviewApproval = {},
                onCloseSession = {},
                onRefresh = {},
                onClearError = {},
                onDismissMessage = {},
            )
        }
        compose.onNodeWithTag("terminal_output").assertExists()
        compose.onNodeWithText("hello").assertExists()
        compose.onNodeWithTag("terminal_connection_state").assertTextContains("ATTACHED")
        compose.onNodeWithTag("terminal_input").performTextInput("ls")
        compose.onNodeWithTag("terminal_key_enter").performClick()
        assertEquals("ls\r", input)
        compose.onNodeWithTag("terminal_key_esc").performClick()
        assertEquals(app.taildots.presentation.terminal.TerminalKey.Escape, key)
        compose.onNodeWithTag("terminal_disconnect").performClick()
        assertTrue(disconnected)
    }

    @Test
    fun settingsBackupSectionOpensSheetAndHandlesBackupForm() {
        var opened = 0
        var keys: Boolean? = null
        var pass = ""
        var confirm = ""
        var sealed = 0
        var mode = ""
        val state = settingsState().copy(
            backupVisible = true,
            backupMode = "backup",
            backupHasSecrets = true,
            backupWifiNote = "Includes the profiles of 2 Wi-Fi networks, by name",
            backupPassphrase = "Correct Horse Battery 42!",
            backupPassphraseConfirm = "Correct Horse Battery 42!",
            backupStrength = "Hard to guess",
            backupBusy = false,
        )
        setSettings(
            state = state,
            onOpenVpnBackup = { opened++ },
            onBackupMode = { mode = it },
            onBackupKeysChange = { keys = it },
            onBackupPassphraseChange = { pass = it },
            onBackupPassphraseConfirmChange = { confirm = it },
            onBackupSealed = { sealed++ },
            onBackupSeal = { byteArrayOf(1, 2, 3) },
        )
        compose.onNodeWithTag("settings_backup_dialog").assertExists()
        compose.onNodeWithTag("settings_backup_wifi_note").assertExists()
        compose.onNodeWithTag("settings_backup_keys").performClick()
        assertEquals(true, keys)
        compose.onNodeWithTag("settings_backup_passphrase").performTextReplacement("New Horse Battery 42!")
        assertEquals("New Horse Battery 42!", pass)
        compose.onNodeWithTag("settings_backup_confirm").performTextReplacement("New Horse Battery 42!")
        assertEquals("New Horse Battery 42!", confirm)
        compose.onNodeWithTag("settings_backup_strength").assertExists()
        compose.onNodeWithTag("settings_backup_close").performClick()
        assertEquals(0, opened)
        assertEquals("", mode)
        assertEquals(0, sealed)
    }

    @Test
    fun settingsBackupRestorePreviewShowsCountsNotesKeepAndRequiredSwitches() {
        var weak: Boolean? = null
        var shared: Boolean? = null
        var keep: Boolean? = null
        var confirmed = 0
        val content = app.taildots.vpn.Backup.BackupContent(
            format = 1,
            routes = listOf(
                app.taildots.vpn.Backup.BackupRoute("a", "A", "wireguard"),
                app.taildots.vpn.Backup.BackupRoute("b", "B", "openvpn"),
            ),
            profiles = listOf(
                app.taildots.vpn.VpnProfile(
                    "default", "Default", defaultRouteId = "a",
                    apps = mapOf("com.x" to "a"),
                    sites = mapOf("example.com" to "a"),
                ),
            ),
            activeProfileId = "default",
            onWifi = mapOf("Secret" to "default"),
            perWifi = true,
            keys = false,
        )
        val preview = app.taildots.vpn.Backup.RestorePreview(
            routeCount = 2, profileCount = 1, appChoices = 1, websites = 1, ownServers = 2, needsConfig = 1,
            weakRoutes = listOf("Open"), sharedSuffixes = listOf("co.uk"), providers = listOf("nord"),
            hasTailscale = true, hasSocks5 = true, wifiNote = "Includes the profiles of 1 Wi-Fi network, by name",
            keepAvailable = true, keepReason = null, keptProfileName = "Before restore", existingUntouched = false,
        )
        val state = settingsState().copy(
            backupVisible = true,
            backupMode = "restore",
            backupOpenedContent = content,
            backupPreview = preview,
            backupKeepCurrent = false,
            backupKeepCurrentAvailable = true,
            backupWeakAccepted = false,
            backupSharedAccepted = false,
        )
        setSettings(
            state = state,
            onBackupKeepCurrentChange = { keep = it },
            onBackupWeakAcceptChange = { weak = it },
            onBackupSharedAcceptChange = { shared = it },
            onConfirmBackupRestore = { confirmed++ },
        )
        compose.onNodeWithTag("settings_backup_restore_preview").assertExists()
        compose.onNodeWithTag("settings_backup_wifi_note").assertExists()
        compose.onNodeWithTag("settings_backup_own_servers").assertExists()
        compose.onNodeWithTag("settings_backup_providers").assertExists()
        compose.onNodeWithTag("settings_backup_tailscale").assertExists()
        compose.onNodeWithTag("settings_backup_socks5").assertExists()
        compose.onNodeWithTag("settings_backup_weak_note").assertExists()
        compose.onNodeWithTag("settings_backup_shared_note").assertExists()
        compose.onNodeWithTag("settings_backup_restore_confirm").assertIsNotEnabled()
        compose.onNodeWithTag("settings_backup_weak_accept").performScrollTo().performClick()
        assertEquals(true, weak)
        compose.onNodeWithTag("settings_backup_shared_accept").performScrollTo().performClick()
        assertEquals(true, shared)
        compose.onNodeWithTag("settings_backup_keep_current").performScrollTo().performClick()
        assertEquals(true, keep)
        compose.onNodeWithTag("settings_backup_keep_name").assertExists()
        compose.onNodeWithTag("settings_backup_done").assertDoesNotExist()
    }

    @Test
    fun settingsBackupRestoreReadyConfirmAndDoneState() {
        var confirmed = 0
        val content = app.taildots.vpn.Backup.BackupContent(
            routes = listOf(app.taildots.vpn.Backup.BackupRoute("a", "A", "wireguard")),
            profiles = listOf(app.taildots.vpn.VpnProfile("default", "Default", defaultRouteId = "a")),
            activeProfileId = "default",
        )
        setSettings(
            state = settingsState().copy(
                backupVisible = true,
                backupMode = "restore",
                backupOpenedContent = content,
                backupPreview = app.taildots.vpn.Backup.RestorePreview(
                    routeCount = 1, profileCount = 1, appChoices = 0, websites = 0, ownServers = 1, needsConfig = 0,
                    weakRoutes = emptyList(), sharedSuffixes = emptyList(), providers = emptyList(),
                    hasTailscale = false, hasSocks5 = false, wifiNote = null,
                    keepAvailable = false, keepReason = "There is no current setup to keep.",
                    keptProfileName = null, existingUntouched = true,
                ),
                backupKeepCurrentAvailable = false,
                backupKeepCurrentReason = "There is no current setup to keep.",
            ),
            onConfirmBackupRestore = { confirmed++ },
        )
        compose.onNodeWithTag("settings_backup_keep_reason").assertExists()
        compose.onNodeWithTag("settings_backup_restore_confirm").assertIsEnabled().performClick()
        assertEquals(1, confirmed)
    }

    @Test
    fun settingsBackupDoneStateShowsResultAndCloses() {
        var closed = 0
        setSettings(
            state = settingsState().copy(
                backupVisible = true,
                backupDone = true,
                backupMode = null,
                backupNotice = "Settings restored.",
            ),
            onCloseVpnBackup = { closed++ },
        )
        compose.onNodeWithTag("settings_backup_done").assertExists()
        compose.onNodeWithText("Done").assertExists()
        compose.onNodeWithTag("settings_backup_done_close").performClick()
        assertEquals(1, closed)
    }

    @Test
    fun settingsBackupRestoreModeShowsPassphraseAndPick() {
        setSettings(
            state = settingsState().copy(backupVisible = true, backupMode = "restore"),
        )
        compose.onNodeWithTag("settings_restore_passphrase").assertExists()
        compose.onNodeWithTag("settings_restore_pick").assertExists()
        compose.onNodeWithTag("settings_backup_choose_backup").assertDoesNotExist()
    }
}
