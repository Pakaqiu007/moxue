package com.allient.folio

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.RelativeSizeSpan
import android.text.style.ReplacementSpan
import android.text.style.StyleSpan
import android.text.style.SubscriptSpan
import android.text.style.SuperscriptSpan
import androidx.compose.foundation.Canvas as ComposeCanvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path as ComposePath
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

internal enum class MathRunStyle { PLAIN, SUB, SUP, BOLD }
internal data class MathRun(val text: String, val style: MathRunStyle = MathRunStyle.PLAIN)

internal sealed interface MathSegment {
    data class Run(val text: String, val style: MathRunStyle = MathRunStyle.PLAIN) : MathSegment
    data class Fraction(val num: List<MathRun>, val den: List<MathRun>) : MathSegment
    data class Sqrt(val body: List<MathRun>, val index: String? = null) : MathSegment
}

/**
 * Pure-Kotlin LaTeX & mathematical notation renderer for AI Coach UI.
 * Supports true 2D stacked fractions (`\frac{a}{b}` and math slash fractions like `e/(2 - ln x_n)`,
 * `e/x_{n+1}`, `dy/dx`, `x/2`), horizontal-overbar square roots (`\sqrt{4-x^2}`), subscripts/superscripts
 * (`x_{n+1}`, `x_n`, `x^2`, `e^{-x}`), Greek letters, and calculus/logic symbols across:
 * - [formatMathSpannable] (Android StaticLayout canvas bubbles via ReplacementSpan)
 * - [CoachFormulaText] (Compose UI via InlineTextContent stacked fractions + BaselineShift)
 * - [formatMathPlain] (Unicode math text for pasted InkText and diagram canvas labels)
 */
internal object CoachMathText {
    private val SYMBOLS = mapOf(
        "alpha" to "α", "beta" to "β", "gamma" to "γ", "delta" to "δ",
        "epsilon" to "ε", "varepsilon" to "ε", "zeta" to "ζ", "eta" to "η",
        "theta" to "θ", "vartheta" to "ϑ", "iota" to "ι", "kappa" to "κ",
        "lambda" to "λ", "mu" to "μ", "nu" to "ν", "xi" to "ξ",
        "pi" to "π", "varpi" to "ϖ", "rho" to "ρ", "varrho" to "ϱ",
        "sigma" to "σ", "varsigma" to "ς", "tau" to "τ", "upsilon" to "υ",
        "phi" to "φ", "varphi" to "φ", "chi" to "χ", "psi" to "ψ", "omega" to "ω",
        "Gamma" to "Γ", "Delta" to "Δ", "Theta" to "Θ", "Lambda" to "Λ",
        "Xi" to "Ξ", "Pi" to "Π", "Sigma" to "Σ", "Upsilon" to "Υ",
        "Phi" to "Φ", "Psi" to "Ψ", "Omega" to "Ω",
        "cdot" to "·", "cdots" to "…", "ldots" to "…", "dots" to "…",
        "times" to "×", "div" to "÷", "pm" to "±", "mp" to "∓",
        "le" to "≤", "leq" to "≤", "leqslant" to "≤",
        "ge" to "≥", "geq" to "≥", "geqslant" to "≥",
        "ne" to "≠", "neq" to "≠", "approx" to "≈", "equiv" to "≡",
        "sim" to "∼", "simeq" to "≃", "cong" to "≅", "propto" to "∝",
        "infty" to "∞", "to" to "→", "rightarrow" to "→", "leftarrow" to "←",
        "leftrightarrow" to "↔", "Rightarrow" to "⇒", "implies" to "⇒",
        "Leftarrow" to "⇐", "Leftrightarrow" to "⇔", "iff" to "⇔", "mapsto" to "↦",
        "forall" to "∀", "exists" to "∃", "nexists" to "∄",
        "in" to "∈", "notin" to "∉", "ni" to "∋",
        "subset" to "⊂", "subseteq" to "⊆", "supset" to "⊃", "supseteq" to "⊇",
        "cup" to "∪", "cap" to "∩", "setminus" to "∖",
        "emptyset" to "∅", "varnothing" to "∅",
        "partial" to "∂", "nabla" to "∇",
        "int" to "∫", "iint" to "∬", "iiint" to "∭", "oint" to "∮",
        "sum" to "∑", "prod" to "∏",
        "angle" to "∠", "triangle" to "△", "perp" to "⊥", "parallel" to "∥",
        "circ" to "°", "degree" to "°", "prime" to "′",
        "because" to "∵", "therefore" to "∴",
        "neg" to "¬", "land" to "∧", "lor" to "∨",
        "mid" to "∣", "Vert" to "‖",
        "quad" to " ", "qquad" to "  ", "enspace" to " ", "thinspace" to " ",
    )

    private val FUNCTIONS = setOf(
        "arcsin", "arccos", "arctan", "arccot",
        "sin", "cos", "tan", "cot", "sec", "csc",
        "sinh", "cosh", "tanh", "coth",
        "ln", "log", "lg", "exp", "lim", "limsup", "liminf",
        "max", "min", "sup", "inf", "det", "arg", "gcd", "lcm", "deg", "mod",
    )

    private val UNICODE_SUB = mapOf(
        '0' to '₀', '1' to '₁', '2' to '₂', '3' to '₃', '4' to '₄',
        '5' to '₅', '6' to '₆', '7' to '₇', '8' to '₈', '9' to '₉',
        '+' to '₊', '-' to '₋', '−' to '₋', '=' to '₌', '(' to '₍', ')' to '₎',
        'a' to 'ₐ', 'e' to 'ₑ', 'h' to 'ₕ', 'i' to 'ᵢ', 'j' to 'ⱼ', 'k' to 'ₖ',
        'l' to 'ₗ', 'm' to 'ₘ', 'n' to 'ₙ', 'o' to 'ₒ', 'p' to 'ₚ', 'r' to 'ᵣ',
        's' to 'ₛ', 't' to 'ₜ', 'u' to 'ᵤ', 'v' to 'ᵥ', 'x' to 'ₓ',
    )

    private val UNICODE_SUP = mapOf(
        '0' to '⁰', '1' to '¹', '2' to '²', '3' to '³', '4' to '⁴',
        '5' to '⁵', '6' to '⁶', '7' to '⁷', '8' to '⁸', '9' to '⁹',
        '+' to '⁺', '-' to '⁻', '−' to '⁻', '=' to '⁼', '(' to '⁽', ')' to '⁾',
        'n' to 'ⁿ', 'i' to 'ⁱ', 'a' to 'ᵃ', 'b' to 'ᵇ', 'c' to 'ᶜ', 'd' to 'ᵈ',
        'e' to 'ᵉ', 'f' to 'ᶠ', 'g' to 'ᵍ', 'h' to 'ʰ', 'j' to 'ʲ', 'k' to 'ᵏ',
        'm' to 'ᵐ', 'o' to 'ᵒ', 'p' to 'ᵖ', 'r' to 'ʳ', 's' to 'ˢ', 't' to 'ᵗ',
        'u' to 'ᵘ', 'v' to 'ᵛ', 'w' to 'ʷ', 'x' to 'ˣ', 'y' to 'ʸ', 'z' to 'ᶻ',
    )

    /** Parse into 2D segments (stacked fractions, square-root bars, and styled runs). */
    fun parseSegments(raw: String): List<MathSegment> {
        if (raw.isEmpty()) return emptyList()
        val out = mutableListOf<MathSegment>()
        emitSegments(raw, 0, raw.length, MathRunStyle.PLAIN, out, allow2d = true)
        return promoteSlashFractions(mergeSegments(out))
    }

    /** Parse into flat styled runs (used for numerator/denominator interiors & plain Unicode output). */
    fun parseRuns(raw: String): List<MathRun> {
        if (raw.isEmpty()) return emptyList()
        val out = mutableListOf<MathSegment>()
        emitSegments(raw, 0, raw.length, MathRunStyle.PLAIN, out, allow2d = false)
        return mergeRuns(out.filterIsInstance<MathSegment.Run>().map { MathRun(it.text, it.style) })
    }

    private fun mergeRuns(runs: List<MathRun>): List<MathRun> {
        if (runs.size <= 1) return runs.filter { it.text.isNotEmpty() }
        val merged = mutableListOf<MathRun>()
        for (r in runs) {
            if (r.text.isEmpty()) continue
            val last = merged.lastOrNull()
            if (last != null && last.style == r.style) {
                merged[merged.lastIndex] = last.copy(text = last.text + r.text)
            } else {
                merged += r
            }
        }
        return merged
    }

    private fun mergeSegments(segs: List<MathSegment>): List<MathSegment> {
        val merged = mutableListOf<MathSegment>()
        for (s in segs) {
            if (s is MathSegment.Run) {
                if (s.text.isEmpty()) continue
                val last = merged.lastOrNull()
                if (last is MathSegment.Run && last.style == s.style) {
                    merged[merged.lastIndex] = last.copy(text = last.text + s.text)
                } else {
                    merged += s
                }
            } else {
                merged += s
            }
        }
        return merged
    }

    private fun readGroup(src: String, pos: Int, end: Int): Pair<String, Int>? {
        var i = pos
        while (i < end && src[i] == ' ') i++
        if (i >= end) return null
        if (src[i] == '{') {
            var depth = 0
            val start = i + 1
            while (i < end) {
                val c = src[i]
                if (c == '\\' && i + 1 < end) { i += 2; continue }
                if (c == '{') depth++
                else if (c == '}') {
                    depth--
                    if (depth == 0) return src.substring(start, i) to (i + 1)
                }
                i++
            }
            return src.substring(start, end) to end
        }
        if (src[i] == '\\' && i + 1 < end && src[i + 1].isLetter()) {
            var j = i + 1
            while (j < end && src[j].isLetter()) j++
            return src.substring(i, j) to j
        }
        return src.substring(i, i + 1) to (i + 1)
    }

    private fun readBracketGroup(src: String, pos: Int, end: Int): Pair<String, Int>? {
        var i = pos
        while (i < end && src[i] == ' ') i++
        if (i >= end || src[i] != '[') return null
        var depth = 0
        val start = i + 1
        while (i < end) {
            val c = src[i]
            if (c == '[') depth++
            else if (c == ']') {
                depth--
                if (depth == 0) return src.substring(start, i) to (i + 1)
            }
            i++
        }
        return null
    }

    private fun isAtomic(text: String): Boolean {
        val t = text.trim()
        if (t.isEmpty()) return true
        if (t.length <= 2 && t.none { it in "+-−*/=<>≤≥ " }) return true
        val body = t.removePrefix("√").removePrefix("∛")
        if (body.length >= 2 && body.first() == '(' && body.last() == ')') {
            var depth = 0
            var wrapsAll = true
            for (idx in body.indices) {
                when (body[idx]) {
                    '(' -> depth++
                    ')' -> {
                        depth--
                        if (depth == 0 && idx < body.lastIndex) { wrapsAll = false; break }
                    }
                }
            }
            if (wrapsAll && depth == 0) return true
        }
        return t.all { it.isLetterOrDigit() || it == '.' || it in "αβγδεζηθικλμνξπρστυφχψωΔΣΠΩ√∛" }
    }

    private fun runsToPlain(runs: List<MathRun>): String = buildString {
        for (r in runs) {
            when (r.style) {
                MathRunStyle.SUB -> append(mapUnicode(r.text, UNICODE_SUB, "_"))
                MathRunStyle.SUP -> append(mapUnicode(r.text, UNICODE_SUP, "^"))
                else -> append(r.text)
            }
        }
    }

    private fun mapUnicode(text: String, table: Map<Char, Char>, fallbackPrefix: String): String {
        val sb = StringBuilder(text.length)
        for (ch in text) {
            if (ch == ' ') continue
            val mapped = table[ch] ?: return "$fallbackPrefix($text)"
            sb.append(mapped)
        }
        return if (sb.isNotEmpty()) sb.toString() else ""
    }

    private fun emitSegments(
        src: String,
        start: Int,
        end: Int,
        style: MathRunStyle,
        out: MutableList<MathSegment>,
        allow2d: Boolean,
    ) {
        var i = start
        val buf = StringBuilder()
        fun flush() {
            if (buf.isNotEmpty()) {
                out += MathSegment.Run(buf.toString(), style)
                buf.clear()
            }
        }

        while (i < end) {
            val c = src[i]

            if (c == '*' && i + 1 < end && src[i + 1] == '*') {
                val close = src.indexOf("**", i + 2)
                if (close in (i + 2) until end) {
                    flush()
                    emitSegments(src, i + 2, close, if (style == MathRunStyle.PLAIN) MathRunStyle.BOLD else style, out, allow2d)
                    i = close + 2
                    continue
                }
            }

            if (c == '$') {
                val isDouble = i + 1 < end && src[i + 1] == '$'
                val delim = if (isDouble) "$$" else "$"
                val contentStart = i + delim.length
                val close = src.indexOf(delim, contentStart)
                if (close in contentStart until end) {
                    val inner = src.substring(contentStart, close)
                    val looksLikeCurrency = !isDouble && inner.isNotEmpty() && inner[0].isDigit() &&
                        inner.none { it in "\\^_{}=+-*/()<>αβγπ∞" } && inner.contains(' ')
                    if (!looksLikeCurrency) {
                        flush()
                        emitSegments(src, contentStart, close, style, out, allow2d)
                        i = close + delim.length
                        continue
                    }
                }
                buf.append(c)
                i++
                continue
            }

            if (c == '\\' && i + 1 < end) {
                val next = src[i + 1]
                when (next) {
                    '(', ')', '[', ']' -> { i += 2; continue }
                    '{', '}', '%', '_', '&', '#', '$' -> { buf.append(next); i += 2; continue }
                    '|' -> { buf.append('‖'); i += 2; continue }
                    ',', ';', ':', ' ' -> { buf.append(' '); i += 2; continue }
                    '!' -> { i += 2; continue }
                    '\\' -> { buf.append('\n'); i += 2; continue }
                }
                if (next.isLetter()) {
                    var j = i + 1
                    while (j < end && src[j].isLetter()) j++
                    val cmd = src.substring(i + 1, j)
                    when (cmd) {
                        "left", "right", "big", "Big", "bigg", "Bigg", "displaystyle", "textstyle", "limits", "nolimits" -> {
                            i = j
                            if (i < end && src[i] == '.') i++
                            continue
                        }
                        "frac", "dfrac", "tfrac", "cfrac" -> {
                            val num = readGroup(src, j, end)
                            val den = num?.let { readGroup(src, it.second, end) }
                            if (num != null && den != null) {
                                flush()
                                val numRuns = parseRuns(num.first)
                                val denRuns = parseRuns(den.first)
                                if (allow2d && numRuns.isNotEmpty() && denRuns.isNotEmpty()) {
                                    out += MathSegment.Fraction(numRuns, denRuns)
                                } else {
                                    val numPlain = runsToPlain(numRuns)
                                    val denPlain = runsToPlain(denRuns)
                                    val wrapNum = !isAtomic(numPlain)
                                    val wrapDen = !isAtomic(denPlain)
                                    if (wrapNum) out += MathSegment.Run("(", style)
                                    numRuns.forEach { out += MathSegment.Run(it.text, if (style == MathRunStyle.PLAIN) it.style else style) }
                                    if (wrapNum) out += MathSegment.Run(")", style)
                                    out += MathSegment.Run("/", style)
                                    if (wrapDen) out += MathSegment.Run("(", style)
                                    denRuns.forEach { out += MathSegment.Run(it.text, if (style == MathRunStyle.PLAIN) it.style else style) }
                                    if (wrapDen) out += MathSegment.Run(")", style)
                                }
                                i = den.second
                                continue
                            }
                        }
                        "sqrt" -> {
                            val opt = readBracketGroup(src, j, end)
                            val argStart = opt?.second ?: j
                            val body = readGroup(src, argStart, end)
                            if (body != null) {
                                flush()
                                val bodyRuns = parseRuns(body.first)
                                val idxText = opt?.let { formatMathPlain(it.first).trim() }?.takeIf { it.isNotEmpty() }
                                if (allow2d && bodyRuns.isNotEmpty()) {
                                    out += MathSegment.Sqrt(bodyRuns, idxText)
                                } else {
                                    if (idxText != null) {
                                        if (idxText == "3") out += MathSegment.Run("∛", style)
                                        else {
                                            out += MathSegment.Run(idxText, if (style == MathRunStyle.PLAIN) MathRunStyle.SUP else style)
                                            out += MathSegment.Run("√", style)
                                        }
                                    } else {
                                        out += MathSegment.Run("√", style)
                                    }
                                    val bodyPlain = runsToPlain(bodyRuns)
                                    val wrap = !isAtomic(bodyPlain)
                                    if (wrap) out += MathSegment.Run("(", style)
                                    bodyRuns.forEach { out += MathSegment.Run(it.text, if (style == MathRunStyle.PLAIN) it.style else style) }
                                    if (wrap) out += MathSegment.Run(")", style)
                                }
                                i = body.second
                                continue
                            }
                        }
                        "text", "mathrm", "mathit", "operatorname", "mathcal", "mathbb", "mathsf" -> {
                            val grp = readGroup(src, j, end)
                            if (grp != null) {
                                flush()
                                emitSegments(grp.first, 0, grp.first.length, style, out, allow2d)
                                i = grp.second
                                continue
                            }
                        }
                        "mathbf", "textbf", "boldsymbol", "bm" -> {
                            val grp = readGroup(src, j, end)
                            if (grp != null) {
                                flush()
                                emitSegments(grp.first, 0, grp.first.length, if (style == MathRunStyle.PLAIN) MathRunStyle.BOLD else style, out, allow2d)
                                i = grp.second
                                continue
                            }
                        }
                        "overline", "bar" -> {
                            val grp = readGroup(src, j, end)
                            if (grp != null) {
                                val inner = formatMathPlain(grp.first)
                                buf.append(inner)
                                if (inner.length == 1) buf.append('\u0304')
                                i = grp.second
                                continue
                            }
                        }
                        "vec" -> {
                            val grp = readGroup(src, j, end)
                            if (grp != null) {
                                val inner = formatMathPlain(grp.first)
                                buf.append(inner)
                                if (inner.length == 1) buf.append('\u20D7')
                                i = grp.second
                                continue
                            }
                        }
                        "hat" -> {
                            val grp = readGroup(src, j, end)
                            if (grp != null) {
                                val inner = formatMathPlain(grp.first)
                                buf.append(inner)
                                if (inner.length == 1) buf.append('\u0302')
                                i = grp.second
                                continue
                            }
                        }
                        else -> {
                            SYMBOLS[cmd]?.let { sym -> buf.append(sym); i = j; continue }
                            if (cmd in FUNCTIONS) { buf.append(cmd); i = j; continue }
                        }
                    }
                    buf.append(cmd)
                    i = j
                    continue
                }
            }

            if (c == '_' && i + 1 < end) {
                val prev = if (i > start) src[i - 1] else ' '
                val next = src[i + 1]
                val isSnakeWord = prev.isLetter() && i >= start + 2 && src[i - 2].isLetter() && next.isLetter() &&
                    (i + 2 < end && src[i + 2].isLetter())
                if (!isSnakeWord && (next == '{' || next.isLetterOrDigit() || next == '\\' || next == '+' || next == '-')) {
                    val grp = readGroup(src, i + 1, end)
                    if (grp != null && grp.first.isNotEmpty()) {
                        flush()
                        val subPlain = formatMathPlain(grp.first)
                        out += MathSegment.Run(subPlain, if (style == MathRunStyle.PLAIN || style == MathRunStyle.BOLD) MathRunStyle.SUB else style)
                        i = grp.second
                        continue
                    }
                }
            }

            if (c == '^' && i + 1 < end) {
                val grp = readGroup(src, i + 1, end)
                if (grp != null && grp.first.isNotEmpty()) {
                    val supPlain = formatMathPlain(grp.first)
                    if (supPlain == "°" || supPlain == "′") {
                        buf.append(supPlain)
                    } else {
                        flush()
                        out += MathSegment.Run(supPlain, if (style == MathRunStyle.PLAIN || style == MathRunStyle.BOLD) MathRunStyle.SUP else style)
                    }
                    i = grp.second
                    continue
                }
            }

            if (c == '{' || c == '}') { i++; continue }

            buf.append(c)
            i++
        }
        flush()
    }

    /**
     * Promotes clear inline math slash fractions like `e/(2 - ln x_n)`, `e/x_{n+1}`, `dy/dx`, `x/2`,
     * `[2(2 - y_n) - exp(y_n)]/(2 - y_n)` into true 2D [MathSegment.Fraction] stacked fractions,
     * while leaving prose slashes (`解答/提示`), URLs, and pure-digit counters (`3/24`) untouched.
     */
    private fun promoteSlashFractions(segments: List<MathSegment>): List<MathSegment> {
        val result = mutableListOf<MathSegment>()
        // Flatten consecutive Run segments into character-indexed styled stream for clean cross-subscript matching
        // (e.g. `e / x_{n+1}` where `x` is PLAIN and `n+1` is SUB).
        var idx = 0
        while (idx < segments.size) {
            if (segments[idx] !is MathSegment.Run) {
                result += segments[idx]
                idx++
                continue
            }
            val runStart = idx
            while (idx < segments.size && segments[idx] is MathSegment.Run) idx++
            val runSlice = segments.subList(runStart, idx).map { it as MathSegment.Run }
            promoteRunsSlashFractions(runSlice, result)
        }
        return mergeSegments(result)
    }

    private data class StyledChar(val ch: Char, val style: MathRunStyle)

    private fun isCjk(c: Char): Boolean = c in '\u3400'..'\u9FFF' || c in '\uF900'..'\uFAFF'
    private fun isMathAtomChar(c: Char): Boolean =
        c.isLetterOrDigit() || c in "αβγδεζηθικλμνξπρστυφχψωΔΣΠΩ√∛π∞.′'"

    private fun promoteRunsSlashFractions(runs: List<MathSegment.Run>, out: MutableList<MathSegment>) {
        val chars = ArrayList<StyledChar>()
        for (r in runs) {
            for (ch in r.text) chars += StyledChar(ch, r.style)
        }
        if (chars.none { it.ch == '/' && it.style == MathRunStyle.PLAIN }) {
            out += runs
            return
        }

        fun sliceToRuns(from: Int, to: Int): List<MathRun> {
            val raw = mutableListOf<MathRun>()
            for (k in from until to) {
                val sc = chars[k]
                val last = raw.lastOrNull()
                if (last != null && last.style == sc.style) raw[raw.lastIndex] = last.copy(text = last.text + sc.ch)
                else raw += MathRun(sc.ch.toString(), sc.style)
            }
            return raw
        }

        fun stripOuterGroup(from: Int, to: Int): Pair<Int, Int> {
            var a = from
            var b = to
            while (a < b && chars[a].ch == ' ') a++
            while (b > a && chars[b - 1].ch == ' ') b--
            if (b - a >= 2) {
                val open = chars[a].ch
                val close = chars[b - 1].ch
                if ((open == '(' && close == ')') || (open == '[' && close == ']')) {
                    var depth = 0
                    var wraps = true
                    for (k in a until b) {
                        val c = chars[k].ch
                        if (c == open) depth++
                        else if (c == close) {
                            depth--
                            if (depth == 0 && k < b - 1) { wraps = false; break }
                        }
                    }
                    if (wraps && depth == 0) return (a + 1) to (b - 1)
                }
            }
            return a to b
        }

        // Find left operand immediately before slashPos
        fun findLeft(slashPos: Int, floor: Int): Int? {
            var p = slashPos - 1
            while (p >= floor && chars[p].ch == ' ') p--
            if (p < floor) return null
            val lastCh = chars[p].ch
            if (lastCh == ')' || lastCh == ']') {
                val open = if (lastCh == ')') '(' else '['
                var depth = 0
                var k = p
                while (k >= floor) {
                    val c = chars[k].ch
                    if (c == lastCh) depth++
                    else if (c == open) {
                        depth--
                        if (depth == 0) {
                            // Include leading function name or √ if attached, e.g. sqrt(4-x^2) or exp(y_n)
                            var m = k - 1
                            while (m >= floor && (chars[m].ch.isLetter() || chars[m].ch == '√' || chars[m].ch == '∛')) m--
                            return m + 1
                        }
                    }
                    k--
                }
                return null
            }
            if (!isMathAtomChar(lastCh) && chars[p].style == MathRunStyle.PLAIN) return null
            var k = p
            while (k >= floor && (chars[k].style == MathRunStyle.SUB || chars[k].style == MathRunStyle.SUP || isMathAtomChar(chars[k].ch))) {
                if (isCjk(chars[k].ch)) return null
                k--
            }
            val start = k + 1
            if (start > p) return null
            return start
        }

        // Find right operand immediately after slashPos
        fun findRight(slashPos: Int): Int? {
            var p = slashPos + 1
            while (p < chars.size && chars[p].ch == ' ') p++
            if (p >= chars.size) return null
            val firstCh = chars[p].ch
            if (firstCh == '(' || firstCh == '[') {
                val close = if (firstCh == '(') ')' else ']'
                var depth = 0
                var k = p
                while (k < chars.size) {
                    val c = chars[k].ch
                    if (c == firstCh) depth++
                    else if (c == close) {
                        depth--
                        if (depth == 0) return k + 1
                    }
                    k++
                }
                return null
            }
            if (!isMathAtomChar(firstCh)) return null
            var k = p
            while (k < chars.size && (chars[k].style == MathRunStyle.SUB || chars[k].style == MathRunStyle.SUP || isMathAtomChar(chars[k].ch))) {
                if (isCjk(chars[k].ch)) return null
                k++
            }
            // If function call like sqrt(4-x^2) or sin(x) or √(4-x^2), include its parenthesized argument
            if (k < chars.size && chars[k].ch == '(') {
                var depth = 0
                var m = k
                while (m < chars.size) {
                    if (chars[m].ch == '(') depth++
                    else if (chars[m].ch == ')') {
                        depth--
                        if (depth == 0) { k = m + 1; break }
                    }
                    m++
                }
            }
            return if (k > p) k else null
        }

        var cursor = 0
        var i = 0
        while (i < chars.size) {
            if (chars[i].ch == '/' && chars[i].style == MathRunStyle.PLAIN) {
                // Skip URLs or double slashes
                val prevCh = if (i > 0) chars[i - 1].ch else ' '
                val nextCh = if (i + 1 < chars.size) chars[i + 1].ch else ' '
                if (prevCh == ':' || prevCh == '/' || nextCh == '/') { i++; continue }

                val leftStart = findLeft(i, cursor)
                val rightEnd = findRight(i)
                if (leftStart != null && rightEnd != null) {
                    val numSlice = chars.subList(leftStart, i)
                    val denSlice = chars.subList(i + 1, rightEnd)
                    val hasCjk = numSlice.any { isCjk(it.ch) } || denSlice.any { isCjk(it.ch) }
                    val hasMathLetterOrGroup = numSlice.any { it.ch.isLetter() || it.ch in "()[]√∛αβγπ∞" || it.style != MathRunStyle.PLAIN } ||
                        denSlice.any { it.ch.isLetter() || it.ch in "()[]√∛αβγπ∞" || it.style != MathRunStyle.PLAIN }
                    val validLength = numSlice.size <= 40 && denSlice.size <= 40
                    if (!hasCjk && hasMathLetterOrGroup && validLength) {
                        if (leftStart > cursor) {
                            sliceToRuns(cursor, leftStart).forEach { out += MathSegment.Run(it.text, it.style) }
                        }
                        val (na, nb) = stripOuterGroup(leftStart, i)
                        val (da, db) = stripOuterGroup(i + 1, rightEnd)
                        val numRuns = sliceToRuns(na, nb)
                        val denRuns = sliceToRuns(da, db)
                        if (numRuns.isNotEmpty() && denRuns.isNotEmpty()) {
                            out += MathSegment.Fraction(numRuns, denRuns)
                            cursor = rightEnd
                            i = rightEnd
                            continue
                        }
                    }
                }
            }
            i++
        }
        if (cursor < chars.size) {
            sliceToRuns(cursor, chars.size).forEach { out += MathSegment.Run(it.text, it.style) }
        }
    }
}

/** Measures & draws a sequence of [MathRun] on an Android [Canvas] at baseline [y]. */
private fun measureMathRunsWidth(runs: List<MathRun>, basePaint: Paint, scale: Float): Float {
    val p = Paint(basePaint)
    val baseSize = basePaint.textSize * scale
    var w = 0f
    for (r in runs) {
        p.textSize = when (r.style) {
            MathRunStyle.SUB, MathRunStyle.SUP -> baseSize * 0.72f
            else -> baseSize
        }
        p.isFakeBoldText = basePaint.isFakeBoldText || r.style == MathRunStyle.BOLD
        w += p.measureText(r.text)
    }
    return w
}

private fun drawMathRuns(canvas: Canvas, runs: List<MathRun>, startX: Float, baselineY: Float, basePaint: Paint, scale: Float) {
    val p = Paint(basePaint)
    val baseSize = basePaint.textSize * scale
    var x = startX
    for (r in runs) {
        val isScript = r.style == MathRunStyle.SUB || r.style == MathRunStyle.SUP
        p.textSize = if (isScript) baseSize * 0.72f else baseSize
        p.isFakeBoldText = basePaint.isFakeBoldText || r.style == MathRunStyle.BOLD
        val dy = when (r.style) {
            MathRunStyle.SUB -> baseSize * 0.24f
            MathRunStyle.SUP -> -baseSize * 0.34f
            else -> 0f
        }
        canvas.drawText(r.text, x, baselineY + dy, p)
        x += p.measureText(r.text)
    }
}

/** True 2D stacked fraction span (numerator over horizontal vinculum bar over denominator) for Android StaticLayout. */
private class StackedFractionSpan(
    private val num: List<MathRun>,
    private val den: List<MathRun>,
) : ReplacementSpan() {
    private val scale = 0.76f

    override fun getSize(paint: Paint, text: CharSequence?, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int {
        val numW = measureMathRunsWidth(num, paint, scale)
        val denW = measureMathRunsWidth(den, paint, scale)
        val pad = paint.textSize * 0.22f
        if (fm != null) {
            val subSize = paint.textSize * scale
            val halfH = ceil(subSize * 1.18f).toInt()
            val axisOffset = (-paint.textSize * 0.30f).roundToInt()
            val needAscent = axisOffset - halfH
            val needDescent = axisOffset + halfH
            if (needAscent < fm.ascent) fm.ascent = needAscent
            if (needAscent < fm.top) fm.top = needAscent
            if (needDescent > fm.descent) fm.descent = needDescent
            if (needDescent > fm.bottom) fm.bottom = needDescent
        }
        return ceil(max(numW, denW) + pad * 2f).toInt()
    }

    override fun draw(
        canvas: Canvas, text: CharSequence?, start: Int, end: Int,
        x: Float, top: Int, y: Int, bottom: Int, paint: Paint,
    ) {
        val numW = measureMathRunsWidth(num, paint, scale)
        val denW = measureMathRunsWidth(den, paint, scale)
        val pad = paint.textSize * 0.22f
        val totalW = max(numW, denW) + pad * 2f
        val subSize = paint.textSize * scale
        val axisY = y - paint.textSize * 0.30f
        val barGap = max(2f, paint.textSize * 0.14f)

        // Numerator centered above bar
        val numBaseY = axisY - barGap - subSize * 0.16f
        drawMathRuns(canvas, num, x + (totalW - numW) * 0.5f, numBaseY, paint, scale)

        // Horizontal fraction bar
        val barPaint = Paint(paint).apply {
            style = Paint.Style.STROKE
            strokeWidth = max(1.4f, paint.textSize * 0.06f)
            strokeCap = Paint.Cap.ROUND
        }
        canvas.drawLine(x + pad * 0.45f, axisY, x + totalW - pad * 0.45f, axisY, barPaint)

        // Denominator centered below bar
        val denBaseY = axisY + barGap + subSize * 0.84f
        drawMathRuns(canvas, den, x + (totalW - denW) * 0.5f, denBaseY, paint, scale)
    }
}

/** True radical sign with horizontal overbar for Android StaticLayout. */
private class RadicalSpan(
    private val body: List<MathRun>,
    private val index: String? = null,
) : ReplacementSpan() {
    override fun getSize(paint: Paint, text: CharSequence?, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int {
        val bodyW = measureMathRunsWidth(body, paint, 0.94f)
        val hookW = paint.textSize * 0.62f
        val padR = paint.textSize * 0.16f
        if (fm != null) {
            val needAscent = (-paint.textSize * 1.08f).roundToInt()
            if (needAscent < fm.ascent) fm.ascent = needAscent
            if (needAscent < fm.top) fm.top = needAscent
        }
        return ceil(hookW + bodyW + padR).toInt()
    }

    override fun draw(
        canvas: Canvas, text: CharSequence?, start: Int, end: Int,
        x: Float, top: Int, y: Int, bottom: Int, paint: Paint,
    ) {
        val ts = paint.textSize
        val bodyW = measureMathRunsWidth(body, paint, 0.94f)
        val hookW = ts * 0.62f
        val overY = y - ts * 0.92f
        val strokePaint = Paint(paint).apply {
            style = Paint.Style.STROKE
            strokeWidth = max(1.4f, ts * 0.065f)
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val path = Path().apply {
            moveTo(x + hookW * 0.06f, y - ts * 0.34f)
            lineTo(x + hookW * 0.28f, y - ts * 0.42f)
            lineTo(x + hookW * 0.52f, y + ts * 0.08f)
            lineTo(x + hookW * 0.92f, overY)
            lineTo(x + hookW + bodyW + ts * 0.10f, overY)
        }
        canvas.drawPath(path, strokePaint)
        if (!index.isNullOrBlank()) {
            val idxPaint = Paint(paint).apply { textSize = ts * 0.55f }
            canvas.drawText(index, x + hookW * 0.05f, y - ts * 0.52f, idxPaint)
        }
        drawMathRuns(canvas, body, x + hookW, y.toFloat(), paint, 0.94f)
    }
}

private fun runsToAnnotated(runs: List<MathRun>): AnnotatedString = buildAnnotatedString {
    for (run in runs) {
        when (run.style) {
            MathRunStyle.PLAIN -> append(run.text)
            MathRunStyle.BOLD -> {
                pushStyle(SpanStyle(fontWeight = FontWeight.SemiBold))
                append(run.text)
                pop()
            }
            MathRunStyle.SUB -> {
                pushStyle(SpanStyle(baselineShift = BaselineShift.Subscript, fontSize = 0.74.em))
                append(run.text)
                pop()
            }
            MathRunStyle.SUP -> {
                pushStyle(SpanStyle(baselineShift = BaselineShift.Superscript, fontSize = 0.74.em))
                append(run.text)
                pop()
            }
        }
    }
}

/** Compose AnnotatedString with real BaselineShift subscripts & superscripts (flat fallback). */
internal fun formatMathAnnotated(raw: String): AnnotatedString = runsToAnnotated(CoachMathText.parseRuns(raw))

/** Android SpannableStringBuilder with true 2D StackedFractionSpan, RadicalSpan, and Sub/SuperscriptSpans. */
internal fun formatMathSpannable(raw: String): CharSequence {
    val segs = CoachMathText.parseSegments(raw)
    if (segs.all { it is MathSegment.Run && it.style == MathRunStyle.PLAIN }) {
        return segs.joinToString("") { (it as MathSegment.Run).text }
    }
    val ssb = SpannableStringBuilder()
    for (seg in segs) {
        when (seg) {
            is MathSegment.Run -> {
                val start = ssb.length
                ssb.append(seg.text)
                val end = ssb.length
                if (end <= start) continue
                when (seg.style) {
                    MathRunStyle.PLAIN -> Unit
                    MathRunStyle.BOLD -> ssb.setSpan(StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    MathRunStyle.SUB -> {
                        ssb.setSpan(SubscriptSpan(), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        ssb.setSpan(RelativeSizeSpan(0.74f), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                    MathRunStyle.SUP -> {
                        ssb.setSpan(SuperscriptSpan(), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        ssb.setSpan(RelativeSizeSpan(0.74f), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                }
            }
            is MathSegment.Fraction -> {
                val start = ssb.length
                ssb.append("\uFFFC")
                ssb.setSpan(StackedFractionSpan(seg.num, seg.den), start, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            is MathSegment.Sqrt -> {
                val start = ssb.length
                ssb.append("\uFFFC")
                ssb.setSpan(RadicalSpan(seg.body, seg.index), start, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
    }
    return ssb
}

private fun estimateRunsWidthEm(runs: List<MathRun>): Float {
    var em = 0f
    for (r in runs) {
        val factor = if (r.style == MathRunStyle.SUB || r.style == MathRunStyle.SUP) 0.48f else 0.62f
        for (ch in r.text) {
            em += when {
                ch in '\u3400'..'\u9FFF' -> 1.0f
                ch == ' ' -> 0.28f
                ch in "il1.,:;!|()[]" -> 0.34f
                ch in "mwMW" -> 0.82f
                else -> factor
            }
        }
    }
    return em.coerceAtLeast(0.8f)
}

/**
 * Compose math Text that renders true 2D stacked fractions (horizontal bar), radical overbars,
 * and real BaselineShift subscripts/superscripts seamlessly inline with Chinese text.
 */
@Composable
internal fun CoachFormulaText(
    raw: String,
    color: Color,
    fontSize: TextUnit,
    modifier: Modifier = Modifier,
    fontWeight: FontWeight? = null,
    lineHeight: TextUnit = TextUnit.Unspecified,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
) {
    val segments = remember(raw) { CoachMathText.parseSegments(raw) }
    val has2d = remember(segments) { segments.any { it !is MathSegment.Run } }
    if (!has2d) {
        val annotated = remember(segments) {
            runsToAnnotated(segments.map { (it as MathSegment.Run).let { r -> MathRun(r.text, r.style) } })
        }
        Text(
            text = annotated,
            color = color,
            fontSize = fontSize,
            fontWeight = fontWeight,
            lineHeight = lineHeight,
            maxLines = maxLines,
            overflow = overflow,
            modifier = modifier,
        )
        return
    }

    val baseSp = if (fontSize.isSp) fontSize.value else 13f
    val inlineMap = remember(segments, color, baseSp, fontWeight) {
        val map = linkedMapOf<String, InlineTextContent>()
        var fracIdx = 0
        var sqrtIdx = 0
        for (seg in segments) {
            when (seg) {
                is MathSegment.Fraction -> {
                    val id = "f_${fracIdx++}"
                    val numEm = estimateRunsWidthEm(seg.num)
                    val denEm = estimateRunsWidthEm(seg.den)
                    val widthSp = (max(numEm, denEm) * baseSp * 0.82f + baseSp * 0.60f).coerceIn(baseSp * 1.15f, baseSp * 18f)
                    val heightSp = baseSp * 2.25f
                    val subSize = (baseSp * 0.78f).sp
                    val numAnn = runsToAnnotated(seg.num)
                    val denAnn = runsToAnnotated(seg.den)
                    map[id] = InlineTextContent(
                        Placeholder(width = widthSp.sp, height = heightSp.sp, placeholderVerticalAlign = PlaceholderVerticalAlign.TextCenter),
                    ) {
                        Column(
                            modifier = Modifier.fillMaxSize().padding(horizontal = 2.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            Text(
                                text = numAnn,
                                color = color,
                                fontSize = subSize,
                                fontWeight = fontWeight,
                                lineHeight = (baseSp * 0.92f).sp,
                                maxLines = 1,
                                softWrap = false,
                            )
                            Box(Modifier.fillMaxWidth().padding(vertical = 1.dp).height(1.dp).background(color))
                            Text(
                                text = denAnn,
                                color = color,
                                fontSize = subSize,
                                fontWeight = fontWeight,
                                lineHeight = (baseSp * 0.92f).sp,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }
                is MathSegment.Sqrt -> {
                    val id = "s_${sqrtIdx++}"
                    val bodyEm = estimateRunsWidthEm(seg.body)
                    val widthSp = (bodyEm * baseSp * 0.96f + baseSp * 0.95f).coerceIn(baseSp * 1.5f, baseSp * 18f)
                    val heightSp = baseSp * 1.38f
                    val bodyAnn = runsToAnnotated(seg.body)
                    map[id] = InlineTextContent(
                        Placeholder(width = widthSp.sp, height = heightSp.sp, placeholderVerticalAlign = PlaceholderVerticalAlign.TextCenter),
                    ) {
                        Box(Modifier.fillMaxSize()) {
                            ComposeCanvas(Modifier.fillMaxSize()) {
                                val hookW = size.height * 0.44f
                                val topY = size.height * 0.14f
                                val strokeW = (size.height * 0.065f).coerceAtLeast(1.2f)
                                val path = ComposePath().apply {
                                    moveTo(hookW * 0.08f, size.height * 0.58f)
                                    lineTo(hookW * 0.28f, size.height * 0.50f)
                                    lineTo(hookW * 0.52f, size.height * 0.90f)
                                    lineTo(hookW * 0.92f, topY)
                                    lineTo(size.width - 1f, topY)
                                }
                                drawPath(path, color, style = Stroke(strokeW, cap = StrokeCap.Round, join = StrokeJoin.Round))
                            }
                            Row(
                                modifier = Modifier.fillMaxSize().padding(start = (baseSp * 0.62f).dp, top = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = bodyAnn,
                                    color = color,
                                    fontSize = (baseSp * 0.92f).sp,
                                    fontWeight = fontWeight,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                        }
                    }
                }
                is MathSegment.Run -> Unit
            }
        }
        map
    }

    val annotated = remember(segments) {
        buildAnnotatedString {
            var fracIdx = 0
            var sqrtIdx = 0
            for (seg in segments) {
                when (seg) {
                    is MathSegment.Run -> when (seg.style) {
                        MathRunStyle.PLAIN -> append(seg.text)
                        MathRunStyle.BOLD -> {
                            pushStyle(SpanStyle(fontWeight = FontWeight.SemiBold))
                            append(seg.text)
                            pop()
                        }
                        MathRunStyle.SUB -> {
                            pushStyle(SpanStyle(baselineShift = BaselineShift.Subscript, fontSize = 0.74.em))
                            append(seg.text)
                            pop()
                        }
                        MathRunStyle.SUP -> {
                            pushStyle(SpanStyle(baselineShift = BaselineShift.Superscript, fontSize = 0.74.em))
                            append(seg.text)
                            pop()
                        }
                    }
                    is MathSegment.Fraction -> appendInlineContent("f_${fracIdx++}", "[frac]")
                    is MathSegment.Sqrt -> appendInlineContent("s_${sqrtIdx++}", "[sqrt]")
                }
            }
        }
    }

    Text(
        text = annotated,
        inlineContent = inlineMap,
        color = color,
        fontSize = fontSize,
        fontWeight = fontWeight,
        lineHeight = if (lineHeight == TextUnit.Unspecified) (baseSp * 1.55f).sp else lineHeight,
        maxLines = maxLines,
        overflow = overflow,
        modifier = modifier,
    )
}

/** Plain Unicode math text (with Unicode sub/superscripts) for pasted InkText and diagram labels. */
internal fun formatMathPlain(raw: String): String {
    val runs = CoachMathText.parseRuns(raw)
    val subMap = mapOf(
        '0' to '₀', '1' to '₁', '2' to '₂', '3' to '₃', '4' to '₄',
        '5' to '₅', '6' to '₆', '7' to '₇', '8' to '₈', '9' to '₉',
        '+' to '₊', '-' to '₋', '−' to '₋', '=' to '₌', '(' to '₍', ')' to '₎',
        'a' to 'ₐ', 'e' to 'ₑ', 'h' to 'ₕ', 'i' to 'ᵢ', 'j' to 'ⱼ', 'k' to 'ₖ',
        'l' to 'ₗ', 'm' to 'ₘ', 'n' to 'ₙ', 'o' to 'ₒ', 'p' to 'ₚ', 'r' to 'ᵣ',
        's' to 'ₛ', 't' to 'ₜ', 'u' to 'ᵤ', 'v' to 'ᵥ', 'x' to 'ₓ',
    )
    val supMap = mapOf(
        '0' to '⁰', '1' to '¹', '2' to '²', '3' to '³', '4' to '⁴',
        '5' to '⁵', '6' to '⁶', '7' to '⁷', '8' to '⁸', '9' to '⁹',
        '+' to '⁺', '-' to '⁻', '−' to '⁻', '=' to '⁼', '(' to '⁽', ')' to '⁾',
        'n' to 'ⁿ', 'i' to 'ⁱ', 'a' to 'ᵃ', 'b' to 'ᵇ', 'c' to 'ᶜ', 'd' to 'ᵈ',
        'e' to 'ᵉ', 'f' to 'ᶠ', 'g' to 'ᵍ', 'h' to 'ʰ', 'j' to 'ʲ', 'k' to 'ᵏ',
        'm' to 'ᵐ', 'o' to 'ᵒ', 'p' to 'ᵖ', 'r' to 'ʳ', 's' to 'ˢ', 't' to 'ᵗ',
        'u' to 'ᵘ', 'v' to 'ᵛ', 'w' to 'ʷ', 'x' to 'ˣ', 'y' to 'ʸ', 'z' to 'ᶻ',
    )
    fun mapChars(text: String, table: Map<Char, Char>, fallbackPrefix: String): String {
        val sb = StringBuilder(text.length)
        for (ch in text) {
            if (ch == ' ') continue
            val mapped = table[ch] ?: return "$fallbackPrefix($text)"
            sb.append(mapped)
        }
        return if (sb.isNotEmpty()) sb.toString() else ""
    }
    return buildString {
        for (r in runs) {
            when (r.style) {
                MathRunStyle.SUB -> append(mapChars(r.text, subMap, "_"))
                MathRunStyle.SUP -> append(mapChars(r.text, supMap, "^"))
                else -> append(r.text)
            }
        }
    }
}
