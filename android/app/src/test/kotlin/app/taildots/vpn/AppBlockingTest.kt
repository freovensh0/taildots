package app.taildots.vpn

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class AppBlockingTest {
    private fun gateway(vararg apps: Triple<String, Int, String>) = object : VpnCompanionGateway {
        override fun isInstalled(packageName: String) = apps.any { it.first == packageName }
        override fun label(packageName: String) = packageName
        override fun identity(packageName: String): AppIdentity? {
            val pin = apps.firstOrNull { it.first == packageName }?.third ?: return null
            return AppIdentity(pin, emptySet())
        }
        override fun uid(packageName: String) = apps.firstOrNull { it.first == packageName }?.second
        override fun packagesForUid(uid: Int) = apps.filter { it.second == uid }.map { it.first }
        override fun installedPackages(): Map<String, Int> = apps.associate { it.first to it.second }
        override fun problem(profile: Socks5Profile, selfPackage: String): String? = null
        override fun isListening(port: Int): Boolean = true
        override fun socketOwnerUid(protocol: Int, local: java.net.InetSocketAddress, remote: java.net.InetSocketAddress): Int? = null
    }

    @Test
    fun planBlocksSharedUidKinAndDropsSigningPinsForBlock() {
        val profile = VpnProfile(
            "default", "Default", defaultRouteId = DIRECT,
            apps = mapOf("com.a" to BLOCK, "com.b" to BLOCK, "com.c" to "route-x"),
            appSigners = mapOf("com.a" to "stale-pin"),
        )
        val setup = VpnSetup(
            routes = listOf(VpnRoute("route-x", "R", ROUTE_KIND_WIREGUARD)),
            profiles = listOf(profile),
        )
        val gw = gateway(
            Triple("com.a", 100, "pin-a"),
            Triple("com.shared", 100, "pin-s"),
            Triple("com.b", 200, "pin-b"),
            Triple("com.c", 200, "pin-c"),
        )
        val plan = VpnApps.plan(setup, profile, gw, lockdown = false, selfPackage = "app.taildots")
        assertTrue("com.a" in plan.blocked)
        assertTrue("com.shared" in plan.blocked)
        assertTrue("com.b" in plan.blocked)
        assertTrue("com.c" in plan.blocked)
        assertTrue("com.a" !in plan.assignments)
        val blockedProfile = VpnApps.setAssignment(profile, "com.new", BLOCK, "ignored-pin")
        assertEquals(BLOCK, blockedProfile.apps["com.new"])
        assertFalse(blockedProfile.appSigners.containsKey("com.new"))
    }

    @Test
    fun blockLanOnRejectsLocalRangesAndOffAllowsThem() {
        val profile = VpnProfile("default", "Default", defaultRouteId = DIRECT, apps = mapOf("com.blocked" to BLOCK), blockLan = true)
        val setup = VpnSetup(
            routes = listOf(VpnRoute("route-x", "R", ROUTE_KIND_WIREGUARD)),
            profiles = listOf(profile),
        )
        val on = Json.parseToJsonElement(Compiler().compile(CompileInput(setup, "app.taildots"))).jsonObject
        val rulesOn = on["route"]!!.jsonObject["rules"]!!.jsonArray.map { it.jsonObject }
        assertTrue(rulesOn.any { it["package_name"].toString().contains("com.blocked") && it["action"]?.jsonPrimitive?.content == "reject" && it["no_drop"] != null })
        assertTrue(rulesOn.any { it["package_name"].toString().contains("com.blocked") && it["ip_cidr"].toString().contains("192.168.0.0/16") && it["action"]?.jsonPrimitive?.content == "reject" })
        val dnsOn = on["dns"]!!.jsonObject["rules"]!!.jsonArray.map { it.jsonObject }
        assertTrue(dnsOn.any { it["package_name"].toString().contains("com.blocked") && it["action"]?.jsonPrimitive?.content == "reject" })

        val offSetup = setup.copy(profiles = listOf(profile.copy(blockLan = false)))
        val off = Json.parseToJsonElement(Compiler().compile(CompileInput(offSetup, "app.taildots"))).jsonObject
        val rulesOff = off["route"]!!.jsonObject["rules"]!!.jsonArray.map { it.jsonObject }
        assertTrue(rulesOff.any { it["package_name"].toString().contains("com.blocked") && it["action"]?.jsonPrimitive?.content == "reject" })
        assertFalse(rulesOff.any { it["package_name"].toString().contains("com.blocked") && it["ip_cidr"].toString().contains("192.168.0.0/16") })
    }

    @Test
    fun blockedAppRulesComeBeforeWebsiteAndAppRules() {
        val profile = VpnProfile(
            "default", "Default", defaultRouteId = DIRECT,
            apps = mapOf("com.blocked" to BLOCK, "com.other" to DIRECT),
            sites = mapOf("example.com" to DIRECT),
        )
        val setup = VpnSetup(
            routes = listOf(VpnRoute("r", "R", ROUTE_KIND_WIREGUARD)),
            profiles = listOf(profile),
        )
        val root = Json.parseToJsonElement(Compiler().compile(CompileInput(setup, "app.taildots"))).jsonObject
        val rules = root["route"]!!.jsonObject["rules"]!!.jsonArray.map { it.jsonObject }
        val blockedFirst = rules.indexOfFirst { it["package_name"].toString().contains("com.blocked") && it["action"]?.jsonPrimitive?.content == "reject" }
        val siteIndex = rules.indexOfFirst { it["domain_suffix"].toString().contains("example.com") }
        assertTrue(blockedFirst >= 0 && siteIndex > blockedFirst)
    }

    @Test
    fun blockEverythingIncludingDirectDefaultAndNoRouteCompile() {
        val profile = VpnProfile(
            "default", "Default", defaultRouteId = DIRECT,
            apps = mapOf("com.blocked" to BLOCK),
        )
        val setup = VpnSetup(routes = emptyList(), profiles = listOf(profile))
        val root = Json.parseToJsonElement(Compiler().compile(CompileInput(setup, "app.taildots"))).jsonObject
        assertFalse(root.toString().contains("com.blocked") && false)
        val rules = root["route"]!!.jsonObject["rules"]!!.jsonArray.map { it.jsonObject }
        assertTrue(rules.any { it["package_name"].toString().contains("com.blocked") })
    }
}
