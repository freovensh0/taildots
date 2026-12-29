package app.taildots.vpn

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VpnProfilesTest {
    @Test
    fun nameValidationTrimsLimitsRejectsControlAndDuplicates() {
        val setup = VpnSetup.fresh()
        assertEquals(VpnNameResult.Invalid("Enter a profile name."), VpnProfiles.validateName("   ", setup))
        assertEquals(VpnNameResult.Valid("Work"), VpnProfiles.validateName("  Work  ", setup))
        val twentyFour = "a".repeat(24)
        assertEquals(VpnNameResult.Valid(twentyFour), VpnProfiles.validateName(twentyFour, setup))
        assertEquals(
            VpnNameResult.Invalid("Use 24 characters or fewer."),
            VpnProfiles.validateName("a".repeat(25), setup),
        )
        assertEquals(
            VpnNameResult.Invalid("Profile names can't contain control characters."),
            VpnProfiles.validateName("Bad\u0007Name", setup),
        )
        assertEquals(
            VpnNameResult.Invalid("Profile names can't contain control characters."),
            VpnProfiles.validateName("Bad\u202EName", setup),
        )
        assertEquals(
            VpnNameResult.Invalid("A profile with this name already exists."),
            VpnProfiles.validateName("default", setup),
        )
        val withWork = VpnProfiles.newProfile(setup, "Work", "p-work")
        assertEquals(
            VpnNameResult.Invalid("A profile with this name already exists."),
            VpnProfiles.validateName("WORK", withWork),
        )
        assertEquals(VpnNameResult.Valid("work"), VpnProfiles.validateName("work", withWork, exceptProfileId = "p-work"))
    }

    @Test
    fun newProfileStartsEmptyAndMakesNewProfileActive() {
        val base = VpnSetup(
            routes = listOf(VpnRoute("route-a", "Route A", "test")),
            profiles = listOf(
                VpnProfile(
                    id = INITIAL_PROFILE_ID,
                    name = "Default",
                    defaultRouteId = "route-a",
                    apps = mapOf("com.example" to "route-a"),
                    appSigners = mapOf("com.example" to "pin"),
                ),
            ),
            activeProfileId = INITIAL_PROFILE_ID,
        )
        val next = VpnProfiles.newProfile(base, "Fresh", "p-fresh")
        assertEquals(2, next.profiles.size)
        assertEquals("p-fresh", next.activeProfileId)
        val fresh = next.profiles.first { it.id == "p-fresh" }
        assertEquals("Fresh", fresh.name)
        assertNull(fresh.defaultRouteId)
        assertTrue(fresh.apps.isEmpty())
        assertTrue(fresh.appSigners.isEmpty())
        val original = next.profiles.first { it.id == INITIAL_PROFILE_ID }
        assertEquals("route-a", original.defaultRouteId)
        assertEquals(mapOf("com.example" to "route-a"), original.apps)
    }

    @Test
    fun profileLimitIsTwenty() {
        var setup = VpnSetup.fresh()
        for (index in 1 until MAX_PROFILES) {
            val id = "p-$index"
            val validation = VpnProfiles.validateName("Profile $index", setup)
            assertTrue(validation is VpnNameResult.Valid)
            setup = VpnProfiles.newProfile(setup, (validation as VpnNameResult.Valid).name, id)
        }
        assertEquals(MAX_PROFILES, setup.profiles.size)
        assertEquals(MAX_PROFILES, setup.profiles.map { it.name.lowercase() }.distinct().size)
    }

    @Test
    fun selectRenameDeleteRulesAndNoAutomaticSwitch() {
        val setup = VpnSetup.fresh()
        val one = VpnProfiles.newProfile(setup, "One", "p-one")
        val two = VpnProfiles.newProfile(one, "Two", "p-two")
        assertEquals("p-two", two.activeProfileId)

        val selected = VpnProfiles.select(two, "p-one")
        assertEquals("p-one", selected.activeProfileId)

        val renamed = VpnProfiles.rename(selected, "p-two", "Renamed")
        assertEquals("p-one", renamed.activeProfileId)
        assertEquals("Renamed", renamed.profiles.first { it.id == "p-two" }.name)

        val deleted = VpnProfiles.delete(renamed, "p-two")
        assertEquals(listOf("Default", "One"), deleted.profiles.map { it.name })
        assertEquals("p-one", deleted.activeProfileId)
        assertFalse(deleted.profiles.any { it.id == "p-two" })
    }

    @Test
    fun writeThroughPersistenceRoundTripsProfiles() {
        val dir = Files.createTempDirectory("taildots-vpn-profiles").toFile()
        try {
            val keys = InMemoryVpnKeyProvider()
            val store = VpnStore(dir, keys)
            store.load()
            val saved = store.update { setup ->
                val withWork = VpnProfiles.newProfile(setup, "Work", "p-work")
                VpnProfiles.select(withWork, INITIAL_PROFILE_ID)
            }
            assertTrue(saved is VpnStoreResult.Success)
            val reopened = VpnStore(dir, keys).load() as VpnStoreState.Ready
            assertEquals(listOf("Default", "Work"), reopened.setup.profiles.map { it.name })
            assertEquals(INITIAL_PROFILE_ID, reopened.setup.activeProfileId)
            val routeSetup = reopened.setup.copy(
                routes = listOf(VpnRoute("r-1", "Route One", "test")),
                profiles = reopened.setup.profiles.map { profile ->
                    if (profile.id == "p-work") profile.copy(defaultRouteId = "r-1") else profile
                },
            )
            val stored = store.update { routeSetup }
            assertTrue(stored is VpnStoreResult.Success)
            val finalSetup = (VpnStore(dir, keys).load() as VpnStoreState.Ready).setup
            assertEquals("r-1", finalSetup.profiles.first { it.id == "p-work" }.defaultRouteId)
            assertNull(finalSetup.profiles.first { it.id == INITIAL_PROFILE_ID }.defaultRouteId)
            assertNotNull(finalSetup.route("r-1"))
        } finally {
            dir.deleteRecursively()
        }
    }
}