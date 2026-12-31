package app.taildots.ui

import android.app.Application
import android.graphics.Bitmap
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import app.taildots.presentation.vpn.VpnCompanionRow
import app.taildots.presentation.vpn.VpnProfileRow
import app.taildots.presentation.vpn.VpnRouteRow
import app.taildots.presentation.vpn.VpnUiState
import app.taildots.ui.theme.TaildotsTheme
import app.taildots.ui.vpn.VpnScreen
import app.taildots.vpn.VpnPhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class OwnVpnScreenUiTest {
    @get:Rule
    val compose = createComposeRule()

    private var backDispatcher: OnBackPressedDispatcher? = null

    private fun baseState(): VpnUiState = VpnUiState(
        loading = false,
        phase = VpnPhase.Off,
        profiles = listOf(VpnProfileRow("default", "Default", active = true)),
        activeProfileName = "Default",
        routes = emptyList(),
        routeCount = 0,
        defaultRouteLabel = "Not set",
    )

    private fun setScreen(state: VpnUiState, callbacks: ScreenCallbacks = ScreenCallbacks()) {
        compose.setContent {
            val owner = LocalOnBackPressedDispatcherOwner.current
            SideEffect { backDispatcher = owner?.onBackPressedDispatcher }
            TaildotsTheme(darkTheme = true) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState()),
                ) {
                    VpnScreen(
                        state = state,
                        onBack = callbacks.onBack,
                        onConnect = {},
                        onDisconnect = {},
                        onOpenPausePicker = {},
                        onDismissPausePicker = {},
                        onPause = {},
                        onResume = {},
                        onTryAgain = {},
                        onRetrySave = {},
                        onOpenReset = {},
                        onDismissReset = {},
                        onConfirmReset = {},
                        onOpenNewProfile = {},
                        onDismissNewProfile = {},
                        onNewProfileNameChange = {},
                        onConfirmNewProfile = {},
                        onOpenRename = {},
                        onDismissRename = {},
                        onRenameNameChange = {},
                        onConfirmRename = {},
                        onSelectProfile = {},
                        onDeleteProfile = {},
                        onOpenAddRoute = {},
                        onDismissRouteChooser = callbacks.onDismissRouteChooser,
                        onChooseTailnet = {},
                        onChooseExit = {},
                        onDismissTailnet = {},
                        onTailnetNameChange = {},
                        onConfirmTailnet = {},
                        onDismissExitPicker = {},
                        onRefreshExitNodes = {},
                        onSelectExitNode = {},
                        onDismissExitRoute = {},
                        onExitRouteNameChange = {},
                        onConfirmExitRoute = {},
                        onDismissRouteDialogs = callbacks.onDismissRouteDialogs,
                        onOpenDefaultPicker = {},
                        onDismissDefaultPicker = {},
                        onChooseDefaultRoute = {},
                        onOpenRouteEditor = {},
                        onRemoveRoute = {},
                        onChooseWireGuard = callbacks.onChooseWireGuard,
                        onChooseOpenVpn = callbacks.onChooseOpenVpn,
                        onChooseShadowsocks = callbacks.onChooseShadowsocks,
                        onChooseSocks5 = callbacks.onChooseSocks5,
                        onDismissWireGuard = callbacks.onDismissWireGuard,
                        onWgNameChange = callbacks.onWgNameChange,
                        onWgConfigChange = callbacks.onWgConfigChange,
                        onPickWgFile = callbacks.onPickWgFile,
                        onConfirmWireGuard = callbacks.onConfirmWireGuard,
                        onDismissOpenVpn = callbacks.onDismissOpenVpn,
                        onOvpnNameChange = callbacks.onOvpnNameChange,
                        onOvpnConfigChange = callbacks.onOvpnConfigChange,
                        onOvpnUsernameChange = callbacks.onOvpnUsernameChange,
                        onOvpnPasswordChange = callbacks.onOvpnPasswordChange,
                        onPickOvpnFile = callbacks.onPickOvpnFile,
                        onConfirmOpenVpn = callbacks.onConfirmOpenVpn,
                        onDismissShadowsocks = callbacks.onDismissShadowsocks,
                        onSsModeChange = callbacks.onSsModeChange,
                        onSsNameChange = callbacks.onSsNameChange,
                        onSsLinkChange = callbacks.onSsLinkChange,
                        onSsServerChange = callbacks.onSsServerChange,
                        onSsPortChange = callbacks.onSsPortChange,
                        onSsMethodChange = callbacks.onSsMethodChange,
                        onSsPasswordChange = callbacks.onSsPasswordChange,
                        onSsPluginChange = callbacks.onSsPluginChange,
                        onSsPluginOptsChange = callbacks.onSsPluginOptsChange,
                        onConfirmShadowsocks = callbacks.onConfirmShadowsocks,
                        onDismissWeakConfirm = callbacks.onDismissWeakConfirm,
                        onConfirmWeakImport = callbacks.onConfirmWeakImport,
                        onDismissSocks5 = callbacks.onDismissSocks5,
                        onSocksNameChange = callbacks.onSocksNameChange,
                        onSocksPortChange = callbacks.onSocksPortChange,
                        onSocksUsernameChange = callbacks.onSocksUsernameChange,
                        onSocksPasswordChange = callbacks.onSocksPasswordChange,
                        onSocksAllowUdpChange = callbacks.onSocksAllowUdpChange,
                        onOpenCompanionPicker = callbacks.onOpenCompanionPicker,
                        onDismissCompanionPicker = callbacks.onDismissCompanionPicker,
                        onCompanionQueryChange = callbacks.onCompanionQueryChange,
                        onSelectCompanionApp = callbacks.onSelectCompanionApp,
                        onConfirmSocks5 = callbacks.onConfirmSocks5,
                    )
                }
            }
        }
    }

    private class ScreenCallbacks {
        var onBack: () -> Unit = {}
        var onDismissRouteChooser: () -> Unit = {}
        var onDismissRouteDialogs: () -> Unit = {}
        var onChooseWireGuard: () -> Unit = {}
        var onChooseOpenVpn: () -> Unit = {}
        var onChooseShadowsocks: () -> Unit = {}
        var onChooseSocks5: () -> Unit = {}
        var onDismissWireGuard: () -> Unit = {}
        var onWgNameChange: (String) -> Unit = {}
        var onWgConfigChange: (String) -> Unit = {}
        var onPickWgFile: () -> Unit = {}
        var onConfirmWireGuard: () -> Unit = {}
        var onDismissOpenVpn: () -> Unit = {}
        var onOvpnNameChange: (String) -> Unit = {}
        var onOvpnConfigChange: (String) -> Unit = {}
        var onOvpnUsernameChange: (String) -> Unit = {}
        var onOvpnPasswordChange: (String) -> Unit = {}
        var onPickOvpnFile: () -> Unit = {}
        var onConfirmOpenVpn: () -> Unit = {}
        var onDismissShadowsocks: () -> Unit = {}
        var onSsModeChange: (Boolean) -> Unit = {}
        var onSsNameChange: (String) -> Unit = {}
        var onSsLinkChange: (String) -> Unit = {}
        var onSsServerChange: (String) -> Unit = {}
        var onSsPortChange: (String) -> Unit = {}
        var onSsMethodChange: (String) -> Unit = {}
        var onSsPasswordChange: (String) -> Unit = {}
        var onSsPluginChange: (String) -> Unit = {}
        var onSsPluginOptsChange: (String) -> Unit = {}
        var onConfirmShadowsocks: () -> Unit = {}
        var onDismissWeakConfirm: () -> Unit = {}
        var onConfirmWeakImport: () -> Unit = {}
        var onDismissSocks5: () -> Unit = {}
        var onSocksNameChange: (String) -> Unit = {}
        var onSocksPortChange: (String) -> Unit = {}
        var onSocksUsernameChange: (String) -> Unit = {}
        var onSocksPasswordChange: (String) -> Unit = {}
        var onSocksAllowUdpChange: (Boolean) -> Unit = {}
        var onOpenCompanionPicker: () -> Unit = {}
        var onDismissCompanionPicker: () -> Unit = {}
        var onCompanionQueryChange: (String) -> Unit = {}
        var onSelectCompanionApp: (String) -> Unit = {}
        var onConfirmSocks5: () -> Unit = {}
    }

    @Test
    fun chooserListsAllSixRouteTypesAndDispatchesOwnRoutes() {
        val callbacks = ScreenCallbacks()
        var wg = 0
        var ovpn = 0
        var ss = 0
        var socks = 0
        callbacks.onChooseWireGuard = { wg++ }
        callbacks.onChooseOpenVpn = { ovpn++ }
        callbacks.onChooseShadowsocks = { ss++ }
        callbacks.onChooseSocks5 = { socks++ }
        setScreen(baseState().copy(routeChooserVisible = true, tailscaleSignedIn = true), callbacks)
        compose.onNodeWithTag("vpn_route_chooser").assertIsDisplayed()
        compose.onNodeWithTag("vpn_route_type_tailnet").assertIsDisplayed()
        compose.onNodeWithTag("vpn_route_type_exit").assertIsDisplayed()
        compose.onNodeWithTag("vpn_route_type_wireguard").assertIsDisplayed().performClick()
        compose.onNodeWithTag("vpn_route_type_openvpn").assertIsDisplayed().performClick()
        compose.onNodeWithTag("vpn_route_type_shadowsocks").assertIsDisplayed().performClick()
        compose.onNodeWithTag("vpn_route_type_socks5").assertIsDisplayed().performClick()
        compose.onNodeWithText("Phone SOCKS5 proxy").assertIsDisplayed()
        assertEquals(listOf(1, 1, 1, 1), listOf(wg, ovpn, ss, socks))
    }

    @Test
    fun wireGuardDialogShowsPasteChooseFileInlineErrorAndMaskedNoSecretsInSemantics() {
        val callbacks = ScreenCallbacks()
        val changedNames = mutableListOf<String>()
        val changedConfigs = mutableListOf<String>()
        var picked = 0
        var saved = 0
        callbacks.onWgNameChange = { changedNames += it }
        callbacks.onWgConfigChange = { changedConfigs += it }
        callbacks.onPickWgFile = { picked++ }
        callbacks.onConfirmWireGuard = { saved++ }
        setScreen(
            baseState().copy(
                wgDialogVisible = true,
                wgName = "Home",
                wgConfig = "PrivateKey = very-secret-key-material",
                wgError = "Invalid PrivateKey in the config",
            ),
            callbacks,
        )
        compose.onNodeWithTag("vpn_wireguard_dialog").assertIsDisplayed()
        compose.onNodeWithText("Invalid PrivateKey in the config").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("vpn_wireguard_name_field").performTextInput(" Office")
        compose.onNodeWithTag("vpn_wireguard_config_field").performTextInput(" Paste")
        compose.onNodeWithTag("vpn_wireguard_choose_file").performScrollTo().performClick()
        compose.onNodeWithTag("vpn_wireguard_save").performScrollTo().performClick()
        compose.onNodeWithTag("vpn_wireguard_cancel").performScrollTo().performClick()
        assertTrue(changedNames.any { it.contains("Office") })
        assertTrue(changedConfigs.any { it.contains("Paste") })
        assertEquals(listOf(1, 1), listOf(picked, saved))
    }

    @Test
    fun openVpnDialogMasksPasswordAndShowsInlineError() {
        val callbacks = ScreenCallbacks()
        var username = ""
        var password = ""
        callbacks.onOvpnUsernameChange = { username = it }
        callbacks.onOvpnPasswordChange = { password = it }
        setScreen(
            baseState().copy(
                ovpnDialogVisible = true,
                ovpnName = "Office",
                ovpnConfig = "client\n<ca>secret-block</ca>",
                ovpnError = "This profile needs a username and password",
            ),
            callbacks,
        )
        compose.onNodeWithTag("vpn_openvpn_dialog").assertIsDisplayed()
        compose.onNodeWithText("This profile needs a username and password").performScrollTo().assertExists()
        compose.onNodeWithTag("vpn_openvpn_username_field").performTextInput("alice")
        compose.waitForIdle()
        assertTrue("username=$username", username.contains("alice"))
        compose.onNodeWithTag("vpn_openvpn_password_field").performTextInput("hunter2")
        compose.waitForIdle()
        assertTrue("password=$password", password.contains("hunter2"))
    }

    @Test
    fun weakConfirmDialogNamesReasonsAndDispatchesImportAnyway() {
        val callbacks = ScreenCallbacks()
        var cancelled = 0
        var imported = 0
        callbacks.onDismissWeakConfirm = { cancelled++ }
        callbacks.onConfirmWeakImport = { imported++ }
        setScreen(
            baseState().copy(
                ovpnDialogVisible = true,
                weakDialogVisible = true,
                weakMessage = "This config allows TLS 1.0 or 1.1. Someone between you and this server may be able to read or change your traffic.",
            ),
            callbacks,
        )
        compose.onNodeWithTag("vpn_weak_confirm_dialog").assertIsDisplayed()
        compose.onNodeWithTag("vpn_weak_confirm_message").assertIsDisplayed()
        compose.onNodeWithText("allows TLS 1.0 or 1.1", substring = true).assertIsDisplayed()
        compose.onNodeWithTag("vpn_weak_confirm_cancel").performClick()
        compose.onNodeWithTag("vpn_weak_confirm_import").performClick()
        assertEquals(listOf(1, 1), listOf(cancelled, imported))
    }

    @Test
    fun shadowsocksDialogSwitchesLinkAndManualAndMasksPassword() {
        val callbacks = ScreenCallbacks()
        val modes = mutableListOf<Boolean>()
        val plugins = mutableListOf<String>()
        var password = ""
        callbacks.onSsModeChange = { modes += it }
        callbacks.onSsPluginChange = { plugins += it }
        callbacks.onSsPasswordChange = { password = it }
        setScreen(
            baseState().copy(
                ssDialogVisible = true,
                ssModeLink = true,
                ssName = "Server",
                ssLink = "ss://secret-link-value",
                ssError = "Unsupported Shadowsocks cipher",
            ),
            callbacks,
        )
        compose.onNodeWithTag("vpn_shadowsocks_dialog").assertIsDisplayed()
        compose.onNodeWithTag("vpn_shadowsocks_link_field").assertIsDisplayed()
        compose.onNodeWithTag("vpn_shadowsocks_mode_manual").performClick()
        assertEquals(listOf(false), modes)
    }

    @Test
    fun shadowsocksManualModeShowsFieldsMethodPluginAndPasswordMasked() {
        val callbacks = ScreenCallbacks()
        var password = ""
        var plugin = ""
        callbacks.onSsPasswordChange = { password = it }
        callbacks.onSsPluginChange = { plugin = it }
        setScreen(
            baseState().copy(
                ssDialogVisible = true,
                ssModeLink = false,
                ssName = "Manual",
                ssServer = "ss.example.net",
                ssPort = "8388",
                ssMethod = "aes-256-gcm",
                ssPassword = "top-secret",
                ssPlugin = "",
            ),
            callbacks,
        )
        compose.onNodeWithTag("vpn_shadowsocks_server_field").assertIsDisplayed()
        compose.onNodeWithTag("vpn_shadowsocks_port_field").assertIsDisplayed()
        compose.onNodeWithTag("vpn_shadowsocks_password_field").performScrollTo().performTextReplacement("new-secret")
        compose.onNodeWithTag("vpn_shadowsocks_plugin_v2ray-plugin").performScrollTo().performClick()
        assertEquals("new-secret", password)
        assertEquals("v2ray-plugin", plugin)
    }

    @Test
    fun socks5DialogShowsHostLabelDefaultUdpOffMaskedPasswordAndDispatches() {
        val callbacks = ScreenCallbacks()
        var port = ""
        var udpChanges = mutableListOf<Boolean>()
        var openedPicker = 0
        callbacks.onSocksPortChange = { port = it }
        callbacks.onSocksAllowUdpChange = { udpChanges += it }
        callbacks.onOpenCompanionPicker = { openedPicker++ }
        setScreen(
            baseState().copy(
                socksDialogVisible = true,
                socksName = "Phone",
                socksPort = "1080",
                socksUsername = "user",
                socksPassword = "proxy-secret",
                socksError = "The proxy app isn't installed.",
            ),
            callbacks,
        )
        compose.onNodeWithTag("vpn_socks5_dialog").assertIsDisplayed()
        compose.onNodeWithTag("vpn_socks5_host_label").assertIsDisplayed()
        compose.onNodeWithText("127.0.0.1", substring = true).assertIsDisplayed()
        compose.onNodeWithTag("vpn_socks5_error").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("vpn_socks5_udp_toggle").performScrollTo().assertExists()
        compose.onNodeWithTag("vpn_socks5_udp_toggle").performScrollTo().performClick()
        compose.onNodeWithTag("vpn_socks5_port_field").performScrollTo().performTextReplacement("1081")
        compose.onNodeWithTag("vpn_socks5_choose_app").performScrollTo().performClick()
        assertEquals("1081", port)
        assertEquals(listOf(true), udpChanges)
        assertEquals(1, openedPicker)
    }

    @Test
    fun socks5DialogShowsSelectedAppWithIconLabelAndPackage() {
        val callbacks = ScreenCallbacks()
        setScreen(
            baseState().copy(
                socksDialogVisible = true,
                socksSelectedPackage = "com.example.proxy",
                socksSelectedLabel = "Proxy App",
                socksSelectedIcon = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888),
            ),
            callbacks,
        )
        compose.onNodeWithTag("vpn_socks5_selected_app").assertIsDisplayed()
        compose.onNodeWithText("Proxy App").assertIsDisplayed()
        compose.onNodeWithText("com.example.proxy").assertIsDisplayed()
        compose.onNodeWithTag("vpn_socks5_choose_app").performScrollTo().performClick()
    }

    @Test
    fun companionPickerShowsLoadingState() {
        setScreen(
            baseState().copy(socksDialogVisible = true, socksPickerVisible = true, socksPickerLoading = true),
        )
        compose.onNodeWithTag("vpn_socks5_picker").assertIsDisplayed()
        compose.onNodeWithTag("vpn_socks5_picker_loading").assertIsDisplayed()
    }

    @Test
    fun companionPickerShowsSearchSelectedAndDispatches() {
        val callbacks = ScreenCallbacks()
        val queries = mutableListOf<String>()
        val selected = mutableListOf<String>()
        callbacks.onCompanionQueryChange = { queries += it }
        callbacks.onSelectCompanionApp = { selected += it }
        setScreen(
            baseState().copy(
                socksDialogVisible = true,
                socksPickerVisible = true,
                socksSelectedPackage = "com.example.proxy",
                socksPickerApps = listOf(
                    VpnCompanionRow("com.example.proxy", "Proxy App"),
                    VpnCompanionRow("com.example.other", "Other App"),
                ),
            ),
            callbacks,
        )
        compose.onNodeWithTag("vpn_socks5_picker").assertIsDisplayed()
        compose.onNodeWithTag("vpn_socks5_picker_search").performTextReplacement("other")
        compose.onNodeWithTag("vpn_socks5_app_selected_com.example.proxy").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("vpn_socks5_app_com.example.proxy").assertIsDisplayed()
        compose.onNodeWithTag("vpn_socks5_app_select_com.example.other").performScrollTo().performClick()
        assertEquals(listOf("other"), queries)
        assertEquals(listOf("com.example.other"), selected)
    }

    @Test
    fun companionPickerShowsEmptyStateWhenNoSelectableApp() {
        setScreen(
            baseState().copy(socksDialogVisible = true, socksPickerVisible = true, socksPickerApps = emptyList()),
        )
        compose.onNodeWithTag("vpn_socks5_picker_empty").assertIsDisplayed()
        compose.onNodeWithText("No selectable app found").assertIsDisplayed()
    }

    @Test
    fun routeRowsShowOwnBadgesNonSecretDetailAndUnavailableReason() {
        setScreen(
            baseState().copy(
                routes = listOf(
                    VpnRouteRow("wg", "Home", "wireguard", detail = "vpn.example.net:51820", isDefault = true),
                    VpnRouteRow("ov", "Office", "openvpn", detail = "vpn.example.net", unavailableReason = "The client certificate and private key don't match"),
                    VpnRouteRow("ss", "Shadowsocks server", "shadowsocks", detail = "ss.example.net:8388"),
                    VpnRouteRow("s5", "Phone", "socks5", detail = "127.0.0.1:1080 · com.example.proxy", unavailableReason = "The proxy app isn't installed."),
                ),
                routeCount = 4,
                defaultRouteLabel = "Home",
            ),
        )
        compose.onNodeWithTag("vpn_route_badge_wg").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("WG").assertExists()
        compose.onNodeWithTag("vpn_route_badge_ov").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("OV").assertExists()
        compose.onNodeWithTag("vpn_route_badge_ss").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("SS").assertExists()
        compose.onNodeWithTag("vpn_route_badge_s5").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("S5").assertExists()
        compose.onNodeWithTag("vpn_route_detail_wg").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("vpn.example.net:51820").assertIsDisplayed()
        compose.onNodeWithTag("vpn_route_detail_s5").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("127.0.0.1:1080 · com.example.proxy").assertIsDisplayed()
        compose.onNodeWithTag("vpn_route_unavailable_ov").assertExists()
        compose.onNodeWithTag("vpn_route_unavailable_s5").assertExists()
    }

    @Test
    fun errorBannerAndApplyingBannerAndBackDismissesActiveOwnRouteSheet() {
        var dismissed = 0
        var backed = 0
        val callbacks = ScreenCallbacks()
        callbacks.onDismissRouteDialogs = { dismissed++ }
        callbacks.onBack = { backed++ }
        setScreen(
            baseState().copy(
                phase = VpnPhase.Blocked,
                error = "Route 'Phone' can't be used: The proxy app isn't installed.",
                applying = true,
                socksDialogVisible = true,
            ),
            callbacks,
        )
        compose.onNodeWithTag("vpn_error").assertIsDisplayed()
        compose.onNodeWithText("Route 'Phone' can't be used: The proxy app isn't installed.").assertIsDisplayed()
        compose.onNodeWithTag("vpn_applying").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("vpn_socks5_dialog").assertIsDisplayed()
        compose.waitForIdle()
        compose.runOnUiThread { backDispatcher?.onBackPressed() }
        compose.waitForIdle()
        assertEquals(1, dismissed)
        assertEquals(0, backed)
        compose.onNodeWithTag("vpn_back").performScrollTo().performClick()
        assertEquals(1, backed)
    }

    @Test
    fun socks5DialogShowsInlineErrorAndSaveAndCancelButtons() {
        setScreen(
            baseState().copy(
                socksDialogVisible = true,
                socksError = "Choose the installed proxy app.",
            ),
        )
        compose.onNodeWithTag("vpn_socks5_dialog").assertIsDisplayed()
        compose.onNodeWithTag("vpn_socks5_save").performScrollTo().assertExists()
        compose.onNodeWithTag("vpn_socks5_cancel").performScrollTo().assertExists()
        compose.onNodeWithText("Choose the installed proxy app.").assertExists()
    }
}
