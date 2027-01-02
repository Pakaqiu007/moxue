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
    data class Entry(
        val page: NotebookPage,
        val undo: List<NotebookPage>,
        val redo: List<NotebookPage>,
        val viewport: Viewport?,
        val scroll: Scroll?,
    )

    fun save(
        noteId: String,
        page: NotebookPage,
        undo: List<NotebookPage>,
        redo: List<NotebookPage>,
        view: InkCanvasView?,
        scroll: Scroll? = null,
    ) {
        val viewport = view?.manualViewport()
        recent.remove(noteId)
        recent[noteId] = Entry(page, undo.toList(), redo.toList(), viewport, scroll)
        if (recent.size > 4) recent.remove(recent.keys.first())
    }

    // A sync, import or page change while away invalidates both stacks.
    fun read(noteId: String, page: NotebookPage) = recent[noteId]?.takeIf { it.page == page }
}

private fun InkCanvasView.manualViewport(): TabPageHistory.Viewport? {
    if (documentZoom || width <= 0 || height <= 0) return null
    val fit = if (pageWidthPx > 0) (pageWidthPx.toFloat() / width).coerceIn(.05f, 1f) else 1f
    if (!infiniteCanvas && kotlin.math.abs(zoom - fit) < .001f) return null
    return TabPageHistory.Viewport(viewportCenterX, viewportCenterY, zoom)
}

internal fun LazyListState.tabScroll(note: Notebook, zoom: Float, panX: Float, width: Int, fit: Float): TabPageHistory.Scroll {
    val fitted = kotlin.math.abs(zoom - fit) < .001f && kotlin.math.abs(panX - width * (1f - zoom) / 2f) < 1f
    return TabPageHistory.Scroll(
        note.pages.getOrNull(firstVisibleItemIndex)?.id,
        firstVisibleItemScrollOffset,
        if (fitted) 1f else zoom,
        if (fitted) 0f else panX,
        width,
    )
}

internal sealed interface TabRequest {
    data class Drop(val id: String, val side: TabSide, val other: String?, val otherSide: TabSide) : TabRequest
    data class DropTarget(val id: String, val target: MultiPaneDropTarget) : TabRequest
    data class Promote(val id: String) : TabRequest
    data class SwitchActivePane(val id: String) : TabRequest
    data class ClosePane(val paneId: String) : TabRequest
    data object AddPane : TabRequest
    data object Swap : TabRequest
    data object Exit : TabRequest
}

internal data class TabPreview(val tab: DocumentTab, val at: Offset, val dropLayout: MultiPaneDropLayout)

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

/** Coordinates tab clicks, multi-pane drops, active-pane switching, and history snapshots. */
internal class TabSplitActions(
    val state: TabSplitState,
    val history: TabPageHistory,
    private val tabs: List<DocumentTab>,
    private val selecting: Boolean,
    private val flushMain: () -> Unit,
    private val rememberMain: () -> Unit,
    private val navigate: (String) -> Unit,
    private val mainCanvas: () -> InkCanvasView?,
) {
    private val desk get() = state.desk

    fun flush() {
        flushMain()
        desk.flushAllExtra()
    }

    fun navigateMain(id: String) {
        desk.paneShowing(state.main, id)?.let { desk.activatePane(it); return }
        flushMain()
        rememberMain()
        navigate(id)
    }

    fun beforeSelect(opening: Boolean) {
        flush()
        if (desk.docked != opening && state.panel.mode == 0) {
            mainCanvas()?.let { view ->
                view.manualViewport()?.let { viewport -> view.doOnNextLayout { viewport.restore(view) } }
            }
        }
        desk.extraPanes.forEach { pane ->
            val editor = pane.editor ?: return@forEach
            editor.latest()?.let {
                history.save(editor.noteId, it, editor.undo, editor.redo, editor.view, editor.scrollPosition?.invoke())
            }
        }
    }

    /**
     * Top tab bar click:
     * - In single-pane mode: switches the main notebook as before.
     * - In multi-pane mode: directly switches whichever pane is currently ACTIVE (main or any extra
     *   pane) to [id], focusing an existing pane when the target is already open.
     */
    fun switchTab(id: String) {
        flush()
        desk.paneShowing(state.main, id)?.let { desk.activatePane(it); return }
        if (!desk.isMultiPane) {
            if (id == state.main) return
            rememberMain()
            desk.activatePane(MAIN_PANE_ID)
            navigate(id)
            return
        }
        if (desk.activePaneId == MAIN_PANE_ID) {
            if (id == state.main) return
            rememberMain()
            navigate(id)
            return
        }
        // Active pane is an extra pane: switch ONLY that active extra pane seamlessly.
        state.request = TabRequest.SwitchActivePane(id)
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
            if (request !is TabRequest.Promote && request !is TabRequest.SwitchActivePane &&
                (state.panel.capture != null || state.panel.scan != null || selecting)
            ) {
                warn("请先完成或取消当前选区")
                return@LaunchedEffect
            }
            fun find(id: String) = repo.notebooks.firstOrNull { it.id == id && it.deletedAt == 0L && it.pages.isNotEmpty() }
            when (request) {
                is TabRequest.SwitchActivePane -> {
                    val activePane = desk.activeExtraPane ?: return@LaunchedEffect
                    if (activePane.noteId == request.id) return@LaunchedEffect
                    val targetNote = find(request.id)
                    if (targetNote == null) {
                        warn("笔记已关闭或不可用，请重新选择")
                        return@LaunchedEffect
                    }
                    activePane.editor?.let { ed ->
                        ed.latest()?.let { history.save(ed.noteId, it, ed.undo, ed.redo, ed.view, ed.scrollPosition?.invoke()) }
                    }
                    desk.replaceExtraPane(activePane.paneId, targetNote)
                }
                is TabRequest.Promote -> if (desk.id == request.id && find(request.id) != null) {
                    select(null)
                    navigate(request.id)
                }
                TabRequest.AddPane -> {
                    if (!desk.canAddPane()) {
                        warn("当前屏幕宽度最多支持 ${desk.maxPanesAllowed()} 栏分屏")
                        return@LaunchedEffect
                    }
                    desk.pickerMode = SplitPickerMode.AddPane
                    desk.pickerInsertIndex = desk.paneOrder.size
                    desk.picker = true
                }
                is TabRequest.ClosePane -> {
                    val promoted = desk.closePane(request.paneId)
                    if (promoted != null && find(promoted) != null) {
                        navigateMain(promoted)
                    }
                }
                TabRequest.Exit -> if (desk.isMultiPane) select(null)
                TabRequest.Swap -> if (desk.isMultiPane) {
                    desk.swapOrRotatePanes()
                }
                is TabRequest.DropTarget -> {
                    val note = find(request.id)
                    if (note == null) {
                        warn("笔记已关闭或不可用，请重新选择")
                        return@LaunchedEffect
                    }
                    val existing = desk.paneShowing(state.main, note.id)
                    if (existing != null) {
                        if (request.target is MultiPaneDropTarget.InsertAt && !desk.isMultiPane) {
                            val other = tabs.firstNotNullOfOrNull { if (it.id != state.main) find(it.id) else null }
                            if (other == null) {
                                desk.pickerMode = SplitPickerMode.AddPane
                                desk.pickerInsertIndex = if (request.target.insertIndex == 0) 1 else 0
                                desk.picker = true
                            } else {
                                beforeSelect(true)
                                desk.addExtraPane(other, if (request.target.insertIndex == 0) 1 else 0)
                                desk.activatePane(MAIN_PANE_ID)
                            }
                        } else desk.activatePane(existing)
                        return@LaunchedEffect
                    }
                    when (val target = request.target) {
                        is MultiPaneDropTarget.InsertAt -> {
                            if (!desk.canAddPane()) {
                                warn("当前屏幕宽度最多支持 ${desk.maxPanesAllowed()} 栏分屏")
                                return@LaunchedEffect
                            }
                            beforeSelect(true)
                            desk.addExtraPane(note, insertIndex = target.insertIndex)
                        }
                        is MultiPaneDropTarget.ReplacePane -> {
                            if (target.paneId == MAIN_PANE_ID) {
                                desk.activatePane(MAIN_PANE_ID)
                                if (note.id != state.main) navigateMain(note.id)
                            } else {
                                beforeSelect(true)
                                desk.replaceExtraPane(target.paneId, note)
                            }
                        }
                    }
                }
                is TabRequest.Drop -> {
                    val other = desk.id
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
