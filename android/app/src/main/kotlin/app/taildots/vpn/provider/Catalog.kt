package app.taildots.vpn.provider

import java.util.Locale
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// Derived from Unbraid Catalog and qdm12 gluetun servers, GPL-3.0-or-later and MIT.

object Catalog {
    private const val BASE = "https://raw.githubusercontent.com/qdm12/gluetun-servers/main/pkg/servers/"

    @Serializable
    data class Entry(
        val vpn: String = "",
        val country: String? = null,
        val region: String? = null,
        val city: String? = null,
        @SerialName("server_name") val serverName: String? = null,
        val hostname: String = "",
        val wgpubkey: String? = null,
        val ips: List<String> = emptyList(),
        val udp: Boolean = false,
        val tcp: Boolean = false,
        val free: Boolean = false,
        val load: Int = -1,
        val warning: String? = null,
    ) {
        val place: String get() = country ?: region.orEmpty()
        val ipv4: String? get() = ips.firstOrNull { '.' in it }
    }

    @Serializable
    private data class File(val timestamp: Long = 0, val servers: List<Entry> = emptyList())

    fun fetch(http: HttpClient, name: String, vpn: String): List<Entry> {
        val body = http.get(BASE + http.enc(name) + ".json")
        return http.parsed("the server catalogue") {
            parse(body, vpn)
        }
    }

    fun parse(body: String, vpn: String): List<Entry> {
        val file = kotlinx.serialization.json.Json { ignoreUnknownKeys = true; explicitNulls = false }
            .decodeFromString(File.serializer(), body)
        return file.servers
            .map { entry -> entry.copy(ips = entry.ips.filter(Addr::server)) }
            .filter { entry ->
                entry.vpn == vpn && entry.ipv4 != null && entry.place.isNotEmpty() &&
                    (vpn != "wireguard" || !entry.wgpubkey.isNullOrEmpty())
            }
    }

    fun countries(entries: List<Entry>): List<ProviderCountry> =
        entries.groupBy { it.place }.entries.sortedBy { it.key }.map { (place, list) ->
            val cities = list.mapNotNull { it.city }.distinct().sorted()
            ProviderCountry(
                id = stableId(place),
                name = place,
                code = code(place),
                serverCount = list.size,
                cities = cities.map { city -> ProviderCity(stableId(city), city, city, serversFor(list, city)) },
            )
        }

    private fun serversFor(entries: List<Entry>, city: String): List<ProviderServer> =
        entries.filter { it.city == city }.map { server(it) }

    fun pick(entries: List<Entry>, loc: ProviderLocation): List<Entry> = entries
        .filter { e ->
            loc.country?.let { it == e.place }
                ?: loc.countryCode?.let { it == code(e.place) }
                ?: true
        }
        .filter { loc.region == null || it.city == loc.region }
        .shuffled()
        .sortedWith(compareBy({ it.warning != null }, { if (it.load < 0) Int.MAX_VALUE else it.load }))

    private fun norm(name: String): String = name.lowercase(Locale.US)
        .replace(" & ", " and ")
        .replace("ô", "o")
        .substringBefore(" (")
        .substringBefore(", ")
        .removeSuffix(" sar china")
        .removeSuffix(" darussalam")
        .removePrefix("the ")
        .trim()

    private val codes: Map<String, String> by lazy {
        Locale.getISOCountries().associateBy { code ->
            @Suppress("DEPRECATION")
            norm(Locale("", code).getDisplayCountry(Locale.ENGLISH))
        }
    }

    private val aliases = mapOf(
        "usa" to "US", "united states of america" to "US", "uk" to "GB", "great britain" to "GB",
        "south korea" to "KR", "turkey" to "TR", "czech republic" to "CZ", "macau" to "MO",
        "macedonia" to "MK", "ivory coast" to "CI", "russia" to "RU", "vietnam" to "VN",
        "uae" to "AE", "bosnia" to "BA", "cape verde" to "CV", "eswatini" to "SZ",
        "democratic republic of the congo" to "CD", "dr congo" to "CD", "republic of the congo" to "CG",
        "cote d'ivoire" to "CI", "palestine" to "PS", "brunei" to "BN", "marocco" to "MA",
        "north korea" to "KP", "syria" to "SY", "iran" to "IR", "laos" to "LA",
    )

    fun code(country: String): String = norm(country).let { n -> codes[n] ?: aliases[n] } ?: ".."

    fun server(entry: Entry, name: String = entry.serverName ?: entry.hostname.substringBefore('.')): ProviderServer =
        ProviderServer(
            name = name,
            host = entry.hostname,
            ip = entry.ipv4!!,
            publicKey = entry.wgpubkey.orEmpty(),
            load = entry.load,
            city = entry.city.orEmpty(),
            country = code(entry.place),
        )
}
