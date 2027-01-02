package com.allient.folio

import android.content.Context
import android.content.ContextWrapper
import android.graphics.*
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.*
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.UUID

/** Run only on an isolated emulator with the development APK. All pages are synthetic. */
class InsertSpaceDeviceTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val target = inst.targetContext

    @Before fun isolated() {
        check(target.packageName == "org.moxue.notes.dev")
        check(Build.HARDWARE in listOf("ranchu", "goldfish") || Build.MODEL.contains("sdk_gphone"))
    }

    @Test fun pdfPngThumbnailAndRestoredArchiveKeepTheSameRowsAndAnnotation() {
        val dir = File(target.cacheDir, "space-" + UUID.randomUUID()).apply { mkdirs() }
        val context = object : ContextWrapper(target) {
            override fun getApplicationContext() = this
            override fun getFilesDir() = File(dir, "files").apply { mkdirs() }
            override fun getCacheDir() = File(dir, "cache").apply { mkdirs() }
        }
        try {
            val files = NotebookFiles(context)
            val source = File(dir, "exam.pdf")
            val pdfSource = PdfDocument()
            try {
                val pdf = pdfSource
                val p = pdf.startPage(PdfDocument.PageInfo.Builder(600, 960, 1).create())
                p.canvas.drawColor(Color.RED)
                p.canvas.drawRect(0f, 480f, 600f, 960f, Paint().apply { color = Color.BLUE })
                p.canvas.drawRect(0f, 936f, 600f, 960f, Paint().apply { color = Color.GREEN })
                pdf.finishPage(p)
                source.outputStream().use(pdf::writeTo)
            } finally { pdfSource.close() }
            val oldPdf = source.readBytes()
            val input = files.importPdfPages(Uri.fromFile(source)).single()
            val picture = File(input.images.single().path)
            val oldImage = picture.readBytes()
            val mark = InkStroke("Pen", Color.BLACK, 16f, listOf(InkPoint(.25f, .75f, 1f), InkPoint(.75f, .75f, 1f)))
            val plan = SpacePlan(input.copy(strokes = listOf(mark)), 1.6f) { error("No text") }
            val page = checkNotNull(plan.insert(.5f, .25f))
            val note = Notebook(title = "Exam", pages = listOf(page, NotebookPage()))
            assertEquals(mark.id, page.strokes.single().id)
            assertEquals(.8f, page.strokes.single().points.first().y, .0001f)
            fun checkRows(bitmap: Bitmap) {
                fun pixel(x: Float, y: Float) = bitmap.getPixel((bitmap.width * x).toInt(), (bitmap.height * y).toInt())
                assertEquals(Color.RED, pixel(.5f, .30f))
                assertEquals(Color.WHITE, pixel(.5f, .50f))
                assertEquals(Color.BLUE, pixel(.5f, .70f))
                assertEquals(Color.GREEN, pixel(.5f, .99f))
                assertEquals(Color.BLACK, pixel(.5f, .80f))
            }
            val png = BitmapFactory.decodeFile(files.exportPng(note, page).path)
            try {
                assertEquals(1200, png.width); assertEquals(2400, png.height)
                checkRows(png)
            } finally { png.recycle() }
            val original = BitmapFactory.decodeFile(picture.path)
            try {
                val tile = runBlocking {
                    ThumbnailCache.render(page, 300, 600, context.filesDir, mapOf(picture.path to original))
                }
                checkRows(tile)
            } finally { original.recycle() }
            PdfRenderer(ParcelFileDescriptor.open(files.exportPdf(note), ParcelFileDescriptor.MODE_READ_ONLY)).use { pdf ->
                assertEquals(2, pdf.pageCount)
                pdf.openPage(0).use { p ->
                    assertEquals(1200, p.width); assertEquals(2400, p.height)
                    val bmp = Bitmap.createBitmap(300, 600, Bitmap.Config.ARGB_8888)
                    try {
                        p.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        checkRows(bmp)
                    } finally { bmp.recycle() }
                }
                pdf.openPage(1).use { assertEquals(1920, it.height) }
            }
            val archive = files.exportBackup(note)
            assertArrayEquals(oldPdf, source.readBytes())
            assertArrayEquals(oldImage, picture.readBytes())
            val restored = files.importBackup(Uri.fromFile(archive))
            val first = restored.pages.first()
            assertEquals(page.gaps, first.gaps)
            assertEquals(page.images.single().gaps, first.images.single().gaps)
            assertNotEquals(picture.path, first.images.single().path)
            val bmp = files.pagePicture(restored, first, .25f)
            try { checkRows(bmp) } finally { bmp.recycle() }
        } finally { dir.deleteRecursively() }
    }

    @Test fun inkUnitsKeepTheOriginalBrushOnWideSquareAndPortraitSheets() {
        inst.runOnMainSync {
            val ink = JetpackInkEngine()
            try {
                for (baseHeight in listOf(630, 1200, 1920)) {
                    val expected = JetpackInkEngine.heightUnits(1200f, baseHeight.toFloat())
                    ink.paperScale = 1.3312f
                    val drawnHeight = (baseHeight * ink.paperScale + .5f).toInt().toFloat()
                    assertEquals(expected * ink.paperScale, ink.unitsFor(1200f, drawnHeight), .0001f)
                }
            } finally { ink.release() }
        }
    }

    @Test fun fingerPreviewCancelOneUndoRedoAndWriteInsideTheGap() = editor("Single Page") { main, _ ->
        val view = paper(main)
        scenario.onActivity { view.setZoom(view.zoom * .8f) }
        inst.waitForIdleSync()
        val old = view.pageHeight
        val zoom = view.zoom
        tap("insert-space")
        val zone = area(view)
        val x = zone.centerX()
        val y = zone.top + zone.height() * .32f
        val pull = zone.height() * .18f
        draw(x, y, x, y + pull, stylus = false, cancel = true)
        await { overlay() != null && view.paperGaps.isEmpty() }
        tap("space-cancel")
        await { overlay() == null }
        assertTrue(view.paperGaps.isEmpty())
        tap("insert-space")
        draw(x, y, x, y + pull, stylus = false, preview = {
            assertTrue(view.paperGaps.isEmpty())
            assertEquals(old, view.pageHeight)
            assertEquals(1, view.strokes.size)
            val layer = checkNotNull(overlay())
            scenario.onActivity {
                // Draw just our overlay, never the display. The paper is narrower than its view.
                val xy = IntArray(2).also(layer::getLocationOnScreen)
                val preview = Bitmap.createBitmap(layer.width, layer.height, Bitmap.Config.ARGB_8888)
                try {
                    layer.draw(Canvas(preview))
                    val middle = (x - xy[0]).toInt()
                    val top = (y - xy[1]).toInt()
                    val gap = (y + pull / 2 - xy[1]).toInt()
                    assertEquals(255, Color.alpha(preview.getPixel(middle, gap)))
                    assertEquals(0, Color.alpha(preview.getPixel((zone.left - xy[0] - 4).toInt(), gap)))
                    assertTrue((-2..2).any { preview.getPixel(middle, top + it) == 0xff0e8c81.toInt() })
                } finally { preview.recycle() }
            }
        })
        await { overlay() == null && view.pageHeight > old }
        val taller = view.pageHeight
        assertEquals(old + pull / zoom, taller.toFloat(), 3f)
        assertEquals(1, view.paperGaps.size)
        assertEquals(zoom, view.zoom, .001f)
        assertEquals(1, view.strokes.size)
        tap("action-undo")
        await { view.pageHeight == old && view.paperGaps.isEmpty() }
        tap("action-redo")
        await { view.pageHeight == taller && view.paperGaps.size == 1 }
        val gap = view.paperGaps.single()
        val top = (gap.row / (1 + gap.amount)).toFloat()
        val bottom = ((gap.row + gap.amount) / (1 + gap.amount)).toFloat()
        val box = screen(view, RectF(.3f, top, .7f, bottom))
        draw(box.left, box.centerY(), box.right, box.centerY(), stylus = true)
        await { view.strokes.size == 2 }
        assertTrue(view.strokes.last().points.all { it.y in top..bottom })
        await {
            val note = storage.load().single { it.id == main.id }
            note.pages.single().let { it.id == main.pages.single().id && it.gaps == listOf(gap) && it.strokes.size == 2 }
        }
    }

    @Test fun scrollPageAtSharedZoomGrowsWithoutChangingTheNextPage() = editor("Scroll", pages = 2) { main, _ ->
        val v = paper(main)
        val old = v.height
        val zoom = v.zoom
        val r = area(v)
        tap("insert-space")
        draw(r.centerX(), r.top + .3f * r.height(), r.centerX(), r.top + .45f * r.height(), stylus = true)
        await { v.height > old && v.paperGaps.size == 1 }
        assertEquals(zoom, v.zoom, .001f)
        await {
            val pages = storage.load().single { it.id == main.id }.pages
            pages.size == 2 && pages.first().gaps.isNotEmpty() && pages.last() == main.pages.last()
        }
        tap("action-undo")
        await { v.height == old && v.paperGaps.isEmpty() }
    }

    @Test fun secondPaperOwnsItsUndoAndRedo() = editor("Single Page", dual = true) { main, side ->
        tap("双开")
        tap(checkNotNull(side).title)
        val v = paper(side)
        val first = paper(main)
        val r = area(v)
        tap("insert-space")
        draw(r.centerX(), r.top + .3f * r.height(), r.centerX(), r.top + .5f * r.height(), stylus = true)
        await { v.paperGaps.size == 1 }
        assertTrue(first.paperGaps.isEmpty())
        tap("action-undo")
        await { v.paperGaps.isEmpty() }
        assertEquals(main.pages.first().strokes, first.strokes)
        tap("action-redo")
        await { v.paperGaps.size == 1 }
        assertTrue(first.paperGaps.isEmpty())
        await { storage.load().single { it.id == side.id }.pages.single().gaps.size == 1 }
    }

    private val storage by lazy { NotebookStorage(target) }
    private lateinit var scenario: ActivityScenario<MainActivity>
    private fun editor(layout: String, pages: Int = 1, dual: Boolean = false, body: (Notebook, Notebook?) -> Unit) {
        val prefs = target.getSharedPreferences("editor", Context.MODE_PRIVATE)
        val keys = listOf("pageLayout", PageFitChoice.KEY, "liveBeautify", "penSeen", "freePaperPan")
        val saved = prefs.all.filterKeys { it in keys }
        fun make(name: String, time: Long) = Notebook(title = name, updatedAt = time, pages = List(pages) {
            NotebookPage(strokes = listOf(InkStroke("Pen", Color.BLACK, 3f,
                listOf(InkPoint(.2f, .85f, .6f), InkPoint(.4f, .95f, .6f)))))
        })
        val now = System.currentTimeMillis()
        val main = make("留白主本", now + 100000)
        val side = if (dual) make("留白副本", now + 90000) else null
        val books = listOfNotNull(main, side)
        storage.save(storage.load() + books)
        prefs.edit().putString("pageLayout", layout).remove(PageFitChoice.KEY).putBoolean("freePaperPan", false)
            .putBoolean("liveBeautify", false).putBoolean("penSeen", true).commit()
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                scenario = it
                tap("notebook-" + main.id)
                paper(main)
                body(main, side)
            }
        } finally {
            storage.save(storage.load().filterNot { book -> books.any { it.id == book.id } })
            prefs.edit().apply {
                keys.forEach(::remove)
                saved.forEach { (key, value) ->
                    when (value) {
                        is Boolean -> putBoolean(key, value)
                        is String -> putString(key, value)
                    }
                }
            }.commit()
        }
    }

    private fun await(test: () -> Boolean) {
        repeat(100) {
            inst.waitForIdleSync()
            if (test()) return
            Thread.sleep(100)
        }
        error("Timed out waiting for insert-space state")
    }

    private fun views(v: View): List<View> = listOf(v) +
        if (v is ViewGroup) (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else emptyList()

    private fun overlay(): SpaceDragView? {
        var result: SpaceDragView? = null
        scenario.onActivity { result = views(it.window.decorView).filterIsInstance<SpaceDragView>().firstOrNull { v -> v.isShown } }
        return result
    }

    private fun paper(book: Notebook): InkCanvasView {
        var result: InkCanvasView? = null
        await {
            scenario.onActivity {
                result = views(it.window.decorView).filterIsInstance<InkCanvasView>().firstOrNull { v ->
                    v.isShown && v.width > 0 && v.strokes.firstOrNull()?.id == book.pages.first().strokes.single().id
                }
            }
            result != null
        }
        return checkNotNull(result)
    }

    private fun screen(v: InkCanvasView, local: RectF): RectF {
        val rect = RectF()
        scenario.onActivity {
            rect.set(v.onScreen(local))
            val window = IntArray(2).also(v::getLocationInWindow)
            val absolute = IntArray(2).also(v::getLocationOnScreen)
            rect.offset((absolute[0] - window[0]).toFloat(), (absolute[1] - window[1]).toFloat())
        }
        return rect
    }

    private fun area(v: InkCanvasView): RectF {
        val rect = screen(v, RectF(0f, 0f, 1f, 1f))
        scenario.onActivity {
            val visible = Rect().also { b -> assertTrue(v.getLocalVisibleRect(b)) }
            val xy = IntArray(2).also(v::getLocationOnScreen)
            visible.offset(xy[0], xy[1])
            assertTrue(rect.intersect(RectF(visible)))
        }
        return rect
    }

    private fun tap(label: String) {
        fun find(n: AccessibilityNodeInfo?): AccessibilityNodeInfo? = when {
            n == null -> null
            n.viewIdResourceName?.endsWith(label) == true || n.text?.toString() == label -> n
            else -> (0 until n.childCount).firstNotNullOfOrNull { find(n.getChild(it)) }
        }
        val r = Rect()
        await {
            val n = find(inst.uiAutomation.rootInActiveWindow)
            n?.getBoundsInScreen(r)
            n != null && !r.isEmpty
        }
        val time = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val e = MotionEvent.obtain(time, SystemClock.uptimeMillis(), action, r.exactCenterX(), r.exactCenterY(), 0)
            e.source = InputDevice.SOURCE_TOUCHSCREEN
            try { assertTrue(inst.uiAutomation.injectInputEvent(e, true)) } finally { e.recycle() }
        }
        Thread.sleep(500)
        if (label == "insert-space") await { overlay() != null }
    }

    private fun draw(x: Float, y: Float, endX: Float, endY: Float, stylus: Boolean,
                     cancel: Boolean = false, preview: () -> Unit = {}) {
        val t = SystemClock.uptimeMillis()
        val pointer = MotionEvent.PointerProperties().apply {
            id = 0
            toolType = if (stylus) MotionEvent.TOOL_TYPE_STYLUS else MotionEvent.TOOL_TYPE_FINGER
        }
        for (i in 0..9) {
            val step = i.coerceAtMost(8) / 8f
            val coords = MotionEvent.PointerCoords().apply {
                this.x = x + (endX - x) * step
                this.y = y + (endY - y) * step
                pressure = .8f
                size = .2f
            }
            val a = when (i) {
                0 -> MotionEvent.ACTION_DOWN
                9 -> if (cancel) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP
                else -> MotionEvent.ACTION_MOVE
            }
            if (i == 9) preview()
            val e = MotionEvent.obtain(t, SystemClock.uptimeMillis(), a, 1, arrayOf(pointer), arrayOf(coords),
                0, 0, 1f, 1f, 8, 0, if (stylus) InputDevice.SOURCE_STYLUS else InputDevice.SOURCE_TOUCHSCREEN, 0)
            try { assertTrue(inst.uiAutomation.injectInputEvent(e, true)) } finally { e.recycle() }
            Thread.sleep(20)
        }
    }
}
