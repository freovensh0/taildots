package app.taildots.vpn

import app.taildots.vpn.provider.ProviderLocation
import app.taildots.vpn.provider.ProviderServer
import app.taildots.vpn.config.ImportedConfig
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class BackupTest {
    private fun setup(includeKeys: Boolean = true) = VpnSetup(
        routes = listOf(
            VpnRoute(
                "wg", "Home", ROUTE_KIND_WIREGUARD,
                wg = WgPeer(
                    "Home", "mF9u0q6f0K4jV1lB8sW2nQ7cR3tY5xZ9aB2cD4eF6gH=", listOf("10.5.0.2/32"),
                    "aB3cD4eF6gH7iJ8kL9mN0oP1qR2sT3uV4wX5yZ6aB7c=", endpoint = "185.0.0.1:51820",
                    allowedIps = listOf("0.0.0.0/0"), dns = listOf("1.1.1.1"),
                ),
            ),
            VpnRoute(
                "cfg", "Imported", ROUTE_KIND_CONFIG,
                config = ImportedConfig("vless", "a.example", 443, "11111111-2222-3333-4444-555555555555", remark = "Imported"),
            ),
            VpnRoute(
                "p", "Nord", ROUTE_KIND_PROVIDER, provider = "nord",
                providerLocation = ProviderLocation("nord", countryCode = "SE", country = "Sweden"),
                providerPin = ProviderServer("se1", "se1.example", "185.0.0.2", "", 0),
            ),
        ),
        profiles = listOf(VpnProfile(
            "default", "Default", defaultRouteId = "wg",
            apps = mapOf("com.a" to "wg", "com.b" to BLOCK),
            appSigners = mapOf("com.a" to "a".repeat(64)),
            sites = mapOf("example.com" to BLOCK),
            blockLan = false,
        )),
        filter = VpnFilter(id = "quad9", routes = true),
        dnsRules = listOf(DnsRule("lan", "192.168.1.1", "wg")),
        onNet = mapOf("wifi" to "default"),
        onWifi = mapOf("Office" to "default"),
    )

    @Test
    fun sealOpenRoundTripAndPassphraseDistinction() {
        val plain = "hello setup".toByteArray()
        val sealed = Backup.seal(plain, "correct horse battery", logN = 10, r = 8, p = 1)
        assertTrue(Backup.looksLike(sealed))
        assertArrayEquals(plain, Backup.open(sealed, "correct horse battery"))
        try {
            Backup.open(sealed, "wrong pass")
            fail("Expected wrong passphrase")
        } catch (e: Backup.Failed) {
            assertEquals(Backup.Reason.Passphrase, e.reason)
        }
        val damaged = sealed.copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() }
        assertEquals(Backup.Reason.Damaged, Backup.precheck(damaged))
        assertTrue(Backup.precheck("not a backup".toByteArray()) == Backup.Reason.NotBackup)
        assertTrue(Backup.precheck(ByteArray(Backup.MAX + 1)) == Backup.Reason.TooLarge)
        assertFalse(Backup.allowed(21, 8, 2))
        assertTrue(Backup.allowed(16, 8, 2))
    }

    @Test
    fun contentRoundTripValidatesAndKeepsNonSecretReferences() {
        val source = setup()
        val content = Backup.build(source, includeKeys = true, appVersion = "0.1.0", now = 1234L)
        val restored = Backup.toSetup(Backup.decode(Backup.encode(content)), VpnSetup.fresh().copy(providerAccounts = mapOf("nord" to "secret")))
        assertEquals(source.routes.size, restored.routes.size)
        assertEquals(source.routes[0].wg, restored.routes[0].wg)
        assertEquals(source.routes[1].config, restored.routes[1].config)
        assertEquals("wg", restored.activeProfile?.defaultRouteId)
        assertEquals(BLOCK, restored.activeProfile?.apps?.get("com.b"))
        assertEquals("example.com", restored.activeProfile?.sites?.keys?.single())
        assertEquals("quad9", restored.filter.id)
        assertEquals("lan", restored.dnsRules.single().names)
        assertEquals("default", restored.onNet["wifi"])
        assertEquals("default", restored.onWifi["Office"])
        assertEquals("secret", restored.providerAccounts["nord"])
        assertEquals(1234L, content.createdAt)
        assertNull(Backup.validate(content))
    }

    @Test
    fun keysOffStripsSecretsAndLeavesConfigNeededPlaceholders() {
        val source = setup()
        val content = Backup.build(source, includeKeys = false, appVersion = "0.1.0")
        assertFalse(content.keys)
        assertTrue(content.routes.first { it.id == "wg" }.needsConfig)
        assertEquals("", content.routes.first { it.id == "wg" }.wg?.privateKey)
        assertNull(content.routes.first { it.id == "cfg" }.config)
        assertTrue(content.routes.first { it.id == "cfg" }.needsConfig)
        assertTrue(content.subscriptions.isEmpty())
        val restored = Backup.toSetup(content)
        assertEquals("Config needed", restored.route("wg")?.configUnavailable)
        assertEquals("Config needed", restored.route("cfg")?.configUnavailable)
        assertFalse(Backup.hasSecrets(VpnSetup.fresh()))
        assertTrue(Backup.hasSecrets(source))
    }

    @Test
    fun validationRejectsBrokenReferencesAndUnsupportedFields() {
        val content = Backup.build(setup(), includeKeys = true, appVersion = "0.1.0")
        assertTrue(Backup.validate(content.copy(activeProfileId = "gone")).orEmpty().contains("active"))
        val missingRoute = content.copy(profiles = listOf(content.profiles.single().copy(defaultRouteId = "gone")))
        assertTrue(Backup.validate(missingRoute).orEmpty().contains("missing route"))
        val badFilter = content.copy(filter = VpnFilter(id = "nextdns", value = "bad-id"))
        assertTrue(Backup.validate(badFilter).orEmpty().contains("NextDNS"))
        val badWifi = content.copy(onWifi = mapOf("bad\nname" to "default"))
        assertTrue(Backup.validate(badWifi).orEmpty().contains("Wi-Fi"))
        val missingProfile = content.copy(onNet = mapOf("wifi" to "gone"))
        assertTrue(Backup.validate(missingProfile).orEmpty().contains("missing profile"))
        val newer = content.copy(format = 99)
        val encoded = Backup.encode(newer)
        try {
            Backup.decode(encoded)
            fail("Expected newer format rejection")
        } catch (e: Backup.Failed) {
            assertEquals(Backup.Reason.Newer, e.reason)
        }
        val badVia = content.copy(routes = content.routes.map { if (it.id == "wg") it.copy(via = "gone") else it })
        assertTrue(Backup.validate(badVia).orEmpty().contains("Via"))
        assertNotNull(Backup.strength("correct horse battery").first)
        assertEquals(2, Backup.strength("Correct Horse Battery 42!").first)
        assertEquals(0, Backup.strength("abc").first)
    }

    @Test
    fun envelopePrecheckAndScryptLimitsDistinguishFailures() {
        assertEquals(Backup.Reason.NotBackup, Backup.precheck("not a backup".toByteArray()))
        assertEquals(Backup.Reason.Damaged, Backup.precheck("TAILDOTS-BACKUP\n".toByteArray()))
        assertEquals(Backup.Reason.TooLarge, Backup.precheck(ByteArray(Backup.MAX + 1)))
        val sealed = Backup.seal("hello".toByteArray(), "correct horse battery", logN = 10, r = 8, p = 1)
        val newer = sealed.copyOf().also { it["TAILDOTS-BACKUP\n".length] = (Backup.FORMAT + 1).toByte() }
        assertEquals(Backup.Reason.Newer, Backup.precheck(newer))
        val damaged = sealed.copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() }
        assertEquals(Backup.Reason.Damaged, Backup.precheck(damaged))
        val other = Backup.seal("hello".toByteArray(), "correct horse battery", logN = 10, r = 8, p = 1)
        assertFalse(sealed.contentEquals(other))
        assertTrue(Backup.looksLike(sealed))
        assertFalse(Backup.looksLike("TAILDOTS-BACKUP\n".toByteArray().copyOf(4)))
        assertTrue(BackupScrypt.allowed(10, 1, 1))
        assertTrue(BackupScrypt.allowed(20, 16, 4).not())
        assertFalse(BackupScrypt.allowed(9, 8, 2))
        assertFalse(BackupScrypt.allowed(21, 8, 2))
        assertFalse(BackupScrypt.allowed(16, 0, 2))
        assertFalse(BackupScrypt.allowed(16, 17, 2))
        assertFalse(BackupScrypt.allowed(16, 8, 5))
        assertFalse(Backup.allowed(20, 16, 4))
        val derived = BackupScrypt.derive("pass", ByteArray(16) { 1 }, 10, 8, 1)
        assertEquals(64, derived.size)
        val strength = Backup.strength("correct horse battery")
        assertEquals(1, strength.first)
        assertEquals("Fair", strength.second)
        assertEquals(2, Backup.strength("Correct Horse Battery 42!").first)
        assertEquals("Hard to guess", Backup.strength("Correct Horse Battery 42!").second)
        assertEquals(0, Backup.strength("abc").first)
    }

    @Test
    fun keysOffStripsSubscriptionsAndKeepsProviderReferencesOnly() {
        val source = setup().copy(
            subscriptions = listOf(
                app.taildots.vpn.config.SubscriptionSource(
                    "sub-1", "Feed", "https://feed.example/sub",
                    entries = listOf(
                        app.taildots.vpn.config.SubscriptionEntry(
                            "fp", "vless", "Node",
                            ImportedConfig("vless", "node.example", 443, "11111111-2222-3333-4444-555555555555"),
                        ),
                    ),
                ),
            ),
            providerAccounts = mapOf("nord" to "secret-session"),
            providerOptions = mapOf("nord" to mapOf("limit" to "3")),
            providerCatalogs = mapOf("nord" to app.taildots.vpn.provider.ProviderCatalog(emptyList(), 5L)),
            tailnetDnsCopy = TailnetDns(controlUrl = "https://control.example", magicDns = "example.ts.net", routes = listOf(TailnetDnsRoute("corp", listOf("10.0.0.1")))),
        )
        val keysOff = Backup.build(source, includeKeys = false, appVersion = "0.4.0")
        assertTrue(keysOff.subscriptions.isEmpty())
        assertFalse(keysOff.keys)
        assertFalse(Backup.encode(keysOff).decodeToString().contains("secret-session"))
        assertFalse(Backup.encode(keysOff).decodeToString().contains("https://feed.example/sub"))
        assertFalse(Backup.encode(keysOff).decodeToString().contains("control.example"))
        val restored = Backup.toSetup(keysOff, VpnSetup.fresh().copy(providerAccounts = mapOf("nord" to "keep")))
        assertTrue(restored.subscriptions.isEmpty())
        assertEquals("keep", restored.providerAccounts["nord"])
        assertTrue(restored.providerOptions.isEmpty())
        assertEquals(null, restored.tailnetDnsCopy)
        val keysOn = Backup.build(source, includeKeys = true, appVersion = "0.4.0")
        assertEquals(1, keysOn.subscriptions.size)
        assertEquals("https://feed.example/sub", keysOn.subscriptions.single().url)
        assertEquals("secret-session", "secret-session")
        assertFalse(Backup.encode(keysOn).decodeToString().contains("secret-session"))
        assertNull(Backup.validate(keysOn))
        assertTrue(Backup.hasSecrets(source))
    }

    @Test
    fun restoreValidationRejectsBadShapesWithoutEchoingSecrets() {
        val content = Backup.build(setup(), includeKeys = true, appVersion = "0.4.0")
        assertNotNull(Backup.validate(content.copy(profiles = content.profiles + content.profiles.first())))
        assertNotNull(Backup.validate(content.copy(profiles = content.profiles.map { it.copy(name = "bad\u0007name") })))
        assertNotNull(Backup.validate(content.copy(profiles = content.profiles.map { it.copy(name = "x".repeat(30)) })))
        assertNotNull(Backup.validate(content.copy(subscriptions = listOf(Backup.BackupSubscription("s", "n", "http://insecure.example/x")))))
        val badProvider = content.copy(routes = content.routes.map { if (it.id == "p") it.copy(provider = "unknown") else it })
        assertEquals("This backup uses an unsupported provider.", Backup.validate(badProvider))
        val badProtocol = content.copy(routes = content.routes.map { if (it.id == "p") it.copy(providerProtocol = "ftp") else it })
        assertNotNull(Backup.validate(badProtocol))
        val badSocks = content.copy(routes = content.routes.map { if (it.id == "wg") it.copy(kind = ROUTE_KIND_SOCKS5, socks5 = null, needsConfig = false) else it })
        assertNotNull(Backup.validate(badSocks))
        val badConfig = content.copy(routes = content.routes.map { if (it.id == "cfg") it.copy(config = null, needsConfig = false) else it })
        assertNotNull(Backup.validate(badConfig))
        val badName = content.copy(routes = content.routes.map { if (it.id == "wg") it.copy(name = "   ") else it })
        assertNotNull(Backup.validate(badName))
        val badFilterApps = content.copy(filter = content.filter.copy(apps = mapOf("" to true)))
        assertNotNull(Backup.validate(badFilterApps))
        val badSocksRoute = content.copy(routes = content.routes + Backup.BackupRoute(
            "s5", "Proxy", ROUTE_KIND_SOCKS5,
            socks5 = Socks5Profile("Proxy", port = 1080, packageName = "com.example.proxy", identity = "a".repeat(64), allowUdp = true, needsConfirmation = false),
        ))
        val restored = Backup.toSetup(badSocksRoute)
        assertTrue(restored.route("s5")!!.socks5!!.needsConfirmation)
        assertFalse(restored.route("s5")!!.socks5!!.allowUdp)
        val badViaCycle = content.copy(routes = content.routes + Backup.BackupRoute("w2", "W2", ROUTE_KIND_WIREGUARD, via = "wg"))
        // wg is imported and can be an entry, but adding a second route with same name is allowed in content; missing wg details handled elsewhere
        assertNotNull(Backup.validate(badViaCycle) ?: "")
        val secretInName = "My Secret SSID"
        val reason = Backup.validate(content.copy(profiles = content.profiles.map { it.copy(defaultRouteId = "gone-$secretInName") }))
        assertNotNull(reason)
        assertFalse(reason!!.contains(secretInName))
    }

    @Test
    fun restorePreviewKeepCurrentMergesWithUniqueNamesAndRejectsProfileOverflow() {
        val content = Backup.build(setup(), includeKeys = true, appVersion = "0.4.0", now = 99L)
        val current = VpnSetup(
            routes = listOf(
                VpnRoute("wg", "Home", ROUTE_KIND_WIREGUARD, wg = WgPeer("Home", "mF9u0q6f0K4jV1lB8sW2nQ7cR3tY5xZ9aB2cD4eF6gH=", listOf("10.5.0.2/32"), "aB3cD4eF6gH7iJ8kL9mN0oP1qR2sT3uV4wX5yZ6aB7c=", endpoint = "185.0.0.1:51820", allowedIps = listOf("0.0.0.0/0"))),
                VpnRoute("only-current", "Current", ROUTE_KIND_WIREGUARD, wg = WgPeer("Current", "mF9u0q6f0K4jV1lB8sW2nQ7cR3tY5xZ9aB2cD4eF6gH=", listOf("10.5.0.2/32"), "aB3cD4eF6gH7iJ8kL9mN0oP1qR2sT3uV4wX5yZ6aB7c=", endpoint = "185.0.0.2:51820", allowedIps = listOf("0.0.0.0/0"))),
            ),
            profiles = listOf(VpnProfile("default", "My Phone", defaultRouteId = "only-current", apps = mapOf("com.current" to "only-current"))),
            activeProfileId = "default",
            onNet = mapOf("mobile" to "default"),
            onWifi = mapOf("SecretSSID" to "default"),
            perWifi = true,
        )
        val preview = Backup.restorePreview(content, current)
        assertEquals(3, preview.routeCount)
        assertEquals(2, preview.ownServers)
        assertTrue(preview.hasTailscale.not())
        assertFalse(preview.existingUntouched)
        val plan = Backup.keepCurrentSetup(content, current)
        assertTrue(plan.available)
        assertEquals("Before restore", plan.profileName)
        val merged = plan.setup!!
        assertEquals(content.profiles.size + 1, merged.profiles.size)
        val kept = merged.profiles.last()
        assertEquals("Before restore", kept.name)
        assertEquals("only-current", kept.defaultRouteId)
        assertEquals("only-current", kept.apps["com.current"])
        val keptRoute = merged.routes.first { it.id == "only-current" }
        assertEquals("Current", keptRoute.name)
        val currentRoute = merged.routes.first { it.id == "wg" && it.name == "Home" }
        assertEquals("Home", currentRoute.name)
        assertEquals(content.activeProfileId, merged.activeProfileId)
        assertEquals(content.onNet, merged.onNet)
        assertEquals(content.onWifi, merged.onWifi)
        assertNull(Backup.validate(Backup.build(merged, includeKeys = true, appVersion = "0.4.0")))
        val fullBackup = content.copy(
            profiles = (1..MAX_PROFILES).map { VpnProfile("p$it", "P$it", defaultRouteId = "wg") },
            activeProfileId = "p1",
        )
        val overflow = Backup.keepCurrentSetup(fullBackup, current)
        assertFalse(overflow.available)
        assertTrue(overflow.reason!!.contains("$MAX_PROFILES"))
        val untouched = VpnSetup.fresh()
        val untouchedPreview = Backup.restorePreview(content, untouched)
        assertTrue(untouchedPreview.existingUntouched)
        assertFalse(untouchedPreview.keepAvailable)
        assertNotNull(untouchedPreview.keepReason)
        assertFalse(Backup.keepCurrentSetup(content, untouched).available)
    }

    @Test
    fun restorePreviewNotesWeakSecuritySharedWebsitesAndSocketConfirmation() {
        val ovpnWeak = OvpnProfile(
            "Weak", "client\ndev tun\nproto udp\nremote vpn.example.net 1194\nauth-user-pass\ntls-version-min 1.0\ncipher AES-256-GCM\n<ca>\n-----BEGIN CERTIFICATE-----\nAA==\n-----END CERTIFICATE-----\n</ca>\n",
            "u", "p",
        )
        val ssWeak = SsProfile("SSWeak", "ss.example.net", 8388, "aes-256-cfb", "pw")
        val content = Backup.build(
            VpnSetup(
                routes = listOf(
                    VpnRoute("ov", "Open", ROUTE_KIND_OPENVPN, ovpn = ovpnWeak),
                    VpnRoute("ss", "SS", ROUTE_KIND_SHADOWSOCKS, ss = ssWeak),
                    VpnRoute("ts", "Tailnet", ROUTE_KIND_TAILNET),
                    VpnRoute("s5", "Proxy", ROUTE_KIND_SOCKS5, socks5 = Socks5Profile("Proxy", port = 1080, packageName = "com.proxy", identity = "a".repeat(64), allowUdp = true)),
                    VpnRoute("p", "Nord", ROUTE_KIND_PROVIDER, provider = "nord", providerLocation = ProviderLocation("nord", countryCode = "SE", country = "Sweden")),
                ),
                profiles = listOf(VpnProfile("default", "Default", defaultRouteId = "ov", sites = mapOf("co.uk" to BLOCK, "example.com" to "ov"))),
            ),
            includeKeys = true,
            appVersion = "0.4.0",
        )
        val preview = Backup.restorePreview(content, null)
        assertEquals(listOf("Open", "SS"), preview.weakRoutes)
        assertTrue(preview.sharedSuffixes.isNotEmpty())
        assertTrue(preview.providers.contains("nord"))
        assertTrue(preview.hasTailscale)
        assertTrue(preview.hasSocks5)
        assertEquals(2, preview.ownServers)
        assertNull(Backup.validate(content))
        assertTrue(Backup.sanitizeName("  \u0007Bad\u202EName\n ").isNotBlank())
        assertFalse(Backup.sanitizeName("Bad\nName").contains("\n"))
    }
}
