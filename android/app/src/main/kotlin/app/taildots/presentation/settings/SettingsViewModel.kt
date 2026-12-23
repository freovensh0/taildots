package app.taildots.presentation.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.taildots.core.ClipboardInfo
import app.taildots.core.CoreErrors
import app.taildots.core.CoreStatus
import app.taildots.core.Device
import app.taildots.core.Validators
import app.taildots.data.repository.SettingsRepository
import app.taildots.data.repository.TailnetRepository
import app.taildots.platform.AppInfoProvider
import app.taildots.platform.BackgroundServiceController
import app.taildots.platform.NotificationPermissionChecker
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class SettingsUiState(
    val serviceEnabled: Boolean = true,
    val notificationsEnabled: Boolean = true,
    val notificationsPermitted: Boolean = true,
    val deviceName: String = "",
    val deviceNameInput: String = "",
    val deviceNameError: String? = null,
    val renaming: Boolean = false,
    val loggedIn: Boolean = false,
    val status: CoreStatus? = null,
    val authKey: String = "",
    val authKeyError: String? = null,
    val signingIn: Boolean = false,
    val clipboard: ClipboardInfo? = null,
    val clipboardLoading: Boolean = true,
    val clipboardBusy: Boolean = false,
    val devices: List<Device> = emptyList(),
    val error: String? = null,
    val message: String? = null,
    val appVersion: String = "",
) {
    val pairedDevices: List<Device>
        get() = devices.filter { it.paired && !it.self }

    val clipboardDevices get() = clipboard?.devices.orEmpty()
    val clipboardStatus get() = clipboard?.status
}

class SettingsViewModel(
    private val repository: TailnetRepository,
    private val settingsRepository: SettingsRepository,
    private val serviceController: BackgroundServiceController,
    private val permissionChecker: NotificationPermissionChecker,
    private val appInfo: AppInfoProvider,
    private val pollIntervalMs: Long = 2500L,
    private val loginTimeoutMs: Long = 120_000L,
) : ViewModel() {

    private val _state = MutableStateFlow(SettingsUiState())
    val state: StateFlow<SettingsUiState> = _state.asStateFlow()

    private var deviceNameEdited = false
    private var loginTimeoutJob: Job? = null

    init {
        viewModelScope.launch {
            settingsRepository.settings.collect { settings ->
                _state.update { current ->
                    val hasSavedName = settings.deviceName.isNotBlank()
                    current.copy(
                        serviceEnabled = settings.serviceEnabled,
                        notificationsEnabled = settings.notificationsEnabled,
                        loggedIn = settings.loggedIn,
                        deviceName = if (!deviceNameEdited && hasSavedName) settings.deviceName else current.deviceName,
                        deviceNameInput = if (!deviceNameEdited && hasSavedName) {
                            settings.deviceName
                        } else {
                            current.deviceNameInput
                        },
                    )
                }
            }
        }
        viewModelScope.launch {
            repository.devices.collect { devices ->
                _state.update { current ->
                    current.copy(
                        devices = devices,
                        deviceName = current.deviceName.ifBlank {
                            devices.firstOrNull { it.self }?.name.orEmpty()
                        },
                    )
                }
            }
        }
        _state.update {
            it.copy(
                notificationsPermitted = permissionChecker.isGranted(),
                appVersion = appInfo.versionName,
            )
        }
        viewModelScope.launch {
            pollOnce()
            while (isActive) {
                delay(pollIntervalMs)
                pollOnce()
            }
        }
    }

    fun refreshPermission() {
        _state.update { it.copy(notificationsPermitted = permissionChecker.isGranted()) }
    }

    fun openNotificationSettings() {
        permissionChecker.openSystemSettings()
    }

    fun setServiceEnabled(enabled: Boolean) {
        if (enabled == _state.value.serviceEnabled) return
        _state.update { it.copy(serviceEnabled = enabled, error = null, message = null) }
        viewModelScope.launch {
            settingsRepository.setServiceEnabled(enabled)
            if (enabled) {
                val canRun = _state.value.loggedIn || _state.value.status?.hasDevice == true
                if (canRun) {
                    serviceController.start()
                    _state.update { it.copy(message = "Background connection enabled.") }
                } else {
                    _state.update { it.copy(message = "Background connection will start after sign-in.") }
                }
            } else {
                serviceController.stop()
                _state.update { it.copy(message = "Background connection disabled.") }
            }
        }
    }

    fun setNotificationsEnabled(enabled: Boolean) {
        if (enabled == _state.value.notificationsEnabled) return
        _state.update { it.copy(notificationsEnabled = enabled, error = null) }
        viewModelScope.launch {
            settingsRepository.setNotificationsEnabled(enabled)
            _state.update { it.copy(message = if (enabled) "Notifications enabled." else "Notifications disabled.") }
        }
    }

    fun onDeviceNameInputChange(value: String) {
        deviceNameEdited = true
        _state.update { it.copy(deviceNameInput = value, deviceNameError = null) }
    }

    fun renameDevice() {
        val current = _state.value
        if (current.renaming) return
        val name = current.deviceNameInput.trim()
        val validation = Validators.validateDeviceName(name)
        if (validation != null) {
            _state.update { it.copy(deviceNameError = validation) }
            return
        }
        _state.update { it.copy(renaming = true, deviceNameError = null, error = null, message = null) }
        viewModelScope.launch {
            repository.rename(name).onSuccess { status ->
                settingsRepository.setDeviceName(name)
                deviceNameEdited = false
                _state.update {
                    it.copy(
                        renaming = false,
                        status = status,
                        deviceName = name,
                        deviceNameInput = name,
                        message = "Device renamed to $name.",
                    )
                }
            }.onFailure { error ->
                _state.update {
                    it.copy(
                        renaming = false,
                        deviceNameError = CoreErrors.renameMessage(error),
                    )
                }
            }
        }
    }

    fun onAuthKeyChange(value: String) {
        _state.update { it.copy(authKey = value, authKeyError = null, error = null) }
    }

    fun signInWithAuthKey() {
        val current = _state.value
        if (current.signingIn) return
        val validation = Validators.validateAuthKey(current.authKey)
        if (validation != null) {
            _state.update { it.copy(authKeyError = validation) }
            return
        }
        val key = current.authKey.trim()
        _state.update { it.copy(signingIn = true, authKeyError = null, error = null, message = null) }
        loginTimeoutJob?.cancel()
        loginTimeoutJob = viewModelScope.launch {
            delay(loginTimeoutMs)
            if (_state.value.signingIn) {
                val message = "Sign-in timed out. Check the connection and try again."
                _state.update {
                    it.copy(signingIn = false, authKeyError = message, error = message)
                }
            }
        }
        viewModelScope.launch {
            repository.login(key).onSuccess { status ->
                applyLoginStatus(status)
            }.onFailure { error ->
                loginTimeoutJob?.cancel()
                val message = CoreErrors.loginMessage(error)
                _state.update {
                    it.copy(
                        signingIn = false,
                        authKeyError = message,
                        error = message,
                    )
                }
            }
        }
    }

    private suspend fun applyLoginStatus(status: CoreStatus) {
        if (status.connectionState == app.taildots.core.ConnectionState.NeedsLogin || status.authUrl != null) {
            loginTimeoutJob?.cancel()
            val message = "Auth key was rejected. Check the key and try again."
            _state.update {
                it.copy(
                    signingIn = false,
                    status = status,
                    authKeyError = message,
                    error = message,
                    message = null,
                )
            }
            return
        }
        val signedIn = status.connectionState == app.taildots.core.ConnectionState.Running || status.hasDevice
        if (!signedIn) {
            _state.update { it.copy(status = status, signingIn = true) }
            return
        }
        loginTimeoutJob?.cancel()
        val wasSigningIn = _state.value.signingIn
        _state.update {
            it.copy(
                signingIn = false,
                status = status,
                loggedIn = true,
                authKey = "",
                authKeyError = null,
                error = if (wasSigningIn) null else it.error,
                message = if (wasSigningIn) "Signed in." else it.message,
            )
        }
        if (wasSigningIn) {
            settingsRepository.setLoggedIn(true)
            if (_state.value.serviceEnabled) {
                serviceController.start()
            }
        }
    }

    fun setClipboardMaster(enabled: Boolean) {
        if (_state.value.clipboardBusy) return
        _state.update { it.copy(clipboardBusy = true, error = null) }
        viewModelScope.launch {
            repository.setClipboardMaster(enabled).onSuccess { info ->
                _state.update { it.copy(clipboardBusy = false, clipboard = info, clipboardLoading = false) }
            }.onFailure { error ->
                _state.update {
                    it.copy(
                        clipboardBusy = false,
                        error = CoreErrors.clipboardMessage(error),
                    )
                }
            }
        }
    }

    fun setClipboardDevice(nodeId: String, enabled: Boolean) {
        if (_state.value.clipboardBusy) return
        _state.update { it.copy(clipboardBusy = true, error = null) }
        viewModelScope.launch {
            repository.setClipboardDevice(nodeId, enabled).onSuccess { info ->
                _state.update { it.copy(clipboardBusy = false, clipboard = info, clipboardLoading = false) }
            }.onFailure { error ->
                _state.update {
                    it.copy(
                        clipboardBusy = false,
                        error = CoreErrors.clipboardMessage(error),
                    )
                }
            }
        }
    }

    fun clearError() {
        _state.update { it.copy(error = null) }
    }

    fun dismissMessage() {
        _state.update { it.copy(message = null) }
    }

    private suspend fun pollOnce() {
        repository.status().onSuccess { status ->
            if (_state.value.signingIn) {
                applyLoginStatus(status)
            } else {
                _state.update { current ->
                    val nextDeviceName = current.deviceName.ifBlank { status.deviceName.orEmpty() }
                    current.copy(
                        status = status,
                        deviceName = nextDeviceName,
                        deviceNameInput = if (!deviceNameEdited && current.deviceNameInput.isBlank()) {
                            nextDeviceName
                        } else {
                            current.deviceNameInput
                        },
                        loggedIn = current.loggedIn || status.hasDevice,
                    )
                }
            }
        }
        repository.devices(refresh = false)
        repository.clipboardInfo().onSuccess { info ->
            _state.update { it.copy(clipboard = info, clipboardLoading = false) }
        }.onFailure { error ->
            _state.update { current ->
                if (current.clipboard == null) {
                    current.copy(
                        clipboardLoading = false,
                        error = if (current.error == null) CoreErrors.clipboardMessage(error) else current.error,
                    )
                } else {
                    current
                }
            }
        }
    }
}
