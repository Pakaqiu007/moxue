package com.allient.folio

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.roundToInt

class PageMotionTest {
    @Test fun movingCentroidPreservesPaperPointInBothDirections() {
        for (start in listOf(.5f, .75f, 1f, 1.25f, 2f)) for (end in listOf(.5f, 1f, 2f)) {
            val left = 960f * (1f - start)
            val point = (982f - left) / start
            val next = projectAxis(left, 982f, 764f, end / start)
            assertEquals(764f, next + point * end, .001f)
            assertEquals(left, projectAxis(next, 764f, 982f, start / end), .001f)
        }
    }

    @Test fun pageUnderFocusStaysWithinOnePixelWithoutCumulativeRounding() {
        for (size in listOf(479, 757, 1537, 3061)) for (top in listOf(-227, 0, 493)) {
            val anchor = SheetAnchor(2, top, size, top + size * .73f)
            for (i in 0..120) {
                val factor = .5f + 1.5f * i / 120f
                val to = 320f + i * 2.35f
                val offset = anchor.offset(factor, to)
                assertEquals(to, (size * factor).roundToInt() * .73f - offset, .51f)
            }
            assertEquals(-top, anchor.offset(1f, anchor.focus))
        }
    }

    @Test fun pinchAndRemainingFingerNeverArmPullIncludingAfterABigInitialPull() {
        val gesture = ScrollIntent(8f)
        assertFalse(gesture.drag(0f, -4f))
        assertTrue(gesture.drag(0f, -640f))
        assertTrue(gesture.canPull())
        gesture.joined()
        assertFalse(gesture.canPull())
        repeat(60) { gesture.drag(-1f, -28f); assertFalse(gesture.canPull()) }
        val diagonal = ScrollIntent(8f)
        diagonal.drag(140f, -115f)
        assertFalse(diagonal.canPull())
    }

    @Test fun spanUsesTheInitialGapEvenWithBatchesAndReversals() {
        val pinch = PinchSpan()
        pinch.reset(240f, 1f)
        assertNull(pinch.zoom(247f, 8f, .25f, 5f))
        for (span in listOf(265f, 380f, 511f, 480f, 125f, 120f, 240f))
            assertEquals(span / 240f, pinch.zoom(span, 8f, .25f, 5f)!!, .0001f)
        assertEquals(5f, pinch.zoom(2000f, 8f, .25f, 5f)!!, 0f)
        assertEquals(.25f, pinch.zoom(2f, 8f, .25f, 5f)!!, 0f)
        pinch.reset(0f, 2f)
        assertNull(pinch.zoom(10f, 8f, .25f, 5f))
    }

    @Test fun overlappingContactsCanSpreadWithoutJumpingOrAddingAPage() {
        for (initial in listOf(0f, .5f, Float.NaN)) {
            val span = PinchSpan()
            val scroll = ScrollIntent(8f)
            scroll.joined()
            span.reset(initial, .75f)
            assertNull(span.zoom(0f, 8f, .25f, 5f))
            assertNull(span.zoom(100f, 8f, .25f, 5f))
            assertNull(span.zoom(107f, 8f, .25f, 5f))
            assertEquals(1.5f, span.zoom(200f, 8f, .25f, 5f)!!, .001f)
            scroll.drag(0f, -500f)
            assertFalse(scroll.canPull())
        }
    }

    @Test fun missingVelocityAfterLongFrameUsesOnlyRecentConsistentTravel() {
        val tail = ScrollTail()
        tail.start(100L, 400f)
        tail.sample(150L, 350f)
        assertEquals(0f, tail.speed(0f, 10f), 0f)
        tail.sample(200L, 300f)
        assertEquals(-1000f, tail.speed(0f, 10f), .01f)
        assertEquals(-800f, tail.speed(-800f, 10f), 0f)
        tail.sample(250L, 290f)
        assertEquals(-200f, tail.speed(0f, 10f), .01f)
        tail.sample(266L, 290f)
        assertEquals(0f, tail.speed(0f, 10f), 0f)
        tail.sample(282L, 300f)
        tail.sample(298L, 280f)
        assertEquals(0f, tail.speed(0f, 10f), 0f)
        tail.sample(400L, 50f)
        assertEquals(0f, tail.speed(0f, 10f), 0f)
        tail.start(500L, 400f)
        tail.sample(520L, 399f)
        tail.sample(540L, 397f)
        assertEquals(0f, tail.speed(0f, 10f), 0f)
    }

    @Test fun flingRespectsPauseMinimumAndMaximum() {
        fun speed(v: Float, delta: Long) = releaseSpeed(v, 120, 120 + delta, 60f, 8000f)
        assertEquals(-420f, speed(-420f, 16), 0f)
        assertEquals(8000f, speed(14000f, 16), 0f)
        assertEquals(0f, speed(700f, 81), 0f)
        assertEquals(0f, speed(Float.NaN, 2), 0f)
        assertEquals(0f, speed(13f, 2), 0f)
    }

    @Test fun pinchOnsetHasNoStepJumpAndIgnoresPanWobble() {
        val pinch = PinchSpan()
        pinch.reset(200f, 1f, 500f, 500f)
        // Pure 2-finger pan with minor 3 px span wobble must not trigger accidental zoom.
        assertNull(pinch.zoom(203f, 12f, .25f, 5f, 530f, 500f))
        assertNull(pinch.zoom(212f, 12f, .25f, 5f, 500f, 500f))
        // Crossing slop (200 -> 213 with slop 12) must ease continuously instead of jumping to 1.065.
        val first = pinch.zoom(213f, 12f, .25f, 5f, 500f, 500f)!!
        assertTrue("Unexpected step jump $first", first in 1.0001f..1.01f)
        val mid = pinch.zoom(218f, 12f, .25f, 5f, 500f, 500f)!!
        assertTrue("Mid ramp not monotonic: $mid", mid > first && mid < 1.09f)
        // At 2*slop (224 px) exact absolute ratio is reached and preserved on reversal.
        assertEquals(224f / 200f, pinch.zoom(224f, 12f, .25f, 5f, 500f, 500f)!!, .0001f)
        assertEquals(1f, pinch.zoom(200f, 12f, .25f, 5f, 500f, 500f)!!, .0001f)
    }

    @Test fun pinchOriginPreservesAnchorAcrossCentredBoundaryAndRebasesOnReverse() {
        // Viewport 1000, paper 1000, start z=0.5 centred at O=250, focus=400 -> direct z=2 target is -200.
        val origin = PinchOrigin()
        val o1 = origin.project(250f, 400f, 400f, 2f) // z=0.5 -> 1.0, unconstrained=100, clamped=0
        assertEquals(100f, o1, .01f)
        // Passing clamped 0f back while still growing must preserve unconstrained projection -> -200 (not -400).
        val o2 = origin.project(0f, 400f, 400f, 2f) // z=1.0 -> 2.0
        assertEquals(-200f, o2, .01f)
        // Reversing (zooming out) rebases at the visible clamped origin immediately.
        val back = origin.project(-150f, 400f, 400f, 0.5f)
        assertEquals(projectAxis(-150f, 400f, 400f, 0.5f), back, .01f)
    }
}
