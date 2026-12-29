package app.taildots.vpn

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class VpnPhase {
    Off,
    Connecting,
    On,
    Paused,
    Blocked,
    Error,
}

data class VpnState(
    val phase: VpnPhase = VpnPhase.Off,
    val error: String? = null,
    val detail: String? = null,
    val alwaysOn: Boolean = false,
    val lockdown: Boolean = false,
    val pauseUntil: Long? = null,
    val pauseApprox: Boolean = false,
    val applying: Boolean = false,
)

class VpnStateStore {
    private val _state = MutableStateFlow(VpnState())
    val state: StateFlow<VpnState> = _state.asStateFlow()

    fun set(value: VpnState) {
        _state.value = value
    }

    fun update(transform: (VpnState) -> VpnState) {
        _state.value = transform(_state.value)
    }
}