package app.taildots.ui.onboarding

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import app.taildots.core.ConnectionState
import app.taildots.presentation.onboarding.ConnectionUiState
import app.taildots.ui.components.ErrorBanner
import app.taildots.ui.components.Hairline
import app.taildots.ui.components.InfoBanner
import app.taildots.ui.components.LoadingState
import app.taildots.ui.components.PillButton
import app.taildots.ui.components.PillStyle
import app.taildots.ui.components.QuietTextField
import app.taildots.ui.components.SectionLabel
import app.taildots.ui.components.StatusDot
import app.taildots.ui.theme.LocalTaildotsColors
import app.taildots.ui.theme.TaildotsStyles

@Composable
fun OnboardingScreen(
    state: ConnectionUiState,
    notificationsPermitted: Boolean,
    onDeviceNameChange: (String) -> Unit,
    onAuthKeyChange: (String) -> Unit,
    onBrowserLogin: () -> Unit,
    onKeyLogin: () -> Unit,
    onRetryBrowser: () -> Unit,
    onRetryKey: () -> Unit,
    onRetryCore: () -> Unit,
    onRequestNotifications: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalTaildotsColors.current
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.canvas)
            .statusBarsPadding()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 24.dp)
            .testTag("onboarding_screen"),
    ) {
        Text(text = "taildots", style = TaildotsStyles.title, color = colors.text)
        Spacer(Modifier.height(8.dp))
        Text(
            text = "Send text, images and files directly between your own devices on a private tailnet. No account, no cloud, no telemetry.",
            style = TaildotsStyles.body,
            color = colors.muted,
        )
        Spacer(Modifier.height(20.dp))
        Hairline()

        if (state.loading) {
            LoadingState(label = "Checking connection")
        } else if (state.coreError != null) {
            Spacer(Modifier.height(24.dp))
            ErrorBanner(
                message = state.coreError,
                onRetry = onRetryCore,
                testTag = "onboarding_core_error",
            )
        } else {
            val status = state.status
            val needsLogin = status == null || !status.hasDevice ||
                status.connectionState == ConnectionState.NeedsLogin ||
                status.connectionState == ConnectionState.Stopped
            if (status?.connectionState == ConnectionState.Connecting) {
                Spacer(Modifier.height(24.dp))
                InfoBanner(
                    message = "Connecting to the tailnet. This can take a few seconds.",
                    testTag = "onboarding_connecting",
                )
            }
            if (state.message != null) {
                Spacer(Modifier.height(16.dp))
                InfoBanner(message = state.message, testTag = "onboarding_message")
            }
            if (state.error != null) {
                Spacer(Modifier.height(16.dp))
                val retry = if (state.authKeyError != null) onRetryKey else onRetryBrowser
                ErrorBanner(
                    message = state.error,
                    onRetry = retry,
                    testTag = "onboarding_error",
                )
            }
            Spacer(Modifier.height(24.dp))
            SectionLabel("This device")
            Spacer(Modifier.height(8.dp))
            QuietTextField(
                value = state.deviceName,
                onValueChange = onDeviceNameChange,
                placeholder = "Device name",
                enabled = !state.anyLoginBusy,
                error = state.deviceNameError,
                testTag = "onboarding_device_name",
            )
            Text(
                text = "1–63 letters, digits or hyphens.",
                style = TaildotsStyles.bodySmall,
                color = colors.muted,
                modifier = Modifier.padding(top = 6.dp),
            )

            Spacer(Modifier.height(24.dp))
            SectionLabel("Sign in")
            Spacer(Modifier.height(8.dp))
            if (needsLogin) {
                PillButton(
                    text = if (state.browserBusy) "Waiting for browser…" else "Sign in with browser",
                    onClick = onBrowserLogin,
                    enabled = !state.anyLoginBusy,
                    style = PillStyle.Active,
                    modifier = Modifier.fillMaxWidth(),
                    testTag = "onboarding_browser_login",
                )
                if (state.browserBusy) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = "Finish sign-in in your browser. This screen updates automatically.",
                        style = TaildotsStyles.bodySmall,
                        color = colors.muted,
                    )
                }
                Spacer(Modifier.height(16.dp))
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Hairline(Modifier.weight(1f))
                    Text(
                        text = "OR USE A KEY",
                        style = TaildotsStyles.label,
                        color = colors.muted,
                        modifier = Modifier.padding(horizontal = 12.dp),
                    )
                    Hairline(Modifier.weight(1f))
                }
                Spacer(Modifier.height(16.dp))
                QuietTextField(
                    value = state.authKey,
                    onValueChange = onAuthKeyChange,
                    placeholder = "Auth key",
                    enabled = !state.anyLoginBusy,
                    error = state.authKeyError,
                    testTag = "onboarding_auth_key",
                )
                Spacer(Modifier.height(12.dp))
                PillButton(
                    text = if (state.keyBusy) "Signing in…" else "Sign in with key",
                    onClick = onKeyLogin,
                    enabled = !state.anyLoginBusy,
                    modifier = Modifier.fillMaxWidth(),
                    testTag = "onboarding_key_login",
                )
            } else {
                StatusDot(
                    color = colors.text,
                    label = status.connectionState.label,
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PillButton(
                        text = "Continue",
                        onClick = onBrowserLogin,
                        enabled = !state.anyLoginBusy,
                        style = PillStyle.Active,
                        testTag = "onboarding_continue",
                    )
                }
            }

            Spacer(Modifier.height(24.dp))
            Hairline()
            Spacer(Modifier.height(24.dp))
            SectionLabel("Notifications")
            Spacer(Modifier.height(8.dp))
            Text(
                text = "taildots can notify you when a paired device sends something or copies to your clipboard. Notification text never includes message content. You can change this later in Settings.",
                style = TaildotsStyles.bodySmall,
                color = colors.muted,
            )
            Spacer(Modifier.height(12.dp))
            if (notificationsPermitted) {
                StatusDot(color = colors.text, label = "Notifications allowed")
            } else {
                PillButton(
                    text = "Allow notifications",
                    onClick = onRequestNotifications,
                    modifier = Modifier.fillMaxWidth(),
                    testTag = "onboarding_notifications",
                )
            }
            Spacer(Modifier.height(24.dp))
            Text(
                text = "Tailnet connection only runs on this device. No analytics, crash reporting or update checks are included.",
                style = TaildotsStyles.meta,
                color = colors.muted,
            )
        }
        Spacer(Modifier.height(24.dp))
    }
}
