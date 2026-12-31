package com.allient.folio

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.AtomicFile
import android.webkit.*
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.*
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.util.UUID
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject

private const val origin="https://classroom.invalid"
private const val asset="classroom/index.html"
private const val marker=0x4D4F5731
private val learningIO=Dispatchers.IO.limitedParallelism(1)
internal val historyIO=Dispatchers.IO.limitedParallelism(1)

internal data class StudyInsert(val pageId:String,val text:String="",val path:String="",val replace:String="",val aspect:Float=.567f)
internal data class PendingPracticeInsert(
    val id: String,
    val topic: String,
    val item: PracticeItem,
    val targetNoteId: String = "",
    val targetPageId: String = "",
)
internal class StudyPanel(val home:Boolean=false, val studio:Boolean=home){
    val full get() = home || studio
    val desk = StudyDesk()
    var scan by mutableStateOf<ScanPreview?>(null)
    var applyCovers: ((StudyCrop,JSONArray,Boolean) -> String)? = null
    var practiceRequest by mutableStateOf<PendingPracticeInsert?>(null)
    var pendingPracticeOutcome by mutableStateOf<PracticeOutcome?>(null)
    var coachRefreshTick by mutableIntStateOf(0)
    fun scanPage(view: InkCanvasView?) {
        view?.flushInput()
        desk.captureSide=desk.target!=null
        capture=QuestionShape.Scan
    }
    var capture by mutableStateOf<QuestionShape?>(null)
    fun maxSplit(available:Dp)=(available-170.dp).coerceAtLeast(available*.6f)
    fun splitWidth(available:Dp)=width.coerceIn(minOf(260.dp,maxSplit(available)),maxSplit(available))
    var mode by mutableIntStateOf(0)
    var width by mutableStateOf(390.dp)
    var height by mutableStateOf(550.dp)
    var x by mutableStateOf(16.dp)
    var y by mutableStateOf(32.dp)
    var pending by mutableStateOf<JSONObject?>(null)
    var minimized by mutableStateOf(false)
    fun show(data:JSONObject?=null){
        minimized=false
        pending=data
        if(mode==0)mode=if(home)1 else 2
    }
}

internal fun Bitmap.forChat(quality: Int = 88):String{
    val out=ByteArrayOutputStream()
    try{check(compress(Bitmap.CompressFormat.JPEG,quality.coerceIn(70,100),out))}finally{recycle()}
    return "data:image/jpeg;base64,"+out.toByteArray().b64()
}

/** Slide a lightweight guide during a drag. Remeasure ink and WebView once at release. */
@Composable
internal fun SplitGrip(panel:StudyPanel,width:Dp,available:Dp,modifier:Modifier){
    val left = panel.desk.left
    val sign = if(left) -1f else 1f
    val density=LocalDensity.current
    var delta by remember(width,available){mutableFloatStateOf(0f)}
    var dragging by remember(width,available){mutableStateOf(false)}
    val limit=panel.maxSplit(available)
    val minimum=minOf(limit,260.dp)
    val color=MaterialTheme.colorScheme.primary
    Box(modifier.offset(x=if(left) width-30.dp else 30.dp-width).width(40.dp).fillMaxHeight()
        .pointerInput(width,available,left){
            detectDragGestures(
                onDragStart={dragging=true;delta=0f},
                onDragCancel={dragging=false;delta=0f},
                onDragEnd={
                    panel.width=(width-with(density){delta.toDp()}).coerceIn(minimum,limit)
                    delta=0f;dragging=false
                }
            ){change,amount->
                change.consume()
                delta=(delta+amount.x*sign).coerceIn((width-limit).toPx(),(width-minimum).toPx())
            }
        },contentAlignment=Alignment.Center){
        Box(Modifier.graphicsLayer{translationX=delta*sign}.fillMaxHeight().width(20.dp),
            contentAlignment=Alignment.Center){
            Box(Modifier.fillMaxHeight().width(if(dragging)3.dp else 1.dp).background(color.copy(alpha=if(dragging) .9f else .24f)))
            Box(Modifier.size(if(dragging)9.dp else 6.dp,68.dp).background(color,RoundedCornerShape(6.dp)))
        }
    }
}

private fun readInput(ctx:Context,uri:Uri):JSONObject{
    val cr=ctx.contentResolver
    if(cr.getType(uri)?.startsWith("image/")==true){
        val opt=BitmapFactory.Options().apply{inJustDecodeBounds=true}
        cr.openInputStream(uri)!!.use{BitmapFactory.decodeStream(it,null,opt)}
        require(opt.outWidth>0&&opt.outHeight>0)
        while(maxOf(opt.outWidth,opt.outHeight)/opt.inSampleSize.coerceAtLeast(1)>1600)opt.inSampleSize=opt.inSampleSize.coerceAtLeast(1)*2
        opt.inJustDecodeBounds=false
        val bitmap=cr.openInputStream(uri)!!.use{BitmapFactory.decodeStream(it,null,opt)}!!
        return jo("type" to "file","image" to bitmap.forChat())
    }
    val text=cr.openInputStream(uri)!!.bufferedReader().use { reader->
        val arr=CharArray(16001);var n=0
        while(n<arr.size){val count=reader.read(arr,n,arr.size-n);if(count<=0)break;n+=count}
        require(n<=16000);String(arr,0,n)
    }
    return jo("type" to "file","text" to text)
}


private fun JSONObject.preview()=getString("png").substringAfter(',').bytes64().also{
    require(it.size<4_000_000&&it.size>32&&it[0]==(-119).toByte())
}
private fun storeWidget(ctx:Context,d:JSONObject):String{
    val state=d.getJSONObject("w").toString().toByteArray()
    require(state.size<=160000)
    val dir=File(ctx.filesDir,"media").apply{mkdirs()}
    val dest=File(dir,"lesson-"+UUID.randomUUID()+".png")
    java.io.DataOutputStream(dest.outputStream().buffered()).use {
        it.write(d.preview());it.write(state);it.writeInt(state.size);it.writeInt(marker)
    }
    return dest.absolutePath
}
private fun openWidget(ctx:Context,img:InkImage):JSONObject{
    val file=File(img.path).canonicalFile
    require(file.parentFile==File(ctx.filesDir,"media").canonicalFile)
    return RandomAccessFile(file,"r").use{
        it.seek(it.length()-8);val size=it.readInt()
        require(size in 1..160000&&it.readInt()==marker)
        it.seek(it.length()-8-size)
        val b=ByteArray(size);it.readFully(b)
        jo("type" to "open","id" to img.id,"w" to JSONObject(String(b,Charsets.UTF_8)))
    }
}

@Composable
internal fun StudyControls(panel:StudyPanel,page:NotebookPage,selected:String?,view:InkCanvasView?,
                           coachOpen:Boolean=false,onToggleCoach:(()->Unit)?=null){
    val scope=rememberCoroutineScope()
    val ctx=LocalContext.current
    var menu by remember {mutableStateOf(false)}
    val img=page.images.firstOrNull{it.id==selected&&File(it.path).name.startsWith("lesson-")}
    val split=panel.mode==2&&!panel.minimized
    Surface(shape=RoundedCornerShape(14.dp),color=FolioColors.Surface,
        border=androidx.compose.foundation.BorderStroke(1.dp,ChromeLine),shadowElevation=2.dp) {
      Row(Modifier.animateContentSize(tween(180)).padding(horizontal=3.dp),verticalAlignment=Alignment.CenterVertically) {
        @Composable fun item(icon: InkIcon, label:String, tag:String="", click:()->Unit) {
            Column(Modifier.widthIn(min=46.dp).heightIn(min=48.dp)
                .let { if (tag.isNotEmpty()) it.testTag(tag) else it }
                .clickable(onClick=click).padding(horizontal=4.dp),
                horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center) {
                InkSymbol(icon,Modifier.size(17.dp),ChromeInk)
                Text(label,color=ChromeInk,fontSize=11.sp,lineHeight=15.sp,maxLines=1)
            }
        }
        item(InkIcon.SplitCurrent,if(panel.desk.id==null)"双开" else "换本"){panel.desk.picker=true}
        Box {
            item(InkIcon.RectangleSelect,"圈题"){menu=true}
            DropdownMenu(menu,{menu=false}) {
                QuestionShape.entries.filter { it!=QuestionShape.Scan }.forEach { shape->
                    DropdownMenuItem(text={Text(shape.label)},onClick={
                        menu=false
                        view?.flushInput()
                        panel.desk.captureSide=panel.desk.target!=null
                        panel.capture=shape
                    })
                }
            }
        }
        item(InkIcon.Study,"扫屏背诵"){panel.scanPage(view)}
        if (onToggleCoach != null) {
            item(InkIcon.SplitHandwriting, if (coachOpen) "伴学中" else "伴学", "study-coach-toggle") { onToggleCoach() }
        }
        if(!split||img!=null)item(InkIcon.Cards,if(panel.minimized)"展开 AI" else if(img!=null)"打开组件" else "AI"){
            if(img==null||panel.minimized)panel.show()
            else scope.launch {
                try { panel.show(withContext(Dispatchers.IO){openWidget(ctx,img)}) }
                catch(e:CancellationException){throw e}
                catch(_:Exception){Toast.makeText(ctx,"无法读取组件",Toast.LENGTH_SHORT).show()}
            }
        }
      }
    }
}

@Composable
internal fun StudyRoom(panel:StudyPanel,pageId:String="",insert:(StudyInsert)->Unit={},
                       repo: NotebookViewModel, onOpenCard: (String) -> Unit = {},
                       onPracticeInNote: (PendingPracticeInsert) -> Unit = {},
                       jump: (Notebook, String) -> Unit){
    val ctx=LocalContext.current
    val scope=rememberCoroutineScope()
    val vault=remember { InkVault(ctx.applicationContext) }
    var cfg by remember{mutableStateOf(profileFor("DeepSeek"))}
    var configure by remember{mutableStateOf(false)}
    var notePicker by remember{mutableStateOf(false)}
    var provider by remember{mutableStateOf<TeachingProvider?>(null)}
    var web by remember{mutableStateOf<WebView?>(null)}
    var ready by remember{mutableStateOf(false)}
    val latest by rememberUpdatedState(insert)
    val latestPractice by rememberUpdatedState(onPracticeInNote)
    val history=remember{AtomicFile(File(ctx.filesDir,"study-chats-v1.json"))}
    val pictures=remember{QuestionPictures(File(ctx.noBackupFilesDir,"question-pictures"))}
    val studyCoach = remember { LocalStudyCoach(InkCoachHooks.coachTransport(ctx.applicationContext)) }
    var coachGenJob by remember { mutableStateOf<Job?>(null) }
    fun send(data:JSONObject){
        web?.evaluateJavascript("window.receive("+data.toString()+")",null)
    }
    val speaker = remember { StudySpeaker(ctx.applicationContext) { ticket, message ->
        send(jo("type" to "speechEnd", "ticket" to ticket, "error" to message))
    } }
    fun silence() {
        speaker.stop()
        if (ready) send(jo("type" to "silence"))
    }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val listener = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_STOP) silence()
        }
        lifecycle.addObserver(listener)
        onDispose { lifecycle.removeObserver(listener) }
    }
    fun error(msg:String)=send(jo("type" to "notice","text" to msg))
    fun pageOrigin(pid:String):JSONObject? {
        if (pid.isEmpty()) return null
        val book = repo.notebooks.firstOrNull { it.deletedAt == 0L && it.pages.any { p -> p.id == pid } } ?: return null
        val idx = book.pages.indexOfFirst { it.id == pid }
        return jo("noteId" to book.id, "noteName" to book.title.ifBlank { "未命名笔记" }.take(60), "pageId" to pid, "pageIndex" to idx)
    }
    fun io(job:()->JSONObject){
        scope.launch{
            try{send(withContext(Dispatchers.IO){job()})}
            catch(e:CancellationException){throw e}
            catch(_:Exception){error("操作失败，请检查文件类型和大小")}
        }
    }
    var export by remember{mutableStateOf<JSONObject?>(null)}
    val save=rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()){result->
        val uri=result.data?.data;val item=export;export=null
        if(uri!=null&&item!=null)io{
            val out=ctx.contentResolver.openOutputStream(uri)!!
            out.use {
                if(item.optString("type")=="html"){
                    val html=ctx.assets.open(asset).bufferedReader().use{it.readText()}
                    val encoded=item.getJSONObject("w").toString().toByteArray().b64()
                    it.write(html.replaceFirst("</head>","<meta name=widget content=\"$encoded\"></head>").toByteArray())
                }else it.write(item.preview())
            }
            jo("type" to "notice","text" to "已导出")
        }
    }
    val pick=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null)io{readInput(ctx,uri)}
    }
    val library=remember { LearningStore(ctx.applicationContext) }
    var importing by remember { mutableStateOf<Job?>(null) }
    fun readAllMemories(): List<ReviewMemory> = buildList {
        var offset = 0
        while (offset < 500) {
            val batch = library.memories(100, offset)
            addAll(batch)
            if (batch.size < 100) break
            offset += 100
        }
    }
    suspend fun buildCoachState(selectedIds: Set<String>?): JSONObject {
        val all = readAllMemories()
        val deckCards = library.handle(jo("type" to "deck")).getJSONArray("cards")
        val titleMap = mutableMapOf<String, Pair<String, Int>>()
        for (i in 0 until deckCards.length()) {
            val c = deckCards.getJSONObject(i)
            titleMap[c.getString("id")] = c.optString("title") to c.optInt("days", 0)
        }
        val today = studyToday()
        val selected = if (selectedIds == null) all else all.filter { it.cardId in selectedIds }
        val points = studyCoach.analyze(selected)
        val plan = studyCoach.plan(points, today, 7)
        val cardsJson = JSONArray()
        for (m in all) {
            val (title, days) = titleMap[m.cardId] ?: (m.problemType.ifBlank { "错题" } to 0)
            cardsJson.put(jo(
                "cardId" to m.cardId,
                "title" to title,
                "problemType" to m.problemType,
                "topics" to JSONArray(m.topics),
                "mistakeTags" to JSONArray(m.mistakeTags),
                "days" to days,
                "due" to SpacedRepetition.isDue(m.progress, today),
                "reps" to (m.progress?.reps ?: 0),
                "lapses" to (m.progress?.lapses ?: 0),
                "selected" to (selectedIds == null || m.cardId in selectedIds),
            ))
        }
        val pointsJson = JSONArray()
        for (p in points) {
            pointsJson.put(jo(
                "topic" to p.topic,
                "reason" to p.reason,
                "weight" to p.weight,
                "evidenceCardIds" to JSONArray(p.evidenceCardIds),
                "problemTypes" to JSONArray(p.problemTypes),
                "mistakes" to JSONArray(p.mistakes),
            ))
        }
        val planJson = JSONArray()
        for (g in plan) {
            planJson.put(jo(
                "day" to g.day,
                "offset" to (g.day - today),
                "topic" to g.point.topic,
                "count" to g.count,
            ))
        }
        val practicesJson = JSONArray()
        for (rec in CoachPracticeShelf.list()) {
            practicesJson.put(jo(
                "id" to rec.id,
                "topic" to rec.topic,
                "question" to rec.item.question,
                "hint" to rec.item.hint,
                "explanation" to rec.item.explanation,
                "status" to rec.status,
                "noteSummary" to rec.summary,
                "archivedCardId" to rec.archivedCardId,
            ))
        }
        return jo(
            "type" to "coachState",
            "cards" to cardsJson,
            "points" to pointsJson,
            "plan" to planJson,
            "practices" to practicesJson,
            "today" to today,
            "modelReady" to cfg.publicProfile().optBoolean("ready"),
        )
    }
    fun failure(e:Exception) = when (e) {
        is CourseImportError -> e.hint
        is java.nio.charset.CharacterCodingException -> "无法解码，请将文本另存为 UTF-8 后重试"
        is android.database.sqlite.SQLiteFullException -> "本机存储空间不足，请清理后再试"
        is android.database.sqlite.SQLiteException -> "本机资料库写入失败，请检查存储空间后重试"
        is SecurityException -> "无法读取文件，请重新选择本机文件并允许访问"
        is java.io.FileNotFoundException -> "文件已移动或无法读取，请先保存到本机"
        is java.io.IOException -> "文件读取失败，请检查文件是否损坏或加密"
        else -> "未能解析资料，请检查文件格式并重试"
    }
    fun startImport(work: suspend ((String)->Unit) -> JSONObject) {
        if(importing != null) return
        val job = scope.launch(start=CoroutineStart.LAZY) {
            val active = coroutineContext.job
            try {
                send(withContext(learningIO) {
                    work { text ->
                        active.ensureActive()
                        scope.launch {
                            if (active.isActive) send(jo("type" to "importProgress","text" to text))
                        }
                    }
                })
            } catch(e:CancellationException) { throw e }
            catch(e:Exception) { send(jo("type" to "libraryError","text" to failure(e))) }
            finally { if (importing===active) importing=null }
        }
        importing=job
        job.start()
    }
    val documents=rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        startImport { progress ->
            val added = JSONArray()
            val failed = mutableListOf<String>()
            val files = uris.take(12)
            for ((index,uri) in files.withIndex()) {
                val prefix = "第 ${index+1} / ${files.size} 份"
                progress("$prefix · 正在读取文件")
                try {
                    added.put(library.importUri(uri) { progress("$prefix · $it") })
                } catch(e:CancellationException) { throw e }
                catch(e:Exception) { failed += "$prefix · ${failure(e)}" }
            }
            if (uris.size>12) failed += "一次最多导入 12 份，请再次选择其余资料"
            val headline = if (uris.isEmpty()) "已取消选择文件" else "已导入 ${added.length()} 份"
            library.sources((listOf(headline)+failed).joinToString("\n")).put("selectedIds",added)
        }
    }
    fun stop(){
        val current=provider;provider=null
        if(current!=null)java.util.concurrent.ForkJoinPool.commonPool().execute{current.stop()}
    }
    fun handle(d:JSONObject){
        when(val type=d.optString("type")){
            "ready"->scope.launch{
                try{
                    val sessions=withContext(historyIO){
                        val source=vault.read("current").optString("source","DeepSeek")
                        val stored=vault.read("profile-$source")
                        val list=try{JSONArray(String(history.readFully(),Charsets.UTF_8))}catch(_:java.io.FileNotFoundException){JSONArray()}
                        (if(stored.has("source"))stored else profileFor(source)) to list
                    }
                    cfg=sessions.first
                    val initPacket = jo("type" to "init","profile" to cfg.publicProfile(),"sessions" to sessions.second,"page" to pageId,"full" to panel.full,"home" to panel.home)
                    pageOrigin(pageId)?.let { initPacket.put("origin", it) }
                    send(initPacket)
                    ready=true
                }catch(e:CancellationException){throw e}
                catch(_:Exception){error("历史或凭据不可读，已停止加载")}
            }
            "settings"->configure=true
            "attach"->pick.launch(arrayOf("image/*","text/*","application/json"))
            "documents"->try { documents.launch(arrayOf("*/*")) }
                catch (_:android.content.ActivityNotFoundException) {
                    send(jo("type" to "libraryError","text" to "找不到系统文件选择器，请启用系统文件应用"))
                }
            "cancelImport"->{
                importing?.cancel()
                scope.launch { send(withContext(learningIO) { library.sources("已停止，完成导入的资料仍保留在库中") }) }
            }
            "speak" -> if (!panel.minimized && lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) {
                speaker.play(d.getString("ticket"), d.getString("line"), d.optBoolean("tutor"), d.optDouble("speed"))
            } else silence()
            "silence" -> speaker.stop()
            "listNotes" -> {
                val books = JSONArray()
                repo.notebooks.filter { it.deletedAt == 0L }.forEach {
                    books.put(jo("id" to it.id, "name" to it.title, "pages" to it.pages.size))
                }
                send(jo("type" to "notes", "books" to books))
            }
            "syncNote" -> {
                val note = repo.notebooks.find { it.deletedAt == 0L && it.id == d.optString("id") }
                startImport { progress ->
                    if (note == null) throw CourseImportError("原笔记已删除或不能访问")
                    val extracted = CourseOcr(ctx.applicationContext).use { it.readNotebook(note,progress) }
                    progress("正在建立笔记索引")
                    val id = library.importNotebook(note,extracted)
                    val result = library.sources(selectedDocId=if (d.optBoolean("select")) id else "")
                    val pages = result.getJSONArray("docs").items().first { it.getString("id")==id }.getInt("pages")
                    result.put("message",if(pages==0) "已同步，当前没有可检索文字。可补充文字框或大纲后再次同步。"
                        else "笔记已同步，${note.pages.size} 页中有 $pages 页可检索")
                }
            }
            "captureCheck" -> if (!panel.home) {
                if (panel.mode == 1) panel.mode = 2
                panel.desk.captureSide = panel.desk.target != null
                panel.capture = QuestionShape.Rect
            }
            "openNote" -> {
                val targetId = d.optString("id")
                val targetPage = d.optString("pageId")
                val cardId = d.optString("cardId")
                if (cardId.isNotEmpty()) onOpenCard(cardId)
                when {
                    targetId == "draft" -> {
                        val book = Notebook(title = "AI 草稿 " + (repo.notebooks.count { it.infiniteCanvas } + 1),
                            infiniteCanvas = true, pages = listOf(NotebookPage(template = InfinitePaper("blank").template)))
                        repo.saveNotes(listOf(book) + repo.notebooks)
                        jump(book, book.pages.first().id)
                    }
                    targetId.isNotEmpty() -> {
                        val book = repo.notebooks.find { it.deletedAt == 0L && it.id == targetId }
                        if (book == null) error("原笔记已删除或无法访问")
                        else if (targetPage.isNotEmpty()) {
                            if (book.pages.any { it.id == targetPage }) jump(book, targetPage)
                            else error("原笔记页已不存在")
                        } else jump(book, book.lastViewedPageId ?: book.pages.firstOrNull()?.id.orEmpty())
                    }
                    else -> notePicker = true
                }
            }
            "jumpPassage" -> scope.launch {
                val result = try { withContext(learningIO) { library.handle(d) } }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { error("无法定位引用"); return@launch }
                val row = result.optJSONArray("rows")?.optJSONObject(0)
                val book = repo.notebooks.find { it.deletedAt == 0L && it.id == row?.optString("noteId") }
                val target = row?.optString("pageId").orEmpty()
                if (book != null && book.pages.any { it.id == target }) jump(book, target)
                else error("原页不存在，请先同步笔记")
            }
            "saveSpace","dropSpace","readPassage","restorePassages",
            "sources","forget","retrieve","collect","deck","readCard","dropCard","grade"->scope.launch {
                try { send(withContext(learningIO){library.handle(d)}) }
                catch(e:CancellationException){throw e}
                catch(e:Exception){
                    val hint = when(type) {
                        "collect" -> "错题卡保存失败，请检查题干或缩小题图"
                        "retrieve" -> "检索失败，请重新选择资料或尝试更短的关键词"
                        "saveSpace" -> "保存失败，请检查空间名称和资料选择"
                        else -> if(e is android.database.sqlite.SQLiteException) failure(e) else "本机资料操作失败，请重新打开资料库"
                    }
                    send(jo("type" to "libraryError","text" to hint))
                }
            }
            "coachLoad","coachAnalyze" -> scope.launch {
                try {
                    val idsArr = d.optJSONArray("cardIds")
                    val selectedIds = idsArr?.let { a -> (0 until a.length()).map { a.getString(it) }.toSet() }
                    send(withContext(learningIO) { buildCoachState(selectedIds) })
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) {
                    send(jo("type" to "coachError", "code" to "STORAGE", "text" to "读取薄弱点记忆失败，请重试"))
                }
            }
            "coachCancel" -> {
                coachGenJob?.cancel()
                coachGenJob = null
                send(jo("type" to "coachError", "code" to "CANCELLED", "text" to "已取消生成变式练习"))
            }
            "coachGenerate" -> {
                val topic = d.optString("topic").trim()
                val count = d.optInt("count", 2).coerceIn(1, 5)
                val idsArr = d.optJSONArray("cardIds")
                val selectedIds = idsArr?.let { a -> (0 until a.length()).map { a.getString(it) }.toSet() }
                coachGenJob?.cancel()
                val job = scope.launch {
                    val activeJob = coroutineContext.job
                    try {
                        val point = withContext(learningIO) {
                            val all = readAllMemories()
                            val chosen = if (selectedIds == null) all else all.filter { it.cardId in selectedIds }
                            studyCoach.analyze(chosen).firstOrNull { it.topic == topic }
                        }
                        if (point == null) {
                            send(jo("type" to "coachError", "code" to "EMPTY", "text" to "所选错题卡中未找到该薄弱点，请刷新后重试"))
                            return@launch
                        }
                        val generated = withContext(Dispatchers.IO) {
                            studyCoach.generate(PracticeGoal(point, studyToday(), count))
                        }
                        if (coachGenJob !== activeJob) return@launch
                        val created = CoachPracticeShelf.putAll(point.topic, generated)
                        val itemsJson = JSONArray()
                        for (rec in created) {
                            itemsJson.put(jo(
                                "id" to rec.id,
                                "topic" to rec.topic,
                                "question" to rec.item.question,
                                "hint" to rec.item.hint,
                                "explanation" to rec.item.explanation,
                                "status" to rec.status,
                                "noteSummary" to rec.summary,
                                "archivedCardId" to rec.archivedCardId,
                            ))
                        }
                        send(jo("type" to "coachPractice", "topic" to point.topic, "items" to itemsJson))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: CoachFailure) {
                        if (coachGenJob === activeJob) {
                            val msg = when (e.error) {
                                InkError.UNCONFIGURED -> "模型未配置，请先在模型设置完成配置"
                                InkError.BUSY -> "上一轮练习正在生成中，请稍候"
                                InkError.TIMEOUT -> "变式练习生成超时，请重试"
                                InkError.INVALID_RESPONSE -> "模型返回的练习格式不规范，请重试"
                                else -> "网络连接失败，请检查网络后重试"
                            }
                            send(jo("type" to "coachError", "code" to e.error.name, "text" to msg))
                        }
                    } catch (_: Exception) {
                        if (coachGenJob === activeJob) {
                            send(jo("type" to "coachError", "code" to "TRANSPORT", "text" to "变式练习生成失败，请重试"))
                        }
                    } finally {
                        if (coachGenJob === activeJob) coachGenJob = null
                    }
                }
                coachGenJob = job
            }
            "practiceInNote" -> {
                val pid = d.optString("id")
                val rec = CoachPracticeShelf.get(pid)
                if (rec == null) {
                    error("该变式练习已失效，请重新生成")
                } else {
                    latestPractice(PendingPracticeInsert(
                        id = rec.id,
                        topic = rec.topic,
                        item = rec.item,
                        targetNoteId = d.optString("noteId"),
                        targetPageId = d.optString("pageId"),
                    ))
                }
            }
            "stop"->stop()
            "readPicture"->scope.launch {
                val id=d.optString("id")
                val src=withContext(historyIO) {
                    try { pictures.read(id) } catch(_:Exception) { null }
                }
                send(jo("type" to "picture","id" to id,"src" to src.orEmpty()))
            }
            "save"->scope.launch(historyIO){
                try{
                    val sessions=d.getJSONArray("sessions")
                    val ids=pictures.referenced(sessions)
                    val picture=d.optJSONObject("picture")
                    val failed=picture!=null && runCatching { pictures.put(picture,ids) }.isFailure
                    val out=history.startWrite()
                    try{out.write(sessions.toString().toByteArray());history.finishWrite(out)}
                    catch(e:Exception){history.failWrite(out);throw e}
                    pictures.retain(ids)
                    if(failed) withContext(Dispatchers.Main){error("题图未能存入本机，请在关闭课堂前收进错题卡")}
                }catch(e:CancellationException){throw e}
                catch(_:Exception){withContext(Dispatchers.Main){error("本机存储失败")}}
            }
            "ask"->{
                stop()
                val remote=RemoteTeacher(cfg,vault);provider=remote
                val req=d.getString("request")
                scope.launch(Dispatchers.IO){
                    val buffer=StringBuilder()
                    var tick=0L
                    fun flush(){
                        if(buffer.isEmpty())return
                        val data=jo("type" to "delta","request" to req,"text" to buffer.toString())
                        buffer.clear();tick=android.os.SystemClock.elapsedRealtime()
                        scope.launch(Dispatchers.Main){send(data)}
                    }
                    var failure=""
                    try{
                        remote.stream(d){buffer.append(it);if(android.os.SystemClock.elapsedRealtime()-tick>55)flush()}
                    }catch(e:CancellationException){throw e}
                    catch(e:Exception){failure=(e as? ModelFailure)?.reason?:"请求失败，请检查网络、授权和模型能力"}
                    flush()
                    withContext(Dispatchers.Main){
                        if(provider===remote){provider=null;send(jo("type" to "end","request" to req,"error" to failure))}
                    }
                }
            }
            "copy"->ctx.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("墨学",d.optString("text").take(120000)))
            "text"->latest(StudyInsert(pageId,text=d.optString("text")))
            "insert"->scope.launch{
                try{
                    val addition=withContext(Dispatchers.IO){
                        val path=storeWidget(ctx,d)
                        val bounds=BitmapFactory.Options().apply{inJustDecodeBounds=true}
                        BitmapFactory.decodeFile(path,bounds)
                        StudyInsert(pageId,path=path,replace=d.optString("replace"),aspect=(bounds.outHeight.toFloat()/bounds.outWidth.coerceAtLeast(1)).coerceIn(.05f,2f))
                    }
                    latest(addition)
                    error("已写入笔记，选中图片可重新打开")
                }catch(e:CancellationException){throw e}
                catch(_:Exception){error("插入失败")}
            }
            "png","html"->{
                export=d
                save.launch(android.content.Intent(android.content.Intent.ACTION_CREATE_DOCUMENT).apply{
                    addCategory(android.content.Intent.CATEGORY_OPENABLE)
                    setType(if(type=="html")"text/html" else "image/png")
                    putExtra(android.content.Intent.EXTRA_TITLE,"墨学组件.$type")
                })
            }
        }
    }
    val handler by rememberUpdatedState<(JSONObject)->Unit>{handle(it)}
    LaunchedEffect(ready,pageId){
        if(ready && pageId.isNotEmpty()){
            val pkt = jo("type" to "page","page" to pageId)
            pageOrigin(pageId)?.let { pkt.put("origin", it) }
            send(pkt)
        }
    }
    LaunchedEffect(ready,panel.pending){
        if(ready)panel.pending?.let{send(it);panel.pending=null}
    }
    LaunchedEffect(ready, panel.pendingPracticeOutcome) {
        if (ready) {
            panel.pendingPracticeOutcome?.let { out ->
                send(jo(
                    "type" to "practiceOutcome",
                    "id" to out.id,
                    "status" to out.status,
                    "summary" to out.summary,
                    "archivedCardId" to out.archivedCardId,
                ))
                panel.pendingPracticeOutcome = null
            }
        }
    }
    LaunchedEffect(ready, panel.coachRefreshTick) {
        if (ready && panel.coachRefreshTick > 0) {
            try {
                val deck = withContext(learningIO) { library.handle(jo("type" to "deck")) }
                val coach = withContext(learningIO) { buildCoachState(null) }
                send(deck)
                send(coach)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { /* Ignore background refresh failure */ }
        }
    }
    DisposableEffect(Unit){onDispose{coachGenJob?.cancel();speaker.close();stop();CoroutineScope(learningIO).launch { library.close() };web?.stopLoading();web?.destroy()}}
    if(configure)TeacherSettings(vault,cfg,{configure=false}){cfg=it;configure=false;send(jo("type" to "profile","profile" to it.publicProfile()))}
    if(notePicker) AlertDialog(
        onDismissRequest={ notePicker=false },
        containerColor=FolioColors.Surface,
        titleContentColor=FolioColors.Ink,
        textContentColor=FolioColors.Ink,
        title={ Text("在原版编辑器中打开笔记", fontSize=16.sp, fontWeight=androidx.compose.ui.text.font.FontWeight.SemiBold) },
        confirmButton={ TextButton({ notePicker=false }) { Text("取消", color=FolioColors.Muted) } },
        text={
            Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Text("将保留右侧 AI 课堂分屏，可直接用原软件全套笔具手写。", fontSize=12.sp, color=FolioColors.Muted)
                Button({
                    notePicker=false
                    val book = Notebook(title = "AI 草稿 " + (repo.notebooks.count { it.infiniteCanvas } + 1),
                        infiniteCanvas = true, pages = listOf(NotebookPage(template = InfinitePaper("blank").template)))
                    repo.saveNotes(listOf(book) + repo.notebooks)
                    jump(book, book.pages.first().id)
                }, Modifier.fillMaxWidth(), colors=ButtonDefaults.buttonColors(containerColor=FolioColors.Ink, contentColor=FolioColors.Surface)) {
                    Text("＋ 新建无限草稿白板")
                }
                val live = repo.notebooks.filter { it.deletedAt == 0L }.sortedByDescending { it.updatedAt }
                if (live.isNotEmpty()) {
                    Text("选择已有笔记", fontSize=12.sp, color=FolioColors.Muted, modifier=Modifier.padding(top=4.dp))
                    androidx.compose.foundation.lazy.LazyColumn(Modifier.heightIn(max=240.dp)) {
                        items(live.size) { idx ->
                            val item = live[idx]
                            Row(Modifier.fillMaxWidth().clickable {
                                notePicker=false
                                jump(item, item.lastViewedPageId ?: item.pages.firstOrNull()?.id.orEmpty())
                            }.padding(vertical=10.dp), verticalAlignment=Alignment.CenterVertically) {
                                Text(item.title.ifBlank { "未命名笔记" }, Modifier.weight(1f), maxLines=1, overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis, color=FolioColors.Ink)
                                Text(if (item.infiniteCanvas) "白板" else "${item.pages.size} 页", fontSize=12.sp, color=FolioColors.Muted)
                            }
                        }
                    }
                }
            }
        }
    )
    BackHandler(panel.mode!=0&&!panel.minimized){
        if(panel.home)panel.mode=0 else panel.minimized=true
    }
    LaunchedEffect(panel.minimized){
        if(panel.minimized){silence();web?.clearFocus();web?.onPause()}else web?.onResume()
    }
    BoxWithConstraints(Modifier.fillMaxSize().imePadding()){
        val density=LocalDensity.current
        val maxW=maxWidth;val maxH=maxHeight
        val floating=panel.mode==3
        val w=if(floating)panel.width.coerceIn(minOf(290.dp,maxW),maxW) else maxW
        val h=if(floating)panel.height.coerceIn(minOf(maxH,260.dp),maxH) else maxH
        val pos=if(floating)Modifier.offset(panel.x.coerceIn(0.dp,maxW-w),panel.y.coerceIn(0.dp,maxH-h)) else Modifier.align(Alignment.TopEnd)
        fun resize(m:Modifier)=m.pointerInput(floating,maxW,maxH){
            detectDragGestures { c,delta->
                c.consume()
                with(density){
                    panel.width=(panel.width+(if(floating)delta.x else -delta.x).toDp()).coerceIn(minOf(290.dp,maxW),maxW)
                    if(floating)panel.height=(panel.height+delta.y.toDp()).coerceIn(minOf(260.dp,maxH),maxH)
                }
            }
        }
        Surface(if(panel.minimized)Modifier.size(0.dp) else pos.width(w).height(h),shape=RoundedCornerShape(if(floating)16.dp else 0.dp),color=FolioColors.Surface,shadowElevation=if(panel.minimized)0.dp else 10.dp){
            Row{
                Column(Modifier.weight(1f)){
                    Row(verticalAlignment=Alignment.CenterVertically,modifier=Modifier.fillMaxWidth().background(FolioColors.Surface).padding(horizontal=6.dp,vertical=2.dp)){
                        Text(if(panel.home)"AI 课堂" else if(panel.studio)"⠿  AI 课堂" else "⠿  AI 助教",Modifier.weight(1f).pointerInput(floating,w,h,maxW,maxH){
                            if(floating)detectDragGestures{c,d->c.consume();with(density){
                                panel.x=(panel.x+d.x.toDp()).coerceIn(0.dp,maxW-w)
                                panel.y=(panel.y+d.y.toDp()).coerceIn(0.dp,maxH-h)
                            }}
                        }.padding(horizontal=8.dp,vertical=6.dp),fontSize=13.sp,color=FolioColors.Ink,maxLines=1)
                        if(panel.home) TextButton({ notePicker=true }, contentPadding=PaddingValues(horizontal=10.dp,vertical=2.dp)) {
                            Text("✎ 开笔记手写", fontSize=12.sp, color=FolioColors.Ink)
                        }
                        if(panel.mode==2 && panel.desk.id==null) Text(if(panel.desk.left)"靠右" else "靠左",
                            Modifier.clickable { panel.desk.left=!panel.desk.left }.padding(6.dp), fontSize=12.sp, color=FolioColors.Muted)
                        listOf("全屏","分屏","浮窗","收起").forEachIndexed{i,title->
                            if(i+1!=panel.mode&&(!panel.home||i==3))TextButton({
                                if(i==3&&!panel.home)panel.minimized=true else panel.mode=(i+1)%4
                            },contentPadding=PaddingValues(horizontal=6.dp,vertical=2.dp)){Text(if(panel.home&&i==3)"返回" else title,fontSize=12.sp,color=FolioColors.Muted)}
                        }
                        if(floating)Text("◢",resize(Modifier.padding(10.dp)),color=FolioColors.Muted)
                    }
                    HorizontalDivider(color=ChromeLine)
                    AndroidView(modifier=Modifier.fillMaxWidth().weight(1f),factory={context->
                        WebView(context).apply{
                            web=this
                            this.settings.apply{
                                javaScriptEnabled=true;allowContentAccess=false;allowFileAccess=false
                                blockNetworkLoads=true;domStorageEnabled=false
                                mixedContentMode=WebSettings.MIXED_CONTENT_NEVER_ALLOW
                            }
                            webViewClient=object:WebViewClient(){
                                override fun shouldOverrideUrlLoading(view:WebView,r:WebResourceRequest)=true
                                override fun shouldInterceptRequest(view:WebView,r:WebResourceRequest):WebResourceResponse{
                                    return if(r.isForMainFrame&&r.url.toString()=="$origin/index.html")
                                        WebResourceResponse("text/html","UTF-8",context.assets.open(asset))
                                    else WebResourceResponse("text/plain","UTF-8",ByteArrayInputStream(byteArrayOf()))
                                }
                            }
                            if(WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)){
                                WebViewCompat.addWebMessageListener(this,"InkHost",setOf(origin)){_,msg,_,main,_->
                                    if(main)msg.data?.let { s->
                                        if(s.length>12_000_000){error("会话过长，请删除旧对话或缩小附件");return@let}
                                        scope.launch {
                                            try{handler(withContext(historyIO){JSONObject(s)})}
                                            catch(e:CancellationException){throw e}
                                            catch(_:Exception){error("无效请求")}
                                        }
                                    }
                                }
                                loadUrl("$origin/index.html")
                            }else Toast.makeText(context,"请更新 Android System WebView",Toast.LENGTH_LONG).show()
                        }
                    })
                }
            }
        }
    }
}
