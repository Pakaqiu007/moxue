package com.allient.folio

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** The reply describes the inner crop. Only a supplied, locally corroborated box can
 * identify a handwritten step. Recency is useful for placing prose, never a pointer. */
internal fun InkSheet.hintAnchor(action: InkAction, supplied: NormalizedBox?): Pair<NormalizedBox, InkStepBox> {
    val rows = steps.filterNot { it.regionOnly }
    val ink = strokes.associateBy { it.id }
    fun substantial(id: String): Boolean {
        val b = ink[id]?.bounds ?: return false
        return (b.bottom - b.top) * aspect >= .005f
    }
    // A short result can be narrower than a stray pen sweep. Require character
    // strokes instead of imposing a minimum fraction of the question width.
    val writing = rows.filter { ink.isEmpty() || it.strokeIds.count(::substantial) >= 2 }.toSet()
    val exact = supplied?.toDocumentRect(area)
    var nearby: InkStepBox? = null
    if (supplied != null && exact != null) {
        val hits = rows.filter { row ->
            val b = row.bounds
            val overlap = min(b.bottom, exact.bottom) - max(b.top, exact.top)
            overlap >= b.height * .45f && b.left < exact.right && b.right > exact.left
        }
        val row = hits.singleOrNull()
        nearby = hits.filter { it in writing }.minByOrNull { abs(it.bounds.centerY - exact.centerY) }
        if (row != null && row in writing && exact.height <= row.bounds.height * 2.5f) {
            val snap = resolveBox(supplied)
            // resolveBox searches a padded rectangle. Padding alone, a neighbouring
            // row or an isolated line inside a broad box is not positional evidence.
            val ids = row.strokeIds.toHashSet()
            val inside = snap.strokeIds.count { id ->
                if (!substantial(id)) return@count false
                val b = ink.getValue(id).bounds
                (b.left + b.right) * .5f in exact.left..exact.right &&
                    (b.top + b.bottom) * .5f in exact.top..exact.bottom
            }
            if (inside >= 2 && ids.containsAll(snap.strokeIds)) {
                return supplied to snap
            }
        }
        // Printed content is only available to the painter, which checks actual
        // text/PDF ink before displaying a pointer.
        if (rows.isEmpty() && (page?.texts?.isNotEmpty() == true || page?.images?.isNotEmpty() == true))
            return supplied to resolveBox(supplied)
    }

    // Prefer the last row with a nearby neighbour in the same column. A late
    // detached stroke (or a short fragment from another question) cannot win.
    val newestFirst = writing.sortedByDescending { it.lastOrder }
    val fallback = nearby ?: newestFirst.firstOrNull { a ->
        writing.any { b ->
            if (a === b) return@any false
            val x = a.bounds
            val y = b.bounds
            val dy = abs(x.centerY - y.centerY)
            x.left < y.right && x.right > y.left &&
                dy <= max(x.height, y.height) * 3.5f && dy * aspect <= .10f
        }
    } ?: newestFirst.firstOrNull()
    val near = fallback?.bounds?.clip(area)
    val placement = when {
        near != null -> NormalizedBox(
            ((near.left - area.left) / area.width).coerceIn(0f, 1f),
            ((near.top - area.top) / area.height).coerceIn(0f, 1f),
            ((near.right - area.left) / area.width).coerceIn(0f, 1f),
            ((near.bottom - area.top) / area.height).coerceIn(0f, 1f),
        )
        supplied != null && rows.isEmpty() -> supplied
        action == InkAction.NEXT_STEP -> NormalizedBox(.1f, .55f, .9f, .88f)
        else -> NormalizedBox(.08f, .2f, .92f, .72f)
    }
    return (supplied ?: placement) to InkStepBox(version, 1, placement.toDocumentRect(area),
        emptyList(), 1, regionOnly = true)
}
