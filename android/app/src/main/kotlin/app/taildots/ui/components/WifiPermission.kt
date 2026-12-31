package app.taildots.ui.components

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext

class WifiPermissionState(
    val onTurnedOn: () -> Unit,
    val askPrecise: () -> Unit,
    val askBackground: () -> Unit,
    val openLocationSettings: () -> Unit,
    val openAppSettings: () -> Unit,
)

@Composable
fun rememberWifiPermissionState(onRecheck: () -> Unit): WifiPermissionState {
    val context = LocalContext.current
    val activity = LocalActivity.current
    var openSettingsIfDenied by remember { mutableStateOf(false) }

    fun openSettings() {
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }

    val askLocation = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
        onRecheck()
        val granted = results[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!granted && openSettingsIfDenied && activity?.shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_FINE_LOCATION) == false) {
            openSettings()
        }
        openSettingsIfDenied = false
    }

    val askBackground = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        onRecheck()
        val allowed = granted ||
            context.checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!allowed && activity?.shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_BACKGROUND_LOCATION) == false) {
            openSettings()
        }
    }

    fun askPrecise() {
        openSettingsIfDenied = true
        askLocation.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
    }

    return remember(activity, context) {
        WifiPermissionState(
            onTurnedOn = {
                if (context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                    openSettingsIfDenied = false
                    askLocation.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                } else {
                    onRecheck()
                }
            },
            askPrecise = ::askPrecise,
            askBackground = {
                if (context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
                    askBackground.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                } else {
                    askPrecise()
                }
            },
            openLocationSettings = {
                runCatching {
                    context.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            },
            openAppSettings = ::openSettings,
        )
    }
}
