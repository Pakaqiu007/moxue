package com.allient.folio

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import kotlin.math.roundToInt

internal const val SCRATCHPAD_MIN_WIDTH_DP = 240f
internal const val SCRATCHPAD_MIN_HEIGHT_DP = 190f
internal const val SCRATCHPAD_DEFAULT_WIDTH_DP = 390f
internal const val SCRATCHPAD_DEFAULT_HEIGHT_DP = 300f

internal data class ScratchpadBoundsDp(
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
)

/** Clamps floating scratchpad position and size strictly inside [containerW] × [containerH]. */
internal fun clampScratchpadBounds(
    bounds: ScratchpadBoundsDp,
    containerW: Float,
    containerH: Float,
    marginDp: Float = 8f,
): ScratchpadBoundsDp {
    val maxW = (containerW - marginDp * 2f).coerceAtLeast(160f)
    val maxH = (containerH - marginDp * 2f).coerceAtLeast(140f)
    val minW = minOf(SCRATCHPAD_MIN_WIDTH_DP, maxW)
    val minH = minOf(SCRATCHPAD_MIN_HEIGHT_DP, maxH)
    val w = bounds.width.coerceIn(minW, maxW)
    val h = bounds.height.coerceIn(minH, maxH)
    val maxX = (containerW - w - marginDp).coerceAtLeast(marginDp)
    val maxY = (containerH - h - marginDp).coerceAtLeast(marginDp)
    return ScratchpadBoundsDp(
        x = bounds.x.coerceIn(marginDp, maxX),
        y = bounds.y.coerceIn(marginDp, maxY),
        width = w,
        height = h,
    )
}

/** Moves [bounds] by ([dxDp], [dyDp]) and clamps cleanly inside the viewport. */
internal fun moveScratchpadBounds(
    bounds: ScratchpadBoundsDp,
    dxDp: Float,
    dyDp: Float,
    containerW: Float,
    containerH: Float,
): ScratchpadBoundsDp = clampScratchpadBounds(
    bounds.copy(x = bounds.x + dxDp, y = bounds.y + dyDp),
    containerW,
    containerH,
)

/** Resizes [bounds] from its bottom-right corner by ([dwDp], [dhDp]), clamped inside the viewport. */
internal fun resizeScratchpadBounds(
    bounds: ScratchpadBoundsDp,
    dwDp: Float,
    dhDp: Float,
    containerW: Float,
    containerH: Float,
    marginDp: Float = 8f,
): ScratchpadBoundsDp {
    val maxW = (containerW - bounds.x - marginDp).coerceAtLeast(160f)
    val maxH = (containerH - bounds.y - marginDp).coerceAtLeast(140f)
    val minW = minOf(SCRATCHPAD_MIN_WIDTH_DP, maxW)
    val minH = minOf(SCRATCHPAD_MIN_HEIGHT_DP, maxH)
    val nextW = (bounds.width + dwDp).coerceIn(minW, maxW)
    val nextH = (bounds.height + dhDp).coerceIn(minH, maxH)
    return clampScratchpadBounds(bounds.copy(width = nextW, height = nextH), containerW, containerH, marginDp)
}

/**
 * Session-scoped state for the floating infinite scratchpad window (#10).
 * Keeps strokes, undo/redo, position, size, opacity, and collapse state across pane switches
 * without ever interrupting or reflowing the underlying single-pane or multi-pane notebooks.
 */
internal class FloatingScratchpadState {
    var visible by mutableStateOf(false)
    var collapsed by mutableStateOf(false)
    var translucent by mutableStateOf(false)
    var xDp by mutableFloatStateOf(36f)
    var yDp by mutableFloatStateOf(96f)
    var widthDp by mutableFloatStateOf(SCRATCHPAD_DEFAULT_WIDTH_DP)
    var heightDp by mutableFloatStateOf(SCRATCHPAD_DEFAULT_HEIGHT_DP)
    var initializedPosition by mutableStateOf(false)

    var page by mutableStateOf(
        NotebookPage(
            id = "floating-scratchpad",
            template = InfinitePaper("grid").template,
        ),
    )
    val undo = mutableStateListOf<NotebookPage>()
    val redo = mutableStateListOf<NotebookPage>()
    var canvasView: InkCanvasView? = null

    val bounds: ScratchpadBoundsDp
        get() = ScratchpadBoundsDp(xDp, yDp, widthDp, heightDp)

    fun applyBounds(next: ScratchpadBoundsDp) {
        xDp = next.x
        yDp = next.y
        widthDp = next.width
        heightDp = next.height
    }

    fun toggleOpen() {
        when {
            !visible -> {
                visible = true
                collapsed = false
            }
            collapsed -> collapsed = false
            else -> collapsed = true
        }
    }

    fun applyStrokes(strokes: List<InkStroke>) {
        if (strokes == page.strokes) return
        if (undo.size >= 60) undo.removeAt(0)
        undo.add(page)
        redo.clear()
        page = page.copy(strokes = strokes)
    }

    fun clear() {
        canvasView?.flushInput()
        if (page.strokes.isEmpty()) return
        if (undo.size >= 60) undo.removeAt(0)
        undo.add(page)
        redo.clear()
        page = page.copy(strokes = emptyList())
    }

    fun stepUndo() {
        canvasView?.flushInput()
        if (undo.isEmpty()) return
        redo.add(page)
        page = undo.removeAt(undo.lastIndex)
    }

    fun resetViewport() {
        canvasView?.flushInput()
        canvasView?.resetViewport()
    }
}

internal object FloatingScratchpadTags {
    const val WINDOW = "floating-scratchpad-window"
    const val HEADER = "floating-scratchpad-header"
    const val COLLAPSED = "floating-scratchpad-collapsed"
    const val CLEAR = "floating-scratchpad-clear"
    const val UNDO = "floating-scratchpad-undo"
    const val OPACITY = "floating-scratchpad-opacity"
    const val COLLAPSE = "floating-scratchpad-collapse"
    const val CLOSE = "floating-scratchpad-close"
    const val RESIZE = "floating-scratchpad-resize"
}

/**
 * Floating draggable & resizable infinite scratchpad window layered cleanly above the editor.
 * Reuses [InkCanvasView] with `infiniteCanvas = true` so both stylus writing and finger pan/zoom
 * work identically to the main whiteboard without disturbing underlying single/multi-pane layouts.
 */
@Composable
internal fun FloatingScratchpadOverlay(
    state: FloatingScratchpadState,
    brush: BrushStyle,
    fingerDrawing: Boolean,
    pinchToZoom: Boolean,
    pressureCurve: ResponseCurve,
    pressureCurveEnabled: Boolean,
    velocityCurve: ResponseCurve,
    velocityCurveEnabled: Boolean,
    tiltCurve: ResponseCurve,
    tiltCurveEnabled: Boolean,
    holdForShapes: Boolean,
    holds: HoldGestures,
    straightHighlighter: Boolean,
    modifier: Modifier = Modifier,
) {
    if (!state.visible) return
    val density = LocalDensity.current
    BoxWithConstraints(modifier.fillMaxSize().zIndex(30f)) {
        val containerW = maxWidth.value.coerceAtLeast(240f)
        val containerH = maxHeight.value.coerceAtLeast(240f)
        if (!state.initializedPosition) {
            state.initializedPosition = true
            val initialW = minOf(SCRATCHPAD_DEFAULT_WIDTH_DP, containerW * 0.44f).coerceAtLeast(minOf(SCRATCHPAD_MIN_WIDTH_DP, containerW - 24f))
            val initialH = minOf(SCRATCHPAD_DEFAULT_HEIGHT_DP, containerH * 0.48f).coerceAtLeast(minOf(SCRATCHPAD_MIN_HEIGHT_DP, containerH - 24f))
            state.applyBounds(
                clampScratchpadBounds(
                    ScratchpadBoundsDp(
                        x = (containerW - initialW - 24f).coerceAtLeast(12f),
                        y = 92f,
                        width = initialW,
                        height = initialH,
                    ),
                    containerW,
                    containerH,
                ),
            )
        }

        val clamped = clampScratchpadBounds(state.bounds, containerW, containerH)
        if (clamped != state.bounds) state.applyBounds(clamped)

        // Collapsed compact corner chip — 1 tap reopens with all strokes preserved.
        if (state.collapsed) {
            val chipX = with(density) { clamped.x.dp.roundToPx().coerceIn(8, (maxWidth.roundToPx() - 104.dp.roundToPx()).coerceAtLeast(8)) }
            val chipY = with(density) { clamped.y.dp.roundToPx().coerceIn(8, (maxHeight.roundToPx() - 44.dp.roundToPx()).coerceAtLeast(8)) }
            Surface(
                modifier = Modifier
                    .offset { IntOffset(chipX, chipY) }
                    .testTag(FloatingScratchpadTags.COLLAPSED)
                    .pointerInput(containerW, containerH) {
                        detectDragGestures { change, dragAmount ->
                            change.consume()
                            with(density) {
                                state.applyBounds(
                                    moveScratchpadBounds(
                                        state.bounds,
                                        dragAmount.x.toDp().value,
                                        dragAmount.y.toDp().value,
                                        containerW,
                                        containerH,
                                    ),
                                )
                            }
                        }
                    }
                    .clickable(role = Role.Button) { state.collapsed = false }
                    .semantics { contentDescription = "展开悬浮草稿纸" },
                shape = RoundedCornerShape(999.dp),
                color = FolioColors.Surface.copy(alpha = 0.94f),
                border = BorderStroke(1.dp, FolioColors.Sage.copy(alpha = 0.65f)),
                shadowElevation = 6.dp,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    InkSymbol(InkIcon.Sticky, Modifier.size(16.dp), FolioColors.SageText)
                    Text("草稿纸", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = FolioColors.SageText)
                }
            }
            return@BoxWithConstraints
        }

        val cardBgAlpha = if (state.translucent) 0.78f else 1f
        val xPx = with(density) { clamped.x.dp.roundToPx() }
        val yPx = with(density) { clamped.y.dp.roundToPx() }

        Surface(
            modifier = Modifier
                .offset { IntOffset(xPx, yPx) }
                .size(clamped.width.dp, clamped.height.dp)
                .testTag(FloatingScratchpadTags.WINDOW),
            shape = RoundedCornerShape(14.dp),
            color = FolioColors.Surface.copy(alpha = cardBgAlpha),
            border = BorderStroke(1.dp, FolioColors.Sage.copy(alpha = 0.55f)),
            shadowElevation = 10.dp,
        ) {
            Box(Modifier.fillMaxSize()) {
                Column(Modifier.fillMaxSize()) {
                    // Draggable title bar with quick actions.
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(36.dp)
                            .background(FolioColors.SurfaceRaised.copy(alpha = if (state.translucent) 0.88f else 1f))
                            .testTag(FloatingScratchpadTags.HEADER)
                            .pointerInput(containerW, containerH) {
                                detectDragGestures { change, dragAmount ->
                                    change.consume()
                                    with(density) {
                                        state.applyBounds(
                                            moveScratchpadBounds(
                                                state.bounds,
                                                dragAmount.x.toDp().value,
                                                dragAmount.y.toDp().value,
                                                containerW,
                                                containerH,
                                            ),
                                        )
                                    }
                                }
                            }
                            .padding(start = 10.dp, end = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("⠿", fontSize = 13.sp, color = ChromeMuted)
                        Spacer(Modifier.width(5.dp))
                        Text(
                            "草稿纸",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = ChromeInk,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                        )
                        @Composable fun MiniAction(
                            label: String,
                            tag: String,
                            enabled: Boolean = true,
                            active: Boolean = false,
                            onClick: () -> Unit,
                        ) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(if (active) FolioColors.AccentSoft else Color.Transparent)
                                    .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
                                    .testTag(tag)
                                    .padding(horizontal = 6.dp, vertical = 4.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    label,
                                    fontSize = 11.sp,
                                    color = when {
                                        !enabled -> FolioColors.Disabled
                                        active -> FolioColors.SageText
                                        else -> ChromeInk
                                    },
                                    maxLines = 1,
                                )
                            }
                        }
                        MiniAction(
                            label = if (state.translucent) "纯白" else "透明",
                            tag = FloatingScratchpadTags.OPACITY,
                            active = state.translucent,
                        ) { state.translucent = !state.translucent }
                        MiniAction(
                            label = "撤销",
                            tag = FloatingScratchpadTags.UNDO,
                            enabled = state.undo.isNotEmpty(),
                        ) { state.stepUndo() }
                        MiniAction(
                            label = "清空",
                            tag = FloatingScratchpadTags.CLEAR,
                            enabled = state.page.strokes.isNotEmpty(),
                        ) { state.clear() }
                        MiniAction(
                            label = "收起",
                            tag = FloatingScratchpadTags.COLLAPSE,
                        ) {
                            state.canvasView?.flushInput()
                            state.collapsed = true
                        }
                        Box(
                            modifier = Modifier
                                .size(26.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .clickable(role = Role.Button) {
                                    state.canvasView?.flushInput()
                                    state.visible = false
                                }
                                .testTag(FloatingScratchpadTags.CLOSE)
                                .semantics { contentDescription = "关闭悬浮草稿纸" },
                            contentAlignment = Alignment.Center,
                        ) {
                            InkSymbol(InkIcon.Close, Modifier.size(13.dp), ChromeMuted)
                        }
                    }
                    HorizontalDivider(color = ChromeLine)
                    // Infinite canvas drawing surface reusing Moxue's native InkCanvasView.
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .clipToBounds(),
                    ) {
                        AndroidView(
                            modifier = Modifier.fillMaxSize(),
                            factory = { ctx ->
                                InkCanvasView(ctx) { strokes ->
                                    state.applyStrokes(strokes)
                                }.also { view ->
                                    state.canvasView = view
                                }
                            },
                            update = { v ->
                                v.infiniteCanvas = true
                                v.documentZoom = false
                                v.freePan = true
                                v.template = state.page.template
                                v.paperColor = state.page.paperColor
                                v.layers = state.page.layers
                                v.activeLayerId = state.page.layers.firstOrNull()?.id ?: "ink"
                                v.brush = brush
                                v.mode = CanvasMode.Write
                                v.fingerDrawing = fingerDrawing
                                v.pinchToZoomEnabled = pinchToZoom
                                v.pressureCurve = pressureCurve
                                v.pressureCurveEnabled = pressureCurveEnabled
                                v.velocityCurve = velocityCurve
                                v.velocityCurveEnabled = velocityCurveEnabled
                                v.tiltCurve = tiltCurve
                                v.tiltCurveEnabled = tiltCurveEnabled
                                v.holdForShapes = holdForShapes
                                v.holdErases = holds.erases
                                v.holdMillis = holds.millis
                                v.straightHighlighter = straightHighlighter
                                v.alpha = if (state.translucent) 0.84f else 1f
                                if (!v.hasPendingEdits) {
                                    v.strokes = state.page.strokes
                                    v.texts = state.page.texts
                                    v.images = state.page.images
                                    v.blocks = state.page.blocks
                                }
                            },
                        )
                    }
                }

                // Bottom-right corner resize handle.
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .size(28.dp)
                        .testTag(FloatingScratchpadTags.RESIZE)
                        .semantics { contentDescription = "拖动调整草稿纸大小" }
                        .pointerInput(containerW, containerH) {
                            detectDragGestures { change, dragAmount ->
                                change.consume()
                                with(density) {
                                    state.applyBounds(
                                        resizeScratchpadBounds(
                                            state.bounds,
                                            dragAmount.x.toDp().value,
                                            dragAmount.y.toDp().value,
                                            containerW,
                                            containerH,
                                        ),
                                    )
                                }
                            }
                        },
                    contentAlignment = Alignment.BottomEnd,
                ) {
                    InkSymbol(
                        InkIcon.ResizeCorner,
                        Modifier.padding(4.dp).size(13.dp),
                        FolioColors.ChromeMuted.copy(alpha = 0.72f),
                    )
                }
            }
        }
    }
}

/**
 * Tiny unobtrusive corner restore badge shown during true immersive fullscreen mode (#13).
 * Keeps >95% of the screen pure paper while offering instant 1-tap restore (alongside system Back).
 */
@Composable
internal fun ImmersiveFullscreenExitBadge(
    visible: Boolean,
    onExit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn() + scaleIn(initialScale = 0.9f),
        exit = fadeOut() + scaleOut(targetScale = 0.9f),
        modifier = modifier.zIndex(35f),
    ) {
        Surface(
            modifier = Modifier
                .padding(10.dp)
                .testTag("immersive-exit-fullscreen")
                .clickable(role = Role.Button, onClick = onExit)
                .semantics { contentDescription = "退出全屏" },
            shape = RoundedCornerShape(999.dp),
            color = FolioColors.Surface.copy(alpha = 0.56f),
            border = BorderStroke(0.75.dp, ChromeLine.copy(alpha = 0.55f)),
            shadowElevation = 2.dp,
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                InkSymbol(InkIcon.Collapse, Modifier.size(14.dp), ChromeInk.copy(alpha = 0.78f))
                Text("退出全屏", fontSize = 10.5.sp, color = ChromeInk.copy(alpha = 0.78f), maxLines = 1)
            }
        }
    }
}
