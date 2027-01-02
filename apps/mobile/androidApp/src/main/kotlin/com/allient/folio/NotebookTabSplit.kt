package com.allient.folio

import android.widget.Toast
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.core.view.doOnLayout
import androidx.core.view.doOnNextLayout

/** A bounded, editor-local cache for tabs that leave the screen. Never hold an Android view or a bitmap. */
internal class TabPageHistory {
    private val recent = linkedMapOf<String, Entry>()

    data class Scroll(val firstId: String?, val offset: Int, val zoom: Float, val panX: Float, val width: Int = 0)
    data class Viewport(val x: Float, val y: Float, val zoom: Float) {
        fun restore(view: InkCanvasView) = view.doOnLayout {
            if (!view.writing) view.jumpTo(x, y, zoom)
        }
    }
    data class Entry(val page: NotebookPage, val undo: List<NotebookPage>, val redo: List<NotebookPage>,
                     val viewport: Viewport?, val scroll: Scroll?)

    fun save(noteId: String, page: NotebookPage, undo: List<NotebookPage>, redo: List<NotebookPage>,
             view: InkCanvasView?, scroll: Scroll? = null) {
        val viewport = view?.manualViewport()
        recent.remove(noteId)
        recent[noteId] = Entry(page, undo.toList(), redo.toList(), viewport, scroll)
        if (recent.size > 4) recent.remove(recent.keys.first())
    }

    // A sync, import or page change while away invalidates both stacks.
    fun read(noteId: String, page: NotebookPage) = recent[noteId]?.takeIf { it.page == page }
}

// A tab at its default zoom should fit its NEW pane. Replaying the old fit as a user
// zoom would also mark a freely pannable page as manually positioned.
private fun InkCanvasView.manualViewport(): TabPageHistory.Viewport? {
    if (documentZoom || width <= 0 || height <= 0) return null
    val fit = if (pageWidthPx > 0) (pageWidthPx.toFloat() / width).coerceIn(.05f, 1f) else 1f
    if (!infiniteCanvas && kotlin.math.abs(zoom - fit) < .001f) return null
    return TabPageHistory.Viewport(viewportCenterX, viewportCenterY, zoom)
}

internal fun LazyListState.tabScroll(note: Notebook, zoom: Float, panX: Float, width: Int, fit: Float): TabPageHistory.Scroll {
    val fitted = kotlin.math.abs(zoom - fit) < .001f && kotlin.math.abs(panX - width * (1f - zoom) / 2f) < 1f
    return TabPageHistory.Scroll(note.pages.getOrNull(firstVisibleItemIndex)?.id, firstVisibleItemScrollOffset,
        if (fitted) 1f else zoom, if (fitted) 0f else panX, width)
}

internal sealed interface TabRequest {
    data class Drop(val id: String, val side: TabSide, val other: String?, val otherSide: TabSide) : TabRequest
    data class Promote(val id: String) : TabRequest
    data object Swap : TabRequest
    data object Exit : TabRequest
}

internal data class TabPreview(val tab: DocumentTab, val at: Offset, val targets: TabTargets)

internal class TabSplitState(val panel: StudyPanel, val main: String, val rtl: Boolean) {
    val desk get() = panel.desk
    val otherSide get() = if (desk.left != rtl) TabSide.Left else TabSide.Right
    var root: LayoutCoordinates? = null
    var paper: LayoutCoordinates? = null
    var preview by mutableStateOf<TabPreview?>(null)
    var request by mutableStateOf<TabRequest?>(null)
    var pickerSide: TabSide? = null

    fun dock(side: TabSide) {
        desk.left = (side == TabSide.Left) != rtl
        desk.floating = false
    }
}

/** Run at the same selection point as the existing picker so replacing a lesson also cleans up its room. */
internal class TabSplitActions(
    val state: TabSplitState, val history: TabPageHistory,
    private val tabs: List<DocumentTab>,
    private val selecting: Boolean, private val flushMain: () -> Unit,
    private val rememberMain: () -> Unit, private val navigate: (String) -> Unit,
    private val mainCanvas: () -> InkCanvasView?,
) {
    private val desk get() = state.desk

    fun flush() {
        flushMain()
        desk.secondary?.view?.flushInput()
    }

    fun beforeSelect(opening: Boolean) {
        flush()
        if (desk.docked != opening && state.panel.mode == 0) {
            // When the main paper is resized, keep the user's zoom around the same document point.
            mainCanvas()?.let { view ->
                view.manualViewport()?.let { viewport -> view.doOnNextLayout { viewport.restore(view) } }
            }
        }
        val editor = desk.secondary ?: return
        editor.latest()?.let { history.save(editor.noteId, it, editor.undo, editor.redo, editor.view, editor.scrollPosition?.invoke()) }
    }

    fun switchTab(id: String) {
        flush()
        rememberMain()
        if (id == desk.id) {
            state.request = TabRequest.Promote(id)
            return
        }
        desk.sideActive = false
        navigate(id)
    }

    fun applyPickerChoice() {
        state.pickerSide?.let { side ->
            state.dock(side)
            desk.sideActive = false
            state.pickerSide = null
        }
    }

    @Composable
    fun Handle(repo: NotebookViewModel, select: (Notebook?) -> Unit) {
        val context = androidx.compose.ui.platform.LocalContext.current
        val request = state.request
        LaunchedEffect(state, request) {
            if (request == null) return@LaunchedEffect
            state.request = null
            fun warn(text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
            if (request !is TabRequest.Promote && (state.panel.capture != null || state.panel.scan != null || selecting)) {
                warn("请先完成或取消当前选区")
                return@LaunchedEffect
            }
            val other = desk.id
            fun find(id: String) = repo.notebooks.firstOrNull { it.id == id && it.deletedAt == 0L && it.pages.isNotEmpty() }
            when (request) {
                is TabRequest.Promote -> if (other == request.id && find(request.id) != null) {
                    // Disconnect a lesson and detach its page before its tab becomes the main notebook.
                    select(null)
                    navigate(request.id)
                }
                TabRequest.Exit -> if (other != null) select(null)
                TabRequest.Swap -> if (other != null) {
                    flush()
                    state.dock(state.otherSide.opposite)
                }
                is TabRequest.Drop -> {
                    if (other != request.other || state.otherSide != request.otherSide) return@LaunchedEffect
                    val placement = planTabPlacement(state.main, other, state.otherSide, request.id, request.side, tabs) { find(it) != null }
                    if (placement == null) {
                        warn("笔记已关闭或不可用，请重新选择")
                        return@LaunchedEffect
                    }
                    when (placement) {
                        is TabPlacement.Pick -> {
                            state.pickerSide = placement.side
                            desk.picker = true
                        }
                        is TabPlacement.Navigate -> {
                            switchTab(placement.id)
                            desk.floating = false
                        }
                        is TabPlacement.Reposition -> {
                            if (desk.docked && state.otherSide == placement.side) return@LaunchedEffect
                            flush()
                            state.dock(placement.side)
                            desk.sideActive = placement.focusSide
                        }
                        is TabPlacement.Open -> {
                            val note = find(placement.id) ?: return@LaunchedEffect
                            select(note)
                            state.dock(placement.side)
                            desk.sideActive = placement.focusSide
                        }
                    }
                }
            }
        }
    }
}
