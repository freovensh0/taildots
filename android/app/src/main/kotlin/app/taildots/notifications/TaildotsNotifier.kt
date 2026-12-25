package app.taildots.notifications

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import app.taildots.MainActivity
import app.taildots.R
import app.taildots.core.InboxItem
import app.taildots.core.IncomingPairRequest
import app.taildots.core.IncomingShellApproval
import app.taildots.presentation.common.NavRoutes
import app.taildots.vpn.TaildotsVpnService
import app.taildots.vpn.VpnPhase
import app.taildots.vpn.VpnState
import java.text.DateFormat
import java.util.Date

object NotificationChannels {
    const val SERVICE = "taildots_service"
    const val INBOX = "taildots_inbox"
    const val PAIRING = "taildots_pairing"
    const val CLIPBOARD = "taildots_clipboard"
    const val SHELL = "taildots_shell"
    const val VPN = "taildots_vpn"

    const val SERVICE_NOTIFICATION_ID = 1001
    const val CLIPBOARD_NOTIFICATION_ID = 1002
    const val VPN_NOTIFICATION_ID = 1101
    const val VPN_ERROR_NOTIFICATION_ID = 1102
    const val INBOX_NOTIFICATION_BASE = 3000
    const val PAIRING_NOTIFICATION_BASE = 2000
    const val SHELL_NOTIFICATION_BASE = 4000

    fun ensure(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val service = NotificationChannel(SERVICE, "Connection", NotificationManager.IMPORTANCE_LOW).apply {
            description = "Ongoing tailnet connection status"
            setShowBadge(false)
            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        }
        val inbox = NotificationChannel(INBOX, "Incoming items", NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = "Alerts when a paired device sends a text, image or file"
            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        }
        val pairing = NotificationChannel(PAIRING, "Pairing requests", NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = "Alerts when a tailnet device asks to pair"
            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        }
        val clipboard = NotificationChannel(CLIPBOARD, "Clipboard", NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = "Alerts for clipboard text received while in the background"
            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        }
        val shell = NotificationChannel(SHELL, "Shell requests", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Alerts when a paired device requests remote shell access"
            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        }
        val vpn = NotificationChannel(VPN, "VPN", NotificationManager.IMPORTANCE_LOW).apply {
            description = "Ongoing VPN connection status"
            setShowBadge(false)
            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        }
        manager.createNotificationChannels(listOf(service, inbox, pairing, clipboard, shell, vpn))
    }
}

class TaildotsNotifier(context: Context) {
    private val appContext = context.applicationContext
    private val manager = appContext.getSystemService(NotificationManager::class.java)

    init {
        NotificationChannels.ensure(appContext)
    }

    fun serviceNotification(stateLabel: String): Notification {
        val contentIntent = openAppIntent()
        return NotificationCompat.Builder(appContext, NotificationChannels.SERVICE)
            .setSmallIcon(R.drawable.ic_taildots_notification)
            .setContentTitle(appContext.getString(R.string.app_name))
            .setContentText(stateLabel)
            .setContentIntent(contentIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .build()
    }

    fun notifyService(stateLabel: String) {
        val notification = serviceNotification(stateLabel)
        runCatching { manager?.notify(NotificationChannels.SERVICE_NOTIFICATION_ID, notification) }
    }

    fun notifyInboxItem(item: InboxItem) {
        if (!canPost()) return
        val safeName = item.name.orEmpty()
        val detail = when (item.kind) {
            "text" -> "Text"
            "image" -> if (safeName.isBlank()) "Image" else "Image: $safeName"
            else -> if (safeName.isBlank()) "File" else "File: $safeName"
        }
        val title = item.peerName.ifBlank { "New item" }
        val notification = NotificationCompat.Builder(appContext, NotificationChannels.INBOX)
            .setSmallIcon(R.drawable.ic_taildots_notification)
            .setContentTitle(title)
            .setContentText(detail)
            .setContentIntent(openTabIntent(MainActivity.TAB_INBOX, requestCode = 20))
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .build()
        val id = NotificationChannels.INBOX_NOTIFICATION_BASE + (item.id.hashCode() and 0x3FF)
        runCatching { manager?.notify(id, notification) }
    }

    fun notifyPairingRequest(request: IncomingPairRequest) {
        if (!canPost()) return
        val title = request.name.ifBlank { "Unknown device" }
        val notification = NotificationCompat.Builder(appContext, NotificationChannels.PAIRING)
            .setSmallIcon(R.drawable.ic_taildots_notification)
            .setContentTitle("Pairing request")
            .setContentText(title)
            .setContentIntent(openTabIntent(MainActivity.TAB_DEVICES, requestCode = 21))
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .build()
        val id = pairingId(request.requestId)
        runCatching { manager?.notify(id, notification) }
    }

    fun cancelPairingRequest(requestId: String) {
        runCatching { manager?.cancel(pairingId(requestId)) }
    }

    fun notifyShellRequest(approval: IncomingShellApproval) {
        if (!canPost()) return
        val device = approval.name.ifBlank { "Paired device" }
        val kindLabel = if (approval.isExec) "Run command" else "Open shell"
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val approveIntent = Intent(appContext, MainActivity::class.java).apply {
            action = MainActivity.ACTION_SHELL_APPROVAL
            putExtra(MainActivity.EXTRA_SHELL_REQUEST_ID, approval.approvalId)
            putExtra(MainActivity.EXTRA_SHELL_APPROVE, true)
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val denyIntent = Intent(appContext, MainActivity::class.java).apply {
            action = MainActivity.ACTION_SHELL_APPROVAL
            putExtra(MainActivity.EXTRA_SHELL_REQUEST_ID, approval.approvalId)
            putExtra(MainActivity.EXTRA_SHELL_APPROVE, false)
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val approvePending = PendingIntent.getActivity(appContext, 40 + shellId(approval.approvalId), approveIntent, flags)
        val denyPending = PendingIntent.getActivity(appContext, 50 + shellId(approval.approvalId), denyIntent, flags)
        val notification = NotificationCompat.Builder(appContext, NotificationChannels.SHELL)
            .setSmallIcon(R.drawable.ic_taildots_notification)
            .setContentTitle("Shell request")
            .setContentText("$device: $kindLabel")
            .setContentIntent(openTabIntent(MainActivity.TAB_TERMINAL, requestCode = 41))
            .addAction(R.drawable.ic_taildots_notification, "Deny", denyPending)
            .addAction(R.drawable.ic_taildots_notification, "Approve", approvePending)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .build()
        runCatching { manager?.notify(shellNotificationId(approval.approvalId), notification) }
    }

    fun cancelShellRequest(requestId: String) {
        runCatching { manager?.cancel(shellNotificationId(requestId)) }
    }

    fun notifyClipboard(text: String, sender: String) {
        if (!canPost() || text.isEmpty()) return
        val device = sender.ifBlank { "device" }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val copyIntent = Intent(appContext, MainActivity::class.java).apply {
            action = MainActivity.ACTION_COPY_CLIPBOARD
            putExtra(MainActivity.EXTRA_CLIPBOARD_TEXT, text)
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val copyPending = PendingIntent.getActivity(
            appContext,
            30,
            copyIntent,
            flags,
        )
        val notification = NotificationCompat.Builder(appContext, NotificationChannels.CLIPBOARD)
            .setSmallIcon(R.drawable.ic_taildots_notification)
            .setContentTitle("Clipboard from $device")
            .setContentIntent(openAppIntent(requestCode = 31))
            .addAction(R.drawable.ic_taildots_notification, "Copy", copyPending)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .build()
        runCatching { manager?.notify(NotificationChannels.CLIPBOARD_NOTIFICATION_ID, notification) }
    }

    fun cancelClipboard() {
        runCatching { manager?.cancel(NotificationChannels.CLIPBOARD_NOTIFICATION_ID) }
    }

    fun vpnNotification(state: VpnState, nowMs: Long): Notification {
        val builder = NotificationCompat.Builder(appContext, NotificationChannels.VPN)
            .setSmallIcon(R.drawable.ic_taildots_notification)
            .setContentTitle("VPN")
            .setContentText(vpnText(state, nowMs))
            .setContentIntent(openTabIntent(NavRoutes.VPN, requestCode = 70))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
        if (state.phase == VpnPhase.Paused) {
            builder.addAction(
                R.drawable.ic_taildots_notification,
                "Resume",
                vpnActionPendingIntent(TaildotsVpnService.ACTION_RESUME, 61),
            )
        }
        if (state.phase != VpnPhase.Off) {
            builder.addAction(
                R.drawable.ic_taildots_notification,
                "Disconnect",
                vpnActionPendingIntent(TaildotsVpnService.ACTION_DISCONNECT, 62),
            )
        }
        return builder.build()
    }

    fun notifyVpn(state: VpnState, nowMs: Long) {
        val notification = vpnNotification(state, nowMs)
        runCatching { manager?.notify(NotificationChannels.VPN_NOTIFICATION_ID, notification) }
    }

    fun cancelVpn() {
        runCatching { manager?.cancel(NotificationChannels.VPN_NOTIFICATION_ID) }
    }

    fun notifyVpnError(message: String) {
        val notification = NotificationCompat.Builder(appContext, NotificationChannels.VPN)
            .setSmallIcon(R.drawable.ic_taildots_notification)
            .setContentTitle("VPN")
            .setContentText(vpnSummary(message))
            .setContentIntent(openTabIntent(NavRoutes.VPN, requestCode = 70))
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .build()
        runCatching { manager?.notify(NotificationChannels.VPN_ERROR_NOTIFICATION_ID, notification) }
    }

    private fun vpnText(state: VpnState, nowMs: Long): String = when (state.phase) {
        VpnPhase.Connecting -> "Connecting…"
        VpnPhase.On -> "On"
        VpnPhase.Off -> "Off"
        VpnPhase.Blocked -> "Blocked: ${vpnSummary(state.error ?: "apps are offline")}"
        VpnPhase.Error -> "Error: ${vpnSummary(state.error ?: "VPN failed")}"
        VpnPhase.Paused -> vpnPausedText(state, nowMs)
    }

    private fun vpnPausedText(state: VpnState, nowMs: Long): String {
        val deadline = state.pauseUntil
        if (deadline == null) return "Paused"
        val at = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(deadline))
        val remaining = pauseRemainingText(deadline, nowMs)
        val about = if (state.pauseApprox) "about " else ""
        val base = "Paused until $about$at ($remaining left)"
        return if (state.lockdown) {
            "$base. Block connections without VPN is on; apps may stay offline."
        } else {
            base
        }
    }

    fun pauseRemainingText(deadlineMs: Long, nowMs: Long): String {
        val seconds = ((deadlineMs - nowMs).coerceAtLeast(0L)) / 1000L
        val minutes = seconds / 60L
        val rest = seconds % 60L
        return if (minutes > 0) "${minutes}m ${rest}s" else "${rest}s"
    }

    private fun vpnSummary(text: String): String =
        text.replace('\n', ' ').trim().take(120).ifEmpty { "VPN error" }

    private fun vpnActionPendingIntent(action: String, requestCode: Int): PendingIntent {
        val intent = Intent(appContext, TaildotsVpnService::class.java).setAction(action)
        return PendingIntent.getService(
            appContext,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    fun canPost(): Boolean {
        val granted = ContextCompat.checkSelfPermission(appContext, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        return granted && manager?.areNotificationsEnabled() != false
    }

    private fun openAppIntent(requestCode: Int = 10): PendingIntent {
        val intent = Intent(appContext, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        return PendingIntent.getActivity(
            appContext,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun openTabIntent(tab: String, requestCode: Int): PendingIntent {
        val intent = Intent(appContext, MainActivity::class.java).apply {
            action = MainActivity.ACTION_OPEN_TAB
            putExtra(MainActivity.EXTRA_TAB, tab)
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        return PendingIntent.getActivity(
            appContext,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun pairingId(requestId: String): Int =
        NotificationChannels.PAIRING_NOTIFICATION_BASE + (requestId.hashCode() and 0x3FF)

    private fun shellId(requestId: String): Int = (requestId.hashCode() and 0x1FF)

    private fun shellNotificationId(requestId: String): Int =
        NotificationChannels.SHELL_NOTIFICATION_BASE + shellId(requestId)
}
