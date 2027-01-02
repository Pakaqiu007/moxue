package com.allient.folio

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView

/** The preview never changes the live page. Its host applies a single checked replacement. */
@Composable
internal fun BoxScope.StickerControls(view: InkCanvasView?, page: NotebookPage, selected: String?, replace: (InkImage) -> Unit) {
    if (view == null || selected == null) return
    val image = page.images.firstOrNull { it.id == selected && view.editable(it.layerId) } ?: return
    if (image.gaps.isNotEmpty() || image.layerId == TEMPLATE_LAYER || image.isPaperBackdrop()) return
    key(view, page.id, image) {
        var preview by remember { mutableStateOf<StickerCropView?>(null) }
        val crop = preview
        fun commit(next: InkImage) {
            preview = null
            if (next != image && view.isAttachedToWindow && view.editable(image.layerId) &&
                !view.writing && !view.hasPendingEdits && view.images.contains(image)) replace(next)
        }
        if (crop != null) {
            BackHandler { preview = null }
            AndroidView(factory = { crop }, modifier = Modifier.fillMaxSize().testTag("sticker-crop-preview"))
        }
        Surface(Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp), shape = RoundedCornerShape(24.dp),
            color = FolioColors.Surface, shadowElevation = 3.dp) {
            Row {
                if (crop == null) {
                    TextButton({
                        view.flushInput()
                        if (view.width > 0 && view.height > 0 && view.spaceImages[image.path] != null)
                            preview = StickerCropView(view, image)
                    }, modifier = Modifier.testTag("sticker-crop")) { Text("裁剪") }
                    TextButton({ commit(image.copy(transparentWhite = !image.transparentWhite)) },
                        modifier = Modifier.testTag("sticker-white")) { Text(if (image.transparentWhite) "恢复白底" else "去白底") }
                } else {
                    TextButton({ preview = null }) { Text("取消") }
                    TextButton({ crop.reset() }) { Text("重置") }
                    TextButton({ if (crop.current()) commit(crop.result) else preview = null }) { Text("完成") }
                }
            }
        }
    }
}

private class StickerCropView(private val paper: InkCanvasView, private val original: InkImage) : View(paper.context) {
    private val clip = android.graphics.Rect().also { rect ->
        paper.getLocalVisibleRect(rect)
        val at = IntArray(2).also(paper::getLocationInWindow)
        rect.offset(at[0], at[1])
    }
    private val sheet = paper.onScreen(RectF(0f, 0f, 1f, 1f))
    private val page = Offset(sheet.width(), sheet.height())
    private val fullWidth = original.width * page.x / (original.cropRight - original.cropLeft)
    private val fullHeight = original.height * page.y / (original.cropBottom - original.cropTop)
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val dp = resources.displayMetrics.density
    private var center = Offset.Zero
    private val visible = android.graphics.Rect()
    private var handle = -1
    private var start = Offset.Zero
    private var baseline = original
    var result = original
        private set

    fun current() = paper.onScreen(RectF(0f, 0f, 1f, 1f)) == sheet

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val at = IntArray(2).also(::getLocationInWindow)
        visible.set(clip)
        visible.offset(-at[0], -at[1])
        center = Offset(sheet.left - at[0] + (original.x + original.width / 2) * page.x,
            sheet.top - at[1] + (original.y + original.height / 2) * page.y)
    }

    private fun displayed(src: Rect) = Rect(if (original.flipX) 1 - src.right else src.left,
        if (original.flipY) 1 - src.bottom else src.top, if (original.flipX) 1 - src.left else src.right,
        if (original.flipY) 1 - src.top else src.bottom)
    private val unit = Rect(0f, 0f, 1f, 1f)
    private fun frame(source: Rect): Rect {
        val anchor = displayed(ImageStickerEngine.source(original)).center
        fun pixel(p: Offset) = center + Offset((p.x - anchor.x) * fullWidth, (p.y - anchor.y) * fullHeight)
        val part = displayed(source)
        return Rect(pixel(part.topLeft), pixel(part.bottomRight))
    }
    fun reset() {
        result = ImageStickerEngine.reframe(original, unit, page, paper.infiniteCanvas)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val save = canvas.save()
        canvas.clipRect(visible)
        canvas.rotate(original.rotation, center.x, center.y)
        val full = frame(unit)
        paper.spaceImages[original.path]?.let { bitmap ->
            val level = canvas.save()
            canvas.scale(if (original.flipX) -1f else 1f, if (original.flipY) -1f else 1f, full.center.x, full.center.y)
            canvas.drawBitmap(bitmap, null, RectF(full.left, full.top, full.right, full.bottom), bitmapPaint)
            canvas.restoreToCount(level)
        }
        StickerDrawing.handles(canvas, full, frame(ImageStickerEngine.source(result)), dp, pen)
        canvas.restoreToCount(save)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val p = center + (Offset(event.x, event.y) - center).turned(-original.rotation)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                baseline = result
                start = p
                val box = frame(ImageStickerEngine.source(result))
                fun distance(i: Int) = (box.center * 2f - box.opposite(i) - p).getDistance()
                handle = (0..7).minBy { distance(it) }.takeIf { distance(it) <= 28f * dp } ?: -1
            }
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> if (handle >= 0) {
                result = ImageStickerEngine.crop(baseline, handle, p - start, page, paper.infiniteCanvas)
                if (event.actionMasked == MotionEvent.ACTION_UP) handle = -1
                invalidate()
            }
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> {
                if (handle >= 0) result = baseline
                handle = -1
                invalidate()
            }
        }
        return true
    }
}
