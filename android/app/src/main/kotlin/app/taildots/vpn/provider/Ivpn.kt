package app.taildots.vpn.provider

import app.taildots.vpn.WgPeer
import io.nekohasekai.libbox.Libbox
import java.io.IOException
import java.util.Base64
import java.util.UUID
import kotlin.math.roundToInt
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

// Derived from Unbraid Ivpn, GPL-3.0-or-later.

object Ivpn : Provider {
    @Serializable
    data class Account(
        val accountId: String,
        val sessionToken: String,
        val privateKey: String,
        val ipAddress: String,
        val device: String = "",
        val limit: Int = 0,
        val psk: String? = null,
        val keyAt: Long = 0,
        val pending: Pending? = null,
        val keySetupUntil: Long = 0,
    )

    @Serializable
    data class Pending(
        val privateKey: String,
        val publicKey: String,
        val kemPublic: String,
        val kemPrivate: String,
        val unconfirmed: Boolean = false,
        val postponed: Boolean = false,
    )

    @Serializable
    private class WgReply(
        @SerialName("ip_address") val ipAddress: String? = null,
        @SerialName("kem_cipher1") val kemCipher: String? = null,
    )

    interface Kyber {
        fun keyPair(): Pair<String, String>
        fun psk(private: String, cipher: String): String
    }

    internal var kyber: Kyber = object : Kyber {
        override fun keyPair(): Pair<String, String> = runCatching {
            Libbox.kyber1024KeyPair().split('|').let { if (it.size == 2) it[0] to it[1] else error("bad key pair") }
        }.getOrElse { throw ProviderFail("Quantum-safe key generation is unavailable on this device.") }

        override fun psk(private: String, cipher: String): String = runCatching {
            Libbox.kyber1024PSK(private, cipher)
        }.getOrElse { throw ProviderFail("Quantum-safe key agreement is unavailable on this device.") }
    }

    private const val KEM_VERSION = "0.10.0"
    private const val API = "https://api.ivpn.net"
    private const val PORT = 2049
    private const val DNS = "172.16.0.1"
    private const val CLIENT_AREA = "https://www.ivpn.net/account/"
    private const val OISD = "10.0.254.2|10.0.254.3"
    private const val LIST = "list"
    private const val HARDCORE = "hardcore"
    private const val FORCE = "force"
    private const val CODE = "confirmation"
    private const val CAPTCHA = "captcha"
    private const val CAPTCHA_ID = "captcha_id"
    private val FALLBACK = listOf(PORT, 443, 53, 80, 123, 2050, 1194, 500, 4500)
    private val UUID_REGEX = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

    @Serializable
    private class Plan(val name: String = "", @SerialName("device_limit") val deviceLimit: Int = 0)

    @Serializable
    private class Status(
        @SerialName("current_plan") val plan: String = "",
        @SerialName("available_plans") val plans: List<Plan> = emptyList(),
        val limit: Int = 0,
    ) {
        val deviceLimit: Int
            get() = limit.takeIf { it > 0 } ?: plans.filter { it.name.isNotBlank() && plan.contains(it.name, true) }
                .maxByOrNull { it.name.length }?.deviceLimit ?: 0
    }

    @Serializable
    private class SessionReply(
        val status: Int? = null,
        val token: String? = null,
        val wireguard: WgReply? = null,
        @SerialName("device_name") val device: String? = null,
        @SerialName("service_status") val service: Status? = null,
        val data: Status? = null,
        @SerialName("captcha_id") val captchaId: String? = null,
        @SerialName("captcha_image") val captchaImage: String? = null,
    )

    @Serializable
    data class Host(
        val hostname: String,
        val host: String,
        @SerialName("public_key") val publicKey: String,
        @SerialName("local_ip") val localIp: String,
        val v2ray: String = "",
        @SerialName("multihop_port") val multihopPort: Int = 0,
        val load: Double = 0.0,
    )

    @Serializable
    data class Gateway(
        val gateway: String,
        @SerialName("country_code") val countryCode: String,
        val country: String,
        val city: String,
        val hosts: List<Host> = emptyList(),
    )

    @Serializable
    data class Port(val type: String = "", val port: Int? = null)

    @Serializable
    data class Ports(val wireguard: List<Port> = emptyList(), val v2ray: V2ray = V2ray())

    @Serializable
    data class V2ray(val id: String = "", val wireguard: List<Port> = emptyList())

    @Serializable
    data class Config(val ports: Ports = Ports())

    @Serializable
    data class ServerList(val wireguard: List<Gateway> = emptyList(), val config: Config = Config())

    override val id = "ivpn"
    override val name = "IVPN"
    override val hasLoad = true
    override val nativeHop = true
    override val protection = ProviderOpt(PROTECT, "AntiTracker", "Ads and trackers")
    override val defaults = mapOf(
        PROTECT to "off",
        LIST to OISD,
        HARDCORE to "off",
        PORT_OPT to AUTO,
        ROTATE_OPT to "7",
        DISGUISE_OPT to "off",
    )
    override val fields = listOf(ProviderField("account", "Account ID", secret = false, hint = "i-XXXX-XXXX-XXXX"))
    override val help = "Your account ID (i-XXXX-XXXX-XXXX, or ivpn plus 8 characters on older accounts): in the IVPN client area, or on any device already logged in. taildots uses one of your devices."
    override val protocols = listOf(
        ProviderProtocol(null, "WireGuard", "Fastest"),
        ProviderProtocol(DISGUISE_V2RAY, "V2Ray", "Wraps the tunnel as ordinary web traffic"),
    )
    override val keySetup = 90_000L

    const val DISGUISE_V2RAY = "v2ray"

    override fun blockingDns(options: (String) -> String?): String {
        val pair = options(LIST) ?: OISD
        val value = pair.split('|').getOrNull(if (options(HARDCORE) == "on") 1 else 0) ?: pair.substringBefore('|')
        return value.takeIf { app.taildots.vpn.Compiler.ipv4(it)?.second == 32 && '/' !in it } ?: OISD.substringBefore('|')
    }

    override fun limit(account: String) = ProviderLimit(
        "device",
        perTunnel = false,
        value = runCatching { account(account).limit }.getOrDefault(0).takeIf { it > 0 },
    )

    override fun quantumSafe(account: String): Boolean? = runCatching { account(account).psk != null }.getOrDefault(false)

    override fun signIn(input: Map<String, String>, http: HttpClient, now: Long): String {
        val acct = input["account"].orEmpty().filterNot(Char::isWhitespace)
        require(acct.matches(Regex("i-[A-Za-z0-9]{4}-[A-Za-z0-9]{4}-[A-Za-z0-9]{4}|ivpn[A-Za-z0-9]{7,8}"))) {
            "Account ID must look like i-XXXX-XXXX-XXXX or ivpnXXXXXXXX."
        }
        val keys = WgKeys.generate()
        val (kemPublic, kemPrivate) = kyber.keyPair()
        val body = sessionBody(acct, keys.public, kemPublic, input)
        val reply = http.postJsonRaw("$API/v4/session/new", body.toString())
        return session(reply, acct, keys.private, kemPrivate, forced(acct, input), now, http)
    }

    private fun forced(acct: String, input: Map<String, String>): Boolean =
        input[FORCE]?.let { it.isNotEmpty() && it == acct } == true

    internal fun sessionBody(
        acct: String,
        publicKey: String,
        kemPublic: String,
        input: Map<String, String>,
        now: Long = System.currentTimeMillis(),
    ): JsonObject = buildJsonObject {
        put("username", acct)
        put("force", forced(acct, input))
        put("wg_public_key", publicKey)
        put("kem_public_key1", kemPublic)
        put("kem_library_version", KEM_VERSION)
        for (k in listOf(CODE, CAPTCHA, CAPTCHA_ID)) {
            input[k]?.filterNot(Char::isWhitespace)?.takeIf { it.isNotEmpty() }?.let { put(k, it) }
        }
    }

    private val codeField = ProviderField(CODE, "Two-factor code", secret = true, hint = "6 digits")
    private val captchaField = ProviderField(CAPTCHA, "Characters in the picture", secret = false)

    internal fun session(
        reply: Pair<Int, String>,
        account: String,
        privateKey: String,
        kemPrivate: String,
        force: Boolean = false,
        now: Long = System.currentTimeMillis(),
        http: HttpClient,
    ): String {
        val (code, body) = reply
        val o = http.parsed("IVPN") { json.decodeFromString(SessionReply.serializer(), body) }
        val kept = if (force) mapOf(FORCE to account) else emptyMap()
        when (val status = o.status ?: code) {
            200 -> Unit
            401 -> throw ProviderAuthException("IVPN doesn't recognise that account ID.")
            602 -> {
                val limit = o.data?.deviceLimit?.takeIf { it > 0 } ?: o.service?.deviceLimit?.takeIf { it > 0 }
                if (force) throw ProviderAuthException(Limits.full(name, limit, "device"), CLIENT_AREA)
                throw ProviderSlotsFull(
                    "All ${limit?.let { "$it " }.orEmpty()}IVPN devices are in use.",
                    CLIENT_AREA,
                    "IVPN signs out every other device on this account, including the IVPN app on your computer or other phones. They stay off until someone signs in on them again. Then this phone signs in and takes a free slot.",
                    mapOf(FORCE to account),
                )
            }
            702 -> throw ProviderAuthException("This IVPN account isn't active. Renew it first.")
            70001, 70002 -> {
                val id = o.captchaId?.takeIf { it.matches(Regex("[A-Za-z0-9_-]{1,128}")) }
                    ?: throw ProviderAuthException("IVPN is asking for a captcha. Log in once on ivpn.net or in the IVPN app, then try again.")
                val png = runCatching { Base64.getMimeDecoder().decode(o.captchaImage.orEmpty().substringAfter("base64,")) }.getOrNull()
                throw ProviderChallenge(
                    if (status == 70001) "IVPN wants to check you're a person. Type the characters in the picture."
                    else "That didn't match. Try this picture.",
                    captchaField,
                    png,
                    mapOf(CAPTCHA_ID to id) + kept,
                )
            }
            70011 -> throw ProviderChallenge("Two-factor authentication is on for this account. Enter the code from your authenticator app.", codeField, keep = kept)
            70012 -> throw ProviderChallenge("That code didn't work. Enter the current one.", codeField, keep = kept)
            else -> throw ProviderStatus(status, "IVPN error $status")
        }
        val token = o.token ?: throw ProviderFail("IVPN didn't return a session. Try again later.")
        val wg = o.wireguard
        val address = wg?.ipAddress
        if (address == null || Addr.assigned(address) == null) {
            runCatching {
                http.postJsonRaw("$API/v4/session/delete", buildJsonObject { put("session_token", token) }.toString())
            }
            throw ProviderFail("IVPN didn't assign a WireGuard address. Try again later.")
        }
        val psk = wg.kemCipher?.let { cipher ->
            runCatching { kyber.psk(kemPrivate, cipher) }.getOrNull()?.takeIf(::isKey)
        } ?: run {
            runCatching {
                http.postJsonRaw("$API/v4/session/delete", buildJsonObject { put("session_token", token) }.toString())
            }
            throw ProviderFail("IVPN didn't send a quantum-safe key, so taildots didn't finish signing in. Try again later.")
        }
        return json.encodeToString(
            Account.serializer(),
            Account(
                accountId = account,
                sessionToken = token,
                privateKey = privateKey,
                ipAddress = address.substringBefore('/'),
                device = o.device.orEmpty().take(64),
                limit = o.service?.deviceLimit?.takeIf { it > 0 } ?: o.data?.deviceLimit?.takeIf { it > 0 } ?: 0,
                psk = psk,
                keyAt = now,
                keySetupUntil = now + keySetup,
            ),
        )
    }

    private fun isKey(k: String): Boolean = runCatching { Base64.getDecoder().decode(k).size == 32 }.getOrDefault(false)

    fun account(blob: String): Account =
        try { json.decodeFromString(Account.serializer(), blob) } catch (e: kotlinx.serialization.SerializationException) {
            throw ProviderFail("Unexpected reply from IVPN. Try again later")
        }

    override fun signOut(account: String, http: HttpClient): Boolean = try {
        val body = buildJsonObject { put("session_token", account(account).sessionToken) }.toString()
        http.postJsonRaw("$API/v4/session/delete", body).first in 200..299
    } catch (e: IOException) {
        false
    }

    override fun otherDevice(old: String, current: String): Boolean =
        runCatching { account(old).sessionToken.let { it.isNotBlank() && it != account(current).sessionToken } }.getOrDefault(false)

    override fun revoked(account: String, http: HttpClient): Boolean = try {
        val body = buildJsonObject { put("session_token", account(account).sessionToken) }.toString()
        sessionGone(http.postJsonRaw("$API/v4/session/status", body))
    } catch (e: IOException) {
        false
    }

    internal fun sessionGone(reply: Pair<Int, String>): Boolean =
        (runCatching { json.decodeFromString(SessionReply.serializer(), reply.second).status }.getOrNull() ?: reply.first).let { it == 601 || it == 401 }

    override fun trusts(link: ProviderLink, account: String): Boolean =
        link !is WgProviderLink || runCatching {
            account(account).let {
                it.pending?.unconfirmed != true && link.peer.privateKey == it.privateKey && link.peer.presharedKey == it.psk
            }
        }.getOrDefault(false)

    override fun rotate(
        account: String,
        days: Int?,
        now: Long,
        finishOnly: Boolean,
        save: (String) -> Boolean,
        http: HttpClient,
    ): Boolean {
        var a = account(account)
        val resumed = a.pending != null
        if (!due(a, days, now) || (finishOnly && (!resumed || a.pending?.postponed == true))) return false
        val p = a.pending ?: WgKeys.generate().let { k ->
            kyber.keyPair().let { (pub, priv) -> Pending(k.private, k.public, pub, priv) }
        }
        if (!resumed) {
            a = a.copy(pending = p, keySetupUntil = now + keySetup)
            if (!save(json.encodeToString(Account.serializer(), a))) return false
        }
        val reply = http.postJsonRaw(
            "$API/v4/session/wg/set",
            buildJsonObject {
                put("session_token", a.sessionToken)
                put("public_key", p.publicKey)
                put("connected_public_key", "")
                put("kem_public_key1", p.kemPublic)
                put("kem_library_version", KEM_VERSION)
            }.toString(),
        )
        val next = try {
            rekeyed(reply, a, now)
        } catch (e: IOException) {
            if (!resumed) save(json.encodeToString(Account.serializer(), a.copy(pending = null)))
            throw e
        }
        return save(json.encodeToString(Account.serializer(), next))
    }

    internal fun due(a: Account, days: Int?, now: Long): Boolean =
        a.pending != null || a.psk == null || (days != null && now - a.keyAt >= days * 86_400_000L)

    internal fun rekeyed(reply: Pair<Int, String>, a: Account, now: Long): Account {
        val p = requireNotNull(a.pending)
        val (code, body) = reply
        if (code == 401 || code == 601) throw ProviderAuthException("IVPN signed this phone out. Sign in again.")
        val fields = try { json.parseToJsonElement(body) as? JsonObject } catch (e: kotlinx.serialization.SerializationException) { null }
            ?: throw ProviderFail("IVPN didn't answer the key change. It is tried again.")
        val status = fields["status"]?.takeUnless { it == JsonNull }?.let { (it as? JsonPrimitive)?.intOrNull }
        if (status == 401 || status == 601) throw ProviderAuthException("IVPN signed this phone out. Sign in again.")
        if (code !in 200..299 || (status != null && status != 200)) throw ProviderFail("IVPN didn't answer the key change. It is tried again.")
        fun str(name: String) = (fields[name] as? JsonPrimitive)?.takeIf { it.isString }?.content
        val psk = str("kem_cipher1")?.let { c -> runCatching { kyber.psk(p.kemPrivate, c) }.getOrNull()?.takeIf(::isKey) }
            ?: throw ProviderFail("IVPN didn't send a quantum-safe key for the new key. Sign in to IVPN again.")
        val ip = fields["ip_address"]?.takeUnless { it == JsonNull }?.let { str("ip_address")?.let(Addr::assigned) ?: throw Addr.unexpected("IVPN") } ?: a.ipAddress
        return a.copy(privateKey = p.privateKey, psk = psk, ipAddress = ip, keyAt = now, pending = null, keySetupUntil = now + keySetup)
    }

    override fun countries(account: String, http: HttpClient): List<ProviderCountry> =
        countries(parse(http.get("$API/v5/servers.json")))

    override fun connect(loc: ProviderLocation, account: String, http: HttpClient, options: (String) -> String?): ProviderLink {
        val a = account(account)
        if (a.pending?.unconfirmed == true) throw ProviderAuthException("IVPN couldn't confirm this phone's WireGuard key. Sign in to IVPN again.")
        val pin = loc.pinned
        var list = if (pin == null) runCatching { parse(http.get("$API/v5/servers.json")) }.getOrNull()
        else runCatching { parse(http.get("$API/v5/servers.json")) }.getOrNull()
        if (list != null && pin != null && list.wireguard.none { g -> g.hosts.any { it.hostname == pin.host } }) {
            list = parse(http.get("$API/v5/servers.json"))
        }
        return link(list, loc, a)
    }

    internal fun link(l: ServerList?, loc: ProviderLocation, a: Account): WgProviderLink {
        val pinned = loc.pinned
        var host: Host? = null
        var hop: Int? = null
        val (sv, dns) = if (l == null) {
            pinned!! to DNS
        } else {
            val pair = if (pinned != null) {
                l.wireguard.flatMap { g -> g.hosts.map { g to it } }
                    .firstOrNull { it.second.hostname == pinned.host } ?: throw ProviderNoLongerOffered(pinned)
            } else {
                l.match(loc).minWithOrNull(l.best()) ?: throw IOException("No IVPN server for ${loc.label}")
            }
            val g = pair.first
            val h = pair.second
            host = h
            hop = h.multihopPort.takeIf { it in 1..65535 }
            server(g, h) to h.localIp.substringBefore('/')
        }
        Addr.usable(sv)
        val ports = l?.config?.ports?.wireguard
            ?.filter { it.type.equals("UDP", true) }
            ?.mapNotNull { it.port }
            ?.let { listed -> FALLBACK.filter { it in listed } }
            .orEmpty()
        val v2ray = l?.let { disguise(it, host) }
        val peer = WgPeer(
            name = sv.name,
            privateKey = a.privateKey,
            address = listOf("${a.ipAddress.substringBefore('/')}/32"),
            publicKey = sv.publicKey,
            presharedKey = a.psk,
            endpoint = "${sv.ip}:$PORT",
            allowedIps = listOf("0.0.0.0/0"),
            dns = listOf(dns),
        )
        return WgProviderLink(
            server = sv,
            peer = peer,
            ports = ports,
            disguise = v2ray,
            hopPort = hop,
            offersV2ray = l?.config?.ports?.v2ray?.id?.takeIf { UUID_REGEX.matches(it) } != null,
        )
    }

    internal fun disguise(l: ServerList?, h: Host?): Disguise? {
        val v = l?.config?.ports?.v2ray ?: return null
        val port = v.wireguard.firstNotNullOfOrNull { it.port?.takeIf { p -> p in 1..65535 } } ?: return null
        val ip = h?.v2ray?.trim()?.takeIf(Addr::server) ?: return null
        val uuid = v.id.trim().takeIf { UUID_REGEX.matches(it) } ?: return null
        return Disguise(Vmess(ip, 80, uuid), port)
    }

    internal fun parse(body: String): ServerList =
        (runCatching { json.decodeFromString(ServerList.serializer(), body) }.getOrElse {
            throw ProviderFail("Unexpected reply from IVPN. Try again later")
        })
            .let { l -> l.copy(wireguard = l.wireguard.map { g -> g.copy(hosts = g.hosts.filter { Addr.server(it.host) }) }) }

    internal fun countries(l: ServerList): List<ProviderCountry> =
        l.wireguard.filter { it.hosts.isNotEmpty() }.groupBy { it.countryCode }.values.sortedBy { it.first().country }.map { gs ->
            ProviderCountry(
                id = stableId(gs.first().countryCode),
                name = gs.first().country,
                code = gs.first().countryCode.uppercase(),
                serverCount = gs.sumOf { it.hosts.size },
                cities = gs.sortedBy { it.city }.map { g ->
                    ProviderCity(
                        id = stableId(g.gateway),
                        name = g.city,
                        key = g.gateway,
                        servers = g.hosts.map { server(g, it) },
                    )
                },
            )
        }

    internal fun ServerList.match(loc: ProviderLocation): List<Pair<Gateway, Host>> =
        wireguard.filter { g ->
            when {
                loc.region != null -> g.gateway == loc.region
                loc.countryCode != null -> g.countryCode.equals(loc.countryCode, true)
                loc.country != null -> g.country == loc.country
                else -> true
            }
        }.flatMap { g -> g.hosts.map { g to it } }

    internal fun ServerList.best(): Comparator<Pair<Gateway, Host>> =
        compareBy({ it.second.load }, { it.second.hostname })

    private fun server(g: Gateway, h: Host): ProviderServer =
        ProviderServer(h.hostname, h.hostname, h.host, h.publicKey, h.load.roundToInt(), g.city, g.countryCode)

    override fun servers(loc: ProviderLocation, account: String, http: HttpClient, limit: Int): List<ProviderServer> {
        val list = parse(http.get("$API/v5/servers.json"))
        return list.match(loc).sortedWith(list.best()).take(limit).map { (g, h) -> server(g, h) }
    }

    override fun device(account: String, http: HttpClient): ProviderDevice {
        val a = account(account)
        val reply = runCatching {
            http.postJsonRaw("$API/v4/session/status", buildJsonObject { put("session_token", a.sessionToken) }.toString())
        }.getOrNull()
        val name = reply?.let { http.parsed("IVPN") { json.decodeFromString(SessionReply.serializer(), it.second) } }
            ?.takeIf { it.status == 200 }?.device ?: a.device
        return ProviderDevice(
            "${if (name.isNotBlank()) "Named $name. " else ""}See all your devices in the IVPN client area",
            CLIENT_AREA,
        )
    }

    override fun deviceName(account: String): String? =
        runCatching { account(account).device }.getOrNull()?.takeIf { it.isNotBlank() }

    override fun inUse(account: String, http: HttpClient): Int? = null

    override fun options(account: String, http: HttpClient): List<ProviderOpt> {
        val list = runCatching { parse(http.get("$API/v5/servers.json")) }.getOrNull() ?: return emptyList()
        val ports = list.config.ports.wireguard.filter { it.type.equals("UDP", true) }.mapNotNull { it.port }.distinct().sorted()
        val v2rayAvailable = list.config.ports.v2ray.id.isNotBlank()
        return listOfNotNull(
            ProviderOpt(
                PORT_OPT,
                "Port",
                "Automatic tries 2049 first, then other ports when a network blocks it",
                listOf(ProviderChoice(AUTO, "Automatic")) + ports.map { ProviderChoice("$it", "UDP $it") },
                advanced = true,
                custom = listOf(5500..19999, 30000..65000),
            ),
            ProviderOpt(
                ROTATE_OPT,
                "New key",
                "How often taildots gives this phone a new WireGuard and quantum-safe key, when it connects",
                ROTATE_CHOICES,
                advanced = true,
            ),
            ProviderOpt(
                LIST,
                "Block list",
                "What AntiTracker blocks, from IVPN's own lists",
                listOf(ProviderChoice(OISD, "OISD Big")),
            ),
            ProviderOpt(HARDCORE, "Hardcore mode", "Also blocks Google and Facebook, and sites that need them", advanced = true),
            if (v2rayAvailable) ProviderOpt(
                DISGUISE_OPT,
                "Disguise",
                "V2Ray wraps the tunnel so it looks like ordinary web traffic, for networks that block VPNs. A little slower.",
                listOf(ProviderChoice("off", "Off"), ProviderChoice(DISGUISE_V2RAY, "V2Ray")),
                advanced = true,
            ) else null,
        )
    }
}
