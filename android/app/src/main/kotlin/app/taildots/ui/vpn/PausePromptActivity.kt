package app.taildots.ui.vpn

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import app.taildots.ui.components.PillButton
import app.taildots.ui.components.PillStyle
import app.taildots.ui.theme.LocalTaildotsColors
import app.taildots.ui.theme.TaildotsTheme
import app.taildots.ui.theme.TaildotsStyles
import app.taildots.vpn.PAUSE_MINUTES_15
import app.taildots.vpn.VpnController
import app.taildots.vpn.VpnPhase
import app.taildots.vpn.VpnStateStore
import app.taildots.vpn.Widgets
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.koin.core.context.GlobalContext

class PausePromptActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val stateStore = runCatching { GlobalContext.get().get<VpnStateStore>() }.getOrNull()
        val controller = runCatching { GlobalContext.get().get<VpnController>() }.getOrNull()
        if (stateStore?.state?.value?.phase != VpnPhase.On) {
            Widgets.update(this)
            finish()
            return
        }
        setContent {
            TaildotsTheme {
                PausePromptHost(onConfirm = {
                    CoroutineScope(Dispatchers.IO).launch {
                        controller?.pause(PAUSE_MINUTES_15)
                        Widgets.update(applicationContext)
                    }
                    finish()
                }, onCancel = { finish() })
            }
        }
    }
}

@Composable
fun PausePromptHost(onConfirm: () -> Unit, onCancel: () -> Unit) {
    val colors = LocalTaildotsColors.current
    Surface(
        modifier = Modifier.fillMaxSize().testTag("pause_prompt_surface"),
        color = colors.canvas,
        contentColor = colors.text,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(text = "Pause VPN for 15 minutes?", style = TaildotsStyles.heading, color = colors.text, modifier = Modifier.testTag("pause_prompt_title"))
            Spacer(Modifier.height(8.dp))
            Text(
                text = "All connections stop until it resumes and apps use the normal connection. It comes back on automatically after 15 minutes.",
                style = TaildotsStyles.bodySmall,
                color = colors.muted,
                modifier = Modifier.testTag("pause_prompt_body"),
            )
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PillButton(text = "Cancel", onClick = onCancel, testTag = "pause_prompt_cancel")
                PillButton(text = "Pause", onClick = onConfirm, style = PillStyle.Active, testTag = "pause_prompt_confirm")
            }
        }
    }
}
