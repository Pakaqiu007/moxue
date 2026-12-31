package com.allient.folio

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path as AndroidPath
import android.graphics.RectF
import android.os.SystemClock
import android.text.StaticLayout
import android.text.TextPaint
import android.view.View
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.toArgb
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Skydive document-space frozen paper annotation painter (adapted from xnotes-pilot PilotPainter
 * for original Moxue's full 5-mode Ink Coach).
 *
 * Key guarantees:
 * 1. All geometry (target boxes, hand-drawn circles/underlines/brackets/checkmarks, curved leader
 *    arrows, bubble rects, and StaticLayout math text) is computed ONCE in canonical document
 *    reference space ([REF_WIDTH] x [refHeight]) when a report or hint level changes.
 * 2. Drawn directly inside [InkCanvasView.onDraw] under the page's real transform matrix
 *    (panX, panY, zoomValue) — same frame, zero Compose recomposition, <= 1px anchor lock,
 *    and automatic synchronization with Scroll-layout graphicsLayer pinch & fling.
 * 3. Strictly proportional scaling: font size, 2D fractions/radicals, stroke widths, arrow heads,
 *    padding, and corner radii all scale uniformly with the paper at 50%, 100%, 200%, 500%.
 * 4. Continuing to write never re-layouts, rewinds animation, flickers, or erases active cues.
 */
internal class SkydiveCoachPainter {

    internal data class FrozenTextLine(
        val layout: StaticLayout,
        val paint: TextPaint,
        val isPrimary: Boolean,
        val offsetY: Float,
    )

    internal data class FrozenOverflowMark(
        val step: Int,
        val tone: PaperTone,
        val targetRectRef: RectF,
        val pathRef: AndroidPath?,
    )

    internal data class FrozenAnnotationItem(
        val step: Int,
        val side: String,
        val compact: Boolean,
        val tone: PaperTone,
        val mark: InkMark,
        val span: InkSpan,
        val dependsOnStep: Int?,
        val docNoteRect: InkRect,
        val docTargetRect: InkRect,
        val noteRectRef: RectF,
        val targetRectRef: RectF,
        val markPathRef: AndroidPath?,
        val arrowPathRef: AndroidPath?,
        val textLines: List<FrozenTextLine>,
        val compactPaint: TextPaint?,
        val compactGlyph: String,
        val allLines: List<String>,
        val visibleText: String,
    )

    internal data class FrozenScene(
        val refHeight: Float,
        val items: List<FrozenAnnotationItem>,
        val overflowSteps: List<Int>,
        val overflowMarks: List<FrozenOverflowMark>,
    )

    private data class LayoutSignature(
        val report: InkReport?,
        val review: ReviewPromptState?,
        val hintLevels: List<Pair<Int, Int>>,
        val stepCount: Int,
        val aspectMillis: Int,
        val infiniteCanvas: Boolean,
    )

    private var signature: LayoutSignature? = null
    private var scene: FrozenScene? = null

    /** Current boxed region in document space, drawn natively in-frame when not collapsed. */
    @Volatile var answerArea: InkRect? = null
        private set
    @Volatile var collapsed: Boolean = false
        private set
    @Volatile var open: Boolean = false
        private set

    // Draw-in animation state driven natively on the host View (never rewound on edit/zoom/pan).
    private var animReportRef: Any? = null
    private var animStartMs: Long = 0L
    private var animEnabled: Boolean = false

    // Reused paints (zero allocations during onDraw).
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val dashEffect = DashPathEffect(floatArrayOf(8f * REF_DP, 6f * REF_DP), 0f)
    private val areaDashEffect = DashPathEffect(floatArrayOf(10f * REF_DP, 7f * REF_DP), 0f)
    private val scratchRect = RectF()
    private val scratchPath = AndroidPath()

    val currentScene: FrozenScene? get() = scene

    fun clear() {
        signature = null
        scene = null
        animReportRef = null
        animStartMs = 0L
        answerArea = null
    }

    /**
     * Synchronizes frozen document-space geometry ONLY when report, review, hint levels, or page
     * aspect actually change. Zooming, panning, scrolling, and continuing to write are instant
     * no-ops that never re-measure or re-layout.
     *
     * Returns true if the visual state changed and the host [InkCanvasView] should invalidate.
     */
    fun sync(
        context: Context,
        coach: InkCoachState,
        page: NotebookPage?,
        aspect: Float,
        infiniteCanvas: Boolean,
    ): Boolean {
        val wasOpen = open
        val wasCollapsed = collapsed
        val prevArea = answerArea

        open = coach.open
        collapsed = coach.collapsed
        answerArea = if (coach.open && !coach.collapsed) coach.answerArea else null

        if (!coach.open) {
            val hadScene = scene != null
            if (hadScene || wasOpen || prevArea != null) {
                clear()
                open = false
                return true
            }
            return false
        }

        val current = coach.currentVersion()
        val activeReport = coach.report?.takeIf { it.version.question == current.question }
        val reportVersion = activeReport?.version ?: current
        val activeReview = coach.needsReview?.takeIf { it.review.version == current }
        val activeHintAction = activeReport?.action?.takeIf { it == InkAction.HINT || it == InkAction.NEXT_STEP }

        val hintLevels = if (activeReport != null && activeHintAction != null) {
            activeReport.overlays.map { o ->
                o.box.step to coach.hintLevelFor(reportVersion, activeHintAction, o.box.step, o.hintCount.coerceAtLeast(1))
            }
        } else emptyList()

        val safeAspect = aspect.takeIf { it.isFinite() && it > 0.1f }?.coerceIn(0.3f, 4.0f) ?: 1.4f
        val nextSig = LayoutSignature(
            report = activeReport,
            review = activeReview,
            hintLevels = hintLevels,
            stepCount = coach.sheetSteps.size,
            aspectMillis = (safeAspect * 1000f).roundToInt(),
            infiniteCanvas = infiniteCanvas,
        )

        val areaChanged = prevArea != answerArea || wasCollapsed != collapsed || wasOpen != open
        if (nextSig == signature) return areaChanged

        // Trigger draw-in animation ONLY when a genuinely new report/review arrives.
        val animKey: Any? = activeReport ?: activeReview
        if (animKey !== animReportRef) {
            animReportRef = animKey
            animEnabled = animKey != null && !animationsDisabled(context)
            animStartMs = if (animEnabled) SystemClock.uptimeMillis() else 0L
        }

        signature = nextSig
        if (activeReport == null && activeReview == null) {
            scene = null
            return true
        }

        scene = buildFrozenScene(
            context = context,
            coach = coach,
            page = page,
            activeReport = activeReport,
            activeReview = activeReview,
            reportVersion = reportVersion,
            activeHintAction = activeHintAction,
            aspect = safeAspect,
            infiniteCanvas = infiniteCanvas,
        )
        return true
    }

    private fun buildFrozenScene(
        context: Context,
        coach: InkCoachState,
        page: NotebookPage?,
        activeReport: InkReport?,
        activeReview: ReviewPromptState?,
        reportVersion: InkVersion,
        activeHintAction: InkAction?,
        aspect: Float,
        infiniteCanvas: Boolean,
    ): FrozenScene {
        val refHeight = REF_WIDTH * aspect
        fun docToRef(rect: InkRect): ScreenRect = ScreenRect(
            rect.left * REF_WIDTH,
            rect.top * refHeight,
            rect.right * REF_WIDTH,
            rect.bottom * refHeight,
        )

        fun refToDoc(rect: ScreenRect): InkRect {
            val l = rect.left / REF_WIDTH
            val t = rect.top / refHeight
            val r = max(rect.right / REF_WIDTH, l + 0.001f)
            val b = max(rect.bottom / refHeight, t + 0.001f)
            return InkRect(l, t, r, b)
        }

        val cues = buildList {
            when {
                activeReview != null && activeReview.review.source == InkReviewSource.ANSWER && activeReview.review.step != null -> {
                    val step = activeReview.review.step
                    add(
                        PaperCue(
                            step = step,
                            mark = InkMark.UNDERLINE,
                            span = InkSpan.WHOLE,
                            primaryLine = "第 $step 步待核对",
                            secondaryLines = listOf(activeReview.review.reason.label),
                            compactGlyph = "?$step",
                            tone = PaperTone.REVIEW,
                            priority = 0,
                        ),
                    )
                }
                activeReport != null && activeHintAction != null && activeReport.overlays.isNotEmpty() -> {
                    val o = activeReport.overlays.first()
                    val maxLv = o.hintCount.coerceIn(1, 4)
                    val curLv = coach.hintLevelFor(reportVersion, activeHintAction, o.box.step, maxLv)
                    val visibleLines = (1..curLv).map { lv -> o.hintAt(lv) }
                    add(
                        PaperCue(
                            step = o.box.step,
                            mark = o.mark,
                            span = o.span,
                            primaryLine = visibleLines.first(),
                            secondaryLines = visibleLines.drop(1),
                            compactGlyph = "?${o.box.step}",
                            tone = if (activeHintAction == InkAction.NEXT_STEP) PaperTone.NEXT_STEP else PaperTone.HINT,
                            priority = 0,
                            hintLevel = curLv,
                            hintMax = maxLv,
                            allowCompact = false,
                        ),
                    )
                }
                activeReport != null && activeReport.action == InkAction.CHECK -> {
                    if (activeReport.overlays.isEmpty()) {
                        add(
                            PaperCue(
                                step = coach.sheetSteps.lastOrNull { it.version == reportVersion }?.step ?: 1,
                                mark = InkMark.ARROW,
                                span = InkSpan.WHOLE,
                                primaryLine = cleanPaperSummary(activeReport.archive?.summary) ?: "检查完成",
                                secondaryLines = emptyList(),
                                compactGlyph = "✓",
                                tone = PaperTone.OK,
                                priority = 0,
                            ),
                        )
                    } else {
                        val firstStep = activeReport.firstError?.box?.step
                        val ordered = activeReport.independentErrors +
                            activeReport.overlays.filter { it.dependsOnStep != null }.sortedBy { it.box.step }
                        ordered.forEachIndexed { idx, o ->
                            val dep = o.dependsOnStep
                            if (dep != null) {
                                add(
                                    PaperCue(
                                        step = o.box.step,
                                        mark = InkMark.BRACKET,
                                        span = InkSpan.WHOLE,
                                        primaryLine = "↳ 受第 $dep 步影响",
                                        secondaryLines = emptyList(),
                                        compactGlyph = "↳$dep",
                                        tone = PaperTone.CONSEQUENCE,
                                        priority = idx + 1,
                                        dependsOnStep = dep,
                                    ),
                                )
                            } else {
                                val isFirst = firstStep != null && o.box.step == firstStep
                                val tipText = (o.guide?.takeIf { it.isNotBlank() } ?: o.shortTip).trim()
                                add(
                                    PaperCue(
                                        step = o.box.step,
                                        mark = o.mark,
                                        span = o.span,
                                        primaryLine = if (isFirst) "首发错因 · $tipText" else tipText,
                                        secondaryLines = emptyList(),
                                        compactGlyph = if (isFirst) "#1" else "!${o.box.step}",
                                        tone = if (isFirst) PaperTone.FIRST_ERROR else PaperTone.ERROR,
                                        priority = if (isFirst) 0 else idx + 1,
                                    ),
                                )
                            }
                        }
                    }
                }
            }
        }

        if (cues.isEmpty()) {
            return FrozenScene(refHeight, emptyList(), emptyList(), emptyList())
        }

        // Map all step boxes strictly in canonical document reference space.
        val boxByStep = mutableMapOf<Int, ScreenRect>()
        coach.sheetSteps.filter { it.version == reportVersion }.forEach { b ->
            boxByStep[b.step] = docToRef(b.bounds)
        }
        activeReport?.overlays?.forEach { o ->
            if (o.box.version == reportVersion) {
                boxByStep[o.box.step] = docToRef(o.box.bounds)
            }
        }
        if (activeReport != null && activeReport.action == InkAction.CHECK && activeReport.overlays.isEmpty()) {
            val stepKey = coach.sheetSteps.lastOrNull { it.version == reportVersion }?.step ?: 1
            if (stepKey !in boxByStep) {
                val anchorDoc = coach.lastUsedArea ?: coach.answerArea ?: InkRect(0.20f, 0.25f, 0.72f, 0.55f)
                boxByStep[stepKey] = docToRef(anchorDoc)
            }
        }

        val allStepRects = mutableListOf<ScreenRect>()
        coach.sheetSteps.filter { it.version == reportVersion }.forEach { b ->
            allStepRects += docToRef(b.bounds)
        }
        val framePad = if (activeReport?.action == InkAction.CHECK) 4f * REF_DP else 0f
        activeReport?.overlays?.forEach { o ->
            if (o.box.version == reportVersion) {
                val r = docToRef(o.box.bounds)
                allStepRects += ScreenRect(r.left - framePad, r.top - framePad, r.right + framePad, r.bottom + framePad)
            }
        }

        val textObstacles = if (page == null) emptyList() else {
            val visibleLayers = page.layers.filter { it.visible }.mapTo(hashSetOf()) { it.id }
            page.texts.filter { it.layerId in visibleLayers && it.text.isNotBlank() }.map { t ->
                val lineCount = t.text.count { it == '\n' } + 1
                val estH = (lineCount * 0.038f).coerceIn(0.035f, 0.22f)
                val estW = t.boxWidth.coerceIn(0.18f, 0.90f)
                docToRef(InkRect(t.x, t.y, t.x + estW, t.y + estH))
            }
        }

        // Layout bounds frozen in canonical document space.
        val layoutPane = if (infiniteCanvas) {
            val area = coach.lastUsedArea ?: coach.answerArea ?: InkRect(0f, 0f, 1f, 1f)
            val base = docToRef(area)
            val padX = max(base.width * 0.30f, 360f)
            val padY = max(base.height * 0.25f, 260f)
            ScreenRect(base.left - padX, base.top - padY, base.right + padX, base.bottom + padY)
        } else {
            val m = 8f * REF_DP
            ScreenRect(m, m, REF_WIDTH - m, refHeight - m)
        }

        val reservedChrome = if (infiniteCanvas) emptyList() else listOf(
            ScreenRect(layoutPane.left, layoutPane.top, layoutPane.right, min(layoutPane.bottom, layoutPane.top + 56f * REF_DP)),
            ScreenRect(layoutPane.left, max(layoutPane.top, layoutPane.bottom - 66f * REF_DP), layoutPane.right, layoutPane.bottom),
        )

        val noteTypeface = PaperInkFonts.noteTypeface(context)
        val maxNoteWidthRef = min(540f, layoutPane.width * 0.44f).roundToInt().coerceAtLeast(180)
        val measurePrimary = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG).apply {
            typeface = noteTypeface
            textSize = PRIMARY_TEXT_REF
            isFakeBoldText = true
        }
        val measureSecondary = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG).apply {
            typeface = noteTypeface
            textSize = SECONDARY_TEXT_REF
        }

        val specs = cues.mapNotNull { cue ->
            val fullBox = boxByStep[cue.step] ?: return@mapNotNull null
            val subBox = spanSubRect(fullBox, cue.span)
            val (w, h) = measureCueBox(
                cue,
                measurePrimary,
                measureSecondary,
                maxNoteWidthRef,
                LINE_GAP_REF,
                BUBBLE_PAD_X_REF,
                BUBBLE_PAD_Y_REF,
            )
            PaperAnnotationSpec(
                step = cue.step,
                fullStepRect = fullBox,
                targetSubRect = subBox,
                mark = cue.mark,
                span = cue.span,
                fullWidth = w,
                fullHeight = h,
                compactWidth = 38f * REF_DP,
                compactHeight = 24f * REF_DP,
                priority = cue.priority,
                allowCompact = cue.allowCompact,
            )
        }

        val obstacles = if (allStepRects.isNotEmpty()) allStepRects else specs.map { it.fullStepRect }
        val layout = layoutPaperAnnotations(
            specs = specs,
            allVisibleSteps = obstacles,
            textObstacles = textObstacles,
            reservedChrome = reservedChrome,
            visiblePane = layoutPane,
            gap = 22f * REF_DP,
            inkClearance = 8f * REF_DP,
        )

        val cueByStep = cues.associateBy { it.step }
        val specByStep = specs.associateBy { it.step }

        val overflowMarks = layout.overflowSteps.mapNotNull { step ->
            val cue = cueByStep[step] ?: return@mapNotNull null
            val spec = specByStep[step] ?: return@mapNotNull null
            val t = spec.targetSubRect
            val pathRef = if (cue.tone == PaperTone.FIRST_ERROR || cue.tone == PaperTone.ERROR || cue.tone == PaperTone.CONSEQUENCE) {
                null
            } else {
                when (spec.mark) {
                    InkMark.CIRCLE -> buildHandCircle(t, spec.step, REF_DP)
                    InkMark.BRACKET -> buildHandBracket(t, "right", spec.span, REF_DP)
                    InkMark.UNDERLINE, InkMark.ARROW -> buildHandUnderline(t, spec.step, wavy = false, doubleStroke = false, dpPx = REF_DP)
                }.asAndroidPath().let(::AndroidPath)
            }
            FrozenOverflowMark(
                step = step,
                tone = cue.tone,
                targetRectRef = RectF(t.left, t.top, t.right, t.bottom),
                pathRef = pathRef,
            )
        }

        val frozenItems = layout.placed.mapNotNull { item ->
            val cue = cueByStep[item.step] ?: return@mapNotNull null
            val inkArgb = toneColor(cue.tone).toArgb()

            val markPathRef = when (cue.tone) {
                PaperTone.OK -> buildHandCheckmark(
                    androidx.compose.ui.geometry.Offset(item.fullStepRect.right + 6f * REF_DP, item.fullStepRect.top),
                    20f * REF_DP,
                ).asAndroidPath().let(::AndroidPath)
                PaperTone.FIRST_ERROR, PaperTone.ERROR, PaperTone.CONSEQUENCE, PaperTone.REVIEW -> null
                PaperTone.HINT, PaperTone.NEXT_STEP -> when (item.mark) {
                    InkMark.UNDERLINE -> buildHandUnderline(item.targetSubRect, item.step, wavy = false, doubleStroke = false, dpPx = REF_DP)
                    InkMark.CIRCLE -> buildHandCircle(item.targetSubRect, item.step, REF_DP)
                    InkMark.BRACKET -> buildHandBracket(item.targetSubRect, item.side, item.span, REF_DP)
                    InkMark.ARROW -> null
                }?.asAndroidPath()?.let(::AndroidPath)
            }

            val arrowPathRef = if (cue.tone == PaperTone.OK) null else {
                buildCurvedLeaderArrow(item.leaderFrom, item.leaderTo, item.step, REF_DP).asAndroidPath().let(::AndroidPath)
            }

            val availW = (item.noteRect.width - BUBBLE_PAD_X_REF * 2f).roundToInt().coerceAtLeast(48)
            val frozenLines = mutableListOf<FrozenTextLine>()
            var compactPaint: TextPaint? = null
            if (item.compact) {
                compactPaint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG).apply {
                    typeface = noteTypeface
                    textSize = PRIMARY_TEXT_REF
                    isFakeBoldText = true
                    color = inkArgb
                }
            } else {
                var cursorY = BUBBLE_PAD_Y_REF
                cue.allLines.forEachIndexed { idx, line ->
                    val isPrimary = idx == 0
                    val tp = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG).apply {
                        typeface = noteTypeface
                        textSize = if (isPrimary) PRIMARY_TEXT_REF else SECONDARY_TEXT_REF
                        isFakeBoldText = isPrimary
                        color = inkArgb
                    }
                    val sl = measureStaticLayout(formatMathSpannable(line), tp, availW)
                    frozenLines += FrozenTextLine(sl, tp, isPrimary, cursorY)
                    cursorY += sl.height + LINE_GAP_REF
                }
            }

            val visibleText = if (item.compact) cue.compactGlyph else cue.allLines.joinToString("\n")
            FrozenAnnotationItem(
                step = item.step,
                side = item.side,
                compact = item.compact,
                tone = cue.tone,
                mark = item.mark,
                span = item.span,
                dependsOnStep = cue.dependsOnStep,
                docNoteRect = refToDoc(item.noteRect),
                docTargetRect = refToDoc(item.targetSubRect),
                noteRectRef = RectF(item.noteRect.left, item.noteRect.top, item.noteRect.right, item.noteRect.bottom),
                targetRectRef = RectF(item.targetSubRect.left, item.targetSubRect.top, item.targetSubRect.right, item.targetSubRect.bottom),
                markPathRef = markPathRef,
                arrowPathRef = arrowPathRef,
                textLines = frozenLines,
                compactPaint = compactPaint,
                compactGlyph = cue.compactGlyph,
                allLines = cue.allLines,
                visibleText = visibleText,
            )
        }

        return FrozenScene(
            refHeight = refHeight,
            items = frozenItems,
            overflowSteps = layout.overflowSteps,
            overflowMarks = overflowMarks,
        )
    }

    /**
     * Draws directly inside [InkCanvasView.onDraw] while the Canvas already holds the page's exact
     * translation and zoom matrix. Everything scales 100% proportionally with zero per-frame layout.
     */
    fun draw(canvas: Canvas, pageWidth: Float, pageHeight: Float, zoom: Float, host: View) {
        if (!open || pageWidth <= 0f || pageHeight <= 0f) return
        val activeScene = scene
        val area = if (!collapsed) answerArea else null
        if (activeScene == null && area == null) return

        val progress = if (!animEnabled || animStartMs <= 0L) 1f else {
            val elapsed = (SystemClock.uptimeMillis() - animStartMs).coerceAtLeast(0L)
            val p = (elapsed / ANIM_DURATION_MS).coerceIn(0f, 1f)
            // FastOutSlowIn-like cubic ease out
            val inv = 1f - p
            val eased = 1f - inv * inv * inv
            if (p < 1f) host.postInvalidateOnAnimation() else animEnabled = false
            eased
        }

        val markFrac = (progress / 0.45f).coerceIn(0f, 1f)
        val arrowFrac = ((progress - 0.25f) / 0.45f).coerceIn(0f, 1f)
        val textFrac = ((progress - 0.42f) / 0.58f).coerceIn(0f, 1f)

        val refHeight = activeScene?.refHeight ?: (REF_WIDTH * (pageHeight / pageWidth).coerceIn(0.3f, 4.0f))

        canvas.save()
        canvas.scale(pageWidth / REF_WIDTH, pageHeight / refHeight)
        try {
            // 1. Boxed selection area frame in document space
            if (area != null) {
                val areaColor = FolioColors.Selection.toArgb()
                strokePaint.color = areaColor
                strokePaint.alpha = (255 * 0.34f).roundToInt()
                strokePaint.strokeWidth = 1.5f * REF_DP
                strokePaint.pathEffect = areaDashEffect
                scratchRect.set(area.left * REF_WIDTH, area.top * refHeight, area.right * REF_WIDTH, area.bottom * refHeight)
                canvas.drawRoundRect(scratchRect, 8f * REF_DP, 8f * REF_DP, strokePaint)
                strokePaint.pathEffect = null
            }

            if (activeScene == null) return

            // 2. Overflow target highlights (still anchored accurately even when bubble is in side sheet)
            for (ov in activeScene.overflowMarks) {
                val inkColor = toneColor(ov.tone).toArgb()
                if (ov.tone == PaperTone.FIRST_ERROR || ov.tone == PaperTone.ERROR || ov.tone == PaperTone.CONSEQUENCE) {
                    val pad = 3f * REF_DP
                    scratchRect.set(
                        ov.targetRectRef.left - pad,
                        ov.targetRectRef.top - pad,
                        ov.targetRectRef.right + pad,
                        ov.targetRectRef.bottom + pad,
                    )
                    fillPaint.color = inkColor
                    fillPaint.alpha = (255 * 0.08f * markFrac).roundToInt()
                    canvas.drawRoundRect(scratchRect, 6f * REF_DP, 6f * REF_DP, fillPaint)

                    strokePaint.color = inkColor
                    strokePaint.alpha = (255 * 0.88f * markFrac).roundToInt()
                    strokePaint.strokeWidth = (if (ov.tone == PaperTone.FIRST_ERROR) 2.4f else 1.8f) * REF_DP
                    strokePaint.pathEffect = if (ov.tone == PaperTone.CONSEQUENCE) dashEffect else null
                    canvas.drawRoundRect(scratchRect, 6f * REF_DP, 6f * REF_DP, strokePaint)
                    strokePaint.pathEffect = null
                } else if (ov.pathRef != null) {
                    strokePaint.color = inkColor
                    strokePaint.alpha = (255 * 0.86f).roundToInt()
                    strokePaint.strokeWidth = 2.2f * REF_DP
                    strokePaint.pathEffect = null
                    drawAndroidPathPartial(canvas, ov.pathRef, markFrac, strokePaint)
                }
            }

            // 3. Frozen paper annotations (marks + arrows + crisp proportionally-scaled math bubbles)
            for (item in activeScene.items) {
                val inkColor = toneColor(item.tone).toArgb()
                val strokeW = (if (item.tone == PaperTone.FIRST_ERROR) 2.5f else 2.0f) * REF_DP

                when (item.tone) {
                    PaperTone.OK -> {
                        if (item.markPathRef != null) {
                            strokePaint.color = inkColor
                            strokePaint.alpha = (255 * 0.92f).roundToInt()
                            strokePaint.strokeWidth = 2.6f * REF_DP
                            strokePaint.pathEffect = null
                            drawAndroidPathPartial(canvas, item.markPathRef, markFrac, strokePaint)
                        }
                    }
                    PaperTone.FIRST_ERROR, PaperTone.ERROR, PaperTone.CONSEQUENCE, PaperTone.REVIEW -> {
                        val pad = 4f * REF_DP
                        val rW = max(item.targetRectRef.width() + pad * 2f, 18f * REF_DP)
                        val rH = max(item.targetRectRef.height() + pad * 2f, 16f * REF_DP)
                        scratchRect.set(
                            item.targetRectRef.left - pad,
                            item.targetRectRef.top - pad,
                            item.targetRectRef.left - pad + rW,
                            item.targetRectRef.top - pad + rH,
                        )
                        val dashed = item.tone == PaperTone.CONSEQUENCE || item.tone == PaperTone.REVIEW
                        fillPaint.color = inkColor
                        fillPaint.alpha = (255 * (if (item.tone == PaperTone.FIRST_ERROR) 0.11f else 0.07f) * markFrac).roundToInt()
                        canvas.drawRoundRect(scratchRect, 6f * REF_DP, 6f * REF_DP, fillPaint)

                        strokePaint.color = inkColor
                        strokePaint.alpha = (255 * 0.92f * markFrac).roundToInt()
                        strokePaint.strokeWidth = strokeW
                        strokePaint.pathEffect = if (dashed) dashEffect else null
                        canvas.drawRoundRect(scratchRect, 6f * REF_DP, 6f * REF_DP, strokePaint)
                        strokePaint.pathEffect = null

                        if (item.arrowPathRef != null) {
                            strokePaint.color = inkColor
                            strokePaint.alpha = (255 * 0.88f).roundToInt()
                            strokePaint.strokeWidth = 1.9f * REF_DP
                            drawAndroidPathPartial(canvas, item.arrowPathRef, arrowFrac, strokePaint)
                        }
                    }
                    PaperTone.HINT, PaperTone.NEXT_STEP -> {
                        if (item.markPathRef != null) {
                            strokePaint.color = inkColor
                            strokePaint.alpha = (255 * 0.88f).roundToInt()
                            strokePaint.strokeWidth = strokeW
                            strokePaint.pathEffect = null
                            drawAndroidPathPartial(canvas, item.markPathRef, markFrac, strokePaint)
                        }
                        if (item.arrowPathRef != null) {
                            val arrowProg = if (item.mark == InkMark.ARROW) markFrac else arrowFrac
                            strokePaint.color = inkColor
                            strokePaint.alpha = (255 * 0.86f).roundToInt()
                            strokePaint.strokeWidth = 1.8f * REF_DP
                            strokePaint.pathEffect = null
                            drawAndroidPathPartial(canvas, item.arrowPathRef, arrowProg, strokePaint)
                        }
                    }
                }

                if (textFrac > 0.01f) {
                    val alphaInt = (255f * textFrac).roundToInt().coerceIn(0, 255)
                    val bubbleFill = bubbleFillColor(item.tone)
                    val radius = 10f * REF_DP
                    fillPaint.color = bubbleFill.toArgb()
                    fillPaint.alpha = (255f * bubbleFill.alpha * textFrac).roundToInt().coerceIn(0, 255)
                    canvas.drawRoundRect(item.noteRectRef, radius, radius, fillPaint)

                    strokePaint.color = inkColor
                    strokePaint.alpha = (255f * 0.48f * textFrac).roundToInt().coerceIn(0, 255)
                    strokePaint.strokeWidth = 1.2f * REF_DP
                    strokePaint.pathEffect = null
                    canvas.drawRoundRect(item.noteRectRef, radius, radius, strokePaint)

                    if (item.compact) {
                        val cp = item.compactPaint
                        if (cp != null) {
                            cp.color = inkColor
                            cp.alpha = alphaInt
                            val baseline = item.noteRectRef.top + item.noteRectRef.height() * 0.72f
                            canvas.drawText(item.compactGlyph, item.noteRectRef.left + BUBBLE_PAD_X_REF * 0.55f, baseline, cp)
                        }
                    } else {
                        for (line in item.textLines) {
                            line.paint.color = inkColor
                            line.paint.alpha = if (line.isPrimary) alphaInt else (alphaInt * 0.90f).roundToInt()
                            canvas.save()
                            canvas.translate(item.noteRectRef.left + BUBBLE_PAD_X_REF, item.noteRectRef.top + line.offsetY)
                            line.layout.draw(canvas)
                            canvas.restore()
                        }
                    }
                }
            }
        } finally {
            canvas.restore()
        }
    }

    private fun drawAndroidPathPartial(canvas: Canvas, path: AndroidPath, fraction: Float, paint: Paint) {
        val f = fraction.coerceIn(0f, 1f)
        if (f <= 0.001f) return
        if (f >= 0.999f) {
            canvas.drawPath(path, paint)
            return
        }
        val measure = android.graphics.PathMeasure(path, false)
        var totalLen = 0f
        do { totalLen += measure.length } while (measure.nextContour())
        if (totalLen <= 0.1f) return
        var remaining = totalLen * f
        scratchPath.rewind()
        val m2 = android.graphics.PathMeasure(path, false)
        do {
            val len = m2.length
            if (remaining <= 0f) break
            val take = min(len, remaining)
            m2.getSegment(0f, take, scratchPath, true)
            remaining -= take
        } while (m2.nextContour())
        canvas.drawPath(scratchPath, paint)
    }

    private fun toneColor(tone: PaperTone): Color = when (tone) {
        PaperTone.HINT -> FolioColors.SageText
        PaperTone.NEXT_STEP -> FolioColors.Selection
        PaperTone.FIRST_ERROR, PaperTone.ERROR -> FolioColors.DangerStrong
        PaperTone.CONSEQUENCE -> FolioColors.Attention
        PaperTone.REVIEW -> FolioColors.Attention
        PaperTone.OK -> FolioColors.Online
    }

    private fun bubbleFillColor(tone: PaperTone): Color = when (tone) {
        PaperTone.FIRST_ERROR, PaperTone.ERROR -> FolioColors.DangerContainer.copy(alpha = 0.94f)
        PaperTone.CONSEQUENCE, PaperTone.REVIEW -> FolioColors.WarningContainer.copy(alpha = 0.94f)
        PaperTone.HINT -> FolioColors.AccentSoft.copy(alpha = 0.95f)
        PaperTone.NEXT_STEP, PaperTone.OK -> FolioColors.Surface.copy(alpha = 0.95f)
    }

    companion object {
        /** Canonical document width for frozen layout & StaticLayout precision (matches 2x Folio's 600-unit scale). */
        const val REF_WIDTH = 1200f
        const val REF_DP = 1.65f
        const val PRIMARY_TEXT_REF = 26f
        const val SECONDARY_TEXT_REF = 23.5f
        const val LINE_GAP_REF = 4f * REF_DP
        const val BUBBLE_PAD_X_REF = 9f * REF_DP
        const val BUBBLE_PAD_Y_REF = 6f * REF_DP
        const val ANIM_DURATION_MS = 360f
    }
}

/**
 * Formats a paper-bubble summary without raw mid-word truncation (e.g. cutting "得到阶梯形矩阵" at "得到阶梯").
 * Keeps up to [maxChars] intact; when longer, cuts cleanly at the last sentence/clause boundary or appends "…".
 */
internal fun cleanPaperSummary(raw: String?, maxChars: Int = 160): String? {
    val clean = raw?.replace(Regex("""\s+"""), " ")?.trim() ?: return null
    if (clean.isEmpty()) return null
    if (clean.length <= maxChars) return clean
    val window = clean.substring(0, maxChars)
    val sentenceEnd = window.lastIndexOfAny(charArrayOf('。', '！', '？', '；', ';', '!', '?'))
    if (sentenceEnd >= maxChars / 2) {
        return window.substring(0, sentenceEnd + 1)
    }
    val clauseEnd = window.lastIndexOfAny(charArrayOf('，', ',', '、', ' '))
    if (clauseEnd >= (maxChars * 2) / 3) {
        return window.substring(0, clauseEnd).trimEnd('，', ',', '、', ' ') + "…"
    }
    return window.trimEnd() + "…"
}
