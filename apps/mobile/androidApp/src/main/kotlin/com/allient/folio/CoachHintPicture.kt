package com.allient.folio

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.TextPaint
import androidx.compose.ui.graphics.toArgb
import kotlin.math.roundToInt

internal enum class CoachHintStyle(val key: String, val label: String) {
    SKYDIVE("skydive", "纸面贴行批注"),
    PICTURE("picture", "卡片查看");

    companion object {
        const val PREFERENCE = "coachPaperHintStyle"
        fun fromKey(value: String?) = when (value) {
            "picture", "card" -> PICTURE
            else -> SKYDIVE
        }
    }
}

/**
 * The A-style hint lives in the same paper coordinate system as the original handwriting.
 * Its rows and button are measured once per visible level. No bitmap capture or new query.
 */
internal class CoachHintPicture(
    cue: PaperCue,
    typeface: Typeface,
    widthLimit: Int,
    private val scale: Float,
    darkPaper: Boolean,
) {
    private val colors = FolioColors.paperNotes(darkPaper)
    private val nextStep = cue.tone == PaperTone.NEXT_STEP
    private val activeRow = if (!nextStep) colors.activeRow.toArgb()
        else if (darkPaper) 0xff202f44.toInt() else 0xffeaf2fd.toInt()
    val ink = (if (nextStep) colors.next else colors.hint).toArgb()
    private val title = if (nextStep) "下一步" else "分步提示"
    private val maxLevel = cue.hintMax.coerceIn(1, MAX_GUIDANCE)
    private val level = cue.hintLevel.coerceIn(1, maxLevel)
    private val header = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 19f * scale
        isFakeBoldText = true
    }
    private val cta = Paint(header).apply { textSize = 20f * scale; textAlign = Paint.Align.CENTER }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.8f * scale
    }
    private val pad = 14f * scale
    private val rowPad = 12f * scale
    private val rowY = 7.5f * scale
    private val gap = 7f * scale
    val width = minOf(widthLimit.toFloat(), 416f * scale)
    val height: Float
    val overflow: Boolean
    val button: RectF?
    val lines: List<SkydiveCoachPainter.FrozenTextLine>

    init {
        val innerWidth = (width - 2f * pad - 2f * rowPad - 5f * scale).toInt().coerceAtLeast(52)
        var y = 66f * scale
        var overflowed = false
        lines = cue.allLines.mapIndexed { index, line ->
            val current = index == level - 1
            val stage = cue.hintStages.getOrNull(index).orEmpty()
            val label = if (stage.isBlank()) "${index + 1}. " else "${index + 1} · $stage  "
            val paint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG)
            paint.typeface = typeface
            paint.textSize = (if (current) 24.5f else 22f) * scale
            paint.isFakeBoldText = current
            paint.color = if (current) ink else colors.body.toArgb()
            val source = label + line
            var row = CoachCanvasLayout.layoutBalancedPaperMath(source, paint, innerWidth, innerWidth)
            if (row.overflow) {
                // Android may hang a full-width comma beyond the line end. Reflow with
                // a trailing ideograph of breathing room. Never clip an unbreakable span.
                val narrower = layoutCoachMath(source, paint, (innerWidth - paint.textSize.toInt()).coerceAtLeast(48))
                if (!narrower.overflow) row = narrower
            }
            overflowed = overflowed || row.overflow
            val top = y
            val bottom = top + row.heightPx + rowY * 2f
            y = bottom + gap
            SkydiveCoachPainter.FrozenTextLine(row.layout, paint, current, top + rowY, top, bottom)
        }
        height = y - gap + pad
        overflow = overflowed
        val btnW = minOf(144f * scale, (width - pad * 2f) * 0.44f).coerceAtLeast(78f * scale)
        if (btnW < 120f * scale) cta.textSize = (17.5f * scale).coerceAtLeast(13f)
        button = if (level < maxLevel)
            RectF(width - pad - btnW, 9f * scale, width - pad, 56f * scale)
        else null
    }

    fun draw(canvas: Canvas, frame: RectF, fade: Float) {
        val alpha = (255f * fade).roundToInt().coerceIn(0, 255)
        val radius = 17f * scale
        canvas.save()
        canvas.translate(frame.left, frame.top)
        fill.color = colors.card.toArgb()
        fill.alpha = alpha
        canvas.drawRoundRect(0f, 0f, width, height, radius, radius, fill)
        outline.color = ink
        outline.alpha = (alpha * .63f).roundToInt()
        canvas.drawRoundRect(0f, 0f, width, height, radius, radius, outline)
        header.color = ink
        header.alpha = alpha
        canvas.drawText(title, pad + 5f * scale, 40f * scale, header)
        val dotStart = pad + 23f * scale + header.measureText(title)
        fill.color = ink
        for (i in 1..maxLevel) {
            fill.alpha = if (i <= level) alpha else alpha / 4
            canvas.drawCircle(dotStart + (i - 1) * 15f * scale, 33f * scale, 4.6f * scale, fill)
        }
        val target = button
        if (target != null) {
            fill.alpha = alpha
            canvas.drawRoundRect(target, 23f * scale, 23f * scale, fill)
            cta.color = colors.card.toArgb()
            cta.alpha = alpha
            canvas.drawText("继续提示  ›", target.centerX(), target.centerY() - (cta.ascent() + cta.descent()) / 2f, cta)
        } else {
            cta.color = colors.muted.toArgb()
            cta.alpha = alpha
            canvas.drawText("已全部展开", width - pad - 54f * scale, 40f * scale, cta)
        }
        for (row in lines) {
            fill.color = if (row.isPrimary) activeRow else colors.inactiveRow.toArgb()
            fill.alpha = alpha
            canvas.drawRoundRect(pad, row.rowTop, width - pad, row.rowBottom, rowPad, rowPad, fill)
            if (row.isPrimary) {
                fill.color = ink
                fill.alpha = alpha
                canvas.drawRoundRect(pad, row.rowTop + gap, pad + 4.5f * scale, row.rowBottom - gap, gap, gap, fill)
            }
            row.paint.alpha = alpha
            canvas.save()
            canvas.translate(pad + rowPad + 3f * scale, row.offsetY)
            row.layout.draw(canvas)
            canvas.restore()
        }
        canvas.restore()
    }
}
