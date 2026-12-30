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
        if (route.viaNative) {
            if (!isNativeCapable(route)) return "${route.name}: this provider doesn't offer one-tunnel multi-hop"
            val provider = route.provider
            if (entry == null || !isProviderWireGuard(entry) || entry.provider != provider) {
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
        if (entry == null) return "${route.name}: Entry route removed"
        if (entry.id == route.id) return "${route.name}: a route can't go through itself"
        if (entry.via != null) return "${route.name}: its entry already uses a Via"
        if (entry.kind == ROUTE_KIND_SOCKS5) return "${route.name}: a phone proxy can't be a Via entry"
        if (entry.kind == ROUTE_KIND_TAILSCALE_EXIT) return "${route.name}: a Tailscale exit node can't be a Via entry"
        if (entry.kind == ROUTE_KIND_SHADOWSOCKS && !entry.ss?.plugin.isNullOrBlank()) {
            return "${route.name}: a Shadowsocks entry with a plugin can't be used"
        }
        if (route.kind == ROUTE_KIND_PROVIDER) {
            val provider = route.provider?.let { Providers.get(it) }
            if (provider?.viaUnsafe == true) return "${route.name}: ${provider.name} routes can't use Via"
        }
        if (providerDisguised(setup, route) || providerDisguised(setup, entry)) {
            return "${route.name}: Disguise doesn't work with Via yet. Turn Disguise off"
        }
        val endpoint = exitEndpoint(route) ?: return "${route.name}: needs a server address, not a name"
        if (!isIpv4(endpoint)) return "${route.name}: needs an IPv4 server address"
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
                !providerDisguised(setup, entry)
        }

    fun label(setup: VpnSetup, route: VpnRoute): String {
        val entry = route.via?.let { setup.route(it) } ?: return if (route.via != null) "Entry route removed" else "Straight to the server"
        val base = entry.name
        val collisions = setup.routes.count { it.id != entry.id && it.name.equals(entry.name, true) }
        return if (collisions > 0) "$base · ${route.providerLocation?.label ?: entry.kind}" else base
    }

    fun activeIdsWithEntries(setup: VpnSetup, activeIds: List<String>): List<String> {
        val out = linkedSetOf<String>()
        for (id in activeIds) {
            out += id
            val route = setup.route(id) ?: continue
            if (route.via != null && !route.viaNative) out += route.via
        }
        return out.toList()
    }
}
