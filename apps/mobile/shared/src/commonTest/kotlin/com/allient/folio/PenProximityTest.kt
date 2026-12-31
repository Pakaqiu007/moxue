package com.allient.folio

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PenProximityTest {
    @Test
    fun fingersWorkWhenThePenWasNeverSeen() {
        assertFalse(PenProximity().near(1_000L))
    }

    @Test
    fun penWithoutHoverKeepsTheLongGraceAfterContact() {
        val pen = PenProximity().apply { touched(1_000L) }
        assertTrue(pen.near(1_000L + PenProximity.CONTACT_GRACE_MS - 1))
        assertFalse(pen.near(1_000L + PenProximity.CONTACT_GRACE_MS))
    }

    @Test
    fun hoveringPenBlocksFingersOnlyShortlyAfterItsLastHover() {
        val pen = PenProximity().apply { touched(1_000L); hovered(1_050L); hovered(1_100L) }
        assertTrue(pen.near(1_100L + PenProximity.HOVER_GRACE_MS - 1))
        // A finger swipe 400 ms after the pen left range works: the 700 ms contact grace is for pens that never hover.
        assertFalse(pen.near(1_500L))
    }

    @Test
    fun contactAfterHoverStillProtectsTheLandingPalm() {
        val pen = PenProximity().apply { hovered(900L); touched(1_000L) }
        assertTrue(pen.near(1_000L + PenProximity.CONTACT_GRACE_WITH_HOVER_MS - 1))
        assertFalse(pen.near(1_000L + PenProximity.CONTACT_GRACE_WITH_HOVER_MS))
    }

    @Test
    fun activeHoverBlocksNavigationUntilHoverExitOrGraceExpires() {
        val pen = PenProximity()
        assertFalse(pen.hovering(1_000L))
        pen.touched(1_000L)
        // Clean pen contact without hover does not block immediate post-pen-up navigation.
        assertFalse(pen.hovering(1_040L))
        pen.hovered(1_100L)
        assertTrue(pen.hovering(1_100L + PenProximity.HOVER_GRACE_MS - 1))
        assertFalse(pen.hovering(1_100L + PenProximity.HOVER_GRACE_MS))
        pen.hovered(1_500L)
        assertTrue(pen.hovering(1_550L))
        pen.hoverExited(1_560L)
        assertFalse(pen.hovering(1_570L))
    }

    @Test
    fun contactClearsStaleHoverActiveEvenWithoutHoverExit() {
        val pen = PenProximity()
        pen.hovered(1_000L)
        assertTrue(pen.hovering(1_050L))
        pen.touched(1_060L)
        // Even if the digitizer omits ACTION_HOVER_EXIT on fast lift, post-pen-up navigation is not blocked.
        assertFalse(pen.hovering(1_100L))
        // Finger-writing palm guard remains active during the contact grace window.
        assertTrue(pen.near(1_100L))
    }
}
