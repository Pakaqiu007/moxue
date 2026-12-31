package com.allient.folio

import android.content.Context
import android.content.SharedPreferences
import android.graphics.BitmapFactory
import android.graphics.Paint as AndroidPaint
import android.graphics.PathMeasure
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.fonts.Font
import android.graphics.fonts.FontFamily
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.widget.Toast
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.*
import java.util.UUID
import kotlin.math.*

/** Test-only transport seam (null in production, so production always uses teacherTransport). */
internal object InkCoachHooks {
    @Volatile var tutorTransportFactory: ((Context) -> CoachTransport)? = null
    @Volatile var coachTransportFactory: ((Context) -> CoachTransport)? = null
    @Volatile var requirePreviewConfirm: Boolean = false

    fun tutorTransport(context: Context): CoachTransport =
        tutorTransportFactory?.invoke(context) ?: teacherTransport(context)

    fun coachTransport(context: Context): CoachTransport =
        coachTransportFactory?.invoke(context) ?: teacherTransport(context)
}

internal enum class CoachBudgetMode(val key: String, val label: String, val limit: Int, val detail: String) {
    ManualLite("manual-lite", "省流手动", 6, "仅手动触发看图，本场上限 6 次"),
    StepCoach("step-coach", "步进伴学", 12, "支持分步提示与纠错，本场上限 12 次"),
    DeepPractice("deep-practice", "深度刷题", 24, "适合连续刷多道题，本场上限 24 次"),
    OfflineOnly("offline-only", "仅离线", 0, "不发图片，仅用本机离线识别");

    companion object {
        const val PREF_KEY = "inkCoachBudgetMode"
        fun of(key: String?) = entries.firstOrNull { it.key == key } ?: ManualLite
    }
}

internal enum class CoachSelectKind(val label: String) {
    REGION("框选题目或答题区域"),
}

internal data class ReviewPromptState(
    val review: InkResult.NeedsReview,
    val preview: InkPreview?,
)

internal data class ActivePractice(
    val id: String,
    val topic: String,
    val item: PracticeItem,
    val noteId: String,
    val pageId: String,
    val questionId: String,
    val area: InkRect,
)

internal data class PracticeOutcome(
    val id: String,
    val status: String, // "passed" | "needs_review"
    val summary: String,
    val archivedCardId: String = "",
)

internal data class PracticeRecord(
    val id: String,
    val topic: String,
    val item: PracticeItem,
    val status: String = "pending",
    val summary: String = "",
    val archivedCardId: String = "",
)

/** Session-scoped in-memory shelf shared between Home Classroom and Editor Split Classroom. */
internal object CoachPracticeShelf {
    private val records = linkedMapOf<String, PracticeRecord>()

    @Synchronized fun putAll(topic: String, items: List<PracticeItem>): List<PracticeRecord> {
        val created = items.map { item ->
            val rec = PracticeRecord(UUID.randomUUID().toString(), topic, item)
            records[rec.id] = rec
            rec
        }
        while (records.size > 40) records.remove(records.keys.first())
        return created
    }

    @Synchronized fun get(id: String): PracticeRecord? = records[id]

    @Synchronized fun list(): List<PracticeRecord> = records.values.toList().reversed()

    @Synchronized fun recordOutcome(outcome: PracticeOutcome): PracticeRecord? {
        val existing = records[outcome.id] ?: return null
        val updated = existing.copy(
            status = outcome.status,
            summary = outcome.summary,
            archivedCardId = outcome.archivedCardId,
        )
        records[outcome.id] = updated
        return updated
    }

    @Synchronized fun clear() {
        records.clear()
    }
}

/** Pixel-space rectangle used by the paper annotation collision-avoidance placer. */
internal data class ScreenRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width get() = right - left
    val height get() = bottom - top
    val centerX get() = (left + right) * 0.5f
    val centerY get() = (top + bottom) * 0.5f

    fun expand(pad: Float) = ScreenRect(left - pad, top - pad, right + pad, bottom + pad)

    fun intersects(other: ScreenRect): Boolean =
        left < other.right && right > other.left && top < other.bottom && bottom > other.top

    fun inside(bounds: ScreenRect): Boolean =
        left >= bounds.left && top >= bounds.top && right <= bounds.right && bottom <= bounds.bottom

    fun intersectsSegment(ax: Float, ay: Float, bx: Float, by: Float): Boolean {
        val segBox = ScreenRect(min(ax, bx), min(ay, by), max(ax, bx), max(ay, by))
        if (!intersects(segBox)) return false
        for (i in 1..7) {
            val t = i / 8f
            val px = ax + (bx - ax) * t
            val py = ay + (by - ay) * t
            if (px > left && px < right && py > top && py < bottom) return true
        }
        return false
    }
}

/** Coarse thirds of a step's projected box; never fabricates unrecognized glyph coordinates. */
internal fun spanSubRect(stepRect: ScreenRect, span: InkSpan): ScreenRect {
    val w = stepRect.width
    if (w <= 1f || span == InkSpan.WHOLE) return stepRect
    val minSpanW = min(w, 24f)
    return when (span) {
        InkSpan.WHOLE -> stepRect
        InkSpan.LEFT -> {
            val r = (stepRect.left + max(w * 0.36f, minSpanW)).coerceAtMost(stepRect.right)
            ScreenRect(stepRect.left, stepRect.top, r, stepRect.bottom)
        }
        InkSpan.MIDDLE -> {
            val l = stepRect.left + w * 0.31f
            val r = max(stepRect.left + w * 0.69f, l + minSpanW).coerceAtMost(stepRect.right)
            ScreenRect(l.coerceAtMost(r - minSpanW).coerceAtLeast(stepRect.left), stepRect.top, r, stepRect.bottom)
        }
        InkSpan.RIGHT -> {
            val l = (stepRect.right - max(w * 0.36f, minSpanW)).coerceAtLeast(stepRect.left)
            ScreenRect(l, stepRect.top, stepRect.right, stepRect.bottom)
        }
    }
}

/** Document-space placement result for inserting an answer text block or diagram image onto the page. */
internal data class PlacedPageInsert(
    val rect: InkRect,
    val placement: String, // "below" | "right" | "above" | "left" | "fallback"
)

private fun inkRectOverlapArea(a: InkRect, b: InkRect): Float {
    val w = (min(a.right, b.right) - max(a.left, b.left)).coerceAtLeast(0f)
    val h = (min(a.bottom, b.bottom) - max(a.top, b.top)).coerceAtLeast(0f)
    return w * h
}

/** Collects document-space obstacle boxes for all visible content on [page]. */
internal fun collectPageObstacles(page: NotebookPage): List<InkRect> {
    val visibleLayers = page.layers.filter { it.visible }.mapTo(hashSetOf()) { it.id }
    val out = mutableListOf<InkRect>()
    for (s in page.strokes) {
        if (s.layerId !in visibleLayers || s.points.isEmpty()) continue
        var l = Float.POSITIVE_INFINITY
        var t = Float.POSITIVE_INFINITY
        var r = Float.NEGATIVE_INFINITY
        var b = Float.NEGATIVE_INFINITY
        for (p in s.points) {
            if (p.x < l) l = p.x
            if (p.y < t) t = p.y
            if (p.x > r) r = p.x
            if (p.y > b) b = p.y
        }
        if (l.isFinite() && t.isFinite()) {
            out += InkRect(l, t, max(r, l + 0.01f), max(b, t + 0.01f))
        }
    }
    for (t in page.texts) {
        if (t.layerId !in visibleLayers || t.text.isBlank()) continue
        val lines = t.text.count { it == '\n' } + 1
        val estH = (lines * 0.036f).coerceIn(0.035f, 0.28f)
        val estW = t.boxWidth.coerceIn(0.16f, 0.90f)
        out += InkRect(t.x, t.y, t.x + estW, t.y + estH)
    }
    for (img in page.images) {
        if (img.layerId !in visibleLayers) continue
        // Ignore full-page background PDF/template images so answers can still be placed on clean margins.
        if (img.width > 0.92f && img.height > 0.92f) continue
        out += InkRect(img.x, img.y, img.x + img.width, img.y + img.height)
    }
    for (blk in page.blocks) {
        if (blk.layerId !in visibleLayers) continue
        out += InkRect(blk.x, blk.y, blk.x + blk.width, blk.y + blk.height)
    }
    return out
}

/** Estimates normalized document height for a pasted solution [InkText] block. */
internal fun estimateSolutionTextHeight(text: String, boxWidth: Float, pageShape: Float): Float {
    val charsPerLine = (boxWidth * 44f).roundToInt().coerceIn(14, 48)
    val wrappedLines = text.lineSequence().sumOf { line ->
        val len = line.length.coerceAtLeast(1)
        ((len + charsPerLine - 1) / charsPerLine).coerceAtLeast(1)
    }.coerceIn(2, 22)
    val lineHeight = 0.029f / pageShape.coerceIn(0.75f, 1.8f) * 1.4f
    return (wrappedLines * lineHeight + 0.025f).coerceIn(0.08f, 0.56f)
}

/** Computes aspect-preserving normalized (width, height) for inserting a diagram bitmap on a page of [pageShape]. */
internal fun diagramNormalizedSize(
    widthPx: Int,
    heightPx: Int,
    pageShape: Float,
    preferredWidth: Float = 0.54f,
): Pair<Float, Float> {
    val w = preferredWidth.coerceIn(0.28f, 0.80f)
    val aspect = heightPx.toFloat().coerceAtLeast(1f) / widthPx.toFloat().coerceAtLeast(1f)
    val shape = pageShape.coerceIn(0.45f, 2.4f)
    val h = (w * aspect / shape).coerceIn(0.10f, 0.58f)
    val finalW = if (h >= 0.58f) (0.58f * shape / aspect).coerceIn(0.22f, w) else w
    return finalW to h
}

/**
 * Finds clean blank space on the page near [anchorRegion] for inserting an editable answer card
 * or locally rendered diagram image. Preference order: below -> right -> above -> left -> fallback.
 */
internal fun placeCoachPageInsert(
    anchorRegion: InkRect,
    desiredWidth: Float,
    desiredHeight: Float,
    existingObstacles: List<InkRect>,
    infiniteCanvas: Boolean,
    margin: Float = 0.03f,
    gap: Float = 0.025f,
    isViewportAnchor: Boolean = false,
): PlacedPageInsert {
    val w = desiredWidth.coerceIn(0.20f, if (infiniteCanvas) 1.6f else 1f - margin * 2f)
    val h = desiredHeight.coerceIn(0.06f, if (infiniteCanvas) 1.6f else 1f - margin * 2f)

    // When no sub-region was boxed (full-viewport or landscape-strip anchor), anchor to the actual content bounds
    // inside the viewport rather than treating the whole visible viewport as an obstacle.
    val fullPageAnchor = !infiniteCanvas && (isViewportAnchor || (anchorRegion.width > 0.85f && anchorRegion.height > 0.45f))
    val visibleObstacles = if (fullPageAnchor) {
        existingObstacles.filter { inkRectOverlapArea(it, anchorRegion) > 1e-6f }.ifEmpty { existingObstacles }
    } else existingObstacles
    val effectiveAnchor = when {
        fullPageAnchor && visibleObstacles.isNotEmpty() -> {
            val l = visibleObstacles.minOf { it.left }.coerceIn(margin, (1f - margin - 0.05f).coerceAtLeast(margin))
            val t = visibleObstacles.minOf { it.top }.coerceIn(margin, (1f - margin - 0.05f).coerceAtLeast(margin))
            val r = visibleObstacles.maxOf { it.right }.coerceIn(l + 0.05f, 1f - margin)
            val b = visibleObstacles.maxOf { it.bottom }.coerceIn(t + 0.03f, 1f - margin)
            InkRect(l, t, r, b)
        }
        fullPageAnchor -> InkRect(
            0.08f,
            anchorRegion.top.coerceIn(0.06f, 0.50f),
            0.66f,
            (anchorRegion.top + 0.08f).coerceAtMost(0.60f),
        )
        else -> anchorRegion
    }

    fun clamp(left: Float, top: Float): InkRect {
        if (infiniteCanvas) return InkRect(left, top, left + w, top + h)
        val l = left.coerceIn(margin, (1f - margin - w).coerceAtLeast(margin))
        val t = top.coerceIn(margin, (1f - margin - h).coerceAtLeast(margin))
        return InkRect(l, t, (l + w).coerceAtMost(1f - margin), (t + h).coerceAtMost(1f - margin))
    }

    data class Cand(val rect: InkRect, val placement: String)
    val candidates = mutableListOf<Cand>()

    // 1. Below selected region / content bounds (primary preference)
    val belowTop = effectiveAnchor.bottom + gap
    if (infiniteCanvas || belowTop + h <= 1f - margin + 0.005f) {
        candidates += Cand(clamp(effectiveAnchor.left, belowTop), "below")
        val centerL = effectiveAnchor.left + (effectiveAnchor.width - w) * 0.5f
        val centered = clamp(centerL, belowTop)
        if (abs(centered.left - candidates.last().rect.left) > 0.02f) {
            candidates += Cand(centered, "below")
        }
    }
    // 2. Right of selected region / content bounds
    val rightLeft = effectiveAnchor.right + gap
    if (infiniteCanvas || rightLeft + w <= 1f - margin + 0.005f) {
        candidates += Cand(clamp(rightLeft, effectiveAnchor.top), "right")
    }
    // 3. Above selected region / content bounds
    val aboveTop = effectiveAnchor.top - gap - h
    if (infiniteCanvas || aboveTop >= margin - 0.005f) {
        candidates += Cand(clamp(effectiveAnchor.left, aboveTop), "above")
    }
    // 4. Left of selected region / content bounds
    val leftLeft = effectiveAnchor.left - gap - w
    if (infiniteCanvas || leftLeft >= margin - 0.005f) {
        candidates += Cand(clamp(leftLeft, effectiveAnchor.top), "left")
    }

    val obstacles = if (fullPageAnchor) existingObstacles else existingObstacles + effectiveAnchor
    var best: Cand? = null
    var bestOverlap = Float.POSITIVE_INFINITY
    for (c in candidates) {
        val overlap = obstacles.sumOf { inkRectOverlapArea(c.rect, it).toDouble() }.toFloat()
        if (overlap <= 1e-5f) return PlacedPageInsert(c.rect, c.placement)
        if (overlap < bestOverlap) {
            bestOverlap = overlap
            best = c
        }
    }
    if (best != null) return PlacedPageInsert(best.rect, best.placement)

    // Fallback: lower part of page or below anchor when page is completely filled
    val fallbackRect = if (infiniteCanvas) {
        InkRect(effectiveAnchor.left, effectiveAnchor.bottom + gap, effectiveAnchor.left + w, effectiveAnchor.bottom + gap + h)
    } else {
        clamp(effectiveAnchor.left, (1f - margin - h).coerceAtLeast(margin))
    }
    return PlacedPageInsert(fallbackRect, "fallback")
}

internal data class MarkSpec(
    val step: Int,
    val target: ScreenRect,
    val priority: Int,
)

internal data class PlacedMark(
    val step: Int,
    val target: ScreenRect,
    val markRect: ScreenRect,
    val leaderFrom: Offset,
    val leaderTo: Offset,
    val side: String,
)

internal data class MarkLayoutResult(
    val placed: List<PlacedMark>,
    val overflowSteps: List<Int>,
)

/** Legacy fixed-size mark placer preserved for unit compatibility. */
internal fun layoutCanvasMarks(
    targets: List<MarkSpec>,
    allVisibleSteps: List<ScreenRect>,
    reservedChrome: List<ScreenRect>,
    visiblePane: ScreenRect,
    markWidth: Float,
    markHeight: Float,
    gap: Float,
    inkClearance: Float,
): MarkLayoutResult {
    val paperSpecs = targets.map {
        PaperAnnotationSpec(
            step = it.step,
            fullStepRect = it.target,
            targetSubRect = it.target,
            mark = InkMark.UNDERLINE,
            span = InkSpan.WHOLE,
            fullWidth = markWidth,
            fullHeight = markHeight,
            compactWidth = markWidth,
            compactHeight = markHeight,
            priority = it.priority,
            allowCompact = false,
        )
    }
    val res = layoutPaperAnnotations(
        specs = paperSpecs,
        allVisibleSteps = allVisibleSteps,
        textObstacles = emptyList(),
        reservedChrome = reservedChrome,
        visiblePane = visiblePane,
        gap = gap,
        inkClearance = inkClearance,
    )
    return MarkLayoutResult(
        placed = res.placed.map {
            val legacySide = if (it.side == "below" || it.side == "above") "nearby" else it.side
            PlacedMark(it.step, it.fullStepRect, it.noteRect, it.leaderFrom, it.leaderTo, legacySide)
        },
        overflowSteps = res.overflowSteps,
    )
}

internal data class PaperAnnotationSpec(
    val step: Int,
    val fullStepRect: ScreenRect,
    val targetSubRect: ScreenRect,
    val mark: InkMark,
    val span: InkSpan,
    val fullWidth: Float,
    val fullHeight: Float,
    val compactWidth: Float,
    val compactHeight: Float,
    val priority: Int,
    val allowCompact: Boolean = true,
)

internal data class PlacedPaperNote(
    val step: Int,
    val fullStepRect: ScreenRect,
    val targetSubRect: ScreenRect,
    val mark: InkMark,
    val span: InkSpan,
    val noteRect: ScreenRect,
    val leaderFrom: Offset,
    val leaderTo: Offset,
    val side: String, // "right" | "left" | "below" | "above"
    val compact: Boolean,
)

internal data class PaperLayoutResult(
    val placed: List<PlacedPaperNote>,
    val overflowSteps: List<Int>,
)

/**
 * Whitespace placer for direct-on-canvas hint & correction bubbles.
 * Adapts to writing position (right -> left -> below -> above), avoids visible ink,
 * existing text boxes, chrome bars, and already-placed annotations.
 */
internal fun layoutPaperAnnotations(
    specs: List<PaperAnnotationSpec>,
    allVisibleSteps: List<ScreenRect>,
    textObstacles: List<ScreenRect>,
    reservedChrome: List<ScreenRect>,
    visiblePane: ScreenRect,
    gap: Float,
    inkClearance: Float,
): PaperLayoutResult {
    if (specs.isEmpty() || visiblePane.width < 24f || visiblePane.height < 24f) {
        return PaperLayoutResult(emptyList(), specs.map { it.step })
    }
    val expandedInk = allVisibleSteps.map { it.expand(inkClearance) }
    val expandedTexts = textObstacles.map { it.expand(inkClearance * 0.7f) }
    val placed = mutableListOf<PlacedPaperNote>()
    val overflow = mutableListOf<Int>()

    for (spec in specs.sortedBy { it.priority }) {
        val full = spec.fullStepRect
        val sub = spec.targetSubRect
        if (!full.intersects(visiblePane)) continue

        val otherInk = expandedInk.filterIndexed { i, _ ->
            !allVisibleSteps[i].intersects(full)
        }

        data class Candidate(val rect: ScreenRect, val from: Offset, val to: Offset, val side: String)

        fun buildCandidates(w: Float, h: Float, g: Float): List<Candidate> {
            val out = mutableListOf<Candidate>()
            val minY = visiblePane.top
            val maxY = (visiblePane.bottom - h).coerceAtLeast(minY)
            val minX = visiblePane.left
            val maxX = (visiblePane.right - w).coerceAtLeast(minX)
            val yOffsets = listOf(0f, -h * 0.35f, h * 0.35f)

            for (dy in yOffsets) {
                val top = (sub.centerY - h * 0.5f + dy).coerceIn(minY, maxY)
                val x = full.right + g
                val targetAnchor = Offset(
                    if (spec.span == InkSpan.RIGHT || spec.span == InkSpan.WHOLE) sub.right + inkClearance * 0.35f
                    else full.right + inkClearance * 0.35f,
                    sub.centerY,
                )
                out += Candidate(
                    ScreenRect(x, top, x + w, top + h),
                    Offset(x - 4f, (top + h * 0.42f).coerceIn(top + 8f, top + h - 8f)),
                    targetAnchor,
                    "right",
                )
            }
            for (dy in yOffsets) {
                val top = (sub.centerY - h * 0.5f + dy).coerceIn(minY, maxY)
                val x = full.left - g - w
                val targetAnchor = Offset(
                    if (spec.span == InkSpan.LEFT || spec.span == InkSpan.WHOLE) sub.left - inkClearance * 0.35f
                    else full.left - inkClearance * 0.35f,
                    sub.centerY,
                )
                out += Candidate(
                    ScreenRect(x, top, x + w, top + h),
                    Offset(x + w + 4f, (top + h * 0.42f).coerceIn(top + 8f, top + h - 8f)),
                    targetAnchor,
                    "left",
                )
            }
            val xAligns = listOf(
                (sub.centerX - w * 0.5f).coerceIn(minX, maxX),
                sub.left.coerceIn(minX, maxX),
                (sub.right - w).coerceIn(minX, maxX),
            ).distinctBy { it.roundToInt() }
            for (x in xAligns) {
                val y = full.bottom + g
                val ax = (x + w * 0.38f).coerceIn(x + 8f, x + w - 8f)
                out += Candidate(
                    ScreenRect(x, y, x + w, y + h),
                    Offset(ax, y - 3f),
                    Offset(sub.centerX.coerceIn(visiblePane.left, visiblePane.right), sub.bottom + inkClearance * 0.45f),
                    "below",
                )
            }
            for (x in xAligns) {
                val y = full.top - g - h
                val ax = (x + w * 0.38f).coerceIn(x + 8f, x + w - 8f)
                out += Candidate(
                    ScreenRect(x, y, x + w, y + h),
                    Offset(ax, y + h + 3f),
                    Offset(sub.centerX.coerceIn(visiblePane.left, visiblePane.right), sub.top - inkClearance * 0.45f),
                    "above",
                )
            }
            return out
        }

        fun pick(candidates: List<Candidate>, checkLeader: Boolean): Candidate? =
            candidates.firstOrNull { cand ->
                val r = cand.rect
                if (!r.inside(visiblePane)) return@firstOrNull false
                if (expandedInk.any { it.intersects(r) }) return@firstOrNull false
                if (expandedTexts.any { it.intersects(r) }) return@firstOrNull false
                if (reservedChrome.any { it.intersects(r) }) return@firstOrNull false
                if (placed.any { it.noteRect.expand(6f).intersects(r) }) return@firstOrNull false
                if (checkLeader) {
                    if (otherInk.any { it.intersectsSegment(cand.from.x, cand.from.y, cand.to.x, cand.to.y) }) return@firstOrNull false
                    if (placed.any { it.noteRect.intersectsSegment(cand.from.x, cand.from.y, cand.to.x, cand.to.y) }) return@firstOrNull false
                }
                true
            }

        val fullChosen = pick(buildCandidates(spec.fullWidth, spec.fullHeight, gap), checkLeader = true)
        if (fullChosen != null) {
            placed += PlacedPaperNote(
                step = spec.step,
                fullStepRect = full,
                targetSubRect = sub,
                mark = spec.mark,
                span = spec.span,
                noteRect = fullChosen.rect,
                leaderFrom = fullChosen.from,
                leaderTo = fullChosen.to,
                side = fullChosen.side,
                compact = false,
            )
            continue
        }

        val compactChosen = if (spec.allowCompact) {
            pick(buildCandidates(spec.compactWidth, spec.compactHeight, max(6f, gap * 0.5f)), checkLeader = false)
        } else null

        if (compactChosen != null) {
            placed += PlacedPaperNote(
                step = spec.step,
                fullStepRect = full,
                targetSubRect = sub,
                mark = spec.mark,
                span = spec.span,
                noteRect = compactChosen.rect,
                leaderFrom = compactChosen.from,
                leaderTo = compactChosen.to,
                side = compactChosen.side,
                compact = true,
            )
        } else {
            overflow += spec.step
        }
    }
    return PaperLayoutResult(placed, overflow)
}

/** Key isolating progressive hint expansion by version, action, and target step. Zoom/pan never resets it. */
internal data class HintProgressKey(val version: InkVersion, val action: InkAction, val step: Int)

internal data class ModelCapabilityStatus(
    val ready: Boolean,
    val vision: Boolean,
    val source: String,
)

internal fun coachActionTitle(action: InkAction): String = when (action) {
    InkAction.SOLVE -> "直接解答"
    InkAction.HINT -> "分步提示"
    InkAction.VISUAL -> "画图演示"
    InkAction.NEXT_STEP -> "教下一步"
    InkAction.CHECK -> "检查纠错"
}

internal fun coachActionShortStage(action: InkAction?): String = when (action) {
    InkAction.SOLVE -> "解答"
    InkAction.HINT -> "提示"
    InkAction.VISUAL -> "画图"
    InkAction.NEXT_STEP -> "下一步"
    InkAction.CHECK -> "检查"
    null -> "伴学"
}

/**
 * Editor-scoped Ink Coach controller shared across pages in one editor session.
 * All revisions monotonically increase on edits, erasures, undo/redo, page turns, pane switches,
 * context changes, or region changes, synchronously invalidating [InkTutorSession].
 */
internal class InkCoachState(
    context: Context,
    private val preferences: SharedPreferences,
) {
    private val appContext = context.applicationContext
    var budgetMode by mutableStateOf(CoachBudgetMode.of(preferences.getString(CoachBudgetMode.PREF_KEY, null)))
        private set
    val tutor: InkTutorSession = inkTutor(
        appContext,
        budgetMode.limit,
        InkCoachHooks.tutorTransport(appContext),
    )

    var open by mutableStateOf(false)
    var collapsed by mutableStateOf(false)
    var budget by mutableStateOf(tutor.budget)
    var revision by mutableLongStateOf(1L)
        private set
    var questionId by mutableStateOf(UUID.randomUUID().toString())
        private set
    /** Optional supplemental context text (used for ActivePractice or user-typed supplement). */
    var stemText by mutableStateOf("")
        private set
    var stemLabel by mutableStateOf("")
        private set
    var stemAutoBound by mutableStateOf(false)
        private set
    /** User-boxed 1:1 region in document coords (null = use current visible paper area). */
    var answerArea by mutableStateOf<InkRect?>(null)
        private set
    /** Exact document region sent for the latest report (used as anchor when pasting/inserting onto page). */
    var lastUsedArea by mutableStateOf<InkRect?>(null)
        private set
    var selecting by mutableStateOf<CoachSelectKind?>(null)

    var activeNoteId by mutableStateOf("")
        private set
    var activePageId by mutableStateOf("")
        private set
    var activeSide by mutableStateOf(false)
        private set

    var report by mutableStateOf<InkReport?>(null)
        private set
    var sheetSteps by mutableStateOf<List<InkStepBox>>(emptyList())
        private set
    var needsReview by mutableStateOf<ReviewPromptState?>(null)
        private set
    var offlineResult by mutableStateOf<InkResult.Offline?>(null)
        private set
    var preview by mutableStateOf<InkPreview?>(null)
        private set
    var status by mutableStateOf<String?>(null)
        private set
    var error by mutableStateOf<InkError?>(null)
        private set
    var lastAction by mutableStateOf<InkAction?>(null)
        private set
    var pendingAction by mutableStateOf<InkAction?>(null)
    var setupDialog by mutableStateOf(false)
    var detailDialogOpen by mutableStateOf(false)
    var reviewPreviewDialogOpen by mutableStateOf(false)
    var offlineDialogOpen by mutableStateOf(false)
    var solveCardDismissed by mutableStateOf(false)
    var visualCardDismissed by mutableStateOf(false)
    var hintSideSheetDismissed by mutableStateOf(false)
    var insertingDiagram by mutableStateOf(false)
    var confirmBeforeSend by mutableStateOf(InkCoachHooks.requirePreviewConfirm)
    var modelCapability by mutableStateOf<ModelCapabilityStatus?>(null)
        private set
    var thinkingEffort by mutableStateOf(ThinkingEffort.Auto)
        private set

    var archivedRevision by mutableLongStateOf(-1L)
        private set
    var archivedCardId by mutableStateOf<String?>(null)
        private set
    var archiving by mutableStateOf(false)
        private set

    private val hintLevels = mutableStateMapOf<HintProgressKey, Int>()
    var focusedStep by mutableStateOf<Int?>(null)
    var activePractice by mutableStateOf<ActivePractice?>(null)
    var practiceWrittenBack by mutableStateOf(false)
    var viewportTick by mutableLongStateOf(0L)

    /** Skydive document-space frozen painter drawn natively inside InkCanvasView.onDraw. */
    val painter = SkydiveCoachPainter()

    /** Monotonic uptimeMillis for newly drawn strokes; older undated strokes fall back to page order. */
    val startedMs = mutableMapOf<String, Long>()

    val errorStage: String get() = coachActionShortStage(lastAction)

    private var requestedArea: Pair<InkRect, Float>? = null
    private var runningJob: Job? = null
    private var lastPenTriggerAt = 0L

    fun syncBudget() {
        budget = tutor.budget
    }

    fun isUsingProductionTransport(): Boolean = InkCoachHooks.tutorTransportFactory == null

    /** Reads only public capability flags (ready + vision) and current thinking preset, never logs credentials. */
    suspend fun refreshModelCapability() {
        val loadedEffort = withContext(Dispatchers.IO) {
            runCatching { ThinkingEffort.readFromCurrentProfile(InkVault(appContext)) }.getOrDefault(ThinkingEffort.Auto)
        }
        thinkingEffort = loadedEffort
        if (!isUsingProductionTransport()) {
            modelCapability = ModelCapabilityStatus(ready = true, vision = true, source = "test")
            return
        }
        val cap = withContext(Dispatchers.IO) {
            runCatching {
                val vault = InkVault(appContext)
                val source = vault.read("current").optString("source", "DeepSeek")
                val cfg = vault.read("profile-$source").takeIf { it.has("source") } ?: profileFor(source)
                val pub = cfg.publicProfile()
                ModelCapabilityStatus(
                    ready = pub.optBoolean("ready"),
                    vision = pub.optBoolean("vision"),
                    source = source,
                )
            }.getOrElse { ModelCapabilityStatus(ready = false, vision = false, source = "DeepSeek") }
        }
        modelCapability = cap
    }

    fun chooseThinkingEffort(preset: ThinkingEffort, scope: CoroutineScope) {
        thinkingEffort = preset
        scope.launch(Dispatchers.IO) {
            runCatching { ThinkingEffort.saveToCurrentProfile(InkVault(appContext), preset) }
        }
    }

    fun productionVisionMissing(): Boolean {
        if (!isUsingProductionTransport()) return false
        val cap = modelCapability ?: return false
        return !cap.ready || !cap.vision
    }

    fun chooseBudgetMode(mode: CoachBudgetMode) {
        budgetMode = mode
        preferences.edit().putString(CoachBudgetMode.PREF_KEY, mode.key).apply()
        tutor.setLimit(mode.limit)
        syncBudget()
        if (error == InkError.BUDGET && budget.used < budget.limit) error = null
    }

    fun currentVersion(): InkVersion = InkVersion(
        InkQuestion(
            activeNoteId.ifBlank { "note" },
            activePageId.ifBlank { "page" },
            questionId,
        ),
        revision,
    )

    fun hintLevelFor(version: InkVersion, action: InkAction, step: Int, maxLevel: Int = 4): Int =
        (hintLevels[HintProgressKey(version, action, step)] ?: 1).coerceIn(1, maxLevel.coerceAtLeast(1))

    fun advanceHintLevel(version: InkVersion, action: InkAction, step: Int, maxLevel: Int) {
        val cap = maxLevel.coerceAtLeast(1)
        val key = HintProgressKey(version, action, step)
        val cur = (hintLevels[key] ?: 1).coerceIn(1, cap)
        if (cur < cap) hintLevels[key] = cur + 1
    }

    fun hasStem(): Boolean = stemText.isNotBlank()

    fun currentRegionStem(): InkStem =
        InkStem.Region(contextText = stemText.trim().take(6000).takeIf { it.isNotBlank() })

    fun recordStrokeStarted(strokeId: String, timestampMs: Long) {
        startedMs[strokeId] = timestampMs
    }

    fun bumpViewport() {
        viewportTick++
    }

    fun postInsertNotice(notice: String) {
        status = notice
    }

    /** Clears current temporary coach outputs without resetting boxed region. */
    fun clearAnnotations() {
        runningJob?.cancel()
        runningJob = null
        painter.clear()
        hintLevels.clear()
        report = null
        needsReview = null
        offlineResult = null
        preview = null
        error = null
        status = null
        focusedStep = null
        detailDialogOpen = false
        reviewPreviewDialogOpen = false
        offlineDialogOpen = false
        solveCardDismissed = false
        visualCardDismissed = false
        hintSideSheetDismissed = false
        syncBudget()
    }

    /**
     * Called when the user writes/erases/pastes on the current page.
     * Bumps revision & invalidates pending previews/network requests/archive eligibility so the NEXT
     * AI call reads fresh handwriting, while KEEPING active hints/solutions/diagrams/check-guidance
     * visible on screen so the student can read while writing!
     */
    fun onCanvasEdited() {
        runningJob?.cancel()
        runningJob = null
        revision++
        tutor.invalidate(revision)
        requestedArea = null
        answerArea = null
        preview = null
        needsReview = null
        offlineResult = null
        error = null
        status = null
        archivedRevision = -1L
        syncBudget()
    }

    /** Synchronously invalidates active requests, previews, needs-review cards, and canvas overlays. */
    fun invalidate(clearReminder: Boolean = false) {
        runningJob?.cancel()
        runningJob = null
        painter.clear()
        revision++
        tutor.invalidate(revision)
        requestedArea = null
        hintLevels.clear()
        sheetSteps = emptyList()
        preview = null
        report = null
        needsReview = null
        offlineResult = null
        error = null
        status = null
        focusedStep = null
        detailDialogOpen = false
        reviewPreviewDialogOpen = false
        offlineDialogOpen = false
        solveCardDismissed = false
        visualCardDismissed = false
        hintSideSheetDismissed = false
        archivedRevision = -1L
        archivedCardId = null
        if (clearReminder && stemAutoBound) {
            stemText = ""
            stemLabel = ""
            stemAutoBound = false
        }
        syncBudget()
    }

    fun syncTarget(noteId: String, pageId: String, side: Boolean) {
        if (noteId == activeNoteId && pageId == activePageId && side == activeSide) return
        if (activePageId.isNotBlank()) {
            stemText = ""
            stemLabel = ""
            questionId = UUID.randomUUID().toString()
            setupDialog = false
            pendingAction = null
        }
        activeNoteId = noteId
        activePageId = pageId
        activeSide = side
        selecting = null
        val p = activePractice
        answerArea = if (p != null && p.noteId == noteId && p.pageId == pageId && !side) p.area else null
        lastUsedArea = answerArea
        invalidate(clearReminder = true)
    }

    fun setTextStem(raw: String, autoBound: Boolean = false): Boolean {
        val clean = raw.trim().take(6000)
        if (clean.isBlank()) {
            stemText = ""
            stemLabel = ""
            stemAutoBound = false
            questionId = UUID.randomUUID().toString()
            invalidate(clearReminder = false)
            return true
        }
        stemText = clean
        stemLabel = clean.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty().trim().take(28)
        stemAutoBound = autoBound
        questionId = UUID.randomUUID().toString()
        invalidate(clearReminder = false)
        return true
    }

    fun setArea(rect: InkRect?) {
        answerArea = rect
        lastUsedArea = rect
        questionId = UUID.randomUUID().toString()
        invalidate(clearReminder = false)
    }

    fun bindPractice(practice: ActivePractice) {
        activePractice = practice
        practiceWrittenBack = false
        activeNoteId = practice.noteId
        activePageId = practice.pageId
        activeSide = false
        stemText = practice.item.question.trim().take(6000)
        stemLabel = "变式练习 · ${practice.topic.take(16)}"
        stemAutoBound = false
        questionId = practice.questionId
        answerArea = practice.area
        lastUsedArea = practice.area
        open = true
        collapsed = false
        invalidate(clearReminder = false)
    }

    fun dismissNeedsReview() {
        needsReview = null
        reviewPreviewDialogOpen = false
        status = null
    }

    fun cancelRunning() {
        runningJob?.cancel()
        runningJob = null
        preview = null
        status = null
        syncBudget()
    }

    fun dismissPreview() {
        preview = null
        status = null
        syncBudget()
    }

    fun canTriggerFromPen(writing: Boolean, capturing: Boolean): Boolean {
        val now = SystemClock.uptimeMillis()
        if (writing || capturing || selecting != null || preview != null || budget.busy) return false
        if (now - lastPenTriggerAt < 600L) return false
        lastPenTriggerAt = now
        return true
    }

    fun clearArea() {
        answerArea = null
        lastUsedArea = null
    }

    /** Use only paper visible inside this pane, including a clipped page in Scroll layout.
     * A manual box applies until the next edit. No stroke (dot or otherwise) is a rectangle.
     */
    private fun resolveArea(view: InkCanvasView, overlayOrigin: Offset): InkRect? {
        val clip = android.graphics.Rect()
        if (!view.isAttachedToWindow || !view.getLocalVisibleRect(clip) || clip.isEmpty) return null
        val xy = IntArray(2)
        view.getLocationInWindow(xy)
        val left = xy[0] - overlayOrigin.x
        val top = xy[1] - overlayOrigin.y
        val vp = view.inkViewport(left, top)
        val raw = vp.document(InkRect(
            left + clip.left, top + clip.top, left + clip.right, top + clip.bottom,
        ))
        val visible = if (view.infiniteCanvas) raw else raw.clip(InkRect(0f, 0f, 1f, 1f)) ?: return null
        val boxed = answerArea ?: return visible
        val selected = boxed.clip(visible)
        if (selected == null || selected.width * selected.height < boxed.width * boxed.height * .25f) {
            answerArea = null
            return visible
        }
        return selected
    }

    private fun requestVersion(area: InkRect, aspect: Float): InkVersion {
        val next = area to aspect
        if (requestedArea != null && requestedArea != next) invalidate()
        requestedArea = next
        return currentVersion()
    }

    fun trigger(
        action: InkAction,
        page: NotebookPage,
        view: InkCanvasView?,
        overlayOrigin: Offset,
        scope: CoroutineScope,
        forceSolve: Boolean = false,
    ) {
        if (runningJob?.isActive == true || archiving || insertingDiagram) return
        if (view == null || view.width <= 0 || view.height <= 0 || page.id != activePageId) {
            error = InkError.IMAGE
            return
        }
        view.flushInput()
        open = true
        collapsed = false
        lastAction = action
        solveCardDismissed = false
        visualCardDismissed = false
        hintSideSheetDismissed = false
        if (budgetMode == CoachBudgetMode.OfflineOnly) {
            triggerOffline(page, view, overlayOrigin, scope)
            return
        }
        if (productionVisionMissing()) {
            error = InkError.UNCONFIGURED
            status = null
            return
        }
        val area = resolveArea(view, overlayOrigin) ?: run {
            error = InkError.EMPTY
            status = null
            return
        }
        lastUsedArea = area
        val shape = view.pageShape
        val snapshotPage = page.copy(
            // flushInput can publish a stroke before the next Compose update.
            strokes = view.strokes.toList(),
            layers = page.layers.toList(),
            texts = page.texts.toList(),
            images = page.images.toList(),
            blocks = page.blocks.toList(),
        )
        val times = startedMs.toMap()
        val version = requestVersion(area, shape)
        val stem = currentRegionStem()
        runningJob?.cancel()
        error = null
        needsReview = null
        offlineResult = null
        preview = null
        val directSend = !confirmBeforeSend
        status = if (directSend) {
            when (action) {
                InkAction.SOLVE -> "正在扫屏解答…"
                InkAction.HINT -> "正在扫屏生成提示…"
                InkAction.VISUAL -> "正在扫屏生成图示…"
                InkAction.NEXT_STEP -> "正在扫屏看下一步…"
                InkAction.CHECK -> "正在扫屏检查纠错…"
            }
        } else {
            "正在生成 1:1 区域预览…"
        }
        runningJob = scope.launch {
            val activeJob = coroutineContext.job
            try {
                if (isUsingProductionTransport() && modelCapability == null) {
                    refreshModelCapability()
                    if (productionVisionMissing()) {
                        error = InkError.UNCONFIGURED
                        status = null
                        return@launch
                    }
                }
                val snapshot = withContext(Dispatchers.Default) {
                    inkSheet(version, snapshotPage, area, shape, times)
                }
                if (runningJob !== activeJob || version != currentVersion()) return@launch
                if (!tutor.bind(snapshot)) {
                    invalidate()
                    error = InkError.IMAGE
                    return@launch
                }
                sheetSteps = snapshot.steps
                syncBudget()
                val res = tutor.prepare(InkRequest(version, action, stem, forceSolve = forceSolve))
                if (runningJob !== activeJob) return@launch
                if (directSend && res is InkResult.Preview) {
                    syncBudget()
                    val sent = tutor.confirm(res.value)
                    if (runningJob !== activeJob) return@launch
                    applyResult(sent, version, res.value)
                } else {
                    applyResult(res, version, null)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (runningJob === activeJob) {
                    error = InkError.TRANSPORT
                    status = null
                }
            } finally {
                if (runningJob === activeJob) runningJob = null
                syncBudget()
            }
        }
    }

    fun confirmPreview(item: InkPreview, scope: CoroutineScope) {
        val version = item.request.version
        if (runningJob?.isActive == true || preview !== item) return
        if (version != currentVersion()) {
            preview = null
            return
        }
        preview = null
        error = null
        needsReview = null
        status = when (item.request.action) {
            InkAction.SOLVE -> "正在生成详细解答…"
            InkAction.HINT -> "正在生成分步提示…"
            InkAction.VISUAL -> "正在生成演示图示…"
            InkAction.NEXT_STEP -> "正在分析下一步思路…"
            InkAction.CHECK -> "正在检查解题步骤…"
        }
        runningJob?.cancel()
        runningJob = scope.launch {
            val activeJob = coroutineContext.job
            try {
                syncBudget()
                val res = tutor.confirm(item)
                if (runningJob !== activeJob) return@launch
                applyResult(res, version, item)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (runningJob === activeJob) {
                    error = InkError.TRANSPORT
                    status = null
                }
            } finally {
                if (runningJob === activeJob) runningJob = null
                syncBudget()
            }
        }
    }

    fun triggerOffline(
        page: NotebookPage,
        view: InkCanvasView?,
        overlayOrigin: Offset,
        scope: CoroutineScope,
    ) {
        if (runningJob?.isActive == true || archiving || insertingDiagram) return
        if (view == null || view.width <= 0 || view.height <= 0 || page.id != activePageId) {
            error = InkError.IMAGE
            return
        }
        view.flushInput()
        open = true
        collapsed = false
        val area = resolveArea(view, overlayOrigin) ?: run {
            error = InkError.EMPTY
            status = null
            return
        }
        lastUsedArea = area
        val shape = view.pageShape
        val snapshotPage = page.copy(
            // flushInput can publish a stroke before the next Compose update.
            strokes = view.strokes.toList(),
            layers = page.layers.toList(),
            texts = page.texts.toList(),
            images = page.images.toList(),
            blocks = page.blocks.toList(),
        )
        val times = startedMs.toMap()
        val version = requestVersion(area, shape)
        runningJob?.cancel()
        error = null
        needsReview = null
        preview = null
        offlineResult = null
        report = null
        status = "正在本机离线识别…"
        runningJob = scope.launch {
            val activeJob = coroutineContext.job
            try {
                val snapshot = withContext(Dispatchers.Default) {
                    inkSheet(version, snapshotPage, area, shape, times)
                }
                if (runningJob !== activeJob || version != currentVersion()) return@launch
                if (!tutor.bind(snapshot)) {
                    invalidate()
                    error = InkError.IMAGE
                    return@launch
                }
                sheetSteps = snapshot.steps
                val res = tutor.offline(version)
                if (runningJob !== activeJob) return@launch
                applyResult(res, version, null)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (runningJob === activeJob) {
                    error = InkError.OFFLINE_UNAVAILABLE
                    status = null
                }
            } finally {
                if (runningJob === activeJob) runningJob = null
                syncBudget()
            }
        }
    }

    private fun applyResult(res: InkResult, version: InkVersion, confirmedPreview: InkPreview?) {
        if (version != currentVersion()) return
        when (res) {
            is InkResult.Preview -> {
                preview = res.value
                status = null
                error = null
            }
            is InkResult.NeedsReview -> {
                if (res.version != currentVersion()) return
                report = null
                preview = null
                error = null
                status = null
                needsReview = ReviewPromptState(res, confirmedPreview)
                focusedStep = res.step
            }
            is InkResult.Ready -> {
                if (res.report.version != currentVersion()) return
                report = res.report
                preview = null
                needsReview = null
                error = null
                when (res.report.action) {
                    InkAction.SOLVE -> {
                        solveCardDismissed = false
                        status = if (res.cached) "已复用本轮解答（0 次看图）" else null
                    }
                    InkAction.VISUAL -> {
                        visualCardDismissed = false
                        status = if (res.cached) "已复用本轮图示（0 次看图）" else null
                    }
                    InkAction.HINT, InkAction.NEXT_STEP -> {
                        hintSideSheetDismissed = false
                        val hintOverlay = res.report.overlays.firstOrNull()
                        if (hintOverlay != null) {
                            val key = HintProgressKey(res.report.version, res.report.action, hintOverlay.box.step)
                            if (key !in hintLevels) hintLevels[key] = 1
                            focusedStep = hintOverlay.box.step
                        }
                        status = if (res.cached) {
                            if (res.report.action == InkAction.NEXT_STEP) "已复用本轮下一步提示（0 次看图）"
                            else "已复用本轮分步提示（0 次看图）"
                        } else null
                    }
                    InkAction.CHECK -> {
                        val first = res.report.firstError
                        focusedStep = first?.box?.step
                        status = when {
                            res.cached -> "已复用本轮检查（0 次看图）"
                            res.report.overlays.isEmpty() -> res.report.archive?.summary ?: "检查完成"
                            else -> null
                        }
                    }
                }
            }
            is InkResult.Offline -> {
                if (res.version != currentVersion()) return
                offlineResult = res
                error = null
                status = null
            }
            is InkResult.Failed -> {
                status = null
                report = null
                if (res.error != InkError.STALE) error = res.error
            }
        }
        syncBudget()
    }

    fun archiveReport(
        context: Context,
        scope: CoroutineScope,
        onArchived: (String) -> Unit,
    ) {
        val current = report ?: return
        val version = currentVersion()
        if (archiving || needsReview != null || !current.canArchive(version)) return
        archiving = true
        scope.launch {
            try {
                val id = withContext(coachLearningIO) {
                    LearningStore(context.applicationContext).use { store ->
                        store.archive(current, version)
                    }
                }
                if (currentVersion() == version) {
                    archivedRevision = version.revision
                    archivedCardId = id
                    status = "已归档错题"
                    if (report === current) onArchived(id)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                status = "归档失败，请检查存储后重试"
            } finally {
                archiving = false
            }
        }
    }
}

internal val coachLearningIO = Dispatchers.IO.limitedParallelism(1)

internal fun coachErrorText(error: InkError): String = when (error) {
    InkError.STALE -> ""
    InkError.BUSY -> "上一轮伴学进行中，请稍候"
    InkError.EMPTY -> "A01 当前纸面没有可识别内容，请写下题目或移到有内容的位置"
    InkError.TOO_MANY_STEPS -> "当前区域内容过多，请框选更小范围"
    InkError.BUDGET -> "本场看图次数已满，可调高预算或用离线识别"
    InkError.MISSING_STEM -> "未能读取题目，请重框更清晰的区域或补充文字"
    InkError.IMAGE -> "区域渲染失败，请重框区域"
    InkError.UNCONFIGURED -> "C00 请配置支持图片的视觉模型"
    InkError.TIMEOUT -> "N01 响应超时，请检查网络"
    InkError.TRANSPORT -> "N02 连接失败，请检查网络"
    InkError.INPUT_LIMIT -> "C01 上下文过长，请精简"
    InkError.PROVIDER_CONFIG -> "C02 服务拒绝请求，请核对模型和额度"
    InkError.PROVIDER_BUSY -> "C03 服务繁忙，请稍后再试"
    InkError.NO_REPLY -> "R01 没有正文，换视觉模型或稍后重试"
    InkError.INCOMPLETE -> "R02 回复不完整，请缩小选区"
    InkError.REFUSED -> "R03 模型拒绝，请核对选区"
    InkError.BAD_ENVELOPE -> "R04 接口格式不符，请换模型"
    InkError.BAD_JSON -> "P01 未返回单一 JSON，请换模型"
    InkError.BAD_STEM -> "P02 未读出题目，请重框或补充文字"
    InkError.STEP_MISMATCH -> "P03 坐标或步骤不符，请重框区域"
    InkError.BLOCKED_HINT -> "P04 提示疑似直接泄题或格式不支持，请重试"
    InkError.NO_SPECIFIC_HINT -> "P05 提示过于笼统，请重试或换模型"
    InkError.INVALID_RESPONSE -> "P06 返回字段不符，请核对预览或换模型"
    InkError.OFFLINE_UNAVAILABLE -> "本机离线识别暂无结果（缺手写包或字迹过淡），未联网"
}

private fun decodeDataImage(dataUri: String): ImageBitmap? = runCatching {
    val bytes = dataUri.substringAfter(',').bytes64()
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
}.getOrNull()

/** Loads a clean handwritten Latin/math typeface paired with system CJK fallback for paper marginalia. */
internal object PaperInkFonts {
    @Volatile private var cached: Typeface? = null

    fun noteTypeface(context: Context): Typeface {
        cached?.let { return it }
        val built = runCatching {
            val file = HandFont.Excalifont.file(context.applicationContext)
            if (file != null && file.isFile && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val primary = FontFamily.Builder(Font.Builder(file).build()).build()
                Typeface.CustomFallbackBuilder(primary).setSystemFallback("sans-serif").build()
            } else {
                Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
            }
        }.getOrElse { Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL) }
        cached = built
        return built
    }
}

internal enum class PaperTone { HINT, NEXT_STEP, FIRST_ERROR, ERROR, CONSEQUENCE, REVIEW, OK }

internal data class PaperCue(
    val step: Int,
    val mark: InkMark,
    val span: InkSpan,
    val primaryLine: String,
    val secondaryLines: List<String>,
    val compactGlyph: String,
    val tone: PaperTone,
    val priority: Int,
    val hintLevel: Int = 0,
    val hintMax: Int = 0,
    val dependsOnStep: Int? = null,
    val allowCompact: Boolean = true,
) {
    val allLines: List<String> get() = listOf(primaryLine) + secondaryLines
}

internal fun animationsDisabled(context: Context): Boolean = runCatching {
    Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
}.getOrDefault(false)

/** Extracts the partial sub-path [0..fraction] using Android PathMeasure for progressive draw-in. */
private fun trimPath(path: Path, fraction: Float): Path {
    val f = fraction.coerceIn(0f, 1f)
    if (f >= 0.999f) return path
    if (f <= 0.001f) return Path()
    val measure = PathMeasure(path.asAndroidPath(), false)
    val totalLen = run {
        var sum = 0f
        do { sum += measure.length } while (measure.nextContour())
        sum
    }
    if (totalLen <= 0.1f) return Path()
    var remaining = totalLen * f
    val out = android.graphics.Path()
    val m2 = PathMeasure(path.asAndroidPath(), false)
    do {
        val len = m2.length
        if (remaining <= 0f) break
        val take = min(len, remaining)
        m2.getSegment(0f, take, out, true)
        remaining -= take
    } while (m2.nextContour())
    return out.asComposePath()
}

internal fun buildHandUnderline(rect: ScreenRect, step: Int, wavy: Boolean, doubleStroke: Boolean, dpPx: Float): Path {
    val p = Path()
    val y = rect.bottom + 3.5f * dpPx
    val x0 = rect.left - 3f * dpPx
    val x1 = rect.right + 4f * dpPx
    val span = (x1 - x0).coerceAtLeast(16f * dpPx)
    val arch = (if (step % 2 == 0) 2.2f else -1.6f) * dpPx
    if (wavy) {
        val waves = max(3, (span / (16f * dpPx)).roundToInt())
        val seg = span / waves
        p.moveTo(x0, y)
        for (i in 0 until waves) {
            val sx = x0 + i * seg
            val mx = sx + seg * 0.5f
            val ex = sx + seg
            val amp = (if (i % 2 == 0) 2.8f else -2.8f) * dpPx
            p.quadraticTo(mx, y + amp, ex, y)
        }
    } else {
        p.moveTo(x0, y + 0.8f * dpPx)
        p.cubicTo(
            x0 + span * 0.30f, y + arch,
            x0 + span * 0.72f, y - arch * 0.6f,
            x1, y - 0.6f * dpPx,
        )
        if (doubleStroke) {
            val y2 = y + 3.8f * dpPx
            p.moveTo(x0 + span * 0.08f, y2)
            p.quadraticTo(x0 + span * 0.52f, y2 + arch * 0.7f, x1 - span * 0.05f, y2 - 0.5f * dpPx)
        }
    }
    return p
}

internal fun buildHandCircle(rect: ScreenRect, step: Int, dpPx: Float): Path {
    val padX = 8f * dpPx
    val padY = 6f * dpPx
    val cx = rect.centerX
    val cy = rect.centerY
    val rx = max(rect.width * 0.5f + padX, 18f * dpPx)
    val ry = max(rect.height * 0.5f + padY, 13f * dpPx)
    val tilt = if (step % 2 == 0) -0.045f else 0.04f
    val steps = 36
    val startAngle = -0.35f
    val sweep = (2.0 * PI * 1.07).toFloat()
    val p = Path()
    for (i in 0..steps) {
        val t = i.toFloat() / steps
        val a = startAngle + sweep * t
        val wobble = 1f + 0.04f * sin(a * 2f + step) - 0.025f * cos(a * 3f)
        val tailLift = if (t > 0.92f) (t - 0.92f) * 3.5f * dpPx else 0f
        val lx = cos(a) * rx * wobble
        val ly = sin(a) * ry * wobble - tailLift
        val px = cx + lx * cos(tilt) - ly * sin(tilt)
        val py = cy + lx * sin(tilt) + ly * cos(tilt)
        if (i == 0) p.moveTo(px, py) else p.lineTo(px, py)
    }
    return p
}

internal fun buildHandBracket(rect: ScreenRect, side: String, span: InkSpan, dpPx: Float): Path {
    val p = Path()
    if (span == InkSpan.MIDDLE) {
        val y = rect.bottom + 4f * dpPx
        val l = rect.left - 2f * dpPx
        val r = rect.right + 2f * dpPx
        val midX = (l + r) * 0.5f
        val drop = 6f * dpPx
        p.moveTo(l, y)
        p.cubicTo(l + 2f * dpPx, y + drop * 0.75f, midX - 6f * dpPx, y + drop * 0.35f, midX, y + drop)
        p.cubicTo(midX + 6f * dpPx, y + drop * 0.35f, r - 2f * dpPx, y + drop * 0.75f, r, y)
        return p
    }
    val top = rect.top - 4f * dpPx
    val bottom = rect.bottom + 4f * dpPx
    val midY = (top + bottom) * 0.5f
    val onLeft = side == "left" || span == InkSpan.LEFT
    val x = if (onLeft) rect.left - 6f * dpPx else rect.right + 6f * dpPx
    val dir = if (onLeft) -1f else 1f
    val hook = 5.5f * dpPx * dir
    p.moveTo(x - hook, top)
    p.cubicTo(x + hook * 0.35f, top + 2f * dpPx, x - hook * 0.15f, midY - 4f * dpPx, x + hook * 0.65f, midY)
    p.cubicTo(x - hook * 0.15f, midY + 4f * dpPx, x + hook * 0.35f, bottom - 2f * dpPx, x - hook, bottom)
    return p
}

internal fun buildCurvedLeaderArrow(from: Offset, to: Offset, step: Int, dpPx: Float): Path {
    val p = Path()
    val dx = to.x - from.x
    val dy = to.y - from.y
    val dist = hypot(dx, dy).coerceAtLeast(1f)
    val nx = -dy / dist
    val ny = dx / dist
    val bow = min(18f * dpPx, dist * 0.22f) * (if (step % 2 == 0) 1f else -1f)
    val ctrl = Offset((from.x + to.x) * 0.5f + nx * bow, (from.y + to.y) * 0.5f + ny * bow)
    p.moveTo(from.x, from.y)
    p.quadraticTo(ctrl.x, ctrl.y, to.x, to.y)

    val tangentAngle = atan2((to.y - ctrl.y).toDouble(), (to.x - ctrl.x).toDouble())
    val headLen = (7.5f * dpPx).coerceAtMost(dist * 0.45f)
    val spread = 0.50
    p.moveTo(
        to.x - (headLen * cos(tangentAngle - spread)).toFloat(),
        to.y - (headLen * sin(tangentAngle - spread)).toFloat(),
    )
    p.lineTo(to.x, to.y)
    p.lineTo(
        to.x - (headLen * cos(tangentAngle + spread)).toFloat(),
        to.y - (headLen * sin(tangentAngle + spread)).toFloat(),
    )
    return p
}

internal fun buildHandCheckmark(origin: Offset, sizePx: Float): Path = Path().apply {
    moveTo(origin.x, origin.y + sizePx * 0.52f)
    quadraticTo(origin.x + sizePx * 0.20f, origin.y + sizePx * 0.72f, origin.x + sizePx * 0.36f, origin.y + sizePx * 0.90f)
    cubicTo(
        origin.x + sizePx * 0.52f, origin.y + sizePx * 0.55f,
        origin.x + sizePx * 0.76f, origin.y + sizePx * 0.22f,
        origin.x + sizePx, origin.y + sizePx * 0.05f,
    )
}

internal fun measureStaticLayout(text: CharSequence, paint: TextPaint, maxWidthPx: Int): StaticLayout =
    StaticLayout.Builder.obtain(text, 0, text.length, paint, maxWidthPx.coerceAtLeast(32))
        .setAlignment(Layout.Alignment.ALIGN_NORMAL)
        .setLineSpacing(0f, 1.18f)
        .setIncludePad(false)
        .build()

internal fun measureCueBox(
    cue: PaperCue,
    primaryPaint: TextPaint,
    secondaryPaint: TextPaint,
    maxWidthPx: Int,
    lineGapPx: Float,
    padX: Float,
    padY: Float,
): Pair<Float, Float> {
    val innerW = (maxWidthPx - (padX * 2f).roundToInt()).coerceAtLeast(48)
    var maxW = 0f
    var totalH = 0f
    cue.allLines.forEachIndexed { idx, line ->
        val paint = if (idx == 0) primaryPaint else secondaryPaint
        val sl = measureStaticLayout(formatMathSpannable(line), paint, innerW)
        for (i in 0 until sl.lineCount) {
            maxW = max(maxW, sl.getLineWidth(i))
        }
        totalH += sl.height
        if (idx > 0) totalH += lineGapPx
    }
    return (maxW + padX * 2f + 4f).coerceAtMost(maxWidthPx.toFloat()) to (totalH + padY * 2f + 4f)
}

/**
 * Skydive paper annotation bridge for AI Ink Coach.
 * - Synchronizes frozen document-space geometry in [SkydiveCoachPainter] ONLY when report, review,
 *   hint level, boxed area, or page aspect changes (never on zoom/pan/scroll/continue-writing).
 * - Actual rendering runs natively inside [InkCanvasView.onDraw] under the page's exact transform
 *   matrix — zero frame lag, zero Compose recomposition during pinch/pan, <= 1px anchor lock,
 *   and strict proportional scaling of text, math formulas, arrows, and hand-drawn marks.
 * - Exposes lightweight touch-transparent accessibility/test semantics anchors over the frozen boxes.
 */
@Composable
internal fun InkCoachOverlayLayer(
    coach: InkCoachState,
    view: InkCanvasView?,
    overlayOrigin: Offset,
    containerSize: IntSize,
    page: NotebookPage? = null,
    scrollTick: Int = 0,
    onOverflowChanged: (List<Int>) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val ctx = LocalContext.current
    val density = LocalDensity.current
    val current = coach.currentVersion()
    val activeReport = coach.report?.takeIf { it.version.question == current.question }
    val reportVersion = activeReport?.version ?: current
    val activeReview = coach.needsReview?.takeIf { it.review.version == current }
    val activeHintAction = activeReport?.action?.takeIf { it == InkAction.HINT || it == InkAction.NEXT_STEP }
    val hintLevelSig = if (activeReport != null && activeHintAction != null) {
        activeReport.overlays.map { o ->
            o.box.step to coach.hintLevelFor(reportVersion, activeHintAction, o.box.step, o.hintCount.coerceAtLeast(1))
        }
    } else emptyList()

    // Sync frozen document-space painter ONLY when report/review/hints/area/open/collapsed/aspect changes.
    val pageAspect = view?.pageShape ?: 1.4f
    val infinite = view?.infiniteCanvas == true
    val changed = remember(
        coach.open, coach.collapsed, coach.answerArea, coach.lastUsedArea,
        activeReport, activeReview, hintLevelSig, coach.sheetSteps.size,
        pageAspect, infinite, view,
    ) {
        coach.painter.sync(ctx, coach, page, pageAspect, infinite)
    }
    SideEffect {
        if (changed) view?.postInvalidateOnAnimation()
    }

    val scene = coach.painter.currentScene
    val overflowSteps = if (coach.open) scene?.overflowSteps.orEmpty() else emptyList()
    LaunchedEffect(overflowSteps) {
        onOverflowChanged(overflowSteps)
    }

    if (!coach.open || view == null || view.width <= 0 || view.height <= 0 || containerSize.width <= 0 || containerSize.height <= 0) {
        return
    }
    val items = scene?.items.orEmpty()
    val hasArea = !coach.collapsed && coach.answerArea != null
    if (items.isEmpty() && !hasArea) return

    // Lightweight settled-viewport projection strictly for touch-transparent semantics anchors (ZERO drawing!).
    val tick = coach.viewportTick + scrollTick
    val viewport = remember(tick, view, overlayOrigin, containerSize, view.zoom, view.width, view.height) {
        if (!view.isAttachedToWindow || view.width <= 0 || view.height <= 0) null
        else {
            val xy = IntArray(2)
            view.getLocationInWindow(xy)
            view.inkViewport(xy[0] - overlayOrigin.x, xy[1] - overlayOrigin.y)
        }
    } ?: return

    Box(modifier.fillMaxSize().testTag("ink-coach-overlay-canvas")) {
        for (item in items) {
            val projected = viewport.project(item.docNoteRect)
            val tag = if (item.compact) "paper-compact-${item.step}-${item.side}" else "paper-note-${item.step}-${item.side}"
            val wDp = with(density) { projected.width.coerceAtLeast(1f).toDp() }
            val hDp = with(density) { projected.height.coerceAtLeast(1f).toDp() }
            val semanticPrefix = when (item.tone) {
                PaperTone.FIRST_ERROR -> "first-error:"
                PaperTone.CONSEQUENCE -> "dependent:${item.dependsOnStep ?: 0}:"
                PaperTone.NEXT_STEP -> "next-step:"
                else -> ""
            }
            Box(
                Modifier
                    .offset { IntOffset(projected.left.roundToInt(), projected.top.roundToInt()) }
                    .size(wDp, hDp)
                    .testTag(tag)
                    .semantics {
                        contentDescription = "$semanticPrefix${item.mark.name.lowercase()}:${item.span.name.lowercase()}:${item.visibleText}"
                        text = AnnotatedString(item.visibleText)
                    },
            )
            if ((item.tone == PaperTone.HINT || item.tone == PaperTone.NEXT_STEP) && !item.compact) {
                item.allLines.forEachIndexed { idx, lineText ->
                    val lv = idx + 1
                    Box(
                        Modifier
                            .offset { IntOffset(projected.left.roundToInt(), (projected.top + idx * 18f).roundToInt()) }
                            .size(1.dp)
                            .testTag("coach-hint-level-$lv")
                            .semantics { text = AnnotatedString(lineText) },
                    )
                }
            }
        }
    }
}

/**
 * Minimal floating 5-mode capsule + non-blocking result cards (SOLVE / VISUAL / dense-canvas HINT side sheet).
 * Preserves budget selector, session call count, collapsible pill, NeedsReview flow, and StudyCoach weak-point loop.
 */
@Composable
internal fun InkCoachCapsule(
    coach: InkCoachState,
    page: NotebookPage,
    view: InkCanvasView?,
    overlayOrigin: Offset,
    overflowSteps: List<Int>,
    onOpenSettings: () -> Unit,
    onArchived: (String) -> Unit,
    onWriteBack: (PracticeOutcome) -> Unit,
    onOpenWeakPoints: () -> Unit = {},
    onInsertAnswerText: (text: String, anchorRegion: InkRect) -> Boolean = { _, _ -> false },
    onInsertDiagramImage: (saved: SavedCoachDiagram, anchorRegion: InkRect) -> Boolean = { _, _ -> false },
    modifier: Modifier = Modifier,
) {
    if (!coach.open) return
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var budgetMenu by remember { mutableStateOf(false) }

    LaunchedEffect(coach.open, budgetMenu) {
        if (coach.open) coach.refreshModelCapability()
    }

    val current = coach.currentVersion()
    val validReport = coach.report?.takeIf { it.version.question == current.question }
    val reportVersion = validReport?.version ?: current
    val activeReview = coach.needsReview?.takeIf { it.review.version == current }
    val activeOffline = coach.offlineResult?.takeIf { it.version == current }
    val activeHintAction = validReport?.action?.takeIf { it == InkAction.HINT || it == InkAction.NEXT_STEP }
    val hintOverlay = if (activeHintAction != null) validReport.overlays.firstOrNull() else null
    val hintMax = hintOverlay?.hintCount?.coerceIn(1, 4) ?: 0
    val hintCur = if (hintOverlay != null && activeHintAction != null) {
        coach.hintLevelFor(reportVersion, activeHintAction, hintOverlay.box.step, hintMax)
    } else 0
    val activeSolution = validReport?.takeIf { it.action == InkAction.SOLVE }?.solution
    val activeDiagram = validReport?.takeIf { it.action == InkAction.VISUAL }?.diagram
    val hasCheckErrors = validReport != null && validReport.action == InkAction.CHECK && validReport.overlays.isNotEmpty()
    val canArchiveNow = validReport?.canArchive(current) == true && activeReview == null
    val archived = coach.archivedRevision == current.revision
    val practice = coach.activePractice?.takeIf { it.noteId == coach.activeNoteId && it.pageId == coach.activePageId }
    // NeedsReview and Error strips already have their own 取消 / × controls; avoid an orphan 清除 pill above them.
    val hasClearableResult = validReport != null || activeOffline != null
    val busy = coach.budget.busy || coach.archiving || coach.insertingDiagram
    val anchorArea = coach.lastUsedArea ?: coach.answerArea ?: InkRect(0.08f, 0.08f, 0.92f, 0.42f)

    Column(
        modifier = modifier.widthIn(max = 680.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (coach.collapsed) {
            Surface(
                modifier = Modifier
                    .testTag("ink-coach-capsule-collapsed")
                    .clickable { coach.collapsed = false },
                shape = RoundedCornerShape(99.dp),
                color = FolioColors.Surface.copy(alpha = 0.94f),
                border = BorderStroke(1.dp, ChromeLine),
                shadowElevation = 3.dp,
            ) {
                Row(
                    Modifier.padding(horizontal = 11.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Box(Modifier.size(6.dp).background(FolioColors.Selection, CircleShape))
                    val countLabel = if (coach.budgetMode == CoachBudgetMode.OfflineOnly) "离线" else "${coach.budget.used}/${coach.budget.limit}"
                    Text("伴学 $countLabel", fontSize = 11.5.sp, fontWeight = FontWeight.Medium, color = ChromeInk)
                }
            }
            return
        }

        // Primary minimal floating 5-mode action strip (scrollable horizontally for narrow/split panes)
        Surface(
            modifier = Modifier.testTag("ink-coach-capsule"),
            shape = RoundedCornerShape(99.dp),
            color = FolioColors.Surface.copy(alpha = 0.96f),
            border = BorderStroke(1.dp, ChromeLine),
            shadowElevation = 4.dp,
        ) {
            Row(
                Modifier
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 6.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                TextButton(
                    onClick = {
                        view?.flushInput()
                        if (coach.answerArea != null) {
                            coach.clearArea()
                            Toast.makeText(ctx, "已切换为直接扫当前屏", Toast.LENGTH_SHORT).show()
                        } else {
                            coach.pendingAction = null
                            coach.selecting = CoachSelectKind.REGION
                        }
                    },
                    enabled = !busy,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    modifier = Modifier.height(32.dp).testTag("coach-select-region-btn"),
                ) {
                    Text(
                        if (coach.answerArea != null) "切扫屏" else "框单题",
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = FolioColors.Selection,
                        maxLines = 1,
                    )
                }

                CapsuleDivider()

                CoachModeChip(
                    label = "直接解答",
                    tag = "coach-solve-btn",
                    selected = validReport?.action == InkAction.SOLVE,
                    enabled = !busy,
                    accentColor = FolioColors.Ink,
                ) { coach.trigger(InkAction.SOLVE, page, view, overlayOrigin, scope) }

                CoachModeChip(
                    label = "分步提示",
                    tag = "coach-hint-btn",
                    selected = validReport?.action == InkAction.HINT,
                    enabled = !busy,
                    accentColor = FolioColors.SageText,
                ) { coach.trigger(InkAction.HINT, page, view, overlayOrigin, scope) }

                CoachModeChip(
                    label = "画图演示",
                    tag = "coach-visual-btn",
                    selected = validReport?.action == InkAction.VISUAL,
                    enabled = !busy,
                    accentColor = FolioColors.Selection,
                ) { coach.trigger(InkAction.VISUAL, page, view, overlayOrigin, scope) }

                CoachModeChip(
                    label = "教下一步",
                    tag = "coach-next-step-btn",
                    selected = validReport?.action == InkAction.NEXT_STEP,
                    enabled = !busy,
                    accentColor = FolioColors.SageText,
                ) { coach.trigger(InkAction.NEXT_STEP, page, view, overlayOrigin, scope) }

                CoachModeChip(
                    label = "检查纠错",
                    tag = "coach-check-btn",
                    selected = validReport?.action == InkAction.CHECK,
                    enabled = !busy,
                    accentColor = FolioColors.DangerStrong,
                ) { coach.trigger(InkAction.CHECK, page, view, overlayOrigin, scope) }

                CapsuleDivider()

                Box {
                    val budgetText = if (coach.budgetMode == CoachBudgetMode.OfflineOnly) "离线 ▾"
                    else "${coach.budget.used}/${coach.budget.limit} ▾"
                    TextButton(
                        onClick = { budgetMenu = true },
                        contentPadding = PaddingValues(horizontal = 7.dp, vertical = 2.dp),
                        modifier = Modifier.height(32.dp).testTag("coach-budget-btn"),
                    ) {
                        Text(budgetText, fontSize = 11.sp, color = FolioColors.Muted, maxLines = 1)
                    }
                    DropdownMenu(
                        expanded = budgetMenu,
                        onDismissRequest = { budgetMenu = false },
                        modifier = Modifier.semantics { testTagsAsResourceId = true },
                    ) {
                        DropdownMenuItem(
                            text = { Text("${coach.budgetMode.label} · 已看图 ${coach.budget.used}/${coach.budget.limit}", fontSize = 12.sp, color = FolioColors.Muted) },
                            enabled = false,
                            onClick = {},
                        )
                        CoachBudgetMode.entries.forEach { mode ->
                            val picked = mode == coach.budgetMode
                            DropdownMenuItem(
                                text = {
                                    Column {
                                        Text((if (picked) "✓ " else "") + mode.label, fontSize = 13.sp, fontWeight = if (picked) FontWeight.SemiBold else FontWeight.Normal)
                                        Text(mode.detail, fontSize = 11.sp, color = FolioColors.Muted)
                                    }
                                },
                                onClick = {
                                    budgetMenu = false
                                    coach.chooseBudgetMode(mode)
                                },
                            )
                        }
                        HorizontalDivider(color = ChromeLine)
                        Column(
                            Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Text(
                                "思考强度 · ${coach.thinkingEffort.label}",
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Medium,
                                color = FolioColors.Muted,
                            )
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                ThinkingEffort.entries.forEach { preset ->
                                    val picked = preset == coach.thinkingEffort
                                    Surface(
                                        modifier = Modifier
                                            .height(28.dp)
                                            .testTag("coach-thinking-effort-${preset.key}")
                                            .clickable {
                                                coach.chooseThinkingEffort(preset, scope)
                                                Toast.makeText(ctx, "思考强度已设为「${preset.label}」", Toast.LENGTH_SHORT).show()
                                            },
                                        shape = RoundedCornerShape(99.dp),
                                        color = if (picked) FolioColors.AccentSoft else FolioColors.SurfaceRaised,
                                        border = BorderStroke(1.dp, if (picked) FolioColors.SageStrong else ChromeLine),
                                    ) {
                                        Box(Modifier.padding(horizontal = 9.dp), contentAlignment = Alignment.Center) {
                                            Text(
                                                preset.label,
                                                fontSize = 11.5.sp,
                                                fontWeight = if (picked) FontWeight.SemiBold else FontWeight.Normal,
                                                color = if (picked) FolioColors.SageText else ChromeInk,
                                                maxLines = 1,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        HorizontalDivider(color = ChromeLine)
                        DropdownMenuItem(
                            text = { Text("本机离线识别（仅转写 · 不耗次数）", fontSize = 13.sp) },
                            onClick = {
                                budgetMenu = false
                                coach.triggerOffline(page, view, overlayOrigin, scope)
                            },
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    (if (coach.confirmBeforeSend) "✓ " else "") + "发送前先看预览确认",
                                    fontSize = 13.sp,
                                )
                            },
                            onClick = {
                                budgetMenu = false
                                coach.confirmBeforeSend = !coach.confirmBeforeSend
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(if (coach.answerArea != null) "重框单题区域" else "框选单题区域", fontSize = 13.sp) },
                            onClick = {
                                budgetMenu = false
                                view?.flushInput()
                                coach.selecting = CoachSelectKind.REGION
                            },
                        )
                        if (coach.answerArea != null) {
                            DropdownMenuItem(
                                text = { Text("恢复默认可见纸面", fontSize = 13.sp) },
                                onClick = {
                                    budgetMenu = false
                                    coach.setArea(null)
                                },
                            )
                        }
                        DropdownMenuItem(
                            text = { Text(if (coach.hasStem()) "编辑补充文字（${coach.stemLabel.take(10)}）" else "补充文字题干（可选）", fontSize = 13.sp) },
                            onClick = {
                                budgetMenu = false
                                coach.pendingAction = null
                                coach.setupDialog = true
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("模型设置", fontSize = 13.sp) },
                            onClick = {
                                budgetMenu = false
                                onOpenSettings()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("退出伴学", fontSize = 13.sp, color = FolioColors.Danger) },
                            onClick = {
                                budgetMenu = false
                                coach.cancelRunning()
                                coach.invalidate(clearReminder = true)
                                coach.open = false
                            },
                        )
                    }
                }

                TextButton(
                    onClick = { coach.collapsed = true },
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                    modifier = Modifier.height(32.dp).testTag("coach-collapse-btn"),
                ) {
                    Text("收起", fontSize = 11.sp, color = FolioColors.Muted, maxLines = 1)
                }
            }
        }

        // Contextual secondary action bar for active mode (next hint level, CHECK archive/detail/similar, clear)
        val showHintNext = hintOverlay != null && activeHintAction != null && hintCur < hintMax
        val showReopenHintSheet = hintOverlay != null && overflowSteps.isNotEmpty() && coach.hintSideSheetDismissed
        val showReopenSolve = activeSolution != null && coach.solveCardDismissed
        val showReopenVisual = activeDiagram != null && coach.visualCardDismissed
        val showWriteback = practice != null && validReport?.version == current && validReport.action == InkAction.CHECK && (!canArchiveNow || archived) && !coach.practiceWrittenBack
        val showSecondaryBar = showHintNext || showReopenHintSheet || showReopenSolve || showReopenVisual ||
            hasCheckErrors || canArchiveNow || archived || showWriteback || (hasClearableResult && !busy)

        if (showSecondaryBar) {
            SlimCoachStrip(testTag = "coach-context-strip") {
                if (showHintNext) {
                    val overlay = hintOverlay!!
                    val action = activeHintAction!!
                    SlimLink("+再提示 ${hintCur + 1}/$hintMax", tag = "coach-hint-next-level") {
                        coach.advanceHintLevel(reportVersion, action, overlay.box.step, hintMax)
                    }
                }
                if (showReopenHintSheet) {
                    SlimLink("查看侧边提示", tag = "coach-reopen-hint-sheet-btn") {
                        coach.hintSideSheetDismissed = false
                    }
                }
                if (showReopenSolve) {
                    SlimLink("展开解答", tag = "coach-show-solve-btn") { coach.solveCardDismissed = false }
                }
                if (showReopenVisual) {
                    SlimLink("展开图示", tag = "coach-show-visual-btn") { coach.visualCardDismissed = false }
                }
                if (hasCheckErrors) {
                    val suffix = if (overflowSteps.isNotEmpty()) "(${overflowSteps.size})" else ""
                    SlimLink("详情$suffix", tag = "coach-detail-btn", color = FolioColors.DangerStrong) {
                        coach.detailDialogOpen = true
                    }
                }
                if (canArchiveNow) {
                    SlimLink(
                        label = if (archived) "已归档" else if (coach.archiving) "归档中" else "归档错题",
                        tag = "coach-archive-btn",
                        color = if (archived) FolioColors.Muted else FolioColors.Ink,
                        enabled = !archived && !coach.archiving,
                    ) {
                        val archive = validReport.archive ?: return@SlimLink
                        coach.archiveReport(ctx, scope) { cardId ->
                            onArchived(cardId)
                            if (practice != null && !coach.practiceWrittenBack) {
                                coach.practiceWrittenBack = true
                                onWriteBack(PracticeOutcome(practice.id, "needs_review", archive.summary, cardId))
                            }
                            Toast.makeText(ctx, "已归档到错题集与薄弱点", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
                if (showWriteback) {
                    val activePrac = practice!!
                    SlimLink(
                        label = if (hasCheckErrors) "回填需巩固" else "回填掌握",
                        tag = "coach-writeback-btn",
                    ) {
                        val summary = validReport.archive?.summary ?: "已完成手写练习"
                        coach.practiceWrittenBack = true
                        onWriteBack(PracticeOutcome(activePrac.id, if (hasCheckErrors) "needs_review" else "passed", summary, coach.archivedCardId.orEmpty()))
                        Toast.makeText(ctx, "已回填练习结果", Toast.LENGTH_SHORT).show()
                    }
                } else if (archived) {
                    SlimLink("练同类", tag = "coach-similar-btn", click = onOpenWeakPoints)
                }
                if (hasClearableResult && !busy) {
                    SlimLink("清除", tag = "coach-clear-btn", color = FolioColors.Muted) { coach.clearAnnotations() }
                }
            }
        }

        // Transient status / NeedsReview / Error / Offline / Capability / Practice slim strip
        when {
            coach.budget.busy || coach.insertingDiagram || coach.status != null -> {
                SlimCoachStrip(testTag = "coach-status-strip") {
                    if (coach.budget.busy || coach.insertingDiagram) CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 1.8.dp)
                    Text(coach.status ?: "处理中…", fontSize = 11.5.sp, color = ChromeInk, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (coach.budget.busy) {
                        SlimLink("取消") { coach.cancelRunning() }
                    }
                }
            }
            activeReview != null -> {
                val rev = activeReview.review
                val label = when {
                    rev.source == InkReviewSource.STEM -> "题目区域待核对 · ${rev.reason.label}"
                    rev.step != null -> "第 ${rev.step} 步待核对 · 未判错未归档"
                    else -> "内容待核对 · ${rev.reason.label} · 未判错未归档"
                }
                SlimCoachStrip(
                    testTag = "coach-needs-review-strip",
                    containerColor = FolioColors.WarningContainer.copy(alpha = 0.96f),
                    borderColor = FolioColors.Attention.copy(alpha = 0.55f),
                ) {
                    Text(label, fontSize = 11.5.sp, color = FolioColors.Ink, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    if (activeReview.preview != null) {
                        SlimLink("看原图", tag = "coach-review-preview-btn") { coach.reviewPreviewDialogOpen = true }
                    }
                    SlimLink("直接作答", tag = "coach-review-force-solve-btn") {
                        val action = coach.lastAction ?: InkAction.SOLVE
                        coach.dismissNeedsReview()
                        coach.trigger(action, page, view, overlayOrigin, scope, forceSolve = true)
                    }
                    SlimLink("重框区域", tag = "coach-review-reselect") {
                        coach.dismissNeedsReview()
                        view?.flushInput()
                        coach.pendingAction = coach.lastAction
                        coach.selecting = CoachSelectKind.REGION
                    }
                    SlimLink("取消", tag = "coach-review-cancel") { coach.dismissNeedsReview() }
                }
            }
            coach.error != null && coach.error != InkError.STALE -> {
                val err = coach.error!!
                SlimCoachStrip(
                    testTag = "coach-error-strip",
                    containerColor = FolioColors.DangerContainer.copy(alpha = 0.96f),
                    borderColor = FolioColors.Danger.copy(alpha = 0.45f),
                ) {
                    Text(
                        "${coach.errorStage} ${coachErrorText(err)}",
                        fontSize = 11.5.sp,
                        color = FolioColors.OnDangerContainer,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    when (err) {
                        InkError.UNCONFIGURED, InkError.PROVIDER_CONFIG, InkError.BAD_ENVELOPE, InkError.NO_SPECIFIC_HINT -> {
                            SlimLink("配模型", tag = "coach-open-settings-btn", click = onOpenSettings)
                            SlimLink("离线转写", tag = "coach-offline-fallback-btn") { coach.triggerOffline(page, view, overlayOrigin, scope) }
                        }
                        InkError.EMPTY, InkError.TOO_MANY_STEPS, InkError.IMAGE, InkError.BAD_STEM, InkError.MISSING_STEM -> {
                            SlimLink("重框区域", tag = "coach-error-rebox-btn") {
                                view?.flushInput()
                                coach.pendingAction = coach.lastAction
                                coach.selecting = CoachSelectKind.REGION
                            }
                        }
                        InkError.INPUT_LIMIT -> SlimLink("编辑文字") { coach.setupDialog = true }
                        InkError.BUDGET -> {
                            SlimLink("调预算") { budgetMenu = true }
                            SlimLink("离线转写") { coach.triggerOffline(page, view, overlayOrigin, scope) }
                        }
                        InkError.TIMEOUT, InkError.TRANSPORT, InkError.INVALID_RESPONSE, InkError.BAD_JSON,
                        InkError.NO_REPLY, InkError.STEP_MISMATCH, InkError.REFUSED, InkError.PROVIDER_BUSY,
                        InkError.BLOCKED_HINT, InkError.INCOMPLETE -> {
                            SlimLink("重试", tag = "coach-retry-btn") { coach.trigger(coach.lastAction ?: InkAction.HINT, page, view, overlayOrigin, scope) }
                            SlimLink("离线转写") { coach.triggerOffline(page, view, overlayOrigin, scope) }
                        }
                        else -> Unit
                    }
                    SlimLink("×") { coach.clearAnnotations() }
                }
            }
            activeOffline != null -> {
                SlimCoachStrip(testTag = "coach-offline-strip") {
                    Text(
                        "${activeOffline.source.label}（仅转写·不评分）：${activeOffline.transcript.replace('\n', ' ')}",
                        fontSize = 11.5.sp,
                        color = ChromeInk,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    SlimLink("展开", tag = "coach-offline-expand-btn") { coach.offlineDialogOpen = true }
                    SlimLink("×") { coach.clearAnnotations() }
                }
            }
            coach.productionVisionMissing() && validReport == null -> {
                SlimCoachStrip(
                    testTag = "coach-unconfigured-banner",
                    containerColor = FolioColors.WarningContainer.copy(alpha = 0.94f),
                    borderColor = FolioColors.Attention.copy(alpha = 0.45f),
                ) {
                    Text(
                        "未配置视觉模型：暂不能看图伴学，仅可用本机离线转写",
                        fontSize = 11.5.sp,
                        color = FolioColors.Ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    SlimLink("去配置", tag = "coach-open-settings-btn", click = onOpenSettings)
                    SlimLink("离线转写", tag = "coach-offline-fallback-btn") { coach.triggerOffline(page, view, overlayOrigin, scope) }
                }
            }
            practice != null && !coach.practiceWrittenBack && validReport == null -> {
                SlimCoachStrip(testTag = "coach-practice-banner") {
                    Text("变式练习 · ${practice.topic}", fontSize = 11.5.sp, color = FolioColors.SageText, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    SlimLink("标记掌握", tag = "coach-practice-done-btn") {
                        coach.practiceWrittenBack = true
                        onWriteBack(PracticeOutcome(practice.id, "passed", "已完成手写练习"))
                        Toast.makeText(ctx, "已回填练习结果", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }

        // Mode 1: Direct Answer floating result card with one-tap 「贴到页面」
        if (activeSolution != null && !coach.solveCardDismissed) {
            CoachSolveResultCard(
                solution = activeSolution,
                onPasteToPage = {
                    val pasteText = activeSolution.toPasteText()
                    if (onInsertAnswerText(pasteText, anchorArea)) {
                        Toast.makeText(ctx, ctx.getString(R.string.editor_coach_pasted), Toast.LENGTH_SHORT).show()
                    }
                },
                onDismiss = { coach.solveCardDismissed = true },
            )
        }

        // Mode 3: Visual Diagram floating card with pure-Kotlin rendered bitmap + one-tap 「插入页面」
        if (activeDiagram != null && !coach.visualCardDismissed) {
            CoachVisualResultCard(
                diagram = activeDiagram,
                inserting = coach.insertingDiagram,
                onInsertToPage = {
                    if (coach.insertingDiagram) return@CoachVisualResultCard
                    coach.insertingDiagram = true
                    scope.launch {
                        try {
                            val saved = withContext(Dispatchers.IO) {
                                saveCoachDiagramPng(activeDiagram, ctx.filesDir)
                            }
                            if (onInsertDiagramImage(saved, anchorArea)) {
                                Toast.makeText(ctx, ctx.getString(R.string.editor_coach_inserted), Toast.LENGTH_SHORT).show()
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            Toast.makeText(ctx, ctx.getString(R.string.editor_coach_diagram_save_failed), Toast.LENGTH_SHORT).show()
                        } finally {
                            coach.insertingDiagram = false
                        }
                    }
                },
                onDismiss = { coach.visualCardDismissed = true },
            )
        }

        // Dense-canvas fallback sheet for HINT / NEXT_STEP when whitespace cannot hold the bubble without covering ink
        if (hintOverlay != null && activeHintAction != null && overflowSteps.isNotEmpty() && !coach.hintSideSheetDismissed) {
            CoachHintFallbackSheet(
                action = activeHintAction,
                overlay = hintOverlay,
                currentLevel = hintCur,
                maxLevel = hintMax,
                onNextLevel = { coach.advanceHintLevel(reportVersion, activeHintAction, hintOverlay.box.step, hintMax) },
                onDismiss = { coach.hintSideSheetDismissed = true },
            )
        }
    }

    // On-demand CHECK detail dialog
    if (coach.detailDialogOpen && validReport != null && validReport.action == InkAction.CHECK) {
        val archive = validReport.archive
        val first = validReport.firstError
        AlertDialog(
            onDismissRequest = { coach.detailDialogOpen = false },
            modifier = Modifier.semantics { testTagsAsResourceId = true },
            containerColor = FolioColors.Surface,
            titleContentColor = FolioColors.Ink,
            textContentColor = FolioColors.Ink,
            shape = RoundedCornerShape(18.dp),
            title = {
                Text(
                    if (first != null) "检查纠错详情 · 优先修正第 ${first.box.step} 处" else "检查纠错详情",
                    fontSize = 15.5.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (archive != null) {
                        CoachFormulaText("${archive.problemType} · ${archive.summary}", color = FolioColors.Ink, fontSize = 12.5.sp)
                        if (archive.mistakeTags.isNotEmpty()) {
                            Text("独立错因：${archive.mistakeTags.joinToString(" · ")}", fontSize = 11.5.sp, color = FolioColors.Muted)
                        }
                    }
                    validReport.overlays.forEach { item ->
                        val isDep = item.dependsOnStep != null
                        val isFirst = first != null && item.box.step == first.box.step
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (isDep) FolioColors.WarningContainer else FolioColors.DangerContainer,
                            border = BorderStroke(1.dp, (if (isDep) FolioColors.Attention else FolioColors.Danger).copy(alpha = 0.35f)),
                            modifier = Modifier.fillMaxWidth().testTag("coach-detail-item-${item.box.step}"),
                        ) {
                            Column(Modifier.padding(9.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                val head = when {
                                    isDep -> "第 ${item.box.step} 处 · 连带受第 ${item.dependsOnStep} 处影响"
                                    isFirst -> {
                                        val tag = item.knowledgeTag.takeIf { it.isNotBlank() }?.let { "（$it）" }.orEmpty()
                                        "首发错因 · 第 ${item.box.step} 处 · ${item.shortTip}$tag"
                                    }
                                    else -> {
                                        val tag = item.knowledgeTag.takeIf { it.isNotBlank() }?.let { "（$it）" }.orEmpty()
                                        "第 ${item.box.step} 处 · ${item.shortTip}$tag"
                                    }
                                }
                                CoachFormulaText(head, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = if (isDep) FolioColors.Ink else FolioColors.OnDangerContainer)
                                item.guide?.takeIf { it.isNotBlank() }?.let { g ->
                                    CoachFormulaText("修改建议：$g", fontSize = 12.sp, color = FolioColors.Ink)
                                }
                                if (item.detail.isNotBlank()) {
                                    CoachFormulaText(item.detail, fontSize = 12.sp, color = FolioColors.Ink, lineHeight = 19.sp)
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { coach.detailDialogOpen = false }) { Text("关闭") }
            },
        )
    }

    // On-demand NeedsReview confirmed preview image dialog
    if (coach.reviewPreviewDialogOpen && activeReview != null) {
        val rev = activeReview.review
        val previewJpeg = activeReview.preview?.regionJpeg
        val reviewBmp by produceState<ImageBitmap?>(null, previewJpeg) {
            value = previewJpeg?.let { withContext(Dispatchers.Default) { decodeDataImage(it) } }
        }
        AlertDialog(
            onDismissRequest = { coach.reviewPreviewDialogOpen = false },
            modifier = Modifier.semantics { testTagsAsResourceId = true },
            containerColor = FolioColors.Surface,
            titleContentColor = FolioColors.Ink,
            textContentColor = FolioColors.Ink,
            shape = RoundedCornerShape(18.dp),
            title = { Text("待核对 1:1 区域原图", fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(rev.reason.label, fontSize = 12.5.sp, color = FolioColors.Ink)
                    Text("识别不确定，未判错且不会归档错题卡。重框或补充清晰字迹后可重新发送。", fontSize = 11.5.sp, color = FolioColors.Muted)
                    reviewBmp?.let { bmp ->
                        Surface(shape = RoundedCornerShape(10.dp), color = FolioColors.Page, border = BorderStroke(1.dp, ChromeLine)) {
                            Image(bmp, "待核对区域原图", contentScale = ContentScale.Fit, modifier = Modifier.fillMaxWidth().heightIn(max = 220.dp).padding(6.dp))
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { coach.reviewPreviewDialogOpen = false }) { Text("关闭") }
            },
        )
    }

    // On-demand full Offline transcript dialog (strictly non-grading)
    if (coach.offlineDialogOpen && activeOffline != null) {
        AlertDialog(
            onDismissRequest = { coach.offlineDialogOpen = false },
            modifier = Modifier.semantics { testTagsAsResourceId = true },
            containerColor = FolioColors.Surface,
            titleContentColor = FolioColors.Ink,
            textContentColor = FolioColors.Ink,
            shape = RoundedCornerShape(18.dp),
            title = { Text(activeOffline.source.label, fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("离线转写仅供本机核对，不消耗看图次数，不评分、不归档错题卡。", fontSize = 11.5.sp, color = FolioColors.Muted)
                    Text(activeOffline.transcript, fontSize = 13.sp, color = FolioColors.Ink, lineHeight = 20.sp)
                }
            },
            confirmButton = {
                TextButton(onClick = { coach.offlineDialogOpen = false }) { Text("关闭") }
            },
        )
    }
}

@Composable
private fun CapsuleDivider() {
    Box(Modifier.width(1.dp).height(16.dp).background(ChromeLine))
}

@Composable
private fun CoachModeChip(
    label: String,
    tag: String,
    selected: Boolean,
    enabled: Boolean,
    accentColor: Color,
    onClick: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .height(30.dp)
            .testTag(tag)
            .clickable(enabled = enabled, onClick = onClick),
        shape = RoundedCornerShape(99.dp),
        color = if (selected) FolioColors.AccentSoft else FolioColors.Surface.copy(alpha = 0f),
        border = if (selected) BorderStroke(1.dp, accentColor.copy(alpha = 0.45f)) else null,
    ) {
        Box(
            Modifier.padding(horizontal = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                label,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (!enabled) FolioColors.Disabled else if (selected) accentColor else ChromeInk,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun CoachSolveResultCard(
    solution: InkSolution,
    onPasteToPage: () -> Unit,
    onDismiss: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .widthIn(min = 280.dp, max = 480.dp)
            .fillMaxWidth(0.94f)
            .testTag("coach-solve-card"),
        shape = RoundedCornerShape(16.dp),
        color = FolioColors.Surface.copy(alpha = 0.97f),
        border = BorderStroke(1.dp, ChromeLine),
        shadowElevation = 6.dp,
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CoachFormulaText(
                    solution.title.ifBlank { "直接解答" },
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = FolioColors.Ink,
                    modifier = Modifier.weight(1f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                SlimLink("收起", tag = "coach-solve-dismiss-btn", color = FolioColors.Muted, click = onDismiss)
            }
            Column(
                Modifier
                    .heightIn(max = 260.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                solution.steps.forEachIndexed { idx, step ->
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = FolioColors.SurfaceRaised,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(Modifier.padding(horizontal = 10.dp, vertical = 7.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            CoachFormulaText(
                                "${idx + 1}. ${step.title}",
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = FolioColors.Ink,
                            )
                            CoachFormulaText(
                                step.content,
                                fontSize = 12.sp,
                                color = FolioColors.Ink,
                                lineHeight = 20.sp,
                            )
                        }
                    }
                }
                if (solution.finalAnswer.isNotBlank()) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = FolioColors.AccentSoft,
                        border = BorderStroke(1.dp, FolioColors.SageText.copy(alpha = 0.35f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        CoachFormulaText(
                            "最终答案：${solution.finalAnswer}",
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = FolioColors.SageText,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        )
                    }
                }
                if (solution.keyPoints.isNotEmpty()) {
                    CoachFormulaText(
                        "要点：${solution.keyPoints.joinToString(" · ")}",
                        fontSize = 11.5.sp,
                        color = FolioColors.Muted,
                    )
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                Button(
                    onClick = onPasteToPage,
                    colors = ButtonDefaults.buttonColors(containerColor = FolioColors.SageStrong, contentColor = FolioColors.OnAccent),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    modifier = Modifier.height(34.dp).testTag("coach-paste-solution-btn"),
                ) {
                    Text("贴到页面", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
private fun CoachVisualResultCard(
    diagram: InkDiagram,
    inserting: Boolean,
    onInsertToPage: () -> Unit,
    onDismiss: () -> Unit,
) {
    val bmp by produceState<ImageBitmap?>(null, diagram) {
        value = withContext(Dispatchers.Default) {
            runCatching { renderCoachDiagram(diagram, widthPx = 1200, heightPx = 900).asImageBitmap() }.getOrNull()
        }
    }
    Surface(
        modifier = Modifier
            .widthIn(min = 280.dp, max = 460.dp)
            .fillMaxWidth(0.92f)
            .testTag("coach-visual-card"),
        shape = RoundedCornerShape(16.dp),
        color = FolioColors.Surface.copy(alpha = 0.97f),
        border = BorderStroke(1.dp, ChromeLine),
        shadowElevation = 6.dp,
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CoachFormulaText(
                    diagram.title.ifBlank { "画图演示" },
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = FolioColors.Ink,
                    modifier = Modifier.weight(1f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                SlimLink("收起", tag = "coach-visual-dismiss-btn", color = FolioColors.Muted, click = onDismiss)
            }
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = FolioColors.Page,
                border = BorderStroke(1.dp, ChromeLine),
                modifier = Modifier.fillMaxWidth(),
            ) {
                val rendered = bmp
                if (rendered != null) {
                    Image(
                        bitmap = rendered,
                        contentDescription = diagram.title.ifBlank { "演示图示" },
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 120.dp, max = 230.dp)
                            .padding(6.dp)
                            .testTag("coach-visual-bitmap"),
                    )
                } else {
                    Box(Modifier.fillMaxWidth().height(120.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                    }
                }
            }
            if (diagram.caption.isNotBlank()) {
                CoachFormulaText(diagram.caption, fontSize = 12.sp, color = FolioColors.Muted, lineHeight = 18.sp)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                Button(
                    onClick = onInsertToPage,
                    enabled = bmp != null && !inserting,
                    colors = ButtonDefaults.buttonColors(containerColor = FolioColors.SageStrong, contentColor = FolioColors.OnAccent),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    modifier = Modifier.height(34.dp).testTag("coach-insert-diagram-btn"),
                ) {
                    Text(if (inserting) "插入中…" else "插入页面", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
private fun CoachHintFallbackSheet(
    action: InkAction,
    overlay: CanvasHintOverlay,
    currentLevel: Int,
    maxLevel: Int,
    onNextLevel: () -> Unit,
    onDismiss: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .widthIn(min = 240.dp, max = 380.dp)
            .testTag("coach-hint-fallback-sheet"),
        shape = RoundedCornerShape(14.dp),
        color = FolioColors.Surface.copy(alpha = 0.96f),
        border = BorderStroke(1.dp, FolioColors.SageText.copy(alpha = 0.45f)),
        shadowElevation = 5.dp,
    ) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (action == InkAction.NEXT_STEP) "下一步引导 ($currentLevel/$maxLevel)" else "分步提示 ($currentLevel/$maxLevel)",
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = FolioColors.SageText,
                    modifier = Modifier.weight(1f),
                )
                SlimLink("收起", color = FolioColors.Muted, click = onDismiss)
            }
            for (lv in 1..currentLevel) {
                val hintLine = overlay.hintAt(lv)
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = if (lv == currentLevel) FolioColors.AccentSoft else FolioColors.SurfaceRaised,
                    modifier = Modifier.fillMaxWidth().testTag("coach-hint-level-$lv"),
                ) {
                    CoachFormulaText(
                        "$lv. $hintLine",
                        fontSize = 12.sp,
                        color = FolioColors.Ink,
                        lineHeight = 19.sp,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                    )
                }
            }
            if (currentLevel < maxLevel) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(
                        onClick = onNextLevel,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                        modifier = Modifier.height(30.dp).testTag("coach-sheet-next-level"),
                    ) {
                        Text("+再提示 ${currentLevel + 1}/$maxLevel（不耗次数）", fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, color = FolioColors.SageText)
                    }
                }
            }
        }
    }
}

@Composable
private fun SlimCoachStrip(
    testTag: String,
    containerColor: Color = FolioColors.Surface.copy(alpha = 0.94f),
    borderColor: Color = ChromeLine,
    content: @Composable RowScope.() -> Unit,
) {
    Surface(
        modifier = Modifier.testTag(testTag),
        shape = RoundedCornerShape(99.dp),
        color = containerColor,
        border = BorderStroke(1.dp, borderColor),
        shadowElevation = 2.dp,
    ) {
        Row(
            Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            content = content,
        )
    }
}

@Composable
private fun SlimLink(
    label: String,
    tag: String = "",
    color: Color = FolioColors.SageText,
    enabled: Boolean = true,
    click: () -> Unit,
) {
    Text(
        label,
        fontSize = 11.5.sp,
        fontWeight = FontWeight.SemiBold,
        color = if (enabled) color else FolioColors.Disabled,
        maxLines = 1,
        modifier = Modifier
            .let { if (tag.isNotEmpty()) it.testTag(tag) else it }
            .clickable(enabled = enabled, onClick = click)
            .padding(horizontal = 3.dp, vertical = 1.dp),
    )
}

/**
 * Explicit 1:1 faithful region preview confirmation dialog shown before any remote vision request.
 * Displays the exact rendered paper crop (replacing the legacy strip-numbered preview).
 */
@Composable
internal fun InkCoachPreviewDialog(
    coach: InkCoachState,
    view: InkCanvasView?,
    onConfirm: (InkPreview) -> Unit,
) {
    val item = coach.preview ?: return
    val regionBmp by produceState<ImageBitmap?>(null, item) {
        value = withContext(Dispatchers.Default) { decodeDataImage(item.regionJpeg) }
    }
    val modeTitle = coachActionTitle(item.request.action)
    AlertDialog(
        onDismissRequest = { coach.dismissPreview() },
        modifier = Modifier.semantics { testTagsAsResourceId = true },
        containerColor = FolioColors.Surface,
        titleContentColor = FolioColors.Ink,
        textContentColor = FolioColors.Ink,
        shape = RoundedCornerShape(18.dp),
        title = {
            Text(
                "确认发送 · $modeTitle",
                fontSize = 15.5.sp,
                fontWeight = FontWeight.SemiBold,
            )
        },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    "本次消耗 1 次看图（已用 ${coach.budget.used}/${coach.budget.limit}）。下方为即将发送的 1:1 页面原图区域，请确认完整清晰。",
                    fontSize = 12.sp,
                    color = FolioColors.Muted,
                )
                if (!item.stemText.isNullOrBlank()) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = FolioColors.Background,
                        border = BorderStroke(1.dp, ChromeLine),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            "补充题目上下文：${item.stemText}",
                            fontSize = 12.sp,
                            color = FolioColors.Ink,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(9.dp),
                        )
                    }
                }
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = FolioColors.Page,
                    border = BorderStroke(1.dp, ChromeLine),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    val bmp = regionBmp
                    if (bmp != null) {
                        Image(
                            bitmap = bmp,
                            contentDescription = "1:1 页面区域预览",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 96.dp, max = 280.dp)
                                .padding(6.dp)
                                .testTag("coach-preview-image"),
                        )
                    } else {
                        Box(Modifier.fillMaxWidth().height(96.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                        }
                    }
                }
                if (item.hasRuler) {
                    Text(
                        "外框附带 0–10 定位标尺，用于将提示与红框精准映射回页面原位。",
                        fontSize = 11.sp,
                        color = FolioColors.Muted,
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(item) },
                enabled = regionBmp != null,
                colors = ButtonDefaults.buttonColors(containerColor = FolioColors.Ink, contentColor = FolioColors.Surface),
                modifier = Modifier.testTag("coach-confirm-send"),
            ) { Text("确认发送") }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(
                    onClick = {
                        val action = item.request.action
                        coach.dismissPreview()
                        view?.flushInput()
                        coach.pendingAction = action
                        coach.selecting = CoachSelectKind.REGION
                    },
                    modifier = Modifier.testTag("coach-preview-rebox"),
                ) { Text("重框区域", color = FolioColors.Selection) }
                TextButton(
                    onClick = { coach.dismissPreview() },
                    modifier = Modifier.testTag("coach-preview-cancel"),
                ) { Text("取消", color = FolioColors.Muted) }
            }
        },
    )
}

/** Optional dialog to attach or edit supplemental text context (never required for 1:1 region mode). */
@Composable
internal fun InkCoachSetupDialog(
    coach: InkCoachState,
    page: NotebookPage,
    view: InkCanvasView?,
    overlayOrigin: Offset,
    scope: CoroutineScope,
) {
    if (!coach.setupDialog) return
    var draft by remember(coach.setupDialog) { mutableStateOf(coach.stemText) }
    val pageText = remember(page.texts) {
        page.texts.map { it.text.trim() }.filter { it.isNotBlank() }.joinToString("\n").take(600)
    }
    AlertDialog(
        onDismissRequest = { coach.setupDialog = false; coach.pendingAction = null },
        modifier = Modifier.semantics { testTagsAsResourceId = true },
        containerColor = FolioColors.Surface,
        titleContentColor = FolioColors.Ink,
        textContentColor = FolioColors.Ink,
        shape = RoundedCornerShape(18.dp),
        title = { Text("补充题目文字（可选）", fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("默认直接 1:1 发送框选区域即可；若题干在别处，可在此补充文字上下文。", fontSize = 12.sp, color = FolioColors.Muted)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            coach.setupDialog = false
                            view?.flushInput()
                            coach.selecting = CoachSelectKind.REGION
                        },
                        modifier = Modifier.weight(1f).testTag("coach-crop-region-btn"),
                    ) { Text("框选区域", fontSize = 12.sp) }
                    if (pageText.isNotBlank()) {
                        OutlinedButton(
                            onClick = { draft = pageText },
                            modifier = Modifier.weight(1f).testTag("coach-use-page-text-btn"),
                        ) { Text("用本页文字", fontSize = 12.sp) }
                    }
                }
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it.take(6000) },
                    label = { Text("补充文字（留空则清除）") },
                    minLines = 2,
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth().testTag("coach-stem-input"),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    coach.setTextStem(draft)
                    coach.setupDialog = false
                    val next = coach.pendingAction
                    coach.pendingAction = null
                    if (next != null) coach.trigger(next, page, view, overlayOrigin, scope)
                },
                colors = ButtonDefaults.buttonColors(containerColor = FolioColors.Ink, contentColor = FolioColors.Surface),
                modifier = Modifier.testTag("coach-stem-confirm"),
            ) { Text("确定") }
        },
        dismissButton = {
            TextButton(onClick = { coach.setupDialog = false; coach.pendingAction = null }) {
                Text("取消", color = FolioColors.Muted)
            }
        },
    )
}

/** Local rectangle selector for boxing a 1:1 question or question+writing region on the page. */
@Composable
internal fun InkCoachSelectionOverlay(
    coach: InkCoachState,
    page: NotebookPage,
    view: InkCanvasView?,
    overlayOrigin: Offset,
    scope: CoroutineScope,
) {
    val kind = coach.selecting ?: return
    val ctx = LocalContext.current
    var origin by remember { mutableStateOf(overlayOrigin) }
    var extent by remember { mutableStateOf(Offset.Zero) }
    var start by remember(kind) { mutableStateOf<Offset?>(null) }
    var end by remember(kind) { mutableStateOf<Offset?>(null) }

    fun finishSelection(a: Offset, b: Offset) {
        if (view == null || view.width <= 0 || view.height <= 0) return
        val rect = InkRect(
            min(a.x, b.x), min(a.y, b.y),
            max(a.x, b.x).coerceAtLeast(min(a.x, b.x) + 1f),
            max(a.y, b.y).coerceAtLeast(min(a.y, b.y) + 1f),
        )
        if (min(rect.width, rect.height) < 24f) {
            Toast.makeText(ctx, "请框选更大的区域", Toast.LENGTH_SHORT).show()
            start = null; end = null
            return
        }
        val xy = IntArray(2)
        view.getLocationInWindow(xy)
        val left = xy[0] - origin.x
        val top = xy[1] - origin.y
        val vp = view.inkViewport(left, top)
        val doc = vp.document(rect)
        // Subtle breathing margin (~1% of page) so edge characters (e.g. question number / subscripts) are never clipped.
        val pad = 0.01f
        val padded = InkRect(doc.left - pad, doc.top - pad, doc.right + pad, doc.bottom + pad)
        val clamped = if (view.infiniteCanvas) padded else {
            val l = padded.left.coerceIn(0f, 0.98f)
            val t = padded.top.coerceIn(0f, 0.98f)
            InkRect(l, t, padded.right.coerceIn(l + 0.02f, 1f), padded.bottom.coerceIn(t + 0.02f, 1f))
        }
        coach.setArea(clamped)
        coach.selecting = null
        val next = coach.pendingAction
        coach.pendingAction = null
        if (next != null) coach.trigger(next, page, view, origin, scope)
    }

    val outline = FolioColors.Selection
    Box(
        Modifier
            .fillMaxSize()
            .onGloballyPositioned {
                origin = it.positionInWindow()
                extent = Offset(it.size.width.toFloat(), it.size.height.toFloat())
            }
            .background(outline.copy(alpha = 0.06f))
            .testTag("ink-coach-selection-overlay"),
    ) {
        Canvas(
            Modifier
                .fillMaxSize()
                .pointerInput(kind, extent) {
                    detectDragGestures(
                        onDragStart = { start = it; end = it },
                        onDragCancel = { start = null; end = null },
                        onDragEnd = {
                            val a = start; val b = end
                            if (a != null && b != null) finishSelection(a, b)
                        },
                    ) { change, _ ->
                        change.consume()
                        end = Offset(change.position.x.coerceIn(0f, extent.x), change.position.y.coerceIn(0f, extent.y))
                    }
                },
        ) {
            val a = start; val b = end
            if (a != null && b != null) {
                val l = min(a.x, b.x); val t = min(a.y, b.y)
                val w = abs(b.x - a.x); val h = abs(b.y - a.y)
                drawRect(outline.copy(alpha = 0.12f), topLeft = Offset(l, t), size = Size(w, h))
                drawRect(outline, topLeft = Offset(l, t), size = Size(w, h), style = Stroke(2.dp.toPx()))
            }
        }
        Surface(
            Modifier.align(Alignment.TopCenter).padding(10.dp),
            shape = RoundedCornerShape(22.dp),
            color = FolioColors.Surface,
            border = BorderStroke(1.dp, ChromeLine),
            shadowElevation = 4.dp,
        ) {
            Row(
                Modifier.padding(horizontal = 10.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text("${kind.label} · 拖动框选", fontSize = 12.sp, color = FolioColors.Ink)
                TextButton(
                    onClick = {
                        coach.setArea(null)
                        coach.selecting = null
                        val next = coach.pendingAction
                        coach.pendingAction = null
                        if (next != null) coach.trigger(next, page, view, origin, scope)
                    },
                    modifier = Modifier.testTag("coach-select-visible-btn"),
                ) { Text("用可见纸面", fontSize = 12.sp) }
                TextButton(
                    onClick = { coach.selecting = null; coach.pendingAction = null },
                    modifier = Modifier.testTag("coach-select-cancel-btn"),
                ) { Text("取消", fontSize = 12.sp, color = FolioColors.Muted) }
            }
        }
    }
}
