package app.taildots.ui.theme

import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import android.provider.Settings

@Immutable
data class TaildotsColors(
    val canvas: Color,
    val panel: Color,
    val raised: Color,
    val line: Color,
    val text: Color,
    val muted: Color,
    val buttonBase: Color,
    val buttonBasePressed: Color,
    val buttonInk: Color,
    val buttonActive: Color,
    val buttonActiveInk: Color,
    val buttonDisabled: Color,
    val buttonDisabledInk: Color,
    val signal: Color,
    val signalInk: Color,
    val field: Color,
)

val DarkColors = TaildotsColors(
    canvas = Color(0xFF080808),
    panel = Color(0xFF111111),
    raised = Color(0xFF1A1A1A),
    line = Color(0xFF2E2E2E),
    text = Color(0xFFF4F4F2),
    muted = Color(0xFF8A8A86),
    buttonBase = Color(0xFF1C1C1C),
    buttonBasePressed = Color(0xFF272727),
    buttonInk = Color(0xFFE8E8E5),
    buttonActive = Color(0xFFF2F2F2),
    buttonActiveInk = Color(0xFF0A0A0A),
    buttonDisabled = Color(0xFF161616),
    buttonDisabledInk = Color(0xFF5A5A57),
    signal = Color(0xFFD81F26),
    signalInk = Color(0xFFFFFFFF),
    field = Color(0xFF111111),
)

val LightColors = TaildotsColors(
    canvas = Color(0xFFF5F5F5),
    panel = Color(0xFFFFFFFF),
    raised = Color(0xFFEEEEEE),
    line = Color(0xFFD6D6D6),
    text = Color(0xFF0A0A0A),
    muted = Color(0xFF666666),
    buttonBase = Color(0xFFE2E2E2),
    buttonBasePressed = Color(0xFFD4D4D4),
    buttonInk = Color(0xFF0A0A0A),
    buttonActive = Color(0xFF0A0A0A),
    buttonActiveInk = Color(0xFFF5F5F5),
    buttonDisabled = Color(0xFFECECEC),
    buttonDisabledInk = Color(0xFFA0A0A0),
    signal = Color(0xFFD81F26),
    signalInk = Color(0xFFFFFFFF),
    field = Color(0xFFFFFFFF),
)

val LocalTaildotsColors = staticCompositionLocalOf { DarkColors }
val LocalAnimationsEnabled = staticCompositionLocalOf { true }

object TaildotsStyles {
    val title = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Thin,
        fontSize = 34.sp,
        lineHeight = 40.sp,
    )
    val heading = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Light,
        fontSize = 22.sp,
        lineHeight = 28.sp,
    )
    val body = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 16.sp,
        lineHeight = 23.sp,
    )
    val bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    )
    val button = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 18.sp,
    )
    val label = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 14.sp,
        letterSpacing = 1.2.sp,
    )
    val meta = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 16.sp,
    )
    val mono = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 18.sp,
    )
    val dotMatrix = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 1.sp,
    )
}

val TaildotsTypography = Typography(
    headlineLarge = TaildotsStyles.title,
    headlineSmall = TaildotsStyles.heading,
    bodyLarge = TaildotsStyles.body,
    bodyMedium = TaildotsStyles.bodySmall,
    labelLarge = TaildotsStyles.button,
)

@Composable
fun TaildotsTheme(
    darkTheme: Boolean = androidx.compose.foundation.isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val animationsEnabled = remember(context) {
        runCatching {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            ) > 0f
        }.getOrDefault(true)
    }
    val colors = if (darkTheme) DarkColors else LightColors
    val colorScheme = if (darkTheme) {
        androidx.compose.material3.darkColorScheme(
            primary = colors.buttonActive,
            onPrimary = colors.buttonActiveInk,
            secondary = colors.buttonBase,
            onSecondary = colors.buttonInk,
            background = colors.canvas,
            onBackground = colors.text,
            surface = colors.panel,
            onSurface = colors.text,
            surfaceVariant = colors.raised,
            onSurfaceVariant = colors.muted,
            outline = colors.line,
            error = colors.signal,
            onError = colors.signalInk,
        )
    } else {
        androidx.compose.material3.lightColorScheme(
            primary = colors.buttonActive,
            onPrimary = colors.buttonActiveInk,
            secondary = colors.buttonBase,
            onSecondary = colors.buttonInk,
            background = colors.canvas,
            onBackground = colors.text,
            surface = colors.panel,
            onSurface = colors.text,
            surfaceVariant = colors.raised,
            onSurfaceVariant = colors.muted,
            outline = colors.line,
            error = colors.signal,
            onError = colors.signalInk,
        )
    }
    val selection = TextSelectionColors(
        handleColor = colors.text,
        backgroundColor = colors.text.copy(alpha = 0.25f),
    )
    CompositionLocalProvider(
        LocalTaildotsColors provides colors,
        LocalAnimationsEnabled provides animationsEnabled,
        LocalTextSelectionColors provides selection,
    ) {
        androidx.compose.material3.MaterialTheme(
            colorScheme = colorScheme,
            typography = TaildotsTypography,
            content = content,
        )
    }
}
