package app.taildots.vpn

import app.taildots.core.TailnetStatus
import java.net.IDN
import kotlinx.serialization.Serializable

/** A local-name DNS rule: suffix answered by server through a catalog route. */
@Serializable
data class DnsRule(
    val names: String,
    val server: String,
    val viaRouteId: String = "",
)

/** Read-only tailnet split-DNS route, copied sealed from the control server. */
@Serializable
data class TailnetDnsRoute(
    val names: String,
    val servers: List<String> = emptyList(),
    val applies: Boolean = true,
)

@Serializable
data class TailnetDns(
    val controlUrl: String = "",
    val magicDns: String = "",
    val routes: List<TailnetDnsRoute> = emptyList(),
    val confirmed: Boolean = true,
    val fetchedAt: Long = 0L,
)

// Local-name normalization and strict-routing semantics adapted from Unbraid DnsRules, GPL-3.0-or-later.

object DnsRules {
    const val MAX = 32
    private val LABEL = Regex("[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?")
    private const val FULL_STOPS = ".\u3002\uFF0E\uFF61"
    private const val QUAD_100 = "100.100.100.100"
    private const val BROADCAST = "255.255.255.255"
    private val PUBLIC = setOf(
        "com", "net", "org", "info", "biz", "edu", "gov", "mil", "int", "app", "dev", "xyz", "online", "site", "shop",
        "store", "cloud", "tech", "blog", "me", "io", "ai",
    )

    fun under(name: String, suffix: String): Boolean = name == suffix || name.endsWith(".$suffix")

    fun canonical(name: String): String? {
        val written = name.trim()
        val bare = if (written.isNotEmpty() && written.last() in FULL_STOPS) written.dropLast(1) else written
        val t = runCatching { IDN.toASCII(bare.lowercase()) }.getOrNull() ?: return null
        return t.takeIf { it.length <= 253 && it.isNotEmpty() && it.split('.').all(LABEL::matches) }
    }

    fun refusal(name: String): String? = when {
        name.isEmpty() || name == "." -> "A rule for every name there is can't be made. Add a name ending, such as lan"
        under(name, "localhost") -> "This phone's own names are never looked up, so no rule can answer them"
        under(name, "ts.net") -> "Your tailnet's names are answered through Tailscale already"
        under(name, "arpa") && !under(name, "home.arpa") -> "A name under arpa is a lookup of an address, not a name a rule answers"
        else -> null
    }

    fun publicEnding(name: String): String? {
        if ('.' in name || name !in PUBLIC && !(name.length == 2 && name.all { it in 'a'..'z' })) return null
        return "Every name ending in .$name would be answered by this server. Use a longer ending, such as example.$name, unless that is what you want."
    }

    fun server(raw: String): String? {
        val t = raw.trim()
        if (!Regex("(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)(\\.(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)){3}").matches(t)) return null
        val first = t.substringBefore('.').toInt()
        return t.takeUnless { it == QUAD_100 || it == BROADCAST || first == 0 || first == 127 || first in 224..239 }
    }

    fun validate(rule: DnsRule, setup: VpnSetup, exceptRule: String? = null): String? {
        val name = canonical(rule.names) ?: return "Enter a valid name ending, such as lan or home.arpa."
        refusal(name)?.let { return it }
        val existing = setup.dnsRules.firstOrNull { it.names == name && it.names != exceptRule }
        if (existing != null) return "You already have a rule for $name. Edit that one instead."
        if (rule.names != exceptRule && name !in setup.dnsRules.map { it.names } && setup.dnsRules.size >= MAX) {
            return "You can keep up to $MAX local names."
        }
        server(rule.server) ?: return "Enter a valid IPv4 server address."
        val route = setup.route(rule.viaRouteId) ?: return "Pick a Tailnet or WireGuard route for this name."
        if (route.kind != ROUTE_KIND_TAILNET && route.kind != ROUTE_KIND_WIREGUARD) {
            return "Pick a Tailnet or WireGuard route for this name."
        }
        if (route.kind == ROUTE_KIND_WIREGUARD) {
            val wg = route.wg ?: return "That WireGuard route has no config."
            val ip = server(rule.server) ?: return "Enter a valid IPv4 server address."
            if (!fits(ip, wg.allowedIps)) return "The server isn't reached through that WireGuard route."
        }
        return null
    }

    private fun fits(ip: String, ranges: List<String>): Boolean {
        val a = Compiler.ipv4(ip)?.first ?: return false
        if (ranges.any { Compiler.ipv4(it)?.let { (base, len) -> (a xor base) shr (32 - len) == 0L } == true }) return true
        return false
    }

    fun withRule(setup: VpnSetup, rule: DnsRule, originalName: String? = null): VpnSetup {
        val canonicalName = canonical(rule.names) ?: throw IllegalArgumentException("Enter a valid name ending.")
        val updated = rule.copy(names = canonicalName, server = server(rule.server) ?: throw IllegalArgumentException("Enter a valid IPv4 server address."))
        val rules = setup.dnsRules.toMutableList()
        if (originalName != null) {
            val index = rules.indexOfFirst { it.names == originalName }
            if (index >= 0) rules[index] = updated else rules += updated
        } else {
            rules.removeAll { it.names == canonicalName }
            rules += updated
        }
        return setup.copy(dnsRules = rules)
    }

    fun removeRule(setup: VpnSetup, name: String): VpnSetup = setup.copy(dnsRules = setup.dnsRules.filterNot { it.names == name })

    fun referencingRoutes(setup: VpnSetup, routeId: String): List<String> =
        setup.dnsRules.filter { it.viaRouteId == routeId }.map { it.names }.sorted()

    fun effective(setup: VpnSetup, tailscale: Boolean, tailnetStatus: TailnetStatus? = null): List<DnsRule> {
        val own = setup.dnsRules.map { rule ->
            val route = setup.route(rule.viaRouteId)
            if (route == null || (route.kind != ROUTE_KIND_WIREGUARD && route.kind != ROUTE_KIND_TAILNET) || server(rule.server) == null) {
                DnsRule(rule.names, "", "")
            } else if (route.kind == ROUTE_KIND_WIREGUARD) {
                val wg = route.wg
                if (wg == null || !fits(rule.server, wg.allowedIps)) DnsRule(rule.names, "", "") else rule
            } else rule
        }
        val copy = setup.tailnetDnsCopy
        if (!setup.tailnetDnsToggle || !tailscale || copy == null) return own
        if (!copy.confirmed) return own + copy.routes.filter { r -> r.applies && r.names != "." && r.servers.isNotEmpty() && (own.map { it.names } + listOfNotNull("ts.net", tailnetStatus?.magicDnsSuffix?.trim()?.trim('.')?.takeIf { it.isNotEmpty() })).none { under(r.names, it) } }.map { DnsRule(it.names, "", "") }
        val tsNames = listOfNotNull("ts.net", tailnetStatus?.magicDnsSuffix?.trim()?.trim('.')?.takeIf { it.isNotEmpty() })
        val extra = copy.routes.filter { r ->
            r.applies && r.names != "." && !r.names.endsWith(".in-addr.arpa") && !r.names.endsWith(".ip6.arpa") &&
                (own.map { it.names } + tsNames).none { under(r.names, it) }
        }.map { r ->
            val resolver = r.servers.firstOrNull()?.let { server(it.removeSuffix(":53")) }
            if (resolver == null) DnsRule(r.names, "", "") else DnsRule(r.names, resolver, "tailnet")
        }
        return own + extra
    }

    fun answer(name: String, setup: VpnSetup, tailscale: Boolean, tailnetStatus: TailnetStatus? = null): DnsRule? {
        val n = name.lowercase().trimEnd('.')
        return effective(setup, tailscale, tailnetStatus).filter { under(n, it.names) }.maxByOrNull { it.names.length }
    }
}
