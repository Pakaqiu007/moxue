package com.allient.folio

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class InkCoachUiLogicTest {
    private val pane = ScreenRect(10f, 10f, 600f, 900f)
    private val chrome = listOf(
        ScreenRect(10f, 10f, 600f, 78f),
        ScreenRect(10f, 826f, 600f, 900f),
    )

    @Test fun markPrefersRightThenFlipsLeftWhenRightHasInkThenOverflowsWhenDense() {
        val target = ScreenRect(220f, 220f, 340f, 260f)
        val open = layoutCanvasMarks(
            targets = listOf(MarkSpec(1, target, 0)),
            allVisibleSteps = listOf(target),
            reservedChrome = chrome,
            visiblePane = pane,
            markWidth = 120f,
            markHeight = 36f,
            gap = 12f,
            inkClearance = 6f,
        )
        assertEquals(1, open.placed.size)
        assertEquals("right", open.placed.single().side)
        assertTrue(open.overflowSteps.isEmpty())

        val rightInk = ScreenRect(350f, 210f, 520f, 270f)
        val flipped = layoutCanvasMarks(
            targets = listOf(MarkSpec(1, target, 0)),
            allVisibleSteps = listOf(target, rightInk),
            reservedChrome = chrome,
            visiblePane = pane,
            markWidth = 120f,
            markHeight = 36f,
            gap = 12f,
            inkClearance = 6f,
        )
        assertEquals(1, flipped.placed.size)
        assertEquals("left", flipped.placed.single().side)
        assertFalse(flipped.placed.single().markRect.intersects(rightInk.expand(6f)))
        assertFalse(flipped.placed.single().markRect.intersects(target.expand(6f)))

        val denseObstacles = listOf(
            target,
            rightInk,
            ScreenRect(60f, 210f, 210f, 270f),
            ScreenRect(140f, 140f, 440f, 210f),
            ScreenRect(140f, 270f, 440f, 340f),
        )
        val crowded = layoutCanvasMarks(
            targets = listOf(MarkSpec(1, target, 0)),
            allVisibleSteps = denseObstacles,
            reservedChrome = chrome,
            visiblePane = pane,
            markWidth = 120f,
            markHeight = 36f,
            gap = 12f,
            inkClearance = 6f,
        )
        assertTrue(crowded.placed.isEmpty())
        assertEquals(listOf(1), crowded.overflowSteps)
    }

    @Test fun paperLayoutAdaptsToPositionAvoidsTextAndDegradesToCompactWhenCrowded() {
        val leftStep = ScreenRect(60f, 220f, 220f, 260f)
        val rightStep = ScreenRect(380f, 220f, 560f, 260f)
        val textBox = ScreenRect(50f, 100f, 540f, 170f)

        val onRight = layoutPaperAnnotations(
            specs = listOf(
                PaperAnnotationSpec(1, leftStep, spanSubRect(leftStep, InkSpan.LEFT), InkMark.CIRCLE, InkSpan.LEFT, 180f, 44f, 36f, 24f, 0),
            ),
            allVisibleSteps = listOf(leftStep),
            textObstacles = listOf(textBox),
            reservedChrome = chrome,
            visiblePane = pane,
            gap = 14f,
            inkClearance = 8f,
        )
        assertEquals(1, onRight.placed.size)
        assertEquals("right", onRight.placed.single().side)
        assertFalse(onRight.placed.single().compact)
        assertFalse(onRight.placed.single().noteRect.intersects(textBox))

        val onLeft = layoutPaperAnnotations(
            specs = listOf(
                PaperAnnotationSpec(2, rightStep, spanSubRect(rightStep, InkSpan.RIGHT), InkMark.UNDERLINE, InkSpan.RIGHT, 180f, 44f, 36f, 24f, 0),
            ),
            allVisibleSteps = listOf(rightStep),
            textObstacles = listOf(textBox),
            reservedChrome = chrome,
            visiblePane = pane,
            gap = 14f,
            inkClearance = 8f,
        )
        assertEquals(1, onLeft.placed.size)
        assertEquals("left", onLeft.placed.single().side)
        assertFalse(onLeft.placed.single().compact)

        val tightCenter = ScreenRect(170f, 240f, 440f, 280f)
        val tightObstacles = listOf(
            tightCenter,
            ScreenRect(120f, 185f, 480f, 225f),
            ScreenRect(120f, 295f, 480f, 335f),
            ScreenRect(40f, 235f, 150f, 285f),
            ScreenRect(510f, 235f, 585f, 285f),
        )
        val degraded = layoutPaperAnnotations(
            specs = listOf(
                PaperAnnotationSpec(3, tightCenter, tightCenter, InkMark.BRACKET, InkSpan.WHOLE, 220f, 52f, 34f, 22f, 0),
            ),
            allVisibleSteps = tightObstacles,
            textObstacles = emptyList(),
            reservedChrome = chrome,
            visiblePane = pane,
            gap = 12f,
            inkClearance = 6f,
        )
        assertEquals(1, degraded.placed.size)
        assertTrue("Tight space should degrade to compact edge mark", degraded.placed.single().compact)
        tightObstacles.forEach { obs ->
            assertFalse("Compact mark must not overlap ink", degraded.placed.single().noteRect.intersects(obs.expand(6f)))
        }
    }

    @Test fun denseHintWithAllowCompactFalseOverflowsToSideSheet() {
        val denseCenter = ScreenRect(120f, 240f, 480f, 290f)
        val surrounding = listOf(
            denseCenter,
            ScreenRect(60f, 150f, 540f, 230f),
            ScreenRect(60f, 300f, 540f, 380f),
            ScreenRect(20f, 230f, 110f, 300f),
            ScreenRect(490f, 230f, 585f, 300f),
        )
        val res = layoutPaperAnnotations(
            specs = listOf(
                PaperAnnotationSpec(1, denseCenter, denseCenter, InkMark.CIRCLE, InkSpan.WHOLE, 220f, 70f, 38f, 24f, 0, allowCompact = false),
            ),
            allVisibleSteps = surrounding,
            textObstacles = emptyList(),
            reservedChrome = chrome,
            visiblePane = pane,
            gap = 16f,
            inkClearance = 8f,
        )
        assertTrue(res.placed.isEmpty())
        assertEquals(listOf(1), res.overflowSteps)
    }

    @Test fun pageInsertPlacementPrefersBelowThenRightThenAboveAndClampsPagedSheet() {
        val topQuestion = InkRect(0.08f, 0.08f, 0.50f, 0.30f)
        val below = placeCoachPageInsert(
            anchorRegion = topQuestion,
            desiredWidth = 0.48f,
            desiredHeight = 0.24f,
            existingObstacles = emptyList(),
            infiniteCanvas = false,
        )
        assertEquals("below", below.placement)
        assertTrue(below.rect.top >= topQuestion.bottom)
        assertTrue(below.rect.right <= 0.975f && below.rect.bottom <= 0.975f)

        // When space below is occupied, flips cleanly to the right
        val belowObstacle = InkRect(0.05f, 0.31f, 0.54f, 0.90f)
        val right = placeCoachPageInsert(
            anchorRegion = topQuestion,
            desiredWidth = 0.38f,
            desiredHeight = 0.24f,
            existingObstacles = listOf(belowObstacle),
            infiniteCanvas = false,
        )
        assertEquals("right", right.placement)
        assertTrue(right.rect.left >= topQuestion.right)

        // Bottom question with no room below or right -> places above
        val bottomWide = InkRect(0.08f, 0.68f, 0.88f, 0.92f)
        val above = placeCoachPageInsert(
            anchorRegion = bottomWide,
            desiredWidth = 0.60f,
            desiredHeight = 0.22f,
            existingObstacles = emptyList(),
            infiniteCanvas = false,
        )
        assertEquals("above", above.placement)
        assertTrue(above.rect.bottom <= bottomWide.top)

        // Infinite canvas does not clamp beyond 1.0
        val farRegion = InkRect(0.90f, 0.92f, 1.35f, 1.25f)
        val inf = placeCoachPageInsert(
            anchorRegion = farRegion,
            desiredWidth = 0.50f,
            desiredHeight = 0.30f,
            existingObstacles = emptyList(),
            infiniteCanvas = true,
        )
        assertEquals("below", inf.placement)
        assertTrue(inf.rect.bottom > 1.25f)

        // Full-viewport anchor (no manual box) must anchor right below existing question instead of page bottom!
        val questionText = InkRect(0.08f, 0.10f, 0.73f, 0.14f)
        val fullViewportInsert = placeCoachPageInsert(
            anchorRegion = InkRect(0f, 0f, 1f, 1f),
            desiredWidth = 0.60f,
            desiredHeight = 0.25f,
            existingObstacles = listOf(questionText),
            infiniteCanvas = false,
        )
        assertEquals("below", fullViewportInsert.placement)
        assertTrue("Must land directly below question in visible upper area, not at bottom: ${fullViewportInsert.rect}",
            fullViewportInsert.rect.top in 0.15f..0.22f && fullViewportInsert.rect.bottom < 0.50f)

        // Landscape tablet viewport strip (width=1.0, height=0.65) must also anchor right below question!
        val landscapeStripInsert = placeCoachPageInsert(
            anchorRegion = InkRect(0f, 0f, 1f, 0.65f),
            desiredWidth = 0.54f,
            desiredHeight = 0.28f,
            existingObstacles = listOf(questionText),
            infiniteCanvas = false,
            isViewportAnchor = true,
        )
        assertEquals("below", landscapeStripInsert.placement)
        assertTrue("Landscape viewport strip must land right below question, not at bottom: ${landscapeStripInsert.rect}",
            landscapeStripInsert.rect.top in 0.15f..0.22f && landscapeStripInsert.rect.bottom < 0.52f)
    }

    @Test fun checkErrorBubbleFlipsLeftWhenTargetSlightlyPaddedAndNeverOverlapsDependentFrame() {
        // Simulates resolveBox returning slightly padded box around right-side stroke r2 while r3 sits below it
        val strokeR2 = ScreenRect(372f, 360f, 540f, 372f)
        val strokeR3 = ScreenRect(372f, 486f, 528f, 498f)
        val error1Frame = ScreenRect(360f, 348f, 552f, 396f) // padded box around r2
        val error2Frame = ScreenRect(360f, 474f, 552f, 522f) // dependent error frame around r3
        val allObstacles = listOf(strokeR2, strokeR3, error1Frame, error2Frame)
        val res = layoutPaperAnnotations(
            specs = listOf(
                PaperAnnotationSpec(1, error1Frame, error1Frame, InkMark.UNDERLINE, InkSpan.WHOLE, 200f, 54f, 38f, 24f, 0),
                PaperAnnotationSpec(2, error2Frame, error2Frame, InkMark.BRACKET, InkSpan.WHOLE, 160f, 40f, 38f, 24f, 1),
            ),
            allVisibleSteps = allObstacles,
            textObstacles = emptyList(),
            reservedChrome = chrome,
            visiblePane = pane,
            gap = 20f,
            inkClearance = 8f,
        )
        assertEquals(2, res.placed.size)
        val first = res.placed.first { it.step == 1 }
        val second = res.placed.first { it.step == 2 }
        assertEquals("Right-side error #1 must flip cleanly to left, not overlap error #2 below", "left", first.side)
        assertFalse("Bubble #1 must never overlap error #2 frame", first.noteRect.intersects(error2Frame))
        assertFalse("Bubble #1 and #2 must not overlap each other", first.noteRect.intersects(second.noteRect))
    }

    @Test fun diagramNormalizedSizePreservesAspectAndIgnoresFullPageBackgroundObstacle() {
        val (wPortrait, hPortrait) = diagramNormalizedSize(widthPx = 1200, heightPx = 900, pageShape = 1.414f, preferredWidth = 0.56f)
        assertEquals(0.75f, (hPortrait * 1.414f) / wPortrait, 0.02f)

        val (wLandscape, hLandscape) = diagramNormalizedSize(widthPx = 1200, heightPx = 900, pageShape = 0.75f, preferredWidth = 0.56f)
        assertEquals(0.75f, (hLandscape * 0.75f) / wLandscape, 0.02f)

        val page = NotebookPage(
            images = listOf(
                InkImage(path = "bg-pdf.png", x = 0f, y = 0f, width = 1f, height = 1f),
                InkImage(path = "fig.png", x = 0.1f, y = 0.1f, width = 0.3f, height = 0.2f),
            ),
            texts = listOf(InkText(text = "解方程 2x + 3 = 11", x = 0.08f, y = 0.06f, boxWidth = 0.5f)),
        )
        val obstacles = collectPageObstacles(page)
        assertEquals("Full-page background PDF must not block answer placement", 2, obstacles.size)
        assertTrue(estimateSolutionTextHeight("1. 移项\n2x = 8\n答案：x = 4", 0.55f, 1.4f) in 0.08f..0.56f)
    }

    @Test fun spanSubRectSplitsLineBoxIntoCoarseThirds() {
        val box = ScreenRect(100f, 200f, 400f, 240f)
        val whole = spanSubRect(box, InkSpan.WHOLE)
        val left = spanSubRect(box, InkSpan.LEFT)
        val middle = spanSubRect(box, InkSpan.MIDDLE)
        val right = spanSubRect(box, InkSpan.RIGHT)
        assertEquals(box, whole)
        assertEquals(box.left, left.left, 0.01f)
        assertTrue(left.right < box.centerX)
        assertTrue(middle.left > box.left && middle.right < box.right)
        assertTrue(right.left > box.centerX)
        assertEquals(box.right, right.right, 0.01f)
    }

    @Test fun firstPriorityPlacedFirstAndOffscreenTargetHidden() {
        val visible = ScreenRect(180f, 260f, 300f, 300f)
        val offscreen = ScreenRect(180f, 1200f, 300f, 1240f)
        val res = layoutCanvasMarks(
            targets = listOf(MarkSpec(2, visible, 0), MarkSpec(3, offscreen, 1)),
            allVisibleSteps = listOf(visible, offscreen),
            reservedChrome = chrome,
            visiblePane = pane,
            markWidth = 120f,
            markHeight = 36f,
            gap = 12f,
            inkClearance = 6f,
        )
        assertEquals(listOf(2), res.placed.map { it.step })
        assertTrue(res.overflowSteps.isEmpty())
        assertTrue(res.placed.single().markRect.inside(pane))
    }

    @Test fun allFiveModesOneToOneRegionPreviewAndZeroExtraCallsOnLocalHints() = runBlocking {
        var calls = 0
        val q = InkQuestion("note", "page", "q-5modes")
        val v = InkVersion(q, 1)
        val page = NotebookPage(
            id = "page",
            texts = listOf(InkText(text = "解方程 2x + 3 = 11", x = 0.08f, y = 0.10f, boxWidth = 0.6f)),
            strokes = listOf(
                InkStroke("Pen", 0xff000000.toInt(), 2f, listOf(InkPoint(.12f, .35f, 1f), InkPoint(.45f, .37f, 1f, 80)), "s1"),
                InkStroke("Pen", 0xff000000.toInt(), 2f, listOf(InkPoint(.12f, .52f, 1f), InkPoint(.42f, .54f, 1f, 80)), "s2"),
            ),
        )
        val area = InkRect(0.05f, 0.06f, 0.90f, 0.72f)
        val sheet = inkSheet(v, page, area, 1.4f)
        val tutor = InkTutorSession(
            limit = 12,
            transport = CoachTransport { system, _, _ ->
                calls++
                when (system) {
                    CoachProtocol.SOLVE -> """{"stem":"解方程 2x + 3 = 11","title":"一元一次方程求解","steps":[{"title":"移项","content":"2x = 11 - 3 = 8"},{"title":"系数化为1","content":"x = 8 / 2 = 4"}],"finalAnswer":"x = 4","keyPoints":["移项要变号"]}"""
                    CoachProtocol.REGION_HINT -> """{"stem":"解方程 2x + 3 = 11","box":[0.1,0.35,0.6,0.52],"direction":"balance","mark":"circle","hints":["观察等号左边的常数项是什么？","要想消去常数项，两边需要同时做什么运算？","移项后等号右边应该怎样整理？","2x + 3 − □ = 11 − □"]}"""
                    CoachProtocol.VISUAL -> """{"stem":"画出 y = 2x + 3 的图像","title":"一次函数图像","caption":"与 y = 11 的交点即解","xRange":[-2,6],"yRange":[-2,14],"equalAspect":false,"showAxes":true,"showGrid":true,"elements":[{"type":"curve","expr":"2*x+3","color":"blue","label":"y=2x+3"},{"type":"point","x":4,"y":11,"label":"(4,11)","color":"red"}]}"""
                    CoachProtocol.NEXT_STEP -> """{"stem":"解方程 2x + 3 = 11","box":[0.1,0.55,0.55,0.72],"direction":"balance","mark":"arrow","hints":["观察等式两边的系数，接下来该如何整理？","核对等式两边同时除以系数后的变化"]}"""
                    CoachProtocol.REGION_CHECK -> """{"stem":"解方程 2x + 3 = 11","errors":[{"id":1,"box":[0.1,0.35,0.6,0.50],"type":"error","shortTip":"移项漏变号","detail":"把 +3 移到右边应变为 -3","knowledgeTag":"移项法则","guide":"把 +3 移到等号右边时符号变了吗？","mark":"underline"},{"id":2,"box":[0.1,0.56,0.55,0.72],"type":"consequence","dependsOnStep":1}],"summary":"第1处移项漏变号导致后续结果有误","problemType":"一元一次方程","mistakeTags":["移项漏变号"]}"""
                    else -> error("unexpected system prompt: $system")
                }
            },
            render = { _, _ -> "data:image/jpeg;base64,AA==" },
            transcribe = { "本地" },
            renderRegion = { _, action -> InkRenderedRegion("data:image/jpeg;base64,AA==", 800, 600, action.usesRuler) },
        )
        assertTrue(tutor.bind(sheet))

        // 1. SOLVE (no ruler, returns InkSolution ready for paste)
        val solvePreview = (tutor.prepare(InkRequest(v, InkAction.SOLVE, InkStem.Region())) as InkResult.Preview).value
        assertFalse(solvePreview.hasRuler)
        assertEquals("data:image/jpeg;base64,AA==", solvePreview.regionJpeg)
        val solveReady = tutor.confirm(solvePreview) as InkResult.Ready
        assertEquals("x = 4", solveReady.report.solution?.finalAnswer)
        assertTrue(solveReady.report.solution!!.toPasteText().contains("x = 4"))

        // 2. HINT (has ruler, 4 progressive local levels)
        val hintPreview = (tutor.prepare(InkRequest(v, InkAction.HINT, InkStem.Region())) as InkResult.Preview).value
        assertTrue(hintPreview.hasRuler)
        val hintReady = tutor.confirm(hintPreview) as InkResult.Ready
        val hintOverlay = hintReady.report.overlays.single()
        assertEquals(4, hintOverlay.hintCount)
        assertEquals("观察等号左边的常数项是什么？", hintOverlay.hintAt(1))
        assertEquals("2x + 3 − □ = 11 − □", hintOverlay.hintAt(4))
        val callsAfterHint = calls
        // Accessing all 4 levels locally sends 0 extra requests
        (1..4).forEach { assertTrue(hintOverlay.hintAt(it).isNotBlank()) }
        assertEquals(callsAfterHint, calls)

        // 3. VISUAL (no ruler, returns InkDiagram)
        val visualPreview = (tutor.prepare(InkRequest(v, InkAction.VISUAL, InkStem.Region())) as InkResult.Preview).value
        assertFalse(visualPreview.hasRuler)
        val visualReady = tutor.confirm(visualPreview) as InkResult.Ready
        assertEquals("一次函数图像", visualReady.report.diagram?.title)
        assertEquals(2, visualReady.report.diagram?.elements?.size)

        // 4. NEXT_STEP (has ruler, anchored box)
        val nextPreview = (tutor.prepare(InkRequest(v, InkAction.NEXT_STEP, InkStem.Region())) as InkResult.Preview).value
        assertTrue(nextPreview.hasRuler)
        val nextReady = tutor.confirm(nextPreview) as InkResult.Ready
        assertEquals(2, nextReady.report.overlays.single().hintCount)
        assertNotNull(nextReady.report.overlays.single().normalizedBox)

        // 5. CHECK (has ruler, firstError + dependent error + archiveable)
        val checkPreview = (tutor.prepare(InkRequest(v, InkAction.CHECK, InkStem.Region())) as InkResult.Preview).value
        assertTrue(checkPreview.hasRuler)
        val checkReady = tutor.confirm(checkPreview) as InkResult.Ready
        assertEquals(1, checkReady.report.firstError?.box?.step)
        assertEquals(1, checkReady.report.independentErrors.size)
        assertEquals(1, checkReady.report.overlays.count { it.dependsOnStep == 1 })
        assertTrue(checkReady.report.canArchive(v))
        assertEquals(5, calls)
    }

    @Test fun loweringBudgetAfterPreviewBlocksConfirmAndKeepsUsedCount() = runBlocking {
        var calls = 0
        val q = InkQuestion("note", "page", "q1")
        val v = InkVersion(q, 1)
        val stroke = InkStroke("Pen", 0xff000000.toInt(), 2f, listOf(InkPoint(.1f, .2f, 1f), InkPoint(.3f, .22f, 1f, 80)), "s1")
        val sheet = inkSheet(v, NotebookPage(id = "page", strokes = listOf(stroke)), InkRect(0f, 0f, 1f, 1f), 1.4f)
        val tutor = InkTutorSession(
            limit = 6,
            transport = CoachTransport { _, _, _ ->
                calls++
                """{"stem":"2x+3=11","box":[0.1,0.2,0.5,0.4],"direction":"balance","mark":"circle","hints":["观察左边常数项","核对等式右边"]}"""
            },
            render = { _, _ -> "data:image/jpeg;base64,AA==" },
            transcribe = { "本地" },
            renderRegion = { _, action -> InkRenderedRegion("data:image/jpeg;base64,AA==", 800, 600, action.usesRuler) },
        )
        assertTrue(tutor.bind(sheet))
        val preview1 = (tutor.prepare(InkRequest(v, InkAction.HINT, InkStem.Region())) as InkResult.Preview).value
        assertTrue(tutor.confirm(preview1) is InkResult.Ready)
        assertEquals(1, tutor.budget.used)

        tutor.setLimit(12)
        assertEquals(InkBudget(1, 12, false), tutor.budget)

        val preview2 = (tutor.prepare(InkRequest(v, InkAction.CHECK, InkStem.Region())) as InkResult.Preview).value
        tutor.setLimit(1)
        val blocked = tutor.confirm(preview2)
        assertEquals(InkResult.Failed(InkError.BUDGET), blocked)
        assertEquals(1, calls)
        assertEquals(1, tutor.budget.used)
    }

    @Test fun hintAtClampsDynamicTwoToFourLevelsAndExposesNoLegacyRawProse() {
        val v = InkVersion(InkQuestion("n", "p", "q"), 1)
        val box = InkStepBox(v, 2, InkRect(.1f, .2f, .4f, .25f), listOf("s1"), 0)

        val legacyRaw = """{"steps":[{"step":2,"type":"hint","shortTip":"答案是x=4","detail":"直接解得x=4","knowledgeTag":"x=4"}]}"""
        val legacyClear = CoachProtocol.report(legacyRaw, v, InkAction.HINT, "2x=8", listOf(box)) as CoachReading.Clear
        val legacyOverlay = legacyClear.value.overlays.single()
        assertEquals(4, legacyOverlay.hintCount)
        val legacyLevels = (1..5).map { legacyOverlay.hintAt(it) }
        assertEquals(legacyLevels[3], legacyLevels[4])
        legacyLevels.forEach { text -> assertFalse("No leaked answer in legacy hint: $text", text.contains("x=4")) }

        val paperRaw = """{"steps":[{"step":2,"type":"hint","direction":"balance","mark":"circle","span":"left","hints":["左边的常数项怎样消去？","两边同时减去哪个数？","2x + 3 − □ = 11 − □"]}]}"""
        val paperClear = CoachProtocol.report(paperRaw, v, InkAction.HINT, "解方程 2x + 3 = 11", listOf(box)) as CoachReading.Clear
        val paperOverlay = paperClear.value.overlays.single()
        assertEquals(3, paperOverlay.hintCount)
        assertEquals(InkMark.CIRCLE, paperOverlay.mark)
        assertEquals(InkSpan.LEFT, paperOverlay.span)
        assertEquals("左边的常数项怎样消去？", paperOverlay.hintAt(1))
        assertEquals("2x + 3 − □ = 11 − □", paperOverlay.hintAt(3))
        assertEquals(paperOverlay.hintAt(3), paperOverlay.hintAt(4))
    }
}
