package com.allient.folio

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class CoachWireTest {
    private fun read(raw: String, responses: Boolean = false) =
        CoachWire.read(raw.reader().buffered(),responses)
    private fun reject(raw: String, expected: InkError, responses: Boolean = false) {
        val error = runCatching { read(raw,responses) }.exceptionOrNull()
        assertEquals(expected,(error as? CoachFailure)?.error)
    }
    private val full = """{"choices":[{"index":0,"message":{"role":"assistant","content":"{}"},"finish_reason":"stop"}]}"""
    private val final = """{"status":"completed","output":[{"type":"reasoning"},{"type":"message","role":"assistant","content":[{"type":"output_text","text":"{}"}]}]}"""

    @Test fun chatJsonAndSseReturnOnlyAssistantText() {
        assertEquals("{}",read(full.replace("[{","[\n{")))
        assertEquals("{}",read("data: $full\n\ndata: [DONE]"))
        assertEquals("{}",read("""
            : keep-alive
            data: {"choices":[{"delta":{"reasoning_content":"ignored","content":null}}]}
            data: {"choices":[{"delta":{"content":"{"}}]}
            data: {"choices":[{"delta":{"content":[{"type":"text","text":"}"}]},"finish_reason":"stop"}]}
        """.trimIndent()))
        assertEquals("{}",read("data: {\"choices\":[{\"delta\":{\"content\":\"{}\"}}]}\ndata: $full"))
    }
    @Test fun responseDeltaAndCompletedSnapshotMustAgree() {
        val end = "data: " + """{"type":"response.completed","response":$final}"""
        val start = "event: response.output_text.delta\n" + """data: {"type":"response.output_text.delta","delta":"{}"}""" + "\n"
        assertEquals("{}",read(final,true))
        assertEquals("{}",read(end,true))
        assertEquals("{}",read(start+end,true))
        reject(start+end.replace("{}","[]"),InkError.BAD_ENVELOPE,true)
        reject(start+"data: [DONE]",InkError.INCOMPLETE,true)
        reject(start+"""data: {"type":"response.refusal.delta","delta":"no"}""",InkError.REFUSED,true)
        reject(final.replace("completed","incomplete"),InkError.INCOMPLETE,true)
    }
    @Test fun interruptedFilteredAmbiguousOrBlankNeverPass() {
        reject(full.replace("stop","length"),InkError.INCOMPLETE)
        reject(full.replace("stop","content_filter"),InkError.REFUSED)
        reject(full.replace("\"content\"","\"refusal\":\"no\",\"content\""),InkError.REFUSED)
        reject(full.replace("\"content\"","\"content\":\"unsafe\",\"content\""),InkError.BAD_ENVELOPE)
        reject(full.replace("{}","    "),InkError.NO_REPLY)
        reject(full.replace("content","reasoning_content"),InkError.NO_REPLY)
        reject(full.replace("}]", "},{}]"),InkError.BAD_ENVELOPE)
        reject("data: " + full.replace("stop",""),InkError.INCOMPLETE)
        reject(full+full,InkError.BAD_ENVELOPE)
        reject(full.replace("{}", "x".repeat(32001)),InkError.INCOMPLETE)
    }
    @Test fun emptyToolMetadataIsNotACallAndDoneEventsMustAgree() {
        assertEquals("{}",read(full.replace("\"role\"","\"tool_calls\":[],\"refusal\":\"\",\"role\"")))
        val start="""data: {"type":"response.output_text.delta","output_index":1,"delta":"{}"}"""+"\n"
        val end="""data: {"type":"response.completed"}"""
        fun stream(event: String) = start+"data: "+event+"\n"+end
        assertEquals("{}",read(stream("""{"type":"response.output_text.done","text":"{}"}"""),true))
        for (event in listOf(
            """{"type":"response.output_text.done","text":"[]"}""",
            """{"type":"response.output_text.delta","output_index":2,"delta":"x"}""",
            """{"type":"response.output_item.added","item":{"type":"function_call"}}""",
            """{"type":"response.output_item.done","item":{"type":"message","content":"[]"}}"""
        )) reject(stream(event),InkError.BAD_ENVELOPE,true)
    }
    @Test fun examplesUseOnlyActualNumbersIncludingGaps() {
        for (system in listOf(CoachProtocol.HINT,CoachProtocol.CHECK)) {
            val one = CoachProtocol.instruction(system,listOf(7))
            assertTrue("\"step\":7" in one)
            assertFalse("\"step\":2" in one || "\"step\":3" in one || "dependsOnStep" in one)
        }
        val pair = CoachProtocol.instruction(CoachProtocol.CHECK,listOf(3,12))
        assertTrue("\"step\":12" in pair && "\"dependsOnStep\":3" in pair)
    }
    @Test fun stemOnlyDoesNotOpenAnAnswerPreviewOrUseAnImage() = runBlocking {
        val version = InkVersion(InkQuestion("n","p","q"),1)
        fun line(y: Float,id: String) = InkStroke("Pen",0,2f,listOf(InkPoint(.1f,y,1f),InkPoint(.3f,y+.02f,1f)),id)
        val page = NotebookPage(id="p",strokes=listOf(line(.1f,"stem")))
        val excluded = page.stemInkIds(InkRect(0f,.05f,.4f,.16f))
        val area = InkRect(0f,0f,1f,1f)
        val t = InkTutorSession(12,CoachTransport { _,_,_ -> error("unexpected send") },
            { _,_ -> error("unexpected crop") },{ "" })
        t.bind(inkSheet(version,page,area,1.4f,stemInk=excluded))
        for (action in InkAction.entries)
            assertEquals(InkResult.Failed(InkError.EMPTY),t.prepare(InkRequest(version,action,InkStem.Picture { error("read") })))
        assertEquals(0,t.budget.used)
        val written = page.copy(strokes=page.strokes+line(.4f,"answer"))
        val sheet = inkSheet(version,written,area,1.4f,stemInk=excluded)
        assertEquals(listOf("answer"),sheet.steps.single().strokeIds)
        assertEquals(1,sheet.steps.single().step)
    }
    @Test fun aLateConfigurationErrorCannotRefundAnAlreadyDispatchedImage() = runBlocking {
        val v = InkVersion(InkQuestion("n","p","q"),1)
        val line = InkStroke("Pen",0,2f,listOf(InkPoint(.1f,.1f,1f),InkPoint(.3f,.12f,1f)),"a")
        val t = InkTutorSession(1,CoachTransport { _,_,_ -> throw CoachFailure(InkError.PROVIDER_CONFIG) },
            { _,_ -> "jpeg" },{ "" })
        t.bind(inkSheet(v,NotebookPage(id="p",strokes=listOf(line)),InkRect(0f,0f,1f,1f),1.4f))
        val request = InkRequest(v,InkAction.HINT,InkStem.Text("合成"))
        val p = (t.prepare(request) as InkResult.Preview).value
        assertEquals(InkResult.Failed(InkError.PROVIDER_CONFIG),t.confirm(p))
        assertEquals(InkBudget(1,1,false),t.budget)
        assertEquals(InkResult.Failed(InkError.STALE),t.confirm(p))
        assertEquals(InkResult.Failed(InkError.BUDGET),t.prepare(request))
    }
}
