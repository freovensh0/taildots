package app.taildots.core

import io.nekohasekai.bridge.Bridge
import io.nekohasekai.bridge.Bridge_
import io.nekohasekai.bridge.FileSink
import java.io.File

interface CoreBridge {
    fun start()
    fun stop()
    fun statusJSON(): String
    fun tailscaleStatusJSON(): String
    fun tailscaleLoopbackJSON(): String
    fun tailscaleDnsConfigJSON(): String
    fun setTailscaleExitNode(nodeId: String)
    fun clearTailscaleExitNode()
    fun loginJSON(authKey: String): String
    fun renameJSON(name: String): String
    fun devicesJSON(refresh: Boolean): String
    fun pairJSON(target: String): String
    fun unpair(target: String)
    fun grantsJSON(target: String): String
    fun setGrantsJSON(target: String, sendGrant: Boolean, clipboardGrant: Boolean, shellGrant: Boolean): String
    fun incomingPairsJSON(): String
    fun approvePairJSON(requestId: String, sendGrant: Boolean, clipboardGrant: Boolean, shellGrant: Boolean): String
    fun denyPair(requestId: String)
    fun sendTextJSON(targetsJson: String, text: String): String
    fun sendFileJSON(targetsJson: String, path: String, name: String, mime: String): String
    fun outboxJSON(): String
    fun cancelOutbox(id: String)
    fun retryOutbox(id: String)
    fun inboxJSON(): String
    fun inboxShowJSON(id: String): String
    fun inboxCopy(id: String)
    fun inboxDelete(id: String)
    fun clipboardJSON(): String
    fun setClipboardMaster(enabled: Boolean): String
    fun setClipboardDevice(device: String, enabled: Boolean): String
    fun localClipboardChanged(text: String)
    fun pendingClipboardJSON(): String
    fun clearPendingClipboard()
    fun setClipboardForeground(foreground: Boolean)
    fun takeClipboardWrite(): String
    fun incomingShellApprovalsJSON(): String
    fun approveShellJSON(requestId: String, trust: Boolean): String
    fun denyShell(requestId: String)
    fun shellSessionsJSON(): String
    fun closeShellSession(sessionId: String)
    fun shellClientSessionsJSON(): String
    fun openShellJSON(target: String, kind: String, cwd: String, cols: Long, rows: Long, argvJson: String): String
    fun attachShellExistingJSON(target: String, sessionId: String, cols: Long, rows: Long): String
    fun shellClientStatusJSON(localId: String): String
    fun waitShellApprovalJSON(localId: String): String
    fun attachShellJSON(localId: String): String
    fun readShellFrameJSON(localId: String, waitMs: Long): String
    fun writeShell(localId: String, kind: Long, base64Data: String)
    fun resizeShell(localId: String, cols: Long, rows: Long)
    fun detachShell(localId: String)
    fun cancelShell(localId: String)
}

fun interface CoreFileSink {
    fun publishFile(name: String, srcPath: String): String
}

data class CoreEnvironment(
    val configDir: File,
    val dataDir: File,
    val version: String,
    val defaultHostname: String,
)

fun interface CoreBridgeFactory {
    fun create(environment: CoreEnvironment, sink: CoreFileSink): CoreBridge
}

class GoCoreBridgeFactory : CoreBridgeFactory {
    override fun create(environment: CoreEnvironment, sink: CoreFileSink): CoreBridge {
        Bridge.touch()
        val goSink = object : FileSink {
            override fun publishFile(name: String, srcPath: String): String = sink.publishFile(name, srcPath)
        }
        val delegate: Bridge_ = Bridge.newBridge(
            environment.configDir.absolutePath,
            environment.dataDir.absolutePath,
            environment.version,
            environment.defaultHostname,
            goSink,
        )
        return GoCoreBridge(delegate)
    }
}

class GoCoreBridge(private val delegate: Bridge_) : CoreBridge {
    override fun start() = delegate.start()
    override fun stop() = delegate.stop()
    override fun statusJSON(): String = delegate.statusJSON()
    override fun tailscaleStatusJSON(): String = delegate.tailscaleStatusJSON()
    override fun tailscaleLoopbackJSON(): String = delegate.tailscaleLoopbackJSON()
    override fun tailscaleDnsConfigJSON(): String = delegate.tailscaleDNSConfigJSON()
    override fun setTailscaleExitNode(nodeId: String) = delegate.setTailscaleExitNode(nodeId)
    override fun clearTailscaleExitNode() = delegate.clearTailscaleExitNode()
    override fun loginJSON(authKey: String): String = delegate.loginJSON(authKey)
    override fun renameJSON(name: String): String = delegate.renameJSON(name)
    override fun devicesJSON(refresh: Boolean): String = delegate.devicesJSON(refresh)
    override fun pairJSON(target: String): String = delegate.pairJSON(target)
    override fun unpair(target: String) = delegate.unpair(target)
    override fun grantsJSON(target: String): String = delegate.grantsJSON(target)
    override fun setGrantsJSON(target: String, sendGrant: Boolean, clipboardGrant: Boolean, shellGrant: Boolean): String =
        delegate.setGrantsJSON(target, sendGrant, clipboardGrant, shellGrant)
    override fun incomingPairsJSON(): String = delegate.incomingPairsJSON()
    override fun approvePairJSON(requestId: String, sendGrant: Boolean, clipboardGrant: Boolean, shellGrant: Boolean): String =
        delegate.approvePairJSON(requestId, sendGrant, clipboardGrant, shellGrant)
    override fun denyPair(requestId: String) = delegate.denyPair(requestId)
    override fun sendTextJSON(targetsJson: String, text: String): String = delegate.sendTextJSON(targetsJson, text)
    override fun sendFileJSON(targetsJson: String, path: String, name: String, mime: String): String =
        delegate.sendFileJSON(targetsJson, path, name, mime)
    override fun outboxJSON(): String = delegate.outboxJSON()
    override fun cancelOutbox(id: String) = delegate.cancelOutbox(id)
    override fun retryOutbox(id: String) = delegate.retryOutbox(id)
    override fun inboxJSON(): String = delegate.inboxJSON()
    override fun inboxShowJSON(id: String): String = delegate.inboxShowJSON(id)
    override fun inboxCopy(id: String) = delegate.inboxCopy(id)
    override fun inboxDelete(id: String) = delegate.inboxDelete(id)
    override fun clipboardJSON(): String = delegate.clipboardJSON()
    override fun setClipboardMaster(enabled: Boolean): String = delegate.setClipboardMaster(enabled)
    override fun setClipboardDevice(device: String, enabled: Boolean): String = delegate.setClipboardDevice(device, enabled)
    override fun localClipboardChanged(text: String) = delegate.localClipboardChanged(text)
    override fun pendingClipboardJSON(): String = delegate.pendingClipboardJSON()
    override fun clearPendingClipboard() = delegate.clearPendingClipboard()
    override fun setClipboardForeground(foreground: Boolean) = delegate.setClipboardForeground(foreground)
    override fun takeClipboardWrite(): String = delegate.takeClipboardWrite()
    override fun incomingShellApprovalsJSON(): String = delegate.incomingShellApprovalsJSON()
    override fun approveShellJSON(requestId: String, trust: Boolean): String = delegate.approveShellJSON(requestId, trust)
    override fun denyShell(requestId: String) = delegate.denyShell(requestId)
    override fun shellSessionsJSON(): String = delegate.shellSessionsJSON()
    override fun closeShellSession(sessionId: String) = delegate.closeShellSession(sessionId)
    override fun shellClientSessionsJSON(): String = delegate.shellClientSessionsJSON()
    override fun openShellJSON(target: String, kind: String, cwd: String, cols: Long, rows: Long, argvJson: String): String =
        delegate.openShellJSON(target, kind, cwd, cols, rows, argvJson)
    override fun attachShellExistingJSON(target: String, sessionId: String, cols: Long, rows: Long): String =
        delegate.attachShellExistingJSON(target, sessionId, cols, rows)
    override fun shellClientStatusJSON(localId: String): String = delegate.shellClientStatusJSON(localId)
    override fun waitShellApprovalJSON(localId: String): String = delegate.waitShellApprovalJSON(localId)
    override fun attachShellJSON(localId: String): String = delegate.attachShellJSON(localId)
    override fun readShellFrameJSON(localId: String, waitMs: Long): String = delegate.readShellFrameJSON(localId, waitMs)
    override fun writeShell(localId: String, kind: Long, base64Data: String) = delegate.writeShell(localId, kind, base64Data)
    override fun resizeShell(localId: String, cols: Long, rows: Long) = delegate.resizeShell(localId, cols, rows)
    override fun detachShell(localId: String) = delegate.detachShell(localId)
    override fun cancelShell(localId: String) = delegate.cancelShell(localId)
}
