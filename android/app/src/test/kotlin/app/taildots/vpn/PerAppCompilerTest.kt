package app.taildots.vpn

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

class PerAppCompilerTest {
    private val pin = "a".repeat(64)

    private fun parse(config: String) = Json.parseToJsonElement(config).jsonObject

    private fun setup(
        defaultRouteId: String? = "route-a",
        apps: Map<String, String> = emptyMap(),
        signers: Map<String, String> = apps.keys.associateWith { pin },
        routes: List<VpnRoute> = listOf(
            VpnRoute("route-a", "Route A", "test"),
            VpnRoute("route-b", "Route B", "test"),
            VpnRoute("broken", "Broken", "test"),
        ),
    ): VpnSetup = VpnSetup(
        routes = routes,
        profiles = listOf(
            VpnProfile(
                id = INITIAL_PROFILE_ID,
                name = "Default",
                defaultRouteId = defaultRouteId,
                apps = apps,
                appSigners = signers,
            ),
        ),
        activeProfileId = INITIAL_PROFILE_ID,
    )

    private fun gateway(
        installed: Map<String, Int> = mapOf(
            "com.example.alpha" to 10101,
            "com.example.beta" to 10102,
            "com.example.gamma" to 10103,
        ),
        signers: Map<String, AppIdentity?> = installed.keys.associateWith { AppIdentity(pin, emptySet()) },
        owners: Map<Int, List<String>> = emptyMap(),
        appLabels: Map<String, String> = emptyMap(),
    ) = FakeAppGateway(
        installedPackages = installed,
        identities = signers,
        uidOwners = owners,
        appLabels = appLabels,
    )

    private fun compile(
        setup: VpnSetup,
        gateway: VpnCompanionGateway?,
        lockdown: Boolean = false,
        compiler: Compiler = Compiler(mapOf("test" to FakeRouteCompiler { route ->
            if (route.id == "broken") throw VpnCompileException("Route build failed")
            CompiledRoute(
                tag = "r-${route.id}",
                outbounds = listOf(
                    kotlinx.serialization.json.buildJsonObject {
                        put("type", kotlinx.serialization.json.JsonPrimitive("wireguard"))
                        put("tag", kotlinx.serialization.json.JsonPrimitive("r-${route.id}"))
                    },
                ),
            )
        })),
    ): String = compiler.compile(
        CompileInput(
            setup = setup,
            selfPackage = "app.taildots",
            lockdown = lockdown,
            apps = gateway,
            deviceApps = gateway != null,
        ),
    )

    @Test
    fun explicitRouteDirectAndFollowDefaultCompilePackageRules() {
        val setup = setup(
            defaultRouteId = "route-a",
            apps = mapOf("com.example.alpha" to "route-b", "com.example.beta" to DIRECT),
            signers = mapOf("com.example.alpha" to pin, "com.example.beta" to pin),
        )
        val root = parse(compile(setup, gateway()))
        val rules = root["route"]!!.jsonObject["rules"]!!.jsonArray.map { it.jsonObject }
        val routeBRule = rules.first { it["outbound"]?.jsonPrimitive?.content == "r-route-b" }
        assertEquals(listOf("com.example.alpha"), routeBRule["package_name"]!!.jsonArray.map { it.jsonPrimitive.content })
        val directRule = rules.first { it["outbound"]?.jsonPrimitive?.content == DIRECT }
        assertEquals(listOf("com.example.beta"), directRule["package_name"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals("r-route-a", root["route"]!!.jsonObject["final"]!!.jsonPrimitive.content)

        val tun = root["inbounds"]!!.jsonArray.single().jsonObject
        val excluded = tun["exclude_package"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertTrue(excluded.contains("com.example.beta"))
        assertFalse(excluded.contains("com.example.alpha"))
        // gamma has no explicit entry and follows the default without a package rule.
        assertFalse(rules.any { rule -> rule["package_name"]?.jsonArray?.any { it.jsonPrimitive.content == "com.example.gamma" } == true })
    }

    @Test
    fun explicitDirectDefaultCompilesValidAndExcludesDirectApps() {
        val setup = setup(
            defaultRouteId = DIRECT,
            apps = mapOf("com.example.beta" to DIRECT, "com.example.gamma" to "route-b"),
            signers = mapOf("com.example.beta" to pin, "com.example.gamma" to pin),
        )
        val root = parse(compile(setup, gateway()))
        assertEquals("direct", root["route"]!!.jsonObject["final"]!!.jsonPrimitive.content)
        val rules = root["route"]!!.jsonObject["rules"]!!.jsonArray.map { it.jsonObject }
        assertFalse(rules.any { it["package_name"] != null && it["outbound"]?.jsonPrimitive?.content == DIRECT })
        val gammaRule = rules.first { it["outbound"]?.jsonPrimitive?.content == "r-route-b" }
        assertEquals(listOf("com.example.gamma"), gammaRule["package_name"]!!.jsonArray.map { it.jsonPrimitive.content })
        val tun = root["inbounds"]!!.jsonArray.single().jsonObject
        val excluded = tun["exclude_package"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertTrue(excluded.contains("com.example.beta"))
        assertFalse(excluded.contains("com.example.alpha"))
    }

    @Test
    fun sharedUidSiblingKeepsDirectAppInsideAndAllDirectUidIsExcluded() {
        val gateway = gateway(
            installed = mapOf(
                "com.example.shared" to 10200,
                "com.example.sibling" to 10200,
                "com.example.other" to 10300,
                "com.example.other2" to 10300,
            ),
            owners = mapOf(
                10200 to listOf("com.example.shared", "com.example.sibling"),
                10300 to listOf("com.example.other", "com.example.other2"),
            ),
        )
        val setup = setup(
            defaultRouteId = "route-a",
            apps = mapOf(
                "com.example.shared" to DIRECT,
                "com.example.sibling" to "route-b",
                "com.example.other" to DIRECT,
                "com.example.other2" to DIRECT,
            ),
        )
        val root = parse(compile(setup, gateway))
        val rules = root["route"]!!.jsonObject["rules"]!!.jsonArray.map { it.jsonObject }
        val siblingRule = rules.first { it["outbound"]?.jsonPrimitive?.content == "r-route-b" }
        val siblingPackages = siblingRule["package_name"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertEquals(setOf("com.example.shared", "com.example.sibling"), siblingPackages.toSet())
        val tun = root["inbounds"]!!.jsonArray.single().jsonObject
        val excluded = tun["exclude_package"]!!.jsonArray.map { it.jsonPrimitive.content }.toSet()
        assertFalse("com.example.shared" in excluded)
        assertTrue("com.example.other" in excluded)
        assertTrue("com.example.other2" in excluded)
        assertTrue("com.example.sibling" !in excluded)
    }

    @Test
    fun lockdownKeepsDirectAppsInsideTunWithDirectOutboundAndNeverExcludes() {
        val setup = setup(
            defaultRouteId = "route-a",
            apps = mapOf("com.example.beta" to DIRECT),
            signers = mapOf("com.example.beta" to pin),
        )
        val root = parse(compile(setup, gateway(), lockdown = true))
        val tun = root["inbounds"]!!.jsonArray.single().jsonObject
        val excluded = tun["exclude_package"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertEquals(listOf("app.taildots"), excluded)
        val rules = root["route"]!!.jsonObject["rules"]!!.jsonArray.map { it.jsonObject }
        val directRule = rules.first { it["outbound"]?.jsonPrimitive?.content == DIRECT }
        assertEquals(listOf("com.example.beta"), directRule["package_name"]!!.jsonArray.map { it.jsonPrimitive.content })
    }

    @Test
    fun staleMissingIdentityAndMissingRouteFailClosedNamingTheApp() {
        val gateway = gateway(
            signers = mapOf(
                "com.example.alpha" to AppIdentity("b".repeat(64), emptySet()),
                "com.example.beta" to null,
                "com.example.gamma" to AppIdentity(pin, emptySet()),
            ),
            appLabels = mapOf("com.example.alpha" to "Alpha", "com.example.beta" to "Beta", "com.example.gamma" to "Gamma"),
        )
        for ((apps, expected) in listOf(
            mapOf("com.example.alpha" to DIRECT) to "Alpha",
            mapOf("com.example.beta" to DIRECT) to "Beta",
            mapOf("com.example.gamma" to "route-gone") to "Gamma",
        )) {
            val setup = setup(defaultRouteId = "route-a", apps = apps, signers = apps.keys.associateWith { pin })
            try {
                compile(setup, gateway)
                fail("Expected fail closed for $apps")
            } catch (error: VpnCompileException) {
                assertTrue("'${error.message}' should name $expected", error.message.orEmpty().contains(expected))
                assertFalse(error.message.orEmpty().contains(pin))
            }
        }
    }

    @Test
    fun uninstalledAssignmentsAreSkippedAndOnlyActiveReferencedRoutesCompile() {
        val gateway = gateway(
            installed = mapOf("com.example.alpha" to 10101),
            signers = mapOf("com.example.alpha" to AppIdentity(pin, emptySet())),
        )
        val setup = setup(
            defaultRouteId = "route-a",
            apps = mapOf(
                "com.example.alpha" to "route-b",
                "com.example.gone" to "broken",
            ),
            signers = mapOf("com.example.alpha" to pin, "com.example.gone" to pin),
        )
        val seam = FakeRouteCompiler { route ->
            CompiledRoute(
                tag = "r-${route.id}",
                outbounds = listOf(
                    kotlinx.serialization.json.buildJsonObject {
                        put("type", kotlinx.serialization.json.JsonPrimitive("wireguard"))
                        put("tag", kotlinx.serialization.json.JsonPrimitive("r-${route.id}"))
                    },
                ),
            )
        }
        seam.failIds = setOf("broken")
        val config = compile(
            setup,
            gateway,
            compiler = Compiler(mapOf("test" to seam)),
        )
        assertEquals(listOf("route-a", "route-b"), seam.compiledRoutes)
        val root = parse(config)
        val tags = root["outbounds"]!!.jsonArray.map { it.jsonObject["tag"]!!.jsonPrimitive.content }
        assertEquals(listOf("direct", "r-route-a", "r-route-b"), tags)
        assertFalse(config.contains("com.example.gone"))
    }

    @Test
    fun unreferencedBrokenRouteIsIgnoredWhileReferencingItFailsClosed() {
        val gateway = gateway(
            appLabels = mapOf("com.example.alpha" to "Alpha"),
        )
        val ignored = setup(
            defaultRouteId = DIRECT,
            apps = mapOf("com.example.alpha" to DIRECT),
            signers = mapOf("com.example.alpha" to pin),
        )
        val ok = parse(compile(ignored, gateway))
        assertEquals("direct", ok["route"]!!.jsonObject["final"]!!.jsonPrimitive.content)

        val referenced = setup(
            defaultRouteId = DIRECT,
            apps = mapOf("com.example.alpha" to "broken"),
            signers = mapOf("com.example.alpha" to pin),
        )
        try {
            compile(referenced, gateway)
            fail("Expected referenced broken route failure")
        } catch (error: VpnCompileException) {
            assertTrue(error.message.orEmpty().contains("Route build failed"))
        }
    }

    @Test
    fun missingDefaultStillFailsClosedWhenUnassignedAppsExist() {
        val setup = setup(
            defaultRouteId = null,
            apps = mapOf("com.example.alpha" to "route-b"),
            signers = mapOf("com.example.alpha" to pin),
        )
        try {
            compile(setup, gateway())
            fail("Expected MissingDefault")
        } catch (error: MissingDefault) {
            assertTrue(error.message.orEmpty().contains("default route"))
        }
    }

    @Test
    fun uncheckedLegacyCompileKeepsPackageRulesForAssignedBlocksWithoutDeviceGateway() {
        val setup = setup(defaultRouteId = "route-a", apps = mapOf("com.example.beta" to DIRECT))
        val root = parse(Compiler(mapOf("test" to FakeRouteCompiler())).compile(setup, "app.taildots"))
        val tun = root["inbounds"]!!.jsonArray.single().jsonObject
        val excluded = tun["exclude_package"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertTrue(excluded.contains("com.example.beta"))
        assertTrue(root["route"]!!.jsonObject.toString().contains("com.example.beta"))
    }
}
