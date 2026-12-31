package app.taildots.ui.vpn

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.taildots.presentation.vpn.NetworkRuleRow
import app.taildots.presentation.vpn.VpnUiState
import app.taildots.ui.components.DotMatrixTitle
import app.taildots.ui.components.EmptyState
import app.taildots.ui.components.ErrorBanner
import app.taildots.ui.components.Hairline
import app.taildots.ui.components.InfoBanner
import app.taildots.ui.components.PillButton
import app.taildots.ui.components.PillStyle
import app.taildots.ui.components.PillToggle
import app.taildots.ui.components.QuietDialog
import app.taildots.ui.components.QuietTextField
import app.taildots.ui.components.SectionLabel
import app.taildots.ui.theme.LocalTaildotsColors
import app.taildots.ui.theme.TaildotsStyles
import app.taildots.vpn.NetworkProfiles
import app.taildots.vpn.SwitchRules
import app.taildots.vpn.WifiProfiles
import app.taildots.vpn.WifiProfilesAction
import app.taildots.vpn.WifiProfilesInput
import app.taildots.ui.components.rememberWifiPermissionState

@Composable
fun ProfilesFlow(
    state: VpnUiState,
    flow: VpnFlowActions,
    onOpenNewProfile: () -> Unit,
    onOpenRename: (String) -> Unit,
    onSelectProfile: (String) -> Unit,
    onRefreshWifi: () -> Unit,
) {
    val colors = LocalTaildotsColors.current
    val permissions = rememberWifiPermissionState(onRefreshWifi)

    fun onTogglePerWifi(enabled: Boolean) {
        flow.onSetPerWifi(enabled)
        if (enabled) permissions.onTurnedOn()
    }

    BackHandler { flow.onProfilesBack() }
    Dialog(
        onDismissRequest = flow.onProfilesBack,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Surface(
            modifier = Modifier.fillMaxSize().testTag("vpn_profiles_modal"),
            color = colors.canvas,
            contentColor = colors.text,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 12.dp)
                    .verticalScroll(rememberScrollState())
                    .testTag("vpn_profiles_screen"),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    PillButton(text = "Back", onClick = flow.onProfilesBack, testTag = "vpn_profiles_back")
                    DotMatrixTitle(text = "Profiles", modifier = Modifier.weight(1f))
                }
                Spacer(Modifier.height(12.dp))

                state.notSwitched?.let { card ->
                    InfoBanner(message = card.reason, testTag = "vpn_not_switched_card")
                    Spacer(Modifier.height(6.dp))
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        PillButton(text = "Dismiss", onClick = flow.onDismissNotSwitched, testTag = "vpn_not_switched_dismiss")
                    }
                    Spacer(Modifier.height(8.dp))
                }

                if (state.profileNotice != null) {
                    InfoBanner(message = state.profileNotice, testTag = "vpn_profile_notice")
                    Spacer(Modifier.height(8.dp))
                }
                state.networkError?.let { message ->
                    ErrorBanner(message = message, testTag = "vpn_network_profiles_error")
                    Spacer(Modifier.height(8.dp))
                }

                if (state.profiles.isEmpty()) {
                    EmptyState(
                        title = "No profiles yet",
                        body = "Create a profile to keep a separate VPN setup.",
                        testTag = "vpn_profiles_empty",
                    )
                } else {
                    state.profiles.forEach { profile ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("vpn_profile_${profile.id}")
                                .then(if (state.profilesUi.highlightedProfileId == profile.id) Modifier.padding(vertical = 10.dp) else Modifier.padding(vertical = 10.dp)),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(text = profile.name, style = TaildotsStyles.body, color = colors.text)
                                if (profile.active) {
                                    Text(
                                        text = "IN USE",
                                        style = TaildotsStyles.label,
                                        color = colors.muted,
                                        modifier = Modifier.padding(start = 10.dp).testTag("vpn_profile_active_${profile.id}"),
                                    )
                                }
                                if (!profile.ready) {
                                    Text(
                                        text = "NO DEFAULT ROUTE",
                                        style = TaildotsStyles.label,
                                        color = colors.muted,
                                        modifier = Modifier.padding(start = 8.dp).testTag("vpn_profile_unready_${profile.id}"),
                                    )
                                }
                            }
                            Spacer(Modifier.height(8.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                PillButton(
                                    text = "Select",
                                    onClick = { onSelectProfile(profile.id) },
                                    enabled = !profile.active,
                                    testTag = "vpn_profile_select_${profile.id}",
                                )
                                PillButton(
                                    text = "Rename",
                                    onClick = { onOpenRename(profile.id) },
                                    testTag = "vpn_profile_rename_${profile.id}",
                                )
                                PillButton(
                                    text = "Delete",
                                    onClick = { flow.onRequestDeleteProfile(profile.id) },
                                    enabled = state.profiles.size > 1,
                                    style = PillStyle.Signal,
                                    testTag = "vpn_profile_delete_${profile.id}",
                                )
                            }
                        }
                        Hairline()
                    }
                }
                Spacer(Modifier.height(12.dp))
                PillButton(text = "New profile", onClick = onOpenNewProfile, testTag = "vpn_new_profile")
                Spacer(Modifier.height(20.dp))
                Hairline()
                Spacer(Modifier.height(20.dp))

                Row(verticalAlignment = Alignment.CenterVertically) {
                    SectionLabel(text = "Switch by itself", modifier = Modifier.weight(1f))
                    PillButton(
                        text = "Info",
                        onClick = flow.onOpenProfilesInfo,
                        testTag = "vpn_profiles_info_open",
                    )
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    text = SwitchRules.shortNote(),
                    style = TaildotsStyles.bodySmall,
                    color = colors.muted,
                    modifier = Modifier.testTag("vpn_network_profiles_info"),
                )
                Spacer(Modifier.height(10.dp))
                PillToggle(
                    label = "Switch profiles by Wi-Fi name",
                    checked = state.perWifi,
                    onCheckedChange = ::onTogglePerWifi,
                    modifier = Modifier.fillMaxWidth(),
                    testTag = "vpn_per_wifi_toggle",
                )
                if (state.perWifi) {
                    Spacer(Modifier.height(6.dp))
                    val checks = state.wifiChecks
                    val card = WifiProfiles.card(
                        WifiProfilesInput(state.perWifi, state.networkRules.count { it.named }, checks.first, checks.second, checks.third),
                    )
                    if (card != null) {
                        Spacer(Modifier.height(6.dp))
                        Column(
                            modifier = Modifier.fillMaxWidth().testTag("vpn_wifi_permission_card").padding(vertical = 4.dp),
                        ) {
                            Text(text = card.headline, style = TaildotsStyles.body, color = colors.text)
                            Text(text = card.body, style = TaildotsStyles.bodySmall, color = colors.muted)
                            card.action?.let { action ->
                                Spacer(Modifier.height(6.dp))
                                PillButton(
                                    text = action.label,
                                    onClick = {
                                        when (action) {
                                            WifiProfilesAction.PreciseLocation -> permissions.askPrecise()
                                            WifiProfilesAction.BackgroundLocation -> permissions.askBackground()
                                            WifiProfilesAction.LocationOn -> permissions.openLocationSettings()
                                        }
                                    },
                                    testTag = "vpn_wifi_permission_action",
                                )
                            }
                            Spacer(Modifier.height(4.dp))
                            PillButton(
                                text = "Open settings",
                                onClick = permissions.openAppSettings,
                                testTag = "vpn_wifi_open_settings",
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                }

                val rows = state.networkRules
                val named = rows.filter { it.named }
                val kindRows = rows.filter { !it.named }
                if (state.perWifi) {
                    named.forEach { rule -> NetworkRuleView(rule, onClick = { flow.onOpenNetworkPicker(rule.key) }, onRemove = { flow.onRemoveWifiRule(rule.key) }, testTag = "vpn_network_rule_${rule.key}") }
                    val add = state.addCurrentWifi ?: SwitchRules.addCurrentWifiRow(state.wifiStatus, false)
                    Spacer(Modifier.height(8.dp))
                    PillButton(
                        text = add.title,
                        onClick = flow.onAddCurrentWifi,
                        enabled = add.enabled,
                        modifier = Modifier.fillMaxWidth(),
                        testTag = "vpn_wifi_add_current",
                    )
                    Text(
                        text = add.sub,
                        style = TaildotsStyles.bodySmall,
                        color = colors.muted,
                        modifier = Modifier.testTag("vpn_wifi_add_current_reason"),
                    )
                    Spacer(Modifier.height(8.dp))
                    PillButton(text = "Type Wi-Fi name", onClick = flow.onOpenTypeWifiName, testTag = "vpn_wifi_type_name")
                }
                kindRows.forEach { rule ->
                    NetworkRuleView(rule, onClick = { flow.onOpenNetworkPicker(rule.key) }, testTag = "vpn_network_rule_${rule.key}")
                }
            }
        }
    }

    if (state.networkPickerKey != null) {
        QuietDialog(
            title = state.networkPickerTitle,
            onDismiss = flow.onDismissNetworkPicker,
            modifier = Modifier.testTag("vpn_network_picker_dialog"),
            actions = {
                PillButton(text = "Close", onClick = flow.onDismissNetworkPicker, testTag = "vpn_network_picker_close")
            },
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                state.networkPickerChoices.forEach { (label, profileId) ->
                    val selected = state.networkPickerCurrent == profileId
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .selectable(selected = selected, role = Role.RadioButton, onClick = { flow.onChooseNetworkProfile(profileId) })
                            .padding(vertical = 12.dp)
                            .testTag("vpn_network_choice_${profileId ?: "none"}"),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = if (selected) "SELECTED" else "",
                            style = TaildotsStyles.label,
                            color = colors.muted,
                            modifier = Modifier.padding(end = 10.dp),
                        )
                        Text(text = label, style = TaildotsStyles.body, color = colors.text)
                    }
                    Hairline()
                }
            }
        }
    }

    if (state.wifiTypeDialogVisible) {
        QuietDialog(
            title = "Type a Wi-Fi name",
            onDismiss = flow.onDismissTypeWifiName,
            modifier = Modifier.testTag("vpn_wifi_type_dialog"),
            actions = {
                PillButton(text = "Cancel", onClick = flow.onDismissTypeWifiName, testTag = "vpn_wifi_type_cancel")
                PillButton(
                    text = "Next",
                    onClick = flow.onSubmitTypedWifiName,
                    style = PillStyle.Active,
                    testTag = "vpn_wifi_type_next",
                )
            },
        ) {
            QuietTextField(
                value = state.wifiTypeInput,
                onValueChange = flow.onWifiTypeInputChange,
                placeholder = "Exactly as your phone shows it",
                error = state.wifiTypeError,
                testTag = "vpn_wifi_type_field",
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = NetworkProfiles.COPIED_NOTE,
                style = TaildotsStyles.bodySmall,
                color = colors.muted,
            )
        }
    }

    state.wifiReassign?.let { prompt ->
        QuietDialog(
            title = prompt.title,
            onDismiss = flow.onDismissWifiReassign,
            modifier = Modifier.testTag("vpn_wifi_reassign_dialog"),
            actions = {
                PillButton(text = "Cancel", onClick = flow.onDismissWifiReassign, testTag = "vpn_wifi_reassign_cancel")
                PillButton(
                    text = prompt.confirm,
                    onClick = flow.onConfirmWifiReassign,
                    style = PillStyle.Active,
                    testTag = "vpn_wifi_reassign_confirm",
                )
            },
        ) {
            Text(text = prompt.body, style = TaildotsStyles.bodySmall, color = colors.muted)
        }
    }

    state.profileDeleteId?.let { id ->
        val profile = state.profiles.firstOrNull { it.id == id }
        QuietDialog(
            title = "Delete ${profile?.name ?: "profile"}?",
            onDismiss = flow.onDismissDeleteProfile,
            modifier = Modifier.testTag("vpn_profile_delete_dialog"),
            actions = {
                PillButton(text = "Cancel", onClick = flow.onDismissDeleteProfile, testTag = "vpn_profile_delete_cancel")
                PillButton(
                    text = "Delete",
                    onClick = flow.onConfirmDeleteProfile,
                    style = PillStyle.Signal,
                    testTag = "vpn_profile_delete_confirm",
                )
            },
        ) {
            state.profileDeleteNote?.let { note ->
                Text(
                    text = note,
                    style = TaildotsStyles.bodySmall,
                    color = colors.muted,
                    modifier = Modifier.testTag("vpn_profile_delete_note"),
                )
                Spacer(Modifier.height(6.dp))
            }
            Text(
                text = "Routes stay as they are. Rules pointing to this profile are removed.",
                style = TaildotsStyles.bodySmall,
                color = colors.muted,
            )
        }
    }

    if (state.profilesInfoVisible) {
        QuietDialog(
            title = SwitchRulesInfoTitle,
            onDismiss = flow.onDismissProfilesInfo,
            modifier = Modifier.testTag("vpn_profiles_info_dialog"),
            actions = {
                PillButton(text = "OK", onClick = flow.onDismissProfilesInfo, testTag = "vpn_profiles_info_ok")
            },
        ) {
            Text(
                text = SwitchRules.infoBody(state.perWifi),
                style = TaildotsStyles.bodySmall,
                color = colors.text,
                modifier = Modifier.testTag("vpn_profiles_info_body"),
            )
        }
    }
}

private const val SwitchRulesInfoTitle = "Switch by itself"

@Composable
private fun NetworkRuleView(
    rule: NetworkRuleRow,
    onClick: () -> Unit,
    testTag: String,
    onRemove: (() -> Unit)? = null,
) {
    val colors = LocalTaildotsColors.current
    Row(
        modifier = Modifier.fillMaxWidth().testTag(testTag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .clickable(onClick = onClick)
                .padding(vertical = 10.dp),
        ) {
            Text(text = rule.label, style = TaildotsStyles.body, color = colors.text)
            if (rule.subtitle != null) {
                Text(text = rule.subtitle, style = TaildotsStyles.bodySmall, color = colors.muted)
            }
            Text(
                text = rule.profileLabel,
                style = TaildotsStyles.bodySmall,
                color = if (rule.ready) colors.text else colors.signal,
                modifier = Modifier.testTag("${testTag}_profile"),
            )
        }
        if (onRemove != null) {
            PillButton(text = "Remove", onClick = onRemove, testTag = "${testTag}_remove")
        }
    }
    Hairline()
}
