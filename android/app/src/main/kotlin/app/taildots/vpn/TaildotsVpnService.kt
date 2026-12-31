package app.taildots.vpn

import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import app.taildots.core.CoreController
import app.taildots.notifications.NotificationChannels
import app.taildots.notifications.TaildotsNotifier
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

// Derived from Unbraid UnbraidVpn service lifecycle, GPL-3.0-or-later.

class TaildotsVpnService : VpnService(), KoinComponent, VpnTunHost {
    private val store: VpnStore by inject()
    private val compiler: Compiler by inject()
    private val stateStore: VpnStateStore by inject()
    private val notifier: TaildotsNotifier by inject()
    private val markers: VpnPauseMarkers by inject()
    private val scheduler: VpnResumeScheduler by inject()
    private val clock: VpnClock by inject()
    private val core: CoreController by inject()
    private val tailscale: TailscaleRouteGateway by inject()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val commands = Channel<VpnIntent>(Channel.UNLIMITED)
    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var runtime: VpnRuntime
    private lateinit var vpnNotifier: AndroidVpnNotifier
    private var consumer: Job? = null
    private var tun: ParcelFileDescriptor? = null

    override fun onCreate() {
        super.onCreate()
        vpnNotifier = AndroidVpnNotifier(notifier)
        val consent = AndroidVpnConsentGateway(applicationContext)
        runtime = VpnRuntime(
            store = store,
            compiler = compiler,
            engineFactory = VpnEngineFactory { host -> LibboxVpnEngine(host, applicationContext) },
            host = this,
            stateStore = stateStore,
            notifier = vpnNotifier,
            markers = markers,
            scheduler = scheduler,
            clock = clock,
            consent = consent,
            flags = object : VpnFlagsProvider {
                override fun alwaysOn(): Boolean = this@TaildotsVpnService.isAlwaysOn

                override fun lockdown(): Boolean = this@TaildotsVpnService.isLockdownEnabled.also {
                    lastKnownLockdown = it
                }
            },
            selfPackage = packageName,
            cacheFile = File(filesDir, "cache.db").path,
            tailscale = tailscale,
            companion = AndroidVpnCompanionGateway(applicationContext),
            onStopRequested = {
                mainHandler.post {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            },
        )
        scope.launch { runCatching { core.acquire(CoreController.Owner.Vpn) } }
        consumer = scope.launch {
            for (intent in commands) {
                runtime.handle(intent)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val command = intent.toVpnIntent()
        if (!startForegroundSafely(initialForegroundState(command.action))) {
            val current = stateStore.state.value
            stateStore.set(
                current.copy(
                    phase = VpnPhase.Off,
                    error = VPN_START_FAILED_MESSAGE,
                    pauseUntil = null,
                    pauseApprox = false,
                    applying = false,
                ),
            )
            notifier.cancelVpn()
            stopSelf()
            return START_NOT_STICKY
        }
        commands.trySend(command)
        return if (command.action == VpnAction.Disconnect) START_NOT_STICKY else START_STICKY
    }

    override fun onRevoke() {
        scope.launch { runtime.onRevoke() }
    }

    override fun onDestroy() {
        consumer?.cancel()
        commands.close()
        runBlocking(Dispatchers.IO) {
            runCatching { runtime.shutdown() }
            runCatching { core.release(CoreController.Owner.Vpn) }
        }
        scope.cancel()
        runCatching { tun?.close() }
        tun = null
        super.onDestroy()
    }

    override fun openTun(request: TunRequest): Int {
        if (prepare(this) != null) throw VpnTunException("VPN permission missing")
        val builder = Builder()
            .setSession("taildots")
            .setMetered(false)
            .setMtu(if (request.mtu > 0) request.mtu else 1500)
        request.addresses.forEach { (address, prefix) -> builder.addAddress(address, prefix) }
        request.dnsServers.forEach { builder.addDnsServer(it) }
        val routes = request.routes.ifEmpty {
            if (request.autoRoute) listOf("0.0.0.0" to 0) else emptyList()
        }
        routes.forEach { (address, prefix) -> builder.addRoute(address, prefix) }
        val excluded = (request.excludedPackages + packageName).distinct()
        if (!isLockdownEnabled) {
            excluded.forEach { pkg -> runCatching { builder.addDisallowedApplication(pkg) } }
        }
        request.allowedPackages.filter { it != packageName && it !in excluded }.forEach { pkg ->
            runCatching { builder.addAllowedApplication(pkg) }
        }
        val established = builder.establish() ?: throw VpnTunException("VPN permission revoked")
        val previous = tun
        tun = established
        runCatching { previous?.close() }
        return established.fd
    }

    override fun closeTunnel() {
        runCatching { tun?.close() }
        tun = null
    }

    override fun protectSocket(fd: Int): Boolean = protect(fd)

    private fun startForegroundSafely(state: VpnState): Boolean {
        val notification = notifier.vpnNotification(state, System.currentTimeMillis())
        val type = foregroundServiceTypeForSdk(Build.VERSION.SDK_INT)
        return runCatching {
            if (type != 0) {
                startForeground(NotificationChannels.VPN_NOTIFICATION_ID, notification, type)
            } else {
                startForeground(NotificationChannels.VPN_NOTIFICATION_ID, notification)
            }
        }.isSuccess
    }

    private fun initialForegroundState(action: VpnAction): VpnState {
        val current = stateStore.state.value
        val connectingActions = action == VpnAction.Connect || action == VpnAction.Resume ||
            action == VpnAction.Restore || action == VpnAction.ResumeAlarm
        if (!connectingActions) return current
        return if (current.phase == VpnPhase.Paused) current else current.copy(phase = VpnPhase.Connecting, applying = false)
    }

    private fun Intent?.toVpnIntent(): VpnIntent {
        val action = when (this?.action) {
            ACTION_CONNECT -> VpnAction.Connect
            ACTION_DISCONNECT -> VpnAction.Disconnect
            ACTION_PAUSE -> VpnAction.Pause
            ACTION_RESUME -> VpnAction.Resume
            ACTION_RELOAD -> VpnAction.Reload
            ACTION_RESUME_ALARM -> VpnAction.ResumeAlarm
            ACTION_FLAGS -> VpnAction.Flags
            ACTION_RESTORE -> VpnAction.Restore
            else -> VpnAction.Restore
        }
        val commandId = this?.getLongExtra(EXTRA_COMMAND_ID, 0L)?.takeIf { it > 0L }
        val pauseMinutes = this?.getIntExtra(EXTRA_PAUSE_MINUTES, -1)?.takeIf { it > 0 }
        val pauseId = this?.getLongExtra(EXTRA_PAUSE_ID, -1L)?.takeIf { it > 0L }
        val wakeElapsed = this?.getLongExtra(EXTRA_WAKE_ELAPSED, -1L)?.takeIf { it > 0L }
        return VpnIntent(
            action = action,
            commandId = commandId,
            pauseMinutes = pauseMinutes,
            pauseId = pauseId,
            wakeElapsedMs = wakeElapsed,
        )
    }

    companion object {
        const val ACTION_CONNECT = "app.taildots.vpn.action.CONNECT"
        const val ACTION_DISCONNECT = "app.taildots.vpn.action.DISCONNECT"
        const val ACTION_PAUSE = "app.taildots.vpn.action.PAUSE"
        const val ACTION_RESUME = "app.taildots.vpn.action.RESUME"
        const val ACTION_RELOAD = "app.taildots.vpn.action.RELOAD"
        const val ACTION_RESTORE = "app.taildots.vpn.action.RESTORE"
        const val ACTION_RESUME_ALARM = "app.taildots.vpn.action.RESUME_ALARM"
        const val ACTION_FLAGS = "app.taildots.vpn.action.FLAGS"
        const val EXTRA_COMMAND_ID = "command_id"
        const val EXTRA_PAUSE_MINUTES = "pause_minutes"
        const val EXTRA_PAUSE_ID = "pause_id"
        const val EXTRA_WAKE_ELAPSED = "wake_elapsed"
        private const val VPN_START_FAILED_MESSAGE = "Couldn't start the VPN service. Check VPN permission and try again."

        @Volatile
        var lastKnownLockdown: Boolean = false

        fun resumeAlarmIntent(context: Context, pauseId: Long, wakeElapsedMs: Long): Intent =
            Intent(context, TaildotsVpnService::class.java).apply {
                action = ACTION_RESUME_ALARM
                putExtra(EXTRA_PAUSE_ID, pauseId)
                putExtra(EXTRA_WAKE_ELAPSED, wakeElapsedMs)
            }

        fun foregroundServiceTypeForSdk(sdk: Int): Int =
            if (sdk >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED else 0
    }
}