package app.taildots.vpn

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.provider.Settings
import androidx.core.content.ContextCompat

// Derived from Unbraid PauseNote, GPL-3.0-or-later.

const val PAUSE_MINUTES_5 = 5
const val PAUSE_MINUTES_15 = 15
const val PAUSE_MINUTES_60 = 60

data class VpnPauseMark(
    val pauseId: Long,
    val deadlineEpochMs: Long,
    val wakeElapsedMs: Long,
    val bootCount: Int,
    val exact: Boolean,
)

interface VpnPauseMarkers {
    fun save(mark: VpnPauseMark)
    fun clear()
    fun load(): VpnPauseMark?
}

interface VpnClock {
    fun nowMs(): Long
    fun elapsedMs(): Long
    fun bootCount(): Int
}

class AndroidVpnClock(context: Context) : VpnClock {
    private val appContext = context.applicationContext
    override fun nowMs(): Long = System.currentTimeMillis()
    override fun elapsedMs(): Long = SystemClock.elapsedRealtime()
    override fun bootCount(): Int = runCatching {
        Settings.Global.getInt(appContext.contentResolver, Settings.Global.BOOT_COUNT, -1)
    }.getOrDefault(-1)
}

class SystemVpnClock(private val contextProvider: () -> Context) : VpnClock {
    private val appContext by lazy { contextProvider().applicationContext }
    override fun nowMs(): Long = System.currentTimeMillis()
    override fun elapsedMs(): Long = SystemClock.elapsedRealtime()
    override fun bootCount(): Int = runCatching {
        Settings.Global.getInt(appContext.contentResolver, Settings.Global.BOOT_COUNT, -1)
    }.getOrDefault(-1)
}

class SharedPrefsVpnPauseMarkers(
    context: Context,
    private val clock: VpnClock,
) : VpnPauseMarkers {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun save(mark: VpnPauseMark) {
        prefs.edit()
            .putBoolean(KEY_ON, true)
            .putLong(KEY_PAUSE_ID, mark.pauseId)
            .putLong(KEY_DEADLINE, mark.deadlineEpochMs)
            .putLong(KEY_WAKE, mark.wakeElapsedMs)
            .putInt(KEY_BOOT, mark.bootCount)
            .putBoolean(KEY_EXACT, mark.exact)
            .commit()
    }

    override fun clear() {
        prefs.edit().clear().commit()
    }

    override fun load(): VpnPauseMark? {
        if (!prefs.getBoolean(KEY_ON, false)) return null
        val boot = prefs.getInt(KEY_BOOT, Int.MIN_VALUE)
        if (boot != clock.bootCount()) return null
        val pauseId = prefs.getLong(KEY_PAUSE_ID, -1L)
        val deadline = prefs.getLong(KEY_DEADLINE, -1L)
        val wake = prefs.getLong(KEY_WAKE, -1L)
        if (pauseId <= 0L || deadline <= 0L || wake <= 0L) return null
        return VpnPauseMark(
            pauseId = pauseId,
            deadlineEpochMs = deadline,
            wakeElapsedMs = wake,
            bootCount = boot,
            exact = prefs.getBoolean(KEY_EXACT, false),
        )
    }

    companion object {
        private const val PREFS_NAME = "taildots_vpn_pause"
        private const val KEY_ON = "on"
        private const val KEY_PAUSE_ID = "pause_id"
        private const val KEY_DEADLINE = "deadline"
        private const val KEY_WAKE = "wake"
        private const val KEY_BOOT = "boot"
        private const val KEY_EXACT = "exact"
    }
}

interface VpnResumeScheduler {
    fun schedule(pauseId: Long, wakeElapsedMs: Long): Boolean
    fun cancel()
}

class AlarmVpnResumeScheduler(context: Context) : VpnResumeScheduler {
    private val appContext = context.applicationContext
    private val alarmManager = appContext.getSystemService(AlarmManager::class.java)

    override fun schedule(pauseId: Long, wakeElapsedMs: Long): Boolean {
        val manager = alarmManager ?: return false
        val pending = resumePendingIntent(pauseId, wakeElapsedMs)
        val exact = manager.canScheduleExactAlarms() &&
            runCatching {
                manager.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, wakeElapsedMs, pending)
            }.isSuccess
        if (exact) return true
        runCatching { manager.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, wakeElapsedMs, pending) }
        return false
    }

    override fun cancel() {
        val manager = alarmManager ?: return
        val intent = Intent(appContext, VpnResumeReceiver::class.java).setAction(ACTION_RESUME_ALARM)
        val pending = PendingIntent.getBroadcast(
            appContext,
            REQUEST_CODE,
            intent,
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
        )
        if (pending != null) {
            runCatching { manager.cancel(pending) }
        }
    }

    private fun resumePendingIntent(pauseId: Long, wakeElapsedMs: Long): PendingIntent {
        val intent = Intent(appContext, VpnResumeReceiver::class.java).apply {
            action = ACTION_RESUME_ALARM
            putExtra(EXTRA_PAUSE_ID, pauseId)
            putExtra(EXTRA_WAKE_ELAPSED, wakeElapsedMs)
        }
        return PendingIntent.getBroadcast(
            appContext,
            REQUEST_CODE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    companion object {
        const val ACTION_RESUME_ALARM = "app.taildots.action.VPN_RESUME_ALARM"
        const val EXTRA_PAUSE_ID = "pause_id"
        const val EXTRA_WAKE_ELAPSED = "wake_elapsed"
        private const val REQUEST_CODE = 63
    }
}

class VpnResumeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != AlarmVpnResumeScheduler.ACTION_RESUME_ALARM) return
        val pauseId = intent.getLongExtra(AlarmVpnResumeScheduler.EXTRA_PAUSE_ID, -1L)
        val wakeElapsed = intent.getLongExtra(AlarmVpnResumeScheduler.EXTRA_WAKE_ELAPSED, -1L)
        if (pauseId <= 0L || wakeElapsed <= 0L) return
        runCatching {
            val serviceIntent = TaildotsVpnService.resumeAlarmIntent(context, pauseId, wakeElapsed)
            ContextCompat.startForegroundService(context, serviceIntent)
        }
    }
}