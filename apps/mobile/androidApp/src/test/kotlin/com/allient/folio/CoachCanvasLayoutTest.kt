package com.allient.folio

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.hypot

/**
 * Pure JVM layout, geometry, avoidance, and error-messaging unit tests for isolated canvas fixes.
 * Covers landscape 3000x2120 aspect, straddling box alignment, consecutive consequence merging,
 * zero-crossing leader arrows, compact badge proximity, floating bar & movable card placement,
 * concise callout formatting, and P01/P05/P06 error copy.
 */
class CoachCanvasLayoutTest {

    @Test fun fullExplanationSurvivesBlockedLeaderAndLargeImage() {
        val pane = ScreenRect(13f, 13f, 1187f, 930f)
        val target = ScreenRect(108f, 548f, 210f, 587f)
        val affected = ScreenRect(79f, 618f, 250f, 697f)
        val specs = listOf(target, affected).mapIndexed { i, r ->
            PaperAnnotationSpec(i + 1, r, r, InkMark.UNDERLINE, InkSpan.WHOLE,
                if (i == 0) 422f else 211f, if (i == 0) 77f else 34f, 44f, 24f, i)
        }
        val image = ScreenRect(15f, 205f, 978f, 780f)
        val result = layoutPaperAnnotations(specs, listOf(target, affected), emptyList(), emptyList(),
            pane, 22f, 8f, listOf(image), preferMargins = true, requireText = true)
        assertTrue(result.overflowSteps.isEmpty())
        assertEquals(2, result.placed.size)
        assertTrue(result.placed.all { it.noteRect.inside(pane) && !it.noteRect.intersects(image) && !it.compact && !it.drawArrow })
        assertFalse(result.placed.first().noteRect.intersects(result.placed.last().noteRect))
        assertTrue(ScreenRect(228f, 415f, 233f, 695f).intersectsSegment(215f, 560f, 618f, 560f))
    }

    @Test fun shortResultBelowWideExpansionBeatsUpperLineForShiftedBoxes() {
        val version = InkVersion(InkQuestion("n", "p", "q"), 1)
        val rows = listOf(ScreenRect(367f,1298f,1523f,1362f), ScreenRect(521f,1396f,653f,1439f),
            ScreenRect(444f,1469f,643f,1530f), ScreenRect(444f,1549f,751f,1620f))
        val overlays = listOf(InkRect(490f,1329f,687f,1404f), InkRect(446f,1420f,779f,1500f),
            InkRect(430f,1510f,780f,1593f)).mapIndexed { i, r ->
            CanvasHintOverlay(InkStepBox(version,i+1,r,emptyList(),i+1),InkTip.ERROR,"错因","改法","知识点",
                if (i == 0) null else 1)
        }
        val result = CoachCanvasLayout.alignCheckTargetBoxes(overlays,emptyList(),
            { ScreenRect(it.left,it.top,it.right,it.bottom) }, rows)
        for (i in 1..3) assertEquals(rows[i],result[i])
    }

    @Test fun landscapePaperScaleShrinksOversizedBubblesRelativeToPortrait() {
        val portrait = CoachCanvasLayout.paperScale(listOf(42f), listOf(42f), cueCount = 1, aspect = 1.414f)
        val landscape = CoachCanvasLayout.paperScale(listOf(42f), listOf(42f), cueCount = 1, aspect = 2120f / 3000f)
        assertTrue("Landscape 3000x2120 scale ($landscape) must be clearly smaller than portrait ($portrait)", landscape < portrait * 0.80f)
        assertTrue(landscape in 0.56f..0.72f)
    }

    @Test fun alignCheckTargetBoxesResolvesStraddlingLinesMonotonically() {
        val v = InkVersion(InkQuestion("n", "p", "q"), 1)
        val aspect = 2120f / 3000f
        val refH = SkydiveCoachPainter.REF_WIDTH * aspect
        fun docToRef(r: InkRect) = ScreenRect(r.left * SkydiveCoachPainter.REF_WIDTH, r.top * refH, r.right * SkydiveCoachPainter.REF_WIDTH, r.bottom * refH)

        // 3 stacked handwritten lines: L6 (= 4x), L7 (=> 4x=y), L8 (=> x=1, y=4)
        val l6 = InkStepBox(v, 6, InkRect(0.17f, 0.565f, 0.25f, 0.592f), listOf("s6"), 6)
        val l7 = InkStepBox(v, 7, InkRect(0.135f, 0.628f, 0.25f, 0.655f), listOf("s7"), 7)
        val l8 = InkStepBox(v, 8, InkRect(0.135f, 0.690f, 0.30f, 0.718f), listOf("s8"), 8)
        val sheetSteps = listOf(l6, l7, l8)

        // Model returned drifted/straddling boxes (box1 straddles L6+L7, box2 straddles L7+L8)
        val o1 = CanvasHintOverlay(InkStepBox(v, 1, InkRect(0.165f, 0.578f, 0.27f, 0.638f), emptyList(), 1), InkTip.ERROR, "化简漏了 -3", "详情", "行列式")
        val o2 = CanvasHintOverlay(InkStepBox(v, 2, InkRect(0.130f, 0.634f, 0.265f, 0.695f), emptyList(), 2), InkTip.ERROR, "连带", "详情", "连带", dependsOnStep = 1)
        val o3 = CanvasHintOverlay(InkStepBox(v, 3, InkRect(0.130f, 0.688f, 0.305f, 0.728f), emptyList(), 3), InkTip.ERROR, "连带", "详情", "连带", dependsOnStep = 1)

        val aligned = CoachCanvasLayout.alignCheckTargetBoxes(listOf(o1, o2, o3), sheetSteps, ::docToRef)
        val r1 = aligned.getValue(1)
        val r2 = aligned.getValue(2)
        val r3 = aligned.getValue(3)

        assertEquals("First error must snap strictly onto L6 (= 4x)", docToRef(l6.bounds).centerY, r1.centerY, 1.5f)
        assertEquals("Second error must snap strictly onto L7 (=> 4x=y)", docToRef(l7.bounds).centerY, r2.centerY, 1.5f)
        assertEquals("Third error must snap strictly onto L8 (=> x=1, y=4)", docToRef(l8.bounds).centerY, r3.centerY, 1.5f)
        assertTrue("Aligned target frames must never vertically overlap adjacent lines", r1.bottom < r2.top && r2.bottom < r3.top)

        // Also verify bitmap-scanned PDF ink bands (when page.strokes / sheetSteps is EMPTY, like noisy.png!)
        val scannedRuns = listOf(
            // = 4x (y=480..504 in ref space)
            ScreenRect(204f, 480f, 260f, 492f), ScreenRect(245f, 490f, 300f, 504f),
            // => 4x=y (y=532..556)
            ScreenRect(162f, 532f, 230f, 544f), ScreenRect(220f, 542f, 300f, 556f),
            // => x=1, y=4 (y=584..608)
            ScreenRect(162f, 584f, 280f, 596f), ScreenRect(270f, 594f, 360f, 608f),
        )
        val bands = CoachCanvasLayout.extractInkLineBands(scannedRuns)
        assertEquals("Should cluster into 3 crisp visual line bands", 3, bands.size)
        val alignedBitmap = CoachCanvasLayout.alignCheckTargetBoxes(listOf(o1, o2, o3), emptyList(), ::docToRef, bands)
        assertEquals("Noisy box1 on image-backed page must snap onto =4x band, not cut into next row", bands[0].centerY, alignedBitmap.getValue(1).centerY, 1.5f)
        assertTrue("Snapped box1 bottom must stay above => 4x=y top", alignedBitmap.getValue(1).bottom < bands[1].top)

        // Closely spaced expanded scan rows (like noisy.png =4x vs =>4x=y) must NOT merge,
        // and an unaligned noisy box cutting through ink must trigger non-crossing side-mark fallback.
        val tightScanStrips = listOf(
            ScreenRect(204f, 480f, 300f, 488f), ScreenRect(204f, 485f, 300f, 493f), ScreenRect(204f, 490f, 300f, 500f),
            ScreenRect(162f, 504f, 300f, 512f), ScreenRect(162f, 509f, 300f, 520f),
        )
        val tightBands = CoachCanvasLayout.extractInkLineBands(tightScanStrips)
        assertEquals("Tightly stacked handwriting rows separated by >=4px must stay separate", 2, tightBands.size)
        val noisyStraddle = ScreenRect(200f, 487f, 305f, 508f)
        assertTrue("Unaligned noisy box cutting =4x and =>4x=y must trigger checkEdgeCutsInk", CoachCanvasLayout.checkEdgeCutsInk(noisyStraddle, tightBands))
        assertTrue("Unaligned noisy underline landing on =>4x=y must trigger underlineCutsInk", CoachCanvasLayout.underlineCutsInk(noisyStraddle, tightBands))
        assertFalse("Cleanly aligned =4x band must not falsely trigger checkEdgeCutsInk", CoachCanvasLayout.checkEdgeCutsInk(tightBands[0], tightBands))
        assertFalse("Cleanly aligned =4x band with clear gap below must not falsely trigger underlineCutsInk", CoachCanvasLayout.underlineCutsInk(tightBands[0], listOf(tightBands[0], ScreenRect(162f, 510f, 300f, 525f))))
    }

    @Test fun mergeConsequenceGroupsCollapsesAdjacentSameRootConsequences() {
        val v = InkVersion(InkQuestion("n", "p", "q"), 1)
        val o1 = CanvasHintOverlay(InkStepBox(v, 1, InkRect(0.15f, 0.50f, 0.25f, 0.54f), emptyList(), 1), InkTip.ERROR, "首错", "详情", "化简")
        val o2 = CanvasHintOverlay(InkStepBox(v, 2, InkRect(0.13f, 0.58f, 0.25f, 0.62f), emptyList(), 2), InkTip.ERROR, "连带", "详情", "连带", dependsOnStep = 1)
        val o3 = CanvasHintOverlay(InkStepBox(v, 3, InkRect(0.13f, 0.65f, 0.30f, 0.69f), emptyList(), 3), InkTip.ERROR, "连带", "详情", "连带", dependsOnStep = 1)
        val boxes = mapOf(
            1 to ScreenRect(180f, 420f, 300f, 454f),
            2 to ScreenRect(156f, 488f, 300f, 522f),
            3 to ScreenRect(156f, 548f, 360f, 582f),
        )
        val groups = CoachCanvasLayout.mergeConsequenceGroups(listOf(o1, o2, o3), boxes)
        assertEquals("Adjacent same-root consequences must merge into one de-emphasized group", 1, groups.size)
        val g = groups.single()
        assertEquals(1, g.dependsOnStep)
        assertEquals(2, g.count)
        assertEquals(488f, g.mergedRect.top, 0.1f)
        assertEquals(582f, g.mergedRect.bottom, 0.1f)
    }

    @Test fun compactFallbackNeverShootsLeaderAcrossPlacedCalloutOrFloatsFarAway() {
        // Reproduces Screenshot 5: step 1 callout sits to the right of step 1; step 2 directly below
        // MUST NOT float to far right (x > 900) and shoot a brown arrow through step 1's red text!
        val pane = ScreenRect(12f, 12f, 1188f, 836f)
        val step1 = ScreenRect(204f, 476f, 300f, 504f)
        val step2 = ScreenRect(162f, 526f, 294f, 554f)
        val step3 = ScreenRect(162f, 578f, 354f, 606f)
        val expAbove = ScreenRect(114f, 420f, 774f, 450f) // long det(A) expansion right above step 1

        val res = layoutPaperAnnotations(
            specs = listOf(
                PaperAnnotationSpec(1, step1, step1, InkMark.UNDERLINE, InkSpan.WHOLE, 340f, 58f, 44f, 26f, 0),
                PaperAnnotationSpec(2, step2, step2, InkMark.BRACKET, InkSpan.WHOLE, 240f, 36f, 44f, 26f, 1),
                PaperAnnotationSpec(3, step3, step3, InkMark.BRACKET, InkSpan.WHOLE, 240f, 36f, 44f, 26f, 2),
            ),
            allVisibleSteps = listOf(expAbove, step1, step2, step3),
            textObstacles = emptyList(),
            reservedChrome = listOf(ScreenRect(12f, 12f, 1188f, 56f), ScreenRect(12f, 788f, 1188f, 836f)),
            visiblePane = pane,
            gap = 18f,
            inkClearance = 6f,
            preferMargins = true,
        )

        val item1 = res.placed.first { it.step == 1 }
        for (other in res.placed) {
            for (peer in res.placed) {
                if (other.step == peer.step) continue
                assertFalse("Annotations ${other.step} and ${peer.step} must never overlap", other.noteRect.intersects(peer.noteRect))
                if (other.drawArrow) {
                    assertFalse(
                        "Leader arrow of step ${other.step} must NEVER cross step ${peer.step} text (${other.leaderFrom}->${other.leaderTo} vs ${peer.noteRect})",
                        peer.noteRect.intersectsSegment(other.leaderFrom.x, other.leaderFrom.y, other.leaderTo.x, other.leaderTo.y),
                    )
                }
            }
            if (other.compact) {
                val dist = hypot(other.leaderTo.x - other.leaderFrom.x, other.leaderTo.y - other.leaderFrom.y)
                assertTrue("Compact badge ${other.step} must stay close to its target, not float far away (dist=$dist)", dist <= 140f)
            }
        }
        assertFalse("First error must not overlap long expansion line above", item1.noteRect.intersects(expAbove))
    }

    @Test fun topControlsLeaveResetReachableAcrossWidths() {
        assertEquals(10f, CoachCanvasLayout.capsuleEndDp(1200f, 1f))
        assertEquals(124f, CoachCanvasLayout.capsuleEndDp(480f, 1f))
        assertTrue(CoachCanvasLayout.capsuleEndDp(480f, 1.5f) > 124f)
        assertTrue(CoachCanvasLayout.capsuleEndDp(260f, 2f) < 130f)
    }

    @Test fun floatingCardAutoDocksToEmptyRightMarginAndPreservesDraggedPosition() {
        // Landscape exam page: Q2 + fill-in-the-blank at x=160..1120, right side x=1220..1800 is empty!
        val q2Target = ScreenRect(160f, 340f, 1120f, 440f)
        val autoPos = CoachCanvasLayout.computeFloatingCardOffset(
            containerWidth = 1800f,
            containerHeight = 1040f,
            cardWidth = 540f,
            cardHeight = 520f,
            targetRect = q2Target,
            contentObstacles = listOf(q2Target, ScreenRect(160f, 460f, 1100f, 700f)),
            capsuleRect = ScreenRect(520f, 12f, 1280f, 100f),
            customPosFrac = null,
            margin = 16f,
        )
        val autoCard = ScreenRect(autoPos.x, autoPos.y, autoPos.x + 540f, autoPos.y + 520f)
        assertFalse("Auto-docked solution card $autoCard must NOT cover Q2 blank line $q2Target", autoCard.intersects(q2Target))
        assertTrue("Auto-docked card should land in right empty margin (left=${autoPos.x})", autoPos.x >= 1130f)

        // User drags card to custom bottom-left spot -> persists without snap-back and clamps cleanly after split resize
        val frac = CoachCanvasLayout.toCustomPosFrac(40f, 460f, 1800f, 1040f, 540f, 520f, 16f)
        val restored = CoachCanvasLayout.computeFloatingCardOffset(1800f, 1040f, 540f, 520f, q2Target, emptyList(), null, frac, 16f)
        assertEquals(40f, restored.x, 2f)
        assertEquals(460f, restored.y, 2f)

        val clampedNarrow = CoachCanvasLayout.computeFloatingCardOffset(720f, 640f, 420f, 380f, q2Target, emptyList(), null, Offset(0.98f, 0.98f), 16f)
        assertTrue("Clamped card must stay strictly visible after split/rotation", clampedNarrow.x + 420f <= 720f - 15f && clampedNarrow.y + 380f <= 640f - 15f)

        // Narrow phone (888x1469) & split (1401x1825) with bottom capsule and top-right "144% 重置" pill:
        // floating hint card must NEVER cover the top-right zoom reset pill!
        val zoomResetPill = ScreenRect(620f, 0f, 888f, 130f)
        val bottomCapsule = ScreenRect(40f, 1280f, 848f, 1450f)
        val phoneTarget = ScreenRect(180f, 520f, 520f, 680f)
        val phoneCardPos = CoachCanvasLayout.computeFloatingCardOffset(
            containerWidth = 888f,
            containerHeight = 1469f,
            cardWidth = 820f,
            cardHeight = 360f,
            targetRect = phoneTarget,
            contentObstacles = listOf(ScreenRect(120f, 420f, 860f, 880f)),
            capsuleRect = bottomCapsule,
            customPosFrac = null,
            margin = 20f,
            extraChromeRects = listOf(zoomResetPill),
        )
        val phoneCardRect = ScreenRect(phoneCardPos.x, phoneCardPos.y, phoneCardPos.x + 820f, phoneCardPos.y + 360f)
        assertFalse("Phone floating hint card $phoneCardRect must NEVER cover top-right 144% zoom reset pill $zoomResetPill", phoneCardRect.intersects(zoomResetPill))
        assertFalse("Phone floating hint card $phoneCardRect must NEVER cover bottom capsule $bottomCapsule", phoneCardRect.intersects(bottomCapsule))

        // Split-screen 144% & 100% reset (1401x1825 @ 450dpi) and Phone 144% (888x1469 @ 360dpi):
        // adaptiveCardVerticalBudget must constrain card height into the real open vertical band with 0 content overlap!
        val d450 = 2.8125f
        val splitContent144 = listOf(ScreenRect(110f, 464f, 1220f, 1170f))
        val splitCapsule = ScreenRect(120f, 1575f, 1280f, 1805f)
        val splitReset = ScreenRect(1050f, 0f, 1401f, 168f)
        val splitBudget = CoachCanvasLayout.adaptiveCardVerticalBudget(
            containerWidth = 1401f,
            containerHeight = 1825f,
            density = d450,
            sideCardWidthPx = 870f,
            targetRect = ScreenRect(120f, 520f, 540f, 700f),
            contentObstacles = splitContent144,
            capsuleRect = splitCapsule,
            extraChromeRects = listOf(splitReset),
            margin = 28f,
            defaultMaxHeightPx = 876f,
        )
        assertTrue("Split 144% must switch to compact scrollable mode inside open vertical band", splitBudget.compactChrome)
        assertFalse("Split 144% has ~380px open bottom band -> directly readable scrollable card, not mini-bar", splitBudget.collapseToMiniBar)
        val splitPos = CoachCanvasLayout.computeFloatingCardOffset(
            containerWidth = 1401f,
            containerHeight = 1825f,
            cardWidth = 1260f,
            cardHeight = splitBudget.maxCardHeightPx,
            targetRect = ScreenRect(120f, 520f, 540f, 700f),
            contentObstacles = splitContent144,
            capsuleRect = splitCapsule,
            customPosFrac = null,
            margin = 28f,
            extraChromeRects = listOf(splitReset),
        )
        val splitCardRect = ScreenRect(splitPos.x, splitPos.y, splitPos.x + 1260f, splitPos.y + splitBudget.maxCardHeightPx)
        assertFalse("Split 144% card $splitCardRect must NOT overlap exam header/Q1/Q2 ${splitContent144.first()}", splitCardRect.intersects(splitContent144.first()))
        assertFalse("Split 144% card $splitCardRect must NOT overlap zoom reset $splitReset", splitCardRect.intersects(splitReset))
        assertFalse("Split 144% card $splitCardRect must NOT overlap bottom capsule $splitCapsule", splitCardRect.intersects(splitCapsule))

        // Phone 144% (888x1469 @ 360dpi): card fits strictly below bottom multiple-choice row with 0 overlap!
        val d360 = 2.25f
        val phoneExam = listOf(ScreenRect(70f, 430f, 830f, 940f))
        val phoneBudget = CoachCanvasLayout.adaptiveCardVerticalBudget(
            containerWidth = 888f,
            containerHeight = 1469f,
            density = d360,
            sideCardWidthPx = 820f,
            targetRect = ScreenRect(90f, 480f, 460f, 650f),
            contentObstacles = phoneExam,
            capsuleRect = bottomCapsule,
            extraChromeRects = listOf(zoomResetPill),
            margin = 20f,
            defaultMaxHeightPx = 705f,
        )
        assertTrue("Phone 144% card height (${phoneBudget.maxCardHeightPx}) must fit inside open vertical band (<= 330px)", phoneBudget.maxCardHeightPx <= 330f)
        val phonePos2 = CoachCanvasLayout.computeFloatingCardOffset(
            containerWidth = 888f,
            containerHeight = 1469f,
            cardWidth = 840f,
            cardHeight = phoneBudget.maxCardHeightPx,
            targetRect = ScreenRect(90f, 480f, 460f, 650f),
            contentObstacles = phoneExam,
            capsuleRect = bottomCapsule,
            customPosFrac = null,
            margin = 20f,
            extraChromeRects = listOf(zoomResetPill),
        )
        val phoneCardRect2 = ScreenRect(phonePos2.x, phonePos2.y, phonePos2.x + 840f, phonePos2.y + phoneBudget.maxCardHeightPx)
        assertFalse("Phone 144% card $phoneCardRect2 must NOT cover multiple-choice row ${phoneExam.first()}", phoneCardRect2.intersects(phoneExam.first()))
        assertFalse("Phone 144% card $phoneCardRect2 must NOT cover zoom reset $zoomResetPill", phoneCardRect2.intersects(zoomResetPill))

        // Ultra-tight phone zoom where neither top nor bottom has 86dp open -> auto-collapse to draggable mini-bar
        val tightBudget = CoachCanvasLayout.adaptiveCardVerticalBudget(
            containerWidth = 888f,
            containerHeight = 1469f,
            density = d360,
            sideCardWidthPx = 820f,
            targetRect = ScreenRect(90f, 220f, 800f, 1180f),
            contentObstacles = listOf(ScreenRect(40f, 190f, 840f, 1210f)),
            capsuleRect = bottomCapsule,
            extraChromeRects = listOf(zoomResetPill),
            margin = 20f,
            defaultMaxHeightPx = 705f,
        )
        assertTrue("Ultra-tight pane (<86dp free vertically) must collapse to expandable mini-bar", tightBudget.collapseToMiniBar)

        // Full landscape 3000x2120 @ 450dpi with open right scratchpad column -> stays full-height side-docked!
        val landBudget = CoachCanvasLayout.adaptiveCardVerticalBudget(
            containerWidth = 2980f,
            containerHeight = 1825f,
            density = d450,
            sideCardWidthPx = 665f,
            targetRect = ScreenRect(260f, 520f, 1100f, 840f),
            contentObstacles = listOf(ScreenRect(260f, 520f, 2273f, 1500f)),
            capsuleRect = ScreenRect(800f, 1620f, 2180f, 1800f),
            extraChromeRects = listOf(ScreenRect(2630f, 0f, 2980f, 168f)),
            margin = 28f,
            defaultMaxHeightPx = 1314f,
        )
        assertFalse("Full landscape with open scratchpad must stay full-height side card", landBudget.compactChrome)
        assertFalse("Full landscape with open scratchpad must NOT collapse to mini-bar", landBudget.collapseToMiniBar)

        // Mini-bar formula safety: short inline radical keeps full expression for CoachFormulaText,
        // while complex 2D fractions or over-long inline math fall back to clean title (zero raw LaTeX / broken math).
        val shortSolveMini = CoachCanvasLayout.miniBarDisplayText("点到平面的距离计算", "\\sqrt{2}", maxVisibleChars = 22)
        assertEquals("Short inline radical stays intact for CoachFormulaText rendering", "点到平面的距离计算 · \\sqrt{2}", shortSolveMini)
        val fracSolveMini = CoachCanvasLayout.miniBarDisplayText("点到平面的距离计算", "d=\\frac{|10|}{\\sqrt{50}}=\\sqrt{2}", maxVisibleChars = 26)
        assertEquals("Complex 2D fraction must fall back to clean complete title in 1-line mini-bar", "点到平面的距离计算", fracSolveMini)
        val longHintMini = CoachCanvasLayout.miniBarDisplayText("分步提示 1/3", "观察该四阶行列式：主对角线均为 2，相邻次对角线为 1，可记为三对角行列式 D_n。", maxVisibleChars = 22)
        assertEquals("Long hint containing D_n must fall back to clean title instead of cutting formula", "分步提示 1/3", longHintMini)
    }

    @Test fun conciseCalloutKeepsFormulasIntactAndErrorCopyAvoidsMisleadingModelSwitch() {
        val raw = "行列式展开后的化简漏掉常数项 -3，应写 det(A)=4x-3，而不是 4x。"
        val concise = CoachCanvasLayout.concisePaperCallout(raw, maxChars = 28)
        assertTrue("Concise callout must stay compact: $concise", concise.length <= 42)
        assertTrue("Must not cut mid-formula inside det(A)=4x-3: $concise", !concise.endsWith("det(A)=4x-") && !concise.endsWith("4x-"))
        assertFalse("Must never end with dangling '而不是…': $concise", concise.endsWith("而不是…"))

        val matrixTip = "化简漏掉了常数项 -3；应写成 det(A)=4x-3，而不是 4x。"
        val matrixConcise = CoachCanvasLayout.concisePaperCallout(matrixTip, maxChars = 28)
        assertEquals("Short 32-char matrix tip should stay complete instead of chopping last 3 chars", matrixTip, matrixConcise)

        val chineseTip = "第二组的比例以余量为基数，先从总量中减去第一组完成的部分，再乘以二分之一。"
        assertEquals("37-char Chinese single sentence must stay complete in inline mode", chineseTip, CoachCanvasLayout.concisePaperCallout(chineseTip, maxChars = 38))

        val calculusTip = "商法则的分母还需平方，请重新核对分子中复合函数求导后的内层因子，再将两部分通分并整理。"
        assertEquals("43-char calculus tip must stay complete in inline mode without cutting at 内层因子…", calculusTip, CoachCanvasLayout.concisePaperCallout(calculusTip, maxChars = 38))

        // 450dpi 3000x2120 right scratchpad margin (683px = 243dp) must shrink floating card width to clear Q2/Q3!
        val density450 = 2.8125f
        val q2q3Obs = listOf(
            ScreenRect(260f, 960f, 2108f, 1036f),
            ScreenRect(260f, 1077f, 2273f, 1144f),
        )
        val width450 = CoachCanvasLayout.adaptiveCardWidthDp(
            containerWidthDp = 2980f / density450,
            containerHeightPx = 2000f,
            density = density450,
            targetRect = ScreenRect(260f, 520f, 1100f, 840f),
            contentObstacles = q2q3Obs,
            marginPx = 10f * density450,
        )
        assertTrue("450dpi card width (${width450 * density450}px) must fit cleanly inside 683px right margin", width450 * density450 <= 680f)
        assertTrue("450dpi card width ($width450 dp) must remain readable (>=205dp)", width450 >= 205f)

        // Blank unrelated box must NOT snap onto an unrelated line 83px away, and hasInkInside must be false
        val v = InkVersion(InkQuestion("n", "p", "q"), 1)
        val unrelatedStem = ScreenRect(24f, 660f, 410f, 686f)
        val unrelatedAns = ScreenRect(324f, 744f, 480f, 770f)
        val blankBox = InkRect(0.27f, 0.552f, 0.42f, 0.574f) // y=662..688? Wait: refH=1200 -> y=662, x=324..504 (right of stem, above ans)
        val blankOverlay = CanvasHintOverlay(InkStepBox(v, 1, blankBox, emptyList(), 1), InkTip.ERROR, "乘积应为 42", "详情", "乘法")
        val noSnap = CoachCanvasLayout.alignCheckTargetBoxes(
            listOf(blankOverlay),
            emptyList(),
            { r -> ScreenRect(r.left * 1200f, r.top * 1200f, r.right * 1200f, r.bottom * 1200f) },
            listOf(ScreenRect(24f, 660f, 290f, 686f), unrelatedAns),
        )
        assertEquals("Blank box must never jump horizontally onto unrelated stem", 324f, noSnap.getValue(1).left, 0.5f)
        assertFalse("Blank box on inked page must report hasInkInside=false", CoachCanvasLayout.hasInkInside(noSnap.getValue(1), listOf(ScreenRect(24f, 660f, 290f, 686f), unrelatedAns)))

        // Dense 2-line merged scan band (>1.45x raw height) must NEVER swallow stem into answer (zh.png / equations)
        val tallMergedBand = ScreenRect(24f, 520f, 720f, 588f) // 68px tall > 1.45 * 24px
        val ansOnlyBox = InkRect(0.12f, 0.470f, 0.35f, 0.490f) // y=564..588 (24px tall)
        val zhOverlay = CanvasHintOverlay(InkStepBox(v, 1, ansOnlyBox, emptyList(), 1), InkTip.ERROR, chineseTip, "详情", "比例")
        val zhAligned = CoachCanvasLayout.alignCheckTargetBoxes(
            listOf(zhOverlay),
            emptyList(),
            { r -> ScreenRect(r.left * 1200f, r.top * 1200f, r.right * 1200f, r.bottom * 1200f) },
            listOf(tallMergedBand),
        )
        assertEquals("Single-line answer must never expand into 2-line merged band", 564f, zhAligned.getValue(1).top, 0.5f)

        // Single drifted box on scanned page must NOT snap downward onto correct next row (48+1=49)
        val line48 = ScreenRect(90f, 480f, 200f, 502f)
        val line49 = ScreenRect(90f, 516f, 210f, 538f)
        val driftRaw = InkRect(90f / 1200f, 498f / 1200f, 200f / 1200f, 520f / 1200f)
        val driftOverlay = CanvasHintOverlay(InkStepBox(v, 1, driftRaw, emptyList(), 1), InkTip.ERROR, "乘积应为 42", "详情", "乘法")
        val driftAligned = CoachCanvasLayout.alignCheckTargetBoxes(
            listOf(driftOverlay),
            emptyList(),
            { r -> ScreenRect(r.left * 1200f, r.top * 1200f, r.right * 1200f, r.bottom * 1200f) },
            listOf(line48, line49),
        )
        assertTrue("Single ambiguous drifted box must NOT snap downward onto 48+1=49", driftAligned.getValue(1).centerY <= 510f)

        // Positive/negative check for clean single-line text box vs straddling multi-line box:
        // A clean single-line box slightly below baseline (e.g. CompareCoachTest '= 4x') must stay exact,
        // while a straddling box in a 2-line chain still snaps cleanly onto the upper line.
        val cleanTextBand = ScreenRect(176f, 512f, 232f, 539f) // baseline y=0.495 -> metrics.top..bottom
        val nextTextBand = ScreenRect(120f, 558f, 220f, 585f)
        val cleanSingleRaw = InkRect(0.139f, 0.482f, 0.219f, 0.517f) // centerY=0.4995 (539.5 in 1080)
        val cleanOverlay = CanvasHintOverlay(InkStepBox(v, 1, cleanSingleRaw, emptyList(), 1), InkTip.ERROR, "应为 4x-3", "详情", "行列式")
        val cleanRes = CoachCanvasLayout.alignCheckTargetBoxes(
            listOf(cleanOverlay),
            emptyList(),
            { r -> ScreenRect(r.left * 1200f, r.top * 1080f, r.right * 1200f, r.bottom * 1080f) },
            listOf(cleanTextBand, nextTextBand),
        )
        assertEquals("Clean single-line box with zero neighbor collision must keep its exact anchor", 0.4995f * 1080f, cleanRes.getValue(1).centerY, 0.5f)

        val glued = glueOrphanTail("利用 rank(A-I)=1 确定 x，再代回迹或行列式关系求 y。")
        assertTrue("glueOrphanTail must glue trailing symbol to preceding CJK char", glued.contains("求\u2060y\u2060。"))

        // P01, P05, P06 user messages must NOT mislead users to switch models!
        for (err in listOf(InkError.BAD_JSON, InkError.NO_SPECIFIC_HINT, InkError.INVALID_RESPONSE)) {
            val msg = coachErrorText(err, InkAction.CHECK)
            assertFalse("Error $err must not tell user to switch models: $msg", msg.contains("换模型"))
            assertNotNull("Diagnostic code should remain available on demand for $err", coachErrorDiagCode(err))
        }
        assertEquals("没有收到可读回答，可重试", coachErrorText(InkError.BAD_JSON, InkAction.NEXT_STEP))
        assertTrue(coachErrorText(InkError.BLOCKED_HINT, InkAction.NEXT_STEP).contains("下一步"))
        assertTrue(coachErrorText(InkError.BLOCKED_HINT, InkAction.HINT).contains("分步提示"))
    }
}
