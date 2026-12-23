package app.taildots

import android.app.Application
import android.os.Build
import app.taildots.core.Validators
import app.taildots.data.repository.SettingsRepository
import app.taildots.di.appModule
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.koin.android.ext.koin.androidContext
import org.koin.core.context.GlobalContext
import org.koin.core.context.startKoin

class TaildotsApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        startKoin {
            androidContext(this@TaildotsApplication)
            modules(appModule)
        }
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            runCatching {
                val settings = GlobalContext.get().get<SettingsRepository>()
                settings.ensureDefaults(Validators.defaultDeviceName(Build.MODEL))
            }
        }
    }
}
