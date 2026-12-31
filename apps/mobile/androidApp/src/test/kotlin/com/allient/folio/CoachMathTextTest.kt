package com.allient.folio

import org.junit.Assert.*
import org.junit.Test

class CoachMathTextTest {
    @Test fun formatsSubscriptsSuperscriptsFractionsRootsAndSymbols() {
        // Exact user screenshot case: x_{n+1} and \ln x_n
        val runs = CoachMathText.parseRuns("尝试把 x_{n+1} 单独表示出来，并注意 \\ln x_n 的定义域要求。")
        assertTrue(runs.any { it.style == MathRunStyle.SUB && it.text == "n+1" })
        assertTrue(runs.any { it.style == MathRunStyle.SUB && it.text == "n" })
        assertEquals("尝试把 xₙ₊₁ 单独表示出来，并注意 ln xₙ 的定义域要求。", formatMathPlain("尝试把 x_{n+1} 单独表示出来，并注意 \\ln x_n 的定义域要求。"))

        // Calculus LaTeX with $...$, \frac, \sqrt, \arcsin, \le, \infty
        val latex = "\$\\frac{dy}{dx} = \\arcsin\\left(\\frac{x}{2}\\right) + \\frac{x}{\\sqrt{4 - x^2}} - \\frac{x}{\\sqrt{4 - x^2}}\$, \$|x| \\le 2\$, \$n \\to \\infty\$"
        assertEquals(
            "dy/dx = arcsin(x/2) + x/√(4 - x²) - x/√(4 - x²), |x| ≤ 2, n → ∞",
            formatMathPlain(latex),
        )

        // Exact user SOLVE card formulas
        assertEquals(
            "由 ln xₙ + e/xₙ₊₁ < 2 得 xₙ₊₁ > e/(2 - ln xₙ)，0 < xₙ < e²，2 - yₙ₊₁ < 2 - exp(yₙ)/(2 - yₙ)",
            formatMathPlain("由 ln x_n + e/x_{n+1} < 2 得 x_{n+1} > e/(2 - ln x_n)，0 < x_n < e^2，2 - y_{n+1} < 2 - exp(y_n)/(2 - y_n)"),
        )

        // AnnotatedString preserves BaselineShift spans
        val ann = formatMathAnnotated("x_{n+1} = x_n + e^{-x}")
        assertEquals("x" + "n+1" + " = x" + "n" + " + e" + "-x", ann.text)
        assertEquals(3, ann.spanStyles.size)
    }

    @Test fun preservesNormalTextAndCurrencyAndSnakeCase() {
        assertEquals("共 \$10 和 \$20", formatMathPlain("共 \$10 和 \$20"))
        assertEquals("alpha_beta_gamma", formatMathPlain("alpha_beta_gamma"))
    }

    @Test fun promotesLatexAndSlashFractionsAndSquareRootsTo2DSegments() {
        // Exact user screenshot case: slash fraction with subscript inside denominator!
        val segs = CoachMathText.parseSegments("先把不等式整理为 x_{n+1} > e/(2-ln x_n)，并检查")
        val frac = segs.filterIsInstance<MathSegment.Fraction>().single()
        assertEquals(listOf(MathRun("e")), frac.num)
        assertEquals(listOf(MathRun("2-ln x"), MathRun("n", MathRunStyle.SUB)), frac.den)

        // LaTeX \frac and \sqrt become dedicated 2D Fraction & Sqrt segments
        val latexSegs = CoachMathText.parseSegments("\\frac{dy}{dx} = \\arcsin(\\frac{x}{2}) + \\sqrt{4 - x^2}")
        assertEquals(2, latexSegs.filterIsInstance<MathSegment.Fraction>().size)
        val sq = latexSegs.filterIsInstance<MathSegment.Sqrt>().single()
        assertEquals(listOf(MathRun("4 - x"), MathRun("2", MathRunStyle.SUP)), sq.body)

        // Prose counters and Chinese slashes are NOT falsely turned into fractions
        val prose = CoachMathText.parseSegments("已用 3/24 次，支持解答/提示")
        assertTrue(prose.none { it is MathSegment.Fraction })
    }
}
