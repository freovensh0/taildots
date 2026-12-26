package app.taildots.vpn

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.taildots.MainActivity
import app.taildots.notifications.TaildotsNotifier
import app.taildots.presentation.common.NavRoutes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class VpnNotificationTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun notifier(): TaildotsNotifier = TaildotsNotifier(context)

    private fun notificationText(notification: Notification): String =
        notification.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()

    private fun actionTitle(action: Notification.Action): String = action.title?.toString().orEmpty()

    @Test
    fun statesRenderTextActionsAndOpenVpnPage() {
        val notifier = notifier()
        val now = 1_700_000_000_000L
        val on = notifier.vpnNotification(VpnState(phase = VpnPhase.On), now)
        assertEquals("On", notificationText(on))
        assertEquals(listOf("Disconnect"), on.actions.map(::actionTitle))
        val open = shadowOf(on.contentIntent).savedIntent
        assertEquals(MainActivity.ACTION_OPEN_TAB, open.action)
        assertEquals(NavRoutes.VPN, open.getStringExtra(MainActivity.EXTRA_TAB))
        val disconnect = shadowOf(on.actions.single().actionIntent).savedIntent
        assertEquals(TaildotsVpnService::class.java.name, disconnect.component?.className)
        assertEquals(TaildotsVpnService.ACTION_DISCONNECT, disconnect.action)

        val blocked = notifier.vpnNotification(
            VpnState(
                phase = VpnPhase.Blocked,
                error = "Route A can't be used. " + "x".repeat(200),
            ),
            now,
        )
        val blockedText = notificationText(blocked)
        assertTrue(blockedText.startsWith("Blocked: "))
        assertFalse(blockedText.contains("\n"))
        assertTrue(blockedText.length < 140)
        assertEquals(listOf("Disconnect"), blocked.actions.map(::actionTitle))

        val connecting = notifier.vpnNotification(VpnState(phase = VpnPhase.Connecting), now)
        assertEquals("Connecting…", notificationText(connecting))

        val error = notifier.vpnNotification(VpnState(phase = VpnPhase.Error, error = "VPN engine failed."), now)
        assertTrue(notificationText(error).startsWith("Error: "))
        assertEquals("Off", notificationText(notifier.vpnNotification(VpnState(phase = VpnPhase.Off), now)))
    }

    @Test
    fun pausedNotificationShowsDeadlineRemainingResumeAndDisconnect() {
        val notifier = notifier()
        val now = 1_700_000_000_000L
        val deadline = now + 4 * 60_000L
        val paused = notifier.vpnNotification(
            VpnState(phase = VpnPhase.Paused, pauseUntil = deadline, pauseApprox = true),
            now,
        )
        val text = notificationText(paused)
        assertTrue(text.contains("Paused until about "))
        assertTrue(text.contains("4m 0s left"))
        assertEquals(listOf("Resume", "Disconnect"), paused.actions.map(::actionTitle))
        val lockedPaused = notifier.vpnNotification(
            VpnState(phase = VpnPhase.Paused, pauseUntil = deadline, pauseApprox = true, lockdown = true),
            now,
        )
        assertTrue(notificationText(lockedPaused).contains("Block connections without VPN is on"))
        val resume = shadowOf(paused.actions.first().actionIntent).savedIntent
        assertEquals(TaildotsVpnService::class.java.name, resume.component?.className)
        assertEquals(TaildotsVpnService.ACTION_RESUME, resume.action)
        val disconnect = shadowOf(paused.actions.last().actionIntent).savedIntent
        assertEquals(TaildotsVpnService.ACTION_DISCONNECT, disconnect.action)
    }

    @Test
    fun blockedNotificationOmitsTailscaleSecretsNodeIdsAndConfigDetails() {
        val notifier = notifier()
        val now = 1_700_000_000_000L
        val blocked = notifier.vpnNotification(
            VpnState(
                phase = VpnPhase.Blocked,
                error = "Couldn't switch profile. The Tailscale exit node preference couldn't be applied or restored. " +
                    "Apps stay offline because the previous Tailscale exit node preference couldn't be restored.",
            ),
            now,
        )
        val text = notificationText(blocked)
        assertTrue(text.startsWith("Blocked: "))
        for (forbidden in listOf(
            "ephemeral-proxy-secret",
            "127.0.0.1",
            "tsnet",
            "tskey-auth",
            "home-ts",
            "ts-tailnet-dns",
            "ts-exit-dns",
            "exit-node-1",
        )) {
            assertFalse("notification leaked $forbidden", text.contains(forbidden))
        }
        assertEquals(listOf("Disconnect"), blocked.actions.map(::actionTitle))
    }

    @Test
    fun notifyVpnAndCancelUseDedicatedVpnNotificationId() {
        val notifier = notifier()
        val manager = context.getSystemService(NotificationManager::class.java)
        notifier.notifyVpn(VpnState(phase = VpnPhase.On), 1_700_000_000_000L)
        val shadowManager = shadowOf(manager)
        assertNotNull(shadowManager.getNotification(NotificationChannelsIds.VPN_NOTIFICATION_ID))
        notifier.cancelVpn()
        assertEquals(null, shadowManager.getNotification(NotificationChannelsIds.VPN_NOTIFICATION_ID))
    }

    private object NotificationChannelsIds {
        const val VPN_NOTIFICATION_ID = app.taildots.notifications.NotificationChannels.VPN_NOTIFICATION_ID
    }
}