package app.taildots.vpn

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
                    appAssignments = mapOf("com.example.app" to "b"),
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
}