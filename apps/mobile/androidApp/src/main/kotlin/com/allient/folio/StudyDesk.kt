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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import kotlinx.coroutines.*
import java.io.File
import java.util.UUID
import kotlin.math.roundToInt

internal class StudyDesk {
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
    var pageId by mutableStateOf<String?>(null)
    var follow by mutableStateOf(true)
    val docked get() = id != null && !floating
    fun open(note: Notebook?) {
        id = note?.id
        pageId = note?.lastViewedPageId
        picker = false
        if (note == null) floating = false
    }
}

@Composable
internal fun StudyWorkspace(panel: StudyPanel, repo: NotebookViewModel, main: String, destination: String,
                            insert: (StudyInsert) -> Unit) {
    val desk = panel.desk
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val note = desk.id?.let { id -> repo.notebooks.firstOrNull { it.id == id && id != main && it.deletedAt == 0L } }
    val rain = remember { RainRoom() }
    val latestInsert by rememberUpdatedState(insert)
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
    RainConnection(rain, desk, repo, main, panel)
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
    if (desk.picker) AlertDialog(onDismissRequest = { desk.picker = false }, title = { Text("双开学习") },
        confirmButton = { TextButton({ desk.picker = false }) { Text("取消") } },
        text = {
            Column {
                Button({
                    val book = Notebook(title = "无限草稿 " + (repo.notebooks.count { it.infiniteCanvas } + 1),
                        infiniteCanvas = true, pages = listOf(NotebookPage(template = InfinitePaper("blank").template)))
                    repo.saveNotes(listOf(book) + repo.notebooks)
                    select(book)
                }, Modifier.fillMaxWidth()) { Text("＋  新建无限白板") }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton({ desk.picker = false; desk.rain = true }, Modifier.weight(1f)) { Text("雨课堂") }
                    FilledTonalButton({ importer.launch(arrayOf("application/pdf",
                        "application/vnd.openxmlformats-officedocument.presentationml.presentation")) },
                        Modifier.weight(1.3f), enabled = !importing, contentPadding = PaddingValues(4.dp)) {
                        Text(if(importing) "正在导入…" else "PPTX / PDF")
                    }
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
    BoxWithConstraints(Modifier.fillMaxSize()) {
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
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text((if(desk.floating)"⠿ " else "") + note.title, move.weight(1f).padding(9.dp),
                            fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        DeskAction(if(desk.left)"靠右" else "靠左") { desk.left = !desk.left; desk.floating = false }
                        DeskAction(if(desk.floating)"停靠" else "浮窗") { desk.floating = !desk.floating }
                        DeskAction("关闭") { select(null) }
                        if(desk.floating) Text("◢",resize.padding(10.dp))
                    }
                    key(note.id) {
                        SecondPaper(panel, note, repo, rain, destination) { latestInsert(it) }
                    }
                }
            }
        }
        if(panel.mode != 0) {
            val pos = if(ai) Modifier.align(align).width(side).height(fullH-top).offset(y=top).then(inset)
                .padding(top=if(stack)10.dp else 0.dp) else Modifier.fillMaxSize().zIndex(3f)
            Box(pos) { StudyRoom(panel,destination,insert) }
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
                        destination: String, insert: (StudyInsert) -> Unit) {
    val desk = panel.desk
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val index = note.pages.indexOfFirst { it.id == desk.pageId }.coerceAtLeast(0)
    val page = note.pages.getOrNull(index) ?: return
    var tool by remember { mutableIntStateOf(0) }
    var finger by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val latestPage by rememberUpdatedState(destination)
    val tools = listOf("黑笔" to brushes.first(), "红笔" to brushes.first().copy(color=0xffdf3946.toInt()),
        "蓝笔" to brushes[7], "荧光" to brushes[6], "橡皮" to brushes.last())
    key(page.id) {
        var view by remember { mutableStateOf<InkCanvasView?>(null) }
        val undo = remember { mutableStateListOf<List<InkStroke>>() }
        val redo = remember { mutableStateListOf<List<InkStroke>>() }
        fun latest() = repo.notebooks.firstOrNull { it.id == note.id }?.pages?.firstOrNull { it.id == page.id }
        fun write(strokes: List<InkStroke>, record: Boolean = true) {
            val before = latest() ?: return
            if (before.strokes == strokes) return
            if (record) {
                if(undo.size >= 80) undo.removeAt(0)
                undo.add(before.strokes)
                redo.clear()
            }
            repo.replacePage(note.id,before.copy(strokes=strokes),false)
        }
        fun turn(target: Int) {
            if(panel.capture != null) return
            val id = note.pages.getOrNull(target)?.id ?: return
            view?.flushInput()
            desk.follow = false
            desk.pageId = id
            repo.saveNotes(repo.notebooks.map { if(it.id == note.id) it.copy(lastViewedPageId=id) else it })
        }
        DisposableEffect(Unit) { onDispose { view?.flushInput() } }
        val layer = page.layers.lastOrNull { it.visible && !it.locked }
        val pending = page.layers.any { it.id.startsWith("rain-") } && page.images.none { it.layerId.startsWith("rain-") }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),verticalAlignment=Alignment.CenterVertically) {
            if(!note.infiniteCanvas) {
                Text("‹",Modifier.clickable { turn(index-1) }.padding(horizontal=11.dp,vertical=4.dp),
                    color=MaterialTheme.colorScheme.primary,fontSize=22.sp)
                Text("${index+1}/${note.pages.size}", fontSize=12.sp)
                Text("›",Modifier.clickable { turn(index+1) }.padding(horizontal=11.dp,vertical=4.dp),
                    color=MaterialTheme.colorScheme.primary,fontSize=22.sp)
            }
            if(rain.online) DeskAction(if(desk.follow)"跟随中" else "跟随",desk.follow) { desk.follow = !desk.follow }
            DeskAction(if(busy)"处理中" else "摘到主本", true) {
                val v = view ?: return@DeskAction
                if(busy || pending) return@DeskAction
                v.flushInput()
                val source = latest() ?: return@DeskAction
                val origin = v.pagePoint(0f,0f)
                val width = v.width
                val height = v.height
                val zoom = v.zoom
                val shape = v.pageShape
                busy=true
                scope.launch {
                    try {
                        val item = withContext(Dispatchers.IO) {
                            renderExcerpt(ctx.filesDir,destination,source,note.infiniteCanvas,shape,width,height,zoom,origin.x,origin.y)
                        }
                        if(latestPage == destination) {
                            insert(item)
                        } else {
                            File(item.path).delete()
                            Toast.makeText(ctx,"主本已翻页，请重新摘录",Toast.LENGTH_SHORT).show()
                        }
                    } catch(e: CancellationException) { throw e }
                    catch(_: Exception) { Toast.makeText(ctx,"摘录失败，请检查剩余空间",Toast.LENGTH_SHORT).show() }
                    finally { busy=false }
                }
            }
            Box {
                DeskAction("圈题") { if(!pending) menu=true }
                DropdownMenu(menu,{menu=false}) {
                    QuestionShape.entries.forEach { shape ->
                        DropdownMenuItem(text={ Text(shape.label) },onClick={
                            view?.flushInput()
                            menu=false
                            desk.captureSide=true
                            panel.capture=shape
                        })
                    }
                }
            }
            tools.forEachIndexed { i,pair -> DeskAction(pair.first,tool==i) { tool=i } }
            DeskAction("撤销",undo.isNotEmpty()) {
                view?.flushInput()
                if(undo.isNotEmpty()) { redo.add(latest()?.strokes.orEmpty()); write(undo.removeAt(undo.lastIndex),false) }
            }
            DeskAction("重做",redo.isNotEmpty()) {
                if(redo.isNotEmpty()) { undo.add(latest()?.strokes.orEmpty()); write(redo.removeAt(redo.lastIndex),false) }
            }
            DeskAction("复位") { view?.resetViewport() }
            DeskAction("手指写",finger) { finger=!finger }
        }
        Box(Modifier.fillMaxSize().clipToBounds()) {
            AndroidView(modifier=Modifier.fillMaxSize(), factory={ context ->
                InkCanvasView(context) { write(it) }.also { paper ->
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
                v.mode = CanvasMode.Write
                v.fingerDrawing = finger
                v.brush = tools[tool].second
                if (!v.hasPendingEdits) {
                    v.texts=page.texts; v.images=page.images; v.blocks=page.blocks; v.strokes=page.strokes
                }
            })
            if(layer == null || pending) Surface(Modifier.fillMaxSize().clickable { if(pending) rain.retry++ }) {
                Box(contentAlignment=Alignment.Center) {
                    Text(if(!pending)"没有可写图层" else rain.status.ifEmpty { "本页未缓存，请在雨课堂中打开" },fontSize=13.sp)
                }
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


