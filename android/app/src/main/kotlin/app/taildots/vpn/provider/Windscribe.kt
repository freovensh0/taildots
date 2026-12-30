package app.taildots.vpn.provider

import app.taildots.vpn.WgConf
import app.taildots.vpn.WgPeer
import app.taildots.vpn.validWgKey
import java.io.IOException
import kotlin.random.Random
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// Derived from Unbraid Windscribe, GPL-3.0-or-later.

object Windscribe : Provider {
    @Serializable
    internal data class Account(
        val privateKey: String,
        val address: List<String>,
        val presharedKey: String,
        val dns: List<String> = emptyList(),
        val mtu: Int = 1420,
        val port: Int = DEFAULT_PORT,
    )

    @Serializable
    internal data class Node(val hostname: String = "", val ip3: String = "", val health: Int = 0)

    @Serializable
    internal data class Group(
        val city: String = "",
        @SerialName("wg_pubkey") val publicKey: String = "",
        val nodes: List<Node> = emptyList(),
        @SerialName("wg_endpoint") val wgEndpoint: String = "",
    )

    @Serializable
    internal data class Region(
        val name: String = "",
        @SerialName("country_code") val code: String = "",
        val status: Int = 1,
        val groups: List<Group> = emptyList(),
    )

    @Serializable
    internal data class ServerList(val data: List<Region> = emptyList())

    internal class Row(val region: String, val code: String, val city: String, val node: Node, val publicKey: String)

    private const val LIST = "https://assets.windscribe.com/serverlist/mob-v2/1/"
    private const val DEFAULT_PORT = 1194
    private val PORTS = setOf(53, 80, 123, 443, 1194, 65142)
    private val IPV4 = Regex("(\\d{1,3}\\.){3}\\d{1,3}")
    private val HOST = Regex("[A-Za-z0-9-]+(\\.[A-Za-z0-9-]+)+")
    private val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true; explicitNulls = false }

    override val id = "windscribe"
    override val name = "Windscribe"
    override val fields = listOf(ProviderField("config", "WireGuard config", hint = "Paste the whole file", file = true))
    override val help = "A paid plan is needed. Sign in at windscribe.com, open My Account, Config Generator, WireGuard tab, pick any location and a port (443 if unsure), keep \"Generate new keypair\", then Download Config. Open the file in a text editor and paste all of it here. The key works for every location your plan covers. Build-a-Plan accounts can only connect to the locations they paid for. Static IP configs are tied to one server: import those under \"Your own servers\" instead."

    @Volatile internal var nodeHosts: () -> Set<String>? = { null }

    internal fun hosts(l: ServerList): Set<String> = l.data.flatMap { r ->
        r.groups.flatMap { g -> g.nodes.map { it.hostname } + g.wgEndpoint }
    }.filter { it.isNotBlank() }.mapTo(HashSet()) { it.lowercase() }

    private fun isStatic(endpoint: String): Boolean {
        val host = endpoint.substringBeforeLast(':')
        return IPV4.matches(host) || !HOST.matches(host) || "static" in host.lowercase() || nodeHosts()?.let { host.lowercase() !in it } == true
    }

    override fun signIn(input: Map<String, String>, http: HttpClient, now: Long): String {
        val p = WgConf.parse(input["config"].orEmpty().trim(), name)
        require(!isStatic(p.endpoint)) { "This looks like a Static IP config, which is tied to one server. Import it under \"Your own servers\" instead." }
        val psk = requireNotNull(p.presharedKey) { "This config has no PresharedKey. Generate a WireGuard config at windscribe.com and paste that" }
        val port = p.endpoint.substringAfterLast(':').toIntOrNull()?.takeIf { it in PORTS } ?: DEFAULT_PORT
        return json.encodeToString(Account.serializer(), Account(p.privateKey, p.address, psk, p.dns, p.mtu, port))
    }

    internal fun account(blob: String): Account = try {
        json.decodeFromString(Account.serializer(), blob)
    } catch (e: kotlinx.serialization.SerializationException) {
        throw ProviderFail("Unexpected reply from Windscribe. Try again later")
    }

    override fun countries(account: String, http: HttpClient): List<ProviderCountry> = countries(fetch(http))

    override fun connect(loc: ProviderLocation, account: String, http: HttpClient, options: (String) -> String?): ProviderLink {
        val a = account(account)
        val entries = if (loc.pinned == null) fetch(http) else runCatching { fetch(http) }.getOrNull()
        return link(entries, loc, a)
    }

    override fun servers(loc: ProviderLocation, account: String, http: HttpClient, limit: Int): List<ProviderServer> =
        fetch(http).match(loc).sortedWith(compareBy<Row> { it.node.health }.thenBy { it.node.hostname }).take(limit).map(::server)

    private fun fetch(http: HttpClient) = rows(parse(http.get(LIST + nowSeconds()), http), http)

    private fun nowSeconds(): Long = System.currentTimeMillis() / 1000

    internal fun parse(body: String, http: HttpClient): ServerList = try {
        json.decodeFromString(ServerList.serializer(), body)
    } catch (e: kotlinx.serialization.SerializationException) {
        throw ProviderFail("Unexpected reply from Windscribe. Try again later")
    }

    internal fun rows(l: ServerList, http: HttpClient): List<Row> = l.data.filter { it.status == 1 && it.name.isNotBlank() }.flatMap { r ->
        r.groups.filter { validWgKey(it.publicKey) && it.city.isNotBlank() }.flatMap { g ->
            g.nodes.filter { Addr.server(it.ip3) && it.hostname.isNotBlank() }.map { Row(r.name, r.code.uppercase(), g.city, it, g.publicKey) }
        }
    }

    internal fun countries(rows: List<Row>): List<ProviderCountry> = rows.groupBy { it.region }.entries.sortedBy { it.key }.map { (region, rs) ->
        val cities = rs.map { it.city }.distinct().sorted()
        ProviderCountry(
            stableId(region), region, rs.first().code, rs.size,
            cities.map { c -> ProviderCity(stableId(c), c, c, rs.filter { it.city == c }.map(::server)) },
        )
    }

    internal fun List<Row>.match(loc: ProviderLocation) = filter { r ->
        (loc.country == null && loc.countryCode == null || (loc.country?.let { r.region == it } ?: r.code.equals(loc.countryCode, true))) &&
            (loc.region == null || r.city == loc.region)
    }

    internal fun link(rows: List<Row>?, loc: ProviderLocation, a: Account, rnd: Random = Random): WgProviderLink {
        val pinned = loc.pinned
        val sv = if (rows == null) {
            pinned?.let { Addr.usable(it) } ?: throw Addr.unexpected("Windscribe")
        } else if (pinned != null) {
            rows.firstOrNull { it.node.hostname == pinned.host }?.let(::server) ?: throw ProviderNoLongerOffered(pinned)
        } else {
            val rs = rows.match(loc)
            if (rs.isEmpty()) throw IOException("No Windscribe server for ${loc.label}")
            server(rs.shuffled(rnd).minBy { it.node.health })
        }
        Addr.usable(sv)
        return WgProviderLink(
            sv,
            WgPeer(
                name = sv.name, privateKey = a.privateKey, address = a.address, publicKey = sv.publicKey,
                presharedKey = a.presharedKey, endpoint = "${sv.ip}:${a.port}", allowedIps = listOf("0.0.0.0/0"),
                dns = a.dns, mtu = a.mtu,
            ),
        )
    }

    private fun server(r: Row) =
        ProviderServer(r.node.hostname.substringBefore('.'), r.node.hostname, r.node.ip3, r.publicKey, r.node.health, r.city, r.code)
}
