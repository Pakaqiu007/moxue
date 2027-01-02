package com.allient.folio

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.ReplacementSpan
import android.text.style.StyleSpan
import androidx.compose.foundation.Canvas as ComposeCanvas
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.em
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/** Baseline coordinates in pixels. A span's metrics come from exactly the same box as its drawing. */
private class MathBox(
    val width: Float, val up: Float, val down: Float,
    val draw: (Canvas, Float, Float, Int) -> Unit,
) {
    fun scale(factor: Float): MathBox {
        if (factor == 1f) return this
        return MathBox(width*factor,up*factor,down*factor) { c,x,y,color ->
            c.save()
            c.translate(x,y)
            c.scale(factor,factor)
            draw(c,0f,0f,color)
            c.restore()
        }
    }
}

private class MathTypesetter(private val base: Paint) {
    private val em = base.textSize.coerceAtLeast(1f)
    private val axis = em * .31f
    private val pen = Paint(base).apply {
        style = Paint.Style.STROKE
        strokeWidth = max(1f, em * .058f)
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
        textAlign = Paint.Align.LEFT
    }

    private fun glyph(raw: String, bold: Boolean = false): MathBox {
        val p = Paint(base).apply {
            isFakeBoldText = base.isFakeBoldText || bold
            textAlign = Paint.Align.LEFT
            style = Paint.Style.FILL
        }
        val text = CoachMathText.visibleSymbols(raw.replace('\n',' ').replace('\t',' '), p::hasGlyph)
        val fm = p.fontMetrics
        return MathBox(p.measureText(text),-fm.ascent,fm.descent) { c,x,y,color ->
            p.color = color
            c.drawText(text,x,y,p)
        }
    }

    private fun scripts(sub: MathSegment?, sup: MathSegment?): MathBox {
        fun content(value: MathSegment?): MathBox? = when (value) {
            is MathSegment.Run -> glyph(value.text).scale(.70f)
            is MathSegment.Script -> row(value.body).scale(.73f)
            else -> null
        }
        val a = content(sup)
        val b = content(sub)
        val lift = max(.46f*em,(a?.down ?: 0f)+.26f*em)
        val drop = if (a == null) .24f*em else max(.38f*em,(b?.up ?: 0f)-.16f*em)
        return MathBox(max(a?.width ?: 0f,b?.width ?: 0f) + em*.06f,
            max(em*.8f, (a?.up ?: 0f) + lift), if (b == null) 0f else b.down + drop) { c,x,y,color ->
            a?.draw?.invoke(c,x,y-lift,color)
            b?.draw?.invoke(c,x,y+drop,color)
        }
    }

    fun row(parts: List<MathSegment>): MathBox {
        if (parts.isEmpty()) return glyph("")
        val boxes = mutableListOf<MathBox>()
        var i = 0
        while (i < parts.size) {
            val part = parts[i++]
            if (part.isScript()) {
                val other = parts.getOrNull(i)?.takeIf { it.isScript() && it.isLower() != part.isLower() }
                if (other != null) i++
                boxes += if (part.isLower()) scripts(part,other) else scripts(other,part)
                continue
            }
            boxes += when (part) {
                is MathSegment.Run -> glyph(part.text,part.style == MathRunStyle.BOLD)
                is MathSegment.Script -> row(part.body)
                is MathSegment.Fraction -> {
                    val n = part.numerator.ifEmpty { part.num.map { MathSegment.Run(it.text,it.style) } }
                    val d = part.denominator.ifEmpty { part.den.map { MathSegment.Run(it.text,it.style) } }
                    fraction(row(n),row(d))
                }
                is MathSegment.Sqrt -> radical(row(part.radicand.ifEmpty {
                    part.body.map { MathSegment.Run(it.text,it.style) }
                }),part.index)
                is MathSegment.Grid -> grid(part)
                is MathSegment.Accent -> accent(row(part.body),part.symbol,part.body)
                is MathSegment.Labelled -> labelled(part)
            }
        }
        if (boxes.size == 1) return boxes.first()
        val width = boxes.sumOf { it.width.toDouble() }.toFloat()
        return MathBox(width,boxes.maxOf { it.up },boxes.maxOf { it.down }) { c,x,y,color ->
            var cursor = x
            for (index in boxes.indices) {
                val item = boxes[index]
                item.draw(c,cursor,y,color)
                cursor += item.width
            }
        }
    }

    /** A row operation is one unbreakable box. Stretch the shaft only, never its labels. */
    private fun labelled(part: MathSegment.Labelled): MathBox {
        val above = part.above.takeIf { it.isNotEmpty() }?.let { row(it).scale(.76f) }
        val below = part.below.takeIf { it.isNotEmpty() }?.let { row(it).scale(.76f) }
        val labelWidth = max(above?.width ?: 0f, below?.width ?: 0f)
        val base = if (part.extend == null) row(part.body) else {
            val w = max(em * 1.65f,labelWidth + .58f * em)
            val symbol = part.extend
            val doubled = symbol in setOf("⇐","⇒","⇔","=")
            val right = symbol in setOf("→","↔","⇒","⇔")
            val left = symbol in setOf("←","↔","⇐","⇔")
            val h = if (doubled) .22f * em else .16f * em
            MathBox(w,axis + h,max(.03f * em,h - axis)) { c,x,y,color ->
                val l = x+.09f*em
                val r = x+w-.09f*em
                val cy = y-axis
                pen.color = color
                if (doubled) {
                    val offset = .085f * em
                    val a = if (left) l+.11f*em else l
                    val b = if (right) r-.11f*em else r
                    c.drawLine(a,cy-offset,b,cy-offset,pen)
                    c.drawLine(a,cy+offset,b,cy+offset,pen)
                } else c.drawLine(l,cy,r,cy,pen)
                fun head(at: Float,dx: Float) {
                    c.drawLine(at,cy,at+dx,cy-h,pen)
                    c.drawLine(at,cy,at+dx,cy+h,pen)
                }
                if (left) head(l,.27f*em)
                if (right) head(r,-.27f*em)
            }
        }
        val w = max(base.width,labelWidth)+.16f*em
        val gap = .055f*em
        val up = base.up + (above?.let { it.up+it.down+gap } ?: 0f)
        val down = base.down + (below?.let { it.up+it.down+gap } ?: 0f)
        return MathBox(w,up,down) { c,x,y,color ->
            base.draw(c,x+(w-base.width)/2,y,color)
            above?.draw?.invoke(c,x+(w-above.width)/2,y-base.up-gap-above.down,color)
            below?.draw?.invoke(c,x+(w-below.width)/2,y+base.down+gap+below.up,color)
        }
    }

    private fun fraction(num: MathBox, den: MathBox): MathBox {
        val a = num.scale(.86f)
        val b = den.scale(.86f)
        val w = max(a.width,b.width) + .34f * em
        val gap = em * .13f
        return MathBox(w,axis + gap + a.down + a.up,b.down + b.up + gap - axis) { c,x,y,color ->
            val line = y-axis
            a.draw(c,x+(w-a.width)/2,line-gap-a.down,color)
            pen.color = color
            c.drawLine(x+.06f*em,line,x+w-.06f*em,line,pen)
            b.draw(c,x+(w-b.width)/2,line+gap+b.up,color)
        }
    }

    private fun radical(body: MathBox, index: String?): MathBox {
        val idx = index?.let { glyph(it).scale(.58f) }
        val offset = max(.64f * em,(idx?.width ?: 0f) + .39f * em)
        val w = offset + body.width + em * .14f
        val bar = body.up + .11f * em
        val lift = min(.6f*em,bar*.65f)
        val up = max(bar + .09f * em,(idx?.up ?: 0f) + lift)
        val path = Path().apply {
            moveTo(offset-.61f*em,-.24f*em)
            lineTo(offset-.46f*em,-.32f*em)
            lineTo(offset-.29f*em,body.down*.65f)
            lineTo(offset-.04f*em,-bar)
            lineTo(w-.04f*em,-bar)
        }
        return MathBox(w,up,body.down+.04f*em) { c,x,y,color ->
            pen.color = color
            c.save()
            c.translate(x,y)
            c.drawPath(path,pen)
            c.restore()
            idx?.draw?.invoke(c,x,y-lift,color)
            body.draw(c,x+offset,y,color)
        }
    }

    private fun accent(body: MathBox, symbol: String, parts: List<MathSegment>): MathBox {
        // Use the actual top of a single glyph. In a physics expression, a dot far
        // above the x-height is easily mistaken for a mark on the preceding line.
        val run = parts.singleOrNull() as? MathSegment.Run
        val inkHeight = run?.text?.takeIf { it.isNotBlank() }?.let { text ->
            val bounds = android.graphics.Rect()
            base.getTextBounds(text,0,text.length,bounds)
            (-bounds.top).toFloat().takeIf { it > 0f }
        } ?: body.up
        val top = inkHeight + (if (symbol == "→") .24f else .17f)*em
        val w = max(em*(if(symbol == "¨") .56f else .48f),body.width)
        val mark = if (symbol == "~") glyph(symbol).scale(.76f) else null
        val dot = if (symbol == "·" || symbol == "¨") Paint(base).apply {
            style = Paint.Style.FILL
            isAntiAlias = true
        } else null
        return MathBox(w,max(body.up,top+.22f*em),body.down) { c,x,y,color ->
            body.draw(c,x+(w-body.width)*.5f,y,color)
            if (dot != null) {
                dot.color = color
                val cx = x+w*.5f
                val radius = max(.085f*em, min(em*.1f,1.2f))
                if (symbol == "·") c.drawCircle(cx,y-top,radius,dot)
                else {
                    c.drawCircle(cx-.145f*em,y-top,radius,dot)
                    c.drawCircle(cx+.145f*em,y-top,radius,dot)
                }
            } else if (symbol == "^") {
                pen.color = color
                c.drawLine(x,y-top+.04f*em,x+w*.5f,y-top-.11f*em,pen)
                c.drawLine(x+w*.5f,y-top-.11f*em,x+w,y-top+.04f*em,pen)
            } else if (mark != null) mark.draw(c,x+(w-mark.width)*.5f,y-top+em*.24f,color)
            else {
                pen.color = color
                c.drawLine(x,y-top,x+w,y-top,pen)
                if (symbol == "→") {
                    c.drawLine(x+w,y-top,x+w-.21f*em,y-top-.14f*em,pen)
                    c.drawLine(x+w,y-top,x+w-.21f*em,y-top+.14f*em,pen)
                }
            }
        }
    }

    private fun fence(symbol: String, h: Float, left: Boolean): Path {
        val w = .32f * em
        val x = if (left) .1f*em else .42f*em
        val inward = if (left) w else -w
        return Path().apply {
            when (symbol) {
                "[","]","⌊","⌋","⌈","⌉" -> {
                    moveTo(if (symbol in "⌊⌋") x else x+inward,0f)
                    lineTo(x,0f); lineTo(x,h)
                    if (symbol !in "⌈⌉") lineTo(x+inward,h)
                }
                "(",")" -> {
                    moveTo(x+inward,0f); cubicTo(x-inward*.24f,h*.14f,x-inward*.24f,h*.86f,x+inward,h)
                }
                "{","}" -> {
                    val k = min(.4f*em,h*.16f)
                    val mid = x + inward*.48f
                    moveTo(x+inward,0f)
                    quadTo(mid,0f,mid,k)
                    lineTo(mid,h*.5f-k)
                    quadTo(mid,h*.5f,x,h*.5f)
                    quadTo(mid,h*.5f,mid,h*.5f+k)
                    lineTo(mid,h-k)
                    quadTo(mid,h,x+inward,h)
                }
                "|","‖" -> {
                    moveTo(x,0f); lineTo(x,h)
                    if (symbol == "‖") { moveTo(x+inward*.6f,0f); lineTo(x+inward*.6f,h) }
                }
                "⟨","⟩" -> { moveTo(x+inward,0f); lineTo(x,h/2); lineTo(x+inward,h) }
            }
        }
    }

    private fun grid(g: MathSegment.Grid): MathBox {
        val cells = g.rows.map { r -> r.map(::row) }
        val count = cells.maxOf { it.size }
        val widths = FloatArray(count) { col -> cells.maxOf { it.getOrNull(col)?.width ?: 0f } }
        val xs = FloatArray(count)
        val ys = FloatArray(cells.size)
        val gap = em * if (g.kind in setOf("aligned","align","split")) .23f else .67f
        val leftW = if (g.left.isEmpty()) 0f else .55f * em
        val rightW = if (g.right.isEmpty()) 0f else .55f * em
        var w = leftW + if (0 in g.rules) gap*.6f else 0f
        for (i in xs.indices) {
            if (i > 0) w += gap
            xs[i] = w
            w += widths[i]
        }
        if (count in g.rules) w += gap*.6f
        val hGap = em * .22f
        var h = hGap*.52f
        for (i in cells.indices) {
            val line = cells[i]
            ys[i] = h + line.maxOf { it.up }
            h = ys[i] + line.maxOf { it.down } + if (i == cells.lastIndex) hGap*.52f else hGap
        }
        val left = fence(g.left,h,true)
        val right = fence(g.right,h,false)
        val up = h*.5f + axis
        val separators = g.rules.mapIndexed { i, col ->
            val at = when (col) { 0 -> leftW; count -> w; else -> xs[col] - gap/2 }
            if (g.rules.getOrNull(i-1) == col) at + em*.15f else at
        }
        return MathBox(w+rightW,up,h-up) { c,x,y,color ->
            pen.color = color
            c.save()
            c.translate(x,y-up)
            c.drawPath(left,pen)
            for (ri in cells.indices) {
                val line = cells[ri]
                for (ci in line.indices) {
                    val cell = line[ci]
                    val dx = when (g.alignment[ci]) { 'l' -> 0f; 'r' -> widths[ci]-cell.width; else -> (widths[ci]-cell.width)*.5f }
                    cell.draw(c,xs[ci]+dx,ys[ri],color)
                }
            }
            for (i in separators.indices) c.drawLine(separators[i],0f,separators[i],h,pen)
            c.translate(w,0f)
            c.drawPath(right,pen)
            c.restore()
        }
    }
}

private class MathSpan(
    val parts: List<MathSegment>,
    private var box: MathBox? = null,
) : ReplacementSpan() {
    private fun measured(paint: Paint) = box ?: MathTypesetter(paint).row(parts).also { box = it }

    override fun getSize(paint: Paint, text: CharSequence?, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int {
        val b = measured(paint)
        if (fm != null) {
            val up = -ceil(b.up).toInt()-1
            val down = ceil(b.down).toInt()+1
            fm.ascent = min(fm.ascent,up)
            fm.top = min(fm.top,up)
            fm.descent = max(fm.descent,down)
            fm.bottom = max(fm.bottom,down)
        }
        return ceil(b.width).toInt()
    }

    override fun draw(canvas: Canvas, text: CharSequence?, start: Int, end: Int,
                      x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {
        measured(paint).draw(canvas,x,y.toFloat(),paint.color)
    }
}

internal data class CoachMathLayout(
    val layout: StaticLayout,
    val widthPx: Int,
    val heightPx: Int,
    val overflow: Boolean,
    val plain: String,
)

private fun MathSegment.isScript() = this is MathSegment.Script ||
    this is MathSegment.Run && (style == MathRunStyle.SUB || style == MathRunStyle.SUP)
private fun MathSegment.isLower() = this is MathSegment.Script && lower ||
    this is MathSegment.Run && style == MathRunStyle.SUB

/** Keep scripts attached to their base. A long paragraph stays ordinary breakable text. */
private fun mathSpans(
    parts: List<MathSegment>,
    paint: TextPaint? = null,
    width: Int = Int.MAX_VALUE,
    tooWide: (Int) -> Unit = {},
): CharSequence {
    val s = SpannableStringBuilder()
    fun prose(text: String, bold: Boolean) {
        if (text.isEmpty()) return
        val start = s.length
        s.append(if (paint != null) CoachMathText.visibleSymbols(text,paint::hasGlyph) else text)
        if (bold) s.setSpan(StyleSpan(Typeface.BOLD),start,s.length,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
    val typesetter = paint?.let(::MathTypesetter)
    var i = 0
    while (i < parts.size) {
        val first = parts[i++]
        val group = mutableListOf<MathSegment>()
        if (first is MathSegment.Run && !first.isScript()) {
            val text = first.text
            if (i == parts.size || !parts[i].isScript() || text.isEmpty()) {
                prose(text,first.style == MathRunStyle.BOLD)
                continue
            }
            val split = text.offsetByCodePoints(text.length,-1)
            prose(text.substring(0,split),first.style == MathRunStyle.BOLD)
            group += first.copy(text=text.substring(split))
        } else group += first
        while (i < parts.size && parts[i].isScript()) group += parts[i++]
        val natural = typesetter?.row(group)
        val box = if (natural != null && natural.width > width) {
            val factor = (width - .25f) / natural.width
            if (factor < .78f) {
                tooWide(ceil(natural.width).toInt())
                // The paper caller switches to a detail sheet. If a bitmap caller still uses
                // this layout it must contain the whole expression, not a clipped right edge.
                prose(CoachMathText.plainSegments(group),false)
                continue
            }
            natural.scale(factor)
        } else natural
        val start = s.length
        s.append('\uFFFC')
        s.setSpan(MathSpan(group,box),start,s.length,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
    return s
}

internal fun formatMathSpannable(raw: String): CharSequence = mathSpans(CoachMathText.parseSegments(raw))

internal fun layoutCoachMath(raw: String, paint: TextPaint, maxWidthPx: Int): CoachMathLayout =
    measuredMath(CoachMathText.parseSegments(raw),paint,maxWidthPx)

private fun measuredMath(
    parts: List<MathSegment>, paint: TextPaint, maxWidth: Int, extra: Float = 0f,
    onWide: (Int) -> Unit = {},
): CoachMathLayout {
    val bound = maxWidth.coerceAtLeast(1)
    var overflow = false
    val spans = mathSpans(parts,paint,bound) { overflow = true; onWide(it) }
    val layout = StaticLayout.Builder.obtain(spans,0,spans.length,paint,bound)
        .setAlignment(Layout.Alignment.ALIGN_NORMAL)
        .setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE)
        .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE)
        .setLineSpacing(extra,1.12f)
        .setIncludePad(false).build()
    // A trailing break space consumes advance but paints no ink. Keep real wide-span overflow.
    val measured = (0 until layout.lineCount).maxOfOrNull { ceil(layout.getLineMax(it)).toInt() } ?: 0
    return CoachMathLayout(layout,measured,layout.height,overflow || measured > bound,CoachMathText.plainSegments(parts))
}

internal fun formatMathAnnotated(raw: String): AnnotatedString = mathAnnotated(raw,null)

private fun mathAnnotated(raw: String, paint: Paint?): AnnotatedString = buildAnnotatedString {
    for (run in CoachMathText.parseRuns(raw)) {
        val value = if (paint == null) run.text else CoachMathText.visibleSymbols(run.text,paint::hasGlyph)
        when (run.style) {
            MathRunStyle.PLAIN -> { append(value); continue }
            MathRunStyle.BOLD -> pushStyle(SpanStyle(fontWeight = FontWeight.SemiBold))
            MathRunStyle.SUB -> pushStyle(SpanStyle(baselineShift = BaselineShift.Subscript,fontSize = .74.em))
            MathRunStyle.SUP -> pushStyle(SpanStyle(baselineShift = BaselineShift.Superscript,fontSize = .74.em))
        }
        append(value)
        pop()
    }
}

/** Compose cards and frozen paper call the same baseline renderer. Wide blocks can be scrolled
 * without reducing the student's entire answer to an unreadable scale. */
@Composable
internal fun CoachFormulaText(
    raw: String,
    color: Color,
    fontSize: TextUnit,
    modifier: Modifier = Modifier,
    fontWeight: FontWeight? = null,
    lineHeight: TextUnit = TextUnit.Unspecified,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
) {
    val parts = remember(raw) { CoachMathText.parseSegments(raw) }
    if (parts.all { it is MathSegment.Run && !it.isScript() }) {
        Text(remember(raw) { mathAnnotated(raw,Paint()) },modifier,color,fontSize = fontSize,fontWeight = fontWeight,
            lineHeight = lineHeight,maxLines = maxLines,overflow = overflow)
        return
    }
    BoxWithConstraints(modifier) {
        val density = LocalDensity.current
        val px = with(density) { if (fontSize.isSp) fontSize.toPx() else 13f * density.density * fontScale }
        val linePx = with(density) { if (lineHeight.isSp) lineHeight.toPx() else 0f }
        val available = if (constraints.hasBoundedWidth) constraints.maxWidth.coerceAtLeast(1) else 4096
        val result = remember(parts,available,px,linePx,color,fontWeight) {
            val paint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
                textSize = px
                this.color = color.toArgb()
                isFakeBoldText = (fontWeight?.weight ?: 400) >= 600
            }
            val spacing = (linePx - paint.fontSpacing * 1.12f).coerceAtLeast(0f)
            var full = available
            val normal = measuredMath(parts,paint,available,spacing) { full = max(full,it + 2) }
            if (full > available && full <= 8192) measuredMath(parts,paint,full,spacing) else normal
        }
        val scroll = if (result.layout.width > available) Modifier.horizontalScroll(rememberScrollState()) else Modifier
        val width = with(density) { result.layout.width.toDp() }
        val height = with(density) { result.heightPx.toDp() }
        ComposeCanvas(scroll.width(width).height(height).semantics { text = AnnotatedString(result.plain) }) {
            result.layout.draw(drawContext.canvas.nativeCanvas)
        }
    }
}
