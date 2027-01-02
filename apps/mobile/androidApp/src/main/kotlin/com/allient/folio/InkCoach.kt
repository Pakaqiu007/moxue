package com.allient.folio

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Color as AndroidColor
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
import java.io.File
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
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
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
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

internal enum class CoachBudgetMode(
    val key: String,
    val label: String,
    val shortLabel: String,
    val limit: Int?,
    val detail: String,
) {
    DeepPractice("deep-practice", "不限次数", "不限", null, "手动触发，不设上限"),
    ManualLite("manual-lite", "最多 6 次", "6次", 6, "本场最多请求 6 次"),
    StepCoach("step-coach", "最多 12 次", "12次", 12, "本场最多请求 12 次"),
    OfflineOnly("offline-only", "仅离线转写", "仅转写", 0, "不发图片，仅本机转写");

    companion object {
        const val PREF_KEY = "inkCoachBudgetMode"
        fun of(key: String?) = entries.firstOrNull { it.key == key } ?: DeepPractice
    }
}

private const val RANGE_CHANGED = "画面已变化，请重新确定发送范围"
private const val RANGE_UNAVAILABLE = "当前纸面不可用，请重新确定范围"

internal sealed interface AreaResolution {
    data class Ready(val area: InkRect) : AreaResolution
    data class Offscreen(val boxed: InkRect, val visible: InkRect) : AreaResolution
    data object Unavailable : AreaResolution
}

internal data class OffscreenAreaPrompt(
    val action: InkAction?,
    val boxed: InkRect,
    val visible: InkRect,
    val isOffline: Boolean = false,
)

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
    val checked: Boolean = false,
    val assisted: Boolean = false,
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
        // Clip the parameter interval on each axis. Sampling can miss narrow glyphs.
        if (max(ax, bx) < left || min(ax, bx) > right || max(ay, by) < top || min(ay, by) > bottom) return false
        if (ax == bx || ay == by) return true
        val x0 = (left - ax) / (bx - ax)
        val x1 = (right - ax) / (bx - ax)
        val y0 = (top - ay) / (by - ay)
        val y1 = (bottom - ay) / (by - ay)
        return max(min(x0, x1), min(y0, y1)) <= min(max(x0, x1), max(y0, y1))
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
    val drawArrow: Boolean = true,
)

internal data class PaperLayoutResult(
    val placed: List<PlacedPaperNote>,
    val overflowSteps: List<Int>,
)

/**
 * Occupancy-aware scored whitespace placer for direct-on-canvas hint & correction cards.
 * Scores candidates across right/left/below/above by distance, alignment, margin ergonomics,
 * and clearance from visible ink, text boxes, blocks, cached PDF ink, chrome bars, and placed notes.
 */
internal fun layoutPaperAnnotations(
    specs: List<PaperAnnotationSpec>,
    allVisibleSteps: List<ScreenRect>,
    textObstacles: List<ScreenRect>,
    reservedChrome: List<ScreenRect>,
    visiblePane: ScreenRect,
    gap: Float,
    inkClearance: Float,
    extraObstacles: List<ScreenRect> = emptyList(),
    preferMargins: Boolean = false,
    maxMarginSweep: Float = 440f,
    requireText: Boolean = false,
): PaperLayoutResult {
    if (specs.isEmpty() || visiblePane.width < 24f || visiblePane.height < 24f) {
        return PaperLayoutResult(emptyList(), specs.map { it.step })
    }
    val expandedInk = allVisibleSteps.map { it.expand(inkClearance) }
    val expandedTexts = textObstacles.map { it.expand(inkClearance * 0.7f) }
    val placed = mutableListOf<PlacedPaperNote>()
    val overflow = mutableListOf<Int>()
    val reservedPointers = mutableListOf<ScreenRect>()

    for (spec in specs.sortedBy { it.priority }) {
        val full = spec.fullStepRect
        val sub = spec.targetSubRect
        if (!full.intersects(visiblePane) && !requireText) continue

        val otherInk = expandedInk.filterIndexed { i, _ ->
            !allVisibleSteps[i].intersects(full)
        }

        data class Candidate(
            val rect: ScreenRect,
            val from: Offset,
            val to: Offset,
            val side: String,
            val sideOrder: Int,
        )

        fun buildCandidates(w: Float, h: Float, g: Float, maxSweep: Float): List<Candidate> {
            if (w <= 0f || h <= 0f || w > visiblePane.width || h > visiblePane.height) return emptyList()
            val insetX = min(8f, w * 0.5f)
            val insetY = min(8f, h * 0.5f)
            val out = mutableListOf<Candidate>()
            val minY = visiblePane.top
            val maxY = (visiblePane.bottom - h).coerceAtLeast(minY)
            val minX = visiblePane.left
            val maxX = (visiblePane.right - w).coerceAtLeast(minX)

            // 1. Immediate adjacent right/left candidates (closest whitespace on the same row, plus top/bottom
            // alignment for tall targets like multi-line merged consequence brackets near the bottom chrome).
            val rightTops = buildList {
                for (dy in listOf(0f, 0.14f * h, -0.14f * h, 0.28f * h, -0.28f * h, 0.45f * h, -0.45f * h, 0.65f * h, -0.65f * h, 0.85f * h, -0.85f * h)) {
                    add((sub.centerY - h * 0.5f + dy).coerceIn(minY, maxY))
                }
                if (full.height > h * 1.15f) {
                    val span = (full.bottom - h) - full.top
                    for (k in 0..4) {
                        add((full.top + span * k / 4f).coerceIn(minY, maxY))
                    }
                }
            }.distinctBy { it.roundToInt() }
            for (top in rightTops) {
                val x = full.right + g
                val anchorY = (top + h * 0.5f).coerceIn(full.top, full.bottom)
                val targetAnchor = Offset(
                    if (spec.span == InkSpan.RIGHT || spec.span == InkSpan.WHOLE) sub.right + inkClearance * 0.35f
                    else full.right + inkClearance * 0.35f,
                    anchorY,
                )
                out += Candidate(
                    ScreenRect(x, top, x + w, top + h),
                    Offset(x - 3f, anchorY.coerceIn(top + insetY, max(top + insetY, top + h - insetY))),
                    targetAnchor,
                    "right",
                    0,
                )
            }
            for (top in rightTops) {
                val x = full.left - g - w
                val anchorY = (top + h * 0.5f).coerceIn(full.top, full.bottom)
                val targetAnchor = Offset(
                    if (spec.span == InkSpan.LEFT || spec.span == InkSpan.WHOLE) sub.left - inkClearance * 0.35f
                    else full.left - inkClearance * 0.35f,
                    anchorY,
                )
                out += Candidate(
                    ScreenRect(x, top, x + w, top + h),
                    Offset(x + w + 3f, anchorY.coerceIn(top + insetY, max(top + insetY, top + h - insetY))),
                    targetAnchor,
                    "left",
                    1,
                )
            }

            // 2. Bounded outward sweep into side margins when preferMargins is enabled (capped by maxSweep so
            // badges never float across the entire page to the far edge!).
            if (preferMargins && maxSweep > 4f) {
                val offsetY = min(h * 0.5f, 44f)
                val startY = (sub.centerY - offsetY).coerceIn(minY, maxY)
                for (side in listOf("right", "left")) {
                    val right = side == "right"
                    val base = if (right) full.right + g else full.left - g - w
                    val limit = if (right) min(maxX, base + maxSweep) else max(minX, base - maxSweep)
                    val free = if (right) limit - base else base - limit
                    if (free < 1f) continue
                    val anchorX = if (right) full.right + inkClearance * 0.35f else full.left - inkClearance * 0.35f
                    val steps = 10
                    for (i in 0..steps) {
                        val x = base + (limit - base) * i / steps.toFloat()
                        val fromX = if (right) x - 3f else x + w + 3f
                        val shifts = if (h <= 112f) listOf(0f, 12f, -12f, 24f, -24f) else listOf(0f, 16f, -16f)
                        for (shift in shifts) {
                            val top = (startY + shift).coerceIn(minY, maxY)
                            out += Candidate(
                                ScreenRect(x, top, x + w, top + h),
                                Offset(fromX, sub.centerY.coerceIn(top + insetY, max(top + insetY, top + h - insetY))),
                                Offset(anchorX, sub.centerY),
                                side,
                                if (right) 0 else 1,
                            )
                        }
                        if (free < 2f) break
                    }
                }
            }

            // 3. Below / above fallback candidates
            val xAligns = listOf(
                (sub.centerX - w * 0.5f).coerceIn(minX, maxX),
                sub.left.coerceIn(minX, maxX),
                (sub.right - w).coerceIn(minX, maxX),
            ).distinctBy { it.roundToInt() }
            for (x in xAligns) {
                val y = full.bottom + g
                val ax = (x + w * 0.38f).coerceIn(x + insetX, max(x + insetX, x + w - insetX))
                out += Candidate(
                    ScreenRect(x, y, x + w, y + h),
                    Offset(ax, y - 3f),
                    Offset(sub.centerX.coerceIn(visiblePane.left, visiblePane.right), sub.bottom + inkClearance * 0.45f),
                    "below",
                    2,
                )
            }
            for (x in xAligns) {
                val y = full.top - g - h
                val ax = (x + w * 0.38f).coerceIn(x + insetX, max(x + insetX, x + w - insetX))
                out += Candidate(
                    ScreenRect(x, y, x + w, y + h),
                    Offset(ax, y + h + 3f),
                    Offset(sub.centerX.coerceIn(visiblePane.left, visiblePane.right), sub.top - inkClearance * 0.45f),
                    "above",
                    3,
                )
            }
            return out
        }

        fun leaderCrossesObstacle(cand: Candidate): Boolean {
            if (otherInk.any { it.intersectsSegment(cand.from.x, cand.from.y, cand.to.x, cand.to.y) }) return true
            if (preferMargins && extraObstacles.any {
                    (requireText || !it.intersects(full)) &&
                        it.intersectsSegment(cand.from.x, cand.from.y, cand.to.x, cand.to.y)
                }
            ) return true
            if (requireText && expandedTexts.any { it.intersectsSegment(cand.from.x, cand.from.y, cand.to.x, cand.to.y) }) return true
            if (placed.any { it.noteRect.expand(2f).intersectsSegment(cand.from.x, cand.from.y, cand.to.x, cand.to.y) }) return true
            return false
        }

        fun pickBest(candidates: List<Candidate>, requireClearLeader: Boolean, maxLeaderDist: Float): Candidate? {
            var best: Candidate? = null
            var bestScore = Float.POSITIVE_INFINITY
            for (cand in candidates) {
                val r = cand.rect
                if (!r.inside(visiblePane)) continue
                if (expandedInk.any { it.intersects(r) }) continue
                if (extraObstacles.any { it.intersects(r) }) continue
                if (expandedTexts.any { it.intersects(r) }) continue
                if (reservedChrome.any { it.intersects(r) }) continue
                if (placed.any { it.noteRect.expand(6f).intersects(r) }) continue
                if (reservedPointers.any { it.intersects(r) }) continue
                val leaderLen = hypot(cand.to.x - cand.from.x, cand.to.y - cand.from.y)
                if (leaderLen > maxLeaderDist) continue
                if (requireClearLeader && leaderCrossesObstacle(cand)) continue
                val dyAlign = abs(r.centerY - sub.centerY)
                // Prefer tight proximity on right/left same row over far-swept or above/below candidates.
                val score = leaderLen * 1.35f + dyAlign * 0.55f + cand.sideOrder * 26f
                if (score < bestScore) {
                    bestScore = score
                    best = cand
                }
            }
            return best
        }

        val maxFullSweep = min(visiblePane.width * (if (maxMarginSweep > 460f) 0.62f else 0.42f), maxMarginSweep)
        val maxFullLeader = maxFullSweep + gap + 60f
        val near = buildCandidates(spec.fullWidth, spec.fullHeight, gap, maxFullSweep)
        val connected = pickBest(near, requireClearLeader = true, maxLeaderDist = maxFullLeader)
        // A blocked pointer is not a reason to drop an explanation. First try the same
        // row without a leader, then inspect free intervals across the visible sheet.
        val detached = if (requireText && (connected == null ||
            hypot(connected.from.x - connected.to.x, connected.from.y - connected.to.y) > 100f)) {
            val blocked = expandedInk + expandedTexts + extraObstacles + reservedChrome + reservedPointers +
                placed.map { it.noteRect.expand(6f) }
            findPaperWhitespace(sub, spec.fullWidth, spec.fullHeight, visiblePane, blocked, gap)
        } else null
        val fullChosen = if (detached == null) connected else {
            val side = when {
                detached.left >= sub.right -> "right"
                detached.right <= sub.left -> "left"
                detached.top >= sub.bottom -> "below"
                else -> "above"
            }
            Candidate(detached, Offset(detached.centerX, detached.centerY), Offset(sub.centerX, sub.centerY), side, 0)
        }
        if (fullChosen != null) {
            var drawArrow = detached == null
            if (requireText && drawArrow) {
                // The pointer bows away from the straight segment. Keep the entire
                // path free, including when a later consequence occupies the same row.
                val a = fullChosen.from
                val b = fullChosen.to
                val length = hypot(b.x - a.x, b.y - a.y)
                val ownInk = full.expand(inkClearance)
                val route = ScreenRect(min(a.x, b.x), min(a.y, b.y), max(a.x, b.x), max(a.y, b.y))
                    .expand(min(8f, length * .25f) + 1f)
                drawArrow = sub.inside(visiblePane) && route.inside(visiblePane) &&
                    reservedChrome.none { it.intersects(route) } && reservedPointers.none { it.intersects(route) } &&
                    placed.none { it.noteRect.intersects(route) } && otherInk.none { it.intersects(route) } &&
                    extraObstacles.none { it.intersects(route) && !it.inside(ownInk) } &&
                    expandedTexts.none { it.intersects(route) && !it.inside(ownInk) }
                if (drawArrow) reservedPointers += route
            }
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
                drawArrow = drawArrow,
            )
            continue
        }

        // Compact fallback: NEVER float far away across the page and NEVER shoot an arrow through other notes/ink!
        // First try compact with a clean short unobstructed leader; if unavailable, allow an immediately adjacent
        // compact badge (<= 28px gap) with NO arrow at all (drawArrow = false).
        var compactDrawArrow = true
        val compactChosen = if (spec.allowCompact && !requireText) {
            val compactGap = max(inkClearance + 1.5f, gap * 0.5f)
            val compactCands = buildCandidates(spec.compactWidth, spec.compactHeight, compactGap, maxSweep = 110f)
            pickBest(compactCands, requireClearLeader = true, maxLeaderDist = 135f)
                ?: pickBest(compactCands, requireClearLeader = false, maxLeaderDist = max(28f, compactGap + 14f))?.also {
                    compactDrawArrow = false
                }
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
                drawArrow = compactDrawArrow,
            )
        } else {
            overflow += spec.step
        }
    }
    return PaperLayoutResult(placed, overflow)
}

/** Find the nearest unobstructed note position. The nearest free rectangle either sits
 * level with the anchor or touches an obstacle or viewport boundary. Sweep these edges,
 * merging the blocked x intervals for each candidate row. No per-frame work. */
internal fun findPaperWhitespace(
    target: ScreenRect, width: Float, height: Float, pane: ScreenRect,
    obstacles: List<ScreenRect>, gap: Float,
): ScreenRect? {
    if (width <= 0f || height <= 0f || width > pane.width || height > pane.height) return null
    val minY = pane.top
    val maxY = (pane.bottom - height).coerceAtLeast(minY)
    val midY = (target.centerY - height / 2f).coerceIn(minY, maxY)
    val blocks = obstacles.filter { it.intersects(pane) }.sortedBy { it.left }
    val rows = linkedSetOf(midY, minY, maxY)
    for (b in blocks) {
        if (b.bottom in minY..maxY) rows += b.bottom
        if (b.top - height in minY..maxY) rows += b.top - height
    }
    var best: ScreenRect? = null
    var score = Float.POSITIVE_INFINITY
    for (y in rows.sortedBy { abs(it - midY) }) {
        val dy = abs(y + height / 2f - target.centerY)
        if (dy > score) break
        fun consider(start: Float, end: Float) {
            if (end - start < width) return
            val maxX = (end - width).coerceAtLeast(start)
            val x = when {
                start >= target.right -> (target.right + gap).coerceIn(start, maxX)
                end <= target.left -> (target.left - gap - width).coerceIn(start, maxX)
                else -> (target.centerX - width / 2f).coerceIn(start, maxX)
            }
            val dx = max(0f, max(target.left - x - width, x - target.right))
            // With a large horizontal gap hypot alone effectively ignores row drift.
            val cost = hypot(dx, dy) + dy + if (x >= target.right) 0f else 16f
            if (cost < score) {
                score = cost
                best = ScreenRect(x, y, x + width, y + height)
            }
        }
        var left = pane.left
        for (b in blocks) {
            if (b.bottom <= y || b.top >= y + height) continue
            consider(left, b.left)
            left = max(left, b.right)
            if (pane.right - left < width) break
        }
        consider(left, pane.right)
    }
    return best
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
    var hintCardExpanded by mutableStateOf(false)
    var hintStyle by mutableStateOf(CoachHintStyle.fromKey(
        preferences.getString(CoachHintStyle.PREFERENCE, null)))
        private set

    /** Unified with [hintStyle]: paper mode uses clean inline annotations; card mode opens draggable cards. */
    val lightCorrections: Boolean get() = hintStyle == CoachHintStyle.SKYDIVE

    fun chooseHintStyle(value: CoachHintStyle) {
        if (hintStyle != value) {
            cardCustomPosFrac = null
            hintStyle = value
            preferences.edit()
                .putString(CoachHintStyle.PREFERENCE, value.key)
                .putBoolean("coachInlineCorrections", value == CoachHintStyle.SKYDIVE)
                .apply()
        }
        val active = report?.takeIf { it.version.question == currentVersion().question }
        if (value == CoachHintStyle.PICTURE) {
            hintSideSheetDismissed = false
            if (active?.action in setOf(InkAction.HINT, InkAction.NEXT_STEP)) hintCardExpanded = true
            if (active?.action == InkAction.CHECK) detailDialogOpen = true
        } else {
            hintCardExpanded = false
            hintSideSheetDismissed = false
            detailDialogOpen = false
        }
    }
    var insertingDiagram by mutableStateOf(false)
    var insertingSolutionImage by mutableStateOf(false)
    var reportStale by mutableStateOf(false)
        private set
    var offscreenPrompt by mutableStateOf<OffscreenAreaPrompt?>(null)
    var selectedCheckStep by mutableStateOf<Int?>(null)
    var confirmBeforeSend by mutableStateOf(
        InkCoachHooks.requirePreviewConfirm || preferences.getBoolean("coachConfirmBeforeSend", false)
    )
    fun togglePreview() {
        confirmBeforeSend = !confirmBeforeSend
        preferences.edit().putBoolean("coachConfirmBeforeSend", confirmBeforeSend).apply()
    }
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
    /** User-dragged floating card position as normalized [0..1] fraction in viewport (null = auto side-dock). */
    var cardCustomPosFrac by mutableStateOf<Offset?>(null)
    /** Remembered vertical scroll offset (px) per action so collapse -> reopen keeps exact reading spot. */
    val cardScrollPx = mutableStateMapOf<InkAction, Int>()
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
    var lastExactSelection = false
        private set
    var rangeNotice by mutableStateOf<String?>(null)
        private set
    val canRefreshRange get() = status == RANGE_CHANGED || status == RANGE_UNAVAILABLE
    private var aidQuestion=""
    private var aidStage=""
    private var aidedPractice=""
    fun practiceHelped(id:String) = aidedPractice==id
    private fun currentAid()=if(aidQuestion==questionId)aidStage else ""
    private var checkedRegion: Pair<InkVersion, String>? = null
    private var runningJob by mutableStateOf<Job?>(null)
    private var lastScan: CoachScan? = null
    var scanNotice by mutableStateOf<String?>(null)
        private set
    val scanning get() = runningJob?.isActive == true || budget.busy || preview != null
    var retryScan by mutableStateOf(false)
        private set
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
        if (error == InkError.BUDGET && budget.limit?.let { budget.used < it } != false) error = null
    }

    fun currentVersion(): InkVersion = InkVersion(
        InkQuestion(
            activeNoteId.ifBlank { "note" },
            activePageId.ifBlank { "page" },
            questionId,
        ),
        revision,
    )

    fun hintLevelFor(version: InkVersion, action: InkAction, step: Int, maxLevel: Int = MAX_GUIDANCE): Int =
        (hintLevels[HintProgressKey(version, action, step)] ?: 1).coerceIn(1, maxLevel.coerceAtLeast(1))

    fun advanceHintLevel(version: InkVersion, action: InkAction, step: Int, maxLevel: Int) {
        val cap = maxLevel.coerceAtLeast(1)
        val key = HintProgressKey(version, action, step)
        val cur = (hintLevels[key] ?: 1).coerceIn(1, cap)
        if (cur < cap) hintLevels[key] = cur + 1
    }

    fun hasStem(): Boolean = stemText.isNotBlank()

    fun currentRegionStem() =
        InkStem.Region(contextText = stemText.trim().take(6000).takeIf { !stemAutoBound && it.isNotBlank() })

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
        if (report?.action == InkAction.CHECK) tutor.forgetCheck(currentVersion().question)
        runningJob?.cancel()
        runningJob = null
        painter.clear()
        lastScan = null
        retryScan = false
        scanNotice = null
        checkedRegion = null
        hintLevels.clear()
        report = null
        reportStale = false
        offscreenPrompt = null
        needsReview = null
        offlineResult = null
        preview = null
        error = null
        status = null
        focusedStep = null
        selectedCheckStep = null
        detailDialogOpen = false
        reviewPreviewDialogOpen = false
        offlineDialogOpen = false
        solveCardDismissed = false
        visualCardDismissed = false
        hintSideSheetDismissed = false
        hintCardExpanded = false
        cardCustomPosFrac = null
        cardScrollPx.clear()
        syncBudget()
    }

    /**
     * Called when the user writes/erases/undoes/pastes on the current page.
     * Preserves the user's boxed document region [answerArea], bumps revision & invalidates
     * pending previews/requests/archive eligibility/old green checkmarks so the NEXT AI call
     * reads fresh ink from the same boxed question, while keeping hints/solutions visible.
     */
    fun onCanvasEdited() {
        scanNotice = null
        retryScan = false
        checkedRegion = null
        runningJob?.cancel()
        runningJob = null
        revision++
        tutor.invalidate(revision)
        requestedArea = null
        if (report != null) {
            reportStale = true
            // Immediately drop any prior VERIFIED green pass result so stale checkmarks never linger after edits.
            if (report?.action == InkAction.CHECK && report?.checkState == InkCheckState.VERIFIED) {
                report = null
                detailDialogOpen = false
                selectedCheckStep = null
            }
        }
        preview = null
        offscreenPrompt = null
        needsReview = null
        offlineResult = null
        error = null
        status = null
        archivedRevision = -1L
        syncBudget()
    }

    /** Handles a single-finger tap on a paper annotation or its source mark (never stylus). */
    fun onPaperAnnotationTap(step: Int): Boolean {
        val current = currentVersion()
        val active = report?.takeIf { it.version.question == current.question } ?: return false
        if (step == SkydiveCoachPainter.ADVANCE_HINT) {
            if (hintStyle != CoachHintStyle.PICTURE || active.action !in setOf(InkAction.HINT, InkAction.NEXT_STEP)) return false
            val overlay = active.overlays.firstOrNull() ?: return false
            if (hintLevelFor(active.version, active.action, overlay.box.step, overlay.hintCount) >= overlay.hintCount) return false
            advanceHintLevel(active.version, active.action, overlay.box.step, overlay.hintCount)
            return true
        }
        return when (active.action) {
            InkAction.CHECK -> {
                selectedCheckStep = step
                focusedStep = step
                detailDialogOpen = true
                true
            }
            InkAction.HINT, InkAction.NEXT_STEP -> {
                focusedStep = step
                hintCardExpanded = true
                hintSideSheetDismissed = false
                true
            }
            else -> false
        }
    }

    /** Synchronously invalidates active requests, previews, needs-review cards, and canvas overlays. */
    fun invalidate(clearReminder: Boolean = false) {
        runningJob?.cancel()
        runningJob = null
        painter.clear()
        lastScan = null
        retryScan = false
        scanNotice = null
        checkedRegion = null
        revision++
        tutor.invalidate(revision)
        requestedArea = null
        hintLevels.clear()
        sheetSteps = emptyList()
        preview = null
        report = null
        reportStale = false
        offscreenPrompt = null
        needsReview = null
        offlineResult = null
        error = null
        status = null
        focusedStep = null
        selectedCheckStep = null
        detailDialogOpen = false
        reviewPreviewDialogOpen = false
        offlineDialogOpen = false
        solveCardDismissed = false
        visualCardDismissed = false
        hintSideSheetDismissed = false
        hintCardExpanded = false
        cardCustomPosFrac = null
        cardScrollPx.clear()
        archivedRevision = -1L
        archivedCardId = null
        if (clearReminder && stemAutoBound) {
            stemText = ""
            stemLabel = ""
            stemAutoBound = false
        }
        syncBudget()
    }

    // There is at most one inactive pane. Keep only a deliberately open hint,
    // never a pending request, preview, check result or a document's full page.
    private data class PausedHint(
        val side: Boolean, val reading: InkReport, val scan: CoachScan,
        val area: InkRect?, val used: InkRect?, val stem: String, val label: String,
        val autoBound: Boolean, val steps: List<InkStepBox>, val focus: Int?,
        val levels: Map<HintProgressKey, Int>, val scroll: Map<InkAction, Int>,
        val position: Offset?, val edited: Boolean,
    )
    private var pausedHint: PausedHint? = null

    fun forgetOtherPane() { pausedHint = null }

    fun syncTarget(noteId: String, pageId: String, side: Boolean) {
        if (noteId == activeNoteId && pageId == activePageId && side == activeSide) return
        val switching = side != activeSide
        val restore = pausedHint?.takeIf { h ->
            switching && open && !collapsed && h.side == side &&
                h.scan.question.noteId == noteId && h.scan.question.pageId == pageId
        }
        if (switching) {
            val old = report
            val scan = lastScan
            pausedHint = if (open && !collapsed && hintCardExpanded && !hintSideSheetDismissed &&
                currentPractice() == null && old != null && old.action in setOf(InkAction.HINT, InkAction.NEXT_STEP) &&
                scan != null && scan.question == currentVersion().question && old.version.question == scan.question)
                PausedHint(activeSide, old, scan, answerArea, lastUsedArea, stemText, stemLabel, stemAutoBound,
                    sheetSteps, focusedStep, hintLevels.toMap(), cardScrollPx.toMap(), cardCustomPosFrac, reportStale)
            else null
        }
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
        val p = activePractice?.takeIf { it.noteId == noteId && it.pageId == pageId && !side }
        stemAutoBound = false
        if (p != null) {
            questionId = p.questionId
            stemText = p.item.question.trim().take(6000)
            stemLabel = "变式练习 · ${p.topic.take(16)}"
        }
        answerArea = p?.area
        lastUsedArea = answerArea
        invalidate(clearReminder = true)
        if (restore != null && p == null) {
            questionId = restore.scan.question.questionId
            answerArea = restore.area
            lastUsedArea = restore.used
            stemText = restore.stem
            stemLabel = restore.label
            stemAutoBound = restore.autoBound
            lastScan = restore.scan
            report = restore.reading
            lastAction = restore.reading.action
            reportStale = restore.edited
            sheetSteps = restore.steps
            focusedStep = restore.focus
            hintLevels.putAll(restore.levels)
            cardScrollPx.putAll(restore.scroll)
            cardCustomPosFrac = restore.position
            hintCardExpanded = true
        }
    }

    /** Page identity alone is not sufficient. A new problem on the same page must not
     * record the result in a previously opened paper. */
    fun currentPractice(): ActivePractice? = activePractice?.takeIf {
        !activeSide && it.noteId == activeNoteId && it.pageId == activePageId &&
            it.questionId == questionId && it.item.question.trim().take(6000) == stemText
    }

    private fun detachPractice() {
        activePractice = null
        practiceWrittenBack = false
        stemText = ""
        stemLabel = ""
        stemAutoBound = false
        answerArea = null
        lastUsedArea = null
    }

    // Full-page practice templates may be inserted on top of an existing PDF or notes.
    // Preview just this crop even when a normal manual check is configured to send directly.
    fun needsPreview(): Boolean = confirmBeforeSend || currentPractice() != null

    fun setTextStem(raw: String, autoBound: Boolean = false): Boolean {
        val clean = raw.trim().take(6000)
        if (currentPractice() != null) {
            if (clean == stemText) return true
            detachPractice()
        }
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

    fun setArea(rect: InkRect?, practiceAnswer: Boolean = false) {
        val p = currentPractice()
        val next = UUID.randomUUID().toString()
        if (p != null) {
            if (rect != null && practiceAnswer)
                activePractice = p.copy(area = rect, questionId = next)
            else detachPractice()
        }
        if (p == null && (stemAutoBound || answerArea != null || lastUsedArea != null || requestedArea != null)) {
            stemText = ""
            stemLabel = ""
            stemAutoBound = false
        }
        answerArea = rect
        lastUsedArea = rect
        questionId = next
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

    /** Dismisses only the transient error banner without clearing a preserved valid report. */
    fun dismissError() {
        error = null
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

    fun clearArea() = setArea(null)

    // The floating cards can live in the other pane. Only the active paper supplies bounds.
    internal var capturePane: CoachPane? = null

    internal fun frame(view: InkCanvasView): CoachFrame? = capturePane?.takeIf {
        it.view === view && it.side == activeSide && it.page.id == activePageId && view.coachPainter === painter
    }?.frame()

    internal fun resolveAreaStatus(view: InkCanvasView, overlayOrigin: Offset): AreaResolution {
        if (capturePane?.origin != overlayOrigin) return AreaResolution.Unavailable
        return frame(view)?.resolve(answerArea) ?: AreaResolution.Unavailable
    }

    private fun requestVersion(area: InkRect, aspect: Float, preserve: Boolean = false): InkVersion {
        val next = area to aspect
        val previous = requestedArea?.first
        if (previous != null && requestedArea != next) {
            if (!preserve && answerArea == null && previous.clip(area) == null) {
                questionId = UUID.randomUUID().toString()
                invalidate()
            } else if (!preserve && answerArea != null && previous != area) {
                invalidate()
            } else {
                // Viewport zoomed/panned over the same overlapping problem in sweep mode: advance revision
                // so InkTutorSession.bind(snapshot) accepts the updated crop without discarding a valid report.
                revision++
                tutor.invalidate(revision)
            }
        }
        requestedArea = next
        return currentVersion()
    }

    fun continueScan(page: NotebookPage, view: InkCanvasView?, origin: Offset, scope: CoroutineScope) {
        if (scanning || selecting != null || !open || collapsed) return
        val previous = lastScan ?: return
        if (previous.question != currentVersion().question || activePageId != page.id ||
            view == null || view.coachPainter !== painter || !view.isAttachedToWindow) {
            scanNotice = "请回到原题所在页"
            return
        }
        if (budgetMode == CoachBudgetMode.OfflineOnly) {
            scanNotice = "仅离线模式，未发送"
            return
        }
        trigger(InkAction.NEXT_STEP, page, view, origin, scope, continuing = true)
    }

    fun trigger(
        action: InkAction,
        page: NotebookPage,
        view: InkCanvasView?,
        overlayOrigin: Offset,
        scope: CoroutineScope,
        forceSolve: Boolean = false,
        continuing: Boolean = false,
        exactSelection: Boolean = false,
        previewOnly: Boolean = false,
    ) {
        if (runningJob?.isActive == true || archiving || insertingDiagram || insertingSolutionImage) return
        if (view == null || view.width <= 0 || view.height <= 0 || page.id != activePageId) {
            error = InkError.IMAGE
            return
        }
        view.flushInput()
        // A hint can have handwriting immediately below the original box. Expanding
        // it is not by itself a new edit, so do not spend a request on that row.
        if (continuing && !reportStale && report?.version == currentVersion()) {
            scanNotice = "原题附近未见新笔迹 · 未发送"
            return
        }
        val previous = if (continuing) lastScan?.takeIf { it.question == currentVersion().question } ?: return else null
        val shown = if (continuing) {
            val old = report?.takeIf { it.version.question == currentVersion().question } ?: return
            val overlay = old.overlays.firstOrNull()?.takeIf { it.type == InkTip.HINT } ?: return
            (1..hintLevelFor(old.version,old.action,overlay.box.step,overlay.hintCount)).map(overlay::hintAt)
        } else emptyList()
        scanNotice = null
        retryScan = continuing
        open = true
        collapsed = false
        lastAction = action
        offscreenPrompt = null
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
        val frame = frame(view)
        if (frame == null || view.hasPendingEdits) {
            status = RANGE_UNAVAILABLE
            return
        }
        val anchor = previous?.anchor ?: answerArea
        val area = when (val resolved = frame.resolve(anchor)) {
            is AreaResolution.Ready -> resolved.area
            is AreaResolution.Offscreen -> {
                offscreenPrompt = OffscreenAreaPrompt(action = action, boxed = resolved.boxed, visible = resolved.visible, isOffline = false)
                status = null
                error = null
                return
            }
            AreaResolution.Unavailable -> {
                error = InkError.EMPTY
                status = null
                return
            }
        }
        val clipped = anchor != null && area != anchor
        lastExactSelection = exactSelection
        rangeNotice = when {
            clipped -> "原框已保留，本次只发当前可见部分。"
            previewOnly -> "画面已更新，请确认新的发送范围。"
            else -> null
        }
        val follow = answerArea != null && !exactSelection && currentPractice() == null &&
            (continuing || action == InkAction.NEXT_STEP || action == InkAction.CHECK)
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
        val oldArea = requestedArea?.first ?: lastUsedArea
        val initialVersion = if (follow || continuing) currentVersion() else requestVersion(area, shape, clipped || previewOnly)
        val stem = if (currentPractice() == null && (clipped || answerArea == null && oldArea != null && oldArea != area))
            InkStem.Region() else currentRegionStem()
        runningJob?.cancel()
        error = null
        needsReview = null
        offlineResult = null
        preview = null
        // An explicit supplement might be from an earlier question. Show it in full before sending.
        val directSend = !needsPreview() && !exactSelection && !clipped && !previewOnly && stem.contextText == null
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
                val (capture, uncertain) = if (!follow || currentPractice() != null || view.infiniteCanvas) area to false
                else withContext(Dispatchers.Default) {
                    var ambiguous = false
                    val bounds = nextStepArea(snapshotPage, area, shape, appContext.filesDir, frame.visible) { ambiguous = true }
                    bounds to ambiguous
                }
                if (runningJob !== activeJob || initialVersion != currentVersion()) return@launch
                // A changing continuation is still the same question. Never revive an old preview.
                val version = if (follow || continuing) {
                    revision++
                    tutor.invalidate(revision)
                    requestedArea = capture to shape
                    currentVersion()
                } else initialVersion
                val (snapshot, scan) = withContext(Dispatchers.Default) {
                    val local = inkSheet(version, snapshotPage, capture, shape, times)
                    val scan = when {
                        previous != null -> previous.updated(local, shown)
                        action == InkAction.HINT || action == InkAction.NEXT_STEP -> CoachScan(version.question, area, local.strokes)
                        else -> null
                    }
                    local to scan
                }
                if (runningJob !== activeJob || version != currentVersion()) return@launch
                if (continuing && scan == null) {
                    status = null
                    scanNotice = if (uncertain) "笔迹间隔较大，请重框本题" else "原题附近未见新笔迹 · 未发送"
                    return@launch
                }
                if (!tutor.bind(snapshot)) {
                    invalidate()
                    error = InkError.IMAGE
                    return@launch
                }
                sheetSteps = snapshot.steps
                syncBudget()
                val res = tutor.prepare(InkRequest(version, action, stem, forceSolve = forceSolve, scan = scan,
                    canSendRegion = { actual ->
                        checkCoachFrame {
                            actual == capture && actual.clip(frame.visible) == actual && version == currentVersion() &&
                                this@InkCoachState.frame(view) == frame && !view.writing && !view.hasPendingEdits &&
                                view.strokes == snapshotPage.strokes && view.layers == snapshotPage.layers &&
                                view.images == snapshotPage.images && view.texts == snapshotPage.texts &&
                                view.blocks == snapshotPage.blocks
                        }
                    }))
                if (runningJob !== activeJob) return@launch
                if (directSend && !uncertain && res is InkResult.Preview) {
                    syncBudget()
                    val sent = tutor.confirm(res.value)
                    if (runningJob !== activeJob) return@launch
                    applyResult(sent, version, res.value)
                } else {
                    applyResult(res, version, null, scan)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (runningJob === activeJob) {
                    if (report?.version?.question != currentVersion().question) report = null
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
        val pane = capturePane
        val area = requestedArea?.first
        if (pane != null && area != null && item.request.canSendRegion?.invoke(area) == false) {
            // The click confirmed the previous image only. Re-render locally without a second POST.
            trigger(item.request.action, pane.page, pane.view, pane.origin, scope,
                forceSolve = item.request.forceSolve, continuing = retryScan,
                exactSelection = lastExactSelection, previewOnly = true)
            return
        }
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
                    if (report?.version?.question != currentVersion().question) report = null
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
        if (runningJob?.isActive == true || archiving || insertingDiagram || insertingSolutionImage) return
        if (view == null || view.width <= 0 || view.height <= 0 || page.id != activePageId) {
            error = InkError.IMAGE
            return
        }
        view.flushInput()
        retryScan = false
        open = true
        collapsed = false
        offscreenPrompt = null
        val area = when (val resolved = resolveAreaStatus(view, overlayOrigin)) {
            is AreaResolution.Ready -> resolved.area
            is AreaResolution.Offscreen -> {
                offscreenPrompt = OffscreenAreaPrompt(action = null, boxed = resolved.boxed, visible = resolved.visible, isOffline = true)
                status = null
                error = null
                return
            }
            AreaResolution.Unavailable -> {
                error = InkError.EMPTY
                status = null
                return
            }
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
        if (report?.version != version) report = null
        status = "正在本机离线识别…"
        runningJob = scope.launch {
            val activeJob = coroutineContext.job
            try {
                val snapshot = withContext(Dispatchers.Default) {
                    inkSheet(version, snapshotPage, area, shape, times)
                }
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

    private fun applyResult(res: InkResult, version: InkVersion, confirmedPreview: InkPreview?, scan: CoachScan? = confirmedPreview?.request?.scan) {
        if (version != currentVersion()) return
        when (res) {
            is InkResult.Preview -> {
                preview = res.value
                status = null
                error = null
            }
            is InkResult.NeedsReview -> {
                if (res.version != currentVersion()) return
                // Preserve valid previous report on same page/question/revision (and keep SOLVE reference
                // answer for the same question even across normal continued writing); isolate stale CHECK/other-question reports.
                val keepExisting = report != null && (
                    report?.version == currentVersion() ||
                        (report?.action in setOf(InkAction.SOLVE,InkAction.NEXT_STEP,InkAction.HINT) && report?.version?.question == currentVersion().question)
                )
                if (!keepExisting) report = null
                preview = null
                error = null
                status = null
                needsReview = ReviewPromptState(res, confirmedPreview)
                focusedStep = res.step
            }
            is InkResult.Ready -> {
                if (res.report.version != currentVersion()) return
                val continued = scan?.continuing == true
                lastScan = scan
                retryScan = false
                if (report !== res.report) {
                    detailDialogOpen = false
                    hintCardExpanded = continued
                    if (continued) hintLevels.clear()
                    selectedCheckStep = null
                    if (!continued) cardCustomPosFrac = null
                    cardScrollPx.clear()
                }
                lastUsedArea = requestedArea?.first ?: answerArea
                report = res.report
                if(res.report.action in setOf(InkAction.HINT,InkAction.NEXT_STEP,InkAction.SOLVE,InkAction.VISUAL)){
                    aidQuestion=questionId
                    aidStage=if(res.report.action in setOf(InkAction.SOLVE,InkAction.VISUAL))"看过解析" else "中途看提示"
                    currentPractice()?.let { aidedPractice=it.id }
                }
                if (res.report.action == InkAction.CHECK && !res.cached) {
                    checkedRegion = confirmedPreview?.takeIf {
                        it.request.version == res.report.version && it.request.action == InkAction.CHECK &&
                            res.report.canArchive(version)
                    }?.let { version to it.regionJpeg }
                }
                reportStale = false
                offscreenPrompt = null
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
                        hintCardExpanded = continued || hintStyle == CoachHintStyle.PICTURE || res.report.reference.isNotBlank()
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
                        selectedCheckStep = first?.box?.step
                        if (hintStyle == CoachHintStyle.PICTURE) detailDialogOpen = true
                        val checkState = res.report.checkState ?: InkCheckState.INSUFFICIENT
                        status = when {
                            res.cached -> "已复用本轮检查（0 次看图）"
                            res.report.canShowPass(version) -> "AI 已核对所示作答"
                            checkState == InkCheckState.UNANSWERED || checkState == InkCheckState.INSUFFICIENT || checkState == InkCheckState.NEEDS_REVIEW -> null
                            else -> null
                        }
                    }
                }
                if (res.report.incomplete) status = "部分内容仅供参考"
                if (res.report.reference.isNotBlank()) {
                    status=null
                    detailDialogOpen=res.report.action==InkAction.CHECK
                    if(res.report.action==InkAction.NEXT_STEP || res.report.action==InkAction.HINT)hintCardExpanded=true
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
                // Preserve valid previous report on same page/question/revision (and keep SOLVE reference
                // answer for the same question even across normal continued writing); isolate stale CHECK/other-question reports.
                val keepExisting = report != null && (
                    report?.version == currentVersion() ||
                        (report?.action in setOf(InkAction.SOLVE,InkAction.NEXT_STEP,InkAction.HINT) && report?.version?.question == currentVersion().question)
                )
                if (!keepExisting) report = null
                if (res.error != InkError.STALE) error = res.error
                else status = RANGE_CHANGED
            }
        }
        syncBudget()
    }

    // Explicit local collection. Never grade a blank page or weaken InkReport.canArchive.
    fun collectPending(page:NotebookPage,view:InkCanvasView?,origin:Offset,scope:CoroutineScope,onSaved:(String)->Unit) {
        if(view==null || archiving || scanning || page.id!=activePageId)return
        view.flushInput()
        val area=(resolveAreaStatus(view,origin) as? AreaResolution.Ready)?.area
        if(area==null){status="请先让题目完整可见";return}
        val now=currentVersion()
        // Only carry the material that belongs to this exact capture, never stale text after panning.
        // 教下一步 may have extended the submitted image below the still-visible question box.
        val bound=lastUsedArea==area || lastScan?.let { it.question==now.question && it.anchor==area }==true
        val valid=report?.takeIf { bound && it.version==now && !reportStale }
        val hint=valid?.overlays?.firstOrNull { it.type==InkTip.HINT }
        val clue=if(valid!=null && hint!=null){
            val level=hintLevelFor(now,valid.action,hint.box.step,hint.hintCount)
            "已看提示 · "+hint.hintAt(level)
        }else valid?.check?.evidence?.takeIf { it.isNotBlank() } ?: valid?.reference.orEmpty()
        val problem=valid?.stem?.takeIf { it.isNotBlank() } ?: stemText.trim().takeIf { bound && !stemAutoBound }.orEmpty()
        val source=page.copy(strokes=view.strokes.toList())
        val shape=view.pageShape
        val aid=if(bound)currentAid() else ""
        val observation=when{
            valid?.checkState==InkCheckState.UNANSWERED -> "未见作答 · 待核对"
            aid.isNotEmpty() -> "看过提示或解答 · 待核对"
            else -> "主动收藏 · 未判错，待核对"
        }
        archiving=true
        scope.launch {
            try{
                val photo=withContext(Dispatchers.Default) {
                    renderCoachRegionBitmap(source,area,shape,appContext.filesDir,maxEdgePx=1280).forChat(80)
                }
                if(now!=currentVersion())return@launch
                val q=now.question
                val card=jo("question" to problem.ifBlank { "待核对题图 · 请查看背面原图" },
                    "problemType" to valid?.archive?.problemType.orEmpty(),"aid" to aid,"observation" to observation,
                    "tags" to hint?.knowledgeTag.orEmpty().take(150),"answer" to clue.take(6000),"origin" to jo("noteId" to q.noteId,"pageId" to q.pageId,
                        "questionId" to q.questionId,"pageIndex" to -1,
                        "area" to org.json.JSONArray(listOf(area.left,area.top,area.right,area.bottom))),
                    "images" to org.json.JSONArray().put(jo("src" to photo,"back" to true)))
                val id=withContext(coachLearningIO){
                    LearningStore(appContext).use { it.handle(jo("type" to "collect","card" to card)).getString("savedCard") }
                }
                if(now==currentVersion()){
                    archivedCardId=id;archivedRevision=now.revision
                    status="已收藏 · 可补记错因"
                    onSaved(id)
                }
            }catch(e:CancellationException){throw e}
            catch(_:Exception){status="收题失败，请缩小选区后重试"}
            finally{archiving=false}
        }
    }

    fun archiveReport(
        context: Context,
        scope: CoroutineScope,
        onArchived: (String) -> Unit,
    ) {
        val current = report ?: return
        val version = currentVersion()
        if (archiving || needsReview != null || !current.canArchive(version)) return
        val capture = checkedRegion?.takeIf { it.first == version }?.second
        val region = lastUsedArea
        val aid=currentAid()
        archiving = true
        scope.launch {
            try {
                val id = withContext(coachLearningIO) {
                    LearningStore(context.applicationContext).use { store ->
                        store.archiveWithRegion(current, version, capture, region,aid)
                    }
                }
                if (currentVersion() == version) {
                    archivedRevision = version.revision
                    archivedCardId = id
                    status = "已收题 · 已保存错步与订正"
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

internal fun coachErrorDiagCode(error: InkError): String? = when (error) {
    InkError.EMPTY -> "A01"
    InkError.UNCONFIGURED -> "C00"
    InkError.INPUT_LIMIT -> "C01"
    InkError.PROVIDER_CONFIG -> "C02"
    InkError.PROVIDER_BUSY -> "C03"
    InkError.TIMEOUT -> "N01"
    InkError.TRANSPORT -> "N02"
    InkError.NO_REPLY -> "R01"
    InkError.INCOMPLETE -> "R02"
    InkError.REFUSED -> "R03"
    InkError.BAD_ENVELOPE -> "R04"
    InkError.BAD_JSON -> "P01"
    InkError.BAD_STEM -> "P02"
    InkError.STEP_MISMATCH -> "P03"
    InkError.BLOCKED_HINT -> "P04"
    InkError.NO_SPECIFIC_HINT -> "P05"
    InkError.INVALID_RESPONSE -> "P06"
    else -> null
}

internal fun coachErrorText(error: InkError, action: InkAction? = null): String = when (error) {
    InkError.STALE -> ""
    InkError.BUSY -> "上一轮伴学进行中，请稍候"
    InkError.EMPTY -> "当前纸面没有可识别内容，请写下题目或移到有内容的位置"
    InkError.TOO_MANY_STEPS -> "当前区域内容过多，请框选更小范围"
    InkError.BUDGET -> "已达到你设置的本场上限"
    InkError.MISSING_STEM -> "未能读取题目，请重框更清晰的区域或补充文字"
    InkError.IMAGE -> "区域渲染失败，请重框区域"
    InkError.UNCONFIGURED -> "请配置支持图片的视觉模型"
    InkError.TIMEOUT -> "响应超时，请检查网络后重试"
    InkError.TRANSPORT -> "连接失败，请检查网络后重试"
    InkError.INPUT_LIMIT -> "上下文过长，请精简"
    InkError.PROVIDER_CONFIG -> "服务拒绝请求，请核对模型和额度"
    InkError.RATE_LIMIT -> "服务商限流或额度不足，请稍后再试"
    InkError.PROVIDER_BUSY -> "服务繁忙，请稍后再试"
    InkError.NO_REPLY -> "这次没有收到正文，请稍后重试"
    InkError.INCOMPLETE -> "回复中断，尚无正文"
    InkError.REFUSED -> "模型未作答该区域，请核对选区后重试"
    InkError.BAD_ENVELOPE -> "接口格式不符，请检查模型配置"
    InkError.BAD_JSON -> "没有收到可读回答，可重试"
    InkError.BAD_STEM -> "未读出题目，请重框或补充文字"
    InkError.STEP_MISMATCH -> "坐标或步骤不符，请重框区域"
    InkError.BLOCKED_HINT -> if (action == InkAction.NEXT_STEP) {
        "没有可用的下一步提示"
    } else {
        "没有可用的分步提示"
    }
    InkError.NO_SPECIFIC_HINT -> "未收到具体提示"
    InkError.INVALID_RESPONSE -> "没有收到可读回答，可重试"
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
    val knowledgeTag: String = "",
    val hintStages: List<String> = emptyList(),
) {
    val allLines: List<String> get() = listOf(primaryLine) + secondaryLines
}

/**
 * Returns true when [solution] contains rich 2D LaTeX structures (matrices, determinants, cases,
 * aligned blocks, stacked fractions, radicals, large operators, or extensible arrows) that lose
 * fidelity if flattened into plain Unicode [InkText].
 */
internal fun InkSolution.hasComplexMath(): Boolean {
    val complexRegex = Regex("""\\(?:begin\s*\{|frac|dfrac|tfrac|cfrac|sqrt|sum|int|iint|iiint|oint|prod|binom|xrightarrow|xleftarrow|overset|underset|substack|matrix|pmatrix|bmatrix|vmatrix|Vmatrix|cases|aligned|array|mathbb|overrightarrow)""")
    val allTexts = buildList {
        add(title)
        steps.forEach { add(it.title); add(it.content) }
        add(finalAnswer)
        addAll(keyPoints)
    }
    return allTexts.any { complexRegex.containsMatchIn(it) }
}

/**
 * Renders [solution] to a crisp high-DPI card PNG using the shared [layoutCoachMath] engine
 * (zero duplicate math engine) so complex matrices/determinants/fractions paste cleanly onto paper.
 */
internal fun saveCoachSolutionPng(
    solution: InkSolution,
    context: Context,
    filesDir: File,
    widthPx: Int = 1080,
): SavedCoachDiagram {
    val w = widthPx.coerceIn(520, 1440)
    val padX = 44
    val padY = 38
    val innerW = w - padX * 2
    val tf = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
    val titlePaint = TextPaint(AndroidPaint.ANTI_ALIAS_FLAG or AndroidPaint.SUBPIXEL_TEXT_FLAG).apply {
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        textSize = 34f
        color = FolioColors.Ink.toArgb()
    }
    val stepTitlePaint = TextPaint(AndroidPaint.ANTI_ALIAS_FLAG or AndroidPaint.SUBPIXEL_TEXT_FLAG).apply {
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        textSize = 27f
        color = FolioColors.Ink.toArgb()
    }
    val bodyPaint = TextPaint(AndroidPaint.ANTI_ALIAS_FLAG or AndroidPaint.SUBPIXEL_TEXT_FLAG).apply {
        typeface = tf
        textSize = 26f
        color = FolioColors.Ink.toArgb()
    }
    val answerPaint = TextPaint(AndroidPaint.ANTI_ALIAS_FLAG or AndroidPaint.SUBPIXEL_TEXT_FLAG).apply {
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        textSize = 28f
        color = FolioColors.SageText.toArgb()
    }
    val mutedPaint = TextPaint(AndroidPaint.ANTI_ALIAS_FLAG or AndroidPaint.SUBPIXEL_TEXT_FLAG).apply {
        typeface = tf
        textSize = 22f
        color = FolioColors.Muted.toArgb()
    }

    data class Block(val layout: StaticLayout, val x: Float, val y: Float, val boxTop: Float = -1f, val boxBottom: Float = -1f, val bgArgb: Int = 0)
    val blocks = mutableListOf<Block>()
    var y = padY.toFloat()

    val heading = solution.title.ifBlank { "参考解答" }
    val titleLayout = layoutCoachMath(heading, titlePaint, innerW)
    blocks += Block(titleLayout.layout, padX.toFloat(), y)
    y += titleLayout.heightPx + 20f

    val stepCardPadX = 24
    val stepCardPadY = 18
    val stepInnerW = innerW - stepCardPadX * 2
    solution.steps.forEachIndexed { idx, step ->
        val boxTop = y
        var cy = y + stepCardPadY
        if (step.title.isNotBlank()) {
            val st = layoutCoachMath("${idx + 1}. ${step.title}", stepTitlePaint, stepInnerW)
            blocks += Block(st.layout, (padX + stepCardPadX).toFloat(), cy)
            cy += st.heightPx + 10f
        }
        val bodyText = if (step.title.isBlank()) "${idx + 1}. ${step.content}" else step.content
        if (bodyText.isNotBlank()) {
            val sb = layoutCoachMath(bodyText, bodyPaint, stepInnerW)
            blocks += Block(sb.layout, (padX + stepCardPadX).toFloat(), cy)
            cy += sb.heightPx
        }
        val boxBottom = cy + stepCardPadY
        blocks += Block(titleLayout.layout, -1f, -1f, boxTop, boxBottom, FolioColors.SurfaceRaised.toArgb())
        y = boxBottom + 14f
    }

    if (solution.finalAnswer.isNotBlank()) {
        val boxTop = y
        val ans = layoutCoachMath("最终答案：${solution.finalAnswer}", answerPaint, stepInnerW)
        val boxBottom = boxTop + stepCardPadY * 2 + ans.heightPx
        blocks += Block(titleLayout.layout, -1f, -1f, boxTop, boxBottom, FolioColors.AccentSoft.toArgb())
        blocks += Block(ans.layout, (padX + stepCardPadX).toFloat(), boxTop + stepCardPadY)
        y = boxBottom + 14f
    }

    if (solution.keyPoints.isNotEmpty()) {
        val kp = layoutCoachMath("要点：${solution.keyPoints.joinToString(" · ")}", mutedPaint, innerW)
        blocks += Block(kp.layout, padX.toFloat(), y)
        y += kp.heightPx + 8f
    }

    val h = (y + padY).roundToInt().coerceIn(200, 4200)
    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val canvas = AndroidCanvas(bmp)
    try {
        canvas.drawColor(AndroidColor.WHITE)
        val framePaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
            color = AndroidColor.rgb(220, 226, 236)
            style = AndroidPaint.Style.STROKE
            strokeWidth = 3f
        }
        canvas.drawRoundRect(RectF(4f, 4f, w - 4f, h - 4f), 22f, 22f, framePaint)

        // Draw step/answer rounded containers first.
        val fillP = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply { style = AndroidPaint.Style.FILL }
        for (b in blocks) {
            if (b.boxTop >= 0f && b.boxBottom > b.boxTop) {
                fillP.color = b.bgArgb
                canvas.drawRoundRect(RectF(padX.toFloat(), b.boxTop, (w - padX).toFloat(), b.boxBottom), 16f, 16f, fillP)
            }
        }
        // Draw math StaticLayouts on top.
        for (b in blocks) {
            if (b.x >= 0f) {
                canvas.save()
                canvas.translate(b.x, b.y)
                b.layout.draw(canvas)
                canvas.restore()
            }
        }
        val dir = File(filesDir, "media/coach_solutions").apply { mkdirs() }
        val name = "sol-${UUID.randomUUID()}.png"
        val file = File(dir, name)
        file.outputStream().use { out -> check(bmp.compress(Bitmap.CompressFormat.PNG, 100, out)) }
        return SavedCoachDiagram("media/coach_solutions/$name", bmp.width, bmp.height)
    } finally {
        bmp.recycle()
    }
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

internal fun buildHandUnderline(
    rect: ScreenRect,
    step: Int,
    wavy: Boolean,
    doubleStroke: Boolean,
    dpPx: Float,
    yOffsetPx: Float = 3.5f * dpPx,
    waveAmpPx: Float = 2.6f * dpPx,
): Path {
    val p = Path()
    val y = rect.bottom + yOffsetPx
    val x0 = rect.left - 2.5f * dpPx
    val x1 = rect.right + 3f * dpPx
    val span = (x1 - x0).coerceAtLeast(16f * dpPx)
    val arch = (if (step % 2 == 0) 1.6f else -1.3f) * dpPx
    if (wavy) {
        val waves = max(3, (span / (16f * dpPx)).roundToInt())
        val seg = span / waves
        p.moveTo(x0, y)
        for (i in 0 until waves) {
            val sx = x0 + i * seg
            val mx = sx + seg * 0.5f
            val ex = sx + seg
            val amp = if (i % 2 == 0) waveAmpPx else -waveAmpPx
            p.quadraticTo(mx, y + amp, ex, y)
        }
    } else {
        p.moveTo(x0, y + 0.6f * dpPx)
        p.cubicTo(
            x0 + span * 0.30f, y + arch,
            x0 + span * 0.72f, y - arch * 0.6f,
            x1, y - 0.5f * dpPx,
        )
        if (doubleStroke) {
            val y2 = y + 3.4f * dpPx
            p.moveTo(x0 + span * 0.08f, y2)
            p.quadraticTo(x0 + span * 0.52f, y2 + arch * 0.7f, x1 - span * 0.05f, y2 - 0.5f * dpPx)
        }
    }
    return p
}

internal fun buildHandCircle(rect: ScreenRect, step: Int, dpPx: Float, maxPadY: Float = 5.5f * dpPx): Path {
    val padX = 5.2f * dpPx
    val padY = min(4.2f * dpPx, maxPadY).coerceAtLeast(1.5f)
    val cx = rect.centerX
    val cy = rect.centerY
    val rx = max(rect.width * 0.5f + padX, 15f * dpPx)
    val ry = max(rect.height * 0.5f + padY, 11f * dpPx)
    val tilt = if (step % 2 == 0) -0.03f else 0.025f
    val steps = 36
    val startAngle = -0.35f
    val sweep = (2.0 * PI * 1.05).toFloat()
    val p = Path()
    for (i in 0..steps) {
        val t = i.toFloat() / steps
        val a = startAngle + sweep * t
        val wobble = 1f + 0.028f * sin(a * 2f + step) - 0.018f * cos(a * 3f)
        val tailLift = if (t > 0.92f) (t - 0.92f) * 2.2f * dpPx else 0f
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
    val bow = min(10f * dpPx, dist * 0.14f) * (if (step % 2 == 0) 1f else -1f)
    val ctrl = Offset((from.x + to.x) * 0.5f + nx * bow, (from.y + to.y) * 0.5f + ny * bow)
    p.moveTo(from.x, from.y)
    p.quadraticTo(ctrl.x, ctrl.y, to.x, to.y)

    val tangentAngle = atan2((to.y - ctrl.y).toDouble(), (to.x - ctrl.x).toDouble())
    val headLen = (6.5f * dpPx).coerceAtMost(dist * 0.42f)
    val spread = 0.48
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
    SideEffect {
        coach.capturePane = if (view != null && page != null)
            CoachPane(view, page, coach.activeSide, overlayOrigin, containerSize) else null
    }
    val activeReport = coach.report?.takeIf { it.version.question == current.question }
    val reportVersion = activeReport?.version ?: current
    val activeReview = coach.needsReview?.takeIf { it.review.version == current }
    val activeHintAction = activeReport?.action?.takeIf { it == InkAction.HINT || it == InkAction.NEXT_STEP }
    val hintLevelSig = if (activeReport != null && activeHintAction != null) {
        activeReport.overlays.map { o ->
            o.box.step to coach.hintLevelFor(reportVersion, activeHintAction, o.box.step, o.hintCount.coerceAtLeast(1))
        }
    } else emptyList()

    // Sync frozen document-space painter ONLY when report/review/hints/area/open/collapsed/stale/focus/aspect changes.
    // Pass the currently visible viewport rect in document coords at layout creation time so zoomed/split annotations
    // stay strictly inside the visible screen (never drifting off the right edge), while staying frozen during zoom/pan.
    val pageAspect = view?.pageShape ?: 1.4f
    val infinite = view?.infiniteCanvas == true
    val canShowPass = activeReport?.canShowPass(current) == true
    val checkStale = activeReport?.action == InkAction.CHECK && (coach.reportStale || activeReport.version != current)
    val visibleDocNow = remember(
        coach.viewportTick, scrollTick, view, overlayOrigin, containerSize, view?.zoom, view?.width, view?.height,
    ) {
        computeVisibleDocRect(view, overlayOrigin, containerSize)
    }
    // Projection follows each gesture below. Scene geometry belongs to the report.
    // Do not relocate a note at the 94/96% thresholds or after a fling settles.
    remember(
        coach.open, coach.collapsed, coach.answerArea, coach.lastUsedArea,
        activeReport, activeReview, hintLevelSig, coach.sheetSteps.size,
        canShowPass, checkStale, coach.selectedCheckStep, coach.hintStyle, coach.lightCorrections, page?.paperColor,
        pageAspect, infinite, view, visibleDocNow == null, coach.hintCardExpanded,
    ) {
        coach.painter.sync(ctx, coach, page, pageAspect, infinite, visibleDocNow)
        // clear() can have detached the last scene before sync. Invalidate that frame too.
        view?.postInvalidateOnAnimation()
    }

    val scene = coach.painter.currentScene
    val overflowSteps = if (coach.open) scene?.overflowSteps.orEmpty() else emptyList()
    LaunchedEffect(current.question, activeReport, overflowSteps, coach.hintStyle, coach.lightCorrections) {
        if (coach.currentVersion().question != current.question || coach.report !== activeReport || coach.painter.currentScene !== scene) return@LaunchedEffect
        // Once the automatic fallback is shown it stays a card even when a pan
        // makes room for the paper label again. Explicit dismissal wins.
        if (activeHintAction != null && overflowSteps.isNotEmpty() && !coach.hintSideSheetDismissed)
            coach.hintCardExpanded = true
        onOverflowChanged(overflowSteps)
        if (!checkStale && activeReport?.action == InkAction.CHECK) {
            val first = activeReport.firstError?.box?.step
            if (first != null && first in overflowSteps) coach.onPaperAnnotationTap(first)
        }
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
                // Only the measured button is interactive. Drawing or moving anywhere else
                // on the picture goes through the normal paper gesture recognizer.
                val button = item.picture?.button
                if (button != null && !coach.hintCardExpanded) {
                    val scale = projected.height / item.noteRectRef.height().coerceAtLeast(1f)
                    Box(Modifier
                        .offset { IntOffset((projected.left + button.left * scale).roundToInt(),
                            (projected.top + button.top * scale).roundToInt()) }
                        .size(with(density) { (button.width() * scale).toDp() },
                            with(density) { (button.height() * scale).toDp() })
                        .testTag("coach-picture-continue")
                        .semantics { contentDescription = "继续提示" }
                        .clickable(role = Role.Button, onClickLabel = "继续提示") {
                            coach.onPaperAnnotationTap(SkydiveCoachPainter.ADVANCE_HINT)
                        })
                }
                if (!coach.hintCardExpanded) item.allLines.forEachIndexed { idx, lineText ->
                    val lv = idx + 1
                    // Accessibility follows the actual wrapped rows, including vertical padding,
                    // instead of assuming a fixed line height when the page moves or scales.
                    val row = item.textLines.getOrNull(idx) ?: return@forEachIndexed
                    val scale = projected.height / item.noteRectRef.height().coerceAtLeast(1f)
                    val rowY = projected.top + row.rowTop * scale
                    val rowHeight = with(density) { ((row.rowBottom - row.rowTop) * scale).coerceAtLeast(1f).toDp() }
                    Box(
                        Modifier
                            .offset { IntOffset(projected.left.roundToInt(), rowY.roundToInt()) }
                            .size(wDp, rowHeight)
                            .testTag("coach-hint-level-$lv")
                            .semantics { text = AnnotatedString(lineText) },
                    )
                }
            }
        }
    }
}

/** Computes the currently visible document rect inside [view], clamped to [containerSize] so zoomed/narrow/split-screen annotations never clip past the visible pane edge. */
internal fun computeVisibleDocRect(
    view: InkCanvasView?,
    overlayOrigin: Offset,
    containerSize: IntSize = IntSize.Zero,
): InkRect? {
    if (view == null || !view.isAttachedToWindow || view.width <= 0 || view.height <= 0) return null
    val clip = android.graphics.Rect()
    if (!view.getLocalVisibleRect(clip) || clip.isEmpty) return null
    val xy = IntArray(2)
    view.getLocationInWindow(xy)
    val left = xy[0] - overlayOrigin.x
    val top = xy[1] - overlayOrigin.y
    val vp = view.inkViewport(left, top)
    var visLeft = left + clip.left
    var visTop = top + clip.top
    var visRight = left + clip.right
    var visBottom = top + clip.bottom
    if (containerSize.width > 0 && containerSize.height > 0) {
        visLeft = max(visLeft, 0f)
        visTop = max(visTop, 0f)
        visRight = min(visRight, containerSize.width.toFloat())
        visBottom = min(visBottom, containerSize.height.toFloat())
    }
    if (visRight <= visLeft + 8f || visBottom <= visTop + 8f) return null
    val raw = vp.document(InkRect(visLeft, visTop, visRight, visBottom))
    return if (view.infiniteCanvas) raw else raw.clip(InkRect(0f, 0f, 1f, 1f))
}

/** Projects real visible page content (texts, strokes, blocks, non-bg images, cached PDF ink bands, active cues) into container pixels. */
internal fun computeCoachViewportObstacles(
    context: Context,
    view: InkCanvasView?,
    page: NotebookPage?,
    coach: InkCoachState,
    overlayOrigin: Offset,
): List<ScreenRect> {
    if (view == null || page == null || !view.isAttachedToWindow || view.width <= 0 || view.height <= 0) return emptyList()
    val xy = IntArray(2)
    view.getLocationInWindow(xy)
    val vp = view.inkViewport(xy[0] - overlayOrigin.x, xy[1] - overlayOrigin.y)
    fun toContainer(r: InkRect): ScreenRect {
        val p = vp.project(r)
        return ScreenRect(p.left, p.top, p.right, p.bottom)
    }
    val aspect = view.pageShape
    val visibleLayers = page.layers.filter { it.visible }.mapTo(hashSetOf()) { it.id }
    val out = mutableListOf<ScreenRect>()
    if (page.texts.isNotEmpty()) {
        val measure = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG)
        page.texts.forEach { t ->
            if (t.layerId in visibleLayers) measureCoachText(t, aspect, measure) { out += toContainer(it) }
        }
    }
    page.blocks.filter { it.layerId in visibleLayers && it.width > 0.01f && it.height > 0.01f }.forEach { b ->
        out += toContainer(InkRect(b.x, b.y, b.x + b.width, b.y + b.height))
    }
    out += collectStrokeBandObstacles(page, visibleLayers, emptySet(), ::toContainer)
    for (img in page.images) {
        if (img.layerId !in visibleLayers || img.width <= 0.01f || img.height <= 0.01f) continue
        val isFullPageBg = img.rotation == 0f && !img.flipX && !img.flipY &&
            (page.isFittedPicture(img) || img.gaps.isNotEmpty() || (img.width > 0.85f && img.height > 0.85f))
        if (!isFullPageBg) {
            out += toContainer(InkRect(img.x, img.y, img.x + img.width, img.y + img.height))
        } else {
            val cachedBmp = NotebookImageStore.get(img.path, context.filesDir, allowDecode = false)
            if (cachedBmp != null && !cachedBmp.isRecycled) {
                out += scanCachedPdfInkBands(cachedBmp, img, ::toContainer)
            }
        }
    }
    coach.painter.currentScene?.items?.forEach { item ->
        out += toContainer(item.docNoteRect)
        out += toContainer(item.docTargetRect)
    }
    return out
}

/**
 * Minimal floating 5-mode capsule + contextual status strips.
 * Movable result cards (SOLVE / VISUAL / CHECK inspector / HINT sheet) render independently via
 * [InkCoachFloatingCards] so users can drag them aside and write immediately on the paper.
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
    modifier: Modifier = Modifier,
) {
    if (!coach.open) return
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var budgetMenu by remember { mutableStateOf(false) }
    var moreModesMenu by remember { mutableStateOf(false) }
    fun retryLast() {
        if (coach.retryScan) coach.continueScan(page, view, overlayOrigin, scope)
        else coach.trigger(coach.lastAction ?: InkAction.HINT, page, view, overlayOrigin, scope, exactSelection = coach.lastExactSelection)
    }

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
    val hintMax = hintOverlay?.hintCount?.coerceIn(1, MAX_GUIDANCE) ?: 0
    val hintCur = if (hintOverlay != null && activeHintAction != null) {
        coach.hintLevelFor(reportVersion, activeHintAction, hintOverlay.box.step, hintMax)
    } else 0
    val activeSolution = validReport?.takeIf { it.action == InkAction.SOLVE }?.solution
    val activeDiagram = validReport?.takeIf { it.action == InkAction.VISUAL }?.diagram
    val isCheckReport = validReport?.action == InkAction.CHECK
    val checkState = validReport?.checkState
    val checkStale = isCheckReport && (coach.reportStale || validReport.version != current)
    val hasCheckErrors = isCheckReport && checkState == InkCheckState.ERRORS && validReport.overlays.isNotEmpty()
    val hasCheckSummaryDetail = isCheckReport && (hasCheckErrors || !validReport.check?.evidence.isNullOrBlank() || checkState == InkCheckState.INSUFFICIENT || checkState == InkCheckState.UNANSWERED)
    val canArchiveNow = validReport?.canArchive(current) == true && activeReview == null
    val practiceStatusNow = validReport?.practiceStatus(current)?.takeIf { activeReview==null && coach.currentPractice()?.item?.reviewNote.isNullOrBlank() }
    val archived = coach.archivedRevision == current.revision
    var memoryCard by remember { mutableStateOf<String?>(null) }
    memoryCard?.let { id->CauseDialog(id,{memoryCard=null},{onArchived(id)}) }
    val practice = coach.currentPractice()
    val hasClearableResult = validReport != null || activeOffline != null
    val busy = coach.scanning || coach.archiving || coach.insertingDiagram || coach.insertingSolutionImage
    val preservedSuffix = if (validReport != null && (validReport.version == current || activeHintAction != null)) {
        " · 已保留上次${coachActionShortStage(validReport.action)}结果"
    } else ""

    BoxWithConstraints(modifier = modifier.widthIn(max = 900.dp)) {
        val narrowPane = maxWidth < 530.dp
        val offlineOnly = coach.budgetMode == CoachBudgetMode.OfflineOnly

        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            if (coach.collapsed) {
                Surface(
                    modifier = Modifier
                        .testTag("ink-coach-capsule-collapsed")
                        .clickable { coach.collapsed = false },
                    shape = RoundedCornerShape(99.dp),
                    color = FolioColors.Surface.copy(alpha = 0.95f),
                    border = BorderStroke(1.dp, ChromeLine),
                    shadowElevation = 3.dp,
                ) {
                    Row(
                        Modifier.padding(horizontal = 11.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Box(Modifier.size(6.dp).background(FolioColors.Selection, CircleShape))
                        val countLabel = if (offlineOnly) "仅转写" else ""
                        Text("伴学 $countLabel", fontSize = 11.5.sp, fontWeight = FontWeight.Medium, color = ChromeInk)
                    }
                }
                return@BoxWithConstraints
            }

            val primaryBar: @Composable () -> Unit = {
            // Primary responsive action capsule:
            // - Wide pane (>=530dp): all 5 modes directly clickable, Check & Hint placed first for zero-scroll reachability.
            // - Narrow / split pane (<530dp): Check + Hint directly reachable + "更多" menu for Solve/Visual/NextStep.
            // - OfflineOnly mode: honestly shows "本机转写" instead of pretending Check/Solve will grade.
            Surface(
                modifier = Modifier.testTag("ink-coach-capsule"),
                shape = RoundedCornerShape(99.dp),
                color = FolioColors.Surface.copy(alpha = 0.97f),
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

                    if (offlineOnly) {
                        CoachModeChip(
                            label = "本机转写",
                            tag = "coach-offline-run-btn",
                            selected = activeOffline != null,
                            enabled = !busy,
                            accentColor = FolioColors.SageText,
                        ) { coach.triggerOffline(page, view, overlayOrigin, scope) }

                        CoachModeChip(
                            label = "检查需联网",
                            tag = "coach-offline-check-explain-btn",
                            selected = false,
                            enabled = !busy,
                            accentColor = FolioColors.Muted,
                        ) {
                            budgetMenu = true
                            Toast.makeText(ctx, "当前为仅本机转写模式；切换至联网额度并配置视觉模型后可检查纠错", Toast.LENGTH_SHORT).show()
                        }
                    } else {
                        CoachModeChip(
                            label = if (narrowPane) "检查" else "检查纠错",
                            tag = "coach-check-btn",
                            selected = validReport?.action == InkAction.CHECK,
                            enabled = !busy,
                            accentColor = FolioColors.DangerStrong,
                        ) { coach.trigger(InkAction.CHECK, page, view, overlayOrigin, scope) }

                        CoachModeChip(
                            label = if (narrowPane) "提示" else "分步提示",
                            tag = "coach-hint-btn",
                            selected = validReport?.action == InkAction.HINT,
                            enabled = !busy,
                            accentColor = FolioColors.SageText,
                        ) { coach.trigger(InkAction.HINT, page, view, overlayOrigin, scope) }

                        if (narrowPane) {
                            Box {
                                CoachModeChip(
                                    label = "更多 ▾",
                                    tag = "coach-more-modes-btn",
                                    selected = validReport?.action in setOf(InkAction.SOLVE, InkAction.VISUAL, InkAction.NEXT_STEP),
                                    enabled = !busy,
                                    accentColor = FolioColors.Ink,
                                ) { moreModesMenu = true }
                                DropdownMenu(
                                    expanded = moreModesMenu,
                                    onDismissRequest = { moreModesMenu = false },
                                    modifier = Modifier.semantics { testTagsAsResourceId = true },
                                ) {
                                    DropdownMenuItem(
                                        text = { Text("直接解答", fontSize = 13.sp, fontWeight = FontWeight.Medium) },
                                        modifier = Modifier.testTag("coach-solve-btn"),
                                        onClick = {
                                            moreModesMenu = false
                                            coach.trigger(InkAction.SOLVE, page, view, overlayOrigin, scope)
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("教下一步", fontSize = 13.sp, fontWeight = FontWeight.Medium) },
                                        modifier = Modifier.testTag("coach-next-step-btn"),
                                        onClick = {
                                            moreModesMenu = false
                                            coach.trigger(InkAction.NEXT_STEP, page, view, overlayOrigin, scope)
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("画图演示", fontSize = 13.sp, fontWeight = FontWeight.Medium) },
                                        modifier = Modifier.testTag("coach-visual-btn"),
                                        onClick = {
                                            moreModesMenu = false
                                            coach.trigger(InkAction.VISUAL, page, view, overlayOrigin, scope)
                                        },
                                    )
                                }
                            }
                        } else {
                            CoachModeChip(
                                label = "教下一步",
                                tag = "coach-next-step-btn",
                                selected = validReport?.action == InkAction.NEXT_STEP,
                                enabled = !busy,
                                accentColor = FolioColors.Selection,
                            ) { coach.trigger(InkAction.NEXT_STEP, page, view, overlayOrigin, scope) }

                            CoachModeChip(
                                label = "直接解答",
                                tag = "coach-solve-btn",
                                selected = validReport?.action == InkAction.SOLVE,
                                enabled = !busy,
                                accentColor = FolioColors.Ink,
                            ) { coach.trigger(InkAction.SOLVE, page, view, overlayOrigin, scope) }

                            CoachModeChip(
                                label = "画图演示",
                                tag = "coach-visual-btn",
                                selected = validReport?.action == InkAction.VISUAL,
                                enabled = !busy,
                                accentColor = FolioColors.Selection,
                            ) { coach.trigger(InkAction.VISUAL, page, view, overlayOrigin, scope) }
                        }
                    }

                    CapsuleDivider()

                    Box {
                        val budgetText = if (offlineOnly) "仅转写 ▾"
                        else "设置 ▾"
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
                            modifier = Modifier.widthIn(min = 248.dp, max = 286.dp).semantics { testTagsAsResourceId = true },
                        ) {
                            // 1. Quiet one-line session status
                            val usageText = when {
                                offlineOnly -> "当前仅使用本机转写"
                                coach.budget.limit != null -> "本场已用 ${coach.budget.used} / ${coach.budget.limit} 次"
                                else -> "本场已用 ${coach.budget.used} 次"
                            }
                            Text(
                                usageText,
                                fontSize = 11.5.sp,
                                color = FolioColors.Muted,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                            )

                            // 2. Unified display style (2-choice segmented pills)
                            Column(
                                Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                                verticalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Text("展示方式", fontSize = 11.5.sp, fontWeight = FontWeight.Medium, color = FolioColors.Muted)
                                Row(
                                    Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    CoachHintStyle.entries.forEach { style ->
                                        val chosen = style == coach.hintStyle
                                        Surface(
                                            modifier = Modifier
                                                .weight(1f)
                                                .height(30.dp)
                                                .testTag("coach-style-${style.key}")
                                                .clickable {
                                                    coach.chooseHintStyle(style)
                                                    budgetMenu = false
                                                },
                                            shape = RoundedCornerShape(99.dp),
                                            color = if (chosen) FolioColors.AccentSoft else FolioColors.SurfaceRaised,
                                            border = BorderStroke(1.dp, if (chosen) FolioColors.SageStrong else ChromeLine),
                                        ) {
                                            Box(Modifier.padding(horizontal = 8.dp), contentAlignment = Alignment.Center) {
                                                Text(
                                                    style.label,
                                                    fontSize = 11.5.sp,
                                                    fontWeight = if (chosen) FontWeight.SemiBold else FontWeight.Normal,
                                                    color = if (chosen) FolioColors.SageText else ChromeInk,
                                                    maxLines = 1,
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            // 3. Thinking effort (5-choice compact pills)
                            Column(
                                Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                                verticalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Text(
                                    "思考强度 · ${coach.thinkingEffort.label}",
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = FolioColors.Muted,
                                )
                                Row(
                                    Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    ThinkingEffort.entries.forEach { preset ->
                                        val picked = preset == coach.thinkingEffort
                                        Surface(
                                            modifier = Modifier
                                                .weight(1f)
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
                                            Box(contentAlignment = Alignment.Center) {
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

                            // 4. Request mode (4-choice compact pills instead of 4 giant rows)
                            Column(
                                Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                                verticalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Text(
                                    "请求模式 · ${coach.budgetMode.detail}",
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = FolioColors.Muted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Row(
                                    Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    CoachBudgetMode.entries.forEach { mode ->
                                        val picked = mode == coach.budgetMode
                                        Surface(
                                            modifier = Modifier
                                                .weight(1f)
                                                .height(28.dp)
                                                .testTag("coach-budget-${mode.key}")
                                                .clickable {
                                                    coach.chooseBudgetMode(mode)
                                                    budgetMenu = false
                                                },
                                            shape = RoundedCornerShape(99.dp),
                                            color = if (picked) FolioColors.AccentSoft else FolioColors.SurfaceRaised,
                                            border = BorderStroke(1.dp, if (picked) FolioColors.SageStrong else ChromeLine),
                                        ) {
                                            Box(contentAlignment = Alignment.Center) {
                                                Text(
                                                    mode.shortLabel,
                                                    fontSize = 11.sp,
                                                    fontWeight = if (picked) FontWeight.SemiBold else FontWeight.Normal,
                                                    color = if (picked) FolioColors.SageText else ChromeInk,
                                                    maxLines = 1,
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            HorizontalDivider(Modifier.padding(vertical = 3.dp), color = ChromeLine)

                            // 5. Preview confirmation toggle & essential actions
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        (if (coach.confirmBeforeSend) "✓ " else "") + "发送前先看预览确认",
                                        fontSize = 13.sp,
                                    )
                                },
                                modifier = Modifier.height(38.dp),
                                onClick = {
                                    budgetMenu = false
                                    coach.togglePreview()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(if (coach.answerArea != null) "重框单题" else "框选单题", fontSize = 13.sp) },
                                modifier = Modifier.height(38.dp),
                                onClick = {
                                    budgetMenu = false
                                    view?.flushInput()
                                    coach.selecting = CoachSelectKind.REGION
                                },
                            )
                            if (coach.answerArea != null) {
                                DropdownMenuItem(
                                    text = { Text("切回全屏扫屏", fontSize = 13.sp) },
                                    modifier = Modifier.height(38.dp),
                                    onClick = {
                                        budgetMenu = false
                                        coach.setArea(null)
                                    },
                                )
                            }
                            DropdownMenuItem(
                                text = { Text(if (coach.hasStem()) "编辑文字题干（${coach.stemLabel.take(8)}）" else "补充文字题干", fontSize = 13.sp) },
                                modifier = Modifier.height(38.dp),
                                onClick = {
                                    budgetMenu = false
                                    coach.pendingAction = null
                                    coach.setupDialog = true
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("模型设置", fontSize = 13.sp) },
                                modifier = Modifier.height(38.dp),
                                onClick = {
                                    budgetMenu = false
                                    onOpenSettings()
                                },
                            )

                            HorizontalDivider(Modifier.padding(vertical = 2.dp), color = ChromeLine)

                            DropdownMenuItem(
                                text = { Text("退出伴学", fontSize = 13.sp, color = FolioColors.Danger) },
                                modifier = Modifier.height(38.dp),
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
            }

            val secondaryStrips: @Composable () -> Unit = {
            if(validReport?.action==InkAction.VISUAL && validReport.diagram==null && validReport.reference.isNotBlank()){
                Surface(Modifier.fillMaxWidth().testTag("coach-text-answer"),shape=RoundedCornerShape(12.dp),
                    color=FolioColors.Surface,border=BorderStroke(1.dp,ChromeLine)){
                    Column(Modifier.heightIn(max=202.dp).verticalScroll(rememberScrollState()).padding(12.dp)){
                        Text("图示说明",color=FolioColors.Muted,fontSize=11.sp)
                        CoachFormulaText(validReport.reference,fontSize=13.sp,color=FolioColors.Ink)
                    }
                }
            }
            // Contextual secondary action bar for active mode — compute from exact visible children so an empty strip is impossible.
            val showHintNext = hintOverlay != null && activeHintAction != null && hintCur < hintMax &&
                !coach.hintCardExpanded && (overflowSteps.isEmpty() || coach.hintSideSheetDismissed)
            val showHintCardToggle = hintOverlay != null && activeHintAction != null &&
                ((overflowSteps.isNotEmpty() && coach.hintSideSheetDismissed) || (overflowSteps.isEmpty() && !coach.hintCardExpanded))
            val showReopenSolve = activeSolution != null && coach.solveCardDismissed
            val showReopenVisual = activeDiagram != null && coach.visualCardDismissed
            // AI writeback strictly gated by practiceStatus(current) — never on UNANSWERED / INSUFFICIENT / stale!
            val showAiWriteback = practice != null && practiceStatusNow != null &&
                (!canArchiveNow || archived) && !coach.practiceWrittenBack
            val showRecheckInsufficient = !checkStale && !busy && checkState == InkCheckState.INSUFFICIENT
            val showCollectPending = !canArchiveNow && !archived && !busy &&
                (coach.answerArea != null || activeReview != null || hasClearableResult)
            val showClearBtn = hasClearableResult && !busy
            val showSecondaryBar = showHintNext || showHintCardToggle || showReopenSolve || showReopenVisual ||
                hasCheckSummaryDetail || showRecheckInsufficient || showCollectPending ||
                canArchiveNow || archived || showAiWriteback || showClearBtn

            if (showSecondaryBar) {
                SlimCoachStrip(testTag = "coach-context-strip") {
                    if (showHintNext) {
                        SlimLink("+再提示 ${hintCur + 1}/$hintMax", tag = "coach-hint-next-level") {
                            coach.advanceHintLevel(reportVersion, activeHintAction, hintOverlay.box.step, hintMax)
                        }
                    }
                    if (showHintCardToggle) {
                        val isOverflow = overflowSteps.isNotEmpty()
                        SlimLink(
                            label = if (isOverflow) "查看侧边提示" else "卡片查看",
                            tag = if (isOverflow) "coach-reopen-hint-sheet-btn" else "coach-expand-hint-card-btn",
                            color = FolioColors.Selection,
                        ) {
                            coach.hintSideSheetDismissed = false
                            coach.hintCardExpanded = true
                        }
                    }
                    if (showReopenSolve) {
                        SlimLink("展开解答", tag = "coach-show-solve-btn") { coach.solveCardDismissed = false }
                    }
                    if (showReopenVisual) {
                        SlimLink("展开图示", tag = "coach-show-visual-btn") { coach.visualCardDismissed = false }
                    }
                    if (hasCheckSummaryDetail) {
                        val suffix = if (overflowSteps.isNotEmpty()) "(${overflowSteps.size})" else ""
                        val detailLabel = when {
                            hasCheckErrors -> "详情$suffix"
                            checkState == InkCheckState.UNANSWERED -> {
                                val explain = validReport.archive?.summary?.takeIf {
                                    it.length <= 20 && CoachChecks.unanswered(it) &&
                                        !CoachChecks.claimsSuccess(it) && !it.contains('✓')
                                }
                                "${explain ?: "还没看到作答"} · 详情"
                            }
                            checkState == InkCheckState.INSUFFICIENT -> "核验不足 · 详情"
                            else -> "核对详情"
                        }
                        SlimLink(
                            label = detailLabel,
                            tag = "coach-detail-btn",
                            color = if (hasCheckErrors) FolioColors.DangerStrong else FolioColors.Selection,
                        ) {
                            coach.detailDialogOpen = !coach.detailDialogOpen
                        }
                    }
                    if (showRecheckInsufficient) {
                        SlimLink("重新检查", tag = "coach-recheck-btn", color = FolioColors.Selection) {
                            coach.trigger(InkAction.CHECK, page, view, overlayOrigin, scope)
                        }
                    }
                    if (showCollectPending) {
                        SlimLink("收藏待核对",tag="coach-collect-pending"){
                            coach.collectPending(page,view,overlayOrigin,scope,onArchived)
                        }
                    }
                    if(archived)SlimLink(if(canArchiveNow)"查看错因" else "补记错因",tag="coach-cause"){memoryCard=coach.archivedCardId}
                    if (canArchiveNow) {
                        SlimLink(
                            label = if (archived) "已收进错题集" else if (coach.archiving) "保存中" else "收进错题集",
                            tag = "coach-archive-btn",
                            color = if (archived) FolioColors.Muted else FolioColors.Ink,
                            enabled = !archived && !coach.archiving,
                        ) {
                            val archive = validReport.archive ?: return@SlimLink
                            coach.archiveReport(ctx, scope) { cardId ->
                                onArchived(cardId)
                                if (practice != null && practice.item.reviewNote.isEmpty() && practice == coach.currentPractice() && !coach.practiceWrittenBack) {
                                    coach.practiceWrittenBack = true
                                    onWriteBack(PracticeOutcome(practice.id, "needs_review", archive.summary, cardId, checked = practiceStatusNow == "needs_review", assisted=coach.practiceHelped(practice.id)))
                                }
                                Toast.makeText(ctx, "错步与订正已保存，可查看或改判", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                    if (showAiWriteback && practice != null && practiceStatusNow != null) {
                        SlimLink(
                            label = if (practiceStatusNow == "passed") "回填 AI 核对通过" else "回填需巩固",
                            tag = "coach-writeback-btn",
                        ) {
                            val summary = validReport.archive?.summary ?: "AI 已核对所示作答"
                            coach.practiceWrittenBack = true
                            onWriteBack(PracticeOutcome(practice.id, practiceStatusNow, summary, coach.archivedCardId.orEmpty(), checked = true, assisted=coach.practiceHelped(practice.id)))
                        }
                    } else if (archived) {
                        SlimLink("练一道同类题", tag = "coach-similar-btn", click = onOpenWeakPoints)
                    }
                    if (showClearBtn) {
                        SlimLink("清除", tag = "coach-clear-btn", color = FolioColors.Muted) { coach.clearAnnotations() }
                    }
                }
            }

            // Explicit off-screen boxed region prompt: never silently submit or expand an off-screen selection!
            val offscreen = coach.offscreenPrompt
            if (offscreen != null) {
                SlimCoachStrip(
                    testTag = "coach-offscreen-strip",
                    containerColor = FolioColors.WarningContainer.copy(alpha = 0.96f),
                    borderColor = FolioColors.Attention.copy(alpha = 0.55f),
                ) {
                    Text(
                        "选区已移出",
                        fontSize = 11.5.sp,
                        color = FolioColors.Ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    SlimLink("回到原题", tag = "coach-return-area-btn", color = FolioColors.Selection) {
                        view?.panToFraction((offscreen.boxed.left + offscreen.boxed.right) * 0.5f, (offscreen.boxed.top + offscreen.boxed.bottom) * 0.5f)
                        coach.bumpViewport()
                        coach.offscreenPrompt = null
                        Toast.makeText(ctx, "已回到原框选题目，确认后可重新点击检查或提示", Toast.LENGTH_SHORT).show()
                    }
                    SlimLink("重框", tag = "coach-offscreen-rebox-btn", color = FolioColors.Selection) {
                        coach.offscreenPrompt = null
                        coach.pendingAction = offscreen.action
                        coach.selecting = CoachSelectKind.REGION
                    }
                    SlimLink("改查当前画面", tag = "coach-switch-visible-btn", color = FolioColors.SageText) {
                        coach.clearArea()
                        if (offscreen.isOffline) {
                            coach.triggerOffline(page, view, overlayOrigin, scope)
                        } else if (offscreen.action != null) {
                            coach.trigger(offscreen.action, page, view, overlayOrigin, scope, previewOnly = true)
                        }
                    }
                    SlimLink("取消", tag = "coach-offscreen-cancel-btn", color = FolioColors.Muted) {
                        coach.offscreenPrompt = null
                    }
                }
            }

            // Stale CHECK reminder when student has edited strokes after a prior CHECK
            if (checkStale && offscreen == null && !busy) {
                SlimCoachStrip(
                    testTag = "coach-stale-strip",
                    containerColor = FolioColors.Surface.copy(alpha = 0.96f),
                    borderColor = FolioColors.Attention.copy(alpha = 0.45f),
                ) {
                    Text(
                        if (coach.answerArea != null) "本题已修改 · 上次检查已过期" else "笔迹已修改 · 上次检查已过期",
                        fontSize = 11.5.sp,
                        color = FolioColors.Muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    SlimLink("重新检查", tag = "coach-recheck-btn", color = FolioColors.DangerStrong) {
                        coach.trigger(InkAction.CHECK, page, view, overlayOrigin, scope)
                    }
                }
            }

            // Transient status / NeedsReview / Error / Offline / Capability / Practice slim strip
            when {
                coach.budget.busy || coach.insertingDiagram || coach.insertingSolutionImage || coach.status != null -> {
                    SlimCoachStrip(testTag = "coach-status-strip") {
                        if (coach.budget.busy || coach.insertingDiagram || coach.insertingSolutionImage) {
                            CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 1.8.dp)
                        }
                        Text(
                            coach.status ?: if (coach.insertingSolutionImage) "正在排版公式并贴入页面…" else "处理中…",
                            fontSize = 11.5.sp,
                            color = ChromeInk,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (coach.budget.busy) {
                            SlimLink("取消") { coach.cancelRunning() }
                        } else if (coach.canRefreshRange && !busy) {
                            SlimLink("预览当前", tag = "coach-refresh-preview") {
                                coach.trigger(coach.lastAction ?: InkAction.HINT, page, view, overlayOrigin, scope,
                                    continuing = coach.retryScan, exactSelection = coach.lastExactSelection, previewOnly = true)
                            }
                        }
                    }
                }
                activeReview != null -> {
                    val rev = activeReview.review
                    val label = when {
                        rev.source == InkReviewSource.STEM -> "题目区域待核对 · ${rev.reason.label}$preservedSuffix"
                        rev.step != null -> "第 ${rev.step} 步待核对 · 未判错未归档$preservedSuffix"
                        else -> "内容待核对 · ${rev.reason.label} · 未判错未归档$preservedSuffix"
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
                        // Per contract: forceSolve is strictly for SOLVE (from CHECK switch directly to SOLVE).
                        val forceTarget = if (coach.lastAction == InkAction.CHECK || coach.lastAction == null) InkAction.SOLVE else coach.lastAction!!
                        SlimLink(if (coach.lastAction == InkAction.CHECK) "改看解答" else "直接作答", tag = "coach-review-force-solve-btn") {
                            coach.dismissNeedsReview()
                            coach.trigger(forceTarget, page, view, overlayOrigin, scope, forceSolve = forceTarget == InkAction.SOLVE)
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
                            "${coach.errorStage} ${coachErrorText(err, coach.lastAction)}$preservedSuffix",
                            fontSize = 11.5.sp,
                            color = FolioColors.OnDangerContainer,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        when (err) {
                            InkError.UNCONFIGURED, InkError.PROVIDER_CONFIG, InkError.BAD_ENVELOPE -> {
                                SlimLink("连接视觉模型", tag = "coach-open-settings-btn", click = onOpenSettings)
                                SlimLink("本机转写", tag = "coach-offline-fallback-btn") { coach.triggerOffline(page, view, overlayOrigin, scope) }
                            }
                            InkError.NO_SPECIFIC_HINT, InkError.INVALID_RESPONSE -> {
                                SlimLink("重试", tag = "coach-retry-btn") { retryLast() }
                            }
                            InkError.EMPTY, InkError.TOO_MANY_STEPS, InkError.IMAGE, InkError.BAD_STEM, InkError.MISSING_STEM -> {
                                SlimLink("重框区域", tag = "coach-error-rebox-btn") {
                                    view?.flushInput()
                                    coach.pendingAction = coach.lastAction
                                    coach.selecting = CoachSelectKind.REGION
                                }
                            }
                            InkError.BLOCKED_HINT -> {
                                SlimLink("换个提示", tag = "coach-retry-btn") {
                                    retryLast()
                                }
                                SlimLink("看解答", tag = "coach-hint-solve-btn") {
                                    coach.trigger(InkAction.SOLVE, page, view, overlayOrigin, scope)
                                }
                            }
                            InkError.INPUT_LIMIT -> SlimLink("编辑文字") { coach.setupDialog = true }
                            InkError.BUDGET -> {
                                SlimLink("设置") { budgetMenu = true }
                                SlimLink("本机转写") { coach.triggerOffline(page, view, overlayOrigin, scope) }
                            }
                            InkError.TIMEOUT, InkError.TRANSPORT, InkError.BAD_JSON,
                            InkError.NO_REPLY, InkError.STEP_MISMATCH,
                            InkError.INCOMPLETE -> {
                                SlimLink("重试", tag = "coach-retry-btn") { retryLast() }
                            }
                            else -> Unit
                        }
                        SlimLink("×", tag = "coach-error-dismiss-btn") { coach.dismissError() }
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
                            "未配置视觉模型",
                            fontSize = 11.5.sp,
                            color = FolioColors.Ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        SlimLink("连接视觉模型", tag = "coach-open-settings-btn", click = onOpenSettings)
                        SlimLink("本机转写", tag = "coach-offline-fallback-btn") { coach.triggerOffline(page, view, overlayOrigin, scope) }
                    }
                }
                practice != null && !coach.practiceWrittenBack && validReport == null -> {
                    // Clearly labeled as personal self-assessment, distinct from AI check verdict!
                    SlimCoachStrip(testTag = "coach-practice-banner") {
                        Text("变式练习 · ${practice.topic}", fontSize = 11.5.sp, color = FolioColors.SageText, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if(practice.item.reviewNote.isNotEmpty())Text("参考稿 · 不计掌握",fontSize=11.5.sp,color=FolioColors.Muted)
                        else SlimLink("个人自评：已掌握", tag = "coach-practice-done-btn") {
                            coach.practiceWrittenBack = true
                            onWriteBack(PracticeOutcome(practice.id, "passed", "个人自评已完成手写练习"))
                        }
                    }
                }
            }
            }

            // Always stack primary capsule and secondary/status strips cleanly centered so
            // secondary buttons (e.g. 查看错因 / 练一道同类题 / 状态提示) never squeeze or clip on tablets.
            primaryBar()
            secondaryStrips()
        }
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

/**
 * Independent, freely draggable floating card layer for SOLVE / VISUAL / HINT / CHECK detail cards.
 * - Auto-docks to visible empty side margins in landscape so problem statements & fill-in-the-blank
 *   writing lines stay 100% uncovered.
 * - Occupies ONLY the card's own bounds (zero full-screen touch interception) so stylus writing
 *   outside the card lands on the very first stroke and never dismisses or drops reference answers.
 * - Preserves dragged position and scroll offset across collapse -> reopen, zoom, rotation, and split.
 */
@Composable
internal fun InkCoachFloatingCards(
    coach: InkCoachState,
    page: NotebookPage,
    view: InkCanvasView?,
    overlayOrigin: Offset,
    containerSize: IntSize,
    overflowSteps: List<Int>,
    capsuleTopPx: Float,
    zoomResetShown: Boolean = false,
    onInsertAnswerText: (text: String, anchorRegion: InkRect) -> Boolean = { _, _ -> false },
    onInsertDiagramImage: (saved: SavedCoachDiagram, anchorRegion: InkRect) -> Boolean = { _, _ -> false },
) {
    if (!coach.open || coach.collapsed || containerSize.width <= 0 || containerSize.height <= 0) return
    val ctx = LocalContext.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()

    val current = coach.currentVersion()
    val validReport = coach.report?.takeIf { it.version.question == current.question } ?: return
    val reportVersion = validReport.version
    val activeHintAction = validReport.action.takeIf { it == InkAction.HINT || it == InkAction.NEXT_STEP }
    val hintOverlay = if (activeHintAction != null) validReport.overlays.firstOrNull() else null
    val hintMax = hintOverlay?.hintCount?.coerceIn(1, MAX_GUIDANCE) ?: 0
    val hintCur = if (hintOverlay != null && activeHintAction != null) {
        coach.hintLevelFor(reportVersion, activeHintAction, hintOverlay.box.step, hintMax)
    } else 0
    val activeSolution = validReport.takeIf { it.action == InkAction.SOLVE }?.solution
    val activeDiagram = validReport.takeIf { it.action == InkAction.VISUAL }?.diagram
    val checkStale = validReport.action == InkAction.CHECK && (coach.reportStale || validReport.version != current)
    val anchorArea = coach.lastUsedArea ?: coach.answerArea ?: InkRect(0.08f, 0.08f, 0.92f, 0.42f)

    val activeCardAction: InkAction? = when {
        activeSolution != null && !coach.solveCardDismissed -> InkAction.SOLVE
        activeDiagram != null && !coach.visualCardDismissed -> InkAction.VISUAL
        hintOverlay != null && activeHintAction != null && ((overflowSteps.isNotEmpty() && !coach.hintSideSheetDismissed) || coach.hintCardExpanded) -> activeHintAction
        coach.detailDialogOpen && validReport.action == InkAction.CHECK -> InkAction.CHECK
        else -> null
    }
    if (activeCardAction == null) return

    val containerW = containerSize.width.toFloat()
    val containerH = containerSize.height.toFloat()
    val containerWDp = with(density) { containerW.toDp().value }
    val marginPx = with(density) { 10.dp.toPx() }
    val targetRectInContainer = remember(containerSize, view, overlayOrigin, anchorArea, validReport) {
        if (coach.activeSide || view == null || !view.isAttachedToWindow || view.width <= 0 || view.height <= 0) null
        else {
            val xy = IntArray(2)
            view.getLocationInWindow(xy)
            val vp = view.inkViewport(xy[0] - overlayOrigin.x, xy[1] - overlayOrigin.y)
            // A full-screen sweep is the capture, not a problem rectangle. Treating
            // it as ink forced cards to the lower edge and hid the real free column.
            val docRect = validReport.overlays.firstOrNull()?.box?.bounds ?: coach.answerArea ?: return@remember null
            val p = vp.project(docRect)
            ScreenRect(p.left, p.top, p.right, p.bottom)
        }
    }
    val obstacles = remember(containerSize, view, overlayOrigin, validReport, density.density) {
        val content = if (coach.activeSide) emptyList() else computeCoachViewportObstacles(ctx, view, page, coach, overlayOrigin)
        // Reserve one more writing line beside and below the latest ink. Freeze
        // the estimate until the next reply so the card never chases the pen.
        if (view == null || !view.isAttachedToWindow || activeCardAction !in listOf(InkAction.HINT, InkAction.NEXT_STEP)) content
        else {
            val xy = IntArray(2).also(view::getLocationInWindow)
            val vp = view.inkViewport(xy[0] - overlayOrigin.x, xy[1] - overlayOrigin.y)
            val last = writingStrokes(page).lastOrNull { s ->
                s.points.isNotEmpty() && page.layers.any { it.visible && it.id == s.layerId } &&
                    coach.answerArea?.let { s.bounds.right >= it.left && s.bounds.left <= it.right && s.bounds.bottom >= it.top } != false
            }?.bounds
            val anchor = coach.answerArea?.let(vp::project)
            val reserve = last?.let { r ->
                val x = vp.x + vp.width * r.right
                val y = vp.y + vp.height * r.bottom
                ScreenRect(min(anchor?.left ?: x, x) - 16*density.density, y - 40*density.density,
                    max(anchor?.right ?: x, x + 112*density.density), y + 80*density.density)
            } ?: anchor?.let { ScreenRect(it.left,it.top,it.right,it.bottom + 80*density.density) }
            if (reserve == null) content else content + reserve
        }
    }
    val baseCardWidthDp = remember(containerWDp, containerH, density.density, targetRectInContainer, obstacles, marginPx) {
        val suggested = CoachCanvasLayout.adaptiveCardWidthDp(
            containerWidthDp = containerWDp,
            containerHeightPx = containerH,
            density = density.density,
            targetRect = targetRectInContainer,
            contentObstacles = obstacles,
            marginPx = marginPx,
        )
        // Full-sheet exams often have a ruled scratch column. Even one long
        // option entering it used to restore the full 34% card over several rows.
        val sheet = page.images.any { it.width > .85f && it.height > .85f }
        if (sheet && activeCardAction == InkAction.SOLVE && containerWDp >= 900f && containerW > containerH)
            min(suggested, (containerWDp * .215f).coerceIn(212f, 284f))
        else suggested
    }
    if (containerW < marginPx * 2f || containerH < marginPx * 2f) return
    val baseEstCardW = with(density) { baseCardWidthDp.dp.toPx() }.coerceAtMost((containerW - marginPx * 2f).coerceAtLeast(180f))
    val heightCapRatio = if (containerH > containerW) 0.48f else 0.72f
    val defaultMaxCardH = (containerH * heightCapRatio).coerceAtLeast(with(density) { 210.dp.toPx() }).coerceAtMost((containerH - marginPx * 2f).coerceAtLeast(180f))
    val capsuleFootprint = remember(containerW, containerH, capsuleTopPx, density) {
        val cw = min(with(density) { 540.dp.toPx() }, containerW - marginPx * 2f)
        val ch = with(density) { 82.dp.toPx() }
        val cl = (containerW - cw) * 0.5f
        ScreenRect(cl, capsuleTopPx, cl + cw, capsuleTopPx + ch)
    }
    val extraChromeRects = remember(containerW, zoomResetShown, density) {
        if (!zoomResetShown) emptyList()
        else listOf(
            ScreenRect(
                (containerW - with(density) { 124.dp.toPx() }).coerceAtLeast(0f),
                0f,
                containerW,
                with(density) { 60.dp.toPx() },
            ),
        )
    }
    val verticalBudget = remember(
        containerW, containerH, density.density, baseEstCardW, targetRectInContainer, obstacles, capsuleFootprint, extraChromeRects, marginPx, defaultMaxCardH,
    ) {
        CoachCanvasLayout.adaptiveCardVerticalBudget(
            containerWidth = containerW,
            containerHeight = containerH,
            density = density.density,
            sideCardWidthPx = baseEstCardW,
            targetRect = targetRectInContainer,
            contentObstacles = obstacles,
            capsuleRect = capsuleFootprint,
            extraChromeRects = extraChromeRects,
            margin = marginPx,
            defaultMaxHeightPx = defaultMaxCardH,
        )
    }
    var miniExpanded by remember(activeCardAction, current.question) { mutableStateOf(false) }
    val hintCard = activeCardAction == InkAction.HINT || activeCardAction == InkAction.NEXT_STEP
    val collapsedToMini = !hintCard && verticalBudget.collapseToMiniBar && !miniExpanded && coach.cardCustomPosFrac == null
    val compactChrome = hintCard || (verticalBudget.compactChrome && !miniExpanded)
    val cardWidthDp = if (verticalBudget.preferWideBand) {
        (containerWDp - 20f).coerceIn(min(baseCardWidthDp, 468f), 468f)
    } else baseCardWidthDp
    val estCardW = with(density) { cardWidthDp.dp.toPx() }.coerceAtMost((containerW - marginPx * 2f).coerceAtLeast(180f))
    val maxCardH = min((containerH - capsuleFootprint.bottom - marginPx * 2f).coerceAtLeast(1f), when {
        hintCard -> defaultMaxCardH
        collapsedToMini -> with(density) { 56.dp.toPx() }
        miniExpanded -> (containerH * 0.44f).coerceAtLeast(with(density) { 160.dp.toPx() }).coerceAtMost(defaultMaxCardH)
        else -> verticalBudget.maxCardHeightPx.coerceIn(min(defaultMaxCardH, with(density) { 84.dp.toPx() }), defaultMaxCardH)
    })
    var measuredCardSize by remember(activeCardAction, current.question, collapsedToMini, compactChrome, containerSize) {
        mutableStateOf(IntSize(estCardW.roundToInt(), (maxCardH * (if (collapsedToMini) 0.92f else 0.85f)).roundToInt()))
    }

    val cardW = measuredCardSize.width.toFloat().coerceIn(180f, (containerW - marginPx * 2f).coerceAtLeast(180f))
    val cardH = measuredCardSize.height.toFloat().coerceIn(with(density) { 40.dp.toPx() }, maxCardH.coerceAtLeast(with(density) { 44.dp.toPx() }))

    val computedOffset = remember(
        containerW, containerH, cardW, cardH, targetRectInContainer, obstacles, capsuleFootprint, extraChromeRects, verticalBudget.preferredBand, coach.cardCustomPosFrac, marginPx,
    ) {
        CoachCanvasLayout.computeFloatingCardOffset(
            containerWidth = containerW,
            containerHeight = containerH,
            cardWidth = cardW,
            cardHeight = cardH,
            targetRect = targetRectInContainer,
            contentObstacles = obstacles,
            capsuleRect = capsuleFootprint,
            customPosFrac = coach.cardCustomPosFrac,
            margin = marginPx,
            extraChromeRects = extraChromeRects,
            preferredBand = verticalBudget.preferredBand,
        )
    }

    // Use the actual clamped origin for drag deltas, even just after an IME or
    // split resize. No delayed launch can overwrite a user's last drag.
    val maxX = (containerW - cardW - marginPx).coerceAtLeast(marginPx)
    val maxY = (containerH - cardH - marginPx).coerceAtLeast(marginPx)
    val minY = (capsuleFootprint.bottom + marginPx).coerceAtMost(maxY)
    var dragOffset by remember(current.question, activeCardAction, containerSize) { mutableStateOf<Offset?>(null) }
    val clampedX = (dragOffset ?: computedOffset).x.coerceIn(marginPx, maxX)
    val clampedY = (dragOffset ?: computedOffset).y.coerceIn(minY, maxY)
    val onDragDelta: (Offset) -> Unit = { delta ->
        val start = dragOffset ?: Offset(clampedX, clampedY)
        val nx = (start.x + delta.x).coerceIn(marginPx, maxX)
        val ny = (start.y + delta.y).coerceIn(minY, maxY)
        dragOffset = Offset(nx, ny)
        coach.cardCustomPosFrac = CoachCanvasLayout.toCustomPosFrac(nx, ny, containerW, containerH, cardW, cardH, marginPx)
    }
    val onDragDone: () -> Unit = { dragOffset = null }

    val chromeReservePx = with(density) { (if (compactChrome) 42.dp else 132.dp).toPx() }
    val maxBodyHeightDp = with(density) {
        (maxCardH - chromeReservePx).coerceIn(38.dp.toPx(), 340.dp.toPx()).toDp()
    }

    Box(
        Modifier
            .offset { IntOffset(clampedX.roundToInt(), clampedY.roundToInt()) }
            .width(min(cardWidthDp, (containerWDp - 20f).coerceAtLeast(1f)).dp)
            .heightIn(max = with(density) { maxCardH.toDp() })
            .onSizeChanged { measuredCardSize = it },
    ) {
        if (collapsedToMini) {
            val miniAccent = when (activeCardAction) {
                InkAction.NEXT_STEP -> FolioColors.Selection
                InkAction.CHECK -> FolioColors.DangerStrong
                else -> FolioColors.SageText
            }
            val miniTitle = when (activeCardAction) {
                InkAction.SOLVE -> activeSolution?.title?.ifBlank { "直接解答" } ?: "直接解答"
                InkAction.VISUAL -> activeDiagram?.title?.ifBlank { "画图演示" } ?: "画图演示"
                InkAction.CHECK -> "纠错详情"
                InkAction.HINT -> "分步提示 $hintCur/$hintMax"
                InkAction.NEXT_STEP -> "下一步 $hintCur/$hintMax"
            }
            val miniSnippet = when (activeCardAction) {
                InkAction.HINT, InkAction.NEXT_STEP -> hintOverlay?.hintAt(hintCur).orEmpty()
                InkAction.SOLVE -> activeSolution?.finalAnswer?.ifBlank { activeSolution.steps.firstOrNull()?.title.orEmpty() }.orEmpty()
                InkAction.CHECK -> validReport.firstError?.shortTip.orEmpty()
                InkAction.VISUAL -> ""
            }
            val miniDisplay = remember(miniTitle, miniSnippet, cardWidthDp) {
                val charCap = ((cardWidthDp - 140f) / 13f).roundToInt().coerceIn(14, 28)
                CoachCanvasLayout.miniBarDisplayText(miniTitle, miniSnippet, maxVisibleChars = charCap)
            }
            Surface(
                modifier = Modifier.fillMaxWidth().testTag("coach-compact-mini-bar"),
                shape = RoundedCornerShape(14.dp),
                color = FolioColors.Surface.copy(alpha = 0.98f),
                border = BorderStroke(1.dp, miniAccent.copy(alpha = 0.45f)),
                shadowElevation = 5.dp,
            ) {
                Column(Modifier.padding(horizontal = 10.dp, vertical = 5.dp)) {
                    CoachCardDragHeader(onDragDelta = onDragDelta, onDragEnd = onDragDone) {
                        Box(Modifier.size(7.dp).background(miniAccent, CircleShape))
                        CoachFormulaText(
                            miniDisplay,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = FolioColors.Ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if ((activeCardAction == InkAction.HINT || activeCardAction == InkAction.NEXT_STEP) && hintOverlay != null && hintCur < hintMax) {
                            SlimLink("继续", tag = "coach-sheet-next-level", color = miniAccent) {
                                coach.advanceHintLevel(reportVersion, activeCardAction, hintOverlay.box.step, hintMax)
                            }
                        }
                        SlimLink("展开", tag = "coach-mini-expand-btn", color = FolioColors.Selection) {
                            miniExpanded = true
                        }
                        SlimLink("收起", color = FolioColors.Muted) {
                            when (activeCardAction) {
                                InkAction.SOLVE -> coach.solveCardDismissed = true
                                InkAction.VISUAL -> coach.visualCardDismissed = true
                                InkAction.CHECK -> coach.detailDialogOpen = false
                                InkAction.HINT, InkAction.NEXT_STEP -> {
                                    coach.hintSideSheetDismissed = true
                                    coach.hintCardExpanded = false
                                }
                            }
                        }
                    }
                }
            }
        } else when (activeCardAction) {
            InkAction.SOLVE -> {
                val sol = activeSolution ?: return@Box
                val complexMath = remember(sol) { sol.hasComplexMath() }
                CoachSolveResultCard(
                    solution = sol,
                    stem = validReport.stem,
                    incomplete = validReport.incomplete,
                    complexMath = complexMath,
                    narrow = cardWidthDp < 270f,
                    insertingImage = coach.insertingSolutionImage,
                    initialScrollPx = coach.cardScrollPx[InkAction.SOLVE] ?: 0,
                    onScrollChanged = { coach.cardScrollPx[InkAction.SOLVE] = it },
                    maxBodyHeight = maxBodyHeightDp,
                    compact = compactChrome,
                    onFoldMini = if (miniExpanded) ({ miniExpanded = false }) else null,
                    onDragDelta = onDragDelta,
                    onDragEnd = onDragDone,
                    onCopySolution = {
                        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cm?.setPrimaryClip(ClipData.newPlainText("moxue-solution", sol.toPasteText()))
                        Toast.makeText(ctx, "已复制完整解答", Toast.LENGTH_SHORT).show()
                    },
                    onPasteToPage = {
                        if (complexMath) {
                            if (coach.insertingSolutionImage) return@CoachSolveResultCard
                            coach.insertingSolutionImage = true
                            scope.launch {
                                try {
                                    val saved = withContext(Dispatchers.IO) {
                                        saveCoachSolutionPng(sol, ctx, ctx.filesDir)
                                    }
                                    if (onInsertDiagramImage(saved, anchorArea)) {
                                        Toast.makeText(ctx, ctx.getString(R.string.editor_coach_pasted), Toast.LENGTH_SHORT).show()
                                    }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    val pasteText = sol.toPasteText()
                                    if (onInsertAnswerText(pasteText, anchorArea)) {
                                        Toast.makeText(ctx, ctx.getString(R.string.editor_coach_pasted), Toast.LENGTH_SHORT).show()
                                    }
                                } finally {
                                    coach.insertingSolutionImage = false
                                }
                            }
                        } else {
                            val pasteText = sol.toPasteText()
                            if (onInsertAnswerText(pasteText, anchorArea)) {
                                Toast.makeText(ctx, ctx.getString(R.string.editor_coach_pasted), Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                    onPasteEditableText = {
                        val pasteText = sol.toPasteText()
                        if (onInsertAnswerText(pasteText, anchorArea)) {
                            Toast.makeText(ctx, ctx.getString(R.string.editor_coach_pasted), Toast.LENGTH_SHORT).show()
                        }
                    },
                    onDismiss = { coach.solveCardDismissed = true },
                )
            }
            InkAction.VISUAL -> {
                val diag = activeDiagram ?: return@Box
                CoachVisualResultCard(
                    diagram = diag,
                    inserting = coach.insertingDiagram,
                    onDragDelta = onDragDelta,
                    onDragEnd = onDragDone,
                    onInsertToPage = {
                        if (coach.insertingDiagram) return@CoachVisualResultCard
                        coach.insertingDiagram = true
                        scope.launch {
                            try {
                                val saved = withContext(Dispatchers.IO) {
                                    saveCoachDiagramPng(diag, ctx.filesDir)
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
            InkAction.HINT, InkAction.NEXT_STEP -> {
                val ov = hintOverlay ?: return@Box
                CoachHintFallbackSheet(
                    action = activeCardAction,
                    overlay = ov,
                    currentLevel = hintCur,
                    maxLevel = hintMax,
                    initialScrollPx = coach.cardScrollPx[activeCardAction] ?: 0,
                    onScrollChanged = { coach.cardScrollPx[activeCardAction] = it },
                    maxBodyHeight = maxBodyHeightDp,
                    compact = compactChrome,
                    scanning = coach.scanning,
                    notice = coach.scanNotice ?: when {
                        coach.retryScan && (coach.error != null || coach.needsReview != null) -> "仍是上次提示 · 可重试"
                        validReport.incomplete -> "回复未完整 · 已保留已收到的内容"
                        else -> null
                    },
                    onScan = {
                        // Starting a new round must not choose the opposite side
                        // just because the reply is now shorter than the last one.
                        if (coach.cardCustomPosFrac == null) {
                            coach.cardCustomPosFrac = CoachCanvasLayout.toCustomPosFrac(
                                clampedX, clampedY, containerW, containerH, cardW, cardH, marginPx
                            )
                        }
                        coach.continueScan(page, view, overlayOrigin, scope)
                    },
                    onDragDelta = onDragDelta,
                    onDragEnd = onDragDone,
                    onNextLevel = { coach.advanceHintLevel(reportVersion, activeCardAction, ov.box.step, hintMax) },
                    onDismiss = {
                        if (coach.retryScan) coach.cancelRunning()
                        coach.hintSideSheetDismissed = true
                        coach.hintCardExpanded = false
                    },
                )
            }
            InkAction.CHECK -> {
                CoachCheckInspectorCard(
                    report = validReport,
                    currentVersion = current,
                    selectedStep = coach.selectedCheckStep,
                    stale = checkStale,
                    initialScrollPx = coach.cardScrollPx[InkAction.CHECK] ?: 0,
                    onScrollChanged = { coach.cardScrollPx[InkAction.CHECK] = it },
                    maxBodyHeight = maxBodyHeightDp,
                    onDragDelta = onDragDelta,
                    onDragEnd = onDragDone,
                    onSelectStep = { step ->
                        coach.selectedCheckStep = step
                        coach.focusedStep = step
                        val box = validReport.overlays.firstOrNull { it.box.step == step && !it.box.regionOnly }?.box?.bounds
                        if (box != null) {
                            val vis = computeVisibleDocRect(view, overlayOrigin, containerSize)
                            val alreadyVisible = vis != null &&
                                box.left >= vis.left + 0.03f &&
                                box.right <= vis.right - 0.03f &&
                                box.top >= vis.top + 0.03f &&
                                box.bottom <= vis.bottom - 0.03f
                            if (!alreadyVisible) {
                                view?.panToFraction((box.left + box.right) * 0.5f, (box.top + box.bottom) * 0.5f)
                                coach.bumpViewport()
                            }
                        }
                    },
                    onDismiss = { coach.detailDialogOpen = false },
                )
            }
        }
    }
}

@Composable
private fun CoachCardDragHeader(
    onDragDelta: (Offset) -> Unit,
    onDragEnd: () -> Unit,
    content: @Composable RowScope.() -> Unit,
) {
    val latestDelta by rememberUpdatedState(onDragDelta)
    val latestEnd by rememberUpdatedState(onDragEnd)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("coach-card-drag-handle")
            .pointerInput(Unit) {
                detectDragGestures(
                    onDragEnd = { latestEnd() },
                    onDragCancel = { latestEnd() },
                ) { change, dragAmount ->
                    change.consume()
                    latestDelta(dragAmount)
                }
            },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(
            Modifier
                .padding(top = 2.dp)
                .width(34.dp)
                .height(4.dp)
                .background(ChromeLine.copy(alpha = 0.9f), RoundedCornerShape(99.dp)),
        )
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            content = content,
        )
    }
}

@Composable
private fun CoachSolveResultCard(
    narrow: Boolean,
    solution: InkSolution,
    stem: String = "",
    incomplete: Boolean = false,
    complexMath: Boolean = false,
    insertingImage: Boolean = false,
    initialScrollPx: Int = 0,
    onScrollChanged: (Int) -> Unit = {},
    maxBodyHeight: androidx.compose.ui.unit.Dp = 260.dp,
    compact: Boolean = false,
    onFoldMini: (() -> Unit)? = null,
    onDragDelta: (Offset) -> Unit = {},
    onDragEnd: () -> Unit = {},
    onCopySolution: () -> Unit = {},
    onPasteToPage: () -> Unit,
    onPasteEditableText: () -> Unit = onPasteToPage,
    onDismiss: () -> Unit,
) {
    var showStem by remember(stem) { mutableStateOf(false) }
    val bodyScroll = rememberScrollState(initial = initialScrollPx)
    LaunchedEffect(bodyScroll.value) { onScrollChanged(bodyScroll.value) }
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("coach-solve-card"),
        shape = RoundedCornerShape(if (compact) 14.dp else 16.dp),
        color = FolioColors.Surface.copy(alpha = 0.98f),
        border = BorderStroke(1.dp, ChromeLine),
        shadowElevation = 6.dp,
    ) {
        Column(
            Modifier.padding(horizontal = if (compact) 10.dp else 12.dp, vertical = if (compact) 6.dp else 12.dp),
            verticalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 8.dp),
        ) {
            CoachCardDragHeader(onDragDelta = onDragDelta, onDragEnd = onDragEnd) {
                Box(Modifier.size(if (compact) 7.dp else 8.dp).background(FolioColors.SageStrong, CircleShape))
                CoachFormulaText(
                    solution.title.ifBlank { "直接解答" },
                    fontSize = if (compact) 12.5.sp else 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = FolioColors.Ink,
                    modifier = Modifier.weight(1f),
                    maxLines = if (compact) 1 else 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!compact && stem.isNotBlank() && stem != solution.title) {
                    SlimLink(if (showStem) "隐题干" else "核题干", color = FolioColors.Selection) { showStem = !showStem }
                }
                if (compact) {
                    SlimLink(if (insertingImage) "贴入中" else "贴页", tag = "coach-paste-solution-btn", color = FolioColors.SageStrong) {
                        if (!insertingImage) onPasteToPage()
                    }
                }
                SlimLink("复制", tag = "coach-copy-solution-btn", color = FolioColors.Selection, click = onCopySolution)
                if (onFoldMini != null) {
                    SlimLink("收小", color = FolioColors.Muted, click = onFoldMini)
                }
                SlimLink("收起", tag = "coach-solve-dismiss-btn", color = FolioColors.Muted, click = onDismiss)
            }
            if (showStem && stem.isNotBlank()) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = FolioColors.Background,
                    border = BorderStroke(1.dp, ChromeLine),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    CoachFormulaText(
                        "识别题干：$stem",
                        fontSize = 11.5.sp,
                        color = FolioColors.Muted,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                    )
                }
            }
            Column(
                Modifier
                    .heightIn(max = maxBodyHeight)
                    .verticalScroll(bodyScroll)
                    .testTag("coach-solve-scroll"),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                solution.steps.forEachIndexed { idx, step ->
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = FolioColors.SurfaceRaised,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(Modifier.padding(horizontal = 10.dp, vertical = 7.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (step.title.isNotBlank()) {
                                CoachFormulaText(
                                    "${idx + 1}. ${step.title}",
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = FolioColors.Ink,
                                )
                            }
                            CoachFormulaText(
                                if (step.title.isBlank()) "${idx + 1}. ${step.content}" else step.content,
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
                if (incomplete) {
                    Text(
                        "回复未完整 · 已保留已收到的部分，可点击重试补充",
                        fontSize = 11.sp,
                        color = FolioColors.Attention,
                        modifier = Modifier.testTag("coach-solve-incomplete-notice"),
                    )
                }
            }
            if (!compact) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (complexMath) {
                        OutlinedButton(
                            onClick = onPasteEditableText,
                            enabled = !insertingImage,
                            contentPadding = PaddingValues(horizontal = 11.dp, vertical = 4.dp),
                            modifier = Modifier.height(34.dp).testTag("coach-paste-solution-text-btn"),
                        ) {
                            Text(if (narrow) "贴文字" else "贴为可编辑文字", fontSize = 12.sp, color = FolioColors.Ink)
                        }
                    }
                    Button(
                        onClick = onPasteToPage,
                        enabled = !insertingImage,
                        colors = ButtonDefaults.buttonColors(containerColor = FolioColors.SageStrong, contentColor = FolioColors.OnAccent),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                        modifier = Modifier.height(34.dp).testTag("coach-paste-solution-btn"),
                    ) {
                        Text(
                            when {
                                insertingImage -> "排版贴入中…"
                                complexMath && narrow -> "保真贴入"
                                complexMath -> "保真贴到页面"
                                else -> "贴到页面"
                            },
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CoachVisualResultCard(
    diagram: InkDiagram,
    inserting: Boolean,
    onDragDelta: (Offset) -> Unit = {},
    onDragEnd: () -> Unit = {},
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
            .fillMaxWidth()
            .testTag("coach-visual-card"),
        shape = RoundedCornerShape(16.dp),
        color = FolioColors.Surface.copy(alpha = 0.97f),
        border = BorderStroke(1.dp, ChromeLine),
        shadowElevation = 6.dp,
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            CoachCardDragHeader(onDragDelta = onDragDelta, onDragEnd = onDragEnd) {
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
    initialScrollPx: Int = 0,
    onScrollChanged: (Int) -> Unit = {},
    maxBodyHeight: androidx.compose.ui.unit.Dp = 250.dp,
    compact: Boolean = false,
    onScan: () -> Unit,
    scanning: Boolean,
    notice: String?,
    onDragDelta: (Offset) -> Unit = {},
    onDragEnd: () -> Unit = {},
    onNextLevel: () -> Unit,
    onDismiss: () -> Unit,
) {
    val accent = if (action == InkAction.NEXT_STEP) FolioColors.Selection else FolioColors.SageText
    val curStage = overlay.hintStageAt(currentLevel)
    val hintScroll = key(overlay) { rememberScrollState(initial = initialScrollPx) }
    LaunchedEffect(hintScroll.value) { onScrollChanged(hintScroll.value) }
    var lastAutoLevel by remember(overlay, action) {
        mutableStateOf(if (initialScrollPx == 0 && currentLevel > 1) 1 else currentLevel)
    }
    LaunchedEffect(hintScroll, currentLevel) {
        if (currentLevel > lastAutoLevel) {
            lastAutoLevel = currentLevel
            hintScroll.animateScrollTo(hintScroll.maxValue)
        }
    }
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("coach-hint-fallback-sheet"),
        shape = RoundedCornerShape(if (compact) 14.dp else 16.dp),
        color = FolioColors.Surface.copy(alpha = 0.98f),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.42f)),
        shadowElevation = 6.dp,
    ) {
        Column(
            Modifier.padding(horizontal = if (compact) 10.dp else 12.dp, vertical = if (compact) 6.dp else 12.dp),
            verticalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 8.dp),
        ) {
            CoachCardDragHeader(onDragDelta = onDragDelta, onDragEnd = onDragEnd) {
                Box(Modifier.size(if (compact) 7.dp else 8.dp).background(accent, CircleShape))
                Text(
                    if (action == InkAction.NEXT_STEP) "下一步引导" else "分步提示 · $curStage",
                    fontSize = if (compact) 12.5.sp else 13.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = FolioColors.Ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text("$currentLevel/$maxLevel", fontSize = 11.sp, color = FolioColors.Muted)
                SlimLink("收起", tag = "coach-close-hints", color = FolioColors.Muted, click = onDismiss)
            }
            // Measure the action bar first, then scroll only the guidance.
            Column(
                Modifier
                    .weight(1f, fill = false)
                    .heightIn(max = maxBodyHeight)
                    .verticalScroll(hintScroll),
                verticalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 6.dp),
            ) {
                for (lv in 1..currentLevel) {
                    val hintLine = overlay.hintAt(lv)
                    val stage = if (action == InkAction.NEXT_STEP) "" else " · " + overlay.hintStageAt(lv)
                    val isCurrent = lv == currentLevel
                    Surface(
                        shape = RoundedCornerShape(if (compact) 8.dp else 10.dp),
                        color = if (isCurrent) FolioColors.AccentSoft else FolioColors.SurfaceRaised,
                        border = if (isCurrent) BorderStroke(1.dp, accent.copy(alpha = 0.35f)) else null,
                        modifier = Modifier.fillMaxWidth().testTag("coach-hint-level-$lv"),
                    ) {
                        Row(Modifier.fillMaxWidth()) {
                            if (isCurrent) {
                                Box(
                                    Modifier
                                        .width(3.dp)
                                        .heightIn(min = if (compact) 28.dp else 38.dp)
                                        .background(accent, RoundedCornerShape(topStart = 8.dp, bottomStart = 8.dp)),
                                )
                            }
                            Column(
                                Modifier.padding(horizontal = if (compact) 8.dp else 10.dp, vertical = if (compact) 5.dp else 7.dp),
                                verticalArrangement = Arrangement.spacedBy(if (compact) 1.5.dp else 3.dp),
                            ) {
                                Text(
                                    "第 $lv 步$stage",
                                    fontSize = if (compact) 10.5.sp else 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (isCurrent) accent else FolioColors.Muted,
                                )
                                CoachFormulaText(
                                    glueOrphanTail(hintLine),
                                    fontSize = if (compact) 12.sp else 12.5.sp,
                                    color = FolioColors.Ink,
                                    lineHeight = if (compact) 17.5.sp else 20.sp,
                                )
                            }
                        }
                    }
                }
            }
            if (notice != null) {
                Text(notice, color = FolioColors.Muted, fontSize = 11.sp, lineHeight = 15.sp,
                    modifier = Modifier.testTag("coach-scan-notice"))
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                if (currentLevel < maxLevel) {
                    OutlinedButton(onClick = onNextLevel, enabled = !scanning,
                        contentPadding = PaddingValues(horizontal = 2.dp),
                        modifier = Modifier.weight(1f).heightIn(min = 36.dp).testTag("coach-sheet-next-level")) {
                        Text("看第${currentLevel + 1}步", fontSize = 12.sp, color = accent)
                    }
                }
                Button(onClick = onScan, enabled = !scanning,
                    colors = ButtonDefaults.buttonColors(containerColor = accent, contentColor = FolioColors.OnAccent),
                    contentPadding = PaddingValues(horizontal = 2.dp),
                    modifier = Modifier.weight(1f).heightIn(min = 36.dp).testTag("coach-continue-scan")) {
                    Text(if (scanning) "读取中…" else "继续扫屏", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

/**
 * Non-blocking dockable editorial inspector card for CHECK mode (replaces blocking AlertDialog).
 * Provides:
 * - Error-by-error stepper so overlapping errors at the same position can be inspected cleanly one by one.
 * - Distinct First Error vs Independent Error vs weakened Consequence hierarchy.
 * - Honest verdict & evidence display for VERIFIED / UNANSWERED / INSUFFICIENT without false green checkmarks.
 */
internal fun glueOrphanTail(raw: String): String {
    // Prevent a trailing 1-3 char variable/symbol + period (e.g. "求 y。" or "行列式 D_n。") from breaking onto an orphan line.
    val trimmed = raw.trimEnd()
    if (trimmed.length < 6) return raw
    val m = Regex("""([\u4e00-\u9fff])\s*(\\\([^)]{1,8}\\\)|[A-Za-z][A-Za-z0-9_{}^]{0,5})([。？！.,!?]?)$""").find(trimmed)
        ?: return raw
    val prefix = trimmed.substring(0, m.range.first)
    val cjk = m.groupValues[1]
    val sym = m.groupValues[2]
    val punct = m.groupValues[3]
    return "$prefix$cjk\u2060$sym\u2060$punct"
}

@Composable
private fun CoachCheckInspectorCard(
    report: InkReport,
    currentVersion: InkVersion,
    selectedStep: Int?,
    stale: Boolean,
    initialScrollPx: Int = 0,
    onScrollChanged: (Int) -> Unit = {},
    maxBodyHeight: androidx.compose.ui.unit.Dp = 260.dp,
    onDragDelta: (Offset) -> Unit = {},
    onDragEnd: () -> Unit = {},
    onSelectStep: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val archive = report.archive
    val first = report.firstError
    val state = report.checkState ?: InkCheckState.INSUFFICIENT
    val canPass = report.canShowPass(currentVersion)
    val ordered = remember(report) {
        report.independentErrors + report.overlays.filter { it.dependsOnStep != null }.sortedBy { it.box.step }
    }
    val activeIdx = remember(ordered, selectedStep) {
        if (ordered.isEmpty()) -1
        else ordered.indexOfFirst { it.box.step == selectedStep }.takeIf { it >= 0 } ?: 0
    }
    val firstLocated = first?.takeIf { !it.box.regionOnly }
    val titleText = when {
        firstLocated != null -> "检查纠错详情 · 优先修正第 ${firstLocated.box.step} 处"
        first != null -> "检查纠错详情 · 参考批注（未定位具体行）"
        canPass -> "检查纠错详情 · AI 已核对所示作答"
        state == InkCheckState.UNANSWERED -> "检查纠错详情 · 还没看到作答"
        else -> "检查纠错详情 · 核验不足"
    }
    val dotColor = when {
        firstLocated != null -> FolioColors.DangerStrong
        first != null -> FolioColors.Attention
        canPass -> FolioColors.Online
        state == InkCheckState.UNANSWERED -> FolioColors.Muted
        else -> FolioColors.Attention
    }
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("coach-check-card"),
        shape = RoundedCornerShape(16.dp),
        color = FolioColors.Surface.copy(alpha = 0.98f),
        border = BorderStroke(1.dp, ChromeLine),
        shadowElevation = 6.dp,
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            CoachCardDragHeader(onDragDelta = onDragDelta, onDragEnd = onDragEnd) {
                Box(Modifier.size(8.dp).background(dotColor, CircleShape))
                Text(
                    titleText,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = FolioColors.Ink,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                SlimLink("关闭", tag = "coach-check-close-btn", color = FolioColors.Muted, click = onDismiss)
            }

            if (report.incomplete) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = FolioColors.WarningContainer,
                    modifier = Modifier.fillMaxWidth().testTag("coach-check-incomplete-notice"),
                ) {
                    Text(
                        "回复未完整 · 已保留已收到的内容供参考，未自动判分或归档。",
                        fontSize = 11.5.sp,
                        color = FolioColors.Ink,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                    )
                }
            }
            if (stale) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = FolioColors.WarningContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        "笔迹已修改，以下为上次检查参考；请点击「重新检查」核对当前内容。",
                        fontSize = 11.5.sp,
                        color = FolioColors.Ink,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                    )
                }
            }

            // Overlapping / multi-error stepper bar: keep step chips horizontally scrollable while
            // pinning 上一处 / 下一处 cleanly outside the scroll track so labels never clip on narrow cards.
            if (ordered.size > 1) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(
                        Modifier
                            .weight(1f)
                            .horizontalScroll(rememberScrollState()),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        ordered.forEachIndexed { idx, item ->
                            val isDep = item.dependsOnStep != null
                            val picked = idx == activeIdx
                            val chipAccent = if (isDep) FolioColors.Attention else FolioColors.DangerStrong
                            Surface(
                                modifier = Modifier
                                    .height(26.dp)
                                    .testTag("coach-check-step-chip-${item.box.step}")
                                    .clickable { onSelectStep(item.box.step) },
                                shape = RoundedCornerShape(99.dp),
                                color = if (picked) chipAccent else FolioColors.SurfaceRaised,
                                border = BorderStroke(1.dp, chipAccent.copy(alpha = if (picked) 1f else 0.4f)),
                            ) {
                                Box(Modifier.padding(horizontal = 8.dp), contentAlignment = Alignment.Center) {
                                    Text(
                                        if (isDep) "↳ 沿用${item.dependsOnStep}" else "第 ${item.box.step} 处",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (picked) FolioColors.Surface else chipAccent,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        SlimLink("上一处", tag = "coach-check-prev-btn", color = FolioColors.Selection) {
                            val prev = if (activeIdx <= 0) ordered.lastIndex else activeIdx - 1
                            onSelectStep(ordered[prev].box.step)
                        }
                        SlimLink("下一处", tag = "coach-check-next-btn", color = FolioColors.Selection) {
                            val next = (activeIdx + 1) % ordered.size
                            onSelectStep(ordered[next].box.step)
                        }
                    }
                }
            }

            val detailScroll = rememberScrollState(initial = initialScrollPx)
            LaunchedEffect(detailScroll.value) { onScrollChanged(detailScroll.value) }
            val itemOffsets = remember(ordered) { mutableMapOf<Int, Int>() }
            var lastAutoScrollStep by remember(report) { mutableStateOf(selectedStep) }
            LaunchedEffect(activeIdx) {
                if (activeIdx >= 0 && selectedStep != lastAutoScrollStep) {
                    lastAutoScrollStep = selectedStep
                    itemOffsets[activeIdx]?.let { targetY ->
                        detailScroll.animateScrollTo(targetY.coerceAtLeast(0))
                    }
                }
            }

            Column(
                Modifier
                    .heightIn(max = maxBodyHeight)
                    .verticalScroll(detailScroll),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (archive != null && (archive.problemType.isNotBlank() || archive.summary.isNotBlank())) {
                    CoachFormulaText(
                        listOf(archive.problemType, archive.summary).filter { it.isNotBlank() }.joinToString(" · "),
                        color = FolioColors.Ink,
                        fontSize = 12.sp,
                    )
                    if (archive.mistakeTags.isNotEmpty()) {
                        Text(
                            "独立错因：${archive.mistakeTags.joinToString(" · ")}",
                            fontSize = 11.5.sp,
                            color = FolioColors.Muted,
                        )
                    }
                }

                val evidence = report.check?.evidence?.trim().orEmpty()
                if (evidence.isNotBlank()) {
                    Surface(
                        shape = RoundedCornerShape(9.dp),
                        color = FolioColors.Background,
                        border = BorderStroke(1.dp, ChromeLine),
                        modifier = Modifier.fillMaxWidth().testTag("coach-check-evidence"),
                    ) {
                        Column(Modifier.padding(horizontal = 9.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(if(report.reference.isNotBlank())"模型回答 · 仅供核对" else "核对依据", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = FolioColors.Muted)
                            CoachFormulaText(evidence, fontSize = 11.5.sp, color = FolioColors.Ink, lineHeight = 18.sp)
                        }
                    }
                }

                ordered.forEachIndexed { idx, item ->
                    val isDep = item.dependsOnStep != null
                    val isUnlocated = item.box.regionOnly
                    val isFirst = !isUnlocated && firstLocated != null && item.box.step == firstLocated.box.step
                    val isPicked = idx == activeIdx
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = when {
                            isDep || isUnlocated -> FolioColors.WarningContainer.copy(alpha = if (isPicked) 0.92f else 0.62f)
                            isFirst -> FolioColors.DangerContainer
                            else -> FolioColors.SurfaceRaised
                        },
                        border = BorderStroke(
                            width = if (isPicked) 1.5.dp else 1.dp,
                            color = (if (isDep || isUnlocated) FolioColors.Attention else FolioColors.DangerStrong)
                                .copy(alpha = if (isPicked) 0.85f else if (isDep || isUnlocated) 0.28f else 0.35f),
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .onGloballyPositioned { coords ->
                                itemOffsets[idx] = coords.positionInParent().y.roundToInt()
                            }
                            .testTag("coach-detail-item-${item.box.step}")
                            .clickable { onSelectStep(item.box.step) },
                    ) {
                        Column(
                            Modifier.padding(horizontal = 10.dp, vertical = if (isDep) 6.dp else 8.dp),
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            val head = when {
                                isDep -> "第 ${item.box.step} 处 · 连带受第 ${item.dependsOnStep} 处影响"
                                isUnlocated -> {
                                    val tag = item.knowledgeTag.takeIf { it.isNotBlank() }?.let { "（$it）" }.orEmpty()
                                    "参考批注 · ${item.shortTip}$tag"
                                }
                                isFirst -> {
                                    val tag = item.knowledgeTag.takeIf { it.isNotBlank() }?.let { "（$it）" }.orEmpty()
                                    "首发错因 · 第 ${item.box.step} 处 · ${item.shortTip}$tag"
                                }
                                else -> {
                                    val tag = item.knowledgeTag.takeIf { it.isNotBlank() }?.let { "（$it）" }.orEmpty()
                                    "第 ${item.box.step} 处 · ${item.shortTip}$tag"
                                }
                            }
                            CoachFormulaText(
                                head,
                                fontSize = if (isDep) 11.5.sp else 12.5.sp,
                                fontWeight = if (isDep) FontWeight.Medium else FontWeight.SemiBold,
                                color = if (isDep) FolioColors.Muted else if (isUnlocated) FolioColors.Ink else FolioColors.OnDangerContainer,
                            )
                            item.guide?.takeIf { it.isNotBlank() }?.let { g ->
                                CoachFormulaText("引导思路：$g", fontSize = 12.sp, color = FolioColors.Ink)
                            }
                            if (item.detail.isNotBlank() && (!isDep || isPicked)) {
                                CoachFormulaText(item.detail, fontSize = 12.sp, color = FolioColors.Ink, lineHeight = 19.sp)
                            }
                        }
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
            Modifier.then(if (testTag == "coach-context-strip") Modifier.horizontalScroll(rememberScrollState()) else Modifier)
                .padding(horizontal = 10.dp, vertical = 4.dp),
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
                if (coach.currentPractice() != null) "检查这道练习的发送范围" else "确认发送 · $modeTitle",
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
                    if (coach.currentPractice() != null)
                        "将发送练习题干和下图，消耗 1 次看图。若带上其他笔记，请重框本题作答。"
                    else "请核对下方实际发送的纸面范围。引导与检查会跟随同栏补写。若漏行或带入邻题，请重框，这次只发送新框内的内容。发送可能计费。",
                    fontSize = 12.sp,
                    color = FolioColors.Muted,
                )
                coach.rangeNotice?.let { Text(it, fontSize = 12.sp, color = FolioColors.SageText) }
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
    fun visibleText(): String {
        val frame = view?.let(coach::frame) ?: return ""
        val area = (frame.resolve(coach.answerArea) as? AreaResolution.Ready)?.area ?: return ""
        val layers = page.layers.filter { it.visible }.mapTo(hashSetOf()) { it.id }
        val paint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG)
        return page.texts.asSequence().filter { it.layerId in layers && it.kind == "plain" }.filter { text ->
            val rows = mutableListOf<InkRect>()
            measureCoachText(text,frame.aspect,paint,rows::add)
            rows.isNotEmpty() && rows.all { row ->
                row.clip(area) == row && page.blocks.none { b -> b.layerId in layers && b.width > 0 && b.height > 0 &&
                    row.clip(InkRect(b.x,b.y,b.x+b.width,b.y+b.height)) != null }
            }
        }.map { it.text.trim() }.joinToString("\n").take(600)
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
                    if (page.texts.isNotEmpty()) {
                        OutlinedButton(
                            onClick = { visibleText().takeIf { it.isNotBlank() }?.let { draft = it } },
                            modifier = Modifier.weight(1f).testTag("coach-use-page-text-btn"),
                        ) { Text("用可见文字", fontSize = 12.sp) }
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
        val clamped = coach.frame(view)?.selection(rect,origin)
        if (clamped == null || page.id != coach.activePageId) {
            Toast.makeText(ctx, "请在当前可见纸面内重新框选", Toast.LENGTH_SHORT).show()
            start = null; end = null
            return
        }
        coach.setArea(clamped, practiceAnswer = coach.pendingAction != null)
        coach.selecting = null
        val next = coach.pendingAction
        coach.pendingAction = null
        if (next != null) coach.trigger(next, page, view, origin, scope, exactSelection = true)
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
                .pointerInput(kind, extent, view, page.id, origin) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        down.consume()
                        val a = Offset(
                            down.position.x.coerceIn(0f, extent.x.coerceAtLeast(1f)),
                            down.position.y.coerceIn(0f, extent.y.coerceAtLeast(1f)),
                        )
                        start = a
                        end = a
                        var lastPos = a
                        var cancelled = false
                        val pointerId = down.id
                        while (true) {
                            val event = awaitPointerEvent()
                            // Cancel selection cleanly if a second finger joins (e.g. accidental palm/pinch).
                            if (event.changes.count { it.pressed } > 1) {
                                cancelled = true
                                event.changes.forEach { it.consume() }
                                break
                            }
                            val change = event.changes.firstOrNull { it.id == pointerId } ?: run {
                                cancelled = true
                                break
                            }
                            // Pointer cancel delivers !pressed without a normal Release event or already consumed.
                            if (!change.pressed && event.type != PointerEventType.Release) {
                                cancelled = true
                                break
                            }
                            lastPos = Offset(
                                change.position.x.coerceIn(0f, extent.x.coerceAtLeast(1f)),
                                change.position.y.coerceIn(0f, extent.y.coerceAtLeast(1f)),
                            )
                            end = lastPos
                            change.consume()
                            if (!change.pressed) break
                        }
                        if (cancelled) {
                            start = null
                            end = null
                        } else {
                            finishSelection(a, lastPos)
                        }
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
