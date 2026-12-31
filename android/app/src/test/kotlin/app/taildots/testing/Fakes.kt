package app.taildots.testing

import android.net.Uri
import app.taildots.core.Attachment
import app.taildots.core.ClipboardInfo
import app.taildots.core.ClipboardStatus
import app.taildots.core.CoreBridge
import app.taildots.core.CoreBridgeFactory
import app.taildots.core.CoreEnvironment
import app.taildots.core.CoreFailure
import app.taildots.core.CoreFileSink
import app.taildots.core.CoreErrorKind
import app.taildots.core.CoreStatus
import app.taildots.core.Device
import app.taildots.core.Grants
import app.taildots.core.InboxItem
import app.taildots.core.IncomingPairRequest
import app.taildots.core.IncomingShellApproval
import app.taildots.core.OutboxItem
import app.taildots.core.PendingClipboard
import app.taildots.core.ShellClientSession
import app.taildots.core.ShellFrame
import app.taildots.core.ShellSessionInfo
import app.taildots.data.repository.AppSettings
import app.taildots.data.repository.SettingsRepository
import app.taildots.data.repository.TailnetRepository
import app.taildots.platform.AppInfoProvider
import app.taildots.platform.BackgroundServiceController
import app.taildots.platform.FileImporter
import app.taildots.platform.ItemLauncher
import app.taildots.platform.NotificationPermissionChecker
import android.content.Intent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

fun status(
    state: String = "running",
    authUrl: String? = null,
    deviceId: String? = "self-1",
    deviceName: String? = "phone",
    version: String = "0.1.0",
    service: String? = "active",
    pairedCount: Int = 0,
    onlineCount: Int = 0,
    error: String? = null,
): CoreStatus = CoreStatus(
    state = state,
    authUrl = authUrl,
    deviceId = deviceId,
    deviceName = deviceName,
    version = version,
    service = service,
    pairedCount = pairedCount,
    onlineCount = onlineCount,
    error = error,
)

fun device(
    id: String = "peer-1",
    name: String = "laptop",
    paired: Boolean = true,
    online: Boolean = true,
    grants: Grants = Grants(send = true, clipboard = false, shell = false),
    self: Boolean = false,
    lastSeenAt: Long = 0L,
): Device = Device(
    nodeId = id,
    name = name,
    paired = paired,
    online = online,
    grants = grants,
    self = self,
    lastSeenAt = lastSeenAt,
)

fun inboxItem(
    id: String = "item-1",
    direction: String = "in",
    peerId: String = "peer-1",
    peerName: String = "laptop",
    kind: String = "text",
    name: String? = null,
    text: String? = "hello",
    path: String? = null,
    size: Long = 0L,
    status: String = "received",
    error: String? = null,
    createdAt: Long = 1_700_000_000_000L,
): InboxItem = InboxItem(
    id = id,
    direction = direction,
    peerId = peerId,
    peerName = peerName,
    kind = kind,
    name = name,
    text = text,
    path = path,
    size = size,
    sha256 = null,
    status = status,
    error = error,
    createdAt = createdAt,
    expiresAt = createdAt + 30L * 24L * 60L * 60L * 1000L,
)

fun outboxItem(
    id: String = "out-1",
    targetId: String = "peer-1",
    targetName: String = "laptop",
    kind: String = "text",
    name: String? = null,
    size: Long = 0L,
    status: String = "pending",
    progress: Long = 0L,
    attempts: Int = 0,
    error: String? = null,
): OutboxItem = OutboxItem(
    id = id,
    targetId = targetId,
    targetName = targetName,
    kind = kind,
    name = name,
    size = size,
    sha256 = null,
    status = status,
    progress = progress,
    attempts = attempts,
    error = error,
    createdAt = 1_700_000_000_000L,
    updatedAt = 1_700_000_000_000L,
    expiresAt = 1_700_000_000_000L + 7L * 24L * 60L * 60L * 1000L,
)

fun incomingPair(
    requestId: String = "req-1",
    nodeId: String = "peer-9",
    name: String = "tablet",
    grants: Grants = Grants.DefaultForPeer,
    expiresAt: Long = Long.MAX_VALUE,
): IncomingPairRequest = IncomingPairRequest(
    requestId = requestId,
    nodeId = nodeId,
    name = name,
    grants = grants,
    expiresAt = expiresAt,
)

fun clipboardInfo(
    masterEnabled: Boolean = false,
    tool: String? = "wayland",
    toolError: String? = null,
    lastSyncUnix: Long = 0L,
    lastError: String? = null,
    devices: List<app.taildots.core.ClipboardDevice> = emptyList(),
): ClipboardInfo = ClipboardInfo(
    status = ClipboardStatus(
        masterEnabled = masterEnabled,
        tool = tool,
        toolError = toolError,
        lastSyncUnix = lastSyncUnix,
        lastError = lastError,
    ),
    devices = devices,
)

class FakeSettingsRepository(initial: AppSettings = AppSettings()) : SettingsRepository {
    val mutable = MutableStateFlow(initial)
    val calls = mutableListOf<String>()

    override val settings: Flow<AppSettings> = mutable

    override suspend fun current(): AppSettings {
        calls += "current"
        return mutable.value
    }

    override suspend fun ensureDefaults(defaultDeviceName: String) {
        calls += "ensureDefaults:$defaultDeviceName"
        mutable.update {
            it.copy(
                deviceName = it.deviceName.ifBlank { defaultDeviceName },
            )
        }
    }

    override suspend fun setServiceEnabled(enabled: Boolean) {
        calls += "setServiceEnabled:$enabled"
        mutable.update { it.copy(serviceEnabled = enabled) }
    }

    override suspend fun setNotificationsEnabled(enabled: Boolean) {
        calls += "setNotificationsEnabled:$enabled"
        mutable.update { it.copy(notificationsEnabled = enabled) }
    }

    override suspend fun setLoggedIn(value: Boolean) {
        calls += "setLoggedIn:$value"
        mutable.update { it.copy(loggedIn = value) }
    }

    override suspend fun setDeviceName(name: String) {
        calls += "setDeviceName:$name"
        mutable.update { it.copy(deviceName = name) }
    }

    override suspend fun setSendDraft(text: String) {
        calls += "setSendDraft:$text"
        mutable.update { it.copy(sendDraft = text) }
    }
}

class FakeBackgroundServiceController : BackgroundServiceController {
    var starts = 0
    var stops = 0
    var startResult = true
    override fun start(): Boolean {
        starts += 1
        return startResult
    }

    override fun stop() {
        stops += 1
    }
}

class FakeNotificationPermissionChecker(var granted: Boolean = false) : NotificationPermissionChecker {
    var settingsOpened = 0
    override fun isGranted(): Boolean = granted
    override fun openSystemSettings() {
        settingsOpened += 1
    }
}

class FakeAppInfoProvider(var version: String = "0.1.0") : AppInfoProvider {
    override val versionName: String get() = version
}

class FakeFileImporter : FileImporter {
    var result: Result<Attachment> = Result.failure(IllegalStateException("not configured"))
    val imported = mutableListOf<Uri>()
    override suspend fun import(uri: Uri): Result<Attachment> {
        imported += uri
        return result
    }
}

class FakeItemLauncher : ItemLauncher {
    var openResult: Result<Unit> = Result.success(Unit)
    var shareResult: Result<Unit> = Result.success(Unit)
    val opened = mutableListOf<InboxItem>()
    val shared = mutableListOf<InboxItem>()
    override fun open(item: InboxItem): Result<Unit> {
        opened += item
        return openResult
    }

    override fun share(item: InboxItem): Result<Unit> {
        shared += item
        return shareResult
    }
}

class FakeTailnetRepository : TailnetRepository {
    val devicesFlow = MutableStateFlow<List<Device>>(emptyList())
    val inboxFlow = MutableStateFlow<List<InboxItem>>(emptyList())

    override val devices: Flow<List<Device>> = devicesFlow
    override val inbox: Flow<List<InboxItem>> = inboxFlow

    var statusHandler: suspend () -> Result<CoreStatus> = { Result.success(app.taildots.testing.status()) }
    var loginHandler: suspend (String) -> Result<CoreStatus> = { Result.success(app.taildots.testing.status()) }
    var renameHandler: suspend (String) -> Result<CoreStatus> = { name ->
        Result.success(app.taildots.testing.status(deviceName = name))
    }
    var devicesHandler: suspend (Boolean) -> Result<List<Device>> = { Result.success(devicesFlow.value) }
    var pairHandler: suspend (String) -> Result<Device> = { id ->
        Result.success(device(id = id, name = "paired-$id"))
    }
    var unpairHandler: suspend (String) -> Result<Unit> = { Result.success(Unit) }
    var grantsHandler: suspend (String) -> Result<Grants> = { Result.success(Grants.DefaultForPeer) }
    var setGrantsHandler: suspend (String, Boolean, Boolean, Boolean) -> Result<Device> =
        { id, send, clipboard, shell ->
            Result.success(
                device(
                    id = id,
                    grants = Grants(send = send, clipboard = clipboard, shell = shell),
                ),
            )
        }
    var incomingPairsHandler: suspend () -> Result<List<IncomingPairRequest>> = { Result.success(emptyList()) }
    var approvePairHandler: suspend (String, Boolean, Boolean, Boolean) -> Result<Device> =
        { requestId, send, clipboard, shell ->
            Result.success(
                device(
                    id = "node-$requestId",
                    name = "approved-$requestId",
                    grants = Grants(send = send, clipboard = clipboard, shell = shell),
                ),
            )
        }
    var denyPairHandler: suspend (String) -> Result<Unit> = { Result.success(Unit) }
    var sendTextHandler: suspend (List<String>, String) -> Result<List<OutboxItem>> = { targets, _ ->
        Result.success(targets.map { outboxItem(id = "out-$it", targetId = it) })
    }
    var sendFileHandler: suspend (List<String>, String, String, String) -> Result<List<OutboxItem>> =
        { targets, path, name, _ ->
            Result.success(
                targets.map { outboxItem(id = "out-$it", targetId = it, kind = "file", name = name) },
            )
        }
    var outboxHandler: suspend () -> Result<List<OutboxItem>> = { Result.success(emptyList()) }
    var cancelOutboxHandler: suspend (String) -> Result<Unit> = { Result.success(Unit) }
    var retryOutboxHandler: suspend (String) -> Result<Unit> = { Result.success(Unit) }
    var inboxHandler: suspend () -> Result<List<InboxItem>> = { Result.success(inboxFlow.value) }
    var inboxShowHandler: suspend (String) -> Result<InboxItem> = { id -> Result.success(inboxItem(id = id)) }
    var inboxCopyHandler: suspend (String) -> Result<Unit> = { Result.success(Unit) }
    var inboxDeleteHandler: suspend (String) -> Result<Unit> = { Result.success(Unit) }
    var clipboardInfoHandler: suspend () -> Result<ClipboardInfo> =
        { Result.success(app.taildots.testing.clipboardInfo()) }
    var setClipboardMasterHandler: suspend (Boolean) -> Result<ClipboardInfo> = { enabled ->
        Result.success(app.taildots.testing.clipboardInfo(masterEnabled = enabled))
    }
    var setClipboardDeviceHandler: suspend (String, Boolean) -> Result<ClipboardInfo> =
        { _, _ -> Result.success(app.taildots.testing.clipboardInfo()) }
    var localClipboardChangedHandler: suspend (String) -> Result<Unit> = { Result.success(Unit) }
    var pendingClipboardHandler: suspend () -> Result<PendingClipboard> = {
        Result.success(PendingClipboard())
    }
    var takeClipboardWriteValue: String = ""
    var incomingShellApprovalsHandler: suspend () -> Result<List<IncomingShellApproval>> = { Result.success(emptyList()) }
    var approveShellHandler: suspend (String, Boolean) -> Result<Unit> = { _, _ -> Result.success(Unit) }
    var denyShellHandler: suspend (String) -> Result<Unit> = { Result.success(Unit) }
    var shellSessionsHandler: suspend () -> Result<List<ShellSessionInfo>> = { Result.success(emptyList()) }
    var closeShellSessionHandler: suspend (String) -> Result<Unit> = { Result.success(Unit) }
    var shellClientSessionsHandler: suspend () -> Result<List<ShellClientSession>> = { Result.success(emptyList()) }
    var openShellHandler: suspend (String, String, Int, Int, List<String>) -> Result<ShellClientSession> = { target, kind, _, _, _ ->
        Result.success(
            ShellClientSession(
                localId = "local-1",
                approvalId = "approval-1",
                status = "pending",
                peerId = target,
                peerName = "laptop",
                kind = kind,
                sessionId = "",
                error = "",
                expiresAt = 0L,
            ),
        )
    }
    var attachShellExistingHandler: suspend (String, String, Int, Int) -> Result<ShellClientSession> = { target, sessionId, _, _ ->
        Result.success(
            ShellClientSession(
                localId = "local-2",
                approvalId = "approval-2",
                status = "pending",
                peerId = target,
                peerName = "laptop",
                kind = "session",
                sessionId = sessionId,
                error = "",
                expiresAt = 0L,
            ),
        )
    }
    var shellClientStatusHandler: suspend (String) -> Result<ShellClientSession> = { localId ->
        Result.success(ShellClientSession(localId = localId, approvalId = "a", status = "pending", peerId = "peer-1", peerName = "laptop", kind = "session", sessionId = "", error = "", expiresAt = 0L))
    }
    var waitShellApprovalHandler: suspend (String) -> Result<ShellClientSession> = { localId ->
        Result.success(ShellClientSession(localId = localId, approvalId = "a", status = "approved", peerId = "peer-1", peerName = "laptop", kind = "session", sessionId = "session-1", error = "", expiresAt = 0L))
    }
    var attachShellHandler: suspend (String) -> Result<Unit> = { Result.success(Unit) }
    var readShellFrameHandler: suspend (String, Int) -> Result<ShellFrame> = { _, _ -> Result.success(ShellFrame(0, ByteArray(0))) }
    var writeShellHandler: suspend (String, Int, ByteArray) -> Result<Unit> = { _, _, _ -> Result.success(Unit) }
    var resizeShellHandler: suspend (String, Int, Int) -> Result<Unit> = { _, _, _ -> Result.success(Unit) }
    var detachShellHandler: suspend (String) -> Result<Unit> = { Result.success(Unit) }
    var cancelShellHandler: suspend (String) -> Result<Unit> = { Result.success(Unit) }

    val calls = mutableListOf<String>()
    val paired = mutableListOf<String>()
    val renamed = mutableListOf<String>()
    val sentTexts = mutableListOf<Pair<List<String>, String>>()
    val sentFiles = mutableListOf<Triple<List<String>, String, String>>()
    val grantsUpdates = mutableListOf<Triple<String, Grants, Boolean>>()
    val approved = mutableListOf<Triple<String, Boolean, Boolean>>()
    val denied = mutableListOf<String>()
    val unpaired = mutableListOf<String>()
    val canceledOutbox = mutableListOf<String>()
    val retriedOutbox = mutableListOf<String>()
    val copied = mutableListOf<String>()
    val deleted = mutableListOf<String>()
    val clipboardMasterCalls = mutableListOf<Boolean>()
    val clipboardDeviceCalls = mutableListOf<Pair<String, Boolean>>()
    val localClipboards = mutableListOf<String>()
    val shellApproved = mutableListOf<Pair<String, Boolean>>()
    val shellDenied = mutableListOf<String>()
    val shellClosed = mutableListOf<String>()
    val shellOpened = mutableListOf<List<Any>>()
    val shellAttached = mutableListOf<String>()
    val shellWritten = mutableListOf<Pair<Int, ByteArray>>()
    val shellResized = mutableListOf<Pair<Int, Int>>()
    val shellDetached = mutableListOf<String>()
    val shellCancelled = mutableListOf<String>()
    var clearedPending = 0
    val foregroundCalls = mutableListOf<Boolean>()
    val exitNodeSets = mutableListOf<String>()
    var exitNodeClears = 0

    override suspend fun status(): Result<CoreStatus> {
        calls += "status"
        return statusHandler()
    }

    override suspend fun login(authKey: String): Result<CoreStatus> {
        calls += "login:$authKey"
        return loginHandler(authKey)
    }

    override suspend fun rename(name: String): Result<CoreStatus> {
        calls += "rename:$name"
        renamed += name
        return renameHandler(name)
    }

    override suspend fun devices(refresh: Boolean): Result<List<Device>> {
        calls += "devices:$refresh"
        return devicesHandler(refresh)
    }

    override suspend fun pair(target: String): Result<Device> {
        calls += "pair:$target"
        paired += target
        return pairHandler(target)
    }

    override suspend fun unpair(target: String): Result<Unit> {
        calls += "unpair:$target"
        unpaired += target
        return unpairHandler(target)
    }

    override suspend fun grants(target: String): Result<Grants> {
        calls += "grants:$target"
        return grantsHandler(target)
    }

    override suspend fun setGrants(target: String, send: Boolean, clipboard: Boolean, shell: Boolean): Result<Device> {
        calls += "setGrants:$target:$send:$clipboard:$shell"
        grantsUpdates += Triple(target, Grants(send, clipboard, shell), true)
        return setGrantsHandler(target, send, clipboard, shell)
    }

    override suspend fun incomingPairs(): Result<List<IncomingPairRequest>> {
        calls += "incomingPairs"
        return incomingPairsHandler()
    }

    override suspend fun approvePair(
        requestId: String,
        send: Boolean,
        clipboard: Boolean,
        shell: Boolean,
    ): Result<Device> {
        calls += "approvePair:$requestId:$send:$clipboard:$shell"
        approved += Triple(requestId, clipboard, shell)
        return approvePairHandler(requestId, send, clipboard, shell)
    }

    override suspend fun denyPair(requestId: String): Result<Unit> {
        calls += "denyPair:$requestId"
        denied += requestId
        return denyPairHandler(requestId)
    }

    override suspend fun sendText(targets: List<String>, text: String): Result<List<OutboxItem>> {
        calls += "sendText"
        sentTexts += targets to text
        return sendTextHandler(targets, text)
    }

    override suspend fun sendFile(
        targets: List<String>,
        path: String,
        name: String,
        mime: String,
    ): Result<List<OutboxItem>> {
        calls += "sendFile"
        sentFiles += Triple(targets, path, name)
        return sendFileHandler(targets, path, name, mime)
    }

    override suspend fun outbox(): Result<List<OutboxItem>> {
        calls += "outbox"
        return outboxHandler()
    }

    override suspend fun cancelOutbox(id: String): Result<Unit> {
        calls += "cancelOutbox:$id"
        canceledOutbox += id
        return cancelOutboxHandler(id)
    }

    override suspend fun retryOutbox(id: String): Result<Unit> {
        calls += "retryOutbox:$id"
        retriedOutbox += id
        return retryOutboxHandler(id)
    }

    override suspend fun inbox(): Result<List<InboxItem>> {
        calls += "inbox"
        return inboxHandler()
    }

    override suspend fun inboxShow(id: String): Result<InboxItem> {
        calls += "inboxShow:$id"
        return inboxShowHandler(id)
    }

    override suspend fun inboxCopy(id: String): Result<Unit> {
        calls += "inboxCopy:$id"
        copied += id
        return inboxCopyHandler(id)
    }

    override suspend fun inboxDelete(id: String): Result<Unit> {
        calls += "inboxDelete:$id"
        deleted += id
        return inboxDeleteHandler(id)
    }

    override suspend fun clipboardInfo(): Result<ClipboardInfo> {
        calls += "clipboardInfo"
        return clipboardInfoHandler()
    }

    override suspend fun setClipboardMaster(enabled: Boolean): Result<ClipboardInfo> {
        calls += "setClipboardMaster:$enabled"
        clipboardMasterCalls += enabled
        return setClipboardMasterHandler(enabled)
    }

    override suspend fun setClipboardDevice(device: String, enabled: Boolean): Result<ClipboardInfo> {
        calls += "setClipboardDevice:$device:$enabled"
        clipboardDeviceCalls += device to enabled
        return setClipboardDeviceHandler(device, enabled)
    }

    override suspend fun localClipboardChanged(text: String): Result<Unit> {
        calls += "localClipboardChanged"
        localClipboards += text
        return localClipboardChangedHandler(text)
    }

    override suspend fun pendingClipboard(): Result<PendingClipboard> {
        calls += "pendingClipboard"
        return pendingClipboardHandler()
    }

    override suspend fun clearPendingClipboard() {
        calls += "clearPendingClipboard"
        clearedPending += 1
    }

    override suspend fun setClipboardForeground(foreground: Boolean) {
        calls += "setClipboardForeground:$foreground"
        foregroundCalls += foreground
    }

    override suspend fun takeClipboardWrite(): String {
        calls += "takeClipboardWrite"
        val value = takeClipboardWriteValue
        takeClipboardWriteValue = ""
        return value
    }

    override suspend fun incomingShellApprovals(): Result<List<IncomingShellApproval>> {
        calls += "incomingShellApprovals"
        return incomingShellApprovalsHandler()
    }

    override suspend fun approveShell(requestId: String, trust: Boolean): Result<Unit> {
        calls += "approveShell:$requestId:$trust"
        shellApproved += requestId to trust
        return approveShellHandler(requestId, trust)
    }

    override suspend fun denyShell(requestId: String): Result<Unit> {
        calls += "denyShell:$requestId"
        shellDenied += requestId
        return denyShellHandler(requestId)
    }

    override suspend fun shellSessions(): Result<List<ShellSessionInfo>> {
        calls += "shellSessions"
        return shellSessionsHandler()
    }

    override suspend fun closeShellSession(sessionId: String): Result<Unit> {
        calls += "closeShellSession:$sessionId"
        shellClosed += sessionId
        return closeShellSessionHandler(sessionId)
    }

    override suspend fun shellClientSessions(): Result<List<ShellClientSession>> {
        calls += "shellClientSessions"
        return shellClientSessionsHandler()
    }

    override suspend fun openShell(target: String, kind: String, cols: Int, rows: Int, argv: List<String>): Result<ShellClientSession> {
        calls += "openShell:$target:$kind:$cols:$rows"
        shellOpened += listOf(target, kind, cols, rows, argv)
        return openShellHandler(target, kind, cols, rows, argv)
    }

    override suspend fun attachShellExisting(target: String, sessionId: String, cols: Int, rows: Int): Result<ShellClientSession> {
        calls += "attachShellExisting:$target:$sessionId:$cols:$rows"
        shellOpened += listOf(target, sessionId, cols, rows)
        return attachShellExistingHandler(target, sessionId, cols, rows)
    }

    override suspend fun shellClientStatus(localId: String): Result<ShellClientSession> {
        calls += "shellClientStatus:$localId"
        return shellClientStatusHandler(localId)
    }

    override suspend fun waitShellApproval(localId: String): Result<ShellClientSession> {
        calls += "waitShellApproval:$localId"
        return waitShellApprovalHandler(localId)
    }

    override suspend fun attachShell(localId: String): Result<Unit> {
        calls += "attachShell:$localId"
        shellAttached += localId
        return attachShellHandler(localId)
    }

    override suspend fun readShellFrame(localId: String, waitMs: Int): Result<ShellFrame> {
        calls += "readShellFrame:$localId:$waitMs"
        return readShellFrameHandler(localId, waitMs)
    }

    override suspend fun writeShell(localId: String, kind: Int, data: ByteArray): Result<Unit> {
        calls += "writeShell:$localId:$kind"
        shellWritten += kind to data.copyOf()
        return writeShellHandler(localId, kind, data)
    }

    override suspend fun resizeShell(localId: String, cols: Int, rows: Int): Result<Unit> {
        calls += "resizeShell:$localId:$cols:$rows"
        shellResized += cols to rows
        return resizeShellHandler(localId, cols, rows)
    }

    override suspend fun detachShell(localId: String): Result<Unit> {
        calls += "detachShell:$localId"
        shellDetached += localId
        return detachShellHandler(localId)
    }

    override suspend fun cancelShell(localId: String): Result<Unit> {
        calls += "cancelShell:$localId"
        shellCancelled += localId
        return cancelShellHandler(localId)
    }
}

class FakeCoreFileSink : CoreFileSink {
    var result: String = """{"path":"content://downloads/1","name":"file.txt","error":""}"""
    val published = mutableListOf<Pair<String, String>>()
    override fun publishFile(name: String, srcPath: String): String {
        published += name to srcPath
        return result
    }
}

class FakeCoreBridge : CoreBridge {
    var startError: Throwable? = null
    var started = 0
    var stopped = 0
    var statusJson = """{"state":"running","device_id":"self-1","device_name":"phone","version":"0.1.0","paired_count":0,"online_count":0}"""
    var loginJson = """{"state":"running","device_id":"self-1","device_name":"phone","version":"0.1.0"}"""
    var renameJson = """{"state":"running","device_id":"self-1","device_name":"renamed","version":"0.1.0"}"""
    var devicesJson = "[]"
    var pairJson = """{"node_id":"peer-1","name":"laptop","paired":true,"online":true,"grants":{"send":true}}"""
    var grantsJson = """{"send":true,"clipboard":false,"shell":false}"""
    var setGrantsJson = """{"node_id":"peer-1","name":"laptop","paired":true,"online":true,"grants":{"send":true}}"""
    var incomingPairsJson = "[]"
    var approvePairJson = """{"node_id":"peer-9","name":"tablet","paired":true,"online":true,"grants":{"send":true}}"""
    var sendTextJson = "[]"
    var sendFileJson = "[]"
    var outboxJson = "[]"
    var inboxJson = "[]"
    var inboxShowJson = """{"id":"item-1","direction":"in","peer_id":"peer-1","peer_name":"laptop","kind":"text","text":"hello","status":"received"}"""
    var clipboardJson = """{"status":{"master_enabled":false},"devices":[]}"""
    var setClipboardMasterJson = """{"status":{"master_enabled":true},"devices":[]}"""
    var setClipboardDeviceJson = """{"status":{"master_enabled":true},"devices":[]}"""
    var pendingClipboardJson = """{"text":"","sender":""}"""
    var clipboardWrite = ""
    var tailscaleStatusJson = """{"state":"needs_login","signed_in":false,"magic_dns_suffix":"","ranges":["100.64.0.0/10"],"peers":[]}"""
    var tailscaleLoopbackJson = """{"address":"127.0.0.1:41000","username":"tsnet","password":"ephemeral-test-proxy"}"""
    var tailscaleDnsConfigJson = """{"available":false}"""
    var tailscaleStatusError: Throwable? = null
    var tailscaleLoopbackError: Throwable? = null
    var setExitNodeError: Throwable? = null
    var clearExitNodeError: Throwable? = null

    val calls = mutableListOf<String>()
    val unpaired = mutableListOf<String>()
    val approved = mutableListOf<List<Any>>()
    val denied = mutableListOf<String>()
    val sentTexts = mutableListOf<Pair<String, String>>()
    val sentFiles = mutableListOf<List<String>>()
    val canceled = mutableListOf<String>()
    val retried = mutableListOf<String>()
    val copied = mutableListOf<String>()
    val deleted = mutableListOf<String>()
    val grantsUpdates = mutableListOf<List<Any>>()
    val localClipboards = mutableListOf<String>()
    var clearedPending = 0
    val foregroundCalls = mutableListOf<Boolean>()
    val exitNodeSets = mutableListOf<String>()
    var exitNodeClears = 0

    override fun start() {
        calls += "start"
        startError?.let { throw it }
        started += 1
    }

    override fun stop() {
        calls += "stop"
        stopped += 1
    }

    override fun statusJSON(): String = statusJson
    override fun tailscaleStatusJSON(): String {
        calls += "tailscaleStatus"
        tailscaleStatusError?.let { throw it }
        return tailscaleStatusJson
    }

    override fun tailscaleLoopbackJSON(): String {
        calls += "tailscaleLoopback"
        tailscaleLoopbackError?.let { throw it }
        return tailscaleLoopbackJson
    }

    override fun tailscaleDnsConfigJSON(): String {
        calls += "tailscaleDnsConfig"
        return tailscaleDnsConfigJson
    }

    override fun setTailscaleExitNode(nodeId: String) {
        calls += "setTailscaleExitNode:$nodeId"
        exitNodeSets += nodeId
        setExitNodeError?.let { throw it }
    }

    override fun clearTailscaleExitNode() {
        calls += "clearTailscaleExitNode"
        exitNodeClears += 1
        clearExitNodeError?.let { throw it }
    }

    override fun loginJSON(authKey: String): String {
        calls += "login:$authKey"
        return loginJson
    }

    override fun renameJSON(name: String): String {
        calls += "rename:$name"
        return renameJson
    }

    override fun devicesJSON(refresh: Boolean): String {
        calls += "devices:$refresh"
        return devicesJson
    }

    override fun pairJSON(target: String): String {
        calls += "pair:$target"
        return pairJson
    }

    override fun unpair(target: String) {
        calls += "unpair:$target"
        unpaired += target
    }

    override fun grantsJSON(target: String): String {
        calls += "grants:$target"
        return grantsJson
    }

    override fun setGrantsJSON(target: String, sendGrant: Boolean, clipboardGrant: Boolean, shellGrant: Boolean): String {
        calls += "setGrants:$target:$sendGrant:$clipboardGrant:$shellGrant"
        grantsUpdates += listOf(target, sendGrant, clipboardGrant, shellGrant)
        return setGrantsJson
    }

    override fun incomingPairsJSON(): String = incomingPairsJson

    override fun approvePairJSON(requestId: String, sendGrant: Boolean, clipboardGrant: Boolean, shellGrant: Boolean): String {
        calls += "approvePair:$requestId"
        approved += listOf(requestId, sendGrant, clipboardGrant, shellGrant)
        return approvePairJson
    }

    override fun denyPair(requestId: String) {
        calls += "denyPair:$requestId"
        denied += requestId
    }

    override fun sendTextJSON(targetsJson: String, text: String): String {
        calls += "sendText"
        sentTexts += targetsJson to text
        return sendTextJson
    }

    override fun sendFileJSON(targetsJson: String, path: String, name: String, mime: String): String {
        calls += "sendFile"
        sentFiles += listOf(targetsJson, path, name, mime)
        return sendFileJson
    }

    override fun outboxJSON(): String = outboxJson
    override fun cancelOutbox(id: String) {
        calls += "cancelOutbox:$id"
        canceled += id
    }

    override fun retryOutbox(id: String) {
        calls += "retryOutbox:$id"
        retried += id
    }

    override fun inboxJSON(): String = inboxJson
    override fun inboxShowJSON(id: String): String = inboxShowJson
    override fun inboxCopy(id: String) {
        calls += "inboxCopy:$id"
        copied += id
    }

    override fun inboxDelete(id: String) {
        calls += "inboxDelete:$id"
        deleted += id
    }

    override fun clipboardJSON(): String = clipboardJson
    override fun setClipboardMaster(enabled: Boolean): String {
        calls += "setClipboardMaster:$enabled"
        return setClipboardMasterJson
    }

    override fun setClipboardDevice(device: String, enabled: Boolean): String {
        calls += "setClipboardDevice:$device:$enabled"
        return setClipboardDeviceJson
    }

    override fun localClipboardChanged(text: String) {
        calls += "localClipboardChanged"
        localClipboards += text
    }

    override fun pendingClipboardJSON(): String = pendingClipboardJson
    override fun clearPendingClipboard() {
        calls += "clearPendingClipboard"
        clearedPending += 1
    }

    override fun setClipboardForeground(foreground: Boolean) {
        calls += "setClipboardForeground:$foreground"
        foregroundCalls += foreground
    }

    override fun takeClipboardWrite(): String = clipboardWrite.also { clipboardWrite = "" }

    var incomingShellApprovalsJson = "[]"
    var approveShellJson = """{"approval_id":"approval-1","status":"approved"}"""
    var shellSessionsJson = "[]"
    var shellClientSessionsJson = "[]"
    var openShellJson = """{"local_id":"local-1","approval_id":"approval-1","status":"pending","peer_id":"peer-1","peer_name":"laptop","kind":"session","session_id":"","error":""}"""
    var attachShellExistingJson = """{"local_id":"local-2","approval_id":"approval-2","status":"pending","peer_id":"peer-1","peer_name":"laptop","kind":"session","session_id":"session-1","error":""}"""
    var shellClientStatusJson = """{"local_id":"local-1","approval_id":"approval-1","status":"approved","peer_id":"peer-1","peer_name":"laptop","kind":"session","session_id":"session-1","error":""}"""
    var waitShellApprovalJson = """{"local_id":"local-1","approval_id":"approval-1","status":"approved","peer_id":"peer-1","peer_name":"laptop","kind":"session","session_id":"session-1","error":""}"""
    var attachShellJson = """{"local_id":"local-1","approval_id":"approval-1","status":"attached","peer_id":"peer-1","peer_name":"laptop","kind":"session","session_id":"session-1","error":""}"""
    var readShellFrameJson = """{"type":0}"""
    val shellCalls = mutableListOf<String>()
    val shellWrites = mutableListOf<Triple<String, Int, String>>()
    val shellResizes = mutableListOf<Triple<String, Int, Int>>()

    override fun incomingShellApprovalsJSON(): String {
        shellCalls += "incoming"
        return incomingShellApprovalsJson
    }

    override fun approveShellJSON(requestId: String, trust: Boolean): String {
        shellCalls += "approve:$requestId:$trust"
        return approveShellJson
    }

    override fun denyShell(requestId: String) {
        shellCalls += "deny:$requestId"
    }

    override fun shellSessionsJSON(): String {
        shellCalls += "sessions"
        return shellSessionsJson
    }

    override fun closeShellSession(sessionId: String) {
        shellCalls += "close:$sessionId"
    }

    override fun shellClientSessionsJSON(): String {
        shellCalls += "clientSessions"
        return shellClientSessionsJson
    }

    override fun openShellJSON(target: String, kind: String, cwd: String, cols: Long, rows: Long, argvJson: String): String {
        shellCalls += "open:$target:$kind:$cols:$rows:$argvJson"
        return openShellJson
    }

    override fun attachShellExistingJSON(target: String, sessionId: String, cols: Long, rows: Long): String {
        shellCalls += "attachExisting:$target:$sessionId:$cols:$rows"
        return attachShellExistingJson
    }

    override fun shellClientStatusJSON(localId: String): String {
        shellCalls += "status:$localId"
        return shellClientStatusJson
    }

    override fun waitShellApprovalJSON(localId: String): String {
        shellCalls += "wait:$localId"
        return waitShellApprovalJson
    }

    override fun attachShellJSON(localId: String): String {
        shellCalls += "attach:$localId"
        return attachShellJson
    }

    override fun readShellFrameJSON(localId: String, waitMs: Long): String {
        shellCalls += "read:$localId:$waitMs"
        return readShellFrameJson
    }

    override fun writeShell(localId: String, kind: Long, base64Data: String) {
        shellCalls += "write:$localId:$kind"
        shellWrites += Triple(localId, kind.toInt(), base64Data)
    }

    override fun resizeShell(localId: String, cols: Long, rows: Long) {
        shellCalls += "resize:$localId:$cols:$rows"
        shellResizes += Triple(localId, cols.toInt(), rows.toInt())
    }

    override fun detachShell(localId: String) {
        shellCalls += "detach:$localId"
    }

    override fun cancelShell(localId: String) {
        shellCalls += "cancel:$localId"
    }
}

class FakeCoreBridgeFactory(
    var bridge: FakeCoreBridge = FakeCoreBridge(),
) : CoreBridgeFactory {
    var createError: Throwable? = null
    var created = 0
    var lastEnvironment: CoreEnvironment? = null
    var lastSink: CoreFileSink? = null
    override fun create(environment: CoreEnvironment, sink: CoreFileSink): CoreBridge {
        createError?.let { throw it }
        created += 1
        lastEnvironment = environment
        lastSink = sink
        return bridge
    }
}

class MutableCoreBridgeProvider(var bridge: CoreBridge? = null) : app.taildots.core.CoreBridgeProvider {
    override fun current(): CoreBridge? = bridge
}
