package com.allient.folio

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF

/** Each band draws from the same rectangle. Fractional clip edges never round a source row away. */
internal inline fun Canvas.drawSpaceBands(
    gaps: List<PaperGap>, left: Float, top: Float, right: Float, bottom: Float,
    draw: (sourceHeight: Float) -> Unit,
) {
    val h = ((bottom - top) / gaps.expandedHeight()).toFloat()
    gaps.forEachBand { start, end, offset ->
        val save = save()
        translate(0f, offset * h)
        if (clipRect(left, top + start * h, right, top + end * h)) draw(h)
        restoreToCount(save)
    }
}

internal fun Canvas.drawPageImage(image: InkImage, bitmap: Bitmap, bounds: RectF, paint: Paint, dark: Boolean = false) {
    if (image.gaps.isEmpty()) {
        StickerDrawing.draw(this, bitmap, image, bounds, paint, dark)
        return
    }
    val source = RectF(bounds)
    drawSpaceBands(image.gaps, bounds.left, bounds.top, bounds.right, bounds.bottom) { h ->
        source.bottom = source.top + h
        StickerDrawing.draw(this, bitmap, image, source, paint, dark)
    }
}

internal fun Canvas.drawPaper(page: NotebookPage, w: Float, h: Float) {
    drawColor(PagePaper.argb(page.paperColor))
    if (page.template == "blank") return
    val target = AndroidPageCanvas(this)
    if (page.gaps.isEmpty()) drawPageTemplate(target, page.template, w, h, page.paperColor)
    else drawSpaceBands(page.gaps, 0f, 0f, w, h) { sourceHeight ->
        drawPageTemplate(target, page.template, w, sourceHeight, page.paperColor)
    }
}

/** Record only the visible sheet, once per gesture tool session. No page-sized bitmap or disk file. */
@androidx.annotation.RequiresApi(29)
internal class SpacePreview(width: Int, height: Int, draw: (Canvas) -> Unit) {
    private val node = android.graphics.RenderNode("Insert space")
    init {
        node.setPosition(0, 0, width, height)
        val canvas = node.beginRecording()
        try { draw(canvas) } finally { node.endRecording() }
    }
    val valid get() = node.hasDisplayList()
    fun draw(canvas: Canvas) = canvas.drawRenderNode(node)
    fun release() = node.discardDisplayList()
}
