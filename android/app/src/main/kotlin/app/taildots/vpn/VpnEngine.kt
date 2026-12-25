package app.taildots.vpn

data class TunRequest(
    val mtu: Int,
    val addresses: List<Pair<String, Int>>,
    val dnsServers: List<String>,
    val routes: List<Pair<String, Int>>,
    val excludedPackages: List<String>,
    val allowedPackages: List<String>,
    val autoRoute: Boolean,
)

interface VpnTunHost {
    fun openTun(request: TunRequest): Int
    fun closeTunnel()
    fun protectSocket(fd: Int): Boolean
}

interface VpnEngine {
    fun validate(config: String)
    fun startOrReload(config: String)
    fun closeService()
    fun close()
}

fun interface VpnEngineFactory {
    fun create(host: VpnTunHost): VpnEngine
}

class VpnTunException(message: String) : Exception(message)