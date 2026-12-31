package com.allient.folio

import kotlin.math.*

/**
 * Pure-Kotlin bounded math expression parser & evaluator for VISUAL function curves.
 * Zero JavaScript, zero WebView, zero reflection. Bounded length, token count, and AST depth.
 */
internal class SafeMathExpr private constructor(private val root: Node) {
    private sealed interface Node {
        fun eval(x: Double): Double
        data class Const(val v: Double) : Node { override fun eval(x: Double) = v }
        data object Var : Node { override fun eval(x: Double) = x }
        data class Neg(val a: Node) : Node { override fun eval(x: Double) = -a.eval(x) }
        data class Bin(val op: Char, val l: Node, val r: Node) : Node {
            override fun eval(x: Double): Double {
                val a = l.eval(x)
                val b = r.eval(x)
                return when (op) {
                    '+' -> a + b
                    '-' -> a - b
                    '*' -> a * b
                    '/' -> if (b == 0.0) Double.NaN else a / b
                    '^' -> a.pow(b)
                    else -> Double.NaN
                }
            }
        }
        data class Fn(val name: String, val arg: Node) : Node {
            override fun eval(x: Double): Double {
                val v = arg.eval(x)
                if (!v.isFinite()) return Double.NaN
                return when (name) {
                    "sin" -> sin(v)
                    "cos" -> cos(v)
                    "tan" -> tan(v)
                    "asin", "arcsin" -> asin(v)
                    "acos", "arccos" -> acos(v)
                    "atan", "arctan" -> atan(v)
                    "sinh" -> sinh(v)
                    "cosh" -> cosh(v)
                    "tanh" -> tanh(v)
                    "sqrt" -> if (v < 0.0) Double.NaN else sqrt(v)
                    "cbrt" -> cbrt(v)
                    "abs" -> abs(v)
                    "ln" -> if (v <= 0.0) Double.NaN else ln(v)
                    "log", "log10", "lg" -> if (v <= 0.0) Double.NaN else log10(v)
                    "log2" -> if (v <= 0.0) Double.NaN else log2(v)
                    "exp" -> exp(v)
                    "floor" -> floor(v)
                    "ceil" -> ceil(v)
                    "sign" -> sign(v)
                    else -> Double.NaN
                }
            }
        }
    }

    fun eval(x: Double): Double {
        if (!x.isFinite()) return Double.NaN
        val out = root.eval(x)
        return if (out.isFinite()) out else Double.NaN
    }

    companion object {
        private const val MAX_LEN = 160
        private const val MAX_TOKENS = 128
        private const val MAX_DEPTH = 24
        private val FUNCTIONS = setOf(
            "sin", "cos", "tan", "asin", "acos", "atan",
            "arcsin", "arccos", "arctan",
            "sinh", "cosh", "tanh", "sqrt", "cbrt", "abs",
            "ln", "log", "log10", "lg", "log2", "exp", "floor", "ceil", "sign",
        )

        private sealed interface Tok {
            data class Num(val v: Double) : Tok
            data class Id(val s: String) : Tok
            data class Op(val c: Char) : Tok
            data object LParen : Tok
            data object RParen : Tok
        }

        private val LEADING_ASSIGN = Regex("""^(?:y|f\s*\(\s*x\s*\))\s*=""", RegexOption.IGNORE_CASE)

        private fun preprocess(raw: String): String {
            var s = raw.trim().replaceFirst(LEADING_ASSIGN, "").trim()
            require(s.isNotBlank() && s.length <= MAX_LEN) { "Expression empty or too long" }
            val sb = StringBuilder(s.length + 16)
            for (ch in s) {
                when (ch) {
                    '−', '–', '—' -> sb.append('-')
                    '×', '·', '∙' -> sb.append('*')
                    '÷' -> sb.append('/')
                    '²' -> sb.append("^2")
                    '³' -> sb.append("^3")
                    'π' -> sb.append("pi")
                    '√' -> sb.append("sqrt")
                    '（' -> sb.append('(')
                    '）' -> sb.append(')')
                    else -> sb.append(ch)
                }
            }
            return sb.toString()
        }

        private fun tokenize(src: String): List<Tok> {
            val out = mutableListOf<Tok>()
            var i = 0
            while (i < src.length) {
                val c = src[i]
                when {
                    c.isWhitespace() -> i++
                    c.isDigit() || c == '.' -> {
                        val start = i
                        var dots = 0
                        while (i < src.length && (src[i].isDigit() || src[i] == '.')) {
                            if (src[i] == '.') dots++
                            i++
                        }
                        require(dots <= 1) { "Invalid number" }
                        val num = src.substring(start, i).toDoubleOrNull()
                            ?: throw IllegalArgumentException("Bad number")
                        require(num.isFinite())
                        out += Tok.Num(num)
                    }
                    c.isLetter() -> {
                        val start = i
                        while (i < src.length && (src[i].isLetter() || src[i].isDigit())) i++
                        val word = src.substring(start, i).lowercase()
                        when {
                            word in FUNCTIONS || word == "pi" || word == "e" || word == "x" || word == "t" -> out += Tok.Id(word)
                            // Allow compact implicit multiplication like "2x" (handled by number+id) or "xsin" not needed,
                            // but split leading single var like "x" followed by function or constant if needed.
                            word.length > 1 && (word[0] == 'x' || word[0] == 't') && word.substring(1) in FUNCTIONS -> {
                                out += Tok.Id(word[0].toString())
                                out += Tok.Id(word.substring(1))
                            }
                            else -> throw IllegalArgumentException("Unknown identifier: $word")
                        }
                    }
                    c in "+-*/^" -> { out += Tok.Op(c); i++ }
                    c == '(' -> { out += Tok.LParen; i++ }
                    c == ')' -> { out += Tok.RParen; i++ }
                    c == '|' -> throw IllegalArgumentException("Use abs(...) instead of |...|")
                    else -> throw IllegalArgumentException("Disallowed character: $c")
                }
                require(out.size <= MAX_TOKENS) { "Too many tokens" }
            }
            require(out.isNotEmpty())
            return out
        }

        fun parse(raw: String): SafeMathExpr {
            val tokens = tokenize(preprocess(raw))
            var pos = 0
            var nodes = 0
            fun countNode(): Unit {
                nodes++
                require(nodes <= MAX_TOKENS) { "Expression too complex" }
            }
            fun peek(): Tok? = tokens.getOrNull(pos)
            fun next(): Tok = tokens.getOrNull(pos++) ?: throw IllegalArgumentException("Unexpected end of expression")

            fun startsImplicitMul(tok: Tok?): Boolean = when (tok) {
                is Tok.LParen, is Tok.Id -> true
                else -> false
            }

            lateinit var parseExpr: (Int) -> Node
            lateinit var parsePow: (Int) -> Node

            fun parsePrimary(depth: Int): Node {
                require(depth <= MAX_DEPTH) { "Nesting too deep" }
                countNode()
                return when (val t = next()) {
                    is Tok.Num -> Node.Const(t.v)
                    is Tok.Id -> when (t.s) {
                        "x", "t" -> Node.Var
                        "pi" -> Node.Const(PI)
                        "e" -> Node.Const(E)
                        else -> {
                            require(t.s in FUNCTIONS)
                            if (peek() == Tok.LParen) {
                                next()
                                val arg = parseExpr(depth + 1)
                                require(peek() == Tok.RParen) { "Missing )" }
                                next()
                                Node.Fn(t.s, arg)
                            } else {
                                // Allow sqrt x or sin x without parens when unambiguously a single unary/power term
                                val arg = parsePow(depth + 1)
                                Node.Fn(t.s, arg)
                            }
                        }
                    }
                    is Tok.LParen -> {
                        val inner = parseExpr(depth + 1)
                        require(peek() == Tok.RParen) { "Missing )" }
                        next()
                        inner
                    }
                    else -> throw IllegalArgumentException("Unexpected token: $t")
                }
            }

            fun parseUnary(depth: Int): Node {
                require(depth <= MAX_DEPTH) { "Nesting too deep" }
                return when (val t = peek()) {
                    is Tok.Op -> when (t.c) {
                        '+' -> { next(); parseUnary(depth + 1) }
                        '-' -> { next(); countNode(); Node.Neg(parsePow(depth + 1)) }
                        else -> throw IllegalArgumentException("Unexpected operator: ${t.c}")
                    }
                    else -> parsePow(depth + 1)
                }
            }

            parsePow = { depth ->
                require(depth <= MAX_DEPTH) { "Nesting too deep" }
                var left = parsePrimary(depth + 1)
                if (peek() == Tok.Op('^')) {
                    next()
                    val right = parseUnary(depth + 1)
                    countNode()
                    left = Node.Bin('^', left, right)
                }
                left
            }

            fun parseMul(depth: Int): Node {
                require(depth <= MAX_DEPTH) { "Nesting too deep" }
                var left = parseUnary(depth + 1)
                while (true) {
                    val t = peek()
                    if (t == Tok.Op('*') || t == Tok.Op('/')) {
                        next()
                        val right = parseUnary(depth + 1)
                        countNode()
                        left = Node.Bin((t as Tok.Op).c, left, right)
                    } else if (startsImplicitMul(t)) {
                        val right = parsePow(depth + 1)
                        countNode()
                        left = Node.Bin('*', left, right)
                    } else break
                }
                return left
            }

            parseExpr = { depth ->
                require(depth <= MAX_DEPTH) { "Nesting too deep" }
                var left = parseMul(depth + 1)
                while (true) {
                    val t = peek()
                    if (t == Tok.Op('+') || t == Tok.Op('-')) {
                        next()
                        val right = parseMul(depth + 1)
                        countNode()
                        left = Node.Bin((t as Tok.Op).c, left, right)
                    } else break
                }
                left
            }

            val root = parseExpr(0)
            require(pos == tokens.size) { "Trailing tokens in expression" }
            return SafeMathExpr(root)
        }
    }
}
