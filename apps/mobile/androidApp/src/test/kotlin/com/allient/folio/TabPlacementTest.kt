package com.allient.folio

import com.allient.folio.TabSide.Left
import com.allient.folio.TabSide.Right
import org.junit.Assert.*
import org.junit.Test

class TabPlacementTest {
    private val tabs = listOf(
        DocumentTab("a", "同名", "", 90), DocumentTab("b", "同名", "", 20),
        DocumentTab("c", "PDF", "", 75), DocumentTab("trash", "", "", 85, 1)
    )

    private fun plan(drag: String, to: TabSide, other: String? = null, side: TabSide = Right,
                     current: List<DocumentTab> = tabs, available: Set<String> = setOf("a", "b", "c")) =
        planTabPlacement("a", other, side, drag, to, current, available::contains)

    @Test fun pullingAnotherTabOpensExactlyThatSide() {
        for (side in TabSide.entries) {
            assertEquals(TabPlacement.Open("b", side, true), plan("b", side))
            assertEquals(TabPlacement.Open("c", side, true), plan("c", side))
        }
    }

    @Test fun currentTabUsesMostRecentAvailableCompanionOrPickerOnOppositeSide() {
        assertEquals(TabPlacement.Open("c", Right, false), plan("a", Left))
        assertEquals(TabPlacement.Open("b", Left, false), plan("a", Right, available = setOf("a", "b")))
        assertEquals(TabPlacement.Pick(Left), plan("a", Right, current = tabs.take(1)))
        assertEquals(TabPlacement.Pick(Right), plan("a", Left, current = listOf(tabs[0], tabs[1].copy(openedAt = 0))))
    }

    @Test fun allCombinationsOfSourceAndPhysicalTargetKeepTheUntouchedPane() {
        for (side in TabSide.entries) for (to in TabSide.entries) {
            val main = plan("a", to, "b", side)
            val other = plan("b", to, "b", side)
            val third = plan("c", to, "b", side)
            assertEquals(TabPlacement.Reposition(to.opposite, false), main)
            assertEquals(TabPlacement.Reposition(to, true), other)
            assertEquals(if (side == to) TabPlacement.Open("c", to, true) else TabPlacement.Navigate("c"), third)
        }
    }

    @Test fun rejectsMissingClosedTrashedAndDuplicateNotesAtRelease() {
        assertNull(plan("c", Left, current = tabs.take(2)))
        assertNull(plan("c", Left, available = setOf("a", "b")))
        assertNull(plan("trash", Left, available = setOf("a", "trash")))
        assertNull(plan("a", Right, "a"))
        assertNull(plan("c", Right, "b", available = setOf("a", "c")))
        assertNull(plan("b", Right, available = setOf("b")))
    }

    @Test fun locksOneAxisBeforePreviewAndLeavesTapsAlone() {
        fun TabMotion.step(x: Float, y: Float) = move(x, y, 8f, 18f)
        val tap = TabMotion.Pending.step(4f, 6f)
        assertEquals(TabMotion.Pending, tap)
        val pull = tap.step(6f, 9f)
        assertEquals(TabMotion.Pull, pull)
        assertEquals(TabMotion.Pull, pull.step(70f, 4f))
        assertEquals(TabMotion.Lifted, pull.step(120f, 32f))
        assertEquals(TabMotion.Lifted, tap.step(14f, 24f).step(-100f, 0f))
        assertEquals(TabMotion.Scroll, tap.step(-11f, 6f).step(0f, 70f))
        assertEquals(TabMotion.Cancelled, tap.step(2f, -9f).step(0f, 70f))
    }

    @Test fun narrowEditorUsesResizedDividerAndNeverDropsOnToolbarGripOrOutside() {
        val bounds = TabTargets(320, 430, 138f, 202f, 12f)
        assertEquals(Left, bounds.hit(176f, 155f))
        assertEquals(Right, bounds.hit(319f, 429f))
        for (point in listOf(-1f to 210f, 180f to 137f, 320f to 210f, 50f to 430f,
            190f to 210f, 202f to 300f, 214f to 290f, Float.NaN to 200f, 140f to Float.NaN)) {
            assertNull(bounds.hit(point.first, point.second))
        }
    }

    @Test fun historyIsBoundedAndKeyedByNotebookAndUnchangedPage() {
        val history = TabPageHistory()
        val page = NotebookPage(id = "same", template = "grid")
        val steps = mutableListOf(page.copy(template = "blank"))
        val scroll = TabPageHistory.Scroll("same", 8, 1.4f, -68f)
        history.save("a", page, steps, emptyList(), null, scroll)
        steps.clear()
        history.save("b", page, emptyList(), listOf(page), null)
        assertEquals("blank", history.read("a", page)!!.undo.single().template)
        assertEquals(scroll, history.read("a", page)!!.scroll)
        assertTrue(history.read("b", page)!!.undo.isEmpty())
        assertEquals(page, history.read("b", page)!!.redo.single())
        assertNull(history.read("a", page.copy(template = "changed-elsewhere")))
        assertNull(history.read("a", page.copy(id = "new")))
        repeat(3) { history.save("new$it", page, emptyList(), emptyList(), null) }
        assertNull(history.read("a", page))
        assertNotNull(history.read("b", page))
    }
}
