package com.allient.folio

import android.graphics.Bitmap
import android.graphics.Color
import kotlin.math.max
import kotlin.math.min

internal fun collectStrokeBandObstacles(
    page: NotebookPage,
    visibleLayers: Set<String>,
    skipStrokeIds: Set<String>,
    docToRef: (InkRect) -> ScreenRect,
): List<ScreenRect> {
    val raw = mutableListOf<ScreenRect>()
    for (s in page.strokes) {
        if (s.layerId !in visibleLayers || s.id in skipStrokeIds || s.points.isEmpty()) continue
        var l = Float.POSITIVE_INFINITY
        var t = Float.POSITIVE_INFINITY
        var r = Float.NEGATIVE_INFINITY
        var b = Float.NEGATIVE_INFINITY
        for (p in s.points) {
            if (p.x < l) l = p.x
            if (p.y < t) t = p.y
            if (p.x > r) r = p.x
            if (p.y > b) b = p.y
        }
        if (l.isFinite() && t.isFinite()) {
            raw += docToRef(InkRect(l, t, max(r, l + 0.006f), max(b, t + 0.006f)))
        }
    }
    if (raw.size <= 24) return raw
    // Merge horizontally adjacent strokes on the same line into compact word/line bands.
    val sorted = raw.sortedBy { it.top }
    val merged = mutableListOf<ScreenRect>()
    val padX = 14f * SkydiveCoachPainter.REF_DP
    val padY = 6f * SkydiveCoachPainter.REF_DP
    for (r in sorted) {
        var combined = false
        for (idx in merged.lastIndex downTo max(0, merged.size - 8)) {
            val m = merged[idx]
            if (r.top <= m.bottom + padY && r.bottom >= m.top - padY &&
                r.left <= m.right + padX && r.right >= m.left - padX
            ) {
                merged[idx] = ScreenRect(min(m.left, r.left), min(m.top, r.top), max(m.right, r.right), max(m.bottom, r.bottom))
                combined = true
                break
            }
        }
        if (!combined) merged += r
    }
    return merged
}

/** Read only already decoded pages. Keep spaces between columns free for a short annotation.
 * Normalize before applying paper gaps, which are not pixels in the source bitmap.
 */
internal fun scanCachedPdfInkBands(
    bmp: Bitmap,
    img: InkImage,
    docToRef: (InkRect) -> ScreenRect,
    precise: Boolean = false,
): List<ScreenRect> {
    if (bmp.isRecycled || (android.os.Build.VERSION.SDK_INT >= 26 && bmp.config == Bitmap.Config.HARDWARE)) return emptyList()
    val w = bmp.width
    val h = bmp.height
    if (w < 4 || h < 4 || w > 4096 || h > 4096) return emptyList()
    // Short corrections need enough vertical resolution to keep adjacent lines apart.
    val cols = min(if (precise) 144 else 72, w)
    val rows = min(if (precise) 416 else 166, h)
    val pixels = IntArray(w)
    val used = IntArray(cols)
    val out = ArrayList<ScreenRect>()
    val stride = max(1, w / 780)
    for (row in 0 until rows) {
        val top = row * h / rows
        val end = (row + 1) * h / rows
        used.fill(0)
        for (y in top until end step max(1, (end - top) / 4)) {
            bmp.getPixels(pixels, 0, w, 0, y, w, 1)
            for (x in 0 until w step stride) {
                val c = pixels[x]
                if (Color.alpha(c) >= 64 && Color.red(c) + 2 * Color.green(c) + Color.blue(c) <= 760)
                    used[x * cols / w]++
            }
        }
        var start = -1
        for (i in 0..cols) {
            if (i < cols && used[i] >= (if (precise) 1 else 2)) {
                if (start < 0) start = i
            } else if (start >= 0) {
                val run = InkRect(
                    img.x + img.width * start / cols, img.y + img.height * row / rows,
                    img.x + img.width * i / cols, img.y + img.height * (row + 1) / rows,
                )
                img.forPrintedBands(run) { out += docToRef(it).expand(if (precise) 0.8f else 1.5f) }
                start = -1
            }
        }
    }
    return out
}
