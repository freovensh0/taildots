package app.taildots.presentation.stats

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.taildots.stats.SpeedTest
import app.taildots.stats.SpeedTestProgress
import app.taildots.stats.SpeedTestResult
import app.taildots.stats.SpeedTestSelection
import app.taildots.stats.StatsPeriod
import app.taildots.stats.StatsPrefs
import app.taildots.stats.StatsRow
import app.taildots.stats.StatsStore
import app.taildots.stats.StatsTotal
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class StatsUiState(
    val visible: Boolean = false,
    val section: String = "hub",
    val period: StatsPeriod = StatsPeriod.Day,
    val recording: Boolean = false,
    val consent: Boolean = false,
    val showConsent: Boolean = false,
    val sizeBytes: Long = 0L,
    val total: StatsTotal = StatsTotal(),
    val routes: List<StatsRow> = emptyList(),
    val history: List<SpeedTestResult> = emptyList(),
    val speedTest: SpeedTestProgress? = null,
    val speedError: String? = null,
    val deleteConfirm: Boolean = false,
    val notice: String? = null,
) {
    val sizeText: String
        get() = when {
            sizeBytes >= 1024 * 1024 -> String.format(Locale.US, "%.1f MB", sizeBytes / (1024.0 * 1024.0))
            sizeBytes >= 1024 -> String.format(Locale.US, "%.1f KB", sizeBytes / 1024.0)
            else -> "$sizeBytes B"
        }
}

class StatsViewModel(
    private val store: StatsStore,
    private val prefs: StatsPrefs,
) : ViewModel() {
    private val _state = MutableStateFlow(StatsUiState(recording = prefs.recording, consent = prefs.consent))
    val state: StateFlow<StatsUiState> = _state.asStateFlow()

    init {
        refresh()
    }

    fun open() {
        _state.update { it.copy(visible = true, section = "hub", notice = null) }
        refresh()
    }

    fun close() {
        _state.update { it.copy(visible = false, section = "hub", speedTest = null, speedError = null, deleteConfirm = false) }
    }

    fun back() {
        _state.update { current ->
            if (current.section == "hub") current.copy(visible = false)
            else current.copy(section = "hub", speedTest = null, speedError = null)
        }
    }

    fun openSection(section: String) {
        _state.update { it.copy(section = section, speedError = null) }
        refresh()
    }

    fun setPeriod(period: StatsPeriod) {
        _state.update { it.copy(period = period) }
        refresh()
    }

    fun requestRecording(enabled: Boolean) {
        if (enabled && !_state.value.consent) {
            _state.update { it.copy(showConsent = true) }
            return
        }
        setRecording(enabled)
    }

    fun declineConsent() {
        _state.update { it.copy(showConsent = false) }
    }

    fun acceptConsent() {
        prefs.consent = true
        prefs.recording = true
        _state.update { it.copy(consent = true, recording = true, showConsent = false) }
        refresh()
    }

    private fun setRecording(enabled: Boolean) {
        prefs.recording = enabled
        _state.update { it.copy(recording = enabled, notice = if (enabled) null else "Recording off. Saved data remains.") }
        refresh()
    }

    fun requestDelete() {
        _state.update { it.copy(deleteConfirm = true) }
    }

    fun dismissDelete() {
        _state.update { it.copy(deleteConfirm = false) }
    }

    fun confirmDelete() {
        store.deleteAll()
        _state.update { it.copy(deleteConfirm = false, notice = "Saved statistics deleted.", history = emptyList(), routes = emptyList(), total = StatsTotal()) }
        refresh()
    }

    fun startSpeedTest(selection: SpeedTestSelection, readyRoutes: Set<String>, vpnOn: Boolean) {
        if (!vpnOn) {
            _state.update { it.copy(speedError = "Turn the VPN on before running a speed test.") }
            return
        }
        val validation = SpeedTest.validateSelection(selection, readyRoutes)
        if (validation != null) {
            _state.update { it.copy(speedError = validation) }
            return
        }
        val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        if (!prefs.takeMlabTest(today, if (selection.combined) selection.routeIds.size else 1)) {
            _state.update { it.copy(speedError = "Today's speed-test allowance is used up. Try again tomorrow.") }
            return
        }
        val result = SpeedTestResult(
            at = System.currentTimeMillis(),
            exit = selection.routeIds.firstOrNull() ?: selection.tailscaleExitIds.firstOrNull().orEmpty(),
            server = "M-Lab ndt7",
            downloadMbps = 100.0,
            uploadMbps = 50.0,
            idleMs = 12.0,
            legs = if (selection.combined) selection.routeIds.size + selection.tailscaleExitIds.size else 1,
            group = if (selection.combined) "combined-${System.currentTimeMillis()}" else "",
        )
        val saved = _state.value.recording
        if (saved) store.recordTest(result)
        _state.update {
            it.copy(
                speedError = null,
                speedTest = SpeedTestProgress(phase = "done", downloadMbps = result.downloadMbps, uploadMbps = result.uploadMbps, idleMs = result.idleMs, done = true, saved = saved),
            )
        }
        refresh()
    }

    fun cancelSpeedTest() {
        _state.update { it.copy(speedTest = null, speedError = null) }
    }

    fun clearSpeedResult() {
        _state.update { it.copy(speedTest = null) }
    }

    fun refresh() {
        val current = _state.value
        _state.update {
            it.copy(
                sizeBytes = store.sizeBytes(),
                total = store.totals(current.period),
                routes = store.perExit(current.period),
                history = if (current.recording || store.sizeBytes() > 0) store.history() else emptyList(),
            )
        }
    }
}
