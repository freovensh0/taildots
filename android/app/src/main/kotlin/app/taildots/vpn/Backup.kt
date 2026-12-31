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
    private const val HEADER_KDF = 1
    private const val HEADER_FIXED = 5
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
    private const val BIDI = "\u200E\u200F\u202A\u202B\u202C\u202D\u202E\u2066\u2067\u2068\u2069\u061C\u2028\u2029"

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

    internal fun allowed(logN: Int, r: Int, p: Int): Boolean = BackupScrypt.allowed(logN, r, p)

    fun seal(plain: ByteArray, pass: String, logN: Int = LOG_N, r: Int = R, p: Int = P, rnd: SecureRandom = SecureRandom()): ByteArray {
        require(allowed(logN, r, p))
        val salt = ByteArray(SALT).also(rnd::nextBytes)
        val nonce = ByteArray(NONCE).also(rnd::nextBytes)
        val k = derive(pass, salt, logN, r, p)
        try {
            val head = ByteBuffer.allocate(HEAD).put(MAGIC).put(FORMAT.toByte()).put(HEADER_KDF.toByte())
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
        if (content.profiles.any { profile -> profile.name.isBlank() || VpnProfiles.graphemeCount(profile.name) > PROFILE_NAME_MAX || profile.name.any { it.isISOControl() || it in BIDI } }) {
            return "This backup has an invalid profile name."
        }
        if (content.profiles.map { it.name.lowercase() }.distinct().size != content.profiles.size) {
            return "This backup has duplicate profile names."
        }
        if (content.profiles.any { it.apps.values.any { id -> id != DIRECT && id != BLOCK && id !in routeIds } }) {
            return "This backup references a missing route."
        }
        if (content.filter.apps.keys.any { it.isBlank() }) return "This backup has an invalid DNS filter."
        if (content.subscriptions.size > 100) return "This backup has too many subscriptions."
        content.subscriptions.forEach { sub ->
            if (runCatching { app.taildots.vpn.config.Subscriptions.validateUrl(sub.url) }.isFailure) {
                return "This backup has an invalid subscription."
            }
        }
        content.routes.forEach { route ->
            if (route.name.isBlank() || route.name.any { it.isISOControl() }) return "This backup has an invalid route name."
            when (route.kind) {
                ROUTE_KIND_WIREGUARD -> if (!route.needsConfig && route.wg == null) return "This backup has an invalid WireGuard route."
                ROUTE_KIND_OPENVPN -> if (!route.needsConfig && route.ovpn == null) return "This backup has an invalid OpenVPN route."
                ROUTE_KIND_SHADOWSOCKS -> if (!route.needsConfig && route.ss == null) return "This backup has an invalid Shadowsocks route."
                ROUTE_KIND_SOCKS5 -> if (!route.needsConfig && route.socks5 == null) return "This backup has an invalid SOCKS5 route."
                ROUTE_KIND_CONFIG -> if (!route.needsConfig && route.config == null) return "This backup has an invalid imported config route."
            }
            if (route.kind == ROUTE_KIND_PROVIDER && route.providerProtocol != null &&
                route.providerProtocol !in setOf("auto", "wireguard", "openvpn", "openvpn_tcp", "openvpn_udp")
            ) return "This backup has an invalid provider route."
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

    fun restorePreview(content: BackupContent, existing: VpnSetup?): RestorePreview {
        val keep = keepCurrentSetup(content, existing)
        return RestorePreview(
            routeCount = content.routes.size,
            profileCount = content.profiles.size,
            appChoices = content.profiles.sumOf { it.apps.size },
            websites = content.profiles.sumOf { it.sites.size },
            ownServers = content.routes.count { it.kind in setOf(ROUTE_KIND_WIREGUARD, ROUTE_KIND_OPENVPN, ROUTE_KIND_SHADOWSOCKS, ROUTE_KIND_CONFIG) },
            needsConfig = content.routes.count { it.needsConfig },
            weakRoutes = weakRoutes(content),
            sharedSuffixes = sharedSuffixes(content),
            providers = content.routes.filter { it.kind == ROUTE_KIND_PROVIDER }.mapNotNull { it.provider }.distinct(),
            hasTailscale = content.routes.any { it.kind == ROUTE_KIND_TAILNET || it.kind == ROUTE_KIND_TAILSCALE_EXIT },
            hasSocks5 = content.routes.any { it.kind == ROUTE_KIND_SOCKS5 },
            wifiNote = restoreWifiNote(content),
            keepAvailable = keep.available,
            keepReason = keep.reason,
            keptProfileName = keep.profileName,
            existingUntouched = existing == null || existing.profiles.size <= 1 && existing.routes.isEmpty() && existing.onNet.isEmpty() && existing.onWifi.isEmpty(),
        )
    }

    data class RestorePreview(
        val routeCount: Int,
        val profileCount: Int,
        val appChoices: Int,
        val websites: Int,
        val ownServers: Int,
        val needsConfig: Int,
        val weakRoutes: List<String>,
        val sharedSuffixes: List<String>,
        val providers: List<String>,
        val hasTailscale: Boolean,
        val hasSocks5: Boolean,
        val wifiNote: String?,
        val keepAvailable: Boolean,
        val keepReason: String?,
        val keptProfileName: String?,
        val existingUntouched: Boolean,
    )

    data class KeepPlan(val available: Boolean, val reason: String? = null, val profileName: String? = null, val setup: VpnSetup? = null)

    private fun weakRoutes(content: BackupContent): List<String> = content.routes.mapNotNull { route ->
        val why = when (route.kind) {
            ROUTE_KIND_OPENVPN -> route.ovpn?.let { Manual.weakness(it) }
            ROUTE_KIND_SHADOWSOCKS -> route.ss?.let { Manual.weakness(it) }
            ROUTE_KIND_CONFIG -> route.config?.takeIf { it.insecure }?.let { "This config turns off certificate checks" }
            else -> null
        }
        if (why == null) null else sanitizeName(route.name)
    }

    private fun sharedSuffixes(content: BackupContent): List<String> {
        val keys = content.profiles.flatMap { it.sites.keys }.distinct()
        return keys.filter { Sites.sharedEnding(it) }.map { sanitizeName(it) }
    }

    fun sanitizeName(raw: String): String {
        val clean = raw.filterNot { it.isISOControl() || it in BIDI }.trim().take(48)
        return clean.ifBlank { "Route" }
    }

    fun hasWeakRoute(content: BackupContent, routeId: String): Boolean = content.routes.any { route ->
        route.id == routeId && when (route.kind) {
            ROUTE_KIND_OPENVPN -> route.ovpn?.let { Manual.weakness(it) } != null
            ROUTE_KIND_SHADOWSOCKS -> route.ss?.let { Manual.weakness(it) } != null
            ROUTE_KIND_CONFIG -> route.config?.insecure == true
            else -> false
        }
    }

    fun keepCurrentSetup(content: BackupContent, existing: VpnSetup?): KeepPlan {
        if (existing == null) return KeepPlan(false, "There is no current setup to keep.")
        if (existing.routes.isEmpty() && existing.profiles.size <= 1 && existing.onNet.isEmpty() && existing.onWifi.isEmpty()) {
            return KeepPlan(false, "There is no current setup to keep.")
        }
        val restored = toSetup(content, existing)
        val baseName = "Before restore"
        val taken = restored.profiles.map { it.name.lowercase() }.toSet()
        val name = if (baseName.lowercase() !in taken) baseName else (1..MAX_PROFILES).map { "$baseName $it" }.firstOrNull { it.lowercase() !in taken }
            ?: return KeepPlan(false, "Keeping the current setup would make more than $MAX_PROFILES profiles.")
        val routeIds = restored.routes.map { it.id }.toSet()
        val usedNames = restored.routes.map { it.name.lowercase() }.toMutableSet()
        val keptRoutes = mutableListOf<VpnRoute>()
        val remap = mutableMapOf<String, String>()
        for (route in existing.routes) {
            var id = route.id
            var n = 1
            while (id in routeIds || keptRoutes.any { it.id == id }) { id = "${route.id}-kept${if (n == 1) "" else n}"; n++ }
            var name = route.name
            n = 1
            while (name.lowercase() in usedNames) { name = "${route.name} (${n})"; n++ }
            usedNames += name.lowercase()
            remap[route.id] = id
            keptRoutes += route.copy(id = id, name = name)
        }
        val active = existing.activeProfile ?: VpnProfile("kept-current", name)
        val remapId = { old: String? -> old?.let { remap[it] ?: it } }
        if (restored.profiles.size + 1 > MAX_PROFILES) {
            return KeepPlan(false, "Keeping the current setup would make more than $MAX_PROFILES profiles.")
        }
        val kept = active.copy(
            id = if (restored.profiles.any { it.id == active.id }) "kept-current" else active.id,
            name = name,
            defaultRouteId = remapId(active.defaultRouteId),
            apps = active.apps.mapValues { (_, id) -> remapId(id) ?: id },
            sites = active.sites.mapValues { (_, id) -> remapId(id) ?: id },
        )
        val merged = restored.copy(
            routes = restored.routes + keptRoutes,
            profiles = restored.profiles + kept,
        )
        val encoded = runCatching { encode(build(merged, includeKeys = true, appVersion = "")).size }.getOrDefault(MAX + 1)
        if (encoded > MAX) return KeepPlan(false, "Keeping the current setup would make the backup too large.")
        return KeepPlan(true, null, name, merged)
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
                socks5 = route.socks5?.let { it.copy(needsConfirmation = true, allowUdp = false) },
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
            tailnetDnsCopy = null,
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
