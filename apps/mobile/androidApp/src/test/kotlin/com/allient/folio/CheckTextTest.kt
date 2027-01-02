package com.allient.folio

import org.junit.Assert.*
import org.junit.Test

class CheckTextTest {
    private val version = InkVersion(InkQuestion("fixture","sheet","q"), 1)
    private val sheet = InkSheet(version,InkRect(0f,0f,1f,1f),1f,emptyList(),emptyList(),hasContent=true)
    private val reply = """{"stem":"检查两组整数计算","problemType":"加减法","summary":"加、减两处计算有误。",
        "mistakeTags":["加法","减法"],"errors":[
          {"id":3,"type":"error","box":[0.1,0.5,0.4,0.6],"shortTip":"","detail":"7−4 写成 2，少算了 1，应为 3。","knowledgeTag":"减法"},
          {"id":2,"type":"consequence","dependsOnStep":1,"box":[0.1,0.3,0.4,0.4]},
          {"id":1,"type":"error","box":[0.1,0.1,0.4,0.2],"shortTip":"相加多算了 1，应为 5。","detail":"2+3=5，写成了 6。","knowledgeTag":"加法"}
        ]}"""
    private fun parse(raw:String) = (CoachProtocol.regionReport(raw,sheet,InkAction.CHECK) as CoachReading.Clear).value

    @Test fun recoverOnlyTheMissingCaptionAndKeepBothRoots() {
        val r=parse(reply)
        assertEquals(InkCheckState.ERRORS,r.checkState)
        assertEquals(listOf(1,3),r.independentErrors.map { it.box.step })
        assertEquals(listOf(null,1,null),r.overlays.map { it.dependsOnStep })
        assertEquals("相加多算了 1，应为 5。",r.firstError!!.shortTip)
        assertEquals("7−4 写成 2，少算了 1，应为 3。",r.independentErrors.last().detail)
        assertTrue(r.independentErrors.last().shortTip.contains("应为 3"))
        assertTrue(r.hasValidErrorGraph(version))
        assertFalse(r.canShowPass(version))
    }

    @Test fun missingCaptionMustNotPromoteUncertaintyOrAContradiction() {
        for (text in listOf("", "略", "原式看不清。", "是否漏掉常数项？", "全部正确。")) {
            val r=parse(reply.replace("7−4 写成 2，少算了 1，应为 3。",text))
            assertFalse(text,r.canShowPass(version))
            assertFalse(text,r.canArchive(version))
            assertTrue(text,r.overlays.isEmpty())
            assertNull(text,r.practiceStatus(version))
        }
    }
}
