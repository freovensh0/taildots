package app.taildots.presentation.terminal

data class TerminalStyle(
    val foreground: Int = -1,
    val background: Int = -1,
    val bold: Boolean = false,
)

data class TerminalLine(
    val text: String,
    val style: TerminalStyle = TerminalStyle(),
)

class AnsiParser(maxLines: Int = MAX_LINES, maxColumns: Int = MAX_COLUMNS) {
    private val maxLines = maxLines
    private val maxColumns = maxColumns
    private val lines = ArrayDeque<MutableList<TerminalStyle>>()
    private val chars = ArrayDeque<MutableList<Char>>()
    private var current = StringBuilder()
    private var currentStyles = ArrayList<TerminalStyle>()
    private var row = 0
    private var col = 0
    private var style = TerminalStyle()
    private var state = 0
    private val params = StringBuilder()

    init {
        clear()
    }

    fun clear() {
        lines.clear()
        chars.clear()
        current = StringBuilder()
        currentStyles = ArrayList()
        row = 0
        col = 0
        style = TerminalStyle()
        state = 0
        params.clear()
        appendLine()
    }

    fun feed(data: ByteArray) {
        val text = data.decodeToString()
        for (ch in text) {
            consume(ch)
        }
    }

    private fun appendLine() {
        lines.addLast(mutableListOf(style))
        chars.addLast(mutableListOf(' '))
        while (lines.size > maxLines) {
            lines.removeFirst()
            chars.removeFirst()
        }
    }

    private fun consume(ch: Char) {
        when (state) {
            0 -> when (ch) {
                '\u001b' -> state = 1
                '\r' -> col = 0
                '\n' -> newline()
                '\b' -> if (col > 0) col--
                '\t' -> col = minOf(maxColumns - 1, (col / 8 + 1) * 8)
                else -> if (ch >= ' ' || ch == '\u00a0') putChar(ch)
            }
            1 -> when (ch) {
                '[' -> {
                    state = 2
                    params.clear()
                }
                ']' -> state = 3
                else -> state = 0
            }
            2 -> {
                if (ch in '@'..'~') {
                    handleCsi(ch, params.toString())
                    state = 0
                } else if (params.length < 64) {
                    params.append(ch)
                }
            }
            3 -> {
                if (ch == '\u0007' || ch == '\u001b') state = 0
            }
        }
    }

    private fun putChar(ch: Char) {
        val r = row.coerceAtMost(chars.lastIndex)
        val line = chars[r]
        while (line.size <= col) {
            line.add(' ')
            lines[r].add(TerminalStyle())
        }
        if (col < maxColumns) {
            line[col] = ch
            lines[r][col] = style
        }
        col++
        if (col >= maxColumns) {
            col = 0
            newline()
        }
    }

    private fun newline() {
        row++
        col = 0
        if (row >= chars.size) {
            appendLine()
            row = chars.lastIndex
        }
    }

    private fun handleCsi(final: Char, raw: String) {
        val clean = raw.trimStart('?', '>')
        val parts = clean.split(';').map { it.toIntOrNull() ?: 0 }
        when (final) {
            'm' -> applySgr(parts)
            'J' -> if (parts.firstOrNull() == 2 || parts.firstOrNull() == 3) clear()
            'K' -> {
                val r = row.coerceAtMost(chars.lastIndex)
                val line = chars[r]
                val from = if (parts.firstOrNull() == 2) 0 else col
                val to = if (parts.firstOrNull() == 0) line.size else if (parts.firstOrNull() == 2) line.size else col
                if (parts.firstOrNull() == 2) {
                    line.clear()
                    lines[r].clear()
                    col = 0
                } else {
                    for (i in from until minOf(to, line.size)) {
                        line[i] = ' '
                        lines[r][i] = TerminalStyle()
                    }
                }
            }
            'H', 'f' -> {
                row = ((parts.getOrNull(0) ?: 1).coerceAtLeast(1) - 1).coerceAtMost(chars.lastIndex)
                col = ((parts.getOrNull(1) ?: 1).coerceAtLeast(1) - 1).coerceAtMost(maxColumns - 1)
            }
            'A' -> row = (row - (parts.firstOrNull()?.takeIf { it > 0 } ?: 1)).coerceAtLeast(0)
            'B' -> row = (row + (parts.firstOrNull()?.takeIf { it > 0 } ?: 1)).coerceAtMost(chars.lastIndex)
            'C' -> col = (col + (parts.firstOrNull()?.takeIf { it > 0 } ?: 1)).coerceAtMost(maxColumns - 1)
            'D' -> col = (col - (parts.firstOrNull()?.takeIf { it > 0 } ?: 1)).coerceAtLeast(0)
            'G' -> col = ((parts.firstOrNull() ?: 1).coerceAtLeast(1) - 1).coerceAtMost(maxColumns - 1)
            'd' -> row = ((parts.firstOrNull() ?: 1).coerceAtLeast(1) - 1).coerceAtMost(chars.lastIndex)
            'P' -> {
                val r = row.coerceAtMost(chars.lastIndex)
                val n = parts.firstOrNull()?.takeIf { it > 0 } ?: 1
                val line = chars[r]
                if (col < line.size) {
                    repeat(n) {
                        if (col < line.size) {
                            line.removeAt(col)
                            lines[r].removeAt(col)
                        }
                    }
                }
            }
        }
    }

    private fun applySgr(parts: List<Int>) {
        if (parts.isEmpty() || (parts.size == 1 && parts[0] == 0)) {
            style = TerminalStyle()
            return
        }
        var i = 0
        var fg = style.foreground
        var bg = style.background
        var bold = style.bold
        while (i < parts.size) {
            val code = parts[i]
            when {
                code == 0 -> {
                    fg = -1
                    bg = -1
                    bold = false
                }
                code == 1 -> bold = true
                code == 22 -> bold = false
                code in 30..37 -> fg = code - 30
                code in 90..97 -> fg = code - 90 + 8
                code == 39 -> fg = -1
                code in 40..47 -> bg = code - 40
                code in 100..107 -> bg = code - 100 + 8
                code == 49 -> bg = -1
                code == 38 && i + 2 < parts.size && parts[i + 1] == 5 -> {
                    fg = parts[i + 2].coerceIn(0, 255)
                    i += 2
                }
                code == 48 && i + 2 < parts.size && parts[i + 1] == 5 -> {
                    bg = parts[i + 2].coerceIn(0, 255)
                    i += 2
                }
            }
            i++
        }
        style = TerminalStyle(foreground = fg, background = bg, bold = bold)
    }

    fun lines(): List<TerminalLine> {
        val out = ArrayList<TerminalLine>(chars.size)
        for (i in chars.indices) {
            val text = chars[i].toCharArray().concatToString().trimEnd()
            val lastStyle = lines[i].lastOrNull() ?: TerminalStyle()
            val firstStyle = lines[i].firstOrNull() ?: lastStyle
            val uniform = lines[i].all { it == firstStyle }
            out.add(
                TerminalLine(
                    text = text,
                    style = if (uniform) firstStyle else TerminalStyle(),
                ),
            )
        }
        return out
    }

    fun styledLines(): List<Pair<Char, TerminalStyle>> {
        val flat = ArrayList<Pair<Char, TerminalStyle>>()
        for (i in chars.indices) {
            val line = chars[i]
            for (j in line.indices) {
                flat.add(line[j] to (lines[i].getOrNull(j) ?: TerminalStyle()))
            }
            flat.add('\n' to TerminalStyle())
        }
        return flat
    }

    fun plainText(): String = lines().joinToString("\n") { it.text }

    companion object {
        const val MAX_LINES = 5000
        const val MAX_COLUMNS = 400
    }
}
