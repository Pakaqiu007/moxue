package com.allient.folio

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class CoachMathCorpusTest {
    @Test fun nativeStudyExamplesHaveNoUnparsedControlWords() {
        val rows=File("src/androidTest/assets/coach-math-corpus.tsv").readLines().filter { it.isNotBlank() }
        assertTrue(rows.size >= 104)
        val bad=mutableListOf<String>()
        rows.forEachIndexed { i,row ->
            val tex=row.substringAfter('\t')
            val linear=CoachMathText.plain(tex)
            val painted=CoachMathText.plainSegments(CoachMathText.parseSegments(tex))
            for (value in setOf(linear,painted)) {
                if (value.isBlank() || '\\' in value || '\uFFFD' in value || value.any { it.isISOControl() && it!='\n' })
                    bad.add("row "+(i+1)+" "+value.take(160))
            }
        }
        assertTrue(bad.joinToString("\n"),bad.isEmpty())
    }
    @Test fun unitPrefixesOperatorsAndPhysicalQuantitiesAreNotDropped() {
        assertEquals("m/s^{2}",CoachPhysics.unit("""\metre\per\second\squared"""))
        assertEquals("μF",CoachPhysics.unit("""\micro\farad"""))
        assertEquals("N m",CoachPhysics.unit("""\newton\metre"""))
        assertEquals("\\unknownUnit",CoachPhysics.unit("\\unknownUnit"))
        assertEquals("1.2 × 10^{-3}",CoachPhysics.number("1.2e-3"))
        assertTrue(formatMathPlain("""\SI{1.2e-3}{\ampere}""").contains("10⁻³ A"))
        assertTrue(formatMathPlain("""\dv[2]{x}{t}""").contains("d²x"))
        assertTrue(formatMathPlain("""\pdv{f}{x}""").contains("∂f"))
        assertEquals("90°",formatMathPlain("""90^\circ"""))
        assertEquals("g∘f",formatMathPlain("""g\circ f"""))
        assertTrue(CoachMathText.parseSegments("""e^{-\frac{x^2}{2}}""").last() is MathSegment.Script)
    }
}
