package app.taildots.vpn

import java.util.Base64
import kotlinx.serialization.Serializable

// Derived from Unbraid WgConf and related models, GPL-3.0-or-later.

@Serializable
data class WgPeer(
    val name: String,
    val privateKey: String,
    val address: List<String>,
    val publicKey: String,
    val presharedKey: String? = null,
    val endpoint: String,
    val allowedIps: List<String>,
    val dns: List<String> = emptyList(),
    val mtu: Int = 1420,
    /** Seconds between keepalives as an imported config asks, 0 means off, null uses 25 seconds. */
    val keepalive: Int? = null,
) {
    override fun toString(): String = "WgPeer(endpoint=$endpoint)"
}

/** Parses a wg-quick style .conf with one peer. Throws IllegalArgumentException with a readable reason. */
object WgConf {
    private val KEY = Regex("[A-Za-z0-9+/]{43}=")
    private val AMNEZIA = setOf("jc", "jmin", "jmax", "s1", "s2", "s3", "s4", "h1", "h2", "h3", "h4", "i1", "i2", "i3", "i4", "i5")

    private const val BAD_RANGE = "Invalid AllowedIPs range in the config"
    private val LABEL = Regex("[A-Za-z0-9_]([A-Za-z0-9_-]{0,61}[A-Za-z0-9_])?")

    /**
     * Throws unless [endpoint] is `host:port` with a DNS name or an IPv4 address, or `[IPv6]:port`: what the engine
     * reads as an address or a name to look up. Neither part is quoted in the error. Nothing is looked up here.
     */
    fun checkEndpoint(endpoint: String) {
        splitEndpoint(endpoint)
    }

    /** The host and decimal port of a validated WireGuard endpoint. */
    fun splitEndpoint(endpoint: String): Pair<String, String> = if (endpoint.startsWith("[")) {
        val close = endpoint.indexOf(']')
        require(close > 0 && endpoint.startsWith("]:", close)) { "Endpoint needs host:port" }
        require(ipv6(endpoint.substring(1, close))) { "Endpoint has an invalid host" }
        endpoint.substring(1, close) to endpoint.substring(close + 2)
    } else {
        require(':' in endpoint) { "Endpoint needs host:port" }
        val host = endpoint.substringBeforeLast(':')
        val port = endpoint.substringAfterLast(':')
        require(port.isNotEmpty() && port.all { it in '0'..'9' } && port.toIntOrNull() in 1..65535) { "Endpoint needs host:port" }
        require(hostname(host)) { "Endpoint has an invalid host" }
        host to port
    }

    /** A dotted IPv4 address, or a DNS name, where an all-numeric host must be a valid address. */
    private fun hostname(h: String): Boolean = when {
        h.isEmpty() || h.length > 253 -> false
        h.all { it in '0'..'9' || it == '.' } -> Compiler.ipv4(h)?.second == 32
        else -> h.removeSuffix(".").split('.').all(LABEL::matches)
    }

    /** An IPv6 address in text form, with or without :: and a dotted IPv4 tail, with no zone. */
    fun ipv6(h: String): Boolean {
        val colon = h.lastIndexOf(':')
        if (colon < 0 || h.length > 45) return false
        val tail = h.substring(colon + 1)
        val s = if ('.' in tail) {
            if (tail.any { it !in '0'..'9' && it != '.' } || Compiler.ipv4(tail)?.second != 32) return false
            h.substring(0, colon + 1) + "0:0"
        } else h
        val halves = s.split("::")
        if (halves.size > 2) return false
        val groups = halves.flatMap { if (it.isEmpty()) emptyList() else it.split(':') }
        if (groups.any { g -> g.length !in 1..4 || g.any { it !in '0'..'9' && it.lowercaseChar() !in 'a'..'f' } }) return false
        return if (halves.size == 2) groups.size <= 7 else groups.size == 8
    }

    fun parse(raw: String, name: String): WgPeer {
        val text = raw.removePrefix("\uFEFF")
        require(text.length <= 16_384) { "That file is too large for a WireGuard config" }
        require(Regex("(?im)^\\s*\\[peer]").findAll(text).count() == 1) { "Config must have exactly one [Peer]" }
        val kv = mutableMapOf<String, String>()
        var section = ""
        for (l in text.lineSequence()) {
            val line = l.substringBefore('#').trim()
            if (line.startsWith("[")) { section = line.lowercase(); continue }
            val k = line.substringBefore('=', "").trim().lowercase()
            if (k.isEmpty()) continue
            require(k !in AMNEZIA) { "Obfuscated (AmneziaWG) configs aren't supported" }
            val key = "$section.$k"
            val v = line.substringAfter('=').trim()
            kv[key] = kv[key]?.let { "$it,$v" } ?: v
        }
        fun need(k: String) = kv[k] ?: throw IllegalArgumentException("Missing ${k.substringAfter('.')} in the config")
        fun list(k: String) = kv[k].orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }
        // A bad key is named by its field and never quoted.
        fun key(k: String, field: String) = need(k).also { require(KEY.matches(it) && validWgKey(it)) { "Invalid $field in the config" } }
        val endpoint = need("[peer].endpoint")
        checkEndpoint(endpoint)
        val address = list("[interface].address").filter { ':' !in it }.map { if ('/' in it) it else "$it/32" }
        // The engine refuses a whole setup over one bad address, so each is checked here. IPv6 is dropped.
        require(address.all { Compiler.ipv4(it) != null }) { "Invalid Address in the config" }
        val allowed = list("[peer].allowedips").filter { ':' !in it }
        // The range is not quoted: what was pasted into the wrong line could be a key or a password.
        allowed.forEach { require(Compiler.ipv4(it) != null) { BAD_RANGE } }
        return WgPeer(
            name = name,
            privateKey = key("[interface].privatekey", "PrivateKey"),
            // A bare address is a host address, and the engine needs the prefix.
            address = address
                .ifEmpty { throw IllegalArgumentException("Config has no IPv4 address") },
            publicKey = key("[peer].publickey", "PublicKey"),
            presharedKey = kv["[peer].presharedkey"]?.also { require(KEY.matches(it) && validWgKey(it)) { "Invalid PresharedKey in the config" } },
            endpoint = endpoint,
            allowedIps = allowed.ifEmpty { throw IllegalArgumentException("Config has no IPv4 AllowedIPs") },
            dns = list("[interface].dns").filter { Compiler.ipv4(it)?.second == 32 && '/' !in it },
            mtu = kv["[interface].mtu"]?.let { value ->
                value.toIntOrNull()?.coerceIn(1280, 1500)
                    ?: throw IllegalArgumentException("Invalid MTU in the config")
            } ?: 1420,
            keepalive = kv["[peer].persistentkeepalive"]?.let { v ->
                if (v.equals("off", ignoreCase = true)) 0 else v.toIntOrNull()?.takeIf { it in 0..65535 } ?: throw IllegalArgumentException("Invalid PersistentKeepalive in the config")
            },
        )
    }

    /** [p] as a wg-quick config that [parse] reads back to [p], its name aside. */
    fun text(p: WgPeer) = buildString {
        append("[Interface]\nPrivateKey = ${p.privateKey}\nAddress = ${p.address.joinToString(", ")}\n")
        if (p.dns.isNotEmpty()) append("DNS = ${p.dns.joinToString(", ")}\n")
        append("MTU = ${p.mtu}\n[Peer]\nPublicKey = ${p.publicKey}\n")
        p.presharedKey?.let { append("PresharedKey = $it\n") }
        append("Endpoint = ${p.endpoint}\nAllowedIPs = ${p.allowedIps.joinToString(", ")}\n")
        p.keepalive?.let { append("PersistentKeepalive = $it\n") }
    }

    /**
     * Throws unless [p] sends all IPv4 traffic through its peer, as a route must: 0.0.0.0/0, or ranges
     * that together cover every address, 0.0.0.0/1 and 128.0.0.0/1. Subnet-only profiles cannot be a route.
     */
    fun requireFullTunnel(p: WgPeer) {
        var covered = 0L // every address below this is in some range
        val ranges = mutableListOf<Pair<Long, Long>>()
        for (cidr in p.allowedIps) {
            val parsed = Compiler.ipv4(cidr) ?: throw IllegalArgumentException(BAD_RANGE)
            val address: Long = parsed.first
            val length: Int = parsed.second
            val size: Long = 1L shl (32 - length)
            val start: Long = (address / size) * size
            ranges.add(Pair(start, start + size))
        }
        ranges.sortWith(Comparator { left, right -> left.first.compareTo(right.first) })
        for (range in ranges) {
            val start: Long = range.first
            val end: Long = range.second
            if (start <= covered) covered = maxOf(covered, end)
        }
        require(covered >= 1L shl 32) {
            "This config doesn't cover every IPv4 address, so subnet-only configs cannot be used as a route. Use AllowedIPs 0.0.0.0/0 or ranges that cover every address"
        }
    }
}

private val WG_KEY = Regex("[A-Za-z0-9+/]{43}=")

/** A WireGuard key as the engine reads it: 32 bytes in padded standard Base64 ending with an equals sign. */
fun validWgKey(k: String): Boolean = WG_KEY.matches(k) && runCatching { Base64.getDecoder().decode(k).size == 32 }.getOrDefault(false)
