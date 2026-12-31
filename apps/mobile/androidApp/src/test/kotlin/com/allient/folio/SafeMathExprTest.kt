package com.allient.folio

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.E
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt

class SafeMathExprTest {
    @Test fun evaluatesArithmeticPrecedenceAndUnaryMinusOnPower() {
        assertEquals(14.0, SafeMathExpr.parse("2 + 3 * 4").eval(0.0), 1e-9)
        assertEquals(20.0, SafeMathExpr.parse("(2 + 3) * 4").eval(0.0), 1e-9)
        // Standard math: -x^2 = -(x^2) = -9 at x=3
        assertEquals(-9.0, SafeMathExpr.parse("-x^2").eval(3.0), 1e-9)
        assertEquals(9.0, SafeMathExpr.parse("(-x)^2").eval(3.0), 1e-9)
        // Right-associative power: 2^3^2 = 2^9 = 512
        assertEquals(512.0, SafeMathExpr.parse("2^3^2").eval(0.0), 1e-9)
    }

    @Test fun supportsImplicitMultiplicationUnicodeAndFunctions() {
        assertEquals(13.0, SafeMathExpr.parse("2x + 3").eval(5.0), 1e-9)
        assertEquals(15.0, SafeMathExpr.parse("(x+1)(x-1)").eval(4.0), 1e-9)
        assertEquals(2.0 * sin(PI / 6.0), SafeMathExpr.parse("y = 2sin(x)").eval(PI / 6.0), 1e-9)
        assertEquals(-4.0 + 4.0 - 3.0, SafeMathExpr.parse("f(x) = −x² + 2×x − 3").eval(2.0), 1e-9)
        assertEquals(sqrt(5.0), SafeMathExpr.parse("√(x + 1)").eval(4.0), 1e-9)
        assertEquals(PI * E, SafeMathExpr.parse("π * e").eval(0.0), 1e-9)
        assertEquals(2.0, SafeMathExpr.parse("abs(x - 5)").eval(3.0), 1e-9)
        assertEquals(1.0, SafeMathExpr.parse("ln(e)").eval(0.0), 1e-9)
        assertEquals(2.0, SafeMathExpr.parse("log10(100)").eval(0.0), 1e-9)
    }

    @Test fun domainErrorsReturnNaNWithoutThrowing() {
        assertTrue(SafeMathExpr.parse("1 / x").eval(0.0).isNaN())
        assertTrue(SafeMathExpr.parse("sqrt(x)").eval(-4.0).isNaN())
        assertTrue(SafeMathExpr.parse("ln(x)").eval(0.0).isNaN())
        assertTrue(SafeMathExpr.parse("x").eval(Double.NaN).isNaN())
    }

    @Test fun rejectsInjectionUnknownIdentifiersAndOverlyComplexExpressions() {
        val bad = listOf(
            "",
            "   ",
            "alert(1)",
            "window.location",
            "Math.sin(x)",
            "eval('x')",
            "x; 1+1",
            "2 + (3 * x",
            "x + " + "1+".repeat(90) + "1",
            "(".repeat(30) + "x" + ")".repeat(30),
        )
        for (expr in bad) {
            assertTrue("Should reject: $expr", runCatching { SafeMathExpr.parse(expr) }.isFailure)
        }
    }
}
