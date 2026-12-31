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
import app.taildots.ui.components.DotMatrixTitle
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
import app.taildots.ui.components.QuietDialog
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
    onOpenStats: () -> Unit = {},
) {
    val colors = LocalTaildotsColors.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("settings_screen"),
    ) {
        DotMatrixTitle(text = "Settings")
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
            message = "Foreground only.",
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
        SectionLabel("Statistics")
        Spacer(Modifier.height(8.dp))
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(text = if (state.statsRecording) "On" else "Off", style = TaildotsStyles.body, color = colors.text, modifier = Modifier.testTag("settings_stats_state"))
                Text(text = formatStatsSize(state.statsSizeBytes), style = TaildotsStyles.bodySmall, color = colors.muted, modifier = Modifier.testTag("settings_stats_size"))
            }
            PillButton(text = "Statistics", onClick = onOpenStats, testTag = "settings_stats_open")
        }

        Spacer(Modifier.height(24.dp))
        Hairline()
        Spacer(Modifier.height(24.dp))
        SectionLabel("VPN backup and restore")
        Spacer(Modifier.height(8.dp))
        Text(
            text = "Back up the VPN setup to a passphrase-encrypted .taildots file, or restore one.",
            style = TaildotsStyles.bodySmall,
            color = colors.muted,
        )
        Spacer(Modifier.height(8.dp))
        PillButton(
            text = "Back up or restore",
            onClick = onOpenVpnBackup,
            testTag = "settings_vpn_backup",
        )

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
        Spacer(Modifier.height(28.dp))
    }
    if (state.backupVisible) {
        VpnBackupDialog(
            state = state,
            onDismiss = onCloseVpnBackup,
            onMode = onBackupMode,
            onKeysChange = onBackupKeysChange,
            onPassphraseChange = onBackupPassphraseChange,
            onPassphraseConfirmChange = onBackupPassphraseConfirmChange,
            onKeepCurrentChange = onBackupKeepCurrentChange,
            onWeakAcceptChange = onBackupWeakAcceptChange,
            onSharedAcceptChange = onBackupSharedAcceptChange,
            onSeal = onBackupSeal,
            onSealed = onBackupSealed,
            onSealFailed = onBackupSealFailed,
            onFile = onBackupFile,
            onConfirmRestore = onConfirmBackupRestore,
        )
    }
}

@Composable
private fun VpnBackupDialog(
    state: SettingsUiState,
    onDismiss: () -> Unit,
    onMode: (String) -> Unit,
    onKeysChange: (Boolean) -> Unit,
    onPassphraseChange: (String) -> Unit,
    onPassphraseConfirmChange: (String) -> Unit,
    onKeepCurrentChange: (Boolean) -> Unit,
    onWeakAcceptChange: (Boolean) -> Unit,
    onSharedAcceptChange: (Boolean) -> Unit,
    onSeal: () -> ByteArray?,
    onSealed: () -> Unit,
    onSealFailed: (String) -> Unit,
    onFile: (ByteArray) -> Unit,
    onConfirmRestore: () -> Unit,
) {
    val colors = LocalTaildotsColors.current
    val context = androidx.compose.ui.platform.LocalContext.current
    val secureActivity = context as? android.app.Activity
    androidx.compose.runtime.DisposableEffect(Unit) {
        secureActivity?.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { secureActivity?.window?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE) }
    }
    val createLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri ->
        if (uri == null) {
            onSealed()
            return@rememberLauncherForActivityResult
        }
        val bytes = onSeal()
        if (bytes == null) {
            onSealFailed("The backup wasn't created.")
            return@rememberLauncherForActivityResult
        }
        val existingSize = runCatching {
            context.contentResolver.openInputStream(uri)?.use { it.readNBytes(1).size } ?: 0
        }.getOrDefault(0)
        if (existingSize > 0) {
            onSealFailed("That file isn't empty. Choose a new file or an empty one.")
            return@rememberLauncherForActivityResult
        }
        val ok = runCatching {
            context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(bytes) }
        }.isSuccess
        if (ok) onSealed() else onSealFailed("Couldn't write the backup file.")
    }
    val openLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val bytes = runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                input.readNBytes(SimulatedBackupUpload.MAX_BYTES + 1)
            }
        }.getOrNull()
        if (bytes == null) {
            onSealFailed("Couldn't read that file.")
        } else {
            onFile(bytes)
        }
    }
    QuietDialog(
        title = "VPN backup and restore",
        onDismiss = onDismiss,
        modifier = Modifier.testTag("settings_backup_dialog"),
        actions = {
            PillButton(text = "Close", onClick = onDismiss, testTag = "settings_backup_close")
        },
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            if (state.backupNotice != null) {
                InfoBanner(message = state.backupNotice, testTag = "settings_backup_notice")
                Spacer(Modifier.height(8.dp))
            }
            if (state.backupError != null) {
                ErrorBanner(message = state.backupError, testTag = "settings_backup_error")
                Spacer(Modifier.height(8.dp))
            }
            val content = state.backupOpenedContent
            when {
                content != null -> {
                    val preview = state.backupPreview
                    Text(
                        text = "Routes ${content.routes.size} · profiles ${content.profiles.size} · app choices ${content.profiles.sumOf { it.apps.size }} · websites ${content.profiles.sumOf { it.sites.size }}",
                        style = TaildotsStyles.body,
                        color = colors.text,
                        modifier = Modifier.testTag("settings_backup_restore_preview"),
                    )
                    if (preview != null) {
                        if (preview.wifiNote != null) {
                            Text(text = preview.wifiNote, style = TaildotsStyles.bodySmall, color = colors.muted, modifier = Modifier.testTag("settings_backup_wifi_note"))
                        }
                        Text(
                            text = "Own servers: ${preview.ownServers}" + (if (preview.needsConfig > 0) " · ${preview.needsConfig} need config again" else ""),
                            style = TaildotsStyles.bodySmall,
                            color = colors.muted,
                            modifier = Modifier.testTag("settings_backup_own_servers"),
                        )
                        if (preview.providers.isNotEmpty()) {
                            Text(
                                text = "Provider routes need sign-in for: " + preview.providers.joinToString(", ") { app.taildots.vpn.provider.Providers.get(it)?.name ?: it },
                                style = TaildotsStyles.bodySmall,
                                color = colors.muted,
                                modifier = Modifier.testTag("settings_backup_providers"),
                            )
                        }
                        if (preview.hasTailscale) {
                            Text(text = "Tailscale routes need sign-in on this phone.", style = TaildotsStyles.bodySmall, color = colors.muted, modifier = Modifier.testTag("settings_backup_tailscale"))
                        }
                        if (preview.hasSocks5) {
                            Text(text = "Phone proxy routes start unconfirmed with UDP off. Confirm the listener again after restore.", style = TaildotsStyles.bodySmall, color = colors.muted, modifier = Modifier.testTag("settings_backup_socks5"))
                        }
                        if (preview.weakRoutes.isNotEmpty()) {
                            Text(
                                text = "Weak security on: " + preview.weakRoutes.joinToString(", ") + ". Someone between the phone and the server may read or change traffic.",
                                style = TaildotsStyles.bodySmall,
                                color = colors.text,
                                modifier = Modifier.testTag("settings_backup_weak_note"),
                            )
                            PillToggle(
                                label = "Accept weak security to restore",
                                checked = state.backupWeakAccepted,
                                onCheckedChange = onWeakAcceptChange,
                                modifier = Modifier.fillMaxWidth(),
                                testTag = "settings_backup_weak_accept",
                            )
                        }
                        if (preview.sharedSuffixes.isNotEmpty()) {
                            Text(
                                text = "Shared website endings: " + preview.sharedSuffixes.joinToString(", ") + ". One rule covers many unrelated websites.",
                                style = TaildotsStyles.bodySmall,
                                color = colors.text,
                                modifier = Modifier.testTag("settings_backup_shared_note"),
                            )
                            PillToggle(
                                label = "Accept website rules for shared endings",
                                checked = state.backupSharedAccepted,
                                onCheckedChange = onSharedAcceptChange,
                                modifier = Modifier.fillMaxWidth(),
                                testTag = "settings_backup_shared_accept",
                            )
                        }
                        if (state.backupKeepCurrentAvailable) {
                            Spacer(Modifier.height(8.dp))
                            PillToggle(
                                label = "Keep my current setup",
                                checked = state.backupKeepCurrent,
                                onCheckedChange = onKeepCurrentChange,
                                modifier = Modifier.fillMaxWidth(),
                                testTag = "settings_backup_keep_current",
                            )
                            if (preview.keptProfileName != null) {
                                Text(text = "Kept as: ${preview.keptProfileName}", style = TaildotsStyles.bodySmall, color = colors.muted, modifier = Modifier.testTag("settings_backup_keep_name"))
                            }
                        } else if (preview.keepReason != null) {
                            Text(text = preview.keepReason, style = TaildotsStyles.bodySmall, color = colors.muted, modifier = Modifier.testTag("settings_backup_keep_reason"))
                        }
                    }
                    Text(
                        text = "Restoring replaces the VPN setup on this phone. Provider sign-ins stay as they are.",
                        style = TaildotsStyles.bodySmall,
                        color = colors.muted,
                    )
                    Spacer(Modifier.height(10.dp))
                    val needsWeak = preview != null && preview.weakRoutes.isNotEmpty() && !state.backupWeakAccepted
                    val needsShared = preview != null && preview.sharedSuffixes.isNotEmpty() && !state.backupSharedAccepted
                    PillButton(
                        text = "Restore",
                        onClick = onConfirmRestore,
                        enabled = !state.backupBusy && !needsWeak && !needsShared,
                        style = PillStyle.Active,
                        modifier = Modifier.fillMaxWidth(),
                        testTag = "settings_backup_restore_confirm",
                    )
                }
                state.backupMode == "backup" -> {
                    Text(
                        text = "The file carries routes, profiles, app and website assignments, DNS filter, local names, Via chains and network rules. Provider sign-ins and cached catalogs are not included.",
                        style = TaildotsStyles.bodySmall,
                        color = colors.muted,
                    )
                    (state.backupWifiNote ?: state.backupPreview?.wifiNote)?.let { note ->
                        Text(text = note, style = TaildotsStyles.bodySmall, color = colors.muted, modifier = Modifier.testTag("settings_backup_wifi_note"))
                    }
                    Spacer(Modifier.height(8.dp))
                    PillToggle(
                        label = "Include server keys and passwords",
                        checked = state.backupKeys,
                        onCheckedChange = onKeysChange,
                        enabled = state.backupHasSecrets,
                        modifier = Modifier.fillMaxWidth(),
                        testTag = "settings_backup_keys",
                    )
                    if (!state.backupHasSecrets) {
                        Text(
                            text = "This setup has no own server keys or subscriptions to include.",
                            style = TaildotsStyles.bodySmall,
                            color = colors.muted,
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    QuietTextField(
                        value = state.backupPassphrase,
                        onValueChange = onPassphraseChange,
                        placeholder = "Passphrase",
                        visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                        testTag = "settings_backup_passphrase",
                    )
                    if (state.backupStrength.isNotEmpty()) {
                        Spacer(Modifier.height(4.dp))
                        Text(text = state.backupStrength, style = TaildotsStyles.bodySmall, color = colors.muted, modifier = Modifier.testTag("settings_backup_strength"))
                    }
                    Spacer(Modifier.height(8.dp))
                    QuietTextField(
                        value = state.backupPassphraseConfirm,
                        onValueChange = onPassphraseConfirmChange,
                        placeholder = "Repeat passphrase",
                        visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                        testTag = "settings_backup_confirm",
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "The passphrase can't be recovered. If you lose it, the backup can't be opened.",
                        style = TaildotsStyles.bodySmall,
                        color = colors.muted,
                    )
                    Spacer(Modifier.height(10.dp))
                    PillButton(
                        text = "Save backup",
                        onClick = {
                            val name = "taildots-backup-" + java.text.SimpleDateFormat("yyyy-MM-dd-HHmm", java.util.Locale.US).format(java.util.Date()) + ".taildots"
                            createLauncher.launch(name)
                        },
                        enabled = !state.backupBusy,
                        style = PillStyle.Active,
                        modifier = Modifier.fillMaxWidth(),
                        testTag = "settings_backup_save",
                    )
                }
                state.backupMode == "restore" -> {
                    Text(
                        text = "Choose a .taildots backup file, then enter its passphrase.",
                        style = TaildotsStyles.bodySmall,
                        color = colors.muted,
                    )
                    Spacer(Modifier.height(8.dp))
                    QuietTextField(
                        value = state.backupPassphrase,
                        onValueChange = onPassphraseChange,
                        placeholder = "Passphrase",
                        visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                        testTag = "settings_restore_passphrase",
                    )
                    Spacer(Modifier.height(8.dp))
                    PillButton(
                        text = "Choose backup file",
                        onClick = { openLauncher.launch(arrayOf("*/*")) },
                        enabled = !state.backupBusy,
                        modifier = Modifier.fillMaxWidth(),
                        testTag = "settings_restore_pick",
                    )
                }
                state.backupDone && state.backupNotice != null -> {
                    Text(text = "Done", style = TaildotsStyles.body, color = colors.text, modifier = Modifier.testTag("settings_backup_done"))
                    PillButton(
                        text = "Close",
                        onClick = onDismiss,
                        modifier = Modifier.fillMaxWidth(),
                        testTag = "settings_backup_done_close",
                    )
                }
                else -> {
                    PillButton(
                        text = "Back up",
                        onClick = { onMode("backup") },
                        modifier = Modifier.fillMaxWidth(),
                        testTag = "settings_backup_choose_backup",
                    )
                    Spacer(Modifier.height(8.dp))
                    PillButton(
                        text = "Restore VPN settings",
                        onClick = { onMode("restore") },
                        modifier = Modifier.fillMaxWidth(),
                        testTag = "settings_backup_choose_restore",
                    )
                }
            }
        }
    }
}

private fun formatStatsSize(bytes: Long): String = when {
    bytes >= 1024 * 1024 -> String.format(java.util.Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
    bytes >= 1024 -> String.format(java.util.Locale.US, "%.1f KB", bytes / 1024.0)
    else -> "$bytes B"
}

private object SimulatedBackupUpload {
    const val MAX_BYTES = app.taildots.vpn.Backup.MAX
}
