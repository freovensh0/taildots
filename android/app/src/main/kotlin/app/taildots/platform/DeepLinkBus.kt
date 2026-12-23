package app.taildots.platform

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class DeepLinkBus {
    private val _pendingTab = MutableStateFlow<String?>(null)
    val pendingTab: StateFlow<String?> = _pendingTab.asStateFlow()

    fun openTab(tab: String) {
        _pendingTab.value = tab
    }

    fun consume(tab: String) {
        if (_pendingTab.value == tab) _pendingTab.value = null
    }
}
