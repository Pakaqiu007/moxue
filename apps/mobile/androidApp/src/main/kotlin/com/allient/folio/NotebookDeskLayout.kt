package com.allient.folio

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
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

/** Normal notebooks occupy separate slots. Keep both slots in composition across swaps and docking. */
@Composable
internal fun NotebookDeskLayout(
    panel: StudyPanel, splitWidth: androidx.compose.ui.unit.Dp, railAtEnd: Boolean,
    header: @Composable ColumnScope.() -> Unit, rail: @Composable () -> Unit,
    main: @Composable () -> Unit, study: @Composable () -> Unit,
) {
    val desk = panel.desk
    val paired = panel.paired
    val shared = desk.id != null
    val sizes = remember { DividerSpace() }
    Layout(modifier = Modifier.fillMaxSize(), content = {
        Column(content = header)
        Box { if (paired) rail() }
        Box(Modifier.paperPane(paired, !desk.sideActive, "main")) { main() }
        Box(Modifier.paperPane(paired, desk.sideActive, "side")) { study() }
        Box {
            if (paired && panel.capture == null) NotebookDivider(panel, sizes)
        }
    }) { children, constraints ->
        val w = constraints.maxWidth
        val h = constraints.maxHeight
        val inset = if (paired) 0 else splitWidth.roundToPx().coerceIn(0, w)
        val headerWidth = if (shared) w else w - inset
        val bar = children[0].measure(Constraints(headerWidth, headerWidth, 0, h))
        val bodyHeight = h - bar.height
        val tools = children[1].measure(Constraints(0, w, 0, bodyHeight))
        val gap = if (paired) 20.dp.roundToPx().coerceAtMost(w - tools.width) else 0
        val span = w - tools.width - gap
        sizes.span = span
        val sideWidth = if (paired) (span * desk.sideShare).roundToInt() else inset
        val mainWidth = span - sideWidth
        sizes.edge = sideWidth + gap + if (railAtEnd != desk.left) tools.width else 0
        val left = if (railAtEnd) 0 else tools.width
        val paper = children[2].measure(Constraints.fixed(mainWidth, bodyHeight))
        // The standalone classroom may still use the whole window. A shared bar always stays clear.
        val studyTop = if (shared) bar.height else 0
        val secondary = children[3].measure(Constraints.fixed(if (paired) sideWidth else w, h - studyTop))
        val grip = children[4].measure(Constraints.fixed(gap, bodyHeight))
        layout(w, h) {
            bar.placeRelative(if (!shared && desk.left) inset else 0, 0)
            tools.placeRelative(if (railAtEnd) w - tools.width else 0, bar.height)
            paper.placeRelative(left + if (desk.left) sideWidth + gap else 0, bar.height)
            secondary.placeRelative(if (!paired) 0 else if (desk.left) left else left + mainWidth + gap, studyTop)
            grip.placeRelative(left + if (desk.left) sideWidth else mainWidth, bar.height)
        }
    }
}

internal val StudyPanel.paired get() = desk.docked && mode == 0 && !desk.rainActive

private fun Modifier.paperPane(paired: Boolean, active: Boolean, name: String): Modifier {
    if (!paired) return this
    val pane = clipToBounds().background(Color(PAGE_DESK_COLOR)).testTag("notebook-pane-$name")
    return if (active) pane.border(1.dp, FolioColors.Sage) else pane
}

private class DividerSpace {
    var span = 0
    var edge = 0
}

@Composable
private fun NotebookDivider(panel: StudyPanel, sizes: DividerSpace) {
    val desk = panel.desk
    val left = desk.left != (androidx.compose.ui.platform.LocalLayoutDirection.current == LayoutDirection.Rtl)
    val density = androidx.compose.ui.platform.LocalDensity.current
    var shift by remember(left, desk.sideShare) { mutableFloatStateOf(0f) }
    Box(Modifier.fillMaxSize().testTag("notebook-split-divider").onGloballyPositioned {
        // Tab drag targets and the stacked classroom use a distance from the outer window edge.
        panel.width = with(density) { sizes.edge.toDp() }
    }.pointerInput(left, desk.sideShare) {
        val sign = if (left) 1 else -1
        var share = desk.sideShare
        detectDragGestures(
            onDragStart = { share = desk.sideShare },
            onDragEnd = { desk.sideShare = share; shift = 0f },
            onDragCancel = { shift = 0f },
        ) { change, delta ->
            change.consume()
            val span = sizes.span.coerceAtLeast(1)
            val min = minOf(.4f, 180.dp.toPx() / span)
            share = (share + sign * delta.x / span).coerceIn(min, 1f - min)
            shift = sign * (share - desk.sideShare) * span
        }
    }.background(Color(PAGE_DESK_COLOR)), contentAlignment = Alignment.Center) {
        Box(Modifier.graphicsLayer { translationX = shift }.fillMaxHeight(), contentAlignment = Alignment.Center) {
            Box(Modifier.fillMaxHeight().width(1.dp).background(ChromeLine))
            Box(Modifier.size(5.dp, 58.dp).background(FolioColors.Sage, RoundedCornerShape(4.dp)))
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
    canvas: InkCanvasView?, zoom: Float, viewportCenterX: Float, viewportCenterY: Float,
    modifier: Modifier, activate: () -> Unit,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(8.dp), color = FolioColors.SurfaceRaised,
        border = androidx.compose.foundation.BorderStroke(1.dp, ChromeLine), shadowElevation = 2.dp,
    ) {
        Canvas(Modifier.size(112.dp, 76.dp).padding(8.dp).pointerInput(canvas, zoom) {
            detectDragGestures(onDrag = { change, _ ->
                change.consume()
                val pageX = (change.position.x / size.width).coerceIn(0f, 1f)
                val pageY = (change.position.y / size.height).coerceIn(0f, 1f)
                canvas?.panToFraction(pageX, pageY)
            }, onDragStart = { position ->
                activate()
                canvas?.panToFraction((position.x / size.width).coerceIn(0f, 1f), (position.y / size.height).coerceIn(0f, 1f))
            })
        }) {
            drawRect(ChromeLine, style = Stroke(1.dp.toPx()))
            val viewWidth = (1f / zoom).coerceIn(.08f, 1f)
            val viewHeight = viewWidth
            val left = (viewportCenterX - viewWidth / 2f).coerceIn(0f, 1f - viewWidth)
            val top = (viewportCenterY - viewHeight / 2f).coerceIn(0f, 1f - viewHeight)
            drawRect(FolioColors.Selection.copy(alpha = .4f), topLeft = Offset(left * size.width, top * size.height),
                size = androidx.compose.ui.geometry.Size(viewWidth * size.width, viewHeight * size.height))
            drawRect(FolioColors.Selection, topLeft = Offset(left * size.width, top * size.height),
                size = androidx.compose.ui.geometry.Size(viewWidth * size.width, viewHeight * size.height), style = Stroke(2.dp.toPx()))
        }
    }
}
