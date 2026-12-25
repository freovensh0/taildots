package app.taildots.vpn

import java.text.BreakIterator
import java.util.UUID
import kotlinx.serialization.Serializable

// Derived from Unbraid vpn and data models, GPL-3.0-or-later.

const val DIRECT = "direct"
const val TS_TAG = "home-ts"
const val MAX_PROFILES = 20
const val PROFILE_NAME_MAX = 24
const val INITIAL_PROFILE_ID = "default"
const val DEFAULT_PROFILE_NAME = "Default"

private const val BIDI_CONTROLS = "\u200E\u200F\u202A\u202B\u202C\u202D\u202E\u2066\u2067\u2068\u2069\u061C\u2028\u2029"

@Serializable
data class VpnRoute(
    val id: String,
    val name: String,
    val kind: String = "",
)

@Serializable
data class VpnProfile(
    val id: String,
    val name: String,
    val defaultRouteId: String? = null,
    val appAssignments: Map<String, String> = emptyMap(),
)

@Serializable
data class VpnSetup(
    val version: Int = FORMAT_VERSION,
    val routes: List<VpnRoute> = emptyList(),
    val profiles: List<VpnProfile> = listOf(defaultProfile()),
    val activeProfileId: String = INITIAL_PROFILE_ID,
) {
    val activeProfile: VpnProfile?
        get() = profiles.firstOrNull { it.id == activeProfileId } ?: profiles.firstOrNull()

    fun route(id: String?): VpnRoute? = id?.let { target -> routes.firstOrNull { it.id == target } }

    companion object {
        const val FORMAT_VERSION = 1

        fun defaultProfile(): VpnProfile = VpnProfile(
            id = INITIAL_PROFILE_ID,
            name = DEFAULT_PROFILE_NAME,
        )

        fun fresh(): VpnSetup = VpnSetup(
            version = FORMAT_VERSION,
            routes = emptyList(),
            profiles = listOf(defaultProfile()),
            activeProfileId = INITIAL_PROFILE_ID,
        )
    }
}

sealed interface VpnNameResult {
    data class Valid(val name: String) : VpnNameResult
    data class Invalid(val message: String) : VpnNameResult
}

object VpnProfiles {
    fun graphemeCount(value: String): Int {
        val iterator = BreakIterator.getCharacterInstance()
        iterator.setText(value)
        var count = 0
        while (iterator.next() != BreakIterator.DONE) count++
        return count
    }

    fun validateName(raw: String, setup: VpnSetup, exceptProfileId: String? = null): VpnNameResult {
        val name = raw.trim()
        if (name.isEmpty()) return VpnNameResult.Invalid("Enter a profile name.")
        if (graphemeCount(name) > PROFILE_NAME_MAX) {
            return VpnNameResult.Invalid("Use $PROFILE_NAME_MAX characters or fewer.")
        }
        if (name.any { it.isISOControl() || it in BIDI_CONTROLS }) {
            return VpnNameResult.Invalid("Profile names can't contain control characters.")
        }
        val duplicate = setup.profiles.any { profile ->
            profile.id != exceptProfileId && profile.name.equals(name, ignoreCase = true)
        }
        if (duplicate) return VpnNameResult.Invalid("A profile with this name already exists.")
        return VpnNameResult.Valid(name)
    }

    fun newProfileId(): String = "p-${UUID.randomUUID()}"

    fun saveAs(setup: VpnSetup, name: String, newId: String): VpnSetup {
        val active = setup.activeProfile ?: error("No active profile")
        require(setup.profiles.size < MAX_PROFILES) { "Profile limit reached" }
        val copy = active.copy(id = newId, name = name, appAssignments = active.appAssignments.toMap())
        return setup.copy(profiles = setup.profiles + copy, activeProfileId = newId)
    }

    fun select(setup: VpnSetup, profileId: String): VpnSetup =
        setup.copy(activeProfileId = profileId)

    fun rename(setup: VpnSetup, profileId: String, name: String): VpnSetup =
        setup.copy(
            profiles = setup.profiles.map { profile ->
                if (profile.id == profileId) profile.copy(name = name) else profile
            },
        )

    fun delete(setup: VpnSetup, profileId: String): VpnSetup =
        setup.copy(
            profiles = setup.profiles.filterNot { it.id == profileId },
        )

    fun revertActiveProfile(setup: VpnSetup, profileId: String): VpnSetup =
        if (setup.profiles.any { it.id == profileId }) setup.copy(activeProfileId = profileId) else setup
}