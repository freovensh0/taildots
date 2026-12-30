package app.taildots.vpn

import app.taildots.vpn.provider.OvpnProviderLink
import app.taildots.vpn.provider.ProviderLocation
import app.taildots.vpn.provider.ProviderServer
import app.taildots.vpn.provider.ResolvedProvider
import app.taildots.vpn.provider.SsHop
import app.taildots.vpn.provider.Vmess
import app.taildots.vpn.provider.WgProviderLink
import app.taildots.vpn.provider.Disguise
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ProviderCompilerTest {
    private val key = "mF9u0q6f0K4jV1lB8sW2nQ7cR3tY5xZ9aB2cD4eF6gH="
    private val peerKey = "aB3cD4eF6gH7iJ8kL9mN0oP1qR2sT3uV4wX5yZ6aB7c="
    private val server = ProviderServer("se1", "se1.example", "185.0.0.1", peerKey, 12, "Malmo", "SE")
    private val location = ProviderLocation("nord", countryCode = "SE", country = "Sweden")

    private fun setup(route: VpnRoute, options: Map<String, Map<String, String>> = emptyMap()): VpnSetup = VpnSetup(
        routes = listOf(route),
        profiles = listOf(VpnProfile("default", "Default", defaultRouteId = route.id)),
        activeProfileId = "default",
        providerOptions = options,
    )

    private fun wgLink(mtu: Int = 1280, ss: SsHop? = null, disguise: Disguise? = null) = WgProviderLink(
        server,
        WgPeer(
            name = server.name,
            privateKey = key,
            address = listOf("10.5.0.2/32"),
            publicKey = peerKey,
            endpoint = "185.0.0.1:51820",
            allowedIps = listOf("0.0.0.0/0"),
            dns = listOf("103.86.96.100"),
            mtu = mtu,
        ),
        ss = ss,
        disguise = disguise,
    )

    private fun compile(setup: VpnSetup, link: app.taildots.vpn.provider.ProviderLink, dns: String? = null, junk: Int = 0, mtu: Int = 1280): String =
        Compiler().compile(
            CompileInput(
                setup = setup,
                selfPackage = "app.taildots",
                providerLinks = mapOf(
                    "r1" to ResolvedProvider("nord", link, dns, junk, mtu),
                ),
            ),
        )

    @Test
    fun providerWireGuardEmitsEndpointMtuJunkAndBlockingDns() {
        val route = VpnRoute("r1", "Nord", ROUTE_KIND_PROVIDER, provider = "nord", providerLocation = location)
        val config = compile(setup(route, mapOf("nord" to mapOf("protect" to "on", "junk" to "on"))), wgLink(), dns = "103.86.96.108", junk = 5, mtu = 1360)
        val root = Json.parseToJsonElement(config).jsonObject
        val endpoint = root["endpoints"]!!.jsonArray.single().jsonObject
        assertEquals("wireguard", endpoint["type"]!!.jsonPrimitive.content)
        assertEquals("1360", endpoint["mtu"]!!.jsonPrimitive.content)
        assertEquals("5", endpoint["junk"]!!.jsonPrimitive.content)
        val peer = endpoint["peers"]!!.jsonArray.single().jsonObject
        assertEquals("185.0.0.1", peer["address"]!!.jsonPrimitive.content)
        assertEquals("51820", peer["port"]!!.jsonPrimitive.content)
        val servers = root["dns"]!!.jsonObject["servers"]!!.jsonArray.map { it.jsonObject }
        assertTrue(servers.any { it["server"]?.jsonPrimitive?.content == "103.86.96.108" })
        assertEquals("r-r1", root["route"]!!.jsonObject["final"]!!.jsonPrimitive.content)
    }

    @Test
    fun providerVmessAndShadowsocksHopsCompileAsDetours() {
        val route = VpnRoute("r1", "IVPN", ROUTE_KIND_PROVIDER, provider = "ivpn", providerLocation = ProviderLocation("ivpn"))
        val v2 = compile(
            setup(route),
            wgLink(disguise = Disguise(Vmess("185.0.0.2", 80, "11111111-2222-3333-4444-555555555555"), 2049)),
        )
        val v2root = Json.parseToJsonElement(v2).jsonObject
        val v2out = v2root["outbounds"]!!.jsonArray.map { it.jsonObject }
        assertTrue(v2out.any { it["type"]?.jsonPrimitive?.content == "vmess" && it["tag"]?.jsonPrimitive?.content == "v2-r-r1" })
        val v2endpoint = v2root["endpoints"]!!.jsonArray.single().jsonObject
        assertEquals("v2-r-r1", v2endpoint["detour"]?.jsonPrimitive?.content)
        assertEquals("51820", v2endpoint["peers"]!!.jsonArray.single().jsonObject["port"]!!.jsonPrimitive.content)

        val ss = SsHop("185.0.0.1", 443, "aes-256-gcm", "mullvad")
        val mull = compile(setup(route), wgLink(ss = ss))
        val mullRoot = Json.parseToJsonElement(mull).jsonObject
        val mullOut = mullRoot["outbounds"]!!.jsonArray.map { it.jsonObject }
        assertTrue(mullOut.any { it["type"]?.jsonPrimitive?.content == "shadowsocks" && it["network"]?.jsonPrimitive?.content == "udp" })
        val mullEndpoint = mullRoot["endpoints"]!!.jsonArray.single().jsonObject
        assertEquals("ss-r-r1", mullEndpoint["detour"]?.jsonPrimitive?.content)
        assertEquals("127.0.0.1", mullEndpoint["peers"]!!.jsonArray.single().jsonObject["address"]!!.jsonPrimitive.content)
    }

    @Test
    fun providerOpenVpnUsesProviderFallbackDns() {
        val route = VpnRoute("r1", "Express", ROUTE_KIND_PROVIDER, provider = "expressvpn", providerLocation = ProviderLocation("expressvpn"))
        val pem = "-----BEGIN CERTIFICATE-----\nAA==\n-----END CERTIFICATE-----"
        val profile = Manual.parseOvpn(
            "client\ndev tun\nproto udp\nremote 185.0.0.1 1195\nauth-user-pass\nremote-cert-tls server\ncipher AES-256-GCM\nauth SHA256\n<ca>\n$pem\n</ca>",
            "Express",
            "u",
            "p",
        )
        val config = compile(setup(route), OvpnProviderLink(server, profile), dns = "9.9.9.9")
        val root = Json.parseToJsonElement(config).jsonObject
        val endpoint = root["endpoints"]!!.jsonArray.single().jsonObject
        assertEquals("openvpn-client", endpoint["type"]!!.jsonPrimitive.content)
        val dnsServer = root["dns"]!!.jsonObject["servers"]!!.jsonArray.map { it.jsonObject }
            .first { it["tag"]?.jsonPrimitive?.content == "dns-ovpn-r-r1" }
        assertEquals("openvpn", dnsServer["type"]!!.jsonPrimitive.content)
        assertEquals("9.9.9.9", dnsServer["fallback_server"]!!.jsonPrimitive.content)
    }

    @Test
    fun referencedUnavailableProviderFailsClosedAndUnreferencedIsIgnored() {
        val referenced = VpnRoute("r1", "Nord", ROUTE_KIND_PROVIDER, provider = "nord", providerLocation = location)
        try {
            Compiler().compile(
                CompileInput(
                    setup = setup(referenced),
                    selfPackage = "app.taildots",
                    providerUnavailable = mapOf("r1" to "Sign in to NordVPN for Nord."),
                ),
            )
            fail("Expected provider compile failure")
        } catch (error: VpnCompileException) {
            assertTrue(error.message.orEmpty().contains("Sign in to NordVPN"))
        }
        val unreferenced = referenced.copy(id = "r-extra", name = "Unused")
        val setup = VpnSetup.fresh().copy(
            routes = listOf(unreferenced),
            profiles = listOf(VpnProfile("default", "Default", defaultRouteId = DIRECT)),
        )
        val config = Compiler().compile(setup, "app.taildots")
        assertFalse(config.contains("Unused"))
    }

    @Test
    fun limitedProviderPlanReportsOverLimit() {
        var setup = VpnSetup.fresh()
        val accounts = mapOf("nord" to """{"token":"t","key":"$key"}""")
        repeat(11) { i ->
            setup = app.taildots.vpn.provider.ProviderStore.addRoute(
                setup, "R$i", "r$i", "nord", location, null, null,
            )
        }
        val over = app.taildots.vpn.provider.ProviderStore.over(VpnSetup.fresh(), setup, accounts)
        assertEquals("nord", over?.provider)
        assertEquals(10, over?.limit)
    }
}
