package com.allient.folio

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import java.io.Closeable
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/** One rendered page at a time on learningIO. The bundled OCR client needs no model download. */
internal class CourseOcr(private val ctx:Context): Closeable {
    private val recognizer = lazy {
        TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
    }

    override fun close() {
        if (recognizer.isInitialized()) recognizer.value.close()
    }

    /** Consumes an owned, local bitmap. Call from IO, never with a shared editor bitmap. */
    internal fun text(bitmap:Bitmap):String {
        val task = try { recognizer.value.process(InputImage.fromBitmap(bitmap,0)) }
        catch (e: Exception) { bitmap.recycle(); throw e }
        return try {
            Tasks.await(task,30,TimeUnit.SECONDS).text.trim()
        } catch (_:java.util.concurrent.TimeoutException) {
            throw CourseImportError("本页离线识别超时，请分段导入或改用有文字层的 PDF")
        } catch (_:java.util.concurrent.ExecutionException) {
            throw CourseImportError("本机文字识别失败，请使用清晰图片或带文字层的课件")
        } finally {
            if (task.isComplete) bitmap.recycle()
            else task.addOnCompleteListener { bitmap.recycle() }
        }
    }

    suspend fun readNotebook(note:Notebook, progress:(String)->Unit): Map<String,String> {
        val result = InkSearchIndex.of(ctx).matchingTexts(note).toMutableMap()
        val files = NotebookFiles(ctx)
        for ((index,page) in note.pages.withIndex()) {
            val strokes = if (page.id in result) emptyList() else writingStrokes(page)
            if (strokes.isNotEmpty()) {
                progress("本机读取手写第 ${index+1} / ${note.pages.size} 页")
                val handwriting = try {
                    withTimeoutOrNull(15000) {
                        HandwritingRecognizer.readInstalled(strokes,HandwritingRecognizer.language(ctx))
                    }
                } catch (e:CancellationException) { throw e }
                catch (_:Exception) { null }
                if (!handwriting.isNullOrBlank()) result[page.id] = handwriting
            }
            val cached = result[page.id]
            val scanInk = cached == null && strokes.isNotEmpty()
            if (!scanInk && page.images.isEmpty()) continue
            progress("本机识别笔记第 ${index+1} / ${note.pages.size} 页")
            // Imported PDF backgrounds are images. Omit searchable objects to avoid indexing them twice.
            val visible = page.copy(texts=emptyList(),blocks=emptyList(),
                strokes=if(scanInk) page.strokes else emptyList())
            val image = files.pagePicture(note,visible,.75f)
            val recognized = text(image)
            if (recognized.isNotBlank()) result[page.id] = listOfNotNull(cached,recognized).joinToString("\n")
        }
        return result
    }

    fun readPdf(file:File, present:Set<Int>, progress:(String)->Unit, add:(Int,String)->Unit) {
        ParcelFileDescriptor.open(file,ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
            PdfRenderer(fd).use { renderer ->
                for (i in 0 until renderer.pageCount) {
                    if (i in present) continue
                    progress("本机识别 PDF 第 ${i+1} / ${renderer.pageCount} 页")
                    renderer.openPage(i).use { page ->
                        val scale = 1440f/maxOf(page.width,page.height,1)
                        val bitmap = Bitmap.createBitmap((page.width*scale).roundToInt().coerceAtLeast(1),
                            (page.height*scale).roundToInt().coerceAtLeast(1),Bitmap.Config.ARGB_8888)
                        bitmap.eraseColor(Color.WHITE)
                        page.render(bitmap,null,null,PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        add(i,text(bitmap))
                    }
                }
            }
        }
    }
}
