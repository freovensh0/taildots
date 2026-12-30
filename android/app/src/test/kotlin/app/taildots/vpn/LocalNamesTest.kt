package app.taildots.vpn

import app.taildots.core.TailnetStatus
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
                    TailnetDnsRoute("corp.example", listOf("10.0.0.5:53")),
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
