package app.taildots.vpn

import kotlinx.serialization.Serializable

const val MAX_WIFI_RULES = 64

@Serializable
data class WifiRule(
    val name: String,
    val profileId: String,
)

object NetworkProfiles {
    private const val UNKNOWN_SSID = "<unknown ssid>"

    fun validWifiName(raw: String): Boolean {
        if (raw.isEmpty() || raw == UNKNOWN_SSID) return false
        if (raw.any { it.isISOControl() }) return false
        return raw.toByteArray(Charsets.UTF_8).size <= 32
    }

    fun parseWifiSsid(raw: String?): String? {
        val value = raw ?: return null
        if (value.length < 2 || !value.startsWith('"') || !value.endsWith('"')) return null
        val name = value.substring(1, value.length - 1)
        return name.takeIf(::validWifiName)
    }

    fun ruleKey(kind: String, wifiName: String? = null): String =
        if (wifiName != null) "wifi:$wifiName" else kind

    fun effectiveRule(setup: VpnSetup, kind: String, wifiName: String? = null): String? {
        if (kind == "wifi" && setup.perWifi && wifiName != null && setup.onWifi.containsKey(wifiName)) {
            return setup.onWifi[wifiName]
        }
        return setup.onNet[kind]
    }

    fun validateRuleTarget(setup: VpnSetup, profileId: String): String? {
        val profile = setup.profiles.firstOrNull { it.id == profileId } ?: return "Profile not found."
        if (profile.defaultRouteId.isNullOrBlank()) return "This profile needs a default route first."
        return null
    }

    fun setKindRule(setup: VpnSetup, kind: String, profileId: String?): VpnSetup {
        if (kind !in setOf("wifi", "mobile")) return setup
        val onNet = setup.onNet.toMutableMap()
        if (profileId == null) onNet.remove(kind) else {
            validateRuleTarget(setup, profileId)?.let { throw IllegalArgumentException(it) }
            onNet[kind] = profileId
        }
        return setup.copy(onNet = onNet)
    }

    fun setWifiRule(setup: VpnSetup, name: String, profileId: String?): VpnSetup {
        val onWifi = setup.onWifi.toMutableMap()
        if (profileId == null) {
            onWifi.remove(name)
        } else {
            require(validWifiName(name)) { "Enter a valid Wi-Fi name." }
            validateRuleTarget(setup, profileId)?.let { throw IllegalArgumentException(it) }
            if (name !in onWifi && onWifi.size >= MAX_WIFI_RULES) throw IllegalArgumentException("You can keep up to $MAX_WIFI_RULES Wi-Fi rules.")
            onWifi[name] = profileId
        }
        return setup.copy(onWifi = onWifi)
    }

    fun setPerWifi(setup: VpnSetup, enabled: Boolean): VpnSetup = setup.copy(perWifi = enabled)

    fun removeProfileRules(setup: VpnSetup, profileId: String): VpnSetup = setup.copy(
        onNet = setup.onNet.filterValues { it != profileId },
        onWifi = setup.onWifi.filterValues { it != profileId },
    )

    fun applyDeleteProfile(setup: VpnSetup, profileId: String): VpnSetup =
        removeProfileRules(VpnProfiles.delete(setup, profileId), profileId)
}
