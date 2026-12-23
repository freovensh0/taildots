package app.taildots.presentation.onboarding

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.taildots.core.ConnectionState
import app.taildots.core.CoreController
import app.taildots.core.CoreErrorKind
import app.taildots.core.CoreErrors
import app.taildots.core.CoreStatus
import app.taildots.core.Validators
import app.taildots.data.repository.SettingsRepository
import app.taildots.data.repository.TailnetRepository
import app.taildots.platform.BackgroundServiceController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class ConnectionUiState(
    val status: CoreStatus? = null,
    val loading: Boolean = true,
    val coreError: String? = null,
    val deviceName: String = "",
    val deviceNameError: String? = null,
    val authKey: String = "",
    val authKeyError: String? = null,
    val browserBusy: Boolean = false,
    val keyBusy: Boolean = false,
    val authUrl: String? = null,
    val error: String? = null,
    val message: String? = null,
    val serviceEnabled: Boolean = true,
    val loggedIn: Boolean = false,
) {
    val showOnboarding: Boolean
        get() {
            val current = status ?: return true
            if (!current.hasDevice) return true
            return current.connectionState == ConnectionState.NeedsLogin
        }

    val anyLoginBusy: Boolean get() = browserBusy || keyBusy
}

class ConnectionViewModel(
    private val repository: TailnetRepository,
    private val settingsRepository: SettingsRepository,
    private val serviceController: BackgroundServiceController,
    private val coreController: CoreController,
    private val pollIntervalMs: Long = 1000L,
    private val loginTimeoutMs: Long = 120_000L,
) : ViewModel() {

    private val _state = MutableStateFlow(ConnectionUiState())
    val state: StateFlow<ConnectionUiState> = _state.asStateFlow()

    private var deviceNameEdited = false
    private var openedAuthUrl: String? = null
    private var serviceStartRequested = false
    private var serviceKeepAlive = false
    private var loginTimeoutJob: Job? = null
    private var loginKeepAlive = false

    init {
        viewModelScope.launch {
            settingsRepository.settings.collect { settings ->
                if (!settings.serviceEnabled) {
                    serviceStartRequested = false
                    releaseServiceKeepAlive()
                }
                _state.update { current ->
                    current.copy(
                        serviceEnabled = settings.serviceEnabled,
                        loggedIn = current.loggedIn || settings.loggedIn,
                    )
                }
            }
        }
        viewModelScope.launch {
            val settings = settingsRepository.current()
            if (settings.deviceName.isNotBlank() && !deviceNameEdited) {
                _state.update { it.copy(deviceName = settings.deviceName) }
            }
        }
        viewModelScope.launch {
            while (isActive) {
                refreshStatus()
                delay(pollIntervalMs)
            }
        }
    }

    fun onDeviceNameChange(value: String) {
        deviceNameEdited = true
        _state.update { it.copy(deviceName = value, deviceNameError = null) }
    }

    fun onAuthKeyChange(value: String) {
        _state.update { current ->
            current.copy(
                authKey = value,
                authKeyError = null,
                error = if (current.error == current.authKeyError) null else current.error,
            )
        }
    }

    fun startBrowserLogin() {
        val current = _state.value
        if (current.anyLoginBusy) return
        val nameError = Validators.validateDeviceName(current.deviceName)
        if (nameError != null) {
            _state.update { it.copy(deviceNameError = nameError) }
            return
        }
        openedAuthUrl = null
        _state.update {
            it.copy(
                browserBusy = true,
                keyBusy = false,
                error = null,
                authKeyError = null,
                authUrl = null,
            )
        }
        startLoginTimeout(browser = true)
        viewModelScope.launch {
            acquireLoginKeepAlive()
            repository.login("")
                .onSuccess { status -> handleLoginStatus(status, renameTo = current.deviceName, browser = true) }
                .onFailure { error ->
                    clearLoginTimeout()
                    releaseLoginKeepAlive()
                    _state.update {
                        it.copy(
                            browserBusy = false,
                            error = CoreErrors.loginMessage(error),
                            authUrl = null,
                        )
                    }
                }
        }
    }

    fun loginWithAuthKey() {
        val current = _state.value
        if (current.anyLoginBusy) return
        val nameError = Validators.validateDeviceName(current.deviceName)
        if (nameError != null) {
            _state.update { it.copy(deviceNameError = nameError) }
            return
        }
        val keyError = Validators.validateAuthKey(current.authKey)
        if (keyError != null) {
            _state.update { it.copy(authKeyError = keyError) }
            return
        }
        val key = current.authKey.trim()
        _state.update {
            it.copy(
                keyBusy = true,
                browserBusy = false,
                error = null,
                authKeyError = null,
                authUrl = null,
            )
        }
        startLoginTimeout(browser = false)
        viewModelScope.launch {
            acquireLoginKeepAlive()
            repository.login(key)
                .onSuccess { status -> handleLoginStatus(status, renameTo = current.deviceName, browser = false) }
                .onFailure { error ->
                    clearLoginTimeout()
                    releaseLoginKeepAlive()
                    val message = CoreErrors.loginMessage(error)
                    _state.update {
                        it.copy(
                            keyBusy = false,
                            error = message,
                            authKeyError = message,
                        )
                    }
                }
        }
    }

    fun retryBrowserLogin() {
        _state.update { it.copy(error = null, authKeyError = null, authUrl = null) }
        startBrowserLogin()
    }

    fun retryKeyLogin() {
        _state.update { it.copy(error = null, authKeyError = null) }
        loginWithAuthKey()
    }

    fun authUrlOpened() {
        _state.update { it.copy(authUrl = null) }
    }

    fun onBrowserOpenFailed(message: String) {
        clearLoginTimeout()
        _state.update { it.copy(browserBusy = false, error = message, authUrl = null) }
        viewModelScope.launch { releaseLoginKeepAlive() }
    }

    fun refresh() {
        viewModelScope.launch { refreshStatus() }
    }

    fun retryCore() {
        viewModelScope.launch {
            coreController.acquire(CoreController.Owner.App)
            refreshStatus()
        }
    }

    fun clearError() {
        _state.update { it.copy(error = null, authKeyError = null, deviceNameError = null) }
    }

    private fun startLoginTimeout(browser: Boolean) {
        loginTimeoutJob?.cancel()
        loginTimeoutJob = viewModelScope.launch {
            delay(loginTimeoutMs)
            val current = _state.value
            if (browser && current.browserBusy) {
                releaseLoginKeepAlive()
                _state.update {
                    it.copy(
                        browserBusy = false,
                        authUrl = null,
                        error = "Sign-in timed out. Check the connection and try again.",
                    )
                }
            } else if (!browser && current.keyBusy) {
                releaseLoginKeepAlive()
                val message = "Sign-in timed out. Check the connection and try again."
                _state.update {
                    it.copy(
                        keyBusy = false,
                        authKeyError = message,
                        error = message,
                    )
                }
            }
        }
    }

    private fun clearLoginTimeout() {
        loginTimeoutJob?.cancel()
        loginTimeoutJob = null
    }

    private suspend fun handleLoginStatus(status: CoreStatus, renameTo: String, browser: Boolean) {
        val completed = status.connectionState == ConnectionState.Running ||
            (status.hasDevice && status.connectionState != ConnectionState.NeedsLogin)
        if (completed) {
            finalizeLogin(status, renameTo)
            return
        }
        if (status.connectionState == ConnectionState.NeedsLogin || status.authUrl != null) {
            if (browser) {
                val url = status.authUrl
                _state.update { current ->
                    val nextUrl = when {
                        url == null -> {
                            openedAuthUrl = null
                            null
                        }
                        url != openedAuthUrl -> {
                            openedAuthUrl = url
                            url
                        }
                        else -> current.authUrl
                    }
                    current.copy(
                        status = status,
                        loading = false,
                        coreError = null,
                        browserBusy = true,
                        keyBusy = false,
                        authUrl = nextUrl,
                        error = null,
                        deviceNameError = null,
                    )
                }
            } else {
                clearLoginTimeout()
                val message = "Auth key was rejected. Check the key and try again."
                _state.update { current ->
                    current.copy(
                        status = status,
                        loading = false,
                        coreError = null,
                        keyBusy = false,
                        authKeyError = message,
                        error = message,
                        authUrl = null,
                    )
                }
            }
            return
        }
        _state.update { current ->
            current.copy(
                status = status,
                loading = false,
                coreError = null,
                authUrl = if (browser) current.authUrl else null,
            )
        }
    }

    private suspend fun finalizeLogin(status: CoreStatus, renameTo: String) {
        clearLoginTimeout()
        var finalStatus = status
        var renameError: String? = null
        if (status.hasDevice && !status.deviceName.isNullOrBlank() && status.deviceName != renameTo) {
            repository.rename(renameTo).onSuccess { renamed ->
                finalStatus = renamed
            }.onFailure { error ->
                renameError = CoreErrors.renameMessage(error)
            }
        }
        openedAuthUrl = null
        _state.update { current ->
            current.copy(
                status = finalStatus,
                loading = false,
                coreError = null,
                browserBusy = false,
                keyBusy = false,
                authKey = "",
                authKeyError = null,
                authUrl = null,
                error = renameError,
                deviceNameError = null,
                message = if (finalStatus.hasDevice && renameError == null) "Signed in." else null,
            )
        }
        if (finalStatus.hasDevice) {
            settingsRepository.setLoggedIn(true)
            if (renameError == null) {
                settingsRepository.setDeviceName(renameTo)
            }
            maybeStartService()
        }
        releaseLoginKeepAlive()
    }

    private suspend fun maybeStartService() {
        val settings = settingsRepository.current()
        val current = _state.value
        if (settings.serviceEnabled && current.status?.hasDevice == true) {
            if (!serviceKeepAlive) {
                serviceKeepAlive = coreController.acquire(CoreController.Owner.ServiceKeepAlive).isSuccess
            }
            if (!serviceStartRequested) {
                serviceStartRequested = true
                if (!serviceKeepAlive || !serviceController.start()) {
                    serviceStartRequested = false
                    releaseServiceKeepAlive()
                }
            }
        } else if (!settings.serviceEnabled) {
            serviceStartRequested = false
            releaseServiceKeepAlive()
        }
    }

    private suspend fun releaseServiceKeepAlive() {
        if (!serviceKeepAlive) return
        serviceKeepAlive = false
        runCatching { coreController.release(CoreController.Owner.ServiceKeepAlive) }
    }

    private suspend fun acquireLoginKeepAlive() {
        if (loginKeepAlive) return
        val result = coreController.acquire(CoreController.Owner.Login)
        if (result.isSuccess) {
            loginKeepAlive = true
        } else {
            runCatching { coreController.release(CoreController.Owner.Login) }
        }
    }

    private suspend fun releaseLoginKeepAlive() {
        if (!loginKeepAlive) return
        loginKeepAlive = false
        runCatching { coreController.release(CoreController.Owner.Login) }
    }

    override fun onCleared() {
        val releaseLogin = loginKeepAlive
        val releaseService = serviceKeepAlive
        loginKeepAlive = false
        serviceKeepAlive = false
        if (releaseLogin || releaseService) {
            CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                if (releaseLogin) runCatching { coreController.release(CoreController.Owner.Login) }
                if (releaseService) runCatching { coreController.release(CoreController.Owner.ServiceKeepAlive) }
            }
        }
        super.onCleared()
    }

    private suspend fun refreshStatus() {
        repository.status().onSuccess { status ->
            val current = _state.value
            if (current.anyLoginBusy) {
                handleLoginStatus(status, renameTo = current.deviceName, browser = current.browserBusy)
                return@onSuccess
            }
            var next = current
            val wasLoggedIn = next.loggedIn
            next = next.copy(
                status = status,
                loading = false,
                coreError = null,
            )
            if (!deviceNameEdited && !status.deviceName.isNullOrBlank() && (next.deviceName.isBlank() || !wasLoggedIn)) {
                next = next.copy(deviceName = status.deviceName)
            }
            if (status.connectionState == ConnectionState.Running) {
                next = next.copy(
                    browserBusy = false,
                    keyBusy = false,
                    error = if (next.authKeyError == null) null else next.error,
                    authUrl = null,
                )
            }
            val url = status.authUrl
            if (url == null) {
                openedAuthUrl = null
                if (next.authUrl != null) next = next.copy(authUrl = null)
            }
            _state.value = next
            if (status.hasDevice) {
                if (!wasLoggedIn) {
                    settingsRepository.setLoggedIn(true)
                }
                maybeStartService()
            }
        }.onFailure { error ->
            val startError = coreController.startError.value
            _state.update { current ->
                when {
                    current.status != null -> current
                    startError != null -> current.copy(loading = false, coreError = startError)
                    coreController.current() == null &&
                        CoreErrors.classify(error) == CoreErrorKind.Unavailable ->
                        current.copy(loading = true, coreError = null)
                    else -> current.copy(
                        loading = false,
                        coreError = CoreErrors.userMessage(error, "Tailnet core is not running."),
                    )
                }
            }
        }
    }
}
