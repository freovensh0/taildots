package app.taildots.vpn

import java.util.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class OwnVpnCompilerTest {
    private val key = Base64.getEncoder().encodeToString(ByteArray(32) { (it * 7 + 3).toByte() })
    private val otherKey = Base64.getEncoder().encodeToString(ByteArray(32) { (it * 11 + 5).toByte() })
    private val certPem = "-----BEGIN CERTIFICATE-----\nAA==\n-----END CERTIFICATE-----"

    private fun wgPeer(dns: List<String> = emptyList(), keepalive: Int? = 30): WgPeer = WgPeer(
        name = "WG",
        privateKey = key,
        address = listOf("10.0.0.2/32"),
        publicKey = otherKey,
        endpoint = "vpn.example.net:51820",
        allowedIps = listOf("0.0.0.0/0"),
        dns = dns,
        mtu = 1280,
        keepalive = keepalive,
    )

    private fun ovpnProfile(user: String = "u", pass: String = "p"): OvpnProfile = OvpnProfile(
        name = "OV",
        config = "client\ndev tun\nproto udp\nremote vpn.example.net 1194\nauth-user-pass\nremote-cert-tls server\ncipher AES-256-GCM\npull-filter ignore \"route-gateway\"\n<ca>\n$certPem\n</ca>\n",
        username = user,
        password = pass,
    )

    private fun ssProfile(plugin: String? = null, opts: String? = null): SsProfile = SsProfile(
        name = "SS",
        server = "ss.example.net",
        port = 8388,
        method = "aes-256-gcm",
        password = "secret",
        plugin = plugin,
        pluginOpts = opts,
    )

    private fun socksProfile(allowUdp: Boolean = false): Socks5Profile = Socks5Profile(
        name = "S5",
        port = 1080,
        packageName = "com.example.proxy",
        identity = "a".repeat(64),
        allowUdp = allowUdp,
    )

    private fun setup(defaultRouteId: String, routes: List<VpnRoute>, assignments: Map<String, String> = emptyMap()): VpnSetup =
        VpnSetup(
            routes = routes,
            profiles = listOf(VpnProfile(INITIAL_PROFILE_ID, "Default", defaultRouteId, assignments)),
            activeProfileId = INITIAL_PROFILE_ID,
        )

    private fun parse(json: String): JsonObject = Json.parseToJsonElement(json).jsonObject

    @Test
    fun wireGuardCompilesEndpointFullTunnelAndTunnelDns() {
        val route = VpnRoute("wg1", "WG", ROUTE_KIND_WIREGUARD, wg = wgPeer(dns = listOf("1.1.1.1")))
        val root = parse(Compiler().compile(setup("wg1", listOf(route)), "app.taildots"))
        val endpoint = root["endpoints"]!!.jsonArray.single().jsonObject
        assertEquals("wireguard", endpoint["type"]!!.jsonPrimitive.content)
        assertEquals("r-wg1", endpoint["tag"]!!.jsonPrimitive.content)
        assertEquals("1280", endpoint["mtu"]!!.jsonPrimitive.content)
        assertEquals(key, endpoint["private_key"]!!.jsonPrimitive.content)
        val peer = endpoint["peers"]!!.jsonArray.single().jsonObject
        assertEquals("vpn.example.net", peer["address"]!!.jsonPrimitive.content)
        assertEquals("51820", peer["port"]!!.jsonPrimitive.content)
        assertEquals("0.0.0.0/0", peer["allowed_ips"]!!.jsonArray.single().jsonPrimitive.content)
        assertEquals("30", peer["persistent_keepalive_interval"]!!.jsonPrimitive.content)
        val dns = root["dns"]!!.jsonObject
        val server = dns["servers"]!!.jsonArray.map { it.jsonObject }.single { it["tag"]?.jsonPrimitive?.content == "dns-r-wg1" }
        assertEquals("1.1.1.1", server["server"]!!.jsonPrimitive.content)
        assertEquals("r-wg1", server["detour"]!!.jsonPrimitive.content)
        assertEquals("dns-r-wg1", dns["final"]!!.jsonPrimitive.content)
        val outboundTags = root["outbounds"]!!.jsonArray.map { it.jsonObject["tag"]!!.jsonPrimitive.content }
        assertFalse(outboundTags.contains("r-wg1"))
    }

    @Test
    fun wireGuardFallsBackToQuad9AndRejectsPartialOrBrokenRoutesWhenReferenced() {
        val fallback = VpnRoute("wg1", "WG", ROUTE_KIND_WIREGUARD, wg = wgPeer(keepalive = null))
        val root = parse(Compiler().compile(setup("wg1", listOf(fallback)), "app.taildots"))
        val server = root["dns"]!!.jsonObject["servers"]!!.jsonArray.map { it.jsonObject }.single { it["tag"]?.jsonPrimitive?.content == "dns-r-wg1" }
        assertEquals("9.9.9.9", server["server"]!!.jsonPrimitive.content)
        val endpoint = root["endpoints"]!!.jsonArray.single().jsonObject
        assertEquals("25", endpoint["peers"]!!.jsonArray.single().jsonObject["persistent_keepalive_interval"]!!.jsonPrimitive.content)

        val broken = VpnRoute("wg2", "Broken WG", ROUTE_KIND_WIREGUARD, wg = wgPeer().copy(allowedIps = listOf("10.0.0.0/8")))
        try {
            Compiler().compile(setup("wg2", listOf(broken)), "app.taildots")
            fail("Expected full-tunnel rejection")
        } catch (error: VpnCompileException) {
            assertTrue(error.message.orEmpty().contains("Broken WG"))
            assertFalse(error.message.orEmpty().contains(key))
            assertFalse(error.message.orEmpty().contains("10.0.0.0/8"))
        }

        val unreferenced = setup("direct", listOf(broken), mapOf("com.example.app" to DIRECT))
        val ok = parse(Compiler().compile(unreferenced, "app.taildots"))
        assertEquals("direct", ok["route"]!!.jsonObject["final"]!!.jsonPrimitive.content)
    }

    @Test
    fun openVpnCompilesEndpointWithPullFiltersAndPushedDnsResolver() {
        val route = VpnRoute("ov1", "OV", ROUTE_KIND_OPENVPN, ovpn = ovpnProfile())
        val root = parse(Compiler().compile(setup("ov1", listOf(route)), "app.taildots"))
        val endpoint = root["endpoints"]!!.jsonArray.single().jsonObject
        assertEquals("openvpn-client", endpoint["type"]!!.jsonPrimitive.content)
        assertEquals("r-ov1", endpoint["tag"]!!.jsonPrimitive.content)
        assertFalse(endpoint.containsKey("route_no_pull"))
        val filters = endpoint["pull_filters"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("ignore", "ignore", "ignore", "ignore", "ignore", "ignore", "ignore", "ignore"), filters.map { it["action"]!!.jsonPrimitive.content })
        assertEquals(
            listOf("route ", "route-ipv6 ", "route-metric", "redirect-gateway", "redirect-private", "block-ipv6", "block-outside-dns", "route-gateway"),
            filters.map { it["text"]!!.jsonPrimitive.content },
        )
        val dns = root["dns"]!!.jsonObject
        val server = dns["servers"]!!.jsonArray.map { it.jsonObject }.single { it["type"]?.jsonPrimitive?.content == "openvpn" }
        assertEquals("r-ov1", server["endpoint"]!!.jsonPrimitive.content)
        assertEquals("9.9.9.9", server["fallback_server"]!!.jsonPrimitive.content)
        assertEquals("dns-ovpn-r-ov1", server["tag"]!!.jsonPrimitive.content)
        assertEquals("dns-ovpn-r-ov1", dns["final"]!!.jsonPrimitive.content)
    }

    @Test
    fun shadowsocksCompilesOutboundWithTunnelDnsAndPluginTcpOnly() {
        val plain = VpnRoute("ss1", "SS", ROUTE_KIND_SHADOWSOCKS, ss = ssProfile())
        val root = parse(Compiler().compile(setup("ss1", listOf(plain)), "app.taildots"))
        val outbound = root["outbounds"]!!.jsonArray.map { it.jsonObject }.single { it["tag"]?.jsonPrimitive?.content == "r-ss1" }
        assertEquals("shadowsocks", outbound["type"]!!.jsonPrimitive.content)
        assertFalse(outbound.containsKey("network"))
        val dns = root["dns"]!!.jsonObject
        val server = dns["servers"]!!.jsonArray.map { it.jsonObject }.single { it["tag"]?.jsonPrimitive?.content == "dns-r-ss1" }
        assertEquals("udp", server["type"]!!.jsonPrimitive.content)
        assertEquals("9.9.9.9", server["server"]!!.jsonPrimitive.content)
        assertEquals("r-ss1", server["detour"]!!.jsonPrimitive.content)

        val plugin = VpnRoute("ss2", "SS plugin", ROUTE_KIND_SHADOWSOCKS, ss = ssProfile("simple-obfs", "obfs=http"))
        val pluginRoot = parse(Compiler().compile(setup("ss2", listOf(plugin)), "app.taildots"))
        val pluginOut = pluginRoot["outbounds"]!!.jsonArray.map { it.jsonObject }.single { it["tag"]?.jsonPrimitive?.content == "r-ss2" }
        assertEquals("obfs-local", pluginOut["plugin"]!!.jsonPrimitive.content)
        assertEquals("tcp", pluginOut["network"]!!.jsonPrimitive.content)
        val pluginDns = pluginRoot["dns"]!!.jsonObject["servers"]!!.jsonArray.map { it.jsonObject }
            .single { it["tag"]?.jsonPrimitive?.content == "dns-r-ss2" }
        assertEquals("tcp", pluginDns["type"]!!.jsonPrimitive.content)
    }

    @Test
    fun socks5CompilesBridgeOutboundExcludesCompanionAndRejectsLockdown() {
        val route = VpnRoute("s5", "Phone", ROUTE_KIND_SOCKS5, socks5 = socksProfile())
        val input = CompileInput(
            setup = setup("s5", listOf(route)),
            selfPackage = "app.taildots",
            socksBridges = mapOf("s5" to Compiler.SocksBridge(30001, "ephemeral-user", "ephemeral-pass", false)),
        )
        val root = parse(Compiler().compile(input))
        val outbound = root["outbounds"]!!.jsonArray.map { it.jsonObject }.single { it["tag"]?.jsonPrimitive?.content == "r-s5" }
        assertEquals("socks", outbound["type"]!!.jsonPrimitive.content)
        assertEquals("127.0.0.1", outbound["server"]!!.jsonPrimitive.content)
        assertEquals("30001", outbound["server_port"]!!.jsonPrimitive.content)
        assertEquals("tcp", outbound["network"]!!.jsonPrimitive.content)
        assertFalse(outbound.containsKey("udp_over_tcp"))
        val tun = root["inbounds"]!!.jsonArray.single().jsonObject
        val excluded = tun["exclude_package"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertTrue(excluded.contains("app.taildots"))
        assertTrue(excluded.contains("com.example.proxy"))
        val rules = root["route"]!!.jsonObject["rules"]!!.jsonArray.map { it.jsonObject }
        assertTrue(rules.any { it["package_name"]?.jsonArray?.any { p -> p.jsonPrimitive.content == "com.example.proxy" } == true && it["outbound"]?.jsonPrimitive?.content == DIRECT })
        val dns = root["dns"]!!.jsonObject
        assertTrue(dns["rules"]!!.jsonArray.map { it.jsonObject }.any { it["package_name"]?.jsonArray?.any { p -> p.jsonPrimitive.content == "com.example.proxy" } == true && it["server"]?.jsonPrimitive?.content == "local" })
        val server = dns["servers"]!!.jsonArray.map { it.jsonObject }.single { it["tag"]?.jsonPrimitive?.content == "dns-r-s5" }
        assertEquals("tcp", server["type"]!!.jsonPrimitive.content)
        assertEquals("r-s5", server["detour"]!!.jsonPrimitive.content)

        val udpInput = input.copy(socksBridges = mapOf("s5" to Compiler.SocksBridge(30001, "u", "p", true)))
        val udpRoot = parse(Compiler().compile(udpInput.copy(setup = setup("s5", listOf(VpnRoute("s5", "Phone", ROUTE_KIND_SOCKS5, socks5 = socksProfile(true)))))))
        val udpOut = udpRoot["outbounds"]!!.jsonArray.map { it.jsonObject }.single { it["tag"]?.jsonPrimitive?.content == "r-s5" }
        assertEquals("true", udpOut["udp_over_tcp"]!!.jsonPrimitive.content)
        assertFalse(udpOut.containsKey("network"))

        for (bad in listOf(
            input.copy(lockdown = true),
            input.copy(socksProblems = mapOf("s5" to "The proxy app isn't installed.")),
            input.copy(socksBridges = emptyMap()),
        )) {
            try {
                Compiler().compile(bad)
                fail("Expected SOCKS5 compile failure")
            } catch (error: VpnCompileException) {
                assertTrue(error.message.orEmpty().contains("Phone"))
            }
        }
    }

    @Test
    fun multipleActiveRoutesCompileTogetherAndDefaultDirectKeepsLocalDnsForDirectApps() {
        val routes = listOf(
            VpnRoute("wg", "WG", ROUTE_KIND_WIREGUARD, wg = wgPeer()),
            VpnRoute("ov", "OV", ROUTE_KIND_OPENVPN, ovpn = ovpnProfile()),
            VpnRoute("ss", "SS", ROUTE_KIND_SHADOWSOCKS, ss = ssProfile()),
            VpnRoute("s5", "S5", ROUTE_KIND_SOCKS5, socks5 = socksProfile()),
        )
        val setup = setup(
            defaultRouteId = "wg",
            routes = routes,
            assignments = mapOf("com.example.ov" to "ov", "com.example.ss" to "ss", "com.example.s5" to "s5", "com.example.direct" to DIRECT),
        )
        val root = parse(
            Compiler().compile(
                CompileInput(
                    setup = setup,
                    selfPackage = "app.taildots",
                    socksBridges = mapOf("s5" to Compiler.SocksBridge(30002, "u", "p")),
                ),
            ),
        )
        assertEquals(2, root["endpoints"]!!.jsonArray.size)
        val outboundTags = root["outbounds"]!!.jsonArray.map { it.jsonObject["tag"]!!.jsonPrimitive.content }
        assertEquals(listOf("direct", "r-ss", "r-s5"), outboundTags)
        val dns = root["dns"]!!.jsonObject
        val dnsRules = dns["rules"]!!.jsonArray.map { it.jsonObject }
        assertTrue(dnsRules.any { rule -> rule["package_name"]?.jsonArray?.any { it.jsonPrimitive.content == "com.example.direct" } == true && rule["server"]?.jsonPrimitive?.content == "local" })
        assertTrue(dnsRules.any { rule -> rule["package_name"]?.jsonArray?.any { it.jsonPrimitive.content == "com.example.ov" } == true && rule["server"]?.jsonPrimitive?.content?.startsWith("dns-ovpn-r-ov") == true })
        assertTrue(dnsRules.any { rule -> rule["package_name"]?.jsonArray?.any { it.jsonPrimitive.content == "com.example.ss" } == true && rule["server"]?.jsonPrimitive?.content == "dns-r-ss" })
        assertTrue(dnsRules.any { rule -> rule["package_name"]?.jsonArray?.any { it.jsonPrimitive.content == "com.example.s5" } == true && rule["server"]?.jsonPrimitive?.content == "dns-r-s5" })
    }
}
