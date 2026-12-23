package app.taildots.platform

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class ShellDecision(
    val requestId: String,
    val approve: Boolean,
)

class DeepLinkBus {
    private val _pendingTab = MutableStateFlow<String?>(null)
    val pendingTab: StateFlow<String?> = _pendingTab.asStateFlow()

    private val _pendingShell = MutableStateFlow<ShellDecision?>(null)
    val pendingShell: StateFlow<ShellDecision?> = _pendingShell.asStateFlow()

    fun openTab(tab: String) {
        _pendingTab.value = tab
    }

    fun consume(tab: String) {
        if (_pendingTab.value == tab) _pendingTab.value = null
    }

    fun shellDecision(requestId: String, approve: Boolean) {
        _pendingShell.value = ShellDecision(requestId, approve)
    }

    fun consumeShell(requestId: String) {
        if (_pendingShell.value?.requestId == requestId) _pendingShell.value = null
    }
}
