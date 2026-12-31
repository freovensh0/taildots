package app.taildots.vpn

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class DnsFiltersTest {
    @Test
    fun builtInFiltersAndOwnServerValidation() {
        assertEquals("AdGuard DNS", Filters.get("adguard")?.name)
        assertEquals("94.140.14.14", Filters.get("adguard")?.ip)
        assertEquals("nextdns", Filters.all.first { it.id == "nextdns" }.id)
        assertTrue(Filters.validNextDns("abc123"))
        assertFalse(Filters.validNextDns(""))
        assertFalse(Filters.validNextDns("abc-123"))
        assertFalse(Filters.validNextDns("a".repeat(33)))
        val doh = Filters.own("https://dns.example/dns-query")!!
        assertEquals("dns.example", doh.ip)
        assertEquals(443, doh.port)
        assertEquals("/dns-query", doh.path)
        assertEquals("dns.example", doh.tls)
        assertTrue(Filters.byName(doh))
        val dot = Filters.own("tls://dns.example")!!
        assertEquals(853, dot.port)
        assertNull(dot.path)
        val plain = Filters.own("9.9.9.9")!!
        assertTrue(plain.plain)
        assertNull(plain.tls)
        assertNull(Filters.own("tls://dns.example/path"))
        assertNull(Filters.own("http://dns.example"))
        assertNull(Filters.own("https://2001:db8::1"))
        assertNull(Filters.own("https://bad host/query"))
        assertNull(Filters.own("https://dns.example:99999/query"))
    }

    @Test
    fun filterScopesAndThroughSemantics() {
        val none = VpnFilter()
        assertFalse(none.applied)
        assertFalse(none.through("com.app"))
        val next = VpnFilter(id = "nextdns", value = "abc123", routes = true, directApps = true)
        assertNotNull(next.server())
        assertTrue(next.applied)
        assertTrue(next.through("com.app"))
        assertFalse(next.copy(apps = mapOf("com.app" to false)).through("com.app"))
        val plainOwn = VpnFilter(id = Filters.OWN, value = "9.9.9.9", direct = true)
        assertTrue(plainOwn.server()!!.plain)
        assertFalse(plainOwn.applied == false)
        assertFalse(plainOwn.through("x"))
    }

    @Test
    fun compilerUsesFilterForRoutesAndReplacesProviderDns() {
        val setup = VpnSetup(
            routes = listOf(
                VpnRoute("wg", "Home", ROUTE_KIND_WIREGUARD, wg = WgPeer(
                    "Home", "mF9u0q6f0K4jV1lB8sW2nQ7cR3tY5xZ9aB2cD4eF6gH=", listOf("10.5.0.2/32"),
                    "aB3cD4eF6gH7iJ8kL9mN0oP1qR2sT3uV4wX5yZ6aB7c=", endpoint = "185.0.0.1:51820",
                    allowedIps = listOf("0.0.0.0/0"), dns = listOf("1.1.1.1"),
                )),
                VpnRoute("ov", "Office", ROUTE_KIND_OPENVPN, ovpn = OvpnProfile(
                    "Office",
                    "client\ndev tun\nproto udp\nremote 185.0.0.2 1194\nauth-user-pass\nremote-cert-tls server\ncipher AES-256-GCM\nauth SHA256\n<ca>\n-----BEGIN CERTIFICATE-----\nAA==\n-----END CERTIFICATE-----\n</ca>",
                    "u", "p",
                )),
            ),
            profiles = listOf(VpnProfile("default", "Default", defaultRouteId = "wg")),
            filter = VpnFilter(id = "quad9", routes = true),
        )
        val root = Json.parseToJsonElement(Compiler().compile(CompileInput(setup, "app.taildots"))).jsonObject
        val servers = root["dns"]!!.jsonObject["servers"]!!.jsonArray.map { it.jsonObject }
        val wgDns = servers.first { it["tag"]?.jsonPrimitive?.content == "dns-r-wg" }
        assertEquals("9.9.9.9", wgDns["server"]!!.jsonPrimitive.content)
        assertEquals("r-wg", wgDns["detour"]!!.jsonPrimitive.content)
        assertTrue(servers.none { it["tag"]?.jsonPrimitive?.content == "dns-r-wg" && it["server"]?.jsonPrimitive?.content == "1.1.1.1" })
        assertEquals("dns-r-wg", root["dns"]!!.jsonObject["final"]!!.jsonPrimitive.content)

        val off = setup.copy(filter = setup.filter.copy(routes = false))
        val offRoot = Json.parseToJsonElement(Compiler().compile(CompileInput(off, "app.taildots"))).jsonObject
        val offServers = offRoot["dns"]!!.jsonObject["servers"]!!.jsonArray.map { it.jsonObject }
        assertTrue(offServers.any { it["tag"]?.jsonPrimitive?.content == "dns-r-wg" && it["server"]?.jsonPrimitive?.content == "1.1.1.1" })
    }

    @Test
    fun directDefaultAndDirectAppsFilteringHonorsOverrides() {
        val setup = VpnSetup(
            routes = listOf(VpnRoute("wg", "Home", ROUTE_KIND_WIREGUARD, wg = WgPeer(
                "Home", "mF9u0q6f0K4jV1lB8sW2nQ7cR3tY5xZ9aB2cD4eF6gH=", listOf("10.5.0.2/32"),
                "aB3cD4eF6gH7iJ8kL9mN0oP1qR2sT3uV4wX5yZ6aB7c=", endpoint = "185.0.0.1:51820",
                allowedIps = listOf("0.0.0.0/0"), dns = listOf("1.1.1.1"),
            ))),
            profiles = listOf(VpnProfile(
                "default", "Default", defaultRouteId = DIRECT,
                apps = mapOf("com.direct" to DIRECT, "com.keep" to DIRECT, "com.through" to DIRECT),
            )),
            filter = VpnFilter(id = "quad9", direct = true, directApps = false, apps = mapOf("com.through" to true)),
        )
        val root = Json.parseToJsonElement(Compiler().compile(CompileInput(setup, "app.taildots"))).jsonObject
        val servers = root["dns"]!!.jsonObject["servers"]!!.jsonArray.map { it.jsonObject }
        assertTrue(servers.any { it["tag"]?.jsonPrimitive?.content == "dns-filter" && it["server"]?.jsonPrimitive?.content == "9.9.9.9" })
        assertEquals("dns-filter", root["dns"]!!.jsonObject["final"]!!.jsonPrimitive.content)
        val tun = root["inbounds"]!!.jsonArray.single().jsonObject
        val excluded = tun["exclude_package"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertFalse("com.through" in excluded)
        assertTrue("com.keep" in excluded || "com.keep" !in excluded)
        val routeRules = root["route"]!!.jsonObject["rules"]!!.jsonArray.map { it.jsonObject }
        assertTrue(routeRules.any { it["package_name"].toString().contains("com.through") && it["outbound"]?.jsonPrimitive?.content == "direct" })
        val dnsRules = root["dns"]!!.jsonObject["rules"]!!.jsonArray.map { it.jsonObject }
        assertTrue(dnsRules.any { it["package_name"].toString().contains("com.through") && it["server"]?.jsonPrimitive?.content == "dns-filter" })

        val noDirectApps = setup.copy(
            profiles = listOf(setup.profiles.single().copy(defaultRouteId = "wg", apps = emptyMap())),
            filter = setup.filter.copy(apps = emptyMap(), directApps = false),
        )
        val offRoot = Json.parseToJsonElement(Compiler().compile(CompileInput(noDirectApps, "app.taildots"))).jsonObject
        val offServers = offRoot["dns"]!!.jsonObject["servers"]!!.jsonArray.map { it.jsonObject }
        assertTrue(offServers.none { it["tag"]?.jsonPrimitive?.content == "dns-filter" })
    }

    @Test
    fun invalidSavedFilterFailsClosed() {
        val setup = VpnSetup(
            profiles = listOf(VpnProfile("default", "Default", defaultRouteId = DIRECT)),
            filter = VpnFilter(id = "nextdns", value = "bad-id", routes = true),
        )
        try {
            Compiler().compile(CompileInput(setup, "app.taildots"))
            fail("Expected filter rejection")
        } catch (e: VpnCompileException) {
            assertTrue(e.message.orEmpty().contains("NextDNS"))
        }
        val own = setup.copy(filter = VpnFilter(id = Filters.OWN, value = "http://bad", routes = true))
        try {
            Compiler().compile(CompileInput(own, "app.taildots"))
            fail("Expected own server rejection")
        } catch (e: VpnCompileException) {
            assertTrue(e.message.orEmpty().contains("own DNS server"))
        }
    }

    private val key = "mF9u0q6f0K4jV1lB8sW2nQ7cR3tY5xZ9aB2cD4eF6gH="
    private val peerKey = "aB3cD4eF6gH7iJ8kL9mN0oP1qR2sT3uV4wX5yZ6aB7c="
    private val certPem = "-----BEGIN CERTIFICATE-----\nAA==\n-----END CERTIFICATE-----"

    private fun wg(id: String = "wg", allowed: List<String> = listOf("0.0.0.0/0"), dns: List<String> = listOf("1.1.1.1")) = VpnRoute(
        id, "Home", ROUTE_KIND_WIREGUARD, wg = WgPeer(
            "Home", key, listOf("10.5.0.2/32"), peerKey, endpoint = "185.0.0.1:51820",
            allowedIps = allowed, dns = dns,
        ),
    )

    private fun parse(config: String) = Json.parseToJsonElement(config).jsonObject

    private fun servers(root: kotlinx.serialization.json.JsonObject) =
        root["dns"]!!.jsonObject["servers"]!!.jsonArray.map { it.jsonObject }

    private fun dnsRules(root: kotlinx.serialization.json.JsonObject) =
        root["dns"]!!.jsonObject["rules"]!!.jsonArray.map { it.jsonObject }

    private fun routeRules(root: kotlinx.serialization.json.JsonObject) =
        root["route"]!!.jsonObject["rules"]!!.jsonArray.map { it.jsonObject }

    private fun excluded(root: kotlinx.serialization.json.JsonObject) =
        root["inbounds"]!!.jsonArray.single().jsonObject["exclude_package"]!!.jsonArray.map { it.jsonPrimitive.content }

    @Test
    fun everyBuiltInDefinitionAndOwnServerParsingEdges() {
        val expected = mapOf(
            "adguard" to Triple("AdGuard DNS", "94.140.14.14", "dns.adguard-dns.com"),
            "adguard-family" to Triple("AdGuard DNS Family", "94.140.14.15", "family.adguard-dns.com"),
            "cloudflare-security" to Triple("Cloudflare 1.1.1.2", "1.1.1.2", "security.cloudflare-dns.com"),
            "cloudflare-family" to Triple("Cloudflare 1.1.1.3", "1.1.1.3", "family.cloudflare-dns.com"),
            "nextdns" to Triple("NextDNS", "45.90.28.0", "dns.nextdns.io"),
            "quad9" to Triple("Quad9", "9.9.9.9", "dns.quad9.net"),
        )
        assertEquals(expected.keys.toList(), Filters.all.map { it.id })
        expected.forEach { (id, values) ->
            val d = Filters.get(id)!!
            assertEquals(values.first, d.name)
            assertEquals(values.second, d.ip)
            assertEquals(values.third, d.tls)
            assertEquals(if (id == "nextdns") null else values.third, d.privateDns)
        }
        assertEquals("Ads and trackers", Filters.get("adguard")!!.blocks)
        assertEquals("What your NextDNS profile blocks", Filters.get("nextdns")!!.blocks)
        val next = VpnFilter(id = "nextdns", value = "  abc123  ")
        assertEquals("abc123", next.value.trim())
        assertEquals("/abc123", next.server()!!.path)
        assertEquals("abc123.dns.nextdns.io", next.server()!!.privateDns)
        assertEquals("45.90.28.0", next.server()!!.ip)
        assertEquals(443, next.server()!!.port)
        assertNull(VpnFilter(id = "nextdns", value = "bad-id").server())
        val doh = Filters.own("https://dns.example:8443/custom-1")!!
        assertEquals("dns.example", doh.ip)
        assertEquals(8443, doh.port)
        assertEquals("/custom-1", doh.path)
        assertEquals("dns.example", doh.tls)
        assertNull(doh.privateDns)
        val dohIp = Filters.own("https://1.1.1.1")!!
        assertEquals("1.1.1.1", dohIp.ip)
        assertNull(dohIp.tls)
        assertEquals("/dns-query", dohIp.path)
        val dot = Filters.own("tls://dns.example:8853")!!
        assertEquals(8853, dot.port)
        assertEquals("dns.example", dot.tls)
        assertEquals("dns.example", dot.privateDns)
        assertNull(dot.path)
        val plain = Filters.own(" 9.9.9.9 ")!!
        assertTrue(plain.plain)
        assertEquals(53, plain.port)
        assertNull(plain.privateDns)
        for (bad in listOf(
            "", "dns.example", "ftp://dns.example", "https://", "https://dns.example:0/x",
            "https://dns.example:65536/x", "https://256.1.1.1/x", "tls://1.1.1.1/path",
            "https://-bad.example/x", "https://bad..example/x", "https://dns.example/" + "a".repeat(1025), "https://bad_host.example/x",
        )) {
            assertNull(bad, Filters.own(bad))
        }
    }

    @Test
    fun selectionFirstChoiceNoneAndScopeHelpers() {
        val none = VpnFilter()
        val chosen = none.chosen("quad9")
        assertEquals("quad9", chosen.id)
        assertTrue(chosen.routes)
        val kept = chosen.copy(routes = false, direct = true, directApps = true, apps = mapOf("com.a" to false)).chosen("adguard")
        assertFalse(kept.routes)
        assertTrue(kept.direct)
        assertTrue(kept.directApps)
        assertEquals(mapOf("com.a" to false), kept.apps)
        val cleared = kept.chosen(null)
        assertNull(cleared.id)
        assertTrue(cleared.direct)
        assertEquals(mapOf("com.a" to false), cleared.apps)
        assertFalse(cleared.applied)
        val own = VpnFilter().chosen(Filters.OWN, " tls://dns.example ")
        assertEquals(Filters.OWN, own.id)
        assertEquals("tls://dns.example", own.value)
        assertTrue(own.routes)

        val filter = VpnFilter(id = "quad9", routes = false, direct = true, directApps = true)
        val apps = mapOf("com.a" to DIRECT, "com.b" to DIRECT, "com.c" to "route")
        assertTrue(filter.appliedFor(DIRECT, apps))
        assertTrue(filter.appliedFor("route", apps))
        assertFalse(filter.copy(direct = false, directApps = false).appliedFor("route", apps))
        assertFalse(filter.copy(direct = false, directApps = false).appliedFor("route", emptyMap()))
        assertFalse(filter.copy(direct = false).appliedFor(DIRECT, apps.filterValues { it != DIRECT }))
        assertTrue(filter.copy(direct = false, apps = mapOf("com.a" to false, "com.b" to true)).appliedFor("route", apps))
        assertFalse(filter.copy(direct = false, apps = mapOf("com.a" to false)).appliedFor("route", emptyMap()))
        assertFalse(filter.copy(direct = false, apps = mapOf("com.a" to true)).appliedFor("route", emptyMap()))
        assertEquals(setOf("com.a", "com.b"), filter.throughPackages(apps))
        assertEquals(setOf("com.b"), filter.copy(apps = mapOf("com.a" to false)).throughPackages(apps))
        assertTrue(filter.throughAssigned("com.a", apps))
        assertFalse(filter.throughAssigned("com.c", apps))
        assertFalse(filter.throughAssigned("com.a", apps.filterValues { it != DIRECT }))
        assertTrue(filter.filtersDirectDefault(DIRECT))
        assertFalse(filter.filtersDirectDefault("route"))
        assertFalse(VpnFilter().filtersDirectDefault(DIRECT))
        assertFalse(VpnFilter(id = Filters.OWN, value = "http://bad", routes = true).appliedFor(DIRECT, apps))
    }

    @Test
    fun providerRouteReplacesBlockingDnsAndRestoresWhenOff() {
        val provider = VpnRoute(
            "p1", "Nord", ROUTE_KIND_PROVIDER, provider = "nord",
            providerLocation = app.taildots.vpn.provider.ProviderLocation("nord", countryCode = "SE", country = "Sweden"),
        )
        val server = app.taildots.vpn.provider.ProviderServer("se1", "se1.example", "185.0.0.1", peerKey, 12)
        val link = app.taildots.vpn.provider.WgProviderLink(
            server,
            WgPeer("se1", key, listOf("10.5.0.2/32"), peerKey, endpoint = "185.0.0.1:51820", allowedIps = listOf("0.0.0.0/0"), dns = listOf("103.86.96.100")),
        )
        fun setup(filter: VpnFilter, options: Map<String, Map<String, String>> = mapOf("nord" to mapOf("protect" to "on"))) = VpnSetup(
            routes = listOf(provider),
            profiles = listOf(VpnProfile("default", "Default", defaultRouteId = "p1")),
            providerOptions = options,
            filter = filter,
        )
        fun compile(s: VpnSetup) = parse(
            Compiler().compile(
                CompileInput(s, "app.taildots", providerLinks = mapOf("p1" to app.taildots.vpn.provider.ResolvedProvider("nord", link, "103.86.96.108", 0, 1280))),
            ),
        )
        val withBlocking = compile(setup(VpnFilter()))
        assertTrue(servers(withBlocking).any { it["tag"]?.jsonPrimitive?.content == "dns-r-p1" && it["server"]?.jsonPrimitive?.content == "103.86.96.108" })
        val withFilter = compile(setup(VpnFilter(id = "quad9", routes = true)))
        val filtered = servers(withFilter).single { it["tag"]?.jsonPrimitive?.content == "dns-r-p1" }
        assertEquals("9.9.9.9", filtered["server"]!!.jsonPrimitive.content)
        assertEquals("r-p1", filtered["detour"]!!.jsonPrimitive.content)
        assertTrue(servers(withFilter).none { it["server"]?.jsonPrimitive?.content == "103.86.96.108" })
        assertTrue(servers(withFilter).none { it["server"]?.jsonPrimitive?.content == "103.86.96.100" })
        assertEquals("dns-r-p1", withFilter["dns"]!!.jsonObject["final"]!!.jsonPrimitive.content)
        val off = compile(setup(VpnFilter(id = "quad9", routes = false)))
        assertTrue(servers(off).any { it["tag"]?.jsonPrimitive?.content == "dns-r-p1" && it["server"]?.jsonPrimitive?.content == "103.86.96.108" })
    }

    @Test
    fun directDefaultOnlyAppliesWithDirectDefaultAndWebsiteDirectUsesFilter() {
        val setup = VpnSetup(
            routes = listOf(wg()),
            profiles = listOf(VpnProfile(
                "default", "Default", defaultRouteId = "wg",
                sites = mapOf("direct.example.com" to DIRECT, "routed.example.com" to "wg", "blocked.example.com" to BLOCK),
            )),
            filter = VpnFilter(id = "quad9", direct = true, routes = false),
        )
        val routedDefault = parse(Compiler().compile(CompileInput(setup, "app.taildots")))
        assertTrue(servers(routedDefault).none { it["tag"]?.jsonPrimitive?.content == "dns-filter" })
        assertTrue(routeRules(routedDefault).any { it["domain_suffix"].toString().contains("direct.example.com") && it["outbound"]?.jsonPrimitive?.content == DIRECT })
        assertTrue(dnsRules(routedDefault).any { it["domain_suffix"].toString().contains("direct.example.com") && it["server"]?.jsonPrimitive?.content == "local" })

        val directSetup = setup.copy(profiles = listOf(setup.profiles.single().copy(defaultRouteId = DIRECT)))
        val root = parse(Compiler().compile(CompileInput(directSetup, "app.taildots")))
        assertTrue(servers(root).any { it["tag"]?.jsonPrimitive?.content == "dns-filter" && it["server"]?.jsonPrimitive?.content == "9.9.9.9" })
        assertEquals("dns-filter", root["dns"]!!.jsonObject["final"]!!.jsonPrimitive.content)
        assertTrue(dnsRules(root).any { it["domain_suffix"].toString().contains("direct.example.com") && it["server"]?.jsonPrimitive?.content == "dns-filter" })
        assertTrue(dnsRules(root).any { it["domain_suffix"].toString().contains("routed.example.com") && it["server"]?.jsonPrimitive?.content == "dns-r-wg" })
        assertTrue(routeRules(root).any { it["domain"]?.jsonPrimitive?.content == "blocked.example.com" && it["action"]?.jsonPrimitive?.content == "reject" })
        assertTrue(dnsRules(root).any { it["domain"]?.jsonPrimitive?.content == "blocked.example.com" && it["action"]?.jsonPrimitive?.content == "reject" })
        val blockedIndex = routeRules(root).indexOfFirst { it["domain"]?.jsonPrimitive?.content == "blocked.example.com" }
        val directIndex = routeRules(root).indexOfFirst { it["domain_suffix"].toString().contains("direct.example.com") }
        assertTrue(blockedIndex >= 0 && directIndex > blockedIndex)
    }

    @Test
    fun directAppsThroughOutsideOverridesAndSharedRules() {
        val gateway = object : VpnCompanionGateway {
            val installed = mapOf("com.through" to 1, "com.outside" to 2, "com.blocked" to 3)
            override fun isInstalled(packageName: String) = packageName in installed
            override fun identity(packageName: String) = AppIdentity("a".repeat(64), emptySet())
            override fun uid(packageName: String) = installed[packageName]
            override fun packagesForUid(uid: Int) = installed.filterValues { it == uid }.keys.toList()
            override fun isListening(port: Int) = true
            override fun socketOwnerUid(protocol: Int, local: java.net.InetSocketAddress, remote: java.net.InetSocketAddress): Int? = null
        }
        val setup = VpnSetup(
            routes = listOf(wg()),
            profiles = listOf(VpnProfile(
                "default", "Default", defaultRouteId = "wg",
                apps = mapOf("com.through" to DIRECT, "com.outside" to DIRECT, "com.blocked" to DIRECT),
                appSigners = mapOf("com.through" to "a".repeat(64), "com.outside" to "a".repeat(64), "com.blocked" to "a".repeat(64)),
            )),
            filter = VpnFilter(id = "quad9", routes = false, direct = false, directApps = true, apps = mapOf("com.outside" to false)),
        )
        val plan = VpnApps.plan(setup, setup.activeProfile!!, gateway, lockdown = false, selfPackage = "app.taildots")
        assertEquals(listOf("com.outside"), plan.exclusions)
        val root = parse(Compiler().compile(CompileInput(setup, "app.taildots", apps = gateway, deviceApps = true)))
        val excluded = excluded(root)
        assertFalse("com.through" in excluded)
        assertTrue("com.outside" in excluded)
        assertTrue(routeRules(root).any { it["package_name"].toString().contains("com.through") && it["outbound"]?.jsonPrimitive?.content == DIRECT })
        assertTrue(dnsRules(root).any { it["package_name"].toString().contains("com.through") && it["server"]?.jsonPrimitive?.content == "dns-filter" })
        assertFalse(dnsRules(root).any { it["package_name"].toString().contains("com.outside") && it["server"]?.jsonPrimitive?.content == "dns-filter" })
        assertTrue(servers(root).any { it["tag"]?.jsonPrimitive?.content == "dns-filter" })
        val explicit = setup.copy(filter = VpnFilter(id = "quad9", routes = false, direct = false, directApps = false, apps = mapOf("com.through" to true)))
        val explicitPlan = VpnApps.plan(explicit, explicit.activeProfile!!, gateway, lockdown = false, selfPackage = "app.taildots")
        assertEquals(setOf("com.outside", "com.blocked"), explicitPlan.exclusions.toSet())
        val off = setup.copy(filter = VpnFilter())
        val offPlan = VpnApps.plan(off, off.activeProfile!!, gateway, lockdown = false, selfPackage = "app.taildots")
        assertEquals(setOf("com.through", "com.outside", "com.blocked"), offPlan.exclusions.toSet())
        val offRoot = parse(Compiler().compile(CompileInput(off, "app.taildots", apps = gateway, deviceApps = true)))
        assertTrue(servers(offRoot).none { it["tag"]?.jsonPrimitive?.content == "dns-filter" })
        assertTrue(excluded(offRoot).containsAll(listOf("com.through", "com.outside", "com.blocked")))
    }

    @Test
    fun blockedAppDnsRefusedBeforeFilterAndRouteOwnDnsPreservedOutsideFilterScope() {
        val setup = VpnSetup(
            routes = listOf(wg("wg"), wg("other")),
            profiles = listOf(VpnProfile(
                "default", "Default", defaultRouteId = "wg",
                apps = mapOf("com.blocked" to BLOCK, "com.other" to "other"),
                appSigners = mapOf("com.blocked" to "a".repeat(64), "com.other" to "a".repeat(64)),
            )),
            filter = VpnFilter(id = "quad9", routes = true, directApps = true),
        )
        val root = parse(Compiler().compile(CompileInput(setup, "app.taildots")))
        val rules = dnsRules(root)
        val blockIndex = rules.indexOfFirst { it["package_name"].toString().contains("com.blocked") && it["action"]?.jsonPrimitive?.content == "reject" }
        val otherIndex = rules.indexOfFirst { it["package_name"].toString().contains("com.other") }
        assertTrue(blockIndex >= 0 && otherIndex > blockIndex)
        assertEquals("dns-r-other", rules[otherIndex]["server"]!!.jsonPrimitive.content)
        assertEquals("r-other", servers(root).single { it["tag"]?.jsonPrimitive?.content == "dns-r-other" }["detour"]!!.jsonPrimitive.content)
        assertTrue(servers(root).none { it["tag"]?.jsonPrimitive?.content == "dns-r-other" && it["server"]?.jsonPrimitive?.content == "1.1.1.1" })
    }

    @Test
    fun ownServerAndNextDnsFilterUseTlsDetailsAndBootResolver() {
        val setup = VpnSetup(
            routes = listOf(wg()),
            profiles = listOf(VpnProfile("default", "Default", defaultRouteId = "wg")),
            filter = VpnFilter(id = Filters.OWN, value = "https://dns.example/custom", routes = true),
        )
        val root = parse(Compiler().compile(CompileInput(setup, "app.taildots")))
        val server = servers(root).single { it["tag"]?.jsonPrimitive?.content == "dns-r-wg" }
        assertEquals("https", server["type"]!!.jsonPrimitive.content)
        assertEquals("dns.example", server["server"]!!.jsonPrimitive.content)
        assertEquals("443", server["server_port"]!!.jsonPrimitive.content)
        assertEquals("/custom", server["path"]!!.jsonPrimitive.content)
        assertEquals("dns.example", server["tls"]!!.jsonObject["server_name"]!!.jsonPrimitive.content)
        assertEquals("r-wg", server["detour"]!!.jsonPrimitive.content)
        assertEquals("boot-r-wg", server["domain_resolver"]!!.jsonPrimitive.content)
        val boot = servers(root).single { it["tag"]?.jsonPrimitive?.content == "boot-r-wg" }
        assertEquals("udp", boot["type"]!!.jsonPrimitive.content)
        assertEquals("9.9.9.9", boot["server"]!!.jsonPrimitive.content)
        assertEquals("r-wg", boot["detour"]!!.jsonPrimitive.content)

        val plain = parse(Compiler().compile(CompileInput(setup.copy(filter = VpnFilter(id = Filters.OWN, value = "9.9.9.9", routes = true)), "app.taildots")))
        val plainServer = servers(plain).single { it["tag"]?.jsonPrimitive?.content == "dns-r-wg" }
        assertEquals("udp", plainServer["type"]!!.jsonPrimitive.content)
        assertEquals("53", plainServer["server_port"]!!.jsonPrimitive.content)
        assertNull(plainServer["tls"])
        assertNull(plainServer["domain_resolver"])
    }

    @Test
    fun filterAddressReachabilityAndTailnetAndPrivateRangesFailClosed() {
        val tailnetSetup = VpnSetup(
            routes = listOf(VpnRoute("ts", "Tailnet", ROUTE_KIND_TAILNET), wg()),
            profiles = listOf(VpnProfile("default", "Default", defaultRouteId = "ts", apps = mapOf("com.example.app" to "wg"))),
            filter = VpnFilter(id = Filters.OWN, value = "https://node.example.ts.net", routes = true),
        )
        val loopback = app.taildots.core.TailscaleLoopback("127.0.0.1:41000", "tsnet", "secret")
        val status = app.taildots.core.TailnetStatus(state = "running", signedIn = true, magicDnsSuffix = "example.ts.net", ranges = listOf("100.64.0.0/10"))
        val tailnetRoot = parse(Compiler().compile(CompileInput(tailnetSetup, "app.taildots", tailscale = app.taildots.vpn.TailscaleCompileContext(loopback, status))))
        val tailnetFilter = servers(tailnetRoot).single { it["tag"]?.jsonPrimitive?.content == "dns-r-wg" }
        assertEquals(TS_TAG, tailnetFilter["detour"]!!.jsonPrimitive.content)
        assertEquals("ts-tailnet-dns", tailnetFilter["domain_resolver"]!!.jsonPrimitive.content)

        val privateUncovered = VpnSetup(
            routes = listOf(wg("wg", allowed = listOf("0.0.0.0/0"))),
            profiles = listOf(VpnProfile("default", "Default", defaultRouteId = DIRECT)),
            filter = VpnFilter(id = Filters.OWN, value = "192.168.1.53", routes = false, direct = true),
        )
        try {
            Compiler().compile(CompileInput(privateUncovered, "app.taildots"))
            fail("Expected uncovered private filter failure")
        } catch (e: VpnCompileException) {
            assertTrue(e.message.orEmpty().contains("Own DNS server"))
            assertTrue(e.message.orEmpty().contains("private range"))
        }
        val tailnetUncovered = VpnSetup(
            routes = listOf(wg()),
            profiles = listOf(VpnProfile("default", "Default", defaultRouteId = DIRECT)),
            filter = VpnFilter(id = Filters.OWN, value = "100.64.0.53", routes = false, direct = true),
        )
        try {
            Compiler().compile(CompileInput(tailnetUncovered, "app.taildots"))
            fail("Expected tailnet filter failure")
        } catch (e: VpnCompileException) {
            assertTrue(e.message.orEmpty().contains("tailnet"))
        }
    }
}
