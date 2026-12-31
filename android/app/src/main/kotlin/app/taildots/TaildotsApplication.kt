package app.taildots

import android.app.Activity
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
    private var startedActivities = 0
    private var resumedActivities = 0

    override fun onCreate() {
        super.onCreate()
        startKoin {
            androidContext(this@TaildotsApplication)
            modules(appModule)
        }
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                startedActivities++
                app.taildots.vpn.AutoSwitch.setForeground(true)
            }

            override fun onActivityStopped(activity: Activity) {
                startedActivities = (startedActivities - 1).coerceAtLeast(0)
                if (startedActivities == 0) app.taildots.vpn.AutoSwitch.setForeground(false)
            }

            override fun onActivityResumed(activity: Activity) {
                resumedActivities++
                app.taildots.vpn.AutoSwitch.setForeground(true)
            }

            override fun onActivityPaused(activity: Activity) {
                resumedActivities = (resumedActivities - 1).coerceAtLeast(0)
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: android.os.Bundle?) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: android.os.Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            runCatching { GlobalContext.get().get<app.taildots.vpn.AutoSwitchCoordinator>().start() }
        }
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            runCatching {
                val store = GlobalContext.get().get<app.taildots.vpn.VpnStore>()
                val stateStore = GlobalContext.get().get<app.taildots.vpn.VpnStateStore>()
                kotlinx.coroutines.flow.combine(store.state, stateStore.state) { s, _ -> s }.collect {
                    app.taildots.vpn.Widgets.update(applicationContext)
                    app.taildots.vpn.TileRefresher.requestListening(applicationContext)
                    val ready = (it as? app.taildots.vpn.VpnStoreState.Ready)?.setup
                    app.taildots.vpn.ProfileShortcuts.refresh(applicationContext, ready)
                }
            }
        }
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            runCatching {
                val settings = GlobalContext.get().get<SettingsRepository>()
                settings.ensureDefaults(Validators.defaultDeviceName(Build.MODEL))
            }
        }
    }
}
