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

    private val _pendingProfile = MutableStateFlow<String?>(null)
    val pendingProfile: StateFlow<String?> = _pendingProfile.asStateFlow()

    private val _pendingVpnRoutes = MutableStateFlow(false)
    val pendingVpnRoutes: StateFlow<Boolean> = _pendingVpnRoutes.asStateFlow()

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

    fun openProfile(profileId: String?) {
        _pendingProfile.value = profileId
        _pendingTab.value = "vpn"
    }

    fun consumeProfile(profileId: String?) {
        if (_pendingProfile.value == profileId) _pendingProfile.value = null
    }

    fun openVpnRoutes() {
        _pendingVpnRoutes.value = true
        _pendingTab.value = "vpn"
    }

    fun consumeVpnRoutes() {
        _pendingVpnRoutes.value = false
    }
}
