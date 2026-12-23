package app.taildots.ui.components

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.taildots.platform.NotificationPermissionChecker
import org.koin.compose.koinInject

class NotificationPermissionState(
    val granted: Boolean,
    val request: () -> Unit,
)

@Composable
fun rememberNotificationPermissionState(): NotificationPermissionState {
    val checker: NotificationPermissionChecker = koinInject()
    var granted by remember { mutableStateOf(checker.isGranted()) }
    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted = checker.isGranted() }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                granted = checker.isGranted()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    return remember(granted) {
        NotificationPermissionState(
            granted = granted,
            request = { launcher.launch(Manifest.permission.POST_NOTIFICATIONS) },
        )
    }
}
