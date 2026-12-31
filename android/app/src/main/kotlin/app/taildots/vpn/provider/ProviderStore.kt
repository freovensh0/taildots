package app.taildots.vpn.provider

import app.taildots.vpn.WgPeer
import app.taildots.vpn.validWgKey
import java.io.IOException

// Derived from Unbraid provider link picker and rotation, GPL-3.0-or-later.

/** One resolved provider link for a route, already checked against the provider's authority. */
data class ResolvedProvider(
    val provider: String,
    val link: ProviderLink,
    val dns: String?,
    val junk: Int,
    val mtu: Int,
)

/** The shareable part of a provider route, kept only in memory for reconnects. */
data class ProviderLinkCache(
    val provider: String,
    val location: ProviderLocation,
    val link: ProviderLink,
)

/** Resolved links and per-route reasons for a compile pass. */
class ProviderPlan(
    val links: Map<String, ResolvedProvider> = emptyMap(),
    val unavailable: Map<String, String> = emptyMap(),
)

object ProviderStore {
    const val CATALOG_STALE_MS = 24 * 60 * 60 * 1000L
    const val JUNK_COUNT = 5
    const val RATE_LIMIT_MS = 30 * 60_000L

    private class Count(val account: String, val others: Int, val at: Long)

    private val counts = java.util.concurrent.ConcurrentHashMap<String, Count>()
    private val failedPorts = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val failedHops = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val rotationLock = Any()

    fun clients(http: HttpClient): ProviderClient =
        ProviderClient(http, { provider, key -> Providers.option(provider, key) })

    fun resetTransient() {
        failedPorts.clear()
        failedHops.clear()
        AutoProtocol.reset()
        counts.clear()
        Providers.signedInAt.clear()
    }

    fun settingUp(provider: String, now: Long = System.currentTimeMillis()): Boolean {
        val at = Providers.signedInAt[provider] ?: return false
        val window = Providers.get(provider)?.keySetup ?: return false
        return window > 0 && now - at in 0..window
    }

    fun rotateDue(
        setup: app.taildots.vpn.VpnSetup,
        provider: String,
        account: String,
        http: HttpClient,
        now: Long = System.currentTimeMillis(),
        finishOnly: Boolean = false,
        replace: (String, String, String) -> Boolean,
    ): Boolean = synchronized(rotationLock) {
        val p = Providers.get(provider) ?: return false
        val days = Providers.option(provider, ROTATE_OPT)?.takeIf { it != "off" }?.toIntOrNull()
        var expected = account
        val changed = p.rotate(account, days, now, finishOnly, { blob ->
            replace(provider, expected, blob).also { if (it) expected = blob }
        }, http)
        if (changed) Providers.signedInAt[provider] = now
        changed
    }

    fun inUse(provider: String, account: String, http: HttpClient, now: Long = System.currentTimeMillis()): Int? =
        runCatching { Providers.get(provider)?.inUse(account, http) }.getOrNull()?.also { all ->
            val count = counts[provider]
            if (all == null || count != null && count.account == account && all < count.others) {
                counts.remove(provider)
            }
        }

    fun others(provider: String, account: String, now: Long = System.currentTimeMillis()): Int =
        counts[provider]?.takeIf { it.account == account && now - it.at in 0..RATE_LIMIT_MS }?.others ?: 0

    fun counted(provider: String, account: String, all: Int?, own: Int, ownAfter: Int, now: Long = System.currentTimeMillis()) {
        if (all == null || own != ownAfter) counts.remove(provider) else counts[provider] =
            Count(account, (all - own).coerceAtLeast(0), now)
    }

    fun limitLine(provider: String, account: String, own: Int): String {
        val p = Providers.get(provider) ?: return ""
        val protocol = runCatching { p.limit(account) }.getOrNull() ?: return ""
        val level = Limits.effective(protocol, Providers.option(provider, LIMIT_OPT))
        return if (level == null) {
            Limits.line(p.name, null, protocol.unit, own)
        } else {
            val all = if (protocol.perTunnel) own else own
            Limits.line(p.name, level, protocol.unit, own, all)
        }
    }

    fun tunnels(setup: app.taildots.vpn.VpnSetup, provider: String): Int =
        setup.routes.filter { it.kind == app.taildots.vpn.ROUTE_KIND_PROVIDER && it.provider == provider }
            .map { r -> r.providerPin?.let { "${it.host}|${it.name}|${r.providerProtocol.orEmpty()}" } ?: r.id }
            .distinct().size

    fun over(
        old: app.taildots.vpn.VpnSetup,
        new: app.taildots.vpn.VpnSetup,
        accounts: Map<String, String>,
        now: Long = System.currentTimeMillis(),
    ): Limits.Over? = new.routes.filter { it.kind == app.taildots.vpn.ROUTE_KIND_PROVIDER }
        .mapNotNull { it.provider }.distinct().firstNotNullOfOrNull { provider ->
            val account = accounts[provider] ?: return@firstNotNullOfOrNull null
            val p = Providers.get(provider) ?: return@firstNotNullOfOrNull null
            val level = runCatching { p.limit(account) }.getOrNull()?.takeIf { it.perTunnel } ?: return@firstNotNullOfOrNull null
            val limit = Limits.effective(level, Providers.option(provider, LIMIT_OPT)) ?: return@firstNotNullOfOrNull null
            val n = tunnels(new, provider)
            val others = others(provider, account)
            Limits.Over(provider, limit, n + others, level.unit, others)
                .takeIf { n + others > limit && n > tunnels(old, provider) }
        }

    fun option(setup: app.taildots.vpn.VpnSetup, provider: String, key: String): String? =
        setup.providerOptions[provider]?.get(key) ?: Providers.get(provider)?.defaults?.get(key) ?: COMMON_DEFAULTS[key]

    fun optionValue(setup: app.taildots.vpn.VpnSetup, provider: String, key: String): String? =
        setup.providerOptions[provider]?.get(key) ?: Providers.get(provider)?.defaults?.get(key) ?: COMMON_DEFAULTS[key]

    fun setOption(setup: app.taildots.vpn.VpnSetup, provider: String, key: String, value: String): app.taildots.vpn.VpnSetup {
        val current = setup.providerOptions[provider].orEmpty().toMutableMap()
        val def = Providers.get(provider)?.defaults?.get(key) ?: COMMON_DEFAULTS[key]
        if (value.isEmpty() || value == def) current.remove(key) else current[key] = value
        return setup.copy(providerOptions = setup.providerOptions + (provider to current))
    }

    fun catalogueFresh(setup: app.taildots.vpn.VpnSetup, provider: String, now: Long = System.currentTimeMillis()): Boolean =
        setup.providerCatalogs[provider]?.let { now - it.updatedAt in 0..CATALOG_STALE_MS } == true

    fun cacheCatalog(
        setup: app.taildots.vpn.VpnSetup,
        provider: String,
        countries: List<ProviderCountry>,
        now: Long = System.currentTimeMillis(),
    ): app.taildots.vpn.VpnSetup {
        val previous = setup.providerCatalogs[provider]
        val merged = if (countries.isEmpty() && previous != null) previous else ProviderCatalog(countries, now)
        if (merged == previous) return setup
        return setup.copy(providerCatalogs = setup.providerCatalogs + (provider to merged))
    }

    /** The cached copy of a pinned server, rechecked against the refreshed list by the provider when connecting. */
    fun pinFromCatalog(
        setup: app.taildots.vpn.VpnSetup,
        provider: String,
        pin: ProviderServer,
    ): ProviderServer? = setup.providerCatalogs[provider]?.servers?.firstOrNull {
        it.host == pin.host && it.name == pin.name
    }

    fun addRoute(
        setup: app.taildots.vpn.VpnSetup,
        name: String,
        id: String,
        provider: String,
        loc: ProviderLocation,
        protocol: String?,
        pin: ProviderServer?,
        protect: Boolean? = null,
    ): app.taildots.vpn.VpnSetup = app.taildots.vpn.VpnRoutes.addProvider(
        setup,
        name,
        id,
        provider,
        loc,
        protocol,
        pin,
        protect,
    )

    fun removeProvider(setup: app.taildots.vpn.VpnSetup, provider: String): app.taildots.vpn.VpnSetup = setup.copy(
        routes = setup.routes.filterNot { it.kind == app.taildots.vpn.ROUTE_KIND_PROVIDER && it.provider == provider },
        providerAccounts = setup.providerAccounts - provider,
        providerOptions = setup.providerOptions - provider,
        providerCatalogs = setup.providerCatalogs - provider,
        providerSignedOut = setup.providerSignedOut - provider,
    )

    fun references(setup: app.taildots.vpn.VpnSetup, provider: String): List<String> {
        val routeIds = setup.routes.filter { it.kind == app.taildots.vpn.ROUTE_KIND_PROVIDER && it.provider == provider }
            .map { it.id }.toSet()
        if (routeIds.isEmpty()) return emptyList()
        val refs = mutableListOf<String>()
        setup.profiles.forEach { profile ->
            val uses = mutableListOf<String>()
            if (profile.defaultRouteId in routeIds) uses += "default"
            val apps = profile.apps.filterValues { it in routeIds }.keys.sorted()
            if (apps.isNotEmpty()) uses += "apps: ${apps.joinToString(", ")}"
            if (uses.isNotEmpty()) refs += "${profile.name} (${uses.joinToString(" and ")})"
        }
        return refs
    }

    fun resolve(
        setup: app.taildots.vpn.VpnSetup,
        activeIds: Collection<String>,
        accounts: Map<String, String>,
        http: HttpClient,
        options: (String, String) -> String?,
        step: Map<String, Int> = emptyMap(),
        online: Boolean = true,
        providerUnavailable: Map<String, String> = emptyMap(),
        onRefuse: (String, ProviderAuthException) -> Unit = { _, _ -> },
        now: Long = System.currentTimeMillis(),
    ): ProviderPlan {
        val links = LinkedHashMap<String, ResolvedProvider>()
        val unavailable = LinkedHashMap<String, String>()
        val used = HashSet<String>()
        val account = { p: String -> accounts[p] }

        for (id in activeIds) {
            val route = setup.route(id)?.takeIf { it.kind == app.taildots.vpn.ROUTE_KIND_PROVIDER } ?: continue
            val providerId = route.provider ?: run {
                unavailable[id] = "This route has no provider."
                continue
            }
            val provider = Providers.get(providerId) ?: run {
                unavailable[id] = "This provider isn't supported."
                continue
            }
            providerUnavailable[providerId]?.let { reason ->
                unavailable[id] = reason
                continue
            }
            val blob = account(providerId)
            if (blob == null) {
                unavailable[id] = "Sign in to ${provider.name} for ${route.name}."
                continue
            }
            val loc = (route.providerLocation ?: ProviderLocation(providerId)).let { l ->
                l.copy(provider = providerId, pinned = route.providerPin ?: l.pinned, protocol = route.providerProtocol ?: l.protocol)
            }
            val protocol = route.providerProtocol?.takeIf { it != AUTO_PROTOCOL }
            val hasVia = route.via != null
            val effectiveLoc = loc.copy(protocol = protocol)
            val cacheKey = route.id
            try {
                val earlyProblem = app.taildots.vpn.Via.viaProblem(setup, route)
                if (earlyProblem != null) throw ProviderUnsupported(earlyProblem)
                val disguiseOpt = options(providerId, DISGUISE_OPT)?.takeIf { it != "off" }
                if (hasVia && disguiseOpt != null) {
                    throw ProviderUnsupported("${route.name}: Disguise doesn't work with Via yet. Turn Disguise off")
                }
                val link = if (!online) {
                    throw IOException("${provider.name} is offline.")
                } else {
                    val auto = route.providerProtocol == AUTO_PROTOCOL
                    val effective = if (auto && !hasVia) {
                        val tcp = AutoProtocol.onTcp(route.id)
                        effectiveLoc.copy(protocol = if (tcp) "openvpn_tcp" else null)
                    } else if (auto) {
                        effectiveLoc.copy(protocol = null)
                    } else effectiveLoc
                    val fresh = try {
                        Providers.withOptions(options) {
                            provider.connect(effective, blob, http) { key -> options(providerId, key) }
                        }
                    } catch (e: ProviderUnsupported) {
                        if (!hasVia && auto && providerId == "airvpn" && !AutoProtocol.onTcp(route.id)) {
                            val fallback = Providers.withOptions(options) {
                                provider.connect(effective.copy(protocol = "openvpn_tcp"), blob, http) { key -> options(providerId, key) }
                            }
                            AutoProtocol.toTcp(route.id)
                            fallback
                        } else throw e
                    } catch (e: IOException) {
                        if (!hasVia && auto && providerId == "airvpn" && !AutoProtocol.onTcp(route.id)) {
                            val fallback = Providers.withOptions(options) {
                                provider.connect(effective.copy(protocol = "openvpn_tcp"), blob, http) { key -> options(providerId, key) }
                            }
                            AutoProtocol.toTcp(route.id)
                            fallback
                        } else throw e
                    }
                    Addr.usable(fresh)
                    if (loc.pinned != null && fresh.server.host != loc.pinned!!.host) {
                        throw ProviderNoLongerOffered(loc.pinned!!)
                    }
                    fresh
                }
                if (!provider.trusts(link, blob)) throw ProviderUnsupported("This ${provider.name} route needs to be re-added or signed in again.")
                val wg = link as? WgProviderLink
                val disguise = options(providerId, DISGUISE_OPT)
                if (disguise == "shadowsocks" && wg != null && !wg.offers("shadowsocks")) {
                    throw ProviderUnsupported("${link.server.name} can't be reached through Shadowsocks right now. Pick another server, or turn Disguise off on the ${provider.name} page")
                }
                if (disguise == "v2ray" && wg != null && !wg.offers("v2ray")) {
                    throw ProviderUnsupported("${link.server.name} can't be reached through V2Ray right now. Pick another server, or turn Disguise off on the ${provider.name} page")
                }
                val replaced = if (wg != null) {
                    val port = pickPort(setup, providerId, wg, options, step[cacheKey] ?: 0, false)
                    val endpoint = replaceEndpoint(port, wg, options)
                    val disguised = applyDisguise(wg, disguise)
                    val junk = if (options(providerId, JUNK_OPT) == "on") JUNK_COUNT else 0
                    val mtu = if (disguised.ss != null || disguised.disguise != null) MTU_MIN else {
                        val v = options(providerId, MTU_OPT)
                        if (v.isNullOrEmpty() || v == AUTO) MTU_MIN else v.toIntOrNull()?.coerceIn(MTU_MIN, MTU_MAX) ?: MTU_MIN
                    }
                    wg.copy(peer = disguised.peer.copy(endpoint = endpoint, mtu = mtu), disguise = disguised.disguise, ss = disguised.ss)
                        .let { ResolvedProvider(providerId, it, peerDns(provider, options, it, route.providerProtect), junk, mtu) }
                } else {
                    ResolvedProvider(providerId, link, null, 0, MTU_MIN)
                }
                if (route.viaNative && route.via != null) {
                    val baseLink = replaced.link as? WgProviderLink
                        ?: throw ProviderUnsupported("${route.name}: multi-hop works for WireGuard routes only")
                    val hopPort = baseLink.hopPort
                        ?: throw ProviderUnsupported("${route.name}: ${baseLink.server.name} doesn't say how to reach it by multi-hop right now. Try again later, or use two tunnels")
                    val entryRoute = setup.route(route.via)
                        ?: throw ProviderUnsupported("${route.name}: Entry route removed")
                    val entryLink = links[entryRoute.id]?.link as? WgProviderLink ?: if (online) {
                        val entryProvider = entryRoute.provider?.let { Providers.get(it) }
                            ?: throw ProviderUnsupported("${route.name}: its entry has no provider")
                        val entryAccount = account(entryRoute.provider)
                            ?: throw ProviderUnsupported("Sign in to ${entryProvider.name} for ${entryRoute.name}.")
                        val entryLoc = (entryRoute.providerLocation ?: ProviderLocation(entryRoute.provider)).let { l ->
                            l.copy(provider = entryRoute.provider, pinned = entryRoute.providerPin ?: l.pinned, protocol = entryRoute.providerProtocol ?: l.protocol)
                        }
                        val raw = try {
                            Providers.withOptions(options) {
                                entryProvider.connect(entryLoc, entryAccount, http) { key -> options(entryRoute.provider, key) }
                            }
                        } catch (e: ProviderNoLongerOffered) {
                            throw ProviderUnsupported("${route.name}: its entry ${entryRoute.name} is on a server that's no longer offered. Choose another for ${entryRoute.name}")
                        }
                        Addr.usable(raw)
                        if (entryLoc.pinned != null && raw.server.host != entryLoc.pinned!!.host) {
                            throw ProviderNoLongerOffered(entryLoc.pinned!!)
                        }
                        raw as? WgProviderLink
                            ?: throw ProviderUnsupported("${route.name}: its entry ${entryRoute.name} has no WireGuard server")
                    } else {
                        throw ProviderUnsupported("${route.name} waits for ${entryRoute.name}, the route it goes through")
                    }
                    if (entryLink.server.ip == baseLink.server.ip) {
                        throw ProviderUnsupported("${route.name} and its entry are on the same server")
                    }
                    val entryCountry = entryLink.server.country.ifEmpty { entryRoute.providerLocation?.countryCode.orEmpty() }
                    val exitCountry = baseLink.server.country.ifEmpty { route.providerLocation?.countryCode.orEmpty() }
                    if (entryCountry.isEmpty() || exitCountry.isEmpty() || entryCountry.equals(exitCountry, true)) {
                        throw ProviderUnsupported("${route.name} and its entry must be in two different countries. Pick servers in two countries")
                    }
                    val hopEndpoint = "${entryLink.server.ip}:$hopPort"
                    val hopped = baseLink.copy(
                        peer = baseLink.peer.copy(endpoint = hopEndpoint),
                        hopEntry = entryLink.server.ip,
                    )
                    val finalMtu = baseLink.peer.mtu.coerceIn(1280, 1500)
                    val finalResolved = ResolvedProvider(
                        providerId,
                        hopped,
                        peerDns(provider, options, hopped, route.providerProtect),
                        replaced.junk,
                        finalMtu,
                    )
                    links[id] = finalResolved
                    used += "${providerId}|${finalResolved.link.server.ip.ifEmpty { finalResolved.link.server.host }}"
                    continue
                }
                val serverId = "${providerId}|${replaced.link.server.ip.ifEmpty { replaced.link.server.host }}"
                if (loc.pinned == null && providerId == "mullvad" && serverId in used) {
                    // Try a different Mullvad relay for an unpinned route when available.
                    val list = runCatching { provider.servers(effectiveLoc, blob, http, 10) }.getOrNull().orEmpty()
                    val other = list.firstOrNull { "${providerId}|${it.ip.ifEmpty { it.host }}" !in used }
                    if (other != null) {
                        val retryLoc = effectiveLoc.copy(pinned = other)
                        val retry = Providers.withOptions(options) { provider.connect(retryLoc, blob, http) { key -> options(providerId, key) } }
                        val rwg = retry as? WgProviderLink
                        if (rwg != null) {
                            val rport = pickPort(setup, providerId, rwg, options, step[cacheKey] ?: 0, false)
                            val rendpoint = replaceEndpoint(rport, rwg, options)
                            val rdis = applyDisguise(rwg, disguise)
                            val rjunk = if (options(providerId, JUNK_OPT) == "on") JUNK_COUNT else 0
                            val rmtu = if (rdis.ss != null || rdis.disguise != null) MTU_MIN else {
                                val v = options(providerId, MTU_OPT)
                                if (v.isNullOrEmpty() || v == AUTO) MTU_MIN else v.toIntOrNull()?.coerceIn(MTU_MIN, MTU_MAX) ?: MTU_MIN
                            }
                            links[id] = ResolvedProvider(
                                providerId,
                                rwg.copy(peer = rdis.peer.copy(endpoint = rendpoint, mtu = rmtu), disguise = rdis.disguise, ss = rdis.ss),
                                peerDns(provider, options, rwg, route.providerProtect), rjunk, rmtu,
                            )
                            used += "${providerId}|${retry.server.ip.ifEmpty { retry.server.host }}"
                            continue
                        }
                    }
                }
                links[id] = replaced
                used += serverId
            } catch (e: ProviderAuthException) {
                onRefuse(providerId, e)
                unavailable[id] = e.message ?: "Sign in to ${provider.name} again."
            } catch (e: ProviderNoLongerOffered) {
                unavailable[id] = "${e.message ?: "Server no longer offered"}."
            } catch (e: ProviderFail) {
                unavailable[id] = e.message ?: "This ${provider.name} route isn't available."
            } catch (e: IOException) {
                unavailable[id] = e.message?.takeIf { it.isNotBlank() } ?: "Couldn't reach ${provider.name}."
            } catch (e: Exception) {
                unavailable[id] = "This ${provider.name} route can't be used."
            }
        }
        return ProviderPlan(links, unavailable)
    }

    private data class Disguised(val peer: WgPeer, val disguise: Disguise?, val ss: SsHop?)

    private fun applyDisguise(link: WgProviderLink, mode: String?): Disguised {
        val d = link.disguise
        val ss = link.ss
        if (mode == "v2ray" && d != null) {
            val port = d.wgPort.takeIf { it in 1..65535 } ?: link.peer.endpoint.substringAfterLast(':').toIntOrNull() ?: 51820
            val host = link.peer.endpoint.substringBeforeLast(':').removePrefix("[").removeSuffix("]")
            return Disguised(link.peer.copy(endpoint = "$host:$port"), d, null)
        }
        if (mode == "shadowsocks" && ss != null && ss.valid()) {
            val peer = link.peer
            val port = peer.endpoint.substringAfterLast(':').toIntOrNull() ?: 51820
            return Disguised(peer.copy(endpoint = "${ss.server}:$port"), null, ss)
        }
        return Disguised(link.peer, null, null)
    }

    private fun peerDns(provider: Provider, options: (String, String) -> String?, link: WgProviderLink, protect: Boolean?): String? {
        val enabled = protect ?: (options(provider.id, PROTECT) == "on")
        return if (enabled) provider.blockingDns { key -> options(provider.id, key) } else link.peer.dns.firstOrNull()
    }

    private fun pickPort(
        setup: app.taildots.vpn.VpnSetup,
        provider: String,
        link: WgProviderLink,
        options: (String, String) -> String?,
        step: Int,
        hasVia: Boolean,
    ): Int {
        val current = link.peer.endpoint.substringAfterLast(':').toIntOrNull() ?: 51820
        val listed = link.ports
        if (listed.isEmpty()) return current
        val configured = options(provider, PORT_OPT)?.toIntOrNull()?.takeIf { it in 1..65535 }
        return when {
            configured != null -> configured
            hasVia -> current
            else -> listed[Math.floorMod(step, listed.size)]
        }
    }

    private fun replaceEndpoint(port: Int, link: WgProviderLink, options: (String, String) -> String?): String {
        val entry = options(link.server.name, ENTRY_OPT)?.toIntOrNull()?.takeIf { it > 0 }
        val host = entry?.let { i -> link.entries.getOrNull(i - 1) }
            ?: link.peer.endpoint.substringBeforeLast(':').removePrefix("[").removeSuffix("]")
        return "$host:$port"
    }

    fun portStepKey(provider: String, location: ProviderLocation, routeId: String): String =
        "$provider|$routeId|${location.countryCode}|${location.countryId}|${location.cityId}|${location.region}|${location.group}"

    data class ProviderClient(val http: HttpClient, val options: (String, String) -> String?)
}
