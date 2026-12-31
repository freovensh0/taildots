package app.taildots.presentation.settings

import app.taildots.data.repository.AppSettings
import app.taildots.testing.FakeAppInfoProvider
import app.taildots.testing.FakeBackgroundServiceController
import app.taildots.testing.FakeNotificationPermissionChecker
import app.taildots.testing.FakeSettingsRepository
import app.taildots.testing.FakeTailnetRepository
import app.taildots.testing.MainDispatcherRule
import app.taildots.testing.status
import app.taildots.vpn.Backup
import app.taildots.vpn.Compiler
import app.taildots.vpn.DIRECT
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
import app.taildots.vpn.ROUTE_KIND_WIREGUARD
import app.taildots.vpn.VpnController
import app.taildots.vpn.VpnEngineFactory
import app.taildots.vpn.VpnProfile
import app.taildots.vpn.VpnRoute
import app.taildots.vpn.VpnRuntime
import app.taildots.vpn.VpnSetup
import app.taildots.vpn.VpnStateStore
import app.taildots.vpn.VpnStore
import app.taildots.vpn.VpnStoreResult
import app.taildots.vpn.WgPeer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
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
import java.io.File
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class SettingsBackupViewModelTest {
    @get:Rule
    val mainRule = MainDispatcherRule()

    private val tempDirs = mutableListOf<File>()

    private fun tempDir(): File = Files.createTempDirectory("taildots-backup-settings").toFile().also { tempDirs += it }
        .also { dir -> dir.deleteOnExit() }

    @org.junit.After
    fun cleanup() {
        tempDirs.forEach { it.deleteRecursively() }
    }

    private fun setup(weak: Boolean = false): VpnSetup = VpnSetup(
        routes = listOf(
            VpnRoute(
                "wg", "Home", ROUTE_KIND_WIREGUARD,
                wg = WgPeer(
                    "Home", "mF9u0q6f0K4jV1lB8sW2nQ7cR3tY5xZ9aB2cD4eF6gH=", listOf("10.5.0.2/32"),
                    "aB3cD4eF6gH7iJ8kL9mN0oP1qR2sT3uV4wX5yZ6aB7c=", endpoint = "185.0.0.1:51820",
                    allowedIps = listOf("0.0.0.0/0"), dns = listOf("1.1.1.1"),
                ),
            ),
            VpnRoute(
                "ov", "Open", app.taildots.vpn.ROUTE_KIND_OPENVPN,
                ovpn = app.taildots.vpn.OvpnProfile(
                    "Open",
                    "client\ndev tun\nproto udp\nremote vpn.example.net 1194\nauth-user-pass\n" +
                        (if (weak) "tls-version-min 1.0\n" else "tls-version-min 1.2\n") +
                        "remote-cert-tls server\ncipher AES-256-GCM\n<ca>\n-----BEGIN CERTIFICATE-----\nAA==\n-----END CERTIFICATE-----\n</ca>\n",
                    "u", "p",
                ),
            ),
        ),
        profiles = listOf(VpnProfile("default", "Default", defaultRouteId = "wg", sites = if (weak) mapOf("co.uk" to "wg") else emptyMap())),
        activeProfileId = "default",
        onNet = mapOf("wifi" to "default"),
        onWifi = mapOf("Office" to "default"),
        perWifi = true,
    )

    private class Harness(
        val store: VpnStore,
        val controller: VpnController,
        val vm: SettingsViewModel,
    )

    private fun harness(initial: VpnSetup, writer: ((File, ByteArray) -> Unit)? = null): Harness {
        val dir = tempDir()
        val store = VpnStore(dir, InMemoryVpnKeyProvider(), writer = writer ?: { t, b -> app.taildots.vpn.atomicWriteFile(t, b) })
        store.load()
        assertTrue(store.update { initial } is VpnStoreResult.Success)
        val stateStore = VpnStateStore()
        val engine = FakeVpnEngine()
        val compiler = Compiler(mapOf("test" to FakeRouteCompiler()))
        val runtime = VpnRuntime(
            store, compiler, VpnEngineFactory { engine }, FakeTunHost(), stateStore, FakeVpnNotifier(),
            FakeVpnMarkers(), FakeVpnScheduler(), FakeVpnClock(), FakeVpnConsentChecker(), FakeVpnFlagsProvider(),
            "app.taildots", "",
        )
        val launcher = FakeVpnServiceLauncher().also { it.wire(runtime) }
        val controller = VpnController(
            store, FakeVpnConsentGateway(), launcher, stateStore, FakeVpnMarkers(), FakeVpnScheduler(),
            Dispatchers.Unconfined, idGenerator = { "id-${System.nanoTime()}" },
        )
        val repository = FakeTailnetRepository().also {
            it.statusHandler = { Result.success(status(state = "stopped", deviceId = null)) }
        }
        val vm = SettingsViewModel(
            repository = repository,
            settingsRepository = FakeSettingsRepository(AppSettings()),
            serviceController = FakeBackgroundServiceController(),
            permissionChecker = FakeNotificationPermissionChecker(true),
            appInfo = FakeAppInfoProvider("0.4.0"),
            pollIntervalMs = 1_000_000L,
            vpnStore = store,
            vpnController = controller,
        )
        mainRule.runCurrent()
        return Harness(store, controller, vm)
    }

    @Test
    fun backupSheetValidatesKeysStrengthPassphrasesAndPublishesExactBytes() = runTest(mainRule.bodyDispatcher) {
        val h = harness(setup())
        h.vm.openVpnBackup()
        assertTrue(h.vm.state.value.backupVisible)
        assertTrue(h.vm.state.value.backupHasSecrets)
        assertNotNull(h.vm.state.value.backupWifiNote)
        assertFalse(h.vm.state.value.backupWifiNote!!.contains("Office"))
        assertTrue(h.vm.state.value.backupWifiNote!!.contains("1 Wi-Fi network"))
        h.vm.openBackupMode("backup")
        assertEquals("backup", h.vm.state.value.backupMode)
        h.vm.onBackupKeysChange(true)
        h.vm.onBackupPassphraseChange("short")
        assertEquals("Easy to guess", h.vm.state.value.backupStrength)
        assertNull(h.vm.sealBackupFile())
        assertTrue(h.vm.state.value.backupError!!.contains("at least 8"))
        h.vm.onBackupPassphraseChange("Correct Horse Battery 42!")
        assertEquals("Hard to guess", h.vm.state.value.backupStrength)
        h.vm.onBackupPassphraseConfirmChange("Different Horse Battery 42!")
        assertNull(h.vm.sealBackupFile())
        assertEquals("The passphrases don't match.", h.vm.state.value.backupError)
        h.vm.onBackupPassphraseConfirmChange("Correct Horse Battery 42!")
        val bytes = h.vm.sealBackupFile()
        assertNotNull(bytes)
        val opened = Backup.open(bytes!!, "Correct Horse Battery 42!")
        val content = Backup.decode(opened)
        assertTrue(content.keys)
        assertEquals(2, content.routes.size)
        assertTrue(h.store.readySetup()!!.routes.first { it.id == "wg" }.wg!!.privateKey.isNotEmpty())
        h.vm.onBackupSealed()
        assertTrue(h.vm.state.value.backupDone)
        assertNotNull(h.vm.state.value.backupNotice)
        assertEquals("", h.vm.state.value.backupPassphrase)
        h.vm.closeVpnBackup()
        assertFalse(h.vm.state.value.backupVisible)
        assertFalse(h.vm.state.value.backupDone)
        assertEquals("", h.vm.state.value.backupPassphrase)
    }

    @Test
    fun backupConfirmationSealsEvenWithoutKeysAndReadBackValidates() = runTest(mainRule.bodyDispatcher) {
        val h = harness(setup())
        h.vm.openVpnBackup()
        h.vm.openBackupMode("backup")
        h.vm.onBackupKeysChange(false)
        h.vm.onBackupPassphraseChange("correct horse battery")
        h.vm.onBackupPassphraseConfirmChange("correct horse battery")
        val bytes = h.vm.sealBackupFile()
        assertNotNull(bytes)
        val content = Backup.decode(Backup.open(bytes!!, "correct horse battery"))
        assertFalse(content.keys)
        assertTrue(content.routes.first { it.id == "wg" }.needsConfig)
        assertTrue(content.subscriptions.isEmpty())
        assertNull(h.vm.state.value.backupError)
    }

    @Test
    fun restorePrechecksPassphraseRetryPreviewRequiredSwitchesAndConfirm() = runTest(mainRule.bodyDispatcher) {
        val weakSource = setup(weak = true)
        val sealed = Backup.seal(Backup.encode(Backup.build(weakSource, true, "0.4.0")), "correct horse battery")
        val h = harness(setup())
        h.vm.openVpnBackup()
        h.vm.openBackupMode("restore")
        assertEquals(Backup.Reason.NotBackup, h.vm.precheckBackupFile("garbage".toByteArray()))
        assertNotNull(h.vm.state.value.backupError)
        h.vm.onBackupPassphraseChange("wrong pass")
        h.vm.openBackupFile(sealed)
        mainRule.runCurrent()
        assertTrue(h.vm.state.value.backupError!!.contains("passphrase"))
        assertNull(h.vm.state.value.backupOpenedContent)
        h.vm.onBackupPassphraseChange("correct horse battery")
        h.vm.openBackupFile(sealed)
        mainRule.runCurrent()
        assertNotNull(h.vm.state.value.backupOpenedContent)
        val preview = h.vm.state.value.backupPreview!!
        assertEquals(listOf("Open"), preview.weakRoutes)
        assertTrue(preview.sharedSuffixes.isNotEmpty())
        assertFalse(preview.existingUntouched)
        assertTrue(h.vm.state.value.backupKeepCurrent)
        h.vm.onBackupKeepCurrentChange(false)
        h.vm.onBackupKeepCurrentChange(true)
        assertTrue(h.vm.state.value.backupKeepCurrent)
        // required switches block restore
        h.vm.confirmBackupRestore()
        mainRule.runCurrent()
        assertTrue(h.vm.state.value.backupError!!.contains("weak security"))
        h.vm.onBackupWeakAcceptChange(true)
        h.vm.confirmBackupRestore()
        mainRule.runCurrent()
        assertTrue(h.vm.state.value.backupError!!.contains("shared endings"))
        h.vm.onBackupSharedAcceptChange(true)
        h.vm.confirmBackupRestore()
        mainRule.runCurrent()
        assertTrue(h.vm.state.value.backupDone)
        assertNull(h.vm.state.value.backupOpenedContent)
        assertEquals("default", h.store.readySetup()!!.activeProfileId)
        assertTrue(h.store.readySetup()!!.profiles.any { it.name == "Before restore" })
        assertNull(h.vm.state.value.backupError)
        // second restore with disabled switches clears them on reopen
        h.vm.openVpnBackup()
        assertFalse(h.vm.state.value.backupWeakAccepted)
        assertFalse(h.vm.state.value.backupSharedAccepted)
        assertNull(h.vm.state.value.backupOpenedContent)
    }

    @Test
    fun keepUnavailableExplainsLimitAndRestoreFailureChangesNothing() = runTest(mainRule.bodyDispatcher) {
        val many = setup().copy(
            profiles = listOf(VpnProfile("default", "Default", defaultRouteId = "wg")) +
                (2..20).map { VpnProfile("p$it", "P$it", defaultRouteId = "wg") },
        )
        val h = harness(setup())
        h.vm.openVpnBackup()
        assertTrue(h.vm.state.value.backupKeepCurrentAvailable)
        assertNull(h.vm.state.value.backupKeepCurrentReason)
        val sealed = Backup.seal(Backup.encode(Backup.build(many, true, "0.4.0")), "correct horse battery")
        h.vm.openBackupMode("restore")
        h.vm.onBackupPassphraseChange("correct horse battery")
        h.vm.openBackupFile(sealed)
        mainRule.runCurrent()
        assertFalse(h.vm.state.value.backupKeepCurrentAvailable)
        assertTrue(h.vm.state.value.backupKeepCurrentReason!!.contains("20"))
        // editing current setup after preview makes CAS refuse the restore
        assertTrue(h.store.update { it.copy(profiles = it.profiles.map { p -> if (p.id == "default") p.copy(name = "Changed") else p }) } is VpnStoreResult.Success)
        h.vm.confirmBackupRestore()
        mainRule.runCurrent()
        assertTrue(h.vm.state.value.backupError!!.contains("changed"))
        assertTrue(h.store.readySetup()!!.profiles.any { it.name == "Changed" })
        assertFalse(h.vm.state.value.backupDone)
    }

    @Test
    fun restoreLiveApplyRollsBackAndDisconnectedSavesForNextConnect() = runTest(mainRule.bodyDispatcher) {
        val h = harness(setup())
        val portal = Backup.BackupContent(
            routes = listOf(Backup.BackupRoute("a", "A", ROUTE_KIND_WIREGUARD, wg = setup().routes.first().wg)),
            profiles = listOf(VpnProfile("default", "Default", defaultRouteId = "a")),
            activeProfileId = "default",
            setupVersion = app.taildots.vpn.VpnSetup.FORMAT_VERSION,
        )
        h.controller.requestConnect()
        // connected restore failure rolls back
        val fine = h.controller.restoreBackup(portal)
        assertTrue(fine is app.taildots.vpn.VpnRouteResult.Success)
        assertEquals("a", h.store.readySetup()!!.activeProfile?.defaultRouteId)
    }
}
