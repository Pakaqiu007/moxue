package com.allient.folio

import android.graphics.Color
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

/** Synthetic ink only. The test provider emits protocol fixtures and never opens a connection. */
class InkCoachDeviceTest {
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private val version = InkVersion(InkQuestion("note","sheet","exercise"),1)
    private val page = NotebookPage(id="sheet", strokes=(1..3).map { n ->
        InkStroke("Pen",Color.BLACK,3f,listOf(InkPoint(.1f,n*.2f,1f),InkPoint(.24f,n*.2f+.03f,1f,100)))
    })
    private val sheet = inkSheet(version,page,InkRect(0f,0f,1f,1f),1.4f)
    private val sample = """{"steps":[{"step":2,"type":"error","shortTip":"换元","detail":"同步变量","knowledgeTag":"积分"}],"summary":"检查上下限","problemType":"定积分","mistakeTags":["漏换上限"]}"""

    @Test fun loopbackStemBadStepLeakReviewAndIndependentCheck() = runBlocking {
        val ctx = this@InkCoachDeviceTest.ctx
        val synthetic = android.graphics.Bitmap.createBitmap(520,140,android.graphics.Bitmap.Config.ARGB_8888)
        android.graphics.Canvas(synthetic).apply {
            drawColor(Color.WHITE)
            drawText("2x + 3 = 11",30f,90f,android.graphics.Paint().apply { textSize = 64f; color = Color.BLACK })
        }
        val jpeg = synthetic.forChat()
        val stem = """{"stem":"2x + 3 = 11"}"""
        val hint = """{"steps":[{"step":2,"type":"hint","hints":["等式左边有哪些项？","请先观察等式两侧。"]}]}"""
        CoachLoopback(ctx) { n,_ -> when (n) {
            1 -> CoachLoopback.full(stem)
            2 -> CoachLoopback.stream(hint.replace("step\":2","step\":1"))
            3 -> CoachLoopback.full(hint.replace("请先观察等式两侧。","答案是四"))
            4 -> CoachLoopback.stream("""{"status":"needs_review","reason":"symbol","step":2}""")
            5 -> CoachLoopback.stream(hint)
            6 -> CoachLoopback.full(sample)
            else -> error("unexpected request")
        } }.use { server ->
            var model = "deepseek-v4-pro"
            var limit = 1000
            val t = inkTutor(ctx,6,RemoteCoachTransport { server.provider(model,limit) })
            t.bind(sheet)
            val picture = InkRequest(version,InkAction.HINT,InkStem.Picture { jpeg })
            suspend fun submit(r: InkRequest): InkResult {
                val p = (t.prepare(r) as InkResult.Preview).value
                val result = t.confirm(p)
                assertEquals(InkResult.Failed(InkError.STALE),t.confirm(p))
                return result
            }
            assertEquals(InkResult.Failed(InkError.UNCONFIGURED),submit(picture))
            model = "deepseek-flash"
            assertEquals(InkResult.Failed(InkError.INPUT_LIMIT),submit(picture.copy(stem=InkStem.Text("x".repeat(1200)))))
            assertEquals(0,t.budget.used)
            assertEquals(0,server.calls)
            limit = 24000
            assertEquals(InkResult.Failed(InkError.STEP_MISMATCH),submit(picture))
            assertEquals(2,t.budget.used)
            assertEquals(InkResult.Failed(InkError.BLOCKED_HINT),submit(picture))
            assertTrue(submit(picture) is InkResult.NeedsReview)
            assertEquals(4,t.budget.used)
            val ready = submit(picture) as InkResult.Ready
            assertEquals("等式左边有哪些项？",ready.report.overlays.single().hintAt(1))
            assertFalse(ready.report.canArchive(version))
            val checked = submit(picture.copy(action=InkAction.CHECK)) as InkResult.Ready
            assertTrue(checked.report.canArchive(version))
            assertEquals(2,checked.report.firstError?.box?.step)
            assertEquals(6,t.budget.used)
            assertEquals(6,server.calls)
        }
    }

    @Test fun failedHttpSubmissionCountsOnceWithNoReplayOrArchive() = runBlocking {
        for ((status,expected) in listOf(429 to InkError.PROVIDER_BUSY,400 to InkError.PROVIDER_CONFIG)) {
            CoachLoopback(ctx,status) { _,_ -> CoachLoopback.full(sample) }.use { server ->
                val tutor = inkTutor(ctx,1,RemoteCoachTransport { server.provider() })
                tutor.bind(sheet)
                val request = InkRequest(version,InkAction.CHECK,InkStem.Text("合成题"))
                val p = (tutor.prepare(request) as InkResult.Preview).value
                assertEquals(InkResult.Failed(expected),tutor.confirm(p))
                assertEquals(InkResult.Failed(InkError.BUDGET),tutor.prepare(request))
                assertEquals(1,server.calls)
                assertEquals(1,tutor.budget.used)
            }
        }
    }

    @Test fun actualRendererProducesMarksOutsideInkAndLeavesOriginalUntouched() {
        val original = page.strokes.map { it.copy(points=it.points.map { p -> p.copy() }) }
        val boxes = sheet.select(InkAction.HINT)
        val bitmap = sheet.numberedBitmap(boxes)
        try {
            assertEquals(listOf(2,3),boxes.map { it.step })
            for (strip in sheet.crop(boxes).strips) {
                var blue = 0
                var dark = 0
                for (y in strip.top until strip.top+strip.height) for (x in 0 until bitmap.width) {
                    val pixel = bitmap.getPixel(x,y)
                    if (x < InkCrop.MARGIN && Color.blue(pixel) - Color.red(pixel) > 50) blue++
                    if (x >= InkCrop.MARGIN && Color.red(pixel) < 90) dark++
                }
                assertTrue(blue > 80 && dark > 80)
            }
            assertEquals(original,page.strokes)
        } finally { bitmap.recycle() }
    }

    @Test fun confirmedCheckUsesProviderAndCardSurvivesReopenGradeAndDelete() = runBlocking {
        val dbName = "ink-${UUID.randomUUID()}.db"
        var calls = 0
        val teacher = object : TeachingProvider {
            override fun models() = emptyList<JSONObject>()
            override fun stop() = Unit
            override fun stream(input: JSONObject, delta: (String) -> Unit) {
                calls++
                assertTrue(input.getBoolean("studyScan") && input.getBoolean("textOnly"))
                assertTrue(input.getString("image").startsWith("data:image/jpeg;base64,"))
                assertEquals(1,input.getJSONArray("messages").length())
                val msg = JSONObject(input.getJSONArray("messages").getJSONObject(0).getString("content"))
                assertEquals("[1,2,3]",msg.getJSONArray("steps").toString())
                assertFalse(msg.has("pageId"))
                delta(sample.take(9))
                delta(sample.drop(9))
            }
        }
        val session = inkTutor(ctx,1,CoachTransport { system,input,jpeg -> streamCoach(teacher,system,input,jpeg) })
        session.bind(sheet)
        val request = InkRequest(version,InkAction.CHECK,InkStem.Text("计算定积分"))
        val preview = (session.prepare(request) as InkResult.Preview).value
        assertEquals(0,calls)
        val report = (session.confirm(preview) as InkResult.Ready).report
        assertEquals(1,calls)
        assertEquals(sheet.steps[1],report.overlays.single().box)
        try {
            val id = LearningStore(ctx,dbName).use { store ->
                assertTrue(runCatching { store.archive(report,version.copy(revision=2)) }.isFailure)
                val key = store.archive(report,version)
                store.handle(jo("type" to "grade","id" to key,"grade" to "Good"))
                assertEquals(key,store.archive(report,version))
                key
            }
            LearningStore(ctx,dbName).use { store ->
                val memory = store.memories().single()
                assertEquals(listOf("积分"),memory.topics)
                assertEquals(listOf("漏换上限"),memory.mistakeTags)
                assertEquals(1,memory.progress?.reps)
                assertTrue(store.handle(jo("type" to "readCard","id" to id)).getJSONObject("card")
                    .getString("answer").contains("同步变量"))
                store.handle(jo("type" to "dropCard","id" to id))
                assertTrue(store.memories().isEmpty())
            }
        } finally { ctx.deleteDatabase(dbName) }
    }
}
