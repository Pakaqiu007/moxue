package com.allient.folio

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Rect
import android.graphics.RectF
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.File
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Quantitative emulator acceptance suite for UX smoothness & arbitrary-rectangle screen capture:
 * - Test 1: Single-finger drag smoothness & zero backward jitter (Single-Page zoomed + Scroll mode)
 * - Test 2: Pen bar 5 AI Coach modes + quick 圈选 + no bottom-right floating capsule
 * - Test 3: Standalone 雨课堂 entry directly in top bar (decoupled from 双开 picker)
 * - Test 4: No 「摘到主本」 anywhere in 双开 pane or overflow menu
 * - Test 5: Full-screen arbitrary-rectangle capture -> paste InkImage -> undo/redo -> persist on reopen
 */
class UxCaptureVerificationTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx get() = inst.targetContext
    private val evidenceDir: File
        get() = File(ctx.getExternalFilesDir("ux-capture-evidence") ?: ctx.filesDir, "run").apply { mkdirs() }

    @Before fun setup() {
        InkCoachHooks.requirePreviewConfirm = false
        CoachPracticeShelf.clear()
    }

    @After fun teardown() {
        InkCoachHooks.tutorTransportFactory = null
        InkCoachHooks.coachTransportFactory = null
        InkCoachHooks.requirePreviewConfirm = false
        CoachPracticeShelf.clear()
    }

    private fun logMetric(tag: String, line: String) {
        android.util.Log.i("UX_CAPTURE_PROBE", "[$tag] $line")
        File(evidenceDir, "metrics.txt").appendText("[$tag] $line\n")
    }

    private fun allRoots(): List<AccessibilityNodeInfo> {
        if (android.os.Build.VERSION.SDK_INT >= 33) inst.uiAutomation.clearCache()
        val list = mutableListOf<AccessibilityNodeInfo>()
        inst.uiAutomation.rootInActiveWindow?.let { list += it }
        inst.uiAutomation.windows?.forEach { w -> w.root?.let { if (it !in list) list += it } }
        return list
    }

    private fun findNode(root: AccessibilityNodeInfo?, pred: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        if (root == null) return null
        if (pred(root)) return root
        for (i in 0 until root.childCount) findNode(root.getChild(i), pred)?.let { return it }
        return null
    }

    private fun collectNodes(root: AccessibilityNodeInfo?, out: MutableList<AccessibilityNodeInfo>, pred: (AccessibilityNodeInfo) -> Boolean) {
        if (root == null) return
        if (pred(root)) out += root
        for (i in 0 until root.childCount) collectNodes(root.getChild(i), out, pred)
    }

    private fun findAllNodes(pred: (AccessibilityNodeInfo) -> Boolean): List<AccessibilityNodeInfo> {
        val out = mutableListOf<AccessibilityNodeInfo>()
        allRoots().forEach { collectNodes(it, out, pred) }
        return out
    }

    private fun findByTag(tag: String): AccessibilityNodeInfo? =
        allRoots().firstNotNullOfOrNull { r -> findNode(r) { it.viewIdResourceName?.endsWith(tag) == true } }

    private fun findByText(text: String, exact: Boolean = false): AccessibilityNodeInfo? =
        allRoots().firstNotNullOfOrNull { r ->
            findNode(r) {
                val t = it.text?.toString()
                val cd = it.contentDescription?.toString()
                if (exact) t == text || cd == text else (t?.contains(text) == true || cd?.contains(text) == true)
            }
        }

    private fun waitForTag(tag: String, timeoutMs: Long = 12_000): AccessibilityNodeInfo {
        val until = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < until) {
            findByTag(tag)?.let { return it }
            Thread.sleep(100)
        }
        error("Missing testTag: $tag")
    }

    private fun waitForTagGone(tag: String, timeoutMs: Long = 10_000) {
        val until = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < until) {
            if (findByTag(tag) == null) return
            Thread.sleep(100)
        }
        error("testTag did not disappear: $tag")
    }

    private fun waitForText(text: String, exact: Boolean = false, timeoutMs: Long = 10_000): AccessibilityNodeInfo {
        val until = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < until) {
            findByText(text, exact)?.let { return it }
            Thread.sleep(100)
        }
        error("Missing text: $text")
    }

    private fun tapScreen(x: Float, y: Float, settleMs: Long = 450L) {
        val down = SystemClock.uptimeMillis()
        val eDown = MotionEvent.obtain(down, down, MotionEvent.ACTION_DOWN, x, y, 0)
        eDown.source = InputDevice.SOURCE_TOUCHSCREEN
        inst.uiAutomation.injectInputEvent(eDown, true); eDown.recycle()
        Thread.sleep(45)
        val eUp = MotionEvent.obtain(down, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, x, y, 0)
        eUp.source = InputDevice.SOURCE_TOUCHSCREEN
        inst.uiAutomation.injectInputEvent(eUp, true); eUp.recycle()
        Thread.sleep(settleMs)
    }

    private fun clickNode(node: AccessibilityNodeInfo, settleMs: Long = 450L) {
        val r = Rect().also { node.getBoundsInScreen(it) }
        if (r.width() > 0 && r.height() > 0) {
            tapScreen(r.exactCenterX(), r.exactCenterY(), settleMs)
            return
        }
        var cur: AccessibilityNodeInfo? = node
        while (cur != null) {
            if (cur.isClickable && cur.isEnabled && cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                Thread.sleep(settleMs)
                return
            }
            cur = cur.parent
        }
        error("Unable to click node: ${node.viewIdResourceName} / ${node.text}")
    }

    private fun tapTag(tag: String, settleMs: Long = 450L) = clickNode(waitForTag(tag), settleMs)
    private fun tapText(text: String, exact: Boolean = true, settleMs: Long = 450L) =
        clickNode(findByText(text, exact) ?: waitForText(text, exact), settleMs)

    private fun injectUiDrag(x0: Float, y0: Float, x1: Float, y1: Float, steps: Int = 18, stepDelayMs: Long = 16L) {
        val t0 = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(t0, t0, MotionEvent.ACTION_DOWN, x0, y0, 0)
        down.source = InputDevice.SOURCE_TOUCHSCREEN
        inst.uiAutomation.injectInputEvent(down, true)
        down.recycle()
        for (i in 1..steps) {
            Thread.sleep(stepDelayMs)
            val f = i.toFloat() / steps
            val x = x0 + (x1 - x0) * f
            val y = y0 + (y1 - y0) * f
            val move = MotionEvent.obtain(t0, SystemClock.uptimeMillis(), MotionEvent.ACTION_MOVE, x, y, 0)
            move.source = InputDevice.SOURCE_TOUCHSCREEN
            inst.uiAutomation.injectInputEvent(move, true)
            move.recycle()
        }
        Thread.sleep(stepDelayMs)
        val up = MotionEvent.obtain(t0, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, x1, y1, 0)
        up.source = InputDevice.SOURCE_TOUCHSCREEN
        inst.uiAutomation.injectInputEvent(up, true)
        up.recycle()
        Thread.sleep(300)
    }

    private fun saveFullWindowShot(name: String): File {
        Thread.sleep(350)
        val bmp = requireNotNull(inst.uiAutomation.takeScreenshot()) { "takeScreenshot null for $name" }
        val file = File(evidenceDir, "$name.png")
        try {
            file.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 95, it) }
        } finally {
            bmp.recycle()
        }
        logMetric("SHOT", "$name -> ${file.absolutePath} (${file.length()} bytes)")
        return file
    }

    private fun collectCanvases(v: View): List<InkCanvasView> = when (v) {
        is InkCanvasView -> listOf(v)
        is ViewGroup -> (0 until v.childCount).flatMap { collectCanvases(v.getChildAt(it)) }
        else -> emptyList()
    }

    private fun activeCanvas(act: MainActivity): InkCanvasView =
        collectCanvases(act.window.decorView).first { it.isShown && it.width > 0 && it.height > 0 }

    private fun dispatchWindow(
        act: MainActivity,
        downTime: Long,
        eventTime: Long,
        action: Int,
        pointers: List<Triple<Int, Float, Float>>,
        toolTypes: List<Int>,
        pressure: Float = 0.8f,
    ) {
        val props = Array(pointers.size) { i ->
            MotionEvent.PointerProperties().apply { id = pointers[i].first; toolType = toolTypes[i] }
        }
        val coords = Array(pointers.size) { i ->
            MotionEvent.PointerCoords().apply { x = pointers[i].second; y = pointers[i].third; this.pressure = pressure; size = 0.04f }
        }
        val src = if (toolTypes.any { it == MotionEvent.TOOL_TYPE_STYLUS }) {
            InputDevice.SOURCE_STYLUS or InputDevice.SOURCE_TOUCHSCREEN
        } else {
            InputDevice.SOURCE_TOUCHSCREEN
        }
        val e = MotionEvent.obtain(downTime, eventTime, action, props.size, props, coords, 0, 0, 1f, 1f, 33, 0, src, 0)
        try { act.window.callback.dispatchTouchEvent(e) } finally { e.recycle() }
    }

    private fun sampleNotebook(title: String, pageCount: Int = 2): Notebook {
        fun poly(id: String, color: Int, ox: Float, oy: Float, sx: Float, sy: Float, pts: List<Pair<Float, Float>>) =
            InkStroke(
                "Pen",
                color,
                4.5f,
                pts.mapIndexed { idx, (x, y) -> InkPoint(ox + x * sx, oy + y * sy, 0.85f, idx * 14L) },
                id,
            )
        val p1 = NotebookPage(
            id = "$title-p1",
            texts = listOf(
                InkText(text = "例题：解方程 2x + 3 = 11，求函数 y = x² - 4x + 3 顶点", x = 0.08f, y = 0.14f, size = 18f, boxWidth = 0.78f),
                InkText(text = "提示区：单指拖拽手感与任意矩形截屏验收样本", x = 0.08f, y = 0.56f, size = 15f, boxWidth = 0.72f),
            ),
            strokes = listOf(
                poly("s1", Color.rgb(30, 64, 175), 0.12f, 0.28f, 0.06f, 0.08f, listOf(0f to 0.2f, 0.4f to 0f, 0.9f to 0.25f, 0f to 1f, 1f to 1f)),
                poly("s2", Color.rgb(185, 28, 28), 0.22f, 0.28f, 0.06f, 0.08f, listOf(0.1f to 0.1f, 0.9f to 0.9f)),
                poly("s3", Color.rgb(185, 28, 28), 0.22f, 0.28f, 0.06f, 0.08f, listOf(0.9f to 0.1f, 0.1f to 0.9f)),
                poly("s4", Color.rgb(21, 128, 61), 0.32f, 0.28f, 0.14f, 0.08f, listOf(0f to 0.5f, 0.35f to 0.1f, 0.7f to 0.9f, 1f to 0.4f)),
                poly("s5", Color.BLACK, 0.12f, 0.44f, 0.40f, 0.03f, listOf(0f to 0.5f, 0.5f to 0.45f, 1f to 0.55f)),
            ),
        )
        val extraPages = (2..pageCount).map { idx ->
            NotebookPage(
                id = "$title-p$idx",
                texts = listOf(InkText(text = "第 $idx 页内容 · 滚动拖拽测试页", x = 0.10f, y = 0.16f, size = 18f, boxWidth = 0.70f)),
                strokes = listOf(
                    poly("sp$idx", Color.rgb(30, 64, 175), 0.14f, 0.30f, 0.40f, 0.06f, listOf(0f to 0.2f, 0.5f to 0.8f, 1f to 0.2f)),
                ),
            )
        }
        return Notebook(title = title, updatedAt = System.currentTimeMillis() + 600_000, pages = listOf(p1) + extraPages)
    }

    private fun withNotebook(
        book: Notebook,
        layout: String = "Single Page",
        fingerDrawing: Boolean = false,
        freePan: Boolean = true,
        extraBooks: List<Notebook> = emptyList(),
        keepSavedOnExit: Boolean = false,
        body: (ActivityScenario<MainActivity>) -> Unit,
    ) {
        val prefs = ctx.getSharedPreferences("editor", Context.MODE_PRIVATE)
        val keys = listOf("pageLayout", FingerDrawing.KEY, "pinchToZoom", "freePaperPan", "horizontalPageSwipe", "singleFingerSwipe", "penSeen", CoachBudgetMode.PREF_KEY, "liveBeautify")
        val saved = prefs.all.filterKeys { it in keys }
        val storage = NotebookStorage(ctx)
        val allNew = listOf(book) + extraBooks
        val newIds = allNew.map { it.id }.toSet()
        storage.save(storage.load().filterNot { it.id in newIds || it.title in allNew.map { b -> b.title } } + allNew)
        prefs.edit()
            .putString("pageLayout", layout)
            .putBoolean(FingerDrawing.KEY, fingerDrawing)
            .putBoolean("pinchToZoom", true)
            .putBoolean("freePaperPan", freePan)
            .putBoolean("horizontalPageSwipe", true)
            .putBoolean("singleFingerSwipe", true)
            .putBoolean("penSeen", true)
            .putBoolean("liveBeautify", false)
            .putString(CoachBudgetMode.PREF_KEY, CoachBudgetMode.DeepPractice.key)
            .commit()
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                clickNode(waitForTag("notebook-${book.id}", 20_000))
                waitForTag("editor-pen-bar", 12_000)
                Thread.sleep(500)
                body(scenario)
            }
        } finally {
            if (!keepSavedOnExit) {
                storage.save(storage.load().filterNot { it.id in newIds })
            }
            prefs.edit().apply {
                keys.forEach(::remove)
                saved.forEach { (k, v) ->
                    when (v) {
                        is Boolean -> putBoolean(k, v)
                        is String -> putString(k, v)
                    }
                }
            }.commit()
        }
    }

    private fun tapUndo() {
        val undoNode = allRoots().firstNotNullOfOrNull { root ->
            findNode(root) {
                val cd = it.contentDescription?.toString().orEmpty()
                cd.contains("撤销") || cd.contains("Undo")
            }
        }
        assertNotNull("Undo button must exist in editor top bar", undoNode)
        clickNode(undoNode!!, 400L)
    }

    private fun tapRedo() {
        val redoNode = allRoots().firstNotNullOfOrNull { root ->
            findNode(root) {
                val cd = it.contentDescription?.toString().orEmpty()
                cd.contains("重做") || cd.contains("Redo")
            }
        }
        assertNotNull("Redo button must exist in editor top bar", redoNode)
        clickNode(redoNode!!, 400L)
    }

    // ============================================================================================
    // TEST 1: Single-finger drag smoothness & zero jitter (Single-Page zoomed + Scroll mode)
    // ============================================================================================
    @Test fun test1SingleFingerDragSmoothnessZeroJitter() {
        // Part A: Single-Page zoomed mode (freePan = true and freePan = false)
        for (freePan in listOf(true, false)) {
            val book = sampleNotebook("UxDragSingle_${if (freePan) "free" else "locked"}", pageCount = 2)
            withNotebook(book, layout = "Single Page", fingerDrawing = false, freePan = freePan) { scenario ->
                fun measureSinglePageDrag(label: String, frames: Int, stepDx: Float, stepDy: Float) {
                    var startX = 0f
                    var startY = 0f
                    scenario.onActivity { act ->
                        val v = activeCanvas(act)
                        v.setZoom(1.8f)
                        v.panToFraction(0.50f, 0.50f)
                        val vis = Rect().also { v.getGlobalVisibleRect(it) }
                        startX = vis.exactCenterX()
                        startY = vis.exactCenterY()
                    }
                    Thread.sleep(200)

                    val xs = mutableListOf<Float>()
                    val ys = mutableListOf<Float>()
                    val dispatchMs = mutableListOf<Double>()
                    val t0 = SystemClock.uptimeMillis()
                    val tools = listOf(MotionEvent.TOOL_TYPE_FINGER)

                    scenario.onActivity { act ->
                        val v = activeCanvas(act)
                        dispatchWindow(act, t0, t0, MotionEvent.ACTION_DOWN, listOf(Triple(0, startX, startY)), tools, 1f)
                        val p = v.onScreen(RectF(0.5f, 0.5f, 0.5f, 0.5f))
                        xs += p.left
                        ys += p.top
                    }

                    for (i in 1..frames) {
                        Thread.sleep(16)
                        val tx = startX + stepDx * i
                        val ty = startY + stepDy * i
                        val et = t0 + i * 16L
                        scenario.onActivity { act ->
                            val v = activeCanvas(act)
                            val n0 = System.nanoTime()
                            dispatchWindow(act, t0, et, MotionEvent.ACTION_MOVE, listOf(Triple(0, tx, ty)), tools, 1f)
                            val n1 = System.nanoTime()
                            dispatchMs += (n1 - n0) / 1_000_000.0
                            val p = v.onScreen(RectF(0.5f, 0.5f, 0.5f, 0.5f))
                            xs += p.left
                            ys += p.top
                        }
                    }

                    scenario.onActivity { act ->
                        dispatchWindow(
                            act, t0, t0 + (frames + 1) * 16L, MotionEvent.ACTION_UP,
                            listOf(Triple(0, startX + stepDx * frames, startY + stepDy * frames)), tools, 0f,
                        )
                    }
                    Thread.sleep(180)

                    val dxs = (1 until xs.size).map { xs[it] - xs[it - 1] }
                    val dys = (1 until ys.size).map { ys[it] - ys[it - 1] }
                    val eps = 0.05f
                    var backwardX = 0
                    var backwardY = 0
                    var activeFrames = 0
                    for (i in dxs.indices) {
                        val dx = dxs[i]
                        val dy = dys[i]
                        val moved = hypot(dx, dy)
                        if (moved > 0.5f) activeFrames++
                        if (stepDx > 0f && dx < -eps) backwardX++
                        if (stepDx < 0f && dx > eps) backwardX++
                        if (stepDy > 0f && dy < -eps) backwardY++
                        if (stepDy < 0f && dy > eps) backwardY++
                    }
                    val totalDx = xs.last() - xs.first()
                    val totalDy = ys.last() - ys.first()
                    val totalDist = hypot(totalDx, totalDy)
                    val sortedMs = dispatchMs.sorted()
                    val p95Ms = sortedMs[(sortedMs.size * 0.95).toInt().coerceAtMost(sortedMs.lastIndex)]
                    val meanMs = dispatchMs.average()
                    val maxMs = sortedMs.last()

                    logMetric(
                        "DRAG_SINGLE_$label",
                        "freePan=$freePan frames=$frames active=$activeFrames backwardX=$backwardX backwardY=$backwardY " +
                            "totalDx=${"%.1f".format(totalDx)} totalDy=${"%.1f".format(totalDy)} dist=${"%.1f".format(totalDist)} " +
                            "meanMs=${"%.2f".format(meanMs)} p95Ms=${"%.2f".format(p95Ms)} maxMs=${"%.2f".format(maxMs)}",
                    )
                    assertEquals("$label: 0 backward-jitter X frames", 0, backwardX)
                    assertEquals("$label: 0 backward-jitter Y frames", 0, backwardY)
                    assertTrue("$label: need >= 25 active smooth frames (got $activeFrames)", activeFrames >= 25)
                    assertTrue("$label: total displacement must be > 150px (got $totalDist)", totalDist > 150f)
                    assertTrue("$label: p95 frame dispatch time must be < 16ms (got $p95Ms)", p95Ms < 16.0)
                }

                measureSinglePageDrag("DIAG", frames = 30, stepDx = -8f, stepDy = -6f)
                measureSinglePageDrag("HORIZ", frames = 28, stepDx = 9f, stepDy = 0f)
                measureSinglePageDrag("VERT", frames = 28, stepDx = 0f, stepDy = 8f)
            }
        }

        // Part B: Scroll layout continuous single-finger drag (30 frames)
        val scrollBook = sampleNotebook("UxDragScroll", pageCount = 3)
        withNotebook(scrollBook, layout = "Scroll", fingerDrawing = false, freePan = false) { scenario ->
            var startX = 0f
            var startY = 0f
            val ys = mutableListOf<Int>()
            val dispatchMs = mutableListOf<Double>()
            val frames = 30
            val stepDy = -16f
            val tools = listOf(MotionEvent.TOOL_TYPE_FINGER)

            scenario.onActivity { act ->
                val v = activeCanvas(act)
                val vis = Rect().also { v.getGlobalVisibleRect(it) }
                startX = vis.exactCenterX()
                startY = vis.top + vis.height() * 0.72f
            }
            Thread.sleep(200)

            val t0 = SystemClock.uptimeMillis()
            scenario.onActivity { act ->
                val v = activeCanvas(act)
                dispatchWindow(act, t0, t0, MotionEvent.ACTION_DOWN, listOf(Triple(0, startX, startY)), tools, 1f)
                val loc = IntArray(2).also { v.getLocationInWindow(it) }
                ys += loc[1]
            }

            for (i in 1..frames) {
                Thread.sleep(16)
                val ty = startY + stepDy * i
                val et = t0 + i * 16L
                scenario.onActivity { act ->
                    val v = activeCanvas(act)
                    val n0 = System.nanoTime()
                    dispatchWindow(act, t0, et, MotionEvent.ACTION_MOVE, listOf(Triple(0, startX, ty)), tools, 1f)
                    val n1 = System.nanoTime()
                    dispatchMs += (n1 - n0) / 1_000_000.0
                    val loc = IntArray(2).also { v.getLocationInWindow(it) }
                    ys += loc[1]
                }
            }

            scenario.onActivity { act ->
                dispatchWindow(act, t0, t0 + (frames + 1) * 16L, MotionEvent.ACTION_UP,
                    listOf(Triple(0, startX, startY + stepDy * frames)), tools, 0f)
            }
            Thread.sleep(350)

            val deltas = (1 until ys.size).map { ys[it] - ys[it - 1] }
            val backward = deltas.count { it > 0 } // Dragging finger up => page loc[1] must never move down (+)!
            val active = deltas.count { it < 0 }
            val totalScroll = ys.first() - ys.last()
            val sortedMs = dispatchMs.sorted()
            val p95Ms = sortedMs[(sortedMs.size * 0.95).toInt().coerceAtMost(sortedMs.lastIndex)]
            val meanMs = dispatchMs.average()

            logMetric(
                "DRAG_SCROLL",
                "frames=$frames active=$active backward=$backward totalScrollPx=$totalScroll " +
                    "meanMs=${"%.2f".format(meanMs)} p95Ms=${"%.2f".format(p95Ms)} deltas=$deltas",
            )
            assertEquals("Scroll drag: 0 backward-jitter frames", 0, backward)
            assertTrue("Scroll drag: need >= 25 active smooth frames (got $active)", active >= 25)
            assertTrue("Scroll drag: total scroll must be >= 220px (got $totalScroll)", totalScroll >= 220)
            assertTrue("Scroll drag: p95 frame dispatch time must be < 16ms (got $p95Ms)", p95Ms < 16.0)
        }
    }

    // ============================================================================================
    // TEST 2: Grouped pen-bar pill (no bottom-right StudyControls) + expandable 5-mode coach strip
    // ============================================================================================
    @Test fun test2PenBarFiveAiModesCircleSelectAndNoBottomRightCapsule() {
        InkCoachHooks.tutorTransportFactory = {
            CoachTransport { _, _, _ ->
                """{"stem":"例题：解方程 2x + 3 = 11","box":[0.11,0.27,0.48,0.38],"direction":"balance","mark":"circle","hints":["观察等号左边的常数项是什么？","两边同时减 3 得 2x = 8"]}"""
            }
        }
        val book = sampleNotebook("UxPenBarAiModes")
        withNotebook(book) { _ ->
            val displayH = ctx.resources.displayMetrics.heightPixels
            val penBar = waitForTag("editor-pen-bar")
            val penBarRect = Rect().also { penBar.getBoundsInScreen(it) }
            val studyPill = waitForTag("pen-bar-study-pill")
            val pillRect = Rect().also { studyPill.getBoundsInScreen(it) }

            assertTrue(
                "pen-bar-study-pill must lie vertically inside editor-pen-bar ($pillRect vs $penBarRect)",
                pillRect.top >= penBarRect.top - 6 && pillRect.bottom <= penBarRect.bottom + 6,
            )

            // Verify all 7 grouped study/capture buttons live inside pen-bar-study-pill in editor-pen-bar
            val pillTags = listOf(
                "study-dual-btn",
                "action-rain-classroom",
                "study-question-btn",
                "study-scan-btn",
                "study-ai-btn",
                "study-coach-toggle",
                "action-screen-capture",
            )
            for (tag in pillTags) {
                val node = waitForTag(tag)
                val r = Rect().also { node.getBoundsInScreen(it) }
                assertTrue(
                    "$tag must lie inside pen-bar-study-pill ($r vs $pillRect)",
                    r.left >= pillRect.left - 6 && r.right <= pillRect.right + 6 &&
                        r.top >= pillRect.top - 6 && r.bottom <= pillRect.bottom + 6,
                )
            }

            // Assert ZERO floating study/coach buttons exist in the bottom half of the screen
            val forbiddenBottomLabels = setOf(
                "双开", "换本", "圈题", "扫屏背诵", "AI", "展开 AI", "打开组件",
                "直接解答", "分步提示", "画图演示", "教下一步", "检查纠错", "伴学", "伴学中",
            )
            val bottomHalfNodes = findAllNodes { node ->
                val txt = node.text?.toString().orEmpty()
                if (txt !in forbiddenBottomLabels) return@findAllNodes false
                val r = Rect().also { node.getBoundsInScreen(it) }
                r.top > displayH / 2
            }
            assertTrue("Zero floating StudyControls or AI capsule buttons may exist in bottom half: $bottomHalfNodes", bottomHalfNodes.isEmpty())

            // When 伴学 is OFF, floating 5-mode capsule is hidden and no extra editor-coach-bar exists
            assertNull("No extra editor-coach-bar may exist", findByTag("editor-coach-bar"))
            assertNull("Floating coach capsule should be hidden when 伴学 is OFF", findByTag("ink-coach-capsule"))

            // Screenshot (clean pen bar with grouped pill, 伴学 OFF, zero bottom-right StudyControls)
            saveFullWindowShot("shot_1080_editor_clean")

            // Toggle 伴学 ON -> original floating 5-mode capsule appears cleanly (NO extra top row)
            tapTag("study-coach-toggle", settleMs = 500L)
            assertNull("No extra editor-coach-bar row when 伴学 is ON", findByTag("editor-coach-bar"))
            val capsule = waitForTag("ink-coach-capsule", 8_000)
            val capsuleRect = Rect().also { capsule.getBoundsInScreen(it) }
            assertTrue(
                "Floating ink-coach-capsule must appear cleanly near top of canvas ($capsuleRect vs $penBarRect)",
                capsuleRect.top >= penBarRect.bottom - 8 && capsuleRect.bottom < displayH / 2,
            )

            val coachTags = listOf(
                "coach-select-region-btn",
                "coach-solve-btn",
                "coach-hint-btn",
                "coach-visual-btn",
                "coach-next-step-btn",
                "coach-check-btn",
                "coach-budget-btn",
            )
            for (tag in coachTags) {
                val node = waitForTag(tag)
                val r = Rect().also { node.getBoundsInScreen(it) }
                assertTrue(
                    "$tag must lie inside floating ink-coach-capsule ($r vs $capsuleRect)",
                    r.centerY() in capsuleRect.top..capsuleRect.bottom &&
                        r.left >= capsuleRect.left - 12 && r.right <= capsuleRect.right + 12,
                )
            }

            // Screenshot: single pen bar row with grouped pill + restored floating AI Coach capsule (NO extra top bar)
            saveFullWindowShot("shot_1080_editor_coach_floating")

            // Tap 圈选 button -> enters region select mode cleanly
            tapTag("coach-select-region-btn")
            val selectOverlay = findByTag("coach-region-selector") ?: findByText("框选", exact = false)
            assertNotNull("Tapping 圈选 must activate region selection mode", selectOverlay)
            findByText("取消", exact = true)?.let { clickNode(it, 300L) }

            // Tap 分步提示 from the floating capsule -> hint annotation renders cleanly
            tapTag("coach-hint-btn")
            waitForTag("coach-hint-level-1", 10_000)
            logMetric("PENBAR_1080", "SINGLE_PEN_ROW=true PILL_ITEMS=7 BOTTOM_RIGHT_NODES=0 FLOATING_CAPSULE=true HINT_OK=true")
        }
    }

    // ============================================================================================
    // TEST 3: Standalone 雨课堂 entry directly opens 雨课堂 without 双开 + Screenshot (b)
    // ============================================================================================
    @Test fun test3StandaloneRainClassroom() {
        val book = sampleNotebook("UxStandaloneRain")
        val storage = NotebookStorage(ctx)
        val existingPracticeIds = storage.load().filter { PRACTICE_TAG in it.tags }.map { it.id }.toSet()
        try {
            withNotebook(book) { scenario ->
                // 0. Open 双开 picker BEFORE practice lesson creation -> verify 雨课堂 / 离线试课 buttons are decoupled
                tapText("双开", exact = true, settleMs = 500L)
                waitForTag("study-desk-picker", 8_000)
                val pickerNode = waitForTag("study-desk-picker")
                assertNull("双开 picker must NOT contain 雨课堂 entry", findNode(pickerNode) { it.text?.toString()?.contains("雨课堂") == true })
                assertNull("双开 picker must NOT contain 离线试课 · 免登录 button", findNode(pickerNode) { it.text?.toString()?.contains("免登录") == true })
                tapText("取消", exact = true, settleMs = 350L)

                // 1. Tap standalone 雨课堂 directly in top bar
                tapTag("action-rain-classroom", settleMs = 600L)
                waitForTag("rain-classroom-dialog", 8_000)
                assertNull("Standalone 雨课堂 must NOT open 双开 picker", findByTag("study-desk-picker"))
                waitForTag("rain-offline-practice-btn", 6_000)

                // Screenshot (b1): standalone 雨课堂 dialog
                saveFullWindowShot("shot_b_standalone_rain_dialog")

                // 2. Enter offline practice lesson directly from standalone 雨课堂
                tapTag("rain-offline-practice-btn", settleMs = 1000L)
                var twoPanes = false
                val deadline = SystemClock.elapsedRealtime() + 12_000
                while (SystemClock.elapsedRealtime() < deadline) {
                    scenario.onActivity { act ->
                        val panes = collectCanvases(act.window.decorView).filter { it.isShown && it.width > 0 }
                        if (panes.size == 2) twoPanes = true
                    }
                    if (twoPanes && findByText("离线试课", exact = false) != null) break
                    Thread.sleep(200)
                }
                assertTrue("Offline practice lesson must open directly from standalone 雨课堂", twoPanes)
                saveFullWindowShot("shot_b_standalone_rain_open")

                logMetric("STANDALONE_RAIN", "directDialog=true offlinePracticeOpened=true decoupledFromDualPicker=true")
            }
        } finally {
            storage.save(storage.load().filterNot { PRACTICE_TAG in it.tags && it.id !in existingPracticeIds })
        }
    }

    // ============================================================================================
    // TEST 4: No 「摘到主本」 anywhere in 双开 + Screenshot (c)
    // ============================================================================================
    @Test fun test4DualViewHasNoExcerptToMain() {
        val main = sampleNotebook("UxDualMain")
        val side = sampleNotebook("UxDualSide")
        withNotebook(main, extraBooks = listOf(side)) { scenario ->
            tapText("双开", exact = true, settleMs = 500L)
            waitForTag("study-desk-picker", 8_000)
            tapText(side.title, exact = true, settleMs = 800L)

            scenario.onActivity { act ->
                val panes = collectCanvases(act.window.decorView).filter { it.isShown && it.width > 0 }
                assertEquals("双开 must display 2 visible canvases", 2, panes.size)
            }

            // Assert 「摘到主本」 does NOT exist anywhere in UI tree
            assertNull("「摘到主本」 must NOT exist in 双开 pane", findByText("摘到主本", exact = false))
            assertNull("English equivalent must NOT exist in 双开 pane", findByText("Excerpt to main", exact = false))

            // Open secondary pane overflow menu and confirm it is absent there too
            tapText("•••", exact = true, settleMs = 400L)
            assertNull("「摘到主本」 must NOT exist in 双开 overflow menu", findByText("摘到主本", exact = false))
            assertNotNull("Other dual-pane actions (关闭副页) must remain intact", findByText("关闭副页", exact = true))

            // Screenshot (c): 双开 open with secondary pane toolbar & menu showing NO 「摘到主本」
            saveFullWindowShot("shot_c_dual_no_excerpt")

            logMetric("DUAL_NO_EXCERPT", "twoPanes=true excerptToMainAbsent=true menuAbsent=true")
        }
    }

    // ============================================================================================
    // TEST 5: Arbitrary-rectangle screen capture -> paste InkImage -> undo/redo -> persist reopen
    // ============================================================================================
    @Test fun test5ArbitraryRectScreenCapturePasteUndoRedoAndPersist() {
        val book = sampleNotebook("UxScreenCapturePersist")
        val storage = NotebookStorage(ctx)
        var capturedPath: String? = null
        try {
            withNotebook(book, keepSavedOnExit = true) { scenario ->
                var beforeImages = 0
                scenario.onActivity { act -> beforeImages = activeCanvas(act).images.size }

                // 1. Tap 「截屏」 in top bar
                tapTag("action-screen-capture", settleMs = 600L)
                waitForTag("screen-capture-overlay", 10_000)
                val canvasNode = waitForTag("screen-capture-canvas", 8_000)
                val canvasBounds = Rect().also { canvasNode.getBoundsInScreen(it) }

                // 2. Drag an arbitrary non-square rectangle on the capture overlay
                val x0 = canvasBounds.left + canvasBounds.width() * 0.16f
                val y0 = canvasBounds.top + canvasBounds.height() * 0.22f
                val x1 = canvasBounds.left + canvasBounds.width() * 0.58f
                val y1 = canvasBounds.top + canvasBounds.height() * 0.56f
                injectUiDrag(x0, y0, x1, y1, steps = 20, stepDelayMs = 16L)

                // Wait for confirm button ("贴到笔记")
                val confirmNode = waitForTag("screen-capture-confirm", 8_000)
                assertTrue("Confirm button must be enabled after dragging rectangle", confirmNode.isEnabled)

                // Screenshot (d): arbitrary-rectangle capture overlay with dimmed scrim & handles
                saveFullWindowShot("shot_d_capture_overlay")

                // 3. Confirm "贴到笔记"
                clickNode(confirmNode, settleMs = 700L)
                waitForTagGone("screen-capture-overlay", 10_000)

                // 4. Verify new InkImage on current page & PNG file on disk
                var pasted: InkImage? = null
                scenario.onActivity { act ->
                    val imgs = activeCanvas(act).images
                    assertEquals("Confirming capture must add 1 InkImage", beforeImages + 1, imgs.size)
                    pasted = imgs.last()
                }
                val img = requireNotNull(pasted)
                val file = File(img.path).let { if (it.isAbsolute) it else File(ctx.filesDir, img.path) }
                capturedPath = file.absolutePath
                assertTrue("Saved capture PNG must exist: ${file.absolutePath}", file.isFile && file.length() > 200)
                val decoded = BitmapFactory.decodeFile(file.absolutePath)
                assertNotNull("Saved capture PNG must decode cleanly", decoded)
                assertTrue("Cropped bitmap dimensions must be substantial (${decoded.width}x${decoded.height})", decoded.width > 120 && decoded.height > 80)
                decoded.recycle()
                assertTrue("Pasted InkImage must be inside visible page bounds: $img", img.x >= 0f && img.y >= 0f && img.width > 0.05f && img.height > 0.05f)

                // Screenshot (e): cropped image pasted cleanly onto note
                saveFullWindowShot("shot_e_pasted_image")

                // 5. Verify Undo & Redo
                tapUndo()
                scenario.onActivity { act ->
                    assertEquals("Undo must remove the pasted capture InkImage", beforeImages, activeCanvas(act).images.size)
                }
                tapRedo()
                scenario.onActivity { act ->
                    assertEquals("Redo must restore the pasted capture InkImage", beforeImages + 1, activeCanvas(act).images.size)
                }
                Thread.sleep(600) // allow async save to flush
            }

            // 6. Reopen app & notebook -> verify persistence across close/reopen
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                clickNode(waitForTag("notebook-${book.id}", 20_000))
                waitForTag("editor-pen-bar", 12_000)
                Thread.sleep(600)
                scenario.onActivity { act ->
                    val imgs = activeCanvas(act).images
                    assertEquals("Pasted capture InkImage must persist after reopen", 1, imgs.size)
                    val persistedPath = imgs.single().path
                    val file = File(persistedPath).let { if (it.isAbsolute) it else File(ctx.filesDir, persistedPath) }
                    assertTrue("Persisted PNG must still exist after reopen", file.isFile && file.length() > 200)
                }
            }
            logMetric("SCREEN_CAPTURE", "overlayShown=true pasted=true undoRedo=true persistedReopen=true file=$capturedPath")
        } finally {
            storage.save(storage.load().filterNot { it.id == book.id })
            capturedPath?.let { File(it).delete() }
        }
    }

    // ============================================================================================
    // TEST 6 (v1.0.81): PDF page 2/6 at 84% Scroll crop legibility + NeedsReview force-solve & no orphan 清除
    // ============================================================================================
    @Test fun test6PdfPageRegionCropLegibleAndNeedsReviewCleanForceSolve() {
        val pdfFile = File.createTempFile("ux-pdf-q8-", ".pdf", ctx.cacheDir)
        var importedPages: List<NotebookPage> = emptyList()
        try {
            val doc = android.graphics.pdf.PdfDocument()
            try {
                for (pgNum in 1..6) {
                    val pg = doc.startPage(android.graphics.pdf.PdfDocument.PageInfo.Builder(900, 1270, pgNum).create())
                    pg.canvas.drawColor(Color.WHITE)
                    val titlePaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { textSize = 36f; color = Color.BLACK }
                    val bodyPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { textSize = 28f; color = Color.BLACK }
                    pg.canvas.drawText("联考-24秋期末试题  第 $pgNum 页", 60f, 90f, titlePaint)
                    if (pgNum == 2) {
                        pg.canvas.drawText("8. y = y(x) 连续，且自变量在点 x 处取增量 Δx 时相应的函数增量 Δy 满足", 60f, 540f, bodyPaint)
                        pg.canvas.drawText("Δy = xy²Δx + x²yΔxΔy + o(Δx)，则 dy|_{x=1} = ______.", 60f, 588f, bodyPaint)
                    } else {
                        pg.canvas.drawText("第 $pgNum 页占位题目", 60f, 360f, bodyPaint)
                    }
                    doc.finishPage(pg)
                }
                pdfFile.outputStream().use { doc.writeTo(it) }
            } finally { doc.close() }

            val imported = NotebookFiles(ctx).importPdfPages(android.net.Uri.fromFile(pdfFile))
            importedPages = imported.pages
            assertEquals(6, importedPages.size)
            val page2 = importedPages[1]
            // Tight box around Question 8 on page 2 (~0.05..0.93 x 0.40..0.48)
            val q8Area = InkRect(0.05f, 0.40f, 0.93f, 0.48f)
            val shape = imported.pageAspect.takeIf { it > 0.1f } ?: 1.41f
            val bmp = renderCoachRegionBitmap(page2, q8Area, shape, ctx.filesDir, withRuler = false)
            assertNotNull("renderCoachRegionBitmap on PDF InkImage page 2 must return a Bitmap", bmp)
            bmp!!
            try {
                assertTrue("Rendered Question 8 strip must be crisp (>= 1000px wide, >= 140px tall), got ${bmp.width}x${bmp.height}",
                    bmp.width >= 1000 && bmp.height >= 140)
                var darkPixels = 0
                for (y in 0 until bmp.height step 2) {
                    for (x in 0 until bmp.width step 2) {
                        val c = bmp.getPixel(x, y)
                        if (Color.red(c) < 120 && Color.green(c) < 120 && Color.blue(c) < 120) darkPixels++
                    }
                }
                logMetric("PDF_Q8_CROP", "size=${bmp.width}x${bmp.height} darkSamplePixels=$darkPixels")
                assertTrue("Rendered Question 8 PDF crop must NOT be blank (darkPixels=$darkPixels)", darkPixels > 400)
            } finally {
                bmp.recycle()
            }

            // Also verify NeedsReview banner has NO orphan 清除 pill above it AND has working 直接作答 (forceSolve)
            var callCount = 0
            var sawForceSolvePrompt = false
            InkCoachHooks.tutorTransportFactory = {
                CoachTransport { system, input, _ ->
                    callCount++
                    if (callCount == 1) {
                        """{"status":"needs_review","reason":"context"}"""
                    } else {
                        if ("严禁返回" in system && "\"forceSolve\":true" in input.replace(" ", "")) {
                            sawForceSolvePrompt = true
                        }
                        """{"stem":"8. Δy = xy²Δx + x²yΔxΔy + o(Δx)，求 dy|_{x=1}","title":"微分定义直接求解","steps":[{"title":"两边同除以 Δx 并令 Δx→0","content":"dy/dx = xy²"},{"title":"代入 x = 1","content":"dy|_{x=1} = y(1)² dx"}],"finalAnswer":"dy|_{x=1} = y(1)² dx","keyPoints":["连续函数 Δy→0"]}"""
                    }
                }
            }
            val pdfBook = Notebook(
                title = "UxPdfQ8Verify",
                updatedAt = System.currentTimeMillis() + 650_000,
                pages = importedPages,
                pageAspect = shape,
                lastViewedPageId = page2.id,
            )
            withNotebook(pdfBook, layout = "Scroll", fingerDrawing = false, freePan = false) { scenario ->
                scenario.onActivity { act -> activeCanvas(act).setZoom(0.84f) }
                Thread.sleep(300)
                tapTag("study-coach-toggle", settleMs = 450L)
                waitForTag("ink-coach-capsule", 8_000)
                tapTag("coach-solve-btn", settleMs = 600L)
                waitForTag("coach-needs-review-strip", 10_000)

                // Verify NO orphan 清除 context strip above coach-needs-review-strip
                assertNull("Orphan coach-context-strip must NOT render when only NeedsReview is active", findByTag("coach-context-strip"))
                assertNull("Orphan coach-clear-btn must NOT render when only NeedsReview is active", findByTag("coach-clear-btn"))

                // Verify 直接作答 button exists and forces a solution
                val forceBtn = waitForTag("coach-review-force-solve-btn", 6_000)
                clickNode(forceBtn, settleMs = 700L)
                waitForTag("coach-solve-card", 10_000)
                assertTrue("forceSolve retry must pass forceSolve prompt directive", sawForceSolvePrompt)
                assertEquals("Should have made exactly 2 requests (initial + forceSolve)", 2, callCount)
                logMetric("PDF_Q8_NEEDS_REVIEW", "orphanClearAbsent=true forceSolveWorked=true calls=$callCount")
            }
        } finally {
            pdfFile.delete()
            importedPages.flatMap { it.images }.forEach { File(it.path).delete() }
        }
    }
}
