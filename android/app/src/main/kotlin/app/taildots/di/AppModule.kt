package app.taildots.di

import android.os.Build
import androidx.room.Room
import app.taildots.BuildConfig
import app.taildots.core.CoreBridgeFactory
import app.taildots.core.CoreBridgeProvider
import app.taildots.core.CoreController
import app.taildots.core.CoreEnvironment
import app.taildots.core.CoreFileSink
import app.taildots.core.GoCoreBridgeFactory
import app.taildots.core.Validators
import app.taildots.data.local.DeviceDao
import app.taildots.data.local.InboxDao
import app.taildots.data.local.SettingsDao
import app.taildots.data.local.TaildotsDatabase
import app.taildots.data.repository.DefaultSettingsRepository
import app.taildots.data.repository.DefaultTailnetRepository
import app.taildots.data.repository.SettingsRepository
import app.taildots.data.repository.TailnetRepository
import app.taildots.notifications.TaildotsNotifier
import app.taildots.platform.AndroidAppInfoProvider
import app.taildots.platform.AndroidBackgroundServiceController
import app.taildots.platform.AndroidFileImporter
import app.taildots.platform.AndroidItemLauncher
import app.taildots.platform.AndroidNotificationPermissionChecker
import app.taildots.platform.AppInfoProvider
import app.taildots.platform.BackgroundServiceController
import app.taildots.platform.ClipboardForegroundController
import app.taildots.platform.DeepLinkBus
import app.taildots.platform.FileImporter
import app.taildots.platform.ItemLauncher
import app.taildots.platform.MediaStoreFileSink
import app.taildots.platform.NotificationPermissionChecker
import app.taildots.platform.ShareIntentReader
import app.taildots.platform.SharePayloadStore
import app.taildots.presentation.devices.DevicesViewModel
import app.taildots.presentation.inbox.InboxViewModel
import app.taildots.presentation.onboarding.ConnectionViewModel
import app.taildots.presentation.send.SendViewModel
import app.taildots.presentation.settings.SettingsViewModel
import app.taildots.presentation.terminal.TerminalViewModel
import app.taildots.presentation.vpn.VpnViewModel
import app.taildots.vpn.AlarmVpnResumeScheduler
import app.taildots.vpn.AndroidKeystoreVpnKeyProvider
import app.taildots.vpn.AndroidVpnAppSource
import app.taildots.vpn.AndroidVpnClock
import app.taildots.vpn.AndroidVpnCompanionAppSource
import app.taildots.vpn.AndroidVpnCompanionGateway
import app.taildots.vpn.AndroidVpnConsentGateway
import app.taildots.vpn.AndroidVpnServiceLauncher
import app.taildots.vpn.Compiler
import app.taildots.vpn.CoreTailscaleRouteGateway
import app.taildots.vpn.TailscaleRouteGateway
import app.taildots.vpn.SharedPrefsVpnPauseMarkers
import app.taildots.vpn.VpnAppSource
import app.taildots.vpn.VpnCompanionAppSource
import app.taildots.vpn.VpnCompanionGateway
import app.taildots.vpn.VpnConsentGateway
import app.taildots.vpn.VpnClock
import app.taildots.vpn.VpnController
import app.taildots.vpn.VpnPauseMarkers
import app.taildots.vpn.VpnResumeScheduler
import app.taildots.vpn.VpnServiceLauncher
import app.taildots.vpn.VpnStateStore
import app.taildots.vpn.VpnStore
import app.taildots.stats.StatsStore
import app.taildots.stats.StatsPrefs
import app.taildots.presentation.stats.StatsViewModel
import java.io.File
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Dispatchers
import org.koin.android.ext.koin.androidContext
import org.koin.core.module.Module
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.bind
import org.koin.dsl.module

val appModule: Module = module {
    single<CoroutineDispatcher> { Dispatchers.IO }

    single {
        Room.databaseBuilder(androidContext(), TaildotsDatabase::class.java, TaildotsDatabase.NAME)
            .build()
    }
    single<SettingsDao> { get<TaildotsDatabase>().settingsDao() }
    single<DeviceDao> { get<TaildotsDatabase>().deviceDao() }
    single<InboxDao> { get<TaildotsDatabase>().inboxDao() }

    single<CoreBridgeFactory> { GoCoreBridgeFactory() }
    single<CoreFileSink> { MediaStoreFileSink(androidContext()) }
    single {
        val base = File(androidContext().filesDir, "core")
        CoreEnvironment(
            configDir = File(base, "config"),
            dataDir = File(base, "data"),
            version = BuildConfig.VERSION_NAME,
            defaultHostname = Validators.defaultDeviceName(Build.MODEL),
        )
    }
    single { CoreController(get(), get(), get(), get()) }
    single<CoreBridgeProvider> { get<CoreController>() }

    single<SettingsRepository> { DefaultSettingsRepository(get(), get()) }
    single<TailnetRepository> { DefaultTailnetRepository(get(), get(), get(), get()) }

    single<BackgroundServiceController> { AndroidBackgroundServiceController(androidContext()) }
    single<NotificationPermissionChecker> { AndroidNotificationPermissionChecker(androidContext()) }
    single<AppInfoProvider> { AndroidAppInfoProvider() }
    single<FileImporter> { AndroidFileImporter(androidContext(), get()) }
    single<ItemLauncher> { AndroidItemLauncher(androidContext()) }
    single { SharePayloadStore() }
    single { ShareIntentReader(androidContext(), get()) }
    single { DeepLinkBus() }
    single { ClipboardForegroundController(androidContext(), get()) }
    single { TaildotsNotifier(androidContext()) }

    single { Compiler() }
    single { app.taildots.vpn.HealthStore() }
    single<TailscaleRouteGateway> { CoreTailscaleRouteGateway(get()) }
    single { VpnStateStore() }
    single<VpnClock> { AndroidVpnClock(androidContext()) }
    single {
        VpnStore(
            dir = File(androidContext().filesDir, "vpn"),
            keyProvider = AndroidKeystoreVpnKeyProvider(),
        )
    }
    single<VpnPauseMarkers> { SharedPrefsVpnPauseMarkers(androidContext(), get()) }
    single<VpnResumeScheduler> { AlarmVpnResumeScheduler(androidContext()) }
    single<VpnConsentGateway> { AndroidVpnConsentGateway(androidContext()) }
    single<VpnServiceLauncher> { AndroidVpnServiceLauncher(androidContext()) }
    single<VpnCompanionGateway> { AndroidVpnCompanionGateway(androidContext()) }
    single<VpnCompanionAppSource> { AndroidVpnCompanionAppSource(androidContext()) }
    single<VpnAppSource> { AndroidVpnAppSource(androidContext()) }
    single {
        VpnController(
            store = get(),
            consent = get(),
            launcher = get(),
            stateStore = get(),
            markers = get(),
            scheduler = get(),
            ioDispatcher = get(),
            companion = get(),
            selfPackage = androidContext().packageName,
            tailscale = get(),
            ownNetwork = { app.taildots.vpn.AutoSwitch.readOwnNetworkFrom(androidContext()) },
        )
    }
    single {
        app.taildots.vpn.AutoSwitchCoordinator(
            context = androidContext(),
            store = get(),
            stateStore = get(),
            scope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
            switchProfile = { profileId, guard -> get<VpnController>().autoSwitchToProfile(profileId, guard) },
        )
    }

    viewModel { ConnectionViewModel(get(), get(), get(), get()) }
    viewModel { DevicesViewModel(get()) }
    viewModel { SendViewModel(get(), get(), get(), get()) }
    viewModel { InboxViewModel(get(), get()) }
    single { StatsPrefs(androidContext()) }
    single { StatsStore(androidContext()) }
    viewModel { StatsViewModel(get(), get()) }
    viewModel { SettingsViewModel(get(), get(), get(), get(), get(), vpnStore = get(), vpnController = get(), statsPrefs = get(), statsStore = get()) }
    viewModel { TerminalViewModel(get()) }
    viewModel {
        VpnViewModel(
            controller = get(),
            store = get(),
            stateStore = get(),
            coreProvider = get(),
            companionApps = get(),
            companionGateway = get(),
            appSource = get(),
            wifiChecks = { app.taildots.vpn.WifiNames.readChecks(androidContext(), true) },
            wifiStatus = {
                val checks = app.taildots.vpn.WifiNames.readChecks(androidContext(), true)
                app.taildots.vpn.SwitchRules.readCurrentWifi(
                    androidContext(),
                    checks.first && checks.second && checks.third,
                )
            },
            healthCheck = { get<app.taildots.vpn.HealthStore>() },
            checkNow = { routeId, done ->
                val store = get<app.taildots.vpn.HealthStore>()
                val setup = (get<app.taildots.vpn.VpnStore>().state.value as? app.taildots.vpn.VpnStoreState.Ready)?.setup
                val route = setup?.route(routeId)
                if (route == null) done("Route not found.")
                else {
                    val answered = runCatching { java.net.Socket().use { socket -> socket.connect(java.net.InetSocketAddress("1.1.1.1", 443), 1500); true } }.getOrDefault(false)
                    store.record(routeId, answered, System.currentTimeMillis(), app.taildots.vpn.HealthProbe.structure(route))
                    done(null)
                }
            },
        )
    }
}
