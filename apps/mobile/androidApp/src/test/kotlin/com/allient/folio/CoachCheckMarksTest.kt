package com.allient.folio

import org.junit.Assert.*
import org.junit.Test

class CoachCheckMarksTest {
    private val v = InkVersion(InkQuestion("n", "p", "q"), 1L)
    private val page = ScreenRect(0f, 0f, 1200f, 850f)
    private val line = ScreenRect(160f, 400f, 230f, 424f)
    private val prev = ScreenRect(78f, 351f, 660f, 384f)
    private val next = ScreenRect(120f, 439f, 236f, 469f)
    private val drift = ScreenRect(145f, 365f, 245f, 408f)
    private fun locate(
        boxes: List<ScreenRect>, rows: List<ScreenRect>, ink: List<ScreenRect> = rows, chain: Boolean = true,
    ): Map<Int, ScreenRect> {
        val cues = boxes.mapIndexed { i, r ->
            val box = InkStepBox(v, i + 1, InkRect(r.left, r.top, r.right, r.bottom), emptyList(), i + 1)
            CanvasHintOverlay(box, InkTip.ERROR, "化简时漏项", "核对上一行", "化简",
                dependsOnStep = if (chain && i > 0) 1 else null)
        }
        return CoachCheckMarks.locate(cues, boxes.indices.associate { it + 1 to boxes[it] }, rows, ink)
    }

    @Test fun aShortResultNeedsAnIndependentGeometricWitness() {
        val rows = listOf(prev, line, next)
        assertEquals(line, locate(listOf(drift, next), rows)[1])
        assertNull(locate(listOf(drift), rows)[1])
        assertNull(locate(listOf(drift, next), rows, chain = false)[1])
        assertNull(locate(listOf(drift.copy(bottom = 399f), next), rows)[1])
        assertNull(locate(listOf(drift, next), listOf(prev.copy(left=158f, right=230f), line, next))[1])
    }

    @Test fun simultaneouslyShiftedChainNeedsBothEndsAndSharedRows() {
        val last = ScreenRect(120f, 479f, 278f, 517f)
        val rows = listOf(prev, line, next, last)
        val off = listOf(drift, ScreenRect(121f, 413f, 289f, 453f), ScreenRect(115f, 461f, 292f, 504f))
        val hits = locate(off, rows)
        assertEquals(listOf(line, next, last), (1..3).map { hits[it] })
        assertNull(locate(off, rows, chain = false)[1])
        assertNull(locate(off, rows, ink = rows - line)[1])
        assertNull(locate(off, rows.drop(1))[1])
        assertNull(locate(off, rows.dropLast(1))[1])
        assertNull(locate(off, rows + ScreenRect(119f, 428f, 250f, 441f))[1])
    }

    @Test fun cleanSingleMatchesAndEmptyPaperNeverSnaps() {
        assertEquals(line, locate(listOf(line.expand(3f)), listOf(line))[1])
        assertNull(locate(listOf(line), emptyList())[1])
        assertNull(locate(listOf(line), listOf(line), ink = emptyList())[1])
        assertNull(locate(listOf(line.copy(top = 425f, bottom = 437f)), listOf(line, next))[1])
        assertNull(locate(listOf(line), listOf(line.copy(left = 235f, right = 286f)))[1])
        assertNull(locate(listOf(line), listOf(line.copy(top = 365f, bottom = 455f)))[1])
    }

    @Test fun noCrossRowAssignmentForEquallyPlausibleTextOrAnUnrelatedCorrection() {
        val above = line.copy(top = 365f, bottom = 389f)
        val ambiguous = line.copy(top = 378f, bottom = 411f)
        val rows = listOf(above, line, next)
        assertNull(locate(listOf(ambiguous), rows)[1])
        assertNull(locate(listOf(ambiguous, next), rows, chain = false)[1])
        assertNull(locate(listOf(ambiguous, next), rows)[1])
        assertEquals(above, locate(listOf(ambiguous, line), rows)[1])
    }

    @Test fun longFormulaRetainsSubexpressionAndNeverFramesItsNeighbours() {
        val formula = line.copy(left = 15f, right = 950f)
        val hit = locate(listOf(line), listOf(formula))[1]!!
        assertEquals(line, hit)
        assertEquals(CoachCheckMarks.Shape.UNDERLINE,
            CoachCheckMarks.plan(hit, listOf(formula), page, false, false, false))
    }

    @Test fun exactStrokesAreNeededEvenWithinAGroupBoundingBox() {
        val joined = line.copy(left = 30f, right = 507f)
        val pieces = listOf(joined.copy(right = 140f), joined.copy(left = 250f))
        assertNull(locate(listOf(line), listOf(joined), pieces)[1])
    }

    @Test fun checkAllFourEdgesAndWaveEnvelopeIncludingCaps() {
        val rows = listOf(prev, line, next)
        assertEquals(CoachCheckMarks.Shape.FRAME, CoachCheckMarks.plan(line, rows, page, false, false, false))
        assertEquals(CoachCheckMarks.Shape.UNDERLINE, CoachCheckMarks.plan(line, rows, page, true, false, false))
        val verticalStroke = ScreenRect(233f, 410f, 235f, 419f)
        assertEquals(CoachCheckMarks.Shape.UNDERLINE,
            CoachCheckMarks.plan(line, rows + verticalStroke, page, false, false, false))
        val hook = ScreenRect(233f, 430f, 237f, 432f)
        assertEquals(CoachCheckMarks.Shape.LEFT,
            CoachCheckMarks.plan(line, rows + hook, page, true, false, false))
    }

    @Test fun tightlyPackedTextUsesOnlyAFreeSideOrNothing() {
        val below = next.copy(left = line.left, right = line.right, top = 426f)
        val right = ScreenRect(233f, 397f, 246f, 420f)
        val left = ScreenRect(146f, 405f, 158f, 426f)
        for (inline in listOf(false, true)) {
            val rows = listOf(line, below)
            assertEquals(CoachCheckMarks.Shape.RIGHT, CoachCheckMarks.plan(line, rows, page, inline, false, false))
            assertEquals(CoachCheckMarks.Shape.LEFT, CoachCheckMarks.plan(line, rows + right, page, inline, false, false))
            assertNull(CoachCheckMarks.plan(line, rows + right + left, page, inline, false, false))
            assertNull(CoachCheckMarks.plan(line, listOf(line, next.copy(top = 426f)), page, inline, false, false))
            assertNull(CoachCheckMarks.plan(line, rows, line.expand(1f), inline, false, false))
        }
    }

    @Test fun mergedConsequencesTestTheEntireHookIncludingTheEnds() {
        val combined = next.copy(top = line.top)
        val rightHook = ScreenRect(240f, 394f, 244f, 399f)
        val leftHook = ScreenRect(111f, 472f, 119f, 474f)
        val rows = listOf(line, next, rightHook)
        assertEquals(CoachCheckMarks.Shape.LEFT, CoachCheckMarks.plan(combined, rows, page, false, true, false))
        assertNull(CoachCheckMarks.plan(combined, rows + leftHook, page, true, true, false))
    }
}
