package app.taildots.presentation.vpn

import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.taildots.vpn.DIRECT
import app.taildots.vpn.VpnController
import app.taildots.vpn.VpnPhase
import app.taildots.vpn.VpnProfileResult
import app.taildots.vpn.VpnState
import app.taildots.vpn.VpnStateStore
import app.taildots.vpn.VpnStore
import app.taildots.vpn.VpnStoreResult
import app.taildots.vpn.VpnStoreState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class VpnProfileRow(
    val id: String,
    val name: String,
    val active: Boolean,
)

data class VpnRouteRow(
    val id: String,
    val name: String,
    val kind: String,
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
) {
    val bannerError: String?
        get() = error ?: localError
    val unreadable: Boolean get() = unreadableMessage != null
}

class VpnViewModel(
    private val controller: VpnController,
    store: VpnStore,
    stateStore: VpnStateStore,
    private val now: () -> Long = { System.currentTimeMillis() },
    private val tickIntervalMs: Long = 1_000L,
) : ViewModel() {

    private val _state = MutableStateFlow(VpnUiState())
    val state: StateFlow<VpnUiState> = _state.asStateFlow()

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

    private fun applyStoreState(storeState: VpnStoreState) {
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
                    val routes = setup.routes.map { VpnRouteRow(it.id, it.name, it.kind) }
                    val defaultLabel = active?.defaultRouteId?.let { id ->
                        if (id == DIRECT) "Direct" else setup.route(id)?.name ?: "Missing route"
                    } ?: "Not set"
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
                        routes = routes,
                        routeCount = routes.size,
                        defaultRouteLabel = defaultLabel,
                    )
                }
            }
        }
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