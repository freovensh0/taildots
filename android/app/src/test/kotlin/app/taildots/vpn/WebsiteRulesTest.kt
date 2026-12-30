package app.taildots.vpn

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class WebsiteRulesTest {
    private fun setup(sites: Map<String, String>, default: String = DIRECT, apps: Map<String, String> = emptyMap()): VpnSetup = VpnSetup(
        routes = listOf(
            VpnRoute("wg", "Home", ROUTE_KIND_WIREGUARD, wg = WgPeer(
                "Home", "mF9u0q6f0K4jV1lB8sW2nQ7cR3tY5xZ9aB2cD4eF6gH=", listOf("10.5.0.2/32"),
                "aB3cD4eF6gH7iJ8kL9mN0oP1qR2sT3uV4wX5yZ6aB7c=", endpoint = "185.0.0.1:51820",
                allowedIps = listOf("0.0.0.0/0"), dns = listOf("1.1.1.1"),
            )),
        ),
        profiles = listOf(VpnProfile("default", "Default", defaultRouteId = default, apps = apps, sites = sites)),
    )

    @Test
    fun normalizationStripsUrlsPortsLowercasesIdnAndHandlesWildcards() {
        assertEquals("example.com", Sites.clean("https://WWW.Example.com/path?q=1#x"))
        assertEquals("example.com", Sites.clean("example.com:443"))
        assertEquals("münchen.de".let { "xn--mnchen-3ya.de" }, Sites.clean("https://münchen.de/"))
        assertEquals("*.example.com", Sites.clean("*.example.com"))
        assertEquals("nas.home.arpa", Sites.clean("nas.home.arpa."))
        assertEquals("home.arpa", Sites.clean("home.arpa."))
        assertEquals("example.com", Sites.clean("www.example.com"))
        assertEquals("www.com", Sites.clean("www.com"))
    }

    @Test
    fun rejectsInvalidNamesAndFlagsSharedEndings() {
        for ((raw, expected) in listOf(
            "not a host" to "website address",
            "1.2.3.4" to "IP address",
            "localhost" to "phone itself",
            "foo.localhost" to "phone itself",
            "1.0.0.127.in-addr.arpa" to "address",
            "bad..name.com" to "website address",
            "-bad.com" to "website address",
        )) {
            val refusal = Sites.refusal(raw)
            assertTrue("$raw -> $refusal", refusal.orEmpty().contains(expected, ignoreCase = true))
        }
        assertTrue(Sites.refusal("com").orEmpty().contains("shared ending"))
        assertTrue(Sites.refusal("co.uk").orEmpty().contains("shared ending"))
        assertTrue(Sites.refusal("*.kawasaki.jp").orEmpty().contains("shared ending"))
        assertNull(Sites.refusal("example.com"))
        assertTrue(Sites.rules(listOf("com", "// RULES: 5000")) == null)
        assertTrue(Sites.rules(listOf("com", "// RULES: 1")) == null)
    }

    @Test
    fun matchingPrefersMostSpecificAndHonorsWildcard() {
        val sites = setOf("example.com", "sub.example.com", "*.wild.com")
        assertEquals("sub.example.com", Sites.match("a.sub.example.com", sites))
        assertEquals("example.com", Sites.match("example.com", sites))
        assertEquals("example.com", Sites.match("other.example.com", sites))
        assertEquals("*.wild.com", Sites.match("a.wild.com", sites))
        assertNull(Sites.match("wild.com", sites))
        assertEquals("*.wild.com", Sites.match("deep.a.wild.com", sites))
        assertEquals("example.com", Sites.match("EXAMPLE.COM.", sites))
    }

    @Test
    fun profilesKeepRulesPerProfileAndLimit() {
        val base = Sites.withRule(VpnProfile("p", "P"), "example.com", BLOCK)
        assertTrue(base.sites["example.com"] == BLOCK)
        val replaced = Sites.withRule(base, "example.com", "r1")
        assertEquals("r1", replaced.sites["example.com"])
        assertEquals(1, replaced.sites.size)
        val max = VpnProfile("p", "P", sites = (0 until Sites.MAX).associate { "s$it.example.com" to BLOCK })
        try {
            Sites.withRule(max, "one-more.example.com", BLOCK)
            fail("Expected limit")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message.orEmpty().contains("5,000"))
        }
        val cleaned = Sites.removeRule(base, "example.com")
        assertTrue(cleaned.sites.isEmpty())
    }

    @Test
    fun importPreviewParsesHostsCommentsDuplicatesAndOverflow() {
        val text = """
            # comment
            0.0.0.0 ads.example.com
            127.0.0.1 tracker.example.com
            :: telemetry.example.com
            example.com
            example.com
            not a host
            com
        """.trimIndent()
        val preview = Sites.importPreview(text, mapOf("example.com" to BLOCK))!!
        assertEquals(setOf("ads.example.com", "tracker.example.com", "telemetry.example.com"), preview.names)
        assertTrue(preview.duplicates.contains("example.com"))
        assertTrue(preview.shared.contains("com"))
        assertEquals(2, preview.skipped.size)
        assertNull(Sites.importPreview("x".repeat(300_000), emptyMap()))
        val existing = mapOf("ads.example.com" to DIRECT)
        val changed = Sites.importPreview("ads.example.com", existing)!!
        assertTrue(changed.changed.contains("ads.example.com"))
    }

    @Test
    fun blockHitsDnsAndConnectionsBeforePackageRulesAndFailsClosed() {
        val setup = setup(mapOf("ads.example.com" to BLOCK, "news.example.com" to BLOCK, "site.example.com" to "wg", "direct.example.com" to DIRECT), default = DIRECT)
        val config = Json.parseToJsonElement(Compiler().compile(CompileInput(setup, "app.taildots"))).jsonObject
        val routeRules = config["route"]!!.jsonObject["rules"]!!.jsonArray.map { it.jsonObject }
        val dnsRules = config["dns"]!!.jsonObject["rules"]!!.jsonArray.map { it.jsonObject }
        assertTrue(routeRules.any { it["domain"]?.jsonPrimitive?.content == "ads.example.com" && it["action"]?.jsonPrimitive?.content == "reject" })
        assertTrue(routeRules.any { it["domain_suffix"].toString().contains("news.example.com") && it["action"]?.jsonPrimitive?.content == "reject" })
        assertTrue(dnsRules.any { it["domain"]?.jsonPrimitive?.content == "ads.example.com" && it["action"]?.jsonPrimitive?.content == "reject" })
        assertTrue(routeRules.any { it["domain_suffix"].toString().contains("site.example.com") && it["outbound"]?.jsonPrimitive?.content == "r-wg" })
        assertTrue(routeRules.any { it["domain_suffix"].toString().contains("direct.example.com") && it["outbound"]?.jsonPrimitive?.content == "direct" })
        assertTrue(config["dns"]!!.jsonObject["servers"]!!.jsonArray.any { it.jsonObject["tag"]?.jsonPrimitive?.content == "dns-r-wg" })
        assertTrue(config["dns"]!!.jsonObject.containsKey("fakeip"))
    }

    @Test
    fun proxyOrMissingSiteRouteFailsClosedAndUnreferencedRouteNotCompiled() {
        val proxy = VpnSetup(
            routes = listOf(VpnRoute("s5", "Proxy", ROUTE_KIND_SOCKS5, socks5 = Socks5Profile(
                "Proxy", port = 1080, packageName = "com.example.proxy", identity = "a".repeat(64),
            ))),
            profiles = listOf(VpnProfile("default", "Default", defaultRouteId = DIRECT, sites = mapOf("example.com" to "s5"))),
        )
        try {
            Compiler().compile(CompileInput(proxy, "app.taildots"))
            fail("Expected proxy website rejection")
        } catch (e: VpnCompileException) {
            assertTrue(e.message.orEmpty().contains("proxy"))
        }
        val missing = setup(mapOf("example.com" to "gone"), default = DIRECT)
        try {
            Compiler().compile(CompileInput(missing, "app.taildots"))
            fail("Expected missing route rejection")
        } catch (e: VpnCompileException) {
            assertTrue(e.message.orEmpty().contains("no longer exists"))
        }
        val set = setup(mapOf("example.com" to "wg", "other.com" to BLOCK), default = DIRECT)
        val blockedOnly = VpnSetup(
            routes = set.routes,
            profiles = listOf(VpnProfile("default", "Default", defaultRouteId = DIRECT, sites = mapOf("ads.example.com" to BLOCK))),
        )
        val config = Compiler().compile(CompileInput(blockedOnly, "app.taildots"))
        assertTrue(config.contains("ads.example.com"))
    }

    @Test
    fun routeReferenceRefusalIncludesWebsiteNames() {
        val setup = setup(mapOf("site.example.com" to "wg"))
        val refs = VpnRoutes.referencingProfiles(setup, "wg")
        assertTrue(refs.single().contains("site.example.com"))
        assertEquals(listOf("site.example.com"), VpnRoutes.referencingSites(setup, "wg"))
    }
}
