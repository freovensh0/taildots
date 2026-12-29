package app.taildots.ui.components

import androidx.annotation.DrawableRes
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.taildots.ui.theme.LocalAnimationsEnabled
import app.taildots.ui.theme.LocalTaildotsColors
import app.taildots.ui.theme.TaildotsStyles

enum class PillStyle {
    Idle,
    Active,
    Signal,
}

@Composable
fun PillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    style: PillStyle = PillStyle.Idle,
    @DrawableRes icon: Int? = null,
    testTag: String? = null,
) {
    val colors = LocalTaildotsColors.current
    val motion = LocalAnimationsEnabled.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled && motion) 0.97f else 1f,
        animationSpec = tween(durationMillis = if (motion) 150 else 0),
        label = "pillPress",
    )
    val baseFill = when (style) {
        PillStyle.Idle -> if (pressed && enabled) colors.buttonBasePressed else colors.buttonBase
        PillStyle.Active -> colors.buttonActive
        PillStyle.Signal -> colors.signal
    }
    val baseContent = when (style) {
        PillStyle.Idle -> colors.buttonInk
        PillStyle.Active -> colors.buttonActiveInk
        PillStyle.Signal -> colors.signalInk
    }
    val fill = if (enabled) baseFill else colors.buttonDisabled
    val content = if (enabled) baseContent else colors.buttonDisabledInk
    val shape = RoundedCornerShape(50)
    val tagged = if (testTag != null) modifier.testTag(testTag) else modifier
    Row(
        modifier = tagged
            .heightIn(min = 44.dp)
            .scale(scale)
            .clip(shape)
            .background(fill)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (icon != null) {
            Icon(
                painter = painterResource(icon),
                contentDescription = null,
                tint = content,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(8.dp))
        }
        Text(
            text = text,
            style = TaildotsStyles.button,
            color = content,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun IconPillButton(
    @DrawableRes icon: Int,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    style: PillStyle = PillStyle.Idle,
    testTag: String? = null,
) {
    val colors = LocalTaildotsColors.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val fill = when {
        !enabled -> colors.buttonDisabled
        style == PillStyle.Active -> colors.buttonActive
        style == PillStyle.Signal -> colors.signal
        pressed -> colors.buttonBasePressed
        else -> colors.buttonBase
    }
    val content = when {
        !enabled -> colors.buttonDisabledInk
        style == PillStyle.Active -> colors.buttonActiveInk
        style == PillStyle.Signal -> colors.signalInk
        else -> colors.buttonInk
    }
    val shape = RoundedCornerShape(50)
    val tagged = if (testTag != null) modifier.testTag(testTag) else modifier
    Box(
        modifier = tagged
            .size(44.dp)
            .clip(shape)
            .background(fill)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = painterResource(icon),
            contentDescription = contentDescription,
            tint = content,
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
fun PillToggle(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    testTag: String? = null,
) {
    val colors = LocalTaildotsColors.current
    val fill = when {
        !enabled -> colors.buttonDisabled
        checked -> colors.buttonActive
        else -> colors.buttonBase
    }
    val content = when {
        !enabled -> colors.buttonDisabledInk
        checked -> colors.buttonActiveInk
        else -> colors.buttonInk
    }
    val shape = RoundedCornerShape(50)
    val tagged = if (testTag != null) modifier.testTag(testTag) else modifier
    Row(
        modifier = tagged
            .heightIn(min = 44.dp)
            .clip(shape)
            .background(fill)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            style = TaildotsStyles.button,
            color = content,
            modifier = Modifier.weight(1f, fill = false),
        )
        Spacer(Modifier.width(16.dp))
        Text(
            text = if (checked) "ON" else "OFF",
            style = TaildotsStyles.label,
            color = content,
        )
    }
}

@Composable
fun QuietProgressBar(
    progress: Float,
    modifier: Modifier = Modifier,
    trackColor: Color = LocalTaildotsColors.current.line,
    fillColor: Color = LocalTaildotsColors.current.text,
) {
    val safe = progress.coerceIn(0f, 1f)
    androidx.compose.foundation.layout.Box(
        modifier = modifier
            .height(2.dp)
            .background(trackColor),
        contentAlignment = Alignment.CenterStart,
    ) {
        androidx.compose.foundation.layout.Box(
            modifier = Modifier
                .fillMaxWidth(safe)
                .height(2.dp)
                .background(fillColor),
        )
    }
}

@Composable
fun SmallDot(color: Color, modifier: Modifier = Modifier) {
    androidx.compose.foundation.layout.Box(
        modifier = modifier
            .size(6.dp)
            .clip(RoundedCornerShape(50))
            .background(color),
    )
}
