package app.taildots.ui.devices

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import app.taildots.R
import app.taildots.core.Device
import app.taildots.presentation.devices.DevicesUiState
import app.taildots.ui.Formatting
import app.taildots.ui.components.ErrorBanner
import app.taildots.ui.components.GrantBadges
import app.taildots.ui.components.Hairline
import app.taildots.ui.components.InfoBanner
import app.taildots.ui.components.PillButton
import app.taildots.ui.components.PillStyle
import app.taildots.ui.components.PillToggle
import app.taildots.ui.components.QuietDialog
import app.taildots.ui.components.SectionLabel
import app.taildots.ui.components.StatusDot
import app.taildots.ui.theme.LocalTaildotsColors
import app.taildots.ui.theme.TaildotsStyles

@Composable
fun DeviceDetailContent(
    state: DevicesUiState,
    onBack: () -> Unit,
    onToggleGrant: (app.taildots.presentation.devices.GrantKind, Boolean) -> Unit,
    onRequestUnpair: () -> Unit,
    onDismissUnpair: () -> Unit,
    onConfirmUnpair: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalTaildotsColors.current
    val device = state.detailDevice
    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("device_detail_screen"),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PillButton(
                text = "Back",
                onClick = onBack,
                icon = R.drawable.ic_back,
                testTag = "device_detail_back",
            )
        }
        Spacer(Modifier.height(20.dp))
        if (device == null) {
            Text(text = "Device unavailable", style = TaildotsStyles.title, color = colors.text)
            Spacer(Modifier.height(8.dp))
            Text(
                text = "This device is no longer paired or visible on the tailnet.",
                style = TaildotsStyles.body,
                color = colors.muted,
            )
            return@Column
        }
        SectionLabel("Paired device")
        Spacer(Modifier.height(4.dp))
        Text(
            text = Formatting.peerDisplay(device.name),
            style = TaildotsStyles.title,
            color = colors.text,
        )
        Spacer(Modifier.height(12.dp))
        StatusDot(
            color = if (device.online) colors.text else colors.muted,
            label = if (device.online) "Online" else "Offline",
        )
        Spacer(Modifier.height(12.dp))
        GrantBadges(grants = device.grants)
        Spacer(Modifier.height(8.dp))
        Text(
            text = "Node ${device.nodeId}",
            style = TaildotsStyles.meta,
            color = colors.muted,
        )
        Spacer(Modifier.height(24.dp))
        Hairline()
        Spacer(Modifier.height(24.dp))

        if (state.detailMessage != null) {
            InfoBanner(message = state.detailMessage, testTag = "detail_message")
            Spacer(Modifier.height(12.dp))
        }
        if (state.detailError != null) {
            ErrorBanner(message = state.detailError, testTag = "detail_error")
            Spacer(Modifier.height(12.dp))
        }

        SectionLabel("Grants")
        Spacer(Modifier.height(8.dp))
        Text(
            text = "Choose what this device may do with you. Changes take effect immediately.",
            style = TaildotsStyles.bodySmall,
            color = colors.muted,
        )
        Spacer(Modifier.height(12.dp))
        PillToggle(
            label = "Send to me",
            checked = device.grants.send,
            onCheckedChange = { onToggleGrant(app.taildots.presentation.devices.GrantKind.Send, it) },
            enabled = !state.detailGrantsBusy && !state.detailBusy,
            modifier = Modifier.fillMaxWidth(),
            testTag = "detail_grant_send",
        )
        Spacer(Modifier.height(8.dp))
        PillToggle(
            label = "Sync clipboard",
            checked = device.grants.clipboard,
            onCheckedChange = { onToggleGrant(app.taildots.presentation.devices.GrantKind.Clipboard, it) },
            enabled = !state.detailGrantsBusy && !state.detailBusy,
            modifier = Modifier.fillMaxWidth(),
            testTag = "detail_grant_clipboard",
        )
        Spacer(Modifier.height(8.dp))
        PillToggle(
            label = "Shell access",
            checked = device.grants.shell,
            onCheckedChange = { onToggleGrant(app.taildots.presentation.devices.GrantKind.Shell, it) },
            enabled = !state.detailGrantsBusy && !state.detailBusy,
            modifier = Modifier.fillMaxWidth(),
            testTag = "detail_grant_shell",
        )

        Spacer(Modifier.height(32.dp))
        Hairline()
        Spacer(Modifier.height(24.dp))
        SectionLabel("Danger zone")
        Spacer(Modifier.height(8.dp))
        Text(
            text = "Unpairing removes the shared grants and stops sends in both directions until you pair again.",
            style = TaildotsStyles.bodySmall,
            color = colors.muted,
        )
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PillButton(
                text = if (state.detailBusy) "Unpairing…" else "Unpair device",
                onClick = onRequestUnpair,
                enabled = !state.detailBusy,
                style = PillStyle.Signal,
                testTag = "detail_unpair",
            )
        }
    }

    if (state.showUnpairConfirm && device != null) {
        QuietDialog(
            title = "Unpair ${Formatting.peerDisplay(device.name)}?",
            onDismiss = onDismissUnpair,
            actions = {
                PillButton(
                    text = "Cancel",
                    onClick = onDismissUnpair,
                    enabled = !state.detailBusy,
                    testTag = "unpair_cancel",
                )
                PillButton(
                    text = if (state.detailBusy) "Unpairing…" else "Unpair",
                    onClick = onConfirmUnpair,
                    enabled = !state.detailBusy,
                    style = PillStyle.Signal,
                    testTag = "unpair_confirm",
                )
            },
        ) {
            Text(
                text = "This device will lose its grants. You can pair again later while both devices are online.",
                style = TaildotsStyles.bodySmall,
                color = colors.muted,
            )
        }
    }
}
