package app.taildots.vpn

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Process
import android.system.OsConstants
import app.taildots.BuildConfig
import io.nekohasekai.libbox.BridgeOptions
import io.nekohasekai.libbox.BridgeSession
import io.nekohasekai.libbox.CommandServer
import io.nekohasekai.libbox.CommandServerHandler
import io.nekohasekai.libbox.ConnectionOwner
import io.nekohasekai.libbox.InterfaceUpdateListener
import io.nekohasekai.libbox.Libbox
import io.nekohasekai.libbox.LocalDNSTransport
import io.nekohasekai.libbox.NeighborUpdateListener
import io.nekohasekai.libbox.NetworkInterfaceIterator
import io.nekohasekai.libbox.Notification
import io.nekohasekai.libbox.OverrideOptions
import io.nekohasekai.libbox.PlatformInterface
import io.nekohasekai.libbox.PlatformUser
import io.nekohasekai.libbox.RoutePrefixIterator
import io.nekohasekai.libbox.SetupOptions
import io.nekohasekai.libbox.ShellSession
import io.nekohasekai.libbox.StringIterator
import io.nekohasekai.libbox.SystemProxyStatus
import io.nekohasekai.libbox.TunOptions
import io.nekohasekai.libbox.WIFIState
import java.io.File
import java.net.InetSocketAddress

// Derived from Unbraid UnbraidVpn engine platform bridge, GPL-3.0-or-later.

object LibboxSetup {
    private val lock = Any()
    private var ready = false

    fun ensure(context: Context) {
        synchronized(lock) {
            if (ready) return
            val appContext = context.applicationContext
            val working = File(appContext.filesDir, "box").apply { mkdirs() }
            Libbox.setup(
                SetupOptions().apply {
                    basePath = appContext.filesDir.path
                    workingPath = working.path
                    tempPath = appContext.cacheDir.path
                    logMaxLines = 0
                    debug = false
                    appVersion = BuildConfig.VERSION_CODE.toString()
                    appMarketingVersion = BuildConfig.VERSION_NAME
                },
            )
            ready = true
        }
    }
}

class LibboxVpnEngine(
    private val host: VpnTunHost,
    context: Context,
) : VpnEngine, PlatformInterface, CommandServerHandler {
    private val appContext = context.applicationContext
    private val connectivity = appContext.getSystemService(ConnectivityManager::class.java)
    private val monitor = LibboxNetworkMonitor(appContext, connectivity)
    private var server: CommandServer? = null

    override fun validate(config: String) {
        LibboxSetup.ensure(appContext)
        Libbox.checkConfig(config)
    }

    override fun startOrReload(config: String) {
        LibboxSetup.ensure(appContext)
        val active = server ?: createServer().also { server = it }
        active.startOrReloadService(config, OverrideOptions())
    }

    override fun closeService() {
        runCatching { server?.closeService() }
    }

    override fun close() {
        runCatching { server?.closeService() }
        runCatching { server?.close() }
        server = null
        monitor.quit()
    }

    private fun createServer(): CommandServer {
        val created = Libbox.newCommandServer(this, this)
        try {
            created.start()
            return created
        } catch (error: Exception) {
            runCatching { created.closeService() }
            runCatching { created.close() }
            throw error
        }
    }

    override fun openTun(options: TunOptions): Int {
        val request = TunRequest(
            mtu = options.mtu,
            addresses = options.inet4Address.toList() + options.inet6Address.toList(),
            dnsServers = if (options.autoRoute) options.dnsServerAddress.toList() else emptyList(),
            routes = if (options.autoRoute) options.inet4RouteAddress.toList() + options.inet6RouteAddress.toList() else emptyList(),
            excludedPackages = if (options.autoRoute) options.excludePackage.toList() else emptyList(),
            allowedPackages = if (options.autoRoute) options.includePackage.toList() else emptyList(),
            autoRoute = options.autoRoute,
        )
        return host.openTun(request)
    }

    override fun autoDetectInterfaceControl(fd: Int) {
        if (!host.protectSocket(fd)) throw VpnTunException("Socket protection failed")
    }

    override fun usePlatformAutoDetectInterfaceControl(): Boolean = true

    override fun startDefaultInterfaceMonitor(listener: InterfaceUpdateListener) {
        monitor.listen(listener)
    }

    override fun closeDefaultInterfaceMonitor(listener: InterfaceUpdateListener) {
        monitor.release(listener)
    }

    override fun getInterfaces(): NetworkInterfaceIterator {
        val list = monitor.interfaceList().map { (device, caps) ->
            io.nekohasekai.libbox.NetworkInterface().apply {
                name = device.name
                index = device.index
                mtu = runCatching { device.mtu }.getOrDefault(1500)
                addresses = LibboxStrings(
                    device.interfaceAddresses.mapNotNull { address ->
                        val host = address.address?.hostAddress?.substringBefore('%') ?: return@mapNotNull null
                        "$host/${address.networkPrefixLength}"
                    },
                )
                dnsServer = LibboxStrings(emptyList())
                type = when {
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> Libbox.InterfaceTypeWIFI
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> Libbox.InterfaceTypeCellular
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> Libbox.InterfaceTypeEthernet
                    else -> Libbox.InterfaceTypeOther
                }
                flags = OsConstants.IFF_UP or OsConstants.IFF_RUNNING
                metered = !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            }
        }
        val iterator = list.iterator()
        return object : NetworkInterfaceIterator {
            override fun hasNext(): Boolean = iterator.hasNext()
            override fun next(): io.nekohasekai.libbox.NetworkInterface = iterator.next()
        }
    }

    override fun findConnectionOwner(proto: Int, src: String, sport: Int, dst: String, dport: Int): ConnectionOwner {
        val uid = connectivity.getConnectionOwnerUid(
            proto,
            InetSocketAddress(src, sport),
            InetSocketAddress(dst, dport),
        )
        if (uid == Process.INVALID_UID) error("Owner not found")
        val names = appContext.packageManager.getPackagesForUid(uid).orEmpty().toList()
        return ConnectionOwner().apply {
            userId = uid
            userName = names.firstOrNull().orEmpty()
            setAndroidPackageNames(LibboxStrings(names))
        }
    }

    override fun localDNSTransport(): LocalDNSTransport = LibboxLocalDns(monitor)

    override fun underNetworkExtension(): Boolean = false

    override fun includeAllNetworks(): Boolean = false

    override fun clearDNSCache() = Unit

    override fun readWIFIState(): WIFIState? = null

    override fun sendNotification(notification: Notification) = Unit

    override fun cancelNotification(id: String?, type: Int) = Unit

    override fun startNeighborMonitor(listener: NeighborUpdateListener?) = Unit

    override fun closeNeighborMonitor(listener: NeighborUpdateListener?) = Unit

    override fun registerMyInterface(name: String?) = Unit

    override fun usePlatformShell(): Boolean = false

    override fun checkPlatformShell() {
        error("unsupported")
    }

    override fun openShellSession(
        user: PlatformUser?,
        command: String?,
        args: StringIterator?,
        workingDirectory: String?,
        terminal: Int,
        cols: Int,
    ): ShellSession = error("unsupported")

    override fun lookupUser(name: String?): PlatformUser = error("unsupported")

    override fun lookupSFTPServer(): String = error("unsupported")

    override fun readSystemSSHHostKey(): String = error("unsupported")

    override fun tailscaleHostname(): String = "taildots"

    override fun usePlatformBridge(): Boolean = false

    override fun createBridge(options: BridgeOptions?): BridgeSession = error("unsupported")

    override fun serviceStop() = Unit

    override fun serviceReload() = Unit

    override fun getSystemProxyStatus(): SystemProxyStatus? = null

    override fun setSystemProxyEnabled(enabled: Boolean) = Unit

    override fun connectSSHAgent(): Int = error("unsupported")

    override fun triggerNativeCrash() = Unit

    override fun writeDebugMessage(message: String?) = Unit
}

private class LibboxStrings(list: List<String>) : StringIterator {
    private val values = list
    private val iterator = list.iterator()

    override fun len(): Int = values.size

    override fun hasNext(): Boolean = iterator.hasNext()

    override fun next(): String = iterator.next()
}

private fun RoutePrefixIterator.toList(): List<Pair<String, Int>> {
    val result = mutableListOf<Pair<String, Int>>()
    while (hasNext()) {
        val prefix = next()
        result += prefix.address() to prefix.prefix()
    }
    return result
}

private fun StringIterator.toList(): List<String> {
    val result = mutableListOf<String>()
    while (hasNext()) result += next()
    return result
}