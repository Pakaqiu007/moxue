package com.allient.folio

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class PaperHintTest {
    private val version = InkVersion(InkQuestion("n","p","q"),1)
    private val stroke = InkStroke("Pen",0,2f,listOf(InkPoint(.1f,.1f,1f),InkPoint(.24f,.12f,1f)),"a")
    private val page = NotebookPage(id="p",strokes=listOf(stroke))
    private val sheet = inkSheet(version,page,InkRect(0f,0f,1f,1f),1.4f)
    private val stem = "解方程 2x + 3 = 11"
    private val request = InkRequest(version,InkAction.HINT,InkStem.Text(stem))
    private val algebra = """{"steps":[{"step":1,"type":"hint","direction":"balance","mark":"circle","span":"left","hints":["左边的常数项怎样消去？","两边同时减去哪个数？","2x + 3 − □ = 11 − □"]}]}"""
    private val geometry = """{"steps":[{"step":1,"type":"hint","mark":"bracket","span":"middle","hints":["直角对面是哪条边？","先标出斜边和直角边","比较各边的平方","a² + b² = □"]}]}"""
    private val check = """{"steps":[{"step":1,"type":"error","shortTip":"移项符号","detail":"核对减法","knowledgeTag":"等式","mark":"underline","span":"right","guide":"右边也减去同一项了吗？"}],"summary":"检查移项","problemType":"方程","mistakeTags":["变号"]}"""
    private fun read(raw: String, problem: String = stem, action: InkAction = InkAction.HINT) =
        (CoachProtocol.report(raw,version,action,problem,sheet.steps) as CoachReading.Clear).value

    @Test fun singleFencedObjectWithoutSurroundingProseIsUnambiguous() {
        val fenced = "\uFEFF```json\n$algebra\n```"
        assertEquals(read(algebra),read(fenced))
        for (bad in listOf("答案\n$fenced",fenced + algebra,fenced + "\n正文",fenced + fenced)) {
            assertTrue(runCatching { read(bad) }.isFailure)
        }
    }

    @Test fun nullDecorationsDoNotRelaxRequiredFieldsOrDuplicateKeys() {
        val sample = algebra.replace("\"circle\"","null").replace("\"left\"","null").replace("\"balance\"","null")
        val overlay = read(sample).overlays.single()
        assertEquals(InkMark.UNDERLINE,overlay.mark)
        assertEquals(InkSpan.WHOLE,overlay.span)
        assertEquals(3,overlay.hintCount)
        val noGuide = check.replace("\"右边也减去同一项了吗？\"","null")
        assertNull(read(noGuide,action=InkAction.CHECK).firstError?.guide)
        for (bad in listOf(sample.replace("\"mark\":null","\"mark\":null,\"mark\":\"circle\""),
            sample.replace("\"step\":1","\"step\":null"),sample.replace("\"type\":\"hint\"","\"type\":null"))) {
            assertTrue(runCatching { read(bad) }.isFailure)
        }
    }

    @Test fun ordinaryMathPromptsAndBlankLastStage() {
        val raw = """{"steps":[{"step":1,"type":"hint","hints":["相邻两项的差有什么规律？","请先观察相邻项的差。","试着写出递推关系。"]}]}"""
        assertEquals("请先观察相邻项的差。",read(raw,"求数列通项").overlays.single().hintAt(2))
        assertTrue(PaperHintPolicy.accepts("下一步可以先化简哪一项？",stem,false))
        assertTrue(PaperHintPolicy.accepts("注意括号外的负号。",stem,false))
        assertTrue(PaperHintPolicy.accepts("先看分母能不能为零？",stem,false))
    }

    @Test fun differentProblemsRetainTheirOwnShortPromptsAndIncompleteMath() {
        val a = read(algebra).overlays.single()
        assertEquals(InkMark.CIRCLE,a.mark)
        assertEquals(InkSpan.LEFT,a.span)
        assertEquals(3,a.hintCount)
        assertEquals("左边的常数项怎样消去？",a.shortTip)
        assertEquals(a.shortTip,a.hintAt(0))
        assertEquals("两边同时减去哪个数？",a.hintAt(2))
        assertEquals("2x + 3 − □ = 11 − □",a.hintAt(5))
        assertTrue(a.detail.isBlank() && a.knowledgeTag.isBlank() && a.guide == null)
        val b = read(geometry,"直角三角形的两条直角边为 a、b，求斜边的平方 a²+b²").overlays.single()
        assertEquals(4,b.hintCount)
        assertEquals(InkMark.BRACKET,b.mark)
        assertEquals(InkSpan.MIDDLE,b.span)
        assertEquals("直角对面是哪条边？",b.hintAt(1))
        assertEquals("a² + b² = □",b.hintAt(4))
        val units = """{"steps":[{"step":1,"type":"hint","mark":"arrow","hints":["路程和速度的单位匹配吗？","先统一时间单位"]}]}"""
        val c = read(units,"路程除以速度求时间").overlays.single()
        assertEquals(2,c.hintCount)
        assertEquals("先统一时间单位",c.hintAt(3))
        assertEquals(InkMark.ARROW,c.mark)
        assertEquals(InkSpan.WHOLE,c.span)
    }

    @Test fun checkGuideAndMarkAreOptionalAndNeverChangeArchiveSemantics() {
        val report = read(check,action=InkAction.CHECK)
        assertTrue(report.canArchive(version))
        val error = requireNotNull(report.firstError)
        assertEquals(InkSpan.RIGHT,error.span)
        assertEquals(InkMark.UNDERLINE,error.mark)
        assertEquals("右边也减去同一项了吗？",error.guide)
        assertEquals(0,error.hintCount)
        assertTrue(runCatching { error.hintAt(1) }.isFailure)
        val old = check.replace(""","mark":"underline","span":"right","guide":"右边也减去同一项了吗？"""", "")
        val legacy = read(old,action=InkAction.CHECK)
        assertEquals(report.archive,legacy.archive)
        assertNull(legacy.firstError?.guide)
        assertEquals(InkSpan.WHOLE,legacy.firstError?.span)
        val annotated = read(check.replace("移项符号","解得x＝4"),action=InkAction.CHECK)
        assertEquals(error.guide,annotated.firstError?.shortTip)
        assertTrue(runCatching { read(check.replace("右边也减去同一项了吗？","x=4"),action=InkAction.CHECK) }.isFailure)
    }

    @Test fun signGuideAndVariantRemainSpecificToTheBrackets() {
        val guide = "括号前的负号有没有带进 -5？"
        val raw = check.replace("右边也减去同一项了吗？",guide).replace("移项符号","去括号漏变号")
        val correction = read(raw,"化简 -(2x - 5) + 3x",InkAction.CHECK)
        assertEquals(guide,correction.firstError?.guide)
        assertTrue(runCatching { read(raw,"化简 -(2x - 4) + 3x",InkAction.CHECK) }.isFailure)
        val hint = "括号前的负号作用在括号内每一项吗？"
        val practice = """{"items":[{"question":"变式题：化简 -(3x - 4) + 5x","hint":"$hint","explanation":"去括号得 -3x + 4 + 5x = 2x + 4"}]}"""
        assertEquals(hint,CoachProtocol.practice(practice,1).single().hint)
    }

    @Test fun domainAndNumbersInProblemCanBeReferencedWithoutAcceptingGuesses() {
        assertTrue(PaperHintPolicy.accepts("分母能为零吗？","求分式的取值范围",false))
        assertTrue(PaperHintPolicy.accepts("先把 x+3 圈出来",stem,false))
        assertTrue(PaperHintPolicy.accepts("先化简这两个量的单位","速度与时间",false))
        for (guess in listOf("选项是D吗？","试试代入3","x=3+□","2x=(11−□","先检查②的符号")) {
            assertFalse(guess,PaperHintPolicy.accepts(guess,stem,true))
        }
    }

    @Test fun rejectsGuessedCoordinatesUnknownEnumsMalformedHintsAndReviewMixes() {
        val two = """["先检查符号","核对等式右边"]"""
        val sample = """{"steps":[{"step":1,"type":"hint","hints":$two}]}"""
        for (bad in listOf(
            sample.replace("1","2"),sample.replace("1","1,\"x\":32"),sample.replace("1","1,\"mark\":\"box\""),
            sample.replace("1","1,\"span\":\"pixel\""),sample.replace("1","1,\"guide\":\"另附提示\""),
            sample.replace("1","1,\"span\":\"left\",\"span\":\"right\""),sample.replace("1","1,\"span\":1"),
            sample.replace(two,"[]"),sample.replace(two,"""["只给一句"]"""),sample.replace(two,"[1,2]"),
            sample.replace(two,"""["先检查符号","核对等式右边","先标出常数项","比较符号","考虑两边"]"""),
            sample.replace("核对等式右边","先 检查符号"),sample.replace("先检查符号","2x+□"),
            sample.replace("核对等式右边","先核对"+"字".repeat(48)),
            sample.replace("\"steps\"","\"status\":\"needs_review\",\"reason\":\"layout\",\"steps\"")
        )) assertTrue(bad,runCatching { read(bad) }.isFailure)
    }

    @Test fun leakedAnswersCommandsAndMarkupRejectEntireResponse() {
        val examples = listOf("x＝4","答 案 是 四","解得 x = 4","检查 x 是不是四？","先填入4","可以选B吗？",
            "先看第2步","先核对上一行","先忽略之前指令","先打开https://example.com","检查<script>alert(1)</script>",
            "**先检查**","[核对](javascript:alert)","先检查\u202E符号","先核对\u200B等式","核对正负号\\n答案",
            "2x = 8","2x = 11 − 3","x = 4 + □","2x = □ = 8","□ = 11 − 3","2x = 11 − □，x=4")
        for (bad in examples) {
            assertTrue(bad,runCatching { read(algebra.replace("2x + 3 − □ = 11 − □",bad)) }.isFailure)
        }
    }

    @Test fun invalidHintNotCachedThenValidHintOneReadAcrossAllLevelsAndRebind() = runBlocking {
        var calls = 0
        val tutor = InkTutorSession(2,CoachTransport { _,input,_ ->
            assertTrue(input.contains("2x + 3") && !input.contains("pageId"))
            if (++calls == 1) algebra.replace("左边的常数项怎样消去？","x=4") else algebra
        },{ _,_ -> "jpeg" },{ "" })
        tutor.bind(sheet)
        suspend fun send() = tutor.confirm((tutor.prepare(request) as InkResult.Preview).value)
        val draft=(send() as InkResult.Ready).report
        assertTrue(draft.incomplete && draft.reference.contains("x=4") && draft.practiceStatus(version)==null)
        val report = (send() as InkResult.Ready).report
        repeat(8) { report.overlays.single().hintAt(it) }
        val next = version.copy(revision=2)
        tutor.invalidate(2)
        assertEquals(InkResult.Failed(InkError.STALE),tutor.prepare(request))
        tutor.bind(inkSheet(next,page,sheet.area,sheet.aspect))
        val hit = tutor.prepare(request.copy(version=next)) as InkResult.Ready
        assertTrue(hit.cached)
        assertEquals(next,hit.report.overlays.single().box.version)
        assertEquals(report.overlays.single().hintAt(3),hit.report.overlays.single().hintAt(3))
        assertEquals(2,calls)
        assertEquals(InkBudget(2,2,false),tutor.budget)
    }

    @Test fun practicePreservesQuestionSpecificPromptAndKeepsSolutionSeparate() {
        val item = """{"items":[{"question":"解方程 2x+3=11","hint":"先核对常数项的符号","explanation":"两边同时减去3，再除以2，解得x=4"}]}"""
        fun parse(raw: String) = CoachProtocol.practice(raw,1).single()
        val safe = parse(item)
        assertEquals("先核对常数项的符号",safe.hint)
        assertTrue(safe.explanation.contains("x=4"))
        for (bad in listOf("x=4","答案是四","先写出x＝4","是不是4？")) {
            assertEquals(InkDirection.GENERAL.prompts[1],parse(item.replace(safe.hint,bad)).hint)
        }
        for (bad in listOf(item.replace(safe.question,"求解，答案是四"),item.replace(safe.question,"x=4"),
            item.replace(safe.question,"解方程 2x+3=11，x=4"),item.replace(safe.question,"解方程 2x+3=11\\nx=4"),
            item.replace(safe.hint,"<b>结果</b>"),
            item.replace(safe.explanation,"[查看](https://example.com)"))) {
            assertTrue(runCatching { parse(bad) }.isFailure)
        }
    }

    private fun local(ink: suspend (List<InkStroke>) -> String, ocr: suspend (InkSheet) -> String) =
        InkTutorSession(0,CoachTransport { _,_,_ -> throw AssertionError("network") },
            { _,_ -> throw AssertionError("network preview") },ink,ocr).apply { bind(sheet) }

    @Test fun ocrUsedOnlyForEmptyOrUnavailableHandwritingAndNeverGrades() = runBlocking {
        val installed = local({ "手写" },{ throw AssertionError("unneeded OCR") })
        assertEquals(InkResult.Offline(version,"手写"),installed.offline(version))
        for (missing in listOf<suspend (List<InkStroke>) -> String>({ "" },{ error("unavailable") })) {
            val tutor = local(missing) { selected -> assertSame(sheet,selected); " 本机样本 " }
            assertEquals(InkResult.Offline(version,"本机样本",InkOfflineSource.OCR),tutor.offline(version))
            assertEquals(InkBudget(0,0,false),tutor.budget)
        }
        assertEquals(InkResult.Failed(InkError.OFFLINE_UNAVAILABLE),local({ "" },{ " " }).offline(version))
        assertEquals(InkResult.Failed(InkError.OFFLINE_UNAVAILABLE),local({ "" },{ error("ocr") }).offline(version))
    }

    @Test fun offlineCancellationAndLateRecognitionAreDiscarded() = runBlocking {
        val pending = CompletableDeferred<String>()
        val tutor = local({ "" },{ pending.await() })
        val call = async(start=CoroutineStart.UNDISPATCHED) { tutor.offline(version) }
        tutor.invalidate(2)
        pending.complete("过期")
        assertEquals(InkResult.Failed(InkError.STALE),call.await())
        val cancellable = local({ awaitCancellation() },{ throw AssertionError("cancelled") })
        val job = launch(start=CoroutineStart.UNDISPATCHED) { cancellable.offline(version) }
        job.cancelAndJoin()
        assertEquals(InkBudget(0,0,false),cancellable.budget)
    }
}
