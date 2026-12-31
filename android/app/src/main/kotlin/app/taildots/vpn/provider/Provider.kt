package app.taildots.vpn.provider

import app.taildots.vpn.OvpnProfile
import app.taildots.vpn.VpnCompileException
import app.taildots.vpn.WgConf
import app.taildots.vpn.WgPeer
import app.taildots.vpn.validWgKey
import java.io.IOException
import java.math.BigInteger
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.net.UnknownHostException
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.spec.NamedParameterSpec
import java.util.Base64
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.HttpsURLConnection
import kotlinx.serialization.Serializable

// Derived from Unbraid provider stack, GPL-3.0-or-later.

open class ProviderAuthException(message: String, val url: String? = null) : IOException(message)

open class ProviderFail(message: String) : VpnCompileException(message)

class ProviderChallenge(
    message: String,
    val field: ProviderField,
    val image: ByteArray? = null,
    val keep: Map<String, String> = emptyMap(),
) : IOException(message)

class ProviderSlotsFull(
    message: String,
    url: String?,
    val confirm: String,
    val retry: Map<String, String>,
) : ProviderAuthException(message, url)

class ProviderNoLongerOffered(server: ProviderServer) : ProviderFail("${server.name} is no longer offered. Pick another server")

class ProviderUnsupported(message: String) : ProviderFail(message)

class ProviderStatus(val code: Int, message: String) : IOException(message)

@Serializable
data class ProviderField(
    val key: String,
    val label: String,
    val secret: Boolean = true,
    val hint: String = "",
    val file: Boolean = false,
    val qr: Boolean = false,
)

@Serializable
data class ProviderOpt(
    val key: String,
    val label: String,
    val sub: String,
    val choices: List<ProviderChoice> = emptyList(),
    val advanced: Boolean = false,
    @kotlinx.serialization.Transient val custom: List<IntRange> = emptyList(),
) {
    fun allows(typed: String): Boolean = typed.toIntOrNull()?.let { n -> custom.any { n in it } } == true
}

@Serializable
data class ProviderChoice(val value: String, val label: String)

@Serializable
data class ProviderProtocol(val key: String?, val label: String, val note: String)

@Serializable
data class ProviderServer(
    val name: String,
    val host: String,
    val ip: String,
    val publicKey: String,
    val load: Int = -1,
    val city: String = "",
    val country: String = "",
) {
    override fun toString(): String = "ProviderServer(name=$name)"
}

@Serializable
data class ProviderLocation(
    val provider: String,
    val countryId: Int? = null,
    val countryCode: String? = null,
    val country: String? = null,
    val cityId: Int? = null,
    val city: String? = null,
    val region: String? = null,
    val group: String? = null,
    val protocol: String? = null,
    val pinned: ProviderServer? = null,
) {
    val label: String
        get() = pinned?.name ?: city?.let { "$country · $it" } ?: country ?: "Fastest"
    val code: String get() = countryCode ?: ".."
}

@Serializable
data class ProviderCity(
    val id: Int,
    val name: String,
    val key: String? = null,
    val servers: List<ProviderServer> = emptyList(),
)

@Serializable
data class ProviderCountry(
    val id: Int,
    val name: String,
    val code: String,
    val serverCount: Int = 0,
    val cities: List<ProviderCity> = emptyList(),
)

@Serializable
data class ProviderCatalog(
    val countries: List<ProviderCountry> = emptyList(),
    val updatedAt: Long = 0L,
) {
    val servers: List<ProviderServer> get() = countries.flatMap { country -> country.cities.flatMap { it.servers } }
}

data class ProviderDevice(val line: String, val url: String? = null, val used: Int? = null)

data class ProviderLimit(val unit: String, val perTunnel: Boolean, val value: Int? = null)

data class ProviderRefresh(val account: String, val countries: List<ProviderCountry>)

@Serializable
data class Vmess(val server: String, val port: Int, val uuid: String) {
    override fun toString(): String = "Vmess(port=$port)"
}

@Serializable
data class Disguise(val vmess: Vmess, val wgPort: Int)

@Serializable
data class SsHop(val server: String, val port: Int, val method: String, val password: String) {
    fun valid(): Boolean = Addr.server(server) && port in 1..65535 && method in SS_HOP_METHODS && password.isNotEmpty()

    override fun toString(): String = "SsHop(port=$port)"
}

val SS_HOP_METHODS = setOf("aes-128-gcm", "aes-256-gcm", "chacha20-ietf-poly1305")

sealed interface ProviderLink {
    val server: ProviderServer
}

data class WgProviderLink(
    override val server: ProviderServer,
    val peer: WgPeer,
    val ports: List<Int> = emptyList(),
    val entries: List<String> = emptyList(),
    val portEntry: Map<Int, Int> = emptyMap(),
    val disguise: Disguise? = null,
    val ss: SsHop? = null,
    val hopPort: Int? = null,
    val hopEntry: String? = null,
    val offersShadowsocks: Boolean = false,
    val offersV2ray: Boolean = false,
) : ProviderLink {
    fun offers(mode: String): Boolean = when (mode) {
        "v2ray" -> disguise != null || offersV2ray
        "shadowsocks" -> ss?.valid() == true || offersShadowsocks
        else -> false
    }
}

data class OvpnProviderLink(
    override val server: ProviderServer,
    val profile: OvpnProfile,
) : ProviderLink

const val PROTECT = "protect"
const val PORT_OPT = "port"
const val MTU_OPT = "mtu"
const val JUNK_OPT = "junk"
const val ENTRY_OPT = "entry"
const val DISGUISE_OPT = "disguise"
const val ROTATE_OPT = "rotate"
const val LIMIT_OPT = "limit"
const val THIRD_PARTY_OPT = "thirdParty"
const val AUTO = "auto"
const val AUTO_PROTOCOL = "auto"
const val MTU_MIN = 1280
const val MTU_MAX = 1420
const val JUNK_COUNT = 5
const val VIA_MTU = 1200

val COMMON_DEFAULTS = mapOf(MTU_OPT to AUTO, JUNK_OPT to "off")
val JUNK_OPT_UI = ProviderOpt(
    JUNK_OPT,
    "Junk packets",
    "Sends a few random packets before each connection starts, which gets past some VPN blocking. The servers ignore them.",
    advanced = true,
)
val MTU_OPT_UI = ProviderOpt(
    MTU_OPT,
    "MTU",
    "Default works on every network. Larger can be faster on Wi-Fi but can stall uploads on mobile data.",
    listOf(ProviderChoice(AUTO, "Default ($MTU_MIN)")) + listOf(1320, 1360, 1380, 1400, MTU_MAX).map { ProviderChoice("$it", "$it") },
    advanced = true,
)
val ROTATE_CHOICES = listOf(
    ProviderChoice("1", "Every day"),
    ProviderChoice("3", "Every 3 days"),
    ProviderChoice("7", "Every week"),
    ProviderChoice("14", "Every 2 weeks"),
    ProviderChoice("30", "Every month"),
    ProviderChoice("off", "Never"),
)

fun mtuValue(value: String?): Int = value?.toIntOrNull()?.takeIf { it in MTU_MIN..MTU_MAX } ?: MTU_MIN

/** In-memory AirVPN Automatic fallback: routes whose WireGuard failed on the current network. */
object AutoProtocol {
    private val tcp = ConcurrentHashMap.newKeySet<String>()

    fun onTcp(routeId: String): Boolean = routeId in tcp
    fun toTcp(routeId: String) { tcp.add(routeId) }
    fun reset() { tcp.clear() }

    fun effective(routeId: String, protocol: String?, hasVia: Boolean = false): String? =
        if (protocol == AUTO_PROTOCOL) {
            if (!hasVia && onTcp(routeId)) "openvpn_tcp" else null
        } else {
            protocol
        }
}

interface Provider {
    val id: String
    val name: String
    val fields: List<ProviderField>
    val help: String
    val hasLoad: Boolean get() = false
    val oneKey: Boolean get() = false
    val protocol: String get() = "WireGuard"
    val protocols: List<ProviderProtocol> get() = emptyList()
    val nativeHop: Boolean get() = false
    val viaUnsafe: Boolean get() = false
    val protection: ProviderOpt? get() = null
    val defaults: Map<String, String> get() = emptyMap()
    val keySetup: Long get() = 0L
    val listSource: String? get() = null
    val blockingNote: String
        get() = "This provider has no blocking switch. Use taildots Protection DNS filters instead."
    val blockingUrl: String? get() = null

    fun signIn(input: Map<String, String>, http: HttpClient, now: Long = System.currentTimeMillis()): String
    fun countries(account: String, http: HttpClient): List<ProviderCountry>
    fun refresh(account: String, http: HttpClient): ProviderRefresh? = null
    fun connect(loc: ProviderLocation, account: String, http: HttpClient, options: (String) -> String? = { null }): ProviderLink
    fun servers(loc: ProviderLocation, account: String, http: HttpClient, limit: Int = 20): List<ProviderServer> = emptyList()
    fun signOut(account: String, http: HttpClient): Boolean = true
    fun otherDevice(old: String, current: String): Boolean = false
    fun revoked(account: String, http: HttpClient): Boolean = false
    fun trusts(link: ProviderLink, account: String): Boolean = true
    fun suits(server: ProviderServer): Boolean = true
    fun options(account: String, http: HttpClient): List<ProviderOpt> = emptyList()
    fun blockingDns(options: (String) -> String?): String? = null
    fun device(account: String, http: HttpClient): ProviderDevice? = null
    fun deviceName(account: String): String? = null
    fun inUse(account: String, http: HttpClient): Int? = null
    fun plan(account: String, http: HttpClient, now: Long = System.currentTimeMillis()): String? = null
    fun limit(account: String): ProviderLimit = ProviderLimit("connection", perTunnel = true)
    fun rotate(
        account: String,
        days: Int?,
        now: Long,
        finishOnly: Boolean,
        save: (String) -> Boolean,
        http: HttpClient,
    ): Boolean = false
    fun quantumSafe(account: String): Boolean? = null
    fun facts(account: String): String? = null
}

object Providers {
    val signedInAt = ConcurrentHashMap<String, Long>()

    // Saved provider option for a setting read outside connect, replaced in tests.
    @Volatile
    var opt: (provider: String, key: String) -> String? = { _, _ -> null }

    private val scoped = ThreadLocal<((String, String) -> String?)?>()

    fun <T> withOptions(options: (String, String) -> String?, block: () -> T): T {
        val previous = scoped.get()
        scoped.set(options)
        return try {
            block()
        } finally {
            if (previous == null) scoped.remove() else scoped.set(previous)
        }
    }

    fun option(provider: String, key: String): String? =
        scoped.get()?.invoke(provider, key)
            ?: opt(provider, key)
            ?: get(provider)?.defaults?.get(key)
            ?: COMMON_DEFAULTS[key]

    fun settingUp(now: Long, keySetup: (String) -> Long): Set<String> =
        signedInAt.filter { (id, at) -> now - at < keySetup(id) }.keys

    val all: List<Provider> by lazy {
        listOf(Nord, Mullvad, Pia, Ivpn, AirVpn, ExpressVpn, Surfshark, Windscribe, Proton)
    }

    fun get(id: String?): Provider? = all.firstOrNull { it.id == id }

    fun short(id: String): String = when (id) {
        "nord" -> "Nord"
        "pia" -> "PIA"
        "proton" -> "Proton"
        "expressvpn" -> "Express"
        "airvpn" -> "AirVPN"
        else -> get(id)?.name ?: id
    }

    fun describe(id: String): String = when (id) {
        "nord" -> "NordLynx, OpenVPN, Double VPN and Onion over VPN"
        "mullvad" -> "WireGuard, Shadowsocks disguise and multi-hop relays"
        "pia" -> "WireGuard and OpenVPN servers"
        "ivpn" -> "WireGuard, V2Ray, quantum-safe keys and multi-hop"
        "airvpn" -> "WireGuard, OpenVPN and Automatic fallback"
        "expressvpn" -> "OpenVPN locations"
        "surfshark" -> "One-time WireGuard key"
        "windscribe" -> "Single WireGuard config"
        "proton" -> "WireGuard config, account sign-in and optional third-party list"
        else -> ""
    }
}

object Plans {
    fun line(paidUntil: Long?, now: Long = System.currentTimeMillis() / 1000): String {
        if (paidUntil == null) return "No active plan"
        val date = java.time.Instant.ofEpochSecond(paidUntil)
            .atZone(java.time.ZoneId.systemDefault())
            .format(java.time.format.DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.MEDIUM))
        return if (paidUntil < now) "Ended on $date" else "Paid until $date"
    }
}

object Limits {
    fun units(n: Int, unit: String): String = "$n $unit${if (n == 1) "" else "s"}"

    fun line(name: String, limit: Int?, unit: String, n: Int, all: Int? = null): String {
        val used = all?.coerceAtLeast(n)
        return when {
            limit != null && used != null ->
                "$name allows ${units(limit, unit)}. ${if (used == 1) "1 is" else "$used are"} in use, " +
                    "${if (used == n) "" else "$n of them "}by taildots."
            limit != null ->
                "$name allows ${units(limit, unit)}. taildots is using $n. Your other devices aren't counted."
            else ->
                "taildots is using ${units(n, unit).replaceFirst(" ", " $name ")}. Check how many your plan allows."
        }
    }

    fun full(name: String, limit: Int?, unit: String): String =
        "All ${if (limit != null) "$limit " else ""}$name ${unit}s are in use. Sign out another device, then try again."

    data class Over(val provider: String, val limit: Int, val n: Int, val unit: String, val others: Int = 0)

    fun effective(limit: ProviderLimit, own: String?): Int? =
        own?.toIntOrNull()?.takeIf { it in 1..999 } ?: limit.value
}

data class HttpRequest(
    val method: String,
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val body: String? = null,
    val contentType: String? = null,
)

data class HttpReply(
    val code: Int,
    val body: String = "",
    val headers: Map<String, String> = emptyMap(),
)

class HttpClient(
    private val transport: Transport = UrlConnectionTransport,
    private val pause: (Long) -> Unit = { Thread.sleep(it) },
) {
    fun interface Transport {
        fun request(request: HttpRequest): HttpReply
    }

    class Refused(message: String = "Sign-in was refused") : ProviderAuthException(message)

    fun <T> signingIn(message: String, url: String? = null, block: () -> T): T = try {
        block()
    } catch (e: Refused) {
        throw ProviderAuthException(message, url)
    } catch (e: ProviderStatus) {
        if (e.code == 400 || e.code == 401 || e.code == 403) throw ProviderAuthException(message, url) else throw e
    }

    fun get(url: String, headers: Map<String, String> = emptyMap(), signed: Boolean = headers.isNotEmpty()): String =
        call("GET", url, headers, null, null, signed)

    fun delete(url: String, headers: Map<String, String> = emptyMap()): String =
        call("DELETE", url, headers, null, null, true)

    fun postForm(url: String, form: Map<String, String>, headers: Map<String, String> = emptyMap()): String =
        call(
            "POST",
            url,
            headers,
            form.entries.joinToString("&") { (k, v) -> enc(k) + "=" + enc(v) },
            "application/x-www-form-urlencoded",
            true,
        )

    fun request(request: HttpRequest): HttpReply = try {
        transport.request(request)
    } catch (e: UnknownHostException) {
        pause(1500)
        transport.request(request)
    }

    fun postJsonRaw(url: String, body: String, headers: Map<String, String> = emptyMap()): Pair<Int, String> {
        val reply = request(
            HttpRequest(
                "POST",
                url,
                headers + ("Accept" to "application/json") + ("Content-Type" to "application/json"),
                body,
                "application/json",
            ),
        )
        return reply.code to reply.body
    }

    fun <T> parsed(what: String, block: () -> T): T = try {
        block()
    } catch (e: kotlinx.serialization.SerializationException) {
        throw ProviderFail("Unexpected reply from $what. Try again later")
    }

    fun explain(error: Throwable, provider: String): String = when (error) {
        is IllegalArgumentException, is ProviderAuthException, is ProviderFail ->
            clean(error.message).ifBlank { "$provider didn't accept these details" }
        is ProviderStatus ->
            if (error.code == 429) "$provider has had too many attempts. Wait a few minutes and try again"
            else "$provider couldn't sign you in right now (error ${error.code}). Try again later"
        is IOException -> "Couldn't reach $provider. Check the connection."
        else -> "Something went wrong signing in to $provider. Try again"
    }

    fun explainList(error: Throwable, provider: String): String = when {
        error is ProviderStatus && error.code != 429 ->
            "Couldn't load $provider's servers (error ${error.code}). Try again later"
        error is ProviderStatus || error is IOException || error is IllegalArgumentException ||
            error is ProviderAuthException || error is ProviderFail -> explain(error, provider)
        else -> "Couldn't load $provider's servers. Try again"
    }

    private fun call(
        method: String,
        url: String,
        headers: Map<String, String>,
        body: String?,
        type: String?,
        signed: Boolean,
    ): String {
        val reply = request(
            HttpRequest(method, url, headers + ("Accept" to "application/json"), body, type),
        )
        if (reply.code == 401 && signed) throw Refused()
        if (reply.code !in 200..299) throw ProviderStatus(reply.code, "HTTP ${reply.code}")
        return reply.body
    }

    fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

    private fun clean(message: String?): String =
        message.orEmpty().filterNot { it.isISOControl() }.take(240)
}

object UrlConnectionTransport : HttpClient.Transport {
    private const val MAX_BODY = 8 shl 20

    override fun request(request: HttpRequest): HttpReply {
        val connection = URL(request.url).openConnection() as HttpURLConnection
        require(connection is HttpsURLConnection) { "HTTPS only" }
        connection.instanceFollowRedirects = false
        connection.requestMethod = request.method
        connection.connectTimeout = 10_000
        connection.readTimeout = 15_000
        connection.setRequestProperty("Accept", "application/json")
        request.headers.forEach { (k, v) -> connection.setRequestProperty(k, v) }
        try {
            if (request.contentType != null) connection.setRequestProperty("Content-Type", request.contentType)
            if (request.body != null) {
                connection.doOutput = true
                connection.outputStream.use { it.write(request.body.toByteArray()) }
            }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val body = stream?.use { input ->
                val bytes = input.readNBytes(MAX_BODY + 1)
                if (bytes.size > MAX_BODY) throw IOException("Response too large")
                String(bytes)
            }.orEmpty()
            return HttpReply(code, body)
        } finally {
            connection.disconnect()
        }
    }
}

fun cleanErrorText(raw: String?, max: Int = 240): String =
    raw.orEmpty().filterNot { it.isISOControl() }.trim().take(max)

object Addr {
    private val LOCAL = listOf(
        "0.0.0.0/8", "10.0.0.0/8", "100.64.0.0/10", "127.0.0.0/8", "169.254.0.0/16", "172.16.0.0/12",
        "192.0.0.0/24", "192.168.0.0/16", "224.0.0.0/3",
    ).map { app.taildots.vpn.Compiler.ipv4(it)!! }

    fun server(ip: String): Boolean {
        if ('/' in ip || ip != ip.trim()) return false
        val parsed = app.taildots.vpn.Compiler.ipv4(ip) ?: return false
        return LOCAL.none { (base, mask) -> (parsed.first xor base) shr (32 - mask) == 0L }
    }

    fun assigned(ip: String): String? =
        ip.takeIf { it == it.trim() && app.taildots.vpn.Compiler.ipv4(it) != null }?.substringBefore('/')

    class Refused(message: String) : ProviderFail(message)

    fun refused(name: String): Refused = Refused("$name has a saved address that can't be used. Pick the server again")

    fun usable(server: ProviderServer): ProviderServer = if (server(server.ip)) server else throw refused(server.name)

    fun usable(link: ProviderLink): ProviderLink {
        if (!server(link.server.ip)) throw refused(link.server.name)
        when (link) {
            is WgProviderLink -> {
                val host = link.peer.endpoint.substringBeforeLast(':').removePrefix("[").removeSuffix("]")
                if (!server(host) && link.ss == null) throw refused(link.server.name)
                if (!link.entries.all(::server)) throw refused(link.server.name)
            }
            is OvpnProviderLink -> {
                val hosts = app.taildots.vpn.Manual.ovpnHosts(link.profile)
                if (hosts.isEmpty() || !hosts.all(::server)) throw refused(link.server.name)
            }
        }
        return link
    }

    fun unexpected(provider: String): ProviderFail = ProviderFail("Unexpected reply from $provider. Try again later")
}

object WgKeys {
    class Keys(val private: String, val public: String)

    private fun generator(): KeyPairGenerator = try {
        KeyPairGenerator.getInstance("X25519")
    } catch (e: java.security.NoSuchAlgorithmException) {
        KeyPairGenerator.getInstance("XDH").apply { runCatching { initialize(NamedParameterSpec.X25519) } }
    }

    fun generate(): Keys {
        val pair = generator().generateKeyPair()
        val priv = raw(pair.private.encoded)
        priv[0] = (priv[0].toInt() and 248).toByte()
        priv[31] = ((priv[31].toInt() and 127) or 64).toByte()
        return Keys(b64(priv), b64(raw(pair.public.encoded)))
    }

    fun publicOf(private: String): String? {
        val key = runCatching { Base64.getDecoder().decode(private.trim()) }.getOrNull()?.takeIf { it.size == 32 } ?: return null
        key[0] = (key[0].toInt() and 248).toByte()
        key[31] = ((key[31].toInt() and 127) or 64).toByte()
        val p = BigInteger.ONE.shiftLeft(255) - BigInteger.valueOf(19)
        val a24 = BigInteger.valueOf(121665)
        var x2 = BigInteger.ONE
        var z2 = BigInteger.ZERO
        var x3 = BigInteger.valueOf(9)
        var z3 = BigInteger.ONE
        var swap = 0
        for (t in 254 downTo 0) {
            val bit = (key[t / 8].toInt() shr (t % 8)) and 1
            if ((swap xor bit) == 1) {
                val tx = x2
                x2 = x3
                x3 = tx
                val tz = z2
                z2 = z3
                z3 = tz
            }
            swap = bit
            val a = (x2 + z2).mod(p)
            val aa = (a * a).mod(p)
            val b = (x2 - z2).mod(p)
            val bb = (b * b).mod(p)
            val e = (aa - bb).mod(p)
            val c = (x3 + z3).mod(p)
            val d = (x3 - z3).mod(p)
            val da = (d * a).mod(p)
            val cb = (c * b).mod(p)
            x3 = (da + cb).pow(2).mod(p)
            z3 = (BigInteger.valueOf(9) * (da - cb).pow(2)).mod(p)
            x2 = (aa * bb).mod(p)
            z2 = (e * (aa + a24 * e)).mod(p)
        }
        if (swap == 1) {
            x2 = x3
            z2 = z3
        }
        val u = (x2 * z2.modPow(p - BigInteger.valueOf(2), p)).mod(p).toByteArray().reversedArray().copyOf(32)
        return b64(u)
    }

    private fun raw(encoded: ByteArray): ByteArray = encoded.copyOfRange(encoded.size - 32, encoded.size)
    private fun b64(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)
}

fun stableId(key: String): Int = key.lowercase(Locale.US).hashCode() and 0x7fffffff

fun countryName(code: String): String =
    runCatching { Locale.Builder().setRegion(code.uppercase(Locale.US)).build().getDisplayCountry(Locale.ENGLISH) }
        .getOrNull()?.takeIf { it.isNotBlank() } ?: code.uppercase(Locale.US)

fun wgKeyValid(key: String): Boolean = validWgKey(key)

fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
    val mac = javax.crypto.Mac.getInstance("HmacSHA256")
    mac.init(javax.crypto.spec.SecretKeySpec(key, "HmacSHA256"))
    return mac.doFinal(data)
}

fun sha256Hex(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

fun parseWgConfStrict(text: String, name: String): WgPeer = WgConf.parse(text, name)
