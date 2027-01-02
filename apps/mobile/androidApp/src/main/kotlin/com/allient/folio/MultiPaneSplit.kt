package com.allient.folio

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

internal const val MAIN_PANE_ID = "__main__"
internal const val MIN_PANE_WIDTH_DP = 220f
internal const val MAX_SPLIT_PANES = 4

/**
 * Pure policy: computes how many side-by-side split panes fit cleanly in [availableWidthDp]
 * while protecting at least [minPaneWidthDp] per pane (up to [maxPanes]).
 */
internal fun maxAllowedSplitPanes(
    availableWidthDp: Float,
    minPaneWidthDp: Float = MIN_PANE_WIDTH_DP,
    maxPanes: Int = MAX_SPLIT_PANES,
): Int {
    if (!availableWidthDp.isFinite() || availableWidthDp <= 0f || minPaneWidthDp <= 0f) return 1
    return (availableWidthDp / minPaneWidthDp).toInt().coerceIn(1, maxPanes.coerceAtLeast(1))
}

internal data class PaneSlotState(
    val paneId: String,
    val noteId: String,
    val pageId: String? = null,
    val weight: Float = 1f,
)

/**
 * Pure immutable multi-pane layout state backing 1..4 side-by-side notebook panes.
 * Tested directly in JVM unit tests and mirrored into Compose state inside [StudyDesk].
 */
internal data class MultiPaneLayoutState(
    val panes: List<PaneSlotState>,
    val activePaneId: String = MAIN_PANE_ID,
) {
    init {
        require(panes.isNotEmpty()) { "MultiPaneLayoutState requires at least one pane" }
    }

    val paneCount: Int get() = panes.size
    val isMultiPane: Boolean get() = panes.size > 1
    val activePane: PaneSlotState get() = panes.firstOrNull { it.paneId == activePaneId } ?: panes.first()
    val activeNoteId: String get() = activePane.noteId

    fun normalizedWeights(): List<Float> {
        val total = panes.sumOf { it.weight.coerceAtLeast(0.01f).toDouble() }.toFloat()
        if (total <= 0f) return List(panes.size) { 1f / panes.size }
        return panes.map { it.weight.coerceAtLeast(0.01f) / total }
    }

    fun canAddPane(availableWidthDp: Float): Boolean =
        panes.size < maxAllowedSplitPanes(availableWidthDp)

    fun addPane(
        paneId: String,
        noteId: String,
        pageId: String? = null,
        insertIndex: Int = panes.size,
        availableWidthDp: Float,
    ): MultiPaneLayoutState? {
        if (!canAddPane(availableWidthDp)) return null
        if (panes.any { it.paneId == paneId || it.noteId == noteId }) return null
        val newCount = panes.size + 1
        val newShare = 1f / newCount
        val scaleExisting = 1f - newShare
        val oldNorm = normalizedWeights()
        val updated = panes.mapIndexed { idx, slot ->
            slot.copy(weight = oldNorm[idx] * scaleExisting)
        }.toMutableList()
        val clampedIndex = insertIndex.coerceIn(0, updated.size)
        updated.add(clampedIndex, PaneSlotState(paneId = paneId, noteId = noteId, pageId = pageId, weight = newShare))
        return MultiPaneLayoutState(panes = updated, activePaneId = paneId)
    }

    fun removePane(paneId: String): MultiPaneLayoutState {
        if (panes.size <= 1) return this
        val idx = panes.indexOfFirst { it.paneId == paneId }
        if (idx < 0) return this
        val remaining = panes.filterNot { it.paneId == paneId }
        val total = remaining.sumOf { it.weight.coerceAtLeast(0.01f).toDouble() }.toFloat().coerceAtLeast(0.01f)
        val normalized = remaining.map { it.copy(weight = it.weight.coerceAtLeast(0.01f) / total) }
        val nextActive = if (activePaneId == paneId) {
            normalized[(idx - 1).coerceIn(0, normalized.lastIndex)].paneId
        } else {
            activePaneId
        }
        return MultiPaneLayoutState(panes = normalized, activePaneId = nextActive)
    }

    /** Switches ONLY the currently active pane to [noteId] (supports same note in multiple panes). */
    fun switchActivePaneNote(noteId: String, pageId: String? = null): MultiPaneLayoutState =
        replacePaneNote(activePane.paneId, noteId, pageId)

    fun replacePaneNote(paneId: String, noteId: String, pageId: String? = null): MultiPaneLayoutState {
        panes.firstOrNull { it.noteId == noteId && it.paneId != paneId }?.let { return activatePane(it.paneId) }
        if (panes.none { it.paneId == paneId }) return this
        return copy(
            panes = panes.map { if (it.paneId == paneId) it.copy(noteId = noteId, pageId = pageId) else it },
            activePaneId = paneId,
        )
    }

    fun activatePane(paneId: String): MultiPaneLayoutState =
        if (panes.any { it.paneId == paneId }) copy(activePaneId = paneId) else this

    /** Adjusts the divider between pane [boundaryIndex] and [boundaryIndex + 1] without disturbing other panes. */
    fun resizeBoundary(boundaryIndex: Int, deltaFraction: Float, minShare: Float): MultiPaneLayoutState {
        if (boundaryIndex !in 0 until panes.lastIndex || !deltaFraction.isFinite()) return this
        val weights = normalizedWeights().toMutableList()
        val pairSum = weights[boundaryIndex] + weights[boundaryIndex + 1]
        val clampedMin = min(minShare.coerceAtLeast(0.08f), pairSum * 0.45f)
        val nextLeft = (weights[boundaryIndex] + deltaFraction).coerceIn(clampedMin, pairSum - clampedMin)
        val nextRight = pairSum - nextLeft
        weights[boundaryIndex] = nextLeft
        weights[boundaryIndex + 1] = nextRight
        return copy(panes = panes.mapIndexed { i, slot -> slot.copy(weight = weights[i]) })
    }

    fun swapOrRotate(): MultiPaneLayoutState {
        if (panes.size < 2) return this
        val reordered = if (panes.size == 2) listOf(panes[1], panes[0])
        else panes.drop(1) + panes.first()
        return copy(panes = reordered)
    }

    fun closeAllExtra(): MultiPaneLayoutState {
        val main = panes.firstOrNull { it.paneId == MAIN_PANE_ID } ?: panes.first()
        return MultiPaneLayoutState(panes = listOf(main.copy(weight = 1f)), activePaneId = main.paneId)
    }
}

/**
 * Refined directional gesture classifier for pulling a tab down out of the horizontal LazyRow.
 *
 * Eliminates the sticky dead-zone between downward start and lift:
 * - Predominantly downward movement (`dy > abs(dx) * 1.15f`) immediately detaches into [TabMotion.Lifted]
 *   once past [liftThreshold], never fighting LazyRow horizontal scrolling.
 * - Predominantly horizontal movement (`abs(dx) >= touchSlop && abs(dx) > abs(dy) * 1.15f`) yields
 *   immediately to [TabMotion.Scroll] so horizontal tab scrolling stays silky.
 */
internal fun classifyTabPullMotion(
    current: TabMotion,
    dx: Float,
    dy: Float,
    touchSlop: Float,
    liftThreshold: Float,
): TabMotion = when (current) {
    TabMotion.Pending -> when {
        dy <= -touchSlop -> TabMotion.Cancelled
        dy >= liftThreshold && dy > abs(dx) * 1.10f -> TabMotion.Lifted
        abs(dx) >= touchSlop && abs(dx) > abs(dy) * 1.15f -> TabMotion.Scroll
        dy >= touchSlop * 0.60f && dy > abs(dx) * 1.10f -> TabMotion.Pull
        else -> TabMotion.Pending
    }
    TabMotion.Pull -> when {
        dy <= -touchSlop * 0.5f -> TabMotion.Cancelled
        dy >= liftThreshold -> TabMotion.Lifted
        else -> TabMotion.Pull
    }
    else -> current
}

internal data class DropRectPx(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val width: Float get() = (right - left).coerceAtLeast(0f)
    val height: Float get() = (bottom - top).coerceAtLeast(0f)
}

internal sealed interface MultiPaneDropTarget {
    val rect: DropRectPx
    val label: String

    data class InsertAt(
        val insertIndex: Int,
        override val rect: DropRectPx,
        override val label: String,
    ) : MultiPaneDropTarget

    data class ReplacePane(
        val paneId: String,
        val paneIndex: Int,
        override val rect: DropRectPx,
        override val label: String,
    ) : MultiPaneDropTarget
}

internal data class MultiPaneDropLayout(
    val paperLeft: Float,
    val paperTop: Float,
    val paperWidth: Float,
    val paperHeight: Float,
    val paneIds: List<String>,
    val paneBoundsX: List<Pair<Float, Float>>,
    val canAddPane: Boolean,
    val maxPanes: Int,
) {
    val paperRight: Float get() = paperLeft + paperWidth
    val paperBottom: Float get() = paperTop + paperHeight

    fun hit(x: Float, y: Float): MultiPaneDropTarget? {
        if (!x.isFinite() || !y.isFinite()) return null
        if (x < paperLeft || x >= paperRight || y < paperTop || y >= paperBottom) return null
        if (paneIds.isEmpty() || paneBoundsX.size != paneIds.size) return null

        // Single-pane mode: split cleanly into Left or Right half when space allows.
        if (paneIds.size == 1) {
            if (!canAddPane) {
                return MultiPaneDropTarget.ReplacePane(
                    paneId = paneIds[0],
                    paneIndex = 0,
                    rect = DropRectPx(paperLeft, paperTop, paperRight, paperBottom),
                    label = "松开切换此笔记",
                )
            }
            val midX = paperLeft + paperWidth * 0.5f
            return if (x < midX) {
                MultiPaneDropTarget.InsertAt(
                    insertIndex = 0,
                    rect = DropRectPx(paperLeft, paperTop, midX, paperBottom),
                    label = "松开放在左侧",
                )
            } else {
                MultiPaneDropTarget.InsertAt(
                    insertIndex = 1,
                    rect = DropRectPx(midX, paperTop, paperRight, paperBottom),
                    label = "松开放在右侧",
                )
            }
        }

        // Multi-pane mode (2..4 panes):
        // Edge zones and between-pane seam zones insert a new pane (if under maxPanes);
        // pane centers replace that pane's notebook smoothly.
        if (canAddPane) {
            val firstBounds = paneBoundsX.first()
            val firstW = (firstBounds.second - firstBounds.first).coerceAtLeast(1f)
            val leftEdgeStrip = min(firstW * 0.24f, max(56f, paperWidth * 0.11f))
            if (x < firstBounds.first + leftEdgeStrip) {
                return MultiPaneDropTarget.InsertAt(
                    insertIndex = 0,
                    rect = DropRectPx(firstBounds.first, paperTop, firstBounds.first + max(leftEdgeStrip, paperWidth * 0.18f), paperBottom),
                    label = "松开在最左侧加一栏",
                )
            }

            val lastBounds = paneBoundsX.last()
            val lastW = (lastBounds.second - lastBounds.first).coerceAtLeast(1f)
            val rightEdgeStrip = min(lastW * 0.24f, max(56f, paperWidth * 0.11f))
            if (x > lastBounds.second - rightEdgeStrip) {
                return MultiPaneDropTarget.InsertAt(
                    insertIndex = paneIds.size,
                    rect = DropRectPx(lastBounds.second - max(rightEdgeStrip, paperWidth * 0.18f), paperTop, lastBounds.second, paperBottom),
                    label = "松开在最右侧加一栏",
                )
            }

            for (i in 0 until paneBoundsX.lastIndex) {
                val seamX = (paneBoundsX[i].second + paneBoundsX[i + 1].first) * 0.5f
                val leftPaneW = (paneBoundsX[i].second - paneBoundsX[i].first).coerceAtLeast(1f)
                val rightPaneW = (paneBoundsX[i + 1].second - paneBoundsX[i + 1].first).coerceAtLeast(1f)
                val seamHalf = min(min(leftPaneW, rightPaneW) * 0.18f, max(44f, paperWidth * 0.08f))
                if (abs(x - seamX) <= seamHalf) {
                    val visualHalf = max(seamHalf, paperWidth * 0.09f)
                    return MultiPaneDropTarget.InsertAt(
                        insertIndex = i + 1,
                        rect = DropRectPx(
                            left = (seamX - visualHalf).coerceAtLeast(paperLeft),
                            top = paperTop,
                            right = (seamX + visualHalf).coerceAtMost(paperRight),
                            bottom = paperBottom,
                        ),
                        label = "松开在此插入新栏",
                    )
                }
            }
        }

        // Otherwise highlight the hovered pane to replace its notebook.
        val idx = paneBoundsX.indexOfFirst { (l, r) -> x >= l && x <= r }
            .takeIf { it >= 0 }
            ?: paneBoundsX.indices.minBy { i ->
                val center = (paneBoundsX[i].first + paneBoundsX[i].second) * 0.5f
                abs(x - center)
            }
        val (l, r) = paneBoundsX[idx]
        val label = when {
            paneIds.size == 2 && idx == 0 -> "松开替换左侧"
            paneIds.size == 2 && idx == 1 -> "松开替换右侧"
            else -> "松开替换第 ${idx + 1} 栏"
        }
        return MultiPaneDropTarget.ReplacePane(
            paneId = paneIds[idx],
            paneIndex = idx,
            rect = DropRectPx(l, paperTop, r, paperBottom),
            label = label,
        )
    }
}
