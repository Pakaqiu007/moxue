package com.allient.folio

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import java.io.File
import java.util.UUID
import kotlin.math.*

/**
 * Pure-Kotlin declarative diagram renderer -> crisp high-DPI PNG Bitmap.
 * Zero WebView, zero JavaScript execution, safe offline local rendering for AI Coach VISUAL mode.
 */
internal fun renderCoachDiagram(diagram: InkDiagram, widthPx: Int = 1200, heightPx: Int = 900): Bitmap {
    val w = widthPx.coerceIn(320, 2400)
    val h = heightPx.coerceIn(240, 2400)
    val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val scaleUnit = min(w, h) / 900f

    // Clean white card with subtle rounded frame
    canvas.drawColor(Color.WHITE)
    val framePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(218, 226, 238)
        style = Paint.Style.STROKE
        strokeWidth = 2f * scaleUnit
    }
    val frameInset = 6f * scaleUnit
    canvas.drawRoundRect(
        RectF(frameInset, frameInset, w - frameInset, h - frameInset),
        18f * scaleUnit, 18f * scaleUnit, framePaint,
    )

    val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(24, 34, 48)
        textSize = 30f * scaleUnit
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    val captionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(86, 98, 114)
        textSize = 21f * scaleUnit
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        textAlign = Paint.Align.CENTER
    }

    val topMargin = (if (diagram.title.isNotBlank()) 78f else 34f) * scaleUnit
    val bottomMargin = (if (diagram.caption.isNotBlank()) 66f else 36f) * scaleUnit
    val sideMargin = 54f * scaleUnit

    fun fitLabel(raw: String, paint: Paint, maxWidth: Float): String {
        val single = CoachMathText.visibleSymbols(formatMathPlain(raw).replace('\n',' ').trim(),paint::hasGlyph)
        if (paint.measureText(single) <= maxWidth) return single
        var limit = single.length
        while (limit > 2) {
            limit = (limit * .84f).toInt()
            val preview = CoachMathText.visibleSymbols(coachMathPreview(raw,limit),paint::hasGlyph)
            if (paint.measureText(preview) <= maxWidth) return preview
        }
        return "…"
    }
    if (diagram.title.isNotBlank()) {
        canvas.drawText(fitLabel(diagram.title,titlePaint,w - 36f * scaleUnit), w * 0.5f, 48f * scaleUnit, titlePaint)
    }
    if (diagram.caption.isNotBlank()) {
        canvas.drawText(fitLabel(diagram.caption,captionPaint,w - 36f * scaleUnit), w * 0.5f, h - 24f * scaleUnit, captionPaint)
    }

    val plotRect = RectF(sideMargin, topMargin, w - sideMargin, h - bottomMargin)
    val xMin = diagram.xRange.first.toDouble()
    val xMax = diagram.xRange.second.toDouble()
    val yMin = diagram.yRange.first.toDouble()
    val yMax = diagram.yRange.second.toDouble()
    val spanX = (xMax - xMin).coerceAtLeast(1e-4)
    val spanY = (yMax - yMin).coerceAtLeast(1e-4)

    val scaleX: Double
    val scaleY: Double
    val originLeft: Double
    val originBottom: Double
    if (diagram.equalAspect) {
        val uniform = min(plotRect.width().toDouble() / spanX, plotRect.height().toDouble() / spanY)
        scaleX = uniform
        scaleY = uniform
        val usedW = spanX * uniform
        val usedH = spanY * uniform
        originLeft = plotRect.left + (plotRect.width() - usedW) * 0.5
        originBottom = plotRect.bottom - (plotRect.height() - usedH) * 0.5
    } else {
        scaleX = plotRect.width().toDouble() / spanX
        scaleY = plotRect.height().toDouble() / spanY
        originLeft = plotRect.left.toDouble()
        originBottom = plotRect.bottom.toDouble()
    }

    val viewLeft = originLeft.toFloat()
    val viewRight = (originLeft + spanX * scaleX).toFloat()
    val viewBottom = originBottom.toFloat()
    val viewTop = (originBottom - spanY * scaleY).toFloat()
    val clipBox = RectF(viewLeft, viewTop, viewRight, viewBottom)

    fun toPx(wx: Double): Float = (originLeft + (wx - xMin) * scaleX).toFloat()
    fun toPy(wy: Double): Float = (originBottom - (wy - yMin) * scaleY).toFloat()
    fun toPx(wx: Float): Float = toPx(wx.toDouble())
    fun toPy(wy: Float): Float = toPy(wy.toDouble())

    fun resolveColor(name: String): Int = when (name.lowercase()) {
        "ink", "black" -> Color.rgb(30, 38, 48)
        "primary", "blue" -> Color.rgb(36, 102, 214)
        "red" -> Color.rgb(212, 56, 56)
        "green" -> Color.rgb(30, 146, 86)
        "orange" -> Color.rgb(224, 122, 24)
        "purple" -> Color.rgb(124, 68, 206)
        "teal" -> Color.rgb(18, 140, 148)
        "gray", "grey", "muted" -> Color.rgb(120, 132, 148)
        else -> runCatching { Color.parseColor(name) }.getOrElse { Color.rgb(30, 38, 48) }
    }

    fun fillAlpha(color: Int, alpha: Int = 46): Int =
        Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))

    val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(235, 255, 255, 255)
        style = Paint.Style.STROKE
        strokeWidth = 6f * scaleUnit
        strokeJoin = Paint.Join.ROUND
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }
    val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }

    fun drawLabelText(
        text: String, x: Float, y: Float, color: Int,
        sizePx: Float = 22f * scaleUnit, align: Paint.Align = Paint.Align.CENTER,
    ) {
        if (text.isBlank()) return
        haloPaint.textSize = sizePx
        haloPaint.textAlign = align
        textPaint.textSize = sizePx
        textPaint.textAlign = align
        textPaint.color = color
        val pad = 22f * scaleUnit
        val clean = fitLabel(text,textPaint,w - 2f * pad)
        val width = textPaint.measureText(clean)
        val left = when (align) { Paint.Align.CENTER -> width / 2; Paint.Align.RIGHT -> width; else -> 0f }
        val clampedX = x.coerceIn(pad + left,max(pad + left,w - pad - (width - left)))
        val clampedY = y.coerceIn(topMargin * 0.65f, h - 18f * scaleUnit)
        canvas.drawText(clean, clampedX, clampedY, haloPaint)
        canvas.drawText(clean, clampedX, clampedY, textPaint)
    }

    fun niceStep(span: Double): Double {
        val rough = span / 6.0
        val mag = 10.0.pow(floor(log10(rough)))
        val norm = rough / mag
        val step = when {
            norm <= 1.2 -> 1.0
            norm <= 2.5 -> 2.0
            norm <= 5.5 -> 5.0
            else -> 10.0
        }
        return step * mag
    }

    fun formatTick(v: Double): String {
        val clean = if (abs(v) < 1e-9) 0.0 else v
        val rounded = clean.roundToLong()
        return if (abs(clean - rounded) < 1e-6) rounded.toString()
        else String.format(java.util.Locale.US, "%.2f", clean).trimEnd('0').trimEnd('.')
    }

    // 1. Grid
    if (diagram.showGrid) {
        val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(230, 236, 244)
            style = Paint.Style.STROKE
            strokeWidth = 1.4f * scaleUnit
        }
        val stepX = niceStep(spanX)
        val stepY = niceStep(spanY)
        var gx = ceil(xMin / stepX) * stepX
        var guard = 0
        while (gx <= xMax + stepX * 1e-4 && guard++ < 60) {
            val px = toPx(gx)
            canvas.drawLine(px, viewTop, px, viewBottom, gridPaint)
            gx += stepX
        }
        var gy = ceil(yMin / stepY) * stepY
        guard = 0
        while (gy <= yMax + stepY * 1e-4 && guard++ < 60) {
            val py = toPy(gy)
            canvas.drawLine(viewLeft, py, viewRight, py, gridPaint)
            gy += stepY
        }
    }

    fun drawArrowHead(tipX: Float, tipY: Float, angleRad: Double, size: Float, color: Int) {
        val spread = Math.toRadians(25.0)
        val p1x = tipX - (size * cos(angleRad - spread)).toFloat()
        val p1y = tipY - (size * sin(angleRad - spread)).toFloat()
        val p2x = tipX - (size * cos(angleRad + spread)).toFloat()
        val p2y = tipY - (size * sin(angleRad + spread)).toFloat()
        val path = Path().apply {
            moveTo(tipX, tipY)
            lineTo(p1x, p1y)
            lineTo(p2x, p2y)
            close()
        }
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color; style = Paint.Style.FILL }
        canvas.drawPath(path, p)
    }

    // 2. Axes
    if (diagram.showAxes) {
        val axisColor = Color.rgb(58, 70, 86)
        val axisPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = axisColor
            style = Paint.Style.STROKE
            strokeWidth = 2.4f * scaleUnit
        }
        val tickTextSize = 17f * scaleUnit
        val axisY = toPy(0.0).coerceIn(viewTop, viewBottom)
        val axisX = toPx(0.0).coerceIn(viewLeft, viewRight)
        // X axis
        canvas.drawLine(viewLeft, axisY, viewRight + 10f * scaleUnit, axisY, axisPaint)
        drawArrowHead(viewRight + 12f * scaleUnit, axisY, 0.0, 12f * scaleUnit, axisColor)
        drawLabelText(diagram.xLabel, viewRight + 22f * scaleUnit, axisY + 6f * scaleUnit, axisColor, 20f * scaleUnit)
        // Y axis
        canvas.drawLine(axisX, viewBottom, axisX, viewTop - 10f * scaleUnit, axisPaint)
        drawArrowHead(axisX, viewTop - 12f * scaleUnit, -PI / 2.0, 12f * scaleUnit, axisColor)
        drawLabelText(diagram.yLabel, axisX, viewTop - 18f * scaleUnit, axisColor, 20f * scaleUnit)

        val stepX = niceStep(spanX)
        val stepY = niceStep(spanY)
        var tx = ceil(xMin / stepX) * stepX
        var guard = 0
        while (tx <= xMax + stepX * 1e-4 && guard++ < 40) {
            if (abs(tx) > stepX * 0.05) {
                val px = toPx(tx)
                canvas.drawLine(px, axisY - 4f * scaleUnit, px, axisY + 4f * scaleUnit, axisPaint)
                drawLabelText(formatTick(tx), px, axisY + 21f * scaleUnit, axisColor, tickTextSize)
            }
            tx += stepX
        }
        var ty = ceil(yMin / stepY) * stepY
        guard = 0
        while (ty <= yMax + stepY * 1e-4 && guard++ < 40) {
            if (abs(ty) > stepY * 0.05) {
                val py = toPy(ty)
                canvas.drawLine(axisX - 4f * scaleUnit, py, axisX + 4f * scaleUnit, py, axisPaint)
                drawLabelText(formatTick(ty), axisX - 10f * scaleUnit, py + 6f * scaleUnit, axisColor, tickTextSize, Paint.Align.RIGHT)
            }
            ty += stepY
        }
        if (0.0 in xMin..xMax && 0.0 in yMin..yMax) {
            drawLabelText("O", axisX - 12f * scaleUnit, axisY + 20f * scaleUnit, axisColor, tickTextSize)
        }
    }

    val dashEffect = DashPathEffect(floatArrayOf(12f * scaleUnit, 8f * scaleUnit), 0f)
    val deferredLabels = mutableListOf<() -> Unit>()

    fun strokePaint(color: Int, width: Float, dashed: Boolean) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        style = Paint.Style.STROKE
        strokeWidth = width * scaleUnit
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        if (dashed) pathEffect = dashEffect
    }

    // 3. Draw fills & curves first (clipped to plot viewport)
    canvas.save()
    canvas.clipRect(clipBox.left - 8f * scaleUnit, clipBox.top - 8f * scaleUnit, clipBox.right + 8f * scaleUnit, clipBox.bottom + 8f * scaleUnit)

    for (el in diagram.elements) {
        when (el) {
            is DiagramElement.Polygon -> {
                val fill = el.fill ?: continue
                if (el.points.size < 3) continue
                val path = Path()
                el.points.forEachIndexed { i, (x, y) ->
                    if (i == 0) path.moveTo(toPx(x), toPy(y)) else path.lineTo(toPx(x), toPy(y))
                }
                path.close()
                canvas.drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = fillAlpha(resolveColor(fill), 44)
                    style = Paint.Style.FILL
                })
            }
            is DiagramElement.Circle -> {
                val fill = el.fill ?: continue
                if (el.radius <= 0f) continue
                val rx = (el.radius * scaleX).toFloat()
                val ry = (el.radius * scaleY).toFloat()
                val rect = RectF(toPx(el.cx) - rx, toPy(el.cy) - ry, toPx(el.cx) + rx, toPy(el.cy) + ry)
                val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = fillAlpha(resolveColor(fill), 44)
                    style = Paint.Style.FILL
                }
                if (el.startAngle != null && el.endAngle != null) {
                    val sweep = el.endAngle - el.startAngle
                    canvas.drawArc(rect, -el.startAngle, -sweep, true, p)
                } else {
                    canvas.drawOval(rect, p)
                }
            }
            is DiagramElement.Curve -> {
                val expr = runCatching { SafeMathExpr.parse(el.expr) }.getOrNull() ?: continue
                val dMin = (el.domain?.first?.toDouble() ?: xMin).coerceIn(xMin, xMax)
                val dMax = (el.domain?.second?.toDouble() ?: xMax).coerceIn(xMin, xMax)
                if (dMax <= dMin) continue
                val col = resolveColor(el.color)
                val samples = 480
                val path = Path()
                val shadePath = if (el.shadeToZero) Path() else null
                val zeroY = toPy(0.0).coerceIn(viewTop, viewBottom)
                var penDown = false
                var prevPy = 0f
                var labelX = Float.NaN
                var labelY = Float.NaN
                var shadeStartX = 0f
                var lastValidX = 0f
                val maxJump = clipBox.height() * 1.15f

                for (i in 0..samples) {
                    val wx = dMin + (dMax - dMin) * i / samples
                    val wy = expr.eval(wx)
                    val visible = wy.isFinite() && wy >= yMin - spanY * 0.5 && wy <= yMax + spanY * 0.5
                    if (!visible) {
                        if (penDown && shadePath != null) {
                            shadePath.lineTo(lastValidX, zeroY)
                            shadePath.lineTo(shadeStartX, zeroY)
                            shadePath.close()
                        }
                        penDown = false
                        continue
                    }
                    val px = toPx(wx)
                    val py = toPy(wy)
                    if (penDown && abs(py - prevPy) > maxJump) {
                        if (shadePath != null) {
                            shadePath.lineTo(lastValidX, zeroY)
                            shadePath.lineTo(shadeStartX, zeroY)
                            shadePath.close()
                        }
                        penDown = false
                    }
                    if (!penDown) {
                        path.moveTo(px, py)
                        shadePath?.moveTo(px, zeroY)
                        shadePath?.lineTo(px, py)
                        shadeStartX = px
                        penDown = true
                    } else {
                        path.lineTo(px, py)
                        shadePath?.lineTo(px, py)
                    }
                    prevPy = py
                    lastValidX = px
                    if (i == (samples * 0.72).toInt() && py in (viewTop + 18f)..(viewBottom - 18f)) {
                        labelX = px
                        labelY = py - 16f * scaleUnit
                    }
                }
                if (penDown && shadePath != null) {
                    shadePath.lineTo(lastValidX, zeroY)
                    shadePath.lineTo(shadeStartX, zeroY)
                    shadePath.close()
                }
                if (shadePath != null) {
                    canvas.drawPath(shadePath, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = fillAlpha(col, 42)
                        style = Paint.Style.FILL
                    })
                }
                canvas.drawPath(path, strokePaint(col, 3.2f, el.dashed))
                if (el.label.isNotBlank()) {
                    val lx = if (labelX.isFinite()) labelX else (viewLeft + viewRight) * 0.7f
                    val ly = if (labelY.isFinite()) labelY else viewTop + 34f * scaleUnit
                    deferredLabels += { drawLabelText(el.label, lx, ly, col, 21f * scaleUnit) }
                }
            }
            else -> Unit
        }
    }

    // 4. Geometric strokes, shapes, angles, arrows
    for (el in diagram.elements) {
        when (el) {
            is DiagramElement.Polygon -> {
                if (el.points.size < 3) continue
                val col = resolveColor(el.color)
                val path = Path()
                el.points.forEachIndexed { i, (x, y) ->
                    if (i == 0) path.moveTo(toPx(x), toPy(y)) else path.lineTo(toPx(x), toPy(y))
                }
                path.close()
                canvas.drawPath(path, strokePaint(col, 2.8f, el.dashed))
                if (el.label.isNotBlank()) {
                    val cx = el.points.map { toPx(it.first) }.average().toFloat()
                    val cy = el.points.map { toPy(it.second) }.average().toFloat()
                    deferredLabels += { drawLabelText(el.label, cx, cy, col, 21f * scaleUnit) }
                }
            }
            is DiagramElement.Polyline -> {
                if (el.points.size < 2) continue
                val col = resolveColor(el.color)
                val path = Path()
                val pts = el.points.map { toPx(it.first) to toPy(it.second) }
                path.moveTo(pts.first().first, pts.first().second)
                if (el.smooth && pts.size >= 3) {
                    for (i in 1 until pts.size - 1) {
                        val midX = (pts[i].first + pts[i + 1].first) * 0.5f
                        val midY = (pts[i].second + pts[i + 1].second) * 0.5f
                        path.quadTo(pts[i].first, pts[i].second, midX, midY)
                    }
                    path.lineTo(pts.last().first, pts.last().second)
                } else {
                    for (i in 1 until pts.size) path.lineTo(pts[i].first, pts[i].second)
                }
                canvas.drawPath(path, strokePaint(col, 2.8f, el.dashed))
                if (el.label.isNotBlank()) {
                    val mid = pts[pts.size / 2]
                    deferredLabels += { drawLabelText(el.label, mid.first, mid.second - 14f * scaleUnit, col, 20f * scaleUnit) }
                }
            }
            is DiagramElement.Circle -> {
                if (el.radius <= 0f) continue
                val col = resolveColor(el.color)
                val rx = (el.radius * scaleX).toFloat()
                val ry = (el.radius * scaleY).toFloat()
                val cx = toPx(el.cx)
                val cy = toPy(el.cy)
                val rect = RectF(cx - rx, cy - ry, cx + rx, cy + ry)
                val p = strokePaint(col, 2.8f, el.dashed)
                if (el.startAngle != null && el.endAngle != null) {
                    val sweep = el.endAngle - el.startAngle
                    canvas.drawArc(rect, -el.startAngle, -sweep, false, p)
                } else {
                    canvas.drawOval(rect, p)
                }
                if (el.label.isNotBlank()) {
                    deferredLabels += { drawLabelText(el.label, cx, cy - ry - 12f * scaleUnit, col, 20f * scaleUnit) }
                }
            }
            is DiagramElement.Segment -> {
                val col = resolveColor(el.color)
                val x1 = toPx(el.x1); val y1 = toPy(el.y1)
                val x2 = toPx(el.x2); val y2 = toPy(el.y2)
                canvas.drawLine(x1, y1, x2, y2, strokePaint(col, el.strokeWidth, el.dashed))
                val dx = x2 - x1; val dy = y2 - y1
                val len = hypot(dx, dy).coerceAtLeast(1f)
                val nx = -dy / len; val ny = dx / len
                if (el.ticks in 1..4) {
                    val tickPaint = strokePaint(col, 2f, false)
                    val mx = (x1 + x2) * 0.5f; val my = (y1 + y2) * 0.5f
                    val spacing = 7f * scaleUnit
                    val halfTick = 7f * scaleUnit
                    for (t in 0 until el.ticks) {
                        val offset = (t - (el.ticks - 1) * 0.5f) * spacing
                        val tx = mx + dx / len * offset
                        val ty = my + dy / len * offset
                        canvas.drawLine(tx - nx * halfTick, ty - ny * halfTick, tx + nx * halfTick, ty + ny * halfTick, tickPaint)
                    }
                }
                if (el.label.isNotBlank()) {
                    val lx = (x1 + x2) * 0.5f + nx * 18f * scaleUnit
                    val ly = (y1 + y2) * 0.5f + ny * 18f * scaleUnit
                    deferredLabels += { drawLabelText(el.label, lx, ly, col, 21f * scaleUnit) }
                }
            }
            is DiagramElement.Arrow -> {
                val col = resolveColor(el.color)
                val x1 = toPx(el.x1); val y1 = toPy(el.y1)
                val x2 = toPx(el.x2); val y2 = toPy(el.y2)
                val angle = atan2((y2 - y1).toDouble(), (x2 - x1).toDouble())
                val headLen = 15f * scaleUnit
                val lineEndX = x2 - (headLen * 0.72 * cos(angle)).toFloat()
                val lineEndY = y2 - (headLen * 0.72 * sin(angle)).toFloat()
                canvas.drawLine(x1, y1, lineEndX, lineEndY, strokePaint(col, el.strokeWidth, el.dashed))
                drawArrowHead(x2, y2, angle, headLen, col)
                if (el.label.isNotBlank()) {
                    val dx = x2 - x1; val dy = y2 - y1
                    val len = hypot(dx, dy).coerceAtLeast(1f)
                    val nx = -dy / len; val ny = dx / len
                    val lx = (x1 + x2) * 0.5f + nx * 20f * scaleUnit
                    val ly = (y1 + y2) * 0.5f + ny * 20f * scaleUnit
                    deferredLabels += { drawLabelText(el.label, lx, ly, col, 22f * scaleUnit) }
                }
            }
            is DiagramElement.Angle -> {
                val col = resolveColor(el.color)
                val vx = toPx(el.vertex.first); val vy = toPy(el.vertex.second)
                val ax = toPx(el.from.first) - vx; val ay = toPy(el.from.second) - vy
                val bx = toPx(el.to.first) - vx; val by = toPy(el.to.second) - vy
                val la = hypot(ax, ay).coerceAtLeast(1f)
                val lb = hypot(bx, by).coerceAtLeast(1f)
                val uax = ax / la; val uay = ay / la
                val ubx = bx / lb; val uby = by / lb
                val p = strokePaint(col, 2.3f, false)
                if (el.rightAngle) {
                    val s = min(22f * scaleUnit, min(la, lb) * 0.35f)
                    val p1x = vx + uax * s; val p1y = vy + uay * s
                    val p2x = p1x + ubx * s; val p2y = p1y + uby * s
                    val p3x = vx + ubx * s; val p3y = vy + uby * s
                    val path = Path().apply { moveTo(p1x, p1y); lineTo(p2x, p2y); lineTo(p3x, p3y) }
                    canvas.drawPath(path, p)
                    if (el.label.isNotBlank()) {
                        val lx = vx + (uax + ubx) * s * 1.15f
                        val ly = vy + (uay + uby) * s * 1.15f
                        deferredLabels += { drawLabelText(el.label, lx, ly, col, 19f * scaleUnit) }
                    }
                } else {
                    val r = min(32f * scaleUnit, min(la, lb) * 0.35f)
                    val a1 = Math.toDegrees(atan2(uay.toDouble(), uax.toDouble())).toFloat()
                    val a2 = Math.toDegrees(atan2(uby.toDouble(), ubx.toDouble())).toFloat()
                    var sweep = a2 - a1
                    while (sweep > 180f) sweep -= 360f
                    while (sweep < -180f) sweep += 360f
                    canvas.drawArc(RectF(vx - r, vy - r, vx + r, vy + r), a1, sweep, false, p)
                    if (el.label.isNotBlank()) {
                        val midRad = Math.toRadians((a1 + sweep * 0.5f).toDouble())
                        val lx = vx + (r + 18f * scaleUnit) * cos(midRad).toFloat()
                        val ly = vy + (r + 18f * scaleUnit) * sin(midRad).toFloat() + 6f * scaleUnit
                        deferredLabels += { drawLabelText(el.label, lx, ly, col, 20f * scaleUnit) }
                    }
                }
            }
            else -> Unit
        }
    }

    canvas.restore()

    // 5. Points & standalone labels (unclipped so edge vertex labels remain legible)
    for (el in diagram.elements) {
        when (el) {
            is DiagramElement.Point -> {
                val col = resolveColor(el.color)
                val px = toPx(el.x); val py = toPy(el.y)
                val r = 5.5f * scaleUnit
                canvas.drawCircle(px, py, r + 2.5f * scaleUnit, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.WHITE; style = Paint.Style.FILL
                })
                canvas.drawCircle(px, py, r, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = col
                    style = if (el.filled) Paint.Style.FILL else Paint.Style.STROKE
                    strokeWidth = 2.5f * scaleUnit
                })
                if (el.label.isNotBlank()) {
                    val d = 16f * scaleUnit
                    val (ox, oy) = when (el.labelPos) {
                        "top" -> 0f to -d
                        "bottom" -> 0f to (d + 10f * scaleUnit)
                        "left" -> -(d + 6f * scaleUnit) to 6f * scaleUnit
                        "right" -> (d + 6f * scaleUnit) to 6f * scaleUnit
                        "tl" -> -d to -d * 0.8f
                        "bl" -> -d to (d + 8f * scaleUnit)
                        "br" -> d to (d + 8f * scaleUnit)
                        else -> d to -d * 0.8f
                    }
                    deferredLabels += { drawLabelText(el.label, px + ox, py + oy, col, 22f * scaleUnit) }
                }
            }
            is DiagramElement.Label -> {
                val col = resolveColor(el.color)
                val px = toPx(el.x); val py = toPy(el.y)
                deferredLabels += { drawLabelText(el.text, px, py, col, (el.size * 1.35f) * scaleUnit) }
            }
            else -> Unit
        }
    }

    deferredLabels.forEach { it() }
    return bitmap
}

/**
 * Renders [diagram] locally to a crisp PNG inside `filesDir/media/coach_diagrams/` and returns
 * a path compatible with `InkImage(path = ...)`, `NotebookImageStore`, and notebook backup/export.
 */
internal fun saveCoachDiagramPng(
    diagram: InkDiagram,
    filesDir: File,
    widthPx: Int = 1200,
    heightPx: Int = 900,
): SavedCoachDiagram {
    val dir = File(filesDir, "media/coach_diagrams").apply { mkdirs() }
    val name = "diag-${UUID.randomUUID()}.png"
    val file = File(dir, name)
    val bmp = renderCoachDiagram(diagram, widthPx, heightPx)
    try {
        file.outputStream().use { out ->
            check(bmp.compress(Bitmap.CompressFormat.PNG, 100, out))
        }
        return SavedCoachDiagram("media/coach_diagrams/$name", bmp.width, bmp.height)
    } finally {
        bmp.recycle()
    }
}
