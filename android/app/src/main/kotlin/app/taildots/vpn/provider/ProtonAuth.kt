package app.taildots.vpn.provider

import app.taildots.vpn.validWgKey
import io.nekohasekai.libbox.Libbox
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

// Derived from Unbraid ProtonAuth, GPL-3.0-or-later.

@Serializable
data class ProtonSession(
    val uid: String,
    val token: String? = null,
    val refresh: String = "",
    val scope: String = "",
    val pending: Boolean = false,
) {
    override fun toString(): String = "ProtonSession(uid=$uid, pending=$pending)"
}

class ProtonAuth(
    private val proof: (version: Int, username: String, password: ByteArray, salt: String, modulus: String, ephemeral: String) -> String =
        { version, username, password, salt, modulus, ephemeral ->
            Libbox.protonSignInProof(version, username, password, salt, modulus, ephemeral)
        },
) {
    sealed class Step {
        class NeedCode(val session: ProtonSession) : Step()
        class Authorized(val session: ProtonSession) : Step()
    }

    fun signIn(username: String, password: ByteArray, http: HttpClient): Step {
        val user = username.trim()
        try {
            require(user.isNotEmpty()) { "Enter the Proton account's address or username." }
            require(password.isNotEmpty()) { "Enter the Proton account's password." }
            val info = info(user, http)
            val parts = proof(info.version, info.username, password, info.salt, info.modulus, info.ephemeral).lines()
            password.fill(0)
            if (parts.size != 3) throw unexpected()
            val reply = done(auth(user, info, parts[0], parts[1], http), ::refusal)
            val proved = reply.text("ServerProof")?.let { MessageDigest.isEqual(parts[2].toByteArray(), it.toByteArray()) } == true
            if (!proved) throw ProviderAuthException(UNVERIFIED)
            val twoFactor = (reply.number("TwoFactor") ?: 0) or (reply.obj("2FA")?.number("Enabled") ?: 0) or
                (reply.obj("TwoFactor")?.number("Enabled") ?: 0)
            val session = ProtonSession(
                uid = reply.text("UID") ?: throw unexpected(),
                token = reply.text("AccessToken") ?: throw unexpected(),
                refresh = reply.text("RefreshToken").orEmpty(),
                scope = scopes(reply),
                pending = twoFactor != 0,
            )
            return when {
                (twoFactor and TOTP) != 0 -> Step.NeedCode(session)
                twoFactor != 0 -> {
                    runCatching { revoke(session, http) }
                    throw ProviderAuthException(HARDWARE)
                }
                else -> Step.Authorized(authorized(session, http))
            }
        } finally {
            password.fill(0)
        }
    }

    fun verifyCode(session: ProtonSession, code: String, http: HttpClient): ProtonSession {
        require(session.pending) { "This Proton sign-in already has its session." }
        val digits = code.trim()
        require(digits.length == CODE_LENGTH && digits.all { it in '0'..'9' }) {
            "Enter the $CODE_LENGTH-digit code from the authenticator app."
        }
        val reply = done(send("POST", "/auth/2fa", tokenHeaders(session), body("TwoFactorCode" to digits), http)) { refused ->
            when (refused) {
                HUMAN_CODE -> ProviderAuthException(HUMAN)
                WRONG_CODE -> ProviderAuthException(BAD_CODE)
                else -> ProviderAuthException(CODE_LATER)
            }
        }
        if (reply.text("UID")?.let { it != session.uid } == true) throw unexpected()
        return authorized(
            ProtonSession(
                session.uid,
                reply.text("AccessToken") ?: session.token,
                reply.text("RefreshToken") ?: session.refresh,
                scopes(reply),
                pending = false,
            ),
            http,
        )
    }

    fun renew(session: ProtonSession, http: HttpClient): ProtonSession {
        require(!session.pending)
        if (session.refresh.isBlank()) throw ProviderAuthException(NO_VPN)
        val request = body(
            "UID" to session.uid, "RefreshToken" to session.refresh, "ResponseType" to "token",
            "GrantType" to "refresh_token", "RedirectURI" to API, "State" to UUID.randomUUID().toString(),
        )
        val reply = done(send("POST", "/auth/v4/refresh", tokenHeaders(session), request, http)) {
            ProviderAuthException("Your Proton session ended. Sign in again to update its server list.")
        }
        if (reply.text("UID") != session.uid) throw unexpected()
        return authorized(
            ProtonSession(
                session.uid,
                reply.text("AccessToken") ?: throw unexpected(),
                reply.text("RefreshToken") ?: throw unexpected(),
                scopes(reply),
            ),
            http,
        )
    }

    fun catalogue(session: ProtonSession, free: Boolean, http: HttpClient): List<Catalog.Entry> {
        if (session.pending) throw ProviderAuthException("Finish the two-factor sign-in first.")
        val headers = tokenHeaders(session)
        val maxTier = done(send("GET", "/vpn/v2", headers, null, http)) { ProviderAuthException(LIST) }
            .obj("VPN")?.number("MaxTier") ?: throw unexpected()
        val reply = done(send("GET", "/vpn/v1/logicals?WithIpV6=1", headers, null, http)) { ProviderAuthException(LIST) }
        val rows = reply.array("LogicalServers") ?: throw unexpected()
        return rows.flatMap { logical(it, maxTier, free) }.distinct()
            .sortedWith(compareBy({ it.country }, { it.serverName }, { it.hostname }, { it.ipv4 }, { it.wgpubkey }, { it.load }))
    }

    fun probe(session: ProtonSession, http: HttpClient): Boolean {
        if (session.pending) return false
        return try {
            done(send("GET", "/vpn/v2", tokenHeaders(session), null, http)) { ProviderAuthException(LIST) }
            true
        } catch (e: ProviderAuthException) {
            false
        }
    }

    fun revoke(session: ProtonSession, http: HttpClient) {
        val token = session.token ?: return
        send("DELETE", "/auth/v4", mapOf(AUTHORIZATION to "Bearer $token", UID_HEADER to session.uid), null, http)
    }

    private class Info(
        val version: Int,
        val salt: String,
        val modulus: String,
        val ephemeral: String,
        val session: String,
        val username: String,
    )

    private fun refusal(code: Int) = if (code == HUMAN_CODE) ProviderAuthException(HUMAN) else ProviderAuthException(CREDENTIALS)

    private fun info(username: String, http: HttpClient): Info {
        val reply = done(send("POST", "/auth/info", body = body("Username" to username), http = http), ::refusal)
        return Info(
            reply.number("Version") ?: throw unexpected(),
            reply.text("Salt") ?: throw unexpected(),
            reply.text("Modulus") ?: throw unexpected(),
            reply.text("ServerEphemeral") ?: throw unexpected(),
            reply.text("SRPSession") ?: throw unexpected(),
            reply.text("Username").orEmpty(),
        )
    }

    private fun auth(username: String, info: Info, clientEphemeral: String, clientProof: String, http: HttpClient) = send(
        "POST", "/auth",
        body = body(
            "Username" to username, "ClientEphemeral" to clientEphemeral,
            "ClientProof" to clientProof, "SRPSession" to info.session,
        ),
        http = http,
    )

    private fun authorized(session: ProtonSession, http: HttpClient): ProtonSession {
        if (session.scope.split(' ').none { it == "vpn" }) {
            runCatching { revoke(session, http) }
            throw ProviderAuthException(NO_VPN)
        }
        return session
    }

    private fun scopes(reply: JsonObject) = reply.array("Scopes")?.mapNotNull { (it as? JsonPrimitive)?.content }?.joinToString(" ")
        ?: reply.text("Scope").orEmpty()

    private fun tokenHeaders(session: ProtonSession) = session.token?.let {
        mapOf(AUTHORIZATION to "Bearer $it", UID_HEADER to session.uid)
    } ?: throw ProviderAuthException("Finish the two-factor sign-in first: this session has no token yet.")

    private fun logical(row: JsonElement, maxTier: Int, free: Boolean): List<Catalog.Entry> {
        val o = row as? JsonObject ?: return emptyList()
        if (o.number("Status") != ONLINE) return emptyList()
        val features = o.number("Features") ?: 0
        if ((features and (SECURE_CORE or TOR)) != 0 || !o.text("VPNGatewayID").isNullOrEmpty() ||
            !o.text("OrganizationID").isNullOrEmpty()
        ) return emptyList()
        val tier = o.number("Tier") ?: return emptyList()
        if (tier < 0 || tier > maxTier || free && tier != 0) return emptyList()
        val name = o.text("Name")?.takeIf { it.isNotBlank() } ?: return emptyList()
        val city = o.text("City")?.takeIf { it.isNotBlank() }
        val country = place(o.text("ExitCountry")) ?: return emptyList()
        val load = o.number("Load") ?: -1
        return o.array("Servers").orEmpty().mapNotNull { entry(it, name, country, city, load, tier) }
    }

    private fun entry(row: JsonElement, name: String, country: String, city: String?, load: Int, tier: Int): Catalog.Entry? {
        val s = row as? JsonObject ?: return null
        if (s.number("Status") != ONLINE) return null
        val host = s.text("Domain")?.takeIf { it.isNotBlank() } ?: return null
        val key = s.text("X25519PublicKey")?.takeIf(::validWgKey) ?: return null
        val ip = s.obj("EntryPerProtocol")?.obj(WIREGUARD_UDP)?.text("IPv4") ?: s.text("EntryIP")
        if (ip == null || ':' in ip || !Addr.server(ip)) return null
        return Catalog.Entry(
            vpn = "wireguard", country = country, city = city, serverName = name, hostname = host, wgpubkey = key,
            ips = listOf(ip), udp = true, free = tier == 0, load = load,
        )
    }

    private fun place(code: String?): String? = code?.trim()?.uppercase()
        ?.takeIf { it.length == 2 && it.all(Char::isLetter) }
        ?.let { if (it == "UK") "GB" else it }
        ?.let { Locale.Builder().setRegion(it).build().getDisplayCountry(Locale.ENGLISH) }
        ?.takeIf { it.isNotBlank() }

    private fun send(
        method: String,
        path: String,
        headers: Map<String, String> = emptyMap(),
        body: String? = null,
        http: HttpClient,
    ): JsonObject {
        val url = URL(API + path)
        check(url.protocol == "https" && url.host == HOST) { "Proton VPN is asked over HTTPS only" }
        val all = linkedMapOf(
            "Accept" to "application/json",
            "User-Agent" to IDENTITY,
            APP_VERSION to IDENTITY,
        ) + headers
        val reply = http.request(
            HttpRequest(
                method = method,
                url = API + path,
                headers = all,
                body = body,
                contentType = body?.let { "application/json" },
            ),
        )
        if (reply.code == 401 && AUTHORIZATION in headers && path != "/auth/2fa") {
            throw ProviderAuthException("Proton's session needs to be renewed.")
        }
        if (reply.code == 429) throw ProviderStatus(429, "Proton API rate limit")
        if (reply.code == 204 && method == "DELETE") return JsonObject(mapOf("Code" to JsonPrimitive(API_OK)))
        if (reply.code in 400..499) {
            val refused = runCatching { parseReply(reply.body).takeIf { it.number("Code") != null } }.getOrNull()
            if (refused != null) return refused
            throw ProviderStatus(reply.code, "Proton VPN API ${reply.code}")
        }
        if (reply.code !in 200..299) throw ProviderStatus(reply.code, "Proton VPN API ${reply.code}")
        return parseReply(reply.body)
    }

    private fun parseReply(body: String): JsonObject = try {
        JSON.parseToJsonElement(body) as? JsonObject ?: throw unexpected()
    } catch (e: kotlinx.serialization.SerializationException) {
        throw unexpected()
    }

    private fun done(reply: JsonObject, refuse: (Int) -> Exception): JsonObject {
        val code = reply.number("Code") ?: throw unexpected()
        if (code != API_OK) throw refuse(code)
        return reply
    }

    private fun unexpected() = ProviderFail("Unexpected reply from Proton VPN. Try again later")

    private fun body(vararg fields: Pair<String, String>) =
        buildJsonObject { fields.forEach { (k, v) -> put(k, JsonPrimitive(v)) } }.toString()

    private fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun JsonObject.number(key: String) = (this[key] as? JsonPrimitive)?.intOrNull
    private fun JsonObject.obj(key: String) = this[key] as? JsonObject
    private fun JsonObject.array(key: String) = this[key] as? JsonArray

    private companion object {
        const val API = "https://vpn-api.proton.me"
        const val HOST = "vpn-api.proton.me"
        val IDENTITY = "external-vpn-taildots@" + app.taildots.BuildConfig.VERSION_NAME
        const val APP_VERSION = "x-pm-appversion"
        const val UID_HEADER = "x-pm-uid"
        const val AUTHORIZATION = "Authorization"
        const val API_OK = 1000
        const val HUMAN_CODE = 9001
        const val WRONG_CODE = 8002
        const val TOTP = 1
        const val CODE_LENGTH = 6
        const val ONLINE = 1
        const val SECURE_CORE = 1
        const val TOR = 2
        const val WIREGUARD_UDP = "WireGuardUDP"
        const val CREDENTIALS = "Proton VPN didn't accept that username or password."
        const val HUMAN = "Proton asked for a human check, which this app can't do. Sign in at protonvpn.com in a browser, then try again here."
        const val HARDWARE = "This account's two-factor check wants a security key, which Proton's VPN API won't take. Add an authenticator app at account.protonvpn.com and try again."
        const val BAD_CODE = "That code didn't work. Enter the current 6-digit code from your authenticator app."
        const val CODE_LATER = "Proton VPN couldn't check that code right now. Try the next code, or sign in again later."
        const val UNVERIFIED = "Proton VPN's reply couldn't be verified. Try again later."
        const val NO_VPN = "This Proton account doesn't include Proton VPN."
        const val LIST = "Proton VPN couldn't list its servers. Try again later."
        val JSON = Json { ignoreUnknownKeys = true }
    }
}
