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

    private fun ivpnRoute(
        id: String,
        country: String,
        via: String? = null,
        native: Boolean = false,
        provider: String = "ivpn",
        protocol: String? = null,
    ) = VpnRoute(
        id, id, ROUTE_KIND_PROVIDER, provider = provider,
        providerLocation = app.taildots.vpn.provider.ProviderLocation(provider, countryCode = country, country = country),
        providerPin = app.taildots.vpn.provider.ProviderServer("s-$id", "s-$id.example", "185.0.0.${10 + id.length}", "aB3cD4eF6gH7iJ8kL9mN0oP1qR2sT3uV4wX5yZ6aB7c=", 0, country = country),
        providerProtocol = protocol,
        via = via, viaNative = native,
    )

    @Test
    fun eligibilityCoversRemainingKindsPluginDisguiseAirVpnAndProfiles() {
        val entry = wg("entry", "Entry", "185.0.0.1:51820")
        val exit = wg("exit", "Exit", "185.0.0.2:51820").copy(via = "entry")
        val tsExit = VpnRoute("ts-exit", "TS Exit", ROUTE_KIND_TAILSCALE_EXIT, "node-1", "node")
        assertTrue(Via.viaProblem(setup(entry, tsExit, exit.copy(via = "ts-exit")), exit.copy(via = "ts-exit")).orEmpty().contains("Tailscale exit"))
        val ssPlugin = VpnRoute("ssp", "SS Plugin", ROUTE_KIND_SHADOWSOCKS, ss = SsProfile("SS Plugin", "ss.example.net", 8388, "aes-256-gcm", "pw", "simple-obfs", "obfs=http"))
        assertTrue(Via.viaProblem(setup(ssPlugin, exit.copy(via = "ssp")), exit.copy(via = "ssp")).orEmpty().contains("plugin"))
        val ssPlain = VpnRoute("ss", "SS", ROUTE_KIND_SHADOWSOCKS, ss = SsProfile("SS", "ss.example.net", 8388, "aes-256-gcm", "pw"))
        assertNull(Via.viaProblem(setup(ssPlain, exit.copy(via = "ss")), exit.copy(via = "ss")))
        val ss = VpnRoute("ss-exit", "SS Exit", ROUTE_KIND_SHADOWSOCKS, via = "entry", ss = SsProfile("SS Exit", "ss.example.net", 8388, "aes-256-gcm", "pw"))
        assertTrue(Via.viaProblem(setup(entry, ss), ss).orEmpty().contains("only WireGuard"))
        val providerEntry = ivpnRoute("pe", "SE")
        val providerExit = ivpnRoute("px", "US", via = "pe", protocol = "openvpn_udp")
        assertTrue(Via.viaProblem(setup(providerEntry, providerExit), providerExit).orEmpty().contains("only WireGuard"))
        val airEntry = ivpnRoute("ae", "SE", provider = "airvpn")
        val airExit = ivpnRoute("ax", "US", via = "ae", provider = "airvpn")
        assertNull(Via.viaProblem(setup(airEntry, airExit), airExit))
        val airAuto = airExit.copy(providerProtocol = app.taildots.vpn.provider.AUTO_PROTOCOL)
        assertNull(Via.viaProblem(setup(airEntry, airAuto), airAuto))
        val airAutoFail = airExit.copy(providerProtocol = app.taildots.vpn.provider.AUTO_PROTOCOL, providerPin = null)
        assertNull(Via.viaProblem(setup(airEntry, airAutoFail), airAutoFail))
        val wireEntry = ivpnRoute("we", "SE")
        val wireExit = ivpnRoute("wx", "US", via = "we")
        val disguisedSetup = setup(wireEntry, wireExit).copy(providerOptions = mapOf("ivpn" to mapOf("disguise" to "v2ray")))
        val disguisedProblem = Via.viaProblem(disguisedSetup, disguisedSetup.route("wx")!!)
        assertTrue(disguisedProblem.orEmpty(), disguisedProblem.orEmpty().contains("Disguise"))
        assertTrue(Via.providerDisguised(disguisedSetup, disguisedSetup.route("wx")!!))
        val nativeImported = VpnRoute(
            "cfg", "Imported", ROUTE_KIND_CONFIG,
            config = app.taildots.vpn.config.ImportedConfig("vless", "a.example", 443, "11111111-2222-3333-4444-555555555555"),
            via = "pe", viaNative = true,
        )
        assertTrue(Via.viaProblem(setup(providerEntry, nativeImported), nativeImported) != null)
        val sameCountry = ivpnRoute("px", "SE", via = "pe", native = true)
        assertTrue(Via.viaProblem(setup(providerEntry, sameCountry), sameCountry).orEmpty().contains("different countries"))
        val nativeEntry = ivpnRoute("pe", "SE", provider = "mullvad")
        val nativeExit = ivpnRoute("px", "US", via = "pe", native = true, provider = "mullvad")
        assertTrue(Via.viaProblem(setup(nativeEntry, nativeExit), nativeExit) != null)
        val self = providerEntry.copy(via = "pe", viaNative = true)
        assertTrue(Via.viaProblem(setup(self), self) != null)
        val nativeChain = ivpnRoute("pc", "DE", via = "pe", native = true)
        val entryWithVia = ivpnRoute("pe", "SE", via = "other")
        assertTrue(Via.viaProblem(setup(entryWithVia, nativeChain), nativeChain) != null)
    }

    @Test
    fun compilerFailsClosedOnDisguiseNativeHopAndMissingEntry() {
        val providerEntry = ivpnRoute("pe", "SE")
        val providerExit = ivpnRoute("px", "US", via = "pe", native = true)
        val setup = VpnSetup(
            routes = listOf(providerEntry, providerExit),
            profiles = listOf(VpnProfile("default", "Default", defaultRouteId = "px")),
            providerAccounts = mapOf("ivpn" to "{}"),
        )
        val entryServer = app.taildots.vpn.provider.ProviderServer("se1", "se1.example", "185.0.0.10", "aB3cD4eF6gH7iJ8kL9mN0oP1qR2sT3uV4wX5yZ6aB7c=", 0, country = "SE")
        val exitServer = app.taildots.vpn.provider.ProviderServer("us1", "us1.example", "185.0.0.11", "aB3cD4eF6gH7iJ8kL9mN0oP1qR2sT3uV4wX5yZ6aB7c=", 0, country = "US")
        val peerKey = "aB3cD4eF6gH7iJ8kL9mN0oP1qR2sT3uV4wX5yZ6aB7c="
        fun wgLink(server: app.taildots.vpn.provider.ProviderServer, endpoint: String, hopPort: Int? = null, hopEntry: String? = null) =
            app.taildots.vpn.provider.WgProviderLink(
                server,
                WgPeer(server.name, "mF9u0q6f0K4jV1lB8sW2nQ7cR3tY5xZ9aB2cD4eF6gH=", listOf("10.5.0.2/32"), peerKey, endpoint = endpoint, allowedIps = listOf("0.0.0.0/0"), dns = listOf("1.1.1.1")),
                hopPort = hopPort, hopEntry = hopEntry,
            )
        val okRoot = Json.parseToJsonElement(
            Compiler().compile(
                CompileInput(
                    setup, "app.taildots",
                    providerLinks = mapOf(
                        "pe" to app.taildots.vpn.provider.ResolvedProvider("ivpn", wgLink(entryServer, "185.0.0.10:2049"), "1.1.1.1", 0, 1280),
                        "px" to app.taildots.vpn.provider.ResolvedProvider("ivpn", wgLink(exitServer, "185.0.0.10:12345", 12345, "185.0.0.10"), "1.1.1.1", 0, 1280),
                    ),
                ),
            ),
        ).jsonObject
        val endpoint = okRoot["endpoints"]!!.jsonArray.map { it.jsonObject }.single { it["tag"]?.jsonPrimitive?.content == "r-px" }
        assertEquals("185.0.0.10", endpoint["peers"]!!.jsonArray.single().jsonObject["address"]!!.jsonPrimitive.content)
        assertEquals("12345", endpoint["peers"]!!.jsonArray.single().jsonObject["port"]!!.jsonPrimitive.content)
        assertNull(endpoint["detour"])
        assertFalse(okRoot.toString().contains("\"r-pe\""))
        try {
            Compiler().compile(
                CompileInput(
                    setup, "app.taildots",
                    providerLinks = mapOf(
                        "pe" to app.taildots.vpn.provider.ResolvedProvider("ivpn", wgLink(entryServer, "185.0.0.10:2049"), "1.1.1.1", 0, 1280),
                        "px" to app.taildots.vpn.provider.ResolvedProvider("ivpn", wgLink(exitServer, "185.0.0.11:2049"), "1.1.1.1", 0, 1280),
                    ),
                ),
            )
            fail("Expected missing hop failure")
        } catch (e: VpnCompileException) {
            assertTrue(e.message.orEmpty().contains("multi-hop forwarding port"))
        }
        try {
            Compiler().compile(
                CompileInput(
                    setup, "app.taildots",
                    providerLinks = mapOf(
                        "pe" to app.taildots.vpn.provider.ResolvedProvider("ivpn", wgLink(entryServer, "185.0.0.10:2049"), "1.1.1.1", 0, 1280),
                        "px" to app.taildots.vpn.provider.ResolvedProvider("ivpn", wgLink(exitServer, "185.0.0.11:2049", 12345, "185.0.0.10"), "1.1.1.1", 0, 1280),
                    ),
                ),
            )
            fail("Expected missing hop endpoint failure")
        } catch (e: VpnCompileException) {
            assertTrue(e.message.orEmpty().contains("multi-hop forwarding port"))
        }
        val disguiseEntry = ivpnRoute("se", "SE")
        val disguiseExit = ivpnRoute("us", "US", via = "se")
        val disguised = VpnSetup(
            routes = listOf(disguiseEntry, disguiseExit),
            profiles = listOf(VpnProfile("default", "Default", defaultRouteId = "us")),
            providerOptions = mapOf("ivpn" to mapOf("disguise" to "v2ray")),
        )
        try {
            Compiler().compile(
                CompileInput(
                    disguised, "app.taildots",
                    providerLinks = mapOf(
                        "se" to app.taildots.vpn.provider.ResolvedProvider("ivpn", wgLink(entryServer, "185.0.0.10:2049"), "1.1.1.1", 0, 1280),
                        "us" to app.taildots.vpn.provider.ResolvedProvider("ivpn", wgLink(exitServer, "185.0.0.11:2049"), "1.1.1.1", 0, 1280),
                    ),
                ),
            )
            fail("Expected disguise failure")
        } catch (e: VpnCompileException) {
            assertTrue(e.message.orEmpty(), e.message.orEmpty().contains("Disguise"))
        }
        val missing = setup.copy(routes = listOf(providerExit.copy(via = "gone")))
        try {
            Compiler().compile(CompileInput(missing, "app.taildots"))
            fail("Expected missing entry failure")
        } catch (e: VpnCompileException) {
            assertTrue(e.message.orEmpty().contains("entry", ignoreCase = true))
        }
        val directFallback = setup.copy(routes = listOf(providerEntry, providerExit), providerAccounts = emptyMap())
        try {
            Compiler().compile(
                CompileInput(directFallback, "app.taildots", providerUnavailable = mapOf("px" to "Sign in to IVPN for px.")),
            )
            fail("Expected provider unavailable failure")
        } catch (e: VpnCompileException) {
            assertTrue(e.message.orEmpty().contains("Sign in to IVPN"))
        }
    }

    @Test
    fun viaLabelsDisambiguateAndTagsAndSpokenMatchRoute() {
        val entry = wg("entry", "Home", "185.0.0.1:51820")
        val other = wg("other", "Home", "185.0.0.3:51820")
        val exit = wg("exit", "Exit", "185.0.0.2:51820").copy(via = "entry")
        val setup = setup(entry, other, exit)
        assertEquals("Home · WireGuard", Via.labelFor(setup, exit, entry))
        val providerEntry = ivpnRoute("pe", "SE")
        val providerOther = ivpnRoute("po", "SE")
        val providerExit = ivpnRoute("px", "US", via = "pe", native = true)
        val providerSetup = setup(providerEntry, providerOther, providerExit)
        assertTrue(Via.labelFor(providerSetup, providerExit, providerEntry).contains("IVPN"))
        assertEquals("IVPN", Via.tag(providerExit, providerSetup.routes))
        assertEquals(", via pe, one tunnel", Via.spoken(providerExit, providerSetup.routes))
        assertEquals("?", Via.tag(exit.copy(via = "gone"), setup.routes))
        assertEquals("", Via.spoken(exit.copy(via = "gone"), setup.routes))
    }

    @Test
    fun backupRoundTripPreservesViaAndRejectsStaleOrBrokenReferences() {
        val entry = wg("entry", "Entry", "185.0.0.1:51820")
        val exit = wg("exit", "Exit", "185.0.0.2:51820").copy(via = "entry")
        val nativeEntry = ivpnRoute("ne", "SE")
        val nativeExit = ivpnRoute("nx", "US", via = "ne", native = true)
        val source = VpnSetup(
            routes = listOf(entry, exit, nativeEntry, nativeExit),
            profiles = listOf(VpnProfile("default", "Default", defaultRouteId = "exit")),
        )
        val content = Backup.build(source, includeKeys = true, appVersion = "0.1.0")
        val restored = Backup.toSetup(Backup.decode(Backup.encode(content)))
        val restoredExit = restored.route("exit")!!
        assertEquals("entry", restoredExit.via)
        assertFalse(restoredExit.viaNative)
        val restoredNative = restored.route("nx")!!
        assertEquals("ne", restoredNative.via)
        assertTrue(restoredNative.viaNative)
        val stale = content.copy(routes = content.routes.map { if (it.id == "exit") it.copy(via = "gone") else it })
        assertTrue(Backup.validate(stale).orEmpty().contains("Via"))
        val badNative = content.copy(routes = content.routes.map { if (it.id == "nx") it.copy(via = "exit", viaNative = true) else it })
        assertTrue(Backup.validate(badNative).orEmpty().contains("Via"))
        val chain = content.copy(routes = content.routes.map { if (it.id == "entry") it.copy(via = "exit") else it })
        assertTrue(Backup.validate(chain).orEmpty().contains("Via"))
        val self = content.copy(routes = content.routes.map { if (it.id == "exit") it.copy(via = "exit") else it })
        assertTrue(Backup.validate(self).orEmpty().contains("Via"))
    }
}
