// SPDX-License-Identifier: GPL-3.0-only
// Kotlin adaptation of AneryCoft/course_helper d9dc834 (api/login.dart,
// api/course.dart, pages/presentation/connect.dart). Modified 2026-12-30.
// Only classroom slides. No automatic attendance, quizzes or location handling.
package com.allient.folio

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

private val servers = mapOf("主站" to "www", "专业版" to "pro", "长江" to "changjiang", "黄河" to "huanghe")
private class RainHttp(val status: Int): java.io.IOException()
internal fun rainError(e: Exception): String = when (e) {
    is RainHttp -> "服务器返回 HTTP ${e.status}"
    is java.net.UnknownHostException -> "域名解析失败，请检查网络"
    is javax.net.ssl.SSLException -> "安全连接失败，请检查网络和设备时间"
    is java.net.SocketTimeoutException -> "连接超时，请刷新重试"
    is java.io.IOException -> "网络中断，请重试"
    is org.json.JSONException -> "站点响应格式异常"
    else -> "站点返回内容不可用，请刷新或切换站点"
}
internal data class RainLesson(val id: String, val name: String)
internal data class RainPosition(val presentation: String, val page: Int)
internal data class RainDeck(val tag: String, val title: String, val aspect: Float, val urls: List<String>) {
    fun create() = Notebook(title=title, tags=listOf("雨课堂",tag), pageAspect=aspect,
        pages=urls.indices.map { index -> NotebookPage(layers=listOf(
            InkLayer("rain-$index","课件",locked=true),InkLayer("ink","批注"))) })
}

private fun String.validId() = matches(Regex("[A-Za-z0-9_-]{1,96}")) && this != "null"
internal fun rainLessons(courses: JSONArray, live: JSONArray): List<RainLesson> {
    val enrolled = courses.items().associate { it.getString("course_id") to it.optString("course_name","课程") }
    return live.items().mapNotNull {
        val name = enrolled[it.optString("courseId")] ?: return@mapNotNull null
        it.optString("lessonId").takeIf { id -> id.validId() }?.let { id -> RainLesson(id,name) }
    }.distinctBy { it.id }
}

internal fun rainPosition(data: JSONObject, previous: RainPosition?): RainPosition? {
    val op = data.optString("op")
    if(op !in listOf("hello","showpresentation","slide","slidenav")) return null
    val event = if(op=="hello") data.optJSONArray("timeline")?.items()?.lastOrNull {
        it.optString("type")=="slide" && it.optString("pres").validId()
    } else null
    val id = event?.getString("pres") ?: data.optString("presentation").takeIf { it.validId() }
        ?: previous?.presentation ?: return null
    val number = event?.optInt("si") ?: data.optJSONObject("slide")?.optInt("si") ?: data.optInt("slideindex",1)
    return RainPosition(id,number.coerceAtLeast(1)-1)
}

internal fun rainMedia(url: String, qr: Boolean): HttpUrl {
    val target = url.toHttpUrl()
    require(target.isHttps && target.port == 443 && target.username.isEmpty() && target.password.isEmpty())
    require((qr && target.host=="mp.weixin.qq.com") ||
        listOf("yuketang.cn","xuetangx.com").any { target.host==it || target.host.endsWith(".$it") })
    return target
}

// First party, per-session client. No browser state, persistent cookies, redirects or AI headers.
internal class RainClient(server: String) {
    private val host = servers.getValue(server)+".yuketang.cn"
    private val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).readTimeout(39,TimeUnit.SECONDS).pingInterval(22,TimeUnit.SECONDS).build()
    private val cookies = java.util.concurrent.ConcurrentHashMap<String,Cookie>()
    private var uid = ""
    private var lessonId = ""
    private var bearer = ""
    private var socket: WebSocket? = null
    private fun get(path: String, post: JSONObject? = null, slides: Boolean = false): JSONObject {
        val url = "https://$host$path".toHttpUrl()
        val req = Request.Builder().url(url).header("Accept","application/json")
            .header("xtbz","ykt").header("x-app-flow","v3").header("version","1.3.7")
            .header("xtua","client=app&tag=1.3.7&platform=Android").header("x-client","app")
        val valid = cookies.values.filter { it.matches(url) && it.expiresAt>System.currentTimeMillis() }
        if(valid.isNotEmpty()) req.header("Cookie",valid.joinToString("; ") { it.name+"="+it.value })
        valid.forEach {
            when(it.name) {
                "csrftoken" -> req.header("x-csrftoken",it.value)
                "sessionid" -> req.header("sessionid",it.value)
            }
        }
        if(uid.isNotEmpty()) req.header("x-uid",uid)
        if(slides) req.header("Authorization","Bearer $bearer")
        if(post!=null) req.post(post.toString().toRequestBody("application/json".toMediaType()))
        return client.newCall(req.build()).execute().use { response ->
            if(!response.isSuccessful) throw RainHttp(response.code)
            Cookie.parseAll(url,response.headers).forEach { cookies[it.name]=it }
            val data = JSONObject(response.peekBody(8L*1024*1024).string())
            if(path=="/api/v3/lesson/checkin") bearer=response.header("set-auth").orEmpty()
            data
        }
    }
    private fun image(url: String, qr: Boolean): Bitmap {
        val req = Request.Builder().url(rainMedia(url,qr)).build()
        return client.newCall(req).execute().use { response ->
            if(!response.isSuccessful) throw RainHttp(response.code)
            val bytes=response.peekBody(12L*1024*1024).bytes()
            val info=BitmapFactory.Options().apply { inJustDecodeBounds=true }
            BitmapFactory.decodeByteArray(bytes,0,bytes.size,info)
            require(info.outWidth in 1..16384 && info.outHeight in 1..16384)
            info.inJustDecodeBounds=false
            info.inSampleSize=1
            while(maxOf(info.outWidth,info.outHeight)/info.inSampleSize > 2400) info.inSampleSize*=2
            requireNotNull(BitmapFactory.decodeByteArray(bytes,0,bytes.size,info))
        }
    }
    fun qr(): Pair<Bitmap,String> {
        val data=get("/api/v3/user/login/pre-info").getJSONObject("data")
        return image(data.getString("qrImage"),true) to data.getString("token")
    }
    fun poll(token: String): Boolean {
        val result=get("/api/v3/user/login",jo("token" to token))
        if(result.optInt("code")==50001) return false
        require(result.getInt("code")==0)
        uid=get("/v/course_meta/user_info").getJSONObject("data").getJSONObject("user_profile").getString("user_id")
        require(uid.validId())
        return true
    }
    fun lessons()=rainLessons(get("/v/course_meta/learning_list/").getJSONArray("data"),
        get("/api/v3/classroom/on-lesson").getJSONObject("data").getJSONArray("onLessonClassrooms"))

    fun enter(lesson: RainLesson): String {
        val data=get("/api/v3/lesson/checkin",jo("source" to 91,"lessonId" to lesson.id,"joinIfNotIn" to false))
        require(data.getInt("code")==0 && bearer.isNotEmpty())
        lessonId=lesson.id
        return data.getJSONObject("data").getString("lessonToken")
    }
    fun listen(token: String, event: (JSONObject?) -> Unit) {
        socket=client.newWebSocket(Request.Builder().url("wss://$host/wsapp/").build(),object: WebSocketListener() {
            override fun onOpen(webSocket: WebSocket,response: Response) {
                webSocket.send(jo("op" to "hello","userid" to uid,"role" to "student",
                    "auth" to token,"lessonid" to lessonId).toString())
            }
            override fun onMessage(webSocket: WebSocket,text: String) {
                if(text.length<=2_000_000) runCatching { JSONObject(text) }.getOrNull()?.let(event)
            }
            override fun onFailure(webSocket: WebSocket,t: Throwable,response: Response?) = event(null)
            override fun onClosing(webSocket: WebSocket,code: Int,reason: String) {
                webSocket.close(1000,null)
                event(null)
            }
        })
    }
    fun fetch(id: String): RainDeck {
        require(id.validId())
        val data=get("/api/v3/lesson/presentation/fetch?presentation_id=$id",slides=true).getJSONObject("data")
        val slides=data.getJSONArray("slides")
        require(slides.length() in 1..1000)
        val urls=List(slides.length()) { i ->
            val item=slides.getJSONObject(i)
            listOf("coverAlt","cover","thumbnail").map { item.optString(it) }
                .firstOrNull { runCatching { rainMedia(it,false) }.isSuccess }.orEmpty()
        }
        val ratio=data.optInt("height",540).toFloat()/data.optInt("width",720).coerceAtLeast(1)
        return RainDeck("ykt-$host-$lessonId-$id",data.optString("title").ifBlank { "雨课堂课件" }.take(120),
            ratio.coerceIn(WIDE_PAGE_ASPECT_RANGE),urls)
    }
    fun cache(url: String, dir: File): String {
        val bmp=image(url,false)
        val file=File(File(dir,"media").apply { mkdirs() },"rain-${UUID.randomUUID()}.png")
        try {
            file.outputStream().use { check(bmp.compress(Bitmap.CompressFormat.PNG,100,it)) }
            return file.absolutePath
        } finally { bmp.recycle() }
    }
    fun close() {
        socket?.send(jo("op" to "leavelesson","lessonid" to lessonId).toString())
        socket?.close(1000,null)
        socket=null
        client.dispatcher.cancelAll()
        cookies.clear()
        bearer=""
        uid=""
    }
}

internal const val PRACTICE_TAG = "墨学离线试课-v1"

// A local example document. No RainClient, remote class ID, credentials or server URLs.
internal fun practiceNotebook(ctx: android.content.Context): Notebook {
    val temp = File.createTempFile("practice-", ".pdf", ctx.cacheDir)
    val slides = try {
        ctx.assets.open("rain-practice.pdf").use { input ->
            temp.outputStream().use { input.copyTo(it) }
        }
        NotebookFiles(ctx).importPdfPages(android.net.Uri.fromFile(temp))
    } finally { temp.delete() }
    return Notebook(title="离线试课 · 心形线",tags=listOf(PRACTICE_TAG),pageAspect=slides.pageAspect,
        pages=slides.pages.mapIndexed { i, p ->
            val layer = InkLayer("rain-$i", "课件", locked=true)
            p.copy(layers=listOf(layer, InkLayer("ink","批注")), images=p.images.map { it.copy(layerId=layer.id,z=-100f) })
        })
}

internal class RainRoom {
    var client by mutableStateOf<RainClient?>(null)
    var position by mutableStateOf<RainPosition?>(null)
    var deck by mutableStateOf<RainDeck?>(null)
    var status by mutableStateOf("")
    var retry by mutableIntStateOf(0)
    var practiceId by mutableStateOf<String?>(null)
        private set
    val practicing get() = practiceId != null
    val hasTeacher get() = client != null || practicing
    fun startPractice(book: Notebook) {
        require(PRACTICE_TAG in book.tags && book.pages.isNotEmpty())
        disconnect()
        practiceId=book.id
        position=rainPosition(jo("op" to "hello","presentation" to "practice","slideindex" to 1),null)
    }
    fun advancePractice(book: Notebook) {
        if(practiceId!=book.id || book.pages.isEmpty()) return
        val next=((position?.page ?: 0)+1) % book.pages.size
        position=rainPosition(jo("op" to "slide","slideindex" to next+1),position)
    }
    fun followTarget(book: Notebook,follow: Boolean,capturing: Boolean): String? {
        val target=position ?: return null
        if(!follow || capturing) return null
        if(practicing) {
            if(practiceId!=book.id) return null
        } else {
            val active=deck ?: return null
            if(active.tag !in book.tags || !active.tag.endsWith("-${target.presentation}")) return null
        }
        return book.pages.firstOrNull { p -> p.layers.any { it.id=="rain-${target.page}" } }?.id
    }
    fun disconnect() {
        client?.close()
        client=null
        practiceId=null
        position=null
        deck=null
        status=""
    }
}

@Composable
internal fun RainConnection(room: RainRoom,desk: StudyDesk,repo: NotebookViewModel,main: String,panel: StudyPanel,
                            onPractice: () -> Unit) {
    val ctx=LocalContext.current
    val scope=rememberCoroutineScope()
    DisposableEffect(room) { onDispose { room.disconnect() } }
    if(desk.rain) {
        var server by remember { mutableStateOf("主站") }
        var version by remember { mutableIntStateOf(0) }
        var qr by remember { mutableStateOf<Bitmap?>(null) }
        var message by remember { mutableStateOf("") }
        var live by remember { mutableStateOf<List<RainLesson>?>(null) }
        var confirmed by remember { mutableStateOf<RainLesson?>(null) }
        var loggingIn by remember { mutableStateOf(false) }
        var waiting by remember { mutableStateOf(false) }
        val api=remember(server,version) { RainClient(server) }
        DisposableEffect(api) { onDispose { if(room.client !== api) api.close() } }
        LaunchedEffect(api) {
            qr=null; live=null; confirmed=null; loggingIn=false
            message="正在获取登录二维码…"
            try {
                val (image,token)=withContext(Dispatchers.IO) { api.qr() }
                qr=image
                message="用微信扫码登录雨课堂，登录仅在本次使用期间有效。"
                withTimeout(120_000) { while(!withContext(Dispatchers.IO) { api.poll(token) }) delay(600) }
                qr=null
                loggingIn=true
                message="正在查找已选课程…"
            } catch(_: TimeoutCancellationException) { qr=null; message="二维码已过期，请刷新" }
            catch(e: CancellationException) { throw e }
            catch(e: Exception) {
                val stage=if(qr==null)"获取二维码" else "等待扫码"
                qr=null
                message="$stage · ${rainError(e)}"
            }
        }
        var refresh by remember { mutableIntStateOf(0) }
        LaunchedEffect(api,loggingIn,refresh) {
            if(!loggingIn) return@LaunchedEffect
            try {
                live=withContext(Dispatchers.IO) { api.lessons() }
                message=if(live.isNullOrEmpty()) "暂时没有进行中的已选课程" else "请选择正在上课的课程"
            } catch(e: CancellationException) { throw e }
            catch(_: Exception) { message="无法读取课程，请刷新或重新登录" }
        }
        AlertDialog(
            onDismissRequest={ desk.rain=false },
            modifier=Modifier.semantics { testTagsAsResourceId = true }.testTag("rain-classroom-dialog"),
            title={ Text("雨课堂") },
            text={
            Column(Modifier.verticalScroll(rememberScrollState()),horizontalAlignment=Alignment.CenterHorizontally) {
                if(!waiting && confirmed==null) Row(Modifier.horizontalScroll(rememberScrollState())) {
                    servers.keys.forEach { label -> DeskAction(label,server==label) { if(server!=label) { loggingIn=false; server=label } } }
                }
                val lesson=confirmed
                if(lesson==null) {
                    qr?.let { Image(it.asImageBitmap(),"微信扫码登录",Modifier.size(194.dp)) }
                    Text(message,Modifier.padding(vertical=10.dp),fontSize=14.sp)
                    if (BuildConfig.DEBUG) {
                        FilledTonalButton(
                            onClick = { desk.rain=false; onPractice() },
                            modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp).testTag("rain-offline-practice-btn"),
                        ) { Text("离线试课 · 免登录，不签到") }
                    }
                    live?.forEach { item -> FilledTonalButton({confirmed=item},Modifier.fillMaxWidth()) { Text(item.name) } }
                    TextButton({ if(loggingIn) refresh++ else version++ }) { Text(if(loggingIn)"刷新课程" else "刷新二维码") }
                    if(loggingIn) TextButton({ loggingIn=false; version++ }) { Text("重新登录") }
                } else {
                    Text("进入「${lesson.name}」会调用雨课堂入课签到接口，可能记录出勤。仅在实际上课且有权保存课件时继续。已查看的页面将保存在本机，圈题需确认后才会发送给 AI。")
                    Button(enabled=!waiting,onClick={
                        waiting=true
                        scope.launch {
                            try {
                                val token=withContext(Dispatchers.IO) { api.enter(lesson) }
                                if(!desk.rain || confirmed !== lesson) return@launch
                                room.disconnect()
                                room.client=api
                                desk.follow=true
                                room.status="等待老师展示课件"
                                api.listen(token) { data ->
                                    scope.launch {
                                        if(room.client !== api) return@launch
                                        if(data==null || data.optString("message")=="lesson finished") {
                                            room.disconnect()
                                            Toast.makeText(ctx,"课堂结束或连接断开，已缓存页面仍可用",Toast.LENGTH_LONG).show()
                                        } else rainPosition(data,room.position)?.let { room.position=it }
                                    }
                                }
                            } catch(e: CancellationException) { throw e }
                            catch(_: Exception) {
                                if(room.client===api) room.disconnect()
                                Toast.makeText(ctx,"入课失败，请检查课程权限或使用雨课堂完成验证",Toast.LENGTH_LONG).show()
                            } finally { desk.rain=false }
                        }
                    }) { Text(if(waiting)"连接中…" else "确认进入课堂") }
                    if(!waiting) TextButton({ confirmed=null }) { Text("返回课程") }
                }
            }
        }, confirmButton={ TextButton({ desk.rain=false }) { Text("取消") } })
    }
    if(room.hasTeacher) {
        LaunchedEffect(room.deck,room.position,room.practiceId,desk.id,desk.follow,panel.capture) {
            val showing=repo.notebooks.firstOrNull { it.id==desk.id } ?: return@LaunchedEffect
            room.followTarget(showing,desk.follow,panel.capture!=null)?.let { desk.pageId=it }
        }
    }
    val api=room.client ?: return
    val id=room.position?.presentation
    val deck=room.deck
    if(deck==null) {
        AlertDialog(onDismissRequest={room.disconnect()},title={Text("雨课堂")},text={Text(room.status)},
            dismissButton={TextButton({room.disconnect()}) { Text("退出课堂") }},
            confirmButton={ if(id!=null) TextButton({room.retry++}) { Text("重试") } })
    }
    LaunchedEffect(api,id,room.retry,desk.follow,panel.capture) {
        if(id==null || !desk.follow || panel.capture!=null || room.deck?.tag?.endsWith("-$id")==true) return@LaunchedEffect
        room.status="正在读取课件…"
        try {
            val next=withContext(Dispatchers.IO) { api.fetch(id) }
            var book=repo.notebooks.firstOrNull { next.tag in it.tags && it.deletedAt==0L && it.pages.size==next.urls.size }
            if(book?.id==main) {
                room.disconnect()
                Toast.makeText(ctx,"该课件已在主本打开，请换一本主笔记再入课",Toast.LENGTH_LONG).show()
                return@LaunchedEffect
            }
            if(book==null) {
                book=next.create()
                repo.saveNotes(listOf(book)+repo.notebooks)
            }
            desk.open(book)
            room.deck=next
            room.status=""
        } catch(e: CancellationException) { throw e }
        catch(_: Exception) {
            room.status="课件读取失败，请确认老师已开放课件"
            if(room.deck!=null) Toast.makeText(ctx,room.status,Toast.LENGTH_LONG).show()
        }
    }
    if(deck==null) return
    val book=repo.notebooks.firstOrNull { it.id==desk.id && deck.tag in it.tags } ?: return
    val page=book.pages.firstOrNull { it.id==desk.pageId } ?: book.pages.first()
    LaunchedEffect(deck,page.id,room.retry) {
        val layer=page.layers.firstOrNull { it.id.startsWith("rain-") }?.id ?: return@LaunchedEffect
        if(page.images.any { it.layerId==layer }) return@LaunchedEffect
        room.status="正在缓存本页…"
        try {
            val url=deck.urls[layer.removePrefix("rain-").toInt()]
            val path=withContext(Dispatchers.IO) { api.cache(url,ctx.filesDir) }
            val current=repo.notebooks.firstOrNull { it.id==book.id }?.pages?.firstOrNull { it.id==page.id } ?: return@LaunchedEffect
            val image=InkImage(path=path,x=0f,y=0f,width=1f,height=1f,layerId=layer,z=-100f)
            repo.replacePage(book.id,current.copy(images=listOf(image)+current.images),false)
            room.status=""
        } catch(e: CancellationException) { throw e }
        catch(_: Exception) { room.status="本页加载失败，点此重试" }
    }
}


