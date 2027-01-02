package com.allient.folio

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class InkTutorTest {
    private val q = InkQuestion("note","page","q")
    private val v = InkVersion(q,1)
    private val area = InkRect(0f,0f,1f,1f)
    private val hint = """{"steps":[{"step":1,"type":"hint","shortTip":"提示","detail":"再想想","knowledgeTag":"积分"}]}"""
    private val check = """{"steps":[],"summary":"正确","problemType":"换元","mistakeTags":[]}"""
    private val text = InkStem.Text("题目")
    private val request = InkRequest(v,InkAction.HINT,text)
    private fun stroke(id: String = "a", x: Float = .1f, y: Float = .1f) =
        InkStroke("Pen",0xff000000.toInt(),2f,listOf(InkPoint(x,y,1f),InkPoint(x+.04f,y+.02f,1f,100)),id)
    private fun sheet(strokes: List<InkStroke> = listOf(stroke()), version: InkVersion = v) =
        inkSheet(version,NotebookPage(id = version.question.pageId,strokes = strokes),area,1.4f)
    private fun tutor(limit: Int = 5, answer: suspend (String) -> String = { targeted }) =
        InkTutorSession(limit,CoachTransport { system,_,_ -> answer(system) },
            { _,boxes -> boxes.joinToString { it.step.toString() } },{ "本地" }).apply { bind(sheet()) }
    private suspend fun InkTutor.preview(r: InkRequest = request) = (prepare(r) as InkResult.Preview).value
    private fun failed(e: InkError) = InkResult.Failed(e)
    private val ambiguous = """{"status":"needs_review","reason":"symbol"}"""
    private val targeted = """{"steps":[{"step":1,"type":"hint","direction":"balance","hints":["等式右端少了哪一项？","比较等式两边的系数","核对常数项的符号","写出两边相同的运算"]}]}"""
    private val balance = """{"steps":[{"step":1,"type":"hint","direction":"balance"}]}"""

    @Test fun uncertainStemStopsAtOneAndCorrectionRequiresFreshConfirmation() = runBlocking {
        var calls = 0
        val t = tutor(2) { calls++; if (it == CoachProtocol.STEM) ambiguous else targeted }
        val picture = request.copy(stem=InkStem.Picture { "photo" })
        val first = t.preview(picture)
        assertEquals(InkResult.NeedsReview(v,InkReviewSource.STEM,null,InkReviewReason.SYMBOL),t.confirm(first))
        assertEquals(InkBudget(1,2,false),t.budget)
        assertEquals(failed(InkError.STALE),t.confirm(first))
        assertEquals(failed(InkError.BUDGET),t.prepare(picture)) // no guessed stem cached
        val corrected = InkVersion(q.copy(questionId="corrected"),2)
        t.invalidate(2)
        assertTrue(t.bind(sheet(version=corrected)))
        val second = t.preview(request.copy(version=corrected,stem=InkStem.Text("核对后的题目")))
        assertEquals(1,calls)
        assertTrue(t.confirm(second) is InkResult.Ready)
        assertEquals(2,calls)
    }

    @Test fun uncertainAnswerReusesOnlyTheClearStem() = runBlocking {
        var reads = 0
        var sends = 0
        val r = request.copy(stem=InkStem.Picture { reads++; "photo" },action=InkAction.CHECK)
        val t = tutor(3) {
            when (++sends) {
                1 -> """{"stem":"题目"}"""
                2 -> """{"status":"needs_review","reason":"symbol","step":2}"""
                else -> check
            }
        }
        val version = v.copy(revision=2)
        t.bind(sheet(listOf(stroke(),stroke("b",y=.4f)),version))
        val current = r.copy(version=version)
        val review = t.confirm(t.preview(current))
        assertEquals(InkResult.NeedsReview(version,InkReviewSource.ANSWER,2,InkReviewReason.SYMBOL),review)
        assertFalse(review is InkResult.Ready)
        val next = t.preview(current)
        assertNull(next.stemJpeg)
        assertEquals("题目",next.stemText)
        assertEquals(1,reads)
        assertEquals(2,sends)
        val report = (t.confirm(next) as InkResult.Ready).report
        assertNull(report.firstError)
        assertFalse(report.canArchive(version))
        assertEquals(3,t.budget.used)
    }

    @Test fun reviewRejectsMixedResultsInventedStepsAndNonIntegerNumbers() = runBlocking {
        val malformed = listOf(
            ambiguous, """{"status":"needs_review","reason":"other"}""",
            """{"status":"needs_review","reason":"context","summary":"正确"}""",
            """{"status":"needs_review","reason":"layout","steps":[]}""",
            """{"status":"needs_review","reason":"layout","mistakeTags":["错"]}""",
            """{"status":"needs_review","reason":"layout","step":1,"step":1}""",
            """{"status":"needs_review","reason":"layout","source":"stem"}""",
            """{"status":"ok","reason":"context"}""",
        ) + listOf("0","-1","2","1.0","\"1\"","null").map { """{"status":"needs_review","reason":"symbol","step":$it}""" }
        for (bad in malformed) {
            val t = tutor(1) { bad }
            val expected = if ("\"step\":1,\"step\"" in bad || "\"step\":1.0" in bad || "\"step\":null" in bad)
                InkError.BAD_JSON else InkError.INVALID_RESPONSE
            val answer=t.confirm(t.preview())
            if("summary" in bad){
                val display=(answer as InkResult.Ready).report
                assertTrue(display.incomplete && display.reference=="正确" && display.practiceStatus(v)==null)
            } else assertEquals(bad,failed(expected),answer)
            assertEquals(1,t.budget.used)
        }
        for (bad in listOf("""{"status":"needs_review","reason":"layout","step":1}""",
            """{"status":"needs_review","reason":"context","stem":"猜测"}""")) {
            val t = tutor(2) { bad }
            assertEquals(failed(InkError.BAD_STEM),t.confirm(t.preview(request.copy(stem=InkStem.Picture { "jpeg" }))))
            assertEquals(1,t.budget.used)
        }
    }

    @Test fun nonAdjacentPreviewCanRequestContextButCannotReferToOmittedLine() = runBlocking {
        val version = v.copy(revision=2)
        val snapshot = sheet(listOf(stroke("b",y=.4f),stroke(),stroke("c",y=.6f)),version)
        val replies = listOf("""{"status":"needs_review","reason":"context"}""",
            """{"status":"needs_review","reason":"layout","step":2}""",balance.replace("1","2"))
        for ((i,raw) in replies.withIndex()) {
            val t = tutor(1) { raw }
            t.bind(snapshot)
            val preview = t.preview(request.copy(version=version))
            assertEquals(listOf(1,3),preview.steps.map { it.step })
            val expected = if (i==0) InkResult.NeedsReview(version,InkReviewSource.ANSWER,null,InkReviewReason.CONTEXT)
                else failed(if (i == 2) InkError.STEP_MISMATCH else InkError.INVALID_RESPONSE)
            assertEquals(expected,t.confirm(preview))
        }
    }

    @Test fun delayedReviewCannotReplaceNewPage() = runBlocking {
        val reply = CompletableDeferred<String>()
        val t = tutor { reply.await() }
        val first = t.preview()
        val running = async(start=CoroutineStart.UNDISPATCHED) { t.confirm(first) }
        t.bind(sheet(version=InkVersion(q.copy(pageId="next"),2)))
        reply.complete("""{"status":"needs_review","reason":"layout"}""")
        assertEquals(failed(InkError.STALE),running.await())
        assertEquals(1,t.budget.used)
    }

    @Test fun fourHintsOneCallEvenWithCacheAndUndo() = runBlocking {
        var calls = 0
        val t = tutor(1) { calls++; targeted }
        val report = (t.confirm(t.preview()) as InkResult.Ready).report
        assertFalse(report.canArchive(v))
        val overlay = report.overlays.single()
        assertEquals(InkDirection.BALANCE,overlay.direction)
        assertEquals(4,(1..5).map(overlay::hintAt).distinct().size)
        assertEquals(overlay.hintAt(4),overlay.hintAt(5))
        assertEquals(overlay.shortTip,overlay.hintAt(0))
        assertTrue((t.prepare(request) as InkResult.Ready).cached)
        val next = v.copy(revision=2)
        t.bind(sheet(version=next))
        val rebound = (t.prepare(request.copy(version=next)) as InkResult.Ready).report.overlays.single()
        assertEquals(next,rebound.box.version)
        assertEquals(overlay.hintAt(1),rebound.shortTip)
        assertEquals(1,t.budget.used)
        assertEquals(1,calls)
    }

    @Test fun legacyHintProseIsReferenceOnlyAndNeverCached() = runBlocking {
        val t = tutor(1) { hint.replace("提示","x＝4").replace("再想想","答案是四").replace("积分","完整解法") }
        val display=(t.confirm(t.preview()) as InkResult.Ready).report
        assertTrue(display.reference.contains("x＝4") && display.incomplete && display.practiceStatus(v)==null)
        assertEquals(failed(InkError.BUDGET),t.prepare(request))
        val template = tutor(1) { balance }
        assertEquals(failed(InkError.NO_SPECIFIC_HINT),template.confirm(template.preview()))
        for (bad in listOf(balance.replace("balance","unrecognized"),balance.replace("\"balance\"","\"sign\",\"detail\":\"x=4\""))) {
            val other = tutor { bad }
            val answer=other.confirm(other.preview())
            if("x=4" in bad) assertTrue((answer as InkResult.Ready).report.reference.contains("x=4"))
            else assertEquals(failed(InkError.INVALID_RESPONSE),answer)
        }
    }

    @Test fun allDirectionsProvideFourDistinctSingleLinePrompts() {
        for (direction in InkDirection.entries) {
            val raw = balance.replace("balance",direction.wire)
            val parsed = CoachProtocol.report(raw,v,InkAction.HINT,text.value,sheet().steps) as CoachReading.Clear
            val o = parsed.value.overlays.single()
            assertEquals(direction,o.direction)
            val prompts = (1..4).map(o::hintAt)
            assertEquals(4,prompts.distinct().size)
            assertTrue(prompts.all { "第 1 步" in it && "上一行" !in it && "下一行" !in it })
        }
    }

    @Test fun spatialOrderAndLastTwoAcrossEdits() {
        val page = NotebookPage(id = q.pageId,strokes = listOf(stroke("3",y=.6f),stroke("1"),
            stroke("2",y=.3f),stroke("4",x=.15f)))
        val s = inkSheet(v,page,area,1.4f,mapOf("1" to 0L,"2" to 500L,"3" to 900L,"4" to 4000L))
        assertEquals(listOf("1","4"),s.steps.first().strokeIds)
        assertEquals(listOf(1,3),s.select(InkAction.HINT).map { it.step })
        assertEquals(listOf(1,2,3),s.select(InkAction.CHECK).map { it.step })
        assertEquals(listOf("1","3","4"),s.selectedInk(s.select(InkAction.HINT)).map { it.id })
    }

    @Test fun pauseSplitsDistantRunsButNotDots() {
        val page = NotebookPage(id = q.pageId,strokes = listOf(stroke(),stroke("b",.22f)))
        assertEquals(1,inkSheet(v,page,area,1.4f).steps.size)
        assertEquals(2,inkSheet(v,page,area,1.4f,mapOf("a" to 0L,"b" to 3100L)).steps.size)
    }

    @Test fun visibleWritingOnlyAndBoundsClipped() {
        val page = NotebookPage(id = q.pageId,strokes = listOf(stroke(x=-.02f),stroke("2",1.1f),
            stroke("3").copy(layerId="hidden"),stroke("4").copy(brush="Highlighter"),stroke("5").copy(points=emptyList())))
        val box = inkSheet(v,page,area,1.4f).steps.single()
        assertEquals(0f,box.bounds.left,0f)
        assertEquals(listOf("a"),box.strokeIds)
    }

    @Test fun zoomPanProjectionUsesCurrentVersionOnly() {
        val overlay = CanvasHintOverlay(sheet().steps.single(),InkTip.HINT,"a","b","c")
        for (zoom in listOf(.5f,1f,4f)) {
            val view = InkViewport(-132f,560f,600*zoom,900*zoom)
            val pixels = requireNotNull(overlay.project(v,view))
            assertEquals(-132f+overlay.box.bounds.left*600*zoom,pixels.left,.001f)
            assertEquals(overlay.box.bounds.bottom,view.document(pixels).bottom,.0001f)
            assertNull(overlay.project(v.copy(revision=2),view))
            assertNull(overlay.project(v.copy(question=q.copy(pageId="other")),view))
        }
    }

    @Test fun cropKeepsOriginalNumbersAndLeavesRoomForBadges() {
        val s = sheet((1..8).map { stroke("$it",it*.09f,it*.1f) })
        val crop = s.crop(s.select(InkAction.HINT))
        assertEquals(listOf(7,8),crop.strips.map { it.box.step })
        assertTrue(crop.width <= 1600 && crop.height <= 2400)
        crop.strips.forEach {
            val r = it.viewport.project(it.box.bounds)
            assertTrue(r.left > InkCrop.MARGIN && r.right < crop.width)
            assertTrue(r.top > it.top && r.bottom < it.top+it.height)
        }
    }

    @Test fun stemReuseAndFinalAfterHintEvenAtExactBudget() = runBlocking {
        var reads = 0
        val r = request.copy(stem=InkStem.Picture { reads++; "jpeg" })
        val calls = mutableListOf<String>()
        val t = tutor(3) { calls.add(it); when (it) {
            CoachProtocol.STEM -> """{"stem":"原题"}"""
            CoachProtocol.HINT -> targeted
            else -> check
        } }
        val preview = t.preview(r)
        assertEquals(0,t.budget.used)
        assertTrue(calls.isEmpty())
        assertTrue(t.confirm(preview) is InkResult.Ready)
        assertTrue((t.prepare(r) as InkResult.Ready).cached)
        val final = t.preview(r.copy(action=InkAction.CHECK))
        assertNull(final.stemJpeg)
        assertEquals("原题",final.stemText)
        assertEquals("正确",(t.confirm(final) as InkResult.Ready).report.archive?.summary)
        assertEquals(1,reads)
        assertEquals(3,t.budget.used)
        assertTrue((t.prepare(r) as InkResult.Ready).cached)
        assertEquals(failed(InkError.STALE),t.confirm(preview))
    }

    @Test fun budgetPreflightAndManualOffline() = runBlocking {
        val t = tutor(1) { error("must not call") }
        assertEquals(failed(InkError.BUDGET),t.prepare(request.copy(stem=InkStem.Picture { error("must not read") })))
        assertEquals(InkResult.Offline(v,"本地"),t.offline(v))
        assertEquals(0,t.budget.used)
    }

    @Test fun retriesKeepStemAndAccountForBadResults() = runBlocking {
        var n = 0
        val t = tutor(3) { when (++n) { 1 -> """{"stem":"原题"}"""; 2 -> "invalid"; else -> targeted } }
        val r = request.copy(stem=InkStem.Picture { "jpeg" })
        assertEquals(failed(InkError.BAD_JSON),t.confirm(t.preview(r)))
        assertEquals(2,t.budget.used)
        assertTrue(t.confirm(t.preview(r)) is InkResult.Ready)
        assertEquals(failed(InkError.BUDGET),t.prepare(r.copy(action=InkAction.CHECK)))
    }

    @Test fun unconfiguredProviderDoesNotSpendBudgetAndCanRetry() = runBlocking {
        var configured = false
        val provider = object: CoachTransport {
            override suspend fun complete(system: String,input: String,jpeg: String?) = targeted
            override suspend fun send(system: String,input: String,jpeg: String,dispatch: () -> Unit): String {
                if (!configured) throw CoachFailure(InkError.UNCONFIGURED)
                dispatch()
                return targeted
            }
        }
        val t = InkTutorSession(1,provider,{ _,_ -> "data:image/jpeg;base64,AA==" },{ "" }).apply { bind(sheet()) }
        assertEquals(failed(InkError.UNCONFIGURED),t.confirm(t.preview()))
        assertEquals(0,t.budget.used)
        configured = true
        assertTrue(t.confirm(t.preview()) is InkResult.Ready)
    }

    @Test fun invalidationDuringStemStopsTheSecondCall() = runBlocking {
        val reply = CompletableDeferred<String>()
        val t = tutor { reply.await() }
        val p = t.preview(request.copy(stem=InkStem.Picture { "jpeg" }))
        val result = async(start=CoroutineStart.UNDISPATCHED) { t.confirm(p) }
        t.invalidate(2)
        reply.complete("""{"stem":"not current"}""")
        assertEquals(failed(InkError.STALE),result.await())
        assertEquals(1,t.budget.used)
    }

    @Test fun tooManyStepsAndMissingPictureStayLocal() = runBlocking {
        val t = tutor()
        assertEquals(failed(InkError.MISSING_STEM),t.prepare(request.copy(stem=InkStem.Picture { null })))
        val next = v.copy(revision=2)
        t.bind(sheet((1..33).map { stroke("$it",y=it*.029f) },next))
        assertEquals(failed(InkError.TOO_MANY_STEPS),t.prepare(request.copy(version=next,action=InkAction.CHECK)))
        assertEquals(0,t.budget.used)
    }

    @Test fun busyErasureAndOutOfOrderResult() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val reply = CompletableDeferred<String>()
        val t = tutor { started.complete(Unit); reply.await() }
        val p = t.preview()
        val call = async { t.confirm(p) }
        started.await()
        assertEquals(failed(InkError.BUSY),t.confirm(p))
        t.invalidate(3)
        assertFalse(t.bind(sheet(version=v.copy(revision=2))))
        val empty = v.copy(revision=3)
        assertTrue(t.bind(sheet(emptyList(),empty)))
        reply.complete(hint)
        assertEquals(failed(InkError.STALE),call.await())
        assertEquals(failed(InkError.EMPTY),t.prepare(request.copy(version=empty)))
        assertEquals(1,t.budget.used)
    }

    @Test fun cancellationReleasesGate() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val t = tutor { started.complete(Unit); awaitCancellation() }
        val job = launch { t.confirm(t.preview()) }
        started.await()
        job.cancelAndJoin()
        assertFalse(t.budget.busy)
        assertTrue(t.prepare(request) is InkResult.Preview)
    }

    @Test fun incrementDetectsSameIdEditsAndRebindsUndo() = runBlocking {
        val t = tutor()
        t.confirm(t.preview())
        val changed = v.copy(revision=2)
        t.bind(sheet(listOf(stroke(y=.2f)),changed))
        val stale = t.preview(request.copy(version=changed))
        val back = v.copy(revision=3)
        t.bind(sheet(version=back))
        assertEquals(failed(InkError.STALE),t.confirm(stale))
        val hit = t.prepare(request.copy(version=back)) as InkResult.Ready
        assertEquals(back,hit.report.overlays.single().box.version)
        val other = InkVersion(q.copy(questionId="else"),4)
        t.bind(sheet(version=other))
        assertTrue(t.prepare(request.copy(version=other)) is InkResult.Preview)
    }

    @Test fun badProtocolRejectedAsAWhole() {
        val row = hint.substringAfter("[").substringBefore("]")
        for (bad in listOf(hint+"{}",hint.replace("1","1.2"),hint.replace("1","\"1\""),hint.replace("1","0"),
            hint.replace("1","1,\"x\":4"),hint.replace("1","2,\"step\":1"),hint.replace("hint","error"),
            hint.replace("再想想"," "),hint.replace("积分","X".repeat(41)),hint.replace(row,"$row,$row"),"{}")) {
            assertTrue(bad,runCatching { CoachProtocol.report(bad,v,InkAction.HINT,"题",sheet().steps) }.isFailure)
        }
    }

    @Test fun unorderedFinalBindsOnlyLocallyKnownBoxes() {
        val boxes = sheet(listOf(stroke(),stroke("b",y=.4f))).steps
        val row = hint.substringAfter("[").substringBefore("]").replace("hint","error")
        val raw = check.replace("\"steps\":[]","\"steps\":[${row.replace("1","2")},$row]").replace("[]","[\"漏项\"]")
        val result = (CoachProtocol.report(raw,v,InkAction.CHECK,"题",boxes) as CoachReading.Clear).value
        assertEquals(boxes,result.overlays.map { it.box })
        assertEquals(boxes.first(),result.firstError?.box)
        assertEquals(listOf(1,2),result.independentErrors.map { it.box.step })
        assertEquals(listOf("漏项"),result.archive?.mistakeTags)
        // Old report claims success in its summary while also listing errors. Keep it readable only.
        assertEquals(InkCheckState.INSUFFICIENT,result.checkState)
        assertNull(result.practiceStatus(v))
        assertFalse(result.canArchive(v))
        assertTrue(runCatching { CoachProtocol.report(raw,v,InkAction.CHECK,"题",boxes.take(1)) }.isFailure)
    }

    private val rootError = """{"step":2,"type":"error","shortTip":"符号","detail":"检查移项","knowledgeTag":"等式"}"""
    private val consequence = """{"step":3,"type":"consequence","dependsOnStep":2}"""
    private fun corrections(rows: String) =
        """{"steps":[$rows],"summary":"复查移项","problemType":"方程","mistakeTags":["变号","变号"]}"""

    @Test fun linkedErrorsAreVisibleButNeverSeparateEvidence() = runBlocking {
        val t = tutor(1) { corrections("$consequence,$rootError") }
        val version = v.copy(revision=2)
        val current = request.copy(version=version,action=InkAction.CHECK)
        val page = sheet(listOf(stroke(),stroke("b",y=.3f),stroke("c",y=.5f)),version)
        t.bind(page)
        val report = (t.confirm(t.preview(current)) as InkResult.Ready).report
        assertTrue(report.canArchive(version))
        assertFalse(report.canArchive(v))
        assertEquals(listOf(2,3),report.overlays.map { it.box.step })
        assertEquals(2,report.firstError?.box?.step)
        assertEquals(2,report.overlays.last().dependsOnStep)
        assertEquals("等式",report.independentErrors.single().knowledgeTag)
        assertEquals(listOf("变号"),report.archive?.mistakeTags)
        assertFalse(report.copy(overlays=report.overlays.takeLast(1)).canArchive(version))
        assertFalse(report.copy(action=InkAction.HINT).canArchive(version))
        assertFalse(report.copy(archive=null).canArchive(version))
        val rebound = version.copy(revision=3)
        t.bind(sheet(page.strokes,rebound))
        val cached = t.prepare(current.copy(version=rebound)) as InkResult.Ready
        assertTrue(cached.cached && cached.report.canArchive(rebound))
        assertEquals(2,cached.report.overlays.last().dependsOnStep)
        assertEquals(1,t.budget.used)
    }

    @Test fun danglingForwardCyclicOrLabelledDependenciesRejected() {
        val steps = sheet((1..4).map { stroke("$it",y=it*.2f) }).steps
        val chain = """{"step":4,"type":"consequence","dependsOnStep":3}"""
        val forward = """{"step":1,"type":"consequence","dependsOnStep":2}"""
        val cycle = """{"step":2,"type":"consequence","dependsOnStep":3}"""
        for (rows in listOf(consequence,"$rootError,$forward","$rootError,$consequence,$chain",
            "$cycle,$consequence","$rootError,$rootError","$rootError,${consequence.replace("2}","3}")}",
            "$rootError,${consequence.replace("2}","2,\"knowledgeTag\":\"重复\"}")}")) {
            assertTrue(rows,runCatching { CoachProtocol.report(corrections(rows),v,InkAction.CHECK,text.value,steps) }.isFailure)
        }
    }

    @Test fun limitChangeAtPreviewOrDuringReadRespectsSpentBudgetAndClearStem() = runBlocking {
        val r = request.copy(stem=InkStem.Picture { "photo" })
        val reply = CompletableDeferred<String>()
        val t = tutor(2) { if (it == CoachProtocol.STEM) reply.await() else targeted }
        val p = t.preview(r)
        t.setLimit(1)
        assertEquals(failed(InkError.BUDGET),t.confirm(p))
        assertEquals(0,t.budget.used)
        t.setLimit(2)
        val next = t.preview(r)
        val running = async(start=CoroutineStart.UNDISPATCHED) { t.confirm(next) }
        t.setLimit(0)
        reply.complete("""{"stem":"题目"}""")
        assertEquals(failed(InkError.BUDGET),running.await())
        assertEquals(InkBudget(1,0,false),t.budget)
        t.setLimit(2)
        val retry = t.preview(r)
        assertNull(retry.stemJpeg)
        assertTrue(t.confirm(retry) is InkResult.Ready)
        t.setLimit(0)
        assertTrue((t.prepare(r) as InkResult.Ready).cached)
        assertEquals(2,t.budget.used)
        assertTrue(runCatching { t.setLimit(-1) }.isFailure)
    }

    @Test fun timeoutAndTransportErrorsDoNotPoisonRetry() = runBlocking {
        var calls = 0
        val t = tutor(3) {
            when (++calls) {
                1 -> withTimeout(1) { awaitCancellation() }
                2 -> throw java.io.IOException()
                else -> targeted
            }
        }
        assertEquals(failed(InkError.TIMEOUT),t.confirm(t.preview()))
        assertEquals(failed(InkError.TRANSPORT),t.confirm(t.preview()))
        assertTrue(t.confirm(t.preview()) is InkResult.Ready)
        assertEquals(InkBudget(3,3,false),t.budget)
    }
}
