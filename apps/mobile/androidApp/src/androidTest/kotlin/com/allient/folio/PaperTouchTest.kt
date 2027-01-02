package com.allient.folio

import android.content.ClipData
import android.graphics.Bitmap
import android.graphics.RectF
import android.net.Uri
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.matcher.RootMatchers.isPlatformPopup
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Synthetic pages only. No real system clipboard data or pen hardware required. */
@RunWith(AndroidJUnit4::class)
class PaperTouchTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx = inst.targetContext
    private val formula = InkImage(path = "media/coach-formula.png", x = .3f, y = .3f, width = .4f, height = .2f)
    private val down = MotionEvent.ACTION_DOWN
    private val move = MotionEvent.ACTION_MOVE
    private val up = MotionEvent.ACTION_UP
    private val finger = MotionEvent.TOOL_TYPE_FINGER
    private val pen = MotionEvent.TOOL_TYPE_STYLUS

    private fun onPaper(test: InkCanvasView.() -> Unit) = inst.runOnMainSync {
        InkCanvasView(ctx) {}.apply {
            fingerDrawing = false
            documentAspect = 1.6f
            layout(0, 0, 1000, 1600)
            test()
        }
    }

    private var start = 0L
    private fun InkCanvasView.send(action: Int, px: Float, py: Float, tool: Int = finger, second: Int? = null, flags: Int = 0) {
        val now = SystemClock.uptimeMillis()
        if (action == down) start = now
        val count = if (second == null) 1 else 2
        val event = MotionEvent.obtain(start, now, action, count,
            Array(count) { i -> MotionEvent.PointerProperties().apply { id = i; toolType = if (i == 0) tool else checkNotNull(second) } },
            Array(count) { i -> MotionEvent.PointerCoords().apply {
                x = px + i * 120f; y = py; pressure = if (action == up) 0f else .65f; size = .03f
            } }, 0, 0, 1f, 1f, 0, 0, if (tool == pen) InputDevice.SOURCE_STYLUS else InputDevice.SOURCE_TOUCHSCREEN, flags)
        try { dispatchTouchEvent(event) } finally { event.recycle() }
    }

    private fun InkCanvasView.hold(x: Float, y: Float) {
        send(down, x, y)
        paperTouch.fire()
        send(up, x, y)
    }

    @Test fun scrollModePicksFormulaThenDragsAtSharedZoomOnce() = onPaper {
        singleFingerVerticalSwipe = true
        penState = DocumentPenState()
        documentZoom = true
        freePan = true
        layout(0, 0, 1000, 3200)
        applyDocumentViewport(2f, -460f)
        images = listOf(formula)
        var selected: String? = null
        var commits = 0
        onObjectSelectionChanged = { id, _ -> selected = id }
        onObjectsChanged = { _, _ -> commits++ }
        send(down, 540f, 1280f)
        assertFalse(penState!!.grabbed)
        paperTouch.fire()
        assertTrue(penState!!.grabbed)
        assertEquals(formula.id, selected)
        assertEquals(CanvasMode.Write, mode)
        send(move, 640f, 1440f)
        send(move, 740f, 1600f)
        assertEquals(0, commits)
        send(up, 740f, 1600f)
        assertEquals(1, commits)
        assertEquals(.4f, images.single().x, .001f)
        assertEquals(.4f, images.single().y, .001f)
        assertTrue(strokes.isEmpty())
        assertEquals(2f, zoom, 0f)
        assertEquals(-460f, documentPanX, .1f)
        assertFalse(hasPendingEdits)
    }

    @Test fun smallPannedSheetPicksAgainAndResizesWithoutSnappingToContact() = onPaper {
        freePan = true
        layout(0, 0, 1000, 800)
        jumpTo(.5f, .4f, .5f)
        images = listOf(formula)
        var commits = 0
        onObjectsChanged = { _, _ -> commits++ }
        hold(500f, 400f)
        // Grip at (600,480), contact slightly inside.
        send(down, 596f, 477f)
        send(move, 646f, 517f)
        send(up, 646f, 517f)
        val resized = images.single()
        assertEquals(.3f, resized.x, .001f)
        assertEquals(.3f, resized.y, .001f)
        assertEquals(.5f, resized.width, .001f)
        assertEquals(.25f, resized.height, .001f)
        assertEquals(1, commits)
        deselectObject()
        hold(500f, 400f)
        send(down, 500f, 400f)
        send(move, 450f, 360f)
        send(MotionEvent.ACTION_CANCEL, 450f, 360f)
        assertEquals(resized, images.single())
        assertEquals(1, commits)
        assertEquals(.5f, zoom, .001f)
    }

    @Test fun rotatedMirroredTextUsesDrawnAxesAndFingerMenuDispatchesEditOnlyOnRelease() = onPaper {
        fingerDrawing = true
        val note = InkText(text = "公式演示\n再次编辑", x = .5f, y = .4f, size = 24f, flipX = true,
            rotation = 90f, alignment = "End")
        texts = listOf(note)
        val bounds = textPageBounds(note)
        val calls = mutableListOf<CanvasAction>()
        onCanvasAction = { calls += it }
        hold(bounds.centerX(), bounds.centerY())
        assertTrue(strokes.isEmpty())
        assertEquals(CanvasMode.Write, mode)
        val edit = objectButtons(bounds, 10, 0f, 0f).first()
        send(down, edit.centerX(), edit.centerY())
        assertTrue(calls.isEmpty())
        send(up, edit.centerX(), edit.centerY())
        assertEquals(listOf(CanvasAction.Edit), calls)
        assertTrue(strokes.isEmpty())
        val old = textBox(note)
        val anchor = Offset(500f, 640f)
        fun screen(p: Offset) = anchor + (p - anchor).turned(90f, true)
        val fixed = screen(old.bottomRight)
        val grip = screen(old.topLeft)
        val end = grip + (grip - fixed) * .5f
        send(down, grip.x, grip.y)
        send(move, end.x, end.y)
        send(up, end.x, end.y)
        val next = texts.single()
        assertEquals(36f, next.size, .05f)
        val a = Offset(next.x * width, next.y * documentHeight)
        assertEquals(0f, (a + (textBox(next).bottomRight - a).turned(90f, true) - fixed).getDistance(), .1f)
        assertEquals(note.id, next.id)
    }

    @Test fun scrollPinchPalmAndSharedPenCancelTheTimerOrRollBackTheDrag() = onPaper {
        images = listOf(formula)
        singleFingerVerticalSwipe = true
        penState = DocumentPenState()
        var selected: String? = null
        onObjectSelectionChanged = { id, _ -> selected = id }
        send(down, 500f, 640f)
        send(move, 500f, 900f)
        paperTouch.fire()
        send(up, 500f, 900f)
        assertNull(selected)
        send(down, 500f, 640f)
        send(MotionEvent.ACTION_POINTER_DOWN or 256, 500f, 640f, second = finger)
        paperTouch.fire()
        send(MotionEvent.ACTION_CANCEL, 500f, 640f)
        assertNull(selected)
        send(down, 500f, 640f)
        send(up, 500f, 640f, flags = MotionEvent.FLAG_CANCELED)
        paperTouch.fire()
        assertNull(selected)
        send(down, 500f, 640f)
        penState!!.takeFingers()
        paperTouch.fire()
        send(up, 500f, 640f)
        assertNull(selected)
        hold(500f, 640f)
        send(down, 500f, 640f)
        send(move, 580f, 640f)
        assertNotEquals(formula, images.single())
        send(MotionEvent.ACTION_POINTER_DOWN or 256, 580f, 640f, second = finger)
        assertEquals(formula, images.single())
        send(MotionEvent.ACTION_CANCEL, 580f, 640f)
        assertFalse(hasPendingEdits)
        assertTrue(strokes.isEmpty())
    }

    @Test fun penJoiningPendingHoldTakesOverAndOnlyThePenLeavesInk() = onPaper {
        images = listOf(formula)
        singleFingerVerticalSwipe = true
        penState = DocumentPenState()
        var picked: String? = null
        onObjectSelectionChanged = { id, _ -> picked = id }
        send(down, 500f, 640f)
        send(MotionEvent.ACTION_POINTER_DOWN or 256, 500f, 640f, second = pen)
        paperTouch.fire()
        send(move, 530f, 650f, second = pen)
        send(move, 560f, 670f, second = pen)
        send(MotionEvent.ACTION_POINTER_UP or 256, 560f, 670f, second = pen)
        send(up, 560f, 670f)
        assertNull(picked)
        assertEquals(formula, images.single())
        assertEquals(1, strokes.size)
        assertTrue(strokes.single().points.all { it.x >= .6f })
    }

    @Test fun narrowSplitWrapsButtonsAndHidesTheBarForAnOffscreenObject() = onPaper {
        val narrow = dp(205f).toInt()
        layout(0, 0, narrow, dp(400f).toInt())
        val box = RectF(narrow * .2f, dp(300f), narrow * .85f, dp(345f))
        val buttons = objectButtons(box, 10, 0f, 0f)
        assertEquals(10, buttons.size)
        assertTrue(buttons.all { it.left >= 0 && it.right <= width && it.top >= 0 && it.bottom <= height })
        assertTrue(buttons.first().top < buttons.last().top)
        assertTrue(objectButtons(box, 10, -width * 2f, 0f).isEmpty())
    }

    @Test fun penAfterFingerSelectionWritesNormallyAndDoesNotMoveImage() = onPaper {
        images = listOf(formula)
        hold(500f, 640f)
        send(down, 500f, 640f, pen)
        send(move, 580f, 660f, pen)
        send(up, 580f, 660f, pen)
        assertEquals(1, strokes.size)
        assertEquals(formula, images.single())
        assertEquals(CanvasMode.Write, mode)
    }

    @Test fun lockedHiddenAndBackgroundAreSkippedButOrdinaryImportedPictureIsPicked() = onPaper {
        layers = layers + InkLayer("hidden", "隐藏", visible = false) + InkLayer("locked", "锁定", locked = true)
        images = listOf(formula.copy(x = 0f, y = 0f, width = 1f, height = 1f),
            formula.copy(id = "a", layerId = "locked"), formula.copy(id = "b", layerId = "hidden"))
        var picked: String? = null
        onObjectSelectionChanged = { id, _ -> picked = id }
        hold(500f, 640f)
        assertNull(picked)
        images = images + formula.copy(id = "ordinary", path = "/media/own.jpg")
        hold(500f, 640f)
        assertEquals("ordinary", picked)
    }

    @Test fun syntheticProviderImageMakesAnIndependentFileAndKeepsAspect() {
        val dir = File(ctx.cacheDir, "exports").apply { mkdirs() }
        val file = File.createTempFile("paper", ".png", dir)
        try {
            val bitmap = Bitmap.createBitmap(180, 60, Bitmap.Config.ARGB_8888)
            try { file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) } }
            finally { bitmap.recycle() }
            val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", file)
            val data = ClipData.newUri(ctx.contentResolver, "合成图", uri)
            assertEquals(uri, paperClip(data).image)
            val copy = NotebookFiles(ctx).copyPaperImage(uri, .72f)
            val imported = File(copy.path)
            try {
                assertNotEquals(file, imported)
                assertTrue(file.readBytes().contentEquals(imported.readBytes()))
                assertEquals(3f, copy.width / (copy.height * .72f), .001f)
                assertNull(paperClip(ClipData.newRawUri("非图片", Uri.parse("file:///invalid"))).image)
                assertNull(paperClip(null).text)
            } finally { imported.delete() }
        } finally { file.delete() }
    }

    @Test fun editorLocalCopyPasteUndoRedoRetainsOriginalAndReopensTheNewId() {
        // Run the actual editor with an in-memory onNotebookChange, without importing a
        // fixture into the notebook library or overwriting the device clipboard.
        val text = InkText(text = "合成题解", x = .15f, y = .15f)
        val state = mutableStateOf(Notebook(title = "合成", pages = listOf(NotebookPage(texts = listOf(text)))))
        fun findCanvas(view: View): InkCanvasView? = when (view) {
            is InkCanvasView -> view.takeIf { it.isShown && it.width > 0 && it.texts.any { item -> item.id == text.id } }
            is ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { findCanvas(view.getChildAt(it)) }
            else -> null
        }
        fun control(node: AccessibilityNodeInfo?, name: String): AccessibilityNodeInfo? = when {
            node == null -> null
            node.viewIdResourceName?.endsWith(name) == true && node.isEnabled -> node
            else -> (0 until node.childCount).firstNotNullOfOrNull { control(node.getChild(it), name) }
        }
        fun waitUntil(ok: () -> Boolean) {
            repeat(100) { if (ok()) return; Thread.sleep(100) }
            fail("合成笔记未在时限内完成预期编辑")
        }
        fun clickAction(name: String) {
            waitUntil { control(inst.uiAutomation.rootInActiveWindow, name)?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true }
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val repository = ViewModelProvider(activity)[NotebookViewModel::class.java]
                activity.setContent {
                    Box(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }) {
                        NotebookEditor(state.value, {}, { state.value = it }, repository)
                    }
                }
            }
            var canvas: InkCanvasView? = null
            waitUntil {
                scenario.onActivity { canvas = findCanvas(it.window.decorView) }
                canvas != null
            }
            scenario.onActivity {
                val view = requireNotNull(canvas)
                view.selectObject(text.id, true)
                view.onCanvasAction(CanvasAction.Copy)
                view.deselectObject()
                requireNotNull(view.paperTouch.onPaste).invoke(Offset(.65f, .48f), false)
            }
            fun page() = state.value.pages.single()
            waitUntil { page().texts.size == 2 }
            val pasted = page()
            assertEquals(text, pasted.texts.first())
            assertNotEquals(text.id, pasted.texts.last().id)
            assertTrue(pasted.strokes.isEmpty())
            clickAction("action-undo")
            waitUntil { page().texts == listOf(text) }
            clickAction("action-redo")
            waitUntil { page() == pasted }
            assertEquals(pasted, NotebookJsonReader().parse(NotebookJson.notebook(state.value)).pages.single())
        }
    }

    @Test fun realTimerAndPopupReadOnlyAfterClickAndPasteAtVisiblePaperPoint() {
        val scope = MainScope()
        var reads = 0
        var page = NotebookPage(paperColor = "dark")
        var appCopy = ObjectClipboard()
        val words = "再次编辑 公式"
        var system: ClipData? = ClipData.newPlainText("测试文字", words)
        lateinit var view: InkCanvasView
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    view = InkCanvasView(activity) {}.apply {
                        singleFingerVerticalSwipe = true
                        documentAspect = 1.6f
                        freePan = true
                        bindPaperPaste(scope, NotebookFiles(ctx), page.id, local = { appCopy },
                            current = { page }, save = { page = it; texts = page.texts; images = page.images },
                            readSystem = { reads++; system })
                    }
                    activity.setContentView(view)
                }
                inst.waitForIdleSync()
                fun open() {
                    scenario.onActivity { view.send(down, view.width / 2f, view.height / 2f) }
                    Thread.sleep(ViewConfiguration.getLongPressTimeout() + 200L)
                    scenario.onActivity { view.send(up, view.width / 2f, view.height / 2f) }
                    inst.waitForIdleSync()
                }
                scenario.onActivity { view.jumpTo(.45f, .4f, 1.8f) }
                open()
                assertEquals(0, reads)
                onView(withText("粘贴")).inRoot(isPlatformPopup()).perform(click())
                scenario.onActivity {
                    assertEquals(1, reads)
                    val inserted = page.texts.single()
                    assertEquals(words, inserted.text)
                    val box = view.textPageBounds(inserted)
                    val at = view.paperPosition(view.width / 2f, view.height / 2f)
                    assertEquals(at.x, box.centerX() / view.width, .001f)
                    assertEquals(at.y, box.centerY() / view.documentHeight, .001f)
                    assertNotEquals(0xFF252525.toInt(), inserted.color)
                    view.deselectObject()
                    view.jumpTo(.7f, .7f, 1.8f)
                    appCopy = ObjectClipboard(images = listOf(formula))
                    view.canPaste = true
                }
                open()
                onView(withText("粘贴")).inRoot(isPlatformPopup()).perform(click())
                scenario.onActivity {
                    assertEquals(1, reads)
                    assertEquals(formula.path, page.images.single().path)
                    assertNotEquals(formula.id, page.images.single().id)
                    assertEquals(1, page.texts.size)
                    assertTrue(page.strokes.isEmpty())
                    val before = page
                    system = null
                    requireNotNull(view.paperTouch.onPaste).invoke(Offset(.2f, .2f), true)
                    assertEquals(2, reads)
                    assertSame(before, page)
                    view.activeLayerId = "missing"
                    requireNotNull(view.paperTouch.onPaste).invoke(Offset(.2f, .2f), true)
                    assertEquals(2, reads)
                    assertSame(before, page)
                }
            }
        } finally { scope.cancel() }
    }
}
