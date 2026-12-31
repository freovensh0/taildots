package app.taildots.ui.vpn

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.taildots.R
import app.taildots.presentation.vpn.VpnAppChoice
import app.taildots.presentation.vpn.VpnAppRow
import app.taildots.presentation.vpn.VpnCompanionRow
import app.taildots.presentation.vpn.VpnExitNodeRow
import app.taildots.presentation.vpn.VpnProfileRow
import app.taildots.presentation.vpn.VpnRouteRow
import app.taildots.presentation.vpn.VpnUiState
import app.taildots.presentation.vpn.VpnProviderOptionUi
import app.taildots.presentation.vpn.VpnProviderRow
import app.taildots.presentation.vpn.VpnProviderChallengeUi
import app.taildots.presentation.vpn.VpnProviderSlotsUi
import app.taildots.presentation.vpn.VpnProviderLocationUi
import app.taildots.presentation.vpn.VpnProviderServerUi
import app.taildots.presentation.vpn.VpnSubscriptionRow
import app.taildots.presentation.vpn.VpnSubscriptionEntryRow
import app.taildots.vpn.config.QrResult
import app.taildots.vpn.config.QrDecode
import app.taildots.presentation.vpn.SiteImportPreviewUi
import app.taildots.vpn.BLOCK
import app.taildots.vpn.Sites
import app.taildots.vpn.Filters
import app.taildots.presentation.vpn.FilterOptionRow
import app.taildots.presentation.vpn.LocalNameRuleRow
import app.taildots.presentation.vpn.ViaChoiceRow
import app.taildots.presentation.vpn.NetworkRuleRow
import app.taildots.vpn.Via
import app.taildots.presentation.vpn.TailnetDnsRow
import app.taildots.vpn.DnsRules
import app.taildots.vpn.DIRECT
import app.taildots.vpn.ROUTE_KIND_OPENVPN
import app.taildots.vpn.ROUTE_KIND_SHADOWSOCKS
import app.taildots.vpn.ROUTE_KIND_SOCKS5
import app.taildots.vpn.ROUTE_KIND_TAILNET
import app.taildots.vpn.ROUTE_KIND_TAILSCALE_EXIT
import app.taildots.vpn.ROUTE_KIND_WIREGUARD
import app.taildots.vpn.ROUTE_KIND_PROVIDER
import app.taildots.vpn.provider.ProviderField
import app.taildots.vpn.provider.ProviderLocation
import app.taildots.vpn.provider.ProviderServer
import app.taildots.vpn.provider.ProviderStore
import app.taildots.vpn.provider.Providers
import app.taildots.ui.components.DotMatrixTitle
import app.taildots.ui.components.EmptyState
import app.taildots.ui.components.ErrorBanner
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
    onOpenNewProfile: () -> Unit = {},
    onDismissNewProfile: () -> Unit = {},
    onNewProfileNameChange: (String) -> Unit = {},
    onConfirmNewProfile: () -> Unit = {},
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
    onOpenDefaultPicker: () -> Unit = {},
    onDismissDefaultPicker: () -> Unit = {},
    onChooseDefaultRoute: (String) -> Unit = {},
    onOpenRouteEditor: (String) -> Unit = {},
    onRemoveRoute: (String) -> Unit = {},
    modifier: Modifier = Modifier,
    onChooseWireGuard: () -> Unit = {},
    onChooseOpenVpn: () -> Unit = {},
    onChooseShadowsocks: () -> Unit = {},
    onChooseSocks5: () -> Unit = {},
    onDismissWireGuard: () -> Unit = {},
    onWgNameChange: (String) -> Unit = {},
    onWgConfigChange: (String) -> Unit = {},
    onPickWgFile: () -> Unit = {},
    onConfirmWireGuard: () -> Unit = {},
    onDismissOpenVpn: () -> Unit = {},
    onOvpnNameChange: (String) -> Unit = {},
    onOvpnConfigChange: (String) -> Unit = {},
    onOvpnUsernameChange: (String) -> Unit = {},
    onOvpnPasswordChange: (String) -> Unit = {},
    onPickOvpnFile: () -> Unit = {},
    onConfirmOpenVpn: () -> Unit = {},
    onDismissShadowsocks: () -> Unit = {},
    onSsModeChange: (Boolean) -> Unit = {},
    onSsNameChange: (String) -> Unit = {},
    onSsLinkChange: (String) -> Unit = {},
    onSsServerChange: (String) -> Unit = {},
    onSsPortChange: (String) -> Unit = {},
    onSsMethodChange: (String) -> Unit = {},
    onSsPasswordChange: (String) -> Unit = {},
    onSsPluginChange: (String) -> Unit = {},
    onSsPluginOptsChange: (String) -> Unit = {},
    onConfirmShadowsocks: () -> Unit = {},
    onDismissWeakConfirm: () -> Unit = {},
    onConfirmWeakImport: () -> Unit = {},
    onDismissSocks5: () -> Unit = {},
    onSocksNameChange: (String) -> Unit = {},
    onSocksPortChange: (String) -> Unit = {},
    onSocksUsernameChange: (String) -> Unit = {},
    onSocksPasswordChange: (String) -> Unit = {},
    onSocksAllowUdpChange: (Boolean) -> Unit = {},
    onOpenCompanionPicker: () -> Unit = {},
    onDismissCompanionPicker: () -> Unit = {},
    onCompanionQueryChange: (String) -> Unit = {},
    onSelectCompanionApp: (String) -> Unit = {},
    onConfirmSocks5: () -> Unit = {},
    onOpenAppsSelector: () -> Unit = {},
    onDismissAppsSelector: () -> Unit = {},
    onAppsQueryChange: (String) -> Unit = {},
    onClearAppsQuery: () -> Unit = {},
    onToggleSystemApps: () -> Unit = {},
    onRetryLoadApps: () -> Unit = {},
    onOpenAppChoice: (String) -> Unit = {},
    onDismissAppChoice: () -> Unit = {},
    onChooseAppAssignment: (String, String?) -> Unit = { _, _ -> },
    onEnterAppsBulkMode: () -> Unit = {},
    onExitAppsBulkMode: () -> Unit = {},
    onToggleAppSelected: (String) -> Unit = {},
    onSelectAllVisibleApps: () -> Unit = {},
    onClearAppSelection: () -> Unit = {},
    onApplyBulkAssignment: (String?) -> Unit = {},
    onRemoveNotInstalledApp: (String) -> Unit = {},
    onResetAppAssignment: (String) -> Unit = {},
    flow: VpnFlowActions = VpnFlowActions(),
) {
    val colors = LocalTaildotsColors.current
    var profilesDialogVisible by rememberSaveable { mutableStateOf(false) }
    var tab by rememberSaveable { mutableStateOf(VpnTab.Routes) }
    BackHandler(enabled = profilesDialogVisible) {
        profilesDialogVisible = false
    }
    BackHandler(enabled = state.routeDialogVisible) {
        onDismissRouteDialogs()
    }
    val closeAppsModal: () -> Unit = {
        when {
            state.appsApplying -> Unit
            state.appsChoicePackage != null -> onDismissAppChoice()
            state.appsBulkMode -> onExitAppsBulkMode()
            else -> onDismissAppsSelector()
        }
    }
    BackHandler(enabled = state.appsSelectorVisible) {
        closeAppsModal()
    }
    if (state.appsSelectorVisible) {
        val closeModal = {
            when {
                state.appsApplying -> Unit
                state.appsChoicePackage != null -> onDismissAppChoice()
                state.appsBulkMode -> onExitAppsBulkMode()
                else -> onDismissAppsSelector()
            }
        }
        Dialog(
            onDismissRequest = closeModal,
            properties = DialogProperties(
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false,
            ),
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("vpn_apps_modal"),
                color = LocalTaildotsColors.current.canvas,
                contentColor = LocalTaildotsColors.current.text,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .statusBarsPadding()
                        .navigationBarsPadding()
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                ) {
                    if (state.appsChoicePackage != null) {
                        AppChoiceSheet(
                            state = state,
                            onDismiss = onDismissAppChoice,
                            onChoose = { routeId -> onChooseAppAssignment(state.appsChoicePackage.orEmpty(), routeId) },
                        )
                    } else {
                        AppsSelectorModal(
                            state = state,
                            onDismiss = onDismissAppsSelector,
                            onQueryChange = onAppsQueryChange,
                            onClearQuery = onClearAppsQuery,
                            onToggleSystem = onToggleSystemApps,
                            onRetry = onRetryLoadApps,
                            onOpenChoice = onOpenAppChoice,
                            onRemoveNotInstalled = onRemoveNotInstalledApp,
                            onResetApp = onResetAppAssignment,
                            onEnterBulk = onEnterAppsBulkMode,
                            onExitBulk = onExitAppsBulkMode,
                            onToggleSelected = onToggleAppSelected,
                            onSelectAllVisible = onSelectAllVisibleApps,
                            onClearSelection = onClearAppSelection,
                            onApplyBulk = onApplyBulkAssignment,
                        )
                    }
                }
            }
        }
    }
    if (state.providerFlowVisible) {
        Dialog(
            onDismissRequest = flow.onProviderBack,
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("vpn_provider_modal"),
                color = LocalTaildotsColors.current.canvas,
                contentColor = LocalTaildotsColors.current.text,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .statusBarsPadding()
                        .navigationBarsPadding()
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                ) {
                    ProviderFlowContent(
                        state = state,
                        onBack = flow.onProviderBack,
                        onOpenChooser = flow.onOpenProviderChooser,
                        onOpenSignIn = flow.onOpenProviderSignIn,
                        onInputChange = flow.onProviderInputChange,
                        onSubmitSignIn = flow.onSubmitProviderSignIn,
                        onChallengeChange = flow.onProviderChallengeChange,
                        onSubmitChallenge = flow.onSubmitProviderChallenge,
                        onConfirmSlots = flow.onConfirmProviderSlots,
                        onCancelChallenge = flow.onCancelProviderChallenge,
                        onOpenPage = flow.onOpenProviderPage,
                        onSetOption = flow.onSetProviderOption,
                        onConfirmThirdParty = flow.onConfirmThirdParty,
                        onDismissThirdParty = flow.onDismissThirdParty,
                        onRefresh = flow.onRefreshProvider,
                        onSignOut = flow.onSignOutProvider,
                        onAddRoute = flow.onOpenAddProviderRoute,
                        onDismissRouteDialog = flow.onDismissProviderRouteDialog,
                        onRouteNameChange = flow.onProviderRouteNameChange,
                        onSelectProtocol = flow.onSelectProviderRouteProtocol,
                        onSelectProtect = flow.onSelectProviderRouteProtect,
                        onOpenPicker = flow.onOpenProviderPicker,
                        onPickerQueryChange = flow.onProviderPickerQueryChange,
                        onSelectCountry = flow.onSelectProviderCountry,
                        onSelectServer = flow.onSelectProviderServer,
                        onChooseAutomatic = flow.onChooseProviderAutomatic,
                        onSaveRoute = flow.onSaveProviderRoute,
                    )
                }
            }
        }
    }






    if (state.networkRulesVisible) {
        QuietDialog(
            title = "Switch by itself",
            onDismiss = flow.onCloseNetworkProfiles,
            modifier = Modifier.testTag("vpn_network_profiles_dialog"),
            actions = {
                PillButton(text = "Close", onClick = flow.onCloseNetworkProfiles, testTag = "vpn_network_profiles_close")
            },
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = "Switches apply only while the VPN is connected, five seconds after a network change, and never while taildots is open. A manual pick holds on the current network.",
                    style = TaildotsStyles.bodySmall,
                    color = LocalTaildotsColors.current.muted,
                    modifier = Modifier.testTag("vpn_network_profiles_info"),
                )
                Spacer(Modifier.height(8.dp))
                PillToggle(
                    label = "Switch profiles by Wi-Fi name",
                    checked = state.perWifi,
                    onCheckedChange = flow.onSetPerWifi,
                    modifier = Modifier.fillMaxWidth(),
                    testTag = "vpn_per_wifi_toggle",
                )
                if (state.networkError != null) {
                    Spacer(Modifier.height(8.dp))
                    ErrorBanner(message = state.networkError, testTag = "vpn_network_profiles_error")
                }
                Spacer(Modifier.height(8.dp))
                state.networkRules.forEach { rule ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                val next = when {
                                    rule.profileId == null -> "default"
                                    else -> null
                                }
                                if (rule.key.startsWith("wifi:")) flow.onSetWifiRule(rule.key.removePrefix("wifi:"), next)
                                else flow.onSetNetworkRule(rule.key, next)
                            }
                            .padding(vertical = 8.dp)
                            .testTag("vpn_network_rule_${rule.key}"),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(text = rule.label, style = TaildotsStyles.body, color = LocalTaildotsColors.current.text)
                            Text(text = rule.subtitle, style = TaildotsStyles.bodySmall, color = LocalTaildotsColors.current.muted)
                            Text(text = rule.profileLabel, style = TaildotsStyles.bodySmall, color = LocalTaildotsColors.current.text)
                        }
                    }
                    Hairline()
                }
            }
        }
    }
    if (state.viaDialogRouteId != null) {
        QuietDialog(
            title = "Via",
            onDismiss = flow.onDismissRouteVia,
            modifier = Modifier.testTag("vpn_via_dialog"),
            actions = {
                PillButton(text = "Cancel", onClick = flow.onDismissRouteVia, testTag = "vpn_via_cancel")
            },
        ) {
            Column(modifier = Modifier.fillMaxWidth().testTag("vpn_via_picker")) {
                Text(
                    text = "Setting a Via makes this route go through the entry route first.",
                    style = TaildotsStyles.bodySmall,
                    color = LocalTaildotsColors.current.muted,
                )
                if (state.viaProblem != null) {
                    Spacer(Modifier.height(8.dp))
                    InfoBanner(message = state.viaProblem, testTag = "vpn_via_problem")
                }
                Spacer(Modifier.height(8.dp))
                var headingShown = false
                state.viaChoices.forEach { choice ->
                    if (!headingShown && choice.routeId != null) {
                        headingShown = true
                        Text(
                            text = "Connect through another route first",
                            style = TaildotsStyles.label,
                            color = LocalTaildotsColors.current.muted,
                            modifier = Modifier.testTag("vpn_via_heading"),
                        )
                        Spacer(Modifier.height(4.dp))
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                flow.onChooseRouteVia(state.viaDialogRouteId.orEmpty(), choice.routeId, choice.oneTunnel)
                            }
                            .padding(vertical = 8.dp)
                            .testTag("vpn_via_choice_${choice.routeId ?: "straight"}${if (choice.oneTunnel) "_one" else ""}"),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = choice.label,
                                style = TaildotsStyles.body,
                                color = LocalTaildotsColors.current.text,
                                modifier = Modifier.weight(1f),
                            )
                            if (choice.selected) {
                                Text(
                                    text = "SELECTED",
                                    style = TaildotsStyles.label,
                                    color = LocalTaildotsColors.current.muted,
                                    modifier = Modifier.testTag("vpn_via_selected_${choice.routeId ?: "straight"}${if (choice.oneTunnel) "_one" else ""}"),
                                )
                            }
                        }
                        if (choice.subtitle != null) {
                            Text(text = choice.subtitle, style = TaildotsStyles.bodySmall, color = LocalTaildotsColors.current.muted)
                        }
                    }
                }
            }
        }
    }
    if (state.localNamesVisible || state.localNameDialogVisible) {
        Dialog(
            onDismissRequest = flow.onLocalNamesBack,
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
        ) {
            Surface(
                modifier = Modifier.fillMaxSize().testTag("vpn_local_names_modal"),
                color = LocalTaildotsColors.current.canvas,
                contentColor = LocalTaildotsColors.current.text,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .statusBarsPadding()
                        .navigationBarsPadding()
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                ) {
                    LocalNamesFlow(
                        state = state,
                        onBack = flow.onLocalNamesBack,
                        onOpenAdd = flow.onOpenAddLocalName,
                        onOpenEdit = flow.onOpenEditLocalName,
                        onInputChange = flow.onLocalNameInputChange,
                        onServerChange = flow.onLocalNameServerChange,
                        onSelectVia = flow.onSelectLocalNameVia,
                        onDismissDialog = flow.onDismissLocalNameDialog,
                        onSave = flow.onSaveLocalName,
                        onRemove = flow.onRemoveLocalName,
                        onTailnetToggle = flow.onSetTailnetDns,
                        onOpenRoutes = flow.onOpenRoutesFromLocalNames,
                    )
                }
            }
        }
    }
    if (state.protectionVisible || state.filterValueDialogId != null) {
        Dialog(
            onDismissRequest = flow.onProtectionBack,
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
        ) {
            Surface(
                modifier = Modifier.fillMaxSize().testTag("vpn_protection_modal"),
                color = LocalTaildotsColors.current.canvas,
                contentColor = LocalTaildotsColors.current.text,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .statusBarsPadding()
                        .navigationBarsPadding()
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                ) {
                    ProtectionFlow(
                        state = state,
                        onOpenLocalNames = flow.onOpenLocalNames,
                        onBack = flow.onProtectionBack,
                        onSelectFilter = flow.onSelectFilter,
                        onValueChange = flow.onFilterValueChange,
                        onDismissValue = flow.onDismissFilterValue,
                        onSaveValue = flow.onSaveFilterValue,
                        onRoutesChange = flow.onSetFilterRoutes,
                        onDirectChange = flow.onSetFilterDirect,
                        onDirectAppsChange = flow.onSetFilterDirectApps,
                        onAppOverride = flow.onSetFilterAppOverride,
                        onOpenAppPicker = flow.onOpenFilterAppPicker,
                        onCloseAppPicker = flow.onCloseFilterAppPicker,
                        onAppQueryChange = flow.onFilterAppQueryChange,
                        onRetryAppPicker = flow.onRetryFilterAppPicker,
                    )
                }
            }
        }
    }
    if (state.sitesVisible || state.siteDialogVisible || state.siteImportVisible) {
        Dialog(
            onDismissRequest = flow.onSitesBack,
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
        ) {
            Surface(
                modifier = Modifier.fillMaxSize().testTag("vpn_sites_modal"),
                color = LocalTaildotsColors.current.canvas,
                contentColor = LocalTaildotsColors.current.text,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .statusBarsPadding()
                        .navigationBarsPadding()
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                ) {
                    SitesFlow(
                        state = state,
                        onBack = flow.onSitesBack,
                        onQueryChange = flow.onSitesQueryChange,
                        onOpenAdd = flow.onOpenAddSite,
                        onOpenEditor = flow.onOpenSiteEditor,
                        onSiteInputChange = flow.onSiteInputChange,
                        onSelectTarget = flow.onSelectSiteTarget,
                        onConfirmShared = flow.onConfirmSharedSite,
                        onSave = flow.onSaveSite,
                        onRemove = flow.onRemoveSite,
                        onOpenImport = flow.onOpenSiteImport,
                        onImportTextChange = flow.onSiteImportTextChange,
                        onConfirmImport = flow.onConfirmSiteImport,
                        onConfirmImportShared = flow.onConfirmSiteImportShared,
                        onUndo = flow.onUndoSiteImport,
                    )
                }
            }
        }
    }
    if (state.configDialogVisible) {
        ConfigLinkDialog(
            state = state,
            onDismiss = flow.onCloseConfigDialog,
            onLinkChange = flow.onConfigLinkChange,
            onNameChange = flow.onConfigNameChange,
            onSubmit = flow.onSubmitConfigRoute,
            onConfirmInsecure = flow.onConfirmInsecureConfig,
            onQrResult = flow.onConfigQrResult,
        )
    }
    if (state.configEditDialogId != null) {
        QuietDialog(
            title = "Edit config route",
            onDismiss = flow.onCloseConfigEditor,
            modifier = Modifier.testTag("vpn_config_edit_dialog"),
            actions = {
                PillButton(text = "Cancel", onClick = flow.onCloseConfigEditor, testTag = "vpn_config_edit_cancel")
                PillButton(text = "Save", onClick = flow.onSaveConfigRename, style = PillStyle.Active, testTag = "vpn_config_edit_save")
            },
        ) {
            QuietTextField(
                value = state.configEditName,
                onValueChange = flow.onConfigEditNameChange,
                placeholder = "Route name",
                error = state.configEditError,
                testTag = "vpn_config_edit_name",
            )
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PillButton(
                    text = "Replace config",
                    onClick = { flow.onOpenConfigReplace(state.configEditDialogId.orEmpty()) },
                    testTag = "vpn_config_edit_replace",
                )
                PillButton(
                    text = "Remove",
                    onClick = { onRemoveRoute(state.configEditDialogId.orEmpty()); flow.onCloseConfigEditor() },
                    style = PillStyle.Signal,
                    testTag = "vpn_config_edit_remove",
                )
            }
        }
    }
    if (state.subscriptionsVisible || state.subscriptionAddVisible || state.subscriptionPageId != null) {
        Dialog(
            onDismissRequest = flow.onSubscriptionsBack,
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
        ) {
            Surface(
                modifier = Modifier.fillMaxSize().testTag("vpn_subscriptions_modal"),
                color = LocalTaildotsColors.current.canvas,
                contentColor = LocalTaildotsColors.current.text,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .statusBarsPadding()
                        .navigationBarsPadding()
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                ) {
                    SubscriptionFlow(
                        state = state,
                        onBack = flow.onSubscriptionsBack,
                        onOpenAdd = flow.onOpenSubscriptionAdd,
                        onNameChange = flow.onSubscriptionNameChange,
                        onUrlChange = flow.onSubscriptionUrlChange,
                        onSubmit = flow.onSubmitSubscription,
                        onOpenPage = flow.onOpenSubscriptionPage,
                        onRefresh = flow.onRefreshSubscription,
                        onConfirmInsecure = flow.onConfirmSubscriptionInsecure,
                        onRemove = flow.onRemoveSubscription,
                        onToggleEntry = flow.onToggleSubscriptionEntry,
                        onAddSelected = flow.onAddSelectedSubscriptionEntries,
                        onConfirmAddSelected = flow.onConfirmAddSelectedInsecure,
                    )
                }
            }
        }
    }
    if (state.configInsecurePending) {
        QuietDialog(
            title = "Import insecure config?",
            onDismiss = flow.onCloseConfigDialog,
            modifier = Modifier.testTag("vpn_config_insecure_dialog"),
            actions = {
                PillButton(text = "Cancel", onClick = flow.onCloseConfigDialog, testTag = "vpn_config_insecure_cancel")
                PillButton(text = "Import anyway", onClick = flow.onConfirmInsecureConfig, style = PillStyle.Signal, testTag = "vpn_config_insecure_confirm")
            },
        ) {
            Text(
                text = state.configInsecureWarning ?: "This config turns off certificate checks.",
                style = TaildotsStyles.bodySmall,
                color = LocalTaildotsColors.current.muted,
            )
        }
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("vpn_screen"),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            PillButton(
                text = "Back",
                onClick = onBack,
                icon = R.drawable.ic_back,
                testTag = "vpn_back",
            )
            DotMatrixTitle(
                text = "VPN",
                modifier = Modifier.weight(1f),
            )
        }
        Spacer(Modifier.height(20.dp))

        if (state.loading) {
            LoadingState(label = "Loading VPN settings", testTag = "vpn_loading")
            return@Column
        }

        val statusLabel = statusLabel(state.phase)
        QuietCard(contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp, vertical = 14.dp)) {
            Column {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_vpn),
                        contentDescription = null,
                        tint = colors.text,
                        modifier = Modifier
                            .size(52.dp)
                            .testTag("vpn_status_icon"),
                    )
                    Text(
                        text = statusLabel,
                        style = TaildotsStyles.title,
                        color = colors.text,
                        modifier = Modifier.testTag("vpn_status_label"),
                    )
                }
                Spacer(Modifier.height(10.dp))
                Hairline()
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Active profile: ${state.activeProfileName}",
                        style = TaildotsStyles.bodySmall,
                        color = colors.text,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("vpn_active_profile"),
                    )
                    Column(
                        horizontalAlignment = Alignment.End,
                        modifier = Modifier
                            .clickable { flow.onOpenProtection() }
                            .padding(horizontal = 4.dp, vertical = 2.dp)
                            .testTag("vpn_protection_entry"),
                    ) {
                        Text(
                            text = "Protection",
                            style = TaildotsStyles.label,
                            color = colors.text,
                        )
                        Text(
                            text = state.filterSummary,
                            style = TaildotsStyles.bodySmall,
                            color = colors.muted,
                            modifier = Modifier.testTag("vpn_protection_summary"),
                        )
                    }
                    IconPillButton(
                        icon = R.drawable.ic_settings,
                        contentDescription = "Profiles",
                        onClick = { profilesDialogVisible = true },
                        testTag = "vpn_profile_settings",
                    )
                }
                Spacer(Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "DEFAULT ROUTE",
                            style = TaildotsStyles.label,
                            color = colors.muted,
                        )
                        Text(
                            text = state.defaultRouteLabel,
                            style = TaildotsStyles.meta,
                            color = colors.text,
                            modifier = Modifier.testTag("vpn_default_route_value"),
                        )
                    }
                    PillButton(
                        text = "Default route",
                        onClick = onOpenDefaultPicker,
                        testTag = "vpn_default_route",
                    )
                }
                if (state.alwaysOn || state.lockdown) {
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (state.alwaysOn) FlagBadge("ALWAYS-ON", "vpn_always_on")
                        if (state.lockdown) FlagBadge("LOCKDOWN", "vpn_lockdown")
                    }
                }
                Spacer(Modifier.height(12.dp))
                ConnectionControls(
                    state = state,
                    onConnect = onConnect,
                    onDisconnect = onDisconnect,
                    onOpenPausePicker = onOpenPausePicker,
                    onResume = onResume,
                )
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
            if (state.errorDetail != null && state.errorDetail != bannerError) {
                Spacer(Modifier.height(6.dp))
                ErrorBanner(
                    message = state.errorDetail,
                    testTag = "vpn_error_detail",
                )
            }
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
        if (state.applying) {
            InfoBanner(message = "Applying VPN changes…", testTag = "vpn_applying")
            Spacer(Modifier.height(12.dp))
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PillToggle(
                label = "Routes",
                checked = tab == VpnTab.Routes,
                onCheckedChange = { if (it) tab = VpnTab.Routes },
                modifier = Modifier.weight(1f),
                testTag = "vpn_tab_routes",
            )
            PillToggle(
                label = "Apps",
                checked = tab == VpnTab.Apps,
                onCheckedChange = { if (it) tab = VpnTab.Apps },
                modifier = Modifier.weight(1f),
                testTag = "vpn_tab_apps",
            )
            PillToggle(
                label = "Websites",
                checked = tab == VpnTab.Websites,
                onCheckedChange = { if (it) tab = VpnTab.Websites },
                modifier = Modifier.weight(1f),
                testTag = "vpn_tab_websites",
            )
        }
        Spacer(Modifier.height(16.dp))

        when (tab) {
            VpnTab.Routes -> RoutesSection(
                state = state,
                onOpenAddRoute = onOpenAddRoute,
                onOpenRouteEditor = onOpenRouteEditor,
                onRemoveRoute = onRemoveRoute,
                onOpenProviders = flow.onOpenProviders,
            )
            VpnTab.Apps -> AppsSection(
                state = state,
                onOpenAppsSelector = onOpenAppsSelector,
                onSetBlockLan = flow.onSetBlockLan,
            )
            VpnTab.Websites -> SitesSection(
                state = state,
                onSitesQueryChange = flow.onSitesQueryChange,
                onOpenAddSite = flow.onOpenAddSite,
                onOpenSiteEditor = flow.onOpenSiteEditor,
                onOpenSiteImport = flow.onOpenSiteImport,
                onUndoSiteImport = flow.onUndoSiteImport,
            )
        }
    }

    if (profilesDialogVisible) {
        ProfilesDialog(
            state = state,
            flow = flow,
            onDismiss = { profilesDialogVisible = false },
            onOpenNewProfile = {
                profilesDialogVisible = false
                onOpenNewProfile()
            },
            onSelectProfile = onSelectProfile,
            onOpenRename = { profileId ->
                profilesDialogVisible = false
                onOpenRename(profileId)
            },
            onDeleteProfile = onDeleteProfile,
        )
    }

    if (state.defaultPickerVisible) {
        DefaultRouteDialog(
            state = state,
            onDismiss = onDismissDefaultPicker,
            onChoose = onChooseDefaultRoute,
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
            title = "New profile",
            onDismiss = onDismissNewProfile,
            modifier = Modifier.testTag("vpn_profile_create_dialog"),
            actions = {
                PillButton(
                    text = "Cancel",
                    onClick = onDismissNewProfile,
                    testTag = "vpn_profile_create_cancel",
                )
                PillButton(
                    text = "Create",
                    onClick = onConfirmNewProfile,
                    style = PillStyle.Active,
                    testTag = "vpn_profile_create_save",
                )
            },
        ) {
            Text(
                text = "Starts empty: no default route and no app assignments.",
                style = TaildotsStyles.bodySmall,
                color = colors.muted,
            )
            Spacer(Modifier.height(10.dp))
            QuietTextField(
                value = state.createName,
                onValueChange = onNewProfileNameChange,
                placeholder = "Profile name",
                error = state.createError,
                testTag = "vpn_profile_create_field",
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

    if (state.routeChooserVisible && !state.providerFlowVisible) {
        RouteChooserDialog(
            signedIn = state.tailscaleSignedIn,
            statusUnavailable = state.tailscaleError != null,
            onDismiss = onDismissRouteChooser,
            onChooseTailnet = onChooseTailnet,
            onChooseExit = onChooseExit,
            onChooseWireGuard = onChooseWireGuard,
            onChooseOpenVpn = onChooseOpenVpn,
            onChooseShadowsocks = onChooseShadowsocks,
            onChooseSocks5 = onChooseSocks5,
            onChooseConfig = flow.onOpenConfigDialog,
            onChooseSubscription = { flow.onCloseSubscriptions(); flow.onOpenSubscriptions(); flow.onOpenSubscriptionAdd() },
        )
    }

    if (state.wgDialogVisible) {
        WireGuardDialog(
            state = state,
            editing = state.editRouteId != null,
            onNameChange = onWgNameChange,
            onConfigChange = onWgConfigChange,
            onPickFile = onPickWgFile,
            onDismiss = onDismissWireGuard,
            onConfirm = onConfirmWireGuard,
        )
    }

    if (state.ovpnDialogVisible) {
        OpenVpnDialog(
            state = state,
            editing = state.editRouteId != null,
            onNameChange = onOvpnNameChange,
            onConfigChange = onOvpnConfigChange,
            onUsernameChange = onOvpnUsernameChange,
            onPasswordChange = onOvpnPasswordChange,
            onPickFile = onPickOvpnFile,
            onDismiss = onDismissOpenVpn,
            onConfirm = onConfirmOpenVpn,
        )
    }

    if (state.ssDialogVisible) {
        ShadowsocksDialog(
            state = state,
            editing = state.editRouteId != null,
            onModeChange = onSsModeChange,
            onNameChange = onSsNameChange,
            onLinkChange = onSsLinkChange,
            onServerChange = onSsServerChange,
            onPortChange = onSsPortChange,
            onMethodChange = onSsMethodChange,
            onPasswordChange = onSsPasswordChange,
            onPluginChange = onSsPluginChange,
            onPluginOptsChange = onSsPluginOptsChange,
            onDismiss = onDismissShadowsocks,
            onConfirm = onConfirmShadowsocks,
        )
    }

    if (state.weakDialogVisible) {
        WeakConfirmDialog(
            message = state.weakMessage.orEmpty(),
            onDismiss = onDismissWeakConfirm,
            onConfirm = onConfirmWeakImport,
        )
    }

    if (state.socksDialogVisible) {
        Socks5Dialog(
            state = state,
            editing = state.editRouteId != null,
            onNameChange = onSocksNameChange,
            onPortChange = onSocksPortChange,
            onUsernameChange = onSocksUsernameChange,
            onPasswordChange = onSocksPasswordChange,
            onAllowUdpChange = onSocksAllowUdpChange,
            onOpenPicker = onOpenCompanionPicker,
            onDismiss = onDismissSocks5,
            onConfirm = onConfirmSocks5,
        )
    }

    if (state.socksPickerVisible) {
        CompanionPickerDialog(
            state = state,
            onQueryChange = onCompanionQueryChange,
            onSelect = onSelectCompanionApp,
            onDismiss = onDismissCompanionPicker,
        )
    }

    if (state.tailnetDialogVisible) {
        TailnetDialog(
            name = state.tailnetName,
            error = state.tailnetError,
            editing = state.editRouteId != null,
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
            editing = state.editRouteId != null,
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
}

private enum class VpnTab {
    Routes,
    Apps,
    Websites,
}

@Composable
private fun ProfilesDialog(
    state: VpnUiState,
    flow: VpnFlowActions = VpnFlowActions(),
    onDismiss: () -> Unit,
    onOpenNewProfile: () -> Unit,
    onSelectProfile: (String) -> Unit,
    onOpenRename: (String) -> Unit,
    onDeleteProfile: (String) -> Unit,
) {
    val colors = LocalTaildotsColors.current
    BackHandler(onBack = onDismiss)
    QuietDialog(
        title = "Profiles",
        onDismiss = onDismiss,
        modifier = Modifier.testTag("vpn_profiles_dialog"),
        actions = {
            PillButton(
                text = "Close",
                onClick = onDismiss,
                testTag = "vpn_profiles_close",
            )
        },
    ) {
        if (state.profileNotice != null) {
            InfoBanner(message = state.profileNotice, testTag = "vpn_profile_notice")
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
            text = "New profile",
            onClick = onOpenNewProfile,
            testTag = "vpn_new_profile",
        )
        Spacer(Modifier.height(12.dp))
        PillButton(
            text = "Switch by itself",
            onClick = flow.onOpenNetworkProfiles,
            modifier = Modifier.fillMaxWidth(),
            testTag = "vpn_profiles_network_rules",
        )
    }
}

@Composable
private fun DefaultRouteDialog(
    state: VpnUiState,
    onDismiss: () -> Unit,
    onChoose: (String) -> Unit,
) {
    val colors = LocalTaildotsColors.current
    QuietDialog(
        title = "Default route",
        onDismiss = onDismiss,
        modifier = Modifier.testTag("vpn_default_route_dialog"),
        actions = {
            PillButton(
                text = "Cancel",
                onClick = onDismiss,
                testTag = "vpn_default_route_cancel",
            )
        },
    ) {
        if (state.defaultPickerError != null) {
            ErrorBanner(message = state.defaultPickerError, testTag = "vpn_default_route_error")
            Spacer(Modifier.height(8.dp))
        }
        val current = when (state.defaultRouteLabel) {
            "Not set", "Missing route" -> null
            "Direct" -> DIRECT
            else -> state.routes.firstOrNull { it.name == state.defaultRouteLabel }?.id
        }
        PillButton(
            text = if (current == DIRECT) "Direct (selected)" else "Direct",
            onClick = { onChoose(DIRECT) },
            style = if (current == DIRECT) PillStyle.Active else PillStyle.Idle,
            modifier = Modifier.fillMaxWidth(),
            testTag = "vpn_default_choice_direct",
        )
        Spacer(Modifier.height(8.dp))
        if (state.routes.isEmpty()) {
            Text(
                text = "No routes configured. Add a route in Routes to use it as default.",
                style = TaildotsStyles.bodySmall,
                color = colors.muted,
                modifier = Modifier.testTag("vpn_default_route_empty"),
            )
        } else {
            state.routes.forEach { route ->
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = route.name,
                            style = TaildotsStyles.body,
                            color = colors.text,
                        )
                        val detail = listOfNotNull(
                            route.badge,
                            route.unavailableReason ?: route.detail ?: route.exitNodeName,
                        ).filter { it.isNotBlank() }.joinToString(" · ")
                        if (detail.isNotBlank()) {
                            Text(
                                text = detail,
                                style = TaildotsStyles.bodySmall,
                                color = if (route.unavailableReason != null) colors.signal else colors.muted,
                            )
                        }
                    }
                    PillButton(
                        text = if (route.isDefault) "Selected" else "Choose",
                        onClick = { onChoose(route.id) },
                        enabled = !route.isDefault,
                        style = if (route.isDefault) PillStyle.Active else PillStyle.Idle,
                        testTag = "vpn_default_choice_${route.id}",
                    )
                }
            }
        }
    }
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
    onOpenRouteEditor: (String) -> Unit,
    onRemoveRoute: (String) -> Unit,
    onOpenProviders: () -> Unit = {},
    onOpenSubscriptions: () -> Unit = {},
    onOpenRouteVia: (String) -> Unit = {},
) {
    val colors = LocalTaildotsColors.current
    SectionLabel("Routes")
    Spacer(Modifier.height(8.dp))
    PillButton(
        text = "Providers & servers",
        onClick = onOpenProviders,
        modifier = Modifier.fillMaxWidth(),
        testTag = "vpn_providers_entry",
    )
    Spacer(Modifier.height(6.dp))
    PillButton(
        text = "Subscriptions" + if (state.subscriptionRows.isNotEmpty()) " (${state.subscriptionRows.size})" else "",
        onClick = onOpenSubscriptions,
        modifier = Modifier.fillMaxWidth(),
        testTag = "vpn_subscriptions_entry",
    )
    if (state.providerRows.any { it.signedIn }) {
        Spacer(Modifier.height(6.dp))
        Text(
            text = state.providerRows.filter { it.signedIn }.joinToString(", ") { "${it.name} (${it.routeCount})" },
            style = TaildotsStyles.bodySmall,
            color = colors.muted,
            modifier = Modifier.testTag("vpn_providers_summary"),
        )
    }
    Spacer(Modifier.height(8.dp))
    Spacer(Modifier.height(8.dp))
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
                "Tailscale status is unavailable."
            } else {
                "Tailscale sign-in required."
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
                onEdit = { onOpenRouteEditor(route.id) },
                onRemove = { onRemoveRoute(route.id) },
                onVia = { onOpenRouteVia(route.id) },
            )
            Hairline()
        }
    }
}

@Composable
private fun RouteRow(
    route: VpnRouteRow,
    onEdit: () -> Unit,
    onRemove: () -> Unit,
    onVia: () -> Unit = {},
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
                    modifier = Modifier
                        .padding(start = 8.dp)
                        .testTag("vpn_route_is_default_${route.id}"),
                )
            }
            PillButton(
                text = "Via",
                onClick = onVia,
                enabled = route.kind in setOf(app.taildots.vpn.ROUTE_KIND_WIREGUARD, app.taildots.vpn.ROUTE_KIND_PROVIDER) || route.viaTag != null || route.unavailableReason?.contains("Via") == true,
                testTag = "vpn_route_via_${route.id}",
            )
            Spacer(Modifier.size(6.dp))
            IconPillButton(
                icon = R.drawable.ic_settings,
                contentDescription = "Edit ${route.name}",
                onClick = onEdit,
                testTag = "vpn_route_edit_${route.id}",
            )
        }
        val detail = if (route.kind == ROUTE_KIND_TAILSCALE_EXIT) {
            listOfNotNull(
                route.exitNodeName?.takeIf { it.isNotBlank() },
                route.exitNodeAddress?.takeIf { it.isNotBlank() },
            ).joinToString(" · ")
        } else {
            route.detail.orEmpty()
        }
        if (detail.isNotBlank() || route.viaTag != null) {
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (detail.isNotBlank()) {
                    Text(
                        text = detail,
                        style = TaildotsStyles.bodySmall,
                        color = colors.muted,
                        modifier = Modifier.weight(1f).testTag("vpn_route_detail_${route.id}"),
                    )
                }
                route.viaTag?.let { tag ->
                    Box(
                        modifier = Modifier
                            .padding(start = 6.dp)
                            .border(1.dp, if (route.viaBroken || tag == "?") colors.signal else colors.line, RoundedCornerShape(4.dp))
                            .padding(horizontal = 4.dp, vertical = 1.dp)
                            .semantics {
                                if (route.viaSpoken.isNotEmpty()) contentDescription = route.viaSpoken.trimStart(',', ' ')
                            }
                            .testTag("vpn_route_via_tag_${route.id}"),
                    ) {
                        Text(text = if (route.viaSpoken.endsWith(", one tunnel")) "··" else tag, style = TaildotsStyles.label, color = if (route.viaBroken || tag == "?") colors.signal else colors.muted)
                    }
                }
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
        PillButton(
            text = "Remove",
            onClick = onRemove,
            style = PillStyle.Signal,
            testTag = "vpn_route_remove_${route.id}",
        )
    }
}

@Composable
private fun RouteChooserDialog(
    signedIn: Boolean,
    statusUnavailable: Boolean,
    onDismiss: () -> Unit,
    onChooseTailnet: () -> Unit,
    onChooseExit: () -> Unit,
    onChooseWireGuard: () -> Unit = {},
    onChooseOpenVpn: () -> Unit = {},
    onChooseShadowsocks: () -> Unit = {},
    onChooseSocks5: () -> Unit = {},
    onChooseConfig: () -> Unit = {},
    onChooseSubscription: () -> Unit = {},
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
                    "Tailscale status is unavailable."
                } else {
                    "Sign in to Tailscale in Settings to use these routes."
                },
                style = TaildotsStyles.bodySmall,
                color = colors.muted,
                modifier = Modifier.testTag("vpn_route_chooser_guidance"),
            )
            Spacer(Modifier.height(12.dp))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PillButton(
                text = "Tailnet",
                onClick = onChooseTailnet,
                enabled = signedIn,
                modifier = Modifier.weight(1f),
                testTag = "vpn_route_type_tailnet",
            )
            PillButton(
                text = "Exit node",
                onClick = onChooseExit,
                enabled = signedIn,
                modifier = Modifier.weight(1f),
                testTag = "vpn_route_type_exit",
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PillButton(
                text = "WireGuard",
                onClick = onChooseWireGuard,
                modifier = Modifier.weight(1f),
                testTag = "vpn_route_type_wireguard",
            )
            PillButton(
                text = "OpenVPN",
                onClick = onChooseOpenVpn,
                modifier = Modifier.weight(1f),
                testTag = "vpn_route_type_openvpn",
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PillButton(
                text = "Shadowsocks",
                onClick = onChooseShadowsocks,
                modifier = Modifier.weight(1f),
                testTag = "vpn_route_type_shadowsocks",
            )
            PillButton(
                text = "Phone SOCKS5 proxy",
                onClick = onChooseSocks5,
                modifier = Modifier.weight(1f),
                testTag = "vpn_route_type_socks5",
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PillButton(
                text = "Config link / QR",
                onClick = onChooseConfig,
                modifier = Modifier.weight(1f),
                testTag = "vpn_route_type_config",
            )
            PillButton(
                text = "Subscription URL",
                onClick = onChooseSubscription,
                modifier = Modifier.weight(1f),
                testTag = "vpn_route_type_subscription",
            )
        }
    }
}

@Composable
private fun TailnetDialog(
    name: String,
    error: String?,
    editing: Boolean,
    onNameChange: (String) -> Unit,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val colors = LocalTaildotsColors.current
    QuietDialog(
        title = if (editing) "Edit Tailnet route" else "Add Tailnet route",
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
    editing: Boolean,
    onNameChange: (String) -> Unit,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val colors = LocalTaildotsColors.current
    QuietDialog(
        title = if (editing) "Edit exit node route" else "Add exit node route",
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
    }
}

@Composable
private fun WireGuardDialog(
    state: VpnUiState,
    editing: Boolean,
    onNameChange: (String) -> Unit,
    onConfigChange: (String) -> Unit,
    onPickFile: () -> Unit,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val colors = LocalTaildotsColors.current
    QuietDialog(
        title = if (editing) "Edit WireGuard route" else "Add WireGuard route",
        onDismiss = onDismiss,
        modifier = Modifier.testTag("vpn_wireguard_dialog"),
        actions = {
            PillButton(
                text = "Cancel",
                onClick = onDismiss,
                testTag = "vpn_wireguard_cancel",
            )
            PillButton(
                text = "Save",
                onClick = onConfirm,
                style = PillStyle.Active,
                testTag = "vpn_wireguard_save",
            )
        },
    ) {
        QuietTextField(
            value = state.wgName,
            onValueChange = onNameChange,
            placeholder = "Route name",
            error = state.wgNameError,
            testTag = "vpn_wireguard_name_field",
        )
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PillButton(
                text = if (state.wgReading) "Reading…" else "Choose file",
                onClick = onPickFile,
                enabled = !state.wgReading,
                testTag = "vpn_wireguard_choose_file",
            )
        }
        Spacer(Modifier.height(12.dp))

        QuietTextField(
            value = state.wgConfig,
            onValueChange = onConfigChange,
            placeholder = "WireGuard .conf",
            singleLine = false,
            minLines = 4,
            maxLines = 8,
            error = state.wgConfigError,
            testTag = "vpn_wireguard_config_field",
        )
        if (state.wgError != null) {
            Spacer(Modifier.height(8.dp))
            ErrorBanner(message = state.wgError, testTag = "vpn_wireguard_error")
        }
    }
}

@Composable
private fun OpenVpnDialog(
    state: VpnUiState,
    editing: Boolean,
    onNameChange: (String) -> Unit,
    onConfigChange: (String) -> Unit,
    onUsernameChange: (String) -> Unit,
    onPasswordChange: (String) -> Unit,
    onPickFile: () -> Unit,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val colors = LocalTaildotsColors.current
    QuietDialog(
        title = if (editing) "Edit OpenVPN route" else "Add OpenVPN route",
        onDismiss = onDismiss,
        modifier = Modifier.testTag("vpn_openvpn_dialog"),
        actions = {
            PillButton(
                text = "Cancel",
                onClick = onDismiss,
                testTag = "vpn_openvpn_cancel",
            )
            PillButton(
                text = "Save",
                onClick = onConfirm,
                style = PillStyle.Active,
                testTag = "vpn_openvpn_save",
            )
        },
    ) {
        QuietTextField(
            value = state.ovpnName,
            onValueChange = onNameChange,
            placeholder = "Route name",
            error = state.ovpnNameError,
            testTag = "vpn_openvpn_name_field",
        )
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PillButton(
                text = if (state.ovpnReading) "Reading…" else "Choose file",
                onClick = onPickFile,
                enabled = !state.ovpnReading,
                testTag = "vpn_openvpn_choose_file",
            )
        }
        Spacer(Modifier.height(12.dp))

        QuietTextField(
            value = state.ovpnConfig,
            onValueChange = onConfigChange,
            placeholder = "OpenVPN .ovpn",
            singleLine = false,
            minLines = 4,
            maxLines = 8,
            error = state.ovpnConfigError,
            testTag = "vpn_openvpn_config_field",
        )
        Spacer(Modifier.height(12.dp))
        QuietTextField(
            value = state.ovpnUsername,
            onValueChange = onUsernameChange,
            placeholder = "Username (if the profile needs login)",
            testTag = "vpn_openvpn_username_field",
        )
        Spacer(Modifier.height(8.dp))
        QuietTextField(
            value = state.ovpnPassword,
            onValueChange = onPasswordChange,
            placeholder = "Password (if the profile needs login)",
            visualTransformation = PasswordVisualTransformation(),
            testTag = "vpn_openvpn_password_field",
        )
        if (state.ovpnError != null) {
            Spacer(Modifier.height(8.dp))
            ErrorBanner(message = state.ovpnError, testTag = "vpn_openvpn_error")
        }
    }
}

@Composable
private fun ShadowsocksDialog(
    state: VpnUiState,
    editing: Boolean,
    onModeChange: (Boolean) -> Unit,
    onNameChange: (String) -> Unit,
    onLinkChange: (String) -> Unit,
    onServerChange: (String) -> Unit,
    onPortChange: (String) -> Unit,
    onMethodChange: (String) -> Unit,
    onPasswordChange: (String) -> Unit,
    onPluginChange: (String) -> Unit,
    onPluginOptsChange: (String) -> Unit,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val colors = LocalTaildotsColors.current
    QuietDialog(
        title = if (editing) "Edit Shadowsocks route" else "Add Shadowsocks route",
        onDismiss = onDismiss,
        modifier = Modifier.testTag("vpn_shadowsocks_dialog"),
        actions = {
            PillButton(
                text = "Cancel",
                onClick = onDismiss,
                testTag = "vpn_shadowsocks_cancel",
            )
            PillButton(
                text = "Save",
                onClick = onConfirm,
                style = PillStyle.Active,
                testTag = "vpn_shadowsocks_save",
            )
        },
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PillButton(
                text = "Link",
                onClick = { onModeChange(true) },
                style = if (state.ssModeLink) PillStyle.Active else PillStyle.Idle,
                testTag = "vpn_shadowsocks_mode_link",
            )
            PillButton(
                text = "Manual",
                onClick = { onModeChange(false) },
                style = if (!state.ssModeLink) PillStyle.Active else PillStyle.Idle,
                testTag = "vpn_shadowsocks_mode_manual",
            )
        }
        Spacer(Modifier.height(12.dp))
        QuietTextField(
            value = state.ssName,
            onValueChange = onNameChange,
            placeholder = "Route name",
            error = state.ssNameError,
            testTag = "vpn_shadowsocks_name_field",
        )
        Spacer(Modifier.height(12.dp))
        if (state.ssModeLink) {
            QuietTextField(
                value = state.ssLink,
                onValueChange = onLinkChange,
                placeholder = "ss:// link",
                error = state.ssLinkError,
                testTag = "vpn_shadowsocks_link_field",
            )
        } else {
            QuietTextField(
                value = state.ssServer,
                onValueChange = onServerChange,
                placeholder = "Server host",
                testTag = "vpn_shadowsocks_server_field",
            )
            Spacer(Modifier.height(8.dp))
            QuietTextField(
                value = state.ssPort,
                onValueChange = onPortChange,
                placeholder = "Port",
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                    keyboardType = androidx.compose.ui.text.input.KeyboardType.Number,
                ),
                testTag = "vpn_shadowsocks_port_field",
            )
            Spacer(Modifier.height(12.dp))
            Text(text = "Method", style = TaildotsStyles.label, color = colors.muted)
            Spacer(Modifier.height(4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("aes-256-gcm", "chacha20-ietf-poly1305", "aes-256-cfb").forEach { method ->
                    PillButton(
                        text = method,
                        onClick = { onMethodChange(method) },
                        style = if (state.ssMethod == method) PillStyle.Active else PillStyle.Idle,
                        testTag = "vpn_shadowsocks_method_$method",
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            QuietTextField(
                value = state.ssPassword,
                onValueChange = onPasswordChange,
                placeholder = "Password",
                visualTransformation = PasswordVisualTransformation(),
                testTag = "vpn_shadowsocks_password_field",
            )
            Spacer(Modifier.height(12.dp))
            Text(text = "Plugin", style = TaildotsStyles.label, color = colors.muted)
            Spacer(Modifier.height(4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("" to "None", "obfs-local" to "obfs-local", "v2ray-plugin" to "v2ray-plugin").forEach { (value, label) ->
                    PillButton(
                        text = label,
                        onClick = { onPluginChange(value) },
                        style = if (state.ssPlugin == value) PillStyle.Active else PillStyle.Idle,
                        testTag = "vpn_shadowsocks_plugin_${value.ifEmpty { "none" }}",
                    )
                }
            }
            if (state.ssPlugin.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                QuietTextField(
                    value = state.ssPluginOpts,
                    onValueChange = onPluginOptsChange,
                    placeholder = "Plugin options",
                    testTag = "vpn_shadowsocks_plugin_opts_field",
                )
            }
        }
        if (state.ssError != null) {
            Spacer(Modifier.height(8.dp))
            ErrorBanner(message = state.ssError, testTag = "vpn_shadowsocks_error")
        }
    }
}

@Composable
private fun WeakConfirmDialog(
    message: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    QuietDialog(
        title = "Import weak config?",
        onDismiss = onDismiss,
        modifier = Modifier.testTag("vpn_weak_confirm_dialog"),
        actions = {
            PillButton(
                text = "Cancel",
                onClick = onDismiss,
                testTag = "vpn_weak_confirm_cancel",
            )
            PillButton(
                text = "Import anyway",
                onClick = onConfirm,
                style = PillStyle.Signal,
                testTag = "vpn_weak_confirm_import",
            )
        },
    ) {
        Text(
            text = message,
            style = TaildotsStyles.bodySmall,
            color = LocalTaildotsColors.current.text,
            modifier = Modifier.testTag("vpn_weak_confirm_message"),
        )
    }
}

@Composable
private fun Socks5Dialog(
    state: VpnUiState,
    editing: Boolean,
    onNameChange: (String) -> Unit,
    onPortChange: (String) -> Unit,
    onUsernameChange: (String) -> Unit,
    onPasswordChange: (String) -> Unit,
    onAllowUdpChange: (Boolean) -> Unit,
    onOpenPicker: () -> Unit,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val colors = LocalTaildotsColors.current
    QuietDialog(
        title = if (editing) "Edit phone SOCKS5 proxy" else "Add phone SOCKS5 proxy",
        onDismiss = onDismiss,
        modifier = Modifier.testTag("vpn_socks5_dialog"),
        actions = {
            PillButton(
                text = "Cancel",
                onClick = onDismiss,
                testTag = "vpn_socks5_cancel",
            )
            PillButton(
                text = "Save",
                onClick = onConfirm,
                style = PillStyle.Active,
                testTag = "vpn_socks5_save",
            )
        },
    ) {
        QuietTextField(
            value = state.socksName,
            onValueChange = onNameChange,
            placeholder = "Route name",
            error = state.socksNameError,
            testTag = "vpn_socks5_name_field",
        )
        Spacer(Modifier.height(12.dp))
        Text(text = "Companion app", style = TaildotsStyles.label, color = colors.muted)
        Spacer(Modifier.height(4.dp))
        if (state.socksSelectedPackage != null) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.testTag("vpn_socks5_selected_app"),
            ) {
                if (state.socksSelectedIcon != null) {
                    Image(
                        bitmap = state.socksSelectedIcon.asImageBitmap(),
                        contentDescription = null,
                        modifier = Modifier.size(28.dp),
                    )
                    Spacer(Modifier.size(8.dp))
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = state.socksSelectedLabel ?: state.socksSelectedPackage,
                        style = TaildotsStyles.body,
                        color = colors.text,
                    )
                    Text(
                        text = state.socksSelectedPackage,
                        style = TaildotsStyles.bodySmall,
                        color = colors.muted,
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
        }
        PillButton(
            text = if (state.socksSelectedPackage == null) "Choose app" else "Change app",
            onClick = onOpenPicker,
            testTag = "vpn_socks5_choose_app",
        )
        Spacer(Modifier.height(12.dp))
        Text(
            text = "Host 127.0.0.1 (fixed)",
            style = TaildotsStyles.bodySmall,
            color = colors.muted,
            modifier = Modifier.testTag("vpn_socks5_host_label"),
        )
        Spacer(Modifier.height(8.dp))
        QuietTextField(
            value = state.socksPort,
            onValueChange = onPortChange,
            placeholder = "Port",
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                keyboardType = androidx.compose.ui.text.input.KeyboardType.Number,
            ),
            testTag = "vpn_socks5_port_field",
        )
        Spacer(Modifier.height(8.dp))
        QuietTextField(
            value = state.socksUsername,
            onValueChange = onUsernameChange,
            placeholder = "Username (optional)",
            testTag = "vpn_socks5_username_field",
        )
        Spacer(Modifier.height(8.dp))
        QuietTextField(
            value = state.socksPassword,
            onValueChange = onPasswordChange,
            placeholder = "Password (optional)",
            visualTransformation = PasswordVisualTransformation(),
            testTag = "vpn_socks5_password_field",
        )
        Spacer(Modifier.height(12.dp))
        PillToggle(
            label = "Carry app UDP through proxy",
            checked = state.socksAllowUdp,
            onCheckedChange = onAllowUdpChange,
            testTag = "vpn_socks5_udp_toggle",
        )
        if (state.socksError != null) {
            Spacer(Modifier.height(8.dp))
            ErrorBanner(message = state.socksError, testTag = "vpn_socks5_error")
        }
    }
}

@Composable
private fun CompanionPickerDialog(
    state: VpnUiState,
    onQueryChange: (String) -> Unit,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LocalTaildotsColors.current
    val query = state.socksPickerQuery.trim()
    val filtered = if (query.isEmpty()) {
        state.socksPickerApps
    } else {
        state.socksPickerApps.filter { app ->
            app.label.contains(query, ignoreCase = true) || app.packageName.contains(query, ignoreCase = true)
        }
    }
    QuietDialog(
        title = "Choose proxy app",
        onDismiss = onDismiss,
        modifier = Modifier.testTag("vpn_socks5_picker"),
        actions = {
            PillButton(
                text = "Cancel",
                onClick = onDismiss,
                testTag = "vpn_socks5_picker_cancel",
            )
        },
    ) {
        if (state.socksPickerLoading) {
            LoadingState(
                label = "Loading installed apps",
                testTag = "vpn_socks5_picker_loading",
            )
        } else {
            if (state.socksPickerError != null) {
                ErrorBanner(
                    message = state.socksPickerError,
                    testTag = "vpn_socks5_picker_error",
                )
                Spacer(Modifier.height(8.dp))
            }
            QuietTextField(
                value = state.socksPickerQuery,
                onValueChange = onQueryChange,
                placeholder = "Search apps",
                testTag = "vpn_socks5_picker_search",
            )
            Spacer(Modifier.height(8.dp))
            if (filtered.isEmpty()) {
                EmptyState(
                    title = if (state.socksPickerApps.isEmpty()) "No selectable app found" else "No matching app",
                    body = "Install or update a loopback proxy app, then open this picker again.",
                    testTag = "vpn_socks5_picker_empty",
                )
            } else {
                filtered.forEach { app ->
                    CompanionAppRow(
                        app = app,
                        selected = app.packageName == state.socksSelectedPackage,
                        onSelect = { onSelect(app.packageName) },
                    )
                    Hairline()
                }
            }
        }
    }
}

@Composable
private fun CompanionAppRow(
    app: VpnCompanionRow,
    selected: Boolean,
    onSelect: () -> Unit,
) {
    val colors = LocalTaildotsColors.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("vpn_socks5_app_${app.packageName}")
            .padding(vertical = 8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (app.icon != null) {
                Image(
                    bitmap = app.icon.asImageBitmap(),
                    contentDescription = null,
                    modifier = Modifier.size(32.dp),
                )
                Spacer(Modifier.size(10.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(text = app.label, style = TaildotsStyles.body, color = colors.text)
                Text(text = app.packageName, style = TaildotsStyles.bodySmall, color = colors.muted)
            }
            if (selected) {
                Text(
                    text = "SELECTED",
                    style = TaildotsStyles.label,
                    color = colors.muted,
                    modifier = Modifier.testTag("vpn_socks5_app_selected_${app.packageName}"),
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        PillButton(
            text = if (selected) "Selected" else "Select",
            onClick = onSelect,
            testTag = "vpn_socks5_app_select_${app.packageName}",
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

private fun formatRemaining(ms: Long): String {
    val seconds = (ms.coerceAtLeast(0L)) / 1000L
    val minutes = seconds / 60L
    val rest = seconds % 60L
    return if (minutes > 0) "${minutes}m ${rest}s" else "${rest}s"
}

@Composable
private fun AppsSection(
    state: VpnUiState,
    onOpenAppsSelector: () -> Unit,
    onSetBlockLan: (Boolean) -> Unit = {},
) {
    val colors = LocalTaildotsColors.current
    SectionLabel("Apps")
    Spacer(Modifier.height(8.dp))
    if (state.appBlockedCount > 0) {
        Text(
            text = "${state.appBlockedCount} blocked app${if (state.appBlockedCount == 1) "" else "s"} · Block has no effect while paused or off",
            style = TaildotsStyles.bodySmall,
            color = colors.muted,
            modifier = Modifier.testTag("vpn_apps_block_summary"),
        )
        Spacer(Modifier.height(6.dp))
        PillToggle(
            label = "Block the local network too",
            checked = state.blockLan,
            onCheckedChange = onSetBlockLan,
            modifier = Modifier.fillMaxWidth(),
            testTag = "vpn_apps_block_lan",
        )
        Text(
            text = if (state.blockLan) {
                "Blocked apps cannot reach devices on Wi-Fi either. While an app is blocked the local network goes through taildots, so casting or printing may not find devices."
            } else {
                "The local network stays outside taildots. A blocked app cannot reach the internet but can reach devices on Wi-Fi."
            },
            style = TaildotsStyles.bodySmall,
            color = colors.muted,
            modifier = Modifier.testTag("vpn_apps_block_lan_desc"),
        )
        Spacer(Modifier.height(8.dp))
    }
    if (state.appGroups.isEmpty() && state.appNotInstalledCount == 0) {
        EmptyState(
            title = "No apps assigned",
            body = "Assign installed apps to Direct or a route, or leave them following the profile default.",
            testTag = "vpn_apps_empty",
        )
    } else {
        state.appGroups.forEach { group ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("vpn_apps_group_${group.routeId}")
                    .padding(vertical = 8.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    RouteBadge(group.badge, "vpn_apps_group_badge_${group.routeId}")
                    Spacer(Modifier.size(8.dp))
                    Text(
                        text = group.label,
                        style = TaildotsStyles.body,
                        color = colors.text,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = "${group.packages.size}",
                        style = TaildotsStyles.meta,
                        color = colors.muted,
                        modifier = Modifier.testTag("vpn_apps_group_count_${group.routeId}"),
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = group.packages.joinToString(", "),
                    style = TaildotsStyles.bodySmall,
                    color = colors.muted,
                    modifier = Modifier.testTag("vpn_apps_group_packages_${group.routeId}"),
                )
            }
            Hairline()
        }
    }
    Spacer(Modifier.height(8.dp))
    Text(
        text = "${state.followDefaultCount} apps follow default",
        style = TaildotsStyles.bodySmall,
        color = colors.muted,
        modifier = Modifier.testTag("vpn_apps_follow_default"),
    )
    if (state.appStaleCount > 0 || state.appMissingCount > 0) {
        Spacer(Modifier.height(8.dp))
        ErrorBanner(
            message = buildString {
                append("${state.appStaleCount + state.appMissingCount} assigned app(s) need review")
                if (state.appStaleLabels.isNotEmpty()) append(": ${state.appStaleLabels.joinToString(", ")}")
                append(". The VPN fails closed until this is fixed.")
            },
            testTag = "vpn_apps_review_warning",
        )
        Spacer(Modifier.height(8.dp))
        PillButton(
            text = "Review apps",
            onClick = onOpenAppsSelector,
            testTag = "vpn_apps_review_action",
        )
    }
    if (state.appNotInstalledCount > 0) {
        Spacer(Modifier.height(8.dp))
        InfoBanner(
            message = "${state.appNotInstalledCount} assigned app(s) not installed: ${state.appNotInstalledLabels.joinToString(", ")}. They stay inactive until reinstalled.",
            testTag = "vpn_apps_not_installed_warning",
        )
        Spacer(Modifier.height(8.dp))
        PillButton(
            text = "Review apps",
            onClick = onOpenAppsSelector,
            testTag = "vpn_apps_not_installed_action",
        )
    }
    if (state.lockdown && state.appGroups.any { it.routeId == DIRECT }) {
        Spacer(Modifier.height(8.dp))
        InfoBanner(
            message = "Block connections without VPN is on. Direct apps can't bypass the VPN during lockdown; they stay inside the VPN and use the direct outbound.",
            testTag = "vpn_apps_lockdown_note",
        )
    }
    if (state.appSharedUidNote != null) {
        Spacer(Modifier.height(8.dp))
        InfoBanner(
            message = state.appSharedUidNote,
            testTag = "vpn_apps_shared_uid_note",
        )
    }
    if (state.appsNotice != null) {
        Spacer(Modifier.height(8.dp))
        ErrorBanner(message = state.appsNotice, testTag = "vpn_apps_notice")
    }
    Spacer(Modifier.height(12.dp))
    PillButton(
        text = "Manage apps",
        onClick = onOpenAppsSelector,
        testTag = "vpn_manage_apps",
    )
}

@Composable
private fun RouteBadge(text: String, testTag: String) {
    val colors = LocalTaildotsColors.current
    Box(
        modifier = Modifier
            .testTag(testTag)
            .border(1.dp, colors.line, RoundedCornerShape(4.dp))
            .padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        Text(text = text, style = TaildotsStyles.label, color = colors.text)
    }
}

@Composable
private fun AppsSelectorModal(
    state: VpnUiState,
    onDismiss: () -> Unit,
    onQueryChange: (String) -> Unit,
    onClearQuery: () -> Unit,
    onToggleSystem: () -> Unit,
    onRetry: () -> Unit,
    onOpenChoice: (String) -> Unit,
    onRemoveNotInstalled: (String) -> Unit,
    onResetApp: (String) -> Unit,
    onEnterBulk: () -> Unit,
    onExitBulk: () -> Unit,
    onToggleSelected: (String) -> Unit,
    onSelectAllVisible: () -> Unit,
    onClearSelection: () -> Unit,
    onApplyBulk: (String?) -> Unit,
) {
    val colors = LocalTaildotsColors.current
    val query = state.appsQuery.trim()
    val visible = state.appsRows.filter { row ->
        val shown = row.installed && (state.appsShowSystem || !row.system || row.assignment != null)
        val matches = query.isEmpty() ||
            row.label.contains(query, ignoreCase = true) ||
            row.packageName.contains(query, ignoreCase = true)
        shown && matches
    }
    val notInstalledRows = state.appsRows.filter { !it.installed }
    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("vpn_apps_selector"),
    ) {
        item(key = "header") {
            Column {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    PillButton(
                        text = "Back",
                        onClick = onDismiss,
                        icon = R.drawable.ic_back,
                        testTag = "vpn_apps_back",
                    )
                    DotMatrixTitle(
                        text = "Apps",
                        modifier = Modifier.weight(1f),
                    )
                    if (!state.appsLoading && state.appsError == null && state.appsRows.any { it.installed }) {
                        if (state.appsBulkMode) {
                            PillButton(
                                text = "Done",
                                onClick = onExitBulk,
                                enabled = !state.appsApplying,
                                testTag = "vpn_apps_bulk_done",
                            )
                        } else {
                            PillButton(
                                text = "Select",
                                onClick = onEnterBulk,
                                testTag = "vpn_apps_select",
                            )
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
            }
        }
        if (state.appsLoading) {
            item(key = "loading") {
                LoadingState(label = "Loading installed apps", testTag = "vpn_apps_loading")
            }
            return@LazyColumn
        }
        if (state.appsError != null) {
            item(key = "error") {
                Column {
                    ErrorBanner(message = state.appsError, testTag = "vpn_apps_error")
                    Spacer(Modifier.height(8.dp))
                    PillButton(text = "Try again", onClick = onRetry, testTag = "vpn_apps_retry")
                }
            }
        }
        if (state.appsRows.none { it.installed }) {
            item(key = "empty_installed") {
                EmptyState(
                    title = "No installed apps",
                    body = "Apps installed on this phone will appear here for routing.",
                    testTag = "vpn_apps_installed_empty",
                )
            }
        } else {
            item(key = "controls") {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(modifier = Modifier.weight(1f)) {
                            QuietTextField(
                                value = state.appsQuery,
                                onValueChange = onQueryChange,
                                placeholder = "Search apps",
                                testTag = "vpn_apps_search",
                            )
                        }
                        if (state.appsQuery.isNotEmpty()) {
                            Spacer(Modifier.size(8.dp))
                            PillButton(
                                text = "Clear",
                                onClick = onClearQuery,
                                testTag = "vpn_apps_search_clear",
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        PillButton(
                            text = if (state.appsShowSystem) "Hide" else "Show system apps",
                            onClick = onToggleSystem,
                            testTag = "vpn_apps_system_toggle",
                        )
                        Spacer(Modifier.size(10.dp))
                        Text(
                            text = "${state.appsSystemCount} system apps",
                            style = TaildotsStyles.bodySmall,
                            color = colors.muted,
                            modifier = Modifier.testTag("vpn_apps_system_count"),
                        )
                    }
                    if (state.appsNotice != null) {
                        Spacer(Modifier.height(8.dp))
                        ErrorBanner(message = state.appsNotice, testTag = "vpn_apps_notice")
                    }
                    if (state.lockdown && state.appsRows.any { it.assignment == DIRECT && it.installed }) {
                        Spacer(Modifier.height(8.dp))
                        InfoBanner(
                            message = "Block connections without VPN is on. Direct apps can't bypass the VPN during lockdown; they stay inside the VPN and use the direct outbound.",
                            testTag = "vpn_apps_selector_lockdown_note",
                        )
                    }
                    if (state.appSharedUidNote != null) {
                        Spacer(Modifier.height(8.dp))
                        InfoBanner(
                            message = state.appSharedUidNote,
                            testTag = "vpn_apps_selector_shared_note",
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    if (state.appsBulkMode) {
                        BulkActionBar(
                            state = state,
                            onApply = onApplyBulk,
                            onClearSelection = onClearSelection,
                        )
                        Spacer(Modifier.height(8.dp))
                    }
                }
            }
            if (visible.isEmpty()) {
                item(key = "no_match") {
                    Column {
                        EmptyState(
                            title = "No apps match",
                            body = if (query.isEmpty()) {
                                "No installed apps are visible with the current filter."
                            } else {
                                "No app label or package matches \"$query\"."
                            },
                            testTag = "vpn_apps_no_match",
                        )
                        if (query.isNotEmpty()) {
                            PillButton(
                                text = "Clear search",
                                onClick = onClearQuery,
                                testTag = "vpn_apps_no_match_clear",
                            )
                        }
                    }
                }
            } else {
                if (state.appsBulkMode) {
                    item(key = "bulk_select_all") {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            PillButton(
                                text = "Select all",
                                onClick = onSelectAllVisible,
                                enabled = !state.appsApplying,
                                testTag = "vpn_apps_select_all",
                            )
                            Text(
                                text = "${state.appsSelected.size} selected",
                                style = TaildotsStyles.bodySmall,
                                color = colors.muted,
                                modifier = Modifier
                                    .align(Alignment.CenterVertically)
                                    .testTag("vpn_apps_selected_count"),
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                    }
                }
                items(visible, key = { it.packageName }) { row ->
                    Column {
                        AppSelectorRow(
                            row = row,
                            bulkMode = state.appsBulkMode,
                            selected = row.packageName in state.appsSelected,
                            applying = state.appsApplying,
                            onClick = { onOpenChoice(row.packageName) },
                            onToggleSelected = { onToggleSelected(row.packageName) },
                            onReset = { onResetApp(row.packageName) },
                        )
                        Hairline()
                    }
                }
            }
        }
        if (notInstalledRows.isNotEmpty()) {
            item(key = "not_installed_header") {
                Column {
                    Spacer(Modifier.height(16.dp))
                    SectionLabel("Not installed")
                    Spacer(Modifier.height(4.dp))
                }
            }
            items(notInstalledRows, key = { "ni_" + it.packageName }) { row ->
                Column {
                    NotInstalledRow(
                        row = row,
                        applying = state.appsApplying,
                        onRemove = { onRemoveNotInstalled(row.packageName) },
                    )
                    Hairline()
                }
            }
        }
    }
}

@Composable
private fun AppSelectorRow(
    row: VpnAppRow,
    bulkMode: Boolean,
    selected: Boolean,
    applying: Boolean,
    onClick: () -> Unit,
    onToggleSelected: () -> Unit,
    onReset: () -> Unit,
) {
    val colors = LocalTaildotsColors.current
    val interactive = if (bulkMode) {
        Modifier.toggleable(
            value = selected,
            enabled = !applying,
            role = Role.Checkbox,
            onValueChange = { onToggleSelected() },
        )
    } else {
        Modifier.selectable(
            selected = false,
            enabled = !applying,
            role = Role.Button,
            onClick = onClick,
        )
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("vpn_app_row_${row.packageName}")
            .then(interactive)
            .padding(vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (bulkMode) {
                Text(
                    text = if (selected) "[x]" else "[ ]",
                    style = TaildotsStyles.mono,
                    color = if (selected) colors.text else colors.muted,
                    modifier = Modifier.testTag("vpn_app_check_${row.packageName}"),
                )
                Spacer(Modifier.size(10.dp))
            }
            if (row.icon != null) {
                Image(
                    bitmap = row.icon.asImageBitmap(),
                    contentDescription = null,
                    modifier = Modifier.size(32.dp),
                )
                Spacer(Modifier.size(10.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(text = row.label, style = TaildotsStyles.body, color = colors.text)
                Text(text = row.packageName, style = TaildotsStyles.bodySmall, color = colors.muted)
                Spacer(Modifier.height(2.dp))
                Text(
                    text = row.assignmentText,
                    style = TaildotsStyles.bodySmall,
                    color = if (row.stale || row.missingRoute || row.missingIdentity) colors.signal else colors.text,
                    modifier = Modifier.testTag("vpn_app_assignment_${row.packageName}"),
                )
            }
            if (row.badge.isNotEmpty()) {
                RouteBadge(row.badge, "vpn_app_badge_${row.packageName}")
            }
        }
        if (row.reason != null && (row.stale || row.missingRoute || row.missingIdentity)) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = row.reason,
                style = TaildotsStyles.bodySmall,
                color = colors.signal,
                modifier = Modifier.testTag("vpn_app_review_${row.packageName}"),
            )
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (row.assignable) {
                    PillButton(
                        text = "Review",
                        onClick = onClick,
                        enabled = !applying,
                        testTag = "vpn_app_review_action_${row.packageName}",
                    )
                }
                PillButton(
                    text = "Follow default",
                    onClick = onReset,
                    enabled = !applying,
                    testTag = "vpn_app_reset_${row.packageName}",
                )
            }
        }
        if (!row.assignable && row.installed && row.assignment == null && !row.missingIdentity) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = row.reason ?: "No verifiable signing identity; can't be assigned",
                style = TaildotsStyles.bodySmall,
                color = colors.muted,
                modifier = Modifier.testTag("vpn_app_unassignable_${row.packageName}"),
            )
        }
        if (row.sharedUidNote != null) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = row.sharedUidNote,
                style = TaildotsStyles.bodySmall,
                color = colors.muted,
                modifier = Modifier.testTag("vpn_app_shared_${row.packageName}"),
            )
        }
        if (row.directInside && row.sharedUidNote == null) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = "Direct app stays inside the VPN during lockdown and uses the direct outbound.",
                style = TaildotsStyles.bodySmall,
                color = colors.muted,
                modifier = Modifier.testTag("vpn_app_lockdown_${row.packageName}"),
            )
        }
        row.filterNote?.takeIf { row.assignment == DIRECT }?.let { note ->
            Spacer(Modifier.height(4.dp))
            Text(
                text = note,
                style = TaildotsStyles.bodySmall,
                color = colors.muted,
                modifier = Modifier.testTag("vpn_app_filter_${row.packageName}"),
            )
        }
    }
}

@Composable
private fun NotInstalledRow(
    row: VpnAppRow,
    applying: Boolean,
    onRemove: () -> Unit,
) {
    val colors = LocalTaildotsColors.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("vpn_app_not_installed_${row.packageName}")
            .padding(vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(text = row.label, style = TaildotsStyles.body, color = colors.text)
                Text(text = row.packageName, style = TaildotsStyles.bodySmall, color = colors.muted)
                Text(
                    text = "Not installed",
                    style = TaildotsStyles.bodySmall,
                    color = colors.muted,
                    modifier = Modifier.testTag("vpn_app_not_installed_state_${row.packageName}"),
                )
            }
            PillButton(
                text = "Remove",
                onClick = onRemove,
                enabled = !applying,
                style = PillStyle.Signal,
                testTag = "vpn_app_not_installed_remove_${row.packageName}",
            )
        }
    }
}

@Composable
private fun BulkActionBar(
    state: VpnUiState,
    onApply: (String?) -> Unit,
    onClearSelection: () -> Unit,
) {
    val colors = LocalTaildotsColors.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.panel, RoundedCornerShape(8.dp))
            .border(1.dp, colors.line, RoundedCornerShape(8.dp))
            .padding(12.dp)
            .testTag("vpn_apps_bulk_bar"),
    ) {
        if (state.appsApplying) {
            InfoBanner(message = "Applying app assignments…", testTag = "vpn_apps_applying")
            Spacer(Modifier.height(8.dp))
        }
        val unassignable = state.appsRows.filter { row ->
            row.packageName in state.appsSelected && (!row.installed || !row.assignable)
        }
        if (unassignable.isNotEmpty()) {
            ErrorBanner(
                message = "These apps can't be assigned: ${unassignable.joinToString(", ") { it.label }}. Remove them from the selection first.",
                testTag = "vpn_apps_bulk_unassignable",
            )
            Spacer(Modifier.height(8.dp))
        }
        val routeChoices = buildList {
            add("Follow default" to null)
            add("Direct" to DIRECT)
            add("Block" to BLOCK)
            state.routes.forEach { route -> add(route.name to route.id) }
        }
        var rowItems = mutableListOf<Pair<String, String?>>()
        for (item in routeChoices) {
            rowItems += item
            if (rowItems.size == 3) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    rowItems.forEach { (label, routeId) ->
                        PillButton(
                            text = label,
                            onClick = { onApply(routeId) },
                            enabled = !state.appsApplying && state.appsSelected.isNotEmpty(),
                            modifier = Modifier.weight(1f),
                            testTag = "vpn_apps_bulk_${routeId ?: "follow"}",
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                rowItems = mutableListOf()
            }
        }
        if (rowItems.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                rowItems.forEach { (label, routeId) ->
                    PillButton(
                        text = label,
                        onClick = { onApply(routeId) },
                        enabled = !state.appsApplying && state.appsSelected.isNotEmpty(),
                        modifier = Modifier.weight(1f),
                        testTag = "vpn_apps_bulk_${routeId ?: "follow"}",
                    )
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PillButton(
                text = "Clear selection",
                onClick = onClearSelection,
                enabled = !state.appsApplying && state.appsSelected.isNotEmpty(),
                testTag = "vpn_apps_bulk_clear",
            )
        }
    }
}

@Composable
private fun AppChoiceSheet(
    state: VpnUiState,
    onDismiss: () -> Unit,
    onChoose: (String?) -> Unit,
) {
    val colors = LocalTaildotsColors.current
    val choices = buildList {
        add(
            VpnAppChoice(
                id = "follow",
                title = "Follow default",
                subtitle = when {
                    state.defaultRouteLabel == "Not set" || state.defaultRouteLabel == "Missing route" ->
                        "No default route is set. Set one in Routes to send unassigned apps through a route."
                    else -> "Uses the profile default: ${state.defaultRouteLabel}"
                },
                current = state.appsChoicePackage?.let { pkg ->
                    state.appsRows.firstOrNull { it.packageName == pkg }?.assignment == null
                } == true,
            ),
        )
        add(
            VpnAppChoice(
                id = DIRECT,
                title = "Direct",
                subtitle = "Uses the phone's normal connection outside the VPN.",
                isDirect = true,
                current = state.appsChoicePackage?.let { pkg ->
                    state.appsRows.firstOrNull { it.packageName == pkg }?.assignment == DIRECT
                } == true,
            ),
        )
        state.routes.forEach { route ->
            add(
                VpnAppChoice(
                    id = route.id,
                    title = route.name,
                    badge = route.badge,
                    detail = route.detail ?: route.exitNodeName,
                    unavailableReason = route.unavailableReason,
                    current = state.appsChoicePackage?.let { pkg ->
                        state.appsRows.firstOrNull { it.packageName == pkg }?.assignment == route.id
                    } == true,
                ),
            )
        }
        add(
            VpnAppChoice(
                id = BLOCK,
                title = "Block",
                badge = "BLOCK",
                subtitle = "No traffic",
                detail = "This app can't connect to anything while taildots is connected. Paused or off, taildots blocks nothing.",
                current = state.appsChoicePackage?.let { pkg ->
                    state.appsRows.firstOrNull { it.packageName == pkg }?.assignment == BLOCK
                } == true,
            ),
        )
    }
    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("vpn_app_choice_sheet"),
    ) {
        item(key = "choice_header") {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PillButton(
                        text = "Back",
                        onClick = onDismiss,
                        icon = R.drawable.ic_back,
                        testTag = "vpn_app_choice_back",
                    )
                    Spacer(Modifier.size(12.dp))
                    if (state.appsChoiceIcon != null) {
                        Image(
                            bitmap = state.appsChoiceIcon.asImageBitmap(),
                            contentDescription = null,
                            modifier = Modifier.size(28.dp),
                        )
                        Spacer(Modifier.size(8.dp))
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(text = state.appsChoiceLabel, style = TaildotsStyles.heading, color = colors.text)
                        state.appsChoicePackage?.let { pkg ->
                            Text(text = pkg, style = TaildotsStyles.bodySmall, color = colors.muted)
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                if (state.appsChoiceUnavailableReason != null) {
                    ErrorBanner(
                        message = "Current choice needs review: ${state.appsChoiceUnavailableReason}",
                        testTag = "vpn_app_choice_stale_note",
                    )
                    Spacer(Modifier.height(8.dp))
                }
                if (state.appsChoiceError != null) {
                    ErrorBanner(message = state.appsChoiceError, testTag = "vpn_app_choice_error")
                    Spacer(Modifier.height(8.dp))
                }
                if (state.appsApplying) {
                    InfoBanner(message = "Applying app assignment…", testTag = "vpn_app_choice_applying")
                    Spacer(Modifier.height(8.dp))
                }
                if (state.appsChoiceLockdownNote != null) {
                    InfoBanner(
                        message = state.appsChoiceLockdownNote,
                        testTag = "vpn_app_choice_lockdown_note",
                    )
                    Spacer(Modifier.height(8.dp))
                }
                if (state.appsChoiceSharedUidNote != null) {
                    InfoBanner(
                        message = state.appsChoiceSharedUidNote,
                        testTag = "vpn_app_choice_shared_note",
                    )
                    Spacer(Modifier.height(8.dp))
                }
            }
        }
        items(choices, key = { it.id }) { choice ->
            Column {
                AppChoiceRow(
                    choice = choice,
                    enabled = !state.appsApplying,
                    onClick = { onChoose(if (choice.id == "follow") null else choice.id) },
                )
                Hairline()
            }
        }
    }
}

@Composable
private fun AppChoiceRow(
    choice: VpnAppChoice,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val colors = LocalTaildotsColors.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("vpn_app_choice_${choice.id}")
            .selectable(
                selected = choice.current,
                enabled = enabled,
                role = Role.RadioButton,
                onClick = onClick,
            )
            .padding(vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (choice.badge != null) {
                RouteBadge(choice.badge, "vpn_app_choice_badge_${choice.id}")
                Spacer(Modifier.size(8.dp))
            }
            Text(
                text = choice.title,
                style = TaildotsStyles.body,
                color = colors.text,
                modifier = Modifier.weight(1f),
            )
            if (choice.current) {
                Text(
                    text = "CURRENT",
                    style = TaildotsStyles.label,
                    color = colors.muted,
                    modifier = Modifier.testTag("vpn_app_choice_current_${choice.id}"),
                )
            }
        }
        if (choice.subtitle != null) {
            Spacer(Modifier.height(2.dp))
            Text(
                text = choice.subtitle,
                style = TaildotsStyles.bodySmall,
                color = colors.muted,
                modifier = Modifier.testTag("vpn_app_choice_subtitle_${choice.id}"),
            )
        }
        if (!choice.detail.isNullOrBlank()) {
            Spacer(Modifier.height(2.dp))
            Text(
                text = choice.detail,
                style = TaildotsStyles.bodySmall,
                color = colors.muted,
                modifier = Modifier.testTag("vpn_app_choice_detail_${choice.id}"),
            )
        }
        if (choice.unavailableReason != null) {
            Spacer(Modifier.height(2.dp))
            Text(
                text = "Unavailable: ${choice.unavailableReason}",
                style = TaildotsStyles.bodySmall,
                color = colors.signal,
                modifier = Modifier.testTag("vpn_app_choice_unavailable_${choice.id}"),
            )
        }
    }
}

@Composable
private fun ProviderFlowContent(
    state: VpnUiState,
    onBack: () -> Unit,
    onOpenChooser: () -> Unit,
    onOpenSignIn: (String) -> Unit,
    onInputChange: (String, String) -> Unit,
    onSubmitSignIn: () -> Unit,
    onChallengeChange: (String) -> Unit,
    onSubmitChallenge: () -> Unit,
    onConfirmSlots: () -> Unit,
    onCancelChallenge: () -> Unit,
    onOpenPage: (String) -> Unit,
    onSetOption: (String, String, String) -> Unit,
    onConfirmThirdParty: (String) -> Unit,
    onDismissThirdParty: () -> Unit,
    onRefresh: (String) -> Unit,
    onSignOut: (String) -> Unit,
    onAddRoute: (String) -> Unit,
    onDismissRouteDialog: () -> Unit,
    onRouteNameChange: (String) -> Unit,
    onSelectProtocol: (String) -> Unit,
    onSelectProtect: (String) -> Unit,
    onOpenPicker: () -> Unit,
    onPickerQueryChange: (String) -> Unit,
    onSelectCountry: (String, String, String?, String?, String) -> Unit,
    onSelectServer: (String, ProviderServer) -> Unit,
    onChooseAutomatic: (String) -> Unit,
    onSaveRoute: () -> Unit,
) {
    val colors = LocalTaildotsColors.current
    val signInId = state.providerSignInId
    val pageId = state.providerPageId
    when {
        signInId != null -> ProviderSignInForm(
            state = state,
            providerId = signInId,
            onBack = onBack,
            onInputChange = onInputChange,
            onSubmit = onSubmitSignIn,
            onChallengeChange = onChallengeChange,
            onSubmitChallenge = onSubmitChallenge,
            onConfirmSlots = onConfirmSlots,
            onCancelChallenge = onCancelChallenge,
        )
        pageId != null -> ProviderPageContent(
            state = state,
            providerId = pageId,
            onBack = onBack,
            onSetOption = onSetOption,
            onConfirmThirdParty = onConfirmThirdParty,
            onDismissThirdParty = onDismissThirdParty,
            onRefresh = onRefresh,
            onSignOut = onSignOut,
            onAddRoute = onAddRoute,
        )
        state.providersChoosing -> ProviderChooser(
            state = state,
            onBack = onBack,
            onOpenSignIn = onOpenSignIn,
        )
        else -> ProviderList(
            state = state,
            onBack = onBack,
            onOpenChooser = onOpenChooser,
            onOpenPage = onOpenPage,
            onRefresh = onRefresh,
            onSignOut = onSignOut,
        )
    }
    if (state.providerRouteDialogVisible) {
        ProviderRouteDialog(
            state = state,
            onDismiss = onDismissRouteDialog,
            onNameChange = onRouteNameChange,
            onSelectProtocol = onSelectProtocol,
            onSelectProtect = onSelectProtect,
            onOpenPicker = onOpenPicker,
            onSave = onSaveRoute,
            onPickerQueryChange = onPickerQueryChange,
            onSelectCountry = onSelectCountry,
            onSelectServer = onSelectServer,
            onChooseAutomatic = onChooseAutomatic,
        )
    }
}

@Composable
private fun ProviderList(
    state: VpnUiState,
    onBack: () -> Unit,
    onOpenChooser: () -> Unit,
    onOpenPage: (String) -> Unit,
    onRefresh: (String) -> Unit,
    onSignOut: (String) -> Unit,
) {
    val colors = LocalTaildotsColors.current
    LazyColumn(
        modifier = Modifier.fillMaxSize().testTag("vpn_providers_list"),
    ) {
        item(key = "header") {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    PillButton(text = "Back", onClick = onBack, icon = R.drawable.ic_back, testTag = "vpn_providers_back")
                    DotMatrixTitle(text = "Providers", modifier = Modifier.weight(1f))
                }
                Spacer(Modifier.height(12.dp))
                PillButton(
                    text = "Add connection",
                    onClick = onOpenChooser,
                    modifier = Modifier.fillMaxWidth(),
                    testTag = "vpn_provider_add",
                )
                if (state.providerNotice != null) {
                    Spacer(Modifier.height(8.dp))
                    InfoBanner(message = state.providerNotice, testTag = "vpn_providers_notice")
                }
                if (state.providerError != null) {
                    Spacer(Modifier.height(8.dp))
                    ErrorBanner(message = state.providerError, testTag = "vpn_providers_error")
                }
                Spacer(Modifier.height(12.dp))
            }
        }
        val signedIn = state.providerRows.filter { it.signedIn }
        if (signedIn.isEmpty()) {
            item(key = "empty") {
                EmptyState(
                    title = "No providers signed in",
                    body = "Add a provider connection to pick its servers and add routes.",
                    testTag = "vpn_providers_empty",
                )
            }
        } else {
            items(signedIn, key = { it.id }) { row ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("vpn_provider_row_${row.id}")
                        .selectable(selected = false, role = Role.Button, onClick = { onOpenPage(row.id) })
                        .padding(vertical = 10.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(text = row.name, style = TaildotsStyles.body, color = colors.text, modifier = Modifier.weight(1f))
                        Text(text = row.status, style = TaildotsStyles.label, color = colors.muted, modifier = Modifier.testTag("vpn_provider_status_${row.id}"))
                    }
                    Text(
                        text = "${row.routeCount} route${if (row.routeCount == 1) "" else "s"}",
                        style = TaildotsStyles.bodySmall,
                        color = colors.muted,
                        modifier = Modifier.testTag("vpn_provider_routes_${row.id}"),
                    )
                    if (row.unavailableReason != null) {
                        Spacer(Modifier.height(4.dp))
                        Text(text = row.unavailableReason, style = TaildotsStyles.bodySmall, color = colors.signal)
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PillButton(text = "Refresh", onClick = { onRefresh(row.id) }, enabled = !state.providerBusy, testTag = "vpn_provider_refresh_${row.id}")
                        PillButton(text = "Sign out", onClick = { onSignOut(row.id) }, enabled = !state.providerBusy, style = PillStyle.Signal, testTag = "vpn_provider_signout_${row.id}")
                    }
                }
                Hairline()
            }
        }
    }
}

@Composable
private fun ProviderChooser(
    state: VpnUiState,
    onBack: () -> Unit,
    onOpenSignIn: (String) -> Unit,
) {
    val colors = LocalTaildotsColors.current
    LazyColumn(modifier = Modifier.fillMaxSize().testTag("vpn_provider_chooser")) {
        item(key = "header") {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                PillButton(text = "Back", onClick = onBack, icon = R.drawable.ic_back, testTag = "vpn_provider_chooser_back")
                DotMatrixTitle(text = "Add connection", modifier = Modifier.weight(1f))
            }
            Spacer(Modifier.height(12.dp))
        }
        items(Providers.all, key = { it.id }) { provider ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("vpn_provider_choice_${provider.id}")
                    .clickable { onOpenSignIn(provider.id) }
                    .padding(vertical = 10.dp),
            ) {
                Text(text = provider.name, style = TaildotsStyles.body, color = colors.text)
                Text(
                    text = Providers.describe(provider.id),
                    style = TaildotsStyles.bodySmall,
                    color = colors.muted,
                    modifier = Modifier.testTag("vpn_provider_choice_desc_${provider.id}"),
                )
            }
            Hairline()
        }
    }
}

@Composable
private fun ProviderSignInForm(
    state: VpnUiState,
    providerId: String,
    onBack: () -> Unit,
    onInputChange: (String, String) -> Unit,
    onSubmit: () -> Unit,
    onChallengeChange: (String) -> Unit,
    onSubmitChallenge: () -> Unit,
    onConfirmSlots: () -> Unit,
    onCancelChallenge: () -> Unit,
) {
    val provider = Providers.get(providerId) ?: return
    val colors = LocalTaildotsColors.current
    LazyColumn(modifier = Modifier.fillMaxSize().testTag("vpn_provider_signin_$providerId")) {
        item(key = "header") {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                PillButton(text = "Back", onClick = onBack, icon = R.drawable.ic_back, testTag = "vpn_provider_signin_back")
                DotMatrixTitle(text = provider.name, modifier = Modifier.weight(1f))
            }
            Spacer(Modifier.height(10.dp))
            Text(text = provider.help, style = TaildotsStyles.bodySmall, color = colors.muted, modifier = Modifier.testTag("vpn_provider_help"))
            Spacer(Modifier.height(12.dp))
        }
        val challenge = state.providerChallenge
        val slots = state.providerSlots
        if (challenge != null) {
            item(key = "challenge") {
                Column(modifier = Modifier.testTag("vpn_provider_challenge")) {
                    Text(text = challenge.message, style = TaildotsStyles.body, color = colors.text)
                    if (challenge.image != null) {
                        val bitmap = remember(challenge.image) {
                            runCatching { android.graphics.BitmapFactory.decodeByteArray(challenge.image, 0, challenge.image.size) }.getOrNull()
                        }
                        if (bitmap != null) {
                            Spacer(Modifier.height(8.dp))
                            Image(
                                bitmap = bitmap.asImageBitmap(),
                                contentDescription = null,
                                modifier = Modifier.testTag("vpn_provider_challenge_image"),
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    QuietTextField(
                        value = challenge.value,
                        onValueChange = onChallengeChange,
                        placeholder = challenge.field.label,
                        testTag = "vpn_provider_challenge_field",
                    )
                    if (state.providerError != null) {
                        Spacer(Modifier.height(8.dp))
                        ErrorBanner(message = state.providerError, testTag = "vpn_provider_error")
                    }
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PillButton(text = "Cancel", onClick = onCancelChallenge, testTag = "vpn_provider_challenge_cancel")
                        PillButton(
                            text = "Continue",
                            onClick = onSubmitChallenge,
                            enabled = !state.providerBusy && challenge.value.isNotBlank(),
                            style = PillStyle.Active,
                            testTag = "vpn_provider_challenge_submit",
                        )
                    }
                }
            }
            return@LazyColumn
        }
        if (slots != null) {
            item(key = "slots") {
                Column(modifier = Modifier.testTag("vpn_provider_slots_full")) {
                    Text(text = slots.message, style = TaildotsStyles.body, color = colors.text)
                    Spacer(Modifier.height(8.dp))
                    Text(text = slots.confirmation, style = TaildotsStyles.bodySmall, color = colors.muted)
                    if (state.providerError != null) {
                        Spacer(Modifier.height(8.dp))
                        ErrorBanner(message = state.providerError, testTag = "vpn_provider_error")
                    }
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PillButton(text = "Cancel", onClick = onCancelChallenge, testTag = "vpn_provider_slots_cancel")
                        PillButton(
                            text = "Sign out other devices",
                            onClick = onConfirmSlots,
                            enabled = !state.providerBusy,
                            style = PillStyle.Active,
                            testTag = "vpn_provider_slots_confirm",
                        )
                    }
                }
            }
            return@LazyColumn
        }
        items(provider.fields, key = { it.key }) { field ->
            Column(modifier = Modifier.padding(vertical = 4.dp)) {
                Text(text = field.label, style = TaildotsStyles.label, color = colors.muted)
                Spacer(Modifier.height(4.dp))
                QuietTextField(
                    value = state.providerInputs[field.key].orEmpty(),
                    onValueChange = { onInputChange(field.key, it) },
                    placeholder = field.hint.ifEmpty { field.label },
                    visualTransformation = if (field.secret) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
                    testTag = "vpn_provider_field_${field.key}",
                )
                if (!field.secret) {
                    Text(
                        text = field.hint,
                        style = TaildotsStyles.bodySmall,
                        color = colors.muted,
                        modifier = Modifier.testTag("vpn_provider_hint_${field.key}"),
                    )
                }
            }
        }
        item(key = "submit") {
            Column {
                if (state.providerError != null) {
                    Spacer(Modifier.height(8.dp))
                    ErrorBanner(message = state.providerError, testTag = "vpn_provider_error")
                }
                Spacer(Modifier.height(12.dp))
                PillButton(
                    text = "Sign in",
                    onClick = onSubmit,
                    enabled = !state.providerBusy,
                    style = PillStyle.Active,
                    modifier = Modifier.fillMaxWidth(),
                    testTag = "vpn_provider_signin_submit",
                )
            }
        }
    }
}

@Composable
private fun ProviderPageContent(
    state: VpnUiState,
    providerId: String,
    onBack: () -> Unit,
    onSetOption: (String, String, String) -> Unit,
    onConfirmThirdParty: (String) -> Unit,
    onDismissThirdParty: () -> Unit,
    onRefresh: (String) -> Unit,
    onSignOut: (String) -> Unit,
    onAddRoute: (String) -> Unit,
) {
    val provider = Providers.get(providerId) ?: return
    val colors = LocalTaildotsColors.current
    val facts = state.providerFacts
    LazyColumn(modifier = Modifier.fillMaxSize().testTag("vpn_provider_page_$providerId")) {
        item(key = "header") {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    PillButton(text = "Back", onClick = onBack, icon = R.drawable.ic_back, testTag = "vpn_provider_page_back")
                    DotMatrixTitle(text = provider.name, modifier = Modifier.weight(1f))
                }
                Spacer(Modifier.height(10.dp))
                if (state.providerFactsLoading) {
                    LoadingState(label = "Loading provider details", testTag = "vpn_provider_facts_loading")
                } else if (facts != null) {
                    if (facts.plan != null) {
                        Text(text = facts.plan, style = TaildotsStyles.body, color = colors.text, modifier = Modifier.testTag("vpn_provider_plan"))
                    }
                    if (facts.device != null) {
                        Text(text = facts.device, style = TaildotsStyles.bodySmall, color = colors.muted, modifier = Modifier.testTag("vpn_provider_device"))
                    }
                    if (facts.limitLine != null) {
                        Text(text = facts.limitLine, style = TaildotsStyles.bodySmall, color = colors.muted, modifier = Modifier.testTag("vpn_provider_limit"))
                    }
                    if (facts.configFacts != null) {
                        Text(text = facts.configFacts, style = TaildotsStyles.bodySmall, color = colors.muted, modifier = Modifier.testTag("vpn_provider_config_facts"))
                    }
                    if (facts.keySetup) {
                        InfoBanner(message = "Finishing key setup. New keys can take a little while to work.", testTag = "vpn_provider_key_setup")
                    }
                    if (facts.quantumSafe != null) {
                        Text(
                            text = if (facts.quantumSafe == true) "Quantum-safe key: on" else "Quantum-safe key: off",
                            style = TaildotsStyles.bodySmall,
                            color = colors.muted,
                            modifier = Modifier.testTag("vpn_provider_quantum"),
                        )
                    }
                }
                if (state.providerError != null) {
                    Spacer(Modifier.height(8.dp))
                    ErrorBanner(message = state.providerError, testTag = "vpn_provider_page_error")
                }
                if (state.providerNotice != null) {
                    Spacer(Modifier.height(8.dp))
                    InfoBanner(message = state.providerNotice, testTag = "vpn_provider_page_notice")
                }
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PillButton(text = "Refresh", onClick = { onRefresh(providerId) }, enabled = !state.providerBusy, testTag = "vpn_provider_page_refresh")
                    PillButton(text = "Add route", onClick = { onAddRoute(providerId) }, enabled = !state.providerBusy, style = PillStyle.Active, testTag = "vpn_provider_page_add_route")
                }
                Spacer(Modifier.height(12.dp))
            }
        }
        if (provider.protection == null) {
            item(key = "blocking_note") {
                Text(
                    text = provider.blockingNote,
                    style = TaildotsStyles.bodySmall,
                    color = colors.muted,
                    modifier = Modifier.testTag("vpn_provider_blocking_note"),
                )
                Spacer(Modifier.height(12.dp))
            }
        }
        items(state.providerOptions.filter { !it.advanced }, key = { "opt_${it.key}" }) { option ->
            ProviderOptionRow(option, enabled = !state.providerBusy, onSelect = { value -> onSetOption(providerId, option.key, value) })
        }
        item(key = "advanced_label") {
            Spacer(Modifier.height(8.dp))
            SectionLabel("Advanced")
            Spacer(Modifier.height(8.dp))
        }
        items(state.providerOptions.filter { it.advanced }, key = { "adv_${it.key}" }) { option ->
            ProviderOptionRow(option, enabled = !state.providerBusy, onSelect = { value -> onSetOption(providerId, option.key, value) })
        }
        item(key = "signout") {
            Column {
                if (state.providerThirdPartyWarning) {
                    InfoBanner(
                        message = "The third-party Proton server list uses a public community list not run by Proton. Turn it on only if you accept that.",
                        testTag = "vpn_provider_third_party_warning",
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PillButton(text = "Cancel", onClick = onDismissThirdParty, testTag = "vpn_provider_third_party_cancel")
                        PillButton(text = "Turn on", onClick = { onConfirmThirdParty(providerId) }, style = PillStyle.Active, testTag = "vpn_provider_third_party_confirm")
                    }
                    Spacer(Modifier.height(8.dp))
                }
                Spacer(Modifier.height(12.dp))
                PillButton(
                    text = "Sign out",
                    onClick = { onSignOut(providerId) },
                    enabled = !state.providerBusy,
                    style = PillStyle.Signal,
                    testTag = "vpn_provider_page_signout",
                )
                Spacer(Modifier.height(20.dp))
            }
        }
    }
}

@Composable
private fun ProviderOptionRow(
    option: VpnProviderOptionUi,
    enabled: Boolean,
    onSelect: (String) -> Unit,
) {
    val colors = LocalTaildotsColors.current
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp).testTag("vpn_provider_option_${option.key}")) {
        Text(text = option.label, style = TaildotsStyles.body, color = colors.text)
        Text(text = option.sub, style = TaildotsStyles.bodySmall, color = colors.muted)
        if (option.disabledReason != null) {
            Spacer(Modifier.height(4.dp))
            InfoBanner(message = option.disabledReason, testTag = "vpn_provider_option_disabled_${option.key}")
        }
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            option.choices.forEach { choice ->
                PillButton(
                    text = choice.label,
                    onClick = { onSelect(choice.value) },
                    enabled = enabled && option.disabledReason == null && choice.value != option.selected,
                    style = if (choice.value == option.selected) PillStyle.Active else PillStyle.Idle,
                    testTag = "vpn_provider_option_${option.key}_${choice.value}",
                )
            }
        }
    }
}

@Composable
private fun ProviderRouteDialog(
    state: VpnUiState,
    onDismiss: () -> Unit,
    onNameChange: (String) -> Unit,
    onSelectProtocol: (String) -> Unit,
    onSelectProtect: (String) -> Unit,
    onOpenPicker: () -> Unit,
    onSave: () -> Unit,
    onPickerQueryChange: (String) -> Unit,
    onSelectCountry: (String, String, String?, String?, String) -> Unit,
    onSelectServer: (String, ProviderServer) -> Unit,
    onChooseAutomatic: (String) -> Unit,
) {
    val colors = LocalTaildotsColors.current
    val providerId = state.providerRouteProvider.orEmpty()
    QuietDialog(
        title = if (state.providerRouteEditingId != null) "Edit provider route" else "Add provider route",
        onDismiss = onDismiss,
        modifier = Modifier.testTag("vpn_provider_route_dialog"),
        actions = {
            PillButton(text = "Cancel", onClick = onDismiss, testTag = "vpn_provider_route_cancel")
            PillButton(text = "Save", onClick = onSave, enabled = !state.providerBusy, style = PillStyle.Active, testTag = "vpn_provider_route_save")
        },
    ) {
        LazyColumn(modifier = Modifier.fillMaxWidth().testTag("vpn_provider_route_dialog_body")) {
            item(key = "name") {
                QuietTextField(
                    value = state.providerRouteName,
                    onValueChange = onNameChange,
                    placeholder = "Route name",
                    error = state.providerRouteNameError,
                    testTag = "vpn_provider_route_name",
                )
                Spacer(Modifier.height(8.dp))
            }
            item(key = "location") {
                Text(text = "Server", style = TaildotsStyles.label, color = colors.muted)
                Spacer(Modifier.height(4.dp))
                Text(
                    text = state.providerRoutePin?.name ?: state.providerRouteLocation?.label ?: "Automatic",
                    style = TaildotsStyles.body,
                    color = colors.text,
                    modifier = Modifier.testTag("vpn_provider_route_location"),
                )
                Spacer(Modifier.height(6.dp))
                PillButton(text = "Choose server", onClick = onOpenPicker, modifier = Modifier.fillMaxWidth(), testTag = "vpn_provider_route_pick_server")
                Spacer(Modifier.height(10.dp))
            }
            if (state.providerRouteChoices.size > 1) {
                item(key = "protocol") {
                    Text(text = "Protocol", style = TaildotsStyles.label, color = colors.muted)
                    Spacer(Modifier.height(4.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        state.providerRouteChoices.forEach { choice ->
                            val selected = (state.providerRouteProtocol ?: (if (choice.value.isEmpty()) null else choice.value)) ==
                                (if (choice.value.isEmpty()) null else choice.value)
                            PillButton(
                                text = choice.label,
                                onClick = { onSelectProtocol(choice.value) },
                                style = if (selected) PillStyle.Active else PillStyle.Idle,
                                testTag = "vpn_provider_route_protocol_${choice.value.ifEmpty { "default" }}",
                            )
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                }
            }
            if (state.providerRouteProtectChoices.isNotEmpty()) {
                item(key = "protect") {
                    Text(text = "Blocking", style = TaildotsStyles.label, color = colors.muted)
                    Spacer(Modifier.height(4.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        state.providerRouteProtectChoices.forEach { choice ->
                            val value = when (choice.value) { "on" -> true; "off" -> false; else -> null }
                            PillButton(
                                text = choice.label,
                                onClick = { onSelectProtect(choice.value) },
                                enabled = state.providerRouteProtectDisabled == null,
                                style = if (state.providerRouteProtect == value) PillStyle.Active else PillStyle.Idle,
                                testTag = "vpn_provider_route_protect_${choice.value.ifEmpty { "default" }}",
                            )
                        }
                    }
                    state.providerRouteProtectDisabled?.let { reason ->
                        Spacer(Modifier.height(6.dp))
                        InfoBanner(message = reason, testTag = "vpn_provider_route_protect_disabled")
                    }
                    Spacer(Modifier.height(10.dp))
                }
            }
            if (state.providerRouteError != null) {
                item(key = "error") {
                    ErrorBanner(message = state.providerRouteError, testTag = "vpn_provider_route_error")
                    Spacer(Modifier.height(8.dp))
                }
            }
            if (state.providerPickerVisible) {
                item(key = "picker_automatic") {
                    PillButton(
                        text = "Automatic (best server)",
                        onClick = { onChooseAutomatic(providerId) },
                        modifier = Modifier.fillMaxWidth(),
                        testTag = "vpn_provider_picker_automatic",
                    )
                    Spacer(Modifier.height(8.dp))
                    QuietTextField(
                        value = state.providerPickerQuery,
                        onValueChange = onPickerQueryChange,
                        placeholder = "Search countries and cities",
                        testTag = "vpn_provider_picker_search",
                    )
                    Spacer(Modifier.height(8.dp))
                }
                if (state.providerPickerLoading) {
                    item(key = "picker_loading") {
                        LoadingState(label = "Loading servers", testTag = "vpn_provider_picker_loading")
                    }
                } else if (state.providerPickerError != null) {
                    item(key = "picker_error") {
                        ErrorBanner(message = state.providerPickerError, testTag = "vpn_provider_picker_error")
                        Spacer(Modifier.height(8.dp))
                    }
                }
                val query = state.providerPickerQuery.trim()
                val matches = state.providerPickerLocations.filter {
                    query.isEmpty() || it.label.contains(query, ignoreCase = true) || it.country.contains(query, ignoreCase = true) || (it.city?.contains(query, ignoreCase = true) == true)
                }
                if (matches.isEmpty()) {
                    item(key = "picker_empty") {
                        EmptyState(title = "No locations match", body = "Try another search or refresh the provider list.", testTag = "vpn_provider_picker_empty")
                    }
                } else {
                    items(matches, key = { "${it.country}|${it.cityKey}|${it.city}" }) { loc ->
                        Column(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                            PillButton(
                                text = "${loc.label} (${loc.serverCount})",
                                onClick = { onSelectCountry(providerId, loc.country, loc.city, loc.cityKey ?: loc.region, loc.countryCode) },
                                modifier = Modifier.fillMaxWidth(),
                                testTag = "vpn_provider_picker_location_${loc.label}",
                            )
                            if (state.providerPickerCountry == loc.country && state.providerPickerServers.isNotEmpty()) {
                                state.providerPickerServers.forEach { server ->
                                    val pin = ProviderServer(server.name, server.host, "", "", server.load, server.city, server.country)
                                    PillButton(
                                        text = server.name + if (server.load >= 0 && Providers.get(providerId)?.hasLoad == true) " · ${server.load}%" else "",
                                        onClick = { onSelectServer(providerId, pin) },
                                        style = if (server.selected) PillStyle.Active else PillStyle.Idle,
                                        modifier = Modifier.fillMaxWidth(),
                                        testTag = "vpn_provider_picker_server_${server.name}",
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ConfigLinkDialog(
    state: VpnUiState,
    onDismiss: () -> Unit,
    onLinkChange: (String) -> Unit,
    onNameChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onConfirmInsecure: () -> Unit,
    onQrResult: (QrResult) -> Unit,
) {
    val colors = LocalTaildotsColors.current
    val context = androidx.compose.ui.platform.LocalContext.current
    val captureDir = remember {
        java.io.File(context.cacheDir, "qr").apply {
            mkdirs()
            QrDecode.cleanAbandoned(this)
        }
    }
    var captureFile by remember { mutableStateOf<java.io.File?>(null) }
    val takePicture = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.TakePicture(),
    ) { ok ->
        val file = captureFile
        captureFile = null
        if (ok && file != null) {
            val result = QrDecode.decodeFile(file)
            QrDecode.cleanCapture(file)
            onQrResult(result)
        } else {
            file?.let(QrDecode::cleanCapture)
            onQrResult(QrResult.Cancelled)
        }
    }
    val pickPicture = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.GetContent(),
    ) { uri ->
        if (uri == null) {
            onQrResult(QrResult.Cancelled)
        } else {
            val file = java.io.File(captureDir, "qr-${System.nanoTime()}.img")
            val copied = runCatching {
                context.contentResolver.openInputStream(uri)?.use { input ->
                    file.outputStream().use { output -> input.copyTo(output) }
                }
            }.isSuccess
            if (!copied) {
                QrDecode.cleanCapture(file)
                onQrResult(QrResult.Unreadable("That picture couldn't be read."))
            } else {
                val result = QrDecode.decodeFile(file)
                QrDecode.cleanCapture(file)
                onQrResult(result)
            }
        }
    }
    QuietDialog(
        title = if (state.configReplaceMode) "Replace config" else "Config link or QR",
        onDismiss = onDismiss,
        modifier = Modifier.testTag("vpn_config_dialog"),
        actions = {
            PillButton(text = "Cancel", onClick = onDismiss, testTag = "vpn_config_cancel")
            PillButton(
                text = "Save",
                onClick = onSubmit,
                enabled = !state.providerBusy,
                style = PillStyle.Active,
                testTag = "vpn_config_save",
            )
        },
    ) {
        Column(modifier = Modifier.testTag("vpn_config_dialog_body")) {
            QuietTextField(
                value = state.configLink,
                onValueChange = onLinkChange,
                placeholder = "vless://, trojan://, vmess://, hysteria2:// or anytls://",
                error = state.configLinkError,
                testTag = "vpn_config_link",
            )
            Spacer(Modifier.height(8.dp))
            Text(text = "Scan QR from a photo", style = TaildotsStyles.label, color = colors.muted)
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PillButton(
                    text = "Take photo",
                    onClick = {
                        val file = java.io.File(captureDir, "qr-${System.nanoTime()}.jpg")
                        captureFile = file
                        val uri = androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                        takePicture.launch(uri)
                    },
                    enabled = !state.configQrBusy,
                    modifier = Modifier.weight(1f),
                    testTag = "vpn_config_scan_photo",
                )
                PillButton(
                    text = "Choose picture",
                    onClick = { pickPicture.launch("image/*") },
                    enabled = !state.configQrBusy,
                    modifier = Modifier.weight(1f),
                    testTag = "vpn_config_scan_picture",
                )
            }
            if (state.configQrMessage != null) {
                Spacer(Modifier.height(8.dp))
                ErrorBanner(message = state.configQrMessage, testTag = "vpn_config_qr_error")
            }
            Spacer(Modifier.height(8.dp))
            if (!state.configReplaceMode) {
                QuietTextField(
                    value = state.configName,
                    onValueChange = onNameChange,
                    placeholder = "Route name",
                    error = state.configNameError,
                    testTag = "vpn_config_name",
                )
            }
            if (state.configInsecureWarning != null && !state.configInsecurePending) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = state.configInsecureWarning,
                    style = TaildotsStyles.bodySmall,
                    color = colors.signal,
                    modifier = Modifier.testTag("vpn_config_insecure_warning"),
                )
            }
        }
    }
}

@Composable
private fun SubscriptionFlow(
    state: VpnUiState,
    onBack: () -> Unit,
    onOpenAdd: () -> Unit,
    onNameChange: (String) -> Unit,
    onUrlChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onOpenPage: (String) -> Unit,
    onRefresh: (String) -> Unit,
    onConfirmInsecure: (String) -> Unit,
    onRemove: (String) -> Unit,
    onToggleEntry: (String) -> Unit,
    onAddSelected: () -> Unit,
    onConfirmAddSelected: () -> Unit,
) {
    val colors = LocalTaildotsColors.current
    when {
        state.subscriptionAddVisible -> LazyColumn(modifier = Modifier.fillMaxSize().testTag("vpn_subscription_add")) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    PillButton(text = "Back", onClick = onBack, icon = R.drawable.ic_back, testTag = "vpn_subscription_add_back")
                    DotMatrixTitle(text = "Add subscription", modifier = Modifier.weight(1f))
                }
                Spacer(Modifier.height(12.dp))
                QuietTextField(
                    value = state.subscriptionName,
                    onValueChange = onNameChange,
                    placeholder = "Subscription name",
                    testTag = "vpn_subscription_name",
                )
                Spacer(Modifier.height(8.dp))
                QuietTextField(
                    value = state.subscriptionUrl,
                    onValueChange = onUrlChange,
                    placeholder = "https://",
                    error = state.subscriptionError,
                    testTag = "vpn_subscription_url",
                )
                Spacer(Modifier.height(12.dp))
                PillButton(
                    text = "Save",
                    onClick = onSubmit,
                    enabled = !state.subscriptionBusy,
                    style = PillStyle.Active,
                    modifier = Modifier.fillMaxWidth(),
                    testTag = "vpn_subscription_save",
                )
            }
        }
        state.subscriptionPageId != null -> {
            val sub = state.subscriptionRows.firstOrNull { it.id == state.subscriptionPageId }
            LazyColumn(modifier = Modifier.fillMaxSize().testTag("vpn_subscription_page")) {
                item {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        PillButton(text = "Back", onClick = onBack, icon = R.drawable.ic_back, testTag = "vpn_subscription_page_back")
                        DotMatrixTitle(text = sub?.name ?: "Subscription", modifier = Modifier.weight(1f))
                    }
                    Spacer(Modifier.height(10.dp))
                    if (sub != null) {
                        Text(
                            text = "${sub.entryCount} server${if (sub.entryCount == 1) "" else "s"} · updated ${formatSubscriptionTime(sub.updatedAt)}",
                            style = TaildotsStyles.bodySmall,
                            color = colors.muted,
                            modifier = Modifier.testTag("vpn_subscription_meta"),
                        )
                    }
                    if (state.subscriptionRejected > 0) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "${state.subscriptionRejected} line${if (state.subscriptionRejected == 1) "" else "s"} rejected.",
                            style = TaildotsStyles.bodySmall,
                            color = colors.muted,
                            modifier = Modifier.testTag("vpn_subscription_rejected"),
                        )
                    }
                    if (state.subscriptionPendingInsecure) {
                        Spacer(Modifier.height(8.dp))
                        InfoBanner(
                            message = "An update turns on insecure TLS. Review and confirm before it applies.",
                            testTag = "vpn_subscription_pending",
                        )
                        Spacer(Modifier.height(6.dp))
                        PillButton(
                            text = "Confirm update",
                            onClick = { onConfirmInsecure(state.subscriptionPageId.orEmpty()) },
                            enabled = !state.subscriptionBusy,
                            style = PillStyle.Signal,
                            testTag = "vpn_subscription_confirm_insecure",
                        )
                    }
                    if (state.subscriptionError != null) {
                        Spacer(Modifier.height(8.dp))
                        ErrorBanner(message = state.subscriptionError, testTag = "vpn_subscription_error")
                    }
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PillButton(
                            text = "Refresh",
                            onClick = { onRefresh(state.subscriptionPageId.orEmpty()) },
                            enabled = !state.subscriptionBusy,
                            testTag = "vpn_subscription_refresh",
                        )
                        PillButton(
                            text = "Add selected",
                            onClick = onAddSelected,
                            enabled = !state.subscriptionBusy && state.subscriptionEntries.any { it.selected },
                            style = PillStyle.Active,
                            testTag = "vpn_subscription_add_selected",
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    PillButton(
                        text = "Remove subscription",
                        onClick = { onRemove(state.subscriptionPageId.orEmpty()) },
                        enabled = !state.subscriptionBusy,
                        style = PillStyle.Signal,
                        testTag = "vpn_subscription_remove",
                    )
                    Spacer(Modifier.height(12.dp))
                }
                if (state.subscriptionEntries.isEmpty()) {
                    item {
                        EmptyState(
                            title = "No servers yet",
                            body = "Refresh the subscription to fetch its servers.",
                            testTag = "vpn_subscription_entries_empty",
                        )
                    }
                } else {
                    items(state.subscriptionEntries, key = { it.fingerprint }) { entry ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onToggleEntry(entry.fingerprint) }
                                .padding(vertical = 10.dp)
                                .testTag("vpn_subscription_entry_${entry.fingerprint}"),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier
                                    .border(1.dp, colors.line, RoundedCornerShape(4.dp))
                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                            ) {
                                Text(text = entry.badge, style = TaildotsStyles.label, color = colors.text)
                            }
                            Spacer(Modifier.size(8.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(text = entry.label, style = TaildotsStyles.body, color = colors.text)
                                if (entry.insecure) {
                                    Text(text = "Insecure TLS", style = TaildotsStyles.bodySmall, color = colors.signal)
                                }
                                if (entry.pending) {
                                    Text(text = "Update pending review", style = TaildotsStyles.bodySmall, color = colors.muted)
                                }
                            }
                            Text(
                                text = if (entry.selected) "SELECTED" else "SELECT",
                                style = TaildotsStyles.label,
                                color = if (entry.selected) colors.text else colors.muted,
                                modifier = Modifier.testTag("vpn_subscription_entry_state_${entry.fingerprint}"),
                            )
                        }
                        Hairline()
                    }
                }
                if (state.subscriptionPendingInsecure) {
                    item {
                        Spacer(Modifier.height(8.dp))
                        PillButton(
                            text = "Import insecure configs anyway",
                            onClick = onConfirmAddSelected,
                            enabled = !state.subscriptionBusy,
                            style = PillStyle.Signal,
                            modifier = Modifier.fillMaxWidth(),
                            testTag = "vpn_subscription_add_insecure_confirm",
                        )
                    }
                }
            }
        }
        else -> LazyColumn(modifier = Modifier.fillMaxSize().testTag("vpn_subscriptions_list")) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    PillButton(text = "Back", onClick = onBack, icon = R.drawable.ic_back, testTag = "vpn_subscriptions_back")
                    DotMatrixTitle(text = "Subscriptions", modifier = Modifier.weight(1f))
                }
                Spacer(Modifier.height(10.dp))
                PillButton(
                    text = "Add subscription",
                    onClick = onOpenAdd,
                    modifier = Modifier.fillMaxWidth(),
                    testTag = "vpn_subscription_add",
                )
                Spacer(Modifier.height(12.dp))
            }
            if (state.subscriptionRows.isEmpty()) {
                item {
                    EmptyState(
                        title = "No subscriptions",
                        body = "Add an HTTPS subscription URL to fetch servers.",
                        testTag = "vpn_subscriptions_empty",
                    )
                }
            } else {
                items(state.subscriptionRows, key = { it.id }) { row ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpenPage(row.id) }
                            .padding(vertical = 10.dp)
                            .testTag("vpn_subscription_row_${row.id}"),
                    ) {
                        Text(text = row.name, style = TaildotsStyles.body, color = colors.text)
                        Text(
                            text = "${row.entryCount} server${if (row.entryCount == 1) "" else "s"} · ${formatSubscriptionTime(row.updatedAt)}",
                            style = TaildotsStyles.bodySmall,
                            color = colors.muted,
                        )
                        if (row.error != null) {
                            Text(text = row.error, style = TaildotsStyles.bodySmall, color = colors.signal)
                        }
                        if (row.pendingReview) {
                            Text(text = "Changes pending review", style = TaildotsStyles.bodySmall, color = colors.signal)
                        }
                    }
                    Hairline()
                }
            }
        }
    }
}

private fun formatSubscriptionTime(at: Long): String =
    if (at <= 0L) "never" else DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(at))

@Composable
private fun SitesSection(
    state: VpnUiState,
    onSitesQueryChange: (String) -> Unit,
    onOpenAddSite: () -> Unit,
    onOpenSiteEditor: (String) -> Unit,
    onOpenSiteImport: () -> Unit,
    onUndoSiteImport: () -> Unit,
) {
    val colors = LocalTaildotsColors.current
    SectionLabel("Websites")
    Spacer(Modifier.height(8.dp))
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = "Configured websites: ${state.siteCount}",
            style = TaildotsStyles.bodySmall,
            color = colors.muted,
            modifier = Modifier.weight(1f).testTag("vpn_sites_summary"),
        )
        PillButton(text = "Add website", onClick = onOpenAddSite, testTag = "vpn_sites_add")
    }
    Spacer(Modifier.height(6.dp))
    PillButton(
        text = "Import list",
        onClick = onOpenSiteImport,
        modifier = Modifier.fillMaxWidth(),
        testTag = "vpn_sites_import",
    )
    if (state.siteUndoVisible) {
        Spacer(Modifier.height(6.dp))
        InfoBanner(message = "Website list imported.", testTag = "vpn_sites_imported")
        Spacer(Modifier.height(6.dp))
        PillButton(text = "Undo", onClick = onUndoSiteImport, testTag = "vpn_sites_undo")
    }
    if (state.sitesNotice != null) {
        Spacer(Modifier.height(6.dp))
        InfoBanner(message = state.sitesNotice, testTag = "vpn_sites_notice")
    }
    Spacer(Modifier.height(8.dp))
    if (state.siteRows.any { it.key != BLOCK }) {
        QuietTextField(
            value = state.sitesQuery,
            onValueChange = onSitesQueryChange,
            placeholder = "Search websites",
            testTag = "vpn_sites_search",
        )
        Spacer(Modifier.height(8.dp))
    }
    if (state.siteRows.isEmpty()) {
        EmptyState(
            title = "No website rules",
            body = "Add a website or import a hosts list to route or block domains.",
            testTag = "vpn_sites_empty",
        )
    } else {
        val query = state.sitesQuery.trim()
        val visible = state.siteRows.filter { query.isEmpty() || it.key.contains(query, true) || it.targetLabel.contains(query, true) }
        if (visible.isEmpty()) {
            EmptyState(
                title = "No websites match",
                body = "Try another search.",
                testTag = "vpn_sites_no_match",
            )
        } else {
            visible.forEach { row ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("vpn_site_${row.key}")
                        .clickable { onOpenSiteEditor(row.key) }
                        .padding(vertical = 10.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(text = row.key, style = TaildotsStyles.body, color = colors.text, modifier = Modifier.weight(1f))
                        RouteBadge(row.targetBadge, "vpn_site_badge_${row.key}")
                    }
                    Text(text = row.targetLabel, style = TaildotsStyles.bodySmall, color = colors.muted)
                    if (row.unavailableReason != null) {
                        Text(
                            text = row.unavailableReason,
                            style = TaildotsStyles.bodySmall,
                            color = colors.signal,
                            modifier = Modifier.testTag("vpn_site_unavailable_${row.key}"),
                        )
                    }
                }
                Hairline()
            }
        }
    }
}

@Composable
private fun SitesFlow(
    state: VpnUiState,
    onBack: () -> Unit,
    onQueryChange: (String) -> Unit,
    onOpenAdd: () -> Unit,
    onOpenEditor: (String) -> Unit,
    onSiteInputChange: (String) -> Unit,
    onSelectTarget: (String) -> Unit,
    onConfirmShared: () -> Unit,
    onSave: () -> Unit,
    onRemove: (String) -> Unit,
    onOpenImport: () -> Unit,
    onImportTextChange: (String) -> Unit,
    onConfirmImport: () -> Unit,
    onConfirmImportShared: () -> Unit,
    onUndo: () -> Unit,
) {
    val colors = LocalTaildotsColors.current
    when {
        state.siteImportVisible -> LazyColumn(modifier = Modifier.fillMaxSize().testTag("vpn_site_import")) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    PillButton(text = "Back", onClick = onBack, icon = R.drawable.ic_back, testTag = "vpn_site_import_back")
                    DotMatrixTitle(text = "Import list", modifier = Modifier.weight(1f))
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    text = "One website per line, or a hosts list. Every valid entry is added as Block.",
                    style = TaildotsStyles.bodySmall,
                    color = colors.muted,
                )
                Spacer(Modifier.height(8.dp))
                QuietTextField(
                    value = state.siteImportText,
                    onValueChange = onImportTextChange,
                    placeholder = "example.com\n0.0.0.0 ads.example.com",
                    error = state.siteImportError,
                    testTag = "vpn_site_import_text",
                )
                val preview = state.siteImportPreview
                if (preview != null) {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = "${preview.newCount} new · ${preview.changedCount} changed · ${preview.duplicateCount} duplicate · ${preview.skipped} skipped · ${preview.totalAfter} total",
                        style = TaildotsStyles.bodySmall,
                        color = colors.text,
                        modifier = Modifier.testTag("vpn_site_import_preview"),
                    )
                    if (preview.shared.isNotEmpty()) {
                        Spacer(Modifier.height(6.dp))
                        InfoBanner(
                            message = "Shared endings in this list: ${preview.shared.joinToString(", ")}. They cover every name under them.",
                            testTag = "vpn_site_import_shared",
                        )
                        Spacer(Modifier.height(6.dp))
                        PillButton(
                            text = "Accept shared endings",
                            onClick = onConfirmImportShared,
                            style = if (state.siteConfirmShared) PillStyle.Active else PillStyle.Idle,
                            testTag = "vpn_site_import_shared_confirm",
                        )
                    }
                    if (preview.totalAfter > Sites.MAX) {
                        Spacer(Modifier.height(6.dp))
                        ErrorBanner(
                            message = "The list would exceed ${Sites.MAX_TEXT} websites. Remove some lines first.",
                            testTag = "vpn_site_import_limit",
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                PillButton(
                    text = "Import as Block",
                    onClick = onConfirmImport,
                    enabled = !state.providerBusy && preview != null && preview.newCount + preview.changedCount > 0,
                    style = PillStyle.Active,
                    modifier = Modifier.fillMaxWidth(),
                    testTag = "vpn_site_import_confirm",
                )
            }
        }
        state.siteDialogVisible -> LazyColumn(modifier = Modifier.fillMaxSize().testTag("vpn_site_dialog")) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    PillButton(text = "Back", onClick = onBack, icon = R.drawable.ic_back, testTag = "vpn_site_dialog_back")
                    DotMatrixTitle(
                        text = if (state.siteDialogKey != null) "Edit website" else "Add website",
                        modifier = Modifier.weight(1f),
                    )
                }
                Spacer(Modifier.height(10.dp))
                QuietTextField(
                    value = state.siteInput,
                    onValueChange = onSiteInputChange,
                    placeholder = "example.com",
                    error = state.siteInputError,
                    testTag = "vpn_site_input",
                )
                if (state.siteSharedWarning != null) {
                    Spacer(Modifier.height(8.dp))
                    InfoBanner(message = state.siteSharedWarning, testTag = "vpn_site_shared_warning")
                    Spacer(Modifier.height(6.dp))
                    PillButton(
                        text = "Save with shared ending",
                        onClick = onConfirmShared,
                        style = if (state.siteConfirmShared) PillStyle.Active else PillStyle.Idle,
                        testTag = "vpn_site_shared_confirm",
                    )
                }
                Spacer(Modifier.height(10.dp))
                Text(text = "Send this website to", style = TaildotsStyles.label, color = colors.muted)
                Spacer(Modifier.height(6.dp))
                val choices = buildList {
                    add(Triple(BLOCK, "Block", "BLOCK"))
                    add(Triple(DIRECT, "Direct", "DIRECT"))
                    state.routes.filter { it.kind != app.taildots.vpn.ROUTE_KIND_SOCKS5 }.forEach { r ->
                        add(Triple(r.id, r.name, r.badge))
                    }
                }
                choices.forEach { (id, label, badge) ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .selectable(selected = state.siteTarget == id, role = Role.RadioButton, onClick = { onSelectTarget(id) })
                            .padding(vertical = 8.dp)
                            .testTag("vpn_site_target_$id"),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RouteBadge(badge, "vpn_site_target_badge_$id")
                        Spacer(Modifier.size(8.dp))
                        Text(text = label, style = TaildotsStyles.body, color = colors.text, modifier = Modifier.weight(1f))
                        if (state.siteTarget == id) {
                            Text(text = "SELECTED", style = TaildotsStyles.label, color = colors.muted)
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "A rule covers the website and all its subdomains. Routes cannot be phone proxies.",
                    style = TaildotsStyles.bodySmall,
                    color = colors.muted,
                )
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (state.siteDialogKey != null) {
                        PillButton(
                            text = "Remove",
                            onClick = { onRemove(state.siteDialogKey) },
                            enabled = !state.providerBusy,
                            style = PillStyle.Signal,
                            testTag = "vpn_site_remove",
                        )
                    }
                    PillButton(
                        text = "Save",
                        onClick = onSave,
                        enabled = !state.providerBusy,
                        style = PillStyle.Active,
                        modifier = Modifier.fillMaxWidth(),
                        testTag = "vpn_site_save",
                    )
                }
            }
        }
        else -> LazyColumn(modifier = Modifier.fillMaxSize().testTag("vpn_sites_screen")) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    PillButton(text = "Back", onClick = onBack, icon = R.drawable.ic_back, testTag = "vpn_sites_back")
                    DotMatrixTitle(text = "Websites", modifier = Modifier.weight(1f))
                }
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PillButton(text = "Add website", onClick = onOpenAdd, modifier = Modifier.weight(1f), testTag = "vpn_sites_screen_add")
                    PillButton(text = "Import list", onClick = onOpenImport, modifier = Modifier.weight(1f), testTag = "vpn_sites_screen_import")
                }
                if (state.siteUndoVisible) {
                    Spacer(Modifier.height(8.dp))
                    InfoBanner(message = "Website list imported.", testTag = "vpn_sites_screen_imported")
                    Spacer(Modifier.height(6.dp))
                    PillButton(text = "Undo", onClick = onUndo, testTag = "vpn_sites_screen_undo")
                }
                if (state.sitesNotice != null) {
                    Spacer(Modifier.height(8.dp))
                    InfoBanner(message = state.sitesNotice, testTag = "vpn_sites_screen_notice")
                }
                Spacer(Modifier.height(10.dp))
                QuietTextField(
                    value = state.sitesQuery,
                    onValueChange = onQueryChange,
                    placeholder = "Search websites",
                    testTag = "vpn_sites_screen_search",
                )
                Spacer(Modifier.height(10.dp))
            }
            if (state.siteRows.isEmpty()) {
                item {
                    EmptyState(
                        title = "No website rules",
                        body = "Add a website or import a hosts list to route or block domains.",
                        testTag = "vpn_sites_screen_empty",
                    )
                }
            } else {
                items(state.siteRows, key = { it.key }) { row ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("vpn_site_row_${row.key}")
                            .clickable { onOpenEditor(row.key) }
                            .padding(vertical = 10.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(text = row.key, style = TaildotsStyles.body, color = colors.text, modifier = Modifier.weight(1f))
                            RouteBadge(row.targetBadge, "vpn_site_row_badge_${row.key}")
                        }
                        Text(text = row.targetLabel, style = TaildotsStyles.bodySmall, color = colors.muted)
                        if (row.unavailableReason != null) {
                            Text(text = row.unavailableReason, style = TaildotsStyles.bodySmall, color = colors.signal)
                        }
                    }
                    Hairline()
                }
            }
        }
    }
}

@Composable
private fun ProtectionFlow(
    state: VpnUiState,
    onOpenLocalNames: () -> Unit,
    onBack: () -> Unit,
    onSelectFilter: (String?) -> Unit,
    onValueChange: (String) -> Unit,
    onDismissValue: () -> Unit,
    onSaveValue: () -> Unit,
    onRoutesChange: (Boolean) -> Unit,
    onDirectChange: (Boolean) -> Unit,
    onDirectAppsChange: (Boolean) -> Unit,
    onAppOverride: (String, Boolean?) -> Unit = { _, _ -> },
    onOpenAppPicker: () -> Unit = {},
    onCloseAppPicker: () -> Unit = {},
    onAppQueryChange: (String) -> Unit = {},
    onRetryAppPicker: () -> Unit = {},
) {
    val colors = LocalTaildotsColors.current
    if (state.filterAppPickerVisible) {
        LazyColumn(modifier = Modifier.fillMaxSize().testTag("vpn_filter_app_picker")) {
            item(key = "picker_header") {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        PillButton(text = "Back", onClick = onCloseAppPicker, icon = R.drawable.ic_back, testTag = "vpn_filter_app_picker_back")
                        DotMatrixTitle(text = "Direct app exceptions", modifier = Modifier.weight(1f))
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = "Only apps assigned to Direct can be set through or outside taildots for the filter.",
                        style = TaildotsStyles.bodySmall,
                        color = colors.muted,
                    )
                    Spacer(Modifier.height(8.dp))
                    QuietTextField(
                        value = state.filterAppQuery,
                        onValueChange = onAppQueryChange,
                        placeholder = "Search Direct apps",
                        testTag = "vpn_filter_app_search",
                    )
                    Spacer(Modifier.height(8.dp))
                }
            }
            if (state.filterAppPickerLoading) {
                item(key = "picker_loading") {
                    LoadingState(label = "Loading installed apps", testTag = "vpn_filter_app_loading")
                }
            }
            if (state.filterAppPickerError != null) {
                item(key = "picker_error") {
                    Column {
                        ErrorBanner(message = state.filterAppPickerError, testTag = "vpn_filter_app_error")
                        Spacer(Modifier.height(8.dp))
                        PillButton(text = "Try again", onClick = onRetryAppPicker, testTag = "vpn_filter_app_retry")
                    }
                }
            }
            if (!state.filterAppPickerLoading && state.filterAppPickerError == null && state.filterAppPickerRows.isEmpty()) {
                item(key = "picker_empty") {
                    EmptyState(
                        title = "No Direct apps",
                        body = "Assign apps to Direct in the Apps tab, then choose which ones pass through taildots for the filter.",
                        testTag = "vpn_filter_app_empty",
                    )
                }
            }
            items(state.filterAppPickerRows, key = { "filter_" + it.packageName }) { row ->
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp).testTag("vpn_filter_picker_app_${row.packageName}"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(text = row.label, style = TaildotsStyles.body, color = colors.text)
                        Text(
                            text = if (row.through) "Through taildots, with this filter" else "Outside taildots, phone DNS",
                            style = TaildotsStyles.bodySmall,
                            color = colors.muted,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        PillButton(
                            text = "Outside",
                            onClick = { onAppOverride(row.packageName, false) },
                            enabled = !state.filterBusy,
                            style = if (!row.through) PillStyle.Active else PillStyle.Idle,
                            testTag = "vpn_filter_picker_outside_${row.packageName}",
                        )
                        PillButton(
                            text = "Through",
                            onClick = { onAppOverride(row.packageName, true) },
                            enabled = !state.filterBusy,
                            style = if (row.through) PillStyle.Active else PillStyle.Idle,
                            testTag = "vpn_filter_picker_through_${row.packageName}",
                        )
                    }
                }
                Hairline()
            }
        }
        return
    }
    LazyColumn(modifier = Modifier.fillMaxSize().testTag("vpn_protection_screen")) {
        item(key = "header") {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    PillButton(text = "Back", onClick = onBack, icon = R.drawable.ic_back, testTag = "vpn_protection_back")
                    DotMatrixTitle(text = "Protection", modifier = Modifier.weight(1f))
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    text = state.filterSummary,
                    style = TaildotsStyles.body,
                    color = colors.text,
                    modifier = Modifier.testTag("vpn_protection_current"),
                )
                if (state.filterNotApplied) {
                    Spacer(Modifier.height(6.dp))
                    InfoBanner(message = "This filter is selected but no scope applies it yet.", testTag = "vpn_protection_not_applied")
                }
                val filterError = state.filterError
                if (filterError != null) {
                    Spacer(Modifier.height(6.dp))
                    ErrorBanner(message = filterError, testTag = "vpn_protection_error")
                }
                val providerNote = state.filterProviderNote
                if (providerNote != null) {
                    Spacer(Modifier.height(6.dp))
                    InfoBanner(message = providerNote, testTag = "vpn_protection_provider_note")
                }
                Spacer(Modifier.height(12.dp))
                PillButton(
                    text = "Local names" + if (state.localNameRules.isNotEmpty()) " (${state.localNameRules.size})" else "",
                    onClick = onOpenLocalNames,
                    modifier = Modifier.fillMaxWidth(),
                    testTag = "vpn_local_names_entry",
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = localNamesSummary(state),
                    style = TaildotsStyles.bodySmall,
                    color = colors.muted,
                    modifier = Modifier.testTag("vpn_local_names_summary"),
                )
                val hubLine = state.localNamesHubLine
                if (hubLine != null) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = hubLine,
                        style = TaildotsStyles.bodySmall,
                        color = colors.muted,
                        modifier = Modifier.testTag("vpn_local_names_hub_line"),
                    )
                }
                Spacer(Modifier.height(12.dp))
                SectionLabel("DNS filter")
                Spacer(Modifier.height(6.dp))
            }
        }
        items(state.filterOptions, key = { it.id ?: "none" }) { option ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .selectable(
                        selected = option.selected,
                        role = Role.RadioButton,
                        onClick = { onSelectFilter(option.id) },
                    )
                    .padding(vertical = 10.dp)
                    .testTag("vpn_filter_option_${option.id ?: "none"}"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(text = option.name, style = TaildotsStyles.body, color = colors.text)
                    Text(text = option.description, style = TaildotsStyles.bodySmall, color = colors.muted)
                    if (option.detail != null) {
                        Text(text = option.detail, style = TaildotsStyles.bodySmall, color = colors.muted)
                    }
                }
                if (option.selected) {
                    Text(text = "SELECTED", style = TaildotsStyles.label, color = colors.muted, modifier = Modifier.testTag("vpn_filter_selected_${option.id ?: "none"}"))
                }
            }
            Hairline()
        }
        val selectedId = state.filterOptions.firstOrNull { it.selected }?.id
        if (selectedId != null) {
            item(key = "scopes") {
                Column {
                    Spacer(Modifier.height(12.dp))
                    SectionLabel("Where it applies")
                    Spacer(Modifier.height(6.dp))
                    PillToggle(
                        label = "VPN routes",
                        checked = state.filterRoutes,
                        onCheckedChange = onRoutesChange,
                        modifier = Modifier.fillMaxWidth(),
                        testTag = "vpn_filter_scope_routes",
                    )
                    Text(
                        text = if (state.filterRoutes) {
                            "Replaces each provider's own blocking" + if (state.filterProviders.isNotEmpty()) " (${state.filterProviders.joinToString()})" else ""
                        } else {
                            "Off · each route uses its provider's own DNS and blocking"
                        },
                        style = TaildotsStyles.bodySmall,
                        color = colors.muted,
                        modifier = Modifier.testTag("vpn_filter_scope_routes_desc"),
                    )
                    Spacer(Modifier.height(8.dp))
                    PillToggle(
                        label = "Direct traffic through taildots",
                        checked = state.filterDirect,
                        onCheckedChange = onDirectChange,
                        modifier = Modifier.fillMaxWidth(),
                        testTag = "vpn_filter_scope_direct",
                    )
                    Text(
                        text = "Apps that follow a Direct default route",
                        style = TaildotsStyles.bodySmall,
                        color = colors.muted,
                        modifier = Modifier.testTag("vpn_filter_scope_direct_desc"),
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(text = "Direct apps", style = TaildotsStyles.label, color = colors.muted)
                    Spacer(Modifier.height(4.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PillButton(
                            text = "Outside taildots",
                            onClick = { onDirectAppsChange(false) },
                            style = if (!state.filterDirectApps) PillStyle.Active else PillStyle.Idle,
                            modifier = Modifier.weight(1f),
                            testTag = "vpn_filter_direct_apps_outside",
                        )
                        PillButton(
                            text = "Through taildots",
                            onClick = { onDirectAppsChange(true) },
                            style = if (state.filterDirectApps) PillStyle.Active else PillStyle.Idle,
                            modifier = Modifier.weight(1f),
                            testTag = "vpn_filter_direct_apps_through",
                        )
                    }
                    Text(
                        text = "Through taildots apps still go straight out, but their lookups use this filter. Apps passing through can see a VPN is on, which some banking and streaming apps refuse.",
                        style = TaildotsStyles.bodySmall,
                        color = colors.muted,
                        modifier = Modifier.testTag("vpn_filter_direct_apps_note"),
                    )
                    val directNote = state.filterDirectNote
                    if (directNote != null) {
                        Spacer(Modifier.height(6.dp))
                        InfoBanner(message = directNote, testTag = "vpn_filter_direct_note")
                    }
                    if (state.filterDirectPkgs.isNotEmpty() && state.filterDirectApps) {
                        Spacer(Modifier.height(8.dp))
                        PillButton(
                            text = "Choose Direct apps",
                            onClick = onOpenAppPicker,
                            modifier = Modifier.fillMaxWidth(),
                            testTag = "vpn_filter_direct_apps_picker",
                        )
                    }
                    if (state.filterDirectAppRows.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        Text(text = "Direct app exceptions", style = TaildotsStyles.label, color = colors.muted)
                        state.filterDirectAppRows.forEach { row ->
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp).testTag("vpn_filter_app_${row.packageName}"),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(text = row.label, style = TaildotsStyles.body, color = colors.text)
                                    Text(
                                        text = if (row.through) "Through taildots, with this filter" else "Outside taildots, phone DNS",
                                        style = TaildotsStyles.bodySmall,
                                        color = colors.muted,
                                    )
                                }
                                PillButton(
                                    text = if (row.through) "Outside" else "Through",
                                    onClick = { onAppOverride(row.packageName, !row.through) },
                                    enabled = !state.filterBusy,
                                    testTag = "vpn_filter_app_toggle_${row.packageName}",
                                )
                            }
                        }
                    }
                    if (state.filterPrivateDnsHint != null) {
                        Spacer(Modifier.height(8.dp))
                        InfoBanner(
                            message = "Android Private DNS name: ${state.filterPrivateDnsHint}",
                            testTag = "vpn_filter_private_dns_hint",
                        )
                    }
                    Spacer(Modifier.height(16.dp))
                }
            }
        }
    }
    val dialogId = state.filterValueDialogId
    if (dialogId != null) {
        QuietDialog(
            title = if (dialogId == "nextdns") "NextDNS profile" else "Own DNS server",
            onDismiss = onDismissValue,
            modifier = Modifier.testTag("vpn_filter_value_dialog"),
            actions = {
                PillButton(text = "Cancel", onClick = onDismissValue, testTag = "vpn_filter_value_cancel")
                PillButton(text = "Save", onClick = onSaveValue, enabled = !state.filterBusy, style = PillStyle.Active, testTag = "vpn_filter_value_save")
            },
        ) {
            QuietTextField(
                value = state.filterValueInput,
                onValueChange = onValueChange,
                placeholder = if (dialogId == "nextdns") "Profile ID" else "https://dns.example/dns-query",
                error = state.filterValueError,
                testTag = "vpn_filter_value_input",
            )
            if (dialogId == Filters.OWN) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "A plain IPv4 address is not encrypted.",
                    style = TaildotsStyles.bodySmall,
                    color = colors.muted,
                )
            }
        }
    }
}

private fun localNamesSummary(state: VpnUiState): String {
    val parts = buildList {
        if (state.localNameRules.isNotEmpty()) add("${state.localNameRules.size} of yours")
        if (state.tailnetRows.isNotEmpty()) add("${state.tailnetRows.size} from your tailnet")
        if (state.localNameBrokenCount > 0) add("${state.localNameBrokenCount} not working")
    }
    return parts.joinToString(" · ").ifEmpty { "None yet" }
}

@Composable
private fun LocalNamesFlow(
    state: VpnUiState,
    onBack: () -> Unit,
    onOpenAdd: () -> Unit,
    onOpenEdit: (String) -> Unit,
    onInputChange: (String) -> Unit,
    onServerChange: (String) -> Unit,
    onSelectVia: (String) -> Unit,
    onDismissDialog: () -> Unit,
    onSave: () -> Unit,
    onRemove: () -> Unit,
    onTailnetToggle: (Boolean) -> Unit,
    onOpenRoutes: (() -> Unit)? = null,
) {
    val colors = LocalTaildotsColors.current
    if (state.localNameDialogVisible) {
        val editing = state.localNameOriginal != null
        val ready = !state.providerBusy && state.localNameInput.isNotBlank() && state.localNameServer.isNotBlank() &&
            state.localNameError == null && state.localNameServerError == null && state.localNameRoutes.isNotEmpty()
        LazyColumn(modifier = Modifier.fillMaxSize().testTag("vpn_local_name_dialog")) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    PillButton(text = "Back", onClick = onBack, icon = R.drawable.ic_back, testTag = "vpn_local_name_back")
                    DotMatrixTitle(
                        text = if (editing) "Edit local name" else "Add local name",
                        modifier = Modifier.weight(1f),
                    )
                }
                Spacer(Modifier.height(10.dp))
                SectionLabel("Names ending in")
                Spacer(Modifier.height(4.dp))
                QuietTextField(
                    value = state.localNameInput,
                    onValueChange = onInputChange,
                    placeholder = "lan or home.arpa",
                    error = state.localNameError,
                    testTag = "vpn_local_name_suffix",
                )
                val warning = state.localNameWarning
                if (warning != null) {
                    Spacer(Modifier.height(6.dp))
                    InfoBanner(message = warning, testTag = "vpn_local_name_warning")
                }
                Spacer(Modifier.height(8.dp))
                SectionLabel("Answered by")
                Spacer(Modifier.height(4.dp))
                QuietTextField(
                    value = state.localNameServer,
                    onValueChange = onServerChange,
                    placeholder = "192.168.1.1",
                    error = state.localNameServerError,
                    testTag = "vpn_local_name_server",
                )
                Spacer(Modifier.height(10.dp))
                Text(text = "Tunnel", style = TaildotsStyles.label, color = colors.muted)
                Spacer(Modifier.height(4.dp))
                if (state.localNameRoutes.isEmpty()) {
                    Text(
                        text = "Set up a Tailscale/Tailnet route or a WireGuard route first in Routes.",
                        style = TaildotsStyles.bodySmall,
                        color = colors.signal,
                        modifier = Modifier.testTag("vpn_local_name_no_tunnel"),
                    )
                } else {
                    state.localNameRoutes.forEach { (id, name) ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .selectable(
                                    selected = state.localNameVia == id,
                                    role = Role.RadioButton,
                                    onClick = { onSelectVia(id) },
                                )
                                .padding(vertical = 8.dp)
                                .testTag("vpn_local_name_via_$id"),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(text = name, style = TaildotsStyles.body, color = colors.text, modifier = Modifier.weight(1f))
                            if (state.localNameVia == id) {
                                Text(text = "SELECTED", style = TaildotsStyles.label, color = colors.muted)
                            }
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                val deleteNote = state.localNameDeleteNote
                if (editing && deleteNote != null) {
                    InfoBanner(message = deleteNote, testTag = "vpn_local_name_delete_note")
                    Spacer(Modifier.height(8.dp))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (editing) {
                        PillButton(
                            text = "Delete",
                            onClick = onRemove,
                            enabled = !state.providerBusy,
                            style = PillStyle.Signal,
                            testTag = "vpn_local_name_delete",
                        )
                    }
                    PillButton(
                        text = "Cancel",
                        onClick = onDismissDialog,
                        enabled = !state.providerBusy,
                        testTag = "vpn_local_name_cancel",
                    )
                    PillButton(
                        text = "Save",
                        onClick = onSave,
                        enabled = ready,
                        style = PillStyle.Active,
                        modifier = Modifier.weight(1f),
                        testTag = "vpn_local_name_save",
                    )
                }
                val notice = state.localNameNotice
                if (notice != null) {
                    Spacer(Modifier.height(8.dp))
                    InfoBanner(message = notice, testTag = "vpn_local_name_notice")
                }
            }
        }
    } else {
        val noTunnel = state.localNameRoutes.isEmpty()
        val atLimit = state.localNameRules.size >= DnsRules.MAX
        LazyColumn(modifier = Modifier.fillMaxSize().testTag("vpn_local_names_screen")) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    PillButton(text = "Back", onClick = onBack, icon = R.drawable.ic_back, testTag = "vpn_local_names_back")
                    DotMatrixTitle(text = "Local names", modifier = Modifier.weight(1f))
                }
                Spacer(Modifier.height(10.dp))
                SectionLabel("Your rules")
                Spacer(Modifier.height(6.dp))
                val listError = state.localNameListError
                if (listError != null) {
                    ErrorBanner(message = listError, testTag = "vpn_local_names_error")
                    Spacer(Modifier.height(6.dp))
                }
                if (noTunnel) {
                    InfoBanner(
                        message = "Set up a Tailscale/Tailnet route or a WireGuard route first.",
                        testTag = "vpn_local_names_no_tunnel",
                    )
                    Spacer(Modifier.height(6.dp))
                    PillButton(
                        text = "Open Routes",
                        onClick = { onOpenRoutes?.invoke() },
                        enabled = onOpenRoutes != null,
                        modifier = Modifier.fillMaxWidth(),
                        testTag = "vpn_local_names_open_routes",
                    )
                } else if (atLimit) {
                    Text(
                        text = "You can keep up to 32.",
                        style = TaildotsStyles.bodySmall,
                        color = colors.muted,
                        modifier = Modifier.testTag("vpn_local_names_limit"),
                    )
                } else {
                    PillButton(
                        text = "Add names",
                        onClick = onOpenAdd,
                        modifier = Modifier.fillMaxWidth(),
                        testTag = "vpn_local_names_add",
                    )
                }
                val notice = state.localNameNotice
                if (notice != null) {
                    Spacer(Modifier.height(6.dp))
                    InfoBanner(message = notice, testTag = "vpn_local_names_notice")
                }
                Spacer(Modifier.height(8.dp))
            }
            if (state.localNameRules.isEmpty()) {
                if (!noTunnel) {
                    item {
                        EmptyState(
                            title = "No local rules",
                            body = "Answer a local name ending through a Tailnet or WireGuard route.",
                            testTag = "vpn_local_names_empty",
                        )
                    }
                }
            } else {
                items(state.localNameRules, key = { it.name }) { rule ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpenEdit(rule.name) }
                            .padding(vertical = 10.dp)
                            .testTag("vpn_local_name_row_${rule.name}"),
                    ) {
                        Text(text = rule.name, style = TaildotsStyles.body, color = colors.text)
                        Text(
                            text = "${rule.server} via ${rule.viaLabel} · ${rule.state}",
                            style = TaildotsStyles.bodySmall,
                            color = if (rule.unavailable) colors.signal else colors.muted,
                            modifier = Modifier.testTag("vpn_local_name_state_${rule.name}"),
                        )
                        if (rule.publicWarning != null) {
                            Text(
                                text = rule.publicWarning,
                                style = TaildotsStyles.bodySmall,
                                color = colors.muted,
                                modifier = Modifier.testTag("vpn_local_name_warning_${rule.name}"),
                            )
                        }
                    }
                    Hairline()
                }
            }
            if (state.tailnetAvailable) {
                item {
                    Spacer(Modifier.height(14.dp))
                    SectionLabel("From your tailnet")
                    Spacer(Modifier.height(6.dp))
                    PillToggle(
                        label = "Use your tailnet's rules",
                        checked = state.tailnetDnsEnabled && !state.tailnetReachOff,
                        onCheckedChange = onTailnetToggle,
                        enabled = !state.tailnetReachOff,
                        modifier = Modifier.fillMaxWidth(),
                        testTag = "vpn_tailnet_dns_toggle",
                    )
                    if (state.tailnetReachOff) {
                        Spacer(Modifier.height(4.dp))
                        InfoBanner(message = "Off while Tailscale is off. Turn on a Tailscale route to use them.", testTag = "vpn_tailnet_dns_reach_off")
                    }
                    Text(
                        text = "Set by your tailnet's admin, read here and changed in Tailscale.",
                        style = TaildotsStyles.bodySmall,
                        color = colors.muted,
                        modifier = Modifier.testTag("vpn_tailnet_dns_note"),
                    )
                    val tailnetSummary = state.tailnetSummary
                    if (tailnetSummary != null) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = tailnetSummary,
                            style = TaildotsStyles.bodySmall,
                            color = colors.muted,
                            modifier = Modifier.testTag("vpn_tailnet_dns_summary"),
                        )
                    }
                    val tailnetNotice = state.tailnetDnsNotice
                    if (tailnetNotice != null) {
                        Spacer(Modifier.height(6.dp))
                        InfoBanner(message = tailnetNotice, testTag = "vpn_tailnet_dns_notice")
                    }
                    if (state.tailnetRows.isEmpty()) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = if (state.tailnetDnsNotice == "Your tailnet hasn't set any.") "Your tailnet hasn't set any." else "Not read from Tailscale yet.",
                            style = TaildotsStyles.bodySmall,
                            color = colors.muted,
                            modifier = Modifier.testTag("vpn_tailnet_dns_empty"),
                        )
                    } else {
                        state.tailnetRows.forEach { row ->
                            Column(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp).testTag("vpn_tailnet_dns_row_${row.names}")) {
                                Text(text = row.names, style = TaildotsStyles.body, color = colors.text)
                                Text(
                                    text = "${row.server} · ${row.state}",
                                    style = TaildotsStyles.bodySmall,
                                    color = if (row.refused) colors.signal else colors.muted,
                                    modifier = Modifier.testTag("vpn_tailnet_dns_state_${row.names}"),
                                )
                            }
                            Hairline()
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                }
            }
            item {
                Text(
                    text = "If you and your tailnet both have a rule for the same names, yours is used. When a tunnel is off, its names don't resolve: they never go to another server. These names skip the DNS filter; blocked websites stay blocked.",
                    style = TaildotsStyles.bodySmall,
                    color = colors.muted,
                    modifier = Modifier.testTag("vpn_local_names_note"),
                )
                Spacer(Modifier.height(20.dp))
            }
        }
    }
}
