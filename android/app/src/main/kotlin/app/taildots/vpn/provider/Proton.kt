package app.taildots.vpn.provider

import app.taildots.vpn.WgConf
import app.taildots.vpn.WgPeer
import app.taildots.vpn.validWgKey
import java.io.IOException
import java.util.Locale
import kotlinx.serialization.Serializable

// Derived from Unbraid Proton, GPL-3.0-or-later.

internal const val PROTON_CATALOGUE = "protonCatalogue"
internal const val PROTON_DIRECT = "protonDirect"
internal const val PROTON_CONFIGURED = "protonConfigured"

open class ProtonVpn(private val free: Boolean) : KeyProvider() {
    override val id = if (free) "proton-free" else "proton"
    override val name = if (free) "Proton VPN Free" else "Proton VPN"
    override val fields = listOf(ProviderField("key", "WireGuard config", hint = "Paste the whole downloaded .conf file", file = true))
    override val help = "At account.protonvpn.com, open Downloads, WireGuard configuration. Select the server you want and download its .conf file. Paste or open the whole file. This account uses the server in that file. For extra servers, import their configs under Your own servers."
    internal val reimport = "Sign out of $name in Settings, then sign in with the whole WireGuard .conf downloaded from Proton for this server"
    override val blockingNote = if (free) "None on the Free plan. Use taildots's Protection filter instead"
        else "NetShield is chosen when you make a config at Proton. Or use taildots's Protection filter instead"
    override fun limit(account: String) = ProviderLimit("connection", perTunnel = true, value = if (free) 1 else 10)
    override val configFacts = listOf("VPN Accelerator", "NetShield", "Moderate NAT", "NAT-PMP (Port Forwarding)")
    override fun fact(key: String, value: String): String = when (key) {
        "NetShield" -> "NetShield " + when (value) { "0" -> "off"; "1" -> "malware"; "2" -> "malware, ads and trackers"; else -> value }
        "NAT-PMP (Port Forwarding)" -> "Port forwarding $value"
        else -> "$key $value"
    }
    override val blockingUrl = "https://account.protonvpn.com/downloads"
    override val defaultAddress = listOf("10.2.0.2/32")
    override val defaultDns = listOf("10.2.0.1")
    override val defaultPort = 51820
    override val listSource = if (free) "protonvpn-free" else "protonvpn"

    override fun signIn(input: Map<String, String>, http: HttpClient, now: Long): String {
        val text = input["key"].orEmpty().trim()
        val catalogue = input[PROTON_CATALOGUE] == "true"
        require(catalogue || '[' in text) { "Choose the whole WireGuard .conf from Proton. It contains the server's public key and endpoint." }
        val blob = super.signIn(input, http, now).let { keyJson.encodeToString(KeyAccount.serializer(), keyAccount(it)) }
        return if (catalogue) withCatalogue(blob, true) else blob
    }

    internal fun usesCatalogue(blob: String) = runCatching { keyAccount(blob).protonCatalogue }.getOrDefault(false)

    internal fun withCatalogue(blob: String, on: Boolean): String {
        val a = keyAccount(blob)
        return keyJson.encodeToString(KeyAccount.serializer(), a.copy(protonCatalogue = on))
    }

    internal fun withDirect(blob: String, catalogue: String?): String {
        val a = keyAccount(blob)
        return keyJson.encodeToString(KeyAccount.serializer(), a.copy(protonDirect = catalogue))
    }

    internal fun sameWireGuardAccount(before: String, after: String): Boolean = runCatching {
        val a = keyAccount(before); val b = keyAccount(after)
        a.copy(protonDirect = null, protonCatalogue = false) == b.copy(protonDirect = null, protonCatalogue = false)
    }.getOrDefault(false)

    override fun fromConf(text: String, p: WgPeer, now: Long): KeyAccount {
        val ip = p.endpoint.substringBeforeLast(':')
        require(Addr.server(ip)) {
            "This Proton account needs a public IPv4 endpoint. For a hostname or IPv6 endpoint, import the config under Your own servers."
        }
        val peerSection = text.lineSequence().dropWhile { !it.substringBefore('#').trim().equals("[Peer]", true) }.drop(1)
            .takeWhile { !it.trimStart().startsWith('[') }
        val label = peerSection.mapNotNull { peerName.matchEntire(it.trim())?.groupValues?.get(1) }.distinct().singleOrNull()
        return super.fromConf(text, p, now).copy(configIp = ip, configName = label)
    }

    private val peerName = Regex("#\\s*([A-Z]{2}(?:-[A-Z0-9]+)*#[0-9]+(?:-TOR)?)")

    private fun key(a: KeyAccount) = a.publicKey?.takeIf(::validWgKey) ?: throw ProviderUnsupported(reimport)

    override fun entries(a: KeyAccount, http: HttpClient): List<Catalog.Entry> =
        filtered(Catalog.fetch(http, "protonvpn", "wireguard"))

    internal fun filtered(all: List<Catalog.Entry>) = all.filter { e ->
        val n = e.serverName.orEmpty()
        (e.free || !free) && standard(n)
    }

    private fun standard(name: String) = !secureCore.containsMatchIn(name) && !name.endsWith("-TOR")
    private val secureCore = Regex("^(CH|IS|SE)-[A-Z]{2}#")

    private fun configured(a: KeyAccount): ProviderServer? = a.configIp?.let { ip ->
        val label = a.configName
        val prefix = label?.substringBefore('#')?.substringAfterLast('-')?.takeIf { secureCore.containsMatchIn(label) }
            ?: label?.take(2).orEmpty()
        ProviderServer(label ?: "Configured server", ip, ip, key(a), -1, country = if (prefix == "UK") "GB" else prefix)
    }

    override fun countries(account: String, http: HttpClient): List<ProviderCountry> {
        val a = keyAccount(account)
        return if (a.protonCatalogue) Catalog.countries(listed(entries(a, http), http)) else configCountries(a)
    }

    internal fun configCountries(a: KeyAccount): List<ProviderCountry> {
        key(a)
        val country = configured(a)?.country?.takeIf { it.isNotEmpty() } ?: return emptyList()
        val place = countryName(country)
        return listOf(ProviderCountry(stableId(place), place, country, 1))
    }

    private fun countryName(code: String) = Locale.Builder().setRegion(code).build().getDisplayCountry(Locale.ENGLISH)

    private fun matches(loc: ProviderLocation, s: ProviderServer?): Boolean {
        val country = s?.country.orEmpty()
        val place = if (country.isEmpty()) "" else countryName(country)
        return (loc.countryCode == null || country.isNotEmpty() && loc.countryCode == country) &&
            (loc.country == null || country.isNotEmpty() && (loc.country == place || Catalog.code(loc.country) == country)) &&
            (loc.countryId == null || country.isNotEmpty() && loc.countryId == stableId(loc.country ?: place)) &&
            loc.city == null && loc.cityId == null && loc.region == null && loc.group == null
    }

    private fun samePin(pin: ProviderServer, server: ProviderServer): Boolean {
        if (pin.name != server.name || pin.ip.isNotEmpty() && pin.ip != server.ip ||
            pin.publicKey.isNotEmpty() && pin.publicKey != server.publicKey
        ) return false
        return pin.host == server.host || server.host == server.ip && server.name != "Configured server"
    }

    private fun catalogueRoute(loc: ProviderLocation, a: KeyAccount): Boolean {
        if (!a.protonCatalogue || loc.group == PROTON_DIRECT) return false
        val original = configured(a)
        return loc.group == PROTON_CATALOGUE || !matches(loc, original) || a.publicKey == null ||
            loc.pinned?.let { original == null || !samePin(it, original) } == true
    }

    private fun listed(all: List<Catalog.Entry>, http: HttpClient) = filtered(all).filter { row ->
        !row.serverName.isNullOrBlank() && row.hostname.isNotBlank() && row.ipv4?.let(Addr::server) == true &&
            row.wgpubkey?.let(::validWgKey) == true && (!free || "-FREE#" in row.serverName)
    }

    private fun catalogueMatches(loc: ProviderLocation, s: ProviderServer): Boolean {
        val place = loc.country ?: s.country.takeIf { it.length == 2 && it.all(Char::isLetter) }?.let(::countryName)
        return (loc.group == null || loc.group == PROTON_CATALOGUE || loc.group == PROTON_DIRECT) &&
            (loc.countryCode == null || loc.countryCode == s.country) &&
            (loc.country == null || Catalog.code(loc.country) == s.country) &&
            (loc.countryId == null || place?.let(::stableId) == loc.countryId) &&
            (loc.city == null || loc.city == s.city) && (loc.region == null || loc.region == s.city) &&
            (loc.cityId == null || loc.cityId == stableId(s.city))
    }

    private fun candidates(loc: ProviderLocation, all: List<Catalog.Entry>, http: HttpClient) =
        Catalog.pick(listed(all, http), loc).map { Catalog.server(it) }.filter { catalogueMatches(loc, it) }

    private fun sameCataloguePin(pin: ProviderServer, server: ProviderServer) =
        pin.host == server.host && pin.name == server.name && pin.publicKey == server.publicKey

    private fun catalogueLink(loc: ProviderLocation, a: KeyAccount, entries: () -> List<Catalog.Entry>, http: HttpClient): WgProviderLink {
        val pin = loc.pinned
        if (pin != null && !validWgKey(pin.publicKey)) throw ProviderUnsupported("Pick this $name server again to check its identity.")
        val servers = candidates(loc, entries(), http)
        val server = if (pin == null) servers.firstOrNull() else {
            val named = servers.filter { it.name == pin.name && it.host == pin.host }
            if (named.isEmpty()) throw ProviderNoLongerOffered(pin)
            if (named.any { !sameCataloguePin(pin, it) }) throw ProviderUnsupported("This $name server's key changed. Pick the server again to accept its new key.")
            named.first()
        } ?: throw ProviderUnsupported("No $name server for ${loc.label}.")
        return peer(server, a)
    }

    private fun verifiedLink(s: ProviderServer, a: KeyAccount): WgProviderLink {
        val trusted = key(a)
        if (s.publicKey != trusted || configured(a)?.let { it != s } == true) throw ProviderUnsupported(reimport)
        return peer(s, a)
    }

    private fun peer(s: ProviderServer, a: KeyAccount): WgProviderLink {
        Addr.usable(s)
        return WgProviderLink(
            s,
            WgPeer(
                s.name, a.privateKey, a.address, s.publicKey, presharedKey = a.presharedKey,
                endpoint = "${s.ip}:${a.port}", allowedIps = listOf("0.0.0.0/0"), dns = a.dns, mtu = a.mtu,
            ),
        )
    }

    override fun connect(loc: ProviderLocation, account: String, http: HttpClient, options: (String) -> String?): ProviderLink {
        val a = keyAccount(account)
        if (catalogueRoute(loc, a)) return catalogueLink(loc, a, { entries(a, http) }, http)
        if (loc.group == PROTON_CATALOGUE) throw ProviderUnsupported("The third-party $name list is off. Choose Configured server or turn the list back on.")
        val trusted = key(a)
        val pin = loc.pinned
        val original = configured(a)
        if (matches(loc, original)) {
            if (original != null && (pin == null || samePin(pin, original))) return verifiedLink(original, a)
            if (original == null && pin != null && pin.publicKey == trusted && Addr.server(pin.ip)) return verifiedLink(pin, a)
        }
        if (original == null && !matches(loc, null)) {
            throw ProviderUnsupported("This older $name config has no saved location. Re-import the .conf in Settings: it must name this route's country, or choose Configured server.")
        }
        throw ProviderUnsupported("This $name config cannot verify ${loc.label}. Choose Configured server, or sign in again with an .conf that names the country.")
    }

    override fun servers(loc: ProviderLocation, account: String, http: HttpClient, limit: Int): List<ProviderServer> {
        val a = keyAccount(account)
        if (catalogueRoute(loc, a)) return candidates(loc, entries(a, http), http).take(limit)
        if (loc.group == PROTON_CATALOGUE) return emptyList()
        key(a)
        return listOfNotNull(configured(a)?.takeIf { matches(loc, it) }).take(limit)
    }

    override fun trusts(link: ProviderLink, account: String): Boolean = runCatching {
        val a = keyAccount(account)
        link is WgProviderLink && (a.protonCatalogue && cataloguePeer(link, a) || verifiedLink(link.server, a) == link)
    }.getOrDefault(false)

    private fun cataloguePeer(link: WgProviderLink, a: KeyAccount): Boolean = link.server.let { s ->
        standard(s.name) && (!free || "-FREE#" in s.name) && validWgKey(s.publicKey) && peer(s, a) == link
    }

    override fun options(account: String, http: HttpClient): List<ProviderOpt> = listOf(
        ProviderOpt(
            THIRD_PARTY_OPT,
            "Third-party server list",
            "Uses the gluetun server list to reach Proton servers outside the configuration file. Off by default; warns before enabling.",
            listOf(ProviderChoice("off", "Off"), ProviderChoice("on", "On")),
        ),
    )
}

object Proton : ProtonVpn(false)
