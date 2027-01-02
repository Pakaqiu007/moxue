package com.allient.folio

import com.google.gson.Gson
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class CoachV9Test {
    private val q=InkQuestion("book","p","question")
    private val v=InkVersion(q,1L)
    private val rect=InkRect(.05f,.1f,.54f,.2f)
    private val page=NotebookPage(id="p",texts=listOf(InkText(text="3x+7=22",x=.1f,y=.16f)))
    private val sheet=inkSheet(v,page,rect,1f)
    private val hint="""{"hints":["先在等式两边同时减去常数项。"]}"""

    @Test fun unlimitedIsNotAnotherCeilingAndNeverReusesNextStep()=runBlocking {
        var renders=0;var sends=0
        val t=InkTutorSession(null,CoachTransport { _,_,_ -> sends++;hint },
            {_,_->error("strip")},{""},renderRegion={_,_-> InkRenderedRegion("jpeg"+(++renders),200,100,true) })
        check(t.bind(sheet))
        repeat(128) {
            val p=t.prepare(InkRequest(v,InkAction.NEXT_STEP,InkStem.Region())) as InkResult.Preview
            assertEquals("jpeg"+(it+1),p.value.answerJpeg)
            val r=t.confirm(p.value) as InkResult.Ready
            assertFalse(r.cached)
            assertEquals(it+1,t.budget.used)
        }
        assertEquals(128,sends)
        t.setLimit(6)
        assertEquals(InkError.BUDGET,(t.prepare(InkRequest(v,InkAction.NEXT_STEP,InkStem.Region())) as InkResult.Failed).error)
        t.setLimit(null)
        assertEquals(128,t.budget.used)
    }

    @Test fun growsOnlyThroughConnectedWritingInColumn() {
        val rows=listOf(InkRect(.1f,.22f,.24f,.25f),InkRect(.11f,.27f,.21f,.3f),InkRect(.13f,.31f,.28f,.34f))
        val others=listOf(InkRect(.6f,.21f,.8f,.44f),InkRect(.13f,.4f,.3f,.42f))
        repeat(3) { n ->
            val area=continuationBounds(rect,1f,others+rows.take(n+1),listOf(InkRect(.08f,.36f,.42f,.39f)))
            assertTrue(area.bottom>rows[n].bottom && area.bottom<.36f)
            assertEquals(rect.left,area.left);assertEquals(rect.right,area.right)
        }
        assertEquals(rect,continuationBounds(rect,1f,others,emptyList()))
    }

    @Test fun partialWireKeepsOnlyClosedItemsAndNeverGrades() {
        val partial=hint.dropLast(2)+",\"还没写完"
        val event="""data: {"choices":[{"delta":{"content":VALUE},"finish_reason":"length"}]}""".replace("VALUE",Gson().toJson(partial))
        for (s in listOf(event,event.replace("\"length\"","null"))) {
            val recovered=CoachWire.readAction(s.reader().buffered(),false,InkAction.NEXT_STEP)
            val result=(CoachProtocol.regionReport(recovered,sheet,InkAction.NEXT_STEP) as CoachReading.Clear).value
            assertTrue(result.incomplete)
            assertEquals(1,result.overlays.single().hintCount)
        }
        val row="""{"stem":"求一次方程的解","errors":[{"type":"error","box":[0.1,0.2,0.4,0.6],"shortTip":"移项后应变号","knowledgeTag":"移项","detail":"两侧同时减去常数项，不能再加一次。"}"""
        val r=(CoachProtocol.regionReport(row+",{\"type\":",sheet,InkAction.CHECK) as CoachReading.Clear).value
        assertTrue(r.incomplete)
        assertNotNull(r.firstError)
        assertFalse(r.canShowPass(v));assertFalse(r.canArchive(v));assertNull(r.practiceStatus(v))
        for (bad in listOf("""{"status":"verified","errors":[]""",row+"""],"status":"verified"""", """{"errors":[{"type":""""))
            assertNull(CoachFragments.recover(bad,InkAction.CHECK))
        assertNull(CoachFragments.recover("""{"hints":["半句""",InkAction.NEXT_STEP))
    }
    @Test fun noBoxAnchorsToLastWritingAndInterruptedEventKeepsClosedHint() {
        val row = InkStepBox(v,2,InkRect(.1f,.18f,.25f,.19f),listOf("new"),4)
        val s = sheet.copy(steps=listOf(row))
        val event = """data: {"choices":[{"delta":{"content":VALUE}}]}""".replace("VALUE",Gson().toJson(hint))
        val recovered = CoachWire.readAction((event+"\ndata: {\"choices\":[").reader().buffered(),false,InkAction.NEXT_STEP)
        val r = (CoachProtocol.regionReport(recovered,s,InkAction.NEXT_STEP) as CoachReading.Clear).value
        assertTrue(r.incomplete)
        assertEquals(.8f,r.overlays.single().normalizedBox!!.y1,.001f)
    }

    @Test fun extractAnActionWithoutRevealingTheAnswer() {
        assertTrue("JSON" in CoachProtocol.NEXT_STEP)
        val text = """{"hints":["把两个迹列成相等的方程，可得 y=x+3。"]}"""
        val report = (CoachProtocol.regionReport(text,sheet,InkAction.NEXT_STEP) as CoachReading.Clear).value
        assertEquals("把两个迹列成相等的方程。",report.overlays.single().shortTip)
        val mixed = """{"hints":["联立两个关于参数的等式","所以 x=5。"]}"""
        val safe = (CoachProtocol.regionReport(mixed,sheet,InkAction.NEXT_STEP) as CoachReading.Clear).value
        assertEquals(1,safe.overlays.single().hintCount)
        assertEquals("联立两个关于参数的等式",safe.overlays.single().shortTip)
        for (bad in listOf("所以 x=5。","写出最后的答案，x=5。","先观察，解得x=5。")) {
            assertTrue(runCatching { CoachProtocol.regionReport(Gson().toJson(mapOf("hints" to listOf(bad))),sheet,InkAction.NEXT_STEP) }.isFailure)
        }
    }

    @Test fun signedProductsAndSuffixAreComputed() {
        val m=listOf(listOf("2","2","1"),listOf("1","3","1"),listOf("1","2","x"))
        assertEquals("2+2-3-4=-3",CoachExactMath.constantSum(m))
        val stem = "A=[[2,2,1],[1,3,1],[1,2,x]]"
        assertEquals("常数项 2+2-3-4=-3，因此 det(A)=4x-3",CoachChecks.determinantNote(stem,"漏了常数项","det(A)=4x-3"))
        assertNull(CoachChecks.determinantNote(stem,"漏了常数项","det(A)=4x-5"))
        assertEquals("3+2-3-6=-4",CoachExactMath.constantSum(m.mapIndexed { i,row -> if(i==0) listOf("3","3","1") else row }))
        val ink=listOf(ScreenRect(10f,12f,22f,14f),ScreenRect(10f,19f,22f,21f),ScreenRect(32f,8f,50f,27f))
        assertEquals(ink.last(),CoachCheckMarks.resultInk(ScreenRect(10f,8f,50f,27f),ink))
    }
}
