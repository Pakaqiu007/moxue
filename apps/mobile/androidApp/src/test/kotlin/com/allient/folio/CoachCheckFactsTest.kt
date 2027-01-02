package com.allient.folio

import com.google.gson.JsonParser
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class CoachCheckFactsTest {
    private val v = InkVersion(InkQuestion("book","p","q"),1)
    private val sheet = InkSheet(v,InkRect(.1f,.1f,.9f,.9f),1f,emptyList(),emptyList(),hasContent = true)
    private val verified = """{"checkVersion":2,"status":"verified","coverage":"complete","stem":"计算 2+3","evidence":[{"id":1,"kind":"final","target":"算式结果","box":[0.2,0.4,0.8,0.6],"observed":"5","expected":"5","rule":"2+3=5","result":"match"}],"errors":[],"summary":"算式与结果相符。","problemType":"加法","mistakeTags":[]}"""
    private val mistake = """{"checkVersion":2,"status":"errors","coverage":"partial","stem":"矩阵第三行减第一行的三倍","problemType":"初等行变换","mistakeTags":["符号"],"summary":"第4列符号需修正。","evidence":[{"id":1,"kind":"row_op","target":"R3 第4列","observed":"4","expected":"3","rule":"R3-3R1","result":"mismatch","inputs":["-3","-2","3"],"box":[0.12,0.34,0.45,0.68]}],"errors":[{"id":1,"type":"error","box":[0.12,0.34,0.45,0.68],"evidenceId":1,"shortTip":"核对负号","detail":"写成了 4，应为 3。","knowledgeTag":"初等行变换"},{"id":2,"box":[0.2,0.7,0.6,0.9],"type":"consequence","dependsOnStep":1}]}"""
    private fun parse(s: String) = (CoachProtocol.regionReport(s,sheet,InkAction.CHECK) as CoachReading.Clear).value
    private fun notGraded(s: String) {
        val result = try { CoachProtocol.regionReport(s,sheet,InkAction.CHECK) }
            catch (_: CoachFailure) { return }
            catch (_: IllegalArgumentException) { return }
        if (result is CoachReading.Clear) {
            val r = result.value
            assertFalse(r.canShowPass(v))
            assertFalse(r.canArchive(v))
            assertNull(r.practiceStatus(v))
            assertTrue(r.overlays.isEmpty())
        }
    }

    @Test fun incompleteOrConflictingResponsesNeverGrade() {
        val empty = parse("""{"errors":[]}""")
        assertEquals(InkCheckState.INSUFFICIENT,empty.checkState)
        assertFalse(empty.canShowPass(v))
        assertNull(empty.practiceStatus(v))
        assertEquals(InkCheckState.UNANSWERED,parse("""{"checkVersion":2,"status":"unanswered","errors":[],"summary":"还没看到作答"}""").checkState)
        assertEquals(InkCheckState.UNANSWERED,parse("""{"errors":[],"summary":"尚未看到解题步骤","mistakeTags":[]}""").checkState)
        assertTrue(CoachProtocol.regionReport("""{"status":"needs_review","reason":"symbol"}""",sheet,InkAction.CHECK) is CoachReading.Unclear)
        for (sample in listOf(
            """{"errors":[],"verification":"正确","summary":"全部正确"}""",
            """{"errors":[],"status":"unknown"}""",
            """{"status":"ok","steps":[],"summary":"已核对"}""",
            """{"errors":[],"steps":[{"type":"error"}]}""",
            """{"errors":[{"box":[0.1,0.1,0.8,0.8]}]}""",
            """{"errors":[{"box":[12,20,111,333]}]}""",
            """{"status":"needs_review","reason":"symbol","errors":[]}""",
            "```json\n{\"errors\":[]}\n```\n{\"status\":\"needs_review\"}",
            verified.replace("\"checkVersion\":2","\"checkVersion\":2,\"answered\":false"),
            verified.replace("\"id\":1","\"id\":1,\"correct\":false"),
            verified.replace("verified","needs_review"), verified.replace("verified","unanswered"),
            verified.replace("complete","partial"), verified.replace("final","step"),
            verified.replace("\"match\"","\"mismatch\""),verified.replace("相符","有误"),
            verified.replace("算式与结果相符。","还没看到作答"), verified.replace("算式与结果相符。","只写了草稿"),
            verified.replace("\"5\"","\"6\""), verified.replace("2+3=5","2+3=9"),
            verified.replace("\"5\"","\"正确\""),verified.replace("0.2,0.4","0.5,0.7"),
            verified.replace("\"mistakeTags\":[]","\"mistakeTags\":[\"符号\"]"),
            verified.replace("\"checkVersion\":2","\"checkVersion\":2,\"verification\":true")
        )) notGraded(sample)
        for (name in listOf("checkVersion","status","evidence","summary","problemType","stem","coverage","errors","mistakeTags")) {
            val value = JsonParser.parseString(verified).asJsonObject
            value.remove(name)
            notGraded(value.toString())
        }
        for (name in listOf("id","kind","target","box","observed","expected","rule","result")) {
            val value = JsonParser.parseString(verified).asJsonObject
            value.getAsJsonArray("evidence")[0].asJsonObject.remove(name)
            notGraded(value.toString())
        }
    }

    @Test fun comparableFactsAvoidTreatingSpellingAsAMistake() {
        fun correction(observed: String, expected: String): String {
            val root = JsonParser.parseString(mistake).asJsonObject
            root.addProperty("stem","解方程")
            root.addProperty("problemType","一元一次方程")
            val fact = root.getAsJsonArray("evidence")[0].asJsonObject
            fact.remove("inputs")
            fact.addProperty("target","移项系数")
            fact.addProperty("kind","step")
            fact.addProperty("observed",observed)
            fact.addProperty("expected",expected)
            fact.addProperty("rule","比较移项后系数")
            return root.toString()
        }
        for ((written,expected) in listOf("0.5" to "1/2", """\frac{2}{4}""" to "1/2", "x=3" to "x=3.0",
            "x+1" to "1+x", "1/0" to "0", "3" to "?" )) notGraded(correction(written,expected))
        assertTrue(parse(correction("4","3")).canArchive(v))
        val legacy = """{"steps":[],"summary":"正确","problemType":"加法","mistakeTags":[]}"""
        val r = (CoachProtocol.report(legacy,v,InkAction.CHECK,"2+3",emptyList()) as CoachReading.Clear).value
        assertEquals(InkCheckState.INSUFFICIENT,r.checkState)
        assertNull(r.practiceStatus(v))
        assertFalse(r.canShowPass(v))
    }

    @Test fun passRequiresCurrentVersionAndFacts() {
        val r = parse(verified)
        assertEquals(InkCheckState.VERIFIED,r.checkState)
        assertTrue(r.canShowPass(v))
        assertFalse(r.canShowPass(v.copy(revision = 2)))
        assertFalse(r.canArchive(v))
        assertEquals("passed",r.practiceStatus(v))
        assertNull(r.practiceStatus(v.copy(revision = 2)))
        assertTrue(r.check!!.evidence.contains("2+3=5"))
        assertFalse(r.copy(check = null).canShowPass(v))
        assertFalse(r.copy(check = InkCheck(InkCheckState.VERIFIED)).canShowPass(v))
        assertFalse(r.copy(action = InkAction.HINT).canShowPass(v))
    }

    @Test fun aContradictorySummaryKeepsFactsWithoutPassingOrArchiving() {
        fun withSummary(s:String)=parse(verified.replace("算式与结果相符。",s))
        for (summary in listOf("验算不通过。","等式不成立。","结论不相符。","结果不吻合。","题目被裁掉，不能判定正确。",
            "2+3=6，等式成立。","学生写 6，核对通过。","答案是 4。","没有作答。","笔迹难辨。","……")) {
            val r=withSummary(summary)
            assertFalse(summary,r.canShowPass(v))
            assertFalse(r.canArchive(v))
            assertEquals(InkCheckState.INSUFFICIENT,r.checkState)
            assertTrue(r.check!!.evidence.contains("2+3=5"))
        }
        for (summary in listOf("验算通过。","2+3=5，等式成立。","各步相符。","作答与验算结果吻合。","2+3=5，学生也写了 5。"))
            assertTrue(summary,withSummary(summary).canShowPass(v))
        for (stem in listOf("求出 9−2 的值。","请计算 9-2。","已知 9-2，求差。"))
            notGraded(verified.replace("计算 2+3",stem))
    }

    @Test fun signedRowCorrectionNeedsAnActualMismatchAndAnEarlierCause() {
        val r = parse(mistake)
        assertEquals(InkCheckState.ERRORS,r.checkState)
        assertTrue(r.canArchive(v))
        assertFalse(r.canShowPass(v))
        assertEquals("needs_review",r.practiceStatus(v))
        assertEquals(1,r.independentErrors.size)
        assertEquals(1,r.overlays[1].dependsOnStep)
        assertTrue(r.check!!.evidence.contains("读到 4"))
        listOf(
            mistake.replace("\"expected\":\"3\"","\"expected\":\"5\""),
            mistake.replace("\"observed\":\"4\"","\"observed\":\"3\""),
            mistake.replace("R3-3R1","R3-2R1"), mistake.replace("\"-2\"","\"2\""),mistake.replace("errors\",\"coverage","verified\",\"coverage"),
            mistake.replace("\"evidenceId\":1","\"evidenceId\":2"),
            mistake.replace("\"dependsOnStep\":1","\"dependsOnStep\":3"),
            mistake.replace("第4列符号需修正。","全部正确"),
            mistake.replace("0.12,0.34","-0.1,0.3"),
            mistake.replace("\"detail\"","\"unused\"")
        ).forEach(::notGraded)
    }

    @Test fun completeRowVerifiedOnlyWhenAllColumnsAndResultAgree() {
        val root = JsonParser.parseString(verified).asJsonObject
        root.addProperty("stem","矩阵第二行减第一行的三倍")
        root.addProperty("problemType","初等行变换")
        val facts = root.getAsJsonArray("evidence")
        val final = facts[0].asJsonObject
        final.addProperty("target","结果行")
        final.addProperty("observed","(0,3)")
        final.addProperty("expected","(0,3)")
        final.addProperty("rule","逐列消元后的行")
        val row = JsonParser.parseString(mistake).asJsonObject.getAsJsonArray("evidence")[0].asJsonObject
        row.addProperty("id",2)
        row.addProperty("rule","R2-3R1")
        row.addProperty("target","R2 第2列")
        row.addProperty("observed","3")
        row.addProperty("result","match")
        row.addProperty("column",2)
        row.addProperty("columns",2)
        facts.add(row)
        notGraded(root.toString())
        val first = row.deepCopy()
        first.addProperty("id",3)
        first.addProperty("column",1)
        first.addProperty("target","R2 第1列")
        first.addProperty("observed","0")
        first.addProperty("expected","0")
        first.add("inputs",JsonParser.parseString("""["3","1","3"]"""))
        facts.add(first)
        val good = root.toString()
        assertTrue(parse(good).canShowPass(v))
        notGraded(good.replace("(0,3)","(0,-3)"))
        notGraded(good.replace("\"columns\":2","\"columns\":3"))
        notGraded(good.replace("\"column\":2","\"column\":1"))
        notGraded(good.replace("R2 第2列","R2 第1列"))
    }

    @Test fun retryUnconfirmedGradeWithoutCachingThenReuseVerifiedResult() = runBlocking {
        var calls = 0
        val tutor = InkTutorSession(2,CoachTransport { _,_,_ -> if (++calls == 1) """{"errors":[]}""" else verified },
            { _,_ -> "synthetic" }, { "" })
        tutor.bind(sheet)
        val req = InkRequest(v,InkAction.CHECK,InkStem.Region())
        suspend fun attempt() = (tutor.confirm((tutor.prepare(req) as InkResult.Preview).value) as InkResult.Ready).report
        assertNull(attempt().practiceStatus(v))
        assertEquals("passed",attempt().practiceStatus(v))
        val cached = tutor.prepare(req) as InkResult.Ready
        assertTrue(cached.cached && cached.report.canShowPass(v))
        assertEquals(2,calls)
    }
}
