package com.allient.folio

import org.junit.Assert.*
import org.junit.Test

class InsertSpaceTest {
    private fun point(y: Float, elapsed: Long = 0L) = InkPoint(.23f, y, .56f, elapsed)
    private fun stroke(vararg y: Float) = InkStroke("Pen", 123, 3f, y.mapIndexed { i, v -> point(v, 5L * i) })
    private fun plan(page: NotebookPage) = SpacePlan(page, 1.6f) {
        if (it.kind == "plain") (it.y - .023f)..(it.y + .008f) else it.y..(it.y + it.cardHeightFraction)
    }
    private fun same(expected: Float, actual: Float) = assertEquals(expected, actual, .00001f)
    private fun roundTrip(page: NotebookPage): NotebookPage {
        val json = NotebookJson.notebook(Notebook(title = "试卷", pages = listOf(page)))
        return NotebookJsonReader().parse(json).pages.single()
    }
    private fun sheet() = InkImage(path = "sample.png", x = 0f, y = .1f, width = 1f, height = .8f)

    @Test fun mixedPageUsesOnePhysicalTranslationAndKeepsEveryIdentity() {
        val page = NotebookPage(
            layers = listOf(InkLayer("ink", "笔"), InkLayer("locked", "原图", visible = false, locked = true)),
            strokes = listOf(stroke(.1f, .3f), stroke(.86f, 1f).copy(layerId = "locked", engine = "shape-v1", tags = listOf("尾"))),
            texts = listOf(InkText(text = "题", y = .25f), InkText(text = "录音", kind = "link-file", target = "A", y = .85f)),
            blocks = listOf(InkBlock(kind = InkBlock.Table, height = .2f, y = .7f, rows = listOf(.25f, .75f)),
                InkBlock(kind = InkBlock.Cover, height = .01f, y = .13f, review = "keep")),
            images = listOf(InkImage(path = "box", y = .74f, width = .2f, height = .15f, rotation = 15f),
                InkImage(path = "dot", y = .2f, height = .001f)),
            paperColor = "dark", template = "grid", outline = "A")
        val after = checkNotNull(plan(page).insert(.5f, .25f))
        same(1.25f, after.heightScale)
        assertEquals(page.id, after.id)
        assertEquals(page.layers, after.layers)
        assertEquals(page.outline, after.outline)
        assertEquals(page.strokes[0], after.strokes[0].copy(points = page.strokes[0].points))
        page.strokes.zip(after.strokes).forEachIndexed { i, (before, moved) ->
            assertEquals(before.copy(points = moved.points), moved)
            assertEquals(before.points.size, moved.points.size)
            before.points.zip(moved.points).forEach { (p, q) ->
                same(p.y + (if (i == 0) 0f else .25f), q.y * after.heightScale)
                assertEquals(p.copy(y = q.y), q)
            }
        }
        same(1f, after.strokes.last().points.last().y)
        same(.25f, after.texts.first().y * after.heightScale)
        val card = after.texts.last()
        same(1.1f, card.y * after.heightScale)
        same(page.texts.last().cardHeightFraction, card.cardHeightFraction * after.heightScale)
        val stored = roundTrip(after)
        assertEquals(after.copy(strokes = stored.strokes), stored)
        same(.95f, stored.blocks.first().y * stored.heightScale)
        same(.2f, stored.blocks.first().height * stored.heightScale)
        same(.99f, stored.images.first().y * stored.heightScale)
        same(.15f, stored.images.first().height * stored.heightScale)
        same(.01f, stored.blocks.last().height * stored.heightScale)
        same(.001f, stored.images.last().height * stored.heightScale)
        assertEquals(.86f, page.strokes.last().points.first().y)
    }

    @Test fun oldPdfUsesTheSamePictureAndRepeatedGapsLeaveNoHolesInSourceRows() {
        val image = sheet()
        val page = NotebookPage(images = listOf(image), paperColor = "dark")
        val first = roundTrip(checkNotNull(plan(page).insert(.5f, .25f)))
        val second = roundTrip(checkNotNull(plan(first).insert(.2f, .1f)))
        val again = roundTrip(checkNotNull(plan(second).insert(.55f, .1f)))
        assertEquals(2, again.gaps.size)
        same(1.5125f, again.heightScale)
        val moved = again.images.single()
        assertEquals(image.path, moved.path)
        assertEquals(image.id, moved.id)
        assertEquals(2, moved.gaps.size)
        same(.1f, moved.y * again.heightScale)
        same(.8f, moved.height * again.heightScale / moved.gaps.expandedHeight().toFloat())
        var end = 0f
        var drawn = 0f
        moved.gaps.forEachBand { from, to, shift ->
            same(end, from)
            assertTrue(to > from && shift >= 0f)
            end = to
            drawn += to - from
        }
        same(1f, end)
        same(1f, drawn)
        assertTrue(first.barePaperAt(.5f, .50f, 2f))
        assertFalse(first.barePaperAt(.5f, .35f, 2f))
        assertFalse(first.barePaperAt(.5f, .65f, 2f))
        assertTrue(image.gaps.isEmpty())
    }

    @Test fun insertingInMarginDoesNotStretchAnOldPdfOrPreventTheNextCut() {
        val base = NotebookPage(images = listOf(sheet().copy(flipY = true)))
        val moved = checkNotNull(plan(base).insert(.05f, .25f))
        val picture = moved.images.single()
        same(.35f, picture.y * moved.heightScale)
        same(.8f, picture.height * moved.heightScale)
        assertTrue(picture.gaps.isEmpty())
        val cut = checkNotNull(plan(moved).insert(.44f, .1f))
        same(.75f, cut.images.single().gaps.single().row.toFloat())
        assertTrue(cut.barePaperAt(.5f, .45f, 2.2f))
    }

    @Test fun crossingsSnapToAnOutsideEdgeOrRefuseAndNeverTearAGroup() {
        val page = NotebookPage(strokes = listOf(stroke(.31f, .42f), stroke(.41f, .56f)),
            texts = listOf(InkText(text = "跨线", y = .76f)),
            blocks = listOf(InkBlock(kind = InkBlock.Sticky, y = .12f, height = .15f)),
            images = listOf(InkImage(path = "a", y = .86f, height = .04f, width = .2f, rotation = 90f)))
        val planner = plan(page)
        assertNull(planner.insert(.2f, .1f))
        assertNull(planner.insert(.41f, .1f))
        assertNull(planner.insert(.75f, .1f))
        assertNull(planner.insert(.93f, .1f))
        assertNull(planner.lineAt(.41f, .02f))
        val line = checkNotNull(planner.lineAt(.32f, .06f))
        assertTrue(line < .31f)
        val after = checkNotNull(planner.insert(line, .1f))
        same(.41f, after.strokes.first().bounds.top * after.heightScale)
        same(.66f, after.strokes.last().bounds.bottom * after.heightScale)
    }

    @Test fun oldEncodingIsUnchangedAndInvalidOrOversizedEditsDoNothing() {
        val page = NotebookPage(images = listOf(sheet()), texts = listOf(InkText(text = "旧")))
        val old = NotebookJson.page(page)
        assertFalse(old.contains("\"gaps\""))
        assertFalse(old.contains("\"cardScale\""))
        assertEquals(page, roundTrip(page))
        val planner = plan(page)
        listOf(-1f, 0f, Float.NaN, Float.POSITIVE_INFINITY, 2.1f).forEach { assertNull(planner.insert(.5f, it)) }
        assertNull(planner.insert(Float.NaN, .1f))
        assertNull(planner.insert(1.1f, .1f))
        val full = checkNotNull(planner.insert(.6f, 2f))
        assertNull(plan(full).insert(.7f, .01f))
        assertEquals(old, NotebookJson.page(page))
        val invalid = NotebookJson.notebook(Notebook(title = "X")).replace("\"layers\":", "\"gaps\":[[0.2,999]],\"layers\":")
        same(1f, NotebookJsonReader().parse(invalid).pages.single().heightScale)
    }

    @Test fun changingATemplateKeepsTheCutAndANewNeighbourUsesTheOriginalPaper() {
        val template = sheet()
        val page = NotebookPage().withTemplatePicture(template)
        val margin = checkNotNull(plan(page).insert(.04f, .25f))
        val after = checkNotNull(plan(margin).insert(.6f, .2f))
        val replaced = after.withTemplatePicture(template.copy(path = "new"))
        assertEquals(after.gaps, replaced.gaps)
        val a = after.templatePictures().single()
        val b = replaced.templatePictures().single()
        same(a.y, b.y)
        same(a.height, b.height)
        same(a.gaps.single().row.toFloat(), b.gaps.single().row.toFloat())
        val blank = replaced.blankLike()
        assertTrue(blank.gaps.isEmpty())
        val fresh = blank.templatePictures().single()
        assertTrue(fresh.gaps.isEmpty())
        same(template.y, fresh.y)
        same(template.height, fresh.height)
        assertEquals("new", fresh.path)
        assertFalse(checkNotNull(plan(NotebookPage(images = listOf(sheet()))).insert(.04f, .25f)).canTakeTemplate())
    }

    @Test fun boxedQuestionFollowsInsertUndoAndRedo() {
        val next = listOf(PaperGap(.5, .25))
        val inside = InkRect(.2f, .45f, .4f, .55f)
        assertNull(inside.onResizedSheet(next, emptyList()))
        val lower = InkRect(.2f, .65f, .4f, .85f)
        val moved = checkNotNull(lower.onResizedSheet(emptyList(), next))
        same(.72f, moved.top)
        same(.88f, moved.bottom)
        val restored = checkNotNull(moved.onResizedSheet(next, emptyList()))
        same(lower.top, restored.top)
        same(lower.bottom, restored.bottom)
        same(.36f, checkNotNull(inside.onResizedSheet(emptyList(), next)).top)
        same(.64f, checkNotNull(inside.onResizedSheet(emptyList(), next)).bottom)
    }

    @Test fun subsequentWritingInTheGapIsOrdinaryMovableInk() {
        val first = checkNotNull(plan(NotebookPage()).insert(.5f, .25f))
        val written = first.copy(strokes = listOf(stroke(.52f, .55f)))
        val shifted = checkNotNull(plan(written).insert(.47f, .1f))
        same(.62f, shifted.strokes.single().points.first().y * 1.1f)
        assertEquals(1, shifted.gaps.size)
        val restored = roundTrip(shifted)
        same(.65f / 1.1f, restored.strokes.single().points.last().y)
    }
}
