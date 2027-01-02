package com.allient.folio

import org.junit.Assert.*
import org.junit.Test

class CoachMotionTest {
    private val sheet = inkSheet(InkVersion(InkQuestion("n","p","q"),1), NotebookPage(id="p"),InkRect(.08f,.1f,.7f,.48f),1f)
    private val correct = """{"checkVersion":2,"status":"verified","coverage":"complete","stem":"v(t)=4t²-3t+8,求a(5)","problemType":"求加速度","evidence":[{"id":1,"target":"a(t)","kind":"step","rule":"逐项求导","observed":"8t-3","expected":"8t-3","result":"match","box":[0.2,0.4,0.6,0.5]},{"id":2,"target":"a(5)","kind":"final","rule":"8*5-3","observed":"37","expected":"37","result":"match","box":[0.2,0.6,0.5,0.7]}],"errors":[],"mistakeTags":[],"summary":"求导和代入均正确。"}"""
    private fun grade(raw:String,stem:String?=null) = (CoachProtocol.regionReport(raw,sheet,InkAction.CHECK,stem) as CoachReading.Clear).value.checkState
    @Test fun independentDifferentCoefficientsTimesAndSigns() {
        assertEquals(InkCheckState.VERIFIED,grade(correct))
        assertEquals(InkCheckState.VERIFIED,grade(correct.replace("4t²-3t+8","-2t^2+7t").replace("8t-3","-4t+7")
            .replace("a(5)","a(3)").replace("8*5-3","-4*3+7").replace("37","-5")))
        assertEquals(CoachExactMath.Derivative("3x^2+1/2","7/2"),CoachExactMath.derivativeAt("x^3+x/2-9",'x',"-1"))
        assertNull(CoachExactMath.derivativeAt("sin(t)",'t',"2"))
        assertNull(CoachExactMath.derivativeAt("t^99",'t',"2"))
    }
    @Test fun noGradeForMatchingButWrongWorkOrMissingBindings() {
        for(bad in listOf(
            correct.replace("8t-3","8t+3"),correct.replace("37","43").replace("8*5-3","8*5+3"),
            correct.replace("8*5-3","8*5+3"),correct.replace("4t²","4t²+2t"),
            correct.replace("a(5)","a(2)"),correct.replace("a(5)","a(5)或a(6)"),correct.replace("a(5)","a(5)m/s²"),
            correct.replace("4t²","4 4t²"),correct.replace("4t²","4t⁹⁹"),correct.replace("4t²","4t²+x"),
            correct.replace("0.6,0.5,0.7","0.45,0.5,0.7"),correct.replace("完整","部分").replace("complete","partial"),
            correct.replace("求导和代入均正确","看不清是否正确"),correct.replace("逐项求导","错误的规则"),
            correct.substringBefore(",{\"id\":2")+"]"+correct.substringAfter("0.7]}]"),
            correct.replace("a(5)","a(5)或速度"),correct.replace("verified","insufficient")
        )) assertNotEquals(bad,InkCheckState.VERIFIED,grade(bad))
        assertNotEquals(InkCheckState.VERIFIED,grade(correct,"v=4t²+3t+8,求a(5)"))
    }
}
