package app.taildots.vpn

import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.Normalizer
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Passphrase-encrypted VPN setup backup file. */
object Backup {
    private val MAGIC = "TAILDOTS-BACKUP\n".toByteArray(Charsets.US_ASCII)
    const val FORMAT = 1
    private const val SCRYPT = 1
    const val LOG_N = 16
    const val R = 8
    const val P = 2
    private const val SALT = 16
    private const val NONCE = 12
    private const val CHECK = 16
    private const val SUM = 32
    private const val TAG = 16
    private val HEAD = MAGIC.size + 5 + SALT + NONCE + CHECK + 4
    const val MAX = 8 shl 20
    const val MIN_PASS = 8
    const val MAX_ROUTES = 500
    const val MAX_APPS = 5000

    enum class Reason(val text: String) {
        NotBackup("This file isn't a taildots backup."),
        TooLarge("This file is too large to be a taildots backup."),
        Newer("This backup was made by a newer taildots. Update taildots, then restore it."),
        Damaged("This backup is damaged or incomplete. Use another copy of it."),
        Passphrase("That passphrase doesn't open this backup. Check it and try again."),
        Memory("There isn't enough free memory to do this now. Close other apps and try again."),
        Invalid("This backup can't be restored."),
        TooBig("Your setup is too large for one backup file. Remove some servers, then try again."),
    }

    class Failed(val reason: Reason, val detail: String? = null) : Exception(detail?.let { "${reason.text.removeSuffix(".")}: $it" } ?: reason.text)

    private fun fail(reason: Reason, detail: String? = null): Nothing = throw Failed(reason, detail)

    @Serializable
    data class BackupRoute(
        val id: String,
        val name: String,
        val kind: String,
        val exitNodeId: String? = null,
        val exitNodeName: String? = null,
        val wg: WgPeer? = null,
        val ovpn: OvpnProfile? = null,
        val ss: SsProfile? = null,
        val socks5: Socks5Profile? = null,
        val provider: String? = null,
        val providerLocation: app.taildots.vpn.provider.ProviderLocation? = null,
        val providerProtocol: String? = null,
        val providerPin: app.taildots.vpn.provider.ProviderServer? = null,
        val providerProtect: Boolean? = null,
        val config: app.taildots.vpn.config.ImportedConfig? = null,
        val subscriptionId: String? = null,
        val via: String? = null,
        val viaNative: Boolean = false,
        val needsConfig: Boolean = false,
    )

    @Serializable
    data class BackupSubscription(
        val id: String,
        val name: String,
        val url: String,
        val updatedAt: Long = 0L,
        val etag: String? = null,
        val lastModified: String? = null,
        val entries: List<app.taildots.vpn.config.SubscriptionEntry> = emptyList(),
    )

    @Serializable
    data class BackupContent(
        val format: Int = FORMAT,
        val appVersion: String = "",
        val createdAt: Long = 0L,
        val keys: Boolean = false,
        val routes: List<BackupRoute> = emptyList(),
        val profiles: List<VpnProfile> = emptyList(),
        val activeProfileId: String = INITIAL_PROFILE_ID,
        val filter: VpnFilter = VpnFilter(),
        val dnsRules: List<DnsRule> = emptyList(),
        val tailnetDns: Boolean = true,
        val onNet: Map<String, String> = emptyMap(),
        val perWifi: Boolean = false,
        val onWifi: Map<String, String> = emptyMap(),
        val subscriptions: List<BackupSubscription> = emptyList(),
        val setupVersion: Int = VpnSetup.FORMAT_VERSION,
    )

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }

    fun looksLike(bytes: ByteArray): Boolean = bytes.size >= MAGIC.size && MAGIC.indices.all { bytes[it] == MAGIC[it] }

    fun precheck(bytes: ByteArray): Reason? = when {
        bytes.size > MAX -> Reason.TooLarge
        !looksLike(bytes) -> Reason.NotBackup
        bytes.size <= MAGIC.size -> Reason.Damaged
        (bytes[MAGIC.size].toInt() and 0xff) > FORMAT -> Reason.Newer
        bytes[MAGIC.size].toInt() != FORMAT || bytes.size < HEAD + TAG + SUM -> Reason.Damaged
        !MessageDigest.isEqual(sha256(bytes, bytes.size - SUM), bytes.copyOfRange(bytes.size - SUM, bytes.size)) -> Reason.Damaged
        else -> null
    }

    internal fun allowed(logN: Int, r: Int, p: Int): Boolean = logN in 10..20 && r in 1..16 && p in 1..4 &&
        (r.toLong() shl logN) * 128 <= 128L shl 20 && p.toLong() * (r.toLong() shl logN) <= 1L shl 21

    fun seal(plain: ByteArray, pass: String, logN: Int = LOG_N, r: Int = R, p: Int = P, rnd: SecureRandom = SecureRandom()): ByteArray {
        require(allowed(logN, r, p))
        val salt = ByteArray(SALT).also(rnd::nextBytes)
        val nonce = ByteArray(NONCE).also(rnd::nextBytes)
        val k = derive(pass, salt, logN, r, p)
        try {
            val head = ByteBuffer.allocate(HEAD).put(MAGIC).put(FORMAT.toByte()).put(SCRYPT.toByte())
                .put(logN.toByte()).put(r.toByte()).put(p.toByte()).put(salt).put(nonce).put(check(k)).putInt(plain.size + TAG).array()
            val body = head + gcm(Cipher.ENCRYPT_MODE, k, nonce, head).doFinal(plain)
            if (body.size + SUM > MAX) fail(Reason.TooBig)
            return body + sha256(body, body.size)
        } finally {
            k.fill(0)
        }
    }

    fun open(bytes: ByteArray, pass: String): ByteArray {
        precheck(bytes)?.let { fail(it) }
        val buf = ByteBuffer.wrap(bytes, MAGIC.size + 1, HEAD - MAGIC.size - 1)
        val kdf = buf.get().toInt()
        val logN = buf.get().toInt() and 0xff
        val r = buf.get().toInt() and 0xff
        val p = buf.get().toInt() and 0xff
        if (kdf != SCRYPT || !allowed(logN, r, p)) fail(Reason.Damaged)
        val salt = ByteArray(SALT).also { buf.get(it) }
        val nonce = ByteArray(NONCE).also { buf.get(it) }
        val chk = ByteArray(CHECK).also { buf.get(it) }
        val len = buf.getInt()
        if (len != bytes.size - SUM - HEAD) fail(Reason.Damaged)
        val k = derive(pass, salt, logN, r, p)
        try {
            if (!MessageDigest.isEqual(check(k), chk)) fail(Reason.Passphrase)
            return runCatching {
                gcm(Cipher.DECRYPT_MODE, k, nonce, bytes.copyOfRange(0, HEAD)).doFinal(bytes, HEAD, len)
            }.getOrElse { fail(Reason.Damaged) }
        } finally {
            k.fill(0)
        }
    }

    private fun derive(pass: String, salt: ByteArray, logN: Int, r: Int, p: Int): ByteArray {
        val pw = Normalizer.normalize(pass, Normalizer.Form.NFC).toByteArray(Charsets.UTF_8)
        return try {
            Scrypt.derive(pw, salt, 1 shl logN, r, p, 64)
        } catch (_: OutOfMemoryError) {
            fail(Reason.Memory)
        } finally {
            pw.fill(0)
        }
    }

    private fun check(k: ByteArray) = Mac.getInstance("HmacSHA256").run {
        init(SecretKeySpec(k, 32, 32, "HmacSHA256"))
        doFinal("taildots backup check".toByteArray()).copyOf(CHECK)
    }

    private fun gcm(mode: Int, k: ByteArray, nonce: ByteArray, head: ByteArray) = Cipher.getInstance("AES/GCM/NoPadding").apply {
        init(mode, SecretKeySpec(k, 0, 32, "AES"), GCMParameterSpec(TAG * 8, nonce))
        updateAAD(head)
    }

    private fun sha256(b: ByteArray, n: Int) = MessageDigest.getInstance("SHA-256").apply { update(b, 0, n) }.digest()

    fun strength(pass: String): Pair<Int, String> {
        val visible = VpnProfiles.graphemeCount(pass)
        val variety = listOf(
            pass.any { it.isLowerCase() },
            pass.any { it.isUpperCase() },
            pass.any { it.isDigit() },
            pass.any { !it.isLetterOrDigit() },
        ).count { it }
        val score = when {
            visible >= 16 && variety >= 3 -> 2
            visible >= 12 && variety >= 2 -> 1
            else -> 0
        }
        return score to when (score) {
            2 -> "Hard to guess"
            1 -> "Fair"
            else -> "Easy to guess"
        }
    }

    fun build(setup: VpnSetup, includeKeys: Boolean, appVersion: String, now: Long = System.currentTimeMillis()): BackupContent {
        val routes = setup.routes.map { route ->
            val needsConfig = !includeKeys && when (route.kind) {
                ROUTE_KIND_WIREGUARD -> route.wg != null
                ROUTE_KIND_OPENVPN -> route.ovpn != null
                ROUTE_KIND_SHADOWSOCKS -> route.ss != null
                ROUTE_KIND_SOCKS5 -> route.socks5 != null
                ROUTE_KIND_CONFIG -> route.config != null
                else -> false
            }
            BackupRoute(
                id = route.id,
                name = route.name,
                kind = route.kind,
                exitNodeId = route.exitNodeId,
                exitNodeName = route.exitNodeName,
                wg = if (includeKeys) route.wg else route.wg?.let { it.copy(privateKey = "", presharedKey = null) },
                ovpn = if (includeKeys) route.ovpn else route.ovpn?.let { it.copy(config = "", username = "", password = "") },
                ss = if (includeKeys) route.ss else route.ss?.let { it.copy(password = "", pluginOpts = null) },
                socks5 = if (includeKeys) route.socks5 else route.socks5?.let { it.copy(username = "", password = "") },
                provider = route.provider,
                providerLocation = route.providerLocation,
                providerProtocol = route.providerProtocol,
                providerPin = route.providerPin,
                providerProtect = route.providerProtect,
                config = if (includeKeys) route.config else null,
                subscriptionId = if (includeKeys) route.subscriptionId else null,
                via = route.via,
                viaNative = route.viaNative,
                needsConfig = needsConfig,
            )
        }
        val subscriptions = if (includeKeys) setup.subscriptions.map { s ->
            BackupSubscription(s.id, s.name, s.url, s.updatedAt, s.etag, s.lastModified, s.entries)
        } else emptyList()
        return BackupContent(
            appVersion = appVersion.take(32),
            createdAt = now,
            keys = includeKeys,
            routes = routes,
            profiles = setup.profiles,
            activeProfileId = setup.activeProfileId,
            filter = setup.filter,
            dnsRules = setup.dnsRules,
            tailnetDns = setup.tailnetDnsToggle,
            onNet = setup.onNet,
            perWifi = setup.perWifi,
            onWifi = setup.onWifi,
            subscriptions = subscriptions,
        )
    }

    fun encode(content: BackupContent): ByteArray = json.encodeToString(content).toByteArray(Charsets.UTF_8)

    fun decode(plain: ByteArray): BackupContent {
        require(plain.size <= MAX) { Reason.TooLarge.text }
        val content = runCatching { json.decodeFromString<BackupContent>(plain.decodeToString()) }.getOrElse {
            fail(Reason.Damaged)
        }
        if (content.format > FORMAT) fail(Reason.Newer)
        if (content.format != FORMAT) fail(Reason.Damaged)
        if (content.setupVersion > VpnSetup.FORMAT_VERSION) fail(Reason.Newer)
        return content
    }

    fun validate(content: BackupContent): String? {
        if (content.routes.size > MAX_ROUTES) return "This backup has too many routes."
        if (content.profiles.isEmpty() || content.profiles.size > MAX_PROFILES) return "This backup has an invalid profile count."
        if (content.profiles.none { it.id == content.activeProfileId }) return "This backup has no active profile."
        if (content.profiles.sumOf { it.apps.size } > MAX_APPS) return "This backup has too many app choices."
        if (content.profiles.any { it.sites.size > Sites.MAX }) return "This backup has too many website rules."
        if (content.dnsRules.size > DnsRules.MAX) return "This backup has too many local-name rules."
        if (content.onNet.keys.any { it !in NET_KINDS }) return "This backup has invalid network rules."
        if (content.onWifi.size > MAX_WIFI_RULES || content.onWifi.keys.any { !NetworkProfiles.validWifiName(it) }) return "This backup has invalid Wi-Fi rules."
        if ((content.perWifi || content.onWifi.isNotEmpty()) && content.setupVersion < 12) {
            return "This backup needs the newer Wi-Fi rule format."
        }
        val ids = content.routes.map { it.id }.toSet()
        if (ids.size != content.routes.size) return "This backup has duplicate route ids."
        val profileIds = content.profiles.map { it.id }.toSet()
        val routeIds = ids
        for (profile in content.profiles) {
            profile.defaultRouteId?.takeIf { it.isNotBlank() && it != DIRECT }?.let { if (it !in routeIds) return "This backup references a missing route." }
            profile.apps.values.forEach { if (it != DIRECT && it != BLOCK && it !in routeIds) return "This backup references a missing route." }
            profile.sites.values.forEach { if (it != DIRECT && it != BLOCK && it !in routeIds) return "This backup references a missing route." }
        }
        content.dnsRules.forEach { rule ->
            if (rule.viaRouteId.isNotBlank() && rule.viaRouteId != "tailnet" && rule.viaRouteId !in routeIds) return "This backup references a missing route."
        }
        content.filter.id?.let { id ->
            if (id != Filters.OWN && id != "nextdns" && Filters.get(id) == null) return "This backup has an invalid DNS filter."
            if (id == "nextdns" && !Filters.validNextDns(content.filter.value)) return "This backup has an invalid NextDNS filter."
            if (id == Filters.OWN && Filters.own(content.filter.value) == null) return "This backup has an invalid own DNS server."
        }
        (content.onNet.values + content.onWifi.values).forEach { if (it !in profileIds) return "This backup references a missing profile." }
        content.routes.forEach { route ->
            route.via?.let { if (it !in routeIds) return "This backup references a missing Via route." }
            if (route.kind == ROUTE_KIND_PROVIDER && app.taildots.vpn.provider.Providers.get(route.provider) == null) return "This backup uses an unsupported provider."
        }
        val viaSetup = VpnSetup(
            routes = content.routes.map { route ->
                VpnRoute(
                    id = route.id, name = route.name, kind = route.kind, exitNodeId = route.exitNodeId, exitNodeName = route.exitNodeName,
                    wg = route.wg, ovpn = route.ovpn, ss = route.ss, socks5 = route.socks5, provider = route.provider,
                    providerLocation = route.providerLocation, providerProtocol = route.providerProtocol, providerPin = route.providerPin,
                    providerProtect = route.providerProtect, config = route.config, subscriptionId = route.subscriptionId,
                    via = route.via, viaNative = route.viaNative,
                )
            },
            profiles = content.profiles,
            activeProfileId = content.activeProfileId,
        )
        content.routes.forEach { route ->
            val stored = viaSetup.route(route.id) ?: return@forEach
            Via.viaProblem(viaSetup, stored)?.let { return "This backup has an invalid Via chain: $it" }
        }
        return null
    }

    fun toSetup(content: BackupContent, existing: VpnSetup? = null): VpnSetup {
        val routes = content.routes.map { route ->
            VpnRoute(
                id = route.id,
                name = route.name,
                kind = route.kind,
                exitNodeId = route.exitNodeId,
                exitNodeName = route.exitNodeName,
                wg = route.wg,
                ovpn = route.ovpn,
                ss = route.ss,
                socks5 = route.socks5,
                provider = route.provider,
                providerLocation = route.providerLocation,
                providerProtocol = route.providerProtocol,
                providerPin = route.providerPin,
                providerProtect = route.providerProtect,
                config = route.config,
                configUnavailable = if (route.needsConfig) "Config needed" else null,
                subscriptionId = route.subscriptionId,
                via = route.via,
                viaNative = route.viaNative,
            )
        }
        val subs = content.subscriptions.map { s ->
            app.taildots.vpn.config.SubscriptionSource(s.id, s.name, s.url, s.updatedAt, null, s.etag, s.lastModified, s.entries)
        }
        return VpnSetup(
            routes = routes,
            profiles = content.profiles,
            activeProfileId = content.activeProfileId,
            providerAccounts = existing?.providerAccounts.orEmpty(),
            providerOptions = existing?.providerOptions.orEmpty(),
            providerCatalogs = existing?.providerCatalogs.orEmpty(),
            providerSignedOut = existing?.providerSignedOut.orEmpty(),
            subscriptions = subs,
            filter = content.filter,
            dnsRules = content.dnsRules,
            tailnetDnsToggle = content.tailnetDns,
            tailnetDnsCopy = existing?.tailnetDnsCopy,
            onNet = content.onNet,
            perWifi = content.perWifi,
            onWifi = content.onWifi,
        )
    }

    fun wifiNote(content: BackupContent): String? {
        if (!content.perWifi || content.onWifi.isEmpty()) return null
        val count = content.onWifi.size
        return "Includes the profiles of $count Wi-Fi network${if (count == 1) "" else "s"}, by name"
    }

    fun restoreWifiNote(content: BackupContent): String? {
        if (!content.perWifi || content.onWifi.isEmpty()) return null
        return "Switches profiles by Wi-Fi name again: ${content.onWifi.size} network${if (content.onWifi.size == 1) "" else "s"}, by name"
    }

    fun hasSecrets(setup: VpnSetup): Boolean = setup.routes.any { route ->
        when (route.kind) {
            ROUTE_KIND_WIREGUARD -> route.wg != null
            ROUTE_KIND_OPENVPN -> route.ovpn != null
            ROUTE_KIND_SHADOWSOCKS -> route.ss != null
            ROUTE_KIND_SOCKS5 -> route.socks5 != null
            ROUTE_KIND_CONFIG -> route.config != null
            else -> false
        }
    } || setup.subscriptions.isNotEmpty()
}
