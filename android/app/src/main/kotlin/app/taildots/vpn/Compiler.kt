package app.taildots.vpn

import app.taildots.core.TailnetStatus
import app.taildots.core.TailscaleLoopback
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
)

class Compiler(
    private val routeCompilers: Map<String, RouteCompiler> = emptyMap(),
) {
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
        val activeIds = linkedSetOf<String>()
        if (defaultId != DIRECT) activeIds += defaultId
        profile.appAssignments.values.forEach { id ->
            if (id != DIRECT && id != defaultId) activeIds += id
        }
        val compiled = LinkedHashMap<String, CompiledRoute>()
        val tailscaleRoutes = LinkedHashMap<String, VpnRoute>()
        for (id in activeIds) {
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
            val compiler = routeCompilers[route.kind]
                ?: throw VpnCompileException("Route '${safeRouteName(route)}' can't be used. Check its settings.")
            val result = try {
                compiler.compile(route)
            } catch (error: VpnCompileException) {
                throw error
            } catch (error: Exception) {
                throw VpnCompileException("Route '${safeRouteName(route)}' can't be used. Check its settings.")
            }
            if (result.tag.isBlank()) {
                throw VpnCompileException("Route '${safeRouteName(route)}' can't be used. Check its settings.")
            }
            compiled[id] = result
        }
        val defaultTag = if (defaultId == DIRECT) DIRECT else compiled.getValue(defaultId).tag
        val assignments = profile.appAssignments.entries
            .filter { (_, id) -> id != defaultId }
            .groupBy({ it.value }, { it.key })
            .toSortedMap()

        val tailscale = if (tailscaleRoutes.isNotEmpty()) {
            compileTailscale(input)
        } else {
            null
        }

        val routeRules = buildJsonArray {
            add(obj("inbound" to arr("tun"), "protocol" to "dns", "action" to "hijack-dns"))
            add(obj("inbound" to arr("tun"), "port" to 53, "network" to "udp", "action" to "hijack-dns"))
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
            }
        }

        var dnsFinal = "local"
        val dnsRules = buildJsonArray {
            compiled.values.forEach { route -> route.dnsRules.forEach { add(it) } }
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
                    add(obj("type" to "local", "tag" to "local"))
                    compiled.values.forEach { route -> route.dnsServers.forEach { add(it) } }
                    tailscale?.dnsServers?.forEach { add(it) }
                }
                putJsonArray("rules") { dnsRules.forEach { add(it) } }
                put("final", dnsFinal)
                put("strategy", "ipv4_only")
            }
            putJsonArray("inbounds") {
                add(tunInbound(input.selfPackage))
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
        val activeIds = setup.activeRouteIds(profile)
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

    private fun tunInbound(selfPackage: String): JsonObject = buildJsonObject {
        put("type", "tun")
        put("tag", "tun")
        put("address", arr("$TUN_ADDR/$TUN_PREFIX"))
        put("mtu", 9000)
        put("auto_route", true)
        put("strict_route", true)
        put("stack", "gvisor")
        put("udp_timeout", "30m")
        put("exclude_package", arr(selfPackage))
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
        const val TUN_ADDR = "172.19.0.1"
        const val TUN_PREFIX = 30
        const val TUN_DNS = "172.19.0.2"
        const val TS_TAILNET_DNS_TAG = "ts-tailnet-dns"
        const val TS_EXIT_DNS_TAG = "ts-exit-dns"
        const val TAILNET_DNS_ADDR = "100.100.100.100"
        const val EXIT_DNS_ADDR = "1.1.1.1"
    }
}