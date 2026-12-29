package app.taildots.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import app.taildots.ui.theme.LocalTaildotsColors
import app.taildots.ui.theme.TaildotsStyles

@Composable
fun QuietTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    singleLine: Boolean = true,
    minLines: Int = 1,
    maxLines: Int = if (singleLine) 1 else 6,
    error: String? = null,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    bordered: Boolean = true,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    testTag: String? = null,
) {
    val colors = LocalTaildotsColors.current
    val shape = RoundedCornerShape(8.dp)
    val borderColor = if (error != null) colors.signal else colors.line
    val fieldModifier = if (testTag != null) Modifier.fillMaxWidth().testTag(testTag) else Modifier.fillMaxWidth()
    Column(modifier = modifier) {
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = fieldModifier,
            enabled = enabled,
            singleLine = singleLine,
            minLines = minLines,
            maxLines = maxLines,
            textStyle = TaildotsStyles.body.copy(
                color = if (enabled) colors.text else colors.muted,
            ),
            cursorBrush = SolidColor(colors.text),
            visualTransformation = visualTransformation,
            keyboardOptions = keyboardOptions,
            keyboardActions = keyboardActions,
            decorationBox = { innerTextField ->
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .then(
                            if (bordered) {
                                Modifier
                                    .background(if (enabled) colors.field else colors.raised, shape)
                                    .border(1.dp, borderColor, shape)
                            } else {
                                Modifier
                            },
                        )
                        .padding(horizontal = if (bordered) 16.dp else 0.dp, vertical = 12.dp),
                ) {
                    if (value.isEmpty()) {
                        Text(
                            text = placeholder,
                            style = TaildotsStyles.body,
                            color = colors.muted,
                        )
                    }
                    innerTextField()
                }
            },
        )
        if (error != null) {
            Text(
                text = error,
                style = TaildotsStyles.bodySmall,
                color = colors.signal,
                modifier = Modifier.padding(start = 4.dp, top = 4.dp),
            )
        }
    }
}
