package app.taildots.vpn

import java.text.BreakIterator
import app.taildots.vpn.config.ImportedConfig
import app.taildots.vpn.config.SubscriptionSource
import app.taildots.vpn.provider.ProviderLocation
import app.taildots.vpn.provider.ProviderServer
import java.util.UUID
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable

// Derived from Unbraid vpn and data models, GPL-3.0-or-later.

const val DIRECT = "direct"
const val BLOCK = "block"
const val TS_TAG = "home-ts"
const val ROUTE_KIND_TAILNET = "tailnet"
const val ROUTE_KIND_TAILSCALE_EXIT = "tailscale_exit"
const val ROUTE_KIND_WIREGUARD = "wireguard"
const val ROUTE_KIND_OPENVPN = "openvpn"
const val ROUTE_KIND_SHADOWSOCKS = "shadowsocks"
const val ROUTE_KIND_SOCKS5 = "socks5"
const val ROUTE_KIND_PROVIDER = "provider"
const val ROUTE_KIND_CONFIG = "config"
const val MAX_PROFILES = 20
const val PROFILE_NAME_MAX = 24
const val INITIAL_PROFILE_ID = "default"
const val DEFAULT_PROFILE_NAME = "Default"

private const val BIDI_CONTROLS = "\u200E\u200F\u202A\u202B\u202C\u202D\u202E\u2066\u2067\u2068\u2069\u061C\u2028\u2029"

@Serializable
data class VpnRoute(
    val id: String,
    val name: String,
    val kind: String = "",
    val exitNodeId: String? = null,
    val exitNodeName: String? = null,
    val wg: WgPeer? = null,
    val ovpn: OvpnProfile? = null,
    val ss: SsProfile? = null,
    val socks5: Socks5Profile? = null,
    val provider: String? = null,
    val providerLocation: ProviderLocation? = null,
    val providerProtocol: String? = null,
    val providerPin: ProviderServer? = null,
    val providerProtect: Boolean? = null,
    val providerUnavailable: String? = null,
    val config: ImportedConfig? = null,
    val configUnavailable: String? = null,
    val subscriptionId: String? = null,
    val via: String? = null,
    val viaNative: Boolean = false,
) {
    override fun toString(): String = "VpnRoute(id=$id, name=$name, kind=$kind)"
}

val VpnRoute.isTailscale: Boolean
    get() = kind == ROUTE_KIND_TAILNET || kind == ROUTE_KIND_TAILSCALE_EXIT

@Serializable
data class VpnProfile(
    val id: String,
    val name: String,
    val defaultRouteId: String? = null,
    val apps: Map<String, String> = emptyMap(),
    val appSigners: Map<String, String> = emptyMap(),
    val sites: Map<String, String> = emptyMap(),
    val blockLan: Boolean = true,
)

@Serializable
data class VpnSetup(
    val version: Int = FORMAT_VERSION,
    val routes: List<VpnRoute> = emptyList(),
    val profiles: List<VpnProfile> = listOf(defaultProfile()),
    val activeProfileId: String = INITIAL_PROFILE_ID,
    val providerAccounts: Map<String, String> = emptyMap(),
    val providerOptions: Map<String, Map<String, String>> = emptyMap(),
    val providerCatalogs: Map<String, app.taildots.vpn.provider.ProviderCatalog> = emptyMap(),
    val providerSignedOut: Map<String, Long> = emptyMap(),
    val subscriptions: List<SubscriptionSource> = emptyList(),
    val filter: VpnFilter = VpnFilter(),
    val dnsRules: List<DnsRule> = emptyList(),
    val tailnetDnsToggle: Boolean = true,
    val tailnetDnsCopy: TailnetDns? = null,
    val onNet: Map<String, String> = emptyMap(),
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val perWifi: Boolean = false,
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val onWifi: Map<String, String> = emptyMap(),
) {
    val activeProfile: VpnProfile?
        get() = profiles.firstOrNull { it.id == activeProfileId } ?: profiles.firstOrNull()

    fun route(id: String?): VpnRoute? = id?.let { target -> routes.firstOrNull { it.id == target } }

    fun globalTailnetRouteId(profile: VpnProfile?): String? {
        if (profile?.defaultRouteId != DIRECT) return null
        return routes.firstOrNull { it.kind == ROUTE_KIND_TAILNET }?.id
    }

    fun activeRouteIds(profile: VpnProfile, installedPackages: Set<String>? = null): List<String> {
        val ids = linkedSetOf<String>()
        profile.defaultRouteId?.takeIf { it.isNotBlank() && it != DIRECT }?.let { ids += it }
        globalTailnetRouteId(profile)?.let { ids += it }
        profile.apps.forEach { (pkg, id) ->
            if (installedPackages != null && pkg !in installedPackages) return@forEach
            if (id != DIRECT && id != BLOCK) ids += id
        }
        profile.sites.values.forEach { id -> if (id != DIRECT && id != BLOCK) ids += id }
        DnsRules.activeRouteIds(this).forEach { id -> if (id != DIRECT && id != BLOCK) ids += id }
        return Via.activeIdsWithEntries(this, ids.toList())
    }

    companion object {
        const val FORMAT_VERSION = 12

        fun defaultProfile(): VpnProfile = VpnProfile(
            id = INITIAL_PROFILE_ID,
            name = DEFAULT_PROFILE_NAME,
        )

        fun fresh(): VpnSetup = VpnSetup(
            version = FORMAT_VERSION,
            routes = emptyList(),
            profiles = listOf(defaultProfile()),
            activeProfileId = INITIAL_PROFILE_ID,
        )
    }
}

sealed interface VpnNameResult {
    data class Valid(val name: String) : VpnNameResult
    data class Invalid(val message: String) : VpnNameResult
}

object VpnProfiles {
    fun graphemeCount(value: String): Int {
        val iterator = BreakIterator.getCharacterInstance()
        iterator.setText(value)
        var count = 0
        while (iterator.next() != BreakIterator.DONE) count++
        return count
    }

    fun validateName(raw: String, setup: VpnSetup, exceptProfileId: String? = null): VpnNameResult {
        val name = raw.trim()
        if (name.isEmpty()) return VpnNameResult.Invalid("Enter a profile name.")
        if (graphemeCount(name) > PROFILE_NAME_MAX) {
            return VpnNameResult.Invalid("Use $PROFILE_NAME_MAX characters or fewer.")
        }
        if (name.any { it.isISOControl() || it in BIDI_CONTROLS }) {
            return VpnNameResult.Invalid("Profile names can't contain control characters.")
        }
        val duplicate = setup.profiles.any { profile ->
            profile.id != exceptProfileId && profile.name.equals(name, ignoreCase = true)
        }
        if (duplicate) return VpnNameResult.Invalid("A profile with this name already exists.")
        return VpnNameResult.Valid(name)
    }

    fun newProfileId(): String = "p-${UUID.randomUUID()}"

    fun newProfile(setup: VpnSetup, name: String, newId: String): VpnSetup {
        require(setup.profiles.size < MAX_PROFILES) { "Profile limit reached" }
        val created = VpnProfile(id = newId, name = name)
        return setup.copy(profiles = setup.profiles + created, activeProfileId = newId)
    }

    fun select(setup: VpnSetup, profileId: String): VpnSetup =
        setup.copy(activeProfileId = profileId)

    fun rename(setup: VpnSetup, profileId: String, name: String): VpnSetup =
        setup.copy(
            profiles = setup.profiles.map { profile ->
                if (profile.id == profileId) profile.copy(name = name) else profile
            },
        )

    fun delete(setup: VpnSetup, profileId: String): VpnSetup =
        setup.copy(
            profiles = setup.profiles.filterNot { it.id == profileId },
        )

    fun revertActiveProfile(setup: VpnSetup, profileId: String): VpnSetup =
        if (setup.profiles.any { it.id == profileId }) setup.copy(activeProfileId = profileId) else setup
}

object VpnRoutes {
    fun graphemeCount(value: String): Int = VpnProfiles.graphemeCount(value)

    fun truncateName(value: String, max: Int = PROFILE_NAME_MAX): String {
        val trimmed = value.trim()
        if (trimmed.isEmpty()) return ""
        if (graphemeCount(trimmed) <= max) return trimmed
        val iterator = BreakIterator.getCharacterInstance()
        iterator.setText(trimmed)
        var count = 0
        var end = 0
        while (count < max) {
            val next = iterator.next()
            if (next == BreakIterator.DONE) break
            end = next
            count++
        }
        return trimmed.substring(0, end).trimEnd()
    }

    fun defaultExitName(nodeName: String): String =
        truncateName(nodeName).ifEmpty { "Exit node" }

    fun validateName(raw: String, setup: VpnSetup, exceptRouteId: String? = null): VpnNameResult {
        val name = raw.trim()
        if (name.isEmpty()) return VpnNameResult.Invalid("Enter a route name.")
        if (graphemeCount(name) > PROFILE_NAME_MAX) {
            return VpnNameResult.Invalid("Use $PROFILE_NAME_MAX characters or fewer.")
        }
        if (name.any { it.isISOControl() || it in BIDI_CONTROLS }) {
            return VpnNameResult.Invalid("Route names can't contain control characters.")
        }
        val duplicate = setup.routes.any { route ->
            route.id != exceptRouteId && route.name.equals(name, ignoreCase = true)
        }
        if (duplicate) return VpnNameResult.Invalid("A route with this name already exists.")
        return VpnNameResult.Valid(name)
    }

    fun newRouteId(): String = "route-${UUID.randomUUID()}"

    fun addTailnet(setup: VpnSetup, name: String, id: String): VpnSetup =
        setup.copy(
            routes = setup.routes + VpnRoute(
                id = id,
                name = name,
                kind = ROUTE_KIND_TAILNET,
            ),
        )

    fun addExit(setup: VpnSetup, name: String, id: String, nodeId: String, nodeName: String): VpnSetup =
        setup.copy(
            routes = setup.routes + VpnRoute(
                id = id,
                name = name,
                kind = ROUTE_KIND_TAILSCALE_EXIT,
                exitNodeId = nodeId,
                exitNodeName = nodeName,
            ),
        )

    fun addWireGuard(setup: VpnSetup, name: String, id: String, peer: WgPeer): VpnSetup =
        setup.copy(
            routes = setup.routes + VpnRoute(
                id = id,
                name = name,
                kind = ROUTE_KIND_WIREGUARD,
                wg = peer.copy(name = name),
            ),
        )

    fun addOpenVpn(setup: VpnSetup, name: String, id: String, profile: OvpnProfile): VpnSetup =
        setup.copy(
            routes = setup.routes + VpnRoute(
                id = id,
                name = name,
                kind = ROUTE_KIND_OPENVPN,
                ovpn = profile.copy(name = name),
            ),
        )

    fun addShadowsocks(setup: VpnSetup, name: String, id: String, profile: SsProfile): VpnSetup =
        setup.copy(
            routes = setup.routes + VpnRoute(
                id = id,
                name = name,
                kind = ROUTE_KIND_SHADOWSOCKS,
                ss = profile.copy(name = name),
            ),
        )

    fun addSocks5(setup: VpnSetup, name: String, id: String, profile: Socks5Profile): VpnSetup =
        setup.copy(
            routes = setup.routes + VpnRoute(
                id = id,
                name = name,
                kind = ROUTE_KIND_SOCKS5,
                socks5 = profile.copy(name = name),
            ),
        )

    fun addProvider(
        setup: VpnSetup,
        name: String,
        id: String,
        provider: String,
        location: ProviderLocation,
        protocol: String?,
        pin: ProviderServer?,
        protect: Boolean? = null,
    ): VpnSetup =
        setup.copy(
            routes = setup.routes + VpnRoute(
                id = id,
                name = name,
                kind = ROUTE_KIND_PROVIDER,
                provider = provider,
                providerLocation = location,
                providerProtocol = protocol,
                providerPin = pin,
                providerProtect = protect,
            ),
        )

    fun addConfig(
        setup: VpnSetup,
        name: String,
        id: String,
        config: ImportedConfig,
        subscriptionId: String? = null,
    ): VpnSetup =
        setup.copy(
            routes = setup.routes + VpnRoute(
                id = id,
                name = name,
                kind = ROUTE_KIND_CONFIG,
                config = config,
                subscriptionId = subscriptionId,
            ),
        )

    fun setDefault(setup: VpnSetup, routeId: String): VpnSetup {
        val active = setup.activeProfile ?: return setup
        return setup.copy(
            profiles = setup.profiles.map { profile ->
                if (profile.id == active.id) profile.copy(defaultRouteId = routeId) else profile
            },
        )
    }

    fun remove(setup: VpnSetup, routeId: String): VpnSetup =
        setup.copy(routes = setup.routes.filterNot { it.id == routeId })

    fun update(setup: VpnSetup, route: VpnRoute): VpnSetup =
        setup.copy(routes = setup.routes.map { existing -> if (existing.id == route.id) route else existing })

    fun referencingProfiles(setup: VpnSetup, routeId: String): List<String> =
        setup.profiles.mapNotNull { profile ->
            val uses = mutableListOf<String>()
            if (profile.defaultRouteId == routeId) uses += "default"
            val apps = profile.apps.entries.filter { it.value == routeId }.map { it.key }.sorted()
            if (apps.isNotEmpty()) uses += "apps: ${apps.joinToString(", ")}"
            val sites = profile.sites.entries.filter { it.value == routeId }.map { it.key }.sorted()
            if (sites.isNotEmpty()) uses += "websites: ${sites.take(3).joinToString(", ")}${if (sites.size > 3) " and ${sites.size - 3} more" else ""}"
            if (uses.isEmpty()) null else "${profile.name} (${uses.joinToString(" and ")})"
        }

    fun referencingSites(setup: VpnSetup, routeId: String): List<String> =
        setup.profiles.flatMap { profile -> profile.sites.entries.filter { it.value == routeId }.map { it.key } }

    fun referencingVia(setup: VpnSetup, routeId: String): List<String> =
        setup.routes.filter { it.via == routeId }.map { it.name }

    fun referencingRoutes(setup: VpnSetup, provider: String): List<String> =
        setup.routes.filter { it.kind == ROUTE_KIND_PROVIDER && it.provider == provider }.map { it.name }
}