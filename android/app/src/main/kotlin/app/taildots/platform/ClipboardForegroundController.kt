package app.taildots.platform

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.SystemClock
import app.taildots.core.CoreErrors
import app.taildots.data.repository.TailnetRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class ClipboardForegroundController(
    context: Context,
    private val repository: TailnetRepository,
) {
    private val appContext = context.applicationContext
    private val clipboard: ClipboardManager? = appContext.getSystemService(ClipboardManager::class.java)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    private var active = false
    private var pollingJob: Job? = null
    private var lastWrittenText: String? = null
    private var lastWrittenAt = 0L

    private val listener = ClipboardManager.OnPrimaryClipChangedListener { onLocalClipChanged() }

    fun start() {
        val manager = clipboard
        if (manager == null) {
            _error.value = "Clipboard is unavailable on this device."
            return
        }
        if (active) return
        active = true
        manager.addPrimaryClipChangedListener(listener)
        scope.launch { repository.setClipboardForeground(true) }
        pollingJob = scope.launch {
            while (isActive && active) {
                drainWrites()
                delay(300)
            }
        }
    }

    fun stop() {
        if (!active) return
        active = false
        pollingJob?.cancel()
        pollingJob = null
        clipboard?.removePrimaryClipChangedListener(listener)
        scope.launch { repository.setClipboardForeground(false) }
    }

    fun syncForeground() {
        if (!active) return
        scope.launch { repository.setClipboardForeground(true) }
    }

    fun clearError() {
        _error.value = null
    }

    fun copyFromNotification(text: String) {
        if (text.isEmpty()) return
        writeClipboard(text)
        scope.launch { repository.clearPendingClipboard() }
    }

    private suspend fun drainWrites() {
        var drained = 0
        while (drained < 8) {
            val next = repository.takeClipboardWrite()
            if (next.isEmpty()) break
            writeClipboard(next)
            drained += 1
        }
    }

    private fun writeClipboard(text: String) {
        val manager = clipboard ?: return
        try {
            manager.setPrimaryClip(ClipData.newPlainText("taildots", text))
            lastWrittenText = text
            lastWrittenAt = SystemClock.elapsedRealtime()
        } catch (denied: SecurityException) {
            _error.value = "Clipboard access was denied."
        } catch (error: Throwable) {
            _error.value = "Clipboard is unavailable right now."
        }
    }

    private fun onLocalClipChanged() {
        if (!active) return
        val manager = clipboard ?: return
        val text = try {
            val clip = manager.primaryClip
            if (clip == null || clip.itemCount == 0) {
                null
            } else {
                clip.getItemAt(0).coerceToText(appContext)?.toString()
            }
        } catch (denied: SecurityException) {
            _error.value = "Clipboard access was denied."
            null
        } catch (error: Throwable) {
            _error.value = "Clipboard is unavailable right now."
            null
        }
        if (text.isNullOrEmpty()) return
        val elapsed = SystemClock.elapsedRealtime() - lastWrittenAt
        if (text == lastWrittenText && elapsed < 2000L) return
        scope.launch {
            repository.localClipboardChanged(text).onFailure { error ->
                _error.value = CoreErrors.clipboardMessage(error)
            }
        }
    }
}
