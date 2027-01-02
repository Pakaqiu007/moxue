package com.allient.folio

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** All distances are in the painter's 1200-wide paper space, before pan/zoom. */
internal object CoachCheckMarks {
    enum class Shape { FRAME, UNDERLINE, LEFT, RIGHT }
    private fun overlapX(a: ScreenRect, b: ScreenRect) = min(a.right, b.right) - max(a.left, b.left)
    private fun overlapY(a: ScreenRect, b: ScreenRect) = min(a.bottom, b.bottom) - max(a.top, b.top)

    /** A run can bridge two pieces accumulated earlier, especially for x/y descenders.
     * Join only overlapping ink bands. Measured text rows stay separate.
     */
    fun joinFragments(bands: List<ScreenRect>): List<ScreenRect> {
        val joined = mutableListOf<ScreenRect>()
        for (r in bands.sortedBy { it.top }) {
            var row = r
            for (i in joined.lastIndex downTo max(0, joined.size - 24)) {
                val m = joined[i]
                if (overlapY(m, row) <= .5f || overlapX(m, row) < -12f) continue
                joined.removeAt(i)
                row = ScreenRect(min(m.left, row.left), min(m.top, row.top),
                    max(m.right, row.right), max(m.bottom, row.bottom))
            }
            joined += row
        }
        return joined
    }

    /** Never let a model box (or a prior stroke snap) stand in for actual ink. Unknown means text only.
     * Resolve a chain backwards so that only a confirmed following row can disambiguate its predecessor.
     * Independent errors do not claim rows on behalf of one another.
     */
    fun locate(
        overlays: List<CanvasHintOverlay>,
        rawByStep: Map<Int, ScreenRect>,
        rows: List<ScreenRect>,
        ink: List<ScreenRect>,
    ): Map<Int, ScreenRect> {
        val found = mutableMapOf<Int, ScreenRect>()
        val nextByRoot = mutableMapOf<Int, ScreenRect>()
        fun candidates(raw: ScreenRect) = rows.filter { r ->
            r.height in raw.height * .30f..raw.height * 1.45f &&
                overlapX(raw, r) >= min(raw.width, r.width) * .50f && overlapY(raw, r) > 0f
        }
        fun fits(raw: ScreenRect, r: ScreenRect) = r.width in raw.width * .48f..raw.width * 1.35f &&
            abs(raw.centerX - r.centerX) <= raw.width * .25f

        // Several boxes can all be displaced upwards. Require shared adjacent candidates,
        // consistent displacement, a clear width mismatch above and a matching final row.
        for (chain in overlays.sortedBy { it.box.step }.groupBy { it.dependsOnStep ?: it.box.step }.values) {
            if (chain.size < 3) continue
            val proposal = mutableMapOf<Int, ScreenRect>()
            var previous: ScreenRect? = null
            var shift = 0f
            for (o in chain) {
                val raw = rawByStep.getValue(o.box.step)
                val pair = candidates(raw).sortedBy { it.centerY }
                if (pair.size != 2) break
                val (above, row) = pair
                val dy = row.centerY - raw.centerY
                if (above.bottom > row.top || !fits(raw, row) || dy !in 0f..raw.height * .85f ||
                    ink.none { it.intersects(row) && it.intersects(raw) }) break
                if (previous == null) {
                    if (above.width <= raw.width * 1.85f) break
                    shift = dy
                } else if (above != previous || abs(dy - shift) > raw.height * .32f) break
                if (o == chain.last() && (overlapX(row, raw) < max(raw.width, row.width) * .72f ||
                        overlapY(row, raw) < row.height * .5f)) break
                proposal[o.box.step] = row
                previous = row
            }
            if (proposal.size == chain.size) found += proposal
        }
        for (o in overlays.sortedByDescending { it.box.step }) {
            val step = o.box.step
            if (step in found) continue
            val raw = rawByStep.getValue(step)
            val root = o.dependsOnStep ?: step
            val next = nextByRoot.remove(root)
            val candidates = candidates(raw)
            val strong = candidates.singleOrNull { r ->
                abs(raw.centerY - r.centerY) <= r.height * .38f &&
                    overlapY(raw, r) >= min(raw.height, r.height) * .55f &&
                    candidates.none { it != r && overlapY(raw, it) > min(raw.height, it.height) * .15f }
            }
            val line = strong ?: candidates.singleOrNull { r ->
                // An equally plausible adjacent row without supporting evidence is not a target.
                if (next == null || !fits(raw, r) || r.bottom > next.top ||
                    next.top - r.bottom > 2f * max(r.height, next.height) || overlapX(r, next) <= 0f ||
                    abs(raw.centerY - r.centerY) > raw.height * .92f) return@singleOrNull false
                val other = candidates.singleOrNull { it != r } ?: return@singleOrNull false
                // Either the other candidate already belongs to the next correction, or it is
                // a substantially wider preceding expression and the short row ends just before next.
                (overlapY(other, next) > min(other.height, next.height) * .6f &&
                    overlapX(other, next) > 0f && overlapY(r, raw) >= r.height * .35f) ||
                    (other.bottom <= r.top && other.width > 1.85f * raw.width &&
                        rows.none { it.top >= r.bottom && it.bottom <= next.top && overlapX(it, r) > 0f })
            } ?: continue
            // Retain the horizontal extent of a subexpression; never frame the entire long equation.
            val target = if (raw.width < .72f * line.width) {
                line.copy(left = max(raw.left, line.left), right = min(raw.right, line.right))
            } else line
            if (target.width < 6f || ink.none { it.intersects(target) && it.intersects(raw) }) continue
            found[step] = target
            nextByRoot[root] = target
        }
        return found
    }

    /** Only an isolated, short result directly above a verified dependent row
     * can resolve a vertically biased first box. Never borrow the dependent row. */
    fun resultRow(raw: ScreenRect, next: ScreenRect, rows: List<ScreenRect>): ScreenRect? {
        if (next.centerY <= raw.centerY) return null
        val matching = rows.filter { r ->
            r.width in 10f..min(300f,raw.width*2.5f) && r.bottom <= next.top &&
                next.top-r.bottom <= max(r.height,next.height)*1.8f &&
                r.height in raw.height*.22f..raw.height*1.8f &&
                overlapX(raw,r) >= min(raw.width,r.width)*.58f &&
                overlapY(raw,r) >= min(raw.height,r.height)*.32f &&
                overlapX(r,next)>0f && rows.none { other ->
                    other.top >= r.bottom && other.bottom <= next.top && overlapX(other,r)>0f
                }
        }
        val r = matching.singleOrNull() ?: return null
        if (rows.any { it != r && it != next && overlapY(raw,it)>0 && overlapX(raw,it)>0 &&
                it.width <= 1.55f*r.width && overlapY(raw,it) >= overlapY(raw,r)*.75f }) return null
        return r
    }

    /** Two aligned short horizontal strokes followed by separate ink indicate
     * a leading equals sign. Leave it outside the correction, even at low zoom. */
    fun resultInk(row: ScreenRect, ink: List<ScreenRect>): ScreenRect {
        val runs = ink.filter { it.intersects(row) && it.height < row.height*1.25f }.sortedBy { it.left }
        if (runs.size < 3 || row.width > 330f) return row
        val a = runs[0]; val b = runs[1]
        if (max(a.height,b.height) > row.height*.46f || min(a.width,b.width)<row.height*.22f ||
            overlapX(a,b)<max(a.width,b.width)*.58f || abs(a.centerY-b.centerY)<row.height*.1f ||
            max(a.right,b.right)>row.left+row.width*.52f) return row
        val tail = runs.drop(2)
        if (tail.first().left <= max(a.right,b.right)+1f || tail.maxOf { it.height } < row.height*.48f) return row
        return ScreenRect(tail.first().left,tail.minOf { it.top },tail.maxOf { it.right },tail.maxOf { it.bottom })
    }

    // Largest CHECK stroke is 2.2 * REF_DP wide in overflow. Include caps, curved hooks and AA.
    const val PAD = 4.5f
    const val OFFSET = 5.5f
    const val AMPLITUDE = 2f
    const val SIDE_OUTSET = 4f
    fun plan(
        target: ScreenRect,
        ink: List<ScreenRect>,
        bounds: ScreenRect,
        inline: Boolean,
        merged: Boolean,
        preferLeft: Boolean,
    ): Shape? {
        fun clear(r: ScreenRect) = r.inside(bounds) && ink.none { it.intersects(r) }
        if (!merged) {
            val outer = target.expand(PAD + 2.5f)
            val interior = target.expand(1f)
            if (!inline && outer.inside(bounds) && ink.none { it.intersects(outer) && !it.inside(interior) }) {
                return Shape.FRAME
            }
            // buildHandUnderline(dpPx=1) extends 2.5 left and 3 right, with a minimum wave span of 16.
            val left = target.left - 2.5f
            val right = max(target.right + 3f, left + 16f)
            val y = target.bottom + OFFSET
            if (clear(ScreenRect(left, y - AMPLITUDE, right, y + AMPLITUDE).expand(2.5f))) {
                return Shape.UNDERLINE
            }
        }
        // buildHandBracket(dpPx=1, WHOLE) starts 0.5 outside its rect and bows out to 9.575.
        fun free(left: Boolean): Shape? {
            val x = if (left) target.left - SIDE_OUTSET else target.right + SIDE_OUTSET
            val minX = if (left) x - 10f else x + .5f
            val maxX = if (left) x - .5f else x + 10f
            if (!clear(ScreenRect(minX, target.top - 4f, maxX, target.bottom + 4f).expand(2.5f))) return null
            return if (left) Shape.LEFT else Shape.RIGHT
        }
        return free(preferLeft) ?: free(!preferLeft)
    }
}
