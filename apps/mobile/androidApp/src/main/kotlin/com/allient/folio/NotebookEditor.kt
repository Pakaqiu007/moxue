// Modified for 墨学: local interactive classroom integration.
package com.allient.folio

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.material3.FilterChip
import android.content.Context
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Paint
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.key
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import kotlinx.coroutines.flow.first
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.zIndex
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.viewinterop.AndroidView
import java.util.Locale
import kotlin.math.abs
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.drawWithContent
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.material3.Switch
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import android.content.Intent
import android.net.Uri
import android.media.MediaPlayer
import kotlinx.coroutines.delay

@Composable
internal fun NotebookEditor(
    notebook: Notebook,
    onBack: () -> Unit,
    onNotebookChange: (Notebook) -> Unit,
    repository: NotebookViewModel,
    onNavigateNotebook: (String, String?) -> Unit = { _, _ -> },
    saveError: String? = null,
    backLabel: String = stringResource(R.string.editor_back_to_notebooks),
    startInFocusMode: Boolean = false,
    /** Beside a book in the reader: the drawing area is a part of the screen, never the shape of a full page. */
    inSplitView: Boolean = false,
    /** Opened from the standalone AI Classroom: keeps the full NotebookLM split beside the native editor. */
    startStudio: Boolean = false,
    initialCardId: String = "",
    initialPractice: PendingPracticeInsert? = null,
    onConsumePractice: () -> Unit = {},
) {
    val context = LocalContext.current
    // Tags stay English whatever the app language (see rememberEnglishResources).
    val english = rememberEnglishResources()
    // Messages set from callbacks resolve through the configuration-aware resources, so they follow the app language.
    val resources = androidx.compose.ui.platform.LocalResources.current
    val scope = rememberCoroutineScope()
    val preferences = remember { context.getSharedPreferences("editor", Context.MODE_PRIVATE) }
    val coach = remember(notebook.id) { InkCoachState(context, preferences) }
    val screenCapture = rememberScreenRectCaptureController()
    val floatingScratchpad = remember { FloatingScratchpadState() }
    val rainRoom = remember { RainRoom() }
    var coachMainOrigin by remember { mutableStateOf(Offset.Zero) }
    var coachMainSize by remember { mutableStateOf(IntSize.Zero) }
    var coachSideOrigin by remember { mutableStateOf(Offset.Zero) }
    var coachOverflowSteps by remember(coach.report, coach.hintStyle, coach.lightCorrections, coach.activePageId, coach.activeSide) {
        mutableStateOf<List<Int>>(emptyList())
    }
    var showCoachSettings by remember { mutableStateOf(false) }
    val practiceDrafts = remember(notebook.id) { mutableMapOf<String, PracticeDraft>() }
    // The bar no longer shows the notebook's name, so tabs (which do) come back once for anyone who hid them earlier.
    var showNoteTabs by remember {
        if (!preferences.getBoolean("noteTabsShownAgain", false))
            preferences.edit().putBoolean("showNoteTabs", true).putBoolean("noteTabsShownAgain", true).apply()
        mutableStateOf(preferences.getBoolean("showNoteTabs", true))
    }
    var closedNoteTabs by remember { mutableStateOf(preferences.getStringSet("closedNoteTabs", emptySet()).orEmpty().toSet()) }
    LaunchedEffect(notebook.id) {
        if (notebook.id in closedNoteTabs) {
            closedNoteTabs = closedNoteTabs - notebook.id
            preferences.edit().putStringSet("closedNoteTabs", closedNoteTabs).apply()
        }
    }
    // Tabs keep their position when selected; the saved order only grows at the end.
    val canvasSubtitle = stringResource(R.string.editor_kind_canvas)
    val notebookSubtitle = stringResource(R.string.editor_kind_notebook)
    val recentNotes = remember(repository.notebooks, notebook.id, closedNoteTabs, canvasSubtitle, notebookSubtitle) {
        val items = repository.notebooks.map { DocumentTab(it.id, it.title, if (it.infiniteCanvas) canvasSubtitle else notebookSubtitle, it.openedAt, it.deletedAt) }
        val previous = preferences.getString("noteTabOrder", null)?.split('\n')?.filter { it.isNotBlank() }.orEmpty()
        val order = stableDocumentTabOrder(previous, items, notebook.id, closedNoteTabs)
        if (order != previous) preferences.edit().putString("noteTabOrder", order.joinToString("\n")).apply()
        order.mapNotNull { id -> items.firstOrNull { it.id == id } }
    }
    val files = remember { NotebookFiles(context) }
    val latestNotebook by rememberUpdatedState(notebook)
    val latestOnChange by rememberUpdatedState(onNotebookChange)
    var pageIndex by rememberSaveable(notebook.id) { mutableStateOf(notebook.pages.indexOfFirst { it.id == notebook.lastViewedPageId }.coerceAtLeast(0)) }
    val brushState = rememberBrushPresetsState(preferences, notebook.id)
    var selectedBrush by brushState::selected
    var previousPen by remember(notebook.id) { mutableStateOf(brushState.options.first()) }
    var showBrush by remember { mutableStateOf(false) }
    var showPages by remember { mutableStateOf(false) }
    var showOverviewSidebar by rememberSaveable { mutableStateOf(false) }
    var savingQuickPng by remember { mutableStateOf(false) }
    // The page manager opened from Share, to tick the pages of a PDF.
    var choosingPages by remember { mutableStateOf(false) }
    var focusMode by remember { mutableStateOf(startInFocusMode) }
    var pageLayout by remember { mutableStateOf(preferences.getString("pageLayout", null) ?: "Scroll") }
    val effectivePageLayout = if (notebook.infiniteCanvas) "Infinite" else pageLayout
    val seamlessReading = rememberSeamlessReading(preferences)
    var singleFingerSwipe by remember { mutableStateOf(preferences.getBoolean("singleFingerSwipe", true)) }
    var horizontalPageSwipe by remember { mutableStateOf(preferences.getBoolean("horizontalPageSwipe", true)) }
    var freePanSetting by remember { mutableStateOf(preferences.getBoolean("freePaperPan", true)) }
    val freePan = freePanSetting && !notebook.infiniteCanvas
    var showPaperMap by remember { mutableStateOf(preferences.getBoolean("showPaperMap", false)) }
    var longPressSelectEnabled by remember { mutableStateOf(preferences.getBoolean("longPressSelectEnabled", false)) }
    var pinchToZoom by remember { mutableStateOf(preferences.getBoolean("pinchToZoom", true)) }
    var sheet by rememberSaveable { mutableStateOf<String?>(null) }
    val connectSheet = rememberConnectSheet()
    var templateCategory by rememberSaveable { mutableStateOf("General") }
    var applyTemplateToAll by rememberSaveable { mutableStateOf(false) }
    var draft by rememberSaveable { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }
    // The user's own templates (the New note library) and what adds one; its dialogs are composed once, below.
    val ownFlow = rememberOwnTemplatesFlow(files) { message = it }
    var busy by remember { mutableStateOf<String?>(null) }
    val recording = repository.recordingNotebookId == notebook.id && repository.recordingStatus != RecordingStatus.Idle
    var recordingElapsed by remember(notebook.id) { mutableStateOf(0L) }
    LaunchedEffect(repository.recordingStatus, notebook.id) {
        while (repository.recordingNotebookId == notebook.id && repository.recordingStatus != RecordingStatus.Idle) {
            recordingElapsed = repository.currentRecordingElapsedMillis()
            delay(250)
        }
    }
    var pendingExportPath by rememberSaveable { mutableStateOf<String?>(null) }
    var importKind by rememberSaveable { mutableStateOf<String?>(null) }
    var importPageId by rememberSaveable { mutableStateOf<String?>(null) }
    var importLayerId by rememberSaveable { mutableStateOf("ink") }
    // Your own template: for all pages, and the PDF (with its page count) waiting for a page to be chosen.
    var templateForAll by rememberSaveable { mutableStateOf(false) }
    var templatePdf by rememberSaveable { mutableStateOf<String?>(null) }
    var templatePdfPages by rememberSaveable { mutableIntStateOf(0) }
    // Waiting for a yes before own templates leave every page: a built-in paper id, or "" to only remove them.
    var confirmAllPages by rememberSaveable { mutableStateOf<String?>(null) }
    var pagePlacement by rememberSaveable { mutableStateOf("After") }
    var clipboard by remember { mutableStateOf(emptyList<InkStroke>()) }
    // Pictures and text boxes copied or cut; the editor holds one clipboard, so copying strokes clears this and vice versa.
    var objectClipboard by remember { mutableStateOf(ObjectClipboard()) }
    var copiedPageShape by remember { mutableFloatStateOf(0f) }
    var textClipboard by remember { mutableStateOf("") }
    var actionPageId by remember { mutableStateOf<String?>(null) }
    var editingTextId by rememberSaveable { mutableStateOf<String?>(null) }
    // Corner of the tool chip (0 top-left, 1 top-right, 2 bottom-left, 3 bottom-right); draggable so it never hides ink.
    var toolChipCorner by remember { mutableIntStateOf(preferences.getInt("tool-chip-corner", 2)) }
    var threshold by remember { mutableFloatStateOf(preferences.getFloat("threshold", pressureProfiles[1].threshold)) }
    var pressureCurveEnabled by remember { mutableStateOf(preferences.getBoolean("pressureCurveEnabled", true)) }
    var pressureCurve by remember { mutableStateOf(preferences.loadResponseCurve(CurveChannel.Pressure, defaultPressureCurve)) }
    var velocityCurveEnabled by remember { mutableStateOf(preferences.getBoolean("velocityCurveEnabled", false)) }
    var velocityCurve by remember { mutableStateOf(preferences.loadResponseCurve(CurveChannel.Velocity, defaultVelocityCurve, velocityCurveEnabled)) }
    var tiltCurveEnabled by remember { mutableStateOf(preferences.getBoolean("tiltCurveEnabled", false)) }
    var tiltCurve by remember { mutableStateOf(preferences.loadResponseCurve(CurveChannel.Tilt, defaultTiltCurve, tiltCurveEnabled)) }
    var profileName by remember { mutableStateOf(preferences.getString("profile", "Balanced") ?: "Balanced") }
    var fingerDrawing by remember { mutableStateOf(FingerDrawing.read(preferences)) }
    val laser = remember { LaserState(preferences) }
    var penButtons by remember { mutableStateOf(PenButtonSettings.read(preferences)) }
    LaunchedEffect(penButtons) { penButtons.save(preferences) }
    // The reader changes the same switch; follow it while this editor stays open.
    DisposableEffect(preferences) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
            if (key == FingerDrawing.KEY) fingerDrawing = FingerDrawing.read(prefs)
            if (key in PenButtonSettings.KEYS) penButtons = PenButtonSettings.read(prefs)
        }
        preferences.registerOnSharedPreferenceChangeListener(listener)
        onDispose { preferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    var railOnRight by remember { mutableStateOf(preferences.getBoolean("railOnRight", false)) }
    var railOrder by remember { mutableStateOf(readRailOrder(preferences)) }
    var toolbarTools by remember {
        mutableStateOf(initialToolbarTools(preferences.getStringSet("toolbarTools", null)?.toSet(), preferences.getBoolean("toolbarBlockToolsAdded", false),
            preferences.getBoolean("toolbarLaserAdded", false), preferences.getBoolean("toolbarPagesAdded", false), preferences.getBoolean("toolbarStudyAdded", false),
            preferences.getBoolean("toolbarStampsAdded", false), HomePreferencesStore.profession(context), preferences.getBoolean("toolbarBeautifyAdded", false),
            preferences.getBoolean("toolbarSavePageAdded", false)))
    }
    var mode by remember { mutableStateOf(CanvasMode.Write) }
    var shape by remember { mutableStateOf(ShapeKind.Rectangle) }
    var rulerOn by remember { mutableStateOf(false) }
    var selectedBlockId by remember { mutableStateOf<String?>(null) }
    var tableDraft by remember { mutableStateOf(TableDraft()) }
    var cellSelection by remember { mutableStateOf<List<Int>?>(null) }
    var cellAnchor by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var zoomBox by remember { mutableStateOf<android.graphics.RectF?>(null) }
    var zoomPanelSize by remember { mutableStateOf(IntSize.Zero) }
    var shapeColor by remember { mutableIntStateOf(preferences.getInt("shapeColor", 0xFF252525.toInt())) }
    var shapeWidth by remember { mutableFloatStateOf(preferences.getFloat("shapeWidth", 3f).takeIf { it.isFinite() }?.coerceIn(.5f, 32f) ?: 3f) }
    var shapeLineStyle by remember { mutableStateOf(runCatching { ShapeLineStyle.valueOf(preferences.getString("shapeLineStyle", "Solid")!!) }.getOrDefault(ShapeLineStyle.Solid)) }
    var fillColor by remember { mutableIntStateOf(preferences.getInt("fillColor", 0xFF252525.toInt())) }
    var pageColorReceiver by remember { mutableStateOf<((Int) -> Unit)?>(null) }
    var colorReturnMode by remember { mutableStateOf(CanvasMode.Write) }
    var colorReturnSheet by remember { mutableStateOf<String?>(null) }
    var eraserMode by remember { mutableStateOf(runCatching { EraserMode.valueOf(preferences.getString("eraserMode", "Stroke")!!) }.getOrDefault(EraserMode.Stroke)) }
    var eraserWidth by remember { mutableFloatStateOf(preferences.getFloat("eraserWidth", 22f).coerceIn(4f, 80f)) }
    var eraseActiveLayerOnly by remember { mutableStateOf(preferences.getBoolean("eraseActiveLayerOnly", true)) }
    var unwritten by remember { mutableStateOf(emptySet<String>()) }
    var holdForShapes by remember { mutableStateOf(preferences.getBoolean("holdForShapes", false)) }
    var holds by rememberHoldGestures(preferences)
    val scribble = remember { ScribbleErase(preferences) }
    var tapBindings by remember(preferences) { mutableStateOf(TapBindings.read(preferences)) }
    val (scribbleEraseV2Enabled, setScribbleEraseV2Enabled) = rememberScribbleEraseEnabled(preferences)
    val crossPaneDrag = remember { CrossPaneDragCoordinator() }
    var straightHighlighter by remember { mutableStateOf(preferences.getBoolean("straightHighlighter", false)) }
    LaunchedEffect(holdForShapes, straightHighlighter) {
        preferences.edit().putBoolean("holdForShapes", holdForShapes).putBoolean("straightHighlighter", straightHighlighter).apply()
    }
    var autoReturnToPen by remember { mutableStateOf(preferences.getBoolean("autoReturnToPen", false)) }
    var lassoKind by remember { mutableStateOf(LassoKind.Freeform) }
    var lassoAutoSwitch by remember { mutableStateOf(false) }
    var shapeFilled by remember { mutableStateOf(preferences.getBoolean("shapeFilled", false)) }
    var shapeFillColor by remember { mutableIntStateOf(preferences.getInt("shapeFillColor", 0xFFE5EFEC.toInt())) }
    var shapeBorderNone by remember { mutableStateOf(preferences.getBoolean("shapeBorderNone", false)) }
    val safeIndex = pageIndex.coerceIn(0, notebook.pages.lastIndex)
    val savedPage = notebook.pages[safeIndex]
    val tabHistory = remember { TabPageHistory() }
    val restoredTab = remember(notebook.id, savedPage.id) { tabHistory.read(notebook.id, savedPage) }
    val scrollTab = restoredTab?.scroll
    val pageListState = key(notebook.id) {
        val first = remember { notebook.pages.indexOfFirst { it.id == scrollTab?.firstId } }
        rememberLazyListState(if (first >= 0) first else safeIndex, if (first >= 0) scrollTab?.offset ?: 0 else 0)
    }
    val documentPreview = remember(pageListState) { DocumentPreview() }
    // True while the fast-scroll handle is dragged: the page it lands on must not pull the list back.
    var fastScrolling by remember { mutableStateOf(false) }
    // The page a pen or finger just wrote on: it becomes the current one without the list moving to show it whole.
    var touchedPage by remember { mutableIntStateOf(-1) }
    // Scroll layout: one zoom and horizontal offset for every page (issue #13).
    var documentZoom by rememberSaveable(notebook.id) { mutableFloatStateOf(scrollTab?.zoom ?: 1f) }
    var documentPanX by rememberSaveable(notebook.id) { mutableFloatStateOf(scrollTab?.panX ?: 0f) }
    var page by key(notebook.id) { rememberEditedPage(savedPage) }
    var slideInPageId by remember { mutableStateOf<String?>(null) }
    var editingSide by remember { mutableStateOf<DeskPage?>(null) }
    LaunchedEffect(sheet) { if (sheet != "edit text") editingSide = null }
    val editingText = (editingSide?.latest() ?: page).texts.firstOrNull { it.id == editingTextId }
    var undoStack by remember(notebook.id, savedPage.id) { mutableStateOf(restoredTab?.undo.orEmpty()) }
    var redoStack by remember(notebook.id, savedPage.id) { mutableStateOf(restoredTab?.redo.orEmpty()) }
    var activeLayer by remember(savedPage.id) { mutableStateOf(startLayer(savedPage.layers)) }
    var selectedIds by remember(savedPage.id) { mutableStateOf(emptySet<String>()) }
    var beautify by remember { mutableStateOf(preferences.getBoolean("liveBeautify", false)) }
    // Hide and reveal (StudyCovers): while studying, covers hide what is under them; the revealed ones last for this visit.
    var studying by rememberSaveable { mutableStateOf(false) }
    var revealedCovers by rememberSaveable { mutableStateOf(emptyList<String>()) }
    fun toggleCover(id: String) { revealedCovers = StudyCovers.toggled(revealedCovers.toSet(), id).toList() }
    // Stamps (Stamps.kt): the last group opened and the last ones placed, kept in the editor preferences.
    val profession = remember { HomePreferencesStore.profession(context) }
    var stampGroup by remember { mutableStateOf(preferences.getString("stampGroup", null).orEmpty()) }
    var recentStamps by remember { mutableStateOf(preferences.getString("recentStamps", null).orEmpty().split(',').filter { Stamps.byId(it) != null }) }
    // The notebook's drawing scale (DrawingScale, 1:n) for dimension lines; kept per notebook in the editor preferences.
    var drawingScale by remember(notebook.id) { mutableIntStateOf(preferences.getInt("drawing-scale-${notebook.id}", 1).takeIf { it in DrawingScale.scales } ?: 1) }
    // The timer (FocusTimer): the plan running, when it started and, while paused, when it stopped (elapsedRealtime).
    var timerPlan by rememberSaveable { mutableStateOf("") }
    var timerStart by rememberSaveable { mutableLongStateOf(0L) }
    var timerPaused by rememberSaveable { mutableLongStateOf(-1L) }
    // Flashcard review (SpacedRepetition): every cover is a card; the queue holds the ids still to ask, the first one asked now.
    var reviewQueue by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var reviewing by rememberSaveable { mutableStateOf(false) }
    var reviewTotal by rememberSaveable { mutableIntStateOf(0) }
    var reviewAsked by rememberSaveable { mutableIntStateOf(0) }
    // The ink that was already there when the mode was turned on, or the notebook opened, is never rewritten.
    val beautifyHandled = remember(beautify, notebook.id) { notebook.pages.flatMapTo(HashSet()) { page -> page.strokes.map { it.id } } }
    fun setBeautify(on: Boolean) { beautify = on; preferences.edit().putBoolean("liveBeautify", on).apply() }
    var beautifyInk by remember { mutableStateOf(preferences.getBoolean("beautifyInk", false)) }
    // 0 is automatic: each piece is sized to its writing; any other number is one size for all of them.
    var beautifySize by remember { mutableFloatStateOf(preferences.getFloat("beautifySize", 0f)) }
    fun setBeautifySize(size: Float) { beautifySize = size; preferences.edit().putFloat("beautifySize", size).apply() }
    // The size the last piece got, so automatic sizes stay put while the writing is about as big.
    val beautifyLastSize = remember(beautify) { floatArrayOf(0f) }
    fun setBeautifyInk(on: Boolean) { beautifyInk = on; preferences.edit().putBoolean("beautifyInk", on).apply() }
    var selectedObjectId by remember(savedPage.id) { mutableStateOf<String?>(null) }
    var selectedObjectIsText by remember(savedPage.id) { mutableStateOf(false) }
    var activeAudio by remember(notebook.id) { mutableStateOf<NoteAttachment?>(null) }
    var markerToDelete by remember { mutableStateOf<String?>(null) }
    var canvas by remember(notebook.id, savedPage.id) { mutableStateOf<InkCanvasView?>(null) }
    val zoomRatio = run {
        val w = canvas?.width ?: 0; val h = if (page.gaps.isEmpty()) canvas?.height ?: 0 else canvas?.pageHeight ?: 0
        if (w > 0 && h > 0 && zoomPanelSize.width > 0 && zoomPanelSize.height > 0) zoomPanelSize.height.toFloat() * w / (zoomPanelSize.width.toFloat() * h) else .5f
    }
    LaunchedEffect(zoomRatio) {
        zoomBox = zoomBox?.let { b -> android.graphics.RectF(b.left, b.top, b.right, b.top + b.width() * zoomRatio) }
    }
    var drawingViewportWidthPx by remember { mutableIntStateOf(0) }
    var drawingViewportHeightPx by remember { mutableIntStateOf(0) }
    // A page is a portrait sheet with the shape it has full screen in portrait. In split screen, a freeform window or
    // landscape the drawing area has another shape, and squashing the page into it distorted images and ink: the page keeps
    // its shape instead (0 = fill the view, only full screen in portrait). Split screen shows it at full width and scrolls;
    // landscape shows the whole page centred (pinch to zoom in).
    val configuration = androidx.compose.ui.platform.LocalConfiguration.current
    val reducedWindow = remember(configuration) { context.isReducedWindow() }
    val landscapeDisplay = remember(configuration) { context.displayIsLandscape() }
    val classroom = remember(startStudio, initialCardId) {
        StudyPanel(studio = startStudio, editorWritesPractice = true).also {
            if (startStudio) it.mode = 2
            if (initialCardId.isNotEmpty()) it.pending = jo("type" to "openCard", "id" to initialCardId)
        }
    }
    PracticeWriteback(classroom)
    val desk = classroom.desk
    // The mini browser beside the note takes a part of the screen too.
    val web = rememberWebPanel(preferences)
    val sharesScreen = inSplitView || web.split || desk.docked
    val fillsPortraitScreen = !reducedWindow && !landscapeDisplay && !sharesScreen
    LaunchedEffect(fillsPortraitScreen, drawingViewportWidthPx, drawingViewportHeightPx) {
        if (fillsPortraitScreen && drawingViewportWidthPx > 0 && drawingViewportHeightPx > 0)
            FullPageShape.save(preferences, drawingViewportWidthPx, drawingViewportHeightPx)
    }
    val fullPage = remember(configuration, fillsPortraitScreen) { if (fillsPortraitScreen) null else FullPageShape.read(preferences, context) }
    // A notebook imported from a landscape document has wide pages of its own shape (Notebook.pageAspect).
    val widePageAspect = notebook.widePageAspect
    val portraitAspect = fullPage?.first ?: if (landscapeDisplay || (sharesScreen && !reducedWindow)) context.displayPortraitAspect()
        else context.estimatedFullPageAspect(drawingViewportWidthPx, drawingViewportHeightPx)
    val pageAspect = widePageAspect ?: if (notebook.infiniteCanvas || fillsPortraitScreen) 0f else portraitAspect
    // Landscape: the page keeps its portrait width on screen, centred, and scrolls down for the rest. A wide page is
    // as wide as the screen, or narrower when that is what it takes to show it whole.
    val usualPageWidthPx = if (widePageAspect != null) {
        val fitWidth = (drawingViewportHeightPx / widePageAspect).toInt()
        if (drawingViewportHeightPx > 0 && fitWidth < drawingViewportWidthPx) fitWidth else 0
    } else if (!landscapeDisplay || reducedWindow || notebook.infiniteCanvas) 0
        else fullPage?.second ?: context.estimatedPortraitPageWidth(drawingViewportWidthPx)
    // Zoom → Fit replaces that width by the one that shows the whole page, or fills the view.
    val pageFit = remember { PageFitChoice(preferences) }
    val fitAspect = if (page.gaps.isEmpty()) pageAspect else
        (pageAspect.takeIf { it > 0f } ?: (drawingViewportHeightPx.toFloat() / drawingViewportWidthPx.coerceAtLeast(1))) * page.heightScale
    val paneFit = notebookFit(pageFit.fit, classroom.paired)
    val landscapePageWidthPx = PageFit.pageWidth(paneFit, drawingViewportWidthPx, drawingViewportHeightPx, fitAspect, usualPageWidthPx)
    val panelXdpi = context.resources.displayMetrics.xdpi
    var zoom by remember(if (effectivePageLayout == "Scroll") null else savedPage.id) {
        mutableFloatStateOf(if (effectivePageLayout == "Scroll") documentZoom else 1f)
    }
    var viewportCenterX by remember(savedPage.id) { mutableFloatStateOf(.5f) }
    var viewportCenterY by remember(savedPage.id) { mutableFloatStateOf(.5f) }
    var pendingPin by remember { mutableStateOf<Offset?>(null) }
    var editingPin by remember { mutableStateOf<CanvasPin?>(null) }
    var pinName by remember { mutableStateOf("") }
    var pinMenu by remember { mutableStateOf<String?>(null) }
    val initialPin = remember(notebook.id) { notebook.pins.firstOrNull { it.id == notebook.lastViewedPageId } }
    var canvasOpeningZoom by remember { mutableFloatStateOf(preferences.getFloat("canvas-opening-zoom", 1f)) }
    LaunchedEffect(canvas, initialPin?.id) {
        val view = canvas ?: return@LaunchedEffect
        if (restoredTab?.viewport != null && !view.documentZoom) restoredTab.viewport.restore(view)
        else if (initialPin != null) view.jumpTo(initialPin.x, initialPin.y, initialPin.zoom)
        else if (notebook.infiniteCanvas && canvasOpeningZoom != 1f) view.post { view.setZoom(canvasOpeningZoom) }
    }

    LaunchedEffect(threshold, pressureCurve, pressureCurveEnabled, velocityCurveEnabled, velocityCurve, tiltCurveEnabled, tiltCurve, profileName, railOnRight) {
        preferences.edit().putFloat("threshold", threshold)
            .putBoolean("pressureCurveEnabled", pressureCurveEnabled).putResponseCurve(CurveChannel.Pressure, pressureCurve)
            .putBoolean("velocityCurveEnabled", velocityCurveEnabled).putResponseCurve(CurveChannel.Velocity, velocityCurve)
            .putBoolean("tiltCurveEnabled", tiltCurveEnabled).putResponseCurve(CurveChannel.Tilt, tiltCurve)
            .putString("profile", profileName).putBoolean("railOnRight", railOnRight).apply()
    }
    // Only explicit choices become preferences. Opening a notebook must not pin a default.
    fun chooseLayout(layout: String) {
        if (notebook.infiniteCanvas) return
        canvas?.flushInput()
        pageLayout = layout
        preferences.edit().putString("pageLayout", layout).apply()
    }
    fun chooseWriting(enabled: Boolean) {
        canvas?.flushInput()
        fingerDrawing = enabled
        FingerDrawing.choose(preferences, enabled)
    }
    @Composable fun FingerSettings() {
        // Keep the saved scrolling preference while writing temporarily takes priority.
        // Turning single-finger scroll on explicitly takes the gesture back from ink.
        ToolToggle(stringResource(R.string.editor_write_with_finger), "", fingerDrawing,
            Modifier.testTag("editor-finger-writing"), ::chooseWriting)
        if (effectivePageLayout == "Scroll") {
            ToolToggle(stringResource(R.string.editor_single_finger_scroll),
                stringResource(R.string.editor_single_finger_scroll_detail), singleFingerSwipe && !fingerDrawing,
                Modifier.testTag("editor-finger-scroll")) { enabled ->
                if (enabled && fingerDrawing) chooseWriting(false)
                singleFingerSwipe = enabled
                preferences.edit().putBoolean("singleFingerSwipe", enabled).apply()
            }
        }
    }
    LaunchedEffect(pinchToZoom) { preferences.edit().putBoolean("pinchToZoom", pinchToZoom).apply() }
    LaunchedEffect(horizontalPageSwipe, longPressSelectEnabled) {
        preferences.edit().putBoolean("horizontalPageSwipe", horizontalPageSwipe).putBoolean("longPressSelectEnabled", longPressSelectEnabled).apply()
    }
    LaunchedEffect(toolbarTools) { preferences.edit().putStringSet("toolbarTools", toolbarTools).putBoolean("toolbarBlockToolsAdded", true).putBoolean("toolbarLaserAdded", true).putBoolean("toolbarPagesAdded", true).putBoolean("toolbarStudyAdded", true).putBoolean("toolbarStampsAdded", true).putBoolean("toolbarBeautifyAdded", true).putBoolean("toolbarSavePageAdded", true).apply() }
    LaunchedEffect(eraserMode, eraserWidth, eraseActiveLayerOnly, autoReturnToPen) {
        preferences.edit().putString("eraserMode", eraserMode.name).putFloat("eraserWidth", eraserWidth)
            .putBoolean("eraseActiveLayerOnly", eraseActiveLayerOnly).putBoolean("autoReturnToPen", autoReturnToPen).apply()
    }
    LaunchedEffect(shapeColor, shapeWidth, shapeLineStyle, fillColor, lassoAutoSwitch, shapeFilled, shapeFillColor, shapeBorderNone) {
        preferences.edit().putInt("shapeColor", shapeColor).putFloat("shapeWidth", shapeWidth)
            .putString("shapeLineStyle", shapeLineStyle.name).putInt("fillColor", fillColor)
            .putBoolean("lassoAutoSwitch", lassoAutoSwitch)
            .putBoolean("shapeFilled", shapeFilled).putInt("shapeFillColor", shapeFillColor)
            .putBoolean("shapeBorderNone", shapeBorderNone).apply()
    }
    LaunchedEffect(selectedBrush) { if (!selectedBrush.eraser) previousPen = selectedBrush }
    LaunchedEffect(selectedIds.isEmpty(), mode) {
        if (selectedIds.isEmpty() && mode == CanvasMode.MoveSelection) mode = CanvasMode.Lasso
    }
    LaunchedEffect(page.layers) {
        selectedIds = selectedIds.filter { id -> page.strokes.any { stroke -> stroke.id == id && page.layers.any { it.id == stroke.layerId && it.visible && !it.locked } } }.toSet()
        val objectLayer = if (selectedObjectIsText) page.texts.firstOrNull { it.id == selectedObjectId }?.layerId else page.images.firstOrNull { it.id == selectedObjectId }?.layerId
        if (selectedObjectId != null && page.layers.none { it.id == objectLayer && it.visible && !it.locked }) canvas?.deselectObject()
    }
    val pageWrites by rememberUpdatedState(remember(notebook) { PageWrites(notebook) })
    LaunchedEffect(notebook.id, savedPage.id) {
        val current = pageWrites.current
        if (current.lastViewedPageId != savedPage.id && current.pages.any { it.id == savedPage.id }) {
            pageWrites.viewed(savedPage.id)
            latestOnChange(pageWrites.current)
        }
    }
    LaunchedEffect(savedPage) {
        if (page.layers.none { it.id == activeLayer }) activeLayer = startLayer(page.layers)
    }
    LaunchedEffect(pageListState, effectivePageLayout, pageIndex, notebook.pages.size) {
        val viewport = pageListState.layoutInfo
        val dominantIndex = viewport.visibleItemsInfo.maxByOrNull { item ->
            (minOf(item.offset + item.size, viewport.viewportEndOffset) - maxOf(item.offset, viewport.viewportStartOffset)).coerceAtLeast(0)
        }?.index
        if (effectivePageLayout == "Scroll" && dominantIndex != safeIndex && !fastScrolling && touchedPage != safeIndex) {
            pageListState.animateScrollToItem(safeIndex)
        }
        touchedPage = -1
    }
    LaunchedEffect(pageListState, effectivePageLayout, notebook.pages.size) {
        snapshotFlow {
            if (documentPreview.zoom > 0f) return@snapshotFlow null
            val viewport = pageListState.layoutInfo
            // During insertion the list may still be reporting the previous frame.
            // It must not turn the active page back to the old last sheet.
            if (viewport.totalItemsCount != notebook.pages.size) return@snapshotFlow null
            viewport.visibleItemsInfo.maxByOrNull { item ->
                (minOf(item.offset + item.size, viewport.viewportEndOffset) - maxOf(item.offset, viewport.viewportStartOffset)).coerceAtLeast(0)
            }?.index
        }.collect { visibleIndex ->
            if (effectivePageLayout == "Scroll" && visibleIndex != null && visibleIndex in notebook.pages.indices && pageIndex != visibleIndex && !web.settling) {
                // A passive page change must not scroll back if the next frame already crossed another page.
                touchedPage = visibleIndex
                pageIndex = visibleIndex
            }
        }
    }
    fun replacePage(updated: NotebookPage) {
        pageWrites.replace(updated)
        latestOnChange(pageWrites.current)
    }
    fun applyPage(changed: NotebookPage) {
        // Lines leave room for the words written on them, whatever changed those words.
        val updated = if (changed.gaps != page.gaps) changed else canvas?.connect?.relabelled(page, changed) ?: changed
        if (updated == page) return
        if (!coach.activeSide) coach.onCanvasEdited()
        undoStack = (undoStack + page).takeLast(80)
        redoStack = emptyList()
        page = updated
        if (updated.layers.none { it.id == activeLayer }) activeLayer = startLayer(updated.layers)
        replacePage(updated)
    }
    /**
     * Moves a sticky note, with the ink, text and images resting on it, from [from] (the page as it is after the drag)
     * to the page [direction] away: to its top when going down, its bottom when going up. Both pages change in one save;
     * the note's own page gets an undo step. With no page there, the drag is kept as a plain move.
     */
    fun moveNoteToPage(from: NotebookPage, blockId: String, direction: Int, strokeIds: Set<String>, objectIds: Set<String>) {
        val pages = latestNotebook.pages.map { if (it.id == page.id && from.id != page.id) page else if (it.id == from.id) from else it }
        val fromIndex = pages.indexOfFirst { it.id == from.id }
        val target = fromIndex + direction
        val block = from.blocks.firstOrNull { it.id == blockId }
        if (block == null || fromIndex < 0 || target !in pages.indices) { if (from.id == page.id) applyPage(from) else replacePage(from); return }
        val to = pages[target]
        val layer = to.layers.firstOrNull { it.id == block.layerId && it.visible && !it.locked }?.id ?: startLayer(to.layers)
        val newY = if (direction > 0) .02f else (1f - block.height - .02f).coerceAtLeast(0f)
        val dy = newY - block.y
        val movedStrokes = from.strokes.filter { it.id in strokeIds }.map { s -> s.copy(layerId = layer, points = s.points.map { it.copy(y = it.y + dy) }) }
        val movedTexts = from.texts.filter { it.id in objectIds }.map { it.copy(y = it.y + dy, layerId = layer) }
        val movedImages = from.images.filter { it.id in objectIds }.map { it.copy(y = it.y + dy, layerId = layer) }
        val left = from.copy(blocks = from.blocks.filterNot { it.id == blockId }, strokes = from.strokes.filterNot { it.id in strokeIds },
            texts = from.texts.filterNot { it.id in objectIds }, images = from.images.filterNot { it.id in objectIds })
        val arrived = to.copy(blocks = to.blocks + block.copy(y = newY, layerId = layer), strokes = to.strokes + movedStrokes,
            texts = to.texts + movedTexts, images = to.images + movedImages)
        if (from.id == page.id) { if (!coach.activeSide) coach.invalidate(); undoStack = (undoStack + page).takeLast(80); redoStack = emptyList() }
        val current = latestNotebook
        latestOnChange(current.copy(updatedAt = System.currentTimeMillis(), pages = pages.map { when (it.id) { left.id -> left; arrived.id -> arrived; else -> it } }))
        if (from.id == page.id) page = left
        selectedBlockId = null; sheet = null
        pageIndex = target
    }
    fun pickPageColor(receiver: (Int) -> Unit) {
        canvas?.flushInput()
        colorReturnMode = mode; colorReturnSheet = sheet; pageColorReceiver = receiver
        showBrush = false; focusMode = false; sheet = null; mode = CanvasMode.ColorPicker
    }
    fun save() { canvas?.flushInput(); replacePage(page) }
    /** One change to every page. It cannot be undone, so the open page's history is cleared. */
    fun changeAllPages(change: (NotebookPage) -> NotebookPage) {
        canvas?.flushInput()
        coach.invalidate(clearReminder = true)
        undoStack = emptyList(); redoStack = emptyList()
        val pages = latestNotebook.pages.map { change(if (it.id == page.id) page else it) }
        pages.firstOrNull { it.id == page.id }?.let { page = it }
        if (page.layers.none { it.id == activeLayer }) activeLayer = startLayer(page.layers)
        onNotebookChange(latestNotebook.copy(pages = pages, updatedAt = System.currentTimeMillis()))
    }
    fun showInsertedPage(index: Int) {
        if (effectivePageLayout == "Scroll") {
            // Apply the new index in the same measure that installs the new keyed sheet.
            // Animating across writable pages would let a quick first stroke hit the old one.
            touchedPage = index
            pageListState.requestScrollToItem(index)
        }
        pageIndex = index
    }
    fun addPage(position: String = pagePlacement) {
        if (notebook.infiniteCanvas) { sheet = "pins"; return }
        canvas?.flushInput()
        val insertAt = pageWrites.insert(page, page.blankLike(), position)
        latestOnChange(pageWrites.current)
        showInsertedPage(insertAt)
    }
    /** Inserts a page with [template] at [position]; keeps unsaved edits of the current page. */
    fun insertTemplatePage(template: String, position: String, navigate: Boolean = true, added: NotebookPage = NotebookPage(template = template, paperColor = page.paperColor)): NotebookPage {
        canvas?.flushInput()
        val insertAt = pageWrites.insert(page, added, position)
        latestOnChange(pageWrites.current)
        if (navigate) { slideInPageId = added.id; showInsertedPage(insertAt) }
        return added
    }
    // Single-page layout: the page follows a sideways drag. Released past the threshold it slides to the next or previous
    // page; on the last page, dragging left reveals "Release to add page" and adds one.
    val pageShift = remember { Animatable(0f) }
    var pageTurning by remember { mutableStateOf(false) }
    // Counts page turns, so an older turn's cleanup never clears the preview of a newer one.
    // The Scroll layout keeps its own zoom, of which 1 fills the width.
    fun scrollFit(fit: String, aspect: Float = fitAspect) =
        documentFit(notebookFit(fit, classroom.paired), drawingViewportWidthPx, drawingViewportHeightPx, aspect)
    fun zoomDocument(value: Float) {
        documentZoom = value; zoom = value; documentPanX = drawingViewportWidthPx * (1f - value) / 2f
        pageListState.requestScrollToItem(safeIndex)
    }
    if (effectivePageLayout == "Scroll") key(notebook.id) {
        var lastWidth by remember { mutableIntStateOf(scrollTab?.width ?: 0) }
        var wasPaired by remember { mutableStateOf(classroom.paired) }
        LaunchedEffect(drawingViewportWidthPx) {
            val width = drawingViewportWidthPx
            if (width > 0) {
                if ((classroom.paired || wasPaired) && lastWidth > 0 && width != lastWidth)
                    documentPanX = documentPanX * width / lastWidth
                lastWidth = width
                wasPaired = classroom.paired
            }
        }
        FollowPageFit(if (drawingViewportWidthPx > 0) scrollFit(pageFit.fit, pageAspect) else null, { documentZoom }, ::zoomDocument)
    }
    fun resetZoom() { if (effectivePageLayout == "Scroll") { canvas?.flushInput(); zoomDocument(scrollFit(pageFit.fit)) } else canvas?.resetViewport() }
    @Composable fun SeamlessSetting() {
        if (effectivePageLayout == "Scroll") {
            ToolToggle(stringResource(R.string.editor_seamless), stringResource(R.string.editor_seamless_detail), seamlessReading) {
                preferences.edit().putBoolean(SEAMLESS_READING, it).apply()
            }
        }
    }
    @Composable fun FreePanSetting() {
        if (!notebook.infiniteCanvas) {
            ToolToggle(stringResource(R.string.editor_free_paper), stringResource(
                if (effectivePageLayout == "Scroll") R.string.editor_free_scroll_hint else R.string.editor_free_paper_hint
            ), freePan) { enabled ->
                canvas?.flushInput()
                freePanSetting = enabled
                preferences.edit().putBoolean("freePaperPan", enabled).apply()
                if (effectivePageLayout == "Scroll" && !enabled) documentPanX = drawingViewportWidthPx * (1f - documentZoom) / 2f
            }
        }
    }
    fun fitPage(next: String) {
        pageFit.toggle(next)
        desk.target?.takeIf { classroom.paired }?.let { side ->
            side.resetZoom()
            val view = side.view ?: return
            val height = if (view.documentZoom) side.viewportHeight else view.height
            val taller = PageFit.heightZoom(view.width, height, view.pageShape)
            if (pageFit.fit == PageFit.HEIGHT && taller > 1f) view.setZoom(taller.coerceAtMost(5f))
            return
        }
        resetZoom() // in the Single Page layout the page then follows its new usual size
        val taller = if (pageFit.fit == PageFit.HEIGHT) PageFit.heightZoom(drawingViewportWidthPx, drawingViewportHeightPx, fitAspect) else 1f
        if (taller > 1f) { if (effectivePageLayout == "Scroll") zoomDocument(taller.coerceAtMost(5f)) else canvas?.setZoom(taller) }
    }
    val pageTurnCount = remember { intArrayOf(0) }
    val minTurnPx = with(androidx.compose.ui.platform.LocalDensity.current) { 96.dp.toPx() }
    val pageTurnThresholdPx = maxOf(minTurnPx, drawingViewportWidthPx * .22f)
    // Neighbour pages are rendered ahead as full-quality snapshots, so the sliding preview matches the real page.
    val snapshotPages = effectivePageLayout == "Single Page"
    val snapshotContext = androidx.compose.ui.platform.LocalContext.current
    // Previews have the page's real shape (landscape: portrait width, centred; split screen: full width, taller), so the
    // sliding page looks like the canvas that replaces it.
    val snapshotPageWidth = if (landscapePageWidthPx > 0) landscapePageWidthPx else drawingViewportWidthPx
    val snapshotPageHeight = if (pageAspect > 0f) (snapshotPageWidth * pageAspect).toInt() else drawingViewportHeightPx
    val pendingPage = remember(page.template, page.paperColor, page.templatePictures(), notebook.pages.size) { page.blankLike() } // the page a swipe past the end adds
    val previousSnapshot by rememberPageSnapshot(if (snapshotPages) notebook.pages.getOrNull(safeIndex - 1) else null, drawingViewportWidthPx, drawingViewportHeightPx, snapshotContext.filesDir, snapshotPageWidth, snapshotPageHeight)
    val nextSnapshot by rememberPageSnapshot(if (snapshotPages) (notebook.pages.getOrNull(safeIndex + 1) ?: pendingPage) else null, drawingViewportWidthPx, drawingViewportHeightPx, snapshotContext.filesDir, snapshotPageWidth, snapshotPageHeight)
    var addingPage by remember { mutableStateOf(false) }
    var landingSnapshot by remember { mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null) }
    var lastDrag by remember { mutableStateOf(0f to 0L) }
    var dragVelocity by remember { mutableStateOf(0f) } // px per ms, negative = toward the next page
    val flickMinPx = with(androidx.compose.ui.platform.LocalDensity.current) { 24.dp.toPx() }
    // Grey gutter between two pages while they slide, so the page edges are easy to see.
    val pageGapPx = with(androidx.compose.ui.platform.LocalDensity.current) { 10.dp.toPx() }
    // Scroll layout: pulling up past the last page reveals "Release to add page", like the Single Page swipe.
    var scrollAddPull by remember { mutableFloatStateOf(0f) }
    val scrollAddThresholdPx = maxOf(with(androidx.compose.ui.platform.LocalDensity.current) { 120.dp.toPx() }, drawingViewportHeightPx * .22f)
    fun pullPastEnd(left: Float): Float {
        if (notebook.infiniteCanvas || left <= 0f || pageListState.canScrollForward) return 0f
        scrollAddPull = (scrollAddPull + left * .5f).coerceAtMost(scrollAddThresholdPx * 1.5f)
        return left
    }
    /** Moves the page list by [delta] (positive = toward later pages); past the end it pulls the add-page reveal. */
    fun scrollPages(delta: Float) {
        if (scrollAddPull > 0f && delta < 0f) {
            val back = maxOf(delta, -scrollAddPull)
            scrollAddPull += back
            if (delta - back != 0f) pageListState.dispatchRawDelta(delta - back)
            return
        }
        pullPastEnd(delta - pageListState.dispatchRawDelta(delta))
    }
    val showingPull by remember { derivedStateOf { scrollAddPull > 0f } }
    var settlingPull by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    fun releaseScrollPull(commit: Boolean): Boolean {
        settlingPull?.cancel()
        settlingPull = null
        val pull = scrollAddPull
        if (pull <= 0f) return false
        if (!commit) { scrollAddPull = 0f; return true }
        if (pull >= scrollAddThresholdPx) {
            addPage("Last Page")
            scrollAddPull = 0f
            return true
        }
        settlingPull = scope.launch { androidx.compose.animation.core.animate(pull, 0f, animationSpec = tween(220, easing = FastOutSlowInEasing)) { value, _ -> scrollAddPull = value } }
        return true
    }
    fun onPageDrag(dx: Float, released: Boolean) {
        if (pageTurning || notebook.infiniteCanvas) return
        val width = drawingViewportWidthPx.toFloat().coerceAtLeast(1f)
        val canPrevious = safeIndex > 0
        val now = System.currentTimeMillis()
        if (released && dx == 0f) {
            // A second finger or ACTION_CANCEL withdrew the turn. Do not animate under a new pinch.
            lastDrag = 0f to 0L; dragVelocity = 0f
            scope.launch { pageShift.snapTo(0f) }
            return
        }
        if (!released) {
            val (previousDx, previousTime) = lastDrag
            if (previousTime > 0L && now > previousTime) dragVelocity = dragVelocity * .4f + (dx - previousDx) / (now - previousTime) * .6f
            lastDrag = dx to now
            // Leftward is always allowed (next page or add page); rightward on the first page only stretches a little.
            val shift = if (dx < 0f || canPrevious) dx else dx * .25f
            scope.launch { pageShift.snapTo(shift.coerceIn(-width - pageGapPx, width + pageGapPx)) }
            return
        }
        val velocity = if (now - lastDrag.second < 120L) dragVelocity else 0f
        lastDrag = 0f to 0L; dragVelocity = 0f
        val atLast = safeIndex >= latestNotebook.pages.lastIndex
        // A quick flick turns the page too; on the last page, adding a page needs the full "Release to add page" pull.
        val forward = dx <= -pageTurnThresholdPx || (!atLast && dx < -flickMinPx && velocity < -.6f)
        val backward = canPrevious && (dx >= pageTurnThresholdPx || (dx > flickMinPx && velocity > .6f))
        scope.launch {
            val turn = ++pageTurnCount[0]
            pageTurning = true
            try {
                if (forward || backward) {
                    val direction = if (forward) -1f else 1f
                    canvas?.flushInput()
                    val newPage = if (forward && atLast) pendingPage.also { addingPage = true } else null
                    // Slide the current page out and the preview fully in, then swap in the real page at the same spot.
                    val remaining = (width - kotlin.math.abs(pageShift.value)) / width
                    pageShift.animateTo(direction * (width + pageGapPx), tween((140 + 200 * remaining).toInt(), easing = androidx.compose.animation.core.LinearOutSlowInEasing))
                    val target = when {
                        backward -> safeIndex - 1
                        newPage == null -> safeIndex + 1
                        else -> latestNotebook.pages.size.also { insertTemplatePage(page.template, "Last Page", navigate = false, added = newPage) }
                    }
                    landingSnapshot = if (forward) nextSnapshot else previousSnapshot
                    pageIndex = target
                    pageShift.snapTo(0f)
                    addingPage = false
                    // The new page is in place: accept the next swipe now instead of after the preview cleanup below
                    // (swipes arriving while pageTurning is set are dropped, which made quick page flipping miss turns).
                    pageTurning = false
                    delay(160) // the new canvas has drawn by now; drop the preview underneath it
                    if (pageTurnCount[0] == turn) landingSnapshot = null
                } else pageShift.animateTo(0f, androidx.compose.animation.core.spring(dampingRatio = .85f, stiffness = androidx.compose.animation.core.Spring.StiffnessMedium))
            } finally { if (pageTurnCount[0] == turn) { pageTurning = false; addingPage = false } }
        }
    }
    fun openToolPanel(name: String) {
        laser.endFor(name)
        if (notebook.infiniteCanvas && name in listOf("templates", "page layout", "page+", "pages")) { sheet = "pins"; return }
        if (mode == CanvasMode.Shape || mode == CanvasMode.Fill || mode == CanvasMode.Pan || mode == CanvasMode.Cover) {
            canvas?.flushInput(); mode = CanvasMode.Write; selectedIds = emptySet()
        }
        sheet = name
    }
    var space by remember(notebook.id) { mutableStateOf<SpaceSession?>(null) }
    SideEffect { desk.onSideMutated = { if (coach.activeSide) coach.onCanvasEdited() } }
    val coachTargetNoteId = desk.target?.noteId ?: notebook.id
    val coachTargetPageId = desk.target?.pageId ?: page.id
    val coachTargetSide = desk.target != null
    LaunchedEffect(coachTargetNoteId, coachTargetPageId, coachTargetSide) {
        coach.syncTarget(coachTargetNoteId, coachTargetPageId, coachTargetSide)
        if (desk.id == null) coach.forgetOtherPane()
    }
    fun activeCanvas() = desk.target?.view ?: canvas
    fun activeCoachPage() = desk.target?.latest() ?: page
    FollowSpaceChanges(coach, coachTargetNoteId, activeCoachPage(), coachTargetSide)
    fun cancelSpace() { space?.controller?.cancel(); space = null }
    LaunchedEffect(mode, selectedBrush, rulerOn, laser.on, showBrush, studying, focusMode, desk.picker,
        shape, zoomBox, coach.selecting, showPages, showOverviewSidebar, classroom.capture, coach.open, floatingScratchpad.visible) {
        cancelSpace()
    }
    LaunchedEffect(sheet) {
        if (space != null && sheet != null) cancelSpace()
    }
    fun beginSpace() {
        if (space != null) { cancelSpace(); return }
        sheet = null
        when {
            desk.sideActive && desk.id != null && desk.target == null -> message = "副页尚未就绪"
            classroom.capture != null || coach.selecting != null || zoomBox != null || studying || reviewing ->
                message = "请先结束选区、放大书写或复习"
            else -> space = SpaceSession.start(activeCanvas(), desk.target, { page }, coachMainOrigin, coachMainSize) { message = it }
        }
    }
    fun activeCoachOrigin() = if (coach.activeSide) coachSideOrigin else coachMainOrigin
    fun undo() {
        desk.target?.let { it.step(true); return }
        canvas?.flushInput()
        if (undoStack.isNotEmpty()) {
            canvas?.deselectObject()
            if (!coach.activeSide) coach.onCanvasEdited()
            redoStack = redoStack + page; page = undoStack.last(); undoStack = undoStack.dropLast(1); selectedIds = emptySet(); if (page.layers.none { it.id == activeLayer }) activeLayer = startLayer(page.layers); replacePage(page)
        }
    }
    fun redo() {
        desk.target?.let { it.step(false); return }
        canvas?.flushInput()
        if (redoStack.isNotEmpty()) {
            canvas?.deselectObject()
            if (!coach.activeSide) coach.onCanvasEdited()
            undoStack = (undoStack + page).takeLast(80); page = redoStack.last(); redoStack = redoStack.dropLast(1); selectedIds = emptySet(); if (page.layers.none { it.id == activeLayer }) activeLayer = startLayer(page.layers); replacePage(page)
        }
    }
    fun updateBrush(brush: BrushStyle) { brushState.update(brush); mode = CanvasMode.Write }
    fun addBrush() { brushState.add(if (selectedBrush.eraser) previousPen else selectedBrush); mode = CanvasMode.Write; showBrush = true }
    fun deleteBrush() { if (brushState.delete()) mode = CanvasMode.Write }
    fun stopRecording() {
        canvas?.flushInput()
        repository.stopRecording(notebook.id)
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val endForegroundInput by rememberUpdatedState({
        desk.secondary?.view?.flushInput()
        canvas?.flushInput()
        repository.stopRecording(notebook.id)
    })
    DisposableEffect(lifecycle, repository, notebook.id) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) endForegroundInput() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); endForegroundInput() }
    }
    DisposableEffect(savedPage.id) { onDispose { canvas?.flushInput() } }
    fun startRecording() {
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            activeAudio = null
            repository.startRecording(notebook.id, page.id, activeLayer)
            sheet = null
        }
    }
    fun nextMarkerPosition(): Pair<Float, Float> {
        val index = page.texts.count { it.kind != "plain" }
        return (.10f + (index % 2) * .45f) to (.13f + (index / 2) * .09f).coerceAtMost(.86f)
    }
    fun openEmbedded(text: InkText) {
        when (text.kind) {
            "link-note" -> { canvas?.flushInput(); onNavigateNotebook(text.target, null) }
            "link-web" -> runCatching {
                val uri = Uri.parse(webAddress(text.target) ?: text.target)
                require(uri.scheme == "http" || uri.scheme == "https")
                context.startActivity(Intent(Intent.ACTION_VIEW, uri))
            }.onFailure { message = resources.getString(R.string.editor_error_open_website) }
            "link-file" -> notebook.attachments.firstOrNull { it.id == text.target }?.let { attachment ->
                runCatching { files.openAttachment(attachment) }.onFailure { message = resources.getString(R.string.editor_error_open_file) }
            } ?: run { message = resources.getString(R.string.editor_error_file_missing) }
            "audio" -> activeAudio = notebook.attachments.firstOrNull { it.id == text.target }
                ?: run { message = resources.getString(R.string.editor_error_recording_missing); null }
        }
    }
    val microphone = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startRecording() else message = resources.getString(R.string.editor_error_microphone_permission)
    }
    val saveDocument = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri ->
        val file = pendingExportPath?.let(::File); pendingExportPath = null
        if (uri != null && file != null) scope.launch {
            busy = resources.getString(R.string.editor_busy_saving_document)
            try { withContext(Dispatchers.IO) { files.writeToUri(file, uri) } }
            catch (error: Exception) { message = error.userMessage(resources, R.string.editor_error_save_document) }
            finally { busy = null }
        }
    }
    /** One-tap silent PNG save of the active pane's current page directly into Pictures/墨学 (no SAF picker). */
    fun quickSaveCurrentPagePng() {
        if (savingQuickPng) return
        val side = desk.target
        val targetNote: Notebook
        val targetPage: NotebookPage
        val targetIdx: Int
        if (side != null) {
            side.view?.flushInput()
            val sideNote = side.note ?: return
            val sidePage = side.latest() ?: return
            targetNote = sideNote
            targetPage = sidePage
            targetIdx = side.index.coerceAtLeast(0)
        } else {
            canvas?.flushInput()
            val current = latestNotebook
            targetNote = current
            targetPage = page
            targetIdx = safeIndex
        }
        savingQuickPng = true
        scope.launch {
            try {
                val saved = withContext(Dispatchers.IO) {
                    savePagePngSilently(context, files, targetNote, targetPage, targetIdx)
                }
                AppAnalytics.event("notebook_exported", "format" to "quick_png")
                android.widget.Toast.makeText(
                    context,
                    "已保存第 ${saved.pageNumber} 页到相册（${saved.relativePath}）",
                    android.widget.Toast.LENGTH_SHORT,
                ).show()
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Exception) {
                android.widget.Toast.makeText(
                    context,
                    "保存本页失败：${error.message ?: "请检查存储权限或空间"}",
                    android.widget.Toast.LENGTH_SHORT,
                ).show()
            } finally {
                savingQuickPng = false
            }
        }
    }

    /** [only]: the pages of the PDF, in the notebook's order; null for all of them. */
    fun export(kind: String, share: Boolean = false, only: Set<String>? = null) {
        sheet = null
        canvas?.flushInput()
        val exportedPage = page
        val current = latestNotebook
        val snapshot = current.copy(pages = current.pages.map { if (it.id == exportedPage.id) exportedPage else it }.filter { only == null || it.id in only })
        if (snapshot.pages.isEmpty()) return
        scope.launch {
            busy = resources.getString(R.string.editor_busy_preparing, kind.uppercase())
            try {
                val output = withContext(Dispatchers.IO) { when (kind) {
                    "pdf" -> files.exportPdf(snapshot); "png" -> files.exportPng(snapshot, exportedPage); else -> files.exportBackup(snapshot)
                } }
                AppAnalytics.event("notebook_exported", "format" to kind)
                if (share) files.shareFile(output, when(kind) { "pdf" -> "application/pdf"; "png" -> "image/png"; else -> "application/octet-stream" })
                else { pendingExportPath = output.absolutePath; saveDocument.launch(output.name) }
            } catch (error: Exception) { message = error.userMessage(resources, R.string.editor_error_export) }
            finally { busy = null }
        }
    }
    /** An image, or a one-page PDF, is applied at once; a longer PDF first asks which page. */
    fun chooseTemplate(uri: android.net.Uri, pageId: String) {
        scope.launch {
            try {
                val count = withContext(Dispatchers.IO) { if (files.isPdf(uri)) files.pdfPageCount(uri) else 1 }
                if (count == 1) repository.importTemplate(uri, notebook.id, pageId, 0, templateForAll)
                else { importPageId = pageId; templatePdfPages = count; templatePdf = uri.toString() }
            } catch (error: kotlinx.coroutines.CancellationException) { throw error }
            catch (error: Exception) { message = error.userMessage(resources, R.string.error_import_file) }
            catch (error: OutOfMemoryError) { message = resources.getString(R.string.error_import_file) }
        }
    }
    val insertFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val target = importKind
            val destinationId = importPageId
            val destinationLayer = importLayerId
            importKind = null; importPageId = null; sheet = null
            if (target == "template" && destinationId != null) chooseTemplate(uri, destinationId)
            else if (target != null) repository.importIntoNotebook(uri, notebook.id, target, destinationId, destinationLayer,
                if (target == "image") stickerDrop(canvas, notebook.infiniteCanvas, pageAspect) else null)
        }
    }
    // Take photo: the camera writes a file, which is shrunk off the main thread and then imported like any picture.
    val takePhoto = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { taken ->
        val destinationId = importPageId
        val destinationLayer = importLayerId
        val wanted = importKind == "photo"
        importKind = null; importPageId = null
        if (taken && wanted) scope.launch {
            val photo = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { CameraCapture.compressed(context) }
            // Half the page wide, in the middle of what's on screen (like a dragged-in picture), not the whole page.
            // ImageDrop takes the page's width / height; the canvas reports height / width.
            val pageShape = if (notebook.infiniteCanvas) 1.6f else canvas?.pageAspect?.takeIf { it > 0f } ?: pageAspect.takeIf { it > 0f } ?: 1.6f
            if (photo != null) repository.importIntoNotebook(photo, notebook.id, "image", destinationId, destinationLayer,
                stickerDrop(canvas, notebook.infiniteCanvas, pageShape))
            else message = resources.getString(R.string.editor_error_camera)
        }
    }
    val importNotice = repository.editorImportNotice
    LaunchedEffect(importNotice?.token, notebook.id) {
        if (importNotice != null && importNotice.notebookId == notebook.id) {
            if (importNotice.kind == "pdf" || importNotice.kind == "page-image") pageIndex = latestNotebook.pages.indexOfFirst { it.id == importNotice.pageId }.coerceAtLeast(0)
            if (importNotice.kind == "template" && importNotice.previousPage == null) { undoStack = emptyList(); redoStack = emptyList() } // applied to all pages
            if (importNotice.kind in listOf("image", "template") && importNotice.pageId == page.id && importNotice.previousPage != null) {
                undoStack = (undoStack + importNotice.previousPage).takeLast(80)
                redoStack = emptyList()
            }
            // A dropped image is selected in the current tool, like a new sticker: drag to move, handles to resize and rotate.
            if (importNotice.kind == "image" && importNotice.pageId == page.id) importNotice.selectImageIds.lastOrNull()?.let { id ->
                selectedBlockId = null; sheet = null; canvas?.post { canvas?.selectObject(id, isText = false) }
            }
            if (importNotice.skippedPages > 0) message = resources.getString(R.string.editor_template_skipped, importNotice.skippedPages)
            repository.consumeEditorImport(importNotice.token)
        }
    }
    // The page manager's cards can keep an earlier composition's functions (function references compare equal), so these
    // read only live state: [latestNotebook] and [pageIndex]. Ink is flushed into the notebook before the manager opens.
    fun openPageId(note: Notebook) = note.pages[pageIndex.coerceIn(0, note.pages.lastIndex)].id
    /** Saves a new page order or an inserted page, and opens the page [open]. */
    fun changePages(changed: Notebook, open: String) {
        latestOnChange(changed.copy(updatedAt = System.currentTimeMillis()))
        pageIndex = changed.pages.indexOfFirst { it.id == open }.coerceAtLeast(0)
    }
    /** Moves a page to position [to] (the page manager's drag and Move earlier/later); the open page stays open. */
    fun movePage(id: String, to: Int) {
        val current = latestNotebook
        val moved = current.withPageMoved(id, to)
        if (moved !== current) changePages(moved, openPageId(current))
    }
    fun pageAction(id: String, action: String) {
        val current = latestNotebook
        if (current.infiniteCanvas) { sheet = "pins"; return }
        val index = current.pages.indexOfFirst { it.id == id }
        if (index < 0) return
        val target = current.pages[index]
        when (action) {
            "outline" -> { actionPageId = id; draft = target.outline; sheet = "outline" }
            "delete" -> { if (current.pages.size > 1) { actionPageId = id; sheet = "delete page" } }
            "duplicate" -> {
                val copied = target.copy(id = UUID.randomUUID().toString(), strokes = target.strokes.map { it.copy(id = UUID.randomUUID().toString()) }, texts = target.texts.map { it.copy(id = UUID.randomUUID().toString()) }, images = target.images.map { it.copy(id = UUID.randomUUID().toString()) })
                changePages(current.withPageInserted(index + 1, copied), copied.id)
            }
            "move-up" -> movePage(id, index - 1)
            "move-down" -> movePage(id, index + 1)
            // The new page has the paper of the page it is added next to, and becomes the open one, as with Add page.
            "insert-before", "insert-after" -> {
                val added = target.blankLike()
                changePages(current.withPageInserted(if (action == "insert-before") index else index + 1, added), added.id)
            }
        }
    }
    fun editableLayer(id: String) = page.layers.any { it.id == id && it.visible && !it.locked }
    fun requireEditableLayer(): Boolean {
        if (editableLayer(activeLayer)) return true
        message = resources.getString(R.string.editor_error_choose_layer); return false
    }
    fun dropImage(uri: android.net.Uri, pageId: String, point: Offset, pageAspect: Float): Boolean {
        if (!requireEditableLayer()) return false
        repository.importIntoNotebook(uri, notebook.id, "image", pageId, activeLayer, ImageDrop(point.x, point.y, pageAspect,
            resolveVisiblePaperViewport(canvas, notebook.infiniteCanvas, 1f / pageAspect).copy(pageShape = 1f / pageAspect)))
        return true
    }
    /** A page-normalised rectangle of [width] centred on the current view; [aspect] is on-screen height / width. */
    fun placeBlock(width: Float, aspect: Float): android.graphics.RectF {
        val cw = (canvas?.width ?: 1).coerceAtLeast(1).toFloat()
        val documentHeight = if (notebook.infiniteCanvas) cw * 1.6f else cw * (canvas?.pageAspect ?: 1f)
        val height = (width * cw * aspect / documentHeight).coerceIn(.04f, 1f)
        var x = viewportCenterX - width / 2f; var y = viewportCenterY - height / 2f
        if (!notebook.infiniteCanvas) { x = x.coerceIn(0f, (1f - width).coerceAtLeast(0f)); y = y.coerceIn(0f, (1f - height).coerceAtLeast(0f)) }
        return android.graphics.RectF(x, y, x + width, y + height)
    }
    /** A z just in front of the active layer's items under the ink, so a new sticker or note lands on top of them. */
    fun frontUnderInk(): Float = PageOrder.objects(page, activeLayer).map { PageOrder.z(it) }.filter { it < PageOrder.INK }.maxOrNull()
        ?.let { (it + PageOrder.INK) / 2f } ?: 0f
    fun addBlock(added: InkBlock) {
        canvas?.flushInput()
        val block = added.copy(z = frontUnderInk())
        applyPage(page.copy(blocks = page.blocks + block)); selectedBlockId = block.id; selectedIds = emptySet(); sheet = null
        // Tables open in Arrange mode for cell editing; sticky notes stay selected in the current tool, like a new shape.
        if (block.kind == InkBlock.Table) mode = CanvasMode.Objects else canvas?.selectBlock(block.id)
    }
    fun updateBlock(change: (InkBlock) -> InkBlock) { applyPage(page.copy(blocks = page.blocks.map { if (it.id == selectedBlockId) change(it) else it })) }
    fun addTable() {
        if (!requireEditableLayer()) return
        val box = placeBlock(.62f, tableDraft.rows * .5f / tableDraft.columns)
        addBlock(newTable(tableDraft, box.left, box.top, box.width(), box.height(), activeLayer))
    }
    /** Cover mode: drag boxes over what to hide; a pen, Done or another tool ends it. */
    fun showCard(id: String) {
        val index = latestNotebook.pages.indexOfFirst { p -> p.blocks.any { it.id == id } }
        if (index >= 0 && index != pageIndex) { canvas?.flushInput(); pageIndex = index }
    }
    fun startReview(due: List<String>) {
        canvas?.flushInput(); laser.on = false; selectedIds = emptySet()
        if (mode == CanvasMode.Cover) mode = CanvasMode.Write
        reviewQueue = due; reviewTotal = due.size; reviewAsked = 1; reviewing = true
        studying = true; revealedCovers = emptyList(); sheet = null
        showCard(due.first())
    }
    fun endReview() {
        reviewing = false; reviewQueue = emptyList(); studying = false; revealedCovers = emptyList()
    }
    /** Saves the card's next review without an undo step: a rating is not an edit of the page. */
    fun setCoverReview(id: String, review: String) {
        val owner = latestNotebook.pages.firstOrNull { p -> p.blocks.any { it.id == id } } ?: return
        val base = if (owner.id == page.id) page else owner
        val updated = base.copy(blocks = base.blocks.map { if (it.id == id) it.copy(review = review) else it })
        if (owner.id == page.id) page = updated
        replacePage(updated)
    }
    fun gradeCard(grade: SpacedRepetition.Grade) {
        val id = reviewQueue.firstOrNull() ?: return
        val today = studyToday()
        val block = latestNotebook.pages.firstNotNullOfOrNull { p -> p.blocks.firstOrNull { it.id == id } }
        if (block != null) setCoverReview(id, SpacedRepetition.encode(SpacedRepetition.next(SpacedRepetition.decode(block.review), grade, today)))
        // Again asks the card once more at the end of this session.
        reviewQueue = reviewQueue.drop(1) + if (grade == SpacedRepetition.Grade.Again && block != null) listOf(id) else emptyList()
        if (grade == SpacedRepetition.Grade.Again) reviewTotal += 1
        revealedCovers = emptyList()
        reviewQueue.firstOrNull()?.let { reviewAsked += 1; showCard(it) }
    }
    fun startCovering() {
        if (!requireEditableLayer()) return
        canvas?.flushInput(); laser.on = false; studying = false; reviewing = false; reviewQueue = emptyList(); selectedIds = emptySet()
        if (selectedBrush.eraser) selectedBrush = previousPen
        mode = CanvasMode.Cover; sheet = null
    }
    /** A code block: a sticky note drawn as code (monospace, line numbers, colours), opened in its panel to type. */
    fun addCodeBlock(text: String = "") {
        if (!requireEditableLayer()) return
        val box = placeBlock(.6f, .45f)
        val note = newSticky(box.left, box.top, box.width(), box.height(), activeLayer).copy(code = true, fill = CodeFill, text = text, textSize = 12f)
        addBlock(note); sheet = "note"
    }
    fun addStickyNote() {
        laser.endFor("sticky")
        if (!requireEditableLayer()) return
        val box = placeBlock(.3f, .85f)
        val note = newSticky(box.left, box.top, box.width(), box.height(), activeLayer)
        // The note opens in its panel with the keyboard up: text, colour and size in one place.
        addBlock(note); sheet = "note"
    }
    /**
     * Places [stamp] as one editable shape stroke in the middle of the view, a third of the visible width across, in the
     * pen's colour (light on dark paper), and selects it so it can be moved and resized at once.
     */
    fun addStamp(stamp: Stamps.Stamp) {
        if (!requireEditableLayer()) return
        val view = canvas ?: return
        val pageWidth = view.width.toFloat().coerceAtLeast(1f)
        val pageHeight = if (notebook.infiniteCanvas) pageWidth * 1.6f else pageWidth * view.pageAspect
        val size = pageWidth / view.zoom.coerceAtLeast(.01f) * .34f
        val line = Stamps.placed(stamp, viewportCenterX, viewportCenterY, size, pageWidth, pageHeight)
        if (line.size < 6) return
        val pen = selectedBrush.takeIf { !it.eraser && !it.name.contains("Highlight", ignoreCase = true) }?.color ?: DiagramInk
        val colour = PagePaper.inkOn(page.paperColor, pen)
        val points = (0 until line.size / 3).map { InkPoint(line[it * 3], line[it * 3 + 1], line[it * 3 + 2]) }
        val stroke = InkStroke("Fineliner", colour, 2.2f, points, layerId = activeLayer, engine = "shape-v1")
        canvas?.flushInput()
        applyPage(page.copy(strokes = page.strokes + stroke))
        recentStamps = Stamps.withRecent(recentStamps, stamp.id)
        preferences.edit().putString("recentStamps", recentStamps.joinToString(",")).apply()
        // The canvas keeps its own object selection (a sticker just placed): let it go, or two selections show at once.
        canvas?.deselectObject()
        sheet = null; selectedBlockId = null; selectedObjectId = null
        mode = CanvasMode.Lasso; selectedIds = setOf(stroke.id)
    }
    fun addSticker(emoji: String) {
        if (!requireEditableLayer()) return
        val box = placeBlock(.2f, 1f)
        val layer = activeLayer
        scope.launch {
            // Rendering and writing the PNG is file I/O: keep it off the main thread.
            // A diagram's lines are drawn light on dark paper, as the default ink is.
            val ink = if (PagePaper.dark(page.paperColor)) DiagramInkOnDark else DiagramInk
            val file = try { withContext(Dispatchers.IO) { renderStickerFile(context, emoji, ink) } }
                catch (error: kotlinx.coroutines.CancellationException) { throw error }
                catch (_: Exception) { message = resources.getString(R.string.editor_error_sticker); return@launch }
            canvas?.flushInput()
            val sticker = InkImage(path = file.absolutePath, x = box.left, y = box.top, width = box.width(), height = box.height(), layerId = layer, z = frontUnderInk())
            applyPage(page.copy(images = page.images + sticker))
            // Selected right away in the current tool, like a new shape: drag to move, handles to resize.
            selectedBlockId = null; sheet = null; canvas?.selectObject(sticker.id, isText = false)
        }
    }
    fun selectEraser() {
        activeCanvas()?.flushInput(); showBrush = false; selectedIds = emptySet()
        desk.secondary?.selected = emptySet()
        if (!selectedBrush.eraser) previousPen = selectedBrush
        selectedBrush = brushes.last(); mode = CanvasMode.Write
    }
    // The pen's buttons (Settings → Gestures → Pen buttons): a click runs an action, keys with the pen away turn pages.
    var currentTool by remember(notebook.id) { mutableStateOf(selectedBrush to mode) }
    var previousTool by remember(notebook.id) { mutableStateOf<Pair<BrushStyle, CanvasMode>?>(null) }
    LaunchedEffect(selectedBrush, mode) { val now = selectedBrush to mode; if (now != currentTool) { previousTool = currentTool; currentTool = now } }
    fun penButton(action: PenClickAction) {
        when (action) {
            PenClickAction.None -> Unit
            // From the eraser, the laser or any other tool that isn't a pen, the button goes to the pen; from a pen, to the eraser.
            PenClickAction.SwitchEraser -> if (selectedBrush.eraser || laser.on || mode != CanvasMode.Write) {
                activeCanvas()?.flushInput(); laser.on = false; if (selectedBrush.eraser) selectedBrush = previousPen; mode = CanvasMode.Write
            } else selectEraser()
            PenClickAction.PreviousTool -> previousTool?.let { (brush, toolMode) -> activeCanvas()?.flushInput(); laser.on = false; selectedBrush = brush; mode = toolMode }
            PenClickAction.Lasso -> { activeCanvas()?.flushInput(); laser.on = false; mode = if (mode == CanvasMode.Lasso) CanvasMode.Write else CanvasMode.Lasso }
            PenClickAction.Undo -> undo()
            PenClickAction.Redo -> redo()
            PenClickAction.PenPicker -> showBrush = true
        }
    }
    val shortcuts = TapShortcuts(tapBindings) { paneId, action ->
        if (paneId == MAIN_PANE_ID || desk.paneById(paneId)?.editor != null) {
            desk.activatePane(paneId)
            penButton(action)
            if (action == PenClickAction.Undo) message = "撤销"
            if (action == PenClickAction.Redo) message = "重做"
        }
    }
    fun penAway(action: PenAwayAction) {
        if (action == PenAwayAction.CoachHint) {
            val targetView = activeCanvas()
            if (coach.canTriggerFromPen(targetView?.writing == true, classroom.capture != null)) {
                coach.trigger(InkAction.HINT, activeCoachPage(), targetView, activeCoachOrigin(), scope)
            }
            return
        }
        if(action == PenAwayAction.Question) {
            activeCanvas()?.flushInput()
            desk.captureSide = desk.target != null
            classroom.capture = if(classroom.capture==null) QuestionShape.Rect else null
            return
        }
        if (classroom.capture != null || coach.selecting != null) return
        val target = when (action) { PenAwayAction.NextPage -> safeIndex + 1; PenAwayAction.PreviousPage -> safeIndex - 1; else -> null }
        if (target != null) desk.target?.let { it.turn(desk,target-safeIndex); return }
        if (action.click != null) penButton(action.click)
        else if (target != null && !notebook.infiniteCanvas && target in notebook.pages.indices) { canvas?.flushInput(); pageIndex = target }
    }
    val penAwayHandler by rememberUpdatedState<(PenKey) -> Boolean> { key -> penAway(penButtons.awayAction(key)); true }
    DisposableEffect(notebook.id, page.id, penButtons, desk.target?.pageId) {
        val handler = PenShortcut(penButtons.f21DoubleClick != PenAwayAction.None) { penAwayHandler(it) }
        PenAwayKeys.handler = handler
        onDispose { handler.cancel(); if (PenAwayKeys.handler === handler) PenAwayKeys.handler = null }
    }
    fun deleteSelection() {
        canvas?.flushInput()
        applyPage(page.copy(strokes = page.strokes.filterNot { it.id in selectedIds && editableLayer(it.layerId) })); selectedIds = emptySet()
    }
    fun transformSelection(scale: Float = 1f, rotation: Float = 0f, flipX: Boolean = false, flipY: Boolean = false) {
        canvas?.flushInput()
        val ids = page.strokes.filter { it.id in selectedIds && editableLayer(it.layerId) }.map { it.id }.toSet()
        applyPage(page.copy(strokes = InkSelection.transform(page.strokes, ids, scale, rotation, flipX, flipY, unbounded = notebook.infiniteCanvas)))
    }
    /** Rotates or mirrors the selected image or plain text box. */
    fun transformObject(rotation: Float = 0f, flipX: Boolean = false, flipY: Boolean = false) {
        canvas?.flushInput()
        val id = selectedObjectId ?: return
        fun turned(current: Float) = ((current + rotation) % 360f + 360f) % 360f
        applyPage(page.copy(
            texts = page.texts.map { if (it.id == id && it.kind == "plain" && editableLayer(it.layerId)) it.copy(rotation = turned(it.rotation), flipX = it.flipX != flipX, flipY = it.flipY != flipY) else it },
            images = page.images.map { if (it.id == id && editableLayer(it.layerId)) it.copy(rotation = turned(it.rotation), flipX = it.flipX != flipX, flipY = it.flipY != flipY) else it }))
    }
    fun bindPaste(view: InkCanvasView, id: String, side: DeskPage? = null) {
        view.paperTouch.secondary = side != null
        view.bindPaperPaste(scope, files, id,
            local = { if (clipboard.isNotEmpty()) ObjectClipboard(strokes = clipboard)
                else objectClipboard.forPageShape(copiedPageShape, view.pageShape) },
            current = {
                if (side != null) side.latest()?.takeIf { desk.target === side && side.view === view }
                else page.takeIf { canvas === view && desk.target == null && latestNotebook.pages.getOrNull(pageIndex)?.id == id }
            },
            save = { updated -> if (side != null) side.applyPage { updated } else applyPage(updated) })
    }
    fun paste() {
        canvas?.flushInput()
        val layer = page.layers.firstOrNull { it.id == activeLayer }
        if (layer?.locked == true || layer?.visible == false) { message = resources.getString(R.string.editor_error_choose_layer); return }
        if (!objectClipboard.isEmpty()) {
            val copies = objectClipboard.forPageShape(copiedPageShape, canvas?.pageShape ?: copiedPageShape)
                .pasted(activeLayer, frontUnderInk(), notebook.infiniteCanvas)
            applyPage(page.copy(images = page.images + copies.images, texts = page.texts + copies.texts, strokes = page.strokes + copies.strokes, blocks = page.blocks + copies.blocks))
            // Several pieces stay together as a group; one is selected on its own, ready to move, resize or rotate.
            if (copies.size > 1) {
                selectedIds = emptySet(); mode = CanvasMode.Lasso
                val members = GroupMembers(copies.strokes.map { it.id }.toSet(), copies.texts.map { it.id }.toSet(), copies.images.map { it.id }.toSet(), copies.blocks.map { it.id }.toSet())
                canvas?.post { canvas?.selectGroupIds(members) }
                return
            }
            val last = copies.texts.lastOrNull()?.let { it.id to true } ?: copies.images.lastOrNull()?.let { it.id to false }
            last?.let { (id, isText) -> selectedIds = emptySet(); canvas?.post { canvas?.selectObject(id, isText) } }
            return
        }
        val points = clipboard.flatMap { it.points }
        if (points.isEmpty()) return
        val dx = if (notebook.infiniteCanvas) .03f else minOf(.03f, 1f - points.maxOf { it.x }).coerceAtLeast(0f)
        val dy = if (notebook.infiniteCanvas) .03f else minOf(.03f, 1f - points.maxOf { it.y }).coerceAtLeast(0f)
        val copies = clipboard.map { it.copy(id = UUID.randomUUID().toString(), layerId = activeLayer, points = it.points.map { p -> p.copy(x = p.x + dx, y = p.y + dy) }) }
        applyPage(page.copy(strokes = page.strokes + copies)); selectedIds = copies.map { it.id }.toSet(); mode = CanvasMode.Lasso
    }
    val assist = rememberNoteAssist(web, files, NoteHost(note = { latestNotebook }, page = { page }, canvas = { canvas }, editable = ::editableLayer,
        layer = { if (requireEditableLayer()) activeLayer else null }, apply = ::applyPage,
        importPicture = { uri ->
            // As a photo that was just taken: half the page wide, in the middle of what's on screen.
            val pageShape = if (notebook.infiniteCanvas) 1.6f else canvas?.pageAspect?.takeIf { it > 0f } ?: pageAspect.takeIf { it > 0f } ?: 1.6f
            repository.importIntoNotebook(uri, notebook.id, "image", page.id, activeLayer, stickerDrop(canvas, notebook.infiniteCanvas, pageShape))
        }, say = { message = it }, busy = { busy = it }, written = { beautifyHandled += it }))
    /** Actions from the bar next to a selection that need the editor (clipboard, text editing, the full menu). */
    fun handleCanvasAction(action: CanvasAction) {
        when (action) {
            CanvasAction.Copy, CanvasAction.Cut -> if (canvas?.hasGroupSelection == true) {
                canvas?.groupItems()?.let { items ->
                    copiedPageShape = canvas?.pageShape ?: 0f
                    objectClipboard = ObjectClipboard(items.images, items.texts, items.strokes, items.blocks); clipboard = emptyList()
                    if (action == CanvasAction.Cut) { canvas?.flushInput(); canvas?.runGroupAction(CanvasAction.Delete) }
                }
            } else if (selectedObjectId != null) {
                // A selected picture or text box.
                val id = selectedObjectId
                val image = page.images.firstOrNull { it.id == id && editableLayer(it.layerId) }
                val text = page.texts.firstOrNull { it.id == id && editableLayer(it.layerId) }
                if (image != null || text != null) {
                    copiedPageShape = canvas?.pageShape ?: 0f
                    objectClipboard = ObjectClipboard(listOfNotNull(image), listOfNotNull(text)); clipboard = emptyList()
                    if (action == CanvasAction.Cut) {
                        canvas?.flushInput()
                        applyPage(page.copy(images = page.images.filterNot { it.id == id }, texts = page.texts.filterNot { it.id == id }))
                        canvas?.deselectObject(); selectedObjectId = null
                    }
                }
            } else {
                clipboard = page.strokes.filter { it.id in selectedIds && editableLayer(it.layerId) }; objectClipboard = ObjectClipboard()
                if (action == CanvasAction.Cut) { canvas?.flushInput(); deleteSelection() }
            }
            CanvasAction.Paste -> paste()
            CanvasAction.Fill -> sheet = when (page.blocks.firstOrNull { it.id == selectedBlockId }?.kind) {
                InkBlock.Sticky -> "note"; InkBlock.Table -> "table style"; else -> "selection style" }
            CanvasAction.Arrange -> sheet = "arrange"
            CanvasAction.More -> sheet = "selection"
            CanvasAction.SearchWeb -> page.texts.firstOrNull { it.id == selectedObjectId }?.let { assist.searchText(it.text) }
            CanvasAction.Connector, CanvasAction.Words -> openConnectSheet(connectSheet, action, selectedIds)
            CanvasAction.ToText -> { canvas?.flushInput(); sheet = "to text" }
            CanvasAction.Edit -> if (page.blocks.any { it.id == selectedBlockId && it.kind == InkBlock.Table }) sheet = "table"
                else page.blocks.firstOrNull { it.id == selectedBlockId && it.kind == InkBlock.Sticky }?.let { sheet = "note" }
                ?: page.texts.firstOrNull { it.id == selectedObjectId && it.kind == "plain" }?.let { editingTextId = it.id; draft = it.text; sheet = "edit text" }
            else -> Unit
        }
    }
    ConnectSheets(connectSheet, page, { canvas }, { message = it }, ::pickPageColor)
    if (sheet == "pressure") PressureDialog(threshold, profileName, pressureCurveEnabled, pressureCurve,
        velocityCurveEnabled, velocityCurve, tiltCurveEnabled, tiltCurve,
        onProfile = { profileName = it.name; threshold = it.threshold },
        onThreshold = { threshold = it; profileName = pressureProfiles.firstOrNull { p -> abs(p.threshold - it) < .005f }?.name ?: "Custom" },
        onPressureEnabled = { pressureCurveEnabled = it }, onPressureCurve = { pressureCurve = it },
        onVelocityEnabled = { velocityCurveEnabled = it }, onVelocityCurve = { velocityCurve = it },
        onTiltEnabled = { tiltCurveEnabled = it }, onTiltCurve = { tiltCurve = it },
        onDismiss = { sheet = null })

    val dialog = sheet
    /** Every tool the bar can hold; with [all], also the ones the person has not put on it (shown under More). */
    fun railItems(all: Boolean): List<RailItem> {
        fun has(id: String) = all || id in toolbarTools
        return buildList {
            if (has("Template") && !notebook.infiniteCanvas) add(RailItem("Template") { InkRailButton(InkIcon.Template, stringResource(R.string.editor_rail_template), { openToolPanel("templates") }) })
            if (notebook.infiniteCanvas) add(RailItem("Paper") { InkRailButton(InkIcon.Template, stringResource(R.string.editor_rail_paper), { sheet = "paper" }) })
            if (notebook.infiniteCanvas) add(RailItem("Pins") { InkRailButton(InkIcon.Tag, stringResource(R.string.editor_rail_pins), { sheet = "pins" }) })
            if (notebook.infiniteCanvas) add(RailItem("Pan") { InkRailButton(InkIcon.Hand, stringResource(R.string.editor_rail_pan), { canvas?.flushInput(); mode = if (mode == CanvasMode.Pan) CanvasMode.Write else CanvasMode.Pan }, mode == CanvasMode.Pan) })
            if (has("Layers")) add(RailItem("Layers") { InkRailButton(InkIcon.Layers, stringResource(R.string.editor_rail_layers), { openToolPanel("layers") }) })
            if (has("Shapes")) add(RailItem("Shapes") { InkRailButton(InkIcon.Shapes, stringResource(R.string.editor_rail_shapes), { canvas?.flushInput(); laser.endFor("shapes"); mode = CanvasMode.Shape; if (selectedBrush.eraser) selectedBrush = previousPen; selectedIds = emptySet(); sheet = "shapes" }, mode == CanvasMode.Shape) })
            if (has("Lasso")) add(RailItem("Lasso") { InkRailButton(InkIcon.Lasso, stringResource(R.string.editor_rail_lasso), {
                    canvas?.flushInput(); laser.endFor("lasso")
                    if (mode == CanvasMode.Lasso) sheet = "lasso" else { mode = CanvasMode.Lasso; selectedIds = emptySet() }
                }, mode == CanvasMode.Lasso) })
            if (has("Fill")) add(RailItem("Fill") { InkRailButton(InkIcon.Fill, stringResource(R.string.editor_rail_fill), { canvas?.flushInput(); laser.endFor("fill"); mode = CanvasMode.Fill; if (selectedIds.isNotEmpty()) sheet = "selection style" else sheet = "fill" }, mode == CanvasMode.Fill) })
            if (has("Laser")) add(RailItem("Laser") { LaserButton(laser, { canvas?.flushInput(); sheet = null; showBrush = false }) })
            if (has("Beautify")) add(RailItem("Beautify") { BeautifyButton(beautify, ::setBeautify, beautifyInk, ::setBeautifyInk, beautifySize, ::setBeautifySize) })
            if (has("Pressure")) add(RailItem("Pressure") { InkRailButton(InkIcon.Pressure, stringResource(R.string.editor_rail_pressure), { openToolPanel("pressure") }) })
            if (has("Gestures")) add(RailItem("Gestures") { InkRailButton(InkIcon.Hand, stringResource(R.string.editor_rail_gestures), { openToolPanel("gestures") }) })
            if (has("Table")) add(RailItem("Table") { InkRailButton(InkIcon.Table, stringResource(R.string.editor_rail_table), { openToolPanel("table") }) })
            if (has("Stickers")) add(RailItem("Stickers") { InkRailButton(InkIcon.Sticker, stringResource(R.string.editor_rail_stickers), { openToolPanel("stickers") }) })
            if (has("Sticky")) add(RailItem("Sticky") { InkRailButton(InkIcon.Sticky, stringResource(R.string.editor_rail_sticky), { addStickyNote() }) })
            if (has("Timer")) add(RailItem("Timer") { InkRailButton(InkIcon.Timer, stringResource(R.string.timer_title), { openToolPanel("timer") }, timerPlan.isNotEmpty()) })
            if (has("Stamps")) add(RailItem("Stamps") { InkRailButton(InkIcon.Stamp, stringResource(R.string.editor_rail_stamps), { openToolPanel("stamps") }, sheet == "stamps") })
            if (has("Study")) add(RailItem("Study") { InkRailButton(InkIcon.Study, stringResource(R.string.editor_rail_study), { openToolPanel("study") }, studying || mode == CanvasMode.Cover) })
            if (has("Ruler")) add(RailItem("Ruler") { InkRailButton(InkIcon.Ruler, stringResource(R.string.editor_rail_ruler), { canvas?.flushInput(); rulerOn = !rulerOn }, rulerOn) })
            if (has("Zoom")) add(RailItem("Zoom") { InkRailButton(InkIcon.Zoom, "${((desk.target?.zoom ?: zoom) * 100).toInt()}%", { openToolPanel("zoom") }, mode == CanvasMode.Pan) })
            if (has("Page layout") && !notebook.infiniteCanvas) add(RailItem("Page layout") { InkRailButton(InkIcon.Pages, stringResource(R.string.editor_tool_page_layout), { openToolPanel("page layout") }) })
            if (has("Text")) add(RailItem("Text") { InkRailButton(InkIcon.Text, stringResource(R.string.editor_rail_text), { openToolPanel("text") }) })
            if (has("Insert")) add(RailItem("Insert") { InkRailButton(InkIcon.Insert, stringResource(R.string.editor_rail_insert), { openToolPanel("insert") }) })
            if (has("Web")) add(RailItem("Web") { InkRailButton(InkIcon.Web, stringResource(R.string.web_tool), { canvas?.flushInput(); sheet = null; if (web.open) web.close() else web.show() }, web.open) })
            if (has("Pages") && !notebook.infiniteCanvas) add(RailItem("Pages") { InkRailButton(InkIcon.PageGrid, stringResource(R.string.tools_tool_pages), { canvas?.flushInput(); showPages = true }) })
            if (has("Page +") && !notebook.infiniteCanvas) add(RailItem("Page +") { InkRailButton(InkIcon.AddPage, stringResource(R.string.editor_rail_page_add), { openToolPanel("page+") }) })
            if (has("SavePage")) add(RailItem("SavePage") { InkRailButton(InkIcon.SavePage, "存本页", ::quickSaveCurrentPagePng, selected = savingQuickPng) })
            if (has("Share")) add(RailItem("Share") { InkRailButton(InkIcon.Share, stringResource(R.string.editor_rail_share), { openToolPanel("share & export") }) })
        }
    }
    if (dialog != null && dialog !in listOf("pressure", "image", "pdf", "attachment")) {
        ToolDialog(if (dialog == "note" && page.blocks.firstOrNull { it.id == selectedBlockId }?.code == true) stringResource(R.string.editor_code_block) else editorSheetTitle(dialog), { sheet = null },
            expanded = dialog == "shapes", flush = dialog == "templates",
            // Stickers and stamps keep one size whichever tab is open (a short tab no longer shrinks the dialog).
            fixedHeight = if (dialog == "stickers" || dialog == "stamps") 520.dp else null,
            footer = if (dialog == "shapes") { {
                Button(onClick = { canvas?.flushInput(); mode = CanvasMode.Shape; if (selectedBrush.eraser) selectedBrush = previousPen; selectedIds = emptySet(); sheet = null }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)) { Text(stringResource(R.string.editor_draw_shape)) }
            } } else null, tag = when (dialog) { "edit text" -> "Text box"; "to text" -> "Convert to text"; "tags" -> "Tags"; "outline" -> "Page outline"; else -> dialog.replaceFirstChar { it.uppercase() } }) {
            when (dialog) {
                "paper" -> {
                    val paper = com.allient.folio.InfinitePaper.parse(page.template) ?: com.allient.folio.InfinitePaper("blank")
                    fun set(next: com.allient.folio.InfinitePaper) { canvas?.flushInput(); applyPage(page.copy(template = next.template)) }
                    Text(stringResource(R.string.editor_paper_pattern), fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        com.allient.folio.InfinitePaper.patterns.forEach { (id, label) ->
                            androidx.compose.material3.FilterChip(selected = paper.pattern == id, onClick = { set(paper.copy(pattern = id)) }, label = { Text(com.allient.folio.infinitePaperPatternName(id).removeSuffix(" paper"), fontSize = 12.sp) })
                        }
                    }
                    Text(stringResource(R.string.editor_paper_background), fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    PaperColourSelect("paper-colour", stringResource(R.string.editor_paper_background), paper.color) { set(paper.copy(color = it)) }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.editor_paper_spacing, paper.spacing), fontSize = 13.sp, fontWeight = FontWeight.Medium, modifier = Modifier.width(88.dp))
                        androidx.compose.material3.Slider(paper.spacing.toFloat(), { set(paper.copy(spacing = it.roundToInt().coerceIn(1, 8))) }, Modifier.weight(1f), enabled = paper.pattern != "blank", valueRange = 1f..8f, steps = 6)
                    }
                }
                "table" -> TableSheet(tableDraft, { tableDraft = it }, ::addTable)
                "stickers" -> StickerSheet(HomePreferencesStore.profession(context), ::addSticker)
                "pins" -> {
                    Text(stringResource(R.string.editor_pins_intro), fontSize = 12.sp, color = ChromeMuted)
                    Text(stringResource(R.string.editor_pins_help), fontSize = 12.sp)
                    TextButton(onClick = { pendingPin = Offset(viewportCenterX, viewportCenterY); editingPin = null; pinName = resources.getString(R.string.editor_pin_default_name, notebook.pins.size + 1) }) { Text(stringResource(R.string.editor_pin_current_view)) }
                    notebook.pins.forEach { pin ->
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            InkSymbol(InkIcon.Tag)
                            Text(pin.name, Modifier.weight(1f).clickable { canvas?.jumpTo(pin.x, pin.y, pin.zoom); sheet = null }.padding(12.dp), fontSize = 13.sp)
                            Box {
                                InkToolButton(InkIcon.More, stringResource(R.string.editor_pin_options, pin.name), { pinMenu = pin.id }, tag = english.getString(R.string.editor_pin_options, pin.name))
                                DropdownMenu(pinMenu == pin.id, { pinMenu = null }, modifier = Modifier.penPressureFilter()) {
                                    DropdownMenuItem(text = { Text(stringResource(R.string.editor_rename)) }, onClick = { editingPin = pin; pinName = pin.name; pendingPin = Offset(pin.x, pin.y); pinMenu = null })
                                    DropdownMenuItem(text = { Text(stringResource(R.string.editor_delete)) }, onClick = { latestOnChange(latestNotebook.copy(pins = latestNotebook.pins.filterNot { it.id == pin.id }, updatedAt = System.currentTimeMillis())); pinMenu = null })
                                }
                            }
                        }
                        HorizontalDivider(color = ChromeLine)
                    }
                    Text(pluralStringResource(R.plurals.editor_pin_count, notebook.pins.size, notebook.pins.size), fontSize = 11.sp, color = ChromeMuted)
                }
                "templates" -> {
                    var applyAll by rememberSaveable { mutableStateOf(false) }
                    val recentTemplates = notebook.pages.asReversed().map { it.template }.distinct().take(8)
                    TemplatesPanel(page, notebook, templateCategory, { templateCategory = it }, recentTemplates, ownFlow, applyAll, { applyAll = it },
                        onColour = { id ->
                            val stored = PagePaper.stored(id)
                            if (applyAll) changeAllPages { it.copy(paperColor = stored) }
                            else { canvas?.flushInput(); applyPage(page.copy(paperColor = stored)) }
                        },
                        onBuiltIn = { id ->
                            if (!applyAll) applyPage(page.withoutTemplatePicture().copy(template = id))
                            else if (latestNotebook.pages.any { it.templatePictures().isNotEmpty() }) confirmAllPages = id
                            else changeAllPages { it.copy(template = id) }
                            sheet = null
                        },
                        onOwn = { id ->
                            // Chosen from the library: the page gets its own copy on the locked Page layer, as for any picture chosen here.
                            if (applyAll && latestNotebook.pages.any { it.templatePictures().isNotEmpty() }) confirmAllPages = OWN_PREFIX + id
                            else { ownFlow.templates.find(id)?.let { repository.importTemplate(Uri.fromFile(it), notebook.id, page.id, 0, applyAll) }; sheet = null }
                        },
                        onRemoveOwn = {
                            if (applyAll) confirmAllPages = "" else applyPage(page.withoutTemplatePicture())
                            if (page.layers.none { it.id == activeLayer }) activeLayer = startLayer(page.layers)
                            sheet = null
                        })
                }
                "pens" -> BrushSettings(if (selectedBrush.eraser) previousPen else selectedBrush, brushState.options, ::updateBrush, ::addBrush, ::deleteBrush, ::pickPageColor)
                "layers" -> LayerControls(page, activeLayer, { activeLayer = it }, ::applyPage)
                "shapes" -> {
                    val shapeWidthMm = brushWidthMillimetres(shapeWidth, drawingViewportWidthPx, panelXdpi)
                    val shapeMinMm = brushWidthMillimetres(.5f, drawingViewportWidthPx, panelXdpi)
                    val shapeMaxMm = brushWidthMillimetres(32f, drawingViewportWidthPx, panelXdpi)
                    ShapeChoices(shape) { kind ->
                        canvas?.flushInput(); shape = kind; mode = CanvasMode.Shape
                        if (selectedBrush.eraser) selectedBrush = previousPen
                        selectedIds = emptySet()
                    }
                    HorizontalDivider(color = ChromeLine)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.editor_line_style), Modifier.weight(1f), fontSize = 12.sp, fontWeight = FontWeight.Medium)
                        ShapeLineStyleChoices(shapeLineStyle.name.lowercase(), Modifier) { shapeLineStyle = it }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.editor_line_width), Modifier.weight(1f), fontSize = 12.sp, fontWeight = FontWeight.Medium)
                        Text(stringResource(R.string.editor_width_mm, shapeWidthMm), fontSize = 12.sp, color = ChromeMuted)
                    }
                    VariableWidthSlider(shapeWidthMm, shapeMinMm, shapeMaxMm, Modifier.fillMaxWidth().height(34.dp), stringResource(R.string.editor_shape_line_width)) { shapeWidth = brushWidthDocumentUnits(it, drawingViewportWidthPx, panelXdpi).coerceIn(.5f, 32f) }
                    HorizontalDivider(color = ChromeLine)
                    // A shape always keeps something visible: no border turns the fill on, no fill brings the border back.
                    InkColorOptions(shapeColor, { shapeColor = it; shapeBorderNone = false }, ::pickPageColor,
                        onClear = { shapeBorderNone = true; shapeFilled = true }, transparentSelected = shapeBorderNone, title = stringResource(R.string.editor_border))
                    HorizontalDivider(color = ChromeLine)
                    InkColorOptions(shapeFillColor, { shapeFillColor = it; shapeFilled = true }, ::pickPageColor,
                        onClear = { shapeFilled = false; shapeBorderNone = false }, transparentSelected = !shapeFilled, title = stringResource(R.string.editor_fill))
                }
                "eraser" -> EraserControls(eraserMode,
                    brushWidthMillimetres(eraserWidth, drawingViewportWidthPx, panelXdpi),
                    brushWidthMillimetres(4f, drawingViewportWidthPx, panelXdpi),
                    brushWidthMillimetres(80f, drawingViewportWidthPx, panelXdpi), eraseActiveLayerOnly, autoReturnToPen,
                    onMode = { eraserMode = it; selectEraser() }, onWidth = { eraserWidth = brushWidthDocumentUnits(it, drawingViewportWidthPx, panelXdpi).coerceIn(4f, 80f) },
                    onScope = { eraseActiveLayerOnly = it }, onAutoReturn = { autoReturnToPen = it },
                    onClearLayer = { sheet = "erase layer ink" }, onClearAll = { sheet = "erase all ink" })
                "erase layer ink", "erase all ink" -> {
                    Text(if (dialog == "erase layer ink") stringResource(R.string.editor_clear_layer_question) else stringResource(R.string.editor_clear_all_layers_question), fontSize = 14.sp)
                    Text(stringResource(R.string.editor_clear_layers_detail), fontSize = 12.sp, color = ChromeMuted)
                    TextButton(onClick = {
                        canvas?.flushInput()
                        val shouldClear = { layerId: String -> dialog == "erase all ink" || layerId == activeLayer }
                        applyPage(page.copy(strokes = page.strokes.filterNot { shouldClear(it.layerId) },
                            texts = page.texts.filterNot { shouldClear(it.layerId) },
                            images = page.images.filterNot { shouldClear(it.layerId) }))
                        selectedIds = emptySet(); sheet = null
                        if (autoReturnToPen) { selectedBrush = previousPen; mode = CanvasMode.Write }
                    }) { Text(stringResource(R.string.editor_clear_layer)) }
                }
                "lasso" -> {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            LassoKind.entries.forEach { kind -> DrawingChoice(when (kind) { LassoKind.Smart -> stringResource(R.string.editor_lasso_smart); LassoKind.Freeform -> stringResource(R.string.editor_lasso_freehand); LassoKind.Rectangle -> stringResource(R.string.editor_lasso_rectangle) }, kind == lassoKind, {
                                canvas?.flushInput(); lassoKind = kind; mode = CanvasMode.Lasso; selectedIds = emptySet(); sheet = null
                            }, Modifier.weight(1f), tag = when (kind) { LassoKind.Smart -> "Smart lasso"; LassoKind.Freeform -> "Freehand"; LassoKind.Rectangle -> "Rectangle" }) { InkSymbol(if (kind == LassoKind.Rectangle) InkIcon.RectangleSelect else InkIcon.Lasso) } }
                        }
                        ToolAction(InkIcon.Layers, stringResource(R.string.editor_select_all)) {
                            selectedIds = page.strokes.filter { editableLayer(it.layerId) }.map { it.id }.toSet()
                            mode = CanvasMode.Lasso; sheet = null
                        }
                        ToolToggle(stringResource(R.string.editor_lasso_auto_switch), "", lassoAutoSwitch, { lassoAutoSwitch = it })
                    }
                    if (clipboard.isNotEmpty()) ToolAction(InkIcon.Copy, stringResource(R.string.editor_paste_strokes)) { paste(); sheet = null }
                }
                "selection" -> {
                    // Only what the bar beside the selection does not already show, grouped by what it does: change it,
                    // stack it, file it.
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ToolTile(InkIcon.Cut, stringResource(R.string.editor_cut), Modifier.weight(1f)) { canvas?.flushInput(); clipboard = page.strokes.filter { it.id in selectedIds && editableLayer(it.layerId) }; deleteSelection(); sheet = null }
                        ToolTile(InkIcon.Hand, stringResource(R.string.editor_move_selection), Modifier.weight(1f)) { canvas?.flushInput(); mode = CanvasMode.MoveSelection; sheet = null }
                        // Resizing keeps the panel open, so it can be tapped until the size is right.
                        ToolTile(InkIcon.Add, stringResource(R.string.editor_larger), Modifier.weight(1f)) { transformSelection(scale = 1.1f) }
                        ToolTile(InkIcon.Minus, stringResource(R.string.editor_smaller), Modifier.weight(1f)) { transformSelection(scale = 1f / 1.1f) }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ToolTile(InkIcon.BringFront, stringResource(R.string.editor_bring_to_front), Modifier.weight(1f)) {
                            canvas?.flushInput(); applyPage(page.copy(strokes = page.strokes.filterNot { it.id in selectedIds } + page.strokes.filter { it.id in selectedIds })); sheet = null
                        }
                        ToolTile(InkIcon.SendBack, stringResource(R.string.editor_send_to_back), Modifier.weight(1f)) {
                            canvas?.flushInput(); applyPage(page.copy(strokes = page.strokes.filter { it.id in selectedIds } + page.strokes.filterNot { it.id in selectedIds })); sheet = null
                        }
                    }
                    Column {
                        ToolAction(InkIcon.Layers, stringResource(R.string.editor_move_to_layer)) { sheet = "selection layer" }
                        ToolAction(InkIcon.Web, stringResource(R.string.web_search_web)) { canvas?.flushInput(); assist.searchInk(page.strokes.filter { it.id in selectedIds }); sheet = null }
                        ToolAction(InkIcon.Spelling, stringResource(R.string.spelling_check)) { val ids = selectedIds; canvas?.flushInput(); selectedIds = emptySet(); assist.checkSpelling(ids); sheet = null }
                        ToolAction(InkIcon.Tag, stringResource(R.string.editor_tag_selection)) { draft = ""; sheet = "tags" }
                        ToolAction(InkIcon.Cards, stringResource(R.string.editor_make_flashcard), stringResource(R.string.editor_make_flashcard_detail)) {
                            canvas?.flushInput(); if (canvas?.coverSelection() == true) selectedIds = emptySet(); sheet = null
                        }
                        ToolAction(InkIcon.Close, stringResource(R.string.editor_deselect)) { selectedIds = emptySet(); if (mode == CanvasMode.MoveSelection) mode = CanvasMode.Lasso; sheet = null }
                    }
                }
                "arrange" -> {
                    val target = selectedObjectId ?: selectedBlockId
                    fun move(step: PageOrder.Move) { canvas?.flushInput(); target?.let { applyPage(PageOrder.reorder(page, it, step)) } }
                    Text(stringResource(R.string.editor_arrange_help), fontSize = 12.sp, color = ChromeMuted)
                    ToolAction(InkIcon.BringFront, stringResource(R.string.editor_bring_to_front)) { move(PageOrder.Move.Front); sheet = null }
                    ToolAction(InkIcon.BringFront, stringResource(R.string.editor_bring_forward), stringResource(R.string.editor_one_step_up)) { move(PageOrder.Move.Forward) }
                    ToolAction(InkIcon.SendBack, stringResource(R.string.editor_send_backward), stringResource(R.string.editor_one_step_down)) { move(PageOrder.Move.Backward) }
                    ToolAction(InkIcon.SendBack, stringResource(R.string.editor_send_to_back)) { move(PageOrder.Move.Back); sheet = null }
                    // A text box or picture can be a flashcard too: the cover hides it, to be asked later.
                    if (selectedObjectId != null) ToolAction(InkIcon.Cards, stringResource(R.string.editor_make_flashcard), stringResource(R.string.editor_make_flashcard_detail)) {
                        canvas?.flushInput(); canvas?.coverSelection(); sheet = null
                    }
                }
                "note" -> page.blocks.firstOrNull { it.id == selectedBlockId }?.let { block ->
                    StickyNoteEditor(block, { changed -> updateBlock { changed } }, onDone = { sheet = null },
                        pagePosition = if (notebook.infiniteCanvas || notebook.pages.size < 2) null else safeIndex to notebook.pages.size,
                        onMovePage = { direction ->
                            canvas?.flushInput()
                            val area = android.graphics.RectF(block.x, block.y, block.x + block.width, block.y + block.height)
                            fun inside(x: Float, y: Float) = area.contains(x, y)
                            // The same content a drag carries: ink, text and pictures whose centre is on the note.
                            val strokeIds = page.strokes.filter { s -> s.points.isNotEmpty() && inside((s.points.minOf { it.x } + s.points.maxOf { it.x }) / 2f, (s.points.minOf { it.y } + s.points.maxOf { it.y }) / 2f) }.map { it.id }.toSet()
                            val objectIds = (page.texts.filter { it.kind == "plain" && inside(it.x, it.y) }.map { it.id } + page.images.filter { inside(it.x + it.width / 2f, it.y + it.height / 2f) }.map { it.id }).toSet()
                            moveNoteToPage(page, block.id, direction, strokeIds, objectIds)
                        }) { id, text ->
                        // The text is kept when the panel closes (the latest page, so style changes made meanwhile stay).
                        if (page.blocks.any { it.id == id && it.text != text }) applyPage(page.copy(blocks = page.blocks.map { if (it.id == id) it.copy(text = text) else it }))
                    }
                }
                "table" -> page.blocks.firstOrNull { it.id == selectedBlockId }?.let { block ->
                    TableStructureControls(block, cellSelection, { changed -> updateBlock { changed } }, { cellSelection = it; if (it == null) cellAnchor = null })
                }
                "table style" -> page.blocks.firstOrNull { it.id == selectedBlockId }?.let { block -> TableStyleControls(block) { changed -> updateBlock { changed } } }
                "to text" -> {
                    val strokes = page.strokes.filter { it.id in selectedIds && editableLayer(it.layerId) }
                    fun textBox(text: String, below: Boolean, choice: FontChoice) =
                        handwritingTextBox(context, strokes, text, below, choice, notebook.infiniteCanvas, canvas?.pageShape ?: 1.6f)
                    ConvertToTextPanel(strokes, page.paperColor,
                        onReplace = { text, choice, asInk ->
                            canvas?.flushInput()
                            val (changed, letters) = replaceHandwriting(page, strokes, textBox(text, below = false, choice), asInk, canvas?.pageShape ?: 1.6f)
                            beautifyHandled += letters
                            applyPage(changed); selectedIds = letters; sheet = null
                        },
                        onAdd = { text, choice -> canvas?.flushInput(); applyPage(page.copy(texts = page.texts + textBox(text, below = true, choice))); sheet = null },
                        onCode = { text ->
                            canvas?.flushInput()
                            // The block takes the writing's place: as wide as it was (at least 40 % of the page), a line per row.
                            val points = strokes.flatMap { it.points }
                            val left = points.minOf { it.x }; val top = points.minOf { it.y }
                            val width = (points.maxOf { it.x } - left).coerceIn(.4f, 1f)
                            val lines = text.count { it == '\n' } + 1
                            val height = ((lines * 12f * 1.35f + 24f) / 600f / (canvas?.pageShape ?: 1.6f)).coerceIn(.05f, 1f)
                            val x = if (notebook.infiniteCanvas) left else left.coerceIn(0f, 1f - width)
                            val y = if (notebook.infiniteCanvas) top else top.coerceIn(0f, (1f - height).coerceAtLeast(0f))
                            val block = newSticky(x, y, width, height, activeLayer).copy(code = true, fill = CodeFill, text = text, textSize = 12f, z = frontUnderInk())
                            applyPage(page.copy(strokes = page.strokes.filterNot { stroke -> strokes.any { it.id == stroke.id } }, blocks = page.blocks + block))
                            selectedIds = emptySet(); selectedBlockId = block.id; sheet = null
                        },
)
                }
                "selection layer" -> LayerControls(page, activeLayer, { activeLayer = it }, ::applyPage,
                    onChooseDestination = { updated, destination ->
                        canvas?.flushInput()
                        applyPage(updated.copy(strokes = updated.strokes.map {
                            if (it.id in selectedIds && editableLayer(it.layerId)) it.copy(layerId = destination) else it
                        }))
                        activeLayer = destination; sheet = null
                    })
                "delete selection" -> {
                    val selection = page.strokes.filter { it.id in selectedIds && editableLayer(it.layerId) }
                    val question = if (selection.size == 1) stringResource(
                        if (selection.single().engine == "shape-v1") { if (selection.single().points.size <= 2) R.string.editor_delete_line_question else R.string.editor_delete_shape_question } else R.string.editor_delete_trace_question
                    ) else pluralStringResource(R.plurals.editor_delete_selection_question, selection.size, selection.size)
                    Text(question, fontSize = 14.sp)
                    Text(stringResource(R.string.editor_delete_undo_hint), fontSize = 12.sp, color = ChromeMuted)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = { sheet = null }) { Text(stringResource(R.string.editor_no)) }
                        TextButton(onClick = { deleteSelection(); sheet = null }) { Text(stringResource(R.string.editor_yes_delete)) }
                    }
                }
                "selection style" -> {
                    val selection = page.strokes.filter { it.id in selectedIds && editableLayer(it.layerId) }
                    val fillable = selection.filter { it.points.size >= 3 && !ShapeConnections.isConnector(it) && (if (SolidPen.isCoded(it)) SolidPen.fills(it.points).isNotEmpty() else it.filled ||
                        (kotlin.math.abs(it.points.first().x - it.points.last().x) < .003f && kotlin.math.abs(it.points.first().y - it.points.last().y) < .003f)) }.map { it.id }.toSet()
                    var editingFill by remember { mutableStateOf(fillable.isNotEmpty()) }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
                        listOf(true to stringResource(R.string.editor_fill), false to stringResource(R.string.editor_border)).forEach { (fill, label) ->
                            val chosen = editingFill == fill
                            Surface(shape = RoundedCornerShape(14.dp), color = if (chosen) FolioColors.AccentSoft else FolioColors.SurfaceRaised,
                                border = androidx.compose.foundation.BorderStroke(1.dp, if (chosen) FolioColors.SageStrong else ChromeLine),
                                modifier = Modifier.clip(RoundedCornerShape(14.dp)).selectable(selected = chosen, enabled = !fill || fillable.isNotEmpty(), role = Role.RadioButton, onClick = { editingFill = fill })) {
                                Text(label, Modifier.padding(horizontal = 24.dp, vertical = 12.dp), color = ChromeInk, fontSize = 13.sp)
                            }
                        }
                    }
                    val first = selection.firstOrNull()
                    val currentColor = if (editingFill) first?.fillColor ?: first?.color ?: fillColor else first?.color ?: shapeColor
                    InkColorOptions(currentColor, { color ->
                        applyPage(page.copy(strokes = page.strokes.map { stroke ->
                            when {
                                stroke.id !in selectedIds || !editableLayer(stroke.layerId) -> stroke
                                editingFill && stroke.id in fillable -> stroke.copy(filled = true, fillColor = color)
                                !editingFill -> stroke.copy(color = color,
                                    fillColor = if (stroke.filled && stroke.fillColor == null && !ShapeConnections.isConnector(stroke)) stroke.color else stroke.fillColor)
                                else -> stroke
                            }
                        }))
                    }, ::pickPageColor, onClear = if (editingFill) { {
                        applyPage(page.copy(strokes = page.strokes.map { if (it.id in fillable) it.copy(filled = false, fillColor = null,
                            color = if (it.color ushr 24 == 0) it.color or 0xFF000000.toInt() else it.color) else it }))
                    } } else if (selection.any { it.filled }) { {
                        applyPage(page.copy(strokes = page.strokes.map { if (it.id in selectedIds && it.filled && editableLayer(it.layerId))
                            it.copy(color = it.color and 0xFFFFFF, fillColor = it.fillColor ?: it.color) else it }))
                    } } else null, transparentSelected = if (editingFill) selection.filter { it.id in fillable }.all { !it.filled }
                        else selection.isNotEmpty() && selection.all { android.graphics.Color.alpha(it.color) == 0 })
                    if (!editingFill) {
                        var width by remember(first?.id, first?.width) { mutableFloatStateOf(first?.width ?: 3f) }
                        val widthMm = brushWidthMillimetres(width, drawingViewportWidthPx, panelXdpi)
                        Text(stringResource(R.string.editor_border_width_mm, widthMm), fontSize = 13.sp)
                        Slider(value = width.coerceIn(.5f, 32f), onValueChange = { width = it }, valueRange = .5f..32f,
                            onValueChangeFinished = { applyPage(page.copy(strokes = page.strokes.map {
                                if (it.id in selectedIds && editableLayer(it.layerId)) it.copy(width = width) else it
                            })) })
                        ShapeLineStyleChoices(first?.lineStyle ?: "solid") { style ->
                            applyPage(page.copy(strokes = page.strokes.map { if (it.id in selectedIds && editableLayer(it.layerId)) it.copy(lineStyle = style.name.lowercase()) else it }))
                        }
                    }
                    Text(stringResource(R.string.editor_fill_border_help), fontSize = 12.sp, color = ChromeMuted)
                }
                "selection color" -> {
                    val current = page.strokes.firstOrNull { it.id in selectedIds }?.color ?: 0xFF252525.toInt()
                    InkColorOptions(current, { color ->
                        applyPage(page.copy(strokes = page.strokes.map { if (it.id in selectedIds && editableLayer(it.layerId)) it.copy(color = (it.color and 0xFF000000.toInt()) or (color and 0xFFFFFF)) else it }))
                    }, ::pickPageColor)
                }
                "fill" -> {
                    InkColorOptions(fillColor, { fillColor = it }, ::pickPageColor)
                    Text(stringResource(R.string.editor_fill_help), fontSize = 12.sp, color = ChromeMuted)
                    Button(onClick = { mode = CanvasMode.Fill; sheet = null }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.editor_use_fill)) }
                }
                "text" -> {
                    ToolAction(InkIcon.Hand, stringResource(R.string.editor_arrange_objects), stringResource(R.string.editor_arrange_objects_detail)) { mode = CanvasMode.Objects; sheet = null }
                    ToolAction(InkIcon.Add, stringResource(R.string.editor_add_text_box)) { if (requireEditableLayer()) { editingTextId = null; draft = ""; sheet = "edit text" } }
                    page.texts.forEach { text ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(text.text.take(60), Modifier.weight(1f).clickable { editingTextId = text.id; draft = text.text; sheet = "edit text" }, fontSize = 13.sp)
                            InkToolButton(InkIcon.Trash, stringResource(R.string.editor_delete_text_box), { if (editableLayer(text.layerId)) applyPage(page.copy(texts = page.texts.filterNot { it.id == text.id })) }, enabled = editableLayer(text.layerId), tag = english.getString(R.string.editor_delete_text_box))
                        }
                    }
                    Text(stringResource(R.string.editor_text_boxes_hint), fontSize = 11.sp, color = ChromeMuted)
                }
                "card" -> editingText?.let { card ->
                    CardEditor(card, notebook, repository.notebooks) { edited ->
                        canvas?.flushInput()
                        applyPage(page.copy(texts = page.texts.map { if (it.id == edited.id) it.copy(text = edited.text, target = edited.target, fill = edited.fill, color = edited.color) else it }))
                        sheet = null
                    }
                }
                "timestamp" -> DateCardEditor(editingText?.takeIf { it.kind == "timestamp" }) { marker, words, moment ->
                    val updated = marker?.copy(text = words, target = moment)
                        ?: nextMarkerPosition().let { (x, y) -> InkText(text = words, x = x, y = y, layerId = activeLayer, kind = "timestamp", target = moment, boxWidth = .45f) }
                    applyPage(page.copy(texts = page.texts.filterNot { it.id == updated.id } + updated))
                    sheet = null
                }
                "edit text", "rename", "tags", "outline" -> {
                    // Kept with its selection so a symbol goes in at the caret; follows the draft when it changes elsewhere.
                    var field by remember(dialog) { mutableStateOf(androidx.compose.ui.text.input.TextFieldValue(draft, androidx.compose.ui.text.TextRange(draft.length))) }
                    if (field.text != draft) field = androidx.compose.ui.text.input.TextFieldValue(draft, androidx.compose.ui.text.TextRange(draft.length))
                    OutlinedTextField(field, { field = it; draft = it.text }, modifier = Modifier.fillMaxWidth().testTag("text-field-$dialog"), label = { Text(when(dialog) { "edit text" -> stringResource(R.string.editor_field_text); "rename" -> stringResource(R.string.editor_field_notebook_name); "outline" -> stringResource(R.string.editor_field_outline); else -> stringResource(R.string.editor_field_tag) }) }, singleLine = dialog != "edit text")
                    if (dialog == "edit text") {
                        val baseText = editingText
                        var size by remember(baseText?.id) { mutableFloatStateOf(baseText?.size?.takeIf { it.isFinite() } ?: 22f) }
                        var textColor by remember(baseText?.id) { mutableIntStateOf(baseText?.color ?: 0xFF252525.toInt()) }
                        var font by remember(baseText?.id) { mutableStateOf(baseText?.font ?: "Sans") }
                        // An imported document's own font files stay until a built-in font is picked.
                        var fontFiles by remember(baseText?.id) { mutableStateOf(baseText?.fontFiles.orEmpty()) }
                        var bold by remember(baseText?.id) { mutableStateOf(baseText?.bold ?: false) }
                        var italic by remember(baseText?.id) { mutableStateOf(baseText?.italic ?: false) }
                        var underline by remember(baseText?.id) { mutableStateOf(baseText?.underline ?: false) }
                        var alignment by remember(baseText?.id) { mutableStateOf(baseText?.alignment ?: "Start") }
                        var lineSpacing by remember(baseText?.id) { mutableFloatStateOf(baseText?.lineSpacing?.takeIf { it.isFinite() } ?: 1f) }
                        var showTextColors by remember(baseText?.id) { mutableStateOf(false) }
                        val chosenFont = FontChoice.of(font, fontFiles)
                        // An imported document's own face stays on offer after trying another one.
                        val documentFiles = remember(baseText?.id) { FontChoice.of(baseText?.font ?: "Sans", baseText?.fontFiles.orEmpty()).files }
                        FontSelector(chosenFont, { choice -> font = choice.builtIn; fontFiles = choice.storedFiles(context) }, documentFiles, sample = draft)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            FilterChip(selected = bold, onClick = { bold = !bold }, label = { Text(stringResource(R.string.editor_bold), fontWeight = FontWeight.Bold) })
                            FilterChip(selected = italic, onClick = { italic = !italic }, label = { Text(stringResource(R.string.editor_italic), fontStyle = androidx.compose.ui.text.font.FontStyle.Italic) })
                            FilterChip(selected = underline, onClick = { underline = !underline }, label = { Text(stringResource(R.string.editor_underline), textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline) })
                        }
                        var showSymbols by rememberSaveable { mutableStateOf(false) }
                        OutlinedButton(onClick = { showSymbols = !showSymbols }, modifier = Modifier.fillMaxWidth().testTag("text-symbols"), shape = RoundedCornerShape(12.dp)) {
                            Text(if (showSymbols) stringResource(R.string.editor_hide_symbols) else stringResource(R.string.editor_symbols))
                        }
                        if (showSymbols) SymbolPicker({ symbol ->
                            val (text, caret) = ClinicalSymbols.insert(field.text, field.selection.start, field.selection.end, symbol)
                            field = androidx.compose.ui.text.input.TextFieldValue(text, androidx.compose.ui.text.TextRange(caret)); draft = text
                        }, Modifier.fillMaxWidth())
                        // New text starts here; the default colour turns light only on bare dark paper.
                        val newTextY = (.15f + page.texts.size * .07f).coerceAtMost(.85f)
                        val textAspect = canvas?.let { if (it.pageAspect > 0f) it.pageAspect else null } ?: pageHeightRatio(notebook.widePageAspect ?: 0f)
                        val onBarePaper = page.barePaperAt(baseText?.x ?: .16f, (baseText?.y ?: newTextY) - .005f, textAspect)
                        val shownColor = if (baseText == null) page.inkAt(.16f, newTextY - .005f, textAspect, textColor) else textColor
                        // The words as they will look on the page: face, style and colour.
                        if (draft.isNotBlank()) Text(draft, Modifier.fillMaxWidth().background(if (onBarePaper) Color(PagePaper.argb(page.paperColor)) else FolioColors.Page, RoundedCornerShape(12.dp)).padding(12.dp),
                            fontFamily = remember(chosenFont) { chosenFont.family(context) }, fontSize = 24.sp, color = Color(shownColor), maxLines = 4,
                            fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal,
                            fontStyle = if (italic) androidx.compose.ui.text.font.FontStyle.Italic else androidx.compose.ui.text.font.FontStyle.Normal,
                            textDecoration = if (underline) androidx.compose.ui.text.style.TextDecoration.Underline else null)
                        OutlinedButton(onClick = { showTextColors = !showTextColors }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)) {
                            Box(Modifier.size(18.dp).clip(CircleShape).background(Color(shownColor)).border(1.dp, ChromeLine, CircleShape))
                            Spacer(Modifier.width(8.dp)); Text(if (showTextColors) stringResource(R.string.editor_hide_colors) else stringResource(R.string.editor_text_color))
                        }
                        if (showTextColors) InkColorOptions(textColor, { textColor = it }, ::pickPageColor)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.editor_alignment), fontSize = 12.sp, color = ChromeMuted)
                            listOf("Start", "Center", "End").forEach { option -> FilterChip(selected = alignment == option, onClick = { alignment = option }, label = { Text(stringResource(when (option) { "Center" -> R.string.editor_align_center; "End" -> R.string.editor_align_end; else -> R.string.editor_align_start })) }) }
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(stringResource(R.string.editor_line_spacing_value, lineSpacing), fontSize = 12.sp)
                            Slider(value = lineSpacing, onValueChange = { lineSpacing = it }, valueRange = .7f..2f)
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(stringResource(R.string.editor_text_size_value, size.toInt()), fontSize = 12.sp)
                            Slider(value = size, onValueChange = { size = it }, valueRange = 12f..96f)
                        }
                        Button(enabled = draft.isNotBlank(), onClick = {
                            val side = editingSide
                            val target = if (side == null) canvas else side.view
                            if ((side != null && (desk.secondary !== side || editingText == null)) || (editingTextId != null && editingText == null) ||
                                target?.editable(editingText?.layerId ?: activeLayer) != true) {
                                message = resources.getString(R.string.editor_error_choose_layer); return@Button
                            }
                            val text = (editingText ?: InkText(text = draft, layerId = activeLayer, y = newTextY)).copy(text = draft, size = size, color = shownColor, font = font, fontFiles = fontFiles, bold = bold, italic = italic, underline = underline, alignment = alignment, lineSpacing = lineSpacing)
                            // Long lines break at the page's edge, like in a text area, so the text stays on the page and selectable.
                            val room = if (target.infiniteCanvas) .9f else when (text.alignment) {
                                "End" -> text.x
                                "Center" -> minOf(text.x, 1f - text.x) * 2f
                                else -> 1f - text.x
                            }
                            val fitted = target.keepTextOnPaper(text.wrapForPaper(room.coerceAtLeast(.25f)))
                            fun update(p: NotebookPage) = p.copy(texts = if (editingText == null) p.texts + fitted
                                else p.texts.map { if (it.id == fitted.id) fitted else it })
                            if (side != null) side.applyPage(::update) else applyPage(update(page))
                            target.selectObject(fitted.id, true)
                            sheet = null
                        }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)) { Text(stringResource(R.string.editor_apply_text)) }
                    } else {
                        TextButton(enabled = dialog == "outline" || draft.isNotBlank(), onClick = {
                            when(dialog) {
                                "rename" -> onNotebookChange(notebook.copy(title = draft.trim(), updatedAt = System.currentTimeMillis()))
                                "outline" -> {
                                    val target = notebook.pages.firstOrNull { it.id == actionPageId } ?: page
                                    val changed = target.copy(outline = draft.trim())
                                    if (target.id == page.id) applyPage(changed) else replacePage(changed)
                                }
                                "tags" -> if (selectedIds.isNotEmpty()) applyPage(page.copy(strokes = page.strokes.map { if (it.id in selectedIds) it.copy(tags = (it.tags + draft.trim()).distinct()) else it }))
                                else onNotebookChange(notebook.copy(tags = (notebook.tags + draft.trim()).distinct(), updatedAt = System.currentTimeMillis()))
                            }
                            sheet = null
                        }) { Text(stringResource(R.string.editor_save)) }
                    }
                    if (dialog == "tags") {
                        Text(if (selectedIds.isEmpty()) stringResource(R.string.editor_tags_for_notebook) else pluralStringResource(R.plurals.editor_tag_selected_strokes, selectedIds.size, selectedIds.size), fontSize = 11.sp, color = ChromeMuted)
                        notebook.tags.forEach { tag -> Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("#$tag", Modifier.weight(1f), fontSize = 13.sp)
                            InkToolButton(InkIcon.Trash, stringResource(R.string.editor_remove_tag, tag), { onNotebookChange(notebook.copy(tags = notebook.tags - tag)) }, tag = english.getString(R.string.editor_remove_tag, tag))
                        } }
                    }
                }
                "insert" -> {
                    ToolAction(InkIcon.SplitVertical, "插入空白", "在当前页向下拉出书写空间", ::beginSpace)
                    // Only what the rail does not already offer (focus mode hides the rail, so everything is listed there).
                    if (focusMode || "Table" !in toolbarTools) ToolAction(InkIcon.Table, stringResource(R.string.editor_rail_table), stringResource(R.string.editor_insert_table_detail)) { sheet = "table" }
                    if (focusMode || "Stickers" !in toolbarTools) ToolAction(InkIcon.Sticker, stringResource(R.string.editor_rail_stickers), stringResource(R.string.editor_stickers_detail)) { sheet = "stickers" }
                    if (focusMode || "Sticky" !in toolbarTools) ToolAction(InkIcon.Sticky, stringResource(R.string.editor_sticky_note), stringResource(R.string.editor_sticky_note_detail)) { addStickyNote() }
                    if (focusMode || "Study" !in toolbarTools) ToolAction(InkIcon.CoverBox, stringResource(R.string.editor_cover), stringResource(R.string.editor_cover_detail)) { startCovering() }
                    if (focusMode || "Stamps" !in toolbarTools) ToolAction(InkIcon.Stamp, stringResource(R.string.editor_rail_stamps), stringResource(R.string.editor_stamps_detail)) { sheet = "stamps" }
                    ToolAction(InkIcon.Paper, stringResource(R.string.editor_image), stringResource(R.string.editor_image_detail)) { if (requireEditableLayer()) { importKind = "image"; importPageId = page.id; importLayerId = activeLayer; sheet = null; insertFile.launch(arrayOf("image/*")) } }
                    ToolAction(InkIcon.Camera, stringResource(R.string.editor_take_photo), stringResource(R.string.editor_take_photo_detail)) { if (requireEditableLayer()) { importKind = "photo"; importPageId = page.id; importLayerId = activeLayer; sheet = null; try { takePhoto.launch(CameraCapture.target(context)) } catch (_: android.content.ActivityNotFoundException) { importKind = null; message = resources.getString(R.string.editor_error_camera) } catch (error: SecurityException) { AppAnalytics.recordFailure(error, "camera-refused"); importKind = null; message = resources.getString(R.string.editor_error_camera) /* refused, e.g. inside an app cloner whose camera permission is off */ } } }
                    ToolAction(InkIcon.Pages, stringResource(R.string.editor_link_notes), stringResource(R.string.editor_link_notes_detail)) { sheet = "link notes" }
                    ToolAction(InkIcon.Pages, stringResource(R.string.editor_link_file), stringResource(R.string.editor_link_file_detail)) { importKind = "link-file"; importPageId = page.id; importLayerId = activeLayer; sheet = null; insertFile.launch(arrayOf("*/*")) }
                    ToolAction(InkIcon.Search, stringResource(R.string.editor_link_website), stringResource(R.string.editor_link_website_detail)) { draft = "https://"; sheet = "website link" }
                    ToolAction(InkIcon.Insert, stringResource(R.string.editor_attachment), stringResource(R.string.editor_attachment_detail)) { importKind = "attachment"; importPageId = page.id; importLayerId = activeLayer; sheet = null; insertFile.launch(arrayOf("*/*")) }
                    ToolAction(InkIcon.Code, stringResource(R.string.editor_code_block), stringResource(R.string.editor_code_block_detail)) { addCodeBlock() }
                    ToolAction(InkIcon.Clock, stringResource(R.string.editor_date_time)) { if (requireEditableLayer()) { editingTextId = null; sheet = "timestamp" } }
                    ToolAction(InkIcon.Microphone, if (recording) stringResource(R.string.editor_stop_recording) else stringResource(R.string.editor_record_audio)) {
                        if (recording) stopRecording()
                        else if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) startRecording()
                        else microphone.launch(Manifest.permission.RECORD_AUDIO)
                    }
                }
                "attachments" -> {
                    if (notebook.attachments.isEmpty()) Text(stringResource(R.string.editor_no_attachments), fontSize = 13.sp, color = ChromeMuted)
                    notebook.attachments.forEach { attachment ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(attachment.name, Modifier.weight(1f).clickable { runCatching { files.openAttachment(attachment) }.onFailure { message = resources.getString(R.string.editor_error_no_app) } }, fontSize = 13.sp)
                            InkToolButton(InkIcon.Trash, stringResource(R.string.editor_remove_attachment), { onNotebookChange(notebook.copy(attachments = notebook.attachments.filterNot { it.id == attachment.id })) }, tag = english.getString(R.string.editor_remove_attachment))
                        }
                    }
                }
                "recordings" -> {
                    val recordings = notebook.attachments.filter { it.mimeType.startsWith("audio/") }
                    if (recordings.isEmpty()) Text(stringResource(R.string.editor_no_recordings), fontSize = 13.sp, color = ChromeMuted)
                    recordings.forEach { attachment -> ToolAction(InkIcon.Microphone, attachment.name.removeSuffix(".m4a"), stringResource(R.string.editor_play_recording)) {
                        activeAudio = attachment; sheet = null
                    } }
                }
                "page+" -> {
                    Text(stringResource(R.string.editor_add_a_page), fontWeight = FontWeight.Medium)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("Before", "After", "Last Page").forEach { position -> FilterChip(selected = pagePlacement == position, onClick = { pagePlacement = position }, label = { Text(stringResource(when (position) { "Before" -> R.string.editor_place_before; "Last Page" -> R.string.editor_place_last; else -> R.string.editor_place_after })) }) }
                    }
                    Text(stringResource(R.string.editor_tap_paper_hint), fontSize = 11.sp, color = ChromeMuted)
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        listOf(R.string.editor_paper_blank to "blank", R.string.editor_paper_ruled to "lined", R.string.editor_paper_grid to "grid", R.string.editor_paper_daily to "daily").forEach { (nameRes, id) ->
                            val name = stringResource(nameRes)
                            val addDescription = stringResource(R.string.editor_add_template_page, name)
                            Column(Modifier.width(100.dp).clip(RoundedCornerShape(12.dp)).background(FolioColors.Surface).border(1.dp, ChromeLine, RoundedCornerShape(12.dp))
                                .clickable(role = androidx.compose.ui.semantics.Role.Button) { insertTemplatePage(id, pagePlacement); sheet = null }
                                .testTag("page-plus-$id").semantics { contentDescription = addDescription }.padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                Box(Modifier.fillMaxWidth().aspectRatio(.72f).clip(RoundedCornerShape(6.dp)).border(1.dp, FolioColors.SurfaceRaised, RoundedCornerShape(6.dp))) {
                                    NotebookPageThumbnail(NotebookPage(template = id, paperColor = page.paperColor), Modifier.fillMaxSize().background(FolioColors.Page))
                                    Box(Modifier.align(Alignment.Center).size(28.dp).clip(CircleShape).background(FolioColors.Sage), contentAlignment = Alignment.Center) {
                                        Text("+", color = FolioColors.OnAccent, fontSize = 18.sp, fontWeight = FontWeight.Medium)
                                    }
                                }
                                Text(name, Modifier.padding(top = 6.dp), fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                    ToolAction(InkIcon.Template, stringResource(R.string.editor_more_templates)) { sheet = "templates" }
                    ToolAction(InkIcon.Pages, stringResource(R.string.editor_from_notebook)) { sheet = "page from notebook" }
                    ToolAction(InkIcon.Paper, stringResource(R.string.editor_from_images)) { if (requireEditableLayer()) { importKind = "page-image"; importPageId = page.id; importLayerId = activeLayer; sheet = null; insertFile.launch(arrayOf("image/*")) } }
                    ToolAction(InkIcon.Insert, stringResource(R.string.editor_from_pdf)) { importKind = "pdf"; importPageId = page.id; importLayerId = activeLayer; sheet = null; insertFile.launch(arrayOf("application/pdf")) }
                }
                "page from notebook" -> {
                    repository.notebooks.filter { it.id != notebook.id && it.deletedAt == 0L }.forEach { source ->
                        ToolAction(InkIcon.Pages, source.title, stringResource(R.string.editor_add_first_page_here)) {
                            val original = source.pages.firstOrNull()
                            if (original != null) {
                                val clone = original.copy(id = java.util.UUID.randomUUID().toString())
                                val pages = notebook.pages.toMutableList(); val at = when(pagePlacement) { "Before" -> safeIndex; "Last Page" -> pages.size; else -> safeIndex + 1 }
                                pages.add(at.coerceIn(0, pages.size), clone); onNotebookChange(notebook.copy(pages = pages, updatedAt = System.currentTimeMillis())); pageIndex = at
                            }
                            sheet = null
                        }
                    }
                    if (repository.notebooks.none { it.id != notebook.id && it.deletedAt == 0L }) Text(stringResource(R.string.editor_no_other_notebooks), fontSize = 12.sp, color = ChromeMuted)
                }
                "link notes" -> {
                    repository.notebooks.filter { it.id != notebook.id && it.deletedAt == 0L }.forEach { target -> ToolAction(InkIcon.Pages, target.title, stringResource(R.string.editor_link_to_page_one)) {
                        val (x, y) = nextMarkerPosition()
                        val linkText = InkText(text = target.title, x = x, y = y, layerId = activeLayer, kind = "link-note", target = target.id)
                        if (requireEditableLayer()) applyPage(page.copy(texts = page.texts + linkText)); sheet = null
                    } }
                    if (repository.notebooks.none { it.id != notebook.id && it.deletedAt == 0L }) Text(stringResource(R.string.editor_create_notebook_to_link), fontSize = 12.sp, color = ChromeMuted)
                }
                "website link" -> {
                    OutlinedTextField(draft, { draft = it }, label = { Text(stringResource(R.string.editor_website_url)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    val address = webAddress(draft)
                    TextButton(enabled = address != null, onClick = {
                        if (address != null && requireEditableLayer()) {
                            val (x, y) = nextMarkerPosition()
                            applyPage(page.copy(texts = page.texts + InkText(text = Uri.parse(address).host ?: address, x = x, y = y, layerId = activeLayer, kind = "link-web", target = address)))
                        }
                        sheet = null
                    }) { Text(stringResource(R.string.editor_add_link)) }
                }
                "share & export" -> {
                    ToolAction(InkIcon.Pages, stringResource(R.string.editor_save_pdf), pluralStringResource(R.plurals.editor_all_pages_count, notebook.pages.size, notebook.pages.size)) { export("pdf") }
                    ToolAction(InkIcon.Paper, stringResource(R.string.editor_save_png), stringResource(R.string.editor_current_page)) { export("png") }
                    ToolAction(InkIcon.Save, stringResource(R.string.editor_save_backup), stringResource(R.string.editor_save_backup_detail)) { export("folio") }
                    ToolAction(InkIcon.Share, stringResource(R.string.editor_share_pdf)) { export("pdf", true) }
                    if (notebook.pages.size > 1 && !notebook.infiniteCanvas) ToolAction(InkIcon.PageGrid, stringResource(R.string.editor_choose_pdf_pages), stringResource(R.string.editor_choose_pdf_pages_detail)) {
                        canvas?.flushInput(); sheet = null; focusMode = false; choosingPages = true; showPages = true
                    }
                    ToolAction(InkIcon.Share, stringResource(R.string.editor_share_current_page)) { export("png", true) }
                }
                "zoom" -> {
                    FreePanSetting()
                    SeamlessSetting()
                    val infinite = desk.target?.note?.infiniteCanvas ?: notebook.infiniteCanvas
                    if (!infinite) {
                        ToolToggle("显示缩放小地图", "页面放大后，在右下角拖动小地图定位", showPaperMap,
                            Modifier.testTag(if (showPaperMap) "paper-map-enabled" else "paper-map-disabled")) { enabled ->
                            showPaperMap = enabled
                            preferences.edit().putBoolean("showPaperMap", enabled).apply()
                        }
                    }
                    ZoomControls(desk.target?.zoom ?: zoom, if (infinite) MIN_INFINITE_ZOOM else .25f,
                        if (infinite) CanvasZoomLevels else PageZoomLevels) { activeCanvas()?.setZoom(it) }
                    if (infinite) {
                        // Issue #14: the zoom every canvas opens at (unless it opens on a pin), saved in the editor preferences.
                        HorizontalDivider(Modifier.padding(top = 6.dp), color = ChromeLine)
                        Text(stringResource(R.string.editor_canvas_opening_zoom), fontSize = 13.sp, fontWeight = FontWeight.Medium, color = ChromeInk)
                        ZoomLevelRow(CanvasZoomLevels, canvasOpeningZoom) { canvasOpeningZoom = it; preferences.edit().putFloat("canvas-opening-zoom", it).apply() }
                        HorizontalDivider(Modifier.padding(bottom = 2.dp), color = ChromeLine)
                    }
                    ToolAction(InkIcon.Zoom, stringResource(R.string.editor_zoom_window), stringResource(R.string.editor_zoom_window_detail)) {
                        canvas?.flushInput(); mode = CanvasMode.ZoomWindow; sheet = null
                        if (zoomBox == null) zoomBox = android.graphics.RectF(.1f, .08f, .6f, .08f + .5f * zoomRatio)
                    }
                    ToolAction(InkIcon.RectangleSelect, stringResource(R.string.editor_free_zoom), stringResource(R.string.editor_free_zoom_detail)) {
                        canvas?.flushInput(); mode = CanvasMode.FreeZoom; sheet = null
                    }
                    // The infinite canvas has no page to fit: its one fit shows all of its content.
                    if (infinite) ToolAction(InkIcon.Search, stringResource(R.string.tools_canvas_back_to_content)) { activeCanvas()?.locateContent(); sheet = null }
                    else Text(stringResource(R.string.editor_fit), fontSize = 13.sp, fontWeight = FontWeight.Medium, color = ChromeMuted)
                    if (!infinite) PageFitRows(pageFit.fit, ::fitPage)
                    ToolAction(InkIcon.Hand, stringResource(R.string.editor_pan_tool), stringResource(R.string.editor_pan_tool_detail)) { mode = CanvasMode.Pan; sheet = null }
                }
                "drawing scale" -> {
                    Text(stringResource(R.string.editor_drawing_scale_help), fontSize = 12.sp, color = ChromeMuted)
                    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        DrawingScale.scales.forEach { scale ->
                            androidx.compose.material3.FilterChip(selected = drawingScale == scale, onClick = {
                                drawingScale = scale; preferences.edit().putInt("drawing-scale-${notebook.id}", scale).apply()
                            }, label = { Text(DrawingScale.name(scale)) }, modifier = Modifier.heightIn(min = 48.dp).testTag("drawing-scale-$scale"))
                        }
                    }
                }
                "timer" -> {
                    FocusTimer.plans.forEach { plan ->
                        ToolAction(InkIcon.Timer, timerPlanName(plan.id), if (plan.rounds > 1) stringResource(R.string.timer_crazy_8s_detail) else null) {
                            timerPlan = plan.id; timerStart = android.os.SystemClock.elapsedRealtime(); timerPaused = -1L; sheet = null
                            preferences.edit().putString("timerPlan", plan.id).apply()
                        }
                    }
                    if (timerPlan.isNotEmpty()) ToolAction(InkIcon.Close, stringResource(R.string.timer_stop)) { timerPlan = ""; sheet = null }
                }
                "stamps" -> {
                    val groups = remember(recentStamps.isEmpty()) { (if (recentStamps.isEmpty()) emptyList() else listOf(RECENT_STAMPS)) + Professions.stampGroups(profession) }
                    val group = stampGroup.takeIf { it in groups } ?: groups.first { it != RECENT_STAMPS }
                    StampPicker(groups, group, { stampGroup = it; preferences.edit().putString("stampGroup", it).apply() }, recentStamps, ::addStamp)
                }
                "study" -> {
                    ToolAction(InkIcon.Study, "AI 扫屏背诵", "识别当前页可见内容，自动遮挡答案和重点") {
                        sheet = null
                        classroom.scanPage(activeCanvas())
                    }
                    // In the order they are used: hide something, practice with it, then the scheduled review.
                    val covers = page.blocks.count { it.kind == InkBlock.Cover }
                    val due = remember(notebook) { dueFlashcards(notebook) }
                    ToolAction(InkIcon.CoverBox, stringResource(R.string.editor_study_draw), stringResource(R.string.editor_study_draw_detail)) { startCovering() }
                    ToolAction(InkIcon.Practice, stringResource(R.string.editor_study_mode),
                        if (covers == 0) stringResource(R.string.editor_study_mode_empty) else pluralStringResource(R.plurals.editor_study_count, covers, covers) + " · " + stringResource(R.string.editor_study_mode_detail)) {
                        if (covers == 0) startCovering()
                        else { canvas?.flushInput(); studying = true; revealedCovers = emptyList(); reviewing = false; reviewQueue = emptyList(); if (mode == CanvasMode.Cover) mode = CanvasMode.Write; sheet = null }
                    }
                    ToolAction(InkIcon.Cards, stringResource(R.string.editor_study_review),
                        if (due.isEmpty()) stringResource(R.string.editor_study_review_none) else pluralStringResource(R.plurals.editor_study_review_detail, due.size, due.size)) {
                        if (due.isNotEmpty()) startReview(due)
                    }
                    ToolAction(InkIcon.SplitHandwriting, "错题复练与薄弱点", "打开错题集查看已收错题与薄弱点练习") {
                        sheet = null
                        classroom.show(jo("type" to "openCoach"))
                    }
                }
                "gestures" -> {
                    TapBindingSettings(tapBindings) { tapBindings = it; it.write(preferences) }
                    FingerSettings()
                    ToolToggle(stringResource(R.string.editor_touch_zoom), "", pinchToZoom, { pinchToZoom = it })
                    FreePanSetting()
                    if (!freePan) ToolToggle(stringResource(R.string.editor_swipe_pages), "", horizontalPageSwipe, { horizontalPageSwipe = it })
                    ToolToggle(stringResource(R.string.editor_long_press_select), "", longPressSelectEnabled, { longPressSelectEnabled = it })
                    ToolToggle(stringResource(R.string.editor_hold_for_shapes), stringResource(R.string.editor_hold_for_shapes_detail), holdForShapes, { holdForShapes = it })
                    HoldGestureSettings(holds, holdForShapes) { holds = it }
                    ToolToggle(stringResource(R.string.editor_straight_highlighter), stringResource(R.string.editor_straight_highlighter_detail), straightHighlighter, { straightHighlighter = it })
                    ToolToggle(
                        stringResource(R.string.editor_scribble_erase),
                        stringResource(R.string.editor_scribble_erase_detail),
                        scribbleEraseV2Enabled,
                        { setScribbleEraseV2Enabled(it); scribble.turn(it) },
                    )
                    PenButtonsSettings(penButtons, { penButtons = it }, Modifier.padding(vertical = 8.dp))
                }
                "customize toolbar" -> {
                    Text(stringResource(R.string.editor_toolbar_show_tools), fontSize = 13.sp, color = ChromeMuted)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.editor_toolbar_on_right), Modifier.weight(1f), fontSize = 14.sp)
                        Switch(railOnRight, onCheckedChange = { railOnRight = it })
                    }
                    // Listed in the bar's own order: drag a grip here, or long-press the bar, to rearrange both.
                    Text(stringResource(R.string.editor_toolbar_reorder_hint), fontSize = 12.sp, color = ChromeMuted)
                    val tools = listOf("Template", "Layers", "Shapes", "Lasso", "Fill", "Laser", "Beautify", "Pressure", "Gestures", "Table", "Stickers", "Stamps", "Sticky", "Study", "Timer", "Ruler", "Zoom", "Page layout", "Text", "Insert", "Web", "Pages", "Page +", "SavePage", "Share")
                        .sortedBy { railOrder.indexOf(it) }
                    ReorderableToolList(railOrder, tools, { railOrder = it }, { saveRailOrder(preferences, railOrder) }) { tool ->
                        Text(toolbarToolLabel(tool), Modifier.weight(1f), fontSize = 14.sp)
                        Switch(checked = tool in toolbarTools, onCheckedChange = { checked -> toolbarTools = if (checked) toolbarTools + tool else toolbarTools - tool; if (tool == "Laser" && !checked) laser.on = false; if (tool == "Beautify" && !checked) setBeautify(false); if (tool == "Study" && !checked) { endReview(); if (mode == CanvasMode.Cover) mode = CanvasMode.Write } })
                    }
                }
                "page layout" -> {
                        listOf("Single Page", "Scroll").forEach { layout ->
                        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable {
                            chooseLayout(layout)
                        }.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(stringResource(if (layout == "Scroll") R.string.editor_layout_scroll else R.string.editor_layout_single_page), fontSize = 14.sp, fontWeight = FontWeight.Medium)
                                Text(if (layout == "Scroll") stringResource(R.string.editor_layout_scroll_detail) else stringResource(R.string.editor_layout_single_detail), fontSize = 11.sp, color = ChromeMuted)
                            }
                                androidx.compose.material3.RadioButton(selected = effectivePageLayout == layout, onClick = {
                                    chooseLayout(layout)
                            })
                        }
                    }
                    HorizontalDivider(color = ChromeLine)
                    FreePanSetting()
                    if (effectivePageLayout == "Scroll") {
                        FingerSettings()
                        SeamlessSetting()
                    }
                }
                "search" -> NotebookSearchPanel(notebook, draft, { draft = it }) { pageIndex = it; sheet = null }
                "more" -> {
                    ToolToggle(stringResource(R.string.editor_show_note_tabs), stringResource(R.string.editor_show_note_tabs_detail), showNoteTabs, {
                        showNoteTabs = it; preferences.edit().putBoolean("showNoteTabs", it).apply()
                    })
                    if (!notebook.infiniteCanvas && "Page layout" !in toolbarTools) {
                        ToolAction(InkIcon.Pages, stringResource(R.string.editor_tool_page_layout),
                            stringResource(if (effectivePageLayout == "Scroll") R.string.editor_layout_scroll else R.string.editor_layout_single_page)) {
                            openToolPanel("page layout")
                        }
                    }
                    ToolAction(InkIcon.Rename, stringResource(R.string.editor_rename_notebook)) { draft = notebook.title; sheet = "rename" }
                    LocalShareNote.current?.let { share -> ToolAction(InkIcon.Share, stringResource(R.string.share_title), stringResource(R.string.share_detail)) { sheet = null; share() } }
                    ToolAction(InkIcon.Search, stringResource(R.string.editor_search)) { draft = ""; sheet = "search" }
                    ToolAction(InkIcon.Spelling, stringResource(R.string.spelling_check), stringResource(R.string.spelling_check_detail)) { sheet = null; assist.checkSpelling() }
                    // Every tool that is not on the bar, one tap away.
                    val hidden = railItems(all = true).filter { it.id !in toolbarTools && it.id !in setOf("Paper", "Pins", "Pan", "Beautify", "Page layout") }
                    if (hidden.isNotEmpty()) androidx.compose.runtime.CompositionLocalProvider(LocalAfterRailTool provides { if (sheet == "more") sheet = null }, LocalRailAsRow provides true) {
                        Column(Modifier.fillMaxWidth().testTag("more-tools"), verticalArrangement = Arrangement.spacedBy(12.dp)) { hidden.forEach { it.content() } }
                    }
                    ToolAction(InkIcon.Dimension, stringResource(R.string.editor_drawing_scale), stringResource(R.string.editor_drawing_scale_detail, DrawingScale.name(drawingScale))) { sheet = "drawing scale" }
                    ToolAction(InkIcon.Tag, stringResource(R.string.editor_notebook_tags)) { selectedIds = emptySet(); draft = ""; sheet = "tags" }
                    ToolAction(InkIcon.Tools, stringResource(R.string.editor_customize_toolbar)) { sheet = "customize toolbar" }
                    if (clipboard.isNotEmpty()) ToolAction(InkIcon.Copy, stringResource(R.string.editor_paste_strokes)) { paste(); sheet = null }
                    ToolAction(InkIcon.Save, stringResource(R.string.editor_save)) { save(); message = resources.getString(R.string.editor_notebook_saved) }
                    ToolAction(InkIcon.Microphone, stringResource(R.string.editor_recordings)) { sheet = "recordings" }
                    if (!notebook.infiniteCanvas) ToolAction(InkIcon.Trash, stringResource(R.string.editor_delete_this_page)) { actionPageId = page.id; sheet = "delete page" }
                    ToolAction(InkIcon.Eraser, if (notebook.infiniteCanvas) stringResource(R.string.editor_clear_canvas) else stringResource(R.string.editor_clear_page)) { sheet = "clear page" }
                }
                "clear page", "delete page" -> {
                    Text(if (dialog == "clear page") stringResource(R.string.editor_clear_page_question) else stringResource(R.string.editor_delete_page_question), fontSize = 14.sp)
                    TextButton(onClick = {
                        if (dialog == "clear page") {
                            canvas?.flushInput()
                            applyPage(page.copy(strokes = page.strokes.filterNot { editableLayer(it.layerId) }, texts = page.texts.filterNot { editableLayer(it.layerId) }, images = page.images.filterNot { editableLayer(it.layerId) }))
                            selectedIds = emptySet(); canvas?.deselectObject()
                        }
                        else {
                            val pages = notebook.pages.filterNot { it.id == actionPageId }
                            if (pages.isNotEmpty()) { onNotebookChange(notebook.copy(pages = pages, updatedAt = System.currentTimeMillis())); pageIndex = pageIndex.coerceAtMost(pages.lastIndex) }
                        }
                        sheet = null
                    }) { Text(if (dialog == "clear page") stringResource(R.string.editor_clear_page) else stringResource(R.string.editor_delete_page)) }
                }
            }
        }
    }
    confirmAllPages?.let { template ->
        AlertDialog(onDismissRequest = { confirmAllPages = null }, title = { Text(stringResource(R.string.editor_template_remove_all_title)) },
            text = { Text(stringResource(R.string.editor_template_remove_all_text)) },
            confirmButton = { TextButton(onClick = {
                if (template.startsWith(OWN_PREFIX)) ownFlow.templates.find(template.removePrefix(OWN_PREFIX))?.let { repository.importTemplate(Uri.fromFile(it), notebook.id, page.id, 0, true); sheet = null }
                else changeAllPages { target -> target.withoutTemplatePicture().let { if (template.isEmpty()) it else it.copy(template = template) } }
                confirmAllPages = null
            }, modifier = Modifier.testTag("confirm-remove-templates")) { Text(stringResource(R.string.editor_template_remove_all_confirm)) } },
            dismissButton = { TextButton(onClick = { confirmAllPages = null }) { Text(stringResource(R.string.editor_cancel)) } })
    }
    ownFlow.Dialogs()
    templatePdf?.let { uri ->
        val target = importPageId
        fun close() { templatePdf = null; importPageId = null }
        PdfPageDialog(templatePdfPages, key = uri, onUse = { number -> if (target != null) repository.importTemplate(Uri.parse(uri), notebook.id, target, number - 1, templateForAll); close() }, onDismiss = ::close)
    }
    message?.let { text -> AlertDialog(onDismissRequest = { message = null }, title = { Text(stringResource(R.string.app_name)) }, text = { Text(text) }, confirmButton = { TextButton(onClick = { message = null }) { Text(stringResource(R.string.editor_ok)) } }) }
    pendingPin?.let { location -> AlertDialog(onDismissRequest = { pendingPin = null }, title = { Text(if (editingPin == null) stringResource(R.string.editor_add_pin) else stringResource(R.string.editor_rename_pin)) },
        text = { OutlinedTextField(pinName, { pinName = it }, label = { Text(stringResource(R.string.editor_pin_name)) }, singleLine = true) },
        confirmButton = { TextButton(enabled = pinName.isNotBlank(), onClick = {
            val current = latestNotebook
            val pin = editingPin?.copy(name = pinName.trim()) ?: CanvasPin(name = pinName.trim(), x = location.x, y = location.y, zoom = zoom)
            latestOnChange(current.copy(pins = if (editingPin == null) current.pins + pin else current.pins.map { if (it.id == pin.id) pin else it }, updatedAt = System.currentTimeMillis()))
            pendingPin = null; editingPin = null
        }) { Text(stringResource(R.string.editor_save_pin)) } }, dismissButton = { TextButton(onClick = { pendingPin = null }) { Text(stringResource(R.string.editor_cancel)) } }) }
    markerToDelete?.let { id -> AlertDialog(
        onDismissRequest = { markerToDelete = null },
        title = { Text(stringResource(R.string.editor_remove_marker_question)) },
        text = { Text(stringResource(R.string.editor_remove_marker_detail)) },
        confirmButton = { TextButton(onClick = {
            canvas?.flushInput()
            applyPage(page.copy(texts = page.texts.filterNot { it.id == id && editableLayer(it.layerId) }))
            canvas?.deselectObject(); markerToDelete = null
        }) { Text(stringResource(R.string.editor_remove)) } },
        dismissButton = { TextButton(onClick = { markerToDelete = null }) { Text(stringResource(R.string.editor_cancel)) } },
    ) }

    @Composable fun OverviewSidebarPanel(modifier: Modifier = Modifier) {
        val side = desk.target
        val sideNote = side?.note
        val activeNote = sideNote ?: latestNotebook
        if (activeNote.infiniteCanvas) return
        val activePageId = side?.pageId ?: page.id
        val activePageIndex = if (side != null && sideNote != null) {
            sideNote.pages.indexOfFirst { it.id == activePageId }.coerceAtLeast(0)
        } else {
            safeIndex
        }
        val rtl = androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl
        val paneBadge = if (classroom.paired) desk.paneBadgeLabel(rtl) else null
        DocumentOverviewSidebar(
            notebook = activeNote,
            currentPageId = activePageId,
            currentPageIndex = activePageIndex,
            paneBadge = paneBadge,
            onJumpToPage = { targetId, targetIdx ->
                if (side != null && sideNote != null) {
                    side.focusPage(desk, targetId)
                    side.scrollTo?.invoke(targetIdx)
                } else {
                    canvas?.flushInput()
                    val clamped = targetIdx.coerceIn(0, latestNotebook.pages.lastIndex)
                    if (effectivePageLayout == "Scroll") {
                        touchedPage = clamped
                        pageListState.requestScrollToItem(clamped)
                    }
                    pageIndex = clamped
                }
            },
            onOpenPageGrid = if (side == null) {
                {
                    canvas?.flushInput()
                    showOverviewSidebar = false
                    showPages = true
                }
            } else null,
            onClose = { showOverviewSidebar = false },
            modifier = modifier,
        )
    }

    @Composable fun Rail() {
        val items = railItems(all = false)
        Column(Modifier.width(49.dp).fillMaxHeight().background(FolioColors.Surface)) {
            ReorderableRail(railOrder, items, { railOrder = it }, { saveRailOrder(preferences, railOrder) }) {
                InkRailButton(InkIcon.More, stringResource(R.string.editor_more), { openToolPanel("more") })
            }
        }
    }
    // Read tool state inside the AndroidView update so the two canvases always see the same preset.
    fun configureSecond(v: InkCanvasView, editor: DeskPage) {
        bindPaste(v, editor.pageId, editor)
        v.studying = studying
        v.revealedCovers = revealedCovers.toSet()
        v.onCoverTapped = ::toggleCover
        v.brush=selectedBrush
        v.threshold=threshold
        v.pressureCurve=pressureCurve; v.pressureCurveEnabled=pressureCurveEnabled
        v.velocityCurve=velocityCurve; v.velocityCurveEnabled=velocityCurveEnabled
        v.tiltCurve=tiltCurve; v.tiltCurveEnabled=tiltCurveEnabled
        v.mode=mode
        v.eraserMode=eraserMode; v.eraserWidth=eraserWidth
        v.eraseActiveLayerOnly=eraseActiveLayerOnly
        v.lassoKind=lassoKind; v.rulerVisible=rulerOn
        v.shapeKind=shape; v.shapeColor=shapeColor; v.shapeWidth=shapeWidth
        v.shapeLineStyle=shapeLineStyle; v.shapeFilled=shapeFilled
        v.shapeFillColor=shapeFillColor; v.shapeBorderNone=shapeBorderNone; v.fillColor=fillColor
        v.onColorPicked = { picked ->
            val receiver = pageColorReceiver
            pageColorReceiver=null; mode=colorReturnMode; sheet=colorReturnSheet; receiver?.invoke(picked)
        }
        v.fingerDrawing=fingerDrawing; v.pinchToZoomEnabled=pinchToZoom
        v.penButtons=penButtons
        v.onPenButton={ action -> editor.paneId?.let(desk::activatePane) ?: run { desk.sideActive = true }; penButton(action) }
        v.holdForShapes=holdForShapes; v.holdErases=holds.erases; v.holdMillis=holds.millis
        v.scribbleErases=scribbleEraseV2Enabled; v.onScribbleErased=scribble::erased
        v.straightHighlighter=straightHighlighter; v.drawingScale=drawingScale
        v.onEraseFinished={ if(autoReturnToPen) { selectedBrush=previousPen; mode=CanvasMode.Write } }
        v.longPressSelectEnabled=longPressSelectEnabled && fingerDrawing
        v.onLongPressSelection={ obj -> mode=if(obj) CanvasMode.Objects else CanvasMode.MoveSelection; sheet=null }
        v.selectedStrokeIds=editor.selected
        v.onSelectionChanged={ ids ->
            editor.selected=ids
            if(ids.isEmpty() && mode==CanvasMode.MoveSelection) mode=CanvasMode.Lasso
            if(ids.isNotEmpty() && lassoAutoSwitch && mode==CanvasMode.Lasso) { selectedBrush=previousPen; mode=CanvasMode.Write }
        }
        v.canPaste=clipboard.isNotEmpty() || !objectClipboard.isEmpty()
        v.onCanvasAction = act@{ action ->
            v.flushInput()
            val source=editor.latest() ?: return@act
            when(action) {
                CanvasAction.Edit -> source.texts.firstOrNull { it.id == editor.objectId && it.kind == "plain" && v.editable(it.layerId) }?.let {
                    editingSide = editor; editingTextId = it.id; draft = it.text; sheet = "edit text"
                }
                CanvasAction.Copy, CanvasAction.Cut -> {
                    val group=v.groupItems()
                    val picked=if(group!=null) ObjectClipboard(group.images,group.texts,group.strokes,group.blocks)
                    else ObjectClipboard(source.images.filter { it.id==editor.objectId },source.texts.filter { it.id==editor.objectId },
                        source.strokes.filter { it.id in editor.selected })
                    if(picked.isEmpty()) return@act
                    copiedPageShape=v.pageShape; objectClipboard=picked; clipboard=emptyList()
                    if(action==CanvasAction.Cut) {
                        if(group!=null) v.runGroupAction(CanvasAction.Delete)
                        else editor.applyPage { it.copy(images=it.images-picked.images.toSet(),texts=it.texts-picked.texts.toSet(),
                            strokes=it.strokes-picked.strokes.toSet()) }
                        editor.selected=emptySet(); v.deselectObject()
                    }
                }
                CanvasAction.Paste -> {
                    val copied=if(clipboard.isNotEmpty()) ObjectClipboard(strokes=clipboard) else objectClipboard
                    val paste=copied.forPageShape(copiedPageShape, v.pageShape).pasted(v.activeLayerId,-1f,editor.note?.infiniteCanvas==true)
                    editor.applyPage { it.copy(images=it.images+paste.images,texts=it.texts+paste.texts,
                        strokes=it.strokes+paste.strokes,blocks=it.blocks+paste.blocks) }
                }
                else -> message="请将这本笔记作为主本打开后使用此操作"
            }
        }
        v.onGroupAction=v.onCanvasAction
    }
    val questionViews = remember(notebook.id, effectivePageLayout) { mutableMapOf<String,java.lang.ref.WeakReference<InkCanvasView>>() }
    val splitLesson = (classroom.mode == 2 && !classroom.minimized) || (desk.docked && !classroom.paired)
    val displayDensity = androidx.compose.ui.platform.LocalDensity.current
    val initialWidth = LocalConfiguration.current.screenWidthDp.dp
    var available by remember { mutableStateOf(initialWidth) }
    val splitWidth = if (splitLesson) classroom.splitWidth(available) else 0.dp
    val direction = androidx.compose.ui.platform.LocalLayoutDirection.current
    val splitTabs = remember(classroom, notebook.id, direction) { TabSplitState(classroom, notebook.id, direction == androidx.compose.ui.unit.LayoutDirection.Rtl) }
    val tabActions = TabSplitActions(splitTabs, tabHistory, recentNotes, coach.selecting != null,
        flushMain = {
            canvas?.flushInput()
            questionViews.values.forEach { it.get()?.takeIf { v -> v.isAttachedToWindow && (v.writing || v.hasPendingEdits) }?.flushInput() }
        },
        rememberMain = {
            tabHistory.save(notebook.id, page, undoStack, redoStack, canvas,
                if (effectivePageLayout == "Scroll") pageListState.tabScroll(notebook, documentZoom, documentPanX, drawingViewportWidthPx, scrollFit(pageFit.fit, pageAspect)) else null)
        }, navigate = { onNavigateNotebook(it, null) }, mainCanvas = { canvas })
    val deskReading = DeskReading(
        portraitAspect, notebookFit(pageFit.fit, true), pageLayout == "Scroll", freePanSetting,
        singleFingerSwipe, horizontalPageSwipe, pinchToZoom, mode, rulerOn, seamlessReading, showPaperMap,
    )
    Box(Modifier.fillMaxSize().background(FolioColors.Surface).onGloballyPositioned { splitTabs.root = it }
        .onSizeChanged { available=with(displayDensity){it.width.toDp()} }) {
        val shared = desk.isMultiPane
        val compactBar = LocalConfiguration.current.screenWidthDp < 600
        NotebookDeskLayout(classroom, splitWidth, railOnRight, header = {
            if (!focusMode) {
                if (showNoteTabs) androidx.compose.material3.MaterialTheme(colorScheme = androidx.compose.material3.MaterialTheme.colorScheme.copy(
                    primary = ChromeInk, onSurface = ChromeInk, surface = FolioColors.Surface, secondaryContainer = com.allient.folio.FolioBrand.SageSoft,
                    surfaceVariant = FolioColors.SurfaceRaised, surfaceContainerHigh = FolioColors.SurfaceRaised, onSurfaceVariant = ChromeMuted,
                )) {
                    DocumentTabs(recentNotes, desk.activeNoteId(notebook.id), split = splitTabs,
                        listTitle = stringResource(R.string.editor_recent_notes), tagPrefix = "notebook-note", height = 40.dp,
                        onHideTabs = {
                            showNoteTabs = false
                            preferences.edit().putBoolean("showNoteTabs", false).apply()
                            android.widget.Toast.makeText(context, "已隐藏标签栏，可从右上角或「更多」重新打开", android.widget.Toast.LENGTH_SHORT).show()
                        },
                        onCloseOthers = {
                            val activeId = desk.activeNoteId(notebook.id)
                            closedNoteTabs = (closedNoteTabs + recentNotes.map { it.id }.filter { it != activeId && it != notebook.id }).toList().takeLast(128).toSet()
                            preferences.edit().putStringSet("closedNoteTabs", closedNoteTabs).apply()
                        },
                        onSelect = { id -> save(); tabActions.switchTab(id) },
                        onClose = { id ->
                            closedNoteTabs = (closedNoteTabs + id).toList().takeLast(128).toSet()
                            preferences.edit().putStringSet("closedNoteTabs", closedNoteTabs).apply()
                            if (id == notebook.id) {
                                val next = recentNotes.firstOrNull { it.id != id }
                                save()
                                if (next == null) { tabActions.flush(); onBack() } else tabActions.navigateMain(next.id)
                            }
                        },
                    )
                }
                // Single-row tablet pen bar (same height as 1.0.77-dev: focus/back, pens, eraser,
                // grouped study/capture pill, undo/redo/pages) and 2-row compact layout on phones.
                // AI Coach uses its original floating capsule when 伴学 is toggled ON — zero extra top row!
                val focusAndBack: @Composable () -> Unit = {
                    InkToolButton(InkIcon.Expand, stringResource(R.string.editor_focus_mode), { focusMode = true }, Modifier.width(44.dp), buttonSize = 44.dp, tag = english.getString(R.string.editor_focus_mode))
                    Box(Modifier.width(1.dp).height(44.dp).background(ChromeLine))
                    InkToolButton(InkIcon.HomeBack, backLabel, { save(); onBack() }, buttonSize = 44.dp)
                    val activeSidebarNote = desk.target?.note ?: latestNotebook
                    if (!activeSidebarNote.infiniteCanvas) {
                        InkToolButton(
                            InkIcon.SidebarToggle,
                            "文档目录",
                            {
                                activeCanvas()?.flushInput()
                                showOverviewSidebar = !showOverviewSidebar
                            },
                            selected = showOverviewSidebar,
                            buttonSize = 42.dp,
                            iconSize = 20.dp,
                            tint = if (showOverviewSidebar) FolioColors.SageStrong else ChromeInk,
                            tag = "doc-sidebar",
                        )
                    }
                }
                val studyPill: @Composable () -> Unit = {
                    var questionMenu by remember { mutableStateOf(false) }
                    val selectedWidget = page.images.firstOrNull { it.id == selectedObjectId && File(it.path).name.startsWith("lesson-") }
                    val aiOpen = classroom.mode == 2 && !classroom.minimized
                    Surface(
                        modifier = Modifier.testTag("pen-bar-study-pill"),
                        shape = RoundedCornerShape(999.dp),
                        color = FolioColors.Surface,
                        border = androidx.compose.foundation.BorderStroke(1.dp, ChromeLine),
                        shadowElevation = 1.5.dp,
                    ) {
                        Row(
                            Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            @Composable fun PillItem(
                                icon: InkIcon,
                                label: String,
                                tag: String,
                                active: Boolean = false,
                                onClick: () -> Unit,
                            ) {
                                val fg = if (active) FolioColors.SageText else ChromeInk
                                Column(
                                    modifier = Modifier
                                        .height(38.dp)
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(if (active) FolioColors.AccentSoft else Color.Transparent)
                                        .testTag(tag)
                                        .clickable(role = Role.Button) {
                                            if (tag != "insert-space") cancelSpace()
                                            onClick()
                                        }
                                        .semantics { selected = active }
                                        .padding(horizontal = 6.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.Center,
                                ) {
                                    InkSymbol(icon, Modifier.size(15.dp), color = fg)
                                    Text(
                                        label,
                                        color = fg,
                                        fontSize = 9.5.sp,
                                        lineHeight = 11.5.sp,
                                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                        maxLines = 1,
                                    )
                                }
                            }
                            var splitMenu by remember { mutableStateOf(false) }
                            Box {
                                PillItem(
                                    icon = InkIcon.SplitCurrent,
                                    label = if (!desk.isMultiPane) "双开" else "分屏·${desk.paneCount}",
                                    tag = "study-dual-btn",
                                    active = desk.isMultiPane && !desk.rainActive,
                                ) {
                                    activeCanvas()?.flushInput()
                                    if (!desk.isMultiPane) {
                                        desk.pickerMode = SplitPickerMode.OpenOrReplace
                                        desk.picker = true
                                    } else {
                                        splitMenu = true
                                    }
                                }
                                DropdownMenu(splitMenu, { splitMenu = false }) {
                                    DropdownMenuItem(
                                        text = { Text("＋ 加一栏（${desk.paneCount}/${desk.maxPanesAllowed()} 栏）") },
                                        onClick = {
                                            splitMenu = false
                                            if (desk.canAddPane()) {
                                                desk.pickerMode = SplitPickerMode.AddPane
                                                desk.pickerInsertIndex = desk.paneOrder.size
                                                desk.picker = true
                                            } else {
                                                android.widget.Toast.makeText(
                                                    context,
                                                    "当前屏幕宽度最多支持 ${desk.maxPanesAllowed()} 栏分屏",
                                                    android.widget.Toast.LENGTH_SHORT,
                                                ).show()
                                            }
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("换当前栏笔记") },
                                        onClick = {
                                            splitMenu = false
                                            desk.pickerMode = SplitPickerMode.OpenOrReplace
                                            desk.picker = true
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text(if (desk.paneCount == 2) "交换左右位置" else "轮换分屏顺序") },
                                        onClick = {
                                            splitMenu = false
                                            desk.swapOrRotatePanes()
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("关闭当前栏") },
                                        onClick = {
                                            splitMenu = false
                                            splitTabs.request = TabRequest.ClosePane(desk.activePaneId)
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("退出全部分屏") },
                                        onClick = {
                                            splitMenu = false
                                            desk.closeAllExtraPanes()
                                        },
                                    )
                                }
                            }
                            PillItem(InkIcon.SplitVertical, "插入空白", "insert-space", space != null, ::beginSpace)
                            PillItem(
                                icon = InkIcon.RainClass,
                                label = "雨课堂",
                                tag = "action-rain-classroom",
                                active = desk.rainActive,
                            ) {
                                activeCanvas()?.flushInput()
                                desk.rain = true
                            }
                            Box {
                                PillItem(
                                    icon = InkIcon.RectangleSelect,
                                    label = "圈题",
                                    tag = "study-question-btn",
                                    active = classroom.capture != null,
                                ) { questionMenu = true }
                                DropdownMenu(questionMenu, { questionMenu = false }) {
                                    QuestionShape.entries.filter { it != QuestionShape.Scan }.forEach { qShape ->
                                        DropdownMenuItem(text = { Text(qShape.label) }, onClick = {
                                            questionMenu = false
                                            activeCanvas()?.flushInput()
                                            desk.captureSide = desk.target != null
                                            classroom.capture = qShape
                                        })
                                    }
                                }
                            }
                            PillItem(
                                icon = InkIcon.Study,
                                label = "扫屏背诵",
                                tag = "study-scan-btn",
                                active = classroom.scan != null,
                            ) { classroom.scanPage(activeCanvas()) }
                            PillItem(
                                icon = InkIcon.Cards,
                                label = if (classroom.minimized) "展开 AI" else if (selectedWidget != null) "打开组件" else "AI",
                                tag = "study-ai-btn",
                                active = aiOpen,
                            ) {
                                if (selectedWidget != null && !classroom.minimized) {
                                    scope.launch {
                                        try {
                                            classroom.show(withContext(Dispatchers.IO) { openLessonWidget(context, selectedWidget) })
                                        } catch (e: kotlinx.coroutines.CancellationException) {
                                            throw e
                                        } catch (_: Exception) {
                                            android.widget.Toast.makeText(context, "无法读取组件", android.widget.Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                } else if (aiOpen) {
                                    classroom.minimized = true
                                } else {
                                    classroom.show()
                                }
                            }
                            PillItem(
                                icon = InkIcon.SplitHandwriting,
                                label = if (coach.open) "伴学中" else "伴学",
                                tag = "study-coach-toggle",
                                active = coach.open,
                            ) {
                                coach.open = !coach.open
                                if (coach.open) coach.collapsed = false else coach.forgetOtherPane()
                            }
                            PillItem(
                                icon = InkIcon.Sticky,
                                label = "草稿",
                                tag = "action-floating-scratchpad",
                                active = floatingScratchpad.visible && !floatingScratchpad.collapsed,
                            ) {
                                activeCanvas()?.flushInput()
                                floatingScratchpad.toggleOpen()
                            }
                            PillItem(
                                icon = InkIcon.Screenshot,
                                label = "截屏",
                                tag = "action-screen-capture",
                                active = screenCapture.isActive,
                            ) {
                                activeCanvas()?.flushInput()
                                screenCapture.startDefaultCapture()
                            }
                        }
                    }
                }
                val penStrip: @Composable (Modifier) -> Unit = { room ->
                    Box(room, contentAlignment = Alignment.CenterStart) {
                    BrushPresetBar(brushState.presets, selectedBrush.presetId, highlighted = !laser.on && !selectedBrush.eraser && mode == CanvasMode.Write && sheet == null,
                        reselectOpensSettings = mode == CanvasMode.Write && !laser.on, maxVisible = brushState.presets.size, settingsOpen = showBrush, onSettingsOpenChange = { showBrush = it },
                        onSelect = { brush -> laser.on = false; selectedBrush = brush; mode = CanvasMode.Write; selectedIds = emptySet(); desk.secondary?.selected=emptySet() }, onMove = brushState::move) {
                        BrushSettings(selectedBrush, brushState.options, ::updateBrush, ::addBrush, ::deleteBrush, ::pickPageColor)
                    }
                    }
                }
                val eraserButton: @Composable () -> Unit = {
                    InkToolButton(InkIcon.Eraser, stringResource(R.string.editor_eraser), {
                        laser.on = false
                        if (selectedBrush.eraser && mode == CanvasMode.Write) sheet = "eraser" else selectEraser()
                    }, selected = selectedBrush.eraser && mode == CanvasMode.Write && sheet == null, tag = english.getString(R.string.editor_eraser), buttonSize = 42.dp)
                }
                val scribbleSign: @Composable () -> Unit = {
                    ScribbleSign(scribble, if(desk.target!=null) desk.target?.undo?.lastOrNull() else undoStack.lastOrNull(), ::undo, tag = english.getString(R.string.editor_scribble_erase))
                }
                val historyAndPages: @Composable () -> Unit = {
                    val side=desk.target
                    if (shared && !compactBar) {
                        val label = if (classroom.paired) {
                            desk.paneBadgeLabel(direction == androidx.compose.ui.unit.LayoutDirection.Rtl) ?: "主本"
                        } else if (side != null) "副页" else "主本"
                        Text(label, Modifier.padding(horizontal = 4.dp), color = FolioColors.SageText, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                    }
                    InkToolButton(InkIcon.Undo, stringResource(R.string.editor_undo), ::undo, enabled = (side?.undo ?: undoStack).isNotEmpty(), tag = english.getString(R.string.editor_undo), buttonSize = 38.dp)
                    InkToolButton(InkIcon.Redo, stringResource(R.string.editor_redo), ::redo, enabled = (side?.redo ?: redoStack).isNotEmpty(), tag = english.getString(R.string.editor_redo), buttonSize = 38.dp)
                    ChromeDivider()
                    if(side != null) {
                        val current = side.index
                        val count = side.note?.pages?.size ?: 0
                        if(side.note?.infiniteCanvas == true) {
                            TextButton({ side.view?.resetViewport() }) { Text("复位") }
                        } else {
                            InkToolButton(InkIcon.Previous, stringResource(R.string.editor_previous_page), { side.turn(desk,-1) }, enabled=current>0 && classroom.capture==null, buttonSize=34.dp)
                            Box(Modifier.width(34.dp).height(44.dp),contentAlignment=Alignment.Center) { Text("${current+1}/$count",fontSize=11.sp) }
                            InkToolButton(InkIcon.Next, stringResource(R.string.editor_next_page), { side.turn(desk,1) }, enabled=current+1<count && classroom.capture==null, buttonSize=34.dp)
                        }
                    } else if (!notebook.infiniteCanvas) {
                    val pageManagerLabel = stringResource(R.string.editor_page_manager_position, safeIndex + 1, notebook.pages.size)
                    InkToolButton(InkIcon.Previous, stringResource(R.string.editor_previous_page), { canvas?.flushInput(); pageIndex = safeIndex - 1 }, enabled = safeIndex > 0, buttonSize = 34.dp, tag = english.getString(R.string.editor_previous_page))
                    Box(Modifier.width(34.dp).height(44.dp).clickable { canvas?.flushInput(); showPages = true }.semantics { contentDescription = pageManagerLabel }, contentAlignment = Alignment.Center) { Text("${safeIndex + 1}/${notebook.pages.size}", fontSize = 11.sp) }
                    if (safeIndex < notebook.pages.lastIndex) InkToolButton(InkIcon.Next, stringResource(R.string.editor_next_page), { canvas?.flushInput(); pageIndex = safeIndex + 1 }, buttonSize = 34.dp, tag = english.getString(R.string.editor_next_page))
                    else InkToolButton(InkIcon.PlusSmall, stringResource(R.string.editor_add_page), { addPage("Last Page") }, buttonSize = 34.dp, tag = english.getString(R.string.editor_add_page))
                    } else InkToolButton(InkIcon.Tag, stringResource(R.string.editor_canvas_pins), { sheet = "pins" }, tag = english.getString(R.string.editor_canvas_pins))
                }
                val saveRetry: @Composable () -> Unit = {
                    if (!showNoteTabs) {
                        Surface(
                            modifier = Modifier
                                .padding(horizontal = 3.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .clickable(role = Role.Button) {
                                    showNoteTabs = true
                                    preferences.edit().putBoolean("showNoteTabs", true).apply()
                                }
                                .testTag("restore-note-tabs")
                                .semantics { contentDescription = "显示笔记标签栏" },
                            shape = RoundedCornerShape(8.dp),
                            color = FolioColors.AccentSoft,
                            border = androidx.compose.foundation.BorderStroke(1.dp, FolioColors.Sage.copy(alpha = 0.45f)),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                InkSymbol(InkIcon.Pages, Modifier.size(13.dp), FolioColors.SageText)
                                Text("▾", fontSize = 11.sp, color = FolioColors.SageText)
                            }
                        }
                    }
                    if (saveError != null) InkToolButton(InkIcon.More, stringResource(R.string.editor_save_failed_retry), { message = saveError; save() }, tag = english.getString(R.string.editor_save_failed_retry))
                }
                if (compactBar) Column(Modifier.fillMaxWidth().background(FolioColors.Surface)) {
                    Row(Modifier.fillMaxWidth().height(48.dp).testTag("editor-top-bar"), verticalAlignment = Alignment.CenterVertically) {
                        focusAndBack()
                        Spacer(Modifier.weight(1f))
                        historyAndPages()
                        saveRetry()
                    }
                    Box(Modifier.fillMaxWidth().height(1.dp).background(ChromeLine))
                    Row(
                        Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 4.dp).testTag("editor-pen-bar"),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        penStrip(Modifier.widthIn(min = 100.dp, max = 152.dp))
                        ChromeDivider()
                        eraserButton()
                        scribbleSign()
                        ChromeDivider()
                        Box(
                            Modifier.weight(1f).horizontalScroll(rememberScrollState()).padding(vertical = 2.dp),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            studyPill()
                        }
                    }
                } else Row(
                    Modifier.fillMaxWidth().height(54.dp).background(FolioColors.Surface).testTag("editor-pen-bar"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    focusAndBack()
                    ChromeDivider()
                    penStrip(Modifier.widthIn(min = 108.dp, max = 212.dp))
                    ChromeDivider()
                    eraserButton()
                    scribbleSign()
                    ChromeDivider()
                    Box(
                        Modifier.weight(1f).horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp, vertical = 2.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        studyPill()
                    }
                    ChromeDivider()
                    historyAndPages()
                    saveRetry()
                    Spacer(Modifier.width(3.dp))
                }
                Box(Modifier.fillMaxWidth().height(1.dp).background(ChromeLine))
            }
        }, rail = {
            if (!focusMode) Row(Modifier.fillMaxHeight()) {
                if (railOnRight) {
                    if (showOverviewSidebar && !compactBar) {
                        Box(Modifier.width(1.dp).fillMaxHeight().background(ChromeLine))
                        OverviewSidebarPanel(Modifier.width(264.dp))
                    }
                    Box(Modifier.width(1.dp).fillMaxHeight().background(ChromeLine))
                    Rail()
                } else {
                    Rail()
                    Box(Modifier.width(1.dp).fillMaxHeight().background(ChromeLine))
                    if (showOverviewSidebar && !compactBar) {
                        OverviewSidebarPanel(Modifier.width(264.dp))
                        Box(Modifier.width(1.dp).fillMaxHeight().background(ChromeLine))
                    }
                }
            }
        }, main = {
            WebSplit(web, Modifier.fillMaxSize(), assist::sendPage, assist::addPicture) { Row(Modifier.fillMaxSize()) {
                if (!classroom.paired && !focusMode && !railOnRight) {
                    Rail()
                    Box(Modifier.width(1.dp).fillMaxHeight().background(ChromeLine))
                    if (showOverviewSidebar && !compactBar) {
                        OverviewSidebarPanel(Modifier.width(264.dp))
                        Box(Modifier.width(1.dp).fillMaxHeight().background(ChromeLine))
                    }
                }
                val spellingMarks = assist.marks(page)
                Box(Modifier.weight(1f).fillMaxHeight().clipToBounds().onSizeChanged { drawingViewportWidthPx = it.width; drawingViewportHeightPx = it.height }) {
                    val fastScroll = remember { FastScrollState() }
                    // Scroll layout with a writing tool: the list scrolls and pinches for the pages without consuming the
                    // fingers, so a pen landing beside a hand still reaches its page (see DocumentPenState).
                    val penState = remember { DocumentPenState() }
                    val sharesPen = effectivePageLayout == "Scroll" && !notebook.infiniteCanvas && mode == CanvasMode.Write
                    val takeFingers = { penState.pinched = true; penState.takeFingers() }
                    val fastScrollAtStart = fastScrollOnOuterStart(
                        paired = classroom.paired,
                        deskLeft = desk.left,
                        sideDockedRight = desk.docked && !desk.left && classroom.mode == 2 && !classroom.minimized,
                        webSplit = web.split,
                    )
                    val subtleFastScroll = classroom.paired || web.split || (desk.docked && classroom.mode == 2 && !classroom.minimized)
                    Box(Modifier.fillMaxSize().fastScrollDrag(fastScroll, stylusDrags = mode == CanvasMode.Pan && !laser.on,
                        take = if (sharesPen && !laser.on) takeFingers else null,
                        atStart = fastScrollAtStart, subtle = subtleFastScroll)) {
                    val documentRuler = remember { DocumentRulerState() }
                    val latestMainPage by rememberUpdatedState(page)
                    val latestMainLayer by rememberUpdatedState(activeLayer)
                    val latestMainInfinite by rememberUpdatedState(notebook.infiniteCanvas)
                    DisposableEffect(crossPaneDrag, notebook.id) {
                        crossPaneDrag.registerPane(
                            PaneDropTarget(
                                paneId = MAIN_PANE_ID,
                                boundsInWindow = PaneBounds(
                                    coachMainOrigin.x,
                                    coachMainOrigin.y,
                                    coachMainOrigin.x + coachMainSize.width,
                                    coachMainOrigin.y + coachMainSize.height,
                                ),
                                zOrder = 0,
                                isInfiniteCanvas = latestMainInfinite,
                                pageAspect = canvas?.pageShape ?: pageAspect.takeIf { it > 0f } ?: 1.6f,
                                screenToPage = { sx, sy -> canvas?.windowToPagePoint(sx, sy) },
                                onDrop = { event ->
                                    val targetPage = latestMainPage
                                    val layer = targetPage.layers.firstOrNull { it.id == latestMainLayer && it.visible && !it.locked }?.id
                                        ?: targetPage.layers.lastOrNull { it.visible && !it.locked }?.id
                                        ?: return@PaneDropTarget false
                                    val targetAspect = canvas?.pageShape ?: pageAspect.takeIf { it > 0f } ?: 1.6f
                                    val outcome = CrossPanePageDropper.applyDrop(
                                        page = targetPage,
                                        event = event,
                                        targetLayerId = layer,
                                        infiniteCanvas = latestMainInfinite,
                                        targetPageAspect = targetAspect,
                                    )
                                    desk.activatePane(MAIN_PANE_ID)
                                    applyPage(outcome.updatedPage)
                                    if (outcome.insertedStrokeIds.isNotEmpty()) {
                                        selectedIds = outcome.insertedStrokeIds
                                        canvas?.post { canvas?.selectedStrokeIds = outcome.insertedStrokeIds }
                                    }
                                    outcome.insertedImageId?.let { id -> canvas?.post { canvas?.selectObject(id, isText = false) } }
                                    true
                                },
                                onRemoveFromSource = { payload ->
                                    applyPage(CrossPanePageDropper.removeFromPage(latestMainPage, payload))
                                },
                            ),
                        )
                        onDispose { crossPaneDrag.unregisterPane(MAIN_PANE_ID) }
                    }
                    Box(Modifier.fillMaxSize().onGloballyPositioned {
                        coachMainOrigin = it.positionInWindow()
                        coachMainSize = it.size
                        splitTabs.paper = it
                        crossPaneDrag.updatePaneBounds(
                            MAIN_PANE_ID,
                            PaneBounds(coachMainOrigin.x, coachMainOrigin.y, coachMainOrigin.x + coachMainSize.width, coachMainOrigin.y + coachMainSize.height),
                        )
                    }.tapShortcuts(shortcuts, MAIN_PANE_ID) {
                        studying || reviewing || penState.blocksNavigation(android.os.SystemClock.uptimeMillis())
                    }.laserPointer(laser, fingerDrawing).documentRuler(documentRuler, rulerOn && effectivePageLayout == "Scroll", { documentZoom }, penState::blocks)) {
                        if (effectivePageLayout == "Scroll") {
                            androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) {
                                val pageWidthPx = constraints.maxWidth.toFloat().coerceAtLeast(1f)
                                val pageShape = pageAspect.takeIf { it > 0f } ?: (constraints.maxHeight / pageWidthPx)
                                // Use the same integer document height as InkCanvasView before scaling.
                                val baseHeightPx = (pageWidthPx * pageShape).toInt().coerceAtLeast(1).toFloat()
                                val pageHeight = with(androidx.compose.ui.platform.LocalDensity.current) { baseHeightPx.toDp() }
                                val grip = with(androidx.compose.ui.platform.LocalDensity.current) { 48.dp.toPx() }
                                fun bounded(x: Float, at: Float) = when {
                                    freePan -> paperOffset(x, pageWidthPx, pageWidthPx * at, grip)
                                    at <= 1f -> pageWidthPx * (1f - at) / 2f
                                    else -> x.coerceIn(pageWidthPx * (1f - at), 0f)
                                }
                                val pinchAnchor = remember(pageListState) { PinchListAnchor(pageListState) }
                                LazyColumn(state = pageListState, modifier = Modifier.fillMaxSize().background(Color(PAGE_DESK_COLOR))
                                    .documentGestures(pageListState, documentPreview, penState,
                                        oneFinger = singleFingerSwipe && !fingerDrawing && mode !in listOf(CanvasMode.FreeZoom, CanvasMode.ZoomWindow, CanvasMode.Cover),
                                        slide = true, pinch = pinchToZoom, writing = sharesPen, zoomRange = .25f..5f,
                                        zoom = { documentZoom }, left = { bounded(documentPanX, documentZoom) }, bound = ::bounded,
                                        commit = { next, x ->
                                            documentPanX = x; documentZoom = next; zoom = next
                                            coach.bumpViewport()
                                        },
                                        held = { documentRuler.held || fastScroll.held },
                                        scroll = { scrollPages(it) }, finishPull = { releaseScrollPull(it) })
                                    .graphicsLayer { translationY = -scrollAddPull }, userScrollEnabled = false) {
                                    itemsIndexed(notebook.pages, key = { _, item -> item.id }) { index, model ->
                                        val displayedPage = if (model.id == page.id) page else model
                                        NotebookPageCanvas(
                                            model = displayedPage, isActive = model.id == page.id,
                                            pageHeight = pageHeight * displayedPage.heightScale * documentZoom,
                                            slot = Modifier.sheetSlot(documentPreview, baseHeightPx * displayedPage.heightScale, documentZoom),
                                            documentViewport = Triple(pageShape, documentZoom, bounded(documentPanX, documentZoom)),
                                            penState = if (mode !in listOf(CanvasMode.FreeZoom, CanvasMode.ZoomWindow, CanvasMode.Cover)) penState else null, documentRuler = documentRuler,
                                            swipeEnabled = if (notebook.infiniteCanvas) !fingerDrawing else singleFingerSwipe && !fingerDrawing,
                                            stackedCanvas = true, freePan = freePan, brush = selectedBrush, threshold = threshold,
                                            pressureCurve = pressureCurve, pressureCurveEnabled = pressureCurveEnabled,
                                            velocityCurveEnabled = velocityCurveEnabled, velocityCurve = velocityCurve,
                                            tiltCurveEnabled = tiltCurveEnabled, tiltCurve = tiltCurve,
                                            mode = mode, shape = shape, shapeFilled = shapeFilled, shapeFillColor = shapeFillColor, shapeBorderNone = shapeBorderNone, shapeColor = shapeColor, shapeWidth = shapeWidth,
                                            shapeLineStyle = shapeLineStyle, fillColor = fillColor, eraserMode = eraserMode, eraserWidth = eraserWidth,
                                            eraseActiveLayerOnly = eraseActiveLayerOnly, lassoKind = lassoKind, fingerDrawing = fingerDrawing, pinchToZoom = pinchToZoom,
                                            penButtons = penButtons, onPenButton = { desk.sideActive=false; penButton(it) },
                                            holdForShapes = holdForShapes, holds = holds, scribble = scribble, scribbleEraseV2Enabled = scribbleEraseV2Enabled, crossPaneDrag = crossPaneDrag, straightHighlighter = straightHighlighter, unwritten = unwritten,
                                            spelling = if (model.id == page.id) spellingMarks else emptyList(), onSpellingTapped = assist::pick,
                                            activeLayerId = if (model.id == page.id) activeLayer else model.layers.takeIf { it.isNotEmpty() }?.let(::startLayer) ?: "ink",
                                            selectedIds = if (model.id == page.id) selectedIds else emptySet(),
                                            onVerticalFingerScroll = { pageListState.dispatchRawDelta(it) },
                                            pageSwipeEnabled = effectivePageLayout == "Single Page" && !notebook.infiniteCanvas && horizontalPageSwipe,
                                            longPressSelectEnabled = longPressSelectEnabled && fingerDrawing,
                                            onLongPressSelection = { isObject -> if (model.id == page.id) { mode = if (isObject) CanvasMode.Objects else CanvasMode.MoveSelection; sheet = null } },
                                            onEmbeddedAction = { item -> if (model.id == page.id) openEmbedded(item) },
                                            onHorizontalFingerSwipe = { delta ->
                                                val destination = safeIndex + delta
                                                if (destination in notebook.pages.indices) { canvas?.flushInput(); pageIndex = destination }
                                            },
                                            onCanvas = { view ->
                                                view.documentPreview = documentPreview
                                                view.pageSeam.visible = !seamlessReading && index != notebook.pages.lastIndex
                                                view.onPaperTarget = { desk.sideActive=false }
                                                view.paperTouch.onFocus = {
                                                    if (model.id != page.id) { touchedPage = index; pageIndex = index }
                                                }
                                                bindPaste(view, model.id)
                                                view.onViewportChanged = { coach.bumpViewport() }
                                                view.onStrokeStarted = { id, ts -> coach.recordStrokeStarted(id, ts) }
                                                view.coachPainter = if (!coach.activeSide && model.id == coach.activePageId) coach.painter else null
                                        view.onCoachPaperTap = if (!coach.activeSide && model.id == coach.activePageId) { step -> coach.onPaperAnnotationTap(step) } else null
                                                if(questionViews[model.id]?.get() !== view)questionViews[model.id]=java.lang.ref.WeakReference(view)
                                                view.onImageDrop = { uri, point, aspect -> dropImage(uri, model.id, point, aspect) }
                                                if (model.id == page.id) { canvas = view; view.connectTo(connectSheet) }
                                            },
                                            onPageChange = { changed ->
                                                if (model.id == page.id) applyPage(changed) else replacePage(changed)
                                                if (model.id != page.id) { touchedPage = index; pageIndex = index }
                                            },
                                            onSelection = { ids ->
                                                if (ids.isNotEmpty()) { touchedPage = index; pageIndex = index }
                                                selectedIds = ids
                                                if (ids.isEmpty() && mode == CanvasMode.MoveSelection) mode = CanvasMode.Lasso
                                                if (ids.isNotEmpty() && lassoAutoSwitch && mode == CanvasMode.Lasso) { selectedBrush = previousPen; mode = CanvasMode.Write }
                                            },
                                            onObjectSelection = { id, text -> if (model.id == page.id) { selectedObjectId = id; selectedObjectIsText = text } },
                                            onBlockSelection = { id -> if (id != selectedBlockId) { cellSelection = null; cellAnchor = null }; selectedBlockId = id },
                                            onBlockPastEdge = if (notebook.infiniteCanvas) null else { blocks, strokes, texts, images, id, direction, strokeIds, objectIds ->
                                                moveNoteToPage(model.copy(blocks = blocks, strokes = strokes, texts = texts, images = images), id, direction, strokeIds, objectIds)
                                            },
                                            onCanvasAction = { handleCanvasAction(it) }, canPaste = clipboard.isNotEmpty() || !objectClipboard.isEmpty(),
                                            onColorPicked = { picked ->
                                                val receiver = pageColorReceiver; pageColorReceiver = null
                                                mode = colorReturnMode; sheet = colorReturnSheet; receiver?.invoke(picked)
                                            },
                                            onZoom = { view, value ->
                                                val shift = view.takeDocumentShift()
                                                documentZoom = value; documentPanX = view.documentPanX; zoom = value
                                                if (shift != 0f) pinchAnchor.shift(index, shift)
                                            },
                                            onEraseFinished = { if (autoReturnToPen) { selectedBrush = previousPen; mode = CanvasMode.Write } },
                                            studying = studying, revealedCovers = revealedCovers.toSet(), onCoverTapped = ::toggleCover, currentCover = if (reviewing) reviewQueue.firstOrNull() else null, drawingScale = drawingScale,
                                            onCoverRefused = { message = resources.getString(R.string.editor_error_choose_layer) },
                                        )
                                    }
                                }
                                if (showingPull) AddPageReveal({ scrollAddPull }, scrollAddThresholdPx, overPage = false, Modifier.align(Alignment.BottomCenter), vertical = true)
                            }
                        } else {
                            val pageSlide = remember { Animatable(0f) }
                            LaunchedEffect(page.id) {
                                if (slideInPageId == page.id) { pageSlide.snapTo(1f); pageSlide.animateTo(0f, tween(380, easing = FastOutSlowInEasing)) }
                                slideInPageId = null
                            }
                            // Read the drag offset only in draw-phase lambdas so a drag never recomposes the editor.
                            val shiftSign by remember { derivedStateOf { kotlin.math.sign(pageShift.value) } }
                            if (shiftSign != 0f) Box(Modifier.fillMaxSize().background(FolioColors.SurfaceRaised))
                            landingSnapshot?.let { androidx.compose.foundation.Image(it, null, Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.FillBounds) }
                            val onLastPage = safeIndex >= notebook.pages.lastIndex
                            // On the last page the incoming neighbour is the blank page a release would add, so releasing just
                            // finishes the same slide instead of swapping a placeholder for the page.
                            val neighbourSnapshot = when {
                                shiftSign < 0f -> nextSnapshot
                                shiftSign > 0f -> previousSnapshot
                                else -> null
                            }
                            if (neighbourSnapshot != null) {
                                androidx.compose.foundation.Image(neighbourSnapshot, null, Modifier.fillMaxSize().graphicsLayer {
                                    val shift = pageShift.value
                                    translationX = shift + if (shift < 0f) size.width + pageGapPx else -size.width - pageGapPx
                                }.pageEdges { true }.testTag("page-drag-neighbour"), contentScale = androidx.compose.ui.layout.ContentScale.FillBounds)
                            }
                            androidx.compose.animation.AnimatedVisibility(shiftSign < 0f && onLastPage && !addingPage, Modifier.align(Alignment.CenterEnd),
                                enter = androidx.compose.animation.fadeIn(tween(90)), exit = androidx.compose.animation.fadeOut(tween(180))) {
                                AddPageReveal({ -pageShift.value - pageGapPx }, pageTurnThresholdPx - pageGapPx, overPage = neighbourSnapshot != null)
                            }
                            key(notebook.id, page.id) {
                                AndroidView(factory = { ctx -> InkCanvasView(ctx) { updated -> applyPage(page.copy(strokes = updated)) }.also { canvas = it } },
                                    update = { view ->
                                        view.onPaperTarget = { desk.sideActive=false }
                                        bindPaste(view, page.id)
                                        view.onViewportChanged = { coach.bumpViewport() }
                                        view.onStrokeStarted = { id, ts -> coach.recordStrokeStarted(id, ts) }
                                        view.coachPainter = if (!coach.activeSide && page.id == coach.activePageId) coach.painter else null
                                view.onCoachPaperTap = if (!coach.activeSide && page.id == coach.activePageId) { step -> coach.onPaperAnnotationTap(step) } else null
                                        view.onStrokesChanged = { updated -> applyPage(page.copy(strokes = updated.filter { stroke -> page.layers.any { it.id == stroke.layerId } })) }
                                        view.onObjectsChanged = { texts, images -> applyPage(page.copy(texts = texts, images = images)) }
                                        view.onObjectSelectionChanged = { id, text -> selectedObjectId = id; selectedObjectIsText = text }
                                        view.onCanvasAction = { handleCanvasAction(it) }; view.onGroupAction = { handleCanvasAction(it) }; view.canPaste = clipboard.isNotEmpty() || !objectClipboard.isEmpty(); view.connectTo(connectSheet)
                                        view.onImageDrop = { uri, point, aspect -> dropImage(uri, page.id, point, aspect) }
                                        view.brush = selectedBrush; view.threshold = threshold
                                        view.infiniteCanvas = notebook.infiniteCanvas
                                        view.freePan = freePan
                                        view.documentAspect = pageAspect
                                        view.paperGaps = page.gaps
                                        view.pageWidthPx = landscapePageWidthPx
                                        view.onAddPin = { location -> editingPin = null; pendingPin = location; pinName = resources.getString(R.string.editor_pin_default_name, latestNotebook.pins.size + 1) }
                                        view.pressureCurve = pressureCurve; view.pressureCurveEnabled = pressureCurveEnabled
                                        view.velocityCurveEnabled = velocityCurveEnabled; view.velocityCurve = velocityCurve
                                        view.tiltCurveEnabled = tiltCurveEnabled; view.tiltCurve = tiltCurve
                                        view.mode = mode; view.shapeKind = shape; view.shapeFilled = shapeFilled; view.shapeFillColor = shapeFillColor; view.shapeBorderNone = shapeBorderNone; view.shapeColor = shapeColor; view.shapeWidth = shapeWidth; view.shapeLineStyle = shapeLineStyle; view.fillColor = fillColor; view.onColorPicked = { picked -> val receiver = pageColorReceiver; pageColorReceiver = null; mode = colorReturnMode; sheet = colorReturnSheet; receiver?.invoke(picked) }; view.eraserMode = eraserMode
                                        view.rulerVisible = rulerOn
                                        view.selectedBlockId = selectedBlockId
                                        view.selectedCells = cellSelection
                                        view.onBlockTap = { id, tapX, tapY ->
                                            page.blocks.firstOrNull { it.id == id && it.kind == InkBlock.Table }?.cellAt(tapX, tapY)?.let { (row, column) ->
                                                val anchor = cellAnchor; val current = cellSelection
                                                if (anchor == null || current == null) { cellAnchor = row to column; cellSelection = listOf(row, column, row, column) }
                                                else if (current[0] == current[2] && current[1] == current[3] && anchor == (row to column)) { cellAnchor = null; cellSelection = null }
                                                else cellSelection = page.blocks.first { it.id == id }.expandToMerges(listOf(anchor.first, anchor.second, row, column))
                                            }
                                        }
                                        view.onBlockSelectionChanged = { id -> if (id != selectedBlockId) { cellSelection = null; cellAnchor = null }; selectedBlockId = id }
                                        view.onBlocksChanged = { updatedBlocks, updatedStrokes, updatedTexts, updatedImages -> applyPage(page.copy(blocks = updatedBlocks, strokes = updatedStrokes, texts = updatedTexts, images = updatedImages)) }
                                        view.onGroupChanged = { updatedStrokes, updatedTexts, updatedImages, updatedBlocks -> applyPage(page.copy(strokes = updatedStrokes, texts = updatedTexts, images = updatedImages, blocks = updatedBlocks)) }
                                        view.zoomWindow = zoomBox; view.zoomWindowRatio = zoomRatio; view.onZoomWindowChanged = { zoomBox = it }
                                        view.eraserWidth = eraserWidth; view.eraseActiveLayerOnly = eraseActiveLayerOnly; view.lassoKind = lassoKind
                                        view.onEraseFinished = { if (autoReturnToPen) { selectedBrush = previousPen; mode = CanvasMode.Write } }
                                        view.layers = page.layers; view.activeLayerId = activeLayer; view.template = page.template; view.paperColor = page.paperColor
                                        view.fingerDrawing = fingerDrawing; view.pinchToZoomEnabled = pinchToZoom
                                        view.penButtons = penButtons; view.onPenButton = { desk.sideActive=false; penButton(it) }
                                        view.holdForShapes = holdForShapes; view.holdErases = holds.erases; view.holdMillis = holds.millis; view.scribbleErases = scribbleEraseV2Enabled; view.onScribbleErased = scribble::erased; view.straightHighlighter = straightHighlighter; view.crossPaneDragCoordinator = crossPaneDrag; view.crossPaneId = MAIN_PANE_ID
                                        view.unwritten = unwritten; view.spelling.marks = spellingMarks; view.spelling.onTap = assist::pick
                                        view.singlePageFingerSwipeEnabled = effectivePageLayout == "Single Page" && !notebook.infiniteCanvas && horizontalPageSwipe
                                        view.longPressSelectEnabled = longPressSelectEnabled && fingerDrawing
                                        view.onLongPressSelection = { isObject ->
                                            mode = if (isObject) CanvasMode.Objects else CanvasMode.MoveSelection
                                            sheet = null
                                        }
                                        view.onEmbeddedAction = ::openEmbedded
                                        view.onHorizontalFingerSwipe = { delta ->
                                            val destination = safeIndex + delta
                                            if (destination in notebook.pages.indices) { view.flushInput(); pageIndex = destination }
                                        }
                                        view.onPageDrag = if (!notebook.infiniteCanvas) ::onPageDrag else null
                                        view.studying = studying; view.revealedCovers = revealedCovers.toSet(); view.onCoverTapped = ::toggleCover; view.currentCover = if (reviewing) reviewQueue.firstOrNull() else null; view.drawingScale = drawingScale
                                        view.onCoverRefused = { message = resources.getString(R.string.editor_error_choose_layer) }
                                        // Live erasing and drags are published once at gesture completion.
                                        if (!view.hasPendingEdits) { view.texts = page.texts; view.images = page.images; view.blocks = page.blocks; view.strokes = page.strokes }
                                        view.selectedStrokeIds = selectedIds; view.onSelectionChanged = { ids ->
                                            selectedIds = ids
                                            if (ids.isEmpty() && mode == CanvasMode.MoveSelection) mode = CanvasMode.Lasso
                                            if (ids.isNotEmpty() && lassoAutoSwitch && mode == CanvasMode.Lasso) { selectedBrush = previousPen; mode = CanvasMode.Write }
                                        }
                                        view.onZoomChanged = { zoom = it; viewportCenterX = view.viewportCenterX; viewportCenterY = view.viewportCenterY }
                                }, modifier = Modifier.fillMaxSize().graphicsLayer { translationY = pageSlide.value * size.height; translationX = pageShift.value }.clipToBounds().background(Color(PagePaper.argb(page.paperColor)))
                                    .pageEdges { pageShift.value != 0f })
                            }
                        }
                    }
                    if (effectivePageLayout == "Scroll" && !notebook.infiniteCanvas) FastScrollHandle(fastScroll, pageListState, Modifier.padding(vertical = 8.dp), onDragging = { fastScrolling = it }, atStart = fastScrollAtStart, subtle = subtleFastScroll)
                    if (beautify && selectedIds.isEmpty() && !laser.on) LiveBeautify(page, beautifyHandled,
                        editable = { editableLayer(it.layerId) }, writing = { canvas?.writing == true }, tallest = { canvas?.tallestLetter ?: tallestLetter(0f, 1f) },
                        replace = { strokes, text, replacing ->
                            val shape = canvas?.pageShape ?: 1.6f
                            val sizeOf = { auto: Float ->
                                if (beautifySize > 0f) beautifySize else HandwritingLayout.steady(auto, beautifyLastSize[0].takeIf { it > 0f }).also { beautifyLastSize[0] = it }
                            }
                            val typed = handwritingTextBox(context, strokes, text, below = false, fontCovering(context, text, HandFont.saved(context)), notebook.infiniteCanvas, shape, sizeOf)
                            // With one size for everything, lines also line up on the left edge of the one above.
                            // A word read again with a sign added later takes the place of what it became before ([replacing]).
                            val texts = page.texts.filterNot { it.id in replacing }
                            val box = if (beautifySize > 0f) HandwritingLayout.alignLeft(typed, texts, shape) else typed
                            val rest = page.strokes.filterNot { stroke -> stroke.id in replacing || strokes.any { it.id == stroke.id } }
                            if (beautifyInk) {
                                // The letters are new ink: they are not read again.
                                val letters = HandwritingLayout.glyphs(box, strokes.first(), shape)
                                beautifyHandled += letters.map { it.id }
                                applyPage(page.copy(strokes = rest + letters, texts = texts))
                                letters.map { it.id }
                            } else {
                                applyPage(page.copy(strokes = rest, texts = texts + box))
                                listOf(box.id)
                            }
                        })
                    }
                    zoomBox?.let { box ->
                        fun moveBox(next: android.graphics.RectF) { zoomBox = next }
                        fun step(direction: Int) {
                            val w = box.width(); val h = box.height()
                            var left = box.left + direction * w * .9f; var top = box.top
                            if (!notebook.infiniteCanvas) {
                                if (left + w > 1.001f) { left = 0f; top += h * .9f } else if (left < 0f) { left = (1f - w).coerceAtLeast(0f); top -= h * .9f }
                                top = top.coerceIn(0f, (1f - h).coerceAtLeast(0f))
                            }
                            moveBox(android.graphics.RectF(left, top, left + w, top + h))
                        }
                        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(.4f)
                            .shadow(10.dp, RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)).background(FolioColors.Surface, RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)).testTag("zoom-window-panel")) {
                            Row(Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                InkToolButton(InkIcon.Locate, stringResource(R.string.editor_zoom_box_to_view), {
                                    val w = box.width(); val h = box.height()
                                    moveBox(android.graphics.RectF(viewportCenterX - w / 2f, viewportCenterY - h / 2f, viewportCenterX + w / 2f, viewportCenterY + h / 2f).let { if (notebook.infiniteCanvas) it else android.graphics.RectF((it.left).coerceIn(0f, 1f - w), it.top.coerceIn(0f, (1f - h).coerceAtLeast(0f)), it.left.coerceIn(0f, 1f - w) + w, it.top.coerceIn(0f, (1f - h).coerceAtLeast(0f)) + h) })
                                }, tag = english.getString(R.string.editor_zoom_box_to_view))
                                Spacer(Modifier.weight(1f))
                                InkToolButton(InkIcon.Previous, stringResource(R.string.editor_zoom_box_left), { step(-1) }, tag = english.getString(R.string.editor_zoom_box_left))
                                InkToolButton(InkIcon.Next, stringResource(R.string.editor_zoom_box_right), { step(1) }, tag = english.getString(R.string.editor_zoom_box_right))
                                InkToolButton(InkIcon.Undo, stringResource(R.string.editor_undo), { undo() }, tag = english.getString(R.string.editor_undo))
                                InkToolButton(InkIcon.Redo, stringResource(R.string.editor_redo), { redo() }, tag = english.getString(R.string.editor_redo))
                                InkToolButton(InkIcon.Close, stringResource(R.string.editor_close_zoom_window), { zoomBox = null; if (mode == CanvasMode.ZoomWindow) mode = CanvasMode.Write }, tag = english.getString(R.string.editor_close_zoom_window))
                            }
                            HorizontalDivider(color = ChromeLine)
                            AndroidView(factory = { ctx -> InkCanvasView(ctx) { updated -> applyPage(page.copy(strokes = updated)) } },
                                modifier = Modifier.fillMaxWidth().weight(1f).clipToBounds().onSizeChanged { zoomPanelSize = it }, update = { view ->
                                    view.onStrokesChanged = { updated -> applyPage(page.copy(strokes = updated.filter { stroke -> page.layers.any { it.id == stroke.layerId } })) }
                                    view.onStrokeStarted = { id, ts -> coach.recordStrokeStarted(id, ts) }
                                    view.onPaperTarget = { desk.sideActive=false }
                                    view.infiniteCanvas = notebook.infiniteCanvas
                                    view.documentAspect = canvas?.baseAspect ?: 0f
                                    view.paperGaps = page.gaps
                                    view.mode = CanvasMode.Write; view.fingerDrawing = true; view.pinchToZoomEnabled = false
                                    view.brush = selectedBrush; view.threshold = threshold
                                    view.pressureCurve = pressureCurve; view.pressureCurveEnabled = pressureCurveEnabled
                                    view.velocityCurveEnabled = velocityCurveEnabled; view.velocityCurve = velocityCurve
                                    view.tiltCurveEnabled = tiltCurveEnabled; view.tiltCurve = tiltCurve
                                    view.layers = page.layers; view.activeLayerId = activeLayer; view.template = page.template; view.paperColor = page.paperColor; view.surfaceBlocks = page.blocks
                                    if (!view.hasPendingEdits) { view.texts = page.texts; view.images = page.images; view.strokes = page.strokes }
                                    if (zoomPanelSize.width > 0) view.showRegion(box)
                                })
                        }
                    }
                    if (mode == CanvasMode.ColorPicker) Surface(Modifier.align(Alignment.TopCenter).padding(12.dp), shape = RoundedCornerShape(24.dp), shadowElevation = 3.dp) {
                        Row(Modifier.padding(horizontal = 12.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                            InkSymbol(InkIcon.Eyedropper, Modifier.size(20.dp)); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.editor_tap_color), fontSize = 12.sp)
                            TextButton(onClick = { pageColorReceiver = null; mode = colorReturnMode; sheet = colorReturnSheet }) { Text(stringResource(R.string.editor_cancel)) }
                        }
                    }
                    if (notebook.infiniteCanvas) InfiniteCanvasNavigator(page, notebook.pins, viewportCenterX, viewportCenterY, zoom,
                        spanY = canvas?.viewportSpanY ?: 1f,
                        onJump = { x, y -> canvas?.jumpTo(x, y) }, onLocate = { canvas?.locateContent() }, onPins = { sheet = "pins" }, onZoom = { openToolPanel("zoom") },
                        modifier = Modifier.align(Alignment.BottomEnd).padding(12.dp))
                    if ((classroom.paired || freePan || zoom > 1.01f) && !notebook.infiniteCanvas) {
                        PaperZoomReset(if (effectivePageLayout == "Scroll") documentZoom else zoom,
                            Modifier.align(Alignment.TopEnd).padding(12.dp).testTag("notebook-reset-main")) {
                            if (classroom.paired) desk.sideActive = false
                            resetZoom()
                        }
                    }
                    if (showPaperMap && zoom > 1.01f && !notebook.infiniteCanvas) {
                        PaperMiniMap(canvas, zoom, viewportCenterX, viewportCenterY,
                            Modifier.align(Alignment.BottomEnd).padding(12.dp).testTag("notebook-map-main")) {
                            desk.sideActive = false
                        }
                    }
                    if (mode == CanvasMode.Shape || mode == CanvasMode.Lasso || mode == CanvasMode.MoveSelection || (mode == CanvasMode.Write && selectedBrush.eraser)) {
                        val toolLabel = when (mode) {
                            CanvasMode.MoveSelection -> stringResource(R.string.editor_chip_move)
                            CanvasMode.Shape -> stringResource(R.string.editor_chip_pair, shape.label, stringResource(if (shapeFilled && shape.closed) R.string.editor_chip_filled else R.string.editor_chip_outline))
                            CanvasMode.Lasso -> stringResource(when (lassoKind) { LassoKind.Smart -> R.string.editor_lasso_smart; LassoKind.Rectangle -> R.string.editor_chip_rectangle_selection; else -> R.string.editor_chip_freehand_lasso })
                            else -> stringResource(R.string.editor_chip_pair, eraserMode.label, stringResource(if (eraseActiveLayerOnly) R.string.editor_chip_active_layer else R.string.editor_chip_editable_layers))
                        }
                        val toolOptionsLabel = stringResource(R.string.editor_tool_options_description)
                        var chipDrag by remember { mutableStateOf(Offset.Zero) }
                        var chipCenter by remember { mutableStateOf(Offset.Zero) }
                        var chipParent by remember { mutableStateOf(IntSize.Zero) }
                        val chipAlignment = when (toolChipCorner) { 0 -> Alignment.TopStart; 1 -> Alignment.TopEnd; 3 -> Alignment.BottomEnd; else -> Alignment.BottomStart }
                        Surface(Modifier.align(chipAlignment).padding(12.dp)
                            .offset { IntOffset(chipDrag.x.roundToInt(), chipDrag.y.roundToInt()) }
                            .onGloballyPositioned { coordinates ->
                                chipCenter = coordinates.positionInParent() + Offset(coordinates.size.width / 2f, coordinates.size.height / 2f)
                                chipParent = coordinates.parentLayoutCoordinates?.size ?: IntSize.Zero
                            }
                            .pointerInput(Unit) {
                                detectDragGestures(onDragEnd = {
                                    // Snap to the nearest corner so the chip never rests over the middle of the page.
                                    toolChipCorner = (if (chipCenter.x > chipParent.width / 2f) 1 else 0) + (if (chipCenter.y > chipParent.height / 2f) 2 else 0)
                                    preferences.edit().putInt("tool-chip-corner", toolChipCorner).apply()
                                    chipDrag = Offset.Zero
                                }, onDragCancel = { chipDrag = Offset.Zero }) { change, amount -> change.consume(); chipDrag += amount }
                            }
                            .semantics { contentDescription = toolOptionsLabel },
                            shape = RoundedCornerShape(20.dp), shadowElevation = if (chipDrag != Offset.Zero) 6.dp else 0.dp,
                            color = FolioColors.SurfaceRaised, border = androidx.compose.foundation.BorderStroke(1.dp, ChromeLine)) {
                            TextButton(onClick = { sheet = when (mode) { CanvasMode.Shape -> "shapes"; CanvasMode.Lasso -> "lasso"; CanvasMode.MoveSelection -> "selection"; else -> "eraser" } }) {
                                Text(toolLabel, fontSize = 11.sp, color = ChromeInk)
                                Spacer(Modifier.width(8.dp)); InkSymbol(InkIcon.Tools, Modifier.size(16.dp))
                            }
                        }
                    }
                    // After Cut or Copy the selection is gone; this chip keeps Paste one tap away until the clipboard is cleared.
                    if ((clipboard.isNotEmpty() || !objectClipboard.isEmpty()) && selectedIds.isEmpty() && selectedObjectId == null) {
                        Surface(Modifier.align(Alignment.BottomCenter).padding(bottom = 28.dp), shape = RoundedCornerShape(22.dp), shadowElevation = 4.dp,
                            border = androidx.compose.foundation.BorderStroke(1.dp, ChromeLine), color = FolioColors.Surface) {
                            Row(Modifier.padding(start = 6.dp, end = 4.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                TextButton(onClick = ::paste, modifier = Modifier.testTag("action-paste-clipboard")) {
                                    InkSymbol(InkIcon.Paste, Modifier.size(20.dp), ChromeInk)
                                    Spacer(Modifier.width(8.dp))
                                    Text(pluralStringResource(R.plurals.editor_paste_items, clipboard.size + objectClipboard.size, clipboard.size + objectClipboard.size), color = ChromeInk, fontSize = 14.sp)
                                }
                                InkToolButton(InkIcon.Close, stringResource(R.string.editor_clear_clipboard), { clipboard = emptyList(); objectClipboard = ObjectClipboard() }, tag = english.getString(R.string.editor_clear_clipboard))
                            }
                        }
                    }
                    // Images and plain text use the bar next to the selection; cards (dates, recordings, links) keep this one.
                    val selectedCard = page.texts.firstOrNull { it.id == selectedObjectId && it.kind != "plain" }
                    if (selectedObjectId != null && selectedCard != null) {
                        val selectedText: InkText? = selectedCard
                        Surface(Modifier.align(Alignment.TopCenter).padding(10.dp), shape = RoundedCornerShape(16.dp), shadowElevation = 3.dp) {
                            Row(Modifier.padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(stringResource(when (selectedText?.kind) { "timestamp" -> R.string.editor_card_date; "audio" -> R.string.editor_card_recording; "link-note", "link-web", "link-file" -> R.string.editor_card_link; else -> if (selectedObjectIsText) R.string.editor_text_box else R.string.editor_image }), fontSize = 11.sp, modifier = Modifier.padding(horizontal = 8.dp))
                                if (selectedText != null) InkToolButton(InkIcon.Rename, stringResource(R.string.editor_edit_selected), {
                                    editingTextId = selectedText.id; draft = selectedText.text
                                    sheet = when (selectedText.kind) { "timestamp" -> "timestamp"; in NamedCards -> "card"; else -> "edit text" }
                                }, tag = english.getString(R.string.editor_edit_selected))
                                if (selectedText == null || selectedText.kind == "plain") {
                                    InkToolButton(InkIcon.FlipHorizontal, stringResource(R.string.editor_mirror_horizontal), { transformObject(flipX = true) }, tag = english.getString(R.string.editor_mirror_horizontal))
                                    InkToolButton(InkIcon.FlipVertical, stringResource(R.string.editor_mirror_vertical), { transformObject(flipY = true) }, tag = english.getString(R.string.editor_mirror_vertical))
                                    InkToolButton(InkIcon.Rotate, stringResource(R.string.editor_rotate_left), { transformObject(rotation = -90f) }, tag = english.getString(R.string.editor_rotate_left))
                                    InkToolButton(InkIcon.RotateRight, stringResource(R.string.editor_rotate_right), { transformObject(rotation = 90f) }, tag = english.getString(R.string.editor_rotate_right))
                                }
                                if (selectedText != null && selectedText.kind in NamedCards) InkToolButton(InkIcon.Next, stringResource(R.string.editor_open_selected), { openEmbedded(selectedText) }, tag = english.getString(R.string.editor_open_selected))
                                InkToolButton(InkIcon.Trash, if (selectedText?.kind != "plain" && selectedText != null) stringResource(R.string.editor_remove_marker) else stringResource(R.string.editor_delete_selected_object), {
                                    if (selectedText != null && selectedText.kind != "plain") markerToDelete = selectedText.id
                                    else {
                                        canvas?.flushInput()
                                        applyPage(page.copy(texts = page.texts.filterNot { it.id == selectedObjectId && editableLayer(it.layerId) },
                                            images = page.images.filterNot { it.id == selectedObjectId && editableLayer(it.layerId) }))
                                        canvas?.deselectObject()
                                    }
                                }, tag = if (selectedText?.kind != "plain" && selectedText != null) "Remove marker" else "Delete selected object")
                                InkToolButton(InkIcon.Close, stringResource(R.string.editor_deselect_object), { canvas?.deselectObject() }, tag = english.getString(R.string.editor_deselect_object))
                            }
                        }
                    }
                    // True immersive fullscreen (#13): hide all chrome & floating toolbars; corner exit badge sits at root Box.
                    if (recording) Surface(Modifier.align(Alignment.BottomCenter).padding(12.dp).widthIn(max = 420.dp).fillMaxWidth(),
                        color = FolioColors.Surface, shape = RoundedCornerShape(16.dp), shadowElevation = 6.dp,
                        border = androidx.compose.foundation.BorderStroke(1.dp, ChromeLine)) {
                        Column(Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                InkSymbol(InkIcon.Microphone, Modifier.size(20.dp), FolioColors.Recording)
                                Text(stringResource(when (repository.recordingStatus) {
                                    RecordingStatus.Starting -> R.string.editor_recording_starting
                                    RecordingStatus.Pausing -> R.string.editor_recording_pausing
                                    RecordingStatus.Paused -> R.string.editor_recording_paused
                                    RecordingStatus.Resuming -> R.string.editor_recording_resuming
                                    RecordingStatus.Stopping -> R.string.editor_recording_saving
                                    else -> R.string.editor_recording_active
                                }), Modifier.weight(1f).padding(start = 8.dp), fontSize = 13.sp, fontWeight = FontWeight.Medium)
                                Text("%d:%02d".format(Locale.US, recordingElapsed / 60_000, (recordingElapsed / 1_000) % 60), fontSize = 12.sp)
                            }
                            Spacer(Modifier.height(8.dp))
                            if (repository.recordingStatus == RecordingStatus.Paused) HorizontalDivider(thickness = 3.dp, color = ChromeLine)
                            else LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = FolioColors.Recording)
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                TextButton(onClick = {
                                    if (repository.recordingStatus == RecordingStatus.Paused) repository.resumeRecording(notebook.id)
                                    else repository.pauseRecording(notebook.id)
                                }, enabled = repository.recordingStatus in listOf(RecordingStatus.Recording, RecordingStatus.Paused)) {
                                    Text(if (repository.recordingStatus == RecordingStatus.Paused) stringResource(R.string.editor_resume) else stringResource(R.string.editor_pause))
                                }
                                TextButton(onClick = ::stopRecording, enabled = repository.recordingStatus in listOf(RecordingStatus.Recording, RecordingStatus.Paused)) { Text(stringResource(R.string.editor_finish)) }
                            }
                        }
                    }
                    activeAudio?.let { attachment ->
                        RecordingMiniPlayer(attachment, onClose = { activeAudio = null }, Modifier.align(Alignment.BottomCenter).padding(12.dp),
                            onUnwritten = { unwritten = it })
                    }
                    SpellingLayer(assist, page)
                    if (timerPlan.isNotEmpty()) TimerChip(TimerRun(timerPlan, timerStart, timerPaused), { timerStart = it.startedAt; timerPaused = it.pausedAt },
                        onStop = { timerPlan = "" }, modifier = Modifier.align(Alignment.BottomEnd).padding(12.dp))
                    if (reviewing) {
                        val current = reviewQueue.firstOrNull()
                        // A card deleted during the review is skipped.
                        LaunchedEffect(current, notebook) {
                            if (current != null && notebook.pages.none { p -> p.blocks.any { it.id == current } }) {
                                reviewQueue = reviewQueue.drop(1); reviewQueue.firstOrNull()?.let { showCard(it) }
                            }
                        }
                        val block = current?.let { id -> notebook.pages.firstNotNullOfOrNull { p -> p.blocks.firstOrNull { it.id == id } } }
                        ReviewBar(position = reviewAsked.coerceAtMost(reviewTotal), total = reviewTotal, answered = current != null && current in revealedCovers,
                            review = block?.let { SpacedRepetition.decode(it.review) }, finished = current == null,
                            onShow = { current?.let { revealedCovers = (revealedCovers + it).distinct() } },
                            onGrade = ::gradeCard, onDone = { canvas?.flushInput(); endReview() },
                            modifier = Modifier.align(Alignment.TopCenter).padding(12.dp))
                    } else if (studying || mode == CanvasMode.Cover) {
                        val pageCovers = (page.blocks + desk.secondary?.latest()?.blocks.orEmpty())
                            .filter { it.kind == InkBlock.Cover }.map { it.id }
                        val shown = pageCovers.count { it in revealedCovers }
                        StudyBar(covering = mode == CanvasMode.Cover && !studying, revealed = shown, total = pageCovers.size,
                            onRevealAll = { revealedCovers = (revealedCovers + pageCovers + notebook.pages.flatMap { p -> p.blocks.filter { it.kind == InkBlock.Cover }.map { it.id } }).distinct() },
                            onHideAll = { revealedCovers = emptyList() },
                            onDone = { canvas?.flushInput(); if (studying) { studying = false; revealedCovers = emptyList() } else mode = CanvasMode.Write },
                            modifier = Modifier.align(Alignment.TopCenter).padding(12.dp))
                    }
                    if (!coach.activeSide) {
                        InkCoachOverlayLayer(
                            coach = coach,
                            view = canvas,
                            overlayOrigin = coachMainOrigin,
                            containerSize = coachMainSize,
                            page = page,
                            scrollTick = {
                                if (effectivePageLayout == "Scroll")
                                    pageListState.firstVisibleItemIndex * 10000 + pageListState.firstVisibleItemScrollOffset
                                else 0
                            },
                            onOverflowChanged = { coachOverflowSteps = it },
                        )
                        InkCoachSelectionOverlay(coach, page, canvas, coachMainOrigin, scope)
                    }
                    val toolboxPrefs = remember(context) { context.getSharedPreferences("note-toolbox", android.content.Context.MODE_PRIVATE) }
                    var toolboxDock by remember { mutableStateOf(toolboxPrefs.getString("dock", null)) }
                    var toolboxY by remember { mutableFloatStateOf(toolboxPrefs.getFloat("y", 12f)) }
                    DisposableEffect(toolboxPrefs) {
                        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { sp, _ ->
                            toolboxDock = sp.getString("dock", null)
                            toolboxY = sp.getFloat("y", 12f)
                        }
                        toolboxPrefs.registerOnSharedPreferenceChangeListener(listener)
                        onDispose { toolboxPrefs.unregisterOnSharedPreferenceChangeListener(listener) }
                    }
                    val coachDensity = androidx.compose.ui.platform.LocalDensity.current
                    val toolboxYDp = with(coachDensity) { toolboxY.toDp() }
                    val activeCoachView = activeCanvas()
                    val activeCoachPageNow = activeCoachPage()
                    val activeCoachOriginNow = activeCoachOrigin()
                    // Cards and the capsule live in the main host, also when the side
                    // page is active. Compute their limits in this host's coordinates.
                    val host = androidx.compose.ui.platform.LocalView.current
                    val ime = androidx.compose.foundation.layout.WindowInsets.ime.getBottom(coachDensity)
                    val coachContainerSize = if (ime == 0) coachMainSize else IntSize(coachMainSize.width,
                        height = minOf(coachMainSize.height, (host.rootView.height - ime - coachMainOrigin.y).toInt().coerceAtLeast(0)))
                    val coachTop = when {
                        !focusMode -> 8.dp
                        toolboxDock == "Top" -> 68.dp
                        toolboxDock == null && toolboxYDp < 100.dp -> toolboxYDp.coerceAtLeast(0.dp) + 66.dp
                        else -> 8.dp
                    }
                    val endSpace = CoachCanvasLayout.capsuleEndDp(coachMainSize.width / coachDensity.density, coachDensity.fontScale).dp
                    val coachCapsuleModifier = Modifier.align(Alignment.TopCenter).padding(
                        top = coachTop,
                        start = if (focusMode && toolboxDock == "Left") 76.dp else 10.dp,
                        end = if (focusMode && toolboxDock == "Right") maxOf(76.dp, endSpace) else endSpace)
                    val zoomResetShown = !notebook.infiniteCanvas
                    val insertAnswerText: (String, InkRect) -> Boolean = { text, anchorRegion ->
                        val secondary = if (coach.activeSide) desk.target else null
                        val targetView = secondary?.view ?: canvas
                        targetView?.flushInput()
                        val targetPage = secondary?.latest() ?: page
                        val targetLayer = if (secondary == null) {
                            if (!requireEditableLayer()) null else activeLayer
                        } else {
                            targetPage.layers.lastOrNull { it.visible && !it.locked }?.id ?: run {
                                android.widget.Toast.makeText(context, resources.getString(R.string.editor_coach_layer_locked), android.widget.Toast.LENGTH_SHORT).show()
                                null
                            }
                        }
                        if (targetLayer == null) false else {
                            val targetInfinite = secondary?.note?.infiniteCanvas ?: notebook.infiniteCanvas
                            val shape = (targetView?.pageShape ?: 1.4f).coerceIn(0.45f, 2.4f)
                            val isViewportAnchor = coach.answerArea == null
                            val desiredW = if (!targetInfinite && (isViewportAnchor || (anchorRegion.width > 0.85f && anchorRegion.height > 0.45f))) {
                                0.62f
                            } else {
                                anchorRegion.width.coerceIn(0.46f, 0.78f)
                            }
                            val wrapPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { textSize = 14f }
                            val wrappedText = wrapCoachPlain(text, (desiredW * 600f).coerceAtLeast(160f)) { s -> wrapPaint.measureText(s) }
                            val desiredH = estimateSolutionTextHeight(wrappedText, desiredW, shape)
                            val placed = placeCoachPageInsert(
                                anchorRegion = anchorRegion,
                                desiredWidth = desiredW,
                                desiredHeight = desiredH,
                                existingObstacles = collectPageObstacles(targetPage),
                                infiniteCanvas = targetInfinite,
                                isViewportAnchor = isViewportAnchor,
                            )
                            val z = PageOrder.objects(targetPage, targetLayer).map { PageOrder.z(it) }.filter { it < PageOrder.INK }.maxOrNull()
                                ?.let { (it + PageOrder.INK) / 2f } ?: 0f
                            val note = InkText(
                                text = wrappedText,
                                x = placed.rect.left,
                                y = placed.rect.top,
                                size = 14f,
                                boxWidth = placed.rect.width,
                                layerId = targetLayer,
                                z = z,
                            )
                            if (secondary != null) {
                                secondary.applyPage { it.copy(texts = it.texts + note) }
                            } else {
                                applyPage(page.copy(texts = page.texts + note))
                            }
                            targetView?.selectObject(note.id, isText = true)
                            coach.postInsertNotice(resources.getString(R.string.editor_coach_pasted))
                            true
                        }
                    }
                    val insertDiagramImage: (SavedCoachDiagram, InkRect) -> Boolean = { saved, anchorRegion ->
                        val secondary = if (coach.activeSide) desk.target else null
                        val targetView = secondary?.view ?: canvas
                        targetView?.flushInput()
                        val targetPage = secondary?.latest() ?: page
                        val targetLayer = if (secondary == null) {
                            if (!requireEditableLayer()) null else activeLayer
                        } else {
                            targetPage.layers.lastOrNull { it.visible && !it.locked }?.id ?: run {
                                android.widget.Toast.makeText(context, resources.getString(R.string.editor_coach_layer_locked), android.widget.Toast.LENGTH_SHORT).show()
                                null
                            }
                        }
                        if (targetLayer == null) false else {
                            val targetInfinite = secondary?.note?.infiniteCanvas ?: notebook.infiniteCanvas
                            val shape = (targetView?.pageShape ?: 1.4f).coerceIn(0.45f, 2.4f)
                            val (desiredW, desiredH) = diagramNormalizedSize(saved.widthPx, saved.heightPx, shape)
                            val placed = placeCoachPageInsert(
                                anchorRegion = anchorRegion,
                                desiredWidth = desiredW,
                                desiredHeight = desiredH,
                                existingObstacles = collectPageObstacles(targetPage),
                                infiniteCanvas = targetInfinite,
                                isViewportAnchor = coach.answerArea == null,
                            )
                            val z = PageOrder.objects(targetPage, targetLayer).map { PageOrder.z(it) }.filter { it < PageOrder.INK }.maxOrNull()
                                ?.let { (it + PageOrder.INK) / 2f } ?: 0f
                            val image = InkImage(
                                path = saved.relativePath,
                                x = placed.rect.left,
                                y = placed.rect.top,
                                width = placed.rect.width,
                                height = placed.rect.height,
                                layerId = targetLayer,
                                z = z,
                            )
                            if (secondary != null) {
                                secondary.applyPage { it.copy(images = it.images + image) }
                            } else {
                                applyPage(page.copy(images = page.images + image))
                            }
                            targetView?.selectObject(image.id, isText = false)
                            coach.postInsertNotice(resources.getString(R.string.editor_coach_inserted))
                            true
                        }
                    }
                    InkCoachFloatingCards(
                        coach = coach,
                        page = activeCoachPageNow,
                        view = activeCoachView,
                        overlayOrigin = coachMainOrigin,
                        containerSize = coachContainerSize,
                        overflowSteps = coachOverflowSteps,
                        capsuleTopPx = with(coachDensity) { coachTop.toPx() },
                        zoomResetShown = zoomResetShown,
                        onInsertAnswerText = insertAnswerText,
                        onInsertDiagramImage = insertDiagramImage,
                    )
                    InkCoachCapsule(
                        coach = coach,
                        page = activeCoachPageNow,
                        view = activeCoachView,
                        overlayOrigin = activeCoachOriginNow,
                        overflowSteps = coachOverflowSteps,
                        onOpenSettings = { showCoachSettings = true },
                        onArchived = { classroom.coachRefreshTick++ },
                        onWriteBack = { outcome ->
                            classroom.pendingPracticeOutcome = outcome
                            classroom.coachRefreshTick++
                        },
                        onOpenWeakPoints = { classroom.show(jo("type" to "openCoach")) },
                        modifier = coachCapsuleModifier,
                    )
                    if (!classroom.desk.captureSide) QuestionCapture(classroom,notebook.pages,page,canvas,questionViews,effectivePageLayout=="Scroll")
                    if (showOverviewSidebar && compactBar && !focusMode) {
                        Surface(
                            modifier = Modifier
                                .align(if (railOnRight) Alignment.CenterEnd else Alignment.CenterStart)
                                .fillMaxHeight()
                                .width(minOf(264.dp, (available * 0.72f).coerceAtLeast(220.dp)))
                                .zIndex(10f),
                            shadowElevation = 6.dp,
                            color = FolioColors.Surface,
                        ) {
                            OverviewSidebarPanel(Modifier.fillMaxSize())
                        }
                    }
                }
                if (!classroom.paired && !focusMode && railOnRight) {
                    if (showOverviewSidebar && !compactBar) {
                        Box(Modifier.width(1.dp).fillMaxHeight().background(ChromeLine))
                        OverviewSidebarPanel(Modifier.width(264.dp))
                    }
                    Box(Modifier.width(1.dp).fillMaxHeight().background(ChromeLine))
                    Rail()
                }
            } }
        }, extraPane = { pane ->
            DockedExtraPanePaper(
                panel = classroom,
                pane = pane,
                repo = repository,
                rain = rainRoom,
                history = tabHistory,
                reading = deskReading,
                laser = laser,
                fingerDrawing = fingerDrawing,
                configure = ::configureSecond,
                coach = coach,
                onCoachOverflow = { coachOverflowSteps = it },
                onSideOverlayOrigin = { coachSideOrigin = it },
                onClosePane = { splitTabs.request = TabRequest.ClosePane(pane.paneId) },
                crossPaneDrag = crossPaneDrag,
                shortcuts = shortcuts,
            )
        }, study = {
            StudyWorkspace(classroom, repository, notebook.id, page.id,
                deskReading,
                laser, fingerDrawing, tabActions, rainRoom, ::configureSecond, { target ->
                canvas?.flushInput()
                latestNotebook.pages.indexOfFirst { it.id == target }.takeIf { it >= 0 }?.let { pageIndex = it }
            }, coach = coach, onCoachOverflow = { coachOverflowSteps = it }, onSideOverlayOrigin = { coachSideOrigin = it },
                crossPaneDrag = crossPaneDrag, shortcuts = shortcuts) { addition ->
                    if (page.id != addition.pageId || !requireEditableLayer()) return@StudyWorkspace
                    canvas?.flushInput()
                    val box = placeBlock(.70f, addition.aspect)
                    if (addition.path.isNotEmpty()) {
                        val old = page.images.firstOrNull { it.id == addition.replace && editableLayer(it.layerId) }
                        val image = old?.copy(path = addition.path) ?: InkImage(path = addition.path,
                            x = box.left, y = box.top, width = box.width(), height = box.height(), layerId = activeLayer, z = frontUnderInk())
                        applyPage(page.copy(images = if (old == null) page.images + image else page.images.map { if (it.id == old.id) image else it }))
                        canvas?.selectObject(image.id, isText = false)
                    } else if (addition.text.isNotBlank()) {
                        val note = InkText(text = addition.text, x = box.left, y = box.top, size = 15f, boxWidth = .7f, layerId = activeLayer, z = frontUnderInk())
                        applyPage(page.copy(texts = page.texts + note))
                        canvas?.selectObject(note.id, isText = true)
                    }
            }
        })
        if (showPages && !focusMode) {
            NotebookPageManager(notebook, page.id,
                onSelect = { id -> canvas?.flushInput(); pageIndex = notebook.pages.indexOfFirst { it.id == id }.coerceAtLeast(0); showPages = false; choosingPages = false },
                onClose = { showPages = false; choosingPages = false }, onAdd = ::addPage, onPageAction = ::pageAction, onMovePage = ::movePage,
                onPdf = { ids, share -> export("pdf", share, ids) }, startSelecting = choosingPages,
                onPagesColour = { ids, colour ->
                    // Several pages change at once, so (as for every page at once) the undo steps start over.
                    canvas?.flushInput()
                    undoStack = emptyList(); redoStack = emptyList()
                    val pages = pagesWithPaperColour(latestNotebook.pages.map { if (it.id == page.id) page else it }, ids, colour)
                    pages.firstOrNull { it.id == page.id }?.let { page = it }
                    onNotebookChange(latestNotebook.copy(pages = pages, updatedAt = System.currentTimeMillis()))
                },
                onDeletePages = { ids ->
                    canvas?.flushInput()
                    val current = latestNotebook.pages.map { if (it.id == page.id) page else it }
                    val kept = current.filterNot { it.id in ids }
                    if (kept.isNotEmpty() && !notebook.infiniteCanvas) {
                        // Stay on the current page if it survives, otherwise on the nearest earlier page that does.
                        val anchor = current.subList(0, safeIndex + 1).lastOrNull { it.id !in ids } ?: kept.first()
                        onNotebookChange(latestNotebook.copy(pages = kept, updatedAt = System.currentTimeMillis()))
                        pageIndex = kept.indexOfFirst { it.id == anchor.id }.coerceAtLeast(0)
                    }
                })
        }
        classroom.applyCovers = { crop, boxes, start ->
            val secondary = if (crop.side) requireNotNull(desk.secondary?.takeIf {
                it.noteId == desk.id && it.pageId == crop.page.id
            }) else null
            (secondary?.view ?: canvas)?.flushInput()
            val current = if (secondary != null) requireNotNull(secondary.latest()) else page
            require(current == crop.page)
            val layer = if (secondary == null) activeLayer else current.layers.last { it.visible && !it.locked }.id
            require(current.layers.any { it.id == layer && it.visible && !it.locked })
            val covers = crop.boxes(boxes, layer)
            if (secondary != null) {
                secondary.applyPage { it.copy(blocks = it.blocks + covers) }
                desk.sideActive = true
            } else {
                desk.sideActive = false
                applyPage(current.copy(blocks = current.blocks + covers))
            }
            if (start) {
                studying = true
                reviewing = false
                revealedCovers = emptyList()
                mode = CanvasMode.Write
            }
            "已添加 ${covers.size} 个遮挡，可整批撤销"
        }
        classroom.scan?.let { ScanDialog(classroom,it) }
        val practiceToApply = classroom.practiceRequest ?: initialPractice
        LaunchedEffect(practiceToApply?.id, notebook.id, page.id) {
            val req = practiceToApply ?: return@LaunchedEffect
            if (req.targetNoteId.isNotEmpty() && req.targetNoteId != notebook.id) return@LaunchedEffect
            if (req.targetPageId.isNotEmpty() && req.targetPageId != page.id) {
                val targetIdx = latestNotebook.pages.indexOfFirst { it.id == req.targetPageId }
                if (targetIdx >= 0) {
                    pageIndex = targetIdx
                } else {
                    android.widget.Toast.makeText(context, "原练习页已不存在，请重新选择手写页", android.widget.Toast.LENGTH_SHORT).show()
                    classroom.practiceRequest = null
                    onConsumePractice()
                }
                return@LaunchedEffect
            }
            canvas?.flushInput()
            if (!editableLayer(activeLayer)) {
                android.widget.Toast.makeText(context, "当前图层已锁定或隐藏，请切换到可写图层后重试", android.widget.Toast.LENGTH_SHORT).show()
                classroom.practiceRequest = null
                onConsumePractice()
                return@LaunchedEffect
            }
            val stemArea = InkRect(0.06f, 0.06f, 0.94f, 0.24f)
            val answerArea = InkRect(0.05f, 0.26f, 0.95f, 0.96f)
            val draftKey = "${req.id}:${notebook.id}:${page.id}"
            val draft = practiceDrafts.getOrPut(draftKey) { PracticeDraft(notebook.id, page.id, req.item, stemArea) }
            val updated = draft.insert(notebook.id, page, activeLayer)
            desk.sideActive = false
            applyPage(updated)
            coach.bindPractice(ActivePractice(
                id = req.id,
                topic = req.topic,
                item = req.item,
                noteId = notebook.id,
                pageId = page.id,
                questionId = "practice-${req.id}",
                area = answerArea,
            ))
            classroom.practiceRequest = null
            onConsumePractice()
        }
        InkCoachPreviewDialog(coach, activeCanvas()) { confirmed -> coach.confirmPreview(confirmed, scope) }
        InkCoachSetupDialog(coach, activeCoachPage(), activeCanvas(), activeCoachOrigin(), scope)
        if (showCoachSettings) {
            val coachVault = remember { InkVault(context.applicationContext) }
            var coachCfg by remember { mutableStateOf<org.json.JSONObject?>(null) }
            LaunchedEffect(showCoachSettings) {
                coachCfg = withContext(Dispatchers.IO) {
                    runCatching {
                        val src = coachVault.read("current").optString("source", "DeepSeek")
                        coachVault.read("profile-$src").takeIf { it.has("source") } ?: profileFor(src)
                    }.getOrElse { profileFor("DeepSeek") }
                }
            }
            coachCfg?.let { currentCfg ->
                TeacherSettings(coachVault, currentCfg, { showCoachSettings = false }) {
                    showCoachSettings = false
                    coach.invalidate(clearReminder = false)
                    scope.launch { coach.refreshModelCapability() }
                }
            }
        }
        TabSplitPreview(splitTabs)
        // #10 Floating infinite scratchpad window layered cleanly above single/multi-pane workspace.
        FloatingScratchpadOverlay(
            state = floatingScratchpad,
            brush = selectedBrush,
            fingerDrawing = fingerDrawing,
            pinchToZoom = pinchToZoom,
            pressureCurve = pressureCurve,
            pressureCurveEnabled = pressureCurveEnabled,
            velocityCurve = velocityCurve,
            velocityCurveEnabled = velocityCurveEnabled,
            tiltCurve = tiltCurve,
            tiltCurveEnabled = tiltCurveEnabled,
            holdForShapes = holdForShapes,
            holds = holds,
            straightHighlighter = straightHighlighter,
        )
        // #13 True immersive fullscreen exit pill (Back button also immediately restores chrome).
        ImmersiveFullscreenExitBadge(
            visible = focusMode,
            onExit = { focusMode = false },
            modifier = Modifier.align(Alignment.TopEnd).safeDrawingPadding(),
        )
        androidx.activity.compose.BackHandler(focusMode || classroom.capture != null || coach.selecting != null) {
            when {
                coach.selecting != null -> { coach.selecting = null; coach.pendingAction = null }
                classroom.capture != null -> classroom.capture = null
                focusMode -> focusMode = false
            }
        }
        busy?.let { label ->
            Box(Modifier.fillMaxSize().background(FolioColors.Surface.copy(alpha = .87f)).clickable(enabled = true) {}, contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) { CircularProgressIndicator(Modifier.size(26.dp)); Text(label, Modifier.padding(top = 14.dp), fontSize = 14.sp) }
            }
        }
        ScreenRectCaptureOverlay(
            controller = screenCapture,
            onPasteToNote = { saved ->
                val secondary = desk.target
                val targetView = secondary?.view ?: canvas
                targetView?.flushInput()
                val targetPage = secondary?.latest() ?: page
                val targetLayer = if (secondary == null) {
                    if (!requireEditableLayer()) return@ScreenRectCaptureOverlay false
                    activeLayer
                } else {
                    targetPage.layers.lastOrNull { it.visible && !it.locked }?.id ?: run {
                        android.widget.Toast.makeText(context, resources.getString(R.string.editor_error_choose_layer), android.widget.Toast.LENGTH_SHORT).show()
                        return@ScreenRectCaptureOverlay false
                    }
                }
                val targetInfinite = secondary?.note?.infiniteCanvas ?: notebook.infiniteCanvas
                val image = buildPastedCaptureInkImage(
                    saved = saved,
                    page = targetPage,
                    layerId = targetLayer,
                    canvas = targetView,
                    infiniteCanvas = targetInfinite,
                    fallbackCenterX = viewportCenterX,
                    fallbackCenterY = viewportCenterY,
                )
                if (secondary != null) {
                    secondary.applyPage { it.copy(images = it.images + image) }
                } else {
                    applyPage(page.copy(images = page.images + image))
                }
                selectedBlockId = null
                sheet = null
                targetView?.post { targetView.selectObject(image.id, isText = false) }
                true
            },
        )
        if (space == null && sheet == null && !studying && !reviewing && coach.selecting == null) {
            val side = desk.target
            val selected = if (side != null) side.objectId else selectedObjectId
            StickerControls(activeCanvas(), activeCoachPage(), selected) { image ->
                fun update(p: NotebookPage) = p.copy(images = p.images.map { if (it.id == image.id) image else it })
                if (side == null) applyPage(update(page)) else side.applyPage(::update)
            }
        }
        CrossPaneDragOverlay(coordinator = crossPaneDrag)
        space?.let { session ->
            val side = session.side
            SpaceOverlay(session, current = {
                space === session && desk.target === side && activeCanvas() === session.view &&
                    activeCoachPage() == session.plan.page && (if (side != null) side.latest() == session.plan.page
                    else repository.notebooks.firstOrNull { it.id == notebook.id }?.pages?.getOrNull(safeIndex) == session.plan.page)
            }, close = { space = null }, canUndo = (side?.undo ?: undoStack).isNotEmpty(),
                canRedo = (side?.redo ?: redoStack).isNotEmpty(), undo = ::undo, redo = ::redo, error = { message = it }) { changed ->
                session.view.deselectObject()
                if (side == null) {
                    selectedIds = emptySet()
                    applyPage(changed)
                } else {
                    side.selected = emptySet()
                    side.applyPage { changed }
                }
            }
        }
    }
}

@Composable
private fun NotebookPageCanvas(
    model: NotebookPage,
    isActive: Boolean,
    pageHeight: androidx.compose.ui.unit.Dp,
    slot: Modifier,
    swipeEnabled: Boolean,
    stackedCanvas: Boolean,
    freePan: Boolean,
    brush: BrushStyle,
    threshold: Float,
    pressureCurve: ResponseCurve,
    pressureCurveEnabled: Boolean,
    velocityCurveEnabled: Boolean,
    velocityCurve: ResponseCurve,
    tiltCurveEnabled: Boolean,
    tiltCurve: ResponseCurve,
    mode: CanvasMode,
    shape: ShapeKind,
    shapeFilled: Boolean,
    shapeFillColor: Int,
    shapeBorderNone: Boolean,
    shapeColor: Int,
    shapeWidth: Float,
    shapeLineStyle: ShapeLineStyle,
    fillColor: Int,
    eraserMode: EraserMode,
    eraserWidth: Float,
    eraseActiveLayerOnly: Boolean,
    lassoKind: LassoKind,
    fingerDrawing: Boolean,
    penButtons: PenButtonSettings,
    onPenButton: (PenClickAction) -> Unit,
    holdForShapes: Boolean,
    holds: HoldGestures,
    scribble: ScribbleErase,
    scribbleEraseV2Enabled: Boolean,
    crossPaneDrag: CrossPaneDragCoordinator,
    straightHighlighter: Boolean,
    unwritten: Set<String>,
    spelling: List<SpellingMark>,
    onSpellingTapped: (String) -> Unit,
    pinchToZoom: Boolean,
    pageSwipeEnabled: Boolean,
    longPressSelectEnabled: Boolean,
    onLongPressSelection: (Boolean) -> Unit,
    onEmbeddedAction: (InkText) -> Unit,
    onHorizontalFingerSwipe: (Int) -> Unit,
    activeLayerId: String,
    selectedIds: Set<String>,
    onVerticalFingerScroll: (Float) -> Unit,
    onVerticalFingerScrollEnd: () -> Unit = {},
    onCanvas: (InkCanvasView) -> Unit,
    onPageChange: (NotebookPage) -> Unit,
    onSelection: (Set<String>) -> Unit,
    onObjectSelection: (String?, Boolean) -> Unit,
    /** Scroll layout's shared zoom: (page height / width, zoom, horizontal offset), or null for a page with its own zoom. */
    documentViewport: Triple<Float, Float, Float>? = null,
    penState: DocumentPenState? = null,
    documentRuler: DocumentRulerState? = null,
    onBlockSelection: (String?) -> Unit,
    onBlockPastEdge: ((List<InkBlock>, List<InkStroke>, List<InkText>, List<InkImage>, String, Int, Set<String>, Set<String>) -> Unit)? = null,
    onCanvasAction: (CanvasAction) -> Unit,
    canPaste: Boolean,
    onColorPicked: (Int) -> Unit,
    onZoom: (InkCanvasView, Float) -> Unit,
    onEraseFinished: () -> Unit,
    studying: Boolean = false,
    revealedCovers: Set<String> = emptySet(),
    currentCover: String? = null,
    drawingScale: Int = 1,
    onCoverTapped: (String) -> Unit = {},
    onCoverRefused: () -> Unit = {},
) {
    key(model.id) {
        AndroidView(
            factory = { ctx -> InkCanvasView(ctx) { updated -> onPageChange(model.copy(strokes = updated)) } },
            update = { view ->
                // First, so a page scrolled into view lays out at the document's zoom and never reports its own default.
                view.documentZoom = documentViewport != null
                view.paperGaps = model.gaps
                view.freePan = freePan
                view.penState = penState; view.documentRuler = documentRuler
                documentViewport?.let { (shape, zoom, x) -> view.documentAspect = shape; view.applyDocumentViewport(zoom, x) }
                onCanvas(view)
                view.onStrokesChanged = { updated -> onPageChange(model.copy(strokes = updated.filter { s -> model.layers.any { it.id == s.layerId } })) }
                view.onObjectsChanged = { texts, images -> onPageChange(model.copy(texts = texts, images = images)) }
                view.onObjectSelectionChanged = { id, isText -> if (isActive) onObjectSelection(id, isText) }
                if (isActive && !view.paperTouch.activePage) view.reportObjectSelection()
                if (!isActive && view.paperTouch.activePage) view.deselectObject()
                view.paperTouch.activePage = isActive
                // Tables and sticky notes (issue #15: the Scroll layout never drew them).
                view.onBlocksChanged = { blocks, strokes, texts, images -> onPageChange(model.copy(blocks = blocks, strokes = strokes, texts = texts, images = images)) }
                view.onGroupChanged = { strokes, texts, images, blocks -> onPageChange(model.copy(strokes = strokes, texts = texts, images = images, blocks = blocks)) }
                view.onBlockSelectionChanged = { id -> if (isActive) onBlockSelection(id) }
                view.onBlockPastEdge = onBlockPastEdge
                view.onCanvasAction = { if (isActive) onCanvasAction(it) }; view.onGroupAction = view.onCanvasAction; view.canPaste = canPaste
                view.brush = brush; view.threshold = threshold
                view.pressureCurve = pressureCurve; view.pressureCurveEnabled = pressureCurveEnabled
                view.velocityCurveEnabled = velocityCurveEnabled; view.velocityCurve = velocityCurve
                view.tiltCurveEnabled = tiltCurveEnabled; view.tiltCurve = tiltCurve
                view.mode = mode; view.shapeKind = shape; view.shapeFilled = shapeFilled; view.shapeFillColor = shapeFillColor; view.shapeBorderNone = shapeBorderNone; view.shapeColor = shapeColor
                view.shapeWidth = shapeWidth; view.shapeLineStyle = shapeLineStyle; view.fillColor = fillColor
                view.onColorPicked = onColorPicked; view.eraserMode = eraserMode; view.eraserWidth = eraserWidth
                view.eraseActiveLayerOnly = eraseActiveLayerOnly; view.lassoKind = lassoKind
                view.onEraseFinished = onEraseFinished
                view.layers = model.layers; view.activeLayerId = activeLayerId; view.template = model.template; view.paperColor = model.paperColor
                view.fingerDrawing = fingerDrawing; view.pinchToZoomEnabled = pinchToZoom; view.singleFingerVerticalSwipe = swipeEnabled
                view.penButtons = penButtons; view.onPenButton = onPenButton
                view.holdForShapes = holdForShapes; view.holdErases = holds.erases; view.holdMillis = holds.millis; view.scribbleErases = scribbleEraseV2Enabled; view.onScribbleErased = scribble::erased; view.straightHighlighter = straightHighlighter; view.unwritten = unwritten
            view.crossPaneDragCoordinator = crossPaneDrag; view.crossPaneId = MAIN_PANE_ID
                view.spelling.marks = spelling; view.spelling.onTap = onSpellingTapped
                view.twoFingerVerticalScroll = stackedCanvas
                view.singlePageFingerSwipeEnabled = pageSwipeEnabled; view.onHorizontalFingerSwipe = onHorizontalFingerSwipe
                view.longPressSelectEnabled = longPressSelectEnabled
                view.onLongPressSelection = { isObject -> if (isActive) onLongPressSelection(isObject) }
                view.onEmbeddedAction = { item -> if (isActive) onEmbeddedAction(item) }
                view.onVerticalFingerScroll = onVerticalFingerScroll
                view.onVerticalFingerScrollEnd = onVerticalFingerScrollEnd
                if (!view.hasPendingEdits) { view.texts = model.texts; view.images = model.images; view.blocks = model.blocks; view.strokes = model.strokes }
                view.selectedStrokeIds = selectedIds
                view.onSelectionChanged = { onSelection(it) }
                view.onZoomChanged = { onZoom(view, it) }
                view.studying = studying; view.revealedCovers = revealedCovers; view.onCoverTapped = onCoverTapped; view.onCoverRefused = onCoverRefused; view.currentCover = currentCover; view.drawingScale = drawingScale
            },
            modifier = slot.fillMaxWidth().height(pageHeight).clipToBounds().background(Color(PAGE_DESK_COLOR)),
        )
    }
}

@Composable
private fun RecordingMiniPlayer(attachment: NoteAttachment, onClose: () -> Unit, modifier: Modifier = Modifier, onUnwritten: (Set<String>) -> Unit = {}) {
    val english = rememberEnglishResources()
    var ready by remember(attachment.id) { mutableStateOf(false) }
    var playing by remember(attachment.id) { mutableStateOf(false) }
    var duration by remember(attachment.id) { mutableIntStateOf(0) }
    var position by remember(attachment.id) { mutableIntStateOf(0) }
    var error by remember(attachment.id) { mutableStateOf(false) }
    val player = remember(attachment.id) { MediaPlayer() }
    DisposableEffect(player) {
        try {
            player.setDataSource(attachment.path)
            player.setOnPreparedListener {
                ready = true; duration = it.duration.coerceAtLeast(0)
                it.start(); playing = true
            }
            player.setOnCompletionListener { playing = false; position = duration }
            player.prepareAsync()
        } catch (_: Exception) { error = true }
        onDispose { runCatching { player.release() } }
    }
    // Ink written later in the recording than the moment playing. Nothing fades before playback starts or once it ends.
    val unwritten = if (!ready || (!playing && (position <= 0 || position >= duration))) emptySet()
        else attachment.inkTimes.filterValues { it > position }.keys
    LaunchedEffect(unwritten) { onUnwritten(unwritten) }
    DisposableEffect(attachment.id) { onDispose { onUnwritten(emptySet()) } }
    LaunchedEffect(player, playing) {
        while (playing) {
            position = runCatching { player.currentPosition }.getOrDefault(position)
            delay(300)
        }
    }
    fun clock(milliseconds: Int): String = "%d:%02d".format(Locale.US, milliseconds / 60_000, (milliseconds / 1_000) % 60)
    Surface(modifier.widthIn(max = 420.dp).fillMaxWidth(), shape = RoundedCornerShape(16.dp), shadowElevation = 6.dp,
        color = FolioColors.Surface, border = androidx.compose.foundation.BorderStroke(1.dp, ChromeLine)) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                InkSymbol(InkIcon.Microphone, Modifier.size(20.dp))
                Text(attachment.name.removeSuffix(".m4a"), Modifier.weight(1f).padding(start = 8.dp), maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 13.sp)
                InkToolButton(InkIcon.Close, stringResource(R.string.editor_close_player), onClose, tag = english.getString(R.string.editor_close_player))
            }
            if (error) Text(stringResource(R.string.editor_error_play_recording), fontSize = 12.sp)
            else {
                Slider(value = position.coerceIn(0, duration.coerceAtLeast(1)).toFloat(),
                    onValueChange = { value -> position = value.toInt(); if (ready) player.seekTo(position) },
                    valueRange = 0f..duration.coerceAtLeast(1).toFloat(), enabled = ready, modifier = Modifier.fillMaxWidth())
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("${clock(position)} / ${clock(duration)}", fontSize = 11.sp, modifier = Modifier.weight(1f))
                    TextButton(enabled = ready, onClick = { position = (position - 10_000).coerceAtLeast(0); player.seekTo(position) }) { Text("−10s") }
                    TextButton(enabled = ready, onClick = {
                        if (playing) { player.pause(); playing = false }
                        else { if (position >= duration) { position = 0; player.seekTo(0) }; player.start(); playing = true }
                    }) { Text(if (playing) stringResource(R.string.editor_pause) else stringResource(R.string.editor_play)) }
                    TextButton(enabled = ready, onClick = { position = (position + 10_000).coerceAtMost(duration); player.seekTo(position) }) { Text("+10s") }
                    TextButton(enabled = ready, onClick = { player.pause(); player.seekTo(0); position = 0; playing = false }) { Text(stringResource(R.string.editor_stop)) }
                }
            }
        }
    }
}

private fun Notebook.withPageStrokes(pageId: String, strokes: List<InkStroke>): Notebook = copy(
    updatedAt = System.currentTimeMillis(),
    pages = pages.map { if (it.id == pageId) it.copy(strokes = strokes) else it },
)

/** Thin monochrome slider matching [VariableWidthSlider]; Material's default track is too heavy for tool panels. */
@Composable
internal fun LineSlider(value: Float, range: ClosedFloatingPointRange<Float>, label: String, modifier: Modifier = Modifier, onValueChange: (Float) -> Unit) {
    val currentChange by rememberUpdatedState(onValueChange)
    val span = (range.endInclusive - range.start).coerceAtLeast(.0001f)
    Canvas(
        modifier.fillMaxWidth().height(28.dp).semantics {
            contentDescription = label
            stateDescription = "${((value - range.start) / span * 100).roundToInt()}%"
        }.pointerInput(range) {
            fun update(x: Float) {
                val inset = 9.dp.toPx()
                currentChange(range.start + span * ((x - inset) / (size.width - inset * 2f).coerceAtLeast(1f)).coerceIn(0f, 1f))
            }
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                update(down.position.x)
                drag(down.id) { change -> update(change.position.x); change.consume() }
            }
        },
    ) {
        val left = 9.dp.toPx(); val right = size.width - left; val center = size.height / 2f
        val thumb = Offset(left + (right - left) * ((value - range.start) / span).coerceIn(0f, 1f), center)
        drawLine(ChromeLine, Offset(left, center), Offset(right, center), 3.dp.toPx(), cap = StrokeCap.Round)
        drawLine(ChromeInk, Offset(left, center), Offset(thumb.x, center), 3.dp.toPx(), cap = StrokeCap.Round)
        drawCircle(FolioColors.Knob, 9.dp.toPx(), thumb)
        drawCircle(FolioColors.Muted, 9.dp.toPx(), thumb, style = Stroke(1.5.dp.toPx()))
    }
}

@Composable
internal fun VariableWidthSlider(value: Float, minimum: Float, maximum: Float, modifier: Modifier = Modifier,
                                accessibilityLabel: String = stringResource(R.string.editor_line_width), onValueChange: (Float) -> Unit) {
    val currentChange by rememberUpdatedState(onValueChange)
    val widthState = stringResource(R.string.editor_width_mm_short, value)
    Canvas(
        modifier.semantics {
            contentDescription = accessibilityLabel
            stateDescription = widthState
        }.pointerInput(minimum, maximum) {
            fun update(x: Float) {
                val inset = 8.dp.toPx()
                val fraction = ((x - inset) / (size.width - inset * 2f).coerceAtLeast(1f)).coerceIn(0f, 1f)
                currentChange(minimum + (maximum - minimum) * fraction)
            }
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                update(down.position.x)
                drag(down.id) { change -> update(change.position.x); change.consume() }
            }
        },
    ) {
        val left = 8.dp.toPx()
        val right = size.width - left
        val center = size.height / 2f
        val fraction = ((value - minimum) / (maximum - minimum).coerceAtLeast(.001f)).coerceIn(0f, 1f)
        val thin = 1.dp.toPx()
        val thick = 9.dp.toPx()
        val path = Path().apply {
            moveTo(left, center - thin / 2f)
            lineTo(right, center - thick / 2f)
            lineTo(right, center + thick / 2f)
            lineTo(left, center + thin / 2f)
            close()
        }
        drawPath(path, ChromeInk)
        val thumb = Offset(left + (right - left) * fraction, center)
        drawCircle(FolioColors.Knob, 9.dp.toPx(), thumb)
        drawCircle(FolioColors.Muted, 9.dp.toPx(), thumb, style = Stroke(1.5.dp.toPx()))
    }
}

/** Thin vertical lines on the left and right page edges while [visible] (read at draw time). */
private fun Modifier.pageEdges(visible: () -> Boolean) = drawWithContent {
    drawContent()
    if (visible()) {
        val stroke = 1.dp.toPx()
        drawRect(FolioColors.PageEdge, size = androidx.compose.ui.geometry.Size(stroke, size.height))
        drawRect(FolioColors.PageEdge, topLeft = Offset(size.width - stroke, 0f), size = androidx.compose.ui.geometry.Size(stroke, size.height))
    }
}

@Composable
private fun AddPageReveal(revealPxOf: () -> Float, thresholdPx: Float, overPage: Boolean, modifier: Modifier = Modifier, vertical: Boolean = false) {
    val density = androidx.compose.ui.platform.LocalDensity.current
    val revealPx = revealPxOf().coerceAtLeast(0f)
    val armed = revealPx >= thresholdPx
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    LaunchedEffect(armed) { if (armed) haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress) }
    val progress = (revealPx / thresholdPx).coerceIn(0f, 1f)
    val scale by androidx.compose.animation.core.animateFloatAsState(if (armed) 1.08f else .72f + .28f * progress, label = "add-page-scale")
    val sage = FolioColors.Sage
    val revealDp = with(density) { revealPx.toDp() }
    Box((if (vertical) modifier.fillMaxWidth().height(revealDp) else modifier.fillMaxHeight().width(revealDp)).clipToBounds()
        .background(if (overPage) FolioColors.Sage.copy(alpha = .06f + .06f * progress) else FolioColors.SurfaceRaised).testTag("add-page-reveal"),
        contentAlignment = Alignment.Center) {
        Column(Modifier.requiredWidth(200.dp).graphicsLayer { alpha = progress }, horizontalAlignment = Alignment.CenterHorizontally) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                InkSymbol(InkIcon.Previous, Modifier.graphicsLayer { if (vertical) { rotationZ = 90f; translationY = (1f - progress) * 18f } else translationX = (1f - progress) * 18f }, color = sage)
                Box(Modifier.graphicsLayer { scaleX = scale; scaleY = scale }.size(64.dp).clip(CircleShape).background(if (armed) sage else FolioColors.AccentSoft),
                    contentAlignment = Alignment.Center) {
                    InkSymbol(InkIcon.AddPage, Modifier.size(30.dp), color = if (armed) FolioColors.OnAccent else sage)
                }
            }
            Spacer(Modifier.height(12.dp))
            Text(if (armed) stringResource(R.string.editor_release_to_add_page) else stringResource(R.string.editor_swipe_to_add_page), color = if (armed) ChromeInk else ChromeMuted, fontSize = 13.sp)
        }
    }
}

/** Title of an editor sheet; [sheet] is the internal sheet identifier, never shown as is when a title exists. */
@Composable
private fun editorSheetTitle(sheet: String): String = when (sheet) {
    "paper" -> stringResource(R.string.editor_rail_paper)
    "table" -> stringResource(R.string.editor_rail_table)
    "stickers" -> stringResource(R.string.editor_rail_stickers)
    "pins" -> stringResource(R.string.editor_rail_pins)
    "templates" -> stringResource(R.string.editor_sheet_templates)
    "pens" -> stringResource(R.string.editor_sheet_pens)
    "layers" -> stringResource(R.string.editor_rail_layers)
    "shapes" -> stringResource(R.string.editor_rail_shapes)
    "eraser" -> stringResource(R.string.editor_eraser)
    "erase layer ink" -> stringResource(R.string.editor_sheet_erase_layer_ink)
    "erase all ink" -> stringResource(R.string.editor_sheet_erase_all_ink)
    "lasso" -> stringResource(R.string.editor_rail_lasso)
    "selection" -> stringResource(R.string.editor_sheet_selection)
    "arrange" -> stringResource(R.string.editor_sheet_arrange)
    "note" -> stringResource(R.string.block_sticky_note)
    "table style" -> stringResource(R.string.editor_sheet_table_style)
    "to text" -> stringResource(R.string.editor_convert_to_text)
    "selection layer" -> stringResource(R.string.editor_sheet_selection_layer)
    "delete selection" -> stringResource(R.string.editor_sheet_delete_selection)
    "selection style" -> stringResource(R.string.editor_sheet_selection_style)
    "selection color" -> stringResource(R.string.editor_sheet_selection_color)
    "fill" -> stringResource(R.string.editor_fill)
    "text" -> stringResource(R.string.editor_rail_text)
    "card" -> stringResource(R.string.editor_sheet_card)
    "timestamp" -> stringResource(R.string.editor_date_time)
    "edit text" -> stringResource(R.string.editor_text_box)
    "rename" -> stringResource(R.string.editor_rename)
    "tags" -> stringResource(R.string.editor_sheet_tags)
    "outline" -> stringResource(R.string.editor_sheet_outline)
    "insert" -> stringResource(R.string.editor_rail_insert)
    "attachments" -> stringResource(R.string.editor_sheet_attachments)
    "recordings" -> stringResource(R.string.editor_recordings)
    "page+" -> stringResource(R.string.editor_sheet_page_add)
    "page from notebook" -> stringResource(R.string.editor_sheet_page_from_notebook)
    "link notes" -> stringResource(R.string.editor_link_notes)
    "website link" -> stringResource(R.string.editor_sheet_website_link)
    "share & export" -> stringResource(R.string.editor_sheet_share_export)
    "zoom" -> stringResource(R.string.editor_sheet_zoom)
    "gestures" -> stringResource(R.string.editor_rail_gestures)
    "study" -> stringResource(R.string.editor_study_title)
    "stamps" -> stringResource(R.string.editor_stamps_title)
    "timer" -> stringResource(R.string.timer_title)
    "drawing scale" -> stringResource(R.string.editor_drawing_scale)
    "customize toolbar" -> stringResource(R.string.editor_customize_toolbar)
    "page layout" -> stringResource(R.string.editor_tool_page_layout)
    "search" -> stringResource(R.string.editor_search)
    "more" -> stringResource(R.string.editor_more)
    "clear page" -> stringResource(R.string.editor_clear_page)
    "delete page" -> stringResource(R.string.editor_delete_page)
    else -> sheet.replaceFirstChar { it.uppercase() }
}

/** Display name of a toolbar tool; [tool] is the English identifier stored in the `toolbarTools` preference. */
@Composable
private fun toolbarToolLabel(tool: String): String = when (tool) {
    "Template" -> stringResource(R.string.editor_rail_template)
    "Layers" -> stringResource(R.string.editor_rail_layers)
    "Shapes" -> stringResource(R.string.editor_rail_shapes)
    "Lasso" -> stringResource(R.string.editor_rail_lasso)
    "Fill" -> stringResource(R.string.editor_fill)
    "Laser" -> stringResource(R.string.tools_laser)
    "Beautify" -> stringResource(R.string.editor_beautify)
    "Pressure" -> stringResource(R.string.editor_rail_pressure)
    "Gestures" -> stringResource(R.string.editor_rail_gestures)
    "Table" -> stringResource(R.string.editor_rail_table)
    "Stickers" -> stringResource(R.string.editor_rail_stickers)
    "Sticky" -> stringResource(R.string.editor_sticky_note)
    "Study" -> stringResource(R.string.editor_rail_study)
    "Stamps" -> stringResource(R.string.editor_rail_stamps)
    "Timer" -> stringResource(R.string.timer_title)
    "Ruler" -> stringResource(R.string.editor_rail_ruler)
    "Pages" -> stringResource(R.string.tools_tool_pages)
    "Zoom" -> stringResource(R.string.editor_sheet_zoom)
    "Page layout" -> stringResource(R.string.editor_tool_page_layout)
    "Text" -> stringResource(R.string.editor_rail_text)
    "Insert" -> stringResource(R.string.editor_rail_insert)
    "Web" -> stringResource(R.string.web_tool)
    "Page +" -> stringResource(R.string.editor_rail_page_add)
    "SavePage" -> "存本页"
    "Share" -> stringResource(R.string.editor_rail_share)
    else -> tool
}

/**
 * The layer the pen writes on when a page opens: the first one, unless it is locked or hidden (an imported Word or
 * PowerPoint page puts its design on a locked first layer); then "ink" if it can be drawn on, else the first that can.
 */
internal fun startLayer(layers: List<InkLayer>): String {
    val editable = { layer: InkLayer -> layer.visible && !layer.locked }
    val first = layers.first()
    if (editable(first)) return first.id
    return (layers.firstOrNull { it.id == "ink" && editable(it) } ?: layers.firstOrNull(editable) ?: first).id
}

/** A text box over the handwriting: same left edge and line breaks, size from a written line, kept on the page. */
internal fun handwritingTextBox(context: android.content.Context, strokes: List<InkStroke>, text: String, below: Boolean, choice: FontChoice, infinite: Boolean, shape: Float, sizeOf: (Float) -> Float = { it }): InkText {
    val points = strokes.flatMap { it.points }
    val left = points.minOf { it.x }
    val top = points.minOf { it.y }; val bottom = points.maxOf { it.y }
    val files = choice.storedFiles(context)
    val size = sizeOf(HandwritingLayout.size(strokes, text, InkText(text = text, x = 0f, y = 0f, font = choice.builtIn, fontFiles = files), shape))
    // The baseline that puts the top of the first line's letters where the top of the writing was.
    val rise = HandwritingLayout.letters(text.lineSequence().first(), InkText(text = text, x = 0f, y = 0f, size = size, font = choice.builtIn, fontFiles = files)).top
    val baseline = (if (below) bottom + .01f else top) - rise / (600f * shape)
    // The text starts where the writing did. Only when its longest word would pass the page's right edge does it move left, by just enough.
    val shaped = InkText(text = text, x = 0f, y = baseline, size = size, layerId = strokes.first().layerId,
        color = strokes.first().color, font = choice.builtIn, fontFiles = files)
    val longestWord = text.split(' ', '\n').maxOf { HandwritingLayout.width(it, shaped) } + .02f
    val x = if (infinite) left else left.coerceIn(0f, (.97f - longestWord).coerceAtLeast(0f))
    val block = shaped.copy(x = x)
    // An infinite canvas has no edge: a line written zoomed out is wider than a page and stays one line.
    return HandwritingLayout.fit(block, if (infinite) maxOf(.9f, (points.maxOf { it.x } - left) * 1.1f) else .97f - x)
}
/** Marks a confirmation that applies one of the user's own templates to all pages (the rest of the text is the template's file name). */
private const val OWN_PREFIX = "custom:"

private const val LESSON_WIDGET_MARKER = 0x4D4F5731

/** Reads the embedded interactive classroom widget payload appended to a `lesson-*.png` image. */
private fun openLessonWidget(ctx: Context, img: InkImage): org.json.JSONObject {
    val file = File(img.path).canonicalFile
    require(file.parentFile == File(ctx.filesDir, "media").canonicalFile)
    return java.io.RandomAccessFile(file, "r").use {
        it.seek(it.length() - 8)
        val size = it.readInt()
        require(size in 1..160000 && it.readInt() == LESSON_WIDGET_MARKER)
        it.seek(it.length() - 8 - size)
        val bytes = ByteArray(size)
        it.readFully(bytes)
        jo("type" to "open", "id" to img.id, "w" to org.json.JSONObject(String(bytes, Charsets.UTF_8)))
    }
}
