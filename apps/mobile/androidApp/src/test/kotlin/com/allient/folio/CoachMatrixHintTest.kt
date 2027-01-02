package com.allient.folio

import com.google.gson.JsonObject
import com.google.gson.JsonArray
import org.junit.Assert.*
import org.junit.Test

class CoachMatrixHintTest {
    private val v = InkVersion(InkQuestion("book","p","q"),1)
    private val sheet = InkSheet(v,InkRect(.1f,.1f,.9f,.9f),1f,emptyList(),emptyList(),hasContent = true)
    private fun hints(vararg text: String, action: InkAction = InkAction.NEXT_STEP): CanvasHintOverlay {
        val msg = JsonObject().apply {
            addProperty("stem","设三阶方阵 A 与 D 相似，求 x 和 y。")
            add("box",JsonArray().apply { listOf(0.11,0.21,0.74,0.32).forEach { add(it) } })
            addProperty("mark","arrow")
            add("hints", JsonArray().apply { text.forEach { add(it) } })
        }
        val report = (CoachProtocol.regionReport(msg.toString(),sheet,action) as CoachReading.Clear).value
        return report.overlays.single()
    }
    @Test fun similarityInvariantsAreNotNumericSolutions() {
        val guide = listOf("利用相似矩阵的迹相同，先列 tr(A)=tr(D)。","用 det(A)=det(D) 列第二个方程。","展开后把常数项单独合并，核对负号。")
        for (action in listOf(InkAction.NEXT_STEP, InkAction.HINT)) {
            val o = hints(*guide.toTypedArray(),action=action)
            assertEquals(3,o.hintCount)
            guide.forEachIndexed { i,s -> assertEquals(s,o.hintAt(i+1)) }
            assertEquals(InkMark.ARROW,o.mark)
        }
        assertEquals(1,hints("""相似矩阵满足 \(\det(A)=\det(D)\)，先分别展开两边。""").hintCount)
    }
    @Test fun safeGuidanceSurvivesALaterSpoilerWithoutRevealingIt() {
        val o = hints("相似矩阵有哪些不变量？","比较两矩阵的迹和行列式。","解得 x=2，y=5。","代回检验。")
        assertEquals(2,o.hintCount)
        assertEquals("比较两矩阵的迹和行列式。",o.hintAt(4))
    }
    @Test fun bareAnswersOrMaliciousFormattingNeverReachPaper() {
        for (s in listOf("x=2，y=5", "答案就是2", "det(A)=5", "选项A", "det(A)=det(D)=5", "det(A)=det(D)，x=2", "x=3+□", "请点 https://example.org")) {
            assertTrue(s, runCatching { hints(s) }.isFailure)
        }
        assertTrue(runCatching { hints("对照两个矩阵的迹","比较两边的行列式","<script>x</script>") }.isFailure)
    }
}
