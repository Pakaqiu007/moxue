package com.allient.folio

import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test

class CoachExamAuditTest {
    private val version = InkVersion(InkQuestion("book", "p", "q"), 1)
    private val sheet = InkSheet(version, InkRect(.1f,.1f,.9f,.9f), 1f, emptyList(), emptyList(), hasContent = true)
    private val a = """[[2,2,1],[1,3,1],[1,2,"x"]]"""
    private val stem = "设矩阵 A=[[2,2,1],[1,3,1],[1,2,x]] 与 D=diag(y,1,1) 相似，求 x,y"
    private val upper = "[0.1,0.2,0.5,0.3]"
    private val lower = "[0.1,0.4,0.5,0.5]"
    private val trace = """{"kind":"trace","matrix":$a,"observed":"x+5","box":$upper}"""
    private val determinant = """{"kind":"determinant","matrix":$a,"observed":"4x","box":$lower}"""

    private fun parse(raw: String) =
        (CoachProtocol.regionReport(raw, sheet, InkAction.CHECK) as CoachReading.Clear).value

    private fun audit(work: String, question: String = stem) = parse(
        """{"checkVersion":2,"status":"recheck","stem":"$question","problemType":"分步复算","work":[$work]}"""
    )

    private fun simplify(expression: String, observed: String) = audit(
        """{"kind":"simplify","expression":"$expression","observed":"$observed","box":$upper}""", "化简下式"
    )

    private fun undecided(report: InkReport) {
        assertEquals(InkCheckState.INSUFFICIENT, report.checkState)
        assertTrue(report.overlays.isEmpty())
        assertFalse(report.canShowPass(version))
        assertFalse(report.canArchive(version))
        assertNull(report.practiceStatus(version))
    }

    @Test fun sarrusShowsTheSignedProductsAtTheFirstIncorrectLine() {
        val r = audit("$trace,$determinant")
        assertTrue(r.canArchive(version))
        assertFalse(r.canShowPass(version))
        assertTrue(r.check!!.evidence.contains("复算为 x+5"))
        val mark = r.overlays.single()
        assertEquals(NormalizedBox(.1f,.4f,.5f,.5f), mark.normalizedBox)
        assertTrue(mark.shortTip.contains("常数项"))
        assertTrue(mark.shortTip.contains("应为 4x-3"))
        assertTrue(mark.shortTip.length <= 24)
        assertTrue(mark.detail.contains("6x+2+2-(3+2x+4)=4x-3"))
        val other = determinant.replace(a, "[[1,2,3],[4,5,6],[7,8,10]]").replace("4x","3")
        val sign = audit(other, "计算行列式").overlays.single()
        assertTrue(sign.detail.contains("50+84+96-(105+80+48)=-3"))
        assertTrue(sign.shortTip.contains("符号"))
    }

    @Test fun evenSeveralCorrectTranscriptionsCannotVerifyTheQuestion() {
        undecided(audit(trace))
        undecided(audit("$trace," + determinant.replace("4x","-3+4*x")))
        val report = audit(trace.replace("x+5","x+6") + ",$determinant")
        assertEquals(2,report.independentErrors.size)
        assertEquals(listOf("矩阵的迹","行列式"),report.independentErrors.map { it.knowledgeTag })
        assertEquals(NormalizedBox(.1f,.4f,.5f,.5f),report.overlays.last().normalizedBox)
        val first = requireNotNull(report.firstError)
        assertTrue(first.detail.contains("2+3+x=x+5"))
        assertEquals(NormalizedBox(.1f,.2f,.5f,.3f), first.normalizedBox)
    }

    @Test fun orderFourExpansionChecksAllTermsAndTheirSigns() {
        val dense = """[["x",2,1,-3],[1,"x",-2,1],[2,-1,"x",3],[1,3,-1,"x"]]"""
        val correct = determinant.replace(a, dense).replace("4x", "x^4-3x^2-24x-31")
        undecided(audit(correct, "计算四阶行列式"))
        val r = audit(correct.replace("-24x","+24x"), "计算四阶行列式")
        val mark = r.overlays.single()
        assertTrue(mark.detail.contains("按第一行展开"))
        assertTrue(mark.detail.contains("=x^4-3x^2-24x-31"))
        assertTrue(mark.shortTip.contains("符号"))
        val formula = mark.detail.substringAfter("按第一行展开，").substringBefore('=')
        assertEquals(true, CoachExactMath.equivalent(formula, "x^4-3x^2-24x-31"))
    }

    @Test fun highDegreePolynomialAndKineticEnergyAreCheckedAsExactExpressions() {
        val product = "(x^2-3x+2)^5"
        val expanded = "x^10-15x^9+100x^8-390x^7+985x^6-1683x^5+1970x^4-1560x^3+800x^2-240x+32"
        undecided(simplify(product, expanded))
        val coefficient = simplify(product, expanded.replace("1683","1682")).overlays.single()
        assertTrue(coefficient.shortTip.contains("系数"))
        assertTrue(coefficient.shortTip.length <= 24)
        assertTrue(coefficient.detail.contains(expanded))
        val energy = "m*(v^2-u^2)/2"
        undecided(simplify(energy,"(v²-u²)*m/2"))
        assertTrue(simplify(energy,"m*v^2/2+m*u^2/2").overlays.single().shortTip.contains("符号"))
        assertTrue(simplify(energy,"m*v^2-m*u^2/2").overlays.single().shortTip.contains("系数"))
    }

    @Test fun invalidOrContradictoryReadingsDoNotSelectAnError() {
        val changed = determinant.replace("1,3,1","1,4,1")
        undecided(audit(changed))
        undecided(audit("$trace,$changed", "对同一矩阵复算"))
        undecided(audit("$trace," + determinant.replace(lower,"[0.101,0.2,0.5,0.3]")))
        undecided(audit("$determinant," + determinant.replace(lower,upper).replace("4x","4x-3")))
        undecided(audit(determinant.replaceFirst("{", "{\"expected\":\"4x-3\",")))
        undecided(audit(determinant.replace(a, "[[1,2],[3]]")))
        for (bad in listOf("1/0", "x/(x-x+1)", "4x=0", "1e-3", "x^13", "(a+b+c+d+x+y+z)^8",
                "sin(x)", "4x?", "<script>1</script>", "javascript:1", "x\u202e+3")) {
            undecided(audit(determinant.replace("4x", bad)))
            undecided(simplify(bad, "0"))
        }
    }

    private val verified = """
        {"checkVersion":2,"status":"verified","coverage":"complete","stem":"$stem",
        "problemType":"相似矩阵求参数","errors":[],"mistakeTags":[],"summary":"迹、行列式和参数均相符。",
        "evidence":[
          {"id":1,"kind":"step","target":"tr(A)","box":$upper,"observed":"5+x","expected":"x+5","rule":"2+3+x","result":"match"},
          {"id":2,"kind":"step","target":"det(A)","box":$lower,"observed":"4*x-3","expected":"4x-3","rule":"6x+2+2-(3+2x+4)","result":"match"},
          {"id":3,"kind":"step","target":"由迹求y","box":[0.1,0.6,0.5,0.7],"observed":"3+x","expected":"x+3","rule":"y=x+3","result":"match"},
          {"id":4,"kind":"final","target":"参数","box":[0.1,0.8,0.5,0.9],"observed":"x=2,y=5","expected":"x=2,y=5","rule":"联立迹和行列式","result":"match"}
        ]}
    """.trimIndent()

    @Test fun explicitSimilarityChecksBothParametersAndAllowsAnAssignmentRule() {
        val report = parse(verified)
        assertTrue(report.canShowPass(version))
        assertFalse(report.canShowPass(version.copy(revision = 2)))
        assertTrue(report.check!!.evidence.contains("y=x+3"))
        for (sample in listOf(
            verified.replace(stem, "已知 A 与 D 相似，求 x,y"),
            verified.replace("1,2,x","1,2,x+1"),
            verified.replace("x=2,y=5","x=2,y=6"),
            verified.replace("x=2,y=5","x=3,y=6"),
            verified.replace("y=x+3","y=x+4"),
            verified.replace("y=x+3","y=x+99=x+3"),
            verified.replace("y=x+3","z=x+3"),
            verified.replace("6x+2+2-(3+2x+4)","相似矩阵行列式相同"),
            verified.replace("6x+2+2-(3+2x+4)","1/0"),
            verified.replace("迹、行列式和参数均相符。","行列式缺少常数项。"),
            verified.replace("相似矩阵求参数","矩阵初等行变换"),
            verified.replace(upper,lower),
        )) undecided(parse(sample))
        for (index in listOf(0,1,3)) {
            val root = JsonParser.parseString(verified).asJsonObject
            root.getAsJsonArray("evidence").remove(index)
            undecided(parse(root.toString()))
        }
    }

    @Test fun traceAndDeterminantAreInsufficientForADefectiveMatrix() {
        val diagonal = listOf("y","1","1")
        val defective = listOf(listOf("x","1","0"), listOf("0","1","0"), listOf("0","0","5"))
        // Trace and determinant force x=1 and y=5 but the eigenspace at 1 has dimension one.
        assertNull(CoachExactMath.similarity(defective, diagonal))
        val dependent = listOf(listOf("x","0"), listOf("0","1"))
        assertNull(CoachExactMath.similarity(dependent, listOf("y","1")))
        val four = listOf(listOf("2","2","1","0"), listOf("1","3","1","0"),
            listOf("1","2","x","0"), listOf("0","0","0","3"))
        val proof = requireNotNull(CoachExactMath.similarity(four, diagonal + "3"))
        assertEquals("12x-9", proof.determinant.a)
        assertEquals("2", proof.x)
        assertEquals("5", proof.y)
    }

    @Test fun matchingModelAnswersCannotOverrideTheOriginalPolynomial() {
        val raw = """{"checkVersion":2,"status":"verified","coverage":"complete","stem":"化简 (x^3+1)(x^3-1)",
            "problemType":"平方差","summary":"两个乘积与结果一致。","errors":[],"mistakeTags":[],
            "evidence":[
              {"id":1,"kind":"step","target":"展开","box":$upper,"observed":"x^6-1","expected":"x^6-1","rule":"(x^3)^2-1","result":"match"},
              {"id":2,"kind":"final","target":"化简结果","box":$lower,"observed":"x^6-1","expected":"x^6-1","rule":"合并同类项","result":"match"}
            ]}"""
        assertTrue(parse(raw).canShowPass(version))
        undecided(parse(raw.replace("x^6-1","x^6+1").replace("(x^3)^2-1","(x^3)^2+1")))
    }

    @Test fun explicitOmissionIsDifferentFromAnUncertainReading() {
        val raw = """{"stem":"展开行列式","problemType":"矩阵","summary":"迹无误，行列式缺少常数项。",
            "mistakeTags":["常数项"],"errors":[{"id":1,"type":"error","box":$lower,
            "shortTip":"漏掉常数项","detail":"展开后应为 4x-3。","knowledgeTag":"行列式"}]}"""
        assertTrue(parse(raw).canArchive(version))
        assertTrue(parse(raw.replace("缺少常数项","缺少一个负号")).canArchive(version))
        for (reason in listOf("缺少题干", "缺少依据", "可能缺少常数项", "疑似缺少负号", "负号看不清", "缺少负号的证据")) {
            undecided(parse(raw.replace("缺少常数项", reason)))
        }
    }
}
