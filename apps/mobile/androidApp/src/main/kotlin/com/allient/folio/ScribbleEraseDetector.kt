package com.allient.folio

import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Result returned when a stroke is recognized as a scribble-erase over existing ink. */
internal data class ScribbleEraseResult(
    val erasedStrokeIds: List<String>,
)

/** Diagnostic metrics computed by [ScribbleEraseDetector.analyze] for tuning and unit tests. */
internal data class ScribbleMetrics(
    val pathLengthPx: Float,
    val bboxWidthPx: Float,
    val bboxHeightPx: Float,
    val densityRatio: Float,
    val sharpReversals: Int,
    val sweepCount: Int,
    val meanConsecutiveOverlap: Float,
    val coreOverlapFraction: Float,
    val meanSweepSpanRatio: Float,
    val crossToMainSpread: Float,
    val crossAdvanceToMainTravel: Float,
    val durationMs: Long,
    val avgSpeedDpPerSec: Float,
    val isScribbleShape: Boolean,
    val rejectReason: String? = null,
)

/** Tunable thresholds for [ScribbleEraseDetector]. */
internal data class ScribbleEraseConfig(
    /** Minimum ratio `pathLength / max(bboxW, bboxH)` for dense back-and-forth scribbling. */
    val minDensityRatio: Float = 4.8f,
    /** Minimum turning angle (degrees) counted as a sharp direction reversal. */
    val minReversalAngleDeg: Float = 142f,
    /** Minimum number of sharp reversals (five turns give at least three round trips). */
    val minSharpReversals: Int = 5,
    /** Minimum mean overlap of consecutive sweeps projected onto the principal sweep axis. */
    val minMeanConsecutiveOverlap: Float = 0.78f,
    /** Minimum fraction of the principal-axis span covered by >= 4 sweeps. */
    val minCoreOverlapFraction: Float = 0.65f,
    /** Minimum mean sweep extent / total main-axis span (rejects multi-character words like '3888' / 'minimum'). */
    val minMeanSweepSpanRatio: Float = 0.72f,
    /** Maximum perpendicular spread / main-axis span. */
    val maxCrossToMainSpread: Float = 0.32f,
    /** Maximum net perpendicular advance / total main-axis travel (rejects w/m/M/wave drift). */
    val maxCrossAdvanceToMainTravel: Float = 0.045f,
    /** Maximum total duration of a quick scribble stroke (ms). */
    val maxDurationMs: Long = 1500L,
    /** Minimum average writing speed (dp/s) when stroke timestamps are present. */
    val minAvgSpeedDpPerSec: Float = 175f,
    /** Minimum bounding-box diagonal in screen dp so tiny dots/punctuation never trigger. */
    val minDiagonalDp: Float = 35f,
    /** Extra hit-envelope expansion (dp) beyond stroke half-widths when checking target stroke hits. */
    val hitPaddingDp: Float = 1.5f,
)

/** Persistent editor preference for scribble-to-erase (stored in `"editor"` SharedPreferences). */
internal object ScribbleErasePreferences {
    const val KEY_ENABLED = "scribbleEraseEnabled"
    const val DEFAULT_ENABLED = false

    // 1.0.100 only persisted explicit toggles. Missing keys follow the new opt-in default.
    fun read(preferences: SharedPreferences): Boolean =
        preferences.getBoolean(KEY_ENABLED, preferences.getBoolean(ScribbleErase.ON, DEFAULT_ENABLED))

    fun write(preferences: SharedPreferences, enabled: Boolean) {
        preferences.edit().putBoolean(KEY_ENABLED, enabled).apply()
    }
}

/** Reactive Compose state backed by [ScribbleErasePreferences]. */
@Composable
internal fun rememberScribbleEraseEnabled(preferences: SharedPreferences): Pair<Boolean, (Boolean) -> Unit> {
    var enabled by remember(preferences) { mutableStateOf(ScribbleErasePreferences.read(preferences)) }
    DisposableEffect(preferences) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
            if (key == null || key == ScribbleErasePreferences.KEY_ENABLED) {
                enabled = ScribbleErasePreferences.read(prefs)
            }
        }
        preferences.registerOnSharedPreferenceChangeListener(listener)
        onDispose { preferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return enabled to { next ->
        enabled = next
        ScribbleErasePreferences.write(preferences, next)
    }
}

/**
 * Pure-Kotlin high-precision scribble-to-erase detector executed on stroke completion (`ACTION_UP`).
 *
 * Combines 5 independent geometric & temporal filters so genuine back-and-forth scribbles (horizontal,
 * oblique, or vertical) reliably erase covered strokes while normal handwriting (`m`, `w`, `M`, `8`,
 * `3`, `3888`, `minimum`, `三`, `∫`, `{`, `~~~`) produces zero false erasures even when touching ink.
 */
internal class ScribbleEraseDetector(
    private val config: ScribbleEraseConfig = ScribbleEraseConfig(),
) {
    /**
     * Evaluates a newly finished [candidateStroke] against [existingStrokes] on the current page.
     *
     * Returns [ScribbleEraseResult] with the erased stroke IDs (always non-empty) when triggered,
     * or `null` when the stroke should remain normal ink.
     */
    fun detect(
        candidateStroke: InkStroke,
        existingStrokes: List<InkStroke>,
        pageWidthPx: Float,
        pageHeightPx: Float,
        density: Float = 2f,
        zoom: Float = 1f,
        enabled: Boolean = true,
        isRulerGuided: Boolean = false,
        isPerfectedShape: Boolean = false,
        editable: (InkStroke) -> Boolean = { true },
    ): ScribbleEraseResult? {
        if (!enabled || isRulerGuided || isPerfectedShape) return null
        if (!isEligibleBrush(candidateStroke.brush)) return null
        if (existingStrokes.isEmpty() || pageWidthPx <= 0f || pageHeightPx <= 0f) return null

        val passes = mutableListOf<AxisSweep>()
        val metrics = analyzeShape(candidateStroke, pageWidthPx, pageHeightPx, density, zoom, passes)
        if (!metrics.isScribbleShape) return null

        val hitIds = findHitStrokes(
            passes = passes,
            scribble = candidateStroke,
            existingStrokes = existingStrokes,
            pageWidthPx = pageWidthPx,
            pageHeightPx = pageHeightPx,
            density = density,
            zoom = zoom,
            editable = editable,
        )
        if (hitIds.isEmpty()) return null
        return ScribbleEraseResult(erasedStrokeIds = hitIds)
    }

    /** Analyzes pure stroke geometry & speed without requiring target strokes (useful for diagnostics/tests). */
    fun analyze(
        stroke: InkStroke,
        pageWidthPx: Float,
        pageHeightPx: Float,
        density: Float = 2f,
        zoom: Float = 1f,
    ): ScribbleMetrics = analyzeShape(stroke, pageWidthPx, pageHeightPx, density, zoom, null)

    private fun analyzeShape(
        stroke: InkStroke,
        pageWidthPx: Float,
        pageHeightPx: Float,
        density: Float,
        zoom: Float,
        passes: MutableList<AxisSweep>?,
    ): ScribbleMetrics {
        val safeDensity = if (density.isFinite() && density > 0f) density else 1f
        val safeZoom = if (zoom.isFinite() && zoom > 0f) zoom else 1f
        val pts = stroke.points
        if (pts.size < 6 || pageWidthPx <= 0f || pageHeightPx <= 0f) {
            return rejected("too_few_points")
        }

        val xs = FloatArray(pts.size) { pts[it].x * pageWidthPx }
        val ys = FloatArray(pts.size) { pts[it].y * pageHeightPx }

        var minX = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        var pathLen = 0f
        for (i in pts.indices) {
            val x = xs[i]
            val y = ys[i]
            if (!x.isFinite() || !y.isFinite()) return rejected("non_finite")
            if (x < minX) minX = x
            if (x > maxX) maxX = x
            if (y < minY) minY = y
            if (y > maxY) maxY = y
            if (i > 0) pathLen += hypot(x - xs[i - 1], y - ys[i - 1])
        }

        val bboxW = maxX - minX
        val bboxH = maxY - minY
        val maxDim = max(bboxW, bboxH)
        val diag = hypot(bboxW, bboxH)
        val minDiagPx = config.minDiagonalDp * safeDensity / safeZoom
        if (diag < minDiagPx || maxDim <= 1e-3f) {
            return ScribbleMetrics(pathLen, bboxW, bboxH, 0f, 0, 0, 0f, 0f, 0f, 0f, 0f, 0L, 0f, false, "too_small")
        }

        val durationMs = (pts.last().elapsedMillis - pts.first().elapsedMillis).coerceAtLeast(0L)
        val avgSpeedDpPerSec = if (durationMs > 0L) {
            (pathLen * safeZoom / safeDensity) / (durationMs / 1000f)
        } else {
            Float.POSITIVE_INFINITY
        }
        val densityRatio = pathLen / maxDim

        fun metrics(
            ok: Boolean,
            reason: String?,
            reversals: Int = 0,
            sweeps: Int = 0,
            meanOv: Float = 0f,
            coreOv: Float = 0f,
            meanSpanRatio: Float = 0f,
            crossSpread: Float = 0f,
            crossAdv: Float = 0f,
        ) =
            ScribbleMetrics(
                pathLengthPx = pathLen,
                bboxWidthPx = bboxW,
                bboxHeightPx = bboxH,
                densityRatio = densityRatio,
                sharpReversals = reversals,
                sweepCount = sweeps,
                meanConsecutiveOverlap = meanOv,
                coreOverlapFraction = coreOv,
                meanSweepSpanRatio = meanSpanRatio,
                crossToMainSpread = crossSpread,
                crossAdvanceToMainTravel = crossAdv,
                durationMs = durationMs,
                avgSpeedDpPerSec = avgSpeedDpPerSec,
                isScribbleShape = ok,
                rejectReason = reason,
            )

        if (durationMs > config.maxDurationMs) {
            return metrics(false, "duration_exceeded")
        }
        if (durationMs > 0L && avgSpeedDpPerSec < config.minAvgSpeedDpPerSec) {
            return metrics(false, "speed_too_slow")
        }
        if (densityRatio < config.minDensityRatio) {
            return metrics(false, "density_ratio_low")
        }

        // Compute principal sweep axis u = (ux, uy) via length-weighted step covariance so oblique scribbles align naturally.
        var sxx = 0.0
        var syy = 0.0
        var sxy = 0.0
        for (i in 1 until pts.size) {
            val dx = (xs[i] - xs[i - 1]).toDouble()
            val dy = (ys[i] - ys[i - 1]).toDouble()
            val segLen = hypot(dx, dy)
            if (segLen < 1e-4) continue
            // Weight by segment length (dx*dx / segLen) so evenly sampled and sparse strokes behave identically.
            sxx += dx * dx / segLen
            syy += dy * dy / segLen
            sxy += dx * dy / segLen
        }
        val angle = 0.5 * atan2(2.0 * sxy, sxx - syy)
        val ux = cos(angle).toFloat()
        val uy = sin(angle).toFloat()
        val vx = -uy
        val vy = ux

        // Project every sample into the (u, v) principal frame.
        val uCoords = FloatArray(pts.size)
        val vCoords = FloatArray(pts.size)
        var uMin = Float.MAX_VALUE
        var uMax = -Float.MAX_VALUE
        var vMin = Float.MAX_VALUE
        var vMax = -Float.MAX_VALUE
        for (i in pts.indices) {
            val u = xs[i] * ux + ys[i] * uy
            val v = xs[i] * vx + ys[i] * vy
            uCoords[i] = u
            vCoords[i] = v
            if (u < uMin) uMin = u
            if (u > uMax) uMax = u
            if (v < vMin) vMin = v
            if (v > vMax) vMax = v
        }
        val uSpan = uMax - uMin
        val vSpan = vMax - vMin
        if (uSpan <= 1e-3f) return metrics(false, "degenerate_axis")

        // Decompose into significant monotonic sweeps along principal axis u (ignoring micro-wobbles < 18% of uSpan).
        val sweeps = extractMainAxisSweeps(xs, ys, uCoords, vCoords, uSpan * 0.18f)
        if (sweeps.size < config.minSharpReversals + 1) {
            return metrics(false, "insufficient_sweeps", sweeps = sweeps.size)
        }

        // Count sharp direction reversals (above threshold) between consecutive sweeps, plus verify the local turn is genuinely
        // a back-and-forth hairpin rather than a wide smooth loop (like '8' or cursive 'm' arches).
        var sharpReversals = 0
        for (i in 0 until sweeps.lastIndex) {
            val a = sweeps[i]
            val b = sweeps[i + 1]
            val turnDeg = sweepTurnAngleDegrees(a, b)
            val cornerSharpness = localCornerSharpness(xs, ys, a, b, uSpan)
            if (turnDeg > config.minReversalAngleDeg && cornerSharpness) {
                sharpReversals++
            }
        }
        if (sharpReversals < config.minSharpReversals) {
            return metrics(false, "insufficient_sharp_reversals", reversals = sharpReversals, sweeps = sweeps.size)
        }

        // Compute consecutive sweep overlap along principal axis u.
        var overlapSum = 0f
        var overlapPairs = 0
        for (i in 0 until sweeps.lastIndex) {
            val a = sweeps[i]
            val b = sweeps[i + 1]
            val inter = min(a.uHigh, b.uHigh) - max(a.uLow, b.uLow)
            val denom = max(a.uHigh - a.uLow, b.uHigh - b.uLow).coerceAtLeast(1e-3f)
            overlapSum += (inter / denom).coerceIn(0f, 1f)
            overlapPairs++
        }
        val meanConsecutiveOverlap = if (overlapPairs > 0) overlapSum / overlapPairs else 0f
        if (meanConsecutiveOverlap < config.minMeanConsecutiveOverlap) {
            return metrics(false, "low_consecutive_overlap", sharpReversals, sweeps.size, meanConsecutiveOverlap)
        }

        // Core overlap fraction: what fraction of uSpan is covered by >= 4 distinct sweeps (eliminates waves & long words).
        val bins = 24
        var coveredBins = 0
        for (bin in 0 until bins) {
            val sampleU = uMin + (bin + 0.5f) / bins * uSpan
            var count = 0
            for (sw in sweeps) {
                if (sampleU in sw.uLow..sw.uHigh) count++
            }
            if (count >= 4) coveredBins++
        }
        val coreOverlapFraction = coveredBins.toFloat() / bins
        if (coreOverlapFraction < config.minCoreOverlapFraction) {
            return metrics(false, "low_core_overlap", sharpReversals, sweeps.size, meanConsecutiveOverlap, coreOverlapFraction)
        }

        // Mean sweep span ratio: each pass of a real scribble sweeps across most of uSpan, whereas connected
        // multi-character handwriting ('3888', 'minimum') consists of short localized oscillations advancing across uSpan.
        val totalMainTravel = sweeps.sumOf { abs(it.uEnd - it.uStart).toDouble() }.toFloat().coerceAtLeast(1e-3f)
        val meanSweepSpanRatio = (totalMainTravel / sweeps.size) / uSpan
        if (meanSweepSpanRatio < config.minMeanSweepSpanRatio) {
            return metrics(
                false, "localized_multi_char_sweeps", sharpReversals, sweeps.size,
                meanConsecutiveOverlap, coreOverlapFraction, meanSweepSpanRatio,
            )
        }

        // Cross-axis drift / spread guard: eliminates 'w', 'W', 'm', 'M', 'minimum', and advancing zigzags.
        val crossToMainSpread = vSpan / uSpan
        val netCrossAdvance = abs(vCoords.last() - vCoords.first())
        val crossAdvanceToMainTravel = netCrossAdvance / totalMainTravel

        if (crossToMainSpread > config.maxCrossToMainSpread) {
            return metrics(
                false, "cross_spread_too_high", sharpReversals, sweeps.size,
                meanConsecutiveOverlap, coreOverlapFraction, meanSweepSpanRatio, crossToMainSpread, crossAdvanceToMainTravel,
            )
        }
        if (crossAdvanceToMainTravel > config.maxCrossAdvanceToMainTravel) {
            return metrics(
                false, "monotonic_cross_drift", sharpReversals, sweeps.size,
                meanConsecutiveOverlap, coreOverlapFraction, meanSweepSpanRatio, crossToMainSpread, crossAdvanceToMainTravel,
            )
        }

        // Extra handwriting guard: upright 4-leg zigzags advancing monotonically rightward (spiky 'w' / 'W' / 'm' / 'M')
        // have a vertical principal axis and consistent positive dx across every sweep.
        val verticalAxis = abs(uy) > 0.85f
        val monotonicRightward = (xs.last() - xs.first()) > bboxW * 0.55f &&
            sweeps.all { (it.xEnd - it.xStart) >= -bboxW * 0.08f }
        if (verticalAxis && monotonicRightward && bboxW > bboxH * 0.12f) {
            return metrics(
                false, "handwriting_zigzag_letter", sharpReversals, sweeps.size,
                meanConsecutiveOverlap, coreOverlapFraction, meanSweepSpanRatio, crossToMainSpread, crossAdvanceToMainTravel,
            )
        }

        passes?.addAll(sweeps.filter { it.uHigh - it.uLow >= uSpan * 0.65f })
        return metrics(
            true, null, sharpReversals, sweeps.size,
            meanConsecutiveOverlap, coreOverlapFraction, meanSweepSpanRatio, crossToMainSpread, crossAdvanceToMainTravel,
        )
    }

    /**
     * Computes all existing editable strokes intersected by the scribble envelope (expanded by pen width + padding).
     * Never returns the scribble stroke itself if present in [existingStrokes].
     */
    private fun findHitStrokes(
        passes: List<AxisSweep>,
        scribble: InkStroke,
        existingStrokes: List<InkStroke>,
        pageWidthPx: Float,
        pageHeightPx: Float,
        density: Float = 2f,
        zoom: Float = 1f,
        editable: (InkStroke) -> Boolean = { true },
    ): List<String> {
        val sPts = scribble.points
        if (sPts.size < 2 || existingStrokes.isEmpty()) return emptyList()
        val safeDensity = if (density.isFinite() && density > 0f) density else 1f
        val safeZoom = if (zoom.isFinite() && zoom > 0f) zoom else 1f

        val sBox = scribble.bounds
        val sLeft = sBox.left * pageWidthPx
        val sTop = sBox.top * pageHeightPx
        val sRight = sBox.right * pageWidthPx
        val sBottom = sBox.bottom * pageHeightPx

        val scribbleHalfWidthPx = (scribble.width * pageWidthPx / 1200f).coerceAtLeast(1f)
        val extraPadPx = config.hitPaddingDp * safeDensity / safeZoom

        val sXs = FloatArray(sPts.size) { sPts[it].x * pageWidthPx }
        val sYs = FloatArray(sPts.size) { sPts[it].y * pageHeightPx }

        val hitIds = mutableListOf<String>()
        for (target in existingStrokes) {
            if (target.id == scribble.id || target.points.isEmpty() || !editable(target)) continue
            val targetHalfWidthPx = (target.width * pageWidthPx / 1200f).coerceAtLeast(1f)
            val hitRadius = scribbleHalfWidthPx + targetHalfWidthPx + extraPadPx

            // Fast AABB rejection.
            val tBox = target.bounds
            val tLeft = tBox.left * pageWidthPx
            val tTop = tBox.top * pageHeightPx
            val tRight = tBox.right * pageWidthPx
            val tBottom = tBox.bottom * pageHeightPx
            if (tRight + hitRadius < sLeft || tLeft - hitRadius > sRight ||
                tBottom + hitRadius < sTop || tTop - hitRadius > sBottom
            ) continue

            if (repeatedContact(passes, sXs, sYs, target, pageWidthPx, pageHeightPx, hitRadius)) {
                hitIds += target.id
            }
        }
        return hitIds
    }

    // Require three distinct long passes over the same spot on this particular stroke.
    // A single crossing, several samples in one pass or a brush at a turn do not count.
    private fun repeatedContact(
        passes: List<AxisSweep>,
        xs: FloatArray,
        ys: FloatArray,
        target: InkStroke,
        width: Float,
        height: Float,
        radius: Float,
    ): Boolean {
        val radiusSq = radius * radius
        fun covered(x: Float, y: Float): Boolean {
            var hits = 0
            for (pass in passes) {
                val dx = pass.xEnd - pass.xStart
                val dy = pass.yEnd - pass.yStart
                val progress = ((x - pass.xStart) * dx + (y - pass.yStart) * dy) / (dx * dx + dy * dy)
                if (progress !in 0.08f..0.92f) continue
                for (j in pass.startIndex until pass.endIndex) {
                    if (pointToSegmentDistSq(x, y, xs[j], ys[j], xs[j + 1], ys[j + 1]) <= radiusSq) {
                        if (++hits >= 3) return true
                        break
                    }
                }
            }
            return false
        }
        // Interpolate sparse target segments as well as testing original samples.
        var ax = target.points.first().x * width
        var ay = target.points.first().y * height
        if (covered(ax, ay)) return true
        for (i in 1 until target.points.size) {
            val bx = target.points[i].x * width
            val by = target.points[i].y * height
            val steps = kotlin.math.ceil(hypot(bx - ax, by - ay) / radius).toInt().coerceIn(1, 2048)
            for (step in 1..steps) {
                val t = step.toFloat() / steps
                if (covered(ax + t * (bx - ax), ay + t * (by - ay))) return true
            }
            ax = bx
            ay = by
        }
        return false
    }
    private data class AxisSweep(
        val startIndex: Int,
        val endIndex: Int,
        val xStart: Float,
        val yStart: Float,
        val xEnd: Float,
        val yEnd: Float,
        val uStart: Float,
        val uEnd: Float,
        val vStart: Float,
        val vEnd: Float,
    ) {
        val uLow: Float get() = min(uStart, uEnd)
        val uHigh: Float get() = max(uStart, uEnd)
    }

    private fun extractMainAxisSweeps(
        xs: FloatArray,
        ys: FloatArray,
        u: FloatArray,
        v: FloatArray,
        minSwing: Float,
    ): List<AxisSweep> {
        val n = u.size
        if (n < 2) return emptyList()
        val threshold = minSwing.coerceAtLeast(1f)
        val turningIndices = mutableListOf<Int>()
        turningIndices += 0

        var dir = 0
        var extremeIdx = 0
        var extremeU = u[0]

        for (i in 1 until n) {
            val curU = u[i]
            if (dir == 0) {
                if (abs(curU - extremeU) >= threshold) {
                    dir = if (curU > extremeU) 1 else -1
                    extremeIdx = i
                    extremeU = curU
                }
            } else if ((curU - extremeU) * dir >= 0f) {
                extremeIdx = i
                extremeU = curU
            } else if ((extremeU - curU) * dir >= threshold) {
                if (extremeIdx > turningIndices.last()) {
                    turningIndices += extremeIdx
                }
                dir = -dir
                extremeIdx = i
                extremeU = curU
            }
        }
        if (extremeIdx > turningIndices.last()) {
            turningIndices += extremeIdx
        } else if (n - 1 > turningIndices.last() && abs(u[n - 1] - u[turningIndices.last()]) >= threshold) {
            turningIndices += n - 1
        }

        if (turningIndices.size < 2) return emptyList()
        val sweeps = ArrayList<AxisSweep>(turningIndices.size - 1)
        for (i in 0 until turningIndices.lastIndex) {
            val s = turningIndices[i]
            val e = turningIndices[i + 1]
            if (abs(u[e] - u[s]) >= threshold * 0.75f) {
                sweeps += AxisSweep(s, e, xs[s], ys[s], xs[e], ys[e], u[s], u[e], v[s], v[e])
            }
        }
        return sweeps
    }

    private fun sweepTurnAngleDegrees(a: AxisSweep, b: AxisSweep): Float {
        val ax = a.xEnd - a.xStart
        val ay = a.yEnd - a.yStart
        val bx = b.xEnd - b.xStart
        val by = b.yEnd - b.yStart
        val normA = hypot(ax, ay)
        val normB = hypot(bx, by)
        if (normA < 1e-4f || normB < 1e-4f) return 0f
        // Angle between incoming forward direction (a) and outgoing forward direction (b):
        // 0 deg = straight ahead, 180 deg = exact U-turn reversal.
        val cosTheta = ((ax * bx + ay * by) / (normA * normB)).coerceIn(-1f, 1f)
        return (acos(cosTheta) * 180.0 / PI).toFloat()
    }

    /**
     * Checks that the turnaround around the junction of sweeps [a] and [b] is not a wide smooth oval/loop
     * (such as digit '8' or wide cursive 'm' humps).
     */
    private fun localCornerSharpness(
        xs: FloatArray,
        ys: FloatArray,
        a: AxisSweep,
        b: AxisSweep,
        uSpan: Float,
    ): Boolean {
        val corner = a.endIndex
        // Walk backwards along sweep a and forwards along sweep b to a small arc distance (~22% of uSpan),
        // then inspect the perpendicular bulge of points near the corner.
        val reach = (uSpan * 0.25f).coerceAtLeast(4f)
        var back = corner
        var distBack = 0f
        while (back > a.startIndex && distBack < reach) {
            distBack += hypot(xs[back] - xs[back - 1], ys[back] - ys[back - 1])
            back--
        }
        var fwd = corner
        var distFwd = 0f
        while (fwd < b.endIndex && distFwd < reach) {
            distFwd += hypot(xs[fwd + 1] - xs[fwd], ys[fwd + 1] - ys[fwd])
            fwd++
        }
        val inX = xs[corner] - xs[back]
        val inY = ys[corner] - ys[back]
        val outX = xs[fwd] - xs[corner]
        val outY = ys[fwd] - ys[corner]
        val inNorm = hypot(inX, inY)
        val outNorm = hypot(outX, outY)
        if (inNorm < 1e-3f || outNorm < 1e-3f) return true
        val localTurn = (acos(((inX * outX + inY * outY) / (inNorm * outNorm)).coerceIn(-1f, 1f)) * 180.0 / PI).toFloat()
        // A wide rounded circle/figure-8 arch has a much smaller local turn near the extremum than a sharp scribble reversal.
        return localTurn >= 125f
    }

    private fun rejected(reason: String) = ScribbleMetrics(
        pathLengthPx = 0f,
        bboxWidthPx = 0f,
        bboxHeightPx = 0f,
        densityRatio = 0f,
        sharpReversals = 0,
        sweepCount = 0,
        meanConsecutiveOverlap = 0f,
        coreOverlapFraction = 0f,
        meanSweepSpanRatio = 0f,
        crossToMainSpread = 0f,
        crossAdvanceToMainTravel = 0f,
        durationMs = 0L,
        avgSpeedDpPerSec = 0f,
        isScribbleShape = false,
        rejectReason = reason,
    )

    companion object {
        private val EXCLUDED_BRUSHES = setOf(
            "Highlighter",
            "Eraser",
            "highlighter",
            "eraser",
        )

        /** Highlighters and erasers never trigger scribble-to-erase. */
        fun isEligibleBrush(brush: String): Boolean {
            if (brush in EXCLUDED_BRUSHES) return false
            val lower = brush.lowercase()
            return "highlight" !in lower && "eraser" !in lower
        }

        /**
         * Produces the next [NotebookPage] after a scribble erase: removes all erased strokes and does NOT
         * append the scribble stroke itself, ready to pass to `applyPage` as a single standard undo entry.
         */
        fun applyToPage(page: NotebookPage, result: ScribbleEraseResult): NotebookPage {
            if (result.erasedStrokeIds.isEmpty()) return page
            val removeSet = result.erasedStrokeIds.toHashSet()
            val remaining = page.strokes.filterNot { it.id in removeSet }
            return if (remaining.size == page.strokes.size) page else page.copy(strokes = remaining)
        }

        internal fun pointToSegmentDistSq(
            px: Float, py: Float,
            ax: Float, ay: Float,
            bx: Float, by: Float,
        ): Float {
            val abx = bx - ax
            val aby = by - ay
            val lenSq = abx * abx + aby * aby
            val t = if (lenSq < 1e-6f) 0f else (((px - ax) * abx + (py - ay) * aby) / lenSq).coerceIn(0f, 1f)
            val dx = px - (ax + abx * t)
            val dy = py - (ay + aby * t)
            return dx * dx + dy * dy
        }

        internal fun segmentsDistSq(
            ax: Float, ay: Float, bx: Float, by: Float,
            cx: Float, cy: Float, dx: Float, dy: Float,
        ): Float {
            if (segmentsIntersect(ax, ay, bx, by, cx, cy, dx, dy)) return 0f
            val d1 = pointToSegmentDistSq(ax, ay, cx, cy, dx, dy)
            val d2 = pointToSegmentDistSq(bx, by, cx, cy, dx, dy)
            val d3 = pointToSegmentDistSq(cx, cy, ax, ay, bx, by)
            val d4 = pointToSegmentDistSq(dx, dy, ax, ay, bx, by)
            return min(min(d1, d2), min(d3, d4))
        }

        private fun segmentsIntersect(
            ax: Float, ay: Float, bx: Float, by: Float,
            cx: Float, cy: Float, dx: Float, dy: Float,
        ): Boolean {
            fun cross(px: Float, py: Float, qx: Float, qy: Float, rx: Float, ry: Float): Float =
                (qx - px) * (ry - py) - (qy - py) * (rx - px)
            val eps = 1e-5f
            if (max(ax, bx) + eps < min(cx, dx) || max(cx, dx) + eps < min(ax, bx) ||
                max(ay, by) + eps < min(cy, dy) || max(cy, dy) + eps < min(ay, by)
            ) return false
            val c1 = cross(ax, ay, bx, by, cx, cy)
            val c2 = cross(ax, ay, bx, by, dx, dy)
            val c3 = cross(cx, cy, dx, dy, ax, ay)
            val c4 = cross(cx, cy, dx, dy, bx, by)
            return c1 * c2 <= 0f && c3 * c4 <= 0f
        }
    }
}
