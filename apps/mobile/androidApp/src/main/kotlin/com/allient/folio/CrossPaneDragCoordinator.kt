package com.allient.folio

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Pure-Kotlin window-space rectangle so pane hit-testing works identically in JVM tests and Android UI. */
internal data class PaneBounds(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val width: Float get() = (right - left).coerceAtLeast(0f)
    val height: Float get() = (bottom - top).coerceAtLeast(0f)
    val centerX: Float get() = (left + right) * 0.5f
    val centerY: Float get() = (top + bottom) * 0.5f

    fun contains(x: Float, y: Float): Boolean =
        x.isFinite() && y.isFinite() && width > 0f && height > 0f &&
            x >= left && x <= right && y >= top && y <= bottom
}

/** Normalized page coordinate (0..1 on paged sheets; unbounded on infinite canvases) or window coordinate. */
internal data class PagePoint(val x: Float, val y: Float)

/** Floating ghost preview dimensions in window pixels. */
internal data class PreviewSize(val widthPx: Float, val heightPx: Float)

/** Normalized crop rectangle inside an image [0..1]. */
internal data class NormalizedCropRect(
    val left: Float = 0f,
    val top: Float = 0f,
    val right: Float = 1f,
    val bottom: Float = 1f,
) {
    fun normalized(): NormalizedCropRect {
        val l = left.coerceIn(0f, 1f)
        val r = right.coerceIn(l, 1f)
        val t = top.coerceIn(0f, 1f)
        val b = bottom.coerceIn(t, 1f)
        return NormalizedCropRect(l, t, r, b)
    }
}

/**
 * Transfer semantics for cross-pane drop.
 * Default is [Copy] so dragging ink/stickers off an exam paper or textbook into a scratchpad never destroys the original.
 */
internal enum class CrossPaneTransferMode {
    Copy,
    Move,
}

/**
 * Serializable, pane-independent drag payload carrying either lasso-selected ink strokes (with center-relative
 * normalized point offsets) or an image sticker (preserving path, aspect ratio, crop, and white-background transparency).
 */
internal sealed interface CrossPanePayload {
    val sourcePageAspect: Float

    /** Stroke whose point coordinates are stored as offsets relative to the selection's bounding-box center `(0, 0)`. */
    data class RelativeStroke(
        val originalId: String,
        val brush: String,
        val color: Int,
        val width: Float,
        val relativePoints: List<InkPoint>,
        val tags: List<String> = emptyList(),
        val filled: Boolean = false,
        val engine: String = "legacy",
        val lineStyle: String = "solid",
        val fillColor: Int? = null,
        val texture: Float = .65f,
        val grain: Float = 1f,
        val angle: Float = 0f,
        val variant: String = "",
    )

    data class Strokes(
        val strokes: List<RelativeStroke>,
        val selectionWidth: Float,
        val selectionHeight: Float,
        override val sourcePageAspect: Float = 1.6f,
    ) : CrossPanePayload {
        val originalStrokeIds: List<String> get() = strokes.map { it.originalId }

        /**
         * Places fresh copies of all strokes centered at [targetCenter], adjusting vertical scale if the target page
         * has a different aspect ratio, and clamping cleanly inside `[0..1]` for paged sheets.
         */
        fun materializeAt(
            targetCenter: PagePoint,
            targetLayerId: String = "ink",
            infiniteCanvas: Boolean = false,
            targetPageAspect: Float = sourcePageAspect,
        ): List<InkStroke> {
            if (strokes.isEmpty()) return emptyList()
            val yScale = if (sourcePageAspect > 0f && targetPageAspect > 0f) sourcePageAspect / targetPageAspect else 1f
            val halfW = selectionWidth * 0.5f
            val halfH = selectionHeight * yScale * 0.5f
            val cx = if (infiniteCanvas) targetCenter.x else clampCenter(targetCenter.x, halfW)
            val cy = if (infiniteCanvas) targetCenter.y else clampCenter(targetCenter.y, halfH)

            return strokes.map { s ->
                val placedPoints = s.relativePoints.map { p ->
                    val rawX = cx + p.x
                    val rawY = cy + p.y * yScale
                    InkPoint(
                        x = if (infiniteCanvas) rawX else rawX.coerceIn(0f, 1f),
                        y = if (infiniteCanvas) rawY else rawY.coerceIn(0f, 1f),
                        pressure = p.pressure,
                        elapsedMillis = p.elapsedMillis,
                    )
                }
                InkStroke(
                    brush = s.brush,
                    color = s.color,
                    width = s.width,
                    points = placedPoints,
                    id = newId(),
                    layerId = targetLayerId,
                    tags = s.tags,
                    filled = s.filled,
                    engine = s.engine,
                    lineStyle = s.lineStyle,
                    fillColor = s.fillColor,
                    texture = s.texture,
                    grain = s.grain,
                    angle = s.angle,
                    variant = s.variant,
                )
            }
        }

        companion object {
            fun fromSelection(selectedStrokes: List<InkStroke>, sourcePageAspect: Float = 1.6f): Strokes {
                val nonEmpty = selectedStrokes.filter { it.points.isNotEmpty() }
                if (nonEmpty.isEmpty()) {
                    return Strokes(emptyList(), 0f, 0f, sourcePageAspect)
                }
                var minX = Float.MAX_VALUE
                var maxX = -Float.MAX_VALUE
                var minY = Float.MAX_VALUE
                var maxY = -Float.MAX_VALUE
                for (stroke in nonEmpty) {
                    val b = stroke.bounds
                    if (b.left < minX) minX = b.left
                    if (b.right > maxX) maxX = b.right
                    if (b.top < minY) minY = b.top
                    if (b.bottom > maxY) maxY = b.bottom
                }
                val cx = (minX + maxX) * 0.5f
                val cy = (minY + maxY) * 0.5f
                val rel = nonEmpty.map { stroke ->
                    RelativeStroke(
                        originalId = stroke.id,
                        brush = stroke.brush,
                        color = stroke.color,
                        width = stroke.width,
                        relativePoints = stroke.points.map { p ->
                            InkPoint(p.x - cx, p.y - cy, p.pressure, p.elapsedMillis)
                        },
                        tags = stroke.tags,
                        filled = stroke.filled,
                        engine = stroke.engine,
                        lineStyle = stroke.lineStyle,
                        fillColor = stroke.fillColor,
                        texture = stroke.texture,
                        grain = stroke.grain,
                        angle = stroke.angle,
                        variant = stroke.variant,
                    )
                }
                return Strokes(
                    strokes = rel,
                    selectionWidth = (maxX - minX).coerceAtLeast(0f),
                    selectionHeight = (maxY - minY).coerceAtLeast(0f),
                    sourcePageAspect = sourcePageAspect,
                )
            }
        }
    }

    data class Image(
        val originalImageId: String,
        val path: String,
        /** Physical width / height aspect ratio of the image sticker. */
        val aspectRatio: Float,
        val normalizedWidth: Float,
        val normalizedHeight: Float,
        val rotation: Float = 0f,
        val flipX: Boolean = false,
        val flipY: Boolean = false,
        val gaps: List<PaperGap> = emptyList(),
        val cropRect: NormalizedCropRect? = null,
        val transparentWhiteBackground: Boolean = false,
        override val sourcePageAspect: Float = 1.6f,
    ) : CrossPanePayload {
        /**
         * Places a fresh [InkImage] centered at [targetCenter], preserving visual aspect ratio across pages with
         * different [targetPageAspect], and clamping cleanly within `[0..1]` for paged notebooks.
         */
        fun materializeAt(
            targetCenter: PagePoint,
            targetLayerId: String = "ink",
            z: Float = 0f,
            infiniteCanvas: Boolean = false,
            targetPageAspect: Float = sourcePageAspect,
        ): InkImage {
            val safeAspect = if (targetPageAspect > 0f) targetPageAspect else 1.6f
            val safeRatio = if (aspectRatio.isFinite() && aspectRatio > 0f) aspectRatio else 1f
            var w = normalizedWidth.coerceAtLeast(0.02f)
            // Keep physical width/height = aspectRatio on target page: w / (h * targetPageAspect) = aspectRatio.
            var h = (w / (safeRatio * safeAspect)).coerceAtLeast(0.02f)
            if (!infiniteCanvas) {
                val maxScale = min(if (w > 1f) 1f / w else 1f, if (h > 1f) 1f / h else 1f)
                w *= maxScale
                h *= maxScale
            }
            val x = if (infiniteCanvas) {
                targetCenter.x - w * 0.5f
            } else {
                (targetCenter.x - w * 0.5f).coerceIn(0f, (1f - w).coerceAtLeast(0f))
            }
            val y = if (infiniteCanvas) {
                targetCenter.y - h * 0.5f
            } else {
                (targetCenter.y - h * 0.5f).coerceIn(0f, (1f - h).coerceAtLeast(0f))
            }
            val crop = cropRect?.normalized()
            return InkImage(
                id = newId(),
                path = path,
                x = x,
                y = y,
                width = w,
                height = h,
                layerId = targetLayerId,
                rotation = rotation,
                flipX = flipX,
                flipY = flipY,
                z = z,
                gaps = gaps,
                cropLeft = crop?.left ?: 0f,
                cropTop = crop?.top ?: 0f,
                cropRight = crop?.right ?: 1f,
                cropBottom = crop?.bottom ?: 1f,
                transparentWhite = transparentWhiteBackground,
            )
        }

        companion object {
            fun fromInkImage(
                image: InkImage,
                sourcePageAspect: Float = 1.6f,
                cropRect: NormalizedCropRect? = NormalizedCropRect(
                    image.cropLeft,
                    image.cropTop,
                    image.cropRight,
                    image.cropBottom,
                ),
                transparentWhiteBackground: Boolean = image.transparentWhite,
            ): Image {
                val safeAspect = if (sourcePageAspect > 0f) sourcePageAspect else 1.6f
                val physicalRatio = if (image.height > 1e-5f) {
                    image.width / (image.height * safeAspect)
                } else {
                    1f
                }
                return Image(
                    originalImageId = image.id,
                    path = image.path,
                    aspectRatio = physicalRatio.coerceIn(0.05f, 20f),
                    normalizedWidth = image.width,
                    normalizedHeight = image.height,
                    rotation = image.rotation,
                    flipX = image.flipX,
                    flipY = image.flipY,
                    gaps = image.gaps,
                    cropRect = cropRect?.normalized(),
                    transparentWhiteBackground = transparentWhiteBackground,
                    sourcePageAspect = safeAspect,
                )
            }
        }
    }
}

private fun clampCenter(center: Float, halfExtent: Float): Float {
    val safeHalf = halfExtent.coerceIn(0f, 0.5f)
    return center.coerceIn(safeHalf, 1f - safeHalf)
}

/** Drop event delivered to the target pane's [PaneDropTarget.onDrop] callback. */
internal data class CrossPaneDropEvent(
    val sourcePaneId: String,
    val targetPaneId: String,
    val payload: CrossPanePayload,
    val transferMode: CrossPaneTransferMode,
    /** Page coordinate after clamping (identical to [rawPagePoint] on infinite canvases). */
    val pagePoint: PagePoint,
    /** Exact mapped page coordinate returned by `screenToPage` before clamping. */
    val rawPagePoint: PagePoint,
    val wasClamped: Boolean,
)

/** Registered split-screen pane geometry and drop handlers (supports 2, 3, 4+ panes and floating panes). */
internal data class PaneDropTarget(
    val paneId: String,
    val boundsInWindow: PaneBounds,
    val label: String = paneId,
    /** Higher zOrder wins when panes overlap (e.g. a floating scratchpad above a tiled split). */
    val zOrder: Int = 0,
    val acceptsDrop: Boolean = true,
    val isInfiniteCanvas: Boolean = false,
    val pageAspect: Float = 1.6f,
    /** Maps window-space pixel coordinates `(screenX, screenY)` into target page coordinates. */
    val screenToPage: (screenX: Float, screenY: Float) -> PagePoint?,
    /** Inserts dropped content into the target pane (recording an independent undo entry); returns true if accepted. */
    val onDrop: (CrossPaneDropEvent) -> Boolean,
    /** Optional removal hook invoked on the source pane only when `transferMode == Move` and target accepted the drop. */
    val onRemoveFromSource: ((CrossPanePayload) -> Unit)? = null,
)

/** Observable snapshot consumed by top-level Compose overlay for ghost preview and target pane highlight. */
internal data class CrossPaneDragState(
    val active: Boolean = false,
    val sourcePaneId: String? = null,
    val hoveredTargetPaneId: String? = null,
    val hoveredTargetBounds: PaneBounds? = null,
    val windowPosition: PagePoint = PagePoint(0f, 0f),
    val previewSize: PreviewSize = PreviewSize(0f, 0f),
    val label: String = "",
    val payload: CrossPanePayload? = null,
    val transferMode: CrossPaneTransferMode = CrossPaneTransferMode.Copy,
) {
    val isOverTargetPane: Boolean
        get() = active && hoveredTargetPaneId != null && hoveredTargetPaneId != sourcePaneId
}

/** Terminal outcome of [CrossPaneDragCoordinator.endDrag]. */
internal sealed interface CrossPaneDropResult {
    data class Dropped(val event: CrossPaneDropEvent, val removedFromSource: Boolean) : CrossPaneDropResult
    data object ReturnedToSource : CrossPaneDropResult
    data object RejectedByTarget : CrossPaneDropResult
    data object Cancelled : CrossPaneDropResult
}

/** Outcome of applying a [CrossPaneDropEvent] to a [NotebookPage] (for independent undo + auto-selection). */
internal data class CrossPanePageDropOutcome(
    val updatedPage: NotebookPage,
    val insertedStrokeIds: Set<String> = emptySet(),
    val insertedImageId: String? = null,
)

/**
 * Pure helper to materialize a [CrossPaneDropEvent] onto a target [NotebookPage] so the caller can wrap it in
 * `targetPane.applyPage { ... }` for a clean, independent undo step and immediate selection of the dropped items.
 */
internal object CrossPanePageDropper {
    fun applyDrop(
        page: NotebookPage,
        event: CrossPaneDropEvent,
        targetLayerId: String = "ink",
        infiniteCanvas: Boolean = false,
        targetPageAspect: Float = event.payload.sourcePageAspect,
    ): CrossPanePageDropOutcome {
        val layerId = page.layers.firstOrNull { it.id == targetLayerId && it.visible && !it.locked }?.id
            ?: page.layers.firstOrNull { it.visible && !it.locked }?.id
            ?: targetLayerId
        return when (val payload = event.payload) {
            is CrossPanePayload.Strokes -> {
                val placed = payload.materializeAt(
                    targetCenter = event.pagePoint,
                    targetLayerId = layerId,
                    infiniteCanvas = infiniteCanvas,
                    targetPageAspect = targetPageAspect,
                )
                CrossPanePageDropOutcome(
                    updatedPage = page.copy(strokes = page.strokes + placed),
                    insertedStrokeIds = placed.map { it.id }.toSet(),
                )
            }

            is CrossPanePayload.Image -> {
                val nextZ = page.images.filter { it.layerId == layerId }.maxOfOrNull { it.z }?.plus(0.1f) ?: 0f
                val placed = payload.materializeAt(
                    targetCenter = event.pagePoint,
                    targetLayerId = layerId,
                    z = nextZ,
                    infiniteCanvas = infiniteCanvas,
                    targetPageAspect = targetPageAspect,
                )
                CrossPanePageDropOutcome(
                    updatedPage = page.copy(images = page.images + placed),
                    insertedImageId = placed.id,
                )
            }
        }
    }

    /** Removes moved strokes/image from a source [NotebookPage] when `transferMode == Move`. */
    fun removeFromPage(page: NotebookPage, payload: CrossPanePayload): NotebookPage = when (payload) {
        is CrossPanePayload.Strokes -> {
            val removeIds = payload.originalStrokeIds.toHashSet()
            page.copy(strokes = page.strokes.filterNot { it.id in removeIds })
        }
        is CrossPanePayload.Image -> {
            page.copy(images = page.images.filterNot { it.id == payload.originalImageId })
        }
    }
}

/**
 * Multi-pane (2/3/4+ column & floating) cross-pane drag coordinator for lassoed ink strokes and image stickers.
 *
 * Panes register their window bounds and `screenToPage` mappers; during drag the coordinator tracks the hovered
 * target pane and exposes both Compose state (`composeState`) and [StateFlow] (`stateFlow`) for ghost preview rendering.
 */
internal class CrossPaneDragCoordinator {
    private val panes = linkedMapOf<String, PaneDropTarget>()
    private val _stateFlow = MutableStateFlow(CrossPaneDragState())

    val stateFlow: StateFlow<CrossPaneDragState> = _stateFlow.asStateFlow()
    var composeState: CrossPaneDragState by mutableStateOf(CrossPaneDragState())
        private set

    val state: CrossPaneDragState get() = _stateFlow.value

    fun registerPane(target: PaneDropTarget) {
        panes[target.paneId] = target
        if (state.active) {
            refreshHover(state.windowPosition.x, state.windowPosition.y)
        }
    }

    fun updatePaneBounds(paneId: String, boundsInWindow: PaneBounds) {
        val current = panes[paneId] ?: return
        panes[paneId] = current.copy(boundsInWindow = boundsInWindow)
        if (state.active) {
            refreshHover(state.windowPosition.x, state.windowPosition.y)
        }
    }

    fun unregisterPane(paneId: String) {
        panes.remove(paneId)
        if (state.active && state.hoveredTargetPaneId == paneId) {
            refreshHover(state.windowPosition.x, state.windowPosition.y)
        }
    }

    fun registeredPaneIds(): Set<String> = panes.keys.toSet()

    /** Finds the topmost pane under `(windowX, windowY)`, optionally excluding [excludePaneId]. */
    fun findTargetPane(windowX: Float, windowY: Float, excludePaneId: String? = null): PaneDropTarget? {
        var best: PaneDropTarget? = null
        for (pane in panes.values) {
            if (!pane.acceptsDrop) continue
            if (excludePaneId != null && pane.paneId == excludePaneId) continue
            if (!pane.boundsInWindow.contains(windowX, windowY)) continue
            if (best == null || pane.zOrder >= best.zOrder) {
                best = pane
            }
        }
        return best
    }

    /**
     * Begins a cross-pane drag session.
     * Defaults to [CrossPaneTransferMode.Copy] so dragging content off an exam sheet never destroys the original.
     */
    fun startDrag(
        sourcePaneId: String,
        payload: CrossPanePayload,
        startWindowX: Float,
        startWindowY: Float,
        previewWidthPx: Float,
        previewHeightPx: Float,
        mode: CrossPaneTransferMode = CrossPaneTransferMode.Copy,
        label: String = defaultLabel(payload, mode),
    ) {
        val hovered = findTargetPane(startWindowX, startWindowY, excludePaneId = sourcePaneId)
        publish(
            CrossPaneDragState(
                active = true,
                sourcePaneId = sourcePaneId,
                hoveredTargetPaneId = hovered?.paneId,
                hoveredTargetBounds = hovered?.boundsInWindow,
                windowPosition = PagePoint(startWindowX, startWindowY),
                previewSize = PreviewSize(previewWidthPx.coerceAtLeast(1f), previewHeightPx.coerceAtLeast(1f)),
                label = label,
                payload = payload,
                transferMode = mode,
            ),
        )
    }

    /** Updates pointer position in window coordinates and recalculates hovered target pane. */
    fun updateDrag(windowX: Float, windowY: Float) {
        if (!state.active) return
        refreshHover(windowX, windowY)
    }

    /**
     * Ends the drag at `(windowX, windowY)`. If released over a different registered pane, maps the window point into
     * target page coordinates (clamping to `[0..1]` for paged sheets), invokes target `onDrop`, and removes from source
     * only when `transferMode == Move` and target accepted the drop.
     */
    fun endDrag(
        windowX: Float = state.windowPosition.x,
        windowY: Float = state.windowPosition.y,
    ): CrossPaneDropResult {
        val current = state
        if (!current.active) return CrossPaneDropResult.Cancelled
        val sourceId = current.sourcePaneId
        val payload = current.payload
        if (sourceId == null || payload == null) {
            cancelDrag()
            return CrossPaneDropResult.Cancelled
        }

        val target = findTargetPane(windowX, windowY, excludePaneId = sourceId)
        if (target == null) {
            cancelDrag()
            return CrossPaneDropResult.ReturnedToSource
        }

        val rawPoint = target.screenToPage(windowX, windowY)
        if (rawPoint == null || !rawPoint.x.isFinite() || !rawPoint.y.isFinite()) {
            cancelDrag()
            return CrossPaneDropResult.RejectedByTarget
        }

        val mappedPoint = if (target.isInfiniteCanvas) {
            rawPoint
        } else {
            PagePoint(rawPoint.x.coerceIn(0f, 1f), rawPoint.y.coerceIn(0f, 1f))
        }
        val wasClamped = mappedPoint != rawPoint

        val event = CrossPaneDropEvent(
            sourcePaneId = sourceId,
            targetPaneId = target.paneId,
            payload = payload,
            transferMode = current.transferMode,
            pagePoint = mappedPoint,
            rawPagePoint = rawPoint,
            wasClamped = wasClamped,
        )

        val accepted = target.onDrop(event)
        var removedFromSource = false
        if (accepted && current.transferMode == CrossPaneTransferMode.Move) {
            panes[sourceId]?.onRemoveFromSource?.let { remove ->
                remove(payload)
                removedFromSource = true
            }
        }
        cancelDrag()
        return if (accepted) {
            CrossPaneDropResult.Dropped(event = event, removedFromSource = removedFromSource)
        } else {
            CrossPaneDropResult.RejectedByTarget
        }
    }

    /** Aborts the current drag cleanly without modifying any pane. */
    fun cancelDrag() {
        if (state.active) {
            publish(CrossPaneDragState())
        }
    }

    private fun refreshHover(windowX: Float, windowY: Float) {
        val current = state
        val hovered = findTargetPane(windowX, windowY, excludePaneId = current.sourcePaneId)
        publish(
            current.copy(
                hoveredTargetPaneId = hovered?.paneId,
                hoveredTargetBounds = hovered?.boundsInWindow,
                windowPosition = PagePoint(windowX, windowY),
            ),
        )
    }

    private fun publish(next: CrossPaneDragState) {
        _stateFlow.value = next
        composeState = next
    }

    companion object {
        fun defaultTransferMode(sourceIsDraft: Boolean = false): CrossPaneTransferMode =
            if (sourceIsDraft) CrossPaneTransferMode.Move else CrossPaneTransferMode.Copy

        fun defaultLabel(payload: CrossPanePayload, mode: CrossPaneTransferMode): String {
            val verb = if (mode == CrossPaneTransferMode.Move) "移动" else "复制"
            return when (payload) {
                is CrossPanePayload.Strokes -> "$verb ${payload.strokes.size} 条笔迹"
                is CrossPanePayload.Image -> "${verb}图片贴图"
            }
        }
    }
}

/**
 * One-line top-level Compose overlay for [CrossPaneDragCoordinator]:
 * renders a soft highlight frame on the hovered target pane and a translucent floating ghost preview card.
 */
@Composable
internal fun CrossPaneDragOverlay(
    coordinator: CrossPaneDragCoordinator,
    modifier: Modifier = Modifier,
    accentColor: Color = FolioColors.Sage,
) {
    val drag = coordinator.composeState
    if (!drag.active) return
    val density = LocalDensity.current

    Box(modifier = modifier.fillMaxSize()) {
        // 1. Soft target-pane border highlight while hovering another pane.
        val targetBounds = drag.hoveredTargetBounds
        if (drag.isOverTargetPane && targetBounds != null) {
            Box(
                modifier = Modifier
                    .offset { IntOffset(targetBounds.left.roundToInt(), targetBounds.top.roundToInt()) }
                    .size(
                        width = with(density) { targetBounds.width.toDp() },
                        height = with(density) { targetBounds.height.toDp() },
                    )
                    .background(accentColor.copy(alpha = 0.06f))
                    .border(2.dp, accentColor.copy(alpha = 0.75f), RoundedCornerShape(8.dp)),
            )
        }

        // 2. Translucent floating ghost preview following pointer in window space.
        val ghostW = drag.previewSize.widthPx.coerceIn(with(density) { 88.dp.toPx() }, with(density) { 260.dp.toPx() })
        val ghostH = drag.previewSize.heightPx.coerceIn(with(density) { 44.dp.toPx() }, with(density) { 180.dp.toPx() })
        Surface(
            modifier = Modifier
                .offset {
                    IntOffset(
                        (drag.windowPosition.x - ghostW * 0.5f).roundToInt(),
                        (drag.windowPosition.y - ghostH * 0.5f).roundToInt(),
                    )
                }
                .size(
                    width = with(density) { ghostW.toDp() },
                    height = with(density) { ghostH.toDp() },
                ),
            shape = RoundedCornerShape(12.dp),
            color = FolioColors.Surface.copy(alpha = 0.86f),
            border = BorderStroke(
                width = 1.5.dp,
                color = if (drag.isOverTargetPane) accentColor else accentColor.copy(alpha = 0.45f),
            ),
            shadowElevation = 8.dp,
        ) {
            Box(Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 6.dp), contentAlignment = Alignment.Center) {
                Text(
                    text = if (drag.isOverTargetPane) "松手${drag.label}" else drag.label,
                    fontSize = 12.sp,
                    color = if (drag.isOverTargetPane) accentColor else FolioColors.Ink,
                    maxLines = 1,
                )
            }
        }
    }
}
