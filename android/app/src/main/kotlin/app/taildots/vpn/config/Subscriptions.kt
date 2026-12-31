package app.taildots.vpn.config

import app.taildots.vpn.provider.HttpClient
import app.taildots.vpn.provider.HttpReply
import app.taildots.vpn.provider.HttpRequest
import java.net.URI
import java.util.Base64
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject


const val MAX_REDIRECTS = 5

@Serializable
data class SubscriptionEntry(
    val fingerprint: String,
    val protocol: String,
    val label: String,
    val config: ImportedConfig,
)

@Serializable
data class SubscriptionSource(
    val id: String,
    val name: String,
    val url: String,
    val updatedAt: Long = 0L,
    val lastError: String? = null,
    val etag: String? = null,
    val lastModified: String? = null,
    val entries: List<SubscriptionEntry> = emptyList(),
    val pending: List<SubscriptionEntry> = emptyList(),
    val pendingInsecure: Boolean = false,
    val rejected: Int = 0,
)

data class ParsedSubscription(
    val entries: List<SubscriptionEntry>,
    val rejected: Int,
)

object Subscriptions {
    private const val MAX_BODY = 2 * 1024 * 1024
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

    fun validateUrl(raw: String): String {
        val url = raw.trim()
        require(url.isNotEmpty()) { "Enter the subscription URL." }
        require(url.length <= 2048) { "That URL is too long." }
        val uri = runCatching { URI(url) }.getOrElse { throw IllegalArgumentException("Enter a valid HTTPS URL.") }
        require(uri.scheme.equals("https", true)) { "Subscriptions must use HTTPS." }
        require(!uri.host.isNullOrBlank()) { "Enter a valid HTTPS URL." }
        require(uri.userInfo == null) { "Subscription URLs can't include a login." }
        return url
    }

    fun fetch(
        url: String,
        validators: Pair<String?, String?> = null to null,
        http: HttpClient,
        now: Long = System.currentTimeMillis(),
        id: String = "sub-${java.util.UUID.randomUUID()}",
        name: String = "",
    ): SubscriptionSource {
        val safe = validateUrl(url)
        val headers = buildMap {
            validators.first?.let { put("If-None-Match", it) }
            validators.second?.let { put("If-Modified-Since", it) }
        }
        var current = safe
        var hops = 0
        var reply: HttpReply
        while (true) {
            reply = runCatching { http.request(HttpRequest("GET", current, headers)) }
                .getOrElse { throw IllegalArgumentException("Couldn't reach the subscription. Check the connection.") }
            if (reply.code in 300..399) {
                val location = reply.headers.entries.firstOrNull { it.key.equals("Location", true) }?.value
                    ?: throw IllegalArgumentException("The subscription redirected without a location.")
                require(hops < MAX_REDIRECTS) { "The subscription redirected too many times." }
                val next = runCatching { URI(current).resolve(location) }.getOrElse {
                    throw IllegalArgumentException("The subscription redirected to an invalid address.")
                }
                require(next.scheme.equals("https", true) && !next.host.isNullOrBlank()) {
                    "The subscription redirected away from HTTPS."
                }
                current = next.toString()
                hops++
                continue
            }
            break
        }
        if (reply.code == 304 && validators.first != null) {
            return SubscriptionSource(id, name, safe, updatedAt = now, etag = validators.first, lastModified = validators.second)
        }
        require(reply.code in 200..299) { "The subscription returned an error (${reply.code})." }
        val declared = reply.headers.entries.firstOrNull { it.key.equals("Content-Length", true) }?.value?.trim()?.toLongOrNull()
        require(declared == null || declared <= MAX_BODY) { "The subscription is too large." }
        require(reply.body.toByteArray(Charsets.UTF_8).size <= MAX_BODY) { "The subscription is too large." }
        val parsed = parse(reply.body)
        return SubscriptionSource(
            id = id,
            name = name.ifBlank { "Subscription" },
            url = safe,
            updatedAt = now,
            etag = reply.headers.entries.firstOrNull { it.key.equals("ETag", true) }?.value,
            lastModified = reply.headers.entries.firstOrNull { it.key.equals("Last-Modified", true) }?.value,
            entries = parsed.entries,
            rejected = parsed.rejected,
        )
    }

    fun parse(body: String): ParsedSubscription {
        val text = body.removePrefix("\uFEFF").trim()
        require(text.isNotEmpty()) { "The subscription is empty." }
        if (text.startsWith("[") || text.startsWith("{")) return parseSingBox(text)
        val plainLines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (plainLines.size == 1 && plainLines.first().substringBefore("://", "").lowercase() !in setOf("vless", "trojan", "vmess", "hysteria2", "hy2", "anytls")) {
            val decoded = decodeBase64(plainLines.first())
            if (decoded != null) return parseLines(decoded)
        }
        val looksLinks = plainLines.any { it.contains("://") }
        if (!looksLinks) {
            val decoded = decodeBase64(text.filterNot(Char::isWhitespace))
            if (decoded != null) return parseLines(decoded)
        }
        return parseLines(text)
    }

    private fun decodeBase64(raw: String): String? = runCatching {
        val cleaned = raw.trim().filterNot(Char::isWhitespace).replace('+', '-').replace('/', '_').trimEnd('=')
        String(Base64.getUrlDecoder().decode(cleaned), Charsets.UTF_8)
    }.getOrNull()

    private fun parseLines(text: String): ParsedSubscription {
        val out = mutableListOf<SubscriptionEntry>()
        var rejected = 0
        val seen = HashSet<String>()
        for (line in text.lines()) {
            val value = line.trim()
            if (value.isEmpty()) continue
            try {
                val cfg = ConfigImport.parseLink(value)
                val entry = entry(cfg)
                if (seen.add(entry.fingerprint)) out += entry
            } catch (e: Exception) {
                rejected++
            }
        }
        require(out.isNotEmpty()) { "No supported server links were found in the subscription." }
        return ParsedSubscription(out, rejected)
    }

    private fun parseSingBox(text: String): ParsedSubscription {
        val root = try { Json.parseToJsonElement(text) } catch (e: Exception) {
            throw IllegalArgumentException("The subscription isn't valid JSON.")
        }
        val objects: List<JsonObject> = when (root) {
            is JsonArray -> root.mapNotNull { it as? JsonObject }
            is JsonObject -> root["outbounds"]?.let { (it as? JsonArray)?.mapNotNull { o -> o as? JsonObject } } ?: listOf(root)
            else -> emptyList()
        }
        val out = mutableListOf<SubscriptionEntry>()
        var rejected = 0
        for (obj in objects) {
            val type = obj["type"]?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }?.lowercase()
            if (type !in setOf("vless", "trojan", "vmess", "hysteria2", "anytls")) {
                rejected++
                continue
            }
            try {
                val cfg = fromSingBox(obj, type!!)
                out += entry(cfg)
            } catch (e: Exception) {
                rejected++
            }
        }
        require(out.isNotEmpty()) { "No supported servers were found in the subscription." }
        return ParsedSubscription(out, rejected)
    }

    private fun entry(cfg: ImportedConfig): SubscriptionEntry {
        ConfigImport.outbound("check", cfg)
        val label = ConfigImport.sanitizeName(cfg.remark, cfg.protocol, cfg.server)
        return SubscriptionEntry(cfg.fingerprint, cfg.protocol, label, cfg)
    }

    internal fun identity(cfg: ImportedConfig): String =
        "${cfg.protocol}|${cfg.server}|${cfg.port}|${cfg.credential}"

    private fun fromSingBox(obj: JsonObject, type: String): ImportedConfig {
        fun s(key: String): String? = (obj[key] as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.content
        fun i(key: String): Int? = (obj[key] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toIntOrNull()
        val server = s("server").orEmpty()
        require(server.isNotBlank()) { "Config has no server address" }
        val port = i("server_port") ?: throw IllegalArgumentException("Config has no server port")
        require(port in 1..65535) { "Invalid port" }
        val credential = when (type) {
            "vless", "vmess" -> s("uuid").orEmpty()
            else -> s("password").orEmpty()
        }
        require(credential.isNotEmpty()) { "Config has no credential" }
        val tlsObj = obj["tls"] as? JsonObject
        val tls = TlsConfig(
            enabled = tlsObj?.get("enabled")?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content == "true" } ?: false,
            sni = (tlsObj?.get("server_name") as? kotlinx.serialization.json.JsonPrimitive)?.content,
            alpn = (tlsObj?.get("alpn") as? JsonArray)?.mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }.orEmpty(),
            insecure = (tlsObj?.get("insecure") as? kotlinx.serialization.json.JsonPrimitive)?.content == "true",
            fingerprint = ((tlsObj?.get("utls") as? JsonObject)?.get("fingerprint") as? kotlinx.serialization.json.JsonPrimitive)?.content,
            certificate = (tlsObj?.get("certificate") as? JsonArray)?.firstOrNull()?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content },
            realityPublicKey = ((tlsObj?.get("reality") as? JsonObject)?.get("public_key") as? kotlinx.serialization.json.JsonPrimitive)?.content,
            realityShortId = ((tlsObj?.get("reality") as? JsonObject)?.get("short_id") as? kotlinx.serialization.json.JsonPrimitive)?.content,
        )
        val tr = obj["transport"] as? JsonObject
        val trType = (tr?.get("type") as? kotlinx.serialization.json.JsonPrimitive)?.content ?: "tcp"
        val headers = ((tr?.get("headers") as? JsonObject)?.entries ?: emptyList()).mapNotNull { (k, v) ->
            (v as? kotlinx.serialization.json.JsonPrimitive)?.content?.let { k to it }
        }.toMap()
        val transport = TransportConfig(
            type = when (trType) { "http" -> "http"; "ws" -> "ws"; "grpc" -> "grpc"; "httpupgrade" -> "httpupgrade"; "quic" -> "quic"; else -> "tcp" },
            path = (tr?.get("path") as? kotlinx.serialization.json.JsonPrimitive)?.content,
            host = (tr?.get("host") as? kotlinx.serialization.json.JsonPrimitive)?.content ?: headers["Host"],
            serviceName = (tr?.get("service_name") as? kotlinx.serialization.json.JsonPrimitive)?.content,
            headers = headers,
            earlyData = (tr?.get("max_early_data") as? kotlinx.serialization.json.JsonPrimitive)?.content?.toIntOrNull(),
        )
        val cfg = ImportedConfig(
            protocol = type,
            server = server,
            port = port,
            credential = credential,
            flow = s("flow"),
            cipher = s("security"),
            tls = tls,
            transport = transport,
            remark = s("tag").orEmpty(),
        )
        return cfg.copy(fingerprint = ConfigImport.fingerprint(cfg))
    }

    internal fun matched(current: SubscriptionSource, fetched: SubscriptionSource): Map<String, SubscriptionEntry> {
        val byFingerprint = current.entries.associateBy { it.fingerprint }
        val byIdentity = current.entries.groupBy { identity(it.config) }
        val ordered = fetched.entries.sortedBy { it.fingerprint }
        val map = LinkedHashMap<String, SubscriptionEntry>()
        for (new in ordered) {
            val old = byFingerprint[new.fingerprint]
                ?: byIdentity[identity(new.config)]?.firstOrNull { it.fingerprint !in map }
            if (old != null) map[old.fingerprint] = new
        }
        return map
    }

    fun withFetched(current: SubscriptionSource, fetched: SubscriptionSource, now: Long = System.currentTimeMillis()): SubscriptionSource {
        val rejected = fetched.rejected
        val oldByFingerprint = current.entries.associateBy { it.fingerprint }
        val matches = matched(current, fetched)
        val oldForNew = matches.entries.associate { (old, new) -> new.fingerprint to oldByFingerprint[old] }
        val updated = fetched.entries.map { entry ->
            oldForNew[entry.fingerprint]?.let { entry.copy(label = it.label) } ?: entry
        }
        val pendingInsecure = updated.filter { new ->
            val old = oldForNew[new.fingerprint]
            new.config.insecure && old?.config?.insecure != true
        }
        val pending = if (pendingInsecure.isEmpty()) emptyList() else pendingInsecure
        return current.copy(
            updatedAt = if (fetched.updatedAt > 0) fetched.updatedAt else now,
            lastError = null,
            etag = fetched.etag,
            lastModified = fetched.lastModified,
            entries = if (pending.isEmpty()) updated else current.entries,
            pending = pending,
            pendingInsecure = pending.isNotEmpty(),
            rejected = rejected,
        )
    }
}
