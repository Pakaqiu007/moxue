package com.allient.folio

import android.graphics.Paint
import android.graphics.RectF

/** The canvas uses a 600-unit horizontal reference and a baseline, not the text editor's box. */
internal fun measureCoachText(text: InkText, aspect: Float, paint: Paint, add: (InkRect) -> Unit) {
    if (text.text.isBlank()) return
    if (text.kind != "plain") {
        add(InkRect(text.x, text.y, text.x + text.boxWidth.coerceIn(.08f, 1f), text.y + text.cardHeightFraction))
        return
    }
    val h = 600f * aspect.coerceAtLeast(.01f)
    val x = text.x * 600f
    val y = text.y * h
    paint.typeface = InkTextTypefaces.typeface(text)
    paint.textSize = text.size
    val advance = paint.fontSpacing * text.lineSpacing.coerceIn(.6f, 2.5f)
    val metrics = paint.fontMetrics
    text.text.lineSequence().forEachIndexed { i, line ->
        val width = paint.measureText(line)
        if (width <= 0f) return@forEachIndexed
        val left = when (text.alignment) { "Center" -> x - width / 2; "End" -> x - width; else -> x }
        val row = RectF(left, y + i * advance + metrics.top, left + width, y + i * advance + metrics.bottom)
        val r = GroupSelection.turnedBounds(row, x, y, text.rotation, text.flipX, text.flipY)
        if (r.width() > 0f && r.height() > 0f) add(InkRect(r.left / 600f, r.top / h, r.right / 600f, r.bottom / h))
    }
}

/** Project printed ink through the same source bands as Canvas.drawPageImage. Blanks stay writable. */
internal inline fun InkImage.forPrintedBands(run: InkRect, add: (InkRect) -> Unit) {
    if (gaps.isEmpty() || height <= 0f) {
        add(run)
        return
    }
    val top = (run.top - y) / height
    val bottom = (run.bottom - y) / height
    val rawHeight = (height / gaps.expandedHeight()).toFloat()
    gaps.forEachBand { start, end, shift ->
        val beginY = y + (maxOf(start, top) + shift) * rawHeight
        val endY = y + (minOf(end, bottom) + shift) * rawHeight
        if (beginY < endY) add(InkRect(run.left, beginY, run.right, endY))
    }
}
