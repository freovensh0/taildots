package app.taildots.vpn.provider

import app.taildots.vpn.WgConf
import app.taildots.vpn.WgPeer
import app.taildots.vpn.validWgKey
import java.io.IOException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

// Derived from Unbraid KeyProvider, GPL-3.0-or-later.

@Serializable
data class KeyAccount(
    val privateKey: String,
    val address: List<String>,
    val dns: List<String>,
    val port: Int,
    val mtu: Int,
    val presharedKey: String? = null,
    val publicKey: String? = null,
    val facts: Map<String, String>? = null,
    val apiKey: String? = null,
    val device: String? = null,
    val deviceKey: String? = null,
    val deviceId: String? = null,
    val ownDevice: Boolean = false,
    val keyAt: Long = 0,
    val renewing: Long = 0,
    val configIp: String? = null,
    val configName: String? = null,
    val renewalKeySeen: Boolean = false,
    val protonCatalogue: Boolean = false,
    val protonDirect: String? = null,
    val protonSession: ProtonSession? = null,
    val protonEntries: List<Catalog.Entry>? = null,
)

abstract class KeyProvider : Provider {
    protected abstract val defaultAddress: List<String>?
    protected abstract val defaultDns: List<String>
    protected abstract val defaultPort: Int
    protected open val defaultMtu: Int = 1420
    protected open val presharedRequired: Boolean = false
    protected open val ports: List<Int> = emptyList()
    protected open val portEntry: Map<Int, Int> = emptyMap()
    protected open val configFacts: List<String> = emptyList()
    protected open fun fact(key: String, value: String): String = "$key $value"
    protected open fun addresses(entry: Catalog.Entry): List<String> = emptyList()
    protected open val sharedHosts: Boolean = false
    protected open fun trustsKey(key: String, a: KeyAccount): Boolean = true
    protected open fun peerKey(server: ProviderServer, a: KeyAccount): String = server.publicKey

    protected val keyJson = Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = true }

    protected abstract fun entries(a: KeyAccount, http: HttpClient): List<Catalog.Entry>

    protected open fun usable(all: List<Catalog.Entry>, loc: ProviderLocation, http: HttpClient): List<Catalog.Entry> =
        Catalog.pick(all, loc)

    override fun facts(account: String): String? =
        if (configFacts.isEmpty()) null else runCatching { keyAccount(account).facts }.getOrNull()?.let { f ->
            configFacts.mapNotNull { k -> f[k]?.let { fact(k, it) } }.joinToString(" · ").ifEmpty { "None in your config" }
        } ?: ""

    override fun signIn(input: Map<String, String>, http: HttpClient, now: Long): String {
        val text = input["key"].orEmpty().trim()
        val a = if ('[' in text) fromConf(text, WgConf.parse(text, name), now) else fromKey(text.filterNot(Char::isWhitespace))
        return keyJson.encodeToString(KeyAccount.serializer(), a)
    }

    private fun fromKey(key: String): KeyAccount {
        require(Regex("[A-Za-z0-9+/]{43}=").matches(key)) { "That doesn't look like a WireGuard private key" }
        val address = requireNotNull(defaultAddress) {
            "$name needs the whole downloaded .conf file: it holds this device's address and preshared key"
        }
        return KeyAccount(key, address, defaultDns, defaultPort, defaultMtu)
    }

    protected open fun fromConf(text: String, p: WgPeer, now: Long): KeyAccount {
        require(!presharedRequired || p.presharedKey != null) { "That $name config has no PresharedKey line" }
        return KeyAccount(
            privateKey = p.privateKey,
            address = p.address.map { if ('/' in it) it else "$it/32" },
            dns = p.dns.ifEmpty { defaultDns },
            port = p.endpoint.substringAfterLast(':').toInt(),
            mtu = if (Regex("(?im)^\\s*mtu\\s*=").containsMatchIn(text)) p.mtu else defaultMtu,
            presharedKey = p.presharedKey,
            publicKey = p.publicKey,
            facts = configFacts.takeIf { it.isNotEmpty() }?.let { keys ->
                Regex("(?m)^\\s*#\\s*([A-Za-z][A-Za-z ()-]{0,40}?)\\s*=\\s*([A-Za-z0-9 .-]{1,40})\\s*$")
                    .findAll(text).mapNotNull { m ->
                        m.groupValues[1].trim().takeIf { it in keys }?.let { it to m.groupValues[2].trim().take(24) }
                    }.toMap()
            },
        )
    }

    fun keyAccount(blob: String): KeyAccount = try {
        keyJson.decodeFromString(KeyAccount.serializer(), blob)
    } catch (e: kotlinx.serialization.SerializationException) {
        throw ProviderFail("Unexpected reply from $name. Try again later")
    }

    override fun trusts(link: ProviderLink, account: String): Boolean =
        link !is WgProviderLink || runCatching {
            val a = keyAccount(account)
            link.peer.privateKey == a.privateKey && link.peer.publicKey == peerKey(link.server, a) &&
                trustsKey(link.peer.publicKey, a)
        }.getOrDefault(false)

    override fun countries(account: String, http: HttpClient): List<ProviderCountry> =
        Catalog.countries(entries(keyAccount(account), http))

    override fun connect(loc: ProviderLocation, account: String, http: HttpClient, options: (String) -> String?): ProviderLink {
        val a = keyAccount(account)
        val sv = loc.pinned?.let { refreshed(it, loc, a, http) }
            ?: usable(entries(a, http), loc, http).firstOrNull()?.let { Catalog.server(it) }
            ?: throw IOException("No $name server for ${loc.label}")
        Addr.usable(sv)
        val addresses = loc.pinned?.let { pin -> entriesFor(a, http).firstOrNull { it.hostname == pin.host && (it.serverName ?: it.hostname.substringBefore('.')) == pin.name } }
            ?.let(::addresses).orEmpty()
        return WgProviderLink(
            sv,
            WgPeer(
                name = sv.name,
                privateKey = a.privateKey,
                address = a.address,
                publicKey = peerKey(sv, a),
                presharedKey = a.presharedKey,
                endpoint = "${sv.ip}:${a.port}",
                allowedIps = listOf("0.0.0.0/0"),
                dns = a.dns,
                mtu = a.mtu,
            ),
            ports = if (ports.isEmpty()) emptyList() else (listOf(a.port) + ports).distinct(),
            entries = addresses,
            portEntry = portEntry,
        )
    }

    private fun entriesFor(a: KeyAccount, http: HttpClient): List<Catalog.Entry> =
        runCatching { entries(a, http) }.getOrDefault(emptyList())

    private fun refreshed(p: ProviderServer, loc: ProviderLocation, a: KeyAccount, http: HttpClient): ProviderServer {
        val all = try {
            entries(a, http)
        } catch (e: IOException) {
            if (trustsKey(peerKey(p, a), a)) return p else throw e
        }
        val found = all.filter { it.hostname == p.host && (it.serverName ?: it.hostname.substringBefore('.')) == p.name }
            .ifEmpty { if (sharedHosts) emptyList() else all.filter { p.ip in it.ips } }
        if (found.isEmpty()) throw ProviderNoLongerOffered(p)
        val live = runCatching { usable(found, loc, http).firstOrNull { it.hostname == found.first().hostname } }.getOrNull()
            ?: return found.first().wgpubkey?.let { p.copy(publicKey = it) } ?: p
        return Catalog.server(live, p.name)
    }

    override fun servers(loc: ProviderLocation, account: String, http: HttpClient, limit: Int): List<ProviderServer> =
        usable(entries(keyAccount(account), http), loc, http).take(limit).map { Catalog.server(it) }

    protected fun filterStatic(all: List<Catalog.Entry>) = all
}
