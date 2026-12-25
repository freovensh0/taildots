package app.taildots.ui.vpn

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import app.taildots.R
import app.taildots.presentation.vpn.VpnProfileRow
import app.taildots.presentation.vpn.VpnUiState
import app.taildots.ui.components.DotMatrixDisplay
import app.taildots.ui.components.EmptyState
import app.taildots.ui.components.ErrorBanner
import app.taildots.ui.components.Hairline
import app.taildots.ui.components.InfoBanner
import app.taildots.ui.components.KeyValueRow
import app.taildots.ui.components.LoadingState
import app.taildots.ui.components.PillButton
import app.taildots.ui.components.PillStyle
import app.taildots.ui.components.QuietDialog
import app.taildots.ui.components.QuietTextField
import app.taildots.ui.components.SectionLabel
import app.taildots.ui.theme.LocalTaildotsColors
import app.taildots.ui.theme.TaildotsStyles
import app.taildots.vpn.PAUSE_MINUTES_15
import app.taildots.vpn.PAUSE_MINUTES_5
import app.taildots.vpn.PAUSE_MINUTES_60
import app.taildots.vpn.VpnPhase
import java.text.DateFormat
import java.util.Date
import java.util.Locale

@Composable
fun VpnScreen(
    state: VpnUiState,
    onBack: () -> Unit,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
    onOpenPausePicker: () -> Unit,
    onDismissPausePicker: () -> Unit,
    onPause: (Int) -> Unit,
    onResume: () -> Unit,
    onTryAgain: () -> Unit,
    onRetrySave: () -> Unit,
    onOpenReset: () -> Unit,
    onDismissReset: () -> Unit,
    onConfirmReset: () -> Unit,
    onOpenSaveProfile: () -> Unit,
    onDismissSaveProfile: () -> Unit,
    onCreateNameChange: (String) -> Unit,
    onConfirmSaveProfile: () -> Unit,
    onOpenRename: (String) -> Unit,
    onDismissRename: () -> Unit,
    onRenameNameChange: (String) -> Unit,
    onConfirmRename: () -> Unit,
    onSelectProfile: (String) -> Unit,
    onDeleteProfile: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalTaildotsColors.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("vpn_screen"),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            PillButton(
                text = "Back",
                onClick = onBack,
                icon = R.drawable.ic_back,
                testTag = "vpn_back",
            )
            Text(text = "VPN", style = TaildotsStyles.title, color = colors.text)
        }
        Spacer(Modifier.height(20.dp))

        if (state.loading) {
            LoadingState(label = "Loading VPN settings", testTag = "vpn_loading")
            return@Column
        }

        val statusLabel = statusLabel(state.phase)
        val statusLine = statusLine(state)
        SectionLabel("Status")
        Spacer(Modifier.height(8.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.panel, RoundedCornerShape(8.dp))
                .border(1.dp, colors.line, RoundedCornerShape(8.dp))
                .padding(horizontal = 16.dp, vertical = 14.dp),
        ) {
            Column {
                DotMatrixDisplay(
                    lines = listOf(statusLabel),
                    contentDescription = "VPN status $statusLabel",
                    modifier = Modifier.testTag("vpn_status_dot_matrix"),
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    text = statusLine,
                    style = TaildotsStyles.bodySmall,
                    color = colors.text,
                    modifier = Modifier.testTag("vpn_status_text"),
                )
            }
        }
        if (state.alwaysOn || state.lockdown) {
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (state.alwaysOn) FlagBadge("ALWAYS-ON", "vpn_always_on")
                if (state.lockdown) FlagBadge("LOCKDOWN", "vpn_lockdown")
            }
        }
        Spacer(Modifier.height(16.dp))

        if (state.unreadable) {
            ErrorBanner(
                message = state.unreadableMessage.orEmpty(),
                testTag = "vpn_unreadable",
            )
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PillButton(
                    text = "Try again",
                    onClick = onTryAgain,
                    testTag = "vpn_try_again",
                )
                PillButton(
                    text = "Reset VPN settings",
                    onClick = onOpenReset,
                    style = PillStyle.Signal,
                    testTag = "vpn_reset",
                )
            }
            Spacer(Modifier.height(16.dp))
        }

        val bannerError = state.bannerError
        if (bannerError != null) {
            ErrorBanner(
                message = bannerError,
                testTag = "vpn_error",
            )
            Spacer(Modifier.height(12.dp))
        }
        if (state.saveError != null) {
            ErrorBanner(
                message = state.saveError,
                onRetry = onRetrySave,
                retryLabel = "Try again",
                testTag = "vpn_save_error",
            )
            Spacer(Modifier.height(12.dp))
        }
        if (state.profileNotice != null) {
            InfoBanner(message = state.profileNotice, testTag = "vpn_profile_notice")
            Spacer(Modifier.height(12.dp))
        }
        if (state.applying) {
            InfoBanner(message = "Applying VPN changes…", testTag = "vpn_applying")
            Spacer(Modifier.height(12.dp))
        }

        ConnectionControls(
            state = state,
            onConnect = onConnect,
            onDisconnect = onDisconnect,
            onOpenPausePicker = onOpenPausePicker,
            onResume = onResume,
        )

        Spacer(Modifier.height(24.dp))
        Hairline()
        Spacer(Modifier.height(20.dp))

        ProfilesSection(
            state = state,
            onOpenSaveProfile = onOpenSaveProfile,
            onSelectProfile = onSelectProfile,
            onOpenRename = onOpenRename,
            onDeleteProfile = onDeleteProfile,
        )

        Spacer(Modifier.height(24.dp))
        Hairline()
        Spacer(Modifier.height(20.dp))

        RoutesSection(state)
    }

    if (state.pausePickerVisible) {
        PausePickerDialog(
            onDismiss = onDismissPausePicker,
            onPause = onPause,
        )
    }

    if (state.createDialogVisible) {
        QuietDialog(
            title = "Save as profile",
            onDismiss = onDismissSaveProfile,
            modifier = Modifier.testTag("vpn_profile_create_dialog"),
            actions = {
                PillButton(
                    text = "Cancel",
                    onClick = onDismissSaveProfile,
                    testTag = "vpn_profile_create_cancel",
                )
                PillButton(
                    text = "Save",
                    onClick = onConfirmSaveProfile,
                    style = PillStyle.Active,
                    testTag = "vpn_profile_create_save",
                )
            },
        ) {
            QuietTextField(
                value = state.createName,
                onValueChange = onCreateNameChange,
                placeholder = "Profile name",
                error = state.createError,
                testTag = "vpn_profile_create_field",
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = "1-24 characters. Profile names are unique.",
                style = TaildotsStyles.bodySmall,
                color = LocalTaildotsColors.current.muted,
            )
        }
    }

    if (state.renameDialogId != null) {
        QuietDialog(
            title = "Rename profile",
            onDismiss = onDismissRename,
            modifier = Modifier.testTag("vpn_profile_rename_dialog"),
            actions = {
                PillButton(
                    text = "Cancel",
                    onClick = onDismissRename,
                    testTag = "vpn_profile_rename_cancel",
                )
                PillButton(
                    text = "Save",
                    onClick = onConfirmRename,
                    style = PillStyle.Active,
                    testTag = "vpn_profile_rename_save",
                )
            },
        ) {
            QuietTextField(
                value = state.renameName,
                onValueChange = onRenameNameChange,
                placeholder = "Profile name",
                error = state.renameError,
                testTag = "vpn_profile_rename_field",
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = "1-24 characters. Profile names are unique.",
                style = TaildotsStyles.bodySmall,
                color = LocalTaildotsColors.current.muted,
            )
        }
    }

    if (state.resetConfirmVisible) {
        QuietDialog(
            title = "Reset VPN settings",
            onDismiss = onDismissReset,
            modifier = Modifier.testTag("vpn_reset_dialog"),
            actions = {
                PillButton(
                    text = "Cancel",
                    onClick = onDismissReset,
                    testTag = "vpn_reset_cancel",
                )
                PillButton(
                    text = "Reset",
                    onClick = onConfirmReset,
                    style = PillStyle.Signal,
                    testTag = "vpn_reset_confirm",
                )
            },
        ) {
            Text(
                text = "This deletes all VPN profiles and settings, then starts again with a fresh Default profile. This cannot be undone.",
                style = TaildotsStyles.bodySmall,
                color = LocalTaildotsColors.current.muted,
            )
        }
    }
}

@Composable
private fun ConnectionControls(
    state: VpnUiState,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
    onOpenPausePicker: () -> Unit,
    onResume: () -> Unit,
) {
    val colors = LocalTaildotsColors.current
    when (state.phase) {
        VpnPhase.Off, VpnPhase.Error -> {
            PillButton(
                text = "Connect",
                onClick = onConnect,
                style = PillStyle.Active,
                testTag = "vpn_connect",
            )
        }
        VpnPhase.Connecting -> {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PillButton(
                    text = "Disconnect",
                    onClick = onDisconnect,
                    style = PillStyle.Idle,
                    testTag = "vpn_disconnect",
                )
            }
        }
        VpnPhase.On, VpnPhase.Blocked -> {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PillButton(
                    text = "Pause",
                    onClick = onOpenPausePicker,
                    testTag = "vpn_pause",
                )
                PillButton(
                    text = "Disconnect",
                    onClick = onDisconnect,
                    style = PillStyle.Active,
                    testTag = "vpn_disconnect",
                )
            }
        }
        VpnPhase.Paused -> {
            val deadline = state.pauseUntil
            val deadlineText = deadline?.let {
                DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(it))
            } ?: "—"
            val about = if (state.pauseApprox) "about " else ""
            Text(
                text = "Paused until $about$deadlineText",
                style = TaildotsStyles.body,
                color = colors.text,
                modifier = Modifier.testTag("vpn_pause_deadline"),
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "${formatRemaining(state.pauseRemainingMs ?: 0L)} left",
                style = TaildotsStyles.bodySmall,
                color = colors.muted,
                modifier = Modifier.testTag("vpn_pause_remaining"),
            )
            if (state.pauseApprox) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "Android may wake the VPN slightly after this time.",
                    style = TaildotsStyles.bodySmall,
                    color = colors.muted,
                    modifier = Modifier.testTag("vpn_pause_approx"),
                )
            }
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PillButton(
                    text = "Resume",
                    onClick = onResume,
                    style = PillStyle.Active,
                    testTag = "vpn_resume",
                )
                PillButton(
                    text = "Disconnect",
                    onClick = onDisconnect,
                    style = PillStyle.Idle,
                    testTag = "vpn_disconnect",
                )
            }
        }
    }
    if (state.lockdown && state.phase == VpnPhase.Paused) {
        Spacer(Modifier.height(8.dp))
        Text(
            text = "Block connections without VPN is on. Apps may stay offline while paused.",
            style = TaildotsStyles.bodySmall,
            color = colors.muted,
            modifier = Modifier.testTag("vpn_lockdown_pause_note"),
        )
    }
}

@Composable
private fun ProfilesSection(
    state: VpnUiState,
    onOpenSaveProfile: () -> Unit,
    onSelectProfile: (String) -> Unit,
    onOpenRename: (String) -> Unit,
    onDeleteProfile: (String) -> Unit,
) {
    val colors = LocalTaildotsColors.current
    SectionLabel("Profiles")
    Spacer(Modifier.height(8.dp))
    Text(
        text = "Active profile: ${state.activeProfileName}",
        style = TaildotsStyles.body,
        color = colors.text,
        modifier = Modifier.testTag("vpn_active_profile"),
    )
    Spacer(Modifier.height(8.dp))
    if (state.profiles.isEmpty()) {
        EmptyState(
            title = "No profiles yet",
            body = "Save a profile to keep this VPN setup.",
            testTag = "vpn_profiles_empty",
        )
    } else {
        state.profiles.forEach { profile ->
            ProfileRow(
                profile = profile,
                canDelete = state.profiles.size > 1,
                onSelect = { onSelectProfile(profile.id) },
                onRename = { onOpenRename(profile.id) },
                onDelete = { onDeleteProfile(profile.id) },
            )
            Hairline()
        }
    }
    Spacer(Modifier.height(12.dp))
    PillButton(
        text = "Save as profile",
        onClick = onOpenSaveProfile,
        testTag = "vpn_save_profile",
    )
}

@Composable
private fun ProfileRow(
    profile: VpnProfileRow,
    canDelete: Boolean,
    onSelect: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
) {
    val colors = LocalTaildotsColors.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("vpn_profile_${profile.id}")
            .padding(vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(text = profile.name, style = TaildotsStyles.body, color = colors.text)
            if (profile.active) {
                Text(
                    text = "ACTIVE",
                    style = TaildotsStyles.label,
                    color = colors.muted,
                    modifier = Modifier
                        .padding(start = 10.dp)
                        .testTag("vpn_profile_active_${profile.id}"),
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            PillButton(
                text = "Select",
                onClick = onSelect,
                enabled = !profile.active,
                testTag = "vpn_profile_select_${profile.id}",
            )
            PillButton(
                text = "Rename",
                onClick = onRename,
                testTag = "vpn_profile_rename_${profile.id}",
            )
            PillButton(
                text = "Delete",
                onClick = onDelete,
                enabled = canDelete,
                style = PillStyle.Signal,
                testTag = "vpn_profile_delete_${profile.id}",
            )
        }
    }
}

@Composable
private fun RoutesSection(state: VpnUiState) {
    val colors = LocalTaildotsColors.current
    SectionLabel("Routes")
    Spacer(Modifier.height(8.dp))
    Box(modifier = Modifier.testTag("vpn_default_route")) {
        KeyValueRow(label = "Default route", value = state.defaultRouteLabel)
    }
    Spacer(Modifier.height(4.dp))
    Text(
        text = "Configured routes: ${state.routeCount}",
        style = TaildotsStyles.bodySmall,
        color = colors.muted,
        modifier = Modifier.testTag("vpn_routes_summary"),
    )
    Spacer(Modifier.height(8.dp))
    if (state.routes.isEmpty()) {
        EmptyState(
            title = "No routes configured",
            body = "Added routes will appear here when a route setup is available.",
            testTag = "vpn_routes_empty",
        )
    } else {
        state.routes.forEach { route ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = route.name,
                    style = TaildotsStyles.body,
                    color = colors.text,
                    modifier = Modifier.weight(1f),
                )
                if (route.kind.isNotBlank()) {
                    Text(text = route.kind.uppercase(Locale.US), style = TaildotsStyles.label, color = colors.muted)
                }
            }
            Hairline()
        }
    }
}

@Composable
private fun PausePickerDialog(
    onDismiss: () -> Unit,
    onPause: (Int) -> Unit,
) {
    QuietDialog(
        title = "Pause VPN",
        onDismiss = onDismiss,
        modifier = Modifier.testTag("vpn_pause_picker"),
        actions = {
            PillButton(text = "Cancel", onClick = onDismiss, testTag = "vpn_pause_cancel")
        },
    ) {
        Text(
            text = "Pause stops the VPN until the timer ends or you resume manually.",
            style = TaildotsStyles.bodySmall,
            color = LocalTaildotsColors.current.muted,
        )
        Spacer(Modifier.height(16.dp))
        PillButton(
            text = "5 minutes",
            onClick = { onPause(PAUSE_MINUTES_5) },
            modifier = Modifier.fillMaxWidth(),
            testTag = "vpn_pause_5",
        )
        Spacer(Modifier.height(8.dp))
        PillButton(
            text = "15 minutes",
            onClick = { onPause(PAUSE_MINUTES_15) },
            modifier = Modifier.fillMaxWidth(),
            testTag = "vpn_pause_15",
        )
        Spacer(Modifier.height(8.dp))
        PillButton(
            text = "1 hour",
            onClick = { onPause(PAUSE_MINUTES_60) },
            modifier = Modifier.fillMaxWidth(),
            testTag = "vpn_pause_60",
        )
    }
}

@Composable
private fun FlagBadge(text: String, testTag: String) {
    val colors = LocalTaildotsColors.current
    val shape = RoundedCornerShape(4.dp)
    Box(
        modifier = Modifier
            .testTag(testTag)
            .border(1.dp, colors.line, shape)
            .padding(horizontal = 8.dp, vertical = 4.dp),
    ) {
        Text(text = text, style = TaildotsStyles.label, color = colors.text)
    }
}

private fun statusLabel(phase: VpnPhase): String = when (phase) {
    VpnPhase.Off -> "OFF"
    VpnPhase.Connecting -> "CONNECTING"
    VpnPhase.On -> "ON"
    VpnPhase.Paused -> "PAUSED"
    VpnPhase.Blocked -> "BLOCKED"
    VpnPhase.Error -> "ERROR"
}

private fun statusLine(state: VpnUiState): String = when (state.phase) {
    VpnPhase.Off -> "VPN is off."
    VpnPhase.Connecting -> "Connecting VPN…"
    VpnPhase.On -> "VPN is on."
    VpnPhase.Paused -> "VPN is paused. Traffic uses the normal connection."
    VpnPhase.Blocked -> "Apps are blocked to prevent leaks."
    VpnPhase.Error -> "VPN encountered an error."
}

private fun formatRemaining(ms: Long): String {
    val seconds = (ms.coerceAtLeast(0L)) / 1000L
    val minutes = seconds / 60L
    val rest = seconds % 60L
    return if (minutes > 0) "${minutes}m ${rest}s" else "${rest}s"
}