package app.taildots.vpn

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

data class CompileInput(
    val setup: VpnSetup,
    val selfPackage: String,
    val lockdown: Boolean = false,
    val cacheFile: String = "",
    val profile: VpnProfile? = null,
)

class Compiler(
    private val routeCompilers: Map<String, RouteCompiler> = emptyMap(),
) {
    fun compile(input: CompileInput): String {
        val setup = input.setup
        val profile = input.profile ?: setup.activeProfile
            ?: throw MissingDefault("No VPN profile is selected. Save or select a profile in VPN.")
        val defaultId = profile.defaultRouteId?.takeIf { it.isNotBlank() }
            ?: throw MissingDefault("No default route is selected for this profile. Choose a default route in VPN.")
        val activeIds = linkedSetOf<String>()
        if (defaultId != DIRECT) activeIds += defaultId
        profile.appAssignments.values.forEach { id ->
            if (id != DIRECT && id != defaultId) activeIds += id
        }
        val compiled = LinkedHashMap<String, CompiledRoute>()
        for (id in activeIds) {
            val route = setup.route(id)
            if (route == null) {
                if (id == defaultId) {
                    throw MissingDefault("The default route no longer exists. Choose another default route in VPN.")
                }
                throw VpnCompileException("A route assigned to apps no longer exists. Choose another route in VPN.")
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
        val routeRules = buildJsonArray {
            add(obj("inbound" to arr("tun"), "protocol" to "dns", "action" to "hijack-dns"))
            add(obj("inbound" to arr("tun"), "port" to 53, "network" to "udp", "action" to "hijack-dns"))
            for ((id, packages) in assignments) {
                val tag = if (id == DIRECT) DIRECT else compiled[id]?.tag ?: continue
                add(obj("package_name" to JsonArray(packages.sorted().map(::JsonPrimitive)), "outbound" to tag))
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
                }
                putJsonArray("rules") {
                    compiled.values.forEach { route -> route.dnsRules.forEach { add(it) } }
                }
                put("final", "local")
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
    }
}