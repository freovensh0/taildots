package app.taildots.ui

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import app.taildots.core.CoreBridgeFactory
import app.taildots.core.CoreController
import app.taildots.core.CoreEnvironment
import app.taildots.core.CoreFileSink
import app.taildots.data.repository.SettingsRepository
import app.taildots.data.repository.TailnetRepository
import app.taildots.platform.AppInfoProvider
import app.taildots.platform.BackgroundServiceController
import app.taildots.platform.DeepLinkBus
import app.taildots.platform.FileImporter
import app.taildots.platform.ItemLauncher
import app.taildots.platform.NotificationPermissionChecker
import app.taildots.platform.SharePayloadStore
import app.taildots.presentation.common.NavRoutes
import app.taildots.presentation.devices.DevicesViewModel
import app.taildots.presentation.inbox.InboxViewModel
import app.taildots.presentation.onboarding.ConnectionViewModel
import app.taildots.presentation.send.SendViewModel
import app.taildots.presentation.settings.SettingsViewModel
import app.taildots.presentation.terminal.TerminalViewModel
import app.taildots.testing.FakeAppInfoProvider
import app.taildots.testing.FakeBackgroundServiceController
import app.taildots.testing.FakeCoreBridgeFactory
import app.taildots.testing.FakeCoreFileSink
import app.taildots.testing.FakeFileImporter
import app.taildots.testing.FakeItemLauncher
import app.taildots.testing.FakeNotificationPermissionChecker
import app.taildots.testing.FakeSettingsRepository
import app.taildots.testing.FakeTailnetRepository
import app.taildots.testing.device
import app.taildots.testing.status
import app.taildots.presentation.vpn.VpnViewModel
import app.taildots.vpn.FakeVpnClock
import app.taildots.vpn.FakeVpnConsentGateway
import app.taildots.vpn.FakeVpnMarkers
import app.taildots.vpn.FakeVpnScheduler
import app.taildots.vpn.FakeVpnServiceLauncher
import app.taildots.vpn.InMemoryVpnKeyProvider
import app.taildots.vpn.VpnConsentGateway
import app.taildots.vpn.VpnController
import app.taildots.vpn.VpnPauseMarkers
import app.taildots.vpn.VpnResumeScheduler
import app.taildots.vpn.VpnServiceLauncher
import app.taildots.vpn.VpnStateStore
import app.taildots.vpn.VpnStore
import app.taildots.ui.theme.LocalTaildotsColors
import app.taildots.ui.theme.TaildotsTheme
import java.io.File
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.core.module.Module
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.bind
import org.koin.dsl.module
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class MainShellUiTest {

    @get:Rule
    val compose = createComposeRule()

    private val repository = FakeTailnetRepository()
    private val settingsRepository = FakeSettingsRepository()
    private val serviceController = FakeBackgroundServiceController()
    private val permissionChecker = FakeNotificationPermissionChecker(granted = false)
    private val appInfo = FakeAppInfoProvider()
    private val fileImporter = FakeFileImporter()
    private val itemLauncher = FakeItemLauncher()
    private lateinit var deepLinkBus: DeepLinkBus
    private lateinit var koinModule: Module

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val vpnStore = VpnStore(
            dir = File(context.filesDir, "test-vpn-${System.nanoTime()}"),
            keyProvider = InMemoryVpnKeyProvider(),
        ).also { it.load() }
        val vpnStateStore = VpnStateStore()
        val vpnMarkers = FakeVpnMarkers()
        val vpnScheduler = FakeVpnScheduler()
        val vpnConsentGateway = FakeVpnConsentGateway()
        val vpnLauncher = FakeVpnServiceLauncher()
        koinModule = module {
            single<kotlinx.coroutines.CoroutineDispatcher> { Dispatchers.Unconfined }
            single<CoreBridgeFactory> { FakeCoreBridgeFactory() }
            single<CoreFileSink> { FakeCoreFileSink() }
            single {
                CoreEnvironment(
                    configDir = File(context.filesDir, "test-config"),
                    dataDir = File(context.filesDir, "test-data"),
                    version = "0.1.0",
                    defaultHostname = "phone",
                )
            }
            single { CoreController(get(), get(), get(), get()) }
            single<TailnetRepository> { repository }
            single<SettingsRepository> { settingsRepository }
            single<BackgroundServiceController> { serviceController }
            single<NotificationPermissionChecker> { permissionChecker }
            single<AppInfoProvider> { appInfo }
            single<FileImporter> { fileImporter }
            single<ItemLauncher> { itemLauncher }
            single { SharePayloadStore() }
            single { DeepLinkBus().also { deepLinkBus = it } }
            single { vpnStateStore }
            single { vpnStore }
            single { FakeVpnClock() }
            single<VpnConsentGateway> { vpnConsentGateway }
            single<VpnServiceLauncher> { vpnLauncher }
            single<VpnPauseMarkers> { vpnMarkers }
            single<VpnResumeScheduler> { vpnScheduler }
            single {
                VpnController(
                    store = vpnStore,
                    consent = get(),
                    launcher = get(),
                    stateStore = vpnStateStore,
                    markers = get(),
                    scheduler = get(),
                    ioDispatcher = Dispatchers.Unconfined,
                )
            }

            viewModel {
                ConnectionViewModel(
                    repository = get(),
                    settingsRepository = get(),
                    serviceController = get(),
                    coreController = get(),
                    pollIntervalMs = 1_000_000L,
                    loginTimeoutMs = 1_000_000L,
                )
            }
            viewModel {
                DevicesViewModel(
                    repository = get(),
                    now = { 1_700_000_000_000L },
                    pollIntervalMs = 1_000_000L,
                )
            }
            viewModel {
                SendViewModel(
                    repository = get(),
                    settingsRepository = get(),
                    fileImporter = get(),
                    sharePayloadStore = get(),
                    pollIntervalMs = 1_000_000L,
                )
            }
            viewModel {
                InboxViewModel(
                    repository = get(),
                    launcher = get(),
                    pollIntervalMs = 1_000_000L,
                )
            }
            viewModel {
                TerminalViewModel(
                    repository = get(),
                    pollIntervalMs = 1_000_000L,
                )
            }
            viewModel {
                SettingsViewModel(
                    repository = get(),
                    settingsRepository = get(),
                    serviceController = get(),
                    permissionChecker = get(),
                    appInfo = get(),
                    pollIntervalMs = 1_000_000L,
                    loginTimeoutMs = 1_000_000L,
                )
            }
            single<app.taildots.vpn.VpnCompanionGateway> {
                app.taildots.vpn.FakeAppGateway(
                    installedPackages = mapOf("com.example.alpha" to 10101),
                    appLabels = mapOf("com.example.alpha" to "Alpha"),
                )
            }
            single<app.taildots.vpn.VpnAppSource> {
                app.taildots.vpn.FakeVpnAppSource(
                    apps = listOf(app.taildots.vpn.VpnInstalledApp("com.example.alpha", "Alpha")),
                )
            }
            viewModel {
                VpnViewModel(
                    controller = get(),
                    store = vpnStore,
                    stateStore = vpnStateStore,
                    tickIntervalMs = 1_000_000L,
                    companionGateway = get(),
                    appSource = get(),
                )
            }
            single { app.taildots.stats.StatsPrefs(context) }
            single { app.taildots.stats.StatsStore(context) }
            viewModel { app.taildots.presentation.stats.StatsViewModel(get(), get()) }
        }
        startKoin { modules(koinModule) }
    }

    @After
    fun tearDown() {
        stopKoin()
    }

    private fun setShell() {
        compose.setContent {
            TaildotsTheme(darkTheme = true) {
                MainShell()
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun shellShowsDevicesAndNavigatesAllTabs() {
        setShell()
        compose.onNodeWithTag("main_shell").assertIsDisplayed()
        compose.onNodeWithTag("devices_screen").assertExists()
        compose.onNodeWithTag("tab_devices").assertIsSelected()
        compose.onNodeWithTag("tab_send").assertIsNotSelected()

        compose.onNodeWithTag("tab_send").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("send_screen").assertExists()
        compose.onNodeWithTag("tab_send").assertIsSelected()
        compose.onNodeWithTag("devices_screen").assertDoesNotExist()

        compose.onNodeWithTag("tab_inbox").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("inbox_screen").assertExists()
        compose.onNodeWithTag("tab_inbox").assertIsSelected()

        compose.onNodeWithTag("tab_settings").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("settings_screen").assertExists()
        compose.onNodeWithTag("tab_settings").assertIsSelected()
        compose.onNodeWithText("Allow notifications").performScrollTo().assertIsDisplayed()

        compose.onNodeWithTag("tab_devices").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("devices_screen").assertExists()
        compose.onNodeWithTag("tab_devices").assertIsSelected()
    }

    @Test
    fun shellExpandsSelectedTabLabelAndCollapsesPrevious() {
        setShell()
        compose.onNodeWithTag("tab_label_devices", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("tab_label_send", useUnmergedTree = true).assertDoesNotExist()

        compose.onNodeWithTag("tab_send").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("tab_label_send", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("tab_label_devices", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("tab_send").assertIsSelected()
    }

    @Test
    fun shellShowsOfflineBanner() {
        repository.statusHandler = {
            Result.success(
                status(state = "offline_error", deviceId = "self-1", deviceName = "phone"),
            )
        }
        setShell()
        compose.waitForIdle()
        compose.onNodeWithTag("shell_connection_banner").assertExists()
        compose.onNodeWithText("Tailnet offline. Reconnecting automatically.").assertExists()
    }

    @Test
    fun shellShowsConnectingBanner() {
        repository.statusHandler = {
            Result.success(
                status(state = "connecting", deviceId = "self-1", deviceName = "phone"),
            )
        }
        setShell()
        compose.waitForIdle()
        compose.onNodeWithTag("shell_connection_banner").assertExists()
        compose.onNodeWithText("Connecting to your tailnet…").assertExists()
    }

    @Test
    fun shellHidesBannerWhenRunning() {
        setShell()
        compose.waitForIdle()
        compose.onNodeWithTag("shell_connection_banner").assertDoesNotExist()
    }

    @Test
    fun shellDeepLinkNavigatesAndConsumesPendingTab() {
        setShell()
        compose.runOnUiThread { deepLinkBus.openTab(NavRoutes.INBOX) }
        compose.waitForIdle()
        compose.onNodeWithTag("inbox_screen").assertExists()
        compose.onNodeWithTag("tab_inbox").assertIsSelected()
        assertNull(deepLinkBus.pendingTab.value)
    }

    @Test
    fun shellOpensDeviceDetailAndReturnsToDevices() {
        val laptop = device(
            id = "peer-1",
            name = "laptop",
            paired = true,
            online = true,
        )
        repository.devicesFlow.value = listOf(laptop)
        setShell()
        compose.waitForIdle()
        compose.onNodeWithTag("device_row_peer-1").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("device_detail_screen").assertExists()
        compose.onNodeWithTag("tab_devices").assertDoesNotExist()
        compose.onNodeWithTag("detail_grant_send").assertExists()
        compose.onNodeWithTag("device_detail_back").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("devices_screen").assertExists()
        compose.onNodeWithTag("tab_devices").assertIsSelected()
    }

    @Test
    fun shellOpensVpnFromDevicesHidesBottomNavigationAndBackReturns() {
        setShell()
        compose.waitForIdle()
        compose.onNodeWithTag("devices_vpn").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("vpn_screen").assertExists()
        compose.onNodeWithTag("tab_devices").assertDoesNotExist()
        compose.onNodeWithTag("tab_settings").assertDoesNotExist()
        compose.onNodeWithTag("vpn_back").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("devices_screen").assertExists()
        compose.onNodeWithTag("tab_devices").assertIsSelected()
    }

    @Test
    fun shellDeepLinkOpensVpnPageForNotificationTap() {
        setShell()
        compose.waitForIdle()
        compose.runOnUiThread { deepLinkBus.openTab(NavRoutes.VPN) }
        compose.waitForIdle()
        compose.onNodeWithTag("vpn_screen").assertExists()
        compose.onNodeWithTag("tab_devices").assertDoesNotExist()
        assertNull(deepLinkBus.pendingTab.value)
        compose.onNodeWithTag("vpn_back").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("devices_screen").assertExists()
    }

    @Test
    fun shellOpensAppSelectorFromVpnPageKeepsBottomNavHiddenAndBackReturnsToVpn() {
        setShell()
        compose.waitForIdle()
        compose.onNodeWithTag("devices_vpn").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("vpn_screen").assertExists()
        compose.onNodeWithTag("vpn_tab_apps").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("vpn_manage_apps").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("vpn_apps_selector").assertExists()
        compose.onNodeWithTag("tab_devices").assertDoesNotExist()
        compose.onNodeWithTag("tab_settings").assertDoesNotExist()
        compose.onNodeWithTag("vpn_app_row_com.example.alpha").assertExists()
        compose.onNodeWithTag("vpn_apps_back").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("vpn_apps_selector").assertDoesNotExist()
        compose.onNodeWithTag("vpn_screen").assertExists()
        compose.onNodeWithTag("tab_devices").assertDoesNotExist()
        compose.onNodeWithTag("vpn_back").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("devices_screen").assertExists()
        compose.onNodeWithTag("tab_devices").assertIsSelected()
    }

    @Test
    fun rootShowsOnboardingWhenStatusNeedsLogin() {
        repository.statusHandler = {
            Result.success(
                status(state = "needs_login", deviceId = null),
            )
        }
        compose.setContent {
            TaildotsTheme(darkTheme = true) {
                TaildotsRoot()
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag("onboarding_screen").assertExists()
        compose.onNodeWithTag("main_shell").assertDoesNotExist()
    }

    @Test
    fun rootShowsMainShellWhenStatusRunning() {
        setRunningRoot()
        compose.onNodeWithTag("main_shell").assertExists()
        compose.onNodeWithTag("onboarding_screen").assertDoesNotExist()
    }

    @Test
    fun darkThemeProvidesDarkPalette() {
        var captured: app.taildots.ui.theme.TaildotsColors? = null
        compose.setContent {
            TaildotsTheme(darkTheme = true) {
                captured = LocalTaildotsColors.current
            }
        }
        compose.waitForIdle()
        assertEquals(app.taildots.ui.theme.DarkColors, captured)
    }

    @Test
    fun lightThemeProvidesLightPalette() {
        var captured: app.taildots.ui.theme.TaildotsColors? = null
        compose.setContent {
            TaildotsTheme(darkTheme = false) {
                captured = LocalTaildotsColors.current
            }
        }
        compose.waitForIdle()
        assertEquals(app.taildots.ui.theme.LightColors, captured)
    }

    private fun setRunningRoot() {
        compose.setContent {
            TaildotsTheme(darkTheme = true) {
                TaildotsRoot()
            }
        }
        compose.waitForIdle()
    }
}
