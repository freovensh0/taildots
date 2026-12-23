package app.taildots.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import app.taildots.R
import app.taildots.core.ConnectionState
import app.taildots.presentation.settings.SettingsUiState
import app.taildots.ui.Formatting
import app.taildots.ui.components.EmptyState
import app.taildots.ui.components.ErrorBanner
import app.taildots.ui.components.GrantBadges
import app.taildots.ui.components.Hairline
import app.taildots.ui.components.InfoBanner
import app.taildots.ui.components.KeyValueRow
import app.taildots.ui.components.PillButton
import app.taildots.ui.components.PillStyle
import app.taildots.ui.components.PillToggle
import app.taildots.ui.components.QuietTextField
import app.taildots.ui.components.SectionLabel
import app.taildots.ui.components.StatusDot
import app.taildots.ui.theme.LocalTaildotsColors
import app.taildots.ui.theme.TaildotsStyles

@Composable
fun SettingsScreen(
    state: SettingsUiState,
    onServiceToggle: (Boolean) -> Unit,
    onNotificationsToggle: (Boolean) -> Unit,
    onRequestNotifications: () -> Unit,
    onOpenNotificationSettings: () -> Unit,
    onAuthKeyChange: (String) -> Unit,
    onSignIn: () -> Unit,
    onDeviceNameChange: (String) -> Unit,
    onRename: () -> Unit,
    onClipboardMasterToggle: (Boolean) -> Unit,
    onClipboardDeviceToggle: (String, Boolean) -> Unit,
    onOpenDevice: (String) -> Unit,
    onDismissMessage: () -> Unit,
    onClearError: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalTaildotsColors.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("settings_screen"),
    ) {
        SectionLabel("Preferences")
        Spacer(Modifier.height(4.dp))
        Text(text = "Settings", style = TaildotsStyles.title, color = colors.text)
        Spacer(Modifier.height(16.dp))

        if (state.message != null) {
            InfoBanner(message = state.message, testTag = "settings_message")
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                PillButton(text = "Dismiss", onClick = onDismissMessage, testTag = "settings_message_dismiss")
            }
            Spacer(Modifier.height(6.dp))
        }
        if (state.error != null) {
            ErrorBanner(message = state.error, testTag = "settings_error")
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                PillButton(text = "Dismiss", onClick = onClearError, testTag = "settings_error_dismiss")
            }
            Spacer(Modifier.height(6.dp))
        }

        SectionLabel("Connection")
        Spacer(Modifier.height(8.dp))
        PillToggle(
            label = "Background connection",
            checked = state.serviceEnabled,
            onCheckedChange = onServiceToggle,
            modifier = Modifier.fillMaxWidth(),
            testTag = "settings_service_toggle",
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = "When on, taildots keeps the tailnet connection alive and listens for incoming items. When off, the connection only runs while the app is open in the foreground.",
            style = TaildotsStyles.bodySmall,
            color = colors.muted,
        )
        Spacer(Modifier.height(12.dp))
        val status = state.status
        KeyValueRow(
            label = "State",
            value = when (status?.connectionState) {
                ConnectionState.Running -> "Connected"
                ConnectionState.Connecting -> "Connecting"
                ConnectionState.NeedsLogin -> "Sign in required"
                ConnectionState.OfflineError -> "Offline"
                ConnectionState.Starting -> "Starting"
                ConnectionState.Stopped -> "Stopped"
                else -> if (state.loggedIn) "Starting" else "Not configured"
            },
        )
        KeyValueRow(
            label = "Device",
            value = state.deviceName.ifBlank { status?.deviceName?.ifBlank { null } ?: "—" },
        )
        if (status?.error != null) {
            Spacer(Modifier.height(8.dp))
            ErrorBanner(message = status.error, testTag = "settings_status_error")
        }

        Spacer(Modifier.height(24.dp))
        Hairline()
        Spacer(Modifier.height(24.dp))
        SectionLabel("Auth key")
        Spacer(Modifier.height(8.dp))
        Text(
            text = "Paste an auth key to sign this device in or reconnect after a key change.",
            style = TaildotsStyles.bodySmall,
            color = colors.muted,
        )
        Spacer(Modifier.height(8.dp))
        QuietTextField(
            value = state.authKey,
            onValueChange = onAuthKeyChange,
            placeholder = "Paste auth key",
            enabled = !state.signingIn,
            error = state.authKeyError,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            testTag = "settings_auth_key",
        )
        Spacer(Modifier.height(8.dp))
        PillButton(
            text = if (state.signingIn) "Signing in…" else "Sign in with key",
            onClick = onSignIn,
            enabled = !state.signingIn,
            testTag = "settings_sign_in",
        )

        Spacer(Modifier.height(24.dp))
        Hairline()
        Spacer(Modifier.height(24.dp))
        SectionLabel("Device name")
        Spacer(Modifier.height(8.dp))
        QuietTextField(
            value = state.deviceNameInput,
            onValueChange = onDeviceNameChange,
            placeholder = "Device name",
            enabled = !state.renaming,
            error = state.deviceNameError,
            testTag = "settings_device_name",
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = "1–63 letters, digits or hyphens. No leading or trailing hyphen.",
            style = TaildotsStyles.bodySmall,
            color = colors.muted,
        )
        Spacer(Modifier.height(8.dp))
        PillButton(
            text = if (state.renaming) "Saving…" else "Save name",
            onClick = onRename,
            enabled = !state.renaming,
            style = PillStyle.Active,
            testTag = "settings_rename_save",
        )

        Spacer(Modifier.height(24.dp))
        Hairline()
        Spacer(Modifier.height(24.dp))
        SectionLabel("Notifications")
        Spacer(Modifier.height(8.dp))
        if (state.notificationsPermitted) {
            StatusDot(color = colors.text, label = "Permission granted")
        } else {
            StatusDot(color = colors.signal, label = "Permission needed")
            Spacer(Modifier.height(8.dp))
            Text(
                text = "Android needs notification permission before taildots can alert you. Messages and clipboard text are never shown in notifications.",
                style = TaildotsStyles.bodySmall,
                color = colors.muted,
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PillButton(
                    text = "Allow notifications",
                    onClick = onRequestNotifications,
                    style = PillStyle.Active,
                    testTag = "settings_request_notifications",
                )
                PillButton(
                    text = "System settings",
                    onClick = onOpenNotificationSettings,
                    testTag = "settings_notification_system",
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        PillToggle(
            label = "Incoming notifications",
            checked = state.notificationsEnabled,
            onCheckedChange = onNotificationsToggle,
            modifier = Modifier.fillMaxWidth(),
            testTag = "settings_notifications_toggle",
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = "Notifies about new inbox items, pairing requests and clipboard text received in the background. Notifications show only the sender and item kind or file name.",
            style = TaildotsStyles.bodySmall,
            color = colors.muted,
        )

        Spacer(Modifier.height(24.dp))
        Hairline()
        Spacer(Modifier.height(24.dp))
        SectionLabel("Clipboard")
        Spacer(Modifier.height(8.dp))
        PillToggle(
            label = "Clipboard sync",
            checked = state.clipboardStatus?.masterEnabled ?: false,
            onCheckedChange = onClipboardMasterToggle,
            enabled = state.clipboard != null && !state.clipboardBusy,
            modifier = Modifier.fillMaxWidth(),
            testTag = "settings_clipboard_master",
        )
        Spacer(Modifier.height(8.dp))
        InfoBanner(
            message = "Clipboard sync only works while taildots is open and focused in the foreground. It never syncs automatically in the background.",
            testTag = "settings_clipboard_note",
        )
        Spacer(Modifier.height(12.dp))
        if (state.clipboardLoading && state.clipboard == null) {
            Text(
                text = "Loading clipboard status…",
                style = TaildotsStyles.bodySmall,
                color = colors.muted,
                modifier = Modifier.testTag("settings_clipboard_loading"),
            )
        } else if (state.clipboard == null) {
            Text(
                text = "Clipboard status is unavailable while the core is not running.",
                style = TaildotsStyles.bodySmall,
                color = colors.muted,
                modifier = Modifier.testTag("settings_clipboard_unavailable"),
            )
        } else {
            val clipboardStatus = state.clipboardStatus
            KeyValueRow(
                label = "Tool",
                value = clipboardStatus?.tool?.takeIf { it.isNotBlank() } ?: "—",
            )
            KeyValueRow(
                label = "Last sync",
                value = Formatting.unixTimestamp(clipboardStatus?.lastSyncUnix ?: 0L),
            )
            val lastError = clipboardStatus?.lastError?.takeIf { it.isNotBlank() }
            if (lastError != null) {
                Spacer(Modifier.height(8.dp))
                ErrorBanner(
                    message = lastError,
                    testTag = "settings_clipboard_error",
                )
            }
            val toolError = clipboardStatus?.toolError?.takeIf { it.isNotBlank() }
            if (toolError != null) {
                Spacer(Modifier.height(8.dp))
                ErrorBanner(
                    message = toolError,
                    testTag = "settings_clipboard_tool_error",
                )
            }
            Spacer(Modifier.height(12.dp))
            SectionLabel("Per-device clipboard")
            Spacer(Modifier.height(8.dp))
            if (state.clipboardDevices.isEmpty()) {
                Text(
                    text = "No devices with clipboard grants yet.",
                    style = TaildotsStyles.bodySmall,
                    color = colors.muted,
                    modifier = Modifier.testTag("settings_clipboard_devices_empty"),
                )
            } else {
                state.clipboardDevices.forEach { device ->
                    PillToggle(
                        label = if (device.grant) device.name.ifBlank { device.nodeId } else "${device.name.ifBlank { device.nodeId }} (no grant)",
                        checked = device.enabled,
                        onCheckedChange = { onClipboardDeviceToggle(device.nodeId, it) },
                        enabled = device.grant && device.paired && !state.clipboardBusy,
                        modifier = Modifier.fillMaxWidth(),
                        testTag = "settings_clipboard_device_${device.nodeId}",
                    )
                    Spacer(Modifier.height(8.dp))
                }
            }
        }

        Spacer(Modifier.height(24.dp))
        Hairline()
        Spacer(Modifier.height(24.dp))
        SectionLabel("Paired devices")
        Spacer(Modifier.height(8.dp))
        if (state.pairedDevices.isEmpty()) {
            EmptyState(
                title = "No paired devices",
                body = "Pair a device from the Devices tab to manage its grants here.",
                testTag = "settings_devices_empty",
            )
        } else {
            state.pairedDevices.forEach { device ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_devices),
                        contentDescription = null,
                        tint = colors.text,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = Formatting.peerDisplay(device.name),
                            style = TaildotsStyles.body,
                            color = colors.text,
                        )
                        Spacer(Modifier.height(4.dp))
                        GrantBadges(grants = device.grants)
                    }
                    PillButton(
                        text = "Manage",
                        onClick = { onOpenDevice(device.nodeId) },
                        testTag = "settings_device_manage_${device.nodeId}",
                    )
                }
            }
        }

        Spacer(Modifier.height(24.dp))
        Hairline()
        Spacer(Modifier.height(24.dp))
        SectionLabel("About")
        Spacer(Modifier.height(8.dp))
        KeyValueRow(label = "App version", value = state.appVersion.ifBlank { "1.0.0" })
        KeyValueRow(
            label = "Core version",
            value = status?.version?.takeIf { it.isNotBlank() } ?: "—",
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = "taildots connects your own devices directly over a tailnet. No analytics, crash reporting, telemetry or update checks.",
            style = TaildotsStyles.bodySmall,
            color = colors.muted,
        )
        Spacer(Modifier.height(28.dp))
    }
}
