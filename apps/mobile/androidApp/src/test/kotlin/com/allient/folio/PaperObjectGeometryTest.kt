package com.allient.folio

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import org.junit.Assert.*
import org.junit.Test

class PaperObjectGeometryTest {
    private val page = Offset(1000f, 1600f)
    private val image = InkImage(path = "media/公式.png", x = .2f, y = .2f, width = .4f, height = .125f)

    @Test fun noMovementAtAnyContactAndThinImageNeverJumps() {
        val line = image.copy(height = .005f)
        for (i in 0..7) assertEquals(line, line.resizedOnPaper(i, Offset.Zero, page, 48f, false))
        val barely = line.resizedOnPaper(2, Offset(1f, 1f), page, 48f, false)
        assertEquals(line.height, barely.height, .0001f)
        assertEquals(line.width, barely.width, .002f)
        assertEquals(line.width / line.height, barely.width / barely.height, .001f)
    }

    @Test fun eachCornerStaysProportionalAtPageLimit() {
        val box = Rect(200f, 320f, 600f, 520f)
        for (handle in 0..3) {
            val pivot = box.opposite(handle)
            val next = image.resizedOnPaper(handle, (box.center - pivot) * 100f, page, 12f, false)
            val after = Rect(next.x * page.x, next.y * page.y, (next.x + next.width) * page.x, (next.y + next.height) * page.y)
            assertTrue(next.width > image.width)
            assertEquals(image.width / image.height, next.width / next.height, .0001f)
            assertEquals(0f, (after.opposite(handle) - pivot).getDistance(), .002f)
            assertTrue(after.left >= -.001f && after.top >= -.001f && after.right <= page.x + .001f && after.bottom <= page.y + .001f)
        }
    }

    @Test fun rotatedSideTracksPointerAndKeepsOppositeEdge() {
        val old = image.copy(rotation = 90f)
        val next = old.resizedOnPaper(5, Offset(100f, 60f), page, 12f, false)
        assertEquals(.5f, next.width, .0001f)
        assertEquals(old.height, next.height, .0001f)
        assertEquals(.4f, next.x + next.width / 2, .0001f)
        assertEquals(old.y + 50f / page.y, next.y, .0001f)
        val fixed = Offset(15f, 35f)
        val transformed = fixed.turned(37f, flipX = true)
        assertEquals(fixed.getDistance(), transformed.getDistance(), .0001f)
    }

    @Test fun dragDoesNotSnapWhenStartingPastEdgeAndReturnsToStart() {
        assertEquals(0f, paperDrag(0f, -.07f, 1.1f, 1f), 0f)
        assertEquals(.07f, paperDrag(.25f, .13f, .93f, 1f), .0001f)
        assertEquals(-.13f, paperDrag(-.7f, .13f, .93f, 1f), .0001f)
        assertEquals(0f, paperDrag(0f, .13f, .93f, 1f), 0f)
    }

    @Test fun sheetExclusionKeepsFullSizedGalleryAndCoachPicturesSelectable() {
        assertTrue(image.copy(x = 0f, y = 0f, width = 1f, height = 1f).isPaperBackdrop())
        assertTrue(image.copy(x = 0f, y = .25f, width = 1f, height = .5f).isPaperBackdrop())
        assertFalse(image.isPaperBackdrop())
        assertFalse(image.copy(x = 0f, y = .2f, width = 1f).isPaperBackdrop())
        assertFalse(image.copy(x = 0f, y = 0f, width = 1f, height = 1f, z = 1f).isPaperBackdrop())
        val sheet = image.copy(x = 0f, y = 0f, width = 1f, height = 1f)
        val uuid = "11111111-2222-3333-4444-555555555555"
        assertTrue(sheet.copy(path = "media/$uuid.png").isPaperBackdrop())
        assertTrue(sheet.copy(path = "media/${uuid}_$uuid.png").isPaperBackdrop())
        assertFalse(sheet.copy(path = "media/${uuid}_试卷.png").isPaperBackdrop())
        assertFalse(sheet.copy(path = "media/sol-$uuid.png").isPaperBackdrop())
    }

    @Test fun mixedCopyMovesAsOneAndRoundTripsWithoutSharingIds() {
        val t = InkText(text = "题目\n解法", x = .25f, y = .25f, rotation = 15f, flipY = true, alignment = "End")
        val s = InkStroke("Pen", 0, 3f, listOf(InkPoint(.1f, .12f, .4f), InkPoint(.2f, .2f, .73f)))
        val b = InkBlock(kind = InkBlock.Sticky, x = .3f, y = .5f, width = .4f, height = .1f)
        val source = ObjectClipboard(listOf(image), listOf(t), listOf(s), listOf(b))
        fun place(point: Offset, infinite: Boolean) = source.atPaperPoint("ink", 1.3f, point, infinite,
            { Rect(.2f, .2f, .3f, .3f) }, { Rect(.2f, .2f, .6f, .325f) })
        val copies = place(Offset(.98f, .97f), false)
        val moved = copies.images.single()
        assertNotEquals(image.id, moved.id)
        assertEquals(image.path, moved.path)
        assertEquals(1.3f, moved.z, 0f)
        assertEquals(1f, copies.blocks.single().run { x + width }, .0001f)
        assertEquals(1f, copies.blocks.single().run { y + height }, .0001f)
        assertEquals(.05f, copies.texts.single().x - moved.x, .0001f)
        assertEquals(.1f, moved.x - copies.strokes.single().points.first().x, .0001f)
        assertEquals(.73f, copies.strokes.single().points.last().pressure, .0001f)
        val page = NotebookPage().withPaperCopies(copies)
        val book = Notebook(title = "合成纸面", pages = listOf(page))
        // The existing notebook codec quantizes ink points. Check the exact stored points
        // and full original precision for the text, picture, note and all other fields.
        val storedInk = copies.strokes.single().copy(points = listOf(
            InkPoint(.4f, .52f, .4f), InkPoint(.5f, .6f, .73f)))
        val restored = NotebookJsonReader().parse(NotebookJson.notebook(book))
        assertEquals(page.copy(strokes = listOf(storedInk)), restored.pages.single())
        assertEquals(NotebookJson.notebook(book), NotebookJson.notebook(restored))
        val free = place(Offset(-2f, 1.5f), true)
        assertEquals(-2f, (free.strokes.single().points.first().x + free.blocks.single().run { x + width }) / 2, .0001f)
    }

    @Test fun copyBetweenSlideAndPortraitKeepsPixelAspectAndFile() {
        val source = image.copy(height = .8f, rotation = 17f, flipX = true)
        val clip = ObjectClipboard(images = listOf(source))
        assertSame(clip, clip.forPageShape(1.6f, 1.6f))
        val slide = clip.forPageShape(1.6f, .5625f).images.single()
        assertEquals(source.path, slide.path)
        assertEquals(source.rotation, slide.rotation, 0f)
        assertTrue(slide.flipX)
        assertEquals(source.width / (source.height * 1.6f), slide.width / (slide.height * .5625f), .0001f)
        assertTrue(slide.y >= 0 && slide.y + slide.height <= 1f)
    }

    @Test fun anchoredTextUsesVisualBoundsInsteadOfBaseline() {
        val t = InkText(text = "根号", x = .3f, y = .2f, alignment = "Center")
        val copy = ObjectClipboard(texts = listOf(t)).atPaperPoint("top", 1f, Offset(.6f, .7f), false,
            { Rect(.2f, .14f, .4f, .22f) }, { error("no image") }).texts.single()
        assertEquals(.6f, copy.x, .0001f)
        assertEquals(.72f, copy.y, .0001f)
        assertEquals("top", copy.layerId)
        assertNotEquals(t.id, copy.id)
    }

    @Test fun resizedRotatedImageNearEdgeKeepsPersistableAnchorAndCanShrink() {
        val tiny = image.copy(height = .006f)
        assertTrue(tiny.resizedOnPaper(2, Offset(-140f, 0f), page, 48f, false).height < tiny.height)
        val near = image.copy(x = .02f, rotation = 90f)
        val changed = near.resizedOnPaper(5, Offset(190f, 0f), page, 12f, false)
        assertTrue(changed.x >= 0f)
        assertTrue(changed.width > near.width)
        val book = Notebook(title = "旋转", pages = listOf(NotebookPage(images = listOf(changed))))
        assertEquals(changed, NotebookJsonReader().parse(NotebookJson.notebook(book)).pages.single().images.single())
    }
}
