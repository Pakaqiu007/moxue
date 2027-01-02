package com.allient.folio

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.CRC32
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** Real APK classroom, bridge and SQLite. Only the two practice responses and a pen outcome are fixtures. */
@RunWith(AndroidJUnit4::class)
class DeckClassroomFlowTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val target get() = inst.targetContext
    private lateinit var storage: IsolatedStorage
    private lateinit var evidence: File
    private lateinit var scenario: ActivityScenario<MainActivity>
    private val calls = AtomicInteger()
    private val confirmed = AtomicBoolean()
    private val isolatedCoach = AtomicBoolean()
    private val unexpectedTutor = AtomicBoolean()
    private val frames = mutableSetOf<Long>()

    // StudyRoom opens LearningStore(ctx.applicationContext) and reads history from ctx.filesDir.
    // Give both paths the same lifetime across two independent activities, including backup markers.
    private class IsolatedStorage(base: Context, val root: File) : ContextWrapper(base) {
        private val prefs = ConcurrentHashMap.newKeySet<String>()
        override fun getApplicationContext(): Context = this
        override fun getFilesDir() = root
        override fun getNoBackupFilesDir() = root
        override fun getDatabasePath(name: String): File {
            check(name == File(name).name && name !in listOf("", ".", ".."))
            return File(root, name)
        }
        override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?) =
            SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name), factory)
        override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?,
                                          handler: DatabaseErrorHandler?) =
            SQLiteDatabase.openDatabase(getDatabasePath(name).path, factory, SQLiteDatabase.CREATE_IF_NECESSARY, handler)
        override fun getSharedPreferences(name: String, mode: Int) =
            super.getSharedPreferences("${root.name}-$name".also { prefs.add(it) }, mode)

        fun dispose() {
            for (name in prefs) baseContext.deleteSharedPreferences(name)
            check(root.deleteRecursively())
        }

        fun forActivity(activity: MainActivity) = object : ContextWrapper(activity) {
            override fun getApplicationContext(): Context = this@IsolatedStorage
            override fun getFilesDir() = root
            override fun getNoBackupFilesDir() = root
        }
    }

    private fun web(view: View): WebView? = when (view) {
        is WebView -> view.takeIf { it.isShown && it.url == "https://classroom.invalid/index.html" }
        is ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { web(view.getChildAt(it)) }
        else -> null
    }

    // Poll for the target before acting. A click returns true immediately, never repeat a submitted action.
    // Return only a boolean to instrumentation, never a bridge message or the contents of a page.
    private fun js(step: String, condition: String) {
        val script = """
            (()=>{
              const one=(s,r=document)=>r?.querySelector(s), all=(s,r=document)=>Array.from(r?.querySelectorAll(s)||[]);
              const deck=one('#pane-deck'), dialog=one('dialog.library[open]'), review=one('.review-box',deck);
              const rows=all('.deck-item',deck), items=all('.paper-item',deck), has=(e,t)=>e?.textContent.includes(t);
              const button=(t,r=dialog||deck)=>all('button',r).find(b=>b.offsetWidth&&b.textContent===t);
              const tap=e=>{
                if(!e?.offsetWidth||!e.offsetHeight||e.disabled)return false;
                e.scrollIntoView({block:'nearest'});e.click();return true;
              };
              const set=(e,v)=>{
                if(!e||e.disabled)return false;
                e.value=v;if(e.value!==v)return false;
                e.dispatchEvent(new Event(e.tagName==='SELECT'?'change':'input',{bubbles:true}));return true;
              };
              const fill=fields=>!!dialog&&Object.entries(fields).every(([key,v])=>set(one('[aria-label="'+key+'"]',dialog),v));
              const pick=t=>one('input',all('.deck-picks label',dialog).find(e=>has(e,t))||null);
              if(window.deckBlocked)return null;
              return !!($condition);
            })()
        """.trimIndent()
        val deadline = SystemClock.uptimeMillis() + 15000
        do {
            val done = CountDownLatch(1)
            var result: String? = "false"
            scenario.onActivity { activity ->
                val view = web(activity.window.decorView)
                if (view == null) done.countDown() else {
                    check(view.settings.blockNetworkLoads && !view.settings.allowFileAccess && !view.settings.allowContentAccess)
                    view.evaluateJavascript(script) { result = it; done.countDown() }
                }
            }
            check(done.await(5, TimeUnit.SECONDS)) { "WebView callback timeout at $step" }
            if (result == "true") return
            check(result == "false") { "WebView script failed or unexpected bridge call at $step" }
            Thread.sleep(100)
        } while (SystemClock.uptimeMillis() < deadline)
        error("Classroom did not reach $step")
    }

    private fun tap(text: String, root: String = "dialog||deck") =
        js(text, "tap(button(${JSONObject.quote(text)},$root))")

    private fun shot(name: String, anchor: String) {
        js(name, "($anchor)?.offsetHeight>0 && (($anchor).scrollIntoView({block:'center'}),true)")
        val ready = CountDownLatch(1)
        val bounds = Rect()
        scenario.onActivity { activity ->
            val view = requireNotNull(web(activity.window.decorView))
            view.postVisualStateCallback(1L, object : WebView.VisualStateCallback() {
                override fun onComplete(requestId: Long) {
                    view.postOnAnimation { view.postOnAnimation { ready.countDown() } }
                }
            })
        }
        check(ready.await(8, TimeUnit.SECONDS)) { "No rendered frame for $name" }
        inst.waitForIdleSync()
        scenario.onActivity { activity ->
            val view = requireNotNull(web(activity.window.decorView))
            check(view.hasWindowFocus() && view.getGlobalVisibleRect(bounds))
        }
        val file = File(evidence, "$name.png")
        val screen = requireNotNull(inst.uiAutomation.takeScreenshot())
        try {
            val frame = Bitmap.createBitmap(screen, bounds.left, bounds.top, bounds.width(), bounds.height())
            try {
                check(file.createNewFile())
                file.outputStream().use { check(frame.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally { if (frame !== screen) frame.recycle() }
        } finally { screen.recycle() }
        val checksum = CRC32().apply { update(file.readBytes()) }.value
        check(frames.add(checksum)) { "Repeated WebView frame at $name" }
        val png = requireNotNull(BitmapFactory.decodeFile(file.path))
        try {
            check(png.width == bounds.width() && png.height == bounds.height())
            val colors = mutableSetOf<Int>()
            for (y in 0 until png.height step 9) for (x in 0 until png.width step 9) colors.add(png.getPixel(x, y))
            check(colors.size > 12) { "Empty WebView image at $name" }
        } finally { png.recycle() }
    }

    private fun classroom(action: (StudyPanel) -> Unit) {
        isolatedCoach.set(false)
        val panel = StudyPanel(home = true).apply { show() }
        ActivityScenario.launch(MainActivity::class.java).use { activity ->
            scenario = activity
            activity.onActivity { a ->
                val repo = ViewModelProvider(a)[NotebookViewModel::class.java]
                val context = storage.forActivity(a)
                a.setContent {
                    if (!repo.loading) CompositionLocalProvider(LocalContext provides context) {
                        StudyRoom(panel, repo = repo) { _, _ -> }
                    }
                }
            }
            js("native init", "one('#model')?.textContent && window.InkHost")
            check(isolatedCoach.get()) { "StudyRoom did not use the isolated application context" }
            // Forward deck messages unchanged to the actual native listener. Fail closed on ask,
            // attachments, settings, note writes or any other unexpected action.
            js("offline bridge guard", """
                (()=>{
                  const host=window.InkHost, send=host.postMessage.bind(host);
                  const allowed=new Set(['collect','deckIndex','deckDetail','deckEdit','deckLog',
                    'deckSavePaper','deckGetPaper','deckPreview','deckGenerate','coachLoad','coachAnalyze']);
                  const forward=raw=>{
                    if(!allowed.has(JSON.parse(raw).type)){window.deckBlocked=true;return}
                    send(raw);
                  };
                  return (Reflect.set(host,'postMessage',forward)&&window.InkHost.postMessage===forward) ||
                    (Reflect.set(window,'InkHost',{postMessage:forward})&&window.InkHost.postMessage===forward);
                })()
            """.trimIndent())
            js("deck tab", "tap(one('#tab-deck'))")
            action(panel)
            js("offline finish", "!window.deckBlocked")
        }
    }

    private val scope = "高等数学 · 微分学"
    private val stems = listOf("求复合函数", "求抛物线")
    private val topics = listOf("链式法则", "切线斜率")
    private val mistakes = listOf("漏乘内导数", "代入点错误")
    private val variants = listOf(
        PracticeItem("求正弦复合函数 sin(5x) 在原点的导数。", "观察正弦函数的内层系数。", "使用链式法则，原点处导数为五。"),
        PracticeItem("求曲线 y = x³ 在横坐标为二处的切线斜率。", "写出曲线的导函数。", "先求导再代入，切线斜率为十二。"),
    )

    private fun replay() = CoachTransport { system, input, jpeg ->
        val i = calls.getAndIncrement()
        check(confirmed.get() && i in variants.indices && system == CoachProtocol.PRACTICE && jpeg == null)
        val labels = JSONObject(input)
        check(labels.length() == 4 && labels.getString("topic") == "$scope · ${topics[i]}" && labels.getInt("count") == 1)
        check(labels.getJSONArray("problemTypes").toString() == JSONArray().put("计算题").toString())
        check(labels.getJSONArray("mistakeTags").toString() == JSONArray().put(mistakes[i]).toString())
        val item = variants[i]
        jo("items" to JSONArray().put(jo("question" to item.question, "hint" to item.hint,
            "explanation" to item.explanation))).toString()
    }

    private fun collectAndEdit() {
        fun add(n: Int, subject: String, section: String, source: String, question: String, answer: String,
                topic: String, cause: String) {
            tap(if (n == 1) "手动记错题" else "＋ 记错题")
            val fields = jo("题目" to question, "科目" to subject, "板块" to section, "来源" to source,
                "知识点" to topic, "题型" to "计算题", "错因标签" to cause, "错因说明" to "本机复盘记录$source",
                "参考答案与解析" to answer)
            js("fill card $n", "fill($fields)")
            tap("保存错题卡")
            // A legacy deck acknowledgement precedes the full deckIndex with source and category.
            js("indexed card $n", "!dialog && rows.length===$n && rows.some(r=>has(r,'$source')&&has(r,'$section'))")
        }
        add(1, "高等数学", "微分学", "随堂练习甲", "求复合函数 sin(3x) 在原点的导数。", "内层导数为三，故原点处导数为三。", "复合求导", "漏项")
        add(2, "高等数学", "微分学", "随堂练习乙", "求抛物线 y = x² 在横坐标为二处的切线斜率。", "导函数为两倍自变量，切线斜率为四。", topics[1], mistakes[1])
        add(3, "高等数学", "积分学", "单元练习丙", "求正弦函数在零到圆周率之间的定积分。", "取负余弦作原函数，积分为二。", "定积分", "上下限错误")
        add(4, "线性代数", "矩阵", "期末练习丁", "三阶单位矩阵的秩是多少？", "三行线性无关，秩为三。", "矩阵秩", "漏算主元")
        filter()
        js("search by source", "set(one('.hub-search',deck),'随堂练习甲')")
        js("one search result", "rows.length===1 && has(rows[0],'求复合函数') && tap(one('.topic',rows[0]))")
        js("front only", "has(review,'随堂练习甲') && !has(review,'本机复盘') && !has(review,'内层导数为三')")
        tap("编辑归类", "review")
        js("edit metadata", "fill({'来源':'期中自测甲','知识点':'链式法则','错因标签':'漏乘内导数'})")
        tap("保存修改")
        js("returned to edited card", "!dialog && has(review,'期中自测甲')")
        tap("← 返回错题集", "review")
        js("updated index", "rows.length===4 && rows.some(r=>has(r,'期中自测甲')&&has(r,'链式法则'))")
        js("reopen edited card", "tap(one('.topic',rows.find(r=>has(r,'期中自测甲'))||null))")
        js("edit timeline", "has(review,'期中自测甲') && tap(one('.deck-history summary',review))")
        js("edit event", "has(one('.deck-history',review),'修订资料')")
        tap("← 返回错题集", "review")
        filter()
        shot("01-filtered", "rows[0]")
    }

    private fun filter() {
        tap("高等数学 3")
        js("subject", "rows.length===3 && rows.every(r=>has(r,'高等数学'))")
        js("section", """set(one('select[aria-label="板块"]',deck),'微分学')""")
        js("filtered pair", "rows.length===2 && rows.every(r=>has(r,'$scope'))")
    }

    private fun selectPair() {
        tap("按当前范围组卷")
        tap("清空", "dialog")
        js("empty selection", "has(dialog,'已选 0 道') && button('原题组卷',dialog)?.disabled")
        // Preserve the user's selection order even when ranking changes after grading.
        for (stem in stems) js("pick $stem", "tap(pick('$stem'))")
        js("selected pair", "has(dialog,'已选 2 道') && all('.deck-picks input:checked',dialog).length===2")
    }

    private fun paper(done: Int) = js("paper progress $done",
        "items.length===2 && all('.paper-draft',deck).length===2 && has(deck,'已评 $done / 2')")

    private fun originals() {
        selectPair()
        tap("原题组卷", "dialog")
        paper(0)
        js("original order", "has(items[0],'求复合函数') && has(items[1],'求抛物线') && !has(deck,'本机复盘') && !one('.coach-exp-box',deck)")
        for ((i, grade) in listOf("困难", "掌握").withIndex()) {
            val answer = listOf("内层导数为三", "切线斜率为四")[i]
            js("draft $i", "set(one('textarea',items[$i]),'仅本次草稿：${if (i == 0) "三" else "四"}')")
            tap("查看解析", "items[$i]")
            js("solution $i", "has(items[$i],'$answer') && !one('.coach-exp-box',items[${1-i}])")
            tap(grade, "items[$i]")
            paper(i + 1)
            js("self grade $i", "has(items[$i],'上次自评 · $grade')")
            if (i == 0) shot("02-first-grade", "one('.coach-exp-box',items[0])")
            tap("隐藏解析", "items[$i]")
        }
        tap("错题复习")
        js("retained filters", "rows.length===2 && rows.every(r=>has(r,'$scope'))")
        check(calls.get() == 0)
    }

    private fun LearningStore.request(type: String, id: String = "") =
        handle(jo("type" to type, "id" to id)).also { check(it.getBoolean("ok")) { type } }

    private fun LearningStore.savedPaper(mode: String): JSONObject {
        val summary = request("deckIndex").getJSONArray("papers").items().single { it.getString("mode") == mode }
        return request("deckGetPaper", summary.getString("id")).getJSONObject("paper")
    }

    private fun variations(panel: StudyPanel) {
        selectPair()
        tap("AI 变式卷", "dialog")
        js("preview count", """has(dialog,'共 2 次模型请求') && one('select[aria-label="变式题数"]',dialog)?.value==='2'""")
        for (i in topics.indices) {
            val label = "1 题 · $scope · ${topics[i]} / 题型 计算题 / 错因标签 ${mistakes[i]}"
            js("approved label $i", "all('.coach-confirm-box p',dialog)[$i]?.textContent==='$label'")
        }
        js("labels only", "!['求复合函数','求抛物线','本机复盘','期中自测甲','随堂练习乙'].some(x=>has(dialog,x))")
        shot("03-confirm", "one('.coach-confirm-box',dialog)")
        check(calls.get() == 0)
        confirmed.set(true)
        tap("确认生成并保存", "dialog")
        paper(0)
        confirmed.set(false)
        assertEquals(2, calls.get())
        js("variant order", "has(items[0],'求正弦复合函数') && has(items[1],'求曲线') && !has(deck,'原点处导数为五') && !has(deck,'斜率为十二')")
        tap("查看提示", "items[0]")
        js("hint only", "has(items[0],'观察正弦函数的内层系数') && !one('.coach-exp-box',deck) && !one('.coach-hint-box',items[1])")
        shot("04-variant-hint", "items[0]")
        tap("查看解析", "items[0]")
        js("variant solution", "has(items[0],'原点处导数为五') && !has(deck,'斜率为十二')")
        tap("轻松", "items[0]")
        paper(1)

        // Exercise the native outcome path without opening a notebook or touching the global practice shelf.
        val practice = UUID.randomUUID().toString()
        LearningStore(storage).use { db ->
            val ai = db.savedPaper("ai")
            val second = ai.getJSONArray("items").getJSONObject(1)
            db.bindPractice(practice, second.getString("cardId"), ai.getString("id"), 1)
        }
        val outcome = PracticeOutcome(practice, "needs_review", "合成检查记录", checked = true)
        scenario.onActivity { panel.pendingPracticeOutcome = outcome }
        paper(2)
        tap("查看解析", "items[1]")
        js("checked grade", "has(items[1],'手写检查 · 再来') && has(items[1],'斜率为十二')")
        LearningStore(storage).use { check(!it.recordPractice(outcome)) }
    }

    private fun verifyStorage() = LearningStore(storage).use { db ->
        val index = db.request("deckIndex")
        val cards = index.getJSONArray("cards").items()
        assertEquals(4, cards.size)
        assertEquals(2, index.getJSONArray("papers").length())
        val ids = listOf("期中自测甲", "随堂练习乙").map { source ->
            cards.single { it.getString("source") == source }.getString("id")
        }
        for (card in cards.filterNot { it.getString("id") in ids }) {
            assertEquals(0, card.getInt("selfCount"))
            assertEquals(0, card.getInt("checkedCount"))
        }
        for ((mode, grades) in mapOf("local" to listOf("Hard", "Good"), "ai" to listOf("Easy", "Again"))) {
            val paper = db.savedPaper(mode)
            assertEquals(2, paper.getInt("done"))
            val items = paper.getJSONArray("items").items()
            assertEquals(ids, items.map { it.getString("cardId") })
            for ((i, item) in items.withIndex()) {
                val kind = if (mode == "ai" && i == 1) "checked" else "self"
                assertEquals(kind, item.getString("kind"))
                assertEquals(grades[i], item.getString("grade"))
                if (mode == "local") check(!item.has("question") && !item.has("explanation"))
                else assertEquals(variants[i].question, item.getString("question"))
                val detail = db.request("deckDetail", ids[i])
                val card = detail.getJSONObject("card")
                assertEquals(topics[i], card.getString("tags"))
                assertEquals(if (i == 0) 2 else 1, card.getInt("selfCount"))
                assertEquals(i, card.getInt("checkedCount"))
                assertEquals(i, card.getInt("wrongCount"))
                val events = detail.getJSONArray("events").items().filter { it.getString("paperId") == paper.getString("id") }
                check(events.all { it.getInt("index") == i })
                assertEquals(if (mode == "ai" && i == 0) listOf("self", "help") else listOf(kind),
                    events.map { it.getString("kind") })
                assertEquals(grades[i], events.first().getString("grade"))
                check(!detail.toString().contains("仅本次草稿") && !item.toString().contains("仅本次草稿"))
            }
        }
    }

    private fun reopen() {
        js("reloaded cards", "rows.length===4 && rows.some(r=>has(r,'期中自测甲')&&has(r,'链式法则'))")
        tap("练习卷")
        js("reloaded shelf", "rows.length===2 && rows.every(r=>has(r,'已评 2 / 2'))")
        shot("05-reopened", "rows[0]")
        for (title in listOf("原题卷", "AI 变式卷")) {
            tap("$scope · $title")
            paper(2)
            js("fresh attempt", "all('.paper-draft',deck).every(e=>!e.value) && !one('.coach-exp-box,.coach-hint-box',deck)")
            val grades = if (title == "原题卷") listOf("上次自评 · 困难", "上次自评 · 掌握")
                else listOf("上次自评 · 轻松", "手写检查 · 再来")
            for ((i, grade) in grades.withIndex()) {
                tap("查看解析", "items[$i]")
                js("persisted grade $i", "has(items[$i],'$grade')")
            }
            if (title == "AI 变式卷") shot("06-checked", "one('.coach-exp-box',items[1])")
            tap("← 练习卷")
        }
    }

    @Test fun universityMistakesAndPapersSurviveClassroomRestart() {
        check(target.packageName == "org.moxue.notes.dev")
        check((target.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0)
        check(Build.HARDWARE in setOf("goldfish", "ranchu"))
        val run = UUID.randomUUID()
        val root = File(target.cacheDir, "deck-flow-$run")
        check(root.mkdir())
        storage = IsolatedStorage(target, root)
        val oldCoach = InkCoachHooks.coachTransportFactory
        val oldTutor = InkCoachHooks.tutorTransportFactory
        try {
            LearningStore(storage).use { db ->
                check(File(db.writableDatabase.path).canonicalFile == File(root, "learning.db").canonicalFile)
                check(db.request("deckIndex").getJSONArray("cards").length() == 0)
            }
            evidence = File(target.cacheDir, "deck-evidence-$run").apply { check(mkdir()) }
            InkCoachHooks.coachTransportFactory = { context ->
                isolatedCoach.set(context === storage)
                replay()
            }
            InkCoachHooks.tutorTransportFactory = {
                CoachTransport { _, _, _ -> unexpectedTutor.set(true); error("Unexpected tutor call") }
            }
            classroom { panel -> collectAndEdit(); originals(); variations(panel) }
            verifyStorage()
            classroom {
                reopen()
                tap("薄弱点教练")
                js("topic analysis", "all('.coach-topic',deck).length===4 && has(deck,'近 7 天') && has(deck,'样本不足')")
                shot("07-analysis", "one('.coach-topic',deck)")
                js("choose subject", """set(one('select[aria-label="按科目分析"]',deck),'线性代数')""")
                js("one topic", "all('.coach-topic',deck).length===1 && has(deck,'矩阵秩')")
                tap("原题复练")
                js("scoped original", "all('.deck-picks label',dialog).length===1 && has(dialog,'单位矩阵')")
                shot("08-directed", "one('.deck-picks',dialog)")
                js("close practice", "tap(one('button',dialog))")
                js("back to analysis", "!dialog && has(deck,'矩阵秩')")
                tap("查看原题")
                js("source", "has(review,'单位矩阵') && !has(review,'三行线性无关')")
            }
            assertEquals(2, calls.get())
            check(!unexpectedTutor.get())
            assertEquals(8, evidence.listFiles()?.size)
        } finally {
            InkCoachHooks.coachTransportFactory = oldCoach
            InkCoachHooks.tutorTransportFactory = oldTutor
            storage.dispose()
        }
    }
}
