package app.taildots.presentation.onboarding

import app.taildots.core.ConnectionState
import app.taildots.core.CoreBridgeFactory
import app.taildots.core.CoreController
import app.taildots.core.CoreEnvironment
import app.taildots.core.CoreFailure
import app.taildots.core.CoreErrorKind
import app.taildots.core.CoreStatus
import app.taildots.data.repository.AppSettings
import app.taildots.testing.FakeBackgroundServiceController
import app.taildots.testing.FakeCoreBridgeFactory
import app.taildots.testing.FakeCoreFileSink
import app.taildots.testing.FakeSettingsRepository
import app.taildots.testing.FakeTailnetRepository
import app.taildots.testing.MainDispatcherRule
import app.taildots.testing.status
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ConnectionViewModelTest {

    @get:Rule
    val mainRule = MainDispatcherRule()

    private class Fixture(
        scheduler: kotlinx.coroutines.test.TestCoroutineScheduler,
        settings: AppSettings = AppSettings(),
    ) {
        val repository = FakeTailnetRepository()
        val settingsRepository = FakeSettingsRepository(settings)
        val serviceController = FakeBackgroundServiceController()
        val bridgeFactory = FakeCoreBridgeFactory()
        val coreController = CoreController(
            factory = bridgeFactory,
            sink = FakeCoreFileSink(),
            environment = CoreEnvironment(
                configDir = File(System.getProperty("java.io.tmpdir"), "taildots-conn-${System.nanoTime()}-config"),
                dataDir = File(System.getProperty("java.io.tmpdir"), "taildots-conn-${System.nanoTime()}-data"),
                version = "0.1.0",
                defaultHostname = "android",
            ),
            ioDispatcher = mainDispatcher(scheduler),
        )

        private fun mainDispatcher(scheduler: kotlinx.coroutines.test.TestCoroutineScheduler) =
            kotlinx.coroutines.test.StandardTestDispatcher(scheduler)
    }

    private fun <T> runOnMain(fixture: Fixture, block: suspend () -> T): T {
        var result: Result<T>? = null
        CoroutineScope(mainRule.dispatcher).launch {
            result = runCatching { block() }
        }
        mainRule.runCurrent()
        return result!!.getOrThrow()
    }

    private fun createViewModel(
        fixture: Fixture,
        pollIntervalMs: Long = 1_000_000L,
        loginTimeoutMs: Long = 120_000L,
    ) = ConnectionViewModel(
        repository = fixture.repository,
        settingsRepository = fixture.settingsRepository,
        serviceController = fixture.serviceController,
        coreController = fixture.coreController,
        pollIntervalMs = pollIntervalMs,
        loginTimeoutMs = loginTimeoutMs,
    )

    @Test
    fun startsOnOnboardingAndPopulatesRunningStatus() = runTest(mainRule.bodyDispatcher) {
        val fixture = Fixture(mainRule.scheduler)
        fixture.repository.statusHandler = {
            Result.success(status(state = "running", deviceId = "self-1", deviceName = "phone", pairedCount = 2, onlineCount = 1))
        }
        val vm = createViewModel(fixture)
        assertTrue(vm.state.value.loading)
        assertTrue(vm.state.value.showOnboarding)

        mainRule.runCurrent()
        val state = vm.state.value
        assertFalse(state.loading)
        assertFalse(state.showOnboarding)
        assertEquals(ConnectionState.Running, state.status?.connectionState)
        assertEquals("phone", state.status?.deviceName)
        assertEquals(2, state.status?.pairedCount)
        assertTrue(state.loggedIn)
        assertTrue(state.serviceEnabled)
        assertEquals(1, fixture.serviceController.starts)
        assertTrue(fixture.settingsRepository.calls.contains("setLoggedIn:true"))
        assertEquals("phone", state.deviceName)
    }

    @Test
    fun unavailableWhileCoreStartingKeepsLoadingUntilStatusArrives() = runTest(mainRule.bodyDispatcher) {
        val fixture = Fixture(mainRule.scheduler)
        var running = false
        fixture.repository.statusHandler = {
            if (running) {
                Result.success(status(state = "running", deviceId = "self-1", deviceName = "phone"))
            } else {
                Result.failure(CoreFailure(CoreErrorKind.Unavailable, "tailnet core is not running"))
            }
        }
        val vm = createViewModel(fixture)
        mainRule.runCurrent()
        assertTrue(vm.state.value.loading)
        assertNull(vm.state.value.coreError)
        assertNull(vm.state.value.status)

        running = true
        vm.refresh()
        mainRule.runCurrent()
        assertFalse(vm.state.value.loading)
        assertNull(vm.state.value.coreError)
        assertEquals(ConnectionState.Running, vm.state.value.status?.connectionState)
    }

    @Test
    fun startErrorIsShownAndRetryStartsBridge() = runTest(mainRule.bodyDispatcher) {
        val fixture = Fixture(mainRule.scheduler)
        fixture.repository.statusHandler = {
            Result.failure(CoreFailure(CoreErrorKind.Unavailable, "tailnet core is not running"))
        }
        fixture.bridgeFactory.bridge.startError = IllegalStateException("socket denied")
        val vm = createViewModel(fixture)
        mainRule.runCurrent()
        assertTrue(vm.state.value.loading)
        assertNull(vm.state.value.coreError)

        vm.retryCore()
        mainRule.runCurrent()
        assertEquals("socket denied", vm.state.value.coreError)
        assertFalse(vm.state.value.loading)
        assertNull(fixture.coreController.current())

        fixture.bridgeFactory.bridge.startError = null
        vm.retryCore()
        mainRule.runCurrent()
        assertEquals(1, fixture.bridgeFactory.bridge.started)
        assertNotNull(fixture.coreController.current())
        assertEquals("Tailnet core is not running.", vm.state.value.coreError)
    }

    @Test
    fun statusFailureWithExistingStatusKeepsCurrentStatus() = runTest(mainRule.bodyDispatcher) {
        val fixture = Fixture(mainRule.scheduler)
        fixture.repository.statusHandler = {
            Result.success(status(state = "running", deviceId = "self-1", deviceName = "phone"))
        }
        val vm = createViewModel(fixture)
        mainRule.runCurrent()
        val previous = vm.state.value.status

        fixture.repository.statusHandler = {
            Result.failure(CoreFailure(CoreErrorKind.Timeout, "timed out"))
        }
        vm.refresh()
        mainRule.runCurrent()
        assertEquals(previous, vm.state.value.status)
        assertNull(vm.state.value.coreError)
    }

    @Test
    fun validationBlocksLogin() = runTest(mainRule.bodyDispatcher) {
        val fixture = Fixture(mainRule.scheduler)
        fixture.repository.statusHandler = {
            Result.success(status(state = "needs_login", deviceId = null))
        }
        val vm = createViewModel(fixture)
        mainRule.runCurrent()

        vm.onDeviceNameChange("bad name")
        vm.loginWithAuthKey()
        mainRule.runCurrent()
        assertEquals("Use letters, digits and hyphens only.", vm.state.value.deviceNameError)
        assertTrue(fixture.repository.calls.none { it.startsWith("login") })

        vm.onDeviceNameChange("phone")
        vm.onAuthKeyChange("   ")
        vm.loginWithAuthKey()
        mainRule.runCurrent()
        assertEquals("Enter an auth key.", vm.state.value.authKeyError)
        assertTrue(fixture.repository.calls.none { it.startsWith("login") })

        vm.onAuthKeyChange("tskey-auth-1")
        assertNull(vm.state.value.authKeyError)
    }

    @Test
    fun authKeyLoginRenamesDeviceAndStartsService() = runTest(mainRule.bodyDispatcher) {
        val fixture = Fixture(mainRule.scheduler, AppSettings(serviceEnabled = true))
        fixture.repository.statusHandler = {
            Result.success(status(state = "needs_login", deviceId = null))
        }
        fixture.repository.loginHandler = {
            Result.success(status(state = "running", deviceId = "self-1", deviceName = "old-phone"))
        }
        fixture.repository.renameHandler = { name ->
            Result.success(status(state = "running", deviceId = "self-1", deviceName = name))
        }
        val vm = createViewModel(fixture)
        mainRule.runCurrent()

        vm.onDeviceNameChange("new-phone")
        vm.onAuthKeyChange("tskey-auth-ok")
        vm.loginWithAuthKey()
        mainRule.runCurrent()

        val state = vm.state.value
        assertEquals("tskey-auth-ok", fixture.repository.calls.last { it.startsWith("login:") }.substringAfter("login:"))
        assertEquals(listOf("new-phone"), fixture.repository.renamed)
        assertEquals("new-phone", state.status?.deviceName)
        assertEquals("", state.authKey)
        assertEquals("Signed in.", state.message)
        assertNull(state.error)
        assertNull(state.authKeyError)
        assertFalse(state.keyBusy)
        assertFalse(state.showOnboarding)
        assertTrue(state.loggedIn)
        assertTrue(fixture.settingsRepository.calls.contains("setLoggedIn:true"))
        assertTrue(fixture.settingsRepository.calls.contains("setDeviceName:new-phone"))
        assertEquals(1, fixture.serviceController.starts)
    }

    @Test
    fun rejectedAuthKeyKeepsErrorAndAllowsRetry() = runTest(mainRule.bodyDispatcher) {
        val fixture = Fixture(mainRule.scheduler)
        fixture.repository.statusHandler = {
            Result.success(status(state = "needs_login", deviceId = null))
        }
        fixture.repository.loginHandler = {
            Result.success(status(state = "needs_login", authUrl = "https://login.example/retry"))
        }
        val vm = createViewModel(fixture)
        mainRule.runCurrent()

        vm.onDeviceNameChange("phone")
        vm.onAuthKeyChange("tskey-auth-bad")
        vm.loginWithAuthKey()
        mainRule.runCurrent()

        val state = vm.state.value
        assertEquals("Auth key was rejected. Check the key and try again.", state.authKeyError)
        assertEquals("Auth key was rejected. Check the key and try again.", state.error)
        assertNull(state.authUrl)
        assertFalse(state.keyBusy)
        assertTrue(state.showOnboarding)

        fixture.repository.loginHandler = {
            Result.success(status(state = "running", deviceId = "self-1", deviceName = "phone"))
        }
        vm.retryKeyLogin()
        mainRule.runCurrent()
        assertFalse(vm.state.value.showOnboarding)
        assertEquals("Signed in.", vm.state.value.message)
    }

    @Test
    fun loginFailureMapsMessage() = runTest(mainRule.bodyDispatcher) {
        val fixture = Fixture(mainRule.scheduler)
        fixture.repository.statusHandler = {
            Result.success(status(state = "needs_login", deviceId = null))
        }
        fixture.repository.loginHandler = {
            Result.failure(IllegalStateException("timed out contacting control server"))
        }
        val vm = createViewModel(fixture)
        mainRule.runCurrent()
        vm.onDeviceNameChange("phone")
        vm.onAuthKeyChange("tskey-auth-1")
        vm.loginWithAuthKey()
        mainRule.runCurrent()

        assertEquals("Sign-in timed out. Check the connection and try again.", vm.state.value.error)
        assertEquals("Sign-in timed out. Check the connection and try again.", vm.state.value.authKeyError)
        assertFalse(vm.state.value.keyBusy)
    }

    @Test
    fun authKeyLoginTimesOutWhileWaiting() = runTest(mainRule.bodyDispatcher) {
        val fixture = Fixture(mainRule.scheduler)
        fixture.repository.statusHandler = {
            Result.success(status(state = "needs_login", deviceId = null))
        }
        val never = CompletableDeferred<Result<CoreStatus>>()
        fixture.repository.loginHandler = { never.await() }
        val vm = createViewModel(fixture, loginTimeoutMs = 50L)
        mainRule.runCurrent()

        vm.onDeviceNameChange("phone")
        vm.onAuthKeyChange("tskey-auth-wait")
        vm.loginWithAuthKey()
        mainRule.runCurrent()
        assertTrue(vm.state.value.keyBusy)

        mainRule.advanceTimeBy(51L)
        mainRule.runCurrent()
        assertFalse(vm.state.value.keyBusy)
        assertEquals("Sign-in timed out. Check the connection and try again.", vm.state.value.error)
        assertEquals("Sign-in timed out. Check the connection and try again.", vm.state.value.authKeyError)
    }

    @Test
    fun browserLoginPublishesUrlAndTimesOut() = runTest(mainRule.bodyDispatcher) {
        val fixture = Fixture(mainRule.scheduler)
        fixture.repository.statusHandler = {
            Result.success(status(state = "needs_login", deviceId = null))
        }
        fixture.repository.loginHandler = {
            Result.success(status(state = "needs_login", authUrl = "https://login.example/a"))
        }
        val vm = createViewModel(fixture, loginTimeoutMs = 100L)
        mainRule.runCurrent()

        vm.onDeviceNameChange("phone")
        vm.startBrowserLogin()
        mainRule.runCurrent()
        assertEquals("https://login.example/a", vm.state.value.authUrl)
        assertTrue(vm.state.value.browserBusy)
        assertTrue(vm.state.value.anyLoginBusy)

        vm.authUrlOpened()
        assertNull(vm.state.value.authUrl)
        assertTrue(vm.state.value.browserBusy)

        mainRule.advanceTimeBy(101L)
        mainRule.runCurrent()
        assertFalse(vm.state.value.browserBusy)
        assertEquals("Sign-in timed out. Check the connection and try again.", vm.state.value.error)
        assertNull(vm.state.value.authUrl)
    }

    @Test
    fun browserLoginOpensNewAuthUrlOnlyOnce() = runTest(mainRule.bodyDispatcher) {
        val fixture = Fixture(mainRule.scheduler)
        fixture.repository.statusHandler = {
            Result.success(status(state = "needs_login", deviceId = null))
        }
        fixture.repository.loginHandler = {
            Result.success(status(state = "needs_login", authUrl = "https://login.example/a"))
        }
        val vm = createViewModel(fixture)
        mainRule.runCurrent()

        vm.onDeviceNameChange("phone")
        vm.startBrowserLogin()
        mainRule.runCurrent()
        assertEquals("https://login.example/a", vm.state.value.authUrl)
        vm.authUrlOpened()
        assertNull(vm.state.value.authUrl)

        fixture.repository.statusHandler = {
            Result.success(status(state = "needs_login", authUrl = "https://login.example/a"))
        }
        vm.refresh()
        mainRule.runCurrent()
        assertNull(vm.state.value.authUrl)
        assertTrue(vm.state.value.browserBusy)

        fixture.repository.statusHandler = {
            Result.success(status(state = "needs_login", authUrl = "https://login.example/b"))
        }
        vm.refresh()
        mainRule.runCurrent()
        assertEquals("https://login.example/b", vm.state.value.authUrl)

        fixture.repository.statusHandler = {
            Result.success(status(state = "running", deviceId = "self-1", deviceName = "phone"))
        }
        vm.refresh()
        mainRule.runCurrent()
        assertFalse(vm.state.value.browserBusy)
        assertNull(vm.state.value.authUrl)
        assertEquals("Signed in.", vm.state.value.message)
        assertFalse(vm.state.value.showOnboarding)
    }

    @Test
    fun browserOpenFailureClearsBusyState() = runTest(mainRule.bodyDispatcher) {
        val fixture = Fixture(mainRule.scheduler)
        fixture.repository.statusHandler = {
            Result.success(status(state = "needs_login", deviceId = null))
        }
        fixture.repository.loginHandler = {
            Result.success(status(state = "needs_login", authUrl = "https://login.example/a"))
        }
        val vm = createViewModel(fixture)
        mainRule.runCurrent()
        vm.onDeviceNameChange("phone")
        vm.startBrowserLogin()
        mainRule.runCurrent()
        vm.onBrowserOpenFailed("Could not open the browser. Try again.")
        assertEquals("Could not open the browser. Try again.", vm.state.value.error)
        assertFalse(vm.state.value.browserBusy)
        assertNull(vm.state.value.authUrl)
    }

    @Test
    fun browserLoginKeepsCoreAliveWhileBrowserIsOpen() = runTest(mainRule.bodyDispatcher) {
        val fixture = Fixture(mainRule.scheduler)
        fixture.repository.statusHandler = {
            Result.success(status(state = "needs_login", deviceId = null))
        }
        fixture.repository.loginHandler = {
            Result.success(status(state = "needs_login", authUrl = "https://login.example/a"))
        }
        val acquired = runOnMain(fixture) { fixture.coreController.acquire(CoreController.Owner.App) }
        assertTrue(acquired.isSuccess)
        val vm = createViewModel(fixture)
        mainRule.runCurrent()

        vm.onDeviceNameChange("phone")
        vm.startBrowserLogin()
        mainRule.runCurrent()
        assertEquals("https://login.example/a", vm.state.value.authUrl)
        assertEquals(1, fixture.bridgeFactory.bridge.started)

        val released = runOnMain(fixture) { fixture.coreController.release(CoreController.Owner.App) }
        assertTrue(released.isSuccess)
        assertEquals(0, fixture.bridgeFactory.bridge.stopped)
        assertNotNull(fixture.coreController.current())

        fixture.repository.statusHandler = {
            Result.success(status(state = "running", deviceId = "self-1", deviceName = "phone"))
        }
        vm.refresh()
        mainRule.runCurrent()
        assertFalse(vm.state.value.browserBusy)
        assertFalse(vm.state.value.showOnboarding)
        assertEquals(1, fixture.serviceController.starts)
        assertEquals(0, fixture.bridgeFactory.bridge.stopped)
        assertNotNull(fixture.coreController.current())

        fixture.settingsRepository.mutable.value = AppSettings(serviceEnabled = false)
        mainRule.runCurrent()
        assertEquals(1, fixture.bridgeFactory.bridge.stopped)
        assertNull(fixture.coreController.current())
    }

    @Test
    fun serviceStartFailureReleasesOwnerAndRetriesOnRefresh() = runTest(mainRule.bodyDispatcher) {
        val fixture = Fixture(mainRule.scheduler)
        fixture.serviceController.startResult = false
        fixture.repository.statusHandler = {
            Result.success(status(state = "running", deviceId = "self-1", deviceName = "phone"))
        }
        val vm = createViewModel(fixture)
        mainRule.runCurrent()

        assertEquals(1, fixture.serviceController.starts)
        assertNull(fixture.coreController.current())
        assertEquals(1, fixture.bridgeFactory.bridge.started)
        assertEquals(1, fixture.bridgeFactory.bridge.stopped)

        fixture.serviceController.startResult = true
        vm.refresh()
        mainRule.runCurrent()

        assertEquals(2, fixture.serviceController.starts)
        assertEquals(2, fixture.bridgeFactory.bridge.started)
        assertNotNull(fixture.coreController.current())
    }

    @Test
    fun showOnboardingHidesWhenDeviceExistsAndConnected() = runTest(mainRule.bodyDispatcher) {
        val fixture = Fixture(mainRule.scheduler)
        fixture.repository.statusHandler = {
            Result.success(status(state = "running", deviceId = "self-1"))
        }
        val vm = createViewModel(fixture)
        mainRule.runCurrent()
        assertFalse(vm.state.value.showOnboarding)

        vm.onDeviceNameChange("phone")
        vm.clearError()
        assertNull(vm.state.value.error)
        assertNull(vm.state.value.deviceNameError)
        assertEquals("phone", vm.state.value.deviceName)
    }
}
