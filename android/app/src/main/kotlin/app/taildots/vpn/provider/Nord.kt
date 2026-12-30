package app.taildots.vpn.provider

import app.taildots.vpn.Manual
import app.taildots.vpn.WgPeer
import app.taildots.vpn.validWgKey
import java.io.IOException
import java.util.Base64
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

// Derived from Unbraid Nord and NordApi, GPL-3.0-or-later.

object Nord : Provider {
    @Serializable
    data class Account(
        val token: String,
        val key: String,
        val user: String = "",
        val pass: String = "",
    )

    @Serializable
    private class TokenReply(val token: String = "")

    override val id = "nord"
    override val name = "NordVPN"
    override val hasLoad = true
    override val oneKey = true
    override val fields = listOf(
        ProviderField("username", "Username", secret = false, hint = "Nord Account email"),
        ProviderField("password", "Password", hint = "Nord Account password"),
    )
    override val help = "Use your Nord Account email and password. NordVPN then issues this phone its own NordLynx key and OpenVPN service login."
    override val protocols = listOf(
        ProviderProtocol(null, "NordLynx", "Fastest. Built on WireGuard"),
        ProviderProtocol("openvpn_udp", "OpenVPN UDP", "Wider compatibility"),
        ProviderProtocol("openvpn_tcp", "OpenVPN TCP", "For networks that block VPNs. Much slower than the others"),
        ProviderProtocol("legacy_double_vpn", "Double VPN", "Two VPN servers in sequence (OpenVPN)"),
        ProviderProtocol("legacy_onion_over_vpn", "Onion over VPN", "VPN then Tor (OpenVPN)"),
    )
    override val protection = ProviderOpt(PROTECT, "Threat Protection Lite", "Ads and malicious domains")
    override val defaults = mapOf(PROTECT to "on")
    override fun limit(account: String) = ProviderLimit("connection", perTunnel = true, value = 10)
    override fun blockingDns(options: (String) -> String?) = NORD_TP

    const val NORD_DNS = "103.86.96.100"
    const val NORD_TP = "103.86.96.108"
    private const val BASE = "https://api.nordvpn.com/v1"
    private const val TOKEN_URL = "https://api.nordvpn.com/v1/users/token"
    private const val API_LIST_LIMIT = 8 shl 20
    private const val TOKEN_REFUSED = "NordVPN didn't accept that username or password."
    private val openVpnOnly = setOf("legacy_double_vpn", "legacy_onion_over_vpn")
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

    override fun signIn(input: Map<String, String>, http: HttpClient, now: Long): String {
        val user = input["username"].orEmpty().trim()
        val pass = input["password"].orEmpty()
        require(user.isNotEmpty() && pass.isNotEmpty()) { "Enter your NordVPN username and password." }
        val tokenBody = http.signingIn(TOKEN_REFUSED) {
            http.postForm(TOKEN_URL, mapOf("username" to user, "password" to pass))
        }
        val token = http.parsed("NordVPN") { json.decodeFromString(TokenReply.serializer(), tokenBody).token }
            .takeIf { it.isNotBlank() } ?: throw ProviderAuthException(TOKEN_REFUSED)
        val creds = credentials(token, http)
        return json.encodeToString(Account.serializer(), Account(token, creds.first, creds.second, creds.third))
    }

    private fun credentials(token: String, http: HttpClient): Triple<String, String, String> {
        val body = http.signingIn(TOKEN_REFUSED) { get("/users/services/credentials", token, http) }
        val o = http.parsed("NordVPN") { json.parseToJsonElement(body).jsonObject }
        fun field(key: String): String = o[key]?.jsonPrimitive?.content
            ?: throw ProviderFail("Unexpected reply from NordVPN. Try again later")
        val key = field("nordlynx_private_key").takeIf(::validWgKey) ?: throw Addr.unexpected("NordVPN")
        return Triple(key, field("username"), field("password"))
    }

    fun account(blob: String): Account =
        kotlinx.serialization.json.Json { ignoreUnknownKeys = true; explicitNulls = false }
            .decodeFromString(Account.serializer(), blob)

    override fun countries(account: String, http: HttpClient): List<ProviderCountry> =
        countries(fetchServers(ProviderLocation(id), http), null)

    private fun fetchServers(loc: ProviderLocation, http: HttpClient): List<Entry> {
        val tech = tech(loc)
        val params = buildList {
            add("filters[servers_technologies][identifier]" to tech)
            loc.group?.let { add("filters[servers_groups][identifier]" to it) }
            add("limit" to "20000")
            listOf(
                "name", "hostname", "station", "load", "locations.country.code",
                "locations.country.city.name", "technologies.identifier", "technologies.metadata",
            ).forEach { add("fields[servers.$it]" to null) }
        }
        val query = params.joinToString("&") { (k, v) ->
            http.enc(k) + (v?.let { "=" + http.enc(it) } ?: "")
        }
        val body = get("/servers?$query", null, http)
        return parseServers(body, tech == "wireguard_udp")
    }

    private fun get(path: String, token: String?, http: HttpClient): String {
        val headers = if (token == null) emptyMap() else mapOf(
            "Authorization" to "Basic " + Base64.getEncoder().encodeToString("token:$token".toByteArray()),
        )
        val reply = http.request(HttpRequest("GET", BASE + path, headers))
        if (reply.code == 200) {
            if (reply.body.toByteArray().size > API_LIST_LIMIT) throw IOException("Response too large")
            return reply.body
        }
        if (reply.code == 401 && token != null) throw HttpClient.Refused("NordVPN rejected the token. Sign in again.")
        throw ProviderStatus(reply.code, "NordVPN API ${reply.code}")
    }

    internal data class Entry(
        val name: String,
        val hostname: String,
        val ip: String,
        val key: String,
        val load: Int,
        val city: String,
        val country: String,
    )

    private fun parseServers(body: String, needKey: Boolean): List<Entry> =
        httpParsed {
            json.parseToJsonElement(body).jsonArray.mapNotNull { element ->
                val o = element.jsonObject
                val techs = (o["technologies"] as? JsonArray)?.map { it.jsonObject }.orEmpty()
                val key = techs.firstOrNull { it["identifier"]?.jsonPrimitive?.content == "wireguard_udp" }
                    ?.get("metadata")?.jsonArray?.map { it.jsonObject }
                    ?.firstOrNull { it["name"]?.jsonPrimitive?.content == "public_key" }
                    ?.get("value")?.jsonPrimitive?.content
                    ?: if (needKey) return@mapNotNull null else ""
                if (needKey && !validWgKey(key)) return@mapNotNull null
                val ip = o["station"]?.jsonPrimitive?.content?.takeIf(Addr::server) ?: return@mapNotNull null
                val where = ((o["locations"] as? JsonArray)?.firstOrNull() as? JsonObject)
                    ?.get("country")?.jsonObject
                val city = where?.get("city")?.jsonObject?.get("name")?.jsonPrimitive?.content.orEmpty()
                Entry(
                    name = o["name"]?.jsonPrimitive?.content ?: return@mapNotNull null,
                    hostname = o["hostname"]?.jsonPrimitive?.content ?: return@mapNotNull null,
                    ip = ip,
                    key = key,
                    load = o["load"]?.jsonPrimitive?.int ?: -1,
                    city = city,
                    country = where?.get("code")?.jsonPrimitive?.content.orEmpty(),
                )
            }
        }

    private fun <T> httpParsed(block: () -> T): T = try {
        block()
    } catch (e: kotlinx.serialization.SerializationException) {
        throw ProviderFail("Unexpected reply from NordVPN. Try again later")
    }

    fun tech(loc: ProviderLocation): String {
        val requested = loc.protocol?.takeIf { p -> p.isNotEmpty() && p.all { it in 'a'..'z' || it in '0'..'9' || it == '_' } }
        return when {
            loc.group == "legacy_double_vpn" -> "openvpn_udp"
            loc.group == "legacy_onion_over_vpn" -> "openvpn_udp"
            requested == "legacy_double_vpn" || requested == "legacy_onion_over_vpn" -> "openvpn_udp"
            requested?.startsWith("openvpn") == true -> requested
            requested != null -> requested
            else -> "wireguard_udp"
        }
    }

    override fun connect(loc: ProviderLocation, account: String, http: HttpClient, options: (String) -> String?): ProviderLink {
        val a = account(account)
        val effective = loc.copy(
            protocol = loc.protocol?.takeIf { it in openVpnOnly }?.let { null },
            group = loc.group ?: loc.protocol?.takeIf { it in openVpnOnly },
        )
        val tech = tech(effective)
        val server = loc.pinned?.let { pin ->
            val fresh = runCatching { fetchServers(effective, http) }.getOrNull() ?: return@let pin
            val found = fresh.firstOrNull { it.hostname == pin.host }
                ?: throw ProviderNoLongerOffered(pin)
            server(found)
        } ?: fetchServers(effective, http)
            .sortedWith(compareBy({ it.load }, { it.name }))
            .firstOrNull()?.let(::server)
            ?: throw IOException("No NordVPN server for ${effective.label}")
        Addr.usable(server)
        if (tech == "wireguard_udp") {
            val peer = WgPeer(
                name = server.name,
                privateKey = a.key,
                address = listOf("10.5.0.2/32"),
                publicKey = server.publicKey,
                endpoint = "${server.ip}:51820",
                allowedIps = listOf("0.0.0.0/0"),
            )
            return WgProviderLink(server, peer)
        }
        val (user, pass) = if (a.user.isNotEmpty()) a.user to a.pass else {
            val c = credentials(a.token, http)
            c.second to c.third
        }
        require(server.host.matches(Regex("[a-z0-9-]+\\.nordvpn\\.com"))) { "Unexpected server name" }
        val proto = tech.removePrefix("openvpn_")
        val text = http.get("https://downloads.nordcdn.com/configs/files/ovpn_$proto/servers/${server.host}.$proto.ovpn")
        return OvpnProviderLink(server, Manual.parseOvpn(withLegacyCiphers(text), server.name, user, pass))
    }

    private fun server(e: Entry) = ProviderServer(e.name, e.hostname, e.ip, e.key, e.load, e.city, e.country)

    override fun servers(loc: ProviderLocation, account: String, http: HttpClient, limit: Int): List<ProviderServer> =
        fetchServers(loc, http)
            .sortedWith(compareBy({ it.load }, { it.name }))
            .take(limit)
            .map(::server)

    internal fun countries(entries: List<Entry>, loc: ProviderLocation? = null): List<ProviderCountry> {
        val groups = entries.groupBy { it.country.uppercase() }
        return groups.map { (code, rows) ->
            val cities = rows.groupBy { it.city }.map { (city, list) ->
                ProviderCity(stableId(city), city, city, list.sortedWith(compareBy({ it.load }, { it.name })).map(::server))
            }.sortedBy { it.name }
            ProviderCountry(
                id = stableId(code),
                name = countryName(code),
                code = code,
                serverCount = rows.size,
                cities = cities,
            )
        }.sortedBy { it.name }
    }

    internal fun withLegacyCiphers(profile: String): String = profile +
        "\ndata-ciphers AES-256-GCM:AES-128-GCM:CHACHA20-POLY1305:AES-256-CBC\n" +
        "data-ciphers-fallback AES-256-CBC\n"
}
