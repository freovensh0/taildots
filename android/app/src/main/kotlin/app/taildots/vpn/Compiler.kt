package app.taildots.vpn

import app.taildots.core.TailnetStatus
import app.taildots.core.TailscaleLoopback
import app.taildots.vpn.provider.Disguise
import app.taildots.vpn.provider.OvpnProviderLink
import app.taildots.vpn.provider.ProviderLocation
import app.taildots.vpn.provider.ProviderServer
import app.taildots.vpn.provider.ProviderStore
import app.taildots.vpn.provider.ResolvedProvider
import app.taildots.vpn.provider.Providers
import app.taildots.vpn.provider.SsHop
import app.taildots.vpn.provider.WgProviderLink
import app.taildots.vpn.provider.mtuValue
import app.taildots.vpn.Filters
import app.taildots.vpn.FilterDns
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

// Derived from Unbraid vpn Compiler, GPL-3.0-or-later.

open class VpnCompileException(message: String) : Exception(message)

class MissingDefault(message: String) : VpnCompileException(message)

data class CompiledRoute(
    val tag: String,
    val endpoints: List<JsonObject> = emptyList(),
    val outbounds: List<JsonObject> = emptyList(),
    val dnsServers: List<JsonObject> = emptyList(),
    val dnsRules: List<JsonObject> = emptyList(),
)

fun interface RouteCompiler {
    fun compile(route: VpnRoute): CompiledRoute
}

data class TailscaleCompileContext(
    val loopback: TailscaleLoopback,
    val status: TailnetStatus,
)

data class CompileInput(
    val setup: VpnSetup,
    val selfPackage: String,
    val lockdown: Boolean = false,
    val cacheFile: String = "",
    val profile: VpnProfile? = null,
    val tailscale: TailscaleCompileContext? = null,
    val socksBridges: Map<String, Compiler.SocksBridge> = emptyMap(),
    val socksProblems: Map<String, String> = emptyMap(),
    val apps: VpnCompanionGateway? = null,
    val appPlan: VpnAppPlan? = null,
    val deviceApps: Boolean = false,
    val providerLinks: Map<String, ResolvedProvider> = emptyMap(),
    val providerUnavailable: Map<String, String> = emptyMap(),
    val fakeBlock: Int = 0,
)

class Compiler(
    private val routeCompilers: Map<String, RouteCompiler> = emptyMap(),
) {
    /** Ephemeral credentials for the engine's connection to the local SOCKS5 bridge. */
    data class SocksBridge(
        val port: Int,
        val username: String,
        val password: String,
        val allowUdp: Boolean = false,
    ) {
        override fun toString(): String = "SocksBridge(port=$port)"
    }

    private fun isBuiltIn(kind: String): Boolean = kind in setOf(
        ROUTE_KIND_WIREGUARD, ROUTE_KIND_OPENVPN, ROUTE_KIND_SHADOWSOCKS, ROUTE_KIND_SOCKS5,
    )


    fun compile(input: CompileInput): String {
        val setup = input.setup
        val profile = input.profile ?: setup.activeProfile
            ?: throw MissingDefault("No VPN profile is selected. Save or select a profile in VPN.")
        val catalogExitIds = setup.routes
            .filter { it.kind == ROUTE_KIND_TAILSCALE_EXIT }
            .mapNotNull { it.exitNodeId?.trim()?.takeIf(String::isNotEmpty) }
            .distinct()
        if (catalogExitIds.size > 1) {
            throw VpnCompileException("Only one Tailscale exit node can be configured. Remove routes for the other exit node.")
        }
        val defaultId = profile.defaultRouteId?.takeIf { it.isNotBlank() }
            ?: throw MissingDefault("No default route is selected for this profile. Choose a default route in VPN.")
        val appPlan = input.appPlan ?: if (input.deviceApps || input.apps != null) {
            VpnApps.plan(setup, profile, input.apps, input.lockdown, input.selfPackage)
        } else {
            VpnApps.unchecked(setup, profile, input.lockdown, input.selfPackage)
        }
        appPlan.problems.values.firstOrNull()?.let { throw VpnCompileException(it) }
        val localRules = DnsRules.effective(
            setup,
            tailscale = input.tailscale?.status?.isRunning == true,
            tailnetStatus = input.tailscale?.status,
        )
        val blockedSites = profile.sites.filterValues { it == BLOCK }
        val filteredSites = profile.sites
            .filterValues { it != BLOCK }
            .filterKeys { site ->
                val bare = site.removePrefix("*.")
                localRules.none { DnsRules.under(bare, it.names) } && blockedSites.none { (blocked, _) -> DnsRules.under(bare, blocked.removePrefix("*.")) }
            }
        val blockedPackages = appPlan.blocked.sorted()
        val blockLan = profile.blockLan
        val filterConfig = setup.filter
        if (filterConfig.id != null && filterConfig.id != Filters.OWN && filterConfig.id != "nextdns" && Filters.get(filterConfig.id) == null) {
            throw VpnCompileException("The DNS filter isn't valid. Choose another filter in Protection.")
        }
        if (filterConfig.id == "nextdns" && !Filters.validNextDns(filterConfig.value)) {
            throw VpnCompileException("The NextDNS profile ID is missing or invalid. Check Protection.")
        }
        if (filterConfig.id == Filters.OWN && filterConfig.server() == null) {
            throw VpnCompileException("The own DNS server is invalid. Check Protection.")
        }
        val filter = filterConfig.server()
        val activeIds = linkedSetOf<String>()
        if (defaultId != DIRECT) activeIds += defaultId
        appPlan.activeRouteIds.forEach { id ->
            if (id != DIRECT && id != defaultId) activeIds += id
        }
        profile.sites.values.forEach { id ->
            if (id != DIRECT && id != BLOCK) activeIds += id
        }
        DnsRules.activeRouteIds(setup).forEach { activeIds += it }
        val tailnetActive = activeIds.any { setup.route(it)?.kind == ROUTE_KIND_TAILNET }
        val activeVpnIds = linkedSetOf<String>()
        activeIds.forEach { id ->
            val route = setup.route(id) ?: return@forEach
            if (!route.isTailscale) activeVpnIds += id
            if (route.via != null && !route.viaNative) {
                setup.route(route.via)?.takeIf { !it.isTailscale }?.let { activeVpnIds += it.id }
            }
        }
        val filterRoutes = filter != null && filterConfig.routes && activeVpnIds.isNotEmpty()
        val filterRouteIds = if (filterRoutes) activeVpnIds.toList() else emptyList()
        val directFiltered = filter != null && filterConfig.direct && defaultId == DIRECT
        val directAssigned = appPlan.assignments.filterValues { it == DIRECT }.keys
        val throughDirect = directAssigned.filter { filterConfig.through(it) }.toSet()
        val directSitesFiltered = directFiltered || throughDirect.isNotEmpty()
        val directFilterVia = if (filter != null && directSitesFiltered) {
            directFilterTunnel(setup, filter, activeVpnIds.toList(), tailnetActive, input.tailscale?.status)
        } else null
        val withEntries = linkedSetOf<String>()
        for (id in activeIds) {
            val route = setup.route(id)
            val via = route?.via
            if (via != null && route.viaNative.not() && setup.route(via) != null) withEntries += via
            withEntries += id
        }
        val compiled = LinkedHashMap<String, CompiledRoute>()
        val tailscaleRoutes = LinkedHashMap<String, VpnRoute>()
        for (id in withEntries) {
            val route = setup.route(id)
            if (route == null) {
                if (id == defaultId) {
                    throw MissingDefault("The default route no longer exists. Choose another default route in VPN.")
                }
                throw VpnCompileException("A route assigned to apps no longer exists. Choose another route in VPN.")
            }
            if (route.kind == ROUTE_KIND_TAILNET || route.kind == ROUTE_KIND_TAILSCALE_EXIT) {
                tailscaleRoutes[id] = route
                compiled[id] = CompiledRoute(tag = TS_TAG)
                continue
            }
            if (profile.sites.values.any { it == id } && route.kind == ROUTE_KIND_SOCKS5) {
                throw VpnCompileException("Website rules can't use phone proxy route '${safeRouteName(route)}'.")
            }
            if (route.via != null) {
                Via.viaProblem(setup, route)?.let { throw VpnCompileException(it) }
            }
            val result = when {
                route.kind == ROUTE_KIND_CONFIG -> try {
                    compileConfig(route, id, tag = "r-$id")
                } catch (error: VpnCompileException) {
                    throw error
                } catch (error: Exception) {
                    throw VpnCompileException("Route '${safeRouteName(route)}' can't be used: ${safeReason(error)}")
                }
                route.kind == ROUTE_KIND_PROVIDER -> try {
                    compileProvider(route, id, input, filterCoversRoute = filterRoutes && id in filterRouteIds)
                } catch (error: VpnCompileException) {
                    throw error
                } catch (error: Exception) {
                    throw VpnCompileException("Route '${safeRouteName(route)}' can't be used: ${safeReason(error)}")
                }
                isBuiltIn(route.kind) -> try {
                    compileBuiltIn(route, id, input)
                } catch (error: VpnCompileException) {
                    throw error
                } catch (error: Exception) {
                    throw VpnCompileException("Route '${safeRouteName(route)}' can't be used: ${safeReason(error)}")
                }
                else -> {
                    val compiler = routeCompilers[route.kind]
                        ?: throw VpnCompileException("Route '${safeRouteName(route)}' can't be used. Check its settings.")
                    try {
                        compiler.compile(route)
                    } catch (error: VpnCompileException) {
                        throw error
                    } catch (error: Exception) {
                        throw VpnCompileException("Route '${safeRouteName(route)}' can't be used. Check its settings.")
                    }
                }
            }
            if (result.tag.isBlank()) {
                throw VpnCompileException("Route '${safeRouteName(route)}' can't be used. Check its settings.")
            }
            val viaAdjusted = if (route.via != null) {
                Via.viaProblem(setup, route)?.let { throw VpnCompileException(it) }
                val resolvedLink = input.providerLinks[id]?.link as? WgProviderLink
                if (resolvedLink?.disguise != null || resolvedLink?.ss != null) {
                    throw VpnCompileException("${route.name}: Disguise doesn't work with Via yet. Turn Disguise off")
                }
                val entryLink = route.via?.let { entryId -> input.providerLinks[entryId]?.link as? WgProviderLink }
                if (entryLink?.disguise != null || entryLink?.ss != null) {
                    throw VpnCompileException("${route.name}: Disguise doesn't work with Via yet. Turn Disguise off")
                }
                if (route.viaNative) {
                    val hopPort = resolvedLink?.hopPort
                    val hopEntry = resolvedLink?.hopEntry
                    if (hopPort == null || hopEntry == null) {
                        throw VpnCompileException("Route '${safeRouteName(route)}' can't be used: no multi-hop forwarding port")
                    }
                    val peerHost = resolvedLink.peer.endpoint.substringBeforeLast(':').removePrefix("[").removeSuffix("]")
                    val peerPort = resolvedLink.peer.endpoint.substringAfterLast(':').toIntOrNull()
                    if (peerHost != hopEntry || peerPort != hopPort) {
                        throw VpnCompileException("Route '${safeRouteName(route)}' can't be used: no multi-hop forwarding port")
                    }
                    result
                } else {
                    val entryTag = compiled[route.via]?.tag
                        ?: throw VpnCompileException("Route '${safeRouteName(route)}' can't be used: waits for its entry route")
                    result.endpoints.forEach { endpoint ->
                        val peers = endpoint["peers"] as? JsonArray ?: return@forEach
                        peers.forEach { peer ->
                            val host = ((peer as? JsonObject)?.get("address") as? JsonPrimitive)?.content.orEmpty()
                            if (host.isNotEmpty() && ipv4("$host/32")?.second != 32) {
                                throw VpnCompileException("Route '${safeRouteName(route)}' needs an IPv4 server address to go through another route")
                            }
                        }
                    }
                    result.copy(
                        endpoints = result.endpoints.map { endpoint ->
                            val mtu = (endpoint["mtu"] as? JsonPrimitive)?.content?.toIntOrNull()
                            JsonObject(
                                endpoint + mapOf(
                                    "detour" to JsonPrimitive(entryTag),
                                    "mtu" to JsonPrimitive(minOf(mtu ?: Via.VIA_MTU, Via.VIA_MTU)),
                                ),
                            )
                        },
                    )
                }
            } else result
            compiled[id] = viaAdjusted
        }
        val defaultTag = if (defaultId == DIRECT) DIRECT else compiled.getValue(defaultId).tag
        val globalTailnetId = if (defaultId == DIRECT) setup.globalTailnetRouteId(profile) else null
        val assignments = appPlan.assignments.entries
            .filter { (_, id) -> id != defaultId }
            .groupBy({ it.value }, { it.key })
            .toSortedMap()

        val tailscale = if (tailscaleRoutes.isNotEmpty()) {
            compileTailscale(input)
        } else {
            null
        }

        val companionPackages = activeIds.mapNotNull { id ->
            setup.route(id)?.takeIf { it.kind == ROUTE_KIND_SOCKS5 }?.socks5?.packageName
        }.distinct().sorted()
        val routeRules = buildJsonArray {
            add(obj("inbound" to arr("tun"), "protocol" to "dns", "action" to "hijack-dns"))
            add(obj("inbound" to arr("tun"), "port" to 53, "network" to "udp", "action" to "hijack-dns"))
            if (profile.sites.isNotEmpty()) {
                val other = JsonArray((FAKE_RANGES - FAKE_RANGES[Math.floorMod(input.fakeBlock, FAKE_RANGES.size)]).map(::JsonPrimitive))
                if (other.isNotEmpty()) add(obj("ip_cidr" to other, "action" to "reject", "no_drop" to true))
            }
            if (blockedPackages.isNotEmpty()) {
                val names = strings(blockedPackages)
                add(obj("package_name" to names, "action" to "reject", "no_drop" to true))
                add(obj("package_name" to names, "action" to "reject"))
                if (blockLan) {
                    add(obj("package_name" to names, "ip_cidr" to strings(LOCAL_NETWORKS), "action" to "reject"))
                }
            }
            for (site in blockedSites.keys) {
                if (site.startsWith("*.")) {
                    add(obj("domain_suffix" to ".${site.substring(2)}", "action" to "reject", "no_drop" to true))
                } else {
                    add(obj("domain" to site, "action" to "reject", "no_drop" to true))
                    add(obj("domain_suffix" to site, "action" to "reject", "no_drop" to true))
                }
            }
            if (companionPackages.isNotEmpty()) {
                add(obj("package_name" to strings(companionPackages), "outbound" to DIRECT))
            }
            if (throughDirect.isNotEmpty()) {
                add(obj("package_name" to strings(throughDirect.sorted()), "outbound" to DIRECT))
            }
            for (rule in localRules.sortedByDescending { it.names.length }) {
                val server = when {
                    rule.server.isBlank() || rule.viaRouteId.isBlank() -> null
                    rule.server == DnsRules.TAILNET_DNS && rule.viaRouteId == DnsRules.VIA_TAILNET ->
                        if (tailscale == null) null else TS_TAILNET_DNS_TAG
                    rule.viaRouteId == DnsRules.VIA_TAILNET -> if (tailscale == null) null else "dns-local-${rule.names}"
                    compiled[rule.viaRouteId] == null -> null
                    else -> "dns-local-${rule.names}"
                }
                val tag = when {
                    rule.server.isBlank() || rule.viaRouteId.isBlank() -> null
                    rule.viaRouteId == DnsRules.VIA_TAILNET -> if (tailscale != null) TS_TAG else null
                    else -> compiled[rule.viaRouteId]?.tag
                }
                val blockedUnder = blockedSites.keys.any { site ->
                    val bare = site.removePrefix("*.")
                    DnsRules.under(bare, rule.names)
                }
                if (tag == null || server == null) {
                    add(obj("domain" to rule.names, "action" to "reject", "no_drop" to true))
                    add(obj("domain_suffix" to ".${rule.names}", "action" to "reject", "no_drop" to true))
                    continue
                }
                if (!blockedUnder) {
                    add(obj("domain" to rule.names, "action" to "resolve", "server" to server))
                    add(obj("domain_suffix" to ".${rule.names}", "action" to "resolve", "server" to server))
                }
                add(obj("domain" to rule.names, "outbound" to tag))
                add(obj("domain_suffix" to ".${rule.names}", "outbound" to tag))
            }
            val siteRuns = Sites.runs(filteredSites)
            for ((target, names) in siteRuns) {
                val tag = if (target == DIRECT) DIRECT else compiled[target]?.tag ?: continue
                add(obj("domain_suffix" to strings(names.map { if (it.startsWith("*.")) "." + it.substring(2) else it }), "outbound" to tag))
            }
            for ((id, packages) in assignments) {
                val packageNames = JsonArray(packages.sorted().map(::JsonPrimitive))
                val tsRoute = tailscaleRoutes[id]
                when {
                    tsRoute?.kind == ROUTE_KIND_TAILNET -> {
                        add(obj("package_name" to packageNames, "ip_cidr" to strings(tailscale!!.ranges), "outbound" to TS_TAG))
                        add(obj("package_name" to packageNames, "domain_suffix" to arr(tailscale.suffix), "outbound" to TS_TAG))
                        add(obj("package_name" to packageNames, "action" to "reject", "no_drop" to true))
                    }
                    tsRoute?.kind == ROUTE_KIND_TAILSCALE_EXIT -> {
                        add(obj("package_name" to packageNames, "outbound" to TS_TAG))
                    }
                    else -> {
                        val tag = if (id == DIRECT) DIRECT else compiled[id]?.tag ?: continue
                        add(obj("package_name" to packageNames, "outbound" to tag))
                    }
                }
            }
            if (defaultId != DIRECT) {
                val defaultRoute = setup.route(defaultId)
                if (defaultRoute?.kind == ROUTE_KIND_TAILNET) {
                    add(obj("ip_cidr" to strings(tailscale!!.ranges), "outbound" to TS_TAG))
                    add(obj("domain_suffix" to arr(tailscale.suffix), "outbound" to TS_TAG))
                    add(obj("action" to "reject", "no_drop" to true))
                }
            } else if (globalTailnetId != null && tailscale != null) {
                add(obj("ip_cidr" to strings(tailscale.ranges), "outbound" to TS_TAG))
                add(obj("domain_suffix" to arr(tailscale.suffix), "outbound" to TS_TAG))
            }
        }

        var dnsFinal = "local"
        val builtInDnsIds = activeIds.filter { id ->
            val kind = setup.route(id)?.kind
            kind?.let(::isBuiltIn) == true || kind == ROUTE_KIND_PROVIDER || kind == ROUTE_KIND_CONFIG
        }
        val dnsTagFor = { id: String ->
            val route = setup.route(id)
            if (route?.kind == ROUTE_KIND_OPENVPN || input.providerLinks[id]?.link is OvpnProviderLink) {
                "dns-ovpn-r-$id"
            } else "dns-r-$id"
        }
        val dnsServers = mutableListOf<JsonObject>()
        dnsServers += obj("type" to "local", "tag" to "local")
        val filterBootServers = HashMap<String, String>()
        if (filter != null && directFilterVia != null) {
            dnsServers += filterDnsServer(
                "dns-filter", filter, directFilterVia.detour, setup,
                bootTag = directFilterVia.bootTag,
            )
        }
        for (rule in localRules) {
            if (rule.server.isBlank() || rule.viaRouteId.isBlank()) continue
            if (rule.viaRouteId == DnsRules.VIA_TAILNET && rule.server == DnsRules.TAILNET_DNS) continue
            val detour = if (rule.viaRouteId == DnsRules.VIA_TAILNET) {
                if (tailscale == null) null else TS_TAG
            } else compiled[rule.viaRouteId]?.tag
            if (detour == null) continue
            dnsServers += obj(
                "type" to "udp",
                "tag" to "dns-local-${rule.names}",
                "server" to rule.server,
                "detour" to detour,
            )
        }
        if (filterRoutes && filter != null) {
            for (id in filterRouteIds) {
                val detour = filterRouteDetour(filter, id, tailnetActive, input.tailscale?.status)
                if (Filters.byName(filter)) {
                    val bootTag = if (detour == TS_TAG) {
                        TS_TAILNET_DNS_TAG
                    } else {
                        val tag = "boot-r-$id"
                        if (filterBootServers[id] != tag) {
                            filterBootServers[id] = tag
                            dnsServers += obj("type" to "udp", "tag" to tag, "server" to "9.9.9.9", "detour" to "r-$id")
                        }
                        tag
                    }
                    dnsServers += filterDnsServer("dns-r-$id", filter, detour, setup, id, bootTag = bootTag)
                } else {
                    dnsServers += filterDnsServer("dns-r-$id", filter, detour, setup, id)
                }
            }
        }
        val dnsRules = buildJsonArray {
            if (blockedPackages.isNotEmpty()) {
                add(obj("package_name" to strings(blockedPackages), "action" to "reject"))
            }
            for (site in blockedSites.keys) {
                if (site.startsWith("*.")) {
                    add(obj("domain_suffix" to ".${site.substring(2)}", "action" to "reject"))
                } else {
                    add(obj("domain" to site, "action" to "reject"))
                    add(obj("domain_suffix" to site, "action" to "reject"))
                }
            }
            for (rule in localRules.sortedByDescending { it.names.length }) {
                val server = when {
                    rule.server.isBlank() || rule.viaRouteId.isBlank() -> null
                    rule.server == DnsRules.TAILNET_DNS && rule.viaRouteId == DnsRules.VIA_TAILNET ->
                        if (tailscale == null) null else TS_TAILNET_DNS_TAG
                    rule.viaRouteId == DnsRules.VIA_TAILNET -> if (tailscale == null) null else "dns-local-${rule.names}"
                    compiled[rule.viaRouteId] == null -> null
                    else -> "dns-local-${rule.names}"
                }
                if (server == null) {
                    add(obj("domain" to rule.names, "action" to "reject"))
                    add(obj("domain_suffix" to ".${rule.names}", "action" to "reject"))
                } else {
                    add(obj("domain" to rule.names, "server" to server))
                    add(obj("domain_suffix" to ".${rule.names}", "server" to server))
                }
            }
            compiled.values.forEach { route -> route.dnsRules.forEach { add(it) } }
            if (companionPackages.isNotEmpty()) {
                add(obj("package_name" to strings(companionPackages), "server" to "local"))
            }
            for (id in builtInDnsIds) {
                val packages = assignments[id].orEmpty().sorted()
                if (packages.isNotEmpty()) {
                    add(obj("package_name" to strings(packages), "server" to if (filterRoutes) "dns-r-$id" else dnsTagFor(id)))
                }
                if (id == defaultId) {
                    dnsFinal = if (filterRoutes) "dns-r-$id" else dnsTagFor(id)
                }
            }
            val directPackages = assignments[DIRECT].orEmpty().filter { it !in throughDirect }.sorted()
            if (directPackages.isNotEmpty() && defaultId != DIRECT && dnsFinal != "local") {
                add(obj("package_name" to strings(directPackages), "server" to "local"))
            }
            if (throughDirect.isNotEmpty()) {
                add(obj("package_name" to strings(throughDirect.sorted()), "server" to (if (filter != null) "dns-filter" else "local")))
            }
            if (defaultId == DIRECT && directFiltered) {
                dnsFinal = "dns-filter"
                for (id in builtInDnsIds) {
                    val pkgs = assignments[id].orEmpty().sorted()
                    if (pkgs.isNotEmpty()) {
                        val server = if (filterRoutes) "dns-r-$id" else dnsTagFor(id)
                        add(obj("package_name" to strings(pkgs), "server" to server))
                    }
                }
            }
            for ((target, names) in Sites.runs(filteredSites)) {
                val server = if (target == DIRECT) {
                    if (filter != null && directSitesFiltered) "dns-filter" else "local"
                } else if (filterRoutes) "dns-r-$target" else dnsTagFor(target)
                add(obj("domain_suffix" to strings(names.map { if (it.startsWith("*.")) "." + it.substring(2) else it }), "server" to server))
            }
            if (tailscale != null) {
                for ((id, packages) in assignments) {
                    val route = tailscaleRoutes[id] ?: continue
                    val packageNames = JsonArray(packages.sorted().map(::JsonPrimitive))
                    if (route.kind == ROUTE_KIND_TAILNET) {
                        add(obj("package_name" to packageNames, "domain_suffix" to arr(tailscale.suffix), "server" to TS_TAILNET_DNS_TAG))
                        add(obj("package_name" to packageNames, "action" to "reject"))
                    } else if (route.kind == ROUTE_KIND_TAILSCALE_EXIT) {
                        add(obj("package_name" to packageNames, "server" to TS_EXIT_DNS_TAG))
                    }
                }
                val defaultRoute = if (defaultId == DIRECT) null else setup.route(defaultId)
                if (defaultRoute?.kind == ROUTE_KIND_TAILNET) {
                    for ((id, packages) in assignments) {
                        if (id == DIRECT || tailscaleRoutes[id] == null) {
                            add(obj("package_name" to JsonArray(packages.sorted().map(::JsonPrimitive)), "server" to "local"))
                        }
                    }
                    add(obj("domain_suffix" to arr(tailscale.suffix), "server" to TS_TAILNET_DNS_TAG))
                    add(obj("action" to "reject"))
                } else if (defaultRoute?.kind == ROUTE_KIND_TAILSCALE_EXIT) {
                    for ((id, packages) in assignments) {
                        if (id == DIRECT || tailscaleRoutes[id] == null) {
                            add(obj("package_name" to JsonArray(packages.sorted().map(::JsonPrimitive)), "server" to "local"))
                        }
                    }
                    dnsFinal = TS_EXIT_DNS_TAG
                } else if (globalTailnetId != null) {
                    add(obj("domain_suffix" to arr(tailscale.suffix), "server" to TS_TAILNET_DNS_TAG))
                }
            }
        }

        return buildJsonObject {
            putJsonObject("log") {
                put("level", "warn")
                put("timestamp", false)
            }
            putJsonObject("dns") {
                putJsonArray("servers") {
                    dnsServers.forEach { add(it) }
                    compiled.values.forEach { route ->
                        route.dnsServers.forEach { server ->
                            val tag = server["tag"]?.let { (it as? JsonPrimitive)?.content }
                            val filteredTag = filterRoutes && tag != null && (
                                (tag.startsWith("dns-r-") && tag.removePrefix("dns-r-") in filterRouteIds) ||
                                    (tag.startsWith("dns-ovpn-r-") && tag.removePrefix("dns-ovpn-r-") in filterRouteIds)
                            )
                            if (!filteredTag) add(server)
                        }
                    }
                    tailscale?.dnsServers?.forEach { add(it) }
                }
                putJsonArray("rules") { dnsRules.forEach { add(it) } }
                if (profile.sites.isNotEmpty()) {
                    putJsonObject("fakeip") {
                        put("enabled", true)
                        put("inet4_range", FAKE_RANGES[Math.floorMod(input.fakeBlock, FAKE_RANGES.size)])
                        put("inet6_range", "fc00::/18")
                    }
                }
                put("final", dnsFinal)
                put("strategy", "ipv4_only")
            }
            putJsonArray("inbounds") {
                val filteredDirectExclude = if (filter != null) throughDirect else emptySet()
                add(tunInbound(input.selfPackage, (companionPackages + appPlan.exclusions).filterNot { it in filteredDirectExclude }))
            }
            val endpoints = compiled.values.flatMap { it.endpoints }
            if (endpoints.isNotEmpty()) {
                putJsonArray("endpoints") { endpoints.forEach { add(it) } }
            }
            putJsonArray("outbounds") {
                add(obj("type" to "direct", "tag" to "direct"))
                compiled.values.forEach { route -> route.outbounds.forEach { add(it) } }
                if (tailscale != null) add(tailscale.outbound)
            }
            putJsonObject("route") {
                putJsonArray("rules") { routeRules.forEach { add(it) } }
                put("final", if (defaultTag == DIRECT) "direct" else defaultTag)
                put("auto_detect_interface", true)
                put("default_domain_resolver", "local")
            }
            if (input.cacheFile.isNotBlank()) {
                putJsonObject("experimental") {
                    putJsonObject("cache_file") {
                        put("enabled", true)
                        put("path", input.cacheFile)
                        put("store_fakeip", true)
                    }
                }
            }
        }.toString()
    }

    private fun compileBuiltIn(route: VpnRoute, id: String, input: CompileInput): CompiledRoute {
        val tag = "r-$id"
        return when (route.kind) {
            ROUTE_KIND_WIREGUARD -> compileWireGuard(route, tag)
            ROUTE_KIND_OPENVPN -> compileOpenVpn(route, tag)
            ROUTE_KIND_SHADOWSOCKS -> compileShadowsocks(route, tag)
            ROUTE_KIND_SOCKS5 -> compileSocks5(route, id, tag, input)
            else -> throw VpnCompileException("Route '${safeRouteName(route)}' can't be used. Check its settings.")
        }
    }

    private fun compileWireGuard(route: VpnRoute, tag: String): CompiledRoute {
        val peer = route.wg
            ?: throw VpnCompileException("Route '${safeRouteName(route)}' has no WireGuard config.")
        require(validWgKey(peer.privateKey)) { "Invalid PrivateKey in the config" }
        require(validWgKey(peer.publicKey)) { "Invalid PublicKey in the config" }
        require(peer.presharedKey?.let(::validWgKey) != false) { "Invalid PresharedKey in the config" }
        val (host, portText) = WgConf.splitEndpoint(peer.endpoint)
        val port = portText.toIntOrNull() ?: throw IllegalArgumentException("Endpoint needs host:port")
        require(peer.address.isNotEmpty()) { "WireGuard config has no IPv4 address" }
        require(peer.address.all { Compiler.ipv4(it) != null }) { "Invalid WireGuard address" }
        require(peer.allowedIps.isNotEmpty()) { "WireGuard config has no IPv4 AllowedIPs" }
        WgConf.requireFullTunnel(peer)
        require(peer.dns.all { Compiler.ipv4(it)?.second == 32 }) { "Invalid WireGuard DNS address" }
        val dnsTag = "dns-r-${route.id}"
        val dnsServer = peer.dns.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() } ?: "9.9.9.9"
        val endpoint = buildJsonObject {
            put("type", "wireguard")
            put("tag", tag)
            put("mtu", peer.mtu.coerceIn(1280, 1500))
            put("address", JsonArray(peer.address.map(::JsonPrimitive)))
            put("private_key", peer.privateKey)
            putJsonArray("peers") {
                add(buildJsonObject {
                    put("address", host)
                    put("port", port)
                    put("public_key", peer.publicKey)
                    peer.presharedKey?.let { put("pre_shared_key", it) }
                    put("allowed_ips", arr("0.0.0.0/0"))
                    put("persistent_keepalive_interval", (peer.keepalive ?: 25).coerceIn(0, 65535))
                })
            }
        }
        return CompiledRoute(
            tag = tag,
            endpoints = listOf(endpoint),
            dnsServers = listOf(
                obj("type" to "udp", "tag" to dnsTag, "server" to dnsServer, "detour" to tag),
            ),
        )
    }


    private data class DirectFilterVia(val detour: String, val bootTag: String)

    private fun isTailnetName(host: String, status: TailnetStatus?): Boolean {
        val suffix = status?.magicDnsSuffix?.trim('.').orEmpty().lowercase()
        val domains = listOf("ts.net", "tailscale.com", "tailscale.io") + (if (suffix.isNotEmpty()) listOf(suffix) else emptyList())
        val lower = host.lowercase()
        return domains.any { lower == it || lower.endsWith(".$it") }
    }

    private fun isTailnetAddress(ip: String, status: TailnetStatus?): Boolean {
        val ranges = listOf("100.64.0.0/10") + status?.ranges.orEmpty()
        return ranges.any { DnsRules.reaches(ip, listOf(it)) }
    }

    private fun activeWireGuardFor(setup: VpnSetup, activeIds: List<String>, ip: String): String? =
        activeIds.firstOrNull { id ->
            val route = setup.route(id) ?: return@firstOrNull false
            route.kind == ROUTE_KIND_WIREGUARD && route.wg?.allowedIps.orEmpty().any { DnsRules.reaches(ip, listOf(it)) }
        }

    private fun filterRouteDetour(filter: FilterDns, routeId: String, tailnetActive: Boolean, status: TailnetStatus?): String {
        if (Filters.byName(filter)) {
            if (isTailnetName(filter.ip, status)) {
                if (!tailnetActive) {
                    throw VpnCompileException("The DNS filter ${filter.name} lies in your tailnet, but no Tailnet route is active. Check Protection.")
                }
                return TS_TAG
            }
            return "r-$routeId"
        }
        if (isTailnetAddress(filter.ip, status) && tailnetActive) return TS_TAG
        return "r-$routeId"
    }

    private fun directFilterTunnel(
        setup: VpnSetup,
        filter: FilterDns,
        activeIds: List<String>,
        tailnetActive: Boolean,
        status: TailnetStatus?,
    ): DirectFilterVia {
        if (Filters.byName(filter)) {
            if (isTailnetName(filter.ip, status)) {
                if (!tailnetActive) {
                    throw VpnCompileException("The DNS filter ${filter.name} lies in your tailnet, but no Tailnet route is active. Check Protection.")
                }
                return DirectFilterVia(TS_TAG, TS_TAILNET_DNS_TAG)
            }
            return DirectFilterVia("direct", "local")
        }
        if (isTailnetAddress(filter.ip, status) && tailnetActive) return DirectFilterVia(TS_TAG, TS_TAILNET_DNS_TAG)
        if (DnsRules.isPrivate(filter.ip)) {
            activeWireGuardFor(setup, activeIds, filter.ip)?.let { id -> return DirectFilterVia("r-$id", "local") }
            if (isTailnetAddress(filter.ip, status)) {
                throw VpnCompileException("The DNS filter ${filter.name} lies in your tailnet, but no Tailnet route is active. Check Protection.")
            }
            throw VpnCompileException("The DNS filter ${filter.name} lies in a private range no configured tunnel reaches. Check Protection.")
        }
        return DirectFilterVia("direct", "local")
    }

    private fun filterDnsServer(
        tag: String,
        d: FilterDns,
        detour: String,
        setup: VpnSetup? = null,
        routeId: String? = null,
        bootTag: String = if (routeId != null) "boot-r-$routeId" else "local",
    ): JsonObject = buildJsonObject {
        if (d.plain) {
            put("type", "udp")
        } else if (d.path != null) {
            put("type", "https")
        } else {
            put("type", "tls")
        }
        put("tag", tag)
        put("server", d.ip)
        put("server_port", d.port)
        d.path?.let { put("path", it) }
        if (!d.plain && d.tls != null) {
            putJsonObject("tls") {
                put("enabled", true)
                put("server_name", d.tls)
            }
        }
        if (Filters.byName(d)) put("domain_resolver", bootTag)
        if (detour != "direct") put("detour", detour)
    }

    private val OPENVPN_PULL_IGNORES = listOf(
        "route ", "route-ipv6 ", "route-metric", "redirect-gateway", "redirect-private", "block-ipv6", "block-outside-dns",
    )

    private fun openVpnPullFilters(endpoint: JsonObject): JsonObject = JsonObject(
        endpoint.filterKeys { it != "route_no_pull" } + (
            "pull_filters" to JsonArray(
                OPENVPN_PULL_IGNORES.map { obj("action" to "ignore", "text" to it) } +
                    (endpoint["pull_filters"] as? JsonArray ?: JsonArray(emptyList())),
            )
        ),
    )

    private fun compileOpenVpn(route: VpnRoute, tag: String): CompiledRoute {
        val profile = route.ovpn
            ?: throw VpnCompileException("Route '${safeRouteName(route)}' has no OpenVPN config.")
        val endpoint = openVpnPullFilters(Manual.ovpnEndpoint(tag, profile))
        return CompiledRoute(
            tag = tag,
            endpoints = listOf(endpoint),
            dnsServers = listOf(
                obj(
                    "type" to "openvpn",
                    "tag" to "dns-ovpn-$tag",
                    "endpoint" to tag,
                    "accept_default_resolvers" to true,
                    "fallback_server" to "9.9.9.9",
                ),
            ),
        )
    }

    private fun compileShadowsocks(route: VpnRoute, tag: String): CompiledRoute {
        val profile = route.ss
            ?: throw VpnCompileException("Route '${safeRouteName(route)}' has no Shadowsocks config.")
        Manual.checkedSs(profile)
        val outbound = Manual.ssOutbound(tag, profile)
        val tcpOnly = !profile.plugin.isNullOrBlank()
        val dnsTag = "dns-r-${route.id}"
        return CompiledRoute(
            tag = tag,
            outbounds = listOf(outbound),
            dnsServers = listOf(
                obj(
                    "type" to if (tcpOnly) "tcp" else "udp",
                    "tag" to dnsTag,
                    "server" to "9.9.9.9",
                    "detour" to tag,
                ),
            ),
        )
    }

    private fun compileSocks5(route: VpnRoute, id: String, tag: String, input: CompileInput): CompiledRoute {
        val profile = route.socks5
            ?: throw VpnCompileException("Route '${safeRouteName(route)}' has no SOCKS5 proxy settings.")
        if (input.lockdown) {
            throw VpnCompileException(
                "Route '${safeRouteName(route)}' can't be used: Block connections without VPN prevents the companion app from staying online.",
            )
        }
        input.socksProblems[id]?.let { problem ->
            throw VpnCompileException("Route '${safeRouteName(route)}' can't be used: $problem")
        }
        if (profile.packageName == input.selfPackage) {
            throw VpnCompileException("Route '${safeRouteName(route)}' can't be used: The proxy app can't be taildots itself.")
        }
        profile.checked()
        val bridge = input.socksBridges[id]
            ?: throw VpnCompileException("Route '${safeRouteName(route)}' can't be used: its SOCKS5 bridge is unavailable.")
        require(bridge.port in 1..65535) { "SOCKS5 bridge port is invalid" }
        require(bridge.allowUdp == profile.allowUdp) { "SOCKS5 bridge UDP setting doesn't match this route" }
        val dnsTag = "dns-r-$id"
        val outbound = buildJsonObject {
            put("type", "socks")
            put("tag", tag)
            put("server", "127.0.0.1")
            put("server_port", bridge.port)
            put("version", "5")
            put("username", bridge.username)
            put("password", bridge.password)
            if (bridge.allowUdp) put("udp_over_tcp", true) else put("network", "tcp")
        }
        return CompiledRoute(
            tag = tag,
            outbounds = listOf(outbound),
            dnsServers = listOf(
                obj("type" to "tcp", "tag" to dnsTag, "server" to "9.9.9.9", "detour" to tag),
            ),
        )
    }


    private fun compileConfig(route: VpnRoute, id: String, tag: String): CompiledRoute {
        val config = route.config
            ?: throw VpnCompileException("Route '${safeRouteName(route)}' has no server config.")
        route.configUnavailable?.let { reason ->
            throw VpnCompileException("Route '${safeRouteName(route)}' can't be used: $reason")
        }
        val outbound = app.taildots.vpn.config.ConfigImport.outbound(tag, config)
        val dnsTag = "dns-r-$id"
        val certPin = config.tls.certificate?.takeIf { it.isNotBlank() }
        return CompiledRoute(
            tag = tag,
            outbounds = listOf(outbound),
            dnsServers = listOf(
                obj(
                    "type" to "udp",
                    "tag" to dnsTag,
                    "server" to "9.9.9.9",
                    "detour" to tag,
                ),
            ),
        )
    }

    private fun compileProvider(route: VpnRoute, id: String, input: CompileInput, filterCoversRoute: Boolean = false): CompiledRoute {
        val tag = "r-$id"
        val resolved = input.providerLinks[id]
            ?: throw VpnCompileException(
                "Provider route '${safeRouteName(route)}' can't be used: ${input.providerUnavailable[id] ?: route.providerUnavailable ?: "its provider account or server isn't available."}",
            )
        val provider = route.provider
            ?: throw VpnCompileException("Route '${safeRouteName(route)}' has no provider.")
        val enabled = !filterCoversRoute && Providers.get(provider)?.let { p ->
            if (route.providerProtect == false) false else if (route.providerProtect == true) true else
                ProviderStore.option(input.setup, provider, app.taildots.vpn.provider.PROTECT) != "off"
        } == true
        val blocking = if (enabled) {
            Providers.get(provider)?.blockingDns { key -> ProviderStore.option(input.setup, provider, key) }
        } else null
        val link = resolved.link
        val compiled = when (link) {
            is WgProviderLink -> compileProviderWg(route, id, tag, link, resolved, blocking)
            is OvpnProviderLink -> {
                val endpoint = openVpnPullFilters(Manual.ovpnEndpoint(tag, link.profile))
                CompiledRoute(
                    tag = tag,
                    endpoints = listOf(endpoint),
                    dnsServers = listOf(
                        obj(
                            "type" to "openvpn",
                            "tag" to "dns-ovpn-r-$id",
                            "endpoint" to tag,
                            "accept_default_resolvers" to true,
                            "fallback_server" to (blocking ?: "9.9.9.9"),
                        ),
                    ),
                )
            }
            else -> throw VpnCompileException("Route '${safeRouteName(route)}' has an unsupported provider connection.")
        }
        return compiled
    }

    private fun compileProviderWg(
        route: VpnRoute,
        id: String,
        tag: String,
        link: WgProviderLink,
        resolved: ResolvedProvider,
        blocking: String?,
    ): CompiledRoute {
        val p = link.peer
        require(validWgKey(p.privateKey)) { "Invalid provider WireGuard key" }
        require(validWgKey(p.publicKey)) { "Invalid provider WireGuard key" }
        require(p.presharedKey?.let(::validWgKey) != false) { "Invalid provider WireGuard key" }
        require(p.address.isNotEmpty()) { "WireGuard config has no IPv4 address" }
        require(p.address.all { Compiler.ipv4(it) != null }) { "Invalid WireGuard address" }
        p.allowedIps.forEach { require(Compiler.ipv4(it) != null) { "Invalid provider AllowedIPs" } }
        WgConf.requireFullTunnel(p)
        require(p.dns.all { Compiler.ipv4(it)?.second == 32 }) { "Invalid provider WireGuard DNS address" }
        val mtu = if (resolved.mtu in 1280..1420) resolved.mtu else p.mtu.coerceIn(1280, 1500)
        val endpoint = buildJsonObject {
            put("type", "wireguard")
            put("tag", tag)
            put("mtu", mtu)
            put("address", JsonArray(p.address.map(::JsonPrimitive)))
            put("private_key", p.privateKey)
            putJsonArray("peers") {
                add(buildJsonObject {
                    val ss = link.ss
                    val host = if (ss != null) "127.0.0.1" else p.endpoint.substringBeforeLast(':').removePrefix("[").removeSuffix("]")
                    val port = p.endpoint.substringAfterLast(':').toIntOrNull()
                    if (ss != null) require(port != null && port in 1..65535) { "Invalid WireGuard port for its Shadowsocks hop" }
                    put("address", host)
                    put("port", port ?: 51820)
                    put("public_key", p.publicKey)
                    p.presharedKey?.let { put("pre_shared_key", it) }
                    put("allowed_ips", arr("0.0.0.0/0"))
                    put("persistent_keepalive_interval", (p.keepalive ?: 25).coerceIn(0, 65535))
                })
            }
            when {
                link.ss != null -> put("detour", "ss-$tag")
                link.disguise != null -> put("detour", "v2-$tag")
            }
            if (resolved.junk > 0) put("junk", minOf(resolved.junk, 16))
        }
        val outbounds = mutableListOf<JsonObject>()
        link.disguise?.let { d ->
            outbounds += vmessOutbound("v2-$tag", d.vmess)
        }
        link.ss?.let { s ->
            outbounds += ssHopOutbound("ss-$tag", s)
        }
        val dnsTag = "dns-r-$id"
        val dnsServer = blocking ?: p.dns.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() } ?: "9.9.9.9"
        return CompiledRoute(
            tag = tag,
            endpoints = listOf(endpoint),
            outbounds = outbounds,
            dnsServers = listOf(obj("type" to "udp", "tag" to dnsTag, "server" to dnsServer, "detour" to tag)),
        )
    }

    private val FAKE_RANGES = (0 until 8).map { i -> "198.${18 + i / 4}.${i % 4 * 64}.0/18" }

    private val LOCAL_NETWORKS = listOf(
        "10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "169.254.0.0/16", "224.0.0.0/4",
    )

    private val VMESS_ID = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")

    private fun vmessOutbound(tag: String, v: app.taildots.vpn.provider.Vmess): JsonObject {
        require(app.taildots.vpn.provider.Addr.server(v.server) && v.port in 1..65535 && VMESS_ID.matches(v.uuid)) {
            "Invalid V2Ray server"
        }
        return buildJsonObject {
            put("type", "vmess")
            put("tag", tag)
            put("server", v.server)
            put("server_port", v.port)
            put("uuid", v.uuid)
            put("security", "none")
            put("alter_id", 0)
            putJsonObject("transport") {
                put("type", "http")
                put("method", "GET")
                put("path", "/")
                put("host", arr("www.inet-telecom.com"))
                putJsonObject("headers") {
                    put("Accept-Encoding", "gzip, deflate")
                    put("Connection", "keep-alive")
                    put("Pragma", "no-cache")
                    put("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/53.0.2785.143 Safari/537.36")
                }
            }
        }
    }

    private fun ssHopOutbound(tag: String, s: SsHop): JsonObject {
        require(s.valid()) { "Invalid Shadowsocks hop" }
        return buildJsonObject {
            put("type", "shadowsocks")
            put("tag", tag)
            put("server", s.server)
            put("server_port", s.port)
            put("method", s.method)
            put("password", s.password)
            put("network", "udp")
        }
    }

    private data class CompiledTailscale(
        val outbound: JsonObject,
        val dnsServers: List<JsonObject>,
        val ranges: List<String>,
        val suffix: String,
    )

    private data class ParsedLoopback(
        val host: String,
        val port: Int,
        val username: String,
        val password: String,
    )

    private fun compileTailscale(input: CompileInput): CompiledTailscale {
        val setup = input.setup
        val profile = input.profile ?: setup.activeProfile
            ?: throw MissingDefault("No VPN profile is selected. Save or select a profile in VPN.")
        val activeIds = linkedSetOf<String>().apply {
            addAll(input.appPlan?.activeRouteIds ?: setup.activeRouteIds(profile))
            addAll(DnsRules.activeRouteIds(setup))
        }
        val routes = activeIds.mapNotNull { setup.route(it) }
        val tsRoutes = routes.filter { it.kind == ROUTE_KIND_TAILNET || it.kind == ROUTE_KIND_TAILSCALE_EXIT }
        val context = input.tailscale ?: throw VpnCompileException(
            "Tailscale routes can't be used. Sign in from Settings and try again.",
        )
        val tailnetStatus = context.status
        if (!tailnetStatus.isRunning) {
            val message = if (tailnetStatus.signedIn) {
                "The embedded Tailscale node is not running. Check Settings and try again."
            } else {
                "Tailscale is signed out. Sign in from Settings, then try again."
            }
            throw VpnCompileException(message)
        }
        val loopback = parseLoopback(context.loopback)
            ?: throw VpnCompileException("Tailscale routes can't be used. The Tailscale bridge is unavailable.")
        val exitRoutes = tsRoutes.filter { it.kind == ROUTE_KIND_TAILSCALE_EXIT }
        val exitIds = linkedSetOf<String>()
        for (route in tsRoutes) {
            if (route.kind == ROUTE_KIND_TAILNET && !route.exitNodeId.isNullOrBlank()) {
                throw VpnCompileException("Route '${safeRouteName(route)}' can't be used. Check its settings.")
            }
            if (route.kind == ROUTE_KIND_TAILSCALE_EXIT) {
                val nodeId = route.exitNodeId?.trim().orEmpty()
                if (nodeId.isEmpty()) {
                    throw VpnCompileException("Route '${safeRouteName(route)}' can't be used. Choose an exit node.")
                }
                exitIds += nodeId
            }
        }
        if (exitIds.size > 1) {
            throw VpnCompileException("Only one Tailscale exit node can be used at a time. Choose routes for the same exit node.")
        }
        if (exitIds.size == 1) {
            val nodeId = exitIds.single()
            val peer = tailnetStatus.peers.firstOrNull { it.nodeId == nodeId }
                ?: throw VpnCompileException("The selected Tailscale exit node is no longer available. Check its route in VPN.")
            if (!peer.online) {
                throw VpnCompileException("The selected Tailscale exit node is offline. Choose another exit node.")
            }
            if (!peer.exitNodeOption) {
                throw VpnCompileException("The selected device is no longer an exit node. Choose another exit node.")
            }
        }
        val hasTailnet = tsRoutes.any { it.kind == ROUTE_KIND_TAILNET }
        var suffix = ""
        val ranges = linkedSetOf("100.64.0.0/10")
        if (hasTailnet) {
            suffix = tailnetStatus.magicDnsSuffix.trim().trim('.').trim()
            if (!validMagicDnsSuffix(suffix)) {
                throw VpnCompileException("Tailnet routes can't be used. MagicDNS is unavailable for this tailnet.")
            }
            for (raw in tailnetStatus.ranges) {
                val canonical = canonicalIpv4Range(raw) ?: continue
                ranges += canonical
            }
        }
        val dnsServers = mutableListOf<JsonObject>()
        if (hasTailnet) {
            dnsServers += obj(
                "type" to "udp",
                "tag" to TS_TAILNET_DNS_TAG,
                "server" to TAILNET_DNS_ADDR,
                "detour" to TS_TAG,
            )
        }
        if (exitIds.isNotEmpty()) {
            dnsServers += obj(
                "type" to "udp",
                "tag" to TS_EXIT_DNS_TAG,
                "server" to EXIT_DNS_ADDR,
                "detour" to TS_TAG,
            )
        }
        val outbound = buildJsonObject {
            put("type", "socks")
            put("tag", TS_TAG)
            put("server", loopback.host)
            put("server_port", loopback.port)
            put("version", "5")
            put("username", loopback.username)
            put("password", loopback.password)
        }
        return CompiledTailscale(
            outbound = outbound,
            dnsServers = dnsServers,
            ranges = ranges.toList(),
            suffix = suffix,
        )
    }

    private fun parseLoopback(loopback: TailscaleLoopback): ParsedLoopback? {
        val address = loopback.address.trim()
        val host = address.substringBeforeLast(':', missingDelimiterValue = "")
        val port = address.substringAfterLast(':', missingDelimiterValue = "").toIntOrNull()
        if (host != "127.0.0.1" || port == null || port !in 1..65535) return null
        if (loopback.username != "tsnet" || loopback.password.isEmpty()) return null
        return ParsedLoopback(host, port, loopback.username, loopback.password)
    }

    private fun validMagicDnsSuffix(suffix: String): Boolean {
        if (suffix.isEmpty() || suffix.length > 253) return false
        if (suffix.any { it.isWhitespace() || it.isISOControl() }) return false
        val labels = suffix.split('.')
        if (labels.size < 2) return false
        return labels.all { label ->
            label.isNotEmpty() && label.length <= 63 &&
                label.none { it == '/' || it == '*' || it == ':' } &&
                label.all { it.isLetterOrDigit() || it == '-' || it == '_' }
        }
    }

    private fun canonicalIpv4Range(raw: String): String? {
        val parts = raw.trim().split('/')
        if (parts.size != 2) return null
        val octets = parts[0].split('.')
        if (octets.size != 4) return null
        val numbers = octets.map { part ->
            if (part.isEmpty() || part.length > 3 || part.any { !it.isDigit() }) return null
            val value = part.toIntOrNull() ?: return null
            if (value !in 0..255) return null
            value
        }
        val bits = parts[1].toIntOrNull() ?: return null
        if (bits !in 1..32) return null
        val value = (numbers[0].toLong() shl 24) or
            (numbers[1].toLong() shl 16) or
            (numbers[2].toLong() shl 8) or numbers[3].toLong()
        val mask = if (bits == 32) 0xFFFFFFFFL else (0xFFFFFFFFL shl (32 - bits)) and 0xFFFFFFFFL
        val network = value and mask
        val canonical = listOf(
            (network ushr 24) and 0xFF,
            (network ushr 16) and 0xFF,
            (network ushr 8) and 0xFF,
            network and 0xFF,
        ).joinToString(".") + "/$bits"
        if (canonical == "0.0.0.0/0") return null
        return canonical
    }

    private fun strings(values: Iterable<String>): JsonArray =
        JsonArray(values.map(::JsonPrimitive))

    fun compile(setup: VpnSetup, selfPackage: String, lockdown: Boolean = false, cacheFile: String = ""): String =
        compile(CompileInput(setup, selfPackage, lockdown, cacheFile))

    fun blockAll(selfPackage: String): String = buildJsonObject {
        putJsonObject("log") {
            put("level", "warn")
            put("timestamp", false)
        }
        putJsonObject("dns") {
            putJsonArray("servers") {
                add(obj("type" to "local", "tag" to "local"))
            }
            putJsonArray("rules") {
                add(obj("action" to "reject"))
            }
            put("final", "local")
            put("strategy", "ipv4_only")
        }
        putJsonArray("inbounds") {
            add(tunInbound(selfPackage))
        }
        putJsonArray("outbounds") {
            add(obj("type" to "direct", "tag" to "direct"))
        }
        putJsonObject("route") {
            putJsonArray("rules") {
                add(obj("inbound" to arr("tun"), "protocol" to "dns", "action" to "hijack-dns"))
                add(obj("inbound" to arr("tun"), "port" to 53, "network" to "udp", "action" to "hijack-dns"))
                add(obj("inbound" to arr("tun"), "action" to "reject", "no_drop" to true))
                add(obj("action" to "reject", "no_drop" to true))
            }
            put("final", "direct")
            put("auto_detect_interface", true)
            put("default_domain_resolver", "local")
        }
    }.toString()

    private fun tunInbound(selfPackage: String, extraExcluded: List<String> = emptyList()): JsonObject = buildJsonObject {
        put("type", "tun")
        put("tag", "tun")
        put("address", arr("$TUN_ADDR/$TUN_PREFIX"))
        put("mtu", 9000)
        put("auto_route", true)
        put("strict_route", true)
        put("stack", "gvisor")
        put("udp_timeout", "30m")
        put("exclude_package", JsonArray((listOf(selfPackage) + extraExcluded).distinct().map(::JsonPrimitive)))
    }

    private fun safeReason(error: Exception): String {
        val message = error.message?.trim().orEmpty()
        if (message.isEmpty() || message.length > 240) return "Check its settings."
        if (message.any { it == '\n' || it == '\r' || it.isISOControl() }) return "Check its settings."
        return message
    }

    private fun safeRouteName(route: VpnRoute): String =
        route.name.trim().takeIf { it.isNotEmpty() } ?: "Unnamed"

    private fun arr(vararg values: String): JsonArray = JsonArray(values.map(::JsonPrimitive))

    private fun obj(vararg pairs: Pair<String, Any>): JsonObject = JsonObject(
        pairs.associate { (key, value) ->
            key to when (value) {
                is String -> JsonPrimitive(value)
                is Number -> JsonPrimitive(value)
                is Boolean -> JsonPrimitive(value)
                is JsonArray -> value
                else -> error("Unsupported value")
            }
        },
    )

    companion object {
        /** An IPv4 address or CIDR, no prefix means /32, or null unless strictly that and without leading zeros. */
        fun ipv4(cidr: String): Pair<Long, Int>? {
            val g = IPV4.matchEntire(cidr.trim())?.groupValues ?: return null
            val o = g.subList(1, 5).map { it.toInt() }
            val len = g[5].ifEmpty { "32" }.toInt()
            if (o.any { it > 255 } || len > 32 || g.subList(1, 6).any { it.length > 1 && it.startsWith('0') }) return null
            return o.fold(0L) { acc, value -> acc shl 8 or value.toLong() } to len
        }

        /** [cidr] with host bits cleared, or null if [ipv4] rejects it. */
        fun canonical(cidr: String): String? = ipv4(cidr)?.let { (address, length) ->
            val mask = if (length == 0) 0L else (0xFFFFFFFFL shl (32 - length)) and 0xFFFFFFFFL
            val network = address and mask
            listOf(
                (network ushr 24) and 0xFF,
                (network ushr 16) and 0xFF,
                (network ushr 8) and 0xFF,
                network and 0xFF,
            ).joinToString(".") + "/$length"
        }

        private val IPV4 = Regex("(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})(?:/(\\d{1,2}))?")

        const val TUN_ADDR = "172.19.0.1"
        const val TUN_PREFIX = 30
        const val TUN_DNS = "172.19.0.2"
        const val TS_TAILNET_DNS_TAG = "ts-tailnet-dns"
        const val TS_EXIT_DNS_TAG = "ts-exit-dns"
        const val TAILNET_DNS_ADDR = "100.100.100.100"
        const val EXIT_DNS_ADDR = "1.1.1.1"
    }
}