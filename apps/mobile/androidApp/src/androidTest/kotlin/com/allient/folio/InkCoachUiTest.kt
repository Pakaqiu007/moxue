package com.allient.folio

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * End-to-end emulator UI tests for the 5-mode 1:1 Region AI Ink Coach:
 * SOLVE (paste to page + undo), HINT (4-level local expansion + zoom/pan + dense side sheet),
 * VISUAL (local pure-Kotlin diagram render + insert image to page + undo),
 * NEXT_STEP (anchored next-step bubble + edit invalidation),
 * CHECK (in-place red highlight frame + firstError vs dependent + NeedsReview + archive + StudyCoach loop).
 */
class InkCoachUiTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx get() = inst.targetContext

    @org.junit.Before fun enablePreviewForUiTests() {
        InkCoachHooks.requirePreviewConfirm = true
    }

    @After fun cleanupHooks() {
        InkCoachHooks.tutorTransportFactory = null
        InkCoachHooks.coachTransportFactory = null
        InkCoachHooks.requirePreviewConfirm = false
        CoachPracticeShelf.clear()
    }

    private fun allRoots(): List<AccessibilityNodeInfo> {
        if (android.os.Build.VERSION.SDK_INT >= 33) inst.uiAutomation.clearCache()
        val list = mutableListOf<AccessibilityNodeInfo>()
        inst.uiAutomation.rootInActiveWindow?.let { list += it }
        inst.uiAutomation.windows?.forEach { w -> w.root?.let { if (it !in list) list += it } }
        return list
    }

    private fun findNode(
        root: AccessibilityNodeInfo?,
        predicate: (AccessibilityNodeInfo) -> Boolean,
    ): AccessibilityNodeInfo? {
        if (root == null) return null
        if (predicate(root)) return root
        for (i in 0 until root.childCount) {
            findNode(root.getChild(i), predicate)?.let { return it }
        }
        return null
    }

    private fun findByTag(tag: String): AccessibilityNodeInfo? =
        allRoots().firstNotNullOfOrNull { root -> findNode(root) { it.viewIdResourceName?.endsWith(tag) == true } }

    private fun findByTextContains(text: String): AccessibilityNodeInfo? =
        allRoots().firstNotNullOfOrNull { root -> findNode(root) { it.text?.toString()?.contains(text) == true } }

    private fun findByExactText(text: String): AccessibilityNodeInfo? =
        allRoots().firstNotNullOfOrNull { root -> findNode(root) { it.text?.toString() == text } }

    private fun waitForTag(tag: String, timeoutMs: Long = 10_000): AccessibilityNodeInfo {
        val until = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < until) {
            findByTag(tag)?.let { return it }
            Thread.sleep(120)
        }
        error("Missing testTag: $tag")
    }

    private fun waitForText(text: String, timeoutMs: Long = 10_000): AccessibilityNodeInfo {
        val until = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < until) {
            findByTextContains(text)?.let { return it }
            Thread.sleep(120)
        }
        error("Missing text: $text")
    }

    private fun clickNode(node: AccessibilityNodeInfo, label: String = "") {
        val r = Rect().also { node.getBoundsInScreen(it) }
        if (r.width() > 0 && r.height() > 0) {
            val down = SystemClock.uptimeMillis()
            val eDown = MotionEvent.obtain(down, down, MotionEvent.ACTION_DOWN, r.exactCenterX(), r.exactCenterY(), 0)
            eDown.source = InputDevice.SOURCE_TOUCHSCREEN
            inst.uiAutomation.injectInputEvent(eDown, true)
            eDown.recycle()
            Thread.sleep(45)
            val up = SystemClock.uptimeMillis()
            val eUp = MotionEvent.obtain(down, up, MotionEvent.ACTION_UP, r.exactCenterX(), r.exactCenterY(), 0)
            eUp.source = InputDevice.SOURCE_TOUCHSCREEN
            inst.uiAutomation.injectInputEvent(eUp, true)
            eUp.recycle()
            Thread.sleep(550)
            return
        }
        var cur: AccessibilityNodeInfo? = node
        while (cur != null) {
            if (cur.isClickable && cur.isEnabled && cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                Thread.sleep(550)
                return
            }
            cur = cur.parent
        }
    }

    private fun openFixture(book: Notebook) {
        assertTrue("Synthetic notebook must be saved before launch", NotebookStorage(ctx).load().any { it.id == book.id })
        clickNode(waitForTag("notebook-${book.id}", 20_000))
        waitForTag("study-coach-toggle")
    }

    private fun tapTag(tag: String) = clickNode(waitForTag(tag), tag)
    private fun tapText(text: String) = clickNode(findByExactText(text) ?: waitForText(text), text)

    private fun confirmPreviewSend() {
        waitForTag("coach-preview-image")
        assertNull("Legacy strip-numbered preview must be gone", findByTextContains("手写步骤编号图"))
        val until = SystemClock.elapsedRealtime() + 10_000
        while (SystemClock.elapsedRealtime() < until) {
            val btn = findByTag("coach-confirm-send") ?: findByExactText("确认发送")
            if (btn != null && btn.isEnabled) {
                Thread.sleep(150)
                clickNode(btn, "coach-confirm-send")
                return
            }
            Thread.sleep(120)
        }
        error("Missing enabled confirm button: coach-confirm-send")
    }

    private fun tapUndo() {
        val undoNode = allRoots().firstNotNullOfOrNull { root ->
            findNode(root) {
                val cd = it.contentDescription?.toString().orEmpty()
                cd.contains("撤销") || cd.contains("Undo")
            }
        }
        assertNotNull("Undo button must exist in editor top bar", undoNode)
        clickNode(undoNode!!, "undo")
        Thread.sleep(350)
    }

    private fun captureEvidence(name: String) {
        Thread.sleep(350)
        val bmp = inst.uiAutomation.takeScreenshot() ?: return
        try {
            val dir = ctx.getExternalFilesDir("evidence") ?: return
            dir.mkdirs()
            File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 92, it) }
        } finally {
            bmp.recycle()
        }
    }

    private fun collectCanvases(v: View): List<InkCanvasView> = when (v) {
        is InkCanvasView -> listOf(v)
        is ViewGroup -> (0 until v.childCount).flatMap { collectCanvases(v.getChildAt(it)) }
        else -> emptyList()
    }

    private fun findWebView(v: View): android.webkit.WebView? = when (v) {
        is android.webkit.WebView -> v
        is ViewGroup -> (0 until v.childCount).firstNotNullOfOrNull { findWebView(v.getChildAt(it)) }
        else -> null
    }

    private fun drawStylusStroke(view: InkCanvasView, startXFrac: Float, yFrac: Float, endXFrac: Float) {
        val t = SystemClock.uptimeMillis()
        val props = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_STYLUS }
        for (i in 0..8) {
            val f = i / 8f
            val coords = MotionEvent.PointerCoords().apply {
                x = view.width * (startXFrac + (endXFrac - startXFrac) * f)
                y = view.height * (yFrac + 0.01f * f)
                pressure = 0.65f
            }
            val a = when (i) {
                0 -> MotionEvent.ACTION_DOWN
                8 -> MotionEvent.ACTION_UP
                else -> MotionEvent.ACTION_MOVE
            }
            val e = MotionEvent.obtain(t, t + 12L * i, a, 1, arrayOf(props), arrayOf(coords), 0, 0, 1f, 1f, 33, 0, InputDevice.SOURCE_STYLUS, 0)
            view.dispatchTouchEvent(e)
            e.recycle()
        }
        view.flushInput()
    }

    private fun leftPositionedNotebook(title: String): Notebook {
        val strokes = listOf(
            InkStroke("Pen", Color.BLACK, 3f, listOf(InkPoint(.10f, .24f, 1f), InkPoint(.38f, .25f, 1f, 90)), "l1"),
            InkStroke("Pen", Color.BLACK, 3f, listOf(InkPoint(.10f, .37f, 1f), InkPoint(.36f, .38f, 1f, 90)), "l2"),
            InkStroke("Pen", Color.BLACK, 3f, listOf(InkPoint(.10f, .50f, 1f), InkPoint(.34f, .51f, 1f, 90)), "l3"),
        )
        val p1 = NotebookPage(
            id = "coach-left-p1",
            texts = listOf(InkText(text = "解方程 2x + 3 = 11", x = .08f, y = .10f, boxWidth = .55f)),
            strokes = strokes,
        )
        val p2 = NotebookPage(
            id = "coach-left-p2",
            texts = listOf(InkText(text = "第二页草稿", x = .10f, y = .10f, boxWidth = .50f)),
        )
        return Notebook(title = title, updatedAt = System.currentTimeMillis() + 200_000, pages = listOf(p1, p2))
    }

    private fun rightPositionedNotebook(title: String): Notebook {
        val strokes = listOf(
            InkStroke("Pen", Color.BLACK, 3f, listOf(InkPoint(.62f, .26f, 1f), InkPoint(.90f, .27f, 1f, 90)), "r1"),
            InkStroke("Pen", Color.BLACK, 3f, listOf(InkPoint(.62f, .40f, 1f), InkPoint(.90f, .41f, 1f, 90)), "r2"),
            InkStroke("Pen", Color.BLACK, 3f, listOf(InkPoint(.62f, .54f, 1f), InkPoint(.88f, .55f, 1f, 90)), "r3"),
        )
        val p1 = NotebookPage(
            id = "coach-right-p1",
            texts = listOf(InkText(text = "化简 -(2x - 5) + 3x", x = .52f, y = .11f, boxWidth = .42f)),
            strokes = strokes,
        )
        val p2 = NotebookPage(
            id = "coach-right-p2",
            texts = listOf(InkText(text = "第二页空白", x = .10f, y = .10f, boxWidth = .50f)),
        )
        return Notebook(title = title, updatedAt = System.currentTimeMillis() + 210_000, pages = listOf(p1, p2))
    }

    /** Synthetic readable handwritten vector strokes ("2x + 3 = 11") for real on-device offline CourseOcr testing. */
    private fun readableEquationStrokes(): List<InkStroke> {
        fun poly(id: String, ox: Float, oy: Float, s: Float, pts: List<Pair<Float, Float>>) =
            InkStroke(
                "Pen",
                Color.BLACK,
                4.2f,
                pts.mapIndexed { idx, (x, y) -> InkPoint(ox + x * s, oy + y * s, 1f, idx * 15L) },
                id,
            )
        val y0 = 0.28f
        val s = 0.055f
        val out = mutableListOf<InkStroke>()
        out += poly("g2", 0.14f, y0, s, listOf(0f to 0.2f, 0.25f to 0f, 0.7f to 0f, 0.85f to 0.25f, 0.5f to 0.55f, 0f to 1f, 0.9f to 1f))
        out += poly("gx1", 0.22f, y0, s, listOf(0.1f to 0.25f, 0.8f to 0.95f))
        out += poly("gx2", 0.22f, y0, s, listOf(0.8f to 0.25f, 0.1f to 0.95f))
        out += poly("gp1", 0.31f, y0, s, listOf(0.45f to 0.2f, 0.45f to 0.85f))
        out += poly("gp2", 0.31f, y0, s, listOf(0.1f to 0.52f, 0.8f to 0.52f))
        out += poly("g3", 0.40f, y0, s, listOf(0.1f to 0.1f, 0.75f to 0.05f, 0.8f to 0.32f, 0.35f to 0.5f, 0.82f to 0.68f, 0.75f to 0.98f, 0.1f to 0.95f))
        out += poly("ge1", 0.49f, y0, s, listOf(0.1f to 0.4f, 0.85f to 0.4f))
        out += poly("ge2", 0.49f, y0, s, listOf(0.1f to 0.68f, 0.85f to 0.68f))
        out += poly("g1a", 0.58f, y0, s, listOf(0.4f to 0.05f, 0.4f to 1f))
        out += poly("g1b", 0.63f, y0, s, listOf(0.4f to 0.05f, 0.4f to 1f))
        return out
    }

    @Test fun solveMode1to1PreviewAndPasteToPageWithUndo() {
        val calls = AtomicInteger(0)
        InkCoachHooks.tutorTransportFactory = {
            CoachTransport { system, _, jpeg ->
                calls.incrementAndGet()
                assertEquals(CoachProtocol.SOLVE, system)
                assertTrue("1:1 region JPEG must be sent", jpeg?.startsWith("data:image/jpeg;base64,") == true)
                """{"stem":"求函数 y = x^2 - 4x + 3 的顶点坐标","title":"配方法求顶点","steps":[{"title":"提取常数并配方","content":"y = (x - 2)^2 - 1"},{"title":"读取顶点","content":"当 x = 2 时取得最小值 -1"}],"finalAnswer":"顶点坐标为 (2, -1)","keyPoints":["配方补一次项系数一半的平方"]}"""
            }
        }
        val prefs = ctx.getSharedPreferences("editor", Context.MODE_PRIVATE)
        val oldLayout = prefs.getString("pageLayout", null)
        val oldBudget = prefs.getString(CoachBudgetMode.PREF_KEY, null)
        val storage = NotebookStorage(ctx)
        // Question-only page (ZERO strokes!) verifies 1:1 region SOLVE works on printed/typed problems
        val p1 = NotebookPage(
            id = "coach-solve-p1",
            texts = listOf(InkText(text = "求函数 y = x^2 - 4x + 3 的顶点坐标", x = .08f, y = .10f, boxWidth = .65f)),
        )
        val book = Notebook(title = "CoachSolveMode", updatedAt = System.currentTimeMillis() + 240_000, pages = listOf(p1))
        storage.save(storage.load() + book)
        prefs.edit().putString("pageLayout", "Single Page").putString(CoachBudgetMode.PREF_KEY, CoachBudgetMode.StepCoach.key).commit()
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                openFixture(book)
                Thread.sleep(600)
                tapTag("study-coach-toggle")
                waitForTag("ink-coach-capsule")

                // Tap 直接解答 -> 1:1 preview dialog -> confirm
                tapTag("coach-solve-btn")
                waitForTag("coach-preview-image")
                captureEvidence("coach_1to1_preview_solve")
                confirmPreviewSend()

                // Formatted answer card appears with one-tap 「贴到页面」
                waitForTag("coach-solve-card")
                waitForText("顶点坐标为 (2, -1)")
                assertEquals(1, calls.get())
                captureEvidence("coach_solve_card")

                var beforeTexts = 0
                scenario.onActivity { act ->
                    beforeTexts = collectCanvases(act.window.decorView).first { it.isShown && it.width > 0 }.texts.size
                }
                tapTag("coach-paste-solution-btn")
                Thread.sleep(450)
                scenario.onActivity { act ->
                    val texts = collectCanvases(act.window.decorView).first { it.isShown && it.width > 0 }.texts
                    assertEquals("Pasting solution must insert an editable InkText via applyPage", beforeTexts + 1, texts.size)
                    val pasted = texts.last()
                    assertTrue(pasted.text.contains("顶点坐标为 (2, -1)"))
                    assertTrue("Pasted solution must land visibly below question (not off-screen bottom): y=${pasted.y}", pasted.y < 0.40f)
                }
                captureEvidence("coach_solve_pasted")

                // Undo cleanly removes the pasted answer block
                tapUndo()
                scenario.onActivity { act ->
                    val texts = collectCanvases(act.window.decorView).first { it.isShown && it.width > 0 }.texts
                    assertEquals("Undo must remove the pasted solution InkText cleanly", beforeTexts, texts.size)
                }
            }
        } finally {
            storage.save(storage.load().filterNot { it.id == book.id })
            prefs.edit().apply {
                if (oldLayout == null) remove("pageLayout") else putString("pageLayout", oldLayout)
                if (oldBudget == null) remove(CoachBudgetMode.PREF_KEY) else putString(CoachBudgetMode.PREF_KEY, oldBudget)
            }.commit()
        }
    }

    @Test fun visualMode1to1PreviewAndInsertDiagramToPageWithUndo() {
        val calls = AtomicInteger(0)
        InkCoachHooks.tutorTransportFactory = {
            CoachTransport { system, _, _ ->
                calls.incrementAndGet()
                assertEquals(CoachProtocol.VISUAL, system)
                """{"stem":"画出抛物线 y = x^2 - 2x","title":"二次函数示意图","caption":"顶点 (1, -1)，开口向上","xRange":[-2,4],"yRange":[-2,5],"equalAspect":true,"showAxes":true,"showGrid":true,"elements":[{"type":"curve","expr":"x^2-2*x","color":"blue","label":"y=x^2-2x"},{"type":"point","x":1,"y":-1,"label":"V(1,-1)","color":"red"}]}"""
            }
        }
        val prefs = ctx.getSharedPreferences("editor", Context.MODE_PRIVATE)
        val oldLayout = prefs.getString("pageLayout", null)
        val storage = NotebookStorage(ctx)
        val p1 = NotebookPage(
            id = "coach-visual-p1",
            texts = listOf(InkText(text = "画出抛物线 y = x^2 - 2x 并标出顶点", x = .08f, y = .08f, boxWidth = .65f)),
        )
        val book = Notebook(title = "CoachVisualMode", updatedAt = System.currentTimeMillis() + 250_000, pages = listOf(p1))
        storage.save(storage.load() + book)
        prefs.edit().putString("pageLayout", "Single Page").commit()
        var insertedFile: File? = null
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                openFixture(book)
                Thread.sleep(600)
                tapTag("study-coach-toggle")
                tapTag("coach-visual-btn")
                confirmPreviewSend()

                waitForTag("coach-visual-card")
                waitForTag("coach-visual-bitmap")
                waitForText("二次函数示意图")
                assertEquals(1, calls.get())
                captureEvidence("coach_visual_card")

                var beforeImages = 0
                scenario.onActivity { act ->
                    beforeImages = collectCanvases(act.window.decorView).first { it.isShown && it.width > 0 }.images.size
                }
                tapTag("coach-insert-diagram-btn")
                Thread.sleep(700)
                scenario.onActivity { act ->
                    val images = collectCanvases(act.window.decorView).first { it.isShown && it.width > 0 }.images
                    assertEquals("Insert diagram must add an InkImage via applyPage", beforeImages + 1, images.size)
                    val inserted = images.last()
                    assertTrue("Inserted diagram must land visibly below question (not off-screen bottom): y=${inserted.y}", inserted.y < 0.40f)
                    val path = inserted.path
                    val file = File(path).let { if (it.isAbsolute) it else File(ctx.filesDir, path) }
                    insertedFile = file
                    assertTrue("Saved diagram PNG must exist under app storage: ${file.absolutePath}", file.isFile && file.length() > 100)
                }
                captureEvidence("coach_visual_inserted")

                tapUndo()
                scenario.onActivity { act ->
                    val images = collectCanvases(act.window.decorView).first { it.isShown && it.width > 0 }.images
                    assertEquals("Undo must remove the inserted diagram image cleanly", beforeImages, images.size)
                }
            }
        } finally {
            insertedFile?.delete()
            storage.save(storage.load().filterNot { it.id == book.id })
            prefs.edit().apply {
                if (oldLayout == null) remove("pageLayout") else putString("pageLayout", oldLayout)
            }.commit()
        }
    }

    @Test fun progressiveFourLevelHintsZoomPanTrackingAndNextStepWithEditInvalidation() {
        val calls = AtomicInteger(0)
        InkCoachHooks.tutorTransportFactory = {
            CoachTransport { system, _, _ ->
                calls.incrementAndGet()
                when (system) {
                    CoachProtocol.REGION_HINT -> """{"stem":"解方程 2x + 3 = 11","box":[0.08,0.22,0.40,0.32],"direction":"balance","mark":"circle","hints":["观察等号左边的常数项是什么？","两边同时减去哪个数能消去常数项？","移项后等号右边应该怎样整理？","2x + 3 − □ = 11 − □"]}"""
                    CoachProtocol.NEXT_STEP -> """{"stem":"解方程 2x + 3 = 11","box":[0.08,0.48,0.38,0.58],"direction":"balance","mark":"arrow","hints":["观察等式两边的系数，接下来该如何整理？","核对等式两边同时除以系数后的变化"]}"""
                    else -> error("unexpected mode: $system")
                }
            }
        }
        val prefs = ctx.getSharedPreferences("editor", Context.MODE_PRIVATE)
        val oldLayout = prefs.getString("pageLayout", null)
        val oldBudget = prefs.getString(CoachBudgetMode.PREF_KEY, null)
        val storage = NotebookStorage(ctx)
        val book = leftPositionedNotebook("CoachFourLevelHints")
        storage.save(storage.load() + book)
        prefs.edit().putString("pageLayout", "Single Page").putString(CoachBudgetMode.PREF_KEY, CoachBudgetMode.StepCoach.key).commit()
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                openFixture(book)
                Thread.sleep(600)
                tapTag("study-coach-toggle")
                waitForTag("ink-coach-capsule")

                // 1. HINT -> 4 progressive local levels with ZERO extra network calls
                tapTag("coach-hint-btn")
                confirmPreviewSend()

                waitForTag("coach-hint-level-1")
                assertNull("Level 2 must not exist before expansion", findByTag("coach-hint-level-2"))
                assertEquals(1, calls.get())

                tapTag("coach-hint-next-level")
                waitForTag("coach-hint-level-2")
                assertNull("Level 3 must not exist yet", findByTag("coach-hint-level-3"))

                tapTag("coach-hint-next-level")
                waitForTag("coach-hint-level-3")
                assertNull("Level 4 must not exist yet", findByTag("coach-hint-level-4"))

                tapTag("coach-hint-next-level")
                waitForTag("coach-hint-level-4")
                assertNull("Next-level button hides after reaching level 4", findByTag("coach-hint-next-level"))
                assertEquals("4-level expansion must send ZERO extra requests", 1, calls.get())

                val beforeNote = listOf("paper-note-1-right", "paper-note-1-left", "paper-note-1-below", "paper-note-1-above")
                    .firstNotNullOfOrNull { findByTag(it) } ?: waitForTag("paper-note-1-right")
                val rectBeforeZoom = Rect().also { beforeNote.getBoundsInScreen(it) }
                captureEvidence("coach_hint_4level_before_zoom")

                // Zoom & pan -> hint tracks viewport accurately & preserves level 4
                var viewBounds = Rect()
                scenario.onActivity { act ->
                    val v = collectCanvases(act.window.decorView).first { it.isShown && it.width > 0 }
                    v.setZoom(0.95f)
                    v.panToFraction(0.32f, 0.28f)
                    val xy = IntArray(2)
                    v.getLocationOnScreen(xy)
                    viewBounds = Rect(xy[0], xy[1], xy[0] + v.width, xy[1] + v.height)
                }
                Thread.sleep(500)
                captureEvidence("coach_hint_4level_after_zoom")
                waitForTag("coach-hint-level-4")
                assertEquals(1, calls.get())
                val afterNote = listOf(
                    "paper-note-1-right", "paper-note-1-left", "paper-note-1-below", "paper-note-1-above",
                ).firstNotNullOfOrNull { findByTag(it) }
                assertNotNull("Zoomed 4-level hint must stay anchored on canvas or fallback sheet", afterNote ?: findByTag("coach-hint-fallback-sheet"))
                if (afterNote != null) {
                    val rectAfterZoom = Rect().also { afterNote.getBoundsInScreen(it) }
                    assertTrue("Zoomed note must stay inside view", rectAfterZoom.left >= viewBounds.left && rectAfterZoom.right <= viewBounds.right)
                    assertTrue("Zoom/pan must move note with canvas", rectBeforeZoom != rectAfterZoom)
                }

                // New stylus stroke keeps HINT visible so student can read while writing, and advances revision for NEXT_STEP
                scenario.onActivity { act ->
                    val v = collectCanvases(act.window.decorView).first { it.isShown && it.width > 0 }
                    v.resetViewport()
                }
                Thread.sleep(300)
                scenario.onActivity { act ->
                    val v = collectCanvases(act.window.decorView).first { it.isShown && it.width > 0 }
                    drawStylusStroke(v, .12f, .64f, .44f)
                }
                Thread.sleep(450)
                assertNotNull("Hint should stay visible while student writes", findByTag("coach-hint-level-1"))

                // 2. NEXT_STEP -> anchored non-spoiling next-step bubble
                tapTag("coach-next-step-btn")
                confirmPreviewSend()
                waitForTag("coach-hint-level-1")
                val nextNote = listOf("paper-note-1-right", "paper-note-1-left", "paper-note-1-below", "paper-note-1-above")
                    .firstNotNullOfOrNull { findByTag(it) } ?: waitForTag("paper-note-1-right")
                assertTrue("Next step note must have next-step semantic marker", nextNote.contentDescription?.toString()?.contains("next-step:") == true)
                assertEquals(2, calls.get())
                captureEvidence("coach_next_step_bubble")

                // Explicit clear removes the active bubble cleanly
                tapTag("coach-clear-btn")
                Thread.sleep(250)
                assertNull("Clear button must remove active next-step bubble", findByTag("coach-hint-level-1"))
            }
        } finally {
            storage.save(storage.load().filterNot { it.id == book.id })
            prefs.edit().apply {
                if (oldLayout == null) remove("pageLayout") else putString("pageLayout", oldLayout)
                if (oldBudget == null) remove(CoachBudgetMode.PREF_KEY) else putString(CoachBudgetMode.PREF_KEY, oldBudget)
            }.commit()
        }
    }

    @Test fun checkModeRedFrameFirstVsDependentErrorArchiveSimilarPracticeAndPageTurnReset() {
        val checkCalls = AtomicInteger(0)
        val practiceCalls = AtomicInteger(0)
        val server = CoachLoopback(ctx) { _, _ ->
            checkCalls.incrementAndGet()
            CoachLoopback.stream("""{"stem":"化简 -(2x - 5) + 3x","errors":[{"id":1,"box":[0.60,0.36,0.92,0.46],"type":"error","shortTip":"去括号漏变号","detail":"括号前是负号，-(-5) 应变为 +5","knowledgeTag":"去括号法则","guide":"括号前的负号带进 -5 了吗？","mark":"underline"},{"id":2,"box":[0.60,0.50,0.92,0.60],"type":"consequence","dependsOnStep":1}],"summary":"第1处去括号漏变号，第2处沿用了该结果","problemType":"整式化简","mistakeTags":["去括号漏变号"]}""")
        }
        InkCoachHooks.tutorTransportFactory = { RemoteCoachTransport { server.provider() } }
        InkCoachHooks.coachTransportFactory = {
            CoachTransport { _, _, _ ->
                practiceCalls.incrementAndGet()
                """{"items":[{"question":"变式题：化简 -(3x - 4) + 5x","hint":"括号前的负号作用在括号内每一项吗？","explanation":"去括号得 -3x + 4 + 5x = 2x + 4"}]}"""
            }
        }
        val prefs = ctx.getSharedPreferences("editor", Context.MODE_PRIVATE)
        val oldLayout = prefs.getString("pageLayout", null)
        val storage = NotebookStorage(ctx)
        val book = rightPositionedNotebook("CoachCheckRedFrame")
        storage.save(storage.load() + book)
        prefs.edit().putString("pageLayout", "Single Page").commit()
        val archivedIds = mutableListOf<String>()
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                openFixture(book)
                Thread.sleep(600)
                tapTag("study-coach-toggle")
                tapTag("coach-check-btn")
                confirmPreviewSend()

                // Independent firstError (red highlight frame + "首发错因") & dependent error ("受第 1 步影响")
                val errNote = waitForTag("paper-note-1-left")
                assertTrue(errNote.text?.toString()?.contains("首发错因") == true)
                assertTrue(errNote.text?.toString()?.contains("括号前的负号带进 -5 了吗？") == true)
                assertTrue(errNote.contentDescription?.toString()?.contains("first-error:") == true)
                val depNote = listOf(
                    "paper-note-2-left", "paper-note-2-below", "paper-note-2-above", "paper-note-2-right",
                    "paper-compact-2-left", "paper-compact-2-below", "paper-compact-2-above", "paper-compact-2-right",
                ).firstNotNullOfOrNull { findByTag(it) } ?: waitForTag("paper-note-2-left")
                assertTrue(depNote.text?.toString()?.contains("1") == true)
                assertEquals(1, checkCalls.get())
                captureEvidence("coach_check_red_frame_first_vs_dependent")

                // On-demand detail dialog
                tapTag("coach-detail-btn")
                waitForText("检查纠错详情")
                waitForText("括号前是负号")
                tapText("关闭")

                // One-tap archive + StudyCoach weak-point loop ("练同类")
                tapTag("coach-archive-btn")
                waitForTag("coach-similar-btn")
                val memories = LearningStore(ctx).use { it.memories() }
                val saved = memories.firstOrNull { "去括号法则" in it.topics }
                assertNotNull("Archived card must be stored in learning.db", saved)
                archivedIds += saved!!.cardId
                LearningStore(ctx).use { db ->
                    val card = db.handle(jo("type" to "readCard","id" to saved.cardId)).getJSONObject("card")
                    val shot = card.getJSONArray("images").getJSONObject(0)
                    assertTrue(shot.getBoolean("back"))
                    assertTrue(shot.getString("src").startsWith("data:image/jpeg;base64,"))
                    val origin = card.getJSONObject("origin")
                    assertEquals(4, origin.getJSONArray("area").length())
                    assertEquals(1, origin.getJSONArray("steps").length())
                }

                tapTag("coach-similar-btn")
                fun evalJs(expr: String): Boolean {
                    repeat(60) {
                        val latch = CountDownLatch(1)
                        var out = ""
                        scenario.onActivity { a ->
                            val w = findWebView(a.window.decorView)
                            if (w == null) latch.countDown()
                            else w.evaluateJavascript("(() => !!($expr))()") { out = it; latch.countDown() }
                        }
                        if (latch.await(2, TimeUnit.SECONDS) && out == "true") return true
                        Thread.sleep(150)
                    }
                    return false
                }
                assertTrue(evalJs("document.querySelector('#pane-deck')?.textContent.includes('去括号法则')"))
                assertTrue(evalJs("Array.from(document.querySelectorAll('#pane-deck button')).some(b => b.textContent === '生成变式练习' && (b.click(), true))"))
                assertEquals("Must not call generate before explicit confirmation", 0, practiceCalls.get())
                assertTrue(evalJs("Array.from(document.querySelectorAll('.library button')).some(b => b.textContent === '确认生成' && (b.click(), true))"))
                assertTrue(evalJs("document.querySelector('.practice-card')?.textContent.includes('-(3x - 4) + 5x')"))
                assertEquals(1, practiceCalls.get())
                assertTrue(evalJs("!document.querySelector('.practice-card').textContent.includes('2x + 4')"))

                // Jump back into notebook handwriting via PracticeDraft & writeback outcome
                assertTrue(evalJs("Array.from(document.querySelectorAll('.practice-card button')).some(b => b.textContent.includes('写入笔记手写') && (b.click(), true))"))
                waitForTag("coach-practice-banner")
                tapTag("coach-check-btn")
                waitForTag("coach-preview-image")
                waitForText("若带上其他笔记")
                tapTag("coach-preview-cancel")
                waitForTag("coach-practice-banner")
                tapTag("coach-practice-done-btn")
                assertTrue(evalJs("document.querySelector('.practice-card')?.textContent.includes('已掌握')"))
            }
        } finally {
            server.close()
            LearningStore(ctx).use { db -> archivedIds.forEach { db.handle(jo("type" to "dropCard", "id" to it)) } }
            storage.save(storage.load().filterNot { it.id == book.id })
            prefs.edit().apply {
                if (oldLayout == null) remove("pageLayout") else putString("pageLayout", oldLayout)
            }.commit()
        }
    }

    @Test fun needsReviewNoArchiveF21ShortcutAndPageTurnInvalidation() {
        val calls = AtomicInteger(0)
        InkCoachHooks.tutorTransportFactory = {
            CoachTransport { _, _, _ ->
                calls.incrementAndGet()
                """{"status":"needs_review","reason":"symbol"}"""
            }
        }
        val prefs = ctx.getSharedPreferences("editor", Context.MODE_PRIVATE)
        val oldLayout = prefs.getString("pageLayout", null)
        val oldPen = PenButtonSettings.read(prefs)
        val storage = NotebookStorage(ctx)
        val book = leftPositionedNotebook("CoachNeedsReviewF21")
        storage.save(storage.load() + book)
        prefs.edit().putString("pageLayout", "Single Page").commit()
        oldPen.copy(f21DoubleClick = PenAwayAction.CoachHint).save(prefs)
        val cardsBefore = LearningStore(ctx).use { it.memories().size }
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                openFixture(book)
                Thread.sleep(700)

                // Inject OPPO Pencil 2 F21 double-click -> opens 1:1 preview cleanly
                scenario.onActivity { activity ->
                    val t = SystemClock.uptimeMillis()
                    for (start in listOf(t, t + 190L)) {
                        for (a in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
                            activity.dispatchKeyEvent(KeyEvent(start, start + 35L * a, a, 334, 0, 0, 33, 0, 0, InputDevice.SOURCE_KEYBOARD))
                        }
                    }
                }
                confirmPreviewSend()

                // NeedsReview never scores and never archives
                waitForTag("coach-needs-review-strip")
                assertNull("NeedsReview must not show archive button", findByTag("coach-archive-btn"))
                assertEquals(1, calls.get())
                assertEquals(cardsBefore, LearningStore(ctx).use { it.memories().size })
                captureEvidence("coach_needs_review")

                // Cancel stops cleanly without resending
                tapTag("coach-review-cancel")
                Thread.sleep(300)
                assertNull(findByTag("coach-needs-review-strip"))
                assertEquals(1, calls.get())

                // Trigger again and verify page turn clears NeedsReview state
                tapTag("coach-hint-btn")
                confirmPreviewSend()
                waitForTag("coach-needs-review-strip")
                val nextPageNode = allRoots().firstNotNullOfOrNull { root ->
                    findNode(root) {
                        val cd = it.contentDescription?.toString().orEmpty()
                        cd.contains("下一页") || cd.contains("Next page")
                    }
                }
                assertNotNull("Next page button must exist for 2-page notebook", nextPageNode)
                clickNode(nextPageNode!!, "next-page")
                waitForText("2/2")
                Thread.sleep(300)
                assertNull("Turning to page 2 must clear page 1 review strip", findByTag("coach-needs-review-strip"))
            }
        } finally {
            storage.save(storage.load().filterNot { it.id == book.id })
            oldPen.save(prefs)
            prefs.edit().apply {
                if (oldLayout == null) remove("pageLayout") else putString("pageLayout", oldLayout)
            }.commit()
        }
    }

    @Test fun denseCanvasFallsBackToHintSideSheetWithZeroExtraCalls() {
        val calls = AtomicInteger(0)
        InkCoachHooks.tutorTransportFactory = {
            CoachTransport { _, _, _ ->
                calls.incrementAndGet()
                """{"stem":"化简 3x - (x - 2)","box":[0.05,0.28,0.94,0.42],"direction":"sign","mark":"bracket","hints":["括号里的符号变化合理吗？","负号作用在括号里每一项吗？","写出拆开括号后的每一项符号"]}"""
            }
        }
        val prefs = ctx.getSharedPreferences("editor", Context.MODE_PRIVATE)
        val oldLayout = prefs.getString("pageLayout", null)
        val storage = NotebookStorage(ctx)
        // Dense full-width strokes packing the whole page (4% vertical pitch) so no bubble can fit without covering ink
        val denseStrokes = (0..19).map { row ->
            val y = 0.12f + row * 0.040f
            InkStroke("Pen", Color.BLACK, 3f, listOf(InkPoint(.04f, y, 1f), InkPoint(.95f, y + 0.008f, 1f, 90)), "dense-$row")
        }
        val p1 = NotebookPage(
            id = "coach-dense-p1",
            texts = listOf(InkText(text = "化简 3x - (x - 2)", x = .04f, y = .06f, boxWidth = .90f)),
            strokes = denseStrokes,
        )
        val book = Notebook(title = "CoachDenseSideSheet", updatedAt = System.currentTimeMillis() + 260_000, pages = listOf(p1))
        storage.save(storage.load() + book)
        prefs.edit().putString("pageLayout", "Single Page").commit()
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                openFixture(book)
                Thread.sleep(600)
                tapTag("study-coach-toggle")
                tapTag("coach-hint-btn")
                confirmPreviewSend()

                // Dense canvas falls back cleanly to non-blocking hint sheet without covering ink
                waitForTag("coach-hint-fallback-sheet")
                waitForTag("coach-hint-level-1")
                assertNull(findByTag("coach-hint-level-2"))
                assertEquals(1, calls.get())

                tapTag("coach-sheet-next-level")
                waitForTag("coach-hint-level-2")
                assertEquals("Expanding hint in side sheet must send 0 extra requests", 1, calls.get())
                captureEvidence("coach_dense_side_sheet")
            }
        } finally {
            storage.save(storage.load().filterNot { it.id == book.id })
            prefs.edit().apply {
                if (oldLayout == null) remove("pageLayout") else putString("pageLayout", oldLayout)
            }.commit()
        }
    }

    @Test fun unconfiguredDefaultShowsCapabilityBannerAndRealOfflineOcrWithoutGrading() {
        val prefs = ctx.getSharedPreferences("editor", Context.MODE_PRIVATE)
        val oldLayout = prefs.getString("pageLayout", null)
        val storage = NotebookStorage(ctx)
        val p1 = NotebookPage(id = "coach-ocr-p1", strokes = readableEquationStrokes())
        val book = Notebook(title = "CoachOfflineOcr", updatedAt = System.currentTimeMillis() + 230_000, pages = listOf(p1))
        storage.save(storage.load() + book)
        prefs.edit().putString("pageLayout", "Single Page").commit()
        val cardsBefore = LearningStore(ctx).use { it.memories().size }
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                openFixture(book)
                Thread.sleep(600)
                tapTag("study-coach-toggle")
                waitForTag("coach-unconfigured-banner")
                captureEvidence("coach_unconfigured_banner")
                for (mode in listOf("solve","hint","visual","next-step","check")) {
                    tapTag("coach-$mode-btn")
                    waitForText("C00")
                    assertNull(findByTag("coach-preview-image"))
                }
                captureEvidence("coach_unconfigured_error")

                tapTag("coach-offline-fallback-btn")
                val strip = waitForTag("coach-offline-strip", timeoutMs = 20_000)
                val stripText = findNode(strip) { it.text != null }?.text?.toString().orEmpty()

                assertTrue("Must label OCR/handwriting source honestly: $stripText",
                    stripText.contains("本机图片文字识别") || stripText.contains("本机手写转写"))
                assertTrue("Must explicitly mark non-grading: $stripText", stripText.contains("仅转写"))
                assertNull("Offline OCR must NEVER offer archive button", findByTag("coach-archive-btn"))
                assertNull("Offline OCR must NEVER produce a check report", findByTag("coach-detail-btn"))
                assertEquals("Offline OCR must NEVER create mistake cards", cardsBefore, LearningStore(ctx).use { it.memories().size })
            }
        } finally {
            storage.save(storage.load().filterNot { it.id == book.id })
            prefs.edit().apply {
                if (oldLayout == null) remove("pageLayout") else putString("pageLayout", oldLayout)
            }.commit()
        }
    }

    private fun withPaper(p: NotebookPage, afterClose: (Notebook) -> Unit = {}, body: (ActivityScenario<MainActivity>, Notebook) -> Unit) {
        InkCoachHooks.requirePreviewConfirm = false
        val prefs = ctx.getSharedPreferences("editor", Context.MODE_PRIVATE)
        val before = prefs.getString("pageLayout", null)
        val mode = prefs.getString(CoachBudgetMode.PREF_KEY, null)
        val storage = NotebookStorage(ctx)
        val book = Notebook(title = "Ink probe", updatedAt = System.currentTimeMillis() + 999_999,
            pages = listOf(p.copy(id = java.util.UUID.randomUUID().toString()), NotebookPage(texts = listOf(InkText(text = "3x = 21", x = .2f, y = .1f)))))
        storage.save(storage.load() + book)
        prefs.edit().putString("pageLayout", "Single Page").putString(CoachBudgetMode.PREF_KEY, CoachBudgetMode.StepCoach.key).commit()
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                openFixture(book)
                waitForTag("study-coach-toggle")
                scenario.onActivity { canvas(it) }
                body(scenario, book)
            }
            afterClose(book)
        } finally {
            storage.save(storage.load().filterNot { it.id == book.id })
            prefs.edit().putString("pageLayout", before).putString(CoachBudgetMode.PREF_KEY, mode).commit()
        }
    }

    private fun canvas(act: MainActivity) = collectCanvases(act.window.decorView).first { it.isShown && it.width > 0 }

    private fun windowEvent(act: MainActivity, time: Long, action: Int, vararg pointers: Triple<Int, Float, Float>, pressure: Float = .6f) {
        val view = canvas(act)
        val loc = IntArray(2).also { view.getLocationInWindow(it) }
        val props = pointers.map { p -> MotionEvent.PointerProperties().apply {
            id = p.first
            toolType = if (id != 1) MotionEvent.TOOL_TYPE_FINGER else MotionEvent.TOOL_TYPE_STYLUS
        } }.toTypedArray()
        val coords = pointers.map { p -> MotionEvent.PointerCoords().apply {
            x = loc[0] + view.width * p.second
            y = loc[1] + view.height * p.third
            this.pressure = pressure
            size = .04f
        } }.toTypedArray()
        val e = MotionEvent.obtain(time, SystemClock.uptimeMillis(), action, props.size, props, coords, 0, 0, 1f, 1f, 33, 0,
            InputDevice.SOURCE_STYLUS, 0)
        try {
            val handled = act.window.callback.dispatchTouchEvent(e)
            // Compose returns false after teardown on CANCEL. Assert actual rollback.
            if (action == MotionEvent.ACTION_CANCEL) {
                assertFalse(view.writing)
                assertFalse(view.frontInk?.hasActive == true)
            } else assertTrue("unhandled action $action", handled)
        } finally { e.recycle() }
    }

    @Test fun palmLiftsBeforeStylusUp() {
        InkCoachHooks.tutorTransportFactory = { CoachTransport { _,_,_ -> error("unexpected request") } }
        withPaper(NotebookPage()) { scenario, _ ->
            scenario.onActivity { act ->
                val t = SystemClock.uptimeMillis()
                val palm = Triple(0, .31f, .54f)
                val pen = Triple(1, .37f, .35f)
                val to = Triple(1, .51f, .35f)
                windowEvent(act, t, MotionEvent.ACTION_DOWN, palm)
                windowEvent(act, t, MotionEvent.ACTION_POINTER_DOWN or 256, palm, pen)
                windowEvent(act, t, MotionEvent.ACTION_MOVE, palm, to)
                windowEvent(act, t, MotionEvent.ACTION_POINTER_UP, palm, to)
                windowEvent(act, t, MotionEvent.ACTION_UP, to)
                val v = canvas(act)
                assertEquals("UP must commit exactly once, writing=${v.writing}", 1, v.strokes.size)
                assertFalse(v.writing)
                assertTrue(v.strokes.single().points.size >= 2)
            }
        }
    }

    private fun fiveModes(label: String, p: NotebookPage, zoom: Boolean = false) {
        var mode = ""
        CoachLoopback(ctx) { _, _ ->
            CoachLoopback.stream(when (mode) {
                "solve" -> """{"stem":"求解","title":"计算","steps":[{"title":"代入","content":"y = \\frac{x_n}{2} + \\sqrt{x^2+1}"}],"finalAnswer":"x = e/(2 - ln x_n)"}"""
                "hint" -> """{"stem":"解方程 2x + 3 = 11","box":[0.08,0.22,0.40,0.32],"direction":"balance","mark":"circle","hints":["观察等号左边的常数项是什么？","等式两边同时减去哪个数？"]}"""
                "visual" -> """{"stem":"画抛物线","title":"二次函数示意图","caption":"顶点 (1, -1)，开口向上","xRange":[-2,4],"yRange":[-2,5],"elements":[{"type":"curve","expr":"x^2-2*x","color":"blue","label":"y=x^2-2x"}]}"""
                "next-step" -> """{"stem":"解方程 2x + 3 = 11","box":[0.08,0.48,0.38,0.58],"direction":"balance","mark":"arrow","hints":["观察等式两边的系数，接下来该如何整理？","核对等式两边同时除以系数后的变化"]}"""
                else -> """{"stem":"解方程","errors":[{"id":1,"box":[0.60,0.36,0.92,0.46],"type":"error","shortTip":"去括号漏变号","detail":"括号前是负号，-(-5) 应变为 +5","knowledgeTag":"去括号法则","guide":"括号前的负号带进 -5 了吗？","mark":"underline"}],"summary":"第1处去括号漏变号","problemType":"整式化简","mistakeTags":["去括号漏变号"]}"""
            })
        }.use { server ->
            InkCoachHooks.tutorTransportFactory = { RemoteCoachTransport { server.provider() } }
            withPaper(p) { scenario, _ ->
                if (label == "turned") nextPage()
                if (zoom) scenario.onActivity { act -> canvas(act).apply { setZoom(1.4f); panToFraction(.3f, .25f) } }
                tapTag("study-coach-toggle")
                waitForTag("ink-coach-capsule")
                val expected = mapOf("solve" to "coach-solve-card", "hint" to "coach-hint-level-1",
                    "visual" to "coach-visual-card", "next-step" to "coach-hint-level-1", "check" to "coach-detail-btn")
                for ((name, tag) in expected) {
                    mode = name
                    val count = server.calls
                    tapTag("coach-$name-btn")
                    try {
                        if (label == "blank") waitForText("A01") else waitForTag(tag)
                        assertNull(findByTag("coach-preview-image"))
                        assertEquals("$label $mode", count + if (label == "blank") 0 else 1, server.calls)
                    } finally { captureEvidence("matrix_${label}_$name") }
                    if (label != "blank") tapTag("coach-clear-btn")
                }
            }
        }
    }

    @Test fun directDegenerate() = fiveModes("dots", NotebookPage(strokes = listOf(
        InkStroke("Pen", Color.BLACK, 4f, listOf(InkPoint(.3f, .5f, 1f)), "dot"),
        InkStroke("Pen", Color.BLACK, 4f, listOf(InkPoint(.3f, .3f, 1f), InkPoint(.6f, .3f, 1f, 45)), "h"),
        InkStroke("Pen", Color.BLACK, 4f, listOf(InkPoint(.4f, .2f, 1f), InkPoint(.4f, .5f, 1f, 55)), "v"))))
    @Test fun directBlank() = fiveModes("blank", NotebookPage())
    @Test fun directText() = fiveModes("text", leftPositionedNotebook("text").pages[0].copy(strokes = emptyList()))
    @Test fun directInk() = fiveModes("ink", NotebookPage(strokes = readableEquationStrokes()))
    @Test fun directZoom() = fiveModes("zoom", leftPositionedNotebook("zoom").pages[0], true)


    @Test fun selectedRegionWithDot() {
        InkCoachHooks.tutorTransportFactory = { CoachTransport { _,_,_ ->
            """{"stem":"解方程 2x + 3 = 11","box":[0.08,0.22,0.40,0.32],"direction":"balance","mark":"circle","hints":["观察等号左边的常数项是什么？","等式两边同时减去哪个数？"]}"""
        } }
        val page = leftPositionedNotebook("box").pages[0]
        withPaper(page.copy(strokes = page.strokes + InkStroke("Pen", Color.BLACK, 4f, listOf(InkPoint(.3f,.5f,1f)), "dot"))) { scenario, _ ->
            tapTag("study-coach-toggle")
            tapTag("coach-select-region-btn")
            waitForTag("ink-coach-selection-overlay")
            scenario.onActivity { act ->
                val t = SystemClock.uptimeMillis()
                windowEvent(act,t,0,Triple(1,.28f,.08f))
                windowEvent(act,t,2,Triple(1,.38f,.18f))
                windowEvent(act,t,2,Triple(1,.56f,.59f))
                windowEvent(act,t,1,Triple(1,.56f,.59f))
            }
            waitForText("切扫屏")
            tapTag("coach-hint-btn")
            waitForTag("coach-hint-level-1")
        }
    }

    @Test fun stableHintFrames() {
        val calls = AtomicInteger()
        InkCoachHooks.tutorTransportFactory = { CoachTransport { _,_,_ ->
            calls.incrementAndGet()
            """{"stem":"解方程 2x + 3 = 11","box":[0.08,0.22,0.40,0.32],"direction":"balance","mark":"circle","hints":["观察等号左边的常数项是什么？","等式两边同时减去哪个数？"]}"""
        } }
        withPaper(leftPositionedNotebook("frames").pages[0]) { scenario, _ ->
            tapTag("study-coach-toggle")
            tapTag("coach-hint-btn")
            waitForTag("coach-hint-level-1")
            val note = listOf("right","left","below","above").firstNotNullOf { findByTag("paper-note-1-$it") }
            val box = Rect().also { note.getBoundsInScreen(it) }
            Thread.sleep(500)
            val samples = mutableListOf<Int>()
            val frames = arrayListOf<Bitmap>()
            lateinit var window: android.view.Window
            scenario.onActivity { window = it.window }
            fun sample() {
                val crop = Bitmap.createBitmap(box.width(),box.height(),Bitmap.Config.ARGB_8888)
                val done = CountDownLatch(1)
                var result = -1
                inst.runOnMainSync {
                    android.view.Choreographer.getInstance().postFrameCallback {
                        android.view.PixelCopy.request(window, Rect(box), crop, {
                            result = it
                            done.countDown()
                        }, android.os.Handler(android.os.Looper.getMainLooper()))
                    }
                }
                check(done.await(2,TimeUnit.SECONDS) && result == android.view.PixelCopy.SUCCESS)
                frames += crop
                samples += (0 until crop.width).sumOf { x -> (0 until crop.height).count { y -> Color.red(crop.getPixel(x,y)) < 150 } }
            }
            sample()
            repeat(4) { n ->
                scenario.onActivity { act ->
                    val t = SystemClock.uptimeMillis()
                    val y = .68f + n * .03f
                    windowEvent(act,t,0,Triple(1,.38f,y))
                    windowEvent(act,t,2,Triple(1,.47f,y))
                    windowEvent(act,t,1,Triple(1,.47f,y))
                    assertEquals(4+n, canvas(act).strokes.size)
                }
                repeat(8) { sample() }
            }
            frames.forEachIndexed { i, bmp ->
                File(ctx.getExternalFilesDir("evidence"),"hint_frame_$i.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                bmp.recycle()
            }
            assertEquals(1, calls.get())
            assertTrue("hint ink pixels $samples", samples.first() > 20 && samples.all { it >= samples.first() * .95 })
        }
    }

    @Test fun twoPalmsThenPen() {
        InkCoachHooks.tutorTransportFactory = { CoachTransport { _,_,_ -> error("unexpected request") } }
        withPaper(NotebookPage()) { scenario, _ ->
            scenario.onActivity { act ->
                val t = SystemClock.uptimeMillis()
                val palm = Triple(0, .31f, .54f)
                val palm2 = Triple(2, .32f, .6f)
                val pen = Triple(1, .37f, .35f)
                val to = Triple(1, .51f, .35f)
                windowEvent(act,t,0,palm)
                windowEvent(act,t,261,palm,palm2)
                windowEvent(act,t,517,palm,palm2,pen)
                windowEvent(act,t,2,palm,palm2,to)
                windowEvent(act,t,518,palm,palm2,to)
                windowEvent(act,t,262,palm,palm2)
                windowEvent(act,t,1,palm)
                assertEquals(1,canvas(act).strokes.size)
            }
        }
    }


    private fun nextPage() {
        val node = allRoots().firstNotNullOfOrNull { root ->
            findNode(root) { it.contentDescription?.toString()?.let { s -> "下一页" in s || "Next page" in s } == true }
        }
        assertNotNull("Two-page probe requires the actual next-page button", node)
        clickNode(node!!, "next-page")
        waitForText("2/2")
    }

    @Test fun directAfterPageTurn() = fiveModes("turned", NotebookPage())

    @Test fun directPdfAndImage() {
        val image = Bitmap.createBitmap(900,500,Bitmap.Config.ARGB_8888)
        val png = File.createTempFile("probe",".png", File(ctx.filesDir,"media").apply { mkdirs() })
        val pdf = File.createTempFile("probe",".pdf",ctx.cacheDir)
        try {
            image.eraseColor(Color.WHITE)
            android.graphics.Canvas(image).drawText("2x + 3 = 11",60f,200f,android.graphics.Paint(1).apply { textSize=86f })
            png.outputStream().use { image.compress(Bitmap.CompressFormat.PNG,100,it) }
            fiveModes("image", NotebookPage(images=listOf(InkImage(path=png.path, x=.1f, y=.21f, width=.8f, height=.34f))))
            val doc = android.graphics.pdf.PdfDocument()
            try {
                val page = doc.startPage(android.graphics.pdf.PdfDocument.PageInfo.Builder(900,1200,1).create())
                page.canvas.drawBitmap(image,0f,270f,null)
                doc.finishPage(page)
                pdf.outputStream().use { doc.writeTo(it) }
            } finally { doc.close() }
            val imported = NotebookFiles(ctx).importPdfPages(android.net.Uri.fromFile(pdf)).pages.single()
            try { fiveModes("pdf", imported) } finally { imported.images.forEach { File(it.path).delete() } }
        } finally { image.recycle(); png.delete(); pdf.delete() }
    }

    private fun traceLine(act: MainActivity, y: Float, p: Float = .65f, cancel: Boolean = false, dot: Boolean = false) {
        val t = SystemClock.uptimeMillis()
        val v = canvas(act)
        val count = v.strokes.size
        val start = Triple(1,.38f,y)
        val end = if (dot) start else Triple(1,.51f,y)
        windowEvent(act,t,MotionEvent.ACTION_DOWN,start,pressure=p)
        assertTrue("DOWN should be accepted immediately, y=$y", v.writing)
        if (!dot) windowEvent(act,t,MotionEvent.ACTION_MOVE,end,pressure=p)
        windowEvent(act,t,if (cancel) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP,end,pressure=0f)
        assertFalse("stuck after end", v.writing)
        assertEquals(count + if (cancel) 0 else 1,v.strokes.size)
        if (!cancel) assertEquals(if (dot) 1 else 2, v.strokes.last().points.size)
    }

    @Test fun firstContactWetAndDryRapidUndoReopen() {
        InkCoachHooks.tutorTransportFactory = { CoachTransport { _,_,_ -> error("unexpected request") } }
        withPaper(NotebookPage(), afterClose = { book ->
            val saved = NotebookStorage(ctx).load().single { it.id == book.id }
            assertEquals(31,saved.pages[0].strokes.size)
            assertEquals(1,saved.pages[1].strokes.size)
            assertEquals(11,saved.pages[0].strokes.first().points.size)
        }) { scenario, _ ->
            var x = 0
            var y = 0
            fun checkInk(label: String): Int {
                val shot = requireNotNull(inst.uiAutomation.takeScreenshot())
                val dark = (x-26..x+26).sumOf { u -> (y-5..y+5).count { v -> Color.red(shot.getPixel(u,v)) < 190 } }
                File(ctx.getExternalFilesDir("evidence"),"first_$label.png").outputStream().use { shot.compress(Bitmap.CompressFormat.PNG,100,it) }
                shot.recycle()
                return dark
            }
            val t = SystemClock.uptimeMillis()
            scenario.onActivity { act ->
                val v = canvas(act)
                val loc = IntArray(2).also { v.getLocationOnScreen(it) }
                x = loc[0] + (v.width * .45f).toInt()
                y = loc[1] + (v.height * .33f).toInt()
                windowEvent(act,t,MotionEvent.ACTION_DOWN,Triple(1,.38f,.33f),pressure=0f)
                assertTrue("first DOWN not accepted",v.writing)
                for (i in 1..10) windowEvent(act,t,MotionEvent.ACTION_MOVE,Triple(1,.38f+i*.014f,.33f))
                assertTrue("must exercise the actual wet layer",v.frontInk?.hasActive == true)
            }
            Thread.sleep(120)
            val wet = checkInk("wet")
            Thread.sleep(350)
            val later = checkInk("later")
            scenario.onActivity { act ->
                windowEvent(act,t,MotionEvent.ACTION_UP,Triple(1,.52f,.33f),pressure=0f)
                assertEquals(1,canvas(act).strokes.size)
            }
            Thread.sleep(500)
            val dry = checkInk("dry")
            assertTrue("ink pixels wet=$wet later=$later dry=$dry", wet >= 36 && later >= 36 && dry >= 36)
            Thread.sleep(3000)
            scenario.onActivity { act ->
                traceLine(act,.36f,0f)
                traceLine(act,.37f,cancel=true)
                traceLine(act,.38f,dot=true)
                repeat(24) { traceLine(act,.40f+it*.012f) }
                val strokes = canvas(act).strokes
                assertEquals(27,strokes.map { it.id }.distinct().size)
            }
            Thread.sleep(500)
            captureEvidence("first_rapid")
            tapUndo()
            scenario.onActivity { act ->
                assertEquals(26,canvas(act).strokes.size)
                canvas(act).setZoom(1.25f)
                canvas(act).panToFraction(.45f,.5f)
            }
            Thread.sleep(300)
            scenario.onActivity { act -> traceLine(act,.73f); canvas(act).resetViewport() }
            scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
            scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
            Thread.sleep(450)
            scenario.onActivity { act -> traceLine(act,.75f) }
            tapTag("study-coach-toggle")
            waitForTag("ink-coach-capsule")
            scenario.onActivity { act -> traceLine(act,.78f) }
            tapTag("coach-budget-btn")
            waitForText("发送前先看预览确认")
            inst.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            Thread.sleep(300)
            scenario.onActivity { act -> traceLine(act,.8f) }
            tapTag("study-coach-toggle")
            scenario.onActivity { act -> traceLine(act,.82f) }
            nextPage()
            scenario.onActivity { act -> traceLine(act,.5f); assertEquals(1,canvas(act).strokes.size) }
            Thread.sleep(1200)
        }
    }

    @Test fun discardLateResponseAndReadNewInk() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val calls = AtomicInteger()
        var previous: String? = null
        var changed = false
        InkCoachHooks.tutorTransportFactory = { CoachTransport { _,_,jpeg ->
            if (calls.incrementAndGet() == 1) {
                previous = jpeg
                started.countDown()
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { release.await(8,TimeUnit.SECONDS) }
                """{"stem":"旧题","title":"旧解答","steps":[{"title":"代入","content":"x = 1"}],"finalAnswer":"x = 1"}"""
            } else {
                changed = jpeg != null && jpeg != previous
                """{"stem":"新题","title":"新解答","steps":[{"title":"代入","content":"x = 2"}],"finalAnswer":"x = 2"}"""
            }
        } }
        withPaper(leftPositionedNotebook("race").pages.first()) { scenario, _ ->
            tapTag("study-coach-toggle")
            tapTag("coach-solve-btn")
            assertTrue(started.await(4,TimeUnit.SECONDS))
            try { scenario.onActivity { act -> traceLine(act,.65f) } } finally { release.countDown() }
            Thread.sleep(550)
            assertNull(findByTag("coach-solve-card"))
            assertEquals(1,calls.get())
            tapTag("coach-solve-btn")
            waitForText("新解答")
            assertTrue(changed)
            assertEquals(2,calls.get())
            scenario.onActivity { act -> traceLine(act,.8f) }
            waitForText("新解答")
            assertNull(findByTag("coach-archive-btn"))
            nextPage()
            assertNull(findByTag("coach-solve-card"))
        }
    }


    @Test fun coalescedFirstContactAndEraserSwitch() {
        InkCoachHooks.tutorTransportFactory = { CoachTransport { _,_,_ -> error("unexpected request") } }
        withPaper(NotebookPage()) { scenario,_ ->
            scenario.onActivity { act ->
                val v = canvas(act)
                val t = SystemClock.uptimeMillis()
                val loc = IntArray(2).also { v.getLocationInWindow(it) }
                windowEvent(act,t,MotionEvent.ACTION_DOWN,Triple(1,.39f,.5f),pressure=.001f)
                assertFalse(v.writing)
                val props = arrayOf(MotionEvent.PointerProperties().apply { id = 1; toolType = MotionEvent.TOOL_TYPE_STYLUS })
                fun coords(xPos: Float, p: Float) = arrayOf(MotionEvent.PointerCoords().apply {
                    x=loc[0]+xPos*v.width; y=loc[1]+.5f*v.height; pressure=p
                })
                val batch = MotionEvent.obtain(t,t+4,MotionEvent.ACTION_MOVE,1,props,coords(.4f,.4f),
                    0,0,1f,1f,33,0,InputDevice.SOURCE_STYLUS,0)
                try {
                    batch.addBatch(t+8,coords(.45f,.5f),0)
                    batch.addBatch(t+12,coords(.48f,0f),0)
                    act.window.callback.dispatchTouchEvent(batch)
                } finally { batch.recycle() }
                windowEvent(act,t,MotionEvent.ACTION_UP,Triple(1,.48f,.5f),pressure=0f)
                assertEquals("two firm historical samples must survive",2,v.strokes.single().points.size)
                val pen = v.brush
                v.brush = brushes.first { it.eraser }
                windowEvent(act,t,MotionEvent.ACTION_DOWN,Triple(1,.4f,.5f))
                windowEvent(act,t,MotionEvent.ACTION_UP,Triple(1,.4f,.5f))
                assertTrue(v.strokes.isEmpty())
                v.brush = pen
                traceLine(act,.56f)
                assertEquals(1,v.strokes.size)
            }
        }
    }

    @Test fun switchingQuestionNeverPostsThePreviousPractice() {
        val state = InkCoachState(ctx, ctx.getSharedPreferences("editor", Context.MODE_PRIVATE))
        state.confirmBeforeSend = false
        val item = PracticeItem("已知 A 与 D 相似，求参数 x,y","比较迹","联立行列式")
        val p = ActivePractice("first","相似矩阵",item,"a","p","qid",InkRect(.05f,.26f,.95f,.96f))
        state.bindPractice(p)
        assertEquals(p,state.currentPractice())
        assertTrue(state.needsPreview())
        state.syncTarget("a","p",true)
        assertNull(state.currentPractice())
        assertFalse(state.hasStem())
        state.syncTarget("a","p",false)
        assertEquals(p,state.currentPractice())
        assertEquals(p.questionId,state.questionId)
        assertEquals(item.question,state.stemText)
        state.setArea(InkRect(.1f,.3f,.9f,.6f),practiceAnswer = true)
        val adjusted = requireNotNull(state.currentPractice())
        assertEquals(p.id, adjusted.id)
        assertTrue(state.needsPreview())
        assertNotEquals(p.questionId,adjusted.questionId)
        state.syncTarget("a","another",false)
        assertNull(state.currentPractice())
        state.syncTarget("a","p",false)
        assertEquals(adjusted,state.currentPractice())
        state.setTextStem("求二重积分")
        assertNull(state.currentPractice())
        assertFalse(state.needsPreview())
        state.setArea(InkRect(.01f,.05f,.78f,.6f))
        assertNull(state.currentPractice())
        assertEquals("求二重积分",state.stemText)
        state.syncTarget("a","another",false)
        state.syncTarget("a","p",false)
        assertNull(state.currentPractice())
        assertFalse(state.hasStem())
        state.bindPractice(p)
        state.setArea(InkRect(.01f,.05f,.78f,.6f))
        assertNull(state.currentPractice())
        assertFalse(state.hasStem())
        assertFalse(state.needsPreview())
    }

    @Test fun malformedReplyIsVisibleAndCanRetry() {
        val calls = AtomicInteger()
        InkCoachHooks.tutorTransportFactory = {
            CoachTransport { _,_,_ -> if (calls.incrementAndGet() == 1) "oops"
                else """{"errors":[],"summary":"尚未看到解题步骤","mistakeTags":[]}""" }
        }
        withPaper(leftPositionedNotebook("error").pages.first().copy(strokes=emptyList())) { _, _ ->
            tapTag("study-coach-toggle")
            tapTag("coach-check-btn")
            waitForTag("coach-error-strip")
            waitForText("P01")
            captureEvidence("coach_parse_error")
            assertEquals(1,calls.get())
            tapTag("coach-retry-btn")
            waitForText("尚未看到解题步骤")
            assertNull(findByTag("coach-writeback-btn"))
            assertNull(findByTag("coach-archive-btn"))
            assertNull(findByTag("coach-error-strip"))
            assertEquals(2,calls.get())
        }
    }

    @Test fun bothPalmsLiftBeforeStylusUp() {
        InkCoachHooks.tutorTransportFactory = { CoachTransport { _,_,_ -> error("unexpected request") } }
        withPaper(NotebookPage()) { scenario, _ ->
            scenario.onActivity { act ->
                val t = SystemClock.uptimeMillis()
                val palm = Triple(0, .31f, .54f)
                val second = Triple(2, .32f, .6f)
                val pen = Triple(1, .37f, .35f)
                val to = Triple(1, .51f, .35f)
                windowEvent(act,t,MotionEvent.ACTION_DOWN,palm)
                windowEvent(act,t,MotionEvent.ACTION_POINTER_DOWN or (1 shl 8),palm,second)
                windowEvent(act,t,MotionEvent.ACTION_POINTER_DOWN or (2 shl 8),palm,second,pen)
                windowEvent(act,t,MotionEvent.ACTION_MOVE,palm,second,to)
                windowEvent(act,t,MotionEvent.ACTION_POINTER_UP,palm,second,to)
                windowEvent(act,t,MotionEvent.ACTION_POINTER_UP,second,to)
                val last = Triple(1, .57f, .35f)
                windowEvent(act,t,MotionEvent.ACTION_MOVE,last)
                windowEvent(act,t,MotionEvent.ACTION_UP,last)
                val v = canvas(act)
                assertFalse("UP after both palms left must end writing",v.writing)
                assertEquals(1, v.strokes.size)
                assertEquals(3, v.strokes.single().points.size)
                val t2 = SystemClock.uptimeMillis()
                windowEvent(act,t2,MotionEvent.ACTION_DOWN,palm)
                windowEvent(act,t2,MotionEvent.ACTION_POINTER_DOWN or (1 shl 8),palm,second)
                windowEvent(act,t2,MotionEvent.ACTION_POINTER_DOWN or (2 shl 8),palm,second,pen)
                windowEvent(act,t2,MotionEvent.ACTION_MOVE,palm,second,to)
                windowEvent(act,t2,MotionEvent.ACTION_POINTER_UP,palm,second,to)
                windowEvent(act,t2,MotionEvent.ACTION_POINTER_UP,second,to)
                windowEvent(act,t2,MotionEvent.ACTION_CANCEL,to)
                assertEquals(1, v.strokes.size)
                traceLine(act,.58f)
            }
        }
    }
}
