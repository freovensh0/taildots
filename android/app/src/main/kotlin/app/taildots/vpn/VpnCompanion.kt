package app.taildots.vpn

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.ConnectivityManager
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Read-only checks for a phone SOCKS5 companion app. No proxy credentials pass through here. */
interface VpnCompanionGateway {
    fun isInstalled(packageName: String): Boolean
    fun identity(packageName: String): AppIdentity?
    fun uid(packageName: String): Int?
    fun packagesForUid(uid: Int): List<String>
    fun isListening(port: Int): Boolean
    fun socketOwnerUid(protocol: Int, local: InetSocketAddress, remote: InetSocketAddress): Int?

    /** Installed package names mapped to their Android user id, when available. */
    fun installedPackages(): Map<String, Int>? = null

    fun label(packageName: String): String? = null

    /** Null when the companion satisfies its pin and loopback listener, otherwise a readable reason. */
    fun problem(profile: Socks5Profile, selfPackage: String = "app.taildots"): String? {
        if (profile.packageName == selfPackage) return "The proxy app can't be taildots itself."
        if (!isInstalled(profile.packageName)) return "The proxy app isn't installed."
        val identity = identity(profile.packageName) ?: return "The proxy app has no verifiable signing identity."
        if (!identity.accepts(profile.identity)) return "The proxy app's signing identity changed."
        val uid = uid(profile.packageName) ?: return "The proxy app's user ID couldn't be verified."
        val owners = packagesForUid(uid).distinct()
        if (owners.size != 1 || owners.singleOrNull() != profile.packageName) {
            return "The proxy app shares its user ID with another app."
        }
        if (profile.port !in 1..65535) return "Choose a port from 1 to 65535."
        if (!isListening(profile.port)) return "The proxy app isn't listening on 127.0.0.1:${profile.port}."
        return null
    }

    private fun ownerMatches(profile: Socks5Profile): Pair<Boolean, Int?> {
        val uid = uid(profile.packageName) ?: return false to null
        val identity = identity(profile.packageName) ?: return false to null
        if (!identity.accepts(profile.identity)) return false to null
        val owners = packagesForUid(uid).distinct()
        return (owners.size == 1 && owners.single() == profile.packageName) to uid
    }

    fun verifyPeer(profile: Socks5Profile, socket: Socket): Boolean {
        val (matches, uid) = ownerMatches(profile)
        if (!matches || uid == null) return false
        val bridgeSide = socket.localSocketAddress as? InetSocketAddress ?: return false
        val companionSide = socket.remoteSocketAddress as? InetSocketAddress ?: return false
        return socketOwnerUid(PROTO_TCP, companionSide, bridgeSide) == uid
    }

    fun verifyRelay(profile: Socks5Profile, local: InetSocketAddress, remote: InetSocketAddress): Boolean {
        val (matches, uid) = ownerMatches(profile)
        if (!matches || uid == null) return false
        return socketOwnerUid(PROTO_UDP, remote, local) == uid
    }

    companion object {
        const val PROTO_TCP = 6
        const val PROTO_UDP = 17
    }
}

class AndroidVpnCompanionGateway(context: Context) : VpnCompanionGateway {
    private val appContext = context.applicationContext
    private val packageManager: PackageManager get() = appContext.packageManager
    private val connectivity: ConnectivityManager? get() = appContext.getSystemService(ConnectivityManager::class.java)

    private fun info(pkg: String) = runCatching {
        packageManager.getPackageInfo(
            pkg,
            PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong()),
        )
    }.getOrNull()

    override fun isInstalled(packageName: String): Boolean = info(packageName) != null

    override fun identity(packageName: String): AppIdentity? =
        runCatching { AppIdentity.read(packageManager, packageName) }.getOrNull()

    override fun uid(packageName: String): Int? {
        val info = info(packageName) ?: return null
        val value = info.applicationInfo?.uid ?: return null
        return value.takeIf { it >= 0 }
    }

    override fun packagesForUid(uid: Int): List<String> =
        runCatching { packageManager.getPackagesForUid(uid)?.toList().orEmpty() }.getOrDefault(emptyList())

    override fun installedPackages(): Map<String, Int>? = runCatching {
        packageManager.getInstalledPackages(PackageManager.PackageInfoFlags.of(0))
            .mapNotNull { info ->
                val pkg = info.packageName ?: return@mapNotNull null
                val uid = info.applicationInfo?.uid ?: return@mapNotNull null
                pkg to uid
            }
            .toMap()
    }.getOrNull()

    override fun label(packageName: String): String? = runCatching {
        val info = packageManager.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(0))
        packageManager.getApplicationLabel(info).toString().trim().takeIf { it.isNotEmpty() }
    }.getOrNull()

    override fun isListening(port: Int): Boolean {
        if (port !in 1..65535) return false
        return runCatching {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)), port), 200)
                true
            }
        }.getOrDefault(false)
    }

    override fun socketOwnerUid(protocol: Int, local: InetSocketAddress, remote: InetSocketAddress): Int? =
        runCatching { connectivity?.getConnectionOwnerUid(protocol, local, remote) }.getOrNull()
}

/** An installed app that can be selected as the phone's loopback SOCKS5 companion. */
data class VpnCompanionApp(
    val packageName: String,
    val label: String,
    val icon: Bitmap? = null,
)

/** Lists selectable companion apps for the picker. Never persisted or uploaded. */
fun interface VpnCompanionAppSource {
    suspend fun load(): List<VpnCompanionApp>
}

class AndroidVpnCompanionAppSource(context: Context) : VpnCompanionAppSource {
    private val appContext = context.applicationContext

    override suspend fun load(): List<VpnCompanionApp> = withContext(Dispatchers.IO) {
        val pm = appContext.packageManager
        val self = appContext.packageName
        val density = appContext.resources.displayMetrics.density
        val iconSize = (48f * density).toInt().coerceAtLeast(1)
        val installed = runCatching {
            pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong()))
        }.getOrDefault(emptyList())
        installed.mapNotNull { info ->
            val pkg = info.packageName
            if (pkg == self) return@mapNotNull null
            val appInfo = info.applicationInfo ?: return@mapNotNull null
            val identity = AppIdentity.from(info) ?: return@mapNotNull null
            if (identity.current.isBlank()) return@mapNotNull null
            val uid = appInfo.uid
            val owners = runCatching { pm.getPackagesForUid(uid)?.toSet() }.getOrNull() ?: return@mapNotNull null
            if (owners != setOf(pkg)) return@mapNotNull null
            val label = runCatching { pm.getApplicationLabel(appInfo).toString().trim() }
                .getOrNull().orEmpty().ifBlank { pkg }
            val icon = runCatching {
                val drawable = appInfo.loadIcon(pm)
                val bitmap = Bitmap.createBitmap(iconSize, iconSize, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bitmap)
                drawable.setBounds(0, 0, iconSize, iconSize)
                drawable.draw(canvas)
                bitmap
            }.getOrNull()
            VpnCompanionApp(pkg, label, icon)
        }.sortedWith(compareBy({ it.label.lowercase(Locale.US) }, { it.packageName }))
    }
}

/** Starts the per-run loopback bridge in front of the selected companion app. */
fun interface VpnBridgeFactory {
    fun start(
        profile: Socks5Profile,
        forbiddenPorts: Set<Int>,
        gateway: VpnCompanionGateway,
        onFailure: (() -> Unit)?,
    ): Socks5Bridge
}

object DefaultVpnBridgeFactory : VpnBridgeFactory {
    override fun start(
        profile: Socks5Profile,
        forbiddenPorts: Set<Int>,
        gateway: VpnCompanionGateway,
        onFailure: (() -> Unit)?,
    ): Socks5Bridge =
        Socks5Bridge.start(
            host = profile.host,
            port = profile.port,
            username = profile.username,
            password = profile.password,
            forbiddenListenerPorts = forbiddenPorts,
            udpEnabled = profile.allowUdp,
            udpRelayOwnerVerified = if (profile.allowUdp) {
                { local, remote -> gateway.verifyRelay(profile, local, remote) }
            } else {
                null
            },
            onFailure = onFailure,
            peerOwnerVerified = { socket -> gateway.verifyPeer(profile, socket) },
        )
}
