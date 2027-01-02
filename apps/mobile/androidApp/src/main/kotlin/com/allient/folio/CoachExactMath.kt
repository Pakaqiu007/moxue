package com.allient.folio

import java.math.BigInteger

/** Partial decision procedure for polynomial identities. Invalid or expensive inputs yield null. */
internal object CoachExactMath {
    private const val MAX_LENGTH = 512
    private const val MAX_DEGREE = 12
    private const val MAX_TERMS = 128
    private const val MAX_BITS = 256
    private const val SUPERSCRIPTS = "⁰¹²³⁴⁵⁶⁷⁸⁹"

    // Only conventional variable products may run together. Other letters need an explicit
    // operator, so an identifier such as sin, ln, det or foo never becomes a product.
    private const val IMPLICIT = "abcduvwxyz"

    fun equivalent(a: String, b: String): Boolean? = bounded { parse(a) == parse(b) }

    data class Derivative(val formula: String, val value: String)

    /** Differentiate a polynomial and substitute a rational point without floating point or eval. */
    fun derivativeAt(expression: String, variable: Char, point: String): Derivative? = bounded {
        require(variable in 'a'..'z' && variable in expression)
        require(expression.filter(Char::isLetter).all { it == variable })
        require(point.none(Char::isLetter))
        val at = parse(point).terms[""] ?: Rational(BigInteger.ZERO)
        var derivative = zero
        var value = Rational(BigInteger.ZERO)
        for ((key, coefficient) in parse(expression).terms) {
            if (key.isEmpty()) continue
            val c = coefficient * Rational(BigInteger.valueOf(key.length.toLong()))
            derivative = add(derivative, Poly(mapOf(key.dropLast(1) to c)))
            var term = c
            repeat(key.length - 1) { term *= at }
            value += term
        }
        Derivative(derivative.render(), constant(value).render())
    }

    fun constantPart(expression: String): String? = bounded {
        parse(expression).terms[""]?.let { constant(it).render() } ?: "0"
    }

    fun simplify(expression: String): String? = bounded { parse(expression).render() }

    fun determinant(rows: List<List<String>>): String? = bounded { det(matrix(rows)).render() }

    fun trace(rows: List<List<String>>): String? = bounded {
        val m = matrix(rows)
        m.indices.fold(zero) { sum, i -> add(sum, m[i][i]) }.render()
    }

    /** Explain only a difference visible in the coefficients, without guessing a hidden step. */
    fun difference(observed: String, expected: String): String? = bounded {
        val a = parse(observed).terms
        val b = parse(expected).terms
        val term = (a.keys + b.keys).singleOrNull { a[it] != b[it] } ?: return@bounded null
        when {
            term !in a -> if (term.isEmpty()) "漏掉常数项" else "漏项"
            term !in b -> if (term.isEmpty()) "多了常数项" else "多了一项"
            a[term] == -b.getValue(term) -> "符号写反"
            term.isEmpty() -> "常数项有误"
            else -> "系数有误"
        }
    }

    /** Constant coefficients of the signed diagonal products, checked against
     * the independently evaluated determinant. No inferred terms from prose. */
    fun constantSum(rows: List<List<String>>): String? = bounded {
        val m = matrix(rows)
        if (m.size !in 2..3) return@bounded null
        val signed = mutableListOf<String>()
        for (reverse in listOf(false,true)) for (j in 0 until if (m.size==3) 3 else 1) {
            val product = m.indices.fold(one) { p,i ->
                val col=(i+j)%m.size
                multiply(p,m[i][if(reverse) m.lastIndex-col else col])
            }
            val c = product.terms[""] ?: continue
            val term = constant(if (reverse) -c else c).render()
            signed += if (signed.isEmpty() || term.startsWith("-")) term else "+$term"
        }
        val sum=signed.joinToString("")
        if (signed.size<2 || sum.length>36 || parse(sum).terms[""]!=det(m).terms[""]) return@bounded null
        "$sum=" + parse(sum).render()
    }

    /** Optional display calculation. The verdict still uses the independent minor expansion. */
    fun expansion(rows: List<List<String>>, trace: Boolean): String? = bounded {
        val m = matrix(rows)
        fun term(p: Poly): String {
            val s = p.render()
            return if (p.terms.size > 1 || s.startsWith('-')) "($s)" else s
        }
        val expression = when {
            trace -> m.indices.joinToString("+") { term(m[it][it]) }
            m.size == 3 -> {
                // Sarrus: cycle columns in both directions, one factor per row.
                fun diagonals(reverse: Boolean) = m.indices.joinToString("+") { j ->
                    val product = m.indices.fold(one) { p, i ->
                        val col = (i + j) % 3
                        multiply(p, m[i][if (reverse) 2 - col else col])
                    }
                    term(product)
                }
                diagonals(false) + "-(" + diagonals(true) + ")"
            }
            else -> m.indices.joinToString("") { j ->
                val minor = m.drop(1).map { row -> row.filterIndexed { k, _ -> k != j } }
                val sign = if (j == 0) "" else if (j % 2 == 0) "+" else "-"
                sign + term(m[0][j]) + "×" + term(det(minor))
            }
        }
        expression.takeIf { it.length <= 240 }
    }

    data class Invariant(val a: String, val d: String, val solvedY: String?)
    data class Similarity(val trace: Invariant, val determinant: Invariant, val x: String, val y: String)

    /** Only a unique affine solution with a full eigenbasis can verify a diagonal similarity. */
    fun similarity(rows: List<List<String>>, diagonal: List<String>): Similarity? = bounded {
        val m = matrix(rows)
        require(diagonal.size == m.size)
        val d = diagonal.map { parse(it) }
        val trA = m.indices.fold(zero) { sum, i -> add(sum, m[i][i]) }
        val trD = d.fold(zero) { sum, v -> add(sum, v) }
        val detA = det(m)
        val detD = d.fold(one) { p, v -> multiply(p, v) }
        val t = add(trA, trD, subtract = true)
        val u = add(detA, detD, subtract = true)
        require((t.terms.keys + u.terms.keys).all { it == "" || it == "x" || it == "y" })
        val z = Rational(BigInteger.ZERO)
        fun Poly.coeff(k: String) = terms[k] ?: z
        fun cross(i: String, j: String) = t.coeff(i) * u.coeff(j) - t.coeff(j) * u.coeff(i)
        // Cramer's rule. A zero divisor or an oversized rational declines the proof.
        val divisor = cross("x", "y")
        val x = cross("y", "") / divisor
        val y = cross("", "x") / divisor
        fun value(p: Poly): Rational = p.terms.entries.fold(z) { sum, (monomial, c) ->
            sum + monomial.fold(c) { product, v ->
                require(v == 'x' || v == 'y')
                product * if (v == 'x') x else y
            }
        }
        val atSolution = m.map { row -> row.map(::value) }
        for ((lambda, multiplicity) in d.map(::value).groupingBy { it }.eachCount()) {
            // Trace and determinant alone can agree even for a non-diagonalizable matrix.
            val shifted = atSolution.mapIndexed { i, row ->
                row.mapIndexed { j, v -> if (i == j) v - lambda else v }.toMutableList()
            }.toMutableList()
            var rank = 0
            for (j in m.indices) {
                val pivot = (rank until m.size).firstOrNull { shifted[it][j] != z } ?: continue
                val row = shifted[pivot]
                shifted[pivot] = shifted[rank]
                shifted[rank++] = row
                for (i in rank until m.size) {
                    val factor = shifted[i][j] / row[j]
                    for (k in j until m.size) shifted[i][k] = shifted[i][k] - factor * row[k]
                }
            }
            require(m.size - rank == multiplicity)
        }
        fun invariant(a: Poly, b: Poly, diff: Poly): Invariant {
            val k = diff.coeff("y")
            val solved = if (k == z) null else multiply(Poly(diff.terms - "y"), constant(Rational.of(-k.d, k.n))).render()
            return Invariant(a.render(), b.render(), solved)
        }
        Similarity(invariant(trA, trD, t), invariant(detA, detD, u), constant(x).render(), constant(y).render())
    }

    private inline fun <T> bounded(block: Evaluation.() -> T): T? = try {
        Evaluation().block()
    } catch (_: IllegalArgumentException) {
        null
    }

    private data class Rational(val n: BigInteger, val d: BigInteger = BigInteger.ONE) {
        companion object {
            fun of(n: BigInteger, d: BigInteger): Rational {
                require(d.signum() != 0)
                val gcd = n.gcd(d).let { if (d.signum() < 0) -it else it }
                val reduced = Rational(n / gcd, d / gcd)
                require(reduced.n.abs().bitLength() <= MAX_BITS && reduced.d.bitLength() <= MAX_BITS)
                return reduced
            }
        }

        operator fun unaryMinus() = Rational(-n, d)
        operator fun plus(b: Rational) = of(n * b.d + b.n * d, d * b.d)
        operator fun minus(b: Rational) = this + -b
        operator fun times(b: Rational) = of(n * b.n, d * b.d)
        operator fun div(b: Rational) = of(n * b.d, d * b.n)
    }

    // Sorted repeated letters encode a monomial (e.g. xxy). The empty key is the constant.
    // Zero coefficients are always removed, so structural equality proves the identity.
    private data class Poly(val terms: Map<String, Rational>) {
        fun render(): String = buildString {
            if (terms.isEmpty()) append('0')
            for (key in terms.keys.sortedWith(compareByDescending<String> { it.length }.thenBy { it })) {
                val c = terms.getValue(key)
                if (c.n.signum() < 0) append('-') else if (isNotEmpty()) append('+')
                if (key.isEmpty() || c.n.abs() != BigInteger.ONE) {
                    append(c.n.abs())
                    if (key.startsWith("e", ignoreCase = true)) append('*')
                }
                var i = 0
                while (i < key.length) {
                    val start = i
                    val letter = key[i++]
                    if (start > 0 && (key[start - 1] !in IMPLICIT || letter !in IMPLICIT)) append('*')
                    append(letter)
                    while (i < key.length && key[i] == letter) i++
                    if (i - start > 1) append('^').append(i - start)
                }
                if (c.d != BigInteger.ONE) append('/').append(c.d)
            }
            require(length <= MAX_LENGTH)
        }
    }

    private val zero = Poly(emptyMap())
    private val one = Poly(mapOf("" to Rational(BigInteger.ONE)))
    private fun constant(c: Rational) = if (c.n.signum() == 0) zero else Poly(mapOf("" to c))

    /** One work budget covers both sides of an identity or all cells and minors of a matrix. */
    private class Evaluation {
        private var remaining = 6000

        private fun spend(cost: Int) {
            remaining -= cost
            require(remaining >= 0)
        }

        private fun MutableMap<String, Rational>.combine(key: String, c: Rational) {
            val sum = this[key]?.plus(c) ?: c
            if (sum.n.signum() == 0) remove(key) else put(key, sum)
            require(size <= MAX_TERMS)
        }

        fun add(a: Poly, b: Poly, subtract: Boolean = false): Poly {
            spend(a.terms.size + b.terms.size)
            val result = a.terms.toMutableMap()
            for ((key, c) in b.terms) result.combine(key, if (subtract) -c else c)
            return Poly(result)
        }

        fun multiply(a: Poly, b: Poly): Poly {
            spend(a.terms.size * b.terms.size)
            val result = mutableMapOf<String, Rational>()
            for ((x, p) in a.terms) for ((y, q) in b.terms) {
                require(x.length + y.length <= MAX_DEGREE)
                result.combine((x + y).toCharArray().sortedArray().concatToString(), p * q)
            }
            return Poly(result)
        }

        fun matrix(rows: List<List<String>>): List<List<Poly>> {
            require(rows.size in 2..4 && rows.all { it.size == rows.size })
            return rows.map { row -> row.map { parse(it) } }
        }

        fun det(m: List<List<Poly>>): Poly {
            if (m.size == 1) return m[0][0]
            var sum = zero
            for ((j, entry) in m[0].withIndex()) {
                if (entry == zero) continue
                val minor = m.drop(1).map { row -> row.filterIndexed { k, _ -> k != j } }
                sum = add(sum, multiply(entry, det(minor)), subtract = j % 2 != 0)
            }
            return sum
        }

        fun parse(raw: String): Poly {
            require(raw.length in 1..MAX_LENGTH)
            val text = raw.replace('−', '-').replace('（', '(').replace('）', ')')
            return Parser(text).parse()
        }

        private inner class Parser(val text: String) {
            private var pos = 0
            private var variables = 0
            private var lastLetterEnd = -1

            private fun peek(): Char {
                while (pos < text.length && text[pos].isWhitespace()) pos++
                return text.getOrNull(pos) ?: '\u0000'
            }

            private fun Char.isVariable() = this in 'a'..'z' || this in 'A'..'Z'

            fun parse(): Poly {
                val result = sum(0)
                require(pos == text.length)
                return result
            }

            private fun sum(depth: Int): Poly {
                require(depth <= 16)
                var result = product(depth)
                while (peek() == '+' || peek() == '-') {
                    val minus = text[pos++] == '-'
                    result = add(result, product(depth), subtract = minus)
                }
                return result
            }

            private fun product(depth: Int): Poly {
                var result = factor(depth)
                while (true) {
                    val op = peek()
                    when {
                        op in "*×·⋅∗" -> {
                            pos++
                            result = multiply(result, factor(depth))
                        }
                        op == '/' || op == '÷' -> {
                            pos++
                            val before = variables
                            val divisor = factor(depth)
                            // Even a cancelled variable in a divisor is outside this grammar.
                            // Require parentheses or an explicit product for ambiguous a/bc.
                            require(variables == before && !peek().isVariable() && peek() != '(')
                            val c = requireNotNull(divisor.terms[""])
                            result = multiply(result, constant(Rational.of(c.d, c.n)))
                        }
                        op == '(' || op.isVariable() -> result = multiply(result, factor(depth))
                        else -> return result
                    }
                }
            }

            private fun factor(depth: Int): Poly {
                var negative = false
                while (peek() == '-' || peek() == '+') {
                    if (text[pos++] == '-') negative = !negative
                }
                val first = peek()
                val base = when {
                    first == '(' -> {
                        pos++
                        val value = sum(depth + 1)
                        require(peek() == ')')
                        pos++
                        value
                    }
                    first.isVariable() -> {
                        val adjacent = pos == lastLetterEnd
                        pos++
                        variables++
                        val next = peek()
                        lastLetterEnd = pos
                        if (next.isVariable()) require(first in IMPLICIT && next in IMPLICIT)
                        if (next == '(') require(!adjacent && first in IMPLICIT)
                        Poly(mapOf(first.toString() to Rational(BigInteger.ONE)))
                    }
                    else -> number()
                }
                val power = exponent()
                require(power != 0 || base != zero)
                var value = if (power == 0) one else base
                for (i in 1 until power) value = multiply(value, base)
                return if (negative) add(zero, value, subtract = true) else value
            }

            private fun number(): Poly {
                val start = pos
                while (pos < text.length && text[pos] in '0'..'9') pos++
                var scale = 0
                if (text.getOrNull(pos) == '.') {
                    val fraction = ++pos
                    while (pos < text.length && text[pos] in '0'..'9') pos++
                    scale = pos - fraction
                    require(scale > 0)
                }
                require(pos - start in 1..78)
                // Scientific notation must not be read as a coefficient times variable e.
                require(text.getOrNull(pos) != 'e' && text.getOrNull(pos) != 'E')
                val digits = text.substring(start, pos).replace(".", "")
                return constant(Rational.of(BigInteger(digits), BigInteger.TEN.pow(scale)))
            }

            private fun exponent(): Int {
                val superscript = peek() in SUPERSCRIPTS
                if (!superscript && peek() != '^') return 1
                var close: Char? = null
                if (!superscript) {
                    pos++
                    close = when (peek()) {
                        '(' -> ')'
                        '{' -> '}'
                        else -> null
                    }
                    if (close != null) pos++
                    if (peek() == '+') pos++
                    peek()
                }
                val digits = if (superscript) SUPERSCRIPTS else "0123456789"
                val start = pos
                var n = 0
                while (pos < text.length && text[pos] in digits) {
                    n = n * 10 + digits.indexOf(text[pos++])
                    require(n <= MAX_DEGREE)
                }
                require(pos - start in 1..2)
                if (close != null) {
                    require(peek() == close)
                    pos++
                }
                return n
            }
        }
    }
}
