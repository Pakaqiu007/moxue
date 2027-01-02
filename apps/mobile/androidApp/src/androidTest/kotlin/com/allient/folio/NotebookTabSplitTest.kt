package com.allient.folio

import android.content.Context
import android.graphics.Rect
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import kotlin.math.min

/** Run only on a disposable development AVD. Touch goes through Android's input dispatcher, including ACTION_CANCEL. */
class NotebookTabSplitTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx get() = inst.targetContext
    private val density get() = ctx.resources.displayMetrics.density
    private val area = Rect()
    private lateinit var scenario: ActivityScenario<MainActivity>
    private lateinit var notes: List<Notebook>

    private fun await(label: String, check: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + 9000
        do {
            if (check()) return
            Thread.sleep(75)
        } while (SystemClock.uptimeMillis() < end)
        error("Timed out waiting for $label")
    }

    private fun bounds(tag: String, node: AccessibilityNodeInfo? = inst.uiAutomation.rootInActiveWindow): Rect? {
        node ?: return null
        if (node.viewIdResourceName?.endsWith(tag) == true || node.text?.toString() == tag) {
            if (!node.refresh()) return null
            return Rect().also { node.getBoundsInScreen(it) }.takeUnless { it.isEmpty }
        }
        return (0 until node.childCount).firstNotNullOfOrNull { bounds(tag, node.getChild(it)) }
    }

    private fun waitFor(tag: String): Rect {
        var found: Rect? = null
        await(tag) { found = bounds(tag); found != null }
        return checkNotNull(found)
    }

    private inner class Finger(start: Rect, val pen: Boolean = false) {
        private val time = SystemClock.uptimeMillis()
        private var x = start.exactCenterX()
        private var y = start.exactCenterY()

        init { send(MotionEvent.ACTION_DOWN) }

        private fun send(action: Int) {
            val event = MotionEvent.obtain(time, SystemClock.uptimeMillis(), action, 1,
                arrayOf(MotionEvent.PointerProperties().apply {
                    id = 0
                    toolType = if (pen) MotionEvent.TOOL_TYPE_STYLUS else MotionEvent.TOOL_TYPE_FINGER
                }),
                arrayOf(MotionEvent.PointerCoords().apply {
                    x = this@Finger.x; y = this@Finger.y; pressure = .7f; size = .25f
                }), 0, 0, 1f, 1f, 0, 0, if (pen) InputDevice.SOURCE_STYLUS else InputDevice.SOURCE_TOUCHSCREEN, 0)
            try { assertTrue("Input rejected", inst.uiAutomation.injectInputEvent(event, true)) }
            finally { event.recycle() }
        }

        fun move(toX: Float, toY: Float) {
            val fromX = x
            val fromY = y
            for (i in 1..8) {
                x = fromX + (toX - fromX) * i / 8
                y = fromY + (toY - fromY) * i / 8
                send(MotionEvent.ACTION_MOVE)
                Thread.sleep(16)
            }
        }

        fun release(cancel: Boolean = false) {
            send(if (cancel) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP)
            Thread.sleep(300)
            inst.waitForIdleSync()
        }
    }

    private fun tap(tag: String) = Finger(waitFor(tag)).release()
    private fun tab(i: Int) = "notebook-note-tab-${notes[i].id}"
    private fun close(i: Int) = "notebook-note-close-tab-${notes[i].id}"

    private fun scrollStrip(forward: Boolean) {
        val strip = waitFor("notebook-note-tabs")
        val step = min(strip.width() * .66f, 150 * density)
        val sign = if (forward) 1 else -1
        val start = strip.centerX() + (step * sign / 2).toInt()
        val finger = Finger(Rect(start, strip.top, start + 1, strip.bottom))
        finger.move(start - step * sign, strip.exactCenterY())
        Thread.sleep(180)
        finger.release()
    }

    private fun reveal(index: Int, button: Boolean = false): Rect {
        val tag = if (button) close(index) else tab(index)
        repeat(16) {
            val strip = waitFor("notebook-note-tabs")
            val box = bounds(tag)?.also { if (!it.intersect(strip)) it.setEmpty() }
            if (box != null && box.width() > 22 * density) return box
            val visible = notes.indices.firstOrNull { bounds(tab(it))?.let { r -> Rect.intersects(r, strip) } == true }
            if (box != null && !box.isEmpty) scrollStrip(box.centerX() > strip.centerX())
            else scrollStrip(visible == null || index >= visible)
        }
        error("Could not reveal tab $index")
    }

    private fun drag(i: Int, left: Boolean, cancel: Boolean = false, returnToBar: Boolean = false) {
        val start = reveal(i)
        val finger = Finger(start)
        val y = area.top + area.height() * .62f
        val x = area.left + area.width() * (if (left) .2f else .8f)
        var released = false
        try {
            finger.move(start.exactCenterX(), start.exactCenterY() + 60 * density)
            waitFor("notebook-tab-preview")
            finger.move(x, y)
            waitFor(if (left) "notebook-drop-left" else "notebook-drop-right")
            if (returnToBar) finger.move(start.exactCenterX(), start.exactCenterY())
            finger.release(cancel)
            released = true
        } finally { if (!released) finger.release(cancel = true) }
        await("preview cleared") { bounds("notebook-tab-preview") == null }
    }

    private fun visiblePapers(root: View): List<InkCanvasView> = when (root) {
        is InkCanvasView -> if (root.isShown && root.getGlobalVisibleRect(Rect())) listOf(root) else emptyList()
        is ViewGroup -> (0 until root.childCount).flatMap { visiblePapers(root.getChildAt(it)) }
        else -> emptyList()
    }

    private fun panes(vararg expected: String): List<InkCanvasView> {
        var actual = emptyList<InkCanvasView>()
        var match = false
        await("ordered panes ${expected.toList()}") {
            scenario.onActivity {
                actual = visiblePapers(it.window.decorView).sortedBy { v -> IntArray(2).also(v::getLocationOnScreen)[0] }
                match = actual.map { v -> v.texts.singleOrNull()?.text } == expected.toList()
            }
            match
        }
        return actual
    }

    private fun stroke(view: InkCanvasView) {
        val box = Rect()
        scenario.onActivity { assertTrue(view.getGlobalVisibleRect(box)) }
        val finger = Finger(box, pen = true)
        finger.move(box.exactCenterX() + box.width() * .12f, box.exactCenterY() + box.height() * .035f)
        finger.release()
    }

    private fun counts(left: InkCanvasView, right: InkCanvasView, a: Int, b: Int) {
        await("independent ink $a / $b") {
            var ok = false
            scenario.onActivity { ok = left.isAttachedToWindow && right.isAttachedToWindow &&
                left.strokes.size == a && right.strokes.size == b }
            ok
        }
    }

    private fun saveLayout(name: String) {
        inst.waitForIdleSync()
        val bmp = checkNotNull(inst.uiAutomation.takeScreenshot())
        try {
            val folder = java.io.File(ctx.getExternalFilesDir(null), "moxue-compare").apply { mkdirs() }
            java.io.File(folder, name + ".png").outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it) }
        } finally { bmp.recycle() }
    }

    @Test fun paperMapIsOptInForBothPanesAndSettingIsRemembered() = editor(mapTest = true) {
        val prefs = ctx.getSharedPreferences("editor", Context.MODE_PRIVATE)
        fun toggle(enable: Boolean) {
            tap("rail-zoom")
            waitFor("显示缩放小地图")
            val switch = waitFor(if (enable) "paper-map-disabled" else "paper-map-enabled")
            assertEquals(!enable, prefs.getBoolean("showPaperMap",false))
            if (enable) saveLayout("map-preference")
            Finger(switch).release()
            waitFor(if (enable) "paper-map-enabled" else "paper-map-disabled")
            await("saved map setting") { prefs.contains("showPaperMap") && prefs.getBoolean("showPaperMap", !enable) == enable }
            tap("action-close-zoom")
        }
        val a = panes("A2").single()
        scenario.onActivity { a.setZoom(1.5f) }
        waitFor("notebook-reset-main")
        assertNull(bounds("notebook-map-main"))
        drag(2, left = false)
        val (main, side) = panes("A2", "C2")
        scenario.onActivity {
            assertEquals(1.5f, main.zoom, .01f)
            side.setZoom(1.6f)
        }
        inst.waitForIdleSync()
        assertNull(bounds("notebook-map-main"))
        assertNull(bounds("notebook-map-side"))
        saveLayout("map-default-off")
        toggle(true)
        waitFor("notebook-map-main")
        waitFor("notebook-map-side")
        saveLayout("map-opt-in")
        toggle(false)
        await("both maps hidden") { bounds("notebook-map-main") == null && bounds("notebook-map-side") == null }
        waitFor("notebook-reset-main")
        waitFor("notebook-reset-side")
    }

    private fun screenRect(view: View): Rect {
        val xy = IntArray(2).also(view::getLocationOnScreen)
        return Rect(xy[0], xy[1], xy[0] + view.width, xy[1] + view.height)
    }

    private fun assertWorkspace(left: InkCanvasView, right: InkCanvasView, balanced: Boolean = true) {
        inst.waitForIdleSync()
        if (Build.VERSION.SDK_INT >= 33) inst.uiAutomation.clearCache()
        val tabs = waitFor("notebook-note-tabs")
        val bar = waitFor("editor-pen-bar")
        val grip = waitFor("notebook-split-divider")
        val undo = waitFor("action-undo")
        val pill = waitFor("pen-bar-study-pill")
        val tolerance = (density * 2).toInt().coerceAtLeast(2)
        assertTrue("tabs must be above the global pen bar", tabs.bottom <= bar.top + tolerance)
        assertTrue("pen bar must span the divider", bar.left < grip.left && grip.right < bar.right)
        scenario.onActivity {
            val a = screenRect(left)
            val b = screenRect(right)
            assertEquals("both native papers start on the same line", a.top, b.top)
            assertEquals("both native papers end on the same line", a.bottom, b.bottom)
            assertTrue("unexpected toolbar overlap or second header", a.top - bar.bottom in 0..tolerance)
            assertEquals("divider must start below the tools", a.top, grip.top)
            assertEquals("divider must end with the papers", a.bottom, grip.bottom)
            assertEquals("left paper ends at divider", a.right, grip.left)
            assertEquals("right paper starts at divider", b.left, grip.right)
            if (balanced) assertTrue("initial split must share actual paper space equally",
                kotlin.math.abs(a.width() - b.width()) <= 1)
            for (control in listOf(bar, undo, pill)) for (pane in listOf(a, grip, b))
                assertFalse("writing area or grip obscures controls", Rect.intersects(control, pane))
        }
    }

    private fun assertFit(view: InkCanvasView) {
        val xy = IntArray(2).also(view::getLocationInWindow)
        val sheet = view.onScreen(android.graphics.RectF(0f, 0f, 1f, 1f))
        assertTrue("paper clipped horizontally", sheet.left >= xy[0] - 2 && sheet.right <= xy[0] + view.width + 2)
        assertTrue("paper clipped vertically", sheet.top >= xy[1] - 2 && sheet.bottom <= xy[1] + view.height + 2)
        assertEquals("paper centered horizontally", xy[0] + view.width * .5f, sheet.centerX(), 2f)
        assertEquals("paper centered vertically", xy[1] + view.height * .5f, sheet.centerY(), 2f)
        assertTrue("the fit must use the available space", sheet.width() >= view.width - 2 || sheet.height() >= view.height - 3)
    }

    @Test fun measuredBarEqualPanesDividerIndependentResetsAndSwipe() = editor {
        drag(2, left = false)
        val (a, c) = panes("A2", "C2")
        assertWorkspace(a, c)
        scenario.onActivity {
            assertFit(a)
            assertFit(c)
            assertEquals(a.zoom, c.zoom, .005f)
            a.jumpTo(.48f, .48f, 1.35f)
            c.jumpTo(.52f, .52f, 1.55f)
        }
        saveLayout("aligned-workspace")
        tap("notebook-reset-side")
        scenario.onActivity {
            assertFit(c)
            assertEquals(1.35f, a.zoom, .01f)
            c.jumpTo(.5f, .5f, 1.4f)
        }
        tap("notebook-reset-main")
        scenario.onActivity {
            assertFit(a)
            assertEquals(1.4f, c.zoom, .01f)
        }
        tap("notebook-reset-side")
        val before = waitFor("notebook-split-divider")
        val resize = Finger(before)
        resize.move(before.exactCenterX() - area.width() * .09f, before.exactCenterY())
        resize.release()
        await("divider moved") { (bounds("notebook-split-divider")?.centerX() ?: Int.MAX_VALUE) < before.centerX() }
        assertWorkspace(a, c, balanced = false)
        tap("notebook-split-swap")
        assertSame(c, panes("C2", "A2").first())
        assertWorkspace(c, a, balanced = false)
        val paper = Rect()
        scenario.onActivity { paper.set(screenRect(c)) }
        val swipe = Finger(Rect(paper).apply { right = left + width() / 2 })
        swipe.move(paper.left + paper.width() * .90f, paper.exactCenterY())
        swipe.release()
        val (c1, sameA) = panes("C1", "A2")
        assertSame(a, sameA)
        stroke(c1)
        counts(c1, a, 1, 0)
        tap("action-undo")
        counts(c1, a, 0, 0)
        tap("•••")
        waitFor("关闭副页")
        tap("下一页")
        panes("C2", "A2")
    }

    @Test fun scrollPanesShareGesturesButHaveSeparatePagePositions() = editor(scroll = true) {
        drag(2, left = false)
        val left = waitFor("notebook-pane-main")
        val right = waitFor("notebook-pane-side")
        val divider = waitFor("notebook-split-divider")
        assertEquals(left.top, right.top)
        assertEquals(left.bottom, right.bottom)
        assertEquals(left.right, divider.left)
        assertEquals(right.left, divider.right)
        assertTrue(waitFor("editor-pen-bar").bottom <= right.top)
        fun firstPages(turned: Boolean): Boolean {
            var ok = false
            scenario.onActivity {
                val papers = visiblePapers(it.window.decorView)
                fun top(pane: Rect): InkCanvasView? = papers.filter { view ->
                    val box = screenRect(view)
                    box.centerX() in pane.left until pane.right && box.bottom > pane.top && box.top < pane.bottom
                }.minByOrNull { view -> screenRect(view).top }
                val a = top(left)
                val c = top(right)
                ok = a != null && c != null && a.documentZoom && c.documentZoom &&
                    a.texts.singleOrNull()?.text == "A1" && c.texts.singleOrNull()?.text?.let { label ->
                        label.startsWith("C") && (label != "C1") == turned
                    } == true
                if (ok && !turned && a != null && c != null) {
                    ok = kotlin.math.abs(a.zoom - c.zoom) < .005f &&
                        left.top == screenRect(a).top && right.top == screenRect(c).top
                }
            }
            return ok
        }
        await("two top-aligned scrolling notebooks") { firstPages(false) }
        repeat(2) {
            val start = Rect(right).apply { top = bottom - height() / 3 }
            val drag = Finger(start)
            drag.move(right.exactCenterX(), right.top + right.height() * .12f)
            drag.release()
        }
        await("only the right document turned") { firstPages(true) }
    }

    @Test fun dragSwapReplaceAndReopenPdfWithIndependentInkAndUndo() = editor { storage ->
        drag(1, left = true)
        val (b, a) = panes("B2", "A2")
        scenario.onActivity {
            assertEquals(notes[1].pages.last().images.single().path, b.images.single().path)
            b.jumpTo(.52f, .5f, 1.4f)
            a.jumpTo(.48f, .5f, 1.25f)
        }
        stroke(a)
        stroke(b)
        counts(b, a, 1, 1)
        drag(1, left = false)
        val swapped = panes("A2", "B2")
        assertSame(a, swapped[0])
        assertSame(b, swapped[1])
        scenario.onActivity {
            assertEquals(1.4f, b.zoom, .01f)
            assertEquals(1.25f, a.zoom, .01f)
        }
        tap("action-undo")
        counts(a, b, 1, 0)
        tap("action-redo")
        counts(a, b, 1, 1)
        drag(2, left = true)
        assertSame(b, panes("C2", "B2")[1])
        drag(0, left = true)
        val restoredA = panes("A2", "B2")[0]
        tap("action-undo")
        counts(restoredA, b, 0, 1)
        tap("action-redo")
        counts(restoredA, b, 1, 1)
        tap("notebook-split-swap")
        assertSame(restoredA, panes("B2", "A2")[1])
        drag(2, left = true)
        assertSame(restoredA, panes("C2", "A2")[1])
        drag(1, left = true)
        val restoredB = panes("B2", "A2")[0]
        scenario.onActivity {
            assertEquals(1.4f, restoredB.zoom, .01f)
            assertEquals(1.25f, restoredA.zoom, .01f)
        }
        tap("action-undo")
        counts(restoredB, restoredA, 0, 1)
        tap("action-redo")
        counts(restoredB, restoredA, 1, 1)
        tap("notebook-split-exit")
        assertSame(restoredA, panes("A2").single())
        await("persisted strokes on page two of A and PDF only") {
            val saved = storage.load().associateBy { it.id }
            notes.take(3).map { saved[it.id]?.pages?.map { p -> p.strokes.size } } ==
                listOf(listOf(0, 1), listOf(0, 1), listOf(0, 0))
        }
    }

    @Test fun cancelReturnHorizontalScrollTapAndClose() = editor(count = 12) {
        drag(1, left = false, cancel = true)
        panes("A2")
        drag(1, left = true, returnToBar = true)
        panes("A2")
        assertNull(bounds("notebook-split-exit"))
        val button = reveal(1, button = true)
        val finger = Finger(button)
        finger.move(button.exactCenterX(), button.exactCenterY() + 70 * density)
        finger.move(button.exactCenterX(), button.exactCenterY())
        finger.release()
        assertNotNull(bounds(close(1)))
        panes("A2")
        val before = reveal(0)
        scrollStrip(true)
        // A scrolled LazyRow reuses an accessibility node, even when its first tab is clipped.
        if (Build.VERSION.SDK_INT >= 33) inst.uiAutomation.clearCache()
        assertTrue("Strip did not scroll", bounds(tab(0))?.centerX()?.let { it < before.centerX() } ?: true)
        assertNull(bounds("notebook-tab-preview"))
        panes("A2")
        Finger(reveal(1)).release()
        panes("B2")
        Finger(reveal(0, button = true)).release()
        await("tab closed") { notes[0].id in ctx.getSharedPreferences("editor", Context.MODE_PRIVATE)
            .getStringSet("closedNoteTabs", emptySet()).orEmpty() }
        // A preferences write can precede the Compose frame that removes the tab.
        // Aim at the actual remaining tab, not the old screen coordinates.
        await("closed tab removed from strip") {
            if (Build.VERSION.SDK_INT >= 33) inst.uiAutomation.clearCache()
            bounds(tab(0)) == null && bounds(tab(1)) != null
        }
        panes("B2")
        drag(1, left = true)
        panes("B2", "C2")
    }

    @Test fun currentTabWithNoOtherTabUsesPickerAndHonoursCancel() = editor(onlyMainTab = true) {
        drag(0, left = false)
        waitFor("选择左侧笔记")
        tap("取消")
        panes("A2")
        assertNull(bounds("notebook-split-swap"))
        drag(0, left = true)
        waitFor("选择右侧笔记")
        tap(notes[1].title)
        panes("A2", "B2")
        drag(0, left = false)
        panes("B2", "A2")
        tap("notebook-split-exit")
        panes("A2")
    }

    /** Leave the pen down in a native view. Only a flush on handoff can finish this stroke. */
    private fun unfinished(view: InkCanvasView) {
        scenario.onActivity {
            val now = SystemClock.uptimeMillis()
            val tool = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_STYLUS }
            for (i in 0..6) {
                val point = MotionEvent.PointerCoords().apply {
                    x = view.width * (.42f + .02f * i)
                    y = view.height * (.48f + .006f * i)
                    pressure = .75f
                }
                val event = MotionEvent.obtain(now, now + i * 8, if (i == 0) MotionEvent.ACTION_DOWN else MotionEvent.ACTION_MOVE,
                    1, arrayOf(tool), arrayOf(point), 0, 0, 1f, 1f, 33, 0, InputDevice.SOURCE_STYLUS, 0)
                try { view.dispatchTouchEvent(event) } finally { event.recycle() }
            }
            assertTrue("pen should still be writing", view.writing)
        }
    }

    @Test fun pendingInkFlushedOnBothSidesAndTapPromotesWithoutDuplicating() = editor { storage ->
        drag(0, left = true)
        val (main, side) = panes("A2", "B2")
        unfinished(main)
        unfinished(side)
        drag(0, left = false)
        panes("B2", "A2")
        counts(side, main, 1, 1)
        scenario.onActivity {
            assertFalse(main.writing)
            assertFalse(side.writing)
        }
        Finger(reveal(1)).release()
        panes("B2")
        assertNull(bounds("notebook-split-exit"))
        tap("action-undo")
        await("promoted PDF undo only changed B") {
            val saved = storage.load().associateBy { it.id }
            saved[notes[0].id]?.pages?.last()?.strokes?.size == 1 &&
                saved[notes[1].id]?.pages?.last()?.strokes?.size == 0
        }
    }

    private fun pdf(): ImportedPages {
        val file = File.createTempFile("split-pages", ".pdf", ctx.cacheDir)
        try {
            val doc = PdfDocument()
            try {
                repeat(2) { i ->
                    val page = doc.startPage(PdfDocument.PageInfo.Builder(320, 240, i + 1).create())
                    page.canvas.drawColor(if (i == 0) 0xffdefabc.toInt() else 0xffcdefed.toInt())
                    doc.finishPage(page)
                }
                file.outputStream().use(doc::writeTo)
            } finally { doc.close() }
            return NotebookFiles(ctx).importPdfPages(Uri.fromFile(file))
        } finally { file.delete() }
    }

    private fun editor(count: Int = 3, onlyMainTab: Boolean = false, scroll: Boolean = false, mapTest: Boolean = false, run: (NotebookStorage) -> Unit) {
        check(BuildConfig.DEBUG && ctx.packageName == "org.moxue.notes.dev")
        check(Build.HARDWARE in listOf("ranchu", "goldfish") || Build.PRODUCT.contains("sdk")) { "Use an isolated AVD" }
        val storage = NotebookStorage(ctx)
        val prefs = ctx.getSharedPreferences("editor", Context.MODE_PRIVATE)
        val keys = setOf("showPaperMap", "railOrder", "toolbarTools", FingerDrawing.KEY, PageFitChoice.KEY, "freePaperPan", "horizontalPageSwipe", "singleFingerSwipe", "pageLayout", "penSeen", "liveBeautify", "showNoteTabs", "noteTabsShownAgain", "noteTabOrder", "closedNoteTabs")
        val saved = prefs.all.filterKeys { it in keys }
        val pdf = pdf()
        val now = System.currentTimeMillis()
        notes = List(count) { index ->
            val name = 'A' + index
            val pages = List(if (scroll && index != 1) 8 else 2) { p ->
                val base = if (index == 1) pdf[p] else NotebookPage()
                base.copy(texts = listOf(InkText(text = "$name${p + 1}", x = .05f, y = .05f)))
            }
            Notebook(title = "分屏测试 $name", pages = pages, lastViewedPageId = if (scroll) pages.first().id else pages.last().id,
                updatedAt = now + 100000 - index, openedAt = now - index, pageAspect = if (index == 1) pdf.pageAspect else 0f)
        }
        val ids = notes.map { it.id }
        try {
            storage.save(storage.load() + notes)
            prefs.edit().putString("pageLayout", if (scroll) "Scroll" else "Single Page").putBoolean("penSeen", true)
                .putBoolean(FingerDrawing.KEY, false).putBoolean("freePaperPan", false).remove(PageFitChoice.KEY)
                .putBoolean("horizontalPageSwipe", true).putBoolean("singleFingerSwipe", true)
                .remove("showPaperMap")
                .apply {
                    if (mapTest) {
                        putStringSet("toolbarTools", (prefs.getStringSet("toolbarTools", null) ?: emptySet()) + "Zoom")
                        putString("railOrder", (listOf("Zoom") + readRailOrder(prefs).filterNot { it == "Zoom" }).joinToString("|"))
                    }
                }
                .putBoolean("showNoteTabs", true).putBoolean("noteTabsShownAgain", true).putBoolean("liveBeautify", false)
                .putString("noteTabOrder", ids.take(if (onlyMainTab) 1 else count).joinToString("\n")).commit()
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                scenario = activity
                tap("notebook-${ids.first()}")
                if (scroll) waitFor("notebook-note-tabs") else panes("A2")
                activity.onActivity { it.window.decorView.getGlobalVisibleRect(area) }
                run(storage)
            }
        } finally {
            storage.save(storage.load().filterNot { it.id in ids })
            storage.close()
            pdf.flatMap { it.images }.forEach { File(it.path).delete() }
            prefs.edit().apply {
                keys.forEach(::remove)
                saved.forEach { (key, value) -> when (value) {
                    is String -> putString(key, value)
                    is Boolean -> putBoolean(key, value)
                    is Set<*> -> putStringSet(key, value.filterIsInstance<String>().toSet())
                } }
            }.commit()
        }
    }
}
