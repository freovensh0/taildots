package app.taildots.ui.vpn

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import app.taildots.R
import app.taildots.presentation.vpn.VpnExitNodeRow
import app.taildots.presentation.vpn.VpnProfileRow
import app.taildots.presentation.vpn.VpnRouteRow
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
import app.taildots.vpn.ROUTE_KIND_TAILSCALE_EXIT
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
    onOpenAddRoute: () -> Unit,
    onDismissRouteChooser: () -> Unit,
    onChooseTailnet: () -> Unit,
    onChooseExit: () -> Unit,
    onDismissTailnet: () -> Unit,
    onTailnetNameChange: (String) -> Unit,
    onConfirmTailnet: () -> Unit,
    onDismissExitPicker: () -> Unit,
    onRefreshExitNodes: () -> Unit,
    onSelectExitNode: (String) -> Unit,
    onDismissExitRoute: () -> Unit,
    onExitRouteNameChange: (String) -> Unit,
    onConfirmExitRoute: () -> Unit,
    onDismissRouteDialogs: () -> Unit,
    onUseAsDefault: (String) -> Unit,
    onRemoveRoute: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalTaildotsColors.current
    BackHandler(enabled = state.routeDialogVisible) {
        onDismissRouteDialogs()
    }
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

        RoutesSection(
            state = state,
            onOpenAddRoute = onOpenAddRoute,
            onUseAsDefault = onUseAsDefault,
            onRemoveRoute = onRemoveRoute,
        )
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

    if (state.routeChooserVisible) {
        RouteChooserDialog(
            signedIn = state.tailscaleSignedIn,
            statusUnavailable = state.tailscaleError != null,
            onDismiss = onDismissRouteChooser,
            onChooseTailnet = onChooseTailnet,
            onChooseExit = onChooseExit,
        )
    }

    if (state.tailnetDialogVisible) {
        TailnetDialog(
            name = state.tailnetName,
            error = state.tailnetError,
            onNameChange = onTailnetNameChange,
            onDismiss = onDismissTailnet,
            onConfirm = onConfirmTailnet,
        )
    }

    if (state.exitPickerVisible) {
        ExitPickerDialog(
            state = state,
            onDismiss = onDismissExitPicker,
            onRefresh = onRefreshExitNodes,
            onSelectNode = onSelectExitNode,
        )
    }

    if (state.exitRouteDialogVisible) {
        ExitRouteDialog(
            state = state,
            onNameChange = onExitRouteNameChange,
            onDismiss = onDismissExitRoute,
            onConfirm = onConfirmExitRoute,
        )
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
private fun RoutesSection(
    state: VpnUiState,
    onOpenAddRoute: () -> Unit,
    onUseAsDefault: (String) -> Unit,
    onRemoveRoute: (String) -> Unit,
) {
    val colors = LocalTaildotsColors.current
    SectionLabel("Routes")
    Spacer(Modifier.height(8.dp))
    Box(modifier = Modifier.testTag("vpn_default_route")) {
        KeyValueRow(label = "Default route", value = state.defaultRouteLabel)
    }
    Spacer(Modifier.height(4.dp))
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "Configured routes: ${state.routeCount}",
            style = TaildotsStyles.bodySmall,
            color = colors.muted,
            modifier = Modifier
                .weight(1f)
                .testTag("vpn_routes_summary"),
        )
        PillButton(
            text = "Add route",
            onClick = onOpenAddRoute,
            testTag = "vpn_add_route",
        )
    }
    if (!state.tailscaleSignedIn) {
        Spacer(Modifier.height(6.dp))
        Text(
            text = if (state.tailscaleError != null) {
                "Tailscale status is unavailable. Try again."
            } else {
                "Tailscale is signed out. Sign in from Settings to add Tailscale routes."
            },
            style = TaildotsStyles.bodySmall,
            color = colors.muted,
            modifier = Modifier.testTag("vpn_tailscale_signed_out"),
        )
    }
    if (state.routeNotice != null) {
        Spacer(Modifier.height(8.dp))
        ErrorBanner(
            message = state.routeNotice,
            testTag = "vpn_route_notice",
        )
    }
    Spacer(Modifier.height(8.dp))
    if (state.routes.isEmpty()) {
        EmptyState(
            title = "No routes configured",
            body = "Added routes will appear here when a route setup is available.",
            testTag = "vpn_routes_empty",
        )
    } else {
        state.routes.forEach { route ->
            RouteRow(
                route = route,
                onUseAsDefault = { onUseAsDefault(route.id) },
                onRemove = { onRemoveRoute(route.id) },
            )
            Hairline()
        }
    }
}

@Composable
private fun RouteRow(
    route: VpnRouteRow,
    onUseAsDefault: () -> Unit,
    onRemove: () -> Unit,
) {
    val colors = LocalTaildotsColors.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("vpn_route_${route.id}")
            .padding(vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .border(1.dp, colors.line, RoundedCornerShape(4.dp))
                    .padding(horizontal = 6.dp, vertical = 2.dp)
                    .testTag("vpn_route_badge_${route.id}"),
            ) {
                Text(text = route.badge, style = TaildotsStyles.label, color = colors.text)
            }
            Spacer(Modifier.size(8.dp))
            Text(
                text = route.name,
                style = TaildotsStyles.body,
                color = colors.text,
                modifier = Modifier.weight(1f),
            )
            if (route.isDefault) {
                Text(
                    text = "DEFAULT",
                    style = TaildotsStyles.label,
                    color = colors.muted,
                    modifier = Modifier.testTag("vpn_route_is_default_${route.id}"),
                )
            }
        }
        if (route.kind == ROUTE_KIND_TAILSCALE_EXIT) {
            val detail = listOfNotNull(
                route.exitNodeName?.takeIf { it.isNotBlank() },
                route.exitNodeAddress?.takeIf { it.isNotBlank() },
            ).joinToString(" · ")
            if (detail.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = detail,
                    style = TaildotsStyles.bodySmall,
                    color = colors.muted,
                    modifier = Modifier.testTag("vpn_route_detail_${route.id}"),
                )
            }
        }
        if (route.unavailableReason != null) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = route.unavailableReason,
                style = TaildotsStyles.bodySmall,
                color = colors.signal,
                modifier = Modifier.testTag("vpn_route_unavailable_${route.id}"),
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            PillButton(
                text = "Use as default",
                onClick = onUseAsDefault,
                enabled = !route.isDefault,
                testTag = "vpn_route_use_default_${route.id}",
            )
            PillButton(
                text = "Remove",
                onClick = onRemove,
                style = PillStyle.Signal,
                testTag = "vpn_route_remove_${route.id}",
            )
        }
    }
}

@Composable
private fun RouteChooserDialog(
    signedIn: Boolean,
    statusUnavailable: Boolean,
    onDismiss: () -> Unit,
    onChooseTailnet: () -> Unit,
    onChooseExit: () -> Unit,
) {
    val colors = LocalTaildotsColors.current
    QuietDialog(
        title = "Add route",
        onDismiss = onDismiss,
        modifier = Modifier.testTag("vpn_route_chooser"),
        actions = {
            PillButton(
                text = "Cancel",
                onClick = onDismiss,
                testTag = "vpn_route_chooser_cancel",
            )
        },
    ) {
        if (!signedIn) {
            Text(
                text = if (statusUnavailable) {
                    "Tailscale status is unavailable. Try again from Settings or the VPN page."
                } else {
                    "Tailscale is signed out. Sign in from Settings to add Tailscale routes."
                },
                style = TaildotsStyles.bodySmall,
                color = colors.muted,
                modifier = Modifier.testTag("vpn_route_chooser_guidance"),
            )
            Spacer(Modifier.height(12.dp))
        }
        PillButton(
            text = "Tailnet",
            onClick = onChooseTailnet,
            enabled = signedIn,
            modifier = Modifier.fillMaxWidth(),
            testTag = "vpn_route_type_tailnet",
        )
        Spacer(Modifier.height(8.dp))
        PillButton(
            text = "Tailscale exit node",
            onClick = onChooseExit,
            enabled = signedIn,
            modifier = Modifier.fillMaxWidth(),
            testTag = "vpn_route_type_exit",
        )
        Spacer(Modifier.height(12.dp))
        Text(
            text = "Tailnet reaches tailnet peers, MagicDNS names and advertised subnets. An exit node sends all traffic through one node.",
            style = TaildotsStyles.bodySmall,
            color = colors.muted,
        )
    }
}

@Composable
private fun TailnetDialog(
    name: String,
    error: String?,
    onNameChange: (String) -> Unit,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val colors = LocalTaildotsColors.current
    QuietDialog(
        title = "Add Tailnet route",
        onDismiss = onDismiss,
        modifier = Modifier.testTag("vpn_tailnet_dialog"),
        actions = {
            PillButton(
                text = "Cancel",
                onClick = onDismiss,
                testTag = "vpn_tailnet_cancel",
            )
            PillButton(
                text = "Save",
                onClick = onConfirm,
                style = PillStyle.Active,
                testTag = "vpn_tailnet_save",
            )
        },
    ) {
        QuietTextField(
            value = name,
            onValueChange = onNameChange,
            placeholder = "Route name",
            error = error,
            testTag = "vpn_tailnet_name_field",
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = "1-24 characters. Route names are unique. No endpoint or secret is needed.",
            style = TaildotsStyles.bodySmall,
            color = colors.muted,
        )
    }
}

@Composable
private fun ExitPickerDialog(
    state: VpnUiState,
    onDismiss: () -> Unit,
    onRefresh: () -> Unit,
    onSelectNode: (String) -> Unit,
) {
    QuietDialog(
        title = "Choose exit node",
        onDismiss = onDismiss,
        modifier = Modifier.testTag("vpn_exit_picker"),
        actions = {
            PillButton(
                text = "Refresh",
                onClick = onRefresh,
                enabled = !state.exitPickerLoading,
                testTag = "vpn_exit_picker_refresh",
            )
            PillButton(
                text = "Cancel",
                onClick = onDismiss,
                testTag = "vpn_exit_picker_cancel",
            )
        },
    ) {
        if (state.exitPickerLoading) {
            LoadingState(
                label = "Loading exit nodes",
                testTag = "vpn_exit_picker_loading",
            )
        } else {
            if (state.exitPickerError != null) {
                ErrorBanner(
                    message = state.exitPickerError,
                    testTag = "vpn_exit_picker_error",
                )
                Spacer(Modifier.height(8.dp))
                PillButton(
                    text = "Try again",
                    onClick = onRefresh,
                    testTag = "vpn_exit_picker_retry",
                )
                Spacer(Modifier.height(8.dp))
            }
            if (state.exitPickerLockedNodeId != null) {
                InfoBanner(
                    message = "Only one Tailscale exit node can be configured. Choose the same node to add another route, or remove its existing routes first.",
                    testTag = "vpn_exit_picker_locked_note",
                )
                Spacer(Modifier.height(8.dp))
            }
            if (state.exitPickerError == null && state.exitPickerNodes.isEmpty()) {
                EmptyState(
                    title = "No exit nodes online",
                    body = "Bring an exit-capable device online, then refresh.",
                    testTag = "vpn_exit_picker_empty",
                )
            } else {
                state.exitPickerNodes.forEach { node ->
                    ExitNodeRow(
                        node = node,
                        locked = state.exitPickerLockedNodeId,
                        onSelect = { onSelectNode(node.nodeId) },
                    )
                    Hairline()
                }
            }
        }
    }
}

@Composable
private fun ExitNodeRow(
    node: VpnExitNodeRow,
    locked: String?,
    onSelect: () -> Unit,
) {
    val colors = LocalTaildotsColors.current
    val enabled = locked == null || locked == node.nodeId
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("vpn_exit_node_${node.nodeId}")
            .padding(vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = node.name,
                style = TaildotsStyles.body,
                color = colors.text,
                modifier = Modifier.weight(1f),
            )
            if (node.currentExit) {
                Text(
                    text = "CURRENT EXIT",
                    style = TaildotsStyles.label,
                    color = colors.muted,
                    modifier = Modifier.testTag("vpn_exit_node_current_${node.nodeId}"),
                )
            }
            if (node.selected) {
                Text(
                    text = "SELECTED",
                    style = TaildotsStyles.label,
                    color = colors.muted,
                    modifier = Modifier
                        .padding(start = 8.dp)
                        .testTag("vpn_exit_node_selected_${node.nodeId}"),
                )
            }
        }
        if (node.address.isNotBlank()) {
            Spacer(Modifier.height(2.dp))
            Text(
                text = node.address,
                style = TaildotsStyles.bodySmall,
                color = colors.muted,
                modifier = Modifier.testTag("vpn_exit_node_address_${node.nodeId}"),
            )
        }
        Spacer(Modifier.height(8.dp))
        PillButton(
            text = if (node.selected) "Add another route" else "Select",
            onClick = onSelect,
            enabled = enabled,
            testTag = "vpn_exit_node_select_${node.nodeId}",
        )
    }
}

@Composable
private fun ExitRouteDialog(
    state: VpnUiState,
    onNameChange: (String) -> Unit,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val colors = LocalTaildotsColors.current
    QuietDialog(
        title = "Add exit node route",
        onDismiss = onDismiss,
        modifier = Modifier.testTag("vpn_exit_route_dialog"),
        actions = {
            PillButton(
                text = "Cancel",
                onClick = onDismiss,
                testTag = "vpn_exit_route_cancel",
            )
            PillButton(
                text = "Save",
                onClick = onConfirm,
                style = PillStyle.Active,
                testTag = "vpn_exit_route_save",
            )
        },
    ) {
        val detail = listOfNotNull(
            state.exitRouteNodeName,
            state.exitRouteNodeAddress,
        ).filter { it.isNotBlank() }.joinToString(" · ")
        if (detail.isNotBlank()) {
            Text(
                text = detail,
                style = TaildotsStyles.bodySmall,
                color = colors.muted,
                modifier = Modifier.testTag("vpn_exit_route_node"),
            )
            Spacer(Modifier.height(12.dp))
        }
        QuietTextField(
            value = state.exitRouteName,
            onValueChange = onNameChange,
            placeholder = "Route name",
            error = state.exitRouteNameError,
            testTag = "vpn_exit_route_name_field",
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = "1-24 characters. Route names are unique.",
            style = TaildotsStyles.bodySmall,
            color = colors.muted,
        )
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