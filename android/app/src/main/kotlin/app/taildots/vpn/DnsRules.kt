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

@Serializable
data class TailnetDnsResolver(
    val addr: String,
    val tailnet: Boolean = false,
    val useWithExitNode: Boolean = false,
)

/** Read-only tailnet split-DNS route, copied sealed from the control server. */
@Serializable
data class TailnetDnsRoute(
    val names: String,
    val servers: List<String> = emptyList(),
    val applies: Boolean = true,
    val tailnet: Boolean = false,
    val useWithExitNode: Boolean = false,
    val resolvers: List<TailnetDnsResolver> = emptyList(),
)

@Serializable
data class TailnetDns(
    val controlUrl: String = "",
    val magicDns: String = "",
    val routes: List<TailnetDnsRoute> = emptyList(),
    val confirmed: Boolean = true,
    val fetchedAt: Long = 0L,
    val tailnet: String = "",
    val user: String = "",
)

// Local-name normalization and strict-routing semantics adapted from Unbraid DnsRules, GPL-3.0-or-later.

object DnsRules {
    const val MAX = 32
    const val TAILNET_DNS = "100.100.100.100"
    const val VIA_TAILNET = "tailnet"
    private val LABEL = Regex("[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?")
    private const val FULL_STOPS = ".\u3002\uFF0E\uFF61"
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

    fun refusal(name: String, magicDns: String = ""): String? {
        val magic = magicDns.trim().trim('.').lowercase()
        return when {
            name.isEmpty() || name == "." -> "A rule for every name there is can't be made. Add a name ending, such as lan"
            under(name, "localhost") -> "This phone's own names are never looked up, so no rule can answer them"
            under(name, "ts.net") -> "Your tailnet's names are answered through Tailscale already"
            magic.isNotEmpty() && under(name, magic) -> "Your tailnet's names are answered through Tailscale already"
            under(name, "arpa") && !under(name, "home.arpa") -> "A name under arpa is a lookup of an address, not a name a rule answers"
            else -> null
        }
    }

    fun publicEnding(name: String): String? {
        if ('.' in name || name !in PUBLIC && !(name.length == 2 && name.all { it in 'a'..'z' })) return null
        return "Every name ending in .$name would be answered by this server. Use a longer ending, such as example.$name, unless that is what you want."
    }

    fun server(raw: String): String? {
        val t = raw.trim()
        if (!Regex("(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)(\\.(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)){3}").matches(t)) return null
        val first = t.substringBefore('.').toInt()
        return t.takeUnless { it == TAILNET_DNS || it == BROADCAST || first == 0 || first == 127 || first in 224..239 }
    }

    fun resolver(addr: String): String? = server(addr.trim().removeSuffix(":53"))

    fun reaches(ip: String, ranges: List<String>): Boolean {
        val a = Compiler.ipv4(ip)?.first ?: return false
        return ranges.any { Compiler.ipv4(it)?.let { (base, len) -> (a xor base) shr (32 - len) == 0L } == true }
    }

    fun isPrivate(ip: String): Boolean =
        reaches(ip, listOf("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "100.64.0.0/10"))

    fun tailnetRanges(status: TailnetStatus?): List<String> {
        if (status == null) return emptyList()
        val raw = status.ranges.filter { it.isNotBlank() }.toMutableList()
        if ("100.64.0.0/10" !in raw) raw += "100.64.0.0/10"
        return raw
    }

    fun magicDns(status: TailnetStatus?, copy: TailnetDns?): String =
        (status?.magicDnsSuffix?.trim()?.trim('.')?.takeIf { it.isNotEmpty() }
            ?: copy?.magicDns?.trim()?.trim('.')).orEmpty().lowercase()

    /** Checks a stored or new rule, using the tailnet ranges when Tailscale status is known. */
    fun validate(
        rule: DnsRule,
        setup: VpnSetup,
        exceptRule: String? = null,
        tailnetStatus: TailnetStatus? = null,
    ): String? {
        val magic = magicDns(tailnetStatus, setup.tailnetDnsCopy)
        val name = canonical(rule.names) ?: return "Enter a valid name ending, such as lan or home.arpa."
        refusal(name, magic)?.let { return it }
        val existing = setup.dnsRules.firstOrNull { it.names == name && it.names != exceptRule }
        if (existing != null) return "You already have a rule for $name. Edit that one instead."
        if (rule.names != exceptRule && name !in setup.dnsRules.map { it.names } && setup.dnsRules.size >= MAX) {
            return "You can keep up to $MAX local names."
        }
        return storedProblem(rule, setup, tailnetStatus)
    }

    /** Route, server and reachability checks shared by saving and showing a stored rule. */
    fun storedProblem(rule: DnsRule, setup: VpnSetup, tailnetStatus: TailnetStatus? = null): String? {
        val magic = magicDns(tailnetStatus, setup.tailnetDnsCopy)
        val name = canonical(rule.names) ?: return "Enter a valid name ending, such as lan or home.arpa."
        refusal(name, magic)?.let { return it }
        val ip = server(rule.server) ?: return "Enter a valid IPv4 server address."
        val route = setup.route(rule.viaRouteId) ?: return "Pick a Tailnet or WireGuard route for this name."
        if (route.kind != ROUTE_KIND_TAILNET && route.kind != ROUTE_KIND_WIREGUARD) {
            return "Pick a Tailnet or WireGuard route for this name."
        }
        if (route.kind == ROUTE_KIND_WIREGUARD) {
            val wg = route.wg ?: return "That WireGuard route has no config."
            if (!reaches(ip, wg.allowedIps)) return "The server isn't reached through that WireGuard route."
        } else if (tailnetStatus?.isRunning == true) {
            val ranges = tailnetRanges(tailnetStatus)
            if (ranges.isNotEmpty() && !reaches(ip, ranges)) return "The server isn't reached through that Tailnet route."
        }
        return null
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

    /** Catalog routes a local-name rule activates even when no app, website or default names them. */
    fun activeRouteIds(setup: VpnSetup): List<String> {
        val ids = linkedSetOf<String>()
        for (rule in setup.dnsRules) {
            val route = setup.route(rule.viaRouteId) ?: continue
            if (route.kind == ROUTE_KIND_WIREGUARD || route.kind == ROUTE_KIND_TAILNET) ids += route.id
        }
        val copy = setup.tailnetDnsCopy ?: return ids.toList()
        if (!setup.tailnetDnsToggle || !copy.confirmed) return ids.toList()
        val ownNames = setup.dnsRules.map { it.names }
        val magic = copy.magicDns.trim().trim('.').lowercase()
        val tsNames = listOf("ts.net") + if (magic.isNotEmpty()) listOf(magic) else emptyList()
        for (route in copy.routes) {
            if (TsDns.isReverse(route.names) || route.names == "." || !route.applies) continue
            if (tsNames.any { under(route.names, it) }) continue
            if (ownNames.any { under(route.names, it) }) continue
            val decision = tailnetDecision(route, setup)
            if (decision.server.isBlank()) continue
            if (decision.viaRouteId == VIA_TAILNET) {
                setup.routes.firstOrNull { it.kind == ROUTE_KIND_TAILNET }?.let { ids += it.id }
            } else {
                setup.route(decision.viaRouteId)?.let { ids += it.id }
            }
        }
        return ids.toList()
    }

    /** Inline name error for the add/edit sheet, ignoring a blank field until Save is pressed. */
    fun namesError(setup: VpnSetup, raw: String, editing: String? = null, tailnetStatus: TailnetStatus? = null): String? {
        if (raw.isBlank()) return null
        val magic = magicDns(tailnetStatus, setup.tailnetDnsCopy)
        val name = canonical(raw) ?: return "Enter a valid name ending, such as lan or home.arpa."
        refusal(name, magic)?.let { return it }
        val existing = setup.dnsRules.firstOrNull { it.names == name && it.names != editing }
        return if (existing != null) "You already have a rule for $name. Edit that one instead." else null
    }

    /** Inline server error for the add/edit sheet, checking reachability through the picked tunnel. */
    fun serverError(
        setup: VpnSetup,
        rawServer: String,
        viaRouteId: String,
        tailnetStatus: TailnetStatus? = null,
        before: DnsRule? = null,
    ): String? {
        if (rawServer.isBlank()) return null
        val ip = server(rawServer) ?: return "Enter a valid IPv4 server address."
        if (before != null && ip == server(before.server) && viaRouteId == before.viaRouteId) return null
        val route = setup.route(viaRouteId) ?: return "Pick a Tailnet or WireGuard route for this name."
        return when (route.kind) {
            ROUTE_KIND_WIREGUARD -> {
                val wg = route.wg ?: return "That WireGuard route has no config."
                if (!reaches(ip, wg.allowedIps)) "The server isn't reached through that WireGuard route." else null
            }
            ROUTE_KIND_TAILNET -> {
                if (tailnetStatus?.isRunning != true) null
                else if (!reaches(ip, tailnetRanges(tailnetStatus))) "The server isn't reached through that Tailnet route." else null
            }
            else -> "Pick a Tailnet or WireGuard route for this name."
        }
    }

    /** Why deleting [rule] lets a broader user rule or a tailnet rule answer its names, or null. */
    fun deleteTakeoverNote(
        rule: DnsRule,
        setup: VpnSetup,
        tailscale: Boolean,
        tailnetStatus: TailnetStatus? = null,
    ): String? {
        val after = setup.copy(dnsRules = setup.dnsRules.filterNot { it.names == rule.names })
        val rules = effective(after, tailscale, tailnetStatus)
        val ownCount = after.dnsRules.size
        val own = rules.take(ownCount)
        val winnerOwn = own.filter {
            it.server.isNotBlank() && it.viaRouteId.isNotBlank() && under(rule.names, it.names)
        }.maxByOrNull { it.names.length }
        if (winnerOwn != null) return "Your rule for ${winnerOwn.names} will answer these names."
        val tailnet = rules.drop(ownCount)
        val winner = tailnet.filter {
            it.server.isNotBlank() && it.viaRouteId.isNotBlank() && under(rule.names, it.names)
        }.maxByOrNull { it.names.length }
        if (winner != null) {
            val label = if (winner.server == TAILNET_DNS) "Tailscale" else winner.server
            return "Your tailnet's rule ($label) will be used instead."
        }
        val under = tailnet.filter {
            it.server.isNotBlank() && it.viaRouteId.isNotBlank() && under(it.names, rule.names)
        }
        return when (under.size) {
            0 -> null
            1 -> {
                val label = if (under[0].server == TAILNET_DNS) "Tailscale" else under[0].server
                "Your tailnet's rule for ${under[0].names} ($label) will be used instead."
            }
            else -> "Your tailnet's rules (${under.joinToString(", ") { it.names }}) will be used instead."
        }
    }

    fun resolvers(route: TailnetDnsRoute): List<TailnetDnsResolver> =
        route.resolvers.ifEmpty {
            route.servers.map { TailnetDnsResolver(it, route.tailnet, route.useWithExitNode) }
        }

    data class TailnetRuleDecision(
        val server: String,
        val viaRouteId: String,
        val problem: String? = null,
        val noExit: Boolean = false,
        val signIn: Boolean = false,
    )

    fun exitRouteId(setup: VpnSetup, unusable: Set<String> = emptySet()): String? {
        val profile = setup.activeProfile ?: return null
        val id = profile.defaultRouteId?.takeIf { it.isNotBlank() && it != DIRECT && it != BLOCK && it !in unusable } ?: return null
        val route = setup.route(id) ?: return null
        if (route.providerUnavailable != null || route.configUnavailable != null) return null
        return id
    }

    /** Tailnet route [route] as the compiler runs it: a server and route, or a fail-closed refusal reason. */
    fun tailnetDecision(
        route: TailnetDnsRoute,
        setup: VpnSetup,
        tailnetStatus: TailnetStatus? = null,
        unusable: Set<String> = emptySet(),
    ): TailnetRuleDecision {
        val list = resolvers(route)
        if (list.isEmpty()) return TailnetRuleDecision(TAILNET_DNS, VIA_TAILNET)
        var noExit = false
        var outside: String? = null
        for (resolver in list) {
            val addr = resolver.addr.trim()
            if (addr.isEmpty()) break
            val ip = resolver(addr)
            if (ip == null) {
                if (resolver.tailnet) break else continue
            }
            if (resolver.tailnet) return TailnetRuleDecision(ip, VIA_TAILNET)
            if (isPrivate(ip)) {
                if (outside == null) outside = ip
                continue
            }
            val exitId = exitRouteId(setup, unusable)
            if (exitId != null) return TailnetRuleDecision(ip, exitId)
            noExit = true
        }
        val profile = setup.activeProfile
        val defaultId = profile?.defaultRouteId
        val defaultRoute = setup.route(defaultId)
        val problem = when {
            outside != null -> "$outside isn't reached through Tailscale"
            noExit && defaultId == DIRECT -> "your default route is Direct"
            noExit && defaultId == BLOCK -> "your default route is Block"
            noExit -> "${defaultRoute?.name ?: "your default route"} has no tunnel right now"
            else -> "taildots can't use this kind of server"
        }
        return TailnetRuleDecision("", "", problem, noExit = noExit)
    }

    fun effective(
        setup: VpnSetup,
        tailscale: Boolean,
        tailnetStatus: TailnetStatus? = null,
        unusable: Set<String> = emptySet(),
    ): List<DnsRule> {
        val own = setup.dnsRules.map { rule ->
            val route = setup.route(rule.viaRouteId)
            val ip = server(rule.server)
            when {
                ip == null || route == null -> DnsRule(rule.names, "", "")
                route.kind == ROUTE_KIND_WIREGUARD -> {
                    val wg = route.wg
                    if (wg == null || !reaches(ip, wg.allowedIps)) DnsRule(rule.names, "", "") else rule
                }
                route.kind == ROUTE_KIND_TAILNET -> {
                    val ranges = tailnetRanges(tailnetStatus)
                    if (!tailscale || tailnetStatus == null || !tailnetStatus.isRunning || ranges.isEmpty() || !reaches(ip, ranges)) {
                        DnsRule(rule.names, "", "")
                    } else rule
                }
                else -> DnsRule(rule.names, "", "")
            }
        }
        val copy = setup.tailnetDnsCopy ?: return own
        if (!setup.tailnetDnsToggle) return own
        val configuredControl = tailnetStatus?.controlUrl
        if (configuredControl != null && !TsDns.sameServer(configuredControl, copy.controlUrl)) return own
        val tsNames = listOfNotNull("ts.net", magicDns(tailnetStatus, copy).takeIf { it.isNotEmpty() })
        val ownNames = setup.dnsRules.map { it.names }
        val extra = mutableListOf<DnsRule>()
        for (route in copy.routes) {
            val reverse = TsDns.isReverse(route.names)
            if (reverse) {
                if (route.servers.isNotEmpty() || route.resolvers.isNotEmpty()) extra += DnsRule(route.names, "", "")
                continue
            }
            if (route.names == "." || !route.applies) continue
            if (tsNames.any { under(route.names, it) }) continue
            if (ownNames.any { under(route.names, it) }) continue
            if (!copy.confirmed) {
                extra += DnsRule(route.names, "", "")
                continue
            }
            if (!tailscale) continue
            val decision = tailnetDecision(route, setup, tailnetStatus, unusable)
            extra += DnsRule(route.names, decision.server, decision.viaRouteId)
        }
        return own + extra
    }

    fun answer(name: String, setup: VpnSetup, tailscale: Boolean, tailnetStatus: TailnetStatus? = null): DnsRule? {
        val n = name.lowercase().trimEnd('.')
        if (tailscale) {
            val copy = setup.tailnetDnsCopy
            val tsNames = listOfNotNull("ts.net", magicDns(tailnetStatus, copy).takeIf { it.isNotEmpty() })
            if (tsNames.any { under(n, it) }) return null
        }
        return effective(setup, tailscale, tailnetStatus).filter { under(n, it.names) }.maxByOrNull { it.names.length }
    }
}
