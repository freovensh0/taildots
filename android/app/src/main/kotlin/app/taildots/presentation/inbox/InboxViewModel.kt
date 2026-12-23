package app.taildots.presentation.inbox

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.taildots.core.CoreErrors
import app.taildots.core.InboxItem
import app.taildots.data.repository.TailnetRepository
import app.taildots.platform.ItemLauncher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

enum class InboxSegment(val label: String) {
    Received("Received"),
    Sent("Sent"),
}

data class InboxUiState(
    val segment: InboxSegment = InboxSegment.Received,
    val items: List<InboxItem> = emptyList(),
    val loading: Boolean = true,
    val refreshing: Boolean = false,
    val error: String? = null,
    val message: String? = null,
    val busyIds: Set<String> = emptySet(),
) {
    val visibleItems: List<InboxItem>
        get() = items.filter { if (segment == InboxSegment.Received) it.isReceived else !it.isReceived }

    val receivedCount: Int get() = items.count { it.isReceived }
    val sentCount: Int get() = items.count { !it.isReceived }
}

class InboxViewModel(
    private val repository: TailnetRepository,
    private val launcher: ItemLauncher,
    private val pollIntervalMs: Long = 2000L,
) : ViewModel() {

    private val _state = MutableStateFlow(InboxUiState())
    val state: StateFlow<InboxUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            repository.inbox.collect { items ->
                _state.update { current ->
                    current.copy(
                        items = items,
                        loading = if (current.items.isEmpty() && items.isNotEmpty()) false else current.loading,
                    )
                }
            }
        }
        viewModelScope.launch {
            refreshInternal(userInitiated = false)
            while (isActive) {
                delay(pollIntervalMs)
                refreshInternal(userInitiated = false)
            }
        }
    }

    fun selectSegment(segment: InboxSegment) {
        _state.update { it.copy(segment = segment) }
    }

    fun refresh() {
        if (_state.value.refreshing) return
        viewModelScope.launch {
            _state.update { it.copy(refreshing = true, error = null) }
            refreshInternal(userInitiated = true)
            _state.update { it.copy(refreshing = false) }
        }
    }

    fun copyText(item: InboxItem) {
        if (!item.isText) return
        if (item.id in _state.value.busyIds) return
        _state.update { it.copy(busyIds = it.busyIds + item.id, error = null, message = null) }
        viewModelScope.launch {
            repository.inboxCopy(item.id).onSuccess {
                _state.update {
                    it.copy(
                        busyIds = it.busyIds - item.id,
                        message = "Text copied to clipboard.",
                    )
                }
            }.onFailure { error ->
                _state.update {
                    it.copy(
                        busyIds = it.busyIds - item.id,
                        error = CoreErrors.inboxActionMessage(error),
                    )
                }
            }
        }
    }

    fun openItem(item: InboxItem) {
        if (item.isText) return
        launcher.open(item).onFailure { error ->
            _state.update { it.copy(error = error.message ?: "File could not be opened.") }
        }
    }

    fun shareItem(item: InboxItem) {
        if (item.isText) return
        launcher.share(item).onFailure { error ->
            _state.update { it.copy(error = error.message ?: "File could not be shared.") }
        }
    }

    fun deleteItem(item: InboxItem) {
        if (item.id in _state.value.busyIds) return
        _state.update { it.copy(busyIds = it.busyIds + item.id, error = null, message = null) }
        viewModelScope.launch {
            repository.inboxDelete(item.id).onSuccess {
                _state.update {
                    it.copy(
                        busyIds = it.busyIds - item.id,
                        message = "Item deleted.",
                    )
                }
            }.onFailure { error ->
                _state.update {
                    it.copy(
                        busyIds = it.busyIds - item.id,
                        error = CoreErrors.inboxActionMessage(error),
                    )
                }
            }
        }
    }

    fun clearError() {
        _state.update { it.copy(error = null) }
    }

    fun dismissMessage() {
        _state.update { it.copy(message = null) }
    }

    private suspend fun refreshInternal(userInitiated: Boolean) {
        repository.inbox().onSuccess { items ->
            _state.update { current ->
                current.copy(
                    items = items,
                    loading = false,
                    error = null,
                )
            }
        }.onFailure { error ->
            _state.update { current ->
                val message = CoreErrors.userMessage(error, "Could not load the inbox.")
                current.copy(
                    loading = false,
                    error = if (current.items.isEmpty() || userInitiated) message else current.error,
                )
            }
        }
    }
}
