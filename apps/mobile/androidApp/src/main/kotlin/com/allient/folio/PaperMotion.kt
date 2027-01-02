package com.allient.folio

import kotlin.math.exp
import kotlin.math.hypot

/** A sample window in viewport pixels. Fit both slopes against the same event times.
 * Keep a short stationary tail out of the fit, but never replay a held gesture. */
internal class PaperVelocity {
    private val times = LongArray(64)
    private val xs = FloatArray(times.size)
    private val ys = FloatArray(times.size)
    private var count = 0
    private var last = 0

    fun reset() { count = 0 }

    fun add(time: Long, x: Float, y: Float) {
        if (!x.isFinite() || !y.isFinite() || count > 0 && time < times[last]) return
        if (count == 0 || time != times[last]) {
            last = (last + 1) % times.size
            count = minOf(count + 1, times.size)
        }
        times[last] = time
        xs[last] = x
        ys[last] = y
    }

    fun estimate(up: Long, slop: Float): PaperLaunch? {
        if (count < 3) return null
        var end = last
        var n = count
        while (n > 2) {
            val prev = (end + times.size - 1) % times.size
            if (hypot(xs[prev] - xs[last], ys[prev] - ys[last]) > 2f) break
            // Two small, aligned segments indicate deliberate braking, not lift jitter.
            val before = (prev + times.size - 1) % times.size
            val dx = xs[prev] - xs[before]
            val dy = ys[prev] - ys[before]
            if (hypot(dx, dy) <= 6f && dx * (xs[end] - xs[prev]) + dy * (ys[end] - ys[prev]) > 0) break
            end = prev
            n--
        }
        if (n < 3 || up - times[end] !in 0L..80L) return null
        var sumT = 0.0
        var sumTT = 0.0
        var sumX = 0.0
        var sumY = 0.0
        var sumTX = 0.0
        var sumTY = 0.0
        var recent = end
        var used = 0
        var oldest = end
        for (i in 0 until n) {
            val j = (end + times.size - i) % times.size
            val t = (times[j] - times[end]).toDouble()
            if (t < -120 || times[oldest] - times[j] > 80) break
            val x = (xs[j] - xs[end]).toDouble()
            val y = (ys[j] - ys[end]).toDouble()
            // Don't fling back along a trajectory the user already reversed.
            if (-t >= 24 && x * sumX + y * sumY < 0) break
            if (times[end] - times[recent] < 32) recent = j
            sumT += t
            sumTT += t * t
            sumX += x
            sumY += y
            sumTX += t * x
            sumTY += t * y
            used++
            oldest = j
        }
        if (used < 3 || times[end] - times[oldest] < 12 ||
            hypot(xs[end] - xs[oldest], ys[end] - ys[oldest]) < slop) return null
        val scale = 1000.0 / (used * sumTT - sumT * sumT)
        val vx = (used * sumTX - sumT * sumX) * scale
        val vy = (used * sumTY - sumT * sumY) * scale
        // A deliberate slowdown over several samples should still stop precisely.
        val rx = xs[end] - xs[recent]
        val ry = ys[end] - ys[recent]
        if (rx * vx + ry * vy <= 0) return null
        val recentSpeed = 1000.0 * hypot(rx, ry) / (times[end] - times[recent])
        val damping = minOf(1.0, recentSpeed / hypot(vx, vy))
        return PaperLaunch(vx * damping, vy * damping)
    }
}

internal data class PaperLaunch(val x: Double, val y: Double)

/** Velocities belong to a pointer set. Never fit a line from a centroid to the survivor. */
internal class NavigationVelocity(private val slop: Float) {
    private val drag = PaperVelocity()
    private val pair = PaperVelocity()
    private var pairUp = -1L
    private var survivorX = 0f
    private var survivorY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var travel = 0f
    private var paired = false
    private var cancelled = false

    fun reset() {
        drag.reset()
        pair.reset()
        pairUp = -1L
        paired = false
        cancelled = false
        travel = 0f
    }

    fun cancel() { reset(); cancelled = true }

    fun join(time: Long, x: Float, y: Float) {
        paired = true
        pairUp = -1L
        pair.reset()
        pair.add(time, x, y)
    }

    fun survivor(time: Long, x: Float, y: Float) {
        if (!paired) return
        paired = false
        pairUp = time
        survivorX = x
        survivorY = y
        lastX = x
        lastY = y
        travel = 0f
        drag.reset()
        drag.add(time, x, y)
    }

    fun add(time: Long, x: Float, y: Float) {
        if (paired) pair.add(time, x, y) else {
            if (pairUp >= 0L) {
                lastX = x
                lastY = y
                travel = maxOf(travel, hypot(x - survivorX, y - survivorY))
            }
            drag.add(time, x, y)
        }
    }

    fun estimate(up: Long): PaperLaunch? {
        if (cancelled) return null
        if (paired) return pair.estimate(up, slop)
        if (pairUp < 0L) return drag.estimate(up, slop)
        // A full surviving-finger trajectory always takes precedence over the prior pair.
        drag.estimate(up, slop)?.let { return it }
        // Quick staggered release tail window: at most 40 ms after lifting the first finger.
        val tailMs = up - pairUp
        if (tailMs !in 0L..40L) return null
        // Preserve the pair window, aged against the final UP (80 ms pause guard).
        val pairLaunch = pair.estimate(up, slop) ?: return null
        if (travel <= 2f) return pairLaunch
        // Surviving finger moved > 2 px before enough samples accumulated for its own fit:
        // keep the pair velocity only when the motion is aligned and not braking.
        val dx = (lastX - survivorX).toDouble()
        val dy = (lastY - survivorY).toDouble()
        val dist = hypot(dx, dy)
        val pairSpeed = hypot(pairLaunch.x, pairLaunch.y)
        val dot = dx * pairLaunch.x + dy * pairLaunch.y
        if (dist < travel * 0.5 || dot <= 0.0 || dot < dist * pairSpeed * 0.5) return null
        if (tailMs >= 16L && 1000.0 * dist / tailMs < 0.25 * pairSpeed) return null
        return pairLaunch
    }
}

/** One clock and one scalar exponential for both axes. Each page / list owns its
 * instance. Integrate velocity exactly, including the last fractional frame. */
internal class PaperMotion(private val maximum: Double) {
    private var vx = 0.0
    private var vy = 0.0
    private var carryX = 0.0
    private var carryY = 0.0
    private var downTime = 0L
    private var previous = 0L
    val running get() = vx != 0.0 || vy != 0.0
    var dx = 0f
        private set
    var dy = 0f
        private set

    fun stop() {
        vx = 0.0
        vy = 0.0
        carryX = 0.0
        carryY = 0.0
        dx = 0f
        dy = 0f
    }

    fun down(time: Long, finger: Boolean) {
        val x = vx
        val y = vy
        stop()
        downTime = time
        if (finger) {
            carryX = x
            carryY = y
        }
    }

    fun start(launch: PaperLaunch?, up: Long, nanos: Long): Boolean {
        if (launch == null) return false
        val speed = hypot(launch.x, launch.y)
        if (!speed.isFinite() || speed < 120.0) return false
        // A quick, aligned second flick adds momentum, never changes the new bearing.
        val along = (carryX * launch.x + carryY * launch.y) / speed
        val boost = if (up - downTime in 0L..250L && along > .8 * hypot(carryX, carryY))
            minOf(.35 * along, .6 * speed) else 0.0
        val capped = minOf(speed + boost, maximum)
        vx = launch.x * (capped / speed)
        vy = launch.y * (capped / speed)
        previous = nanos
        return true
    }

    fun step(nanos: Long): Boolean {
        if (!running || nanos <= previous) return false
        val speed = hypot(vx, vy)
        val dt = (nanos - previous) * 1e-9
        previous = nanos
        val decay = maxOf(STOP / speed, exp(-FRICTION * dt))
        val distance = (1 - decay) / FRICTION
        dx = (vx * distance).toFloat()
        dy = (vy * distance).toFloat()
        if (decay == STOP / speed) {
            vx = 0.0
            vy = 0.0
        } else {
            vx *= decay
            vy *= decay
        }
        return true
    }

    fun clipped(x: Boolean, y: Boolean) {
        if (x) vx = 0.0
        if (y) vy = 0.0
        if (hypot(vx, vy) <= STOP) stop()
    }

    private companion object {
        const val FRICTION = 2.5
        const val STOP = 24.0
    }
}
