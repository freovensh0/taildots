package app.taildots.di

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.taildots.core.CoreBridgeProvider
import app.taildots.core.CoreController
import app.taildots.data.repository.SettingsRepository
import app.taildots.data.repository.TailnetRepository
import app.taildots.notifications.TaildotsNotifier
import app.taildots.platform.AppInfoProvider
import app.taildots.platform.BackgroundServiceController
import app.taildots.platform.ClipboardForegroundController
import app.taildots.platform.DeepLinkBus
import app.taildots.platform.FileImporter
import app.taildots.platform.ItemLauncher
import app.taildots.platform.NotificationPermissionChecker
import app.taildots.platform.SharePayloadStore
import app.taildots.presentation.vpn.VpnViewModel
import app.taildots.vpn.Compiler
import app.taildots.vpn.VpnAppSource
import app.taildots.vpn.VpnCompanionGateway
import app.taildots.vpn.VpnConsentGateway
import app.taildots.vpn.VpnController
import app.taildots.vpn.VpnPauseMarkers
import app.taildots.vpn.VpnResumeScheduler
import app.taildots.vpn.VpnServiceLauncher
import app.taildots.vpn.VpnStateStore
import app.taildots.vpn.VpnStore
import org.junit.After
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.android.ext.koin.androidContext
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.core.context.GlobalContext
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class AppModuleTest {

    @After
    fun tearDown() {
        stopKoin()
    }

    @Test
    fun appModuleWiresProductionDependencies() {
        startKoin {
            androidContext(ApplicationProvider.getApplicationContext())
            modules(appModule)
        }
        val koin = GlobalContext.get()
        val controller = koin.get<CoreController>()
        assertNotNull(controller)
        assertTrue(controller is CoreBridgeProvider)
        assertNotNull(koin.get<SettingsRepository>())
        assertNotNull(koin.get<TailnetRepository>())
        assertNotNull(koin.get<BackgroundServiceController>())
        assertNotNull(koin.get<NotificationPermissionChecker>())
        assertNotNull(koin.get<AppInfoProvider>())
        assertNotNull(koin.get<FileImporter>())
        assertNotNull(koin.get<ItemLauncher>())
        assertNotNull(koin.get<SharePayloadStore>())
        assertNotNull(koin.get<DeepLinkBus>())
        assertNotNull(koin.get<ClipboardForegroundController>())
        assertNotNull(koin.get<TaildotsNotifier>())
        assertNotNull(koin.get<Compiler>())
        assertNotNull(koin.get<VpnStateStore>())
        assertNotNull(koin.get<VpnStore>())
        assertNotNull(koin.get<VpnPauseMarkers>())
        assertNotNull(koin.get<VpnResumeScheduler>())
        assertNotNull(koin.get<VpnConsentGateway>())
        assertNotNull(koin.get<VpnServiceLauncher>())
        assertNotNull(koin.get<VpnCompanionGateway>())
        assertNotNull(koin.get<VpnAppSource>())
        assertNotNull(koin.get<VpnController>())
        val vpnViewModel = koin.get<VpnViewModel>()
        assertNotNull(vpnViewModel)
    }
}
