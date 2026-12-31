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
    val backupVisible: Boolean = false,
    val backupMode: String? = null,
    val backupKeys: Boolean = false,
    val backupPassphrase: String = "",
    val backupPassphraseConfirm: String = "",
    val backupStrength: String = "",
    val backupError: String? = null,
    val backupNotice: String? = null,
    val backupBusy: Boolean = false,
    val backupOpenedContent: app.taildots.vpn.Backup.BackupContent? = null,
    val backupHasSecrets: Boolean = false,
    val backupKeepCurrent: Boolean = false,
    val backupKeepCurrentAvailable: Boolean = false,
    val backupKeepCurrentReason: String? = null,
    val backupPreview: app.taildots.vpn.Backup.RestorePreview? = null,
    val backupWeakAccepted: Boolean = false,
    val backupSharedAccepted: Boolean = false,
    val backupSetupVersion: Int? = null,
    val backupDone: Boolean = false,
    val backupHasSecretsInFile: Boolean = false,
    val backupWifiNote: String? = null,
    val statsRecording: Boolean = false,
    val statsSizeBytes: Long = 0L,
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
    private val vpnStore: app.taildots.vpn.VpnStore? = null,
    private val vpnController: app.taildots.vpn.VpnController? = null,
    private val statsPrefs: app.taildots.stats.StatsPrefs? = null,
    private val statsStore: app.taildots.stats.StatsStore? = null,
) : ViewModel() {

    private val _state = MutableStateFlow(SettingsUiState())
    val state: StateFlow<SettingsUiState> = _state.asStateFlow()

    private var deviceNameEdited = false
    private var loginTimeoutJob: Job? = null
    private var previewedSetup: app.taildots.vpn.VpnSetup? = null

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
                statsRecording = statsPrefs?.recording == true,
                statsSizeBytes = runCatching { statsStore?.sizeBytes() ?: 0L }.getOrDefault(0L),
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

    fun openVpnBackup() {
        val setup = (vpnStore?.state?.value as? app.taildots.vpn.VpnStoreState.Ready)?.setup
        _state.update {
            it.copy(
                backupVisible = true,
                backupMode = null,
                backupKeys = false,
                backupPassphrase = "",
                backupPassphraseConfirm = "",
                backupStrength = "",
                backupError = null,
                backupNotice = null,
                backupBusy = false,
                backupOpenedContent = null,
                backupPreview = null,
                backupHasSecrets = setup?.let { s -> app.taildots.vpn.Backup.hasSecrets(s) } == true,
                backupKeepCurrent = false,
                backupKeepCurrentAvailable = setup != null && setup.routes.isNotEmpty(),
                backupKeepCurrentReason = null,
                backupWeakAccepted = false,
                backupSharedAccepted = false,
                backupSetupVersion = null,
                backupDone = false,
                backupHasSecretsInFile = false,
                backupWifiNote = setup?.let { s -> app.taildots.vpn.Backup.wifiNote(app.taildots.vpn.Backup.build(s, includeKeys = false, appVersion = "")) },
            )
        }
    }

    fun closeVpnBackup() {
        _state.update {
            it.copy(
                backupVisible = false,
                backupMode = null,
                backupPassphrase = "",
                backupPassphraseConfirm = "",
                backupError = null,
                backupNotice = null,
                backupOpenedContent = null,
                backupPreview = null,
                backupBusy = false,
                backupDone = false,
                backupWeakAccepted = false,
                backupSharedAccepted = false,
                backupSetupVersion = null,
                backupKeepCurrentReason = null,
                backupHasSecretsInFile = false,
                backupWifiNote = null,
            )
        }
    }

    fun openBackupMode(mode: String) {
        _state.update { it.copy(backupMode = mode, backupError = null, backupNotice = null, backupPassphrase = "", backupPassphraseConfirm = "", backupOpenedContent = null, backupPreview = null, backupDone = false, backupWeakAccepted = false, backupSharedAccepted = false) }
    }

    fun onBackupKeysChange(enabled: Boolean) {
        _state.update { it.copy(backupKeys = enabled, backupError = null) }
    }

    fun onBackupPassphraseChange(value: String) {
        val strength = app.taildots.vpn.Backup.strength(value).second
        _state.update { it.copy(backupPassphrase = value, backupStrength = if (value.isEmpty()) "" else strength, backupError = null) }
    }

    fun onBackupPassphraseConfirmChange(value: String) {
        _state.update { it.copy(backupPassphraseConfirm = value, backupError = null) }
    }

    fun onBackupKeepCurrentChange(enabled: Boolean) {
        _state.update { it.copy(backupKeepCurrent = enabled) }
    }

    fun onBackupWeakAcceptChange(accepted: Boolean) {
        _state.update { it.copy(backupWeakAccepted = accepted, backupError = null) }
    }

    fun onBackupSharedAcceptChange(accepted: Boolean) {
        _state.update { it.copy(backupSharedAccepted = accepted, backupError = null) }
    }

    fun sealBackupFile(): ByteArray? {
        val setup = (vpnStore?.state?.value as? app.taildots.vpn.VpnStoreState.Ready)?.setup ?: run {
            _state.update { it.copy(backupError = "VPN settings can't be read.") }
            return null
        }
        val current = _state.value
        val pass = current.backupPassphrase
        val visible = app.taildots.vpn.VpnProfiles.graphemeCount(pass)
        if (visible < app.taildots.vpn.Backup.MIN_PASS) {
            _state.update { it.copy(backupError = "Use at least ${app.taildots.vpn.Backup.MIN_PASS} characters.") }
            return null
        }
        if (pass != current.backupPassphraseConfirm) {
            _state.update { it.copy(backupError = "The passphrases don't match.") }
            return null
        }
        if (current.backupKeys && current.backupHasSecrets && app.taildots.vpn.Backup.strength(pass).first < 2) {
            _state.update { it.copy(backupError = "Use a harder passphrase when including server keys and passwords.") }
            return null
        }
        val content = app.taildots.vpn.Backup.build(setup, current.backupKeys, _state.value.appVersion)
        val validation = app.taildots.vpn.Backup.validate(content)
        if (validation != null) {
            _state.update { it.copy(backupError = validation) }
            return null
        }
        val readBack = runCatching {
            val plain = app.taildots.vpn.Backup.encode(content)
            val decoded = app.taildots.vpn.Backup.decode(plain)
            app.taildots.vpn.Backup.validate(decoded)
        }.getOrNull()
        if (readBack != null) {
            _state.update { it.copy(backupError = readBack) }
            return null
        }
        val plain = app.taildots.vpn.Backup.encode(content)
        return try {
            val sealed = app.taildots.vpn.Backup.seal(plain, pass)
            _state.update { it.copy(backupBusy = false, backupError = null) }
            sealed
        } catch (error: app.taildots.vpn.Backup.Failed) {
            _state.update { it.copy(backupBusy = false, backupError = error.message ?: "Couldn't seal the backup.") }
            null
        } catch (error: Exception) {
            _state.update { it.copy(backupBusy = false, backupError = "Couldn't seal the backup.") }
            null
        } finally {
            plain.fill(0)
        }
    }

    fun onBackupSealed() {
        _state.update { it.copy(backupBusy = false, backupNotice = "Backup saved.", backupPassphrase = "", backupPassphraseConfirm = "", backupStrength = "", backupDone = true, backupMode = null) }
    }

    fun onBackupSealFailed(message: String) {
        _state.update { it.copy(backupBusy = false, backupError = message) }
    }

    fun precheckBackupFile(bytes: ByteArray): app.taildots.vpn.Backup.Reason? {
        val reason = app.taildots.vpn.Backup.precheck(bytes)
        if (reason != null) _state.update { it.copy(backupError = reason.text) }
        return reason
    }

    fun openBackupFile(bytes: ByteArray) {
        _state.update { it.copy(backupBusy = true, backupError = null) }
        val precheck = app.taildots.vpn.Backup.precheck(bytes)
        if (precheck != null) {
            _state.update { it.copy(backupBusy = false, backupError = precheck.text) }
            return
        }
        viewModelScope.launch {
            val pass = _state.value.backupPassphrase
            val result = runCatching {
                val plain = app.taildots.vpn.Backup.open(bytes, pass)
                try {
                    val content = app.taildots.vpn.Backup.decode(plain)
                    val validation = app.taildots.vpn.Backup.validate(content)
                    if (validation != null) throw IllegalArgumentException(validation)
                    content
                } finally {
                    plain.fill(0)
                }
            }
            result.onSuccess { content ->
                val setup = (vpnStore?.state?.value as? app.taildots.vpn.VpnStoreState.Ready)?.setup
                previewedSetup = setup
                val preview = app.taildots.vpn.Backup.restorePreview(content, setup)
                val keep = app.taildots.vpn.Backup.keepCurrentSetup(content, setup)
                _state.update {
                    it.copy(
                        backupBusy = false,
                        backupOpenedContent = content,
                        backupPreview = preview,
                        backupKeepCurrentAvailable = keep.available,
                        backupKeepCurrentReason = keep.reason,
                        backupKeepCurrent = keep.available,
                        backupSetupVersion = content.setupVersion,
                        backupWeakAccepted = false,
                        backupSharedAccepted = false,
                        backupHasSecretsInFile = content.keys,
                        backupError = null,
                        backupNotice = null,
                    )
                }
            }.onFailure { error ->
                val message = (error as? app.taildots.vpn.Backup.Failed)?.message ?: error.message ?: "Couldn't open that backup."
                _state.update { it.copy(backupBusy = false, backupError = message) }
            }
        }
    }

    fun confirmBackupRestore() {
        val content = _state.value.backupOpenedContent ?: return
        val preview = _state.value.backupPreview
        if (preview != null && preview.weakRoutes.isNotEmpty() && !_state.value.backupWeakAccepted) {
            _state.update { it.copy(backupError = "Accept weak security to restore.") }
            return
        }
        if (preview != null && preview.sharedSuffixes.isNotEmpty() && !_state.value.backupSharedAccepted) {
            _state.update { it.copy(backupError = "Accept website rules for shared endings to restore.") }
            return
        }
        val controller = vpnController ?: run {
            _state.update { it.copy(backupError = "VPN settings are unavailable.") }
            return
        }
        viewModelScope.launch {
            _state.update { it.copy(backupBusy = true, backupError = null) }
            val result = controller.restoreBackup(
                content,
                _state.value.backupKeepCurrent && _state.value.backupKeepCurrentAvailable,
                expectedSetup = previewedSetup,
            )
            when (result) {
                is app.taildots.vpn.VpnRouteResult.Success -> {
                    val missing = preview?.needsConfig ?: 0
                    _state.update {
                        it.copy(
                            backupBusy = false,
                            backupOpenedContent = null,
                            backupPreview = null,
                            backupMode = null,
                            backupDone = true,
                            backupNotice = if (missing > 0) "Settings restored. $missing route${if (missing == 1) " needs" else "s need"} config again; their apps stay offline until fixed." else "Settings restored.",
                            backupPassphrase = "",
                            backupPassphraseConfirm = "",
                            backupStrength = "",
                        )
                    }
                    previewedSetup = null
                }
                is app.taildots.vpn.VpnRouteResult.Invalid -> _state.update { it.copy(backupBusy = false, backupError = result.message) }
                is app.taildots.vpn.VpnRouteResult.SaveFailed -> _state.update { it.copy(backupBusy = false, backupError = result.message) }
                is app.taildots.vpn.VpnRouteResult.Unreadable -> _state.update { it.copy(backupBusy = false, backupError = result.message) }
                else -> _state.update { it.copy(backupBusy = false) }
            }
        }
    }

    fun refreshStatsSummary() {
        _state.update {
            it.copy(
                statsRecording = statsPrefs?.recording == true,
                statsSizeBytes = runCatching { statsStore?.sizeBytes() ?: 0L }.getOrDefault(0L),
            )
        }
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
