package com.allient.folio

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** Work in unzoomed page pixels. The view scales the two axes equally, paper fractions do not. */
internal fun Offset.turned(degrees: Float, flipX: Boolean = false, flipY: Boolean = false): Offset {
    val a = Math.toRadians(degrees.toDouble())
    val c = cos(a).toFloat()
    val s = sin(a).toFloat()
    val dx = if (flipX) -x else x
    val dy = if (flipY) -y else y
    return Offset(dx * c - dy * s, dx * s + dy * c)
}

internal fun Rect.opposite(handle: Int) = when (handle) {
    0 -> bottomRight
    1 -> bottomLeft
    2 -> topLeft
    3 -> topRight
    4 -> centerRight
    5 -> centerLeft
    6 -> bottomCenter
    else -> topCenter
}

/** Corners scale along their diagonal. Side grips change just one dimension. A contact anywhere
 * inside the grip starts at scale 1, even for a formula line thinner than the normal minimum. */
internal fun gripScale(
    box: Rect, handle: Int, delta: Offset, minEdge: Float, limit: Float,
): Float {
    val arm = (box.center - box.opposite(handle)) * 2f
    val length2 = arm.x * arm.x + arm.y * arm.y
    if (length2 <= 0f) return 1f
    val edge = when (handle) {
        4, 5 -> box.width
        6, 7 -> box.height
        else -> minOf(box.width, box.height)
    }
    val low = if (edge >= minEdge) (minEdge / edge).coerceIn(.01f, 1f) else .5f
    return (1f + (arm.x * delta.x + arm.y * delta.y) / length2).coerceIn(low, limit.coerceAtLeast(1f))
}

/** Maximum uniform scale around a stationary corner in page coordinates. */
internal fun scaleRoom(bounds: Rect, pivot: Offset, page: Offset): Float {
    fun room(distance: Float, available: Float) = if (distance > .001f) available / distance else Float.MAX_VALUE
    return minOf(room(pivot.x - bounds.left, pivot.x), room(bounds.right - pivot.x, page.x - pivot.x),
        room(pivot.y - bounds.top, pivot.y), room(bounds.bottom - pivot.y, page.y - pivot.y)).coerceAtLeast(1f)
}

internal fun InkImage.resizedOnPaper(handle: Int, delta: Offset, page: Offset, minEdge: Float, infinite: Boolean): InkImage {
    if (delta == Offset.Zero || width <= 0f || height <= 0f) return this
    val box = Rect(x * page.x, y * page.y, (x + width) * page.x, (y + height) * page.y)
    val pivot = box.center + (box.opposite(handle) - box.center).turned(rotation)
    val arm = box.center - pivot
    val horizontal = Offset(box.width * .5f, 0f).turned(rotation)
    val vertical = Offset(0f, box.height * .5f).turned(rotation)
    val extent = Offset(abs(horizontal.x) + abs(vertical.x), abs(horizontal.y) + abs(vertical.y))
    val bounds = Rect(box.center - extent, box.center + extent)
    // For a side grip the stationary edge fixes the extent along the other axis.
    var limit = when (handle) {
        4, 5 -> 1f / width
        6, 7 -> 1f / height
        else -> minOf(1f / width, 1f / height)
    }
    if (infinite) limit *= 100000f
    if (!infinite) {
        if (handle < 4) limit = minOf(limit, scaleRoom(bounds, pivot, page))
        else {
            fun axisRoom(travel: Float, low: Float, high: Float, edge: Float) = when {
                travel > .001f -> 1f + (edge - high) / travel
                travel < -.001f -> 1f - low / travel
                else -> Float.MAX_VALUE
            }
            limit = minOf(limit, axisRoom(2f * arm.x, bounds.left, bounds.right, page.x),
                axisRoom(2f * arm.y, bounds.top, bounds.bottom, page.y))
        }
    }
    var factor = gripScale(box, handle, delta, minEdge, limit)
    // A turned picture can have a visible left edge to the right of its stored x.
    // The notebook codec bounds both stored coordinates and spans, including after reload.
    if (handle !in 6..7) factor = maxOf(factor, minOf(.001f, width * .5f) / width)
    if (handle !in 4..5) factor = maxOf(factor, minOf(.001f, height * .5f) / height)
    if (!infinite) {
        fun keepAnchor(value: Float, rate: Float) {
            val next = value + rate * (factor - 1f)
            if (next < 0f && rate != 0f) factor = 1f - value / rate
            if (next > 1f && rate != 0f) factor = 1f + (1f - value) / rate
        }
        keepAnchor(x, arm.x / page.x - if (handle in 6..7) 0f else width / 2f)
        keepAnchor(y, arm.y / page.y - if (handle in 4..5) 0f else height / 2f)
    }
    if (factor == 1f) return this
    val center = box.center + arm * (factor - 1f)
    val w = if (handle in 6..7) width else width * factor
    val h = if (handle in 4..5) height else height * factor
    fun anchor(value: Float) = if (infinite) value else value.coerceIn(0f, 1f)
    return copy(x = anchor(center.x / page.x - w / 2f), y = anchor(center.y / page.y - h / 2f), width = w, height = h)
}

/** Don't snap an already overhanging, turned or oversized object on first contact. */
internal fun paperDrag(delta: Float, start: Float, end: Float, page: Float): Float =
    if (end - start > page) delta.coerceIn(minOf(0f, page - end), maxOf(0f, -start))
    else delta.coerceIn(minOf(0f, -start), maxOf(0f, page - end))

private val attachmentName = Regex("[0-9a-fA-F-]{36}_.+")
private val restoredPdfName = Regex(".*_[0-9a-fA-F-]{36}\\.png", RegexOption.IGNORE_CASE)

/** PDF pages are rasterized to UUID.png. Geometry also catches old unnamed backing sheets.
 * The gallery picker fits photos to the same box but copyAttachment keeps UUID_originalName.
 * Leave those photos and coach/capture assets editable, even if they fill the paper. */
internal fun InkImage.isPaperBackdrop(): Boolean {
    if (rotation != 0f || z > 0f || maxOf(width, height) < .985f || minOf(width, height) < .32f ||
        abs(x + width * .5f - .5f) > .01f || abs(y + height * .5f - .5f) > .01f) return false
    val name = path.substringAfterLast('/').substringAfterLast('\\')
    if (name.startsWith("sol-") || name.startsWith("diag-") || name.startsWith("cap-") || name.startsWith("lesson-")) return false
    return !attachmentName.matches(name) || restoredPdfName.matches(name)
}

/** A formula copied between a portrait notebook and a slide must retain its pixel aspect. */
internal fun ObjectClipboard.forPageShape(from: Float, to: Float): ObjectClipboard {
    if (images.isEmpty() || from <= 0f || to <= 0f || abs(from - to) < .001f) return this
    return copy(images = images.map { image ->
        val height = image.height * from / to
        val factor = minOf(1f, 1f / height, 1f / image.width)
        val w = image.width * factor
        val h = height * factor
        val top = image.y + (image.height - h) * .5f
        image.copy(x = image.x + (image.width - w) * .5f,
            y = if (image.y in 0f..1f) top.coerceIn(0f, 1f - h) else top, width = w, height = h)
    })
}

/** One translation for the whole selection, including strokes. Keep the pressed point at its
 * visual centre unless that would push a member over a page edge. */
internal fun ObjectClipboard.atPaperPoint(
    layer: String, z: Float, point: Offset, infinite: Boolean,
    textBox: (InkText) -> Rect, imageBox: (InkImage) -> Rect,
): ObjectClipboard {
    val boxes = texts.map(textBox) + images.map(imageBox) +
        blocks.map { Rect(it.x, it.y, it.x + it.width, it.y + it.height) } +
        strokes.filter { it.points.isNotEmpty() }.map { it.bounds.run { Rect(left, top, right, bottom) } }
    if (boxes.isEmpty()) return ObjectClipboard()
    fun shift(at: Float, low: Float, high: Float, anchors: List<Float>): Float {
        val delta = at - (low + high) * .5f
        if (infinite) return delta
        val inside = delta.coerceIn(minOf(-low, 1f - high), maxOf(-low, 1f - high))
        if (anchors.isEmpty()) return inside
        val min = -anchors.min()
        val max = 1f - anchors.max()
        return if (min <= max) inside.coerceIn(min, max) else inside
    }
    val dx = shift(point.x, boxes.minOf { it.left }, boxes.maxOf { it.right }, images.map { it.x } + texts.map { it.x })
    val dy = shift(point.y, boxes.minOf { it.top }, boxes.maxOf { it.bottom }, images.map { it.y } + texts.map { it.y })
    return ObjectClipboard(
        images.map { it.copy(id = newId(), x = it.x + dx, y = it.y + dy, layerId = layer, z = z) },
        texts.map { it.copy(id = newId(), x = it.x + dx, y = it.y + dy, layerId = layer, z = z) },
        strokes.map { it.copy(id = newId(), layerId = layer, points = it.points.map { p -> p.copy(x = p.x + dx, y = p.y + dy) }) },
        blocks.map { it.copy(id = newId(), x = it.x + dx, y = it.y + dy, layerId = layer, z = z) },
    )
}
