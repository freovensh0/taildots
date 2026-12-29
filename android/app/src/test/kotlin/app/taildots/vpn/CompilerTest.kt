package app.taildots.vpn

import app.taildots.core.TailnetPeer
import app.taildots.core.TailnetStatus
import app.taildots.core.TailscaleLoopback
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class CompilerTest {
    private fun parse(config: String): JsonObject =
        Json.parseToJsonElement(config).jsonObject

    @Test
    fun constantsMatchEngineContract() {
        assertEquals("172.19.0.1", Compiler.TUN_ADDR)
        assertEquals(30, Compiler.TUN_PREFIX)
        assertEquals("172.19.0.2", Compiler.TUN_DNS)
        assertEquals("home-ts", TS_TAG)
        assertEquals("direct", DIRECT)
        assertEquals("ts-tailnet-dns", Compiler.TS_TAILNET_DNS_TAG)
        assertEquals("ts-exit-dns", Compiler.TS_EXIT_DNS_TAG)
    }

    @Test
    fun blockAllRejectsAppTrafficAndDnsAndExcludesTaildots() {
        val compiler = Compiler()
        val config = compiler.blockAll("app.taildots")
        val root = parse(config)

        val dns = root["dns"]!!.jsonObject
        val dnsRules = dns["rules"]!!.jsonArray
        assertTrue(
            dnsRules.any { rule ->
                rule.jsonObject["action"]?.jsonPrimitive?.content == "reject"
            },
        )
        assertEquals("local", dns["final"]!!.jsonPrimitive.content)

        val tun = root["inbounds"]!!.jsonArray.single().jsonObject
        assertEquals("tun", tun["type"]!!.jsonPrimitive.content)
        assertEquals("172.19.0.1/30", tun["address"]!!.jsonArray.single().jsonPrimitive.content)
        val excluded = tun["exclude_package"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertEquals(listOf("app.taildots"), excluded)
        assertTrue(tun["auto_route"]!!.jsonPrimitive.boolean)

        val route = root["route"]!!.jsonObject
        val rules = route["rules"]!!.jsonArray.map { it.jsonObject }
        assertTrue(rules.any { it["action"]?.jsonPrimitive?.content == "reject" && it["no_drop"]?.jsonPrimitive?.boolean == true })
        assertTrue(rules.any { it["inbound"] != null && it["action"]?.jsonPrimitive?.content == "reject" })
        assertTrue(rules.any { it["protocol"]?.jsonPrimitive?.content == "dns" && it["action"]?.jsonPrimitive?.content == "hijack-dns" })
        assertEquals("direct", route["final"]!!.jsonPrimitive.content)

        val outbounds = root["outbounds"]!!.jsonArray
        assertEquals(1, outbounds.size)
        assertEquals("direct", outbounds.single().jsonObject["tag"]!!.jsonPrimitive.content)
    }

    @Test
    fun missingDefaultOrMissingRouteFailsCompile() {
        val compiler = Compiler()
        try {
            compiler.compile(VpnSetup.fresh(), "app.taildots")
            fail("Expected MissingDefault")
        } catch (error: MissingDefault) {
            assertTrue(error.message.orEmpty().contains("default route"))
        }
        val missing = VpnSetup(
            routes = emptyList(),
            profiles = listOf(VpnProfile(INITIAL_PROFILE_ID, "Default", defaultRouteId = "gone")),
            activeProfileId = INITIAL_PROFILE_ID,
        )
        try {
            compiler.compile(missing, "app.taildots")
            fail("Expected MissingDefault")
        } catch (error: MissingDefault) {
            assertTrue(error.message.orEmpty().contains("no longer exists"))
        }
    }

    @Test
    fun unbuildableRouteProducesSafeErrorWithoutThrownText() {
        val bad = VpnSetup(
            routes = listOf(VpnRoute("r-bad", "Broken", "missing-kind")),
            profiles = listOf(VpnProfile(INITIAL_PROFILE_ID, "Default", defaultRouteId = "r-bad")),
            activeProfileId = INITIAL_PROFILE_ID,
        )
        try {
            Compiler().compile(bad, "app.taildots")
            fail("Expected compile error")
        } catch (error: VpnCompileException) {
            assertTrue(error.message.orEmpty().contains("Broken"))
            assertFalse(error.message.orEmpty().contains("secret"))
        }

        val throwing = Compiler(
            mapOf(
                "test" to RouteCompiler {
                    throw IllegalStateException("private-key-material endpoint 10.0.0.1")
                },
            ),
        )
        val setup = VpnSetup(
            routes = listOf(VpnRoute("r-bad", "Broken", "test")),
            profiles = listOf(VpnProfile(INITIAL_PROFILE_ID, "Default", defaultRouteId = "r-bad")),
            activeProfileId = INITIAL_PROFILE_ID,
        )
        try {
            throwing.compile(setup, "app.taildots")
            fail("Expected compile error")
        } catch (error: VpnCompileException) {
            assertFalse(error.message.orEmpty().contains("private-key-material"))
            assertFalse(error.message.orEmpty().contains("10.0.0.1"))
            assertTrue(error.message.orEmpty().contains("Broken"))
        }
    }

    @Test
    fun activeOnlyRoutesCompileWithCleanExtensionSeam() {
        val compilerSeam = FakeRouteCompiler { route ->
            val tag = "r-${route.id}"
            CompiledRoute(
                tag = tag,
                endpoints = listOf(
                    buildJsonObject {
                        put("type", "wireguard")
                        put("tag", tag)
                    },
                ),
                outbounds = listOf(
                    buildJsonObject {
                        put("type", "wireguard")
                        put("tag", tag)
                    },
                ),
                dnsServers = listOf(
                    buildJsonObject {
                        put("type", "udp")
                        put("tag", "dns-${route.id}")
                        put("server", "9.9.9.9")
                    },
                ),
                dnsRules = listOf(
                    buildJsonObject {
                        put("domain_suffix", kotlinx.serialization.json.JsonArray(listOf(kotlinx.serialization.json.JsonPrimitive("example.test"))))
                        put("server", "dns-${route.id}")
                    },
                ),
            )
        }
        val setup = VpnSetup(
            routes = listOf(
                VpnRoute("a", "Route A", "test"),
                VpnRoute("b", "Route B", "test"),
                VpnRoute("c", "Route C", "test"),
            ),
            profiles = listOf(
                VpnProfile(
                    id = INITIAL_PROFILE_ID,
                    name = "Default",
                    defaultRouteId = "a",
                    apps = mapOf("com.example.app" to "b"),
                ),
            ),
            activeProfileId = INITIAL_PROFILE_ID,
        )
        val config = Compiler(mapOf("test" to compilerSeam)).compile(
            CompileInput(setup, "app.taildots", cacheFile = "/tmp/cache.db"),
        )
        assertEquals(listOf("a", "b"), compilerSeam.compiledRoutes)
        val root = parse(config)
        val outboundTags = root["outbounds"]!!.jsonArray.map { it.jsonObject["tag"]!!.jsonPrimitive.content }
        assertEquals(listOf("direct", "r-a", "r-b"), outboundTags)
        val endpointTags = root["endpoints"]!!.jsonArray.map { it.jsonObject["tag"]!!.jsonPrimitive.content }
        assertEquals(listOf("r-a", "r-b"), endpointTags)
        val dnsTags = root["dns"]!!.jsonObject["servers"]!!.jsonArray.map { it.jsonObject["tag"]!!.jsonPrimitive.content }
        assertEquals(listOf("local", "dns-a", "dns-b"), dnsTags)
        assertEquals(2, root["dns"]!!.jsonObject["rules"]!!.jsonArray.size)
        val route = root["route"]!!.jsonObject
        assertEquals("r-a", route["final"]!!.jsonPrimitive.content)
        val rules = route["rules"]!!.jsonArray.map { it.jsonObject }
        val appRule = rules.first { it["outbound"]?.jsonPrimitive?.content == "r-b" }
        assertEquals(listOf("com.example.app"), appRule["package_name"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals("/tmp/cache.db", root["experimental"]!!.jsonObject["cache_file"]!!.jsonObject["path"]!!.jsonPrimitive.content)
    }

    @Test
    fun directDefaultCompilesWithoutBlocking() {
        val setup = VpnSetup(
            profiles = listOf(VpnProfile(INITIAL_PROFILE_ID, "Default", defaultRouteId = DIRECT)),
            activeProfileId = INITIAL_PROFILE_ID,
        )
        val root = parse(Compiler().compile(setup, "app.taildots"))
        val routeRules = root["route"]!!.jsonObject["rules"]!!.jsonArray.map { it.jsonObject }
        assertFalse(routeRules.any { it["action"]?.jsonPrimitive?.content == "reject" })
        assertEquals("direct", root["route"]!!.jsonObject["final"]!!.jsonPrimitive.content)
        val tun = root["inbounds"]!!.jsonArray.single().jsonObject
        assertEquals(listOf("app.taildots"), tun["exclude_package"]!!.jsonArray.map { it.jsonPrimitive.content })
    }

    private val loopback = TailscaleLoopback(
        address = "127.0.0.1:41000",
        username = "tsnet",
        password = "ephemeral-proxy-secret",
    )

    private val runningStatus = TailnetStatus(
        state = "running",
        signedIn = true,
        magicDnsSuffix = "example.ts.net",
        ranges = listOf("100.64.0.0/10", "192.168.1.0/24"),
        peers = listOf(
            TailnetPeer("exit-1", "exit-one", listOf("100.64.0.9"), online = true, exitNodeOption = true, exitNode = true),
            TailnetPeer("exit-offline", "exit-offline", listOf("100.64.0.11"), online = false, exitNodeOption = true),
            TailnetPeer("plain", "plain", listOf("100.64.0.12"), online = true, exitNodeOption = false),
        ),
        currentExitNodeId = "exit-1",
    )

    private fun tailnetSetup(defaultRouteId: String = "r-tailnet", extra: List<VpnRoute> = emptyList()): VpnSetup =
        VpnSetup(
            routes = listOf(
                VpnRoute("r-tailnet", "Tailnet", ROUTE_KIND_TAILNET),
                VpnRoute("r-exit", "Office exit", ROUTE_KIND_TAILSCALE_EXIT, "exit-1", "exit-one"),
                VpnRoute("r-exit-2", "Office exit 2", ROUTE_KIND_TAILSCALE_EXIT, "exit-1", "exit-one"),
            ) + extra,
            profiles = listOf(VpnProfile(INITIAL_PROFILE_ID, "Default", defaultRouteId = defaultRouteId)),
            activeProfileId = INITIAL_PROFILE_ID,
        )

    private fun compileTailscale(
        setup: VpnSetup,
        status: TailnetStatus = runningStatus,
        loopbackValue: TailscaleLoopback = loopback,
        profile: VpnProfile? = null,
    ): String = Compiler().compile(
        CompileInput(
            setup = setup,
            selfPackage = "app.taildots",
            profile = profile,
            tailscale = TailscaleCompileContext(loopbackValue, status),
        ),
    )

    @Test
    fun tailnetDefaultAllowsOnlyTailnetRangesAndMagicDnsAndRejectsRest() {
        val root = parse(compileTailscale(tailnetSetup()))

        val outbounds = root["outbounds"]!!.jsonArray.map { it.jsonObject }
        val socks = outbounds.single { it["tag"]?.jsonPrimitive?.content == TS_TAG }
        assertEquals("socks", socks["type"]!!.jsonPrimitive.content)
        assertEquals("127.0.0.1", socks["server"]!!.jsonPrimitive.content)
        assertEquals(41000, socks["server_port"]!!.jsonPrimitive.content.toInt())
        assertEquals("tsnet", socks["username"]!!.jsonPrimitive.content)
        assertEquals("ephemeral-proxy-secret", socks["password"]!!.jsonPrimitive.content)
        assertEquals("5", socks["version"]!!.jsonPrimitive.content)

        val dns = root["dns"]!!.jsonObject
        val server = dns["servers"]!!.jsonArray.map { it.jsonObject }
            .single { it["tag"]?.jsonPrimitive?.content == Compiler.TS_TAILNET_DNS_TAG }
        assertEquals("udp", server["type"]!!.jsonPrimitive.content)
        assertEquals(Compiler.TAILNET_DNS_ADDR, server["server"]!!.jsonPrimitive.content)
        assertEquals(TS_TAG, server["detour"]!!.jsonPrimitive.content)
        val dnsRules = dns["rules"]!!.jsonArray.map { it.jsonObject }
        val suffixRule = dnsRules.first { it["domain_suffix"] != null }
        assertEquals(listOf("example.ts.net"), suffixRule["domain_suffix"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals(Compiler.TS_TAILNET_DNS_TAG, suffixRule["server"]!!.jsonPrimitive.content)
        assertTrue(dnsRules.any { it["action"]?.jsonPrimitive?.content == "reject" && it["domain_suffix"] == null })

        val rules = root["route"]!!.jsonObject["rules"]!!.jsonArray.map { it.jsonObject }
        val cidrRule = rules.first { it["ip_cidr"] != null }
        val cidrs = cidrRule["ip_cidr"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertTrue(cidrs.contains("100.64.0.0/10"))
        assertTrue(cidrs.contains("192.168.1.0/24"))
        assertEquals(TS_TAG, cidrRule["outbound"]!!.jsonPrimitive.content)
        val domainRule = rules.first { it["domain_suffix"] != null }
        assertEquals(listOf("example.ts.net"), domainRule["domain_suffix"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals(TS_TAG, domainRule["outbound"]!!.jsonPrimitive.content)
        assertTrue(rules.any { it["action"]?.jsonPrimitive?.content == "reject" && it["no_drop"]?.jsonPrimitive?.boolean == true })
        assertEquals(TS_TAG, root["route"]!!.jsonObject["final"]!!.jsonPrimitive.content)
    }

    @Test
    fun directDefaultWithTailnetRouteKeepsTailnetReachableAndSendsRestDirect() {
        val setup = tailnetSetup(defaultRouteId = DIRECT)
        val root = parse(compileTailscale(setup))
        val rules = root["route"]!!.jsonObject["rules"]!!.jsonArray.map { it.jsonObject }
        val cidrRule = rules.first { it["ip_cidr"] != null }
        assertEquals(TS_TAG, cidrRule["outbound"]!!.jsonPrimitive.content)
        val domainRule = rules.first { it["domain_suffix"] != null && it["outbound"] != null }
        assertEquals(listOf("example.ts.net"), domainRule["domain_suffix"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals(TS_TAG, domainRule["outbound"]!!.jsonPrimitive.content)
        assertFalse(rules.any { it["action"]?.jsonPrimitive?.content == "reject" })
        assertEquals("direct", root["route"]!!.jsonObject["final"]!!.jsonPrimitive.content)

        val dns = root["dns"]!!.jsonObject
        assertEquals("local", dns["final"]!!.jsonPrimitive.content)
        val dnsRules = dns["rules"]!!.jsonArray.map { it.jsonObject }
        val suffixRule = dnsRules.first { it["domain_suffix"] != null }
        assertEquals(listOf("example.ts.net"), suffixRule["domain_suffix"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals(Compiler.TS_TAILNET_DNS_TAG, suffixRule["server"]!!.jsonPrimitive.content)
        assertFalse(dnsRules.any { it["action"]?.jsonPrimitive?.content == "reject" })
    }

    @Test
    fun directDefaultWithTailnetAndAssignedRouteKeepsAssignedRouteAndDirectTraffic() {
        val setup = VpnSetup(
            routes = listOf(
                VpnRoute("r-tailnet", "Tailnet", ROUTE_KIND_TAILNET),
                VpnRoute("r-test", "Test", "test"),
                VpnRoute("r-tailnet-2", "Tailnet 2", ROUTE_KIND_TAILNET),
            ),
            profiles = listOf(
                VpnProfile(
                    id = INITIAL_PROFILE_ID,
                    name = "Default",
                    defaultRouteId = DIRECT,
                    apps = mapOf("com.example.reddit" to "r-test"),
                ),
            ),
            activeProfileId = INITIAL_PROFILE_ID,
        )
        val root = parse(
            Compiler(mapOf("test" to FakeRouteCompiler())).compile(
                CompileInput(
                    setup = setup,
                    selfPackage = "app.taildots",
                    tailscale = TailscaleCompileContext(loopback, runningStatus),
                ),
            ),
        )
        val rules = root["route"]!!.jsonObject["rules"]!!.jsonArray.map { it.jsonObject }
        val appRule = rules.first { it["outbound"]?.jsonPrimitive?.content == "r-r-test" }
        assertEquals(listOf("com.example.reddit"), appRule["package_name"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertFalse(rules.any { it["action"]?.jsonPrimitive?.content == "reject" })
        assertEquals("direct", root["route"]!!.jsonObject["final"]!!.jsonPrimitive.content)
        val tun = root["inbounds"]!!.jsonArray.single().jsonObject
        assertEquals(listOf("app.taildots"), tun["exclude_package"]!!.jsonArray.map { it.jsonPrimitive.content })
    }

    @Test
    fun tailnetAssignedToAppLeavesDirectAppsAloneAndRejectsOtherDns() {
        val setup = VpnSetup(
            routes = listOf(
                VpnRoute("r-direct", "Direct", DIRECT),
                VpnRoute("r-tailnet", "Tailnet", ROUTE_KIND_TAILNET),
                VpnRoute("r-test", "Test", "test"),
            ),
            profiles = listOf(
                VpnProfile(
                    id = INITIAL_PROFILE_ID,
                    name = "Default",
                    defaultRouteId = "r-test",
                    apps = mapOf(
                        "com.example.direct" to DIRECT,
                        "com.example.tailnet" to "r-tailnet",
                    ),
                ),
            ),
        )
        val root = parse(Compiler(mapOf("test" to FakeRouteCompiler())).compile(
            CompileInput(setup, "app.taildots", tailscale = TailscaleCompileContext(loopback, runningStatus)),
        ))
        val rules = root["route"]!!.jsonObject["rules"]!!.jsonArray.map { it.jsonObject }
        val directRule = rules.first { it["package_name"] != null && it["outbound"]?.jsonPrimitive?.content == DIRECT }
        assertEquals(listOf("com.example.direct"), directRule["package_name"]!!.jsonArray.map { it.jsonPrimitive.content })
        val tailnetCidr = rules.first { it["ip_cidr"] != null }
        assertEquals(listOf("com.example.tailnet"), tailnetCidr["package_name"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals(TS_TAG, tailnetCidr["outbound"]!!.jsonPrimitive.content)
        val reject = rules.first {
            it["package_name"] != null && it["action"]?.jsonPrimitive?.content == "reject"
        }
        assertEquals(listOf("com.example.tailnet"), reject["package_name"]!!.jsonArray.map { it.jsonPrimitive.content })

        val dnsRules = root["dns"]!!.jsonObject["rules"]!!.jsonArray.map { it.jsonObject }
        assertEquals("local", root["dns"]!!.jsonObject["final"]!!.jsonPrimitive.content)
        assertTrue(dnsRules.none { rule ->
            rule["package_name"]?.jsonArray?.map { it.jsonPrimitive.content }?.contains("com.example.direct") == true
        })
        val tailnetDns = dnsRules.first { it["package_name"] != null && it["server"]?.jsonPrimitive?.content == Compiler.TS_TAILNET_DNS_TAG }
        assertEquals(listOf("com.example.tailnet"), tailnetDns["package_name"]!!.jsonArray.map { it.jsonPrimitive.content })
        val rejectDns = dnsRules.first { it["package_name"] != null && it["action"]?.jsonPrimitive?.content == "reject" }
        assertEquals(listOf("com.example.tailnet"), rejectDns["package_name"]!!.jsonArray.map { it.jsonPrimitive.content })
    }

    @Test
    fun exitRouteSendsAllTrafficAndDnsThroughSharedTailscaleNode() {
        val setup = VpnSetup(
            routes = listOf(
                VpnRoute("r-exit-a", "Exit A", ROUTE_KIND_TAILSCALE_EXIT, "exit-1", "exit-one"),
                VpnRoute("r-exit-b", "Exit B", ROUTE_KIND_TAILSCALE_EXIT, "exit-1", "exit-one"),
            ),
            profiles = listOf(
                VpnProfile(
                    id = INITIAL_PROFILE_ID,
                    name = "Default",
                    defaultRouteId = "r-exit-a",
                    apps = mapOf("com.example.other" to "r-exit-b"),
                ),
            ),
        )
        val root = parse(compileTailscale(setup))
        val socks = root["outbounds"]!!.jsonArray.map { it.jsonObject }
            .filter { it["tag"]?.jsonPrimitive?.content == TS_TAG }
        assertEquals(1, socks.size)
        val dns = root["dns"]!!.jsonObject
        val exitDns = dns["servers"]!!.jsonArray.map { it.jsonObject }
            .single { it["tag"]?.jsonPrimitive?.content == Compiler.TS_EXIT_DNS_TAG }
        assertEquals(Compiler.EXIT_DNS_ADDR, exitDns["server"]!!.jsonPrimitive.content)
        assertEquals(TS_TAG, exitDns["detour"]!!.jsonPrimitive.content)
        assertEquals(Compiler.TS_EXIT_DNS_TAG, dns["final"]!!.jsonPrimitive.content)

        val rules = root["route"]!!.jsonObject["rules"]!!.jsonArray.map { it.jsonObject }
        val appRule = rules.first { it["package_name"] != null && it["outbound"]?.jsonPrimitive?.content == TS_TAG }
        assertEquals(listOf("com.example.other"), appRule["package_name"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertFalse(rules.any { it["action"]?.jsonPrimitive?.content == "reject" })
        assertEquals(TS_TAG, root["route"]!!.jsonObject["final"]!!.jsonPrimitive.content)

        val dnsRules = dns["rules"]!!.jsonArray.map { it.jsonObject }
        val appDns = dnsRules.first { it["package_name"] != null && it["server"]?.jsonPrimitive?.content == Compiler.TS_EXIT_DNS_TAG }
        assertEquals(listOf("com.example.other"), appDns["package_name"]!!.jsonArray.map { it.jsonPrimitive.content })
    }

    @Test
    fun distinctExitIdsAreRejectedEvenWhenOnlyOneIsActive() {
        val setup = tailnetSetup(
            defaultRouteId = "r-exit",
            extra = listOf(VpnRoute("r-exit-other", "Other exit", ROUTE_KIND_TAILSCALE_EXIT, "exit-other", "other")),
        )
        try {
            compileTailscale(setup)
            fail("Expected compile error")
        } catch (error: VpnCompileException) {
            assertTrue(error.message.orEmpty().contains("Only one Tailscale exit node"))
        }

        val activeBoth = VpnSetup(
            routes = listOf(
                VpnRoute("r-exit", "Exit A", ROUTE_KIND_TAILSCALE_EXIT, "exit-1", "exit-one"),
                VpnRoute("r-exit-other", "Exit B", ROUTE_KIND_TAILSCALE_EXIT, "exit-2", "exit-two"),
            ),
            profiles = listOf(
                VpnProfile(
                    id = INITIAL_PROFILE_ID,
                    name = "Default",
                    defaultRouteId = "r-exit",
                    apps = mapOf("com.example.app" to "r-exit-other"),
                ),
            ),
        )
        try {
            compileTailscale(activeBoth)
            fail("Expected compile error")
        } catch (error: VpnCompileException) {
            assertTrue(error.message.orEmpty().contains("Only one Tailscale exit node"))
        }
    }

    @Test
    fun missingOfflineOrNonExitNodeAndSignedOutOrBridgeFailuresFailClosed() {
        val base = VpnSetup(
            routes = listOf(VpnRoute("r-exit", "Exit", ROUTE_KIND_TAILSCALE_EXIT, "exit-1", "exit-one")),
            profiles = listOf(VpnProfile(INITIAL_PROFILE_ID, "Default", defaultRouteId = "r-exit")),
        )
        for ((status, expected) in listOf(
            runningStatus.copy(peers = emptyList()) to "no longer available",
            runningStatus.copy(peers = listOf(TailnetPeer("exit-1", "exit-one", online = false, exitNodeOption = true))) to "offline",
            runningStatus.copy(peers = listOf(TailnetPeer("exit-1", "exit-one", online = true, exitNodeOption = false))) to "no longer an exit node",
            TailnetStatus(state = "needs_login", signedIn = false) to "signed out",
            TailnetStatus(state = "offline_error", signedIn = false, error = "unavailable") to "signed out",
            TailnetStatus(state = "stopped", signedIn = true) to "not running",
        )) {
            try {
                compileTailscale(base, status = status)
                fail("Expected fail closed for $status")
            } catch (error: VpnCompileException) {
                assertTrue(error.message.orEmpty().contains(expected))
            }
        }
        try {
            compileTailscale(base, loopbackValue = loopback.copy(address = "10.0.0.1:41000"))
            fail("Expected loopback rejection")
        } catch (error: VpnCompileException) {
            assertFalse(error.message.orEmpty().contains("ephemeral-proxy-secret"))
            assertTrue(error.message.orEmpty().contains("bridge is unavailable"))
        }
        try {
            compileTailscale(base, loopbackValue = TailscaleLoopback("127.0.0.1:41000", "tsnet", ""))
            fail("Expected empty credential rejection")
        } catch (error: VpnCompileException) {
            assertTrue(error.message.orEmpty().contains("bridge is unavailable"))
        }
        try {
            Compiler().compile(base, "app.taildots")
            fail("Expected missing context failure")
        } catch (error: VpnCompileException) {
            assertTrue(error.message.orEmpty().contains("Sign in from Settings"))
        }
    }

    @Test
    fun invalidMagicDnsSuffixAndTailnetWithExitIdFailClosed() {
        val tailnet = VpnSetup(
            routes = listOf(VpnRoute("r-tailnet", "Tailnet", ROUTE_KIND_TAILNET)),
            profiles = listOf(VpnProfile(INITIAL_PROFILE_ID, "Default", defaultRouteId = "r-tailnet")),
        )
        for (suffix in listOf("", "single", "bad suffix", "bad/suffix.ts.net", "*.example.ts.net")) {
            try {
                compileTailscale(tailnet, status = runningStatus.copy(magicDnsSuffix = suffix))
                fail("Expected suffix rejection for '$suffix'")
            } catch (error: VpnCompileException) {
                assertTrue(error.message.orEmpty().contains("MagicDNS"))
            }
        }
        val badRoute = VpnSetup(
            routes = listOf(VpnRoute("r-tailnet", "Tailnet", ROUTE_KIND_TAILNET, "exit-1")),
            profiles = listOf(VpnProfile(INITIAL_PROFILE_ID, "Default", defaultRouteId = "r-tailnet")),
        )
        try {
            compileTailscale(badRoute)
            fail("Expected route validation failure")
        } catch (error: VpnCompileException) {
            assertTrue(error.message.orEmpty().contains("can't be used"))
        }
    }
}
