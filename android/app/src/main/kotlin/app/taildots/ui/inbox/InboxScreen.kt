package app.taildots.ui.inbox

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.taildots.R
import app.taildots.core.InboxItem
import app.taildots.presentation.inbox.InboxSegment
import app.taildots.presentation.inbox.InboxUiState
import app.taildots.ui.Formatting
import app.taildots.ui.components.DotMatrixTitle
import app.taildots.ui.components.EmptyState
import app.taildots.ui.components.ErrorBanner
import app.taildots.ui.components.Hairline
import app.taildots.ui.components.IconPillButton
import app.taildots.ui.components.InfoBanner
import app.taildots.ui.components.LoadingState
import app.taildots.ui.components.PillButton
import app.taildots.ui.components.PillStyle
import app.taildots.ui.components.PillToggle
import app.taildots.ui.components.QuietCard
import app.taildots.ui.components.SectionLabel
import app.taildots.ui.theme.LocalTaildotsColors
import app.taildots.ui.theme.TaildotsStyles

@Composable
fun InboxScreen(
    state: InboxUiState,
    onSelectSegment: (InboxSegment) -> Unit,
    onRefresh: () -> Unit,
    onCopyText: (InboxItem) -> Unit,
    onOpenItem: (InboxItem) -> Unit,
    onShareItem: (InboxItem) -> Unit,
    onDeleteItem: (InboxItem) -> Unit,
    onDismissMessage: () -> Unit,
    onClearError: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalTaildotsColors.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("inbox_screen"),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            DotMatrixTitle(
                text = "Inbox",
                modifier = Modifier.weight(1f),
            )
            IconPillButton(
                icon = R.drawable.ic_refresh,
                contentDescription = if (state.refreshing) "Refreshing inbox" else "Refresh inbox",
                onClick = onRefresh,
                enabled = !state.refreshing,
                testTag = "inbox_refresh",
            )
        }
        Spacer(Modifier.height(16.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PillToggle(
                label = "Received ${state.receivedCount}",
                checked = state.segment == InboxSegment.Received,
                onCheckedChange = { onSelectSegment(InboxSegment.Received) },
                modifier = Modifier.weight(1f),
                testTag = "inbox_segment_received",
            )
            PillToggle(
                label = "Sent ${state.sentCount}",
                checked = state.segment == InboxSegment.Sent,
                onCheckedChange = { onSelectSegment(InboxSegment.Sent) },
                modifier = Modifier.weight(1f),
                testTag = "inbox_segment_sent",
            )
        }
        Spacer(Modifier.height(10.dp))
        Text(
            text = "Items expire after 30 days.",
            style = TaildotsStyles.meta,
            color = colors.muted,
            modifier = Modifier.testTag("inbox_expiry_notice"),
        )
        Spacer(Modifier.height(10.dp))

        if (state.message != null) {
            InfoBanner(message = state.message, testTag = "inbox_message")
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                PillButton(text = "Dismiss", onClick = onDismissMessage, testTag = "inbox_message_dismiss")
            }
            Spacer(Modifier.height(6.dp))
        }
        if (state.error != null) {
            ErrorBanner(
                message = state.error,
                onRetry = onRefresh,
                testTag = "inbox_error",
            )
            Spacer(Modifier.height(6.dp))
            if (state.items.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                    PillButton(text = "Dismiss", onClick = onClearError, testTag = "inbox_error_dismiss")
                }
            }
            Spacer(Modifier.height(6.dp))
        }

        if (state.loading && state.items.isEmpty()) {
            LoadingState(label = "Loading inbox", testTag = "inbox_loading")
        } else {
            val visible = state.visibleItems
            if (visible.isEmpty()) {
                if (state.segment == InboxSegment.Received) {
                    EmptyState(
                        title = "Nothing received yet",
                        body = "Items from paired devices land here. Keep the background connection on to receive while the app is closed.",
                        testTag = "inbox_empty_received",
                    )
                } else {
                    EmptyState(
                        title = "Nothing sent yet",
                        body = "Sends from the Send tab appear here with delivery status.",
                        testTag = "inbox_empty_sent",
                    )
                }
            } else {
                QuietCard(contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
                    visible.forEachIndexed { index, item ->
                        InboxRow(
                            item = item,
                            busy = item.id in state.busyIds,
                            onCopy = { onCopyText(item) },
                            onOpen = { onOpenItem(item) },
                            onShare = { onShareItem(item) },
                            onDelete = { onDeleteItem(item) },
                        )
                        if (index < visible.lastIndex) {
                            Hairline(modifier = Modifier.padding(horizontal = 16.dp))
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun InboxRow(
    item: InboxItem,
    busy: Boolean,
    onCopy: () -> Unit,
    onOpen: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit,
) {
    val colors = LocalTaildotsColors.current
    val shape = RoundedCornerShape(8.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("inbox_item_${item.id}")
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                painter = painterResource(
                    when (item.kind) {
                        "image" -> R.drawable.ic_image
                        "text" -> R.drawable.ic_inbox
                        else -> R.drawable.ic_file
                    },
                ),
                contentDescription = null,
                tint = colors.text,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(8.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = Formatting.peerDisplay(item.peerName),
                    style = TaildotsStyles.body,
                    color = colors.text,
                )
                Text(
                    text = buildString {
                        append(Formatting.kindLabel(item.kind))
                        append(" · ")
                        append(Formatting.timestamp(item.createdAt))
                        if (item.kind != "text" && item.size > 0) {
                            append(" · ")
                            append(Formatting.bytes(item.size))
                        }
                    },
                    style = TaildotsStyles.meta,
                    color = colors.muted,
                )
            }
            if (item.status.isNotBlank() && item.status != "done" && item.status != "received") {
                Box(
                    modifier = Modifier
                        .background(if (item.status == "failed" || item.status == "denied") colors.signal else colors.raised, RoundedCornerShape(4.dp))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = Formatting.outboxStatus(item.status),
                        style = TaildotsStyles.label,
                        color = if (item.status == "failed" || item.status == "denied") colors.signalInk else colors.text,
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        if (item.isText) {
            val body = item.text.orEmpty()
            if (body.isNotEmpty()) {
                Text(
                    text = body,
                    style = TaildotsStyles.body,
                    color = colors.text,
                    maxLines = 6,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(colors.panel, shape)
                        .border(1.dp, colors.line, shape)
                        .padding(12.dp),
                )
                Spacer(Modifier.height(8.dp))
            }
        } else {
            Text(
                text = item.name ?: "File",
                style = TaildotsStyles.body,
                color = colors.text,
            )
            Spacer(Modifier.height(8.dp))
        }
        if (item.error != null) {
            Text(
                text = item.error,
                style = TaildotsStyles.bodySmall,
                color = colors.signal,
                modifier = Modifier.padding(bottom = 8.dp),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (item.isText) {
                PillButton(
                    text = if (busy) "Copying…" else "Copy",
                    onClick = onCopy,
                    enabled = !busy,
                    icon = R.drawable.ic_copy,
                    style = PillStyle.Active,
                    testTag = "inbox_copy_${item.id}",
                )
            } else {
                PillButton(
                    text = "Open",
                    onClick = onOpen,
                    enabled = !busy,
                    icon = R.drawable.ic_open,
                    testTag = "inbox_open_${item.id}",
                )
                PillButton(
                    text = "Share",
                    onClick = onShare,
                    enabled = !busy,
                    icon = R.drawable.ic_share,
                    testTag = "inbox_share_${item.id}",
                )
            }
            PillButton(
                text = if (busy) "Working…" else "Delete",
                onClick = onDelete,
                enabled = !busy,
                icon = R.drawable.ic_delete,
                testTag = "inbox_delete_${item.id}",
            )
        }
    }
}
