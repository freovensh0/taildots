package app.taildots.stats

import app.taildots.vpn.VpnPhase
import app.taildots.vpn.VpnRoute
import app.taildots.vpn.VpnSetup
import java.security.MessageDigest
import java.util.Locale

// Derived from Unbraid vpn StatsCollector and StatsLabels behavior, GPL-3.0-or-later.

data class CollectorConnection(
    val id: String,
    val uid: Int,
    val packageNames: List<String>,
    val outbound: String,
    val upload: Long,
    val download: Long,
    val startedAt: Long = 0L,
    val host: String? = null,
)

data class CollectorTraffic(
    val connectionId: String,
    val exitId: String,
    val siteKey: String?,
    val appKey: String,
    val upload: Long,
    val download: Long,
    val serverName: String? = null,
)

data class CollectorTick(
    val appKey: String,
    val exitKey: String,
    val upload: Long,
    val download: Long,
    val siteKey: String? = null,
    val serverName: String? = null,
    val appLabel: String? = null,
    val appShared: Boolean = false,
)

class StatsCollectorModel(
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val routeKey: (VpnRoute) -> String = { StatsStore.routeKey(it) },
) {
    private data class Seen(val upload: Long, val download: Long, val exitKey: String)

    private val seen = LinkedHashMap<String, Seen>()
    private var generation = 0

    fun beginGeneration(now: Long = clock()): Int {
        generation++
        seen.clear()
        return generation
    }

    fun currentGeneration(): Int = generation

    fun onEvent(gen: Int, connections: List<CollectorConnection>, setup: VpnSetup?): List<CollectorTick> {
        if (gen != generation) return emptyList()
        val out = mutableListOf<CollectorTick>()
        val present = connections.mapTo(HashSet()) { it.id }
        val iterator = seen.keys.iterator()
        while (iterator.hasNext()) if (iterator.next() !in present) iterator.remove()
        for (connection in connections) {
            if (connection.upload < 0 || connection.download < 0) continue
            val exits = outboundRoute(setup, connection.outbound)
            val exitKey = exits?.let { routeKey(it) } ?: connection.outbound.ifBlank { "direct" }
            val previous = seen[connection.id]
            val baseUp = if (previous == null) 0L else previous.upload
            val baseDown = if (previous == null) 0L else previous.download
            seen[connection.id] = Seen(connection.upload, connection.download, exitKey)
            if (previous != null && previous.exitKey == exitKey && connection.upload < previous.upload) {
                // A reset counter on the same connection id: drop the replay to avoid negative deltas.
                seen[connection.id] = Seen(connection.upload, connection.download, exitKey)
                continue
            }
            val up = (connection.upload - baseUp).coerceAtLeast(0L)
            val down = (connection.download - baseDown).coerceAtLeast(0L)
            if (up == 0L && down == 0L) continue
            val pkg = connection.packageNames.firstOrNull { it.isNotBlank() }
            val appKey = pkg ?: "uid:${connection.uid}"
            val site = siteKey(setup, connection)
            out += CollectorTick(
                appKey = appKey,
                exitKey = exitKey,
                upload = up,
                download = down,
                siteKey = site,
                serverName = exits?.let { serverName(it) },
                appLabel = if (pkg != null) null else null,
                appShared = connection.packageNames.size > 1,
            )
        }
        return out
    }

    fun flush(tick: CollectorTick, store: StatsStore, now: Long = clock()) {
        val day = StatsStore.dayIndex(now)
        val hour = StatsStore.hourIndex(now)
        store.putExitLabel(tick.exitKey, "VPN", tick.exitKey.substringBefore('@'), tick.siteKey?.removePrefix("site:").orEmpty())
        store.recordHour(hour, tick.exitKey, tick.upload, tick.download, now)
        store.recordDaily(day, tick.siteKey ?: tick.appKey, tick.exitKey, tick.upload, tick.download, now)
        tick.serverName?.let { store.recordServer(day, tick.exitKey, it, tick.upload + tick.download, now) }
        if (!tick.appKey.startsWith("site:")) store.putAppName(tick.appKey, tick.appKey, tick.appShared)
    }

    fun outboundRoute(setup: VpnSetup?, outbound: String): VpnRoute? {
        setup ?: return null
        val tag = outbound.trim()
        if (tag.isEmpty()) return null
        return setup.routes.firstOrNull { "r-${it.id}" == tag || it.name == tag || it.id == tag }
            ?: setup.routes.firstOrNull { tag.contains(it.id) }
    }

    fun routeKey(route: VpnRoute): String? = if (route.kind.isBlank()) null else routeKey.invoke(route)

    private fun serverName(route: VpnRoute): String? = when (route.kind) {
        app.taildots.vpn.ROUTE_KIND_PROVIDER -> route.providerLocation?.label?.takeIf { it.isNotBlank() }
        app.taildots.vpn.ROUTE_KIND_TAILNET -> route.name.takeIf { it.isNotBlank() }
        app.taildots.vpn.ROUTE_KIND_TAILSCALE_EXIT -> (route.exitNodeName ?: route.name).takeIf { it.isNotBlank() }
        else -> route.name.takeIf { it.isNotBlank() }
    }

    private fun siteKey(setup: VpnSetup?, connection: CollectorConnection): String? {
        val host = connection.host?.lowercase(Locale.US)?.trimEnd('.') ?: return null
        val active = setup?.activeProfile ?: return null
        val match = app.taildots.vpn.Sites.match(host, active.sites.keys) ?: return null
        return "site:$match"
    }
}

object StatsLabels {
    fun routeLabel(route: VpnRoute): String = when (route.kind) {
        app.taildots.vpn.ROUTE_KIND_WIREGUARD -> "WireGuard · ${sanitize(route.name)}"
        app.taildots.vpn.ROUTE_KIND_OPENVPN -> "OpenVPN · ${sanitize(route.name)}"
        app.taildots.vpn.ROUTE_KIND_SHADOWSOCKS -> "Shadowsocks · ${sanitize(route.name)}"
        app.taildots.vpn.ROUTE_KIND_SOCKS5 -> "SOCKS5 · ${sanitize(route.name)}"
        app.taildots.vpn.ROUTE_KIND_PROVIDER -> providerLabel(route)
        app.taildots.vpn.ROUTE_KIND_CONFIG -> "Config · ${sanitize(route.name)}"
        app.taildots.vpn.ROUTE_KIND_TAILNET -> "Tailnet"
        app.taildots.vpn.ROUTE_KIND_TAILSCALE_EXIT -> "Exit node · ${sanitize(route.exitNodeName ?: route.name)}"
        else -> sanitize(route.name)
    }

    private fun providerLabel(route: VpnRoute): String {
        val provider = app.taildots.vpn.provider.Providers.short(route.provider.orEmpty())
        val place = route.providerLocation?.let { it.city ?: it.country }?.takeIf { it.isNotBlank() }
        return if (place != null) "$provider · $place" else provider
    }

    fun sanitize(raw: String): String = raw.filterNot { it.isISOControl() }.trim().take(48).ifBlank { "Route" }

    fun directLabel(defaultRouteId: String?): String = if (defaultRouteId == app.taildots.vpn.DIRECT) "Direct" else "VPN"

    fun otherSystemTraffic(): String = "Other system traffic"
}

fun SpeedTestResult.safeGroup(): String = group.ifBlank { at.toString() }

fun routeCarrierDigest(route: VpnRoute): String {
    val identity = listOfNotNull(
        route.kind, route.name, route.provider, route.providerProtocol,
        route.providerPin?.host, route.providerPin?.name, route.providerLocation?.label,
        route.wg?.endpoint, route.wg?.publicKey, route.ss?.server, route.ss?.port?.toString(),
        route.socks5?.packageName, route.socks5?.port?.toString(),
        route.config?.protocol, route.config?.server, route.config?.port?.toString(),
        route.exitNodeId, route.via, route.viaNative.toString(),
    ).joinToString("|")
    return MessageDigest.getInstance("SHA-256").digest(identity.toByteArray()).joinToString("") { "%02x".format(it) }.take(12)
}
