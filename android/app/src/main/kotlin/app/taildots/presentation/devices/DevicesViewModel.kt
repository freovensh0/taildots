package app.taildots.presentation.devices

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.taildots.core.CoreErrors
import app.taildots.core.CoreStatus
import app.taildots.core.Device
import app.taildots.core.Grants
import app.taildots.core.IncomingPairRequest
import app.taildots.core.Validators
import app.taildots.data.repository.TailnetRepository
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

enum class GrantKind {
    Send,
    Clipboard,
    Shell,
}

data class DevicesUiState(
    val status: CoreStatus? = null,
    val devices: List<Device> = emptyList(),
    val incomingPairs: List<IncomingPairRequest> = emptyList(),
    val dialogRequest: IncomingPairRequest? = null,
    val loading: Boolean = true,
    val refreshing: Boolean = false,
    val error: String? = null,
    val message: String? = null,
    val pairingTargetId: String? = null,
    val pairingTargetName: String? = null,
    val pairError: String? = null,
    val pairErrorTargetId: String? = null,
    val pairErrorTargetName: String? = null,
    val incomingBusy: Boolean = false,
    val renameVisible: Boolean = false,
    val renameText: String = "",
    val renameError: String? = null,
    val renaming: Boolean = false,
    val detailNodeId: String? = null,
    val detailBusy: Boolean = false,
    val detailGrantsBusy: Boolean = false,
    val detailError: String? = null,
    val detailMessage: String? = null,
    val showUnpairConfirm: Boolean = false,
    val detailUnpaired: Boolean = false,
    val dismissedPairIds: Set<String> = emptySet(),
) {
    val pairedDevices: List<Device> get() = devices.filter { it.paired && !it.self }
    val unpairedPeers: List<Device> get() = devices.filter { !it.paired && !it.self && it.online }
    val detailDevice: Device? get() = devices.firstOrNull { it.nodeId == detailNodeId }
    val pairPending: Boolean get() = pairingTargetId != null
    val dismissedActiveRequests: List<IncomingPairRequest>
        get() = incomingPairs.filter { it.requestId in dismissedPairIds && it.requestId != dialogRequest?.requestId }
}

class DevicesViewModel(
    private val repository: TailnetRepository,
    private val now: () -> Long = { System.currentTimeMillis() },
    private val pollIntervalMs: Long = 2500L,
) : ViewModel() {

    private val _state = MutableStateFlow(DevicesUiState())
    val state: StateFlow<DevicesUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            repository.devices.collect { devices ->
                _state.update { it.copy(devices = devices) }
            }
        }
        viewModelScope.launch {
            refreshData(manual = false)
            while (isActive) {
                delay(pollIntervalMs)
                refreshData(manual = false)
            }
        }
    }

    fun refresh() {
        if (_state.value.refreshing) return
        viewModelScope.launch {
            _state.update { it.copy(refreshing = true, error = null) }
            refreshData(manual = true)
            _state.update { it.copy(refreshing = false) }
        }
    }

    fun pair(targetId: String) {
        val current = _state.value
        if (current.pairPending) return
        val target = current.devices.firstOrNull { it.nodeId == targetId } ?: return
        if (target.paired || !target.online) return
        _state.update {
            it.copy(
                pairingTargetId = targetId,
                pairingTargetName = target.name,
                pairError = null,
                pairErrorTargetId = null,
                pairErrorTargetName = null,
                error = null,
                message = null,
            )
        }
        viewModelScope.launch {
            repository.pair(targetId).onSuccess { device ->
                _state.update {
                    it.copy(
                        pairingTargetId = null,
                        pairingTargetName = null,
                        message = "Paired with ${device.name.ifBlank { target.name }}.",
                    )
                }
                refreshData(manual = true)
            }.onFailure { error ->
                _state.update {
                    it.copy(
                        pairingTargetId = null,
                        pairingTargetName = null,
                        pairError = CoreErrors.pairingMessage(error),
                        pairErrorTargetId = targetId,
                        pairErrorTargetName = target.name,
                    )
                }
            }
        }
    }

    fun retryPair() {
        val targetId = _state.value.pairErrorTargetId ?: return
        _state.update { it.copy(pairError = null, pairErrorTargetId = null, pairErrorTargetName = null) }
        pair(targetId)
    }

    fun dismissPairError() {
        _state.update {
            it.copy(pairError = null, pairErrorTargetId = null, pairErrorTargetName = null)
        }
    }

    fun dismissMessage() {
        _state.update { it.copy(message = null) }
    }

    fun clearError() {
        _state.update { it.copy(error = null) }
    }

    fun openRenameDialog() {
        val name = _state.value.status?.deviceName
            ?: _state.value.devices.firstOrNull { it.self }?.name
            ?: ""
        _state.update {
            it.copy(
                renameVisible = true,
                renameText = name,
                renameError = null,
            )
        }
    }

    fun onRenameChange(value: String) {
        _state.update { it.copy(renameText = value, renameError = null) }
    }

    fun dismissRenameDialog() {
        if (_state.value.renaming) return
        _state.update { it.copy(renameVisible = false, renameError = null) }
    }

    fun confirmRename() {
        val current = _state.value
        if (current.renaming) return
        val name = current.renameText.trim()
        val validation = Validators.validateDeviceName(name)
        if (validation != null) {
            _state.update { it.copy(renameError = validation) }
            return
        }
        _state.update { it.copy(renaming = true, renameError = null) }
        viewModelScope.launch {
            repository.rename(name).onSuccess { status ->
                _state.update {
                    it.copy(
                        status = status,
                        renaming = false,
                        renameVisible = false,
                        message = "Device renamed to $name.",
                        error = null,
                    )
                }
            }.onFailure { error ->
                _state.update {
                    it.copy(
                        renaming = false,
                        renameError = CoreErrors.renameMessage(error),
                    )
                }
            }
        }
    }

    fun approveIncoming(send: Boolean, clipboard: Boolean, shell: Boolean) {
        val request = _state.value.dialogRequest ?: return
        if (_state.value.incomingBusy) return
        _state.update { it.copy(incomingBusy = true, error = null) }
        viewModelScope.launch {
            repository.approvePair(request.requestId, send, clipboard, shell).onSuccess { device ->
                _state.update { current ->
                    current.copy(
                        incomingBusy = false,
                        incomingPairs = current.incomingPairs.filterNot { it.requestId == request.requestId },
                        dialogRequest = null,
                        message = "Paired with ${device.name.ifBlank { request.name }}.",
                    )
                }
                refreshData(manual = true)
            }.onFailure { error ->
                val message = CoreErrors.pairingMessage(error)
                _state.update { current ->
                    current.copy(
                        incomingBusy = false,
                        error = message,
                        incomingPairs = current.incomingPairs.filterNot { it.requestId == request.requestId },
                        dialogRequest = if (current.dialogRequest?.requestId == request.requestId) null else current.dialogRequest,
                    )
                }
            }
        }
    }

    fun denyIncoming() {
        val request = _state.value.dialogRequest ?: return
        if (_state.value.incomingBusy) return
        _state.update { it.copy(incomingBusy = true, error = null) }
        viewModelScope.launch {
            repository.denyPair(request.requestId).onSuccess {
                _state.update { current ->
                    current.copy(
                        incomingBusy = false,
                        incomingPairs = current.incomingPairs.filterNot { it.requestId == request.requestId },
                        dialogRequest = null,
                        message = "Pairing request denied.",
                    )
                }
            }.onFailure { error ->
                _state.update { current ->
                    current.copy(
                        incomingBusy = false,
                        error = CoreErrors.pairingMessage(error),
                        incomingPairs = current.incomingPairs.filterNot { it.requestId == request.requestId },
                        dialogRequest = if (current.dialogRequest?.requestId == request.requestId) null else current.dialogRequest,
                    )
                }
            }
        }
    }

    fun dismissIncomingDialog() {
        val request = _state.value.dialogRequest ?: return
        _state.update { current ->
            current.copy(
                dialogRequest = null,
                dismissedPairIds = current.dismissedPairIds + request.requestId,
            )
        }
    }

    fun reviewIncoming(requestId: String) {
        val request = _state.value.incomingPairs.firstOrNull { it.requestId == requestId } ?: return
        _state.update {
            it.copy(
                dialogRequest = request,
                dismissedPairIds = it.dismissedPairIds - requestId,
            )
        }
    }

    fun attachDetail(nodeId: String) {
        val current = _state.value
        if (current.detailNodeId == nodeId) return
        _state.update {
            it.copy(
                detailNodeId = nodeId,
                detailBusy = false,
                detailGrantsBusy = false,
                detailError = null,
                detailMessage = null,
                showUnpairConfirm = false,
                detailUnpaired = false,
            )
        }
        viewModelScope.launch { refreshData(manual = false) }
    }

    fun clearDetailUnpaired() {
        _state.update { it.copy(detailUnpaired = false) }
    }

    fun requestUnpair() {
        if (_state.value.detailDevice == null) return
        _state.update { it.copy(showUnpairConfirm = true, detailError = null) }
    }

    fun dismissUnpairConfirm() {
        if (_state.value.detailBusy) return
        _state.update { it.copy(showUnpairConfirm = false) }
    }

    fun confirmUnpair() {
        val device = _state.value.detailDevice ?: return
        if (_state.value.detailBusy) return
        _state.update { it.copy(detailBusy = true, detailError = null) }
        viewModelScope.launch {
            repository.unpair(device.nodeId).onSuccess {
                _state.update {
                    it.copy(
                        detailBusy = false,
                        showUnpairConfirm = false,
                        detailUnpaired = true,
                        message = "Unpaired ${device.name}.",
                    )
                }
                refreshData(manual = true)
            }.onFailure { error ->
                _state.update {
                    it.copy(
                        detailBusy = false,
                        showUnpairConfirm = false,
                        detailError = CoreErrors.userMessage(error, "Device could not be unpaired."),
                    )
                }
            }
        }
    }

    fun toggleDetailGrant(kind: GrantKind, enabled: Boolean) {
        val device = _state.value.detailDevice ?: return
        if (_state.value.detailGrantsBusy) return
        val updated = when (kind) {
            GrantKind.Send -> device.grants.copy(send = enabled)
            GrantKind.Clipboard -> device.grants.copy(clipboard = enabled)
            GrantKind.Shell -> device.grants.copy(shell = enabled)
        }
        updateGrants(device, updated)
    }

    private fun updateGrants(device: Device, grants: Grants) {
        _state.update { it.copy(detailGrantsBusy = true, detailError = null) }
        viewModelScope.launch {
            repository.setGrants(device.nodeId, grants.send, grants.clipboard, grants.shell)
                .onSuccess {
                    _state.update { current ->
                        current.copy(
                            detailGrantsBusy = false,
                            detailMessage = "Grants updated.",
                        )
                    }
                    refreshData(manual = false)
                }
                .onFailure { error ->
                    _state.update { current ->
                        current.copy(
                            detailGrantsBusy = false,
                            detailError = CoreErrors.userMessage(error, "Grants could not be updated."),
                        )
                    }
                }
        }
    }

    private suspend fun refreshData(manual: Boolean) {
        repository.status().onSuccess { status ->
            _state.update { it.copy(status = status) }
        }.onFailure { error ->
            _state.update { it.copy(error = CoreErrors.userMessage(error, "Could not refresh devices.")) }
        }
        repository.devices(refresh = manual).onSuccess { devices ->
            _state.update { it.copy(devices = devices, loading = false) }
            if (_state.value.error != null && manual) {
                _state.update { it.copy(error = null) }
            }
        }.onFailure { error ->
            _state.update {
                it.copy(
                    loading = false,
                    error = CoreErrors.userMessage(error, "Could not refresh devices."),
                )
            }
        }
        repository.incomingPairs().onSuccess { incoming ->
            val active = incoming.filter { request -> request.expiresAt <= 0L || request.expiresAt > now() }
            _state.update { current ->
                val activeIds = active.map { it.requestId }.toSet()
                val dialog = current.dialogRequest?.takeIf { it.requestId in activeIds }
                    ?: active.firstOrNull { it.requestId !in current.dismissedPairIds }
                current.copy(
                    incomingPairs = active,
                    dialogRequest = dialog,
                    dismissedPairIds = current.dismissedPairIds.intersect(activeIds),
                )
            }
        }
    }
}
