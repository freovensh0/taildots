package app.taildots.vpn

import android.content.Context
import android.net.ConnectivityManager
import android.net.DnsResolver
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.CancellationSignal
import android.os.Handler
import android.os.HandlerThread
import android.system.ErrnoException
import io.nekohasekai.libbox.ExchangeContext
import io.nekohasekai.libbox.InterfaceUpdateListener
import io.nekohasekai.libbox.LocalDNSTransport
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors

// Derived from Unbraid Net, GPL-3.0-or-later.

class LibboxNetworkMonitor(
    context: Context,
    private val cm: ConnectivityManager,
) : ConnectivityManager.NetworkCallback() {
    private val thread = HandlerThread("taildots-vpn-net").apply { start() }
    private val handler = Handler(thread.looper)
    private var listener: InterfaceUpdateListener? = null
    private var registered = false
    private var linkProperties: LinkProperties? = null
    private var capabilities: NetworkCapabilities? = null

    @Volatile
    var defaultNetwork: Network? = null
        private set

    fun listen(l: InterfaceUpdateListener) {
        listener = l
        ensureRegistered()
        defaultNetwork = cm.activeNetwork?.takeIf { n ->
            val caps = cm.getNetworkCapabilities(n)
            caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        }
        val active = defaultNetwork
        linkProperties = active?.let { cm.getLinkProperties(it) }
        capabilities = active?.let { cm.getNetworkCapabilities(it) }
        handler.post { push(force = true) }
    }

    fun release(l: InterfaceUpdateListener) {
        if (listener === l) listener = null
    }

    fun quit() {
        runCatching { if (registered) cm.unregisterNetworkCallback(this) }
        registered = false
        thread.quitSafely()
    }

    private fun ensureRegistered() {
        if (registered) return
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        runCatching {
            cm.registerBestMatchingNetworkCallback(request, this, handler)
            registered = true
        }
    }

    override fun onAvailable(n: Network) {
        defaultNetwork = n
        linkProperties = runCatching { cm.getLinkProperties(n) }.getOrNull()
        capabilities = runCatching { cm.getNetworkCapabilities(n) }.getOrNull()
        push(force = true)
    }

    override fun onCapabilitiesChanged(n: Network, caps: NetworkCapabilities) {
        if (n != defaultNetwork) return
        capabilities = caps
        push(force = true)
    }

    override fun onLinkPropertiesChanged(n: Network, lp: LinkProperties) {
        if (n != defaultNetwork) return
        linkProperties = lp
        push(force = true)
    }

    override fun onLost(n: Network) {
        if (n != defaultNetwork) return
        defaultNetwork = null
        linkProperties = null
        capabilities = null
        push(force = true)
    }

    private var lastPushed: Pair<String, Int>? = null

    private fun push(force: Boolean) {
        val l = listener ?: return
        val name = defaultNetwork?.let { n ->
            linkProperties?.interfaceName?.takeIf { n == defaultNetwork }
        }.orEmpty()
        val index = if (name.isEmpty()) -1 else runCatching { NetworkInterface.getByName(name)?.index ?: -1 }.getOrDefault(-1)
        val now = name to index
        if (!force && now == lastPushed) return
        lastPushed = now
        runCatching { l.updateDefaultInterface(name, index, false, false) }
    }

    fun interfaceList(): List<Pair<NetworkInterface, NetworkCapabilities>> {
        val devices = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().associateBy { it.name }
        val selected = defaultNetwork
        val current = selected?.let { n ->
            val device = linkProperties?.interfaceName?.let { devices[it] } ?: return@let null
            val caps = capabilities ?: cm.getNetworkCapabilities(n) ?: return@let null
            device to caps
        }
        val others = runCatching {
            cm.allNetworks.mapNotNull { n ->
                if (n == selected) return@mapNotNull null
                val lp = cm.getLinkProperties(n) ?: return@mapNotNull null
                val caps = cm.getNetworkCapabilities(n) ?: return@mapNotNull null
                if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)) return@mapNotNull null
                val device = devices[lp.interfaceName] ?: return@mapNotNull null
                if (device.index == current?.first?.index) return@mapNotNull null
                device to caps
            }
        }.getOrDefault(emptyList())
        return listOfNotNull(current) + others
    }
}

class LibboxLocalDns(private val monitor: LibboxNetworkMonitor) : LocalDNSTransport {
    private val pool = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "taildots-local-dns").apply { isDaemon = true }
    }

    override fun raw(): Boolean = true

    override fun exchange(ctx: ExchangeContext, message: ByteArray) {
        val network = monitor.defaultNetwork ?: return
        val done = CountDownLatch(1)
        val signal = CancellationSignal()
        ctx.onCancel { signal.cancel(); done.countDown() }
        DnsResolver.getInstance().rawQuery(
            network,
            message,
            DnsResolver.FLAG_NO_RETRY,
            pool,
            signal,
            object : DnsResolver.Callback<ByteArray> {
                override fun onAnswer(answer: ByteArray, rcode: Int) {
                    if (rcode == 0) ctx.rawSuccess(answer) else ctx.errorCode(rcode)
                    done.countDown()
                }

                override fun onError(e: DnsResolver.DnsException) {
                    val errno = (e.cause as? ErrnoException)?.errno
                    if (errno != null) ctx.errnoCode(errno) else ctx.errorCode(2)
                    done.countDown()
                }
            },
        )
        done.await()
    }

    override fun lookup(ctx: ExchangeContext, network: String, domain: String) {
        error("raw only")
    }
}
