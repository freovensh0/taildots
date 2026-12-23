package app.taildots.presentation.settings

import app.taildots.core.ClipboardDevice
import app.taildots.core.ClipboardInfo
import app.taildots.core.ClipboardStatus
import app.taildots.core.CoreErrorKind
import app.taildots.core.CoreFailure
import app.taildots.core.CoreStatus
import app.taildots.core.Grants
import app.taildots.data.repository.AppSettings
import app.taildots.testing.FakeAppInfoProvider
import app.taildots.testing.FakeBackgroundServiceController
import app.taildots.testing.FakeNotificationPermissionChecker
import app.taildots.testing.FakeSettingsRepository
import app.taildots.testing.FakeTailnetRepository
import app.taildots.testing.MainDispatcherRule
import app.taildots.testing.clipboardInfo
import app.taildots.testing.device
import app.taildots.testing.status
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class SettingsViewModelTest {

    @get:Rule
    val mainRule = MainDispatcherRule()

    private class Fixture(
        settings: AppSettings = AppSettings(),
        granted: Boolean = false,
    ) {
        val repository = FakeTailnetRepository()
        val settingsRepository = FakeSettingsRepository(settings)
        val serviceController = FakeBackgroundServiceController()
        val permissionChecker = FakeNotificationPermissionChecker(granted)
        val appInfo = FakeAppInfoProvider("0.1.0")
    }

    private fun createVm(
        fixture: Fixture,
        pollIntervalMs: Long = 1_000_000L,
        loginTimeoutMs: Long = 120_000L,
    ) = SettingsViewModel(
        repository = fixture.repository,
        settingsRepository = fixture.settingsRepository,
        serviceController = fixture.serviceController,
        permissionChecker = fixture.permissionChecker,
        appInfo = fixture.appInfo,
        pollIntervalMs = pollIntervalMs,
        loginTimeoutMs = loginTimeoutMs,
    )

    @Test
    fun initLoadsPermissionsVersionDevicesAndClipboard() = runTest(mainRule.bodyDispatcher) {
        val fixture = Fixture(AppSettings(deviceName = "my-phone"), granted = false)
        fixture.repository.statusHandler = {
            Result.success(status(state = "running", deviceName = "phone", pairedCount = 1, onlineCount = 1))
        }
        fixture.repository.devicesFlow.value = listOf(
            device(id = "peer-1", name = "laptop", paired = true, online = true),
            device(id = "self-1", name = "my-phone", paired = false, self = true),
        )
        val info = ClipboardInfo(
            status = ClipboardStatus(masterEnabled = true, tool = "wl-paste", lastSyncUnix = 1234L),
            devices = listOf(
                ClipboardDevice(nodeId = "peer-1", name = "laptop", paired = true, enabled = true, grant = true),
            ),
        )
        fixture.repository.clipboardInfoHandler = { Result.success(info) }

        val vm = createVm(fixture)
        mainRule.runCurrent()

        val state = vm.state.value
        assertEquals("0.1.0", state.appVersion)
        assertFalse(state.notificationsPermitted)
        assertEquals("my-phone", state.deviceName)
        assertEquals("my-phone", state.deviceNameInput)
        assertEquals("wl-paste", state.clipboardStatus?.tool)
        assertTrue(state.clipboardStatus?.masterEnabled ?: false)
        assertEquals(1, state.clipboardDevices.size)
        assertFalse(state.clipboardLoading)
        assertEquals(listOf("peer-1"), state.pairedDevices.map { it.nodeId })
        assertTrue(state.loggedIn)
        assertEquals("running", state.status?.state)

        fixture.permissionChecker.granted = true
        vm.refreshPermission()
        assertTrue(vm.state.value.notificationsPermitted)
        vm.openNotificationSettings()
        assertEquals(1, fixture.permissionChecker.settingsOpened)
    }

    @Test
    fun serviceToggleStartsAndStopsOnlyWhenEligible() = runTest(mainRule.bodyDispatcher) {
        val fixture = Fixture(AppSettings(loggedIn = false))
        fixture.repository.statusHandler = { Result.success(status(state = "stopped", deviceId = null)) }
        val vm = createVm(fixture, pollIntervalMs = 100L)
        mainRule.runCurrent()
        assertFalse(vm.state.value.loggedIn)

        vm.setServiceEnabled(false)
        mainRule.runCurrent()
        assertEquals(1, fixture.serviceController.stops)
        assertEquals(0, fixture.serviceController.starts)
        assertEquals("Background connection disabled.", vm.state.value.message)
        assertTrue(fixture.settingsRepository.calls.contains("setServiceEnabled:false"))

        vm.setServiceEnabled(true)
        mainRule.runCurrent()
        assertEquals(0, fixture.serviceController.starts)
        assertEquals("Background connection will start after sign-in.", vm.state.value.message)
        assertTrue(fixture.settingsRepository.calls.contains("setServiceEnabled:true"))

        fixture.repository.statusHandler = { Result.success(status(state = "running", deviceId = "self-1")) }
        mainRule.advanceTimeBy(101L)
        mainRule.runCurrent()
        assertTrue(vm.state.value.loggedIn)
        assertTrue(vm.state.value.status?.hasDevice == true)

        vm.setServiceEnabled(false)
        mainRule.runCurrent()
        assertEquals(2, fixture.serviceController.stops)
        vm.setServiceEnabled(true)
        mainRule.runCurrent()
        assertEquals(1, fixture.serviceController.starts)
        assertEquals("Background connection enabled.", vm.state.value.message)
        vm.setServiceEnabled(true)
        mainRule.runCurrent()
        assertEquals(1, fixture.serviceController.starts)
    }

    @Test
    fun notificationsToggleUpdatesSettings() = runTest(mainRule.bodyDispatcher) {
        val fixture = Fixture(AppSettings(notificationsEnabled = true))
        fixture.repository.statusHandler = { Result.success(status(state = "stopped", deviceId = null)) }
        val vm = createVm(fixture)
        mainRule.runCurrent()

        vm.setNotificationsEnabled(false)
        mainRule.runCurrent()
        assertTrue(fixture.settingsRepository.calls.contains("setNotificationsEnabled:false"))
        assertEquals("Notifications disabled.", vm.state.value.message)
        assertFalse(vm.state.value.notificationsEnabled)

        vm.setNotificationsEnabled(false)
        mainRule.runCurrent()
        assertEquals(1, fixture.settingsRepository.calls.count { it == "setNotificationsEnabled:false" })

        vm.setNotificationsEnabled(true)
        mainRule.runCurrent()
        assertTrue(fixture.settingsRepository.calls.contains("setNotificationsEnabled:true"))
        assertEquals("Notifications enabled.", vm.state.value.message)
        assertTrue(vm.state.value.notificationsEnabled)
    }

    @Test
    fun renameDeviceValidationSuccessAndFailure() = runTest(mainRule.bodyDispatcher) {
        val fixture = Fixture(AppSettings(deviceName = "old-phone"))
        fixture.repository.statusHandler = { Result.success(status(state = "running", deviceName = "old-phone")) }
        fixture.repository.renameHandler = { name ->
            Result.success(status(state = "running", deviceName = name))
        }
        val vm = createVm(fixture)
        mainRule.runCurrent()
        assertEquals("old-phone", vm.state.value.deviceName)

        vm.onDeviceNameInputChange("bad name")
        vm.renameDevice()
        mainRule.runCurrent()
        assertEquals("Use letters, digits and hyphens only.", vm.state.value.deviceNameError)
        assertTrue(fixture.repository.renamed.isEmpty())

        vm.onDeviceNameInputChange("")
        vm.renameDevice()
        mainRule.runCurrent()
        assertEquals("Enter a device name.", vm.state.value.deviceNameError)

        vm.onDeviceNameInputChange("new-phone")
        vm.renameDevice()
        mainRule.runCurrent()
        assertEquals(listOf("new-phone"), fixture.repository.renamed)
        assertTrue(fixture.settingsRepository.calls.contains("setDeviceName:new-phone"))
        assertEquals("new-phone", vm.state.value.deviceName)
        assertEquals("new-phone", vm.state.value.deviceNameInput)
        assertEquals("Device renamed to new-phone.", vm.state.value.message)
        assertFalse(vm.state.value.renaming)
        assertNull(vm.state.value.deviceNameError)

        fixture.repository.renameHandler = {
            Result.failure(CoreFailure(CoreErrorKind.Unknown, "name taken"))
        }
        vm.onDeviceNameInputChange("other-phone")
        vm.renameDevice()
        mainRule.runCurrent()
        assertEquals("name taken", vm.state.value.deviceNameError)
        assertFalse(vm.state.value.renaming)
    }

    @Test
    fun authKeyValidationAndSuccessfulSignIn() = runTest(mainRule.bodyDispatcher) {
        val fixture = Fixture(AppSettings(serviceEnabled = true, loggedIn = false))
        fixture.repository.statusHandler = { Result.success(status(state = "stopped", deviceId = null)) }
        fixture.repository.loginHandler = {
            Result.success(status(state = "running", deviceId = "self-1", deviceName = "phone"))
        }
        val vm = createVm(fixture)
        mainRule.runCurrent()

        vm.onAuthKeyChange("   ")
        vm.signInWithAuthKey()
        mainRule.runCurrent()
        assertEquals("Enter an auth key.", vm.state.value.authKeyError)
        assertTrue(fixture.repository.calls.none { it.startsWith("login:") })

        vm.onAuthKeyChange("tskey-auth-123")
        assertNull(vm.state.value.authKeyError)
        vm.signInWithAuthKey()
        mainRule.runCurrent()

        assertTrue(fixture.repository.calls.contains("login:tskey-auth-123"))
        assertEquals("", vm.state.value.authKey)
        assertNull(vm.state.value.authKeyError)
        assertNull(vm.state.value.error)
        assertFalse(vm.state.value.signingIn)
        assertTrue(vm.state.value.loggedIn)
        assertEquals("Signed in.", vm.state.value.message)
        assertTrue(fixture.settingsRepository.calls.contains("setLoggedIn:true"))
        assertEquals(1, fixture.serviceController.starts)
    }

    @Test
    fun authKeyRejectedByCoreAndFailureMapping() = runTest(mainRule.bodyDispatcher) {
        val fixture = Fixture(AppSettings(loggedIn = false))
        fixture.repository.statusHandler = { Result.success(status(state = "stopped", deviceId = null)) }
        fixture.repository.loginHandler = {
            Result.success(status(state = "needs_login", authUrl = "https://login.example/x"))
        }
        val vm = createVm(fixture)
        mainRule.runCurrent()

        vm.onAuthKeyChange("tskey-auth-rejected")
        vm.signInWithAuthKey()
        mainRule.runCurrent()
        assertEquals("Auth key was rejected. Check the key and try again.", vm.state.value.authKeyError)
        assertEquals("Auth key was rejected. Check the key and try again.", vm.state.value.error)
        assertFalse(vm.state.value.signingIn)
        assertFalse(vm.state.value.loggedIn)
        assertEquals(0, fixture.serviceController.starts)

        fixture.repository.loginHandler = {
            Result.failure(IllegalStateException("invalid auth key"))
        }
        vm.onAuthKeyChange("tskey-auth-bad")
        vm.signInWithAuthKey()
        mainRule.runCurrent()
        assertEquals("Auth key was rejected. Check the key and try again.", vm.state.value.error)
        assertEquals("Auth key was rejected. Check the key and try again.", vm.state.value.authKeyError)
        assertFalse(vm.state.value.signingIn)
    }

    @Test
    fun authKeySignInTimesOut() = runTest(mainRule.bodyDispatcher) {
        val fixture = Fixture(AppSettings(loggedIn = false))
        fixture.repository.statusHandler = { Result.success(status(state = "stopped", deviceId = null)) }
        val never = CompletableDeferred<Result<CoreStatus>>()
        fixture.repository.loginHandler = { never.await() }
        val vm = createVm(fixture, loginTimeoutMs = 50L)
        mainRule.runCurrent()

        vm.onAuthKeyChange("tskey-auth-wait")
        vm.signInWithAuthKey()
        mainRule.runCurrent()
        assertTrue(vm.state.value.signingIn)

        mainRule.advanceTimeBy(51L)
        mainRule.runCurrent()
        assertFalse(vm.state.value.signingIn)
        assertEquals("Sign-in timed out. Check the connection and try again.", vm.state.value.error)
        assertEquals("Sign-in timed out. Check the connection and try again.", vm.state.value.authKeyError)
    }

    @Test
    fun clipboardMasterAndDeviceToggles() = runTest(mainRule.bodyDispatcher) {
        val fixture = Fixture()
        fixture.repository.statusHandler = { Result.success(status(state = "stopped", deviceId = null)) }
        fixture.repository.clipboardInfoHandler = {
            Result.success(
                ClipboardInfo(
                    status = ClipboardStatus(masterEnabled = false, tool = "wayland"),
                    devices = listOf(
                        ClipboardDevice(nodeId = "peer-1", name = "laptop", paired = true, enabled = false, grant = true),
                    ),
                ),
            )
        }
        val vm = createVm(fixture)
        mainRule.runCurrent()
        assertEquals("wayland", vm.state.value.clipboardStatus?.tool)
        assertFalse(vm.state.value.clipboardStatus?.masterEnabled ?: true)

        fixture.repository.setClipboardMasterHandler = { enabled ->
            Result.success(
                ClipboardInfo(
                    status = ClipboardStatus(masterEnabled = enabled, tool = "wayland"),
                    devices = listOf(
                        ClipboardDevice(nodeId = "peer-1", name = "laptop", paired = true, enabled = false, grant = true),
                    ),
                ),
            )
        }
        vm.setClipboardMaster(true)
        mainRule.runCurrent()
        assertEquals(listOf(true), fixture.repository.clipboardMasterCalls)
        assertTrue(vm.state.value.clipboardStatus?.masterEnabled ?: false)
        assertFalse(vm.state.value.clipboardBusy)
        assertFalse(vm.state.value.clipboardLoading)

        fixture.repository.setClipboardDeviceHandler = { _, enabled ->
            Result.success(
                ClipboardInfo(
                    status = ClipboardStatus(masterEnabled = true, tool = "wayland"),
                    devices = listOf(
                        ClipboardDevice(nodeId = "peer-1", name = "laptop", paired = true, enabled = enabled, grant = true),
                    ),
                ),
            )
        }
        vm.setClipboardDevice("peer-1", true)
        mainRule.runCurrent()
        assertEquals(listOf("peer-1" to true), fixture.repository.clipboardDeviceCalls)
        assertTrue(vm.state.value.clipboardDevices.single().enabled)

        fixture.repository.setClipboardMasterHandler = {
            Result.failure(CoreFailure(CoreErrorKind.Forbidden, "forbidden"))
        }
        vm.setClipboardMaster(false)
        mainRule.runCurrent()
        assertEquals("Clipboard grant is off or sync is disabled for this device.", vm.state.value.error)
        assertFalse(vm.state.value.clipboardBusy)
        assertNotNull(vm.state.value.clipboard)

        fixture.repository.setClipboardDeviceHandler = { _, _ ->
            Result.failure(CoreFailure(CoreErrorKind.Unauthorized, "unauthorized"))
        }
        vm.setClipboardDevice("peer-1", false)
        mainRule.runCurrent()
        assertEquals("Device is no longer paired.", vm.state.value.error)
        assertFalse(vm.state.value.clipboardBusy)
    }

    @Test
    fun clipboardPollFailureWhenUnavailableShowsError() = runTest(mainRule.bodyDispatcher) {
        val fixture = Fixture()
        fixture.repository.statusHandler = { Result.success(status(state = "stopped", deviceId = null)) }
        fixture.repository.clipboardInfoHandler = {
            Result.failure(CoreFailure(CoreErrorKind.Unknown, "clipboard unavailable"))
        }
        val vm = createVm(fixture)
        mainRule.runCurrent()
        assertFalse(vm.state.value.clipboardLoading)
        assertNull(vm.state.value.clipboard)
        assertEquals("clipboard unavailable", vm.state.value.error)
        vm.clearError()
        assertNull(vm.state.value.error)
    }

    @Test
    fun clipboardDefaultsFromHelper() = runTest(mainRule.bodyDispatcher) {
        val info = clipboardInfo(masterEnabled = false, tool = null, toolError = "missing tool")
        assertEquals("missing tool", info.status.toolError)
        val fixture = Fixture()
        fixture.repository.statusHandler = { Result.success(status(state = "needs_login", deviceId = null)) }
        fixture.repository.clipboardInfoHandler = { Result.success(info) }
        val vm = createVm(fixture)
        mainRule.runCurrent()
        assertEquals("missing tool", vm.state.value.clipboardStatus?.toolError)
    }

    @Test
    fun grantsModelDefaultsUsedBySettings() {
        val device = device(id = "peer-1", name = "laptop", paired = true, grants = Grants.DefaultForPeer)
        assertEquals(true, device.grants.send)
        assertEquals(false, device.grants.clipboard)
        assertEquals(false, device.grants.shell)
    }
}
