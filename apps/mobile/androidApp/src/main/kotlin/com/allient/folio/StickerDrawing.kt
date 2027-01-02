package com.allient.folio

import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.RectF
import android.os.Build
import androidx.compose.ui.geometry.Rect

/** Cache filters and scratch per rendering thread. Never mutate the renderer's ordinary Paint. */
internal object StickerDrawing {
    private class Brushes {
        val light = ink(false)
        val dark = ink(true)
        val full = RectF()
        private fun ink(dark: Boolean) = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            val modern = Build.VERSION.SDK_INT >= 29
            if (modern) blendMode = if (dark) BlendMode.SCREEN else BlendMode.MULTIPLY
            colorFilter = ColorMatrixColorFilter(stickerMatrix(dark, modern))
        }
    }
    private val brushes = ThreadLocal.withInitial { Brushes() }

    fun draw(canvas: Canvas, bitmap: Bitmap, image: InkImage, dest: RectF, ordinary: Paint, dark: Boolean) {
        val paint = if (!image.transparentWhite) ordinary else if (dark) brushes.get()!!.dark else brushes.get()!!.light
        if (image.cropLeft == 0f && image.cropRight == 1f && image.cropTop == 0f && image.cropBottom == 1f) {
            canvas.drawBitmap(bitmap, null, dest, paint)
            return
        }
        // Equivalent to a fractional srcRect. Integer bitmap bounds would jump on a sampled thumbnail.
        val w = dest.width() / (image.cropRight - image.cropLeft)
        val h = dest.height() / (image.cropBottom - image.cropTop)
        val x = dest.left - w * image.cropLeft
        val y = dest.top - h * image.cropTop
        val src = brushes.get()!!.full.apply { set(x, y, x + w, y + h) }
        val save = canvas.save()
        canvas.clipRect(dest)
        canvas.drawBitmap(bitmap, null, src, paint)
        canvas.restoreToCount(save)
    }

    /** Call in the already turned image frame. Handles are screen sized even on a zoomed sheet. */
    fun handles(canvas: Canvas, frame: Rect, crop: Rect, dp: Float, paint: Paint) {
        val save = canvas.save()
        canvas.clipRect(frame.left, frame.top, frame.right, frame.bottom)
        if (Build.VERSION.SDK_INT >= 26) canvas.clipOutRect(crop.left, crop.top, crop.right, crop.bottom)
        else @Suppress("DEPRECATION") canvas.clipRect(crop.left, crop.top, crop.right, crop.bottom, android.graphics.Region.Op.DIFFERENCE)
        canvas.drawColor(0x88000000.toInt())
        canvas.restoreToCount(save)
        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        val dx = minOf(10 * dp, crop.width / 8f)
        val dy = minOf(10 * dp, crop.height / 8f)
        for (outer in listOf(true, false)) {
            paint.color = if (outer) 0x99000000.toInt() else Color.WHITE
            paint.strokeWidth = if (outer) 3 * dp else dp
            canvas.drawRect(crop.left, crop.top, crop.right, crop.bottom, paint)
            paint.strokeWidth = if (outer) 6 * dp else 4 * dp
            for (i in 0..7) {
                val p = crop.opposite(i)
                if (i !in 4..5) canvas.drawLine(maxOf(crop.left, p.x - dx), p.y, minOf(crop.right, p.x + dx), p.y, paint)
                if (i !in 6..7) canvas.drawLine(p.x, maxOf(crop.top, p.y - dy), p.x, minOf(crop.bottom, p.y + dy), paint)
            }
        }
    }
}

/** White at >=245 becomes the neutral blend color. Older Android uses luma knock-out:
 * alpha never increases, including in an already transparent PNG. */
internal fun stickerMatrix(dark: Boolean, modern: Boolean): FloatArray {
    val gain = 255f / 245f
    val scale = if (dark) -gain * .9f else gain
    val bias = if (dark) 255f * .9f else 0f
    val remove = if (modern) 0f else -gain
    return floatArrayOf(
        scale, 0f, 0f, 0f, bias,
        0f, scale, 0f, 0f, bias,
        0f, 0f, scale, 0f, bias,
        .2126f * remove, .7152f * remove, .0722f * remove, 1f, 0f,
    )
}
