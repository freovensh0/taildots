package app.taildots.vpn

import kotlinx.serialization.Serializable

/** Global DNS filter and the scopes it applies to. */
@Serializable
data class VpnFilter(
    val id: String? = null,
    val value: String = "",
    val routes: Boolean = false,
    val direct: Boolean = false,
    val directApps: Boolean = false,
    val apps: Map<String, Boolean> = emptyMap(),
) {
    fun through(pkg: String): Boolean = server() != null && (apps[pkg] ?: directApps)

    fun server(): FilterDns? = when (id) {
        null -> null
        Filters.OWN -> Filters.own(value)
        "nextdns" -> value.trim().takeIf { it.matches(Regex("[A-Za-z0-9]{1,32}")) }?.let { p ->
            Filters.get(id)?.copy(path = "/$p", privateDns = "$p.dns.nextdns.io")
        }
        else -> Filters.get(id)
    }

    val applied: Boolean
        get() = server() != null && (routes || direct || directApps || apps.values.any { it })
}

data class FilterDns(
    val id: String,
    val name: String,
    val blocks: String,
    val ip: String,
    val tls: String?,
    val path: String? = "/dns-query",
    val port: Int = if (path != null) 443 else if (tls != null) 853 else 53,
    val privateDns: String? = tls,
    val plain: Boolean = tls == null && path == null,
)

object Filters {
    const val OWN = "own"
    private val IPV4 = Regex("(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)(\\.(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)){3}")
    private val HOST = Regex("(?=.{1,253}$)[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?)+")
    private val NEXTDNS = Regex("[A-Za-z0-9]{1,32}")

    val all = listOf(
        FilterDns("adguard", "AdGuard DNS", "Ads and trackers", "94.140.14.14", "dns.adguard-dns.com"),
        FilterDns("adguard-family", "AdGuard DNS Family", "Ads, trackers and adult sites", "94.140.14.15", "family.adguard-dns.com"),
        FilterDns("cloudflare-security", "Cloudflare 1.1.1.2", "Malware", "1.1.1.2", "security.cloudflare-dns.com"),
        FilterDns("cloudflare-family", "Cloudflare 1.1.1.3", "Malware and adult sites", "1.1.1.3", "family.cloudflare-dns.com"),
        FilterDns("nextdns", "NextDNS", "What your NextDNS profile blocks", "45.90.28.0", "dns.nextdns.io", privateDns = null),
        FilterDns("quad9", "Quad9", "Malware", "9.9.9.9", "dns.quad9.net"),
    )

    fun get(id: String?): FilterDns? = all.firstOrNull { it.id == id }

    fun validNextDns(value: String): Boolean = value.trim().matches(NEXTDNS)

    fun own(text: String): FilterDns? {
        val t = text.trim()
        if (IPV4.matches(t)) return FilterDns(OWN, t, "", t, null, null, 53, null, plain = true)
        val m = Regex("(https|tls)://([A-Za-z0-9.-]+)(?::(\\d{1,5}))?(/(?:[A-Za-z0-9._~!$&'()*+,;=:@/-]|%[0-9A-Fa-f]{2})*)?").matchEntire(t) ?: return null
        val (scheme, rawHost, portText, path) = m.destructured
        val host = rawHost.lowercase().trimEnd('.')
        if (!IPV4.matches(host) && !HOST.matches(host)) return null
        val port = portText.ifEmpty { null }?.toInt()?.takeIf { it in 1..65535 } ?: if (portText.isNotEmpty()) return null else if (scheme == "https") 443 else 853
        val https = scheme == "https"
        if (!https && path.isNotEmpty()) return null
        return FilterDns(OWN, t, "", host, host.takeUnless { IPV4.matches(it) && https }, if (https) path.ifEmpty { "/dns-query" } else null, port, host.takeIf { !https && !IPV4.matches(it) })
    }

    fun byName(d: FilterDns): Boolean = !IPV4.matches(d.ip)
}
