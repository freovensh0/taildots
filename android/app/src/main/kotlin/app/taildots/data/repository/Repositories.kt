package app.taildots.data.repository

import app.taildots.core.ClipboardInfo
import app.taildots.core.CoreStatus
import app.taildots.core.Device
import app.taildots.core.Grants
import app.taildots.core.InboxItem
import app.taildots.core.IncomingPairRequest
import app.taildots.core.OutboxItem
import app.taildots.core.IncomingShellApproval
import app.taildots.core.PendingClipboard
import app.taildots.core.ShellClientSession
import app.taildots.core.ShellFrame
import app.taildots.core.ShellSessionInfo
import kotlinx.coroutines.flow.Flow

data class AppSettings(
    val serviceEnabled: Boolean = true,
    val notificationsEnabled: Boolean = true,
    val loggedIn: Boolean = false,
    val deviceName: String = "",
    val sendDraft: String = "",
)

interface SettingsRepository {
    val settings: Flow<AppSettings>
    suspend fun current(): AppSettings
    suspend fun ensureDefaults(defaultDeviceName: String)
    suspend fun setServiceEnabled(enabled: Boolean)
    suspend fun setNotificationsEnabled(enabled: Boolean)
    suspend fun setLoggedIn(value: Boolean)
    suspend fun setDeviceName(name: String)
    suspend fun setSendDraft(text: String)
}

interface TailnetRepository {
    val devices: Flow<List<Device>>
    val inbox: Flow<List<InboxItem>>

    suspend fun status(): Result<CoreStatus>
    suspend fun login(authKey: String): Result<CoreStatus>
    suspend fun rename(name: String): Result<CoreStatus>
    suspend fun devices(refresh: Boolean): Result<List<Device>>
    suspend fun pair(target: String): Result<Device>
    suspend fun unpair(target: String): Result<Unit>
    suspend fun grants(target: String): Result<Grants>
    suspend fun setGrants(target: String, send: Boolean, clipboard: Boolean, shell: Boolean): Result<Device>
    suspend fun incomingPairs(): Result<List<IncomingPairRequest>>
    suspend fun approvePair(requestId: String, send: Boolean, clipboard: Boolean, shell: Boolean): Result<Device>
    suspend fun denyPair(requestId: String): Result<Unit>
    suspend fun sendText(targets: List<String>, text: String): Result<List<OutboxItem>>
    suspend fun sendFile(targets: List<String>, path: String, name: String, mime: String): Result<List<OutboxItem>>
    suspend fun outbox(): Result<List<OutboxItem>>
    suspend fun cancelOutbox(id: String): Result<Unit>
    suspend fun retryOutbox(id: String): Result<Unit>
    suspend fun inbox(): Result<List<InboxItem>>
    suspend fun inboxShow(id: String): Result<InboxItem>
    suspend fun inboxCopy(id: String): Result<Unit>
    suspend fun inboxDelete(id: String): Result<Unit>
    suspend fun clipboardInfo(): Result<ClipboardInfo>
    suspend fun setClipboardMaster(enabled: Boolean): Result<ClipboardInfo>
    suspend fun setClipboardDevice(device: String, enabled: Boolean): Result<ClipboardInfo>
    suspend fun localClipboardChanged(text: String): Result<Unit>
    suspend fun pendingClipboard(): Result<PendingClipboard>
    suspend fun clearPendingClipboard()
    suspend fun setClipboardForeground(foreground: Boolean)
    suspend fun takeClipboardWrite(): String

    suspend fun incomingShellApprovals(): Result<List<IncomingShellApproval>>
    suspend fun approveShell(requestId: String, trust: Boolean): Result<Unit>
    suspend fun denyShell(requestId: String): Result<Unit>
    suspend fun shellSessions(): Result<List<ShellSessionInfo>>
    suspend fun closeShellSession(sessionId: String): Result<Unit>
    suspend fun shellClientSessions(): Result<List<ShellClientSession>>
    suspend fun openShell(target: String, kind: String, cols: Int, rows: Int, argv: List<String> = emptyList()): Result<ShellClientSession>
    suspend fun attachShellExisting(target: String, sessionId: String, cols: Int, rows: Int): Result<ShellClientSession>
    suspend fun shellClientStatus(localId: String): Result<ShellClientSession>
    suspend fun waitShellApproval(localId: String): Result<ShellClientSession>
    suspend fun attachShell(localId: String): Result<Unit>
    suspend fun readShellFrame(localId: String, waitMs: Int): Result<ShellFrame>
    suspend fun writeShell(localId: String, kind: Int, data: ByteArray): Result<Unit>
    suspend fun resizeShell(localId: String, cols: Int, rows: Int): Result<Unit>
    suspend fun detachShell(localId: String): Result<Unit>
    suspend fun cancelShell(localId: String): Result<Unit>
}
