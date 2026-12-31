package app.taildots.vpn

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

// Derived from Unbraid WifiTrust, WifiNames and WifiProfiles, GPL-3.0-or-later.

data class WifiStatus(
    val paused: Boolean = false,
    val wifi: Boolean = false,
    val name: String? = null,
    val secure: Boolean = false,
)

object WifiTrust {
    private const val UNKNOWN = "<unknown ssid>"

    data class Seen(val network: Long, val name: String?, val secure: Boolean = false)

    fun name(raw: String?): String? {
        if (raw == null || raw.length < 2 || raw.first() != '"' || raw.last() != '"') return null
        val value = raw.substring(1, raw.length - 1)
        if (value.isBlank() || value == UNKNOWN || !NetworkProfiles.validWifiName(value)) return null
        return value
    }

    fun secured(type: Int): Boolean = when (type) {
        WifiInfo.SECURITY_TYPE_PSK,
        WifiInfo.SECURITY_TYPE_SAE,
        WifiInfo.SECURITY_TYPE_EAP,
        WifiInfo.SECURITY_TYPE_EAP_WPA3_ENTERPRISE,
        WifiInfo.SECURITY_TYPE_EAP_WPA3_ENTERPRISE_192_BIT,
        WifiInfo.SECURITY_TYPE_WAPI_PSK,
        WifiInfo.SECURITY_TYPE_WAPI_CERT,
        WifiInfo.SECURITY_TYPE_DPP,
        -> true
        else -> false
    }

    fun currentWifi(kind: String?, id: Long?): Long? =
        if (kind == WIFI && id != null && id != 0L) id else null

    fun seenFor(byNetwork: Map<Long, Seen>, current: Long?): Seen? = current?.let { byNetwork[it] }

    fun keepSeen(byNetwork: Map<Long, Seen>, fine: Boolean, background: Boolean, locationOn: Boolean): Map<Long, Seen> =
        if (fine && background && locationOn) byNetwork else emptyMap()
}

object WifiNames {
        fun namesNeeded(perWifi: Boolean, rules: Map<String, String>): Boolean = perWifi && rules.isNotEmpty()

        fun canRead(fine: Boolean, background: Boolean, locationOn: Boolean): Boolean = fine && background && locationOn

        fun receiverNeeded(watching: Boolean, needed: Boolean): Boolean = watching && needed

        fun callbackNeeded(watching: Boolean, needed: Boolean, canRead: Boolean): Boolean = receiverNeeded(watching, needed) && canRead

        fun named(
            cache: Map<Long, WifiTrust.Seen>,
            current: Long?,
            registered: Boolean,
            canRead: Boolean,
        ): WifiTrust.Seen? =
            if (!registered || !canRead) null else WifiTrust.seenFor(cache, current)?.takeIf { it.name != null }

        fun forgotten(): Map<Long, WifiTrust.Seen> = emptyMap()

        fun locationChange(old: Any?, canRead: Boolean): LocationChange = LocationChange(unregisterNow = old != null, registerLater = canRead)

        fun stillCurrent(session: Int, current: Int): Boolean = session == current

        fun rereads(held: WifiTrust.Seen?, canRead: Boolean): Boolean = canRead && held?.name == null

        fun write(slot: Any?, mine: Any, seen: WifiTrust.Seen?): Write? = when {
            seen != null -> Write(seen, mine)
            slot === mine -> Write(null, null)
            else -> null
        }

        fun readChecks(context: Context, on: Boolean): Triple<Boolean, Boolean, Boolean> {
            if (!on) return Triple(false, false, false)
            val fine = context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
            val background = context.checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED
            val locationOn = runCatching {
                context.getSystemService(LocationManager::class.java)?.isLocationEnabled == true
            }.getOrDefault(false)
            return Triple(fine, background, locationOn)
        }

    data class Write(val name: WifiTrust.Seen?, val owner: Any?)
    data class LocationChange(val unregisterNow: Boolean, val registerLater: Boolean)
}

class WifiNamesReader(
    context: Context,
    private val cm: ConnectivityManager?,
    private val scope: CoroutineScope,
    private val checks: () -> Triple<Boolean, Boolean, Boolean> = { WifiNames.readChecks(context, true) },
    private val currentWifi: () -> Long? = { AutoSwitch.net.value?.let { WifiTrust.currentWifi(it.kind, it.id) } },
) {
    private val appContext = context.applicationContext
    private val lock = Any()
    private val token = Any()
    private var watching = false
    private var needed = false
    private var session = 0
    private var callback: ConnectivityManager.NetworkCallback? = null
    private var locationRegistered = false
    private var cache: Map<Long, WifiTrust.Seen> = emptyMap()
    private var watch: Job? = null

    private val _now = MutableStateFlow<WifiTrust.Seen?>(null)
    val now: StateFlow<WifiTrust.Seen?> = _now.asStateFlow()

    private val locationReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            val (change, at) = synchronized(lock) {
                if (!watching) return
                val old = callback
                val change = WifiNames.locationChange(old, WifiNames.callbackNeeded(watching, needed, canRead()))
                if (old != null) {
                    callback = null
                    cache = WifiNames.forgotten()
                    publish(null)
                }
                if (change.unregisterNow && old != null) runCatching { cm?.unregisterNetworkCallback(old) }
                change to session
            }
            if (change.registerLater) scope.launch { afterLocationChange(at) }
        }
    }

    fun start(setupFlow: Flow<VpnSetup>) {
        stop()
        val at = synchronized(lock) {
            watching = true
            ++session
        }
        watch = setupFlow
            .map { WifiNames.namesNeeded(it.perWifi, it.onWifi) }
            .distinctUntilChanged()
            .let { flow -> scope.launch { flow.collect { sync(it, at) } } }
    }

    fun clearCache() {
        synchronized(lock) {
            cache = WifiNames.forgotten()
            publish(null)
        }
        refresh()
    }

    fun stop() {
        watch?.cancel()
        watch = null
        synchronized(lock) {
            watching = false
            needed = false
            session++
            unregister()
            publish(null)
        }
    }

    fun testDeliver(name: String?, secure: Boolean) {
        synchronized(lock) {
            val cb = callback ?: return
            val network = java.lang.reflect.Proxy.newProxyInstance(
                Network::class.java.classLoader,
                arrayOf(Network::class.java),
            ) { _, method, _ ->
                when (method.name) {
                    "getNetworkHandle" -> 100L
                    "hashCode" -> 1
                    "equals" -> false
                    "toString" -> "Network(100)"
                    else -> null
                }
            } as Network
            val info = java.lang.reflect.Proxy.newProxyInstance(
                WifiInfo::class.java.classLoader,
                arrayOf(WifiInfo::class.java),
            ) { _, method, _ ->
                when (method.name) {
                    "getSSID" -> name?.let { "\"$it\"" }
                    "getCurrentSecurityType" -> if (secure) WifiInfo.SECURITY_TYPE_PSK else WifiInfo.SECURITY_TYPE_OPEN
                    "toString" -> "WifiInfo"
                    else -> null
                }
            } as WifiInfo
            val caps = java.lang.reflect.Proxy.newProxyInstance(
                NetworkCapabilities::class.java.classLoader,
                arrayOf(NetworkCapabilities::class.java),
            ) { _, method, _ ->
                when (method.name) {
                    "getTransportInfo" -> info
                    "toString" -> "caps"
                    else -> null
                }
            } as NetworkCapabilities
            cb.onCapabilitiesChanged(network, caps)
        }
    }

    fun refresh() {
        synchronized(lock) {
            if (!watching || !needed) return
            keep()
            if (!canRead()) {
                unregisterCallback()
                publish(null)
                return
            }
            val held = WifiNames.named(cache, currentWifi(), callback != null, true)
            if (!WifiNames.rereads(held, true)) {
                publish(held)
                return
            }
            unregisterCallback()
            publish(null)
            registerCallback()
        }
    }

    private fun sync(needed: Boolean, at: Int) {
        synchronized(lock) {
            if (!watching || !WifiNames.stillCurrent(at, session)) return
            this.needed = needed
            keep()
            if (!WifiNames.callbackNeeded(watching, needed, canRead())) {
                unregisterCallback()
                publish(null)
                return
            }
            if (callback == null) registerCallback()
            publish(WifiNames.named(cache, currentWifi(), true, true))
        }
    }

    private fun keep() {
        if (WifiNames.receiverNeeded(watching, needed) == locationRegistered) return
        if (locationRegistered) {
            locationRegistered = false
            runCatching { appContext.unregisterReceiver(locationReceiver) }
            return
        }
        locationRegistered = runCatching {
            appContext.registerReceiver(
                locationReceiver,
                IntentFilter(LocationManager.MODE_CHANGED_ACTION),
                Context.RECEIVER_NOT_EXPORTED,
            )
        }.isSuccess
    }

    private fun registerCallback() {
        if (!locationRegistered) return
        val manager = cm ?: return
        val cb = object : ConnectivityManager.NetworkCallback(ConnectivityManager.NetworkCallback.FLAG_INCLUDE_LOCATION_INFO) {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                synchronized(lock) {
                    if (callback !== this) return
                    if (!canRead()) {
                        unregisterCallback()
                        publish(null)
                        return
                    }
                    val info = caps.transportInfo as? WifiInfo
                    val handle = network.networkHandle
                    val seen = WifiTrust.Seen(
                        handle,
                        WifiTrust.name(info?.ssid),
                        WifiTrust.secured(info?.currentSecurityType ?: WifiInfo.SECURITY_TYPE_UNKNOWN),
                    )
                    cache = cache + (handle to seen)
                    publish(WifiNames.named(cache, currentWifi(), true, true))
                }
            }

            override fun onLost(network: Network) {
                synchronized(lock) {
                    if (callback !== this) return
                    if (!canRead()) {
                        unregisterCallback()
                        publish(null)
                        return
                    }
                    cache = cache - network.networkHandle
                    publish(WifiNames.named(cache, currentWifi(), true, true))
                }
            }
        }
        callback = cb
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        if (runCatching { manager.registerNetworkCallback(request, cb) }.isFailure) callback = null
    }

    private fun unregisterCallback() {
        val cb = callback
        callback = null
        cache = WifiNames.forgotten()
        if (cb != null) runCatching { cm?.unregisterNetworkCallback(cb) }
    }

    private fun unregister() {
        unregisterCallback()
        if (locationRegistered) {
            locationRegistered = false
            runCatching { appContext.unregisterReceiver(locationReceiver) }
        }
    }

    private fun afterLocationChange(at: Int) {
        synchronized(lock) {
            if (!watching || !WifiNames.stillCurrent(at, session)) return
            keep()
            if (!WifiNames.callbackNeeded(watching, needed, canRead())) {
                unregisterCallback()
                publish(null)
                return
            }
            if (callback == null) registerCallback()
        }
    }

    private fun canRead(): Boolean = checks().let { (fine, background, locationOn) ->
        WifiNames.canRead(fine, background, locationOn)
    }

    private fun publish(seen: WifiTrust.Seen?) {
        val slot = _now.value
        val w = WifiNames.write(slot?.let { token }, token, seen) ?: return
        _now.value = w.name
    }
}

data class WifiProfilesInput(
    val on: Boolean,
    val count: Int = 0,
    val fine: Boolean = false,
    val background: Boolean = false,
    val locationOn: Boolean = false,
)

enum class WifiProfilesAction(val label: String, val external: Boolean) {
    PreciseLocation("Allow precise location", false),
    BackgroundLocation("Allow all the time", true),
    LocationOn("Turn on location", true),
}

enum class WifiProfilesKind { Off, NeedsPrecise, NeedsBackground, LocationOff }

data class WifiProfilesCard(
    val kind: WifiProfilesKind,
    val label: String,
    val headline: String,
    val body: String,
    val action: WifiProfilesAction? = null,
)

object WifiProfiles {
    fun card(input: WifiProfilesInput): WifiProfilesCard? = when {
        !input.on -> WifiProfilesCard(
            WifiProfilesKind.Off, "BEFORE YOU TURN IT ON", NetworkProfiles.LEAD, NetworkProfiles.OFF_BODY,
        )
        !input.fine -> WifiProfilesCard(
            WifiProfilesKind.NeedsPrecise, "NOT SWITCHING BY NAME YET",
            "Precise location isn't allowed yet",
            "Until then taildots can't read the Wi-Fi name, so every Wi-Fi gets the same profile, as before.",
            WifiProfilesAction.PreciseLocation,
        )
        !input.background -> WifiProfilesCard(
            WifiProfilesKind.NeedsBackground, "NOT SWITCHING BY NAME YET",
            "'Allow all the time' is still needed",
            "Until then taildots can't read the Wi-Fi name while it is closed, so every Wi-Fi gets the same profile, as before.",
            WifiProfilesAction.BackgroundLocation,
        )
        !input.locationOn -> WifiProfilesCard(
            WifiProfilesKind.LocationOff, "NOT SWITCHING BY NAME YET",
            "Location is switched off",
            "Android hides the Wi-Fi name while location is off, so every Wi-Fi gets the same profile, as before.",
            WifiProfilesAction.LocationOn,
        )
        else -> null
    }

    fun row(input: WifiProfilesInput): Pair<String, Boolean> = when (card(input)?.kind) {
        WifiProfilesKind.Off -> "Off" to false
        WifiProfilesKind.NeedsPrecise -> "On · needs precise location" to true
        WifiProfilesKind.NeedsBackground -> "On · needs 'Allow all the time'" to true
        WifiProfilesKind.LocationOff -> "On · location is switched off" to true
        null -> when {
            input.count <= 0 -> "On · no Wi-Fi names yet"
            input.count == 1 -> "On · 1 Wi-Fi name"
            else -> "On · ${input.count} Wi-Fi names"
        } to false
    }
}

data class AddCurrentWifiRow(
    val title: String,
    val sub: String,
    val addName: String? = null,
    val locked: Boolean = false,
) {
    val enabled: Boolean get() = addName != null
}

const val ANY_OTHER_WIFI = "Any other Wi-Fi"
const val ANY_OTHER_WIFI_SUB = "Public ones too, and a cable"
const val ADD_CURRENT_WIFI = "Add the Wi-Fi I'm on now"
const val OPEN_WIFI_REASON = "No password: this Wi-Fi can't get its own profile"
const val NOT_ON_WIFI = "Not on a Wi-Fi now"
const val CANT_READ_WIFI = "Can't read the Wi-Fi name: check Settings, Locations"
const val NO_READY_PROFILES = "No profile is ready to switch to yet."
const val SWITCH_BY_ITSELF_SHORT_NOTE = "Switches by itself a few seconds after the network changes, never while taildots is open."
const val SWITCH_BY_ITSELF_INFO_TITLE = "Switch by itself"
const val SWITCH_BY_ITSELF_INFO_LABEL = "About switching by itself"
const val SWITCH_BY_ITSELF_INFO_OK = "OK"
const val ON_NET_NOTE = "Switches while taildots is connected, a few seconds after the phone moves to another network, and not while taildots is open on screen. " +
    "A profile you pick by hand stays while the phone stays on the network you picked it on, also if you turn taildots off and on. " +
    "It ends when the phone joins another network or rejoins this one, when you change the profile for that kind of network, when you restore a backup, or when taildots restarts. " +
    "Every app reconnects for a moment."
const val ON_NET_PER_WIFI_NOTE = "Switches while taildots is connected, a few seconds after the phone moves to another network, and not while taildots is open on screen. " +
    "A Wi-Fi with its own profile wins over Any other Wi-Fi. The name must match exactly, and another network can copy a name. " +
    "A profile you pick by hand stays while the phone stays on the network you picked it on, also if you turn taildots off and on. " +
    "It ends when the phone joins another network or rejoins this one, when you change the profile for that kind of network, when you restore a backup, or when taildots restarts. " +
    "Every app reconnects for a moment."

enum class SwitchRuleKind { NamedWifi, Wifi, Mobile }

data class SwitchRuleRow(
    val kind: SwitchRuleKind,
    val key: String,
    val title: String,
    val sub: String?,
    val profile: String?,
)

object SwitchRules {
    val nets = listOf(WIFI to "On Wi-Fi", MOBILE to "On mobile data")

    fun onNetSub(setup: VpnSetup, kind: String, perWifi: Boolean = setup.perWifi): String? = when {
        setup.onNet[kind]?.let { id -> setup.profiles.none { it.id == id && NetworkProfiles.isReady(it) } } == true ->
            "This profile needs a default route first"
        kind == WIFI -> if (perWifi) ANY_OTHER_WIFI_SUB else "Any Wi-Fi, public ones too, and a cable"
        else -> null
    }

    fun rows(setup: VpnSetup): List<SwitchRuleRow> {
        val name = { id: String? -> setup.profiles.firstOrNull { it.id == id }?.name ?: if (id == null) "Don't switch" else "Missing profile" }
        if (!setup.perWifi) {
            return nets.map { (kind, label) ->
                SwitchRuleRow(
                    kind = if (kind == WIFI) SwitchRuleKind.Wifi else SwitchRuleKind.Mobile,
                    key = kind,
                    title = label,
                    sub = onNetSub(setup, kind),
                    profile = setup.onNet[kind]?.let(name),
                )
            }
        }
        val named = setup.onWifi.entries
            .sortedWith(compareBy<Map.Entry<String, String>>({ it.key.lowercase() }, { it.key }))
            .map { (wifi, profileId) ->
                val ready = setup.profiles.firstOrNull { it.id == profileId }?.let { NetworkProfiles.isReady(it) } == true
                SwitchRuleRow(
                    kind = SwitchRuleKind.NamedWifi,
                    key = wifi,
                    title = wifi,
                    sub = if (ready) null else "This profile needs a default route first",
                    profile = name(profileId),
                )
            }
        return named + listOf(
            SwitchRuleRow(SwitchRuleKind.Wifi, WIFI, ANY_OTHER_WIFI, onNetSub(setup, WIFI, perWifi = true), setup.onNet[WIFI]?.let(name)),
            SwitchRuleRow(SwitchRuleKind.Mobile, MOBILE, nets.first { it.first == MOBILE }.second, onNetSub(setup, MOBILE), setup.onNet[MOBILE]?.let(name)),
        )
    }

    fun pickerProfiles(setup: VpnSetup): List<String> =
        setup.profiles.filter { NetworkProfiles.isReady(it) }.map { it.name }

    fun shortNote(): String = SWITCH_BY_ITSELF_SHORT_NOTE

    fun infoBody(perWifi: Boolean): String = if (perWifi) ON_NET_PER_WIFI_NOTE else ON_NET_NOTE

    fun onNetPickerTitle(kind: String, perWifi: Boolean): String = when {
        perWifi && kind == WIFI -> "On any other Wi-Fi, switch to"
        kind == WIFI -> "On Wi-Fi, switch to"
        else -> "On mobile data, switch to"
    }

    fun wifiPickerTitle(name: String): String = "On $name, switch to"

    fun addCurrentWifiRow(status: WifiStatus, canRead: Boolean = true): AddCurrentWifiRow {
        val valid = status.name?.let(NetworkProfiles::wifiRuleName)
        return when {
            !canRead -> AddCurrentWifiRow(ADD_CURRENT_WIFI, CANT_READ_WIFI)
            !status.wifi -> AddCurrentWifiRow(ADD_CURRENT_WIFI, NOT_ON_WIFI)
            valid == null -> AddCurrentWifiRow(ADD_CURRENT_WIFI, CANT_READ_WIFI)
            !status.secure -> AddCurrentWifiRow(ADD_CURRENT_WIFI, OPEN_WIFI_REASON)
            else -> AddCurrentWifiRow(ADD_CURRENT_WIFI, valid, addName = valid, locked = true)
        }
    }

    private fun readWifiNow(context: Context, canRead: Boolean): WifiStatus {
        if (!canRead) return WifiStatus()
        val manager = context.applicationContext.getSystemService(ConnectivityManager::class.java) ?: return WifiStatus()
        val active = runCatching { manager.activeNetwork }.getOrNull() ?: return WifiStatus()
        val caps = runCatching { manager.getNetworkCapabilities(active) }.getOrNull() ?: return WifiStatus()
        val vpn = caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
        val network = if (vpn) {
            runCatching { manager.allNetworks }.getOrDefault(emptyArray()).firstOrNull { network ->
                val c = runCatching { manager.getNetworkCapabilities(network) }.getOrNull() ?: return@firstOrNull false
                !c.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                    c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                    (c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || c.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
            }
        } else active
        val networkCaps = network?.let { runCatching { manager.getNetworkCapabilities(it) }.getOrNull() }
        val wifi = networkCaps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        val ethernet = networkCaps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true
        if (!wifi && !ethernet) return WifiStatus()
        if (ethernet) return WifiStatus(wifi = false)
        val wifiManager = context.applicationContext.getSystemService(WifiManager::class.java) ?: return WifiStatus(wifi = true)
        val info = runCatching { wifiManager.connectionInfo }.getOrNull() ?: return WifiStatus(wifi = true)
        val name = WifiTrust.name(info.ssid)
        val secure = WifiTrust.secured(info.currentSecurityType)
        return WifiStatus(wifi = true, name = name, secure = secure)
    }

    fun readCurrentWifi(context: Context, canRead: Boolean): WifiStatus = readWifiNow(context, canRead)

    fun effectivePageWifi(
        canRead: Boolean,
        vpnOn: Boolean,
        vpnNet: AutoSwitch.Net?,
        vpnWifi: WifiTrust.Seen?,
        pageWifi: WifiStatus,
    ): WifiStatus {
        if (!canRead) return WifiStatus()
        if (pageWifi.name != null) return pageWifi
        if (vpnOn && vpnNet != null && vpnWifi != null) {
            val handle = WifiTrust.currentWifi(vpnNet.kind, vpnNet.id)
            if (handle != null && vpnWifi.network == handle) {
                return WifiStatus(wifi = true, name = vpnWifi.name, secure = vpnWifi.secure)
            }
        }
        return pageWifi
    }
}
