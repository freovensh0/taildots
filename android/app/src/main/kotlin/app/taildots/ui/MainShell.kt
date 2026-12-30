package app.taildots.ui

import android.Manifest
import android.app.Activity
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import app.taildots.R
import app.taildots.core.ConnectionState
import app.taildots.data.repository.TailnetRepository
import app.taildots.platform.DeepLinkBus
import app.taildots.presentation.common.BackAction
import app.taildots.presentation.common.NavBackPolicy
import app.taildots.presentation.common.NavRoutes
import app.taildots.presentation.devices.DevicesViewModel
import app.taildots.presentation.inbox.InboxViewModel
import app.taildots.presentation.onboarding.ConnectionViewModel
import app.taildots.presentation.send.SendViewModel
import app.taildots.presentation.settings.SettingsViewModel
import app.taildots.presentation.terminal.TerminalKey
import app.taildots.presentation.terminal.TerminalViewModel
import app.taildots.presentation.vpn.VpnViewModel
import app.taildots.ui.components.Hairline
import app.taildots.ui.components.InfoBanner
import app.taildots.ui.components.rememberNotificationPermissionState
import app.taildots.ui.devices.DeviceDetailContent
import app.taildots.ui.devices.DevicesScreen
import app.taildots.ui.inbox.InboxScreen
import app.taildots.ui.onboarding.OnboardingScreen
import app.taildots.ui.send.SendScreen
import app.taildots.ui.settings.SettingsScreen
import app.taildots.ui.terminal.TerminalScreen
import app.taildots.ui.vpn.VpnScreen
import app.taildots.ui.theme.LocalAnimationsEnabled
import app.taildots.ui.theme.LocalTaildotsColors
import app.taildots.ui.theme.TaildotsStyles
import org.koin.compose.koinInject
import org.koin.compose.viewmodel.koinViewModel

private data class RootTab(
    val route: String,
    val label: String,
    val icon: Int,
)

private val rootTabs = listOf(
    RootTab(NavRoutes.DEVICES, "Devices", R.drawable.ic_devices),
    RootTab(NavRoutes.SEND, "Send", R.drawable.ic_send),
    RootTab(NavRoutes.INBOX, "Inbox", R.drawable.ic_inbox),
    RootTab(NavRoutes.TERMINAL, "Terminal", R.drawable.ic_terminal),
    RootTab(NavRoutes.SETTINGS, "Settings", R.drawable.ic_settings),
)

@Composable
fun MainShell() {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route ?: NavRoutes.DEVICES
    val isDetail = NavRoutes.isDetailRoute(currentRoute)
    val motion = LocalAnimationsEnabled.current

    val devicesVm: DevicesViewModel = koinViewModel()
    val sendVm: SendViewModel = koinViewModel()
    val inboxVm: InboxViewModel = koinViewModel()
    val settingsVm: SettingsViewModel = koinViewModel()
    val terminalVm: TerminalViewModel = koinViewModel()
    val vpnVm: VpnViewModel = koinViewModel()
    val deepLinkBus: DeepLinkBus = koinInject()

    val devicesState by devicesVm.state.collectAsStateWithLifecycle()
    val sendState by sendVm.state.collectAsStateWithLifecycle()
    val inboxState by inboxVm.state.collectAsStateWithLifecycle()
    val settingsState by settingsVm.state.collectAsStateWithLifecycle()
    val terminalState by terminalVm.state.collectAsStateWithLifecycle()
    val vpnState by vpnVm.state.collectAsStateWithLifecycle()

    val permission = rememberNotificationPermissionState()
    val pickupImage = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) sendVm.importFile(uri)
    }
    val pickupFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) sendVm.importFile(uri)
    }
    val vpnConsentLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        vpnVm.onConsentResult(result.resultCode == Activity.RESULT_OK)
    }
    val context = LocalContext.current
    fun readPickedConfig(uri: Uri, maxBytes: Int, kind: String) {
        val resolver = context.contentResolver
        val name = runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        }.getOrNull()
        var tooLarge = false
        val text = runCatching {
            resolver.openInputStream(uri)?.use { stream ->
                val out = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(8 * 1024)
                var total = 0
                while (true) {
                    val read = stream.read(buffer)
                    if (read <= 0) break
                    total += read
                    if (total > maxBytes) {
                        tooLarge = true
                        return@use null
                    }
                    out.write(buffer, 0, read)
                }
                out.toByteArray().toString(Charsets.UTF_8)
            }
        }.getOrNull()
        val failure = if (tooLarge) {
            "That file is too large to import."
        } else {
            "Couldn't read the selected file. Try again."
        }
        when (kind) {
            "wireguard" -> if (text == null) {
                vpnVm.onWgFileError(failure)
            } else {
                vpnVm.onWgFilePicked(name, text)
            }
            "openvpn" -> if (text == null) {
                vpnVm.onOvpnFileError(failure)
            } else {
                vpnVm.onOvpnFilePicked(name, text)
            }
        }
    }
    val wgFilePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) {
            vpnVm.onWgFileError("No file chosen. Try again.")
        } else {
            readPickedConfig(uri, 16 * 1024, "wireguard")
        }
    }
    val ovpnFilePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) {
            vpnVm.onOvpnFileError("No file chosen. Try again.")
        } else {
            readPickedConfig(uri, 256 * 1024, "openvpn")
        }
    }

    fun navigateTab(tab: String) {
        val target = NavRoutes.rootTabFor(tab)
        if (navController.currentDestination?.route == target) return
        navController.navigate(target) {
            popUpTo(NavRoutes.DEVICES) { inclusive = false }
            launchSingleTop = true
        }
    }

    fun goToDevices() {
        val popped = navController.popBackStack(NavRoutes.DEVICES, inclusive = false)
        if (!popped) {
            navController.navigate(NavRoutes.DEVICES) {
                popUpTo(0) { inclusive = true }
                launchSingleTop = true
            }
        }
    }

    BackHandler(enabled = currentRoute != NavRoutes.DEVICES) {
        when (NavBackPolicy.decide(currentRoute)) {
            BackAction.PopDetail -> navController.popBackStack()
            BackAction.GoToDevices -> goToDevices()
            BackAction.ExitApp -> Unit
        }
    }

    val pendingTab by deepLinkBus.pendingTab.collectAsStateWithLifecycle()
    LaunchedEffect(pendingTab) {
        val tab = pendingTab ?: return@LaunchedEffect
        if (tab == NavRoutes.VPN) {
            navController.navigate(NavRoutes.VPN) {
                popUpTo(NavRoutes.DEVICES) { inclusive = false }
                launchSingleTop = true
            }
        } else {
            navigateTab(tab)
        }
        deepLinkBus.consume(tab)
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    vpnVm.refreshFlags()
                    vpnVm.refreshTailscale()
                    vpnVm.refreshApps()
                }
                Lifecycle.Event.ON_PAUSE -> {
                    if (terminalVm.state.value.connection == "attached") {
                        terminalVm.disconnect()
                    }
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val pendingShell by deepLinkBus.pendingShell.collectAsStateWithLifecycle()
    LaunchedEffect(pendingShell) {
        val decision = pendingShell ?: return@LaunchedEffect
        if (decision.approve) {
            terminalVm.approveApproval(decision.requestId, false)
        } else {
            terminalVm.denyApproval(decision.requestId)
        }
        deepLinkBus.consumeShell(decision.requestId)
    }

    val colors = LocalTaildotsColors.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.canvas)
            .statusBarsPadding()
            .testTag("main_shell"),
    ) {
        NavHost(
            navController = navController,
            startDestination = NavRoutes.DEVICES,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            enterTransition = {
                if (motion) fadeIn(tween(180)) else EnterTransition.None
            },
            exitTransition = {
                if (motion) fadeOut(tween(120)) else ExitTransition.None
            },
        ) {
            composable(NavRoutes.DEVICES) {
                ScreenScroll {
                    DevicesScreen(
                        state = devicesState,
                        onRefresh = devicesVm::refresh,
                        onPair = devicesVm::pair,
                        onRetryPair = devicesVm::retryPair,
                        onDismissPairError = devicesVm::dismissPairError,
                        onOpenDevice = { nodeId -> navController.navigate(NavRoutes.deviceDetail(nodeId)) },
                        onOpenRename = devicesVm::openRenameDialog,
                        onRenameChange = devicesVm::onRenameChange,
                        onConfirmRename = devicesVm::confirmRename,
                        onDismissRename = devicesVm::dismissRenameDialog,
                        onApproveIncoming = devicesVm::approveIncoming,
                        onDenyIncoming = devicesVm::denyIncoming,
                        onDismissIncoming = devicesVm::dismissIncomingDialog,
                        onReviewIncoming = devicesVm::reviewIncoming,
                        onDismissMessage = devicesVm::dismissMessage,
                        onClearError = devicesVm::clearError,
                        onOpenVpn = {
                            navController.navigate(NavRoutes.VPN) {
                                launchSingleTop = true
                            }
                        },
                    )
                }
            }
            composable(NavRoutes.SEND) {
                ScreenScroll {
                    SendScreen(
                        state = sendState,
                        onTextChange = sendVm::onTextChange,
                        onPickImage = { pickupImage.launch("image/*") },
                        onPickFile = { pickupFile.launch(arrayOf("*/*")) },
                        onClearAttachment = sendVm::clearAttachment,
                        onToggleTarget = sendVm::toggleTarget,
                        onSelectAllTargets = sendVm::selectAllTargets,
                        onSend = sendVm::send,
                        onCancelOutbox = sendVm::cancelOutbox,
                        onRetryOutbox = sendVm::retryOutbox,
                        onDismissMessage = sendVm::dismissMessage,
                        onClearError = sendVm::clearError,
                    )
                }
            }
            composable(NavRoutes.INBOX) {
                ScreenScroll {
                    InboxScreen(
                        state = inboxState,
                        onSelectSegment = inboxVm::selectSegment,
                        onRefresh = inboxVm::refresh,
                        onCopyText = inboxVm::copyText,
                        onOpenItem = inboxVm::openItem,
                        onShareItem = inboxVm::shareItem,
                        onDeleteItem = inboxVm::deleteItem,
                        onDismissMessage = inboxVm::dismissMessage,
                        onClearError = inboxVm::clearError,
                    )
                }
            }
            composable(NavRoutes.TERMINAL) {
                TerminalScreen(
                    state = terminalState,
                    onOpenDevice = { nodeId -> terminalVm.openDevice(nodeId) },
                    onReconnect = { terminalVm.reconnect() },
                    onDisconnect = terminalVm::disconnect,
                    onCloseActive = terminalVm::closeActive,
                    onResize = terminalVm::resize,
                    onInput = { text -> terminalVm.sendInput(text) },
                    onKey = { key: TerminalKey -> terminalVm.sendInput("", key) },
                    onCtrl = terminalVm::sendCtrl,
                    onApproveApproval = terminalVm::approveApproval,
                    onDenyApproval = terminalVm::denyApproval,
                    onDismissApproval = terminalVm::dismissApprovalDialog,
                    onReviewApproval = terminalVm::reviewApproval,
                    onCloseSession = terminalVm::closeSession,
                    onRefresh = { terminalVm.refresh(manual = true) },
                    onClearError = terminalVm::clearError,
                    onDismissMessage = terminalVm::dismissMessage,
                )
            }
            composable(NavRoutes.SETTINGS) {
                ScreenScroll {
                    SettingsScreen(
                        state = settingsState,
                        onServiceToggle = settingsVm::setServiceEnabled,
                        onNotificationsToggle = settingsVm::setNotificationsEnabled,
                        onRequestNotifications = permission.request,
                        onOpenNotificationSettings = settingsVm::openNotificationSettings,
                        onAuthKeyChange = settingsVm::onAuthKeyChange,
                        onSignIn = settingsVm::signInWithAuthKey,
                        onDeviceNameChange = settingsVm::onDeviceNameInputChange,
                        onRename = settingsVm::renameDevice,
                        onClipboardMasterToggle = settingsVm::setClipboardMaster,
                        onClipboardDeviceToggle = settingsVm::setClipboardDevice,
                        onOpenDevice = { nodeId -> navController.navigate(NavRoutes.deviceDetail(nodeId)) },
                        onDismissMessage = settingsVm::dismissMessage,
                        onClearError = settingsVm::clearError,
                    )
                }
            }
            composable(NavRoutes.VPN) {
                LaunchedEffect(Unit) {
                    vpnVm.refreshTailscale()
                }
                ScreenScroll {
                    VpnScreen(
                        state = vpnState,
                        onBack = {
                            if (vpnState.providerFlowVisible) {
                                vpnVm.providerBack()
                            } else if (vpnState.routeDialogVisible) {
                                vpnVm.dismissRouteDialogs()
                            } else {
                                navController.popBackStack()
                            }
                        },
                        onConnect = {
                            vpnVm.requestConnect { intent -> vpnConsentLauncher.launch(intent) }
                        },
                        onDisconnect = vpnVm::disconnect,
                        onOpenPausePicker = vpnVm::openPausePicker,
                        onDismissPausePicker = vpnVm::dismissPausePicker,
                        onPause = vpnVm::pause,
                        onResume = {
                            vpnVm.requestResume { intent -> vpnConsentLauncher.launch(intent) }
                        },
                        onTryAgain = vpnVm::tryAgain,
                        onRetrySave = vpnVm::retrySave,
                        onOpenReset = vpnVm::openResetConfirm,
                        onDismissReset = vpnVm::dismissResetConfirm,
                        onConfirmReset = vpnVm::confirmReset,
                        onOpenNewProfile = vpnVm::openNewProfile,
                        onDismissNewProfile = vpnVm::dismissNewProfile,
                        onNewProfileNameChange = vpnVm::onNewProfileNameChange,
                        onConfirmNewProfile = vpnVm::confirmNewProfile,
                        onOpenRename = vpnVm::openRename,
                        onDismissRename = vpnVm::dismissRename,
                        onRenameNameChange = vpnVm::onRenameNameChange,
                        onConfirmRename = vpnVm::confirmRename,
                        onSelectProfile = vpnVm::selectProfile,
                        onDeleteProfile = vpnVm::deleteProfile,
                        onOpenAddRoute = vpnVm::openAddRoute,
                        onDismissRouteChooser = vpnVm::dismissRouteChooser,
                        onChooseTailnet = vpnVm::chooseTailnetRoute,
                        onChooseExit = vpnVm::chooseExitRoute,
                        onDismissTailnet = vpnVm::dismissTailnetDialog,
                        onTailnetNameChange = vpnVm::onTailnetNameChange,
                        onConfirmTailnet = vpnVm::confirmTailnetRoute,
                        onDismissExitPicker = vpnVm::dismissExitPicker,
                        onRefreshExitNodes = vpnVm::refreshExitNodes,
                        onSelectExitNode = vpnVm::selectExitNode,
                        onDismissExitRoute = vpnVm::dismissExitRouteDialog,
                        onExitRouteNameChange = vpnVm::onExitRouteNameChange,
                        onConfirmExitRoute = vpnVm::confirmExitRoute,
                        onDismissRouteDialogs = vpnVm::dismissRouteDialogs,
                        onOpenDefaultPicker = vpnVm::openDefaultPicker,
                        onDismissDefaultPicker = vpnVm::dismissDefaultPicker,
                        onChooseDefaultRoute = vpnVm::chooseDefaultRoute,
                        onOpenRouteEditor = vpnVm::openRouteEditor,
                        onRemoveRoute = vpnVm::removeRoute,
                        onChooseWireGuard = vpnVm::chooseWireGuard,
                        onChooseOpenVpn = vpnVm::chooseOpenVpn,
                        onChooseShadowsocks = vpnVm::chooseShadowsocks,
                        onChooseSocks5 = vpnVm::chooseSocks5,
                        onDismissWireGuard = vpnVm::dismissWireGuard,
                        onWgNameChange = vpnVm::onWgNameChange,
                        onWgConfigChange = vpnVm::onWgConfigChange,
                        onPickWgFile = {
                            vpnVm.onFilePickStarted("wireguard")
                            wgFilePicker.launch(arrayOf("*/*"))
                        },
                        onConfirmWireGuard = vpnVm::confirmWireGuard,
                        onDismissOpenVpn = vpnVm::dismissOpenVpn,
                        onOvpnNameChange = vpnVm::onOvpnNameChange,
                        onOvpnConfigChange = vpnVm::onOvpnConfigChange,
                        onOvpnUsernameChange = vpnVm::onOvpnUsernameChange,
                        onOvpnPasswordChange = vpnVm::onOvpnPasswordChange,
                        onPickOvpnFile = {
                            vpnVm.onFilePickStarted("openvpn")
                            ovpnFilePicker.launch(arrayOf("*/*"))
                        },
                        onConfirmOpenVpn = { vpnVm.confirmOpenVpn() },
                        onDismissShadowsocks = vpnVm::dismissShadowsocks,
                        onSsModeChange = vpnVm::setShadowsocksLinkMode,
                        onSsNameChange = vpnVm::onSsNameChange,
                        onSsLinkChange = vpnVm::onSsLinkChange,
                        onSsServerChange = vpnVm::onSsServerChange,
                        onSsPortChange = vpnVm::onSsPortChange,
                        onSsMethodChange = vpnVm::onSsMethodChange,
                        onSsPasswordChange = vpnVm::onSsPasswordChange,
                        onSsPluginChange = vpnVm::onSsPluginChange,
                        onSsPluginOptsChange = vpnVm::onSsPluginOptsChange,
                        onConfirmShadowsocks = { vpnVm.confirmShadowsocks() },
                        onDismissWeakConfirm = vpnVm::dismissWeakConfirm,
                        onConfirmWeakImport = vpnVm::confirmWeakImport,
                        onDismissSocks5 = vpnVm::dismissSocks5,
                        onSocksNameChange = vpnVm::onSocksNameChange,
                        onSocksPortChange = vpnVm::onSocksPortChange,
                        onSocksUsernameChange = vpnVm::onSocksUsernameChange,
                        onSocksPasswordChange = vpnVm::onSocksPasswordChange,
                        onSocksAllowUdpChange = vpnVm::onSocksAllowUdpChange,
                        onOpenCompanionPicker = vpnVm::openCompanionPicker,
                        onDismissCompanionPicker = vpnVm::dismissCompanionPicker,
                        onCompanionQueryChange = vpnVm::onCompanionQueryChange,
                        onSelectCompanionApp = vpnVm::selectCompanionApp,
                        onConfirmSocks5 = vpnVm::confirmSocks5,
                        onOpenAppsSelector = vpnVm::openAppsSelector,
                        onDismissAppsSelector = vpnVm::dismissAppsSelector,
                        onAppsQueryChange = vpnVm::onAppsQueryChange,
                        onClearAppsQuery = vpnVm::clearAppsQuery,
                        onToggleSystemApps = vpnVm::toggleSystemApps,
                        onRetryLoadApps = vpnVm::retryLoadApps,
                        onOpenAppChoice = vpnVm::openAppChoice,
                        onDismissAppChoice = vpnVm::dismissAppChoice,
                        onChooseAppAssignment = vpnVm::chooseAppAssignment,
                        onEnterAppsBulkMode = vpnVm::enterBulkMode,
                        onExitAppsBulkMode = vpnVm::exitBulkMode,
                        onToggleAppSelected = vpnVm::toggleAppSelected,
                        onSelectAllVisibleApps = vpnVm::selectAllVisibleApps,
                        onClearAppSelection = vpnVm::clearAppSelection,
                        onApplyBulkAssignment = vpnVm::applyBulkAssignment,
                        onRemoveNotInstalledApp = vpnVm::removeNotInstalledApp,
                        onResetAppAssignment = { pkg -> vpnVm.chooseAppAssignment(pkg, null) },
                        onOpenProviders = vpnVm::openProviders,
                        onCloseProviders = vpnVm::closeProviders,
                        onProviderBack = vpnVm::providerBack,
                        onOpenProviderChooser = vpnVm::openProviderChooser,
                        onOpenProviderSignIn = vpnVm::openProviderSignIn,
                        onProviderInputChange = vpnVm::onProviderInputChange,
                        onSubmitProviderSignIn = vpnVm::submitProviderSignIn,
                        onProviderChallengeChange = vpnVm::onProviderChallengeChange,
                        onSubmitProviderChallenge = vpnVm::submitProviderChallenge,
                        onConfirmProviderSlots = vpnVm::confirmProviderSlots,
                        onCancelProviderChallenge = vpnVm::cancelProviderChallenge,
                        onOpenProviderPage = vpnVm::openProviderPage,
                        onSetProviderOption = vpnVm::setProviderOption,
                        onConfirmThirdParty = vpnVm::confirmThirdPartyWarning,
                        onDismissThirdParty = vpnVm::dismissThirdPartyWarning,
                        onRefreshProvider = vpnVm::refreshProvider,
                        onSignOutProvider = vpnVm::signOutProvider,
                        onOpenAddProviderRoute = vpnVm::openAddProviderRoute,
                        onDismissProviderRouteDialog = vpnVm::dismissProviderRouteDialog,
                        onProviderRouteNameChange = vpnVm::onProviderRouteNameChange,
                        onSelectProviderRouteProtocol = vpnVm::selectProviderRouteProtocol,
                        onSelectProviderRouteProtect = vpnVm::selectProviderRouteProtect,
                        onOpenProviderPicker = vpnVm::openProviderPicker,
                        onProviderPickerQueryChange = vpnVm::onProviderPickerQueryChange,
                        onSelectProviderCountry = vpnVm::selectProviderCountry,
                        onSelectProviderServer = vpnVm::selectProviderServer,
                        onChooseProviderAutomatic = vpnVm::chooseProviderAutomatic,
                        onSaveProviderRoute = vpnVm::saveProviderRoute,
                        onOpenConfigDialog = vpnVm::openConfigDialog,
                        onCloseConfigDialog = vpnVm::closeConfigDialog,
                        onConfigLinkChange = vpnVm::onConfigLinkChange,
                        onConfigNameChange = vpnVm::onConfigNameChange,
                        onSubmitConfigRoute = { vpnVm.submitConfigRoute() },
                        onConfirmInsecureConfig = { vpnVm.submitConfigRoute(importAnyway = true) },
                        onConfigQrResult = vpnVm::onConfigQrResult,
                        onOpenConfigEditor = vpnVm::openConfigEditor,
                        onCloseConfigEditor = vpnVm::closeConfigEditor,
                        onConfigEditNameChange = vpnVm::onConfigEditNameChange,
                        onSaveConfigRename = vpnVm::saveConfigRename,
                        onOpenConfigReplace = vpnVm::openConfigReplace,
                        onOpenSubscriptions = vpnVm::openSubscriptions,
                        onCloseSubscriptions = vpnVm::closeSubscriptions,
                        onSubscriptionsBack = vpnVm::subscriptionsBack,
                        onOpenSubscriptionAdd = vpnVm::openSubscriptionAdd,
                        onSubscriptionNameChange = vpnVm::onSubscriptionNameChange,
                        onSubscriptionUrlChange = vpnVm::onSubscriptionUrlChange,
                        onSubmitSubscription = vpnVm::submitSubscription,
                        onOpenSubscriptionPage = vpnVm::openSubscriptionPage,
                        onRefreshSubscription = { id -> vpnVm.refreshSubscription(id) },
                        onConfirmSubscriptionInsecure = { id -> vpnVm.refreshSubscription(id, confirmInsecure = true) },
                        onRemoveSubscription = vpnVm::removeSubscription,
                        onToggleSubscriptionEntry = vpnVm::toggleSubscriptionEntry,
                        onAddSelectedSubscriptionEntries = { vpnVm.addSelectedSubscriptionEntries() },
                        onConfirmAddSelectedInsecure = { vpnVm.addSelectedSubscriptionEntries(confirmInsecure = true) },
                    )
                }
            }
            composable(
                route = NavRoutes.DEVICE_DETAIL_PATTERN,
                arguments = listOf(navArgument("nodeId") { type = NavType.StringType }),
            ) { entry ->
                val nodeId = entry.arguments?.getString("nodeId").orEmpty()
                LaunchedEffect(nodeId) {
                    devicesVm.attachDetail(nodeId)
                }
                LaunchedEffect(devicesState.detailUnpaired) {
                    if (devicesState.detailUnpaired) {
                        devicesVm.clearDetailUnpaired()
                        navController.popBackStack()
                    }
                }
                ScreenScroll {
                    DeviceDetailContent(
                        state = devicesState,
                        onBack = { navController.popBackStack() },
                        onToggleGrant = devicesVm::toggleDetailGrant,
                        onRequestUnpair = devicesVm::requestUnpair,
                        onDismissUnpair = devicesVm::dismissUnpairConfirm,
                        onConfirmUnpair = devicesVm::confirmUnpair,
                    )
                }
            }
        }

        val connectionState = devicesState.status?.connectionState
        if (connectionState == ConnectionState.OfflineError || connectionState == ConnectionState.Connecting) {
            InfoBanner(
                message = if (connectionState == ConnectionState.OfflineError) {
                    "Tailnet offline. Reconnecting automatically."
                } else {
                    "Connecting to your tailnet…"
                },
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                testTag = "shell_connection_banner",
            )
        }

        if (!isDetail) {
            BottomPillBar(
                currentRoute = currentRoute,
                onSelect = { tab -> navigateTab(tab.route) },
            )
        }
    }
}

@Composable
private fun BottomPillBar(
    currentRoute: String,
    onSelect: (RootTab) -> Unit,
) {
    val colors = LocalTaildotsColors.current
    val barShape = RoundedCornerShape(50)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            modifier = Modifier
                .widthIn(max = 360.dp),
            shape = barShape,
            color = colors.panel,
            contentColor = colors.text,
            tonalElevation = 0.dp,
            shadowElevation = 0.dp,
            border = androidx.compose.foundation.BorderStroke(1.dp, colors.line),
        ) {
            Row(
                modifier = Modifier
                    .padding(6.dp),
                horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                rootTabs.forEach { tab ->
                    val selected = currentRoute == tab.route
                    RootTabItem(
                        tab = tab,
                        selected = selected,
                        onClick = { onSelect(tab) },
                    )
                }
            }
        }
    }
}

@Composable
private fun RootTabItem(
    tab: RootTab,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val colors = LocalTaildotsColors.current
    val motion = LocalAnimationsEnabled.current
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()
    val shape = RoundedCornerShape(50)
    val interaction = remember { MutableInteractionSource() }
    val expansion = remember { Animatable(if (selected) 1f else 0f) }
    var settled by remember { mutableStateOf(false) }

    LaunchedEffect(selected) {
        if (!settled) {
            settled = true
            return@LaunchedEffect
        }
        if (!motion) {
            expansion.snapTo(if (selected) 1f else 0f)
            return@LaunchedEffect
        }
        expansion.animateTo(
            targetValue = if (selected) 1f else 0f,
            animationSpec = tween(
                durationMillis = if (selected) 320 else 220,
                easing = CubicBezierEasing(0.32f, 0.72f, 0f, 1f),
            ),
        )
    }

    val labelWidth = remember(tab.label, density) {
        with(density) {
            textMeasurer.measure(
                text = AnnotatedString(tab.label),
                style = TaildotsStyles.button,
                maxLines = 1,
                softWrap = false,
            ).size.width.toDp()
        }
    }
    val progress = expansion.value
    val compactWidth = 44.dp
    val expandedWidth = 14.dp + 18.dp + 6.dp + labelWidth + 14.dp
    val pillWidth = lerp(compactWidth, expandedWidth, progress)
    val iconSize = lerp(20.dp, 18.dp, progress)
    val horizontalPadding = lerp(12.dp, 14.dp, progress)
    val fill = colors.buttonActive.copy(alpha = progress)
    val iconTint = lerp(colors.muted, colors.buttonActiveInk, progress)
    val labelAlpha = ((progress - 0.5f) / 0.5f).coerceIn(0f, 1f)
    val tagged = Modifier
        .testTag("tab_${tab.route}")
        .selectable(
            selected = selected,
            interactionSource = interaction,
            indication = null,
            role = Role.Tab,
            onClick = onClick,
        )

    Row(
        modifier = tagged
            .heightIn(min = 44.dp)
            .width(pillWidth)
            .clip(shape)
            .background(fill)
            .padding(horizontal = horizontalPadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            painter = painterResource(tab.icon),
            contentDescription = if (progress == 0f) tab.label else null,
            tint = iconTint,
            modifier = Modifier.size(iconSize),
        )
        if (progress > 0f) {
            Box(
                modifier = Modifier
                    .padding(start = lerp(0.dp, 6.dp, progress))
                    .width(labelWidth * progress)
                    .clipToBounds()
                    .graphicsLayer { alpha = labelAlpha },
                contentAlignment = Alignment.CenterStart,
            ) {
                Text(
                    text = tab.label,
                    style = TaildotsStyles.button,
                    color = colors.buttonActiveInk,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier
                        .testTag("tab_label_${tab.route}")
                        .requiredWidth(labelWidth),
                )
            }
        }
    }
}

@Composable
private fun ScreenScroll(content: @Composable ColumnScope.() -> Unit) {
    val colors = LocalTaildotsColors.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.canvas)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 18.dp),
        content = content,
    )
}

@Composable
fun OnboardingRoute(
    viewModel: ConnectionViewModel,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val permission = rememberNotificationPermissionState()
    val uriHandler = LocalUriHandler.current
    LaunchedEffect(state.authUrl) {
        val url = state.authUrl ?: return@LaunchedEffect
        runCatching { uriHandler.openUri(url) }
            .onSuccess { viewModel.authUrlOpened() }
            .onFailure { viewModel.onBrowserOpenFailed("Could not open the browser. Try again.") }
    }
    OnboardingScreen(
        state = state,
        notificationsPermitted = permission.granted,
        onDeviceNameChange = viewModel::onDeviceNameChange,
        onAuthKeyChange = viewModel::onAuthKeyChange,
        onBrowserLogin = viewModel::startBrowserLogin,
        onKeyLogin = viewModel::loginWithAuthKey,
        onRetryBrowser = viewModel::retryBrowserLogin,
        onRetryKey = viewModel::retryKeyLogin,
        onRetryCore = viewModel::retryCore,
        onRequestNotifications = permission.request,
    )
}

@Composable
fun TaildotsRoot() {
    val connectionVm: ConnectionViewModel = koinViewModel()
    val state by connectionVm.state.collectAsStateWithLifecycle()
    val colors = LocalTaildotsColors.current
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.canvas),
    ) {
        if (state.showOnboarding) {
            OnboardingRoute(connectionVm)
        } else {
            MainShell()
        }
    }
}
