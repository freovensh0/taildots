package app.taildots.vpn

import android.content.Intent
import android.net.VpnService
import app.taildots.vpn.provider.HttpClient
import app.taildots.vpn.provider.PROTON_CATALOGUE
import app.taildots.vpn.provider.ProviderChallenge
import app.taildots.vpn.provider.ProviderField
import app.taildots.vpn.provider.ProviderLocation
import app.taildots.vpn.provider.ProviderOpt
import app.taildots.vpn.provider.ProviderServer
import app.taildots.vpn.provider.ProviderSlotsFull
import app.taildots.vpn.provider.ProviderStore
import app.taildots.vpn.provider.Providers
import app.taildots.vpn.provider.THIRD_PARTY_OPT
import app.taildots.vpn.provider.Proton
import app.taildots.vpn.config.ConfigImport
import app.taildots.vpn.config.ImportedConfig
import app.taildots.vpn.config.SubscriptionSource
import app.taildots.vpn.config.Subscriptions
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

interface VpnConsentGateway {
    fun prepareIntent(): Intent?

    /** Whether Block connections without VPN is on. */
    fun lockdown(): Boolean = false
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
    data class NeedsConfirmation(val message: String) : VpnRouteResult
    data class SaveFailed(val message: String) : VpnRouteResult
    data class Unreadable(val message: String) : VpnRouteResult
}

sealed interface VpnAppResult {
    data object Success : VpnAppResult
    data class Invalid(val message: String) : VpnAppResult
    data class SaveFailed(val message: String) : VpnAppResult
    data class Unreadable(val message: String) : VpnAppResult
}

sealed interface VpnProviderResult {
    data object Success : VpnProviderResult
    data class SuccessWithReleaseWarning(val message: String) : VpnProviderResult
    data class Invalid(val message: String, val url: String? = null) : VpnProviderResult
    data class Challenge(
        val provider: String,
        val message: String,
        val field: ProviderField,
        val image: ByteArray? = null,
        val challengeId: String? = null,
    ) : VpnProviderResult
    data class SlotsFull(
        val provider: String,
        val message: String,
        val url: String? = null,
        val confirmation: String,
    ) : VpnProviderResult
    data class SaveFailed(val message: String) : VpnProviderResult
    data class Unreadable(val message: String) : VpnProviderResult
}

data class VpnProviderFacts(
    val provider: String,
    val plan: String? = null,
    val device: String? = null,
    val deviceUrl: String? = null,
    val inUse: Int? = null,
    val limitLine: String? = null,
    val keySetup: Boolean = false,
    val quantumSafe: Boolean? = null,
    val configFacts: String? = null,
    val options: List<ProviderOpt> = emptyList(),
    val error: String? = null,
)

private data class PendingChallenge(
    val input: Map<String, String>,
    val keep: Map<String, String>,
    val field: ProviderField,
)

private data class PendingSlots(
    val input: Map<String, String>,
    val retry: Map<String, String>,
)

private const val APP_RELOAD_WAIT_MS = 5_000L
private const val INSECURE_TLS_MESSAGE = "This config turns off certificate checks, so someone between you and the server may be able to read or change your traffic. Import it anyway only if you trust the server and the network."

suspend fun VpnController.importConfigRoute(rawName: String, link: String, importAnyway: Boolean = false): VpnRouteResult =
    addConfigRoute(rawName, link, importAnyway = importAnyway)
private const val APP_RELOAD_POLL_MS = 5L

class VpnController(
    private val store: VpnStore,
    private val consent: VpnConsentGateway,
    private val launcher: VpnServiceLauncher,
    private val stateStore: VpnStateStore,
    private val markers: VpnPauseMarkers,
    private val scheduler: VpnResumeScheduler,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val idGenerator: () -> String = VpnProfiles::newProfileId,
    private val companion: VpnCompanionGateway? = null,
    private val selfPackage: String = "app.taildots",
    private val tailscale: TailscaleRouteGateway? = null,
    private val validationTailnetStatus: () -> app.taildots.core.TailnetStatus? = { null },
    ownNetwork: () -> Pair<AutoSwitch.Net?, Boolean> = { null to true },
) {
    private enum class PendingConsent {
        Connect,
        Resume,
    }

    private val mutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private var commandCounter = 0L
    private var pendingConsent: PendingConsent? = null
    private val pendingChallenges = mutableMapOf<String, PendingChallenge>()
    private val pendingSlots = mutableMapOf<String, PendingSlots>()
    private val providerHttp = HttpClient()

    init {
        AutoSwitch.setOwnNetworkProvider(ownNetwork)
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

    fun lockdown(): Boolean =
        runCatching { consent.lockdown() }.getOrDefault(false) || stateStore.state.value.lockdown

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
            AutoSwitch.replaced()
        }
        result
    }

    suspend fun newProfile(rawName: String): VpnProfileResult = mutex.withLock {
        val setup = store.readySetup() ?: return@withLock unreadableProfileResult()
        val validation = VpnProfiles.validateName(rawName, setup)
        if (validation is VpnNameResult.Invalid) return@withLock VpnProfileResult.Invalid(validation.message)
        if (setup.profiles.size >= MAX_PROFILES) {
            return@withLock VpnProfileResult.Invalid("You can create up to $MAX_PROFILES profiles.")
        }
        val name = (validation as VpnNameResult.Valid).name
        val next = VpnProfiles.newProfile(setup, name, idGenerator())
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
        writeProfileChange(next, reload = false).also { result ->
            if (result is VpnProfileResult.Success) AutoSwitch.profileRenamed(profile.id, name)
        }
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
        val next = NetworkProfiles.applyDeleteProfile(setup, profile.id)
        writeProfileChange(next, reload = false).also { result ->
            if (result is VpnProfileResult.Success) AutoSwitch.deleted(profile.id)
        }
    }

    suspend fun selectProfile(profileId: String): VpnProfileResult = mutex.withLock {
        val setup = store.readySetup() ?: return@withLock unreadableProfileResult()
        val profile = setup.profiles.firstOrNull { it.id == profileId }
            ?: return@withLock VpnProfileResult.Invalid("Profile not found.")
        if (setup.activeProfileId == profile.id) {
            AutoSwitch.pickedByHand(setup)
            return@withLock VpnProfileResult.Success
        }
        val next = VpnProfiles.select(setup, profile.id)
        writeProfileChange(next, reload = true).also { result ->
            if (result is VpnProfileResult.Success) {
                AutoSwitch.pickedByHand(store.readySetup() ?: next)
            }
        }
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

    suspend fun addWireGuardRoute(rawName: String, config: String): VpnRouteResult = mutex.withLock {
        val setup = store.readySetup() ?: return@withLock unreadableRouteResult()
        val validation = VpnRoutes.validateName(rawName, setup)
        if (validation is VpnNameResult.Invalid) return@withLock VpnRouteResult.Invalid(validation.message)
        val name = (validation as VpnNameResult.Valid).name
        val peer = try {
            WgConf.parse(config, name).also { WgConf.requireFullTunnel(it) }
        } catch (error: VpnCompileException) {
            return@withLock VpnRouteResult.Invalid(safeMessage(error))
        } catch (error: IllegalArgumentException) {
            return@withLock VpnRouteResult.Invalid(safeMessage(error))
        }
        val next = VpnRoutes.addWireGuard(setup, name, idGenerator(), peer)
        writeRouteChange(next, reload = true)
    }

    suspend fun addOpenVpnRoute(
        rawName: String,
        config: String,
        username: String,
        password: String,
        importAnyway: Boolean = false,
    ): VpnRouteResult = mutex.withLock {
        val setup = store.readySetup() ?: return@withLock unreadableRouteResult()
        val validation = VpnRoutes.validateName(rawName, setup)
        if (validation is VpnNameResult.Invalid) return@withLock VpnRouteResult.Invalid(validation.message)
        val name = (validation as VpnNameResult.Valid).name
        val profile = try {
            Manual.parseOvpn(config, name, username, password)
        } catch (error: IllegalArgumentException) {
            return@withLock VpnRouteResult.Invalid(safeMessage(error))
        } catch (error: VpnCompileException) {
            return@withLock VpnRouteResult.Invalid(safeMessage(error))
        }
        val weak = Manual.weakness(profile)
        if (weak != null && !importAnyway) {
            return@withLock VpnRouteResult.NeedsConfirmation(weak)
        }
        val next = VpnRoutes.addOpenVpn(setup, name, idGenerator(), profile)
        writeRouteChange(next, reload = true)
    }

    suspend fun openVpnWeakness(config: String, username: String, password: String): String? = mutex.withLock {
        val profile = try {
            Manual.parseOvpn(config, "check", username, password)
        } catch (error: IllegalArgumentException) {
            return@withLock null
        }
        Manual.weakness(profile)
    }

    suspend fun validateOpenVpn(
        rawName: String,
        config: String,
        username: String,
        password: String,
    ): String? = mutex.withLock {
        val setup = store.readySetup() ?: return@withLock null
        val validation = VpnRoutes.validateName(rawName, setup)
        if (validation is VpnNameResult.Invalid) return@withLock validation.message
        return@withLock try {
            Manual.parseOvpn(config, (validation as VpnNameResult.Valid).name, username, password)
            null
        } catch (error: IllegalArgumentException) {
            safeMessage(error)
        }
    }

    suspend fun validateShadowsocksLink(rawName: String, link: String): String? = mutex.withLock {
        val setup = store.readySetup() ?: return@withLock null
        val validation = VpnRoutes.validateName(rawName, setup)
        if (validation is VpnNameResult.Invalid) return@withLock validation.message
        val name = (validation as VpnNameResult.Valid).name
        return@withLock try {
            Manual.checkedSs(Manual.parseSs(link, name).copy(name = name))
            null
        } catch (error: IllegalArgumentException) {
            safeMessage(error)
        }
    }

    suspend fun validateShadowsocksManual(rawName: String, profile: SsProfile): String? = mutex.withLock {
        val setup = store.readySetup() ?: return@withLock null
        val validation = VpnRoutes.validateName(rawName, setup)
        if (validation is VpnNameResult.Invalid) return@withLock validation.message
        val name = (validation as VpnNameResult.Valid).name
        return@withLock try {
            Manual.checkedSs(profile.copy(name = name))
            null
        } catch (error: IllegalArgumentException) {
            safeMessage(error)
        }
    }

    suspend fun validateWireGuard(rawName: String, config: String): String? = mutex.withLock {
        val setup = store.readySetup() ?: return@withLock null
        val validation = VpnRoutes.validateName(rawName, setup)
        if (validation is VpnNameResult.Invalid) return@withLock validation.message
        val name = (validation as VpnNameResult.Valid).name
        return@withLock try {
            val peer = WgConf.parse(config, name)
            WgConf.requireFullTunnel(peer)
            null
        } catch (error: IllegalArgumentException) {
            safeMessage(error)
        }
    }

    suspend fun addShadowsocksRoute(
        rawName: String,
        link: String,
        manual: SsProfile? = null,
        importAnyway: Boolean = false,
    ): VpnRouteResult = mutex.withLock {
        val setup = store.readySetup() ?: return@withLock unreadableRouteResult()
        val validation = VpnRoutes.validateName(rawName, setup)
        if (validation is VpnNameResult.Invalid) return@withLock VpnRouteResult.Invalid(validation.message)
        val name = (validation as VpnNameResult.Valid).name
        val profile = try {
            val parsed = if (manual != null) Manual.checkedSs(manual.copy(name = name)) else Manual.parseSs(link, name)
            Manual.checkedSs(parsed.copy(name = name))
        } catch (error: IllegalArgumentException) {
            return@withLock VpnRouteResult.Invalid(safeMessage(error))
        }
        val weak = Manual.weakness(profile)
        if (weak != null && !importAnyway) {
            return@withLock VpnRouteResult.NeedsConfirmation(weak)
        }
        val next = VpnRoutes.addShadowsocks(setup, name, idGenerator(), profile)
        writeRouteChange(next, reload = true)
    }

    suspend fun shadowsocksLinkName(link: String): String? = mutex.withLock {
        runCatching {
            val parsed = Manual.parseSs(link)
            parsed.name.takeIf { it.isNotBlank() && it != parsed.server }
        }.getOrNull()
    }

    suspend fun addSocks5Route(
        rawName: String,
        packageName: String,
        port: Int,
        username: String,
        password: String,
        allowUdp: Boolean,
    ): VpnRouteResult = mutex.withLock {
        val setup = store.readySetup() ?: return@withLock unreadableRouteResult()
        val validation = VpnRoutes.validateName(rawName, setup)
        if (validation is VpnNameResult.Invalid) return@withLock VpnRouteResult.Invalid(validation.message)
        val name = (validation as VpnNameResult.Valid).name
        val gateway = companion
            ?: return@withLock VpnRouteResult.Invalid("Phone proxy checks are unavailable.")
        if (consent.lockdown() || stateStore.state.value.lockdown) {
            return@withLock VpnRouteResult.Invalid(
                "Block connections without VPN prevents the companion app from staying online. Turn it off before adding a phone proxy route.",
            )
        }
        val pkg = packageName.trim()
        if (pkg == selfPackage) return@withLock VpnRouteResult.Invalid("The proxy app can't be taildots itself.")
        if (!runCatching { gateway.isInstalled(pkg) }.getOrDefault(false)) {
            return@withLock VpnRouteResult.Invalid("The proxy app isn't installed.")
        }
        val identity = runCatching { gateway.identity(pkg) }.getOrNull()
            ?: return@withLock VpnRouteResult.Invalid("The proxy app has no verifiable signing identity.")
        val uid = runCatching { gateway.uid(pkg) }.getOrNull()
            ?: return@withLock VpnRouteResult.Invalid("The proxy app's user ID couldn't be verified.")
        val owners = runCatching { gateway.packagesForUid(uid) }.getOrDefault(emptyList()).distinct()
        if (owners.size != 1 || owners.singleOrNull() != pkg) {
            return@withLock VpnRouteResult.Invalid("The proxy app shares its user ID with another app.")
        }
        val profile = try {
            Socks5Profile(
                name = name,
                port = port,
                packageName = pkg,
                identity = identity.current,
                username = username,
                password = password,
                allowUdp = allowUdp,
            ).checked()
        } catch (error: IllegalArgumentException) {
            return@withLock VpnRouteResult.Invalid(safeMessage(error))
        }
        val problem = runCatching { gateway.problem(profile, selfPackage) }.getOrNull()
        if (problem != null) return@withLock VpnRouteResult.Invalid(problem)
        val next = VpnRoutes.addSocks5(setup, name, idGenerator(), profile)
        writeRouteChange(next, reload = true)
    }

    suspend fun signInProvider(providerId: String, input: Map<String, String>, force: Boolean = false): VpnProviderResult =
        mutex.withLock {
            val setup = store.readySetup() ?: return@withLock unreadableProviderResult()
            val provider = Providers.get(providerId)
                ?: return@withLock VpnProviderResult.Invalid("This provider isn't supported.")
            pendingChallenges.remove(providerId)
            pendingSlots.remove(providerId)
            val allInput = if (force) input + mapOf("force" to providerId) else input
            signInLocked(setup, provider, allInput, input)
        }

    private suspend fun signInLocked(
        setup: VpnSetup,
        provider: app.taildots.vpn.provider.Provider,
        allInput: Map<String, String>,
        baseInput: Map<String, String>,
    ): VpnProviderResult {
        val blob = try {
            Providers.withOptions({ p, k -> ProviderStore.option(setup, p, k) }) {
                provider.signIn(allInput, providerHttp, System.currentTimeMillis())
            }
        } catch (e: ProviderChallenge) {
            pendingChallenges[provider.id] = PendingChallenge(baseInput, e.keep, e.field)
            val challengeId = e.keep.entries.firstOrNull { it.key == "captcha_id" }?.value
            return VpnProviderResult.Challenge(provider.id, e.message ?: "More details are needed.", e.field, e.image, challengeId)
        } catch (e: ProviderSlotsFull) {
            pendingSlots[provider.id] = PendingSlots(baseInput, e.retry)
            return VpnProviderResult.SlotsFull(provider.id, e.message ?: "All slots are full.", e.url, e.confirm)
        } catch (e: Throwable) {
            val message = providerHttp.explain(e, provider.name)
            val url = (e as? app.taildots.vpn.provider.ProviderAuthException)?.url
            return VpnProviderResult.Invalid(message, url)
        }
        val next = setup.copy(
            providerAccounts = setup.providerAccounts + (provider.id to blob),
            providerSignedOut = setup.providerSignedOut - provider.id,
        )
        val saved = store.update { next }
        when (saved) {
            is VpnStoreResult.SaveFailed -> return VpnProviderResult.SaveFailed(saved.message)
            is VpnStoreResult.Unreadable -> return VpnProviderResult.Unreadable(saved.message)
            is VpnStoreResult.Success -> Unit
        }
        Providers.signedInAt[provider.id] = System.currentTimeMillis()
        clearProviderUnavailable(store.readySetup() ?: next, provider.id)
        dispatchReloadLocked()
        return VpnProviderResult.Success
    }

    suspend fun answerProviderChallenge(providerId: String, value: String): VpnProviderResult = mutex.withLock {
        val pending = pendingChallenges.remove(providerId)
            ?: return@withLock VpnProviderResult.Invalid("Sign in again to continue.")
        val setup = store.readySetup() ?: return@withLock unreadableProviderResult()
        val provider = Providers.get(providerId)
            ?: return@withLock VpnProviderResult.Invalid("This provider isn't supported.")
        val field = pending.field.takeIf { value.isNotEmpty() }
        val allInput = pending.input + pending.keep + if (field != null) mapOf(field.key to value) else emptyMap()
        signInLocked(setup, provider, allInput, pending.input)
    }

    suspend fun confirmProviderSlotsFull(providerId: String): VpnProviderResult = mutex.withLock {
        val pending = pendingSlots.remove(providerId)
            ?: return@withLock VpnProviderResult.Invalid("Sign in again to continue.")
        val setup = store.readySetup() ?: return@withLock unreadableProviderResult()
        val provider = Providers.get(providerId)
            ?: return@withLock VpnProviderResult.Invalid("This provider isn't supported.")
        signInLocked(setup, provider, pending.input + pending.retry, pending.input)
    }

    fun cancelProviderSignIn(providerId: String) {
        pendingChallenges.remove(providerId)
        pendingSlots.remove(providerId)
    }

    private fun clearProviderUnavailable(setup: VpnSetup, providerId: String) {
        val updated = setup.copy(
            routes = setup.routes.map { route ->
                if (route.kind == ROUTE_KIND_PROVIDER && route.provider == providerId && route.providerUnavailable != null) {
                    route.copy(providerUnavailable = null)
                } else route
            },
        )
        if (updated != setup) store.update { current ->
            if (current.providerAccounts[providerId] != setup.providerAccounts[providerId]) current
            else updated.copy(providerAccounts = current.providerAccounts, providerOptions = current.providerOptions,
                providerCatalogs = current.providerCatalogs, providerSignedOut = current.providerSignedOut)
        }
    }

    suspend fun refreshProvider(providerId: String): VpnProviderResult = mutex.withLock {
        val setup = store.readySetup() ?: return@withLock unreadableProviderResult()
        val provider = Providers.get(providerId)
            ?: return@withLock VpnProviderResult.Invalid("This provider isn't supported.")
        val account = setup.providerAccounts[providerId]
            ?: return@withLock VpnProviderResult.Invalid("Sign in to ${provider.name} first.")
        val refresh = try {
            Providers.withOptions({ p, k -> ProviderStore.option(setup, p, k) }) {
                provider.refresh(account, providerHttp)
            }
        } catch (e: Throwable) {
            return@withLock VpnProviderResult.Invalid(providerHttp.explainList(e, provider.name))
        }
        val updatedAccount = refresh?.account ?: account
        val countries = try {
            refresh?.countries ?: Providers.withOptions({ p, k -> ProviderStore.option(setup, p, k) }) {
                provider.countries(updatedAccount, providerHttp)
            }
        } catch (e: Throwable) {
            return@withLock VpnProviderResult.Invalid(providerHttp.explainList(e, provider.name))
        }
        val next = ProviderStore.cacheCatalog(setup, providerId, countries)
            .let { if (updatedAccount != account) it.copy(providerAccounts = it.providerAccounts + (providerId to updatedAccount)) else it }
        when (val saved = store.update { current ->
            if (current.providerAccounts[providerId] != account) current
            else ProviderStore.cacheCatalog(current, providerId, countries)
                .let { if (updatedAccount != account) it.copy(providerAccounts = it.providerAccounts + (providerId to updatedAccount)) else it }
        }) {
            is VpnStoreResult.SaveFailed -> return@withLock VpnProviderResult.SaveFailed(saved.message)
            is VpnStoreResult.Unreadable -> return@withLock VpnProviderResult.Unreadable(saved.message)
            is VpnStoreResult.Success -> Unit
        }
        clearProviderUnavailable(store.readySetup() ?: next, providerId)
        dispatchReloadLocked()
        VpnProviderResult.Success
    }

    suspend fun providerFacts(providerId: String): VpnProviderFacts = mutex.withLock {
        val setup = store.readySetup() ?: return@withLock VpnProviderFacts(providerId, error = VPN_UNREADABLE_MESSAGE)
        val provider = Providers.get(providerId)
            ?: return@withLock VpnProviderFacts(providerId, error = "This provider isn't supported.")
        val account = setup.providerAccounts[providerId]
            ?: return@withLock VpnProviderFacts(providerId, error = "Sign in to ${provider.name} first.")
        val now = System.currentTimeMillis()
        val options = runCatching {
            Providers.withOptions({ p, k -> ProviderStore.option(setup, p, k) }) {
                provider.options(account, providerHttp)
            }
        }.getOrNull().orEmpty()
        var error: String? = null
        val plan = runCatching {
            Providers.withOptions({ p, k -> ProviderStore.option(setup, p, k) }) {
                provider.plan(account, providerHttp, now)
            }
        }.onFailure { error = providerHttp.explainList(it, provider.name) }.getOrNull()
        val device = runCatching { provider.device(account, providerHttp) }.getOrNull()
        val inUse = runCatching { provider.inUse(account, providerHttp) }.getOrNull()
        val own = ProviderStore.tunnels(setup, providerId)
        val limitLine = if (inUse != null) {
            val p = runCatching { provider.limit(account) }.getOrNull()
            if (p != null) {
                val level = app.taildots.vpn.provider.Limits.effective(p, ProviderStore.option(setup, providerId, "limit"))
                app.taildots.vpn.provider.Limits.line(provider.name, level, p.unit, own, inUse)
            } else null
        } else null
        VpnProviderFacts(
            provider = providerId,
            plan = plan,
            device = device?.line ?: provider.deviceName(account),
            deviceUrl = device?.url,
            inUse = inUse,
            limitLine = limitLine,
            keySetup = ProviderStore.settingUp(providerId, now),
            quantumSafe = runCatching { provider.quantumSafe(account) }.getOrNull(),
            configFacts = runCatching { provider.facts(account) }.getOrNull(),
            options = options,
            error = error,
        )
    }

    suspend fun setProviderOption(
        providerId: String,
        key: String,
        value: String,
        confirmed: Boolean = false,
    ): VpnProviderResult = mutex.withLock {
        val setup = store.readySetup() ?: return@withLock unreadableProviderResult()
        val provider = Providers.get(providerId)
            ?: return@withLock VpnProviderResult.Invalid("This provider isn't supported.")
        if (factoryLockCheck(providerId, key, value, confirmed)) {
            return@withLock VpnProviderResult.Invalid(
                "The third-party Proton server list uses a public community list not run by Proton. Turn it on only if you accept that.",
            )
        }
        var next = ProviderStore.setOption(setup, providerId, key, value)
        if (key == app.taildots.vpn.provider.DISGUISE_OPT && value != "off" && value.isNotEmpty()) {
            val affected = next.routes.filter { it.kind == ROUTE_KIND_PROVIDER && it.provider == providerId && it.via != null }
            val usedAsEntry = next.routes.filter { r -> r.via != null && next.route(r.via)?.let { e -> e.kind == ROUTE_KIND_PROVIDER && e.provider == providerId } == true }
            if (affected.isNotEmpty() || usedAsEntry.isNotEmpty()) {
                return@withLock VpnProviderResult.Invalid("Disguise doesn't work with Via yet. Turn Disguise off or clear the Via first.")
            }
        }
        if (providerId == "proton" && key == THIRD_PARTY_OPT) {
            val account = next.providerAccounts[providerId] ?: return@withLock VpnProviderResult.Invalid("Sign in to ${provider.name} first.")
            val updated = runCatching { Proton.withCatalogue(account, value == "on") }.getOrNull()
                ?: return@withLock VpnProviderResult.Invalid("Sign in to ${provider.name} again.")
            next = next.copy(providerAccounts = next.providerAccounts + (providerId to updated))
        }
        val limit = ProviderStore.over(setup, next, setup.providerAccounts)
        if (limit != null) {
            val name = Providers.get(limit.provider)?.name ?: limit.provider
            return@withLock VpnProviderResult.Invalid(
                app.taildots.vpn.provider.Limits.line(name, limit.limit, limit.unit, limit.n - limit.others, limit.n) +
                    " Your other devices aren't counted.",
            )
        }
        return@withLock writeProviderChange(next)
    }

    private fun factoryLockCheck(providerId: String, key: String, value: String, confirmed: Boolean): Boolean =
        providerId == "proton" && key == THIRD_PARTY_OPT && value == "on" && !confirmed

    suspend fun addProviderRoute(
        rawName: String,
        providerId: String,
        location: ProviderLocation,
        protocol: String?,
        pin: ProviderServer?,
        protect: Boolean? = null,
    ): VpnRouteResult = mutex.withLock {
        val setup = store.readySetup() ?: return@withLock unreadableRouteResult()
        val provider = Providers.get(providerId)
            ?: return@withLock VpnRouteResult.Invalid("This provider isn't supported.")
        if (setup.providerAccounts[providerId] == null) {
            return@withLock VpnRouteResult.Invalid("Sign in to ${provider.name} first.")
        }
        val validation = VpnRoutes.validateName(rawName, setup)
        if (validation is VpnNameResult.Invalid) return@withLock VpnRouteResult.Invalid(validation.message)
        val name = (validation as VpnNameResult.Valid).name
        val next = ProviderStore.addRoute(setup, name, idGenerator(), providerId, location, protocol, pin, protect)
        val limit = ProviderStore.over(setup, next, setup.providerAccounts)
        if (limit != null) {
            val pname = Providers.get(limit.provider)?.name ?: limit.provider
            return@withLock VpnRouteResult.Invalid(
                "$pname allows ${app.taildots.vpn.provider.Limits.units(limit.limit, limit.unit)}. " +
                    "${limit.n}${if (limit.others > 0) " including ${limit.others} from your other apps" else ""} would be in use.",
            )
        }
        writeRouteChange(next, reload = true)
    }

    suspend fun updateProviderRoute(
        routeId: String,
        rawName: String,
        location: ProviderLocation,
        protocol: String?,
        pin: ProviderServer?,
        protect: Boolean? = null,
    ): VpnRouteResult = mutex.withLock {
        val setup = store.readySetup() ?: return@withLock unreadableRouteResult()
        val route = setup.route(routeId)?.takeIf { it.kind == ROUTE_KIND_PROVIDER }
            ?: return@withLock VpnRouteResult.Invalid("Route not found.")
        val validation = VpnRoutes.validateName(rawName, setup, exceptRouteId = routeId)
        if (validation is VpnNameResult.Invalid) return@withLock VpnRouteResult.Invalid(validation.message)
        val name = (validation as VpnNameResult.Valid).name
        val updated = route.copy(
            name = name,
            providerLocation = location,
            providerProtocol = protocol,
            providerPin = pin,
            providerProtect = protect,
            providerUnavailable = null,
        )
        val next = VpnRoutes.update(setup, updated)
        if (updated.via != null) {
            Via.viaProblem(next, updated)?.let { return@withLock VpnRouteResult.Invalid(it) }
        }
        val referencing = next.routes.filter { it.via == updated.id }
        referencing.forEach { child ->
            Via.viaProblem(next, child)?.let { return@withLock VpnRouteResult.Invalid(it) }
        }
        writeRouteChange(next, reload = true)
    }

    suspend fun signOutProvider(providerId: String): VpnProviderResult = mutex.withLock {
        val setup = store.readySetup() ?: return@withLock unreadableProviderResult()
        val provider = Providers.get(providerId)
            ?: return@withLock VpnProviderResult.Invalid("This provider isn't supported.")
        val refs = ProviderStore.references(setup, providerId)
        if (refs.isNotEmpty()) {
            return@withLock VpnProviderResult.Invalid(
                "These profiles still use ${provider.name} routes: ${refs.joinToString(", ")}. Change them first.",
            )
        }
        val account = setup.providerAccounts[providerId]
        val released = if (account == null) true else runCatching {
            Providers.withOptions({ p, k -> ProviderStore.option(setup, p, k) }) {
                provider.signOut(account, providerHttp)
            }
        }.getOrDefault(false)
        val next = ProviderStore.removeProvider(setup, providerId)
        pendingChallenges.remove(providerId)
        pendingSlots.remove(providerId)
        Providers.signedInAt.remove(providerId)
        val result = store.update { current ->
            if (current.providerAccounts[providerId] != account) current
            else ProviderStore.removeProvider(current, providerId)
        }
        return@withLock when (result) {
            is VpnStoreResult.SaveFailed -> VpnProviderResult.SaveFailed(result.message)
            is VpnStoreResult.Unreadable -> VpnProviderResult.Unreadable(result.message)
            is VpnStoreResult.Success -> {
                dispatchReloadLocked()
                if (account == providerId + ":none") VpnProviderResult.Success
                else if (!released && account != null) {
                    VpnProviderResult.SuccessWithReleaseWarning(
                        "Signed out of ${provider.name} on this phone, but ${provider.name} couldn't be reached to release this phone's device slot. If you sign in again, check your ${provider.name} devices.",
                    )
                } else VpnProviderResult.Success
            }
        }
    }

    suspend fun checkProviderRevoked(providerId: String): Boolean = mutex.withLock {
        val setup = store.readySetup() ?: return@withLock false
        val provider = Providers.get(providerId) ?: return@withLock false
        val account = setup.providerAccounts[providerId] ?: return@withLock false
        val revoked = runCatching {
            Providers.withOptions({ p, k -> ProviderStore.option(setup, p, k) }) {
                provider.revoked(account, providerHttp)
            }
        }.getOrDefault(false)
        if (!revoked) return@withLock false
        val message = "${provider.name} no longer has this phone. Sign in again."
        val next = setup.copy(
            providerAccounts = setup.providerAccounts - providerId,
            providerSignedOut = setup.providerSignedOut + (providerId to System.currentTimeMillis()),
            routes = setup.routes.map { route ->
                if (route.kind == ROUTE_KIND_PROVIDER && route.provider == providerId) {
                    route.copy(providerUnavailable = message)
                } else {
                    route
                }
            },
        )
        store.update { current -> if (current.providerAccounts[providerId] == account) next else current }
        dispatchReloadLocked()
        true
    }

    private suspend fun writeProviderChange(next: VpnSetup): VpnProviderResult {
        val result = store.update { next }
        return when (result) {
            is VpnStoreResult.SaveFailed -> VpnProviderResult.SaveFailed(result.message)
            is VpnStoreResult.Unreadable -> VpnProviderResult.Unreadable(result.message)
            is VpnStoreResult.Success -> {
                dispatchReloadLocked()
                VpnProviderResult.Success
            }
        }
    }

    private fun unreadableProviderResult(): VpnProviderResult.Unreadable {
        val state = store.state.value as? VpnStoreState.Unreadable
        return VpnProviderResult.Unreadable(state?.message ?: VPN_UNREADABLE_MESSAGE)
    }

    suspend fun validateConfigLink(rawName: String, link: String): String? = mutex.withLock {
        val setup = store.readySetup() ?: return@withLock null
        val validation = VpnRoutes.validateName(rawName, setup)
        if (validation is VpnNameResult.Invalid) return@withLock validation.message
        return@withLock try {
            val cfg = ConfigImport.parseLink(link)
            ConfigImport.outbound("check", cfg)
            null
        } catch (error: IllegalArgumentException) {
            safeMessage(error)
        } catch (error: VpnCompileException) {
            safeMessage(error)
        }
    }

    suspend fun previewConfigLink(link: String): ImportedConfig? = mutex.withLock {
        runCatching {
            val cfg = ConfigImport.parseLink(link)
            ConfigImport.outbound("check", cfg)
            cfg
        }.getOrNull()
    }

    suspend fun insecureTlsWarning(link: String): String? = mutex.withLock {
        val cfg = runCatching { ConfigImport.parseLink(link) }.getOrNull() ?: return@withLock null
        if (cfg.insecure) INSECURE_TLS_MESSAGE else null
    }

    suspend fun addConfigRoute(
        rawName: String,
        link: String,
        subscriptionId: String? = null,
        importAnyway: Boolean = false,
    ): VpnRouteResult = mutex.withLock {
        val setup = store.readySetup() ?: return@withLock unreadableRouteResult()
        val cfg = try {
            ConfigImport.parseLink(link)
        } catch (error: IllegalArgumentException) {
            return@withLock VpnRouteResult.Invalid(safeMessage(error))
        }
        try {
            ConfigImport.outbound("check", cfg)
        } catch (error: IllegalArgumentException) {
            return@withLock VpnRouteResult.Invalid(safeMessage(error))
        }
        if (cfg.insecure && !importAnyway) return@withLock VpnRouteResult.NeedsConfirmation(INSECURE_TLS_MESSAGE)
        val existing = setup.routes.firstOrNull { it.kind == ROUTE_KIND_CONFIG && it.config?.fingerprint == cfg.fingerprint }
        if (existing != null) {
            val next = VpnRoutes.update(setup, existing.copy(name = existing.name, config = cfg, configUnavailable = null))
            return@withLock writeRouteChange(next, reload = true)
        }
        val validation = VpnRoutes.validateName(rawName.ifBlank { ConfigImport.sanitizeName(cfg.remark, cfg.protocol, cfg.server) }, setup)
        if (validation is VpnNameResult.Invalid) return@withLock VpnRouteResult.Invalid(validation.message)
        val name = (validation as VpnNameResult.Valid).name
        val next = VpnRoutes.addConfig(setup, name, idGenerator(), cfg, subscriptionId)
        writeRouteChange(next, reload = true)
    }

    suspend fun replaceConfigRoute(
        routeId: String,
        link: String,
        importAnyway: Boolean = false,
    ): VpnRouteResult = mutex.withLock {
        val setup = store.readySetup() ?: return@withLock unreadableRouteResult()
        val route = setup.route(routeId)?.takeIf { it.kind == ROUTE_KIND_CONFIG }
            ?: return@withLock VpnRouteResult.Invalid("Route not found.")
        val cfg = try {
            ConfigImport.parseLink(link).also { ConfigImport.outbound("check", it) }
        } catch (error: IllegalArgumentException) {
            return@withLock VpnRouteResult.Invalid(safeMessage(error))
        }
        if (cfg.insecure && !importAnyway) return@withLock VpnRouteResult.NeedsConfirmation(INSECURE_TLS_MESSAGE)
        val next = VpnRoutes.update(
            setup,
            route.copy(config = cfg, configUnavailable = null, providerUnavailable = null),
        )
        writeRouteChange(next, reload = true)
    }

    suspend fun renameConfigRoute(routeId: String, rawName: String): VpnRouteResult = mutex.withLock {
        val setup = store.readySetup() ?: return@withLock unreadableRouteResult()
        val route = setup.route(routeId)?.takeIf { it.kind == ROUTE_KIND_CONFIG }
            ?: return@withLock VpnRouteResult.Invalid("Route not found.")
        val validation = VpnRoutes.validateName(rawName, setup, exceptRouteId = routeId)
        if (validation is VpnNameResult.Invalid) return@withLock VpnRouteResult.Invalid(validation.message)
        val name = (validation as VpnNameResult.Valid).name
        writeRouteChange(VpnRoutes.update(setup, route.copy(name = name)), reload = true)
    }

    suspend fun addSubscription(rawName: String, url: String): VpnRouteResult = mutex.withLock {
        val setup = store.readySetup() ?: return@withLock unreadableRouteResult()
        val safeUrl = try {
            app.taildots.vpn.config.Subscriptions.validateUrl(url)
        } catch (error: IllegalArgumentException) {
            return@withLock VpnRouteResult.Invalid(safeMessage(error))
        }
        val name = rawName.trim().ifEmpty { "Subscription" }.take(64)
        val existing = setup.subscriptions.firstOrNull { it.url == safeUrl }
        val source = try {
            app.taildots.vpn.config.Subscriptions.fetch(safeUrl, http = providerHttp, id = existing?.id ?: idGenerator(), name = name)
        } catch (error: IllegalArgumentException) {
            return@withLock VpnRouteResult.Invalid(safeMessage(error))
        }
        val next = if (existing != null) {
            setup.copy(subscriptions = setup.subscriptions.map { if (it.id == existing.id) app.taildots.vpn.config.Subscriptions.withFetched(existing, source) else it })
        } else {
            setup.copy(subscriptions = setup.subscriptions + source.copy(name = name))
        }
        val result = store.update { next }
        when (result) {
            is VpnStoreResult.SaveFailed -> VpnRouteResult.SaveFailed(result.message)
            is VpnStoreResult.Unreadable -> VpnRouteResult.Unreadable(result.message)
            is VpnStoreResult.Success -> {
                dispatchReloadLocked()
                VpnRouteResult.Success
            }
        }
    }

    private fun matchFor(
        oldFingerprint: String?,
        current: Map<String, app.taildots.vpn.config.SubscriptionEntry>,
        matches: Map<String, app.taildots.vpn.config.SubscriptionEntry>,
    ): app.taildots.vpn.config.SubscriptionEntry? =
        oldFingerprint?.let { current[it] ?: matches[it] }

    suspend fun refreshSubscription(subscriptionId: String, confirmInsecure: Boolean = false): VpnRouteResult = mutex.withLock {
        val setup = store.readySetup() ?: return@withLock unreadableRouteResult()
        val source = setup.subscriptions.firstOrNull { it.id == subscriptionId }
            ?: return@withLock VpnRouteResult.Invalid("Subscription not found.")
        val fetched = try {
            app.taildots.vpn.config.Subscriptions.fetch(
                source.url, source.etag to source.lastModified, providerHttp,
                id = source.id, name = source.name,
            )
        } catch (error: IllegalArgumentException) {
            val failed = source.copy(lastError = safeMessage(error))
            store.update { current -> current.copy(subscriptions = current.subscriptions.map { if (it.id == source.id) failed else it }) }
            return@withLock VpnRouteResult.Invalid(safeMessage(error))
        }
        var updated = app.taildots.vpn.config.Subscriptions.withFetched(source, fetched)
        if (updated.pendingInsecure && !confirmInsecure) {
            store.update { current -> current.copy(subscriptions = current.subscriptions.map { if (it.id == source.id) updated else it }) }
            return@withLock VpnRouteResult.NeedsConfirmation(INSECURE_TLS_MESSAGE)
        }
        if (updated.pendingInsecure && confirmInsecure) {
            val accepted = updated.copy(entries = updated.pending, pending = emptyList(), pendingInsecure = false)
            updated = accepted
        }
        val currentByFingerprint = updated.entries.associateBy { it.fingerprint }
        val matches = Subscriptions.matched(source, updated.copy(entries = if (updated.pending.isNotEmpty()) updated.pending else updated.entries))
        val routes = setup.routes.mapNotNull { route ->
            if (route.kind != ROUTE_KIND_CONFIG || route.subscriptionId != source.id) route
            else {
                val old = route.config?.fingerprint
                val match = matchFor(old, currentByFingerprint, matches)
                when {
                    match == null -> route.copy(configUnavailable = "No longer in this subscription.")
                    match.config.insecure && route.config?.insecure != true && !confirmInsecure ->
                        route.copy(configUnavailable = "Config update needs insecure-TLS confirmation.")
                    else -> route.copy(config = match.config, configUnavailable = null)
                }
            }
        }
        val next = setup.copy(
            subscriptions = setup.subscriptions.map { if (it.id == source.id) updated else it },
            routes = routes,
        )
        writeRouteChange(next, reload = true)
    }

    suspend fun removeSubscription(subscriptionId: String): VpnRouteResult = mutex.withLock {
        val setup = store.readySetup() ?: return@withLock unreadableRouteResult()
        val source = setup.subscriptions.firstOrNull { it.id == subscriptionId }
            ?: return@withLock VpnRouteResult.Invalid("Subscription not found.")
        val routeIds = setup.routes.filter { it.subscriptionId == subscriptionId }.map { it.id }.toSet()
        val refs = routeIds.flatMap { VpnRoutes.referencingProfiles(setup, it) + "route:${setup.route(it)?.name ?: it}" }
            .filter { it.startsWith("Default") || it.contains("route:") }
        val profileRefs = routeIds.flatMap { VpnRoutes.referencingProfiles(setup, it) }
        if (profileRefs.isNotEmpty()) {
            return@withLock VpnRouteResult.Invalid(
                "These routes are still used: ${profileRefs.distinct().joinToString(", ")}. Change those profiles first.",
            )
        }
        val next = setup.copy(
            subscriptions = setup.subscriptions.filterNot { it.id == subscriptionId },
            routes = setup.routes.filterNot { it.subscriptionId == subscriptionId },
        )
        writeRouteChange(next, reload = true)
    }

    suspend fun addSubscriptionEntries(
        subscriptionId: String,
        fingerprints: Set<String>,
        importInsecureAnyway: Boolean = false,
    ): VpnRouteResult = mutex.withLock {
        val setup = store.readySetup() ?: return@withLock unreadableRouteResult()
        val source = setup.subscriptions.firstOrNull { it.id == subscriptionId }
            ?: return@withLock VpnRouteResult.Invalid("Subscription not found.")
        if (fingerprints.isEmpty()) return@withLock VpnRouteResult.Invalid("Select at least one server.")
        val selected = source.entries.filter { it.fingerprint in fingerprints }
        val pendingSelected = source.pending.filter { it.fingerprint in fingerprints }
        val chosen = (selected + pendingSelected).distinctBy { it.fingerprint }
        if (chosen.any { it.config.insecure } && !importInsecureAnyway) {
            return@withLock VpnRouteResult.NeedsConfirmation(INSECURE_TLS_MESSAGE)
        }
        if (chosen.isEmpty()) return@withLock VpnRouteResult.Invalid("Select at least one server.")
        var next = setup
        for (entry in chosen) {
            if (next.routes.any { it.kind == ROUTE_KIND_CONFIG && it.config?.fingerprint == entry.fingerprint }) continue
            val baseName = ConfigImport.sanitizeName(entry.label, entry.config.protocol, entry.config.server)
            var candidate = VpnRoutes.truncateName(baseName, 24).ifBlank { VpnRoutes.truncateName("${entry.config.protocol} · ${entry.config.server}", 24) }
            var suffix = 2
            while (next.routes.any { it.name.equals(candidate, true) }) {
                val tail = " $suffix"
                candidate = VpnRoutes.truncateName(baseName, 24 - tail.length) + tail
                suffix++
            }
            next = VpnRoutes.addConfig(next, candidate, idGenerator(), entry.config, subscriptionId)
        }
        writeRouteChange(next, reload = true)
    }

    suspend fun setBlockLan(enabled: Boolean): VpnAppResult = mutex.withLock {
        val setup = store.readySetup() ?: return@withLock unreadableAppResult()
        val active = setup.activeProfile ?: return@withLock VpnAppResult.Unreadable(VPN_UNREADABLE_MESSAGE)
        if (active.blockLan == enabled) return@withLock VpnAppResult.Success
        val next = VpnSetup(
            version = setup.version,
            routes = setup.routes,
            profiles = setup.profiles.map { if (it.id == active.id) it.copy(blockLan = enabled) else it },
            activeProfileId = setup.activeProfileId,
            providerAccounts = setup.providerAccounts,
            providerOptions = setup.providerOptions,
            providerCatalogs = setup.providerCatalogs,
            providerSignedOut = setup.providerSignedOut,
            subscriptions = setup.subscriptions,
        )
        writeAppChange(next)
    }

    suspend fun setSiteRule(rawName: String, target: String, confirmShared: Boolean = false): VpnRouteResult = mutex.withLock {
        val setup = store.readySetup() ?: return@withLock unreadableRouteResult()
        val error = Sites.refusal(rawName)?.let { refusal ->
            if (refusal.contains("shared ending")) {
                if (!confirmShared) return@withLock VpnRouteResult.NeedsConfirmation(refusal)
                null
            } else refusal
        }
        if (error != null) return@withLock VpnRouteResult.Invalid(error)
        val key = Sites.clean(rawName) ?: return@withLock VpnRouteResult.Invalid("That isn't a website address. Try one like example.com")
        if (target != DIRECT && target != BLOCK) {
            val route = setup.route(target)?.takeIf { it.kind != ROUTE_KIND_SOCKS5 }
                ?: return@withLock VpnRouteResult.Invalid("That route can't be used for website rules.")
            if (route.kind == ROUTE_KIND_SOCKS5) return@withLock VpnRouteResult.Invalid("Phone proxy routes can't be used for website rules.")
        }
        val active = setup.activeProfile ?: return@withLock VpnRouteResult.Unreadable(VPN_UNREADABLE_MESSAGE)
        if (key !in active.sites && active.sites.size >= Sites.MAX) {
            return@withLock VpnRouteResult.Invalid("You can keep up to ${Sites.MAX_TEXT} websites in a profile.")
        }
        val nextProfile = Sites.withRule(active, key, target)
        writeSiteChange(setup.copy(profiles = setup.profiles.map { if (it.id == active.id) nextProfile else it }))
    }

    suspend fun removeSiteRule(key: String): VpnRouteResult = mutex.withLock {
        val setup = store.readySetup() ?: return@withLock unreadableRouteResult()
        val active = setup.activeProfile ?: return@withLock VpnRouteResult.Unreadable(VPN_UNREADABLE_MESSAGE)
        if (key !in active.sites) return@withLock VpnRouteResult.Success
        val nextProfile = Sites.removeRule(active, key)
        writeSiteChange(setup.copy(profiles = setup.profiles.map { if (it.id == active.id) nextProfile else it }))
    }

    suspend fun importWebsiteBlocklist(text: String): VpnRouteResult = mutex.withLock {
        val setup = store.readySetup() ?: return@withLock unreadableRouteResult()
        val active = setup.activeProfile ?: return@withLock VpnRouteResult.Unreadable(VPN_UNREADABLE_MESSAGE)
        val preview = runCatching { Sites.importPreview(text, active.sites) }.getOrNull()
            ?: return@withLock VpnRouteResult.Invalid("That list is too large to import.")
        val additions = preview.names + preview.changed
        if (additions.isEmpty()) return@withLock VpnRouteResult.Invalid("No new websites were found to block.")
        if (active.sites.size - preview.changed.count { active.sites[it] == BLOCK } + additions.size > Sites.MAX) {
            return@withLock VpnRouteResult.Invalid("You can keep up to ${Sites.MAX_TEXT} websites in a profile.")
        }
        val updated = active.copy(sites = active.sites + additions.associateWith { BLOCK })
        writeSiteChange(setup.copy(profiles = setup.profiles.map { if (it.id == active.id) updated else it }))
    }

    suspend fun undoWebsiteBlocklist(keys: Set<String>): VpnRouteResult = mutex.withLock {
        val setup = store.readySetup() ?: return@withLock unreadableRouteResult()
        val active = setup.activeProfile ?: return@withLock VpnRouteResult.Unreadable(VPN_UNREADABLE_MESSAGE)
        val revert = keys.filter { active.sites[it] == BLOCK }.toSet()
        if (revert.isEmpty()) return@withLock VpnRouteResult.Invalid("That change can no longer be undone.")
        val updated = active.copy(sites = active.sites - revert)
        writeSiteChange(setup.copy(profiles = setup.profiles.map { if (it.id == active.id) updated else it }))
    }

    suspend fun setFilter(filter: VpnFilter): VpnRouteResult = mutex.withLock {
        val setup = store.readySetup() ?: return@withLock unreadableRouteResult()
        val error = filterProblem(filter)
        if (error != null) return@withLock VpnRouteResult.Invalid(error)
        writeLiveRouteChange(setup, setup.copy(filter = filter), "DNS filter")
    }

    suspend fun setFilterSelection(id: String?, value: String = ""): VpnRouteResult = mutex.withLock {
        val setup = store.readySetup() ?: return@withLock unreadableRouteResult()
        if (id == "nextdns" && !Filters.validNextDns(value)) {
            return@withLock VpnRouteResult.Invalid("Enter a NextDNS profile ID of 1 to 32 letters or digits.")
        }
        if (id == Filters.OWN && Filters.own(value) == null) {
            return@withLock VpnRouteResult.Invalid("Enter an https:// or tls:// server or a plain IPv4 address.")
        }
        if (id != null && id != Filters.OWN && id != "nextdns" && Filters.get(id) == null) {
            return@withLock VpnRouteResult.Invalid("Choose a DNS filter from the list.")
        }
        val next = setup.filter.chosen(id, value)
        val error = filterProblem(next)
        if (error != null) return@withLock VpnRouteResult.Invalid(error)
        writeLiveRouteChange(setup, setup.copy(filter = next), "DNS filter")
    }

    private fun filterProblem(filter: VpnFilter): String? = when {
        filter.id == null -> null
        filter.id == "nextdns" && !Filters.validNextDns(filter.value) ->
            "Enter a NextDNS profile ID of 1 to 32 letters or digits."
        filter.id == Filters.OWN && Filters.own(filter.value) == null ->
            "Enter an https:// or tls:// server or a plain IPv4 address."
        filter.id != Filters.OWN && filter.id != "nextdns" && Filters.get(filter.id) == null ->
            "Choose a DNS filter from the list."
        else -> null
    }

    suspend fun setFilterRoutes(enabled: Boolean): VpnRouteResult = setFilterFlag { it.copy(routes = enabled) }

    suspend fun setFilterDirect(enabled: Boolean): VpnRouteResult = setFilterFlag { it.copy(direct = enabled) }

    suspend fun setFilterDirectApps(through: Boolean): VpnRouteResult = setFilterFlag { it.copy(directApps = through) }

    suspend fun setFilterAppOverride(packageName: String, through: Boolean?): VpnRouteResult = setFilterFlag { filter ->
        val pkg = packageName.trim()
        if (pkg.isEmpty()) return@setFilterFlag filter
        val apps = filter.apps.toMutableMap()
        if (through == null) apps.remove(pkg) else apps[pkg] = through
        filter.copy(apps = apps)
    }

    private suspend fun setFilterFlag(transform: (VpnFilter) -> VpnFilter): VpnRouteResult = mutex.withLock {
        val setup = store.readySetup() ?: return@withLock unreadableRouteResult()
        val next = transform(setup.filter)
        val error = filterProblem(next)
        if (error != null) return@withLock VpnRouteResult.Invalid(error)
        if (next == setup.filter) return@withLock VpnRouteResult.Success
        writeLiveRouteChange(setup, setup.copy(filter = next), "DNS filter")
    }

    suspend fun filterDraftStatus(): Pair<String, String?> {
        val setup = store.readySetup() ?: return "VPN settings can't be read." to null
        val filter = setup.filter
        val server = filter.server()
        return when {
            filter.id == null -> "Each provider's own blocking" to null
            server == null -> "not applied" to null
            !filter.appliedFor(setup.activeProfile?.defaultRouteId, setup.activeProfile?.apps.orEmpty()) -> "not applied" to null
            else -> {
                val active = setup.activeProfile
                val assigned = active?.apps.orEmpty()
                val directPkgs = assigned.filterValues { it == DIRECT }.keys
                val scopes = buildList {
                    if (filter.routes) add("VPN routes")
                    if (filter.direct && active?.defaultRouteId == DIRECT) add("Direct default")
                    if (filter.directApps && directPkgs.isNotEmpty() || filter.apps.any { (pkg, on) -> on && pkg in directPkgs }) add("Direct apps")
                }.joinToString(" and ")
                "${server.name} · $scopes" to null
            }
        }
    }

    suspend fun setDnsRule(
        rawName: String,
        server: String,
        viaRouteId: String,
        originalName: String? = null,
        tailnetStatus: app.taildots.core.TailnetStatus? = null,
    ): VpnRouteResult = mutex.withLock {
        val setup = store.readySetup() ?: return@withLock unreadableRouteResult()
        val canonical = DnsRules.canonical(rawName)
            ?: return@withLock VpnRouteResult.Invalid("Enter a valid name ending, such as lan or home.arpa.")
        val status = tailnetStatus ?: validationTailnetStatus()
        val rule = DnsRule(canonical, server.trim(), viaRouteId)
        val validation = DnsRules.validate(rule, setup, originalName, status)
        if (validation != null) return@withLock VpnRouteResult.Invalid(validation)
        if (originalName != null && setup.dnsRules.none { it.names == originalName } && setup.dnsRules.size >= DnsRules.MAX) {
            return@withLock VpnRouteResult.Invalid("You can keep up to ${DnsRules.MAX} local names.")
        }
        val next = DnsRules.withRule(setup, rule, originalName)
        writeLiveRouteChange(setup, next, "Local-name rule for $canonical")
    }

    suspend fun localNameStatus(
        rawName: String,
        server: String,
        viaRouteId: String,
        originalName: String? = null,
        tailnetStatus: app.taildots.core.TailnetStatus? = null,
    ): String? {
        val setup = store.readySetup() ?: return "VPN settings can't be read."
        val canonical = DnsRules.canonical(rawName) ?: return "Enter a valid name ending, such as lan or home.arpa."
        val status = tailnetStatus ?: validationTailnetStatus()
        return DnsRules.validate(DnsRule(canonical, server.trim(), viaRouteId), setup, originalName, status)
    }

    suspend fun localNameDeleteNote(name: String, tailnetStatus: app.taildots.core.TailnetStatus? = null): String? {
        val setup = store.readySetup() ?: return null
        val rule = setup.dnsRules.firstOrNull { it.names == name } ?: return null
        val status = tailnetStatus ?: validationTailnetStatus()
        return DnsRules.deleteTakeoverNote(rule, setup, status?.isRunning == true, status)
    }

    suspend fun removeDnsRule(name: String): VpnRouteResult = mutex.withLock {
        val setup = store.readySetup() ?: return@withLock unreadableRouteResult()
        if (setup.dnsRules.none { it.names == name }) return@withLock VpnRouteResult.Success
        writeLiveRouteChange(setup, DnsRules.removeRule(setup, name), "Local-name rule for $name")
    }

    suspend fun setTailnetDns(enabled: Boolean): VpnRouteResult = mutex.withLock {
        val setup = store.readySetup() ?: return@withLock unreadableRouteResult()
        if (setup.tailnetDnsToggle == enabled) return@withLock VpnRouteResult.Success
        writeLiveRouteChange(setup, setup.copy(tailnetDnsToggle = enabled), "Tailnet DNS rules")
    }

    suspend fun refreshTailnetDns(config: String?, status: String, live: Boolean, lost: Boolean = false): VpnRouteResult = mutex.withLock {
        val setup = store.readySetup() ?: return@withLock unreadableRouteResult()
        val parsed = TsDns.parse(config)
        val control = runCatching { tailscale?.status()?.controlUrl }.getOrNull() ?: validationTailnetStatus()?.controlUrl
        val next = TsDns.publish(setup, parsed, status, live, lost, control)
        if (next == setup) return@withLock VpnRouteResult.Success
        writeLiveRouteChange(setup, next, "Tailnet DNS rules")
    }

    suspend fun storeTailnetDns(copy: TailnetDns): VpnRouteResult = mutex.withLock {
        val setup = store.readySetup() ?: return@withLock unreadableRouteResult()
        writeRouteChange(setup.copy(tailnetDnsCopy = copy), reload = true)
    }

    suspend fun discardStaleTailnetDns(controlUrl: String): VpnRouteResult = mutex.withLock {
        val setup = store.readySetup() ?: return@withLock unreadableRouteResult()
        val existing = setup.tailnetDnsCopy ?: return@withLock VpnRouteResult.Success
        if (existing.controlUrl == controlUrl) return@withLock VpnRouteResult.Success
        writeRouteChange(setup.copy(tailnetDnsCopy = null), reload = true)
    }

    suspend fun setRouteVia(routeId: String, viaId: String?, viaNative: Boolean = false): VpnRouteResult = mutex.withLock {
        val setup = store.readySetup() ?: return@withLock unreadableRouteResult()
        val route = setup.route(routeId) ?: return@withLock VpnRouteResult.Invalid("Route not found.")
        if (viaId != null) {
            val referencing = setup.routes.filter { it.id != route.id && it.via == route.id }
            if (referencing.isNotEmpty()) return@withLock VpnRouteResult.Invalid("Other routes use ${route.name} as their Via entry.")
        }
        val updated = route.copy(via = viaId, viaNative = viaId != null && viaNative)
        val problem = Via.viaProblem(setup, updated)
        if (problem != null) return@withLock VpnRouteResult.Invalid(problem)
        if (updated == route) return@withLock VpnRouteResult.Success
        writeLiveRouteChange(setup, VpnRoutes.update(setup, updated), "Via for ${route.name}")
    }

    suspend fun setNetworkRule(kind: String, profileId: String?): VpnRouteResult = mutex.withLock {
        val setup = store.readySetup() ?: return@withLock unreadableRouteResult()
        val next = try {
            NetworkProfiles.setKindRule(setup, kind, profileId)
        } catch (e: IllegalArgumentException) {
            return@withLock VpnRouteResult.Invalid(e.message ?: "Choose another profile.")
        }
        writeRouteChange(next, reload = false).also { result ->
            if (result is VpnRouteResult.Success) AutoSwitch.ruleEdited(kind)
        }
    }

    suspend fun setWifiRule(name: String, profileId: String?): VpnRouteResult = mutex.withLock {
        val setup = store.readySetup() ?: return@withLock unreadableRouteResult()
        val next = try {
            NetworkProfiles.setWifiRule(setup, name, profileId)
        } catch (e: IllegalArgumentException) {
            return@withLock VpnRouteResult.Invalid(e.message ?: "Choose another profile.")
        }
        writeRouteChange(next, reload = false).also { result ->
            if (result is VpnRouteResult.Success) AutoSwitch.wifiRuleEdited(name)
        }
    }

    suspend fun setPerWifi(enabled: Boolean): VpnRouteResult = mutex.withLock {
        val setup = store.readySetup() ?: return@withLock unreadableRouteResult()
        val next = NetworkProfiles.setPerWifi(setup, enabled)
        writeRouteChange(next, reload = false).also { result ->
            if (result is VpnRouteResult.Success) {
                AutoSwitch.perWifiTurned(setup.onWifi.keys)
            }
        }
    }

    suspend fun autoSwitchProfile(profileId: String): VpnProfileResult = mutex.withLock {
        val setup = store.readySetup() ?: return@withLock unreadableProfileResult()
        NetworkProfiles.validateRuleTarget(setup, profileId)?.let { return@withLock VpnProfileResult.Invalid(it) }
        val active = setup.activeProfile ?: return@withLock unreadableProfileResult()
        if (active.id == profileId) return@withLock VpnProfileResult.Success
        writeProfileChange(VpnProfiles.select(setup, profileId), reload = true)
    }

    suspend fun autoSwitchToProfile(profileId: String, guard: () -> Boolean): AutoSwitchOutcome = mutex.withLock {
        val setup = store.readySetup() ?: return@withLock AutoSwitchOutcome.Failed(VPN_UNREADABLE_MESSAGE)
        val target = setup.profiles.firstOrNull { it.id == profileId }
            ?: return@withLock AutoSwitchOutcome.Blocked("the profile is gone.")
        if (!NetworkProfiles.isReady(target)) {
            return@withLock AutoSwitchOutcome.Blocked("this profile needs a default route first.")
        }
        if (setup.activeProfileId == profileId) return@withLock AutoSwitchOutcome.Success
        if (!guard()) return@withLock AutoSwitchOutcome.Cancelled
        if (AutoSwitch.providerOverTarget(setup, target)) {
            return@withLock AutoSwitchOutcome.Blocked("it needs more connections than a provider allows.")
        }
        val next = VpnProfiles.select(setup, profileId)
        var saved = false
        val result = store.update { current ->
            if (current.activeProfileId != setup.activeProfileId || !guard()) current
            else {
                saved = true
                next
            }
        }
        when (result) {
            is VpnStoreResult.SaveFailed -> return@withLock AutoSwitchOutcome.Failed(result.message)
            is VpnStoreResult.Unreadable -> return@withLock AutoSwitchOutcome.Failed(result.message)
            is VpnStoreResult.Success -> Unit
        }
        if (!saved) return@withLock AutoSwitchOutcome.Cancelled
        val phase = stateStore.state.value.phase
        if (phase != VpnPhase.On && phase != VpnPhase.Blocked && phase != VpnPhase.Connecting) {
            return@withLock AutoSwitchOutcome.Success
        }
        if (!dispatchLocked(VpnAction.Reload)) {
            return@withLock AutoSwitchOutcome.Failed("Couldn't reach the VPN service.")
        }
        val deadline = System.currentTimeMillis() + APP_RELOAD_WAIT_MS
        while (stateStore.state.value.applying && System.currentTimeMillis() < deadline) {
            delay(APP_RELOAD_POLL_MS)
        }
        val state = stateStore.state.value
        val activeNow = store.readySetup()?.activeProfileId
        return@withLock when {
            state.phase == VpnPhase.Blocked -> AutoSwitchOutcome.Failed(
                state.detail ?: state.error ?: "The VPN couldn't apply it.",
                blockedAll = true,
            )
            activeNow != profileId -> {
                if (!guard()) AutoSwitchOutcome.Cancelled
                else AutoSwitchOutcome.Failed(state.error ?: state.detail ?: "Your current profile is still in use.")
            }
            state.phase == VpnPhase.On && state.error != null -> AutoSwitchOutcome.Failed(state.error!!)
            else -> AutoSwitchOutcome.Success
        }
    }

    suspend fun restoreBackup(
        content: Backup.BackupContent,
        keepCurrentProfile: Boolean = false,
        expectedSetup: VpnSetup? = null,
    ): VpnRouteResult = mutex.withLock {
        val setup = store.readySetup() ?: return@withLock unreadableRouteResult()
        val validation = Backup.validate(content)
        if (validation != null) return@withLock VpnRouteResult.Invalid(validation)
        val keepPlan = if (keepCurrentProfile) {
            Backup.keepCurrentSetup(content, setup).also { plan ->
                if (!plan.available) {
                    return@withLock VpnRouteResult.Invalid(plan.reason ?: "The current setup can't be kept.")
                }
            }
        } else null
        val finalSetup = keepPlan?.setup ?: Backup.toSetup(content, setup)
        val previous = setup
        if (expectedSetup != null && previous != expectedSetup) {
            return@withLock VpnRouteResult.Invalid("The setup changed while the restore was open. Review the updated preview and try again.")
        }
        var saved = false
        val result = store.update { current ->
            if (current != previous) current
            else {
                saved = true
                finalSetup
            }
        }
        return@withLock when (result) {
            is VpnStoreResult.SaveFailed -> VpnRouteResult.SaveFailed(result.message)
            is VpnStoreResult.Unreadable -> VpnRouteResult.Unreadable(result.message)
            is VpnStoreResult.Success -> {
                if (!saved) return@withLock VpnRouteResult.Invalid("The setup changed while the restore was open. Review the updated preview and try again.")
                AutoSwitch.markRestored()
                AutoSwitch.replaced()
                val phase = stateStore.state.value.phase
                if (phase == VpnPhase.On || phase == VpnPhase.Blocked || phase == VpnPhase.Connecting) {
                    val applied = dispatchAppReloadLocked(finalSetup)
                    val failure = applied.liveFailure
                    if (failure != null) {
                        val now = store.readySetup()
                        if (now == finalSetup) {
                            val rolledBack = store.update { current -> if (current == finalSetup) previous else current }
                            if (rolledBack is VpnStoreResult.SaveFailed || rolledBack is VpnStoreResult.Unreadable) {
                                return@withLock VpnRouteResult.Invalid("The backup couldn't be applied: $failure. The previous setup couldn't be saved back.")
                            }
                        }
                        return@withLock VpnRouteResult.Invalid("The backup couldn't be applied: $failure")
                    }
                }
                VpnRouteResult.Success
            }
        }
    }

    private fun safeMessage(error: Throwable): String {
        val message = error.message?.trim().orEmpty()
        if (message.isEmpty() || message.length > 240) return "Check its settings."
        if (message.any { it == '\n' || it == '\r' || it.isISOControl() }) return "Check its settings."
        return message
    }

    suspend fun setDefaultRoute(routeId: String): VpnRouteResult = mutex.withLock {
        val setup = store.readySetup() ?: return@withLock unreadableRouteResult()
        val active = setup.activeProfile ?: return@withLock VpnRouteResult.Unreadable(VPN_UNREADABLE_MESSAGE)
        if (routeId == DIRECT) {
            if (active.defaultRouteId == DIRECT) return@withLock VpnRouteResult.Success
            val next = VpnRoutes.setDefault(setup, DIRECT)
            return@withLock writeRouteChange(next, reload = true)
        }
        val route = setup.route(routeId) ?: return@withLock VpnRouteResult.Invalid("Route not found.")
        if (active.defaultRouteId == route.id) return@withLock VpnRouteResult.Success
        if (route.kind == ROUTE_KIND_SOCKS5 && (consent.lockdown() || stateStore.state.value.lockdown)) {
            return@withLock VpnRouteResult.Invalid(
                "Block connections without VPN prevents the companion app from staying online. Turn it off before using a phone proxy as default.",
            )
        }
        val next = VpnRoutes.setDefault(setup, route.id)
        writeRouteChange(next, reload = true)
    }

    suspend fun updateTailnetRoute(routeId: String, rawName: String): VpnRouteResult = mutex.withLock {
        val setup = store.readySetup() ?: return@withLock unreadableRouteResult()
        val route = setup.route(routeId) ?: return@withLock VpnRouteResult.Invalid("Route not found.")
        val validation = VpnRoutes.validateName(rawName, setup, exceptRouteId = routeId)
        if (validation is VpnNameResult.Invalid) return@withLock VpnRouteResult.Invalid(validation.message)
        val name = (validation as VpnNameResult.Valid).name
        writeRouteChange(VpnRoutes.update(setup, route.copy(name = name)), reload = true)
    }

    suspend fun updateExitRoute(routeId: String, rawName: String): VpnRouteResult = mutex.withLock {
        val setup = store.readySetup() ?: return@withLock unreadableRouteResult()
        val route = setup.route(routeId)?.takeIf { it.kind == ROUTE_KIND_TAILSCALE_EXIT }
            ?: return@withLock VpnRouteResult.Invalid("Route not found.")
        val validation = VpnRoutes.validateName(rawName, setup, exceptRouteId = routeId)
        if (validation is VpnNameResult.Invalid) return@withLock VpnRouteResult.Invalid(validation.message)
        val name = (validation as VpnNameResult.Valid).name
        writeRouteChange(VpnRoutes.update(setup, route.copy(name = name)), reload = true)
    }

    suspend fun updateWireGuardRoute(routeId: String, rawName: String, config: String): VpnRouteResult = mutex.withLock {
        val setup = store.readySetup() ?: return@withLock unreadableRouteResult()
        val route = setup.route(routeId)?.takeIf { it.kind == ROUTE_KIND_WIREGUARD }
            ?: return@withLock VpnRouteResult.Invalid("Route not found.")
        val validation = VpnRoutes.validateName(rawName, setup, exceptRouteId = routeId)
        if (validation is VpnNameResult.Invalid) return@withLock VpnRouteResult.Invalid(validation.message)
        val name = (validation as VpnNameResult.Valid).name
        val peer = try {
            WgConf.parse(config, name).also { WgConf.requireFullTunnel(it) }
        } catch (error: VpnCompileException) {
            return@withLock VpnRouteResult.Invalid(safeMessage(error))
        } catch (error: IllegalArgumentException) {
            return@withLock VpnRouteResult.Invalid(safeMessage(error))
        }
        val next = VpnRoutes.update(setup, route.copy(name = name, wg = peer))
        val updated = next.route(routeId) ?: route
        if (updated.via != null) Via.viaProblem(next, updated)?.let { return@withLock VpnRouteResult.Invalid(it) }
        next.routes.filter { it.via == routeId }.forEach { child -> Via.viaProblem(next, child)?.let { return@withLock VpnRouteResult.Invalid(it) } }
        writeRouteChange(next, reload = true)
    }

    suspend fun updateOpenVpnRoute(
        routeId: String,
        rawName: String,
        config: String,
        username: String,
        password: String,
        importAnyway: Boolean = false,
    ): VpnRouteResult = mutex.withLock {
        val setup = store.readySetup() ?: return@withLock unreadableRouteResult()
        val route = setup.route(routeId)?.takeIf { it.kind == ROUTE_KIND_OPENVPN }
            ?: return@withLock VpnRouteResult.Invalid("Route not found.")
        val validation = VpnRoutes.validateName(rawName, setup, exceptRouteId = routeId)
        if (validation is VpnNameResult.Invalid) return@withLock VpnRouteResult.Invalid(validation.message)
        val name = (validation as VpnNameResult.Valid).name
        val profile = try {
            Manual.parseOvpn(config, name, username, password)
        } catch (error: IllegalArgumentException) {
            return@withLock VpnRouteResult.Invalid(safeMessage(error))
        } catch (error: VpnCompileException) {
            return@withLock VpnRouteResult.Invalid(safeMessage(error))
        }
        val weak = Manual.weakness(profile)
        if (weak != null && !importAnyway) {
            return@withLock VpnRouteResult.NeedsConfirmation(weak)
        }
        writeRouteChange(VpnRoutes.update(setup, route.copy(name = name, ovpn = profile)), reload = true)
    }

    suspend fun validateOpenVpnEdit(
        routeId: String,
        rawName: String,
        config: String,
        username: String,
        password: String,
    ): String? = mutex.withLock {
        val setup = store.readySetup() ?: return@withLock null
        val validation = VpnRoutes.validateName(rawName, setup, exceptRouteId = routeId)
        if (validation is VpnNameResult.Invalid) return@withLock validation.message
        return@withLock try {
            Manual.parseOvpn(config, (validation as VpnNameResult.Valid).name, username, password)
            null
        } catch (error: IllegalArgumentException) {
            safeMessage(error)
        }
    }

    suspend fun updateShadowsocksRoute(
        routeId: String,
        rawName: String,
        link: String,
        manual: SsProfile? = null,
        importAnyway: Boolean = false,
    ): VpnRouteResult = mutex.withLock {
        val setup = store.readySetup() ?: return@withLock unreadableRouteResult()
        val route = setup.route(routeId)?.takeIf { it.kind == ROUTE_KIND_SHADOWSOCKS }
            ?: return@withLock VpnRouteResult.Invalid("Route not found.")
        val validation = VpnRoutes.validateName(rawName, setup, exceptRouteId = routeId)
        if (validation is VpnNameResult.Invalid) return@withLock VpnRouteResult.Invalid(validation.message)
        val name = (validation as VpnNameResult.Valid).name
        val profile = try {
            val parsed = if (manual != null) Manual.checkedSs(manual.copy(name = name)) else Manual.parseSs(link, name)
            Manual.checkedSs(parsed.copy(name = name))
        } catch (error: IllegalArgumentException) {
            return@withLock VpnRouteResult.Invalid(safeMessage(error))
        }
        val weak = Manual.weakness(profile)
        if (weak != null && !importAnyway) {
            return@withLock VpnRouteResult.NeedsConfirmation(weak)
        }
        writeRouteChange(VpnRoutes.update(setup, route.copy(name = name, ss = profile)), reload = true)
    }

    suspend fun validateShadowsocksLinkEdit(routeId: String, rawName: String, link: String): String? = mutex.withLock {
        val setup = store.readySetup() ?: return@withLock null
        val validation = VpnRoutes.validateName(rawName, setup, exceptRouteId = routeId)
        if (validation is VpnNameResult.Invalid) return@withLock validation.message
        return@withLock try {
            Manual.checkedSs(Manual.parseSs(link, (validation as VpnNameResult.Valid).name))
            null
        } catch (error: IllegalArgumentException) {
            safeMessage(error)
        }
    }

    suspend fun validateShadowsocksManualEdit(routeId: String, rawName: String, profile: SsProfile): String? = mutex.withLock {
        val setup = store.readySetup() ?: return@withLock null
        val validation = VpnRoutes.validateName(rawName, setup, exceptRouteId = routeId)
        if (validation is VpnNameResult.Invalid) return@withLock validation.message
        return@withLock try {
            Manual.checkedSs(profile.copy(name = (validation as VpnNameResult.Valid).name))
            null
        } catch (error: IllegalArgumentException) {
            safeMessage(error)
        }
    }

    suspend fun updateSocks5Route(
        routeId: String,
        rawName: String,
        packageName: String,
        port: Int,
        username: String,
        password: String,
        allowUdp: Boolean,
    ): VpnRouteResult = mutex.withLock {
        val setup = store.readySetup() ?: return@withLock unreadableRouteResult()
        val route = setup.route(routeId)?.takeIf { it.kind == ROUTE_KIND_SOCKS5 }
            ?: return@withLock VpnRouteResult.Invalid("Route not found.")
        val validation = VpnRoutes.validateName(rawName, setup, exceptRouteId = routeId)
        if (validation is VpnNameResult.Invalid) return@withLock VpnRouteResult.Invalid(validation.message)
        val name = (validation as VpnNameResult.Valid).name
        val gateway = companion
            ?: return@withLock VpnRouteResult.Invalid("Phone proxy checks are unavailable.")
        if (consent.lockdown() || stateStore.state.value.lockdown) {
            return@withLock VpnRouteResult.Invalid(
                "Block connections without VPN prevents the companion app from staying online. Turn it off before editing a phone proxy route.",
            )
        }
        val pkg = packageName.trim()
        if (pkg == selfPackage) return@withLock VpnRouteResult.Invalid("The proxy app can't be taildots itself.")
        if (!runCatching { gateway.isInstalled(pkg) }.getOrDefault(false)) {
            return@withLock VpnRouteResult.Invalid("The proxy app isn't installed.")
        }
        val identity = runCatching { gateway.identity(pkg) }.getOrNull()
            ?: return@withLock VpnRouteResult.Invalid("The proxy app has no verifiable signing identity.")
        val uid = runCatching { gateway.uid(pkg) }.getOrNull()
            ?: return@withLock VpnRouteResult.Invalid("The proxy app's user ID couldn't be verified.")
        val owners = runCatching { gateway.packagesForUid(uid) }.getOrDefault(emptyList()).distinct()
        if (owners.size != 1 || owners.singleOrNull() != pkg) {
            return@withLock VpnRouteResult.Invalid("The proxy app shares its user ID with another app.")
        }
        val profile = try {
            Socks5Profile(
                name = name,
                port = port,
                packageName = pkg,
                identity = identity.current,
                username = username,
                password = password,
                allowUdp = allowUdp,
            ).checked()
        } catch (error: IllegalArgumentException) {
            return@withLock VpnRouteResult.Invalid(safeMessage(error))
        }
        val problem = runCatching { gateway.problem(profile, selfPackage) }.getOrNull()
        if (problem != null) return@withLock VpnRouteResult.Invalid(problem)
        writeRouteChange(VpnRoutes.update(setup, route.copy(name = name, socks5 = profile)), reload = true)
    }

    suspend fun removeRoute(routeId: String): VpnRouteResult = mutex.withLock {
        val setup = store.readySetup() ?: return@withLock unreadableRouteResult()
        val route = setup.route(routeId) ?: return@withLock VpnRouteResult.Invalid("Route not found.")
        val viaRefs = VpnRoutes.referencingVia(setup, route.id)
        if (viaRefs.isNotEmpty()) {
            return@withLock VpnRouteResult.Invalid(
                "This route is used as a Via entry by ${viaRefs.joinToString(", ")}. Change those routes first.",
            )
        }
        val dnsRefs = DnsRules.referencingRoutes(setup, route.id)
        if (dnsRefs.isNotEmpty()) {
            return@withLock VpnRouteResult.Invalid(
                "This route is used by local-name rules: ${dnsRefs.joinToString(", ")}. Change those rules first.",
            )
        }
        val referencing = VpnRoutes.referencingProfiles(setup, route.id)
        if (referencing.isNotEmpty()) {
            return@withLock VpnRouteResult.Invalid(
                "This route is still used by ${referencing.joinToString(", ")}. Change those profiles first.",
            )
        }
        val next = VpnRoutes.remove(setup, route.id)
        writeRouteChange(next, reload = true)
    }

    suspend fun applyAppAssignments(choices: Map<String, String?>): VpnAppResult = mutex.withLock {
        val setup = store.readySetup() ?: return@withLock unreadableAppResult()
        val active = setup.activeProfile ?: return@withLock VpnAppResult.Unreadable(VPN_UNREADABLE_MESSAGE)
        if (choices.isEmpty()) return@withLock VpnAppResult.Success
        var nextProfile = active
        for ((rawPkg, rawChoice) in choices) {
            val pkg = rawPkg.trim()
            if (pkg.isEmpty()) return@withLock VpnAppResult.Invalid("Choose an installed app.")
            if (pkg == selfPackage) {
                return@withLock VpnAppResult.Invalid("taildots stays outside the VPN and can't be assigned.")
            }
            val choice = rawChoice?.trim().orEmpty()
            if (choice.isEmpty()) {
                nextProfile = VpnApps.removeAssignment(nextProfile, pkg)
                continue
            }
            val gateway = companion
                ?: return@withLock VpnAppResult.Invalid("Installed app checks are unavailable.")
            val label = VpnApps.appLabel(gateway, pkg)
            if (choice == BLOCK) {
                nextProfile = VpnApps.setAssignment(nextProfile, pkg, BLOCK, "")
                continue
            }
            if (choice != DIRECT && setup.route(choice) == null) {
                return@withLock VpnAppResult.Invalid("App '$label' uses a route that no longer exists. Choose another route in VPN.")
            }
            val installed = runCatching { gateway.isInstalled(pkg) }.getOrDefault(false)
            if (!installed) {
                return@withLock VpnAppResult.Invalid("App '$label' isn't installed. Assign it again after installing it.")
            }
            val identity = runCatching { gateway.identity(pkg) }.getOrNull()
                ?: return@withLock VpnAppResult.Invalid(
                    "App '$label' has no verifiable signing identity, so it can't be assigned. Choose Follow default instead.",
                )
            if (identity.current.isBlank()) {
                return@withLock VpnAppResult.Invalid(
                    "App '$label' has no verifiable signing identity, so it can't be assigned. Choose Follow default instead.",
                )
            }
            nextProfile = VpnApps.setAssignment(nextProfile, pkg, choice, identity.current)
        }
        if (nextProfile == active) return@withLock VpnAppResult.Success
        val next = setup.copy(
            profiles = setup.profiles.map { profile ->
                if (profile.id == active.id) nextProfile else profile
            },
        )
        writeAppChange(next)
    }

    suspend fun setAppAssignment(packageName: String, routeId: String?): VpnAppResult =
        applyAppAssignments(mapOf(packageName to routeId))

    suspend fun removeAppAssignment(packageName: String): VpnAppResult =
        applyAppAssignments(mapOf(packageName to null))

    private suspend fun writeAppChange(next: VpnSetup): VpnAppResult {
        val result = store.update { next }
        return when (result) {
            is VpnStoreResult.Success -> {
                val applied = dispatchAppReloadLocked(next)
                val failure = applied.liveFailure
                if (failure != null) VpnAppResult.Invalid(failure) else VpnAppResult.Success
            }
            is VpnStoreResult.SaveFailed -> VpnAppResult.SaveFailed(result.message)
            is VpnStoreResult.Unreadable -> VpnAppResult.Unreadable(result.message)
        }
    }

    private class AppReloadOutcome(val liveFailure: String? = null)

    private suspend fun dispatchAppReloadLocked(next: VpnSetup): AppReloadOutcome {
        val phase = stateStore.state.value.phase
        if (phase != VpnPhase.On && phase != VpnPhase.Blocked && phase != VpnPhase.Connecting) {
            return AppReloadOutcome()
        }
        if (!dispatchLocked(VpnAction.Reload)) return AppReloadOutcome()
        val deadline = System.currentTimeMillis() + APP_RELOAD_WAIT_MS
        while (stateStore.state.value.applying && System.currentTimeMillis() < deadline) {
            delay(APP_RELOAD_POLL_MS)
        }
        val state = stateStore.state.value
        val activeNow = store.readySetup()?.activeProfile
        val targetApps = next.profiles.firstOrNull { it.id == next.activeProfileId }?.apps
        val rolledBack = activeNow != null && targetApps != null && activeNow.apps != targetApps
        return when {
            state.phase == VpnPhase.On && state.error == null -> AppReloadOutcome()
            state.phase == VpnPhase.On && state.error != null -> {
                AppReloadOutcome(if (rolledBack) state.error else (state.detail ?: state.error))
            }
            state.phase == VpnPhase.Blocked -> {
                AppReloadOutcome(state.detail ?: state.error ?: "Couldn't apply VPN changes.")
            }
            else -> AppReloadOutcome()
        }
    }

    private fun unreadableAppResult(): VpnAppResult.Unreadable {
        val state = store.state.value as? VpnStoreState.Unreadable
        return VpnAppResult.Unreadable(state?.message ?: VPN_UNREADABLE_MESSAGE)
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

    private suspend fun writeLiveRouteChange(previous: VpnSetup, next: VpnSetup, label: String): VpnRouteResult {
        val result = store.update { next }
        return when (result) {
            is VpnStoreResult.Success -> {
                val applied = dispatchAppReloadLocked(next)
                val failure = applied.liveFailure
                if (failure != null) {
                    val now = store.readySetup()
                    if (now == next) {
                        val rolledBack = store.update { current -> if (current == next) previous else current }
                        if (rolledBack is VpnStoreResult.SaveFailed || rolledBack is VpnStoreResult.Unreadable) {
                            return VpnRouteResult.Invalid("$label couldn't be applied: $failure. The previous rules couldn't be saved back.")
                        }
                    }
                    VpnRouteResult.Invalid("$label couldn't be applied: $failure")
                } else {
                    VpnRouteResult.Success
                }
            }
            is VpnStoreResult.SaveFailed -> VpnRouteResult.SaveFailed(result.message)
            is VpnStoreResult.Unreadable -> VpnRouteResult.Unreadable(result.message)
        }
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

    private fun writeSiteChange(next: VpnSetup): VpnRouteResult {
        val result = store.update { next }
        return when (result) {
            is VpnStoreResult.Success -> {
                dispatchReloadLocked()
                VpnRouteResult.Success
            }
            is VpnStoreResult.SaveFailed -> VpnRouteResult.SaveFailed(result.message)
            is VpnStoreResult.Unreadable -> VpnRouteResult.Unreadable(result.message)
        }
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