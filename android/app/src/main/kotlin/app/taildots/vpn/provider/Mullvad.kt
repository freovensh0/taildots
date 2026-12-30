package app.taildots.vpn.provider

import app.taildots.vpn.WgPeer
import java.io.IOException
import java.util.Locale
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

// Derived from Unbraid Mullvad, GPL-3.0-or-later.

object Mullvad : Provider {
    @Serializable
    data class Account(
        val account: String,
        val privateKey: String,
        val ipv4Address: String,
        val deviceId: String,
        val device: String = "",
    )

    @Serializable
    private class TokenReply(@SerialName("access_token") val accessToken: String = "")

    @Serializable
    internal class DeviceReply(
        val id: String = "",
        val pubkey: String = "",
        @SerialName("ipv4_address") val ipv4Address: String = "",
        val name: String = "",
    )

    @Serializable
    private class AccountReply(val expiry: String? = null)

    @Serializable
    internal data class Loc(val country: String, val city: String)

    @Serializable
    internal data class Relay(
        val hostname: String,
        val location: String,
        val active: Boolean = true,
        @SerialName("ipv4_addr_in") val ip: String,
        @SerialName("public_key") val publicKey: String,
        @SerialName("include_in_country") val inCountry: Boolean = true,
        val weight: Int = 0,
        val owned: Boolean = false,
    )

    @Serializable
    internal data class Wireguard(
        val relays: List<Relay> = emptyList(),
        @SerialName("shadowsocks_port_ranges") private val ssRangesJson: JsonElement? = null,
    )

    @Serializable
    internal data class RelayList(
        val locations: Map<String, Loc> = emptyMap(),
        val wireguard: Wireguard = Wireguard(),
    ) {
        val usable: List<Relay>
            get() = wireguard.relays.filter { it.active && it.location in locations && Addr.server(it.ip) }
    }

    private const val API = "https://api.mullvad.net"
    private const val DNS = "10.64.0.1"
    private const val PORT = 51820
    private const val SS_METHOD = "aes-256-gcm"
    private const val SS_PASSWORD = "mullvad"
    private const val SLOTS = 5
    private const val DEVICES = "https://mullvad.net/account/devices"
    private const val OWNED = "owned"
    private val PORTS = listOf(PORT, 53, 123, 4500)
    private val EXTRA = listOf(
        Triple("adult", 8, "Adult content"),
        Triple("gambling", 16, "Gambling"),
        Triple("social", 32, "Social media"),
    )
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

    override val id = "mullvad"
    override val name = "Mullvad"
    override val hasLoad = false
    override val protection = ProviderOpt(PROTECT, "DNS content blocking", "Ads, trackers and malware")
    override val defaults = mapOf(PROTECT to "off", PORT_OPT to AUTO, OWNED to "off", DISGUISE_OPT to "off") +
        EXTRA.associate { it.first to "off" }
    override val fields = listOf(ProviderField("account", "Account number", secret = false, hint = "16 digits"))
    override val help = "Your 16-digit account number: shown when you created the account, and at mullvad.net/account after logging in. Each account has 5 device slots; taildots uses one."

    override fun options(account: String, http: HttpClient): List<ProviderOpt> = EXTRA.map { (k, _, label) ->
        ProviderOpt(k, label, "Also blocked while Mullvad blocking is on")
    } + listOf(
        ProviderOpt(OWNED, "Mullvad-owned servers only", "Leaves out servers Mullvad rents. Servers you pinned stay"),
        ProviderOpt(
            PORT_OPT,
            "Port",
            "Automatic tries 51820 first, then other ports when a network blocks it",
            listOf(ProviderChoice(AUTO, "Automatic")) + PORTS.map { ProviderChoice("$it", "UDP $it") },
            advanced = true,
        ),
        ProviderOpt(
            DISGUISE_OPT,
            "Disguise",
            "Shadowsocks wraps the tunnel for networks that block VPNs. Needs UDP. A little slower.",
            listOf(ProviderChoice("off", "Off"), ProviderChoice("shadowsocks", "Shadowsocks")),
            advanced = true,
        ),
    )

    override fun blockingDns(options: (String) -> String?): String =
        "100.64.0.${7 + EXTRA.sumOf { (k, bit) -> if (options(k) == "on") bit else 0 }}"

    override fun limit(account: String) = ProviderLimit("device", perTunnel = false, value = SLOTS)

    override fun signIn(input: Map<String, String>, http: HttpClient, now: Long): String {
        val number = input["account"].orEmpty().filterNot { it.isWhitespace() || it == '-' }
        require(number.matches(Regex("\\d{16}"))) { "A Mullvad account number has 16 digits." }
        val token = http.signingIn("Mullvad doesn't recognise that account number.") {
            accessToken(number, http)
        }
        val keys = WgKeys.generate()
        val reply = http.postJsonRaw(
            "$API/accounts/v1/devices",
            """{"pubkey":"${keys.public}","hijack_dns":false}""",
            bearer(token),
        )
        return device(reply, number, keys.private, http)
    }

    private fun bearer(token: String) = mapOf("Authorization" to "Bearer $token")

    private fun accessToken(account: String, http: HttpClient): String {
        val reply = http.postJsonRaw("$API/auth/v1/token", """{"account_number":"$account"}""")
        return token(reply)
    }

    internal fun token(reply: Pair<Int, String>): String {
        val (code, body) = reply
        if ((code == 400 && "INVALID_ACCOUNT" in body) || code == 401 || code == 403) {
            throw ProviderAuthException("Mullvad doesn't recognise that account number.")
        }
        if (code !in 200..299) throw ProviderStatus(code, "Mullvad API $code")
        return httpParsed("Mullvad") {
            json.decodeFromString(TokenReply.serializer(), body).accessToken
        }.takeIf { it.isNotBlank() } ?: throw Addr.unexpected("Mullvad")
    }

    internal fun device(reply: Pair<Int, String>, account: String, privateKey: String, http: HttpClient): String {
        val (code, body) = reply
        if ("MAX_DEVICES_REACHED" in body) throw ProviderSlotsFull(Limits.full(name, SLOTS, "device"), DEVICES, "Sign out all other Mullvad devices?", emptyMap())
        if (code == 401 || code == 403) throw ProviderAuthException("Mullvad refused the device registration.")
        if (code != 201) throw ProviderStatus(code, "Mullvad API $code")
        val d = httpParsed("Mullvad") { json.decodeFromString(DeviceReply.serializer(), body) }
        Addr.assigned(d.ipv4Address) ?: throw Addr.unexpected("Mullvad")
        return json.encodeToString(Account.serializer(), Account(account, privateKey, d.ipv4Address, d.id, d.name))
    }

    fun account(blob: String): Account =
        httpParsed("Mullvad") { json.decodeFromString(Account.serializer(), blob) }

    override fun signOut(account: String, http: HttpClient): Boolean = runCatching {
        val a = account(account)
        val token = accessToken(a.account, http)
        http.request(HttpRequest("DELETE", "$API/accounts/v1/devices/${http.enc(a.deviceId)}", bearer(token)))
        true
    }.getOrDefault(false)

    override fun otherDevice(old: String, current: String): Boolean =
        runCatching { account(old).deviceId.let { it.isNotBlank() && it != account(current).deviceId } }.getOrDefault(false)

    override fun revoked(account: String, http: HttpClient): Boolean = runCatching {
        val a = account(account)
        val token = accessToken(a.account, http)
        val reply = http.request(HttpRequest("GET", "$API/accounts/v1/devices/${http.enc(a.deviceId)}", bearer(token)))
        reply.code == 404
    }.getOrDefault(false)

    override fun deviceName(account: String): String? =
        runCatching { account(account).device }.getOrNull()?.takeIf { it.isNotBlank() }
            ?.split(' ')?.joinToString(" ") { it.replaceFirstChar(Char::uppercase) }

    override fun device(account: String, http: HttpClient): ProviderDevice {
        val a = account(account)
        val list = runCatching {
            val token = accessToken(a.account, http)
            val reply = http.request(HttpRequest("GET", "$API/accounts/v1/devices", bearer(token)))
            if (reply.code !in 200..299) null else devices(reply.body)
        }.getOrNull()
        return deviceLine(a, list)
    }

    internal fun devices(body: String): List<DeviceReply> =
        httpParsed("Mullvad") { json.decodeFromString(ListSerializer(DeviceReply.serializer()), body) }

    internal fun deviceLine(a: Account, list: List<DeviceReply>?): ProviderDevice {
        val name = (list?.firstOrNull { it.id == a.deviceId }?.name ?: a.device)
            .split(' ').joinToString(" ") { it.replaceFirstChar(Char::uppercase) }
        return ProviderDevice("Its own device${if (name.isNotBlank()) ", $name" else ""}, removed when you sign out", DEVICES, list?.size)
    }

    override fun plan(account: String, http: HttpClient, now: Long): String? = runCatching {
        val a = account(account)
        val token = accessToken(a.account, http)
        val reply = http.request(HttpRequest("GET", "$API/accounts/v1/accounts/me", bearer(token)))
        if (reply.code !in 200..299) return@runCatching null
        expiry(reply.body)?.let { Plans.line(it, now / 1000) }
    }.getOrNull()

    internal fun expiry(body: String): Long? =
        httpParsed("Mullvad") { json.decodeFromString(AccountReply.serializer(), body) }
            .expiry?.let { runCatching { java.time.OffsetDateTime.parse(it).toEpochSecond() }.getOrNull() }

    internal fun parse(body: String): RelayList =
        httpParsed("Mullvad") { json.decodeFromString(RelayList.serializer(), body) }

    private fun fetch(http: HttpClient): RelayList = parse(http.get("$API/public/relays/wireguard/v2"))

    override fun countries(account: String, http: HttpClient): List<ProviderCountry> =
        countries(fetch(http), options = { key -> Providers.option(id, key) })

    internal fun countries(l: RelayList, options: (String) -> String?): List<ProviderCountry> {
        val ownedOnly = options(OWNED) == "on"
        val groups = l.usable.filter { it.owned || !ownedOnly }
            .groupBy { it.location.substringBefore('-') }
            .toList()
            .sortedBy { (_, rs) -> l.locations.getValue(rs.first().location).country }
        return groups.map { (cc, rs) ->
            val cities = rs.map { it.location }.distinct()
                .map { it to l.locations.getValue(it).city }
                .sortedBy { it.second }
            ProviderCountry(
                id = stableId(cc),
                name = l.locations.getValue(rs.first().location).country,
                code = cc.uppercase(Locale.US),
                serverCount = rs.size,
                cities = cities.map { (code, city) ->
                    ProviderCity(
                        id = stableId(code),
                        name = city,
                        key = code,
                        servers = rs.filter { it.location == code }.map { server(it) },
                    )
                },
            )
        }
    }

    internal fun match(l: RelayList, loc: ProviderLocation, options: (String) -> String? = { null }): List<Relay> {
        val ownedOnly = options(OWNED) == "on"
        return l.usable.filter { r ->
            (r.owned || !ownedOnly) && when {
                loc.region != null -> r.location == loc.region
                loc.countryCode != null -> r.inCountry && r.location.substringBefore('-').equals(loc.countryCode, true)
                loc.country != null -> r.inCountry && l.locations[r.location]?.country == loc.country
                else -> r.inCountry
            }
        }
    }

    override fun connect(loc: ProviderLocation, account: String, http: HttpClient, options: (String) -> String?): ProviderLink {
        val a = account(account)
        val disguise = options(DISGUISE_OPT) == "shadowsocks"
        val list = runCatching { fetch(http) }.getOrNull()
        val pinned = loc.pinned
        val relay: Relay?
        val server: ProviderServer
        if (pinned != null) {
            if (list == null) {
                relay = null
                server = pinned
            } else {
                relay = list.usable.firstOrNull { it.hostname == pinned.host } ?: list.usable.firstOrNull { it.ip == pinned.ip }
                    ?: throw ProviderNoLongerOffered(pinned)
                server = server(relay)
            }
        } else {
            val l = list ?: throw IOException("Mullvad's server list can't be reached right now.")
            val rs = match(l, loc, options)
            if (rs.isEmpty()) throw IOException("No Mullvad server for ${loc.label}")
            relay = rs.minByOrNull { it.weight } ?: rs.first()
            server = server(relay)
        }
        Addr.usable(server)
        val hop = if (relay != null && disguise) {
            SsHop(relay.ip, 443, SS_METHOD, SS_PASSWORD)
        } else null
        val peer = WgPeer(
            name = server.name,
            privateKey = a.privateKey,
            address = listOf(a.ipv4Address.substringBefore('/') + "/32"),
            publicKey = server.publicKey,
            endpoint = "${server.ip}:$PORT",
            allowedIps = listOf("0.0.0.0/0"),
            dns = listOf(DNS),
        )
        return WgProviderLink(
            server = server,
            peer = peer,
            ports = PORTS,
            ss = hop,
            offersShadowsocks = true,
        )
    }

    override fun servers(loc: ProviderLocation, account: String, http: HttpClient, limit: Int): List<ProviderServer> =
        match(fetch(http), loc, { key -> Providers.option(id, key) })
            .sortedWith(compareByDescending<Relay> { it.weight }.thenBy { it.hostname })
            .take(limit)
            .map(::server)

    private fun server(r: Relay) = ProviderServer(r.hostname, r.hostname, r.ip, r.publicKey, -1)

    private fun <T> httpParsed(what: String, block: () -> T): T = try {
        block()
    } catch (e: kotlinx.serialization.SerializationException) {
        throw ProviderFail("Unexpected reply from $what. Try again later")
    }
}
