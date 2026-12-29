package app.taildots.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.taildots.ui.theme.LocalTaildotsColors

object DotMatrixFont {
    private val glyphs: Map<Char, List<String>> = mapOf(
        'A' to listOf("01110", "10001", "10001", "11111", "10001", "10001", "10001"),
        'B' to listOf("11110", "10001", "10001", "11110", "10001", "10001", "11110"),
        'C' to listOf("01110", "10001", "10000", "10000", "10000", "10001", "01110"),
        'D' to listOf("11110", "10001", "10001", "10001", "10001", "10001", "11110"),
        'E' to listOf("11111", "10000", "10000", "11110", "10000", "10000", "11111"),
        'F' to listOf("11111", "10000", "10000", "11110", "10000", "10000", "10000"),
        'G' to listOf("01110", "10001", "10000", "10111", "10001", "10001", "01110"),
        'H' to listOf("10001", "10001", "10001", "11111", "10001", "10001", "10001"),
        'I' to listOf("11111", "00100", "00100", "00100", "00100", "00100", "11111"),
        'J' to listOf("00111", "00010", "00010", "00010", "00010", "10010", "01100"),
        'K' to listOf("10001", "10010", "10100", "11000", "10100", "10010", "10001"),
        'L' to listOf("10000", "10000", "10000", "10000", "10000", "10000", "11111"),
        'M' to listOf("10001", "11011", "10101", "10101", "10001", "10001", "10001"),
        'N' to listOf("10001", "11001", "10101", "10011", "10001", "10001", "10001"),
        'O' to listOf("01110", "10001", "10001", "10001", "10001", "10001", "01110"),
        'P' to listOf("11110", "10001", "10001", "11110", "10000", "10000", "10000"),
        'Q' to listOf("01110", "10001", "10001", "10001", "10101", "10010", "01101"),
        'R' to listOf("11110", "10001", "10001", "11110", "10100", "10010", "10001"),
        'S' to listOf("01111", "10000", "10000", "01110", "00001", "00001", "11110"),
        'T' to listOf("11111", "00100", "00100", "00100", "00100", "00100", "00100"),
        'U' to listOf("10001", "10001", "10001", "10001", "10001", "10001", "01110"),
        'V' to listOf("10001", "10001", "10001", "10001", "10001", "01010", "00100"),
        'W' to listOf("10001", "10001", "10001", "10101", "10101", "11011", "10001"),
        'X' to listOf("10001", "10001", "01010", "00100", "01010", "10001", "10001"),
        'Y' to listOf("10001", "10001", "01010", "00100", "00100", "00100", "00100"),
        'Z' to listOf("11111", "00001", "00010", "00100", "01000", "10000", "11111"),
        '0' to listOf("01110", "10001", "10011", "10101", "11001", "10001", "01110"),
        '1' to listOf("00100", "01100", "00100", "00100", "00100", "00100", "01110"),
        '2' to listOf("01110", "10001", "00001", "00010", "00100", "01000", "11111"),
        '3' to listOf("11110", "00001", "00001", "01110", "00001", "00001", "11110"),
        '4' to listOf("00010", "00110", "01010", "10010", "11111", "00010", "00010"),
        '5' to listOf("11111", "10000", "11110", "00001", "00001", "10001", "01110"),
        '6' to listOf("00110", "01000", "10000", "11110", "10001", "10001", "01110"),
        '7' to listOf("11111", "00001", "00010", "00100", "01000", "01000", "01000"),
        '8' to listOf("01110", "10001", "10001", "01110", "10001", "10001", "01110"),
        '9' to listOf("01110", "10001", "10001", "01111", "00001", "00010", "01100"),
        ':' to listOf("00000", "00100", "00100", "00000", "00100", "00100", "00000"),
        '/' to listOf("00001", "00010", "00010", "00100", "01000", "01000", "10000"),
        '-' to listOf("00000", "00000", "00000", "11111", "00000", "00000", "00000"),
        '.' to listOf("00000", "00000", "00000", "00000", "00000", "01100", "01100"),
        ' ' to listOf("00000", "00000", "00000", "00000", "00000", "00000", "00000"),
    )

    private val blank = List(7) { "00000" }

    fun glyph(char: Char): List<String> = glyphs[char.uppercaseChar()] ?: blank
}

@Composable
fun DotMatrixTitle(
    text: String,
    modifier: Modifier = Modifier,
    maxUnit: Dp = 4.6.dp,
) {
    val colors = LocalTaildotsColors.current
    val normalized = text.uppercase()
    val chars = normalized.length.coerceAtLeast(1)
    BoxWithConstraints(modifier = modifier) {
        val unit = (maxWidth / (chars * 6f)).coerceAtMost(maxUnit)
        val width = unit * chars * 6f - unit
        val height = unit * 7f
        Canvas(
            modifier = Modifier
                .width(width)
                .height(height)
                .semantics {
                    contentDescription = text
                    this[SemanticsProperties.Text] = listOf(AnnotatedString(text))
                },
        ) {
            val unitPx = unit.toPx()
            val activeRadius = unitPx * 0.31f
            val inactiveRadius = unitPx * 0.17f
            normalized.forEachIndexed { charIndex, char ->
                val glyph = DotMatrixFont.glyph(char)
                val charLeft = charIndex * 6f * unitPx
                for (row in 0..6) {
                    val bits = glyph[row]
                    for (col in 0..4) {
                        if (char == ' ') continue
                        val active = bits[col] == '1'
                        val cx = charLeft + col * unitPx + unitPx / 2f
                        val cy = row * unitPx + unitPx / 2f
                        drawCircle(
                            color = if (active) colors.text else colors.line.copy(alpha = 0.55f),
                            radius = if (active) activeRadius else inactiveRadius,
                            center = Offset(cx, cy),
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun DotMatrixDisplay(
    lines: List<String>,
    contentDescription: String,
    modifier: Modifier = Modifier,
    activeColor: Color = LocalTaildotsColors.current.text,
    inactiveColor: Color = LocalTaildotsColors.current.line,
) {
    val normalized = lines.map { it.uppercase() }.filter { it.isNotEmpty() }
    val maxChars = normalized.maxOfOrNull { it.length } ?: 1
    val rowCount = normalized.size.coerceAtLeast(1) * 7 + (normalized.size.coerceAtLeast(1) - 1) * 2
    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .semantics { this.contentDescription = contentDescription },
    ) {
        val unit = matrixUnit(maxWidth.value, maxChars, rowCount)
        val dotDiameter = unit * 0.62f
        val height = unit * rowCount.toFloat() + 4.dp
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(height),
        ) {
            val unitPx = unit.toPx()
            val dotPx = dotDiameter.toPx()
            val charWidth = unitPx * 6f
            val lineHeight = unitPx * 9f
            val totalHeight = if (normalized.isEmpty()) 0f else (normalized.size - 1) * lineHeight + unitPx * 7f
            val startY = (size.height - totalHeight) / 2f
            normalized.forEachIndexed { lineIndex, line ->
                val lineWidth = line.length * charWidth - unitPx
                val startX = (size.width - lineWidth) / 2f
                val lineTop = startY + lineIndex * lineHeight
                line.forEachIndexed { charIndex, char ->
                    val glyph = DotMatrixFont.glyph(char)
                    val charLeft = startX + charIndex * charWidth
                    for (row in 0..6) {
                        val bits = glyph[row]
                        for (col in 0..4) {
                            if (char == ' ') continue
                            val cx = charLeft + col * unitPx + unitPx / 2f
                            val cy = lineTop + row * unitPx + unitPx / 2f
                            val active = bits[col] == '1'
                            drawCircle(
                                color = if (active) activeColor else inactiveColor.copy(alpha = 0.55f),
                                radius = dotPx / 2f,
                                center = Offset(cx, cy),
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun matrixUnit(availableWidth: Float, maxChars: Int, rowCount: Int): Dp {
    val byWidth = availableWidth / (maxChars * 6f + 1f)
    val byHeight = 58f / (rowCount + 1f)
    return byWidth.coerceAtMost(byHeight).coerceIn(1.6f, 4.2f).dp
}
