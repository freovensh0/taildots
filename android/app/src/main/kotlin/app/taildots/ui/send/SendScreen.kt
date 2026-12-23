package app.taildots.ui.send

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.taildots.R
import app.taildots.core.Attachment
import app.taildots.core.Device
import app.taildots.core.OutboxItem
import app.taildots.presentation.send.SendUiState
import app.taildots.ui.Formatting
import app.taildots.ui.components.EmptyState
import app.taildots.ui.components.ErrorBanner
import app.taildots.ui.components.GrantBadges
import app.taildots.ui.components.Hairline
import app.taildots.ui.components.InfoBanner
import app.taildots.ui.components.PillButton
import app.taildots.ui.components.PillStyle
import app.taildots.ui.components.QuietProgressBar
import app.taildots.ui.components.QuietTextField
import app.taildots.ui.components.SectionLabel
import app.taildots.ui.theme.LocalTaildotsColors
import app.taildots.ui.theme.TaildotsStyles

@Composable
fun SendScreen(
    state: SendUiState,
    onTextChange: (String) -> Unit,
    onPickImage: () -> Unit,
    onPickFile: () -> Unit,
    onClearAttachment: () -> Unit,
    onToggleTarget: (String) -> Unit,
    onSelectAllTargets: () -> Unit,
    onSend: () -> Unit,
    onCancelOutbox: (String) -> Unit,
    onRetryOutbox: (String) -> Unit,
    onDismissMessage: () -> Unit,
    onClearError: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalTaildotsColors.current
    val selectedCount = state.activeSelectedIds.size
    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("send_screen"),
    ) {
        SectionLabel("Compose")
        Spacer(Modifier.height(4.dp))
        Text(text = "Send", style = TaildotsStyles.title, color = colors.text)
        Spacer(Modifier.height(16.dp))

        if (state.message != null) {
            InfoBanner(message = state.message, testTag = "send_message")
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                PillButton(text = "Dismiss", onClick = onDismissMessage, testTag = "send_message_dismiss")
            }
            Spacer(Modifier.height(8.dp))
        }
        if (state.error != null) {
            ErrorBanner(
                message = state.error,
                onRetry = null,
                testTag = "send_error",
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                PillButton(text = "Dismiss", onClick = onClearError, testTag = "send_error_dismiss")
            }
            Spacer(Modifier.height(8.dp))
        }

        SectionLabel("Message")
        Spacer(Modifier.height(8.dp))
        QuietTextField(
            value = state.text,
            onValueChange = onTextChange,
            placeholder = "Write a message",
            enabled = !state.sending,
            singleLine = false,
            minLines = 4,
            maxLines = 8,
            testTag = "send_text",
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = "Text only. Attach a file below to send a file instead.",
            style = TaildotsStyles.bodySmall,
            color = colors.muted,
        )
        Spacer(Modifier.height(16.dp))

        SectionLabel("Attachment")
        Spacer(Modifier.height(8.dp))
        if (state.attachment != null) {
            AttachmentCard(
                attachment = state.attachment,
                enabled = !state.sending,
                onRemove = onClearAttachment,
            )
            Spacer(Modifier.height(12.dp))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PillButton(
                text = if (state.importing) "Reading…" else "Image",
                onClick = onPickImage,
                enabled = !state.importing && !state.sending,
                icon = R.drawable.ic_image,
                testTag = "send_pick_image",
            )
            PillButton(
                text = "File",
                onClick = onPickFile,
                enabled = !state.importing && !state.sending,
                icon = R.drawable.ic_attach,
                testTag = "send_pick_file",
            )
        }
        Text(
            text = "Images and files are copied to the app cache before sending. Maximum file size is 10 GB.",
            style = TaildotsStyles.bodySmall,
            color = colors.muted,
            modifier = Modifier.padding(top = 8.dp),
        )

        Spacer(Modifier.height(24.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SectionLabel("Send to", modifier = Modifier.weight(1f))
            Text(
                text = "${state.targets.size} AVAILABLE",
                style = TaildotsStyles.label,
                color = colors.muted,
            )
        }
        Spacer(Modifier.height(8.dp))
        if (state.loading && state.targets.isEmpty()) {
            Text(
                text = "Loading devices…",
                style = TaildotsStyles.bodySmall,
                color = colors.muted,
                modifier = Modifier.testTag("send_targets_loading"),
            )
        } else if (state.targets.isEmpty()) {
            InfoBanner(
                message = "No devices can receive items yet. Pair a device with the Send grant enabled.",
                testTag = "send_no_targets",
            )
        } else {
            state.targets.forEach { device ->
                val selected = device.nodeId in state.selectedIds
                TargetRow(
                    device = device,
                    selected = selected,
                    enabled = !state.sending,
                    onToggle = { onToggleTarget(device.nodeId) },
                )
                Spacer(Modifier.height(8.dp))
            }
            if (state.targets.size > 1) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    PillButton(
                        text = "Select all",
                        onClick = onSelectAllTargets,
                        enabled = !state.sending,
                        testTag = "send_select_all",
                    )
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        PillButton(
            text = when {
                state.sending -> "Sending…"
                state.importing -> "Reading file…"
                state.attachment != null -> "Send file"
                else -> "Send"
            },
            onClick = onSend,
            enabled = state.canSend,
            style = PillStyle.Active,
            modifier = Modifier.fillMaxWidth(),
            testTag = "send_button",
        )
        if (selectedCount > 0) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = "Will send to $selectedCount ${if (selectedCount == 1) "device" else "devices"}.",
                style = TaildotsStyles.bodySmall,
                color = colors.muted,
            )
        }

        Spacer(Modifier.height(24.dp))
        Hairline()
        Spacer(Modifier.height(24.dp))
        SectionLabel("Outbox")
        Spacer(Modifier.height(8.dp))
        if (state.outbox.isEmpty()) {
            EmptyState(
                title = "No transfers yet",
                body = "Queued sends appear here with per-device progress. You can cancel pending sends or retry failed ones.",
                testTag = "outbox_empty",
            )
        } else {
            state.outbox.forEach { item ->
                OutboxRow(
                    item = item,
                    busy = item.id in state.busyOutboxIds,
                    onCancel = { onCancelOutbox(item.id) },
                    onRetry = { onRetryOutbox(item.id) },
                )
                Spacer(Modifier.height(12.dp))
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun AttachmentCard(
    attachment: Attachment,
    enabled: Boolean,
    onRemove: () -> Unit,
) {
    val colors = LocalTaildotsColors.current
    val shape = RoundedCornerShape(8.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.panel, shape)
            .border(1.dp, colors.line, shape)
            .padding(12.dp)
            .testTag("send_attachment"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            painter = painterResource(if (attachment.isImage) R.drawable.ic_image else R.drawable.ic_file),
            contentDescription = null,
            tint = colors.text,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = attachment.name,
                style = TaildotsStyles.body,
                color = colors.text,
            )
            Text(
                text = "${Formatting.kindLabel(attachment.kind)} · ${Formatting.bytes(attachment.size)}",
                style = TaildotsStyles.meta,
                color = colors.muted,
            )
        }
        PillButton(
            text = "Remove",
            onClick = onRemove,
            enabled = enabled,
            testTag = "send_attachment_remove",
        )
    }
}

@Composable
private fun TargetRow(
    device: Device,
    selected: Boolean,
    enabled: Boolean,
    onToggle: () -> Unit,
) {
    val colors = LocalTaildotsColors.current
    val shape = RoundedCornerShape(8.dp)
    val fill = if (selected) colors.raised else colors.panel
    val borderColor = if (selected) colors.text else colors.line
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("send_target_${device.nodeId}")
            .clip(shape)
            .background(fill, shape)
            .border(1.dp, borderColor, shape)
            .toggleable(
                value = selected,
                enabled = enabled,
                role = Role.Checkbox,
                onValueChange = { onToggle() },
            )
            .heightIn(min = 52.dp)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            painter = painterResource(if (selected) R.drawable.ic_check else R.drawable.ic_devices),
            contentDescription = if (selected) "Selected" else "Not selected",
            tint = if (selected) colors.text else colors.muted,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = Formatting.peerDisplay(device.name),
                style = TaildotsStyles.body,
                color = colors.text,
            )
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = if (device.online) "ONLINE" else "OFFLINE",
                    style = TaildotsStyles.label,
                    color = colors.muted,
                )
                Spacer(Modifier.width(8.dp))
                GrantBadges(grants = device.grants)
            }
        }
    }
}

@Composable
private fun OutboxRow(
    item: OutboxItem,
    busy: Boolean,
    onCancel: () -> Unit,
    onRetry: () -> Unit,
) {
    val colors = LocalTaildotsColors.current
    val shape = RoundedCornerShape(8.dp)
    val progress = Formatting.outboxProgress(item)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("outbox_item_${item.id}")
            .background(colors.panel, shape)
            .border(1.dp, colors.line, shape)
            .padding(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = Formatting.peerDisplay(item.targetName),
                    style = TaildotsStyles.body,
                    color = colors.text,
                )
                Text(
                    text = buildString {
                        append(Formatting.kindLabel(item.kind))
                        append(" · ")
                        append(item.name ?: "Text")
                        if (item.size > 0) {
                            append(" · ")
                            append(Formatting.bytes(item.size))
                        }
                    },
                    style = TaildotsStyles.meta,
                    color = colors.muted,
                )
            }
            Text(
                text = Formatting.outboxStatus(item.status),
                style = TaildotsStyles.label,
                color = if (item.status == "failed" || item.status == "denied") colors.signal else colors.text,
                modifier = Modifier.testTag("outbox_status_${item.id}"),
            )
        }
        Spacer(Modifier.height(8.dp))
        QuietProgressBar(progress = progress, modifier = Modifier.fillMaxWidth())
        if (item.error != null) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = item.error,
                style = TaildotsStyles.bodySmall,
                color = colors.signal,
            )
        }
        val canCancel = Formatting.canCancelOutbox(item.status)
        val canRetry = Formatting.canRetryOutbox(item.status)
        if (canCancel || canRetry) {
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                if (canCancel) {
                    PillButton(
                        text = if (busy) "Cancelling…" else "Cancel",
                        onClick = onCancel,
                        enabled = !busy,
                        testTag = "outbox_cancel_${item.id}",
                    )
                }
                if (canRetry) {
                    Spacer(Modifier.width(8.dp))
                    PillButton(
                        text = if (busy) "Retrying…" else "Retry",
                        onClick = onRetry,
                        enabled = !busy,
                        style = PillStyle.Active,
                        testTag = "outbox_retry_${item.id}",
                    )
                }
            }
        }
    }
}
