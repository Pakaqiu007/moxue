package com.allient.folio

/**
 * An opening in a sheet or an image. Both numbers are fractions of the ORIGINAL height.
 * The source row never changes, even after inserting a second time above or inside a gap.
 * Ordinary objects use the usual fractions of the current sheet instead.
 */
data class PaperGap(val row: Double, val amount: Double)

const val MAX_PAPER_SCALE = 3.0
const val MAX_PAPER_GAPS = 128

fun List<PaperGap>.expandedHeight(): Double = 1.0 + sumOf { it.amount }

fun List<PaperGap>.validPaperGaps(maxScale: Double): Boolean =
    size <= MAX_PAPER_GAPS && expandedHeight() <= maxScale &&
        all { it.row in 0.0..1.0 && it.amount > 0.0 } &&
        indices.all { it == 0 || this[it - 1].row < this[it].row }

/** [at] and [extra] are fractions of the currently visible, already expanded surface. */
fun List<PaperGap>.openSpace(at: Double, extra: Double): List<PaperGap> {
    require(at in 0.0..1.0 && extra > 0.0 && extra.isFinite())
    val scale = expandedHeight()
    var row = at * scale
    for (gap in this) {
        if (row < gap.row) break
        if (row <= gap.row + gap.amount) {
            return map { if (it === gap) gap.copy(amount = gap.amount + extra * scale) else it }
        }
        row -= gap.amount
    }
    return (this + PaperGap(row.coerceIn(0.0, 1.0), extra * scale)).sortedBy { it.row }
}

/** Visit each remaining source band once. Its destination is [start + shift, end + shift]. */
inline fun List<PaperGap>.forEachBand(draw: (start: Float, end: Float, shift: Float) -> Unit) {
    var last = 0.0
    var shift = 0.0
    for (gap in this) {
        if (last < gap.row) draw(last.toFloat(), gap.row.toFloat(), shift.toFloat())
        last = gap.row
        shift += gap.amount
    }
    if (last < 1.0) draw(last.toFloat(), 1f, shift.toFloat())
}

fun InkImage.inOpening(localY: Float): Boolean {
    if (gaps.isEmpty()) return false
    var row = localY * gaps.expandedHeight()
    for (gap in gaps) {
        if (row < gap.row) return false
        if (row < gap.row + gap.amount) return true
        row -= gap.amount
    }
    return false
}

/** Recover a fitted image's unextended frame, including insertions in letterbox margins. */
internal fun NotebookPage.originalFrame(image: InkImage): InkImage {
    if (gaps.isEmpty()) return image
    var top = image.y.toDouble() * heightScale
    for (gap in gaps) if (top >= gap.row + gap.amount - .000001) top -= gap.amount
    val h = image.height * heightScale / image.gaps.expandedHeight()
    return image.copy(y = top.toFloat().coerceIn(0f, 1f), height = h.toFloat().coerceAtMost(1f), gaps = emptyList())
}

/** Existing Android PDF imports are centred and fit exactly one dimension. */
fun NotebookPage.isFittedPicture(image: InkImage): Boolean {
    val base = originalFrame(image)
    fun centred(start: Float, size: Float) = kotlin.math.abs(start - (1f - size) / 2f) < .001f
    return (base.width > .999f || base.height > .999f) && centred(base.x, base.width) && centred(base.y, base.height)
}

/** A replacement template should respect the same cuts as the template it replaces. */
internal fun NotebookPage.placeTemplate(image: InkImage): InkImage {
    if (gaps.isEmpty() || image.height <= 0f) return image
    val top = image.y.toDouble()
    val offset = gaps.sumOf { if (it.row <= top) it.amount else 0.0 }
    val holes = gaps.filter { it.row > top && it.row < top + image.height }.map {
        val row = (it.row - top) / image.height
        PaperGap(if (image.flipY) 1.0 - row else row, it.amount / image.height)
    }.sortedBy { it.row }
    return image.copy(y = ((top + offset) / heightScale).toFloat(),
        height = (image.height * holes.expandedHeight() / heightScale).toFloat(), gaps = holes)
}

val InkText.cardHeightFraction: Float
    get() = (.055f * (size / 22f)).coerceIn(.035f, .16f) * cardScale
