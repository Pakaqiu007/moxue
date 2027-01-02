package com.allient.folio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CoachExactMathTest {
    private val math = CoachExactMath

    @Test fun determinantStepDistinguishesTheMissingConstant() {
        val a = listOf(
            listOf("2", "2", "1"),
            listOf("1", "3", "1"),
            listOf("1", "2", "x"),
        )
        assertEquals("x+5", math.trace(a))
        assertEquals("4x-3", math.determinant(a))
        assertEquals(false, math.equivalent("4x", "4x-3"))
        assertEquals(true, math.equivalent("6x+2+2-(3+2x+4)", "4x−3"))
        assertEquals(true, math.equivalent("-3 + 4 × x", "4x-3"))
    }

    @Test fun productsCommuteAndUnaryMinusFollowsPowers() {
        assertEquals(true, math.equivalent("(x+y)(x-y)", "(x-y)·(y+x)"))
        assertEquals(true, math.equivalent("（x−2y）²", "4y^2-4yx+x^{2}"))
        assertEquals(true, math.equivalent("a(b+c)-c⋅a", "b*a"))
        assertEquals(true, math.equivalent("−x^2 + (-x)^2 + x*-(-y)", "+xy"))
        assertEquals(false, math.equivalent("-x²", "(-x)²"))
        assertEquals(true, math.equivalent("x^0 + (x-x)^3", "1"))
        assertEquals(false, math.equivalent("x+y", "x+z"))
    }

    @Test fun rationalCoefficientsAreExact() {
        assertEquals(true, math.equivalent("(x+y)/3+x/6-y÷(-6)", ".5(x+y)"))
        assertEquals(true, math.equivalent("0.1+0.2", "3/10"))
        assertEquals(true, math.equivalent("x/(2+3) + (1/5)x", "2x/5"))
        assertEquals(false, math.equivalent("1/3", "0.33333333333333333333"))
        assertEquals(false, math.equivalent("9007199254740993x", "9007199254740992x"))
    }

    @Test fun expandedDerivativeOfDegreeEightProduct() {
        // Product rule for (x²+1)³(x-2)².
        val rule = "6x(x²+1)^2(x-2)^2+2(x-2)(x²+1)^3"
        val expanded = "8x^7-28x^6+42x^5-60x^4+60x^3-36x^2+26x-4"
        assertEquals(true, math.equivalent(rule, expanded))
        assertEquals(false, math.equivalent(rule, expanded.replace("42x", "41x")))
    }

    @Test fun vandermondeAlternatesAndVanishesForRepeatedRows() {
        val rows = listOf("a", "b", "c").map { listOf("1", it, "$it^2") }
        val product = "(b-a)(c-a)(c-b)"
        assertEquals(true, math.equivalent(requireNotNull(math.determinant(rows)), product))
        val swapped = listOf(rows[1], rows[0], rows[2])
        assertEquals(true, math.equivalent(requireNotNull(math.determinant(swapped)), "-($product)"))
        assertEquals("0", math.determinant(listOf(rows[0], rows[1], rows[0])))
    }

    @Test fun tridiagonalOrderFourAndRationalOrderTwoHaveCanonicalForms() {
        val tridiagonal = listOf(
            listOf("x", "-1", "0", "0"),
            listOf("-1", "x", "-1", "0"),
            listOf("0", "-1", "x", "-1"),
            listOf("0", "0", "-1", "x"),
        )
        assertEquals("4x", math.trace(tridiagonal))
        assertEquals("x^4-3x^2+1", math.determinant(tridiagonal))
        val rational = listOf(listOf("x/2", "1/3"), listOf("2", "3x+1"))
        assertEquals("7x/2+1", math.trace(rational))
        assertEquals("3x^2/2+x/2-2/3", math.determinant(rational))
        assertEquals("ad-bc", math.determinant(listOf(listOf("a", "b"), listOf("c", "d"))))
    }

    @Test fun invalidMatricesFailEvenForUnusedEntries() {
        for (rows in listOf(
            emptyList(), listOf(listOf("1")), List(5) { List(5) { "0" } },
            listOf(listOf("1", "2"), listOf("3")),
            listOf(listOf("1", "sin(x)"), listOf("0", "1")),
            listOf(listOf("0", "0"), listOf("1/0", "1")),
        )) {
            assertNull(math.trace(rows))
            assertNull(math.determinant(rows))
        }
    }

    @Test fun unsupportedOrAmbiguousInputNeverProducesAVerdict() {
        for (bad in listOf(
            "", " ", "x=3", "x+1=2", "x:=2", "x<y", "x+?", "x!", "√x", "π", "x\u0000",
            "sin(x)", "cosx", "ln(x)", "log", "exp(x)", "f(x)", "det(A)", "foo(x)", "abc(x)",
            "1e-3", "2E+10",
            "1/0", "x/(2-2)", "0/x", "1/(x-x+1)", "x/(2y)", "1/2x", "0*(1/x)",
            "1 2", "1..2", "2.3.4", "x2", "x+", "*x", "x**2", "()", "(x", "x)",
            "0^0", "x^-1", "x^y", "x^2.5", "x^2^3", "x^", "x^{}", "x²^2",
        )) {
            assertNull(bad, math.equivalent(bad, bad))
            assertNull(bad, math.equivalent("1", bad))
        }
    }

    @Test fun syntaxAndAlgebraHaveIndependentLimits() {
        for (bad in listOf(
            "(".repeat(32) + "x" + ")".repeat(32), "-".repeat(10000) + "x",
            "x^99999999999999", "x¹³", "(x^8)^8", "9".repeat(100), "(9999999999^8)^2",
            "(a+b+c+d+x+y+z)^8", "((a+b+c+d)^4)^3",
        )) assertNull(math.equivalent(bad, "0"))
        val expensive = List(4) { List(4) { "(a+b+c+d)^6" } }
        assertNull(math.trace(expensive))
        assertNull(math.determinant(expensive))
    }
}
