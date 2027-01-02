package com.allient.folio

internal enum class MathRunStyle { PLAIN, SUB, SUP, BOLD }
internal data class MathRun(val text: String, val style: MathRunStyle = MathRunStyle.PLAIN)

internal sealed interface MathSegment {
    data class Run(val text: String, val style: MathRunStyle = MathRunStyle.PLAIN) : MathSegment
    data class Fraction(val num: List<MathRun>, val den: List<MathRun>,
        val numerator: List<MathSegment> = emptyList(), val denominator: List<MathSegment> = emptyList()) : MathSegment
    data class Sqrt(val body: List<MathRun>, val index: String? = null,
        val radicand: List<MathSegment> = emptyList()) : MathSegment
    data class Grid(val kind: String, val rows: List<List<List<MathSegment>>>,
        val alignment: String, val rules: List<Int>, val left: String, val right: String) : MathSegment
    data class Accent(val symbol: String, val body: List<MathSegment>) : MathSegment
    data class Labelled(val body: List<MathSegment>, val above: List<MathSegment>,
        val below: List<MathSegment>, val extend: String? = null) : MathSegment
    data class Script(val body: List<MathSegment>, val lower: Boolean) : MathSegment
}

/** Pure Kotlin, bounded TeX subset. All renderers share the same parsed structure. */
internal object CoachMathText {
    private val SYMBOLS = mapOf(
        "alpha" to "α", "beta" to "β", "gamma" to "γ", "delta" to "δ",
        "epsilon" to "ϵ", "varepsilon" to "ε", "zeta" to "ζ", "eta" to "η",
        "theta" to "θ", "vartheta" to "ϑ", "iota" to "ι", "kappa" to "κ",
        "lambda" to "λ", "mu" to "μ", "nu" to "ν", "xi" to "ξ",
        "pi" to "π", "varpi" to "ϖ", "rho" to "ρ", "varrho" to "ϱ",
        "sigma" to "σ", "varsigma" to "ς", "tau" to "τ", "upsilon" to "υ",
        "phi" to "ϕ", "varphi" to "φ", "chi" to "χ", "psi" to "ψ", "omega" to "ω",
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
        "circ" to "∘", "degree" to "°", "prime" to "′",
        "because" to "∵", "therefore" to "∴",
        "neg" to "¬", "land" to "∧", "lor" to "∨",
        "mid" to "∣", "Vert" to "‖",
        "vdots" to "⋮", "ddots" to "⋱", "iddots" to "⋰", "dotsb" to "⋯", "dotsi" to "⋯",
        "vert" to "|", "lvert" to "|", "rvert" to "|", "lVert" to "‖", "rVert" to "‖",
        "lbrace" to "{", "rbrace" to "}", "langle" to "⟨", "rangle" to "⟩",
        "lfloor" to "⌊", "rfloor" to "⌋", "lceil" to "⌈", "rceil" to "⌉",
        "top" to "⊤", "bot" to "⊥", "T" to "T", "dagger" to "†", "ast" to "∗", "star" to "⋆",
        "oplus" to "⊕", "otimes" to "⊗", "odot" to "⊙", "bigcup" to "⋃", "bigcap" to "⋂",
        "nsubseteq" to "⊈", "nsupseteq" to "⊉", "subsetneq" to "⊊", "supsetneq" to "⊋",
        "notni" to "∌", "nmid" to "∤", "nparallel" to "∦", "colon" to ":", "bullet" to "•",
        "longrightarrow" to "⟶", "longleftarrow" to "⟵", "Longrightarrow" to "⟹",
        "uparrow" to "↑", "downarrow" to "↓", "imath" to "ı", "varkappa" to "ϰ",
        "Re" to "ℜ", "Im" to "ℑ", "ell" to "ℓ", "hbar" to "ℏ", "backslash" to "∖",
        "aleph" to "ℵ", "ominus" to "⊖",
        "ll" to "≪", "gg" to "≫", "lesssim" to "≲", "gtrsim" to "≳",
        "asymp" to "≍", "doteq" to "≐", "triangleq" to "≜", "coloneqq" to "≔",
        "wedge" to "∧", "vee" to "∨", "bigvee" to "⋁", "bigwedge" to "⋀",
        "oiint" to "∯", "oiiint" to "∰", "iiiint" to "⨌", "coprod" to "∐",
        "grad" to "∇", "curl" to "∇×", "divergence" to "∇·", "laplacian" to "∇²",
        "dd" to "d", "ee" to "e", "ii" to "i", "hslash" to "ℏ", "ohm" to "Ω",
        "jmath" to "ȷ", "wp" to "℘",
        "triangleleft" to "◁", "triangleright" to "▷", "square" to "□", "Box" to "□",
        "sphericalangle" to "∢", "measuredangle" to "∡",
        "leftrightharpoons" to "⇋", "rightleftharpoons" to "⇌", "gets" to "←",
        "cdotp" to "·", "dotsc" to "…", "dotsm" to "⋯", "dotso" to "…",
        "omicron" to "ο", "digamma" to "ϝ", "impliedby" to "⇐",
        "lbrack" to "[", "rbrack" to "]", "newline" to "\n",
        "negthinspace" to "", "medspace" to " ", "thickspace" to " ", "space" to " ",
        "quad" to " ", "qquad" to "  ", "enspace" to " ", "thinspace" to " ",
    )

    private val FUNCTIONS = setOf(
        "arcsin", "arccos", "arctan", "arccot",
        "sin", "cos", "tan", "cot", "sec", "csc",
        "sinh", "cosh", "tanh", "coth", "sech", "csch", "Pr", "bmod", "argmin", "argmax",
        "ln", "log", "lg", "exp", "lim", "limsup", "liminf",
        "max", "min", "sup", "inf", "det", "rank", "dim", "ker", "span", "tr", "arg", "gcd", "lcm", "deg", "mod",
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

    private val doubleStruck = mapOf("R" to "ℝ", "C" to "ℂ", "N" to "ℕ", "Z" to "ℤ", "Q" to "ℚ",
        "P" to "ℙ", "H" to "ℍ", "F" to "𝔽", "E" to "𝔼")
    // A font lacking a glyph must not silently replace a mathematical relation with tofu.
    // Only presentation uses these aliases. Plain text, history and clipboard keep Unicode.
    private val aliases by lazy {
        buildMap<Int,String> {
            for ((cmd,glyph) in SYMBOLS) if (glyph.length == 1 && glyph[0].code > 127 && glyph[0].code !in this)
                put(glyph[0].code, "\\$cmd ")
            for ((name,glyph) in doubleStruck) put(glyph.codePointAt(0), "\\mathbb{$name}")
            for ((base,sub) in UNICODE_SUB) put(sub.code, "_{$base}")
            for ((base,sup) in UNICODE_SUP) put(sup.code, "^{$base}")
            put('√'.code, "sqrt ")
            put('∛'.code, "cbrt ")
            put('∜'.code, "root[4] ")
            put('−'.code, "-")
            put('≤'.code, "<=")
            put('≥'.code, ">=")
            put('≠'.code, "!=")
        }
    }

    fun visibleSymbols(text: String, hasGlyph: (String) -> Boolean): String {
        var out: StringBuilder? = null
        val seen = mutableMapOf<Int,Boolean>()
        var start = 0
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val next = i + Character.charCount(cp)
            val alt = if (cp <= 127 || cp in 0x3400..0x9fff) null else aliases[cp]
            if (alt != null && !seen.getOrPut(cp) { hasGlyph(text.substring(i,next)) }) {
                if (out == null) out = StringBuilder()
                out.append(text,start,i).append(alt)
                start = next
            }
            i = next
        }
        return out?.append(text,start,text.length)?.toString() ?: text
    }

    private val overEscaped = Regex("""\\\\(?:begin\s*\{|frac\s*\{|sqrt\s*[\[\{]|\(|\[)""")
    private val groupCommands = setOf("text","mathrm","mathit","operatorname","mathcal","mathsf","textrm",
        "mathbf","textbf","boldsymbol","bm","mathbb","boxed","fbox","vb","mathfrak","mathscr","mathtt","mathnormal")
    private val sizeCommands = setOf("left","right","big","Big","bigg","Bigg","bigl","bigr","Bigl","Bigr",
        "Biggl","Biggr","displaystyle","textstyle","limits","nolimits","scriptstyle")
    private val boldCommands = setOf("mathbf","textbf","boldsymbol","bm","vb")
    private val arrows = mapOf("xrightarrow" to "→", "xleftarrow" to "←", "xleftrightarrow" to "↔",
        "xRightarrow" to "⇒", "xLeftarrow" to "⇐", "xLeftrightarrow" to "⇔", "xlongequal" to "=")

    fun parseSegments(raw: String): List<MathSegment> = parse(raw, true)
    fun parseRuns(raw: String): List<MathRun> = flatten(parse(raw, false))
    fun plain(raw: String): String = runsToPlain(parseRuns(raw))

    private fun parse(raw: String, slash: Boolean): List<MathSegment> {
        if (raw.isEmpty()) return emptyList()
        if (raw.length > 32000) return listOf(MathSegment.Run(raw))
        return try {
            var src = raw.replace("\r\n","\n").replace('\r','\n')
            // Correct a whole extra escaping layer only if *every* slash is paired.
            if (overEscaped.containsMatchIn(src) && '\\' !in src.replace("\\\\","")) src = src.replace("\\\\","\\")
            Parser(slash).read(src,0)
        } catch (_: IllegalArgumentException) {
            // No partial reconstruction of a malformed, unsupported or oversized expression.
            listOf(MathSegment.Run(raw))
        }
    }

    private class Parser(val slash: Boolean) {
        private var remaining = 4096
        fun read(src: String, depth: Int, style: MathRunStyle = MathRunStyle.PLAIN): List<MathSegment> {
            require(depth <= 16 && --remaining >= 0)
            val out = mutableListOf<MathSegment>()
            var i = 0
            val buf = StringBuilder()
            fun flush() {
                if (buf.isNotEmpty()) {
                    out += MathSegment.Run(buf.toString(),style)
                    buf.clear()
                }
            }
            fun nested(s: String) = read(s, depth + 1)
            fun atom(s: String) = runsToPlain(flatten(nested(s)))
            fun grid(g: CoachMathGrid.Grid) {
                flush()
                val cells = g.cells.map { row -> row.map { cell -> nested(cell) } }
                out += MathSegment.Grid(g.kind,cells,g.alignment,g.rules,g.left,g.right)
                i = g.end
            }
            while (i < src.length) {
                val c = src[i]
                if (c == '*' && src.startsWith("**",i)) {
                    val close = src.indexOf("**",i+2)
                    if (close >= 0) {
                        flush()
                        out += read(src.substring(i+2,close),depth+1,MathRunStyle.BOLD)
                        i = close+2
                        continue
                    }
                }
                if (c == '$') {
                    val delimiter = if (src.startsWith("$$",i)) "$$" else "$"
                    val start = i + delimiter.length
                    val close = src.indexOf(delimiter,start)
                    if (close >= 0) {
                        val body = src.substring(start,close)
                        val currency = delimiter == "$" && body.firstOrNull()?.isDigit() == true &&
                            body.none { it in "\\^_{}=+-*/()<>αβγπ∞" } && ' ' in body
                        if (!currency) {
                            flush()
                            out += read(body,depth+1,style)
                            i = close+delimiter.length
                            continue
                        }
                    }
                }
                if (c == '[' && src.startsWith("[[",i)) {
                    val g = CoachMathGrid.bracketed(src,i)
                    if (g != null) { grid(g); continue }
                }
                if (c == '\\' && i + 1 < src.length) {
                    require(--remaining >= 0)
                    val next = src[i+1]
                    if (next == 'b' || next == 'l') {
                        val g = CoachMathGrid.read(src,i)
                        if (g != null) { grid(g); continue }
                    }
                    when (next) {
                        '(',')','[',']','!' -> { i += 2; continue }
                        '{','}','%','_','&','#','$' -> { buf.append(next); i += 2; continue }
                        '|' -> { buf.append('‖'); i += 2; continue }
                        ',', ';', ':', ' ' -> { buf.append(' '); i += 2; continue }
                        '\\' -> { buf.append('\n'); i += 2; continue }
                    }
                    if (next.isAsciiLetter()) {
                        var j = i + 2
                        while (j < src.length && src[j].isAsciiLetter()) j++
                        val cmd = src.substring(i+1,j)
                        when (cmd) {
                            in sizeCommands -> {
                                i = j
                                if (src.getOrNull(i) == '.') i++
                                continue
                            }
                            "frac","dfrac","tfrac","cfrac","binom","dbinom","tbinom" -> {
                                val num = requireNotNull(readGroup(src,j,src.length))
                                val den = requireNotNull(readGroup(src,num.second,src.length))
                                require(num.first.isNotBlank() && den.first.isNotBlank())
                                flush()
                                val a = nested(num.first)
                                val b = nested(den.first)
                                if (cmd.endsWith("binom")) {
                                    out += MathSegment.Grid("binom",listOf(listOf(a),listOf(b)),"c", emptyList(),"(",")")
                                } else out += MathSegment.Fraction(flatten(a),flatten(b),a,b)
                                i = den.second
                                continue
                            }
                            in arrows -> {
                                val low = readBracketGroup(src,j,src.length)
                                val high = requireNotNull(readGroup(src,low?.second ?: j,src.length))
                                flush()
                                val symbol = arrows.getValue(cmd)
                                out += MathSegment.Labelled(listOf(MathSegment.Run(symbol)),
                                    nested(high.first),low?.let { nested(it.first) }.orEmpty(),symbol)
                                i = high.second
                                continue
                            }
                            "overset","stackrel","underset" -> {
                                val note = requireNotNull(readGroup(src,j,src.length))
                                val body = requireNotNull(readGroup(src,note.second,src.length))
                                require(body.first.isNotBlank())
                                flush()
                                val label = nested(note.first)
                                val base = nested(body.first)
                                val extension = (base.singleOrNull() as? MathSegment.Run)?.text?.takeIf { it in arrows.values }
                                out += if (cmd == "underset") MathSegment.Labelled(base,emptyList(),label,extension)
                                    else MathSegment.Labelled(base,label,emptyList(),extension)
                                i = body.second
                                continue
                            }
                            "dv","pdv","derivative","partialderivative" -> {
                                val order = readBracketGroup(src,j,src.length)
                                val first = requireNotNull(readGroup(src,order?.second ?: j,src.length))
                                val second = if (src.getOrNull(first.second)=='{')
                                    readGroup(src,first.second,src.length) else null
                                val op = if (cmd.startsWith("p")) "∂" else "d"
                                val power = order?.let { "^{" + it.first + "}" }.orEmpty()
                                val num = nested(op + power + if (second!=null) first.first else "")
                                val den = nested(op + (second ?: first).first + power)
                                flush()
                                out += MathSegment.Fraction(flatten(num),flatten(den),num,den)
                                i = (second ?: first).second
                                continue
                            }
                            "SI","qty","si","unit","num" -> {
                                if (cmd=="qty" && src.getOrNull(j) in listOf('(','[','|')) { i=j; continue }
                                val group = requireNotNull(readGroup(src,j,src.length))
                                flush()
                                if (cmd!="unit" && cmd!="si") out += nested(CoachPhysics.number(group.first))
                                val unit = if (cmd=="SI" || cmd=="qty") {
                                    out += MathSegment.Run(" ")
                                    requireNotNull(readGroup(src,group.second,src.length))
                                } else group
                                if (cmd!="num") out += nested(CoachPhysics.unit(unit.first))
                                i = unit.second
                                continue
                            }
                            "abs","norm","bra","ket","braket","pmod","pod","ceil","floor" -> {
                                val g = requireNotNull(readGroup(src,j,src.length))
                                val (l,r) = when (cmd) {
                                    "abs" -> "|" to "|"; "norm" -> "‖" to "‖"
                                    "bra" -> "⟨" to "|"; "ket" -> "|" to "⟩"; "braket" -> "⟨" to "⟩"
                                    "ceil" -> "⌈" to "⌉"; "floor" -> "⌊" to "⌋"
                                    "pmod" -> " (mod " to ")"; else -> " (" to ")"
                                }
                                flush()
                                out += MathSegment.Run(l)
                                out += nested(g.first)
                                out += MathSegment.Run(r)
                                i = g.second
                                continue
                            }
                            "sqrt" -> {
                                val opt = readBracketGroup(src,j,src.length)
                                val body = requireNotNull(readGroup(src,opt?.second ?: j,src.length))
                                require(body.first.isNotBlank())
                                flush()
                                val parts = nested(body.first)
                                out += MathSegment.Sqrt(flatten(parts),opt?.let { atom(it.first) },parts)
                                i = body.second
                                continue
                            }
                            in groupCommands -> {
                                val g = requireNotNull(readGroup(src,j,src.length))
                                flush()
                                when {
                                    cmd == "mathbb" && g.first in doubleStruck -> out += MathSegment.Run(doubleStruck.getValue(g.first),style)
                                    cmd == "text" || cmd == "textrm" -> out += MathSegment.Run(g.first.replace("\\&","&"),style)
                                    else -> out += read(g.first,depth+1,if (cmd in boldCommands) MathRunStyle.BOLD else style)
                                }
                                if (cmd == "operatorname" && src.getOrNull(g.second)?.isLetterOrDigit() == true) buf.append(' ')
                                i = g.second
                                continue
                            }
                            "vec","overrightarrow","overline","bar","hat","widehat","tilde","dot","ddot" -> {
                                val g = requireNotNull(readGroup(src,j,src.length))
                                flush()
                                val symbol = when (cmd) {
                                    "vec","overrightarrow" -> "→"
                                    "bar","overline" -> "¯"
                                    "hat","widehat" -> "^"
                                    "dot" -> "·"
                                    "ddot" -> "¨"
                                    else -> "~"
                                }
                                out += MathSegment.Accent(symbol,nested(g.first))
                                i = g.second
                                continue
                            }
                            in SYMBOLS -> {
                                buf.append(SYMBOLS[cmd])
                                // In g\circ f the separator terminates the command, not the expression.
                                if (cmd=="circ" && src.getOrNull(j)==' ') j++
                            }
                            in FUNCTIONS -> {
                                if (buf.lastOrNull()?.isLetterOrDigit() == true) buf.append(' ')
                                buf.append(cmd)
                            }
                            else -> {
                                // Unknown notation stays readable as typed, including its argument.
                                buf.append('\\').append(cmd)
                                while (src.getOrNull(j) == '{') {
                                    val g = requireNotNull(readGroup(src,j,src.length))
                                    buf.append(src,j,g.second)
                                    j = g.second
                                }
                            }
                        }
                        i = j
                        continue
                    }
                }
                if ((c == '_' || c == '^') && i + 1 < src.length) {
                    val next = src[i+1]
                    val word = c == '_' && i >= 2 && src[i-1].isAsciiLetter() && src[i-2].isAsciiLetter() &&
                        next.isAsciiLetter() && src.getOrNull(i+2)?.isAsciiLetter() == true
                    if (!word && (next.isAsciiLetter() || next.isDigit() || next in "{\\+-αβγδεζηθικλμνξοπρστυφχψω")) {
                        val g = readGroup(src,i+1,src.length)
                        if (g != null && g.first.isNotEmpty()) {
                            val body = nested(g.first)
                            val part = if (c=='^' && g.first=="\\circ") "°" else runsToPlain(flatten(body))
                            if (part == "°" || part == "′") buf.append(part)
                            else {
                                flush()
                                if (body.any { it !is MathSegment.Run || it.style!=MathRunStyle.PLAIN }) {
                                    out += MathSegment.Script(body,c=='_')
                                } else out += MathSegment.Run(part,if (c == '_') MathRunStyle.SUB else MathRunStyle.SUP)
                            }
                            i = g.second
                            continue
                        }
                    }
                }
                if (c == '{') {
                    val g = requireNotNull(readGroup(src,i,src.length))
                    // Preserve bare set braces, remove only unambiguous grouping braces.
                    if (',' in g.first || "\\mid" in g.first || '|' in g.first) buf.append('{')
                    flush()
                    out += read(g.first,depth+1,style)
                    if (',' in g.first || "\\mid" in g.first || '|' in g.first) buf.append('}')
                    i = g.second
                    continue
                }
                buf.append(c)
                i++
            }
            flush()
            val merged = mergeSegments(out)
            return if (slash && src.length <= 8000 && '/' in src && "://" !in src) promoteSlashFractions(merged) else merged
        }
    }

    private fun flatten(parts: List<MathSegment>): List<MathRun> {
        val out = mutableListOf<MathRun>()
        for ((index,seg) in parts.withIndex()) {
            when (seg) {
                is MathSegment.Run -> out += MathRun(seg.text,seg.style)
                is MathSegment.Fraction -> {
                    val num = runsToPlain(seg.num)
                    val den = runsToPlain(seg.den)
                    val attached = (parts.getOrNull(index+1) as? MathSegment.Run)?.text?.firstOrNull()
                    val group = attached?.let { it.isAsciiLetter() || it.isDigit() || it == '(' } == true
                    if (group) out += MathRun("(")
                    if (!isAtomic(num)) out += MathRun("(")
                    out += seg.num
                    if (!isAtomic(num)) out += MathRun(")")
                    out += MathRun("/")
                    val wrap = !isAtomic(den) || group && den.length > 1
                    if (wrap) out += MathRun("(")
                    out += seg.den
                    if (wrap) out += MathRun(")")
                    if (group) out += MathRun(")·")
                }
                is MathSegment.Sqrt -> {
                    val name = when (seg.index) {
                        null, "", "2" -> "√"
                        "3" -> "∛"
                        "4" -> "∜"
                        else -> mapUnicode(seg.index,UNICODE_SUP,"^") + "√"
                    }
                    val wrap = !isAtomic(runsToPlain(seg.body))
                    out += MathRun(if (wrap) name + "(" else name)
                    out += seg.body
                    if (wrap) out += MathRun(")")
                }
                is MathSegment.Grid -> out += MathRun(gridPlain(seg))
                is MathSegment.Script -> out += MathRun(plainSegments(seg.body),if (seg.lower) MathRunStyle.SUB else MathRunStyle.SUP)
                is MathSegment.Labelled -> {
                    out += flatten(seg.body)
                    if (seg.above.isNotEmpty()) out += MathRun("[" + plainSegments(seg.above) + "]")
                    if (seg.below.isNotEmpty()) out += MathRun("[下标 " + plainSegments(seg.below) + "]")
                }
                is MathSegment.Accent -> {
                    val value = plainSegments(seg.body)
                    val mark = when (seg.symbol) {
                        "→" -> '\u20d7'; "¯" -> '\u0304'; "^" -> '\u0302'
                        "·" -> '\u0307'; "¨" -> '\u0308'; else -> '\u0303'
                    }
                    out += MathRun(if (value.length == 1) value + mark else seg.symbol + "(" + value + ")")
                }
            }
        }
        return mergeRuns(out)
    }

    fun plainSegments(parts: List<MathSegment>) = runsToPlain(flatten(parts))

    private fun gridPlain(grid: MathSegment.Grid): String {
        val rows = grid.rows.map { row ->
            buildString {
                row.forEachIndexed { i,cell ->
                    if (i in grid.rules) append(" | ")
                    else if (i > 0) append(when (grid.kind) {
                        "aligned","align","split" -> " "
                        "cases","dcases","rcases" -> "，"
                        else -> ", "
                    })
                    append(plainSegments(cell))
                }
                if (row.size in grid.rules) append(" |")
            }
        }
        val body = rows.joinToString("; ")
        return when {
            grid.kind in setOf("cases","dcases","rcases") -> "{$body}"
            grid.kind == "binom" -> "C(" + rows.joinToString(", ") + ")"
            grid.kind in setOf("aligned","align","split","gathered","gather","equation") -> rows.joinToString("\n")
            grid.left == "|" && grid.right == "|" -> "det([" + rows.joinToString("], [") + "])"
            grid.left.isEmpty() && grid.right.isEmpty() -> "[$body]"
            else -> grid.left + body + grid.right
        }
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
            return null
        }
        if (src[i] == '\\' && i + 1 < end && src[i + 1].isAsciiLetter()) {
            var j = i + 1
            while (j < end && src[j].isAsciiLetter()) j++
            return src.substring(i, j) to j
        }
        val next = (i + Character.charCount(src.codePointAt(i))).coerceAtMost(end)
        return src.substring(i, next) to next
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
    private const val POWER_DIGITS = "⁰¹²³⁴⁵⁶⁷⁸⁹⁺⁻"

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

        fun sliceToRuns(from: Int, to: Int, operand: Boolean = false): List<MathRun> {
            val raw = mutableListOf<MathRun>()
            for (k in from until to) {
                val c = chars[k]
                val power = if (operand && c.style == MathRunStyle.PLAIN) POWER_DIGITS.indexOf(c.ch) else -1
                val sc = if (power < 0) c else StyledChar("0123456789+-"[power],MathRunStyle.SUP)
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

        // Extend the denominator only when the exponent immediately follows its
        // own atom/group. In (m/s)² the ')' belongs to the enclosing expression.
        fun withPower(end: Int): Int {
            var k=end
            while (k < chars.size && (chars[k].style == MathRunStyle.SUP ||
                    chars[k].style == MathRunStyle.PLAIN && chars[k].ch in POWER_DIGITS)) k++
            return k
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
                        if (depth == 0) return withPower(k + 1)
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
            return if (k > p) withPower(k) else null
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
                        val denRuns = sliceToRuns(da, db, operand = true)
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

/** Editable, offline representation. No span objects or replacement placeholders are persisted. */
internal fun formatMathPlain(raw: String): String = CoachMathText.plain(raw)

/** Thumbnail only. Never cut through a TeX command/environment, script pair or code point. */
internal fun coachMathPreview(raw: String, maxChars: Int): String {
    if (maxChars <= 0) return ""
    val plain = formatMathPlain(raw).replace(Regex("""\s+""")," ").trim()
    if (plain.length <= maxChars) return plain
    val budget = maxChars - 1
    val prefix = StringBuilder()
    for (part in CoachMathText.parseSegments(raw)) {
        if (part !is MathSegment.Run || part.style != MathRunStyle.PLAIN || '\\' in part.text) break
        val before = prefix.length
        for (c in part.text) {
            if (prefix.length >= budget || c in "{[(√∛∜" || c.isSurrogate()) break
            prefix.append(c)
        }
        if (prefix.length >= budget || prefix.length - before < part.text.length) break
    }
    val start = prefix.toString().replace(Regex("""\s+""")," ").trim()
    val word = start.indexOfLast { it in "，。！；：、,;: " }
    val preview = if (word >= start.length / 2) start.take(word+1) else start.trimEnd { it.isAsciiLetter() || it.isDigit() }
    return preview.trimEnd() + "…"
}

/** InkText only breaks at hard newlines. Measure the actual target typeface before insertion. */
internal fun wrapCoachPlain(text: String, maxWidthPx: Float, measure: (String) -> Float): String {
    if (maxWidthPx <= 0f || !maxWidthPx.isFinite() || text.isEmpty()) return text
    return text.split('\n').joinToString("\n") { line ->
        if (line.isEmpty() || measure(line) <= maxWidthPx) return@joinToString line
        buildString {
            var start = 0
            while (start < line.length) {
                var lo = start
                var hi = minOf(line.length, start + 2048)
                while (lo < hi) {
                    val mid = (lo + hi + 1) ushr 1
                    if (measure(line.substring(start,mid)) <= maxWidthPx) lo = mid else hi = mid - 1
                }
                var end = lo
                if (end < line.length) {
                    val boundary = (end - 1 downTo start + (end-start)/2).firstOrNull {
                        line[it] in "，。、；：？！,;: =+−→⇔" || line[it] in '\u3400'..'\u9fff'
                    }
                    if (boundary != null) end = boundary + 1
                    if (line[end].isLowSurrogate()) end--
                    while (end > start && line[end].category in setOf(CharCategory.NON_SPACING_MARK,CharCategory.ENCLOSING_MARK)) end--
                }
                if (end <= start) end = start + Character.charCount(line.codePointAt(start))
                if (start > 0) append('\n')
                append(line,start,end)
                start = end
            }
        }
    }
}
