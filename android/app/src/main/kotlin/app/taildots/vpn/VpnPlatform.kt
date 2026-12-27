package app.taildots.vpn

import android.content.Context
import android.content.Intent
import android.net.VpnService
import androidx.core.content.ContextCompat
import app.taildots.notifications.TaildotsNotifier

class AndroidVpnNotifier(private val notifier: TaildotsNotifier) : VpnNotifier {
    override fun publish(state: VpnState, nowMs: Long) {
        if (state.phase == VpnPhase.Off) notifier.cancelVpn() else notifier.notifyVpn(state, nowMs)
    }

    override fun alertError(message: String) {
        notifier.notifyVpnError(message)
    }

    override fun cancel() {
        notifier.cancelVpn()
    }
}

class AndroidVpnConsentGateway(context: Context) : VpnConsentGateway, VpnConsentChecker {
    private val appContext = context.applicationContext

    override fun prepareIntent(): Intent? = VpnService.prepare(appContext)

    override fun hasConsent(): Boolean = VpnService.prepare(appContext) == null

    override fun lockdown(): Boolean = TaildotsVpnService.lastKnownLockdown
}

class AndroidVpnServiceLauncher(context: Context) : VpnServiceLauncher {
    private val appContext = context.applicationContext

    override fun start(command: VpnCommandRequest): Boolean = runCatching {
        val intent = Intent(appContext, TaildotsVpnService::class.java).apply {
            action = when (command.action) {
                VpnAction.Connect -> TaildotsVpnService.ACTION_CONNECT
                VpnAction.Disconnect -> TaildotsVpnService.ACTION_DISCONNECT
                VpnAction.Pause -> TaildotsVpnService.ACTION_PAUSE
                VpnAction.Resume -> TaildotsVpnService.ACTION_RESUME
                VpnAction.Reload -> TaildotsVpnService.ACTION_RELOAD
                VpnAction.Restore -> TaildotsVpnService.ACTION_RESTORE
                VpnAction.Flags -> TaildotsVpnService.ACTION_FLAGS
                VpnAction.ResumeAlarm -> TaildotsVpnService.ACTION_RESUME_ALARM
                VpnAction.Revoke -> TaildotsVpnService.ACTION_DISCONNECT
            }
            putExtra(TaildotsVpnService.EXTRA_COMMAND_ID, command.commandId)
            command.pauseMinutes?.let { putExtra(TaildotsVpnService.EXTRA_PAUSE_MINUTES, it) }
        }
        ContextCompat.startForegroundService(appContext, intent)
        true
    }.getOrDefault(false)
}