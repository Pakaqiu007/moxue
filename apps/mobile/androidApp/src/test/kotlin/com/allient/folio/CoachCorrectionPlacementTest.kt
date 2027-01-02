package com.allient.folio

import org.junit.Assert.*
import org.junit.Test

class CoachCorrectionPlacementTest {
    private val pane = ScreenRect(13f, 13f, 1187f, 936f)
    private val first = ScreenRect(120f, 570f, 194f, 594f)
    private val next = ScreenRect(80f, 609f, 242f, 689f)
    private val expansion = ScreenRect(40f, 519f, 644f, 555f)

    private fun place(
        extra: List<ScreenRect>,
        available: ScreenRect = pane,
        inline: Boolean = false,
        withDependent: Boolean = true,
        chrome: List<ScreenRect> = emptyList(),
    ): PaperLayoutResult {
        val root = PaperAnnotationSpec(1, first, first, InkMark.UNDERLINE, InkSpan.WHOLE,
            if (inline) 302f else 424f, if (inline) 65f else 84f, 54f, 33f, 0)
        val dependent = PaperAnnotationSpec(2, next, next, InkMark.BRACKET, InkSpan.WHOLE,
            269f, 45f, 45f, 25f, 2)
        return layoutPaperAnnotations(
            specs = if (withDependent) listOf(dependent, root) else listOf(root),
            allVisibleSteps = listOf(first, next, expansion),
            textObstacles = emptyList(), extraObstacles = extra, reservedChrome = chrome,
            visiblePane = available, gap = if (inline) 19f else 25f, inkClearance = 8f,
            preferMargins = true, requireText = true,
        )
    }

    @Test fun blockedLeaderKeepsReadableSameRowTextAndRootGetsFirstChoice() {
        // A long row/wall cuts every route to the open right column. No line may cross it.
        val barrier = ScreenRect(206f, 13f, 484f, 936f)
        for (inline in listOf(false, true)) {
            val layout = place(listOf(barrier), inline = inline)
            val root = layout.placed.first { it.step == 1 }
            assertFalse(root.compact)
            assertFalse(root.drawArrow)
            assertTrue(root.noteRect.left >= barrier.right)
            // The expansion immediately above may displace the center, but the target row must stay alongside.
            assertTrue(first.centerY in root.noteRect.top..root.noteRect.bottom)
            val clearColumn = place(listOf(barrier.copy(right = expansion.right)), inline = inline)
            assertEquals(first.centerY, clearColumn.placed.first().noteRect.centerY, 1f)
            assertTrue(root.noteRect.inside(pane))
            assertEquals(place(listOf(barrier), inline = inline, withDependent = false).placed.single().noteRect, root.noteRect)
            assertTrue(layout.placed.none { it.noteRect.intersects(barrier) })
            assertTrue(layout.placed.drop(1).none { it.noteRect.intersects(root.noteRect.expand(6f)) })
        }
    }

    @Test fun exactBlankBeyondOldSweepAndBetweenChromeEdgesStaysOnScreen() {
        // Not reachable with a bounded step sampler. The slit is only slightly taller than the note.
        val right = ScreenRect(13f, 13f, 723f, 936f)
        val chrome = listOf(ScreenRect(723f, 13f, 1187f, 442f), ScreenRect(723f, 528f, 1187f, 936f))
        val layout = place(listOf(right), chrome = chrome)
        val item = layout.placed.single()
        assertEquals(1, item.step)
        assertFalse(item.compact)
        assertFalse(item.drawArrow)
        assertTrue(item.noteRect.inside(ScreenRect(723f, 442f, 1187f, 528f)))
        assertEquals(listOf(2), layout.overflowSteps)
    }

    @Test fun noUnobstructedRoomNeverReplacesCorrectionWithHashOrArrow() {
        // There is room for a badge but not for this measured text. The UI can display the short tip.
        val small = ScreenRect(86f, 530f, 280f, 616f)
        val layout = place(emptyList(), small, withDependent = false)
        assertTrue(layout.placed.isEmpty())
        assertEquals(listOf(1), layout.overflowSteps)
    }

    @Test fun readableAdjacentTextRetainsItsShortLeader() {
        val layout = place(emptyList(), withDependent = false)
        val item = layout.placed.single()
        assertFalse(item.compact)
        assertTrue(item.drawArrow)
        assertFalse(item.noteRect.intersects(expansion))
        assertFalse(item.noteRect.intersects(next))
    }

    @Test fun nextNoteDoesNotCoverTheFirstPointerOrCompeteForItsSlot() {
        val row = ScreenRect(200f, 210f, 300f, 236f)
        val top = ScreenRect(0f, 172f, 392f, 205f)
        val bottom = ScreenRect(0f, 241f, 392f, 280f)
        val layout = layoutPaperAnnotations(
            specs = listOf(
                PaperAnnotationSpec(1, row, row, InkMark.UNDERLINE, InkSpan.WHOLE, 340f, 60f, 42f, 24f, 0),
                PaperAnnotationSpec(2, row, row, InkMark.BRACKET, InkSpan.WHOLE, 78f, 24f, 42f, 24f, 1),
            ),
            allVisibleSteps = listOf(row), textObstacles = emptyList(), reservedChrome = emptyList(),
            visiblePane = pane, gap = 16f, inkClearance = 6f, extraObstacles = listOf(top, bottom),
            preferMargins = true, requireText = true,
        )
        assertEquals(2, layout.placed.size)
        val a = layout.placed.first()
        val b = layout.placed.last()
        assertFalse(b.noteRect.intersects(a.noteRect.expand(6f)))
        assertFalse(a.drawArrow && b.noteRect.intersectsSegment(a.leaderFrom.x, a.leaderFrom.y, a.leaderTo.x, a.leaderTo.y))
    }

    @Test fun noArrowFromAnOffscreenAnchorOrAcrossChrome() {
        val chrome = listOf(ScreenRect(first.right + 6f, first.top, first.right + 12f, first.bottom))
        val noArrow = place(emptyList(), withDependent = false, chrome = chrome).placed.single()
        assertTrue(noArrow.noteRect.inside(pane))
        assertFalse(noArrow.drawArrow)
        val clipped = pane.copy(left = first.right + 2f)
        val visible = place(emptyList(), clipped, withDependent = false).placed.single()
        assertTrue(visible.noteRect.inside(clipped))
        assertFalse(visible.drawArrow)
    }
}
