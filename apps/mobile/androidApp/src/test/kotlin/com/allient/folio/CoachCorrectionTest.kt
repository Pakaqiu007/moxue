package com.allient.folio

import org.junit.Assert.*
import org.junit.Test

class CoachCorrectionTest {
    private val version = InkVersion(InkQuestion("qa", "p", "derivative"), 1)
    private val sheet = InkSheet(version, InkRect(0f,0f,1f,1f), 1f, emptyList(), emptyList(), hasContent = true)
    private val tip = "商法则的分母还需平方，请重新核对分子中复合函数求导后的内层因子，再将两部分通分并整理。"
    private val detail = "先对照题面和原始算式，再按上述规则逐项复算，最后代回原题核验。$tip"
    private val why = "商法则要求分母为 (1+x)²，原式只写成了 1+x。"
    private fun read(raw: String) = (CoachProtocol.regionReport(raw, sheet, InkAction.CHECK) as CoachReading.Clear).value
    private fun checkRow(short: String, explanation: String, summary: String = "首处化简需要重算，请重新核对。") =
        read("""{"stem":"核对作答过程","errors":[{"id":1,"type":"error","box":[0.055,0.605,0.35,0.625],"shortTip":"$short","detail":"$explanation","knowledgeTag":"分步检查","mark":"underline"}],"summary":"$summary","problemType":"计算与推导","mistakeTags":["计算复查"]}""")

    @Test fun definiteOperationMayAppearInEitherFieldOrBoth() {
        for ((short, explanation) in listOf(tip to detail, tip to why, "分母漏平方" to detail,
            "等式两边还需同时平方。" to "只对左侧做了平方，两边操作必须一致。")) {
            val report = checkRow(short, explanation)
            assertEquals(short, InkCheckState.ERRORS, report.checkState)
            assertEquals(short, report.independentErrors.single().shortTip)
            assertEquals(explanation, report.independentErrors.single().detail)
            assertFalse(report.canShowPass(version))
        }
    }

    @Test fun uncertainOrConflictingTextStillCannotMarkOrArchive() {
        for (caveat in listOf("还需补充题干。", "还需看清图片。", "还需确认是否有误。", "分母还需平方吗？",
            "分母可能还需平方。", "是否分母还需平方，暂时不能断定。", "看不清原式。", "分母还需平方，但还需补充题干。",
            "分母还需平方，但是图片太暗，需确认是否漏写。", "分母还需平方，但原式有歧义。",
            "并非分母还需平方。", "全部正确。")) {
            for (report in listOf(checkRow(caveat, detail), checkRow(tip, caveat), checkRow(tip, why, caveat))) {
                assertEquals(caveat, InkCheckState.INSUFFICIENT, report.checkState)
                assertTrue(report.overlays.isEmpty())
                assertFalse(report.canShowPass(version))
                assertFalse(report.canArchive(version))
            }
        }
    }

    @Test fun positiveVerdictDoesNotUseCorrectionException() {
        val sample = """{"checkVersion":2,"status":"verified","coverage":"complete","stem":"计算 2+3","evidence":[{"id":1,"kind":"final","target":"算式结果","box":[0.2,0.4,0.8,0.6],"observed":"5","expected":"5","rule":"2+3=5","result":"match"}],"errors":[],"summary":"算式与结果相符。","problemType":"加法","mistakeTags":[]}"""
        assertTrue(read(sample).canShowPass(version))
        assertFalse(read(sample.replace("算式与结果相符。", "算式与结果相符，分母还需平方。")).canShowPass(version))
    }
}
