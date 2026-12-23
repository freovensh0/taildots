package app.taildots.service

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.SharedPreferences
import android.os.Build
import android.os.IBinder
import androidx.core.content.ContextCompat
import app.taildots.core.ConnectionState
import app.taildots.core.CoreController
import app.taildots.core.CoreStatus
import app.taildots.core.IncomingPairRequest
import app.taildots.core.IncomingShellApproval
import app.taildots.data.repository.SettingsRepository
import app.taildots.data.repository.TailnetRepository
import app.taildots.notifications.NotificationChannels
import app.taildots.notifications.TaildotsNotifier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

class TaildotsService : Service(), KoinComponent {
    private val core: CoreController by inject()
    private val repository: TailnetRepository by inject()
    private val settingsRepository: SettingsRepository by inject()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var notifier: TaildotsNotifier
    private lateinit var preferences: SharedPreferences
    private var pollJob: Job? = null

    @Volatile
    private var notificationsEnabled = true

    private var lastStatusLabel: String? = null
    private val notifiedPairs = mutableSetOf<String>()
    private val notifiedShell = mutableSetOf<String>()
    private val seenInbox = linkedSetOf<String>()
    private var lastClipboardSignature: String? = null

    override fun onCreate() {
        super.onCreate()
        notifier = TaildotsNotifier(this)
        preferences = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        seenInbox += preferences.getStringSet(KEY_SEEN_INBOX, emptySet()).orEmpty()
        startForegroundSafely("Starting")
        scope.launch {
            settingsRepository.settings.collect { value ->
                notificationsEnabled = value.notificationsEnabled
            }
        }
        pollJob = scope.launch { runLoop() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        pollJob?.cancel()
        scope.cancel()
        runBlocking(Dispatchers.IO) {
            runCatching { core.release(CoreController.Owner.Service) }
        }
        super.onDestroy()
    }

    private suspend fun runLoop() {
        while (scope.isActive) {
            val acquired = core.acquire(CoreController.Owner.Service)
            if (acquired.isFailure) {
                notifier.notifyService("Core error")
                delay(3000)
                continue
            }
            break
        }
        while (scope.isActive) {
            pollOnce()
            delay(POLL_INTERVAL_MS)
        }
    }

    private suspend fun pollOnce() {
        repository.status().onSuccess { status -> updateServiceNotification(status) }
        repository.incomingPairs().onSuccess { requests -> handleIncomingPairs(requests) }
        repository.incomingShellApprovals().onSuccess { requests -> handleIncomingShell(requests) }
        repository.inbox().onSuccess { items ->
            val unseen = items.filter { it.isReceived && it.id !in seenInbox }
            if (unseen.isNotEmpty()) {
                if (notificationsEnabled) {
                    unseen.forEach { item -> notifier.notifyInboxItem(item) }
                }
                unseen.forEach { seenInbox += it.id }
                trimSeenInbox()
                preferences.edit().putStringSet(KEY_SEEN_INBOX, HashSet(seenInbox)).apply()
            }
        }
        repository.pendingClipboard().onSuccess { pending ->
            if (!pending.isEmpty) {
                val signature = "${pending.sender}:${pending.text.length}:${pending.text.hashCode()}"
                if (signature != lastClipboardSignature) {
                    lastClipboardSignature = signature
                    if (notificationsEnabled) {
                        notifier.notifyClipboard(pending.text, pending.sender)
                    }
                }
            } else if (lastClipboardSignature != null) {
                lastClipboardSignature = null
                notifier.cancelClipboard()
            }
        }
    }

    private fun handleIncomingPairs(requests: List<IncomingPairRequest>) {
        val activeIds = requests.map { it.requestId }.toSet()
        requests.forEach { request ->
            if (notifiedPairs.add(request.requestId) && notificationsEnabled) {
                notifier.notifyPairingRequest(request)
            }
        }
        val stale = notifiedPairs.filter { it !in activeIds }
        stale.forEach { id ->
            notifiedPairs.remove(id)
            notifier.cancelPairingRequest(id)
        }
    }

    private fun handleIncomingShell(requests: List<IncomingShellApproval>) {
        val activeIds = requests.map { it.approvalId }.toSet()
        requests.forEach { request ->
            if (notifiedShell.add(request.approvalId) && notificationsEnabled) {
                notifier.notifyShellRequest(request)
            }
        }
        val stale = notifiedShell.filter { it !in activeIds }
        stale.forEach { id ->
            notifiedShell.remove(id)
            notifier.cancelShellRequest(id)
        }
    }

    private fun updateServiceNotification(status: CoreStatus) {
        val label = when (status.connectionState) {
            ConnectionState.Running -> "Connected"
            ConnectionState.Connecting -> "Connecting"
            ConnectionState.NeedsLogin -> "Sign in required"
            ConnectionState.OfflineError -> "Offline, reconnecting"
            ConnectionState.Starting -> "Starting"
            ConnectionState.Stopped -> "Stopped"
            ConnectionState.Unknown -> if (status.error != null) "Error" else "Starting"
        }
        if (label != lastStatusLabel) {
            lastStatusLabel = label
            notifier.notifyService(label)
        }
    }

    private fun trimSeenInbox() {
        while (seenInbox.size > MAX_SEEN_INBOX) {
            val first = seenInbox.firstOrNull() ?: break
            seenInbox.remove(first)
        }
    }

    private fun startForegroundSafely(label: String) {
        val notification = notifier.serviceNotification(label)
        lastStatusLabel = label
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(
                NotificationChannels.SERVICE_NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            startForeground(NotificationChannels.SERVICE_NOTIFICATION_ID, notification)
        }
    }

    companion object {
        const val ACTION_STOP = "app.taildots.action.STOP_SERVICE"
        private const val POLL_INTERVAL_MS = 1500L
        private const val PREFS_NAME = "taildots_service"
        private const val KEY_SEEN_INBOX = "seen_inbox_ids"
        private const val MAX_SEEN_INBOX = 300

        fun start(context: Context) {
            val intent = Intent(context, TaildotsService::class.java)
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, TaildotsService::class.java))
        }
    }
}
