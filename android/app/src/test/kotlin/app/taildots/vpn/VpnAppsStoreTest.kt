package app.taildots.vpn

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VpnAppsStoreTest {
    private val tempDirs = mutableListOf<File>()

    @After
    fun cleanup() {
        tempDirs.forEach { it.deleteRecursively() }
    }

    private fun tempDir(): File =
        Files.createTempDirectory("taildots-apps-store").toFile().also { tempDirs += it }

    private val pinA = "a".repeat(64)
    private val pinB = "b".repeat(64)

    private fun setup(): VpnSetup = VpnSetup(
        routes = listOf(VpnRoute("route-a", "Route A", "test"), VpnRoute("route-b", "Route B", "test")),
        profiles = listOf(
            VpnProfile(
                id = INITIAL_PROFILE_ID,
                name = "Default",
                defaultRouteId = "route-a",
                apps = mapOf("com.example.alpha" to "route-b", "com.example.beta" to DIRECT),
                appSigners = mapOf("com.example.alpha" to pinA, "com.example.beta" to pinB),
            ),
            VpnProfile(id = "p-other", name = "Other", defaultRouteId = DIRECT),
        ),
        activeProfileId = INITIAL_PROFILE_ID,
    )

    @Test
    fun appsAndPinsPersistSealedAndRoundTrip() {
        val dir = tempDir()
        val keys = InMemoryVpnKeyProvider()
        val store = VpnStore(dir, keys)
        store.load()
        assertTrue(store.update { setup() } is VpnStoreResult.Success)
        val raw = File(dir, "setup.bin").readBytes().toString(Charsets.ISO_8859_1)
        for (secret in listOf(pinA, pinB, "com.example.alpha", "com.example.beta")) {
            assertFalse("sealed store leaked $secret", raw.contains(secret))
        }
        val reopened = VpnStore(dir, keys).load() as VpnStoreState.Ready
        val profile = reopened.setup.profiles.first { it.id == INITIAL_PROFILE_ID }
        assertEquals(mapOf("com.example.alpha" to "route-b", "com.example.beta" to DIRECT), profile.apps)
        assertEquals(mapOf("com.example.alpha" to pinA, "com.example.beta" to pinB), profile.appSigners)
        assertTrue(reopened.setup.profiles.first { it.id == "p-other" }.apps.isEmpty())
    }

    @Test
    fun newProfileStartsWithoutAppsOrPinsWhileRenameAndDeletePreserveOrRemoveAssignments() {
        val base = setup()
        val created = VpnProfiles.newProfile(base, "Fresh", "p-fresh")
        val fresh = created.profiles.first { it.id == "p-fresh" }
        assertTrue(fresh.apps.isEmpty())
        assertTrue(fresh.appSigners.isEmpty())
        assertEquals("p-fresh", created.activeProfileId)
        val original = created.profiles.first { it.id == INITIAL_PROFILE_ID }
        assertEquals(base.activeProfile!!.apps, original.apps)
        assertEquals(base.activeProfile!!.appSigners, original.appSigners)

        val renamed = VpnProfiles.rename(created, "p-fresh", "Renamed")
        assertTrue(renamed.profiles.first { it.id == "p-fresh" }.apps.isEmpty())
        assertTrue(renamed.profiles.first { it.id == "p-fresh" }.appSigners.isEmpty())

        val deleted = VpnProfiles.delete(renamed, "p-fresh")
        assertFalse(deleted.profiles.any { it.id == "p-fresh" })
        assertEquals(base.activeProfile!!.apps, deleted.profiles.first { it.id == INITIAL_PROFILE_ID }.apps)
        assertEquals(base.activeProfile!!.appSigners, deleted.profiles.first { it.id == INITIAL_PROFILE_ID }.appSigners)
    }

    @Test
    fun switchingProfilesAppliesTargetAssignments() {
        val base = setup()
        val selected = VpnProfiles.select(base, "p-other")
        assertEquals("p-other", selected.activeProfileId)
        assertTrue(selected.activeProfile!!.apps.isEmpty())
        assertEquals(setOf("com.example.alpha", "com.example.beta"), base.activeProfile!!.apps.keys)
    }

    @Test
    fun followDefaultRemovesAssignmentAndPin() {
        val base = setup()
        val updated = VpnApps.updateActiveProfile(base) { profile -> VpnApps.removeAssignment(profile, "com.example.alpha") }
        val active = updated.activeProfile!!
        assertEquals(mapOf("com.example.beta" to DIRECT), active.apps)
        assertEquals(mapOf("com.example.beta" to pinB), active.appSigners)
        val removedMissing = VpnApps.removeAssignment(active, "com.example.absent")
        assertEquals(active, removedMissing)
    }

    @Test
    fun atomicBulkUpdateRollsBackWholeBatchOnStoreFailure() {
        val dir = tempDir()
        val keys = InMemoryVpnKeyProvider()
        var failWrites = false
        val store = VpnStore(dir, keys, writer = { target, bytes ->
            if (failWrites) throw java.io.IOException("disk full")
            atomicWriteFile(target, bytes)
        })
        store.load()
        assertTrue(store.update { setup() } is VpnStoreResult.Success)
        val before = store.readySetup()!!
        failWrites = true
        val batch = VpnApps.updateActiveProfile(before) { profile ->
            val first = VpnApps.setAssignment(profile, "com.example.alpha", DIRECT, pinA)
            VpnApps.setAssignment(first, "com.example.beta", "route-b", pinB)
        }
        val result = store.update { batch }
        assertTrue(result is VpnStoreResult.SaveFailed)
        assertEquals(before, store.readySetup())
        assertEquals("route-b", store.readySetup()!!.activeProfile!!.apps["com.example.alpha"])
        assertEquals(DIRECT, store.readySetup()!!.activeProfile!!.apps["com.example.beta"])
        assertNotNull(store.saveError.value)

        failWrites = false
        assertTrue(store.retrySave())
        val after = store.readySetup()!!
        assertEquals(DIRECT, after.activeProfile!!.apps["com.example.alpha"])
        assertEquals("route-b", after.activeProfile!!.apps["com.example.beta"])
        assertNull(store.saveError.value)
    }

    @Test
    fun uninstalledAssignmentsAreSkippedAndReactivateWhenReinstalledWithAcceptedSigner() {
        val gateway = FakeAppGateway(
            installedPackages = mapOf("com.example.alpha" to 10101),
            identities = mapOf(
                "com.example.alpha" to AppIdentity(pinA, emptySet()),
                "com.example.beta" to AppIdentity(pinB, emptySet()),
            ),
        )
        val base = setup()
        val initial = VpnApps.plan(base, base.activeProfile!!, gateway, lockdown = false, selfPackage = "app.taildots")
        assertEquals(setOf("com.example.beta"), initial.uninstalled)
        assertEquals(mapOf("com.example.alpha" to "route-b"), initial.assignments)
        assertEquals(listOf("route-a", "route-b"), initial.activeRouteIds)
        assertFalse(initial.hasProblems)

        gateway.install("com.example.beta", 10102, "Beta")
        val reinstalled = VpnApps.plan(base, base.activeProfile!!, gateway, lockdown = false, selfPackage = "app.taildots")
        assertTrue(reinstalled.uninstalled.isEmpty())
        assertEquals(DIRECT, reinstalled.assignments["com.example.beta"])
        assertEquals(listOf("com.example.beta"), reinstalled.exclusions)

        gateway.identities = gateway.identities + ("com.example.beta" to AppIdentity("c".repeat(64), emptySet()))
        val resigned = VpnApps.plan(base, base.activeProfile!!, gateway, lockdown = false, selfPackage = "app.taildots")
        assertEquals(setOf("com.example.beta"), resigned.stale)
        assertTrue(resigned.hasProblems)
        assertTrue(resigned.problems.getValue("com.example.beta").contains("Beta"))
    }

    @Test
    fun storeSerializedWritesKeepLastUpdateAndNoPartialState() {
        val dir = tempDir()
        val keys = InMemoryVpnKeyProvider()
        val store = VpnStore(dir, keys)
        store.load()
        assertTrue(store.update { setup() } is VpnStoreResult.Success)
        val updates = (1..6).map { index ->
            store.update { current ->
                VpnApps.updateActiveProfile(current) { profile ->
                    VpnApps.setAssignment(profile, "com.example.alpha", if (index % 2 == 0) DIRECT else "route-a", pinA)
                }
            }
        }
        assertTrue(updates.all { it is VpnStoreResult.Success })
        val reopened = VpnStore(dir, keys).load() as VpnStoreState.Ready
        assertEquals(DIRECT, reopened.setup.activeProfile!!.apps["com.example.alpha"])
        assertEquals(DIRECT, reopened.setup.activeProfile!!.apps["com.example.beta"])
    }

    @Test
    fun controllerApplyAppAssignmentsIsAtomicAndRejectsInvalidBatchNamingTheApp() = runBlocking {
        val store = VpnStore(tempDir(), InMemoryVpnKeyProvider())
        store.load()
        assertTrue(store.update { setup() } is VpnStoreResult.Success)
        val gateway = FakeAppGateway(
            installedPackages = mapOf(
                "com.example.alpha" to 10101,
                "com.example.beta" to 10102,
                "com.example.gamma" to 10103,
            ),
            identities = mapOf(
                "com.example.alpha" to AppIdentity(pinA, emptySet()),
                "com.example.beta" to AppIdentity(pinB, emptySet()),
                "com.example.gamma" to null,
            ),
            labels = mapOf("com.example.alpha" to "Alpha", "com.example.beta" to "Beta", "com.example.gamma" to "Gamma"),
        )
        val controller = VpnController(
            store = store,
            consent = FakeVpnConsentGateway(),
            launcher = FakeVpnServiceLauncher(),
            stateStore = VpnStateStore(),
            markers = FakeVpnMarkers(),
            scheduler = FakeVpnScheduler(),
            ioDispatcher = Dispatchers.Unconfined,
            companion = gateway,
            selfPackage = "app.taildots",
        )
        val before = store.readySetup()!!.activeProfile!!
        val failed = controller.applyAppAssignments(
            mapOf("com.example.alpha" to DIRECT, "com.example.gamma" to DIRECT),
        )
        assertTrue(failed is VpnAppResult.Invalid)
        assertTrue((failed as VpnAppResult.Invalid).message.contains("Gamma"))
        assertTrue(failed.message.contains("signing identity"))
        assertEquals(before, store.readySetup()!!.activeProfile)
        assertEquals("route-b", store.readySetup()!!.activeProfile!!.apps["com.example.alpha"])

        val missingRoute = controller.applyAppAssignments(mapOf("com.example.alpha" to "route-gone"))
        assertTrue(missingRoute is VpnAppResult.Invalid)
        assertTrue((missingRoute as VpnAppResult.Invalid).message.contains("Alpha"))
        assertEquals(before, store.readySetup()!!.activeProfile)

        val unknown = controller.setAppAssignment("com.example.absent", DIRECT)
        assertTrue(unknown is VpnAppResult.Invalid)
        assertEquals(before, store.readySetup()!!.activeProfile)

        val self = controller.setAppAssignment("app.taildots", DIRECT)
        assertTrue(self is VpnAppResult.Invalid)
        assertTrue((self as VpnAppResult.Invalid).message.contains("taildots"))

        val success = controller.applyAppAssignments(
            mapOf("com.example.alpha" to DIRECT, "com.example.beta" to null),
        )
        assertTrue(success is VpnAppResult.Success)
        val after = store.readySetup()!!.activeProfile!!
        assertEquals(DIRECT, after.apps["com.example.alpha"])
        assertFalse("com.example.beta" in after.apps)
        assertFalse("com.example.beta" in after.appSigners)
        assertEquals(pinA, after.appSigners["com.example.alpha"])
    }

    @Test
    fun storeWriteFailureDuringBulkApplyKeepsPreviousAssignments() = runBlocking {
        val dir = tempDir()
        val keys = InMemoryVpnKeyProvider()
        var failWrites = false
        val store = VpnStore(dir, keys, writer = { target, bytes ->
            if (failWrites) throw java.io.IOException("disk full")
            atomicWriteFile(target, bytes)
        })
        store.load()
        assertTrue(store.update { setup() } is VpnStoreResult.Success)
        val gateway = FakeAppGateway(
            installedPackages = mapOf("com.example.alpha" to 10101, "com.example.beta" to 10102),
        )
        val controller = VpnController(
            store = store,
            consent = FakeVpnConsentGateway(),
            launcher = FakeVpnServiceLauncher(),
            stateStore = VpnStateStore(),
            markers = FakeVpnMarkers(),
            scheduler = FakeVpnScheduler(),
            ioDispatcher = Dispatchers.Unconfined,
            companion = gateway,
            selfPackage = "app.taildots",
        )
        val before = store.readySetup()!!.activeProfile!!
        failWrites = true
        val result = controller.applyAppAssignments(
            mapOf("com.example.alpha" to DIRECT, "com.example.beta" to "route-a"),
        )
        assertTrue(result is VpnAppResult.SaveFailed)
        assertEquals(before, store.readySetup()!!.activeProfile)
    }

    @Test
    fun routeReferencingProfilesNameApps() {
        val base = setup()
        val refs = VpnRoutes.referencingProfiles(base, "route-b")
        assertEquals(1, refs.size)
        assertTrue(refs.single().contains("Default"))
        assertTrue(refs.single().contains("apps: com.example.alpha"))
        assertFalse(refs.single().contains("com.example.beta"))
    }
}
