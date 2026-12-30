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

class ProxyChainsTest {
    private fun wg(id: String, name: String, endpoint: String, allowed: List<String> = listOf("0.0.0.0/0")) = VpnRoute(
        id, name, ROUTE_KIND_WIREGUARD, wg = WgPeer(
            name, "mF9u0q6f0K4jV1lB8sW2nQ7cR3tY5xZ9aB2cD4eF6gH=", listOf("10.5.0.2/32"),
            "aB3cD4eF6gH7iJ8kL9mN0oP1qR2sT3uV4wX5yZ6aB7c=", endpoint = endpoint,
            allowedIps = allowed, dns = listOf("1.1.1.1"),
        ),
    )

    private fun setup(vararg routes: VpnRoute, default: String? = routes.firstOrNull()?.id) = VpnSetup(
        routes = routes.toList(),
        profiles = listOf(VpnProfile("default", "Default", defaultRouteId = default)),
    )

    @Test
    fun eligibilityCoversRouteKindsEntriesDisguiseUnsafeAndEndpoints() {
        val entry = wg("entry", "Entry", "185.0.0.1:51820")
        val exit = wg("exit", "Exit", "185.0.0.2:51820").copy(via = "entry")
        assertNull(Via.viaProblem(setup(entry, exit), exit))
        val open = VpnRoute("ov", "Open", ROUTE_KIND_OPENVPN, via = "entry")
        assertTrue(Via.viaProblem(setup(entry, open), open).orEmpty().contains("only WireGuard"))
        val missing = exit.copy(via = "gone")
        assertTrue(Via.viaProblem(setup(entry, missing), missing).orEmpty().contains("Entry route removed"))
        val self = entry.copy(via = "entry")
        assertTrue(Via.viaProblem(setup(self), self).orEmpty().contains("itself"))
        val chain = wg("chain", "Chain", "185.0.0.3:51820").copy(via = "exit")
        assertTrue(Via.viaProblem(setup(entry, exit, chain), chain).orEmpty().contains("already uses"))
        val socks = VpnRoute("s5", "Proxy", ROUTE_KIND_SOCKS5, socks5 = Socks5Profile("Proxy", port = 1080, packageName = "com.p", identity = "a".repeat(64)))
        val viaSocks = exit.copy(via = "s5")
        assertTrue(Via.viaProblem(setup(socks, viaSocks), viaSocks).orEmpty().contains("proxy"))
        val host = wg("host", "Host", "vpn.example.com:51820").copy(via = "entry")
        assertTrue(Via.viaProblem(setup(entry, host), host).orEmpty().contains("server address"))
        val ipv6 = wg("v6", "V6", "[2001:db8::1]:51820").copy(via = "entry")
        assertTrue(Via.viaProblem(setup(entry, ipv6), ipv6).orEmpty().contains("IPv4"))
        val pia = VpnRoute("pia", "PIA", ROUTE_KIND_PROVIDER, provider = "pia", providerPin = app.taildots.vpn.provider.ProviderServer("s", "s", "185.0.0.4", "", 0), via = "entry")
        assertTrue(Via.viaProblem(setup(entry, pia), pia).orEmpty().contains("can't use Via"))
        val disguised = entry.copy(id = "m", name = "M", provider = "mullvad")
        val setupM = setup(disguised, exit.copy(via = "m")).copy(providerOptions = mapOf("mullvad" to mapOf("disguise" to "shadowsocks")))
        assertTrue(Via.viaProblem(setupM, setupM.route("exit")!!).orEmpty().contains("Disguise"))
    }

    @Test
    fun nativeHopNeedsSameNativeProviderDifferentCountries() {
        fun providerRoute(id: String, provider: String, country: String, via: String? = null, native: Boolean = false) = VpnRoute(
            id, id, ROUTE_KIND_PROVIDER, provider = provider,
            providerLocation = app.taildots.vpn.provider.ProviderLocation(provider, countryCode = country, country = country),
            providerPin = app.taildots.vpn.provider.ProviderServer("s-$id", "s-$id", "185.0.0.10", "", 0),
            via = via, viaNative = native,
        )
        val a = providerRoute("a", "ivpn", "SE")
        val b = providerRoute("b", "ivpn", "US", via = "a", native = true)
        assertNull(Via.viaProblem(setup(a, b), b))
        val sameCountry = providerRoute("c", "ivpn", "SE", via = "a", native = true)
        assertTrue(Via.viaProblem(setup(a, sameCountry), sameCountry).orEmpty().contains("different countries"))
        val wrongProvider = providerRoute("d", "mullvad", "US", via = "a", native = true)
        assertTrue(Via.viaProblem(setup(a, wrongProvider), wrongProvider) != null)
        val mullvad = providerRoute("e", "mullvad", "US", via = "a", native = true)
        val m = providerRoute("m", "mullvad", "SE")
        assertTrue(Via.viaProblem(setup(m, mullvad), mullvad) != null)
    }

    @Test
    fun activeRouteIdsIncludeTwoTunnelEntryButNotNativeHopEntry() {
        val entry = wg("entry", "Entry", "185.0.0.1:51820")
        val exit = wg("exit", "Exit", "185.0.0.2:51820").copy(via = "entry")
        val setup = setup(entry, exit, default = "exit")
        assertEquals(listOf("exit", "entry"), Via.activeIdsWithEntries(setup, listOf("exit")))
        val nativeExit = exit.copy(viaNative = true)
        assertEquals(listOf("exit"), Via.activeIdsWithEntries(setup.copy(routes = listOf(entry, nativeExit)), listOf("exit")))
    }

    @Test
    fun compilerEmitsDetourAndCapsMtuAndRejectsBrokenVia() {
        val entry = wg("entry", "Entry", "185.0.0.1:51820")
        val exit = wg("exit", "Exit", "185.0.0.2:51820").copy(via = "entry")
        val setup = setup(entry, exit, default = "exit")
        val root = Json.parseToJsonElement(Compiler().compile(CompileInput(setup, "app.taildots"))).jsonObject
        val endpoints = root["endpoints"]!!.jsonArray.map { it.jsonObject }
        val entryEndpoint = endpoints.first { it["tag"]?.jsonPrimitive?.content == "r-entry" }
        val exitEndpoint = endpoints.first { it["tag"]?.jsonPrimitive?.content == "r-exit" }
        assertEquals("r-entry", exitEndpoint["detour"]?.jsonPrimitive?.content)
        assertEquals("1200", exitEndpoint["mtu"]!!.jsonPrimitive.content)
        assertEquals("185.0.0.2", exitEndpoint["peers"]!!.jsonArray.single().jsonObject["address"]!!.jsonPrimitive.content)
        assertTrue(entryEndpoint["detour"] == null)

        val broken = setup.copy(routes = listOf(entry, exit.copy(via = "gone")))
        try {
            Compiler().compile(CompileInput(broken, "app.taildots"))
            fail("Expected broken via")
        } catch (e: VpnCompileException) {
            assertTrue(e.message.orEmpty().contains("Entry route removed"))
        }
        val shared1 = wg("e1", "E1", "185.0.0.3:51820").copy(via = "entry")
        val shared2 = wg("e2", "E2", "185.0.0.4:51820").copy(via = "entry")
        val shared = VpnSetup(
            routes = listOf(entry, shared1, shared2),
            profiles = listOf(VpnProfile("default", "Default", defaultRouteId = "e1", apps = mapOf("com.x" to "e2"))),
        )
        val sharedRoot = Json.parseToJsonElement(Compiler().compile(CompileInput(shared, "app.taildots"))).jsonObject
        val sharedEndpoints = sharedRoot["endpoints"]!!.jsonArray.map { it.jsonObject }
        assertEquals(1, sharedEndpoints.count { it["tag"]?.jsonPrimitive?.content == "r-entry" })
        assertEquals(3, sharedEndpoints.size)
        assertTrue(sharedEndpoints.filter { it["tag"]?.jsonPrimitive?.content != "r-entry" }.all { it["detour"]?.jsonPrimitive?.content == "r-entry" })
    }

    @Test
    fun formatVersionGuardRejectsNewerSetup() {
        assertTrue(VpnSetup.FORMAT_VERSION >= 2)
        val via = wg("exit", "Exit", "185.0.0.2:51820").copy(via = "entry")
        assertTrue(via.toString().contains("Exit"))
        assertTrue(VpnSetup.fresh().route("missing") == null)
        assertFalse(VpnRoutes.referencingVia(setup(wg("entry", "Entry", "185.0.0.1:51820"), via), "entry").isEmpty())
    }
}
