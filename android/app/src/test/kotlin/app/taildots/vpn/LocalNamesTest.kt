package app.taildots.vpn

import app.taildots.core.TailnetStatus
import app.taildots.core.TailscaleLoopback
import kotlinx.serialization.json.boolean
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

class LocalNamesTest {
    private val wg = WgPeer(
        "Home", "mF9u0q6f0K4jV1lB8sW2nQ7cR3tY5xZ9aB2cD4eF6gH=", listOf("10.5.0.2/32"),
        "aB3cD4eF6gH7iJ8kL9mN0oP1qR2sT3uV4wX5yZ6aB7c=", endpoint = "185.0.0.1:51820",
        allowedIps = listOf("0.0.0.0/0"), dns = listOf("1.1.1.1"),
    )

    @Test
    fun canonicalizesAndRejectsNamesAndServers() {
        assertEquals("lan", DnsRules.canonical("LAN."))
        assertEquals("home.arpa", DnsRules.canonical("Home.Arpa\u3002"))
        assertEquals("xn--bcher-kva.lan", DnsRules.canonical("bücher.lan"))
        assertEquals("corp.example.net", DnsRules.canonical("corp.example.net"))
        assertNull(DnsRules.canonical(""))
        assertNull(DnsRules.canonical("."))
        assertNull(DnsRules.canonical("-bad.lan"))
        assertNull(DnsRules.canonical("a".repeat(64) + ".lan"))
        assertNotNull(DnsRules.refusal("localhost"))
        assertNotNull(DnsRules.refusal("foo.localhost"))
        assertNotNull(DnsRules.refusal("printer.ts.net"))
        assertNotNull(DnsRules.refusal("1.0.0.127.in-addr.arpa"))
        assertNull(DnsRules.refusal("home.arpa"))
        assertNotNull(DnsRules.publicEnding("com"))
        assertNotNull(DnsRules.publicEnding("de"))
        assertNull(DnsRules.publicEnding("lan"))
        assertNull(DnsRules.publicEnding("home.arpa"))
        assertEquals("192.168.1.1", DnsRules.server("192.168.1.1"))
        for (bad in listOf("100.100.100.100", "255.255.255.255", "0.1.2.3", "127.0.0.1", "224.0.0.1", "2001:db8::1", "host.lan", "192.168.1.1:53", "1.2.3", "256.1.1.1")) {
            assertNull(bad, DnsRules.server(bad))
        }
    }

    @Test
    fun validatesDuplicatesLimitAndTunnelReachability() {
        val setup = VpnSetup(
            routes = listOf(VpnRoute("wg", "Home", ROUTE_KIND_WIREGUARD, wg = wg)),
            profiles = listOf(VpnProfile("default", "Default", defaultRouteId = "wg")),
        )
        val valid = DnsRule("lan", "192.168.1.1", "wg")
        assertNull(DnsRules.validate(valid, setup))
        val duplicate = DnsRules.withRule(setup, valid)
        assertTrue(DnsRules.validate(valid, duplicate).orEmpty().contains("already have a rule"))
        val many = setup.copy(dnsRules = (0 until DnsRules.MAX).map { DnsRule("r$it.lan", "192.168.1.1", "wg") })
        assertTrue(DnsRules.validate(DnsRule("new.lan", "192.168.1.1", "wg"), many).orEmpty().contains("32"))
        val wrongKind = setup.copy(routes = listOf(VpnRoute("ov", "Office", ROUTE_KIND_OPENVPN)))
        assertNotNull(DnsRules.validate(DnsRule("lan", "192.168.1.1", "ov"), wrongKind))
        val narrow = setup.copy(routes = listOf(VpnRoute("wg2", "Home2", ROUTE_KIND_WIREGUARD, wg = wg.copy(allowedIps = listOf("10.0.0.0/8")))))
        assertNotNull(DnsRules.validate(DnsRule("lan", "192.168.1.1", "wg2"), narrow))
    }

    @Test
    fun compilerAnswersLocallyRoutesConnectionAndFailsClosed() {
        val setup = VpnSetup(
            routes = listOf(VpnRoute("wg", "Home", ROUTE_KIND_WIREGUARD, wg = wg)),
            profiles = listOf(VpnProfile("default", "Default", defaultRouteId = DIRECT, sites = mapOf("printer.lan" to "wg", "block.lan" to BLOCK))),
            dnsRules = listOf(DnsRule("lan", "192.168.1.1", "wg")),
        )
        val root = Json.parseToJsonElement(Compiler().compile(CompileInput(setup, "app.taildots"))).jsonObject
        val servers = root["dns"]!!.jsonObject["servers"]!!.jsonArray.map { it.jsonObject }
        val local = servers.first { it["tag"]?.jsonPrimitive?.content == "dns-local-lan" }
        assertEquals("192.168.1.1", local["server"]!!.jsonPrimitive.content)
        assertEquals("r-wg", local["detour"]!!.jsonPrimitive.content)
        val dnsRules = root["dns"]!!.jsonObject["rules"]!!.jsonArray.map { it.jsonObject }
        assertTrue(dnsRules.any { it["domain"]?.jsonPrimitive?.content == "lan" && it["server"]?.jsonPrimitive?.content == "dns-local-lan" })
        val routeRules = root["route"]!!.jsonObject["rules"]!!.jsonArray.map { it.jsonObject }
        assertTrue(routeRules.any { it["domain_suffix"]?.jsonPrimitive?.content == ".lan" && it["outbound"]?.jsonPrimitive?.content == "r-wg" })
        assertTrue(routeRules.any { it["domain"]?.jsonPrimitive?.content == "block.lan" && it["action"]?.jsonPrimitive?.content == "reject" })
        assertFalse(routeRules.any { it["domain_suffix"]?.jsonPrimitive?.content == ".printer.lan" && it["outbound"] != null })

        val broken = VpnSetup(
            routes = setup.routes,
            profiles = listOf(VpnProfile("default", "Default", defaultRouteId = DIRECT)),
            dnsRules = listOf(DnsRule("lan", "192.168.1.1", "gone")),
        )
        val brokenRoot = Json.parseToJsonElement(Compiler().compile(CompileInput(broken, "app.taildots"))).jsonObject
        val brokenRules = brokenRoot["dns"]!!.jsonObject["rules"]!!.jsonArray.map { it.jsonObject }
        assertTrue(brokenRules.any { it["domain"]?.jsonPrimitive?.content == "lan" && it["action"]?.jsonPrimitive?.content == "reject" })
        assertNotNull(DnsRules.validate(broken.dnsRules.single(), broken))
        assertNotNull(DnsRules.effective(broken, false).single().let { if (it.server.isEmpty()) it else null })
    }

    @Test
    fun mostSpecificRuleWinsAndTailnetCopyAppliesWhenConfirmedAndToggleOn() {
        val setup = VpnSetup(
            routes = listOf(VpnRoute("wg", "Home", ROUTE_KIND_WIREGUARD, wg = wg)),
            profiles = listOf(VpnProfile("default", "Default", defaultRouteId = "wg")),
            dnsRules = listOf(DnsRule("lan", "192.168.1.1", "wg"), DnsRule("printer.lan", "192.168.1.2", "wg")),
            tailnetDnsCopy = TailnetDns(
                controlUrl = "https://controlplane.tailscale.com",
                routes = listOf(
                    TailnetDnsRoute("corp.example", listOf("10.0.0.5:53"), tailnet = true),
                    TailnetDnsRoute("lan", listOf("10.0.0.6")),
                    TailnetDnsRoute("ts.net", listOf("10.0.0.7")),
                    TailnetDnsRoute("1.0.0.127.in-addr.arpa", emptyList()),
                    TailnetDnsRoute("bad.example", listOf("not-an-ip")),
                ),
            ),
        )
        val answer = DnsRules.answer("a.printer.lan", setup, true, TailnetStatus())
        assertEquals("printer.lan", answer?.names)
        assertEquals("printer.lan", DnsRules.answer("a.printer.lan", setup, true, TailnetStatus())?.names)
        val effective = DnsRules.effective(setup, true, TailnetStatus())
        assertTrue(effective.any { it.names == "corp.example" && it.server == "10.0.0.5" })
        assertEquals(1, effective.count { it.names == "lan" })
        assertFalse(effective.any { it.names == "ts.net" })
        assertFalse(effective.any { it.names == "1.0.0.127.in-addr.arpa" })
        val bad = effective.first { it.names == "bad.example" }
        assertTrue(bad.server.isEmpty())
        val off = DnsRules.effective(setup.copy(tailnetDnsToggle = false), true, TailnetStatus())
        assertFalse(off.any { it.names == "corp.example" })
        val unconfirmed = DnsRules.effective(setup.copy(tailnetDnsCopy = setup.tailnetDnsCopy!!.copy(confirmed = false)), true, TailnetStatus())
        assertTrue(unconfirmed.filter { it.names == "corp.example" }.all { it.server.isEmpty() })
    }


    private val running = TailnetStatus(
        state = "running",
        signedIn = true,
        magicDnsSuffix = "example.ts.net",
        ranges = listOf("100.64.0.0/10", "10.20.0.0/16"),
        controlUrl = "https://controlplane.tailscale.com",
    )

    @Test
    fun validatesMagicDnsRefusalTailnetReachabilityAndInlineErrors() {
        val setup = VpnSetup(
            routes = listOf(
                VpnRoute("wg", "Home", ROUTE_KIND_WIREGUARD, wg = wg),
                VpnRoute("ts", "Tailnet", ROUTE_KIND_TAILNET),
            ),
            profiles = listOf(VpnProfile("default", "Default", defaultRouteId = "wg")),
        )
        assertTrue(DnsRules.refusal("node.example.ts.net", "example.ts.net")!!.contains("Tailscale"))
        assertTrue(DnsRules.namesError(setup, "LAN", null, running) == null)
        assertTrue(DnsRules.namesError(setup, "bad name", null, running) != null)
        assertTrue(DnsRules.serverError(setup, "192.168.1.1", "wg", running) == null)
        assertTrue(DnsRules.serverError(setup, "10.20.0.5", "ts", running) == null)
        assertTrue(DnsRules.serverError(setup, "8.8.8.8", "ts", running)!!.contains("Tailnet"))
        assertTrue(DnsRules.serverError(setup, "not-ip", "wg", running) != null)
        val tailnetRule = DnsRule("corp.example", "10.20.0.5", "ts")
        assertNull(DnsRules.validate(tailnetRule, setup, tailnetStatus = running))
        assertTrue(DnsRules.validate(tailnetRule, setup, tailnetStatus = running.copy(ranges = listOf("100.64.0.0/10")))!!.contains("Tailnet"))
        assertNull(DnsRules.validate(tailnetRule, setup, tailnetStatus = null))
        assertTrue(DnsRules.storedProblem(tailnetRule, setup, running.copy(state = "stopped", signedIn = true)) == null)
    }

    @Test
    fun compilerActivatesRuleOnlyRoutesAndTailnetRuleUsesTailnetPath() {
        val setup = VpnSetup(
            routes = listOf(
                VpnRoute("wg", "Home", ROUTE_KIND_WIREGUARD, wg = wg),
                VpnRoute("ts", "Tailnet", ROUTE_KIND_TAILNET),
            ),
            profiles = listOf(VpnProfile("default", "Default", defaultRouteId = DIRECT)),
            dnsRules = listOf(DnsRule("lan", "192.168.1.1", "wg")),
            tailnetDnsCopy = TailnetDns(
                controlUrl = "https://controlplane.tailscale.com",
                magicDns = "example.ts.net",
                routes = listOf(
                    TailnetDnsRoute("corp.example", listOf("100.64.0.5:53"), tailnet = true),
                    TailnetDnsRoute("10.in-addr.arpa", listOf("100.64.0.5:53"), tailnet = true),
                    TailnetDnsRoute("skip.example", emptyList(), applies = false),
                    TailnetDnsRoute("bad.example", listOf("192.0.2.5"), tailnet = false),
                ),
            ),
        )
        val loopback = TailscaleLoopback("127.0.0.1:41000", "tsnet", "ephemeral-proxy-secret")
        val root = Json.parseToJsonElement(
            Compiler().compile(CompileInput(setup, "app.taildots", tailscale = TailscaleCompileContext(loopback, running))),
        ).jsonObject
        val endpoints = root["endpoints"]!!.jsonArray.map { it.jsonObject }
        assertTrue(endpoints.any { it["tag"]?.jsonPrimitive?.content == "r-wg" })
        val outbounds = root["outbounds"]!!.jsonArray.map { it.jsonObject }
        assertTrue(outbounds.any { it["tag"]?.jsonPrimitive?.content == TS_TAG })
        val dnsRules = root["dns"]!!.jsonObject["rules"]!!.jsonArray.map { it.jsonObject }
        assertTrue(dnsRules.any { it["domain"]?.jsonPrimitive?.content == "lan" && it["server"]?.jsonPrimitive?.content == "dns-local-lan" })
        assertTrue(dnsRules.any { it["domain"]?.jsonPrimitive?.content == "corp.example" && it["server"]?.jsonPrimitive?.content == "dns-local-corp.example" })
        val corpDns = root["dns"]!!.jsonObject["servers"]!!.jsonArray.map { it.jsonObject }.first { it["tag"]?.jsonPrimitive?.content == "dns-local-corp.example" }
        assertEquals("100.64.0.5", corpDns["server"]!!.jsonPrimitive.content)
        assertEquals(TS_TAG, corpDns["detour"]!!.jsonPrimitive.content)
        assertTrue(dnsRules.any { it["domain"]?.jsonPrimitive?.content == "10.in-addr.arpa" && it["action"]?.jsonPrimitive?.content == "reject" })
        assertTrue(dnsRules.any { it["domain"]?.jsonPrimitive?.content == "bad.example" && it["action"]?.jsonPrimitive?.content == "reject" })
        assertFalse(dnsRules.any { it["domain"]?.jsonPrimitive?.content == "skip.example" })
        val routeRules = root["route"]!!.jsonObject["rules"]!!.jsonArray.map { it.jsonObject }
        assertTrue(routeRules.any { it["domain_suffix"]?.jsonPrimitive?.content == ".corp.example" && it["outbound"]?.jsonPrimitive?.content == TS_TAG })
        assertTrue(routeRules.any { it["domain_suffix"]?.jsonPrimitive?.content == ".bad.example" && it["action"]?.jsonPrimitive?.content == "reject" })
    }

    @Test
    fun tailnetResolverFallbackOrderUnconfirmedToggleAndControlMatch() {
        val setup = VpnSetup(
            routes = listOf(VpnRoute("wg", "Home", ROUTE_KIND_WIREGUARD, wg = wg)),
            profiles = listOf(VpnProfile("default", "Default", defaultRouteId = "wg")),
            tailnetDnsCopy = TailnetDns(
                controlUrl = "https://controlplane.tailscale.com",
                routes = listOf(
                    TailnetDnsRoute(
                        "fallback.example",
                        listOf("2001:db8::53", "192.0.2.53", "100.64.0.9"),
                        resolvers = listOf(
                            TailnetDnsResolver("2001:db8::53"),
                            TailnetDnsResolver("192.0.2.53"),
                            TailnetDnsResolver("100.64.0.9", tailnet = true),
                        ),
                    ),
                    TailnetDnsRoute("public.example", listOf("192.0.2.53")),
                    TailnetDnsRoute("outside.example", listOf("10.99.0.5")),
                    TailnetDnsRoute("broken.example", listOf("not-an-ip", "192.0.2.53")),
                    TailnetDnsRoute("tailbad.example", listOf("not-an-ip", "192.0.2.53"), resolvers = listOf(TailnetDnsResolver("not-an-ip", tailnet = true), TailnetDnsResolver("192.0.2.53"))),
                ),
            ),
        )
        val effective = DnsRules.effective(setup, true, running)
        val fallback = effective.first { it.names == "fallback.example" }
        assertEquals("192.0.2.53", fallback.server)
        assertEquals("wg", fallback.viaRouteId)
        assertEquals("192.0.2.53", effective.first { it.names == "public.example" }.server)
        assertEquals("wg", effective.first { it.names == "public.example" }.viaRouteId)
        assertTrue(effective.first { it.names == "outside.example" }.server.isEmpty())
        assertEquals("192.0.2.53", effective.first { it.names == "broken.example" }.server)
        assertTrue(effective.first { it.names == "tailbad.example" }.server.isEmpty())
        val direct = setup.copy(profiles = listOf(VpnProfile("default", "Default", defaultRouteId = DIRECT)))
        assertTrue(DnsRules.effective(direct, true, running).first { it.names == "public.example" }.server.isEmpty())
        assertTrue(DnsRules.effective(setup.copy(tailnetDnsToggle = false), true, running).none { it.names == "public.example" })
        assertTrue(DnsRules.effective(setup, true, running.copy(controlUrl = "https://other.example")).none { it.names == "public.example" })
        assertTrue(DnsRules.effective(setup.copy(tailnetDnsCopy = setup.tailnetDnsCopy!!.copy(confirmed = false)), true, running).filter { it.names == "public.example" }.all { it.server.isEmpty() })
        val stopped = DnsRules.effective(setup, false, running)
        assertTrue(stopped.none { it.names == "public.example" })
    }

    @Test
    fun compilerBlockPrecedesLocalRuleAndWebsiteDirectShadowDoesNotOverride() {
        val setup = VpnSetup(
            routes = listOf(VpnRoute("wg", "Home", ROUTE_KIND_WIREGUARD, wg = wg)),
            profiles = listOf(VpnProfile("default", "Default", defaultRouteId = DIRECT, sites = mapOf("ads.lan" to BLOCK, "printer.lan" to DIRECT))),
            dnsRules = listOf(DnsRule("lan", "192.168.1.1", "wg")),
        )
        val root = Json.parseToJsonElement(Compiler().compile(CompileInput(setup, "app.taildots"))).jsonObject
        val routeRules = root["route"]!!.jsonObject["rules"]!!.jsonArray.map { it.jsonObject }
        val dnsRules = root["dns"]!!.jsonObject["rules"]!!.jsonArray.map { it.jsonObject }
        val adsRoute = routeRules.indexOfFirst { it["domain"]?.jsonPrimitive?.content == "ads.lan" && it["action"]?.jsonPrimitive?.content == "reject" }
        val lanRoute = routeRules.indexOfFirst { it["domain_suffix"]?.jsonPrimitive?.content == ".lan" && it["outbound"]?.jsonPrimitive?.content == "r-wg" }
        assertTrue(adsRoute >= 0 && lanRoute > adsRoute)
        assertTrue(dnsRules.any { it["domain"]?.jsonPrimitive?.content == "ads.lan" && it["action"]?.jsonPrimitive?.content == "reject" })
        assertFalse(routeRules.any { it["domain_suffix"]?.jsonPrimitive?.content == ".printer.lan" && it["outbound"]?.jsonPrimitive?.content == DIRECT })
        assertTrue(Sites.shadowReason(setup, "printer.lan")!!.contains("local DNS rule"))
        assertEquals("Your rule for lan will answer these names.", DnsRules.deleteTakeoverNote(DnsRule("printer.lan", "192.168.1.2", "wg"), setup.copy(dnsRules = setup.dnsRules + DnsRule("printer.lan", "192.168.1.2", "wg")), false))
        assertEquals(
            "Your tailnet's rule (10.0.0.5) will be used instead.",
            DnsRules.deleteTakeoverNote(
                DnsRule("lan", "192.168.1.1", "wg"),
                setup.copy(
                    dnsRules = listOf(DnsRule("lan", "192.168.1.1", "wg")),
                    tailnetDnsCopy = TailnetDns(
                        controlUrl = "https://controlplane.tailscale.com",
                        routes = listOf(TailnetDnsRoute("lan", listOf("10.0.0.5"), tailnet = true)),
                    ),
                ),
                true,
                running,
            ),
        )
    }

    @Test
    fun tailnetRuleSelectionUsesAdminOrderAndFailsClosedOnUnusableTailnetResolver() {
        val setup = VpnSetup(
            routes = listOf(VpnRoute("wg", "Home", ROUTE_KIND_WIREGUARD, wg = wg)),
            profiles = listOf(VpnProfile("default", "Default", defaultRouteId = "wg")),
        )
        val decision = DnsRules.tailnetDecision(
            TailnetDnsRoute(
                "corp.example",
                listOf("100.64.0.7"),
                resolvers = listOf(
                    TailnetDnsResolver("192.0.2.53"),
                    TailnetDnsResolver("100.64.0.7", tailnet = true),
                ),
            ),
            setup,
            running,
        )
        assertEquals("192.0.2.53", decision.server)
        assertEquals("wg", decision.viaRouteId)
        val broken = DnsRules.tailnetDecision(
            TailnetDnsRoute("broken.example", listOf(""), resolvers = listOf(TailnetDnsResolver(""), TailnetDnsResolver("192.0.2.53"))),
            setup,
            running,
        )
        assertTrue(broken.server.isEmpty())
        assertNotNull(broken.problem)
    }

    @Test
    fun routeReferenceRefusalIncludesLocalNameSuffixes() {
        val setup = VpnSetup(
            routes = listOf(VpnRoute("wg", "Home", ROUTE_KIND_WIREGUARD, wg = wg)),
            profiles = listOf(VpnProfile("default", "Default", defaultRouteId = "wg")),
            dnsRules = listOf(DnsRule("lan", "192.168.1.1", "wg"), DnsRule("home.arpa", "192.168.1.2", "wg")),
        )
        assertEquals(listOf("home.arpa", "lan"), DnsRules.referencingRoutes(setup, "wg"))
    }
}
