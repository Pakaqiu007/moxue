package com.allient.folio

import org.junit.Assert.*
import org.junit.Test

class CoachV10Test {
    private val version = InkVersion(InkQuestion("n","p","q"),1)
    private val sheet = inkSheet(version, NotebookPage(id="p"),InkRect(.08f,.1f,.7f,.48f),1f)
    private fun parse(raw: String) = (CoachProtocol.regionReport(raw,sheet,InkAction.NEXT_STEP) as CoachReading.Clear).value
    private val sample = """{"hints":["写出乘积求导法则。","分别计算两个因子的导数。","将导数的各项提出公因子。","在定义域内寻找导数的零点。","比较各区间内导数的符号。"]}"""
    @Test fun fiveIndependentActionsSurvive() {
        val overlay = parse(sample).overlays.single()
        assertEquals(5,overlay.hintCount)
        assertEquals("比较各区间内导数的符号。",overlay.hintAt(5))
        assertFalse("只教一步" in CoachProtocol.NEXT_STEP)
    }
    @Test fun recoverFiveClosedActionsAndSkipDanglingTail() {
        val partial = parse(sample.dropLast(2)+""","最后""")
        assertTrue(partial.incomplete)
        assertEquals(5,partial.overlays.single().hintCount)
    }
    @Test fun followUpTracksOnlyThisRegionAndRejectsWrongQuestion() {
        val scan = CoachScan(version.question,sheet.area,sheet.strokes)
        val shown = listOf("求导并提取公因子。")
        assertNull(scan.updated(sheet,shown))
        val line=InkStroke("Pen",0,2f,listOf(InkPoint(.1f,.25f,.5f),InkPoint(.3f,.26f,.5f)))
        val outside=line.copy(id="other",points=listOf(InkPoint(.9f,.3f,.5f)))
        fun crop(vararg items:InkStroke) = inkSheet(version,NotebookPage(id="p",strokes=items.toList()),sheet.area,1f)
        val added = requireNotNull(scan.updated(crop(line),shown))
        assertNull(added.updated(crop(line,outside), shown))
        assertTrue(added.changedRow in 38..44)
        assertNotNull(added.updated(crop(),shown))
        assertNotNull(added.updated(crop(line.copy(color=1)),shown))
        assertTrue(runCatching { scan.updated(sheet.copy(version=InkVersion(InkQuestion("other","p","q"),2)),shown) }.isFailure)
        assertTrue("previousHints" in CoachProtocol.regionInput(InkAction.NEXT_STEP,null,scan=added))
        assertFalse("previousHints" in CoachProtocol.regionInput(InkAction.CHECK,null,scan=added))
    }

    @Test fun onlyNewAdviceSurvivesAndDuplicatesCannotReplaceCard() {
        val first = parse(sample).overlays.single()
        val shown = (1..5).map(first::hintAt)
        val failure = runCatching { CoachProtocol.regionReport(sample,sheet,InkAction.NEXT_STEP,shown=shown) }.exceptionOrNull()
        assertEquals(InkError.NO_SPECIFIC_HINT,(failure as CoachFailure).error)
        val rest = CoachProtocol.regionReport(sample,sheet,InkAction.NEXT_STEP,shown=shown.take(3)) as CoachReading.Clear
        assertEquals(2,rest.value.overlays.single().hintCount)
    }

    @Test fun checkAndFollowStopBeforeHandwrittenNeighbour() {
        val anchor = InkRect(.51f,.09f,.92f,.19f)
        val rows = listOf(.22f,.285f,.355f,.425f,.535f).map { InkRect(.54f,it,.73f,it+.03f) }
        var uncertain=false
        val next=continuationBounds(anchor,1f,rows,emptyList()) { uncertain=true }
        assertTrue(uncertain)
        assertTrue(next.bottom in .455f.. .47f)
        assertEquals(next,continuationBounds(anchor.copy(bottom=.33f),1f,rows,emptyList()))
        assertEquals("medium",ThinkingEffort.resolveEffective("auto",true,"NEXT_STEP"))
        assertEquals("off",ThinkingEffort.resolveEffective("off",true,"NEXT_STEP"))
    }

    @Test fun simpleQuestionNoPaddingNoAnswer() {
        val result = parse("""{"hints":["在等式两边同时减去常数项。","在等式两边同时减去常数项","最后答案是 x=7。"]}""")
        assertEquals(1,result.overlays.single().hintCount)
    }
}
