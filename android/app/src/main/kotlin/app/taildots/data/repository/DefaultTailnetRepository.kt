package app.taildots.data.repository

import app.taildots.core.ClipboardInfo
import app.taildots.core.CoreBridge
import app.taildots.core.CoreBridgeProvider
import app.taildots.core.CoreErrorKind
import app.taildots.core.CoreErrors
import app.taildots.core.CoreFailure
import app.taildots.core.CoreJson
import app.taildots.core.CoreStatus
import app.taildots.core.Device
import app.taildots.core.IncomingShellApproval
import app.taildots.core.ShellClientSession
import app.taildots.core.ShellFrame
import app.taildots.core.ShellSessionInfo
import app.taildots.core.Grants
import app.taildots.core.InboxItem
import app.taildots.core.IncomingPairRequest
import app.taildots.core.OutboxItem
import app.taildots.core.PendingClipboard
import app.taildots.data.local.DeviceDao
import app.taildots.data.local.InboxDao
import app.taildots.data.local.toDomain
import app.taildots.data.local.toEntity
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

class DefaultTailnetRepository(
    private val provider: CoreBridgeProvider,
    private val deviceDao: DeviceDao,
    private val inboxDao: InboxDao,
    private val ioDispatcher: CoroutineDispatcher,
) : TailnetRepository {

    override val devices: Flow<List<Device>> =
        deviceDao.observeAll().map { rows -> rows.map { it.toDomain() } }

    override val inbox: Flow<List<InboxItem>> =
        inboxDao.observeAll().map { rows -> rows.map { it.toDomain() } }

    override suspend fun status(): Result<CoreStatus> =
        call { bridge -> CoreJson.parseStatus(bridge.statusJSON()) }

    override suspend fun login(authKey: String): Result<CoreStatus> =
        call { bridge -> CoreJson.parseStatus(bridge.loginJSON(authKey)) }

    override suspend fun rename(name: String): Result<CoreStatus> =
        call { bridge -> CoreJson.parseStatus(bridge.renameJSON(name)) }

    override suspend fun devices(refresh: Boolean): Result<List<Device>> =
        call { bridge -> CoreJson.parseDevices(bridge.devicesJSON(refresh)) }
            .also { result -> result.onSuccess { cacheDevices(it) } }

    override suspend fun pair(target: String): Result<Device> =
        call { bridge -> CoreJson.parseDevice(bridge.pairJSON(target)) }
            .also { result -> result.onSuccess { cacheDevice(it) } }

    override suspend fun unpair(target: String): Result<Unit> =
        call { bridge -> bridge.unpair(target) }.also { result ->
            result.onSuccess { withContext(ioDispatcher) { deviceDao.delete(target) } }
        }

    override suspend fun grants(target: String): Result<Grants> =
        call { bridge -> CoreJson.parseGrants(bridge.grantsJSON(target)) }

    override suspend fun setGrants(target: String, send: Boolean, clipboard: Boolean, shell: Boolean): Result<Device> =
        call { bridge -> CoreJson.parseDevice(bridge.setGrantsJSON(target, send, clipboard, shell)) }
            .also { result -> result.onSuccess { cacheDevice(it) } }

    override suspend fun incomingPairs(): Result<List<IncomingPairRequest>> =
        call { bridge -> CoreJson.parseIncomingPairs(bridge.incomingPairsJSON()) }

    override suspend fun approvePair(
        requestId: String,
        send: Boolean,
        clipboard: Boolean,
        shell: Boolean,
    ): Result<Device> =
        call { bridge -> CoreJson.parseDevice(bridge.approvePairJSON(requestId, send, clipboard, shell)) }
            .also { result -> result.onSuccess { cacheDevice(it) } }

    override suspend fun denyPair(requestId: String): Result<Unit> =
        call { bridge -> bridge.denyPair(requestId) }

    override suspend fun sendText(targets: List<String>, text: String): Result<List<OutboxItem>> =
        call { bridge -> CoreJson.parseOutbox(bridge.sendTextJSON(CoreJson.encodeTargets(targets), text)) }

    override suspend fun sendFile(
        targets: List<String>,
        path: String,
        name: String,
        mime: String,
    ): Result<List<OutboxItem>> =
        call { bridge -> CoreJson.parseOutbox(bridge.sendFileJSON(CoreJson.encodeTargets(targets), path, name, mime)) }

    override suspend fun outbox(): Result<List<OutboxItem>> =
        call { bridge -> CoreJson.parseOutbox(bridge.outboxJSON()) }

    override suspend fun cancelOutbox(id: String): Result<Unit> =
        call { bridge -> bridge.cancelOutbox(id) }

    override suspend fun retryOutbox(id: String): Result<Unit> =
        call { bridge -> bridge.retryOutbox(id) }

    override suspend fun inbox(): Result<List<InboxItem>> =
        call { bridge -> CoreJson.parseInbox(bridge.inboxJSON()) }
            .also { result -> result.onSuccess { cacheInbox(it) } }

    override suspend fun inboxShow(id: String): Result<InboxItem> =
        call { bridge -> CoreJson.parseInboxItem(bridge.inboxShowJSON(id)) }

    override suspend fun inboxCopy(id: String): Result<Unit> =
        call { bridge -> bridge.inboxCopy(id) }

    override suspend fun inboxDelete(id: String): Result<Unit> =
        call { bridge -> bridge.inboxDelete(id) }.also { result ->
            result.onSuccess { withContext(ioDispatcher) { inboxDao.delete(id) } }
        }

    override suspend fun clipboardInfo(): Result<ClipboardInfo> =
        call { bridge -> CoreJson.parseClipboardInfo(bridge.clipboardJSON()) }

    override suspend fun setClipboardMaster(enabled: Boolean): Result<ClipboardInfo> =
        call { bridge -> CoreJson.parseClipboardInfo(bridge.setClipboardMaster(enabled)) }

    override suspend fun setClipboardDevice(device: String, enabled: Boolean): Result<ClipboardInfo> =
        call { bridge -> CoreJson.parseClipboardInfo(bridge.setClipboardDevice(device, enabled)) }

    override suspend fun localClipboardChanged(text: String): Result<Unit> =
        call { bridge -> bridge.localClipboardChanged(text) }

    override suspend fun pendingClipboard(): Result<PendingClipboard> =
        call { bridge -> CoreJson.parsePendingClipboard(bridge.pendingClipboardJSON()) }

    override suspend fun clearPendingClipboard() {
        withContext(ioDispatcher) { provider.current()?.clearPendingClipboard() }
    }

    override suspend fun setClipboardForeground(foreground: Boolean) {
        withContext(ioDispatcher) { provider.current()?.setClipboardForeground(foreground) }
    }

    override suspend fun takeClipboardWrite(): String =
        withContext(ioDispatcher) { provider.current()?.takeClipboardWrite().orEmpty() }

    override suspend fun incomingShellApprovals(): Result<List<IncomingShellApproval>> =
        call { bridge -> CoreJson.parseShellApprovals(bridge.incomingShellApprovalsJSON()) }

    override suspend fun approveShell(requestId: String, trust: Boolean): Result<Unit> =
        call { bridge -> bridge.approveShellJSON(requestId, trust) }

    override suspend fun denyShell(requestId: String): Result<Unit> =
        call { bridge -> bridge.denyShell(requestId) }

    override suspend fun shellSessions(): Result<List<ShellSessionInfo>> =
        call { bridge -> CoreJson.parseShellSessions(bridge.shellSessionsJSON()) }

    override suspend fun closeShellSession(sessionId: String): Result<Unit> =
        call { bridge -> bridge.closeShellSession(sessionId) }

    override suspend fun shellClientSessions(): Result<List<ShellClientSession>> =
        call { bridge -> CoreJson.parseShellClientSessions(bridge.shellClientSessionsJSON()) }

    override suspend fun openShell(
        target: String,
        kind: String,
        cols: Int,
        rows: Int,
        argv: List<String>,
    ): Result<ShellClientSession> =
        call { bridge ->
            CoreJson.parseShellClientSession(
                bridge.openShellJSON(target, kind, "", cols.toLong(), rows.toLong(), CoreJson.encodeArgv(argv)),
            )
        }

    override suspend fun attachShellExisting(
        target: String,
        sessionId: String,
        cols: Int,
        rows: Int,
    ): Result<ShellClientSession> =
        call { bridge -> CoreJson.parseShellClientSession(bridge.attachShellExistingJSON(target, sessionId, cols.toLong(), rows.toLong())) }

    override suspend fun shellClientStatus(localId: String): Result<ShellClientSession> =
        call { bridge -> CoreJson.parseShellClientSession(bridge.shellClientStatusJSON(localId)) }

    override suspend fun waitShellApproval(localId: String): Result<ShellClientSession> =
        call { bridge -> CoreJson.parseShellClientSession(bridge.waitShellApprovalJSON(localId)) }

    override suspend fun attachShell(localId: String): Result<Unit> =
        call { bridge -> bridge.attachShellJSON(localId) }

    override suspend fun readShellFrame(localId: String, waitMs: Int): Result<ShellFrame> =
        call { bridge -> CoreJson.parseShellFrame(bridge.readShellFrameJSON(localId, waitMs.toLong())) }

    override suspend fun writeShell(localId: String, kind: Int, data: ByteArray): Result<Unit> =
        call { bridge -> bridge.writeShell(localId, kind.toLong(), CoreJson.encodeShellData(data)) }

    override suspend fun resizeShell(localId: String, cols: Int, rows: Int): Result<Unit> =
        call { bridge -> bridge.resizeShell(localId, cols.toLong(), rows.toLong()) }

    override suspend fun detachShell(localId: String): Result<Unit> =
        call { bridge -> bridge.detachShell(localId) }

    override suspend fun cancelShell(localId: String): Result<Unit> =
        call { bridge -> bridge.cancelShell(localId) }

    private suspend fun cacheDevices(items: List<Device>) {
        withContext(ioDispatcher) { deviceDao.replaceAll(items.map { it.toEntity() }) }
    }

    private suspend fun cacheDevice(item: Device) {
        withContext(ioDispatcher) { deviceDao.upsertAll(listOf(item.toEntity())) }
    }

    private suspend fun cacheInbox(items: List<InboxItem>) {
        withContext(ioDispatcher) { inboxDao.replaceAll(items.map { it.toEntity() }) }
    }

    private suspend fun <T> call(block: (CoreBridge) -> T): Result<T> = withContext(ioDispatcher) {
        val bridge = provider.current()
        if (bridge == null) {
            return@withContext Result.failure(
                CoreFailure(CoreErrorKind.Unavailable, "tailnet core is not running"),
            )
        }
        runCatching { block(bridge) }.fold(
            onSuccess = { Result.success(it) },
            onFailure = { error -> Result.failure(normalize(error)) },
        )
    }

    private fun normalize(error: Throwable): Throwable {
        if (error is CoreFailure) return error
        val kind = CoreErrors.classify(error)
        val detail = error.message?.trim().orEmpty().ifEmpty { "taildots core error" }
        return CoreFailure(kind, detail)
    }
}
