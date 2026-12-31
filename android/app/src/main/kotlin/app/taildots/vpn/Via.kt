package app.taildots.vpn

import app.taildots.vpn.provider.ProviderStore
import app.taildots.vpn.provider.Providers


object Via {
    const val VIA_MTU = 1200

    private fun isProviderWireGuard(route: VpnRoute): Boolean = route.kind == ROUTE_KIND_PROVIDER

    fun isWireGuardExit(route: VpnRoute): Boolean = route.kind == ROUTE_KIND_WIREGUARD || isProviderWireGuard(route)

    fun isNativeCapable(route: VpnRoute): Boolean =
        isProviderWireGuard(route) && route.provider?.let { Providers.get(it)?.nativeHop == true } == true

    fun providerDisguised(setup: VpnSetup, route: VpnRoute): Boolean {
        val provider = route.provider ?: return false
        return ProviderStore.option(setup, provider, "disguise")?.let { it != "off" } == true
    }

    fun viaProblem(setup: VpnSetup, route: VpnRoute, entry: VpnRoute? = route.via?.let { setup.route(it) }): String? {
        val entryId = route.via ?: return null
        if (!isWireGuardExit(route)) return "${route.name}: only WireGuard routes can use Via"
        if (entry == null) return "${route.name}: Entry route removed"
        if (route.viaNative) {
            if (!isNativeCapable(route)) return "${route.name}: this provider doesn't offer one-tunnel multi-hop"
            val provider = route.provider
            if (entry.id == route.id || entry.via != null || !isProviderWireGuard(entry) || entry.provider != provider) {
                return "${route.name}: one-tunnel multi-hop needs an entry of the same provider"
            }
            if (!isNativeCapable(entry)) return "${route.name}: one-tunnel multi-hop needs an entry of the same provider"
            if (providerDisguised(setup, route) || providerDisguised(setup, entry)) {
                return "${route.name}: Disguise doesn't work with Via yet. Turn Disguise off"
            }
            val rc = route.providerLocation?.countryCode
            val ec = entry.providerLocation?.countryCode
            if (!rc.isNullOrBlank() && !ec.isNullOrBlank() && rc.equals(ec, true)) {
                return "${route.name} and its entry must be in two different countries for one-tunnel multi-hop"
            }
            return null
        }
        if (entry.id == route.id) return "${route.name}: a route can't go through itself"
        if (entry.via != null) return "${route.name}: its entry already uses a Via"
        if (entry.kind == ROUTE_KIND_SOCKS5) return "${route.name}: a phone proxy can't be a Via entry"
        if (entry.kind == ROUTE_KIND_TAILSCALE_EXIT) return "${route.name}: a Tailscale exit node can't be a Via entry"
        if (entry.kind == ROUTE_KIND_SHADOWSOCKS && !entry.ss?.plugin.isNullOrBlank()) {
            return "${route.name}: a Shadowsocks entry with a plugin can't be used"
        }
        if (route.kind == ROUTE_KIND_PROVIDER) {
            val protocol = route.providerProtocol
            if (protocol == "openvpn_udp" || protocol == "openvpn_tcp") {
                return "${route.name}: only WireGuard routes can use Via"
            }
            val provider = route.provider?.let { Providers.get(it) }
            if (provider?.viaUnsafe == true) return "${route.name}: ${provider.name} routes can't use Via: setting one up contacts its server directly"
        }
        if (providerDisguised(setup, route) || providerDisguised(setup, entry)) {
            return "${route.name}: Disguise doesn't work with Via yet. Turn Disguise off"
        }
        if (route.kind == ROUTE_KIND_PROVIDER) {
            val pinIp = route.providerPin?.ip?.takeIf { it.isNotBlank() }
            if (pinIp != null && !isIpv4(pinIp)) return "${route.name}: needs an IPv4 server address to go through another route"
        } else {
            val raw = route.wg?.endpoint?.substringBeforeLast(':').orEmpty()
            if (raw.isEmpty()) return "${route.name}: needs a server address, not a name, to go through another route"
            if (':' in raw) return "${route.name}: needs an IPv4 server address to go through another route"
            if (!isIpv4(raw)) return "${route.name}: needs a server address, not a name, to go through another route"
        }
        return null
    }

    fun exitEndpoint(route: VpnRoute): String? = when (route.kind) {
        ROUTE_KIND_WIREGUARD -> route.wg?.endpoint?.let { it.substringBeforeLast(':').removePrefix("[").removeSuffix("]") }
        ROUTE_KIND_PROVIDER -> route.providerPin?.ip?.takeIf { it.isNotBlank() }
        else -> null
    }

    private fun isIpv4(value: String): Boolean = Compiler.ipv4("$value/32")?.second == 32

    fun eligibleEntries(setup: VpnSetup, route: VpnRoute): List<VpnRoute> =
        setup.routes.filter { entry ->
            entry.id != route.id && entry.via == null &&
                entry.kind != ROUTE_KIND_SOCKS5 && entry.kind != ROUTE_KIND_TAILSCALE_EXIT &&
                !(entry.kind == ROUTE_KIND_SHADOWSOCKS && !entry.ss?.plugin.isNullOrBlank()) &&
                !providerDisguised(setup, entry) && !providerDisguised(setup, route)
        }

    private fun entryBase(entry: VpnRoute): String = listOfNotNull(
        entry.name,
        entry.provider?.takeIf { entry.kind == ROUTE_KIND_PROVIDER }?.let { Providers.short(it) },
    ).joinToString(" · ")

    fun labelFor(setup: VpnSetup, route: VpnRoute, entry: VpnRoute): String {
        val candidates = (eligibleEntries(setup, route).filter { it.id != entry.id } + entry)
        val names = candidates.associate { it.id to entryBase(it) }.toMutableMap()
        val base = names[entry.id] ?: entryBase(entry)
        if (names.values.count { it == base } > 1) {
            val place = entry.providerLocation?.let { listOfNotNull(it.country, it.city).joinToString(" · ") }
                ?.takeIf { it.isNotEmpty() }
                ?: when (entry.kind) {
                    ROUTE_KIND_WIREGUARD -> "WireGuard"
                    ROUTE_KIND_SHADOWSOCKS -> "Shadowsocks"
                    ROUTE_KIND_OPENVPN -> "OpenVPN"
                    else -> entry.kind
                }
            names[entry.id] = "$base · $place"
        }
        return names[entry.id] ?: base
    }

    fun label(setup: VpnSetup, route: VpnRoute): String {
        val entry = route.via?.let { setup.route(it) } ?: return if (route.via != null) "Entry route removed" else "Straight to the server"
        return labelFor(setup, route, entry)
    }

    fun tag(route: VpnRoute, routes: List<VpnRoute>): String? = route.via?.let { entryId ->
        val entry = routes.firstOrNull { it.id == entryId } ?: return@let "?"
        when {
            entry.kind == ROUTE_KIND_WIREGUARD -> "WG"
            entry.kind == ROUTE_KIND_SHADOWSOCKS -> "SS"
            entry.kind == ROUTE_KIND_OPENVPN -> "OV"
            entry.kind == ROUTE_KIND_PROVIDER -> Providers.short(entry.provider.orEmpty())
            else -> entry.name.take(4).uppercase()
        }
    }

    fun spoken(route: VpnRoute, routes: List<VpnRoute>): String {
        val entry = route.via?.let { id -> routes.firstOrNull { it.id == id } } ?: return ""
        return ", via ${entry.name}${if (route.viaNative) ", one tunnel" else ""}"
    }

    fun activeIdsWithEntries(setup: VpnSetup, activeIds: List<String>): List<String> {
        val out = linkedSetOf<String>()
        for (id in activeIds) {
            out += id
            val route = setup.route(id) ?: continue
            if (route.via != null && !route.viaNative) {
                setup.route(route.via)?.let { out += it.id }
            }
        }
        return out.toList()
    }
}
