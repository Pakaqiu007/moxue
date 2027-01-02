package com.allient.folio

import android.text.TextPaint
import androidx.compose.ui.geometry.Offset
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt


internal data class FloatingCardVerticalBudget(
    val maxCardHeightPx: Float,
    val compactChrome: Boolean,
    val collapseToMiniBar: Boolean,
    val preferWideBand: Boolean,
    /** +1 prefers open band below content, -1 prefers open band above content, 0 = side-column mode. */
    val preferredBand: Int = 0,
)

internal data class InterLineClearance(val gapAbove: Float, val gapBelow: Float)

internal data class ConsequenceGroup(
    val dependsOnStep: Int,
    val overlays: List<CanvasHintOverlay>,
    val mergedRect: ScreenRect,
) {
    val primaryStep: Int get() = overlays.first().box.step
    val count: Int get() = overlays.size
}

/**
 * Pure geometry helpers for readable, non-overlapping on-paper annotations, movable side-docked
 * cards, and viewport-aware floating bar placement. Zero problem-specific hardcoding.
 */
internal object CoachCanvasLayout {

    /**
     * Aspect-aware paper font scale so landscape exam sheets (e.g. 3000x2120, aspect ~0.71)
     * render marginalia proportional to real printed/handwritten text instead of 2x oversized bubbles.
     */
    fun paperScale(
        cueTargetHeights: List<Float>,
        allStepHeights: List<Float>,
        cueCount: Int,
        aspect: Float,
    ): Float {
        val base = computeAdaptiveTextScale(cueTargetHeights, allStepHeights, cueCount)
        val safeAspect = aspect.takeIf { it.isFinite() && it > 0.1f } ?: 1.4f
        // Portrait A4 (~1.41) keeps ~1.0; landscape 3000x2120 (~0.71) scales down cleanly so
        // ref-space font matches real printed/handwritten line height.
        val aspectFactor = if (safeAspect < 1.15f) {
            (0.60f + (safeAspect - 0.55f) * 0.62f).coerceIn(0.64f, 0.96f)
        } else 1.0f
        return (base * aspectFactor).coerceIn(0.56f, 0.96f)
    }

    /**
     * Clusters fine-grained ink runs (e.g. from [scanCachedPdfInkBands] or measured texts) into
     * compact per-line ink bands so noisy boxes on scanned/photo handwriting align cleanly to actual
     * lines without straddling adjacent rows.
     */
    fun extractInkLineBands(obstacles: List<ScreenRect>): List<ScreenRect> {
        val raw = obstacles.filter { it.width in 4f..960f && it.height in 2f..110f }
            .sortedWith(compareBy({ it.top }, { it.left }))
        if (raw.isEmpty()) return emptyList()
        val merged = mutableListOf<ScreenRect>()
        val padX = 30f
        // scanCachedPdfInkBands already expands each row strip by 1.5f; keep padY tight so
        // contiguous strips of one handwritten line merge without fusing adjacent rows (=4x vs =>4x=y).
        val padY = 0.8f
        for (r in raw) {
            var joined = false
            for (idx in merged.lastIndex downTo max(0, merged.size - 14)) {
                val m = merged[idx]
                if (r.top <= m.bottom + padY && r.bottom >= m.top - padY &&
                    r.left <= m.right + padX && r.right >= m.left - padX
                ) {
                    merged[idx] = ScreenRect(min(m.left, r.left), min(m.top, r.top), max(m.right, r.right), max(m.bottom, r.bottom))
                    joined = true
                    break
                }
            }
            if (!joined) merged += r
        }
        return merged.filter { it.width >= 10f && it.height >= 6f }.sortedBy { it.centerY }
    }

    /**
     * Returns true when a CHECK target box's horizontal top or bottom border would slice through
     * detected ink/text strokes (unstable localization), signaling the painter to use a clean
     * side bracket instead of a crossing closed rectangle.
     */
    fun checkEdgeCutsInk(target: ScreenRect, obstacles: List<ScreenRect>): Boolean {
        val innerTolerance = target.expand(2.5f)
        for (obs in obstacles) {
            if (obs == target || obs.inside(innerTolerance)) continue
            val hOverlap = min(target.right, obs.right) - max(target.left, obs.left)
            if (hOverlap < 6f) continue
            val cutsTop = obs.top < target.top - 1.5f && obs.bottom > target.top + 1.5f
            val cutsBot = obs.top < target.bottom - 1.5f && obs.bottom > target.bottom + 1.5f
            if (cutsTop || cutsBot) return true
        }
        return false
    }

    /**
     * Returns true when an inline underline immediately below [target] would collide with ink/text
     * on the next line (e.g. noisy box bottom landing inside the following row).
     */
    fun underlineCutsInk(target: ScreenRect, obstacles: List<ScreenRect>): Boolean {
        val innerTolerance = target.expand(2.5f)
        val strip = ScreenRect(target.left, target.bottom - 0.5f, target.right, target.bottom + 4.5f)
        for (obs in obstacles) {
            if (obs == target || obs.inside(innerTolerance)) continue
            val hOverlap = min(strip.right, obs.right) - max(strip.left, obs.left)
            if (hOverlap < 6f) continue
            if (obs.intersects(strip)) return true
        }
        return false
    }

    /**
     * Returns true when [target] actually overlaps at least one detected ink stroke, scanned ink
     * band, or printed text obstacle. Used to avoid drawing fake red boxes, underlines, or arrows
     * pointing at empty whitespace when the model returned an unrelated blank box.
     */
    fun hasInkInside(target: ScreenRect, obstacles: List<ScreenRect>): Boolean {
        val probe = target.expand(3f)
        for (obs in obstacles) {
            if (obs.intersects(probe)) return true
        }
        return false
    }

    /**
     * Refines CHECK target boxes that straddle gaps between actual handwritten lines in [sheetSteps]
     * (or scanned/image ink line bands in [fallbackLineBands]) while preserving exact monotonic step
     * ordering and never jumping wildly to unrelated distant lines.
     */
    fun alignCheckTargetBoxes(
        overlays: List<CanvasHintOverlay>,
        sheetSteps: List<InkStepBox>,
        docToRef: (InkRect) -> ScreenRect,
        fallbackLineBands: List<ScreenRect> = emptyList(),
    ): Map<Int, ScreenRect> {
        val initial = overlays.associate { it.box.step to docToRef(it.box.bounds) }
        if (overlays.isEmpty()) return initial

        val liveRects = sheetSteps.map { it.step to docToRef(it.bounds) }
        val extraBands = fallbackLineBands.filter { band ->
            liveRects.none { (_, live) ->
                val vOver = min(live.bottom, band.bottom) - max(live.top, band.top)
                val hOver = min(live.right, band.right) - max(live.left, band.left)
                vOver > min(live.height, band.height) * 0.35f && hOver > 0f
            }
        }
        val stepRects: List<Pair<Int, ScreenRect>> = (liveRects + extraBands.mapIndexed { idx, rect -> -(idx + 1) to rect })
            .sortedBy { it.second.centerY }
        if (stepRects.isEmpty()) return initial

        val result = initial.toMutableMap()
        val ordered = overlays.sortedWith(compareBy({ docToRef(it.box.bounds).centerY }, { it.box.step }))

        // For each overlay, find candidate lines that actually overlap it.
        // Fallback (scanned/printed) bands require strict positive horizontal & vertical overlap and
        // single-line height proportionality so blank boxes NEVER jump to unrelated lines and dense
        // multi-line blocks NEVER swallow adjacent stem/answer lines.
        fun candidateLines(raw: ScreenRect): List<Int> {
            val out = mutableListOf<Int>()
            for ((idx, pair) in stepRects.withIndex()) {
                val isFallback = pair.first < 0
                val sr = pair.second
                val hOverlap = min(raw.right, sr.right) - max(raw.left, sr.left)
                val vOverlap = min(raw.bottom, sr.bottom) - max(raw.top, sr.top)
                if (isFallback) {
                    if (sr.height > raw.height * 1.45f) continue
                    val minH = min(raw.width, sr.width).coerceAtLeast(8f)
                    val minV = min(raw.height, sr.height).coerceAtLeast(6f)
                    if (hOverlap >= minH * 0.25f && vOverlap >= minV * 0.12f) {
                        out += idx
                    }
                } else {
                    val horizClose = hOverlap > -max(24f, min(raw.width, sr.width) * 0.25f)
                    if (!horizClose) continue
                    val vTol = max(sr.height * 0.40f, 8f)
                    if (vOverlap > 0f || abs(raw.centerY - sr.centerY) <= vTol + raw.height * 0.5f) {
                        out += idx
                    }
                }
            }
            return out
        }

        // First collect all candidate indices per ordered overlay so straddling boxes can resolve
        // unambiguously in monotonic top-to-bottom order (e.g. box1 straddling L6+L7 while box2 is on L7).
        val candLists = ordered.map { candidateLines(initial.getValue(it.box.step)) }
        val claimed = hashSetOf<Int>()
        val chosenIdx = IntArray(ordered.size) { -1 }

        // Pass 1: if consecutive overlays straddle consecutive lines, assign top-down monotonically.
        var lastAssigned = -1
        for (i in ordered.indices) {
            val raw = initial.getValue(ordered[i].box.step)
            val cands = candLists[i]
            if (cands.isEmpty()) continue
            val nextCands = if (i + 1 < ordered.size) candLists[i + 1] else emptyList()

            val eligible = cands.filter { it > lastAssigned && it !in claimed }
                .ifEmpty { cands.filter { it !in claimed } }
                .ifEmpty { cands }

            // A long expansion can sit above a much shorter result. Match width as
            // well as vertical overlap. Reserve a later row for the next correction.
            val available = if (nextCands.isEmpty()) eligible else
                eligible.filter { c -> nextCands.any { it > c } }.ifEmpty { eligible }
            val picked = available.maxBy { idx ->
                val sr = stepRects[idx].second
                val overlap = (min(raw.right, sr.right) - max(raw.left, sr.left)).coerceAtLeast(0f)
                val similarity = overlap / (max(raw.right, sr.right) - min(raw.left, sr.left)).coerceAtLeast(1f)
                val dy = abs(sr.centerY - raw.centerY) / max(raw.height, sr.height).coerceAtLeast(1f)
                val v = (min(raw.bottom, sr.bottom) - max(raw.top, sr.top)).coerceAtLeast(0f)
                1.6f * similarity + v / min(raw.height, sr.height).coerceAtLeast(1f) * .45f - dy
            }

            // Only snap when there is genuine misalignment/straddling or multi-step chain refinement:
            // - Never jump a blank box (vOverlap <= 0) onto a fallback band.
            // - Never snap a single ambiguous fallback box downward onto a lower line (e.g. drift onto 48+1=49).
            // - Never disturb an already-clean single-overlay box that covers one line cleanly.
            val isFallbackBand = stepRects[picked].first < 0
            val sr = stepRects[picked].second
            val vOverlap = (min(raw.bottom, sr.bottom) - max(raw.top, sr.top)).coerceAtLeast(0f)
            val otherFallbackBands = if (isFallbackBand) fallbackLineBands.filter { it != sr } else emptyList()
            val ambiguousSingleFallback = isFallbackBand && ordered.size == 1 &&
                (cands.size >= 2 || sr.centerY > raw.centerY + raw.height * 0.12f)
            val cleanSingleLineMatch = cands.size == 1 &&
                vOverlap >= min(raw.height, sr.height) * 0.35f &&
                abs(sr.centerY - raw.centerY) <= max(raw.height, sr.height) * 0.55f &&
                !checkEdgeCutsInk(raw, otherFallbackBands)
            val needsSnap = if (isFallbackBand) {
                !ambiguousSingleFallback &&
                    vOverlap > 0f &&
                    (ordered.size >= 2 || !cleanSingleLineMatch &&
                        (cands.size >= 2 || checkEdgeCutsInk(raw, otherFallbackBands) || vOverlap < min(raw.height, sr.height) * 0.35f))
            } else {
                ordered.size >= 2 ||
                    cands.size >= 2 ||
                    vOverlap < min(raw.height, sr.height) * 0.55f
            }
            val maxShift = max(raw.height * 0.95f, sr.height * 1.45f).coerceAtLeast(28f)
            if (needsSnap && abs(sr.centerY - raw.centerY) <= maxShift) {
                chosenIdx[i] = picked
                claimed += picked
                lastAssigned = max(lastAssigned, picked)
            }
        }

        for (i in ordered.indices) {
            val lineIdx = chosenIdx[i]
            if (lineIdx < 0) continue
            val ov = ordered[i]
            val raw = initial.getValue(ov.box.step)
            val lineRect = stepRects[lineIdx].second
            // Preserve sub-line horizontal precision when the raw box targets a narrow portion of a long line;
            // otherwise hug the actual handwritten line tightly so frames/underlines never bleed into neighbors.
            val interL = max(raw.left, lineRect.left)
            val interR = min(raw.right, lineRect.right)
            val useSubX = interR - interL >= max(24f, lineRect.width * 0.22f) && raw.width < lineRect.width * 0.72f
            val finalL = if (useSubX) interL else lineRect.left
            val finalR = if (useSubX) interR else lineRect.right
            result[ov.box.step] = ScreenRect(finalL, lineRect.top, max(finalR, finalL + 8f), lineRect.bottom)
        }
        return result
    }

    /**
     * Merges spatially contiguous consequence overlays sharing the same [dependsOnStep] into one
     * lightweight de-emphasized cue group so 2+ cascaded steps never produce huge duplicate boxes.
     */
    fun mergeConsequenceGroups(
        orderedOverlays: List<CanvasHintOverlay>,
        boxByStep: Map<Int, ScreenRect>,
    ): List<ConsequenceGroup> {
        val groups = mutableListOf<ConsequenceGroup>()
        var currentDep: Int? = null
        val bucket = mutableListOf<CanvasHintOverlay>()
        var bucketRect: ScreenRect? = null

        fun flush() {
            val dep = currentDep
            val rect = bucketRect
            if (dep != null && rect != null && bucket.isNotEmpty()) {
                groups += ConsequenceGroup(dep, bucket.toList(), rect)
            }
            currentDep = null
            bucket.clear()
            bucketRect = null
        }

        for (ov in orderedOverlays) {
            val dep = ov.dependsOnStep
            val r = boxByStep[ov.box.step]
            if (dep == null || r == null) {
                flush()
                continue
            }
            val prevRect = bucketRect
            val canMerge = currentDep == dep && prevRect != null && run {
                val avgH = max(20f, (prevRect.height / max(1, bucket.size) + r.height) * 0.5f)
                val vGap = max(0f, max(r.top - prevRect.bottom, prevRect.top - r.bottom))
                val hDist = max(0f, max(r.left - prevRect.right, prevRect.left - r.right))
                vGap <= max(84f, avgH * 3.4f) && hDist <= max(120f, max(prevRect.width, r.width) * 0.9f)
            }
            if (canMerge && prevRect != null) {
                bucket += ov
                bucketRect = ScreenRect(
                    min(prevRect.left, r.left),
                    min(prevRect.top, r.top),
                    max(prevRect.right, r.right),
                    max(prevRect.bottom, r.bottom),
                )
            } else {
                flush()
                currentDep = dep
                bucket += ov
                bucketRect = r
            }
        }
        flush()
        return groups
    }

    /**
     * Measures vertical whitespace above and below [target] relative to horizontally overlapping
     * obstacles so marks, underlines, and circles never press onto neighboring lines.
     */
    fun measureInterLineGap(
        target: ScreenRect,
        obstacles: List<ScreenRect>,
    ): InterLineClearance {
        var gapAbove = Float.POSITIVE_INFINITY
        var gapBelow = Float.POSITIVE_INFINITY
        for (obs in obstacles) {
            if (obs == target) continue
            // Skip identical/co-located boxes
            val sameCenter = abs(obs.centerY - target.centerY) < min(obs.height, target.height) * 0.35f
            if (sameCenter) continue
            val hOverlap = min(target.right, obs.right) - max(target.left, obs.left)
            if (hOverlap < -12f) continue
            if (obs.bottom <= target.top + 4f) {
                gapAbove = min(gapAbove, (target.top - obs.bottom).coerceAtLeast(0f))
            } else if (obs.top >= target.bottom - 4f) {
                gapBelow = min(gapBelow, (obs.top - target.bottom).coerceAtLeast(0f))
            }
        }
        return InterLineClearance(
            gapAbove = if (gapAbove.isFinite()) gapAbove else 40f,
            gapBelow = if (gapBelow.isFinite()) gapBelow else 40f,
        )
    }

    /**
     * Tightens verbose CHECK callout text for concise on-paper marginalia while preserving math
     * expressions intact (never splits mid-formula like "4x-3" or "\frac{...}"). Full detail stays
     * in the expandable inspector card.
     */
    fun concisePaperCallout(raw: String, maxChars: Int = 30): String {
        val clean = raw.replace(Regex("""\s+"""), " ").trim()
        val budget = maxChars + 8
        if (clean.length <= budget || CoachMathText.plain(clean).length <= budget) return clean
        // Never synthesize an incomplete formula. The protocol already bounds shortTip.
        val stop = paperLineBreaks(clean).lastOrNull { end ->
            clean[end - 1] in "。！？" && end in 10..budget
        }
        return if (stop == null || Regex("""应[为写改得]|改为|[=→\\]""").containsMatchIn(clean.drop(stop))) clean else clean.take(stop)
    }

    /** Only CHECK may use its own explanation. A question must not displace the correction. */
    fun paperCorrection(shortTip: String, detail: String, guide: String?, knowledgeTag: String): String {
        val generic = Regex("""^(?:此步|这一步|此处|这里|该步|本步|第\d+[步处])?(?:有错|有误|错了|错误|不对|计算错误|请核对|请核对这一步|需重算)[。！!]*$""")
        val tip = shortTip.trim().removeSuffix("，详见验算").takeUnless { generic.matches(it) }.orEmpty()
        // Keep an actual arithmetic witness together with the corrected equation.
        val arithmetic = Regex("""[+\-−]?\d+(?:\s*[+\-−]\s*\d+){1,8}\s*=\s*[+\-−]?\d+(?![\d.a-zA-Z])""")
        if ("常数" in tip || "常数" in detail) {
            val sum = arithmetic.find(CoachMathText.plain("$tip $detail"))?.value
            if (sum != null) {
                val sides = Regex("""(?:det\s*\([A-Za-z]\)|行列式)\s*(?:=|应为|应等于|应写成)\s*([\dA-Za-z+\-−*/^()]+)""")
                    .findAll(CoachMathText.plain("$tip $detail")).firstOrNull {
                        val constant = CoachExactMath.constantPart(it.groupValues[1]) ?: return@firstOrNull false
                        CoachExactMath.equivalent(constant,sum.substringAfter("=")) == true
                    }
                if (sides != null && CoachExactMath.equivalent(sum.substringBefore("="),sum.substringAfter("=")) == true) {
                    val fix = sides.value.replace("应为","=").replace("应等于","=").replace("应写成","=")
                    if (fix.length+sum.length<49) return "常数项 $sum，因此 $fix"
                }
            }
        }
        val title = concisePaperCallout(tip, 38)
        if (title.length > 22 || Regex("""应[为写改得]|改为|→""").containsMatchIn(title)) return title
        val body = detail.trim()
        val stops = listOf(0) + paperLineBreaks(body).filter { body[it - 1] in "。！？" } + body.length
        val sentences = stops.zipWithNext { a, b -> body.substring(a, b).trim() }
            .filter { it.isNotBlank() && !generic.matches(it) }
        val amend = Regex("""应[为写改得变]|改为|正确|→""")
        val fix = sentences.firstOrNull { amend.containsMatchIn(it) }
            ?: sentences.firstOrNull { '=' in it }
            ?: sentences.firstOrNull().orEmpty()
        if (title.isBlank()) {
            val pair = sentences.take(2).joinToString("")
            if (fix in pair && pair.isNotBlank() && CoachMathText.plain(pair).length <= 42) return pair
            return fix.ifBlank { guide?.trim().orEmpty().ifBlank { knowledgeTag } }
        }
        if (fix.isBlank() || title.contains(fix.trimEnd('。')) || !amend.containsMatchIn(fix) && '=' !in fix && title.length > 7) return title
        if (fix.contains(title.trimEnd('。'))) return if (CoachMathText.plain(fix).length <= 46) fix else title
        return if (title.length + CoachMathText.plain(fix).length <= 42) title.trimEnd('。') + "。" + fix else title
    }

    /** Candidate breaks in prose only, never inside a formula or an environment. */
    fun paperLineBreaks(text: String): List<Int> = buildList {
        if ("\\begin" in text || "\$\$" in text) return@buildList
        var depth = 0
        var dollar = false
        for ((i, c) in text.withIndex()) {
            when (c) {
                '$' -> if (text.getOrNull(i - 1) != '\\') dollar = !dollar
                '(', '（', '[', '{' -> depth++
                ')', '）', ']', '}' -> if (depth > 0) depth--
                '，', '；', '。', '：', '！', '？' -> if (!dollar && depth == 0) add(i + 1)
            }
        }
    }

    /**
     * Lays out paper math prose with orphan-line prevention: avoids a trailing orphan line such as
     * a lone symbol + period ("Dₙ。") or 1-3 hanging characters by gently adjusting box width within
     * [hardMaxW] (widening slightly to absorb the orphan or narrowing slightly to rebalance).
     */
    fun layoutBalancedPaperMath(
        raw: String,
        paint: TextPaint,
        targetMaxW: Int,
        hardMaxW: Int = (targetMaxW * 1.18f).roundToInt(),
        preferClauses: Boolean = false,
    ): CoachMathLayout {
        val baseW = targetMaxW.coerceAtLeast(64)
        var base = layoutCoachMath(raw, paint, baseW)
        if (base.overflow) {
            // Android StaticLayout may hang trailing full-width punctuation (e.g. '，' / '。')
            // 1-4px past bound. Try widening up to hardMaxW, then reflowing with 1-em breathing room.
            val wider = if (hardMaxW > baseW + 4) layoutCoachMath(raw, paint, hardMaxW) else null
            if (wider != null && !wider.overflow) {
                base = wider
            } else {
                val narrower = layoutCoachMath(raw, paint, (baseW - paint.textSize.toInt()).coerceAtLeast(52))
                if (!narrower.overflow) base = narrower
            }
        }
        if (preferClauses && base.layout.lineCount >= 2) {
            // Use real span metrics. Try both complete clauses before splitting the correction.
            val breaks = paperLineBreaks(raw).filter { it in 2 until raw.lastIndex }
                .sortedBy { abs(it - raw.length / 2) }.take(3)
            for (end in breaks) {
                val two = raw.take(end).trimEnd() + "\n" + raw.drop(end).trimStart()
                val candidate = layoutCoachMath(two, paint, hardMaxW)
                if (!candidate.overflow && candidate.layout.lineCount == 2 &&
                    (0..1).all { candidate.layout.getLineMax(it) >= candidate.widthPx * .33f }) return candidate
            }
        }
        if (base.overflow || base.layout.lineCount < 2) return base

        fun hasOrphanTail(res: CoachMathLayout): Boolean {
            val sl = res.layout
            val count = sl.lineCount
            if (count < 2) return false
            val start = sl.getLineStart(count - 1)
            val end = sl.getLineEnd(count - 1)
            val tail = sl.text.subSequence(start, end).toString().trim()
            if (tail.isEmpty()) return false
            val tailW = sl.getLineWidth(count - 1)
            val maxPrevW = (0 until count - 1).maxOfOrNull { sl.getLineWidth(it) } ?: tailW
            val nonPunct = tail.count { !it.isWhitespace() && it !in "。，、；：！？.,;:!?()（）" }
            // Lone punctuation, single symbol/math-span + punctuation (e.g. "Dₙ。"), or ultra-short tail (<28% width)
            return nonPunct <= 2 || (tail.length <= 3 && tailW < maxPrevW * 0.42f) || tailW < maxPrevW * 0.26f
        }

        if (!hasOrphanTail(base)) return base

        // 1. Try slightly wider width up to hardMaxW to absorb the orphan into the previous line cleanly.
        val maxAllowed = hardMaxW.coerceAtLeast(baseW)
        if (maxAllowed > baseW + 8) {
            val step1 = ((baseW + maxAllowed) * 0.5f).roundToInt()
            for (w in listOf(step1, maxAllowed)) {
                val cand = layoutCoachMath(raw, paint, w)
                if (!cand.overflow && cand.layout.lineCount < base.layout.lineCount && !hasOrphanTail(cand)) {
                    return cand
                }
            }
        }

        // 2. Otherwise rebalance lines gently narrower keeping the SAME lineCount so the final line
        // holds a comfortable phrase instead of an orphan symbol or period.
        for (factor in listOf(0.90f, 0.84f, 0.78f, 0.72f)) {
            val w = (baseW * factor).roundToInt().coerceAtLeast(72)
            val cand = layoutCoachMath(raw, paint, w)
            if (!cand.overflow && cand.layout.lineCount == base.layout.lineCount && !hasOrphanTail(cand)) {
                return cand
            }
        }
        return base
    }

    // Reserve the reset control even while it is hidden. Zoom crossing 101%,
    // writing or a result arriving must never move the primary actions.
    fun capsuleEndDp(widthDp: Float, fontScale: Float): Float {
        val reset = 56f + 68f * fontScale.coerceIn(1f, 2f)
        return if (widthDp >= 900f + reset * 2f) 10f else reset.coerceAtMost(widthDp * .42f)
    }

    /**
     * Computes exact screen-container top-left offset for a movable floating coach card
     * (Direct Answer / Visual Diagram / Check Inspector / Stepped Hint Card).
     *
     * - When [customPosFrac] is set (user dragged the card), strictly restores & clamps it inside
     *   the container (zero snap-back, stays visible after rotation/zoom/split-screen resize).
     * - When [customPosFrac] is null, auto-docks to the visible empty side column (preferring right
     *   margin in landscape) so the problem statement and fill-in-the-blank area stay 100% writable.
     */
    fun computeFloatingCardOffset(
        containerWidth: Float,
        containerHeight: Float,
        cardWidth: Float,
        cardHeight: Float,
        targetRect: ScreenRect?,
        contentObstacles: List<ScreenRect>,
        capsuleRect: ScreenRect?,
        customPosFrac: Offset?,
        margin: Float,
        extraChromeRects: List<ScreenRect> = emptyList(),
        preferredBand: Int = 0,
    ): Offset {
        val maxX = (containerWidth - cardWidth - margin).coerceAtLeast(margin)
        val maxY = (containerHeight - cardHeight - margin).coerceAtLeast(margin)

        if (customPosFrac != null) {
            val spanX = (maxX - margin).coerceAtLeast(0f)
            val spanY = (maxY - margin).coerceAtLeast(0f)
            val x = (margin + customPosFrac.x.coerceIn(0f, 1f) * spanX).coerceIn(margin, maxX)
            val y = (margin + customPosFrac.y.coerceIn(0f, 1f) * spanY).coerceIn(margin, maxY)
            return Offset(x, y)
        }

        val topSafe = if (capsuleRect != null && capsuleRect.centerY < containerHeight * 0.5f) {
            (capsuleRect.bottom + margin * 0.75f).coerceIn(margin, maxY)
        } else margin
        val topChromeBottom = extraChromeRects
            .filter { it.centerY < containerHeight * 0.5f }
            .maxOfOrNull { it.bottom }
        val topBelowChrome = if (topChromeBottom != null) {
            max(topSafe, topChromeBottom + margin * 0.6f).coerceIn(margin, maxY)
        } else topSafe
        val bottomSafe = if (capsuleRect != null && capsuleRect.centerY >= containerHeight * 0.5f) {
            (capsuleRect.top - cardHeight - margin * 0.75f).coerceIn(margin, maxY)
        } else maxY
        val midY = ((topBelowChrome + bottomSafe) * 0.5f).coerceIn(margin, maxY)
        val targetY = targetRect?.let { (it.top - 12f).coerceIn(topBelowChrome, max(topBelowChrome, bottomSafe)) } ?: topBelowChrome
        val preferBottom = containerWidth < containerHeight * 1.15f
        val visContent = (contentObstacles + listOfNotNull(targetRect)).filter {
            it.bottom > topBelowChrome && it.top < (if (capsuleRect != null && capsuleRect.centerY >= containerHeight * 0.5f) capsuleRect.top else containerHeight - margin) &&
                it.right > 0f && it.left < containerWidth
        }
        val contentTop = visContent.minOfOrNull { it.top }
        val contentBottom = visContent.maxOfOrNull { it.bottom }

        val candidates = buildList {
            val cx = ((containerWidth - cardWidth) * 0.5f).coerceIn(margin, maxX)
            if (preferredBand != 0) {
                // Narrow / portrait / split mode: prioritize the exact open vertical band measured by
                // adaptiveCardVerticalBudget so card height matches the chosen band with zero content overlap.
                val prefBelow = preferredBand > 0
                if (contentBottom != null) {
                    val belowAll = (contentBottom + margin * 0.5f).coerceIn(topBelowChrome, max(topBelowChrome, bottomSafe))
                    add(Offset(cx, belowAll) to (if (prefBelow) 0f else 14f))
                }
                add(Offset(cx, bottomSafe) to (if (prefBelow) 1f else 16f))
                if (contentTop != null) {
                    val aboveAll = (contentTop - cardHeight - margin * 0.5f).coerceIn(topBelowChrome, max(topBelowChrome, bottomSafe))
                    add(Offset(cx, aboveAll) to (if (!prefBelow) 0f else 14f))
                }
                add(Offset(cx, topBelowChrome) to (if (!prefBelow) 1f else 16f))
                add(Offset(maxX, bottomSafe) to 20f)
                add(Offset(maxX, topBelowChrome) to 22f)
                add(Offset(cx, midY) to 50f)
            } else {
                // 1. Right side column (landscape primary whitespace, e.g. exam scratchpad column)
                add(Offset(maxX, targetY) to 0f)
                add(Offset(maxX, topBelowChrome) to (if (preferBottom) 14f else 4f))
                add(Offset(maxX, bottomSafe) to (if (preferBottom) 2f else 8f))
                // 2. Left side column (when target problem sits on right half of page)
                add(Offset(margin, targetY) to 12f)
                add(Offset(margin, topBelowChrome) to (if (preferBottom) 18f else 16f))
                add(Offset(margin, bottomSafe) to (if (preferBottom) 6f else 20f))
                // 3. Adjacent to target on right/left if there is room
                if (targetRect != null) {
                    val adjR = (targetRect.right + margin * 1.2f)
                    if (adjR <= maxX) add(Offset(adjR, targetY) to 6f)
                    val adjL = (targetRect.left - cardWidth - margin * 1.2f)
                    if (adjL >= margin) add(Offset(adjL, targetY) to 14f)
                    // 4. Below / above target (portrait or narrow split-screen fallback)
                    val belowY = (targetRect.bottom + margin).coerceIn(topBelowChrome, max(topBelowChrome, bottomSafe))
                    add(Offset(cx, belowY) to (if (preferBottom) 4f else 28f))
                    val aboveY = (targetRect.top - cardHeight - margin).coerceIn(topBelowChrome, max(topBelowChrome, bottomSafe))
                    add(Offset(cx, aboveY) to 32f)
                }
                // 5. Cleanly below or above ALL visible page content
                if (contentBottom != null) {
                    val belowAll = (contentBottom + margin * 0.5f).coerceIn(topBelowChrome, max(topBelowChrome, bottomSafe))
                    add(Offset(cx, belowAll) to (if (preferBottom) 1f else 24f))
                }
                if (contentTop != null) {
                    val aboveAll = (contentTop - cardHeight - margin * 0.5f).coerceIn(topBelowChrome, max(topBelowChrome, bottomSafe))
                    add(Offset(cx, aboveAll) to (if (preferBottom) 10f else 26f))
                }
                // 6. Fallback corners/bottom-center (always clearing top-right zoom reset pill!)
                add(Offset(cx, bottomSafe) to (if (preferBottom) 3f else 36f))
                add(Offset(cx, topBelowChrome) to 38f)
                add(Offset(cx, midY) to 50f)
            }
        }

        fun interArea(a: ScreenRect, b: ScreenRect): Float {
            val ix = (min(a.right, b.right) - max(a.left, b.left)).coerceAtLeast(0f)
            val iy = (min(a.bottom, b.bottom) - max(a.top, b.top)).coerceAtLeast(0f)
            return ix * iy
        }

        var best = candidates.first().first
        var bestScore = Float.POSITIVE_INFINITY
        for ((pos, tieBias) in candidates) {
            val rect = ScreenRect(pos.x, pos.y, pos.x + cardWidth, pos.y + cardHeight)
            var score = tieBias
            if (targetRect != null) {
                // Heavily penalize covering the active problem / blank writing line!
                score += interArea(rect, targetRect.expand(10f)) * 12f
            }
            if (capsuleRect != null) {
                score += interArea(rect, capsuleRect.expand(6f)) * 10f
            }
            for (chrome in extraChromeRects) {
                score += interArea(rect, chrome.expand(6f)) * 14f
            }
            for (obs in contentObstacles) {
                score += interArea(rect, obs) * 1.5f
            }
            if (score < bestScore) {
                bestScore = score
                best = pos
            }
        }
        return best
    }

    /**
     * Computes adaptive card width for the current viewport so side-docking works in landscape &
     * narrow split AND automatically narrows to fit clean open margins beside real problem ink
     * (e.g. high-DPI 450dpi exam right-margin scratchpad or long matrix rows) without covering text.
     */
    fun adaptiveCardWidthDp(
        containerWidthDp: Float,
        containerHeightPx: Float = 0f,
        density: Float = 1f,
        targetRect: ScreenRect? = null,
        contentObstacles: List<ScreenRect> = emptyList(),
        marginPx: Float = 0f,
    ): Float {
        val defaultW = when {
            containerWidthDp >= 960f -> (containerWidthDp * 0.34f).coerceIn(310f, 400f)
            containerWidthDp >= 680f -> (containerWidthDp * 0.39f).coerceIn(280f, 360f)
            containerWidthDp >= 480f -> (containerWidthDp * 0.62f).coerceIn(260f, 340f)
            else -> (containerWidthDp - 20f).coerceAtLeast(240f)
        }
        if (containerWidthDp < 640f || density <= 0.1f || contentObstacles.isEmpty()) return defaultW

        val containerWidthPx = containerWidthDp * density
        val bandTop = if (containerHeightPx > 0f) containerHeightPx * 0.22f else 0f
        val bandBot = if (containerHeightPx > 0f) containerHeightPx * 0.88f else Float.POSITIVE_INFINITY
        val relevant = contentObstacles.filter { obs ->
            obs.width < containerWidthPx * 0.85f &&
                obs.bottom > bandTop && obs.top < bandBot
        }
        if (relevant.isEmpty()) return defaultW

        // Measure clean right margin past left/middle problem content, and clean left margin before right content.
        val leftSideContent = relevant.filter { it.left < containerWidthPx * 0.66f } +
            listOfNotNull(targetRect?.takeIf { it.left < containerWidthPx * 0.66f })
        val rightSideContent = relevant.filter { it.right > containerWidthPx * 0.34f } +
            listOfNotNull(targetRect?.takeIf { it.right > containerWidthPx * 0.34f })

        val rightFreePx = if (leftSideContent.isNotEmpty()) {
            val maxR = leftSideContent.maxOf { it.right }
            containerWidthPx - maxR - marginPx - 10f * density
        } else 0f
        val leftFreePx = if (rightSideContent.isNotEmpty()) {
            val minL = rightSideContent.minOf { it.left }
            minL - marginPx - 10f * density
        } else 0f

        val bestMarginDp = max(rightFreePx, leftFreePx) / density
        return if (bestMarginDp in 205f..defaultW) {
            bestMarginDp.coerceIn(205f, defaultW)
        } else {
            defaultW
        }
    }

    /**
     * Measures real open vertical whitespace above/below visible content when a pane has no clean
     * side column (e.g. narrow phone or split-screen main pane). Caps floating card height to fit
     * inside the clearest vertical band (switching to compact scrollable chrome when tight, or a
     * collapsible draggable mini-bar when vertical room is < 86dp) so cards never cover exam headers,
     * fill-in-the-blank lines, or multiple-choice rows before or after zoom/reset.
     */
    fun adaptiveCardVerticalBudget(
        containerWidth: Float,
        containerHeight: Float,
        density: Float,
        sideCardWidthPx: Float,
        targetRect: ScreenRect?,
        contentObstacles: List<ScreenRect>,
        capsuleRect: ScreenRect?,
        extraChromeRects: List<ScreenRect>,
        margin: Float,
        defaultMaxHeightPx: Float,
    ): FloatingCardVerticalBudget {
        if (containerWidth <= 1f || containerHeight <= 1f || density <= 0.1f) {
            return FloatingCardVerticalBudget(defaultMaxHeightPx, compactChrome = false, collapseToMiniBar = false, preferWideBand = false)
        }
        val topFromCapsule = if (capsuleRect != null && capsuleRect.centerY < containerHeight * 0.5f) {
            capsuleRect.bottom + margin * 0.75f
        } else margin
        val topFromChrome = extraChromeRects
            .filter { it.centerY < containerHeight * 0.5f }
            .maxOfOrNull { it.bottom + margin * 0.6f } ?: margin
        val topSafe = max(topFromCapsule, topFromChrome).coerceIn(margin, containerHeight - margin)
        val bottomLimit = if (capsuleRect != null && capsuleRect.centerY >= containerHeight * 0.5f) {
            (capsuleRect.top - margin * 0.75f).coerceIn(topSafe, containerHeight - margin)
        } else (containerHeight - margin)

        val visObs = (contentObstacles + listOfNotNull(targetRect)).filter {
            it.bottom > topSafe && it.top < bottomLimit && it.right > 0f && it.left < containerWidth
        }
        if (visObs.isEmpty()) {
            return FloatingCardVerticalBudget(defaultMaxHeightPx, compactChrome = false, collapseToMiniBar = false, preferWideBand = false)
        }

        fun interArea(a: ScreenRect, b: ScreenRect): Float {
            val ix = (min(a.right, b.right) - max(a.left, b.left)).coerceAtLeast(0f)
            val iy = (min(a.bottom, b.bottom) - max(a.top, b.top)).coerceAtLeast(0f)
            return ix * iy
        }

        // Wide landscape tablets (e.g. 1920x1200, 3000x2120) always use side-margin docking via
        // adaptiveCardWidthDp; reserve vertical-band height capping & mini-bar strictly for narrow,
        // portrait, or split-screen panes where no open side column exists.
        val containerWDp = containerWidth / density
        if (containerWDp >= 680f && containerWidth > containerHeight * 1.15f) {
            return FloatingCardVerticalBudget(defaultMaxHeightPx, compactChrome = false, collapseToMiniBar = false, preferWideBand = false)
        }

        // On mid-width portrait/square panes, also check whether a clean side column already fits the card.
        if (containerWDp >= 560f && sideCardWidthPx < containerWidth * 0.58f) {
            val bodyBandTop = max(topSafe, containerHeight * 0.22f)
            val bodyBandBot = min(bottomLimit, containerHeight * 0.90f)
            val sideObs = visObs.filter { it.width < containerWidth * 0.85f && it.bottom > bodyBandTop && it.top < bodyBandBot }
            val rightCol = ScreenRect((containerWidth - margin - sideCardWidthPx).coerceAtLeast(margin), bodyBandTop, containerWidth - margin, bodyBandBot)
            val leftCol = ScreenRect(margin, bodyBandTop, (margin + sideCardWidthPx).coerceAtMost(containerWidth - margin), bodyBandBot)
            val rightHit = sideObs.sumOf { interArea(rightCol, it).toDouble() }.toFloat()
            val leftHit = sideObs.sumOf { interArea(leftCol, it).toDouble() }.toFloat()
            val clearThresh = sideCardWidthPx * 18f * density
            if (rightHit <= clearThresh || leftHit <= clearThresh) {
                return FloatingCardVerticalBudget(defaultMaxHeightPx, compactChrome = false, collapseToMiniBar = false, preferWideBand = false)
            }
        }

        // No clean side column: measure real open vertical bands above and below visible content.
        val contentTop = visObs.minOf { it.top }.coerceIn(topSafe, bottomLimit)
        val contentBottom = visObs.maxOf { it.bottom }.coerceIn(topSafe, bottomLimit)
        val topBandFree = (contentTop - topSafe - margin * 0.6f).coerceAtLeast(0f)
        val bottomBandFree = (bottomLimit - contentBottom - margin * 0.6f).coerceAtLeast(0f)
        val bestBandFree = max(topBandFree, bottomBandFree)
        val bandChoice = if (bottomBandFree >= topBandFree) 1 else -1

        val comfortablePx = 188f * density
        val compactMinPx = 86f * density
        return when {
            bestBandFree >= comfortablePx -> FloatingCardVerticalBudget(
                maxCardHeightPx = min(defaultMaxHeightPx, bestBandFree),
                compactChrome = false,
                collapseToMiniBar = false,
                preferWideBand = true,
                preferredBand = bandChoice,
            )
            bestBandFree >= compactMinPx -> FloatingCardVerticalBudget(
                maxCardHeightPx = min(defaultMaxHeightPx, bestBandFree),
                compactChrome = true,
                collapseToMiniBar = false,
                preferWideBand = true,
                preferredBand = bandChoice,
            )
            else -> FloatingCardVerticalBudget(
                maxCardHeightPx = min(defaultMaxHeightPx, (containerHeight * 0.42f).coerceAtLeast(150f * density)),
                compactChrome = true,
                collapseToMiniBar = true,
                preferWideBand = true,
                preferredBand = bandChoice,
            )
        }
    }

    /**
     * Formats the single-line summary for a collapsed mini-bar so LaTeX formulas never expose raw
     * backslashes or get truncated mid-formula. Reuses [CoachFormulaText] for rendering:
     * - Tall/complex 2D math (fractions, matrices, aligned blocks) is omitted from the 1-line bar
     *   so only the clean complete [title] shows; tapping "展开" reveals the full formula intact.
     * - Short inline formulas (e.g. `\sqrt{2}`, `d = \sqrt{2}`, `x^2`) stay complete and render
     *   via [CoachFormulaText] when within [maxVisibleChars].
     */
    fun miniBarDisplayText(title: String, snippet: String, maxVisibleChars: Int = 22): String {
        val cleanTitle = title.replace(Regex("""\s+"""), " ").trim()
        val cleanSnippet = snippet.replace(Regex("""\s+"""), " ").trim()
        if (cleanSnippet.isEmpty()) return cleanTitle

        val complex2D = Regex("""\\(?:begin\s*\{|frac|dfrac|tfrac|cfrac|sum|int|iint|iiint|oint|prod|binom|matrix|pmatrix|bmatrix|vmatrix|Vmatrix|cases|aligned|array|overset|underset)""")
        if (complex2D.containsMatchIn(cleanSnippet)) return cleanTitle

        val plainSnippet = CoachMathText.plain(cleanSnippet).trim()
        val plainTitle = CoachMathText.plain(cleanTitle).trim()
        val budget = (maxVisibleChars - plainTitle.length - 3).coerceAtLeast(0)
        if (budget < 3) return cleanTitle

        if (plainSnippet.length <= budget) {
            return "$cleanTitle · $cleanSnippet"
        }

        // If snippet contains inline math (LaTeX commands, scripts, or $...$) and exceeds the 1-line
        // budget, never risk cutting mid-formula — show the clean complete title instead.
        val hasInlineMath = cleanSnippet.contains('\\') || cleanSnippet.contains('_') ||
            cleanSnippet.contains('^') || cleanSnippet.contains('$')
        if (hasInlineMath) return cleanTitle

        // Plain prose snippet longer than 1-line budget: keep a clean short clause without trailing dangling words.
        val shortProse = concisePaperCallout(cleanSnippet, maxChars = budget.coerceAtMost(14))
        return if (shortProse.length <= budget + 2) "$cleanTitle · $shortProse" else cleanTitle
    }

    /** Converts a dragged card top-left back to normalized [0..1] fraction for resize/rotation persistence. */
    fun toCustomPosFrac(
        x: Float,
        y: Float,
        containerWidth: Float,
        containerHeight: Float,
        cardWidth: Float,
        cardHeight: Float,
        margin: Float,
    ): Offset {
        val spanX = (containerWidth - cardWidth - margin * 2f).coerceAtLeast(1f)
        val spanY = (containerHeight - cardHeight - margin * 2f).coerceAtLeast(1f)
        return Offset(
            ((x - margin) / spanX).coerceIn(0f, 1f),
            ((y - margin) / spanY).coerceIn(0f, 1f),
        )
    }
}
