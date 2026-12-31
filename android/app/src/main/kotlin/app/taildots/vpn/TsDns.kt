package app.taildots.vpn

import java.net.URI
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

// Tailnet split-DNS report parsing and publishing, adapted from Unbraid TsDns, GPL-3.0-or-later.

object TsDns {
    const val MAX_ROUTES = 64
    const val MAX_SERVERS = 4
    private const val MAX_ADDR = 255
    private const val OFFICIAL = "https://controlplane.tailscale.com"
    private val REVERSE = listOf("in-addr.arpa", "ip6.arpa")
    private val json = Json { ignoreUnknownKeys = true }

    @Serializable
    private class Report(
        val available: Boolean = false,
        val controlURL: String = "",
        val tailnet: String = "",
        val selfUser: String = "",
        val magicDNSSuffix: String = "",
        val routes: List<Route>? = null,
    )

    @Serializable
    private class Route(val domain: String = "", val resolvers: List<Resolver> = emptyList())

    @Serializable
    private class Resolver(val addr: String = "", val tailnet: Boolean = false, val useWithExitNode: Boolean = false)

    fun isReverse(names: String): Boolean = REVERSE.any { DnsRules.under(names, it) }

    fun parse(text: String?): TailnetDns? {
        val r = text?.let { runCatching { json.decodeFromString<Report>(it) }.getOrNull() } ?: return null
        val routes = r.routes?.takeIf { r.available && r.controlURL.isNotBlank() } ?: return null
        val magic = r.magicDNSSuffix.trim().trim('.').lowercase()
        val kept = routes.mapNotNull { route ->
            val raw = route.domain.trim()
            val names = (if (raw == ".") "." else DnsRules.canonical(raw)) ?: return@mapNotNull null
            if (isReverse(names) && route.resolvers.isEmpty()) return@mapNotNull null
            val resolvers = route.resolvers.take(MAX_SERVERS).map {
                TailnetDnsResolver(
                    addr = it.addr.trim().takeIf { a -> a.length <= MAX_ADDR }.orEmpty(),
                    tailnet = it.tailnet,
                    useWithExitNode = it.useWithExitNode,
                )
            }
            val applies = names != "." && (resolvers.isEmpty() || names != magic && DnsRules.refusal(names) == null)
            TailnetDnsRoute(
                names = names,
                servers = resolvers.map { it.addr },
                applies = applies,
                tailnet = resolvers.any { it.tailnet },
                useWithExitNode = resolvers.any { it.useWithExitNode },
                resolvers = resolvers,
            )
        }
        val sorted = kept.sortedWith(compareBy<TailnetDnsRoute>({ it.names }, { it.servers.size }, { it.servers.toString() })).distinctBy { it.names }
        val (reverse, ordinary) = sorted.partition { isReverse(it.names) }
        return TailnetDns(
            controlUrl = r.controlURL.trim(),
            magicDns = r.magicDNSSuffix.trim(),
            routes = ordinary.take(MAX_ROUTES) + reverse.take(MAX_ROUTES),
            confirmed = true,
            fetchedAt = System.currentTimeMillis(),
            tailnet = r.tailnet.trim(),
            user = r.selfUser.trim(),
        )
    }

    fun sameServer(configured: String?, reported: String): Boolean {
        val r = https(reported) ?: return false
        val c = https(configured ?: OFFICIAL) ?: return false
        val host = if (tailscaleHost(c.host)) tailscaleHost(r.host) else c.host == r.host
        return host && c.port == r.port && path(c.url) == path(r.url)
    }

    private fun tailscaleHost(host: String?): Boolean = host in setOf("controlplane.tailscale.com", "login.tailscale.com")

    private fun https(raw: String): HttpsEndpoint? {
        val uri = runCatching { URI(raw.trim()) }.getOrNull() ?: return null
        if (!uri.scheme.equals("https", true) || uri.host.isNullOrBlank() || uri.rawQuery != null || uri.rawFragment != null) return null
        val port = if (uri.port == -1) 443 else uri.port
        if (port !in 1..65535) return null
        return HttpsEndpoint(raw.trim(), uri.host.lowercase(), port)
    }

    private fun path(url: String): String = runCatching { URI(url).rawPath.orEmpty().trimEnd('/') }.getOrDefault("")

    private data class HttpsEndpoint(val url: String, val host: String, val port: Int)

    fun publish(setup: VpnSetup, parsed: TailnetDns?, status: String, live: Boolean, lost: Boolean = false, configuredControl: String? = null): VpnSetup {
        val old = setup.tailnetDnsCopy
        if (old != null && !sameServer(configuredControl, old.controlUrl)) {
            return setup.copy(tailnetDnsCopy = null)
        }
        if (!live) return setup
        val next = when {
            lost || status == "needs_login" || status == "needs_machine_auth" ->
                old?.takeIf { it.confirmed }?.copy(confirmed = false) ?: return setup
            status != "running" -> return setup
            parsed != null && sameServer(configuredControl, parsed.controlUrl) -> sticky(old, parsed)
            else -> return setup
        }
        return if (next == old) setup else setup.copy(tailnetDnsCopy = next)
    }

    private fun sticky(old: TailnetDns?, new: TailnetDns): TailnetDns {
        if (old != null && !old.confirmed && !sameIdentity(old, new)) return new
        return new.copy(routes = new.routes.map { route ->
            val previous = old?.routes?.firstOrNull { it.names == route.names }
                ?.let(DnsRules::resolvers)
                .orEmpty()
                .filter { it.tailnet }
                .map { DnsRules.resolver(it.addr) ?: it.addr }
            val resolvers = DnsRules.resolvers(route).map { resolver ->
                val id = DnsRules.resolver(resolver.addr) ?: resolver.addr
                if (!resolver.tailnet && id.isNotEmpty() && id in previous) resolver.copy(tailnet = true) else resolver
            }
            route.copy(
                servers = resolvers.map { it.addr },
                resolvers = resolvers,
                tailnet = resolvers.any { it.tailnet },
                useWithExitNode = resolvers.any { it.useWithExitNode },
            )
        })
    }

    private fun sameIdentity(a: TailnetDns, b: TailnetDns): Boolean =
        a.tailnet.isNotBlank() && a.tailnet == b.tailnet && a.user.isNotBlank() && a.user == b.user
}
