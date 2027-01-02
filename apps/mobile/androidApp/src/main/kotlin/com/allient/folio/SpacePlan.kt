package com.allient.folio

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * One immutable starting page, one calculation of lines to avoid, one edit on release.
 * The editor supplies measured text bounds (including rotated text). Include all layers:
 * a locked or temporarily hidden annotation must stay registered with the source row.
 */
internal class SpacePlan(
    val page: NotebookPage,
    aspect: Float,
    val infinite: Boolean = false,
    textBounds: (InkText) -> ClosedFloatingPointRange<Float>,
) {
    internal val forbidden: List<ClosedFloatingPointRange<Float>>
    private val textTops = FloatArray(page.texts.size)
    fun textTop(index: Int) = textTops[index]

    init {
        require(aspect > 0 && aspect.isFinite())
        val spans = buildList {
            for (stroke in page.strokes) if (stroke.points.isNotEmpty()) {
                val pad = stroke.width / (600f * aspect)
                add((stroke.bounds.top - pad)..(stroke.bounds.bottom + pad))
            }
            for ((index, text) in page.texts.withIndex()) {
                val box = textBounds(text)
                textTops[index] = minOf(box.start, text.y)
                add(textTops[index]..maxOf(box.endInclusive, text.y))
            }
            for (block in page.blocks) add(block.y..(block.y + block.height))
            for (image in page.images) {
                if (isSheet(image)) continue
                val angle = Math.toRadians(image.rotation.toDouble())
                val half = (abs(cos(angle)) * image.height + abs(sin(angle)) * image.width / aspect).toFloat() / 2f
                val center = image.y + image.height / 2f
                add(minOf(image.y, center - half)..maxOf(image.y + image.height, center + half))
            }
        }
        // Merge overlaps once. A drag over a dense handwritten page never copies its points.
        val merged = mutableListOf<ClosedFloatingPointRange<Float>>()
        for (span in spans.sortedBy { it.start }) {
            val prev = merged.lastOrNull()
            if (prev == null || span.start > prev.endInclusive) merged += span
            else if (span.endInclusive > prev.endInclusive) merged[merged.lastIndex] = prev.start..span.endInclusive
        }
        forbidden = merged
    }

    // Imported PDF pages predate provenance flags. Use the same centred fit as canTakeTemplate.
    private fun isSheet(image: InkImage): Boolean =
        !infinite && image.rotation == 0f && image.height > 0f &&
            (image.gaps.isNotEmpty() || image.layerId == TEMPLATE_LAYER || page.isFittedPicture(image))

    /** A nearby legal edge, or no line. Never jump to the far side of a large drawing. */
    fun lineAt(at: Float, reach: Float): Float? {
        if (!at.isFinite() || (!infinite && at !in 0f..1f)) return null
        val i = forbidden.binarySearch { if (it.endInclusive <= at) -1 else 1 }.inv()
        val span = forbidden.getOrNull(i)?.takeIf { at > it.start } ?: return at
        return listOf(span.start, span.endInclusive).filter { (infinite || it in 0f..1f) && abs(it - at) <= reach }
            .minByOrNull { abs(it - at) }
    }

    /** [line] and [extra] are fractions of the old, displayed page. Invalid requests are atomic no-ops. */
    fun insert(line: Float, extra: Float): NotebookPage? {
        if (infinite || !extra.isFinite() || extra <= 0f || lineAt(line, 0f) != line) return null
        val gaps = page.gaps.openSpace(line.toDouble(), extra.toDouble())
        if (!gaps.validPaperGaps(MAX_PAPER_SCALE)) return null
        val scale = 1.0 + extra
        fun y(old: Float, below: Boolean = old >= line) =
            ((old.toDouble() + if (below) extra.toDouble() else 0.0) / scale).toFloat()
        fun shrink(old: Float) = (old / scale).toFloat()
        val images = page.images.map { image ->
            if (image.y < line && line < image.y + image.height && isSheet(image)) {
                val cut = ((line.toDouble() - image.y) / image.height).coerceIn(0.0, 1.0)
                val strips = image.gaps.openSpace(if (image.flipY) 1.0 - cut else cut, extra.toDouble() / image.height)
                if (!strips.validPaperGaps(4096.0)) return null
                image.copy(y = shrink(image.y), height = ((image.height.toDouble() + extra) / scale).toFloat(), gaps = strips)
            } else image.copy(y = y(image.y), height = shrink(image.height))
        }
        return page.copy(
            gaps = gaps,
            strokes = page.strokes.map { stroke ->
                val below = stroke.bounds.top >= line
                stroke.copy(points = stroke.points.map { it.copy(y = y(it.y, below)) })
            },
            texts = page.texts.mapIndexed { i, text ->
                text.copy(y = y(text.y, textTops[i] >= line),
                    cardScale = if (text.kind == "plain") text.cardScale else shrink(text.cardScale))
            },
            images = images,
            blocks = page.blocks.map { it.copy(y = y(it.y), height = shrink(it.height)) },
        )
    }
}

/** Remap a boxed coach region on insert, undo or redo. Removed blank-only regions have no content. */
internal fun InkRect.onResizedSheet(before: List<PaperGap>, after: List<PaperGap>): InkRect? {
    val old = before.associate { it.row to it.amount }
    val new = after.associate { it.row to it.amount }
    val row = (old.keys + new.keys).singleOrNull { old[it] != new[it] } ?: return null
    val edge = row + before.sumOf { if (it.row < row) it.amount else 0.0 }
    val removed = old[row] ?: 0.0
    val inserted = new[row] ?: 0.0
    fun move(y: Float, start: Boolean): Float {
        val d = y * before.expandedHeight() - edge
        val relative = when {
            removed == 0.0 && abs(d) < .000001 -> if (start) inserted else 0.0
            d <= 0.0 -> d
            d >= removed -> d - removed + inserted
            else -> d * inserted / removed
        }
        return ((edge + relative) / after.expandedHeight()).toFloat()
    }
    val t = move(top, true)
    val b = move(bottom, false)
    return if (b <= t) null else copy(top = t, bottom = b)
}
