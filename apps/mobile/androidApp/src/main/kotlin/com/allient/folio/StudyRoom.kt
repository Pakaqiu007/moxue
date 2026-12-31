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
private val historyIO=Dispatchers.IO.limitedParallelism(1)

internal data class StudyInsert(val pageId:String,val text:String="",val path:String="",val replace:String="",val aspect:Float=.567f)
internal class StudyPanel(val home:Boolean=false){
    val desk = StudyDesk()
    var scan by mutableStateOf<ScanPreview?>(null)
    var applyCovers: ((StudyCrop,JSONArray,Boolean) -> String)? = null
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

internal fun Bitmap.forChat():String{
    val out=ByteArrayOutputStream()
    try{check(compress(Bitmap.CompressFormat.JPEG,88,out))}finally{recycle()}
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
internal fun StudyControls(panel:StudyPanel,page:NotebookPage,selected:String?,view:InkCanvasView?){
    val scope=rememberCoroutineScope()
    val ctx=LocalContext.current
    var menu by remember {mutableStateOf(false)}
    val img=page.images.firstOrNull{it.id==selected&&File(it.path).name.startsWith("lesson-")}
    val split=panel.mode==2&&!panel.minimized
    Surface(shape=RoundedCornerShape(14.dp),color=FolioColors.Surface,
        border=androidx.compose.foundation.BorderStroke(1.dp,ChromeLine),shadowElevation=2.dp) {
      Row(Modifier.animateContentSize(tween(180)).padding(horizontal=3.dp),verticalAlignment=Alignment.CenterVertically) {
        @Composable fun item(icon: InkIcon, label:String, click:()->Unit) {
            Column(Modifier.widthIn(min=46.dp).heightIn(min=48.dp).clickable(onClick=click).padding(horizontal=4.dp),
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
internal fun StudyRoom(panel:StudyPanel,pageId:String="",insert:(StudyInsert)->Unit={}){
    val ctx=LocalContext.current
    val scope=rememberCoroutineScope()
    val vault=remember { InkVault(ctx.applicationContext) }
    var cfg by remember{mutableStateOf(profileFor("DeepSeek"))}
    var configure by remember{mutableStateOf(false)}
    var provider by remember{mutableStateOf<TeachingProvider?>(null)}
    var web by remember{mutableStateOf<WebView?>(null)}
    var ready by remember{mutableStateOf(false)}
    val latest by rememberUpdatedState(insert)
    val history=remember{AtomicFile(File(ctx.filesDir,"study-chats-v1.json"))}
    fun send(data:JSONObject){
        web?.evaluateJavascript("window.receive("+data.toString()+")",null)
    }
    fun error(msg:String)=send(jo("type" to "notice","text" to msg))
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
    val documents=rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) scope.launch {
            error("正在本机提取文字…")
            try {
                send(withContext(learningIO) {
                    var imported=0
                    for (uri in uris.take(12)) {
                        ensureActive()
                        try { library.importUri(uri); imported++ } catch (_:Exception) { /* report count only */ }
                    }
                    val missed=uris.size-imported
                    library.sources("已加入 $imported 份" + if(missed>0)"，$missed 份未加入，请检查文字层、格式和大小" else "，勾选后使用")
                })
            } catch(e:CancellationException){throw e}
            catch(_:Exception){error("无法导入课程资料")}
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
                    send(jo("type" to "init","profile" to cfg.publicProfile(),"sessions" to sessions.second,"page" to pageId))
                    ready=true
                }catch(e:CancellationException){throw e}
                catch(_:Exception){error("历史或凭据不可读，已停止加载")}
            }
            "settings"->configure=true
            "attach"->pick.launch(arrayOf("image/*","text/*","application/json"))
            "documents"->documents.launch(arrayOf("*/*"))
            "sources","forget","retrieve","collect","deck","readCard","dropCard","grade"->scope.launch {
                try { send(withContext(learningIO){library.handle(d)}) }
                catch(e:CancellationException){throw e}
                catch(_:Exception){send(jo("type" to "libraryError","text" to "操作未完成，请检查资料或缩小题图"))}
            }
            "stop"->stop()
            "save"->scope.launch(historyIO){
                try{
                    val out=history.startWrite()
                    try{out.write(d.getJSONArray("sessions").toString().toByteArray());history.finishWrite(out)}
                    catch(e:Exception){history.failWrite(out);throw e}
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
        if(ready && pageId.isNotEmpty())send(jo("type" to "page","page" to pageId))
    }
    LaunchedEffect(ready,panel.pending){
        if(ready)panel.pending?.let{send(it);panel.pending=null}
    }
    DisposableEffect(Unit){onDispose{stop();CoroutineScope(learningIO).launch { library.close() };web?.stopLoading();web?.destroy()}}
    if(configure)TeacherSettings(vault,cfg,{configure=false}){cfg=it;configure=false;send(jo("type" to "profile","profile" to it.publicProfile()))}
    BackHandler(panel.mode!=0&&!panel.minimized){
        if(panel.home)panel.mode=0 else panel.minimized=true
    }
    LaunchedEffect(panel.minimized){
        if(panel.minimized){web?.clearFocus();web?.onPause()}else web?.onResume()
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
        Surface(if(panel.minimized)Modifier.size(0.dp) else pos.width(w).height(h),shape=RoundedCornerShape(if(floating)16.dp else 0.dp),shadowElevation=if(panel.minimized)0.dp else 10.dp){
            Row{
                Column(Modifier.weight(1f)){
                    Row(verticalAlignment=Alignment.CenterVertically,modifier=Modifier.fillMaxWidth()){
                        Text("⠿  墨学",Modifier.weight(1f).pointerInput(floating,w,h,maxW,maxH){
                            if(floating)detectDragGestures{c,d->c.consume();with(density){
                                panel.x=(panel.x+d.x.toDp()).coerceIn(0.dp,maxW-w)
                                panel.y=(panel.y+d.y.toDp()).coerceIn(0.dp,maxH-h)
                            }}
                        }.padding(10.dp),fontSize=13.sp,maxLines=1)
                        if(panel.mode==2 && panel.desk.id==null) Text(if(panel.desk.left)"靠右" else "靠左",
                            Modifier.clickable { panel.desk.left=!panel.desk.left }.padding(6.dp), fontSize=12.sp)
                        listOf("全屏","分屏","浮窗","收起").forEachIndexed{i,title->
                            if(i+1!=panel.mode&&(!panel.home||i==3))TextButton({
                                if(i==3&&!panel.home)panel.minimized=true else panel.mode=(i+1)%4
                            },contentPadding=PaddingValues(4.dp)){Text(title,fontSize=12.sp)}
                        }
                        if(floating)Text("◢",resize(Modifier.padding(12.dp)))
                    }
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
