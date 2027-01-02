package com.allient.folio

import kotlin.math.abs
import kotlin.math.roundToInt

/** A document-space point stays under the moving focus, including on a translating pinch. */
internal fun projectAxis(origin: Float, from: Float, to: Float, factor: Float): Float =
    to - (from - origin) * factor

/** Coordinates relative to a real list item, never to the total height of a mixed-size document. */
internal data class SheetAnchor(val index: Int, val top: Int, val size: Int, val focus: Float) {
    fun offset(factor: Float, to: Float): Int {
        val height = (size * factor).roundToInt().coerceAtLeast(1)
        return ((focus - top) / size.coerceAtLeast(1) * height - to).roundToInt()
    }
}

/** Track intent for the whole down/up stream. Losing a pointer cannot re-arm pull-to-add. */
internal class ScrollIntent(private val slop: Float) {
    var multi = false
        private set
    var moved = false
        private set
    private var travelX = 0f
    private var travelY = 0f

    fun joined() { multi = true }
    fun drag(dx: Float, dy: Float): Boolean {
        travelX += dx
        travelY += dy
        if (!moved && travelX * travelX + travelY * travelY > slop * slop) moved = true
        return moved
    }

    fun canPull() = !multi && moved && -travelY > abs(travelX) * 1.25f
}

/** Use an absolute span, so clamping or an event batch cannot accumulate scale error. */
internal class PinchSpan {
    private var start = 0f
    private var initialZoom = 1f
    private var scaling = false

    fun reset(span: Float, zoom: Float) {
        start = span
        initialZoom = zoom
        scaling = false
    }

    fun zoom(span: Float, slop: Float, min: Float, max: Float): Float? {
        if (!span.isFinite() || span < 1f) return null
        // Two contacts may initially share a pixel. Establish a usable baseline
        // without turning that first separation into an extreme zoom.
        if (!start.isFinite() || start < 1f) {
            start = span
            return null
        }
        if (!scaling && abs(span - start) <= slop) return null
        scaling = true
        return (initialZoom * span / start).coerceIn(min, max)
    }
}

/**
 * Compose's fitted velocity can be zero when an expensive frame separates
 * the last move from earlier samples. Recover only a clear, still moving
 * two-segment tail. Never infer inertia from a lone jump, a reversal or a hold.
 */
internal class ScrollTail {
    private var previous = 0f
    private var before = 0f
    private var t = -1L
    private var t0 = -1L
    private var last = 0f
    private var tLast = -1L
    fun start(time: Long, y: Float) {
        t0 = -1L; t = -1L; tLast = time; last = y
    }
    fun sample(time: Long, y: Float) {
        if (time < tLast) return
        if (time != tLast) {
            before = previous; t0 = t
            previous = last; t = tLast
        }
        last = y; tLast = time
    }
    fun speed(measured: Float, minTravel: Float): Float {
        if (measured.isFinite() && measured != 0f) return measured
        if (t0 < 0L || t - t0 !in 1L..80L || tLast - t !in 1L..80L) return 0f
        val first = previous - before
        val second = last - previous
        if (first * second <= 0f || abs(first + second) < minTravel) return 0f
        // Do not accelerate a slowing drag above its most recent sample.
        val average = 1000f * (first + second) / (tLast - t0)
        val end = 1000f * second / (tLast - t)
        return if (abs(end) < abs(average)) end else average
    }
}

/** A pause before lift must not replay the last fast segment. */
internal fun releaseSpeed(velocity: Float, lastMove: Long, up: Long, minimum: Float, maximum: Float): Float =
    if (!velocity.isFinite() || up - lastMove !in 0L..80L || abs(velocity) < minimum) 0f
    else velocity.coerceIn(-maximum, maximum)
