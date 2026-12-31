package app.taildots.vpn

import android.app.PendingIntent
import android.content.Context
import android.content.ComponentName
import android.content.Intent
import android.graphics.drawable.Icon
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import app.taildots.R
import app.taildots.vpn.provider.ProviderStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

// Derived from Unbraid Tile and ProfileTile behavior, GPL-3.0-or-later.

data class MainTileModel(
    val active: Boolean,
    val label: String,
    val subtitle: String,
)

object TileModels {
    const val DISCONNECT_TIMEOUT_MS = 5_000L

    fun main(phase: VpnPhase, unreadable: Boolean, pendingDisconnect: Boolean): MainTileModel {
        if (unreadable) return MainTileModel(active = false, label = "Open taildots", subtitle = "Open taildots")
        val active = phase == VpnPhase.On || phase == VpnPhase.Connecting || phase == VpnPhase.Blocked
        val subtitle = when {
            pendingDisconnect && phase == VpnPhase.On -> "Disconnecting"
            phase == VpnPhase.On -> "On"
            phase == VpnPhase.Connecting -> "Connecting"
            phase == VpnPhase.Paused -> "Paused"
            phase == VpnPhase.Blocked -> "Blocked"
            phase == VpnPhase.Error -> "Error"
            else -> "Off"
        }
        return MainTileModel(active, "taildots", subtitle)
    }

    fun pendingDisconnectExpired(pendingSinceMs: Long, nowMs: Long): Boolean = nowMs - pendingSinceMs >= DISCONNECT_TIMEOUT_MS

    data class ProfileTileModel(
        val available: Boolean,
        val label: String,
        val active: Boolean,
        val subtitle: String?,
    )

    fun profile(
        slot: Int,
        profile: VpnProfile?,
        activeProfileId: String?,
        phase: VpnPhase,
        unreadable: Boolean,
        pendingStop: Boolean = false,
    ): ProfileTileModel {
        if (unreadable) return ProfileTileModel(false, "Open taildots", false, null)
        if (profile == null) return ProfileTileModel(false, "Profile ${slot + 1}", false, null)
        val label = profile.name.ifBlank { "Profile ${slot + 1}" }
        val isActive = profile.id == activeProfileId
        val running = phase == VpnPhase.On || phase == VpnPhase.Connecting
        val activeTile = isActive && running
        val subtitle = when {
            isActive && pendingStop && running -> "Disconnecting"
            isActive && phase == VpnPhase.On -> "In use"
            isActive && phase == VpnPhase.Paused -> "Paused"
            isActive && phase == VpnPhase.Blocked -> "Blocked"
            else -> null
        }
        return ProfileTileModel(profile.id == activeProfileId || !isActive, label, activeTile, subtitle)
    }

    fun profileTapAction(
        slot: Int,
        profile: VpnProfile?,
        activeProfileId: String?,
        phase: VpnPhase,
        unreadable: Boolean,
        ready: Boolean,
        overLimit: Boolean,
        consent: Boolean,
    ): String {
        if (unreadable || profile == null) return "open"
        val active = profile.id == activeProfileId
        if (active) {
            return when (phase) {
                VpnPhase.On, VpnPhase.Connecting -> "pause"
                VpnPhase.Paused -> if (consent) "resume" else "open"
                VpnPhase.Off -> if (ready && consent) "connect" else "open"
                VpnPhase.Blocked, VpnPhase.Error -> "open"
            }
        }
        return if (ready && !overLimit && consent) "switch" else "open"
    }
}

abstract class TaildotsVpnTileService : TileService() {
    protected val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var collectJob: Job? = null
    @Volatile protected var pendingDisconnectSince: Long? = null
    @Volatile protected var pendingStopSince: Long? = null

    protected fun store(): VpnStore? = runCatching { org.koin.core.context.GlobalContext.get().get<VpnStore>() }.getOrNull()
    protected fun stateStore(): VpnStateStore? = runCatching { org.koin.core.context.GlobalContext.get().get<VpnStateStore>() }.getOrNull()
    protected fun controller(): VpnController? = runCatching { org.koin.core.context.GlobalContext.get().get<VpnController>() }.getOrNull()
    protected fun setup(): VpnSetup? = (store()?.state?.value as? VpnStoreState.Ready)?.setup
    protected fun unreadable(): Boolean = store()?.state?.value is VpnStoreState.Unreadable
    protected fun state(): VpnState = stateStore()?.state?.value ?: VpnState()
    protected fun openApp(action: String? = null) {
        val intent = Intent(this, Class.forName("app.taildots.MainActivity")).apply {
            this.action = action ?: Intent.ACTION_MAIN
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        startActivityAndCollapse(PendingIntent.getActivity(this, 0, intent, Widgets.pendingFlags()))
    }

    override fun onStartListening() {
        super.onStartListening()
        collectJob?.cancel()
        collectJob = scope.launch {
            val store = store() ?: return@launch
            val stateStore = stateStore() ?: return@launch
            kotlinx.coroutines.flow.combine(store.state, stateStore.state) { _, _ -> Unit }.collect { updateTile() }
        }
        updateTile()
    }

    override fun onStopListening() {
        collectJob?.cancel()
        collectJob = null
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        unlockAndRun { act() }
    }

    protected open fun act() {}

    protected open fun updateTile() {}

    protected fun updateMainTile() {
        val tile = qsTile ?: return
        val model = TileModels.main(state().phase, unreadable(), pendingDisconnectSince != null)
        if (pendingDisconnectSince != null && TileModels.pendingDisconnectExpired(pendingDisconnectSince!!, System.currentTimeMillis())) {
            pendingDisconnectSince = null
        }
        tile.state = if (model.active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = model.label
        tile.subtitle = model.subtitle
        runCatching { tile.icon = Icon.createWithResource(this, R.drawable.ic_vpn) }
        tile.updateTile()
    }

    protected fun showProfileNotice(message: String) {
        runCatching { Toast.makeText(this, message, Toast.LENGTH_SHORT).show() }
    }
}

class TaildotsTileService : TaildotsVpnTileService() {
    override fun updateTile() = updateMainTile()

    override fun act() {
        val stateStore = stateStore() ?: return
        val store = store() ?: return
        val setup = setup()
        val state = state()
        if (unreadable()) {
            openApp()
            return
        }
        val now = System.currentTimeMillis()
        when (state.phase) {
            VpnPhase.Off, VpnPhase.Error -> {
                val active = setup?.activeProfile
                val ready = setup != null && active != null && NetworkProfiles.isReady(active)
                val consent = runCatching { android.net.VpnService.prepare(this) == null }.getOrDefault(false)
                if (!ready || !consent) {
                    openApp()
                    return
                }
                scope.launch { controller()?.requestConnect() }
            }
            VpnPhase.On -> {
                if (pendingDisconnectSince != null && !TileModels.pendingDisconnectExpired(pendingDisconnectSince!!, now)) return
                pendingDisconnectSince = now
                updateMainTile()
                scope.launch {
                    controller()?.disconnect()
                    pendingDisconnectSince = null
                    updateMainTile()
                }
            }
            VpnPhase.Paused -> {
                val consent = runCatching { android.net.VpnService.prepare(this) == null }.getOrDefault(false)
                if (!consent) {
                    openApp()
                    return
                }
                scope.launch { controller()?.requestResume() }
            }
            VpnPhase.Blocked, VpnPhase.Connecting -> openApp()
        }
    }
}

abstract class TaildotsProfileTileService(private val slot: Int) : TaildotsVpnTileService() {
    private fun profile(): VpnProfile? = setup()?.profiles?.getOrNull(slot)

    override fun updateTile() {
        val tile = qsTile ?: return
        val setup = setup()
        val model = TileModels.profile(slot, setup?.profiles?.getOrNull(slot), setup?.activeProfileId, state().phase, unreadable(), pendingStopSince != null)
        tile.state = when {
            !model.available -> Tile.STATE_UNAVAILABLE
            model.active -> Tile.STATE_ACTIVE
            else -> Tile.STATE_INACTIVE
        }
        tile.label = model.label
        tile.subtitle = model.subtitle
        runCatching { tile.icon = Icon.createWithResource(this, R.drawable.ic_vpn) }
        tile.updateTile()
    }

    override fun act() {
        val setup = setup() ?: run { openApp(); return }
        if (unreadable()) {
            openApp()
            return
        }
        val profile = setup.profiles.getOrNull(slot) ?: return
        val state = state()
        val active = profile.id == setup.activeProfileId
        val consent = runCatching { android.net.VpnService.prepare(this) == null }.getOrDefault(false)
        if (active) {
            when (state.phase) {
                VpnPhase.On, VpnPhase.Connecting -> {
                    pendingStopSince = System.currentTimeMillis()
                    updateTile()
                    scope.launch {
                        controller()?.pause(PAUSE_MINUTES_15)
                        pendingStopSince = null
                        updateTile()
                    }
                }
                VpnPhase.Paused -> {
                    if (!consent) {
                        openApp()
                        return
                    }
                    scope.launch { controller()?.requestResume() }
                }
                VpnPhase.Off -> {
                    if (!NetworkProfiles.isReady(profile) || !consent) {
                        openApp()
                        return
                    }
                    scope.launch { controller()?.requestConnect() }
                }
                VpnPhase.Blocked, VpnPhase.Error -> openApp()
            }
            return
        }
        if (!NetworkProfiles.isReady(profile)) {
            showProfileNotice("${profile.name} needs a default route first.")
            openApp(ProfileShortcuts.ACTION_OPEN_PROFILE)
            return
        }
        if (AutoSwitch.providerOverTarget(setup, profile)) {
            showProfileNotice("${profile.name} needs more connections than a provider allows.")
            openApp(ProfileShortcuts.ACTION_OPEN_PROFILE)
            return
        }
        if (!consent) {
            openApp(ProfileShortcuts.ACTION_OPEN_PROFILE)
            return
        }
        scope.launch {
            val outcome = controller()?.autoSwitchToProfile(profile.id) { true }
            when (outcome) {
                is AutoSwitchOutcome.Success -> {
                    setup()?.let { AutoSwitch.pickedByHand(it) }
                    if (state().phase == VpnPhase.Off) controller()?.requestConnect()
                }
                is AutoSwitchOutcome.Blocked -> {
                    showProfileNotice(outcome.reason)
                    openApp(ProfileShortcuts.ACTION_OPEN_PROFILE)
                }
                is AutoSwitchOutcome.Failed -> {
                    showProfileNotice(outcome.reason)
                    openApp(ProfileShortcuts.ACTION_OPEN_PROFILE)
                }
                else -> openApp(ProfileShortcuts.ACTION_OPEN_PROFILE)
            }
            updateTile()
        }
    }
}

object TileRefresher {
    fun requestListening(context: Context) {
        for (service in listOf(
            TaildotsTileService::class.java,
            ProfileTileService0::class.java,
            ProfileTileService1::class.java,
            ProfileTileService2::class.java,
        )) {
            runCatching { TileService.requestListeningState(context, ComponentName(context, service)) }
        }
    }
}

class ProfileTileService0 : TaildotsProfileTileService(0)
class ProfileTileService1 : TaildotsProfileTileService(1)
class ProfileTileService2 : TaildotsProfileTileService(2)
