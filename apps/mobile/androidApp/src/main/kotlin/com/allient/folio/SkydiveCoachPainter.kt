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
import kotlin.math.hypot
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
        val rowTop: Float = offsetY,
        val rowBottom: Float = offsetY + layout.height,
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
        val picture: CoachHintPicture? = null,
        val inlineInk: Int? = null,
        val padXRef: Float = BUBBLE_PAD_X_REF,
        val strokeScale: Float = 1f,
        val framePadTopRef: Float = 3f * REF_DP,
        val framePadBottomRef: Float = 3f * REF_DP,
        val mergedConsequence: Boolean = false,
        val sideMarkOnly: Boolean = false,
        val suppressTargetMark: Boolean = false,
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
        val sheetOpen: Boolean,
        val aspectMillis: Int,
        val infiniteCanvas: Boolean,
        val hintStyle: CoachHintStyle,
        val lightCorrections: Boolean,
        val paperColor: Int?,
    )

    private var signature: LayoutSignature? = null
    private var scene: FrozenScene? = null
    private var sceneViewport: InkRect? = null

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

    /** Touch hit areas follow the actual frozen shapes. No extra drawing layer or screen-size handles. */
    fun hitTestDocumentPoint(docX: Float, docY: Float): Int? {
        val current = scene?.takeIf { open } ?: return null
        val x = docX * REF_WIDTH
        val y = docY * current.refHeight
        current.items.lastOrNull { item ->
            val pad = if (item.compact) 10f else 4f
            x >= item.noteRectRef.left - pad && x <= item.noteRectRef.right + pad &&
                y >= item.noteRectRef.top - pad && y <= item.noteRectRef.bottom + pad
        }?.let { item ->
            val button = item.picture?.button
            if (button != null && button.contains(x - item.noteRectRef.left, y - item.noteRectRef.top))
                return ADVANCE_HINT
            return item.step
        }
        current.items.firstOrNull { !it.suppressTargetMark && it.targetRectRef.contains(x, y) }?.let { return it.step }
        return current.overflowMarks.firstOrNull { it.targetRectRef.contains(x, y) }?.step
    }

    fun clear() {
        signature = null
        scene = null
        sceneViewport = null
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
        visibleDocRect: InkRect? = null,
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
        // A previous green tick must never survive an edit. Keep hints and marked mistakes
        // pinned as in 1.0.82; the existing stale strip disallows saving an old result.
        val activeReport = coach.report?.takeIf {
            it.version.question == current.question &&
                (it.action != InkAction.CHECK || it.canShowPass(current) ||
                    (it.checkState == InkCheckState.ERRORS && it.hasValidErrorGraph(it.version)))
        }
        val reportVersion = activeReport?.version ?: current
        val activeReview = coach.needsReview?.takeIf { it.review.version == current }
        val activeHintAction = activeReport?.action?.takeIf { activeReview == null && (it == InkAction.HINT || it == InkAction.NEXT_STEP) }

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
            sheetOpen = activeHintAction != null && coach.hintCardExpanded,
            aspectMillis = (safeAspect * 1000f).roundToInt(),
            infiniteCanvas = infiniteCanvas,
            hintStyle = coach.hintStyle,
            lightCorrections = coach.lightCorrections,
            paperColor = page?.let { PagePaper.argb(it.paperColor) },
        )

        val areaChanged = prevArea != answerArea || wasCollapsed != collapsed || wasOpen != open
        // A gesture changes the projection, never the choice of paper column. Keep one
        // document-space pane across style switches, hint levels and inspector reopen.
        // A new report samples the current pane. An initially unattached view can retry.
        val sameReport = signature?.report === activeReport && signature?.review === activeReview
        val pane = if (sameReport) sceneViewport ?: visibleDocRect else visibleDocRect
        if (nextSig == signature && pane == sceneViewport) return areaChanged

        // Trigger draw-in animation ONLY when a genuinely new report/review arrives.
        val animKey: Any? = activeReport ?: activeReview
        if (animKey !== animReportRef) {
            animReportRef = animKey
            animEnabled = animKey != null && !animationsDisabled(context)
            animStartMs = if (animEnabled) SystemClock.uptimeMillis() else 0L
        }

        signature = nextSig
        if (activeReport == null && activeReview == null || nextSig.sheetOpen) {
            sceneViewport = pane
            scene = null
            return true
        }

        val rebuilt = buildFrozenScene(
            context = context,
            coach = coach,
            page = page,
            activeReport = activeReport,
            activeReview = activeReview,
            reportVersion = reportVersion,
            activeHintAction = activeHintAction,
            aspect = safeAspect,
            infiniteCanvas = infiniteCanvas,
            visibleDocRect = pane,
        )
        scene = rebuilt
        sceneViewport = pane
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
        visibleDocRect: InkRect? = null,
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

        val cardMode = coach.hintStyle == CoachHintStyle.PICTURE
        val inline = !cardMode && activeReport?.action == InkAction.CHECK &&
            activeReport.checkState == InkCheckState.ERRORS && activeReview == null
        val correcting = activeReport?.action == InkAction.CHECK &&
            activeReport.checkState == InkCheckState.ERRORS && activeReview == null
        val showPicture = false
        val tint = page?.let { PagePaper.argb(it.paperColor) } ?: android.graphics.Color.WHITE
        val dark = android.graphics.Color.red(tint) * 299 + android.graphics.Color.green(tint) * 587 +
            android.graphics.Color.blue(tint) * 114 < 115000
        val penColors = FolioColors.paperNotes(dark)

        val versionSteps = coach.sheetSteps.filter { it.version == reportVersion }
        // Collect real page occupancy obstacles up front so BOTH target alignment (for image-backed
        // handwriting where page.strokes is empty) and bubble/mark avoidance share exact ink geometry.
        val textObstacles = mutableListOf<ScreenRect>()
        val extraObstacles = mutableListOf<ScreenRect>()
        val scannedPdfStrips = mutableListOf<ScreenRect>()
        val opaqueImages = mutableListOf<ScreenRect>()
        val visibleLayers = page?.layers?.filter { it.visible }?.mapTo(hashSetOf()) { it.id }.orEmpty()
        if (page != null && page.texts.isNotEmpty()) {
            val measure = Paint(Paint.ANTI_ALIAS_FLAG)
            page.texts.forEach { text ->
                if (text.layerId in visibleLayers) {
                    measureCoachText(text, aspect, measure) { textObstacles += docToRef(it) }
                }
            }
        }
        if (page != null) {
            page.blocks.filter { it.layerId in visibleLayers && it.width > 0.01f && it.height > 0.01f }.forEach { b ->
                extraObstacles += docToRef(InkRect(b.x, b.y, b.x + b.width, b.y + b.height))
            }
            val stepStrokeIds = versionSteps.flatMapTo(hashSetOf()) { it.strokeIds }
            extraObstacles += collectStrokeBandObstacles(page, visibleLayers, stepStrokeIds, ::docToRef)

            val imageEdge = NotebookImageStore.edgeFor(page.images.distinctBy { it.path }.size)
            for (img in page.images) {
                if (img.layerId !in visibleLayers || img.width <= 0.01f || img.height <= 0.01f) continue
                val isFullPageBg = img.rotation == 0f && !img.flipX && !img.flipY &&
                    (page.isFittedPicture(img) || img.gaps.isNotEmpty() || img.width > .85f && img.height > .85f)
                val scanSheet = isFullPageBg || correcting && img.rotation == 0f && !img.flipX && !img.flipY &&
                    (img.width >= .25f || img.height >= .25f)
                val cachedBmp = if (scanSheet) NotebookImageStore.get(img.path, context.filesDir,
                    allowDecode = false, maxEdge = imageEdge) else null
                if (cachedBmp != null && !cachedBmp.isRecycled &&
                    (android.os.Build.VERSION.SDK_INT < 26 || cachedBmp.config != android.graphics.Bitmap.Config.HARDWARE)) {
                    val bands = scanCachedPdfInkBands(cachedBmp, img, ::docToRef, precise = correcting)
                    scannedPdfStrips += bands
                    extraObstacles += bands
                } else if (!isFullPageBg || correcting || activeHintAction != null) {
                    val solid = docToRef(InkRect(img.x, img.y, img.x + img.width, img.y + img.height))
                    extraObstacles += solid
                    opaqueImages += solid
                }
            }
        }

        // Map all step boxes in canonical document reference space, refining CHECK boxes that
        // straddle gaps between handwritten lines. Keep discrete printed textObstacles separate
        // from scanned PDF strip clustering so dense multi-line text blocks NEVER fuse vertically.
        val boxByStep = mutableMapOf<Int, ScreenRect>()
        versionSteps.forEach { b ->
            boxByStep[b.step] = docToRef(b.bounds)
        }
        val checkOverlays = activeReport?.takeIf { it.action == InkAction.CHECK }?.overlays
            ?.filter { it.box.version == reportVersion }.orEmpty()
        val fallbackBands = if (checkOverlays.isNotEmpty()) {
            CoachCanvasLayout.extractInkLineBands(scannedPdfStrips) + textObstacles
        } else emptyList()
        // resolveBox may already have snapped a straddling box to part of the longer
        // adjacent line. Use the original crop geometry when comparing whole rows.
        val unlocated = checkOverlays.filter { it.box.regionOnly }.mapTo(hashSetOf()) { it.box.step }
        val hint = activeReport?.overlays?.firstOrNull()?.takeIf { activeHintAction != null }
        if (hint != null) {
            // A text/PDF box with no local handwriting still needs visible content.
            // Never count the box itself or the bounds of an opaque image as evidence.
            if (hint.box.regionOnly) unlocated += hint.box.step
            else if (hint.box.strokeIds.isEmpty()) {
                val target = docToRef(hint.box.bounds)
                val printed = textObstacles + CoachCanvasLayout.extractInkLineBands(scannedPdfStrips)
                if (printed.count { it.intersects(target) } != 1) unlocated += hint.box.step
            }
        }
        val sourceBoxes = checkOverlays.filterNot { it.box.regionOnly }.map { o ->
            val area = coach.lastUsedArea
            val raw = if (area != null) o.normalizedBox?.toDocumentRect(area) else null
            if (raw != null && raw.clip(o.box.bounds) != null) o.copy(box = o.box.copy(bounds = raw)) else o
        }
        val strokeInk = if (!correcting) emptyList() else page?.strokes.orEmpty().mapNotNull { s ->
            if (s.layerId !in visibleLayers || s.points.isEmpty()) return@mapNotNull null
            // Match inkSheet's stroke radius; line boxes may be clipped or span several words.
            val b = s.bounds
            val pad = (s.width / 1200f).coerceAtLeast(.0005f)
            docToRef(InkRect(b.left - pad, b.top - pad / aspect, b.right + pad, b.bottom + pad / aspect))
        }
        val observedInk = strokeInk + scannedPdfStrips + textObstacles
        val verifiedBoxes = if (correcting) {
            val raw = sourceBoxes.associate { it.box.step to docToRef(it.box.bounds) }
            val bands = CoachCanvasLayout.extractInkLineBands(strokeInk + scannedPdfStrips)
            val rows = CoachCheckMarks.joinFragments(bands) + textObstacles
            val verified = CoachCheckMarks.locate(sourceBoxes, raw, rows, observedInk).toMutableMap()
            for (o in sourceBoxes.filter { it.dependsOnStep == null }) {
                val step = o.box.step
                val next = sourceBoxes.filter { it.dependsOnStep == step }.minByOrNull { it.box.step }
                    ?.let { verified[it.box.step] }
                val result = next?.let { CoachCheckMarks.resultRow(raw.getValue(step),it,rows) }
                val line = result ?: verified[step] ?: continue
                if (next != null && line.bottom > next.top) {
                    verified.remove(step)
                    continue
                }
                if (observedInk.any { it.intersects(line) && it.intersects(raw.getValue(step)) })
                    verified[step] = CoachCheckMarks.resultInk(line,strokeInk)
            }
            verified
        } else emptyMap()
        val trustedMarks = verifiedBoxes.keys.toMutableSet()
        val alignedCheckBoxes = if (checkOverlays.isNotEmpty()) {
            CoachCanvasLayout.alignCheckTargetBoxes(sourceBoxes, versionSteps, ::docToRef, fallbackBands) + verifiedBoxes
        } else emptyMap()
        activeReport?.overlays?.forEach { o ->
            if (o.box.version == reportVersion) {
                val baseBox = alignedCheckBoxes[o.box.step] ?: docToRef(o.box.bounds)
                // For unlocated checks (regionOnly = true), anchor the margin note near real ink/text
                // inside the crop rather than the giant full-region rect so notes never fly to a far corner.
                if (o.box.regionOnly && activeReport.action == InkAction.CHECK) {
                    val insideInk = (versionSteps.map { docToRef(it.bounds) } + textObstacles)
                        .filter { it.intersects(baseBox) && it.width < baseBox.width * 0.96f }
                    val nearTarget = insideInk.lastOrNull() ?: baseBox
                    boxByStep[o.box.step] = nearTarget
                } else {
                    boxByStep[o.box.step] = baseBox
                }
            }
        }
        if (activeReport?.canShowPass(coach.currentVersion()) == true) {
            val stepKey = versionSteps.lastOrNull()?.step ?: 1
            if (stepKey !in boxByStep) {
                val anchorDoc = coach.lastUsedArea ?: coach.answerArea ?: InkRect(0.20f, 0.25f, 0.72f, 0.55f)
                boxByStep[stepKey] = docToRef(anchorDoc)
            }
        }

        val mergedConsequenceSteps = hashSetOf<Int>()
        val cues = if (cardMode && activeReview == null) emptyList() else buildList {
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
                    val maxLv = o.hintCount.coerceIn(1, MAX_GUIDANCE)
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
                            hintStages = (1..curLv).map { o.hintStageAt(it) },
                            allowCompact = false,
                        ),
                    )
                }
                activeReport != null && activeReport.action == InkAction.CHECK -> {
                    if (activeReport.canShowPass(coach.currentVersion())) {
                        add(
                            PaperCue(
                                step = versionSteps.lastOrNull()?.step ?: 1,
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
                        val independents = activeReport.independentErrors
                        independents.forEachIndexed { idx, o ->
                            val isUnlocated = o.box.step in unlocated
                            val isFirst = !isUnlocated && firstStep != null && o.box.step == firstStep
                            val conciseTip = CoachCanvasLayout.paperCorrection(o.shortTip, o.detail, o.guide, o.knowledgeTag)
                            val prefix = when {
                                isUnlocated -> "批注 · "
                                isFirst -> "#${o.box.step} 首错  "
                                else -> "#${o.box.step}  "
                            }
                            add(
                                PaperCue(
                                    step = o.box.step,
                                    mark = o.mark,
                                    span = o.span,
                                    primaryLine = prefix + conciseTip,
                                    secondaryLines = emptyList(),
                                    compactGlyph = if (isUnlocated) "注" else if (isFirst) "#${o.box.step}" else "!${o.box.step}",
                                    tone = when {
                                        isUnlocated -> PaperTone.REVIEW
                                        isFirst -> PaperTone.FIRST_ERROR
                                        else -> PaperTone.ERROR
                                    },
                                    priority = if (isFirst) 0 else idx + 1,
                                ),
                            )
                        }
                        // Merge spatially contiguous consequences sharing the same root cause into one
                        // lightweight, de-emphasized bracket cue to eliminate huge duplicate boxes.
                        val orderedAll = activeReport.overlays.sortedBy { it.box.step }
                        val consequenceGroups = CoachCanvasLayout.mergeConsequenceGroups(orderedAll, boxByStep - unlocated)
                        val spanPool = textObstacles + extraObstacles
                        consequenceGroups.forEachIndexed { gIdx, group ->
                            // Ensure merged bracket spans clear the actual rightmost/leftmost glyph of all
                            // affected lines (e.g. "-1/3" wider than "5/3") so the bracket never cuts a digit!
                            if (group.overlays.any { it.box.step !in verifiedBoxes }) trustedMarks -= group.primaryStep
                            var expandedRect = group.mergedRect
                            for (obs in spanPool) {
                                if (obs.width > 560f || obs.height > 90f) continue
                                val vInter = min(obs.bottom, expandedRect.bottom) - max(obs.top, expandedRect.top)
                                val hClose = obs.left <= expandedRect.right + 22f && obs.right >= expandedRect.left - 22f
                                if (vInter > obs.height * 0.35f && hClose) {
                                    expandedRect = ScreenRect(
                                        min(expandedRect.left, obs.left),
                                        min(expandedRect.top, obs.top),
                                        max(expandedRect.right, obs.right),
                                        max(expandedRect.bottom, obs.bottom),
                                    )
                                }
                            }
                            boxByStep[group.primaryStep] = expandedRect
                            if (group.count >= 2) mergedConsequenceSteps += group.primaryStep
                            val dep = group.dependsOnStep
                            val label = if (group.count >= 2) {
                                "这 ${group.count} 步沿用了 #$dep 的结果，请重算"
                            } else {
                                "沿用了 #$dep 的结果，请重算这一步"
                            }
                            add(
                                PaperCue(
                                    step = group.primaryStep,
                                    mark = InkMark.BRACKET,
                                    span = InkSpan.WHOLE,
                                    primaryLine = label,
                                    secondaryLines = emptyList(),
                                    compactGlyph = "↳$dep",
                                    tone = PaperTone.CONSEQUENCE,
                                    priority = independents.size + gIdx + 1,
                                    dependsOnStep = dep,
                                ),
                            )
                        }
                    }
                }
            }
        }

        if (cues.isEmpty()) {
            return FrozenScene(refHeight, emptyList(), emptyList(), emptyList())
        }

        val allStepRects = mutableListOf<ScreenRect>()
        versionSteps.forEach { b ->
            allStepRects += docToRef(b.bounds)
        }
        val framePad = if (activeReport?.action == InkAction.CHECK) 2.5f * REF_DP else 0f
        activeReport?.overlays?.forEach { o ->
            if (o.box.version == reportVersion && !o.box.regionOnly) {
                val r = alignedCheckBoxes[o.box.step] ?: docToRef(o.box.bounds)
                allStepRects += ScreenRect(r.left - framePad, r.top - framePad, r.right + framePad, r.bottom + framePad)
            }
        }

        // Layout bounds frozen in canonical document space, constrained to the currently visible
        // viewport (excluding chrome) when targets are on screen so zoomed/split annotations never
        // drift off the right/bottom edge of the screen.
        val pageBounds = if (infiniteCanvas) {
            val area = coach.lastUsedArea ?: coach.answerArea ?: InkRect(0f, 0f, 1f, 1f)
            val base = docToRef(area)
            val padX = max(base.width * 0.30f, 360f)
            val padY = max(base.height * 0.25f, 260f)
            ScreenRect(base.left - padX, base.top - padY, base.right + padX, base.bottom + padY)
        } else {
            val m = 8f * REF_DP
            ScreenRect(m, m, REF_WIDTH - m, refHeight - m)
        }
        val layoutPane = if (visibleDocRect != null && !infiniteCanvas) {
            val rawVis = docToRef(visibleDocRect)
            val visM = 8f * REF_DP
            val horizZoomed = correcting || activeHintAction != null
            val clipped = ScreenRect(
                max(pageBounds.left, rawVis.left + visM),
                if (horizZoomed) max(pageBounds.top, rawVis.top + visM) else pageBounds.top,
                min(pageBounds.right, rawVis.right - visM),
                if (horizZoomed) min(pageBounds.bottom, rawVis.bottom - visM) else pageBounds.bottom,
            )
            val targetVisible = cues.any { c -> boxByStep[c.step]?.intersects(clipped) == true }
            if (clipped.width >= 120f && clipped.height >= 90f && (correcting || targetVisible)) clipped else pageBounds
        } else pageBounds

        val cueHeights = cues.mapNotNull { boxByStep[it.step]?.height }
        val paperScale = CoachCanvasLayout.paperScale(cueHeights, allStepRects.map { it.height }, cues.size, aspect)
        // A bracket spanning several downstream rows is not a handwriting sample.
        val checkTypeScale = if (checkOverlays.isEmpty()) paperScale else CoachCanvasLayout.paperScale(
            cues.filter { it.tone == PaperTone.FIRST_ERROR || it.tone == PaperTone.ERROR }
                .mapNotNull { boxByStep[it.step]?.height }, cueHeights, cues.size, aspect,
        ).coerceAtLeast(0.60f)
        val topReserve = min(34f * REF_DP * paperScale, refHeight * 0.055f)
        val bottomReserve = min(36f * REF_DP * paperScale, refHeight * 0.055f)
        val chromeHalfW = min(260f, layoutPane.width * 0.24f)
        val chromeL = (layoutPane.centerX - chromeHalfW).coerceAtLeast(layoutPane.left)
        val chromeR = (layoutPane.centerX + chromeHalfW).coerceAtMost(layoutPane.right)
        val reservedChrome = if (infiniteCanvas) emptyList() else listOf(
            ScreenRect(chromeL, layoutPane.top, chromeR, min(layoutPane.bottom, layoutPane.top + topReserve)),
            ScreenRect(chromeL, max(layoutPane.top, layoutPane.bottom - bottomReserve), chromeR, layoutPane.bottom),
        )

        val noteTypeface = PaperInkFonts.noteTypeface(context)
        val padXRef = (7.5f * REF_DP * paperScale).coerceIn(7f, BUBBLE_PAD_X_REF)
        val padYRef = (5.0f * REF_DP * paperScale).coerceIn(4.5f, BUBBLE_PAD_Y_REF)
        val lineGapRef = (3.5f * REF_DP * paperScale).coerceIn(3f, LINE_GAP_REF)
        val maxNoteWidthRef = min(
            if (activeHintAction != null) 380f * paperScale.coerceAtLeast(0.76f) else 450f * paperScale.coerceAtLeast(0.78f),
            layoutPane.width * (if (activeHintAction != null) 0.35f else 0.44f),
        ).roundToInt().coerceAtLeast(168)
        val hardMaxNoteWidthRef = min(500f, layoutPane.width * (if (activeHintAction != null) 0.42f else 0.49f)).roundToInt().coerceAtLeast(maxNoteWidthRef)

        val pictureScale = paperScale.coerceIn(0.72f, 0.96f)
        fun makePicture(widthLimit: Int): Pair<CoachHintPicture?, Float> {
            val pic = if (showPicture) cues.singleOrNull()?.let {
                CoachHintPicture(it, noteTypeface, widthLimit, pictureScale, dark)
            } else null
            val reserve = if (pic != null) {
                val cue = cues.single()
                val o = activeReport?.overlays?.firstOrNull()
                if (o != null && cue.hintLevel < cue.hintMax) {
                    val last = cue.copy(secondaryLines = (2..cue.hintMax).map { o.hintAt(it) },
                        hintLevel = cue.hintMax, hintStages = (1..cue.hintMax).map { o.hintStageAt(it) })
                    max(pic.height, CoachHintPicture(last, noteTypeface, widthLimit, pictureScale, dark).height)
                } else pic.height
            } else 0f
            return pic to reserve
        }
        var (picture, pictureReserve) = makePicture(maxNoteWidthRef)

        val inlineNotes = mutableMapOf<Int, Pair<TextPaint, CoachMathLayout>>()
        val bubbleLayouts = mutableMapOf<Int, List<Pair<TextPaint, CoachMathLayout>>>()
        val specs = cues.mapNotNull { cue ->
            val fullBox = boxByStep[cue.step] ?: return@mapNotNull null
            val subBox = spanSubRect(fullBox, cue.span)
            val isConsequence = cue.tone == PaperTone.CONSEQUENCE
            val correction = cue.tone == PaperTone.FIRST_ERROR || cue.tone == PaperTone.ERROR
            val typeScale = if (isConsequence) checkTypeScale * 0.84f else checkTypeScale
            val toneScale = if (isConsequence) paperScale * 0.84f else paperScale
            val (w, h) = if (picture != null) {
                (if (picture.overflow) layoutPane.width + 1f else picture.width) to pictureReserve
            } else if (inline) {
                val paint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG).apply {
                    typeface = noteTypeface
                    textSize = (if (isConsequence) 18.5f else 22f) * checkTypeScale.coerceIn(0.68f, 0.96f)
                    isFakeBoldText = cue.tone == PaperTone.FIRST_ERROR
                }
                val text = CoachCanvasLayout.layoutBalancedPaperMath(
                    cue.primaryLine, paint, min(360, maxNoteWidthRef), min(430, hardMaxNoteWidthRef), correction,
                )
                inlineNotes[cue.step] = paint to text
                (text.widthPx + 10f) to (text.heightPx + 8f)
            } else {
                val innerW = (maxNoteWidthRef - (padXRef * 2f).roundToInt()).coerceAtLeast(64)
                val hardInnerW = (hardMaxNoteWidthRef - (padXRef * 2f).roundToInt()).coerceAtLeast(innerW)
                val isHint = cue.tone == PaperTone.HINT || cue.tone == PaperTone.NEXT_STEP
                var maxLineW = 0f
                var totalH = 0f
                var overflowed = false
                val laid = cue.allLines.mapIndexed { idx, line ->
                    val isPrimary = idx == 0
                    val tp = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG).apply {
                        typeface = noteTypeface
                        textSize = (if (isPrimary) PRIMARY_TEXT_REF else SECONDARY_TEXT_REF) * typeScale
                        // Keep hint prose crisp and regular weight; reserve bold emphasis for primary error headings.
                        isFakeBoldText = isPrimary && !isHint && !isConsequence
                    }
                    val res = CoachCanvasLayout.layoutBalancedPaperMath(line, tp, innerW, hardInnerW, correction)
                    overflowed = overflowed || res.overflow
                    maxLineW = max(maxLineW, res.widthPx.toFloat())
                    totalH += res.heightPx
                    if (idx > 0) totalH += lineGapRef
                    tp to res
                }
                bubbleLayouts[cue.step] = laid
                val boxW = if (overflowed && !correcting) layoutPane.width + 1f else (maxLineW + padXRef * 2f + 2f)
                val boxH = totalH + padYRef * 2f + 2f
                boxW to boxH
            }
            PaperAnnotationSpec(
                step = cue.step,
                fullStepRect = fullBox,
                targetSubRect = subBox,
                mark = cue.mark,
                span = cue.span,
                fullWidth = w,
                fullHeight = h,
                compactWidth = (34f * REF_DP * toneScale).coerceIn(34f, 56f),
                compactHeight = (21f * REF_DP * toneScale).coerceIn(22f, 34f),
                priority = cue.priority,
                allowCompact = cue.allowCompact,
            )
        }

        val obstacles = if (allStepRects.isNotEmpty() || correcting) allStepRects else specs.map { it.fullStepRect }
        val clearanceBase = (if (inline) 6f else 6.5f * REF_DP * paperScale).coerceAtLeast(5f)
        val gapBase = (if (inline) 20f * paperScale.coerceAtLeast(0.75f) else 16f * REF_DP * paperScale).coerceAtLeast(14f)
        fun arrange(blocks: List<PaperAnnotationSpec>) = layoutPaperAnnotations(
            specs = blocks,
            allVisibleSteps = obstacles,
            textObstacles = textObstacles,
            reservedChrome = reservedChrome,
            visiblePane = layoutPane,
            gap = gapBase,
            inkClearance = clearanceBase,
            extraObstacles = if (correcting) extraObstacles.map { it.expand(4f) } else extraObstacles,
            preferMargins = true,
            maxMarginSweep = if (showPicture) 660f else 440f,
            requireText = correcting || activeHintAction != null,
        )
        var planned = arrange(specs)
        // A long hint can miss the gap below an expansion by just one line. Try
        // reflowing within the existing hard limit before moving to a far column.
        if (hint != null && picture == null && specs.size == 1 && hardMaxNoteWidthRef > maxNoteWidthRef) {
            val spec = specs.single()
            fun distance(result: PaperLayoutResult): Float {
                val r = result.placed.singleOrNull()?.noteRect ?: return Float.POSITIVE_INFINITY
                val t = spec.targetSubRect
                return hypot(max(0f, max(r.left - t.right, t.left - r.right)),
                    max(0f, max(r.top - t.bottom, t.top - r.bottom)))
            }
            if (distance(planned) > 110f) {
                val width = hardMaxNoteWidthRef - (padXRef * 2f).roundToInt()
                val rows = bubbleLayouts.getValue(spec.step).mapIndexed { index, (paint, _) ->
                    paint to CoachCanvasLayout.layoutBalancedPaperMath(cues.single().allLines[index], paint, width, width)
                }
                if (rows.none { it.second.overflow }) {
                    val wider = spec.copy(
                        fullWidth = rows.maxOf { it.second.widthPx } + padXRef * 2f + 2f,
                        fullHeight = rows.sumOf { it.second.heightPx } + (rows.size - 1) * lineGapRef + padYRef * 2f + 2f,
                    )
                    val retry = arrange(listOf(wider))
                    if (distance(retry) < distance(planned)) {
                        bubbleLayouts[spec.step] = rows
                        planned = retry
                    }
                }
            }
        }
        // Before yielding the only free column to a consequence, try the same
        // correction and type size at narrower widths. Commit only a placed layout.
        val retryRoot = cues.firstOrNull {
            correcting && it.tone == PaperTone.FIRST_ERROR && it.secondaryLines.isEmpty() &&
                it.step in planned.overflowSteps
        }
        if (retryRoot != null) {
            val step = retryRoot.step
            val spec = specs.first { it.step == step }
            val paint = if (inline) inlineNotes.getValue(step).first else bubbleLayouts.getValue(step).single().first
            val insetW = if (inline) 10f else padXRef * 2f + 2f
            val insetH = if (inline) 8f else padYRef * 2f + 2f
            for (fraction in listOf(.75f, .5f)) {
                val bound = (min(layoutPane.width, spec.fullWidth * fraction) - insetW).toInt()
                if (bound < max(64f, paint.textSize * 5f)) break
                val text = CoachCanvasLayout.layoutBalancedPaperMath(retryRoot.primaryLine, paint, bound, bound)
                if (text.overflow || text.widthPx + insetW >= spec.fullWidth) continue
                val narrow = spec.copy(fullWidth = text.widthPx + insetW, fullHeight = text.heightPx + insetH)
                val retry = arrange(specs.map { if (it.step == step) narrow else it })
                if (retry.placed.none { it.step == step }) continue
                if (inline) inlineNotes[step] = paint to text else bubbleLayouts[step] = listOf(paint to text)
                planned = retry
                break
            }
        }
        val layout = if (picture != null && planned.placed.isEmpty()) {
            val compactAttempt = if (pictureReserve > picture.height) {
                arrange(specs.map { it.copy(fullHeight = picture.height) })
            } else planned
            if (compactAttempt.placed.isNotEmpty()) {
                compactAttempt
            } else {
                // On high-DPI landscape sheets with a ~250-275 ref-px side margin (e.g. 3000x2120 450dpi),
                // retry a compact-width on-paper picture before falling back to a floating sheet.
                val narrowLimit = min(maxNoteWidthRef - 24, 244).coerceAtLeast(196)
                if (narrowLimit < maxNoteWidthRef) {
                    val (narrowPic, narrowReserve) = makePicture(narrowLimit)
                    if (narrowPic != null && !narrowPic.overflow) {
                        val tryRes = arrange(specs.map { it.copy(fullWidth = narrowPic.width, fullHeight = narrowReserve) })
                        val finalNarrow = if (tryRes.placed.isNotEmpty()) tryRes
                        else arrange(specs.map { it.copy(fullWidth = narrowPic.width, fullHeight = narrowPic.height) })
                        if (finalNarrow.placed.isNotEmpty()) {
                            picture = narrowPic
                            pictureReserve = narrowReserve
                            finalNarrow
                        } else compactAttempt
                    } else compactAttempt
                } else compactAttempt
            }
        } else planned
        // If an unlocated (boxless) note was forced far away from the expression, gracefully overflow
        // it to the clean inspector card instead of stranding a disconnected bubble across the page.
        val finalLayout = if (unlocated.isEmpty()) layout else {
            val farUnlocated = layout.placed.filter { p ->
                if (p.step !in unlocated) return@filter false
                val r = p.noteRect
                val t = p.targetSubRect
                hypot(max(0f, max(r.left - t.right, t.left - r.right)),
                    max(0f, max(r.top - t.bottom, t.top - r.bottom))) > 210f
            }.mapTo(hashSetOf()) { it.step }
            if (farUnlocated.isEmpty()) layout
            else PaperLayoutResult(
                placed = layout.placed.filterNot { it.step in farUnlocated },
                overflowSteps = (layout.overflowSteps + farUnlocated).distinct(),
            )
        }

        val cueByStep = cues.associateBy { it.step }
        val specByStep = specs.associateBy { it.step }
        val neighborPool = obstacles + textObstacles + extraObstacles

        val markObstacles = strokeInk + extraObstacles + textObstacles + reservedChrome + finalLayout.placed.map { it.noteRect }
        fun checkMark(step: Int, t: ScreenRect, left: Boolean, consequence: Boolean): AndroidPath? {
            if (step !in trustedMarks || observedInk.none { it.intersects(t) }) return null
            val shape = CoachCheckMarks.plan(t, markObstacles, pageBounds, inline || !consequence, step in mergedConsequenceSteps, left)
            return when (shape) {
                null -> null
                CoachCheckMarks.Shape.FRAME -> AndroidPath().apply {
                    val r = t.expand(CoachCheckMarks.PAD)
                    addRoundRect(r.left, r.top, r.right, r.bottom, 3f, 3f, AndroidPath.Direction.CW)
                }
                CoachCheckMarks.Shape.UNDERLINE -> buildHandUnderline(t, step, wavy = !consequence,
                    doubleStroke = false, dpPx = 1f, yOffsetPx = CoachCheckMarks.OFFSET,
                    waveAmpPx = CoachCheckMarks.AMPLITUDE).asAndroidPath().let(::AndroidPath)
                CoachCheckMarks.Shape.LEFT, CoachCheckMarks.Shape.RIGHT -> {
                    val out = CoachCheckMarks.SIDE_OUTSET
                    val side = if (shape == CoachCheckMarks.Shape.LEFT) "left" else "right"
                    buildHandBracket(t.copy(left = t.left - out, right = t.right + out), side, InkSpan.WHOLE, 1f)
                        .asAndroidPath().let(::AndroidPath)
                }
            }
        }

        // A correction without a safe note slot must never produce a bare, unchecked
        // frame/underline. The overlay opens the existing movable explanation instead.
        val overflowMarks = if (correcting || showPicture) emptyList() else finalLayout.overflowSteps.mapNotNull { step ->
            if (step in unlocated) return@mapNotNull null
            val cue = cueByStep[step] ?: return@mapNotNull null
            val spec = specByStep[step] ?: return@mapNotNull null
            val t = spec.targetSubRect
            val pathRef = when (spec.mark) {
                InkMark.CIRCLE -> buildHandBracket(t, "right", InkSpan.WHOLE, (REF_DP * paperScale).coerceIn(0.95f, 1.35f))
                InkMark.BRACKET -> buildHandBracket(t, "right", spec.span, REF_DP * paperScale)
                InkMark.UNDERLINE, InkMark.ARROW -> buildHandUnderline(t, spec.step, wavy = false, doubleStroke = false, dpPx = REF_DP * paperScale)
            }.asAndroidPath().let(::AndroidPath)
            FrozenOverflowMark(
                step = step,
                tone = cue.tone,
                targetRectRef = RectF(t.left, t.top, t.right, t.bottom),
                pathRef = pathRef,
            )
        }

        val frozenItems = finalLayout.placed.mapNotNull { chosen ->
            val item = if (picture == null || picture.height >= chosen.noteRect.height) chosen else {
                val r = chosen.noteRect
                val top = if (chosen.side == "above") r.bottom - picture.height else r.top
                val rect = r.copy(top = top, bottom = top + picture.height)
                val from = if (chosen.side == "left" || chosen.side == "right")
                    chosen.leaderFrom.copy(y = chosen.leaderFrom.y.coerceIn(top + 4f, rect.bottom - 4f)) else chosen.leaderFrom
                chosen.copy(noteRect = rect, leaderFrom = from)
            }
            val cue = cueByStep[item.step] ?: return@mapNotNull null
            val isMergedConsequence = item.step in mergedConsequenceSteps
            val isConsequence = cue.tone == PaperTone.CONSEQUENCE
            val gapInfo = CoachCanvasLayout.measureInterLineGap(item.targetSubRect, neighborPool)
            val inkArgb = if (!inline) toneColor(cue.tone).toArgb() else when (cue.tone) {
                PaperTone.FIRST_ERROR -> penColors.firstError
                PaperTone.CONSEQUENCE, PaperTone.REVIEW -> penColors.consequenceText
                else -> penColors.error
            }.toArgb()

            val handwriting = versionSteps.map { docToRef(it.bounds) }
            val inkPool = extraObstacles + textObstacles + handwriting
            val allKnownInk = if (correcting) observedInk else inkPool
            val blankTargetOnInkedPage = (cue.tone == PaperTone.FIRST_ERROR || cue.tone == PaperTone.ERROR ||
                cue.tone == PaperTone.CONSEQUENCE || cue.tone == PaperTone.REVIEW) &&
                (correcting || allKnownInk.isNotEmpty()) &&
                !CoachCanvasLayout.hasInkInside(item.targetSubRect, allKnownInk)
            val straddlingAmbiguous = !correcting && !isConsequence && allKnownInk.any { b ->
                val vOver = min(item.targetSubRect.bottom, b.bottom) - max(item.targetSubRect.top, b.top)
                val hOver = min(item.targetSubRect.right, b.right) - max(item.targetSubRect.left, b.left)
                vOver > 2f && hOver > 6f && vOver < b.height * .55f
            }
            var useSideMarkOnly = false
            var suppressMark = showPicture || item.step in unlocated || blankTargetOnInkedPage || correcting &&
                (item.step !in trustedMarks || opaqueImages.any { it.intersects(item.targetSubRect) })
            fun safeSideBracket(bracketSide: String): AndroidPath? {
                if (straddlingAmbiguous) {
                    suppressMark = true
                    return null
                }
                val dpMark = (REF_DP * paperScale).coerceIn(0.95f, 1.35f)
                val bx = if (bracketSide == "left") item.targetSubRect.left - 6f * dpMark else item.targetSubRect.right + 6f * dpMark
                val bracketBand = ScreenRect(bx - 7f, item.targetSubRect.top - 8f, bx + 7f, item.targetSubRect.bottom + 8f)
                val hitsInk = inkPool.any { obs -> obs.intersects(bracketBand) && !obs.inside(item.targetSubRect.expand(1f)) }
                if (hitsInk) {
                    // Omit crossing bracket while keeping useSideMarkOnly=true (no crossing box) and
                    // preserving the pointer arrow on multi-error pages like noisy Page 17 (#1 -> =4x).
                    return null
                }
                return buildHandBracket(item.targetSubRect, bracketSide, InkSpan.WHOLE, dpMark)
                    .asAndroidPath().let(::AndroidPath)
            }
            val markPathRef = if (suppressMark) null else when (cue.tone) {
                PaperTone.OK -> buildHandCheckmark(
                    androidx.compose.ui.geometry.Offset(item.fullStepRect.right + 6f * REF_DP * paperScale, item.fullStepRect.top),
                    18f * REF_DP * paperScale,
                ).asAndroidPath().let(::AndroidPath)
                PaperTone.FIRST_ERROR, PaperTone.ERROR, PaperTone.CONSEQUENCE -> {
                    useSideMarkOnly = true // Use the checked path verbatim. No additional frame inflation.
                    checkMark(item.step, item.targetSubRect, item.side == "left", isConsequence)
                        .also { if (it == null) suppressMark = true }
                }
                PaperTone.REVIEW -> {
                    val bracketSide = if (item.side == "left") "left" else "right"
                    if (!inline) {
                        if (CoachCanvasLayout.checkEdgeCutsInk(item.targetSubRect, inkPool) || straddlingAmbiguous) {
                            useSideMarkOnly = true
                            safeSideBracket(bracketSide)
                        } else null
                    } else {
                        if (CoachCanvasLayout.underlineCutsInk(item.targetSubRect, inkPool) || straddlingAmbiguous) {
                            safeSideBracket(bracketSide)
                        } else {
                            buildTightUnderline(item.targetSubRect, item.step, wavy = true, gapBelow = gapInfo.gapBelow)
                        }
                    }
                }
                PaperTone.HINT, PaperTone.NEXT_STEP -> when (item.mark) {
                    InkMark.UNDERLINE -> buildTightUnderline(item.targetSubRect, item.step, wavy = false, gapBelow = gapInfo.gapBelow)
                    InkMark.CIRCLE -> {
                        // An oval around a tall/wide block or densely packed printed lines cuts through headers & matrix digits.
                        // Use an oval ONLY for compact single-line targets with clear vertical margin; otherwise fall back to a
                        // lightweight side bracket facing the callout (or omit if even the bracket edge hits printed ink).
                        val dpMark = REF_DP * paperScale
                        val compactSingleLine = item.targetSubRect.height <= 42f && item.targetSubRect.width <= 260f
                        val clearVertical = gapInfo.gapAbove >= 14f && gapInfo.gapBelow >= 14f
                        val ovalTopBand = ScreenRect(
                            item.targetSubRect.left - 5f * dpMark,
                            item.targetSubRect.top - 5f * dpMark,
                            item.targetSubRect.right + 5f * dpMark,
                            item.targetSubRect.top + 3f,
                        )
                        val ovalBotBand = ScreenRect(
                            item.targetSubRect.left - 5f * dpMark,
                            item.targetSubRect.bottom - 3f,
                            item.targetSubRect.right + 5f * dpMark,
                            item.targetSubRect.bottom + 5f * dpMark,
                        )
                        val perimeterHitsPrinted = (textObstacles + extraObstacles).any { obs ->
                            !obs.inside(item.targetSubRect.expand(2f)) &&
                                (obs.intersects(ovalTopBand) || obs.intersects(ovalBotBand))
                        }
                        if (compactSingleLine && clearVertical && !perimeterHitsPrinted) {
                            val maxCirclePadY = (min(gapInfo.gapAbove, gapInfo.gapBelow) * 0.40f).coerceIn(2f, 5.5f * dpMark)
                            buildHandCircle(item.targetSubRect, item.step, dpMark, maxPadY = maxCirclePadY)
                                .asAndroidPath().let(::AndroidPath)
                        } else {
                            val bracketSide = if (item.side == "left") "left" else "right"
                            val bx = if (bracketSide == "left") item.targetSubRect.left - 6f * dpMark else item.targetSubRect.right + 6f * dpMark
                            val bracketBand = ScreenRect(bx - 5f, item.targetSubRect.top, bx + 5f, item.targetSubRect.bottom)
                            val hitsInk = (textObstacles + extraObstacles).any { obs -> obs.intersects(bracketBand) }
                            if (hitsInk) null
                            else buildHandBracket(item.targetSubRect, bracketSide, InkSpan.WHOLE, dpMark.coerceIn(0.95f, 1.35f))
                                .asAndroidPath().let(::AndroidPath)
                        }
                    }
                    InkMark.BRACKET -> buildHandBracket(item.targetSubRect, item.side, item.span, REF_DP * paperScale)
                        .asAndroidPath().let(::AndroidPath)
                    InkMark.ARROW -> null
                }
            }

            val leaderDist = hypot(item.leaderTo.x - item.leaderFrom.x, item.leaderTo.y - item.leaderFrom.y)
            val shouldDrawArrow = when {
                cue.tone == PaperTone.OK -> false
                suppressMark -> false
                !item.drawArrow -> false
                (correcting || activeHintAction != null) && leaderDist > 110f -> false
                // Prefer short or omitted arrows on merged consequences or ultra-tight adjacent cues
                isMergedConsequence && leaderDist <= 34f -> false
                isConsequence && item.compact && leaderDist <= 28f -> false
                else -> leaderDist >= 8f
            }
            val arrowPathRef = if (!shouldDrawArrow) null else {
                // When the note extends below a short result, its centre may be
                // several rows lower. Aim at the ink, not the padded lower edge.
                val y = item.targetSubRect.centerY
                val beside = activeHintAction != null && (item.side == "left" || item.side == "right") &&
                    y in (item.noteRect.top + 6f)..(item.noteRect.bottom - 6f)
                buildCurvedLeaderArrow(
                    if (beside) item.leaderFrom.copy(y = y) else item.leaderFrom,
                    if (beside) item.leaderTo.copy(y = y) else item.leaderTo,
                    item.step,
                    (if (inline) 1.05f else REF_DP * paperScale).coerceIn(0.95f, 1.4f),
                ).asAndroidPath().let(::AndroidPath).takeUnless { arrow ->
                    if (!correcting && activeHintAction == null) return@takeUnless false
                    // The curved path and arrowhead can stray outside a clear straight leader.
                    val bounds = RectF()
                    arrow.computeBounds(bounds, true)
                    bounds.inset(-1.5f, -1.5f)
                    val blocked = if (activeHintAction == null) markObstacles else markObstacles + handwriting
                    blocked.any { r ->
                        r != item.noteRect && bounds.intersects(r.left, r.top, r.right, r.bottom)
                    }
                }
            }

            val frozenLines = mutableListOf<FrozenTextLine>()
            var compactPaint: TextPaint? = null
            if (picture != null) {
                frozenLines.addAll(picture.lines)
            } else if (inline && !item.compact) {
                val (paint, text) = inlineNotes.getValue(item.step)
                paint.color = inkArgb
                frozenLines += FrozenTextLine(text.layout, paint, true, 4f)
            } else if (item.compact) {
                compactPaint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG).apply {
                    typeface = noteTypeface
                    textSize = (PRIMARY_TEXT_REF * (if (isConsequence) 0.78f else 0.88f) * paperScale).coerceIn(13f, 22f)
                    isFakeBoldText = !isConsequence
                    color = inkArgb
                }
            } else {
                var cursorY = padYRef
                val laid = bubbleLayouts[item.step].orEmpty()
                laid.forEachIndexed { idx, (tp, res) ->
                    val isPrimary = idx == 0
                    tp.color = inkArgb
                    frozenLines += FrozenTextLine(res.layout, tp, isPrimary, cursorY, cursorY, cursorY + res.heightPx)
                    cursorY += res.heightPx + lineGapRef
                }
            }

            val visibleText = if (item.compact) cue.compactGlyph else cue.allLines.joinToString("\n")
            val fPadTop = min(3.2f * REF_DP * paperScale, max(1.5f, gapInfo.gapAbove * 0.40f))
            val fPadBot = min(3.2f * REF_DP * paperScale, max(1.5f, gapInfo.gapBelow * 0.40f))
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
                picture = picture,
                inlineInk = if (inline) inkArgb else null,
                padXRef = padXRef,
                strokeScale = paperScale,
                framePadTopRef = fPadTop,
                framePadBottomRef = fPadBot,
                mergedConsequence = isMergedConsequence,
                sideMarkOnly = useSideMarkOnly,
                suppressTargetMark = suppressMark,
            )
        }

        return FrozenScene(
            refHeight = refHeight,
            items = frozenItems,
            overflowSteps = finalLayout.overflowSteps,
            overflowMarks = overflowMarks,
        )
    }

    private fun buildTightUnderline(rect: ScreenRect, step: Int, wavy: Boolean, gapBelow: Float): AndroidPath {
        val offset = min(3.2f, max(1.0f, gapBelow * 0.34f))
        val amp = min(2.3f, max(0.8f, gapBelow * 0.22f))
        return buildHandUnderline(
            rect = rect,
            step = step,
            wavy = wavy,
            doubleStroke = false,
            dpPx = 1.15f,
            yOffsetPx = offset,
            waveAmpPx = amp,
        ).asAndroidPath().let(::AndroidPath)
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
            // 1. Boxed selection area frame in document space — show only when no paper annotations
            // are active so we never stack nested dashed frames on top of each other.
            if (area != null && (activeScene == null || activeScene.items.isEmpty())) {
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
                if (ov.pathRef != null) {
                    strokePaint.color = inkColor
                    strokePaint.alpha = (255 * 0.86f).roundToInt()
                    strokePaint.strokeWidth = 2.2f * REF_DP
                    strokePaint.pathEffect = null
                    drawAndroidPathPartial(canvas, ov.pathRef, markFrac, strokePaint)
                }
            }

            // 3. Frozen paper annotations (marks + arrows + crisp proportionally-scaled math bubbles)
            for (item in activeScene.items) {
                // Picture owns its whole drawing and hit area. Never layer the pen marks
                // or the Skydive leader underneath it, including the first animation frames.
                if (item.picture != null) {
                    if (textFrac > 0.01f) item.picture.draw(canvas, item.noteRectRef, textFrac)
                    continue
                }
                val inkColor = item.inlineInk ?: toneColor(item.tone).toArgb()
                val sc = item.strokeScale.coerceIn(0.6f, 1.0f)
                if (item.inlineInk != null) {
                    strokePaint.color = inkColor
                    strokePaint.alpha = (255 * if (item.tone == PaperTone.CONSEQUENCE) 0.72f else 0.94f).roundToInt()
                    strokePaint.strokeWidth = (if (item.tone == PaperTone.FIRST_ERROR) 2.5f else 1.75f) * sc.coerceAtLeast(0.78f)
                    strokePaint.pathEffect = if (item.tone == PaperTone.CONSEQUENCE && !item.mergedConsequence) dashEffect else null
                    item.markPathRef?.let { drawAndroidPathPartial(canvas, it, markFrac, strokePaint) }
                    strokePaint.pathEffect = null
                    strokePaint.strokeWidth = 1.65f * sc.coerceAtLeast(0.78f)
                    item.arrowPathRef?.let { drawAndroidPathPartial(canvas, it, arrowFrac, strokePaint) }
                    val a = (255f * textFrac * if (item.tone == PaperTone.CONSEQUENCE) 0.86f else 1f).roundToInt().coerceIn(0, 255)
                    item.compactPaint?.let {
                        it.color = inkColor
                        it.alpha = a
                        canvas.drawText(item.compactGlyph, item.noteRectRef.left + 4f, item.noteRectRef.centerY() - (it.ascent()+it.descent())/2f, it)
                    }
                    for (line in item.textLines) {
                        line.paint.alpha = a
                        canvas.save()
                        canvas.translate(item.noteRectRef.left + 5f, item.noteRectRef.top + line.offsetY)
                        line.layout.draw(canvas)
                        canvas.restore()
                    }
                    continue
                }
                val strokeW = (if (item.tone == PaperTone.FIRST_ERROR) 2.0f else if (item.tone == PaperTone.CONSEQUENCE) 1.45f else 1.65f) * REF_DP * sc

                when (item.tone) {
                    PaperTone.OK -> {
                        if (item.markPathRef != null) {
                            strokePaint.color = inkColor
                            strokePaint.alpha = (255 * 0.92f).roundToInt()
                            strokePaint.strokeWidth = 2.2f * REF_DP * sc
                            strokePaint.pathEffect = null
                            drawAndroidPathPartial(canvas, item.markPathRef, markFrac, strokePaint)
                        }
                    }
                    PaperTone.FIRST_ERROR, PaperTone.ERROR, PaperTone.CONSEQUENCE, PaperTone.REVIEW -> {
                        if (item.suppressTargetMark || (item.sideMarkOnly && item.markPathRef == null)) {
                            // Unreliable/crowded target: avoid drawing a crossing closed frame;
                            // keep arrow (when non-ambiguous) and readable callout bubble.
                        } else if ((item.mergedConsequence || item.sideMarkOnly) && item.markPathRef != null) {
                            // Subtle non-crossing side bracket for merged consequences or unstable noisy boxes
                            strokePaint.color = inkColor
                            strokePaint.alpha = (255 * (if (item.tone == PaperTone.CONSEQUENCE) 0.62f else 0.86f) * markFrac).roundToInt()
                            strokePaint.strokeWidth = (if (item.tone == PaperTone.FIRST_ERROR) 1.85f else 1.55f) * REF_DP * sc
                            strokePaint.pathEffect = null
                            drawAndroidPathPartial(canvas, item.markPathRef, markFrac, strokePaint)
                        } else {
                            val padX = 3.2f * REF_DP * sc
                            val padTop = item.framePadTopRef
                            val padBot = item.framePadBottomRef
                            val rW = max(item.targetRectRef.width() + padX * 2f, 16f * REF_DP * sc)
                            val rH = max(item.targetRectRef.height() + padTop + padBot, 14f * REF_DP * sc)
                            scratchRect.set(
                                item.targetRectRef.left - padX,
                                item.targetRectRef.top - padTop,
                                item.targetRectRef.left - padX + rW,
                                item.targetRectRef.top - padTop + rH,
                            )
                            val dashed = item.tone == PaperTone.CONSEQUENCE || item.tone == PaperTone.REVIEW
                            fillPaint.color = inkColor
                            fillPaint.alpha = (255 * (if (item.tone == PaperTone.FIRST_ERROR) 0.09f else 0.05f) * markFrac).roundToInt()
                            canvas.drawRoundRect(scratchRect, 5f * REF_DP * sc, 5f * REF_DP * sc, fillPaint)

                            strokePaint.color = inkColor
                            strokePaint.alpha = (255 * (if (item.tone == PaperTone.CONSEQUENCE) 0.68f else 0.88f) * markFrac).roundToInt()
                            strokePaint.strokeWidth = strokeW
                            strokePaint.pathEffect = if (dashed) dashEffect else null
                            canvas.drawRoundRect(scratchRect, 5f * REF_DP * sc, 5f * REF_DP * sc, strokePaint)
                            strokePaint.pathEffect = null
                        }

                        if (item.arrowPathRef != null) {
                            strokePaint.color = inkColor
                            strokePaint.alpha = (255 * (if (item.tone == PaperTone.CONSEQUENCE) 0.68f else 0.85f)).roundToInt()
                            strokePaint.strokeWidth = 1.55f * REF_DP * sc
                            drawAndroidPathPartial(canvas, item.arrowPathRef, arrowFrac, strokePaint)
                        }
                    }
                    PaperTone.HINT, PaperTone.NEXT_STEP -> {
                        if (item.markPathRef != null) {
                            strokePaint.color = inkColor
                            strokePaint.alpha = (255 * 0.78f).roundToInt()
                            strokePaint.strokeWidth = strokeW
                            strokePaint.pathEffect = null
                            drawAndroidPathPartial(canvas, item.markPathRef, markFrac, strokePaint)
                        }
                        if (item.arrowPathRef != null) {
                            val arrowProg = if (item.mark == InkMark.ARROW) markFrac else arrowFrac
                            strokePaint.color = inkColor
                            strokePaint.alpha = (255 * 0.78f).roundToInt()
                            strokePaint.strokeWidth = 1.5f * REF_DP * sc
                            strokePaint.pathEffect = null
                            drawAndroidPathPartial(canvas, item.arrowPathRef, arrowProg, strokePaint)
                        }
                    }
                }

                if (textFrac > 0.01f) {
                    val isDeEmphasized = item.tone == PaperTone.CONSEQUENCE
                    val alphaInt = (255f * textFrac * if (isDeEmphasized) 0.88f else 1f).roundToInt().coerceIn(0, 255)
                    val bubbleFill = bubbleFillColor(item.tone)
                    val radius = (8.5f * REF_DP * sc).coerceIn(6f, 14f)
                    fillPaint.color = bubbleFill.toArgb()
                    fillPaint.alpha = (255f * bubbleFill.alpha * (if (isDeEmphasized) 0.84f else 1f) * textFrac).roundToInt().coerceIn(0, 255)
                    canvas.drawRoundRect(item.noteRectRef, radius, radius, fillPaint)

                    strokePaint.color = inkColor
                    strokePaint.alpha = (255f * (if (isDeEmphasized) 0.34f else 0.44f) * textFrac).roundToInt().coerceIn(0, 255)
                    strokePaint.strokeWidth = (1.05f * REF_DP * sc).coerceIn(1f, 2f)
                    strokePaint.pathEffect = null
                    canvas.drawRoundRect(item.noteRectRef, radius, radius, strokePaint)

                    if (item.compact) {
                        val cp = item.compactPaint
                        if (cp != null) {
                            cp.color = inkColor
                            cp.alpha = alphaInt
                            val baseline = item.noteRectRef.centerY() - (cp.ascent() + cp.descent()) * 0.5f
                            val textW = cp.measureText(item.compactGlyph)
                            canvas.drawText(item.compactGlyph, item.noteRectRef.centerX() - textW * 0.5f, baseline, cp)
                        }
                    } else {
                        for (line in item.textLines) {
                            line.paint.color = inkColor
                            line.paint.alpha = if (line.isPrimary) alphaInt else (alphaInt * 0.90f).roundToInt()
                            canvas.save()
                            canvas.translate(item.noteRectRef.left + item.padXRef, item.noteRectRef.top + line.offsetY)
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
        // Step IDs are positive. A dedicated hit target cannot select an unrelated mistake.
        const val ADVANCE_HINT = -1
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

/**
 * Adaptive paper font scale computed in canonical document reference space ([SkydiveCoachPainter.REF_WIDTH]).
 * Keeps compact university math / dense PDFs crisp without oversized labels, and large handwriting balanced.
 */
internal fun computeAdaptiveTextScale(
    cueTargetHeights: List<Float>,
    allStepHeights: List<Float>,
    cueCount: Int,
): Float {
    val samples = (cueTargetHeights.ifEmpty { allStepHeights }).filter { it.isFinite() && it > 4f }.sorted()
    val medianH = if (samples.isNotEmpty()) samples[samples.size / 2] else 68f
    val byHeight = when {
        medianH < 36f -> 0.80f
        medianH < 52f -> 0.86f
        medianH < 72f -> 0.92f
        medianH < 105f -> 0.97f
        else -> 1.00f
    }
    val crowdPenalty = if (cueCount >= 3) 0.94f else 1.0f
    return (byHeight * crowdPenalty).coerceIn(0.76f, 1.00f)
}

/** Detects overlapping or co-located target boxes among cues (e.g., two CHECK errors on the same expression). */
internal fun computeOverlapGroups(
    cues: List<PaperCue>,
    boxByStep: Map<Int, ScreenRect>,
): Map<Int, List<Int>> {
    val out = mutableMapOf<Int, MutableList<Int>>()
    for (c in cues) out[c.step] = mutableListOf(c.step)
    for (i in cues.indices) {
        val a = cues[i]
        val ra = boxByStep[a.step] ?: continue
        for (j in i + 1 until cues.size) {
            val b = cues[j]
            val rb = boxByStep[b.step] ?: continue
            val interW = (min(ra.right, rb.right) - max(ra.left, rb.left)).coerceAtLeast(0f)
            val interH = (min(ra.bottom, rb.bottom) - max(ra.top, rb.top)).coerceAtLeast(0f)
            val interArea = interW * interH
            val minArea = min(ra.width * ra.height, rb.width * rb.height).coerceAtLeast(1f)
            val close = hypot(ra.centerX - rb.centerX, ra.centerY - rb.centerY) < 28f * SkydiveCoachPainter.REF_DP
            if (interArea / minArea > 0.20f || close) {
                out[a.step]?.add(b.step)
                out[b.step]?.add(a.step)
            }
        }
    }
    return out.mapValues { (_, list) -> list.distinct().sorted() }
}
