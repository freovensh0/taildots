package app.taildots.presentation.send

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.taildots.core.Attachment
import app.taildots.core.CoreErrors
import app.taildots.core.Device
import app.taildots.core.OutboxItem
import app.taildots.core.SendValidation
import app.taildots.data.repository.SettingsRepository
import app.taildots.data.repository.TailnetRepository
import app.taildots.platform.FileImporter
import app.taildots.platform.SharePayloadStore
import android.net.Uri
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class SendUiState(
    val text: String = "",
    val attachment: Attachment? = null,
    val importing: Boolean = false,
    val devices: List<Device> = emptyList(),
    val selectedIds: Set<String> = emptySet(),
    val outbox: List<OutboxItem> = emptyList(),
    val sending: Boolean = false,
    val busyOutboxIds: Set<String> = emptySet(),
    val loading: Boolean = true,
    val error: String? = null,
    val message: String? = null,
    val draftLoaded: Boolean = false,
) {
    val targets: List<Device>
        get() = devices.filter { it.paired && !it.self && it.grants.send }

    val activeSelectedIds: Set<String>
        get() = selectedIds.intersect(targets.map { it.nodeId }.toSet())

    val canSend: Boolean
        get() = !sending && !importing && targets.any { it.nodeId in selectedIds }

    val sendingLabel: String
        get() = if (attachment != null) "Send file" else "Send"
}

class SendViewModel(
    private val repository: TailnetRepository,
    private val settingsRepository: SettingsRepository,
    private val fileImporter: FileImporter,
    private val sharePayloadStore: SharePayloadStore,
    private val pollIntervalMs: Long = 1000L,
) : ViewModel() {

    private val _state = MutableStateFlow(SendUiState())
    val state: StateFlow<SendUiState> = _state.asStateFlow()

    private var submitting = false
    private var deviceRefreshTicker = 0

    init {
        _state.update { it.copy(devices = emptyList()) }
        viewModelScope.launch {
            repository.devices.collect { devices ->
                _state.update { current ->
                    val validIds = devices.filter { it.paired && !it.self && it.grants.send }
                        .map { it.nodeId }
                        .toSet()
                    current.copy(
                        devices = devices,
                        selectedIds = current.selectedIds.intersect(validIds),
                    )
                }
            }
        }
        viewModelScope.launch {
            settingsRepository.settings.collect { settings ->
                _state.update { current ->
                    if (current.draftLoaded && current.text == settings.sendDraft) {
                        current
                    } else if (!current.draftLoaded) {
                        current.copy(text = settings.sendDraft, draftLoaded = true)
                    } else if (current.text.isEmpty() && settings.sendDraft.isNotEmpty()) {
                        current.copy(text = settings.sendDraft)
                    } else {
                        current
                    }
                }
            }
        }
        viewModelScope.launch {
            sharePayloadStore.payload.collect { payload ->
                if (payload != null) {
                    applySharedPayload(payload.text, payload.attachment, payload.error)
                    sharePayloadStore.consume()
                }
            }
        }
        viewModelScope.launch {
            refreshAll(refreshDevices = true)
            while (isActive) {
                delay(pollIntervalMs)
                deviceRefreshTicker += 1
                refreshAll(refreshDevices = false)
            }
        }
    }

    fun onTextChange(value: String) {
        _state.update { it.copy(text = value, error = null) }
        viewModelScope.launch { settingsRepository.setSendDraft(value) }
    }

    fun toggleTarget(nodeId: String) {
        val targetIds = _state.value.targets.map { it.nodeId }.toSet()
        if (nodeId !in targetIds) return
        _state.update { current ->
            val next = if (nodeId in current.selectedIds) {
                current.selectedIds - nodeId
            } else {
                current.selectedIds + nodeId
            }
            current.copy(selectedIds = next, error = null)
        }
    }

    fun selectAllTargets() {
        _state.update { current ->
            current.copy(selectedIds = current.targets.map { it.nodeId }.toSet(), error = null)
        }
    }

    fun importFile(uri: Uri) {
        if (_state.value.importing) return
        _state.update { it.copy(importing = true, error = null) }
        viewModelScope.launch {
            val result = fileImporter.import(uri)
            result.onSuccess { attachment ->
                _state.update { it.copy(importing = false, attachment = attachment, error = null) }
            }.onFailure { error ->
                _state.update {
                    it.copy(
                        importing = false,
                        error = error.message ?: "Could not read the selected file.",
                    )
                }
            }
        }
    }

    fun clearAttachment() {
        _state.update { it.copy(attachment = null, error = null) }
    }

    fun applySharedText(text: String?) {
        val clean = text?.takeIf { it.isNotBlank() } ?: return
        _state.update { it.copy(text = clean, error = null) }
        viewModelScope.launch { settingsRepository.setSendDraft(clean) }
    }

    private fun applySharedPayload(text: String?, attachment: Attachment?, error: String?) {
        if (attachment != null) {
            _state.update { it.copy(attachment = attachment, error = null) }
        } else if (!text.isNullOrBlank()) {
            _state.update { it.copy(text = text, error = null) }
            viewModelScope.launch { settingsRepository.setSendDraft(text) }
        } else if (error != null) {
            _state.update { it.copy(error = error) }
        }
    }

    fun send() {
        val current = _state.value
        if (submitting || current.sending || current.importing) return
        val validIds = current.targets.map { it.nodeId }.toSet()
        val validated = SendValidation.check(
            text = current.text,
            attachment = current.attachment,
            selectedIds = current.selectedIds,
            validIds = validIds,
        )
        if (validated.error != null) {
            _state.update { it.copy(error = validated.error) }
            return
        }
        val targets = current.selectedIds.intersect(validIds).toList()
        submitting = true
        _state.update { it.copy(sending = true, error = null, message = null) }
        viewModelScope.launch {
            try {
                val attachment = current.attachment
                val result = if (attachment != null) {
                    repository.sendFile(targets, attachment.path, attachment.name, attachment.mime)
                } else {
                    repository.sendText(targets, current.text)
                }
                result.onSuccess { queued ->
                    _state.update {
                        it.copy(
                            sending = false,
                            text = if (attachment == null) "" else it.text,
                            attachment = if (attachment != null) null else it.attachment,
                            selectedIds = emptySet(),
                            message = "Queued for ${targets.size} ${if (targets.size == 1) "device" else "devices"}.",
                        )
                    }
                    if (attachment == null) {
                        settingsRepository.setSendDraft("")
                    }
                    queued.firstOrNull()?.let { item -> refreshOutbox() }
                }.onFailure { error ->
                    _state.update {
                        it.copy(
                            sending = false,
                            error = CoreErrors.userMessage(error, "Send failed."),
                        )
                    }
                }
            } finally {
                submitting = false
                _state.update { if (it.sending) it.copy(sending = false) else it }
            }
        }
    }

    fun cancelOutbox(id: String) {
        if (id in _state.value.busyOutboxIds) return
        _state.update { it.copy(busyOutboxIds = it.busyOutboxIds + id, error = null) }
        viewModelScope.launch {
            repository.cancelOutbox(id).onSuccess {
                _state.update {
                    it.copy(
                        busyOutboxIds = it.busyOutboxIds - id,
                        message = "Transfer cancelled.",
                    )
                }
                refreshOutbox()
            }.onFailure { error ->
                _state.update {
                    it.copy(
                        busyOutboxIds = it.busyOutboxIds - id,
                        error = CoreErrors.userMessage(error, "Transfer could not be cancelled."),
                    )
                }
            }
        }
    }

    fun retryOutbox(id: String) {
        if (id in _state.value.busyOutboxIds) return
        _state.update { it.copy(busyOutboxIds = it.busyOutboxIds + id, error = null) }
        viewModelScope.launch {
            repository.retryOutbox(id).onSuccess {
                _state.update {
                    it.copy(
                        busyOutboxIds = it.busyOutboxIds - id,
                        message = "Transfer queued again.",
                    )
                }
                refreshOutbox()
            }.onFailure { error ->
                _state.update {
                    it.copy(
                        busyOutboxIds = it.busyOutboxIds - id,
                        error = CoreErrors.userMessage(error, "Transfer could not be retried."),
                    )
                }
            }
        }
    }

    fun refresh() {
        viewModelScope.launch { refreshAll(refreshDevices = true) }
    }

    fun clearError() {
        _state.update { it.copy(error = null) }
    }

    fun dismissMessage() {
        _state.update { it.copy(message = null) }
    }

    private suspend fun refreshAll(refreshDevices: Boolean) {
        if (refreshDevices || deviceRefreshTicker % 4 == 0) {
            repository.devices(refresh = false).onSuccess { devices ->
                _state.update { current ->
                    val validIds = devices.filter { it.paired && !it.self && it.grants.send }
                        .map { it.nodeId }
                        .toSet()
                    current.copy(
                        devices = devices,
                        selectedIds = current.selectedIds.intersect(validIds),
                        loading = false,
                    )
                }
            }.onFailure {
                _state.update { it.copy(loading = false) }
            }
        }
        refreshOutbox()
    }

    private suspend fun refreshOutbox() {
        repository.outbox().onSuccess { items ->
            _state.update { it.copy(outbox = items, loading = false) }
        }
    }
}
