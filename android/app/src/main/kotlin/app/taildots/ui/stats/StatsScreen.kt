package app.taildots.ui.stats

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.taildots.presentation.stats.StatsUiState
import app.taildots.stats.SpeedTest
import app.taildots.stats.SpeedTestSelection
import app.taildots.stats.StatsPeriod
import app.taildots.ui.components.DotMatrixTitle
import app.taildots.ui.components.EmptyState
import app.taildots.ui.components.ErrorBanner
import app.taildots.ui.components.Hairline
import app.taildots.ui.components.InfoBanner
import app.taildots.ui.components.PillButton
import app.taildots.ui.components.PillStyle
import app.taildots.ui.components.PillToggle
import app.taildots.ui.components.QuietDialog
import app.taildots.ui.theme.LocalTaildotsColors
import app.taildots.ui.theme.TaildotsStyles
import java.util.Locale

@Composable
fun StatsScreen(
    state: StatsUiState,
    onBack: () -> Unit,
    onSection: (String) -> Unit,
    onPeriod: (StatsPeriod) -> Unit,
    onRecording: (Boolean) -> Unit,
    onDeclineConsent: () -> Unit,
    onAcceptConsent: () -> Unit,
    onRequestDelete: () -> Unit,
    onDismissDelete: () -> Unit,
    onConfirmDelete: () -> Unit,
    onStartSpeed: (SpeedTestSelection, Set<String>, Boolean) -> Unit,
    onCancelSpeed: () -> Unit,
    onClearSpeed: () -> Unit,
    onAcceptMlabConsent: () -> Unit = {},
    onDeclineMlabConsent: () -> Unit = {},
    onConfirmMetered: () -> Unit = {},
    onDismissMetered: () -> Unit = {},
    onConfirmNearest: () -> Unit = {},
    onDismissNearest: () -> Unit = {},
    vpnOn: Boolean = false,
    readyRoutes: Set<String> = emptySet(),
) {
    if (!state.visible) return
    val colors = LocalTaildotsColors.current
    BackHandler { onBack() }
    Dialog(
        onDismissRequest = onBack,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Surface(
            modifier = Modifier.fillMaxSize().testTag("stats_modal"),
            color = colors.canvas,
            contentColor = colors.text,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
            ) {
                LazyColumn(modifier = Modifier.fillMaxSize().testTag("stats_screen")) {
                    item {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            PillButton(text = "Back", onClick = onBack, icon = app.taildots.R.drawable.ic_back, testTag = "stats_back")
                            DotMatrixTitle(text = "Statistics", modifier = Modifier.weight(1f))
                        }
                        Spacer(Modifier.height(12.dp))
                    }
                    if (state.notice != null) {
                        item { InfoBanner(message = state.notice, testTag = "stats_notice") }
                    }
                    when (state.section) {
                        "hub" -> {
                            item {
                                Column {
                                    if (!state.recording && !state.consent && state.sizeBytes == 0L) {
                                        Text(
                                            text = "Usage statistics are off. When on, taildots records local byte counts by route and app, connected spans and speed-test results. No browsing history, DNS queries or destinations are stored, and nothing is uploaded.",
                                            style = TaildotsStyles.bodySmall,
                                            color = colors.muted,
                                            modifier = Modifier.testTag("stats_off_explainer"),
                                        )
                                        Spacer(Modifier.height(8.dp))
                                    }
                                    PillToggle(
                                        label = "Record usage statistics",
                                        checked = state.recording,
                                        onCheckedChange = onRecording,
                                        modifier = Modifier.fillMaxWidth(),
                                        testTag = "stats_recording_toggle",
                                    )
                                    Text(
                                        text = "Saved data: ${state.sizeText}",
                                        style = TaildotsStyles.bodySmall,
                                        color = colors.muted,
                                        modifier = Modifier.testTag("stats_size"),
                                    )
                                    if (!state.recording) {
                                        Text(text = "Recording off", style = TaildotsStyles.label, color = colors.muted, modifier = Modifier.testTag("stats_recording_off"))
                                    }
                                    Spacer(Modifier.height(10.dp))
                                    val sections = listOf(
                                        "usage" to "Usage",
                                        "live" to "Live",
                                        "flows" to "Flows",
                                        "journal" to "Journal",
                                        "routes" to "Routes/Tunnels",
                                        "speed" to "Speed",
                                        "history" to "History",
                                    )
                                    sections.chunked(2).forEach { pair ->
                                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            pair.forEach { (id, label) ->
                                                PillButton(
                                                    text = label,
                                                    onClick = { onSection(id) },
                                                    modifier = Modifier.weight(1f),
                                                    testTag = "stats_section_$id",
                                                )
                                            }
                                            if (pair.size == 1) Spacer(Modifier.weight(1f))
                                        }
                                        Spacer(Modifier.height(6.dp))
                                    }
                                    Spacer(Modifier.height(8.dp))
                                    PillButton(
                                        text = "Delete saved history",
                                        onClick = onRequestDelete,
                                        style = PillStyle.Signal,
                                        testTag = "stats_delete",
                                    )
                                }
                            }
                        }
                        else -> {
                            item {
                                Column {
                                    Text(
                                        text = state.section.replaceFirstChar { it.uppercase() },
                                        style = TaildotsStyles.heading,
                                        color = colors.text,
                                        modifier = Modifier.testTag("stats_section_title_${state.section}"),
                                    )
                                    Spacer(Modifier.height(8.dp))
                                    if (state.section in setOf("usage", "flows", "journal", "routes")) {
                                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            StatsPeriod.entries.forEach { period ->
                                                PillButton(
                                                    text = period.name,
                                                    onClick = { onPeriod(period) },
                                                    style = if (state.period == period) PillStyle.Active else PillStyle.Idle,
                                                    testTag = "stats_period_${period.name.lowercase(Locale.US)}",
                                                )
                                            }
                                        }
                                        Spacer(Modifier.height(8.dp))
                                    }
                                    if (!state.recording) {
                                        InfoBanner(message = "Recording off. Saved data is read-only.", testTag = "stats_readonly")
                                        Spacer(Modifier.height(8.dp))
                                    }
                                    when (state.section) {
                                        "usage" -> {
                                            if (state.total.upload == 0L && state.total.download == 0L) {
                                                EmptyState(title = "No traffic yet", body = "No traffic was recorded for this period.", testTag = "stats_usage_empty")
                                            } else {
                                                Text(
                                                    text = "Upload ${formatBytes(state.total.upload)} · Download ${formatBytes(state.total.download)}",
                                                    style = TaildotsStyles.body,
                                                    color = colors.text,
                                                    modifier = Modifier.testTag("stats_usage_total"),
                                                )
                                                Spacer(Modifier.height(8.dp))
                                                state.routes.forEach { row ->
                                                    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                                                        Text(text = row.label, style = TaildotsStyles.body, color = colors.text, modifier = Modifier.weight(1f))
                                                        Text(text = "↑ ${formatBytes(row.upload)}  ↓ ${formatBytes(row.download)}", style = TaildotsStyles.bodySmall, color = colors.muted)
                                                    }
                                                    Hairline()
                                                }
                                            }
                                        }
                                        "live" -> {
                                            if (!vpnOn) {
                                                EmptyState(title = "VPN is off", body = "Turn the VPN on to see live speeds.", testTag = "stats_live_off")
                                            } else {
                                                Text(text = "Sampling live traffic…", style = TaildotsStyles.body, color = colors.text, modifier = Modifier.testTag("stats_live"))
                                            }
                                        }
                                        "flows" -> {
                                            if (state.flows.isEmpty()) {
                                                EmptyState(title = "No flows yet", body = "App and website-rule byte counts appear here after traffic is recorded.", testTag = "stats_flows_empty")
                                            } else {
                                                state.flows.forEach { row ->
                                                    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                                                        Text(text = row.label, style = TaildotsStyles.body, color = colors.text, modifier = Modifier.weight(1f))
                                                        Text(text = "↑ ${formatBytes(row.upload)}  ↓ ${formatBytes(row.download)}", style = TaildotsStyles.bodySmall, color = colors.muted)
                                                    }
                                                    Hairline()
                                                }
                                            }
                                        }
                                        "journal" -> {
                                            if (state.spans.isEmpty()) {
                                                EmptyState(title = "No spans yet", body = "Connected and paused spans appear here after the VPN has run.", testTag = "stats_journal_empty")
                                            } else {
                                                val total = state.spans.sumOf { (it.second - it.first).coerceAtLeast(0L) }
                                                Text(
                                                    text = "Connected time: " + formatDuration(total),
                                                    style = TaildotsStyles.body,
                                                    color = colors.text,
                                                    modifier = Modifier.testTag("stats_journal_total"),
                                                )
                                                Spacer(Modifier.height(6.dp))
                                                state.spans.forEach { (start, end) ->
                                                    Text(
                                                        text = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT).format(java.util.Date(start)) + " · " + formatDuration((end - start).coerceAtLeast(0L)),
                                                        style = TaildotsStyles.bodySmall,
                                                        color = colors.muted,
                                                    )
                                                }
                                            }
                                        }
                                        "routes" -> {
                                            if (state.routes.isEmpty()) {
                                                EmptyState(title = "No route usage yet", body = "Route byte counts and check evidence appear here.", testTag = "stats_routes_empty")
                                            } else {
                                                state.routes.forEach { row ->
                                                    Text(text = "${row.label} · ↑ ${formatBytes(row.upload)} ↓ ${formatBytes(row.download)}", style = TaildotsStyles.body, color = colors.text, modifier = Modifier.padding(vertical = 4.dp))
                                                }
                                                if (state.servers.isNotEmpty()) {
                                                    Spacer(Modifier.height(8.dp))
                                                    Text(text = "Servers", style = TaildotsStyles.label, color = colors.muted)
                                                    state.servers.forEach { row ->
                                                        Text(text = "${row.label} · ${formatBytes(row.download)}", style = TaildotsStyles.bodySmall, color = colors.text, modifier = Modifier.padding(vertical = 2.dp))
                                                    }
                                                }
                                            }
                                        }
                                        "speed" -> {
                                            if (!vpnOn) {
                                                EmptyState(title = "VPN is off", body = "Turn the VPN on before running a speed test.", testTag = "stats_speed_off")
                                            }
                                            if (state.speedError != null) {
                                                ErrorBanner(message = state.speedError, testTag = "stats_speed_error")
                                                Spacer(Modifier.height(8.dp))
                                            }
                                            val progress = state.speedTest
                                            if (progress != null) {
                                                Text(
                                                    text = if (progress.done) "Download ${"%.1f".format(Locale.US, progress.downloadMbps)} Mbps · Upload ${"%.1f".format(Locale.US, progress.uploadMbps)} Mbps · Ping ${progress.idleMs.toInt()} ms"
                                                    else "Testing: ${progress.phase}",
                                                    style = TaildotsStyles.body,
                                                    color = colors.text,
                                                    modifier = Modifier.testTag("stats_speed_result"),
                                                )
                                                Text(
                                                    text = if (progress.saved) "Saved" else "Not saved",
                                                    style = TaildotsStyles.label,
                                                    color = colors.muted,
                                                    modifier = Modifier.testTag("stats_speed_saved"),
                                                )
                                                Spacer(Modifier.height(8.dp))
                                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                    PillButton(text = "Clear result", onClick = onClearSpeed, testTag = "stats_speed_clear")
                                                    if (!progress.done) PillButton(text = "Cancel", onClick = onCancelSpeed, style = PillStyle.Signal, testTag = "stats_speed_cancel")
                                                }
                                            } else {
                                                val sample = readyRoutes.firstOrNull()
                                                Text(
                                                    text = "Tests measure this phone through M-Lab ndt7 and use one of ${SpeedTest.DAILY_ALLOWANCE} daily tests. A route with no server in its country may need nearest-server confirmation.",
                                                    style = TaildotsStyles.bodySmall,
                                                    color = colors.muted,
                                                )
                                                Spacer(Modifier.height(8.dp))
                                                PillButton(
                                                    text = "Start speed test",
                                                    onClick = { onStartSpeed(SpeedTestSelection(routeIds = listOfNotNull(sample), combined = false), readyRoutes, vpnOn) },
                                                    enabled = vpnOn && sample != null,
                                                    style = PillStyle.Active,
                                                    modifier = Modifier.fillMaxWidth(),
                                                    testTag = "stats_speed_start",
                                                )
                                            }
                                        }
                                        "history" -> {
                                            if (state.history.isEmpty()) {
                                                EmptyState(title = "No speed tests yet", body = "Completed speed tests appear here when statistics are on.", testTag = "stats_history_empty")
                                            } else {
                                                state.history.forEach { item ->
                                                    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp).testTag("stats_history_row_${item.at}")) {
                                                        Text(
                                                            text = "${item.server}${if (item.city.isNotBlank()) " · ${item.city}" else ""} · ↓ ${"%.1f".format(Locale.US, item.downloadMbps)} Mbps ↑ ${"%.1f".format(Locale.US, item.uploadMbps)} Mbps",
                                                            style = TaildotsStyles.body,
                                                            color = colors.text,
                                                        )
                                                        if (item.legs > 1) Text(text = "${item.legs} exits combined", style = TaildotsStyles.bodySmall, color = colors.muted)
                                                    }
                                                    Hairline()
                                                }
                                            }
                                        }
                                    }
                                    Spacer(Modifier.height(12.dp))
                                    PillButton(text = "All sections", onClick = { onSection("hub") }, testTag = "stats_to_hub")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    if (state.showMlabConsent) {
        QuietDialog(
            title = "Speed test with M-Lab?",
            onDismiss = onDeclineMlabConsent,
            modifier = Modifier.testTag("stats_mlab_consent_dialog"),
            actions = {
                PillButton(text = "Not now", onClick = onDeclineMlabConsent, testTag = "stats_mlab_decline")
                PillButton(text = "Accept", onClick = onAcceptMlabConsent, style = PillStyle.Active, testTag = "stats_mlab_accept")
            },
        ) {
            Text(
                text = "M-Lab measures speed by sending and receiving test data. M-Lab publishes results including the exit's public IP address, time, route country, app name taildots and version, and combined route count. M-Lab allows up to ${SpeedTest.DAILY_ALLOWANCE} tests per day. You can cancel at any time.",
                style = TaildotsStyles.bodySmall,
                color = colors.muted,
            )
        }
    }
    if (state.meteredConfirm) {
        QuietDialog(
            title = "Metered connection",
            onDismiss = onDismissMetered,
            modifier = Modifier.testTag("stats_metered_dialog"),
            actions = {
                PillButton(text = "Cancel", onClick = onDismissMetered, testTag = "stats_metered_cancel")
                PillButton(text = "Continue", onClick = onConfirmMetered, style = PillStyle.Active, testTag = "stats_metered_confirm")
            },
        ) {
            Text(text = "This connection may be metered. A speed test uses mobile data.", style = TaildotsStyles.bodySmall, color = colors.muted)
        }
    }
    if (state.nearestConfirm) {
        QuietDialog(
            title = "No server in this country",
            onDismiss = onDismissNearest,
            modifier = Modifier.testTag("stats_nearest_dialog"),
            actions = {
                PillButton(text = "Cancel", onClick = onDismissNearest, testTag = "stats_nearest_cancel")
                PillButton(text = "Use nearest server", onClick = onConfirmNearest, style = PillStyle.Active, testTag = "stats_nearest_confirm")
            },
        ) {
            Text(text = "No M-Lab server was found in the route's country. Use the nearest server elsewhere?", style = TaildotsStyles.bodySmall, color = colors.muted)
        }
    }
    if (state.showConsent) {
        QuietDialog(
            title = "Record usage statistics?",
            onDismiss = onDeclineConsent,
            modifier = Modifier.testTag("stats_consent_dialog"),
            actions = {
                PillButton(text = "Not now", onClick = onDeclineConsent, testTag = "stats_consent_decline")
                PillButton(text = "Allow", onClick = onAcceptConsent, style = PillStyle.Active, testTag = "stats_consent_accept")
            },
        ) {
            Text(
                text = "taildots records local byte counts by route and app label, connected and paused spans, and speed-test results. No browsing history, DNS queries, destinations or uploads. Data stays when recording is turned off and is erased only by Delete saved history.",
                style = TaildotsStyles.bodySmall,
                color = colors.muted,
            )
        }
    }
    if (state.deleteConfirm) {
        QuietDialog(
            title = "Delete saved history?",
            onDismiss = onDismissDelete,
            modifier = Modifier.testTag("stats_delete_dialog"),
            actions = {
                PillButton(text = "Cancel", onClick = onDismissDelete, testTag = "stats_delete_cancel")
                PillButton(text = "Delete", onClick = onConfirmDelete, style = PillStyle.Signal, testTag = "stats_delete_confirm")
            },
        ) {
            Text(
                text = "This deletes speed tests, counters and all saved history. Consent and the recording setting stay as they are.",
                style = TaildotsStyles.bodySmall,
                color = colors.muted,
            )
        }
    }
}

private fun formatDuration(ms: Long): String {
    val minutes = ms / 60_000L
    val hours = minutes / 60L
    return if (hours > 0) "${hours}h ${minutes % 60}m" else "${minutes}m"
}

private fun formatBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024 * 1024 -> String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
    bytes >= 1024L * 1024 -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
    bytes >= 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
    else -> "$bytes B"
}
