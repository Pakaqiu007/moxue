package com.allient.folio

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal data class InkViewport(val x: Float, val y: Float, val width: Float, val height: Float) {
    init { require(width > 0 && height > 0) }
    fun project(rect: InkRect) = InkRect(x + rect.left * width, y + rect.top * height,
        x + rect.right * width, y + rect.bottom * height)
    fun document(rect: InkRect) = InkRect((rect.left - x) / width, (rect.top - y) / height,
        (rect.right - x) / width, (rect.bottom - y) / height)
}

internal fun CanvasHintOverlay.project(current: InkVersion, viewport: InkViewport) =
    if (box.version == current && !box.regionOnly) viewport.project(box.bounds) else null

private fun InkRect.union(b: InkRect) = InkRect(min(left,b.left), min(top,b.top), max(right,b.right), max(bottom,b.bottom))
internal fun InkRect.clip(b: InkRect): InkRect? {
    val l = max(left,b.left)
    val t = max(top,b.top)
    val r = min(right,b.right)
    val d = min(bottom,b.bottom)
    return if (r > l && d > t) InkRect(l,t,r,d) else null
}
private fun InkRect.expand(padX: Float, padY: Float) = InkRect(left - padX, top - padY, right + padX, bottom + padY)

/** Exact 1:1 layout for region rendering. Optional outer ruler padding NEVER alters inner content geometry. */
internal data class InkRegionLayout(
    val totalWidth: Int,
    val totalHeight: Int,
    val contentLeft: Int,
    val contentTop: Int,
    val contentWidth: Int,
    val contentHeight: Int,
    val hasRuler: Boolean,
) {
    companion object {
        const val RULER_TOP = 28
        const val RULER_LEFT = 28
        const val RULER_RIGHT = 8
        const val RULER_BOTTOM = 8
    }
}

internal data class InkSheet(
    val version: InkVersion,
    val area: InkRect,
    val aspect: Float,
    val strokes: List<InkStroke>,
    val steps: List<InkStepBox>,
    val page: NotebookPage? = null,
    val hasContent: Boolean = steps.isNotEmpty(),
    val contentDigest: Long = 0L,
) {
    fun select(action: InkAction) = if (action == InkAction.CHECK) steps else
        steps.sortedByDescending { it.lastOrder }.take(2).sortedBy { it.step }

    fun selectedInk(steps: List<InkStepBox>): List<InkStroke> {
        val ids = steps.flatMapTo(hashSetOf()) { it.strokeIds }
        return strokes.filter { it.id in ids }
    }

    /** Compute 1:1 faithful pixel geometry for [area] at [aspect], adding ruler padding strictly outside inner content. */
    fun regionLayout(maxEdgePx: Int = 1680, withRuler: Boolean = false): InkRegionLayout {
        val regionW = area.width.coerceAtLeast(1e-4f)
        val regionH = (area.height * aspect).coerceAtLeast(1e-4f)
        val longSide = max(regionW, regionH)
        val shortSide = min(regionW, regionH)
        // Thin horizontal/vertical strips (e.g. a 1-2 line math fill-in-the-blank at 0.78 x 0.08 of a page)
        // lose tiny subscripts like dy|_{x=1} if capped to 1400px wide (~180px tall). Boost up to 2000px so
        // the shorter axis stays crisp while keeping exact 1:1 aspect ratio.
        val minShortPx = 320f
        val boostedMax = if (shortSide / longSide * maxEdgePx < minShortPx) {
            min(2000f, (minShortPx * longSide / shortSide)).roundToInt()
        } else maxEdgePx
        val targetMax = max(maxEdgePx, boostedMax).coerceIn(256, 2000)
        val scale = targetMax / longSide
        val cw = (regionW * scale).roundToInt().coerceIn(48, targetMax)
        val ch = (regionH * scale).roundToInt().coerceIn(48, targetMax)
        val padL = if (withRuler) InkRegionLayout.RULER_LEFT else 0
        val padT = if (withRuler) InkRegionLayout.RULER_TOP else 0
        val padR = if (withRuler) InkRegionLayout.RULER_RIGHT else 0
        val padB = if (withRuler) InkRegionLayout.RULER_BOTTOM else 0
        return InkRegionLayout(
            totalWidth = cw + padL + padR,
            totalHeight = ch + padT + padB,
            contentLeft = padL,
            contentTop = padT,
            contentWidth = cw,
            contentHeight = ch,
            hasRuler = withRuler,
        )
    }

    /**
     * Map a normalized [0..1] box in region space to a document [InkRect], gently snapping to
     * nearby handwritten strokes when coherent, and falling back cleanly to the exact mapped box.
     */
    fun resolveBox(box: NormalizedBox, step: Int = 1): InkStepBox {
        val exact = box.toDocumentRect(area)
        if (strokes.isEmpty()) return InkStepBox(version, step, exact, emptyList(), step)

        val padX = area.width * 0.015f
        val padY = area.height * 0.015f
        val search = exact.expand(padX, padY)
        val matched = mutableListOf<Pair<InkStroke, InkRect>>()
        for (s in strokes) {
            val b = s.bounds
            val strokeRect = InkRect(
                b.left,
                b.top,
                max(b.right, b.left + 0.001f),
                max(b.bottom, b.top + 0.001f),
            )
            // Skip oversized framing/divider strokes much larger than the target box.
            if (strokeRect.width > max(exact.width * 2.2f, area.width * 0.45f) &&
                strokeRect.height > max(exact.height * 2.2f, area.height * 0.25f)) continue
            val inter = strokeRect.clip(search) ?: continue
            val strokeArea = strokeRect.width * strokeRect.height
            val overlapRatio = (inter.width * inter.height) / strokeArea
            if (overlapRatio >= 0.45f) matched += s to strokeRect
        }

        if (matched.isEmpty()) return InkStepBox(version, step, exact, emptyList(), step)

        // Padding is for missed tips and dots. It must never merge the next line into
        // a correction or report stroke ids from a line we did not actually mark.
        val ids = matched.mapTo(hashSetOf()) { it.first.id }
        val rows = steps.filter { line -> line.strokeIds.any { it in ids } }
        if (rows.size > 1) {
            val nearest = rows.minBy { abs(it.bounds.centerY - exact.centerY) }
            val sameLine = rows.filter { line ->
                val a = line.bounds
                val b = nearest.bounds
                min(a.bottom,b.bottom) - max(a.top,b.top) >= min(a.height,b.height) * .35f
            }.flatMapTo(hashSetOf()) { it.strokeIds }
            matched.removeAll { it.first.id !in sameLine }
        }
        val union = matched.map { it.second }.reduce { a, b -> a.union(b) }
        val maxW = max(exact.width * 1.6f, area.width * 0.14f)
        val maxH = max(exact.height * 1.6f, area.height * 0.09f)
        val exactCx = (exact.left + exact.right) * 0.5f
        val exactCy = (exact.top + exact.bottom) * 0.5f
        val unionCx = (union.left + union.right) * 0.5f
        val unionCy = (union.top + union.bottom) * 0.5f
        val closeEnough = union.width <= maxW && union.height <= maxH &&
            abs(unionCx - exactCx) <= max(exact.width * 0.65f, area.width * 0.08f) &&
            abs(unionCy - exactCy) <= max(exact.height * 0.65f, area.height * 0.06f)

        val finalRect = if (closeEnough) {
            val breatheX = area.width * 0.006f
            val breatheY = area.height * 0.006f
            union.expand(breatheX, breatheY).clip(area) ?: exact
        } else exact

        return InkStepBox(version, step, finalRect, matched.map { it.first.id }, step)
    }
}

private data class Segment(val ink: InkStroke, val rect: InkRect, val time: Long?)
private class Line(val first: Segment, var lastOrder: Int) {
    var rect = first.rect
    var end = first.time?.plus(first.ink.points.last().elapsedMillis.coerceIn(0,60000))
    val ids = mutableListOf(first.ink.id)

    fun score(part: Segment, unit: Float, aspect: Float): Float? {
        val b = part.rect
        val dy = abs(rect.top + rect.bottom - b.top - b.bottom) * .5f
        val dx = max(0f, max(rect.left - b.right, b.left - rect.right)) / aspect
        val paused = part.time?.let { start -> end?.let { start - it > 2400 } } == true
        // A dot or a returned edit inside an existing line belongs to that line even after a pause.
        val tolerance = max(unit * .53f, max(rect.height, b.height) * .58f)
        if (dy > tolerance || dx > unit * (if (paused) 1.4f else 5f)) return null
        if (paused && dy > unit * .38f && dx > 0f) return null
        return dy + dx * .18f
    }
}

/** Keep ink already included in a confirmed question crop out of every answer (including offline). */
internal fun NotebookPage.stemInkIds(rect: InkRect): Set<String> =
    strokes.filter { stroke ->
        val b = stroke.bounds
        b.right >= rect.left && b.left <= rect.right && b.bottom >= rect.top && b.top <= rect.bottom
    }.mapTo(hashSetOf()) { it.id }

private fun intersectsArea(x: Float, y: Float, w: Float, h: Float, area: InkRect): Boolean {
    val r = x + w.coerceAtLeast(0.01f)
    val b = y + h.coerceAtLeast(0.01f)
    return r >= area.left && x <= area.right && b >= area.top && y <= area.bottom
}

private fun textBoundsIntersects(t: InkText, area: InkRect): Boolean {
    if (t.text.isBlank()) return false
    val lines = t.text.count { it == '\n' } + 1
    val approxW = if (t.boxWidth > 0f) t.boxWidth else (t.text.length.coerceAtMost(40) * t.size / 600f).coerceIn(0.04f, 0.85f)
    val approxH = (lines * t.size * 1.4f / 600f).coerceIn(0.025f, 0.85f)
    // drawText draws baseline at t.y, so span slightly above and below t.y
    val top = t.y - (t.size / 600f).coerceAtLeast(0.015f)
    return intersectsArea(t.x, top, approxW, approxH, area)
}

private fun computeRegionDigest(
    page: NotebookPage,
    visibleLayers: Set<String>,
    area: InkRect,
    strokes: List<InkStroke>,
): Pair<Boolean, Long> {
    var hash = 1469598103934665603L
    fun mix(v: Long) { hash = (hash xor v) * 1099511628211L }
    fun mixStr(s: String) { for (ch in s) mix(ch.code.toLong()) }
    fun mixF(f: Float) = mix(f.toBits().toLong())

    mixStr(page.paperColor)
    mixStr(page.template)
    for (gap in page.gaps) { mix(gap.row.toBits()); mix(gap.amount.toBits()) }
    var hasAny = strokes.isNotEmpty()

    for (s in strokes) {
        mixStr(s.id)
        mix(s.color.toLong())
        mixF(s.width)
        mix(s.points.size.toLong())
        val first = s.points.firstOrNull()
        val last = s.points.lastOrNull()
        if (first != null) { mixF(first.x); mixF(first.y) }
        if (last != null) { mixF(last.x); mixF(last.y) }
    }
    for (t in page.texts) {
        if (t.layerId !in visibleLayers || !textBoundsIntersects(t, area)) continue
        hasAny = true
        mixStr(t.id); mixStr(t.text); mixF(t.x); mixF(t.y); mixF(t.size); mix(t.color.toLong())
        mixF(t.boxWidth); mixF(t.rotation); mixF(t.cardScale); mixStr(t.alignment)
    }
    for (img in page.images) {
        if (img.layerId !in visibleLayers || !intersectsArea(img.x, img.y, img.width, img.height, area)) continue
        hasAny = true
        mixStr(img.id); mixStr(img.path); mixF(img.x); mixF(img.y); mixF(img.width); mixF(img.height); mixF(img.rotation)
        for (gap in img.gaps) { mix(gap.row.toBits()); mix(gap.amount.toBits()) }
    }
    for (blk in page.blocks) {
        if (blk.layerId !in visibleLayers || !intersectsArea(blk.x, blk.y, blk.width, blk.height, area)) continue
        if (blk.kind == InkBlock.Cover) {
            mixStr(blk.id); mixF(blk.x); mixF(blk.y); mixF(blk.width); mixF(blk.height)
            continue
        }
        hasAny = true
        mixStr(blk.id); mixStr(blk.kind); mixStr(blk.text); mixF(blk.x); mixF(blk.y); mixF(blk.width); mixF(blk.height)
    }
    return hasAny to hash
}

/** Older undated ink stays in page order. elapsedMillis restarts per stroke. */
internal fun inkSheet(
    version: InkVersion, page: NotebookPage, area: InkRect, aspect: Float,
    startedMs: Map<String,Long> = emptyMap(),
    stemInk: Set<String> = emptySet(),
): InkSheet {
    require(version.question.pageId == page.id && aspect.isFinite() && aspect > 0f)
    val layers = page.layers.filter { it.visible }.mapTo(hashSetOf()) { it.id }
    val parts = writingStrokes(page).filter { it.layerId in layers && it.id !in stemInk }.mapNotNull { ink ->
        val bounds = ink.bounds
        val pad = (ink.width / 1200f).coerceAtLeast(.0005f)
        val rect = InkRect(bounds.left - pad, bounds.top - pad / aspect, bounds.right + pad, bounds.bottom + pad / aspect)
        rect.clip(area)?.let { Segment(ink,it,startedMs[ink.id]) }
    }
    require(parts.distinctBy { it.ink.id }.size == parts.size)
    val ordered = parts.sortedBy { it.time ?: Long.MIN_VALUE }
    val heights = ordered.map { it.rect.height }.filter { it >= .004f }.sorted()
    val unit = (heights.getOrNull(heights.size / 2) ?: .018f).coerceIn(.012f,.055f)
    val lines = mutableListOf<Line>()
    ordered.forEachIndexed { i, part ->
        var best: Line? = null
        var distance = Float.MAX_VALUE
        for (line in lines) {
            val cost = line.score(part,unit,aspect) ?: continue
            if (cost < distance) { best = line; distance = cost }
        }
        if (best == null) lines.add(Line(part,i)) else {
            best.rect = best.rect.union(part.rect)
            best.lastOrder = i
            best.ids.add(part.ink.id)
            best.end = part.time?.plus(part.ink.points.last().elapsedMillis.coerceIn(0,60000))
        }
    }
    val steps = lines.sortedWith(compareBy({ it.rect.top },{ it.rect.left })).mapIndexed { i,line ->
        InkStepBox(version, i + 1, line.rect, line.ids.toList(), line.lastOrder)
    }
    val orderedStrokes = ordered.map { it.ink }
    val (hasAny, digest) = computeRegionDigest(page, layers, area, orderedStrokes)
    return InkSheet(version, area, aspect, orderedStrokes, steps, page, hasAny, digest)
}

internal data class InkStrip(val box: InkStepBox, val viewport: InkViewport, val top: Int, val height: Int)
internal data class InkCrop(val width: Int, val height: Int, val strips: List<InkStrip>) {
    companion object { const val MARGIN = 52 }
}

/** Legacy strip stacker retained only for backward-compatible step-number tests. */
internal fun InkSheet.crop(selected: List<InkStepBox>): InkCrop {
    require(selected.size in 1..32 && selected.all { it in steps })
    val rect = selected.map { it.bounds }.reduce { a,b -> a.union(b) }
    val total = selected.sumOf { (it.bounds.height * aspect).toDouble() }.toFloat()
    val scale = minOf(3200f, 1460f / rect.width, (2400f - selected.size * 60f) / total)
    var y = 0
    val strips = selected.map { box ->
        val inkHeight = box.bounds.height * aspect * scale
        val h = max(48, ceil(inkHeight).toInt() + 16)
        val view = InkViewport(InkCrop.MARGIN + 8f - rect.left * scale,
            y + (h - inkHeight) * .5f - box.bounds.top * aspect * scale, scale, scale * aspect)
        InkStrip(box,view,y,h).also { y += h }
    }
    return InkCrop(ceil(rect.width * scale).toInt() + InkCrop.MARGIN + 16,y,strips)
}
