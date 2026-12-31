package app.taildots.vpn

import app.taildots.vpn.provider.HttpClient
import app.taildots.vpn.provider.ProviderAuthException
import app.taildots.vpn.provider.ProviderPlan
import app.taildots.vpn.provider.ProviderStore
import app.taildots.vpn.provider.Providers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

// Derived from Unbraid vpn lifecycle and PauseNote behavior, GPL-3.0-or-later.

const val VPN_TAKEN_MESSAGE =
    "Android turned off taildots VPN: another VPN app took over, or it was disconnected in Android settings."
const val VPN_UNREADABLE_MESSAGE = "VPN settings can't be read. Reset VPN settings to continue."
const val VPN_NO_CONSENT_MESSAGE = "VPN permission is missing. Allow taildots as your VPN, then reconnect."
const val APP_ROUTING_BLOCKED_MESSAGE = "App routing needs review in VPN. Apps stay offline until it is fixed."

enum class VpnAction {
    Connect,
    Disconnect,
    Pause,
    Resume,
    Reload,
    Restore,
    ResumeAlarm,
    Flags,
    Revoke,
}

data class VpnIntent(
    val action: VpnAction,
    val commandId: Long? = null,
    val pauseMinutes: Int? = null,
    val pauseId: Long? = null,
    val wakeElapsedMs: Long? = null,
)

data class VpnCommandRequest(
    val action: VpnAction,
    val commandId: Long,
    val pauseMinutes: Int? = null,
)

interface VpnNotifier {
    fun publish(state: VpnState, nowMs: Long)
    fun alertError(message: String)
    fun cancel()
}

interface VpnConsentChecker {
    fun hasConsent(): Boolean
}

interface VpnFlagsProvider {
    fun alwaysOn(): Boolean
    fun lockdown(): Boolean
}

class VpnRuntime(
    private val store: VpnStore,
    private val compiler: Compiler,
    private val engineFactory: VpnEngineFactory,
    private val host: VpnTunHost,
    private val stateStore: VpnStateStore,
    private val notifier: VpnNotifier,
    private val markers: VpnPauseMarkers,
    private val scheduler: VpnResumeScheduler,
    private val clock: VpnClock,
    private val consent: VpnConsentChecker,
    private val flags: VpnFlagsProvider,
    private val selfPackage: String,
    private val cacheFile: String,
    private val onStopRequested: () -> Unit = {},
    private val tailscale: TailscaleRouteGateway? = null,
    private val companion: VpnCompanionGateway? = null,
    private val bridges: VpnBridgeFactory = DefaultVpnBridgeFactory,
    private val health: HealthStore? = null,
) {
    private data class TailscalePlan(
        val context: TailscaleCompileContext? = null,
        val changePref: Boolean = false,
        val targetExitNodeId: String? = null,
        val previousExitNodeId: String? = null,
    )
    private data class SocksPlan(
        val bridges: Map<String, Compiler.SocksBridge> = emptyMap(),
        val problems: Map<String, String> = emptyMap(),
        val created: Map<String, LocalExit> = emptyMap(),
    )
    private class LocalExit(
        val profile: Socks5Profile,
        val bridge: Socks5Bridge,
    )
    private val mutex = Mutex()
    private var engine: VpnEngine? = null
    private var engineRunning = false
    private var appliedConfig: String? = null
    private var appliedProfileId: String? = null
    private var appliedDefaultRouteId: String? = null
    private var appliedApps: Map<String, String>? = null
    private var appliedSigners: Map<String, String>? = null
    private var appliedAppPlan: String? = null
    private var appliedBlockAll = false
    private var controllerCommand = 0L
    private var alwaysOn = false
    private var lockdown = false
    private val localExits = LinkedHashMap<String, LocalExit>()
    private val retiredBridges = mutableListOf<Socks5Bridge>()

    suspend fun handle(intent: VpnIntent) = mutex.withLock {
        val commandId = intent.commandId
        if (commandId != null) {
            if (commandId < controllerCommand) return@withLock
            controllerCommand = maxOf(controllerCommand, commandId)
        }
        when (intent.action) {
            VpnAction.Connect -> {
                refreshFlags()
                connectInternal(clearPause = true)
            }
            VpnAction.Disconnect -> {
                refreshFlags()
                disconnectInternal()
            }
            VpnAction.Pause -> {
                refreshFlags()
                pauseInternal(intent.pauseMinutes)
            }
            VpnAction.Resume -> {
                refreshFlags()
                resumeInternal(timed = false)
            }
            VpnAction.Reload -> {
                refreshFlags()
                reloadInternal()
            }
            VpnAction.Restore -> {
                refreshFlags()
                restoreInternal()
            }
            VpnAction.ResumeAlarm -> {
                refreshFlags()
                handleResumeAlarm(intent.pauseId, intent.wakeElapsedMs)
            }
            VpnAction.Flags -> {
                val previousLockdown = lockdown
                val previousAlwaysOn = alwaysOn
                refreshFlags()
                val current = stateStore.state.value
                val appsChanged = (current.phase == VpnPhase.On || current.phase == VpnPhase.Blocked) && appFingerprintChanged()
                val alwaysOnChanged = previousAlwaysOn != alwaysOn
                val behaviorChanged = previousLockdown != lockdown || alwaysOnChanged || appsChanged
                if (current.phase == VpnPhase.On && behaviorChanged) {
                    reloadInternal()
                } else if (current.phase == VpnPhase.Blocked && behaviorChanged) {
                    reloadInternal()
                } else {
                    publish(current.copy(alwaysOn = alwaysOn, lockdown = lockdown), notify = true)
                }
            }
            VpnAction.Revoke -> {
                refreshFlags()
                revokeInternal()
            }
        }
    }

    suspend fun shutdown() = mutex.withLock {
        stopEngine()
        app.taildots.vpn.provider.AutoProtocol.reset()
        closeSocks(emptyList())
        val current = stateStore.state.value
        if (current.phase != VpnPhase.Off) {
            clearExitPreferenceBestEffort()
        }
        if (current.phase != VpnPhase.Paused && current.phase != VpnPhase.Off) {
            publish(VpnState(phase = VpnPhase.Off), notify = false)
            notifier.cancel()
        }
    }

    suspend fun onRevoke() {
        handle(VpnIntent(VpnAction.Revoke))
    }

    private suspend fun connectInternal(clearPause: Boolean) {
        if (clearPause) {
            scheduler.cancel()
            markers.clear()
        }
        val current = stateStore.state.value
        if (current.phase == VpnPhase.On && engineRunning) {
            publish(current.copy(error = null, applying = false), notify = true)
            return
        }
        publish(VpnState(phase = VpnPhase.Connecting, applying = false), notify = true)
        if (!consent.hasConsent()) {
            failNoConsent()
            return
        }
        if (store.state.value is VpnStoreState.Loading) store.load()
        val setup = store.readySetup()
        if (setup == null) {
            enterBlockAll(VPN_UNREADABLE_MESSAGE)
            return
        }
        val profile = setup.activeProfile
        if (profile == null) {
            enterBlockAll("No VPN profile is selected. Save or select a profile in VPN.")
            return
        }
        val appPlan = appPlan(setup, profile)
        appPlan.problems.values.firstOrNull()?.let { message ->
            enterBlockAll(APP_ROUTING_BLOCKED_MESSAGE, detail = message)
            return
        }
        val plan = try {
            resolveTailscalePlan(setup, profile, appPlan)
        } catch (error: VpnCompileException) {
            enterBlockAll(safeCompileMessage(error))
            return
        } catch (error: Exception) {
            enterBlockAll("Tailscale routes couldn't be prepared. Try again.")
            return
        }
        val socks = prepareSocks(setup, appPlan)
        val providerPlan = prepareProviders(setup, profile, appPlan)
        val config = try {
            compiler.compile(
                CompileInput(
                    setup, selfPackage, lockdown, cacheFile, profile, plan.context, socks.bridges, socks.problems,
                    apps = companion, appPlan = appPlan, deviceApps = companion != null,
                    providerLinks = providerPlan.links, providerUnavailable = providerPlan.unavailable,
                ),
            )
        } catch (error: VpnCompileException) {
            closeSocks(socks.created.values)
            enterBlockAll(safeCompileMessage(error))
            return
        } catch (error: Exception) {
            closeSocks(socks.created.values)
            enterBlockAll("The VPN configuration couldn't be compiled.")
            return
        }
        val validated = runCatching { engine().validate(config) }
        if (validated.isFailure) {
            closeSocks(socks.created.values)
            enterBlockAll("The VPN configuration couldn't be validated. Check your routes and try again.")
            return
        }
        if (plan.changePref && !applyExitPreference(plan)) {
            closeSocks(socks.created.values)
            val restored = restoreExitPreference(plan)
            val reason = if (restored) {
                "The Tailscale exit node preference couldn't be applied. Try again."
            } else {
                "The Tailscale exit node preference couldn't be applied or restored. Apps stay offline until this is fixed."
            }
            enterBlockAll(reason)
            return
        }
        val started = runCatching { engine().startOrReload(config) }
        if (started.isFailure) {
            closeSocks(socks.created.values)
            if (plan.changePref && !restoreExitPreference(plan)) {
                enterBlockAll(
                    "The VPN engine couldn't start. Apps stay offline because the previous Tailscale exit node preference couldn't be restored.",
                )
                return
            }
            enterBlockAll("The VPN engine couldn't start. Apps stay offline until this is fixed.")
            return
        }
        installSocks(socks)
        engineRunning = true
        appliedConfig = config
        appliedProfileId = profile.id
        appliedDefaultRouteId = profile.defaultRouteId
        appliedApps = profile.apps
        appliedSigners = profile.appSigners
        appliedAppPlan = appFingerprint(appPlan)
        appliedBlockAll = false
        health?.advanceGeneration()
        health?.invalidateAll()
        publish(VpnState(phase = VpnPhase.On, error = null, applying = false), notify = true)
    }

    private suspend fun reloadInternal() {
        val current = stateStore.state.value
        if (current.phase != VpnPhase.On && current.phase != VpnPhase.Blocked) return
        if (store.state.value is VpnStoreState.Loading) store.load()
        val setup = store.readySetup()
        if (setup == null) {
            clearApplied()
            enterBlockAll(VPN_UNREADABLE_MESSAGE)
            return
        }
        val profile = setup.activeProfile
        if (profile == null) {
            rollback("No VPN profile is selected.", appliedProfileId)
            return
        }
        val previousConfig = appliedConfig
        val previousProfileId = appliedProfileId
        val previousDefaultRouteId = appliedDefaultRouteId
        val previousApps = appliedApps
        val previousSigners = appliedSigners
        val previousAppPlan = appliedAppPlan
        val previousBlockAll = appliedBlockAll
        val profileChanged = previousProfileId != null && previousProfileId != profile.id
        val prefix = if (profileChanged) "Couldn't switch profile." else "Couldn't apply VPN settings."
        val ack = controllerCommand
        stateStore.set(
            current.copy(
                error = null,
                applying = true,
                alwaysOn = alwaysOn,
                lockdown = lockdown,
            ),
        )
        val appPlan = appPlan(setup, profile)
        appPlan.problems.values.firstOrNull()?.let { message ->
            rollbackWithError(
                prefix,
                message,
                previousConfig,
                previousProfileId,
                previousBlockAll,
                previousApps = previousApps,
                previousSigners = previousSigners,
                previousAppPlan = previousAppPlan,
                socks = emptyList(),
                keepBridges = true,
                forceBlockAll = true,
                appProblem = true,
            )
            return
        }
        val plan = try {
            resolveTailscalePlan(setup, profile, appPlan)
        } catch (error: VpnCompileException) {
            rollbackWithError(prefix, safeCompileMessage(error), previousConfig, previousProfileId, previousBlockAll,
                previousApps = previousApps, previousSigners = previousSigners, previousAppPlan = previousAppPlan,
                socks = emptyList(), keepBridges = true)
            return
        } catch (error: Exception) {
            rollbackWithError(prefix, "Tailscale routes couldn't be prepared.", previousConfig, previousProfileId, previousBlockAll,
                previousApps = previousApps, previousSigners = previousSigners, previousAppPlan = previousAppPlan,
                socks = emptyList(), keepBridges = true)
            return
        }
        val socks = prepareSocks(setup, appPlan)
        val providerPlan = prepareProviders(setup, profile, appPlan)
        val companionBroken = socks.problems.keys.any { it in localExits }
        val newConfig = try {
            compiler.compile(
                CompileInput(
                    setup, selfPackage, lockdown, cacheFile, profile, plan.context, socks.bridges, socks.problems,
                    apps = companion, appPlan = appPlan, deviceApps = companion != null,
                    providerLinks = providerPlan.links, providerUnavailable = providerPlan.unavailable,
                ),
            )
        } catch (error: VpnCompileException) {
            rollbackWithError(prefix, safeCompileMessage(error), previousConfig, previousProfileId, previousBlockAll,
                previousApps = previousApps, previousSigners = previousSigners, previousAppPlan = previousAppPlan,
                socks = socks.created.values.toList(), keepBridges = true, forceBlockAll = companionBroken)
            return
        } catch (error: Exception) {
            rollbackWithError(prefix, "The VPN configuration couldn't be compiled.", previousConfig, previousProfileId, previousBlockAll,
                previousApps = previousApps, previousSigners = previousSigners, previousAppPlan = previousAppPlan,
                socks = socks.created.values.toList(), keepBridges = true, forceBlockAll = companionBroken)
            return
        }
        val validated = runCatching { engine().validate(newConfig) }
        if (validated.isFailure) {
            rollbackWithError(
                prefix,
                "The VPN configuration couldn't be validated.",
                previousConfig,
                previousProfileId,
                previousBlockAll,
                previousDefaultRouteId = previousDefaultRouteId,
                previousApps = previousApps,
                previousSigners = previousSigners,
                previousAppPlan = previousAppPlan,
                socks = socks.created.values.toList(),
                keepBridges = true,
                forceBlockAll = companionBroken,
            )
            return
        }
        if (plan.changePref && !applyExitPreference(plan)) {
            val restored = restoreExitPreference(plan)
            if (!restored) {
                rollbackWithError(
                    prefix,
                    "The Tailscale exit node preference couldn't be applied or restored.",
                    previousConfig,
                    previousProfileId,
                    previousBlockAll,
                    previousApps = previousApps,
                    previousSigners = previousSigners,
                    previousAppPlan = previousAppPlan,
                    prefRestoreFailed = true,
                    socks = socks.created.values.toList(),
                    keepBridges = true,
                    forceBlockAll = companionBroken,
                )
            } else {
                rollbackWithError(
                    prefix,
                    "The Tailscale exit node preference couldn't be applied.",
                    previousConfig,
                    previousProfileId,
                    previousBlockAll,
                    previousApps = previousApps,
                    previousSigners = previousSigners,
                    previousAppPlan = previousAppPlan,
                    socks = socks.created.values.toList(),
                    keepBridges = true,
                    forceBlockAll = companionBroken,
                )
            }
            return
        }
        if (!companionBroken && !plan.changePref && !previousBlockAll && previousConfig != null && newConfig == previousConfig &&
            !socksChanged(setup, profile, socks) && previousApps == profile.apps && previousSigners == profile.appSigners
        ) {
            // The running config is unchanged and every active bridge is already verified and open.
            closeSocks(socks.created.values)
            appliedProfileId = profile.id
            appliedDefaultRouteId = profile.defaultRouteId
            appliedApps = profile.apps
            appliedSigners = profile.appSigners
            appliedAppPlan = appFingerprint(appPlan)
            publish(VpnState(phase = VpnPhase.On, error = null, applying = false), notify = true)
            return
        }
        val started = runCatching { engine().startOrReload(newConfig) }
        if (started.isFailure) {
            rollbackWithError(
                prefix,
                "The VPN engine couldn't apply the new configuration.",
                previousConfig,
                previousProfileId,
                previousBlockAll,
                previousApps = previousApps,
                previousSigners = previousSigners,
                plan = plan,
                prefApplied = plan.changePref,
                socks = socks.created.values.toList(),
                keepBridges = true,
                forceBlockAll = companionBroken,
            )
            return
        }
        installSocks(socks)
        engineRunning = true
        appliedConfig = newConfig
        appliedProfileId = profile.id
        appliedDefaultRouteId = profile.defaultRouteId
        appliedApps = profile.apps
        appliedSigners = profile.appSigners
        appliedAppPlan = appFingerprint(appPlan)
        appliedBlockAll = false
        health?.advanceGeneration()
        health?.invalidateAll()
        if (currentCommandChanged(ack)) return
        publish(VpnState(phase = VpnPhase.On, error = null, applying = false), notify = true)
    }

    private suspend fun rollback(
        reason: String,
        previousProfileId: String?,
    ) {
        rollbackWithError(
            prefix = "Couldn't apply VPN settings.",
            detail = reason,
            previousConfig = appliedConfig,
            previousProfileId = previousProfileId,
            previousBlockAll = appliedBlockAll,
        )
    }

    private suspend fun rollbackWithError(
        prefix: String,
        detail: String,
        previousConfig: String?,
        previousProfileId: String?,
        previousBlockAll: Boolean,
        previousDefaultRouteId: String? = appliedDefaultRouteId,
        previousApps: Map<String, String>? = appliedApps,
        previousSigners: Map<String, String>? = appliedSigners,
        previousAppPlan: String? = appliedAppPlan,
        plan: TailscalePlan? = null,
        prefApplied: Boolean = false,
        prefRestoreFailed: Boolean = false,
        socks: List<LocalExit> = emptyList(),
        keepBridges: Boolean = false,
        forceBlockAll: Boolean = false,
        appProblem: Boolean = false,
    ) {
        val failureMessage = "$prefix $detail".trim()
        val publishedError = if (appProblem) APP_ROUTING_BLOCKED_MESSAGE else failureMessage
        val publishedDetail = failureMessage
        var storeRollbackOk = true
        val setupNow = store.readySetup()
        if (setupNow != null && previousProfileId != null) {
            var rolledBack = setupNow
            if (rolledBack.activeProfileId != previousProfileId) {
                rolledBack = VpnProfiles.revertActiveProfile(rolledBack, previousProfileId)
            }
            if (previousDefaultRouteId != null && rolledBack.activeProfile?.defaultRouteId != previousDefaultRouteId) {
                rolledBack = VpnRoutes.setDefault(rolledBack, previousDefaultRouteId)
            }
            if (previousApps != null || previousSigners != null) {
                rolledBack = VpnApps.updateActiveProfile(rolledBack) { profile ->
                    var updated = profile
                    if (previousApps != null && updated.apps != previousApps) {
                        updated = updated.copy(apps = previousApps)
                    }
                    if (previousSigners != null && updated.appSigners != previousSigners) {
                        updated = updated.copy(appSigners = previousSigners)
                    }
                    updated
                }
            }
            if (rolledBack != setupNow) {
                val result = store.update { rolledBack }
                if (result is VpnStoreResult.SaveFailed || result is VpnStoreResult.Unreadable) {
                    storeRollbackOk = false
                }
            }
        }
        var prefRestoreOk = !prefRestoreFailed
        if (plan != null && plan.changePref && prefApplied && prefRestoreOk) {
            prefRestoreOk = restoreExitPreference(plan)
        }
        var restored = false
        if (!forceBlockAll && storeRollbackOk && prefRestoreOk && previousConfig != null) {
            restored = runCatching {
                engine().validate(previousConfig)
                engine().startOrReload(previousConfig)
            }.isSuccess
        }
        if (restored && prefRestoreOk) {
            if (keepBridges) {
                releaseRetiredSocks()
                for (createdExit in socks) {
                    if (localExits.values.none { it.bridge === createdExit.bridge }) {
                        runCatching { createdExit.bridge.revoke() }
                        runCatching { createdExit.bridge.close() }
                    }
                }
            }
            engineRunning = true
            appliedConfig = previousConfig
            appliedProfileId = previousProfileId
            appliedDefaultRouteId = previousDefaultRouteId
            appliedApps = previousApps
            appliedSigners = previousSigners
            appliedAppPlan = previousAppPlan
            appliedBlockAll = previousBlockAll
            publish(
                VpnState(
                    phase = if (previousBlockAll) VpnPhase.Blocked else VpnPhase.On,
                    error = publishedError,
                    detail = publishedDetail,
                    applying = false,
                ),
                notify = true,
            )
        } else {
            engineRunning = false
            appliedConfig = null
            appliedProfileId = previousProfileId
            appliedDefaultRouteId = previousDefaultRouteId
            appliedApps = previousApps
            appliedSigners = previousSigners
            appliedAppPlan = previousAppPlan
            appliedBlockAll = true
            val restoreDetail = if (!prefRestoreOk) {
                "Apps stay offline because the previous Tailscale exit node preference couldn't be restored."
            } else {
                "Apps stay offline because the previous configuration couldn't be restored."
            }
            closeSocks(socks)
            enterBlockAll(
                if (appProblem) "$APP_ROUTING_BLOCKED_MESSAGE $restoreDetail" else "$failureMessage $restoreDetail",
                detail = "$failureMessage $restoreDetail",
            )
        }
    }

    private fun appPlan(setup: VpnSetup, profile: VpnProfile): VpnAppPlan {
        val gateway = companion
        return if (gateway != null) {
            VpnApps.plan(setup, profile, gateway, lockdown, selfPackage)
        } else {
            VpnApps.unchecked(setup, profile, lockdown, selfPackage)
        }
    }

    private fun appFingerprint(plan: VpnAppPlan): String = buildString {
        append(plan.lockdown)
        append('|')
        append(plan.assignments.toSortedMap())
        append('|')
        append(plan.exclusions.sorted())
        append('|')
        append(plan.problems.toSortedMap())
        append('|')
        append(plan.installed.sorted())
    }

    private fun appFingerprintChanged(): Boolean {
        val setup = store.readySetup() ?: return false
        val profile = setup.activeProfile ?: return false
        return appFingerprint(appPlan(setup, profile)) != appliedAppPlan
    }

    private suspend fun prepareProviders(setup: VpnSetup, profile: VpnProfile, appPlan: VpnAppPlan): ProviderPlan {
        val activeIds = appPlan.activeRouteIds
        val activeRoutes = activeIds.mapNotNull { id -> setup.route(id)?.takeIf { it.kind == ROUTE_KIND_PROVIDER }?.let { id to it } }
        if (activeRoutes.isEmpty()) return ProviderPlan()
        val usedProviders = activeRoutes.mapNotNull { it.second.provider }.distinct()
        val http = HttpClient()
        var current = setup
        val now = clock.nowMs()
        for (providerId in usedProviders) {
            val provider = Providers.get(providerId) ?: continue
            val account = current.providerAccounts[providerId] ?: continue
            val routeDates = activeRoutes.filter { it.second.provider == providerId }.map { it.second }
            if (!ProviderStore.catalogueFresh(current, providerId, now)) {
                val fetched = runCatching {
                    Providers.withOptions({ p, k -> ProviderStore.option(current, p, k) }) {
                        provider.countries(account, http)
                    }
                }.getOrNull()
                if (fetched != null) {
                    val updated = ProviderStore.cacheCatalog(current, providerId, fetched, now)
                    if (updated != current) {
                        val saved = store.update { existing ->
                            if (existing.providerAccounts[providerId] != account) existing
                            else ProviderStore.cacheCatalog(existing, providerId, fetched, now)
                        }
                        if (saved is VpnStoreResult.Success) current = saved.setup
                    }
                }
            }
            if (routeDates.any { it.providerProtocol == "auto" }) continue
            runCatching {
                ProviderStore.rotateDue(
                    current, providerId, current.providerAccounts[providerId] ?: account, http, now, false,
                ) { id, expected, blob ->
                    var ok = false
                    val saved = store.update { existing ->
                        if (existing.providerAccounts[id] != expected) existing
                        else existing.copy(providerAccounts = existing.providerAccounts + (id to blob)).also { ok = true }
                    }
                    saved is VpnStoreResult.Success && ok
                }
            }
            current = store.readySetup() ?: current
        }
        val options = { p: String, k: String -> ProviderStore.option(current, p, k) }
        return ProviderStore.resolve(
            setup = current,
            activeIds = activeIds,
            accounts = current.providerAccounts,
            http = http,
            options = options,
            now = now,
        )
    }

    private suspend fun resolveTailscalePlan(setup: VpnSetup, profile: VpnProfile, appPlan: VpnAppPlan): TailscalePlan {
        val activeRoutes = appPlan.activeRouteIds.mapNotNull { setup.route(it) }
        val tsRoutes = activeRoutes.filter { it.isTailscale }
        val gateway = tailscale
        if (tsRoutes.isEmpty()) {
            if (gateway == null) return TailscalePlan()
            val status = runCatching { gateway.status() }.getOrNull() ?: return TailscalePlan()
            if (!status.isRunning) return TailscalePlan()
            val currentExit = status.currentExitNodeId?.takeIf { it.isNotBlank() } ?: return TailscalePlan()
            return TailscalePlan(
                changePref = true,
                targetExitNodeId = null,
                previousExitNodeId = currentExit,
            )
        }
        if (gateway == null) {
            throw VpnCompileException("Tailscale routes can't be used. Sign in from Settings and try again.")
        }
        val status = try {
            gateway.status()
        } catch (error: Exception) {
            throw VpnCompileException("Tailscale routes can't be used. The embedded Tailscale node is unavailable. Try again.")
        }
        if (!status.isRunning) {
            val message = if (status.signedIn) {
                "The embedded Tailscale node is not running. Check Settings and try again."
            } else {
                "Tailscale is signed out. Sign in from Settings, then try again."
            }
            throw VpnCompileException(message)
        }
        val loopback = try {
            gateway.loopback()
        } catch (error: Exception) {
            throw VpnCompileException("Tailscale routes can't be used. The Tailscale bridge couldn't be started. Try again.")
        }
        val exitIds = tsRoutes
            .filter { it.kind == ROUTE_KIND_TAILSCALE_EXIT }
            .mapNotNull { it.exitNodeId?.trim()?.takeIf { id -> id.isNotEmpty() } }
            .distinct()
        return TailscalePlan(
            context = TailscaleCompileContext(loopback, status),
            changePref = true,
            targetExitNodeId = exitIds.singleOrNull(),
            previousExitNodeId = status.currentExitNodeId?.takeIf { it.isNotBlank() },
        )
    }

    private suspend fun applyExitPreference(plan: TailscalePlan): Boolean {
        val gateway = tailscale ?: return true
        if (!plan.changePref) return true
        return runCatching {
            val target = plan.targetExitNodeId
            if (target != null) gateway.setExitNode(target) else gateway.clearExitNode()
        }.isSuccess
    }

    private suspend fun clearExitPreferenceBestEffort() {
        val gateway = tailscale ?: return
        runCatching { gateway.clearExitNode() }
    }

    private suspend fun restoreExitPreference(plan: TailscalePlan): Boolean {
        val gateway = tailscale ?: return true
        if (!plan.changePref) return true
        return runCatching {
            val previous = plan.previousExitNodeId
            if (previous != null) gateway.setExitNode(previous) else gateway.clearExitNode()
        }.isSuccess
    }

    private suspend fun enterBlockAll(reason: String, detail: String? = null) {
        closeSocks(emptyList())
        val blockJson = compiler.blockAll(selfPackage)
        val validated = runCatching { engine().validate(blockJson) }
        if (validated.isFailure) {
            stopEngine()
            clearApplied()
            publish(VpnState(phase = VpnPhase.Error, error = "The VPN engine rejected the block-all configuration.", applying = false), notify = true)
            return
        }
        val started = runCatching { engine().startOrReload(blockJson) }
        if (started.isFailure) {
            stopEngine()
            clearApplied()
            publish(VpnState(phase = VpnPhase.Error, error = "The VPN engine couldn't start.", applying = false), notify = true)
            return
        }
        engineRunning = true
        appliedConfig = blockJson
        appliedProfileId = store.readySetup()?.activeProfile?.id ?: appliedProfileId
        appliedDefaultRouteId = store.readySetup()?.activeProfile?.defaultRouteId
        appliedApps = store.readySetup()?.activeProfile?.apps ?: appliedApps
        appliedSigners = store.readySetup()?.activeProfile?.appSigners ?: appliedSigners
        appliedAppPlan = store.readySetup()?.activeProfile?.let { profile ->
            appFingerprint(appPlan(store.readySetup()!!, profile))
        } ?: appliedAppPlan
        appliedBlockAll = true
        health?.invalidateAll()
        publish(VpnState(phase = VpnPhase.Blocked, error = reason, detail = detail, applying = false), notify = true)
    }

    private suspend fun pauseInternal(minutes: Int?) {
        val current = stateStore.state.value
        if (current.phase == VpnPhase.Paused) return
        if (current.phase != VpnPhase.On && current.phase != VpnPhase.Blocked) return
        if (minutes == null || minutes <= 0) return
        val duration = minutes.toLong() * 60_000L
        val now = clock.nowMs()
        val elapsed = clock.elapsedMs()
        val deadline = now + duration
        val wake = elapsed + duration
        val previous = markers.load()
        val pauseId = maxOf(now, (previous?.pauseId ?: 0L) + 1L)
        val exact = runCatching { scheduler.schedule(pauseId, wake) }.getOrDefault(false)
        markers.save(
            VpnPauseMark(
                pauseId = pauseId,
                deadlineEpochMs = deadline,
                wakeElapsedMs = wake,
                bootCount = clock.bootCount(),
                exact = exact,
            ),
        )
        stopEngine()
        closeSocks(emptyList())
        clearApplied()
        clearExitPreferenceBestEffort()
        health?.invalidateAll()
        publish(
            VpnState(
                phase = VpnPhase.Paused,
                error = null,
                pauseUntil = deadline,
                pauseApprox = !exact,
                applying = false,
            ),
            notify = true,
        )
    }

    private suspend fun resumeInternal(timed: Boolean) {
        val current = stateStore.state.value
        if (current.phase != VpnPhase.Paused) return
        scheduler.cancel()
        markers.clear()
        if (!consent.hasConsent()) {
            failNoConsent()
            return
        }
        connectInternal(clearPause = false)
    }

    private suspend fun handleResumeAlarm(pauseId: Long?, wakeElapsedMs: Long?) {
        val mark = markers.load()
        val current = stateStore.state.value
        val matches = mark != null && pauseId != null && wakeElapsedMs != null &&
            mark.pauseId == pauseId && mark.wakeElapsedMs == wakeElapsedMs
        if (!matches) {
            if (current.phase == VpnPhase.Off) {
                notifier.cancel()
                onStopRequested()
            }
            return
        }
        val activeMark = mark
        if (clock.elapsedMs() < activeMark.wakeElapsedMs) {
            runCatching { scheduler.schedule(activeMark.pauseId, activeMark.wakeElapsedMs) }
            return
        }
        when (current.phase) {
            VpnPhase.Paused, VpnPhase.Off -> {
                scheduler.cancel()
                markers.clear()
                if (!consent.hasConsent()) {
                    failNoConsent()
                } else {
                    connectInternal(clearPause = false)
                }
            }
            VpnPhase.Error -> onStopRequested()
            else -> Unit
        }
    }

    private suspend fun restoreInternal() {
        if (store.state.value is VpnStoreState.Loading) store.load()
        val mark = markers.load()
        val now = clock.nowMs()
        val elapsed = clock.elapsedMs()
        if (mark != null && mark.deadlineEpochMs > now && mark.wakeElapsedMs > elapsed) {
            val exact = runCatching { scheduler.schedule(mark.pauseId, mark.wakeElapsedMs) }.getOrDefault(false)
            publish(
                VpnState(
                    phase = VpnPhase.Paused,
                    error = null,
                    pauseUntil = mark.deadlineEpochMs,
                    pauseApprox = !exact,
                    applying = false,
                ),
                notify = true,
            )
            return
        }
        if (mark != null) {
            scheduler.cancel()
            markers.clear()
        }
        val current = stateStore.state.value
        if (current.phase == VpnPhase.On || current.phase == VpnPhase.Blocked || current.phase == VpnPhase.Paused) {
            publish(current.copy(alwaysOn = alwaysOn, lockdown = lockdown), notify = false)
            return
        }
        connectInternal(clearPause = false)
    }

    private suspend fun disconnectInternal() {
        app.taildots.vpn.provider.AutoProtocol.reset()
        scheduler.cancel()
        markers.clear()
        stopEngine()
        closeSocks(emptyList())
        clearApplied()
        clearExitPreferenceBestEffort()
        health?.invalidateAll()
        publish(VpnState(phase = VpnPhase.Off, error = null, applying = false), notify = false)
        notifier.cancel()
        onStopRequested()
    }

    private suspend fun revokeInternal() {
        scheduler.cancel()
        markers.clear()
        stopEngine()
        closeSocks(emptyList())
        clearApplied()
        clearExitPreferenceBestEffort()
        publish(VpnState(phase = VpnPhase.Off, error = VPN_TAKEN_MESSAGE), notify = false)
        notifier.cancel()
        onStopRequested()
    }

    private suspend fun failNoConsent() {
        stopEngine()
        closeSocks(emptyList())
        clearApplied()
        if (alwaysOn || lockdown) {
            publish(
                VpnState(
                    phase = VpnPhase.Blocked,
                    error = VPN_NO_CONSENT_MESSAGE,
                    applying = false,
                ),
                notify = true,
            )
        } else {
            publish(VpnState(phase = VpnPhase.Off, error = VPN_NO_CONSENT_MESSAGE), notify = false)
            notifier.alertError(VPN_NO_CONSENT_MESSAGE)
            notifier.cancel()
            onStopRequested()
        }
    }

    private fun socksEndpoints(): Map<String, Compiler.SocksBridge> = localExits.mapValues { (_, exit) ->
        Compiler.SocksBridge(exit.bridge.port, exit.bridge.username, exit.bridge.password, exit.profile.allowUdp)
    }

    private fun prepareSocks(setup: VpnSetup, appPlan: VpnAppPlan): SocksPlan {
        val active = appPlan.activeRouteIds
            .mapNotNull { id -> setup.route(id)?.takeIf { it.kind == ROUTE_KIND_SOCKS5 }?.let { id to it } }
        val problems = HashMap<String, String>()
        val created = LinkedHashMap<String, LocalExit>()
        if (active.isNotEmpty()) {
            val gateway = companion
            if (gateway == null) {
                for ((id, _) in active) problems[id] = "Phone proxy checks are unavailable."
            } else {
                val forbidden = setup.routes.mapNotNull { it.socks5?.port }.toSet()
                for ((id, route) in active) {
                    val routeProfile = route.socks5
                    if (routeProfile == null) {
                        problems[id] = "Phone proxy settings are missing."
                        continue
                    }
                    val checked = runCatching { routeProfile.checked() }.getOrNull()
                    if (checked == null) {
                        problems[id] = "Phone proxy settings are invalid."
                        continue
                    }
                    val reason = runCatching { gateway.problem(checked, selfPackage) }.getOrElse {
                        "The proxy app couldn't be verified."
                    }
                    if (reason != null) {
                        problems[id] = reason
                        continue
                    }
                    if (lockdown) {
                        problems[id] = "Block connections without VPN prevents the companion app from staying online."
                        continue
                    }
                    val existing = localExits[id]
                    if (existing != null && existing.profile.sameConnection(checked) &&
                        existing.profile.allowUdp == checked.allowUdp && existing.bridge.isOpen()
                    ) {
                        continue
                    }
                    val started = runCatching {
                        bridges.start(checked, forbidden, gateway) { reportBridgeFailure(route.name) }
                    }.getOrNull()
                    if (started == null || started.port == checked.port || started.port in forbidden) {
                        started?.close()
                        problems[id] = "Couldn't open the local proxy bridge."
                        continue
                    }
                    created[id] = LocalExit(checked, started)
                }
            }
        }
        val bridgeMap = LinkedHashMap<String, Compiler.SocksBridge>()
        for ((id, route) in active) {
            if (id in problems) continue
            val bridge = created[id]?.bridge ?: localExits[id]?.takeIf { it.bridge.isOpen() }?.bridge ?: continue
            val allowUdp = route.socks5?.allowUdp == true
            bridgeMap[id] = Compiler.SocksBridge(bridge.port, bridge.username, bridge.password, allowUdp)
        }
        for ((id, exit) in created) {
            if (id !in bridgeMap) {
                exit.bridge.revoke()
                exit.bridge.close()
            }
        }
        return SocksPlan(bridgeMap, problems, created.filterKeys { it in bridgeMap })
    }

    private fun socksChanged(setup: VpnSetup, profile: VpnProfile, plan: SocksPlan): Boolean {
        if (plan.created.isNotEmpty()) return true
        val expected = plan.bridges.keys
        if (expected != localExits.keys) return true
        return localExits.any { (id, exit) ->
            val route = setup.route(id)?.socks5
            val bridge = plan.bridges[id]
            route == null || bridge == null || !route.sameConnection(exit.profile) || route.allowUdp != exit.profile.allowUdp ||
                bridge.port != exit.bridge.port
        }
    }

    private fun installSocks(plan: SocksPlan) {
        val keep = plan.bridges.keys
        val toRetire = localExits.keys.filter { it !in keep || plan.created.containsKey(it) }
        val retired = mutableListOf<Socks5Bridge>()
        for (id in toRetire) {
            val exit = localExits.remove(id) ?: continue
            exit.bridge.revoke()
            retired += exit.bridge
        }
        localExits.putAll(plan.created)
        retiredBridges += retired
        releaseRetiredSocks()
    }

    private fun releaseRetiredSocks() {
        retiredBridges.forEach { runCatching { it.close() } }
        retiredBridges.clear()
    }

    private fun closeSocks(created: Collection<LocalExit>) {
        val toClose = LinkedHashSet<Socks5Bridge>()
        toClose += created.map { it.bridge }
        localExits.values.forEach { toClose += it.bridge }
        localExits.clear()
        toClose += retiredBridges
        retiredBridges.clear()
        toClose.forEach { bridge ->
            runCatching { bridge.revoke() }
            runCatching { bridge.close() }
        }
    }

    private fun currentCommandChanged(ack: Long): Boolean = controllerCommand != ack

    private fun reportBridgeFailure(routeName: String) {
        val name = routeName.trim().ifEmpty { "Unnamed" }
        val message = "Route '$name' lost its phone proxy connection. Check the companion app and reconnect."
        stateStore.update { it.copy(error = message) }
        notifier.alertError(message)
    }

    private fun engine(): VpnEngine =
        engine ?: engineFactory.create(host).also { engine = it }

    private fun stopEngine() {
        val active = engine
        if (active != null) {
            runCatching { active.closeService() }
            runCatching { active.close() }
            engine = null
        }
        runCatching { host.closeTunnel() }
        engineRunning = false
    }

    private fun clearApplied() {
        appliedConfig = null
        appliedProfileId = null
        appliedDefaultRouteId = null
        appliedApps = null
        appliedSigners = null
        appliedAppPlan = null
        appliedBlockAll = false
    }

    private fun refreshFlags() {
        alwaysOn = runCatching { flags.alwaysOn() }.getOrDefault(false)
        lockdown = runCatching { flags.lockdown() }.getOrDefault(false)
    }

    private fun publish(state: VpnState, notify: Boolean = true) {
        val stamped = state.copy(alwaysOn = alwaysOn, lockdown = lockdown)
        stateStore.set(stamped)
        if (notify) notifier.publish(stamped, clock.nowMs())
    }

    private fun safeCompileMessage(error: VpnCompileException): String =
        error.message?.takeIf { it.isNotBlank() } ?: "The VPN configuration couldn't be compiled."
}