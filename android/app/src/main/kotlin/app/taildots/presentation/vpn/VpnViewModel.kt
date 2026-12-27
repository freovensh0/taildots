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
import app.taildots.vpn.SsProfile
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

data class VpnProfileRow(
    val id: String,
    val name: String,
    val active: Boolean,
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
) {
    val isTailscale: Boolean get() = kind == ROUTE_KIND_TAILNET || kind == ROUTE_KIND_TAILSCALE_EXIT
    val badge: String
        get() = when (kind) {
            ROUTE_KIND_WIREGUARD -> "WG"
            ROUTE_KIND_OPENVPN -> "OV"
            ROUTE_KIND_SHADOWSOCKS -> "SS"
            ROUTE_KIND_SOCKS5 -> "S5"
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

data class VpnUiState(
    val loading: Boolean = true,
    val unreadableMessage: String? = null,
    val phase: VpnPhase = VpnPhase.Off,
    val error: String? = null,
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
) {
    val bannerError: String?
        get() = error ?: localError
    val unreadable: Boolean get() = unreadableMessage != null
    val routeDialogVisible: Boolean
        get() = routeChooserVisible || tailnetDialogVisible || exitPickerVisible || exitRouteDialogVisible ||
            wgDialogVisible || ovpnDialogVisible || ssDialogVisible || socksDialogVisible ||
            socksPickerVisible || weakDialogVisible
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
) : ViewModel() {

    private val _state = MutableStateFlow(VpnUiState())
    val state: StateFlow<VpnUiState> = _state.asStateFlow()
    private var currentSetup: VpnSetup? = null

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

    fun openSaveProfile() {
        _state.update {
            it.copy(
                createDialogVisible = true,
                createName = "",
                createError = null,
                profileNotice = null,
            )
        }
    }

    fun dismissSaveProfile() {
        _state.update { it.copy(createDialogVisible = false, createError = null) }
    }

    fun onCreateNameChange(value: String) {
        _state.update { it.copy(createName = value, createError = null) }
    }

    fun confirmSaveProfile() {
        val name = _state.value.createName
        viewModelScope.launch {
            when (val result = controller.saveAsProfile(name)) {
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
            val status = runCatching {
                withContext(ioDispatcher) {
                    val bridge = provider.current() ?: return@withContext null
                    CoreJson.parseTailnetStatus(bridge.tailscaleStatusJSON())
                }
            }.getOrNull()
            updateTailscaleStatus(status, unavailable = status == null)
        }
    }

    fun openAddRoute() {
        _state.update {
            it.copy(
                routeChooserVisible = true,
                routeNotice = null,
                exitPickerError = null,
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
        val name = _state.value.tailnetName
        viewModelScope.launch {
            when (val result = controller.addTailnetRoute(name)) {
                is VpnRouteResult.Success -> _state.update {
                    it.copy(tailnetDialogVisible = false, tailnetName = "Tailnet", tailnetError = null, routeNotice = null)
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
        val nodeId = current.exitRouteNodeId ?: return
        val nodeName = current.exitRouteNodeName.orEmpty()
        viewModelScope.launch {
            when (val result = controller.addExitRoute(current.exitRouteName, nodeId, nodeName)) {
                is VpnRouteResult.Success -> _state.update {
                    it.copy(
                        exitRouteDialogVisible = false,
                        exitRouteName = "",
                        exitRouteNameError = null,
                        exitRouteNodeId = null,
                        exitRouteNodeName = null,
                        exitRouteNodeAddress = null,
                        routeNotice = null,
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
        viewModelScope.launch {
            val error = controller.validateWireGuard(current.wgName, current.wgConfig)
            if (error != null) {
                _state.update { it.copy(wgError = error) }
                return@launch
            }
            when (val result = controller.addWireGuardRoute(current.wgName, current.wgConfig)) {
                is VpnRouteResult.Success -> _state.update {
                    it.copy(
                        wgDialogVisible = false,
                        wgName = "",
                        wgConfig = "",
                        wgNameError = null,
                        wgConfigError = null,
                        wgError = null,
                        routeNotice = null,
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
        viewModelScope.launch {
            val error = controller.validateOpenVpn(
                current.ovpnName,
                current.ovpnConfig,
                current.ovpnUsername,
                current.ovpnPassword,
            )
            if (error != null) {
                _state.update { it.copy(ovpnError = error) }
                return@launch
            }
            when (
                val result = controller.addOpenVpnRoute(
                    current.ovpnName,
                    current.ovpnConfig,
                    current.ovpnUsername,
                    current.ovpnPassword,
                    importAnyway,
                )
            ) {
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
            )
        }
    }

    fun setShadowsocksLinkMode(link: Boolean) {
        _state.update { it.copy(ssModeLink = link, ssError = null) }
    }

    fun onSsNameChange(value: String) {
        _state.update { it.copy(ssName = value, ssNameError = null, ssError = null) }
    }

    fun onSsLinkChange(value: String) {
        _state.update { it.copy(ssLink = value, ssLinkError = null, ssError = null) }
        if (value.isBlank()) return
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
            val error = if (manual != null) {
                controller.validateShadowsocksManual(current.ssName, manual)
            } else {
                controller.validateShadowsocksLink(current.ssName, current.ssLink)
            }
            if (error != null) {
                _state.update { it.copy(ssError = error) }
                return@launch
            }
            when (
                val result = controller.addShadowsocksRoute(
                    rawName = current.ssName,
                    link = if (manual == null) current.ssLink else "",
                    manual = manual,
                    importAnyway = importAnyway,
                )
            ) {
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
            )
        }
    }

    fun dismissSocks5() {
        _state.update {
            it.copy(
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
            when (
                val result = controller.addSocks5Route(
                    rawName = current.socksName,
                    packageName = pkg,
                    port = port,
                    username = current.socksUsername,
                    password = current.socksPassword,
                    allowUdp = current.socksAllowUdp,
                )
            ) {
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

    fun useAsDefault(routeId: String) {
        _state.update { it.copy(routeNotice = null) }
        viewModelScope.launch {
            when (val result = controller.setDefaultRoute(routeId)) {
                is VpnRouteResult.Success -> _state.update { it.copy(routeNotice = null) }
                is VpnRouteResult.Invalid -> _state.update { it.copy(routeNotice = result.message) }
                is VpnRouteResult.NeedsConfirmation -> _state.update { it.copy(routeNotice = result.message) }
                is VpnRouteResult.SaveFailed -> _state.update { it.copy(localError = result.message) }
                is VpnRouteResult.Unreadable -> _state.update { it.copy(localError = result.message) }
            }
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
        )
    }

    private fun safeReason(error: Throwable): String {
        val message = error.message?.trim().orEmpty()
        if (message.isEmpty() || message.length > 240) return "Check its settings."
        if (message.any { it == '\n' || it == '\r' || it.isISOControl() }) return "Check its settings."
        return message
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
                        profiles = setup.profiles.map { profile ->
                            VpnProfileRow(
                                id = profile.id,
                                name = profile.name,
                                active = profile.id == setup.activeProfileId,
                            )
                        },
                    )
                }
            }
        }
        if (storeState is VpnStoreState.Ready) rebuildRoutes()
    }

    private fun applyRuntimeState(runtime: VpnState) {
        _state.update { ui ->
            ui.copy(
                phase = runtime.phase,
                error = runtime.error,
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
    }

    private fun tickPause() {
        val current = _state.value
        if (current.phase != VpnPhase.Paused) return
        val deadline = current.pauseUntil ?: return
        _state.update { it.copy(pauseRemainingMs = (deadline - now()).coerceAtLeast(0L)) }
    }
}
