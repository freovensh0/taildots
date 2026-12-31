package app.taildots.ui

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.taildots.ui.theme.TaildotsTheme
import app.taildots.ui.vpn.PausePromptHost
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class PausePromptUiTest {
    @get:Rule
    val compose = createComposeRule()

    private fun show(onConfirm: () -> Unit, onCancel: () -> Unit) {
        compose.setContent {
            TaildotsTheme(darkTheme = true) {
                PausePromptHost(onConfirm = onConfirm, onCancel = onCancel)
            }
        }
    }

    @Test
    fun promptShowsTitleBodyAndDispatchesButtons() {
        var confirmed = 0
        var cancelled = 0
        show({ confirmed++ }, { cancelled++ })
        compose.onNodeWithTag("pause_prompt_title").assertIsDisplayed()
        compose.onNodeWithText("Pause VPN for 15 minutes?").assertIsDisplayed()
        compose.onNodeWithTag("pause_prompt_body").assertIsDisplayed()
        compose.onNodeWithTag("pause_prompt_cancel").performClick()
        assertEquals(1, cancelled)
        assertEquals(0, confirmed)
        compose.onNodeWithTag("pause_prompt_confirm").performClick()
        assertEquals(1, confirmed)
    }
}
