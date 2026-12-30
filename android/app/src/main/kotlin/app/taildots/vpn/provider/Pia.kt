package app.taildots.vpn.provider

import app.taildots.vpn.WgPeer
import app.taildots.vpn.validWgKey
import java.io.IOException
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.util.Locale
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

// Derived from Unbraid Pia, GPL-3.0-or-later.

object Pia : Provider {
    // Its key is registered with the server itself on port 1337, which would see the phone address before any Via.
    override val viaUnsafe = true

    @Serializable
    data class Account(
        val username: String,
        val password: String,
        val token: String,
        val tokenTime: Long,
        val privateKey: String,
        val publicKey: String,
    )

    @Serializable
    internal data class Wg(val ip: String, val cn: String)

    @Serializable
    internal data class Servers(val wg: List<Wg> = emptyList())

    @Serializable
    internal data class Region(
        val id: String,
        val name: String,
        val country: String,
        val geo: Boolean = false,
        @SerialName("port_forward") val portForward: Boolean = false,
        val offline: Boolean = false,
        val servers: Servers = Servers(),
    ) {
        val city: String get() = name.replace(COUNTRY_PREFIX, "")
    }

    @Serializable
    private class ServerList(val regions: List<Region>)

    internal class AddKey(val serverKey: String, val serverPort: Int, val peerIp: String, val dns: List<String>)

    @Serializable
    private class TokenReply(val token: String? = null)

    @Serializable
    private class AddKeyReply(
        val status: String? = null,
        @SerialName("server_key") val serverKey: String? = null,
        @SerialName("server_port") val serverPort: Int? = null,
        @SerialName("peer_ip") val peerIp: String? = null,
        @SerialName("dns_servers") val dns: List<String> = emptyList(),
    )

    private const val TOKEN_URL = "https://www.privateinternetaccess.com/api/client/v2/token"
    private const val LIST_URL = "https://serverlist.piaservers.net/vpninfo/servers/v6"
    private const val CA_RESOURCE = "/pia_ca_rsa_4096.crt"
    private const val TRIES = 3
    private const val MACE_DNS = "10.0.0.244"
    private val COUNTRY_PREFIX = Regex("^[A-Z]{2} (?=.)")
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

    override val id = "pia"
    override val name = "Private Internet Access"
    override val protection = ProviderOpt(PROTECT, "MACE", "Ads, trackers and malware")
    override val defaults = mapOf(PROTECT to "off")
    override fun blockingDns(options: (String) -> String?) = MACE_DNS

    override val fields = listOf(
        ProviderField("username", "Username", secret = false, hint = "p1234567"),
        ProviderField("password", "Password", hint = "PIA password"),
    )
    override val help = "Your PIA login, not your email: a username like p1234567 and its password (PIA website → Account → Client Control Panel)."

    override fun signIn(input: Map<String, String>, http: HttpClient, now: Long): String {
        val user = input["username"].orEmpty().trim()
        val pass = input["password"].orEmpty()
        require(user.isNotEmpty() && pass.isNotEmpty()) { "Enter your PIA username and password." }
        val keys = WgKeys.generate()
        val token = fetchToken(user, pass, http)
        return json.encodeToString(
            Account.serializer(),
            Account(user, pass, token, now, keys.private, keys.public),
        )
    }

    fun account(blob: String): Account =
        httpParsed("PIA") { json.decodeFromString(Account.serializer(), blob) }

    override fun countries(account: String, http: HttpClient): List<ProviderCountry> =
        countries(parseRegions(http.get(LIST_URL)))

    override fun connect(loc: ProviderLocation, account: String, http: HttpClient, options: (String) -> String?): ProviderLink {
        val a = account(account)
        val regions = runCatching { parseRegions(http.get(LIST_URL)) }.getOrNull()
        val targets: List<Pair<Wg, ServerBase>>
        val pinned = loc.pinned
        if (pinned != null) {
            val fresh = regions?.firstNotNullOfOrNull { r -> r.servers.wg.firstOrNull { it.cn == pinned.host } }
            val ip = fresh?.ip?.takeIf(Addr::server) ?: pinned.ip.takeIf(Addr::server) ?: throw Addr.refused(pinned.name)
            val base = ServerBase(pinned.name, pinned.host, ip, pinned.city, pinned.country)
            targets = listOf(Wg(ip, pinned.host) to base)
        } else {
            val list = regions ?: throw IOException("PIA's server list can't be reached right now.")
            val region: List<Region> = when {
                loc.region != null -> list.filter { it.id == loc.region }
                loc.countryCode != null -> list.filter { it.country.equals(loc.countryCode, true) }
                else -> list
            }
            val picked = region.sortedBy { it.geo }.firstOrNull()
                ?: throw IOException("PIA has no WireGuard server for ${loc.label}")
            targets = picked.servers.wg.take(TRIES).map {
                it to ServerBase(it.cn, it.cn, it.ip, picked.city, picked.country.uppercase(Locale.US))
            }
        }
        var failure: IOException? = null
        for ((wg, base) in targets) {
            try {
                val k = register(wg, a, http)
                val server = ProviderServer(base.name, base.host, base.ip, k.serverKey, -1, base.city, base.country)
                val peer = WgPeer(
                    name = server.name,
                    privateKey = a.privateKey,
                    address = listOf("${k.peerIp}/32"),
                    publicKey = k.serverKey,
                    endpoint = "${server.ip}:${k.serverPort}",
                    allowedIps = listOf("0.0.0.0/0"),
                    dns = k.dns,
                )
                return WgProviderLink(server, peer)
            } catch (e: ProviderAuthException) {
                throw e
            } catch (e: IOException) {
                failure = e
            }
        }
        throw failure ?: IOException("PIA has no WireGuard server for this location.")
    }

    private data class ServerBase(val name: String, val host: String, val ip: String, val city: String, val country: String)

    override fun servers(loc: ProviderLocation, account: String, http: HttpClient, limit: Int): List<ProviderServer> {
        val list = parseRegions(http.get(LIST_URL))
        val regions = loc.region?.let { id -> list.filter { it.id == id } }
            ?: loc.countryCode?.let { c -> list.filter { it.country.equals(c, true) } }
            ?: list
        return regions.sortedBy { it.geo }
            .flatMap { r ->
                r.servers.wg.map {
                    ProviderServer(it.cn, it.cn, it.ip, "", -1, r.city, r.country.uppercase(Locale.US))
                }
            }
            .take(limit)
    }

    internal fun parseRegions(body: String): List<Region> =
        httpParsed("PIA") {
            json.decodeFromString(ServerList.serializer(), body.substringBefore('\n')).regions
        }
            .map { r -> r.copy(servers = Servers(r.servers.wg.filter { Addr.server(it.ip) })) }
            .filter { !it.offline && it.servers.wg.isNotEmpty() }

    internal fun countries(regions: List<Region>): List<ProviderCountry> =
        regions.groupBy { it.country.uppercase(Locale.US) }.map { (code, rs) ->
            ProviderCountry(
                id = code.fold(0) { n, c -> n * 256 + c.code },
                name = countryName(code),
                code = code,
                serverCount = rs.sumOf { it.servers.wg.size },
                cities = rs.sortedBy { it.city }.map { r ->
                    ProviderCity(
                        id = stableId(r.id),
                        name = r.city,
                        key = r.id,
                        servers = r.servers.wg.map { ProviderServer(it.cn, it.cn, it.ip, "", -1, r.city, code) },
                    )
                },
            )
        }.sortedBy { it.name }

    private fun fetchToken(user: String, pass: String, http: HttpClient): String {
        val body = http.signingIn("PIA refused that username or password.") {
            http.postForm(TOKEN_URL, mapOf("username" to user, "password" to pass))
        }
        val token = httpParsed("PIA") { json.decodeFromString(TokenReply.serializer(), body) }.token
        return token?.takeIf { it.isNotBlank() } ?: throw ProviderAuthException("PIA refused that username or password.")
    }

    private fun register(sv: Wg, a: Account, http: HttpClient): AddKey {
        if (!sv.cn.matches(Regex("[A-Za-z0-9._-]+"))) throw Addr.unexpected("PIA")
        if (!Addr.server(sv.ip)) throw Addr.refused("This PIA server")
        val query = "pt=${http.enc(a.token)}&pubkey=${http.enc(a.publicKey)}"
        val body = http.get("https://${sv.ip}:1337/addKey?$query")
        return parseAddKey(body)
    }

    internal fun parseAddKey(body: String): AddKey {
        val r = httpParsed("PIA") { json.decodeFromString(AddKeyReply.serializer(), body) }
        if (r.status != "OK") throw IOException("PIA refused the key")
        val port = r.serverPort ?: throw IOException("PIA's reply has no server_port")
        val dns = r.dns.map(String::trim).filter(String::isNotEmpty)
        if (port !in 1..65535 || dns.firstOrNull()?.let { !isIp(it) } == true) {
            throw IOException("PIA's reply has a server this phone can't use.")
        }
        return AddKey(
            serverKey = r.serverKey?.takeIf(::validWgKey) ?: throw Addr.unexpected("PIA"),
            serverPort = port,
            peerIp = Addr.assigned(r.peerIp ?: throw IOException("PIA's reply has no peer_ip"))
                ?: throw Addr.unexpected("PIA"),
            dns = dns,
        )
    }

    private fun isIp(s: String): Boolean =
        s == s.trim() && ('/' !in s && app.taildots.vpn.Compiler.ipv4(s)?.second == 32 || app.taildots.vpn.WgConf.ipv6(s))

    internal val tls: SSLSocketFactory by lazy {
        val tm = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {
            init(caStore())
        }.trustManagers
        SSLContext.getInstance("TLS").apply { init(null, tm, null) }.socketFactory
    }

    internal fun caStore(): KeyStore {
        val cert = Pia::class.java.getResourceAsStream(CA_RESOURCE)?.use {
            CertificateFactory.getInstance("X.509").generateCertificate(it)
        } ?: throw IOException("PIA CA certificate is missing from the app")
        return KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null)
            setCertificateEntry("pia", cert)
        }
    }

    private fun <T> httpParsed(what: String, block: () -> T): T = try {
        block()
    } catch (e: kotlinx.serialization.SerializationException) {
        throw ProviderFail("Unexpected reply from $what. Try again later")
    }
}
