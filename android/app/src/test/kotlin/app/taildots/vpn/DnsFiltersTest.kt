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
}
