package com.allient.folio

/** Exact local check for an explicit velocity polynomial and one requested instant.
 * A pair of equal strings from a model is not sufficient evidence. */
internal data class CoachMotion private constructor(
    val expression: String, val time: String, val proof: CoachExactMath.Derivative
) {
    companion object {
        private val stem = Regex("""(?:已知|设|若)?(?:速度)?v(?:\(t\))?=([0-9t²³⁰¹⁴⁵⁶⁷⁸⁹.+\-*/^(){}]{1,240})[,;。]?求?(?:加速度)?a\(([+\-]?\d{1,12}(?:\.\d{1,8})?)\)(?:=)?[?。]?""")
        private val splitNumber = Regex("""\d\s+\d""")
        private fun clean(s: String) = s.filterNot(Char::isWhitespace)
            .replace('−','-').replace('×','*').replace('÷','/').replace('，',',')
            .replace('；',';').replace('（','(').replace('）',')').replace('？','?')

        fun applies(s: String): Boolean {
            val input = clean(s)
            return ("v=" in input || "v(t)=" in input) && ("a(" in input || "加速度" in input)
        }

        fun read(s: String): CoachMotion? {
            if (splitNumber.containsMatchIn(s)) return null
            val (velocity,t) = stem.matchEntire(clean(s))?.destructured ?: return null
            if (velocity.contains(Regex("""[+\-]{2}|[+\-*/]$"""))) return null
            return CoachMotion(velocity,t,CoachExactMath.derivativeAt(velocity,'t',t) ?: return null)
        }
    }

    fun sameQuestion(other: CoachMotion?) = other != null && time == other.time &&
        CoachExactMath.equivalent(expression,other.expression) == true

    fun accepts(kind: String, target: String, observed: String, expected: String, rule: String): Boolean {
        val label = clean(target)
        val step = kind == "step"
        if (step && label !in setOf("a","a(t)","v'(t)")) return false
        if (!step && (kind != "final" || label != "a($time)")) return false
        val answer = if (step) proof.formula else proof.value
        fun value(s: String): Boolean {
            if (splitNumber.containsMatchIn(s)) return false
            val parts = clean(s).split('=')
            if (parts.size > 2 || parts.size == 2 && parts.first() != label) return false
            return CoachExactMath.equivalent(parts.last(),answer) == true
        }
        if (!value(observed) || !value(expected)) return false
        if (step) return clean(rule) in setOf("逐项求导","幂函数求导","幂法则","多项式逐项求导","速度对时间求导")
        return '=' !in rule && !splitNumber.containsMatchIn(rule) &&
            CoachExactMath.equivalent(clean(rule),answer) == true
    }

    fun explanation() = "按读到的 v(t)=$expression，本机求导得 a(t)=${proof.formula}，代入 t=$time 得 ${proof.value}。"
}
