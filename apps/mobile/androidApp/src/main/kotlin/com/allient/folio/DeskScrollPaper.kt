package com.allient.folio

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp

internal data class DeskReading(
    val portraitAspect: Float, val fit: String, val scroll: Boolean, val freePan: Boolean,
    val swipe: Boolean, val horizontalSwipe: Boolean, val pinch: Boolean, val mode: CanvasMode,
    val ruler: Boolean, val seamless: Boolean, val showMap: Boolean,
)

internal fun notebookFit(fit: String, paired: Boolean) =
    if (paired && fit == PageFit.USUAL) PageFit.SCREEN else fit

internal fun documentFit(fit: String, width: Int, height: Int, aspect: Float) =
    PageFit.pageWidth(fit, width, height, aspect, 0).let {
        if (it > 0 && width > 0) (it.toFloat() / width).coerceIn(.25f, 1f) else 1f
    }

/** Reuse the writing surface's list, pinch preview and pen arbitration, with a separate document anchor. */
@Composable
internal fun DeskScrollPaper(
    note: Notebook, editor: DeskPage, desk: StudyDesk, reading: DeskReading, size: IntSize,
    aspect: Float, fingerDrawing: Boolean, saved: TabPageHistory.Scroll?, coach: InkCoachState?,
    shortcuts: TapShortcuts? = null,
    paper: @Composable (NotebookPage, Modifier, (InkCanvasView) -> Unit) -> Unit,
) {
    val first = remember { note.pages.indexOfFirst { it.id == saved?.firstId } }
    val list = rememberLazyListState(if (first >= 0) first else editor.index.coerceAtLeast(0),
        if (first >= 0) saved?.offset ?: 0 else 0)
    val preview = remember { DocumentPreview() }
    val pen = remember { DocumentPenState() }
    val ruler = remember { DocumentRulerState() }
    val anchor = remember(list) { PinchListAnchor(list) }
    val width = size.width.coerceAtLeast(1)
    var zoom by remember { mutableFloatStateOf(saved?.zoom ?: 1f) }
    var pan by remember { mutableFloatStateOf(saved?.panX ?: 0f) }
    val fit = documentFit(reading.fit, width, size.height, aspect)
    val density = LocalDensity.current
    val grip = with(density) { 48.dp.toPx() }
    fun bound(x: Float, scale: Float) = when {
        reading.freePan -> paperOffset(x, width.toFloat(), width * scale, grip)
        scale <= 1f -> width * (1f - scale) / 2f
        else -> x.coerceIn(width * (1f - scale), 0f)
    }
    fun reset(value: Float) {
        zoom = value
        pan = width * (1f - value) / 2f
        list.requestScrollToItem(editor.index.coerceAtLeast(0))
    }
    var lastWidth by remember { mutableIntStateOf(saved?.width ?: 0) }
    LaunchedEffect(size.width, reading.freePan) {
        if (size.width > 0) {
            pan = bound(if (lastWidth > 0) pan * width / lastWidth else pan, zoom)
            lastWidth = width
        }
    }
    FollowPageFit(fit, { zoom }, ::reset)
    SideEffect {
        editor.zoom = zoom
        editor.viewportHeight = size.height
        if (reading.showMap) editor.view?.let { editor.center = androidx.compose.ui.geometry.Offset(it.viewportCenterX, it.viewportCenterY) }
        editor.scrollPosition = { list.tabScroll(note, zoom, pan, width, fit) }
        editor.resetScroll = { reset(fit) }
        editor.scrollTo = { list.requestScrollToItem(it) }
    }
    DisposableEffect(editor) {
        onDispose {
            editor.scrollPosition = null
            editor.resetScroll = null
            editor.scrollTo = null
        }
    }
    val current by rememberUpdatedState(editor)
    LaunchedEffect(list, note.pages.size) {
        snapshotFlow {
            val layout = list.layoutInfo
            if (preview.zoom > 0f) null else layout.visibleItemsInfo.maxByOrNull {
                minOf(it.offset + it.size, layout.viewportEndOffset) - maxOf(it.offset, layout.viewportStartOffset)
            }?.key as? String
        }.collect { id ->
            val paneMatches = current.paneId?.let { desk.paneById(it)?.noteId == note.id } ?: (desk.id == note.id)
            if (id != null && paneMatches && current.pageId != id && current.view?.writing != true)
                current.focusPage(desk, id)
        }
    }
    LaunchedEffect(editor.pageId) {
        if (list.layoutInfo.visibleItemsInfo.none { it.key == editor.pageId } && editor.index >= 0)
            list.requestScrollToItem(editor.index)
    }
    val writing = reading.mode == CanvasMode.Write
    val swipe = reading.swipe && !fingerDrawing &&
        reading.mode !in listOf(CanvasMode.FreeZoom, CanvasMode.ZoomWindow, CanvasMode.Cover)
    val base = (width * aspect).toInt().coerceAtLeast(1).toFloat()
    LazyColumn(state = list, userScrollEnabled = false, modifier = Modifier.fillMaxSize()
        .tapShortcuts(shortcuts, editor.paneId ?: MAIN_PANE_ID) {
            pen.blocksNavigation(android.os.SystemClock.uptimeMillis())
        }
        .documentRuler(ruler, reading.ruler, { zoom }, pen::blocks)
        .documentGestures(list, preview, pen, oneFinger = swipe, slide = true, pinch = reading.pinch,
            writing = writing, zoomRange = .25f..5f, zoom = { zoom }, left = { bound(pan, zoom) },
            bound = ::bound, held = { ruler.held }, commit = { scale, x ->
                zoom = scale
                pan = x
                coach?.bumpViewport()
            })) {
        itemsIndexed(note.pages, key = { _, page -> page.id }) { index, page ->
            val height = base * page.heightScale
            paper(page, Modifier.sheetSlot(preview, height, zoom).fillMaxWidth()
                .height(with(density) { (height * zoom).toDp() })) { view ->
                view.penState = if (reading.mode !in listOf(CanvasMode.FreeZoom, CanvasMode.ZoomWindow, CanvasMode.Cover)) pen else null
                view.documentRuler = ruler
                view.documentPreview = preview
                view.pageSeam.visible = !reading.seamless && index < note.pages.lastIndex
                view.applyDocumentViewport(zoom, bound(pan, zoom))
                view.singleFingerVerticalSwipe = swipe
                view.twoFingerVerticalScroll = true
                view.onVerticalFingerScroll = { list.dispatchRawDelta(it) }
                view.onZoomChanged = { value ->
                    val shift = view.takeDocumentShift()
                    zoom = value
                    pan = view.documentPanX
                    if (shift != 0f) anchor.shift(index, shift)
                }
            }
        }
    }
}
