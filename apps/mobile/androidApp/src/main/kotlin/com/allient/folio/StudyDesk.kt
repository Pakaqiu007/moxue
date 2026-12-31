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
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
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

/** A second page owns its data and selection, never a separate brush or key handler. */
internal class DeskPage(val noteId: String, val pageId: String, private val repo: NotebookViewModel,
                        private val onMutated: () -> Unit = {}) {
    var view: InkCanvasView? = null
    var selected by mutableStateOf(emptySet<String>())
    var objectId: String? = null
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
        repo.replacePage(noteId,after,false)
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
        repo.replacePage(noteId, from.removeAt(from.lastIndex),false)
        onMutated()
    }
    fun turn(desk: StudyDesk, delta: Int) {
        val next = note?.pages?.getOrNull(index + delta) ?: return
        view?.flushInput()
        desk.follow = false
        desk.pageId = next.id
        repo.saveNotes(repo.notebooks.map { if(it.id == noteId) it.copy(lastViewedPageId=next.id) else it })
    }
}

internal class StudyDesk {
    var onSideMutated: (() -> Unit)? = null
    var secondary by mutableStateOf<DeskPage?>(null)
    var sideActive by mutableStateOf(false)
    val target get() = secondary?.takeIf { sideActive && it.noteId == id }
    var id by mutableStateOf<String?>(null)
    var picker by mutableStateOf(false)
    var left by mutableStateOf(false)
    var floating by mutableStateOf(false)
    var fraction by mutableFloatStateOf(.48f)
    var x by mutableStateOf(32.dp)
    var y by mutableStateOf(42.dp)
    var width by mutableStateOf(456.dp)
    var height by mutableStateOf(404.dp)
    var captureSide by mutableStateOf(false)
    var rain by mutableStateOf(false)
    var rainActive by mutableStateOf(false)
    var pageId by mutableStateOf<String?>(null)
    var follow by mutableStateOf(true)
    val docked get() = id != null && !floating
    fun open(note: Notebook?) {
        secondary?.view?.flushInput()
        sideActive = note != null
        id = note?.id
        pageId = note?.lastViewedPageId
        picker = false
        if (note == null) floating = false
    }
}

@Composable
internal fun StudyWorkspace(panel: StudyPanel, repo: NotebookViewModel, main: String, destination: String,
                            topInset: Dp, laser: LaserState, fingerDrawing: Boolean,
                            configure: (InkCanvasView, DeskPage) -> Unit,
                            jumpMain: (String) -> Unit,
                            coach: InkCoachState? = null,
                            onCoachOverflow: (List<Int>) -> Unit = {},
                            onSideOverlayOrigin: (Offset) -> Unit = {},
                            insert: (StudyInsert) -> Unit) {
    val desk = panel.desk
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val note = desk.id?.let { id -> repo.notebooks.firstOrNull { it.id == id && id != main && it.deletedAt == 0L } }
    val rain = remember { RainRoom() }
    var importing by remember { mutableStateOf(false) }
    fun select(book: Notebook?) {
        rain.disconnect()
        panel.capture = null
        desk.open(book)
        if (book != null && panel.mode == 1) panel.mode = 2
    }
    LaunchedEffect(desk.id, main, note == null) {
        if (desk.id != null && note == null) select(null)
    }
    var preparing by remember { mutableStateOf(false) }
    fun practice() {
        if (!BuildConfig.DEBUG) return
        if (preparing) return
        desk.picker=false
        preparing=true
        scope.launch {
            try {
                val saved=repo.notebooks.firstOrNull { candidate ->
                    candidate.deletedAt==0L && candidate.id!=main && PRACTICE_TAG in candidate.tags &&
                        candidate.pages.size==3 && (0..2).all { i ->
                            candidate.pages.any { p -> p.images.any { it.layerId=="rain-$i" && File(it.path).isFile } }
                        }
                }
                val book=saved ?: withContext(Dispatchers.IO) { practiceNotebook(ctx.applicationContext) }
                if(saved==null) repo.saveNotes(listOf(book)+repo.notebooks)
                select(book)
                desk.follow=true
                rain.startPractice(book)
            } catch(e: CancellationException) { throw e }
            catch(_: Exception) { Toast.makeText(ctx,"无法打开离线课件，请检查存储空间",Toast.LENGTH_LONG).show() }
            finally { preparing=false }
        }
    }
    if(preparing) AlertDialog(onDismissRequest={},confirmButton={},text={ Text("正在准备离线课件…") })
    LaunchedEffect(rain.hasTeacher) { desk.rainActive = rain.hasTeacher }
    RainConnection(rain, desk, repo, main, panel, ::practice)
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            importing = true
            try {
                val book = withContext(Dispatchers.IO) {
                    val name = ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                        ?.use { if(it.moveToFirst()) it.getString(0) else null } ?: "课件"
                    val files = NotebookFiles(ctx)
                    val pages = if (name.endsWith(".pdf", true) || ctx.contentResolver.getType(uri) == "application/pdf")
                        files.importPdfPages(uri) else files.importOfficePages(uri, OfficeRenderer.Kind.Pptx, editableText = false, landscape = true)
                    require(pages.isNotEmpty())
                    Notebook(title = name.substringBeforeLast('.'), pages = pages.pages, pageAspect = pages.pageAspect)
                }
                repo.saveNotes(listOf(book) + repo.notebooks)
                select(book)
            } catch(e: CancellationException) { throw e }
            catch(_: Exception) { Toast.makeText(ctx,"导入失败，请尝试将课件导出为 PDF 再打开",Toast.LENGTH_LONG).show() }
            finally { importing = false }
        }
    }
    if (desk.picker) AlertDialog(
        onDismissRequest = { desk.picker = false },
        modifier = Modifier.semantics { testTagsAsResourceId = true }.testTag("study-desk-picker"),
        title = { Text("双开学习") },
        confirmButton = { TextButton({ desk.picker = false }) { Text("取消") } },
        text = {
            Column {
                Button({
                    val book = Notebook(title = "无限草稿 " + (repo.notebooks.count { it.infiniteCanvas } + 1),
                        infiniteCanvas = true, pages = listOf(NotebookPage(template = InfinitePaper("blank").template)))
                    repo.saveNotes(listOf(book) + repo.notebooks)
                    select(book)
                }, Modifier.fillMaxWidth()) { Text("＋  新建无限白板") }
                FilledTonalButton({ importer.launch(arrayOf("application/pdf",
                    "application/vnd.openxmlformats-officedocument.presentationml.presentation")) },
                    Modifier.fillMaxWidth().padding(top = 6.dp), enabled = !importing) {
                    Text(if(importing) "正在导入…" else "导入 PPTX / PDF 课件")
                }
                Text("打开另一本笔记",Modifier.padding(vertical = 10.dp),fontSize = 13.sp)
                LazyColumn(Modifier.heightIn(max = 252.dp)) {
                    items(repo.notebooks.filter { it.id != main && it.deletedAt == 0L }.sortedByDescending { it.updatedAt }, key = { it.id }) { item ->
                        Row(Modifier.fillMaxWidth().clickable { select(item) }.padding(vertical = 12.dp)) {
                            Text(item.title, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(if (item.infiniteCanvas) "白板" else "${item.pages.size} 页", fontSize = 12.sp)
                        }
                    }
                }
            }
        })
    if (note == null && panel.mode == 0) return
    BoxWithConstraints(Modifier.fillMaxSize().padding(top=topInset)) {
        val fullW = maxWidth
        val fullH = maxHeight
        val side = panel.splitWidth(fullW)
        val align = if (desk.left) Alignment.TopStart else Alignment.TopEnd
        val ai = panel.mode == 2 && !panel.minimized
        val stack = desk.docked && ai
        val top = if (stack) fullH * desk.fraction else 0.dp
        val inset = if(desk.left) Modifier.padding(end = 20.dp) else Modifier.padding(start = 20.dp)
        if (note != null) {
            val density = LocalDensity.current
            val w = desk.width.coerceIn(minOf(280.dp,fullW),fullW)
            val h = desk.height.coerceIn(minOf(210.dp,fullH),fullH)
            val x = desk.x.coerceIn(0.dp,fullW-w)
            val y = desk.y.coerceIn(0.dp,fullH-h)
            val pos = if (desk.floating) Modifier.offset(x,y).size(w,h).zIndex(2f)
                else Modifier.align(align).width(side).height(if(stack)top else fullH).then(inset)
            val move = Modifier.pointerInput(desk.floating,fullW,fullH,w,h) {
                if(desk.floating) detectDragGestures { c,d ->
                    c.consume()
                    with(density) {
                        desk.x = (desk.x.coerceIn(0.dp,fullW-w)+d.x.toDp()).coerceIn(0.dp,fullW-w)
                        desk.y = (desk.y.coerceIn(0.dp,fullH-h)+d.y.toDp()).coerceIn(0.dp,fullH-h)
                    }
                }
            }
            val resize = Modifier.pointerInput(x,y,fullW,fullH) {
                detectDragGestures { c,d ->
                    c.consume()
                    with(density) {
                        desk.width = (desk.width.coerceAtMost(fullW-x)+d.x.toDp()).coerceIn(minOf(fullW-x,280.dp),fullW-x)
                        desk.height = (desk.height.coerceAtMost(fullH-y)+d.y.toDp()).coerceIn(minOf(fullH-y,210.dp),fullH-y)
                    }
                }
            }
            Surface(pos,shape = RoundedCornerShape(if(desk.floating)14.dp else 0.dp),shadowElevation = 9.dp) {
                Column(Modifier.fillMaxSize().padding(bottom = if(stack)10.dp else 0.dp)) {
                    if(BuildConfig.DEBUG && rain.practicing) {
                        Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.secondaryContainer)
                            .horizontalScroll(rememberScrollState()).padding(horizontal=6.dp),
                            verticalAlignment=Alignment.CenterVertically, horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                            val teacher=(rain.position?.page ?: 0)+1
                            Text("模拟老师 · 第 ${teacher} 页",fontSize=13.sp,color=MaterialTheme.colorScheme.onSecondaryContainer)
                            DeskAction(if(teacher==note.pages.size) "老师回首页" else "老师翻页",active=true) {
                                rain.advancePractice(note)
                            }
                            Text(if(desk.follow) "手动翻页可暂停跟随" else "点「跟随」同步",
                                fontSize=12.sp,color=MaterialTheme.colorScheme.onSecondaryContainer)
                        }
                    }
                    key(note.id) {
                        SecondPaper(panel, note, repo, rain, move, resize, { select(null) },
                            laser, fingerDrawing, configure, coach, onCoachOverflow, onSideOverlayOrigin)
                    }
                }
            }
        }
        if(panel.mode != 0) {
            val pos = if(ai) Modifier.align(align).width(side).height(fullH-top).offset(y=top).then(inset)
                .padding(top=if(stack)10.dp else 0.dp) else Modifier.fillMaxSize().zIndex(3f)
            Box(pos) {
                StudyRoom(panel, destination, insert, repo, onPracticeInNote = { req ->
                    desk.secondary?.view?.flushInput()
                    if (panel.mode == 1) panel.mode = 2
                    desk.sideActive = false
                    panel.practiceRequest = req
                }) { book, target ->
                    desk.secondary?.view?.flushInput()
                    if (panel.mode == 1) panel.mode = 2
                    if (book.id == main) {
                        desk.sideActive = false
                        jumpMain(target)
                    } else {
                        if (desk.id != book.id) select(book)
                        desk.follow = false
                        desk.pageId = target
                        desk.sideActive = true
                    }
                }
            }
        }
        // Keep the wide resize handles from stealing a lasso started near either seam.
        if (panel.capture == null) {
            if(ai || desk.docked) SplitGrip(panel,side,fullW,Modifier.align(align))
            if(stack) StackGrip(desk,top,fullH,Modifier.align(align).width(side).then(inset))
        }
    }
}

@Composable
private fun StackGrip(desk: StudyDesk, top: Dp, height: Dp, modifier: Modifier) {
    var delta by remember(top,height) { mutableFloatStateOf(0f) }
    val density = LocalDensity.current
    val color = MaterialTheme.colorScheme.primary
    Box(modifier.offset(y=top-16.dp).height(32.dp).pointerInput(top,height) {
        val limit = minOf(172.dp,height*.40f)
        detectDragGestures(onDragCancel = { delta=0f }, onDragEnd = {
            if(height>0.dp) desk.fraction = (top+with(density){delta.toDp()}) / height
            delta=0f
        }) { c,d ->
            c.consume()
            delta=(delta+d.y).coerceIn((limit-top).toPx(),(height-limit-top).toPx())
        }
    },contentAlignment=Alignment.Center) {
        Box(Modifier.graphicsLayer { translationY=delta }.fillMaxWidth().height(if(delta==0f)1.dp else 3.dp).background(color.copy(alpha=.55f)))
        Box(Modifier.graphicsLayer { translationY=delta }.size(66.dp,6.dp).background(color,RoundedCornerShape(4.dp)))
    }
}

@Composable
internal fun DeskAction(title: String, active: Boolean = false, click: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Text(title, Modifier.background(if(active) scheme.primaryContainer else scheme.surface, RoundedCornerShape(8.dp))
        .clickable(onClick=click).padding(horizontal=9.dp,vertical=9.dp),
        color=if(active) scheme.onPrimaryContainer else scheme.primary, fontSize=13.sp,maxLines=1)
}

@Composable
private fun SecondPaper(panel: StudyPanel, note: Notebook, repo: NotebookViewModel, rain: RainRoom,
                        move: Modifier, resize: Modifier, close: () -> Unit,
                        laser: LaserState, fingerDrawing: Boolean, configure: (InkCanvasView, DeskPage) -> Unit,
                        coach: InkCoachState?, onCoachOverflow: (List<Int>) -> Unit,
                        onSideOverlayOrigin: (Offset) -> Unit) {
    val desk = panel.desk
    val scope = rememberCoroutineScope()
    val index = note.pages.indexOfFirst { it.id == desk.pageId }.coerceAtLeast(0)
    val page = note.pages.getOrNull(index) ?: return
    var menu by remember { mutableStateOf(false) }
    key(page.id) {
        val editor = remember { DeskPage(note.id,page.id,repo) { desk.onSideMutated?.invoke() } }
        var view by remember { mutableStateOf<InkCanvasView?>(null) }
        val layer = page.layers.lastOrNull { it.visible && !it.locked }
        val pending = page.layers.any { it.id.startsWith("rain-") } && page.images.none { it.layerId.startsWith("rain-") }
        DisposableEffect(editor, pending, layer == null) {
            desk.secondary = if(pending || layer==null) null else editor
            onDispose {
                view?.flushInput()
                if (desk.secondary === editor) desk.secondary=null
            }
        }
        Row(Modifier.fillMaxWidth().background(if(desk.sideActive) MaterialTheme.colorScheme.secondaryContainer
            else MaterialTheme.colorScheme.surface),verticalAlignment=Alignment.CenterVertically) {
            Text((if(desk.floating)"⠿ " else "") + note.title, move.weight(1f).clickable { desk.sideActive=true }.padding(8.dp),
                fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color=if(desk.sideActive) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface)
            if(rain.hasTeacher) DeskAction(if(desk.follow)"跟随中" else "跟随",desk.follow) { desk.follow=!desk.follow }
            Box {
                DeskAction("•••") { menu=true }
                DropdownMenu(menu,{menu=false}) {
                    DropdownMenuItem(text={Text(if(desk.floating)"停靠" else "浮窗")},onClick={menu=false;desk.floating=!desk.floating})
                    DropdownMenuItem(text={Text(if(desk.left)"靠右" else "靠左")},onClick={
                        menu=false; desk.left=!desk.left; desk.floating=false
                    })
                    DropdownMenuItem(text={Text("复位")},onClick={menu=false;view?.resetViewport()})
                    if(!note.infiniteCanvas) {
                        DropdownMenuItem(text={Text("上一页")},enabled=index>0,onClick={menu=false;desk.sideActive=true;editor.turn(desk,-1)})
                        DropdownMenuItem(text={Text("下一页")},enabled=index<note.pages.lastIndex,onClick={menu=false;desk.sideActive=true;editor.turn(desk,1)})
                    }
                    DropdownMenuItem(text={Text("关闭副页")},onClick={menu=false;close()})
                }
            }
            if(desk.floating) Text("◢",resize.padding(10.dp))
        }
        var sideOrigin by remember { mutableStateOf(Offset.Zero) }
        var sideSize by remember { mutableStateOf(IntSize.Zero) }
        Box(Modifier.fillMaxSize().clipToBounds().onGloballyPositioned {
            sideOrigin = it.positionInWindow()
            sideSize = it.size
            if (coach != null && coach.activeSide && coach.activeNoteId == note.id && coach.activePageId == page.id) {
                onSideOverlayOrigin(sideOrigin)
            }
        }.laserPointer(laser,fingerDrawing,independent=true)) {
            AndroidView(modifier=Modifier.fillMaxSize(), factory={ context ->
                InkCanvasView(context) { strokes -> editor.applyPage { it.copy(strokes=strokes) } }.also { paper ->
                    editor.view=paper
                    view=paper
                    // Fit landscape slides within both dividers until the user pinches.
                    if (!note.infiniteCanvas && note.pageAspect in WIDE_PAGE_ASPECT_RANGE) {
                        paper.addOnLayoutChangeListener { _, l,t,r,b,_,_,_,_ ->
                            paper.pageWidthPx=minOf(r-l,((b-t)/note.pageAspect).roundToInt()).coerceAtLeast(1)
                        }
                    }
                }
            }, update={ v ->
                v.infiniteCanvas = note.infiniteCanvas
                v.documentAspect = pageHeightRatio(note.pageAspect)
                v.freePan = true
                v.template = page.template
                v.paperColor = page.paperColor
                v.layers = page.layers
                v.activeLayerId = layer?.id ?: ""
                v.onPaperTarget = { desk.sideActive=true }
                v.onViewportChanged = { coach?.bumpViewport() }
                v.onStrokeStarted = { id, ts -> coach?.recordStrokeStarted(id, ts) }
                v.coachPainter = if (coach != null && coach.activeSide && coach.activeNoteId == note.id && coach.activePageId == page.id) coach.painter else null
                v.onObjectsChanged = { texts,images -> editor.applyPage { it.copy(texts=texts,images=images) } }
                v.onObjectSelectionChanged = { id,_ -> editor.objectId=id }
                v.onGroupChanged = { strokes,texts,images,blocks ->
                    editor.applyPage { it.copy(strokes=strokes,texts=texts,images=images,blocks=blocks) }
                }
                v.onBlocksChanged = { blocks,strokes,texts,images ->
                    editor.applyPage { it.copy(strokes=strokes,texts=texts,images=images,blocks=blocks) }
                }
                configure(v,editor)
                if (!v.hasPendingEdits) {
                    v.texts=page.texts; v.images=page.images; v.blocks=page.blocks; v.strokes=page.strokes
                }
            })
            if(layer == null || pending) Surface(Modifier.fillMaxSize().clickable { if(pending) rain.retry++ }) {
                Box(contentAlignment=Alignment.Center) {
                    Text(if(!pending)"没有可写图层" else rain.status.ifEmpty { "本页未缓存，请在雨课堂中打开" },fontSize=13.sp)
                }
            }
            if (coach != null && coach.activeSide && coach.activeNoteId == note.id && coach.activePageId == page.id) {
                InkCoachOverlayLayer(coach, view, sideOrigin, sideSize, page = page, onOverflowChanged = onCoachOverflow)
                InkCoachSelectionOverlay(coach, page, view, sideOrigin, scope)
            }
            if(desk.captureSide) QuestionCapture(panel,note.pages,page,view,emptyMap(),false)
        }
    }
}

internal fun renderExcerpt(dir: File, pageId: String, page: NotebookPage, infinite: Boolean, shape: Float,
                           width: Int, height: Int, zoom: Float, x: Float, y: Float): StudyInsert {
    val ratio = if(infinite) height.toFloat()/width.coerceAtLeast(1) else shape
    val w = (1920 / maxOf(1f,ratio)).roundToInt().coerceAtLeast(1)
    val h = (w*ratio).roundToInt().coerceIn(1,1920)
    val bitmap = Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888)
    val file = File(File(dir,"media").apply { mkdirs() }, "excerpt-${UUID.randomUUID()}.png")
    try {
        val canvas = Canvas(bitmap)
        canvas.drawColor(InfinitePaper.parse(page.template)?.background ?: android.graphics.Color.WHITE)
        val dw = if(infinite) (w*zoom).roundToInt().coerceAtLeast(1) else w
        val dh = if(infinite) (dw*shape).roundToInt().coerceAtLeast(1) else h
        if(infinite) canvas.translate(-x*dw,-y*dh)
        NotebookRenderer.drawPage(canvas,page,dw,dh,dir)
        file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG,100,it)) }
        return StudyInsert(pageId,path=file.absolutePath,aspect=h.toFloat()/w)
    } finally { bitmap.recycle() }
}


