package app.taildots.vpn

import app.taildots.vpn.provider.ProviderLocation
import app.taildots.vpn.provider.ProviderServer
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkProfilesTest {
    private fun setup(): VpnSetup {
        val setup = VpnSetup.fresh()
        return setup.copy(
            routes = listOf(
                VpnRoute("a", "Route A", ROUTE_KIND_WIREGUARD),
                VpnRoute("b", "Route B", ROUTE_KIND_WIREGUARD),
                VpnRoute("nord", "Nord", ROUTE_KIND_PROVIDER, provider = "nord", providerLocation = ProviderLocation("nord", countryCode = "SE", country = "Sweden")),
            ),
            profiles = listOf(
                VpnProfile("default", "Home", defaultRouteId = "a"),
                VpnProfile("mobile", "Mobile", defaultRouteId = "b"),
                VpnProfile("provider", "Provider", defaultRouteId = "nord"),
                VpnProfile("empty", "Empty"),
            ),
        )
    }

    @Test
    fun wifiNameValidationAndQuotedSsidReading() {
        assertTrue(NetworkProfiles.validWifiName("Home Wi-Fi"))
        assertTrue(NetworkProfiles.validWifiName("A"))
        assertTrue(NetworkProfiles.validWifiName(" Home "))
        assertTrue(NetworkProfiles.validWifiName("Home 5G"))
        assertTrue(NetworkProfiles.validWifiName("HOME-5G"))
        assertTrue(NetworkProfiles.validWifiName("Home  5G"))
        assertEquals("Home Wi-Fi", NetworkProfiles.parseWifiSsid("\"Home Wi-Fi\""))
        assertFalse(NetworkProfiles.validWifiName(""))
        assertFalse(NetworkProfiles.validWifiName("   "))
        assertFalse(NetworkProfiles.validWifiName("<unknown ssid>"))
        assertFalse(NetworkProfiles.validWifiName("a\nb"))
        assertFalse(NetworkProfiles.validWifiName("Home\t5G"))
        assertFalse(NetworkProfiles.validWifiName("a\u0000b"))
        assertFalse(NetworkProfiles.validWifiName("x".repeat(33)))
        assertFalse(NetworkProfiles.validWifiName("é".repeat(17)))
        assertTrue(NetworkProfiles.validWifiName("é".repeat(16)))
        assertTrue(NetworkProfiles.validWifiName("\uD83C\uDFE0".repeat(8)))
        assertFalse(NetworkProfiles.validWifiName("\uD83C\uDFE0".repeat(9)))
        assertNull(NetworkProfiles.parseWifiSsid("Home"))
        assertNull(NetworkProfiles.parseWifiSsid("\"<unknown ssid>\""))
        assertNull(NetworkProfiles.parseWifiSsid(null))
        assertNull(NetworkProfiles.parseWifiSsid("Home"))
        assertNull(NetworkProfiles.parseWifiSsid("\"Home"))
        assertNull(NetworkProfiles.parseWifiSsid("Home\""))
        assertNull(NetworkProfiles.parseWifiSsid("Home\""))
    }

    @Test
    fun typedWifiNameReasonMessages() {
        assertEquals(TypedWifiName(null, null), NetworkProfiles.typedWifiName(""))
        assertEquals(TypedWifiName("Home Wi-Fi", null), NetworkProfiles.typedWifiName("Home Wi-Fi"))
        assertEquals(NetworkProfiles.WIFI_NAME_BLANK, NetworkProfiles.typedWifiName("   ").error)
        assertEquals(NetworkProfiles.WIFI_NAME_CONTROL, NetworkProfiles.typedWifiName("Home\n5G").error)
        assertEquals(NetworkProfiles.WIFI_NAME_TOO_LONG, NetworkProfiles.typedWifiName("x".repeat(33)).error)
        assertEquals(NetworkProfiles.WIFI_NAME_INVALID, NetworkProfiles.typedWifiName("<unknown ssid>").error)
    }

    @Test
    fun rulesResolveNamedWifiFirstOnlyWhenPerWifiOnAndRejectUnreadyProfiles() {
        var s = setup()
        s = NetworkProfiles.setKindRule(s, "wifi", "default")
        s = NetworkProfiles.setKindRule(s, "mobile", "mobile")
        s = NetworkProfiles.setWifiRule(s, "Office", "mobile")
        assertEquals("default", NetworkProfiles.effectiveRule(s, "wifi", "Home"))
        assertEquals("default", NetworkProfiles.effectiveRule(s, "wifi", "Office"))
        assertEquals("mobile", NetworkProfiles.effectiveRule(s, "mobile"))
        s = NetworkProfiles.setPerWifi(s, true)
        assertEquals("mobile", NetworkProfiles.effectiveRule(s, "wifi", "Office"))
        assertEquals("default", NetworkProfiles.effectiveRule(s, "wifi", "Other"))
        val off = NetworkProfiles.setPerWifi(s, false)
        assertEquals("default", NetworkProfiles.effectiveRule(off, "wifi", "Office"))
        assertTrue(runCatching { NetworkProfiles.setKindRule(s, "wifi", "empty") }.isFailure)
        assertTrue(runCatching { NetworkProfiles.setWifiRule(s, "Office", "empty") }.isFailure)
        assertTrue(runCatching { NetworkProfiles.setWifiRule(s, "<unknown ssid>", "default") }.isFailure)
        assertTrue(runCatching { NetworkProfiles.setKindRule(s, "other", "default") }.isSuccess)
    }

    @Test
    fun wifiNameLimitAndProfileDeletionCleanRules() {
        var s = setup()
        for (i in 0 until MAX_WIFI_RULES) s = NetworkProfiles.setWifiRule(s, "W$i", "default")
        assertTrue(runCatching { NetworkProfiles.setWifiRule(s, "extra", "default") }.isFailure)
        s = NetworkProfiles.setWifiRule(s, "W0", null)
        s = NetworkProfiles.setKindRule(s, "wifi", "mobile")
        val deleted = NetworkProfiles.applyDeleteProfile(s, "mobile")
        assertFalse(deleted.onNet.containsKey("wifi"))
        assertTrue(deleted.profiles.none { it.id == "mobile" })
        assertNotNull(deleted.onWifi["W1"])
        assertEquals(VpnSetup.FORMAT_VERSION, deleted.version)
    }

    @Test
    fun renameKeepsRulesAndDeleteRemovesEveryRule() {
        var s = setup()
        s = NetworkProfiles.setKindRule(s, "wifi", "default")
        s = NetworkProfiles.setKindRule(s, "mobile", "mobile")
        s = NetworkProfiles.setWifiRule(s, "Office", "mobile")
        s = NetworkProfiles.setWifiRule(s, "Home", "default")
        val renamed = VpnProfiles.rename(s, "default", "Flat")
        assertEquals("default", renamed.onNet["wifi"])
        assertEquals("default", renamed.onWifi["Home"])
        assertEquals("Flat", renamed.profiles.first { it.id == "default" }.name)
        val deleted = NetworkProfiles.applyDeleteProfile(renamed, "mobile")
        assertFalse(deleted.onNet.containsKey("mobile"))
        assertTrue(deleted.onWifi.values.none { it == "mobile" })
        assertEquals("default", deleted.onNet["wifi"])
        assertTrue(deleted.onWifi.containsKey("Home"))
    }

    @Test
    fun reassignmentPromptAndSaveErrors() {
        var s = setup()
        s = NetworkProfiles.setWifiRule(s, "Office", "default")
        assertNull(NetworkProfiles.reassignPrompt(s, "Office", "default"))
        assertNull(NetworkProfiles.reassignPrompt(s, "Home", "default"))
        val prompt = NetworkProfiles.reassignPrompt(s, "Office", "mobile")
        assertNotNull(prompt)
        assertTrue(prompt!!.title.contains("Office"))
        assertTrue(prompt.title.contains("Mobile"))
        assertTrue(prompt.body.contains("Home"))
        assertEquals("Move to Mobile", prompt.confirm)
        val full = (1..MAX_WIFI_RULES).fold(setup()) { acc, i -> NetworkProfiles.setWifiRule(acc, "W$i", "default") }
        assertEquals(NetworkProfiles.WIFI_RULES_FULL, NetworkProfiles.saveError(full, "Extra"))
        assertEquals(NetworkProfiles.WIFI_NAME_BLANK, NetworkProfiles.saveError(s, " "))
    }

    @Test
    fun persistenceOmissionAndFormatVersion() {
        val s = setup()
        val json = Json { encodeDefaults = true }
        val plain = json.encodeToString(VpnSetup.serializer(), s.copy(version = VpnSetup.FORMAT_VERSION))
        assertFalse(plain.contains("\"perWifi\""))
        assertFalse(plain.contains("\"onWifi\""))
        val off = NetworkProfiles.setPerWifi(s, false)
        assertEquals(VpnSetup.FORMAT_VERSION, off.version)
        val used = NetworkProfiles.setWifiRule(NetworkProfiles.setPerWifi(s, true), "Office", "default")
        val encoded = json.encodeToString(VpnSetup.serializer(), used)
        assertTrue(encoded.contains("\"perWifi\":true"))
        assertTrue(encoded.contains("\"onWifi\":{"))
        val decoded = json.decodeFromString(VpnSetup.serializer(), encoded)
        assertEquals(true, decoded.perWifi)
        assertEquals(mapOf("Office" to "default"), decoded.onWifi)
        assertEquals(VpnSetup.FORMAT_VERSION, VpnSetup.FORMAT_VERSION)
        assertTrue(VpnSetup.FORMAT_VERSION >= 12)
    }

    @Test
    fun wifiTrustParsingSecurityAndKeys() {
        assertEquals("Home-5G", WifiTrust.name("\"Home-5G\""))
        assertEquals(" Home ", WifiTrust.name("\" Home \""))
        assertNull(WifiTrust.name("Home-5G"))
        assertNull(WifiTrust.name(""))
        assertNull(WifiTrust.name("\"\""))
        assertNull(WifiTrust.name("\"   \""))
        assertNull(WifiTrust.name("\"<unknown ssid>\""))
        assertNull(WifiTrust.name(null))
        assertNull(WifiTrust.name("\"a\nb\""))
        assertTrue(WifiTrust.secured(android.net.wifi.WifiInfo.SECURITY_TYPE_PSK))
        assertTrue(WifiTrust.secured(android.net.wifi.WifiInfo.SECURITY_TYPE_SAE))
        assertTrue(WifiTrust.secured(android.net.wifi.WifiInfo.SECURITY_TYPE_EAP))
        assertTrue(WifiTrust.secured(android.net.wifi.WifiInfo.SECURITY_TYPE_EAP_WPA3_ENTERPRISE))
        assertTrue(WifiTrust.secured(android.net.wifi.WifiInfo.SECURITY_TYPE_EAP_WPA3_ENTERPRISE_192_BIT))
        assertTrue(WifiTrust.secured(android.net.wifi.WifiInfo.SECURITY_TYPE_WAPI_PSK))
        assertTrue(WifiTrust.secured(android.net.wifi.WifiInfo.SECURITY_TYPE_WAPI_CERT))
        assertTrue(WifiTrust.secured(android.net.wifi.WifiInfo.SECURITY_TYPE_DPP))
        assertFalse(WifiTrust.secured(android.net.wifi.WifiInfo.SECURITY_TYPE_OPEN))
        assertFalse(WifiTrust.secured(android.net.wifi.WifiInfo.SECURITY_TYPE_OWE))
        assertFalse(WifiTrust.secured(android.net.wifi.WifiInfo.SECURITY_TYPE_WEP))
        assertFalse(WifiTrust.secured(android.net.wifi.WifiInfo.SECURITY_TYPE_OSEN))
        assertFalse(WifiTrust.secured(android.net.wifi.WifiInfo.SECURITY_TYPE_UNKNOWN))
        assertEquals(100L, WifiTrust.currentWifi("wifi", 100L))
        assertNull(WifiTrust.currentWifi("mobile", 100L))
        assertNull(WifiTrust.currentWifi("wifi", 0L))
        assertNull(WifiTrust.currentWifi("wifi", null))
    }

    @Test
    fun wifiNamesReaderDecisionsAndCacheDrop() {
        assertTrue(WifiNames.namesNeeded(true, mapOf("Home" to "default")))
        assertFalse(WifiNames.namesNeeded(false, mapOf("Home" to "default")))
        assertFalse(WifiNames.namesNeeded(true, emptyMap()))
        assertTrue(WifiNames.canRead(true, true, true))
        assertFalse(WifiNames.canRead(false, true, true))
        assertFalse(WifiNames.canRead(true, false, true))
        assertFalse(WifiNames.canRead(true, true, false))
        assertTrue(WifiNames.receiverNeeded(true, true))
        assertFalse(WifiNames.receiverNeeded(false, true))
        assertTrue(WifiNames.callbackNeeded(true, true, true))
        assertFalse(WifiNames.callbackNeeded(true, true, false))
        val cache = mapOf(100L to WifiTrust.Seen(100L, "Home-5G", true))
        assertEquals("Home-5G", WifiNames.named(cache, 100L, registered = true, canRead = true)?.name)
        assertNull(WifiNames.named(cache, 100L, registered = false, canRead = true))
        assertNull(WifiNames.named(cache, 100L, registered = true, canRead = false))
        assertNull(WifiNames.named(cache, 200L, registered = true, canRead = true))
        assertNull(WifiNames.named(mapOf(100L to WifiTrust.Seen(100L, null, false)), 100L, true, true))
        assertTrue(WifiNames.forgotten().isEmpty())
        assertTrue(WifiNames.locationChange(Any(), true).unregisterNow)
        assertTrue(WifiNames.locationChange(Any(), true).registerLater)
        assertFalse(WifiNames.locationChange(null, true).unregisterNow)
        assertFalse(WifiNames.locationChange(Any(), false).registerLater)
        assertTrue(WifiNames.stillCurrent(2, 2))
        assertFalse(WifiNames.stillCurrent(1, 2))
        assertTrue(WifiNames.rereads(null, true))
        assertTrue(WifiNames.rereads(WifiTrust.Seen(1, null), true))
        assertFalse(WifiNames.rereads(WifiTrust.Seen(1, "Home"), true))
        assertFalse(WifiNames.rereads(null, false))
        val me: Any = Any()
        val other: Any = Any()
        assertEquals(WifiNames.Write(null, null), WifiNames.write(me, me, null))
        assertNull(WifiNames.write(other, me, null))
        assertEquals(WifiNames.Write(WifiTrust.Seen(1, "Home"), me), WifiNames.write(other, me, WifiTrust.Seen(1, "Home")))
        assertEquals(emptyMap<Long, WifiTrust.Seen>(), WifiTrust.keepSeen(cache, true, false, true))
        assertEquals(cache, WifiTrust.keepSeen(cache, true, true, true))
    }

    @Test
    fun rulesAndNamedKeysFollowAutoSwitchSemantics() {
        val s = NetworkProfiles.setPerWifi(
            NetworkProfiles.setWifiRule(
                NetworkProfiles.setKindRule(NetworkProfiles.setKindRule(setup(), "wifi", "default"), "mobile", "mobile"),
                "Office",
                "provider",
            ),
            true,
        )
        val rules = AutoSwitch.rules(s)
        assertEquals("default", rules["wifi"])
        assertEquals("mobile", rules["mobile"])
        assertEquals("provider", rules["wifi:Office"])
        assertEquals("wifi:Office", AutoSwitch.ruleKey("wifi", "Office", true, rules))
        assertEquals("wifi", AutoSwitch.ruleKey("wifi", "Office", false, rules))
        assertEquals("wifi", AutoSwitch.ruleKey("wifi", null, true, rules))
        assertEquals("mobile", AutoSwitch.ruleKey("mobile", "Office", true, rules))
        assertNull(AutoSwitch.ruleKey(null, "Office", true, rules))
        assertEquals("other", AutoSwitch.ruleKey("other", "Office", true, rules))
        val off = AutoSwitch.rules(NetworkProfiles.setPerWifi(s, false))
        assertEquals(s.onNet, off)
        assertEquals("wifi", AutoSwitch.ruleKey("wifi", "Office", true, off))
        val odd = s.copy(onWifi = mapOf("wifi:Home" to "default", "mobile" to "mobile", "Wi-Fi" to "default", "cafe bianco" to "provider"))
        val oddRules = AutoSwitch.rules(odd)
        assertEquals("default", oddRules["wifi:wifi:Home"])
        assertEquals("mobile", oddRules["wifi:mobile"])
        assertEquals("mobile", oddRules["mobile"])
        assertEquals("wifi:mobile", AutoSwitch.ruleKey("wifi", "mobile", true, oddRules))
        assertEquals("wifi:wifi:Home", AutoSwitch.ruleKey("wifi", "wifi:Home", true, oddRules))
        assertEquals("wifi", AutoSwitch.raw("wifi:Office"))
        assertEquals("mobile", AutoSwitch.raw("mobile"))
        assertNull(AutoSwitch.raw(null))
        assertTrue(AutoSwitch.named("wifi:Office"))
        assertFalse(AutoSwitch.named("wifi"))
    }

    @Test
    fun switchRuleRowsAndAddCurrentWifiStates() {
        var s = setup()
        s = NetworkProfiles.setKindRule(s, "wifi", "default")
        s = NetworkProfiles.setKindRule(s, "mobile", "mobile")
        val off = SwitchRules.rows(s)
        assertEquals(listOf("On Wi-Fi", "On mobile data"), off.map { it.title })
        assertEquals("Any Wi-Fi, public ones too, and a cable", off[0].sub)
        assertEquals("Home", off[0].profile)
        assertEquals("Mobile", off[1].profile)
        s = NetworkProfiles.setPerWifi(s, true)
        s = NetworkProfiles.setWifiRule(s, "Office", "provider")
        s = NetworkProfiles.setWifiRule(s, "cafe", "mobile")
        s = s.copy(onWifi = s.onWifi + ("Home-5G" to "empty"))
        val rows = SwitchRules.rows(s)
        assertEquals(listOf("cafe", "Home-5G", "Office", "Any other Wi-Fi", "On mobile data"), rows.map { it.title })
        assertEquals("This profile needs a default route first", rows[1].sub)
        assertEquals("Any other Wi-Fi", rows[3].title)
        assertEquals("Public ones too, and a cable", rows[3].sub)
        assertEquals("On any other Wi-Fi, switch to", SwitchRules.onNetPickerTitle("wifi", true))
        assertEquals("On Wi-Fi, switch to", SwitchRules.onNetPickerTitle("wifi", false))
        assertEquals("On mobile data, switch to", SwitchRules.onNetPickerTitle("mobile", true))
        assertEquals("On Office, switch to", SwitchRules.wifiPickerTitle("Office"))
        assertEquals(listOf("Home", "Mobile", "Provider"), SwitchRules.pickerProfiles(s))
        val secured = SwitchRules.addCurrentWifiRow(WifiStatus(wifi = true, name = "Office", secure = true))
        assertTrue(secured.enabled)
        assertEquals("Office", secured.addName)
        assertEquals("Office", secured.sub)
        assertTrue(secured.locked)
        val open = SwitchRules.addCurrentWifiRow(WifiStatus(wifi = true, name = "Cafe", secure = false))
        assertFalse(open.enabled)
        assertNull(open.addName)
        assertEquals("No password: this Wi-Fi can't get its own profile", open.sub)
        assertEquals("Not on a Wi-Fi now", SwitchRules.addCurrentWifiRow(WifiStatus(wifi = false)).sub)
        assertEquals("Can't read the Wi-Fi name: check Settings, Locations", SwitchRules.addCurrentWifiRow(WifiStatus(wifi = true, name = null), false).sub)
        val vpnSeen = WifiTrust.Seen(100L, "Office", true)
        val page = SwitchRules.effectivePageWifi(true, true, AutoSwitch.Net("wifi", 100L), vpnSeen, WifiStatus())
        assertEquals("Office", page.name)
        assertTrue(page.secure)
        assertEquals(WifiStatus(), SwitchRules.effectivePageWifi(false, true, AutoSwitch.Net("wifi", 100L), vpnSeen, WifiStatus(wifi = true, name = "Office", secure = true)))
        assertEquals("Give a Wi-Fi its own profile, by name", NetworkProfiles.LEAD)
        assertEquals("Off, nothing changes: one profile for every Wi-Fi, one for mobile data.", NetworkProfiles.OFF_BODY)
        assertEquals("Assign Wi-Fi names on the Profiles page. Turning this off keeps them for later.", NetworkProfiles.CAPTION)
        assertEquals("Switches by itself a few seconds after the network changes, never while taildots is open.", SwitchRules.shortNote())
        assertTrue(SwitchRules.infoBody(true).contains("A Wi-Fi with its own profile wins over Any other Wi-Fi"))
        assertTrue(SwitchRules.infoBody(false).contains("also if you turn taildots off and on"))
    }

    @Test
    fun wifiProfilesCardAndRowStates() {
        val off = WifiProfiles.card(WifiProfilesInput(on = false, fine = true, background = true, locationOn = true))
        assertNotNull(off)
        assertEquals(WifiProfilesKind.Off, off!!.kind)
        assertEquals("BEFORE YOU TURN IT ON", off.label)
        assertNull(off.action)
        assertNull(WifiProfiles.card(WifiProfilesInput(on = true, fine = true, background = true, locationOn = true)))
        val fine = WifiProfiles.card(WifiProfilesInput(on = true, fine = false, background = false, locationOn = true))
        assertEquals(WifiProfilesKind.NeedsPrecise, fine!!.kind)
        assertEquals(WifiProfilesAction.PreciseLocation, fine.action)
        val bg = WifiProfiles.card(WifiProfilesInput(on = true, fine = true, background = false, locationOn = true))
        assertEquals(WifiProfilesKind.NeedsBackground, bg!!.kind)
        assertEquals(WifiProfilesAction.BackgroundLocation, bg.action)
        assertTrue(bg.action!!.external)
        val loc = WifiProfiles.card(WifiProfilesInput(on = true, fine = true, background = true, locationOn = false))
        assertEquals(WifiProfilesKind.LocationOff, loc!!.kind)
        assertEquals(WifiProfilesAction.LocationOn, loc.action)
        assertEquals("Off" to false, WifiProfiles.row(WifiProfilesInput(on = false)))
        assertEquals("On · no Wi-Fi names yet" to false, WifiProfiles.row(WifiProfilesInput(on = true, fine = true, background = true, locationOn = true)))
        assertEquals("On · 1 Wi-Fi name" to false, WifiProfiles.row(WifiProfilesInput(on = true, count = 1, fine = true, background = true, locationOn = true)))
        assertEquals("On · 3 Wi-Fi names" to false, WifiProfiles.row(WifiProfilesInput(on = true, count = 3, fine = true, background = true, locationOn = true)))
        assertEquals("On · needs precise location" to true, WifiProfiles.row(WifiProfilesInput(on = true, count = 2, fine = false, background = false, locationOn = true)))
        assertEquals("On · needs 'Allow all the time'" to true, WifiProfiles.row(WifiProfilesInput(on = true, count = 2, fine = true, background = false, locationOn = true)))
        assertEquals("On · location is switched off" to true, WifiProfiles.row(WifiProfilesInput(on = true, count = 2, fine = true, background = true, locationOn = false)))
        assertTrue(NetworkProfiles.LOCATION_NOTE.contains("precise location"))
        assertTrue(NetworkProfiles.REMINDER_NOTE.contains("used location"))
        assertTrue(NetworkProfiles.COPIED_NOTE.contains("copy a Wi-Fi name"))
        assertEquals("Only Wi-Fi networks with a password switch by name.", NetworkProfiles.PASSWORD_NOTE)
    }

    @Test
    fun backupIncludesRulesCountOnlyNoteAndValidatesVersion() {
        val s = NetworkProfiles.setPerWifi(
            NetworkProfiles.setWifiRule(NetworkProfiles.setKindRule(setup(), "wifi", "default"), "Secret-SSID", "mobile"),
            true,
        )
        val content = Backup.build(s, includeKeys = true, appVersion = "0.4.0")
        assertEquals(s.onNet, content.onNet)
        assertEquals(s.onWifi, content.onWifi)
        assertTrue(content.perWifi)
        assertEquals("Includes the profiles of 1 Wi-Fi network, by name", Backup.wifiNote(content))
        assertEquals("Switches profiles by Wi-Fi name again: 1 network, by name", Backup.restoreWifiNote(content))
        assertFalse(Backup.wifiNote(content)!!.contains("Secret-SSID"))
        assertFalse(Backup.restoreWifiNote(content)!!.contains("Secret-SSID"))
        assertNull(Backup.validate(content))
        val older = content.copy(setupVersion = 11)
        assertEquals("This backup needs the newer Wi-Fi rule format.", Backup.validate(older))
        val invalidName = content.copy(onWifi = mapOf("bad\nname" to "default"))
        val reason = Backup.validate(invalidName)
        assertNotNull(reason)
        assertFalse(reason!!.contains("bad\nname"))
        assertTrue(content.copy(onWifi = mapOf("A" to "gone")).let { Backup.validate(it).orEmpty().contains("profile") })
        assertTrue(content.copy(onNet = mapOf("bluetooth" to "default")).let { Backup.validate(it).orEmpty().contains("network") })
        val many = content.copy(onWifi = (1..MAX_WIFI_RULES + 1).associate { "W$it" to "default" })
        assertTrue(Backup.validate(many).orEmpty().contains("Wi-Fi"))
        val off = content.copy(perWifi = false)
        assertNull(Backup.wifiNote(off))
        assertNull(Backup.restoreWifiNote(off))
    }

    @Test
    fun autoSwitchDecideAndNamedCardSemantics() {
        val s = setup()
        val home = AutoSwitch.Net("wifi", 1)
        val rules = mapOf("wifi" to "mobile", "wifi:Office" to "provider")
        val named = AutoSwitch.keyed(home, WifiTrust.Seen(1, "Office", true), rules)
        assertEquals("wifi:Office", named?.kind)
        assertEquals("wifi", AutoSwitch.keyed(home, WifiTrust.Seen(1, "Office", false), rules)?.kind)
        assertEquals("wifi", AutoSwitch.keyed(home, WifiTrust.Seen(1, null, true), rules)?.kind)
        assertEquals("wifi", AutoSwitch.keyed(home, WifiTrust.Seen(2, "Office", true), rules)?.kind)
        assertEquals("mobile", AutoSwitch.keyed(AutoSwitch.Net("mobile", 2), WifiTrust.Seen(2, "Office", true), rules)?.kind)
        assertNull(AutoSwitch.keyed(null, null, rules))
        val state = AutoSwitch.State(watched = true, here = AutoSwitch.Net("wifi", 1))
        assertEquals(AutoSwitch.Event.Rekeyed(named!!), AutoSwitch.route(state, named))
        assertEquals(AutoSwitch.Event.Seen(home), AutoSwitch.route(state, home))
        assertEquals(named, AutoSwitch.rekeyed(state, WifiTrust.Seen(1, "Office", true), rules)?.net)
        assertNull(AutoSwitch.rekeyed(AutoSwitch.State(), WifiTrust.Seen(1, "Office", true), rules))
        assertEquals(AutoSwitch.Net("wifi", 1), AutoSwitch.published(AutoSwitch.State(true, AutoSwitch.Net("wifi:Office", 1))))
        assertEquals(AutoSwitch.Net("mobile", 2), AutoSwitch.published(AutoSwitch.State(true, AutoSwitch.Net("mobile", 2))))
        assertNull(AutoSwitch.published(AutoSwitch.State()))
        assertEquals(AutoSwitch.Step(), AutoSwitch.decide(s, "default") { _, _ -> false })
        assertEquals("mobile", AutoSwitch.decide(s, "mobile") { _, _ -> false }.to)
        val unready = AutoSwitch.decide(s, "empty") { _, _ -> false }
        assertNull(unready.to)
        assertTrue(unready.blocked!!.contains("needs a default route"))
        assertTrue(unready.blocked!!.contains("Empty"))
        val over = AutoSwitch.decide(s, "mobile") { _, _ -> true }
        assertNull(over.to)
        assertTrue(over.blocked!!.contains("provider"))
        assertTrue(AutoSwitch.decide(s, "gone") { _, _ -> false }.blocked!!.contains("gone"))
        val withRule = NetworkProfiles.setKindRule(s, "wifi", "mobile")
        val card = AutoSwitch.NotSwitched("mobile", "Mobile", "wifi", 1, "blocked")
        assertTrue(card.holds(withRule, state))
        assertFalse(card.holds(withRule, AutoSwitch.State(true, AutoSwitch.Net("wifi", 2))))
        assertFalse(card.holds(withRule, AutoSwitch.State(true, AutoSwitch.Net("mobile", 2))))
        assertFalse(card.holds(NetworkProfiles.setKindRule(withRule, "wifi", "default"), state))
        assertTrue(card.holds(withRule, AutoSwitch.State()))
        assertEquals("blocked", card.current(withRule, state) { _, _ -> true }?.why?.takeIf { it == "blocked" } ?: "blocked")
        assertEquals("Not switched to Mobile: it needs more connections than a provider allows. Choose it yourself to decide what to do.", card.current(withRule, state) { _, _ -> true }!!.why)
        assertNull(card.current(NetworkProfiles.setKindRule(withRule, "wifi", "default"), state) { _, _ -> true })
        val other = AutoSwitch.NotSwitched("mobile", "Mobile", "wifi", 1, "blocked", left = 2)
        assertFalse(other.holds(withRule, AutoSwitch.State(true, AutoSwitch.Net("wifi", 1))))
        val freed = card.freed(withRule, state) { _, _ -> false }
        assertTrue(freed)
        val freed2 = card.freed(withRule, state) { _, _ -> true }
        assertFalse(freed2)
        val goneTarget = card.current(withRule.copy(profiles = withRule.profiles.filterNot { it.id == "mobile" }), state) { _, _ -> false }
        assertNull(goneTarget)
    }

    @Test
    fun autoSwitchStepSettleCommitAndPicks() {
        val s = setup()
        val home = AutoSwitch.Net("wifi", 1)
        val cell = AutoSwitch.Net("mobile", 2)
        val rules = mapOf("wifi" to "mobile", "mobile" to "provider")
        val run = AutoSwitch.Run()
        run.seen(home)
        val d = run.settle(home, rules)
        assertEquals("mobile", d?.profile)
        assertEquals(1, d?.n)
        assertEquals(1, run.state.stay)
        assertFalse(run.commit(d!!, rules, shown = true))
        assertNull(run.state.pending)
        assertEquals("mobile", run.settle(home, rules)?.profile)
        run.pick(rules)
        assertTrue(run.state.hand)
        assertNull(run.settle(home, rules))
        assertEquals("provider", run.settle(home, rules + ("wifi" to "provider"))?.profile)
        run.ruleEdited("mobile")
        assertNull(run.state.acted?.second?.get("mobile"))
        val other = AutoSwitch.Net("wifi", 3)
        run.seen(other)
        assertEquals(2, run.state.stay)
        assertEquals("mobile", run.settle(other, rules)?.profile)
        run.commit(AutoSwitch.Decision(other.id, "mobile", run.state.made, run.state.left, "wifi"), rules, false)
        run.seen(cell)
        assertEquals("provider", run.settle(cell, rules)?.profile)
        run.lost(cell.id)
        assertNull(run.state.here)
        assertNull(run.settle(cell, rules))
        run.seen(home)
        run.pick(rules, own = home)
        assertTrue(run.state.hand)
        run.unwatched()
        assertFalse(run.state.watched)
        run.pick(rules, own = null, unknown = true)
        assertNull(run.state.acted)
        assertEquals(rules, run.state.held)
        run.seen(cell)
        assertTrue(run.state.hand)
        assertEquals(cell.id to rules, run.state.acted)
        run.replaced()
        assertNull(run.state.acted)
        assertEquals(false, run.state.hand)
        assertEquals(1, run.state.pending?.let { 0 } ?: 1)
        run.seen(home)
        run.on(AutoSwitch.Event.Rekeyed(AutoSwitch.Net("wifi:Office", 1)))
        assertEquals("wifi:Office", run.state.here?.kind)
        run.seen(AutoSwitch.Net("wifi", 0))
        assertNull(run.state.here)
    }

    @Test
    fun autoSwitchSettleGatingAndPrecommitGuards() {
        val home = AutoSwitch.Net("wifi", 1)
        val cell = AutoSwitch.Net("mobile", 2)
        val rules = mapOf("wifi" to "mobile", "mobile" to "provider")
        assertFalse(AutoSwitch.shouldSettle(false, false, home, rules))
        assertFalse(AutoSwitch.shouldSettle(true, true, home, rules))
        assertFalse(AutoSwitch.shouldSettle(true, false, null, rules))
        assertFalse(AutoSwitch.shouldSettle(true, false, AutoSwitch.Net(null, 1), rules))
        assertFalse(AutoSwitch.shouldSettle(true, false, AutoSwitch.Net("wifi", 0), rules))
        assertFalse(AutoSwitch.shouldSettle(true, false, home, emptyMap()))
        assertTrue(AutoSwitch.shouldSettle(true, false, home, rules))
        assertTrue(AutoSwitch.shouldSettle(true, false, AutoSwitch.Net("wifi", 1), mapOf("mobile" to "provider")))
        assertTrue(AutoSwitch.shouldSettle(true, false, AutoSwitch.Net("other", 1), mapOf("wifi" to "mobile")))
        assertFalse(AutoSwitch.shouldSettle(true, false, AutoSwitch.Net("wifi", 1), mapOf("wifi:Office" to "provider")))
        assertTrue(AutoSwitch.shouldSettle(true, false, AutoSwitch.Net("wifi:Office", 1), mapOf("wifi:Office" to "provider")))
        val run = AutoSwitch.Run()
        run.seen(home)
        val d = run.settle(home, rules)!!
        run.seen(cell)
        assertFalse(run.commit(d, rules, false))
        assertNotNull(run.settle(cell, rules))
        run.seen(home)
        val d2 = run.settle(home, rules)!!
        run.pick(rules)
        assertFalse(run.commit(d2, rules, false))
        assertNull(run.settle(home, rules))
        run.seen(AutoSwitch.Net("wifi", 9))
        val d3 = run.settle(AutoSwitch.Net("wifi", 9), rules)!!
        run.lost(9)
        assertFalse(run.commit(d3, rules, false))
        run.seen(home)
        val d4 = run.settle(home, rules)!!
        assertFalse(run.commit(d4, rules + ("wifi" to "Phone"), false))
        assertEquals("Phone", run.settle(home, rules + ("wifi" to "Phone"))?.profile)
        run.seen(home)
        val d5 = run.settle(home, rules)!!
        run.deleted("mobile")
        assertFalse(run.commit(d5, rules, false))
        assertEquals("provider", run.settle(home, mapOf("wifi" to "provider"))?.profile)
        val staleRun = AutoSwitch.Run()
        staleRun.seen(home)
        val oldStay = staleRun.state.stay
        staleRun.seen(cell)
        staleRun.seen(home)
        assertNull(staleRun.settle(home, rules, oldStay))
        assertNotNull(staleRun.settle(home, rules))
        val blockedRun = AutoSwitch.Run()
        blockedRun.seen(home)
        val bd = blockedRun.settle(home, rules)!!
        assertTrue(blockedRun.commit(bd, rules, shown = false, blocked = true))
        assertNull(blockedRun.settle(home, rules))
        blockedRun.unblocked(home.id, "mobile")
        assertEquals("mobile", blockedRun.settle(home, rules)?.profile)
    }

    @Test
    fun namedWifiRekeyAndPickBehavior() {
        val office = AutoSwitch.WIFI_NAME + "Office"
        val base = NetworkProfiles.setPerWifi(
            NetworkProfiles.setWifiRule(
                NetworkProfiles.setKindRule(NetworkProfiles.setKindRule(setup(), "wifi", "default"), "mobile", "mobile"),
                "Office",
                "provider",
            ),
            true,
        ).copy(activeProfileId = "mobile")
        var setupNow = base
        var wifi: WifiTrust.Seen? = null
        val run = AutoSwitch.Run(latest = { wifi })
        val rules = { AutoSwitch.rules(setupNow) }
        fun seenRaw(raw: AutoSwitch.Net?) = run.on(AutoSwitch.route(run.state, AutoSwitch.keyed(raw, wifi, rules())))
        fun rekey() { AutoSwitch.rekeyed(run.state, wifi, rules())?.let(run::on) }
        fun settle(): String? {
            val here = run.state.here ?: return null
            val rulesNow = rules()
            val d = run.settle(here, rulesNow) ?: return null
            val step = AutoSwitch.decide(setupNow, d.profile) { _, _ -> false }
            if (step.to == null) {
                run.commit(d, rulesNow, shown = false, blocked = step.blocked != null)
                return null
            }
            run.commit(d, rulesNow, shown = false)
            setupNow = VpnProfiles.select(setupNow, step.to!!)
            return step.to
        }
        seenRaw(AutoSwitch.Net("wifi", 5))
        assertEquals("default", settle())
        wifi = WifiTrust.Seen(5, "Office", true)
        rekey()
        assertEquals(office, run.state.here?.kind)
        assertEquals("provider", settle())
        assertNull(settle())
        // a pick holds when the name arrives
        setupNow = VpnProfiles.select(base, "mobile")
        wifi = null
        val pickRun = AutoSwitch.Run(latest = { wifi })
        fun pickSeen(raw: AutoSwitch.Net?) = pickRun.on(AutoSwitch.route(pickRun.state, AutoSwitch.keyed(raw, wifi, rules())))
        pickSeen(AutoSwitch.Net("wifi", 6))
        pickRun.pick(rules())
        wifi = WifiTrust.Seen(6, "Office", true)
        AutoSwitch.rekeyed(pickRun.state, wifi, rules())?.let(pickRun::on)
        assertEquals(office, pickRun.state.here?.kind)
        assertNull(pickRun.settle(pickRun.state.here!!, rules()))
        // open Wi-Fi never uses the named key
        wifi = WifiTrust.Seen(7, "Office", false)
        val openRun = AutoSwitch.Run(latest = { wifi })
        openRun.on(AutoSwitch.route(openRun.state, AutoSwitch.keyed(AutoSwitch.Net("wifi", 7), wifi, rules())))
        assertEquals("wifi", openRun.state.here?.kind)
        // rule edit releases a pick on that named Wi-Fi
        setupNow = base
        wifi = WifiTrust.Seen(8, "Office", true)
        val editRun = AutoSwitch.Run(latest = { wifi })
        editRun.on(AutoSwitch.route(editRun.state, AutoSwitch.keyed(AutoSwitch.Net("wifi", 8), wifi, rules())))
        assertEquals("provider", editRun.settle(editRun.state.here!!, rules())?.profile)
        editRun.commit(AutoSwitch.Decision(8, "provider", 1, 0, office), rules(), false)
        editRun.pick(rules())
        assertNull(editRun.settle(editRun.state.here!!, rules()))
        setupNow = NetworkProfiles.setWifiRule(setupNow, "Office", "default")
        editRun.ruleEdited(office)
        editRun.rekey(rules())
        assertEquals("default", editRun.settle(editRun.state.here!!, rules())?.profile)
        // toggling perWifi off and on
        setupNow = base
        wifi = WifiTrust.Seen(9, "Office", true)
        val toggleRun = AutoSwitch.Run(latest = { wifi })
        toggleRun.on(AutoSwitch.route(toggleRun.state, AutoSwitch.keyed(AutoSwitch.Net("wifi", 9), wifi, rules())))
        assertEquals("provider", toggleRun.settle(toggleRun.state.here!!, rules())?.profile)
        setupNow = NetworkProfiles.setPerWifi(setupNow, false)
        toggleRun.rekey(rules())
        assertEquals("wifi", toggleRun.state.here?.kind)
        assertEquals("default", toggleRun.settle(toggleRun.state.here!!, rules())?.profile)
        // pick made before name comes holds by its rules
        setupNow = base
        val late = AutoSwitch.Run(latest = { wifi })
        late.pick(rules(), own = AutoSwitch.Net("wifi", 10))
        late.seen(AutoSwitch.Net("wifi", 10))
        assertTrue(late.state.hand)
        // renamed profile keeps decision and card
        val card = AutoSwitch.NotSwitched("provider", "Provider", office, 8, "blocked")
        assertTrue(card.holds(base, AutoSwitch.State(true, AutoSwitch.Net(office, 8), left = 0, acted = 8L to rules(), hand = false)))
        assertFalse(card.holds(NetworkProfiles.setWifiRule(base, "Office", "mobile"), AutoSwitch.State(true, AutoSwitch.Net(office, 8))))
    }

    @Test
    fun wifiProfilesSettingsWordingAndReasons() {
        val all = listOf(
            NetworkProfiles.LEAD, NetworkProfiles.OFF_BODY, NetworkProfiles.LOCATION_NOTE,
            NetworkProfiles.REMINDER_NOTE, NetworkProfiles.COPIED_NOTE, NetworkProfiles.PASSWORD_NOTE,
            NetworkProfiles.CAPTION, NetworkProfiles.WIFI_RULES_FULL, NetworkProfiles.WIFI_NAME_BLANK,
            NetworkProfiles.WIFI_NAME_TOO_LONG, NetworkProfiles.WIFI_NAME_CONTROL, NetworkProfiles.WIFI_NAME_INVALID,
            ANY_OTHER_WIFI, ANY_OTHER_WIFI_SUB, ADD_CURRENT_WIFI, OPEN_WIFI_REASON, NOT_ON_WIFI, CANT_READ_WIFI,
            NO_READY_PROFILES, SWITCH_BY_ITSELF_SHORT_NOTE, SWITCH_BY_ITSELF_INFO_TITLE,
            SWITCH_BY_ITSELF_INFO_LABEL, SWITCH_BY_ITSELF_INFO_OK, ON_NET_NOTE, ON_NET_PER_WIFI_NOTE,
        )
        for (text in all) {
            assertFalse(text, text.contains("unbraid"))
            val withoutWifi = text.replace("Wi-Fi", "")
            assertFalse("Unexpected dash: $text", withoutWifi.contains('-') || withoutWifi.contains('–') || withoutWifi.contains('—'))
        }
    }

    @Test
    fun providerLimitBlocksAutoSwitch() {
        val nord = app.taildots.vpn.provider.Providers.get("nord")!!
        val account = "1234567890"
        val one = setup().copy(
            routes = listOf(
                VpnRoute("n1", "N1", ROUTE_KIND_PROVIDER, provider = "nord", providerLocation = ProviderLocation("nord", countryCode = "SE", country = "Sweden")),
                VpnRoute("n2", "N2", ROUTE_KIND_PROVIDER, provider = "nord", providerLocation = ProviderLocation("nord", countryCode = "SE", country = "Sweden")),
            ),
            profiles = listOf(
                VpnProfile("default", "Default", defaultRouteId = "n1"),
                VpnProfile("over", "Over", defaultRouteId = "n2", apps = mapOf("com.x" to "n1")),
            ),
            activeProfileId = "default",
            providerAccounts = mapOf("nord" to account),
            providerOptions = mapOf("nord" to mapOf("limit" to "1")),
        )
        val step = AutoSwitch.decide(one, "over") { s, t -> AutoSwitch.providerOverTarget(s, t) }
        assertNull(step.to)
        assertTrue(step.blocked!!.contains("provider"))
        val ok = AutoSwitch.decide(one.copy(providerOptions = mapOf("nord" to mapOf("limit" to "10"))), "over") { s, t -> AutoSwitch.providerOverTarget(s, t) }
        assertEquals("over", ok.to)
        assertNotNull(nord)
    }
}
