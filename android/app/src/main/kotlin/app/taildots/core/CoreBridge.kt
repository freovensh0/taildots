package app.taildots.core

import app.taildots.bridge.Bridge
import app.taildots.bridge.Bridge_
import app.taildots.bridge.FileSink
import java.io.File

interface CoreBridge {
    fun start()
    fun stop()
    fun statusJSON(): String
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
}
