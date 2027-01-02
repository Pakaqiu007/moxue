package com.allient.folio

import org.junit.Assert.*
import org.junit.Test

class CoachSlashPowerTest {
    private fun plain(runs: List<MathRun>) = CoachMathText.plainSegments(runs.map { MathSegment.Run(it.text,it.style) })
    private fun fraction(s: String) = CoachMathText.parseSegments(s).filterIsInstance<MathSegment.Fraction>().single()

    @Test fun denominatorOwnsItsPower() {
        for (s in listOf("加速度单位应为 m/s²","m/s^2","m/s^{2}","a/b²","a/b^2")) {
            val f=fraction(s)
            assertEquals(s,listOf(MathRun(if ('m' in s) "s" else "b"),MathRun("2",MathRunStyle.SUP)),f.den)
            assertTrue(s,CoachMathText.parseSegments(s).last()==f)
        }
        assertEquals("s⁻²",plain(fraction("m/s⁻²").den))
        assertEquals("(b+c)²",plain(fraction("a/(b+c)²").den))
        assertEquals("s²",plain(fraction("""\frac{m}{s^2}""").den))
    }

    @Test fun wholeFractionPowerStaysOutside() {
        for (s in listOf("(m/s)²","(m/s)^2","(a/b)²","(a/b)^2","""\frac{a}{b}^2""")) {
            val f=fraction(s)
            assertEquals(s,if ('m' in s) "s" else "b",plain(f.den))
            assertTrue(s,CoachMathText.parseSegments(s).last() is MathSegment.Run)
        }
        assertEquals("加速度单位应为 m/s²",formatMathPlain("加速度单位应为 m/s²"))
        assertEquals("(m/s)²",formatMathPlain("(m/s)^2"))
        for (s in listOf("解答/提示","3/24","https://example.test/a/b²")) {
            assertTrue(CoachMathText.parseSegments(s).none { it is MathSegment.Fraction })
        }
    }
}
