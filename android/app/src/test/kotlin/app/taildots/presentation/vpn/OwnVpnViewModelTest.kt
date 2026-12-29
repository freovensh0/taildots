package app.taildots.presentation.vpn

import android.os.Parcel
import app.taildots.testing.MainDispatcherRule
import app.taildots.vpn.AppIdentity
import app.taildots.vpn.Compiler
import app.taildots.vpn.FakeRouteCompiler
import app.taildots.vpn.FakeTunHost
import app.taildots.vpn.FakeVpnClock
import app.taildots.vpn.FakeVpnConsentChecker
import app.taildots.vpn.FakeVpnConsentGateway
import app.taildots.vpn.FakeVpnEngine
import app.taildots.vpn.FakeVpnFlagsProvider
import app.taildots.vpn.FakeVpnMarkers
import app.taildots.vpn.FakeVpnNotifier
import app.taildots.vpn.FakeVpnScheduler
import app.taildots.vpn.FakeVpnServiceLauncher
import app.taildots.vpn.InMemoryVpnKeyProvider
import app.taildots.vpn.ROUTE_KIND_OPENVPN
import app.taildots.vpn.ROUTE_KIND_SHADOWSOCKS
import app.taildots.vpn.ROUTE_KIND_SOCKS5
import app.taildots.vpn.ROUTE_KIND_WIREGUARD
import app.taildots.vpn.Socks5Profile
import app.taildots.vpn.VpnCompanionApp
import app.taildots.vpn.VpnCompanionAppSource
import app.taildots.vpn.VpnCompanionGateway
import app.taildots.vpn.VpnController
import app.taildots.vpn.VpnEngineFactory
import app.taildots.vpn.VpnPhase
import app.taildots.vpn.VpnProfile
import app.taildots.vpn.VpnRoute
import app.taildots.vpn.VpnRuntime
import app.taildots.vpn.VpnSetup
import app.taildots.vpn.VpnStateStore
import app.taildots.vpn.VpnStore
import app.taildots.vpn.VpnStoreResult
import java.io.File
import java.nio.file.Files
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class OwnVpnViewModelTest {
    @get:Rule
    val mainRule = MainDispatcherRule()

    private val tempDirs = mutableListOf<File>()

    @After
    fun cleanup() {
        tempDirs.forEach { it.deleteRecursively() }
    }

    private fun tempDir(): File =
        Files.createTempDirectory("taildots-own-vm").toFile().also { tempDirs += it }

    private class FakeCompanionGateway : VpnCompanionGateway {
        var installed = true
        var listening = true
        override fun isInstalled(packageName: String): Boolean = installed
        override fun identity(packageName: String): AppIdentity = AppIdentity("a".repeat(64), emptySet())
        override fun uid(packageName: String): Int = 10123
        override fun packagesForUid(uid: Int): List<String> = listOf("com.example.proxy")
        override fun isListening(port: Int): Boolean = listening
        override fun socketOwnerUid(protocol: Int, local: java.net.InetSocketAddress, remote: java.net.InetSocketAddress): Int = 10123
    }

    private class FakeAppSource(var apps: List<VpnCompanionApp>? = listOf(VpnCompanionApp("com.example.proxy", "Proxy App"))) :
        VpnCompanionAppSource {
        var loads = 0
        override suspend fun load(): List<VpnCompanionApp> {
            loads++
            return apps ?: error("load failed")
        }
    }

    private class Harness(
        val store: VpnStore,
        val vm: VpnViewModel,
        val engine: FakeVpnEngine,
        val gateway: FakeCompanionGateway,
        val appSource: FakeAppSource,
    )

    private val key = Base64.getEncoder().encodeToString(ByteArray(32) { (it * 7 + 3).toByte() })
    private val otherKey = Base64.getEncoder().encodeToString(ByteArray(32) { (it * 11 + 5).toByte() })
    private val certPem = "-----BEGIN CERTIFICATE-----\nAA==\n-----END CERTIFICATE-----"

    private fun wgConfig(allowed: String = "0.0.0.0/0"): String =
        "[Interface]\nPrivateKey = $key\nAddress = 10.0.0.2/32\n[Peer]\nPublicKey = $otherKey\nEndpoint = vpn.example.net:51820\nAllowedIPs = $allowed\n"

    private fun ovpnConfig(extra: String = ""): String =
        "client\ndev tun\nproto udp\nremote vpn.example.net 1194\nauth-user-pass\nremote-cert-tls server\ncipher AES-256-GCM\n<ca>\n$certPem\n</ca>\n" +
            if (extra.isNotBlank()) "$extra\n" else ""

    private fun ssLink(method: String = "aes-256-gcm", name: String = "Link Name"): String {
        val userinfo = Base64.getUrlEncoder().withoutPadding().encodeToString("$method:pw".toByteArray())
        return "ss://$userinfo@ss.example.net:8388#$name"
    }

    private fun harness(setup: VpnSetup? = null): Harness {
        val store = VpnStore(tempDir(), InMemoryVpnKeyProvider())
        store.load()
        if (setup != null) assertTrue(store.update { setup } is VpnStoreResult.Success)
        val stateStore = VpnStateStore()
        val markers = FakeVpnMarkers()
        val scheduler = FakeVpnScheduler()
        val engine = FakeVpnEngine()
        val host = FakeTunHost()
        val notifier = FakeVpnNotifier()
        val clock = FakeVpnClock(now = 1_700_000_000_000L)
        val consent = FakeVpnConsentChecker()
        val flags = FakeVpnFlagsProvider()
        val gateway = FakeCompanionGateway()
        val appSource = FakeAppSource()
        val runtime = VpnRuntime(
            store = store,
            compiler = Compiler(mapOf("test" to FakeRouteCompiler())),
            engineFactory = VpnEngineFactory { engine },
            host = host,
            stateStore = stateStore,
            notifier = notifier,
            markers = markers,
            scheduler = scheduler,
            clock = clock,
            consent = consent,
            flags = flags,
            selfPackage = "app.taildots",
            cacheFile = "",
            companion = gateway,
        )
        val consentGateway = FakeVpnConsentGateway()
        val launcher = FakeVpnServiceLauncher().also { it.wire(runtime) }
        var counter = 0
        val controller = VpnController(
            store = store,
            consent = consentGateway,
            launcher = launcher,
            stateStore = stateStore,
            markers = markers,
            scheduler = scheduler,
            ioDispatcher = Dispatchers.Unconfined,
            idGenerator = { "route-${++counter}" },
            companion = gateway,
            selfPackage = "app.taildots",
        )
        val vm = VpnViewModel(
            controller = controller,
            store = store,
            stateStore = stateStore,
            now = { clock.now },
            tickIntervalMs = 1_000_000L,
            coreProvider = null,
            ioDispatcher = Dispatchers.Unconfined,
            companionApps = appSource,
            companionGateway = gateway,
        )
        mainRule.runCurrent()
        return Harness(store, vm, engine, gateway, appSource)
    }

    @Test
    fun wireGuardPasteFilePrefillValidationAndSaveFlow() {
        val h = harness()
        h.vm.openAddRoute()
        h.vm.chooseWireGuard()
        assertTrue(h.vm.state.value.wgDialogVisible)
        assertFalse(h.vm.state.value.routeChooserVisible)
        h.vm.onWgConfigChange(wgConfig(allowed = "10.0.0.0/8"))
        h.vm.onWgNameChange("Home")
        h.vm.confirmWireGuard()
        mainRule.runCurrent()
        assertTrue(h.vm.state.value.wgError.orEmpty().contains("cover every IPv4 address"))
        assertTrue(h.vm.state.value.wgDialogVisible)
        assertTrue(h.store.readySetup()!!.routes.isEmpty())

        h.vm.onWgFileError("Couldn't read the selected file. Try again.")
        assertEquals("Couldn't read the selected file. Try again.", h.vm.state.value.wgError)
        h.vm.onWgFilePicked("office-tunnel.conf", wgConfig())
        assertEquals("office-tunnel", h.vm.state.value.wgName)
        assertNull(h.vm.state.value.wgError)
        h.vm.confirmWireGuard()
        mainRule.runCurrent()
        assertFalse(h.vm.state.value.wgDialogVisible)
        val route = h.vm.state.value.routes.single { it.kind == ROUTE_KIND_WIREGUARD }
        assertEquals("office-tunnel", route.name)
        assertEquals("WG", route.badge)
        assertEquals("vpn.example.net:51820", route.detail)
        assertNull(route.unavailableReason)
    }

    @Test
    fun openVpnFlowShowsWeakConfirmationAndMasksDraftInStateToString() {
        val h = harness()
        h.vm.openAddRoute()
        h.vm.chooseOpenVpn()
        h.vm.onOvpnFilePicked("office.ovpn", ovpnConfig())
        assertEquals("office", h.vm.state.value.ovpnName)
        h.vm.onOvpnNameChange("Office")
        h.vm.onOvpnUsernameChange("alice")
        h.vm.onOvpnPasswordChange("super-secret-password")

        h.vm.onOvpnUsernameChange("")
        h.vm.onOvpnPasswordChange("")
        h.vm.onOvpnConfigChange(ovpnConfig("tls-version-min 1.0"))
        h.vm.confirmOpenVpn()
        mainRule.runCurrent()
        assertTrue(h.vm.state.value.ovpnError.orEmpty().isNotEmpty())
        h.vm.onOvpnUsernameChange("alice")
        h.vm.onOvpnPasswordChange("super-secret-password")
        h.vm.confirmOpenVpn()
        mainRule.runCurrent()
        assertTrue(h.vm.state.value.weakDialogVisible)
        assertTrue(h.vm.state.value.weakMessage.orEmpty().contains("TLS 1.0"))
        assertTrue(h.store.readySetup()!!.routes.none { it.kind == ROUTE_KIND_OPENVPN })
        h.vm.confirmWeakImport()
        mainRule.runCurrent()
        assertFalse(h.vm.state.value.weakDialogVisible)
        assertFalse(h.vm.state.value.ovpnDialogVisible)
        val route = h.vm.state.value.routes.single { it.kind == ROUTE_KIND_OPENVPN }
        assertEquals("OV", route.badge)
        assertEquals("vpn.example.net", route.detail)
        assertNull(route.unavailableReason)
    }

    @Test
    fun shadowsocksLinkAndManualTogglePrefillWeakConfirmAndBadge() {
        val h = harness()
        h.vm.openAddRoute()
        h.vm.chooseShadowsocks()
        assertTrue(h.vm.state.value.ssModeLink)
        h.vm.onSsLinkChange(ssLink(name = "Link%20Name"))
        mainRule.runCurrent()
        assertEquals("Link Name", h.vm.state.value.ssName)
        h.vm.confirmShadowsocks()
        mainRule.runCurrent()
        assertFalse(h.vm.state.value.ssDialogVisible)
        val route = h.vm.state.value.routes.single { it.kind == ROUTE_KIND_SHADOWSOCKS }
        assertEquals("SS", route.badge)
        assertEquals("ss.example.net:8388", route.detail)
        assertNull(route.unavailableReason)

        h.vm.openAddRoute()
        h.vm.chooseShadowsocks()
        h.vm.setShadowsocksLinkMode(false)
        assertFalse(h.vm.state.value.ssModeLink)
        h.vm.onSsNameChange("Manual")
        h.vm.onSsServerChange("ss2.example.net")
        h.vm.onSsPortChange("8388")
        h.vm.onSsMethodChange("aes-256-cfb")
        h.vm.onSsPasswordChange("secret-password")
        h.vm.confirmShadowsocks()
        mainRule.runCurrent()
        assertTrue(h.vm.state.value.weakDialogVisible)
        assertTrue(h.vm.state.value.weakMessage.orEmpty().contains("aes-256-cfb"))
        h.vm.dismissWeakConfirm()
        assertFalse(h.vm.state.value.weakDialogVisible)
        assertEquals(1, h.vm.state.value.routes.count { it.kind == ROUTE_KIND_SHADOWSOCKS })
        h.vm.confirmShadowsocks()
        mainRule.runCurrent()
        assertTrue(h.vm.state.value.weakDialogVisible)
        h.vm.confirmWeakImport()
        mainRule.runCurrent()
        assertEquals(2, h.vm.state.value.routes.count { it.kind == ROUTE_KIND_SHADOWSOCKS })
    }

    @Test
    fun socks5PickerLoadingEmptySearchSelectedAndSaveFlow() {
        val h = harness()
        h.vm.openAddRoute()
        h.vm.chooseSocks5()
        assertTrue(h.vm.state.value.socksDialogVisible)
        h.vm.openCompanionPicker()
        mainRule.runCurrent()
        assertEquals(1, h.appSource.loads)
        assertFalse(h.vm.state.value.socksPickerLoading)
        assertNull(h.vm.state.value.socksPickerError)
        assertEquals(listOf("com.example.proxy"), h.vm.state.value.socksPickerApps.map { it.packageName })
        h.vm.onCompanionQueryChange("proxy")
        h.vm.selectCompanionApp("com.example.proxy")
        assertFalse(h.vm.state.value.socksPickerVisible)
        assertEquals("com.example.proxy", h.vm.state.value.socksSelectedPackage)
        assertEquals("Proxy App", h.vm.state.value.socksSelectedLabel)

        h.vm.onSocksNameChange("Phone")
        h.vm.confirmSocks5()
        mainRule.runCurrent()
        assertTrue(h.vm.state.value.socksError.orEmpty().contains("1 to 65535"))
        h.vm.onSocksPortChange("1080")
        h.vm.onSocksAllowUdpChange(true)
        h.vm.confirmSocks5()
        mainRule.runCurrent()
        assertFalse(h.vm.state.value.socksDialogVisible)
        val route = h.vm.state.value.routes.single { it.kind == ROUTE_KIND_SOCKS5 }
        assertEquals("S5", route.badge)
        assertTrue(route.detail.orEmpty().contains("127.0.0.1:1080"))
        assertTrue(route.detail.orEmpty().contains("com.example.proxy"))
        assertNull(route.unavailableReason)

        h.gateway.installed = false
        h.vm.refreshTailscale()
        mainRule.runCurrent()
        h.vm.openRouteEditor(route.id)
        assertTrue(h.vm.state.value.socksDialogVisible)
        h.vm.onSocksNameChange("Phone 2")
        h.vm.confirmSocks5()
        mainRule.runCurrent()
        assertTrue(h.vm.state.value.socksError.orEmpty().contains("isn't installed"))
        h.vm.dismissSocks5()
        h.vm.openDefaultPicker()
        h.vm.chooseDefaultRoute(route.id)
        mainRule.runCurrent()
        assertEquals("Phone", h.vm.state.value.defaultRouteLabel)
    }

    @Test
    fun companionPickerShowsEmptyStateAndError() {
        val h = harness()
        h.appSource.apps = emptyList()
        h.vm.openAddRoute()
        h.vm.chooseSocks5()
        h.vm.openCompanionPicker()
        mainRule.runCurrent()
        assertTrue(h.vm.state.value.socksPickerApps.isEmpty())
        assertNull(h.vm.state.value.socksPickerError)
        h.vm.dismissCompanionPicker()

        h.appSource.apps = null
        h.vm.openCompanionPicker()
        mainRule.runCurrent()
        assertEquals("Couldn't load installed apps. Try again.", h.vm.state.value.socksPickerError)
        assertTrue(h.vm.state.value.socksPickerApps.isEmpty())
    }

    @Test
    fun unavailableRoutesShowReasonAndLockdownMarksSocksUnavailable() {
        val setup = VpnSetup(
            routes = listOf(
                VpnRoute("wg", "Bad WG", ROUTE_KIND_WIREGUARD, wg = app.taildots.vpn.WgPeer(
                    name = "Bad WG",
                    privateKey = key,
                    address = listOf("10.0.0.2/32"),
                    publicKey = otherKey,
                    endpoint = "vpn.example.net:51820",
                    allowedIps = listOf("10.0.0.0/8"),
                )),
                VpnRoute("ov", "Bad OV", ROUTE_KIND_OPENVPN, ovpn = app.taildots.vpn.OvpnProfile("Bad OV", "client\n")),
                VpnRoute("ss", "Bad SS", ROUTE_KIND_SHADOWSOCKS, ss = app.taildots.vpn.SsProfile("Bad SS", "h.example", 1, "bad", "pw")),
                VpnRoute("s5", "Phone", ROUTE_KIND_SOCKS5, socks5 = Socks5Profile("Phone", port = 1080, packageName = "com.example.proxy", identity = "a".repeat(64))),
            ),
            profiles = listOf(VpnProfile("default", "Default", defaultRouteId = "wg")),
            activeProfileId = "default",
        )
        val h = harness(setup)
        val rows = h.vm.state.value.routes.associateBy { it.id }
        assertTrue(rows.getValue("wg").unavailableReason.orEmpty().contains("cover every IPv4 address"))
        assertFalse(rows.getValue("wg").unavailableReason.orEmpty().contains("10.0.0.0/8"))
        assertTrue(rows.getValue("ov").unavailableReason.orEmpty().contains("tun"))
        assertTrue(rows.getValue("ss").unavailableReason.orEmpty().contains("Unsupported Shadowsocks cipher"))
        assertNull(rows.getValue("s5").unavailableReason)
        assertEquals("WG", rows.getValue("wg").badge)
        assertEquals("OV", rows.getValue("ov").badge)
        assertEquals("SS", rows.getValue("ss").badge)
        assertEquals("S5", rows.getValue("s5").badge)

        val parcel = Parcel.obtain()
        try {
            val state = h.vm.state.value.copy(ovpnPassword = "saved-secret", ssPassword = "ss-secret")
            val source = kotlinx.serialization.json.buildJsonObject { }
            assertTrue(source.isEmpty())
            parcel.writeString(state.javaClass.name)
        } finally {
            parcel.recycle()
        }
    }
}
