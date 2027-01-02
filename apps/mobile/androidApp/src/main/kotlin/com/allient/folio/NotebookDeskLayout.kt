package com.allient.folio

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.zIndex
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

internal object SplitSeamMetrics {
    /** Visual hairline width between paired panes — eliminates the bulky grey trough. */
    val visualLineWidth = 1.dp
    /** Comfortable invisible drag hit zone centered right over the hairline. */
    val touchHitWidth = 18.dp
    /** Quiet resting grabber pill — whisper-light until touched. */
    val restPillWidth = 3.dp
    val restPillHeight = 32.dp
    /** Softly emphasized grabber pill while actively dragging. */
    val dragPillWidth = 3.5.dp
    val dragPillHeight = 40.dp
    /** Subtle top-only active pane accent strip (no boxy border along the center seam). */
    val activeTopBarHeight = 2.dp
}

/**
 * Unified multi-pane workspace layout supporting single-pane, dual-pane, 3-pane, and up to 4-pane
 * docked split views alongside AI Classroom / Rain Classroom / floating modes.
 *
 * Every adjacent seam reuses V19's minimal 1dp hairline + 18dp invisible drag hit zone + quiet
 * light-grey pill handle.
 */
@Composable
internal fun NotebookDeskLayout(
    panel: StudyPanel,
    splitWidth: androidx.compose.ui.unit.Dp,
    railAtEnd: Boolean,
    header: @Composable ColumnScope.() -> Unit,
    rail: @Composable () -> Unit,
    main: @Composable () -> Unit,
    extraPane: @Composable (DeskPane) -> Unit,
    study: @Composable () -> Unit,
) {
    val desk = panel.desk
    val paired = panel.paired
    val shared = desk.isMultiPane
    val order = desk.paneOrder.toList()
    val seamCount = if (paired) (order.size - 1).coerceAtLeast(0) else 0
    val sizes = remember { MultiSeamSpace() }
    val density = androidx.compose.ui.platform.LocalDensity.current

    Layout(
        modifier = Modifier.fillMaxSize(),
        content = {
            // Child 0: Header (tabs + pen bar)
            Column(content = header)
            // Child 1: Side rail (shown here when paired)
            Box { if (paired) rail() }
            // Child 2: Study overlay (picker dialog, Rain Classroom, AI Classroom, floating pane)
            Box { study() }
            // Children 3 .. 3 + paneCount - 1: Every pane in display order (MAIN_PANE_ID + extra panes)
            if (paired) {
                order.forEachIndexed { idx, paneId ->
                    val active = paneId == desk.activePaneId
                    val tagName = if (paneId == MAIN_PANE_ID) "main" else "side-$idx"
                    key(paneId) {
                        Box(Modifier.paperPane(paired = true, active = active, name = tagName)) {
                            if (paneId == MAIN_PANE_ID) {
                                main()
                            } else {
                                val pane = desk.paneById(paneId)
                                if (pane != null) extraPane(pane)
                            }
                        }
                    }
                }
                // Next seamCount children: 1dp minimal hairline dividers
                for (i in 0 until seamCount) {
                    key("seam-line-$i") {
                        Box(
                            Modifier
                                .fillMaxSize()
                                .testTag(if (i == 0) "notebook-split-divider" else "notebook-split-divider-$i")
                                .onGloballyPositioned {
                                    if (i == 0 && order.size == 2) {
                                        panel.width = with(density) { sizes.firstEdge.toDp() }
                                    }
                                }
                                .background(ChromeLine.copy(alpha = 0.85f)),
                        )
                    }
                }
                // Final seamCount children: 18dp invisible drag touch handles centered over each hairline
                for (i in 0 until seamCount) {
                    key("seam-handle-$i") {
                        Box(Modifier.zIndex(1f)) {
                            if (panel.capture == null) {
                                NotebookMultiSeamHandle(panel, i, sizes)
                            }
                        }
                    }
                }
            } else {
                // Single-pane / AI split / Rain / floating: render main pane directly.
                Box(Modifier.paperPane(paired = false, active = true, name = "main")) { main() }
            }
        },
    ) { children, constraints ->
        val w = constraints.maxWidth
        val h = constraints.maxHeight
        val inset = if (paired) 0 else splitWidth.roundToPx().coerceIn(0, w)
        val headerWidth = if (shared) w else w - inset
        val bar = children[0].measure(Constraints(headerWidth, headerWidth, 0, h))
        val bodyHeight = (h - bar.height).coerceAtLeast(0)
        val tools = children[1].measure(Constraints(0, w, 0, bodyHeight))
        val leftOffset = if (railAtEnd) 0 else tools.width
        val studyTop = if (shared) bar.height else 0

        if (!paired) {
            val mainWidth = (w - tools.width - inset).coerceAtLeast(0)
            val paper = children[3].measure(Constraints.fixed(mainWidth, bodyHeight))
            val studyPlaceable = children[2].measure(Constraints(0, w, 0, (h - studyTop).coerceAtLeast(0)))
            desk.availableWidthDp = with(density) { (w - tools.width).coerceAtLeast(0).toDp().value }
            desk.lastPaperLeftPx = leftOffset.toFloat()
            desk.lastPaperWidthPx = mainWidth.toFloat()
            desk.lastPaneBoundsX = listOf(leftOffset.toFloat() to (leftOffset + mainWidth).toFloat())

            layout(w, h) {
                bar.placeRelative(if (!shared && desk.left) inset else 0, 0)
                tools.placeRelative(if (railAtEnd) w - tools.width else 0, bar.height)
                paper.placeRelative(leftOffset + if (desk.left) inset else 0, bar.height)
                studyPlaceable.placeRelative(0, studyTop)
            }
        } else {
            val paneCount = order.size
            val gapPx = SplitSeamMetrics.visualLineWidth.roundToPx().coerceAtLeast(1)
            val totalGapPx = gapPx * seamCount
            val span = (w - tools.width - totalGapPx).coerceAtLeast(1)
            sizes.span = span
            desk.availableWidthDp = with(density) { (w - tools.width).coerceAtLeast(0).toDp().value }

            // Compute normalized integer pixel widths summing strictly to `span`.
            val rawWeights = order.map { (desk.paneWeights[it] ?: (1f / paneCount)).coerceAtLeast(0.05f) }
            val weightSum = rawWeights.sum().coerceAtLeast(0.01f)
            val paneWidths = IntArray(paneCount)
            // Round boundaries, not individual widths, so a third pane stays stationary.
            var prefix = 0f
            var assigned = 0
            for (i in 0 until paneCount) {
                prefix += rawWeights[i]
                val edge = if (i == paneCount - 1) span else (span * (prefix / weightSum)).roundToInt()
                paneWidths[i] = (edge - assigned).coerceAtLeast(1)
                assigned = edge
            }
            if (paneCount == 2) {
                val sideIdx = if (order[0] == MAIN_PANE_ID) 1 else 0
                sizes.firstEdge = paneWidths[sideIdx] + gapPx + if (railAtEnd != (sideIdx == 0)) tools.width else 0
            }

            val studyPlaceable = children[2].measure(Constraints(0, w, 0, (h - studyTop).coerceAtLeast(0)))
            val panePlaceables = List(paneCount) { i ->
                children[3 + i].measure(Constraints.fixed(paneWidths[i], bodyHeight))
            }
            val seamLineStart = 3 + paneCount
            val seamLinePlaceables = List(seamCount) { i ->
                children[seamLineStart + i].measure(Constraints.fixed(gapPx, bodyHeight))
            }
            val touchWidth = if (panel.capture == null) {
                SplitSeamMetrics.touchHitWidth.roundToPx().coerceAtMost((w - tools.width).coerceAtLeast(0))
            } else 0
            val seamHandleStart = seamLineStart + seamCount
            val seamHandlePlaceables = List(seamCount) { i ->
                children[seamHandleStart + i].measure(Constraints.fixed(touchWidth, bodyHeight))
            }

            // Record exact horizontal pane bounds in root coordinates for smooth multi-pane tab drag targets.
            val bounds = ArrayList<Pair<Float, Float>>(paneCount)
            var cursor = leftOffset
            for (i in 0 until paneCount) {
                bounds.add(cursor.toFloat() to (cursor + paneWidths[i]).toFloat())
                cursor += paneWidths[i] + if (i < seamCount) gapPx else 0
            }
            desk.lastPaperLeftPx = leftOffset.toFloat()
            desk.lastPaperWidthPx = (w - tools.width).coerceAtLeast(0).toFloat()
            desk.lastPaneBoundsX = bounds

            layout(w, h) {
                bar.placeRelative(0, 0)
                tools.placeRelative(if (railAtEnd) w - tools.width else 0, bar.height)
                var xCursor = leftOffset
                for (i in 0 until paneCount) {
                    panePlaceables[i].placeRelative(xCursor, bar.height)
                    xCursor += paneWidths[i]
                    if (i < seamCount) {
                        val seamX = xCursor
                        seamLinePlaceables[i].placeRelative(seamX, bar.height)
                        if (touchWidth > 0) {
                            val handleX = (seamX + (gapPx - touchWidth) / 2)
                                .coerceIn(leftOffset, (leftOffset + w - tools.width - touchWidth).coerceAtLeast(leftOffset))
                            seamHandlePlaceables[i].placeRelative(handleX, bar.height)
                        }
                        xCursor += gapPx
                    }
                }
                // Dialogs & overlays (StudyWorkspace picker returns empty Box when paired, keeping dialog active).
                studyPlaceable.placeRelative(0, studyTop)
            }
        }
    }
}

internal val StudyPanel.paired get() = desk.docked && mode == 0 && !desk.rainActive

private fun Modifier.paperPane(paired: Boolean, active: Boolean, name: String): Modifier {
    if (!paired) return this
    val pane = clipToBounds().background(Color(PAGE_DESK_COLOR)).testTag("notebook-pane-$name")
    if (!active) return pane
    return pane.drawWithContent {
        drawContent()
        drawRect(
            color = FolioColors.Sage.copy(alpha = 0.72f),
            topLeft = Offset.Zero,
            size = androidx.compose.ui.geometry.Size(size.width, SplitSeamMetrics.activeTopBarHeight.toPx()),
        )
    }
}

private class MultiSeamSpace {
    var span = 1
    var firstEdge = 0
}

@Composable
private fun NotebookMultiSeamHandle(panel: StudyPanel, boundaryIndex: Int, sizes: MultiSeamSpace) {
    val desk = panel.desk
    val rtl = androidx.compose.ui.platform.LocalLayoutDirection.current == LayoutDirection.Rtl
    val sign = if (rtl) -1f else 1f
    val order = desk.paneOrder.toList()
    var dragging by remember(boundaryIndex, order) { mutableStateOf(false) }
    Box(
        Modifier.fillMaxSize().pointerInput(boundaryIndex, rtl, order) {
            awaitEachGesture {
                val down = awaitFirstDown()
                down.consume()
                val before = desk.paneWeights.toMap()
                var released = false
                dragging = true
                try {
                    while (true) {
                        val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                        if (change.isConsumed || desk.paneOrder != order) break
                        // Both positions use the same current local transform. Apply only this
                        // event's movement so reversing at a clamped edge takes effect immediately.
                        val dx = change.position.x - change.previousPosition.x
                        change.consume()
                        if (dx != 0f) {
                            val span = sizes.span.coerceAtLeast(1)
                            desk.resizeSeam(boundaryIndex, sign * dx / span, minOf(0.35f, 180.dp.toPx() / span))
                        }
                        if (!change.pressed) {
                            released = true
                            break
                        }
                    }
                } finally {
                    if (!released && desk.paneOrder == order) desk.paneWeights.putAll(before)
                    dragging = false
                }
            }
        },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.fillMaxHeight(), contentAlignment = Alignment.Center) {
            if (dragging) {
                Box(Modifier.fillMaxHeight().width(1.5.dp).background(FolioColors.Sage.copy(alpha = 0.55f)))
            }
            Box(
                Modifier.size(
                    width = if (dragging) SplitSeamMetrics.dragPillWidth else SplitSeamMetrics.restPillWidth,
                    height = if (dragging) SplitSeamMetrics.dragPillHeight else SplitSeamMetrics.restPillHeight,
                ).background(
                    color = if (dragging) FolioColors.Sage.copy(alpha = 0.85f) else FolioColors.ChromeMuted.copy(alpha = 0.30f),
                    shape = RoundedCornerShape(999.dp),
                ),
            )
        }
    }
}

@Composable
internal fun PaperZoomReset(zoom: Float, modifier: Modifier, reset: () -> Unit) {
    val percent = (zoom * 100).toInt()
    val label = stringResource(R.string.editor_zoom_reset_description, percent)
    Surface(
        modifier = modifier.clickable(onClick = reset).semantics { contentDescription = label },
        shape = RoundedCornerShape(20.dp),
        color = FolioColors.SurfaceRaised,
        border = androidx.compose.foundation.BorderStroke(1.dp, ChromeLine),
        shadowElevation = 2.dp,
    ) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("$percent%", fontSize = 12.sp, color = ChromeInk, maxLines = 1)
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.editor_reset), fontSize = 12.sp, color = FolioColors.Sage, maxLines = 1)
        }
    }
}

@Composable
internal fun PaperMiniMap(
    canvas: InkCanvasView?,
    zoom: Float,
    viewportCenterX: Float,
    viewportCenterY: Float,
    modifier: Modifier,
    activate: () -> Unit,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(8.dp),
        color = FolioColors.SurfaceRaised,
        border = androidx.compose.foundation.BorderStroke(1.dp, ChromeLine),
        shadowElevation = 2.dp,
    ) {
        Canvas(
            Modifier.size(112.dp, 76.dp).padding(8.dp).pointerInput(canvas, zoom) {
                detectDragGestures(
                    onDrag = { change, _ ->
                        change.consume()
                        val pageX = (change.position.x / size.width).coerceIn(0f, 1f)
                        val pageY = (change.position.y / size.height).coerceIn(0f, 1f)
                        canvas?.panToFraction(pageX, pageY)
                    },
                    onDragStart = { position ->
                        activate()
                        canvas?.panToFraction((position.x / size.width).coerceIn(0f, 1f), (position.y / size.height).coerceIn(0f, 1f))
                    },
                )
            },
        ) {
            drawRect(ChromeLine, style = Stroke(1.dp.toPx()))
            val viewWidth = (1f / zoom).coerceIn(.08f, 1f)
            val viewHeight = viewWidth
            val left = (viewportCenterX - viewWidth / 2f).coerceIn(0f, 1f - viewWidth)
            val top = (viewportCenterY - viewHeight / 2f).coerceIn(0f, 1f - viewHeight)
            drawRect(
                FolioColors.Selection.copy(alpha = .4f),
                topLeft = Offset(left * size.width, top * size.height),
                size = androidx.compose.ui.geometry.Size(viewWidth * size.width, viewHeight * size.height),
            )
            drawRect(
                FolioColors.Selection,
                topLeft = Offset(left * size.width, top * size.height),
                size = androidx.compose.ui.geometry.Size(viewWidth * size.width, viewHeight * size.height),
                style = Stroke(2.dp.toPx()),
            )
        }
    }
}
