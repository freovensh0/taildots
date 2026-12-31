package app.taildots.presentation.vpn

import android.content.Intent
import android.graphics.Bitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.taildots.core.CoreBridgeProvider
import app.taildots.core.CoreJson
import app.taildots.core.TailnetStatus
import app.taildots.vpn.DIRECT
import app.taildots.vpn.Manual
import app.taildots.vpn.ROUTE_KIND_OPENVPN
import app.taildots.vpn.ROUTE_KIND_SHADOWSOCKS
import app.taildots.vpn.ROUTE_KIND_SOCKS5
import app.taildots.vpn.ROUTE_KIND_TAILNET
import app.taildots.vpn.ROUTE_KIND_TAILSCALE_EXIT
import app.taildots.vpn.ROUTE_KIND_WIREGUARD
import app.taildots.vpn.ROUTE_KIND_PROVIDER
import app.taildots.vpn.SsProfile
import app.taildots.vpn.VpnProviderFacts
import app.taildots.vpn.VpnProviderResult
import app.taildots.vpn.provider.AUTO
import app.taildots.vpn.provider.AUTO_PROTOCOL
import app.taildots.vpn.provider.COMMON_DEFAULTS
import app.taildots.vpn.provider.JUNK_OPT_UI
import app.taildots.vpn.provider.MTU_OPT
import app.taildots.vpn.provider.MTU_OPT_UI
import app.taildots.vpn.provider.PROTECT
import app.taildots.vpn.provider.ProviderChoice
import app.taildots.vpn.provider.ProviderCountry
import app.taildots.vpn.provider.ProviderField
import app.taildots.vpn.provider.ProviderLocation
import app.taildots.vpn.provider.ProviderOpt
import app.taildots.vpn.provider.ProviderServer
import app.taildots.vpn.provider.ProviderStore
import app.taildots.vpn.provider.Providers
import app.taildots.vpn.provider.THIRD_PARTY_OPT
import app.taildots.vpn.ROUTE_KIND_CONFIG
import app.taildots.vpn.BLOCK
import app.taildots.vpn.Sites
import app.taildots.vpn.Filters
import app.taildots.vpn.FilterDns
import app.taildots.vpn.VpnFilter
import app.taildots.vpn.DnsRule
import app.taildots.vpn.DnsRules
import app.taildots.vpn.Via
import app.taildots.vpn.NetworkProfiles
import app.taildots.vpn.AutoSwitch
import app.taildots.vpn.SwitchRules
import app.taildots.vpn.WifiNames
import app.taildots.vpn.WifiStatus
import app.taildots.vpn.TailnetDns
import app.taildots.vpn.TsDns
import app.taildots.vpn.ROUTE_KIND_TAILNET
import app.taildots.vpn.config.ConfigImport
import app.taildots.vpn.config.ImportedConfig
import app.taildots.vpn.config.QrDecode
import app.taildots.vpn.config.QrResult
import app.taildots.vpn.config.SubscriptionSource
import app.taildots.vpn.config.Subscriptions
import app.taildots.vpn.VpnAppSource
import app.taildots.vpn.VpnAppPlan
import app.taildots.vpn.VpnAppResult
import app.taildots.vpn.VpnApps
import app.taildots.vpn.VpnCompanionAppSource
import app.taildots.vpn.VpnCompanionGateway
import app.taildots.vpn.VpnController
import app.taildots.vpn.VpnPhase
import app.taildots.vpn.VpnProfile
import app.taildots.vpn.VpnProfileResult
import app.taildots.vpn.VpnRoute
import app.taildots.vpn.VpnRouteResult
import app.taildots.vpn.VpnRoutes
import app.taildots.vpn.VpnSetup
import app.taildots.vpn.VpnStateStore
import app.taildots.vpn.VpnStore
import app.taildots.vpn.VpnStoreResult
import app.taildots.vpn.VpnState
import app.taildots.vpn.VpnStoreState
import app.taildots.vpn.WgConf
import app.taildots.vpn.isTailscale
import java.util.Locale
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val INSECURE_TLS_WARNING =
    "This config turns off certificate checks, so someone between you and the server may be able to read or change your traffic. Import it anyway only if you trust the server and the network."

data class VpnProfileRow(
    val id: String,
    val name: String,
    val active: Boolean,
    val ready: Boolean = false,
)

data class VpnSubscriptionRow(
    val id: String,
    val name: String,
    val entryCount: Int,
    val updatedAt: Long,
    val error: String?,
    val pendingReview: Boolean,
)

data class VpnSubscriptionEntryRow(
    val fingerprint: String,
    val protocol: String,
    val badge: String,
    val label: String,
    val insecure: Boolean,
    val selected: Boolean,
    val pending: Boolean,
)

data class NetworkRuleRow(
    val key: String,
    val label: String,
    val subtitle: String?,
    val profileId: String?,
    val profileLabel: String,
    val kind: String = "",
    val named: Boolean = false,
    val ready: Boolean = true,
)

data class NetworkNotSwitchedUi(
    val profileId: String,
    val profileName: String,
    val reason: String,
)

data class WifiReassignUi(
    val name: String,
    val profileId: String,
    val title: String,
    val body: String,
    val confirm: String,
)

data class NetworkProfilesUi(
    val rules: List<NetworkRuleRow> = emptyList(),
    val perWifi: Boolean = false,
    val error: String? = null,
    val visible: Boolean = false,
    val infoVisible: Boolean = false,
    val deleteId: String? = null,
    val deleteNote: String? = null,
    val pickerKey: String? = null,
    val pickerTitle: String = "",
    val pickerChoices: List<Pair<String, String?>> = emptyList(),
    val pickerCurrent: String? = null,
    val typeDialogVisible: Boolean = false,
    val typeInput: String = "",
    val typeError: String? = null,
    val reassign: WifiReassignUi? = null,
    val checks: Triple<Boolean, Boolean, Boolean> = Triple(false, false, false),
    val status: WifiStatus = WifiStatus(),
    val addCurrent: app.taildots.vpn.AddCurrentWifiRow? = null,
    val notSwitched: NetworkNotSwitchedUi? = null,
    val highlightedProfileId: String? = null,
)

data class ViaChoiceRow(
    val routeId: String?,
    val label: String,
    val subtitle: String? = null,
    val oneTunnel: Boolean = false,
    val selected: Boolean = false,
)

data class LocalNameRuleRow(
    val name: String,
    val server: String,
    val viaRouteId: String,
    val viaLabel: String,
    val state: String,
    val unavailable: Boolean,
    val publicWarning: String? = null,
)

data class TailnetDnsRow(
    val names: String,
    val server: String,
    val state: String,
    val refused: Boolean = false,
)

data class FilterOptionRow(
    val id: String?,
    val name: String,
    val description: String,
    val selected: Boolean,
    val detail: String? = null,
)

data class FilterAppRow(
    val packageName: String,
    val label: String,
    val through: Boolean,
    val override: Boolean?,
)

data class SiteRuleRow(
    val key: String,
    val target: String,
    val targetLabel: String,
    val targetBadge: String,
    val unavailableReason: String? = null,
)

data class SiteImportPreviewUi(
    val newCount: Int,
    val changedCount: Int,
    val duplicateCount: Int,
    val skipped: Int,
    val shared: List<String>,
    val totalAfter: Int,
)

data class VpnProviderRow(
    val id: String,
    val name: String,
    val accountLabel: String,
    val status: String,
    val routeCount: Int,
    val signedIn: Boolean,
    val unavailableReason: String? = null,
)

data class VpnProviderOptionUi(
    val key: String,
    val label: String,
    val sub: String,
    val choices: List<ProviderChoice>,
    val selected: String,
    val advanced: Boolean = false,
    val allowsCustom: List<IntRange> = emptyList(),
    val disabledReason: String? = null,
)

data class VpnProviderChallengeUi(
    val provider: String,
    val message: String,
    val field: ProviderField,
    val image: ByteArray? = null,
    val value: String = "",
)

data class VpnProviderSlotsUi(
    val provider: String,
    val message: String,
    val url: String? = null,
    val confirmation: String,
)

data class VpnProviderLocationUi(
    val provider: String,
    val country: String,
    val countryCode: String,
    val city: String? = null,
    val cityKey: String? = null,
    val region: String? = null,
    val label: String,
    val serverCount: Int,
)

data class VpnProviderServerUi(
    val name: String,
    val host: String,
    val load: Int,
    val city: String,
    val country: String,
    val selected: Boolean,
)

data class VpnRouteRow(
    val id: String,
    val name: String,
    val kind: String,
    val exitNodeId: String? = null,
    val exitNodeName: String? = null,
    val exitNodeAddress: String? = null,
    val isDefault: Boolean = false,
    val unavailableReason: String? = null,
    val detail: String? = null,
    val viaTag: String? = null,
    val viaSpoken: String = "",
    val viaBroken: Boolean = false,
    val healthText: String? = null,
    val healthLastMs: Long = 0L,
) {
    val isTailscale: Boolean get() = kind == ROUTE_KIND_TAILNET || kind == ROUTE_KIND_TAILSCALE_EXIT
    val badge: String
        get() = when (kind) {
            ROUTE_KIND_WIREGUARD -> "WG"
            ROUTE_KIND_OPENVPN -> "OV"
            ROUTE_KIND_SHADOWSOCKS -> "SS"
            ROUTE_KIND_SOCKS5 -> "S5"
            ROUTE_KIND_PROVIDER -> "VPN"
            ROUTE_KIND_CONFIG -> "CFG"
            ROUTE_KIND_TAILNET, ROUTE_KIND_TAILSCALE_EXIT -> "TS"
            else -> kind.uppercase(Locale.US)
        }
}

data class VpnExitNodeRow(
    val nodeId: String,
    val name: String,
    val address: String,
    val currentExit: Boolean = false,
    val selected: Boolean = false,
)

data class VpnCompanionRow(
    val packageName: String,
    val label: String,
    val icon: Bitmap? = null,
)

data class VpnAppRow(
    val packageName: String,
    val label: String,
    val icon: Bitmap? = null,
    val system: Boolean = false,
    val installed: Boolean = true,
    val assignment: String? = null,
    val assignmentText: String = "",
    val badge: String = "",
    val stale: Boolean = false,
    val missingRoute: Boolean = false,
    val missingIdentity: Boolean = false,
    val reason: String? = null,
    val sharedUidPackages: List<String> = emptyList(),
    val sharedUidNote: String? = null,
    val directInside: Boolean = false,
    val assignable: Boolean = true,
    val filterNote: String? = null,
)

data class VpnAppGroup(
    val routeId: String,
    val label: String,
    val badge: String,
    val packages: List<String>,
)

data class VpnAppChoice(
    val id: String,
    val title: String,
    val subtitle: String? = null,
    val badge: String? = null,
    val detail: String? = null,
    val unavailableReason: String? = null,
    val current: Boolean = false,
    val isDirect: Boolean = false,
)

data class LocalNameSheetUi(
    val serverError: String? = null,
    val deleteNote: String? = null,
)

data class LocalNamesUi(
    val original: String? = null,
    val input: String = "",
    val server: String = "",
    val via: String = "",
    val error: String? = null,
    val warning: String? = null,
    val notice: String? = null,
    val listError: String? = null,
    val rules: List<LocalNameRuleRow> = emptyList(),
    val brokenCount: Int = 0,
    val tailnetDnsEnabled: Boolean = true,
    val tailnetRows: List<TailnetDnsRow> = emptyList(),
    val tailnetDnsNotice: String? = null,
    val tailnetAvailable: Boolean = false,
    val tailnetReachOff: Boolean = false,
    val routes: List<Pair<String, String>> = emptyList(),
    val tailnetSummary: String? = null,
    val hubLine: String? = null,
)

data class VpnUiState(
    val loading: Boolean = true,
    val unreadableMessage: String? = null,
    val phase: VpnPhase = VpnPhase.Off,
    val error: String? = null,
    val errorDetail: String? = null,
    val localError: String? = null,
    val saveError: String? = null,
    val alwaysOn: Boolean = false,
    val lockdown: Boolean = false,
    val pauseUntil: Long? = null,
    val pauseRemainingMs: Long? = null,
    val pauseApprox: Boolean = false,
    val applying: Boolean = false,
    val profiles: List<VpnProfileRow> = emptyList(),
    val activeProfileName: String = "",
    val routes: List<VpnRouteRow> = emptyList(),
    val routeCount: Int = 0,
    val defaultRouteLabel: String = "Not set",
    val createDialogVisible: Boolean = false,
    val createName: String = "",
    val createError: String? = null,
    val renameDialogId: String? = null,
    val renameName: String = "",
    val renameError: String? = null,
    val resetConfirmVisible: Boolean = false,
    val pausePickerVisible: Boolean = false,
    val profileNotice: String? = null,
    val tailscaleSignedIn: Boolean = false,
    val tailscaleStatus: TailnetStatus? = null,
    val tailscaleError: String? = null,
    val routeNotice: String? = null,
    val defaultPickerVisible: Boolean = false,
    val defaultPickerError: String? = null,
    val editRouteId: String? = null,
    val routeChooserVisible: Boolean = false,
    val tailnetDialogVisible: Boolean = false,
    val tailnetName: String = "Tailnet",
    val tailnetError: String? = null,
    val exitPickerVisible: Boolean = false,
    val exitPickerLoading: Boolean = false,
    val exitPickerError: String? = null,
    val exitPickerNodes: List<VpnExitNodeRow> = emptyList(),
    val exitPickerLockedNodeId: String? = null,
    val exitRouteDialogVisible: Boolean = false,
    val exitRouteName: String = "",
    val exitRouteNameError: String? = null,
    val exitRouteNodeId: String? = null,
    val exitRouteNodeName: String? = null,
    val exitRouteNodeAddress: String? = null,
    val wgDialogVisible: Boolean = false,
    val wgName: String = "",
    val wgNameError: String? = null,
    val wgConfig: String = "",
    val wgConfigError: String? = null,
    val wgError: String? = null,
    val wgReading: Boolean = false,
    val ovpnDialogVisible: Boolean = false,
    val ovpnName: String = "",
    val ovpnNameError: String? = null,
    val ovpnConfig: String = "",
    val ovpnConfigError: String? = null,
    val ovpnUsername: String = "",
    val ovpnPassword: String = "",
    val ovpnError: String? = null,
    val ovpnReading: Boolean = false,
    val ssDialogVisible: Boolean = false,
    val ssModeLink: Boolean = true,
    val ssName: String = "",
    val ssNameError: String? = null,
    val ssLink: String = "",
    val ssLinkError: String? = null,
    val ssServer: String = "",
    val ssPort: String = "",
    val ssMethod: String = "aes-256-gcm",
    val ssPassword: String = "",
    val ssPlugin: String = "",
    val ssPluginOpts: String = "",
    val ssError: String? = null,
    val weakDialogVisible: Boolean = false,
    val weakMessage: String? = null,
    val weakKind: String? = null,
    val socksDialogVisible: Boolean = false,
    val socksName: String = "",
    val socksNameError: String? = null,
    val socksPort: String = "",
    val socksUsername: String = "",
    val socksPassword: String = "",
    val socksAllowUdp: Boolean = false,
    val socksError: String? = null,
    val socksSelectedPackage: String? = null,
    val socksSelectedLabel: String? = null,
    val socksSelectedIcon: Bitmap? = null,
    val socksPickerVisible: Boolean = false,
    val socksPickerLoading: Boolean = false,
    val socksPickerError: String? = null,
    val socksPickerQuery: String = "",
    val socksPickerApps: List<VpnCompanionRow> = emptyList(),
    val appGroups: List<VpnAppGroup> = emptyList(),
    val followDefaultCount: Int = 0,
    val appStaleCount: Int = 0,
    val appMissingCount: Int = 0,
    val appNotInstalledCount: Int = 0,
    val appStaleLabels: List<String> = emptyList(),
    val appNotInstalledLabels: List<String> = emptyList(),
    val appSharedUidNote: String? = null,
    val appsSelectorVisible: Boolean = false,
    val appsLoading: Boolean = false,
    val appsError: String? = null,
    val appsQuery: String = "",
    val appsShowSystem: Boolean = false,
    val appsRows: List<VpnAppRow> = emptyList(),
    val appsSystemCount: Int = 0,
    val appsChoicePackage: String? = null,
    val appsChoiceLabel: String = "",
    val appsChoiceIcon: Bitmap? = null,
    val appsChoiceUnavailableReason: String? = null,
    val appsChoiceLockdownNote: String? = null,
    val appsChoiceSharedUidNote: String? = null,
    val appsChoiceError: String? = null,
    val appsBulkMode: Boolean = false,
    val appsSelected: Set<String> = emptySet(),
    val appsApplying: Boolean = false,
    val appsNotice: String? = null,
    val providersVisible: Boolean = false,
    val providersChoosing: Boolean = false,
    val providerSignInId: String? = null,
    val providerPageId: String? = null,
    val providerRows: List<VpnProviderRow> = emptyList(),
    val providerInputs: Map<String, String> = emptyMap(),
    val providerError: String? = null,
    val providerNotice: String? = null,
    val providerBusy: Boolean = false,
    val providerChallenge: VpnProviderChallengeUi? = null,
    val providerSlots: VpnProviderSlotsUi? = null,
    val providerFacts: VpnProviderFacts? = null,
    val providerFactsLoading: Boolean = false,
    val providerOptions: List<VpnProviderOptionUi> = emptyList(),
    val providerThirdPartyWarning: Boolean = false,
    val providerRouteDialogVisible: Boolean = false,
    val providerRouteEditingId: String? = null,
    val providerRouteProvider: String? = null,
    val providerRouteName: String = "",
    val providerRouteNameError: String? = null,
    val providerRouteLocation: ProviderLocation? = null,
    val providerRouteProtocol: String? = null,
    val providerRoutePin: ProviderServer? = null,
    val providerRouteProtect: Boolean? = null,
    val providerRouteProtectDisabled: String? = null,
    val providerRouteError: String? = null,
    val providerRouteChoices: List<ProviderChoice> = emptyList(),
    val providerRouteProtectChoices: List<ProviderChoice> = emptyList(),
    val providerPickerVisible: Boolean = false,
    val providerPickerQuery: String = "",
    val providerPickerLocations: List<VpnProviderLocationUi> = emptyList(),
    val providerPickerCountry: String? = null,
    val providerPickerServers: List<VpnProviderServerUi> = emptyList(),
    val providerPickerLoading: Boolean = false,
    val providerPickerError: String? = null,
    val configDialogVisible: Boolean = false,
    val configEditingId: String? = null,
    val configLink: String = "",
    val configName: String = "",
    val configLinkError: String? = null,
    val configNameError: String? = null,
    val configInsecureWarning: String? = null,
    val configInsecurePending: Boolean = false,
    val configQrBusy: Boolean = false,
    val configQrMessage: String? = null,
    val configEditDialogId: String? = null,
    val configEditName: String = "",
    val configEditError: String? = null,
    val configReplaceMode: Boolean = false,
    val subscriptionsVisible: Boolean = false,
    val subscriptionAddVisible: Boolean = false,
    val subscriptionName: String = "",
    val subscriptionUrl: String = "",
    val subscriptionError: String? = null,
    val subscriptionBusy: Boolean = false,
    val subscriptionRows: List<VpnSubscriptionRow> = emptyList(),
    val subscriptionPageId: String? = null,
    val subscriptionEntries: List<VpnSubscriptionEntryRow> = emptyList(),
    val subscriptionPendingInsecure: Boolean = false,
    val subscriptionRejected: Int = 0,
    val sitesVisible: Boolean = false,
    val siteDialogVisible: Boolean = false,
    val siteDialogKey: String? = null,
    val siteInput: String = "",
    val siteInputError: String? = null,
    val siteTarget: String = BLOCK,
    val siteSharedWarning: String? = null,
    val siteConfirmShared: Boolean = false,
    val sitesQuery: String = "",
    val sitesNotice: String? = null,
    val siteImportVisible: Boolean = false,
    val siteImportText: String = "",
    val siteImportError: String? = null,
    val siteImportPreview: SiteImportPreviewUi? = null,
    val siteUndoKeys: Set<String> = emptySet(),
    val siteUndoVisible: Boolean = false,
    val blockLan: Boolean = true,
    val appBlockedCount: Int = 0,
    val siteCount: Int = 0,
    val siteAppliedCount: Int = 0,
    val siteRows: List<SiteRuleRow> = emptyList(),
    val protectionVisible: Boolean = false,
    val filterOptions: List<FilterOptionRow> = emptyList(),
    val filterSummary: String = "Each provider's own blocking",
    val filterValueDialogId: String? = null,
    val filterValueInput: String = "",
    val filterValueError: String? = null,
    val filterRoutes: Boolean = false,
    val filterDirect: Boolean = false,
    val filterDirectApps: Boolean = false,
    val filterNotApplied: Boolean = false,
    val filterPrivateDnsHint: String? = null,
    val filterProviderNote: String? = null,
    val filterProviders: List<String> = emptyList(),
    val filterDirectAppRows: List<FilterAppRow> = emptyList(),
    val filterDirectPkgs: List<String> = emptyList(),
    val filterDirectNote: String? = null,
    val filterError: String? = null,
    val filterBusy: Boolean = false,
    val filterAppPickerVisible: Boolean = false,
    val filterAppQuery: String = "",
    val filterAppPickerRows: List<FilterAppRow> = emptyList(),
    val filterAppPickerLoading: Boolean = false,
    val filterAppPickerError: String? = null,
    val localNamesVisible: Boolean = false,
    val localNameDialogVisible: Boolean = false,
    val localNameSheet: LocalNameSheetUi = LocalNameSheetUi(),
    val localNamesUi: LocalNamesUi = LocalNamesUi(),
    val viaDialogRouteId: String? = null,
    val viaChoices: List<ViaChoiceRow> = emptyList(),
    val viaProblem: String? = null,
    val viaLabel: String = "Straight to the server",
    val healthDialogRouteId: String? = null,
    val healthDialogText: String? = null,
    val healthDialogLastMs: Long = 0L,
    val healthDialogBusy: Boolean = false,
    val healthDialogError: String? = null,
    val healthDialogCanCheck: Boolean = false,
    val profilesUi: NetworkProfilesUi = NetworkProfilesUi(),
    val routesTabRequested: Int = 0,
) {
    val networkRules: List<NetworkRuleRow> get() = profilesUi.rules
    val perWifi: Boolean get() = profilesUi.perWifi
    val networkError: String? get() = profilesUi.error
    val profilesVisible: Boolean get() = profilesUi.visible
    val profilesInfoVisible: Boolean get() = profilesUi.infoVisible
    val profileDeleteId: String? get() = profilesUi.deleteId
    val profileDeleteNote: String? get() = profilesUi.deleteNote
    val networkPickerKey: String? get() = profilesUi.pickerKey
    val networkPickerTitle: String get() = profilesUi.pickerTitle
    val networkPickerChoices: List<Pair<String, String?>> get() = profilesUi.pickerChoices
    val networkPickerCurrent: String? get() = profilesUi.pickerCurrent
    val wifiTypeDialogVisible: Boolean get() = profilesUi.typeDialogVisible
    val wifiTypeInput: String get() = profilesUi.typeInput
    val wifiTypeError: String? get() = profilesUi.typeError
    val wifiReassign: WifiReassignUi? get() = profilesUi.reassign
    val wifiChecks: Triple<Boolean, Boolean, Boolean> get() = profilesUi.checks
    val wifiStatus: WifiStatus get() = profilesUi.status
    val addCurrentWifi: app.taildots.vpn.AddCurrentWifiRow? get() = profilesUi.addCurrent
    val notSwitched: NetworkNotSwitchedUi? get() = profilesUi.notSwitched
    val bannerError: String?
        get() = error ?: localError
    val unreadable: Boolean get() = unreadableMessage != null
    val routeDialogVisible: Boolean
        get() = defaultPickerVisible || routeChooserVisible || tailnetDialogVisible || exitPickerVisible ||
            exitRouteDialogVisible || wgDialogVisible || ovpnDialogVisible || ssDialogVisible ||
            socksDialogVisible || socksPickerVisible || weakDialogVisible ||
            configDialogVisible || configEditDialogId != null
    val appChangeVisible: Boolean
        get() = appsSelectorVisible || appsChoicePackage != null
    val providerFlowVisible: Boolean
        get() = providersVisible || providerSignInId != null || providerPageId != null ||
            configDialogVisible || configEditDialogId != null || subscriptionsVisible ||
            subscriptionAddVisible || subscriptionPageId != null
    val localNameOriginal: String? get() = localNamesUi.original
    val localNameInput: String get() = localNamesUi.input
    val localNameServer: String get() = localNamesUi.server
    val localNameVia: String get() = localNamesUi.via
    val localNameError: String? get() = localNamesUi.error
    val localNameWarning: String? get() = localNamesUi.warning
    val localNameNotice: String? get() = localNamesUi.notice
    val localNameListError: String? get() = localNamesUi.listError
    val localNameRules: List<LocalNameRuleRow> get() = localNamesUi.rules
    val localNameBrokenCount: Int get() = localNamesUi.brokenCount
    val tailnetDnsEnabled: Boolean get() = localNamesUi.tailnetDnsEnabled
    val tailnetRows: List<TailnetDnsRow> get() = localNamesUi.tailnetRows
    val tailnetDnsNotice: String? get() = localNamesUi.tailnetDnsNotice
    val tailnetAvailable: Boolean get() = localNamesUi.tailnetAvailable
    val tailnetReachOff: Boolean get() = localNamesUi.tailnetReachOff
    val localNameServerError: String? get() = localNameSheet.serverError
    val localNameDeleteNote: String? get() = localNameSheet.deleteNote
    val localNameRoutes: List<Pair<String, String>> get() = localNamesUi.routes
    val tailnetSummary: String? get() = localNamesUi.tailnetSummary
    val localNamesHubLine: String? get() = localNamesUi.hubLine
}

class VpnViewModel(
    private val controller: VpnController,
    store: VpnStore,
    stateStore: VpnStateStore,
    private val now: () -> Long = { System.currentTimeMillis() },
    private val tickIntervalMs: Long = 1_000L,
    private val coreProvider: CoreBridgeProvider? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val companionApps: VpnCompanionAppSource? = null,
    private val companionGateway: VpnCompanionGateway? = null,
    private val appSource: VpnAppSource? = null,
    private val wifiChecks: () -> Triple<Boolean, Boolean, Boolean> = { Triple(false, false, false) },
    private val wifiStatus: () -> WifiStatus = { WifiStatus() },
    private val healthCheck: (String) -> app.taildots.vpn.HealthStore? = { null },
    private val checkNow: (String, (String?) -> Unit) -> Unit = { _, done -> done("Health checks are unavailable.") },
) : ViewModel() {

    private val _state = MutableStateFlow(VpnUiState())
    val state: StateFlow<VpnUiState> = _state.asStateFlow()
    private var currentSetup: VpnSetup? = null
    private var installedApps: List<app.taildots.vpn.VpnInstalledApp>? = null

    init {
        viewModelScope.launch {
            store.state.collect { applyStoreState(it) }
        }
        viewModelScope.launch {
            store.saveError.collect { message ->
                _state.update { it.copy(saveError = message) }
            }
        }
        viewModelScope.launch {
            stateStore.state.collect { applyRuntimeState(it) }
        }
        viewModelScope.launch {
            AutoSwitch.notSwitched.collect { card ->
                _state.update { ui ->
                    ui.copy(
                        profilesUi = ui.profilesUi.copy(
                            notSwitched = card?.let {
                                NetworkNotSwitchedUi(it.profileId, it.profileName, it.why)
                            },
                        ),
                    )
                }
            }
        }
        viewModelScope.launch {
            while (isActive) {
                delay(tickIntervalMs)
                tickPause()
            }
        }
        refreshTailscale()
    }

    fun requestConnect(onConsentIntent: (Intent) -> Unit) {
        viewModelScope.launch {
            controller.requestConnect()?.let(onConsentIntent)
        }
    }

    fun requestResume(onConsentIntent: (Intent) -> Unit) {
        viewModelScope.launch {
            controller.requestResume()?.let(onConsentIntent)
        }
    }

    fun onConsentResult(granted: Boolean) {
        viewModelScope.launch {
            controller.onConsentResult(granted)
        }
    }

    fun disconnect() {
        viewModelScope.launch {
            controller.disconnect()
        }
    }

    fun openPausePicker() {
        _state.update { it.copy(pausePickerVisible = true) }
    }

    fun dismissPausePicker() {
        _state.update { it.copy(pausePickerVisible = false) }
    }

    fun pause(minutes: Int) {
        _state.update { it.copy(pausePickerVisible = false) }
        viewModelScope.launch {
            controller.pause(minutes)
        }
    }

    fun resume() {
        viewModelScope.launch {
            controller.resume()
        }
    }

    fun refreshFlags() {
        viewModelScope.launch {
            controller.refreshFlags()
        }
    }

    fun tryAgain() {
        viewModelScope.launch {
            controller.tryAgain()
        }
    }

    fun retrySave() {
        viewModelScope.launch {
            controller.retrySave()
        }
    }

    fun openProviders() {
        _state.update {
            it.copy(
                providersVisible = true,
                providersChoosing = false,
                providerSignInId = null,
                providerPageId = null,
                providerError = null,
                providerNotice = null,
                providerChallenge = null,
                providerSlots = null,
            )
        }
        rebuildProviders()
    }

    fun closeProviders() {
        _state.update {
            it.copy(
                providersVisible = false,
                providersChoosing = false,
                providerSignInId = null,
                providerPageId = null,
                providerInputs = emptyMap(),
                providerError = null,
                providerChallenge = null,
                providerSlots = null,
                providerThirdPartyWarning = false,
                providerRouteDialogVisible = false,
                providerPickerVisible = false,
            )
        }
    }

    fun providerBack() {
        val current = _state.value
        when {
            current.configDialogVisible -> closeConfigDialog()
            current.configEditDialogId != null -> closeConfigEditor()
            current.subscriptionAddVisible || current.subscriptionPageId != null || current.subscriptionsVisible -> subscriptionsBack()
            current.providerRouteDialogVisible -> dismissProviderRouteDialog()
            current.providerPickerVisible -> _state.update {
                it.copy(providerPickerVisible = false, providerPickerCountry = null, providerPickerServers = emptyList(), providerPickerError = null)
            }
            current.providerSignInId != null -> {
                controller.cancelProviderSignIn(current.providerSignInId)
                _state.update {
                    it.copy(
                        providerSignInId = null,
                        providerInputs = emptyMap(),
                        providerError = null,
                        providerChallenge = null,
                        providerSlots = null,
                        providersChoosing = current.providerRows.none { row -> row.signedIn },
                    )
                }
            }
            current.providerPageId != null -> _state.update {
                it.copy(providerPageId = null, providerFacts = null, providerOptions = emptyList(), providerThirdPartyWarning = false, providerError = null)
            }
            current.providersChoosing -> _state.update { it.copy(providersChoosing = false) }
            else -> closeProviders()
        }
    }

    fun openProviderChooser() {
        _state.update { it.copy(providersChoosing = true, providerError = null, providerNotice = null) }
    }

    fun openProviderSignIn(providerId: String) {
        if (Providers.get(providerId) == null) return
        controller.cancelProviderSignIn(providerId)
        _state.update {
            it.copy(
                providerSignInId = providerId,
                providerInputs = emptyMap(),
                providerError = null,
                providerChallenge = null,
                providerSlots = null,
            )
        }
    }

    fun onProviderInputChange(key: String, value: String) {
        _state.update { it.copy(providerInputs = it.providerInputs + (key to value), providerError = null) }
    }

    fun submitProviderSignIn() {
        val providerId = _state.value.providerSignInId ?: return
        val input = _state.value.providerInputs
        viewModelScope.launch {
            _state.update { it.copy(providerBusy = true, providerError = null) }
            val result = withContext(ioDispatcher) { controller.signInProvider(providerId, input) }
            handleProviderResult(providerId, result, fromSignIn = true)
        }
    }

    fun onProviderChallengeChange(value: String) {
        _state.update { it.copy(providerChallenge = it.providerChallenge?.copy(value = value), providerError = null) }
    }

    fun submitProviderChallenge() {
        val providerId = _state.value.providerSignInId ?: return
        val value = _state.value.providerChallenge?.value.orEmpty()
        viewModelScope.launch {
            _state.update { it.copy(providerBusy = true, providerError = null) }
            val result = withContext(ioDispatcher) { controller.answerProviderChallenge(providerId, value) }
            handleProviderResult(providerId, result, fromSignIn = true)
        }
    }

    fun confirmProviderSlots() {
        val providerId = _state.value.providerSignInId ?: return
        viewModelScope.launch {
            _state.update { it.copy(providerBusy = true, providerError = null) }
            val result = withContext(ioDispatcher) { controller.confirmProviderSlotsFull(providerId) }
            handleProviderResult(providerId, result, fromSignIn = true)
        }
    }

    fun cancelProviderChallenge() {
        val providerId = _state.value.providerSignInId ?: return
        controller.cancelProviderSignIn(providerId)
        _state.update { it.copy(providerChallenge = null, providerSlots = null, providerError = null) }
    }

    private fun handleProviderResult(providerId: String, result: VpnProviderResult, fromSignIn: Boolean = false) {
        when (result) {
            is VpnProviderResult.Success -> {
                _state.update {
                    it.copy(
                        providerBusy = false,
                        providerError = null,
                        providerChallenge = null,
                        providerSlots = null,
                        providerInputs = emptyMap(),
                        providerSignInId = if (fromSignIn) null else it.providerSignInId,
                        providerPageId = if (fromSignIn) providerId else it.providerPageId,
                        providerNotice = null,
                    )
                }
                if (fromSignIn) {
                    openProviderPage(providerId)
                }
            }
            is VpnProviderResult.SuccessWithReleaseWarning -> {
                _state.update {
                    it.copy(
                        providerBusy = false,
                        providerPageId = null,
                        providerFacts = null,
                        providerOptions = emptyList(),
                        providerNotice = result.message,
                        providerError = null,
                    )
                }
            }
            is VpnProviderResult.Invalid -> _state.update {
                it.copy(
                    providerBusy = false,
                    providerError = result.message,
                    providerChallenge = null,
                    providerSlots = null,
                )
            }
            is VpnProviderResult.Challenge -> _state.update {
                it.copy(
                    providerBusy = false,
                    providerError = null,
                    providerSlots = null,
                    providerChallenge = VpnProviderChallengeUi(result.provider, result.message, result.field, result.image),
                )
            }
            is VpnProviderResult.SlotsFull -> _state.update {
                it.copy(
                    providerBusy = false,
                    providerError = null,
                    providerChallenge = null,
                    providerSlots = VpnProviderSlotsUi(result.provider, result.message, result.url, result.confirmation),
                )
            }
            is VpnProviderResult.SaveFailed -> _state.update { it.copy(providerBusy = false, localError = result.message) }
            is VpnProviderResult.Unreadable -> _state.update { it.copy(providerBusy = false, localError = result.message) }
        }
    }

    fun openProviderPage(providerId: String) {
        if (Providers.get(providerId) == null) return
        _state.update {
            it.copy(
                providerPageId = providerId,
                providerFacts = null,
                providerOptions = emptyList(),
                providerFactsLoading = true,
                providerError = null,
                providerNotice = null,
                providerThirdPartyWarning = false,
            )
        }
        loadProviderFacts(providerId)
    }

    private fun loadProviderFacts(providerId: String) {
        viewModelScope.launch {
            val facts = withContext(ioDispatcher) { controller.providerFacts(providerId) }
            if (_state.value.providerPageId != providerId) return@launch
            val setup = currentSetup
            val provider = Providers.get(providerId)
            val options = buildProviderOptions(providerId, setup, facts.options)
            _state.update {
                it.copy(
                    providerFacts = facts,
                    providerOptions = options,
                    providerFactsLoading = false,
                    providerError = facts.error,
                )
            }
        }
    }

    private fun buildProviderOptions(providerId: String, setup: VpnSetup?, remote: List<ProviderOpt>): List<VpnProviderOptionUi> {
        val provider = Providers.get(providerId) ?: return emptyList()
        val built = mutableListOf<ProviderOpt>()
        provider.protection?.let { built += it }
        built += remote
        built += MTU_OPT_UI
        built += JUNK_OPT_UI
        return built.distinctBy { it.key }.map { opt ->
            val filterCovers = setup?.let { s -> s.filter.server() != null && s.filter.routes } == true && opt.key == PROTECT
            val selected = if (filterCovers) "off" else setup?.let { ProviderStore.option(it, providerId, opt.key) } ?: provider.defaults[opt.key] ?: COMMON_DEFAULTS[opt.key] ?: "off"
            val choices = if (opt.choices.isNotEmpty()) opt.choices else listOf(ProviderChoice("on", "On"), ProviderChoice("off", "Off"))
            VpnProviderOptionUi(
                opt.key, opt.label,
                if (filterCovers) "Off while the DNS filter is on for VPN routes" else opt.sub,
                choices, selected, opt.advanced, opt.custom,
                disabledReason = if (filterCovers) "Off while the DNS filter is on for VPN routes" else null,
            )
        }
    }

    fun setProviderOption(providerId: String, key: String, value: String, confirmed: Boolean = false) {
        if (providerId == "proton" && key == THIRD_PARTY_OPT && value == "on" && !confirmed) {
            _state.update { it.copy(providerThirdPartyWarning = true, providerError = null) }
            return
        }
        viewModelScope.launch {
            _state.update { it.copy(providerBusy = true, providerError = null, providerThirdPartyWarning = false) }
            val result = withContext(ioDispatcher) { controller.setProviderOption(providerId, key, value, confirmed) }
            when (result) {
                is VpnProviderResult.Invalid -> _state.update { it.copy(providerBusy = false, providerError = result.message) }
                is VpnProviderResult.SaveFailed -> _state.update { it.copy(providerBusy = false, localError = result.message) }
                is VpnProviderResult.Unreadable -> _state.update { it.copy(providerBusy = false, localError = result.message) }
                else -> {
                    _state.update { it.copy(providerBusy = false) }
                    loadProviderFacts(providerId)
                }
            }
        }
    }

    fun confirmThirdPartyWarning(providerId: String) {
        setProviderOption(providerId, THIRD_PARTY_OPT, "on", confirmed = true)
    }

    fun dismissThirdPartyWarning() {
        _state.update { it.copy(providerThirdPartyWarning = false) }
    }

    fun refreshProvider(providerId: String) {
        viewModelScope.launch {
            _state.update { it.copy(providerBusy = true, providerError = null) }
            val result = withContext(ioDispatcher) { controller.refreshProvider(providerId) }
            when (result) {
                is VpnProviderResult.Invalid -> _state.update { it.copy(providerBusy = false, providerError = result.message) }
                is VpnProviderResult.SaveFailed -> _state.update { it.copy(providerBusy = false, localError = result.message) }
                is VpnProviderResult.Unreadable -> _state.update { it.copy(providerBusy = false, localError = result.message) }
                else -> {
                    _state.update { it.copy(providerBusy = false, providerNotice = "Server list updated.") }
                    loadProviderFacts(providerId)
                }
            }
        }
    }

    fun signOutProvider(providerId: String) {
        viewModelScope.launch {
            _state.update { it.copy(providerBusy = true, providerError = null) }
            val result = withContext(ioDispatcher) { controller.signOutProvider(providerId) }
            when (result) {
                is VpnProviderResult.Success -> _state.update {
                    it.copy(
                        providerBusy = false,
                        providerPageId = null,
                        providerFacts = null,
                        providerOptions = emptyList(),
                        providerNotice = "Signed out.",
                    )
                }
                is VpnProviderResult.SuccessWithReleaseWarning -> _state.update {
                    it.copy(
                        providerBusy = false,
                        providerPageId = null,
                        providerFacts = null,
                        providerOptions = emptyList(),
                        providerNotice = result.message,
                    )
                }
                is VpnProviderResult.Invalid -> _state.update { it.copy(providerBusy = false, providerError = result.message) }
                is VpnProviderResult.SaveFailed -> _state.update { it.copy(providerBusy = false, localError = result.message) }
                is VpnProviderResult.Unreadable -> _state.update { it.copy(providerBusy = false, localError = result.message) }
                else -> _state.update { it.copy(providerBusy = false) }
            }
        }
    }

    fun openAddProviderRoute(providerId: String) {
        val provider = Providers.get(providerId) ?: return
        val setup = currentSetup
        val countries = setup?.providerCatalogs?.get(providerId)?.countries.orEmpty()
        val firstCountry = countries.firstOrNull()
        val defaultLocation = firstCountry?.let { c ->
            ProviderLocation(providerId, countryId = c.id, countryCode = c.code, country = c.name)
        } ?: ProviderLocation(providerId)
        openProviderRouteDialog(
            providerId = providerId,
            editingId = null,
            name = defaultLocation.label,
            location = defaultLocation,
            protocol = null,
            pin = null,
            protect = null,
        )
    }

    fun openEditProviderRoute(routeId: String) {
        val route = currentSetup?.route(routeId)?.takeIf { it.kind == ROUTE_KIND_PROVIDER } ?: return
        val providerId = route.provider ?: return
        openProviderRouteDialog(
            providerId = providerId,
            editingId = routeId,
            name = route.name,
            location = route.providerLocation ?: ProviderLocation(providerId),
            protocol = route.providerProtocol,
            pin = route.providerPin,
            protect = route.providerProtect,
        )
    }

    private fun openProviderRouteDialog(
        providerId: String,
        editingId: String?,
        name: String,
        location: ProviderLocation,
        protocol: String?,
        pin: ProviderServer?,
        protect: Boolean?,
    ) {
        val provider = Providers.get(providerId) ?: return
        val protocolChoices = buildList {
            add(ProviderChoice("", provider.protocol))
            provider.protocols.forEach { p -> add(ProviderChoice(p.key.orEmpty(), p.label)) }
        }
        val filterCovers = currentSetup?.filter?.server() != null && currentSetup?.filter?.routes == true
        val protectChoices = if (provider.protection != null) {
            listOf(ProviderChoice("", "Default"), ProviderChoice("on", "On"), ProviderChoice("off", "Off"))
        } else emptyList()
        _state.update {
            it.copy(
                providerRouteDialogVisible = true,
                providerRouteEditingId = editingId,
                providerRouteProvider = providerId,
                providerRouteName = name,
                providerRouteNameError = null,
                providerRouteLocation = location,
                providerRouteProtocol = protocol,
                providerRoutePin = pin,
                providerRouteProtect = protect,
                providerRouteProtectDisabled = if (filterCovers && provider.protection != null) "Off while the DNS filter is on for VPN routes; your choice stays saved." else null,
                providerRouteError = null,
                providerRouteChoices = protocolChoices,
                providerRouteProtectChoices = protectChoices,
                providerPickerVisible = false,
                providerPickerQuery = "",
                providerPickerCountry = null,
                providerPickerServers = emptyList(),
                providerPickerError = null,
                providerPickerLocations = buildLocationChoices(providerId),
            )
        }
    }

    fun dismissProviderRouteDialog() {
        _state.update {
            it.copy(
                providerRouteDialogVisible = false,
                providerRouteEditingId = null,
                providerRouteProvider = null,
                providerRouteNameError = null,
                providerRouteError = null,
                providerPickerVisible = false,
            )
        }
    }

    fun onProviderRouteNameChange(value: String) {
        _state.update { it.copy(providerRouteName = value, providerRouteNameError = null, providerRouteError = null) }
    }

    fun selectProviderRouteProtocol(value: String) {
        _state.update { it.copy(providerRouteProtocol = value.ifEmpty { null }, providerRouteError = null) }
    }

    fun selectProviderRouteProtect(value: String) {
        _state.update {
            it.copy(
                providerRouteProtect = when (value) { "on" -> true; "off" -> false; else -> null },
                providerRouteError = null,
            )
        }
    }

    fun openProviderPicker() {
        val providerId = _state.value.providerRouteProvider ?: return
        _state.update {
            it.copy(
                providerPickerVisible = true,
                providerPickerQuery = "",
                providerPickerCountry = null,
                providerPickerServers = emptyList(),
                providerPickerError = null,
                providerPickerLocations = buildLocationChoices(providerId),
            )
        }
    }

    fun onProviderPickerQueryChange(value: String) {
        _state.update { it.copy(providerPickerQuery = value) }
    }

    fun selectProviderCountry(providerId: String, country: String, city: String? = null, cityKey: String? = null, code: String) {
        val setup = currentSetup
        val catalog = setup?.providerCatalogs?.get(providerId)
        val provider = Providers.get(providerId)
        val countryObj = catalog?.countries?.firstOrNull { it.name == country }
        val cityObj = countryObj?.cities?.firstOrNull { (cityKey != null && it.key == cityKey) || (city != null && it.name == city) }
        val loc = ProviderLocation(
            providerId,
            countryId = countryObj?.id,
            countryCode = code,
            country = country,
            cityId = cityObj?.id,
            city = city,
            region = cityObj?.key ?: city,
        )
        val servers = buildServerChoices(providerId, loc, _state.value.providerRoutePin)
        _state.update {
            it.copy(
                providerRouteLocation = loc,
                providerRoutePin = null,
                providerPickerCountry = if (city != null) country else null,
                providerPickerServers = servers,
                providerPickerError = if (servers.isEmpty() && provider?.hasLoad == true) null else if (servers.isEmpty()) "No servers in this location yet. Refresh the provider list." else null,
            )
        }
    }

    fun selectProviderServer(providerId: String, server: ProviderServer) {
        _state.update {
            it.copy(
                providerRoutePin = server,
                providerRouteLocation = (it.providerRouteLocation ?: ProviderLocation(providerId)).copy(pinned = server),
                providerPickerVisible = false,
                providerRouteError = null,
            )
        }
    }

    fun chooseProviderAutomatic(providerId: String) {
        val loc = (_state.value.providerRouteLocation ?: ProviderLocation(providerId)).copy(pinned = null)
        _state.update {
            it.copy(
                providerRoutePin = null,
                providerRouteLocation = loc,
                providerPickerVisible = false,
                providerRouteError = null,
            )
        }
    }

    fun saveProviderRoute() {
        val current = _state.value
        val providerId = current.providerRouteProvider ?: return
        val provider = Providers.get(providerId) ?: return
        val loc = current.providerRouteLocation ?: ProviderLocation(providerId)
        val protocol = current.providerRouteProtocol
        val pin = current.providerRoutePin
        val name = current.providerRouteName
        val editing = current.providerRouteEditingId
        viewModelScope.launch {
            _state.update { it.copy(providerBusy = true, providerRouteError = null, providerRouteNameError = null) }
            val result = withContext(ioDispatcher) {
                if (editing != null) {
                    controller.updateProviderRoute(editing, name, loc, protocol, pin, current.providerRouteProtect)
                } else {
                    controller.addProviderRoute(name, providerId, loc, protocol, pin, current.providerRouteProtect)
                }
            }
            when (result) {
                is VpnRouteResult.Success -> _state.update {
                    it.copy(
                        providerBusy = false,
                        providerRouteDialogVisible = false,
                        providerRouteEditingId = null,
                        providerRouteProvider = null,
                        providerRouteError = null,
                        providerRouteNameError = null,
                    )
                }
                is VpnRouteResult.Invalid -> _state.update {
                    if (result.message.contains("name", ignoreCase = true) && result.message.contains("Enter", ignoreCase = true)) {
                        it.copy(providerBusy = false, providerRouteNameError = result.message)
                    } else {
                        it.copy(providerBusy = false, providerRouteError = result.message)
                    }
                }
                is VpnRouteResult.NeedsConfirmation -> _state.update { it.copy(providerBusy = false, providerRouteError = result.message) }
                is VpnRouteResult.SaveFailed -> _state.update { it.copy(providerBusy = false, localError = result.message) }
                is VpnRouteResult.Unreadable -> _state.update { it.copy(providerBusy = false, localError = result.message) }
            }
        }
    }

    private fun buildLocationChoices(providerId: String): List<VpnProviderLocationUi> {
        val countries = currentSetup?.providerCatalogs?.get(providerId)?.countries.orEmpty()
        return countries.flatMap { country ->
            if (country.cities.isEmpty()) {
                listOf(
                    VpnProviderLocationUi(
                        providerId, country.name, country.code, city = null, cityKey = null, region = null,
                        label = country.name, serverCount = country.serverCount,
                    ),
                )
            } else {
                country.cities.map { city ->
                    VpnProviderLocationUi(
                        providerId, country.name, country.code, city = city.name, cityKey = city.key,
                        region = city.key ?: city.name,
                        label = "${country.name} · ${city.name}",
                        serverCount = city.servers.size,
                    )
                }
            }
        }.sortedBy { it.label }
    }

    private fun buildServerChoices(providerId: String, loc: ProviderLocation, selected: ProviderServer?): List<VpnProviderServerUi> {
        val catalog = currentSetup?.providerCatalogs?.get(providerId) ?: return emptyList()
        val provider = Providers.get(providerId)
        val servers = catalog.countries
            .filter { loc.country == null || it.name == loc.country || it.code == loc.countryCode }
            .flatMap { c -> c.cities.flatMap { city -> city.servers.map { city to it } } }
            .filter { (city, _) -> loc.city == null || city.name == loc.city || city.key == loc.region }
            .map { it.second }
            .distinctBy { it.host }
        val sorted = if (provider?.hasLoad == true) {
            servers.sortedWith(compareBy({ if (it.load < 0) Int.MAX_VALUE else it.load }, { it.name }))
        } else {
            servers.sortedBy { it.name }
        }
        return sorted.take(20).map { s ->
            VpnProviderServerUi(s.name, s.host, s.load, s.city, s.country, selected?.host == s.host)
        }
    }

    private fun rebuildProviders() {
        val setup = currentSetup ?: run {
            _state.update { it.copy(providerRows = emptyList()) }
            return
        }
        val now = System.currentTimeMillis()
        val rows = Providers.all.map { provider ->
            val blob = setup.providerAccounts[provider.id]
            val signedOut = setup.providerSignedOut[provider.id]
            val routeCount = setup.routes.count { it.kind == ROUTE_KIND_PROVIDER && it.provider == provider.id }
            val status = when {
                blob == null && signedOut != null -> "Signed out"
                blob == null -> ""
                else -> "Signed in"
            }
            VpnProviderRow(
                id = provider.id,
                name = provider.name,
                accountLabel = if (blob != null) "Account saved" else provider.help.substringBefore('.').take(80),
                status = status,
                routeCount = routeCount,
                signedIn = blob != null,
                unavailableReason = if (blob == null && signedOut != null) "Sign in again" else null,
            )
        }
        _state.update { it.copy(providerRows = rows) }
    }

    fun openConfigDialog() {
        _state.update {
            it.copy(
                routeChooserVisible = false,
                configDialogVisible = true,
                configEditingId = null,
                configLink = "",
                configName = "",
                configLinkError = null,
                configNameError = null,
                configInsecureWarning = null,
                configInsecurePending = false,
                configQrMessage = null,
                configQrBusy = false,
                configReplaceMode = false,
            )
        }
    }

    fun closeConfigDialog() {
        _state.update {
            it.copy(
                configDialogVisible = false,
                configEditingId = null,
                configLink = "",
                configName = "",
                configLinkError = null,
                configNameError = null,
                configInsecureWarning = null,
                configInsecurePending = false,
                configQrMessage = null,
                configQrBusy = false,
                configReplaceMode = false,
            )
        }
    }

    fun onConfigLinkChange(value: String) {
        val setup = currentSetup
        val parsed = runCatching { ConfigImport.parseLink(value) }.getOrNull()
        _state.update { ui ->
            val name = if (ui.configName.isBlank() && parsed != null) {
                VpnRoutes.truncateName(ConfigImport.sanitizeName(parsed.remark, parsed.protocol, parsed.server), 24)
            } else ui.configName
            ui.copy(
                configLink = value,
                configName = name,
                configLinkError = null,
                configNameError = null,
                configInsecureWarning = null,
                configInsecurePending = false,
                configQrMessage = null,
            )
        }
        if (parsed != null) {
            _state.update { it.copy(configInsecureWarning = if (parsed.insecure) INSECURE_TLS_WARNING else null) }
        }
    }

    fun onConfigNameChange(value: String) {
        _state.update { it.copy(configName = value, configNameError = null) }
    }

    fun onConfigQrResult(result: QrResult) {
        when (result) {
            is QrResult.Link -> {
                _state.update { it.copy(configQrMessage = null, configQrBusy = false) }
                onConfigLinkChange(result.value)
            }
            is QrResult.SubscriptionUrl -> {
                _state.update {
                    it.copy(
                        configDialogVisible = false,
                        configQrBusy = false,
                        subscriptionAddVisible = true,
                        subscriptionUrl = result.value,
                        subscriptionName = it.subscriptionName.ifBlank { "Subscription" },
                        subscriptionError = null,
                    )
                }
            }
            is QrResult.Unsupported -> _state.update { it.copy(configQrBusy = false, configQrMessage = result.message) }
            is QrResult.Unreadable -> _state.update { it.copy(configQrBusy = false, configQrMessage = result.message) }
            QrResult.Cancelled -> _state.update { it.copy(configQrBusy = false, configQrMessage = "No picture was chosen.") }
        }
    }

    fun submitConfigRoute(importAnyway: Boolean = false) {
        val current = _state.value
        val link = current.configLink
        val editing = current.configEditingId
        if (link.isBlank()) {
            _state.update { it.copy(configLinkError = "Paste a config link or scan its QR code.") }
            return
        }
        viewModelScope.launch {
            _state.update { it.copy(providerBusy = true, configLinkError = null, configNameError = null) }
            if (current.configReplaceMode && editing != null) {
                val result = withContext(ioDispatcher) { controller.replaceConfigRoute(editing, link, importAnyway) }
                handleConfigResult(result, editing)
                return@launch
            }
            val result = withContext(ioDispatcher) {
                controller.addConfigRoute(
                    rawName = current.configName,
                    link = link,
                    importAnyway = importAnyway,
                )
            }
            handleConfigResult(result, null)
        }
    }

    private fun handleConfigResult(result: VpnRouteResult, editing: String?) {
        when (result) {
            is VpnRouteResult.Success -> _state.update {
                it.copy(
                    providerBusy = false,
                    configDialogVisible = false,
                    configEditingId = null,
                    configLink = "",
                    configName = "",
                    configLinkError = null,
                    configNameError = null,
                    configInsecureWarning = null,
                    configInsecurePending = false,
                    configReplaceMode = false,
                    configEditDialogId = null,
                    routeNotice = null,
                )
            }
            is VpnRouteResult.NeedsConfirmation -> _state.update {
                it.copy(
                    providerBusy = false,
                    configInsecureWarning = result.message,
                    configInsecurePending = true,
                )
            }
            is VpnRouteResult.Invalid -> _state.update {
                it.copy(
                    providerBusy = false,
                    configLinkError = if (editing == null) result.message else null,
                    configNameError = result.message.takeIf { it.contains("name", true) && editing == null },
                    routeNotice = if (editing != null) result.message else it.routeNotice,
                )
            }
            is VpnRouteResult.SaveFailed -> _state.update { it.copy(providerBusy = false, localError = result.message) }
            is VpnRouteResult.Unreadable -> _state.update { it.copy(providerBusy = false, localError = result.message) }
        }
    }

    fun openConfigEditor(routeId: String) {
        val route = currentSetup?.route(routeId)?.takeIf { it.kind == ROUTE_KIND_CONFIG } ?: return
        _state.update {
            it.copy(
                configEditDialogId = routeId,
                configEditName = route.name,
                configEditError = null,
            )
        }
    }

    fun closeConfigEditor() {
        _state.update { it.copy(configEditDialogId = null, configEditError = null) }
    }

    fun onConfigEditNameChange(value: String) {
        _state.update { it.copy(configEditName = value, configEditError = null) }
    }

    fun saveConfigRename() {
        val routeId = _state.value.configEditDialogId ?: return
        val name = _state.value.configEditName
        viewModelScope.launch {
            val result = withContext(ioDispatcher) { controller.renameConfigRoute(routeId, name) }
            when (result) {
                is VpnRouteResult.Success -> _state.update { it.copy(configEditDialogId = null, configEditError = null) }
                is VpnRouteResult.Invalid -> _state.update { it.copy(configEditError = result.message) }
                is VpnRouteResult.SaveFailed -> _state.update { it.copy(configEditDialogId = null, localError = result.message) }
                is VpnRouteResult.Unreadable -> _state.update { it.copy(configEditDialogId = null, localError = result.message) }
                else -> _state.update { it.copy(configEditError = "Couldn't rename that route.") }
            }
        }
    }

    fun openConfigReplace(routeId: String) {
        val route = currentSetup?.route(routeId)?.takeIf { it.kind == ROUTE_KIND_CONFIG } ?: return
        _state.update {
            it.copy(
                configEditDialogId = null,
                configEditError = null,
                configDialogVisible = true,
                configEditingId = routeId,
                configReplaceMode = true,
                configLink = "",
                configName = route.name,
                configLinkError = null,
                configNameError = null,
                configInsecureWarning = null,
                configInsecurePending = false,
                configQrMessage = null,
                configQrBusy = false,
            )
        }
    }

    fun openSubscriptions() {
        _state.update {
            it.copy(
                subscriptionsVisible = true,
                subscriptionAddVisible = false,
                subscriptionPageId = null,
                subscriptionError = null,
                subscriptionBusy = false,
            )
        }
        rebuildSubscriptions()
    }

    fun closeSubscriptions() {
        _state.update {
            it.copy(
                subscriptionsVisible = false,
                subscriptionAddVisible = false,
                subscriptionPageId = null,
                subscriptionName = "",
                subscriptionUrl = "",
                subscriptionError = null,
                subscriptionBusy = false,
                subscriptionEntries = emptyList(),
                subscriptionPendingInsecure = false,
                subscriptionRejected = 0,
            )
        }
    }

    fun subscriptionsBack() {
        val current = _state.value
        when {
            current.subscriptionAddVisible -> _state.update {
                it.copy(subscriptionAddVisible = false, subscriptionError = null)
            }
            current.subscriptionPageId != null -> _state.update {
                it.copy(subscriptionPageId = null, subscriptionEntries = emptyList(), subscriptionPendingInsecure = false, subscriptionError = null)
            }
            else -> closeSubscriptions()
        }
    }

    fun openSubscriptionAdd() {
        _state.update {
            it.copy(
                subscriptionAddVisible = true,
                subscriptionName = "",
                subscriptionUrl = "",
                subscriptionError = null,
                subscriptionBusy = false,
            )
        }
    }

    fun onSubscriptionNameChange(value: String) {
        _state.update { it.copy(subscriptionName = value, subscriptionError = null) }
    }

    fun onSubscriptionUrlChange(value: String) {
        _state.update { it.copy(subscriptionUrl = value, subscriptionError = null) }
    }

    fun submitSubscription() {
        val current = _state.value
        viewModelScope.launch {
            _state.update { it.copy(subscriptionBusy = true, subscriptionError = null) }
            val result = withContext(ioDispatcher) { controller.addSubscription(current.subscriptionName, current.subscriptionUrl) }
            when (result) {
                is VpnRouteResult.Success -> _state.update {
                    val added = currentSetup?.subscriptions?.lastOrNull { sub -> current.subscriptionUrl.isNotBlank() && sub.url == current.subscriptionUrl.trim() }
                    it.copy(
                        subscriptionBusy = false,
                        subscriptionAddVisible = false,
                        subscriptionName = "",
                        subscriptionUrl = "",
                        subscriptionError = null,
                        subscriptionPageId = added?.id ?: it.subscriptionPageId,
                    )
                }
                is VpnRouteResult.Invalid -> _state.update { it.copy(subscriptionBusy = false, subscriptionError = result.message) }
                is VpnRouteResult.NeedsConfirmation -> _state.update { it.copy(subscriptionBusy = false, subscriptionError = result.message) }
                is VpnRouteResult.SaveFailed -> _state.update { it.copy(subscriptionBusy = false, localError = result.message) }
                is VpnRouteResult.Unreadable -> _state.update { it.copy(subscriptionBusy = false, localError = result.message) }
            }
        }
    }

    fun openSubscriptionPage(subscriptionId: String) {
        _state.update {
            it.copy(
                subscriptionPageId = subscriptionId,
                subscriptionEntries = emptyList(),
                subscriptionError = null,
                subscriptionPendingInsecure = false,
            )
        }
        rebuildSubscriptionEntries()
    }

    fun refreshSubscription(subscriptionId: String, confirmInsecure: Boolean = false) {
        viewModelScope.launch {
            _state.update { it.copy(subscriptionBusy = true, subscriptionError = null) }
            val result = withContext(ioDispatcher) { controller.refreshSubscription(subscriptionId, confirmInsecure) }
            when (result) {
                is VpnRouteResult.Success -> _state.update { it.copy(subscriptionBusy = false, subscriptionError = null) }
                is VpnRouteResult.NeedsConfirmation -> _state.update { it.copy(subscriptionBusy = false, subscriptionError = result.message) }
                is VpnRouteResult.Invalid -> _state.update { it.copy(subscriptionBusy = false, subscriptionError = result.message) }
                is VpnRouteResult.SaveFailed -> _state.update { it.copy(subscriptionBusy = false, localError = result.message) }
                is VpnRouteResult.Unreadable -> _state.update { it.copy(subscriptionBusy = false, localError = result.message) }
            }
        }
    }

    fun removeSubscription(subscriptionId: String) {
        viewModelScope.launch {
            _state.update { it.copy(subscriptionBusy = true, subscriptionError = null) }
            val result = withContext(ioDispatcher) { controller.removeSubscription(subscriptionId) }
            when (result) {
                is VpnRouteResult.Success -> _state.update {
                    it.copy(
                        subscriptionBusy = false,
                        subscriptionPageId = null,
                        subscriptionEntries = emptyList(),
                        subscriptionPendingInsecure = false,
                    )
                }
                is VpnRouteResult.Invalid -> _state.update { it.copy(subscriptionBusy = false, subscriptionError = result.message) }
                is VpnRouteResult.SaveFailed -> _state.update { it.copy(subscriptionBusy = false, localError = result.message) }
                is VpnRouteResult.Unreadable -> _state.update { it.copy(subscriptionBusy = false, localError = result.message) }
                else -> _state.update { it.copy(subscriptionBusy = false) }
            }
        }
    }

    fun toggleSubscriptionEntry(fingerprint: String) {
        _state.update { ui ->
            ui.copy(subscriptionEntries = ui.subscriptionEntries.map { e ->
                if (e.fingerprint == fingerprint) e.copy(selected = !e.selected) else e
            })
        }
    }

    fun addSelectedSubscriptionEntries(confirmInsecure: Boolean = false) {
        val current = _state.value
        val subscriptionId = current.subscriptionPageId ?: return
        val selected = current.subscriptionEntries.filter { it.selected }.map { it.fingerprint }.toSet()
        if (selected.isEmpty()) {
            _state.update { it.copy(subscriptionError = "Select at least one server.") }
            return
        }
        viewModelScope.launch {
            _state.update { it.copy(subscriptionBusy = true, subscriptionError = null) }
            val result = withContext(ioDispatcher) {
                controller.addSubscriptionEntries(subscriptionId, selected, confirmInsecure)
            }
            when (result) {
                is VpnRouteResult.Success -> _state.update { it.copy(subscriptionBusy = false) }
                is VpnRouteResult.NeedsConfirmation -> _state.update { it.copy(subscriptionBusy = false, subscriptionError = result.message) }
                is VpnRouteResult.Invalid -> _state.update { it.copy(subscriptionBusy = false, subscriptionError = result.message) }
                is VpnRouteResult.SaveFailed -> _state.update { it.copy(subscriptionBusy = false, localError = result.message) }
                is VpnRouteResult.Unreadable -> _state.update { it.copy(subscriptionBusy = false, localError = result.message) }
            }
        }
    }

    private fun rebuildSubscriptions() {
        val setup = currentSetup ?: run {
            _state.update { it.copy(subscriptionRows = emptyList()) }
            return
        }
        val rows = setup.subscriptions.map { sub ->
            VpnSubscriptionRow(
                id = sub.id,
                name = sub.name,
                entryCount = sub.entries.size,
                updatedAt = sub.updatedAt,
                error = sub.lastError,
                pendingReview = sub.pending.isNotEmpty() || sub.pendingInsecure,
            )
        }
        _state.update { it.copy(subscriptionRows = rows) }
        rebuildSubscriptionEntries()
    }

    private fun rebuildSubscriptionEntries() {
        val page = _state.value.subscriptionPageId ?: return
        val sub = currentSetup?.subscriptions?.firstOrNull { it.id == page } ?: return
        val selectedBefore = _state.value.subscriptionEntries.filter { it.selected }.map { it.fingerprint }.toSet()
        val entries = (sub.entries + sub.pending).distinctBy { it.fingerprint }.map { entry ->
            VpnSubscriptionEntryRow(
                fingerprint = entry.fingerprint,
                protocol = entry.config.protocol,
                badge = entry.config.badge,
                label = VpnRoutes.truncateName(entry.label, 64),
                insecure = entry.config.insecure,
                selected = entry.fingerprint in selectedBefore,
                pending = sub.pending.any { it.fingerprint == entry.fingerprint },
            )
        }
        _state.update {
            it.copy(
                subscriptionEntries = entries,
                subscriptionPendingInsecure = sub.pendingInsecure,
                subscriptionRejected = sub.rejected,
                subscriptionError = it.subscriptionError ?: sub.lastError,
            )
        }
    }

    fun openSites() {
        _state.update { it.copy(sitesVisible = true, sitesNotice = null, sitesQuery = "", siteUndoVisible = false, siteUndoKeys = emptySet()) }
        rebuildSites()
    }

    fun closeSites() {
        _state.update {
            it.copy(
                sitesVisible = false,
                siteDialogVisible = false,
                siteImportVisible = false,
                siteUndoVisible = false,
                siteUndoKeys = emptySet(),
                sitesNotice = null,
                siteInput = "",
                siteInputError = null,
                siteSharedWarning = null,
                siteConfirmShared = false,
                siteImportText = "",
                siteImportError = null,
                siteImportPreview = null,
            )
        }
    }

    fun sitesBack() {
        val current = _state.value
        when {
            current.siteImportVisible -> _state.update {
                it.copy(siteImportVisible = false, siteImportText = "", siteImportPreview = null, siteImportError = null)
            }
            current.siteDialogVisible -> _state.update {
                it.copy(siteDialogVisible = false, siteDialogKey = null, siteInput = "", siteInputError = null, siteSharedWarning = null, siteConfirmShared = false)
            }
            else -> closeSites()
        }
    }

    fun onSitesQueryChange(value: String) {
        _state.update { it.copy(sitesQuery = value) }
    }

    fun rebuildSites() {
        val setup = currentSetup ?: return
        val active = setup.activeProfile ?: return
        val rows = active.sites.entries.map { (key, target) ->
            val label = when (target) {
                BLOCK -> "Block"
                DIRECT -> "Direct"
                else -> setup.route(target)?.name ?: "Missing route"
            }
            val badge = when (target) {
                BLOCK -> "BLOCK"
                DIRECT -> "DIRECT"
                else -> routeBadge(setup.route(target)?.kind)
            }
            val shadow = if (target == BLOCK) null else Sites.shadowReason(setup, key, DnsRules.magicDns(_state.value.tailscaleStatus, setup.tailnetDnsCopy))
            val unavailable = when {
                target == BLOCK -> null
                shadow != null -> "Not applied: ${shadow.replaceFirstChar { it.lowercase() }}"
                target == DIRECT -> null
                setup.route(target) == null -> "Route no longer exists. Pick another destination."
                setup.route(target)?.kind == ROUTE_KIND_SOCKS5 -> "Phone proxy routes can't be used for website rules."
                else -> null
            }
            SiteRuleRow(key, target, label, badge, unavailable)
        }.sortedBy { it.key }
        _state.update { ui ->
            ui.copy(
                siteCount = rows.size,
                siteAppliedCount = rows.count { it.unavailableReason == null },
                siteRows = rows,
                siteUndoVisible = ui.siteUndoVisible && ui.siteUndoKeys.isNotEmpty(),
            )
        }
    }

    fun openAddSite() {
        _state.update {
            it.copy(
                siteDialogVisible = true,
                siteDialogKey = null,
                siteInput = "",
                siteInputError = null,
                siteTarget = BLOCK,
                siteSharedWarning = null,
                siteConfirmShared = false,
                siteUndoVisible = false,
                siteUndoKeys = emptySet(),
            )
        }
    }

    fun openSiteEditor(key: String) {
        val target = currentSetup?.activeProfile?.sites?.get(key) ?: return
        _state.update {
            it.copy(
                siteDialogVisible = true,
                siteDialogKey = key,
                siteInput = key,
                siteInputError = null,
                siteTarget = target,
                siteSharedWarning = null,
                siteConfirmShared = false,
                siteUndoVisible = false,
                siteUndoKeys = emptySet(),
            )
        }
    }

    fun onSiteInputChange(value: String) {
        val refusal = runCatching { Sites.refusal(value) }.getOrNull()
        _state.update {
            it.copy(
                siteInput = value,
                siteInputError = null,
                siteSharedWarning = if (refusal != null && refusal.contains("shared ending")) refusal else null,
                siteConfirmShared = false,
            )
        }
    }

    fun selectSiteTarget(target: String) {
        _state.update { it.copy(siteTarget = target) }
    }

    fun confirmSharedSite() {
        _state.update { it.copy(siteConfirmShared = true, siteSharedWarning = null) }
    }

    fun saveSite() {
        val current = _state.value
        val input = if (current.siteDialogKey != null) current.siteDialogKey else current.siteInput
        viewModelScope.launch {
            _state.update { it.copy(providerBusy = true, siteInputError = null) }
            val result = withContext(ioDispatcher) {
                controller.setSiteRule(input.orEmpty(), current.siteTarget, current.siteConfirmShared)
            }
            when (result) {
                is VpnRouteResult.Success -> _state.update {
                    it.copy(
                        providerBusy = false,
                        siteDialogVisible = false,
                        siteDialogKey = null,
                        siteInput = "",
                        siteInputError = null,
                        siteSharedWarning = null,
                        siteUndoVisible = false,
                        siteUndoKeys = emptySet(),
                    )
                }
                is VpnRouteResult.NeedsConfirmation -> _state.update {
                    it.copy(providerBusy = false, siteSharedWarning = result.message)
                }
                is VpnRouteResult.Invalid -> _state.update { it.copy(providerBusy = false, siteInputError = result.message) }
                is VpnRouteResult.SaveFailed -> _state.update { it.copy(providerBusy = false, localError = result.message) }
                is VpnRouteResult.Unreadable -> _state.update { it.copy(providerBusy = false, localError = result.message) }
            }
        }
    }

    fun removeSite(key: String) {
        viewModelScope.launch {
            val result = withContext(ioDispatcher) { controller.removeSiteRule(key) }
            when (result) {
                is VpnRouteResult.Success -> _state.update {
                    it.copy(siteDialogVisible = false, siteDialogKey = null, siteInputError = null, siteUndoVisible = false, siteUndoKeys = emptySet())
                }
                is VpnRouteResult.Invalid -> _state.update { it.copy(siteInputError = result.message) }
                is VpnRouteResult.SaveFailed -> _state.update { it.copy(localError = result.message) }
                is VpnRouteResult.Unreadable -> _state.update { it.copy(localError = result.message) }
                else -> Unit
            }
        }
    }

    fun openSiteImport() {
        _state.update {
            it.copy(
                siteImportVisible = true,
                siteImportText = "",
                siteImportError = null,
                siteImportPreview = null,
            )
        }
    }

    fun onSiteImportTextChange(value: String) {
        val active = currentSetup?.activeProfile
        if (active == null) return
        val preview = runCatching { Sites.importPreview(value, active.sites) }.getOrNull()
        _state.update { ui ->
            val total = preview?.let { active.sites.size + it.names.size + it.changed.size } ?: active.sites.size
            ui.copy(
                siteImportText = value,
                siteImportError = if (preview == null && value.isNotEmpty()) "That list is too large to import." else null,
                siteImportPreview = preview?.let {
                    SiteImportPreviewUi(
                        newCount = it.names.size,
                        changedCount = it.changed.size,
                        duplicateCount = it.duplicates.size,
                        skipped = it.skipped.size,
                        shared = it.shared,
                        totalAfter = total,
                    )
                },
            )
        }
    }

    fun confirmSiteImport() {
        val current = _state.value
        val preview = current.siteImportPreview
        if (preview == null || (preview.shared.isNotEmpty() && !current.siteConfirmShared)) {
            _state.update { it.copy(siteImportError = "Review the shared endings before importing.") }
            return
        }
        val active = currentSetup?.activeProfile ?: return
        val parsed = runCatching { Sites.importPreview(current.siteImportText, active.sites) }.getOrNull()
            ?: return
        val additions = parsed.names + parsed.changed
        viewModelScope.launch {
            _state.update { it.copy(providerBusy = true, siteImportError = null) }
            val result = withContext(ioDispatcher) { controller.importWebsiteBlocklist(current.siteImportText) }
            when (result) {
                is VpnRouteResult.Success -> _state.update {
                    it.copy(
                        providerBusy = false,
                        siteImportVisible = false,
                        siteImportText = "",
                        siteImportPreview = null,
                        siteUndoKeys = additions,
                        siteUndoVisible = true,
                    )
                }
                is VpnRouteResult.Invalid -> _state.update { it.copy(providerBusy = false, siteImportError = result.message) }
                is VpnRouteResult.SaveFailed -> _state.update { it.copy(providerBusy = false, localError = result.message) }
                is VpnRouteResult.Unreadable -> _state.update { it.copy(providerBusy = false, localError = result.message) }
                else -> _state.update { it.copy(providerBusy = false) }
            }
        }
    }

    fun confirmSiteImportShared() {
        _state.update { it.copy(siteConfirmShared = true) }
    }

    fun undoSiteImport() {
        val keys = _state.value.siteUndoKeys
        if (keys.isEmpty()) {
            _state.update { it.copy(siteUndoVisible = false, sitesNotice = "That change can no longer be undone.") }
            return
        }
        viewModelScope.launch {
            val result = withContext(ioDispatcher) { controller.undoWebsiteBlocklist(keys) }
            when (result) {
                is VpnRouteResult.Success -> _state.update {
                    it.copy(siteUndoKeys = emptySet(), siteUndoVisible = false, sitesNotice = "Import undone.")
                }
                is VpnRouteResult.Invalid -> _state.update { it.copy(siteUndoKeys = emptySet(), siteUndoVisible = false, sitesNotice = result.message) }
                is VpnRouteResult.SaveFailed -> _state.update { it.copy(localError = result.message) }
                is VpnRouteResult.Unreadable -> _state.update { it.copy(localError = result.message) }
                else -> Unit
            }
        }
    }

    fun setBlockLan(enabled: Boolean) {
        viewModelScope.launch {
            _state.update { it.copy(appsApplying = true, appsNotice = null) }
            val result = controller.setBlockLan(enabled)
            when (result) {
                is VpnAppResult.Success -> _state.update { it.copy(appsApplying = false) }
                is VpnAppResult.Invalid -> _state.update { it.copy(appsApplying = false, appsNotice = result.message) }
                is VpnAppResult.SaveFailed -> _state.update { it.copy(appsApplying = false, localError = result.message) }
                is VpnAppResult.Unreadable -> _state.update { it.copy(appsApplying = false, localError = result.message) }
            }
        }
    }

    fun openProtection() {
        _state.update { it.copy(protectionVisible = true, filterValueDialogId = null, filterValueError = null) }
        rebuildProtection()
        rebuildLocalNames()
    }

    fun closeProtection() {
        _state.update {
            it.copy(
                protectionVisible = false,
                filterValueDialogId = null,
                filterValueInput = "",
                filterValueError = null,
                filterAppPickerVisible = false,
                filterAppQuery = "",
                filterAppPickerError = null,
            )
        }
    }

    fun protectionBack() {
        val current = _state.value
        when {
            current.filterValueDialogId != null ->
                _state.update { it.copy(filterValueDialogId = null, filterValueInput = "", filterValueError = null) }
            current.filterAppPickerVisible -> closeFilterAppPicker()
            else -> closeProtection()
        }
    }

    fun openLocalNames() {
        _state.update {
            it.copy(
                localNamesVisible = true,
                localNameDialogVisible = false,
                localNamesUi = it.localNamesUi.copy(error = null, notice = null, listError = null),
                localNameSheet = it.localNameSheet.copy(serverError = null, deleteNote = null),
            )
        }
        rebuildLocalNames()
    }

    fun openRoutesFromLocalNames() {
        closeLocalNames()
        openAddRoute()
    }

    fun closeLocalNames() {
        _state.update {
            it.copy(
                localNamesVisible = false,
                localNameDialogVisible = false,
                localNamesUi = it.localNamesUi.copy(
                    original = null,
                    input = "",
                    server = "",
                    via = "",
                    error = null,
                    warning = null,
                    notice = null,
                    listError = null,
                ),
                localNameSheet = it.localNameSheet.copy(serverError = null, deleteNote = null),
            )
        }
    }

    fun localNamesBack() {
        val current = _state.value
        if (current.localNameDialogVisible) {
            dismissLocalNameDialog()
        } else {
            closeLocalNames()
        }
    }

    private fun tailnetUsable(status: TailnetStatus?): Boolean = status?.isRunning == true

    private fun localRouteUnavailable(setup: VpnSetup, route: VpnRoute): String? = when (route.kind) {
        ROUTE_KIND_WIREGUARD -> {
            val peer = route.wg ?: return "WireGuard settings are missing."
            runCatching { WgConf.requireFullTunnel(peer) }.exceptionOrNull()?.let { error -> safeReason(error) }
        }
        ROUTE_KIND_TAILNET -> null
        else -> "Pick a Tailnet or WireGuard route for this name."
    }

    fun rebuildLocalNames() {
        val setup = currentSetup ?: return
        val ui = _state.value
        val status = ui.tailscaleStatus
        val tailscale = tailnetUsable(status)
        val phase = ui.phase
        val routes = setup.routes.filter { it.kind == ROUTE_KIND_TAILNET || it.kind == ROUTE_KIND_WIREGUARD }
        val rows = setup.dnsRules.map { rule ->
            val route = setup.route(rule.viaRouteId)
            val viaLabel = route?.name ?: "Route removed"
            val validation = DnsRules.storedProblem(rule, setup, status)
            val routeProblem = route?.let { localRouteUnavailable(setup, it) }
            val state = when {
                rule.viaRouteId == DnsRules.VIA_TAILNET && !tailscale -> "Waiting for Tailscale to run"
                route == null -> "Unavailable: route removed"
                routeProblem != null -> "Unavailable: $routeProblem"
                validation != null -> "Unavailable: $validation"
                route.kind == ROUTE_KIND_TAILNET && !tailscale -> "Waiting for Tailscale to run"
                phase != VpnPhase.On -> "Applied when taildots is on"
                else -> "Applied"
            }
            val unavailable = route == null || routeProblem != null || validation != null ||
                (route.kind == ROUTE_KIND_TAILNET && !tailscale)
            LocalNameRuleRow(
                rule.names,
                rule.server,
                rule.viaRouteId,
                viaLabel,
                state,
                unavailable,
                DnsRules.publicEnding(rule.names),
            )
        }
        val copy = setup.tailnetDnsCopy?.takeIf { stored ->
            status?.controlUrl?.let { TsDns.sameServer(it, stored.controlUrl) } ?: true
        }
        val magic = DnsRules.magicDns(status, copy)
        val own = setup.dnsRules.map { it.names }
        val tsNames = listOf("ts.net") + if (magic.isNotEmpty()) listOf(magic) else emptyList()
        val effective = DnsRules.effective(setup, tailscale, status)
        val tailnetEffective = effective.drop(setup.dnsRules.size)
        val tailnetByName = tailnetEffective.associateBy { it.names }
        val tailRows = copy?.routes?.mapNotNull { route ->
            if (TsDns.isReverse(route.names) && route.servers.isEmpty() && route.resolvers.isEmpty()) return@mapNotNull null
            val effectiveRule = tailnetByName[route.names]
            val reverse = TsDns.isReverse(route.names)
            val matchesOwn = own.any { DnsRules.under(route.names, it) }
            val matchesTs = tsNames.any { DnsRules.under(route.names, it) }
            val state = when {
                route.names == "." -> "Not applied: taildots doesn't override all DNS"
                reverse -> "Not supported: reverse lookups for these addresses are refused"
                !route.applies && matchesTs -> "Not applied: your tailnet's names are answered through Tailscale already"
                !route.applies -> DnsRules.refusal(route.names, magic)?.let { "Not applied: ${it.replaceFirstChar(Char::lowercase)}" }
                    ?: "Not applied"
                !tailscale -> "Not used while Tailscale is off"
                !setup.tailnetDnsToggle -> "Not used: the switch is off"
                matchesTs -> if (route.servers.isEmpty()) "Answered by Tailscale" else "Not applied: your tailnet's names are answered through Tailscale already"
                matchesOwn -> {
                    val winner = own.filter { DnsRules.under(route.names, it) }.maxByOrNull { it.length }
                    "Your rule for ${winner ?: "these names"} is used instead"
                }
                !copy.confirmed -> "Refused until Tailscale signs in again"
                effectiveRule == null || effectiveRule.server.isBlank() -> {
                    val decision = DnsRules.tailnetDecision(route, setup, status)
                    val reason = decision.problem ?: "taildots can't use this kind of server"
                    "These names won't resolve: $reason"
                }
                else -> {
                    val by = if (effectiveRule.server == DnsRules.TAILNET_DNS) "Tailscale" else effectiveRule.server
                    val via = if (effectiveRule.viaRouteId == DnsRules.VIA_TAILNET) {
                        "through Tailscale"
                    } else setup.route(effectiveRule.viaRouteId)?.name?.let { "asked through $it" } ?: "through Tailscale"
                    "Answered by $by · $via" + if (phase == VpnPhase.On) "" else " · Applied when taildots is on"
                }
            }
            val refused = state.startsWith("These names won't resolve") || state.startsWith("Refused")
            TailnetDnsRow(route.names, route.servers.joinToString(", ").ifBlank { "None" }, state, refused)
        }.orEmpty()
        val notice = when {
            !tailscale && copy != null && !copy.confirmed -> "Waiting for Tailscale to sign in again. Until then these names are refused."
            copy == null -> "Not read from Tailscale yet."
            copy.routes.isEmpty() -> "Your tailnet hasn't set any."
            !copy.confirmed -> "Waiting for Tailscale to sign in again. Until then these names are refused."
            else -> null
        }
        val used = tailRows.count { it.state.startsWith("Answered") }
        val summary = if (!tailscale || !setup.tailnetDnsToggle || tailRows.isEmpty()) null else {
            val count = if (tailRows.size == 1) "1 rule" else "${tailRows.size} rules"
            if (used == tailRows.size) "$count from your tailnet, all used"
            else "$count from your tailnet, ${tailRows.size - used} not used"
        }
        val broken = rows.count { it.unavailable } + if (phase == VpnPhase.On) tailRows.count { it.refused } else 0
        _state.update {
            it.copy(
                localNamesUi = it.localNamesUi.copy(
                    rules = rows,
                    routes = routes.map { route -> route.id to route.name },
                    tailnetSummary = summary,
                    hubLine = (rows.count { rule -> !rule.unavailable } + used).let { count ->
                        when (count) {
                            0 -> null
                            1 -> "1 local name"
                            else -> "$count local names"
                        }
                    },
                    brokenCount = broken,
                    tailnetDnsEnabled = setup.tailnetDnsToggle,
                    tailnetRows = tailRows,
                    tailnetDnsNotice = notice,
                    tailnetAvailable = effectiveLocalNamesTailnetAvailable(status, setup),
                    tailnetReachOff = !tailscale,
                ),
            )
        }
    }

    private fun effectiveLocalNamesTailnetAvailable(status: TailnetStatus?, setup: VpnSetup?): Boolean {
        val current = setup ?: return false
        return status?.isRunning == true || current.routes.any { it.isTailscale } ||
            current.tailnetDnsCopy != null || current.dnsRules.any { it.viaRouteId == DnsRules.VIA_TAILNET }
    }

    fun openAddLocalName() {
        val setup = currentSetup ?: return
        val routes = setup.routes.filter { it.kind == ROUTE_KIND_TAILNET || it.kind == ROUTE_KIND_WIREGUARD }
        if (routes.isEmpty()) {
            _state.update { it.copy(localNamesUi = it.localNamesUi.copy(notice = "Set up a Tailscale/Tailnet route or a WireGuard route first in Routes.")) }
            return
        }
        if (setup.dnsRules.size >= DnsRules.MAX) {
            _state.update { it.copy(localNamesUi = it.localNamesUi.copy(notice = "You can keep up to ${DnsRules.MAX}.")) }
            return
        }
        _state.update {
            it.copy(
                localNameDialogVisible = true,
                localNamesUi = it.localNamesUi.copy(
                    original = null,
                    input = "",
                    server = "",
                    via = routes.first().id,
                    error = null,
                    warning = null,
                    notice = null,
                ),
                localNameSheet = it.localNameSheet.copy(serverError = null, deleteNote = null),
            )
        }
    }

    fun openEditLocalName(name: String) {
        val setup = currentSetup ?: return
        val rule = setup.dnsRules.firstOrNull { it.names == name } ?: return
        _state.update {
            it.copy(
                localNameDialogVisible = true,
                localNamesUi = it.localNamesUi.copy(
                    original = name,
                    input = rule.names,
                    server = rule.server,
                    via = rule.viaRouteId,
                    error = null,
                    warning = DnsRules.publicEnding(rule.names),
                    notice = null,
                ),
                localNameSheet = it.localNameSheet.copy(serverError = null, deleteNote = null),
            )
        }
        viewModelScope.launch {
            val note = withContext(ioDispatcher) {
                controller.localNameDeleteNote(name, _state.value.tailscaleStatus)
            }
            if (_state.value.localNameOriginal == name) {
                _state.update { it.copy(localNameSheet = it.localNameSheet.copy(deleteNote = note)) }
            }
        }
    }

    fun onLocalNameInputChange(value: String) {
        val setup = currentSetup
        val status = _state.value.tailscaleStatus
        val canonical = DnsRules.canonical(value)
        val warning = canonical?.let(DnsRules::publicEnding)
        val error = setup?.let { DnsRules.namesError(it, value, _state.value.localNameOriginal, status) }
        _state.update {
            it.copy(
                localNamesUi = it.localNamesUi.copy(input = value, error = error, warning = warning, notice = null),
                localNameSheet = it.localNameSheet.copy(
                    serverError = setup?.let { s -> DnsRules.serverError(s, it.localNameServer, it.localNameVia, status) },
                    deleteNote = if (value != it.localNameOriginal) null else it.localNameSheet.deleteNote,
                ),
            )
        }
    }

    fun onLocalNameServerChange(value: String) {
        val setup = currentSetup
        val status = _state.value.tailscaleStatus
        val before = _state.value.localNameOriginal?.let { name -> setup?.dnsRules?.firstOrNull { it.names == name } }
        _state.update { current ->
            current.copy(
                localNamesUi = current.localNamesUi.copy(
                    server = value,
                    error = setup?.let { DnsRules.namesError(it, current.localNameInput, current.localNameOriginal, status) },
                    notice = null,
                ),
                localNameSheet = current.localNameSheet.copy(
                    serverError = setup?.let { DnsRules.serverError(it, value, current.localNameVia, status, before) },
                ),
            )
        }
    }

    fun selectLocalNameVia(routeId: String) {
        val setup = currentSetup
        val status = _state.value.tailscaleStatus
        val before = _state.value.localNameOriginal?.let { name -> setup?.dnsRules?.firstOrNull { it.names == name } }
        _state.update { current ->
            current.copy(
                localNamesUi = current.localNamesUi.copy(
                    via = routeId,
                    error = setup?.let { DnsRules.namesError(it, current.localNameInput, current.localNameOriginal, status) },
                    notice = null,
                ),
                localNameSheet = current.localNameSheet.copy(
                    serverError = setup?.let { DnsRules.serverError(it, current.localNameServer, routeId, status, before) },
                ),
            )
        }
    }

    fun dismissLocalNameDialog() {
        _state.update {
            it.copy(
                localNameDialogVisible = false,
                localNamesUi = it.localNamesUi.copy(
                    original = null,
                    input = "",
                    server = "",
                    via = "",
                    error = null,
                    warning = null,
                    notice = null,
                ),
                localNameSheet = it.localNameSheet.copy(serverError = null, deleteNote = null),
            )
        }
    }

    fun saveLocalName() {
        val current = _state.value
        val setup = currentSetup
        if (setup != null) {
            val nameError = DnsRules.namesError(setup, current.localNameInput, current.localNameOriginal, current.tailscaleStatus)
            val serverError = DnsRules.serverError(setup, current.localNameServer, current.localNameVia, current.tailscaleStatus)
            if (nameError != null || serverError != null || current.localNameInput.isBlank() || current.localNameServer.isBlank()) {
                _state.update {
                    it.copy(
                        localNamesUi = it.localNamesUi.copy(
                            error = nameError ?: if (current.localNameInput.isBlank()) "Enter a valid name ending, such as lan or home.arpa." else null,
                        ),
                        localNameSheet = it.localNameSheet.copy(
                            serverError = serverError ?: if (current.localNameServer.isBlank()) "Enter a valid IPv4 server address." else null,
                        ),
                    )
                }
                return
            }
        }
        viewModelScope.launch {
            _state.update {
                it.copy(
                    providerBusy = true,
                    localNamesUi = it.localNamesUi.copy(error = null, notice = null),
                    localNameSheet = it.localNameSheet.copy(serverError = null),
                )
            }
            val result = withContext(ioDispatcher) {
                controller.setDnsRule(
                    current.localNameInput,
                    current.localNameServer,
                    current.localNameVia,
                    current.localNameOriginal,
                    current.tailscaleStatus,
                )
            }
            when (result) {
                is VpnRouteResult.Success -> _state.update {
                    it.copy(
                        providerBusy = false,
                        localNameDialogVisible = false,
                        localNamesUi = it.localNamesUi.copy(
                            original = null,
                            input = "",
                            server = "",
                            via = "",
                            error = null,
                            warning = null,
                            notice = null,
                        ),
                        localNameSheet = it.localNameSheet.copy(serverError = null, deleteNote = null),
                    )
                }
                is VpnRouteResult.Invalid -> _state.update {
                    it.copy(
                        providerBusy = false,
                        localNamesUi = it.localNamesUi.copy(error = result.message),
                        localNameSheet = it.localNameSheet.copy(deleteNote = null),
                    )
                }
                is VpnRouteResult.SaveFailed -> _state.update { it.copy(providerBusy = false, localError = result.message) }
                is VpnRouteResult.Unreadable -> _state.update { it.copy(providerBusy = false, localError = result.message) }
                else -> _state.update { it.copy(providerBusy = false) }
            }
        }
    }

    fun removeLocalName() {
        val name = _state.value.localNameOriginal ?: return
        viewModelScope.launch {
            _state.update { it.copy(providerBusy = true, localNamesUi = it.localNamesUi.copy(error = null, notice = null)) }
            val result = withContext(ioDispatcher) { controller.removeDnsRule(name) }
            when (result) {
                is VpnRouteResult.Success -> _state.update {
                    it.copy(
                        providerBusy = false,
                        localNameDialogVisible = false,
                        localNamesUi = it.localNamesUi.copy(
                            original = null,
                            input = "",
                            server = "",
                            via = "",
                            error = null,
                            warning = null,
                            notice = null,
                        ),
                        localNameSheet = it.localNameSheet.copy(serverError = null, deleteNote = null),
                    )
                }
                is VpnRouteResult.Invalid -> _state.update {
                    it.copy(
                        providerBusy = false,
                        localNamesUi = it.localNamesUi.copy(error = result.message),
                        localNameSheet = it.localNameSheet.copy(deleteNote = null),
                    )
                }
                is VpnRouteResult.SaveFailed -> _state.update { it.copy(providerBusy = false, localError = result.message) }
                is VpnRouteResult.Unreadable -> _state.update { it.copy(providerBusy = false, localError = result.message) }
                else -> _state.update { it.copy(providerBusy = false) }
            }
        }
    }

    fun setTailnetDns(enabled: Boolean) {
        viewModelScope.launch {
            _state.update { it.copy(localNamesUi = it.localNamesUi.copy(listError = null)) }
            val result = withContext(ioDispatcher) { controller.setTailnetDns(enabled) }
            when (result) {
                is VpnRouteResult.Success -> _state.update {
                    it.copy(localNamesUi = it.localNamesUi.copy(tailnetDnsEnabled = enabled))
                }
                is VpnRouteResult.Invalid -> _state.update {
                    it.copy(localNamesUi = it.localNamesUi.copy(listError = result.message))
                }
                is VpnRouteResult.SaveFailed -> _state.update { it.copy(localError = result.message) }
                is VpnRouteResult.Unreadable -> _state.update { it.copy(localError = result.message) }
                else -> Unit
            }
        }
    }

    fun rebuildProtection() {
        val setup = currentSetup ?: return
        val filter = setup.filter
        val server = filter.server()
        val active = setup.activeProfile
        val defaultId = active?.defaultRouteId
        val assigned = active?.apps.orEmpty()
        val directPkgs = assigned.filterValues { it == DIRECT }.keys.sorted()
        val throughPkgs = filter.throughPackages(assigned)
        val options = buildList {
            add(
                FilterOptionRow(
                    id = null,
                    name = "None",
                    description = "Each provider's own blocking, set on its page; Direct apps use the phone's DNS.",
                    selected = filter.id == null,
                ),
            )
            Filters.all.forEach { d ->
                add(
                    FilterOptionRow(
                        id = d.id,
                        name = d.name,
                        description = d.blocks,
                        selected = filter.id == d.id,
                        detail = when {
                            d.id == "nextdns" && filter.id == "nextdns" && filter.value.isBlank() -> "Needs setup"
                            d.id == "nextdns" && filter.id == "nextdns" -> "Profile saved"
                            d.id == "nextdns" -> "Needs setup"
                            else -> null
                        },
                    ),
                )
            }
            add(
                FilterOptionRow(
                    id = Filters.OWN,
                    name = "Own DNS server",
                    description = if (filter.id == Filters.OWN) {
                        when {
                            server == null -> "Invalid server"
                            server.plain -> "not encrypted"
                            else -> "Custom server saved"
                        }
                    } else {
                        "https://… (DNS over HTTPS) or tls://… (DNS over TLS)"
                    },
                    selected = filter.id == Filters.OWN,
                ),
            )
        }
        val applied = filter.appliedFor(defaultId, assigned)
        val summary = when {
            filter.id == null -> "Each provider's own blocking"
            server == null -> "not applied"
            !applied -> "${server.name} · not applied"
            else -> {
                val scopes = buildList {
                    if (filter.routes) add("VPN routes")
                    if (filter.direct && defaultId == DIRECT) add("Direct default")
                    if (filter.directApps && directPkgs.isNotEmpty() || filter.apps.any { (pkg, on) -> on && pkg in directPkgs }) add("Direct apps")
                }
                listOfNotNull(server.name.takeIf { scopes.isNotEmpty() }, scopes.joinToString(" and ").takeIf { it.isNotEmpty() })
                    .joinToString(" · ")
                    .ifEmpty { "${server.name} · not applied" }
            }
        }
        val providerNames = if (filter.routes && server != null) {
            setup.routes.filter { route ->
                route.kind == ROUTE_KIND_PROVIDER && route.provider?.let { Providers.get(it)?.protection != null } == true
            }.mapNotNull { route -> route.provider?.let { Providers.get(it)?.name } }.distinct().sorted()
        } else emptyList()
        val providerNote = if (filter.routes && server != null) {
            "Off while the filter is on for VPN routes" + if (providerNames.isNotEmpty()) " (${providerNames.joinToString(", ")})" else ""
        } else null
        val privateDns = server?.privateDns?.takeIf { throughPkgs.isEmpty() }
        val privateNote = when {
            privateDns == null -> null
            throughPkgs.isNotEmpty() -> "Direct apps pass through taildots for the filter; Android's Private DNS stays off for them."
            else -> null
        }
        val hint = privateDns?.takeIf { throughPkgs.isEmpty() }
        val appRows = if (server == null) emptyList() else directPkgs.map { pkg ->
            FilterAppRow(
                packageName = pkg,
                label = installedApps?.firstOrNull { it.packageName == pkg }?.label ?: VpnApps.appLabel(companionGateway, pkg),
                through = filter.throughAssigned(pkg, assigned),
                override = filter.apps[pkg],
            )
        }
        val directNote = when {
            server == null || (directPkgs.isEmpty() && !filter.directApps && filter.apps.isEmpty()) -> null
            filter.directApps -> "Direct apps pass through taildots for the filter, unless set Outside."
            filter.apps.values.any { it } -> "Only Direct apps set Through taildots pass through for the filter."
            else -> "Direct apps stay outside taildots and use the phone's DNS."
        }
        _state.update {
            it.copy(
                filterOptions = options,
                filterSummary = summary,
                filterRoutes = filter.routes,
                filterDirect = filter.direct,
                filterDirectApps = filter.directApps,
                filterNotApplied = filter.id != null && !applied,
                filterPrivateDnsHint = hint,
                filterProviderNote = providerNote,
                filterProviders = providerNames,
                filterDirectAppRows = appRows,
                filterDirectPkgs = directPkgs,
                filterDirectNote = privateNote ?: directNote,
                filterBusy = false,
            )
        }
        rebuildFilterAppPicker()
    }

    fun selectFilter(id: String?) {
        if (id == "nextdns" || id == Filters.OWN) {
            val current = _state.value
            val existing = currentSetup?.filter?.value.orEmpty()
            _state.update {
                it.copy(
                    filterValueDialogId = id,
                    filterValueInput = if (currentSetup?.filter?.id == id) existing else "",
                    filterValueError = null,
                )
            }
            return
        }
        viewModelScope.launch {
            _state.update { it.copy(filterBusy = true, filterError = null, providerError = null) }
            val result = withContext(ioDispatcher) { controller.setFilterSelection(id, "") }
            when (result) {
                is VpnRouteResult.Success -> _state.update { it.copy(filterBusy = false) }
                is VpnRouteResult.Invalid -> _state.update { it.copy(filterBusy = false, filterError = result.message) }
                is VpnRouteResult.SaveFailed -> _state.update { it.copy(filterBusy = false, localError = result.message) }
                is VpnRouteResult.Unreadable -> _state.update { it.copy(filterBusy = false, localError = result.message) }
                else -> _state.update { it.copy(filterBusy = false) }
            }
        }
    }

    fun onFilterValueChange(value: String) {
        _state.update { it.copy(filterValueInput = value, filterValueError = null) }
    }

    fun dismissFilterValueDialog() {
        _state.update { it.copy(filterValueDialogId = null, filterValueInput = "", filterValueError = null) }
    }

    fun saveFilterValue() {
        val id = _state.value.filterValueDialogId ?: return
        val value = _state.value.filterValueInput
        viewModelScope.launch {
            _state.update { it.copy(filterBusy = true, filterValueError = null, filterError = null) }
            val result = withContext(ioDispatcher) { controller.setFilterSelection(id, value) }
            when (result) {
                is VpnRouteResult.Success -> _state.update { it.copy(filterBusy = false, filterValueDialogId = null, filterValueInput = "", filterValueError = null) }
                is VpnRouteResult.Invalid -> _state.update { it.copy(filterBusy = false, filterValueError = result.message) }
                is VpnRouteResult.SaveFailed -> _state.update { it.copy(filterBusy = false, localError = result.message) }
                is VpnRouteResult.Unreadable -> _state.update { it.copy(filterBusy = false, localError = result.message) }
                else -> _state.update { it.copy(filterBusy = false) }
            }
        }
    }

    fun setFilterRoutes(enabled: Boolean) = applyFilterMutation { controller.setFilterRoutes(enabled) }

    fun setFilterDirect(enabled: Boolean) = applyFilterMutation { controller.setFilterDirect(enabled) }

    fun setFilterDirectApps(through: Boolean) = applyFilterMutation { controller.setFilterDirectApps(through) }

    fun setFilterAppOverride(packageName: String, through: Boolean?) =
        applyFilterMutation { controller.setFilterAppOverride(packageName, through) }

    private fun applyFilterMutation(block: suspend () -> VpnRouteResult) {
        viewModelScope.launch {
            _state.update { it.copy(filterBusy = true, filterError = null) }
            val result = withContext(ioDispatcher) { block() }
            when (result) {
                is VpnRouteResult.Success -> _state.update { it.copy(filterBusy = false) }
                is VpnRouteResult.Invalid -> _state.update { it.copy(filterBusy = false, filterError = result.message) }
                is VpnRouteResult.SaveFailed -> _state.update { it.copy(filterBusy = false, localError = result.message) }
                is VpnRouteResult.Unreadable -> _state.update { it.copy(filterBusy = false, localError = result.message) }
                else -> _state.update { it.copy(filterBusy = false) }
            }
        }
    }

    fun openFilterAppPicker() {
        _state.update { it.copy(filterAppPickerVisible = true, filterAppQuery = "", filterAppPickerError = null) }
        rebuildFilterAppPicker()
        if (installedApps == null && appSource != null) loadFilterAppPickerApps()
    }

    fun closeFilterAppPicker() {
        _state.update { it.copy(filterAppPickerVisible = false, filterAppQuery = "", filterAppPickerError = null) }
    }

    fun onFilterAppQueryChange(value: String) {
        _state.update { it.copy(filterAppQuery = value) }
        rebuildFilterAppPicker()
    }

    private fun loadFilterAppPickerApps() {
        val source = appSource ?: return
        _state.update { it.copy(filterAppPickerLoading = true, filterAppPickerError = null) }
        viewModelScope.launch {
            val apps = runCatching { withContext(ioDispatcher) { source.load() } }.getOrNull()
            if (apps == null) {
                _state.update { it.copy(filterAppPickerLoading = false, filterAppPickerError = "Couldn't load installed apps. Try again.") }
                return@launch
            }
            installedApps = apps
            _state.update { it.copy(filterAppPickerLoading = false, filterAppPickerError = null) }
            rebuildFilterAppPicker()
            rebuildApps()
            rebuildProtection()
        }
    }

    fun retryFilterAppPicker() {
        loadFilterAppPickerApps()
    }

    private fun rebuildFilterAppPicker() {
        val ui = _state.value
        if (!ui.filterAppPickerVisible) return
        val setup = currentSetup ?: run {
            _state.update { it.copy(filterAppPickerRows = emptyList()) }
            return
        }
        val active = setup.activeProfile
        val assigned = active?.apps.orEmpty()
        val query = ui.filterAppQuery.trim()
        val rows = assigned.filterValues { it == DIRECT }.keys.map { pkg ->
            FilterAppRow(
                packageName = pkg,
                label = installedApps?.firstOrNull { it.packageName == pkg }?.label ?: VpnApps.appLabel(companionGateway, pkg),
                through = setup.filter.throughAssigned(pkg, assigned),
                override = setup.filter.apps[pkg],
            )
        }.filter { row ->
            query.isEmpty() || row.label.contains(query, true) || row.packageName.contains(query, true)
        }.sortedWith(compareBy({ it.label.lowercase(Locale.US) }, { it.packageName }))
        _state.update { it.copy(filterAppPickerRows = rows) }
    }

    fun openRouteVia(routeId: String) {
        val setup = currentSetup ?: return
        val route = setup.route(routeId) ?: return
        val problem = if (route.via != null) Via.viaProblem(setup, route) else null
        val eligible = Via.eligibleEntries(setup, route)
        val choices = buildList {
            add(ViaChoiceRow(null, "Straight to the server", selected = route.via == null))
            if (eligible.isNotEmpty()) {
                eligible.forEach { entry ->
                    val label = Via.labelFor(setup, route, entry)
                    val native = Via.isNativeCapable(route) && Via.isNativeCapable(entry) && route.provider == entry.provider && route.provider != null &&
                        !route.providerDeclaredDisguised(setup)
                    add(
                        ViaChoiceRow(
                            routeId = entry.id,
                            label = label,
                            subtitle = if (native) "Connect through another route first" else null,
                            oneTunnel = false,
                            selected = route.via == entry.id && !route.viaNative,
                        ),
                    )
                    if (native) {
                        add(
                            ViaChoiceRow(
                                routeId = entry.id,
                                label = "$label, one tunnel",
                                subtitle = "Faster; your network can see the exit server",
                                oneTunnel = true,
                                selected = route.via == entry.id && route.viaNative,
                            ),
                        )
                    }
                }
            }
        }
        _state.update {
            it.copy(
                viaDialogRouteId = routeId,
                viaChoices = choices,
                viaProblem = problem ?: if (eligible.isEmpty() && !Via.isWireGuardExit(route)) {
                    "Only WireGuard routes can use Via"
                } else if (eligible.isEmpty()) {
                    "No eligible entry route. Add another WireGuard or provider route first."
                } else null,
                viaLabel = Via.label(setup, route),
            )
        }
    }

    private fun VpnRoute.providerDeclaredDisguised(setup: VpnSetup): Boolean =
        kind == ROUTE_KIND_PROVIDER && provider?.let { ProviderStore.option(setup, it, "disguise")?.let { mode -> mode != "off" } == true } == true

    fun dismissRouteVia() {
        _state.update { it.copy(viaDialogRouteId = null, viaChoices = emptyList(), viaProblem = null) }
    }

    fun chooseRouteVia(routeId: String, entryId: String?, oneTunnel: Boolean) {
        viewModelScope.launch {
            _state.update { it.copy(providerBusy = true, routeNotice = null) }
            val result = withContext(ioDispatcher) { controller.setRouteVia(routeId, entryId, oneTunnel) }
            when (result) {
                is VpnRouteResult.Success -> _state.update { it.copy(providerBusy = false, viaDialogRouteId = null, viaChoices = emptyList(), viaProblem = null) }
                is VpnRouteResult.Invalid -> _state.update { it.copy(providerBusy = false, viaProblem = result.message, routeNotice = result.message) }
                is VpnRouteResult.SaveFailed -> _state.update { it.copy(providerBusy = false, localError = result.message) }
                is VpnRouteResult.Unreadable -> _state.update { it.copy(providerBusy = false, localError = result.message) }
                else -> _state.update { it.copy(providerBusy = false) }
            }
        }
    }

    fun openProfiles(highlightProfileId: String? = null, missingProfileNotice: String? = null) {
        refreshProfilesWifi()
        _state.update {
            it.copy(
                profilesUi = it.profilesUi.copy(visible = true, infoVisible = false, error = null, pickerKey = null, typeDialogVisible = false, reassign = null, highlightedProfileId = highlightProfileId),
                profileNotice = missingProfileNotice ?: it.profileNotice,
            )
        }
        rebuildNetworkProfiles()
    }

    fun openRoutesTab() {
        _state.update { it.copy(routesTabRequested = it.routesTabRequested + 1) }
    }

    fun closeProfiles() {
        _state.update {
            it.copy(
                profilesUi = it.profilesUi.copy(
                    visible = false,
                    infoVisible = false,
                    pickerKey = null,
                    pickerTitle = "",
                    pickerChoices = emptyList(),
                    typeDialogVisible = false,
                    typeInput = "",
                    typeError = null,
                    reassign = null,
                    error = null,
                ),
            )
        }
    }

    fun profilesBack() {
        val current = _state.value
        val ui = current.profilesUi
        when {
            ui.reassign != null -> _state.update { it.copy(profilesUi = it.profilesUi.copy(reassign = null)) }
            ui.typeDialogVisible -> _state.update { it.copy(profilesUi = it.profilesUi.copy(typeDialogVisible = false, typeInput = "", typeError = null)) }
            ui.pickerKey != null -> _state.update { it.copy(profilesUi = it.profilesUi.copy(pickerKey = null, pickerTitle = "", pickerChoices = emptyList())) }
            ui.infoVisible -> _state.update { it.copy(profilesUi = it.profilesUi.copy(infoVisible = false)) }
            ui.deleteId != null -> _state.update { it.copy(profilesUi = it.profilesUi.copy(deleteId = null, deleteNote = null)) }
            else -> closeProfiles()
        }
    }

    fun openProfilesInfo() {
        _state.update { it.copy(profilesUi = it.profilesUi.copy(infoVisible = true)) }
    }

    fun dismissProfilesInfo() {
        _state.update { it.copy(profilesUi = it.profilesUi.copy(infoVisible = false)) }
    }

    fun refreshProfilesWifi() {
        val checks = wifiChecks()
        val status = if (checks.let { it.first && it.second && it.third }) wifiStatus() else WifiStatus()
        val setup = currentSetup
        val add = if (setup?.perWifi == true) {
            SwitchRules.addCurrentWifiRow(status, checks.let { it.first && it.second && it.third })
        } else null
        _state.update { it.copy(profilesUi = it.profilesUi.copy(checks = checks, status = status, addCurrent = add)) }
    }

    fun openNetworkProfiles() {
        openProfiles()
    }

    fun closeNetworkProfiles() {
        closeProfiles()
    }

    fun rebuildNetworkProfiles() {
        val setup = currentSetup ?: return
        val rows = SwitchRules.rows(setup).map { row ->
            val key = when (row.kind) {
                app.taildots.vpn.SwitchRuleKind.NamedWifi -> "wifi:${row.key}"
                else -> row.key
            }
            val kind = when (row.kind) {
                app.taildots.vpn.SwitchRuleKind.NamedWifi -> "wifi:${row.key}"
                app.taildots.vpn.SwitchRuleKind.Wifi -> "wifi"
                app.taildots.vpn.SwitchRuleKind.Mobile -> "mobile"
            }
            NetworkRuleRow(
                key = key,
                label = row.title,
                subtitle = row.sub,
                profileId = when (row.kind) {
                    app.taildots.vpn.SwitchRuleKind.NamedWifi -> setup.onWifi[row.key]
                    app.taildots.vpn.SwitchRuleKind.Wifi -> setup.onNet["wifi"]
                    app.taildots.vpn.SwitchRuleKind.Mobile -> setup.onNet["mobile"]
                },
                profileLabel = row.profile ?: "Don't switch",
                kind = kind,
                named = row.kind == app.taildots.vpn.SwitchRuleKind.NamedWifi,
                ready = when (row.kind) {
                    app.taildots.vpn.SwitchRuleKind.NamedWifi -> setup.onWifi[row.key]?.let { id -> setup.profiles.firstOrNull { it.id == id }?.let { NetworkProfiles.isReady(it) } } ?: true
                    app.taildots.vpn.SwitchRuleKind.Wifi -> setup.onNet["wifi"]?.let { id -> setup.profiles.firstOrNull { it.id == id }?.let { NetworkProfiles.isReady(it) } } ?: true
                    app.taildots.vpn.SwitchRuleKind.Mobile -> setup.onNet["mobile"]?.let { id -> setup.profiles.firstOrNull { it.id == id }?.let { NetworkProfiles.isReady(it) } } ?: true
                },
            )
        }
        val checks = wifiChecks()
        val canRead = checks.let { it.first && it.second && it.third }
        val status = if (canRead) wifiStatus() else WifiStatus()
        _state.update {
            it.copy(
                profilesUi = it.profilesUi.copy(
                    rules = rows,
                    perWifi = setup.perWifi,
                    checks = checks,
                    status = status,
                    addCurrent = if (setup.perWifi) SwitchRules.addCurrentWifiRow(status, canRead) else null,
                ),
            )
        }
    }

    fun setPerWifi(enabled: Boolean) {
        viewModelScope.launch {
            val result = controller.setPerWifi(enabled)
            when (result) {
                is VpnRouteResult.Success -> {
                    _state.update { it.copy(profilesUi = it.profilesUi.copy(perWifi = enabled, error = null)) }
                    refreshProfilesWifi()
                    rebuildNetworkProfiles()
                }
                is VpnRouteResult.Invalid -> _state.update { it.copy(profilesUi = it.profilesUi.copy(error = result.message)) }
                is VpnRouteResult.SaveFailed -> _state.update { it.copy(localError = result.message) }
                is VpnRouteResult.Unreadable -> _state.update { it.copy(localError = result.message) }
                else -> Unit
            }
        }
    }

    fun openNetworkPicker(key: String) {
        val setup = currentSetup ?: return
        val named = key.startsWith("wifi:")
        val kind = if (named) "wifi" else key
        val name = if (named) key.removePrefix("wifi:") else null
        val currentId = if (named) setup.onWifi[name] else setup.onNet[kind]
        val title = when {
            named -> SwitchRules.wifiPickerTitle(name.orEmpty())
            else -> SwitchRules.onNetPickerTitle(kind, setup.perWifi)
        }
        val choices = listOf("Don't switch" to null) + SwitchRules.pickerProfiles(setup).map { profileName ->
            profileName to setup.profiles.firstOrNull { it.name == profileName }?.id
        }
        _state.update {
            it.copy(
                profilesUi = it.profilesUi.copy(
                    pickerKey = key,
                    pickerTitle = title,
                    pickerChoices = choices,
                    pickerCurrent = currentId,
                    error = null,
                ),
            )
        }
    }

    fun dismissNetworkPicker() {
        _state.update { it.copy(profilesUi = it.profilesUi.copy(pickerKey = null, pickerTitle = "", pickerChoices = emptyList())) }
    }

    fun chooseNetworkProfile(profileId: String?) {
        val key = _state.value.networkPickerKey ?: return
        val setup = currentSetup ?: return
        if (key.startsWith("wifi:")) {
            val name = key.removePrefix("wifi:")
            if (profileId != null) {
                val prompt = NetworkProfiles.reassignPrompt(setup, name, profileId)
                if (prompt != null) {
                    _state.update {
                        it.copy(
                            profilesUi = it.profilesUi.copy(
                                pickerKey = null,
                                pickerTitle = "",
                                pickerChoices = emptyList(),
                                reassign = WifiReassignUi(name, profileId, prompt.title, prompt.body, prompt.confirm),
                            ),
                        )
                    }
                    return
                }
            }
            saveWifiRule(name, profileId)
        } else {
            val kind = if (key == "wifi") "wifi" else "mobile"
            _state.update { it.copy(profilesUi = it.profilesUi.copy(pickerKey = null, pickerTitle = "", pickerChoices = emptyList())) }
            viewModelScope.launch {
                val result = controller.setNetworkRule(kind, profileId)
                when (result) {
                    is VpnRouteResult.Success -> {
                        _state.update { it.copy(profilesUi = it.profilesUi.copy(error = null)) }
                        rebuildNetworkProfiles()
                    }
                    is VpnRouteResult.Invalid -> _state.update { it.copy(profilesUi = it.profilesUi.copy(error = result.message)) }
                    is VpnRouteResult.SaveFailed -> _state.update { it.copy(localError = result.message) }
                    is VpnRouteResult.Unreadable -> _state.update { it.copy(localError = result.message) }
                    else -> Unit
                }
            }
        }
    }

    fun confirmWifiReassign() {
        val prompt = _state.value.wifiReassign ?: return
        _state.update { it.copy(profilesUi = it.profilesUi.copy(reassign = null)) }
        saveWifiRule(prompt.name, prompt.profileId)
    }

    fun dismissWifiReassign() {
        _state.update { it.copy(profilesUi = it.profilesUi.copy(reassign = null)) }
    }

    private fun saveWifiRule(name: String, profileId: String?) {
        viewModelScope.launch {
            val result = controller.setWifiRule(name, profileId)
            when (result) {
                is VpnRouteResult.Success -> {
                    _state.update { it.copy(profilesUi = it.profilesUi.copy(error = null, pickerKey = null, pickerTitle = "", pickerChoices = emptyList())) }
                    rebuildNetworkProfiles()
                }
                is VpnRouteResult.Invalid -> {
                    val setup = currentSetup
                    val message = if (setup != null) NetworkProfiles.saveError(setup, name).takeIf { it != NetworkProfiles.WIFI_NAME_INVALID } ?: result.message else result.message
                    _state.update { it.copy(profilesUi = it.profilesUi.copy(error = message)) }
                }
                is VpnRouteResult.SaveFailed -> _state.update { it.copy(localError = result.message) }
                is VpnRouteResult.Unreadable -> _state.update { it.copy(localError = result.message) }
                else -> Unit
            }
        }
    }

    fun openTypeWifiName() {
        _state.update { it.copy(profilesUi = it.profilesUi.copy(typeDialogVisible = true, typeInput = "", typeError = null, error = null)) }
    }

    fun dismissTypeWifiName() {
        _state.update { it.copy(profilesUi = it.profilesUi.copy(typeDialogVisible = false, typeInput = "", typeError = null)) }
    }

    fun onWifiTypeInputChange(value: String) {
        _state.update { it.copy(profilesUi = it.profilesUi.copy(typeInput = value, typeError = null)) }
    }

    fun submitTypedWifiName() {
        val raw = _state.value.wifiTypeInput
        val checked = NetworkProfiles.typedWifiName(raw)
        if (checked.name == null) {
            _state.update { it.copy(profilesUi = it.profilesUi.copy(typeError = checked.error ?: NetworkProfiles.WIFI_NAME_BLANK)) }
            return
        }
        val setup = currentSetup ?: return
        if (checked.name !in setup.onWifi && setup.onWifi.size >= app.taildots.vpn.MAX_WIFI_RULES) {
            _state.update { it.copy(profilesUi = it.profilesUi.copy(typeError = NetworkProfiles.WIFI_RULES_FULL)) }
            return
        }
        val name = checked.name
        _state.update {
            it.copy(
                profilesUi = it.profilesUi.copy(
                    typeDialogVisible = false,
                    typeInput = "",
                    typeError = null,
                    pickerKey = "wifi:$name",
                    pickerTitle = SwitchRules.wifiPickerTitle(name),
                    pickerChoices = listOf("Don't switch" to null) + SwitchRules.pickerProfiles(setup).map { profileName ->
                        profileName to setup.profiles.firstOrNull { it.name == profileName }?.id
                    },
                    pickerCurrent = setup.onWifi[name],
                ),
            )
        }
    }

    fun addCurrentWifi() {
        val add = _state.value.addCurrentWifi ?: return
        val name = add.addName ?: return
        val setup = currentSetup ?: return
        if (name !in setup.onWifi && setup.onWifi.size >= app.taildots.vpn.MAX_WIFI_RULES) {
            _state.update { it.copy(profilesUi = it.profilesUi.copy(error = NetworkProfiles.WIFI_RULES_FULL)) }
            return
        }
        _state.update {
            it.copy(
                profilesUi = it.profilesUi.copy(
                    pickerKey = "wifi:$name",
                    pickerTitle = SwitchRules.wifiPickerTitle(name),
                    pickerChoices = listOf("Don't switch" to null) + SwitchRules.pickerProfiles(setup).map { profileName ->
                        profileName to setup.profiles.firstOrNull { it.name == profileName }?.id
                    },
                    pickerCurrent = setup.onWifi[name],
                    error = null,
                ),
            )
        }
    }

    fun removeWifiRule(name: String) {
        saveWifiRule(name, null)
    }

    fun setWifiRule(name: String, profileId: String?) {
        saveWifiRule(name, profileId)
    }

    fun setNetworkRule(kind: String, profileId: String?) {
        viewModelScope.launch {
            val result = controller.setNetworkRule(kind, profileId)
            when (result) {
                is VpnRouteResult.Success -> {
                    _state.update { it.copy(profilesUi = it.profilesUi.copy(error = null)) }
                    rebuildNetworkProfiles()
                }
                is VpnRouteResult.Invalid -> _state.update { it.copy(profilesUi = it.profilesUi.copy(error = result.message)) }
                is VpnRouteResult.SaveFailed -> _state.update { it.copy(localError = result.message) }
                is VpnRouteResult.Unreadable -> _state.update { it.copy(localError = result.message) }
                else -> Unit
            }
        }
    }

    fun autoSwitchProfile(profileId: String) {
        viewModelScope.launch {
            when (val result = controller.autoSwitchProfile(profileId)) {
                is VpnProfileResult.Success -> _state.update { it.copy(profilesUi = it.profilesUi.copy(error = null)) }
                is VpnProfileResult.Invalid -> _state.update { it.copy(profilesUi = it.profilesUi.copy(error = result.message)) }
                is VpnProfileResult.SaveFailed -> _state.update { it.copy(localError = result.message) }
                is VpnProfileResult.Unreadable -> _state.update { it.copy(localError = result.message) }
            }
        }
    }

    fun dismissNotSwitched() {
        AutoSwitch.clearNotSwitched()
        _state.update { it.copy(profilesUi = it.profilesUi.copy(notSwitched = null)) }
    }

    fun requestDeleteProfile(profileId: String) {
        val setup = currentSetup ?: return
        val profile = setup.profiles.firstOrNull { it.id == profileId } ?: return
        val refs = buildList {
            if (setup.onNet.values.any { it == profileId }) add("network rules")
            if (setup.onWifi.values.any { it == profileId }) add("Wi-Fi rules")
        }
        val note = if (refs.isEmpty()) null else "Rules pointing to ${profile.name} will be removed."
        _state.update { it.copy(profilesUi = it.profilesUi.copy(deleteId = profileId, deleteNote = note), profileNotice = null) }
    }

    fun dismissDeleteProfile() {
        _state.update { it.copy(profilesUi = it.profilesUi.copy(deleteId = null, deleteNote = null)) }
    }

    fun confirmDeleteProfile() {
        val id = _state.value.profileDeleteId ?: return
        _state.update { it.copy(profilesUi = it.profilesUi.copy(deleteId = null, deleteNote = null)) }
        deleteProfile(id)
    }

    fun openRouteHealth(routeId: String) {
        val store = healthCheck(routeId)
        val (word, last) = store?.display(routeId) ?: ("Not checked" to 0L)
        val state = _state.value
        val row = state.routes.firstOrNull { it.id == routeId }
        val active = currentSetup?.activeProfile?.let { p -> currentSetup?.activeRouteIds(p)?.contains(routeId) == true } == true
        val reason = app.taildots.vpn.HealthProbe.canCheck(state.phase, false, active)
        _state.update {
            it.copy(
                healthDialogRouteId = routeId,
                healthDialogText = word,
                healthDialogLastMs = last,
                healthDialogBusy = false,
                healthDialogError = reason,
                healthDialogCanCheck = reason == null,
            )
        }
    }

    fun dismissRouteHealth() {
        _state.update { it.copy(healthDialogRouteId = null, healthDialogError = null, healthDialogBusy = false) }
    }

    fun checkRouteHealthNow() {
        val id = _state.value.healthDialogRouteId ?: return
        _state.update { it.copy(healthDialogBusy = true, healthDialogError = null) }
        checkNow(id) { error ->
            mainThread {
                val store = healthCheck(id)
                val (word, last) = store?.display(id) ?: ("Not checked" to 0L)
                _state.update {
                    it.copy(
                        healthDialogBusy = false,
                        healthDialogError = error,
                        healthDialogText = word,
                        healthDialogLastMs = last,
                    )
                }
            }
        }
    }

    private fun mainThread(block: () -> Unit) {
        viewModelScope.launch(ioDispatcher) { withContext(kotlinx.coroutines.Dispatchers.Main.immediate) { block() } }
    }

    fun openResetConfirm() {
        _state.update { it.copy(resetConfirmVisible = true) }
    }

    fun dismissResetConfirm() {
        _state.update { it.copy(resetConfirmVisible = false) }
    }

    fun confirmReset() {
        _state.update { it.copy(resetConfirmVisible = false) }
        viewModelScope.launch {
            when (val result = controller.resetSettings()) {
                is VpnStoreResult.Success -> _state.update { it.copy(localError = null, profileNotice = null) }
                is VpnStoreResult.SaveFailed -> _state.update { it.copy(localError = result.message) }
                is VpnStoreResult.Unreadable -> _state.update { it.copy(localError = result.message) }
            }
        }
    }

    fun openNewProfile() {
        _state.update {
            it.copy(
                createDialogVisible = true,
                createName = "",
                createError = null,
                profileNotice = null,
            )
        }
    }

    fun dismissNewProfile() {
        _state.update { it.copy(createDialogVisible = false, createError = null) }
    }

    fun onNewProfileNameChange(value: String) {
        _state.update { it.copy(createName = value, createError = null) }
    }

    fun confirmNewProfile() {
        val name = _state.value.createName
        viewModelScope.launch {
            when (val result = controller.newProfile(name)) {
                is VpnProfileResult.Success -> _state.update {
                    it.copy(createDialogVisible = false, createName = "", createError = null)
                }
                is VpnProfileResult.Invalid -> _state.update { it.copy(createError = result.message) }
                is VpnProfileResult.SaveFailed -> _state.update {
                    it.copy(createDialogVisible = false, localError = result.message)
                }
                is VpnProfileResult.Unreadable -> _state.update {
                    it.copy(createDialogVisible = false, localError = result.message)
                }
            }
        }
    }

    fun openRename(profileId: String) {
        val profile = _state.value.profiles.firstOrNull { it.id == profileId } ?: return
        _state.update {
            it.copy(
                renameDialogId = profileId,
                renameName = profile.name,
                renameError = null,
                profileNotice = null,
            )
        }
    }

    fun dismissRename() {
        _state.update { it.copy(renameDialogId = null, renameError = null) }
    }

    fun onRenameNameChange(value: String) {
        _state.update { it.copy(renameName = value, renameError = null) }
    }

    fun confirmRename() {
        val id = _state.value.renameDialogId ?: return
        val name = _state.value.renameName
        viewModelScope.launch {
            when (val result = controller.renameProfile(id, name)) {
                is VpnProfileResult.Success -> _state.update {
                    it.copy(renameDialogId = null, renameName = "", renameError = null)
                }
                is VpnProfileResult.Invalid -> _state.update { it.copy(renameError = result.message) }
                is VpnProfileResult.SaveFailed -> _state.update {
                    it.copy(renameDialogId = null, localError = result.message)
                }
                is VpnProfileResult.Unreadable -> _state.update {
                    it.copy(renameDialogId = null, localError = result.message)
                }
            }
        }
    }

    fun selectProfile(profileId: String) {
        _state.update { it.copy(profileNotice = null) }
        viewModelScope.launch {
            when (val result = controller.selectProfile(profileId)) {
                is VpnProfileResult.Success -> _state.update { it.copy(profileNotice = null) }
                is VpnProfileResult.Invalid -> _state.update { it.copy(profileNotice = result.message) }
                is VpnProfileResult.SaveFailed -> _state.update { it.copy(localError = result.message) }
                is VpnProfileResult.Unreadable -> _state.update { it.copy(localError = result.message) }
            }
        }
    }

    fun deleteProfile(profileId: String) {
        _state.update { it.copy(profileNotice = null) }
        viewModelScope.launch {
            when (val result = controller.deleteProfile(profileId)) {
                is VpnProfileResult.Success -> _state.update { it.copy(profileNotice = null) }
                is VpnProfileResult.Invalid -> _state.update { it.copy(profileNotice = result.message) }
                is VpnProfileResult.SaveFailed -> _state.update { it.copy(localError = result.message) }
                is VpnProfileResult.Unreadable -> _state.update { it.copy(localError = result.message) }
            }
        }
    }

    fun refreshTailscale() {
        val provider = coreProvider
        if (provider == null) {
            updateTailscaleStatus(null, unavailable = true)
            return
        }
        viewModelScope.launch {
            val pair = runCatching {
                withContext(ioDispatcher) {
                    val bridge = provider.current() ?: return@withContext null
                    val status = CoreJson.parseTailnetStatus(bridge.tailscaleStatusJSON())
                    val dns = runCatching { bridge.tailscaleDnsConfigJSON() }.getOrNull()
                    status to dns
                }
            }.getOrNull()
            val status = pair?.first
            updateTailscaleStatus(status, unavailable = status == null)
            if (status != null) {
                val lost = status.state == "needs_login" || status.state == "needs_machine_auth"
                runCatching {
                    controller.refreshTailnetDns(pair?.second, status.state, live = status.isRunning || lost, lost = lost)
                }
            }
        }
    }

    fun openDefaultPicker() {
        _state.update {
            it.copy(
                defaultPickerVisible = true,
                defaultPickerError = null,
                routeNotice = null,
            )
        }
    }

    fun dismissDefaultPicker() {
        _state.update { it.copy(defaultPickerVisible = false, defaultPickerError = null) }
    }

    fun chooseDefaultRoute(routeId: String) {
        _state.update { it.copy(defaultPickerError = null) }
        viewModelScope.launch {
            when (val result = controller.setDefaultRoute(routeId)) {
                is VpnRouteResult.Success -> _state.update {
                    it.copy(defaultPickerVisible = false, defaultPickerError = null, routeNotice = null)
                }
                is VpnRouteResult.Invalid -> _state.update { it.copy(defaultPickerError = result.message) }
                is VpnRouteResult.NeedsConfirmation -> _state.update { it.copy(defaultPickerError = result.message) }
                is VpnRouteResult.SaveFailed -> _state.update { it.copy(localError = result.message) }
                is VpnRouteResult.Unreadable -> _state.update { it.copy(localError = result.message) }
            }
        }
    }

    fun openRouteEditor(routeId: String) {
        val setup = currentSetup ?: return
        val route = setup.route(routeId) ?: return
        _state.update { _state ->
            val base = _state.copy(
                editRouteId = routeId,
                routeNotice = null,
                weakDialogVisible = false,
                weakMessage = null,
                weakKind = null,
            )
            when (route.kind) {
                ROUTE_KIND_TAILNET -> base.copy(
                    tailnetDialogVisible = true,
                    tailnetName = route.name,
                    tailnetError = null,
                )
                ROUTE_KIND_TAILSCALE_EXIT -> base.copy(
                    exitRouteDialogVisible = true,
                    exitRouteName = route.name,
                    exitRouteNameError = null,
                    exitRouteNodeId = route.exitNodeId,
                    exitRouteNodeName = route.exitNodeName,
                    exitRouteNodeAddress = null,
                )
                ROUTE_KIND_WIREGUARD -> base.copy(
                    wgDialogVisible = true,
                    wgName = route.name,
                    wgNameError = null,
                    wgConfig = route.wg?.let { WgConf.text(it) }.orEmpty(),
                    wgConfigError = null,
                    wgError = null,
                    wgReading = false,
                )
                ROUTE_KIND_OPENVPN -> {
                    val ovpn = route.ovpn
                    base.copy(
                        ovpnDialogVisible = true,
                        ovpnName = route.name,
                        ovpnNameError = null,
                        ovpnConfig = ovpn?.config.orEmpty(),
                        ovpnConfigError = null,
                        ovpnUsername = ovpn?.username.orEmpty(),
                        ovpnPassword = ovpn?.password.orEmpty(),
                        ovpnError = null,
                        ovpnReading = false,
                    )
                }
                ROUTE_KIND_SHADOWSOCKS -> {
                    val ss = route.ss
                    base.copy(
                        ssDialogVisible = true,
                        ssModeLink = false,
                        ssName = route.name,
                        ssNameError = null,
                        ssLink = "",
                        ssLinkError = null,
                        ssServer = ss?.server.orEmpty(),
                        ssPort = ss?.port?.toString().orEmpty(),
                        ssMethod = ss?.method?.takeIf { it.isNotBlank() } ?: "aes-256-gcm",
                        ssPassword = ss?.password.orEmpty(),
                        ssPlugin = ss?.plugin.orEmpty(),
                        ssPluginOpts = ss?.pluginOpts.orEmpty(),
                        ssError = null,
                    )
                }
                ROUTE_KIND_PROVIDER -> {
                    openEditProviderRoute(routeId)
                    return@update base
                }
                ROUTE_KIND_CONFIG -> {
                    openConfigEditor(routeId)
                    return@update base
                }
                ROUTE_KIND_SOCKS5 -> {
                    val socks = route.socks5
                    val pkg = socks?.packageName.orEmpty()
                    val known = installedApps?.firstOrNull { it.packageName == pkg }
                    base.copy(
                        socksDialogVisible = true,
                        socksName = route.name,
                        socksNameError = null,
                        socksPort = socks?.port?.toString().orEmpty(),
                        socksUsername = socks?.username.orEmpty(),
                        socksPassword = socks?.password.orEmpty(),
                        socksAllowUdp = socks?.allowUdp == true,
                        socksError = null,
                        socksSelectedPackage = pkg.takeIf { it.isNotBlank() },
                        socksSelectedLabel = known?.label ?: pkg.takeIf { it.isNotBlank() },
                        socksSelectedIcon = known?.icon,
                    )
                }
                else -> base
            }
        }
    }

    fun openAddRoute() {
        _state.update {
            it.copy(
                routeChooserVisible = true,
                routeNotice = null,
                exitPickerError = null,
                editRouteId = null,
            )
        }
    }

    fun dismissRouteChooser() {
        _state.update { it.copy(routeChooserVisible = false) }
    }

    fun chooseTailnetRoute() {
        if (!_state.value.tailscaleSignedIn) {
            _state.update {
                it.copy(
                    routeChooserVisible = false,
                    routeNotice = "Tailscale is signed out. Sign in from Settings to add Tailscale routes.",
                )
            }
            return
        }
        _state.update {
            it.copy(
                routeChooserVisible = false,
                tailnetDialogVisible = true,
                tailnetName = "Tailnet",
                tailnetError = null,
            )
        }
    }

    fun dismissTailnetDialog() {
        _state.update { it.copy(tailnetDialogVisible = false, tailnetError = null) }
    }

    fun onTailnetNameChange(value: String) {
        _state.update { it.copy(tailnetName = value, tailnetError = null) }
    }

    fun confirmTailnetRoute() {
        val current = _state.value
        val name = current.tailnetName
        val editId = current.editRouteId
        viewModelScope.launch {
            val result = if (editId != null) controller.updateTailnetRoute(editId, name) else controller.addTailnetRoute(name)
            when (result) {
                is VpnRouteResult.Success -> _state.update {
                    it.copy(
                        tailnetDialogVisible = false,
                        tailnetName = "Tailnet",
                        tailnetError = null,
                        routeNotice = null,
                        editRouteId = null,
                    )
                }
                is VpnRouteResult.Invalid -> _state.update { it.copy(tailnetError = result.message) }
                is VpnRouteResult.NeedsConfirmation -> _state.update { it.copy(tailnetError = result.message) }
                is VpnRouteResult.SaveFailed -> _state.update {
                    it.copy(tailnetDialogVisible = false, localError = result.message)
                }
                is VpnRouteResult.Unreadable -> _state.update {
                    it.copy(tailnetDialogVisible = false, localError = result.message)
                }
            }
        }
    }

    fun chooseExitRoute() {
        if (!_state.value.tailscaleSignedIn) {
            _state.update {
                it.copy(
                    routeChooserVisible = false,
                    routeNotice = "Tailscale is signed out. Sign in from Settings to add Tailscale routes.",
                )
            }
            return
        }
        _state.update {
            it.copy(
                routeChooserVisible = false,
                exitPickerVisible = true,
                exitPickerError = null,
                exitPickerLoading = true,
                editRouteId = null,
            )
        }
        refreshExitNodes()
    }

    fun dismissExitPicker() {
        _state.update { it.copy(exitPickerVisible = false, exitPickerLoading = false, exitPickerError = null) }
    }

    fun refreshExitNodes() {
        _state.update { it.copy(exitPickerLoading = true, exitPickerError = null) }
        val provider = coreProvider
        if (provider == null) {
            _state.update {
                it.copy(
                    exitPickerLoading = false,
                    exitPickerNodes = emptyList(),
                    exitPickerError = "Couldn't load exit nodes. Try again.",
                )
            }
            return
        }
        viewModelScope.launch {
            val status = runCatching {
                withContext(ioDispatcher) {
                    val bridge = provider.current() ?: return@withContext null
                    CoreJson.parseTailnetStatus(bridge.tailscaleStatusJSON())
                }
            }.getOrNull()
            if (status == null) {
                updateTailscaleStatus(null, unavailable = true)
                _state.update {
                    it.copy(
                        exitPickerLoading = false,
                        exitPickerNodes = emptyList(),
                        exitPickerError = "Couldn't load exit nodes. Try again.",
                    )
                }
                return@launch
            }
            applyTailscaleToState(status, unavailable = false)
            if (!status.isRunning) {
                val message = if (status.signedIn) {
                    "Tailnet status is not supported."
                } else {
                    "Tailscale is signed out. Sign in from Settings."
                }
                _state.update {
                    it.copy(
                        exitPickerLoading = false,
                        exitPickerNodes = emptyList(),
                        exitPickerError = message,
                    )
                }
                return@launch
            }
            val locked = currentSetup?.routes
                ?.firstOrNull { it.kind == ROUTE_KIND_TAILSCALE_EXIT && !it.exitNodeId.isNullOrBlank() }
                ?.exitNodeId
            val nodes = status.peers
                .filter { it.online && it.exitNodeOption && it.nodeId.isNotBlank() }
                .map { peer ->
                    VpnExitNodeRow(
                        nodeId = peer.nodeId,
                        name = peer.name.ifBlank { "Exit node" },
                        address = peer.ips.firstOrNull().orEmpty(),
                        currentExit = peer.exitNode || status.currentExitNodeId == peer.nodeId,
                        selected = locked == peer.nodeId,
                    )
                }
                .sortedWith(compareBy({ it.name.lowercase(Locale.US) }, { it.nodeId }))
            _state.update {
                it.copy(
                    exitPickerLoading = false,
                    exitPickerError = null,
                    exitPickerNodes = nodes,
                    exitPickerLockedNodeId = locked,
                )
            }
        }
    }

    fun selectExitNode(nodeId: String) {
        val current = _state.value
        val locked = current.exitPickerLockedNodeId
        if (locked != null && locked != nodeId) {
            _state.update {
                it.copy(
                    routeNotice = "Only one Tailscale exit node can be configured. Add another route for the existing exit node or remove its routes first.",
                )
            }
            return
        }
        val node = current.exitPickerNodes.firstOrNull { it.nodeId == nodeId } ?: return
        _state.update {
            it.copy(
                exitPickerVisible = false,
                exitPickerLoading = false,
                exitRouteDialogVisible = true,
                exitRouteName = VpnRoutes.defaultExitName(node.name),
                exitRouteNameError = null,
                exitRouteNodeId = node.nodeId,
                exitRouteNodeName = node.name,
                exitRouteNodeAddress = node.address,
            )
        }
    }

    fun dismissExitRouteDialog() {
        _state.update { it.copy(exitRouteDialogVisible = false, exitRouteNameError = null) }
    }

    fun onExitRouteNameChange(value: String) {
        _state.update { it.copy(exitRouteName = value, exitRouteNameError = null) }
    }

    fun confirmExitRoute() {
        val current = _state.value
        val editId = current.editRouteId
        val nodeId = current.exitRouteNodeId ?: return
        val nodeName = current.exitRouteNodeName.orEmpty()
        viewModelScope.launch {
            val result = if (editId != null) {
                controller.updateExitRoute(editId, current.exitRouteName)
            } else {
                controller.addExitRoute(current.exitRouteName, nodeId, nodeName)
            }
            when (result) {
                is VpnRouteResult.Success -> _state.update {
                    it.copy(
                        exitRouteDialogVisible = false,
                        exitRouteName = "",
                        exitRouteNameError = null,
                        exitRouteNodeId = null,
                        exitRouteNodeName = null,
                        exitRouteNodeAddress = null,
                        routeNotice = null,
                        editRouteId = null,
                    )
                }
                is VpnRouteResult.Invalid -> _state.update { it.copy(exitRouteNameError = result.message) }
                is VpnRouteResult.NeedsConfirmation -> _state.update { it.copy(exitRouteNameError = result.message) }
                is VpnRouteResult.SaveFailed -> _state.update {
                    it.copy(exitRouteDialogVisible = false, localError = result.message)
                }
                is VpnRouteResult.Unreadable -> _state.update {
                    it.copy(exitRouteDialogVisible = false, localError = result.message)
                }
            }
        }
    }

    fun chooseWireGuard() {
        _state.update {
            it.copy(
                routeChooserVisible = false,
                wgDialogVisible = true,
                wgName = "",
                wgNameError = null,
                wgConfig = "",
                wgConfigError = null,
                wgError = null,
                wgReading = false,
                editRouteId = null,
            )
        }
    }

    fun dismissWireGuard() {
        _state.update {
            it.copy(
                wgDialogVisible = false,
                wgNameError = null,
                wgConfig = "",
                wgConfigError = null,
                wgError = null,
                wgReading = false,
                editRouteId = null,
            )
        }
    }

    fun onWgNameChange(value: String) {
        _state.update { it.copy(wgName = value, wgNameError = null, wgError = null) }
    }

    fun onWgConfigChange(value: String) {
        _state.update { it.copy(wgConfig = value, wgConfigError = null, wgError = null) }
    }

    fun onWgFilePicked(fileName: String?, text: String?) {
        if (text == null) {
            _state.update { it.copy(wgReading = false, wgError = "Couldn't read the selected file. Try again.") }
            return
        }
        val stem = fileName.orEmpty().substringBeforeLast('.').trim()
        _state.update {
            it.copy(
                wgReading = false,
                wgConfig = text,
                wgConfigError = null,
                wgError = null,
                wgName = if (stem.isNotBlank()) VpnRoutes.truncateName(stem) else it.wgName,
            )
        }
    }

    fun onWgFileError(message: String) {
        _state.update { it.copy(wgReading = false, wgError = message) }
    }

    fun confirmWireGuard() {
        val current = _state.value
        val editId = current.editRouteId
        viewModelScope.launch {
            val error = if (editId == null) {
                controller.validateWireGuard(current.wgName, current.wgConfig)
            } else {
                null
            }
            if (error != null) {
                _state.update { it.copy(wgError = error) }
                return@launch
            }
            val result = if (editId != null) {
                controller.updateWireGuardRoute(editId, current.wgName, current.wgConfig)
            } else {
                controller.addWireGuardRoute(current.wgName, current.wgConfig)
            }
            when (result) {
                is VpnRouteResult.Success -> _state.update {
                    it.copy(
                        wgDialogVisible = false,
                        wgName = "",
                        wgConfig = "",
                        wgNameError = null,
                        wgConfigError = null,
                        wgError = null,
                        routeNotice = null,
                        editRouteId = null,
                    )
                }
                is VpnRouteResult.Invalid -> _state.update { it.copy(wgError = result.message) }
                is VpnRouteResult.NeedsConfirmation -> _state.update { it.copy(wgError = result.message) }
                is VpnRouteResult.SaveFailed -> _state.update {
                    it.copy(wgDialogVisible = false, localError = result.message)
                }
                is VpnRouteResult.Unreadable -> _state.update {
                    it.copy(wgDialogVisible = false, localError = result.message)
                }
            }
        }
    }

    fun chooseOpenVpn() {
        _state.update {
            it.copy(
                routeChooserVisible = false,
                ovpnDialogVisible = true,
                ovpnName = "",
                ovpnNameError = null,
                ovpnConfig = "",
                ovpnConfigError = null,
                ovpnUsername = "",
                ovpnPassword = "",
                ovpnError = null,
                ovpnReading = false,
                editRouteId = null,
            )
        }
    }

    fun dismissOpenVpn() {
        _state.update {
            it.copy(
                ovpnDialogVisible = false,
                ovpnNameError = null,
                ovpnConfig = "",
                ovpnConfigError = null,
                ovpnUsername = "",
                ovpnPassword = "",
                ovpnError = null,
                ovpnReading = false,
                weakDialogVisible = false,
                weakMessage = null,
                weakKind = null,
                editRouteId = null,
            )
        }
    }

    fun onOvpnNameChange(value: String) {
        _state.update { it.copy(ovpnName = value, ovpnNameError = null, ovpnError = null) }
    }

    fun onOvpnConfigChange(value: String) {
        _state.update { it.copy(ovpnConfig = value, ovpnConfigError = null, ovpnError = null) }
    }

    fun onOvpnUsernameChange(value: String) {
        _state.update { it.copy(ovpnUsername = value, ovpnError = null) }
    }

    fun onOvpnPasswordChange(value: String) {
        _state.update { it.copy(ovpnPassword = value, ovpnError = null) }
    }

    fun onOvpnFilePicked(fileName: String?, text: String?) {
        if (text == null) {
            _state.update { it.copy(ovpnReading = false, ovpnError = "Couldn't read the selected file. Try again.") }
            return
        }
        val stem = fileName.orEmpty().substringBeforeLast('.').trim()
        _state.update {
            it.copy(
                ovpnReading = false,
                ovpnConfig = text,
                ovpnConfigError = null,
                ovpnError = null,
                ovpnName = if (stem.isNotBlank()) VpnRoutes.truncateName(stem) else it.ovpnName,
            )
        }
    }

    fun onFilePickStarted(kind: String) {
        _state.update {
            when (kind) {
                ROUTE_KIND_WIREGUARD -> it.copy(wgReading = true, wgError = null)
                ROUTE_KIND_OPENVPN -> it.copy(ovpnReading = true, ovpnError = null)
                else -> it
            }
        }
    }

    fun onOvpnFileError(message: String) {
        _state.update { it.copy(ovpnReading = false, ovpnError = message) }
    }

    fun confirmOpenVpn(importAnyway: Boolean = false) {
        val current = _state.value
        val editId = current.editRouteId
        viewModelScope.launch {
            val error = if (editId != null) {
                controller.validateOpenVpnEdit(
                    editId,
                    current.ovpnName,
                    current.ovpnConfig,
                    current.ovpnUsername,
                    current.ovpnPassword,
                )
            } else {
                controller.validateOpenVpn(
                    current.ovpnName,
                    current.ovpnConfig,
                    current.ovpnUsername,
                    current.ovpnPassword,
                )
            }
            if (error != null) {
                _state.update { it.copy(ovpnError = error) }
                return@launch
            }
            val result = if (editId != null) {
                controller.updateOpenVpnRoute(
                    editId,
                    current.ovpnName,
                    current.ovpnConfig,
                    current.ovpnUsername,
                    current.ovpnPassword,
                    importAnyway,
                )
            } else {
                controller.addOpenVpnRoute(
                    current.ovpnName,
                    current.ovpnConfig,
                    current.ovpnUsername,
                    current.ovpnPassword,
                    importAnyway,
                )
            }
            when (result) {
                is VpnRouteResult.Success -> _state.update {
                    it.copy(
                        ovpnDialogVisible = false,
                        ovpnName = "",
                        ovpnConfig = "",
                        ovpnUsername = "",
                        ovpnPassword = "",
                        ovpnNameError = null,
                        ovpnConfigError = null,
                        ovpnError = null,
                        weakDialogVisible = false,
                        weakMessage = null,
                        weakKind = null,
                        routeNotice = null,
                        editRouteId = null,
                    )
                }
                is VpnRouteResult.NeedsConfirmation -> _state.update {
                    it.copy(
                        weakDialogVisible = true,
                        weakMessage = result.message,
                        weakKind = ROUTE_KIND_OPENVPN,
                    )
                }
                is VpnRouteResult.Invalid -> _state.update { it.copy(ovpnError = result.message) }
                is VpnRouteResult.SaveFailed -> _state.update {
                    it.copy(ovpnDialogVisible = false, localError = result.message)
                }
                is VpnRouteResult.Unreadable -> _state.update {
                    it.copy(ovpnDialogVisible = false, localError = result.message)
                }
            }
        }
    }

    fun chooseShadowsocks() {
        _state.update {
            it.copy(
                routeChooserVisible = false,
                ssDialogVisible = true,
                ssModeLink = true,
                ssName = "",
                ssNameError = null,
                ssLink = "",
                ssLinkError = null,
                ssServer = "",
                ssPort = "",
                ssMethod = "aes-256-gcm",
                ssPassword = "",
                ssPlugin = "",
                ssPluginOpts = "",
                ssError = null,
                editRouteId = null,
            )
        }
    }

    fun dismissShadowsocks() {
        _state.update {
            it.copy(
                ssDialogVisible = false,
                ssName = "",
                ssNameError = null,
                ssLink = "",
                ssLinkError = null,
                ssServer = "",
                ssPort = "",
                ssPassword = "",
                ssPlugin = "",
                ssPluginOpts = "",
                ssError = null,
                weakDialogVisible = false,
                weakMessage = null,
                weakKind = null,
                editRouteId = null,
            )
        }
    }

    fun setShadowsocksLinkMode(link: Boolean) {
        val editing = _state.value.editRouteId != null
        _state.update {
            if (link) it.copy(ssModeLink = true, ssError = null) else it.copy(ssModeLink = false, ssError = null)
        }
        if (editing && link) {
            val setup = currentSetup
            val ss = _state.value.editRouteId?.let { setup?.route(it)?.ss }
            if (ss != null) {
                _state.update { it.copy(ssLink = Manual.ssLink(ss), ssLinkError = null) }
            }
        }
    }

    fun onSsNameChange(value: String) {
        _state.update { it.copy(ssName = value, ssNameError = null, ssError = null) }
    }

    fun onSsLinkChange(value: String) {
        _state.update { it.copy(ssLink = value, ssLinkError = null, ssError = null) }
        if (_state.value.editRouteId != null || value.isBlank()) return
        viewModelScope.launch {
            val suggested = controller.shadowsocksLinkName(value)
            if (suggested != null && _state.value.ssName.isBlank()) {
                _state.update { it.copy(ssName = VpnRoutes.truncateName(suggested)) }
            }
        }
    }

    fun onSsServerChange(value: String) {
        _state.update { it.copy(ssServer = value, ssError = null) }
    }

    fun onSsPortChange(value: String) {
        _state.update { it.copy(ssPort = value, ssError = null) }
    }

    fun onSsMethodChange(value: String) {
        _state.update { it.copy(ssMethod = value, ssError = null) }
    }

    fun onSsPasswordChange(value: String) {
        _state.update { it.copy(ssPassword = value, ssError = null) }
    }

    fun onSsPluginChange(value: String) {
        _state.update { it.copy(ssPlugin = value, ssError = null) }
    }

    fun onSsPluginOptsChange(value: String) {
        _state.update { it.copy(ssPluginOpts = value, ssError = null) }
    }

    fun confirmShadowsocks(importAnyway: Boolean = false) {
        val current = _state.value
        val editId = current.editRouteId
        viewModelScope.launch {
            val manual = if (current.ssModeLink) {
                null
            } else {
                val port = current.ssPort.trim().toIntOrNull()
                SsProfile(
                    name = current.ssName,
                    server = current.ssServer.trim(),
                    port = port ?: 0,
                    method = current.ssMethod.trim(),
                    password = current.ssPassword,
                    plugin = current.ssPlugin.takeIf { it.isNotBlank() },
                    pluginOpts = current.ssPluginOpts.takeIf { it.isNotBlank() && current.ssPlugin.isNotBlank() },
                )
            }
            val error = if (editId != null) {
                if (manual != null) {
                    controller.validateShadowsocksManualEdit(editId, current.ssName, manual)
                } else {
                    controller.validateShadowsocksLinkEdit(editId, current.ssName, current.ssLink)
                }
            } else if (manual != null) {
                controller.validateShadowsocksManual(current.ssName, manual)
            } else {
                controller.validateShadowsocksLink(current.ssName, current.ssLink)
            }
            if (error != null) {
                _state.update { it.copy(ssError = error) }
                return@launch
            }
            val result = if (editId != null) {
                controller.updateShadowsocksRoute(
                    routeId = editId,
                    rawName = current.ssName,
                    link = if (manual == null) current.ssLink else "",
                    manual = manual,
                    importAnyway = importAnyway,
                )
            } else {
                controller.addShadowsocksRoute(
                    rawName = current.ssName,
                    link = if (manual == null) current.ssLink else "",
                    manual = manual,
                    importAnyway = importAnyway,
                )
            }
            when (result) {
                is VpnRouteResult.Success -> _state.update {
                    it.copy(
                        ssDialogVisible = false,
                        ssName = "",
                        ssNameError = null,
                        ssLink = "",
                        ssLinkError = null,
                        ssServer = "",
                        ssPort = "",
                        ssPassword = "",
                        ssPlugin = "",
                        ssPluginOpts = "",
                        ssError = null,
                        weakDialogVisible = false,
                        weakMessage = null,
                        weakKind = null,
                        routeNotice = null,
                        editRouteId = null,
                    )
                }
                is VpnRouteResult.NeedsConfirmation -> _state.update {
                    it.copy(
                        weakDialogVisible = true,
                        weakMessage = result.message,
                        weakKind = ROUTE_KIND_SHADOWSOCKS,
                    )
                }
                is VpnRouteResult.Invalid -> _state.update { it.copy(ssError = result.message) }
                is VpnRouteResult.SaveFailed -> _state.update {
                    it.copy(ssDialogVisible = false, localError = result.message)
                }
                is VpnRouteResult.Unreadable -> _state.update {
                    it.copy(ssDialogVisible = false, localError = result.message)
                }
            }
        }
    }

    fun dismissWeakConfirm() {
        _state.update { it.copy(weakDialogVisible = false, weakMessage = null, weakKind = null) }
    }

    fun confirmWeakImport() {
        val kind = _state.value.weakKind
        _state.update { it.copy(weakDialogVisible = false) }
        when (kind) {
            ROUTE_KIND_OPENVPN -> confirmOpenVpn(importAnyway = true)
            ROUTE_KIND_SHADOWSOCKS -> confirmShadowsocks(importAnyway = true)
        }
    }

    fun chooseSocks5() {
        _state.update {
            it.copy(
                routeChooserVisible = false,
                socksDialogVisible = true,
                socksName = "",
                socksNameError = null,
                socksPort = "",
                socksUsername = "",
                socksPassword = "",
                socksAllowUdp = false,
                socksError = null,
                socksSelectedPackage = null,
                socksSelectedLabel = null,
                socksSelectedIcon = null,
                editRouteId = null,
            )
        }
    }

    fun dismissSocks5() {
        _state.update {
            it.copy(
                providerRouteDialogVisible = false,
                providerRouteEditingId = null,
                providerRouteProvider = null,
                providerPickerVisible = false,
                configDialogVisible = false,
                configEditingId = null,
                configLink = "",
                configName = "",
                configLinkError = null,
                configNameError = null,
                configInsecureWarning = null,
                configInsecurePending = false,
                configQrMessage = null,
                configEditDialogId = null,
                configEditError = null,
                socksDialogVisible = false,
                socksName = "",
                socksNameError = null,
                socksPort = "",
                socksUsername = "",
                socksPassword = "",
                socksAllowUdp = false,
                socksError = null,
                socksSelectedPackage = null,
                socksSelectedLabel = null,
                socksSelectedIcon = null,
                socksPickerVisible = false,
                socksPickerLoading = false,
                socksPickerError = null,
                socksPickerQuery = "",
                editRouteId = null,
            )
        }
    }

    fun onSocksNameChange(value: String) {
        _state.update { it.copy(socksName = value, socksNameError = null, socksError = null) }
    }

    fun onSocksPortChange(value: String) {
        _state.update { it.copy(socksPort = value, socksError = null) }
    }

    fun onSocksUsernameChange(value: String) {
        _state.update { it.copy(socksUsername = value, socksError = null) }
    }

    fun onSocksPasswordChange(value: String) {
        _state.update { it.copy(socksPassword = value, socksError = null) }
    }

    fun onSocksAllowUdpChange(value: Boolean) {
        _state.update { it.copy(socksAllowUdp = value, socksError = null) }
    }

    fun openCompanionPicker() {
        _state.update {
            it.copy(
                socksPickerVisible = true,
                socksPickerLoading = true,
                socksPickerError = null,
                socksPickerQuery = "",
                socksPickerApps = emptyList(),
            )
        }
        val source = companionApps
        if (source == null) {
            _state.update {
                it.copy(
                    socksPickerLoading = false,
                    socksPickerError = "Couldn't load installed apps. Try again.",
                )
            }
            return
        }
        viewModelScope.launch {
            val apps = runCatching { withContext(ioDispatcher) { source.load() } }.getOrNull()
            if (apps == null) {
                _state.update {
                    it.copy(
                        socksPickerLoading = false,
                        socksPickerApps = emptyList(),
                        socksPickerError = "Couldn't load installed apps. Try again.",
                    )
                }
                return@launch
            }
            _state.update {
                it.copy(
                    socksPickerLoading = false,
                    socksPickerError = null,
                    socksPickerApps = apps.map { app -> VpnCompanionRow(app.packageName, app.label, app.icon) },
                )
            }
        }
    }

    fun dismissCompanionPicker() {
        _state.update {
            it.copy(
                socksPickerVisible = false,
                socksPickerLoading = false,
                socksPickerError = null,
                socksPickerQuery = "",
            )
        }
    }

    fun onCompanionQueryChange(value: String) {
        _state.update { it.copy(socksPickerQuery = value) }
    }

    fun selectCompanionApp(packageName: String) {
        val app = _state.value.socksPickerApps.firstOrNull { it.packageName == packageName } ?: return
        _state.update {
            it.copy(
                socksPickerVisible = false,
                socksPickerLoading = false,
                socksPickerQuery = "",
                socksSelectedPackage = app.packageName,
                socksSelectedLabel = app.label,
                socksSelectedIcon = app.icon,
                socksError = null,
            )
        }
    }

    fun confirmSocks5() {
        val current = _state.value
        val editId = current.editRouteId
        viewModelScope.launch {
            val pkg = current.socksSelectedPackage
            if (pkg.isNullOrBlank()) {
                _state.update { it.copy(socksError = "Choose the installed proxy app.") }
                return@launch
            }
            val port = current.socksPort.trim().toIntOrNull()
            if (port == null || port !in 1..65535) {
                _state.update { it.copy(socksError = "Choose a port from 1 to 65535.") }
                return@launch
            }
            val result = if (editId != null) {
                controller.updateSocks5Route(
                    routeId = editId,
                    rawName = current.socksName,
                    packageName = pkg,
                    port = port,
                    username = current.socksUsername,
                    password = current.socksPassword,
                    allowUdp = current.socksAllowUdp,
                )
            } else {
                controller.addSocks5Route(
                    rawName = current.socksName,
                    packageName = pkg,
                    port = port,
                    username = current.socksUsername,
                    password = current.socksPassword,
                    allowUdp = current.socksAllowUdp,
                )
            }
            when (result) {
                is VpnRouteResult.Success -> _state.update {
                    it.copy(
                        socksDialogVisible = false,
                        socksName = "",
                        socksPort = "",
                        socksUsername = "",
                        socksPassword = "",
                        socksAllowUdp = false,
                        socksNameError = null,
                        socksError = null,
                        socksSelectedPackage = null,
                        socksSelectedLabel = null,
                        socksSelectedIcon = null,
                        routeNotice = null,
                        editRouteId = null,
                    )
                }
                is VpnRouteResult.Invalid -> _state.update { it.copy(socksError = result.message) }
                is VpnRouteResult.NeedsConfirmation -> _state.update { it.copy(socksError = result.message) }
                is VpnRouteResult.SaveFailed -> _state.update {
                    it.copy(socksDialogVisible = false, localError = result.message)
                }
                is VpnRouteResult.Unreadable -> _state.update {
                    it.copy(socksDialogVisible = false, localError = result.message)
                }
            }
        }
    }

    fun dismissRouteDialogs() {
        _state.update {
            it.copy(
                defaultPickerVisible = false,
                defaultPickerError = null,
                editRouteId = null,
                routeChooserVisible = false,
                tailnetDialogVisible = false,
                tailnetError = null,
                exitPickerVisible = false,
                exitPickerLoading = false,
                exitPickerError = null,
                exitRouteDialogVisible = false,
                exitRouteNameError = null,
                wgDialogVisible = false,
                wgNameError = null,
                wgConfig = "",
                wgConfigError = null,
                wgError = null,
                ovpnDialogVisible = false,
                ovpnNameError = null,
                ovpnConfig = "",
                ovpnConfigError = null,
                ovpnUsername = "",
                ovpnPassword = "",
                ovpnError = null,
                ssDialogVisible = false,
                ssName = "",
                ssNameError = null,
                ssLink = "",
                ssLinkError = null,
                ssServer = "",
                ssPort = "",
                ssPassword = "",
                ssPlugin = "",
                ssPluginOpts = "",
                ssError = null,
                weakDialogVisible = false,
                weakMessage = null,
                weakKind = null,
                providerRouteDialogVisible = false,
                providerRouteEditingId = null,
                providerRouteProvider = null,
                providerPickerVisible = false,
                configDialogVisible = false,
                configEditingId = null,
                configLink = "",
                configName = "",
                configLinkError = null,
                configNameError = null,
                configInsecureWarning = null,
                configInsecurePending = false,
                configQrMessage = null,
                configEditDialogId = null,
                configEditError = null,
                socksDialogVisible = false,
                socksName = "",
                socksNameError = null,
                socksPort = "",
                socksUsername = "",
                socksPassword = "",
                socksAllowUdp = false,
                socksError = null,
                socksSelectedPackage = null,
                socksSelectedLabel = null,
                socksSelectedIcon = null,
                socksPickerVisible = false,
                socksPickerLoading = false,
                socksPickerError = null,
                socksPickerQuery = "",
            )
        }
    }

    fun removeRoute(routeId: String) {
        _state.update { it.copy(routeNotice = null) }
        viewModelScope.launch {
            when (val result = controller.removeRoute(routeId)) {
                is VpnRouteResult.Success -> _state.update { it.copy(routeNotice = null) }
                is VpnRouteResult.Invalid -> _state.update { it.copy(routeNotice = result.message) }
                is VpnRouteResult.NeedsConfirmation -> _state.update { it.copy(routeNotice = result.message) }
                is VpnRouteResult.SaveFailed -> _state.update { it.copy(localError = result.message) }
                is VpnRouteResult.Unreadable -> _state.update { it.copy(localError = result.message) }
            }
        }
    }

    fun openAppsSelector() {
        _state.update {
            it.copy(
                appsSelectorVisible = true,
                appsQuery = "",
                appsShowSystem = false,
                appsBulkMode = false,
                appsSelected = emptySet(),
                appsNotice = null,
                appsError = null,
            )
        }
        loadApps(force = true)
    }

    fun dismissAppsSelector() {
        if (_state.value.appsApplying) return
        _state.update {
            it.copy(
                appsSelectorVisible = false,
                appsQuery = "",
                appsShowSystem = false,
                appsBulkMode = false,
                appsSelected = emptySet(),
                appsNotice = null,
                appsError = null,
                appsChoicePackage = null,
                appsChoiceError = null,
            )
        }
    }

    fun onAppsQueryChange(value: String) {
        _state.update { it.copy(appsQuery = value, appsNotice = null) }
    }

    fun clearAppsQuery() {
        _state.update { it.copy(appsQuery = "", appsNotice = null) }
    }

    fun toggleSystemApps() {
        _state.update { it.copy(appsShowSystem = !it.appsShowSystem, appsNotice = null) }
    }

    fun retryLoadApps() {
        loadApps(force = true)
    }

    fun refreshApps() {
        if (_state.value.appsSelectorVisible) {
            if (!_state.value.appsApplying) loadApps(force = true)
        } else {
            installedApps = null
            rebuildApps()
            rebuildChoiceState()
        }
    }

    private fun loadApps(force: Boolean) {
        if (!force && installedApps != null) {
            rebuildApps()
            return
        }
        val source = appSource
        if (source == null) {
            _state.update {
                it.copy(appsLoading = false, appsError = "Couldn't load installed apps. Try again.")
            }
            rebuildApps()
            return
        }
        _state.update { it.copy(appsLoading = true, appsError = null) }
        viewModelScope.launch {
            val apps = runCatching { withContext(ioDispatcher) { source.load() } }.getOrNull()
            if (apps == null) {
                _state.update {
                    it.copy(
                        appsLoading = false,
                        appsError = "Couldn't load installed apps. Try again.",
                    )
                }
                return@launch
            }
            installedApps = apps
            _state.update { it.copy(appsLoading = false, appsError = null) }
            rebuildApps()
        }
    }

    fun openAppChoice(packageName: String) {
        if (_state.value.appsBulkMode) return
        val row = _state.value.appsRows.firstOrNull { it.packageName == packageName }
        val label = row?.label ?: packageName
        val current = currentSetup
        val active = current?.activeProfile
        val plan = current?.let { setup -> active?.let { profile -> appPlan(setup, profile) } }
        val storedChoice = active?.apps?.get(packageName)
        val shared = buildList {
            addAll(plan?.sharedUidBlocked?.get(packageName).orEmpty())
            if (current != null && active != null) {
                addAll(VpnApps.sharedUidSiblingsIfDirect(current, active, companionGateway, packageName, "app.taildots"))
            }
        }.distinct().sorted()
        val sharedNote = if (shared.isNotEmpty()) {
            val names = shared.joinToString(", ") { pkg ->
                installedApps?.firstOrNull { it.packageName == pkg }?.label ?: pkg
            }
            "Shares a user ID with $names, which uses the VPN. This app stays inside the VPN and follows those apps instead of being excluded."
        } else {
            null
        }
        val lockdownNote = if (effectiveLockdown()) {
            "Block connections without VPN is on. Direct apps can't bypass the VPN during lockdown; they stay inside the VPN and use the direct outbound."
        } else {
            null
        }
        _state.update {
            it.copy(
                appsChoicePackage = packageName,
                appsChoiceLabel = label,
                appsChoiceIcon = row?.icon,
                appsChoiceError = null,
                appsChoiceLockdownNote = lockdownNote,
                appsChoiceSharedUidNote = sharedNote,
                appsChoiceUnavailableReason = row?.takeIf { it.stale || it.missingRoute || it.missingIdentity }?.reason
                    ?: if (storedChoice != null && storedChoice != DIRECT && storedChoice != BLOCK && current?.route(storedChoice) == null) {
                        "Route missing"
                    } else null,
            )
        }
    }

    fun dismissAppChoice() {
        if (_state.value.appsApplying) return
        _state.update {
            it.copy(
                appsChoicePackage = null,
                appsChoiceLabel = "",
                appsChoiceIcon = null,
                appsChoiceError = null,
                appsChoiceLockdownNote = null,
                appsChoiceSharedUidNote = null,
                appsChoiceUnavailableReason = null,
            )
        }
    }

    fun chooseAppAssignment(packageName: String, routeId: String?) {
        if (_state.value.appsApplying) return
        val choice = routeId?.trim()?.takeIf { it.isNotEmpty() }
        _state.update { it.copy(appsApplying = true, appsChoiceError = null, appsNotice = null) }
        viewModelScope.launch {
            val result = controller.setAppAssignment(packageName, choice)
            when (result) {
                is VpnAppResult.Success -> {
                    _state.update {
                        it.copy(
                            appsApplying = false,
                            appsChoicePackage = null,
                            appsChoiceLabel = "",
                            appsChoiceIcon = null,
                            appsChoiceError = null,
                            appsNotice = null,
                        )
                    }
                }
                is VpnAppResult.Invalid -> _state.update {
                    it.copy(appsApplying = false, appsChoiceError = result.message, appsNotice = result.message)
                }
                is VpnAppResult.SaveFailed -> _state.update {
                    it.copy(appsApplying = false, localError = result.message, appsNotice = result.message)
                }
                is VpnAppResult.Unreadable -> _state.update {
                    it.copy(appsApplying = false, localError = result.message, appsNotice = result.message)
                }
            }
        }
    }

    fun enterBulkMode() {
        _state.update { it.copy(appsBulkMode = true, appsSelected = emptySet(), appsNotice = null) }
    }

    fun exitBulkMode() {
        if (_state.value.appsApplying) return
        _state.update { it.copy(appsBulkMode = false, appsSelected = emptySet(), appsNotice = null) }
    }

    fun toggleAppSelected(packageName: String) {
        _state.update { ui ->
            val next = if (packageName in ui.appsSelected) ui.appsSelected - packageName else ui.appsSelected + packageName
            ui.copy(appsSelected = next, appsNotice = null)
        }
    }

    fun selectAllVisibleApps() {
        val visible = visibleAppRows(_state.value)
        _state.update { it.copy(appsSelected = visible.map { row -> row.packageName }.toSet(), appsNotice = null) }
    }

    fun clearAppSelection() {
        _state.update { it.copy(appsSelected = emptySet(), appsNotice = null) }
    }

    fun applyBulkAssignment(routeId: String?) {
        val current = _state.value
        if (current.appsApplying) return
        val selected = current.appsSelected
        if (selected.isEmpty()) {
            _state.update { it.copy(appsNotice = "Select at least one app.") }
            return
        }
        val choice = routeId?.trim()?.takeIf { it.isNotEmpty() }
        _state.update { it.copy(appsApplying = true, appsNotice = null, appsChoiceError = null) }
        viewModelScope.launch {
            val result = controller.applyAppAssignments(selected.associateWith { choice })
            when (result) {
                is VpnAppResult.Success -> _state.update {
                    it.copy(
                        appsApplying = false,
                        appsBulkMode = false,
                        appsSelected = emptySet(),
                        appsNotice = null,
                    )
                }
                is VpnAppResult.Invalid -> _state.update {
                    it.copy(appsApplying = false, appsNotice = result.message, appsChoiceError = result.message)
                }
                is VpnAppResult.SaveFailed -> _state.update {
                    it.copy(appsApplying = false, localError = result.message, appsNotice = result.message)
                }
                is VpnAppResult.Unreadable -> _state.update {
                    it.copy(appsApplying = false, localError = result.message, appsNotice = result.message)
                }
            }
        }
    }

    fun removeNotInstalledApp(packageName: String) {
        if (_state.value.appsApplying) return
        _state.update { it.copy(appsApplying = true, appsNotice = null) }
        viewModelScope.launch {
            when (val result = controller.removeAppAssignment(packageName)) {
                is VpnAppResult.Success -> _state.update { it.copy(appsApplying = false, appsNotice = null) }
                is VpnAppResult.Invalid -> _state.update { it.copy(appsApplying = false, appsNotice = result.message) }
                is VpnAppResult.SaveFailed -> _state.update {
                    it.copy(appsApplying = false, localError = result.message, appsNotice = result.message)
                }
                is VpnAppResult.Unreadable -> _state.update {
                    it.copy(appsApplying = false, localError = result.message, appsNotice = result.message)
                }
            }
        }
    }

    private fun visibleAppRows(state: VpnUiState): List<VpnAppRow> {
        val query = state.appsQuery.trim()
        return state.appsRows.filter { row ->
            val visible = row.installed && (state.appsShowSystem || !row.system || row.assignment != null)
            val matches = query.isEmpty() ||
                row.label.contains(query, ignoreCase = true) ||
                row.packageName.contains(query, ignoreCase = true)
            visible && matches
        }
    }

    private fun updateTailscaleStatus(status: TailnetStatus?, unavailable: Boolean) {
        applyTailscaleToState(status, unavailable)
        val current = _state.value
        if (current.exitPickerVisible && !current.exitPickerLoading) {
            val locked = currentSetup?.routes
                ?.firstOrNull { it.kind == ROUTE_KIND_TAILSCALE_EXIT && !it.exitNodeId.isNullOrBlank() }
                ?.exitNodeId
            val nodes = status?.peers.orEmpty()
                .filter { it.online && it.exitNodeOption && it.nodeId.isNotBlank() }
                .map { peer ->
                    VpnExitNodeRow(
                        nodeId = peer.nodeId,
                        name = peer.name.ifBlank { "Exit node" },
                        address = peer.ips.firstOrNull().orEmpty(),
                        currentExit = peer.exitNode || status?.currentExitNodeId == peer.nodeId,
                        selected = locked == peer.nodeId,
                    )
                }
                .sortedWith(compareBy({ it.name.lowercase(Locale.US) }, { it.nodeId }))
            _state.update {
                it.copy(exitPickerLockedNodeId = locked, exitPickerNodes = nodes)
            }
        }
    }

    private fun applyTailscaleToState(status: TailnetStatus?, unavailable: Boolean) {
        _state.update { ui ->
            val signedIn = status?.isRunning == true
            ui.copy(
                tailscaleSignedIn = signedIn,
                tailscaleStatus = status,
                tailscaleError = if (unavailable || status?.error != null) {
                    status?.error ?: "Tailscale status is unavailable."
                } else {
                    null
                },
            )
        }
        rebuildRoutes()
        rebuildLocalNames()
    }

    private fun rebuildRoutes() {
        val setup = currentSetup
        val ui = _state.value
        if (setup == null) {
            _state.update { it.copy(routes = emptyList(), routeCount = 0, defaultRouteLabel = "Not set") }
            return
        }
        val active = setup.activeProfile
        val rows = setup.routes.map { route -> buildRouteRow(route, active, ui) }
        val defaultLabel = active?.defaultRouteId?.let { id ->
            if (id == DIRECT) "Direct" else setup.route(id)?.name ?: "Missing route"
        } ?: "Not set"
        _state.update {
            it.copy(
                routes = rows,
                routeCount = rows.size,
                defaultRouteLabel = defaultLabel,
            )
        }
    }

    private fun buildRouteRow(
        route: VpnRoute,
        active: VpnProfile?,
        ui: VpnUiState,
    ): VpnRouteRow {
        val status = ui.tailscaleStatus
        val peer = route.exitNodeId?.let { id ->
            status?.peers?.firstOrNull { it.nodeId == id }
        }
        var unavailable: String? = null
        var detail: String? = null
        if (route.isTailscale) {
            when {
                status == null -> unavailable = ui.tailscaleError ?: "Tailscale status is unavailable."
                !status.isRunning && status.signedIn -> unavailable = "Tailnet status is not supported."
                !ui.tailscaleSignedIn -> unavailable = "Tailscale is signed out. Sign in from Settings."
                route.kind == ROUTE_KIND_TAILNET && status.magicDnsSuffix.isBlank() ->
                    unavailable = "MagicDNS is unavailable for this tailnet."
                route.kind == ROUTE_KIND_TAILSCALE_EXIT -> unavailable = when {
                    peer == null -> "Exit node is no longer available."
                    !peer.online -> "Exit node is offline."
                    !peer.exitNodeOption -> "Device is no longer an exit node."
                    else -> null
                }
            }
        } else {
            val gateway = companionGateway
            when (route.kind) {
                ROUTE_KIND_WIREGUARD -> {
                    val wg = route.wg
                    if (wg == null) {
                        unavailable = "WireGuard settings are missing."
                    } else {
                        detail = wg.endpoint
                        unavailable = runCatching { WgConf.requireFullTunnel(wg) }.exceptionOrNull()?.let { safeReason(it) }
                    }
                }
                ROUTE_KIND_OPENVPN -> {
                    val ovpn = route.ovpn
                    if (ovpn == null) {
                        unavailable = "OpenVPN settings are missing."
                    } else {
                        detail = Manual.ovpnHosts(ovpn).firstOrNull()?.takeIf { it.isNotBlank() }
                        unavailable = runCatching { Manual.ovpnEndpoint("check", ovpn) }.exceptionOrNull()?.let { safeReason(it) }
                    }
                }
                ROUTE_KIND_SHADOWSOCKS -> {
                    val ss = route.ss
                    if (ss == null) {
                        unavailable = "Shadowsocks settings are missing."
                    } else {
                        detail = "${ss.server}:${ss.port}"
                        unavailable = runCatching { Manual.checkedSs(ss) }.exceptionOrNull()?.let { safeReason(it) }
                    }
                }
                ROUTE_KIND_CONFIG -> {
                    val cfg = route.config
                    if (cfg == null) {
                        unavailable = "This route's config is missing."
                    } else {
                        detail = "${cfg.badge} · ${cfg.server}:${cfg.port}" + if (cfg.insecure) " · Insecure TLS" else ""
                        unavailable = route.configUnavailable
                        if (unavailable == null) {
                            unavailable = runCatching { ConfigImport.outbound("check", cfg) }.exceptionOrNull()?.let { safeReason(it) }
                        }
                    }
                }
                ROUTE_KIND_PROVIDER -> {
                    val provider = route.provider?.let { Providers.get(it) }
                    val loc = route.providerLocation
                    val pin = route.providerPin
                    val signedIn = route.provider != null && currentSetup?.providerAccounts?.get(route.provider) != null
                    detail = listOfNotNull(
                        provider?.let { Providers.short(it.id) },
                        pin?.name ?: loc?.label,
                        route.providerProtocol?.takeIf { it.isNotBlank() }?.let { proto ->
                            provider?.protocols?.firstOrNull { it.key == proto }?.label ?: proto.replace('_', ' ')
                        },
                    ).joinToString(" · ") + if (filterCoversProvider(currentSetup, route)) " · blocking off while filter is on" else ""
                    unavailable = when {
                        !signedIn -> "Sign in to ${provider?.name ?: "the provider"}."
                        route.providerUnavailable != null -> route.providerUnavailable
                        pin != null && currentSetup?.providerCatalogs?.get(route.provider)?.servers?.none { it.host == pin.host && it.name == pin.name } == true ->
                            "${pin.name} is no longer offered. Pick another server."
                        else -> null
                    }
                }
                ROUTE_KIND_SOCKS5 -> {
                    val socks = route.socks5
                    if (socks == null) {
                        unavailable = "Phone proxy settings are missing."
                    } else {
                        detail = "127.0.0.1:${socks.port}" + if (socks.packageName.isNotBlank()) " · ${socks.packageName}" else ""
                        val checked = runCatching { socks.checked() }.exceptionOrNull()
                        unavailable = when {
                            checked != null -> safeReason(checked)
                            ui.lockdown -> "Block connections without VPN prevents the companion app from staying online."
                            gateway != null -> runCatching { gateway.problem(socks) }.getOrNull()
                            else -> null
                        }
                    }
                }
            }
        }
        val viaProblem = if (route.via != null) Via.viaProblem(currentSetup ?: VpnSetup.fresh(), route) else null
        if (viaProblem != null) unavailable = viaProblem
        val setupNow = currentSetup ?: VpnSetup.fresh()
        val viaTag = Via.tag(route, setupNow.routes)
        val viaSpoken = Via.spoken(route, setupNow.routes)
        val viaNote = route.via?.let {
            val entry = setupNow.route(it)
            when {
                entry == null -> "Entry route removed"
                route.viaNative -> "via ${Via.label(setupNow, route)} (one tunnel)"
                else -> "via ${Via.label(setupNow, route)}"
            }
        }
        if (viaNote != null) detail = listOfNotNull(detail, viaNote).joinToString(" · ")
        val exitName = route.exitNodeName?.takeIf { it.isNotBlank() } ?: peer?.name ?: "Exit node"
        return VpnRouteRow(
            id = route.id,
            name = route.name,
            kind = route.kind,
            exitNodeId = route.exitNodeId,
            exitNodeName = exitName,
            exitNodeAddress = if (route.kind == ROUTE_KIND_TAILSCALE_EXIT) {
                peer?.ips?.firstOrNull()
            } else {
                null
            },
            isDefault = active?.defaultRouteId == route.id,
            unavailableReason = unavailable,
            detail = detail,
            viaTag = viaTag,
            viaSpoken = viaSpoken,
            viaBroken = viaProblem != null,
            healthText = healthCheck("").let { store ->
                if (store == null) null else store.display(route.id).first.takeIf { store.get(route.id).status != app.taildots.vpn.HealthStatus.Unknown }
            },
            healthLastMs = healthCheck("")?.get(route.id)?.lastCheckMs ?: 0L,
        )
    }

    private fun safeReason(error: Throwable): String {
        val message = error.message?.trim().orEmpty()
        if (message.isEmpty() || message.length > 240) return "Check its settings."
        if (message.any { it == '\n' || it == '\r' || it.isISOControl() }) return "Check its settings."
        return message
    }

    private fun filterCoversProvider(setup: VpnSetup?, route: VpnRoute): Boolean {
        val filter = setup?.filter ?: return false
        if (route.kind != ROUTE_KIND_PROVIDER || filter.routes.not() || filter.server() == null) return false
        val provider = route.provider?.let { Providers.get(it) } ?: return false
        return provider.protection != null
    }

    private fun effectiveLockdown(): Boolean = _state.value.lockdown || controller.lockdown()

    private fun appPlan(setup: VpnSetup, profile: VpnProfile): VpnAppPlan =
        VpnApps.plan(setup, profile, companionGateway, effectiveLockdown(), "app.taildots")

    private fun rebuildApps() {
        val setup = currentSetup
        val ui = _state.value
        if (setup == null) {
            _state.update {
                it.copy(
                    appGroups = emptyList(),
                    followDefaultCount = 0,
                    appStaleCount = 0,
                    appMissingCount = 0,
                    appNotInstalledCount = 0,
                    appStaleLabels = emptyList(),
                    appNotInstalledLabels = emptyList(),
                    appSharedUidNote = null,
                    appsRows = emptyList(),
                    appsSystemCount = 0,
                )
            }
            return
        }
        val active = setup.activeProfile
        if (active == null) {
            _state.update {
                it.copy(
                    appGroups = emptyList(),
                    followDefaultCount = 0,
                    appStaleCount = 0,
                    appMissingCount = 0,
                    appNotInstalledCount = 0,
                    appStaleLabels = emptyList(),
                    appNotInstalledLabels = emptyList(),
                    appSharedUidNote = null,
                    appsRows = emptyList(),
                    appsSystemCount = 0,
                )
            }
            return
        }
        val plan = appPlan(setup, active)
        val knownInstalled: Set<String> = installedApps?.map { it.packageName }?.toSet()
            ?: plan.installed
        val allPackages = LinkedHashSet<String>()
        installedApps?.forEach { allPackages += it.packageName }
        allPackages += active.apps.keys
        allPackages += plan.installed
        allPackages.remove("app.taildots")

        val loadedApps = installedApps
        val rows = allPackages.map { pkg ->
            val installedEntry = loadedApps?.firstOrNull { it.packageName == pkg }
            val installed = when {
                loadedApps != null -> installedEntry != null
                else -> pkg in plan.installed
            }
            val label = installedEntry?.label ?: VpnApps.appLabel(companionGateway, pkg)
            val assignment = active.apps[pkg]
            val stale = pkg in plan.stale
            val missingRoute = pkg in plan.missingRoute
            val missingIdentity = pkg in plan.missingIdentity
            val gateway = companionGateway
            val identity = if (installed && !stale && !missingIdentity && gateway != null) {
                runCatching { gateway.identity(pkg) }.getOrNull()
            } else {
                null
            }
            val assignable = if (!installed) {
                false
            } else if (missingIdentity) {
                false
            } else if (identity != null) {
                identity.current.isNotBlank()
            } else if (companionGateway == null) {
                true
            } else {
                assignment == null && !stale
            }
            val reason = plan.problems[pkg]
                ?: when {
                    assignment == BLOCK -> "No traffic while taildots is on"
                    missingRoute -> "Route missing"
                    stale -> "Signing identity changed"
                    missingIdentity -> "Signing identity unavailable"
                    !installed && assignment != null -> "Not installed"
                    !assignable && installed && assignment == null -> "No verifiable signing identity; can't be assigned"
                    else -> null
                }
            val assignmentText = when {
                !installed -> "Not installed"
                stale || missingRoute || missingIdentity -> reason ?: "Review"
                assignment == null -> {
                    val defaultLabel = active.defaultRouteId?.let { id ->
                        if (id == DIRECT) "Direct" else setup.route(id)?.name ?: "Missing route"
                    }
                    if (defaultLabel == null) "Follow default" else "Default: $defaultLabel"
                }
                assignment == DIRECT -> "Direct"
                assignment == BLOCK -> "Blocked"
                else -> setup.route(assignment)?.name ?: "Route missing"
            }
            val badge = when {
                assignment == null -> ""
                assignment == DIRECT -> "DIRECT"
                assignment == BLOCK -> "BLOCK"
                stale || missingRoute || missingIdentity -> "REVIEW"
                else -> routeBadge(setup.route(assignment)?.kind)
            }
            val sharedPackages = plan.sharedUidBlocked[pkg].orEmpty()
            val sharedNote = if (sharedPackages.isNotEmpty()) {
                val names = sharedPackages.joinToString(", ") { sibling ->
                    loadedApps?.firstOrNull { it.packageName == sibling }?.label ?: sibling
                }
                if (assignment == BLOCK || sharedPackages.any { active.apps[it] == BLOCK } || pkg in plan.blocked) {
                    "Shares a user ID with blocked $names; stays blocked too."
                } else {
                    "Shares a user ID with $names; stays inside the VPN and follows ${if (names.contains(",")) "them" else "it"}."
                }
            } else {
                null
            }
            VpnAppRow(
                packageName = pkg,
                label = label,
                icon = installedEntry?.icon,
                system = installedEntry?.system == true,
                installed = installed,
                assignment = assignment,
                assignmentText = assignmentText,
                badge = badge,
                stale = stale,
                missingRoute = missingRoute,
                missingIdentity = missingIdentity,
                reason = reason,
                sharedUidPackages = sharedPackages,
                sharedUidNote = sharedNote,
                directInside = assignment == DIRECT && (effectiveLockdown() || sharedPackages.isNotEmpty()),
                assignable = assignable,
                filterNote = if (assignment == DIRECT && setup.filter.server() != null) {
                    if (setup.filter.throughAssigned(pkg, active.apps)) "through for DNS filter" else "outside for DNS filter"
                } else null,
            )
        }.sortedWith(
            compareBy<VpnAppRow>({ !it.installed }, { it.label.lowercase(Locale.US) }, { it.packageName }),
        )

        val explicitInstalled = active.apps.keys.filter { it in knownInstalled || installedApps == null }
        val grouped = LinkedHashMap<String, MutableList<String>>()
        val order = mutableListOf<String>()
        explicitInstalled.forEach { pkg ->
            val choice = active.apps.getValue(pkg)
            if (choice !in grouped) {
                grouped[choice] = mutableListOf()
                order += choice
            }
            grouped.getValue(choice) += pkg
        }
        val groups = order.map { choice ->
            val packages = grouped.getValue(choice)
            VpnAppGroup(
                routeId = choice,
                label = when (choice) { DIRECT -> "Direct"; BLOCK -> "Blocked"; else -> setup.route(choice)?.name ?: "Route missing" },
                badge = when (choice) { DIRECT -> "DIRECT"; BLOCK -> "BLOCK"; else -> routeBadge(setup.route(choice)?.kind) },
                packages = packages,
            )
        }
        val followDefault = allPackages.count { pkg ->
            val installed = when {
                loadedApps != null -> loadedApps.any { it.packageName == pkg }
                else -> pkg in plan.installed
            }
            installed && pkg !in active.apps
        }
        val staleLabels = plan.stale.map { pkg ->
            installedApps?.firstOrNull { it.packageName == pkg }?.label ?: VpnApps.appLabel(companionGateway, pkg)
        }.sorted()
        val notInstalledLabels = plan.uninstalled.map { pkg ->
            installedApps?.firstOrNull { it.packageName == pkg }?.label ?: VpnApps.appLabel(companionGateway, pkg)
        }.sorted()
        val sharedNote = plan.sharedUidBlocked.entries
            .sortedBy { it.key }
            .joinToString("\n") { (pkg, siblings) ->
                val label = installedApps?.firstOrNull { it.packageName == pkg }?.label ?: VpnApps.appLabel(companionGateway, pkg)
                val names = siblings.joinToString(", ") { sibling ->
                    installedApps?.firstOrNull { it.packageName == sibling }?.label ?: sibling
                }
                "Direct app $label shares a user ID with $names, so it stays inside the VPN and follows ${if (names.contains(",")) "them" else "it"}."
            }
            .takeIf { it.isNotEmpty() }
        _state.update {
            it.copy(
                blockLan = active.blockLan,
                appBlockedCount = allPackages.count { pkg -> pkg in plan.blocked || active.apps[pkg] == BLOCK },
                appGroups = groups,
                followDefaultCount = followDefault,
                appStaleCount = plan.stale.size,
                appMissingCount = plan.missingRoute.size,
                appNotInstalledCount = plan.uninstalled.size,
                appStaleLabels = staleLabels,
                appNotInstalledLabels = notInstalledLabels,
                appSharedUidNote = sharedNote,
                appsRows = rows,
                appsSystemCount = rows.count { row -> row.installed && row.system },
            )
        }
    }

    private fun routeBadge(kind: String?): String = when (kind) {
        ROUTE_KIND_WIREGUARD -> "WG"
        ROUTE_KIND_OPENVPN -> "OV"
        ROUTE_KIND_SHADOWSOCKS -> "SS"
        ROUTE_KIND_SOCKS5 -> "S5"
        ROUTE_KIND_PROVIDER -> "VPN"
        ROUTE_KIND_CONFIG -> "CFG"
        ROUTE_KIND_TAILNET, ROUTE_KIND_TAILSCALE_EXIT -> "TS"
        null -> ""
        else -> kind.uppercase(Locale.US)
    }

    private fun rebuildChoiceState() {
        val pkg = _state.value.appsChoicePackage ?: return
        val current = currentSetup
        val active = current?.activeProfile
        val plan = current?.let { setup -> active?.let { profile -> appPlan(setup, profile) } }
        val storedChoice = active?.apps?.get(pkg)
        val shared = buildList {
            addAll(plan?.sharedUidBlocked?.get(pkg).orEmpty())
            if (current != null && active != null) {
                addAll(VpnApps.sharedUidSiblingsIfDirect(current, active, companionGateway, pkg, "app.taildots"))
            }
        }.distinct().sorted()
        val sharedNote = if (shared.isNotEmpty()) {
            val names = shared.joinToString(", ") { sibling ->
                installedApps?.firstOrNull { it.packageName == sibling }?.label ?: sibling
            }
            "Shares a user ID with $names, which uses the VPN. This app stays inside the VPN and follows those apps instead of being excluded."
        } else {
            null
        }
        val lockdownNote = if (effectiveLockdown()) {
            "Block connections without VPN is on. Direct apps can't bypass the VPN during lockdown; they stay inside the VPN and use the direct outbound."
        } else {
            null
        }
        val row = _state.value.appsRows.firstOrNull { it.packageName == pkg }
        val unavailable = row?.takeIf { it.stale || it.missingRoute || it.missingIdentity }?.reason
            ?: if (storedChoice != null && storedChoice != DIRECT && current?.route(storedChoice) == null) {
                "Route missing"
            } else null
        _state.update {
            it.copy(
                appsChoiceLockdownNote = lockdownNote,
                appsChoiceSharedUidNote = sharedNote,
                appsChoiceUnavailableReason = unavailable,
            )
        }
    }

    private fun applyStoreState(storeState: VpnStoreState) {
        currentSetup = when (storeState) {
            VpnStoreState.Loading -> null
            is VpnStoreState.Unreadable -> null
            is VpnStoreState.Ready -> storeState.setup
        }
        _state.update { ui ->
            when (storeState) {
                VpnStoreState.Loading -> ui.copy(
                    loading = true,
                    unreadableMessage = null,
                    profiles = emptyList(),
                    routes = emptyList(),
                    activeProfileName = "",
                    routeCount = 0,
                    defaultRouteLabel = "Not set",
                )
                is VpnStoreState.Unreadable -> ui.copy(
                    loading = false,
                    unreadableMessage = storeState.message,
                    profiles = emptyList(),
                    routes = emptyList(),
                    activeProfileName = "",
                    routeCount = 0,
                    defaultRouteLabel = "Not set",
                )
                is VpnStoreState.Ready -> {
                    val setup = storeState.setup
                    val active = setup.activeProfile
                    ui.copy(
                        loading = false,
                        unreadableMessage = null,
                        activeProfileName = active?.name.orEmpty(),
                        blockLan = active?.blockLan ?: true,
                        profiles = setup.profiles.map { profile ->
                            VpnProfileRow(
                                id = profile.id,
                                name = profile.name,
                                active = profile.id == setup.activeProfileId,
                                ready = NetworkProfiles.isReady(profile),
                            )
                        },
                    )
                }
            }
        }
        if (storeState is VpnStoreState.Ready) {
            rebuildRoutes()
            rebuildApps()
            rebuildChoiceState()
            rebuildProviders()
            rebuildSubscriptions()
            rebuildSites()
            rebuildProtection()
            rebuildLocalNames()
            rebuildNetworkProfiles()
            val page = _state.value.providerPageId
            if (page != null) {
                val setup = storeState.setup
                _state.update { ui ->
                    ui.copy(providerOptions = buildProviderOptions(page, setup, ui.providerFacts?.options.orEmpty()))
                }
            }
        }
    }

    private fun applyRuntimeState(runtime: VpnState) {
        _state.update { ui ->
            ui.copy(
                phase = runtime.phase,
                error = runtime.error,
                errorDetail = runtime.detail,
                alwaysOn = runtime.alwaysOn,
                lockdown = runtime.lockdown,
                pauseUntil = runtime.pauseUntil,
                pauseRemainingMs = if (runtime.phase == VpnPhase.Paused && runtime.pauseUntil != null) {
                    (runtime.pauseUntil - now()).coerceAtLeast(0L)
                } else {
                    null
                },
                pauseApprox = runtime.pauseApprox,
                applying = runtime.applying,
            )
        }
        rebuildRoutes()
        rebuildApps()
        rebuildChoiceState()
        rebuildLocalNames()
    }

    private fun tickPause() {
        val current = _state.value
        if (current.phase != VpnPhase.Paused) return
        val deadline = current.pauseUntil ?: return
        _state.update { it.copy(pauseRemainingMs = (deadline - now()).coerceAtLeast(0L)) }
    }
}
