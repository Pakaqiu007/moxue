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
import androidx.compose.foundation.verticalScroll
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
internal class StudyPanel(val home:Boolean=false, val studio:Boolean=home, val editorWritesPractice:Boolean=false){
    val full get() = home || studio
    val desk = StudyDesk()
    var scan by mutableStateOf<ScanPreview?>(null)
    var applyCovers: ((StudyCrop,JSONArray,Boolean) -> String)? = null
    var practiceRequest by mutableStateOf<PendingPracticeInsert?>(null)
    private val practiceWrites = mutableStateListOf<PracticeOutcome>()
    var pendingPracticeOutcome: PracticeOutcome?
        get() = practiceWrites.firstOrNull()
        set(value) {
            if (value == null) {
                if (practiceWrites.isNotEmpty()) practiceWrites.removeAt(0)
            } else if (practiceWrites.none { it.id == value.id }) practiceWrites.add(value)
        }
    val practiceReceipts = mutableStateListOf<JSONObject>()
    var coachRefreshTick by mutableIntStateOf(0)
    var lastPracticeRefresh = -1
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
    var chatCrop by mutableStateOf<ChatCrop?>(null)
    var minimized by mutableStateOf(false)
    fun show(data:JSONObject?=null){
        minimized=false
        pending=data
        if(mode==0)mode=if(home)1 else 2
    }
}

/** Owned by the editor even when its classroom is closed. The WebView only displays receipts. */
@Composable
internal fun PracticeWriteback(panel: StudyPanel) {
    val out = panel.pendingPracticeOutcome ?: return
    val context = LocalContext.current.applicationContext
    var failed by remember(panel, out.id) { mutableStateOf(false) }
    var attempt by remember(panel, out.id) { mutableIntStateOf(0) }
    LaunchedEffect(panel, out.id, attempt) {
        // Once started, finish this short local commit even if the editor is closed.
        withContext(NonCancellable) commit@{
            val receipt = try {
                withContext(learningIO) { LearningStore(context).use { it.commitPractice(out) } }
            } catch (_: Exception) {
                failed = true
                return@commit
            }
            val message = when {
                receipt == null -> "本次练习已失效或已评分，未重复计分。请刷新练习卷后重做"
                out.checked -> "已保存手写检查结果"
                else -> "已保存个人自评"
            }
            if (receipt != null) panel.practiceReceipts.add(receipt)
            panel.pendingPracticeOutcome = null
            panel.coachRefreshTick++
            if (receipt != null) panel.lastPracticeRefresh = panel.coachRefreshTick
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        }
    }
    if (failed) AlertDialog(
        onDismissRequest = {},
        title = { Text("手写结果未保存") },
        text = { Text("请检查本机存储后重试。放弃本次评分不会删除笔记。") },
        confirmButton = { TextButton({ failed = false; attempt++ }) { Text("重试保存") } },
        dismissButton = { TextButton({
            panel.pendingPracticeOutcome = null
            panel.coachRefreshTick++
        }) { Text("放弃本次评分") } },
    )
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
            Box(Modifier.fillMaxHeight().width(if(dragging) 1.5.dp else 1.dp).background(if(dragging) color.copy(alpha=.6f) else ChromeLine))
            Box(Modifier.size(if(dragging) 3.5.dp else 3.dp, if(dragging) 40.dp else 32.dp).background(if(dragging) color.copy(alpha=.85f) else FolioColors.ChromeMuted.copy(alpha=.32f), RoundedCornerShape(999.dp)))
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
        return jo("type" to "file","image" to bitmap.forChat(),"origin" to JSONObject.NULL)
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
    if (!panel.editorWritesPractice) PracticeWriteback(panel)
    val ctx=LocalContext.current
    val scope=rememberCoroutineScope()
    val vault=remember { InkVault(ctx.applicationContext) }
    var cfg by remember{mutableStateOf(profileFor("DeepSeek"))}
    var configure by remember{mutableStateOf(false)}
    var notePicker by remember{mutableStateOf(false)}
    var provider by remember{mutableStateOf<TeachingProvider?>(null)}
    var imageDraft by remember{mutableStateOf<IllustrationDraft?>(null)}
    var artist by remember{mutableStateOf<ImageTeacher?>(null)}
    var web by remember{mutableStateOf<WebView?>(null)}
    var ready by remember{mutableStateOf(false)}
    val latest by rememberUpdatedState(insert)
    val latestPractice by rememberUpdatedState(onPracticeInNote)
    val history=remember{AtomicFile(File(ctx.filesDir,"study-chats-v1.json"))}
    val studioArchive=remember { StudioArchive(ctx.noBackupFilesDir) }
    var studioRun by remember { mutableStateOf<StudioRun?>(null) }
    val latestStudioPage by rememberUpdatedState(pageId)
    var studioTicket by remember { mutableStateOf("") }
    fun cancelStudio() {
        val old=studioRun ?: return
        studioRun=null
        java.util.concurrent.ForkJoinPool.commonPool().execute { old.stop() }
    }
    val pictures=remember{QuestionPictures(File(ctx.noBackupFilesDir,"question-pictures"))}
    val practiceTransport = remember { InkCoachHooks.coachTransport(ctx.applicationContext) }
    val studyCoach = remember { LocalStudyCoach(practiceTransport) }
    var focusPreview by remember { mutableStateOf<FocusPlan?>(null) }
    var coachGenJob by remember { mutableStateOf<Job?>(null) }
    var deckPreview by remember { mutableStateOf<DeckPreview?>(null) }
    var deckJob by remember { mutableStateOf<Job?>(null) }
    var generatingToken by remember { mutableStateOf("") }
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
        // An imported copy may carry a duplicate page id. Never jump to the first match.
        val book = repo.notebooks.singleOrNull { it.deletedAt == 0L && it.pages.any { p -> p.id == pid } } ?: return null
        val idx = book.pages.indices.singleOrNull { book.pages[it].id == pid } ?: return null
        return jo("noteId" to book.id, "noteName" to book.title.ifBlank { "未命名笔记" }.take(60), "pageId" to pid, "pageIndex" to idx)
    }
    fun deliverFile(packet:JSONObject) {
        val shot=panel.chatCrop
        if(shot!=null&&packet.optString("captureId")==shot.id) {
            packet.put("origin",shot.pageId?.let(::pageOrigin) ?: JSONObject.NULL)
        }
        send(packet)
    }
    suspend fun currentCrop(shot:ChatCrop,notes:List<Notebook>):ChatCrop? = try {
        withContext(Dispatchers.Default){shot.reread(ctx.filesDir,notes)}
    } catch(e:CancellationException){throw e}
      catch(_:Exception){null}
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
    val legacyDedupDone = remember { java.util.concurrent.atomic.AtomicBoolean(false) }
    fun chatReferencedDocIds(): Set<String> = runCatching {
        val list = JSONArray(String(history.readFully(), Charsets.UTF_8))
        buildSet {
            for (i in 0 until list.length()) {
                val msgs = list.optJSONObject(i)?.optJSONArray("messages") ?: continue
                for (j in 0 until msgs.length()) {
                    val refs = msgs.optJSONObject(j)?.optJSONArray("refMeta") ?: continue
                    for (k in 0 until refs.length()) {
                        val id = refs.optJSONObject(k)?.optString("docId").orEmpty()
                        if (id.isNotEmpty()) add(id)
                    }
                }
            }
        }
    }.getOrDefault(emptySet())
    suspend fun loadCleanSources(message: String = "", selectedDocId: String = ""): JSONObject {
        val remapped = if (legacyDedupDone.compareAndSet(false, true)) {
            val protectedIds = withContext(historyIO) { studioArchive.referencedDocIds() + chatReferencedDocIds() }
            val liveNoteIds = withContext(Dispatchers.Main.immediate) {
                repo.notebooks.filter { it.deletedAt == 0L }.map { it.id }.toSet()
            }
            withContext(learningIO) { library.cleanupLegacyDuplicates(protectedIds, liveNoteIds) }
        } else emptyMap()
        return withContext(learningIO) { library.sources(message, selectedDocId, remapped) }
    }
    val resourceJump by rememberUpdatedState(jump)
    val resources=remember { ResourceHub(ctx,scope,learningIO,library,repo,::send) { book ->
        resourceJump(book,book.pages.first().id)
    } }
    ResourceWebWorkspace(resources)
    var importing by remember { mutableStateOf<Job?>(null) }
    fun readAllMemories() = DeckStore(library.readableDatabase).coachSnapshot(windows = false).map { it.first }
    suspend fun buildCoachState(selectedIds: Set<String>?): JSONObject {
        val snapshot = DeckStore(library.readableDatabase).coachSnapshot()
        val all = snapshot.map { it.first }
        val today = studyToday()
        val selected = if (selectedIds == null) all else all.filter { it.cardId in selectedIds }
        val points = studyCoach.analyze(selected)
        val plan = studyCoach.plan(points, today, 7)
        val cardsJson = JSONArray()
        for ((m, title) in snapshot) {
            val days = (m.progress?.due ?: today) - today
            cardsJson.put(jo(
                "cardId" to m.cardId,
                "title" to title,
                "problemType" to m.problemType,
                "subject" to m.subject,
                "practiceTypes" to JSONArray(listOf(m).practiceTypes()),
                "practiceMistakes" to JSONArray(listOf(m).practiceMistakes()),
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
                "subject" to p.subject,
                "trend" to p.trend,
                "outcome" to p.outcome,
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
        return jo(
            "type" to "coachState",
            "cards" to cardsJson,
            "points" to pointsJson,
            "plan" to planJson,
            "practices" to library.coachPractices(),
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
            var dedupCount = 0
            var syncedNotes = 0
            val files = uris.take(12)
            for ((index,uri) in files.withIndex()) {
                val prefix = "第 ${index+1} / ${files.size} 份"
                progress("$prefix · 正在读取文件")
                try {
                    val (fileName, tmp) = library.stageUri(uri) { progress("$prefix · $it") }
                    try {
                        progress("$prefix · 正在提取文字")
                        val fileHash = LearningDeduplicator.sha256Hex(tmp)
                        val res = library.importFileWithMeta(fileName, tmp, contentHash = fileHash) { progress("$prefix · $it") }
                        added.put(res.docId)
                        if (res.deduplicated) dedupCount++
                        if (ResourceFiles.supportsNotebook(fileName)) {
                            val existingNote = withContext(Dispatchers.Main.immediate) {
                                res.refId.takeIf { it.isNotBlank() }?.let { id ->
                                    repo.notebooks.firstOrNull { it.id == id && it.deletedAt == 0L }
                                }
                            }
                            if (existingNote != null) {
                                syncedNotes++
                            } else {
                                progress("$prefix · 正在同步到主界面手写笔记")
                                val created = try {
                                    resourceNotebook(ctx.applicationContext, fileName, tmp)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    null
                                }
                                if (created != null) {
                                    withContext(Dispatchers.Main.immediate) {
                                        repo.saveNotes(listOf(created) + repo.notebooks)
                                    }
                                    library.bindNotebook(res.docId, created.id)
                                    syncedNotes++
                                }
                            }
                        }
                    } finally {
                        tmp.delete()
                    }
                } catch(e:CancellationException) { throw e }
                catch(e:Exception) { failed += "$prefix · ${failure(e)}" }
            }
            if (uris.size>12) failed += "一次最多导入 12 份，请再次选择其余资料"
            val headline = when {
                uris.isEmpty() -> "已取消选择文件"
                added.length() == 0 -> "未能导入所选资料"
                dedupCount == added.length() && syncedNotes > 0 -> "已复用已有资料 ${dedupCount} 份（已自动去重并置顶勾选）"
                syncedNotes > 0 -> "已加入主界面笔记与资料库 ${added.length()} 份" + if (dedupCount > 0) "（含 ${dedupCount} 份去重复用）" else ""
                dedupCount > 0 -> "已导入 ${added.length()} 份（含 ${dedupCount} 份去重复用）"
                else -> "已导入 ${added.length()} 份"
            }
            loadCleanSources((listOf(headline)+failed).joinToString("\n")).put("selectedIds",added)
        }
    }
    fun stop(){
        val current=provider;provider=null
        val drawing=artist;artist=null;imageDraft=null
        if(current!=null||drawing!=null)java.util.concurrent.ForkJoinPool.commonPool().execute{current?.stop();drawing?.stop()}
    }
    fun handle(d:JSONObject){
        if(d.optString("type").startsWith("resource")) return resources.handle(d)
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
            "dismissCrop"->if(panel.chatCrop?.id==d.optString("id"))panel.chatCrop=null
            "verifyCrop","refreshCrop"->scope.launch {
                val id=d.optString("id")
                val old=panel.chatCrop?.takeIf{it.id==id}
                val notes=repo.notebooks
                val refreshed=old?.let{currentCrop(it,notes)}
                val stable=old!=null&&panel.chatCrop===old&&notes===repo.notebooks
                if(type=="verifyCrop"){
                    send(jo("type" to "cropChecked","id" to id,"ticket" to d.optString("ticket"),
                        "ok" to (stable&&refreshed!=null&&refreshed.preview==old?.preview),"missing" to (refreshed==null)))
                }else if(stable&&refreshed!=null) {
                    panel.chatCrop=refreshed
                    deliverFile(refreshed.packet(refresh=true))
                }else if(panel.chatCrop?.id==id) {
                    send(jo("type" to "cropChanged","id" to id,"missing" to (refreshed==null)))
                    error(if(refreshed==null)"原页不可用，请重新圈题" else "笔记还在变化，停笔后再更新")
                }
            }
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
                val docId = d.optString("docId")
                val docName = d.optString("name")
                val cardId = d.optString("cardId")
                if (cardId.isNotEmpty()) onOpenCard(cardId)
                when {
                    targetId == "draft" -> {
                        val book = Notebook(title = "AI 草稿 " + (repo.notebooks.count { it.infiniteCanvas } + 1),
                            infiniteCanvas = true, pages = listOf(NotebookPage(template = InfinitePaper("blank").template)))
                        repo.saveNotes(listOf(book) + repo.notebooks)
                        jump(book, book.pages.first().id)
                    }
                    docId.isNotEmpty() -> {
                        val matched = SourceNotebookMatcher.findMatch(repo.notebooks, targetId, docName)
                        if (matched != null) {
                            if (matched.id != targetId) {
                                scope.launch {
                                    withContext(learningIO) { library.bindNotebook(docId, matched.id) }
                                    send(withContext(learningIO) { library.sources() })
                                }
                            }
                            jump(matched, matched.lastViewedPageId ?: matched.pages.firstOrNull()?.id.orEmpty())
                        } else {
                            val clean = DocumentTitles.clean(docName, "该资料")
                            val hint = "主界面暂无「$clean」手写笔记，重新导入或从资源站下载即可自动生成"
                            Toast.makeText(ctx, hint, Toast.LENGTH_SHORT).show()
                            scope.launch { send(withContext(learningIO) { library.sources(hint) }) }
                        }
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
            "focusIndex", "focusCheck", "deckIndex", "deckDetail", "deckEdit", "deckLog", "deckSavePaper", "deckGetPaper" -> scope.launch {
                try {
                    send(withContext(learningIO) { library.handle(d) })
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) {
                    send(jo("type" to type, "ticket" to d.optString("ticket"), "ok" to false,
                        "text" to "本机错题读写失败，请刷新后重试"))
                }
            }
            "focusPreview" -> scope.launch {
                focusPreview=null
                val reply=jo("ticket" to d.optString("ticket"),"type" to type)
                try{
                    val keys=d.getJSONArray("keys")
                    require(keys.length() in 1..3)
                    val plan=withContext(learningIO){
                        FocusPlan(focusSelection(FocusLibrary(library.readableDatabase).targets(),List(keys.length()){keys.getString(it)}))
                    }
                    focusPreview=plan
                    send(plan.preview().put("ok",true).put("ticket",d.optString("ticket")).put("type",type))
                }catch(e:CancellationException){throw e}
                catch(_:Exception){send(reply.put("ok",false).put("text","依据已变化，请刷新错题集并重新选择"))}
            }
            "focusGenerate" -> {
                val plan=focusPreview
                val reply=jo("ticket" to d.optString("ticket"),"type" to type,"ok" to false)
                if(plan==null || plan.token!=d.optString("preview") || !d.optBoolean("confirmed")){
                    send(reply.put("text","请重新核对发送范围"));return
                }
                if(coachGenJob!=null || deckJob!=null){send(reply.put("text","上一轮尚未结束"));return}
                focusPreview=null
                generatingToken=plan.token
                val job=scope.launch(start=CoroutineStart.LAZY){
                    try{
                        val known=withContext(learningIO){
                            val local=FocusLibrary(library.readableDatabase)
                            if(focusSelection(local.targets(),plan.targets.map { it.key })!=plan.targets)throw DeckCauseChanged()
                            local.known()
                        }
                        val draft=withContext(Dispatchers.IO){plan.generate(practiceTransport,known)}
                        val paper=withContext(learningIO){library.saveFocus(plan,draft)}
                        send(reply.put("ok",true).put("paper",paper))
                    }catch(e:CancellationException){
                        if(scope.isActive)send(reply.put("text","已取消，未继续出题"));throw e
                    }catch(e:Exception){
                        val msg=when(e){
                            is DeckCauseChanged -> "目标已变化，请重新选择"
                            is ExerciseRejected -> e.why+"，可以重新核对后再试。"
                            is CoachFailure -> if(e.error==InkError.UNCONFIGURED)"请先配置模型，仍可离线练原题" else "模型暂不可用，请检查网络后重试"
                            else -> "未完成组卷，请刷新范围、检查网络与存储后重试"
                        }
                        send(reply.put("text",msg))
                    }finally{deckJob=null;generatingToken=""}
                }
                deckJob=job;job.start()
            }
            "deckPreview" -> scope.launch {
                deckPreview = null
                val reply = jo("type" to type, "ticket" to d.optString("ticket"))
                try {
                    val ids = d.getJSONArray("cardIds")
                    require(ids.length() in 1..5)
                    val selection = List(ids.length()) { ids.getString(it) }
                    val topic = d.optString("topic")
                    val choices = d.optJSONArray("causes") ?: throw DeckCauseChanged()
                    if (choices.length() != ids.length()) throw DeckCauseChanged()
                    val causes = List(ids.length()) { choices.opt(it) as? Int ?: throw DeckCauseChanged() }
                    val preview = withContext(learningIO) {
                        DeckPreview(deckTargets(studyCoach, readAllMemories(), selection, topic, causes), topic, causes)
                    }
                    deckPreview = preview
                    send(preview.preview().put("type", type).put("ticket", d.optString("ticket")).put("ok", true))
                } catch (e: CancellationException) { throw e }
                catch (_: DeckCauseChanged) {
                    send(reply.put("ok", false).put("text", "所选错因已失效或不适合发送，请刷新错题并重新预览。"))
                }
                catch (_: Exception) {
                    send(reply.put("ok", false).put("text", "请为每道题补充简短的知识点或题型，并去除个人信息后重试。"))
                }
            }
            "deckCancel" -> if (generatingToken == d.optString("preview")) deckJob?.cancel()
            "deckGenerate" -> {
                val draft = deckPreview
                val reply = jo("type" to type, "ticket" to d.optString("ticket"), "ok" to false)
                if (draft == null || draft.token != d.optString("preview") || !d.optBoolean("confirmed") ||
                    d.optInt("count") !in draft.targets.size..5) {
                    send(reply.put("text", "请重新核对本次出题标签和题数"))
                    return
                }
                if (coachGenJob != null || deckJob != null) {
                    send(reply.put("text", "上一轮练习正在生成中，请稍候"))
                    return
                }
                deckPreview = null
                generatingToken = draft.token
                val job = scope.launch(start = CoroutineStart.LAZY) {
                    try {
                        val current = withContext(learningIO) {
                            deckTargets(studyCoach, readAllMemories(), draft.targets.map { it.cardId },
                                draft.preferredTopic, draft.preferredCauses)
                        }
                        if (current != draft.targets) {
                            send(reply.put("text", "错题记录已更新，请重新核对出题标签"))
                            return@launch
                        }
                        val paper = withContext(Dispatchers.IO) { draft.generate(studyCoach, d.getInt("count")) }
                        val result = withContext(learningIO) {
                            library.handle(jo("type" to "deckSavePaper", "paper" to paper, "ticket" to d.optString("ticket")))
                        }
                        send(result.put("type", type))
                    } catch (e: CancellationException) {
                        if (scope.isActive) send(reply.put("text", "已停止出题，未完成的卷子不会保存"))
                        throw e
                    } catch (_: DeckCauseChanged) {
                        send(reply.put("text", "所选错因已失效或不适合发送，请刷新错题并重新预览。"))
                    } catch (e: CoachFailure) {
                        val text = when (e.error) {
                            InkError.UNCONFIGURED -> "请先在模型设置完成配置"
                            InkError.TIMEOUT -> "出题超时，请重新核对后重试"
                            InkError.INVALID_RESPONSE -> "本次未收到可读题目，可以重试"
                            else -> "本次组卷未完成，请检查模型设置或网络"
                        }
                        send(reply.put("text", text))
                    } catch (_: Exception) {
                        send(reply.put("text", "组卷失败，请检查所选错题和存储空间"))
                    } finally {
                        deckJob = null
                        generatingToken = ""
                    }
                }
                deckJob = job
                job.start()
            }
            "sources" -> scope.launch {
                try { send(loadCleanSources()) }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) {
                    send(jo("type" to "libraryError", "text" to if (e is android.database.sqlite.SQLiteException) failure(e) else "本机资料操作失败，请重新打开资料库"))
                }
            }
            "saveSpace","dropSpace","readPassage","restorePassages",
            "forget","retrieve","collect","deck","readCard","dropCard","grade"->scope.launch {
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
                if (deckJob != null || coachGenJob != null) {
                    send(jo("type" to "coachError", "code" to "BUSY", "text" to "上一轮练习正在生成中，请稍候"))
                    return
                }
                val topic = d.optString("topic").trim()
                val count = d.optInt("count")
                val idsArr = d.optJSONArray("cardIds")
                if (idsArr == null || idsArr.length() != 1 || count !in 1..3) {
                    send(jo("type" to "coachError", "code" to "EMPTY", "text" to "请先选择一道关联错题并确认出题数量"))
                    return
                }
                val selectedIds = listOf(idsArr.optString(0))
                val job = scope.launch(start = CoroutineStart.LAZY) {
                    val activeJob = coroutineContext.job
                    try {
                        val target = withContext(learningIO) {
                            coachTarget(studyCoach, readAllMemories(), selectedIds, topic)
                        }
                        if (target == null || !coachLabelsMatch(d, target)) {
                            send(jo("type" to "coachError", "code" to "EMPTY", "text" to "关联错题或标签已变化，请刷新并重新核对"))
                            return@launch
                        }
                        val generated = withContext(Dispatchers.IO) {
                            studyCoach.generate(target.goal(count))
                        }
                        if (coachGenJob !== activeJob) return@launch
                        val itemsJson = withContext(learningIO) {
                            library.saveCoachPractice(target, generated)
                        }
                        send(jo("type" to "coachPractice", "topic" to topic, "items" to itemsJson))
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
                job.start()
            }
            "practiceInNote" -> scope.launch {
                val rec = try {
                    withContext(learningIO) {
                        if (d.has("paperId")) library.paperPractice(d.getString("paperId"), requireNotNull(d.opt("index") as? Int))
                        else library.shelfPractice(d.getString("id"))
                    }
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { null }
                if (rec == null) {
                    Toast.makeText(ctx, "无法打开本次练习，请刷新练习卷后重试", Toast.LENGTH_SHORT).show()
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
            "illustration"->{
                val ticket=d.optString("request")
                val prompt=d.optString("prompt").trim()
                if(!cfg.canDrawIllustration()||imageDraft!=null||artist!=null||provider!=null||prompt.length !in 1..4000){
                    send(jo("type" to "artEnd","request" to ticket,"error" to "请检查插画设置与描述长度"))
                }else imageDraft=IllustrationDraft(ticket,prompt)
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
            "studioList","studioPut","studioRemove" -> if (panel.full) scope.launch {
                val result = try { withContext(historyIO){ studioArchive.handle(d) } }
                catch(e:CancellationException){throw e}
                catch(_:Exception){jo("type" to "studioStorageError","ticket" to d.optString("ticket"))}
                send(result)
            }
            "studioCancel" -> if (studioTicket == d.optString("ticket")) cancelStudio()
            "studioGenerate" -> if (panel.full && ready) {
                val ticket=d.getString("ticket")
                val reply=jo("type" to "studioResult","ticket" to ticket)
                if (studioRun != null) {
                    send(reply.put("error","已有生成任务，请稍后重试"))
                    return
                }
                val run=StudioRun(cfg)
                studioRun=run
                studioTicket=ticket
                scope.launch {
                    try {
                        val fresh=withContext(learningIO) {
                            library.handle(jo("type" to "restorePassages","ticket" to ticket,"refs" to d.getJSONArray("refs")))
                        }.optJSONArray("rows") ?: throw ModelFailure("来源失效，请重新核对")
                        if (studioRun !== run) return@launch
                        val result=withContext(Dispatchers.IO){ run.generate(d,fresh) }
                        if (studioRun === run) {
                            if (latestStudioPage != pageId) send(reply.put("stale",true))
                            else send(reply.put("result",result).put("incomplete",run.incomplete))
                        }
                    } catch(e:CancellationException){throw e}
                    catch(e:Exception){
                        val reason=when(e) {
                            is ModelFailure -> e.reason
                            is java.net.SocketTimeoutException -> "生成超时，请检查网络后重试"
                            is java.io.IOException -> "网络连接失败，请联网后重试"
                            else -> "来源或响应格式异常，请重新核对后重试"
                        }
                        if(studioRun === run) send(reply.put("error",reason).put("stale",latestStudioPage != pageId))
                    } finally { if(studioRun === run) studioRun=null }
                }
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
            "insertPhoto"->scope.launch{
                val target=pageId
                try {
                    val path=withContext(historyIO){
                        val bytes=requireNotNull(pictures.read(d.getString("id"))).substringAfter(',').bytes64()
                        val file=File(File(ctx.filesDir,"media").apply{mkdirs()},"image-${UUID.randomUUID()}.jpg")
                        file.writeBytes(bytes);file.absolutePath
                    }
                    latest(StudyInsert(target,path=path,aspect=1f))
                    error("插画已插入笔记")
                }catch(e:CancellationException){throw e}
                catch(_:Exception){error("无法插入，图片可能尚未保存")}
            }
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
            pkt.put("origin",pageOrigin(pageId) ?: JSONObject.NULL)
            send(pkt)
        }
    }
    LaunchedEffect(ready,panel.pending){
        if(ready)panel.pending?.let{deliverFile(it);panel.pending=null}
    }
    val watched=panel.chatCrop
    if(ready&&watched!=null){
        val notes=repo.notebooks
        LaunchedEffect(watched,notes){
            delay(280) // Coalesce a burst of handwriting. Sending performs its own immediate check.
            val current=currentCrop(watched,notes)
            if(panel.chatCrop===watched&&notes===repo.notebooks){
                send(jo("type" to "cropChanged","id" to watched.id,"missing" to (current==null),
                    "restored" to (current?.preview==watched.preview)))
            }
        }
    }
    LaunchedEffect(ready, panel.practiceReceipts.firstOrNull()) {
        if (ready) while (panel.practiceReceipts.isNotEmpty()) send(panel.practiceReceipts.removeAt(0))
    }
    LaunchedEffect(ready, panel.coachRefreshTick, panel.pendingPracticeOutcome) {
        if (ready && panel.coachRefreshTick > 0 && panel.pendingPracticeOutcome == null) {
            try {
                // The receipt refreshes its own paper and index. A second full deck
                // render here would close a newly opened answer or a different tab.
                val deck = if (panel.coachRefreshTick == panel.lastPracticeRefresh) null
                    else withContext(learningIO) { library.handle(jo("type" to "deck")) }
                val coach = withContext(learningIO) { buildCoachState(null) }
                if (deck != null) send(deck)
                send(coach)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { /* Ignore background refresh failure */ }
        }
    }
    DisposableEffect(Unit){onDispose{cancelStudio();deckJob?.cancel();coachGenJob?.cancel();speaker.close();stop();CoroutineScope(learningIO).launch { library.close() };web?.stopLoading();web?.destroy()}}
    imageDraft?.let { pending ->
        var prompt by remember(pending){mutableStateOf(pending.prompt)}
        fun cancelArt(){
            imageDraft=null
            send(jo("type" to "artEnd","request" to pending.ticket,"error" to "已取消，未发出生图请求"))
        }
        AlertDialog(onDismissRequest={cancelArt()},
            title={Text("生成一张插画？")},
            text={
                Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)){
                    Text("仅将下方文字发送给 OpenAI，不附带笔记、题图或历史。此操作可能单独计费。",fontSize=14.sp)
                    OutlinedTextField(prompt,{if(it.length<=4000)prompt=it},minLines=2,maxLines=6,label={Text("插画描述")})
                    Text("$lessonImageModel · 1024 × 1024",fontSize=12.sp,color=FolioColors.Muted)
                }
            },
            dismissButton={TextButton({cancelArt()}){Text("取消")}},
            confirmButton={
                Button({
                    if(imageDraft!==pending||artist!=null)return@Button
                    val approved=prompt.trim()
                    val remote=ImageTeacher(cfg);artist=remote;imageDraft=null
                    send(jo("type" to "artStarted","request" to pending.ticket))
                    scope.launch {
                        val reply=jo("type" to "artEnd","request" to pending.ticket)
                        try {
                            val jpeg=withContext(Dispatchers.IO){remote.generate(approved)}
                            reply.put("image",jpeg).put("prompt",approved)
                        }catch(e:CancellationException){throw e}
                        catch(e:Exception){reply.put("error",(e as? ModelFailure)?.reason?:"未收到可用插画，请先核对请求状态")}
                        if(artist===remote){artist=null;send(reply)}
                    }
                },enabled=prompt.isNotBlank()&&cfg.canDrawIllustration()){Text("确认生成 1 张")}
            })
    }
    if(configure)TeacherSettings(vault,cfg,{configure=false}){cfg=it;configure=false;send(jo("type" to "profile","profile" to it.publicProfile()))}
    if(notePicker) AlertDialog(
        onDismissRequest={ notePicker=false },
        containerColor=FolioColors.Surface,
        titleContentColor=FolioColors.Ink,
        textContentColor=FolioColors.Ink,
        title={ Text("选择手写笔记", fontSize=16.sp, fontWeight=androidx.compose.ui.text.font.FontWeight.SemiBold) },
        confirmButton={ TextButton({ notePicker=false }) { Text("取消", color=FolioColors.Muted) } },
        text={
            Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Text("打开笔记后，AI 课堂会留在旁边，方便边看边写。", fontSize=12.sp, color=FolioColors.Muted)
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
        if(panel.minimized){silence();web?.clearFocus();web?.onPause();web?.visibility=android.view.View.GONE}
        else{web?.visibility=android.view.View.VISIBLE;web?.onResume()}
    }
    val hostCtx = LocalContext.current
    val cachedWeb = remember {
        WebView(hostCtx).apply {
            layoutParams = android.view.ViewGroup.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
            )
            this.settings.apply {
                javaScriptEnabled = true; allowContentAccess = false; allowFileAccess = false
                blockNetworkLoads = true; domStorageEnabled = false
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            }
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, r: WebResourceRequest) = true
                override fun shouldInterceptRequest(view: WebView, r: WebResourceRequest): WebResourceResponse {
                    return if (r.isForMainFrame && r.url.toString() == "$origin/index.html")
                        WebResourceResponse("text/html", "UTF-8", hostCtx.assets.open(asset))
                    else WebResourceResponse("text/plain", "UTF-8", ByteArrayInputStream(byteArrayOf()))
                }
            }
            if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
                WebViewCompat.addWebMessageListener(this, "InkHost", setOf(origin)) { _, msg, _, main, _ ->
                    if (main) msg.data?.let { s ->
                        if (s.length > 12_000_000) { error("会话过长，请删除旧对话或缩小附件"); return@let }
                        scope.launch {
                            try { handler(withContext(historyIO) { JSONObject(s) }) }
                            catch (e: CancellationException) { throw e }
                            catch (_: Exception) { error("无效请求") }
                        }
                    }
                }
                loadUrl("$origin/index.html")
            } else Toast.makeText(hostCtx, "请更新 Android System WebView", Toast.LENGTH_LONG).show()
        }.also { web = it }
    }
    DisposableEffect(cachedWeb) {
        onDispose {
            (cachedWeb.parent as? android.view.ViewGroup)?.removeView(cachedWeb)
            if (web === cachedWeb) web = null
            runCatching { cachedWeb.destroy() }
        }
    }
    // Detach WebView completely from Window hierarchy while minimized so OEM high-refresh
    // managers (HyperOS/ColorOS/OriginOS/HarmonyOS/OneUI) keep the notebook canvas at full 120/144Hz.
    if (!panel.minimized) BoxWithConstraints(Modifier.fillMaxSize().imePadding()){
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
        Surface(pos.width(w).height(h),shape=RoundedCornerShape(if(floating)16.dp else 0.dp),color=FolioColors.Surface,shadowElevation=10.dp){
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
                    AndroidView(modifier=Modifier.fillMaxWidth().weight(1f),factory={
                        (cachedWeb.parent as? android.view.ViewGroup)?.removeView(cachedWeb)
                        cachedWeb
                    })
                }
            }
        }
    }
}
