package com.allient.folio

internal fun Char.isAsciiLetter() = this in 'a'..'z' || this in 'A'..'Z'

/** Parses boundaries only. Each cell is tokenized recursively with the same document budget. */
internal object CoachMathGrid {
    data class Grid(
        val kind: String, val cells: List<List<String>>, val alignment: String, val rules: List<Int>,
        val left: String, val right: String, val end: Int,
    )
    private val open = Regex("""(?:\\left\s*(\\[a-zA-Z]+|\\[\{\}|]|[.()\{\}\[\]|])\s*)?\\begin\s*\{([A-Za-z]+\*?)\}""")
    private val close = Regex("""\\end\s*\{([A-Za-z]+\*?)\}""")
    private val rightFence = Regex("""\s*\\right\s*(\\[a-zA-Z]+|\\[\{\}|]|[.()\{\}\[\]|])""")
    private val columnFormat = Regex("""\s*\{([lcr|\s]+)\}""")
    private val spacing = Regex("""\s*\[[+\-.\d ]{1,12}(?:pt|ex|em|mm|cm|px)?\]""")
    private val families = setOf("matrix","pmatrix","bmatrix","Bmatrix","vmatrix","Vmatrix","smallmatrix",
        "array","cases","dcases","rcases","aligned","align","split","gather","gathered","equation")
    private fun fence(s: String) = when (s) {
        "." -> ""
        "\\lbrace","\\{" -> "{"
        "\\rbrace","\\}" -> "}"
        "\\vert","\\lvert","\\rvert" -> "|"
        "\\Vert","\\lVert","\\rVert","\\|" -> "‖"
        "\\langle" -> "⟨"
        "\\rangle" -> "⟩"
        else -> s
    }

    fun read(src: String, start: Int): Grid? {
        val match = open.matchAt(src, start) ?: return null
        val name = match.groupValues[2]
        val kind = name.removeSuffix("*")
        require(kind in families)
        var i = match.range.last + 1
        var align = ""
        val rules = mutableListOf<Int>()
        if (kind == "array") {
            val spec = requireNotNull(columnFormat.matchAt(src,i))
            for (ch in spec.groupValues[1]) {
                if (ch == '|') rules += align.length else if (!ch.isWhitespace()) align += ch
                require(align.length <= 32 && rules.size <= 32)
            }
            require(align.isNotEmpty())
            i = spec.range.last + 1
        }
        val rows = mutableListOf<List<String>>()
        var row = mutableListOf<String>()
        var first = i
        var braces = 0
        var repairedBreak = false
        var cells = 0
        fun cell() {
            require(++cells <= 256 && row.size < 32)
            row += src.substring(first, i).trim()
        }
        fun line() {
            cell()
            if (row.any { it.isNotBlank() } || row.size > 1) rows += row
            require(rows.size <= 48)
            row = mutableListOf()
        }
        val nested = ArrayDeque<String>()
        while (i < src.length) {
            val c = src[i]
            val top = braces == 0 && nested.isEmpty()
            if (c == '&' && top) {
                cell()
                first = ++i
                continue
            }
            if (c == '{') braces++
            if (c == '}') require(--braces >= 0)
            if (c != '\\') { i++; continue }
            val next = src.getOrNull(i + 1) ?: break
            if (next == 'b') {
                val begin = open.matchAt(src,i)
                if (begin != null) {
                    require(nested.size < 16)
                    nested.addLast(begin.groupValues[2])
                    i = begin.range.last + 1
                    continue
                }
            }
            if (next == 'e') {
                val end = close.matchAt(src,i)
                if (end != null) {
                    if (nested.isNotEmpty()) {
                        require(nested.removeLast() == end.groupValues[1])
                        i = end.range.last + 1
                        continue
                    }
                    require(top && end.groupValues[1] == name)
                    line()
                    require(rows.isNotEmpty())
                    val count = rows.maxOf { it.size }
                    if (repairedBreak || kind.endsWith("matrix")) require(rows.all { it.size == count })
                    if (kind == "array") require(rows.all { it.size == align.length })
                    var after = end.range.last + 1
                    val (left,right) = if (match.groupValues[1].isNotEmpty()) {
                        val closing = requireNotNull(rightFence.matchAt(src, after))
                        after = closing.range.last + 1
                        fence(match.groupValues[1]) to fence(closing.groupValues[1])
                    } else when (kind) {
                        "pmatrix" -> "(" to ")"
                        "bmatrix" -> "[" to "]"
                        "Bmatrix" -> "{" to "}"
                        "vmatrix" -> "|" to "|"
                        "Vmatrix" -> "‖" to "‖"
                        "cases","dcases" -> "{" to ""
                        "rcases" -> "" to "}"
                        else -> "" to ""
                    }
                    if (align.isEmpty()) align = when (kind) {
                        "cases","dcases","rcases" -> "l".repeat(count)
                        "aligned","align","split" -> "rl".repeat((count + 1) / 2)
                        else -> "c".repeat(count)
                    }
                    return Grid(kind, rows, align, rules, left, right, after)
                }
            }
            val cr = src.startsWith("\\cr",i) && src.getOrNull(i+3)?.isAsciiLetter() != true
            // A legacy JSON string sometimes reduced a row break to a single slash.
            // Only accept an otherwise impossible command before a numeric next row.
            val weak = next in "0123456789+-−" && row.isNotEmpty() && i > first && src[i-1] != '^'
            if (top && (next == '\\' || cr || weak)) {
                if (weak) repairedBreak = true
                line()
                i += when { weak -> 1; cr -> 3; else -> 2 }
                if (!weak) spacing.matchAt(src,i)?.let { i = it.range.last + 1 }
                first = i
            } else i += 2 // escaped ampersand, brace or first character of a command
        }
        throw IllegalArgumentException("Unclosed math environment")
    }

    private val bracketMatrix = Regex("""\[\s*\[[^\[\]\n]{1,256}\](?:\s*,\s*\[[^\[\]\n]{1,256}\]){1,31}\s*\]""")
    fun bracketed(src: String, start: Int): Grid? {
        val m = bracketMatrix.matchAt(src,start) ?: return null
        val rows = Regex("""\[([^\[\]]+)\]""").findAll(m.value).map {
            it.groupValues[1].split(',').map(String::trim)
        }.toList()
        val columns = rows.first().size
        if (columns !in 1..32 || rows.size * columns > 256 || rows.any { it.size != columns } ||
            rows.flatten().any { it.isBlank() || it.any { c -> c in "{}()" } }) return null
        return Grid("bmatrix", rows, "c".repeat(columns), emptyList(), "[", "]", m.range.last+1)
    }
}
