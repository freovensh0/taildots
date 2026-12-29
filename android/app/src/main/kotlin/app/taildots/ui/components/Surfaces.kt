package app.taildots.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import app.taildots.core.Grants
import app.taildots.ui.theme.LocalTaildotsColors
import app.taildots.ui.theme.TaildotsStyles

@Composable
fun ScreenHeader(
    title: String,
    modifier: Modifier = Modifier,
) {
    DotMatrixTitle(text = title, modifier = modifier.fillMaxWidth())
}

@Composable
fun QuietCard(
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(16.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = LocalTaildotsColors.current
    val shape = RoundedCornerShape(12.dp)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(colors.panel, shape)
            .border(1.dp, colors.line, shape)
            .padding(contentPadding),
        content = content,
    )
}

@Composable
fun SectionLabel(
    text: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = text.uppercase(),
        style = TaildotsStyles.label,
        color = LocalTaildotsColors.current.muted,
        modifier = modifier,
    )
}

@Composable
fun Hairline(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(LocalTaildotsColors.current.line),
    )
}

@Composable
fun StatusDot(
    color: Color,
    label: String,
    modifier: Modifier = Modifier,
) {
    val colors = LocalTaildotsColors.current
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .background(color, RoundedCornerShape(50)),
        )
        Spacer(Modifier.width(8.dp))
        Text(text = label.uppercase(), style = TaildotsStyles.label, color = colors.text)
    }
}

@Composable
fun GrantBadges(
    grants: Grants,
    modifier: Modifier = Modifier,
) {
    val colors = LocalTaildotsColors.current
    val items = buildList {
        if (grants.send) add("SEND")
        if (grants.clipboard) add("CLIPBOARD")
        if (grants.shell) add("SHELL")
    }
    Row(modifier = modifier, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (items.isEmpty()) {
            Badge(text = "NO GRANTS", active = false)
        } else {
            items.forEach { Badge(text = it, active = true) }
        }
    }
}

@Composable
private fun Badge(text: String, active: Boolean) {
    val colors = LocalTaildotsColors.current
    val shape = RoundedCornerShape(4.dp)
    Box(
        modifier = Modifier
            .border(1.dp, if (active) colors.line else colors.line.copy(alpha = 0.6f), shape)
            .padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        Text(
            text = text,
            style = TaildotsStyles.label,
            color = if (active) colors.text else colors.muted,
        )
    }
}

@Composable
fun ErrorBanner(
    message: String,
    modifier: Modifier = Modifier,
    onRetry: (() -> Unit)? = null,
    retryLabel: String = "Retry",
    testTag: String = "error_banner",
) {
    val colors = LocalTaildotsColors.current
    val shape = RoundedCornerShape(8.dp)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .testTag(testTag)
            .background(colors.panel, shape)
            .border(1.dp, colors.line, shape)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SmallDot(colors.signal)
        Spacer(Modifier.width(12.dp))
        Text(
            text = message,
            style = TaildotsStyles.bodySmall,
            color = colors.text,
            modifier = Modifier.weight(1f),
        )
        if (onRetry != null) {
            Spacer(Modifier.width(12.dp))
            PillButton(text = retryLabel, onClick = onRetry)
        }
    }
}

@Composable
fun InfoBanner(
    message: String,
    modifier: Modifier = Modifier,
    testTag: String = "info_banner",
) {
    val colors = LocalTaildotsColors.current
    val shape = RoundedCornerShape(8.dp)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .testTag(testTag)
            .background(colors.panel, shape)
            .border(1.dp, colors.line, shape)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = message, style = TaildotsStyles.bodySmall, color = colors.text)
    }
}

@Composable
fun QuietDialog(
    title: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = LocalTaildotsColors.current
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp),
            shape = RoundedCornerShape(8.dp),
            color = colors.panel,
            contentColor = colors.text,
            tonalElevation = 0.dp,
            shadowElevation = 0.dp,
            border = BorderStroke(1.dp, colors.line),
        ) {
            Column(
                modifier = Modifier
                    .padding(24.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                Text(text = title, style = TaildotsStyles.heading, color = colors.text)
                Spacer(Modifier.height(16.dp))
                content()
                Spacer(Modifier.height(24.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically,
                    content = actions,
                )
            }
        }
    }
}

@Composable
fun ListRow(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 16.dp),
        content = content,
    )
}

@Composable
fun EmptyState(
    title: String,
    body: String,
    modifier: Modifier = Modifier,
    testTag: String = "empty_state",
) {
    val colors = LocalTaildotsColors.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag(testTag)
            .padding(vertical = 32.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(text = title, style = TaildotsStyles.heading, color = colors.text)
        Text(text = body, style = TaildotsStyles.bodySmall, color = colors.muted)
    }
}

@Composable
fun LoadingState(
    label: String,
    modifier: Modifier = Modifier,
    testTag: String = "loading_state",
) {
    val colors = LocalTaildotsColors.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag(testTag)
            .padding(vertical = 32.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(text = label.uppercase(), style = TaildotsStyles.label, color = colors.muted)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(colors.line),
        )
        Box(
            modifier = Modifier
                .fillMaxWidth(0.45f)
                .height(1.dp)
                .background(colors.line),
        )
    }
}

@Composable
fun KeyValueRow(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
) {
    val colors = LocalTaildotsColors.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 32.dp)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = label.uppercase(), style = TaildotsStyles.label, color = colors.muted, modifier = Modifier.weight(1f))
        Text(text = value, style = TaildotsStyles.meta, color = colors.text)
    }
}
