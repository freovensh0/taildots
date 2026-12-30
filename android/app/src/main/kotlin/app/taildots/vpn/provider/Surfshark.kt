package app.taildots.vpn.provider

import java.io.IOException
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer

// Derived from Unbraid Surfshark, GPL-3.0-or-later.

object Surfshark : KeyProvider() {
    @Serializable
    internal class Cluster(
        val country: String = "",
        val region: String? = null,
        val location: String? = null,
        val connectionName: String = "",
        val pubKey: String? = null,
        val load: Int? = null,
    )

    private const val API = "https://api.surfshark.com/v4/server/clusters/generic"
    private val STATIC_IP = Regex("-st\\d+\\.")
    private val KEY = Regex("[A-Za-z0-9+/]{42}[AEIMQUYcgkosw048]=")
    private val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true; explicitNulls = false }

    override val id = "surfshark"
    override val name = "Surfshark"
    override val hasLoad = true
    override val oneKey = true
    override val fields = listOf(
        ProviderField("key", "WireGuard key or .conf", hint = "Paste the whole file, or the private key", file = true, qr = false),
    )
    override val help = "Sign in at my.surfshark.com → VPN → Manual setup → Desktop or mobile → WireGuard → \"I don't have a key pair\" → name it → Generate a new key pair. The private key is shown only once, so also pick any location and Download the .conf, then paste that whole file here (it carries your private key and address). The same key works on every Surfshark location."
    override val listSource = "surfshark"

    override val defaultAddress = listOf("10.14.0.2/16")
    override val defaultDns = listOf("162.252.172.57", "149.154.159.92")
    override val defaultPort = 51820
    override val defaultMtu = 1280

    override fun trustsKey(key: String, a: KeyAccount): Boolean = key == a.publicKey ||
        runCatching { parse(live(emptyMap()), emptyMap()) }.getOrNull()?.any { it.wgpubkey == key } == true

    internal var live: (Map<String, String>) -> String = { headers -> throw IOException("Surfshark API unavailable") }

    override fun countries(account: String, http: HttpClient): List<ProviderCountry> =
        Catalog.countries(entries(keyAccount(account), http))

    override fun entries(a: KeyAccount, http: HttpClient): List<Catalog.Entry> =
        try {
            val body = http.get(API)
            parse(body, a.addresses(http)).ifEmpty { throw IOException("Surfshark's server list can't be reached right now") }
        } catch (e: IOException) {
            throw IOException("Surfshark's server list can't be reached right now")
        }

    private fun KeyAccount.addresses(http: HttpClient): Map<String, List<String>> =
        runCatching {
            Catalog.fetch(http, "surfshark", "wireguard").filterNot { STATIC_IP.containsMatchIn(it.hostname) }
                .associate { it.hostname to it.ips.filter { ip -> Addr.server(ip) } }
                .filterValues { it.isNotEmpty() }
        }.getOrDefault(emptyMap())

    internal fun parse(body: String, addresses: Map<String, List<String>>): List<Catalog.Entry> {
        val clusters = try {
            json.decodeFromString(ListSerializer(Cluster.serializer()), body)
        } catch (e: kotlinx.serialization.SerializationException) {
            throw ProviderFail("Unexpected reply from Surfshark. Try again later")
        }
        return clusters
            .filter { it.country.isNotBlank() && it.connectionName.isNotBlank() && it.pubKey != null && KEY.matches(it.pubKey) }
            .map { c ->
                Catalog.Entry(
                    "wireguard", c.country, c.region, c.location?.takeIf(String::isNotBlank),
                    hostname = c.connectionName, wgpubkey = c.pubKey,
                    ips = addresses[c.connectionName].orEmpty(),
                    load = c.load?.coerceIn(0, 100) ?: -1,
                )
            }
    }

    override fun usable(all: List<Catalog.Entry>, loc: ProviderLocation, http: HttpClient): List<Catalog.Entry> {
        val picked = Catalog.pick(all, loc)
        if (all.any { it.ipv4 != null }) return picked
        val addresses = runCatching {
            Catalog.fetch(http, "surfshark", "wireguard").filterNot { STATIC_IP.containsMatchIn(it.hostname) }
                .associate { it.hostname to it.ips.filter { ip -> Addr.server(ip) } }
        }.getOrDefault(emptyMap())
        return picked.mapNotNull { e -> addresses[e.hostname]?.let { e.copy(ips = it) } }
    }

    override fun servers(loc: ProviderLocation, account: String, http: HttpClient, limit: Int): List<ProviderServer> =
        Catalog.pick(entries(keyAccount(account), http), loc).take(limit).map { Catalog.server(it) }
}
