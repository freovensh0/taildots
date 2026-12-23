package app.taildots.platform

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.core.content.ContextCompat
import app.taildots.BuildConfig
import app.taildots.service.TaildotsService

interface BackgroundServiceController {
    fun start(): Boolean
    fun stop()
}

class AndroidBackgroundServiceController(context: Context) : BackgroundServiceController {
    private val appContext = context.applicationContext
    override fun start(): Boolean = runCatching { TaildotsService.start(appContext) }.isSuccess
    override fun stop() = TaildotsService.stop(appContext)
}

interface NotificationPermissionChecker {
    fun isGranted(): Boolean
    fun openSystemSettings()
}

class AndroidNotificationPermissionChecker(context: Context) : NotificationPermissionChecker {
    private val appContext = context.applicationContext

    override fun isGranted(): Boolean =
        ContextCompat.checkSelfPermission(appContext, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED

    override fun openSystemSettings() {
        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, appContext.packageName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val fallback = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", appContext.packageName, null)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { appContext.startActivity(intent) }
            .onFailure { runCatching { appContext.startActivity(fallback) } }
    }
}

interface AppInfoProvider {
    val versionName: String
}

class AndroidAppInfoProvider : AppInfoProvider {
    override val versionName: String = BuildConfig.VERSION_NAME
}
