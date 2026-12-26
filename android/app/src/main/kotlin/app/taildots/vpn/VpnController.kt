package app.taildots.vpn

import android.content.Intent
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

interface VpnConsentGateway {
    fun prepareIntent(): Intent?
}

interface VpnServiceLauncher {
    fun start(command: VpnCommandRequest): Boolean
}

sealed interface VpnProfileResult {
    data object Success : VpnProfileResult
    data class Invalid(val message: String) : VpnProfileResult
    data class SaveFailed(val message: String) : VpnProfileResult
    data class Unreadable(val message: String) : VpnProfileResult
}

sealed interface VpnRouteResult {
    data object Success : VpnRouteResult
    data class Invalid(val message: String) : VpnRouteResult
    data class SaveFailed(val message: String) : VpnRouteResult
    data class Unreadable(val message: String) : VpnRouteResult
}

class VpnController(
    private val store: VpnStore,
    private val consent: VpnConsentGateway,
    private val launcher: VpnServiceLauncher,
    private val stateStore: VpnStateStore,
    private val markers: VpnPauseMarkers,
    private val scheduler: VpnResumeScheduler,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val idGenerator: () -> String = VpnProfiles::newProfileId,
) {
    private enum class PendingConsent {
        Connect,
        Resume,
    }

    private val mutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private var commandCounter = 0L
    private var pendingConsent: PendingConsent? = null

    init {
        scope.launch {
            if (store.state.value is VpnStoreState.Loading) runCatching { store.load() }
        }
    }

    suspend fun requestConnect(): Intent? = mutex.withLock {
        val phase = stateStore.state.value.phase
        if (phase == VpnPhase.Paused) return@withLock requestResumeLocked()
        if (phase == VpnPhase.On || phase == VpnPhase.Connecting || phase == VpnPhase.Blocked) return@withLock null
        val intent = consent.prepareIntent()
        if (intent != null) {
            pendingConsent = PendingConsent.Connect
            return@withLock intent
        }
        dispatchLocked(VpnAction.Connect)
        null
    }

    suspend fun requestResume(): Intent? = mutex.withLock {
        requestResumeLocked()
    }

    suspend fun onConsentResult(granted: Boolean) = mutex.withLock {
        val pending = pendingConsent ?: return@withLock
        pendingConsent = null
        if (!granted) {
            if (pending == PendingConsent.Connect) {
                stateStore.update { current ->
                    current.copy(
                        phase = VpnPhase.Off,
                        error = "VPN permission was denied. Allow taildots as your VPN to connect.",
                        pauseUntil = null,
                        pauseApprox = false,
                        applying = false,
                    )
                }
            } else {
                stateStore.update { current ->
                    current.copy(
                        error = "VPN permission was denied. Allow taildots as your VPN to resume.",
                        applying = false,
                    )
                }
            }
            return@withLock
        }
        dispatchLocked(if (pending == PendingConsent.Connect) VpnAction.Connect else VpnAction.Resume)
    }

    suspend fun disconnect() = mutex.withLock {
        pendingConsent = null
        scheduler.cancel()
        markers.clear()
        if (!dispatchLocked(VpnAction.Disconnect)) {
            stateStore.update { current ->
                current.copy(
                    phase = VpnPhase.Off,
                    error = null,
                    pauseUntil = null,
                    pauseApprox = false,
                    applying = false,
                )
            }
        }
    }

    suspend fun pause(minutes: Int) = mutex.withLock {
        val phase = stateStore.state.value.phase
        if (phase != VpnPhase.On && phase != VpnPhase.Blocked) return@withLock
        if (minutes != PAUSE_MINUTES_5 && minutes != PAUSE_MINUTES_15 && minutes != PAUSE_MINUTES_60) return@withLock
        dispatchLocked(VpnAction.Pause, pauseMinutes = minutes)
    }

    suspend fun resume() = mutex.withLock {
        val phase = stateStore.state.value.phase
        if (phase != VpnPhase.Paused) return@withLock
        dispatchLocked(VpnAction.Resume)
    }

    suspend fun refreshFlags() = mutex.withLock {
        val phase = stateStore.state.value.phase
        if (phase == VpnPhase.Off || phase == VpnPhase.Error) return@withLock
        dispatchLocked(VpnAction.Flags)
    }

    suspend fun tryAgain(): Boolean = mutex.withLock {
        val ready = store.reload()
        if (ready) {
            dispatchReloadLocked()
        } else {
            val message = (store.state.value as? VpnStoreState.Unreadable)?.message ?: VPN_UNREADABLE_MESSAGE
            stateStore.update { it.copy(error = message) }
        }
        ready
    }

    suspend fun retrySave(): Boolean = mutex.withLock {
        val saved = store.retrySave()
        if (saved) dispatchReloadLocked()
        saved
    }

    suspend fun resetSettings(): VpnStoreResult = mutex.withLock {
        pendingConsent = null
        scheduler.cancel()
        markers.clear()
        if (stateStore.state.value.phase != VpnPhase.Off) {
            dispatchLocked(VpnAction.Disconnect)
        }
        val result = store.reset()
        if (result is VpnStoreResult.Success) {
            stateStore.set(VpnState(phase = VpnPhase.Off, error = null, applying = false))
        }
        result
    }

    suspend fun saveAsProfile(rawName: String): VpnProfileResult = mutex.withLock {
        val setup = store.readySetup() ?: return@withLock unreadableProfileResult()
        val validation = VpnProfiles.validateName(rawName, setup)
        if (validation is VpnNameResult.Invalid) return@withLock VpnProfileResult.Invalid(validation.message)
        if (setup.profiles.size >= MAX_PROFILES) {
            return@withLock VpnProfileResult.Invalid("You can save up to $MAX_PROFILES profiles.")
        }
        val name = (validation as VpnNameResult.Valid).name
        val next = VpnProfiles.saveAs(setup, name, idGenerator())
        writeProfileChange(next, reload = true)
    }

    suspend fun renameProfile(profileId: String, rawName: String): VpnProfileResult = mutex.withLock {
        val setup = store.readySetup() ?: return@withLock unreadableProfileResult()
        val profile = setup.profiles.firstOrNull { it.id == profileId }
            ?: return@withLock VpnProfileResult.Invalid("Profile not found.")
        val validation = VpnProfiles.validateName(rawName, setup, exceptProfileId = profile.id)
        if (validation is VpnNameResult.Invalid) return@withLock VpnProfileResult.Invalid(validation.message)
        val name = (validation as VpnNameResult.Valid).name
        val next = VpnProfiles.rename(setup, profile.id, name)
        writeProfileChange(next, reload = false)
    }

    suspend fun deleteProfile(profileId: String): VpnProfileResult = mutex.withLock {
        val setup = store.readySetup() ?: return@withLock unreadableProfileResult()
        val profile = setup.profiles.firstOrNull { it.id == profileId }
            ?: return@withLock VpnProfileResult.Invalid("Profile not found.")
        if (setup.profiles.size <= 1) {
            return@withLock VpnProfileResult.Invalid("The last profile can't be deleted.")
        }
        if (setup.activeProfileId == profile.id) {
            return@withLock VpnProfileResult.Invalid("Select another profile before deleting this one.")
        }
        val next = VpnProfiles.delete(setup, profile.id)
        writeProfileChange(next, reload = false)
    }

    suspend fun selectProfile(profileId: String): VpnProfileResult = mutex.withLock {
        val setup = store.readySetup() ?: return@withLock unreadableProfileResult()
        val profile = setup.profiles.firstOrNull { it.id == profileId }
            ?: return@withLock VpnProfileResult.Invalid("Profile not found.")
        if (setup.activeProfileId == profile.id) return@withLock VpnProfileResult.Success
        val next = VpnProfiles.select(setup, profile.id)
        writeProfileChange(next, reload = true)
    }

    suspend fun addTailnetRoute(rawName: String): VpnRouteResult = mutex.withLock {
        val setup = store.readySetup() ?: return@withLock unreadableRouteResult()
        val validation = VpnRoutes.validateName(rawName, setup)
        if (validation is VpnNameResult.Invalid) return@withLock VpnRouteResult.Invalid(validation.message)
        val name = (validation as VpnNameResult.Valid).name
        val next = VpnRoutes.addTailnet(setup, name, idGenerator())
        writeRouteChange(next, reload = true)
    }

    suspend fun addExitRoute(rawName: String, nodeId: String, nodeName: String): VpnRouteResult = mutex.withLock {
        val setup = store.readySetup() ?: return@withLock unreadableRouteResult()
        val id = nodeId.trim()
        if (id.isEmpty()) return@withLock VpnRouteResult.Invalid("Choose an exit node.")
        val other = setup.routes.firstOrNull {
            it.kind == ROUTE_KIND_TAILSCALE_EXIT && it.exitNodeId != id
        }
        if (other != null) {
            return@withLock VpnRouteResult.Invalid(
                "Only one Tailscale exit node can be configured. Remove routes for the other exit node first.",
            )
        }
        val validation = VpnRoutes.validateName(rawName, setup)
        if (validation is VpnNameResult.Invalid) return@withLock VpnRouteResult.Invalid(validation.message)
        val name = (validation as VpnNameResult.Valid).name
        val displayName = nodeName.trim().ifEmpty { "Exit node" }
        val next = VpnRoutes.addExit(setup, name, idGenerator(), id, displayName)
        writeRouteChange(next, reload = true)
    }

    suspend fun setDefaultRoute(routeId: String): VpnRouteResult = mutex.withLock {
        val setup = store.readySetup() ?: return@withLock unreadableRouteResult()
        val route = setup.route(routeId) ?: return@withLock VpnRouteResult.Invalid("Route not found.")
        val active = setup.activeProfile ?: return@withLock VpnRouteResult.Unreadable(VPN_UNREADABLE_MESSAGE)
        if (active.defaultRouteId == route.id) return@withLock VpnRouteResult.Success
        val next = VpnRoutes.setDefault(setup, route.id)
        writeRouteChange(next, reload = true)
    }

    suspend fun removeRoute(routeId: String): VpnRouteResult = mutex.withLock {
        val setup = store.readySetup() ?: return@withLock unreadableRouteResult()
        val route = setup.route(routeId) ?: return@withLock VpnRouteResult.Invalid("Route not found.")
        val referencing = VpnRoutes.referencingProfiles(setup, route.id)
        if (referencing.isNotEmpty()) {
            return@withLock VpnRouteResult.Invalid(
                "This route is still used by ${referencing.joinToString(", ")}. Change those profiles first.",
            )
        }
        val next = VpnRoutes.remove(setup, route.id)
        writeRouteChange(next, reload = true)
    }

    private suspend fun requestResumeLocked(): Intent? {
        if (stateStore.state.value.phase != VpnPhase.Paused) return null
        val intent = consent.prepareIntent()
        if (intent != null) {
            pendingConsent = PendingConsent.Resume
            return intent
        }
        dispatchLocked(VpnAction.Resume)
        return null
    }

    private fun writeRouteChange(next: VpnSetup, reload: Boolean): VpnRouteResult {
        val result = store.update { next }
        return when (result) {
            is VpnStoreResult.Success -> {
                if (reload) dispatchReloadLocked()
                VpnRouteResult.Success
            }
            is VpnStoreResult.SaveFailed -> VpnRouteResult.SaveFailed(result.message)
            is VpnStoreResult.Unreadable -> VpnRouteResult.Unreadable(result.message)
        }
    }

    private fun unreadableRouteResult(): VpnRouteResult.Unreadable {
        val state = store.state.value as? VpnStoreState.Unreadable
        return VpnRouteResult.Unreadable(state?.message ?: VPN_UNREADABLE_MESSAGE)
    }

    private fun writeProfileChange(next: VpnSetup, reload: Boolean): VpnProfileResult {
        val result = store.update { next }
        return when (result) {
            is VpnStoreResult.Success -> {
                if (reload) dispatchReloadLocked()
                VpnProfileResult.Success
            }
            is VpnStoreResult.SaveFailed -> VpnProfileResult.SaveFailed(result.message)
            is VpnStoreResult.Unreadable -> VpnProfileResult.Unreadable(result.message)
        }
    }

    private fun dispatchReloadLocked() {
        val phase = stateStore.state.value.phase
        if (phase == VpnPhase.On || phase == VpnPhase.Blocked || phase == VpnPhase.Connecting) {
            dispatchLocked(VpnAction.Reload)
        }
    }

    private fun dispatchLocked(action: VpnAction, pauseMinutes: Int? = null): Boolean {
        val command = VpnCommandRequest(
            action = action,
            commandId = ++commandCounter,
            pauseMinutes = pauseMinutes,
        )
        val started = runCatching { launcher.start(command) }.getOrDefault(false)
        if (!started) {
            val message = when (action) {
                VpnAction.Connect -> "Couldn't start the VPN service. Try again."
                VpnAction.Pause -> "Couldn't pause the VPN. Try again."
                VpnAction.Disconnect -> "Couldn't stop the VPN service. Try again."
                VpnAction.Resume -> "Couldn't resume the VPN. Try again."
                else -> "Couldn't reach the VPN service. Try again."
            }
            stateStore.update { current ->
                current.copy(
                    phase = if (action == VpnAction.Connect) VpnPhase.Off else current.phase,
                    error = message,
                    applying = false,
                )
            }
        }
        return started
    }

    private fun unreadableProfileResult(): VpnProfileResult.Unreadable {
        val state = store.state.value as? VpnStoreState.Unreadable
        return VpnProfileResult.Unreadable(state?.message ?: VPN_UNREADABLE_MESSAGE)
    }
}