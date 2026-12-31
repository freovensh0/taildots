package app.taildots.vpn

import java.io.File
import java.nio.file.Files
import java.util.Base64
import app.taildots.core.TailnetStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OwnVpnControllerTest {
    private val tempDirs = mutableListOf<File>()

    @After
    fun cleanup() {
        tempDirs.forEach { it.deleteRecursively() }
    }

    private fun tempDir(): File =
        Files.createTempDirectory("taildots-own-controller").toFile().also { tempDirs += it }

    private class FakeCompanionGateway : VpnCompanionGateway {
        var installed = true
        var identityResult: AppIdentity? = AppIdentity("a".repeat(64), emptySet())
        var uidValue: Int? = 10123
        var owners: List<String> = listOf("com.example.proxy")
        var listening = true
        var failProblem: String? = null
        override fun isInstalled(packageName: String): Boolean = installed
        override fun identity(packageName: String): AppIdentity? = identityResult
        override fun uid(packageName: String): Int? = uidValue
        override fun packagesForUid(uid: Int): List<String> = owners
        override fun isListening(port: Int): Boolean = listening
        override fun socketOwnerUid(protocol: Int, local: java.net.InetSocketAddress, remote: java.net.InetSocketAddress): Int? = uidValue
        override fun problem(profile: Socks5Profile, selfPackage: String): String? = failProblem ?: super.problem(profile, selfPackage)
    }

    private class FakeConsentGateway(var lockdownValue: Boolean = false) : VpnConsentGateway {
        override fun prepareIntent(): android.content.Intent? = null
        override fun lockdown(): Boolean = lockdownValue
    }

    private class Harness(
        val store: VpnStore,
        val stateStore: VpnStateStore,
        val engine: FakeVpnEngine,
        val launcher: FakeVpnServiceLauncher,
        val controller: VpnController,
        val companion: FakeCompanionGateway,
        val consent: FakeConsentGateway,
        val flags: FakeVpnFlagsProvider,
        val bridges: RecordingBridges,
    )

    private class RecordingBridges : VpnBridgeFactory {
        val created = mutableListOf<Socks5Bridge>()
        override fun start(
            profile: Socks5Profile,
            forbiddenPorts: Set<Int>,
            gateway: VpnCompanionGateway,
            onFailure: (() -> Unit)?,
        ): Socks5Bridge = Socks5Bridge.start(
            "127.0.0.1",
            profile.port,
            profile.username,
            profile.password,
            forbiddenPorts,
            udpEnabled = profile.allowUdp,
            udpRelayOwnerVerified = if (profile.allowUdp) { _, _ -> true } else null,
            onFailure = onFailure,
        ) { true }.also { created += it }
    }

    companion object {
        private var idCounter = 0
    }

    private fun harness(
        setup: VpnSetup = VpnSetup(
            routes = listOf(VpnRoute("a", "Route A", "test")),
            profiles = listOf(VpnProfile(INITIAL_PROFILE_ID, "Default", defaultRouteId = "a")),
            activeProfileId = INITIAL_PROFILE_ID,
        ),
        configure: (Harness) -> Unit = {},
    ): Harness {
        val store = VpnStore(tempDir(), InMemoryVpnKeyProvider())
        store.load()
        assertTrue(store.update { setup } is VpnStoreResult.Success)
        val stateStore = VpnStateStore()
        val engine = FakeVpnEngine()
        val launcher = FakeVpnServiceLauncher()
        val companion = FakeCompanionGateway()
        val consent = FakeConsentGateway()
        val flags = FakeVpnFlagsProvider()
        val bridges = RecordingBridges()
        val notifier = FakeVpnNotifier()
        val markers = FakeVpnMarkers()
        val scheduler = FakeVpnScheduler()
        val compiler = Compiler(mapOf("test" to FakeRouteCompiler()))
        val runtime = VpnRuntime(
            store = store,
            compiler = compiler,
            engineFactory = VpnEngineFactory { engine },
            host = FakeTunHost(),
            stateStore = stateStore,
            notifier = notifier,
            markers = markers,
            scheduler = scheduler,
            clock = FakeVpnClock(),
            consent = FakeVpnConsentChecker(),
            flags = flags,
            selfPackage = "app.taildots",
            cacheFile = "",
            companion = companion,
            bridges = bridges,
        )
        launcher.wire(runtime)
        val controller = VpnController(
            store = store,
            consent = consent,
            launcher = launcher,
            stateStore = stateStore,
            markers = markers,
            scheduler = scheduler,
            ioDispatcher = Dispatchers.Unconfined,
            idGenerator = { "route-${idCounter++}" },
            companion = companion,
            selfPackage = "app.taildots",
        )
        val h = Harness(store, stateStore, engine, launcher, controller, companion, consent, flags, bridges)
        configure(h)
        return h
    }

    private val key = Base64.getEncoder().encodeToString(ByteArray(32) { (it * 7 + 3).toByte() })
    private val otherKey = Base64.getEncoder().encodeToString(ByteArray(32) { (it * 11 + 5).toByte() })
    private val certPem = "-----BEGIN CERTIFICATE-----\nAA==\n-----END CERTIFICATE-----"

    private fun wgConfig(allowed: String = "0.0.0.0/0"): String =
        "[Interface]\nPrivateKey = $key\nAddress = 10.0.0.2/32\n[Peer]\nPublicKey = $otherKey\nEndpoint = vpn.example.net:51820\nAllowedIPs = $allowed\n"

    private fun ovpnConfig(extra: String = ""): String =
        "client\ndev tun\nproto udp\nremote vpn.example.net 1194\nauth-user-pass\nremote-cert-tls server\ncipher AES-256-GCM\n<ca>\n$certPem\n</ca>\n" +
            if (extra.isNotBlank()) "$extra\n" else ""

    private fun ssLink(method: String = "aes-256-gcm"): String {
        val userinfo = Base64.getUrlEncoder().withoutPadding().encodeToString("$method:pw".toByteArray())
        return "ss://$userinfo@ss.example.net:8388#Server"
    }

    private fun assertInvalid(result: VpnRouteResult, contains: String = "") {
        assertTrue("Expected Invalid but was $result", result is VpnRouteResult.Invalid)
        if (contains.isNotEmpty()) {
            assertTrue((result as VpnRouteResult.Invalid).message.contains(contains, ignoreCase = true))
        }
    }

    @Test
    fun wireGuardOpenVpnShadowsocksAddValidatesPersistsSealedAndNeverEchoesSecrets() = runBlocking {
        val h = harness()
        assertEquals(VpnRouteResult.Success, h.controller.addWireGuardRoute("Home", wgConfig()))
        var setup = h.store.readySetup()!!
        val wg = setup.routes.first { it.kind == ROUTE_KIND_WIREGUARD }
        assertEquals("Home", wg.name)
        assertEquals(key, wg.wg!!.privateKey)
        assertEquals("vpn.example.net:51820", wg.wg!!.endpoint)
        assertFalse(h.store.state.value.toString().contains(key))

        assertInvalid(h.controller.addWireGuardRoute("Home", wgConfig()), "already exists")
        assertInvalid(h.controller.addWireGuardRoute("Bad", wgConfig(allowed = "10.0.0.0/8")), "cover every IPv4 address")
        assertInvalid(h.controller.addWireGuardRoute("Bad", wgConfig().replace(key, "secret-key")), "PrivateKey")
        assertFalse(h.store.readySetup()!!.routes.any { it.name == "Bad" })

        assertEquals(VpnRouteResult.Success, h.controller.addOpenVpnRoute("Office", ovpnConfig(), "alice", "openvpn-secret"))
        setup = h.store.readySetup()!!
        val ovpn = setup.routes.first { it.kind == ROUTE_KIND_OPENVPN }
        assertEquals("alice", ovpn.ovpn!!.username)
        assertEquals("openvpn-secret", ovpn.ovpn!!.password)
        assertInvalid(h.controller.addOpenVpnRoute("Office 2", ovpnConfig(), "", ""), "username and password")
        assertInvalid(h.controller.addOpenVpnRoute("Office 2", ovpnConfig(), "u", ""), "username and password")

        val weak = h.controller.addOpenVpnRoute("Weak", ovpnConfig("tls-version-min 1.0"), "u", "p")
        assertTrue(weak is VpnRouteResult.NeedsConfirmation)
        assertTrue((weak as VpnRouteResult.NeedsConfirmation).message.contains("TLS 1.0"))
        assertFalse(h.store.readySetup()!!.routes.any { it.name == "Weak" })
        assertEquals(VpnRouteResult.Success, h.controller.addOpenVpnRoute("Weak", ovpnConfig("tls-version-min 1.0"), "u", "p", importAnyway = true))
        assertTrue(h.store.readySetup()!!.routes.any { it.name == "Weak" })

        assertEquals(VpnRouteResult.Success, h.controller.addShadowsocksRoute("SS", ssLink()))
        setup = h.store.readySetup()!!
        val ss = setup.routes.first { it.kind == ROUTE_KIND_SHADOWSOCKS }
        assertEquals("ss.example.net", ss.ss!!.server)
        assertEquals(8388, ss.ss!!.port)
        assertInvalid(h.controller.addShadowsocksRoute("SS2", "ssconf://example/key"), "ssconf")
        val weakSs = h.controller.addShadowsocksRoute("SSWeak", ssLink("aes-256-cfb"))
        assertTrue(weakSs is VpnRouteResult.NeedsConfirmation)
        assertTrue((weakSs as VpnRouteResult.NeedsConfirmation).message.contains("aes-256-cfb"))
        assertEquals(VpnRouteResult.Success, h.controller.addShadowsocksRoute("SSWeak", ssLink("aes-256-cfb"), importAnyway = true))
        assertInvalid(
            h.controller.addShadowsocksRoute("Manual", "", SsProfile("Manual", "ss.example.net", 8388, "aes-256-gcm", "pw", "v2ray-plugin", "cert=/dev/zero")),
            "cert=",
        )
        assertEquals(VpnRouteResult.Success, h.controller.addShadowsocksRoute("Manual", "", SsProfile("Manual", "ss.example.net", 8388, "aes-256-gcm", "pw", "simple-obfs", "obfs=http")))
        assertEquals("obfs-local", h.store.readySetup()!!.routes.first { it.name == "Manual" }.ss!!.plugin)

        val dir = tempDir()
        val keys = InMemoryVpnKeyProvider()
        val store = VpnStore(dir, keys)
        store.load()
        val controller = VpnController(
            store = store,
            consent = FakeConsentGateway(),
            launcher = FakeVpnServiceLauncher(),
            stateStore = VpnStateStore(),
            markers = FakeVpnMarkers(),
            scheduler = FakeVpnScheduler(),
            ioDispatcher = Dispatchers.Unconfined,
            idGenerator = { "route-${idCounter++}" },
        )
        assertEquals(VpnRouteResult.Success, controller.addWireGuardRoute("Home", wgConfig()))
        assertEquals(VpnRouteResult.Success, controller.addOpenVpnRoute("Office", ovpnConfig(), "alice", "openvpn-secret"))
        val sealed = File(dir, "setup.bin").readBytes()
        val raw = String(sealed, Charsets.ISO_8859_1)
        for (secret in listOf(key, otherKey, "vpn.example.net", "alice", "openvpn-secret", "BEGIN CERTIFICATE")) {
            assertFalse("sealed store leaked $secret", raw.contains(secret))
        }
        val reopened = VpnStore(dir, keys)
        val loaded = reopened.load() as VpnStoreState.Ready
        assertEquals("alice", loaded.setup.routes.first { it.kind == ROUTE_KIND_OPENVPN }.ovpn!!.username)
        assertEquals(key, loaded.setup.routes.first { it.kind == ROUTE_KIND_WIREGUARD }.wg!!.privateKey)
    }

    @Test
    fun socks5ValidatesCompanionPinPortCredentialsUdpAndLockdown() = runBlocking {
        val h = harness()
        assertEquals(
            VpnRouteResult.Success,
            h.controller.addSocks5Route("Phone", "com.example.proxy", 1080, "", "", allowUdp = false),
        )
        val route = h.store.readySetup()!!.routes.first { it.kind == ROUTE_KIND_SOCKS5 }
        assertEquals("127.0.0.1", route.socks5!!.host)
        assertEquals("a".repeat(64), route.socks5!!.identity)
        assertFalse(route.socks5!!.allowUdp)
        assertFalse(route.socks5!!.authRequired)
        assertFalse(route.toString().contains("com.example.proxy"))

        assertInvalid(h.controller.addSocks5Route("Phone 2", "com.example.proxy", 0, "", "", false), "1 to 65535")
        assertInvalid(h.controller.addSocks5Route("Phone 2", "com.example.proxy", 1080, "user", "", false), "both a username and a password")
        assertInvalid(h.controller.addSocks5Route("Phone 2", "com.example.proxy", 1080, "u".repeat(300), "p", false), "255")
        assertInvalid(h.controller.addSocks5Route("Phone 2", "app.taildots", 1080, "", "", false), "taildots")
        h.companion.identityResult = null
        assertInvalid(h.controller.addSocks5Route("Phone 2", "com.example.proxy", 1080, "", "", false), "signing identity")
        h.companion.identityResult = AppIdentity("a".repeat(64), emptySet())
        h.companion.owners = listOf("com.example.proxy", "com.example.other")
        assertInvalid(h.controller.addSocks5Route("Phone 2", "com.example.proxy", 1080, "", "", false), "shares its user ID")
        h.companion.owners = listOf("com.example.proxy")
        h.companion.listening = false
        assertInvalid(h.controller.addSocks5Route("Phone 2", "com.example.proxy", 1080, "", "", false), "isn't listening")
        h.companion.listening = true
        h.companion.installed = false
        assertInvalid(h.controller.addSocks5Route("Phone 2", "com.example.proxy", 1080, "", "", false), "isn't installed")
        h.companion.installed = true
        h.consent.lockdownValue = true
        assertInvalid(h.controller.addSocks5Route("Phone 2", "com.example.proxy", 1080, "", "", false), "Block connections without VPN")
        h.consent.lockdownValue = false
        assertEquals(
            VpnRouteResult.Success,
            h.controller.addSocks5Route("Phone UDP", "com.example.proxy", 1081, "u", "p", allowUdp = true),
        )
        val udp = h.store.readySetup()!!.routes.first { it.name == "Phone UDP" }.socks5!!
        assertTrue(udp.allowUdp)
        assertTrue(udp.authRequired)

        assertEquals(VpnRouteResult.Success, h.controller.setDefaultRoute(route.id))
        h.consent.lockdownValue = true
        val udpId = h.store.readySetup()!!.routes.first { it.name == "Phone UDP" }.id
        assertInvalid(h.controller.setDefaultRoute(udpId), "Block connections without VPN")
    }

    @Test
    fun updateRoutesValidatesAndPersistsAllTypes() = runBlocking {
        val h = harness()
        assertEquals(VpnRouteResult.Success, h.controller.addWireGuardRoute("Home", wgConfig()))
        assertEquals(VpnRouteResult.Success, h.controller.addOpenVpnRoute("Office", ovpnConfig(), "alice", "secret"))
        assertEquals(VpnRouteResult.Success, h.controller.addTailnetRoute("Tailnet"))
        val wg = h.store.readySetup()!!.routes.first { it.kind == ROUTE_KIND_WIREGUARD }
        val ovpn = h.store.readySetup()!!.routes.first { it.kind == ROUTE_KIND_OPENVPN }
        val tailnet = h.store.readySetup()!!.routes.first { it.kind == ROUTE_KIND_TAILNET }

        assertInvalid(h.controller.updateTailnetRoute(tailnet.id, " "), "route name")
        assertInvalid(h.controller.updateTailnetRoute("missing", "Name"), "not found")
        assertInvalid(h.controller.updateExitRoute(tailnet.id, "Name"), "not found")
        assertEquals(VpnRouteResult.Success, h.controller.updateTailnetRoute(tailnet.id, "My tailnet"))
        assertEquals("My tailnet", h.store.readySetup()!!.route(tailnet.id)?.name)

        assertEquals(VpnRouteResult.Success, h.controller.updateWireGuardRoute(wg.id, "Home 2", wgConfig()))
        val updatedWg = h.store.readySetup()!!.route(wg.id)!!
        assertEquals("Home 2", updatedWg.name)
        assertEquals("Home 2", updatedWg.wg?.name)
        assertInvalid(h.controller.updateWireGuardRoute(wg.id, "Home 3", "bogus"), "config")

        assertEquals(VpnRouteResult.Success, h.controller.updateOpenVpnRoute(ovpn.id, "Office 2", ovpnConfig(), "bob", "pw2"))
        val updatedOvpn = h.store.readySetup()!!.route(ovpn.id)!!
        assertEquals("Office 2", updatedOvpn.name)
        assertEquals("bob", updatedOvpn.ovpn?.username)
        assertEquals("pw2", updatedOvpn.ovpn?.password)
        assertInvalid(h.controller.updateOpenVpnRoute(ovpn.id, "Office 3", "not-a-config", "", ""))

        assertEquals(VpnRouteResult.Success, h.controller.addSocks5Route("Phone", "com.example.proxy", 1080, "", "", false))
        val socks = h.store.readySetup()!!.routes.first { it.kind == ROUTE_KIND_SOCKS5 }
        assertEquals(VpnRouteResult.Success, h.controller.updateSocks5Route(socks.id, "Phone 2", "com.example.proxy", 1081, "u", "p", true))
        val updatedSocks = h.store.readySetup()!!.route(socks.id)!!
        assertEquals("Phone 2", updatedSocks.name)
        assertEquals(1081, updatedSocks.socks5?.port)
        assertTrue(updatedSocks.socks5?.allowUdp == true)
        h.companion.installed = false
        assertInvalid(h.controller.updateSocks5Route(socks.id, "Phone 3", "com.example.proxy", 1082, "", "", false), "isn't installed")
        h.companion.installed = true
        h.consent.lockdownValue = true
        assertInvalid(h.controller.updateSocks5Route(socks.id, "Phone 3", "com.example.proxy", 1082, "", "", false), "Block connections without VPN")
    }

    @Test
    fun connectedAddDefaultRemoveReloadLiveAndCompanionRemovalFailsClosed() = runBlocking {
        val h = harness()
        assertNull(h.controller.requestConnect())
        assertEquals(VpnPhase.On, h.stateStore.state.value.phase)
        assertEquals(VpnRouteResult.Success, h.controller.addWireGuardRoute("Home", wgConfig()))
        val wg = h.store.readySetup()!!.routes.first { it.kind == ROUTE_KIND_WIREGUARD }
        val commandsBefore = h.launcher.commands.size
        assertEquals(VpnRouteResult.Success, h.controller.setDefaultRoute(wg.id))
        assertTrue(h.launcher.commands.size > commandsBefore)
        assertEquals(VpnPhase.On, h.stateStore.state.value.phase)
        assertTrue(h.engine.started.last().contains("\"type\":\"wireguard\""))

        val refused = h.controller.removeRoute(wg.id)
        assertInvalid(refused, "Default (default)")
        assertNotNull(h.store.readySetup()!!.route(wg.id))
        assertEquals(VpnRouteResult.Success, h.controller.setDefaultRoute("a"))
        assertEquals(VpnRouteResult.Success, h.controller.removeRoute(wg.id))
        assertNull(h.store.readySetup()!!.route(wg.id))

        assertEquals(VpnRouteResult.Success, h.controller.addSocks5Route("Phone", "com.example.proxy", 1080, "", "", false))
        val socks = h.store.readySetup()!!.routes.first { it.kind == ROUTE_KIND_SOCKS5 }
        assertEquals(VpnRouteResult.Success, h.controller.setDefaultRoute(socks.id))
        assertEquals(VpnPhase.On, h.stateStore.state.value.phase)
        assertTrue(h.engine.started.last().contains("\"type\":\"socks\""))
        assertTrue(h.engine.started.last().contains("\"exclude_package\":[\"app.taildots\",\"com.example.proxy\"]"))

        h.companion.installed = false
        assertEquals(VpnRouteResult.Success, h.controller.addTailnetRoute("Tailnet"))
        assertEquals(VpnPhase.Blocked, h.stateStore.state.value.phase)
        assertTrue(h.stateStore.state.value.error.orEmpty().contains("isn't installed"))
        assertTrue(h.engine.started.last().contains("\"no_drop\":true"))
        assertTrue(h.bridges.created.none { it.isOpen() })
    }

    @Test
    fun failedLiveApplyRollsBackSelectionAndShowsError() = runBlocking {
        val h = harness()
        assertNull(h.controller.requestConnect())
        assertEquals(VpnRouteResult.Success, h.controller.addWireGuardRoute("Home", wgConfig()))
        val wg = h.store.readySetup()!!.routes.first { it.kind == ROUTE_KIND_WIREGUARD }
        h.engine.startFailure = { config -> if (config.contains("\"tag\":\"r-${wg.id}\"")) IllegalStateException("engine failed") else null }
        assertEquals(VpnRouteResult.Success, h.controller.setDefaultRoute(wg.id))
        assertEquals(VpnPhase.On, h.stateStore.state.value.phase)
        assertTrue(h.stateStore.state.value.error.orEmpty().contains("Couldn't apply VPN settings"))
        assertEquals("a", h.store.readySetup()!!.activeProfile?.defaultRouteId)
    }


    @Test
    fun localNameRulesPersistRefuseRouteRemovalValidateAndRefreshTailnetCopy() = runBlocking {
        val h = harness()
        assertEquals(VpnRouteResult.Success, h.controller.addWireGuardRoute("Home", wgConfig()))
        assertEquals(VpnRouteResult.Success, h.controller.addTailnetRoute("Tailnet"))
        val wg = h.store.readySetup()!!.routes.first { it.kind == ROUTE_KIND_WIREGUARD }
        val tailnet = h.store.readySetup()!!.routes.first { it.kind == ROUTE_KIND_TAILNET }
        assertEquals(VpnRouteResult.Success, h.controller.setDnsRule("LAN.", "192.168.1.1", wg.id))
        val rule = h.store.readySetup()!!.dnsRules.single()
        assertEquals("lan", rule.names)
        assertEquals("192.168.1.1", rule.server)
        assertInvalid(h.controller.setDnsRule("lan", "192.168.1.2", wg.id), "already have a rule")
        assertEquals(VpnRouteResult.Success, h.controller.setDnsRule("printer.lan", "192.168.1.2", wg.id))
        assertEquals(2, h.store.readySetup()!!.dnsRules.size)
        assertInvalid(h.controller.removeRoute(wg.id), "local-name rules")
        assertEquals(VpnRouteResult.Success, h.controller.setDnsRule("ts.example", "100.64.0.5", tailnet.id, tailnetStatus = TailnetStatus(state = "running", signedIn = true, ranges = listOf("100.64.0.0/10"))))
        assertInvalid(h.controller.setDnsRule("bad.example", "192.0.2.5", tailnet.id, tailnetStatus = TailnetStatus(state = "running", signedIn = true, ranges = listOf("100.64.0.0/10"))), "Tailnet")
        assertEquals(VpnRouteResult.Success, h.controller.setDnsRule("corp.example", "100.64.0.5", tailnet.id, tailnetStatus = TailnetStatus(state = "running", signedIn = true, ranges = listOf("100.64.0.0/10"))))
        assertEquals("Your rule for lan will answer these names.", h.controller.localNameDeleteNote("printer.lan"))
        assertEquals(VpnRouteResult.Success, h.controller.setTailnetDns(false))
        assertFalse(h.store.readySetup()!!.tailnetDnsToggle)
        assertEquals(VpnRouteResult.Success, h.controller.setTailnetDns(true))
        val report = """{"available":true,"controlURL":"https://controlplane.tailscale.com","tailnet":"example.com","selfUser":"user:1","magicDNSSuffix":"example.ts.net","routes":[{"domain":"corp.example","resolvers":[{"addr":"100.64.0.5","tailnet":true}]}]}"""
        val gateway = FakeTailscaleRouteGateway(statusResult = TailnetStatus(state = "running", signedIn = true, magicDnsSuffix = "example.ts.net", ranges = listOf("100.64.0.0/10"), controlUrl = "https://controlplane.tailscale.com"))
        val h2 = harness()
        val runtimeController = VpnController(
            store = h2.store,
            consent = FakeConsentGateway(),
            launcher = FakeVpnServiceLauncher(),
            stateStore = h2.stateStore,
            markers = FakeVpnMarkers(),
            scheduler = FakeVpnScheduler(),
            ioDispatcher = Dispatchers.Unconfined,
            idGenerator = { "route-${idCounter++}" },
            tailscale = gateway,
        )
        assertEquals(VpnRouteResult.Success, runtimeController.refreshTailnetDns(report, "running", live = true))
        val copy = h2.store.readySetup()!!.tailnetDnsCopy!!
        assertEquals("https://controlplane.tailscale.com", copy.controlUrl)
        assertEquals(listOf("corp.example"), copy.routes.map { it.names })
        val doubt = runtimeController.refreshTailnetDns(report, "needs_login", live = true, lost = true)
        assertEquals(VpnRouteResult.Success, doubt)
        assertFalse(h2.store.readySetup()!!.tailnetDnsCopy!!.confirmed)
        assertEquals(VpnRouteResult.Success, runtimeController.refreshTailnetDns(null, "running", live = true))
        assertNull(runtimeController.discardStaleTailnetDns("https://other.example").let { h2.store.readySetup()!!.tailnetDnsCopy })

        val dir = tempDir()
        val keys = InMemoryVpnKeyProvider()
        val store = VpnStore(dir, keys)
        store.load()
        val sealed = store.update { setup ->
            setup.copy(dnsRules = listOf(DnsRule("lan", "192.168.1.1", "wg")), tailnetDnsCopy = copy)
        }
        assertTrue(sealed is VpnStoreResult.Success)
        val raw = String(File(dir, "setup.bin").readBytes(), Charsets.ISO_8859_1)
        assertFalse(raw.contains("192.168.1.1"))
        assertFalse(raw.contains("corp.example"))
        val reopened = VpnStore(dir, keys).load() as VpnStoreState.Ready
        assertEquals("lan", reopened.setup.dnsRules.single().names)
        assertEquals("corp.example", reopened.setup.tailnetDnsCopy!!.routes.single().names)
    }

    @Test
    fun localNameLiveApplyRollbackKeepsPreviousRulesAndReportsSuffix() = runBlocking {
        val setup = VpnSetup(
            routes = listOf(
                VpnRoute("a", "Route A", "test"),
                VpnRoute("wg", "Home", ROUTE_KIND_WIREGUARD, wg = WgConf.parse(wgConfig(), "Home")),
            ),
            profiles = listOf(VpnProfile(INITIAL_PROFILE_ID, "Default", defaultRouteId = "a")),
            activeProfileId = INITIAL_PROFILE_ID,
        )
        val h = harness(setup)
        assertNull(h.controller.requestConnect())
        assertEquals(VpnPhase.On, h.stateStore.state.value.phase)
        h.engine.startFailure = { config -> if (config.contains("dns-local-lan")) IllegalStateException("engine failed") else null }
        val failed = h.controller.setDnsRule("lan", "192.168.1.1", "wg")
        assertInvalid(failed, "lan")
        assertTrue((failed as VpnRouteResult.Invalid).message.contains("couldn't be applied"))
        assertTrue(h.store.readySetup()!!.dnsRules.isEmpty())
        assertEquals(VpnPhase.On, h.stateStore.state.value.phase)
    }

    @Test
    fun rapidSerializedRouteCommandsKeepMonotonicIdsAndFinalState() = runBlocking {
        val h = harness()
        assertNull(h.controller.requestConnect())
        repeat(3) { index ->
            assertEquals(VpnRouteResult.Success, h.controller.addTailnetRoute("Tailnet $index"))
        }
        val ids = h.launcher.commands.map { it.commandId }
        assertEquals(ids.sorted(), ids)
        assertEquals(ids.distinct().size, ids.size)
        assertEquals(VpnPhase.On, h.stateStore.state.value.phase)
        assertEquals(3, h.store.readySetup()!!.routes.count { it.kind == ROUTE_KIND_TAILNET })
    }

    @Test
    fun dnsFilterPersistsValidatesAppliesLiveRollsBackAndSerializes() = runBlocking {
        val h = harness()
        assertEquals(VpnRouteResult.Success, h.controller.setFilterSelection("quad9"))
        var filter = h.store.readySetup()!!.filter
        assertEquals("quad9", filter.id)
        assertTrue(filter.routes)
        assertEquals(VpnRouteResult.Success, h.controller.setFilterDirect(true))
        assertEquals(VpnRouteResult.Success, h.controller.setFilterDirectApps(true))
        assertEquals(VpnRouteResult.Success, h.controller.setFilterAppOverride(" com.example.direct ", false))
        filter = h.store.readySetup()!!.filter
        assertTrue(filter.direct)
        assertTrue(filter.directApps)
        assertEquals(mapOf("com.example.direct" to false), filter.apps)
        assertEquals(VpnRouteResult.Success, h.controller.setFilterAppOverride("com.example.direct", null))
        assertTrue(h.store.readySetup()!!.filter.apps.isEmpty())
        assertInvalid(h.controller.setFilterSelection("nextdns", "bad-id"), "NextDNS")
        assertInvalid(h.controller.setFilterSelection(Filters.OWN, "http://bad"), "https://")
        assertInvalid(h.controller.setFilterSelection("nope"), "filter")
        assertInvalid(h.controller.setFilter(VpnFilter(id = "nextdns", value = "")), "NextDNS")
        assertEquals("quad9", h.store.readySetup()!!.filter.id)
        assertEquals("Quad9 · VPN routes", h.controller.filterDraftStatus().first)
        assertEquals(VpnRouteResult.Success, h.controller.setFilterRoutes(false))
        assertEquals("not applied", h.controller.filterDraftStatus().first)
        assertEquals(VpnRouteResult.Success, h.controller.setFilterSelection(null))
        filter = h.store.readySetup()!!.filter
        assertNull(filter.id)
        assertTrue(filter.direct)
        assertTrue(filter.directApps)
        assertFalse(filter.routes)
        assertEquals("Each provider's own blocking", h.controller.filterDraftStatus().first)

        val dir = tempDir()
        val keys = InMemoryVpnKeyProvider()
        val store = VpnStore(dir, keys)
        store.load()
        val setup = VpnSetup(
            routes = listOf(VpnRoute("a", "Route A", "test")),
            profiles = listOf(VpnProfile(INITIAL_PROFILE_ID, "Default", defaultRouteId = "a")),
            filter = VpnFilter(id = Filters.OWN, value = "https://secret.example/private-path", routes = true),
        )
        assertTrue(store.update { setup } is VpnStoreResult.Success)
        val raw = String(File(dir, "setup.bin").readBytes(), Charsets.ISO_8859_1)
        assertFalse(raw.contains("secret.example"))
        assertFalse(raw.contains("private-path"))
        val reopened = VpnStore(dir, keys).load() as VpnStoreState.Ready
        assertEquals("https://secret.example/private-path", reopened.setup.filter.value)

        val h2 = harness()
        assertNull(h2.controller.requestConnect())
        assertEquals(VpnPhase.On, h2.stateStore.state.value.phase)
        val before = h2.launcher.commands.size
        assertEquals(VpnRouteResult.Success, h2.controller.setFilterSelection("quad9"))
        assertTrue(h2.launcher.commands.size > before)
        assertEquals(VpnPhase.On, h2.stateStore.state.value.phase)
        assertTrue(h2.engine.started.last().contains("\"server\":\"9.9.9.9\""))
        h2.engine.startFailure = { config -> if (config.contains("\"server\":\"94.140.14.14\"")) IllegalStateException("engine failed") else null }
        val failed = h2.controller.setFilterSelection("adguard")
        assertInvalid(failed, "DNS filter")
        assertEquals("quad9", h2.store.readySetup()!!.filter.id)
        assertEquals(VpnPhase.On, h2.stateStore.state.value.phase)
        h2.engine.startFailure = null
        h2.controller.pause(PAUSE_MINUTES_5)
        val pausedCommands = h2.launcher.commands.size
        assertEquals(VpnRouteResult.Success, h2.controller.setFilterDirect(true))
        assertEquals(pausedCommands, h2.launcher.commands.size)
        assertTrue(h2.store.readySetup()!!.filter.direct)
        assertEquals(VpnPhase.Paused, h2.stateStore.state.value.phase)
        h2.controller.disconnect()
        assertEquals(VpnRouteResult.Success, h2.controller.setFilterRoutes(false))
        assertEquals(VpnPhase.Off, h2.stateStore.state.value.phase)
        assertFalse(h2.store.readySetup()!!.filter.routes)
    }

    @Test
    fun dnsFilterFailedSaveKeepsPreviousAndLiveApplyIsSerializedWithProfile() = runBlocking {
        var failWrites = false
        val dir = tempDir()
        val keys = InMemoryVpnKeyProvider()
        val store = VpnStore(dir, keys, writer = { target, bytes ->
            if (failWrites) throw java.io.IOException("disk full")
            atomicWriteFile(target, bytes)
        })
        store.load()
        val stateStore = VpnStateStore()
        val markers = FakeVpnMarkers()
        val scheduler = FakeVpnScheduler()
        val engine = FakeVpnEngine()
        val notifier = FakeVpnNotifier()
        val compiler = Compiler(mapOf("test" to FakeRouteCompiler()))
        val runtime = VpnRuntime(
            store, compiler, VpnEngineFactory { engine }, FakeTunHost(), stateStore, notifier, markers, scheduler,
            FakeVpnClock(), FakeVpnConsentChecker(), FakeVpnFlagsProvider(), "app.taildots", "",
        )
        val launcher = FakeVpnServiceLauncher().also { it.wire(runtime) }
        val controller = VpnController(
            store, FakeConsentGateway(), launcher, stateStore, markers, scheduler, Dispatchers.Unconfined,
            idGenerator = { "route-${idCounter++}" },
        )
        assertNull(controller.requestConnect())
        assertEquals(VpnPhase.Blocked, stateStore.state.value.phase)
        assertEquals(VpnRouteResult.Success, controller.addWireGuardRoute("Home", wgConfig()))
        val wg = store.readySetup()!!.routes.first { it.kind == ROUTE_KIND_WIREGUARD }
        assertEquals(VpnRouteResult.Success, controller.setDefaultRoute(wg.id))
        assertEquals(VpnPhase.On, stateStore.state.value.phase)
        failWrites = true
        val failed = controller.setFilterSelection("quad9")
        assertTrue(failed is VpnRouteResult.SaveFailed)
        assertNull(store.readySetup()!!.filter.id)
        failWrites = false
        assertTrue(controller.retrySave())
        assertEquals(VpnRouteResult.Success, controller.setFilterSelection("quad9"))
        val ids = launcher.commands.map { it.commandId }
        assertEquals(ids.sorted(), ids)
        assertEquals(ids.distinct().size, ids.size)
        assertEquals(VpnPhase.On, stateStore.state.value.phase)
    }

    @Test
    fun routeViaPersistsReferencesRefusesLiveRollsBackAndRestoresBackup() = runBlocking {
        val h = harness()
        assertEquals(VpnRouteResult.Success, h.controller.addWireGuardRoute("Home", wgConfig().replace("vpn.example.net", "185.0.0.1")))
        assertEquals(VpnRouteResult.Success, h.controller.addWireGuardRoute("Office", wgConfig().replace("vpn.example.net", "185.0.0.2")))
        val routes = h.store.readySetup()!!.routes
        val entry = routes.first { it.name == "Home" }
        val exit = routes.first { it.name == "Office" }
        assertInvalid(h.controller.setRouteVia(exit.id, entry.id, viaNative = true), "multi-hop")
        assertEquals(VpnRouteResult.Success, h.controller.setRouteVia(exit.id, entry.id))
        var setup = h.store.readySetup()!!
        assertEquals(entry.id, setup.route(exit.id)?.via)
        assertFalse(setup.route(exit.id)?.viaNative == true)
        assertInvalid(h.controller.removeRoute(entry.id), "Via entry")
        assertInvalid(h.controller.setRouteVia(entry.id, exit.id), "Via entry")
        assertEquals(VpnRouteResult.Success, h.controller.setRouteVia(exit.id, null))
        assertNull(h.store.readySetup()!!.route(exit.id)?.via)
        assertEquals(VpnRouteResult.Success, h.controller.setRouteVia(exit.id, entry.id))
        val content = Backup.build(h.store.readySetup()!!, includeKeys = true, appVersion = "0.1.0")
        val restored = Backup.toSetup(Backup.decode(Backup.encode(content)))
        assertEquals(entry.id, restored.route(exit.id)?.via)

        val h2 = harness()
        assertEquals(VpnRouteResult.Success, h2.controller.addWireGuardRoute("Home", wgConfig().replace("vpn.example.net", "185.0.0.1")))
        assertEquals(VpnRouteResult.Success, h2.controller.addWireGuardRoute("Office", wgConfig().replace("vpn.example.net", "185.0.0.2")))
        assertEquals(VpnRouteResult.Success, h2.controller.addWireGuardRoute("Other", wgConfig().replace("vpn.example.net", "185.0.0.3")))
        val r2 = h2.store.readySetup()!!.routes
        val e2 = r2.first { it.name == "Home" }
        val o2 = r2.first { it.name == "Other" }
        val x2 = r2.first { it.name == "Office" }
        assertEquals(VpnRouteResult.Success, h2.controller.setDefaultRoute(x2.id))
        assertNull(h2.controller.requestConnect())
        assertEquals(VpnPhase.On, h2.stateStore.state.value.phase)
        assertEquals(VpnRouteResult.Success, h2.controller.setRouteVia(x2.id, e2.id))
        assertEquals(VpnPhase.On, h2.stateStore.state.value.phase)
        assertTrue(h2.engine.started.last().contains("\"detour\":\"r-${e2.id}\""))
        h2.engine.startFailure = { config -> if (config.contains("\"detour\":\"r-${o2.id}\"")) IllegalStateException("engine failed") else null }
        val failed = h2.controller.setRouteVia(x2.id, o2.id)
        assertInvalid(failed, "Via")
        assertEquals(e2.id, h2.store.readySetup()!!.route(x2.id)?.via)
        assertEquals(VpnPhase.On, h2.stateStore.state.value.phase)

        val h3 = harness()
        assertEquals(VpnRouteResult.Success, h3.controller.addWireGuardRoute("Home", wgConfig().replace("vpn.example.net", "185.0.0.1")))
        assertEquals(VpnRouteResult.Success, h3.controller.addWireGuardRoute("Office", wgConfig().replace("vpn.example.net", "185.0.0.2")))
        val r3 = h3.store.readySetup()!!.routes
        val e3 = r3.first { it.name == "Home" }
        val x3 = r3.first { it.name == "Office" }
        assertEquals(VpnRouteResult.Success, h3.controller.setRouteVia(x3.id, e3.id))
        h3.consent.lockdownValue = false
        h3.store.update { it.copy(providerAccounts = mapOf("mullvad" to "{}")) }
        assertEquals(VpnRouteResult.Success, h3.controller.addProviderRoute("Mullvad", "mullvad", app.taildots.vpn.provider.ProviderLocation("mullvad", countryCode = "SE", country = "Sweden"), null, null))
        val providerRoute = h3.store.readySetup()!!.routes.first { it.kind == ROUTE_KIND_PROVIDER }
        assertEquals(VpnRouteResult.Success, h3.controller.setRouteVia(providerRoute.id, e3.id))
        val disguise = h3.controller.setProviderOption("mullvad", app.taildots.vpn.provider.DISGUISE_OPT, "shadowsocks")
        assertTrue(disguise is VpnProviderResult.Invalid)
        assertEquals(VpnRouteResult.Success, h3.controller.setRouteVia(providerRoute.id, null))
        val disguiseOk = h3.controller.setProviderOption("mullvad", app.taildots.vpn.provider.DISGUISE_OPT, "shadowsocks")
        assertEquals(VpnProviderResult.Success, disguiseOk)
        val viaRefused = h3.controller.setRouteVia(providerRoute.id, e3.id)
        assertInvalid(viaRefused, "Disguise")
    }
}
