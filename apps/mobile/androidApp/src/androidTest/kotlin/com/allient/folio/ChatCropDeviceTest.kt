package com.allient.folio

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import androidx.compose.ui.geometry.Offset
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** Synthetic pages, local renderer and in-memory replies only. */
class ChatCropDeviceTest {
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private fun line(x:Float,y:Float)=InkStroke("Pen",Color.BLACK,4f,
        listOf(InkPoint(x,y,1f),InkPoint(x+.04f,y+.08f,1f)))
    private fun sheet(p:NotebookPage,dy:Float=0f)=ChatSheet(p,0f,dy,600f,800f,RectF(0f,dy,600f,dy+800f))
    private val path=listOf(Offset(60f,80f),Offset(460f,80f),Offset(60f,560f))
    private fun book(vararg p:NotebookPage)=listOf(Notebook(title="代数",pages=p.toList()))

    @Test fun capturesOriginalPolygonAndOnlyDetectsVisibleChanges() {
        val p=NotebookPage(strokes=listOf(line(.15f,.15f)))
        val shot=ChatCrop.capture(ctx.filesDir,path,listOf(sheet(p)))
        val outside=p.copy(strokes=p.strokes+line(.60f,.55f))
        assertEquals(shot.preview,shot.reread(ctx.filesDir,book(outside))!!.preview)
        val changed=p.copy(strokes=p.strokes+line(.31f,.22f))
        val fresh=shot.reread(ctx.filesDir,book(NotebookPage(),changed))!!
        assertEquals(p.id,shot.pageId)
        assertEquals(shot.id,fresh.id)
        assertNotEquals(shot.preview,fresh.preview)
        assertEquals(shot.preview,fresh.reread(ctx.filesDir,book(p))!!.preview)
        assertNull(shot.reread(ctx.filesDir,book(NotebookPage())))
        assertNull(shot.reread(ctx.filesDir,book(p,p)))
    }

    @Test fun visibleSheetsNeverGuessTheDestination() {
        val a=NotebookPage();val b=NotebookPage()
        val sheets=listOf(sheet(a),sheet(b,800f))
        val cut=ChatCrop.capture(ctx.filesDir,path.map { it+Offset(0f,800f) },sheets)
        assertEquals(b.id,cut.pageId)
        val mixed=ChatCrop.capture(ctx.filesDir,path.map { it+Offset(0f,550f) },sheets)
        assertNull(mixed.pageId)
        assertTrue(mixed.packet().getBoolean("multi"))
    }

    @Test fun artRequiresSeparateCapabilityAndContainsOnlyConfirmedText(){
        val p=profileFor("OpenAI").put("key","fixture").put("model","chat")
        assertFalse(p.canDrawIllustration())
        p.put("imageGeneration",true)
        assertTrue(p.publicProfile().getBoolean("imageGeneration"))
        assertFalse(p.publicProfile().has("key"))
        val art=ImageTeacher(p)
        val body=art.body("茎叶结构")
        assertEquals(1,body.getInt("n"))
        assertEquals("茎叶结构",body.getString("prompt"))
        assertFalse(body.has("messages")||body.has("input")||body.has("image")||body.has("key"))
        for(source in listOf("DeepSeek","ChatGPT","兼容接口")) {
            assertFalse(profileFor(source).put("imageGeneration",true).put("key","fixture").canDrawIllustration())
        }
        assertTrue(runCatching{art.body(" ")}.isFailure)
        assertTrue(runCatching{art.body("x".repeat(4001))}.isFailure)
        assertTrue(runCatching{art.decode(jo("data" to JSONArray().put(jo("url" to "https://example.invalid/"))))}.isFailure)
        val jpg=Bitmap.createBitmap(64,64,Bitmap.Config.ARGB_8888).apply{eraseColor(Color.BLUE)}.forChat()
        val img=art.decode(jo("data" to JSONArray().put(jo("b64_json" to jpg.substringAfter(',')))))
        val dir=File(ctx.cacheDir,"chat-art-"+System.nanoTime())
        val pics=QuestionPictures(dir)
        val id="ca".repeat(16)
        val ids=pics.referenced(JSONArray().put(jo("messages" to JSONArray().put(
            jo("role" to "assistant","illustration" to true,"pictureId" to id)))))
        pics.put(jo("id" to id,"src" to img),ids)
        assertEquals(img,pics.read(id))
        pics.retain(emptySet())
        assertNull(pics.read(id))
        dir.delete()
    }
}
