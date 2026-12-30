package com.allient.folio

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class RainDeskTest {
    @Test fun offlineLessonSharesFollowLogicWithoutOnlineSession() {
        val ctx=InstrumentationRegistry.getInstrumentation().targetContext
        val book=practiceNotebook(ctx)
        val room=RainRoom()
        try {
            assertEquals(3,book.pages.size)
            book.pages.forEachIndexed { index,page ->
                assertTrue(page.layers.first().locked)
                assertEquals("rain-$index",page.images.single().layerId)
                assertTrue(File(page.images.single().path).length()>0)
            }
            room.startPractice(book)
            assertTrue(room.hasTeacher)
            assertNull(room.client)
            assertEquals(book.pages[0].id,room.followTarget(book,true,false))
            room.advancePractice(book)
            assertNull(room.followTarget(book,false,false))
            assertNull(room.followTarget(book,true,true))
            assertNull(room.followTarget(book.copy(id="different"),true,false))
            assertEquals(book.pages[1].id,room.followTarget(book,true,false))
            room.advancePractice(book)
            assertEquals(book.pages[2].id,room.followTarget(book,true,false))
            room.advancePractice(book)
            assertEquals(book.pages[0].id,room.followTarget(book,true,false))
            room.disconnect()
            assertFalse(room.hasTeacher)
            assertNull(room.followTarget(book,true,false))
        } finally {
            book.pages.flatMap { it.images }.forEach { File(it.path).delete() }
        }
    }
    // Manual anonymous reachability check. Never display or persist the token or image.
    @Test fun anonymousQrOnly() {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("rainQr") == "1")
        val api = RainClient("主站")
        try {
            val (image,token) = api.qr()
            assertTrue(image.width > 50 && token.isNotBlank())
            image.recycle()
        } catch(e: Exception) {
            val line = e.stackTrace.firstOrNull { it.fileName=="RainClass.kt" }?.lineNumber
            fail(rainError(e) + " (${e.javaClass.simpleName}, line $line)")
        } finally { api.close() }
    }
    @Test fun onlyEnrolledLiveClassesAreListed() {
        val records = JSONArray().put(jo("course_id" to 32, "course_name" to "测试课程"))
        val live = JSONArray().put(jo("courseId" to "32","lessonId" to "7"))
            .put(jo("courseId" to "33","lessonId" to "8"))
        assertEquals(listOf(RainLesson("7","测试课程")),rainLessons(records,live))
    }
    @Test fun timelineWinsAndPagesAreOneBased() {
        val start=rainPosition(jo("op" to "hello","presentation" to "a","slideindex" to 1,
            "timeline" to JSONArray().put(jo("type" to "slide","pres" to "b","si" to 3))),null)
        assertEquals(RainPosition("b",2),start)
        assertEquals(RainPosition("b",3),rainPosition(jo("op" to "slidenav","slide" to jo("si" to 4)),start))
        assertEquals(RainPosition("b",0),rainPosition(jo("op" to "slide","slideindex" to 1),start))
        assertNull(rainPosition(jo("op" to "quiz"),start))
        assertNull(rainPosition(jo("op" to "hello","presentation" to "../invalid"),null))
    }
    @Test fun mediaScope() {
        rainMedia("https://qn-scd1.yuketang.cn/a",false)
        rainMedia("https://mp.weixin.qq.com/a",true)
        for(url in listOf("https://mp.weixin.qq.com/a","http://www.yuketang.cn/a","https://yuketang.cn.other.org/",
            "https://www.yuketang.cn:999/","https://127.0.0.1/","file:///test")) {
            assertTrue(runCatching { rainMedia(url,false) }.isFailure)
        }
    }
    @Test fun snapshotCombinesLockedPageAndHandwriting() {
        val ctx=InstrumentationRegistry.getInstrumentation().targetContext
        val dir=ctx.filesDir
        val note=RainDeck("tag","测试",.5625f,listOf("","")).create()
        val bg=File.createTempFile("desk-test",".png",dir)
        val bitmap=Bitmap.createBitmap(160,90,Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.BLUE)
        bg.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG,100,it) }
        bitmap.recycle()
        val source=note.pages.first()
        assertTrue(source.layers.first().locked)
        val page=source.copy(images=listOf(InkImage(path=bg.path,x=0f,y=0f,width=1f,height=1f,layerId="rain-0")),
            strokes=listOf(InkStroke("Pen",Color.RED,18f,listOf(InkPoint(.1f,.5f,1f),InkPoint(.9f,.5f,1f)))))
        val out=renderExcerpt(dir,"destination",page,false,note.pageAspect,800,450,1f,0f,0f)
        try {
            val rendered=BitmapFactory.decodeFile(out.path)
            assertEquals(1920,rendered.width)
            assertEquals(1080,rendered.height)
            assertEquals("destination",out.pageId)
            assertTrue(Color.blue(rendered.getPixel(100,100))>230)
            assertTrue(Color.red(rendered.getPixel(960,540))>230)
            rendered.recycle()
            assertTrue(note.pages.last().strokes.isEmpty())
        } finally { bg.delete(); File(out.path).delete() }
    }
}
