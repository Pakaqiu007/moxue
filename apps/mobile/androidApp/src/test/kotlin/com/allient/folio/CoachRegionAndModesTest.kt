package com.allient.folio

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class CoachRegionAndModesTest {
    private val q = InkQuestion("note", "page", "q-region")
    private val v = InkVersion(q, 1)
    private val area = InkRect(0.1f, 0.1f, 0.9f, 0.8f)

    private fun stroke(id: String, x1: Float, y1: Float, x2: Float, y2: Float) =
        InkStroke("Pen", 0xff000000.toInt(), 2f, listOf(InkPoint(x1, y1, 1f), InkPoint(x2, y2, 1f, 80)), id)

    private fun regionTutor(
        limit: Int = 6,
        sheet: InkSheet,
        reply: suspend (String, String) -> String,
    ): InkTutorSession = InkTutorSession(
        limit = limit,
        transport = CoachTransport { system, input, _ -> reply(system, input) },
        render = { _, _ -> error("Legacy strip render must not be called in region mode") },
        transcribe = { strokes -> if (strokes.isNotEmpty()) "本地手写" else "" },
        ocr = { "本地OCR" },
        renderRegion = { s, action ->
            val layout = s.regionLayout(withRuler = action.usesRuler)
            InkRenderedRegion("data:image/jpeg;base64,AA==", layout.totalWidth, layout.totalHeight, action.usesRuler)
        },
    ).apply { assertTrue(bind(sheet)) }

    @Test fun regionLayoutPreservesExactAspectAndRulerNeverShiftsInnerContent() {
        val page = NotebookPage(id = "page", texts = listOf(InkText(text = "2x+3=11", x = 0.2f, y = 0.2f)))
        val sheet = inkSheet(v, page, InkRect(0.1f, 0.2f, 0.9f, 0.6f), aspect = 1.5f)
        val plain = sheet.regionLayout(maxEdgePx = 1200, withRuler = false)
        val ruled = sheet.regionLayout(maxEdgePx = 1200, withRuler = true)

        assertFalse(plain.hasRuler)
        assertEquals(0, plain.contentLeft)
        assertEquals(0, plain.contentTop)
        assertEquals(plain.totalWidth, plain.contentWidth)
        assertEquals(plain.totalHeight, plain.contentHeight)

        // Inner content dimensions must be identical with and without ruler!
        assertTrue(ruled.hasRuler)
        assertEquals(plain.contentWidth, ruled.contentWidth)
        assertEquals(plain.contentHeight, ruled.contentHeight)
        assertEquals(InkRegionLayout.RULER_LEFT, ruled.contentLeft)
        assertEquals(InkRegionLayout.RULER_TOP, ruled.contentTop)
        assertEquals(plain.contentWidth + InkRegionLayout.RULER_LEFT + InkRegionLayout.RULER_RIGHT, ruled.totalWidth)
        assertEquals(plain.contentHeight + InkRegionLayout.RULER_TOP + InkRegionLayout.RULER_BOTTOM, ruled.totalHeight)

        // Aspect ratio check: regionW = 0.8, regionH = 0.4 * 1.5 = 0.6 -> 4:3
        val ratio = plain.contentWidth.toFloat() / plain.contentHeight.toFloat()
        assertEquals(0.8f / 0.6f, ratio, 0.01f)
    }

    @Test fun resolveBoxSnapsGentlyToCoherentStrokesAndFallsBackCleanlyOtherwise() {
        val localStroke = stroke("s1", 0.25f, 0.35f, 0.45f, 0.40f)
        val hugeFrame = stroke("frame", 0.10f, 0.10f, 0.90f, 0.78f)
        val page = NotebookPage(id = "page", strokes = listOf(localStroke, hugeFrame))
        val sheet = inkSheet(v, page, area, aspect = 1.4f)

        // Target box around localStroke: in area (0.1..0.9, 0.1..0.8): x=(0.25-0.1)/0.8=0.1875..0.4375, y=(0.35-0.1)/0.7=0.357..0.428
        val near = NormalizedBox(0.15f, 0.32f, 0.48f, 0.46f)
        val snapped = sheet.resolveBox(near, step = 1)
        assertEquals(listOf("s1"), snapped.strokeIds)
        assertTrue(snapped.bounds.left <= 0.25f && snapped.bounds.right >= 0.45f)
        assertTrue(snapped.bounds.top <= 0.35f && snapped.bounds.bottom >= 0.40f)
        // Must NOT snap to the huge frame!
        assertTrue(snapped.bounds.width < 0.30f)

        // Blank area inside region (no coherent strokes) -> exact mapped box fallback
        val blank = NormalizedBox(0.60f, 0.60f, 0.90f, 0.80f)
        val exact = blank.toDocumentRect(area)
        val fallback = sheet.resolveBox(blank, step = 2)
        assertTrue(fallback.strokeIds.isEmpty())
        assertEquals(exact, fallback.bounds)
    }

    @Test fun questionOnlyTextRegionWorksForSolveHintAndVisualWithoutHandwriting() = runBlocking {
        val page = NotebookPage(id = "page", texts = listOf(InkText(text = "解方程 2x + 3 = 11", x = 0.2f, y = 0.2f)))
        val sheet = inkSheet(v, page, area, aspect = 1.4f)
        assertTrue(sheet.hasContent)
        assertTrue(sheet.strokes.isEmpty())

        val solveReply = """{"stem":"解方程 2x + 3 = 11","title":"一元一次方程求解","steps":[{"title":"移项","content":"2x = 11 - 3 = 8"},{"title":"系数化为1","content":"x = 8 / 2 = 4"}],"finalAnswer":"x = 4","keyPoints":["移项变号","等式性质"]}"""
        val hintReply = """{"stem":"解方程 2x + 3 = 11","box":[0.1,0.2,0.8,0.5],"direction":"balance","mark":"circle","hints":["等式左边有哪些项？","先把左边的常数项圈出来","观察两边需要同时减去多少","2x + 3 − □ = 11 − □"]}"""
        val visualReply = """{"stem":"画出 y = x^2 - 2x - 3","title":"二次函数图像","caption":"顶点 (1, -4)，开口向上","xRange":[-3,5],"yRange":[-5,6],"equalAspect":false,"showAxes":true,"showGrid":true,"elements":[{"type":"curve","expr":"x^2 - 2*x - 3","color":"blue","label":"y=x²-2x-3"},{"type":"point","x":1,"y":-4,"label":"V(1,-4)","color":"red","labelPos":"bottom"},{"type":"segment","x1":1,"y1":-5,"x2":1,"y2":6,"color":"gray","dashed":true,"label":"x=1"}]}"""

        val t = regionTutor(5, sheet) { system, _ ->
            when (system) {
                CoachProtocol.SOLVE -> solveReply
                CoachProtocol.REGION_HINT -> hintReply
                CoachProtocol.VISUAL -> visualReply
                else -> error("unexpected system")
            }
        }

        // 1. SOLVE (no ruler)
        val pSolve = (t.prepare(InkRequest(v, InkAction.SOLVE, InkStem.Region())) as InkResult.Preview).value
        assertFalse(pSolve.hasRuler)
        assertEquals(0, t.budget.used)
        val rSolve = (t.confirm(pSolve) as InkResult.Ready).report
        assertEquals(InkAction.SOLVE, rSolve.action)
        val sol = requireNotNull(rSolve.solution)
        assertEquals("x = 4", sol.finalAnswer)
        assertEquals(2, sol.steps.size)
        assertTrue(sol.toPasteText().contains("答案：x = 4"))
        assertFalse(rSolve.canArchive(v))

        // 2. HINT (with ruler, 4 progressive local hints with 0 extra network calls)
        val pHint = (t.prepare(InkRequest(v, InkAction.HINT, InkStem.Region())) as InkResult.Preview).value
        assertTrue(pHint.hasRuler)
        val rHint = (t.confirm(pHint) as InkResult.Ready).report
        val ov = rHint.overlays.single()
        assertEquals(4, ov.hintCount)
        assertEquals(4, (1..4).map(ov::hintAt).distinct().size)
        assertEquals(NormalizedBox(0.1f, 0.2f, 0.8f, 0.5f), ov.normalizedBox)
        assertEquals(2, t.budget.used)
        // Cached hit on repeat prepare -> 0 extra network calls
        val hitHint = t.prepare(InkRequest(v, InkAction.HINT, InkStem.Region())) as InkResult.Ready
        assertTrue(hitHint.cached)
        assertEquals(2, t.budget.used)

        // 3. VISUAL (no ruler, pure-Kotlin declarative diagram)
        val pVisual = (t.prepare(InkRequest(v, InkAction.VISUAL, InkStem.Region())) as InkResult.Preview).value
        assertFalse(pVisual.hasRuler)
        val rVisual = (t.confirm(pVisual) as InkResult.Ready).report
        val diag = requireNotNull(rVisual.diagram)
        assertEquals("二次函数图像", diag.title)
        assertTrue(diag.showAxes && diag.showGrid)
        assertEquals(3, diag.elements.size)
        assertTrue(diag.elements[0] is DiagramElement.Curve)
        assertEquals(3, t.budget.used)

        // Offline fallback on non-stroke text page uses OCR without network
        val off = t.offline(v)
        assertEquals(InkResult.Offline(v, "本地OCR", InkOfflineSource.OCR), off)
        assertEquals(3, t.budget.used)
    }

    @Test fun nextStepAndCheckWithNormalizedBoxesConsequencesArchiveAndNeedsReview() = runBlocking {
        val s1 = stroke("s1", 0.20f, 0.35f, 0.50f, 0.40f)
        val s2 = stroke("s2", 0.20f, 0.55f, 0.46f, 0.60f)
        val page = NotebookPage(
            id = "page",
            texts = listOf(InkText(text = "解方程 2x + 3 = 11", x = 0.15f, y = 0.15f)),
            strokes = listOf(s1, s2),
        )
        val sheet = inkSheet(v, page, area, aspect = 1.4f)

        val nextStepReply = """{"stem":"解方程 2x + 3 = 11","box":[0.12,0.58,0.60,0.76],"direction":"balance","mark":"arrow","hints":["观察等式两边的系数","试着把常数项移到同一侧","比较等号两边的变化","2x = 11 − □"]}"""
        val checkReply = """{"stem":"解方程 2x + 3 = 11","errors":[{"id":1,"box":[0.10,0.32,0.55,0.46],"type":"error","shortTip":"移项未变号","detail":"把 +3 移到等号右侧应变为 -3，得 2x = 8。","knowledgeTag":"移项变号","guide":"右边也减去同一项了吗？","mark":"underline","span":"right"},{"id":2,"box":[0.10,0.60,0.52,0.74],"type":"consequence","dependsOnStep":1}],"summary":"第 1 处移项漏变号导致后续结果偏大。","problemType":"一元一次方程","mistakeTags":["移项漏变号"]}"""
        val reviewReply = """{"status":"needs_review","reason":"symbol"}"""

        var checkCall = 0
        val t = regionTutor(4, sheet) { system, input ->
            when (system) {
                CoachProtocol.NEXT_STEP -> nextStepReply
                CoachProtocol.REGION_CHECK -> {
                    assertTrue(input.contains("2x + 3 = 11"))
                    if (++checkCall == 1) reviewReply else checkReply
                }
                else -> error("unexpected system: $system")
            }
        }

        // Mode 4: NEXT_STEP
        val pNext = (t.prepare(InkRequest(v, InkAction.NEXT_STEP, InkStem.Region())) as InkResult.Preview).value
        assertTrue(pNext.hasRuler)
        val rNext = (t.confirm(pNext) as InkResult.Ready).report
        assertEquals(InkAction.NEXT_STEP, rNext.action)
        assertEquals(4, rNext.overlays.single().hintCount)
        assertFalse(rNext.canArchive(v))

        // Mode 5: CHECK -> NeedsReview first (never scores or archives)
        val reqCheck = InkRequest(v, InkAction.CHECK, InkStem.Region(contextText = "解方程 2x + 3 = 11"))
        val pReview = (t.prepare(reqCheck) as InkResult.Preview).value
        assertTrue(pReview.hasRuler)
        assertEquals(InkResult.NeedsReview(v, InkReviewSource.ANSWER, null, InkReviewReason.SYMBOL), t.confirm(pReview))
        assertEquals(2, t.budget.used)

        // Mode 5: CHECK -> Clear errors with root + consequence + canArchive
        val pCheck = (t.prepare(reqCheck) as InkResult.Preview).value
        val rCheck = (t.confirm(pCheck) as InkResult.Ready).report
        assertTrue(rCheck.canArchive(v))
        assertFalse(rCheck.canArchive(v.copy(revision = 99)))
        assertEquals(2, rCheck.overlays.size)
        assertEquals(1, rCheck.firstError?.box?.step)
        assertEquals(listOf(1), rCheck.independentErrors.map { it.box.step })
        assertEquals(1, rCheck.overlays[1].dependsOnStep)
        assertEquals(listOf("s1"), rCheck.overlays[0].box.strokeIds)
        assertEquals(listOf("s2"), rCheck.overlays[1].box.strokeIds)
        assertEquals(3, t.budget.used)

        // Edit invalidates cache; undo back to exact same strokes rebinds version with 0 network calls!
        val v2 = v.copy(revision = 2)
        t.invalidate(2)
        assertEquals(InkResult.Failed(InkError.STALE), t.prepare(reqCheck))
        val editedPage = page.copy(strokes = listOf(s1))
        assertTrue(t.bind(inkSheet(v2, editedPage, area, aspect = 1.4f)))
        assertTrue(t.prepare(reqCheck.copy(version = v2)) is InkResult.Preview)

        val v3 = v.copy(revision = 3)
        assertTrue(t.bind(inkSheet(v3, page, area, aspect = 1.4f)))
        val rebound = t.prepare(reqCheck.copy(version = v3)) as InkResult.Ready
        assertTrue(rebound.cached)
        assertEquals(v3, rebound.report.version)
        assertEquals(v3, rebound.report.firstError?.box?.version)
        assertTrue(rebound.report.canArchive(v3))
        assertEquals(3, t.budget.used)
    }

    @Test fun protocolRejectsUnsafeSolveBadDiagramExprSpoiledRegionHintAndInvalidCheckDeps() {
        val page = NotebookPage(id = "page", texts = listOf(InkText(text = "2x + 3 = 11", x = 0.2f, y = 0.2f)))
        val sheet = inkSheet(v, page, area, aspect = 1.4f)

        // SOLVE rejects XSS/HTML/URLs
        for (bad in listOf(
            """{"title":"解","steps":[{"content":"<script>alert(1)</script>"}],"finalAnswer":"4"}""",
            """{"title":"解","steps":[{"content":"点击 https://evil.example"}],"finalAnswer":"4"}""",
            """{"title":"解","steps":[],"finalAnswer":"4"}""",
        )) {
            assertTrue(bad, runCatching { CoachProtocol.regionReport(bad, sheet, InkAction.SOLVE) }.isFailure)
        }

        // VISUAL rejects unsafe curve expressions & unknown element types
        for (bad in listOf(
            """{"title":"图","elements":[{"type":"curve","expr":"alert(1)"}]}""",
            """{"title":"图","elements":[{"type":"script","text":"x"}]}""",
            """{"title":"图","xRange":[5,5],"elements":[{"type":"point","x":0,"y":0}]}""",
            """{"title":"图","elements":[{"type":"point","x":0,"y":0,"color":"javascript:0"}]}""",
        )) {
            assertTrue(bad, runCatching { CoachProtocol.regionReport(bad, sheet, InkAction.VISUAL) }.isFailure)
        }

        // REGION_HINT / NEXT_STEP reject leaked answers and answers smuggled into stem
        val leakedHint = """{"stem":"解方程 2x + 3 = 11","box":[0.1,0.2,0.8,0.5],"hints":["观察左边","答案是4"]}"""
        assertEquals(
            InkError.BLOCKED_HINT,
            (runCatching { CoachProtocol.regionReport(leakedHint, sheet, InkAction.HINT) }.exceptionOrNull() as? CoachFailure)?.error,
        )
        val smuggledStem = """{"stem":"解方程 2x + 3 = 11，解得x=4","box":[0.1,0.2,0.8,0.5],"hints":["观察左边","比较两边"]}"""
        assertTrue(runCatching { CoachProtocol.regionReport(smuggledStem, sheet, InkAction.NEXT_STEP) }.isFailure)

        // REGION_CHECK rejects out-of-range boxes, forward/dangling dependsOnStep, and non-integer ids
        for (bad in listOf(
            """{"errors":[{"id":1,"box":[0.5,0.2,0.3,0.5],"type":"error","shortTip":"错","detail":"改","knowledgeTag":"代数"}],"summary":"有错","problemType":"方程","mistakeTags":["错"]}""",
            """{"errors":[{"id":1,"box":[0.1,0.2,0.8,0.5],"type":"consequence","dependsOnStep":2}],"summary":"有错","problemType":"方程","mistakeTags":["错"]}""",
            """{"errors":[{"id":1.5,"box":[0.1,0.2,0.8,0.5],"type":"error","shortTip":"错","detail":"改","knowledgeTag":"代数"}],"summary":"有错","problemType":"方程","mistakeTags":["错"]}""",
        )) {
            assertTrue(bad, runCatching { CoachProtocol.regionReport(bad, sheet, InkAction.CHECK) }.isFailure)
        }
    }

    @Test fun realWorldCalculusRepliesWithArcsinInequalitiesAndExtraFieldsParseCleanly() {
        val page = NotebookPage(id = "page", texts = listOf(InkText(text = "已知 y = x arcsin(x/2) + sqrt(4 - x^2), 求 dy/dx", x = 0.1f, y = 0.1f)))
        val sheet = inkSheet(v, page, area, aspect = 1.4f)

        // 1. SOLVE with extra keys, inequalities (-2 < x < 2 and 4 - x^2 > 0), CRLF, and fenced prose wrapper
        val realSolve = """
            好的，解答如下：
            ```json
            {"status":"ok","stem":"已知 y = x arcsin(x/2) + √(4 - x²)，求 dy/dx","title":"复合函数与反三角函数求导","steps":[{"step":1,"title":"定义域","content":"由 -2 < x < 2 且 4 - x^2 > 0 可知函数可导。\r\n先对第一项 x·arcsin(x/2) 用乘积求导法则。"},{"step":2,"title":"合并化简","content":"(x·arcsin(x/2))' + (√(4-x²))' = arcsin(x/2) + x/√(4-x²) - x/√(4-x²)"}],"finalAnswer":"dy/dx = arcsin(x/2)","keyPoints":["乘积求导","反三角函数求导"],"note":"额外字段不应报错"}
            ```
        """.trimIndent()
        val solveReport = (CoachProtocol.regionReport(realSolve, sheet, InkAction.SOLVE) as CoachReading.Clear).value
        assertEquals("dy/dx = arcsin(x/2)", solveReport.solution?.finalAnswer)
        assertEquals(2, solveReport.solution?.steps?.size)

        // 2. HINT with arcsin, sqrt, derivative prime, Chinese numerals, >48 chars, and 0..10 ruler box
        val realHint = """{"status":"ok","stem":"已知 y = x arcsin(x/2) + √(4 - x²)，求 dy/dx","box":[1.2, 2.0, 8.8, 5.2],"direction":"general","mark":"circle","hints":["观察函数由两部分相加：第一项是 x 与 arcsin(x/2) 的乘积，第二项是根式 √(4-x²)。","对第一项使用乘积求导法则 (uv)' = u'v + uv'，注意 arcsin(x/2) 是复合函数。","别忘了对第二项 √(4-x²) 使用链式法则求导，看看分母 √(4-x²) 是否与第一项抵消。","把两部分导数相加后，观察分子中含 x 的两项有什么关系？"]}"""
        val hintReport = (CoachProtocol.regionReport(realHint, sheet, InkAction.HINT) as CoachReading.Clear).value
        assertEquals(4, hintReport.overlays.single().hintCount)
        assertEquals(0.12f, hintReport.overlays.single().normalizedBox!!.x1, 0.01f)

        // 3. VISUAL with arcsin + sqrt curve and extra fields
        val realVisual = """{"title":"y = x·arcsin(x/2) + √(4-x²) 图像","caption":"定义域 [-2, 2]","xRange":[-2,2],"yRange":[0,4],"showAxes":true,"showGrid":true,"extra":true,"elements":[{"type":"curve","expr":"x*arcsin(x/2) + sqrt(4 - x^2)","domain":[-1.99,1.99],"color":"blue","label":"y = x arcsin(x/2) + √(4-x²)","id":1}]}"""
        val visualReport = (CoachProtocol.regionReport(realVisual, sheet, InkAction.VISUAL) as CoachReading.Clear).value
        assertEquals(1, visualReport.diagram?.elements?.size)
        val expr = SafeMathExpr.parse("x*arcsin(x/2) + sqrt(4 - x^2)")
        assertEquals(2.0, expr.eval(0.0), 1e-6)

        // 4. CHECK with missing mistakeTags, extra keys, and math symbols in guide/detail
        val realCheck = """{"status":"ok","stem":"求导","errors":[{"id":1,"box":[0.15,0.45,0.8,0.6],"type":"error","shortTip":"arcsin(x/2) 漏乘内层导数 1/2","detail":"复合函数 (arcsin(x/2))' = 1/√(1-(x/2)²) · (1/2) = 1/√(4-x²)。","knowledgeTag":"复合函数链式法则","guide":"核对 arcsin(x/2) 求导时是否漏乘了内层导数 1/2？","extra":123}],"summary":"第一项链式法则漏乘内层系数","problemType":"求导","mistakeTags":[]}"""
        val checkReport = (CoachProtocol.regionReport(realCheck, sheet, InkAction.CHECK) as CoachReading.Clear).value
        assertEquals(1, checkReport.overlays.size)
        assertTrue(checkReport.archive!!.mistakeTags.isNotEmpty())

        // 5. Raw single-backslash LaTeX inside JSON (\frac, \sqrt, \ln, \to, \right, \times) must NOT throw P01!
        val singleBackslashLatex = "{\"stem\":\"求导\",\"box\":[0.1,0.2,0.8,0.6],\"hints\":[\"先计算 \\frac{dy}{dt} 与 \\frac{dx}{dt}，再消去 \\sqrt{4-x^2}\",\"当 t \\to 0 时注意 \\ln x_n 和 \\right) 符号\"]}"
        val repairedHint = (CoachProtocol.regionReport(singleBackslashLatex, sheet, InkAction.NEXT_STEP) as CoachReading.Clear).value
        assertEquals(2, repairedHint.overlays.single().hintCount)
        assertTrue(repairedHint.overlays.single().hintAt(1).contains("\\frac{dy}{dt}"))
        assertTrue(repairedHint.overlays.single().hintAt(1).contains("\\sqrt{4-x^2}"))
        assertTrue(repairedHint.overlays.single().hintAt(2).contains("\\to"))
    }

    @Test fun thinSingleQuestionStripBoostsLegibleHeightAndForceSolveForbidsNeedsReview() = runBlocking {
        val page = NotebookPage(
            id = "page",
            texts = listOf(InkText(text = "8. Δy = xy²Δx + x²yΔxΔy + o(Δx), 则 dy|_{x=1} = ______.", x = 0.1f, y = 0.25f)),
        )
        // Thin horizontal single-question crop (~0.78 x 0.08 of a portrait PDF page, aspect 1.41)
        val thinArea = InkRect(0.11f, 0.22f, 0.89f, 0.30f)
        val sheet = inkSheet(v, page, thinArea, aspect = 1.41f)
        val layout = sheet.regionLayout(maxEdgePx = 1400, withRuler = false)
        assertTrue("Thin strip width should boost above 1400px for crisp subscripts, was ${layout.contentWidth}", layout.contentWidth >= 1900)
        assertTrue("Thin strip height should stay legible (>=260px), was ${layout.contentHeight}", layout.contentHeight >= 260)
        // Exact 1:1 aspect ratio preserved
        assertEquals(0.78f / (0.08f * 1.41f), layout.contentWidth.toFloat() / layout.contentHeight.toFloat(), 0.05f)

        // Prompt guidance explicitly instructs symbolic solving without over-triggering needs_review
        val defaultSolveSystem = CoachProtocol.regionSystem(InkAction.SOLVE)
        assertTrue(defaultSolveSystem.contains("严禁返回 needs_review"))
        assertTrue(defaultSolveSystem.contains("保留 y(1)"))

        // forceSolve = true appends explicit no-needs_review directive and sets forceSolve=true in input JSON
        val forcedSolveSystem = CoachProtocol.regionSystem(InkAction.SOLVE, forceSolve = true)
        assertTrue(forcedSolveSystem.contains("用户已确认图片可读并要求直接作答"))
        assertTrue(CoachProtocol.regionInput(InkAction.SOLVE, null, forceSolve = true).contains("\"forceSolve\":true"))
        assertFalse(CoachProtocol.regionInput(InkAction.SOLVE, null, forceSolve = false).contains("forceSolve"))

        // Verify InkTutorSession passes forceSolve through to transport
        var seenSystem = ""
        var seenInput = ""
        val t = regionTutor(3, sheet) { sys, inp ->
            seenSystem = sys
            seenInput = inp
            """{"stem":"求 dy|_{x=1}","title":"微分定义","steps":[{"title":"求导","content":"由 Δy = xy²Δx + o(Δx) 得 dy/dx = xy²"}],"finalAnswer":"y²(1)dx","keyPoints":["微分定义"]}"""
        }
        val prev = (t.prepare(InkRequest(v, InkAction.SOLVE, InkStem.Region(), forceSolve = true)) as InkResult.Preview).value
        val res = t.confirm(prev) as InkResult.Ready
        assertEquals("y²(1)dx", res.report.solution?.finalAnswer)
        assertTrue(seenSystem.contains("用户已确认图片可读并要求直接作答"))
        assertTrue(seenInput.contains("\"forceSolve\":true"))
    }
}
