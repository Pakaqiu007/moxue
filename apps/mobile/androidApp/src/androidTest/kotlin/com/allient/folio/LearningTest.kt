package com.allient.folio

import android.graphics.RectF
import androidx.test.platform.app.InstrumentationRegistry
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.*
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.zip.ZipOutputStream
import java.util.zip.ZipEntry

class LearningTest {
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun scanCoordinatesAndLimits() {
        val crop=StudyCrop(NotebookPage(),false,RectF(.2f,.3f,.8f,.7f),RectF(0f,0f,1f,1f))
        val data=coverResult("""{"action":"create_study_covers","boxes":[{"x":0.5,"y":0.25,"width":0.2,"height":0.1}]}""")
        val box=crop.boxes(data,"ink").single()
        assertEquals(.5f,box.x,.001f)
        assertEquals(.4f,box.y,.001f)
        assertEquals(.12f,box.width,.001f)
        assertEquals(.04f,box.height,.001f)
        assertEquals(InkBlock.Cover,box.kind)
        assertTrue(runCatching{coverResult("""{"action":"other","boxes":[]}""")}.isFailure)
        data.getJSONObject(0).put("width",.9)
        assertTrue(runCatching{crop.boxes(data,"ink")}.isFailure)
    }

    @Test fun documentsAndDeckSurviveRestart() {
        val name="test-learning-"+System.nanoTime()
        val tmp=File.createTempFile("study",".tmp",ctx.cacheDir)
        try {
            LearningStore(ctx,name).use { store ->
                tmp.writeText("普通段落".repeat(31000)+"曲线积分与格林公式")
                store.importFile("课本.txt",tmp)
                PDFBoxResourceLoader.init(ctx)
                PDDocument().use { doc ->
                    for(line in listOf("Limit","Integral")){
                        val page=PDPage()
                        doc.addPage(page)
                        PDPageContentStream(doc,page).use {
                            it.beginText();it.setFont(PDType1Font.HELVETICA,12f)
                            it.newLineAtOffset(30f,100f);it.showText(line);it.endText()
                        }
                    }
                    doc.save(tmp)
                }
                store.importFile("Calculus.pdf",tmp)
                ZipOutputStream(tmp.outputStream()).use { zip ->
                    fun part(path:String,s:String){
                        zip.putNextEntry(ZipEntry(path));zip.write(s.toByteArray());zip.closeEntry()
                    }
                    part("ppt/_rels/presentation.xml.rels","""<Relationship Id="r1" Target="slides/slide4.xml"/>""")
                    part("ppt/presentation.xml","""<sldId xmlns:r="urn:test" id="33" r:id="r1"/>""")
                    part("ppt/slides/slide4.xml","<p><t>积分中值定理</t></p>")
                }
                store.importFile("讲义.pptx",tmp)
                store.handle(jo("type" to "collect","card" to jo("question" to "公式","answer" to "解答")))
            }
            LearningStore(ctx,name).use { store ->
                val ids=store.sources().getJSONArray("docs").items().map{it.getString("id")}
                assertEquals(3,ids.size)
                assertEquals("第 2 页",store.search(ids,"Integral",false).getJSONObject(0).getString("location"))
                assertEquals(2,store.search(ids,"积分",false).length())
                assertEquals(0,store.search(ids.take(1),"格林公式",false).length())
                assertTrue(store.search(ids,"格林公式怎么用",false).length()>0)
                assertTrue(store.search(ids,"",true).length()>=3)
                store.handle(jo("type" to "forget","id" to ids.last()))
                assertEquals(0,store.search(ids,"格林公式",false).length())
                fun cards()=store.handle(jo("type" to "deck")).getJSONArray("cards")
                val id=cards().getJSONObject(0).getString("id")
                assertEquals("解答",store.handle(jo("type" to "readCard","id" to id)).getJSONObject("card").getString("answer"))
                store.handle(jo("type" to "grade","id" to id,"grade" to "Good"))
                assertEquals(1,cards().getJSONObject(0).getInt("days"))
                store.handle(jo("type" to "dropCard","id" to id))
                assertEquals(0,cards().length())
            }
        } finally { tmp.delete();ctx.deleteDatabase(name) }
    }
}
