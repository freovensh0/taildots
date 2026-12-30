package app.taildots.vpn.config

import java.util.Base64
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject


const val MAX_LINK_BYTES = 8 * 1024
const val MAX_CONFIG_BYTES = 64 * 1024
const val MAX_SUB_BYTES = 2 * 1024 * 1024

@Serializable
data class TlsConfig(
    val enabled: Boolean = true,
    val sni: String? = null,
    val alpn: List<String> = emptyList(),
    val insecure: Boolean = false,
    val fingerprint: String? = null,
    val certificate: String? = null,
    val realityPublicKey: String? = null,
    val realityShortId: String? = null,
) {
    fun apply(builder: JsonObjectBuilder) {
        if (!enabled) return
        builder.putJsonObject("tls") {
            put("enabled", true)
            sni?.takeIf { it.isNotBlank() }?.let { put("server_name", it) }
            if (alpn.isNotEmpty()) putJsonArray("alpn") { alpn.forEach { add(JsonPrimitive(it)) } }
            if (insecure) put("insecure", true)
            fingerprint?.takeIf { it.isNotBlank() }?.let {
                putJsonObject("utls") {
                    put("enabled", true)
                    put("fingerprint", it)
                }
            }
            certificate?.takeIf { it.isNotBlank() }?.let {
                putJsonArray("certificate") { add(JsonPrimitive(it)) }
            }
            if (realityPublicKey != null || realityShortId != null) {
                putJsonObject("reality") {
                    put("enabled", true)
                    (realityPublicKey ?: "").let { put("public_key", it) }
                    (realityShortId ?: "").let { put("short_id", it) }
                }
            }
        }
    }
}

@Serializable
data class TransportConfig(
    val type: String = "tcp",
    val path: String? = null,
    val host: String? = null,
    val serviceName: String? = null,
    val headers: Map<String, String> = emptyMap(),
    val earlyData: Int? = null,
) {
    fun apply(builder: JsonObjectBuilder) {
        if (type == "tcp") return
        builder.putJsonObject("transport") {
            put("type", type)
            when (type) {
                "ws" -> {
                    path?.takeIf { it.isNotBlank() }?.let { put("path", it) }
                    if (headers.isNotEmpty() || host != null) {
                        putJsonObject("headers") {
                            headers.forEach { (k, v) -> put(k, v) }
                            host?.takeIf { it.isNotBlank() }?.let { put("Host", it) }
                        }
                    }
                    earlyData?.let { put("max_early_data", it) }
                }
                "grpc" -> {
                    serviceName?.takeIf { it.isNotBlank() }?.let { put("service_name", it) }
                }
                "httpupgrade" -> {
                    host?.takeIf { it.isNotBlank() }?.let { put("host", it) }
                    path?.takeIf { it.isNotBlank() }?.let { put("path", it) }
                }
                "http" -> {
                    host?.takeIf { it.isNotBlank() }?.let { put("host", JsonArray(listOf(JsonPrimitive(it)))) }
                    path?.takeIf { it.isNotBlank() }?.let { put("path", it) }
                }
                "quic" -> {
                    host?.takeIf { it.isNotBlank() }?.let { put("host", it) }
                }
            }
        }
    }
}

@Serializable
data class MultiplexConfig(
    val enabled: Boolean = true,
    val protocol: String = "h2mux",
    val maxConnections: Int? = null,
    val padding: Boolean? = null,
)

@Serializable
data class ImportedConfig(
    val protocol: String,
    val server: String,
    val port: Int,
    val credential: String = "",
    val flow: String? = null,
    val alterId: Int = 0,
    val cipher: String? = null,
    val tls: TlsConfig = TlsConfig(),
    val transport: TransportConfig = TransportConfig(),
    val multiplex: MultiplexConfig? = null,
    val upMbps: Int? = null,
    val downMbps: Int? = null,
    val obfs: String? = null,
    val obfsPassword: String? = null,
    val hopPorts: List<Int> = emptyList(),
    val remark: String = "",
    val fingerprint: String = "",
) {
    val insecure: Boolean get() = tls.insecure
    val badge: String
        get() = when (protocol) {
            "vless" -> "VLESS"
            "trojan" -> "Trojan"
            "vmess" -> "VMess"
            "hysteria2" -> "Hy2"
            "anytls" -> "AnyTLS"
            else -> protocol.uppercase()
        }
    val summary: String get() = "$server:$port"
    override fun toString(): String = "ImportedConfig(protocol=$protocol, server=$server, port=$port)"
}

object ConfigImport {
    private const val BIDI = "\u200E\u200F\u202A\u202B\u202C\u202D\u202E\u2066\u2067\u2068\u2069\u061C\u2028\u2029"
    private val UUID_RE = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
    private val HOST_RE = Regex("(?=.{1,253}$)(\\[[0-9a-fA-F:]+]|[a-zA-Z0-9]([a-zA-Z0-9._-]{0,61}[a-zA-Z0-9])?)")
    private val TLS_FINGERPRINTS = setOf("chrome", "firefox", "safari", "ios", "android", "edge", "360", "qq", "random", "randomized")
    private val SECURITY = setOf("aes-128-gcm", "chacha20-poly1305", "auto", "none")

    private fun plain(raw: String, max: Int = 128): String {
        val clean = raw.filterNot { it.isISOControl() || it in BIDI }.trim()
        if (clean.length <= max) return clean
        val b = java.text.BreakIterator.getCharacterInstance().apply { setText(clean) }
        var count = 0
        var end = 0
        while (count < max) {
            val next = b.next()
            if (next == java.text.BreakIterator.DONE) break
            end = next
            count++
        }
        return clean.substring(0, end)
    }

    private fun unpercent(raw: String, what: String): String {
        val s = raw.replace("+", "%20")
        return runCatching { java.net.URLDecoder.decode(s, "UTF-8") }
            .getOrElse { throw IllegalArgumentException("Malformed %-escape in $what") }
    }

    internal fun b64(raw: String): String? = runCatching {
        val s = raw.trim().replace('+', '-').replace('/', '_').trimEnd('=')
        String(Base64.getUrlDecoder().decode(s), Charsets.UTF_8)
    }.getOrNull()

    private fun checkLink(raw: String) {
        require(raw.toByteArray(Charsets.UTF_8).size <= MAX_LINK_BYTES) { "That link is too long" }
    }

    private fun parseHostPort(raw: String, defaultPort: Int? = null): Pair<String, Int> {
        val value = raw.trim()
        require(value.isNotEmpty()) { "The link has no server address" }
        val host: String
        val portText: String
        if (value.startsWith("[")) {
            require(']' in value) { "Invalid server address" }
            host = value.substringAfter('[').substringBefore(']')
            portText = value.substringAfter(']').removePrefix(":")
        } else {
            val idx = value.lastIndexOf(':')
            host = if (idx >= 0) value.substring(0, idx) else value
            portText = if (idx >= 0) value.substring(idx + 1) else ""
        }
        require(host.isNotBlank() && host.none { it.isWhitespace() || it.isISOControl() || it == '/' || it in BIDI }) {
            "Invalid server address"
        }
        require(host.length <= 253) { "The server address is too long" }
        require(HOST_RE.matches(host)) { "Invalid server address" }
        val port = when {
            portText.isEmpty() && defaultPort != null -> defaultPort
            else -> portText.toIntOrNull() ?: throw IllegalArgumentException("Invalid port")
        }
        require(port in 1..65535) { "Invalid port" }
        return host to port
    }

    private data class ParsedLink(
        val scheme: String,
        val body: String,
        val query: Map<String, String>,
        val remark: String,
    )

    private fun splitUrl(link: String, schemes: List<String>, kind: String): ParsedLink {
        checkLink(link)
        val cleaned = link.removePrefix("\uFEFF").trim()
        val scheme = cleaned.substringBefore("://", "").lowercase()
        require(scheme in schemes) { "Unsupported $kind scheme" }
        val rest = cleaned.substringAfter("://")
        val fragment = rest.substringAfter('#', "")
        val noFragment = rest.substringBefore('#')
        val queryText = noFragment.substringAfter('?', "")
        val body = noFragment.substringBefore('?')
        val query = if (queryText.isEmpty()) emptyMap() else queryText.split('&').filter { it.isNotEmpty() }.associate { part ->
            val key = unpercent(part.substringBefore('='), "the link")
            val value = unpercent(part.substringAfter('=', ""), "the link query")
            key.lowercase() to value
        }
        return ParsedLink(scheme, body, query, unpercent(fragment, "the link name"))
    }

    private fun bool(value: String?, name: String): Boolean? = when (value?.lowercase()) {
        null, "" -> null
        "1", "true", "yes" -> true
        "0", "false", "no" -> false
        else -> throw IllegalArgumentException("Invalid $name value")
    }

    private fun commonTls(query: Map<String, String>): TlsConfig {
        val security = query["security"] ?: query["tls"]
        val reality = (query["type"].equals("reality", true) || security.equals("reality", true))
        val tlsEnabled = !security.equals("none", true) && (security.equals("tls", true) || security.equals("reality", true) ||
            "sni" in query || "alpn" in query || "fp" in query || "pbk" in query || "sid" in query || "allowinsecure" in query ||
            "insecure" in query || "skip-cert-verify" in query || "peer" in query)
        if (!tlsEnabled && !reality) return TlsConfig(enabled = false)
        val insecure = bool(query["allowinsecure"] ?: query["insecure"] ?: query["skip-cert-verify"], "insecure TLS") == true
        val fp = query["fp"]?.lowercase()?.also {
            require(it in TLS_FINGERPRINTS) { "Unsupported uTLS fingerprint" }
        }
        val alpn = query["alpn"]?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }?.also { list ->
            require(list.all { it.isNotBlank() && it.none(Char::isISOControl) }) { "Invalid ALPN value" }
        }.orEmpty()
        val sni = query["sni"] ?: query["peer"] ?: query["host"]?.takeIf { !it.contains(',') }
        val pbk = query["pbk"] ?: query["public_key"]
        val sid = query["sid"] ?: query["short_id"]
        val cert = query["cert"] ?: query["certificate"]
        if (reality) {
            require(!pbk.isNullOrBlank()) { "Reality needs a public key (pbk)" }
            require(pbk.length in 43..44 || runCatching { Base64.getUrlDecoder().decode(pbk.trimEnd('=')).size == 32 }.getOrDefault(false)) {
                "Invalid Reality public key (pbk)"
            }
            require(sid == null || sid.length <= 16 && sid.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
                "Invalid Reality short id (sid)"
            }
        }
        return TlsConfig(
            enabled = true,
            sni = sni?.takeIf { it.isNotBlank() },
            alpn = alpn,
            insecure = insecure,
            fingerprint = fp,
            certificate = cert?.takeIf { it.isNotBlank() },
            realityPublicKey = if (reality) pbk else null,
            realityShortId = if (reality) sid else null,
        )
    }

    private fun commonTransport(query: Map<String, String>): TransportConfig {
        val rawType = (query["network"] ?: query["type"] ?: query["transport"] ?: "tcp").lowercase()
        val type = when (rawType) {
            "tcp", "raw", "none", "" -> "tcp"
            "ws", "websocket" -> "ws"
            "grpc", "gun" -> "grpc"
            "httpupgrade" -> "httpupgrade"
            "h2", "http" -> "http"
            "quic" -> "quic"
            else -> throw IllegalArgumentException("Unsupported transport option (network)")
        }
        val path = query["path"]
        val host = query["host"]
        val service = query["servicename"] ?: query["service_name"]
        val ed = (query["ed"] ?: query["early_data"] ?: query["max_early_data"])?.let {
            it.toIntOrNull()?.takeIf { n -> n in 0..65535 } ?: throw IllegalArgumentException("Invalid early data value")
        }
        val headers = query.entries.filter { it.key.startsWith("header.") }.associate { (k, v) -> k.removePrefix("header.") to v }
        return TransportConfig(type, path, host, service, headers, ed)
    }

    private fun commonMultiplex(query: Map<String, String>): MultiplexConfig? {
        val raw = query["mux"] ?: query["multiplex"]
        if (raw.isNullOrBlank() || raw == "0" || raw.equals("false", true)) return null
        val proto = query["mux_protocol"] ?: query["protocol"]?.takeIf { it in setOf("h2mux", "smux", "yamux") } ?: "h2mux"
        require(proto in setOf("h2mux", "smux", "yamux")) { "Unsupported multiplex protocol" }
        val max = (query["mux_max_connections"] ?: query["max_connections"])?.let {
            it.toIntOrNull()?.takeIf { n -> n in 1..1024 } ?: throw IllegalArgumentException("Invalid multiplex connection limit")
        }
        val padding = bool(query["mux_padding"] ?: query["padding"], "multiplex padding")
        return MultiplexConfig(enabled = true, protocol = proto, maxConnections = max, padding = padding)
    }

    private fun disallowUnknown(query: Map<String, String>, allowed: Set<String>) {
        val unknown = query.keys.firstOrNull { it !in allowed }
        require(unknown == null) { "Unsupported option in link: ${unknown?.take(40)}" }
    }

    fun parseLink(link: String): ImportedConfig {
        val raw = link.removePrefix("\uFEFF").trim()
        val scheme = raw.substringBefore("://", "").lowercase()
        return when (scheme) {
            "vless" -> parseVless(raw)
            "trojan" -> parseTrojan(raw)
            "vmess" -> parseVmess(raw)
            "hysteria2", "hy2" -> parseHysteria2(raw)
            "anytls" -> parseAnytls(raw)
            else -> throw IllegalArgumentException("Unsupported link scheme")
        }
    }

    private val VLESS_ALLOWED = setOf(
        "type", "security", "tls", "sni", "peer", "alpn", "fp", "allowinsecure", "insecure", "skip-cert-verify",
        "pbk", "public_key", "sid", "short_id", "cert", "certificate", "flow", "encryption", "headertype", "host", "path",
        "servicename", "service_name", "mode", "network", "transport", "ed", "early_data", "max_early_data", "mux",
        "multiplex", "mux_protocol", "protocol", "mux_max_connections", "max_connections", "mux_padding", "padding", "packet_encoding",
    )

    private fun parseVless(raw: String): ImportedConfig {
        val p = splitUrl(raw, listOf("vless"), "VLESS")
        disallowUnknown(p.query, VLESS_ALLOWED)
        val at = p.body.lastIndexOf('@')
        require(at > 0) { "The VLESS link has no UUID" }
        val uuid = unpercent(p.body.substring(0, at), "the link UUID")
        require(UUID_RE.matches(uuid)) { "The VLESS link has an invalid UUID" }
        val (host, port) = parseHostPort(p.body.substring(at + 1))
        val flow = p.query["flow"]?.takeIf { it.isNotBlank() }?.also {
            require(it == "xtls-rprx-vision") { "Unsupported VLESS flow" }
        }
        val enc = p.query["encryption"]?.takeIf { it.isNotBlank() && it != "none" }
        require(enc == null) { "Unsupported VLESS encryption option" }
        val tls = commonTls(p.query)
        val transport = commonTransport(p.query)
        if (flow != null) require(tls.enabled) { "VLESS flow needs TLS" }
        val mux = commonMultiplex(p.query)
        val cfg = ImportedConfig(
            protocol = "vless", server = host, port = port, credential = uuid, flow = flow,
            tls = tls, transport = transport, multiplex = mux, remark = p.remark,
        )
        return cfg.copy(fingerprint = fingerprint(cfg))
    }

    private val TROJAN_ALLOWED = setOf(
        "type", "security", "tls", "sni", "peer", "alpn", "fp", "allowinsecure", "insecure", "skip-cert-verify",
        "pbk", "public_key", "sid", "short_id", "cert", "certificate", "headertype", "host", "path", "servicename",
        "service_name", "network", "transport", "ed", "early_data", "max_early_data", "mux", "multiplex",
        "mux_protocol", "protocol", "mux_max_connections", "max_connections", "mux_padding", "padding",
    )

    private fun parseTrojan(raw: String): ImportedConfig {
        val p = splitUrl(raw, listOf("trojan"), "Trojan")
        disallowUnknown(p.query, TROJAN_ALLOWED)
        val at = p.body.lastIndexOf('@')
        require(at > 0) { "The Trojan link has no password" }
        val password = unpercent(p.body.substring(0, at), "the link password")
        require(password.isNotEmpty()) { "The Trojan link has an empty password" }
        val (host, port) = parseHostPort(p.body.substring(at + 1))
        val tls = commonTls(p.query.let { if ("security" in it || "tls" in it) it else it + ("security" to "tls") })
        require(tls.enabled) { "The Trojan link needs TLS" }
        val transport = commonTransport(p.query)
        val mux = commonMultiplex(p.query)
        val cfg = ImportedConfig(
            protocol = "trojan", server = host, port = port, credential = password,
            tls = tls, transport = transport, multiplex = mux, remark = p.remark,
        )
        return cfg.copy(fingerprint = fingerprint(cfg))
    }

    private fun parseVmess(raw: String): ImportedConfig {
        checkLink(raw)
        val trimmed = raw.removePrefix("\uFEFF").trim()
        val after = trimmed.substringAfter("://", "")
        if (after.startsWith("{")) return parseVmessJson(trimmed)
        if ('@' !in after.substringBefore('?')) {
            val decoded = b64(after.substringBefore('?'))?.trim()
            if (decoded != null && decoded.startsWith("{")) {
                return parseVmessJsonBody(decoded, trimmed.substringAfter('#', ""))
            }
        }
        return parseVmessUri(trimmed)
    }

    private val VMESS_ALLOWED = setOf(
        "type", "security", "tls", "sni", "peer", "alpn", "fp", "allowinsecure", "insecure", "skip-cert-verify",
        "pbk", "public_key", "sid", "short_id", "cert", "certificate", "headertype", "host", "path", "servicename",
        "service_name", "network", "transport", "ed", "early_data", "max_early_data", "mux", "multiplex",
        "mux_protocol", "protocol", "mux_max_connections", "max_connections", "mux_padding", "padding", "encryption",
    )

    private fun parseVmessUri(raw: String): ImportedConfig {
        val p = splitUrl(raw, listOf("vmess"), "VMess")
        disallowUnknown(p.query, VMESS_ALLOWED)
        val at = p.body.lastIndexOf('@')
        val uuid: String
        val hostPort: String
        if (at > 0) {
            uuid = unpercent(p.body.substring(0, at), "the link user id")
            hostPort = p.body.substring(at + 1)
        } else {
            val decoded = b64(unpercent(p.body, "the link")) ?: throw IllegalArgumentException("The VMess link has no user id")
            val decodedAt = decoded.lastIndexOf('@')
            require(decodedAt > 0) { "The VMess link has no user id" }
            uuid = decoded.substring(0, decodedAt).substringBefore(':')
            hostPort = decoded.substring(decodedAt + 1)
        }
        require(UUID_RE.matches(uuid)) { "The VMess link has an invalid user id" }
        val (host, port) = parseHostPort(hostPort)
        val cipher = p.query["encryption"] ?: p.query["security"]?.takeIf { it != "tls" }
        val security = when {
            cipher == null -> "auto"
            cipher.lowercase() in SECURITY -> cipher.lowercase()
            else -> throw IllegalArgumentException("Unsupported VMess security option")
        }
        val tls = commonTls(p.query)
        val transport = commonTransport(p.query)
        val mux = commonMultiplex(p.query)
        val cfg = ImportedConfig(
            protocol = "vmess", server = host, port = port, credential = uuid, alterId = 0,
            cipher = security, tls = tls, transport = transport, multiplex = mux, remark = p.remark,
        )
        return cfg.copy(fingerprint = fingerprint(cfg))
    }

    private fun parseVmessJson(raw: String): ImportedConfig {
        require(raw.toByteArray(Charsets.UTF_8).size <= MAX_LINK_BYTES) { "That link is too long" }
        val body = b64(raw.substringAfter("://")) ?: throw IllegalArgumentException("Can't decode the VMess link")
        return parseVmessJsonBody(body, raw.substringAfter('#', ""))
    }

    private fun parseVmessJsonBody(body: String, fragment: String): ImportedConfig {
        require(body.toByteArray(Charsets.UTF_8).size <= MAX_CONFIG_BYTES) { "That config is too large" }
        val obj = try { Json.parseToJsonElement(body).jsonObject } catch (e: Exception) { throw IllegalArgumentException("Invalid VMess JSON") }
        fun str(key: String): String? = (obj[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
        val server = str("add")?.trim().orEmpty()
        require(server.isNotEmpty()) { "The VMess config has no server address" }
        val port = str("port")?.toIntOrNull() ?: throw IllegalArgumentException("Invalid port")
        require(port in 1..65535) { "Invalid port" }
        val uuid = str("id")?.trim().orEmpty()
        require(UUID_RE.matches(uuid)) { "Invalid VMess user id" }
        val aid = str("aid")?.toIntOrNull() ?: 0
        require(aid == 0) { "VMess alterId must be 0" }
        val security = str("scy")?.lowercase()?.takeIf { it.isNotBlank() } ?: "auto"
        require(security in SECURITY) { "Unsupported VMess security option" }
        val tlsValue = str("tls")?.lowercase()
        val insecure = bool(str("allowInsecure") ?: str("skip-cert-verify") ?: str("insecure"), "insecure TLS") == true
        val sni = str("sni") ?: str("peer") ?: str("host")?.takeIf { !it.contains(',') }
        val alpn = str("alpn")?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
        val fp = str("fp")?.lowercase()?.also { require(it in TLS_FINGERPRINTS) { "Unsupported uTLS fingerprint" } }
        val net = (str("net") ?: "tcp").lowercase()
        val type = when (net) {
            "tcp", "raw", "" -> "tcp"
            "ws" -> "ws"
            "grpc" -> "grpc"
            "httpupgrade" -> "httpupgrade"
            "h2", "http" -> "http"
            "quic" -> "quic"
            else -> throw IllegalArgumentException("Unsupported transport option (net)")
        }
        val path = str("path")
        val host = str("host")
        val service = str("serviceName") ?: str("service_name") ?: path?.takeIf { type == "grpc" }
        val ed = str("ed")?.toIntOrNull()?.takeIf { it in 0..65535 }
        val tls = TlsConfig(
            enabled = tlsValue == "tls" || tlsValue == "reality" || tlsValue == "1" || tlsValue == "true",
            sni = sni, alpn = alpn, insecure = insecure, fingerprint = fp,
        )
        val cfg = ImportedConfig(
            protocol = "vmess", server = server, port = port, credential = uuid, alterId = 0, cipher = security,
            tls = tls, transport = TransportConfig(type, path, host, service, earlyData = ed), remark = str("ps").orEmpty().ifBlank { fragment },
        )
        return cfg.copy(fingerprint = fingerprint(cfg))
    }

    private val HY2_ALLOWED = setOf(
        "sni", "peer", "insecure", "allowinsecure", "skip-cert-verify", "alpn", "obfs", "obfs-password",
        "obfs_password", "password", "auth", "upmbps", "downmbps", "mport", "ports", "hop", "pinsha256", "cert",
        "fingerprint", "fp",
    )

    private fun parseHysteria2(raw: String): ImportedConfig {
        val p = splitUrl(raw, listOf("hysteria2", "hy2"), "Hysteria2")
        disallowUnknown(p.query, HY2_ALLOWED)
        val at = p.body.lastIndexOf('@')
        require(at > 0) { "The Hysteria2 link has no password" }
        val pass = unpercent(p.body.substring(0, at), "the link password")
        val password = pass.ifEmpty { p.query["password"] ?: p.query["auth"] ?: "" }
        require(password.isNotEmpty()) { "The Hysteria2 link has no password" }
        val (host, port) = parseHostPort(p.body.substring(at + 1), defaultPort = 443)
        val insecure = bool(p.query["insecure"] ?: p.query["allowinsecure"] ?: p.query["skip-cert-verify"], "insecure TLS") == true
        val alpn = p.query["alpn"]?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
        val sni = p.query["sni"] ?: p.query["peer"]
        val obfs = p.query["obfs"]?.takeIf { it.isNotBlank() }?.also {
            require(it == "salamander") { "Unsupported Hysteria2 obfs option" }
        }
        val obfsPass = p.query["obfs-password"] ?: p.query["obfs_password"]
        require(obfs != null || obfsPass == null) { "Hysteria2 obfs password needs obfs=salamander" }
        require(obfsPass != null || obfs == null) { "Hysteria2 obfs needs an obfs-password" }
        val up = p.query["upmbps"]?.let { it.toIntOrNull()?.takeIf { n -> n in 1..10000 } ?: throw IllegalArgumentException("Invalid up speed value") }
        val down = p.query["downmbps"]?.let { it.toIntOrNull()?.takeIf { n -> n in 1..10000 } ?: throw IllegalArgumentException("Invalid down speed value") }
        val hopPorts = parseHopPorts(p.query["mport"] ?: p.query["ports"] ?: p.query["hop"])
        val tls = TlsConfig(enabled = true, sni = sni, alpn = alpn, insecure = insecure, certificate = p.query["pinsha256"] ?: p.query["cert"])
        val cfg = ImportedConfig(
            protocol = "hysteria2", server = host, port = port, credential = password,
            tls = tls, remark = p.remark, upMbps = up, downMbps = down, obfs = obfs, obfsPassword = obfsPass, hopPorts = hopPorts,
        )
        return cfg.copy(fingerprint = fingerprint(cfg))
    }

    private fun parseHopPorts(raw: String?): List<Int> {
        if (raw.isNullOrBlank()) return emptyList()
        val out = mutableListOf<Int>()
        for (part in raw.split(',')) {
            val s = part.trim()
            if (s.isEmpty()) continue
            if ('-' in s) {
                val (aText, bText) = s.split('-', limit = 2)
                val a = aText.toIntOrNull() ?: throw IllegalArgumentException("Invalid port hopping range")
                val b = bText.toIntOrNull() ?: throw IllegalArgumentException("Invalid port hopping range")
                require(a in 1..65535 && b in 1..65535 && a <= b) { "Invalid port hopping range" }
                require(b - a <= 1024) { "Port hopping range is too large" }
                for (p in a..b) out += p
            } else {
                val p = s.toIntOrNull() ?: throw IllegalArgumentException("Invalid port hopping value")
                require(p in 1..65535) { "Invalid port hopping value" }
                out += p
            }
        }
        return out.distinct()
    }

    private val ANYTLS_ALLOWED = setOf(
        "security", "tls", "sni", "peer", "alpn", "fp", "allowinsecure", "insecure", "skip-cert-verify",
        "pbk", "public_key", "sid", "short_id", "cert", "certificate", "mux", "multiplex",
    )

    private fun parseAnytls(raw: String): ImportedConfig {
        val p = splitUrl(raw, listOf("anytls"), "AnyTLS")
        disallowUnknown(p.query, ANYTLS_ALLOWED)
        val at = p.body.lastIndexOf('@')
        require(at > 0) { "The AnyTLS link has no password" }
        val password = unpercent(p.body.substring(0, at), "the link password")
        require(password.isNotEmpty()) { "The AnyTLS link has an empty password" }
        val (host, port) = parseHostPort(p.body.substring(at + 1))
        val tls = commonTls(p.query.let { if ("security" in it || "tls" in it) it else it + ("security" to "tls") })
        require(tls.enabled) { "The Trojan link needs TLS" }
        val mux = commonMultiplex(p.query)
        val cfg = ImportedConfig(
            protocol = "anytls", server = host, port = port, credential = password,
            tls = tls, multiplex = mux, remark = p.remark,
        )
        return cfg.copy(fingerprint = fingerprint(cfg))
    }

    fun fingerprint(cfg: ImportedConfig): String = Json { encodeDefaults = true }
        .encodeToString(ImportedConfig.serializer(), cfg.copy(fingerprint = "", remark = ""))
        .let { java.security.MessageDigest.getInstance("SHA-256").digest(it.toByteArray()) }
        .joinToString("") { "%02x".format(it) }

    fun sanitizeName(raw: String, protocol: String, host: String): String {
        val clean = plain(raw, 128)
        return clean.ifBlank { "$protocol · $host" }
    }

    fun outbound(tag: String, cfg: ImportedConfig): JsonObject {
        require(cfg.server.isNotBlank()) { "Config has no server address" }
        require(cfg.port in 1..65535) { "Config has an invalid port" }
        return buildJsonObject {
            put("tag", tag)
            when (cfg.protocol) {
                "vless" -> {
                    require(UUID_RE.matches(cfg.credential)) { "Invalid VLESS UUID" }
                    put("type", "vless")
                    put("server", cfg.server)
                    put("server_port", cfg.port)
                    put("uuid", cfg.credential)
                    cfg.flow?.let { put("flow", it) }
                    cfg.tls.apply(this)
                    if (cfg.transport.type == "quic") {
                        putJsonObject("transport") { put("type", "quic") }
                    } else cfg.transport.apply(this)
                    cfg.multiplex?.let { m ->
                        putJsonObject("multiplex") {
                            put("enabled", true)
                            put("protocol", m.protocol)
                            m.maxConnections?.let { put("max_connections", it) }
                            m.padding?.let { put("padding", it) }
                        }
                    }
                }
                "trojan" -> {
                    require(cfg.credential.isNotEmpty()) { "Trojan password is empty" }
                    put("type", "trojan")
                    put("server", cfg.server)
                    put("server_port", cfg.port)
                    put("password", cfg.credential)
                    cfg.tls.apply(this)
                    cfg.transport.apply(this)
                    cfg.multiplex?.let { m ->
                        putJsonObject("multiplex") {
                            put("enabled", true)
                            put("protocol", m.protocol)
                            m.maxConnections?.let { put("max_connections", it) }
                            m.padding?.let { put("padding", it) }
                        }
                    }
                }
                "vmess" -> {
                    require(UUID_RE.matches(cfg.credential)) { "Invalid VMess user id" }
                    put("type", "vmess")
                    put("server", cfg.server)
                    put("server_port", cfg.port)
                    put("uuid", cfg.credential)
                    put("security", cfg.cipher ?: "auto")
                    put("alter_id", cfg.alterId)
                    cfg.tls.apply(this)
                    cfg.transport.apply(this)
                    cfg.multiplex?.let { m ->
                        putJsonObject("multiplex") {
                            put("enabled", true)
                            put("protocol", m.protocol)
                            m.maxConnections?.let { put("max_connections", it) }
                            m.padding?.let { put("padding", it) }
                        }
                    }
                }
                "hysteria2" -> {
                    require(cfg.credential.isNotEmpty()) { "Hysteria2 password is empty" }
                    put("type", "hysteria2")
                    put("server", cfg.server)
                    put("server_port", cfg.port)
                    put("password", cfg.credential)
                    cfg.tls.apply(this)
                    cfg.obfs?.let { put("obfs", buildJsonObject { put("type", it); cfg.obfsPassword?.let { p -> put("password", p) } }) }
                    if (cfg.upMbps != null || cfg.downMbps != null) {
                        putJsonObject("bandwidth") {
                            cfg.upMbps?.let { put("up_mbps", it) }
                            cfg.downMbps?.let { put("down_mbps", it) }
                        }
                    }
                    if (cfg.hopPorts.isNotEmpty()) {
                        putJsonObject("server_port_ranges") {
                            put("from", cfg.hopPorts.min())
                            put("to", cfg.hopPorts.max())
                        }
                    }
                }
                "anytls" -> {
                    require(cfg.credential.isNotEmpty()) { "AnyTLS password is empty" }
                    put("type", "anytls")
                    put("server", cfg.server)
                    put("server_port", cfg.port)
                    put("password", cfg.credential)
                    cfg.tls.apply(this)
                    cfg.multiplex?.let { m ->
                        putJsonObject("multiplex") {
                            put("enabled", true)
                            put("protocol", m.protocol)
                            m.maxConnections?.let { put("max_connections", it) }
                            m.padding?.let { put("padding", it) }
                        }
                    }
                }
                else -> throw IllegalArgumentException("Unsupported config protocol")
            }
        }
    }
}
