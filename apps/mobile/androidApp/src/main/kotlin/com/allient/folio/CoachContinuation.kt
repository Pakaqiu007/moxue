package com.allient.folio

import android.graphics.Paint
import java.io.File
import kotlin.math.max
import kotlin.math.min

/** Keep the selected question as the anchor. Only follow connected rows of real
 * handwriting below it in the same column. Page content, never the overlay, is used. */
internal fun continuationBounds(anchor: InkRect, aspect: Float, strokes: List<InkRect>,
                                obstacles: List<InkRect>, uncertain: () -> Unit = {}): InkRect {
    val unit = aspect.coerceAtLeast(.1f)
    val margin = .009f / unit
    val bottomLimit = min(1f, obstacles.asSequence().filter {
        it.top >= anchor.bottom - .001f && it.left < anchor.right && it.right > anchor.left
    }.minOfOrNull { it.top - .002f/unit } ?: 1f)
    var bottom = anchor.bottom
    val gap = (.085f / unit).coerceAtMost(.11f)
    // A large break before another handwritten line may be a new question.
    // Estimate handwriting height from actual strokes, ignoring dots and rules.
    val heights = strokes.filter { it.left < anchor.right && it.right > anchor.left &&
        it.bottom >= anchor.top && it.height * unit in .009f.. .07f }.map { it.height }.sorted()
    val typical = heights.getOrNull(heights.size / 2) ?: .025f / unit
    val rowGap = (typical * 1.65f).coerceIn(.045f / unit, .075f / unit)
    for (r in strokes.sortedBy { it.top }) {
        if (r.bottom <= bottom || r.left >= anchor.right || r.right <= anchor.left) continue
        if (r.top > bottom + gap || r.bottom > bottomLimit) break
        if (r.left < anchor.left - .015f || r.right > anchor.right + .015f || r.height > 2*gap) continue
        if (r.top > bottom + rowGap) {
            uncertain()
            break
        }
        bottom = max(bottom,r.bottom)
    }
    return if (bottom <= anchor.bottom) anchor else anchor.copy(bottom=min(bottomLimit,bottom+margin))
}

internal fun nextStepArea(page: NotebookPage, anchor: InkRect, aspect: Float, dir: File,
                          viewport: InkRect, uncertain: () -> Unit = {}): InkRect {
    require(anchor.clip(viewport) == anchor)
    if (anchor.bottom == viewport.bottom) return anchor
    val visible = page.layers.filter { it.visible }.mapTo(hashSetOf()) { it.id }
    val strokes = writingStrokes(page).mapNotNull { s ->
        if (s.points.isEmpty() || s.layerId !in visible) return@mapNotNull null
        val b = s.bounds
        val pad = (s.width / 1200f).coerceAtLeast(.0005f)
        InkRect(b.left-pad,b.top-pad/aspect,b.right+pad,b.bottom+pad/aspect).clip(viewport)
    }
    if (strokes.none { it.bottom > anchor.bottom && it.left < anchor.right && it.right > anchor.left }) return anchor
    val stops = mutableListOf<InkRect>()
    val measure = Paint(Paint.ANTI_ALIAS_FLAG)
    page.texts.filter { it.layerId in visible }.forEach { t -> measureCoachText(t,aspect,measure) { stops += it } }
    page.blocks.filter { it.layerId in visible && it.width>0 && it.height>0 }.forEach {
        stops += InkRect(it.x,it.y,it.x+it.width,it.y+it.height)
    }
    for (img in page.images) {
        if (img.layerId !in visible || img.width <= 0 || img.height <= 0 ||
            img.x >= anchor.right || img.x+img.width <= anchor.left || img.y+img.height <= anchor.bottom) continue
        if (img.rotation!=0f || img.flipX || img.flipY) return anchor
        if (img.y >= anchor.bottom) {
            stops += InkRect(img.x,img.y,img.x+img.width,img.y+img.height)
            continue
        }
        val bmp = NotebookImageStore.get(img.path,dir,true,NotebookImageStore.edgeFor(page.images.size)) ?: return anchor
        if (bmp.isRecycled || bmp.width>4096 || bmp.height>4096 ||
            android.os.Build.VERSION.SDK_INT>=26 && bmp.config==android.graphics.Bitmap.Config.HARDWARE) return anchor
        scanCachedPdfInkBands(bmp,img,{r -> ScreenRect(r.left*1200,r.top*1200,r.right*1200,r.bottom*1200)},true)
            .forEach { r -> stops += InkRect(r.left/1200,r.top/1200,r.right/1200,r.bottom/1200) }
    }
    return continuationBounds(anchor,aspect,strokes,stops,uncertain).clip(viewport) ?: anchor
}

/** Memory only. Keep the successful capture, never a pending or failed attempt.
 * The anchor stays in document coordinates. Compare only ink in the candidate crop. */
internal class CoachScan(
    val question: InkQuestion,
    val anchor: InkRect,
    private val ink: List<InkStroke>,
    val history: List<String> = emptyList(),
    val changedRow: Int? = null,
) {
    val continuing get() = history.isNotEmpty()

    fun updated(sheet: InkSheet, shown: List<String>): CoachScan? {
        require(sheet.version.question == question && shown.isNotEmpty())
        if (sheet.strokes == ink) return null
        val before = ink.associateBy { it.id }
        val changed = sheet.strokes.filter { it != before[it.id] }.mapTo(hashSetOf()) { it.id }
        val line = sheet.steps.filter { row -> row.strokeIds.any { it in changed } }.maxByOrNull { it.lastOrder }
        val row = line?.let { ((it.bounds.centerY - sheet.area.top) * 100f / sheet.area.height).toInt().coerceIn(0,100) }
        return CoachScan(question, anchor, sheet.strokes, (history + shown).takeLast(8), row)
    }
}
