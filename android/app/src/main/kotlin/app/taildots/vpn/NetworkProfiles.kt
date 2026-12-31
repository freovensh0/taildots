package app.taildots.vpn

import kotlinx.serialization.Serializable

const val WIFI = "wifi"
const val MOBILE = "mobile"
val NET_KINDS = setOf(WIFI, MOBILE)
const val MAX_WIFI_RULES = 64
const val WIFI_NAME_PREFIX = "wifi:"

@Serializable
data class WifiRule(
    val name: String,
    val profileId: String,
)

data class TypedWifiName(val name: String?, val error: String?)

data class ReassignWifiPrompt(
    val title: String,
    val body: String,
    val confirm: String,
)

object NetworkProfiles {
    private const val UNKNOWN_SSID = "<unknown ssid>"
    private const val WIFI_NAME_BYTES = 32
    const val WIFI_RULES_FULL = "taildots keeps up to $MAX_WIFI_RULES Wi-Fi names."
    const val WIFI_NAME_BLANK = "Type a Wi-Fi name."
    const val WIFI_NAME_TOO_LONG = "A Wi-Fi name is at most 32 bytes."
    const val WIFI_NAME_CONTROL = "A Wi-Fi name can't have control characters."
    const val WIFI_NAME_INVALID = "That isn't a valid Wi-Fi name."

    const val LEAD = "Give a Wi-Fi its own profile, by name"
    const val OFF_BODY = "Off, nothing changes: one profile for every Wi-Fi, one for mobile data."
    const val LOCATION_NOTE = "Android treats Wi-Fi names as location. To read the name while the app is closed, taildots needs precise location and 'Allow all the time'. Saved Wi-Fi names are included when you export a backup."
    const val REMINDER_NOTE = "Android may remind you now and then that taildots used location in the background."
    const val COPIED_NOTE = "Another network can copy a Wi-Fi name. taildots would then switch to that name's profile there too."
    const val PASSWORD_NOTE = "Only Wi-Fi networks with a password switch by name."
    const val CAPTION = "Assign Wi-Fi names on the Profiles page. Turning this off keeps them for later."

    fun wifiRuleName(raw: String): String? = raw.takeIf {
        it.isNotBlank() && it != UNKNOWN_SSID && it.none(Char::isISOControl) &&
            it.toByteArray(Charsets.UTF_8).size <= WIFI_NAME_BYTES
    }

    fun validWifiName(raw: String): Boolean = wifiRuleName(raw) != null

    fun typedWifiName(raw: String): TypedWifiName {
        if (raw.isEmpty()) return TypedWifiName(null, null)
        wifiRuleName(raw)?.let { return TypedWifiName(it, null) }
        val error = when {
            raw.isBlank() -> WIFI_NAME_BLANK
            raw.any(Char::isISOControl) -> WIFI_NAME_CONTROL
            raw.toByteArray(Charsets.UTF_8).size > WIFI_NAME_BYTES -> WIFI_NAME_TOO_LONG
            else -> WIFI_NAME_INVALID
        }
        return TypedWifiName(null, error)
    }

    fun parseWifiSsid(raw: String?): String? {
        val value = raw ?: return null
        if (value.length < 2 || !value.startsWith('"') || !value.endsWith('"')) return null
        return wifiRuleName(value.substring(1, value.length - 1))
    }

    fun ruleKey(kind: String?, wifiName: String? = null, rules: Map<String, String> = emptyMap()): String? {
        val named = if (kind == WIFI && wifiName != null) WIFI_NAME_PREFIX + wifiName else null
        return if (named != null && named in rules) named else kind
    }

    fun effectiveRule(setup: VpnSetup, kind: String, wifiName: String? = null): String? {
        if (kind == WIFI && setup.perWifi && wifiName != null && setup.onWifi.containsKey(wifiName)) {
            return setup.onWifi[wifiName]
        }
        return setup.onNet[kind]
    }

    fun validateRuleTarget(setup: VpnSetup, profileId: String): String? {
        val profile = setup.profiles.firstOrNull { it.id == profileId } ?: return "Profile not found."
        if (profile.defaultRouteId.isNullOrBlank()) return "This profile needs a default route first."
        return null
    }

    fun isReady(profile: VpnProfile): Boolean = !profile.defaultRouteId.isNullOrBlank()

    fun setKindRule(setup: VpnSetup, kind: String, profileId: String?): VpnSetup {
        if (kind !in NET_KINDS) return setup
        val onNet = setup.onNet.toMutableMap()
        if (profileId == null) {
            onNet.remove(kind)
        } else {
            validateRuleTarget(setup, profileId)?.let { throw IllegalArgumentException(it) }
            onNet[kind] = profileId
        }
        return setup.copy(onNet = onNet, version = VpnSetup.FORMAT_VERSION)
    }

    fun setWifiRule(setup: VpnSetup, name: String, profileId: String?): VpnSetup {
        val onWifi = setup.onWifi.toMutableMap()
        if (profileId == null) {
            onWifi.remove(name)
        } else {
            val checked = typedWifiName(name)
            require(checked.name != null) { checked.error ?: WIFI_NAME_INVALID }
            validateRuleTarget(setup, profileId)?.let { throw IllegalArgumentException(it) }
            if (name !in onWifi && onWifi.size >= MAX_WIFI_RULES) throw IllegalArgumentException(WIFI_RULES_FULL)
            onWifi[name] = profileId
        }
        return setup.copy(onWifi = onWifi, version = VpnSetup.FORMAT_VERSION)
    }

    fun setPerWifi(setup: VpnSetup, enabled: Boolean): VpnSetup =
        setup.copy(perWifi = enabled, version = VpnSetup.FORMAT_VERSION)

    fun removeProfileRules(setup: VpnSetup, profileId: String): VpnSetup = setup.copy(
        onNet = setup.onNet.filterValues { it != profileId },
        onWifi = setup.onWifi.filterValues { it != profileId },
    )

    fun applyDeleteProfile(setup: VpnSetup, profileId: String): VpnSetup =
        removeProfileRules(VpnProfiles.delete(setup, profileId), profileId)

    fun reassignPrompt(setup: VpnSetup, name: String, profileId: String): ReassignWifiPrompt? {
        val fromId = setup.onWifi[name] ?: return null
        if (fromId == profileId) return null
        val from = setup.profiles.firstOrNull { it.id == fromId }?.name ?: return null
        val to = setup.profiles.firstOrNull { it.id == profileId }?.name ?: return null
        return ReassignWifiPrompt(
            title = "Move $name to $to?",
            body = "$name is assigned to $from now. While taildots is connected, it switches to $to instead: a few seconds after you leave taildots if the phone is on it now, otherwise the next time the phone joins it.",
            confirm = "Move to $to",
        )
    }

    fun saveError(setup: VpnSetup, name: String): String {
        val checked = typedWifiName(name)
        return when {
            checked.name == null -> checked.error ?: WIFI_NAME_INVALID
            checked.name !in setup.onWifi && setup.onWifi.size >= MAX_WIFI_RULES -> WIFI_RULES_FULL
            else -> WIFI_NAME_INVALID
        }
    }
}
