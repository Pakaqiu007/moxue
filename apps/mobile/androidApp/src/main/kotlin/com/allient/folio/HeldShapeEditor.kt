package com.allient.folio

import androidx.compose.ui.geometry.Offset
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

/** StarNote-style post-snap editable geometric shape in page pixel coordinates. */
internal sealed class EditableHeldShape {
    data class Segment(
        val ax: Float,
        val ay: Float,
        val bx: Float,
        val by: Float,
        val isArrow: Boolean = false,
        val isHighlighter: Boolean = false,
        val highlighterPressure: Float = 0.5f,
    ) : EditableHeldShape()

    data class Oval(
        val cx: Float,
        val cy: Float,
        val rx: Float,
        val ry: Float,
        val rotationRad: Float = 0f,
    ) : EditableHeldShape()

    data class Poly(
        val vertices: List<Pair<Float, Float>>,
        val closed: Boolean,
    ) : EditableHeldShape()
}

internal enum class HeldShapeHitKind { None, Handle, Rotate, Body }

internal data class HeldShapeHit(
    val kind: HeldShapeHitKind,
    val handleIndex: Int = -1,
)

internal enum class HeldShapeOutsideRoute {
    /** Stylus / fingerDrawing: silently commit and fall straight through so the next stroke starts with 0ms delay. */
    CommitAndFallThrough,
    /** Finger with single-finger scroll enabled: drag/pinch navigates canvas keeping edit handles; short tap commits and dismisses. */
    DismissOnTapOrNavigateCanvas,
}

internal data class HeldShapeAngleLabel(
    val vx: Float,
    val vy: Float,
    val startAngleDeg: Float,
    val sweepAngleDeg: Float,
    val labelX: Float,
    val labelY: Float,
    val degrees: Int,
)

/**
 * Pure-Kotlin geometry, hit-testing, deformation, rotation, and angle computation for
 * StarNote-style post-snap editable shapes.
 */
internal object HeldShapeEditor {
    private const val ELLIPSE_STEPS = 96
    private const val SNAP_AXIS_DEG = 1.35f
    const val FINGER_HANDLE_DP = 32f
    const val FINGER_ROTATE_DP = 26f
    const val STYLUS_HANDLE_DP = 24f
    const val BODY_HIT_DP = 22f

    fun fromOutline(
        outline: FloatArray,
        isArrow: Boolean = false,
        isHighlighter: Boolean = false,
        highlighterPressure: Float = 0.5f,
    ): EditableHeldShape? {
        val count = outline.size / 2
        if (count < 2) return null
        if (isArrow || count == 2) {
            return EditableHeldShape.Segment(
                ax = outline[0],
                ay = outline[1],
                bx = outline[2],
                by = outline[3],
                isArrow = isArrow,
                isHighlighter = isHighlighter,
                highlighterPressure = highlighterPressure,
            )
        }
        if (count > 16) {
            var minX = Float.MAX_VALUE; var maxX = -Float.MAX_VALUE
            var minY = Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
            for (i in 0 until count) {
                val x = outline[i * 2]; val y = outline[i * 2 + 1]
                if (x < minX) minX = x; if (x > maxX) maxX = x
                if (y < minY) minY = y; if (y > maxY) maxY = y
            }
            val rx = ((maxX - minX) / 2f).coerceAtLeast(4f)
            val ry = ((maxY - minY) / 2f).coerceAtLeast(4f)
            return EditableHeldShape.Oval((minX + maxX) / 2f, (minY + maxY) / 2f, rx, ry, 0f)
        }
        val pts = List(count) { i -> outline[i * 2] to outline[i * 2 + 1] }
        val closed = count >= 4 && hypot(pts.last().first - pts.first().first, pts.last().second - pts.first().second) < 1.5f
        val verts = if (closed) pts.dropLast(1) else pts
        if (verts.size < 3) return null
        return EditableHeldShape.Poly(verts, closed)
    }

    fun controlHandles(shape: EditableHeldShape): List<Pair<Float, Float>> = when (shape) {
        is EditableHeldShape.Segment -> listOf(shape.ax to shape.ay, shape.bx to shape.by)
        is EditableHeldShape.Oval -> {
            val c = cos(shape.rotationRad)
            val s = sin(shape.rotationRad)
            listOf(
                // 0: top, 1: right, 2: bottom, 3: left (rotated)
                (shape.cx + s * shape.ry) to (shape.cy - c * shape.ry),
                (shape.cx + c * shape.rx) to (shape.cy + s * shape.rx),
                (shape.cx - s * shape.ry) to (shape.cy + c * shape.ry),
                (shape.cx - c * shape.rx) to (shape.cy - s * shape.rx),
            )
        }
        is EditableHeldShape.Poly -> shape.vertices
    }

    fun center(shape: EditableHeldShape): Pair<Float, Float> = when (shape) {
        is EditableHeldShape.Segment -> ((shape.ax + shape.bx) / 2f) to ((shape.ay + shape.by) / 2f)
        is EditableHeldShape.Oval -> shape.cx to shape.cy
        is EditableHeldShape.Poly -> {
            val n = shape.vertices.size.coerceAtLeast(1)
            (shape.vertices.sumOf { it.first.toDouble() }.toFloat() / n) to
                (shape.vertices.sumOf { it.second.toDouble() }.toFloat() / n)
        }
    }

    fun rotateButtonPos(shape: EditableHeldShape, zoom: Float, density: Float): Pair<Float, Float> {
        val d = density / zoom.coerceAtLeast(0.01f)
        return when (shape) {
            is EditableHeldShape.Segment -> {
                val mx = (shape.ax + shape.bx) / 2f
                val my = (shape.ay + shape.by) / 2f
                val dx = shape.bx - shape.ax
                val dy = shape.by - shape.ay
                val len = hypot(dx, dy).coerceAtLeast(1f)
                // Perpendicular normal pointing downward on screen (positive Y)
                var nx = -dy / len
                var ny = dx / len
                if (ny < 0f || (abs(ny) < 0.05f && nx < 0f)) {
                    nx = -nx; ny = -ny
                }
                (mx + nx * 42f * d) to (my + ny * 42f * d)
            }
            is EditableHeldShape.Oval -> {
                val c = cos(shape.rotationRad)
                val s = sin(shape.rotationRad)
                val dist = shape.ry + 36f * d
                (shape.cx + s * dist) to (shape.cy - c * dist)
            }
            is EditableHeldShape.Poly -> {
                val cx = (shape.vertices.minOf { it.first } + shape.vertices.maxOf { it.first }) / 2f
                val maxY = shape.vertices.maxOf { it.second }
                cx to (maxY + 38f * d)
            }
        }
    }

    // Work in paper pixels, discarding the dense cloud sampled while the nib rests.
    fun fitHeldLines(raw: FloatArray, d: Float): FloatArray? {
        if (raw.size < 4) return null
        val p = ArrayList<Pair<Float, Float>>()
        for (i in raw.indices step 2) {
            val last = p.lastOrNull()
            if (last == null || hypot(raw[i] - last.first, raw[i+1] - last.second) > d * 1.8f)
                p.add(raw[i] to raw[i+1])
        }
        val end = p.lastIndex
        if (end < 1) return null
        fun deviation(i: Int, a: Int, b: Int) = distToSegment(p[i].first, p[i].second,
            p[a].first, p[a].second, p[b].first, p[b].second)
        fun straight(a: Int, b: Int, minDp: Float): Boolean {
            val length = hypot(p[b].first - p[a].first, p[b].second - p[a].second)
            if (length < minDp * d) return false
            var travel = 0f
            for (i in a+1..b) {
                if (deviation(i,a,b) > maxOf(3.2f*d, length*.065f)) return false
                travel += hypot(p[i].first-p[i-1].first, p[i].second-p[i-1].second)
            }
            return travel < length * 1.24f
        }
        val a = p.first()
        val b = p.last()
        val k = (1 until end).maxByOrNull { deviation(it,0,end) }
        if (k != null && deviation(k,0,end) > 7*d && straight(0,k,28f) && straight(k,end,28f)) {
            val v = p[k]
            val first = snapToAxis(v.first,v.second,a.first,a.second)
            val last = snapToAxis(v.first,v.second,b.first,b.second)
            val poly = EditableHeldShape.Poly(listOf(first,v,last),false)
            val degrees = angleLabels(poly,1f,d).firstOrNull()?.degrees ?: return null
            if (degrees in 12..168) return floatArrayOf(first.first,first.second,v.first,v.second,last.first,last.second)
        }
        if (!straight(0,end,32f)) return null
        val tip = snapToAxis(a.first,a.second,b.first,b.second)
        return floatArrayOf(a.first,a.second,tip.first,tip.second)
    }

    fun angleLabels(shape: EditableHeldShape, zoom: Float, density: Float): List<HeldShapeAngleLabel> {
        if (shape !is EditableHeldShape.Poly) return emptyList()
        val verts = shape.vertices
        val n = verts.size
        if (n < 3) return emptyList()
        val d = density / zoom.coerceAtLeast(0.01f)
        val minLeg = 23f * d
        val indices = if (!shape.closed) (1 until n - 1).toList() else (0 until n).toList()
        val out = mutableListOf<HeldShapeAngleLabel>()
        for (i in indices) {
            val prev = verts[(i - 1 + n) % n]
            val cur = verts[i]
            val next = verts[(i + 1) % n]
            val v1x = prev.first - cur.first; val v1y = prev.second - cur.second
            val v2x = next.first - cur.first; val v2y = next.second - cur.second
            val l1 = hypot(v1x, v1y); val l2 = hypot(v2x, v2y)
            if (l1 < minLeg || l2 < minLeg) continue
            val u1x = v1x / l1; val u1y = v1y / l1
            val u2x = v2x / l2; val u2y = v2y / l2
            val dot = (u1x * u2x + u1y * u2y).coerceIn(-1f, 1f)
            val deg = (acos(dot) * 180f / PI.toFloat()).roundToInt().coerceIn(1, 179)
            val a1 = atan2(u1y, u1x) * 180f / PI.toFloat()
            val a2 = atan2(u2y, u2x) * 180f / PI.toFloat()
            var sweep = a2 - a1
            while (sweep > 180f) sweep -= 360f
            while (sweep < -180f) sweep += 360f
            val bx = u1x + u2x; val by = u1y + u2y
            val bLen = hypot(bx, by)
            val dirX = if (bLen > 1e-3f) bx / bLen else -u1y
            val dirY = if (bLen > 1e-3f) by / bLen else u1x
            val labelOffset = (19f / sin(abs(sweep) * PI.toFloat() / 360f).coerceAtLeast(.22f)).coerceIn(36f, 82f) * d
            out += HeldShapeAngleLabel(
                vx = cur.first,
                vy = cur.second,
                startAngleDeg = a1,
                sweepAngleDeg = sweep,
                labelX = cur.first + dirX * labelOffset,
                labelY = cur.second + dirY * labelOffset,
                degrees = deg,
            )
        }
        return out
    }

    fun hitTest(
        shape: EditableHeldShape,
        px: Float,
        py: Float,
        zoom: Float,
        density: Float,
        isFinger: Boolean,
    ): HeldShapeHit {
        val d = density / zoom.coerceAtLeast(0.01f)
        val handleReach = (if (isFinger) FINGER_HANDLE_DP else STYLUS_HANDLE_DP) * d
        val handles = controlHandles(shape)
        var bestIdx = -1
        var bestDist = Float.MAX_VALUE
        for (i in handles.indices) {
            val dist = hypot(px - handles[i].first, py - handles[i].second)
            if (dist < bestDist) { bestDist = dist; bestIdx = i }
        }
        if (bestIdx >= 0 && bestDist <= handleReach) {
            return HeldShapeHit(HeldShapeHitKind.Handle, handleIndex = bestIdx)
        }
        val rot = rotateButtonPos(shape, zoom, density)
        val rotateReach = (if (isFinger) FINGER_ROTATE_DP else STYLUS_HANDLE_DP) * d
        if (hypot(px - rot.first, py - rot.second) <= rotateReach) {
            return HeldShapeHit(HeldShapeHitKind.Rotate)
        }
        val bodyReach = BODY_HIT_DP * d
        val hitBody = when (shape) {
            is EditableHeldShape.Segment ->
                distToSegment(px, py, shape.ax, shape.ay, shape.bx, shape.by) <= bodyReach
            is EditableHeldShape.Oval -> {
                val dx = px - shape.cx
                val dy = py - shape.cy
                val c = cos(-shape.rotationRad)
                val s = sin(-shape.rotationRad)
                val lx = dx * c - dy * s
                val ly = dx * s + dy * c
                val rx = (shape.rx + bodyReach * 0.6f).coerceAtLeast(1f)
                val ry = (shape.ry + bodyReach * 0.6f).coerceAtLeast(1f)
                (lx * lx) / (rx * rx) + (ly * ly) / (ry * ry) <= 1f
            }
            is EditableHeldShape.Poly -> {
                val v = shape.vertices
                val segCount = if (shape.closed) v.size else v.size - 1
                val nearEdge = (0 until segCount).any { i ->
                    val a = v[i]; val b = v[(i + 1) % v.size]
                    distToSegment(px, py, a.first, a.second, b.first, b.second) <= bodyReach
                }
                nearEdge || (shape.closed && pointInPolygon(px, py, v))
            }
        }
        return if (hitBody) HeldShapeHit(HeldShapeHitKind.Body) else HeldShapeHit(HeldShapeHitKind.None)
    }

    fun routeOutsideTouch(isStylus: Boolean, fingerDrawing: Boolean): HeldShapeOutsideRoute =
        if (isStylus || fingerDrawing) HeldShapeOutsideRoute.CommitAndFallThrough
        else HeldShapeOutsideRoute.DismissOnTapOrNavigateCanvas

    fun applyDrag(
        startShape: EditableHeldShape,
        hit: HeldShapeHit,
        startX: Float,
        startY: Float,
        curX: Float,
        curY: Float,
        minRadiusPx: Float = 16f,
    ): EditableHeldShape = when (hit.kind) {
        HeldShapeHitKind.None -> startShape
        HeldShapeHitKind.Body -> translate(startShape, curX - startX, curY - startY)
        HeldShapeHitKind.Rotate -> {
            val (cx, cy) = center(startShape)
            val delta = atan2(curY - cy, curX - cx) - atan2(startY - cy, startX - cx)
            rotate(startShape, cx, cy, delta)
        }
        HeldShapeHitKind.Handle -> dragHandle(startShape, hit.handleIndex, curX, curY, minRadiusPx)
    }

    private fun translate(shape: EditableHeldShape, dx: Float, dy: Float): EditableHeldShape = when (shape) {
        is EditableHeldShape.Segment -> shape.copy(ax = shape.ax + dx, ay = shape.ay + dy, bx = shape.bx + dx, by = shape.by + dy)
        is EditableHeldShape.Oval -> shape.copy(cx = shape.cx + dx, cy = shape.cy + dy)
        is EditableHeldShape.Poly -> shape.copy(vertices = shape.vertices.map { (x, y) -> (x + dx) to (y + dy) })
    }

    private fun rotate(shape: EditableHeldShape, cx: Float, cy: Float, deltaRad: Float): EditableHeldShape {
        val c = cos(deltaRad); val s = sin(deltaRad)
        fun rot(x: Float, y: Float): Pair<Float, Float> {
            val dx = x - cx; val dy = y - cy
            return (cx + dx * c - dy * s) to (cy + dx * s + dy * c)
        }
        return when (shape) {
            is EditableHeldShape.Segment -> {
                val (nax, nay) = rot(shape.ax, shape.ay)
                val (nbx, nby) = rot(shape.bx, shape.by)
                shape.copy(ax = nax, ay = nay, bx = nbx, by = nby)
            }
            is EditableHeldShape.Oval -> shape.copy(rotationRad = shape.rotationRad + deltaRad)
            is EditableHeldShape.Poly -> shape.copy(vertices = shape.vertices.map { (x, y) -> rot(x, y) })
        }
    }

    private fun dragHandle(shape: EditableHeldShape, index: Int, curX: Float, curY: Float, minRadiusPx: Float): EditableHeldShape = when (shape) {
        is EditableHeldShape.Segment -> {
            if (index == 0) {
                val (sx, sy) = snapToAxis(shape.bx, shape.by, curX, curY)
                shape.copy(ax = sx, ay = sy)
            } else {
                val (sx, sy) = snapToAxis(shape.ax, shape.ay, curX, curY)
                shape.copy(bx = sx, by = sy)
            }
        }
        is EditableHeldShape.Oval -> {
            val c = cos(shape.rotationRad)
            val s = sin(shape.rotationRad)
            // Anchor the opposite pole so stretching one side feels pinned and direct.
            val handles = controlHandles(shape)
            val opp = handles[(index + 2) % 4]
            val dx = curX - opp.first
            val dy = curY - opp.second
            if (index == 0 || index == 2) {
                // Local Y axis unit vector from opposite pole toward dragged pole
                val ux = if (index == 0) s else -s
                val uy = if (index == 0) -c else c
                val span = (dx * ux + dy * uy).coerceAtLeast(minRadiusPx * 2f)
                var newRy = span / 2f
                if (abs(newRy - shape.rx) / maxOf(newRy, shape.rx) < 0.035f) newRy = shape.rx
                shape.copy(cx = opp.first + ux * newRy, cy = opp.second + uy * newRy, ry = newRy)
            } else {
                // Local X axis unit vector from opposite pole toward dragged pole
                val ux = if (index == 1) c else -c
                val uy = if (index == 1) s else -s
                val span = (dx * ux + dy * uy).coerceAtLeast(minRadiusPx * 2f)
                var newRx = span / 2f
                if (abs(newRx - shape.ry) / maxOf(newRx, shape.ry) < 0.035f) newRx = shape.ry
                shape.copy(cx = opp.first + ux * newRx, cy = opp.second + uy * newRx, rx = newRx)
            }
        }
        is EditableHeldShape.Poly -> {
            if (index !in shape.vertices.indices) return shape
            val updated = shape.vertices.toMutableList()
            val anchor = when {
                index > 0 -> shape.vertices[index - 1]
                shape.vertices.size > 1 -> shape.vertices[1]
                else -> null
            }
            updated[index] = if (anchor != null) snapToAxis(anchor.first, anchor.second, curX, curY) else (curX to curY)
            shape.copy(vertices = updated)
        }
    }

    private fun snapToAxis(anchorX: Float, anchorY: Float, x: Float, y: Float): Pair<Float, Float> {
        val dist = hypot(x - anchorX, y - anchorY)
        if (dist < 12f) return x to y
        val deg = abs(atan2(y - anchorY, x - anchorX)) * 180f / PI.toFloat()
        return when {
            deg < SNAP_AXIS_DEG || deg > 180f - SNAP_AXIS_DEG -> x to anchorY
            abs(deg - 90f) < SNAP_AXIS_DEG -> anchorX to y
            else -> x to y
        }
    }

    fun toNormalizedPoints(
        shape: EditableHeldShape,
        width: Float,
        height: Float,
        density: Float,
        infiniteCanvas: Boolean,
    ): List<InkPoint> {
        val w = width.coerceAtLeast(1f)
        val h = height.coerceAtLeast(1f)
        return when (shape) {
            is EditableHeldShape.Segment -> when {
                shape.isArrow -> {
                    val outline = ShapeGeometry.coded(
                        ShapeKind.Arrow,
                        Offset(shape.ax / w, shape.ay / h),
                        Offset(shape.bx / w, shape.by / h),
                        w,
                        h,
                        unbounded = infiniteCanvas,
                    )
                    outline.map { (at, code) -> InkPoint(at.x, at.y, code) }
                }
                shape.isHighlighter -> {
                    val steps = (hypot(shape.bx - shape.ax, shape.by - shape.ay) / (4f * density)).toInt().coerceIn(1, 400)
                    List(steps + 1) { i ->
                        val f = i / steps.toFloat()
                        InkPoint(
                            (shape.ax + (shape.bx - shape.ax) * f) / w,
                            (shape.ay + (shape.by - shape.ay) * f) / h,
                            shape.highlighterPressure,
                            i * 4L,
                        )
                    }
                }
                else -> listOf(
                    InkPoint(shape.ax / w, shape.ay / h, SolidPen.EDGE),
                    InkPoint(shape.bx / w, shape.by / h, SolidPen.EDGE),
                )
            }
            is EditableHeldShape.Oval -> {
                val c = cos(shape.rotationRad)
                val s = sin(shape.rotationRad)
                List(ELLIPSE_STEPS + 1) { i ->
                    val t = i * 2.0 * PI / ELLIPSE_STEPS
                    val lx = shape.rx * cos(t).toFloat()
                    val ly = shape.ry * sin(t).toFloat()
                    val px = shape.cx + lx * c - ly * s
                    val py = shape.cy + lx * s + ly * c
                    InkPoint(px / w, py / h, SolidPen.EDGE)
                }
            }
            is EditableHeldShape.Poly -> {
                val list = if (shape.closed) shape.vertices + shape.vertices.first() else shape.vertices
                list.map { (px, py) -> InkPoint(px / w, py / h, SolidPen.EDGE) }
            }
        }
    }

    private fun distToSegment(px: Float, py: Float, ax: Float, ay: Float, bx: Float, by: Float): Float {
        val dx = bx - ax; val dy = by - ay
        val lenSq = dx * dx + dy * dy
        val t = if (lenSq <= 1e-6f) 0f else (((px - ax) * dx + (py - ay) * dy) / lenSq).coerceIn(0f, 1f)
        return hypot(ax + t * dx - px, ay + t * dy - py)
    }

    private fun pointInPolygon(px: Float, py: Float, verts: List<Pair<Float, Float>>): Boolean {
        var inside = false
        var j = verts.lastIndex
        for (i in verts.indices) {
            val xi = verts[i].first; val yi = verts[i].second
            val xj = verts[j].first; val yj = verts[j].second
            val intersects = ((yi > py) != (yj > py)) &&
                (px < (xj - xi) * (py - yi) / ((yj - yi).takeIf { abs(it) > 1e-6f } ?: 1e-6f) + xi)
            if (intersects) inside = !inside
            j = i
        }
        return inside
    }
}
