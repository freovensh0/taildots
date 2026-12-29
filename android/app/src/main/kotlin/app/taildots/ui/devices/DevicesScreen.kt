package app.taildots.ui.devices

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.taildots.R
import app.taildots.core.ConnectionState
import app.taildots.core.Device
import app.taildots.core.IncomingPairRequest
import app.taildots.presentation.devices.DevicesUiState
import app.taildots.ui.Formatting
import app.taildots.ui.components.DotMatrixDisplay
import app.taildots.ui.components.DotMatrixTitle
import app.taildots.ui.components.EmptyState
import app.taildots.ui.components.ErrorBanner
import app.taildots.ui.components.GrantBadges
import app.taildots.ui.components.Hairline
import app.taildots.ui.components.IconPillButton
import app.taildots.ui.components.InfoBanner
import app.taildots.ui.components.LoadingState
import app.taildots.ui.components.PillButton
import app.taildots.ui.components.PillStyle
import app.taildots.ui.components.PillToggle
import app.taildots.ui.components.QuietCard
import app.taildots.ui.components.QuietDialog
import app.taildots.ui.components.QuietTextField
import app.taildots.ui.components.SectionLabel
import app.taildots.ui.components.SmallDot
import app.taildots.ui.theme.LocalTaildotsColors
import app.taildots.ui.theme.TaildotsStyles

@Composable
fun DevicesScreen(
    state: DevicesUiState,
    onRefresh: () -> Unit,
    onPair: (String) -> Unit,
    onRetryPair: () -> Unit,
    onDismissPairError: () -> Unit,
    onOpenDevice: (String) -> Unit,
    onOpenRename: () -> Unit,
    onRenameChange: (String) -> Unit,
    onConfirmRename: () -> Unit,
    onDismissRename: () -> Unit,
    onApproveIncoming: (Boolean, Boolean, Boolean) -> Unit,
    onDenyIncoming: () -> Unit,
    onDismissIncoming: () -> Unit,
    onReviewIncoming: (String) -> Unit,
    onDismissMessage: () -> Unit,
    onClearError: () -> Unit,
    onOpenVpn: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val colors = LocalTaildotsColors.current
    val status = state.status
    val stateLabel = when (status?.connectionState) {
        ConnectionState.Running -> "ONLINE"
        ConnectionState.Connecting -> "CONNECTING"
        ConnectionState.OfflineError -> "OFFLINE"
        ConnectionState.NeedsLogin -> "SIGN IN"
        ConnectionState.Starting -> "STARTING"
        ConnectionState.Stopped -> "STOPPED"
        else -> "STARTING"
    }
    val onlineCount = status?.onlineCount ?: state.devices.count { it.online && it.paired }
    val pairedCount = status?.pairedCount ?: state.devices.count { it.paired && !it.self }
    val statusLines = listOf(stateLabel, "PAIRED $pairedCount / ONLINE $onlineCount")
    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("devices_screen"),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            DotMatrixTitle(
                text = "Devices",
                modifier = Modifier.weight(1f),
            )
            IconPillButton(
                icon = R.drawable.ic_refresh,
                contentDescription = if (state.refreshing) "Refreshing devices" else "Refresh devices",
                onClick = onRefresh,
                enabled = !state.refreshing,
                testTag = "devices_refresh",
            )
        }
        Spacer(Modifier.height(16.dp))
        QuietCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                DotMatrixDisplay(
                    lines = statusLines,
                    contentDescription = "Tailnet status $stateLabel, $pairedCount paired, $onlineCount online",
                    modifier = Modifier
                        .weight(1f)
                        .testTag("devices_dot_matrix"),
                )
                PillButton(
                    text = "VPN",
                    onClick = onOpenVpn,
                    icon = R.drawable.ic_vpn,
                    style = PillStyle.Active,
                    testTag = "devices_vpn",
                )
            }
        }
        Spacer(Modifier.height(16.dp))

        if (state.message != null) {
            InfoBanner(message = state.message, testTag = "devices_message")
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                PillButton(text = "Dismiss", onClick = onDismissMessage)
            }
            Spacer(Modifier.height(8.dp))
        }
        if (state.error != null) {
            ErrorBanner(
                message = state.error,
                onRetry = if (state.loading) null else onClearError,
                retryLabel = "Dismiss",
                testTag = "devices_error",
            )
            Spacer(Modifier.height(8.dp))
        }
        if (state.pairError != null) {
            ErrorBanner(
                message = state.pairError,
                onRetry = onRetryPair,
                testTag = "pair_error",
            )
            Spacer(Modifier.height(4.dp))
            val targetName = state.pairErrorTargetName?.let(Formatting::peerDisplay)
            Text(
                text = if (targetName != null) "Pairing with $targetName failed." else "Pairing failed.",
                style = TaildotsStyles.bodySmall,
                color = colors.muted,
                modifier = Modifier.testTag("pair_error_detail"),
            )
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                horizontalArrangement = Arrangement.End,
            ) {
                PillButton(text = "Dismiss", onClick = onDismissPairError, testTag = "pair_error_dismiss")
            }
            Spacer(Modifier.height(8.dp))
        }
        if (state.pairingTargetId != null) {
            InfoBanner(
                message = "Pairing with ${Formatting.peerDisplay(state.pairingTargetName.orEmpty())}…",
                testTag = "pair_pending_banner",
            )
            Spacer(Modifier.height(8.dp))
        }

        if (state.loading && state.devices.isEmpty()) {
            LoadingState(label = "Loading devices", testTag = "devices_loading")
        } else {
            val selfDevice = state.devices.firstOrNull { it.self }
            if (selfDevice != null || status?.deviceName != null) {
                QuietCard(
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = selfDevice?.name?.ifBlank { null }
                                ?: status?.deviceName.orEmpty(),
                            style = TaildotsStyles.body,
                            color = colors.text,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        PillButton(
                            text = "Rename",
                            onClick = onOpenRename,
                            modifier = Modifier.padding(0.dp),
                            testTag = "device_rename_open",
                        )
                    }
                }
                Spacer(Modifier.height(16.dp))
            }

            if (state.dismissedActiveRequests.isNotEmpty()) {
                Spacer(Modifier.height(16.dp))
                SectionLabel("Pairing requests")
                Spacer(Modifier.height(8.dp))
                state.dismissedActiveRequests.forEach { request ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = Formatting.peerDisplay(request.name),
                                style = TaildotsStyles.body,
                                color = colors.text,
                            )
                            Text(
                                text = "Wants to pair",
                                style = TaildotsStyles.bodySmall,
                                color = colors.muted,
                            )
                        }
                        PillButton(
                            text = "Review",
                            onClick = { onReviewIncoming(request.requestId) },
                            style = PillStyle.Active,
                            testTag = "pair_request_review_${request.requestId}",
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
            }

            Spacer(Modifier.height(8.dp))
            SectionLabel("Paired devices")
            Spacer(Modifier.height(8.dp))
            if (state.pairedDevices.isEmpty()) {
                QuietCard {
                    EmptyState(
                        title = "No paired devices yet",
                        body = "Pair another taildots device that is online on the same tailnet.",
                        testTag = "paired_empty",
                    )
                }
            } else {
                QuietCard(contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
                    state.pairedDevices.forEachIndexed { index, device ->
                        PairedDeviceRow(
                            device = device,
                            onOpen = { onOpenDevice(device.nodeId) },
                        )
                        if (index < state.pairedDevices.lastIndex) {
                            Hairline(modifier = Modifier.padding(horizontal = 16.dp))
                        }
                    }
                }
            }

            Spacer(Modifier.height(20.dp))
            SectionLabel("Online peers")
            Spacer(Modifier.height(8.dp))
            if (state.unpairedPeers.isEmpty()) {
                QuietCard {
                    EmptyState(
                        title = "No online peers found",
                        body = "Make sure the other device is running taildots on the same tailnet, then refresh.",
                        testTag = "peers_empty",
                    )
                }
            } else {
                QuietCard(contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
                    state.unpairedPeers.forEachIndexed { index, device ->
                        val isPairing = state.pairingTargetId == device.nodeId
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Text(
                                text = Formatting.peerDisplay(device.name),
                                style = TaildotsStyles.body,
                                color = colors.text,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            PillButton(
                                text = if (isPairing) "Pairing…" else "Pair",
                                onClick = { onPair(device.nodeId) },
                                enabled = !state.pairPending && !isPairing,
                                style = if (isPairing) PillStyle.Idle else PillStyle.Active,
                                testTag = "pair_${device.nodeId}",
                            )
                        }
                        if (index < state.unpairedPeers.lastIndex) {
                            Hairline(modifier = Modifier.padding(horizontal = 16.dp))
                        }
                    }
                }
            }
        }
    }

    if (state.renameVisible) {
        QuietDialog(
            title = "Rename this device",
            onDismiss = onDismissRename,
            actions = {
                PillButton(text = "Cancel", onClick = onDismissRename)
                PillButton(
                    text = if (state.renaming) "Saving…" else "Save",
                    onClick = onConfirmRename,
                    enabled = !state.renaming,
                    style = PillStyle.Active,
                    testTag = "device_rename_save",
                )
            },
        ) {
            QuietTextField(
                value = state.renameText,
                onValueChange = onRenameChange,
                placeholder = "Device name",
                enabled = !state.renaming,
                error = state.renameError,
                testTag = "device_rename_field",
            )
        }
    }

    val request = state.dialogRequest
    if (request != null) {
        key(request.requestId) {
            IncomingPairDialog(
                request = request,
                busy = state.incomingBusy,
                onApprove = onApproveIncoming,
                onDeny = onDenyIncoming,
                onDismiss = onDismissIncoming,
            )
        }
    }
}

@Composable
private fun PairedDeviceRow(
    device: Device,
    onOpen: () -> Unit,
) {
    val colors = LocalTaildotsColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("device_row_${device.nodeId}")
            .clickable(onClick = onOpen)
            .heightIn(min = 56.dp)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SmallDot(if (device.online) colors.text else colors.muted)
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = Formatting.peerDisplay(device.name),
                style = TaildotsStyles.body,
                color = colors.text,
            )
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = if (device.online) "ONLINE" else "OFFLINE",
                    style = TaildotsStyles.label,
                    color = colors.muted,
                )
                Spacer(Modifier.width(8.dp))
                GrantBadges(grants = device.grants)
            }
        }
        Icon(
            painter = painterResource(R.drawable.ic_chevron),
            contentDescription = "Open ${device.name}",
            tint = colors.muted,
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
private fun IncomingPairDialog(
    request: IncomingPairRequest,
    busy: Boolean,
    onApprove: (Boolean, Boolean, Boolean) -> Unit,
    onDeny: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LocalTaildotsColors.current
    var send by rememberSaveable { mutableStateOf(true) }
    var clipboard by rememberSaveable { mutableStateOf(false) }
    var shell by rememberSaveable { mutableStateOf(false) }
    QuietDialog(
        title = "Pairing request",
        onDismiss = if (busy) ({}) else onDismiss,
        modifier = Modifier.testTag("pairing_dialog"),
        actions = {
            PillButton(
                text = "Deny",
                onClick = onDeny,
                enabled = !busy,
                testTag = "pairing_deny",
            )
            PillButton(
                text = if (busy) "Approving…" else "Approve",
                onClick = { onApprove(send, clipboard, shell) },
                enabled = !busy,
                style = PillStyle.Active,
                testTag = "pairing_approve",
            )
        },
    ) {
        Text(
            text = Formatting.peerDisplay(request.name),
            style = TaildotsStyles.heading,
            color = colors.text,
        )
        Spacer(Modifier.height(16.dp))
        PillToggle(
            label = "Send to me",
            checked = send,
            onCheckedChange = { send = it },
            enabled = !busy,
            modifier = Modifier.fillMaxWidth(),
            testTag = "grant_send_toggle",
        )
        Spacer(Modifier.height(8.dp))
        PillToggle(
            label = "Sync clipboard",
            checked = clipboard,
            onCheckedChange = { clipboard = it },
            enabled = !busy,
            modifier = Modifier.fillMaxWidth(),
            testTag = "grant_clipboard_toggle",
        )
        Spacer(Modifier.height(8.dp))
        PillToggle(
            label = "Shell access",
            checked = shell,
            onCheckedChange = { shell = it },
            enabled = !busy,
            modifier = Modifier.fillMaxWidth(),
            testTag = "grant_shell_toggle",
        )
    }
}
