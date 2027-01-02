package com.allient.folio

import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test

class CoachSymbolCheckTest {
    private val v = InkVersion(InkQuestion("book","p","q"),1)
    private val sheet = InkSheet(v,InkRect(.1f,.1f,.9f,.9f),1f,emptyList(),emptyList(),hasContent = true)
    private val mistake = """{"checkVersion":2,"status":"errors","coverage":"partial","stem":"设矩阵 A 与对角矩阵 D 相似，求 x,y","problemType":"矩阵相似求参数","mistakeTags":["行列式化简"],"summary":"行列式展开合并常数时漏项。","evidence":[{"id":1,"kind":"step","target":"det(A)","observed":"4x","expected":"4x-3","rule":"6x+2+2-(3+2x+4)","result":"mismatch","box":[0.2,0.62,0.36,0.72]}],"errors":[{"id":1,"type":"error","evidenceId":1,"box":[0.2,0.62,0.36,0.72],"shortTip":"合并常数项","guide":"括号外的常数都算上了吗？","detail":"4x 应为 4x−3。","knowledgeTag":"行列式","mark":"underline","span":"whole"},{"id":2,"type":"consequence","dependsOnStep":1,"box":[0.21,0.8,0.45,0.91]}]}"""
    private fun parse(raw: String) = (CoachProtocol.regionReport(raw,sheet,InkAction.CHECK) as CoachReading.Clear).value
    private fun noGrade(raw: String) {
        val r = parse(raw)
        assertFalse(r.canArchive(v))
        assertFalse(r.canShowPass(v))
        assertNull(r.practiceStatus(v))
        assertTrue(r.overlays.isEmpty())
    }
    @Test fun determinantStepIsMarkedBeforeTheDependentAnswer() {
        val r = parse(mistake)
        assertEquals(InkCheckState.ERRORS,r.checkState)
        assertEquals(1,r.independentErrors.size)
        assertEquals(1,r.overlays.last().dependsOnStep)
        assertTrue(r.canArchive(v))
        assertFalse(r.canShowPass(v))
        assertFalse(r.canArchive(v.copy(revision = 2)))
        assertTrue(r.check!!.evidence.contains("4x-3"))
    }
    @Test fun inconclusiveResponseDoesNotTellStudentToFinishAnAlreadyWrittenAnswer() {
        val r = parse("""{"checkVersion":2,"status":"insufficient","summary":"证据不足","errors":[]}""")
        assertFalse(r.archive!!.summary.contains("补充完整作答"))
        assertFalse(r.canShowPass(v))
        assertFalse(r.canArchive(v))
        assertTrue(r.overlays.isEmpty())
    }
    @Test fun conflictingOrUnparseableMathNeverLabelsAStudentWrong() {
        for (x in listOf("4x-3", "4*x−3", "-3+4x", "1/0", "x+?", "(x^10000)^9999", "ln(x)")) {
            noGrade(mistake.replace("\"4x\"","\"$x\""))
        }
        noGrade(mistake.replace("3+2x+4", "3+2x+5"))
        noGrade(mistake.replace("mismatch","match"))
    }
}
