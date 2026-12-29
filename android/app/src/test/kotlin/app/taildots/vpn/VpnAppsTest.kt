package app.taildots.vpn

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class VpnAppsTest {
    private val pinA = "a".repeat(64)
    private val pinB = "b".repeat(64)

    private fun setup(
        defaultRouteId: String? = "route-a",
        apps: Map<String, String> = emptyMap(),
        signers: Map<String, String> = emptyMap(),
        routes: List<VpnRoute> = listOf(VpnRoute("route-a", "Route A", "test"), VpnRoute("route-b", "Route B", "test")),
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

    @Test
    fun identityAcceptsCurrentPinAndRotationLineageForSingleSignerOnly() {
        val identity = AppIdentity(pinA, setOf(pinA, pinB))
        assertTrue(identity.accepts(pinA))
        assertTrue(identity.accepts(pinB))
        assertFalse(identity.accepts("c".repeat(64)))
        assertFalse(identity.accepts(null))
        assertFalse(identity.accepts(""))
        val multi = AppIdentity("$pinA,$pinB", setOf(pinA, pinB, "c".repeat(64)))
        assertTrue(multi.accepts("$pinA,$pinB"))
        assertFalse(multi.accepts(pinA))
        assertFalse(multi.accepts(pinB))
    }

    @Test
    fun planResolvesExplicitRoutesDirectFollowDefaultAndUninstalled() {
        val gateway = FakeAppGateway(
            installedPackages = mapOf(
                "com.example.alpha" to 10101,
                "com.example.beta" to 10102,
                "com.example.gamma" to 10103,
            ),
        )
        val setup = setup(
            apps = mapOf(
                "com.example.alpha" to "route-b",
                "com.example.beta" to DIRECT,
                "com.example.gone" to "route-b",
            ),
            signers = mapOf(
                "com.example.alpha" to pinA,
                "com.example.beta" to pinA,
                "com.example.gone" to pinA,
            ),
        )
        val plan = VpnApps.plan(setup, setup.activeProfile!!, gateway, lockdown = false, selfPackage = "app.taildots")
        assertFalse(plan.hasProblems)
        assertEquals(setOf("com.example.alpha", "com.example.beta", "com.example.gamma"), plan.installed)
        assertEquals(setOf("com.example.gone"), plan.uninstalled)
        assertEquals(mapOf("com.example.alpha" to "route-b", "com.example.beta" to DIRECT), plan.assignments)
        assertEquals(listOf("com.example.beta"), plan.exclusions)
        assertEquals(listOf("route-a", "route-b"), plan.activeRouteIds)
        assertTrue(plan.sharedUidBlocked.isEmpty())
        assertTrue(plan.stale.isEmpty())
    }

    @Test
    fun planFailsClosedOnStaleMissingIdentityAndMissingRouteNamingTheApp() {
        val gateway = FakeAppGateway(
            installedPackages = mapOf(
                "com.example.alpha" to 10101,
                "com.example.beta" to 10102,
                "com.example.gamma" to 10103,
            ),
            identities = mapOf(
                "com.example.alpha" to AppIdentity(pinB, emptySet()),
                "com.example.beta" to null,
                "com.example.gamma" to AppIdentity(pinA, emptySet()),
            ),
            labels = mapOf("com.example.alpha" to "Alpha", "com.example.beta" to "Beta", "com.example.gamma" to "Gamma"),
        )
        val setup = setup(
            apps = mapOf(
                "com.example.alpha" to "route-a",
                "com.example.beta" to DIRECT,
                "com.example.gamma" to "route-gone",
            ),
            signers = mapOf(
                "com.example.alpha" to pinA,
                "com.example.beta" to pinA,
                "com.example.gamma" to pinA,
            ),
        )
        val plan = VpnApps.plan(setup, setup.activeProfile!!, gateway, lockdown = false, selfPackage = "app.taildots")
        assertTrue(plan.hasProblems)
        assertEquals(setOf("com.example.alpha"), plan.stale)
        assertEquals(setOf("com.example.beta"), plan.missingIdentity)
        assertEquals(setOf("com.example.gamma"), plan.missingRoute)
        assertTrue(plan.assignments.isEmpty())
        assertTrue(plan.exclusions.isEmpty())
        assertTrue(plan.problems.getValue("com.example.alpha").contains("Alpha"))
        assertTrue(plan.problems.getValue("com.example.alpha").contains("signing identity changed"))
        assertTrue(plan.problems.getValue("com.example.beta").contains("Beta"))
        assertTrue(plan.problems.getValue("com.example.beta").contains("no verifiable signing identity"))
        assertTrue(plan.problems.getValue("com.example.gamma").contains("Gamma"))
        assertTrue(plan.problems.getValue("com.example.gamma").contains("no longer exists"))
        assertEquals(listOf("route-a"), plan.activeRouteIds)
    }

    @Test
    fun rotationLineagePinStaysValidWhileReplacementAppIsStale() {
        val gateway = FakeAppGateway(
            installedPackages = mapOf("com.example.alpha" to 10101, "com.example.beta" to 10102),
            identities = mapOf(
                "com.example.alpha" to AppIdentity(pinA, setOf(pinA, pinB)),
                "com.example.beta" to AppIdentity(pinB, emptySet()),
            ),
        )
        val setup = setup(
            apps = mapOf("com.example.alpha" to DIRECT, "com.example.beta" to DIRECT),
            signers = mapOf("com.example.alpha" to pinB, "com.example.beta" to pinA),
        )
        val plan = VpnApps.plan(setup, setup.activeProfile!!, gateway, lockdown = false, selfPackage = "app.taildots")
        assertTrue("com.example.alpha" !in plan.stale)
        assertTrue("com.example.alpha" in plan.assignments)
        assertTrue("com.example.beta" in plan.stale)
        assertTrue(plan.problems.getValue("com.example.beta").contains("Beta"))
    }

    @Test
    fun sharedUidSiblingNeedingVpnKeepsDirectAppInsideUnlessEveryPackageIsDirect() {
        val gateway = FakeAppGateway(
            installedPackages = mapOf(
                "com.example.shared" to 10200,
                "com.example.sibling" to 10200,
                "com.example.other" to 10300,
                "com.example.other2" to 10300,
            ),
            uidOwners = mapOf(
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
            signers = listOf("com.example.shared", "com.example.sibling", "com.example.other", "com.example.other2")
                .associateWith { pinA },
        )
        val plan = VpnApps.plan(setup, setup.activeProfile!!, gateway, lockdown = false, selfPackage = "app.taildots")
        assertFalse(plan.hasProblems)
        assertEquals(listOf("com.example.sibling"), plan.sharedUidBlocked["com.example.shared"])
        assertEquals("route-b", plan.assignments["com.example.shared"])
        assertTrue("com.example.shared" !in plan.exclusions)
        assertTrue("com.example.other" in plan.exclusions)
        assertTrue("com.example.other2" in plan.exclusions)
        assertEquals(setOf("com.example.other", "com.example.other2"), plan.exclusions.toSet())
        assertEquals(listOf("route-a", "route-b"), plan.activeRouteIds)
    }

    @Test
    fun sharedUidDirectAppFollowsDefaultWhenSiblingFollowsDefaultAndExcludesUnderAllDirect() {
        val gateway = FakeAppGateway(
            installedPackages = mapOf("com.example.shared" to 10200, "com.example.sibling" to 10200),
            uidOwners = mapOf(10200 to listOf("com.example.shared", "com.example.sibling")),
        )
        val setup = setup(
            defaultRouteId = "route-a",
            apps = mapOf("com.example.shared" to DIRECT),
            signers = mapOf("com.example.shared" to pinA),
        )
        val plan = VpnApps.plan(setup, setup.activeProfile!!, gateway, lockdown = false, selfPackage = "app.taildots")
        assertEquals(listOf("com.example.sibling"), plan.sharedUidBlocked["com.example.shared"])
        assertEquals("route-a", plan.assignments["com.example.shared"])
        assertTrue(plan.exclusions.isEmpty())

        val directDefault = setup.copy(
            profiles = listOf(setup.activeProfile!!.copy(defaultRouteId = DIRECT)),
        )
        val plan2 = VpnApps.plan(directDefault, directDefault.activeProfile!!, gateway, lockdown = false, selfPackage = "app.taildots")
        assertTrue(plan2.sharedUidBlocked.isEmpty())
        assertEquals(listOf("com.example.shared"), plan2.exclusions)
    }

    @Test
    fun directDefaultKeepsGlobalTailnetRouteActive() {
        val gateway = FakeAppGateway(installedPackages = mapOf("com.example.alpha" to 10101))
        val tailnetSetup = setup(
            defaultRouteId = DIRECT,
            apps = mapOf("com.example.alpha" to "route-b"),
            signers = mapOf("com.example.alpha" to pinA),
            routes = listOf(
                VpnRoute("r-tailnet", "Tailnet", ROUTE_KIND_TAILNET),
                VpnRoute("route-a", "Route A", "test"),
                VpnRoute("route-b", "Route B", "test"),
            ),
        )
        val plan = VpnApps.plan(tailnetSetup, tailnetSetup.activeProfile!!, gateway, lockdown = false, selfPackage = "app.taildots")
        assertEquals(listOf("r-tailnet", "route-b"), plan.activeRouteIds)
        val noTailnet = setup(
            defaultRouteId = DIRECT,
            routes = listOf(VpnRoute("route-a", "Route A", "test")),
        )
        val plan2 = VpnApps.plan(noTailnet, noTailnet.activeProfile!!, FakeAppGateway(), lockdown = false, selfPackage = "app.taildots")
        assertTrue(plan2.activeRouteIds.isEmpty())
    }

    @Test
    fun lockdownNeverExcludesAppsButDirectChoicesStayStored() {
        val gateway = FakeAppGateway(installedPackages = mapOf("com.example.alpha" to 10101))
        val setup = setup(
            apps = mapOf("com.example.alpha" to DIRECT),
            signers = mapOf("com.example.alpha" to pinA),
        )
        val plan = VpnApps.plan(setup, setup.activeProfile!!, gateway, lockdown = true, selfPackage = "app.taildots")
        assertTrue(plan.exclusions.isEmpty())
        assertEquals(DIRECT, plan.assignments["com.example.alpha"])
        assertEquals(DIRECT, plan.stored["com.example.alpha"])
        assertEquals(setOf("com.example.alpha"), plan.installed)
        assertNotNull(plan.installed)
    }

    @Test
    fun planSkipsSelfPackageAndUncheckedPlanKeepsLegacySetupBehavior() {
        val gateway = FakeAppGateway(installedPackages = mapOf("app.taildots" to 10000, "com.example.alpha" to 10101))
        val setup = setup(
            apps = mapOf("app.taildots" to DIRECT, "com.example.alpha" to "route-b", "com.example.gone" to "route-a"),
            signers = mapOf("app.taildots" to pinA, "com.example.alpha" to pinA),
        )
        val plan = VpnApps.plan(setup, setup.activeProfile!!, gateway, lockdown = false, selfPackage = "app.taildots")
        assertFalse("app.taildots" in plan.installed)
        assertFalse("app.taildots" in plan.uninstalled)
        assertTrue(plan.exclusions.isEmpty())
        assertEquals("route-b", plan.assignments["com.example.alpha"])
        assertEquals(setOf("com.example.gone"), plan.uninstalled)

        val unchecked = VpnApps.unchecked(setup, setup.activeProfile!!, lockdown = false, selfPackage = "app.taildots")
        assertEquals(mapOf("com.example.alpha" to "route-b", "com.example.gone" to "route-a"), unchecked.assignments)
        assertTrue(unchecked.exclusions.isEmpty())
        assertNull(unchecked.problems["com.example.gone"])
    }

    @Test
    fun missingIdentityOrMissingPinFailsClosedEvenWhenAssignedDirect() {
        val gateway = FakeAppGateway(
            installedPackages = mapOf("com.example.alpha" to 10101, "com.example.beta" to 10102),
            identities = mapOf(
                "com.example.alpha" to AppIdentity(pinA, emptySet()),
                "com.example.beta" to AppIdentity(pinA, emptySet()),
            ),
        )
        val setup = setup(
            apps = mapOf("com.example.alpha" to DIRECT, "com.example.beta" to DIRECT),
            signers = mapOf("com.example.alpha" to pinB),
        )
        val plan = VpnApps.plan(setup, setup.activeProfile!!, gateway, lockdown = false, selfPackage = "app.taildots")
        assertTrue("com.example.alpha" in plan.stale)
        assertTrue("com.example.beta" in plan.stale)
        assertTrue(plan.assignments.isEmpty())
    }

    @Test
    fun installedPackageListFailureFallsBackToPerAppChecks() {
        val gateway = FakeAppGateway(installedPackages = mapOf("com.example.alpha" to 10101))
        gateway.failInstalledList = true
        val setup = setup(
            apps = mapOf("com.example.alpha" to DIRECT, "com.example.gone" to DIRECT),
            signers = mapOf("com.example.alpha" to pinA, "com.example.gone" to pinA),
        )
        val plan = VpnApps.plan(setup, setup.activeProfile!!, gateway, lockdown = false, selfPackage = "app.taildots")
        assertEquals(mapOf("com.example.alpha" to DIRECT), plan.assignments)
        assertEquals(setOf("com.example.gone"), plan.uninstalled)
    }

    @Test
    fun setAndRemoveAssignmentMaintainPinsAndRemoveClearsBoth() {
        val profile = VpnProfile(INITIAL_PROFILE_ID, "Default", apps = mapOf("a" to DIRECT), appSigners = mapOf("a" to pinA))
        val set = VpnApps.setAssignment(profile, "b", "route-b", pinB)
        assertEquals("route-b", set.apps["b"])
        assertEquals(pinB, set.appSigners["b"])
        val removed = VpnApps.removeAssignment(set, "a")
        assertFalse("a" in removed.apps)
        assertFalse("a" in removed.appSigners)
        assertTrue(removed.apps.containsKey("b"))
    }
}
