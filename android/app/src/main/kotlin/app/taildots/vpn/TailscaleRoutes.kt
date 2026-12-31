package app.taildots.vpn

import app.taildots.core.CoreController
import app.taildots.core.CoreJson
import app.taildots.core.TailnetStatus
import app.taildots.core.TailscaleLoopback
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

interface TailscaleRouteGateway {
    suspend fun status(): TailnetStatus
    suspend fun loopback(): TailscaleLoopback
    suspend fun dnsConfig(): String
    suspend fun setExitNode(nodeId: String)
    suspend fun clearExitNode()
}

class CoreTailscaleRouteGateway(
    private val core: CoreController,
) : TailscaleRouteGateway {
    private suspend fun bridge(): app.taildots.core.CoreBridge {
        core.acquire(CoreController.Owner.Vpn).getOrThrow()
        return core.current() ?: error("Tailscale core is not available.")
    }

    override suspend fun status(): TailnetStatus = withContext(Dispatchers.IO) {
        val raw = bridge().tailscaleStatusJSON()
        CoreJson.parseTailnetStatus(raw)
    }

    override suspend fun loopback(): TailscaleLoopback = withContext(Dispatchers.IO) {
        val raw = bridge().tailscaleLoopbackJSON()
        CoreJson.parseTailscaleLoopback(raw)
    }

    override suspend fun dnsConfig(): String = withContext(Dispatchers.IO) {
        bridge().tailscaleDnsConfigJSON()
    }

    override suspend fun setExitNode(nodeId: String) {
        withContext(Dispatchers.IO) { bridge().setTailscaleExitNode(nodeId) }
    }

    override suspend fun clearExitNode() {
        withContext(Dispatchers.IO) { bridge().clearTailscaleExitNode() }
    }
}