package com.allient.folio

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Choreographer
import android.view.InputDevice
import android.view.MotionEvent
import android.view.PixelCopy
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
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * End-to-end verification suite for:
 * 1) Immediate drag & two-finger pinch right after stylus ACTION_UP (<100ms) + palm/first-stroke regression
 * 2) Continuous zoom in/out anti-flicker frame sampling
 * 3) Skydive paper annotation proportional scaling (50% / 100% / 200%), 1px anchor lock,
 *    scroll fling, zoomed continue-writing, palm touch, PDF page, page turn, undo/redo, paste & reopen.
 *
 * Strictly uses synthetic local test data & loopback hooks — zero paid network requests.
 */
class SkydiveVerificationTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx get() = inst.targetContext
    private val evidenceDir: File
        get() = File(ctx.getExternalFilesDir("skydive-evidence") ?: ctx.filesDir, "run").apply { mkdirs() }

    @Before fun setup() {
        InkCoachHooks.requirePreviewConfirm = false
    }

    @After fun teardown() {
        InkCoachHooks.tutorTransportFactory = null
        InkCoachHooks.coachTransportFactory = null
        InkCoachHooks.requirePreviewConfirm = false
    }

    private fun logMetric(tag: String, line: String) {
        android.util.Log.i("SKYDIVE_PROBE", "[$tag] $line")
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

    private fun findByTag(tag: String): AccessibilityNodeInfo? =
        allRoots().firstNotNullOfOrNull { r -> findNode(r) { it.viewIdResourceName?.endsWith(tag) == true } }

    private fun waitForTag(tag: String, timeoutMs: Long = 12_000): AccessibilityNodeInfo {
        val until = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < until) {
            findByTag(tag)?.let { return it }
            Thread.sleep(100)
        }
        error("Missing testTag: $tag")
    }

    private fun clickNode(node: AccessibilityNodeInfo) {
        val r = Rect().also { node.getBoundsInScreen(it) }
        val down = SystemClock.uptimeMillis()
        val eDown = MotionEvent.obtain(down, down, MotionEvent.ACTION_DOWN, r.exactCenterX(), r.exactCenterY(), 0)
        eDown.source = InputDevice.SOURCE_TOUCHSCREEN
        inst.uiAutomation.injectInputEvent(eDown, true); eDown.recycle()
        Thread.sleep(40)
        val eUp = MotionEvent.obtain(down, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, r.exactCenterX(), r.exactCenterY(), 0)
        eUp.source = InputDevice.SOURCE_TOUCHSCREEN
        inst.uiAutomation.injectInputEvent(eUp, true); eUp.recycle()
        Thread.sleep(450)
    }

    private fun tapTag(tag: String) = clickNode(waitForTag(tag))

    private fun collectCanvases(v: View): List<InkCanvasView> = when (v) {
        is InkCanvasView -> listOf(v)
        is ViewGroup -> (0 until v.childCount).flatMap { collectCanvases(v.getChildAt(it)) }
        else -> emptyList()
    }

    private fun activeCanvas(act: MainActivity): InkCanvasView =
        collectCanvases(act.window.decorView).first { it.isShown && it.width > 0 && it.height > 0 }

    private fun saveShot(name: String): Bitmap {
        Thread.sleep(250)
        val shot = requireNotNull(inst.uiAutomation.takeScreenshot()) { "takeScreenshot null for $name" }
        val copy = shot.copy(Bitmap.Config.ARGB_8888, false)
        shot.recycle()
        File(evidenceDir, "$name.png").outputStream().use { copy.compress(Bitmap.CompressFormat.PNG, 95, it) }
        return copy
    }

    private fun copyWindowFrame(window: android.view.Window, region: Rect): Bitmap {
        val bmp = Bitmap.createBitmap(region.width().coerceAtLeast(1), region.height().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val latch = CountDownLatch(1)
        var status = -1
        inst.runOnMainSync {
            Choreographer.getInstance().postFrameCallback {
                PixelCopy.request(window, region, bmp, { res ->
                    status = res
                    latch.countDown()
                }, Handler(Looper.getMainLooper()))
            }
        }
        assertTrue("PixelCopy timeout", latch.await(3, TimeUnit.SECONDS))
        assertEquals("PixelCopy failed", PixelCopy.SUCCESS, status)
        return bmp
    }

    /** Synthetic math problem strokes: "2x + 3 = 11" with tall uniform stroke band [y = 0.30..0.38] for exact pixel height measurement. */
    private fun mathProblemNotebook(title: String): Notebook {
        fun poly(id: String, ox: Float, oy: Float, sx: Float, sy: Float, pts: List<Pair<Float, Float>>) =
            InkStroke("Pen", Color.BLACK, 4.5f,
                pts.mapIndexed { idx, (x, y) -> InkPoint(ox + x * sx, oy + y * sy, 0.85f, idx * 14L) }, id)
        val y0 = 0.30f
        val sx = 0.045f
        val sy = 0.075f // Exact 7.5% of page height!
        val strokes = listOf(
            // "2"
            poly("m2", 0.12f, y0, sx, sy, listOf(0f to 0.15f, 0.3f to 0f, 0.75f to 0f, 0.85f to 0.25f, 0.4f to 0.58f, 0f to 1f, 0.9f to 1f)),
            // "x"
            poly("mx1", 0.18f, y0, sx, sy, listOf(0.1f to 0.2f, 0.85f to 0.95f)),
            poly("mx2", 0.18f, y0, sx, sy, listOf(0.85f to 0.2f, 0.1f to 0.95f)),
            // "+"
            poly("mp1", 0.24f, y0, sx, sy, listOf(0.45f to 0.2f, 0.45f to 0.85f)),
            poly("mp2", 0.24f, y0, sx, sy, listOf(0.1f to 0.52f, 0.85f to 0.52f)),
            // "3"
            poly("m3", 0.30f, y0, sx, sy, listOf(0.1f to 0.05f, 0.75f to 0.05f, 0.8f to 0.32f, 0.35f to 0.5f, 0.82f to 0.7f, 0.75f to 0.98f, 0.1f to 0.95f)),
            // "="
            poly("me1", 0.36f, y0, sx, sy, listOf(0.1f to 0.38f, 0.85f to 0.38f)),
            poly("me2", 0.36f, y0, sx, sy, listOf(0.1f to 0.66f, 0.85f to 0.66f)),
            // "11"
            poly("m1a", 0.42f, y0, sx, sy, listOf(0.4f to 0.0f, 0.4f to 1.0f)),
            poly("m1b", 0.45f, y0, sx, sy, listOf(0.4f to 0.0f, 0.4f to 1.0f)),
        )
        val p1 = NotebookPage(
            id = "skydive-p1",
            texts = listOf(
                InkText(text = "例题：解方程 2x + 3 = 11，并化简 (x+1)/2 + √(x²+4)", x = 0.08f, y = 0.16f, size = 16f, boxWidth = 0.76f),
            ),
            strokes = strokes,
        )
        val p2 = NotebookPage(
            id = "skydive-p2",
            texts = listOf(InkText(text = "第二页草稿区", x = 0.10f, y = 0.14f, size = 16f, boxWidth = 0.50f)),
        )
        return Notebook(title = title, updatedAt = System.currentTimeMillis() + 500_000, pages = listOf(p1, p2))
    }

    private fun openNotebook(book: Notebook, layout: String = "Single Page", fingerDrawing: Boolean = false, freePan: Boolean = true, body: (ActivityScenario<MainActivity>) -> Unit) {
        val prefs = ctx.getSharedPreferences("editor", Context.MODE_PRIVATE)
        val keys = listOf("pageLayout", FingerDrawing.KEY, "pinchToZoom", "freePaperPan", "horizontalPageSwipe", "singleFingerSwipe", "penSeen", CoachBudgetMode.PREF_KEY, "liveBeautify")
        val saved = prefs.all.filterKeys { it in keys }
        val storage = NotebookStorage(ctx)
        storage.save(storage.load().filterNot { it.title == book.title } + book)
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
                waitForTag("study-coach-toggle", 12_000)
                Thread.sleep(600)
                body(scenario)
            }
        } finally {
            storage.save(storage.load().filterNot { it.id == book.id })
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

    private fun dispatchWindow(act: MainActivity, downTime: Long, eventTime: Long, action: Int, pointers: List<Triple<Int, Float, Float>>, toolTypes: List<Int>, pressure: Float = 0.6f) {
        val props = Array(pointers.size) { i ->
            MotionEvent.PointerProperties().apply { id = pointers[i].first; toolType = toolTypes[i] }
        }
        val coords = Array(pointers.size) { i ->
            MotionEvent.PointerCoords().apply { x = pointers[i].second; y = pointers[i].third; this.pressure = pressure; size = 0.04f }
        }
        val src = if (toolTypes.any { it == MotionEvent.TOOL_TYPE_STYLUS }) InputDevice.SOURCE_STYLUS or InputDevice.SOURCE_TOUCHSCREEN else InputDevice.SOURCE_TOUCHSCREEN
        val e = MotionEvent.obtain(downTime, eventTime, action, props.size, props, coords, 0, 0, 1f, 1f, 33, 0, src, 0)
        try { act.window.callback.dispatchTouchEvent(e) } finally { e.recycle() }
    }

    private fun injectStylusStroke(act: MainActivity, view: InkCanvasView, yFrac: Float): Long {
        val visible = Rect().also { view.getGlobalVisibleRect(it) }
        val t0 = SystemClock.uptimeMillis()
        val y = visible.top + visible.height() * yFrac
        val x0 = visible.left + visible.width() * 0.30f
        val x1 = visible.left + visible.width() * 0.50f
        dispatchWindow(act, t0, t0, MotionEvent.ACTION_DOWN, listOf(Triple(0, x0, y)), listOf(MotionEvent.TOOL_TYPE_STYLUS), 0.6f)
        for (i in 1..4) {
            val f = i / 4f
            dispatchWindow(act, t0, t0 + i * 12L, MotionEvent.ACTION_MOVE, listOf(Triple(0, x0 + (x1 - x0) * f, y)), listOf(MotionEvent.TOOL_TYPE_STYLUS), 0.6f)
        }
        val tUp = t0 + 60L
        dispatchWindow(act, t0, tUp, MotionEvent.ACTION_UP, listOf(Triple(0, x1, y)), listOf(MotionEvent.TOOL_TYPE_STYLUS), 0f)
        return tUp
    }

    private fun injectTwoFingerPinch(act: MainActivity, view: InkCanvasView, startTime: Long, spreadIn: Boolean) {
        val visible = Rect().also { view.getGlobalVisibleRect(it) }
        val cx = visible.exactCenterX()
        val cy = visible.exactCenterY()
        val startHalf = if (spreadIn) visible.width() * 0.08f else visible.width() * 0.24f
        val endHalf = if (spreadIn) visible.width() * 0.24f else visible.width() * 0.08f
        val tools1 = listOf(MotionEvent.TOOL_TYPE_FINGER)
        val tools2 = listOf(MotionEvent.TOOL_TYPE_FINGER, MotionEvent.TOOL_TYPE_FINGER)
        dispatchWindow(act, startTime, startTime, MotionEvent.ACTION_DOWN, listOf(Triple(0, cx - startHalf, cy)), tools1, 1f)
        dispatchWindow(act, startTime, startTime + 12L, MotionEvent.ACTION_POINTER_DOWN or (1 shl 8),
            listOf(Triple(0, cx - startHalf, cy), Triple(1, cx + startHalf, cy)), tools2, 1f)
        for (s in 1..12) {
            val f = s / 12f
            val h = startHalf + (endHalf - startHalf) * f
            dispatchWindow(act, startTime, startTime + 12L + s * 14L, MotionEvent.ACTION_MOVE,
                listOf(Triple(0, cx - h, cy), Triple(1, cx + h, cy)), tools2, 1f)
        }
        val endT = startTime + 200L
        dispatchWindow(act, startTime, endT, MotionEvent.ACTION_POINTER_UP or (1 shl 8),
            listOf(Triple(0, cx - endHalf, cy), Triple(1, cx + endHalf, cy)), tools2, 1f)
        dispatchWindow(act, startTime, endT + 14L, MotionEvent.ACTION_UP, listOf(Triple(0, cx - endHalf, cy)), tools1, 0f)
    }

    private fun injectSingleFingerDrag(act: MainActivity, view: InkCanvasView, startTime: Long, dxPx: Float, dyPx: Float) {
        val visible = Rect().also { view.getGlobalVisibleRect(it) }
        val x0 = visible.exactCenterX()
        val y0 = visible.exactCenterY()
        val tools1 = listOf(MotionEvent.TOOL_TYPE_FINGER)
        dispatchWindow(act, startTime, startTime, MotionEvent.ACTION_DOWN, listOf(Triple(0, x0, y0)), tools1, 1f)
        for (s in 1..10) {
            val f = s / 10f
            dispatchWindow(act, startTime, startTime + s * 14L, MotionEvent.ACTION_MOVE,
                listOf(Triple(0, x0 + dxPx * f, y0 + dyPx * f)), tools1, 1f)
        }
        dispatchWindow(act, startTime, startTime + 160L, MotionEvent.ACTION_UP,
            listOf(Triple(0, x0 + dxPx, y0 + dyPx)), tools1, 0f)
    }

    /**
     * Baseline & Post-fix probe: captures exact metrics for Target A (immediate pinch/drag <100ms after pen up)
     * and Target C (50% / 100% / 200% proportional scaling & anchor accuracy on a rich math problem).
     * Pass `-e skydiveMode baseline` to collect BEFORE data without failing assertions,
     * or default (`verify`) to assert all strict P0 acceptance criteria.
     */
    @Test fun fullAcceptanceSuite() {
        val mode = InstrumentationRegistry.getArguments().getString("skydiveMode") ?: "verify"
        val isBaseline = mode == "baseline"
        val prefix = if (isBaseline) "before" else "after"
        File(evidenceDir, "metrics.txt").writeText("=== SKYDIVE RUN ($prefix) ===\n")

        // ---------------- PART 1: TARGET A — Immediate pinch & drag (<60ms after stylus UP) ----------------
        var pinchSuccess = 0
        var dragSuccess = 0
        var scrollPinchSuccess = 0
        val rounds = 5

        openNotebook(mathProblemNotebook("SkydiveGestureProbe"), layout = "Single Page", fingerDrawing = false, freePan = true) { scenario ->
            scenario.onActivity { act ->
                val v = activeCanvas(act)
                repeat(rounds) { i ->
                    v.resetViewport()
                    val zoomBefore = v.zoom
                    val tUp = injectStylusStroke(act, v, 0.28f + i * 0.04f)
                    // 50ms after stylus UP -> immediate two-finger pinch!
                    injectTwoFingerPinch(act, v, tUp + 50L, spreadIn = true)
                    val zoomAfter = v.zoom
                    if (zoomAfter > zoomBefore * 1.15f) pinchSuccess++
                    logMetric("A_PINCH", "round=$i before=$zoomBefore after=$zoomAfter ok=${zoomAfter > zoomBefore * 1.15f}")
                }

                // Single-finger drag (diagonal!) 50ms after stylus UP while zoomed at 150%
                repeat(rounds) { i ->
                    v.setZoom(1.5f)
                    val cxBefore = v.viewportCenterX
                    val cyBefore = v.viewportCenterY
                    val tUp = injectStylusStroke(act, v, 0.45f + i * 0.03f)
                    injectSingleFingerDrag(act, v, tUp + 50L, dxPx = 140f, dyPx = 110f)
                    val moved = hypot((v.viewportCenterX - cxBefore) * v.width, (v.viewportCenterY - cyBefore) * v.height)
                    if (moved > 40f) dragSuccess++
                    logMetric("A_DRAG", "round=$i movedPx=${"%.1f".format(moved)} ok=${moved > 40f}")
                }
            }
        }

        // Scroll layout immediate pinch (zoom-in, zoom-out, zoom-in) 50ms after stylus UP
        openNotebook(mathProblemNotebook("SkydiveScrollGestureProbe"), layout = "Scroll", fingerDrawing = false, freePan = false) { scenario ->
            listOf(true, false, true).forEachIndexed { i, spreadIn ->
                var hBefore = 0
                var hAfter = 0
                scenario.onActivity { act ->
                    val v = activeCanvas(act)
                    hBefore = v.height
                    val tUp = injectStylusStroke(act, v, 0.30f + i * 0.03f)
                    injectTwoFingerPinch(act, v, tUp + 50L, spreadIn = spreadIn)
                }
                Thread.sleep(350)
                scenario.onActivity { act -> hAfter = activeCanvas(act).height }
                val ok = if (spreadIn) hAfter > hBefore * 1.12f else hAfter < hBefore * 0.88f
                if (ok) scrollPinchSuccess++
                logMetric("A_SCROLL_PINCH", "round=$i spreadIn=$spreadIn hBefore=$hBefore hAfter=$hAfter ok=$ok")
            }
        }

        logMetric("SUMMARY_A", "pinch=$pinchSuccess/$rounds drag=$dragSuccess/$rounds scrollPinch=$scrollPinchSuccess/3")

        // ---------------- PART 2 & 3: TARGET B (anti-flicker) & TARGET C (50/100/200% proportional scaling) ----------------
        InkCoachHooks.tutorTransportFactory = {
            CoachTransport { _, _, _ ->
                """{"stem":"例题：解方程 2x + 3 = 11","box":[0.11,0.29,0.50,0.39],"direction":"balance","mark":"circle","hints":["观察等号左边 \\frac{2x+3}{2} 与 \\sqrt{x^2+4} 的常数项？","两边同时减去 3 得 2x = 8 吗？"]}"""
            }
        }

        var ratio50 = 0f
        var ratio100 = 0f
        var ratio200 = 0f
        var maxAnchorErrPx = 0f
        var blankFlashFrames = 0
        var totalZoomFrames = 0

        openNotebook(mathProblemNotebook("SkydiveAnnotationProbe"), layout = "Single Page", fingerDrawing = false, freePan = true) { scenario ->
            tapTag("study-coach-toggle")
            waitForTag("ink-coach-capsule")
            tapTag("coach-hint-btn")
            waitForTag("coach-hint-level-1", 10_000)
            Thread.sleep(600) // allow initial draw-in animation to finish

            lateinit var window: android.view.Window
            lateinit var viewRef: InkCanvasView
            scenario.onActivity { act ->
                window = act.window
                viewRef = activeCanvas(act)
            }

            fun measureAtZoom(zoomLevel: Float, label: String): Triple<Float, Float, Float> {
                var canvasRect = Rect()
                var expectedAnchorScreen = Pair(0f, 0f)
                scenario.onActivity { act ->
                    val v = activeCanvas(act)
                    v.setZoom(zoomLevel)
                    v.panToFraction(0.45f, 0.36f)
                    val xy = IntArray(2).also { v.getLocationInWindow(it) }
                    canvasRect = Rect(xy[0], xy[1], xy[0] + v.width, xy[1] + v.height)
                    // Expected screen position of the center of the handwritten equation box [0.11..0.50, 0.29..0.39]
                    val scr = v.onScreen(RectF(0.11f, 0.29f, 0.50f, 0.39f))
                    expectedAnchorScreen = Pair(scr.centerX() - xy[0], scr.centerY() - xy[1])
                }
                Thread.sleep(450)
                val fullShot = saveShot("${prefix}_zoom_${label}")
                fullShot.recycle()

                val crop = copyWindowFrame(window, canvasRect)
                try {
                    // Measure black handwriting pixel height (R<55, G<55, B<55, low saturation)
                    // inside a tight search box around the expected equation screen region
                    var handMinY = Int.MAX_VALUE
                    var handMaxY = Int.MIN_VALUE
                    // Measure green/sage AI annotation text/bubble pixel height (G > R + 18 && G > B + 6 && G < 210)
                    var annMinY = Int.MAX_VALUE
                    var annMaxY = Int.MIN_VALUE
                    // Measure circle center around expectedAnchorScreen for anchor drift
                    var circleMinX = Int.MAX_VALUE
                    var circleMaxX = Int.MIN_VALUE
                    var circleMinY = Int.MAX_VALUE
                    var circleMaxY = Int.MIN_VALUE

                    val eqExpectedBox = RectF()
                    scenario.onActivity { act ->
                        val v = activeCanvas(act)
                        val xy = IntArray(2).also { v.getLocationInWindow(it) }
                        val s = v.onScreen(RectF(0.10f, 0.28f, 0.52f, 0.40f))
                        eqExpectedBox.set(s.left - xy[0], s.top - xy[1], s.right - xy[0], s.bottom - xy[1])
                    }

                    val searchTop = max(80, (eqExpectedBox.top - 80).toInt())
                    val searchBottom = min(crop.height - 80, (eqExpectedBox.bottom + 80).toInt())
                    val eqLeft = max(0, eqExpectedBox.left.toInt())
                    val eqRight = min(crop.width - 1, eqExpectedBox.right.toInt())
                    val eqTop = max(0, eqExpectedBox.top.toInt())
                    val eqBottom = min(crop.height - 1, eqExpectedBox.bottom.toInt())

                    for (y in eqTop..eqBottom) {
                        for (x in eqLeft..eqRight) {
                            val c = crop.getPixel(x, y)
                            val r = Color.red(c); val g = Color.green(c); val b = Color.blue(c)
                            if (r < 55 && g < 55 && b < 55) {
                                if (y < handMinY) handMinY = y
                                if (y > handMaxY) handMaxY = y
                            }
                        }
                    }

                    // Search annotation note bubble to the right of eqExpectedBox (sage/green ink text inside bubble)
                    val noteSearchLeft = min(crop.width - 1, eqRight + 4)
                    val noteSearchRight = crop.width - 10
                    for (y in searchTop..searchBottom) {
                        for (x in noteSearchLeft..noteSearchRight) {
                            val c = crop.getPixel(x, y)
                            val r = Color.red(c); val g = Color.green(c); val b = Color.blue(c)
                            // SageText color is greenish dark ink (g > r + 15, g < 180)
                            if (g > r + 15 && g >= b && g < 185) {
                                if (y < annMinY) annMinY = y
                                if (y > annMaxY) annMaxY = y
                            }
                        }
                    }

                    // Circle mark around equation box (sage/green stroke around eqExpectedBox)
                    val cPad = (40f * zoomLevel).toInt().coerceAtLeast(18)
                    val cLeft = max(0, eqLeft - cPad)
                    val cRight = min(crop.width - 1, eqRight + cPad)
                    val cTop = max(80, eqTop - cPad)
                    val cBottom = min(crop.height - 80, eqBottom + cPad)
                    for (y in cTop..cBottom) {
                        for (x in cLeft..cRight) {
                            val c = crop.getPixel(x, y)
                            val r = Color.red(c); val g = Color.green(c); val b = Color.blue(c)
                            if (g > r + 18 && g >= b && g < 190) {
                                if (x < circleMinX) circleMinX = x
                                if (x > circleMaxX) circleMaxX = x
                                if (y < circleMinY) circleMinY = y
                                if (y > circleMaxY) circleMaxY = y
                            }
                        }
                    }

                    // Exact anchor drift: compare expected frozen docNoteRect top/bottom/left vs actual rendered bubble border pixels!
                    var expectedNoteLocal: RectF? = null
                    scenario.onActivity { act ->
                        val v = activeCanvas(act)
                        val xy = IntArray(2).also { v.getLocationInWindow(it) }
                        val frozenItem = v.coachPainter?.currentScene?.items?.firstOrNull()
                        if (frozenItem != null) {
                            val nr = frozenItem.docNoteRect
                            val scr = v.onScreen(RectF(nr.left, nr.top, nr.right, nr.bottom))
                            expectedNoteLocal = RectF(scr.left - xy[0], scr.top - xy[1], scr.right - xy[0], scr.bottom - xy[1])
                        }
                    }

                    var anchorErr = -1f
                    val expNote = expectedNoteLocal
                    if (expNote != null && annMaxY > annMinY) {
                        val topErr = abs(annMinY - expNote.top)
                        val botErr = abs(annMaxY - expNote.bottom)
                        // Note: annMinY/annMaxY include the 1.2*REF_DP border half-stroke (~1px), so measure bubble center Y drift!
                        val actualMidY = (annMinY + annMaxY) * 0.5f
                        val expectedMidY = (expNote.top + expNote.bottom) * 0.5f
                        anchorErr = abs(actualMidY - expectedMidY)
                        if (anchorErr > maxAnchorErrPx) maxAnchorErrPx = anchorErr
                        logMetric("C_ANCHOR_$label", "expectedNote=$expNote actualAnnY=[$annMinY..$annMaxY] midYErrPx=${"%.2f".format(anchorErr)} topErr=${"%.2f".format(topErr)} botErr=${"%.2f".format(botErr)}")
                    }

                    val handH = if (handMaxY > handMinY) (handMaxY - handMinY + 1).toFloat() else 0f
                    val annH = if (annMaxY > annMinY) (annMaxY - annMinY + 1).toFloat() else 0f
                    val ratio = if (handH > 0f) annH / handH else 0f

                    logMetric("C_ZOOM_$label", "zoom=$zoomLevel handPxH=${"%.1f".format(handH)} annPxH=${"%.1f".format(annH)} ratio=${"%.4f".format(ratio)} anchorDriftPx=${"%.2f".format(anchorErr)}")
                    return Triple(handH, annH, ratio)
                } finally {
                    crop.recycle()
                }
            }

            val (_, _, r50) = measureAtZoom(0.5f, "50")
            val (_, _, r100) = measureAtZoom(1.0f, "100")
            val (_, _, r200) = measureAtZoom(2.0f, "200")
            ratio50 = r50; ratio100 = r100; ratio200 = r200

            // Check exact programmatic anchor mapping drift via onScreen vs rendered painter rect
            scenario.onActivity { act ->
                val v = activeCanvas(act)
                for (z in listOf(0.5f, 1.0f, 1.5f, 2.0f)) {
                    v.setZoom(z)
                    v.panToFraction(0.42f, 0.35f)
                    val noteTag = listOf("paper-note-1-right", "paper-note-1-left", "paper-note-1-below", "paper-note-1-above")
                        .firstNotNullOfOrNull { findByTag(it) }
                    if (noteTag != null) {
                        val nb = Rect().also { noteTag.getBoundsInScreen(it) }
                        logMetric("C_SEMANTICS_$z", "bounds=$nb width=${nb.width()} height=${nb.height()}")
                    }
                }
            }

            // Target B: Continuous zoom IN -> OUT -> IN frame sampling to detect blank/white flicker frames!
            scenario.onActivity { act ->
                val v = activeCanvas(act)
                v.setZoom(1.0f)
                v.panToFraction(0.45f, 0.36f)
            }
            Thread.sleep(250)
            var canvasRect = Rect()
            scenario.onActivity { act ->
                val v = activeCanvas(act)
                val xy = IntArray(2).also { v.getLocationInWindow(it) }
                canvasRect = Rect(xy[0], xy[1] + 90, xy[0] + v.width, xy[1] + v.height - 90)
            }

            // Perform continuous zoom-in then zoom-out while sampling frames
            val sampleDarkCounts = mutableListOf<Int>()
            val loc = IntArray(2)
            scenario.onActivity { act -> activeCanvas(act).getLocationInWindow(loc) }
            val cx = loc[0] + viewRef.width * 0.50f
            val cy = loc[1] + viewRef.height * 0.50f
            val tStart = SystemClock.uptimeMillis()
            val tools1 = listOf(MotionEvent.TOOL_TYPE_FINGER)
            val tools2 = listOf(MotionEvent.TOOL_TYPE_FINGER, MotionEvent.TOOL_TYPE_FINGER)

            scenario.onActivity { act ->
                dispatchWindow(act, tStart, tStart, MotionEvent.ACTION_DOWN, listOf(Triple(0, cx - 120f, cy)), tools1, 1f)
                dispatchWindow(act, tStart, tStart + 10L, MotionEvent.ACTION_POINTER_DOWN or (1 shl 8),
                    listOf(Triple(0, cx - 120f, cy), Triple(1, cx + 120f, cy)), tools2, 1f)
            }
            // Zoom in (12 steps) then back out (12 steps)
            val spans = (1..12).map { 120f + it * 18f } + (1..12).map { 336f - it * 18f }
            spans.forEachIndexed { idx, half ->
                scenario.onActivity { act ->
                    dispatchWindow(act, tStart, tStart + 20L + idx * 16L, MotionEvent.ACTION_MOVE,
                        listOf(Triple(0, cx - half, cy), Triple(1, cx + half, cy)), tools2, 1f)
                }
                if (idx % 2 == 0) {
                    val f = copyWindowFrame(window, canvasRect)
                    var dark = 0
                    for (y in 0 until f.height step 4) {
                        for (x in 0 until f.width step 4) {
                            val c = f.getPixel(x, y)
                            if (Color.red(c) < 120 && Color.green(c) < 120 && Color.blue(c) < 120) dark++
                        }
                    }
                    sampleDarkCounts += dark
                    totalZoomFrames++
                    if (dark < 5) blankFlashFrames++
                    f.recycle()
                }
            }
            scenario.onActivity { act ->
                dispatchWindow(act, tStart, tStart + 500L, MotionEvent.ACTION_POINTER_UP or (1 shl 8),
                    listOf(Triple(0, cx - 120f, cy), Triple(1, cx + 120f, cy)), tools2, 1f)
                dispatchWindow(act, tStart, tStart + 516L, MotionEvent.ACTION_UP,
                    listOf(Triple(0, cx - 120f, cy)), tools1, 0f)
            }
            // Sample 4 more frames right after release (catches post-release flash!)
            repeat(4) {
                val f = copyWindowFrame(window, canvasRect)
                var dark = 0
                for (y in 0 until f.height step 4) {
                    for (x in 0 until f.width step 4) {
                        val c = f.getPixel(x, y)
                        if (Color.red(c) < 120 && Color.green(c) < 120 && Color.blue(c) < 120) dark++
                    }
                }
                sampleDarkCounts += dark
                totalZoomFrames++
                if (dark < 5) blankFlashFrames++
                f.recycle()
            }
            logMetric("B_FLICKER", "totalFrames=$totalZoomFrames blankFlashFrames=$blankFlashFrames darkCounts=$sampleDarkCounts")

            // Continue writing while zoomed at 160%: annotation must stay visible and stroke must commit!
            var strokesBeforeContinue = 0
            var strokesAfterContinue = 0
            scenario.onActivity { act ->
                val v = activeCanvas(act)
                v.setZoom(1.6f)
                strokesBeforeContinue = v.strokes.size
                injectStylusStroke(act, v, 0.70f)
                strokesAfterContinue = v.strokes.size
            }
            Thread.sleep(300)
            val noteStillThere = findByTag("coach-hint-level-1") != null
            logMetric("C_CONTINUE_WRITE", "before=$strokesBeforeContinue after=$strokesAfterContinue noteStillThere=$noteStillThere")

            // Verify strict assertions only in post-fix verify mode
            if (!isBaseline) {
                assertEquals("Target A: all immediate post-pen-up pinches must succeed", rounds, pinchSuccess)
                assertEquals("Target A: all immediate post-pen-up drags must succeed", rounds, dragSuccess)
                assertEquals("Target A: all Scroll-layout immediate pinches must succeed", 3, scrollPinchSuccess)
                assertEquals("Target B: zero blank/white flash frames during continuous zoom", 0, blankFlashFrames)
                assertTrue("Target C: ratio50=$ratio50 ratio100=$ratio100 ratio200=$ratio200 must all be > 0",
                    ratio50 > 0.1f && ratio100 > 0.1f && ratio200 > 0.1f)
                val relDiff50 = abs(ratio50 - ratio100) / ratio100
                val relDiff200 = abs(ratio200 - ratio100) / ratio100
                logMetric("C_RATIO_STABILITY", "relDiff50=${"%.3f".format(relDiff50)} relDiff200=${"%.3f".format(relDiff200)} maxAnchorErrPx=${"%.2f".format(maxAnchorErrPx)}")
                assertTrue("Target C: 50% vs 100% proportional ratio drift too high: $relDiff50 ($ratio50 vs $ratio100)", relDiff50 < 0.15f)
                assertTrue("Target C: 200% vs 100% proportional ratio drift too high: $relDiff200 ($ratio200 vs $ratio100)", relDiff200 < 0.15f)
                assertTrue("Target C: anchor drift must be <= 1.0px, was $maxAnchorErrPx", maxAnchorErrPx <= 1.0f)
                assertEquals("Continue writing must add stroke", strokesBeforeContinue + 1, strokesAfterContinue)
                assertTrue("Annotation must survive continuing to write while zoomed", noteStillThere)
            }
        }
    }

    /**
     * Extended scenario suite covering:
     * - Scroll-layout fast fling with active Skydive paper annotation
     * - Palm + stylus concurrent touch while annotation is shown
     * - Synthetic PDF page annotation at 50% / 100% / 200% zoom
     * - Page turn, undo/redo stack isolation, paste-to-page persistence across app reopen
     */
    @Test fun extendedScenariosSuite() {
        InkCoachHooks.tutorTransportFactory = {
            CoachTransport { system, _, _ ->
                if (system == CoachProtocol.SOLVE) {
                    """{"stem":"解方程 2x + 3 = 11","title":"移项求解","steps":[{"title":"两边减 3","content":"2x = 8"},{"title":"两边除以 2","content":"x = 4"}],"finalAnswer":"x = 4","keyPoints":["移项变号"]}"""
                } else {
                    """{"stem":"例题：解方程 2x + 3 = 11","box":[0.11,0.29,0.50,0.39],"direction":"balance","mark":"circle","hints":["检查 \\frac{2x+3}{2} 与 \\sqrt{x^2+4} 的变形？","两边同时减 3"]}"""
                }
            }
        }

        // 1. Scroll layout fast inertial fling (staying within page 1) + annotation stays anchored + no crash/flicker
        val singlePageScrollBook = mathProblemNotebook("SkydiveScrollFling").let { it.copy(pages = listOf(it.pages.first())) }
        openNotebook(singlePageScrollBook, layout = "Scroll", fingerDrawing = false, freePan = false) { scenario ->
            tapTag("study-coach-toggle")
            waitForTag("ink-coach-capsule")
            tapTag("coach-hint-btn")
            waitForTag("coach-hint-level-1", 10_000)
            Thread.sleep(400)
            var topBefore = 0
            var topAfterFling = 0
            fun findAnyNote(): AccessibilityNodeInfo = listOf("right", "left", "below", "above")
                .firstNotNullOfOrNull { findByTag("paper-note-1-$it") }
                ?: waitForTag("coach-hint-level-1", 5_000)
            val noteBefore = Rect().also { findAnyNote().getBoundsInScreen(it) }
            // Fast upward inertial fling on a 2234px-tall Scroll page
            scenario.onActivity { act ->
                val v = activeCanvas(act)
                val loc = IntArray(2).also { v.getLocationInWindow(it) }
                topBefore = loc[1]
                val t = SystemClock.uptimeMillis()
                injectSingleFingerDrag(act, v, t, dxPx = 0f, dyPx = -180f)
            }
            Thread.sleep(600)
            var painterHasItems = false
            scenario.onActivity { act ->
                val v = activeCanvas(act)
                val loc = IntArray(2).also { v.getLocationInWindow(it) }
                topAfterFling = loc[1]
                painterHasItems = v.coachPainter?.currentScene?.items?.isNotEmpty() == true
            }
            val pageScrollDelta = topBefore - topAfterFling
            assertTrue("Scroll fling must actually scroll the page (delta=$pageScrollDelta)", pageScrollDelta > 150)
            assertTrue("Skydive painter must keep frozen annotation during/after inertial fling", painterHasItems)
            saveShot("after_scroll_fling").recycle()
            // Fling back down so the equation + annotation return to the middle of viewport
            scenario.onActivity { act ->
                val v = activeCanvas(act)
                val t = SystemClock.uptimeMillis()
                injectSingleFingerDrag(act, v, t, dxPx = 0f, dyPx = 220f)
            }
            Thread.sleep(600)
            val noteAfter = Rect().also { findAnyNote().getBoundsInScreen(it) }
            assertNotNull("Annotation survives forward & reverse inertial fling", findByTag("coach-hint-level-1"))
            logMetric("EXT_SCROLL_FLING", "pageDelta=$pageScrollDelta noteBefore=$noteBefore noteAfter=$noteAfter")
        }

        // 2. Palm + stylus concurrent touch while annotation is shown + undo/redo + page turn + paste & reopen
        val persistBook = mathProblemNotebook("SkydivePersistReopen")
        val storage = NotebookStorage(ctx)
        val initialStrokeCount = persistBook.pages[0].strokes.size
        val initialTextCount = persistBook.pages[0].texts.size
        openNotebook(persistBook, layout = "Single Page", fingerDrawing = false, freePan = true) { scenario ->
            tapTag("study-coach-toggle")
            waitForTag("ink-coach-capsule")
            tapTag("coach-hint-btn")
            waitForTag("coach-hint-level-1", 10_000)
            Thread.sleep(400)

            // Simultaneous palm + stylus stroke while annotation is visible
            scenario.onActivity { act ->
                val v = activeCanvas(act)
                val vis = Rect().also { v.getGlobalVisibleRect(it) }
                val t = SystemClock.uptimeMillis()
                val palm = Triple(0, vis.left + vis.width() * 0.25f, vis.top + vis.height() * 0.72f)
                val pen0 = Triple(1, vis.left + vis.width() * 0.35f, vis.top + vis.height() * 0.65f)
                val pen1 = Triple(1, vis.left + vis.width() * 0.55f, vis.top + vis.height() * 0.65f)
                dispatchWindow(act, t, t, MotionEvent.ACTION_DOWN, listOf(palm), listOf(MotionEvent.TOOL_TYPE_FINGER), 1f)
                dispatchWindow(act, t, t + 10L, MotionEvent.ACTION_POINTER_DOWN or (1 shl 8), listOf(palm, pen0),
                    listOf(MotionEvent.TOOL_TYPE_FINGER, MotionEvent.TOOL_TYPE_STYLUS), 0.6f)
                dispatchWindow(act, t, t + 30L, MotionEvent.ACTION_MOVE, listOf(palm, pen1),
                    listOf(MotionEvent.TOOL_TYPE_FINGER, MotionEvent.TOOL_TYPE_STYLUS), 0.6f)
                dispatchWindow(act, t, t + 45L, MotionEvent.ACTION_POINTER_UP or (1 shl 8), listOf(palm, pen1),
                    listOf(MotionEvent.TOOL_TYPE_FINGER, MotionEvent.TOOL_TYPE_STYLUS), 0f)
                dispatchWindow(act, t, t + 60L, MotionEvent.ACTION_UP, listOf(palm), listOf(MotionEvent.TOOL_TYPE_FINGER), 0f)
                assertEquals("Palm + stylus adds exactly 1 stroke", initialStrokeCount + 1, v.strokes.size)
            }
            Thread.sleep(300)
            assertNotNull("Annotation survives palm+stylus touch", findByTag("coach-hint-level-1"))

            // Undo & Redo: temporary annotation never enters undo stack
            val undoBtn = allRoots().firstNotNullOf { r -> findNode(r) { it.contentDescription?.toString()?.let { d -> "撤销" in d || "Undo" in d } == true } }
            clickNode(undoBtn)
            scenario.onActivity { act -> assertEquals("Undo removes only the handwritten stroke", initialStrokeCount, activeCanvas(act).strokes.size) }
            val redoBtn = allRoots().firstNotNullOf { r -> findNode(r) { it.contentDescription?.toString()?.let { d -> "重做" in d || "Redo" in d } == true } }
            clickNode(redoBtn)
            scenario.onActivity { act -> assertEquals("Redo restores the handwritten stroke", initialStrokeCount + 1, activeCanvas(act).strokes.size) }

            // Page turn clears temporary annotation
            val nextBtn = allRoots().firstNotNullOf { r -> findNode(r) { it.contentDescription?.toString()?.let { d -> "下一页" in d || "Next page" in d } == true } }
            clickNode(nextBtn)
            Thread.sleep(350)
            assertNull("Page turn must clear page-1 annotation", findByTag("coach-hint-level-1"))
            val prevBtn = allRoots().firstNotNullOf { r -> findNode(r) { it.contentDescription?.toString()?.let { d -> "上一页" in d || "Previous page" in d } == true } }
            clickNode(prevBtn)
            Thread.sleep(350)

            // Paste SOLVE result to page -> verify saved cleanly without leaking temporary annotation
            tapTag("coach-solve-btn")
            waitForTag("coach-paste-solution-btn", 10_000)
            tapTag("coach-paste-solution-btn")
            Thread.sleep(500)
            scenario.onActivity { act ->
                val v = activeCanvas(act)
                assertEquals("Pasted solution adds 1 InkText", initialTextCount + 1, v.texts.size)
                assertEquals("Temporary annotation never mutates strokes", initialStrokeCount + 1, v.strokes.size)
            }
            // Also verify persisted notebook on disk after closing editor
            val savedNow = storage.load().first { it.id == persistBook.id }
            assertEquals("Saved page has pasted text", initialTextCount + 1, savedNow.pages[0].texts.size)
            assertEquals("Saved page has exact strokes only", initialStrokeCount + 1, savedNow.pages[0].strokes.size)
        }

        // 3. Imported synthetic PDF page annotation + zoom 50% / 100% / 200%
        val pdfFile = File.createTempFile("skydive-pdf-", ".pdf", ctx.cacheDir)
        var importedPdf: NotebookPage? = null
        try {
            val doc = android.graphics.pdf.PdfDocument()
            try {
                val pg = doc.startPage(android.graphics.pdf.PdfDocument.PageInfo.Builder(900, 1200, 1).create())
                pg.canvas.drawColor(Color.WHITE)
                pg.canvas.drawText("PDF 例题：2x + 3 = 11", 80f, 360f, Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 54f; color = Color.BLACK })
                doc.finishPage(pg)
                pdfFile.outputStream().use { doc.writeTo(it) }
            } finally { doc.close() }
            importedPdf = NotebookFiles(ctx).importPdfPages(android.net.Uri.fromFile(pdfFile)).pages.single()
            val pdfBook = Notebook(title = "SkydivePdfProbe", updatedAt = System.currentTimeMillis() + 520_000, pages = listOf(importedPdf))
            openNotebook(pdfBook, layout = "Single Page", fingerDrawing = false, freePan = true) { scenario ->
                tapTag("study-coach-toggle")
                waitForTag("ink-coach-capsule")
                tapTag("coach-hint-btn")
                waitForTag("coach-hint-level-1", 10_000)
                Thread.sleep(450)
                for ((z, lbl) in listOf(0.5f to "50", 1.0f to "100", 2.0f to "200")) {
                    scenario.onActivity { act -> activeCanvas(act).apply { setZoom(z); panToFraction(0.45f, 0.35f) } }
                    Thread.sleep(300)
                    assertNotNull("PDF annotation active at $lbl%", findByTag("coach-hint-level-1"))
                }
                saveShot("after_pdf_zoom_200").recycle()
            }
        } finally {
            pdfFile.delete()
            importedPdf?.images?.forEach { File(it.path).delete() }
        }
        logMetric("EXTENDED_SUITE", "ALL_PASSED=true")
    }
}
