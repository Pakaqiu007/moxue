package com.allient.folio

import android.graphics.RectF
import android.graphics.Bitmap
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.*
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.zip.ZipOutputStream
import java.util.zip.ZipEntry

class LearningTest {
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun courseInkCacheIsLocalAndDropsErasedWriting() = runBlocking {
        val stroke = InkStroke(brush="Pen",color=0,width=2f,
            points=listOf(InkPoint(.1f,.2f,1f),InkPoint(.15f,.24f,1f)))
        val page = NotebookPage(strokes=listOf(stroke))
        val book = Notebook(title="笔迹样本",pages=listOf(page))
        val cache = InkSearchIndex.of(ctx)
        val empty = book.copy(pages=listOf(page.copy(strokes=emptyList())))
        try {
            cache.updateNotebook(book,"zh-CN",read={ "手写条件概率" }) {}
            CourseOcr(ctx).use { ocr ->
                assertEquals("手写条件概率",ocr.readNotebook(book) {}[page.id])
                assertTrue(ocr.readNotebook(empty) {}.isEmpty())
            }
        } finally {
            File(ctx.noBackupFilesDir,"ink-index/${book.id}.json").delete()
        }
    }

    @Test fun imageNotebookAndScannedPdfUseBundledChineseOcr() {
        val tmp = File.createTempFile("ocr",".pdf",ctx.cacheDir)
        val png = File.createTempFile("ocr",".png",File(ctx.filesDir,"media").apply { mkdirs() })
        val name = "ocr-"+System.nanoTime()
        val image = Bitmap.createBitmap(1000,500,Bitmap.Config.ARGB_8888)
        try {
            image.eraseColor(android.graphics.Color.WHITE)
            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { textSize=70f }
            android.graphics.Canvas(image).drawText("高等数学 定积分",80f,210f,paint)
            png.outputStream().use { image.compress(Bitmap.CompressFormat.PNG,100,it) }
            val pdf = android.graphics.pdf.PdfDocument()
            try {
                val page = pdf.startPage(android.graphics.pdf.PdfDocument.PageInfo.Builder(1000,500,1).create())
                page.canvas.drawBitmap(image,0f,0f,null)
                pdf.finishPage(page)
                tmp.outputStream().use { pdf.writeTo(it) }
            } finally { pdf.close() }
            val sheet = NotebookPage(images=listOf(InkImage(path=png.path,x=.05f,y=.1f,width=.9f,height=.28f)))
            val book = Notebook(title="图片笔记",pages=listOf(sheet))
            LearningStore(ctx,name).use { store ->
                val extracted = runBlocking { CourseOcr(ctx).use { it.readNotebook(book) {} } }
                val note = store.importNotebook(book,extracted)
                val pdf = store.importFile("扫描讲义.pdf",tmp)
                val found = store.search(listOf(note,pdf),"数学",false).items()
                assertEquals(2,found.size)
                assertEquals(sheet.id,found.single { it.getString("kind")=="note" }.getString("pageId"))
                for (hit in found) assertTrue(hit.getString("kind")+" OCR sample "+hit.getString("text"),
                    hit.getString("text").contains("积分"))
            }
        } finally { image.recycle();png.delete();tmp.delete();ctx.deleteDatabase(name) }
    }

    @Test fun courseErrorsDistinguishEmptyNotebookFromLimit() {
        val name = "empty-"+System.nanoTime()
        try {
            LearningStore(ctx,name).use { store ->
                fun cause(note: Notebook) = (runCatching { store.importNotebook(note) }.exceptionOrNull() as CourseImportError).hint
                assertTrue("空的" in cause(Notebook(title="新建")))
                val big = NotebookPage(texts=listOf(InkText(text="字".repeat(1_500_001))))
                assertTrue("150 万" in cause(Notebook(title="长文本",pages=listOf(big))))
                assertEquals(0,store.sources().getJSONArray("docs").length())
            }
        } finally { ctx.deleteDatabase(name) }
    }

    @Test fun courseSelectionVisibleAndNotebookCanProduceGuide() {
        val storage = NotebookStorage(ctx)
        val book = Notebook(title="课程回归样本",pages=listOf(NotebookPage(texts=listOf(InkText(text="电感电流不能突变。")))))
        storage.save(storage.load()+book)
        val db = LearningStore(ctx)
        val file = File.createTempFile("course",".txt",ctx.cacheDir)
        val fileId = db.importFile("本机样本.txt",file.apply { writeText("正弦波的周期") })
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                val ui = InstrumentationRegistry.getInstrumentation().uiAutomation
                fun launch(node:AccessibilityNodeInfo?): Boolean {
                    if (node == null) return false
                    if (node.text?.toString()?.contains("AI 课堂") == true) {
                        var v:AccessibilityNodeInfo? = node
                        while (v!=null) {
                            if (v.isClickable && v.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
                            v = v.parent
                        }
                    }
                    return (0 until node.childCount).any { launch(node.getChild(it)) }
                }
                for (i in 1..60) { if (launch(ui.rootInActiveWindow)) break; Thread.sleep(150) }
                fun web(v:android.view.View):android.webkit.WebView? = when(v) {
                    is android.webkit.WebView -> v
                    is android.view.ViewGroup -> (0 until v.childCount).firstNotNullOfOrNull { web(v.getChildAt(it)) }
                    else -> null
                }
                fun js(condition:String) {
                    repeat(60) {
                        val latch = CountDownLatch(1)
                        var value = ""
                        scenario.onActivity { a ->
                            val w = web(a.window.decorView)
                            if(w==null) latch.countDown()
                            else w.evaluateJavascript("(()=>{const one=s=>document.querySelector(s),btn=t=>Array.from(document.querySelectorAll('button')).find(b=>b.offsetWidth && b.textContent===t);return !!($condition)})()"){
                                value = it; latch.countDown()
                            }
                        }
                        if (latch.await(2,TimeUnit.SECONDS) && value=="true") return
                        Thread.sleep(130)
                    }
                    error("Course UI check failed: $condition")
                }
                js("one('#model')?.textContent && (one('#tab-sources').click(),true)")
                js("one('.documents input') && one('.documents').clientHeight >= 35")
                js("btn('＋ 关联我的笔记') && (btn('＋ 关联我的笔记').click(),true)")
                js("Array.from(document.querySelectorAll('.library .doc-row')).some(r=>r.textContent.includes('课程回归样本') && (r.querySelector('button').click(),true))")
                js("Array.from(document.querySelectorAll('.documents label')).some(r=>r.textContent.includes('课程回归样本') && r.querySelector('input').checked)")
                js("(one('#tab-studio').click(),true)")
                js("one('#pane-studio input') && (one('#pane-studio input').value='电感',one('#pane-studio input').dispatchEvent(new Event('input')),true)")
                js("Array.from(document.querySelectorAll('.studio-pill')).some(b=>b.textContent.includes('学习指南') && !b.disabled && (b.click(),true))")
                js("one('.library summary')?.textContent.includes('不能突变') && (btn('确认生成 · 学习指南').click(),true)")
                js("one('main .assistant:last-child')?.textContent.includes('不能突变')")
                // Fresh session objects force a native read from the private image directory.
                // No model calls or chat writes. Delete this test's picture and card only.
                val pictureId=java.util.UUID.randomUUID().toString().replace("-","")
                val title="WebView题图-"+System.nanoTime()
                val photoDir=File(ctx.noBackupFilesDir,"question-pictures")
                val fixture=Bitmap.createBitmap(300,160,Bitmap.Config.ARGB_8888)
                fixture.eraseColor(android.graphics.Color.WHITE)
                android.graphics.Canvas(fixture).drawText("x + 4 = 7",30f,80f,android.graphics.Paint().apply { textSize=40f })
                val photo=jo("id" to pictureId,"src" to fixture.forChat())
                try {
                    js("(receive({type:'init',profile:{},page:'p',sessions:[{page:'p',title:'图片',messages:["+
                        "{role:'user',attached:true,text:'请讲解这道题',pictureId:'$pictureId'},"+
                        "{role:'assistant',parts:[{text:'说明'}],question:'$title',tags:'移项'}]}]}),true)")
                    // Install the fixture after switching sessions, serialized with history cleanup.
                    runBlocking(historyIO) { QuestionPictures(photoDir).put(photo,setOf(pictureId)) }
                    js("Array.from(document.querySelectorAll('.assistant button')).some(b=>b.textContent==='收进错题卡'&&(b.click(),true))")
                    js("one('.library img')?.naturalWidth===300")
                    js("one('.library img')?.clientHeight>20 && (btn('保存错题卡').click(),true)")
                    js("btn('$title') && (btn('$title').click(),true)")
                    js("btn('显示答案') && one('#pane-deck img')?.clientHeight>20")
                } finally {
                    File(photoDir,"$pictureId.jpg").delete()
                    db.writableDatabase.delete("cards","title=?",arrayOf(title))
                }
            }
        } finally {
            for (doc in db.sources().getJSONArray("docs").items())
                if (doc.optString("refId")==book.id || doc.getString("id")==fileId)
                    db.handle(jo("type" to "forget","id" to doc.getString("id")))
            db.close()
            file.delete()
            storage.save(storage.load().filterNot { it.id==book.id })
        }
    }

    private class ScanTransport(private val block: ((String) -> Unit) -> Unit) : TeachingProvider {
        val stopped = CountDownLatch(1)
        override fun models() = emptyList<JSONObject>()
        override fun stop() = stopped.countDown()
        override fun stream(input: JSONObject, delta: (String) -> Unit) {
            assertTrue(input.getBoolean("textOnly"))
            assertEquals(1,input.getJSONArray("messages").length())
            block(delta)
        }
    }

    @Test fun scanChoosesOcrBoxesWithoutChatThinking() = runBlocking {
        val bitmap=Bitmap.createBitmap(960,400,Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(android.graphics.Color.WHITE)
        android.graphics.Canvas(bitmap).drawText("电功率等于电压乘电流",50f,130f,
            android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { textSize=60f })
        val jpeg=bitmap.forChat()
        val targets=locateTargets(jpeg)
        assertTrue(targets.isNotEmpty())
        val cfg=profileFor("DeepSeek").put("effort","high").put("tools",true)
        val remote=RemoteTeacher(cfg,InkVault(ctx))
        val transport=object:TeachingProvider {
            override fun models()=emptyList<JSONObject>()
            override fun stop()=Unit
            override fun stream(input:JSONObject,delta:(String)->Unit) {
                val body=remote.requestBody(input)
                assertEquals("disabled",body.getJSONObject("thinking").getString("type"))
                assertEquals("json_object",body.getJSONObject("response_format").getString("type"))
                assertFalse(body.has("tools")||body.has("reasoning_effort"))
                val parts=body.getJSONArray("messages").getJSONObject(1).getJSONArray("content")
                assertEquals(jpeg,parts.getJSONObject(1).getJSONObject("image_url").getString("url"))
                delta("""{"action":"create_study_covers","ids":[1,1]}""")
            }
        }
        val boxes=scanCovers(transport,jpeg,AtomicBoolean(),2000,targets)
        assertEquals(1,boxes.length())
        val rect=RectF(0f,0f,1f,1f)
        val result=StudyCrop(NotebookPage(),false,rect,rect).boxes(boxes,"ink").single()
        assertTrue(result.x>.23f && result.x+result.width>.5f)
        assertTrue(runCatching {coverResult("""{"action":"create_study_covers","ids":[0]}""",targets)}.isFailure)
        val chat=remote.requestBody(jo("system" to "chat","messages" to JSONArray().put(jo("role" to "user","content" to "test"))))
        assertFalse(chat.has("thinking"))
        assertEquals("high",chat.getString("reasoning_effort"))
        val original = jo("system" to "chat", "messages" to JSONArray().put(jo("role" to "user", "content" to "这是什么公式？")), "image" to jpeg)
        val snapshot = original.toString()
        val first = remote.requestBody(original)
        val second = remote.requestBody(original, stripThinkingParams = true)
        assertEquals(snapshot, original.toString())
        assertFalse(second.has("reasoning_effort") || second.has("thinking"))
        assertEquals(first.getJSONArray("messages").toString(), second.getJSONArray("messages").toString())
        val retryParts = second.getJSONArray("messages").getJSONObject(1).getJSONArray("content")
        assertEquals(2, retryParts.length())
        assertEquals("这是什么公式？", retryParts.getJSONObject(0).getString("text"))
        assertEquals(jpeg, retryParts.getJSONObject(1).getJSONObject("image_url").getString("url"))
    }

    @Test fun questionPhotoAndMemorySurviveReloadAndRespectDeletion() {
        val name="pictures-${System.nanoTime()}"
        val dir=File(ctx.noBackupFilesDir,name)
        val id="ab".repeat(16)
        val src=Bitmap.createBitmap(160,120,Bitmap.Config.ARGB_8888).forChat()
        try {
            val photos=QuestionPictures(dir)
            val session=JSONArray().put(jo("messages" to JSONArray().put(jo(
                "role" to "user","attached" to true,"pictureId" to id))))
            photos.put(jo("id" to id,"src" to src),photos.referenced(session))
            assertFalse(session.toString().contains("base64"))
            assertNull(photos.read("../invalid"))
            val original=QuestionPictures(dir).read(id)
            assertEquals(src,original)
            LearningStore(ctx,name).use { db ->
                val card=jo("question" to "求一元方程的解","problemType" to "解方程","mistake" to "移项未变号",
                    "tags" to "移项 · 等式性质","images" to JSONArray().put(jo("src" to original,"back" to false)))
                db.handle(jo("type" to "collect","card" to card))
            }
            photos.retain(emptySet())
            assertNull(photos.read(id))
            LearningStore(ctx,name).use { db ->
                val m=db.memories().single()
                assertEquals(listOf("移项","等式性质"),m.topics)
                assertEquals("解方程",m.problemType)
                assertEquals("移项未变号",m.mistake)
                val card=db.handle(jo("type" to "readCard","id" to m.cardId)).getJSONObject("card")
                assertEquals(src,card.getJSONArray("images").getJSONObject(0).getString("src"))
                db.handle(jo("type" to "grade","id" to m.cardId,"grade" to "Hard"))
                assertEquals(1,db.memories().single().progress?.reps)
                db.handle(jo("type" to "dropCard","id" to m.cardId))
                assertTrue(db.memories().isEmpty())
            }
        } finally { ctx.deleteDatabase(name);dir.deleteRecursively() }
    }

    @Test fun scanDialogTimeoutStopAndRetryOnSamePreview() {
        val ui = InstrumentationRegistry.getInstrumentation().uiAutomation
        fun find(node: AccessibilityNodeInfo?, label: String): AccessibilityNodeInfo? = when {
            node == null -> null
            node.text?.toString()?.startsWith(label) == true -> node
            else -> (0 until node.childCount).firstNotNullOfOrNull { find(node.getChild(it),label) }
        }
        fun waitFor(label: String, click: Boolean = false, timeout: Long = 8000) {
            val until = SystemClock.elapsedRealtime()+timeout
            while (SystemClock.elapsedRealtime() < until) {
                var node = find(ui.rootInActiveWindow,label)
                if (node != null && !click) return
                while (node != null) {
                    if (node.isEnabled && node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return
                    node = node.parent
                }
                Thread.sleep(200)
            }
            error("Missing scan state: $label")
        }
        val preview = ScanPreview(StudyCrop(NotebookPage(),false,RectF(0f,0f,1f,1f),RectF(0f,0f,1f,1f)),
            Bitmap.createBitmap(80,80,Bitmap.Config.ARGB_8888).forChat())
        val panel = StudyPanel()
        val release = CountDownLatch(1)
        val stalled = ScanTransport { release.await(90,TimeUnit.SECONDS) }
        val partial = ScanTransport { emit -> emit("{");release.await(15,TimeUnit.SECONDS) }
        val success = ScanTransport { emit ->
            emit("""{"action":"create_study_covers","boxes":[{"x":0.1,"y":0.2,"width":0.2,"height":0.1}]}""")
        }
        val attempts = java.util.ArrayDeque(listOf(stalled,partial,success))
        val applied = CountDownLatch(1)
        panel.scan = preview
        panel.applyCovers = { crop, boxes, start ->
            assertSame(preview.target,crop)
            assertTrue(start)
            assertEquals(1,crop.boxes(boxes,"ink").size)
            applied.countDown()
            "完成"
        }
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    activity.setContent {
                        panel.scan?.let { ScanPrompt(panel,it,"本机样本",{},attempts::removeFirst) }
                    }
                }
                waitFor("发送并自动遮挡",click=true)
                waitFor("等待模型返回")
                assertTrue(stalled.stopped.await(68,TimeUnit.SECONDS))
                waitFor("等待模型超过 60 秒")
                waitFor("重新发送",click=true)
                waitFor("正在接收遮挡位置")
                waitFor("停止",click=true)
                waitFor("已停止，未添加遮挡")
                assertTrue(partial.stopped.await(2,TimeUnit.SECONDS))
                assertEquals(1L,applied.count)
                waitFor("重新发送",click=true)
                assertTrue(applied.await(5,TimeUnit.SECONDS))
                scenario.onActivity { assertNull(panel.scan) }
                val page=Bitmap.createBitmap(960,400,Bitmap.Config.ARGB_8888)
                page.eraseColor(android.graphics.Color.WHITE)
                android.graphics.Canvas(page).drawText("电功率等于电压乘电流",50f,140f,
                    android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { textSize=56f })
                val offline=preview.copy(jpeg=page.forChat())
                val recovered=CountDownLatch(1)
                val attempted=AtomicBoolean()
                attempts.add(ScanTransport { attempted.set(true);throw java.io.IOException() })
                scenario.onActivity {
                    panel.applyCovers={crop,boxes,start->
                        if(start && crop===offline.target && crop.boxes(boxes,"ink").isNotEmpty()) recovered.countDown()
                        "完成"
                    }
                    panel.scan=offline
                }
                waitFor("发送并自动遮挡",click=true)
                assertTrue(recovered.await(8,TimeUnit.SECONDS))
                assertTrue(attempted.get())
                scenario.onActivity { assertNull(panel.scan) }
            }
        } finally { release.countDown() }
    }

    @Test fun scanTimeoutDoesNotWaitForBlockedReadAndRetryWorks() = runBlocking {
        val release = CountDownLatch(1)
        val started = CountDownLatch(1)
        val received = AtomicBoolean()
        val blocked = ScanTransport { emit ->
            started.countDown()
            release.await(8,TimeUnit.SECONDS)
            emit("late")
        }
        try {
            val start = android.os.SystemClock.elapsedRealtime()
            val result = runCatching { scanCovers(blocked,"sample",received,500) }
            assertTrue(result.exceptionOrNull() is TimeoutCancellationException)
            assertEquals(0L,started.count)
            assertTrue(android.os.SystemClock.elapsedRealtime()-start < 3000)
            assertTrue(blocked.stopped.await(2,TimeUnit.SECONDS))
            assertFalse(received.get())
            val retry = ScanTransport { emit ->
                emit("""{"action":"create_study_covers","boxes":[""")
                emit("""{"x":0.3,"y":0.2,"width":0.2,"height":0.1}]}""")
            }
            assertEquals(1,scanCovers(retry,"sample",received,2000).length())
            assertTrue(received.get())
        } finally { release.countDown() }
    }

    @Test fun scanStopAfterPartialResponseDiscardsLateResult() = runBlocking {
        val release = CountDownLatch(1)
        val started = CompletableDeferred<Unit>()
        val finished = CountDownLatch(1)
        val received = AtomicBoolean()
        val blocked = ScanTransport { emit ->
            emit("""{"action":"create_study_covers","boxes":[""")
            started.complete(Unit)
            try {
                release.await(8,TimeUnit.SECONDS)
                emit("]}")
            } finally { finished.countDown() }
        }
        var applied = false
        val job = launch { scanCovers(blocked,"sample",received); applied = true }
        try {
            withTimeout(3000) { started.await() }
            assertTrue(received.get())
            withTimeout(2000) { job.cancelAndJoin() }
            assertTrue(blocked.stopped.await(2,TimeUnit.SECONDS))
        } finally { release.countDown() }
        assertTrue(finished.await(2,TimeUnit.SECONDS))
        assertFalse(applied)
    }

    @Test fun incompleteOrInvalidScanNeverApplies() = runBlocking {
        for (payload in listOf("","not-json","""{"action":"other","boxes":[]}""")) {
            val bad = ScanTransport { it(payload) }
            assertTrue(runCatching { scanCovers(bad,"sample",AtomicBoolean(),2000) }.exceptionOrNull() is ModelFailure)
        }
    }

    @Test fun scanStopsAtFinalChoiceEvenIfConnectionStaysOpen() {
        val provider = RemoteTeacher(profileFor("兼容接口"),InkVault(ctx))
        val result = jo("action" to "create_study_covers","boxes" to JSONArray())
        val choice = jo("delta" to jo("content" to result.toString()),"finish_reason" to "stop")
        val line = "data: " + jo("choices" to JSONArray().put(choice))
        val reader = object : java.io.BufferedReader(java.io.StringReader("")) {
            var sent = false
            override fun readLine(): String {
                if (sent) throw java.net.SocketTimeoutException("unexpected read after final choice")
                sent = true
                return line
            }
        }
        val output = StringBuilder()
        provider.readEvents(reader) { output.append(it) }
        assertEquals(0,coverResult(output.toString()).length())
    }

    @Test fun upgradeV1KeepsFilesIndexAndCards() {
        val name = "upgrade-" + System.nanoTime()
        try {
            ctx.openOrCreateDatabase(name, 0, null).use { db ->
                db.execSQL("CREATE TABLE docs(id TEXT PRIMARY KEY,name TEXT,pages INTEGER)")
                db.execSQL("CREATE VIRTUAL TABLE passages USING fts4(doc,location,body,terms,notindexed=doc,notindexed=location,notindexed=body)")
                db.execSQL("CREATE TABLE cards(id TEXT PRIMARY KEY,title TEXT,tags TEXT,payload TEXT,schedule TEXT)")
                db.execSQL("INSERT INTO docs VALUES('old','讲义',1)")
                db.execSQL("INSERT INTO passages VALUES('old','正文','微积分','微积 积分')")
                db.execSQL("INSERT INTO cards VALUES('card','题目','','{}','')")
                db.version = 1
            }
            LearningStore(ctx,name).use { store ->
                assertEquals(3, store.readableDatabase.version)
                assertEquals("file", store.search(listOf("old"),"积分",false).getJSONObject(0).getString("kind"))
                assertEquals("微积分", store.readPassage("old","正文")!!.getString("text"))
                assertEquals(1, store.handle(jo("type" to "deck")).getJSONArray("cards").length())
            }
        } finally { ctx.deleteDatabase(name) }
    }

    @Test fun syncSpacesAndStablePageIdentity() {
        val name = "sync-" + System.nanoTime()
        val p = NotebookPage(outline="电路",texts=listOf(InkText(text="基尔霍夫")),blocks=listOf(InkBlock(kind="note",text="节点")))
        val note = Notebook(title="笔记",pages=listOf(NotebookPage(),p))
        try {
            val id = LearningStore(ctx,name).use { store ->
                val id = store.importNotebook(note,mapOf(p.id to "手写电压"))
                val row = store.readPassage(id,"第 2 页")!!
                assertEquals(p.id,row.getString("pageId"))
                assertEquals(1,row.getInt("pageIndex"))
                for (word in listOf("电路","基尔霍夫","节点","手写电压")) assertTrue(word in row.getString("text"))
                store.handle(jo("type" to "saveSpace","name" to "电路","ids" to JSONArray().put(id)))
                assertEquals(id,store.importNotebook(note.copy(pages=listOf(p.copy(outline="同步内容"),NotebookPage(outline="新页")))))
                assertEquals(1,store.sources().getJSONArray("docs").length())
                assertEquals(0,store.search(listOf(id),"电压",false).length())
                assertEquals(p.id,store.readPassage(id,"第 1 页")!!.getString("pageId"))
                assertEquals("libraryError",store.handle(row.put("type","readPassage").put("ticket","t")).getString("type"))
                id
            }
            LearningStore(ctx,name).use { store ->
                val space = store.sources().getJSONArray("spaces").getJSONObject(0)
                assertEquals(id,space.getJSONArray("ids").getString(0))
                assertEquals(0, store.handle(space.put("type","dropSpace")).getJSONArray("spaces").length())
                assertNotNull(store.readPassage(id,"第 1 页"))
                assertEquals(id,store.importNotebook(note.copy(pages=listOf(NotebookPage()))))
                assertNull(store.readPassage(id,"第 1 页"))
            }
        } finally { ctx.deleteDatabase(name) }
    }

    @Test fun rareTermsAndBoundaries() {
        val name = "rank-" + System.nanoTime()
        try {
            LearningStore(ctx,name).use { store ->
                val pages = List(8){NotebookPage(texts=listOf(InkText(text="系统")))} +
                    NotebookPage(texts=listOf(InkText(text="相位")))
                val id = store.importNotebook(Notebook(title="自动控制",pages=pages))
                assertEquals(8,store.search(listOf(id),"系统 相位",false).getJSONObject(0).getInt("pageIndex"))
                val body = "甲".repeat(810)+"？"+"乙".repeat(240)
                val second = store.importNotebook(Notebook(title="测试",pages=listOf(NotebookPage(texts=listOf(InkText(text=body))))))
                assertTrue(store.readPassage(second,"第 1 页 · 段 1")!!.getString("text").endsWith("？"))
                assertEquals(2,store.search(listOf(id,second),"系统 乙乙",false).items().take(2).map { it.getString("docId") }.distinct().size)
            }
        } finally { ctx.deleteDatabase(name) }
    }

    @Test fun speakerCleansLabelsAndCitations() {
        assertEquals("积分 x²",StudySpeaker.clean("主播 A：**积分**  x² [1][12]"))
        assertEquals("检查条件",StudySpeaker.clean("导师 B: 检查条件 [2]"))
    }

    @Test fun offlineVoiceOrExplicitUnavailable() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val finished = java.util.concurrent.CountDownLatch(1)
        lateinit var speaker: StudySpeaker
        var status = ""
        inst.runOnMainSync {
            speaker = StudySpeaker(ctx) { ticket, message ->
                if (ticket == "offline") {
                    status = if (message.isEmpty()) "synthesized" else message
                    finished.countDown()
                }
            }
            speaker.play("offline","复习 [1]",true,1.25)
        }
        try {
            assertTrue(finished.await(15,java.util.concurrent.TimeUnit.SECONDS))
            assertTrue(status == "synthesized" || status.contains("未找到中文离线语音"))
            inst.sendStatus(2,android.os.Bundle().apply { putString("stream","\nOffline TTS · $status\n") })
        } finally {
            inst.runOnMainSync { speaker.close() }
        }
    }

    @Test fun scanCoordinatesAndLimits() {
        val crop=StudyCrop(NotebookPage(),false,RectF(.2f,.3f,.8f,.7f),RectF(0f,0f,1f,1f))
        val data=coverResult("""{"action":"create_study_covers","boxes":[{"x":0.5,"y":0.25,"width":0.2,"height":0.1}]}""")
        val box=crop.boxes(data,"ink").single()
        assertEquals(.5f,box.x,.001f)
        assertEquals(.4f,box.y,.001f)
        assertEquals(.12f,box.width,.001f)
        assertEquals(.04f,box.height,.001f)
        assertEquals(InkBlock.Cover,box.kind)
        assertTrue(runCatching{coverResult("""{"action":"other","boxes":[]}""")}.isFailure)
        data.getJSONObject(0).put("width",.9)
        assertTrue(runCatching{crop.boxes(data,"ink")}.isFailure)
    }

    @Test fun documentsAndDeckSurviveRestart() {
        val name="test-learning-"+System.nanoTime()
        val tmp=File.createTempFile("study",".tmp",ctx.cacheDir)
        try {
            LearningStore(ctx,name).use { store ->
                tmp.writeText("普通段落".repeat(31000)+"曲线积分与格林公式")
                store.importFile("课本.txt",tmp)
                PDFBoxResourceLoader.init(ctx)
                PDDocument().use { doc ->
                    for(line in listOf("Limit","Integral")){
                        val page=PDPage()
                        doc.addPage(page)
                        PDPageContentStream(doc,page).use {
                            it.beginText();it.setFont(PDType1Font.HELVETICA,12f)
                            it.newLineAtOffset(30f,100f);it.showText(line);it.endText()
                        }
                    }
                    doc.save(tmp)
                }
                store.importFile("Calculus.pdf",tmp)
                ZipOutputStream(tmp.outputStream()).use { zip ->
                    fun part(path:String,s:String){
                        zip.putNextEntry(ZipEntry(path));zip.write(s.toByteArray());zip.closeEntry()
                    }
                    part("ppt/_rels/presentation.xml.rels","""<Relationship Id="r1" Target="slides/slide4.xml"/>""")
                    part("ppt/presentation.xml","""<sldId xmlns:r="urn:test" id="33" r:id="r1"/>""")
                    part("ppt/slides/slide4.xml","<p><t>积分中值定理</t></p>")
                }
                store.importFile("讲义.pptx",tmp)
                store.handle(jo("type" to "collect","card" to jo("question" to "公式","answer" to "解答")))
            }
            LearningStore(ctx,name).use { store ->
                val ids=store.sources().getJSONArray("docs").items().map{it.getString("id")}
                assertEquals(3,ids.size)
                assertEquals("第 2 页",store.search(ids,"Integral",false).getJSONObject(0).getString("location"))
                assertEquals(2,store.search(ids,"积分",false).length())
                assertEquals(0,store.search(ids.take(1),"格林公式",false).length())
                assertTrue(store.search(ids,"格林公式怎么用",false).length()>0)
                assertTrue(store.search(ids,"",true).length()>=3)
                store.handle(jo("type" to "forget","id" to ids.last()))
                assertEquals(0,store.search(ids,"格林公式",false).length())
                fun cards()=store.handle(jo("type" to "deck")).getJSONArray("cards")
                val id=cards().getJSONObject(0).getString("id")
                assertEquals("解答",store.handle(jo("type" to "readCard","id" to id)).getJSONObject("card").getString("answer"))
                store.handle(jo("type" to "grade","id" to id,"grade" to "Good"))
                assertEquals(1,cards().getJSONObject(0).getInt("days"))
                store.handle(jo("type" to "dropCard","id" to id))
                assertEquals(0,cards().length())
            }
        } finally { tmp.delete();ctx.deleteDatabase(name) }
    }
}
