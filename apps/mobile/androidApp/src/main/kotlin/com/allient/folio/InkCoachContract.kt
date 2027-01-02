package com.allient.folio

/** questionId identifies an immutable stem. Replace it when the stem changes. */
internal data class InkQuestion(val noteId: String, val pageId: String, val questionId: String) {
    init { require(listOf(noteId, pageId, questionId).all { it.isNotBlank() && it.length <= 256 }) }
}

/** Monotonically increasing within one editor session, even after undo or switching back. */
internal data class InkVersion(val question: InkQuestion, val revision: Long)

/** Page fractions like InkPoint, before zoom/pan. Infinite paper may extend beyond [0,1]. */
internal data class InkRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width get() = right - left
    val height get() = bottom - top
    val centerX get() = (left + right) * .5f
    val centerY get() = (top + bottom) * .5f
    init {
        require(width.isFinite() && height.isFinite() && width > 0 && height > 0)
    }
}

/** Normalized [0, 1] bounding box relative to the inner 1:1 region content rect. */
internal data class NormalizedBox(val x1: Float, val y1: Float, val x2: Float, val y2: Float) {
    init {
        require(x1.isFinite() && y1.isFinite() && x2.isFinite() && y2.isFinite())
        require(x1 in 0f..1f && y1 in 0f..1f && x2 in 0f..1f && y2 in 0f..1f)
        require(x2 > x1 && y2 > y1)
    }

    fun toDocumentRect(area: InkRect): InkRect {
        val l = (area.left + x1 * area.width).coerceAtMost(Math.nextDown(area.right))
        val t = (area.top + y1 * area.height).coerceAtMost(Math.nextDown(area.bottom))
        val r = (area.left + x2 * area.width).coerceIn(Math.nextUp(l),area.right)
        val b = (area.top + y2 * area.height).coerceIn(Math.nextUp(t),area.bottom)
        return InkRect(l, t, r, b)
    }
}

internal data class InkStepBox(
    val version: InkVersion, val step: Int, val bounds: InkRect,
    val strokeIds: List<String>, val lastOrder: Int,
    /** Only a search region for placing text. Never mark, point at, or hit-test its bounds. */
    val regionOnly: Boolean = false,
)

internal enum class InkAction {
    SOLVE, HINT, VISUAL, NEXT_STEP, CHECK;

    /** True for modes that return normalized spatial anchor/error boxes relative to the inner 1:1 crop. */
    val usesRuler: Boolean get() = this == HINT || this == NEXT_STEP || this == CHECK
}

internal enum class InkTip { HINT, ERROR }
internal enum class InkReviewSource { STEM, ANSWER }
internal enum class InkReviewReason(val label: String) {
    SYMBOL("符号不清，请核对原图或重写"),
    LAYOUT("分行或顺序不清，请重新选择区域"),
    CONTEXT("缺少上下文，请补充题干或相关步骤"),
}

internal enum class InkMark { UNDERLINE, CIRCLE, ARROW, BRACKET }
/** Coarse thirds of the local line box, never a glyph or pixel location. */
internal enum class InkSpan { WHOLE, LEFT, MIDDLE, RIGHT }
internal enum class InkOfflineSource(val label: String) {
    HANDWRITING("本机手写转写"), OCR("本机图片文字识别，手写与公式请核对"),
}

/** Legacy directions still provide four local prompts when no paper hints were supplied. */
internal enum class InkDirection(val wire: String, val prompts: List<String>) {
    BALANCE("balance", listOf(
        "等号两侧各有哪些项？", "要保持等式成立，两边的操作有什么关系？",
        "把两边分别做过的运算说一遍，是否一致？", "在草稿上分两列写出两侧的运算，先不要合并，再逐项对照。")),
    SIGN("sign", listOf(
        "哪些符号需要再看一眼？", "这里的负号作用在哪一部分？",
        "负号影响的是一个数、一项，还是整个括号？", "把带符号的项分别圈出，保留括号重新抄一遍，再核对符号。")),
    DOMAIN("domain", listOf(
        "哪些量的取值可能受限制？", "每个式子在什么条件下有意义？",
        "这一步用到的运算对所有取值都适用吗？", "在旁边列出每个运算的使用条件，再对照题设逐项筛查。")),
    UNIT("unit", listOf(
        "这一行各个量分别代表什么？", "每个量使用的是什么单位？",
        "放在一起比较的量，单位和数量级一致吗？", "只写单位，按式中的运算顺序化简，再与目标量的单位对照。")),
    GENERAL("general", listOf(
        "这一行准备解决什么问题？", "可以用题目中的哪条条件检查它？",
        "写出这一步依据的规则，它的条件都满足吗？", "把这一行拆成一次只做一个操作的小步骤，再逐个核对。"));

    fun prompt(step: Int, level: Int): String = "第 ${step} 步 · " + prompts[level.coerceIn(1,4) - 1]
}

internal data class InkSolutionStep(
    val title: String,
    val content: String,
)

internal data class InkSolution(
    val title: String,
    val steps: List<InkSolutionStep>,
    val finalAnswer: String,
    val keyPoints: List<String> = emptyList(),
) {
    /** Formatted editable clean-math text ready to paste onto the notebook page. */
    fun toPasteText(): String = buildString {
        if (title.isNotBlank()) appendLine(formatMathPlain(title.trim()))
        steps.forEachIndexed { idx, s ->
            if (s.title.isNotBlank()) appendLine("${idx + 1}. ${formatMathPlain(s.title.trim())}")
            if (s.content.isNotBlank()) appendLine(formatMathPlain(s.content.trim()))
        }
        if (finalAnswer.isNotBlank()) {
            if (isNotEmpty()) appendLine()
            append("答案：").append(formatMathPlain(finalAnswer.trim()))
        }
        if (keyPoints.isNotEmpty()) {
            appendLine()
            append("要点：").append(keyPoints.joinToString("；") { formatMathPlain(it.trim()) })
        }
    }.trim()
}

/** Pure-Kotlin declarative diagram primitives for safe local rendering (zero WebView/JS execution). */
internal sealed interface DiagramElement {
    data class Point(
        val x: Float, val y: Float, val label: String = "", val labelPos: String = "tr",
        val color: String = "ink", val filled: Boolean = true,
    ) : DiagramElement

    data class Segment(
        val x1: Float, val y1: Float, val x2: Float, val y2: Float,
        val color: String = "ink", val dashed: Boolean = false,
        val label: String = "", val ticks: Int = 0, val strokeWidth: Float = 2.5f,
    ) : DiagramElement

    data class Arrow(
        val x1: Float, val y1: Float, val x2: Float, val y2: Float,
        val color: String = "red", val dashed: Boolean = false,
        val label: String = "", val strokeWidth: Float = 2.8f,
    ) : DiagramElement

    data class Circle(
        val cx: Float, val cy: Float, val radius: Float,
        val color: String = "blue", val fill: String? = null, val dashed: Boolean = false,
        val startAngle: Float? = null, val endAngle: Float? = null, val label: String = "",
    ) : DiagramElement

    data class Polygon(
        val points: List<Pair<Float, Float>>,
        val color: String = "ink", val fill: String? = null,
        val dashed: Boolean = false, val label: String = "",
    ) : DiagramElement

    data class Polyline(
        val points: List<Pair<Float, Float>>,
        val color: String = "blue", val dashed: Boolean = false,
        val smooth: Boolean = false, val label: String = "",
    ) : DiagramElement

    data class Angle(
        val vertex: Pair<Float, Float>, val from: Pair<Float, Float>, val to: Pair<Float, Float>,
        val rightAngle: Boolean = false, val label: String = "", val color: String = "orange",
    ) : DiagramElement

    data class Curve(
        val expr: String, val domain: Pair<Float, Float>? = null,
        val color: String = "blue", val dashed: Boolean = false,
        val label: String = "", val shadeToZero: Boolean = false,
    ) : DiagramElement

    data class Label(
        val x: Float, val y: Float, val text: String,
        val color: String = "ink", val size: Float = 16f,
    ) : DiagramElement
}

internal data class InkDiagram(
    val title: String,
    val caption: String = "",
    val xRange: Pair<Float, Float> = -5f to 5f,
    val yRange: Pair<Float, Float> = -5f to 5f,
    val equalAspect: Boolean = true,
    val showAxes: Boolean = false,
    val showGrid: Boolean = false,
    val xLabel: String = "x",
    val yLabel: String = "y",
    val elements: List<DiagramElement> = emptyList(),
)

internal data class SavedCoachDiagram(
    val relativePath: String,
    val widthPx: Int,
    val heightPx: Int,
)

internal data class InkRenderedRegion(
    val jpeg: String,
    val width: Int = 0,
    val height: Int = 0,
    val hasRuler: Boolean = false,
)

internal data class CanvasHintOverlay(
    val box: InkStepBox, val type: InkTip, val shortTip: String,
    val detail: String, val knowledgeTag: String,
    val dependsOnStep: Int? = null,
    val direction: InkDirection? = null,
    val mark: InkMark = InkMark.UNDERLINE,
    val span: InkSpan = InkSpan.WHOLE,
    val guide: String? = null,
    private val hints: List<String> = emptyList(),
    val normalizedBox: NormalizedBox? = null,
) {
    val usesTemplate get() = type == InkTip.HINT && hints.isEmpty()
    val hintCount get() = when {
        type != InkTip.HINT -> 0
        hints.isEmpty() -> 4
        else -> hints.size
    }

    /** Only the label for the visible level is exposed, never a future prompt. */
    fun hintStageAt(level: Int): String {
        require(type == InkTip.HINT)
        val index = level.coerceIn(1, hintCount)
        return when {
            '□' in hintAt(index) -> "试填一步"
            index == 1 -> "观察"
            index == 2 -> "选方法"
            index == 3 -> "试一步"
            else -> "自查"
        }
    }

    fun hintAt(level: Int): String {
        require(type == InkTip.HINT)
        if (hints.isNotEmpty()) return hints[level.coerceIn(1,hints.size) - 1]
        return (direction ?: InkDirection.GENERAL).prompt(box.step,level)
    }
}

internal data class InkArchive(val summary: String, val problemType: String, val mistakeTags: List<String>)
internal enum class InkCheckState { NEEDS_REVIEW, UNANSWERED, INSUFFICIENT, VERIFIED, ERRORS }

/** Displayable, bounded facts only. Never keep the provider's scratchpad or raw response. */
internal data class InkCheck(val state: InkCheckState, val evidence: String = "", val recomputed:Boolean = false)

internal data class InkReport(
    val version: InkVersion, val action: InkAction, val stem: String,
    val overlays: List<CanvasHintOverlay>, val archive: InkArchive?,
    val solution: InkSolution? = null,
    val diagram: InkDiagram? = null,
    val check: InkCheck? = null,
    val incomplete: Boolean = false,
    val reference: String = "",
) {
    val checkState: InkCheckState?
        get() = if (action != InkAction.CHECK) null else check?.state ?: InkCheckState.INSUFFICIENT

    fun canShowPass(current: InkVersion): Boolean =
        !incomplete && version == current && checkState == InkCheckState.VERIFIED &&
            !check?.evidence.isNullOrBlank() && overlays.isEmpty() && stem.isNotBlank() &&
            archive != null && archive.summary.isNotBlank() && archive.problemType.isNotBlank() &&
            archive.mistakeTags.isEmpty() && !CoachChecks.doubtful(archive.summary)

    fun practiceStatus(current: InkVersion): String? = when {
        canShowPass(current) -> "passed"
        canArchive(current) -> "needs_review"
        else -> null
    }


    val independentErrors get() = overlays.filter { it.type == InkTip.ERROR && it.dependsOnStep == null }
        .sortedBy { it.box.step }
    val firstError get() = independentErrors.firstOrNull()

    /** Also checked at the persistence boundary, independent of whether the UI shows its button. */
    fun canArchive(current: InkVersion): Boolean {
        if (incomplete || version != current || checkState != InkCheckState.ERRORS || archive?.mistakeTags.isNullOrEmpty() ||
            stem.isBlank() || archive.summary.isBlank() || archive.problemType.isBlank() ||
            archive.mistakeTags.any { !CoachChecks.meaningful(it) } || CoachChecks.doubtful(archive.summary) ||
            CoachChecks.claimsSuccess(archive.summary)) return false
        return overlays.none { it.box.regionOnly } && hasValidErrorGraph(current)
    }

    fun hasValidErrorGraph(current: InkVersion): Boolean {
        val roots = independentErrors.map { it.box.step }.toSet()
        return roots.isNotEmpty() && overlays.distinctBy { it.box.step }.size == overlays.size && overlays.all {
            val cause = it.dependsOnStep
            it.box.version == current && it.type == InkTip.ERROR && it.box.step > 0 &&
                (if (cause == null) it.shortTip.isNotBlank() && it.detail.isNotBlank() && it.knowledgeTag.isNotBlank()
                 else cause < it.box.step && cause in roots)
        }
    }
}

internal sealed interface InkStem {
    /**
     * Primary 1:1 single-region flow (1 image call).
     * Optional [contextText] supplies known problem text (e.g. from ActivePractice)
     * without requiring a separate stem crop or an extra network call.
     */
    data class Region(val contextText: String? = null) : InkStem {
        init { require(contextText == null || (contextText.isNotBlank() && contextText.length <= 6000)) }
    }
    data class Text(val value: String) : InkStem {
        init { require(value.isNotBlank() && value.length <= 6000) }
    }
    /** Resolve from QuestionPictures on historyIO, or from an unsaved confirmed QuestionCapture. */
    class Picture(val jpeg: suspend () -> String?) : InkStem
}

internal const val MAX_GUIDANCE = 5

internal data class InkRequest(
    val version: InkVersion,
    val action: InkAction,
    val stem: InkStem,
    val forceSolve: Boolean = false,
    val scan: CoachScan? = null,
    /** Editor-only, never serialized. Applies to preparation, confirmation and every physical image POST. */
    val canSendRegion: ((InkRect) -> Boolean)? = null,
)
internal data class InkBudget(val used: Int, val limit: Int?, val busy: Boolean)
internal enum class InkError { STALE, BUSY, EMPTY, TOO_MANY_STEPS, BUDGET, MISSING_STEM, IMAGE,
    UNCONFIGURED, TIMEOUT, TRANSPORT, INVALID_RESPONSE, OFFLINE_UNAVAILABLE,
    INPUT_LIMIT, PROVIDER_CONFIG, PROVIDER_BUSY, RATE_LIMIT, NO_REPLY, INCOMPLETE, REFUSED, BAD_ENVELOPE,
    BAD_JSON, BAD_STEM, STEP_MISMATCH, BLOCKED_HINT, NO_SPECIFIC_HINT }

/** Prepare locally, show exact 1:1 preview image, then explicitly confirm this exact preview. */
internal class InkPreview internal constructor(
    val request: InkRequest, val steps: List<InkStepBox>, val answerJpeg: String,
    val stemJpeg: String?, val stemText: String?,
    val hasRuler: Boolean = false,
    val regionWidth: Int = 0,
    val regionHeight: Int = 0,
) {
    /** Alias for [answerJpeg]: the exact 1:1 rendered region JPEG data URL. */
    val regionJpeg: String get() = answerJpeg
}

internal sealed interface InkResult {
    data class Preview(val value: InkPreview) : InkResult
    data class Ready(val report: InkReport, val cached: Boolean) : InkResult
    /** Keep the confirmed preview for comparison. A correction always requires a new preview. */
    data class NeedsReview(
        val version: InkVersion, val source: InkReviewSource, val step: Int?, val reason: InkReviewReason,
    ) : InkResult
    /** Local transcript only. Never eligible for a grade or an archive. */
    data class Offline(
        val version: InkVersion, val transcript: String,
        val source: InkOfflineSource = InkOfflineSource.HANDWRITING,
    ) : InkResult
    data class Failed(val error: InkError) : InkResult
}

internal interface InkTutor {
    val budget: InkBudget
    fun bind(snapshot: InkSheet): Boolean
    fun invalidate(revision: Long)
    suspend fun prepare(request: InkRequest): InkResult
    suspend fun confirm(preview: InkPreview): InkResult
    suspend fun offline(version: InkVersion): InkResult
}

/** New provider per call. No history, tools, IDs, coordinates or page data. */
internal fun interface CoachTransport {
    suspend fun complete(system: String, input: String, jpeg: String?): String

    val supportsParameterRetry: Boolean get() = false

    /** Production calls this gate immediately before each image POST. */
    suspend fun send(system: String, input: String, jpeg: String, dispatch: () -> Unit): String {
        dispatch()
        return complete(system,input,jpeg)
    }
}
