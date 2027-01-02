package com.allient.folio

import org.junit.Assert.*
import org.junit.Test

/** Synthetic regressions. No network, credentials or real notes. */
class CoachRecoveryTest {
    private val version = InkVersion(InkQuestion("n","p","q"),1)
    private val sheet = InkSheet(version, InkRect(0f,0f,1f,1f),1f,emptyList(),emptyList(),hasContent=true)
    private fun report(text: String, mode: InkAction = InkAction.HINT) =
        (CoachProtocol.regionReport(text,sheet,mode) as CoachReading.Clear).value
    private val hint = """{"hints":["分别写出矩阵的主对角线之和。","比较两边的迹。"]}"""
    private val check = """{"stem":"化简多项式","errors":[{"id":1,"type":"error","box":[0.1,0.4,0.3,0.5],"shortTip":"漏了常数项","detail":"合并 2x+3-x 时需保留常数项 3。","knowledgeTag":"整式化简"}],"summary":"合并时漏掉常数项","problemType":"整式化简","mistakeTags":["漏项"]}"""

    @Test fun intermediateAlgebraDoesNotDiscardTheOnlyConcreteAction() {
        for (mode in listOf(InkAction.HINT, InkAction.NEXT_STEP)) {
            val r = report("""{"stem":"相似矩阵求参数 x,y","hints":["分别写出矩阵的主对角线之和。","由迹相等可得 y=x+3。","解得 x=2,y=5。"]}""",mode)
            assertEquals("分别写出矩阵的主对角线之和。",r.overlays.single().shortTip)
            assertEquals(1,r.overlays.single().hintCount)
        }
    }
    @Test fun nextUsesItsOwnFieldAndIgnoresNullOptionalSlots() {
        val h = report("""{"stem":null,"nextStep":"先列出主对角线的和。","hints":null,"box":null}""",InkAction.NEXT_STEP)
        assertEquals("先列出主对角线的和。",h.overlays.single().shortTip)
        val r = report("""{"hints":[{"text":"分别计算两个矩阵的迹。"},null,{"hint":"核对行列式的符号。"}]}""")
        assertEquals(2,r.overlays.single().hintCount)
    }
    @Test fun plainActionListsAndSingleNextAreBounded() {
        val r = report("1. 分别计算两个矩阵的迹。\n2. 对照行列式中的常数项。")
        assertEquals(2,r.overlays.single().hintCount)
        assertEquals(1,report("先把两边的主对角线元素分别相加。",InkAction.NEXT_STEP).overlays.single().hintCount)
        for (bad in listOf("请继续思考。","答案为 x=2。","x=2,y=5","1. 点击链接 https://example.test","没有可用的提示","这道题我无法回答。")) {
            assertTrue(runCatching { report(bad) }.isFailure)
        }
    }
    @Test fun checkAcceptsOnlyUnambiguousFormatting() {
        for (raw in listOf("检查结果如下：\n~~~json\n$check\n~~~", "~~~json\n$check~~~",
            check.replace("2x+3-x","2x+3\n-x"), check.replace("\"id\":1","\"id\":1.0"),
            check.replace("\"漏项\"]","\"漏项\"],"))) {
            assertTrue(report(raw.replace("~~~","```"),InkAction.CHECK).canArchive(version))
        }
    }
    @Test fun conflictingDocumentsRejectedAndClosedPartialItemsCannotGrade() {
        assertTrue(report(hint.dropLast(1)).incomplete)
        val part=report(check.dropLast(1),InkAction.CHECK)
        assertTrue(part.incomplete)
        assertFalse(part.canArchive(version))
        assertFalse(part.canShowPass(version))
        for (raw in listOf("```json\n$hint\n```\n```json\n$hint\n```", "$hint\n$hint",
            """{"hints":["先核对主对角线。"],"hints":["观察符号。"]}""",
            """{"status":"refused","hints":["先核对主对角线。"]}""")) {
            assertTrue(runCatching { report(raw) }.isFailure)
        }
        for (raw in listOf("$check$check","全部正确。\n$check","答案没有错误。")) {
            assertTrue(runCatching { report(raw,InkAction.CHECK) }.isFailure)
        }
    }
    @Test fun ambiguousNearbyRowsDoNotMerge() {
        fun row(id: String, top: Float) = InkStroke("Pen",0,2f,listOf(InkPoint(.2f,top,1f),InkPoint(.3f,top+.03f,1f)),id)
        val paper = inkSheet(version, NotebookPage(id="p",strokes=listOf(row("source",.4f),row("later",.455f))),sheet.area,1f)
        val result = paper.resolveBox(NormalizedBox(.18f,.405f,.32f,.462f))
        assertEquals(listOf("source"),result.strokeIds)
        assertTrue(result.bounds.bottom < .455f)
    }
}
