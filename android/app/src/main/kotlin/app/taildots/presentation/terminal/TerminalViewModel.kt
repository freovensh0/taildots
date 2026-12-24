package app.taildots.presentation.terminal

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.taildots.core.CoreErrors
import app.taildots.core.Device
import app.taildots.core.IncomingShellApproval
import app.taildots.core.ShellClientSession
import app.taildots.core.ShellFrame
import app.taildots.core.ShellSessionInfo
import app.taildots.data.repository.TailnetRepository
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class TerminalUiState(
    val status: String? = null,
    val deviceName: String? = null,
    val devices: List<Device> = emptyList(),
    val approvals: List<IncomingShellApproval> = emptyList(),
    val dialogApproval: IncomingShellApproval? = null,
    val approvalBusy: Boolean = false,
    val sessions: List<ShellSessionInfo> = emptyList(),
    val activeLocalId: String? = null,
    val activeSessionId: String? = null,
    val activeDevice: String? = null,
    val activeDeviceId: String? = null,
    val connection: String = "idle",
    val terminalLines: List<TerminalLine> = emptyList(),
    val exitCode: Int? = null,
    val error: String? = null,
    val message: String? = null,
    val ctrlArmed: Boolean = false,
    val loading: Boolean = true,
    val refreshing: Boolean = false,
) {
    val shellDevices: List<Device>
        get() = devices.filter { it.paired && !it.self && it.grants.shell }
}

class TerminalViewModel(
    private val repository: TailnetRepository,
    private val pollIntervalMs: Long = 2500L,
) : ViewModel() {

    private val _state = MutableStateFlow(TerminalUiState())
    val state: StateFlow<TerminalUiState> = _state.asStateFlow()

    private val parser = AnsiParser()
    private var readJob: Job? = null
    private var lastDismissedApprovals = emptySet<String>()

    init {
        viewModelScope.launch {
            repository.devices.collect { devices ->
                _state.update { it.copy(devices = devices) }
            }
        }
        viewModelScope.launch {
            refresh(manual = false)
            while (isActive) {
                delay(pollIntervalMs)
                refresh(manual = false)
            }
        }
    }

    fun refresh(manual: Boolean = false) {
        if (manual && _state.value.refreshing) return
        if (manual) _state.update { it.copy(refreshing = true, error = null) }
        viewModelScope.launch {
            repository.status().onSuccess { status ->
                _state.update { it.copy(status = status.state, deviceName = status.deviceName, loading = false) }
            }
            repository.devices(false).onSuccess { devices ->
                _state.update { it.copy(devices = devices) }
            }
            repository.incomingShellApprovals().onSuccess { approvals ->
                val current = _state.value
                val active = current.dialogApproval
                val stillActive = approvals.firstOrNull { it.approvalId == active?.approvalId }
                val nextDialog = stillActive ?: approvals.firstOrNull { it.approvalId !in lastDismissedApprovals }
                _state.update {
                    it.copy(
                        approvals = approvals,
                        dialogApproval = nextDialog,
                        loading = false,
                    )
                }
            }
            repository.shellSessions().onSuccess { sessions ->
                _state.update { it.copy(sessions = sessions) }
            }
            if (manual) _state.update { it.copy(refreshing = false) }
        }
    }

    fun dismissApprovalDialog() {
        val current = _state.value.dialogApproval ?: return
        lastDismissedApprovals = lastDismissedApprovals + current.approvalId
        _state.update { it.copy(dialogApproval = null) }
    }

    fun reviewApproval(approval: IncomingShellApproval) {
        lastDismissedApprovals = lastDismissedApprovals - approval.approvalId
        _state.update { it.copy(dialogApproval = approval) }
    }

    fun approveApproval(requestId: String, trust: Boolean) {
        if (_state.value.approvalBusy) return
        _state.update { it.copy(approvalBusy = true, error = null) }
        viewModelScope.launch {
            repository.approveShell(requestId, trust).onSuccess {
                lastDismissedApprovals = lastDismissedApprovals + requestId
                _state.update { current ->
                    current.copy(
                        approvalBusy = false,
                        dialogApproval = current.dialogApproval?.takeUnless { it.approvalId == requestId },
                        approvals = current.approvals.filterNot { it.approvalId == requestId },
                        message = "Shell request approved. This device will not ask again until shell access is revoked.",
                    )
                }
                refresh(manual = true)
            }.onFailure { error ->
                _state.update {
                    it.copy(
                        approvalBusy = false,
                        error = CoreErrors.userMessage(error, "Shell request could not be approved."),
                    )
                }
            }
        }
    }

    fun denyApproval(requestId: String) {
        if (_state.value.approvalBusy) return
        _state.update { it.copy(approvalBusy = true, error = null) }
        viewModelScope.launch {
            repository.denyShell(requestId).onSuccess {
                lastDismissedApprovals = lastDismissedApprovals + requestId
                _state.update { current ->
                    current.copy(
                        approvalBusy = false,
                        dialogApproval = current.dialogApproval?.takeUnless { it.approvalId == requestId },
                        approvals = current.approvals.filterNot { it.approvalId == requestId },
                        message = "Shell request denied.",
                    )
                }
            }.onFailure { error ->
                _state.update {
                    it.copy(
                        approvalBusy = false,
                        error = CoreErrors.userMessage(error, "Shell request could not be denied."),
                    )
                }
            }
        }
    }

    fun closeSession(sessionId: String) {
        viewModelScope.launch {
            repository.closeShellSession(sessionId).onSuccess {
                _state.update { current ->
                    current.copy(
                        sessions = current.sessions.filterNot { it.sessionId == sessionId },
                        message = "Session closed.",
                    )
                }
            }.onFailure { error ->
                _state.update { it.copy(error = CoreErrors.userMessage(error, "Session could not be closed.")) }
            }
        }
    }

    fun openDevice(deviceId: String, cols: Int = 100, rows: Int = 28) {
        if (_state.value.activeLocalId != null && _state.value.connection in listOf("connecting", "attached", "waiting")) return
        val device = _state.value.shellDevices.firstOrNull { it.nodeId == deviceId }
        if (device == null) {
            _state.update { it.copy(error = "Shell access is not granted for this device.") }
            return
        }
        startOpen(device, attachSessionId = null, cols = cols, rows = rows)
    }

    fun reconnect(cols: Int = 100, rows: Int = 28) {
        val deviceId = _state.value.activeDeviceId ?: return
        val sessionId = _state.value.activeSessionId ?: return
        val device = _state.value.shellDevices.firstOrNull { it.nodeId == deviceId }
        if (device == null) {
            _state.update { it.copy(error = "Shell access is not granted for this device.") }
            return
        }
        startOpen(device, attachSessionId = sessionId, cols = cols, rows = rows)
    }

    private fun startOpen(device: Device, attachSessionId: String?, cols: Int, rows: Int) {
        stopReader()
        parser.clear()
        _state.update {
            it.copy(
                activeDevice = device.name,
                activeDeviceId = device.nodeId,
                activeSessionId = attachSessionId,
                activeLocalId = null,
                connection = "connecting",
                terminalLines = parser.lines(),
                exitCode = null,
                error = null,
                message = null,
            )
        }
        viewModelScope.launch {
            val opened = if (attachSessionId != null) {
                repository.attachShellExisting(device.nodeId, attachSessionId, cols, rows)
            } else {
                repository.openShell(device.nodeId, "session", cols, rows)
            }
            opened.onSuccess { session -> awaitApproval(session, device, cols, rows) }
                .onFailure { error -> fail(error.message ?: "Shell session could not start.") }
        }
    }

    private suspend fun awaitApproval(session: ShellClientSession, device: Device, cols: Int, rows: Int) {
        _state.update { it.copy(activeLocalId = session.localId, connection = "waiting") }
        val approved = if (session.approved) {
            session
        } else {
            var result: ShellClientSession = session
            repository.waitShellApproval(session.localId).onFailure { error ->
                fail(CoreErrors.userMessage(error, "Shell request was not approved."))
                return
            }.onSuccess { result = it }
            result
        }
        repository.attachShell(session.localId).onFailure { error ->
            repository.cancelShell(session.localId)
            fail(CoreErrors.userMessage(error, "Could not attach to the shell session."))
            return
        }
        _state.update {
            it.copy(
                connection = "attached",
                activeSessionId = approved.sessionId.ifBlank { session.sessionId }.ifBlank { it.activeSessionId },
                message = null,
            )
        }
        repository.resizeShell(session.localId, cols, rows)
        startReader(session.localId)
    }

    private fun startReader(localId: String) {
        stopReader()
        readJob = viewModelScope.launch {
            while (isActive) {
                val result = repository.readShellFrame(localId, 150)
                val frame = result.getOrNull()
                if (frame == null) {
                    if (result.exceptionOrNull() != null) {
                        _state.update {
                            it.copy(
                                connection = "detached",
                                message = "Connection lost. Reconnect to continue.",
                            )
                        }
                        return@launch
                    }
                    delay(20)
                    continue
                }
                if (frame.isTimeout) {
                    delay(20)
                    continue
                }
                when (frame.type) {
                    ShellFrame.STDOUT, ShellFrame.STDERR -> {
                        parser.feed(frame.data)
                        _state.update { it.copy(terminalLines = parser.lines()) }
                    }
                    ShellFrame.EXIT -> {
                        val exit = runCatching { CoreJsonAccess.parseExit(frame.data) }.getOrNull()
                        _state.update {
                            it.copy(
                                connection = "exited",
                                exitCode = exit?.exitCode ?: 0,
                                message = exit?.error?.takeIf { msg -> msg.isNotBlank() } ?: "Session ended.",
                            )
                        }
                        return@launch
                    }
                    ShellFrame.ERROR -> {
                        val err = runCatching { CoreJsonAccess.parseError(frame.data) }.getOrNull()
                        fail(err?.message?.ifBlank { "Shell error." } ?: "Shell error.")
                        return@launch
                    }
                }
            }
        }
    }

    private fun stopReader() {
        readJob?.cancel()
        readJob = null
    }

    fun sendInput(text: String, key: TerminalKey = TerminalKey.Text) {
        val localId = _state.value.activeLocalId ?: return
        if (_state.value.connection != "attached") return
        viewModelScope.launch {
            val data = when (key) {
                TerminalKey.Text -> text.encodeToByteArray()
                TerminalKey.Escape -> byteArrayOf(0x1b)
                TerminalKey.Tab -> byteArrayOf(0x09)
                TerminalKey.Enter -> byteArrayOf(0x0d)
                TerminalKey.Backspace -> byteArrayOf(0x7f)
                TerminalKey.ArrowUp -> "\u001b[A".encodeToByteArray()
                TerminalKey.ArrowDown -> "\u001b[B".encodeToByteArray()
                TerminalKey.ArrowRight -> "\u001b[C".encodeToByteArray()
                TerminalKey.ArrowLeft -> "\u001b[D".encodeToByteArray()
                TerminalKey.CtrlC -> byteArrayOf(0x03)
                TerminalKey.CtrlD -> byteArrayOf(0x04)
                TerminalKey.CtrlL -> byteArrayOf(0x0c)
                TerminalKey.CtrlZ -> byteArrayOf(0x1a)
            }
            repository.writeShell(localId, ShellFrame.STDIN, data)
        }
    }

    fun sendCtrl(character: Char) {
        val localId = _state.value.activeLocalId ?: return
        val ctrl = (character.uppercaseChar().code and 0x1f).toByte()
        viewModelScope.launch {
            repository.writeShell(localId, ShellFrame.STDIN, byteArrayOf(ctrl))
        }
    }

    fun resize(cols: Int, rows: Int) {
        if (cols <= 0 || rows <= 0) return
        val localId = _state.value.activeLocalId ?: return
        viewModelScope.launch { repository.resizeShell(localId, cols, rows) }
    }

    fun disconnect() {
        val localId = _state.value.activeLocalId ?: return
        stopReader()
        viewModelScope.launch {
            repository.detachShell(localId)
            _state.update { it.copy(connection = "detached", message = "Disconnected. Session stays open on the remote device.") }
        }
    }

    fun closeActive() {
        val localId = _state.value.activeLocalId
        stopReader()
        viewModelScope.launch {
            if (localId != null) repository.cancelShell(localId)
            _state.update {
                it.copy(
                    activeLocalId = null,
                    activeSessionId = null,
                    activeDevice = null,
                    activeDeviceId = null,
                    connection = "idle",
                    terminalLines = emptyList(),
                    exitCode = null,
                    error = null,
                    message = null,
                )
            }
            parser.clear()
            refresh(manual = true)
        }
    }

    fun clearError() {
        _state.update { it.copy(error = null) }
    }

    fun dismissMessage() {
        _state.update { it.copy(message = null) }
    }

    private suspend fun fail(message: String) {
        stopReader()
        val localId = _state.value.activeLocalId
        if (localId != null) runCatching { repository.cancelShell(localId) }
        _state.update {
            it.copy(
                connection = "error",
                error = message,
                activeLocalId = null,
            )
        }
    }

    override fun onCleared() {
        stopReader()
        super.onCleared()
    }
}

enum class TerminalKey {
    Text,
    Escape,
    Tab,
    Enter,
    Backspace,
    ArrowUp,
    ArrowDown,
    ArrowLeft,
    ArrowRight,
    CtrlC,
    CtrlD,
    CtrlL,
    CtrlZ,
}

internal object CoreJsonAccess {
    fun parseExit(data: ByteArray) = app.taildots.core.CoreJson.parseShellExit(data)
    fun parseError(data: ByteArray) = app.taildots.core.CoreJson.parseShellError(data)
}
