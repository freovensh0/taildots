package app.taildots.vpn

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

// Derived from Unbraid vpn lifecycle and PauseNote behavior, GPL-3.0-or-later.

const val VPN_TAKEN_MESSAGE =
    "Android turned off taildots VPN: another VPN app took over, or it was disconnected in Android settings."
const val VPN_UNREADABLE_MESSAGE = "VPN settings can't be read. Reset VPN settings to continue."
const val VPN_NO_CONSENT_MESSAGE = "VPN permission is missing. Allow taildots as your VPN, then reconnect."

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
) {
    private data class TailscalePlan(
        val context: TailscaleCompileContext? = null,
        val changePref: Boolean = false,
        val targetExitNodeId: String? = null,
        val previousExitNodeId: String? = null,
    )
    private val mutex = Mutex()
    private var engine: VpnEngine? = null
    private var engineRunning = false
    private var appliedConfig: String? = null
    private var appliedProfileId: String? = null
    private var appliedDefaultRouteId: String? = null
    private var appliedBlockAll = false
    private var controllerCommand = 0L
    private var alwaysOn = false
    private var lockdown = false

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
                refreshFlags()
                val current = stateStore.state.value
                if (current.phase == VpnPhase.On && previousLockdown != lockdown) {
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
        val plan = try {
            resolveTailscalePlan(setup, profile)
        } catch (error: VpnCompileException) {
            enterBlockAll(safeCompileMessage(error))
            return
        } catch (error: Exception) {
            enterBlockAll("Tailscale routes couldn't be prepared. Try again.")
            return
        }
        val config = try {
            compiler.compile(CompileInput(setup, selfPackage, lockdown, cacheFile, profile, plan.context))
        } catch (error: VpnCompileException) {
            enterBlockAll(safeCompileMessage(error))
            return
        } catch (error: Exception) {
            enterBlockAll("The VPN configuration couldn't be compiled.")
            return
        }
        val validated = runCatching { engine().validate(config) }
        if (validated.isFailure) {
            enterBlockAll("The VPN configuration couldn't be validated. Check your routes and try again.")
            return
        }
        if (plan.changePref && !applyExitPreference(plan)) {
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
            if (plan.changePref && !restoreExitPreference(plan)) {
                enterBlockAll(
                    "The VPN engine couldn't start. Apps stay offline because the previous Tailscale exit node preference couldn't be restored.",
                )
                return
            }
            enterBlockAll("The VPN engine couldn't start. Apps stay offline until this is fixed.")
            return
        }
        engineRunning = true
        appliedConfig = config
        appliedProfileId = profile.id
        appliedDefaultRouteId = profile.defaultRouteId
        appliedBlockAll = false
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
        val previousBlockAll = appliedBlockAll
        val profileChanged = previousProfileId != null && previousProfileId != profile.id
        val prefix = if (profileChanged) "Couldn't switch profile." else "Couldn't apply VPN settings."
        stateStore.set(
            current.copy(
                error = null,
                applying = true,
                alwaysOn = alwaysOn,
                lockdown = lockdown,
            ),
        )
        val plan = try {
            resolveTailscalePlan(setup, profile)
        } catch (error: VpnCompileException) {
            rollbackWithError(prefix, safeCompileMessage(error), previousConfig, previousProfileId, previousBlockAll)
            return
        } catch (error: Exception) {
            rollbackWithError(prefix, "Tailscale routes couldn't be prepared.", previousConfig, previousProfileId, previousBlockAll)
            return
        }
        val newConfig = try {
            compiler.compile(CompileInput(setup, selfPackage, lockdown, cacheFile, profile, plan.context))
        } catch (error: VpnCompileException) {
            rollbackWithError(prefix, safeCompileMessage(error), previousConfig, previousProfileId, previousBlockAll)
            return
        } catch (error: Exception) {
            rollbackWithError(prefix, "The VPN configuration couldn't be compiled.", previousConfig, previousProfileId, previousBlockAll)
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
                    prefRestoreFailed = true,
                )
            } else {
                rollbackWithError(
                    prefix,
                    "The Tailscale exit node preference couldn't be applied.",
                    previousConfig,
                    previousProfileId,
                    previousBlockAll,
                )
            }
            return
        }
        if (!plan.changePref && !previousBlockAll && previousConfig != null && newConfig == previousConfig) {
            appliedProfileId = profile.id
            appliedDefaultRouteId = profile.defaultRouteId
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
                plan = plan,
                prefApplied = plan.changePref,
            )
            return
        }
        engineRunning = true
        appliedConfig = newConfig
        appliedProfileId = profile.id
        appliedDefaultRouteId = profile.defaultRouteId
        appliedBlockAll = false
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
        plan: TailscalePlan? = null,
        prefApplied: Boolean = false,
        prefRestoreFailed: Boolean = false,
    ) {
        val failureMessage = "$prefix $detail".trim()
        var storeRollbackOk = true
        val setupNow = store.readySetup()
        if (setupNow != null && previousProfileId != null) {
            var rolledBack = setupNow
            if (rolledBack.activeProfileId != previousProfileId) {
                rolledBack = VpnProfiles.revertActiveProfile(rolledBack, previousProfileId)
            }
            val previousDefault = appliedDefaultRouteId
            if (previousDefault != null && rolledBack.activeProfile?.defaultRouteId != previousDefault) {
                rolledBack = VpnRoutes.setDefault(rolledBack, previousDefault)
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
        if (storeRollbackOk && prefRestoreOk && previousConfig != null) {
            restored = runCatching {
                engine().validate(previousConfig)
                engine().startOrReload(previousConfig)
            }.isSuccess
        }
        if (restored && prefRestoreOk) {
            engineRunning = true
            appliedConfig = previousConfig
            appliedProfileId = previousProfileId
            appliedBlockAll = previousBlockAll
            publish(
                VpnState(
                    phase = if (previousBlockAll) VpnPhase.Blocked else VpnPhase.On,
                    error = failureMessage,
                    applying = false,
                ),
                notify = true,
            )
        } else {
            engineRunning = false
            appliedConfig = null
            appliedProfileId = previousProfileId
            appliedBlockAll = true
            val restoreDetail = if (!prefRestoreOk) {
                "Apps stay offline because the previous Tailscale exit node preference couldn't be restored."
            } else {
                "Apps stay offline because the previous configuration couldn't be restored."
            }
            enterBlockAll("$failureMessage $restoreDetail")
        }
    }

    private suspend fun resolveTailscalePlan(setup: VpnSetup, profile: VpnProfile): TailscalePlan {
        val activeRoutes = setup.activeRouteIds(profile).mapNotNull { setup.route(it) }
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

    private suspend fun enterBlockAll(reason: String) {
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
        appliedBlockAll = true
        publish(VpnState(phase = VpnPhase.Blocked, error = reason, applying = false), notify = true)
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
        clearApplied()
        clearExitPreferenceBestEffort()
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
        scheduler.cancel()
        markers.clear()
        stopEngine()
        clearApplied()
        clearExitPreferenceBestEffort()
        publish(VpnState(phase = VpnPhase.Off, error = null, applying = false), notify = false)
        notifier.cancel()
        onStopRequested()
    }

    private suspend fun revokeInternal() {
        scheduler.cancel()
        markers.clear()
        stopEngine()
        clearApplied()
        clearExitPreferenceBestEffort()
        publish(VpnState(phase = VpnPhase.Off, error = VPN_TAKEN_MESSAGE), notify = false)
        notifier.cancel()
        onStopRequested()
    }

    private suspend fun failNoConsent() {
        stopEngine()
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