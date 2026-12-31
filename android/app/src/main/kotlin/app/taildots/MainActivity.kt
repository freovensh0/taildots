package app.taildots

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.Lifecycle
import app.taildots.core.CoreController
import app.taildots.data.repository.TailnetRepository
import app.taildots.notifications.TaildotsNotifier
import app.taildots.platform.ClipboardForegroundController
import app.taildots.platform.DeepLinkBus
import app.taildots.platform.ShareIntentReader
import app.taildots.platform.SharePayloadStore
import app.taildots.ui.TaildotsRoot
import app.taildots.ui.theme.TaildotsTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.koin.android.ext.android.inject

class MainActivity : ComponentActivity() {
    private val coreController: CoreController by inject()
    private val repository: TailnetRepository by inject()
    private val clipboardController: ClipboardForegroundController by inject()
    private val sharePayloadStore: SharePayloadStore by inject()
    private val shareIntentReader: ShareIntentReader by inject()
    private val deepLinkBus: DeepLinkBus by inject()
    private val notifier: TaildotsNotifier by inject()

    private val coreScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val coreLifecycleMutex = Mutex()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        handleIntent(intent)
        setContent {
            TaildotsTheme {
                TaildotsRoot()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        runCatching { org.koin.core.context.GlobalContext.get().get<app.taildots.vpn.AutoSwitchCoordinator>().onResume() }
        clipboardController.start()
        coreScope.launch {
            coreLifecycleMutex.withLock {
                coreController.acquire(CoreController.Owner.App)
            }
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                clipboardController.syncForeground()
            }
        }
    }

    override fun onPause() {
        clipboardController.stop()
        if (!isChangingConfigurations) {
            coreScope.launch {
                coreLifecycleMutex.withLock {
                    coreController.release(CoreController.Owner.App)
                }
            }
        }
        super.onPause()
    }

    private fun handleIntent(intent: Intent?) {
        if (intent == null) return
        when (intent.action) {
            Intent.ACTION_SEND -> {
                val shared = Intent(intent)
                consumeIntent(intent)
                coreScope.launch {
                    val payload = shareIntentReader.read(shared)
                    if (payload != null) {
                        sharePayloadStore.offer(payload)
                        deepLinkBus.openTab(TAB_SEND)
                    }
                }
            }
            ACTION_OPEN_TAB -> {
                val tab = intent.getStringExtra(EXTRA_TAB)
                consumeIntent(intent)
                if (tab != null) deepLinkBus.openTab(tab)
            }
            ACTION_COPY_CLIPBOARD -> {
                val text = intent.getStringExtra(EXTRA_CLIPBOARD_TEXT).orEmpty()
                consumeIntent(intent)
                if (text.isNotEmpty()) {
                    clipboardController.copyFromNotification(text)
                    notifier.cancelClipboard()
                    deepLinkBus.openTab(TAB_INBOX)
                }
            }
            app.taildots.vpn.ProfileShortcuts.ACTION_OPEN_PROFILE -> {
                val id = intent.getStringExtra(app.taildots.vpn.ProfileShortcuts.EXTRA_PROFILE_ID)
                consumeIntent(intent)
                deepLinkBus.openProfile(id)
            }
            app.taildots.vpn.Widgets.ACTION_OPEN_PROFILES -> {
                consumeIntent(intent)
                deepLinkBus.openProfile(null)
            }
            app.taildots.vpn.Widgets.ACTION_OPEN_ROUTES -> {
                consumeIntent(intent)
                deepLinkBus.openVpnRoutes()
            }
            app.taildots.vpn.Widgets.ACTION_OPEN_VPN -> {
                consumeIntent(intent)
                deepLinkBus.openTab(TAB_SETTINGS)
                deepLinkBus.openTab("vpn")
            }
            app.taildots.vpn.Widgets.ACTION_PAUSE_CONFIRM -> {
                consumeIntent(intent)
                runCatching {
                    startActivity(android.content.Intent(this, app.taildots.ui.vpn.PausePromptActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }
            ACTION_SHELL_APPROVAL -> {
                val requestId = intent.getStringExtra(EXTRA_SHELL_REQUEST_ID).orEmpty()
                val approve = intent.getBooleanExtra(EXTRA_SHELL_APPROVE, false)
                consumeIntent(intent)
                if (requestId.isNotEmpty()) {
                    deepLinkBus.openTab(TAB_TERMINAL)
                    deepLinkBus.shellDecision(requestId, approve)
                }
            }
        }
    }

    private fun consumeIntent(intent: Intent) {
        intent.action = null
        intent.removeExtra(EXTRA_TAB)
        intent.removeExtra(EXTRA_CLIPBOARD_TEXT)
        intent.removeExtra(Intent.EXTRA_TEXT)
        intent.removeExtra(Intent.EXTRA_STREAM)
        intent.removeExtra(EXTRA_SHELL_REQUEST_ID)
        intent.removeExtra(EXTRA_SHELL_APPROVE)
        intent.removeExtra(app.taildots.vpn.ProfileShortcuts.EXTRA_PROFILE_ID)
    }

    companion object {
        const val ACTION_OPEN_TAB = "app.taildots.action.OPEN_TAB"
        const val ACTION_COPY_CLIPBOARD = "app.taildots.action.COPY_CLIPBOARD"
        const val ACTION_SHELL_APPROVAL = "app.taildots.action.SHELL_APPROVAL"
        const val EXTRA_TAB = "tab"
        const val EXTRA_CLIPBOARD_TEXT = "clipboard_text"
        const val EXTRA_SHELL_REQUEST_ID = "shell_request_id"
        const val EXTRA_SHELL_APPROVE = "shell_approve"

        const val TAB_DEVICES = "devices"
        const val TAB_SEND = "send"
        const val TAB_INBOX = "inbox"
        const val TAB_SETTINGS = "settings"
        const val TAB_TERMINAL = "terminal"
    }
}
