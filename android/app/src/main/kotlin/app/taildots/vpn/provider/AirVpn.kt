package app.taildots.vpn.provider

import app.taildots.vpn.Manual
import app.taildots.vpn.WgPeer
import java.io.IOException
import java.util.Base64
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

// Derived from Unbraid AirVpn, GPL-3.0-or-later.

object AirVpn : KeyProvider() {
    @Serializable
    internal class Node(
        @SerialName("public_name") val name: String = "",
        @SerialName("country_name") val country: String = "",
        @SerialName("country_code") val code: String = "",
        val location: String = "",
        val continent: String = "",
        @SerialName("ip_v4_in1") val ip: String = "",
        @SerialName("ip_v4_in3") val ip3: String = "",
        val health: String = "",
        val warning: String = "",
        @SerialName("currentload") val load: Int? = null,
    )

    @Serializable
    internal class Status(val servers: List<Node> = emptyList())

    @Serializable
    internal class DeviceInfo(
        val id: String = "",
        val name: String = "",
        val status: String = "",
        @SerialName("wireguard_public_key") val key: String? = null,
        @SerialName("wireguard_ipv4") val ipv4: String? = null,
    )

    @Serializable
    internal class Devices(val devices: List<DeviceInfo>? = null, val id: String? = null, val error: String? = null)

    @Serializable
    internal class User(val premium: Boolean = false, @SerialName("expiration_unix") val expires: Long = 0)

    @Serializable
    internal class UserInfo(val user: User? = null, val sessions: List<JsonElement>? = null, val error: String? = null)

    private const val API = "https://airvpn.org/api/"
    private const val DEVICES = "https://airvpn.org/devices/"
    private const val KEYS = "https://airvpn.org/apisettings/"
    private const val KEY_REFUSED = "AirVPN didn't accept that API key. Check it in the Client Area under API"
    private const val DEVICE = "device"
    private val API_KEY = Regex("[0-9a-fA-F]{64}")
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }
    private val AMNEZIA = Regex("(?im)^\\s*(jc|jmin|jmax|s[1-4]|h[1-4]|i[1-5])\\s*=")
    private val deviceField = ProviderField(DEVICE, "Device name", secret = false, hint = "As listed in the Client Area")

    override val id = "airvpn"
    override val name = "AirVPN"
    override val hasLoad = true
    override val fields = listOf(
        ProviderField("key", "API key or WireGuard .conf", hint = "The API key, or the whole generated file", file = true),
    )
    override val help = "Easiest: in the AirVPN Client Area open API (airvpn.org/apisettings), add an API key and paste it here. taildots then adds a device of its own to your account, which takes about half a minute, and removes it when you sign out. Or open Config Generator, choose WireGuard, a device and any server, then generate the .conf and paste the whole file."
    override val defaultAddress: List<String>? = null
    override val defaultDns = listOf("10.128.0.1")
    override val defaultPort = 1637
    override val presharedRequired = true
    override val ports = listOf(1637, 47107, 51820)
    override val portEntry = mapOf(51820 to 2)
    override val sharedHosts = true
    override val defaults = mapOf(PORT_OPT to AUTO, ENTRY_OPT to "1", ROTATE_OPT to "off")
    override val protocols = listOf(
        ProviderProtocol(null, "WireGuard", "Fastest"),
        ProviderProtocol("openvpn_udp", "OpenVPN UDP", "Wider compatibility. Needs the API key sign-in"),
        ProviderProtocol("openvpn_tcp", "OpenVPN TCP", "For networks that block VPNs. Much slower than the others. Needs the API key sign-in"),
        ProviderProtocol(AUTO_PROTOCOL, "Automatic", "WireGuard, then the slower OpenVPN TCP when a network blocks it. TCP needs the API key sign-in"),
    )

    override fun options(account: String, http: HttpClient): List<ProviderOpt> = listOf(
        ProviderOpt(
            PORT_OPT,
            "Port",
            "Automatic tries each in turn when a network blocks one",
            listOf(ProviderChoice(AUTO, "Automatic")) + ports.map { ProviderChoice("$it", "UDP $it" + if (it in portEntry) " (Alternative entry)" else "") },
            advanced = true,
        ),
        ProviderOpt(
            ENTRY_OPT,
            "Entry address",
            "Alternative reaches each server on another address, for networks that block the standard one",
            listOf(ProviderChoice("1", "Standard"), ProviderChoice("2", "Alternative")),
            advanced = true,
        ),
    )

    override val blockingNote = "Set in the AirVPN Client Area. It works through AirVPN's DNS, so not while taildots's filter is on"
    override val blockingUrl = "https://airvpn.org/dns/"
    override fun limit(account: String) = ProviderLimit("connection", perTunnel = true, value = 5)

    override fun signIn(input: Map<String, String>, http: HttpClient, now: Long): String {
        val text = input["key"].orEmpty().trim()
        if (API_KEY.matches(text)) return fromApi(text, input[DEVICE]?.trim(), http, now)
        require(!AMNEZIA.containsMatchIn(text)) {
            "This config uses Amnezia obfuscation (Jc, S1, H1 and similar lines), which taildots can't apply. Generate a standard WireGuard config in the AirVPN Config Generator."
        }
        return super.signIn(input, http, now)
    }

    private fun fromApi(key: String, wanted: String?, http: HttpClient, now: Long): String {
        val all = http.signingIn(KEY_REFUSED, KEYS) { devices(key, http) }
        if (wanted == null) own(key, all, http, now)?.let { return it }
        val names = all.joinToString(", ") { it.name.take(40) }
        val d = when {
            !wanted.isNullOrEmpty() -> all.firstOrNull { it.name.equals(wanted, true) }
                ?: throw ProviderChallenge("You have no AirVPN device named ${wanted.take(40)}. Yours: $names.", deviceField)
            all.size == 1 -> all.single()
            all.isEmpty() -> throw ProviderAuthException("AirVPN didn't add a device for taildots and your account has none. Add one in the Client Area, then try again", DEVICES)
            else -> throw ProviderChallenge("AirVPN didn't add a device for taildots, maybe because all yours are in use. Which one should it use? Yours: $names. Or remove one in the Client Area and try again.", deviceField)
        }
        return signed(key, d, own = false, http = http, now = now)
    }

    private fun own(key: String, before: List<DeviceInfo>, http: HttpClient, now: Long): String? {
        val id = try {
            val r = reply(api("devices", key, listOf("action" to "add"), http), http)
            if (r.error != null) return null
            r.id?.takeIf(String::isNotBlank) ?: throw IOException("No device id from AirVPN")
        } catch (e: IOException) {
            if (e is ProviderAuthException) throw e
            throw ProviderFail("AirVPN didn't answer while adding a device. If a new device appeared in the Client Area, remove it, then try again")
        }
        var name = "New device"
        try {
            val free = generateSequence(1) { it + 1 }.map { if (it == 1) "taildots" else "taildots $it" }.first { n -> before.none { it.name.equals(n, true) } }
            failed(api("devices", key, listOf("action" to "modify", "id" to id, "name" to free, "description" to "Removed when you sign out of taildots"), http), http)
            name = free
            for (i in 1..30) {
                Thread.sleep(2_000)
                devices(key, http).firstOrNull { it.id == id && it.name == name && it.status == "ready" && !it.key.isNullOrBlank() }
                    ?.let { return signed(key, it, own = true, http = http, now = now) }
            }
            throw ProviderFail("AirVPN is still setting up the new device. Try again in a minute")
        } catch (e: Exception) {
            if (runCatching { remove(key, id, http) }.getOrDefault(false)) throw e
            throw ProviderFail("Signing in didn't finish, and taildots couldn't remove the device it added, $name. Remove it in the AirVPN Client Area, then try again")
        }
    }

    private fun remove(key: String, id: String, http: HttpClient): Boolean {
        for (i in 1..30) {
            val d = devices(key, http).firstOrNull { it.id == id } ?: return true
            if (d.status == "deleted") return true
            if (d.status != "create") return reply(api("devices", key, listOf("action" to "delete", "id" to id), http), http).let { it.error == null || it.error.contains("unknown", true) }
            Thread.sleep(2_000)
        }
        return false
    }

    private fun signed(key: String, d: DeviceInfo, own: Boolean, http: HttpClient, now: Long): String {
        val server = parse(status(http), "", http).minByOrNull { it.load }?.serverName ?: throw IOException("Empty AirVPN server list")
        val conf = api(
            "generator", key,
            listOf(
                "protocols" to "wireguard_1_udp_$defaultPort", "servers" to server, "device" to d.name, "system" to "linux",
                "resolve" to "on", "iplayer_entry" to "ipv4", "iplayer_exit" to "ipv4",
            ),
            http,
        )
        if (conf.trimStart().startsWith("{")) { failed(conf, http); throw ProviderFail("AirVPN didn't make a config for ${d.name}. Try again later") }
        val a = keyAccount(super.signIn(mapOf("key" to conf), http, now))
        val listedKey = d.key?.trim()?.takeIf { it.isNotEmpty() }
        val generatedKey = listedKey?.let { WgKeys.publicOf(a.privateKey) }
        val addresses = a.address.map { it.substringBefore('/') }
        val listedAddressMatches = !d.ipv4.isNullOrEmpty() && d.ipv4 in addresses
        if (!d.ipv4.isNullOrEmpty() && !listedAddressMatches) throw ProviderFail("AirVPN sent another device's config. Try again")
        if (listedKey != null && generatedKey != listedKey) throw ProviderFail("AirVPN sent an older key for ${d.name}. Try again in a minute")
        return keyJson.encodeToString(
            KeyAccount.serializer(),
            a.copy(apiKey = key, device = d.name, deviceKey = d.key, deviceId = d.id.ifEmpty { null }, ownDevice = own, keyAt = now),
        )
    }

    internal fun devices(key: String, http: HttpClient): List<DeviceInfo> {
        val body = api("devices", key, emptyList(), http)
        failed(body, http)
        return reply(body, http).devices.orEmpty().filter { it.name.isNotBlank() }
    }

    private fun reply(body: String, http: HttpClient): Devices =
        http.parsed("AirVPN") { json.decodeFromString(Devices.serializer(), body) }
            .also { r -> if (r.error?.contains("authoriz", true) == true) failed(body, http) }

    private fun failed(body: String, http: HttpClient) {
        val error = runCatching { http.parsed("AirVPN") { json.decodeFromString(Devices.serializer(), body).error } }.getOrNull() ?: return
        if (error.contains("authoriz", true)) throw ProviderAuthException(KEY_REFUSED, KEYS)
        throw ProviderFail("AirVPN couldn't answer right now. Try again later")
    }

    private fun api(service: String, key: String, query: List<Pair<String, String>>, http: HttpClient): String {
        val q = query.joinToString("&", "?") { (k, v) -> http.enc(k) + "=" + http.enc(v) }.takeIf { query.isNotEmpty() }.orEmpty()
        return http.get(API + service + "/" + q, mapOf("API-KEY" to key))
    }

    private fun status(http: HttpClient): String = http.get(API + "status/")

    override fun entries(a: KeyAccount, http: HttpClient): List<Catalog.Entry> = try {
        parse(status(http), a.publicKey.orEmpty(), http).ifEmpty { throw IOException("Empty AirVPN server list") }
    } catch (e: IOException) {
        val key = a.publicKey ?: throw e
        Catalog.fetch(http, "airvpn", "wireguard").map { it.copy(wgpubkey = key, ips = listOfNotNull(it.ipv4)) }
    }

    internal fun parse(body: String, serverKey: String, http: HttpClient): List<Catalog.Entry> =
        http.parsed("AirVPN") { json.decodeFromString(Status.serializer(), body) }.servers
            .filter { (it.health == "ok" || it.health == "warning") && Addr.server(it.ip) && it.country.isNotBlank() && it.code.isNotBlank() }
            .map {
                val city = it.location.replace(", ", " ").replace(",", "").takeIf(String::isNotBlank)
                Catalog.Entry(
                    "wireguard", it.country, it.continent, city, it.name, "${it.code}.vpn.airdns.org", serverKey,
                    listOfNotNull(it.ip, it.ip3.takeIf(Addr::server)),
                    load = it.load?.coerceIn(0, 100) ?: -1,
                    warning = it.warning.trim().ifEmpty { "Warning" }.takeIf { _ -> it.health == "warning" },
                )
            }

    override fun peerKey(server: ProviderServer, a: KeyAccount): String = a.publicKey ?: server.publicKey

    override fun revoked(account: String, http: HttpClient): Boolean = try {
        val a = keyAccount(account)
        val key = a.apiKey
        key != null && devices(key, http).let { l ->
            if (a.renewing > 0) l.none { it.id == a.deviceId && it.status != "deleted" }
            else l.none { (a.deviceId?.let { id -> it.id == id } ?: (it.name == a.device)) && it.key == a.deviceKey }
        }
    } catch (e: IOException) {
        false
    }

    override fun signOut(account: String, http: HttpClient): Boolean = try {
        val a = keyAccount(account)
        if (!a.ownDevice || a.apiKey == null || a.deviceId == null) true else remove(a.apiKey, a.deviceId, http)
    } catch (e: IOException) {
        false
    }

    override fun otherDevice(old: String, current: String): Boolean =
        runCatching {
            val o = keyAccount(old)
            val id = keyAccount(current).deviceId
            o.ownDevice && o.deviceId != null && id != null && id != o.deviceId
        }.getOrDefault(false)

    override fun device(account: String, http: HttpClient): ProviderDevice? =
        runCatching { keyAccount(account) }.getOrNull()?.takeIf { it.device != null }?.let {
            ProviderDevice(
                "${if (it.ownDevice) "Its own device, ${it.device}, removed when you sign out" else "Uses your device ${it.device}"}. See all your devices in the AirVPN Client Area",
                DEVICES,
            )
        }

    override fun inUse(account: String, http: HttpClient): Int? {
        val key = runCatching { keyAccount(account).apiKey }.getOrNull() ?: return null
        return runCatching {
            val body = api("userinfo", key, emptyList(), http)
            http.parsed("AirVPN") { json.decodeFromString(UserInfo.serializer(), body) }.takeIf { it.error == null }?.sessions?.size
        }.getOrNull()
    }

    override fun plan(account: String, http: HttpClient, now: Long): String? {
        val key = runCatching { keyAccount(account).apiKey }.getOrNull() ?: return null
        val u = runCatching {
            val body = api("userinfo", key, emptyList(), http)
            http.parsed("AirVPN") { json.decodeFromString(UserInfo.serializer(), body) }
        }.getOrNull()?.takeIf { it.error == null }?.user ?: return null
        return Plans.line(u.expires.takeIf { u.premium && it > 0 })
    }

    override fun connect(loc: ProviderLocation, account: String, http: HttpClient, options: (String) -> String?): ProviderLink {
        if (loc.protocol == AUTO_PROTOCOL) return connect(loc.copy(protocol = null), account, http, options)
        val o = loc.protocol?.let { OPENVPN[it] ?: throw ProviderUnsupported("AirVPN doesn't offer that protocol. Choose another in the route") } ?: return super.connect(loc, account, http, options)
        val a = keyAccount(account)
        val key = a.apiKey ?: throw ProviderUnsupported(NO_KEY)
        if (a.device == null) throw ProviderUnsupported(NO_KEY)
        val device = devices(key, http).firstOrNull {
            (a.deviceId?.let { id -> it.id == id } ?: (it.name == a.device)) && it.key == a.deviceKey
        } ?: throw ProviderAuthException("taildots's AirVPN device is gone or was renewed. Sign in to AirVPN again", DEVICES)
        val wg = super.connect(loc, account, http, options) as WgProviderLink
        val sv = wg.server
        val at = if (o.entry == 1) wg.entries.getOrNull(0) ?: sv.ip else wg.entries.getOrNull(o.entry - 1)
            ?: throw ProviderFail("AirVPN's server list can't be read right now, and OpenVPN TCP needs it to check ${sv.name}. Try again later")
        val text = api(
            "generator", key,
            listOf(
                "protocols" to o.generator, "servers" to sv.name, "device" to device.name, "system" to "linux",
                "resolve" to "on", "iplayer_entry" to "ipv4", "iplayer_exit" to "ipv4",
            ),
            http,
        )
        if (text.trimStart().startsWith("{")) { failed(text, http); throw ProviderFail("AirVPN didn't make an OpenVPN profile for ${sv.name}. Try again later") }
        if (!ovpnFits(text, at, o)) throw ProviderFail("AirVPN's OpenVPN profile doesn't match ${sv.name}. Try again")
        return OvpnProviderLink(sv, Manual.parseOvpn(text, sv.name, "", ""))
    }

    private class Ovpn(val generator: String, val entry: Int, val transport: String, val wrap: String)
    private val OPENVPN = mapOf(
        "openvpn_udp" to Ovpn("openvpn_1_udp_443", 1, "udp", "tls-auth"),
        "openvpn_tcp" to Ovpn("openvpn_3_tcp_443", 2, "tcp", "tls-crypt"),
    )
    private val WHERE = Regex("(?m)^\\s*(?:--)?(remote|proto|port|rport)(?:[ \\t]+(.*))?[ \\t]*$")
    private const val NO_KEY = "AirVPN's OpenVPN needs a sign-in with an API key. Sign in again with one, or choose WireGuard for this route"

    private fun ovpnFits(text: String, at: String, o: Ovpn): Boolean {
        if (Regex("(?i)<connection>").containsMatchIn(text) || "<${o.wrap}>" !in text) return false
        val lines = WHERE.findAll(text).map { it.groupValues[1] to it.groupValues[2].trim().split(Regex("\\s+")).filter(String::isNotEmpty) }.toList()
        val remotes = lines.filter { it.first == "remote" }
        val port = remotes.all { it.second.getOrNull(1) != null } || lines.any { it.first == "port" || it.first == "rport" }
        val transport = remotes.all { it.second.getOrNull(2) != null } || lines.any { it.first == "proto" }
        return remotes.isNotEmpty() && port && transport && lines.all { (k, args) ->
            when (k) {
                "remote" -> args.getOrNull(0) == at && args.getOrNull(1).let { it == null || it == "443" } && args.getOrNull(2).let { it == null || it.startsWith(o.transport) }
                "proto" -> args.getOrNull(0)?.startsWith(o.transport) == true
                else -> args.getOrNull(0) == "443"
            }
        }
    }

    override fun rotate(
        account: String,
        days: Int?,
        now: Long,
        finishOnly: Boolean,
        save: (String) -> Boolean,
        http: HttpClient,
    ): Boolean {
        var a = keyAccount(account)
        val key = a.apiKey ?: return false
        val id = a.deviceId?.takeIf { a.ownDevice } ?: return false
        if (a.renewing == 0L && (finishOnly || days == null || now - a.keyAt < days * 86_400_000L)) return false
        fun mine() = devices(key, http).firstOrNull { it.id == id && it.status != "deleted" }
            ?: throw ProviderAuthException("taildots's AirVPN device is gone. Sign in again", DEVICES)
        if (a.renewing == 0L) {
            if (mine().key != a.deviceKey) return false
            a = a.copy(renewing = now, renewalKeySeen = false)
            if (!save(keyJson.encodeToString(KeyAccount.serializer(), a))) return false
            val r = reply(api("devices", key, listOf("action" to "renew", "id" to id), http), http)
            if (r.error != null) throw ProviderFail("AirVPN didn't renew the key. It is checked again")
        }
        val tries = if (finishOnly) 1 else 11
        val outgoingKey = a.deviceKey?.trim()
        for (i in 1..tries) {
            val d = mine()
            val listedKey = d.key?.trim()
            if (d.status == "ready" && listedKey != null && listedKey != outgoingKey && canonicalKey(listedKey)) {
                if (!a.renewalKeySeen) {
                    val observed = a.copy(renewalKeySeen = true)
                    if (!save(keyJson.encodeToString(KeyAccount.serializer(), observed))) return false
                    a = observed
                }
                val replacement = runCatching { signed(key, d, own = true, http = http, now = now) }.getOrNull()
                if (replacement != null) return save(keyJson.encodeToString(KeyAccount.serializer(), keyAccount(replacement).copy(keyAt = now)))
            } else if (!a.renewalKeySeen && d.status == "ready" && listedKey != null && listedKey == outgoingKey &&
                now - a.renewing > LOST && app.taildots.vpn.validWgKey(listedKey)
            ) {
                save(keyJson.encodeToString(KeyAccount.serializer(), a.copy(renewing = 0)))
                return false
            }
            if (i < tries) Thread.sleep(2_000)
        }
        throw ProviderFail("AirVPN is still making the new key. It is tried again")
    }

    private fun canonicalKey(key: String): Boolean {
        if (!app.taildots.vpn.validWgKey(key)) return false
        val decoded = Base64.getDecoder().decode(key)
        return decoded.any { it != 0.toByte() } && Base64.getEncoder().encodeToString(decoded) == key
    }

    private const val LOST = 3_600_000L
}
