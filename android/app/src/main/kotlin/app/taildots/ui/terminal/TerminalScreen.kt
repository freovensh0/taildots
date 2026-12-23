package app.taildots.ui.terminal

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.taildots.core.IncomingShellApproval
import app.taildots.presentation.terminal.TerminalKey
import app.taildots.presentation.terminal.TerminalLine
import app.taildots.presentation.terminal.TerminalStyle
import app.taildots.presentation.terminal.TerminalUiState
import app.taildots.ui.Formatting
import app.taildots.ui.components.EmptyState
import app.taildots.ui.components.ErrorBanner
import app.taildots.ui.components.Hairline
import app.taildots.ui.components.InfoBanner
import app.taildots.ui.components.LoadingState
import app.taildots.ui.components.PillButton
import app.taildots.ui.components.PillStyle
import app.taildots.ui.components.QuietDialog
import app.taildots.ui.components.SectionLabel
import app.taildots.ui.components.StatusDot
import app.taildots.ui.theme.LocalTaildotsColors
import app.taildots.ui.theme.TaildotsStyles

private val terminalPalette = listOf(
    Color(0xFF1C1C1C),
    Color(0xFFD84A4A),
    Color(0xFF5FBF77),
    Color(0xFFD6B85C),
    Color(0xFF6C8FD6),
    Color(0xFFC07AD6),
    Color(0xFF5BBFC7),
    Color(0xFFD9D9D9),
    Color(0xFF6B6B6B),
    Color(0xFFF07A7A),
    Color(0xFF8FE0A0),
    Color(0xFFF0D98A),
    Color(0xFF93B4F0),
    Color(0xFFDDA3F0),
    Color(0xFF8ADEE6),
    Color(0xFFF4F4F2),
)

private fun ansiColor(index: Int): Color = when {
    index < 0 -> Color(0xFFF4F4F2)
    index < 16 -> terminalPalette[index]
    index < 232 -> {
        val n = index - 16
        val r = (n / 36) % 6
        val g = (n / 6) % 6
        val b = n % 6
        Color(55 * r / 5 + 20, 55 * g / 5 + 20, 55 * b / 5 + 20)
    }
    else -> {
        val v = 8 + (index - 232) * 10
        Color(v, v, v)
    }
}

@Composable
fun TerminalScreen(
    state: TerminalUiState,
    onOpenDevice: (String) -> Unit,
    onReconnect: () -> Unit,
    onDisconnect: () -> Unit,
    onCloseActive: () -> Unit,
    onResize: (Int, Int) -> Unit,
    onInput: (String) -> Unit,
    onKey: (TerminalKey) -> Unit,
    onCtrl: (Char) -> Unit,
    onApproveApproval: (String, Boolean) -> Unit,
    onDenyApproval: (String) -> Unit,
    onDismissApproval: () -> Unit,
    onReviewApproval: (IncomingShellApproval) -> Unit,
    onCloseSession: (String) -> Unit,
    onRefresh: () -> Unit,
    onClearError: () -> Unit,
    onDismissMessage: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalTaildotsColors.current
    val active = state.activeLocalId != null || state.connection in listOf("connecting", "waiting", "attached", "detached", "exited", "error")

    BackHandler(enabled = active) {
        if (state.connection == "attached" || state.connection == "detached") onDisconnect() else onCloseActive()
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.canvas)
            .imePadding()
            .navigationBarsPadding()
            .testTag("terminal_screen"),
    ) {
        if (active) {
            ActiveTerminal(
                state = state,
                onReconnect = onReconnect,
                onDisconnect = onDisconnect,
                onCloseActive = onCloseActive,
                onResize = onResize,
                onInput = onInput,
                onKey = onKey,
                onCtrl = onCtrl,
                onClearError = onClearError,
                onDismissMessage = onDismissMessage,
            )
        } else {
            TerminalHome(
                state = state,
                onOpenDevice = onOpenDevice,
                onApproveApproval = onApproveApproval,
                onDenyApproval = onDenyApproval,
                onDismissApproval = onDismissApproval,
                onReviewApproval = onReviewApproval,
                onCloseSession = onCloseSession,
                onRefresh = onRefresh,
                onClearError = onClearError,
                onDismissMessage = onDismissMessage,
            )
        }
    }

    state.dialogApproval?.let { approval ->
        QuietDialog(
            title = "Shell request",
            onDismiss = onDismissApproval,
            actions = {
                PillButton(
                    text = "Deny",
                    onClick = { onDenyApproval(approval.approvalId) },
                    enabled = !state.approvalBusy,
                    style = PillStyle.Signal,
                    testTag = "shell_approval_deny",
                )
                PillButton(
                    text = "Approve",
                    onClick = { onApproveApproval(approval.approvalId, true) },
                    enabled = !state.approvalBusy,
                    style = PillStyle.Active,
                    testTag = "shell_approval_approve",
                )
            },
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = Formatting.peerDisplay(approval.name),
                    style = TaildotsStyles.heading,
                    color = colors.text,
                )
                Text(
                    text = if (approval.isExec) "Command request" else "Interactive shell request",
                    style = TaildotsStyles.bodySmall,
                    color = colors.muted,
                )
                Text(
                    text = "Cwd: ${approval.cwd.ifBlank { "home" }}",
                    style = TaildotsStyles.mono,
                    color = colors.text,
                )
                Text(
                    text = approval.detail,
                    style = TaildotsStyles.mono,
                    color = colors.text,
                    modifier = Modifier.testTag("shell_approval_detail"),
                )
                Text(
                    text = "Approving remembers this device until its shell grant is turned off or it is unpaired.",
                    style = TaildotsStyles.bodySmall,
                    color = colors.muted,
                )
            }
        }
    }
}

@Composable
private fun TerminalHome(
    state: TerminalUiState,
    onOpenDevice: (String) -> Unit,
    onApproveApproval: (String, Boolean) -> Unit,
    onDenyApproval: (String) -> Unit,
    onDismissApproval: () -> Unit,
    onReviewApproval: (IncomingShellApproval) -> Unit,
    onCloseSession: (String) -> Unit,
    onRefresh: () -> Unit,
    onClearError: () -> Unit,
    onDismissMessage: () -> Unit,
) {
    val colors = LocalTaildotsColors.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 18.dp),
    ) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                SectionLabel("Remote")
                Spacer(Modifier.height(4.dp))
                Text(text = "Terminal", style = TaildotsStyles.title, color = colors.text)
            }
            PillButton(
                text = if (state.refreshing) "Refreshing…" else "Refresh",
                onClick = onRefresh,
                enabled = !state.refreshing,
                testTag = "terminal_refresh",
            )
        }
        Spacer(Modifier.height(16.dp))
        if (state.message != null) {
            InfoBanner(message = state.message, testTag = "terminal_message")
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                PillButton(text = "Dismiss", onClick = onDismissMessage)
            }
            Spacer(Modifier.height(8.dp))
        }
        if (state.error != null) {
            ErrorBanner(message = state.error, testTag = "terminal_error")
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                PillButton(text = "Dismiss", onClick = onClearError)
            }
            Spacer(Modifier.height(8.dp))
        }
        if (state.loading && state.devices.isEmpty()) {
            LoadingState(label = "Loading terminal")
            return@Column
        }
        if (state.approvals.isNotEmpty()) {
            SectionLabel("Incoming shell requests")
            Spacer(Modifier.height(8.dp))
            state.approvals.forEach { approval ->
                ApprovalRow(
                    approval = approval,
                    busy = state.approvalBusy,
                    onReview = { onReviewApproval(approval) },
                    onApprove = { onApproveApproval(approval.approvalId, true) },
                    onDeny = { onDenyApproval(approval.approvalId) },
                )
                Spacer(Modifier.height(8.dp))
            }
            Spacer(Modifier.height(8.dp))
            Hairline()
            Spacer(Modifier.height(20.dp))
        }
        SectionLabel("Open shell")
        Spacer(Modifier.height(8.dp))
        Text(
            text = "Pick a paired device with shell access. The remote device must approve the request first.",
            style = TaildotsStyles.bodySmall,
            color = colors.muted,
        )
        Spacer(Modifier.height(12.dp))
        if (state.shellDevices.isEmpty()) {
            EmptyState(
                title = "No shell devices",
                body = "Pair a device and enable its Shell grant from Devices to open a terminal.",
                testTag = "terminal_no_devices",
            )
        } else {
            state.shellDevices.forEach { device ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = Formatting.peerDisplay(device.name),
                            style = TaildotsStyles.body,
                            color = colors.text,
                        )
                        StatusDot(
                            color = if (device.online) colors.text else colors.muted,
                            label = if (device.online) "Online" else "Offline",
                        )
                    }
                    PillButton(
                        text = "Open",
                        onClick = { onOpenDevice(device.nodeId) },
                        enabled = device.online,
                        style = PillStyle.Active,
                        testTag = "terminal_open_${device.nodeId}",
                    )
                }
            }
        }
        if (state.sessions.isNotEmpty()) {
            Spacer(Modifier.height(20.dp))
            SectionLabel("Active sessions")
            Spacer(Modifier.height(8.dp))
            state.sessions.forEach { session ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "${Formatting.peerDisplay(session.peerName)} · ${session.kind} · ${session.status}",
                            style = TaildotsStyles.bodySmall,
                            color = colors.text,
                        )
                        Text(
                            text = session.argv.joinToString(" ").ifBlank { session.cwd.ifBlank { "interactive" } },
                            style = TaildotsStyles.meta,
                            color = colors.muted,
                        )
                    }
                    PillButton(
                        text = "Close",
                        onClick = { onCloseSession(session.sessionId) },
                        testTag = "terminal_close_${session.sessionId}",
                    )
                }
            }
        }
        Spacer(Modifier.height(24.dp))
        Text(
            text = "Android acts as a terminal client only. Shell runs on the paired Linux device; output stays in memory and is never saved.",
            style = TaildotsStyles.meta,
            color = colors.muted,
        )
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun ApprovalRow(
    approval: IncomingShellApproval,
    busy: Boolean,
    onReview: () -> Unit,
    onApprove: () -> Unit,
    onDeny: () -> Unit,
) {
    val colors = LocalTaildotsColors.current
    val shape = RoundedCornerShape(8.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.panel, shape)
            .border(1.dp, colors.line, shape)
            .padding(16.dp)
            .testTag("shell_approval_row_${approval.approvalId}"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = "${Formatting.peerDisplay(approval.name)} · ${approval.kind}",
            style = TaildotsStyles.body,
            color = colors.text,
            modifier = Modifier.clickable(onClick = onReview),
        )
        Text(
            text = approval.detail,
            style = TaildotsStyles.mono,
            color = colors.text,
            modifier = Modifier.testTag("shell_approval_row_detail_${approval.approvalId}"),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PillButton(
                text = "Deny",
                onClick = onDeny,
                enabled = !busy,
                style = PillStyle.Signal,
                testTag = "shell_approval_row_deny_${approval.approvalId}",
            )
            PillButton(
                text = "Approve",
                onClick = onApprove,
                enabled = !busy,
                style = PillStyle.Active,
                testTag = "shell_approval_row_approve_${approval.approvalId}",
            )
        }
    }
}

@Composable
private fun ActiveTerminal(
    state: TerminalUiState,
    onReconnect: () -> Unit,
    onDisconnect: () -> Unit,
    onCloseActive: () -> Unit,
    onResize: (Int, Int) -> Unit,
    onInput: (String) -> Unit,
    onKey: (TerminalKey) -> Unit,
    onCtrl: (Char) -> Unit,
    onClearError: () -> Unit,
    onDismissMessage: () -> Unit,
) {
    val colors = LocalTaildotsColors.current
    var ctrlArmed by remember { mutableStateOf(false) }
    val latestOnInput by rememberUpdatedState(onInput)
    val latestOnCtrl by rememberUpdatedState(onCtrl)

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = Formatting.peerDisplay(state.activeDevice.orEmpty()),
                    style = TaildotsStyles.body,
                    color = colors.text,
                )
                Text(
                    text = state.connection.uppercase(),
                    style = TaildotsStyles.label,
                    color = if (state.connection == "attached") colors.text else colors.muted,
                    modifier = Modifier.testTag("terminal_connection_state"),
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (state.connection == "attached") {
                    PillButton(
                        text = "Disconnect",
                        onClick = onDisconnect,
                        testTag = "terminal_disconnect",
                    )
                }
                if (state.connection == "detached" || state.connection == "exited") {
                    PillButton(
                        text = if (state.connection == "detached") "Reconnect" else "Reopen",
                        onClick = onReconnect,
                        style = PillStyle.Active,
                        testTag = "terminal_reconnect",
                    )
                }
                PillButton(
                    text = "Close",
                    onClick = onCloseActive,
                    testTag = "terminal_close_active",
                )
            }
        }
        Hairline()
        if (state.message != null) {
            InfoBanner(
                message = state.message,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                testTag = "terminal_active_message",
            )
        }
        if (state.error != null) {
            ErrorBanner(
                message = state.error,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                onRetry = onClearError,
                retryLabel = "Dismiss",
                testTag = "terminal_active_error",
            )
        }
        BoxWithConstraints(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(Color(0xFF080808))
                .testTag("terminal_output"),
        ) {
            val density = LocalDensity.current
            val cols = with(density) { (maxWidth / 7.4.dp).toInt() }.coerceIn(20, 300)
            val rows = with(density) { (maxHeight / 16.dp).toInt() }.coerceIn(5, 200)
            LaunchedEffect(cols, rows) {
                onResize(cols, rows)
            }
            val scroll = rememberScrollState()
            val lines = state.terminalLines.ifEmpty { listOf(TerminalLine("", TerminalStyle())) }
            LaunchedEffect(lines.size) {
                scroll.animateScrollTo(scroll.maxValue)
            }
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(scroll)
                    .padding(10.dp),
            ) {
                lines.forEach { line ->
                    val style = TextStyle(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        fontWeight = if (line.style.bold) FontWeight.Bold else FontWeight.Normal,
                        color = ansiColor(line.style.foreground),
                    )
                    Text(
                        text = line.text.ifEmpty { " " },
                        style = style,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (state.connection == "waiting" || state.connection == "connecting") {
                    Text(
                        text = if (state.connection == "waiting") "Waiting for approval on the remote device…" else "Connecting…",
                        style = TaildotsStyles.mono,
                        color = Color(0xFF8A8A86),
                        modifier = Modifier.testTag("terminal_waiting"),
                    )
                }
            }
        }
        if (state.connection == "attached") {
            TerminalInput(
                ctrlArmed = ctrlArmed,
                onToggleCtrl = { ctrlArmed = !ctrlArmed },
                onSend = { text ->
                    if (ctrlArmed && text.isNotEmpty()) {
                        latestOnCtrl(text.first())
                        ctrlArmed = false
                    } else if (text.isNotEmpty()) {
                        latestOnInput(text + "\r")
                    } else {
                        onKey(TerminalKey.Enter)
                    }
                },
                onKey = { key ->
                    ctrlArmed = false
                    onKey(key)
                },
            )
        }
    }
}

@Composable
private fun TerminalInput(
    ctrlArmed: Boolean,
    onToggleCtrl: () -> Unit,
    onSend: (String) -> Unit,
    onKey: (TerminalKey) -> Unit,
) {
    val colors = LocalTaildotsColors.current
    var fieldValue by remember { mutableStateOf("") }
    val submit = {
        val text = fieldValue
        fieldValue = ""
        onSend(text)
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.canvas)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            BasicTextField(
                value = fieldValue,
                onValueChange = { fieldValue = it.replace("\n", "") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    autoCorrectEnabled = false,
                    keyboardType = KeyboardType.Ascii,
                    imeAction = ImeAction.Send,
                ),
                keyboardActions = KeyboardActions(onSend = { submit() }),
                textStyle = TaildotsStyles.mono.copy(color = colors.text),
                cursorBrush = androidx.compose.ui.graphics.SolidColor(colors.text),
                modifier = Modifier
                    .weight(1f)
                    .background(colors.field, RoundedCornerShape(50))
                    .border(1.dp, colors.line, RoundedCornerShape(50))
                    .padding(horizontal = 14.dp, vertical = 10.dp)
                    .testTag("terminal_input"),
                decorationBox = { inner ->
                    Box(contentAlignment = Alignment.CenterStart) {
                        if (fieldValue.isEmpty()) {
                            Text(
                                text = if (ctrlArmed) "Ctrl + next key…" else "Type a command",
                                style = TaildotsStyles.bodySmall,
                                color = colors.muted,
                            )
                        }
                        inner()
                    }
                },
            )
            KeyPill("Send", onClick = { submit() }, testTag = "terminal_key_enter")
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            KeyPill("Esc", onClick = { onKey(TerminalKey.Escape) }, testTag = "terminal_key_esc")
            KeyPill("Tab", onClick = { onKey(TerminalKey.Tab) }, testTag = "terminal_key_tab")
            KeyPill(
                "Ctrl",
                onClick = onToggleCtrl,
                active = ctrlArmed,
                testTag = "terminal_key_ctrl",
            )
            KeyPill("←", onClick = { onKey(TerminalKey.ArrowLeft) }, testTag = "terminal_key_left")
            KeyPill("↑", onClick = { onKey(TerminalKey.ArrowUp) }, testTag = "terminal_key_up")
            KeyPill("↓", onClick = { onKey(TerminalKey.ArrowDown) }, testTag = "terminal_key_down")
            KeyPill("→", onClick = { onKey(TerminalKey.ArrowRight) }, testTag = "terminal_key_right")
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            KeyPill("^C", onClick = { onKey(TerminalKey.CtrlC) }, testTag = "terminal_key_ctrl_c")
            KeyPill("^D", onClick = { onKey(TerminalKey.CtrlD) }, testTag = "terminal_key_ctrl_d")
            KeyPill("^L", onClick = { onKey(TerminalKey.CtrlL) }, testTag = "terminal_key_ctrl_l")
            KeyPill("^Z", onClick = { onKey(TerminalKey.CtrlZ) }, testTag = "terminal_key_ctrl_z")
            KeyPill("Bksp", onClick = { onKey(TerminalKey.Backspace) }, testTag = "terminal_key_backspace")
        }
    }
}

@Composable
private fun RowScope.KeyPill(
    label: String,
    onClick: () -> Unit,
    active: Boolean = false,
    testTag: String,
) {
    val colors = LocalTaildotsColors.current
    val shape = RoundedCornerShape(50)
    Box(
        modifier = Modifier
            .heightIn(min = 40.dp)
            .weight(1f)
            .testTag(testTag)
            .background(if (active) colors.buttonActive else colors.buttonBase, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = TaildotsStyles.button,
            color = if (active) colors.buttonActiveInk else colors.buttonInk,
            maxLines = 1,
        )
    }
}
