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
}
