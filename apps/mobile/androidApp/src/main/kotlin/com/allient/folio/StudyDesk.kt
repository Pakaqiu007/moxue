package com.allient.folio

import android.graphics.Bitmap
import android.graphics.Canvas
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import kotlinx.coroutines.*
import java.io.File
import java.util.UUID
import kotlin.math.roundToInt

/** One extra pane in multi-pane split (supports 2, 3, or up to 4 side-by-side panes). */
internal class DeskPane(
    val paneId: String = "pane-${UUID.randomUUID()}",
    noteId: String,
    pageId: String? = null,
) {
    var noteId by mutableStateOf(noteId)
    var pageId by mutableStateOf(pageId)
    var editor by mutableStateOf<DeskPage?>(null)
}

internal enum class SplitPickerMode {
    OpenOrReplace,
    AddPane,
}

/** A secondary/extra page owns its data and selection, never a separate brush or key handler. */
internal class DeskPage(
    val noteId: String,
    val pageId: String,
    private val repo: NotebookViewModel,
    val paneId: String? = null,
    private val onMutated: () -> Unit = {},
) {
    var view by mutableStateOf<InkCanvasView?>(null)
    var zoom by mutableFloatStateOf(1f)
    var center by mutableStateOf(Offset(.5f, .5f))
    var viewportHeight = 0
    var scrollPosition: (() -> TabPageHistory.Scroll)? = null
    var resetScroll: (() -> Unit)? = null
    var scrollTo: ((Int) -> Unit)? = null
    fun resetZoom() {
        view?.flushInput()
        resetScroll?.invoke() ?: view?.resetViewport()
    }
    var selected by mutableStateOf(emptySet<String>())
    var objectId by mutableStateOf<String?>(null)
    val undo = mutableStateListOf<NotebookPage>()
    val redo = mutableStateListOf<NotebookPage>()
    val note get() = repo.notebooks.firstOrNull { it.id == noteId && it.deletedAt == 0L }
    val index get() = note?.pages?.indexOfFirst { it.id == pageId } ?: -1
    fun latest() = note?.pages?.firstOrNull { it.id == pageId }
    fun applyPage(change: (NotebookPage) -> NotebookPage) {
        val before = latest() ?: return
        val after = change(before)
        if (before == after) return
        if (undo.size >= 80) undo.removeAt(0)
        undo.add(before)
        redo.clear()
        repo.replacePage(noteId, after, false)
        onMutated()
    }
    fun step(back: Boolean) {
        view?.flushInput()
        val from = if (back) undo else redo
        val to = if (back) redo else undo
        val current = latest() ?: return
        if (from.isEmpty()) return
        to.add(current)
        selected = emptySet()
        view?.deselectObject()
        repo.replacePage(noteId, from.removeAt(from.lastIndex), false)
        onMutated()
    }
    fun turn(desk: StudyDesk, delta: Int) {
        val target = index + delta
        val next = note?.pages?.getOrNull(target) ?: return
        focusPage(desk, next.id)
        scrollTo?.invoke(target)
    }
    fun focusPage(desk: StudyDesk, id: String) {
        val ownerPane = paneId?.let { desk.paneById(it) } ?: desk.activeExtraPane ?: desk.extraPanes.firstOrNull()
        if (ownerPane != null) {
            if (ownerPane.noteId != noteId || ownerPane.pageId == id || note?.pages?.none { it.id == id } != false) return
            view?.flushInput()
            desk.follow = false
            ownerPane.pageId = id
            if (desk.activePaneId == ownerPane.paneId || desk.extraPanes.firstOrNull()?.paneId == ownerPane.paneId) {
                desk.pageId = id
            }
            repo.saveNotes(repo.notebooks.map { if (it.id == noteId) it.copy(lastViewedPageId = id) else it })
            return
        }
        if (desk.id != noteId || desk.pageId == id || note?.pages?.none { it.id == id } != false) return
        view?.flushInput()
        desk.follow = false
        desk.pageId = id
        repo.saveNotes(repo.notebooks.map { if (it.id == noteId) it.copy(lastViewedPageId = id) else it })
    }
}

internal class StudyDesk {
    var onSideMutated: (() -> Unit)? = null

    /** Ordered list of extra panes alongside MAIN_PANE_ID (0..3 extra panes -> 1..4 total panes). */
    val extraPanes = mutableStateListOf<DeskPane>()

    /** Left-to-right display order of all panes, always containing MAIN_PANE_ID. */
    val paneOrder = mutableStateListOf<String>(MAIN_PANE_ID)

    /** Normalized width weights (sum = 1f) keyed by paneId. */
    val paneWeights = mutableStateMapOf<String, Float>(MAIN_PANE_ID to 1f)

    /** Currently focused pane (MAIN_PANE_ID or an extra pane's paneId). */
    var activePaneId by mutableStateOf(MAIN_PANE_ID)

    /** Latest measured horizontal pixel bounds of each pane in root coordinates (for tab drag targets). */
    var lastPaneBoundsX: List<Pair<Float, Float>> = emptyList()
    var lastPaperLeftPx: Float = 0f
    var lastPaperWidthPx: Float = 0f
    var availableWidthDp: Float = 960f

    var picker by mutableStateOf(false)
    var pickerMode by mutableStateOf(SplitPickerMode.OpenOrReplace)
    var pickerInsertIndex by mutableStateOf<Int?>(null)

    var floating by mutableStateOf(false)
    var fraction by mutableFloatStateOf(.48f)
    var x by mutableStateOf(32.dp)
    var y by mutableStateOf(42.dp)
    var width by mutableStateOf(456.dp)
    var height by mutableStateOf(404.dp)
    var captureSide by mutableStateOf(false)
    var rain by mutableStateOf(false)
    var rainActive by mutableStateOf(false)
    var follow by mutableStateOf(true)

    // --- Legacy compatibility bridges (synced with multi-pane state) ---

    var secondary: DeskPage?
        get() = activeExtraPane?.editor ?: extraPanes.firstOrNull()?.editor
        set(value) {
            val owner = value?.paneId?.let(::paneById) ?: activeExtraPane ?: extraPanes.firstOrNull()
            if (owner != null) owner.editor = value
        }

    var sideActive: Boolean
        get() = activePaneId != MAIN_PANE_ID && extraPanes.any { it.paneId == activePaneId }
        set(value) {
            activePaneId = if (value) {
                if (activePaneId != MAIN_PANE_ID && extraPanes.any { it.paneId == activePaneId }) activePaneId
                else extraPanes.firstOrNull()?.paneId ?: MAIN_PANE_ID
            } else {
                MAIN_PANE_ID
            }
        }

    val target: DeskPage?
        get() = activeExtraPane?.editor?.takeIf { activePaneId != MAIN_PANE_ID }

    var id: String?
        get() = activeExtraPane?.noteId ?: extraPanes.firstOrNull()?.noteId
        set(value) {
            if (value == null) {
                closeAllExtraPanes()
            } else {
                val existing = activeExtraPane ?: extraPanes.firstOrNull()
                if (existing != null) existing.noteId = value
                else {
                    val pane = DeskPane(noteId = value)
                    extraPanes.add(pane)
                    paneOrder.add(pane.paneId)
                    rebalanceWeightsEvenly()
                    activePaneId = pane.paneId
                }
            }
        }

    var pageId: String?
        get() = activeExtraPane?.pageId ?: extraPanes.firstOrNull()?.pageId
        set(value) {
            val pane = activeExtraPane ?: extraPanes.firstOrNull()
            if (pane != null) pane.pageId = value
        }

    /** True when in 2-pane mode and the single extra pane sits on the start (left) side of main. */
    var left: Boolean
        get() = paneOrder.size >= 2 && paneOrder.firstOrNull() != MAIN_PANE_ID
        set(value) {
            if (paneOrder.size == 2) {
                val extraId = paneOrder.firstOrNull { it != MAIN_PANE_ID } ?: return
                val desired = if (value) listOf(extraId, MAIN_PANE_ID) else listOf(MAIN_PANE_ID, extraId)
                if (paneOrder.toList() != desired) {
                    paneOrder.clear()
                    paneOrder.addAll(desired)
                }
            }
        }

    /** Share of the extra pane in 2-pane mode (0..1). */
    var sideShare: Float
        get() {
            val extraId = extraPanes.firstOrNull()?.paneId ?: return .5f
            return (paneWeights[extraId] ?: .5f).coerceIn(.15f, .85f)
        }
        set(value) {
            val extraId = extraPanes.firstOrNull()?.paneId ?: return
            if (paneOrder.size == 2) {
                val clamped = value.coerceIn(.15f, .85f)
                paneWeights[extraId] = clamped
                paneWeights[MAIN_PANE_ID] = 1f - clamped
            }
        }

    val docked: Boolean get() = extraPanes.isNotEmpty() && !floating
    val paneCount: Int get() = paneOrder.size.coerceAtLeast(1)
    val isMultiPane: Boolean get() = extraPanes.isNotEmpty()
    val activeExtraPane: DeskPane? get() = extraPanes.firstOrNull { it.paneId == activePaneId }
    val activePaneIndex: Int get() = paneOrder.indexOf(activePaneId).coerceAtLeast(0)

    fun paneById(paneId: String): DeskPane? = extraPanes.firstOrNull { it.paneId == paneId }

    fun paneShowing(main: String, id: String): String? =
        if (id == main) MAIN_PANE_ID else extraPanes.firstOrNull { it.noteId == id }?.paneId

    fun activeNoteId(mainNoteId: String): String = activeExtraPane?.noteId ?: mainNoteId

    fun maxPanesAllowed(): Int = maxAllowedSplitPanes(availableWidthDp)

    fun canAddPane(): Boolean = paneCount < maxPanesAllowed()

    fun paneBadgeLabel(rtl: Boolean): String? {
        if (!isMultiPane) return null
        if (paneOrder.size == 2) {
            val idx = activePaneIndex
            val isLeft = if (rtl) idx == 1 else idx == 0
            return if (isLeft) "左侧" else "右侧"
        }
        return "第 ${activePaneIndex + 1} 栏"
    }

    fun activatePane(paneId: String) {
        if (paneId == MAIN_PANE_ID || extraPanes.any { it.paneId == paneId }) {
            activePaneId = paneId
        }
    }

    fun flushAllExtra() {
        extraPanes.forEach { it.editor?.view?.flushInput() }
    }

    /** Legacy single-secondary open/close entrypoint (used by Rain Classroom, AI jump, DualPenTest). */
    fun open(note: Notebook?) {
        flushAllExtra()
        picker = false
        pickerMode = SplitPickerMode.OpenOrReplace
        pickerInsertIndex = null
        if (note == null) {
            closeAllExtraPanes()
            return
        }
        val existing = activeExtraPane ?: extraPanes.firstOrNull()
        if (existing != null) {
            existing.noteId = note.id
            existing.pageId = note.lastViewedPageId
            activePaneId = existing.paneId
        } else {
            val pane = DeskPane(noteId = note.id, pageId = note.lastViewedPageId)
            extraPanes.add(pane)
            paneOrder.clear()
            paneOrder.add(MAIN_PANE_ID)
            paneOrder.add(pane.paneId)
            paneWeights.clear()
            paneWeights[MAIN_PANE_ID] = 0.5f
            paneWeights[pane.paneId] = 0.5f
            activePaneId = pane.paneId
        }
    }

    /** Adds a brand-new extra pane at [insertIndex] (0 = leftmost, paneOrder.size = rightmost). */
    fun addExtraPane(note: Notebook, insertIndex: Int = paneOrder.size): DeskPane? {
        if (!canAddPane() || extraPanes.any { it.noteId == note.id }) return null
        flushAllExtra()
        floating = false
        val newPane = DeskPane(noteId = note.id, pageId = note.lastViewedPageId)
        val newCount = paneOrder.size + 1
        val newShare = 1f / newCount
        val scale = 1f - newShare
        val total = paneOrder.sumOf { (paneWeights[it] ?: (1f / paneOrder.size)).toDouble() }.toFloat().coerceAtLeast(0.01f)
        for (id in paneOrder) {
            paneWeights[id] = ((paneWeights[id] ?: (1f / paneOrder.size)) / total) * scale
        }
        paneWeights[newPane.paneId] = newShare
        extraPanes.add(newPane)
        val clamped = insertIndex.coerceIn(0, paneOrder.size)
        paneOrder.add(clamped, newPane.paneId)
        activePaneId = newPane.paneId
        picker = false
        pickerMode = SplitPickerMode.OpenOrReplace
        pickerInsertIndex = null
        return newPane
    }

    /** Replaces the notebook shown in an extra pane [paneId] and focuses it. */
    fun replaceExtraPane(paneId: String, note: Notebook): Boolean {
        if (extraPanes.any { it.noteId == note.id && it.paneId != paneId }) return false
        val pane = paneById(paneId) ?: return false
        pane.editor?.view?.flushInput()
        pane.noteId = note.id
        pane.pageId = note.lastViewedPageId
        activePaneId = pane.paneId
        picker = false
        pickerMode = SplitPickerMode.OpenOrReplace
        pickerInsertIndex = null
        return true
    }

    /**
     * Closes [paneId]. If closing [MAIN_PANE_ID] while extra panes exist, promotes the first
     * remaining extra pane's notebook ID (returned so the editor navigates main to it) and removes
     * that extra pane. Returns null when closing an extra pane directly.
     */
    fun closePane(paneId: String): String? {
        if (paneOrder.size <= 1) return null
        if (paneId == MAIN_PANE_ID) {
            val promote = extraPanes.firstOrNull() ?: return null
            val promotedNoteId = promote.noteId
            closePane(promote.paneId)
            activePaneId = MAIN_PANE_ID
            return promotedNoteId
        }
        val idx = paneOrder.indexOf(paneId)
        val pane = paneById(paneId) ?: return null
        pane.editor?.view?.flushInput()
        extraPanes.remove(pane)
        paneOrder.remove(paneId)
        paneWeights.remove(paneId)
        normalizeWeights()
        if (activePaneId == paneId) {
            val nextIdx = (idx - 1).coerceIn(0, paneOrder.lastIndex)
            activePaneId = paneOrder.getOrElse(nextIdx) { MAIN_PANE_ID }
        }
        if (extraPanes.isEmpty()) {
            floating = false
            activePaneId = MAIN_PANE_ID
        }
        return null
    }

    fun closeAllExtraPanes() {
        flushAllExtra()
        extraPanes.clear()
        paneOrder.clear()
        paneOrder.add(MAIN_PANE_ID)
        paneWeights.clear()
        paneWeights[MAIN_PANE_ID] = 1f
        activePaneId = MAIN_PANE_ID
        floating = false
        picker = false
        pickerMode = SplitPickerMode.OpenOrReplace
        pickerInsertIndex = null
    }

    fun swapOrRotatePanes() {
        if (paneOrder.size < 2) return
        flushAllExtra()
        val rotated = if (paneOrder.size == 2) listOf(paneOrder[1], paneOrder[0])
        else paneOrder.drop(1) + paneOrder.first()
        paneOrder.clear()
        paneOrder.addAll(rotated)
    }

    fun resizeSeam(boundaryIndex: Int, deltaFraction: Float, minShare: Float) {
        if (boundaryIndex !in 0 until paneOrder.lastIndex || !deltaFraction.isFinite()) return
        normalizeWeights()
        val leftId = paneOrder[boundaryIndex]
        val rightId = paneOrder[boundaryIndex + 1]
        val leftW = paneWeights[leftId] ?: return
        val rightW = paneWeights[rightId] ?: return
        val pairSum = leftW + rightW
        val clampedMin = minOf(minShare.coerceAtLeast(0.08f), pairSum * 0.45f)
        // Adding a pane can put an existing pane below the nominal minimum. Never jump on first drag.
        val nextLeft = (leftW + deltaFraction).coerceIn(minOf(leftW, clampedMin), pairSum - minOf(rightW, clampedMin))
        paneWeights[leftId] = nextLeft
        paneWeights[rightId] = pairSum - nextLeft
    }

    fun normalizeWeights() {
        if (paneOrder.isEmpty()) {
            paneOrder.add(MAIN_PANE_ID)
            paneWeights[MAIN_PANE_ID] = 1f
            return
        }
        val total = paneOrder.sumOf { (paneWeights[it] ?: (1f / paneOrder.size)).coerceAtLeast(0.01f).toDouble() }.toFloat()
        if (total <= 0f) {
            rebalanceWeightsEvenly()
            return
        }
        for (id in paneOrder) {
            paneWeights[id] = (paneWeights[id] ?: (1f / paneOrder.size)).coerceAtLeast(0.01f) / total
        }
    }

    private fun rebalanceWeightsEvenly() {
        val share = 1f / paneOrder.size.coerceAtLeast(1)
        paneWeights.clear()
        for (id in paneOrder) paneWeights[id] = share
    }
}

/**
 * Renders one docked extra pane inside [NotebookDeskLayout]'s multi-pane row.
 * Each pane keeps its own [key] (`pane.paneId`), page state, zoom, scroll, undo/redo, and close `×`.
 */
@Composable
internal fun DockedExtraPanePaper(
    panel: StudyPanel,
    pane: DeskPane,
    repo: NotebookViewModel,
    rain: RainRoom,
    history: TabPageHistory,
    reading: DeskReading,
    laser: LaserState,
    fingerDrawing: Boolean,
    configure: (InkCanvasView, DeskPage) -> Unit,
    coach: InkCoachState?,
    onCoachOverflow: (List<Int>) -> Unit,
    onSideOverlayOrigin: (Offset) -> Unit,
    onClosePane: () -> Unit,
    crossPaneDrag: CrossPaneDragCoordinator? = null,
    shortcuts: TapShortcuts? = null,
) {
    val note = repo.notebooks.firstOrNull { it.id == pane.noteId && it.deletedAt == 0L }
    if (note == null) {
        LaunchedEffect(pane.paneId, pane.noteId) { onClosePane() }
        return
    }
    key(pane.paneId, note.id) {
        SecondPaper(
            panel = panel,
            pane = pane,
            note = note,
            repo = repo,
            rain = rain,
            history = history,
            reading = reading,
            move = Modifier,
            resize = Modifier,
            close = onClosePane,
            laser = laser,
            fingerDrawing = fingerDrawing,
            configure = configure,
            coach = coach,
            onCoachOverflow = onCoachOverflow,
            onSideOverlayOrigin = onSideOverlayOrigin,
            showQuickClose = true,
            crossPaneDrag = crossPaneDrag,
            shortcuts = shortcuts,
        )
    }
}

@Composable
internal fun StudyWorkspace(
    panel: StudyPanel,
    repo: NotebookViewModel,
    main: String,
    destination: String,
    reading: DeskReading,
    laser: LaserState,
    fingerDrawing: Boolean,
    tabs: TabSplitActions,
    rain: RainRoom,
    configure: (InkCanvasView, DeskPage) -> Unit,
    jumpMain: (String) -> Unit,
    coach: InkCoachState? = null,
    onCoachOverflow: (List<Int>) -> Unit = {},
    onSideOverlayOrigin: (Offset) -> Unit = {},
    crossPaneDrag: CrossPaneDragCoordinator? = null,
    shortcuts: TapShortcuts? = null,
    insert: (StudyInsert) -> Unit,
) {
    val desk = panel.desk
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val primaryExtra = desk.activeExtraPane ?: desk.extraPanes.firstOrNull()
    val note = primaryExtra?.let { p -> repo.notebooks.firstOrNull { it.id == p.noteId && it.deletedAt == 0L } }
    var importing by remember { mutableStateOf(false) }

    fun select(book: Notebook?) {
        if (book != null && (book.deletedAt != 0L || book.pages.isEmpty())) {
            Toast.makeText(ctx, "请选择一本可用笔记", Toast.LENGTH_SHORT).show()
            return
        }
        tabs.beforeSelect(book != null)
        rain.disconnect()
        panel.capture = null
        if (book == null) {
            desk.open(null)
            tabs.state.pickerSide = null
            return
        }
        val mode = desk.pickerMode
        val insertIdx = desk.pickerInsertIndex
        when {
            mode == SplitPickerMode.AddPane -> {
                if (desk.addExtraPane(book, insertIdx ?: desk.paneOrder.size) == null) {
                    Toast.makeText(ctx, "当前屏幕宽度最多支持 ${desk.maxPanesAllowed()} 栏分屏", Toast.LENGTH_SHORT).show()
                }
            }
            desk.isMultiPane && desk.activePaneId == MAIN_PANE_ID -> {
                desk.picker = false
                desk.pickerMode = SplitPickerMode.OpenOrReplace
                desk.pickerInsertIndex = null
                tabs.navigateMain(book.id)
            }
            desk.activeExtraPane != null -> {
                desk.replaceExtraPane(desk.activeExtraPane!!.paneId, book)
            }
            else -> {
                desk.open(book)
                tabs.applyPickerChoice()
            }
        }
        if (panel.mode == 1) panel.mode = 2
    }

    tabs.Handle(repo, ::select)

    // Remove any extra pane whose notebook was deleted.
    LaunchedEffect(desk.extraPanes.map { it.noteId }, repo.notebooks) {
        val stale = desk.extraPanes.filter { p ->
            repo.notebooks.none { it.id == p.noteId && it.deletedAt == 0L && it.pages.isNotEmpty() }
        }
        stale.forEach { desk.closePane(it.paneId) }
    }

    var preparing by remember { mutableStateOf(false) }
    fun practice() {
        if (!BuildConfig.DEBUG) return
        if (preparing) return
        desk.picker = false
        preparing = true
        scope.launch {
            try {
                val saved = repo.notebooks.firstOrNull { candidate ->
                    candidate.deletedAt == 0L && candidate.id != main && PRACTICE_TAG in candidate.tags &&
                        candidate.pages.size == 3 && (0..2).all { i ->
                            candidate.pages.any { p -> p.images.any { it.layerId == "rain-$i" && File(it.path).isFile } }
                        }
                }
                val book = saved ?: withContext(Dispatchers.IO) { practiceNotebook(ctx.applicationContext) }
                if (saved == null) repo.saveNotes(listOf(book) + repo.notebooks)
                desk.closeAllExtraPanes()
                select(book)
                desk.follow = true
                rain.startPractice(book)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { Toast.makeText(ctx, "无法打开离线课件，请检查存储空间", Toast.LENGTH_LONG).show() }
            finally { preparing = false }
        }
    }
    if (preparing) AlertDialog(onDismissRequest = {}, confirmButton = {}, text = { Text("正在准备离线课件…") })
    LaunchedEffect(rain.hasTeacher) { desk.rainActive = rain.hasTeacher }
    RainConnection(rain, desk, repo, main, panel, ::practice)
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            importing = true
            try {
                val book = withContext(Dispatchers.IO) {
                    val name = ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                        ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "课件"
                    val files = NotebookFiles(ctx)
                    val pages = if (name.endsWith(".pdf", true) || ctx.contentResolver.getType(uri) == "application/pdf")
                        files.importPdfPages(uri) else files.importOfficePages(uri, OfficeRenderer.Kind.Pptx, editableText = false, landscape = true)
                    require(pages.isNotEmpty())
                    Notebook(title = name.substringBeforeLast('.'), pages = pages.pages, pageAspect = pages.pageAspect).also { note ->
                        if (pages.outlines.isNotEmpty()) NotebookOutlineStore.savePdfOutlines(ctx, note.id, pages.outlines)
                    }
                }
                repo.saveNotes(listOf(book) + repo.notebooks)
                select(book)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { Toast.makeText(ctx, "导入失败，请尝试将课件导出为 PDF 再打开", Toast.LENGTH_LONG).show() }
            finally { importing = false }
        }
    }
    fun dismissPicker() {
        desk.picker = false
        desk.pickerMode = SplitPickerMode.OpenOrReplace
        desk.pickerInsertIndex = null
        tabs.state.pickerSide = null
    }
    if (desk.picker) AlertDialog(
        onDismissRequest = ::dismissPicker,
        modifier = Modifier.semantics { testTagsAsResourceId = true }.testTag("study-desk-picker"),
        title = {
            Text(
                when {
                    desk.pickerMode == SplitPickerMode.AddPane -> "新增分屏窗格（${desk.paneCount + 1}/${desk.maxPanesAllowed()} 栏）"
                    tabs.state.pickerSide != null -> "选择${tabs.state.pickerSide!!.label}笔记"
                    desk.isMultiPane -> "切换当前栏笔记"
                    else -> "双开学习"
                },
            )
        },
        confirmButton = { TextButton(::dismissPicker) { Text("取消") } },
        text = {
            Column {
                Button({
                    val book = Notebook(
                        title = "无限草稿 " + (repo.notebooks.count { it.infiniteCanvas } + 1),
                        infiniteCanvas = true,
                        pages = listOf(NotebookPage(template = InfinitePaper("blank").template)),
                    )
                    repo.saveNotes(listOf(book) + repo.notebooks)
                    select(book)
                }, Modifier.fillMaxWidth()) { Text("＋  新建无限白板") }
                FilledTonalButton(
                    {
                        importer.launch(
                            arrayOf(
                                "application/pdf",
                                "application/vnd.openxmlformats-officedocument.presentationml.presentation",
                            ),
                        )
                    },
                    Modifier.fillMaxWidth().padding(top = 6.dp),
                    enabled = !importing,
                ) {
                    Text(if (importing) "正在导入…" else "导入 PPTX / PDF 课件")
                }
                Text("选择笔记本", Modifier.padding(vertical = 10.dp), fontSize = 13.sp)
                val listBooks = repo.notebooks
                    .filter { it.deletedAt == 0L && it.pages.isNotEmpty() && desk.paneShowing(main, it.id) == null }
                    .sortedWith(compareBy<Notebook> { it.id == main }.thenByDescending { it.updatedAt })
                LazyColumn(Modifier.heightIn(max = 252.dp)) {
                    items(listBooks, key = { it.id }) { item ->
                        Row(
                            Modifier.fillMaxWidth().clickable { select(item) }.padding(vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(item.title, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (item.id == main) {
                                Text(
                                    "当前主本 · ",
                                    fontSize = 11.sp,
                                    color = FolioColors.SageText,
                                )
                            }
                            Text(if (item.infiniteCanvas) "白板" else "${item.pages.size} 页", fontSize = 12.sp)
                        }
                    }
                }
            }
        },
    )

    // When panel.paired is true, NotebookDeskLayout directly renders all docked panes side-by-side.
    if (panel.paired) return
    if (note == null && panel.mode == 0) return

    BoxWithConstraints(Modifier.fillMaxSize().clipToBounds()) {
        val fullW = maxWidth
        val fullH = maxHeight
        val side = panel.splitWidth(fullW)
        val align = if (desk.left) Alignment.TopStart else Alignment.TopEnd
        val ai = panel.mode == 2 && !panel.minimized
        val stack = desk.docked && ai
        val top = if (stack) fullH * desk.fraction else 0.dp
        val inset = if (desk.left) Modifier.padding(end = 20.dp) else Modifier.padding(start = 20.dp)
        if (note != null && primaryExtra != null) {
            val density = LocalDensity.current
            val w = desk.width.coerceIn(minOf(280.dp, fullW), fullW)
            val h = desk.height.coerceIn(minOf(210.dp, fullH), fullH)
            val x = desk.x.coerceIn(0.dp, fullW - w)
            val y = desk.y.coerceIn(0.dp, fullH - h)
            val pos = when {
                desk.floating -> Modifier.offset(x, y).size(w, h).zIndex(2f)
                else -> Modifier.align(align).width(side).height(if (stack) top else fullH).then(inset)
            }
            val move = Modifier.pointerInput(desk.floating, fullW, fullH, w, h) {
                if (desk.floating) detectDragGestures { c, d ->
                    c.consume()
                    with(density) {
                        desk.x = (desk.x.coerceIn(0.dp, fullW - w) + d.x.toDp()).coerceIn(0.dp, fullW - w)
                        desk.y = (desk.y.coerceIn(0.dp, fullH - h) + d.y.toDp()).coerceIn(0.dp, fullH - h)
                    }
                }
            }
            val resize = Modifier.pointerInput(x, y, fullW, fullH) {
                detectDragGestures { c, d ->
                    c.consume()
                    with(density) {
                        desk.width = (desk.width.coerceAtMost(fullW - x) + d.x.toDp()).coerceIn(minOf(fullW - x, 280.dp), fullW - x)
                        desk.height = (desk.height.coerceAtMost(fullH - y) + d.y.toDp()).coerceIn(minOf(fullH - y, 210.dp), fullH - y)
                    }
                }
            }
            Surface(
                pos,
                shape = RoundedCornerShape(if (desk.floating) 14.dp else 0.dp),
                shadowElevation = if (desk.floating) 9.dp else 0.dp,
            ) {
                Column(Modifier.fillMaxSize().padding(bottom = if (stack) 10.dp else 0.dp)) {
                    if (BuildConfig.DEBUG && rain.practicing) {
                        Row(
                            Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.secondaryContainer)
                                .horizontalScroll(rememberScrollState()).padding(horizontal = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            val teacher = (rain.position?.page ?: 0) + 1
                            Text("模拟老师 · 第 ${teacher} 页", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSecondaryContainer)
                            DeskAction(if (teacher == note.pages.size) "老师回首页" else "老师翻页", active = true) {
                                rain.advancePractice(note)
                            }
                            Text(
                                if (desk.follow) "手动翻页可暂停跟随" else "点「跟随」同步",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                            )
                        }
                    }
                    key(primaryExtra.paneId, note.id) {
                        SecondPaper(
                            panel = panel,
                            pane = primaryExtra,
                            note = note,
                            repo = repo,
                            rain = rain,
                            history = tabs.history,
                            reading = reading,
                            move = move,
                            resize = resize,
                            close = { select(null) },
                            laser = laser,
                            fingerDrawing = fingerDrawing,
                            configure = configure,
                            coach = coach,
                            onCoachOverflow = onCoachOverflow,
                            onSideOverlayOrigin = onSideOverlayOrigin,
                            showQuickClose = false,
                            crossPaneDrag = crossPaneDrag,
                            shortcuts = shortcuts,
                        )
                    }
                }
            }
        }
        if (panel.mode != 0) {
            val pos = if (ai) Modifier.align(align).width(side).height(fullH - top).offset(y = top).then(inset)
                .padding(top = if (stack) 10.dp else 0.dp) else Modifier.fillMaxSize().zIndex(3f)
            Box(pos) {
                StudyRoom(panel, destination, insert, repo, onPracticeInNote = { req ->
                    desk.flushAllExtra()
                    if (panel.mode == 1) panel.mode = 2
                    desk.activatePane(MAIN_PANE_ID)
                    panel.practiceRequest = req
                }) { book, target ->
                    desk.flushAllExtra()
                    if (panel.mode == 1) panel.mode = 2
                    if (book.id == main) {
                        desk.activatePane(MAIN_PANE_ID)
                        jumpMain(target)
                    } else {
                        val existing = desk.extraPanes.firstOrNull { it.noteId == book.id }
                        if (existing != null) {
                            desk.follow = false
                            existing.pageId = target
                            desk.activatePane(existing.paneId)
                        } else {
                            select(book)
                            desk.follow = false
                            desk.pageId = target
                            desk.sideActive = true
                        }
                    }
                }
            }
        }
        if (panel.capture == null) {
            if (!panel.paired && (ai || desk.docked)) SplitGrip(panel, side, fullW, Modifier.align(align))
            if (stack) StackGrip(desk, top, fullH, Modifier.align(align).width(side).then(inset))
        }
    }
}

@Composable
private fun StackGrip(desk: StudyDesk, top: Dp, height: Dp, modifier: Modifier) {
    var delta by remember(top, height) { mutableFloatStateOf(0f) }
    val density = LocalDensity.current
    val color = MaterialTheme.colorScheme.primary
    Box(
        modifier.offset(y = top - 16.dp).height(32.dp).pointerInput(top, height) {
            val limit = minOf(172.dp, height * .40f)
            detectDragGestures(onDragCancel = { delta = 0f }, onDragEnd = {
                if (height > 0.dp) desk.fraction = (top + with(density) { delta.toDp() }) / height
                delta = 0f
            }) { c, d ->
                c.consume()
                delta = (delta + d.y).coerceIn((limit - top).toPx(), (height - limit - top).toPx())
            }
        },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.graphicsLayer { translationY = delta }.fillMaxWidth().height(if (delta == 0f) 1.dp else 3.dp).background(color.copy(alpha = .55f)))
        Box(Modifier.graphicsLayer { translationY = delta }.size(66.dp, 6.dp).background(color, RoundedCornerShape(4.dp)))
    }
}

@Composable
internal fun DeskAction(title: String, active: Boolean = false, click: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Text(
        title,
        Modifier.background(if (active) scheme.primaryContainer else scheme.surface, RoundedCornerShape(8.dp))
            .clickable(onClick = click).padding(horizontal = 9.dp, vertical = 9.dp),
        color = if (active) scheme.onPrimaryContainer else scheme.primary,
        fontSize = 13.sp,
        maxLines = 1,
    )
}

@Composable
private fun SecondPaper(
    panel: StudyPanel,
    pane: DeskPane,
    note: Notebook,
    repo: NotebookViewModel,
    rain: RainRoom,
    history: TabPageHistory,
    reading: DeskReading,
    move: Modifier,
    resize: Modifier,
    close: () -> Unit,
    laser: LaserState,
    fingerDrawing: Boolean,
    configure: (InkCanvasView, DeskPage) -> Unit,
    coach: InkCoachState?,
    onCoachOverflow: (List<Int>) -> Unit,
    onSideOverlayOrigin: (Offset) -> Unit,
    showQuickClose: Boolean,
    crossPaneDrag: CrossPaneDragCoordinator? = null,
    shortcuts: TapShortcuts? = null,
) {
    val desk = panel.desk
    val scope = rememberCoroutineScope()
    val isThisPaneActive = desk.activePaneId == pane.paneId
    val index = note.pages.indexOfFirst { it.id == pane.pageId }.coerceAtLeast(0)
    val page = note.pages.getOrNull(index) ?: return
    var menu by remember { mutableStateOf(false) }
    val titled = desk.floating || rain.hasTeacher
    val scroll = reading.scroll && !note.infiniteCanvas && !rain.hasTeacher
    val aspect = note.widePageAspect ?: reading.portraitAspect.takeIf { it > 0f } ?: pageHeightRatio(note.pageAspect)
    val restored = remember(pane.paneId, note.id) { history.read(note.id, page) }
    val editors = remember(pane.paneId, note.id, scroll) { mutableMapOf<String, DeskPage>() }
    val visible = remember(pane.paneId, note.id, scroll) { mutableMapOf<String, java.lang.ref.WeakReference<InkCanvasView>>() }
    fun owner(sheet: NotebookPage) = editors.getOrPut(sheet.id) {
        DeskPage(note.id, sheet.id, repo, paneId = pane.paneId) { desk.onSideMutated?.invoke() }.apply {
            if (restored?.page == sheet) {
                undo.addAll(restored.undo)
                redo.addAll(restored.redo)
            }
        }
    }
    val editor = owner(page)
    val view = editor.view
    val pending = page.waitingForSlide()
    val writable = page.layers.any { it.visible && !it.locked }
    DisposableEffect(pane, editor, pending, writable) {
        pane.editor = editor.takeIf { !pending && writable }
        onDispose {
            editor.view?.flushInput()
            if (pane.editor === editor) pane.editor = null
        }
    }
    @Composable fun options() {
        Box {
            DeskAction("•••") { desk.activatePane(pane.paneId); menu = true }
            DropdownMenu(menu, { menu = false }) {
                if (!titled) Text(
                    note.title,
                    Modifier.widthIn(max = 240.dp).padding(16.dp),
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (desk.paneCount == 2) {
                    DropdownMenuItem(
                        text = { Text(if (desk.floating) "停靠" else "浮窗") },
                        onClick = { menu = false; desk.floating = !desk.floating },
                    )
                    DropdownMenuItem(
                        text = { Text(if (desk.left) "靠右" else "靠左") },
                        onClick = { menu = false; desk.left = !desk.left; desk.floating = false },
                    )
                }
                DropdownMenuItem(text = { Text("复位") }, onClick = { menu = false; desk.activatePane(pane.paneId); editor.resetZoom() })
                if (!note.infiniteCanvas) {
                    DropdownMenuItem(
                        text = { Text("上一页") },
                        enabled = index > 0,
                        onClick = { menu = false; desk.activatePane(pane.paneId); editor.turn(desk, -1) },
                    )
                    DropdownMenuItem(
                        text = { Text("下一页") },
                        enabled = index < note.pages.lastIndex,
                        onClick = { menu = false; desk.activatePane(pane.paneId); editor.turn(desk, 1) },
                    )
                }
                DropdownMenuItem(text = { Text("关闭此栏") }, onClick = { menu = false; close() })
            }
        }
    }
    if (titled) {
        Row(
            Modifier.fillMaxWidth().background(
                if (isThisPaneActive) MaterialTheme.colorScheme.secondaryContainer
                else MaterialTheme.colorScheme.surface,
            ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                (if (desk.floating) "⠿ " else "") + note.title,
                move.weight(1f).clickable { desk.activatePane(pane.paneId) }.padding(8.dp),
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = if (isThisPaneActive) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface,
            )
            if (rain.hasTeacher) DeskAction(if (desk.follow) "跟随中" else "跟随", desk.follow) { desk.follow = !desk.follow }
            options()
            if (desk.floating) Text("◢", resize.padding(10.dp))
        }
    }
    var sideOrigin by remember { mutableStateOf(Offset.Zero) }
    var sideSize by remember { mutableStateOf(IntSize.Zero) }
    val latestEditor by rememberUpdatedState(editor)
    val latestNote by rememberUpdatedState(note)
    DisposableEffect(crossPaneDrag, pane.paneId, desk.floating) {
        if (crossPaneDrag != null) {
            crossPaneDrag.registerPane(
                PaneDropTarget(
                    paneId = pane.paneId,
                    boundsInWindow = PaneBounds(
                        sideOrigin.x,
                        sideOrigin.y,
                        sideOrigin.x + sideSize.width,
                        sideOrigin.y + sideSize.height,
                    ),
                    zOrder = if (desk.floating) 10 else 0,
                    isInfiniteCanvas = latestNote.infiniteCanvas,
                    pageAspect = latestEditor.view?.pageShape ?: aspect,
                    screenToPage = { sx, sy -> latestEditor.view?.windowToPagePoint(sx, sy) },
                    onDrop = { event ->
                        val ed = latestEditor
                        val targetPage = ed.latest() ?: return@PaneDropTarget false
                        val layer = targetPage.layers.lastOrNull { it.visible && !it.locked }?.id
                            ?: return@PaneDropTarget false
                        val targetAspect = ed.view?.pageShape ?: aspect
                        var insertedStrokes = emptySet<String>()
                        var insertedImage: String? = null
                        ed.applyPage { current ->
                            val outcome = CrossPanePageDropper.applyDrop(
                                page = current,
                                event = event,
                                targetLayerId = layer,
                                infiniteCanvas = latestNote.infiniteCanvas,
                                targetPageAspect = targetAspect,
                            )
                            insertedStrokes = outcome.insertedStrokeIds
                            insertedImage = outcome.insertedImageId
                            outcome.updatedPage
                        }
                        desk.activatePane(pane.paneId)
                        if (insertedStrokes.isNotEmpty()) {
                            ed.selected = insertedStrokes
                            ed.view?.post { ed.view?.selectedStrokeIds = insertedStrokes }
                        }
                        insertedImage?.let { id -> ed.view?.post { ed.view?.selectObject(id, isText = false) } }
                        true
                    },
                    onRemoveFromSource = { payload ->
                        latestEditor.applyPage { current -> CrossPanePageDropper.removeFromPage(current, payload) }
                    },
                ),
            )
        }
        onDispose { crossPaneDrag?.unregisterPane(pane.paneId) }
    }
    Box(
        Modifier.fillMaxSize().clipToBounds().background(Color(PAGE_DESK_COLOR)).onGloballyPositioned {
            sideOrigin = it.positionInWindow()
            sideSize = it.size
            crossPaneDrag?.updatePaneBounds(
                pane.paneId,
                PaneBounds(sideOrigin.x, sideOrigin.y, sideOrigin.x + sideSize.width, sideOrigin.y + sideSize.height),
            )
            if (isThisPaneActive && coach != null && coach.activeSide && coach.activeNoteId == note.id && coach.activePageId == page.id) {
                onSideOverlayOrigin(sideOrigin)
            }
        }
            .then(
                if (!scroll) Modifier.tapShortcuts(shortcuts, pane.paneId) else Modifier,
            )
            .laserPointer(laser, fingerDrawing, independent = true),
    ) {
        @Composable fun paper(sheet: NotebookPage, modifier: Modifier, viewport: (InkCanvasView) -> Unit) {
            key(pane.paneId, sheet.id) {
                val target = owner(sheet)
                val layer = sheet.layers.lastOrNull { it.visible && !it.locked }
                val waiting = sheet.waitingForSlide()
                DisposableEffect(target) {
                    onDispose {
                        target.view?.flushInput()
                        target.view = null
                        visible.remove(sheet.id)
                        editors.remove(sheet.id)
                    }
                }
                Box(modifier.clipToBounds().background(Color(PAGE_DESK_COLOR))) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { context ->
                            InkCanvasView(context) { strokes -> target.applyPage { it.copy(strokes = strokes) } }.also { canvas ->
                                target.view = canvas
                                visible[sheet.id] = java.lang.ref.WeakReference(canvas)
                                if (!scroll && restored?.page == sheet) restored.viewport?.restore(canvas)
                            }
                        },
                        update = { v ->
                            v.documentZoom = scroll
                            v.infiniteCanvas = note.infiniteCanvas
                            v.documentAspect = aspect
                            v.paperGaps = sheet.gaps
                            v.crossPaneDragCoordinator = crossPaneDrag
                            v.crossPaneId = pane.paneId
                            v.freePan = rain.hasTeacher || (reading.freePan && !note.infiniteCanvas)
                            v.template = sheet.template
                            v.paperColor = sheet.paperColor
                            v.layers = sheet.layers
                            v.activeLayerId = layer?.id ?: ""
                            v.onPaperTarget = {
                                desk.activatePane(pane.paneId)
                                if (scroll && sheet.id != page.id) editor.focusPage(desk, sheet.id)
                            }
                            v.onViewportChanged = { coach?.bumpViewport() }
                            v.onStrokeStarted = { id, ts -> coach?.recordStrokeStarted(id, ts) }
                            v.coachPainter = if (isThisPaneActive && coach != null && coach.activeSide && coach.activeNoteId == note.id &&
                                coach.activePageId == sheet.id
                            ) coach.painter else null
                            v.onCoachPaperTap = if (v.coachPainter != null && coach != null) coach::onPaperAnnotationTap else null
                            v.onObjectsChanged = { texts, images -> target.applyPage { it.copy(texts = texts, images = images) } }
                            v.onObjectSelectionChanged = { id, _ -> target.objectId = id }
                            v.onGroupChanged = { strokes, texts, images, blocks ->
                                target.applyPage { it.copy(strokes = strokes, texts = texts, images = images, blocks = blocks) }
                            }
                            v.onBlocksChanged = { blocks, strokes, texts, images ->
                                target.applyPage { it.copy(strokes = strokes, texts = texts, images = images, blocks = blocks) }
                            }
                            configure(v, target)
                            viewport(v)
                            if (!v.hasPendingEdits) {
                                v.texts = sheet.texts; v.images = sheet.images; v.blocks = sheet.blocks; v.strokes = sheet.strokes
                            }
                        },
                    )
                    if (layer == null || waiting) Surface(Modifier.fillMaxSize().clickable { if (waiting) rain.retry++ }) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(if (!waiting) "没有可写图层" else rain.status.ifEmpty { "本页未缓存，请在雨课堂中打开" }, fontSize = 13.sp)
                        }
                    }
                }
            }
        }
        if (scroll) {
            if (sideSize.width > 0 && sideSize.height > 0) {
                DeskScrollPaper(note, editor, desk, reading, sideSize, aspect, fingerDrawing, restored?.scroll, coach,
                    shortcuts = shortcuts) { sheet, slot, viewport ->
                    paper(sheet, slot, viewport)
                }
            }
        } else {
            val width = PageFit.pageWidth(
                if (rain.hasTeacher) PageFit.SCREEN else reading.fit,
                sideSize.width,
                sideSize.height,
                aspect * page.heightScale,
                0,
            )
            val swipe = remember(pane.paneId, page.id) { DeskSwipe() }
            paper(page, Modifier.fillMaxSize()) { v ->
                if (reading.showMap) editor.center = Offset(v.viewportCenterX, v.viewportCenterY)
                v.onZoomChanged = {
                    editor.zoom = it
                    if (reading.showMap) editor.center = Offset(v.viewportCenterX, v.viewportCenterY)
                }
                v.pageWidthPx = if (note.infiniteCanvas) 0 else width
                v.singlePageFingerSwipeEnabled = !note.infiniteCanvas && !rain.hasTeacher && reading.horizontalSwipe
                v.onHorizontalFingerSwipe = { editor.turn(desk, it) }
                v.onPageDrag = { dx, released ->
                    val delta = swipe.update(v, dx, released)
                    if (delta != 0 && panel.capture == null) editor.turn(desk, delta)
                }
            }
        }
        if (!titled && panel.capture == null) {
            Row(
                Modifier.align(Alignment.TopEnd).padding(10.dp),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                options()
                PaperZoomReset(editor.zoom, Modifier.testTag("notebook-reset-side-${pane.paneId}")) {
                    desk.activatePane(pane.paneId)
                    editor.resetZoom()
                }
                if (showQuickClose) {
                    Surface(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .clickable(role = Role.Button, onClick = close)
                            .testTag("pane-close-${pane.paneId}")
                            .semantics { contentDescription = "关闭此栏" },
                        shape = RoundedCornerShape(999.dp),
                        color = FolioColors.SurfaceRaised.copy(alpha = 0.90f),
                        border = BorderStroke(1.dp, ChromeLine),
                        shadowElevation = 2.dp,
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            InkSymbol(InkIcon.Close, Modifier.size(13.dp), ChromeMuted)
                        }
                    }
                }
            }
        }
        if (!titled && reading.showMap && editor.zoom > 1.01f && !note.infiniteCanvas) {
            PaperMiniMap(
                view,
                editor.zoom,
                editor.center.x,
                editor.center.y,
                Modifier.align(Alignment.BottomEnd).padding(12.dp).testTag("notebook-map-side-${pane.paneId}"),
            ) {
                desk.activatePane(pane.paneId)
            }
        }
        if (isThisPaneActive && coach != null && coach.activeSide && coach.activeNoteId == note.id && coach.activePageId == page.id) {
            InkCoachOverlayLayer(coach, view, sideOrigin, sideSize, page = page, onOverflowChanged = onCoachOverflow)
            InkCoachSelectionOverlay(coach, page, view, sideOrigin, scope)
        }
        if (isThisPaneActive && desk.captureSide) QuestionCapture(panel, note.pages, page, view, visible, scroll)
    }
}

private fun NotebookPage.waitingForSlide() =
    layers.any { it.id.startsWith("rain-") } && images.none { it.layerId.startsWith("rain-") }

/** Match the main page's release threshold and fast flick. Cancelling or pinching sends zero. */
private class DeskSwipe {
    private var last = 0f
    private var time = 0L
    private var velocity = 0f

    fun update(view: InkCanvasView, dx: Float, released: Boolean): Int {
        val now = android.os.SystemClock.uptimeMillis()
        if (!released) {
            if (time > 0 && now > time) velocity = velocity * .4f + (dx - last) / (now - time) * .6f
            time = now
            last = dx
            return 0
        }
        val density = view.resources.displayMetrics.density
        val threshold = maxOf(96f * density, view.width * .22f)
        val speed = if (now - time < 120) velocity else 0f
        time = 0
        velocity = 0f
        return when {
            dx <= -threshold || (dx < -24f * density && speed < -.6f) -> 1
            dx >= threshold || (dx > 24f * density && speed > .6f) -> -1
            else -> 0
        }
    }
}

internal fun renderExcerpt(
    dir: File,
    pageId: String,
    page: NotebookPage,
    infinite: Boolean,
    shape: Float,
    width: Int,
    height: Int,
    zoom: Float,
    x: Float,
    y: Float,
): StudyInsert {
    val ratio = if (infinite) height.toFloat() / width.coerceAtLeast(1) else shape
    val w = (1920 / maxOf(1f, ratio)).roundToInt().coerceAtLeast(1)
    val h = (w * ratio).roundToInt().coerceIn(1, 1920)
    val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val file = File(File(dir, "media").apply { mkdirs() }, "excerpt-${UUID.randomUUID()}.png")
    try {
        val canvas = Canvas(bitmap)
        canvas.drawColor(InfinitePaper.parse(page.template)?.background ?: android.graphics.Color.WHITE)
        val dw = if (infinite) (w * zoom).roundToInt().coerceAtLeast(1) else w
        val dh = if (infinite) (dw * shape).roundToInt().coerceAtLeast(1) else h
        if (infinite) canvas.translate(-x * dw, -y * dh)
        NotebookRenderer.drawPage(canvas, page, dw, dh, dir)
        file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        return StudyInsert(pageId, path = file.absolutePath, aspect = h.toFloat() / w)
    } finally { bitmap.recycle() }
}
